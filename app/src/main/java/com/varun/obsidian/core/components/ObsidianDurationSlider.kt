package com.varun.obsidian.core.components

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * Minimalist luxury duration slider with frosted blur AnimatedContent transition:
 * - Direct state binding ensuring the top display box never goes blank/dark.
 * - Frosted blur spec: scaleIn(0.85f) + fadeIn(300ms) with scaleOut(1.1f) + fadeOut(200ms).
 * - Frosted blur animation: animates blur radius from 8.dp to 0.dp as number settles.
 * - Minimal, ultra-clean straight line progress bar without heat-map bloom.
 */
@Composable
fun ObsidianDurationSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    valueRange: ClosedFloatingPointRange<Float> = 5f..30f,
    modifier: Modifier = Modifier,
    activeColor: Color = MaterialTheme.colorScheme.primary,
    inactiveColor: Color = Color(0xFF222530),
    thumbColor: Color = Color.White
) {
    val haptic = LocalHapticFeedback.current
    var isDragging by remember { mutableStateOf(false) }
    var dragProgress by remember { mutableFloatStateOf(((value - valueRange.start) / (valueRange.endInclusive - valueRange.start)).coerceIn(0f, 1f)) }
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnFinished by rememberUpdatedState(onValueChangeFinished)

    // Ensure progress is always in sync with value when not actively dragging
    val currentProgress = if (isDragging) {
        dragProgress
    } else {
        ((value - valueRange.start) / (valueRange.endInclusive - valueRange.start)).coerceIn(0f, 1f)
    }

    var lastValueInt by remember { mutableIntStateOf(value.roundToInt()) }
    LaunchedEffect(value.roundToInt()) {
        val currentSec = value.roundToInt()
        if (currentSec != lastValueInt) {
            lastValueInt = currentSec
            if (isDragging) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }
    }

    // Minimal track height expansion (3.5dp -> 6.5dp)
    val trackHeight by animateFloatAsState(
        targetValue = if (isDragging) 6.5f else 3.5f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "trackHeight"
    )

    // Thumb pop-up (0dp -> 7.5dp)
    val thumbRadius by animateFloatAsState(
        targetValue = if (isDragging) 7.5f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "thumbRadius"
    )

    Column(modifier = modifier.fillMaxWidth()) {
        // Top Header: Label + Minimal Time Box with Frosted Blur Animation
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Timer,
                    contentDescription = null,
                    tint = activeColor.copy(alpha = 0.85f),
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Overlap Duration",
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            val boxBorderColor by animateColorAsState(
                targetValue = if (isDragging) activeColor.copy(alpha = 0.75f) else Color(0xFF262938),
                animationSpec = tween(200),
                label = "box_border"
            )
            val boxBgColor by animateColorAsState(
                targetValue = if (isDragging) activeColor.copy(alpha = 0.08f) else Color(0xFF13151E),
                animationSpec = tween(200),
                label = "box_bg"
            )

            // Minimalist Time Box with True Organic Fog-Style Optical Blur (Unbounded Blur & Mist)
            Box(
                modifier = Modifier
                    .graphicsLayer { clip = false }
                    .width(52.dp)
                    .height(28.dp)
                    .background(boxBgColor, shape = RoundedCornerShape(12.dp))
                    .border(
                        width = 1.dp,
                        color = boxBorderColor,
                        shape = RoundedCornerShape(12.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                AnimatedContent(
                    targetState = value.roundToInt(),
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.graphicsLayer { clip = false },
                    transitionSpec = {
                        (fadeIn(tween(350, easing = LinearOutSlowInEasing)) + scaleIn(initialScale = 0.85f, animationSpec = tween(350)))
                            .togetherWith(
                                fadeOut(tween(250)) + scaleOut(targetScale = 1.15f, animationSpec = tween(250))
                            )
                    },
                    label = "duration_number"
                ) { targetNum ->
                    // Dynamic blur radius: 0.dp when settled into view, 16.dp when entering/exiting
                    val blurRadius by transition.animateDp(
                        transitionSpec = {
                            if (targetState == EnterExitState.Visible) {
                                tween(durationMillis = 350, easing = LinearOutSlowInEasing)
                            } else {
                                tween(durationMillis = 250)
                            }
                        },
                        label = "blurRadius"
                    ) { state ->
                        if (state == EnterExitState.Visible) 0.dp else 16.dp
                    }

                    // Dynamic fog mist opacity during transition
                    val fogAlpha by transition.animateFloat(
                        transitionSpec = {
                            if (targetState == EnterExitState.Visible) {
                                tween(durationMillis = 350, easing = LinearOutSlowInEasing)
                            } else {
                                tween(durationMillis = 250)
                            }
                        },
                        label = "fogAlpha"
                    ) { state ->
                        if (state == EnterExitState.Visible) 0f else 0.75f
                    }

                    // Inner Box with unbounded wrap: layout system ignores its physical content size
                    Box(
                        modifier = Modifier
                            .wrapContentSize(unbounded = true)
                            .graphicsLayer { clip = false },
                        contentAlignment = Alignment.Center
                    ) {
                        // 1. Ethereal Ambient Mist Layer: blooms outward like liquid vapor with zero hard cuts
                        if (blurRadius > 0.5.dp) {
                            Text(
                                text = "${targetNum}s",
                                color = activeColor.copy(alpha = fogAlpha * 0.45f),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .graphicsLayer {
                                        scaleX = 1.12f
                                        scaleY = 1.12f
                                        clip = false
                                    }
                                    .padding(horizontal = 48.dp, vertical = 24.dp)
                                    .blur(
                                        radius = blurRadius * 1.3f,
                                        edgeTreatment = BlurredEdgeTreatment.Unbounded
                                    )
                            )
                        }

                        // 2. Core Text: dissolves into fog and emerges into razor-sharp focus (Unbounded edge treatment)
                        Text(
                            text = "${targetNum}s",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .graphicsLayer { clip = false }
                                .padding(horizontal = 48.dp, vertical = 24.dp)
                                .then(
                                    if (blurRadius > 0.1.dp) {
                                        Modifier.blur(
                                            radius = blurRadius,
                                            edgeTreatment = BlurredEdgeTreatment.Unbounded
                                        )
                                    } else Modifier
                                )
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Minimal Clean Music Progress Bar (No heat map / No glow halo)
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(32.dp)
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val startX = 8f.dp.toPx()
                        val endX = size.width - 8f.dp.toPx()
                        val trackWidth = (endX - startX).coerceAtLeast(1f)
                        val newProgress = ((offset.x - startX) / trackWidth).coerceIn(0f, 1f)
                        val newValue = valueRange.start + (newProgress * (valueRange.endInclusive - valueRange.start))
                        val rounded = newValue.roundToInt().toFloat()
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        currentOnValueChange(rounded)
                        currentOnFinished()
                    }
                }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            isDragging = true
                            val startX = 8f.dp.toPx()
                            val endX = size.width - 8f.dp.toPx()
                            val trackWidth = (endX - startX).coerceAtLeast(1f)
                            dragProgress = ((offset.x - startX) / trackWidth).coerceIn(0f, 1f)
                            val newValue = valueRange.start + (dragProgress * (valueRange.endInclusive - valueRange.start))
                            currentOnValueChange(newValue.roundToInt().toFloat())
                        },
                        onDrag = { change, _ ->
                            val startX = 8f.dp.toPx()
                            val endX = size.width - 8f.dp.toPx()
                            val trackWidth = (endX - startX).coerceAtLeast(1f)
                            dragProgress = ((change.position.x - startX) / trackWidth).coerceIn(0f, 1f)
                            val newValue = valueRange.start + (dragProgress * (valueRange.endInclusive - valueRange.start))
                            currentOnValueChange(newValue.roundToInt().toFloat())
                        },
                        onDragEnd = {
                            isDragging = false
                            currentOnFinished()
                        },
                        onDragCancel = {
                            isDragging = false
                            currentOnFinished()
                        }
                    )
                }
        ) {
            val width = size.width
            val height = size.height
            val centerY = height / 2f
            val trackHeightPx = trackHeight.dp.toPx()

            val startX = 8f.dp.toPx()
            val endX = width - 8f.dp.toPx()
            val trackWidth = endX - startX
            val activeX = startX + (trackWidth * currentProgress)

            // 1. Inactive Track (Clean minimal dark bar)
            drawLine(
                color = inactiveColor,
                start = Offset(startX, centerY),
                end = Offset(endX, centerY),
                strokeWidth = trackHeightPx,
                cap = StrokeCap.Round
            )

            // 2. Active Track (Clean solid primary line, no heat map / no glow)
            if (activeX > startX) {
                drawLine(
                    color = activeColor,
                    start = Offset(startX, centerY),
                    end = Offset(activeX, centerY),
                    strokeWidth = trackHeightPx,
                    cap = StrokeCap.Round
                )
            }

            // 3. Thumb (Clean crisp circle that pops up on interaction)
            if (thumbRadius > 0f) {
                val thumbRadiusPx = thumbRadius.dp.toPx()

                // Subtle minimal drop shadow
                drawCircle(
                    color = Color.Black.copy(alpha = 0.35f),
                    radius = thumbRadiusPx + 1.5f.dp.toPx(),
                    center = Offset(activeX, centerY + 1f.dp.toPx())
                )

                // Crisp white thumb core
                drawCircle(
                    color = thumbColor,
                    radius = thumbRadiusPx,
                    center = Offset(activeX, centerY)
                )

                // Subtle minimal inner ring
                drawCircle(
                    color = activeColor.copy(alpha = 0.3f),
                    radius = thumbRadiusPx * 0.35f,
                    center = Offset(activeX, centerY)
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Minimal Quick Preset Duration Chips (5s, 8s, 12s, 16s, 20s, 30s)
        val presets = listOf(5, 8, 12, 16, 20, 30)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            presets.forEach { preset ->
                val isSelected = value.roundToInt() == preset
                val chipBg by animateColorAsState(
                    targetValue = if (isSelected) activeColor.copy(alpha = 0.18f) else Color(0xFF13151E),
                    animationSpec = tween(200),
                    label = "chip_bg"
                )
                val chipBorder by animateColorAsState(
                    targetValue = if (isSelected) activeColor.copy(alpha = 0.7f) else Color(0xFF242735),
                    animationSpec = tween(200),
                    label = "chip_border"
                )
                val chipTextColor by animateColorAsState(
                    targetValue = if (isSelected) Color.White else Color(0xFF7A8090),
                    animationSpec = tween(200),
                    label = "chip_text"
                )

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(chipBg)
                        .border(1.dp, chipBorder, RoundedCornerShape(10.dp))
                        .pressableScale(0.92f)
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onValueChange(preset.toFloat())
                            onValueChangeFinished()
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "${preset}s",
                        color = chipTextColor,
                        fontSize = 11.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }
    }
}
