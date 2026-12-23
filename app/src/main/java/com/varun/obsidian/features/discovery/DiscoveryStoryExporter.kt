package com.varun.obsidian.features.discovery

import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.varun.obsidian.core.audio.Spatial8dReverbConfig
import com.varun.obsidian.core.audio.Spatial8dReverbProcessor
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.PixelCopy
import android.view.Surface
import android.view.View
import android.view.ViewParent
import android.view.Window
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.FileProvider
import com.varun.obsidian.core.data.local.LyricsStyleNormalizer
import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.core.sources.SourceStream
import com.varun.obsidian.core.sources.StreamHealthProber
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

internal enum class StoryLayoutStyle(val label: String) {
    ART_TOP("Art top"),
    LYRICS_TOP("Lyrics top"),
    CORNER_FULL("Full lyrics"),
}

/**
 * Exact full-screen music player lyric styles from [LyricsStyleNormalizer] —
 * zero invented story-only styles.
 */
internal val STORY_PLAYER_LYRIC_STYLES: List<String> = listOf(
    LyricsStyleNormalizer.DYNAMIC,
    LyricsStyleNormalizer.KINETIC,
    LyricsStyleNormalizer.TIMELINE,
    LyricsStyleNormalizer.CLASSIC,
    LyricsStyleNormalizer.OBSIDIAN_STYLE,
)

internal data class StoryExportResult(
    val file: File,
    val contentUri: Uri,
    val hasAudio: Boolean,
)

internal const val INSTAGRAM_PACKAGE = "com.instagram.android"

internal fun storyTimedLyrics(lines: List<LyricLine>): List<LyricLine> =
    lines.asSequence()
        .filter { !it.isBackground && it.text.isNotBlank() && it.startTimeMs >= 0L }
        .sortedBy { it.startTimeMs }
        .distinctBy { it.startTimeMs to it.text }
        .toList()

internal fun storyProgressFraction(positionMs: Long, clipDurationMs: Long): Float =
    if (clipDurationMs <= 0L) 0f
    else (positionMs.toFloat() / clipDurationMs.toFloat()).coerceIn(0f, 1f)

internal fun storyVideoPtsUs(frameIndex: Int, fps: Int = 24): Long =
    frameIndex.toLong() * 1_000_000L / fps.toLong()

internal fun storyTotalFrames(clipDurationMs: Long, fps: Int = 24): Int =
    ceil(clipDurationMs.coerceAtLeast(1_000L) * fps / 1_000.0).toInt().coerceAtLeast(fps)

internal data class CaptureBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    fun toRect(): Rect = Rect(left, top, right, bottom)
}

internal fun clampCaptureBounds(
    left: Int,
    top: Int,
    right: Int,
    bottom: Int,
    maxWidth: Int,
    maxHeight: Int,
): CaptureBounds? {
    val l = left.coerceIn(0, maxWidth)
    val t = top.coerceIn(0, maxHeight)
    val r = right.coerceIn(0, maxWidth)
    val b = bottom.coerceIn(0, maxHeight)
    if (r - l < 16 || b - t < 16) return null
    return CaptureBounds(l, t, r, b)
}

/**
 * Walks ViewParent up to [DialogWindowProvider] first so Compose Dialogs (Discover)
 * capture the Dialog's own window instead of the Home Activity behind it.
 */
internal fun findCaptureWindow(view: View, context: Context): Window? {
    var parent: ViewParent? = view.parent
    while (parent != null) {
        if (parent is DialogWindowProvider) return parent.window
        parent = parent.parent
    }
    var ctx: Context? = context
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx.window
        ctx = ctx.baseContext
    }
    return null
}

internal fun buildInstagramStoryIntent(context: Context, uri: Uri): Intent {
    val intent = Intent("com.instagram.share.ADD_TO_STORY").apply {
        setDataAndType(uri, "video/mp4")
        clipData = ClipData.newRawUri("", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        putExtra("top_background_color", "#000000")
        putExtra("bottom_background_color", "#000000")
        putExtra("source_application", context.packageName)
    }
    runCatching {
        context.grantUriPermission(INSTAGRAM_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return intent
}

internal fun buildInstagramReelIntent(context: Context, uri: Uri): Intent {
    val reelIntent = Intent("com.instagram.share.ADD_TO_REEL").apply {
        setDataAndType(uri, "video/mp4")
        clipData = ClipData.newRawUri("", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        putExtra("source_application", context.packageName)
    }
    runCatching {
        context.grantUriPermission(INSTAGRAM_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return if (reelIntent.resolveActivity(context.packageManager) != null) {
        reelIntent
    } else {
        Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("", uri)
            setPackage(INSTAGRAM_PACKAGE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}

internal fun buildSystemVideoShareIntent(uri: Uri, title: String): Intent {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "video/mp4"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri("", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return Intent.createChooser(send, "Share $title").apply {
        clipData = ClipData.newRawUri("", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

internal fun launchInstagramStoryShare(
    context: Context,
    uri: Uri,
    title: String,
    asReel: Boolean,
    onFallbackMessage: (String) -> Unit,
) {
    val pm = context.packageManager
    val primary = if (asReel) buildInstagramReelIntent(context, uri) else buildInstagramStoryIntent(context, uri)
    val launched = runCatching {
        if (primary.resolveActivity(pm) != null) {
            context.startActivity(primary)
            true
        } else {
            false
        }
    }.getOrDefault(false)
    if (!launched) {
        val alt = if (asReel) null else Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("", uri)
            setPackage(INSTAGRAM_PACKAGE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val altLaunched = alt != null && runCatching {
            if (alt.resolveActivity(pm) != null) {
                context.startActivity(alt)
                true
            } else false
        }.getOrDefault(false)
        if (!altLaunched) {
            onFallbackMessage("Instagram not found — opening share sheet.")
            runCatching {
                context.startActivity(buildSystemVideoShareIntent(uri, title))
            }
        }
    }
}

internal object DiscoveryStoryExporter {
    private const val TAG = "DiscoveryStoryExporter"
    private const val VIDEO_WIDTH = 720
    private const val VIDEO_HEIGHT = 1280
    private const val VIDEO_FPS = 30
    private const val VIDEO_BITRATE = 8_000_000
    private const val I_FRAME_INTERVAL_SEC = 1
    private const val TIMEOUT_US = 10_000L
    private const val FRAME_INTERVAL_NS = 1_000_000_000L / VIDEO_FPS
    private const val PROGRESS_THROTTLE_MS = 160L
    private const val MAX_AUDIO_DOWNLOAD_BYTES = 32L * 1024L * 1024L

    private val audioHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Records the live 9:16 Story view via hardware-scaled [PixelCopy] straight into a
     * GPU-backed [MediaCodec] `COLOR_FormatSurface` via EGL/GLES20 with exact nanosecond
     * presentation timestamps (`eglPresentationTimeANDROID`) — zero CPU YUV loops,
     * zero main-thread stalls, buttery 30fps loop-art & lyrics capture.
     */
    /**
     * Saves an exported MP4 Reel directly into the user's public Gallery (`Movies/Obsidian`)
     * using Scoped Storage (`MediaStore.Video.Media` + `IS_PENDING`) on Android 10+ and
     * MediaScanner fallback on older versions.
     */
    suspend fun saveStoryVideoToGallery(
        context: Context,
        videoFile: File,
        title: String,
    ): Uri? = withContext(Dispatchers.IO) {
        if (!videoFile.isFile || videoFile.length() <= 0L) return@withContext null
        val safeTitle = title
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .trim('_')
            .take(40)
            .ifBlank { "Reel" }
        val fileName = "Obsidian_${safeTitle}_${System.currentTimeMillis()}.mp4"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Obsidian")
                put(MediaStore.Video.Media.DATE_ADDED, System.currentTimeMillis() / 1000L)
                put(MediaStore.Video.Media.DATE_MODIFIED, System.currentTimeMillis() / 1000L)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = resolver.insert(collection, values) ?: return@withContext null
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    videoFile.inputStream().use { input -> input.copyTo(out) }
                } ?: run {
                    resolver.delete(uri, null, null)
                    return@withContext null
                }
                val finish = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                resolver.update(uri, finish, null, null)
                uri
            } catch (err: Exception) {
                if (err is CancellationException) throw err
                ObsidianLog.w(TAG, "Gallery save failed: ${err.javaClass.simpleName}: ${err.message}")
                runCatching { resolver.delete(uri, null, null) }
                null
            }
        } else {
            runCatching {
                @Suppress("DEPRECATION")
                val moviesDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                    "Obsidian",
                ).apply { mkdirs() }
                val dest = File(moviesDir, fileName)
                videoFile.inputStream().use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(dest.absolutePath),
                    arrayOf("video/mp4"),
                    null,
                )
                Uri.fromFile(dest)
            }.onFailure { err ->
                ObsidianLog.w(TAG, "Legacy gallery save failed: ${err.javaClass.simpleName}: ${err.message}")
            }.getOrNull()
        }
    }

    suspend fun recordLiveStoryMp4(
        context: Context,
        window: Window,
        captureBoundsProvider: () -> CaptureBounds?,
        clipRange: LongRange,
        audioSource: SourceStream?,
        audioEffectConfig: Spatial8dReverbConfig = Spatial8dReverbConfig(),
        isPlayingProvider: () -> Boolean,
        positionMsProvider: () -> Long,
        onProgress: (Float, String) -> Unit,
    ): StoryExportResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            error("Story video capture requires Android 8.0 or newer.")
        }
        val exportDir = File(context.cacheDir, "story_exports").apply { mkdirs() }
        pruneOldExports(exportDir)
        val outFile = File(exportDir, "obsidian_story_${System.currentTimeMillis()}.mp4")
        val videoOnlyFile = File(exportDir, "video_tmp_${System.currentTimeMillis()}.mp4")
        val audioTmpFile = File(exportDir, "audio_tmp_${System.currentTimeMillis()}.dat")
        val clipDurationMs = (clipRange.last - clipRange.first).coerceIn(3_000L, 30_000L)
        val clipDurationNs = clipDurationMs * 1_000_000L

        return coroutineScope {
        // Download the audio stream via OkHttp right at t=0 in parallel with video recording so:
        // (1) YouTube tokens never expire mid-export, and (2) MediaExtractor reads a local FD
        // instead of Android's flaky C++ HTTP stack ("Failed to instantiate extractor").
        val audioDownloadDeferred = if (audioSource != null) {
            async(Dispatchers.IO) {
                downloadAudioToFile(audioSource, audioTmpFile)
            }
        } else null

        // Wait briefly for replay() to begin advancing and layout to settle into borderless export mode.
        val waitStart = SystemClock.elapsedRealtime()
        while (!isPlayingProvider() && SystemClock.elapsedRealtime() - waitStart < 1_500L) {
            delay(16L)
        }
        delay(80L)
        val fixedBounds = captureBoundsProvider()
        val initialClipOffsetMs = positionMsProvider().coerceIn(0L, 350L)

        // Dedicated background HandlerThread for PixelCopy callbacks so UI frames never block capture.
        val copyThread = HandlerThread("StoryPixelCopy").apply { start() }
        val copyHandler = Handler(copyThread.looper)

        // Single dedicated thread owns EGL14 context + GLES20 texture + MediaCodec Surface drain.
        val glExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "StoryGlEncoder").apply { priority = Thread.NORM_PRIORITY + 1 }
        }
        val glDispatcher = glExecutor.asCoroutineDispatcher()

        val encoderFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, VIDEO_WIDTH, VIDEO_HEIGHT).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, VIDEO_BITRATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, VIDEO_FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL_SEC)
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            }
        }

        var encoder: MediaCodec? = null
        var inputSurface: Surface? = null
        var muxer: MediaMuxer? = null
        var eglPresenter: StoryEglBitmapPresenter? = null
        var videoTrackIndex = -1
        var muxerStarted = false
        var lastMuxedPtsUs = -1L
        val bufferInfo = MediaCodec.BufferInfo()

        // Double-buffered capture bitmaps already sized to 720x1280 so PixelCopy scales on the GPU itself.
        val captureBuffers = arrayOf(
            Bitmap.createBitmap(VIDEO_WIDTH, VIDEO_HEIGHT, Bitmap.Config.ARGB_8888),
            Bitmap.createBitmap(VIDEO_WIDTH, VIDEO_HEIGHT, Bitmap.Config.ARGB_8888),
        )
        var bufIndex = 0
        var audioWritten = false

        fun drainVideo(waitForEos: Boolean) {
            val codec = encoder ?: return
            val activeMuxer = muxer ?: return
            while (true) {
                val outIdx = codec.dequeueOutputBuffer(bufferInfo, if (waitForEos) TIMEOUT_US else 0L)
                when {
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!waitForEos) break
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        check(!muxerStarted) { "Muxer format changed twice" }
                        videoTrackIndex = activeMuxer.addTrack(codec.outputFormat)
                        activeMuxer.start()
                        muxerStarted = true
                    }
                    outIdx >= 0 -> {
                        val data = codec.getOutputBuffer(outIdx)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            bufferInfo.size = 0
                        }
                        if (bufferInfo.size > 0 && data != null && muxerStarted) {
                            if (bufferInfo.presentationTimeUs <= lastMuxedPtsUs) {
                                bufferInfo.presentationTimeUs = lastMuxedPtsUs + 1_000L
                            }
                            lastMuxedPtsUs = bufferInfo.presentationTimeUs
                            data.position(bufferInfo.offset)
                            data.limit(bufferInfo.offset + bufferInfo.size)
                            activeMuxer.writeSampleData(videoTrackIndex, data, bufferInfo)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    }
                }
            }
        }

        try {
            withContext(glDispatcher) {
                val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                codec.configure(encoderFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val surf = codec.createInputSurface()
                codec.start()
                encoder = codec
                inputSurface = surf
                muxer = MediaMuxer(videoOnlyFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                eglPresenter = StoryEglBitmapPresenter(surf, VIDEO_WIDTH, VIDEO_HEIGHT)
            }

            val startNs = SystemClock.elapsedRealtimeNanos()
            var frameIndex = 0L
            var lastPtsNs = -1L
            var lastProgressMs = 0L
            var lastPercent = -1
            var hasFrame = false

            while (true) {
                val targetPtsNs = frameIndex * FRAME_INTERVAL_NS
                if (targetPtsNs >= clipDurationNs) break

                val bounds = fixedBounds ?: captureBoundsProvider()
                if (bounds != null && (bounds.right - bounds.left) >= 16 && (bounds.bottom - bounds.top) >= 16) {
                    val bmp = captureBuffers[bufIndex]
                    // Always construct a fresh Rect per PixelCopy call because Android's framework
                    // mutates srcRect in place (insets/clamping), which otherwise drifts, stretches,
                    // and walks off-screen into black frames on repeated calls.
                    val copied = captureWindowRect(window, bounds.toRect(), bmp, copyHandler)
                    if (copied || hasFrame) {
                        val frameBmp = if (copied) {
                            hasFrame = true
                            val chosen = bmp
                            bufIndex = 1 - bufIndex
                            chosen
                        } else {
                            captureBuffers[1 - bufIndex]
                        }
                        // Strict exact 30.000fps CFR timestamps eliminate Instagram 2-1-2-1 lyric judder.
                        val ptsNs = max(lastPtsNs + 1_000_000L, targetPtsNs)
                        lastPtsNs = ptsNs
                        withContext(glDispatcher) {
                            eglPresenter?.drawAndSwap(frameBmp, ptsNs)
                            drainVideo(waitForEos = false)
                        }
                    }
                }

                val nowMs = targetPtsNs / 1_000_000L
                val pct = ((targetPtsNs.toFloat() / clipDurationNs.toFloat()) * 100f).toInt().coerceIn(0, 100)
                if (nowMs - lastProgressMs >= PROGRESS_THROTTLE_MS && pct != lastPercent) {
                    lastProgressMs = nowMs
                    lastPercent = pct
                    onProgress((pct / 100f) * 0.84f, "Recording $pct%…")
                }

                frameIndex++
                val nextTargetWallNs = startNs + frameIndex * FRAME_INTERVAL_NS
                val remainNs = nextTargetWallNs - SystemClock.elapsedRealtimeNanos()
                if (remainNs > 2_000_000L) {
                    delay(remainNs / 1_000_000L)
                } else {
                    // If capture ever falls behind >2 frames, fast-forward frameIndex so A/V never drifts.
                    val wallElapsedNs = (SystemClock.elapsedRealtimeNanos() - startNs).coerceAtLeast(0L)
                    val wallIdx = wallElapsedNs / FRAME_INTERVAL_NS
                    if (wallIdx > frameIndex + 1L) frameIndex = wallIdx
                }
            }

            withContext(glDispatcher) {
                encoder?.signalEndOfInputStream()
                drainVideo(waitForEos = true)
            }
        } finally {
            runCatching {
                withContext(NonCancellable + glDispatcher) {
                    eglPresenter?.release()
                    eglPresenter = null
                    runCatching { encoder?.stop() }
                    runCatching { encoder?.release() }
                    encoder = null
                    runCatching { inputSurface?.release() }
                    inputSurface = null
                    if (muxerStarted) runCatching { muxer?.stop() }
                    runCatching { muxer?.release() }
                    muxer = null
                }
            }
            captureBuffers.forEach { it.recycle() }
            copyThread.quitSafely()
            glDispatcher.close()
            glExecutor.shutdown()
        }

        withContext(Dispatchers.IO) {
            try {
                if (audioSource != null) {
                    onProgress(0.88f, "Syncing audio…")
                    val downloadedFile = runCatching { audioDownloadDeferred?.await() }.getOrNull()
                    val alignedStartMs = clipRange.first + initialClipOffsetMs
                    audioWritten = runCatching {
                        muxVideoWithAudioClip(
                            videoFile = videoOnlyFile,
                            outFile = outFile,
                            source = audioSource,
                            localAudioFile = downloadedFile,
                            clipStartMs = alignedStartMs,
                            clipDurationMs = clipDurationMs,
                            audioEffectConfig = audioEffectConfig,
                            context = context,
                        )
                    }.onFailure { err ->
                        if (err is CancellationException) throw err
                        ObsidianLog.w(TAG, "Audio mux skipped: ${err.javaClass.simpleName}: ${err.message}")
                    }.getOrDefault(false)
                }

                if (!audioWritten) {
                    if (outFile.exists()) outFile.delete()
                    videoOnlyFile.renameTo(outFile)
                } else {
                    videoOnlyFile.delete()
                }
                onProgress(1f, "Ready")
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
                StoryExportResult(outFile, uri, hasAudio = audioWritten)
            } finally {
                audioDownloadDeferred?.cancel()
                videoOnlyFile.delete()
                audioTmpFile.delete()
            }
        }
        }
    }

    private fun downloadAudioToFile(source: SourceStream, dest: File): File? {
        val scheme = runCatching { Uri.parse(source.url).scheme?.lowercase() }.getOrNull()
        if (scheme == "content" || scheme == "file") return null
        if (scheme != "http" && scheme != "https") return null
        return runCatching {
            val headers = StreamHealthProber.mergeHeadersForProbe(source.url, source.headers)
            val reqBuilder = Request.Builder().url(source.url).get()
            headers.forEach { (k, v) ->
                if (!k.equals("range", ignoreCase = true) && v.isNotBlank()) {
                    reqBuilder.header(k, v)
                }
            }
            audioHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    ObsidianLog.w(TAG, "Audio download HTTP ${resp.code} for story export")
                    return null
                }
                val body = resp.body ?: return null
                var total = 0L
                body.byteStream().use { input ->
                    dest.outputStream().use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            total += read
                            if (total > MAX_AUDIO_DOWNLOAD_BYTES) {
                                ObsidianLog.w(TAG, "Audio download exceeded cap (${total}B)")
                                return null
                            }
                            output.write(buf, 0, read)
                        }
                    }
                }
                if (total > 1024L && dest.isFile) dest else null
            }
        }.onFailure { err ->
            if (err is CancellationException) throw err
            ObsidianLog.w(TAG, "Audio prefetch failed: ${err.javaClass.simpleName}: ${err.message}")
            dest.delete()
        }.getOrNull()
    }

    private suspend fun captureWindowRect(
        window: Window,
        rect: Rect,
        outBitmap: Bitmap,
        handler: Handler,
    ): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            suspendCancellableCoroutine { cont ->
                try {
                    PixelCopy.request(
                        window,
                        rect,
                        outBitmap,
                        { copyResult ->
                            if (cont.isActive) {
                                cont.resume(copyResult == PixelCopy.SUCCESS)
                            }
                        },
                        handler,
                    )
                } catch (_: Exception) {
                    if (cont.isActive) cont.resume(false)
                }
            }
        } else {
            false
        }

    private fun pruneOldExports(dir: File) {
        val files = dir.listFiles { f -> f.extension == "mp4" }.orEmpty()
        if (files.size > 6) {
            files.sortedByDescending { it.lastModified() }.drop(6).forEach { it.delete() }
        }
    }

    private fun muxVideoWithAudioClip(
        videoFile: File,
        outFile: File,
        source: SourceStream,
        localAudioFile: File?,
        clipStartMs: Long,
        clipDurationMs: Long,
        audioEffectConfig: Spatial8dReverbConfig,
        context: Context,
    ): Boolean {
        val headers = StreamHealthProber.mergeHeadersForProbe(source.url, source.headers)
        val audioExtractor = MediaExtractor()
        val videoExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            val vTrackIdx = findTrackByPrefix(videoExtractor, "video/") ?: return false
            videoExtractor.selectTrack(vTrackIdx)
            val videoFormat = videoExtractor.getTrackFormat(vTrackIdx)

            val uri = Uri.parse(source.url)
            var audioSourceBound = false
            if (localAudioFile != null && localAudioFile.isFile && localAudioFile.length() > 1024L) {
                audioSourceBound = runCatching {
                    FileInputStream(localAudioFile).use { fis ->
                        audioExtractor.setDataSource(fis.fd)
                    }
                    true
                }.onFailure { err ->
                    ObsidianLog.w(TAG, "Local audio extractor failed, falling back to URL: ${err.javaClass.simpleName}")
                }.getOrDefault(false)
            }
            if (!audioSourceBound) {
                if (uri.scheme == "content" || uri.scheme == "file") {
                    audioExtractor.setDataSource(context, uri, headers)
                } else {
                    audioExtractor.setDataSource(source.url, headers)
                }
            }
            val aTrackIdx = findTrackByPrefix(audioExtractor, "audio/") ?: return false
            audioExtractor.selectTrack(aTrackIdx)
            val audioFormat = audioExtractor.getTrackFormat(aTrackIdx)
            val audioMime = audioFormat.getString(MediaFormat.KEY_MIME).orEmpty()

            val startUs = clipStartMs * 1_000L
            val endUs = (clipStartMs + clipDurationMs) * 1_000L

            // Transcode ALL formats (including AAC) through PCM first so Instagram exports get the exact
            // same equal-power automix/crossfade fade-in & finish as live Discover playback.
            val fadedOk = runCatching {
                muxVideoWithTranscodedAac(
                    videoFile, videoFormat, audioExtractor, audioFormat, outFile, clipStartMs, clipDurationMs, audioEffectConfig
                )
            }.onFailure { err ->
                if (err is CancellationException) throw err
                ObsidianLog.w(TAG, "Faded audio transcode failed: ${err.javaClass.simpleName}: ${err.message}")
            }.getOrDefault(false)
            if (fadedOk) return true
            if (audioMime != MediaFormat.MIMETYPE_AUDIO_AAC) return false

            // Fallback for AAC if device decoder/encoder fails: clean raw copy so clip still has sound.
            runCatching { outFile.delete() }
            videoExtractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            audioExtractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outV = muxer.addTrack(videoFormat)
            val outA = muxer.addTrack(audioFormat)
            muxer.start()
            muxerStarted = true

            val buf = ByteBuffer.allocate(256 * 1024)
            val info = MediaCodec.BufferInfo()
            copyTrack(videoExtractor, muxer, outV, buf, info, 0L, Long.MAX_VALUE, offsetBaseUs = 0L)
            copyTrack(audioExtractor, muxer, outA, buf, info, startUs, endUs, offsetBaseUs = startUs)
            return true
        } finally {
            runCatching { audioExtractor.release() }
            runCatching { videoExtractor.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }

    /** Zero-drop PCM -> AAC transcoder with optional 8D+Reverb DSP and equal-power automix fade-in/out finish. */
    private fun muxVideoWithTranscodedAac(
        videoFile: File,
        videoFormat: MediaFormat,
        audioExtractor: MediaExtractor,
        audioFormat: MediaFormat,
        outFile: File,
        clipStartMs: Long,
        clipDurationMs: Long,
        audioEffectConfig: Spatial8dReverbConfig,
    ): Boolean {
        val srcMime = audioFormat.getString(MediaFormat.KEY_MIME) ?: return false
        val sampleRate = if (audioFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
            audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        } else 44_100
        val channels = if (audioFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
            audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
        } else 2
        val fxProcessor = if (audioEffectConfig.isActive) {
            Spatial8dReverbProcessor().apply {
                configure(sampleRate, channels)
                applyConfig(audioEffectConfig)
                snapParametersToTarget()
                resetPhase()
            }
        } else null

        val videoExtractor = MediaExtractor()
        val decoder = MediaCodec.createDecoderByType(srcMime)
        val aacFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            val vTrackIdx = findTrackByPrefix(videoExtractor, "video/") ?: return false
            videoExtractor.selectTrack(vTrackIdx)
            decoder.configure(audioFormat, null, null, 0)
            decoder.start()
            encoder.configure(aacFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            val startUs = clipStartMs * 1_000L
            val endUs = (clipStartMs + clipDurationMs) * 1_000L
            audioExtractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var decodeDone = false
            var encoderEosQueued = false
            var encodeDone = false
            var firstEncodedUs = -1L
            var pendingPcm: ByteArray? = null
            var pendingOffset = 0
            var pendingPtsUs = 0L

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outV = muxer.addTrack(videoFormat)
            var outA = -1
            val vBuf = ByteBuffer.allocate(256 * 1024)
            val vInfo = MediaCodec.BufferInfo()
            var videoCopied = false

            fun drainEncoder() {
                while (true) {
                    val encOutIdx = encoder.dequeueOutputBuffer(encInfo, TIMEOUT_US)
                    when {
                        encOutIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                        encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (!muxerStarted) {
                                outA = muxer.addTrack(encoder.outputFormat)
                                muxer.start()
                                muxerStarted = true
                            }
                            if (!videoCopied && muxerStarted) {
                                copyTrack(videoExtractor, muxer, outV, vBuf, vInfo, 0L, Long.MAX_VALUE, 0L)
                                videoCopied = true
                            }
                        }
                        encOutIdx >= 0 -> {
                            val encData = encoder.getOutputBuffer(encOutIdx)
                            if ((encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) encInfo.size = 0
                            if (encInfo.size > 0 && encData != null && muxerStarted && outA >= 0) {
                                if (firstEncodedUs < 0L) firstEncodedUs = encInfo.presentationTimeUs
                                encInfo.presentationTimeUs = (encInfo.presentationTimeUs - firstEncodedUs).coerceAtLeast(0L)
                                encData.position(encInfo.offset)
                                encData.limit(encInfo.offset + encInfo.size)
                                muxer.writeSampleData(outA, encData, encInfo)
                            }
                            encoder.releaseOutputBuffer(encOutIdx, false)
                            if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                encodeDone = true
                                break
                            }
                        }
                    }
                }
            }

            fun flushPendingPcm() {
                val pcm = pendingPcm ?: return
                while (pendingOffset < pcm.size) {
                    val encInIdx = encoder.dequeueInputBuffer(TIMEOUT_US)
                    if (encInIdx < 0) {
                        drainEncoder()
                        return
                    }
                    val encIn = encoder.getInputBuffer(encInIdx) ?: return
                    encIn.clear()
                    val chunk = min(encIn.remaining(), pcm.size - pendingOffset)
                    encIn.put(pcm, pendingOffset, chunk)
                    val bytesPerSec = sampleRate * channels * 2
                    val slicePtsUs = pendingPtsUs + if (bytesPerSec > 0) {
                        pendingOffset.toLong() * 1_000_000L / bytesPerSec.toLong()
                    } else 0L
                    encoder.queueInputBuffer(encInIdx, 0, chunk, slicePtsUs, 0)
                    pendingOffset += chunk
                }
                pendingPcm = null
                pendingOffset = 0
            }

            while (!encodeDone) {
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = audioExtractor.readSampleData(inBuf, 0)
                            val sampleTime = audioExtractor.sampleTime
                            if (sampleSize < 0 || sampleTime > endUs) {
                                decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                decoder.queueInputBuffer(inIdx, 0, sampleSize, sampleTime, 0)
                                audioExtractor.advance()
                            }
                        }
                    }
                }
                flushPendingPcm()
                if (!decodeDone && pendingPcm == null) {
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, TIMEOUT_US)
                    if (outIdx >= 0) {
                        val isEos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        if (decInfo.size > 0 && decInfo.presentationTimeUs >= startUs) {
                            val pcmBuf = decoder.getOutputBuffer(outIdx)
                            if (pcmBuf != null) {
                                pcmBuf.position(decInfo.offset)
                                pcmBuf.limit(decInfo.offset + decInfo.size)
                                val bytes = ByteArray(pcmBuf.remaining())
                                pcmBuf.get(bytes)
                                val relPtsUs = (decInfo.presentationTimeUs - startUs).coerceAtLeast(0L)
                                val pcmEncoding = runCatching {
                                    val fmt = decoder.outputFormat
                                    if (fmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                        fmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                                    } else {
                                        AudioFormat.ENCODING_PCM_16BIT
                                    }
                                }.getOrDefault(AudioFormat.ENCODING_PCM_16BIT)
                                if (pcmEncoding == AudioFormat.ENCODING_PCM_16BIT) {
                                    fxProcessor?.processPcm16Le(
                                        pcm = bytes,
                                        channels = channels,
                                    )
                                    applyStoryPcmAutomixFade(
                                        pcm = bytes,
                                        sampleRate = sampleRate,
                                        channels = channels,
                                        startPtsMs = relPtsUs / 1_000L,
                                        clipDurationMs = clipDurationMs,
                                    )
                                }
                                pendingPcm = bytes
                                pendingOffset = 0
                                pendingPtsUs = relPtsUs
                            }
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        if (isEos) decodeDone = true
                    }
                }
                flushPendingPcm()
                if (decodeDone && pendingPcm == null && !encoderEosQueued) {
                    val encInIdx = encoder.dequeueInputBuffer(TIMEOUT_US)
                    if (encInIdx >= 0) {
                        encoder.queueInputBuffer(encInIdx, 0, 0, clipDurationMs * 1_000L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        encoderEosQueued = true
                    }
                }
                drainEncoder()
            }
            return muxerStarted && videoCopied
        } finally {
            runCatching { videoExtractor.release() }
            runCatching { decoder.stop() }
            runCatching { decoder.release() }
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }

    /** Applies Discovery's exact equal-power automix fade-in/out directly to 16-bit LE PCM samples. */
    internal fun applyStoryPcmAutomixFade(
        pcm: ByteArray,
        sampleRate: Int,
        channels: Int,
        startPtsMs: Long,
        clipDurationMs: Long,
    ) {
        val frameBytes = channels * 2
        if (sampleRate <= 0 || frameBytes <= 0 || pcm.size < frameBytes) return
        val totalFrames = pcm.size / frameBytes
        for (frame in 0 until totalFrames) {
            val posMs = startPtsMs + (frame.toLong() * 1_000L / sampleRate.toLong())
            val gain = discoveryFadeEnvelopeGain(posMs, clipDurationMs)
            if (gain >= 0.999f) continue
            val base = frame * frameBytes
            for (ch in 0 until channels) {
                val idx = base + ch * 2
                val lo = pcm[idx].toInt() and 0xFF
                val hi = pcm[idx + 1].toInt() shl 8
                val sample = (hi or lo).toShort().toInt()
                val scaled = (sample * gain).toInt().coerceIn(-32768, 32767)
                pcm[idx] = (scaled and 0xFF).toByte()
                pcm[idx + 1] = ((scaled shr 8) and 0xFF).toByte()
            }
        }
    }

    private fun findTrackByPrefix(extractor: MediaExtractor, prefix: String): Int? {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith(prefix)) return i
        }
        return null
    }

    private fun copyTrack(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        muxerTrack: Int,
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        startUs: Long,
        endUs: Long,
        offsetBaseUs: Long,
    ) {
        var firstSampleUs = -1L
        while (true) {
            buffer.clear()
            val sampleSize = extractor.readSampleData(buffer, 0)
            if (sampleSize < 0) break
            val sampleTimeUs = extractor.sampleTime
            if (sampleTimeUs > endUs) break
            if (sampleTimeUs >= startUs) {
                if (firstSampleUs < 0L) firstSampleUs = max(offsetBaseUs, sampleTimeUs)
                info.offset = 0
                info.size = sampleSize
                info.presentationTimeUs = (sampleTimeUs - firstSampleUs).coerceAtLeast(0L)
                info.flags = extractor.sampleFlags
                muxer.writeSampleData(muxerTrack, buffer, info)
            }
            extractor.advance()
        }
    }
}

/**
 * Lightweight EGL14 + GLES20 fullscreen blitter sending [Bitmap] frames straight into
 * `MediaCodec.createInputSurface()` with exact nanosecond PTS (`eglPresentationTimeANDROID`).
 * Must be created, drawn, and released on a single dedicated thread.
 */
private class StoryEglBitmapPresenter(
    surface: Surface,
    private val width: Int,
    private val height: Int,
) {
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var textureId = 0
    private var textureInitialized = false
    private var texWidth = 0
    private var texHeight = 0
    private var posLoc = 0
    private var texLoc = 0
    private var samplerLoc = 0

    private val vertexBuf: FloatBuffer = floatBufferOf(
        -1f, -1f,
        1f, -1f,
        -1f, 1f,
        1f, 1f,
    )
    // Android Bitmap row 0 is top; GL v=0 is bottom — flip V so video renders upright.
    private val texCoordBuf: FloatBuffer = floatBufferOf(
        0f, 1f,
        1f, 1f,
        0f, 0f,
        1f, 0f,
    )

    init {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(eglDisplay != EGL14.EGL_NO_DISPLAY) { "eglGetDisplay failed" }
        val version = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "eglInitialize failed" }

        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        check(EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0) {
            "eglChooseConfig failed"
        }
        val config = configs[0]!!

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }

        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        check(eglSurface != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface failed" }
        check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) { "eglMakeCurrent failed" }

        val vShader = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fShader = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        program = GLES20.glCreateProgram().also { prog ->
            GLES20.glAttachShader(prog, vShader)
            GLES20.glAttachShader(prog, fShader)
            GLES20.glLinkProgram(prog)
            val linked = IntArray(1)
            GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linked, 0)
            check(linked[0] != 0) { "GL program link failed: ${GLES20.glGetProgramInfoLog(prog)}" }
        }
        GLES20.glDeleteShader(vShader)
        GLES20.glDeleteShader(fShader)

        posLoc = GLES20.glGetAttribLocation(program, "aPos")
        texLoc = GLES20.glGetAttribLocation(program, "aTex")
        samplerLoc = GLES20.glGetUniformLocation(program, "uTex")

        val texIds = IntArray(1)
        GLES20.glGenTextures(1, texIds, 0)
        textureId = texIds[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    fun drawAndSwap(bitmap: Bitmap, ptsNs: Long) {
        GLES20.glViewport(0, 0, width, height)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        if (!textureInitialized || texWidth != bitmap.width || texHeight != bitmap.height) {
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
            texWidth = bitmap.width
            texHeight = bitmap.height
            textureInitialized = true
        } else {
            GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bitmap)
        }
        GLES20.glUniform1i(samplerLoc, 0)

        vertexBuf.position(0)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 0, vertexBuf)

        texCoordBuf.position(0)
        GLES20.glEnableVertexAttribArray(texLoc)
        GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT, false, 0, texCoordBuf)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(texLoc)

        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, ptsNs)
        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
    }

    fun release() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            if (textureId != 0) GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            if (program != 0) GLES20.glDeleteProgram(program)
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglTerminate(eglDisplay)
        }
        textureId = 0
        program = 0
        eglSurface = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        eglDisplay = EGL14.EGL_NO_DISPLAY
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] != 0) { "Shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}" }
        return shader
    }

    private fun floatBufferOf(vararg values: Float): FloatBuffer =
        ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(values)
            position(0)
        }

    private companion object {
        const val EGL_RECORDABLE_ANDROID = 0x3142
        const val VERTEX_SHADER = """
            attribute vec2 aPos;
            attribute vec2 aTex;
            varying vec2 vTex;
            void main() {
                gl_Position = vec4(aPos, 0.0, 1.0);
                vTex = aTex;
            }
        """
        const val FRAGMENT_SHADER = """
            precision mediump float;
            varying vec2 vTex;
            uniform sampler2D uTex;
            void main() {
                gl_FragColor = texture2D(uTex, vTex);
            }
        """
    }
}
