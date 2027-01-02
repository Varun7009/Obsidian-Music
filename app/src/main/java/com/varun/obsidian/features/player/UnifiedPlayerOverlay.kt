package com.varun.obsidian.features.player

import com.varun.obsidian.theme.ObsidianChrome
import com.varun.obsidian.theme.LocalClassicMiniPlayerDock
import com.varun.obsidian.theme.ObsidianLayout
import com.varun.obsidian.theme.obsidian

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import com.varun.obsidian.core.ui.backdropEffect
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.varun.obsidian.core.components.ObsidianSkipButton
import com.varun.obsidian.core.components.PlayPauseButton
import com.varun.obsidian.core.components.SketchTransitionSession
import com.varun.obsidian.core.components.quantizeMiniPlayerRingStep
import com.varun.obsidian.core.playback.PlaybackState
import com.varun.obsidian.core.utils.PerformanceMode
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Stable
class PlayerOverlayDeckState {
    var lyricsAnimProgressProvider: () -> Float = { 0f }
    var canvasMinimizeProgressProvider: () -> Float = { 0f }
    var isLyricsOpen by mutableStateOf(false)
    var isCanvasMode by mutableStateOf(false)
    var isAnyModalSheetOpen by mutableStateOf(false)
    var displayTitle by mutableStateOf("")
    var albumTargetId by mutableStateOf<String?>(null)
}

/**
 * Expansion Morphing Overlay (`expansionProgress: 0f..1f`).
 *
 * When resting (`!morphController.isVisible`), this composable renders nothing (`layout(0, 0) {}`, `alpha = 0f`)
 * with ZERO hit-testing so the docked BottomNavigationBar handles 100% of Circle, Pill, and Tabs visuals & taps.
 * The moment upward drag or Pill tap begins (`morphController.isVisible`), this container blooms out of
 * the exact measured `playerContainerBounds`, matching the docked bar's icons/art/title at p = 0f and morphing 1:1
 * into a crisp deep-Obsidian full-screen PlayerScreen without any blurry/transparent mid-drag wash.
 */
@OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)
@Composable
fun UnifiedPlayerOverlay(
    morphController: PlayerMorphController,
    hazeState: HazeState,
    sharedTransitionScope: androidx.compose.animation.SharedTransitionScope,
    playbackState: PlaybackState,
    currentPositionFlow: StateFlow<Long>,
    sleepTimerRemainingMsFlow: StateFlow<Long>,
    hasTrack: Boolean,
    isLoadingTrack: Boolean,
    isSecondaryScreen: Boolean,
    classicDock: Boolean = false,
    classicExpanded: Boolean = false,
    scrollCompact: Boolean = false,
    measuredStartRectProvider: (() -> Rect?)? = null,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeek: (Long) -> Unit,
    onShuffleClick: () -> Unit,
    onRepeatClick: () -> Unit,
    onSkipToQueueItem: (Int) -> Unit,
    onStartSleepTimer: (Long) -> Unit,
    onStartSleepTimerEndOfTrack: () -> Unit,
    onCancelSleepTimer: () -> Unit,
    onArtistClick: (String) -> Unit,
    onAlbumClick: (String) -> Unit,
    onMoveQueueItem: ((Int, Int) -> Unit)? = null,
    onRemoveQueueItem: ((Int) -> Unit)? = null,
    sharedSketchSession: SketchTransitionSession? = null,
    modifier: Modifier = Modifier
) {
    if (!hasTrack) return

    val density = LocalDensity.current
    val coroutineScope = rememberCoroutineScope()
    val primaryColor = MaterialTheme.colorScheme.primary

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val screenWidthDp = maxWidth
        val screenHeightDp = maxHeight
        val screenWidthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val screenHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val navBarBottomPx = WindowInsets.navigationBars.getBottom(density).toFloat()

        val horizontalMarginPx = with(density) { (if (classicDock) 14.dp else ObsidianLayout.inset).toPx() }
        val bottomMarginPx = with(density) {
            when {
                classicDock -> ObsidianLayout.classicMargin
                scrollCompact || isSecondaryScreen -> ObsidianLayout.gutter
                else -> ObsidianLayout.gutter * 2 + ObsidianLayout.tabRailHeight
            }.toPx()
        }
        val circleSizePx = with(density) { (if (classicDock || scrollCompact) ObsidianLayout.compactHeight else ObsidianLayout.playerHeight).toPx() }
        val spacingPx = with(density) { 10.dp.toPx() }
        val collapsedTopPx = (screenHeightPx - navBarBottomPx - bottomMarginPx - circleSizePx).coerceAtLeast(0f)

        val currentLiveMode by rememberUpdatedState(dockEntryMode(classicDock, !isSecondaryScreen, classicExpanded, scrollCompact))
        val currentMeasuredRectProvider by rememberUpdatedState(measuredStartRectProvider)

        val effectiveEntryModeProvider: () -> MiniPlayerEntryMode = remember {
            {
                if (morphController.isVisible) morphController.activeEntryMode else currentLiveMode
            }
        }

        val startRectProvider: () -> Rect = remember(
            screenWidthPx,
            screenHeightPx,
            collapsedTopPx,
            horizontalMarginPx,
            circleSizePx,
            spacingPx
        ) {
            {
                resolveMorphStartRect(
                    measured = currentMeasuredRectProvider?.invoke(),
                    mode = effectiveEntryModeProvider(),
                    screenWidthPx = screenWidthPx,
                    screenHeightPx = screenHeightPx,
                    collapsedTopPx = collapsedTopPx,
                    horizontalMarginPx = horizontalMarginPx,
                    circleSizePx = circleSizePx,
                    spacingPx = spacingPx
                )
            }
        }

        val targetCoordinates = remember(screenWidthPx, screenHeightPx, navBarBottomPx) {
            val isLandscape = screenWidthPx > screenHeightPx
            val fallbackControlsBottomMargin = with(density) { 24.dp.toPx() }
            val fallbackActionHeight = with(density) { 54.dp.toPx() }
            val fallbackSpacer20 = with(density) { 20.dp.toPx() }
            val fallbackPlaySize = with(density) { 76.dp.toPx() }
            val fallbackSpacer30 = with(density) { 30.dp.toPx() }
            val fallbackProgressH = with(density) { 64.dp.toPx() }
            val fallbackTitleH = with(density) { 64.dp.toPx() }
            val controlsBottom = screenHeightPx - navBarBottomPx - fallbackControlsBottomMargin
            val row3CenterY = if (isLandscape) {
                screenHeightPx * 0.62f
            } else {
                controlsBottom - fallbackActionHeight - fallbackSpacer20 - (fallbackPlaySize * 0.5f)
            }
            val titleRowTop = row3CenterY - (fallbackPlaySize * 0.5f) - fallbackSpacer30 - fallbackProgressH - fallbackSpacer20 - fallbackTitleH
            val progressRowBottom = row3CenterY - (fallbackPlaySize * 0.5f) - fallbackSpacer30
            val sliderCenterY = progressRowBottom - with(density) { 42.dp.toPx() }
            val rightCenterX = if (isLandscape) screenWidthPx * 0.72f else screenWidthPx * 0.5f
            val sideOffset = if (isLandscape) screenWidthPx * 0.14f else screenWidthPx * 0.28f
            val trackLeft = if (isLandscape) screenWidthPx * 0.48f else with(density) { 24.dp.toPx() }
            val trackRight = (screenWidthPx - with(density) { 24.dp.toPx() }).coerceAtLeast(trackLeft + 100f)
            PlayerTargetCoordinates().apply {
                titleTopLeft = Offset(
                    x = if (isLandscape) trackLeft else with(density) { 24.dp.toPx() },
                    y = if (isLandscape) screenHeightPx * 0.22f else (titleRowTop + with(density) { 4.dp.toPx() })
                )
                titleWidthPx = if (isLandscape) {
                    (trackRight - trackLeft - with(density) { 48.dp.toPx() }).coerceAtLeast(100f)
                } else {
                    (screenWidthPx - with(density) { (48 + 56).dp.toPx() }).coerceAtLeast(100f)
                }
                controlsCenterY = row3CenterY
                playPauseCenterX = rightCenterX
                previousCenterX = rightCenterX - sideOffset
                nextCenterX = rightCenterX + sideOffset
                progressTrackRect = Rect(
                    left = trackLeft,
                    top = sliderCenterY - with(density) { 12.dp.toPx() },
                    right = trackRight,
                    bottom = sliderCenterY + with(density) { 12.dp.toPx() }
                )
            }
        }
        val deckState = remember { PlayerOverlayDeckState() }
        val detailPillTint = com.varun.obsidian.theme.LocalMiniPlayerDetailTint.current
        val isLightMode = ObsidianChrome.lightMode
        val restingPillColor = ObsidianChrome.exactPillSurfaceColor(isLightMode, detailPillTint)
        val restingPillBorder = remember(isLightMode) { ObsidianChrome.exactPillBorderBrush(isLightMode) }
        val darkMorphBlurStyle = remember {
            HazeStyle(
                blurRadius = 25.dp,
                backgroundColor = Color.Black.copy(alpha = 0.72f),
                tint = HazeTint(Color.White.copy(alpha = 0.03f)),
                noiseFactor = 0.05f,
                fallbackTint = HazeTint(Color(0xFF08080A).copy(alpha = 0.94f)),
            )
        }
        val (_, morphAccentColor) = rememberMorphAccentPair(playbackState.nowPlaying.artworkUri)
        val auraPaintNeeded = !PerformanceMode.isReducedEffects()

        val currentPlayPause by rememberUpdatedState(onPlayPause)
        val currentNext by rememberUpdatedState(onNext)
        val currentPrevious by rememberUpdatedState(onPrevious)
        val currentOnAlbumClick by rememberUpdatedState(onAlbumClick)

        val screenWInt = screenWidthPx.roundToInt().coerceAtLeast(1)
        val screenHInt = screenHeightPx.roundToInt().coerceAtLeast(1)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = if (morphController.isVisible) 1f else 0f
                }
        ) {
            // Soft outer halo + pill frost backing + radial wave drawn behind the player RenderNode.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        if (!morphController.isVisible) return@drawBehind
                        val p = morphController.currentProgress
                        if (p >= 0.998f && !morphController.isDragging) return@drawBehind
                        val geom = computeMorphedContainerGeometry(
                            startRect = startRectProvider(),
                            entryMode = effectiveEntryModeProvider(),
                            screenWidthPx = screenWidthPx,
                            screenHeightPx = screenHeightPx,
                            progress = p
                        )
                        val haloAlpha = if (auraPaintNeeded) {
                            computeMorphOpticalGlowAlpha(p) * (1f - phaseProgress(p, 0.78f, 1.0f))
                        } else 0f
                        if (haloAlpha > 0.01f) {
                            val auraWidth = lerpFloat(9.dp.toPx(), 4.dp.toPx(), p.coerceIn(0f, 1f))
                            drawRoundRect(
                                color = morphAccentColor.copy(alpha = 0.22f * haloAlpha),
                                topLeft = Offset(geom.left - auraWidth * 0.25f, geom.top - auraWidth * 0.25f),
                                size = Size(
                                    (geom.width + auraWidth * 0.5f).coerceAtLeast(1f),
                                    (geom.height + auraWidth * 0.5f).coerceAtLeast(1f)
                                ),
                                cornerRadius = CornerRadius((geom.cornerRadiusPx + auraWidth * 0.25f).coerceAtLeast(0f)),
                                style = Stroke(width = auraWidth)
                            )
                        }
                        val waveIntensity = computeMorphOpticalGlowAlpha(p) * (1f - phaseProgress(p, 0.60f, 0.88f))
                        if (waveIntensity > 0.01f && auraPaintNeeded) {
                            drawRoundRect(
                                color = morphAccentColor.copy(alpha = 0.14f * waveIntensity),
                                topLeft = Offset(geom.left, geom.top),
                                size = Size(geom.width.coerceAtLeast(1f), geom.height.coerceAtLeast(1f)),
                                cornerRadius = CornerRadius(geom.cornerRadiusPx, geom.cornerRadiusPx),
                            )
                        }
                    }
            )

            // Optimized live GPU blur matching the resting dark mini player pill (0.5x downscaled Haze).
            // Drawn as its own clipped layer behind PlayerScreen so PlayerScreen never re-records.
            if (!isLightMode) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            if (!morphController.isVisible) {
                                alpha = 0f
                                clip = false
                                shape = RectangleShape
                                return@graphicsLayer
                            }
                            val p = morphController.currentProgress
                            val fadeOut = (1f - phaseProgress(p, 0.35f, 0.87f)).coerceIn(0f, 1f)
                            alpha = fadeOut
                            if (fadeOut <= 0.01f && !morphController.isDragging) {
                                clip = false
                                shape = RectangleShape
                                return@graphicsLayer
                            }
                            val geom = computeMorphedContainerGeometry(
                                startRect = startRectProvider(),
                                entryMode = effectiveEntryModeProvider(),
                                screenWidthPx = screenWidthPx,
                                screenHeightPx = screenHeightPx,
                                progress = p
                            )
                            clip = true
                            shape = MorphRoundRectShape(
                                left = geom.left,
                                top = geom.top,
                                right = geom.left + geom.width,
                                bottom = geom.top + geom.height,
                                cornerRadiusPx = geom.cornerRadiusPx,
                            )
                        }
                        .backdropEffect(state = hazeState, style = darkMorphBlurStyle) {
                            inputScale = HazeInputScale.Fixed(0.5f)
                            val active = morphController.isVisible && morphController.currentProgress < 0.88f
                            blurEnabled = active
                            canDrawArea = { morphController.isVisible && morphController.currentProgress < 0.88f }
                        }
                )
            }

            // Static full-screen layout clipped natively via HWUI Outline.Rounded on RenderNode:
            // zero relayouts, zero Skia Path stencil buffers, and zero child display-list invalidation.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .layout { measurable, _ ->
                        val childPlaceable = measurable.measure(Constraints.fixed(screenWInt, screenHInt))
                        if (!morphController.isVisible) {
                            layout(0, 0) { }
                        } else {
                            layout(screenWInt, screenHInt) {
                                childPlaceable.place(0, 0)
                            }
                        }
                    }
                    .graphicsLayer {
                        if (!morphController.isVisible) {
                            clip = false
                            shape = RectangleShape
                            return@graphicsLayer
                        }
                        val p = morphController.currentProgress
                        if (p >= 0.998f && !morphController.isDragging) {
                            clip = false
                            shape = RectangleShape
                            return@graphicsLayer
                        }
                        val geom = computeMorphedContainerGeometry(
                            startRect = startRectProvider(),
                            entryMode = effectiveEntryModeProvider(),
                            screenWidthPx = screenWidthPx,
                            screenHeightPx = screenHeightPx,
                            progress = p
                        )
                        clip = true
                        shape = MorphRoundRectShape(
                            left = geom.left,
                            top = geom.top,
                            right = geom.left + geom.width,
                            bottom = geom.top + geom.height,
                            cornerRadiusPx = geom.cornerRadiusPx,
                        )
                    }
                    // Light mode holds its exact resting pill color until the fullscreen background fades in (0.40..0.87).
                    // Dark mode uses the optimized live Haze blur sibling layer above.
                    .drawBehind {
                        if (!isLightMode || !morphController.isVisible) return@drawBehind
                        val p = morphController.currentProgress
                        if (p >= 0.90f && !morphController.isDragging) return@drawBehind
                        drawRect(color = restingPillColor)
                    }
            ) {
                PlayerScreen(
                    hazeState = hazeState,
                    sharedTransitionScope = sharedTransitionScope,
                    playbackState = playbackState,
                    currentPositionFlow = currentPositionFlow,
                    sleepTimerRemainingMsFlow = sleepTimerRemainingMsFlow,
                    onPlayPause = currentPlayPause,
                    onNext = currentNext,
                    onPrevious = currentPrevious,
                    onSeek = onSeek,
                    onShuffleClick = onShuffleClick,
                    onRepeatClick = onRepeatClick,
                    onBack = { morphController.collapse(coroutineScope) },
                    onSkipToQueueItem = onSkipToQueueItem,
                    onStartSleepTimer = onStartSleepTimer,
                    onStartSleepTimerEndOfTrack = onStartSleepTimerEndOfTrack,
                    onCancelSleepTimer = onCancelSleepTimer,
                    onArtistClick = onArtistClick,
                    onAlbumClick = currentOnAlbumClick,
                    onMoveQueueItem = onMoveQueueItem,
                    onRemoveQueueItem = onRemoveQueueItem,
                    morphController = morphController,
                    expansionProgressProvider = { morphController.currentProgress },
                    isPlayerActive = hasTrack,
                    isPlayerExpandedSettledProvider = { morphController.isExpandedSettled },
                    useUnifiedMorphSlots = true,
                    targetCoordinates = targetCoordinates,
                    deckState = deckState,
                    morphStartRectProvider = startRectProvider,
                    sharedSketchSession = sharedSketchSession,
                    sharedControlsOverlay = {
                        val hostDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
                        androidx.compose.runtime.CompositionLocalProvider(
                            androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr
                        ) {
                            SharedMorphControlsLayer(
                                morphController = morphController,
                                effectiveEntryModeProvider = effectiveEntryModeProvider,
                                startRectProvider = startRectProvider,
                                targetCoordinates = targetCoordinates,
                                deckState = deckState,
                                playbackState = playbackState,
                                isLoadingTrack = isLoadingTrack,
                                screenWidthPx = screenWidthPx,
                                screenHeightPx = screenHeightPx,
                                currentPositionFlow = currentPositionFlow,
                                hostLayoutDirection = hostDirection,
                                onPlayPause = currentPlayPause,
                                onNext = currentNext,
                                onPrevious = currentPrevious,
                                onAlbumClick = currentOnAlbumClick
                            )
                        }
                    }
                )
            }

            // Specular edge rim drawn over the clipped container without invalidating PlayerScreen.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        if (!morphController.isVisible) return@drawBehind
                        val p = morphController.currentProgress
                        if (p >= 0.998f && !morphController.isDragging) return@drawBehind
                        val rimEnvelope = (1f - phaseProgress(p, 0.36f, 0.62f)).coerceIn(0f, 1f)
                        if (rimEnvelope <= 0.01f) return@drawBehind
                        val geom = computeMorphedContainerGeometry(
                            startRect = startRectProvider(),
                            entryMode = effectiveEntryModeProvider(),
                            screenWidthPx = screenWidthPx,
                            screenHeightPx = screenHeightPx,
                            progress = p
                        )
                        val strokePx = 0.75.dp.toPx()
                        drawRoundRect(
                            brush = restingPillBorder,
                            topLeft = Offset(geom.left + strokePx * 0.5f, geom.top + strokePx * 0.5f),
                            size = Size(
                                (geom.width - strokePx).coerceAtLeast(1f),
                                (geom.height - strokePx).coerceAtLeast(1f)
                            ),
                            cornerRadius = CornerRadius((geom.cornerRadiusPx - strokePx * 0.5f).coerceAtLeast(0f)),
                            alpha = rimEnvelope,
                            style = Stroke(width = strokePx)
                        )
                    }
            )
        }
    }
}

internal data class MorphRoundRectShape(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val cornerRadiusPx: Float,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val w = right - left
        val h = bottom - top
        if (w <= 0f || h <= 0f) {
            return Outline.Rectangle(Rect.Zero)
        }
        val safeR = cornerRadiusPx.coerceIn(0f, minOf(w, h) * 0.5f)
        return Outline.Rounded(
            RoundRect(
                left = left,
                top = top,
                right = right,
                bottom = bottom,
                cornerRadius = CornerRadius(safeR, safeR),
            )
        )
    }
}

@Composable
private fun BoxScope.SharedMorphControlsLayer(
    morphController: PlayerMorphController,
    effectiveEntryModeProvider: () -> MiniPlayerEntryMode,
    startRectProvider: () -> Rect,
    targetCoordinates: PlayerTargetCoordinates,
    deckState: PlayerOverlayDeckState,
    playbackState: PlaybackState,
    isLoadingTrack: Boolean,
    screenWidthPx: Float,
    screenHeightPx: Float,
    currentPositionFlow: StateFlow<Long>,
    hostLayoutDirection: LayoutDirection = LayoutDirection.Ltr,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onAlbumClick: (String) -> Unit
) {
    val inkBlend by remember(morphController) {
        derivedStateOf {
            ObsidianChrome.morphInkProgress(ObsidianChrome.lightMode, morphController.currentProgress)
        }
    }
    val classicGeometry = LocalClassicMiniPlayerDock.current
    val isRtl = hostLayoutDirection == LayoutDirection.Rtl
    val miniPlayerInk = lerpColor(Color.Black, Color.White, inkBlend)
    val playCircleColor = lerpColor(Color.Black, Color.White, inkBlend)
    val playIconTint = lerpColor(Color.White, Color.Black, inkBlend)
    val currentTitle = deckState.displayTitle.ifBlank { playbackState.nowPlaying.title ?: "Now Playing" }
    val density = LocalDensity.current
    val isLandscape = screenWidthPx > screenHeightPx
    val landscapeCompactDeck = isLandscape && with(density) { screenHeightPx < 480.dp.toPx() }
    val titleBoxHeight = if (landscapeCompactDeck) 26.dp else 30.dp
    val titleFontSizeSp = if (landscapeCompactDeck) 20f else 24f
    val titleLineHeightSp = titleFontSizeSp * if (landscapeCompactDeck) 1.15f else 1.25f
    val skipBtnSize = if (landscapeCompactDeck) 56.dp else 64.dp
    val skipIconSize = if (landscapeCompactDeck) 34.dp else 38.dp
    val playBtnSize = if (landscapeCompactDeck) 68.dp else 76.dp
    val playIconSize = if (landscapeCompactDeck) 38.dp else 44.dp

    val showCircleRing by remember {
        derivedStateOf {
            morphController.isVisible &&
                effectiveEntryModeProvider() == MiniPlayerEntryMode.CIRCLE &&
                morphController.currentProgress < 0.995f
        }
    }
    val showMiniSpinner by remember {
        derivedStateOf {
            isLoadingTrack &&
                morphController.isVisible &&
                morphController.currentProgress < 0.25f
        }
    }
    val isTitleClickable by remember {
        derivedStateOf {
            morphController.currentProgress > 0.80f &&
                morphController.currentProgress < 0.96f &&
                !deckState.isLyricsOpen &&
                !deckState.isAnyModalSheetOpen &&
                !deckState.albumTargetId.isNullOrBlank()
        }
    }
    val isMainControlsEnabled by remember {
        derivedStateOf {
            morphController.currentProgress > 0.55f &&
                morphController.currentProgress < 0.96f &&
                !deckState.isLyricsOpen &&
                !deckState.isAnyModalSheetOpen &&
                deckState.canvasMinimizeProgressProvider() < 0.3f
        }
    }
    val deckVisible by remember {
        derivedStateOf { morphController.isVisible }
    }

    if (showCircleRing) {
        MorphingProgressRingToBar(
            currentPositionFlow = currentPositionFlow,
            durationProvider = { playbackState.duration },
            expansionProgressProvider = { morphController.currentProgress },
            startRectProvider = startRectProvider,
            targetTrackRectProvider = { targetCoordinates.progressTrackRect },
            canvasMinimizeProvider = { deckState.canvasMinimizeProgressProvider() },
            lyricsProgressProvider = { deckState.lyricsAnimProgressProvider() }
        )
    }

    if (showMiniSpinner) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .graphicsLayer {
                    val p = morphController.currentProgress
                    val mode = effectiveEntryModeProvider()
                    val fade = (1f - phaseProgress(p, 0f, 0.20f)).coerceIn(0f, 1f)
                    alpha = fade
                    val sr = startRectProvider()
                    val artMarginX = (when { classicGeometry && mode == MiniPlayerEntryMode.CIRCLE -> 7.dp; classicGeometry -> 6.dp; mode == MiniPlayerEntryMode.CIRCLE -> 9.dp; else -> ObsidianLayout.gutter }).toPx()
                    translationX = sr.left + artMarginX + ((if (classicGeometry) 44.dp else ObsidianLayout.playerArt) - 20.dp).toPx() / 2
                    translationY = sr.top + (sr.height - 20.dp.toPx()) * 0.5f
                },
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(
                color = Color.White,
                strokeWidth = 2.dp,
                modifier = Modifier.fillMaxSize()
            )
        }
    }

    if (deckVisible) {
        val staticTitleWidthDp = with(density) {
            targetCoordinates.titleWidthPx.coerceAtLeast(120.dp.toPx()).toDp()
        }
        Box(
            modifier = Modifier
                .width(staticTitleWidthDp)
                .graphicsLayer {
                    val p = morphController.currentProgress
                    if (p >= 0.97f) {
                        alpha = 0f
                        return@graphicsLayer
                    }
                    val mode = effectiveEntryModeProvider()
                    val sr = startRectProvider()
                    val lp = deckState.lyricsAnimProgressProvider()
                    val rawCmp = deckState.canvasMinimizeProgressProvider()
                    val cmp = if (mode == MiniPlayerEntryMode.CIRCLE) rawCmp else rawCmp * phaseProgress(p, 0.12f, 0.65f)
                    val lyricsFade = (1f - lp).coerceIn(0f, 1f)
                    val lyricsTy = screenHeightPx * 0.12f * lp
                    val titleCrossfade = 1f - phaseProgress(cmp, 0.12f, 0.28f)
                    val handoffOut = computeMorphControlsDeckFadeOut(p)
                    val canvasFade = (titleCrossfade * handoffOut).coerceIn(0f, 1f)

                    val targetX = targetCoordinates.titleTopLeft.x
                    val targetY = targetCoordinates.titleTopLeft.y

                    if (mode == MiniPlayerEntryMode.CIRCLE) {
                        val titleP = phaseProgress(p, 0.20f, 0.78f)
                        val eased = FluidMorphCurve.transform(titleP)
                        val s = lerpFloat(0.84f, 1f, eased)
                        alpha = phaseProgress(titleP, 0f, 0.72f) * lyricsFade * canvasFade
                        transformOrigin = TransformOrigin(0f, 0.5f)
                        scaleX = s
                        scaleY = s
                        translationX = targetX
                        translationY = lerpFloat(targetY + 26.dp.toPx(), targetY, eased) + lyricsTy
                    } else {
                        val eased = FluidMorphCurve.transform(p)
                        val s = lerpFloat((if (classicGeometry) 14f else 15f) / titleFontSizeSp, 1f, eased)
                        val artEndDp = if (classicGeometry) 58.dp else (ObsidianLayout.gutter * 2 + ObsidianLayout.playerArt)
                        val controlsReserveDp = if (classicGeometry) 108.dp else (ObsidianLayout.playerControlsEnd + ObsidianLayout.touch * 3f + 4.dp)
                        val pillStartX = if (isRtl) {
                            sr.right - artEndDp.toPx() - size.width
                        } else {
                            sr.left + artEndDp.toPx()
                        }
                        val pillCenterY = sr.top + sr.height * 0.5f
                        val pillTop = pillCenterY - (size.height * 0.5f) - (if (classicGeometry) 0.dp else 8.dp).toPx()
                        alpha = lyricsFade * canvasFade
                        transformOrigin = TransformOrigin(if (isRtl) 1f else 0f, 0.5f)
                        scaleX = s
                        scaleY = s
                        translationX = lerpFloat(pillStartX, targetX, eased)
                        translationY = lerpFloat(pillTop, targetY, eased) + lyricsTy
                    }
                }
                // Zero-relayout right-edge clip: matches the narrow pill title width at p=0 so the
                // song title never snaps wide or overlaps skip/play buttons when dragging begins.
                .drawWithContent {
                    val mode = effectiveEntryModeProvider()
                    if (mode == MiniPlayerEntryMode.CIRCLE) {
                        drawContent()
                        return@drawWithContent
                    }
                    val p = morphController.currentProgress
                    val sr = startRectProvider()
                    val eased = FluidMorphCurve.transform(p)
                    val s = lerpFloat((if (classicGeometry) 14f else 15f) / titleFontSizeSp, 1f, eased)
                        .coerceAtLeast(0.01f)
                    val artEndDp = if (classicGeometry) 58.dp else (ObsidianLayout.gutter * 2 + ObsidianLayout.playerArt)
                    val controlsReserveDp = if (classicGeometry) 108.dp else (ObsidianLayout.playerControlsEnd + ObsidianLayout.touch * 3f + 4.dp)
                    val pillVisibleTitlePx = (sr.width - (artEndDp + controlsReserveDp).toPx()).coerceAtLeast(24.dp.toPx())
                    val expandClipP = FluidMorphCurve.transform(phaseProgress(p, 0f, 0.58f))
                    val clipWidthInLocalPx = lerpFloat(pillVisibleTitlePx / s, size.width, expandClipP)
                        .coerceIn(0f, size.width)
                    if (isRtl) {
                        clipRect(left = (size.width - clipWidthInLocalPx).coerceAtLeast(0f)) {
                            this@drawWithContent.drawContent()
                        }
                    } else {
                        clipRect(right = clipWidthInLocalPx) {
                            this@drawWithContent.drawContent()
                        }
                    }
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = isTitleClickable && deckState.canvasMinimizeProgressProvider() < 0.2f,
                    onClick = {
                        deckState.albumTargetId?.let(onAlbumClick)
                    }
                ),
            contentAlignment = if (isRtl) Alignment.CenterEnd else Alignment.CenterStart
        ) {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalLayoutDirection provides hostLayoutDirection
            ) {
                Text(
                    text = currentTitle,
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = titleFontSizeSp.sp,
                        lineHeight = titleLineHeightSp.sp
                    ),
                    color = miniPlayerInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Box(
            modifier = Modifier
            .size(skipBtnSize)
            .graphicsLayer {
                if (!morphController.isVisible) {
                    alpha = 0f
                    return@graphicsLayer
                }
                val p = morphController.currentProgress
                if (p >= 0.97f) {
                    alpha = 0f
                    return@graphicsLayer
                }
                    val mode = effectiveEntryModeProvider()
                    val sr = startRectProvider()
                    val baseHalf = (skipBtnSize.toPx() * 0.5f)
                    val lp = deckState.lyricsAnimProgressProvider()
                    val rawCmp = deckState.canvasMinimizeProgressProvider()
                    val cmp = if (mode == MiniPlayerEntryMode.CIRCLE) rawCmp else rawCmp * phaseProgress(p, 0.12f, 0.65f)
                    val lyricsFade = (1f - lp).coerceIn(0f, 1f)
                    val lyricsTy = screenHeightPx * 0.12f * lp
                    val handoffOut = computeMorphControlsDeckFadeOut(p)
                    val canvasFade = ((1f - phaseProgress(cmp, 0f, 0.55f)) * handoffOut).coerceIn(0f, 1f)

                    if (mode == MiniPlayerEntryMode.CIRCLE) {
                        val geom = computeMorphedContainerGeometry(sr, mode, screenWidthPx, screenHeightPx, p)
                        val bubbleCx = geom.left + geom.width * 0.5f
                        val playOriginCy = lerpFloat(geom.top + geom.height * 0.5f, targetCoordinates.controlsCenterY, 0.36f)
                        val playEased = FluidMorphCurve.transform(phaseProgress(p, 0.16f, 0.88f))
                        val playLiveX = lerpFloat(bubbleCx, targetCoordinates.playPauseCenterX, playEased)
                        val playLiveY = lerpFloat(playOriginCy, targetCoordinates.controlsCenterY, playEased)

                        val wingP = phaseProgress(p, 0.24f, 0.94f)
                        val eased = FluidMorphCurve.transform(wingP)
                        val cx = lerpFloat(playLiveX - 26.dp.toPx(), targetCoordinates.previousCenterX, eased)
                        val cy = lerpFloat(playLiveY, targetCoordinates.controlsCenterY, eased) - sin(PI.toFloat() * wingP).coerceIn(0f, 1f) * 8.dp.toPx()
                        val s = lerpFloat(0.42f, 1f, eased)
                        alpha = phaseProgress(wingP, 0f, 0.52f) * lyricsFade * canvasFade
                        scaleX = s
                        scaleY = s
                        translationX = cx - baseHalf
                        translationY = cy - baseHalf + lyricsTy
                    } else if (!classicGeometry) {
                        val eased = FluidMorphCurve.transform(p)
                        val startCx = if (isRtl) {
                            sr.left + (ObsidianLayout.gutter + ObsidianLayout.touch * 0.5f).toPx()
                        } else {
                            sr.right - (ObsidianLayout.playerControlsEnd + ObsidianLayout.touch * 2.5f).toPx()
                        }
                        val startCy = sr.center.y
                        val s = lerpFloat(ObsidianLayout.touch.toPx() / skipBtnSize.toPx(), 1f, eased)
                        val cx = lerpFloat(startCx, targetCoordinates.previousCenterX, eased)
                        val cy = lerpFloat(startCy, targetCoordinates.controlsCenterY, eased) - sin(PI.toFloat() * p.coerceIn(0f, 1f)) * 8.dp.toPx()
                        alpha = lyricsFade * canvasFade
                        scaleX = s
                        scaleY = s
                        translationX = cx - baseHalf
                        translationY = cy - baseHalf + lyricsTy
                    } else {
                        val playEased = FluidMorphCurve.transform(p)
                        val playStartCx = sr.right - (if (classicGeometry) 76.dp else ObsidianLayout.playerControlsEnd + ObsidianLayout.touch * 1.5f).toPx()
                        val playStartCy = sr.top + sr.height * 0.5f
                        val playLiveX = lerpFloat(playStartCx, targetCoordinates.playPauseCenterX, playEased)
                        val playLiveY = lerpFloat(playStartCy, targetCoordinates.controlsCenterY, playEased)

                        val wingP = phaseProgress(p, 0.14f, 0.92f)
                        val eased = FluidMorphCurve.transform(wingP)
                        val cx = lerpFloat(playLiveX - 24.dp.toPx(), targetCoordinates.previousCenterX, eased)
                        val cy = lerpFloat(playLiveY, targetCoordinates.controlsCenterY, eased) - sin(PI.toFloat() * wingP).coerceIn(0f, 1f) * 8.dp.toPx()
                        val s = lerpFloat(0.40f, 1f, eased)
                        alpha = phaseProgress(wingP, 0f, 0.55f) * lyricsFade * canvasFade
                        scaleX = s
                        scaleY = s
                        translationX = cx - baseHalf
                        translationY = cy - baseHalf + lyricsTy
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            ObsidianSkipButton(
                isNext = false,
                iconSize = skipIconSize,
                tint = miniPlayerInk,
                enabled = isMainControlsEnabled,
                onClick = { if (isMainControlsEnabled) onPrevious() },
                modifier = Modifier.size(skipBtnSize)
            )
        }

        PlayPauseButton(
            isPlaying = playbackState.isPlaying,
            isBuffering = playbackState.isBuffering,
            iconSize = playIconSize,
            tint = playIconTint,
            circleBackgroundColor = playCircleColor,
            pressable = true,
            enabled = isMainControlsEnabled,
            onClick = onPlayPause,
            modifier = Modifier
            .size(playBtnSize)
            .graphicsLayer {
                if (!morphController.isVisible) {
                    alpha = 0f
                    return@graphicsLayer
                }
                val p = morphController.currentProgress
                if (p >= 0.97f) {
                    alpha = 0f
                    return@graphicsLayer
                }
                    val mode = effectiveEntryModeProvider()
                    val sr = startRectProvider()
                    val baseHalf = (playBtnSize.toPx() * 0.5f)
                    val lp = deckState.lyricsAnimProgressProvider()
                    val rawCmp = deckState.canvasMinimizeProgressProvider()
                    val cmp = if (mode == MiniPlayerEntryMode.CIRCLE) rawCmp else rawCmp * phaseProgress(p, 0.12f, 0.65f)
                    val lyricsFade = (1f - lp).coerceIn(0f, 1f)
                    val lyricsTy = screenHeightPx * 0.12f * lp
                    val handoffOut = computeMorphControlsDeckFadeOut(p)
                    val canvasFade = ((1f - phaseProgress(cmp, 0f, 0.55f)) * handoffOut).coerceIn(0f, 1f)

                    if (mode == MiniPlayerEntryMode.CIRCLE) {
                        val ctrlP = phaseProgress(p, 0.16f, 0.88f)
                        val eased = FluidMorphCurve.transform(ctrlP)
                        val geom = computeMorphedContainerGeometry(sr, mode, screenWidthPx, screenHeightPx, p)
                        val bubbleCx = geom.left + geom.width * 0.5f
                        val originCy = lerpFloat(geom.top + geom.height * 0.5f, targetCoordinates.controlsCenterY, 0.36f)
                        val cx = lerpFloat(bubbleCx, targetCoordinates.playPauseCenterX, eased)
                        val cy = lerpFloat(originCy, targetCoordinates.controlsCenterY, eased) - sin(PI.toFloat() * ctrlP).coerceIn(0f, 1f) * 10.dp.toPx()
                        val s = lerpFloat(0.38f, 1f, eased) + 0.045f * sin(PI.toFloat() * ctrlP).coerceIn(0f, 1f)
                        alpha = phaseProgress(ctrlP, 0f, 0.48f) * lyricsFade * canvasFade
                        scaleX = s
                        scaleY = s
                        translationX = cx - baseHalf
                        translationY = cy - baseHalf + lyricsTy
                    } else {
                        val eased = FluidMorphCurve.transform(p)
                        val startCx = if (isRtl) {
                            sr.left + (if (classicGeometry) 76.dp else ObsidianLayout.gutter + ObsidianLayout.touch * 1.5f).toPx()
                        } else {
                            sr.right - (if (classicGeometry) 76.dp else ObsidianLayout.playerControlsEnd + ObsidianLayout.touch * 1.5f).toPx()
                        }
                        val startCy = sr.top + sr.height * 0.5f
                        val s = lerpFloat((if (classicGeometry) 40.dp else ObsidianLayout.touch).toPx() / playBtnSize.toPx(), 1f, eased)
                        val cx = lerpFloat(startCx, targetCoordinates.playPauseCenterX, eased)
                        val cy = lerpFloat(startCy, targetCoordinates.controlsCenterY, eased) - sin(PI.toFloat() * p.coerceIn(0f, 1f)) * 10.dp.toPx()
                        alpha = lyricsFade * canvasFade
                        scaleX = s
                        scaleY = s
                        translationX = cx - baseHalf
                        translationY = cy - baseHalf + lyricsTy
                    }
                }
        )

        Box(
            modifier = Modifier
            .size(skipBtnSize)
            .graphicsLayer {
                if (!morphController.isVisible) {
                    alpha = 0f
                    return@graphicsLayer
                }
                val p = morphController.currentProgress
                if (p >= 0.97f) {
                    alpha = 0f
                    return@graphicsLayer
                }
                    val mode = effectiveEntryModeProvider()
                    val sr = startRectProvider()
                    val baseHalf = (skipBtnSize.toPx() * 0.5f)
                    val lp = deckState.lyricsAnimProgressProvider()
                    val rawCmp = deckState.canvasMinimizeProgressProvider()
                    val cmp = if (mode == MiniPlayerEntryMode.CIRCLE) rawCmp else rawCmp * phaseProgress(p, 0.12f, 0.65f)
                    val lyricsFade = (1f - lp).coerceIn(0f, 1f)
                    val lyricsTy = screenHeightPx * 0.12f * lp
                    val handoffOut = computeMorphControlsDeckFadeOut(p)
                    val canvasFade = ((1f - phaseProgress(cmp, 0f, 0.55f)) * handoffOut).coerceIn(0f, 1f)

                    if (mode == MiniPlayerEntryMode.CIRCLE) {
                        val geom = computeMorphedContainerGeometry(sr, mode, screenWidthPx, screenHeightPx, p)
                        val bubbleCx = geom.left + geom.width * 0.5f
                        val playOriginCy = lerpFloat(geom.top + geom.height * 0.5f, targetCoordinates.controlsCenterY, 0.36f)
                        val playEased = FluidMorphCurve.transform(phaseProgress(p, 0.16f, 0.88f))
                        val playLiveX = lerpFloat(bubbleCx, targetCoordinates.playPauseCenterX, playEased)
                        val playLiveY = lerpFloat(playOriginCy, targetCoordinates.controlsCenterY, playEased)

                        val wingP = phaseProgress(p, 0.24f, 0.94f)
                        val eased = FluidMorphCurve.transform(wingP)
                        val cx = lerpFloat(playLiveX + 26.dp.toPx(), targetCoordinates.nextCenterX, eased)
                        val cy = lerpFloat(playLiveY, targetCoordinates.controlsCenterY, eased) - sin(PI.toFloat() * wingP).coerceIn(0f, 1f) * 8.dp.toPx()
                        val s = lerpFloat(0.42f, 1f, eased)
                        alpha = phaseProgress(wingP, 0f, 0.52f) * lyricsFade * canvasFade
                        scaleX = s
                        scaleY = s
                        translationX = cx - baseHalf
                        translationY = cy - baseHalf + lyricsTy
                    } else {
                        val eased = FluidMorphCurve.transform(p)
                        val startCx = if (isRtl) {
                            sr.left + (if (classicGeometry) 30.dp else ObsidianLayout.gutter + ObsidianLayout.touch * 2.5f).toPx()
                        } else {
                            sr.right - (if (classicGeometry) 30.dp else ObsidianLayout.playerControlsEnd + ObsidianLayout.touch / 2).toPx()
                        }
                        val startCy = sr.top + sr.height * 0.5f
                        val s = lerpFloat((if (classicGeometry) 40.dp else ObsidianLayout.touch).toPx() / skipBtnSize.toPx(), 1f, eased)
                        val cx = lerpFloat(startCx, targetCoordinates.nextCenterX, eased)
                        val cy = lerpFloat(startCy, targetCoordinates.controlsCenterY, eased) - sin(PI.toFloat() * p.coerceIn(0f, 1f)) * 8.dp.toPx()
                        alpha = lyricsFade * canvasFade
                        scaleX = s
                        scaleY = s
                        translationX = cx - baseHalf
                        translationY = cy - baseHalf + lyricsTy
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            ObsidianSkipButton(
                isNext = true,
                iconSize = skipIconSize,
                tint = miniPlayerInk,
                enabled = isMainControlsEnabled,
            onClick = { if (isMainControlsEnabled) onNext() },
            modifier = Modifier.size(skipBtnSize)
        )
    }
    }
}

@Composable
private fun MorphingProgressRingToBar(
    currentPositionFlow: StateFlow<Long>,
    durationProvider: () -> Long,
    expansionProgressProvider: () -> Float,
    startRectProvider: () -> Rect,
    targetTrackRectProvider: () -> Rect,
    canvasMinimizeProvider: () -> Float,
    lyricsProgressProvider: () -> Float
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentDurationProvider by rememberUpdatedState(durationProvider)
    var ringStep by remember(currentPositionFlow) {
        mutableIntStateOf(quantizeMiniPlayerRingStep(currentPositionFlow.value, currentDurationProvider()))
    }
    LaunchedEffect(currentPositionFlow, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            currentPositionFlow.collect { posMs ->
                val nextStep = quantizeMiniPlayerRingStep(posMs, currentDurationProvider())
                if (nextStep != ringStep) ringStep = nextStep
            }
        }
    }

    val trackPath = remember { Path() }
    val activePath = remember { Path() }

    Canvas(modifier = Modifier.fillMaxSize()) {
        val p = expansionProgressProvider()
        val t = FastOutSlowInEasing.transform(phaseProgress(p, 0.04f, 0.88f))
        val handoffOut = 1f - phaseProgress(p, 0.82f, 0.98f)
        val hideInImmersiveOrLyrics = (1f - canvasMinimizeProvider() * phaseProgress(p, 0.25f, 0.85f)) *
            (1f - lyricsProgressProvider())
        val finalAlpha = (handoffOut * hideInImmersiveOrLyrics).coerceIn(0f, 1f)
        if (finalAlpha <= 0.005f) return@Canvas

        val progressFraction = ringStep.toFloat() / 240f
        val sr = startRectProvider()
        val circleCx = sr.left + sr.width * 0.5f
        val circleCy = sr.top + sr.height * 0.5f
        val circleR = (sr.height * 0.5f - 3.dp.toPx()).coerceAtLeast(12f)

        val tr = targetTrackRectProvider()
        val capInset = 2.dp.toPx()
        val barLeft = tr.left + capInset
        val barRight = (tr.right - capInset).coerceAtLeast(barLeft + 16f)
        val barCy = (tr.top + tr.bottom) * 0.5f

        val inkT = ObsidianChrome.morphInkProgress(ObsidianChrome.lightMode, p)
        val baseInk = lerpColor(Color.Black, Color.White, inkT)
        val trackColor = baseInk.copy(alpha = 0.16f * finalAlpha)
        val activeColor = baseInk.copy(alpha = finalAlpha)
        val strokeW = lerpFloat(3.dp.toPx(), 3.5.dp.toPx(), t)

        trackPath.rewind()
        val trackSteps = 28
        for (i in 0..trackSteps) {
            val u = i / trackSteps.toFloat()
            val theta = -PI.toFloat() * 0.5f + (2f * PI.toFloat()) * u
            val cxPt = circleCx + circleR * cos(theta)
            val cyPt = circleCy + circleR * sin(theta)
            val bxPt = lerpFloat(barLeft, barRight, u)
            val px = lerpFloat(cxPt, bxPt, t)
            val py = lerpFloat(cyPt, barCy, t)
            if (i == 0) trackPath.moveTo(px, py) else trackPath.lineTo(px, py)
        }
        drawPath(
            path = trackPath,
            color = trackColor,
            style = Stroke(width = strokeW, cap = StrokeCap.Round)
        )

        if (progressFraction > 0.002f) {
            activePath.rewind()
            val activeSteps = 20
            for (i in 0..activeSteps) {
                val u = (i / activeSteps.toFloat()) * progressFraction
                val theta = -PI.toFloat() * 0.5f + (2f * PI.toFloat()) * u
                val cxPt = circleCx + circleR * cos(theta)
                val cyPt = circleCy + circleR * sin(theta)
                val bxPt = lerpFloat(barLeft, barRight, u)
                val px = lerpFloat(cxPt, bxPt, t)
                val py = lerpFloat(cyPt, barCy, t)
                if (i == 0) activePath.moveTo(px, py) else activePath.lineTo(px, py)
            }
            drawPath(
                path = activePath,
                color = activeColor,
                style = Stroke(width = strokeW, cap = StrokeCap.Round)
            )
        }
    }
}
