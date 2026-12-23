package com.varun.obsidian.features.player

import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import android.view.TextureView
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import coil.compose.AsyncImage
import com.varun.obsidian.R
import com.varun.obsidian.core.components.CrossfadingLyricsContainer
import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.core.music.hasComplexScript
import com.varun.obsidian.core.playback.PlaybackState
import com.varun.obsidian.core.ui.LocalHazeState
import com.varun.obsidian.core.ui.backdropSource
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.launch

private fun String.isInstrumentalLine(): Boolean {
    val t = this.trim().lowercase()
    if (t.isEmpty()) return true
    if (t == "..." || t == "…" || t == ". . ." || t == "• • •" || t == "···" || t == "---") return true
    if (t == "instrumental" || t == "[instrumental]" || t == "(instrumental)") return true
    if (t == "music" || t == "[music]" || t == "(music)" || t == "♪" || t == "♫") return true
    if (t.contains("solo") || t.contains("interlude") || t.contains("breakdown")) return true
    if (t.all { it == '.' || it == ' ' || it == '・' || it == '•' || it == '●' || it == '♪' || it == '♫' || it == '…' || it == '-' || it == '_' || it == '*' || it == '—' }) return true
    return false
}

private fun enrichLyricsWithInstrumentals(rawLyrics: List<LyricLine>): List<LyricLine> {
    if (rawLyrics.isEmpty()) return rawLyrics
    
    val sorted = rawLyrics.sortedBy { it.startTimeMs }
    val adjusted = mutableListOf<LyricLine>()

    for (i in sorted.indices) {
        val line = sorted[i]
        val nextStart = if (i < sorted.size - 1) sorted[i + 1].startTimeMs else Long.MAX_VALUE
        val calculatedEnd = if (line.endTimeMs <= line.startTimeMs || line.endTimeMs > nextStart) {
            if (nextStart != Long.MAX_VALUE) {
                (nextStart - 350L).coerceAtLeast(line.startTimeMs + 1500L).coerceAtMost(line.startTimeMs + 10000L)
            } else {
                line.startTimeMs + 4000L
            }
        } else {
            line.endTimeMs
        }
        adjusted.add(line.copy(endTimeMs = calculatedEnd))
    }

    val enriched = mutableListOf<LyricLine>()

    // 1. Initial Intro Gap (music before first lyrics)
    val first = adjusted.first()
    if (first.startTimeMs >= 2200L && !first.text.isInstrumentalLine()) {
        enriched.add(
            LyricLine(
                startTimeMs = 0L,
                endTimeMs = first.startTimeMs,
                text = ". . .",
                words = emptyList(),
                isBackground = false
            )
        )
    }

    for (i in adjusted.indices) {
        val current = adjusted[i]
        enriched.add(current)

        if (i < adjusted.size - 1) {
            val next = adjusted[i + 1]
            val gap = next.startTimeMs - current.endTimeMs
            // If there's a musical interlude between lines >= 2500ms
            if (gap >= 2500L && !current.text.isInstrumentalLine() && !next.text.isInstrumentalLine()) {
                enriched.add(
                    LyricLine(
                        startTimeMs = current.endTimeMs,
                        endTimeMs = next.startTimeMs,
                        text = ". . .",
                        words = emptyList(),
                        isBackground = false
                    )
                )
            }
        }
    }

    return enriched
}

@Composable
private fun BouncingDotsIndicator(
    isActive: Boolean,
    alpha: Float,
    scale: Float,
    currentPos: Long = 0L,
    lineStartMs: Long = 0L,
    lineEndMs: Long = 0L
) {
    val dotSize = 10.dp
    val dotSpacing = 16.dp

    val totalDuration = if (lineEndMs > lineStartMs) (lineEndMs - lineStartMs) else 3000L
    val effectiveDuration = (totalDuration - 300L).coerceAtLeast(150L)
    val span = effectiveDuration / 3f

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { this.alpha = alpha; scaleX = scale; scaleY = scale },
        contentAlignment = Alignment.Center
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(dotSpacing),
            verticalAlignment = Alignment.CenterVertically
        ) {
            for (i in 0..2) {
                val dotStart = lineStartMs + (i * span).toLong()
                val dotEnd = lineStartMs + ((i + 1) * span).toLong()

                // Progress of this individual dot as per music
                val dotProgress = if (!isActive) {
                    0f
                } else if (currentPos <= dotStart) {
                    0f
                } else if (currentPos >= dotEnd) {
                    1f
                } else {
                    ((currentPos - dotStart).toFloat() / span).coerceIn(0f, 1f)
                }

                // VISUAL WAVE (HOW the dots move) - STATE TIMING (WHEN they exist) comes from
                // the instrumental interval on the playback clock, never from these curves.
                // Rise: C1-continuous sin^2 while the dot's own time span progresses.
                // Settle: after a dot completes it eases back down across the next dot's span,
                // so a wave visibly travels through the three dots across the whole section.
                fun rise(): Float {
                    val rawSine = kotlin.math.sin(dotProgress * 0.5f * kotlin.math.PI).toFloat()
                    return rawSine * rawSine
                }
                val settle = if (currentPos > dotEnd) {
                    (1f - (currentPos - dotEnd) / span.coerceAtLeast(1f)).coerceIn(0f, 1f)
                } else 1f
                val activePeak = if (!isActive) 0f else if (dotProgress >= 1f) settle else rise()

                // Staggered entrance (pure visual polish): dots pop in one after another when
                // the instrumental state begins; they retract together when it ends.
                var entered by remember { mutableStateOf(false) }
                LaunchedEffect(isActive) {
                    if (isActive) {
                        delay(i * 90L)
                        entered = true
                    } else {
                        entered = false
                    }
                }
                val enter by animateFloatAsState(
                    targetValue = if (entered) 1f else 0f,
                    animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.55f, stiffness = 260f),
                    label = "dotEnter"
                )

                val enterSafe = enter.coerceAtLeast(0.001f)
                val dotScale = if (isActive) (1f + (0.28f * activePeak)) * enterSafe else 0.9f * enterSafe
                val dotAlpha = (if (isActive) 0.30f + (0.70f * activePeak) else 0.22f) * enter
                val dotElevation = -22f * activePeak

                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .graphicsLayer {
                            translationY = dotElevation
                            scaleX = dotScale
                            scaleY = dotScale
                        },
                    contentAlignment = Alignment.Center
                ) {
                    // Soft, ethereal pure white bloom halo, gently
                    // breathing so the section feels alive through long instrumentals.
                    if (isActive && activePeak > 0.05f) {
                        val breathe = androidx.compose.animation.core.rememberInfiniteTransition(label = "dotBreath")
                            .animateFloat(
                                initialValue = 0.86f,
                                targetValue = 1f,
                                animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                                    animation = tween(900, easing = FastOutSlowInEasing),
                                    repeatMode = androidx.compose.animation.core.RepeatMode.Reverse
                                ),
                                label = "dotBreathScale"
                            ).value
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .graphicsLayer { scaleX = breathe; scaleY = breathe }
                                .background(
                                    Brush.radialGradient(
                                        colors = listOf(
                                            Color.White.copy(alpha = 0.40f * activePeak),
                                            Color.White.copy(alpha = 0.12f * activePeak),
                                            Color.Transparent
                                        )
                                    )
                                )
                        )
                    }

                    // Pure white core dot
                    Box(
                        modifier = Modifier
                            .size(dotSize)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = dotAlpha))
                    )
                }
            }
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun NeonRainLyricsComponent(
    lyrics: List<LyricLine> = emptyList(),
    playbackState: PlaybackState,
    currentPositionFlow: kotlinx.coroutines.flow.StateFlow<Long>,
    isLyricsOpen: Boolean,
    artworkUri: String?,
    showBlurredCanvas: Boolean = false,
    canvasPlayer: ExoPlayer? = null,
    onSeek: (Long) -> Unit,
    lyricsBlur: Boolean = true,
    syncedLyrics: Boolean = true,
    prioritizeSyllableSync: Boolean = true,
    modifier: Modifier = Modifier,
    isTransitioning: Boolean = false,
    transitionProgress: Float = 0f,
    activeSlot: Int = 0,
    slot0Lyrics: List<LyricLine> = emptyList(),
    slot1Lyrics: List<LyricLine> = emptyList(),
    outgoingLyrics: List<LyricLine> = emptyList(),
    incomingLyrics: List<LyricLine> = emptyList(),
    nextArtworkUri: String? = null,
    nextPositionFlow: kotlinx.coroutines.flow.StateFlow<Long>? = null,
    hazeState: HazeState? = LocalHazeState.current,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val exoPlayer = remember {
        CanvasVideoConfig.buildExoPlayer(
            context = context,
            maxWidth = 1080,
            maxHeight = 1920,
        ).apply {
            val uri = "android.resource://" + context.packageName + "/" + R.raw.rain_on_glass
            setMediaItem(MediaItem.fromUri(uri))
            repeatMode = Player.REPEAT_MODE_ALL
            playWhenReady = isLyricsOpen
            prepare()
        }
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var rainTextureView by remember { mutableStateOf<TextureView?>(null) }
    val exoDelegateRef = remember { java.util.concurrent.atomic.AtomicReference<TextureView.SurfaceTextureListener?>(null) }
    val currentIsLyricsOpen by androidx.compose.runtime.rememberUpdatedState(isLyricsOpen)
    DisposableEffect(lifecycleOwner, exoPlayer) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                if (currentIsLyricsOpen) exoPlayer.play()
            } else if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) {
                exoPlayer.pause()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            // Detach TextureView & surface cleanly before stopping/releasing MediaCodec threads.
            com.varun.obsidian.features.artist.releaseVideoPlayerSafely(
                player = exoPlayer,
                view = rainTextureView,
                exoListener = exoDelegateRef.getAndSet(null),
            )
            rainTextureView = null
        }
    }

    LaunchedEffect(isLyricsOpen) {
        if (isLyricsOpen) exoPlayer.play() else exoPlayer.pause()
    }

    val obsidianRounded = remember { FontFamily(Font(R.font.obsidian_rounded_bold)) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .then(if (hazeState != null) Modifier.backdropSource(hazeState, zIndex = 2f) else Modifier),
        contentAlignment = Alignment.Center,
    ) {

        // Layer 1: Background (Smoothly crossfades between tracks during crossfade!)
        if (showBlurredCanvas) {
            // Root blurred canvas from PlayerScreen shines through without PlayerView surface contention!
            Box(modifier = Modifier.fillMaxSize())
        } else if (!artworkUri.isNullOrEmpty() || (isTransitioning && !nextArtworkUri.isNullOrEmpty())) {
            val outgoingArt = artworkUri
            val incomingArt = nextArtworkUri ?: artworkUri
            if (isTransitioning && (!outgoingArt.isNullOrEmpty() || !incomingArt.isNullOrEmpty())) {
                val easedBg = FastOutSlowInEasing.transform(transitionProgress.coerceIn(0f, 1f))
                Box(modifier = Modifier.fillMaxSize()) {
                    AsyncImage(
                        model = outgoingArt,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().graphicsLayer {
                            scaleX = 1.2f; scaleY = 1.2f
                            alpha = (1f - easedBg).coerceIn(0f, 1f)
                            renderEffect = androidx.compose.ui.graphics.BlurEffect(110f, 110f, androidx.compose.ui.graphics.TileMode.Clamp)
                        }
                    )
                    AsyncImage(
                        model = incomingArt,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().graphicsLayer {
                            scaleX = 1.2f; scaleY = 1.2f
                            alpha = easedBg.coerceIn(0f, 1f)
                            renderEffect = androidx.compose.ui.graphics.BlurEffect(110f, 110f, androidx.compose.ui.graphics.TileMode.Clamp)
                        }
                    )
                }
            } else {
                AsyncImage(
                    model = artworkUri,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        scaleX = 1.2f; scaleY = 1.2f
                        renderEffect = androidx.compose.ui.graphics.BlurEffect(110f, 110f, androidx.compose.ui.graphics.TileMode.Clamp)
                    }
                )
            }
        } else {
            Box(modifier = Modifier.fillMaxSize().background(Color(0xFF0A0B0F)))
        }

        // Layer 2: Scrim (Stationary full-screen)
        Box(
            modifier = Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color.Black.copy(alpha = if (showBlurredCanvas) 0.20f else 0.30f),
                        Color.Black.copy(alpha = if (showBlurredCanvas) 0.45f else 0.60f),
                        Color.Black.copy(alpha = if (showBlurredCanvas) 0.45f else 0.60f),
                        Color.Black.copy(alpha = if (showBlurredCanvas) 0.20f else 0.30f)
                    )
                )
            )
        )

        // Layer 3: Lyrics — Only the lyrics lines perform the decoupled jelly sweep!
        Box(
            modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center
        ) {
            val zeroPosFlow = remember { kotlinx.coroutines.flow.MutableStateFlow(0L) }
            val standbyFlow = nextPositionFlow ?: zeroPosFlow
            CrossfadingLyricsContainer(
                isTransitioning = isTransitioning,
                progress = transitionProgress,
                activeSlot = activeSlot,
                slot0Content = {
                    val content0 = if (slot0Lyrics.isNotEmpty()) slot0Lyrics else (if (activeSlot == 0) lyrics else emptyList())
                    val slot0PosFlow = if (activeSlot == 0) currentPositionFlow else standbyFlow
                    val slot0Key = remember(content0) {
                        if (content0.isEmpty()) "slot0_empty" else "${content0.size}_${content0.firstOrNull()?.startTimeMs}_${content0.firstOrNull()?.text}"
                    }
                    androidx.compose.runtime.key(slot0Key) {
                        ObsidianLyricsWindow(
                            lyrics = content0,
                            currentPositionFlow = slot0PosFlow,
                            playbackState = playbackState,
                            onSeek = onSeek,
                            obsidianRounded = obsidianRounded,
                            coroutineScope = coroutineScope,
                            lyricsBlur = lyricsBlur,
                            syncedLyrics = syncedLyrics,
                            prioritizeSyllableSync = prioritizeSyllableSync
                        )
                    }
                },
                slot1Content = {
                    val content1 = if (slot1Lyrics.isNotEmpty()) slot1Lyrics else (if (activeSlot == 1) lyrics else emptyList())
                    val slot1PosFlow = if (activeSlot == 1) currentPositionFlow else standbyFlow
                    val slot1Key = remember(content1) {
                        if (content1.isEmpty()) "slot1_empty" else "${content1.size}_${content1.firstOrNull()?.startTimeMs}_${content1.firstOrNull()?.text}"
                    }
                    androidx.compose.runtime.key(slot1Key) {
                        ObsidianLyricsWindow(
                            lyrics = content1,
                            currentPositionFlow = slot1PosFlow,
                            playbackState = playbackState,
                            onSeek = onSeek,
                            obsidianRounded = obsidianRounded,
                            coroutineScope = coroutineScope,
                            lyricsBlur = lyricsBlur,
                            syncedLyrics = syncedLyrics,
                            prioritizeSyllableSync = prioritizeSyllableSync
                        )
                    }
                }
            )
        }

        // Layer 4: Rain on glass overlay
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).apply {
                    layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    isOpaque = false
                    setOnTouchListener { _, _ -> false }
                    // Bind ExoPlayer once in factory and wrap its listener cleanly (single surface owner).
                    exoPlayer.setVideoTextureView(this)
                    val delegate = surfaceTextureListener
                    exoDelegateRef.set(delegate)
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(surface: android.graphics.SurfaceTexture, width: Int, height: Int) {
                            delegate?.onSurfaceTextureAvailable(surface, width, height)
                            if (currentIsLyricsOpen) exoPlayer.play()
                        }

                        override fun onSurfaceTextureSizeChanged(surface: android.graphics.SurfaceTexture, width: Int, height: Int) {
                            delegate?.onSurfaceTextureSizeChanged(surface, width, height)
                        }

                        override fun onSurfaceTextureDestroyed(surface: android.graphics.SurfaceTexture): Boolean {
                            exoPlayer.pause()
                            return delegate?.onSurfaceTextureDestroyed(surface) ?: true
                        }

                        override fun onSurfaceTextureUpdated(surface: android.graphics.SurfaceTexture) {
                            delegate?.onSurfaceTextureUpdated(surface)
                        }
                    }
                    rainTextureView = this
                }
            },
            update = { view ->
                if (rainTextureView !== view) {
                    rainTextureView = view
                }
            },
            onRelease = { view ->
                runCatching {
                    com.varun.obsidian.features.artist.restoreAndClearVideoTextureView(
                        player = exoPlayer,
                        view = view,
                        exoListener = exoDelegateRef.getAndSet(null),
                    )
                }
                if (rainTextureView === view) rainTextureView = null
            },
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = 1.15f; scaleY = 1.15f
                compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen
                colorFilter = ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
                    1.4f, 0f, 0f, 0f, 0f,
                    0f, 1.4f, 0f, 0f, 0f,
                    0f, 0f, 1.4f, 0f, 0f,
                    0.6f, 0.6f, 0.6f, 0f, 0f
                )))
                blendMode = BlendMode.Screen
            }
        )
    }
}

@Composable
private fun ObsidianLyricsWindow(
    lyrics: List<LyricLine>,
    currentPositionFlow: kotlinx.coroutines.flow.StateFlow<Long>,
    playbackState: PlaybackState,
    onSeek: (Long) -> Unit,
    obsidianRounded: FontFamily,
    coroutineScope: kotlinx.coroutines.CoroutineScope,
    lyricsBlur: Boolean = true,
    syncedLyrics: Boolean = true,
    prioritizeSyllableSync: Boolean = true,
    modifier: Modifier = Modifier
) {
    val lyricsKey = remember(lyrics) {
        if (lyrics.isEmpty()) "" else "${lyrics.size}_${lyrics.firstOrNull()?.startTimeMs}_${lyrics.firstOrNull()?.text}"
    }

    // ONE authoritative timing model (AnchorClock) + the per-frame snapshot pump.
    // FIX: a bare `derivedStateOf { clock.positionAt(System.nanoTime()) }` has no snapshot
    // dependencies and evaluated exactly once — the lyrics rendered frozen. The pump below
    // (rememberPlaybackPosition) ticks every frame via withFrameNanos AND re-anchors the
    // clock on every authoritative emission, so word/char progression, active-line changes
    // and dot timing all follow the real playback clock at display refresh rate.
    val smoothPosState = com.varun.obsidian.core.music.lyrics.rememberPlaybackPosition(
        currentPositionFlow = currentPositionFlow,
        speed = playbackState.playbackSpeed,
        isPlaying = playbackState.isPlaying
    )
    val smoothPos by smoothPosState

    val mainLyrics = remember(lyrics) {
        val nonBg = lyrics.filter { !it.isBackground }
        enrichLyricsWithInstrumentals(nonBg)
    }

    // FIX: Do NOT use smoothPos as a remember() key — smoothPos changes every frame (60×/sec)
    // which caused a brand-new derivedStateOf to be allocated every frame, flooding Compose's
    // snapshot system and producing freeze/jank. derivedStateOf reads smoothPos reactively
    // inside its lambda, so it re-evaluates automatically whenever smoothPos changes.
    // Deterministic O(log n) timestamp→line mapping: latest line with startTimeMs <= P.
    // Replaces the per-frame O(n) double scan (indexOfFirst/indexOfLast) whose overlap/gap
    // heuristics made the active line flicker on dense or malformed timestamps.
    val mainLyricsLookup = remember(mainLyrics) {
        com.varun.obsidian.core.music.LyricLineLookup(
            mainLyrics,
            startTimeMsOf = { it.startTimeMs }
        )
    }

    val activeLineIndex by remember(mainLyrics) {
        derivedStateOf {
            if (mainLyrics.isEmpty()) 0
            else {
                val idx = mainLyricsLookup.activeIndexAt(smoothPos)
                if (idx == -1) 0 else idx
            }
        }
    }

    val activeBgLine by remember(lyrics) {
        derivedStateOf {
            val pos = smoothPos
            lyrics.firstOrNull { pos in it.startTimeMs..it.endTimeMs && it.isBackground }
        }
    }

    var userViewedIndex by remember(lyricsKey) { mutableIntStateOf(-1) }
    var lastUserInteraction by remember(lyricsKey) { mutableLongStateOf(0L) }
    var dragAccumulator by remember(lyricsKey) { mutableFloatStateOf(0f) }

    LaunchedEffect(lyrics) {
        // New lyrics are authoritative: drop any manual scroll position from the old track.
        userViewedIndex = -1
    }

    LaunchedEffect(lastUserInteraction) {
        if (lastUserInteraction > 0) {
            delay(3000)
            userViewedIndex = -1
            lastUserInteraction = 0L
        }
    }

    val draggableState = rememberDraggableState { delta ->
        lastUserInteraction = System.currentTimeMillis()
        dragAccumulator += delta
        val threshold = 70f
        if (dragAccumulator < -threshold) {
            if (userViewedIndex == -1) userViewedIndex = activeLineIndex
            if (userViewedIndex < mainLyrics.lastIndex) {
                userViewedIndex++
                dragAccumulator = 0f
            }
        } else if (dragAccumulator > threshold) {
            if (userViewedIndex == -1) userViewedIndex = activeLineIndex
            if (userViewedIndex > 0) {
                userViewedIndex--
                dragAccumulator = 0f
            }
        }
    }

    val effectiveLineIndex = if (userViewedIndex != -1) userViewedIndex else activeLineIndex

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when {
                lyrics.isEmpty() -> {
                    val infiniteTransition = androidx.compose.animation.core.rememberInfiniteTransition(label = "shimmer")
                    val shimmerAlpha by infiniteTransition.animateFloat(
                        initialValue = 0.15f, targetValue = 0.45f,
                        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                            animation = tween(800, easing = FastOutSlowInEasing),
                            repeatMode = androidx.compose.animation.core.RepeatMode.Reverse
                        ), label = "shimmerAlpha"
                    )
                    androidx.compose.foundation.layout.Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(28.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        listOf(0.6f, 0.85f, 0.5f, 0.75f, 0.4f).forEach { fraction ->
                            Box(modifier = Modifier.fillMaxWidth(fraction).height(26.dp)
                                .background(Color.White.copy(alpha = shimmerAlpha), RoundedCornerShape(13.dp)))
                        }
                    }
                }
                lyrics.size == 1 && lyrics[0].text.contains("not found", ignoreCase = true) -> {
                    androidx.compose.foundation.layout.Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp)
                    ) {
                        BouncingDotsIndicator(isActive = true, alpha = 1f, scale = 1.35f)
                        androidx.compose.foundation.layout.Spacer(modifier = Modifier.height(20.dp))
                        Text(
                            text = if (!syncedLyrics) "Synced Lyrics Disabled" else "Instrumental",
                            fontFamily = obsidianRounded,
                            fontWeight = FontWeight.Bold,
                            fontSize = 28.sp,
                            color = Color.White.copy(alpha = 0.95f),
                            textAlign = TextAlign.Start
                        )
                        androidx.compose.foundation.layout.Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = if (!syncedLyrics) "Enable Synced Lyrics in Settings to follow along" else "Enjoy the music",
                            fontFamily = obsidianRounded,
                            fontWeight = FontWeight.Medium,
                            fontSize = 14.sp,
                            color = Color(0xFF9CA3AF),
                            textAlign = TextAlign.Start
                        )
                    }
                }
                else -> {
                    androidx.compose.foundation.layout.Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .draggable(
                                state = draggableState,
                                orientation = Orientation.Vertical,
                                onDragStarted = { lastUserInteraction = System.currentTimeMillis() },
                                onDragStopped = { dragAccumulator = 0f }
                            )
                    ) {
                        // Background vocal line
                        AnimatedContent(
                            targetState = activeBgLine,
                            transitionSpec = {
                                (fadeIn(tween(600)) + slideInVertically(
                                    animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.7f, stiffness = 100f),
                                    initialOffsetY = { -30 }
                                )).togetherWith(
                                    fadeOut(tween(400)) + slideOutVertically(
                                        animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.7f, stiffness = 100f),
                                        targetOffsetY = { -30 }
                                    )
                                ).using(SizeTransform(clip = false))
                            },
                            label = "obsidian_lyric_bg"
                        ) { bgLine ->
                            if (bgLine != null) {
                                Text(
                                    text = bgLine.text,
                                    style = TextStyle(
                                        fontFamily = obsidianRounded, fontWeight = FontWeight.Bold,
                                        fontSize = 20.sp, textAlign = TextAlign.Start, lineHeight = 28.sp,
                                        color = Color.White.copy(alpha = 0.7f)
                                    ),
                                    modifier = Modifier.padding(bottom = 16.dp)
                                )
                            } else {
                                Box(modifier = Modifier.fillMaxWidth().height(0.dp))
                            }
                        }

                        // 3-line window: prev / active / next
                        androidx.compose.foundation.layout.Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp)
                        ) {
                            mainLyrics.forEachIndexed { index, line ->
                                val isVisible = index in effectiveLineIndex - 1..effectiveLineIndex + 1

                                val beautifulSpring = androidx.compose.animation.core.spring<Float>(dampingRatio = 0.7f, stiffness = 80f)
                                val beautifulIntSizeSpring = androidx.compose.animation.core.spring<androidx.compose.ui.unit.IntSize>(dampingRatio = 0.7f, stiffness = 80f)
                                // Springs for the instrumental-dots state transition (dots + spacing
                                // appear/disappear together, driven by the isInstrumental state).
                                val dotsIntSizeSpring = beautifulIntSizeSpring

                                androidx.compose.animation.AnimatedVisibility(
                                    visible = isVisible,
                                    enter = fadeIn(tween(600, easing = LinearOutSlowInEasing)) +
                                            androidx.compose.animation.expandVertically(beautifulIntSizeSpring, expandFrom = Alignment.Top),
                                    exit = fadeOut(tween(500, easing = FastOutSlowInEasing)) +
                                           androidx.compose.animation.shrinkVertically(beautifulIntSizeSpring, shrinkTowards = Alignment.Top)
                                ) {                                    val isActive = index == effectiveLineIndex
                                    val animatedAlpha by animateFloatAsState(
                                        targetValue = if (isActive) 1f else 0.45f,
                                        animationSpec = tween(600), label = "alpha"
                                    )
                                    val animatedScale by animateFloatAsState(
                                        targetValue = if (isActive) 1f else 0.85f,
                                        animationSpec = beautifulSpring, label = "scale"
                                    )

                                    val isInstrumental = remember(line.text) { line.text.isInstrumentalLine() }

                                    // INSTRUMENTAL DOT STATE MODEL — one coherent transition per state
                                    // change (dots and their layout space appear/disappear TOGETHER via
                                    // AnimatedVisibility; no permanently pre-reserved spacing):
                                    //   NORMAL_LYRIC: line visible, no dots, normal spacing.
                                    //   INSTRUMENTAL_DOTS: dots expand INTO layout with their fade/scale.
                                    //   LYRIC_RETURN: dots shrink OUT of layout as the vocal line returns.
                                    androidx.compose.animation.AnimatedVisibility(
                                        visible = isInstrumental,
                                        enter = androidx.compose.animation.expandVertically(
                                            animationSpec = dotsIntSizeSpring, expandFrom = Alignment.CenterVertically
                                        ) + fadeIn(tween(600, easing = LinearOutSlowInEasing)),
                                        exit = androidx.compose.animation.shrinkVertically(
                                            animationSpec = dotsIntSizeSpring, shrinkTowards = Alignment.CenterVertically
                                        ) + fadeOut(tween(500, easing = FastOutSlowInEasing))
                                    ) {
                                        BouncingDotsIndicator(
                                            isActive = isInstrumental && isActive,
                                            alpha = animatedAlpha,
                                            scale = animatedScale,
                                            currentPos = smoothPos,
                                            lineStartMs = line.startTimeMs,
                                            lineEndMs = line.endTimeMs
                                        )
                                    }
                                    androidx.compose.animation.AnimatedVisibility(
                                        visible = !isInstrumental,
                                        enter = androidx.compose.animation.expandVertically(
                                            animationSpec = dotsIntSizeSpring, expandFrom = Alignment.CenterVertically
                                        ) + fadeIn(tween(600, easing = LinearOutSlowInEasing)),
                                        exit = androidx.compose.animation.shrinkVertically(
                                            animationSpec = dotsIntSizeSpring, shrinkTowards = Alignment.CenterVertically
                                        ) + fadeOut(tween(500, easing = FastOutSlowInEasing))
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 12.dp)
                                                .blur(if (!isActive && lyricsBlur) 2.5.dp else 0.dp)
                                                .graphicsLayer {
                                                    alpha = animatedAlpha
                                                    scaleX = animatedScale
                                                    scaleY = animatedScale
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                                val currentPos = smoothPos
                                                val activeMultiplier = ((animatedAlpha - 0.45f) / 0.55f).coerceIn(0f, 1f)

                                                if (line.words.isEmpty() || !prioritizeSyllableSync || line.wordsAreSynthetic) {
                                                    val currentPos = smoothPos
                                                    val progress = if (line.endTimeMs > line.startTimeMs) {
                                                        ((currentPos - line.startTimeMs).toFloat() / (line.endTimeMs - line.startTimeMs)).coerceIn(0f, 1f)
                                                    } else 0f

                                                    val sweepAlpha = 1f - (0.65f * activeMultiplier) + (0.65f * activeMultiplier * progress)
                                                    val shadowAlpha = (0.80f * progress * activeMultiplier).coerceIn(0f, 0.80f)

                                                    Text(
                                                        text = line.text,
                                                        style = TextStyle(
                                                            fontFamily = obsidianRounded,
                                                            fontWeight = FontWeight.Bold,
                                                            fontSize = 36.sp,
                                                            textAlign = TextAlign.Start,
                                                            lineHeight = 46.sp,
                                                            color = Color.White.copy(alpha = sweepAlpha),
                                                            shadow = if (shadowAlpha > 0.01f) Shadow(
                                                                color = Color.White.copy(alpha = shadowAlpha),
                                                                offset = Offset.Zero,
                                                                blurRadius = 16f * progress * activeMultiplier
                                                            ) else null
                                                        ),
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                } else {
                                                    Text(
                                                        text = buildAnnotatedString {
                                                            line.words.forEachIndexed { wordIndex, word ->
                                                                val wordStart = word.startTimeMs
                                                                val wordEnd = word.endTimeMs
                                                                val wordDur = (wordEnd - wordStart).coerceAtLeast(1L)
                                                                val isComplex = word.text.hasComplexScript()

                                                                if (isComplex) {
                                                                    // For Hindi and other complex scripts, keep the entire word as a single ligature run.
                                                                    // Splitting characters breaks HarfBuzz shaping and causes orphan dotted circles (◌).
                                                                    val wordProgress = ((currentPos - wordStart).toFloat() / wordDur).coerceIn(0f, 1f)
                                                                    val sweepAlpha = 1f - (0.65f * activeMultiplier) + (0.65f * activeMultiplier * wordProgress)
                                                                    val shadowAlpha = (0.80f * wordProgress * activeMultiplier).coerceIn(0f, 0.80f)
                                                                    val blurRadius = (16f * wordProgress * activeMultiplier).coerceAtLeast(0.1f)
                                                                    val wave = kotlin.math.sin(wordProgress * kotlin.math.PI).toFloat() * activeMultiplier
                                                                    val shiftMultiplier = 0.08f * wave

                                                                    withStyle(
                                                                        SpanStyle(
                                                                            color = Color.White.copy(alpha = sweepAlpha),
                                                                            baselineShift = androidx.compose.ui.text.style.BaselineShift(shiftMultiplier),
                                                                            shadow = if (shadowAlpha > 0.01f) Shadow(
                                                                                color = Color.White.copy(alpha = shadowAlpha),
                                                                                offset = Offset.Zero,
                                                                                blurRadius = blurRadius
                                                                            ) else null
                                                                        )
                                                                    ) { append(word.text) }
                                                                } else {
                                                                    val charCount = word.text.length.coerceAtLeast(1)
                                                                    val charDur = wordDur.toFloat() / charCount
                                                                    val fadeWindow = (charDur * 3f).coerceIn(150f, 400f)

                                                                    word.text.forEachIndexed { charIndex, char ->
                                                                        val charStart = wordStart + (charIndex * charDur).toLong()
                                                                        val charProgress = ((currentPos - charStart).toFloat() / fadeWindow).coerceIn(0f, 1f)

                                                                        val sweepAlpha = 1f - (0.65f * activeMultiplier) + (0.65f * activeMultiplier * charProgress)
                                                                        val shadowAlpha = (0.80f * charProgress * activeMultiplier).coerceIn(0f, 0.80f)
                                                                        val blurRadius = (16f * charProgress * activeMultiplier).coerceAtLeast(0.1f)
                                                                        val wave = kotlin.math.sin(charProgress * kotlin.math.PI).toFloat() * activeMultiplier
                                                                        val shiftMultiplier = 0.08f * wave

                                                                        withStyle(
                                                                            SpanStyle(
                                                                                color = Color.White.copy(alpha = sweepAlpha),
                                                                                baselineShift = androidx.compose.ui.text.style.BaselineShift(shiftMultiplier),
                                                                                shadow = if (shadowAlpha > 0.01f) Shadow(
                                                                                    color = Color.White.copy(alpha = shadowAlpha),
                                                                                    offset = Offset.Zero,
                                                                                    blurRadius = blurRadius
                                                                                ) else null
                                                                            )
                                                                        ) { append(char.toString()) }
                                                                    }
                                                                }

                                                                if (wordIndex < line.words.lastIndex) {
                                                                    val spaceProgress = ((currentPos - wordEnd).toFloat() / 200f).coerceIn(0f, 1f)
                                                                    val spaceAlpha = 1f - (0.65f * activeMultiplier) + (0.65f * activeMultiplier * spaceProgress)
                                                                    withStyle(SpanStyle(color = Color.White.copy(alpha = spaceAlpha))) { append(" ") }
                                                                }
                                                            }
                                                        },
                                                        style = TextStyle(
                                                            fontFamily = obsidianRounded, fontWeight = FontWeight.Bold,
                                                            fontSize = 36.sp, textAlign = TextAlign.Start, lineHeight = 46.sp
                                                        ),                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

