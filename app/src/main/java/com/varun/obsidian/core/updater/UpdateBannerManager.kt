package com.varun.obsidian.core.updater

import android.content.Context
import com.varun.obsidian.R
import com.varun.obsidian.core.utils.ObsidianLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UpdateBannerManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient
) {
    companion object {
        private const val TAG = "UpdateBannerManager"
        const val DEFAULT_BANNER_URL = "https://raw.githubusercontent.com/Varun7009/Obsidian-Music/main/Banner/Update.png"
        private const val PREFS_NAME = "obsidian_update_banner_prefs"
        private const val KEY_LAST_BANNER_URL = "last_banner_url"
        private const val KEY_LAST_REMOTE_HASH = "last_remote_hash"
        private const val BANNER_FILE_NAME = "current_banner.png"
        private const val WEBP_BANNER_FILE_NAME = "current_banner.webp"
        internal const val MAX_UNCOMPRESSED_BANNER_BYTES = 900_000L
        private const val MAX_BANNER_DIMENSION_PX = 1440
        private const val FAILED_RETRY_COOLDOWN_MS = 2 * 60_000L

        internal fun shouldSkipBannerRewrite(matchesHash: Boolean, cachedSizeBytes: Long): Boolean =
            matchesHash && cachedSizeBytes in 1L..MAX_UNCOMPRESSED_BANNER_BYTES

        fun normalizeGitHubUrl(rawUrl: String): String {
            var url = rawUrl.trim()
            if (url.contains("github.com") && (url.contains("/tree/") || url.contains("/blob/"))) {
                url = url.replace("github.com", "raw.githubusercontent.com")
                    .replace("/tree/", "/")
                    .replace("/blob/", "/")
            }
            return url
        }
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val bannerDir = File(context.filesDir, "update_banner").apply { mkdirs() }
    val bannerFile = File(bannerDir, BANNER_FILE_NAME)
    private val webpBannerFile = File(bannerDir, WEBP_BANNER_FILE_NAME)

    private val _bannerFileFlow = MutableStateFlow<File?>(null)
    val bannerFileFlow: StateFlow<File?> = _bannerFileFlow.asStateFlow()

    private val _bannerTimestampFlow = MutableStateFlow<Long>(0L)
    val bannerTimestampFlow: StateFlow<Long> = _bannerTimestampFlow.asStateFlow()

    @Volatile
    private var lastFailedSyncAtMs: Long = 0L

    private fun hasInternetConnection(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    init {
        // Optimize an oversized legacy seeded/cached 4MB PNG on first sync opportunity
        if (!bannerFile.exists() && !webpBannerFile.exists()) {
            try {
                context.resources.openRawResource(R.drawable.update_banner_default).use { input ->
                    FileOutputStream(bannerFile).use { output ->
                        input.copyTo(output)
                    }
                }
            } catch (e: Exception) {
                ObsidianLog.w(TAG, "Pre-seeding default banner failed: ${ObsidianLog.describe(e)}")
            }
        }
        val cached = getCachedBannerFile()
        _bannerFileFlow.value = cached
        _bannerTimestampFlow.value = cached?.lastModified() ?: 0L
    }

    /**
     * Returns the cached banner file if it exists and is valid on disk.
     * This ensures zero-network offline loading on the Profile and Update screens.
     */
    fun getCachedBannerFile(): File? {
        if (webpBannerFile.exists() && webpBannerFile.length() > 0) return webpBannerFile
        return if (bannerFile.exists() && bannerFile.length() > 0) bannerFile else null
    }

    private fun optimizeExistingCachedBannerIfNeeded(): File? {
        val current = getCachedBannerFile() ?: return null
        if (current.length() <= MAX_UNCOMPRESSED_BANNER_BYTES) return current
        val optimized = optimizeOversizedBanner(current) ?: return current
        val target = if (optimized.extension.equals("webp", ignoreCase = true)) webpBannerFile else bannerFile
        if (!optimized.renameTo(target)) {
            optimized.copyTo(target, overwrite = true)
            optimized.delete()
        }
        if (target === webpBannerFile && bannerFile.exists()) bannerFile.delete()
        if (target === bannerFile && webpBannerFile.exists()) webpBannerFile.delete()
        val now = System.currentTimeMillis()
        target.setLastModified(now)
        _bannerTimestampFlow.value = now
        _bannerFileFlow.value = target
        return target
    }

    private fun calculateSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { fis ->
            val buffer = ByteArray(8192)
            var bytesRead: Int
            while (fis.read(buffer).also { bytesRead = it } != -1) {
                digest.update(buffer, 0, bytesRead)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Downloads the banner from the specified URL in the background.
     * Bypasses CDN caching with cache-busting timestamp queries and no-cache headers.
     * If content changed, deletes the old banner, replaces it, and notifies reactive state flows.
     */
    suspend fun syncBanner(targetUrl: String? = null): File? = withContext(Dispatchers.IO) {
        optimizeExistingCachedBannerIfNeeded()
        val nowMs = System.currentTimeMillis()
        if (!hasInternetConnection() || (lastFailedSyncAtMs != 0L && (nowMs - lastFailedSyncAtMs) < FAILED_RETRY_COOLDOWN_MS)) {
            return@withContext getCachedBannerFile()
        }

        val raw = targetUrl?.ifBlank { null } ?: DEFAULT_BANNER_URL
        val url = normalizeGitHubUrl(raw)

        // Cache-buster query parameter ensures Fastly CDN on raw.githubusercontent.com serves fresh image
        val cacheBustedUrl = if (url.contains("raw.githubusercontent.com")) {
            val sep = if (url.contains("?")) "&" else "?"
            "$url${sep}_t=$nowMs"
        } else {
            url
        }

        val tempFile = File(bannerDir, "temp_${nowMs}.png")
        try {
            val request = Request.Builder()
                .url(cacheBustedUrl)
                .cacheControl(CacheControl.Builder().noCache().noStore().build())
                .header("Cache-Control", "no-cache, no-store")
                .header("Pragma", "no-cache")
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    lastFailedSyncAtMs = System.currentTimeMillis()
                    ObsidianLog.w(TAG, "Failed to fetch banner: HTTP ${response.code}")
                    return@withContext getCachedBannerFile()
                }

                val body = response.body ?: return@withContext getCachedBannerFile()
                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        input.copyTo(output)
                    }
                }
            }

            if (tempFile.exists() && tempFile.length() > 0) {
                val tempHash = calculateSha256(tempFile)
                val cachedNow = getCachedBannerFile()

                // Only skip rewrite on hash match when the cached file on disk is already within size budget.
                val storedRemoteHash = prefs.getString(KEY_LAST_REMOTE_HASH, null)
                val currentHash = if (cachedNow != null) calculateSha256(cachedNow) else null
                val matchesHash = (storedRemoteHash != null && storedRemoteHash == tempHash) ||
                    (currentHash != null && currentHash == tempHash)
                if (shouldSkipBannerRewrite(matchesHash, cachedNow?.length() ?: 0L)) {
                    tempFile.delete()
                    return@withContext cachedNow
                }

                // Shrink oversized remote PNGs (~4-5MB) into compact WebP before persisting.
                val optimized = optimizeOversizedBanner(tempFile)
                val fileToInstall = optimized ?: tempFile
                val targetFile = if (optimized?.extension.equals("webp", ignoreCase = true)) {
                    webpBannerFile
                } else {
                    bannerFile
                }

                if (targetFile.exists()) targetFile.delete()
                val renamed = fileToInstall.renameTo(targetFile)
                if (!renamed) {
                    fileToInstall.copyTo(targetFile, overwrite = true)
                    fileToInstall.delete()
                }
                if (targetFile === webpBannerFile && bannerFile.exists()) bannerFile.delete()
                if (targetFile === bannerFile && webpBannerFile.exists()) webpBannerFile.delete()
                if (tempFile.exists()) tempFile.delete()

                val now = System.currentTimeMillis()
                targetFile.setLastModified(now)
                _bannerTimestampFlow.value = now
                _bannerFileFlow.value = targetFile
                prefs.edit()
                    .putString(KEY_LAST_BANNER_URL, url)
                    .putString(KEY_LAST_REMOTE_HASH, tempHash)
                    .apply()
                lastFailedSyncAtMs = 0L
                ObsidianLog.d(TAG, "Successfully updated cached banner from $url (hash=$tempHash, bytes=${targetFile.length()}, ext=${targetFile.extension})")
                return@withContext targetFile
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            lastFailedSyncAtMs = System.currentTimeMillis()
            ObsidianLog.w(TAG, "Banner download failed: ${ObsidianLog.describe(e)}")
            if (tempFile.exists()) tempFile.delete()
        }
        return@withContext getCachedBannerFile()
    }

    private fun optimizeOversizedBanner(sourceFile: File): File? {
        if (sourceFile.length() <= MAX_UNCOMPRESSED_BANNER_BYTES) return null
        return runCatching {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(sourceFile.absolutePath, bounds)
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) return@runCatching null

            var sampleSize = 1
            while (maxOf(srcW / sampleSize, srcH / sampleSize) > MAX_BANNER_DIMENSION_PX * 2) {
                sampleSize *= 2
            }
            val decodeOpts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded = android.graphics.BitmapFactory.decodeFile(sourceFile.absolutePath, decodeOpts)
                ?: return@runCatching null
            val scaled = if (maxOf(decoded.width, decoded.height) > MAX_BANNER_DIMENSION_PX) {
                val scale = MAX_BANNER_DIMENSION_PX.toFloat() / maxOf(decoded.width, decoded.height)
                android.graphics.Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * scale).toInt().coerceAtLeast(1),
                    (decoded.height * scale).toInt().coerceAtLeast(1),
                    true,
                ).also { if (it !== decoded) decoded.recycle() }
            } else decoded

            val optimizedFile = File(bannerDir, "opt_${System.currentTimeMillis()}.webp")
            val format = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                android.graphics.Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                android.graphics.Bitmap.CompressFormat.WEBP
            }
            FileOutputStream(optimizedFile).use { out ->
                scaled.compress(format, 88, out)
            }
            scaled.recycle()
            if (optimizedFile.exists() && optimizedFile.length() in 1L until sourceFile.length()) {
                optimizedFile
            } else {
                optimizedFile.delete()
                null
            }
        }.getOrNull()
    }
}
