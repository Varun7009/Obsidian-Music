package com.varun.obsidian.features.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.os.Build
import android.util.Log
import com.varun.obsidian.features.artist.ArtistCanvasSupport
import android.view.TextureView
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.roundToInt
import androidx.compose.runtime.compositionLocalOf
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.DefaultAllocator
import java.util.Locale

private const val TAG = "CanvasArtworkPlayer"
private const val REPAINT_TIMEOUT_MS = 700L

/** True while the full-screen player sheet completely covers navigation screens underneath. */
val LocalFullPlayerCovered = compositionLocalOf { false }

/** State-backed carrier for [LocalFullPlayerCovered] so transitions avoid recomposing the whole NavHost. */
val LocalFullPlayerCoveredState = compositionLocalOf<androidx.compose.runtime.State<Boolean>?> { null }

/**
 * Shared memory-bounded video decoder configuration for looping canvas and background video players.
 * Keeps ExoPlayer chunk buffers tiny (<= 6 MB / 5s) and caps resolution/bitrate so concurrent
 * canvas/artist/lyrics video surfaces never exhaust the process heap or HW codec pool.
 */
internal object CanvasVideoConfig {
    const val MAX_WIDTH_PX = 1080
    const val MAX_HEIGHT_PX = 1440
    const val MAX_BITRATE_BPS = 4_500_000
    const val TARGET_BUFFER_BYTES = 6 * 1024 * 1024
    const val MIN_BUFFER_MS = 1_500
    const val MAX_BUFFER_MS = 5_000
    const val BUFFER_FOR_PLAYBACK_MS = 500
    const val BUFFER_FOR_REBUFFER_MS = 1_000
    const val DEFAULT_FRAME_CAPTURE_INTERVAL_MS = 66L
    const val MAX_CAPTURE_HEIGHT_PX = 240
    const val MAX_CAPTURE_WIDTH_PX = 320

    fun resolveCaptureIntervalMs(refreshFrameEveryMs: Long?): Long =
        (refreshFrameEveryMs ?: DEFAULT_FRAME_CAPTURE_INTERVAL_MS).coerceAtLeast(33L)

    fun shouldCaptureFrame(
        rendered: Boolean,
        isPlaying: Boolean,
        isLyricsOpen: Boolean,
        presentationAlpha: Float,
    ): Boolean = rendered && isPlaying && !isLyricsOpen && presentationAlpha > 0.02f

    @androidx.annotation.OptIn(UnstableApi::class)
    fun buildLoadControl(): DefaultLoadControl =
        DefaultLoadControl.Builder()
            .setAllocator(DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE))
            .setBufferDurationsMs(
                MIN_BUFFER_MS,
                MAX_BUFFER_MS,
                BUFFER_FOR_PLAYBACK_MS,
                BUFFER_FOR_REBUFFER_MS,
            )
            .setTargetBufferBytes(TARGET_BUFFER_BYTES)
            .setPrioritizeTimeOverSizeThresholds(false)
            .setBackBuffer(0, false)
            .build()

    @androidx.annotation.OptIn(UnstableApi::class)
    fun buildExoPlayer(
        context: Context,
        maxWidth: Int = MAX_WIDTH_PX,
        maxHeight: Int = MAX_HEIGHT_PX,
        maxBitrateBps: Int = MAX_BITRATE_BPS,
        mediaSourceFactory: MediaSource.Factory? = null,
    ): ExoPlayer {
        val renderersFactory = DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)
            .forceDisableMediaCodecAsynchronousQueueing()
        val selector = androidx.media3.exoplayer.trackselection.DefaultTrackSelector(context).apply {
            setParameters(buildUponParameters().setExceedRendererCapabilitiesIfNecessary(false))
        }
        val builder = ExoPlayer.Builder(context, renderersFactory)
            .setTrackSelector(selector)
            .setLoadControl(buildLoadControl())
        if (mediaSourceFactory != null) {
            builder.setMediaSourceFactory(mediaSourceFactory)
        }
        return builder.build().apply {
            volume = 0f
            repeatMode = Player.REPEAT_MODE_ONE
            videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                .setMaxVideoSize(maxWidth, maxHeight)
                .setMaxVideoBitrate(maxBitrateBps)
                .build()
        }
    }
}

enum class CanvasContentMode {
    /** Crop the clip to fill the view entirely — Full-bleed edge-to-edge treatment. */
    CROP,
    /** Contain a portrait clip, leaving transparent letterbox margins where it falls short. */
    FIT_PORTRAIT,
}

@Composable
fun rememberIsForeground(): Boolean {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var foreground by remember(lifecycle) {
        mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { owner, _ ->
            foreground = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return foreground
}

data class CanvasLightingNode(
    val x: Float = 0.5f,
    val luminance: Float = 0.0f,
    val tintColor: Color = Color.White,
)

data class CanvasLightingPeak(
    val lightX: Float = 0.5f,
    val luminance: Float = 0.5f,
    val tintColor: Color = Color.White,
    val contrast: Float = 0.5f,
)

data class CanvasLightingData(
    val nodes: List<CanvasLightingNode> = listOf(
        CanvasLightingNode(0.12f, 0f, Color.White),
        CanvasLightingNode(0.31f, 0f, Color.White),
        CanvasLightingNode(0.50f, 0f, Color.White),
        CanvasLightingNode(0.69f, 0f, Color.White),
        CanvasLightingNode(0.88f, 0f, Color.White),
    ),
    val sceneLuminance: Float = 0.5f,
    val maxLuminance: Float = 0.5f,
    val fullness: Float = 0.5f,
    val peaks: List<CanvasLightingPeak> = emptyList(),
)

/**
 * Hardware-accelerated looping motion video player.
 */
@Composable
fun CanvasArtworkPlayer(
    url: String,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    contentMode: CanvasContentMode = CanvasContentMode.CROP,
    alignPortraitTop: Boolean = false,
    onAspectRatioChanged: (Float) -> Unit = {},
    portraitRevealBounds: IntSize = IntSize.Zero,
    presentationAlpha: () -> Float = { 1f },
    onRenderedChanged: (Boolean) -> Unit = {},
    onCoverChanged: (Float) -> Unit = {},
    onFrameCaptured: (ImageBitmap) -> Unit = {},
    onLightingCaptured: ((data: CanvasLightingData) -> Unit)? = null,
    refreshFrameEveryMs: Long? = null,
    frameCapturePx: Int = 160,
    bottomFade: Float = 0f,
    bottomFadeEndPx: Float? = null,
    pausedForTransition: Boolean = false,
    isLyricsOpen: Boolean = false,
) {
    val context = LocalContext.current

    var blocked by remember(url) { mutableStateOf(!ArtistCanvasSupport.supportsVideoUrlNonBlocking(url)) }
    if (blocked) return
    var rendered by remember { mutableStateOf(false) }
    var hasRenderedFirstFrame by remember { mutableStateOf(false) }
    var clipAspect by remember { mutableFloatStateOf(0f) }
    var bounds by remember { mutableStateOf(IntSize.Zero) }
    var textureView by remember { mutableStateOf<TextureView?>(null) }
    val exoDelegateRef = remember { java.util.concurrent.atomic.AtomicReference<TextureView.SurfaceTextureListener?>(null) }
    val isDisposed = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    var frameTick by remember { mutableIntStateOf(0) }
    var surfaceGeneration by remember { mutableIntStateOf(0) }
    val savedSurfaceTextureRef = remember { java.util.concurrent.atomic.AtomicReference<SurfaceTexture?>(null) }
    val currentContentMode by rememberUpdatedState(contentMode)
    val currentAlignPortraitTop by rememberUpdatedState(alignPortraitTop)
    val currentPortraitRevealBounds by rememberUpdatedState(portraitRevealBounds)
    val currentPresentationAlpha by rememberUpdatedState(presentationAlpha)
    val reportAspect by rememberUpdatedState(onAspectRatioChanged)
    val currentFrameCapturePx by rememberUpdatedState(frameCapturePx)
    val currentIsLyricsOpen by rememberUpdatedState(isLyricsOpen)

    val targetHeight = frameCapturePx.coerceIn(120, CanvasVideoConfig.MAX_CAPTURE_HEIGHT_PX)
    val targetWidth = if (clipAspect > 0f) {
        (targetHeight * clipAspect).roundToInt().coerceIn(60, CanvasVideoConfig.MAX_CAPTURE_WIDTH_PX)
    } else {
        (targetHeight * 9 / 16).coerceAtLeast(60)
    }

    val pingPongBitmaps = remember(targetWidth, targetHeight) {
        Array(2) { Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888) }
    }

    val player = remember {
        CanvasVideoConfig.buildExoPlayer(context)
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                hasRenderedFirstFrame = true
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                val width = videoSize.width * videoSize.pixelWidthHeightRatio
                val aspect = if (width.isFinite() && width > 0f && videoSize.height > 0) {
                    width / videoSize.height
                } else 0f
                if (aspect != clipAspect) rendered = false
                clipAspect = aspect
                reportAspect(aspect)
                textureView?.applyContentTransform(clipAspect, currentContentMode, currentAlignPortraitTop)
                if (hasRenderedFirstFrame && aspect > 0f) {
                    rendered = true
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val chain = generateSequence<Throwable>(error) { it.cause }
                    .take(6)
                    .joinToString(" | ") { it.message.orEmpty() }
                if (ArtistCanvasSupport.isPermanentCodecOrFormatError(error.errorCode, chain)) {
                    ArtistCanvasSupport.markFailed(url)
                    blocked = true
                    player.stop()
                    player.clearMediaItems()
                }
                rendered = false
                hasRenderedFirstFrame = false
            }
        }
        player.addListener(listener)
        onDispose {
            isDisposed.set(true)
            player.removeListener(listener)
            com.varun.obsidian.features.artist.releaseVideoPlayerSafely(
                player = player,
                view = textureView,
                exoListener = exoDelegateRef.getAndSet(null),
                savedSurfaceTextureRef = savedSurfaceTextureRef,
            )
            textureView = null
        }
    }

    LaunchedEffect(url) {
        blocked = !ArtistCanvasSupport.supportsVideoUrl(url)
        rendered = false
        hasRenderedFirstFrame = false
        clipAspect = 0f
        frameTick = 0
        surfaceGeneration = 0
        reportAspect(0f)
        if (!withContext(Dispatchers.Default) { ArtistCanvasSupport.supportsVideoUrl(url) }) {
            blocked = true
            return@LaunchedEffect
        }
        val item = MediaItem.Builder().setUri(url)
        mimeTypeOf(url)?.let { item.setMimeType(it) }
        player.setMediaItem(item.build())
        player.prepare()
    }

    LaunchedEffect(url) {
        delay(6000L)
        if (!rendered) {
            Log.w(TAG, "Canvas playback timeout after 6000ms")
        }
    }

    val foreground = rememberIsForeground()
    val playing = foreground && !pausedForTransition && isPlaying
    LaunchedEffect(playing) {
        player.playWhenReady = playing
    }

    LaunchedEffect(surfaceGeneration) {
        if (surfaceGeneration == 0) return@LaunchedEffect
        val before = frameTick
        // If actively playing, ExoPlayer is continuously rendering frames to the surface — do not seek or flush decoder!
        if (player.playbackState != Player.STATE_IDLE && !player.playWhenReady) {
            player.seekTo(player.currentPosition)
        }
        kotlinx.coroutines.delay(REPAINT_TIMEOUT_MS)
        if (frameTick == before && !hasRenderedFirstFrame) {
            rendered = false
        }
    }

    val reportRendered by rememberUpdatedState(onRenderedChanged)
    val reportFrameCaptured by rememberUpdatedState(onFrameCaptured)
    val reportLighting by rememberUpdatedState(onLightingCaptured)

    LaunchedEffect(rendered, playing, onLightingCaptured != null, currentIsLyricsOpen, refreshFrameEveryMs) {
        if (!rendered || !playing || onLightingCaptured == null || currentIsLyricsOpen) return@LaunchedEffect
        val cols = 36
        val totalRows = 48
        val colLum = FloatArray(cols)
        val colR = LongArray(cols)
        val colG = LongArray(cols)
        val colB = LongArray(cols)
        val colWeight = FloatArray(cols)
        val colPixels = IntArray(cols)
        val pixels = IntArray(cols * totalRows)
        val thumb = Bitmap.createBitmap(cols, totalRows, Bitmap.Config.ARGB_8888)
        while (isActive) {
            delay(maxOf(100L, refreshFrameEveryMs ?: 0L))
            if (currentIsLyricsOpen) {
                delay(250L)
                continue
            }
            val view = textureView ?: continue
            val viewW = view.width
            val viewH = view.height
            if (viewW <= 0 || viewH <= 0) continue

            if (currentPresentationAlpha() <= 0.02f) continue
            if (runCatching { view.getBitmap(thumb) }.getOrNull() == null) continue
            thumb.getPixels(pixels, 0, cols, 0, 0, cols, totalRows)

            val lightingData = withContext(Dispatchers.Default) {
                // Whole-Canvas Vertical Light Column Scan (all 48 rows):
                // Scans the entire canvas height so light anywhere in the video (faces, upper stage lights,
                // instruments, neon signs) projects onto its corresponding horizontal area of the pill rim.
                colLum.fill(0f)
                colR.fill(0)
                colG.fill(0)
                colB.fill(0)
                colWeight.fill(0f)
                colPixels.fill(0)
                var totalLum = 0f
                var totalWeight = 0f
                var pixelCount = 0

                for (y in 0 until totalRows) {
                    // Proximity-aware vertical weight:
                    // Bottom half (rows 24..47) touches the pill directly -> weight 0.55 .. 1.00
                    // Upper half (rows 0..23) detects whole-canvas lighting -> weight 0.20 .. 0.50
                    val rowWeight = if (y >= 24) {
                        0.55f + 0.45f * ((y - 24).toFloat() / 23f)
                    } else {
                        0.20f + 0.30f * (y.toFloat() / 23f)
                    }
                    val rowOffset = y * cols

                    for (x in 0 until cols) {
                        val pixel = pixels[rowOffset + x]
                        val r = (pixel shr 16) and 0xFF
                        val g = (pixel shr 8) and 0xFF
                        val b = pixel and 0xFF
                        val lum = ((0.299f * r + 0.587f * g + 0.114f * b) / 255f)
                        val weightedLum = lum * rowWeight

                        colLum[x] += weightedLum
                        colR[x] += (r * rowWeight).toLong()
                        colG[x] += (g * rowWeight).toLong()
                        colB[x] += (b * rowWeight).toLong()
                        colWeight[x] += rowWeight
                        colPixels[x]++

                        totalLum += weightedLum
                        totalWeight += rowWeight
                        pixelCount++
                    }
                }

                    // 5 Stationary Optical Nodes:
                    // Node positions are permanent along the meniscus rim so reflections NEVER shift or slide horizontally.
                    // Each place on the rim reflects the light that hits that specific location.
                    val nodeRanges = listOf(
                        0..6,    // Far-Left (X = 0.12)
                        7..13,   // Mid-Left (X = 0.31)
                        14..21,  // Center (X = 0.50)
                        22..28,  // Mid-Right (X = 0.69)
                        29..35   // Far-Right (X = 0.88)
                    )
                    val nodeCenters = floatArrayOf(0.12f, 0.31f, 0.50f, 0.69f, 0.88f)

                    val nodeList = (0 until 5).map { k ->
                        var nLum = 0f
                        var nWeight = 0f
                        var nR = 0L
                        var nG = 0L
                        var nB = 0L
                        var nPixelCount = 0

                        for (x in nodeRanges[k]) {
                            nLum += colLum[x]
                            nWeight += colWeight[x]
                            nR += colR[x]
                            nG += colG[x]
                            nB += colB[x]
                            nPixelCount += colPixels[x]
                        }

                        val normLum = if (nWeight > 0f) (nLum / nWeight).coerceIn(0f, 1f) else 0f
                        val normWeight = nWeight.toLong().coerceAtLeast(1L)
                        val tint = if (nPixelCount > 0 && nWeight > 0f) {
                            Color(
                                red = ((nR / normWeight).toFloat() / 255f).coerceIn(0f, 1f),
                                green = ((nG / normWeight).toFloat() / 255f).coerceIn(0f, 1f),
                                blue = ((nB / normWeight).toFloat() / 255f).coerceIn(0f, 1f),
                                alpha = 1.0f
                            )
                        } else Color.White

                        CanvasLightingNode(
                            x = nodeCenters[k],
                            luminance = normLum,
                            tintColor = tint
                        )
                    }

                    val maxNodeLum = nodeList.maxOfOrNull { it.luminance } ?: 0f
                    val avgLuminance = if (totalWeight > 0f) (totalLum / totalWeight).coerceIn(0f, 1f) else 0f

                    // Complete Void check: if the entire canvas has negligible light (pitch black void), fade out
                    if (pixelCount <= 0 || totalLum <= 0.001f || maxNodeLum < 0.015f) {
                        CanvasLightingData(
                            nodes = listOf(
                                CanvasLightingNode(0.12f, 0f, Color.White),
                                CanvasLightingNode(0.31f, 0f, Color.White),
                                CanvasLightingNode(0.50f, 0f, Color.White),
                                CanvasLightingNode(0.69f, 0f, Color.White),
                                CanvasLightingNode(0.88f, 0f, Color.White),
                            ),
                            sceneLuminance = 0f,
                            maxLuminance = 0f,
                            fullness = 0f,
                        )
                    } else {
                        val avgMaxRatio = if (maxNodeLum > 0.02f) (avgLuminance / maxNodeLum).coerceIn(0f, 1f) else 0f
                        val litNodesCount = nodeList.count { it.luminance >= maxNodeLum * 0.50f && it.luminance >= 0.025f }
                        val fullness = if (maxNodeLum > 0.02f) {
                            val countFactor = (litNodesCount.toFloat() / 5f).coerceIn(0f, 1f)
                            val ratioFactor = ((avgMaxRatio - 0.35f) / 0.35f).coerceIn(0f, 1f)
                            (0.6f * countFactor + 0.4f * ratioFactor).coerceIn(0f, 1f)
                        } else 0f

                        CanvasLightingData(
                            nodes = nodeList,
                            sceneLuminance = avgLuminance,
                            maxLuminance = maxNodeLum,
                            fullness = fullness,
                        )
                    }
            }
            reportLighting?.invoke(lightingData)
        }
    }

    LaunchedEffect(rendered, currentIsLyricsOpen) {
        reportRendered(rendered)
        if (!rendered || currentIsLyricsOpen) return@LaunchedEffect
        withFrameMillis { }
        val view = textureView ?: return@LaunchedEffect
        val frame = view.captureAt(currentFrameCapturePx, clipAspect, currentContentMode, currentAlignPortraitTop)
        if (frame != null) {
            reportFrameCaptured(frame.asImageBitmap())
        }
    }

    LaunchedEffect(rendered, playing, currentIsLyricsOpen, refreshFrameEveryMs, pingPongBitmaps) {
        if (!playing) return@LaunchedEffect
        val interval = CanvasVideoConfig.resolveCaptureIntervalMs(refreshFrameEveryMs)
        if (!rendered || currentIsLyricsOpen) return@LaunchedEffect
        var pingPongSlot = 0
        while (isActive) {
            delay(interval)
            if (!CanvasVideoConfig.shouldCaptureFrame(
                    rendered = rendered,
                    isPlaying = playing,
                    isLyricsOpen = currentIsLyricsOpen,
                    presentationAlpha = currentPresentationAlpha(),
                )
            ) {
                continue
            }
            val view = textureView ?: continue
            val viewAspect = if (view.height > 0) view.width.toFloat() / view.height else 0f
            val canUseFastPingPong =
                currentContentMode == CanvasContentMode.CROP &&
                    !(clipAspect > 0f && viewAspect > clipAspect * 1.02f)
            if (canUseFastPingPong) {
                val targetBmp = pingPongBitmaps[pingPongSlot]
                if (view.captureInto(targetBmp)) {
                    reportFrameCaptured(targetBmp.asImageBitmap())
                    pingPongSlot = 1 - pingPongSlot
                }
            } else {
                val frame = view.captureAt(currentFrameCapturePx, clipAspect, currentContentMode, currentAlignPortraitTop)
                if (frame != null) {
                    reportFrameCaptured(frame.asImageBitmap())
                }
            }
        }
    }

    val alpha by animateFloatAsState(
        targetValue = if (rendered) 1f else 0f,
        animationSpec = tween(durationMillis = 320),
        label = "canvasAlpha",
    )

    val reportCover by rememberUpdatedState(onCoverChanged)
    LaunchedEffect(alpha) {
        reportCover(alpha * currentPresentationAlpha())
    }
    DisposableEffect(Unit) {
        onDispose {
            reportRendered(false)
            reportCover(0f)
            reportAspect(0f)
        }
    }

    Box(
        modifier = modifier
            .graphicsLayer {
                this.alpha = currentPresentationAlpha()
            }
            .onSizeChanged { bounds = it }
    ) {
        AndroidView(
            factory = { viewContext ->
                val texture = TextureView(viewContext).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    // Blend rather than punch a hole: this enables hardware layer compositing and Haze sampling
                    isOpaque = false
                    this.alpha = 0f
                    player.setVideoTextureView(this)
                    val delegate = surfaceTextureListener
                    exoDelegateRef.set(delegate)
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        private var replacing = false
                        private var lastLiveFrameCaptureTime = 0L

                        override fun onSurfaceTextureAvailable(
                            surface: SurfaceTexture,
                            width: Int,
                            height: Int,
                        ) {
                            if (isDisposed.get()) {
                                delegate?.onSurfaceTextureAvailable(surface, width, height)
                                return
                            }
                            val existing = savedSurfaceTextureRef.get()
                            val existingAlive = existing != null &&
                                (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !existing.isReleased)
                            if (existingAlive && existing != surface) {
                                runCatching { this@apply.setSurfaceTexture(existing!!) }
                                    .onFailure {
                                        savedSurfaceTextureRef.set(surface)
                                        delegate?.onSurfaceTextureAvailable(surface, width, height)
                                    }
                            } else {
                                savedSurfaceTextureRef.set(surface)
                                delegate?.onSurfaceTextureAvailable(surface, width, height)
                            }
                            if (!replacing) return
                            replacing = false
                            surfaceGeneration++
                        }

                        override fun onSurfaceTextureSizeChanged(
                            surface: SurfaceTexture,
                            width: Int,
                            height: Int,
                        ) {
                            delegate?.onSurfaceTextureSizeChanged(surface, width, height)
                            val view = textureView ?: this@apply
                            if (view.width > 0 && view.height > 0 && clipAspect > 0f) {
                                view.applyContentTransform(
                                    clipAspect, currentContentMode, currentAlignPortraitTop,
                                )
                            }
                            if (currentContentMode == CanvasContentMode.FIT_PORTRAIT && clipAspect in 0f..1f) {
                                rendered = false
                            }
                        }

                        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                            if (!shouldPreserveSurfaceTextureOnDestroy(isDisposed.get())) {
                                replacing = false
                                savedSurfaceTextureRef.compareAndSet(surface, null)
                                return delegate?.onSurfaceTextureDestroyed(surface) ?: true
                            }
                            replacing = true
                            // Preserve SurfaceTexture across window/layout/mode changes so ExoPlayer continues playing smoothly
                            return false
                        }

                        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                            delegate?.onSurfaceTextureUpdated(surface)
                            if (!rendered && hasRenderedFirstFrame) {
                                val view = textureView ?: this@apply
                                val viewReady = view.width > 0 && view.height > 0
                                if (viewReady && clipAspect > 0f) {
                                    val transformed = view.applyContentTransform(
                                        clipAspect, currentContentMode, currentAlignPortraitTop,
                                    )
                                    val portrait = currentContentMode == CanvasContentMode.FIT_PORTRAIT &&
                                        clipAspect in 0.01f..0.99f
                                    val expected = currentPortraitRevealBounds
                                    val layoutReady = !portrait ||
                                        (expected != IntSize.Zero && view.width == expected.width &&
                                            view.height == expected.height)
                                    if (transformed && layoutReady) {
                                        rendered = true
                                        frameTick++
                                    }
                                }
                            }
                        }
                    }
                }
                textureView = texture
                FadingBottomFrame(viewContext).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    addView(texture)
                }
            },
            update = { frame ->
                val view = frame.getChildAt(0) as TextureView
                val applied = frame.applied
                view.alpha = if (contentMode == CanvasContentMode.FIT_PORTRAIT && clipAspect <= 0f) {
                    0f
                } else {
                    alpha
                }
                if (applied.transformDiffers(clipAspect, contentMode, alignPortraitTop, view.width, view.height)) {
                    view.applyContentTransform(clipAspect, contentMode, alignPortraitTop)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    if (applied.fadeDiffers(bottomFade, bounds, bottomFadeEndPx)) {
                        view.setBottomFade(bottomFade, bounds, bottomFadeEndPx)
                    }
                } else {
                    frame.fadeFraction = bottomFade
                    frame.fadeEndPx = bottomFadeEndPx
                }
            },
            onRelease = { frame ->
                val view = frame.getChildAt(0) as? TextureView
                if (view != null) {
                    runCatching {
                        com.varun.obsidian.features.artist.restoreAndClearVideoTextureView(
                            player = player,
                            view = view,
                            exoListener = exoDelegateRef.getAndSet(null),
                        )
                    }
                }
                textureView = null
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

internal fun shouldPreserveSurfaceTextureOnDestroy(isDisposed: Boolean): Boolean = !isDisposed

private class FadingBottomFrame(context: Context) : FrameLayout(context) {
    val applied = AppliedLook()

    var fadeFraction: Float = 0f
        set(value) {
            val clamped = value.coerceIn(0f, 1f)
            if (clamped == field) return
            field = clamped
            gradient = null
            invalidate()
        }
    var fadeEndPx: Float? = null
        set(value) {
            if (value == field) return
            field = value
            gradient = null
            invalidate()
        }

    private val maskPaint = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private var gradient: LinearGradient? = null
    private var gradientHeight = 0

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        gradient = null
    }

    override fun dispatchDraw(canvas: Canvas) {
        val fade = fadeFraction
        val endY = fadeEndPx?.coerceIn(0f, height.toFloat()) ?: height.toFloat()
        if (fade <= 0.001f || endY <= 0f) {
            super.dispatchDraw(canvas)
            return
        }
        val shader = gradient?.takeIf { gradientHeight == height } ?: LinearGradient(
            0f,
            endY * (1f - fade),
            0f,
            endY,
            android.graphics.Color.BLACK,
            android.graphics.Color.TRANSPARENT,
            Shader.TileMode.CLAMP,
        ).also {
            gradient = it
            gradientHeight = height
        }
        maskPaint.shader = shader
        val layer = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        super.dispatchDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), maskPaint)
        canvas.restoreToCount(layer)
    }
}

private class AppliedLook {
    private var aspect = Float.NaN
    private var mode: CanvasContentMode? = null
    private var alignTop = false
    private var width = -1
    private var height = -1

    private var fade = Float.NaN
    private var fadeBounds = IntSize(-1, -1)
    private var fadeEnd: Float? = Float.NaN

    fun transformDiffers(
        clipAspect: Float,
        contentMode: CanvasContentMode,
        alignPortraitTop: Boolean,
        viewWidth: Int,
        viewHeight: Int,
    ): Boolean {
        if (clipAspect == aspect && contentMode == mode && alignPortraitTop == alignTop &&
            viewWidth == width && viewHeight == height
        ) return false
        aspect = clipAspect
        mode = contentMode
        alignTop = alignPortraitTop
        width = viewWidth
        height = viewHeight
        return true
    }

    fun fadeDiffers(fraction: Float, bounds: IntSize, endPx: Float?): Boolean {
        if (fraction == fade && bounds == fadeBounds && endPx == fadeEnd) return false
        fade = fraction
        fadeBounds = bounds
        fadeEnd = endPx
        return true
    }
}

/**
 * Direct zero-allocation hardware frame capture into a pre-allocated bitmap buffer.
 * Copies the TextureView surface texture into [targetBitmap] using hardware scaling,
 * creating zero GC allocations per frame for smooth 60fps/30fps live video blur in Haze.
 */
private fun TextureView.captureInto(targetBitmap: Bitmap): Boolean {
    val viewWidth = width
    val viewHeight = height
    if (viewWidth <= 0 || viewHeight <= 0 || !isAvailable) return false
    return runCatching {
        getBitmap(targetBitmap) != null
    }.getOrDefault(false)
}

internal data class VideoCropBounds(val top: Int, val width: Int, val height: Int)

internal fun computeLandscapeVideoCropBounds(
    rawWidth: Int,
    rawHeight: Int,
    viewAspect: Float,
    clipAspect: Float
): VideoCropBounds? {
    if (rawWidth <= 0 || rawHeight <= 0 || clipAspect <= 0f || viewAspect <= clipAspect * 1.02f) {
        return null
    }
    val visibleFracY = (clipAspect / viewAspect).coerceIn(0.05f, 1f)
    val cropH = (rawHeight * visibleFracY).roundToInt().coerceIn(1, rawHeight)
    val cropTop = ((rawHeight - cropH) / 2f).roundToInt().coerceIn(0, rawHeight - cropH)
    return VideoCropBounds(top = cropTop, width = rawWidth, height = cropH)
}

internal fun TextureView.captureLandscapeCroppedBitmap(
    maxPx: Int,
    viewAspect: Float,
    clipAspect: Float
): Bitmap? {
    val rawW = maxPx.coerceAtLeast(160)
    val rawH = (rawW / clipAspect).roundToInt().coerceIn(90, 480)
    val raw = getBitmap(rawW, rawH) ?: return null
    val crop = computeLandscapeVideoCropBounds(raw.width, raw.height, viewAspect, clipAspect)
        ?: return raw
    val cropped = Bitmap.createBitmap(raw, 0, crop.top, crop.width, crop.height)
    if (cropped !== raw) raw.recycle()
    return cropped
}

/**
 * A frame off the clip, no bigger than [maxPx] on its longest edge.
 * Enables Compose Haze to blur live video frames without lag.
 */
private fun TextureView.captureAt(
    maxPx: Int,
    clipAspect: Float,
    contentMode: CanvasContentMode,
    alignPortraitTop: Boolean,
): Bitmap? {
    val viewWidth = width
    val viewHeight = height
    if (viewWidth <= 0 || viewHeight <= 0) return null
    val viewAspect = viewWidth.toFloat() / viewHeight
    return runCatching {
        if (contentMode == CanvasContentMode.CROP && clipAspect > 0f && viewAspect > clipAspect * 1.02f) {
            return captureLandscapeCroppedBitmap(maxPx, viewAspect, clipAspect)
        }

        val scale = maxPx.toFloat() / maxOf(viewWidth, viewHeight)
        val frame = if (scale >= 1f) {
            getBitmap()
        } else {
            getBitmap(
                (viewWidth * scale).roundToInt().coerceAtLeast(1),
                (viewHeight * scale).roundToInt().coerceAtLeast(1),
            )
        } ?: return null
        if (contentMode != CanvasContentMode.FIT_PORTRAIT || clipAspect >= 1f || clipAspect <= 0f) {
            return frame
        }

        val contentWidth = if (clipAspect < viewAspect) frame.height * clipAspect else frame.width.toFloat()
        val contentHeight = if (clipAspect < viewAspect) frame.height.toFloat() else frame.width / clipAspect
        val left = ceil((frame.width - contentWidth) / 2f).toInt().coerceIn(0, frame.width - 1)
        val top = if (alignPortraitTop) 0 else
            ceil((frame.height - contentHeight) / 2f).toInt().coerceIn(0, frame.height - 1)
        val right = (frame.width - left).coerceAtLeast(left + 1)
        val bottom = if (alignPortraitTop) contentHeight.toInt().coerceIn(1, frame.height) else
            (frame.height - top).coerceAtLeast(top + 1)
        val cropped = Bitmap.createBitmap(frame, left, top, right - left, bottom - top)
        if (cropped !== frame) frame.recycle()
        cropped
    }.getOrNull()
}

private fun TextureView.applyContentTransform(
    clipAspect: Float,
    contentMode: CanvasContentMode,
    alignPortraitTop: Boolean,
): Boolean {
    val bounds = IntSize(width, height)
    if (bounds.width <= 0 || bounds.height <= 0 || !clipAspect.isFinite() || clipAspect <= 0f) {
        setTransform(Matrix())
        return false
    }
    val viewAspect = bounds.width.toFloat() / bounds.height
    val pivotX = bounds.width / 2f
    val pivotY = if (alignPortraitTop && contentMode == CanvasContentMode.FIT_PORTRAIT && clipAspect < 1f) {
        0f
    } else bounds.height / 2f
    val matrix = Matrix().apply {
        val fit = contentMode == CanvasContentMode.FIT_PORTRAIT && clipAspect < 1f
        if (fit && clipAspect > viewAspect) {
            setScale(1f, viewAspect / clipAspect, pivotX, pivotY)
        } else if (fit) {
            setScale(clipAspect / viewAspect, 1f, pivotX, pivotY)
        } else if (clipAspect > viewAspect) {
            setScale(clipAspect / viewAspect, 1f, pivotX, pivotY)
        } else {
            setScale(1f, viewAspect / clipAspect, pivotX, pivotY)
        }
    }
    setTransform(matrix)
    return true
}

@RequiresApi(Build.VERSION_CODES.S)
private fun TextureView.setBottomFade(fraction: Float, bounds: IntSize, endPx: Float?) {
    val endY = endPx?.coerceIn(0f, bounds.height.toFloat()) ?: bounds.height.toFloat()
    if (fraction <= 0.001f || endY <= 0f) {
        setRenderEffect(null)
        return
    }
    val gradient = LinearGradient(
        0f,
        endY * (1f - fraction.coerceAtMost(1f)),
        0f,
        endY,
        android.graphics.Color.BLACK,
        android.graphics.Color.TRANSPARENT,
        Shader.TileMode.CLAMP,
    )
    setRenderEffect(
        RenderEffect.createBlendModeEffect(
            RenderEffect.createOffsetEffect(0f, 0f),
            RenderEffect.createShaderEffect(gradient),
            BlendMode.DST_IN,
        ),
    )
}

private fun mimeTypeOf(url: String): String? {
    val path = url.substringBefore('?').lowercase(Locale.ROOT)
    return when {
        path.endsWith(".m3u8") -> MimeTypes.APPLICATION_M3U8
        path.endsWith(".mp4") -> MimeTypes.VIDEO_MP4
        else -> null
    }
}
