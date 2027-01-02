package com.varun.obsidian

import android.app.Application
import com.varun.obsidian.core.network.BasicDownloader
import com.varun.obsidian.core.notifications.NotificationManager
import com.varun.obsidian.core.utils.ObsidianLog
import dagger.hilt.android.HiltAndroidApp

import androidx.work.Configuration
import androidx.work.WorkManager
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Static handle so non-Activity callers can reach the application instance. */
object ObsidianApplicationHolder {
    @Volatile
    lateinit var app: Application
        private set

    internal fun attach(application: Application) {
        app = application
    }
}

internal object ImageCacheBudget {
    const val MIN_DOWNLOAD_FREE_BYTES = 128L * 1024 * 1024

    fun memoryCachePercent(totalSysMemMb: Long, isLowRamDevice: Boolean): Double = when {
        isLowRamDevice || totalSysMemMb in 1L..3_072L -> 0.12
        totalSysMemMb in 3_073L..4_096L -> 0.18
        else -> 0.22
    }

    fun diskCacheBytes(availStorageBytes: Long, isLowRamDevice: Boolean): Long {
        val capBytes = if (isLowRamDevice) 64L * 1024 * 1024 else 150L * 1024 * 1024
        if (availStorageBytes <= 512L * 1024 * 1024) return 16L * 1024 * 1024
        return minOf(capBytes, maxOf(16L * 1024 * 1024, availStorageBytes / 20L))
    }

    fun artworkBitmapPoolKb(maxHeapBytes: Long): Int {
        if (maxHeapBytes <= 0L) return 16 * 1024
        return ((maxHeapBytes / 1024L) / 10L).coerceIn(8L * 1024L, 28L * 1024L).toInt()
    }

    fun hasDownloadStorageHeadroom(
        availStagingBytes: Long,
        availTargetBytes: Long,
        expectedFileBytes: Long = 0L,
    ): Boolean {
        val required = maxOf(MIN_DOWNLOAD_FREE_BYTES, expectedFileBytes.coerceAtLeast(0L) + 32L * 1024 * 1024)
        return availStagingBytes >= required && availTargetBytes >= required
    }
}

@HiltAndroidApp
class ObsidianApplication : Application(), Configuration.Provider, ImageLoaderFactory {

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setMinimumLoggingLevel(android.util.Log.INFO)
            .build()

    override fun newImageLoader(): ImageLoader {
        val okHttpClient = com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
            .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val request = chain.request()
                val response = chain.proceed(request)
                if (response.code == 404) {
                    val urlString = request.url.toString()
                    if (urlString.contains("maxresdefault.jpg")) {
                        response.close()
                        val fallbackUrl = urlString.replace("maxresdefault.jpg", "hqdefault.jpg")
                        val fallbackRequest = request.newBuilder().url(fallbackUrl).build()
                        return@addInterceptor chain.proceed(fallbackRequest)
                    } else if (urlString.contains("sddefault.jpg")) {
                        response.close()
                        val fallbackUrl = urlString.replace("sddefault.jpg", "hqdefault.jpg")
                        val fallbackRequest = request.newBuilder().url(fallbackUrl).build()
                        return@addInterceptor chain.proceed(fallbackRequest)
                    }
                }
                response
            }
            .build()

        val am = getSystemService(android.content.Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val sysMemInfo = android.app.ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        val totalSysMemMb = sysMemInfo.totalMem / (1024L * 1024L)
        val isLowRam = am?.isLowRamDevice == true
        val availDiskBytes = runCatching {
            val stat = android.os.StatFs(cacheDir.path)
            stat.availableBlocksLong * stat.blockSizeLong
        }.getOrDefault(512L * 1024 * 1024)
        val memCachePct = ImageCacheBudget.memoryCachePercent(totalSysMemMb, isLowRam)
        val diskCacheBytes = ImageCacheBudget.diskCacheBytes(availDiskBytes, isLowRam)

        return ImageLoader.Builder(this)
            .okHttpClient(okHttpClient)
            .fetcherDispatcher(Dispatchers.IO.limitedParallelism(4))
            .decoderDispatcher(Dispatchers.Default.limitedParallelism(4))
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(memCachePct)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(diskCacheBytes)
                    .cleanupDispatcher(Dispatchers.IO.limitedParallelism(1))
                    .build()
            }
            .respectCacheHeaders(false) // Aggressively cache CDN artwork
            .crossfade(150)
            .allowHardware(!isLowRam)
            .build()
    }

    @javax.inject.Inject
    lateinit var userPreferencesManager: com.varun.obsidian.core.data.local.UserPreferencesManager

    @javax.inject.Inject
    lateinit var downloadRepository: com.varun.obsidian.core.data.repository.DownloadRepository

    @javax.inject.Inject
    lateinit var userAccountManager: com.varun.obsidian.core.data.local.UserAccountManager

    @javax.inject.Inject
    lateinit var youTubePlaylistRepository: javax.inject.Provider<com.varun.obsidian.core.data.repository.YouTubePlaylistRepository>

    @javax.inject.Inject
    lateinit var artworkRepository: com.varun.obsidian.core.artwork.ArtworkRepository

    @javax.inject.Inject
    lateinit var audioStreamRepository: javax.inject.Provider<com.varun.obsidian.core.data.repository.AudioStreamRepository>

    @javax.inject.Inject
    lateinit var discordRpcManager: com.varun.obsidian.core.social.discord.DiscordRpcManager

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        ) {
            val aggressive = level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE
            if (::artworkRepository.isInitialized) {
                artworkRepository.trimMemory(aggressive)
            }
            com.varun.obsidian.core.artwork.ArtworkContourExtractor.trimMemory(aggressive)
            com.varun.obsidian.features.widget.WidgetBitmapCache.trimMemory(aggressive)
            runCatching { coil.Coil.imageLoader(this).memoryCache?.trimMemory(level) }
        }
    }

    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    override fun onCreate() {
        super.onCreate()
        com.varun.obsidian.core.utils.ObsidianCrashHandler.install(this)
        com.varun.obsidian.core.utils.PerformanceMode.init(this)
        ObsidianApplicationHolder.attach(this)

        ObsidianLog.init(this)
        com.varun.obsidian.core.network.AndroidNetworkKey.install(this) { _, _ ->
            com.varun.obsidian.core.network.ObsidianDns.clearCache()
            com.varun.obsidian.core.network.NetworkModule.evictAllConnectionPools()
            userAccountManager.onNetworkChanged()
            com.varun.obsidian.core.sources.YouTubeInnertubeResolver.onNetworkChanged()
            if (::audioStreamRepository.isInitialized) {
                audioStreamRepository.get().onNetworkRouteChanged()
            }
            com.varun.obsidian.core.download.DownloadManager.onNetworkRouteChanged()
            if (::discordRpcManager.isInitialized) {
                discordRpcManager.onNetworkChanged()
            }
        }
        com.varun.obsidian.core.utils.BackgroundWebViewSafety.init(this)
        val inCrashLoopSafeMode = com.varun.obsidian.core.utils.ObsidianCrashHandler.isInRecentCrashLoop(this)
        com.varun.obsidian.core.data.canvas.SpotifyToken.init(this)
        com.varun.obsidian.core.sources.YouTubeInnertubeResolver.sessionProvider = {
            userAccountManager.toInnertubeAuthSession()?.copy(
                onCookieRejected = { sourceKey, cookie ->
                    val activeCookie = userAccountManager.getActiveCookie()
                    if (activeCookie != null && cookie == activeCookie) {
                        userAccountManager.recordCookieRejected(sourceKey, activeCookie)
                    }
                    userAccountManager.needsRelogin.value
                },
                onCookieAccepted = { cookie ->
                    userAccountManager.recordCookieAccepted(cookie)
                },
            )
        }
        if (!inCrashLoopSafeMode) {
            val isLowEnd = com.varun.obsidian.core.utils.PerformanceMode.isReducedEffects()
            com.varun.obsidian.core.sources.ObsidianPoTokenBridge.init(
                this,
                warmDelayMs = if (isLowEnd) 8_000L else 2_500L,
                regionProvider = { userPreferencesManager.region },
            )
            com.varun.obsidian.core.sources.monochrome.MonochromeSessionManager.init(
                this,
                userPreferencesManager,
                startupDelayMs = if (isLowEnd) 7_000L else 2_000L,
            )
        }
        if (!inCrashLoopSafeMode) {
            // Defer WorkManager DB/JobScheduler initialization off BIND_APPLICATION main thread.
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    WorkManager.initialize(this@ObsidianApplication, workManagerConfiguration)
                } catch (e: Exception) {
                    ObsidianLog.d("ObsidianApp", "WorkManager initialization handled on-demand: ${ObsidianLog.describe(e)}")
                }
            }
        } else {
            ObsidianLog.w("ObsidianApp", "Recent crash loop detected (>=3 crashes in 2m); deferring background startup jobs")
        }
        NotificationManager.init(this)

        if (!inCrashLoopSafeMode) {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { coil.Coil.imageLoader(this@ObsidianApplication).diskCache?.size }
            }

            CoroutineScope(Dispatchers.IO).launch {
                downloadRepository.reconcileInterruptedDownloads()
            }

            CoroutineScope(Dispatchers.IO).launch {
                try {
                    userPreferencesManager.detectAndSyncNetworkRegion()
                } catch (e: Exception) {
                    ObsidianLog.w("ObsidianApp", "Region detection failed: ${ObsidianLog.describe(e)}")
                }
            }

            CoroutineScope(Dispatchers.IO).launch {
                var lastSyncedCookie: String? = null
                userAccountManager.accountState.collect { account ->
                    val cookie = account?.cookie?.takeIf { it.isNotBlank() } ?: run {
                        lastSyncedCookie = null
                        return@collect
                    }
                    if (cookie != lastSyncedCookie) {
                        lastSyncedCookie = cookie
                        try {
                            youTubePlaylistRepository.get().syncAllAfterLogin()
                        } catch (e: Exception) {
                            ObsidianLog.w("ObsidianApp", "Post-login YouTube library sync failed: ${ObsidianLog.describe(e)}")
                        }
                    }
                }
            }
        }

        // Initialize stream extractor & warm hardware codec caches off Main thread
        CoroutineScope(Dispatchers.Default).launch {
            runCatching { com.varun.obsidian.core.audio.DeviceCodecs.warmUpOnBackgroundThread() }
            runCatching { com.varun.obsidian.features.artist.ArtistCanvasSupport.warmUpHevcCapabilities() }
        }
        CoroutineScope(Dispatchers.IO).launch {
            try {
                BasicDownloader.ensureInitialized(cacheDir.resolve("newpipe_cache"))
            } catch (e: Exception) {
                ObsidianLog.w("ObsidianApp", "NewPipe init failed: ${ObsidianLog.describe(e)}")
            }
        }
    }
}
