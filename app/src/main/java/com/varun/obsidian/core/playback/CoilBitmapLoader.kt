package com.varun.obsidian.core.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.util.LruCache
import androidx.core.graphics.drawable.toBitmap
import androidx.media3.common.util.BitmapLoader
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.varun.obsidian.core.artwork.ArtworkKey
import com.varun.obsidian.core.data.repository.DownloadRepository
import com.varun.obsidian.core.utils.ArtworkUtils
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * BitmapLoader for the Media3 MediaSession (lock-screen / notification artwork).
 *
 * ARTWORK IDENTITY: notifications resolve through the SAME canonical key as every screen, so
 * the notification can never show a different cover than the app. A tiny last-known cache keeps
 * the session's metadata updated even when offline (the last successfully displayed artwork is
 * retained instead of dropping to a blank notification).
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class CoilBitmapLoader(private val context: Context) : BitmapLoader {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // The app-wide Coil singleton (ObsidianApplication.newImageLoader) — NOT a standalone
    // ImageLoader(context). A second loader would open a second DiskLruCache instance on
    // the same cache directory, causing monitor-contention stalls (observed 250–300ms
    // blocking DiskLruCache.initialize) and duplicated connection pools/threads.
    private val imageLoader = context.imageLoader

    /** Identity (canonical key value) → last bitmap the session successfully showed. */
    private val lastKnownByCanonicalKey = LruCache<String, Bitmap>(8)

    /** Coalesces concurrent loads for the same artwork key (e.g. MediaSessionLegacyStub + NotificationProvider). */
    private val inFlightLoads = ConcurrentHashMap<String, Deferred<Bitmap?>>()

    companion object {
        internal const val NEGATIVE_CACHE_TTL_MS = 60_000L
        private const val MAX_NEGATIVE_ENTRIES = 64

        internal fun buildCandidateUrls(
            rawUri: String,
            canonical: ArtworkKey? = ArtworkKey.parse(rawUri),
            localResolver: (String) -> String? = DownloadRepository::resolveLocalArtworkFallback,
        ): List<String> {
            val primaryUrl = canonical?.tierUrl(512)
                ?: ArtworkUtils.getUltraArtworkUrl(rawUri)
                ?: rawUri
            return buildList {
                add(primaryUrl)
                if (canonical?.provider == ArtworkKey.Provider.YOUTUBE_THUMB && canonical.value.endsWith("/")) {
                    add("${canonical.value}mqdefault.jpg")
                }
                if (rawUri.startsWith("http", ignoreCase = true) && rawUri != primaryUrl) {
                    add(rawUri)
                }
                localResolver(rawUri)?.let { add(it) }
                localResolver(primaryUrl)?.let { add(it) }
            }.distinct()
        }

        internal fun isNegativelyCached(
            cache: MutableMap<String, Long>,
            key: String,
            nowMs: Long = System.currentTimeMillis(),
        ): Boolean {
            val failedAt = cache[key] ?: return false
            if ((nowMs - failedAt) < NEGATIVE_CACHE_TTL_MS) return true
            cache.remove(key)
            return false
        }

        internal fun recordNegativeFailure(
            cache: MutableMap<String, Long>,
            key: String,
            nowMs: Long = System.currentTimeMillis(),
        ) {
            if (cache.size >= MAX_NEGATIVE_ENTRIES) {
                cache.entries.removeIf { (nowMs - it.value) >= NEGATIVE_CACHE_TTL_MS }
                if (cache.size >= MAX_NEGATIVE_ENTRIES) cache.clear()
            }
            cache[key] = nowMs
        }
    }

    private val failedKeys = ConcurrentHashMap<String, Long>()

    private suspend fun executeBitmapRequest(target: String): Bitmap? {
        val request = ImageRequest.Builder(context)
            .data(target)
            .size(512, 512)
            .allowHardware(false)
            .crossfade(false)
            .build()
        val result = imageLoader.execute(request)
        return (result as? SuccessResult)?.let { success ->
            (success.drawable as? BitmapDrawable)?.bitmap ?: success.drawable.toBitmap()
        }
    }

    override fun supportsMimeType(mimeType: String): Boolean {
        return mimeType.startsWith("image/")
    }

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
        val future = SettableFuture.create<Bitmap>()
        scope.launch {
            try {
                val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size)
                if (bitmap != null) {
                    future.set(bitmap)
                } else {
                    future.setException(IllegalArgumentException("Failed to decode bitmap"))
                }
            } catch (e: Exception) {
                future.setException(e)
            }
        }
        return future
    }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        val future = SettableFuture.create<Bitmap>()
        val rawUri = uri.toString()
        val canonical = ArtworkKey.parse(rawUri)
        val cacheKey = canonical?.value ?: rawUri

        lastKnownByCanonicalKey.get(cacheKey)?.let {
            future.set(it)
            return future
        }
        if (isNegativelyCached(failedKeys, cacheKey)) {
            future.setException(IOException("Artwork recently unavailable (cached failure)"))
            return future
        }

        val deferred = inFlightLoads.computeIfAbsent(cacheKey) {
            scope.async {
                try {
                    val candidates = buildCandidateUrls(rawUri, canonical)
                    var loaded: Bitmap? = null
                    for (candidate in candidates) {
                        loaded = executeBitmapRequest(candidate)
                        if (loaded != null) break
                    }
                    if (loaded == null && !rawUri.startsWith("http", ignoreCase = true)) {
                        loaded = ArtworkUtils.extractLocalAudioArtworkBitmap(context, rawUri, 512)
                    }
                    if (loaded != null) {
                        failedKeys.remove(cacheKey)
                        lastKnownByCanonicalKey.put(cacheKey, loaded)
                    } else {
                        recordNegativeFailure(failedKeys, cacheKey)
                    }
                    loaded
                } finally {
                    inFlightLoads.remove(cacheKey)
                }
            }
        }

        scope.launch {
            try {
                val bitmap = deferred.await()
                if (bitmap != null) {
                    future.set(bitmap)
                } else {
                    future.setException(IOException("Failed to load bitmap from Coil"))
                }
            } catch (e: Exception) {
                future.setException(e)
            }
        }
        return future
    }
}
