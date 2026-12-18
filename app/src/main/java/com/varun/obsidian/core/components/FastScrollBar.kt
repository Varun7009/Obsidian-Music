package com.varun.obsidian.core.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Right-edge fast-scroll bar for LazyColumn lists.
 *
 * Interaction model (single source of truth = pointer's Y relative to track bounds):
 *  - Tap anywhere on the track -> smooth jump to the proportional position.
 *  - Drag anywhere on the track -> the list maps directly to the pointer's track fraction;
 *    thumb dynamically expands to 8dp for tactile feedback with subtle haptic ticks.
 *  - Auto-hides after 1.4s of idle time when scrolling stops, fading smoothly in/out.
 *  - Accurately accounts for non-track headers via [headerCount].
 */
@Composable
fun FastScrollBar(
    listState: LazyListState,
    itemCount: Int,
    modifier: Modifier = Modifier,
    headerCount: Int = 0,
    trackColor: Color = Color.White.copy(alpha = 0.08f),
    thumbColor: Color = Color.White.copy(alpha = 0.40f),
    thumbDragColor: Color = Color.White.copy(alpha = 0.85f)
) {
    if (itemCount <= 0) return
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current

    var trackHeightPx by remember { mutableFloatStateOf(1f) }
    var isDragging by remember { mutableStateOf(false) }
    var lastBucket by remember { mutableIntStateOf(-1) }
    // Fraction of the track the pointer occupies during active drag/tap.
    var dragFraction by remember { mutableFloatStateOf(0f) }

    val canScroll = listState.canScrollForward || listState.canScrollBackward
    val layout = listState.layoutInfo
    val totalItemsWithHeaders = itemCount + headerCount
    val viewportShare = if (totalItemsWithHeaders > 0 && layout.visibleItemsInfo.isNotEmpty()) {
        (layout.visibleItemsInfo.size.toFloat() / totalItemsWithHeaders).coerceIn(0.04f, 1f)
    } else 1f

    // Ensure thumb is never too small to see or grab (minimum 44dp, max 80% track height)
    val minThumbHeightPx = with(density) { 44.dp.toPx() }
    val maxThumbHeightPx = trackHeightPx * 0.80f
    val rawThumbHeight = trackHeightPx * viewportShare
    val thumbHeightPx = rawThumbHeight.coerceIn(
        minThumbHeightPx.coerceAtMost(trackHeightPx),
        maxThumbHeightPx.coerceAtLeast(minThumbHeightPx.coerceAtMost(trackHeightPx))
    )
    val scrollRangePx = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)

    /** Map a track fraction -> the item to scroll to. */
    fun scrollToFraction(fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f)
        val targetIndex = if (clamped <= 0.015f) {
            0 // Scroll all the way to top of list (hero header)
        } else {
            val mappedIndex = (clamped * (itemCount - 1)).roundToInt().coerceIn(0, itemCount - 1)
            headerCount + mappedIndex
        }
        scope.launch { listState.scrollToItem(index = targetIndex) }
        if (targetIndex != lastBucket) {
            lastBucket = targetIndex
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    // List scroll position -> thumb offset (thumb follows list when not dragging)
    val scrollFraction = if (canScroll && layout.visibleItemsInfo.isNotEmpty()) {
        val first = layout.visibleItemsInfo.first()
        if (first.index < headerCount) {
            val headerOffset = (first.index * first.size + listState.firstVisibleItemScrollOffset).toFloat()
            val totalHeaderPx = (headerCount * first.size).coerceAtLeast(1)
            (headerOffset / totalHeaderPx * (1f / itemCount.coerceAtLeast(1))).coerceIn(0f, 1f)
        } else {
            val effectiveItemIndex = (first.index - headerCount).coerceAtLeast(0)
            val itemOffsetFraction = listState.firstVisibleItemScrollOffset.toFloat() / first.size.coerceAtLeast(1)
            ((effectiveItemIndex + itemOffsetFraction) / (itemCount - 1).coerceAtLeast(1)).coerceIn(0f, 1f)
        }
    } else 0f

    val thumbOffsetY = if (isDragging) {
        (dragFraction * scrollRangePx).coerceIn(0f, scrollRangePx)
    } else {
        (scrollFraction * scrollRangePx).coerceIn(0f, scrollRangePx)
    }

    // Auto-hide when idle
    var isVisibleByScroll by remember { mutableStateOf(false) }
    LaunchedEffect(listState.isScrollInProgress, isDragging) {
        if (listState.isScrollInProgress || isDragging) {
            isVisibleByScroll = true
        } else {
            delay(1400L)
            isVisibleByScroll = false
        }
    }

    val isVisible = canScroll && (isVisibleByScroll || isDragging)

    val thumbWidth by animateDpAsState(
        targetValue = if (isDragging) 8.dp else 4.dp,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMediumLow),
        label = "thumbWidth"
    )
    val animatedThumbColor by animateColorAsState(
        targetValue = if (isDragging) thumbDragColor else thumbColor,
        animationSpec = tween(durationMillis = 200),
        label = "thumbColor"
    )

    AnimatedVisibility(
        visible = isVisible,
        enter = fadeIn(animationSpec = tween(150)),
        exit = fadeOut(animationSpec = tween(400)),
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .width(36.dp)
                .fillMaxHeight()
                .onGloballyPositioned { coords ->
                    trackHeightPx = coords.size.height.toFloat().coerceAtLeast(1f)
                }
                .pointerInput(itemCount, headerCount) {
                    detectTapGestures { offset ->
                        val fraction = (offset.y / size.height.toFloat()).coerceIn(0f, 1f)
                        scrollToFraction(fraction)
                    }
                }
                .pointerInput(itemCount, headerCount) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            isDragging = true
                            dragFraction = (offset.y / size.height.toFloat()).coerceIn(0f, 1f)
                            scrollToFraction(dragFraction)
                        },
                        onDragEnd = { isDragging = false },
                        onDragCancel = { isDragging = false }
                    ) { change, _ ->
                        change.consume()
                        dragFraction = (change.position.y / size.height.toFloat()).coerceIn(0f, 1f)
                        scrollToFraction(dragFraction)
                    }
                }
        ) {
            // Track rail (subtle thin line showing bounds)
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 4.dp)
                    .width(if (isDragging) 4.dp else 2.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(2.dp))
                    .background(trackColor)
            )
            // Thumb — follows list when idle, follows pointer while dragging
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 3.dp)
                    .offset { IntOffset(0, thumbOffsetY.roundToInt()) }
                .width(thumbWidth)
                .height(with(density) { thumbHeightPx.toDp() })
                .clip(RoundedCornerShape(4.dp))
                .background(animatedThumbColor)
        )
    }
}
}
