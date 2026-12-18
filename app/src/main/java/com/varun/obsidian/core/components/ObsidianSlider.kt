package com.varun.obsidian.core.components

import android.graphics.BlurMaskFilter
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

@Composable
fun ObsidianSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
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

    val currentProgress = if (isDragging) dragProgress else value

    // Spring animations for a fluid, satisfying feel
    val trackHeight by animateFloatAsState(
        targetValue = if (isDragging) 8f else 3.5f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "trackHeight"
    )

    val thumbRadius by animateFloatAsState(
        targetValue = if (isDragging) 9f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "thumbRadius"
    )
    
    // Animate the actual blur radius for a breathing, dynamic bloom effect
    val blurRadius by animateFloatAsState(
        targetValue = if (isDragging) 24f else 12f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy, 
            stiffness = Spring.StiffnessLow
        ),
        label = "blurRadius"
    )

    val glowAlpha by animateFloatAsState(
        targetValue = if (isDragging) 0.8f else 0.4f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy, 
            stiffness = Spring.StiffnessLow
        ),
        label = "glowAlpha"
    )

    // Re-use a single native paint object for performance
    val glowPaint = remember {
        android.graphics.Paint().apply {
            isAntiAlias = true
            strokeCap = android.graphics.Paint.Cap.ROUND
            style = android.graphics.Paint.Style.STROKE
        }
    }

    Canvas(
        modifier = modifier
            .height(48.dp) // Provide extra vertical space so the large blur doesn't get clipped
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val newProgress = (offset.x / size.width).coerceIn(0f, 1f)
                    currentOnValueChange(newProgress)
                }
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { offset ->
                        isDragging = true
                        dragProgress = (offset.x / size.width).coerceIn(0f, 1f)
                    },
                    onDrag = { change, _ ->
                        dragProgress = (change.position.x / size.width).coerceIn(0f, 1f)
                    },
                    onDragEnd = {
                        isDragging = false
                        currentOnValueChange(dragProgress)
                    },
                    onDragCancel = {
                        isDragging = false
                        currentOnValueChange(dragProgress)
                    }
                )
            }
    ) {
        val width = size.width
        val height = size.height
        val centerY = height / 2f
        
        val trackHeightPx = trackHeight.dp.toPx()
        
        // Add horizontal padding so perfectly rounded caps and glows don't get clipped by bounds
        val maxTrackPadding = 12f.dp.toPx() / 2f
        val startX = maxTrackPadding
        val endX = width - maxTrackPadding
        val trackWidth = endX - startX
        
        val cover = if (isDragging) 0f else (mixPulse?.cover ?: 0f)
        val fraction = currentProgress + (1f - currentProgress) * cover
        val activeX = startX + (trackWidth * fraction)

        val pulseAlpha = if (isDragging) 1f else (mixPulse?.alpha(1f) ?: 1f)
        val effectiveActiveColor = activeColor.copy(alpha = activeColor.alpha * pulseAlpha)
        val effectiveGlowAlpha = glowAlpha * pulseAlpha

        // 1. Draw Inactive Track
        drawLine(
            color = inactiveColor,
            start = Offset(startX, centerY),
            end = Offset(endX, centerY),
            strokeWidth = trackHeightPx,
            cap = StrokeCap.Round
        )

        // 1b. Automix Transition Window Cue Point
        // Drawn *under* the active track so incoming progress claims it seamlessly
        transitionWindow?.let { window ->
            val winStartX = startX + (trackWidth * window.start.coerceIn(0f, 1f))
            val winEndX = startX + (trackWidth * window.endInclusive.coerceIn(0f, 1f))
            if (winEndX > winStartX) {
                val radius = androidx.compose.ui.geometry.CornerRadius(trackHeightPx / 2f)
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.5f),
                    topLeft = Offset(winStartX, centerY - trackHeightPx / 2f),
                    size = androidx.compose.ui.geometry.Size(winEndX - winStartX, trackHeightPx),
                    cornerRadius = radius
                )
            }
        }
        
        if (activeX > startX) {
            // 2. Draw True Optical Blur Glow using Native Canvas
            drawIntoCanvas { canvas ->
                val baseRadius = blurRadius.coerceAtLeast(1f)
                val baseAlpha = effectiveGlowAlpha
                
                glowPaint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SCREEN)
                
                // Pass 1: Wide, faint bloom
                glowPaint.strokeWidth = trackHeightPx * 3f
                glowPaint.color = effectiveActiveColor.copy(alpha = baseAlpha * 0.2f).toArgb()
                glowPaint.maskFilter = BlurMaskFilterCache.get(baseRadius * 2.5f, BlurMaskFilter.Blur.NORMAL)
                canvas.nativeCanvas.drawLine(startX, centerY, activeX, centerY, glowPaint)
                
                // Pass 2: Medium bloom
                glowPaint.strokeWidth = trackHeightPx * 2f
                glowPaint.color = effectiveActiveColor.copy(alpha = baseAlpha * 0.5f).toArgb()
                glowPaint.maskFilter = BlurMaskFilterCache.get(baseRadius, BlurMaskFilter.Blur.NORMAL)
                canvas.nativeCanvas.drawLine(startX, centerY, activeX, centerY, glowPaint)
                
                // Pass 3: Tight core bloom
                glowPaint.strokeWidth = trackHeightPx * 1.2f
                glowPaint.color = effectiveActiveColor.copy(alpha = if (isDragging) 1f else baseAlpha * 0.9f).toArgb()
                glowPaint.maskFilter = BlurMaskFilterCache.get(baseRadius * 0.3f, BlurMaskFilter.Blur.NORMAL)
                canvas.nativeCanvas.drawLine(startX, centerY, activeX, centerY, glowPaint)
                
                // Reset xfermode for other drawing operations
                glowPaint.xfermode = null
            }

            // 3. Draw Solid Core Active Track
            drawLine(
                color = effectiveActiveColor,
                start = Offset(startX, centerY),
                end = Offset(activeX, centerY),
                strokeWidth = trackHeightPx,
                cap = StrokeCap.Round
            )
        }

        // 4. Draw Thumb when interacting
        if (thumbRadius > 0f) {
            val thumbRadiusPx = thumbRadius.dp.toPx()
            
            // True optical drop-shadow beneath thumb
            drawIntoCanvas { canvas ->
                glowPaint.style = android.graphics.Paint.Style.FILL
                glowPaint.color = Color.Black.copy(alpha = 0.4f).toArgb()
                glowPaint.maskFilter = BlurMaskFilterCache.get(8f, BlurMaskFilter.Blur.NORMAL)
                
                canvas.nativeCanvas.drawCircle(
                    activeX, centerY + (thumbRadiusPx * 0.3f), thumbRadiusPx * 1.2f, glowPaint
                )
                
                // Reset style to STROKE for the next frame's track drawing
                glowPaint.style = android.graphics.Paint.Style.STROKE
            }
            
            // Crisp white thumb core
            drawCircle(
                color = thumbColor,
                radius = thumbRadiusPx,
                center = Offset(activeX, centerY)
            )
            
            // Subtle dimple inside thumb
            drawCircle(
                color = Color.Black.copy(alpha = 0.15f),
                radius = thumbRadiusPx * 0.25f,
                center = Offset(activeX, centerY)
            )
        }
    }
}
