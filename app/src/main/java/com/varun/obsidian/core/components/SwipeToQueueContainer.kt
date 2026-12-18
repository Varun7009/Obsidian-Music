package com.varun.obsidian.core.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun SwipeToQueueContainer(
    onSwipeToQueue: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    surfaceColor: Color = Color(0xFF000000),
    content: @Composable () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()
    val offsetX = remember { Animatable(0f) }
    val density = LocalDensity.current
    val thresholdPx = with(density) { 72.dp.toPx() }
    val maxDragPx = with(density) { 140.dp.toPx() }
    var triggeredHaptic by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clipToBounds()
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = {
                        triggeredHaptic = false
                    },
                    onDragEnd = {
                        coroutineScope.launch {
                            val currentOffset = offsetX.value
                            if (abs(currentOffset) >= thresholdPx) {
                                onSwipeToQueue()
                            }
                            offsetX.animateTo(
                                targetValue = 0f,
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioMediumBouncy,
                                    stiffness = Spring.StiffnessLow
                                )
                            )
                        }
                    },
                    onDragCancel = {
                        coroutineScope.launch {
                            offsetX.animateTo(
                                targetValue = 0f,
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioMediumBouncy,
                                    stiffness = Spring.StiffnessLow
                                )
                            )
                        }
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        val newOffset = (offsetX.value + dragAmount).coerceIn(-maxDragPx, maxDragPx)
                        coroutineScope.launch {
                            offsetX.snapTo(newOffset)
                        }
                        if (abs(newOffset) >= thresholdPx && !triggeredHaptic) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            triggeredHaptic = true
                        } else if (abs(newOffset) < thresholdPx && triggeredHaptic) {
                            triggeredHaptic = false
                        }
                    }
                )
            }
    ) {
        val currentOffset = offsetX.value
        val isSwiping = abs(currentOffset) > 4f
        val isPastThreshold = abs(currentOffset) >= thresholdPx
        val isLeftToRight = currentOffset > 0

        // Reveal layer behind the card (when swiping past threshold, turns pure White with Black content)
        if (isSwiping) {
            val actionBgColor by animateColorAsState(
                targetValue = if (isPastThreshold) Color.White else Color(0xFF1E1E1E),
                animationSpec = tween(durationMillis = 180),
                label = "swipeActionBg"
            )
            val actionContentColor by animateColorAsState(
                targetValue = if (isPastThreshold) Color.Black else Color.White.copy(alpha = 0.85f),
                animationSpec = tween(durationMillis = 180),
                label = "swipeActionContent"
            )
            val iconScale by animateFloatAsState(
                targetValue = if (isPastThreshold) 1.15f else 0.95f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium
                ),
                label = "swipeIconScale"
            )

            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(actionBgColor),
                contentAlignment = if (isLeftToRight) Alignment.CenterStart else Alignment.CenterEnd
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 22.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (isLeftToRight) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                            contentDescription = "Add to Queue",
                            tint = actionContentColor,
                            modifier = Modifier
                                .size(24.dp)
                                .graphicsLayer(scaleX = iconScale, scaleY = iconScale)
                        )
                        if (isPastThreshold) {
                            Text(
                                text = "Add to Queue",
                                color = actionContentColor,
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                )
                            )
                        }
                    } else {
                        if (isPastThreshold) {
                            Text(
                                text = "Add to Queue",
                                color = actionContentColor,
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                )
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                            contentDescription = "Add to Queue",
                            tint = actionContentColor,
                            modifier = Modifier
                                .size(24.dp)
                                .graphicsLayer(scaleX = iconScale, scaleY = iconScale)
                        )
                    }
                }
            }
        }

        // Solid foreground card sliding over the reveal layer
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                .background(surfaceColor)
        ) {
            content()
        }
    }
}
