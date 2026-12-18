package com.varun.obsidian.core.components

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import kotlin.math.min

/**
 * Swirling loading spinner matching the custom SVG/CSS dash and spin animation.
 *
 * Circle radius = 200, strokeWidth = 50 on an 800x800 viewBox.
 * Circumference = 2 * PI * 200 = 1256.637f.
 *
 * Animations:
 * 1. Spin: 0 -> 360 deg over 2.0s (1.5s * 1.333333), linear, continuous.
 * 2. Dash: 1.5s, cubic-bezier(0.42, 0, 0.58, 1), infinite alternate (RepeatMode.Reverse).
 *    0%   -> dash 1, offset 0
 *    50%  -> dash 400, offset -200
 *    100% -> dash 800, offset -800
 */
@Composable
fun SwirlingLoader(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    strokeWidth: Dp? = null,
    durationMillis: Int = 1500
) {
    val spinDuration = (durationMillis * 1.333333f).toInt()
    val infiniteTransition = rememberInfiniteTransition(label = "swirling_transition")

    // Continuous 360 spin
    val spinAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = spinDuration, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "swirling_spin"
    )

    // Eased dash expansion/offset (0.0 to 1.0, reverses back to 0.0)
    val dashProgress by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = durationMillis, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "swirling_dash_progress"
    )

    // CSS ease-in-out easing: cubic-bezier(0.42, 0, 0.58, 1)
    val cubicEasing = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)

    Canvas(modifier = modifier) {
        val diameter = min(size.width, size.height)
        if (diameter <= 0f) return@Canvas

        // Proportions: strokeWidth is 50 / 400 = 1/8 of circle diameter
        val strokePx = strokeWidth?.toPx() ?: (diameter * 0.125f)
        val arcDiameter = diameter - strokePx
        if (arcDiameter <= 0f) return@Canvas

        val topLeft = Offset(
            x = (size.width - arcDiameter) / 2f,
            y = (size.height - arcDiameter) / 2f
        )
        val arcSize = Size(arcDiameter, arcDiameter)

        // Calculate dash and offset along circumference
        val dashUnits: Float
        val offsetUnits: Float
        if (dashProgress <= 0.5f) {
            val segmentFraction = cubicEasing.transform(dashProgress / 0.5f)
            dashUnits = 1f + 399f * segmentFraction
            offsetUnits = 200f * segmentFraction
        } else {
            val segmentFraction = cubicEasing.transform((dashProgress - 0.5f) / 0.5f)
            dashUnits = 400f + 400f * segmentFraction
            offsetUnits = 200f + 600f * segmentFraction
        }

        // SVG circumference = 2 * PI * 200 = 1256.637f
        val circumference = 1256.637f
        val sweepAngle = ((dashUnits / circumference) * 360f).coerceAtLeast(0.5f)
        val offsetAngle = (offsetUnits / circumference) * 360f
        val startAngle = (spinAngle + offsetAngle - 90f) % 360f

        drawArc(
            color = color,
            startAngle = startAngle,
            sweepAngle = sweepAngle,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokePx, cap = StrokeCap.Round)
        )
    }
}
