package com.varun.obsidian.core.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.sin

@Composable
fun SquigglySlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    activeColor: Color = Color.White,
    inactiveColor: Color = Color.White.copy(alpha = 0.2f),
    thumbColor: Color = Color.White,
    transitionWindow: ClosedFloatingPointRange<Float>? = null,
    isMixing: Boolean = false,
    mixPulse: MixPulse? = null
) {
    var isDragging by remember { mutableStateOf(false) }
    var dragProgress by remember { mutableStateOf(value) }
    val currentOnValueChange by rememberUpdatedState(onValueChange)

    // Use internal drag state if dragging, else use external value
    val currentProgress = if (isDragging) dragProgress else value

    // Animate amplitude based on playing state
    val targetAmplitude = if (isPlaying) 12f else 0f
    val amplitude by animateFloatAsState(
        targetValue = targetAmplitude,
        animationSpec = tween(600),
        label = "amplitude"
    )

    // Infinite phase animation for moving the wave
    var phase by remember { mutableStateOf(0f) }
    LaunchedEffect(isPlaying, isDragging) {
        if (isPlaying || isDragging) {
            var lastFrameTime = System.nanoTime()
            while (true) {
                withFrameNanos { frameTime ->
                    val delta = (frameTime - lastFrameTime) / 1_000_000_000f // Seconds
                    lastFrameTime = frameTime
                    // Adjust speed of wave movement (made slightly slower)
                    phase -= delta * 8f
                }
            }
        }
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val newValue = (offset.x / size.width).coerceIn(0f, 1f)
                    currentOnValueChange(newValue)
                }
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { offset ->
                        isDragging = true
                        dragProgress = (offset.x / size.width).coerceIn(0f, 1f)
                    },
                    onDragEnd = {
                        isDragging = false
                        currentOnValueChange(dragProgress)
                    },
                    onDragCancel = {
                        isDragging = false
                    },
                    onDrag = { change, _ ->
                        dragProgress = (change.position.x / size.width).coerceIn(0f, 1f)
                    }
                )
            }
    ) {
        val width = size.width
        val height = size.height
        val centerY = height / 2f
        val cover = if (isDragging) 0f else (mixPulse?.cover ?: 0f)
        val fraction = currentProgress + (1f - currentProgress) * cover
        val progressX = width * fraction

        val pulseAlpha = if (isDragging) 1f else (mixPulse?.alpha(1f) ?: 1f)
        val effectiveActiveColor = activeColor.copy(alpha = activeColor.alpha * pulseAlpha)
        
        // Frequency of the squiggly line (lower is shorter wavelength)
        val frequency = 25f

        // Draw active (squiggly) part
        if (progressX > 0f) {
            val path = Path()
            // Make the very start of the wave animate too, instead of being stuck at centerY
            path.moveTo(0f, centerY + sin(phase) * amplitude)
            
            val step = 4f
            var x = 0f
            while (x <= progressX) {
                val y = centerY + sin((x / frequency) + phase) * amplitude
                path.lineTo(x, y)
                x += step
            }
            // Ensure we connect to exactly progressX
            path.lineTo(progressX, centerY + sin((progressX / frequency) + phase) * amplitude)

            drawPath(
                path = path,
                color = effectiveActiveColor,
                style = Stroke(
                    width = 4.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )
        }

        // Draw inactive (straight) part
        if (progressX < width) {
            drawLine(
                color = inactiveColor,
                start = Offset(progressX, centerY),
                end = Offset(width, centerY),
                strokeWidth = 4.dp.toPx(),
                cap = StrokeCap.Round
            )
            // Automix Transition Window Cue Point
            transitionWindow?.let { window ->
                val winStartX = (width * window.start.coerceIn(0f, 1f)).coerceAtLeast(progressX)
                val winEndX = (width * window.endInclusive.coerceIn(0f, 1f)).coerceAtLeast(winStartX)
                if (winEndX > winStartX) {
                    val trackHeightPx = 4.dp.toPx()
                    val radius = androidx.compose.ui.geometry.CornerRadius(trackHeightPx / 2f)
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.5f),
                        topLeft = Offset(winStartX, centerY - trackHeightPx / 2f),
                        size = androidx.compose.ui.geometry.Size(winEndX - winStartX, trackHeightPx),
                        cornerRadius = radius
                    )
                }
            }
        }

        // Draw thumb (circle) centered on the track, ignoring wave amplitude
        val thumbY = centerY
        drawCircle(
            color = thumbColor,
            radius = 8.dp.toPx(),
            center = Offset(progressX, thumbY)
        )
    }
}
