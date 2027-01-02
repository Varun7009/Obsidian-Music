package com.varun.obsidian.features.discovery

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Rect
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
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
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.varun.obsidian.core.data.local.LyricsStyleNormalizer
import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.core.network.NetworkModule
import com.varun.obsidian.core.playback.StreamContainer
import com.varun.obsidian.core.sources.SourceStream
import com.varun.obsidian.core.sources.StreamHealthProber
import com.varun.obsidian.core.sources.YouTubeInnertubeResolver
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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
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

internal enum class StoryExportResolution(
    val label: String,
    val width: Int,
    val height: Int,
    val avcBitrate: Int,
    val hevcBitrate: Int,
) {
    HD_720P("720p", 720, 1280, 8_000_000, 6_000_000),
    FHD_1080P("1080p", 1080, 1920, 14_000_000, 10_000_000),
    QHD_2K("2K", 1440, 2560, 22_000_000, 16_000_000),
    UHD_4K("4K", 2160, 3840, 35_000_000, 24_000_000),
}

internal data class StoryExportResult(
    val file: File,
    val contentUri: Uri,
    val hasAudio: Boolean,
    val resolution: StoryExportResolution = StoryExportResolution.HD_720P,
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
    val primary = (if (asReel) buildInstagramReelIntent(context, uri) else buildInstagramStoryIntent(context, uri)).apply {
        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val launched = runCatching {
        if (primary.resolveActivity(pm) != null) {
            context.startActivity(primary)
            true
        } else {
            false
        }
    }.onFailure { err ->
        ObsidianLog.w("DiscoveryStoryExporter", "Instagram primary share failed: ${err.javaClass.simpleName}: ${err.message}")
    }.getOrDefault(false)
    if (!launched) {
        val alt = if (asReel) null else Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("", uri)
            setPackage(INSTAGRAM_PACKAGE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val altLaunched = alt != null && runCatching {
            if (alt.resolveActivity(pm) != null) {
                context.startActivity(alt)
                true
            } else false
        }.onFailure { err ->
            ObsidianLog.w("DiscoveryStoryExporter", "Instagram alt share failed: ${err.javaClass.simpleName}: ${err.message}")
        }.getOrDefault(false)
        if (!altLaunched) {
            onFallbackMessage("Instagram not found — opening share sheet.")
            runCatching {
                val chooser = buildSystemVideoShareIntent(uri, title).apply {
                    if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(chooser)
            }.onFailure { err ->
                ObsidianLog.w("DiscoveryStoryExporter", "System video share failed: ${err.javaClass.simpleName}: ${err.message}")
                onFallbackMessage("Couldn't open share sheet.")
            }
        }
    }
}

internal object DiscoveryStoryExporter {
    private const val TAG = "DiscoveryStoryExporter"
    private const val VIDEO_FPS = 30
    private const val I_FRAME_INTERVAL_SEC = 1
    private const val TIMEOUT_US = 10_000L
    private const val FRAME_INTERVAL_NS = 1_000_000_000L / VIDEO_FPS
    private const val PROGRESS_THROTTLE_MS = 160L
    private const val MAX_AUDIO_DOWNLOAD_BYTES = 64L * 1024L * 1024L
    private const val MIN_COPY_BUFFER_BYTES = 1024 * 1024 // 1 MB minimum for modern H.264/HEVC frames
    private const val MAX_COPY_BUFFER_BYTES = 16 * 1024 * 1024 // 16 MB safety cap for huge 4K/8K IDR keyframes

    /** Computes a safe initial mux-copy buffer size sized for 720p, 1080p, 2K, or 4K keyframes. */
    internal fun computeCopyBufferSize(maxInputSize: Int, width: Int, height: Int): Int {
        val pixels = if (width > 0 && height > 0) width.toLong() * height.toLong() else 0L
        val resEstimate = (pixels * 3L / 2L).coerceAtMost(MAX_COPY_BUFFER_BYTES.toLong()).toInt()
        val declared = if (maxInputSize > 0) maxInputSize.coerceAtMost(MAX_COPY_BUFFER_BYTES) else 0
        return max(MIN_COPY_BUFFER_BYTES, max(declared, resEstimate)).coerceAtMost(MAX_COPY_BUFFER_BYTES)
    }

    /** Doubles a mux-copy buffer up to [maxCap] (or jumps to [neededBytes] + headroom). */
    internal fun nextCopyBufferSize(current: Int, neededBytes: Long = 0L, maxCap: Int = MAX_COPY_BUFFER_BYTES): Int? {
        if (current >= maxCap) return null
        val doubled = (current.toLong() * 2L).coerceAtMost(maxCap.toLong())
        val required = if (neededBytes > 0L) (neededBytes + 64L * 1024L).coerceAtMost(maxCap.toLong()) else 0L
        val next = max(doubled, required).toInt()
        return if (next > current) next else null
    }

    private fun allocateCopyBuffer(vararg formats: MediaFormat?): ByteBuffer {
        var target = MIN_COPY_BUFFER_BYTES
        for (fmt in formats) {
            if (fmt == null) continue
            val maxIn = if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                runCatching { fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrDefault(0)
            } else 0
            val w = if (fmt.containsKey(MediaFormat.KEY_WIDTH)) {
                runCatching { fmt.getInteger(MediaFormat.KEY_WIDTH) }.getOrDefault(0)
            } else 0
            val h = if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) {
                runCatching { fmt.getInteger(MediaFormat.KEY_HEIGHT) }.getOrDefault(0)
            } else 0
            target = max(target, computeCopyBufferSize(maxIn, w, h))
        }
        return ByteBuffer.allocateDirect(target)
    }

    /** Picks an even capture buffer size capped to the preview rectangle (avoids 4K OOM while GL scales output). */
    internal fun computeCaptureBufferSize(
        targetWidth: Int,
        targetHeight: Int,
        boundsWidth: Int,
        boundsHeight: Int,
    ): Pair<Int, Int> {
        val rawW = if (boundsWidth >= 16) min(targetWidth, boundsWidth) else targetWidth
        val rawH = if (boundsHeight >= 16) min(targetHeight, boundsHeight) else targetHeight
        val w = (rawW.coerceIn(16, targetWidth) and 1.inv()).coerceAtLeast(16)
        val h = (rawH.coerceIn(16, targetHeight) and 1.inv()).coerceAtLeast(16)
        return w to h
    }

    /** Chooses AVC (H.264) when supported at the target resolution, else HEVC (H.265) for true 2K/4K output. */
    private fun selectBestVideoEncoder(
        requested: StoryExportResolution,
    ): Triple<StoryExportResolution, String, MediaCodecInfo?> {
        val list = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }.getOrNull().orEmpty()
        fun findSupporting(mime: String, res: StoryExportResolution): MediaCodecInfo? {
            val matches = list.filter { info ->
                if (!info.isEncoder) return@filter false
                if (info.supportedTypes.none { it.equals(mime, ignoreCase = true) }) return@filter false
                runCatching {
                    val caps = info.getCapabilitiesForType(mime).videoCapabilities ?: return@runCatching false
                    caps.areSizeAndRateSupported(res.width, res.height, VIDEO_FPS.toDouble())
                }.getOrDefault(false)
            }
            return matches.firstOrNull { info ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) !info.isSoftwareOnly
                else !info.name.startsWith("OMX.google.", ignoreCase = true) && !info.name.startsWith("c2.android.", ignoreCase = true)
            } ?: matches.firstOrNull()
        }
        val candidates = StoryExportResolution.entries.filter { it.ordinal <= requested.ordinal }.sortedByDescending { it.ordinal }
        for (res in candidates) {
            findSupporting(MediaFormat.MIMETYPE_VIDEO_AVC, res)?.let { return Triple(res, MediaFormat.MIMETYPE_VIDEO_AVC, it) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                findSupporting(MediaFormat.MIMETYPE_VIDEO_HEVC, res)?.let { return Triple(res, MediaFormat.MIMETYPE_VIDEO_HEVC, it) }
            }
        }
        return Triple(StoryExportResolution.HD_720P, MediaFormat.MIMETYPE_VIDEO_AVC, null)
    }

    private val audioHttpClient: OkHttpClient by lazy {
        NetworkModule.sharedClient.newBuilder()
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
            if (ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                ObsidianLog.w(TAG, "Legacy gallery save skipped: WRITE_EXTERNAL_STORAGE not granted")
                return@withContext null
            }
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
        requestedResolution: StoryExportResolution = StoryExportResolution.FHD_1080P,
        onExportFrameClock: (suspend (clipOffsetMs: Long) -> Unit)? = null,
        isPlayingProvider: () -> Boolean,
        positionMsProvider: () -> Long,
        onProgress: (Float, String) -> Unit,
    ): StoryExportResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            error("Story video capture requires Android 8.0 or newer.")
        }
        val exportDir = File(context.cacheDir, "story_exports").apply { mkdirs() }
        pruneOldExports(context, exportDir)
        val outFile = File(exportDir, "obsidian_story_${System.currentTimeMillis()}.mp4")
        val videoOnlyFile = File(exportDir, "video_tmp_${System.currentTimeMillis()}.mp4")
        val audioExt = audioTempExtension(audioSource)
        val audioTmpFile = File(exportDir, "audio_tmp_${System.currentTimeMillis()}.$audioExt")
        val clipDurationMs = (clipRange.last - clipRange.first).coerceIn(3_000L, 30_000L)
        val clipDurationNs = clipDurationMs * 1_000_000L

        val (actualRes, selectedMime, selectedCodecInfo) = withContext(Dispatchers.Default) {
            selectBestVideoEncoder(requestedResolution)
        }
        val outW = actualRes.width
        val outH = actualRes.height
        val targetBitrate = if (selectedMime == MediaFormat.MIMETYPE_VIDEO_HEVC) actualRes.hevcBitrate else actualRes.avcBitrate
        ObsidianLog.i(TAG, "Story export config: requested=${requestedResolution.label}, actual=${actualRes.label} (${outW}x${outH}), mime=$selectedMime, bitrate=${targetBitrate / 1_000_000}Mbps")

        return coroutineScope {
        // Download the audio stream via OkHttp right at t=0 in parallel with video recording so:
        // (1) YouTube tokens never expire mid-export, and (2) MediaExtractor reads a local file.
        val audioDownloadDeferred = if (audioSource != null) {
            async(Dispatchers.IO) {
                downloadAudioToFile(audioSource, audioTmpFile)
            }
        } else null

        val deterministicClock = onExportFrameClock != null
        val initialClipOffsetMs: Long
        if (deterministicClock) {
            // Deterministic clock starts cleanly at exact 0:00.000 matching audio start (clipRange.first).
            onExportFrameClock!!.invoke(0L)
            delay(48L)
            initialClipOffsetMs = 0L
        } else {
            val waitStart = SystemClock.elapsedRealtime()
            var playingSince = 0L
            var baselinePos = positionMsProvider()
            while (SystemClock.elapsedRealtime() - waitStart < 6_000L) {
                if (isPlayingProvider()) {
                    val nowPos = positionMsProvider()
                    if (playingSince == 0L) {
                        playingSince = SystemClock.elapsedRealtime()
                        baselinePos = nowPos
                    } else if (nowPos > baselinePos || SystemClock.elapsedRealtime() - playingSince >= 450L) {
                        break
                    }
                } else {
                    playingSince = 0L
                    baselinePos = positionMsProvider()
                }
                delay(16L)
            }
            delay(80L)
            initialClipOffsetMs = positionMsProvider().coerceIn(0L, (clipDurationMs - 1_000L).coerceAtLeast(0L))
        }
        val fixedBounds = captureBoundsProvider()
        val (capW, capH) = computeCaptureBufferSize(
            targetWidth = outW,
            targetHeight = outH,
            boundsWidth = (fixedBounds?.right ?: outW) - (fixedBounds?.left ?: 0),
            boundsHeight = (fixedBounds?.bottom ?: outH) - (fixedBounds?.top ?: 0),
        )

        // Dedicated background HandlerThread for PixelCopy callbacks so UI frames never block capture.
        val copyThread = HandlerThread("StoryPixelCopy").apply { start() }
        val copyHandler = Handler(copyThread.looper)

        // Single dedicated thread owns EGL14 context + GLES20 texture + MediaCodec Surface drain.
        val glExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "StoryGlEncoder").apply { priority = Thread.NORM_PRIORITY + 1 }
        }
        val glDispatcher = glExecutor.asCoroutineDispatcher()

        val encoderFormat = MediaFormat.createVideoFormat(selectedMime, outW, outH).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, targetBitrate)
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

        // Double-buffered capture bitmaps sized to min(output, previewBounds); GLES20 bilinearly scales to exact output resolution.
        val captureBuffers = arrayOf(
            Bitmap.createBitmap(capW, capH, Bitmap.Config.ARGB_8888),
            Bitmap.createBitmap(capW, capH, Bitmap.Config.ARGB_8888),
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
                val codec = if (selectedCodecInfo != null) {
                    runCatching { MediaCodec.createByCodecName(selectedCodecInfo.name) }
                        .getOrElse { MediaCodec.createEncoderByType(selectedMime) }
                } else {
                    MediaCodec.createEncoderByType(selectedMime)
                }
                val configured = runCatching {
                    codec.configure(encoderFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                }.onFailure { err ->
                    ObsidianLog.w(TAG, "Primary encoder config (${actualRes.label} $selectedMime) failed: ${err.javaClass.simpleName}: ${err.message}")
                }.isSuccess
                if (!configured) {
                    val fallbackFormat = MediaFormat.createVideoFormat(selectedMime, outW, outH).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                        setInteger(MediaFormat.KEY_BIT_RATE, (targetBitrate * 3L / 4L).toInt())
                        setInteger(MediaFormat.KEY_FRAME_RATE, VIDEO_FPS)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL_SEC)
                    }
                    codec.reset()
                    codec.configure(fallbackFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                }
                val surf = codec.createInputSurface()
                codec.start()
                encoder = codec
                inputSurface = surf
                muxer = MediaMuxer(videoOnlyFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                eglPresenter = StoryEglBitmapPresenter(surf, outW, outH)
            }

            var startNs = SystemClock.elapsedRealtimeNanos()
            var frameIndex = 0L
            var lastPtsNs = -1L
            var lastProgressMs = 0L
            var lastPercent = -1
            var hasFrame = false
            var consecutiveCopyFailures = 0

            while (true) {
                val targetPtsNs = frameIndex * FRAME_INTERVAL_NS
                if (targetPtsNs >= clipDurationNs) break
                val frameMs = targetPtsNs / 1_000_000L

                if (deterministicClock) {
                    onExportFrameClock!!.invoke(frameMs)
                }

                val bounds = captureBoundsProvider() ?: fixedBounds
                if (bounds != null && (bounds.right - bounds.left) >= 16 && (bounds.bottom - bounds.top) >= 16) {
                    val bmp = captureBuffers[bufIndex]
                    // Always construct a fresh Rect per PixelCopy call because Android's framework
                    // mutates srcRect in place (insets/clamping), which otherwise drifts, stretches,
                    // and walks off-screen into black frames on repeated calls.
                    val copied = captureWindowRect(window, bounds.toRect(), bmp, copyHandler)
                    if (copied) {
                        consecutiveCopyFailures = 0
                        if (!hasFrame) {
                            hasFrame = true
                            startNs = SystemClock.elapsedRealtimeNanos()
                        }
                        val chosen = bmp
                        bufIndex = 1 - bufIndex
                        // Strict exact 30.000fps CFR timestamps eliminate Instagram 2-1-2-1 lyric judder.
                        val ptsNs = max(lastPtsNs + 1_000_000L, targetPtsNs)
                        lastPtsNs = ptsNs
                        withContext(glDispatcher) {
                            eglPresenter?.drawAndSwap(chosen, ptsNs)
                            drainVideo(waitForEos = false)
                        }
                    } else if (hasFrame) {
                        consecutiveCopyFailures++
                        if (consecutiveCopyFailures >= VIDEO_FPS * 3) {
                            error("Lost preview surface during story capture")
                        }
                        val ptsNs = max(lastPtsNs + 1_000_000L, targetPtsNs)
                        lastPtsNs = ptsNs
                        withContext(glDispatcher) {
                            eglPresenter?.drawAndSwap(captureBuffers[1 - bufIndex], ptsNs)
                            drainVideo(waitForEos = false)
                        }
                    } else {
                        consecutiveCopyFailures++
                        if (consecutiveCopyFailures >= VIDEO_FPS * 2) {
                            error("Unable to capture preview frames")
                        }
                        delay(16L)
                        continue
                    }
                } else {
                    consecutiveCopyFailures++
                    if (consecutiveCopyFailures >= VIDEO_FPS * 2) {
                        error("Preview bounds unavailable during story capture")
                    }
                    delay(16L)
                    continue
                }

                val pct = ((targetPtsNs.toFloat() / clipDurationNs.toFloat()) * 100f).toInt().coerceIn(0, 100)
                if (frameMs - lastProgressMs >= PROGRESS_THROTTLE_MS && pct != lastPercent) {
                    lastProgressMs = frameMs
                    lastPercent = pct
                    onProgress((pct / 100f) * 0.84f, "Rendering ${actualRes.label} · $pct%…")
                }

                frameIndex++
                if (!deterministicClock) {
                    val nextTargetWallNs = startNs + frameIndex * FRAME_INTERVAL_NS
                    val remainNs = nextTargetWallNs - SystemClock.elapsedRealtimeNanos()
                    if (remainNs > 2_000_000L) {
                        delay(remainNs / 1_000_000L)
                    } else {
                        val wallElapsedNs = (SystemClock.elapsedRealtimeNanos() - startNs).coerceAtLeast(0L)
                        val wallIdx = wallElapsedNs / FRAME_INTERVAL_NS
                        if (wallIdx > frameIndex + 1L) frameIndex = wallIdx
                    }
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

        var downloadedAudioFile: File? = null
        withContext(Dispatchers.IO) {
            try {
                if (audioSource != null) {
                    onProgress(0.88f, "Syncing audio…")
                    val downloadedFile = runCatching { audioDownloadDeferred?.await() }
                        .onFailure { err ->
                            if (err is CancellationException) throw err
                            ObsidianLog.w(TAG, "Audio download await failed: ${err.javaClass.simpleName}: ${err.message}")
                        }
                        .getOrNull()
                    downloadedAudioFile = downloadedFile
                    if (downloadedFile == null) {
                        ObsidianLog.w(TAG, "Story audio download returned null (url=${audioSource.url.substringBefore('?').takeLast(40)})")
                    }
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
                    ObsidianLog.w(TAG, "Story export finished WITHOUT audio: ${actualRes.label} (${outFile.length()}B)")
                } else {
                    videoOnlyFile.delete()
                    ObsidianLog.i(TAG, "Story export finished WITH audio: ${actualRes.label} (${outFile.length()}B)")
                }
                onProgress(1f, "Ready")
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
                StoryExportResult(outFile, uri, hasAudio = audioWritten, resolution = actualRes)
            } finally {
                audioDownloadDeferred?.cancel()
                videoOnlyFile.delete()
                audioTmpFile.delete()
                downloadedAudioFile?.delete()
            }
        }
        }
    }

    /** Computes a safe, overflow-free Range chunk size (never returns Long.MAX_VALUE). */
    internal fun resolveStoryChunkSize(rawMaxRange: Long): Long =
        if (rawMaxRange in 1L..SAFE_CHUNK_BYTES) rawMaxRange else SAFE_CHUNK_BYTES

    private const val SAFE_CHUNK_BYTES = 2L * 1024L * 1024L

    private fun audioTempExtension(source: SourceStream?): String {
        if (source == null) return "m4a"
        val hint = listOfNotNull(
            source.format.codec,
            source.url.substringBefore('?'),
        ).joinToString(" ").lowercase()
        return when {
            "webm" in hint || "opus" in hint -> "webm"
            "flac" in hint -> "flac"
            "mpeg" in hint || "mp3" in hint -> "mp3"
            "ogg" in hint || "vorbis" in hint -> "ogg"
            else -> "m4a"
        }
    }

    internal fun looksLikeHlsPlaylist(bytes: ByteArray, length: Int = bytes.size): Boolean {
        val checkLen = min(length, 64)
        if (checkLen < 7) return false
        val head = String(bytes, 0, checkLen, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        return head.startsWith("#EXTM3U")
    }

    internal fun isLikelyValidAudioHeader(bytes: ByteArray, length: Int = bytes.size): Boolean {
        if (length < 12) return false
        val headText = String(bytes, 0, min(length, 32), Charsets.UTF_8).trimStart()
        if (headText.startsWith("#EXTM3U") || headText.startsWith("<!") || headText.startsWith("<html", ignoreCase = true) || headText.startsWith("{")) {
            return false
        }
        return true
    }

    private fun downloadAudioToFile(source: SourceStream, dest: File): File? {
        val scheme = runCatching { Uri.parse(source.url).scheme?.lowercase() }.getOrNull()
        if (scheme == "content" || scheme == "file") return null
        if (scheme != "http" && scheme != "https") return null
        return runCatching {
            val headers = StreamHealthProber.mergeHeadersForProbe(source.url, source.headers)
            if (StreamContainer.isManifest(source.url)) {
                return downloadHlsAudioToFile(source.url, headers, dest)
            }
            val chunkSize = resolveStoryChunkSize(YouTubeInnertubeResolver.maxRangeBytesForStreamUrl(source.url))
            val buf = ByteArray(16 * 1024)
            var total = 0L
            var firstBytes = ByteArray(0)
            dest.outputStream().use { output ->
                var offset = 0L
                var knownLength = -1L
                var finishedChunks = false
                while (!finishedChunks && (knownLength < 0L || offset < knownLength)) {
                    val remaining = if (knownLength > 0L) (knownLength - offset) else chunkSize
                    val span = min(chunkSize, remaining).coerceAtLeast(1L)
                    val end = offset + span - 1L
                    val reqBuilder = Request.Builder().url(source.url).get()
                    headers.forEach { (k, v) ->
                        if (!k.equals("range", ignoreCase = true) && v.isNotBlank()) {
                            reqBuilder.header(k, v)
                        }
                    }
                    reqBuilder.header("Range", "bytes=$offset-$end")
                    audioHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                        if (resp.code == 416 && offset > 0L) {
                            knownLength = offset
                            finishedChunks = true
                            return@use
                        }
                        if (!resp.isSuccessful) {
                            ObsidianLog.w(TAG, "Audio chunk download HTTP ${resp.code} for story export")
                            return null
                        }
                        val body = resp.body ?: return null
                        val contentType = resp.header("Content-Type").orEmpty().lowercase()
                        if (offset == 0L && "mpegurl" in contentType) {
                            val playlistText = body.string()
                            return downloadHlsFromText(source.url, playlistText, headers, dest)
                        }
                        if (resp.code == 206) {
                            val contentRange = resp.header("Content-Range")
                            val parsedTotal = contentRange?.substringAfter('/', "")?.trim()?.toLongOrNull()
                            if (parsedTotal != null && parsedTotal > 0L) knownLength = parsedTotal
                        } else if (resp.code == 200) {
                            if (offset > 0L) return null
                            val cl = resp.header("Content-Length")?.toLongOrNull()
                            if (cl != null && cl > 0L) knownLength = cl
                        }
                        var chunkRead = 0L
                        body.byteStream().use { input ->
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                if (firstBytes.isEmpty() && read > 0) {
                                    firstBytes = buf.copyOf(min(read, 64))
                                    if (looksLikeHlsPlaylist(firstBytes)) {
                                        // Rare case where HLS playlist lacked Content-Type header.
                                        val rest = input.readBytes()
                                        val fullPlaylist = String(buf, 0, read, Charsets.UTF_8) + String(rest, Charsets.UTF_8)
                                        return downloadHlsFromText(source.url, fullPlaylist, headers, dest)
                                    }
                                }
                                chunkRead += read
                                total += read
                                if (total > MAX_AUDIO_DOWNLOAD_BYTES) {
                                    ObsidianLog.w(TAG, "Audio download exceeded cap (${total}B)")
                                    return null
                                }
                                output.write(buf, 0, read)
                            }
                        }
                        if (chunkRead <= 0L) {
                            finishedChunks = true
                        } else {
                            offset += chunkRead
                            if (resp.code == 200) finishedChunks = true
                        }
                    }
                }
            }
            if (total <= 1024L || !dest.isFile) return null
            if (!isLikelyValidAudioHeader(firstBytes)) {
                val hex = firstBytes.take(16).joinToString("") { "%02x".format(it) }
                ObsidianLog.w(TAG, "Downloaded story audio has invalid header (${total}B, hex=$hex)")
                dest.delete()
                return null
            }
            dest
        }.onFailure { err ->
            if (err is CancellationException) throw err
            ObsidianLog.w(TAG, "Audio prefetch failed: ${err.javaClass.simpleName}: ${err.message}")
            dest.delete()
        }.getOrNull()
    }

    private fun downloadHlsAudioToFile(
        playlistUrl: String,
        headers: Map<String, String>,
        dest: File,
        depth: Int = 0,
    ): File? {
        if (depth > 2) return null
        val reqBuilder = Request.Builder().url(playlistUrl).get()
        headers.forEach { (k, v) -> if (!k.equals("range", ignoreCase = true) && v.isNotBlank()) reqBuilder.header(k, v) }
        val text = audioHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                ObsidianLog.w(TAG, "HLS playlist HTTP ${resp.code} for story export")
                return null
            }
            resp.body?.string() ?: return null
        }
        return downloadHlsFromText(playlistUrl, text, headers, dest, depth = depth)
    }

    /**
     * Picks the best audio-bearing media playlist URL from an HLS master playlist.
     * Prefers dedicated `#EXT-X-MEDIA:TYPE=AUDIO` renditions (`DEFAULT=YES`, highest numeric `GROUP-ID`),
     * then audio-only/muxed `#EXT-X-STREAM-INF` variants whose `CODECS` include an audio codec.
     */
    internal fun selectHlsAudioPlaylistUrl(playlistUrl: String, lines: List<String>): String? {
        val baseUrl = playlistUrl.toHttpUrlOrNull() ?: return null
        val uriRegex = Regex("""URI="([^"]+)"""")
        val groupRegex = Regex("""GROUP-ID="([^"]+)"""")
        val codecsRegex = Regex("""CODECS="([^"]+)"""")
        val audioCodecTokens = listOf("mp4a", "opus", "vorbis", "flac", "ac-3", "ec-3", "mp3")
        val videoCodecTokens = listOf("avc1", "avc3", "hvc1", "hev1", "vp09", "vp9", "av01")

        // 1. Dedicated audio rendition (#EXT-X-MEDIA:TYPE=AUDIO,...,URI="...").
        val audioRenditions = lines.mapNotNull { line ->
            if (!line.startsWith("#EXT-X-MEDIA:")) return@mapNotNull null
            if (!Regex("""\bTYPE=AUDIO\b""").containsMatchIn(line)) return@mapNotNull null
            val rawUri = uriRegex.find(line)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val resolved = baseUrl.resolve(rawUri)?.toString() ?: return@mapNotNull null
            val isDefault = Regex("""\bDEFAULT=YES\b""").containsMatchIn(line)
            val isAuto = Regex("""\bAUTOSELECT=YES\b""").containsMatchIn(line)
            val groupNum = groupRegex.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            val score = (if (isDefault) 10_000 else 0) + (if (isAuto) 2_000 else 0) + groupNum.coerceIn(0, 999)
            score to resolved
        }
        if (audioRenditions.isNotEmpty()) {
            return audioRenditions.maxByOrNull { it.first }?.second
        }

        // 2. Fallback to #EXT-X-STREAM-INF variants — prefer audio-only, then muxed audio+video.
        val variants = mutableListOf<Pair<Int, String>>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                val uriLine = lines.drop(i + 1).firstOrNull { !it.startsWith("#") }
                if (uriLine != null) {
                    val resolved = baseUrl.resolve(uriLine)?.toString()
                    if (resolved != null) {
                        val codecs = codecsRegex.find(line)?.groupValues?.getOrNull(1)?.lowercase().orEmpty()
                        val hasAudio = audioCodecTokens.any { it in codecs }
                        val hasVideo = videoCodecTokens.any { it in codecs }
                        val score = when {
                            hasAudio && !hasVideo -> 300
                            hasAudio && hasVideo -> 200
                            codecs.isBlank() -> 100
                            else -> -100 // video-only stream (e.g. avc1 without mp4a)
                        }
                        variants.add(score to resolved)
                    }
                }
            }
            i++
        }
        val bestVariant = variants.maxByOrNull { it.first }
        if (bestVariant != null && bestVariant.first >= 0) return bestVariant.second
        return null
    }

    private fun downloadHlsFromText(playlistUrl: String, text: String, headers: Map<String, String>, dest: File, depth: Int = 0): File? {
        if (depth > 2) return null
        val baseUrl = playlistUrl.toHttpUrlOrNull() ?: return null
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        // Master playlist -> follow the audio rendition / audio-capable variant playlist.
        if (lines.any { it.startsWith("#EXT-X-STREAM-INF") || it.startsWith("#EXT-X-MEDIA:") }) {
            val nextUrl = selectHlsAudioPlaylistUrl(playlistUrl, lines)
            if (nextUrl == null) {
                ObsidianLog.w(TAG, "HLS master playlist has no audio rendition or audio-capable variant")
                return null
            }
            ObsidianLog.i(TAG, "HLS master playlist -> selected audio playlist (depth=${depth + 1})")
            return downloadHlsAudioToFile(nextUrl, headers, dest.also { it.delete() }, depth = depth + 1)
        }
        val segmentUrls = mutableListOf<String>()
        lines.firstOrNull { it.startsWith("#EXT-X-MAP:") }?.let { mapLine ->
            val rawUri = Regex("""URI="([^"]+)"""").find(mapLine)?.groupValues?.getOrNull(1)
            if (rawUri != null) baseUrl.resolve(rawUri)?.toString()?.let(segmentUrls::add)
        }
        lines.filter { !it.startsWith("#") }.forEach { seg ->
            baseUrl.resolve(seg)?.toString()?.let(segmentUrls::add)
        }
        if (segmentUrls.isEmpty()) return null
        var total = 0L
        var firstBytes = ByteArray(0)
        val buf = ByteArray(16 * 1024)
        dest.outputStream().use { output ->
            for (segUrl in segmentUrls) {
                val segReq = Request.Builder().url(segUrl).get()
                headers.forEach { (k, v) -> if (!k.equals("range", ignoreCase = true) && v.isNotBlank()) segReq.header(k, v) }
                audioHttpClient.newCall(segReq.build()).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        ObsidianLog.w(TAG, "HLS segment HTTP ${resp.code} for story export")
                        dest.delete()
                        return null
                    }
                    resp.body?.byteStream()?.use { input ->
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            if (firstBytes.isEmpty() && read > 0) {
                                firstBytes = buf.copyOf(min(read, 16))
                            }
                            total += read
                            if (total > MAX_AUDIO_DOWNLOAD_BYTES) {
                                ObsidianLog.w(TAG, "HLS audio download exceeded cap (${total}B)")
                                dest.delete()
                                return null
                            }
                            output.write(buf, 0, read)
                        }
                    } ?: run {
                        dest.delete()
                        return null
                    }
                }
            }
        }
        if (total <= 1024L || !dest.isFile) {
            dest.delete()
            return null
        }
        // Rename container extension to match actual HLS segment bytes so MediaExtractor picks the right demuxer.
        val detectedExt = when {
            firstBytes.size >= 1 && (firstBytes[0].toInt() and 0xFF) == 0x47 -> "ts"
            firstBytes.size >= 2 && (firstBytes[0].toInt() and 0xFF) == 0xFF && (firstBytes[1].toInt() and 0xF0) == 0xF0 -> "aac"
            else -> dest.extension.ifBlank { "m4a" }
        }
        val finalFile = if (!dest.extension.equals(detectedExt, ignoreCase = true)) {
            val renamed = File(dest.parentFile, "${dest.nameWithoutExtension}.$detectedExt")
            if (renamed.exists()) renamed.delete()
            if (dest.renameTo(renamed)) renamed else dest
        } else dest
        return finalFile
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

    private fun pruneOldExports(context: Context, dir: File) {
        val now = System.currentTimeMillis()
        val staleTempCutoffMs = 10L * 60L * 1000L
        // Clean orphaned temp video/audio files left by crashes or killed exports.
        dir.listFiles { f ->
            (f.name.startsWith("video_tmp_") || f.name.startsWith("audio_tmp_")) &&
                now - f.lastModified() > staleTempCutoffMs
        }.orEmpty().forEach { it.delete() }

        val files = dir.listFiles { f -> f.extension == "mp4" && !f.name.startsWith("video_tmp_") }.orEmpty()
        if (files.size > 6) {
            files.sortedByDescending { it.lastModified() }.drop(6).forEach { oldFile ->
                runCatching {
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", oldFile)
                    context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                oldFile.delete()
            }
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
                    audioExtractor.setDataSource(localAudioFile.absolutePath)
                    true
                }.recoverCatching {
                    FileInputStream(localAudioFile).use { fis ->
                        audioExtractor.setDataSource(fis.fd, 0L, localAudioFile.length())
                    }
                    true
                }.onFailure { err ->
                    val hexHead = runCatching {
                        localAudioFile.inputStream().use { input ->
                            val b = ByteArray(16)
                            val n = input.read(b)
                            if (n > 0) b.take(n).joinToString("") { "%02x".format(it) } else "empty"
                        }
                    }.getOrDefault("err")
                    ObsidianLog.w(
                        TAG,
                        "Local audio extractor failed (${localAudioFile.name}, ${localAudioFile.length()}B, head=$hexHead): " +
                            "${err.javaClass.simpleName}: ${err.message}"
                    )
                }.getOrDefault(false)
            }
            if (!audioSourceBound) {
                if (uri.scheme == "content" || uri.scheme == "file") {
                    audioExtractor.setDataSource(context, uri, headers)
                } else {
                    ObsidianLog.w(TAG, "Skipping remote MediaExtractor HTTP fallback after OkHttp download failed")
                    return false
                }
            }
            val aTrackIdx = findTrackByPrefix(audioExtractor, "audio/")
            if (aTrackIdx == null) {
                val mimes = (0 until audioExtractor.trackCount).joinToString(",") { idx ->
                    runCatching { audioExtractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME) ?: "?" }.getOrDefault("?")
                }
                ObsidianLog.w(
                    TAG,
                    "No audio track found in ${localAudioFile?.name ?: "remote"} (${localAudioFile?.length() ?: -1L}B, tracks=${audioExtractor.trackCount}, mimes=[$mimes])"
                )
                return false
            }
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

            val buf = allocateCopyBuffer(videoFormat, audioFormat)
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
        var sampleRate = if (audioFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
            audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        } else 44_100
        var channels = if (audioFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
            audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
        } else 2
        var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT

        val videoExtractor = MediaExtractor()
        val decoder = MediaCodec.createDecoderByType(srcMime)
        var encoder: MediaCodec? = null
        var fxProcessor: Spatial8dReverbProcessor? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        fun ensureEncoderStarted(format: MediaFormat?): MediaCodec {
            encoder?.let { return it }
            if (format != null) {
                if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8_000)
                }
                if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
                }
                if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                    pcmEncoding = format.getInteger(MediaFormat.KEY_PCM_ENCODING)
                }
            }
            if (audioEffectConfig.isActive) {
                fxProcessor = Spatial8dReverbProcessor().apply {
                    configure(sampleRate, channels)
                    applyConfig(audioEffectConfig)
                    snapParametersToTarget()
                    resetPhase()
                }
            }
            val aacFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            }
            return MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also { enc ->
                enc.configure(aacFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                enc.start()
                encoder = enc
            }
        }

        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            val vTrackIdx = findTrackByPrefix(videoExtractor, "video/") ?: return false
            videoExtractor.selectTrack(vTrackIdx)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                audioFormat.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            }
            decoder.configure(audioFormat, null, null, 0)
            decoder.start()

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
            var totalPcmFrames = 0L
            val maxPcmFrames = (clipDurationMs * sampleRate.toLong()) / 1_000L

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outV = muxer.addTrack(videoFormat)
            var outA = -1
            val vBuf = allocateCopyBuffer(videoFormat)
            val vInfo = MediaCodec.BufferInfo()
            var videoCopied = false

            fun drainEncoder() {
                val enc = encoder ?: return
                while (true) {
                    val encOutIdx = enc.dequeueOutputBuffer(encInfo, TIMEOUT_US)
                    when {
                        encOutIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                        encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (!muxerStarted) {
                                outA = muxer.addTrack(enc.outputFormat)
                                muxer.start()
                                muxerStarted = true
                            }
                            if (!videoCopied && muxerStarted) {
                                copyTrack(videoExtractor, muxer, outV, vBuf, vInfo, 0L, Long.MAX_VALUE, 0L)
                                videoCopied = true
                            }
                        }
                        encOutIdx >= 0 -> {
                            val encData = enc.getOutputBuffer(encOutIdx)
                            if ((encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) encInfo.size = 0
                            if (encInfo.size > 0 && encData != null && muxerStarted && outA >= 0) {
                                if (firstEncodedUs < 0L) firstEncodedUs = encInfo.presentationTimeUs
                                encInfo.presentationTimeUs = (encInfo.presentationTimeUs - firstEncodedUs).coerceAtLeast(0L)
                                encData.position(encInfo.offset)
                                encData.limit(encInfo.offset + encInfo.size)
                                muxer.writeSampleData(outA, encData, encInfo)
                            }
                            enc.releaseOutputBuffer(encOutIdx, false)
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
                val enc = encoder ?: return
                while (pendingOffset < pcm.size) {
                    val encInIdx = enc.dequeueInputBuffer(TIMEOUT_US)
                    if (encInIdx < 0) {
                        drainEncoder()
                        return
                    }
                    val encIn = enc.getInputBuffer(encInIdx) ?: return
                    encIn.clear()
                    val chunk = min(encIn.remaining(), pcm.size - pendingOffset)
                    encIn.put(pcm, pendingOffset, chunk)
                    val frameBytes = (channels * 2).coerceAtLeast(2)
                    val slicePtsUs = if (sampleRate > 0) {
                        totalPcmFrames * 1_000_000L / sampleRate.toLong()
                    } else 0L
                    enc.queueInputBuffer(encInIdx, 0, chunk, slicePtsUs, 0)
                    pendingOffset += chunk
                    totalPcmFrames += chunk.toLong() / frameBytes.toLong()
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
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val fmt = decoder.outputFormat
                            if (encoder == null) {
                                ensureEncoderStarted(fmt)
                            } else if (fmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                pcmEncoding = fmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            }
                        }
                        outIdx >= 0 -> {
                            val isEos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            if (decInfo.size > 0 && decInfo.presentationTimeUs >= startUs) {
                                val fmt = runCatching { decoder.outputFormat }.getOrNull()
                                ensureEncoderStarted(fmt)
                                val pcmBuf = decoder.getOutputBuffer(outIdx)
                                if (pcmBuf != null) {
                                    pcmBuf.position(decInfo.offset)
                                    pcmBuf.limit(decInfo.offset + decInfo.size)
                                    val rawBytes = ByteArray(pcmBuf.remaining())
                                    pcmBuf.get(rawBytes)
                                    val relPtsUs = (decInfo.presentationTimeUs - startUs).coerceAtLeast(0L)
                                    val actualEncoding = fmt?.let {
                                        if (it.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                            it.getInteger(MediaFormat.KEY_PCM_ENCODING)
                                        } else pcmEncoding
                                    } ?: pcmEncoding
                                    val pcm16 = convertPcmTo16BitLe(rawBytes, actualEncoding)
                                    if (pcm16 != null) {
                                        val frameBytes = (channels * 2).coerceAtLeast(2)
                                        val maxFramesNow = (clipDurationMs * sampleRate.toLong()) / 1_000L
                                        val remainingFrames = (maxFramesNow - totalPcmFrames).coerceAtLeast(0L)
                                        if (remainingFrames <= 0L) {
                                            decodeDone = true
                                        } else {
                                            val maxBytesNow = (remainingFrames * frameBytes.toLong()).coerceAtMost(pcm16.size.toLong()).toInt()
                                            val trimmedPcm = if (maxBytesNow < pcm16.size) pcm16.copyOf(maxBytesNow) else pcm16
                                            val curStartMs = if (sampleRate > 0) totalPcmFrames * 1_000L / sampleRate.toLong() else relPtsUs / 1_000L
                                            fxProcessor?.processPcm16Le(
                                                pcm = trimmedPcm,
                                                channels = channels,
                                            )
                                            applyStoryPcmAutomixFade(
                                                pcm = trimmedPcm,
                                                sampleRate = sampleRate,
                                                channels = channels,
                                                startPtsMs = curStartMs,
                                                clipDurationMs = clipDurationMs,
                                            )
                                            pendingPcm = trimmedPcm
                                            pendingOffset = 0
                                        }
                                    }
                                }
                            }
                            decoder.releaseOutputBuffer(outIdx, false)
                            if (isEos) decodeDone = true
                        }
                    }
                }
                flushPendingPcm()
                if (decodeDone && pendingPcm == null && !encoderEosQueued) {
                    val enc = encoder ?: return false
                    val encInIdx = enc.dequeueInputBuffer(TIMEOUT_US)
                    if (encInIdx >= 0) {
                        enc.queueInputBuffer(encInIdx, 0, 0, clipDurationMs * 1_000L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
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
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }

    /** Converts non-16-bit decoder PCM outputs (float, 24-bit, 32-bit) to 16-bit little-endian PCM. */
    internal fun convertPcmTo16BitLe(raw: ByteArray, pcmEncoding: Int): ByteArray? = when (pcmEncoding) {
        AudioFormat.ENCODING_PCM_16BIT -> raw
        AudioFormat.ENCODING_PCM_FLOAT -> {
            val frames = raw.size / 4
            if (frames <= 0) null else ByteArray(frames * 2).also { out ->
                val bb = ByteBuffer.wrap(raw).order(ByteOrder.nativeOrder())
                for (i in 0 until frames) {
                    val sample = (bb.getFloat(i * 4).coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767)
                    out[i * 2] = (sample and 0xFF).toByte()
                    out[i * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
                }
            }
        }
        21 /* AudioFormat.ENCODING_PCM_24BIT_PACKED */ -> {
            val samples = raw.size / 3
            if (samples <= 0) null else ByteArray(samples * 2).also { out ->
                for (i in 0 until samples) {
                    out[i * 2] = raw[i * 3 + 1]
                    out[i * 2 + 1] = raw[i * 3 + 2]
                }
            }
        }
        22 /* AudioFormat.ENCODING_PCM_32BIT */ -> {
            val samples = raw.size / 4
            if (samples <= 0) null else ByteArray(samples * 2).also { out ->
                for (i in 0 until samples) {
                    out[i * 2] = raw[i * 4 + 2]
                    out[i * 2 + 1] = raw[i * 4 + 3]
                }
            }
        }
        else -> {
            ObsidianLog.w(TAG, "Unsupported decoder PCM encoding=$pcmEncoding for story export")
            null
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
        initialBuffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        startUs: Long,
        endUs: Long,
        offsetBaseUs: Long,
    ) {
        var buffer = initialBuffer
        var firstSampleUs = -1L
        while (true) {
            // Proactively grow buffer on API 28+ when extractor reports a larger compressed frame (e.g. 4K IDR).
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val needed = extractor.sampleSize
                if (needed > buffer.capacity()) {
                    val nextCap = nextCopyBufferSize(buffer.capacity(), needed)
                    if (nextCap != null) {
                        buffer = ByteBuffer.allocateDirect(nextCap)
                    }
                }
            }
            buffer.clear()
            val sampleSize = try {
                extractor.readSampleData(buffer, 0)
            } catch (e: IllegalArgumentException) {
                val nextCap = nextCopyBufferSize(buffer.capacity()) ?: throw e
                ObsidianLog.i(TAG, "Growing mux copy buffer from ${buffer.capacity()}B to ${nextCap}B")
                buffer = ByteBuffer.allocateDirect(nextCap)
                continue
            }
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
    private var phaseLoc = 0
    private var ditherFrame = 0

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
        phaseLoc = GLES20.glGetUniformLocation(program, "uFramePhase")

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
        if (phaseLoc >= 0) {
            GLES20.glUniform1f(phaseLoc, (ditherFrame and 7).toFloat())
            ditherFrame++
        }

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
            precision highp float;
            varying vec2 vTex;
            uniform sampler2D uTex;
            uniform float uFramePhase;

            // Interleaved Gradient Noise breaks up 8-bit yuv420p dark-gradient banding
            // before both our encoder and Instagram's Story re-compressor touch the frame.
            float ign(vec2 p) {
                return fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715))));
            }

            void main() {
                vec4 c = texture2D(uTex, vTex);
                float luma = dot(c.rgb, vec3(0.2126, 0.7152, 0.0722));
                // Protect pure OLED black shadows and razor-sharp white lyrics text.
                float mask = smoothstep(0.004, 0.05, luma) * (1.0 - smoothstep(0.75, 0.96, luma));
                vec2 p = gl_FragCoord.xy + vec2(uFramePhase * 5.588238, uFramePhase * 11.176476);
                float n = ign(p) + ign(p + vec2(17.3, 31.7)) - 1.0;
                float amp = (1.75 / 255.0) * mask;
                gl_FragColor = vec4(clamp(c.rgb + vec3(n * amp), 0.0, 1.0), c.a);
            }
        """
    }
}
