package com.varun.obsidian.core.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.SimpleCache
import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.sources.QualityUpgrade
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/**
 * On-disk streaming audio cache keyed by stable track identity instead of expiring URLs.
 *
 * Sits *outside* [androidx.media3.datasource.ResolvingDataSource] so cache hits skip
 * network resolution completely, while alternative/lossless/fallback buckets stay
 * strictly isolated so bytes from different containers can never mix.
 */
@UnstableApi
object AudioCache {

    private const val TAG = "AudioCache"
    private const val CACHE_DIR_NAME = "audio_stream_cache"
    const val DEFAULT_MAX_BYTES = 512L * 1024L * 1024L
    private const val PRELOAD_BYTES = 1L * 1024L * 1024L
    private const val ORIGIN_KEY = "obsidian_origin"
    private const val ORIGIN_YOUTUBE = "yt"
    private const val ORIGIN_ALT = "alt"

    private val lock = Any()
    private val evictor = DynamicLruCacheEvictor(DEFAULT_MAX_BYTES)
    private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefetchJobs = ConcurrentHashMap<String, Job>()
    private val dirtyKeys = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    @Volatile
    private var cache: SimpleCache? = null

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var upstreamFactory: DataSource.Factory? = null

    enum class Origin { YOUTUBE, ALT }

    fun init(context: Context, maxBytes: Long = DEFAULT_MAX_BYTES) {
        synchronized(lock) {
            appContext = context.applicationContext
            evictor.maxBytes = maxBytes.coerceAtLeast(32L * 1024L * 1024L)
            if (cache != null) return
            runCatching {
                val dir = File(context.applicationContext.cacheDir, CACHE_DIR_NAME).apply { mkdirs() }
                cache = SimpleCache(dir, evictor, StandaloneDatabaseProvider(context.applicationContext))
                ObsidianLog.d(TAG, "Initialized SimpleCache at ${dir.absolutePath} (cap=${evictor.maxBytes / (1024 * 1024)}MB)")
            }.onFailure { e ->
                ObsidianLog.w(TAG, "Failed to initialize SimpleCache; streaming uncached: ${e.message}")
            }
        }
    }

    fun setUpstream(factory: DataSource.Factory) {
        upstreamFactory = factory
    }

    fun setMaxBytes(maxBytes: Long) {
        evictor.maxBytes = maxBytes.coerceAtLeast(32L * 1024L * 1024L)
        cache?.let { c ->
            prefetchScope.launch {
                runCatching { evictor.applyNow(c) }
            }
        }
    }

    fun usedBytes(): Long = runCatching { cache?.cacheSpace ?: 0L }.getOrDefault(0L)

    /**
     * Pure, deterministic cache-key computation derived strictly from the [Uri] alone.
     *
     * Never depends on mutable in-memory [StreamChoice] state, so open #1 and subsequent
     * seeks/continuations for the same [Uri] always address the exact same cache bucket.
     */
    internal fun computeCacheKey(
        scheme: String?,
        host: String?,
        rawUri: String,
        qualityTag: String?,
        isDirectYouTube: Boolean,
    ): String {
        if (scheme != "youtube" || host.isNullOrBlank()) return rawUri
        return when {
            isDirectYouTube -> "$host#yt"
            qualityTag != null && qualityTag.startsWith("hifi") -> "$host#$qualityTag"
            else -> host
        }
    }

    fun cacheKeyOf(uri: Uri): String {
        val host = uri.host
        val isDirect = uri.getQueryParameter("direct") == "1" || uri.getQueryParameter("fallback") == "1"
        val qualityTag = uri.getQueryParameter(QualityUpgrade.MARKER)
        return computeCacheKey(
            scheme = uri.scheme,
            host = host,
            rawUri = uri.toString(),
            qualityTag = qualityTag,
            isDirectYouTube = isDirect,
        )
    }

    /** Marks [cacheKey] dirty so the next open bypasses and deletes it while unlocked. */
    fun requestDirtyDiscard(cacheKey: String) {
        if (cacheKey.isNotBlank()) {
            dirtyKeys.add(cacheKey)
        }
    }

    internal fun shouldBypassCache(
        scheme: String?,
        host: String?,
        preferDownload: Boolean,
        hasManifestReopen: Boolean,
        hasUnwrappedLocal: Boolean,
        isOfflineWithDownload: Boolean,
    ): Boolean {
        if (scheme != "youtube" || host.isNullOrBlank()) return true
        if (AudioStreamRepository.isLocalMediaId(host)) return true
        if (preferDownload || hasManifestReopen || hasUnwrappedLocal || isOfflineWithDownload) return true
        return false
    }

    fun shouldBypassCache(
        uri: Uri,
        offlineHasDownload: (String) -> Boolean = { false },
    ): Boolean {
        val host = uri.host
        // Completed downloads always play directly from their own file/SAF URI,
        // so bypass SimpleCache even when online to avoid double-caching or stale network errors.
        val hasLocalDownload = !host.isNullOrBlank() && offlineHasDownload(host)
        return shouldBypassCache(
            scheme = uri.scheme,
            host = host,
            preferDownload = uri.getQueryParameter("prefer_download") == "1",
            hasManifestReopen = uri.getQueryParameter("manifest_reopen") != null,
            hasUnwrappedLocal = AudioStreamRepository.unwrapLocalUriFromYouTubeScheme(uri) != null,
            isOfflineWithDownload = hasLocalDownload,
        )
    }

    fun isOffline(): Boolean {
        val ctx = appContext ?: return false
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return true
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * Wraps [upstream] so virtual `youtube://` streams read/write through [SimpleCache]
     * while local files, downloads, and HLS/DASH manifests bypass the disk cache cleanly.
     */
    fun playbackFactory(
        upstream: DataSource.Factory,
        offlineHasDownload: (String) -> Boolean = { false },
    ): DataSource.Factory {
        return DataSource.Factory {
            val activeCache = cache
            if (activeCache == null) {
                upstream.createDataSource()
            } else {
                val caching = CacheDataSource.Factory()
                    .setCache(activeCache)
                    .setUpstreamDataSourceFactory(upstream)
                    .setCacheKeyFactory(CacheKeyFactory { spec -> cacheKeyOf(spec.uri) })
                    .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                    .createDataSource()
                BypassRoutingDataSource(
                    direct = upstream.createDataSource(),
                    cached = caching,
                    shouldBypass = { spec ->
                        val key = cacheKeyOf(spec.uri)
                        if (dirtyKeys.remove(key)) {
                            prefetchScope.launch { discardKey(key) }
                            true
                        } else {
                            shouldBypassCache(spec.uri, offlineHasDownload)
                        }
                    },
                )
            }
        }
    }

    /**
     * Records whether [cacheKey] holds YouTube bytes or an alternative source's bytes.
     * Returns `false` if the cache entry already belongs to the opposite container origin
     * (and schedules a safe unlocked discard instead of overwriting the origin tag).
     */
    fun recordServed(
        dataSpec: DataSpec,
        resolvedUrl: String,
        isAlternative: Boolean,
        markDirtyOnMismatch: Boolean = true,
    ): Boolean {
        val activeCache = cache ?: return true
        if (StreamContainer.isManifest(resolvedUrl)) return true
        if (resolvedUrl.startsWith("file:") || resolvedUrl.startsWith("content:")) return true
        if (shouldBypassCache(dataSpec.uri)) return true
        val key = dataSpec.key ?: cacheKeyOf(dataSpec.uri)
        val incomingOrigin = if (isAlternative) Origin.ALT else Origin.YOUTUBE
        val existingOrigin = originOf(key)
        if (existingOrigin != null && existingOrigin != incomingOrigin) {
            if (markDirtyOnMismatch) {
                ObsidianLog.w(TAG, "Origin mismatch on cache key $key (existing=$existingOrigin, incoming=$incomingOrigin); scheduling discard")
                requestDirtyDiscard(key)
            } else {
                ObsidianLog.d(TAG, "Origin mismatch on cache key $key (existing=$existingOrigin, incoming=$incomingOrigin); routing to isolated bucket")
            }
            return false
        }
        val originValue = if (isAlternative) ORIGIN_ALT else ORIGIN_YOUTUBE
        runCatching {
            val mutations = ContentMetadataMutations().set(ORIGIN_KEY, originValue)
            activeCache.applyContentMetadataMutations(key, mutations)
        }
        return true
    }

    fun originOf(cacheKey: String): Origin? {
        val activeCache = cache ?: return null
        val value = runCatching {
            activeCache.getContentMetadata(cacheKey).get(ORIGIN_KEY, "")
        }.getOrNull().orEmpty()
        return when (value) {
            ORIGIN_YOUTUBE -> Origin.YOUTUBE
            ORIGIN_ALT -> Origin.ALT
            else -> null
        }
    }

    fun heldByYouTube(cacheKey: String): Boolean = originOf(cacheKey) == Origin.YOUTUBE

    fun heldByAlt(cacheKey: String): Boolean = originOf(cacheKey) == Origin.ALT

    fun discardKey(cacheKey: String) {
        dirtyKeys.remove(cacheKey)
        val activeCache = cache ?: return
        runCatching { activeCache.removeResource(cacheKey) }
            .onFailure { e -> ObsidianLog.w(TAG, "Failed to discard cache key $cacheKey: ${e.message}") }
    }

    fun cachedPrefixBytes(uri: Uri): Long {
        val activeCache = cache ?: return 0L
        val key = cacheKeyOf(uri)
        return runCatching { activeCache.getCachedBytes(key, 0L, PRELOAD_BYTES) }.getOrDefault(0L)
    }

    fun isFullyCached(uri: Uri): Boolean {
        val activeCache = cache ?: return false
        val key = cacheKeyOf(uri)
        return runCatching {
            val length = ContentMetadata.getContentLength(activeCache.getContentMetadata(key))
            length != C.LENGTH_UNSET.toLong() && activeCache.getCachedBytes(key, 0L, length) >= length
        }.getOrDefault(false)
    }

    /**
     * Discards cached bytes for [uri] after a failure or source switch.
     * On transient network faults with [keepComplete] = true, fully cached tracks are kept intact.
     */
    fun discard(uri: Uri, keepComplete: Boolean = false) {
        val activeCache = cache ?: return
        val keys = LinkedHashSet<String>(2)
        keys += cacheKeyOf(uri)
        uri.host?.takeIf { uri.scheme == "youtube" && it.isNotBlank() }?.let { id ->
            keys += id
        }
        for (key in keys) {
            dirtyKeys.remove(key)
            runCatching {
                if (keepComplete) {
                    val length = ContentMetadata.getContentLength(activeCache.getContentMetadata(key))
                    if (length != C.LENGTH_UNSET.toLong() && activeCache.getCachedBytes(key, 0L, length) >= length) {
                        return@runCatching
                    }
                }
                activeCache.removeResource(key)
            }.onFailure { e ->
                ObsidianLog.w(TAG, "Failed to discard cache key $key: ${e.message}")
            }
        }
    }

    /** Speculatively caches the opening bytes of the next track on a background thread. */
    fun prefetch(uri: Uri, bytes: Long = PRELOAD_BYTES) {
        val activeCache = cache ?: return
        val upstream = upstreamFactory ?: return
        if (isOffline() || shouldBypassCache(uri)) return
        val key = cacheKeyOf(uri)
        if (cachedPrefixBytes(uri) >= bytes) return
        if (prefetchJobs[key]?.isActive == true) return
        val job = prefetchScope.launch {
            try {
                val caching = CacheDataSource.Factory()
                    .setCache(activeCache)
                    .setUpstreamDataSourceFactory(upstream)
                    .setCacheKeyFactory(CacheKeyFactory { spec -> cacheKeyOf(spec.uri) })
                    .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                    .createDataSource()
                val prefetchUri = uri.buildUpon().appendQueryParameter("prefetch", "1").build()
                val spec = DataSpec.Builder()
                    .setUri(prefetchUri)
                    .setKey(key)
                    .setPosition(0L)
                    .setLength(bytes)
                    .build()
                val writer = CacheWriter(caching, spec, ByteArray(32 * 1024), null)
                val cancelHandle = coroutineContext.job.invokeOnCompletion { cause ->
                    if (cause != null) writer.cancel()
                }
                try {
                    writer.cache()
                } finally {
                    cancelHandle.dispose()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ObsidianLog.d(TAG, "Prefetch skipped for $key: ${e.message}")
            } finally {
                prefetchJobs.remove(key)
            }
        }
        prefetchJobs[key] = job
    }

    fun cancelPrefetch() {
        val jobs = prefetchJobs.values.toList()
        prefetchJobs.clear()
        jobs.forEach { it.cancel() }
    }

    fun clearAll() {
        cancelPrefetch()
        dirtyKeys.clear()
        val activeCache = cache ?: return
        prefetchScope.launch {
            runCatching {
                activeCache.keys.toList().forEach { activeCache.removeResource(it) }
            }
        }
    }

    private class BypassRoutingDataSource(
        private val direct: DataSource,
        private val cached: DataSource,
        private val shouldBypass: (DataSpec) -> Boolean,
    ) : DataSource {
        private var active: DataSource? = null
        private val listeners = ArrayList<androidx.media3.datasource.TransferListener>()

        override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
            listeners.add(transferListener)
            direct.addTransferListener(transferListener)
            cached.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val target = if (shouldBypass(dataSpec)) direct else cached
            active = target
            return target.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            active?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

        override fun getUri(): Uri? = active?.uri

        override fun getResponseHeaders(): Map<String, List<String>> =
            active?.responseHeaders ?: emptyMap()

        override fun close() {
            val current = active
            active = null
            current?.close()
        }
    }
}
