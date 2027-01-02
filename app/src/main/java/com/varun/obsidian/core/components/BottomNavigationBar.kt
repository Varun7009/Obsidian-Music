package com.varun.obsidian.core.components

import com.varun.obsidian.theme.ObsidianChrome

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.varun.obsidian.theme.ObsidianLayout
import com.varun.obsidian.theme.obsidian
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.varun.obsidian.core.playback.PlaybackState
import dev.chrisbanes.haze.HazeState
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.platform.LocalConfiguration
import com.varun.obsidian.core.utils.landscapeSafeHorizontalPadding
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.absoluteValue
import kotlin.math.roundToInt

data class BottomNavItem(
    val title: String,
    val icon: ImageVector,
    val route: String
)

/**
 * The stacked playback deck and tab rail use the same inset metrics as page content.
 */
@Composable
fun BottomNavigationBar(
    items: List<BottomNavItem>,
    currentRoute: String,
    isHistoryDrawerOpen: Boolean,
    playbackStateProvider: () -> PlaybackState,
    currentPositionFlow: StateFlow<Long>,
    hasTrack: Boolean,
    isLoadingTrack: Boolean,
    hazeState: HazeState,
    onItemClick: (String) -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onExpandPlayer: () -> Unit,
    onStartDragPlayer: ((initialDeltaY: Float, isCircleEntry: Boolean) -> Unit)? = null,
    onDragPlayer: ((Float) -> Unit)? = null,
    onReleaseDragPlayer: ((Float) -> Unit)? = null,
    isArtworkTransitioning: Boolean = false,
    onArtworkBoundsChanged: ((Rect) -> Unit)? = null,
    onPlayerContainerBoundsChanged: ((Rect) -> Unit)? = null,
    isMorphOverlayActiveProvider: () -> Boolean = { false },
    expansionProgressProvider: () -> Float = { 0f },
    artworkAlphaProvider: (() -> Float)? = null,
    sharedSketchSession: SketchTransitionSession? = null,
    isSketchTransitionEnabled: Boolean = true,
    trackTransitionStyle: com.varun.obsidian.core.data.local.TrackTransitionStyle = if (isSketchTransitionEnabled) com.varun.obsidian.core.data.local.TrackTransitionStyle.SKETCH else com.varun.obsidian.core.data.local.TrackTransitionStyle.CLASSIC,
    modifier: Modifier = Modifier,
    onPrevious: () -> Unit = {},
    classic: Boolean = false,
    classicExpanded: Boolean = false,
    compactOnScroll: Boolean = false,
    reduceDockMotion: Boolean = false,
    onClassicExpandedChange: (Boolean) -> Unit = {},
) {

    if (classic) {
        ClassicBottomDock(
            items = items, currentRoute = currentRoute, isHistoryDrawerOpen = isHistoryDrawerOpen,
            playbackStateProvider = playbackStateProvider, currentPositionFlow = currentPositionFlow,
            hasTrack = hasTrack, isLoadingTrack = isLoadingTrack, hazeState = hazeState,
            onCloseDrawer = {}, onItemClick = onItemClick, onPlayPause = onPlayPause, onNext = onNext,
            onPrevious = {}, onExpandPlayer = onExpandPlayer, onStartDragPlayer = onStartDragPlayer,
            onDragPlayer = onDragPlayer, onReleaseDragPlayer = onReleaseDragPlayer,
            isArtworkTransitioning = isArtworkTransitioning, onArtworkBoundsChanged = onArtworkBoundsChanged,
            onPlayerContainerBoundsChanged = onPlayerContainerBoundsChanged,
            isMorphOverlayActiveProvider = isMorphOverlayActiveProvider,
            expansionProgressProvider = expansionProgressProvider,
            isMusicExpanded = classicExpanded, onMusicExpandedChange = onClassicExpandedChange,
            artworkAlphaProvider = artworkAlphaProvider, sharedSketchSession = sharedSketchSession,
            isSketchTransitionEnabled = isSketchTransitionEnabled, trackTransitionStyle = trackTransitionStyle,
            modifier = modifier,
        )
        return
    }

    val isLandscape = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
    val showTabs = items.any { it.route == currentRoute }
    var lastRailRoute by remember { mutableStateOf(currentRoute) }
    if (showTabs) SideEffect { lastRailRoute = currentRoute }
    val railPresence by animateFloatAsState(
        targetValue = if (showTabs) 1f else 0f,
        animationSpec = if (reduceDockMotion) snap() else spring(
            dampingRatio = 0.92f,
            stiffness = Spring.StiffnessMediumLow,
            visibilityThreshold = 0.01f,
        ),
        label = "destination_rail_handoff"
    )
    val visibleRail = railPresence.coerceIn(0f, 1.04f)
    val compactAnimation by animateFloatAsState(
        targetValue = if (compactOnScroll && showTabs && hasTrack) 1f else 0f,
        animationSpec = if (reduceDockMotion) snap() else spring(
            dampingRatio = 0.84f,
            stiffness = 260f,
            visibilityThreshold = 0.001f,
        ),
        label = "scroll_mini_dock"
    )
    val playerShape = RoundedCornerShape((24f + 5f * compactAnimation).dp)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .landscapeSafeHorizontalPadding()
            .padding(start = ObsidianLayout.inset, end = ObsidianLayout.inset, bottom = ObsidianLayout.gutter),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = !isHistoryDrawerOpen,
            enter = slideInVertically(initialOffsetY = { it }) + fadeIn(tween(180)),
            exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(tween(160)),
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .widthIn(max = if (isLandscape) 580.dp else 640.dp)
                    .fillMaxWidth()
                    .height(
                        when {
                            hasTrack -> ObsidianLayout.stackedDockHeight(visibleRail, compactAnimation)
                            else -> ObsidianLayout.tabRailHeight
                        }
                    )
            ) {
                val completeWidth = maxWidth
                val playerWidth = completeWidth - (completeWidth - ObsidianLayout.compactHeight) * compactAnimation
                val railWidth = completeWidth - (ObsidianLayout.compactHeight + ObsidianLayout.gutter) * compactAnimation
                if (visibleRail > 0.025f) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .width(railWidth)
                            .height(ObsidianLayout.tabRailHeight)
                            .graphicsLayer {
                                val p = expansionProgressProvider()
                                val routeProgress = visibleRail.coerceIn(0f, 1f)
                                alpha = routeProgress
                                translationY = 20.dp.toPx() * (1f - routeProgress) +
                                    96.dp.toPx() * androidx.compose.animation.core.FastOutSlowInEasing.transform((p / 0.26f).coerceIn(0f, 1f))
                                scaleX = 0.97f + 0.03f * routeProgress
                            }
                            .then(if (!showTabs) Modifier.clearAndSetSemantics { } else Modifier)
                            .drawWithContent { if (expansionProgressProvider() < 0.26f) drawContent() }
                            .shadow(if (ObsidianChrome.lightMode) 6.dp else 10.dp, CircleShape, spotColor = Color.Black.copy(alpha = if (ObsidianChrome.lightMode) 0.13f else 0.32f))
                            .obsidianMinimalGlassEffect(
                                hazeState = hazeState, shape = CircleShape,
                                blurEnabledProvider = {
                                    visibleRail >= 0.99f &&
                                        if (ObsidianChrome.lightMode) expansionProgressProvider() < 0.01f
                                        else expansionProgressProvider() < 0.26f
                                }
                            )
                    ) {
                        ExpandedTabsContent(
                            items = items, currentRoute = if (showTabs) currentRoute else lastRailRoute, hasTrack = compactAnimation > 0.5f,
                            currentWidth = railWidth,
                            compactProgress = compactAnimation,
                            interactionEnabledProvider = { showTabs && visibleRail >= 0.86f && expansionProgressProvider() < 0.05f },
                            onItemClick = onItemClick
                        )
                    }
                }
                if (hasTrack) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .width(playerWidth)
                            .height((60f - 2f * compactAnimation).dp)
                            .onGloballyPositioned { onPlayerContainerBoundsChanged?.invoke(it.boundsInRoot()) }
                            .drawWithContent { if (!isMorphOverlayActiveProvider()) drawContent() }
                            .shadow(if (ObsidianChrome.lightMode) 6.dp else 10.dp, playerShape, spotColor = Color.Black.copy(alpha = if (ObsidianChrome.lightMode) 0.15f else 0.34f))
                            .obsidianMinimalGlassEffect(
                                hazeState = hazeState, shape = playerShape, useDetailTint = true,
                                blurEnabledProvider = { !isMorphOverlayActiveProvider() && expansionProgressProvider() < 0.01f }
                            )
                    ) {
                        UnifiedPlayerContent(
                            playbackStateProvider = playbackStateProvider,
                            currentPositionFlow = currentPositionFlow,
                            isLoading = isLoadingTrack,
                            onPlayPause = onPlayPause,
                            onNext = onNext,
                            onPrevious = onPrevious,
                            onExpandFull = onExpandPlayer,
                            onStartDrag = onStartDragPlayer,
                            onDrag = onDragPlayer,
                            onReleaseDrag = onReleaseDragPlayer,
                            isArtworkTransitioning = isArtworkTransitioning,
                            onArtworkBoundsChanged = onArtworkBoundsChanged,
                            artworkAlphaProvider = artworkAlphaProvider,
                            sharedSketchSession = sharedSketchSession,
                            isSketchTransitionEnabled = isSketchTransitionEnabled,
                            trackTransitionStyle = trackTransitionStyle,
                            compactAnimation = compactAnimation,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExpandedTabsContent(
    items: List<BottomNavItem>,
    currentRoute: String,
    hasTrack: Boolean,
    currentWidth: androidx.compose.ui.unit.Dp,
    compactProgress: Float = if (hasTrack) 1f else 0f,
    interactionEnabledProvider: () -> Boolean = { true },
    onItemClick: (String) -> Unit
) {
    val effectiveRoute = when {
        currentRoute.startsWith("category/") -> "search"
        currentRoute == "liked_songs" -> "library"
        currentRoute.startsWith("playlist/") -> "library"
        else -> currentRoute
    }
    val selectedIndex = items.indexOfFirst { it.route == effectiveRoute }.coerceAtLeast(0)
    val density = LocalDensity.current
    val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    val isRtl = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl
    val dirSign = if (isRtl) -1f else 1f
    val selectionFeedback = rememberSelectionFeedback(custom = true)
    val coroutineScope = rememberCoroutineScope()

    val motion = remember { LiquidPillMotion(coroutineScope, selectedIndex) }
    var isDragging by remember { mutableStateOf(false) }

    LaunchedEffect(selectedIndex) {
        if (!isDragging && motion.index != selectedIndex) {
            motion.animateTo(selectedIndex)
        }
    }

    val itemCount = items.size.coerceAtLeast(1)
    val animatedIndex = motion.position
    val labelExpandFactor = (1f - compactProgress * 1.6f).coerceIn(0f, 1f)

    Box(
        modifier = Modifier
            .fillMaxHeight()
            .requiredWidth(currentWidth)
            .padding(horizontal = 4.dp, vertical = 4.dp)
            .pointerInput(itemCount, selectedIndex, isRtl) {
                val velocityTracker = VelocityTracker()
                val touchSlop = viewConfiguration.touchSlop
                val maxIndex = (itemCount - 1).toFloat()

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!interactionEnabledProvider()) return@awaitEachGesture
                    val totalWidthPx = size.width.toFloat()
                    val tabWidthPx = (totalWidthPx / itemCount).coerceAtLeast(1f)
                    motion.stepDp = with(density) { tabWidthPx.toDp().value }
                    velocityTracker.resetTracking()
                    velocityTracker.addPosition(down.uptimeMillis, down.position)

                    val downX = down.position.x
                    val startIndex = motion.position
                    var hasDragged = false

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break

                            if (!change.pressed) {
                                if (!hasDragged) {
                                    val xFromStart = if (isRtl) totalWidthPx - change.position.x else change.position.x
                                    val tapIndex = ((xFromStart / tabWidthPx).toInt()).coerceIn(0, itemCount - 1)
                                    if (tapIndex != selectedIndex) {
                                        selectionFeedback()
                                        onItemClick(items[tapIndex].route)
                                    }
                                    motion.animateTo(tapIndex)
                                } else {
                                    isDragging = false
                                    val velocityX = dirSign * velocityTracker.calculateVelocity().x
                                    val curPos = motion.position
                                    val targetIndex = when {
                                        velocityX > 600f -> (curPos.toInt() + 1).coerceIn(0, itemCount - 1)
                                        velocityX < -600f -> curPos.toInt().coerceIn(0, itemCount - 1)
                                        else -> curPos.roundToInt().coerceIn(0, itemCount - 1)
                                    }

                                    if (targetIndex != selectedIndex) {
                                        selectionFeedback()
                                        onItemClick(items[targetIndex].route)
                                    }
                                    motion.release(targetIndex, initialVelocityTabsPerSec = velocityX / tabWidthPx)
                                }
                                break
                            } else {
                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                val totalDeltaX = dirSign * (change.position.x - downX)

                                if (!hasDragged) {
                                    if (totalDeltaX.absoluteValue > touchSlop) {
                                        hasDragged = true
                                        isDragging = true
                                        motion.startDrag()
                                        change.consume()
                                    }
                                } else {
                                    change.consume()
                                    val deltaIndex = totalDeltaX / tabWidthPx
                                    val rawIndex = startIndex + deltaIndex
                                    val clampedIndex = when {
                                        rawIndex < 0f -> (rawIndex * 0.25f).coerceAtLeast(-0.35f)
                                        rawIndex > maxIndex -> maxIndex + ((rawIndex - maxIndex) * 0.25f).coerceAtMost(0.35f)
                                        else -> rawIndex
                                    }
                                    motion.dragTo(clampedIndex)

                                }
                            }
                        }
                    } finally {
                        if (isDragging) {
                            isDragging = false
                            // Cancelled pointer gestures return to the selected tab silently.
                            motion.release(selectedIndex)
                        }
                    }
                }
            },
        contentAlignment = Alignment.CenterStart
    ) {
        LiquidSelectionPill(
            motion = motion,
            itemCount = itemCount
        )

        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically
        ) {
            items.forEachIndexed { index, item ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clipToBounds()
                        .semantics {
                            contentDescription = item.title
                            role = Role.Tab
                            selected = index == selectedIndex
                            onClick {
                                if (index != selectedIndex && interactionEnabledProvider()) {
                                    selectionFeedback()
                                    onItemClick(item.route)
                                    motion.animateTo(index)
                                }
                                true
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.graphicsLayer {
                            val dist = Math.abs(animatedIndex - index)
                            val progress = (1f - dist).coerceIn(0f, 1f)
                            val finalProgress = progress * labelExpandFactor

                            val iconSizePx = 24.dp.toPx()
                            val spacingPx = 6.dp.toPx()
                            val textWidth = (size.width - iconSizePx - spacingPx).coerceAtLeast(0f)

                            translationX = dirSign * (textWidth + spacingPx) / 2f * (1f - finalProgress)
                        }
                    ) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .graphicsLayer {
                                    val dist = Math.abs(animatedIndex - index)
                                    val progress = (1f - dist).coerceIn(0f, 1f)
                                    scaleX = 1.0f + 0.1f * progress
                                    scaleY = scaleX
                                }
                        ) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = null,
                                tint = ObsidianChrome.unselectedDock,
                                modifier = Modifier.fillMaxSize()
                            )
                            Icon(
                                imageVector = item.icon,
                                contentDescription = null,
                                tint = ObsidianChrome.selectedDock,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        val dist = Math.abs(animatedIndex - index)
                                        val progress = (1f - dist).coerceIn(0f, 1f)
                                        alpha = progress
                                    }
                            )
                        }

                        Spacer(modifier = Modifier.width(6.dp))

                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold),
                            color = ObsidianChrome.selectedDock,
                            maxLines = 1,
                            modifier = Modifier.graphicsLayer {
                                val dist = Math.abs(animatedIndex - index)
                                val progress = (1f - dist).coerceIn(0f, 1f)
                                val finalProgress = progress * labelExpandFactor

                                val sharpAlpha = (finalProgress - 0.4f).coerceAtLeast(0f) * (1f / 0.6f)
                                alpha = sharpAlpha
                                scaleX = 0.85f + 0.15f * finalProgress
                                scaleY = scaleX
                                transformOrigin = TransformOrigin(if (isRtl) 1f else 0f, 0.5f)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TabsCircleContent(
    items: List<BottomNavItem>,
    currentRoute: String,
    onClick: () -> Unit
) {
    val activeItem = items.firstOrNull { it.route == currentRoute } ?: items.first()
    val otherItems = items.filter { it.route != currentRoute }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        otherItems.forEachIndexed { index, item ->
            val offsetDp = ((index - 0.5f) * 6).dp
            Icon(
                imageVector = item.icon,
                contentDescription = null,
                tint = ObsidianChrome.neutral(Color(0xFF7A7A82), Color(0xFF68635C)).copy(alpha = 0.42f),
                modifier = Modifier.size(16.dp).offset(x = offsetDp, y = offsetDp)
            )
        }
        Icon(
            imageVector = activeItem.icon,
            contentDescription = activeItem.title,
            tint = ObsidianChrome.selectedDock,
            modifier = Modifier.size(24.dp)
        )
    }
}

internal const val MINI_PLAYER_RING_STEPS = 240

internal fun quantizeMiniPlayerRingStep(
    positionMs: Long,
    durationMs: Long,
    steps: Int = MINI_PLAYER_RING_STEPS
): Int {
    if (durationMs <= 0L || positionMs <= 0L || steps <= 0) return 0
    return ((positionMs.coerceAtMost(durationMs) * steps) / durationMs).toInt().coerceIn(0, steps)
}

@Composable
private fun MiniPlayerProgressRing(
    currentPositionFlow: StateFlow<Long>,
    durationProvider: () -> Long,
    primaryColor: Color,
    circleCanvasAlpha: Float,
    modifier: Modifier = Modifier
) {
    if (circleCanvasAlpha <= 0f) return
    val currentDurationProvider by rememberUpdatedState(durationProvider)
    val lifecycleOwner = LocalLifecycleOwner.current
    var ringStep by remember(currentPositionFlow) {
        mutableIntStateOf(quantizeMiniPlayerRingStep(currentPositionFlow.value, currentDurationProvider()))
    }
    LaunchedEffect(currentPositionFlow, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            currentPositionFlow.collect { positionMs ->
                val nextStep = quantizeMiniPlayerRingStep(positionMs, currentDurationProvider())
                if (nextStep != ringStep) {
                    ringStep = nextStep
                }
            }
        }
    }

    Canvas(
        modifier = modifier
            .size(58.dp)
            .padding(3.dp)
            .graphicsLayer { alpha = circleCanvasAlpha }
    ) {
        val progressFraction = ringStep.toFloat() / MINI_PLAYER_RING_STEPS
        val strokeWidth = 3.dp.toPx()
        drawCircle(color = Color.White.copy(alpha = 0.16f), style = Stroke(width = strokeWidth))
        if (progressFraction > 0f) {
            drawArc(
                color = primaryColor,
                startAngle = -90f,
                sweepAngle = 360f * progressFraction,
                useCenter = false,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
        }
    }
}

@Composable
private fun UnifiedPlayerContent(
    playbackStateProvider: () -> PlaybackState,
    currentPositionFlow: StateFlow<Long>,
    isLoading: Boolean,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onExpandFull: () -> Unit,
    onStartDrag: ((Float, Boolean) -> Unit)? = null,
    onDrag: ((Float) -> Unit)? = null,
    onReleaseDrag: ((Float) -> Unit)? = null,
    isArtworkTransitioning: Boolean = false,
    onArtworkBoundsChanged: ((Rect) -> Unit)? = null,
    artworkAlphaProvider: (() -> Float)? = null,
    sharedSketchSession: SketchTransitionSession? = null,
    isSketchTransitionEnabled: Boolean = true,
    trackTransitionStyle: com.varun.obsidian.core.data.local.TrackTransitionStyle,
    compactAnimation: Float,
) {
    val playbackState = playbackStateProvider()
    val artworkUri = playbackState.nowPlaying.artworkUri
    val title = playbackState.nowPlaying.title ?: "Now Playing"
    val artist = playbackState.nowPlaying.artist.orEmpty()
    val effectiveTrackKey = sharedSketchSession?.stagedTrackKey?.takeIf { it.isNotBlank() }
        ?: (playbackState.nowPlaying.mediaId ?: artworkUri ?: title)
    val effectiveArtworkUri = sharedSketchSession?.stagedArtworkUri?.takeIf { it.isNotBlank() } ?: artworkUri
    val effectiveTitle = sharedSketchSession?.stagedTitle?.takeIf { it.isNotBlank() } ?: title
    val currentStartDrag by rememberUpdatedState(onStartDrag)
    val currentDrag by rememberUpdatedState(onDrag)
    val currentReleaseDrag by rememberUpdatedState(onReleaseDrag)
    val artShape = RoundedCornerShape((8f + 12f * compactAnimation).dp)
    val compactGesture by rememberUpdatedState(compactAnimation > 0.65f)
    val controlsAlpha = (1f - compactAnimation * 1.9f).coerceIn(0f, 1f)
    val trackInk = MaterialTheme.obsidian.accentPrimary

    Box(
        modifier = Modifier.fillMaxSize().pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                var dragging = false
                val velocity = VelocityTracker()
                velocity.addPosition(down.uptimeMillis, down.position)
                var originY = down.position.y
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed && !dragging) break
                        if (!change.pressed) {
                            if (dragging) {
                                dragging = false
                                currentReleaseDrag?.invoke(velocity.calculateVelocity().y)
                            }
                            break
                        }
                        velocity.addPosition(change.uptimeMillis, change.position)
                        val delta = change.position - down.position
                        if (!dragging && delta.y < -viewConfiguration.touchSlop && -delta.y > kotlin.math.abs(delta.x)) {
                            dragging = true
                            originY = change.position.y
                            change.consume()
                            currentStartDrag?.invoke(0f, compactGesture)
                        } else if (dragging) {
                            change.consume()
                            currentDrag?.invoke(change.position.y - originY)
                        }
                    }
                } finally {
                    if (dragging) currentReleaseDrag?.invoke(velocity.calculateVelocity().y)
                }
            }
        }
    ) {
        MiniPlayerProgressRing(
            currentPositionFlow = currentPositionFlow,
            durationProvider = { playbackState.duration },
            primaryColor = ObsidianChrome.selectedDock,
            circleCanvasAlpha = ((compactAnimation - 0.55f) / 0.45f).coerceIn(0f, 1f),
            modifier = Modifier.align(Alignment.CenterStart)
        )
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = (8f + compactAnimation).dp)
                        .size(ObsidianLayout.playerArt)
                        .onGloballyPositioned { coords ->
                            if (!isArtworkTransitioning) onArtworkBoundsChanged?.invoke(coords.boundsInRoot())
                        }
                        .graphicsLayer { alpha = artworkAlphaProvider?.invoke() ?: if (isArtworkTransitioning) 0f else 1f }
                        .clip(artShape)
                        .background(MaterialTheme.obsidian.bgSurfaceElevated),
                    contentAlignment = Alignment.Center
                ) {
                    SketchArtworkTransition(
                        trackKey = effectiveTrackKey,
                        artworkUri = effectiveArtworkUri,
                        contentDescription = effectiveTitle,
                        transitionDirection = playbackState.transitionDirection,
                        transitionNonce = playbackState.transitionNonce,
                        shape = artShape,
                        modifier = Modifier.fillMaxSize(),
                        isSketchEnabled = isSketchTransitionEnabled,
                        transitionStyle = trackTransitionStyle,
                        targetPx = 512,
                        externalSession = sharedSketchSession,
                        fallbackContent = {
                            ProgressiveArtworkCard(
                                artworkUri = effectiveArtworkUri,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                shape = artShape,
                                targetPx = 512,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    )
                    if (isLoading) {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                    }
                }
        if (controlsAlpha > 0.01f) {
            Row(
                Modifier.fillMaxSize().padding(start = 56.dp, end = ObsidianLayout.gutter),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    Modifier.weight(1f).fillMaxHeight().clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button, onClickLabel = "Open full player", onClick = onExpandFull
                    ).wrapContentHeight(Alignment.CenterVertically).alpha(controlsAlpha)
                ) {
                    Text(effectiveTitle, color = MaterialTheme.obsidian.textPrimary,
                        style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (artist.isNotBlank()) Text(artist, color = MaterialTheme.obsidian.textSecondary,
                        style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ObsidianSkipButton(
                            isNext = false, onClick = onPrevious, iconSize = 24.dp, tint = ObsidianChrome.selectedDock,
                            modifier = Modifier.size(ObsidianLayout.touch).alpha(controlsAlpha)
                        )
                        PlayPauseButton(
                            isPlaying = playbackState.isPlaying, isBuffering = playbackState.isBuffering,
                            iconSize = 24.dp, tint = ObsidianChrome.onPrimaryButton,
                            circleBackgroundColor = ObsidianChrome.primaryButton, pressable = true,
                            onClick = onPlayPause, modifier = Modifier.size(ObsidianLayout.touch).alpha(controlsAlpha)
                        )
                        ObsidianSkipButton(
                            isNext = true, onClick = onNext, iconSize = 24.dp, tint = ObsidianChrome.selectedDock,
                            modifier = Modifier.size(ObsidianLayout.touch).alpha(controlsAlpha)
                        )
                    }
                }
            }
            MiniDeckProgress(
                currentPositionFlow = currentPositionFlow, duration = playbackState.duration, ink = trackInk,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .padding(horizontal = ObsidianLayout.pill).height(ObsidianLayout.playerProgress).alpha(controlsAlpha)
            )
        }
        Box(
            modifier = (if (controlsAlpha > 0.01f) Modifier.align(Alignment.CenterStart).width(56.dp) else Modifier.fillMaxWidth())
                .fillMaxHeight().clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button, onClickLabel = "Open full player", onClick = onExpandFull
                )
        )
    }
}

@Composable
private fun MiniDeckProgress(currentPositionFlow: StateFlow<Long>, duration: Long, ink: Color, modifier: Modifier) {
    val position = currentPositionFlow.collectAsStateWithLifecycle()
    Canvas(modifier) {
        val fraction = if (duration > 0L) (position.value.toDouble() / duration).coerceIn(0.0, 1.0).toFloat() else 0f
        drawRect(ink.copy(alpha = 0.18f))
        if (fraction > 0f) drawRect(ink, size = size.copy(width = size.width * fraction))
    }
}

private enum class ClassicDockState {
    NO_TRACK, SECONDARY_SCREEN, TABS_EXPANDED, PLAYER_EXPANDED
}

/**
 * High-End Dual Morphing Navigation & Player Bar (docked bar + morph handoff hooks).
 */
@Composable
private fun ClassicBottomDock(
    items: List<BottomNavItem>,
    currentRoute: String,
    isHistoryDrawerOpen: Boolean,
    playbackStateProvider: () -> PlaybackState,
    currentPositionFlow: StateFlow<Long>,
    hasTrack: Boolean,
    isLoadingTrack: Boolean,
    hazeState: HazeState,
    onCloseDrawer: () -> Unit,
    onItemClick: (String) -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onExpandPlayer: () -> Unit,
    onStartDragPlayer: ((initialDeltaY: Float, isCircleEntry: Boolean) -> Unit)? = null,
    onDragPlayer: ((Float) -> Unit)? = null,
    onReleaseDragPlayer: ((Float) -> Unit)? = null,
    isArtworkTransitioning: Boolean = false,
    onArtworkBoundsChanged: ((Rect) -> Unit)? = null,
    onPlayerContainerBoundsChanged: ((Rect) -> Unit)? = null,
    isMorphOverlayActiveProvider: () -> Boolean = { false },
    expansionProgressProvider: () -> Float = { 0f },
    isMusicExpanded: Boolean = false,
    onMusicExpandedChange: (Boolean) -> Unit = {},
    artworkAlphaProvider: (() -> Float)? = null,
    sharedSketchSession: SketchTransitionSession? = null,
    isSketchTransitionEnabled: Boolean = true,
    trackTransitionStyle: com.varun.obsidian.core.data.local.TrackTransitionStyle = if (isSketchTransitionEnabled) com.varun.obsidian.core.data.local.TrackTransitionStyle.SKETCH else com.varun.obsidian.core.data.local.TrackTransitionStyle.CLASSIC,
    modifier: Modifier = Modifier
) {

    val isLandscape = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .landscapeSafeHorizontalPadding()
            .padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
        contentAlignment = Alignment.BottomCenter
    ) {
        // ── Main Dual Morphing Container ──
        AnimatedVisibility(
            visible = !isHistoryDrawerOpen,
            enter = slideInVertically(
                initialOffsetY = { it },
                animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
            ) + fadeIn(tween(250)),
            exit = slideOutVertically(
                targetOffsetY = { it },
                animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
            ) + fadeOut(tween(200)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.BottomCenter
            ) {
            BoxWithConstraints(
                modifier = if (isLandscape) Modifier.widthIn(max = 580.dp).fillMaxWidth() else Modifier.fillMaxWidth()
            ) {
                val totalWidth = maxWidth
                val spacing = 10.dp
                val circleSize = 58.dp
                val expandedWidth = (totalWidth - spacing - circleSize).coerceAtLeast(circleSize)

                val isSecondaryScreen = (currentRoute.startsWith("category/") ||
                                         currentRoute == "liked_songs" ||
                                         currentRoute == "history" ||
                                         currentRoute.startsWith("playlist/") ||
                                         currentRoute.startsWith("album/") ||
                                         currentRoute.startsWith("artist/") ||
                                         currentRoute.startsWith("remote_playlist/")) && hasTrack

                val currentState = when {
                    !hasTrack -> ClassicDockState.NO_TRACK
                    isSecondaryScreen -> ClassicDockState.SECONDARY_SCREEN
                    isMusicExpanded -> ClassicDockState.PLAYER_EXPANDED
                    else -> ClassicDockState.TABS_EXPANDED
                }

                val transition = updateTransition(targetState = currentState, label = "NavBarTransition")

                val springSpecDp = spring<androidx.compose.ui.unit.Dp>(dampingRatio = 0.75f, stiffness = 200f)
                val springSpecFloat = spring<Float>(dampingRatio = 0.75f, stiffness = 200f)

                val currentSpacing by transition.animateDp(transitionSpec = { springSpecDp }, label = "spacing") { state ->
                    if (state == ClassicDockState.SECONDARY_SCREEN || state == ClassicDockState.NO_TRACK) 0.dp else spacing
                }

                val tabsWidth by transition.animateDp(transitionSpec = { springSpecDp }, label = "tabs_width") { state ->
                    when (state) {
                        ClassicDockState.NO_TRACK -> totalWidth
                        ClassicDockState.SECONDARY_SCREEN -> 0.dp
                        ClassicDockState.TABS_EXPANDED -> expandedWidth
                        ClassicDockState.PLAYER_EXPANDED -> circleSize
                    }
                }

                val playerWidth by transition.animateDp(transitionSpec = { springSpecDp }, label = "player_width") { state ->
                    when (state) {
                        ClassicDockState.NO_TRACK -> 0.dp
                        ClassicDockState.SECONDARY_SCREEN -> totalWidth
                        ClassicDockState.TABS_EXPANDED -> circleSize
                        ClassicDockState.PLAYER_EXPANDED -> expandedWidth
                    }
                }

                val tabsExpandedAlpha by transition.animateFloat(transitionSpec = { springSpecFloat }, label = "tabs_expanded_alpha") { state ->
                    if (state == ClassicDockState.NO_TRACK || state == ClassicDockState.TABS_EXPANDED) 1f else 0f
                }

                val tabsCircleAlpha by transition.animateFloat(transitionSpec = { springSpecFloat }, label = "tabs_circle_alpha") { state ->
                    if (state == ClassicDockState.PLAYER_EXPANDED) 1f else 0f
                }

                val playerProgress by transition.animateFloat(transitionSpec = { springSpecFloat }, label = "player_progress") { state ->
                    if (state == ClassicDockState.SECONDARY_SCREEN || state == ClassicDockState.PLAYER_EXPANDED) 1f else 0f
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(currentSpacing),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // ── TABS PILL/CIRCLE BOUNDARY ──
                    if (tabsWidth > 0.dp) {
                        Box(
                            modifier = Modifier
                                .graphicsLayer {
                                    // Slide Tabs smoothly below the viewport at alpha = 1f rather than fading alpha on a Haze node,
                                    // preventing RenderEffect blur flicker on Tabs Circle/Pill during player morph.
                                    val p = expansionProgressProvider()
                                    val slideOut = androidx.compose.animation.core.FastOutSlowInEasing.transform(
                                        ((p / 0.26f).coerceIn(0f, 1f))
                                    )
                                    translationY = 92.dp.toPx() * slideOut
                                }
                                .width(tabsWidth)
                                .height(58.dp)
                                .drawWithContent {
                                    if (expansionProgressProvider() < 0.26f) {
                                        drawContent()
                                    }
                                }
                                .shadow(
                                    if (ObsidianChrome.lightMode) 6.dp else 18.dp,
                                    CircleShape,
                                    spotColor = Color.Black.copy(alpha = if (ObsidianChrome.lightMode) 0.13f else 0.5f),
                                )
                                .then(
                                    if (isMorphOverlayActiveProvider() && ObsidianChrome.lightMode) {
                                        val isLight = ObsidianChrome.lightMode
                                        val detailTint = com.varun.obsidian.theme.LocalMiniPlayerDetailTint.current
                                        Modifier
                                            .clip(CircleShape)
                                            .background(ObsidianChrome.exactPillSurfaceColor(isLight, detailTint), CircleShape)
                                            .border(0.75.dp, ObsidianChrome.exactPillBorderBrush(isLight), CircleShape)
                                    } else {
                                        Modifier.obsidianMinimalGlassEffect(hazeState, CircleShape, useDetailTint = true)
                                    }
                                )
                        ) {
                            if (tabsExpandedAlpha > 0f) {
                                Box(modifier = Modifier.fillMaxSize().alpha(tabsExpandedAlpha)) {
                                    ExpandedTabsContent(
                                        items = items,
                                        currentRoute = currentRoute,
                                        hasTrack = hasTrack,
                                        currentWidth = androidx.compose.ui.unit.Dp(tabsWidth.value.coerceAtLeast(expandedWidth.value)),
                                        interactionEnabledProvider = { expansionProgressProvider() < 0.05f },
                                        onItemClick = onItemClick
                                    )
                                }
                            }
                            if (tabsCircleAlpha > 0f) {
                                Box(modifier = Modifier.fillMaxSize().alpha(tabsCircleAlpha)) {
                                    TabsCircleContent(
                                        items = items,
                                        currentRoute = currentRoute,
                                        onClick = {
                                            if (expansionProgressProvider() < 0.05f) {
                                                onMusicExpandedChange(false)
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // ── PLAYER PILL/CIRCLE BOUNDARY ──────────────────────────────────────
                    if (playerWidth > 0.dp) {
                        Box(
                            modifier = Modifier
                                .width(playerWidth)
                                .height(58.dp)
                                .onGloballyPositioned { coords ->
                                    onPlayerContainerBoundsChanged?.invoke(coords.boundsInRoot())
                                }
                                .drawWithContent {
                                    // Skip all docked shadow/glass/content draw passes while UnifiedPlayerOverlay owns the morph.
                                    if (!isMorphOverlayActiveProvider()) {
                                        drawContent()
                                    }
                                }
                                .shadow(
                                    if (ObsidianChrome.lightMode) 6.dp else 18.dp,
                                    CircleShape,
                                    spotColor = Color.Black.copy(alpha = if (ObsidianChrome.lightMode) 0.15f else 0.45f),
                                )
                                .obsidianMinimalGlassEffect(
                                    hazeState = hazeState,
                                    shape = CircleShape,
                                    useDetailTint = true,
                                    blurEnabledProvider = { !isMorphOverlayActiveProvider() && expansionProgressProvider() < 0.01f }
                                )
                        ) {
                            Box(modifier = Modifier.fillMaxSize()) {
                                ClassicPlayerContent(
                                    playbackStateProvider = playbackStateProvider,
                                    currentPositionFlow = currentPositionFlow,
                                    hasTrack = hasTrack,
                                    isLoading = isLoadingTrack,
                                    progress = playerProgress,
                                    onPlayPause = onPlayPause,
                                    onNext = onNext,
                                    onPrevious = onPrevious,
                                    onExpandFull = onExpandPlayer,
                                    onCircleClick = { onMusicExpandedChange(true) },
                                    onStartDrag = onStartDragPlayer,
                                    onDrag = onDragPlayer,
                                    onReleaseDrag = onReleaseDragPlayer,
                                    isArtworkTransitioning = isArtworkTransitioning,
                                    onArtworkBoundsChanged = onArtworkBoundsChanged,
                                    artworkAlphaProvider = artworkAlphaProvider,
                                    sharedSketchSession = sharedSketchSession,
                                    isSketchTransitionEnabled = isSketchTransitionEnabled,
                                    trackTransitionStyle = trackTransitionStyle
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


@Composable
private fun ClassicPlayerContent(
    playbackStateProvider: () -> PlaybackState,
    currentPositionFlow: StateFlow<Long>,
    hasTrack: Boolean,
    isLoading: Boolean,
    progress: Float,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onExpandFull: () -> Unit,
    onCircleClick: () -> Unit,
    onStartDrag: ((Float, Boolean) -> Unit)? = null,
    onDrag: ((Float) -> Unit)? = null,
    onReleaseDrag: ((Float) -> Unit)? = null,
    isArtworkTransitioning: Boolean = false,
    onArtworkBoundsChanged: ((Rect) -> Unit)? = null,
    artworkAlphaProvider: (() -> Float)? = null,
    sharedSketchSession: SketchTransitionSession? = null,
    isSketchTransitionEnabled: Boolean = true,
    trackTransitionStyle: com.varun.obsidian.core.data.local.TrackTransitionStyle = if (isSketchTransitionEnabled) com.varun.obsidian.core.data.local.TrackTransitionStyle.SKETCH else com.varun.obsidian.core.data.local.TrackTransitionStyle.CLASSIC
) {
    val playbackState = playbackStateProvider()
    val artworkUri = playbackState.nowPlaying.artworkUri
    val title = playbackState.nowPlaying.title ?: "Now Playing"
    val effectiveTrackKey = sharedSketchSession?.stagedTrackKey?.takeIf { it.isNotBlank() }
        ?: (playbackState.nowPlaying.mediaId ?: artworkUri ?: title)
    val effectiveArtworkUri = sharedSketchSession?.stagedArtworkUri?.takeIf { !it.isNullOrBlank() } ?: artworkUri
    val effectiveTitle = sharedSketchSession?.stagedTitle?.takeIf { it.isNotBlank() } ?: title
    val primaryColor = MaterialTheme.colorScheme.primary

    val currentProgress by rememberUpdatedState(progress)
    val currentExpand by rememberUpdatedState(onExpandFull)
    val currentCircle by rememberUpdatedState(onCircleClick)
    val currentStartDrag by rememberUpdatedState(onStartDrag)
    val currentDrag by rememberUpdatedState(onDrag)
    val currentRelease by rememberUpdatedState(onReleaseDrag)
    val contentAlpha = (progress * 3f - 1f).coerceIn(0f, 1f)
    val circleCanvasAlpha = (1f - (progress * 4f)).coerceIn(0f, 1f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var isDragging = false
                    val velocityTracker = VelocityTracker()
                    velocityTracker.resetTracking()
                    velocityTracker.addPosition(down.uptimeMillis, down.position)
                    val touchSlop = viewConfiguration.touchSlop
                    var dragOriginY = down.position.y

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break

                            if (!change.pressed) {
                                if (isDragging) {
                                    isDragging = false
                                    val velocity = velocityTracker.calculateVelocity().y
                                    currentRelease?.invoke(velocity)
                                } else if (!change.isConsumed) {
                                    if (currentProgress < 0.5f) {
                                        currentCircle()
                                    } else {
                                        currentExpand()
                                    }
                                }
                                break
                            }

                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            val rawDeltaY = change.position.y - down.position.y

                            if (!isDragging) {
                                if (rawDeltaY < -touchSlop) {
                                    isDragging = true
                                    dragOriginY = change.position.y
                                    change.consume()
                                    currentStartDrag?.invoke(0f, currentProgress < 0.5f)
                                }
                            } else {
                                change.consume()
                                currentDrag?.invoke(change.position.y - dragOriginY)
                            }
                        }
                    } finally {
                        if (isDragging) {
                            isDragging = false
                            val velocity = velocityTracker.calculateVelocity().y
                            currentRelease?.invoke(velocity)
                        }
                    }
                }
            }
    ) {
        // 2. Circular Progress Ring (Isolated recomposition on position ticks)
        MiniPlayerProgressRing(
            currentPositionFlow = currentPositionFlow,
            durationProvider = { playbackState.duration },
            primaryColor = ObsidianChrome.selectedDock,
            circleCanvasAlpha = circleCanvasAlpha,
            modifier = Modifier.align(Alignment.CenterStart)
        )

        // 3. Single Shared Album Art
        val artOffset = 7.dp - (1.dp * progress)
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset(x = artOffset)
                .size(44.dp)
                .onGloballyPositioned { coords ->
                    if (!isArtworkTransitioning) {
                        onArtworkBoundsChanged?.invoke(coords.boundsInRoot())
                    }
                }
                .graphicsLayer {
                    alpha = artworkAlphaProvider?.invoke() ?: if (isArtworkTransitioning) 0f else 1f
                }
                .clip(CircleShape)
                .background(Color(0xFF141418)),
            contentAlignment = Alignment.Center
        ) {
            SketchArtworkTransition(
                trackKey = effectiveTrackKey,
                artworkUri = effectiveArtworkUri,
                contentDescription = effectiveTitle,
                transitionDirection = playbackState.transitionDirection,
                transitionNonce = playbackState.transitionNonce,
                shape = CircleShape,
                modifier = Modifier.fillMaxSize(),
                isSketchEnabled = isSketchTransitionEnabled,
                transitionStyle = trackTransitionStyle,
                targetPx = 512,
                externalSession = sharedSketchSession,
                fallbackContent = {
                    ProgressiveArtworkCard(
                        artworkUri = effectiveArtworkUri,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        shape = CircleShape,
                        targetPx = 512,
                        modifier = Modifier.fillMaxSize().clip(CircleShape)
                    )
                }
            )
            if (isLoading) {
                CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
            }
        }

        // 4. Title and Controls
        if (contentAlpha > 0f) {
            val titleOffset = 58.dp + (10.dp * (1f - progress))
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = titleOffset)
                    .alpha(contentAlpha),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = effectiveTitle,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold, fontSize = 14.sp),
                    color = ObsidianChrome.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                Row(
                    modifier = Modifier.padding(start = 8.dp, end = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PlayPauseButton(
                        isPlaying = playbackState.isPlaying,
                        isBuffering = playbackState.isBuffering,
                        iconSize = 22.dp,
                        tint = ObsidianChrome.onPrimaryButton,
                        circleBackgroundColor = ObsidianChrome.primaryButton,
                        pressable = true,
                        onClick = onPlayPause,
                        modifier = Modifier.size(40.dp)
                    )

                    ObsidianSkipButton(
                        isNext = true,
                        onClick = onNext,
                        iconSize = 24.dp,
                        tint = ObsidianChrome.selectedDock,
                        modifier = Modifier.size(40.dp)
                    )
                }
            }
        }
    }
}
