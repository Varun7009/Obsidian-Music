package com.varun.obsidian.core.playback.auto

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.varun.obsidian.core.artwork.ArtworkKey
import com.varun.obsidian.core.utils.ArtworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

sealed class ArtworkRequest {
    data class Remote(val url: String) : ArtworkRequest()
    data class Local(val target: String) : ArtworkRequest()
}

object AutoArtworkUris {
    private const val AUTHORITY_SUFFIX = ".auto.artwork"

    fun authority(context: Context): String = "${context.packageName}$AUTHORITY_SUFFIX"

    fun resourceUri(context: Context, resId: Int): Uri =
        Uri.parse("android.resource://${context.packageName}/$resId")

    fun remoteUri(context: Context, url: String): Uri? {
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            return null
        }
        val encoded = AutoMediaIds.encodeUrlSafeBase64(url)
        return Uri.Builder()
            .scheme("content")
            .authority(authority(context))
            .appendPath("remote")
            .appendPath(encoded)
            .build()
    }

    fun localUri(context: Context, localIdOrPath: String): Uri? {
        if (localIdOrPath.isBlank()) return null
        val encoded = AutoMediaIds.encodeUrlSafeBase64(localIdOrPath)
        return Uri.Builder()
            .scheme("content")
            .authority(authority(context))
            .appendPath("local")
            .appendPath(encoded)
            .build()
    }

    fun artworkUriFor(
        context: Context,
        rawUrlOrPath: String?,
        localArtworkPath: String? = null,
    ): Uri? {
        if (!localArtworkPath.isNullOrBlank()) {
            return localUri(context, localArtworkPath)
        }
        if (rawUrlOrPath.isNullOrBlank()) return null
        return if (rawUrlOrPath.startsWith("http://", ignoreCase = true) ||
            rawUrlOrPath.startsWith("https://", ignoreCase = true)
        ) {
            remoteUri(context, rawUrlOrPath)
        } else {
            localUri(context, rawUrlOrPath)
        }
    }

    /**
     * Parses and validates URI path segments `[kind, encodedTarget]` without Android framework
     * dependencies so it can be unit-tested on JVM.
     */
    internal fun parseArtworkRequest(pathSegments: List<String>?): ArtworkRequest? {
        if (pathSegments == null || pathSegments.size != 2) return null
        val kind = pathSegments[0]
        val encoded = pathSegments[1]
        if (encoded.isBlank()) return null
        val decoded = AutoMediaIds.decodeUrlSafeBase64(encoded) ?: return null
        if (decoded.isBlank() || decoded.indexOf('\u0000') >= 0) return null

        return when (kind) {
            "remote" -> {
                if (decoded.startsWith("http://", ignoreCase = true) ||
                    decoded.startsWith("https://", ignoreCase = true)
                ) {
                    ArtworkRequest.Remote(decoded)
                } else {
                    null
                }
            }
            "local" -> {
                if (hasPathTraversal(decoded)) return null
                ArtworkRequest.Local(decoded)
            }
            else -> null
        }
    }

    internal fun hasPathTraversal(path: String): Boolean {
        val normalized = path.replace('\\', '/')
        return normalized.split('/').any { it == ".." }
    }
}

/**
 * Read-only ContentProvider serving downscaled (<= 512x512) artwork for Android Auto browse items
 * so Binder IPC never carries raw Bitmap bytes.
 *
 * Uses the app-wide Coil singleton (`context.imageLoader`) to share the existing DiskLruCache
 * without lock contention, and caches rendered JPEGs in a bounded 30 MB LRU directory.
 */
class AutoArtworkContentProvider : ContentProvider() {

    companion object {
        private const val CACHE_DIR_NAME = "auto_art"
        private const val MAX_CACHE_BYTES = 30L * 1024L * 1024L
        private const val MAX_IMAGE_DIM = 512
        private const val REMOTE_TIMEOUT_MS = 4_000L
        private const val JPEG_QUALITY = 88

        private val ALLOWED_CALLERS = setOf(
            "com.google.android.projection.gearhead",
            "com.google.android.gms",
            "com.android.systemui",
            "com.google.android.googlequicksearchbox",
        )
    }

    private val keyLocks = ConcurrentHashMap<String, Any>()
    private val evictLock = Any()

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String? {
        return if (AutoArtworkUris.parseArtworkRequest(uri.pathSegments) != null) {
            "image/jpeg"
        } else {
            null
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        throw UnsupportedOperationException("AutoArtworkContentProvider is read-only")
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        throw UnsupportedOperationException("AutoArtworkContentProvider is read-only")
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        throw UnsupportedOperationException("AutoArtworkContentProvider is read-only")
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") {
            throw SecurityException("AutoArtworkContentProvider only supports read mode")
        }
        val appContext = context?.applicationContext
            ?: throw FileNotFoundException("Provider context unavailable")
        verifyCallerAuthorized(appContext)

        val request = AutoArtworkUris.parseArtworkRequest(uri.pathSegments)
            ?: throw FileNotFoundException("Invalid artwork URI: $uri")

        val artDir = File(appContext.cacheDir, CACHE_DIR_NAME).apply { mkdirs() }
        val cacheKey = sha256Hex(request.toString())
        val cacheFile = File(artDir, "$cacheKey.jpg")
        val keyLock = keyLocks.computeIfAbsent(cacheKey) { Any() }

        synchronized(keyLock) {
            if (cacheFile.exists() && cacheFile.length() > 0L) {
                cacheFile.setLastModified(System.currentTimeMillis())
                return ParcelFileDescriptor.open(cacheFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            val bitmap: Bitmap? = when (request) {
                is ArtworkRequest.Remote -> loadRemoteBitmap(appContext, request.url)
                is ArtworkRequest.Local -> loadLocalBitmap(appContext, request.target)
            }

            if (bitmap == null) {
                throw FileNotFoundException("Artwork not found for $uri")
            }

            writeBitmapToCache(bitmap, cacheFile)
            evictCacheIfNeeded(artDir)

            if (!cacheFile.exists() || cacheFile.length() == 0L) {
                throw FileNotFoundException("Failed to cache artwork for $uri")
            }
            return ParcelFileDescriptor.open(cacheFile, ParcelFileDescriptor.MODE_READ_ONLY)
        }
    }

    private fun verifyCallerAuthorized(appContext: Context) {
        if (Binder.getCallingUid() == Process.myUid()) return
        val caller = callingPackage
        if (caller == appContext.packageName || caller in ALLOWED_CALLERS) return
        throw SecurityException("Unauthorized caller: $caller")
    }

    private fun loadRemoteBitmap(context: Context, rawUrl: String): Bitmap? = runBlocking(Dispatchers.IO) {
        withTimeoutOrNull(REMOTE_TIMEOUT_MS) {
            val canonical = ArtworkKey.parse(rawUrl)
            val targetUrl = canonical?.tierUrl(MAX_IMAGE_DIM) ?: rawUrl
            val loader = context.imageLoader
            val candidates = listOfNotNull(targetUrl, rawUrl.takeIf { it != targetUrl }).distinct()
            for (candidate in candidates) {
                val req = ImageRequest.Builder(context)
                    .data(candidate)
                    .size(MAX_IMAGE_DIM, MAX_IMAGE_DIM)
                    .allowHardware(false)
                    .crossfade(false)
                    .build()
                val result = runCatching { loader.execute(req) }.getOrNull()
                if (result is SuccessResult) {
                    val bmp = (result.drawable as? BitmapDrawable)?.bitmap
                        ?: result.drawable.toBitmap()
                    return@withTimeoutOrNull downscaleIfNeeded(bmp)
                }
            }
            null
        }
    }

    private fun loadLocalBitmap(context: Context, target: String): Bitmap? {
        if (target.startsWith("content://", ignoreCase = true)) {
            val contentUri = Uri.parse(target)
            if (contentUri.authority.equals(AutoArtworkUris.authority(context), ignoreCase = true)) return null
            // First try direct image stream (e.g., MediaStore albumart URI), closing bounds stream first.
            val sampleSize = runCatching {
                context.contentResolver.openInputStream(contentUri)?.use { input ->
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeStream(input, null, bounds)
                    if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                        calculateInSampleSize(bounds.outWidth, bounds.outHeight)
                    } else null
                }
            }.getOrNull()
            if (sampleSize != null) {
                val decoded = runCatching {
                    context.contentResolver.openInputStream(contentUri)?.use { decodeStream ->
                        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                        BitmapFactory.decodeStream(decodeStream, null, opts)
                    }
                }.getOrNull()
                if (decoded != null) return downscaleIfNeeded(decoded)
            }
            // Fallback: embedded audio artwork via MediaMetadataRetriever
            return ArtworkUtils.extractLocalAudioArtworkBitmap(context, target, MAX_IMAGE_DIM)
                ?.let(::downscaleIfNeeded)
        }

        val file = resolveSafeLocalFile(context, target) ?: return null
        if (!file.exists() || !file.isFile) return null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            val opts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight)
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)?.let {
                return downscaleIfNeeded(it)
            }
        }
        return ArtworkUtils.extractLocalAudioArtworkBitmap(context, file.absolutePath, MAX_IMAGE_DIM)
            ?.let(::downscaleIfNeeded)
    }

    private fun resolveSafeLocalFile(context: Context, rawPath: String): File? {
        val path = if (rawPath.startsWith("file://", ignoreCase = true)) {
            Uri.parse(rawPath).path ?: return null
        } else {
            rawPath
        }
        val candidate = runCatching { File(path).canonicalFile }.getOrNull() ?: return null
        val allowedRoots = listOfNotNull(
            context.filesDir,
            context.cacheDir,
            context.noBackupFilesDir,
            context.getExternalFilesDir(null),
            context.externalCacheDir,
        ).mapNotNull { runCatching { it.canonicalFile }.getOrNull() }

        val isInsideAllowedRoot = allowedRoots.any { root ->
            candidate.path == root.path || candidate.path.startsWith(root.path + File.separator)
        }
        return if (isInsideAllowedRoot) candidate else null
    }

    private fun writeBitmapToCache(bitmap: Bitmap, targetFile: File) {
        val tempFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        runCatching {
            FileOutputStream(tempFile).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            }
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
        }.onFailure {
            tempFile.delete()
        }
    }

    private fun evictCacheIfNeeded(dir: File) = synchronized(evictLock) {
        val files = dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") } ?: return
        var totalBytes = files.sumOf { it.length() }
        if (totalBytes <= MAX_CACHE_BYTES) return
        val sortedOldestFirst = files.sortedBy { it.lastModified() }
        for (file in sortedOldestFirst) {
            if (totalBytes <= MAX_CACHE_BYTES) break
            val len = file.length()
            if (file.delete()) {
                totalBytes -= len
            }
        }
    }

    private fun calculateInSampleSize(width: Int, height: Int): Int {
        var inSampleSize = 1
        while (width / inSampleSize > MAX_IMAGE_DIM * 2 || height / inSampleSize > MAX_IMAGE_DIM * 2) {
            inSampleSize *= 2
        }
        return inSampleSize
    }

    private fun downscaleIfNeeded(bitmap: Bitmap): Bitmap {
        val maxSide = maxOf(bitmap.width, bitmap.height)
        if (maxSide <= MAX_IMAGE_DIM) return bitmap
        val scale = MAX_IMAGE_DIM.toFloat() / maxSide.toFloat()
        val newW = (bitmap.width * scale).toInt().coerceAtLeast(1)
        val newH = (bitmap.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, newW, newH, true)
    }

    private fun sha256Hex(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
