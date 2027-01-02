package com.varun.obsidian.core.download

import com.varun.obsidian.core.utils.ObsidianLog
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
import com.varun.obsidian.core.data.lyrics.LyricLine
import com.varun.obsidian.core.data.lyrics.LyricsRepository
import com.varun.obsidian.core.data.local.DownloadEntity
import com.varun.obsidian.core.data.local.DownloadState
import com.varun.obsidian.core.data.local.UserPreferencesManager
import com.varun.obsidian.core.data.repository.DownloadRepository
import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.core.music.TrackLinks
import com.varun.obsidian.core.playback.StreamContainer
import com.varun.obsidian.core.sources.TrackMatcher
import com.varun.obsidian.core.utils.ArtworkUtils
import com.varun.obsidian.core.utils.CatalogTrackMetadata
import com.varun.obsidian.core.utils.CropLetterboxTransformation
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DownloadManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val downloadRepository: DownloadRepository,
    private val audioStreamRepository: AudioStreamRepository,
    private val userPreferencesManager: UserPreferencesManager,
    private val musicServiceLazy: dagger.Lazy<MusicService>,
) {
    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
        .protocols(listOf(okhttp3.Protocol.HTTP_2, okhttp3.Protocol.HTTP_1_1))
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private class WifiOnlyAbortedException : IllegalStateException("Wi-Fi only downloads enabled on cellular network")
    private class InsufficientStorageException : IllegalStateException("Insufficient free storage for download")

    private data class FetchedArtwork(
        val localFileUri: String,
        val embedded: EmbeddedArtwork,
    )

    private data class EnrichedDownloadBundle(
        val targetMeta: TrackMatcher.Target? = null,
        val trackLinks: TrackLinks? = null,
        val catalogMeta: CatalogTrackMetadata? = null,
        val fetchedLyrics: String = "",
        val artwork: FetchedArtwork? = null,
        val preferredArtworkUrl: String = "",
    )

    private data class PendingDownloadRequest(
        val videoId: String,
        val title: String,
        val artist: String,
        val thumbnailUrl: String,
        val playlistName: String,
        val metadata: DownloadTrackMetadata?,
        val folderId: Long,
        val onComplete: suspend () -> Unit,
    )

    private data class TransferOutcome(
        val success: Boolean,
        val stagedFile: File? = null,
        val extension: String = "m4a",
        val mimeType: String = "audio/mp4",
        val terminalRejected: Boolean = false,
        val wifiOnlyAborted: Boolean = false,
        val usedStream: com.varun.obsidian.core.sources.SourceStream? = null,
    )

    private data class ResolvedDownloadSource(
        val stream: com.varun.obsidian.core.sources.SourceStream?,
        val manifestFallback: com.varun.obsidian.core.sources.SourceStream?,
    )

    private val queueManager = DownloadQueueManager<PendingDownloadRequest>()
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activeCalls = ConcurrentHashMap<String, okhttp3.Call>()
    private val safDirMutex = Mutex()
    private val safDirCache = ConcurrentHashMap<String, DocumentFile>()
    @Volatile
    private var lastMeteredToastAtMs = 0L
    @Volatile
    private var lastStorageToastAtMs = 0L

    init {
        activeInstance = this
    }

    private suspend fun ensureStorageHeadroom(expectedBytes: Long = 0L) {
        val stageAvail = runCatching { context.cacheDir.usableSpace }.getOrDefault(Long.MAX_VALUE)
        val targetAvail = runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
                .let { if (it.exists()) it.usableSpace else context.filesDir.usableSpace }
        }.getOrDefault(context.filesDir.usableSpace)
        if (!com.varun.obsidian.ImageCacheBudget.hasDownloadStorageHeadroom(stageAvail, targetAvail, expectedBytes)) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (lastStorageToastAtMs == 0L || now - lastStorageToastAtMs >= 8_000L) {
                lastStorageToastAtMs = now
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Low device storage. Free at least 128 MB before downloading.", Toast.LENGTH_LONG).show()
                }
            }
            throw InsufficientStorageException()
        }
    }

    fun cancelDownload(videoId: String) {
        downloadScope.launch {
            cancelDownloadAndAwait(videoId, deleteDbRow = true)
        }
    }

    /**
     * Cancels any active transfer for [videoId] and awaits job teardown so open
     * file/SAF streams are closed before callers unlink files on storage.
     */
    suspend fun cancelDownloadAndAwait(videoId: String, deleteDbRow: Boolean = true) {
        val removedFromQueue = queueManager.removeQueued(videoId)
        activeCalls.remove(videoId)?.cancel()
        val activeJob = activeJobs[videoId]
        if (activeJob != null) {
            runCatching { withTimeoutOrNull(2_000L) { activeJob.cancelAndJoin() } }
        }
        if (deleteDbRow && (removedFromQueue || (activeJob != null && activeJob.isCompleted))) {
            downloadRepository.discardCancelledDownload(videoId)
        }
        pumpQueue()
    }

    fun invalidateSafFolderCache(playlistName: String? = null) {
        if (playlistName.isNullOrBlank()) {
            safDirCache.clear()
            return
        }
        val clean = sanitizeFilename(playlistName)
        safDirCache.keys.removeAll { it.endsWith("|$clean") || it.endsWith("|") }
    }

    private fun sanitizeFilename(name: String): String {
        return name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().takeUnless { it.isBlank() || it == "." || it == ".." } ?: "Untitled"
    }

    private fun getOrCreateDirectory(parent: DocumentFile, name: String): DocumentFile? {
        return parent.findFile(name)?.takeIf { it.isDirectory } ?: parent.createDirectory(name)
    }

    private suspend fun resolveSafTargetDocument(
        customTreeUriStr: String,
        cleanPlaylistName: String,
        audioFileName: String,
        audioMimeType: String,
    ): DocumentFile? = safDirMutex.withLock {
        val dirKey = "$customTreeUriStr|$cleanPlaylistName"
        val cachedDir = safDirCache[dirKey]?.takeIf { runCatching { it.exists() && it.isDirectory }.getOrDefault(false) }
        val playlistDir = cachedDir ?: run {
            val treeUri = Uri.parse(customTreeUriStr)
            val rootDoc = runCatching { DocumentFile.fromTreeUri(context, treeUri) }.getOrNull()
                ?: return@withLock null
            val obsidianDirKey = "$customTreeUriStr|"
            val obsidianDir = safDirCache[obsidianDirKey]?.takeIf {
                runCatching { it.exists() && it.isDirectory }.getOrDefault(false)
            } ?: getOrCreateDirectory(rootDoc, "Obsidian Music")?.also { safDirCache[obsidianDirKey] = it }
                ?: return@withLock null
            val resolvedPlaylistDir = getOrCreateDirectory(obsidianDir, cleanPlaylistName)
                ?: return@withLock null
            safDirCache[dirKey] = resolvedPlaylistDir
            resolvedPlaylistDir
        }

        // Never truncate or clean up an existing document with the same artist and title.
        playlistDir.createFile(audioMimeType, audioFileName)
    }

    private class Publication {
        var file: File? = null
        var uri: Uri? = null
    }

    private fun verifyPublishedLength(uri: Uri, expected: Long) {
        val actual = context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { fd ->
            fd.length.takeIf { it >= 0L } ?: fd.createInputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (total <= expected) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                }
                total
            }
        }
        check(isVerifiedCopy(expected, actual)) { "Incomplete audio destination" }
    }

    private suspend fun normalizeCoverArtworkBytes(rawBytes: ByteArray): EmbeddedArtwork? {
        if (rawBytes.isEmpty()) return null
        val decoded = runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts)
            val maxDim = maxOf(opts.outWidth, opts.outHeight)
            val sampleSize = if (maxDim > 2800) {
                Integer.highestOneBit(maxDim / 1400).coerceAtLeast(1)
            } else 1
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
        }.getOrNull() ?: return null

        var cropped: Bitmap = decoded
        var scaled: Bitmap = decoded
        return try {
            cropped = runCatching {
                CropLetterboxTransformation().transform(decoded, coil.size.Size.ORIGINAL)
            }.getOrDefault(decoded)
            val maxEdge = 1400
            val w = cropped.width.coerceAtLeast(1)
            val h = cropped.height.coerceAtLeast(1)
            scaled = if (w > maxEdge || h > maxEdge) {
                val ratio = minOf(maxEdge.toFloat() / w.toFloat(), maxEdge.toFloat() / h.toFloat())
                val tw = (w * ratio).toInt().coerceAtLeast(1)
                val th = (h * ratio).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(cropped, tw, th, true)
            } else {
                cropped
            }
            val finalW = scaled.width
            val finalH = scaled.height
            val baos = java.io.ByteArrayOutputStream()
            val ok = scaled.compress(Bitmap.CompressFormat.JPEG, 92, baos)
            if (!ok) null else EmbeddedArtwork(bytes = baos.toByteArray(), mimeType = "image/jpeg", width = finalW, height = finalH)
        } finally {
            if (scaled !== cropped && !scaled.isRecycled) runCatching { scaled.recycle() }
            if (cropped !== decoded && !cropped.isRecycled) runCatching { cropped.recycle() }
            if (!decoded.isRecycled) runCatching { decoded.recycle() }
        }
    }

    private suspend fun enrichTrackMetadataAndArtwork(
        videoId: String,
        rawTitle: String,
        rawArtist: String,
        thumbnailUrl: String,
        callerMeta: DownloadTrackMetadata?,
    ): EnrichedDownloadBundle = withContext(Dispatchers.IO) {
        val targetMeta = audioStreamRepository.getTarget(videoId)
        val initialAlbumHint = AudioTagWriter.sanitizeText(callerMeta?.album)
            .ifBlank { AudioTagWriter.sanitizeText(targetMeta?.album) }

        val trackLinks = if (
            AudioStreamRepository.isValidYouTubeVideoId(videoId) &&
            DownloadMetadataResolver.needsRemoteTrackLinks(rawTitle, rawArtist, initialAlbumHint)
        ) {
            runCatching {
                withTimeoutOrNull(2_500L) { musicServiceLazy.get().getTrackLinks(videoId) }
            }.getOrNull()
        } else {
            null
        }

        val hintArtist = trackLinks?.artist
            ?.let(DownloadMetadataResolver::cleanDisplayArtist)
            ?.takeUnless(DownloadMetadataResolver::isWeakArtist)
            ?: DownloadMetadataResolver.cleanDisplayArtist(rawArtist)
                .takeUnless(DownloadMetadataResolver::isWeakArtist)
            ?: DownloadMetadataResolver.cleanDisplayArtist(targetMeta?.artist).orEmpty()

        val hintTitle = trackLinks?.title
            ?.takeIf { it.isNotBlank() && !rawTitle.contains("slowed", true) && !rawTitle.contains("remix", true) }
            ?.let { DownloadMetadataResolver.cleanDisplayTitle(it, hintArtist) }
            ?: DownloadMetadataResolver.cleanDisplayTitle(rawTitle, hintArtist)
                .ifBlank { DownloadMetadataResolver.cleanDisplayTitle(targetMeta?.title.orEmpty(), hintArtist) }

        val hintAlbum = initialAlbumHint.ifBlank { AudioTagWriter.sanitizeText(trackLinks?.albumName) }
        val durationSec = targetMeta?.durationSec?.takeIf { it > 0 }
        val durationMs = (durationSec ?: 0) * 1000L

        coroutineScope {
            val catalogDeferred = if (hintTitle.isNotBlank()) {
                async {
                    runCatching {
                        withTimeoutOrNull(4_000L) {
                            ArtworkUtils.fetchVerifiedCatalogMetadata(
                                title = hintTitle,
                                artist = hintArtist,
                                albumHint = hintAlbum,
                                durationSec = durationSec,
                            )
                        }
                    }.getOrNull()
                }
            } else {
                null
            }

            val lyricsDeferred = if (AudioTagWriter.sanitizeText(callerMeta?.lyrics).isBlank() && hintTitle.isNotBlank()) {
                async {
                    runCatching {
                        withTimeoutOrNull(3_000L) {
                            LyricsRepository.lyrics(
                                videoId = videoId,
                                title = hintTitle,
                                artist = hintArtist,
                                durationMs = durationMs,
                                album = hintAlbum.ifBlank { null },
                            )?.lines?.let(DownloadMetadataResolver::formatLyricsForTag).orEmpty()
                        }
                    }.getOrNull().orEmpty()
                }
            } else {
                null
            }

            val catalogMeta = catalogDeferred?.await()
            val artwork = fetchAndSaveArtwork(
                videoId = videoId,
                studioUrl = catalogMeta?.artworkUrl,
                thumbnailUrl = thumbnailUrl,
            )
            val fetchedLyrics = lyricsDeferred?.await().orEmpty()
            val preferredArtworkUrl = catalogMeta?.artworkUrl
                ?.let { ArtworkUtils.getUltraArtworkUrl(it) ?: it }
                ?.takeIf { it.isNotBlank() }
                ?: thumbnailUrl

            EnrichedDownloadBundle(
                targetMeta = targetMeta,
                trackLinks = trackLinks,
                catalogMeta = catalogMeta,
                fetchedLyrics = fetchedLyrics,
                artwork = artwork,
                preferredArtworkUrl = preferredArtworkUrl,
            )
        }
    }

    private suspend fun downloadAndSaveArtwork(
        videoId: String,
        thumbnailUrl: String,
        title: String = "",
        artist: String = ""
    ): FetchedArtwork? = withContext(Dispatchers.IO) {
        if (thumbnailUrl.isNotBlank()) {
            fetchAndSaveArtwork(videoId = videoId, studioUrl = null, thumbnailUrl = thumbnailUrl)?.let {
                return@withContext it
            }
        }
        val studioUrl = if (title.isNotBlank()) {
            runCatching {
                withTimeoutOrNull(4_000L) {
                    ArtworkUtils.fetchStudioArtworkUrl(title, artist)
                }
            }.getOrNull()
        } else {
            null
        }
        fetchAndSaveArtwork(videoId = videoId, studioUrl = studioUrl, thumbnailUrl = thumbnailUrl)
    }

    private suspend fun fetchAndSaveArtwork(
        videoId: String,
        studioUrl: String?,
        thumbnailUrl: String,
    ): FetchedArtwork? = withContext(Dispatchers.IO) {
        val candidates = linkedSetOf<String>()
        if (thumbnailUrl.isNotBlank()) {
            com.varun.obsidian.core.artwork.ArtworkKey.parse(thumbnailUrl)?.playerUrl()
                ?.takeIf { it.isNotBlank() }?.let { candidates.add(it) }
            ArtworkUtils.getUltraArtworkUrl(thumbnailUrl)?.takeIf { it.isNotBlank() }?.let { ultra ->
                candidates.add(ultra)
                if (ultra.contains("maxresdefault.jpg")) {
                    candidates.add(ultra.replace("maxresdefault.jpg", "sddefault.jpg"))
                    candidates.add(ultra.replace("maxresdefault.jpg", "hqdefault.jpg"))
                } else if (ultra.contains("sddefault.jpg")) {
                    candidates.add(ultra.replace("sddefault.jpg", "hqdefault.jpg"))
                }
            }
            ArtworkUtils.getFastThumbnailUrl(thumbnailUrl, 720)?.takeIf { it.isNotBlank() }?.let { candidates.add(it) }
            candidates.add(thumbnailUrl)
        }
        if (!studioUrl.isNullOrBlank()) {
            ArtworkUtils.getUltraArtworkUrl(studioUrl)?.takeIf { it.isNotBlank() }?.let { candidates.add(it) }
            ArtworkUtils.getFastThumbnailUrl(studioUrl, 1000)?.takeIf { it.isNotBlank() }?.let { candidates.add(it) }
            candidates.add(studioUrl)
        }
        if (candidates.isEmpty()) return@withContext null

        val artworkDir = File(context.filesDir, "download_artwork").apply { mkdirs() }
        val artworkFile = File(artworkDir, "${sanitizeFilename(videoId)}.jpg")
        val tempFile = File(artworkDir, "${sanitizeFilename(videoId)}.jpg.tmp")

        for (candidateUrl in candidates) {
            ensureActive()
            if (!isDownloadHttpUrl(candidateUrl)) continue
            try {
                val request = Request.Builder()
                    .url(candidateUrl)
                    .header("User-Agent", DEFAULT_USER_AGENT)
                    .build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful || response.body == null) return@use
                    val contentType = response.header("Content-Type").orEmpty()
                    if (contentType.startsWith("text/", ignoreCase = true)) return@use
                    val maxBytes = 12L * 1024 * 1024
                    if (response.body!!.contentLength() > maxBytes) return@use
                    val rawBytes = response.peekBody(maxBytes + 1).bytes()
                    if (rawBytes.size > maxBytes) return@use
                    val normalized = normalizeCoverArtworkBytes(rawBytes) ?: return@use
                    if (normalized.bytes.isNotEmpty()) {
                        FileOutputStream(tempFile).use { it.write(normalized.bytes) }
                        if (tempFile.length() > 0) {
                            if (artworkFile.exists()) artworkFile.delete()
                            if (tempFile.renameTo(artworkFile) || artworkFile.exists()) {
                                return@withContext FetchedArtwork(
                                    localFileUri = Uri.fromFile(artworkFile).toString(),
                                    embedded = normalized
                                )
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                ObsidianLog.w("DownloadManager", "Artwork candidate fetch failed: ${ObsidianLog.describe(e)}")
            } finally {
                if (tempFile.exists()) tempFile.delete()
            }
        }
        null
    }

    private suspend fun publishStagedAudioToDestination(
        stagedFile: File,
        cleanPlaylistName: String,
        audioFileName: String,
        audioMimeType: String,
        metadata: DownloadTrackMetadata,
        customTreeUriStr: String?,
        publication: Publication,
    ): String? = withContext(Dispatchers.IO) {
        if (!stagedFile.exists() || stagedFile.length() <= 0L) return@withContext null

        // 1. User-configured SAF directory
        if (!customTreeUriStr.isNullOrBlank()) {
            val resolvedDoc = resolveSafTargetDocument(
                customTreeUriStr = customTreeUriStr,
                cleanPlaylistName = cleanPlaylistName,
                audioFileName = audioFileName,
                audioMimeType = audioMimeType,
            ) ?: error("Download folder is unavailable. Check folder access.")
            publication.uri = resolvedDoc.uri
            context.contentResolver.openOutputStream(resolvedDoc.uri, "wt")?.use { out ->
                stagedFile.inputStream().use { input -> input.copyTo(out, bufferSize = 64 * 1024) }
            } ?: error("Cannot open SAF output stream")
            verifyPublishedLength(resolvedDoc.uri, stagedFile.length())
            return@withContext resolvedDoc.uri.toString()
        }

        // 2. Public MediaStore Audio on Android Q+ so external players & system media library detect it cleanly
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val relativePath = "${Environment.DIRECTORY_MUSIC}/Obsidian Music/$cleanPlaylistName/"
            val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, audioFileName)
                put(MediaStore.MediaColumns.MIME_TYPE, audioMimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.Audio.Media.TITLE, metadata.title)
                put(MediaStore.Audio.Media.ARTIST, metadata.artist)
                if (metadata.album.isNotBlank()) {
                    put(MediaStore.Audio.Media.ALBUM, metadata.album)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val effectiveAlbumArtist = metadata.albumArtist.ifBlank { metadata.artist }
                    if (effectiveAlbumArtist.isNotBlank()) {
                        put(MediaStore.Audio.Media.ALBUM_ARTIST, effectiveAlbumArtist)
                    }
                    if (metadata.genre.isNotBlank()) {
                        put(MediaStore.Audio.Media.GENRE, metadata.genre)
                    }
                    if (metadata.composer.isNotBlank()) {
                        put(MediaStore.Audio.Media.COMPOSER, metadata.composer)
                    }
                    metadata.discNumber?.takeIf { it > 0 }?.let { dsc ->
                        val totalD = metadata.totalDiscs?.takeIf { it > 0 }
                        put(MediaStore.Audio.Media.DISC_NUMBER, if (totalD != null) "$dsc/$totalD" else dsc.toString())
                    }
                    metadata.trackNumber?.takeIf { it > 0 }?.let { trk ->
                        val totalT = metadata.totalTracks?.takeIf { it > 0 }
                        put(MediaStore.Audio.Media.CD_TRACK_NUMBER, if (totalT != null) "$trk/$totalT" else trk.toString())
                    }
                }
                AudioTagWriter.extractYear(metadata.year).toIntOrNull()?.let {
                    put(MediaStore.Audio.Media.YEAR, it)
                }
                DownloadMetadataResolver.encodeMediaStoreTrackNumber(metadata.trackNumber, metadata.discNumber)?.let {
                    put(MediaStore.Audio.Media.TRACK, it)
                }
                put(MediaStore.Audio.Media.IS_MUSIC, 1)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val mediaUri = runCatching { context.contentResolver.insert(collection, values) }.getOrNull()
            if (mediaUri != null) {
                try {
                    context.contentResolver.openOutputStream(mediaUri, "w")?.use { out ->
                        stagedFile.inputStream().use { input -> input.copyTo(out, bufferSize = 64 * 1024) }
                    } ?: throw IllegalStateException("Cannot open MediaStore output stream")
                    val publishValues = ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }
                    verifyPublishedLength(mediaUri, stagedFile.length())
                    check(context.contentResolver.update(mediaUri, publishValues, null, null) == 1) {
                        "MediaStore did not publish the download"
                    }
                    publication.uri = mediaUri
                    // Best-effort filesystem path scan for immediate third-party gallery/player visibility
                    runCatching {
                        context.contentResolver.query(
                            mediaUri,
                            arrayOf(MediaStore.MediaColumns.DATA),
                            null,
                            null,
                            null
                        )?.use { cursor ->
                            if (cursor.moveToFirst()) {
                                val filePath = cursor.getString(0)
                                if (!filePath.isNullOrBlank()) {
                                    MediaScannerConnection.scanFile(context, arrayOf(filePath), arrayOf(audioMimeType), null)
                                }
                            }
                        }
                    }
                    return@withContext mediaUri.toString()
                } catch (e: Exception) {
                    runCatching { context.contentResolver.delete(mediaUri, null, null) }
                    ObsidianLog.w("DownloadManager", "MediaStore publish failed; falling back to app storage: ${e.message}")
                }
            }
        }

        // 3. Pre-Q shared Music directory (or app-private fallback if external public write fails)
        val publicDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            "Obsidian Music/$cleanPlaylistName"
        )
        val targetDir = if (runCatching { (publicDir.exists() || publicDir.mkdirs()) && publicDir.canWrite() }.getOrDefault(false)) {
            publicDir
        } else {
            File(File(context.filesDir, "Obsidian Music").apply { mkdirs() }, cleanPlaylistName).apply { mkdirs() }
        }
        var destFile = File(targetDir, audioFileName)
        var suffix = 1
        while (!destFile.createNewFile()) {
            destFile = File(targetDir, "${audioFileName.substringBeforeLast('.')} (${suffix++}).${audioFileName.substringAfterLast('.')}")
        }
        publication.file = destFile
        stagedFile.inputStream().use { input ->
            FileOutputStream(destFile).use { out -> input.copyTo(out, bufferSize = 64 * 1024) }
        }
        check(isVerifiedCopy(stagedFile.length(), destFile.length())) { "Incomplete local audio write" }
        if (destFile.absolutePath.startsWith(publicDir.absolutePath)) {
            runCatching {
                MediaScannerConnection.scanFile(context, arrayOf(destFile.absolutePath), arrayOf(audioMimeType), null)
            }
        }
        destFile.absolutePath
    }

    fun startDownload(
        videoId: String,
        title: String,
        artist: String,
        thumbnailUrl: String,
        playlistName: String = "Downloads",
        metadata: DownloadTrackMetadata? = null,
        folderId: Long,
        bypassRejectedCooldown: Boolean = false,
        onComplete: suspend () -> Unit = {}
    ) {
        if (videoId.isBlank()) {
            downloadScope.launch { runCatching { onComplete() } }
            return
        }
        val nowMs = System.currentTimeMillis()
        if (!bypassRejectedCooldown && isRejectedCooldownActive(rejectedCooldowns[videoId], nowMs)) {
            ObsidianLog.d("DownloadManager", "Skipping download for $videoId during 403 cooldown")
            downloadScope.launch {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Download temporarily paused after server refusal. Try again shortly.", Toast.LENGTH_SHORT).show()
                }
                runCatching { onComplete() }
            }
            return
        }
        val request = PendingDownloadRequest(
            videoId = videoId,
            title = title,
            artist = artist,
            thumbnailUrl = thumbnailUrl,
            playlistName = playlistName,
            metadata = metadata,
            folderId = folderId,
            onComplete = onComplete,
        )
        val enqueued = queueManager.enqueue(DownloadQueueManager.Entry(videoId, folderId, request))
        if (!enqueued) {
            return
        }
        // Register PENDING row immediately so every queued playlist shows accurate status in the UI.
        downloadScope.launch {
            runCatching {
                if (downloadRepository.isFolderMember(folderId, videoId)) {
                    val existing = downloadRepository.getDownloadSync(videoId)
                    if (existing == null || existing.status != DownloadState.COMPLETED.name) {
                        downloadRepository.insertDownload(
                            folderId,
                            DownloadEntity(
                                videoId = videoId,
                                title = title,
                                artist = artist,
                                thumbnailUrl = thumbnailUrl,
                                status = DownloadState.PENDING.name,
                            ),
                        )
                    }
                }
            }
            pumpQueue()
        }
    }

    private fun pumpQueue() {
        val metered = userPreferencesManager.meteredConnection
        while (true) {
            val next = queueManager.pollNext(metered) ?: break
            launchQueuedDownload(next.payload)
        }
    }

    private fun launchQueuedDownload(req: PendingDownloadRequest) {
        val videoId = req.videoId
        val job = downloadScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            executeDownloadRequest(req)
        }
        val owner = activeJobs.putIfAbsent(videoId, job) ?: job
        if (owner !== job) {
            job.cancel()
            return
        }
        owner.invokeOnCompletion {
            activeJobs.remove(videoId, owner)
            queueManager.markFinished(videoId)
            downloadScope.launch {
                runCatching { req.onComplete() }.onFailure {
                    ObsidianLog.w("DownloadManager", "Unable to reconcile download folder", it)
                }
                pumpQueue()
            }
        }
        owner.start()
    }

    private fun showWifiOnlyToastIfNeeded() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastMeteredToastAtMs == 0L || now - lastMeteredToastAtMs >= 5_000L) {
            lastMeteredToastAtMs = now
            downloadScope.launch(Dispatchers.Main) {
                Toast.makeText(context, "Download over Wi-Fi only is enabled. Connect to Wi-Fi to download.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun applyDownloadClientCooldowns(videoId: String) {
        val cooledDown = queueManager.cooledDownClientTags()
        if (cooledDown.isEmpty()) return
        for (tag in cooledDown) {
            com.varun.obsidian.core.sources.YouTubeInnertubeResolver.excludeClientForTrack(videoId, tag)
        }
        ObsidianLog.d("DownloadManager", "Skipping cooled-down download clients $cooledDown for $videoId")
    }

    private suspend fun executeDownloadRequest(req: PendingDownloadRequest) {
        val videoId = req.videoId
        val publication = Publication()
        var registered = false
        var stagedRawFile: File? = null
        var stagedTaggedFile: File? = null
        var transferCommitted = false
        var wifiOnlyAborted = false
        try {
            if (!downloadRepository.isFolderMember(req.folderId, videoId)) return
            val local = AudioStreamRepository.isLocalMediaId(videoId)
            val existingDownload = downloadRepository.getDownloadSync(videoId)
            if (existingDownload != null && existingDownload.status == DownloadState.COMPLETED.name &&
                downloadRepository.resolveValidLocalUri(existingDownload.localFilePath) != null
            ) {
                val existingArt = downloadRepository.resolveValidLocalUri(existingDownload.localArtworkPath)
                transferCommitted = true
                if (!local && userPreferencesManager.downloadsAllowedNow && existingArt == null &&
                    (req.thumbnailUrl.isNotBlank() || req.title.isNotBlank())
                ) {
                    downloadAndSaveArtwork(videoId, req.thumbnailUrl, req.title, req.artist)?.let { repairedArt ->
                        downloadRepository.updateArtworkPath(videoId, repairedArt.localFileUri)
                    }
                }
                return
            }

            if (!local && !userPreferencesManager.downloadsAllowedNow) {
                showWifiOnlyToastIfNeeded()
                ObsidianLog.w("DownloadManager", "Download blocked for $videoId: Wi-Fi only downloads enabled on metered network")
                wifiOnlyAborted = true
                registered = true
                return
            }

            val entity = DownloadEntity(
                videoId = videoId,
                title = req.title,
                artist = req.artist,
                thumbnailUrl = req.thumbnailUrl,
                status = DownloadState.PENDING.name,
            )
            registered = true
            downloadRepository.insertDownload(req.folderId, entity)
            ensureStorageHeadroom()

            downloadRepository.updateProgress(videoId, 0f, DownloadState.DOWNLOADING.name)
            val target = TrackMatcher.Target(title = req.title, artist = req.artist)
            val quality = userPreferencesManager.downloadQuality
            val wantsLossless = quality.keepsLossless

            if (!local) {
                applyDownloadClientCooldowns(videoId)
            }

            val resolved = resolveDownloadSource(videoId, target, quality, wantsLossless)
            val outcome = transferAudioWithFallbacks(
                req = req,
                target = target,
                quality = quality,
                wantsLossless = wantsLossless,
                local = local,
                resolved = resolved,
            )
            stagedRawFile = outcome.stagedFile
            if (outcome.wifiOnlyAborted) {
                wifiOnlyAborted = true
                return
            }
            if (!outcome.success && outcome.terminalRejected) {
                if (rejectedCooldowns.size >= 128) rejectedCooldowns.clear()
                rejectedCooldowns[videoId] = System.currentTimeMillis() + REJECTED_403_COOLDOWN_MS
                throw java.io.IOException("Stream URL was rejected (HTTP 403) after re-extracting. Retry later.")
            } else if (outcome.success) {
                rejectedCooldowns.remove(videoId)
                outcome.usedStream?.url?.let { usedUrl ->
                    com.varun.obsidian.core.sources.YouTubeInnertubeResolver.clientTagOfStreamUrl(usedUrl)
                        ?.let(queueManager::recordClientSuccess)
                }
            }

            val rawFile = stagedRawFile
            check(outcome.success && rawFile != null && hasAudioHeader(rawFile)) { "Missing or invalid audio data" }

            var resolvedExtension = outcome.extension
            var resolvedMimeType = outcome.mimeType
            val sniffed = sniffContainerFromFile(rawFile, statedCodec = outcome.usedStream?.format?.codec)
            if (sniffed is SniffResult.Audio) {
                resolvedExtension = sniffed.extension
                resolvedMimeType = sniffed.mimeType
            }
            downloadRepository.updateProgress(videoId, 0.96f, DownloadState.DOWNLOADING.name)

            // Fetch metadata/lyrics/artwork AFTER audio download finishes so slow connections never stall audio.
            val enrichment = if (local) {
                EnrichedDownloadBundle(preferredArtworkUrl = req.thumbnailUrl)
            } else {
                runCatching {
                    withTimeoutOrNull(8_000L) {
                        enrichTrackMetadataAndArtwork(
                            videoId = videoId,
                            rawTitle = req.title,
                            rawArtist = req.artist,
                            thumbnailUrl = req.thumbnailUrl,
                            callerMeta = req.metadata,
                        )
                    }
                }.getOrNull() ?: EnrichedDownloadBundle(
                    targetMeta = audioStreamRepository.getTarget(videoId),
                    preferredArtworkUrl = req.thumbnailUrl,
                )
            }

            val cleanPlaylistName = sanitizeFilename(req.playlistName.ifBlank { "Downloads" })
            val finalPathAndMeta = finalizeAndPublishDownload(
                req = req,
                rawFile = rawFile,
                local = local,
                cleanPlaylistName = cleanPlaylistName,
                resolvedExtension = resolvedExtension,
                resolvedMimeType = resolvedMimeType,
                enrichment = enrichment,
                publication = publication,
                onTaggedFileCreated = { stagedTaggedFile = it },
            )
            withContext(NonCancellable) {
                downloadRepository.markCompletedWithMetadata(
                    videoId = videoId,
                    path = finalPathAndMeta.first,
                    artworkPath = enrichment.artwork?.localFileUri,
                    title = finalPathAndMeta.second.title,
                    artist = finalPathAndMeta.second.artist,
                    thumbnailUrl = enrichment.preferredArtworkUrl,
                )
                transferCommitted = true
            }
        } catch (e: WifiOnlyAbortedException) {
            wifiOnlyAborted = true
            ObsidianLog.w("DownloadManager", "Download blocked for $videoId: Wi-Fi only downloads enabled on metered network")
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ObsidianLog.w("DownloadManager", "Download failed: ${ObsidianLog.describe(e)}")
        } finally {
            withContext(NonCancellable) {
                runCatching { stagedRawFile?.delete() }
                runCatching { stagedTaggedFile?.delete() }
                if (!transferCommitted) {
                    runCatching { publication.file?.delete() }
                    publication.uri?.let { uri ->
                        runCatching {
                            if (DocumentFile.fromSingleUri(context, uri)?.delete() != true) {
                                context.contentResolver.delete(uri, null, null)
                            }
                        }
                    }
                    if (registered) {
                        val terminalState = resolveFailureDownloadStatus(wifiOnlyAborted)
                        runCatching {
                            if (terminalState == DownloadState.PENDING) {
                                downloadRepository.updateProgress(videoId, 0f, DownloadState.PENDING.name)
                            } else {
                                downloadRepository.markFailed(videoId)
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun resolveDownloadSource(
        videoId: String,
        target: TrackMatcher.Target,
        quality: com.varun.obsidian.core.download.DownloadQuality,
        wantsLossless: Boolean,
    ): ResolvedDownloadSource {
        var sourceStream = audioStreamRepository.getStream(
            videoId = videoId,
            target = target,
            forceLossless = wantsLossless,
            downloadQuality = quality,
        )
        var savedManifest: com.varun.obsidian.core.sources.SourceStream? = null
        var manifestFallbackAttempt = 0
        while (sourceStream != null && StreamContainer.isManifest(sourceStream.url) && manifestFallbackAttempt < 3) {
            manifestFallbackAttempt++
            val manifestUrl = sourceStream.url
            if (savedManifest == null && (manifestUrl.contains(".m3u8", ignoreCase = true) ||
                    manifestUrl.contains("mpegurl", ignoreCase = true) ||
                    manifestUrl.contains("hls_playlist", ignoreCase = true))
            ) {
                savedManifest = sourceStream
            }
            audioStreamRepository.markStreamFailed(
                videoId = videoId,
                failedUrl = manifestUrl,
                demoteCodec = true,
                demoteClient = true,
            )
            com.varun.obsidian.core.sources.YouTubeInnertubeResolver.clientTagOfStreamUrl(manifestUrl)?.let { tag ->
                com.varun.obsidian.core.sources.YouTubeInnertubeResolver.excludeClientForTrack(videoId, tag)
            }
            ObsidianLog.w("DownloadManager", "Resolved stream for $videoId is a manifest; trying direct YouTube stream (attempt $manifestFallbackAttempt)")
            sourceStream = audioStreamRepository.getStream(
                videoId = videoId,
                target = target.copy(isDirectYouTube = true),
                forceLossless = false,
                downloadQuality = quality,
            )
            if (sourceStream == null && !audioStreamRepository.hasUntriedYouTubeClient(videoId)) break
        }
        val directStream = sourceStream?.takeUnless { StreamContainer.isManifest(it.url) }
        return ResolvedDownloadSource(stream = directStream, manifestFallback = savedManifest)
    }

    private suspend fun transferAudioWithFallbacks(
        req: PendingDownloadRequest,
        target: TrackMatcher.Target,
        quality: com.varun.obsidian.core.download.DownloadQuality,
        wantsLossless: Boolean,
        local: Boolean,
        resolved: ResolvedDownloadSource,
    ): TransferOutcome {
        val stageDir = File(context.cacheDir, "dl_stage").apply { mkdirs() }
        var activeStream = resolved.stream
        var manifestFallback = resolved.manifestFallback
        var terminalRejected = false
        var lastRawFile: File? = null
        var lastExtension = "m4a"
        var lastMimeType = "audio/mp4"
        var resumeBytesCopied = 0L

        if (activeStream != null) {
            for (attempt in 1..MAX_TRANSFER_ATTEMPTS) {
                val transfer = activeStream ?: break
                val streamUrl = transfer.url
                if (!local && !AudioStreamRepository.isLocalMediaId(streamUrl) &&
                    wantsLossless && transfer.format.isLossless != true && !transfer.format.isDolbyAtmos
                ) {
                    ObsidianLog.w("DownloadManager", "Lossless download fell back to ${transfer.format.summary} for ${req.videoId}")
                }
                val (extension, audioMimeType) = resolveDownloadContainer(transfer.format, streamUrl)
                lastExtension = extension
                lastMimeType = audioMimeType

                val rawStage = lastRawFile ?: File.createTempFile("obs", ".raw.$extension", stageDir)
                lastRawFile = rawStage

                if (AudioStreamRepository.isLocalMediaId(streamUrl)) {
                    val localRes = copyLocalAudioToStage(streamUrl, rawStage, extension, audioMimeType)
                    return TransferOutcome(
                        success = localRes.first,
                        stagedFile = rawStage,
                        extension = localRes.second,
                        mimeType = localRes.third,
                        usedStream = transfer,
                    )
                }
                check(!local && isDownloadHttpUrl(streamUrl)) { "Unsupported audio source" }

                val chunkResult = downloadProgressiveToStage(
                    videoId = req.videoId,
                    transfer = transfer,
                    rawStage = rawStage,
                    startOffset = resumeBytesCopied,
                    wantsLossless = wantsLossless,
                )
                resumeBytesCopied = chunkResult.bytesCopied
                if (chunkResult.wifiOnlyAborted) {
                    return TransferOutcome(success = false, stagedFile = rawStage, wifiOnlyAborted = true)
                }
                if (chunkResult.success) {
                    return TransferOutcome(
                        success = true,
                        stagedFile = rawStage,
                        extension = lastExtension,
                        mimeType = lastMimeType,
                        usedStream = transfer,
                    )
                }
                if (chunkResult.slowNetworkDetected) {
                    queueManager.reportSlowNetwork()
                }
                if (chunkResult.rejected) {
                    terminalRejected = true
                    val refusedCode = if (chunkResult.refusedStatusCode > 0) chunkResult.refusedStatusCode else 403
                    com.varun.obsidian.core.sources.YouTubeInnertubeResolver.clientTagOfStreamUrl(streamUrl)
                        ?.let { tag -> queueManager.recordClientRefusal(tag) }
                    audioStreamRepository.onStreamHttpRefused(
                        url = streamUrl,
                        statusCode = refusedCode,
                        videoIdHint = req.videoId,
                    )
                    runCatching { rawStage.delete() }
                    lastRawFile = null
                    resumeBytesCopied = 0L

                    if (attempt >= MAX_TRANSFER_ATTEMPTS || !audioStreamRepository.hasUntriedYouTubeClient(req.videoId)) {
                        break
                    }
                    applyDownloadClientCooldowns(req.videoId)
                    val fresh = audioStreamRepository.getStream(
                        videoId = req.videoId,
                        target = target.copy(isDirectYouTube = true),
                        forceLossless = false,
                        downloadQuality = quality,
                    )
                    if (fresh == null || fresh.url == streamUrl) break
                    if (StreamContainer.isManifest(fresh.url)) {
                        if (manifestFallback == null) manifestFallback = fresh
                        break
                    }
                    activeStream = fresh
                    terminalRejected = false
                    kotlinx.coroutines.delay(DownloadQueueManager.retryDelayMs(attempt))
                    continue
                }
                if (chunkResult.stopRetry) break
                if (chunkResult.resetPartialFile) {
                    runCatching { rawStage.delete() }
                    lastRawFile = null
                    resumeBytesCopied = 0L
                }
                if (attempt < MAX_TRANSFER_ATTEMPTS) {
                    kotlinx.coroutines.delay(DownloadQueueManager.retryDelayMs(attempt))
                }
            }
        }

        // Fallback: stitch an HLS (.m3u8) manifest stream into a single offline audio file.
        if (manifestFallback != null && !local) {
            runCatching { lastRawFile?.delete() }
            val hlsStage = File.createTempFile("obs", ".raw.m4a", stageDir)
            ObsidianLog.w("DownloadManager", "Falling back to HLS segment download for ${req.videoId}")
            val userAgent = resolveEffectiveUserAgent(manifestFallback.url, manifestFallback.headers)
            val callerJob = kotlinx.coroutines.currentCoroutineContext()[Job]
            val hlsResult = HlsAudioDownloader.downloadToFile(
                client = client,
                manifestUrl = manifestFallback.url,
                headers = manifestFallback.headers,
                outputFile = hlsStage,
                userAgent = userAgent,
                isAllowedNow = { userPreferencesManager.downloadsAllowedNow },
                ensureActive = {
                    if (callerJob?.isActive == false) {
                        throw kotlinx.coroutines.CancellationException()
                    }
                },
                onCallCreated = { call ->
                    if (call != null) activeCalls[req.videoId] = call else activeCalls.remove(req.videoId)
                },
                onProgress = { progress ->
                    downloadRepository.updateProgress(req.videoId, progress, DownloadState.DOWNLOADING.name)
                },
            )
            if (hlsResult.success && hlsStage.length() > 0L) {
                return TransferOutcome(
                    success = true,
                    stagedFile = hlsStage,
                    extension = "m4a",
                    mimeType = "audio/mp4",
                    usedStream = manifestFallback,
                )
            }
            if (hlsResult.errorMessage == "Wi-Fi only") {
                return TransferOutcome(success = false, stagedFile = hlsStage, wifiOnlyAborted = true)
            }
            if (hlsResult.refusedStatusCode > 0) {
                terminalRejected = true
                com.varun.obsidian.core.sources.YouTubeInnertubeResolver.clientTagOfStreamUrl(manifestFallback.url)
                    ?.let { tag -> queueManager.recordClientRefusal(tag) }
            }
            runCatching { hlsStage.delete() }
            ObsidianLog.w("DownloadManager", "HLS fallback failed for ${req.videoId}: ${hlsResult.errorMessage}")
        }

        if (activeStream == null && manifestFallback == null) {
            error("No downloadable audio stream")
        }
        return TransferOutcome(
            success = false,
            stagedFile = lastRawFile,
            extension = lastExtension,
            mimeType = lastMimeType,
            terminalRejected = terminalRejected,
            usedStream = activeStream ?: manifestFallback,
        )
    }

    private suspend fun copyLocalAudioToStage(
        streamUrl: String,
        rawStage: File,
        defaultExt: String,
        defaultMime: String,
    ): Triple<Boolean, String, String> = coroutineScope {
        var resolvedExtension = defaultExt
        var resolvedMimeType = defaultMime
        val source = AudioStreamRepository.toLocalMediaUri(streamUrl)
        val mime = context.contentResolver.getType(source)?.lowercase(java.util.Locale.ROOT)
        when (mime) {
            "audio/mpeg" -> { resolvedExtension = "mp3"; resolvedMimeType = mime }
            "audio/flac", "audio/x-flac" -> { resolvedExtension = "flac"; resolvedMimeType = mime }
            "audio/ogg", "application/ogg" -> { resolvedExtension = "ogg"; resolvedMimeType = "audio/ogg" }
            "audio/aac" -> { resolvedExtension = "aac"; resolvedMimeType = mime }
        }
        context.contentResolver.openAssetFileDescriptor(source, "r")?.use { fd ->
            val expected = fd.length
            fd.createInputStream().use { input ->
                rawStage.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                    }
                }
            }
            check(expected < 0 || isVerifiedCopy(expected, rawStage.length())) { "Incomplete local audio" }
        } ?: error("Local file missing or permission revoked")
        Triple(rawStage.length() > 0, resolvedExtension, resolvedMimeType)
    }

    private data class ChunkDownloadResult(
        val success: Boolean = false,
        val bytesCopied: Long = 0L,
        val rejected: Boolean = false,
        val refusedStatusCode: Int = 0,
        val stopRetry: Boolean = false,
        val wifiOnlyAborted: Boolean = false,
        val slowNetworkDetected: Boolean = false,
        val resetPartialFile: Boolean = false,
    )

    private suspend fun downloadProgressiveToStage(
        videoId: String,
        transfer: com.varun.obsidian.core.sources.SourceStream,
        rawStage: File,
        startOffset: Long,
        wantsLossless: Boolean,
    ): ChunkDownloadResult = coroutineScope {
        val streamUrl = transfer.url
        val clenParam = runCatching { Uri.parse(streamUrl).getQueryParameter("clen")?.toLongOrNull() }.getOrNull()
        val hasCallerRange = transfer.headers.keys.any { it.equals("Range", ignoreCase = true) }
        var currentOutputStream: OutputStream? = null
        var offset = startOffset.coerceAtLeast(0L)
        var bytesCopied = offset
        var rejected = false
        var refusedStatusCode = 0
        var stopRetry = false
        var triedDirectFallback = false
        var slowNetwork = false
        var resetPartial = false

        try {
            val append = offset > 0L && rawStage.exists() && rawStage.length() == offset
            if (!append) {
                offset = 0L
                bytesCopied = 0L
            }
            currentOutputStream = BufferedOutputStream(FileOutputStream(rawStage, append), 64 * 1024)

            var totalBytes = clenParam?.takeIf { it > 0L } ?: -1L
            var useRange = !hasCallerRange
            var lastProgressUpdate = 0L
            var lastReportedProgress = 0f
            val buffer = ByteArray(64 * 1024)

            while (true) {
                ensureActive()
                val requestBuilder = Request.Builder().url(streamUrl)
                val effectiveHeaders = com.varun.obsidian.core.sources.StreamHealthProber
                    .mergeHeadersForProbe(streamUrl, transfer.headers)
                effectiveHeaders.forEach { (name, value) -> requestBuilder.header(name, value) }
                if (effectiveHeaders.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                    requestBuilder.header("User-Agent", resolveEffectiveUserAgent(streamUrl, transfer.headers))
                }
                requestBuilder.header("Accept", "*/*")
                val requestedEnd = if (totalBytes > 0L) {
                    minOf(totalBytes - 1L, offset + DOWNLOAD_RANGE_CHUNK_BYTES - 1L)
                } else {
                    offset + DOWNLOAD_RANGE_CHUNK_BYTES - 1L
                }
                if (useRange) {
                    requestBuilder.header("Range", "bytes=$offset-$requestedEnd")
                }

                val call = client.newCall(requestBuilder.build())
                activeCalls[videoId] = call
                var chunkRead = 0L
                var finishedAll = false
                var retryDirectWithoutRange = false
                try {
                    call.execute().use { response ->
                        if (shouldFallbackDirectWithoutRange(useRange, offset, response.code, triedDirectFallback)) {
                            useRange = false
                            triedDirectFallback = true
                            retryDirectWithoutRange = true
                            return@use
                        }
                        if (!response.isSuccessful || response.body == null) {
                            rejected = isRefusalStatus(response.code)
                            if (rejected) refusedStatusCode = response.code
                            stopRetry = response.header("Retry-After") != null ||
                                (response.code in 400..499 && !rejected)
                            throw java.io.IOException("Unsuccessful response: ${response.code}")
                        }
                        val respContentType = response.header("Content-Type").orEmpty()
                        if (!isAudioResponse(respContentType)) {
                            stopRetry = true
                            resetPartial = true
                            throw java.io.IOException("Unexpected non-audio content type: $respContentType")
                        }

                        val body = response.body!!
                        val isPartial = response.code == 206
                        if (!isPartial && offset > 0L) {
                            resetPartial = true
                            throw java.io.IOException("Server ignored download offset")
                        }
                        if (isPartial) {
                            val total = parseContentRangeTotal(response.header("Content-Range"))
                            if (totalBytes <= 0L && total != null) totalBytes = total
                        } else {
                            useRange = false
                            if (totalBytes <= 0L) totalBytes = body.contentLength()
                        }
                        if (totalBytes > 0L) {
                            ensureStorageHeadroom(totalBytes)
                        }

                        val estimatedTotalBytes = if (totalBytes > 0L) {
                            totalBytes
                        } else {
                            val estimatedSeconds = 210L
                            if (wantsLossless) estimatedSeconds * 100_000L else estimatedSeconds * 22_000L
                        }

                        val chunkStream = body.byteStream()
                        var bytes = chunkStream.read(buffer)
                        while (bytes >= 0) {
                            if (!userPreferencesManager.downloadsAllowedNow) {
                                throw WifiOnlyAbortedException()
                            }
                            ensureActive()
                            if (totalBytes > 0 && bytes > totalBytes - bytesCopied) {
                                resetPartial = true
                                throw java.io.IOException("Unexpected bytes beyond audio length")
                            }
                            currentOutputStream.write(buffer, 0, bytes)
                            bytesCopied += bytes
                            chunkRead += bytes

                            val now = System.currentTimeMillis()
                            if (now - lastProgressUpdate >= 800L) {
                                val rawRatio = bytesCopied.toFloat() / estimatedTotalBytes.toFloat()
                                val progress = if (totalBytes > 0L) {
                                    rawRatio.coerceIn(0.01f, 0.95f)
                                } else {
                                    rawRatio.coerceIn(0.05f, 0.95f)
                                }
                                if (kotlin.math.abs(progress - lastReportedProgress) >= 0.05f || now - lastProgressUpdate >= 2_000L) {
                                    downloadRepository.updateProgress(videoId, progress, DownloadState.DOWNLOADING.name)
                                    lastProgressUpdate = now
                                    lastReportedProgress = progress
                                }
                            }
                            bytes = chunkStream.read(buffer)
                        }

                        if (isPartial) validateRange(response.header("Content-Range"), offset, chunkRead, totalBytes)
                        val expectedChunk = requestedEnd - offset + 1L
                        finishedAll = isTransferComplete(useRange && isPartial, totalBytes, bytesCopied, chunkRead, expectedChunk)
                    }
                } finally {
                    activeCalls.remove(videoId, call)
                }

                if (retryDirectWithoutRange) continue
                offset += chunkRead
                if (finishedAll) break
            }

            currentOutputStream.flush()
            currentOutputStream.close()
            currentOutputStream = null
            val ok = isVerifiedCopy(bytesCopied, rawStage.length())
            if (!ok) {
                resetPartial = true
                throw java.io.IOException("Incomplete audio staging")
            }
            ChunkDownloadResult(success = true, bytesCopied = bytesCopied)
        } catch (e: WifiOnlyAbortedException) {
            try { currentOutputStream?.close() } catch (_: Exception) {}
            ChunkDownloadResult(wifiOnlyAborted = true, bytesCopied = bytesCopied)
        } catch (e: InsufficientStorageException) {
            try { currentOutputStream?.close() } catch (_: Exception) {}
            throw e
        } catch (e: Exception) {
            try { currentOutputStream?.flush() } catch (_: Exception) {}
            try { currentOutputStream?.close() } catch (_: Exception) {}
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (e is java.net.SocketTimeoutException || e is java.io.InterruptedIOException) {
                slowNetwork = true
            }
            ObsidianLog.w("DownloadManager", "Download chunk failed for $videoId at ${bytesCopied}B: ${ObsidianLog.describe(e)}")
            ChunkDownloadResult(
                success = false,
                bytesCopied = bytesCopied,
                rejected = rejected,
                refusedStatusCode = refusedStatusCode,
                stopRetry = stopRetry,
                slowNetworkDetected = slowNetwork,
                resetPartialFile = resetPartial,
            )
        }
    }

    private suspend fun finalizeAndPublishDownload(
        req: PendingDownloadRequest,
        rawFile: File,
        local: Boolean,
        cleanPlaylistName: String,
        resolvedExtension: String,
        resolvedMimeType: String,
        enrichment: EnrichedDownloadBundle,
        publication: Publication,
        onTaggedFileCreated: (File) -> Unit,
    ): Pair<String, DownloadTrackMetadata> = coroutineScope {
        val effectiveMetadata = DownloadMetadataResolver.mergeMetadata(
            videoId = req.videoId,
            rawTitle = req.title,
            rawArtist = req.artist,
            callerMeta = req.metadata,
            targetMeta = enrichment.targetMeta,
            trackLinks = enrichment.trackLinks,
            catalogMeta = enrichment.catalogMeta,
            fetchedLyrics = enrichment.fetchedLyrics,
        )
        val taggedCandidate = File(rawFile.parentFile, "${rawFile.nameWithoutExtension}.tagged.$resolvedExtension")
        onTaggedFileCreated(taggedCandidate)
        ensureActive()
        val embedResult = if (local) TagEmbedResult(false, resolvedExtension, resolvedMimeType)
        else AudioTagWriter.embedMetadataResolvingExtension(
            sourceFile = rawFile,
            extension = resolvedExtension,
            mimeType = resolvedMimeType,
            metadata = effectiveMetadata,
            artwork = enrichment.artwork?.embedded,
            outputFile = taggedCandidate,
        )
        val tagged = embedResult.success && hasAudioHeader(taggedCandidate) && isPlayableAudioFile(taggedCandidate)
        val finalExtension = if (tagged) embedResult.resolvedExtension else resolvedExtension
        val finalMimeType = if (tagged) embedResult.resolvedMimeType else resolvedMimeType
        val fileToPublish = if (tagged) {
            taggedCandidate
        } else {
            runCatching { taggedCandidate.delete() }
            if (!local) ObsidianLog.w("DownloadManager", "Metadata embedding fell back to untagged stream for ${req.videoId} ($resolvedExtension)")
            rawFile
        }
        val finalAudioFileName = DownloadMetadataResolver.buildOutputFileName(
            title = effectiveMetadata.title,
            artist = effectiveMetadata.artist,
            extension = finalExtension,
        )
        ensureActive()
        val finalFilePath = publishStagedAudioToDestination(
            stagedFile = fileToPublish,
            cleanPlaylistName = cleanPlaylistName,
            audioFileName = finalAudioFileName,
            audioMimeType = finalMimeType,
            metadata = effectiveMetadata,
            customTreeUriStr = userPreferencesManager.downloadDirectoryUri,
            publication = publication,
        ).orEmpty()
        ensureActive()
        check(finalFilePath.isNotBlank()) { "No download destination" }
        finalFilePath to effectiveMetadata
    }

    internal companion object {
        @Volatile
        private var activeInstance: DownloadManager? = null
        private val rejectedCooldowns = java.util.concurrent.ConcurrentHashMap<String, Long>()

        /** Clears per-track 403 refusal cooldowns and blocked-client cooldowns when network route changes. */
        fun onNetworkRouteChanged() {
            rejectedCooldowns.clear()
            activeInstance?.queueManager?.onNetworkRouteChanged()
        }

        internal fun isDownloadHttpUrl(value: String): Boolean =
            (value.startsWith("https://", true) || value.startsWith("http://", true)) && value.toHttpUrlOrNull() != null

        internal fun isVerifiedCopy(expected: Long, actual: Long?): Boolean = expected > 0 && expected == actual

        internal sealed interface SniffResult {
            data class Audio(val extension: String, val mimeType: String) : SniffResult
            object Manifest : SniffResult
        }

        private const val SNIFF_BYTES = 512

        internal fun sniffContainer(head: ByteArray, contentType: String = "", statedCodec: String? = null): SniffResult? {
            if (head.isEmpty()) return null
            val type = contentType.lowercase(java.util.Locale.ROOT)
            val text = String(head, Charsets.ISO_8859_1).removePrefix("ï»¿").trimStart()
            if ("mpegurl" in type || text.startsWith("#EXTM3U")) return SniffResult.Manifest
            if ("dash+xml" in type || "<MPD" in text) return SniffResult.Manifest

            fun at(offset: Int, ascii: String): Boolean =
                head.size >= offset + ascii.length &&
                    ascii.indices.all { head[offset + it] == ascii[it].code.toByte() }

            return when {
                at(0, "fLaC") -> SniffResult.Audio("flac", "audio/flac")
                at(0, "RIFF") && at(8, "WAVE") -> SniffResult.Audio("wav", "audio/wav")
                at(0, "FORM") && (at(8, "AIFF") || at(8, "AIFC")) -> SniffResult.Audio("aiff", "audio/aiff")
                at(4, "ftyp") || at(4, "free") || at(4, "mdat") || at(4, "moov") || at(4, "wide") ->
                    SniffResult.Audio("m4a", "audio/mp4")
                at(0, "OggS") -> {
                    val lower = statedCodec.orEmpty().lowercase(java.util.Locale.ROOT)
                    if (lower.contains("opus")) SniffResult.Audio("opus", "audio/opus")
                    else SniffResult.Audio("ogg", "audio/ogg")
                }
                head.size >= 4 && head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() &&
                    head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte() ->
                    SniffResult.Audio("webm", "audio/webm")
                at(0, "ID3") -> {
                    if (statedCodec.equals("aac", ignoreCase = true)) SniffResult.Audio("aac", "audio/aac")
                    else SniffResult.Audio("mp3", "audio/mpeg")
                }
                head.size >= 2 && head[0] == 0x0B.toByte() && head[1] == 0x77.toByte() ->
                    SniffResult.Audio("ac3", "audio/ac3")
                head.size >= 2 && head[0] == 0xAC.toByte() && (head[1] == 0x40.toByte() || head[1] == 0x41.toByte()) ->
                    SniffResult.Audio("ac4", "audio/ac4")
                head.size >= 2 && head[0] == 0xFF.toByte() -> {
                    val second = head[1].toInt() and 0xFF
                    when {
                        // ADTS: 12 sync bits with layer bits strictly 00.
                        second and 0xF6 == 0xF0 -> SniffResult.Audio("aac", "audio/aac")
                        // MPEG audio (MP1/MP2/MP3): 11 sync bits with non-reserved layer bits.
                        second and 0xE0 == 0xE0 && second and 0x06 != 0 -> SniffResult.Audio("mp3", "audio/mpeg")
                        else -> null
                    }
                }
                else -> null
            }
        }

        internal fun sniffContainerFromFile(file: File, contentType: String = "", statedCodec: String? = null): SniffResult? {
            if (file.length() < 16L) return null
            val head = ByteArray(minOf(file.length(), SNIFF_BYTES.toLong()).toInt())
            return runCatching {
                java.io.DataInputStream(file.inputStream()).use { it.readFully(head) }
                sniffContainer(head, contentType, statedCodec)
            }.getOrNull()
        }

        // MIME alone cannot distinguish a binary CDN error page or disguised manifest from audio.
        internal fun hasAudioHeader(file: File): Boolean =
            sniffContainerFromFile(file) is SniffResult.Audio

        // Verifies that a tagged/remuxed file can actually be parsed by Android's media extractor
        // before replacing the healthy untagged staging file.
        private fun isPlayableAudioFile(file: File): Boolean {
            if (!file.exists() || file.length() <= 0L) return false
            val retriever = android.media.MediaMetadataRetriever()
            return try {
                retriever.setDataSource(file.absolutePath)
                val hasAudio = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
                val durationMs = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                hasAudio.equals("yes", ignoreCase = true) || (durationMs != null && durationMs > 0L)
            } catch (e: Exception) {
                ObsidianLog.w("DownloadManager", "Tagged file failed playability check; keeping untagged stream: ${ObsidianLog.describe(e)}")
                false
            } finally {
                runCatching { retriever.release() }
            }
        }

        internal fun isRefusalStatus(code: Int): Boolean = code == 403 || code == 404 || code == 410

        internal fun isAudioResponse(type: String): Boolean {
            val mime = type.substringBefore(';').trim().lowercase(java.util.Locale.ROOT)
            return !mime.contains("mpegurl") && (mime.isEmpty() || mime.startsWith("audio/") ||
                mime in setOf("application/octet-stream", "binary/octet-stream", "application/ogg", "video/mp4", "video/webm"))
        }

        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        const val DOWNLOAD_RANGE_CHUNK_BYTES = 1024L * 1024L
        internal const val MAX_TRANSFER_ATTEMPTS = 5
        internal const val REJECTED_403_COOLDOWN_MS = 30_000L

        internal fun resolveFailureDownloadStatus(wifiOnlyAborted: Boolean): DownloadState =
            if (wifiOnlyAborted) DownloadState.PENDING else DownloadState.FAILED

        internal fun isRejectedCooldownActive(untilMs: Long?, nowMs: Long): Boolean =
            untilMs != null && nowMs < untilMs

        internal fun shouldFallbackDirectWithoutRange(
            useRange: Boolean,
            offset: Long,
            responseCode: Int,
            alreadyTriedDirect: Boolean,
        ): Boolean = useRange && offset == 0L && !alreadyTriedDirect &&
            responseCode in setOf(400, 403, 416, 501)

        internal fun resolveEffectiveUserAgent(streamUrl: String, headers: Map<String, String>): String {
            headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
                ?.takeIf { it.isNotBlank() }?.let { return it }
            val clientUa = com.varun.obsidian.core.sources.YouTubeInnertubeResolver
                .clientHeadersForStreamUrl(streamUrl)["User-Agent"]
            return clientUa?.takeIf { it.isNotBlank() } ?: DEFAULT_USER_AGENT
        }

        private val contentRange = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+|[*])", RegexOption.IGNORE_CASE)

        internal fun validateRange(header: String?, offset: Long, bytes: Long, total: Long) {
            val parts = contentRange.matchEntire(header.orEmpty().trim())?.groupValues
            if (parts == null || parts[1].toLongOrNull() != offset || bytes <= 0 ||
                parts[2].toLongOrNull() != offset + bytes - 1 || total <= 0 || bytes > total - offset ||
                (parts[3] != "*" && parts[3].toLongOrNull() != total)
            ) throw java.io.IOException("Inconsistent audio byte range")
        }

        internal fun isTransferComplete(
            partial: Boolean, total: Long, copied: Long, chunk: Long, requested: Long
        ): Boolean {
            if (chunk <= 0L || (total > 0L && (copied > total || (!partial && copied < total)))) {
                throw java.io.IOException("Incomplete or inconsistent audio download")
            }
            return if (total > 0L) copied == total else !partial || chunk < requested
        }

        internal fun parseContentRangeTotal(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            val totalPart = header.substringAfter('/', "").trim()
            if (totalPart.isEmpty() || totalPart == "*") return null
            return totalPart.toLongOrNull()?.takeIf { it > 0L }
        }

        internal fun resolveDownloadContainer(
            format: com.varun.obsidian.core.sources.StreamFormat,
            streamUrl: String,
        ): Pair<String, String> {
            val lowerCodec = format.codec.orEmpty().lowercase(java.util.Locale.ROOT)
            val path = streamUrl.substringBefore('?').substringBefore('#').lowercase(java.util.Locale.ROOT)
            return when {
                lowerCodec.contains("wav") || lowerCodec.contains("pcm") || lowerCodec.contains("lpcm") || path.endsWith(".wav") ->
                    "wav" to "audio/wav"
                lowerCodec.contains("aiff") || path.endsWith(".aiff") || path.endsWith(".aif") ->
                    "aiff" to "audio/aiff"
                lowerCodec.contains("alac") ->
                    "m4a" to "audio/mp4"
                format.isDolbyAtmos || lowerCodec.contains("eac3") || lowerCodec.contains("ec-3") ||
                    lowerCodec.contains("ac4") || lowerCodec.contains("ac-4") || lowerCodec.contains("ac3") -> when {
                    path.endsWith(".ec3") || path.endsWith(".eac3") -> "eac3" to "audio/eac3"
                    path.endsWith(".ac4") -> "ac4" to "audio/ac4"
                    path.endsWith(".ac3") -> "ac3" to "audio/ac3"
                    else -> "m4a" to "audio/mp4"
                }
                lowerCodec.contains("flac") || path.endsWith(".flac") ->
                    "flac" to "audio/flac"
                lowerCodec.contains("mp3") || lowerCodec.contains("mpeg") || path.endsWith(".mp3") ->
                    "mp3" to "audio/mpeg"
                lowerCodec == "ogg" || lowerCodec.contains("vorbis") || path.endsWith(".ogg") ->
                    "ogg" to "audio/ogg"
                path.endsWith(".opus") || (lowerCodec == "opus" && AudioStreamRepository.isLocalMediaId(streamUrl)) ->
                    "opus" to "audio/opus"
                lowerCodec.contains("opus") || lowerCodec.contains("webm") || path.endsWith(".webm") ->
                    "webm" to "audio/webm"
                format.isLossless == true ->
                    "flac" to "audio/flac"
                else ->
                    "m4a" to "audio/mp4"
            }
        }
    }
}

internal object DownloadMetadataResolver {
    private val TOPIC_SUFFIX_REGEX = Regex("""(?i)\s*-\s*topic\b""")
    private val VEVO_SUFFIX_REGEX = Regex("""(?i)(?<=[A-Za-z0-9])\s*vevo$|\bvevo\b""")
    private val VIDEO_NOISE_REGEX = Regex(
        """(?i)\s*[\(\[\{]\s*(?:official\s*(?:music\s*)?(?:video|audio|lyrics?|visualizer)|lyric(?:s)?\s*video|hd|4k|hq|visualizer|full\s*(?:video\s*)?song)\s*[\)\]\}]"""
    )

    fun isWeakArtist(raw: String?): Boolean {
        val clean = AudioTagWriter.sanitizeText(raw)
        if (clean.isEmpty()) return true
        val lower = clean.lowercase(java.util.Locale.ROOT)
        if (lower == "unknown" || lower == "unknown artist" || lower == "youtube" || lower == "various artists") {
            return true
        }
        return TrackMatcher.isDistributorLabel(clean)
    }

    fun cleanDisplayArtist(raw: String?): String {
        val clean = AudioTagWriter.sanitizeText(raw)
        if (clean.isEmpty()) return ""
        return clean
            .replace(TOPIC_SUFFIX_REGEX, "")
            .replace(VEVO_SUFFIX_REGEX, "")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .trimEnd('-', ',', '&')
            .trim()
    }

    fun cleanDisplayTitle(raw: String?, artistHint: String = ""): String {
        val clean = AudioTagWriter.sanitizeText(raw)
        if (clean.isEmpty()) return ""
        var t = clean.replace(VIDEO_NOISE_REGEX, " ").replace(Regex("""\s+"""), " ").trim()
        if (t.contains(" - ") || t.contains(" – ") || t.contains(" — ") || t.contains(" | ")) {
            val viaMatcher = TrackMatcher.cleanTitle(t, artistHint)
            if (viaMatcher.isNotBlank()) t = viaMatcher
        }
        return t.ifBlank { clean }
    }

    fun needsRemoteTrackLinks(rawTitle: String, rawArtist: String, callerAlbum: String): Boolean {
        if (callerAlbum.isBlank()) return true
        if (isWeakArtist(cleanDisplayArtist(rawArtist))) return true
        if (rawArtist.contains("- Topic", ignoreCase = true) || rawArtist.contains("vevo", ignoreCase = true)) return true
        if (rawTitle.contains(" - ") || VIDEO_NOISE_REGEX.containsMatchIn(rawTitle)) return true
        return false
    }

    fun formatLyricsForTag(lines: List<LyricLine>): String {
        val nonBlank = lines.filter { it.text.isNotBlank() }
        if (nonBlank.isEmpty()) return ""
        val syncedCount = nonBlank.count { it.timeMs > 0L }
        return if (syncedCount >= 2) {
            nonBlank.joinToString("\n") { line ->
                val ms = line.timeMs.coerceAtLeast(0L)
                val totalSeconds = ms / 1000L
                val minutes = totalSeconds / 60L
                val seconds = totalSeconds % 60L
                val centis = (ms % 1000L) / 10L
                "[%02d:%02d.%02d] %s".format(java.util.Locale.US, minutes, seconds, centis, line.text.trim())
            }
        } else {
            nonBlank.joinToString("\n") { it.text.trim() }
        }
    }

    fun encodeMediaStoreTrackNumber(trackNumber: Int?, discNumber: Int?): Int? {
        val trk = trackNumber?.takeIf { it > 0 } ?: return null
        val dsc = discNumber?.takeIf { it > 0 }
        return if (dsc != null) dsc * 1000 + trk else trk
    }

    fun buildOutputFileName(title: String, artist: String, extension: String): String {
        val ext = extension.trim().lowercase(java.util.Locale.ROOT).ifBlank { "m4a" }
        val safeTitle = sanitizeFileComponent(title, fallback = "Track")
        val cleanArtist = cleanDisplayArtist(artist)
        val base = if (cleanArtist.isNotBlank() && !isWeakArtist(cleanArtist) && !safeTitle.contains(cleanArtist, ignoreCase = true)) {
            val safeArtist = sanitizeFileComponent(cleanArtist, fallback = "")
            if (safeArtist.isNotBlank()) "$safeTitle - $safeArtist" else safeTitle
        } else {
            safeTitle
        }
        val cappedBase = if (base.length > 120) base.take(120).trimEnd() else base
        return "$cappedBase.$ext"
    }

    private fun sanitizeFileComponent(name: String, fallback: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { fallback }

    fun mergeMetadata(
        videoId: String,
        rawTitle: String,
        rawArtist: String,
        callerMeta: DownloadTrackMetadata?,
        targetMeta: TrackMatcher.Target? = null,
        trackLinks: TrackLinks? = null,
        catalogMeta: CatalogTrackMetadata? = null,
        fetchedLyrics: String = "",
    ): DownloadTrackMetadata {
        val rawCallerTitle = AudioTagWriter.sanitizeText(callerMeta?.title).ifBlank { AudioTagWriter.sanitizeText(rawTitle) }
        val rawCallerArtist = AudioTagWriter.sanitizeText(callerMeta?.artist).ifBlank { AudioTagWriter.sanitizeText(rawArtist) }
        val cleanedCallerArtist = cleanDisplayArtist(rawCallerArtist)
        val linksArtist = cleanDisplayArtist(trackLinks?.artist)
        val catalogArtist = cleanDisplayArtist(catalogMeta?.artist)
        val targetArtist = cleanDisplayArtist(targetMeta?.artist)

        val resolvedArtist = when {
            isWeakArtist(cleanedCallerArtist) -> {
                linksArtist.takeUnless(::isWeakArtist)
                    ?: catalogArtist.takeUnless(::isWeakArtist)
                    ?: targetArtist.takeUnless(::isWeakArtist)
                    ?: "Unknown Artist"
            }
            linksArtist.isNotBlank() && !isWeakArtist(linksArtist) &&
                (linksArtist.contains(",") || linksArtist.contains("&")) &&
                TrackMatcher.sharesArtist(cleanedCallerArtist, linksArtist) -> linksArtist
            catalogArtist.isNotBlank() && !isWeakArtist(catalogArtist) &&
                !cleanedCallerArtist.contains(",") &&
                TrackMatcher.sharesArtist(cleanedCallerArtist, catalogArtist) -> catalogArtist
            else -> cleanedCallerArtist
        }

        val cleanedCallerTitle = cleanDisplayTitle(rawCallerTitle, resolvedArtist)
        val matchCheckBase = cleanedCallerTitle.ifBlank { rawCallerTitle }
        val resolvedTitle = catalogMeta?.title
            ?.let(AudioTagWriter::sanitizeText)
            ?.takeIf { it.isNotBlank() && (matchCheckBase.isBlank() || TrackMatcher.isTitleSimilar(matchCheckBase, it, 0.6)) }
            ?: trackLinks?.title
                ?.let { cleanDisplayTitle(it, resolvedArtist) }
                ?.takeIf {
                    it.isNotBlank() &&
                        !rawCallerTitle.contains("slowed", ignoreCase = true) &&
                        !rawCallerTitle.contains("remix", ignoreCase = true) &&
                        !rawCallerTitle.contains("reverb", ignoreCase = true)
                }
            ?: cleanedCallerTitle
            .ifBlank { cleanDisplayTitle(targetMeta?.title, resolvedArtist) }
            .ifBlank { videoId }

        val callerAlbum = AudioTagWriter.sanitizeText(callerMeta?.album)
        val linksAlbum = AudioTagWriter.sanitizeText(trackLinks?.albumName)
        val catalogAlbum = AudioTagWriter.sanitizeText(catalogMeta?.album)
        val targetAlbum = AudioTagWriter.sanitizeText(targetMeta?.album)
        val resolvedAlbum = callerAlbum
            .ifBlank { catalogAlbum }
            .ifBlank { linksAlbum }
            .ifBlank { targetAlbum }

        val callerAlbumArtist = cleanDisplayArtist(callerMeta?.albumArtist)
        val explicitDistinctAlbumArtist = callerAlbumArtist.takeIf {
            it.isNotBlank() && !isWeakArtist(it) && !it.equals(cleanedCallerArtist, ignoreCase = true)
        }
        val resolvedAlbumArtist = explicitDistinctAlbumArtist
            ?: AudioTagWriter.sanitizeText(catalogMeta?.albumArtist).takeUnless(::isWeakArtist)
            ?: resolvedArtist

        val resolvedGenre = AudioTagWriter.sanitizeText(callerMeta?.genre)
            .ifBlank { AudioTagWriter.sanitizeText(catalogMeta?.genre) }
        val resolvedYear = AudioTagWriter.extractYear(callerMeta?.year.orEmpty())
            .ifBlank { AudioTagWriter.extractYear(catalogMeta?.releaseYear.orEmpty()) }

        val resolvedTrackNumber = callerMeta?.trackNumber?.takeIf { it > 0 } ?: catalogMeta?.trackNumber
        val resolvedTotalTracks = callerMeta?.totalTracks?.takeIf { it > 0 } ?: catalogMeta?.trackCount
        val resolvedDiscNumber = callerMeta?.discNumber?.takeIf { it > 0 } ?: catalogMeta?.discNumber
        val resolvedTotalDiscs = callerMeta?.totalDiscs?.takeIf { it > 0 } ?: catalogMeta?.discCount
        val resolvedComposer = AudioTagWriter.sanitizeText(callerMeta?.composer)
        val resolvedLyrics = AudioTagWriter.sanitizeText(callerMeta?.lyrics)
            .ifBlank { AudioTagWriter.sanitizeText(fetchedLyrics) }

        return DownloadTrackMetadata(
            title = resolvedTitle,
            artist = resolvedArtist,
            album = resolvedAlbum,
            albumArtist = resolvedAlbumArtist,
            trackNumber = resolvedTrackNumber,
            totalTracks = resolvedTotalTracks,
            discNumber = resolvedDiscNumber,
            totalDiscs = resolvedTotalDiscs,
            genre = resolvedGenre,
            year = resolvedYear,
            composer = resolvedComposer,
            lyrics = resolvedLyrics,
        )
    }
}
