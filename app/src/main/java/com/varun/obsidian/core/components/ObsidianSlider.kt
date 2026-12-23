package com.varun.obsidian.core.components

import android.graphics.BlurMaskFilter
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** Material 3 Expressive-inspired seek track, not a read-only progress indicator. */
@Composable
internal fun ObsidianSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    activeColor: Color = Color.White,
    inactiveColor: Color = Color.White.copy(alpha = 0.2f),
    thumbColor: Color = Color.White,
    transitionWindow: ClosedFloatingPointRange<Float>? = null,
    mixPulse: MixPulse? = null,
    wavy: Boolean = false,
    animateWave: Boolean = false,
    reducedMotion: Boolean = false,
    enabled: Boolean = true,
) {
    var isDragging by remember { mutableStateOf(false) }
    var dragProgress by remember { mutableFloatStateOf(0f) }
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val actualProgress = if (isDragging) dragProgress else value.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val endInset = with(LocalDensity.current) { seekTrackInsetDp(wavy).dp.toPx() }
    val linearTrack = if (!wavy) rememberGlowingLinearTrack(
        isDragging, actualProgress, activeColor, inactiveColor, thumbColor,
        transitionWindow, mixPulse, rtl, reducedMotion
    ) else null

    val shouldAnimate = wavy && animateWave && !reducedMotion && enabled && !isDragging
    val amplitudeTarget = when {
        !wavy || isDragging -> 0f
        shouldAnimate -> 2.8f
        else -> 1.7f
    }
    val animatedAmplitude by animateFloatAsState(amplitudeTarget, tween(200), label = "seek_wave_amplitude")
    val animatedThumbHeight by animateFloatAsState(if (isDragging) 22f else 18f, tween(130), label = "seek_thumb")
    val phase = remember { mutableFloatStateOf(0f) }
    val path = remember { Path() }
    LaunchedEffect(shouldAnimate) {
        if (!shouldAnimate) return@LaunchedEffect
        var lastFrame = 0L
        while (true) {
            withFrameNanos { time ->
                if (lastFrame != 0L) {
                    val seconds = (time - lastFrame).coerceIn(0L, 50_000_000L) / 1_000_000_000f
                    phase.floatValue = (phase.floatValue + seconds * 0.72f) % 1f
                }
                lastFrame = time
            }
        }
    }

    Canvas(
        modifier = modifier
            .height(48.dp)
            .semantics {
                contentDescription = "Playback position"
                progressBarRangeInfo = ProgressBarRangeInfo(actualProgress, 0f..1f, 0)
                if (enabled) setProgress { request ->
                    if (!request.isFinite()) false
                    else {
                        currentOnValueChange(request.coerceIn(0f, 1f))
                        true
                    }
                }
            }
            .onKeyEvent { event ->
                if (!enabled || event.type != KeyEventType.KeyDown) false
                else {
                    val target = when (event.key) {
                        Key.DirectionRight -> actualProgress + (if (rtl) -0.025f else 0.025f)
                        Key.DirectionLeft -> actualProgress + (if (rtl) 0.025f else -0.025f)
                        Key.MoveHome -> 0f
                        Key.MoveEnd -> 1f
                        else -> return@onKeyEvent false
                    }
                    currentOnValueChange(target.coerceIn(0f, 1f))
                    true
                }
            }
            .focusable(enabled)
            .pointerInput(enabled, endInset, rtl) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    currentOnValueChange(expressiveSeekFraction(offset.x, size.width.toFloat(), endInset, rtl))
                }
            }
            .pointerInput(enabled, endInset, rtl) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        isDragging = true
                        dragProgress = expressiveSeekFraction(offset.x, size.width.toFloat(), endInset, rtl)
                    },
                    onDragEnd = {
                        isDragging = false
                        currentOnValueChange(dragProgress)
                    },
                    onDragCancel = { isDragging = false },
                ) { change, _ ->
                    change.consume()
                    dragProgress = expressiveSeekFraction(change.position.x, size.width.toFloat(), endInset, rtl)
                }
            }
    ) {
        if (linearTrack != null) {
            linearTrack(this)
            return@Canvas
        }
        val inset = min(endInset, size.width / 2f)
        val start = inset
        val end = size.width - inset
        val trackWidth = end - start
        if (trackWidth <= 0f) return@Canvas
        val middle = center.y
        val stroke = 5.dp.toPx()
        val halfThumb = 2.dp.toPx()
        val thumbHeight = (if (reducedMotion) if (isDragging) 22f else 18f else animatedThumbHeight).dp.toPx()
        val thumbX = start + trackWidth * actualProgress
        val halfGap = halfThumb + 3.dp.toPx() + stroke / 2f
        val cover = if (isDragging) 0f else mixPulse?.cover?.coerceIn(0f, 1f) ?: 0f
        val visualEnd = start + trackWidth * (actualProgress + (1f - actualProgress) * cover)
        val activeEnd = expressiveActiveEnd(thumbX, visualEnd, end, halfGap)
        val inactiveStart = expressiveInactiveStart(thumbX, visualEnd, end, halfGap)
        val pulse = if (isDragging) 1f else mixPulse?.alpha(1f) ?: 1f
        val fill = activeColor.copy(alpha = (activeColor.alpha * pulse).coerceIn(0f, 1f))
        val dpBlurFreeAmplitude = (if (reducedMotion) amplitudeTarget else animatedAmplitude).dp.toPx()

        scale(scaleX = if (rtl) -1f else 1f, scaleY = 1f, pivot = center) {
            fun segment(from: Float, to: Float, color: Color, visualWave: Boolean = false) {
                if (to - from <= 0.5f) return
                if (!visualWave || dpBlurFreeAmplitude < 0.05f) {
                    drawLine(color, Offset(from, middle), Offset(to, middle), stroke, StrokeCap.Round)
                    return
                }
                val wavelength = 25.dp.toPx()
                val step = 1.5.dp.toPx()
                val wavePhase = phase.floatValue
                path.rewind()
                path.moveTo(from, middle)
                var x = from + step
                while (x < to) {
                    val taper = min(x - from, to - x) / 7.dp.toPx()
                    val envelope = taper.coerceIn(0f, 1f)
                    val y = middle + sin(((x - start) / wavelength - wavePhase) * 2f * PI).toFloat() *
                        dpBlurFreeAmplitude * envelope * envelope * (3f - 2f * envelope)
                    path.lineTo(x, y)
                    x += step
                }
                path.lineTo(to, middle)
                drawPath(path, color, style = Stroke(stroke, cap = StrokeCap.Round))
            }

            segment(inactiveStart, end, inactiveColor)
            transitionWindow?.let { window ->
                val cueStart = (start + trackWidth * window.start.coerceIn(0f, 1f)).coerceAtLeast(inactiveStart)
                val cueEnd = start + trackWidth * window.endInclusive.coerceIn(0f, 1f)
                segment(cueStart, cueEnd, activeColor.copy(alpha = 0.50f))
            }
            if (visualEnd > thumbX + halfGap && cover > 0f) {
                segment(start, thumbX - halfGap, fill, visualWave = wavy)
                segment(thumbX + halfGap, activeEnd, fill, visualWave = wavy)
            } else if (actualProgress > 0f) {
                segment(start, activeEnd, fill, visualWave = wavy)
            }

            if (end - inactiveStart >= 7.dp.toPx()) {
                drawCircle(thumbColor.copy(alpha = 0.82f), 1.4.dp.toPx(), Offset(end, middle))
            }
            drawRoundRect(
                color = thumbColor,
                topLeft = Offset(thumbX - halfThumb, middle - thumbHeight / 2f),
                size = Size(halfThumb * 2f, thumbHeight),
                cornerRadius = CornerRadius(halfThumb),
            )
        }
    }
}

/** Original glowing linear artwork, sharing the current accessible seek input. */
@Composable
private fun rememberGlowingLinearTrack(
    isDragging: Boolean,
    currentProgress: Float,
    activeColor: Color,
    inactiveColor: Color,
    thumbColor: Color,
    transitionWindow: ClosedFloatingPointRange<Float>?,
    mixPulse: MixPulse?,
    rtl: Boolean,
    reducedMotion: Boolean,
): DrawScope.() -> Unit {
    // Spring animations for a fluid, satisfying feel
    val trackHeight by animateFloatAsState(
        targetValue = if (isDragging) 8f else 3.5f,
        animationSpec = if (reducedMotion) snap() else spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "trackHeight"
    )

    val thumbRadius by animateFloatAsState(
        targetValue = if (isDragging) 9f else 0f,
        animationSpec = if (reducedMotion) snap() else spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "thumbRadius"
    )
    
    // Animate the actual blur radius for a breathing, dynamic bloom effect
    val blurRadius by animateFloatAsState(
        targetValue = if (isDragging) 24f else 12f,
        animationSpec = if (reducedMotion) snap() else spring(
            dampingRatio = Spring.DampingRatioNoBouncy, 
            stiffness = Spring.StiffnessLow
        ),
        label = "blurRadius"
    )

    val glowAlpha by animateFloatAsState(
        targetValue = if (isDragging) 0.8f else 0.4f,
        animationSpec = if (reducedMotion) snap() else spring(
            dampingRatio = Spring.DampingRatioNoBouncy, 
            stiffness = Spring.StiffnessLow
        ),
        label = "glowAlpha"
    )

    val screenBlend = remember { android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SCREEN) }

    // Re-use a single native paint object for performance
    val glowPaint = remember {
        android.graphics.Paint().apply {
            isAntiAlias = true
            strokeCap = android.graphics.Paint.Cap.ROUND
            style = android.graphics.Paint.Style.STROKE
        }
    }

    return {
        scale(scaleX = if (rtl) -1f else 1f, scaleY = 1f, pivot = center) {
            val width = size.width
            val height = size.height
            val centerY = height / 2f

            val trackHeightPx = trackHeight.dp.toPx()

            // Add horizontal padding so perfectly rounded caps and glows don't get clipped by bounds
            val maxTrackPadding = min(6.dp.toPx(), width / 2f)
            val startX = maxTrackPadding
            val endX = width - maxTrackPadding
            val trackWidth = endX - startX
            if (trackWidth <= 0f) return@scale

            val cover = if (isDragging) 0f else (mixPulse?.cover?.coerceIn(0f, 1f) ?: 0f)
            val fraction = currentProgress + (1f - currentProgress) * cover
            val activeX = startX + (trackWidth * fraction)

            val pulseAlpha = if (isDragging) 1f else (mixPulse?.alpha(1f) ?: 1f)
            val effectiveActiveColor = activeColor.copy(alpha = (activeColor.alpha * pulseAlpha).coerceIn(0f, 1f))
            val effectiveGlowAlpha = (glowAlpha * pulseAlpha).coerceIn(0f, 1f)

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

                    glowPaint.xfermode = screenBlend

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
}

internal fun seekTrackInsetDp(wavy: Boolean): Float = if (wavy) 9f else 6f

internal fun expressiveSeekFraction(x: Float, width: Float, endInset: Float, rtl: Boolean): Float {
    if (!x.isFinite() || !width.isFinite() || width <= 0f) return 0f
    val inset = endInset.coerceIn(0f, width / 2f)
    val distance = width - 2f * inset
    if (distance <= 0f) return 0f
    val position = if (rtl) width - x else x
    return ((position - inset) / distance).coerceIn(0f, 1f)
}

internal fun expressiveActiveEnd(thumbX: Float, visualEnd: Float, trackEnd: Float, halfGap: Float): Float =
    if (visualEnd > thumbX + halfGap) visualEnd.coerceAtMost(trackEnd) else (thumbX - halfGap)

internal fun expressiveInactiveStart(thumbX: Float, visualEnd: Float, trackEnd: Float, halfGap: Float): Float =
    maxOf(thumbX + halfGap, visualEnd + (if (visualEnd > thumbX + halfGap) 2f else 0f)).coerceAtMost(trackEnd)
