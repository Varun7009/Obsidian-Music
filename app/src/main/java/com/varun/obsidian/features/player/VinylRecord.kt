package com.varun.obsidian.features.player

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Degrees per second the record turns while playing (~4.3 rpm: calm, not a literal 33⅓). */
internal const val VINYL_SPIN_DEG_PER_SEC = 26f

/** Record radius as a fraction of the shorter side of the available box. */
internal const val VINYL_RADIUS_FRACTION = 0.45f

/** Album-art label diameter as a fraction of the shorter side (label radius ≈ 0.58 × record radius). */
internal const val VINYL_LABEL_FRACTION = 0.52f

/** Tonearm angle when parked (stylus just outside the rim). */
internal const val TONEARM_REST_DEG = -27f

/** Tonearm sweep onto the grooves when playing; keeps the stylus clear of the album label. */
internal const val TONEARM_PLAY_SWEEP_DEG = 10f

/** Advances [current] by [dtSec] of spin, clamping frame gaps so a stall can't make the disc jump. */
internal fun advanceVinylSpin(current: Float, dtSec: Float): Float {
    val dt = dtSec.coerceIn(0f, 0.1f)
    return (current + dt * VINYL_SPIN_DEG_PER_SEC) % 360f
}

/** Tonearm rotation for an animated play progress in [0, 1]. */
internal fun tonearmAngle(playProgress: Float): Float =
    TONEARM_REST_DEG + playProgress.coerceIn(0f, 1f) * TONEARM_PLAY_SWEEP_DEG

/**
 * Spin angle that advances every frame while [isPlaying] and holds its position when paused,
 * so the record resumes from where it stopped instead of snapping back to 0°.
 */
@Composable
internal fun rememberVinylSpin(isPlaying: Boolean): MutableFloatState {
    val spin = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        var lastNanos = 0L
        while (true) {
            withFrameNanos { now ->
                if (lastNanos != 0L) {
                    spin.floatValue = advanceVinylSpin(spin.floatValue, (now - lastNanos) / 1_000_000_000f)
                }
                lastNanos = now
            }
        }
    }
    return spin
}

/**
 * Vintage turntable presentation for the Now Playing artwork: a glossy black record with
 * micro-grooves and a rotating sheen, the album art as the spinning centre label, a gold
 * spindle, and a brass tonearm that swings onto the grooves while playing.
 *
 * [label] is drawn clipped to a circle and rotated with the record; pass the normal artwork.
 * When [enabled] is false the label fills the whole box exactly like the plain artwork card.
 * The composition tree is identical either way, so toggling (e.g. opening lyrics) morphs
 * between the two looks without recreating the artwork or reloading the image.
 */
@Composable
fun VinylRecord(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: @Composable () -> Unit,
) {
    val spin = rememberVinylSpin(isPlaying && enabled)
    val armProgress = animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0f,
        animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing),
        label = "vinylTonearm",
    )
    val vinylness = animateFloatAsState(
        targetValue = if (enabled) 1f else 0f,
        animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
        label = "vinylMorph",
    )
    val showRecord = enabled || vinylness.value > 0f

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (showRecord) {
            Canvas(modifier = Modifier.fillMaxSize().graphicsLayer { alpha = vinylness.value }) {
                drawVinylDisc(spin.floatValue)
            }
        }

        // Size, rotation and rounding are read in layout/draw only, so the morph and the spin
        // never recompose the artwork.
        Box(
            modifier = Modifier
                .vinylLabelSize { vinylness.value }
                .graphicsLayer {
                    val v = vinylness.value
                    rotationZ = spin.floatValue * v
                    if (v > 0f) {
                        shape = RoundedCornerShape(percent = (50 * v).roundToInt())
                        clip = true
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            label()
        }

        if (showRecord) {
            Canvas(modifier = Modifier.fillMaxSize().graphicsLayer { alpha = vinylness.value }) {
                drawVinylSpindleAndTonearm(armProgress)
            }
        }
    }
}

/** Fills the box at morph 0 and shrinks to the square label at morph 1. */
private fun Modifier.vinylLabelSize(morph: () -> Float): Modifier = layout { measurable, constraints ->
    val maxW = constraints.maxWidth.toFloat()
    val maxH = constraints.maxHeight.toFloat()
    val labelPx = min(maxW, maxH) * VINYL_LABEL_FRACTION
    val v = morph()
    val w = lerp(maxW, labelPx, v).roundToInt().coerceAtLeast(0)
    val h = lerp(maxH, labelPx, v).roundToInt().coerceAtLeast(0)
    val placeable = measurable.measure(Constraints.fixed(w, h))
    layout(w, h) { placeable.place(0, 0) }
}

private fun lerp(start: Float, stop: Float, fraction: Float): Float = start + (stop - start) * fraction

private val DiscBodyColors = listOf(
    Color(0xFF1F1F26), Color(0xFF0A0A0E), Color(0xFF16161C), Color(0xFF0A0A0D), Color(0xFF1A1A20),
)
private val DiscBodyStops = floatArrayOf(0f, 0.58f, 0.74f, 0.90f, 1f)
private val SheenColors = listOf(
    Color(0x00FFFFFF), Color(0x26FFFFFF), Color(0x08FFFFFF), Color(0x00FFFFFF),
    Color(0x00FFFFFF), Color(0x26FFFFFF), Color(0x08FFFFFF), Color(0x00FFFFFF), Color(0x00FFFFFF),
)
private val SheenStops = floatArrayOf(0f, 0.09f, 0.18f, 0.27f, 0.50f, 0.59f, 0.68f, 0.77f, 1f)
private val Gold = listOf(Color(0xFFF4DC93), Color(0xFFC89E3A), Color(0xFF8E6B20), Color(0xFFE9CD7C))
private val Brass = listOf(Color(0xFFF6E3A6), Color(0xFFD4AC4B), Color(0xFF9C7622), Color(0xFFE8C86E))

private fun DrawScope.drawVinylDisc(spinDeg: Float) {
    if (size.width <= 2f || size.height <= 2f) return
    val c = center
    val r = size.minDimension * VINYL_RADIUS_FRACTION

    // Soft ambient shadow under the platter.
    val shadowCenter = Offset(c.x, c.y + r * 0.03f)
    drawCircle(
        brush = Brush.radialGradient(
            0.68f to Color(0x88000000), 0.88f to Color(0x44000000), 1f to Color.Transparent,
            center = shadowCenter, radius = r * 1.10f,
        ),
        radius = r * 1.10f,
        center = shadowCenter,
    )

    // Glossy black body.
    drawCircle(
        brush = Brush.radialGradient(
            *DiscBodyStops.zip(DiscBodyColors).toTypedArray(), center = c, radius = r,
        ),
        radius = r,
        center = c,
    )

    // Fine concentric micro-grooves between the label and the rim.
    val grooveStroke = Stroke(width = max(1f, r * 0.0032f))
    val rings = 30
    for (i in 0 until rings) {
        val frac = 0.595f + (i / (rings - 1f)) * 0.35f
        val alpha = when {
            i % 5 == 0 -> 34
            i % 2 == 0 -> 20
            else -> 11
        }
        drawCircle(Color(235, 235, 245, alpha), radius = r * frac, center = c, style = grooveStroke)
    }

    // Specular sheen that sweeps across the grooves as the record turns.
    rotate(spinDeg - 32f, pivot = c) {
        drawCircle(
            brush = Brush.sweepGradient(*SheenStops.zip(SheenColors).toTypedArray(), center = c),
            radius = r * 0.77f,
            center = c,
            style = Stroke(width = r * 0.38f),
        )
    }

    // Bevelled rim highlight.
    drawCircle(Color(0x42FFFFFF), radius = r * 0.994f, center = c, style = Stroke(width = max(1.2f, r * 0.008f)))
}

private fun DrawScope.drawVinylSpindleAndTonearm(armProgress: State<Float>) {
    if (size.width <= 2f || size.height <= 2f) return
    val c = center
    val r = size.minDimension * VINYL_RADIUS_FRACTION
    val labelR = size.minDimension * VINYL_LABEL_FRACTION / 2f

    // Gold collar around the artwork label, with a thin dark vignette just inside it.
    drawCircle(
        brush = Brush.linearGradient(Gold, start = Offset(c.x - labelR, c.y - labelR), end = Offset(c.x + labelR, c.y + labelR)),
        radius = labelR,
        center = c,
        style = Stroke(width = max(1.5f, r * 0.012f)),
    )
    drawCircle(Color(0x55000000), radius = labelR - r * 0.008f, center = c, style = Stroke(width = max(1f, r * 0.006f)))

    // Spindle boss and hole.
    drawCircle(Color(0x50000000), radius = r * 0.072f, center = Offset(c.x, c.y + r * 0.006f))
    drawCircle(
        brush = Brush.radialGradient(
            0f to Color(0xFFF8E7AF), 0.55f to Color(0xFFD0A746), 1f to Color(0xFF7D5F1A),
            center = Offset(c.x - r * 0.018f, c.y - r * 0.018f), radius = r * 0.070f,
        ),
        radius = r * 0.066f,
        center = c,
    )
    drawCircle(Color(0xFF0C0C10), radius = r * 0.028f, center = c)
    drawCircle(Color(0x88FFF0C2), radius = r * 0.030f, center = c, style = Stroke(width = max(1f, r * 0.005f)))

    // Tonearm, pivoting from the top-right corner of the platter.
    val pivot = Offset(
        x = min(size.width - r * 0.16f, c.x + r * 0.90f),
        y = max(r * 0.16f, c.y - r * 0.84f),
    )
    translate(pivot.x, pivot.y) {
        rotate(tonearmAngle(armProgress.value), pivot = Offset.Zero) {
            drawTonearm(r)
        }
    }
}

/** Draws the tonearm in its own frame: pivot at the origin, wand hanging down and to the left. */
private fun DrawScope.drawTonearm(r: Float) {
    val armLen = r * 0.96f
    val tubeW = max(3f, r * 0.026f)
    val headX = -armLen * 0.36f
    val headY = armLen * 0.88f
    val wand = Path().apply {
        moveTo(0f, 0f)
        cubicTo(-armLen * 0.04f, armLen * 0.36f, -armLen * 0.24f, armLen * 0.66f, headX, headY)
    }

    // Drop shadow.
    translate(r * 0.015f, r * 0.028f) {
        drawPath(wand, Color(0x55000000), style = Stroke(width = tubeW * 1.35f, cap = StrokeCap.Round))
    }

    // Rear counterweight with a gold band.
    drawRoundRect(
        brush = Brush.linearGradient(
            listOf(Color(0xFF5A534A), Color(0xFF2B2722), Color(0xFF474038)),
            start = Offset(-r * 0.06f, -r * 0.17f), end = Offset(r * 0.06f, -r * 0.06f),
        ),
        topLeft = Offset(-r * 0.052f, -r * 0.17f),
        size = Size(r * 0.104f, r * 0.12f),
        cornerRadius = CornerRadius(r * 0.02f),
    )
    drawRect(Color(0xFFD6B054), topLeft = Offset(-r * 0.054f, -r * 0.13f), size = Size(r * 0.108f, r * 0.02f))

    // Brass wand plus a specular highlight along it.
    drawPath(
        wand,
        Brush.linearGradient(Brass, start = Offset(-armLen * 0.4f, 0f), end = Offset(0f, armLen * 0.9f)),
        style = Stroke(width = tubeW, cap = StrokeCap.Round),
    )
    drawPath(wand, Color(0x99FFF7DC), style = Stroke(width = max(1f, tubeW * 0.28f), cap = StrokeCap.Round))

    // Headshell and cartridge at the tip, with the red stylus jewel.
    translate(headX, headY) {
        rotate(24f, pivot = Offset.Zero) {
            drawRoundRect(
                Color(0x55000000),
                topLeft = Offset(-r * 0.042f, -r * 0.01f),
                size = Size(r * 0.09f, r * 0.155f),
                cornerRadius = CornerRadius(r * 0.02f),
            )
            drawRoundRect(
                brush = Brush.linearGradient(
                    listOf(Color(0xFF34302C), Color(0xFF171513), Color(0xFF2A2622)),
                    start = Offset(-r * 0.04f, 0f), end = Offset(r * 0.04f, r * 0.13f),
                ),
                topLeft = Offset(-r * 0.042f, -r * 0.015f),
                size = Size(r * 0.084f, r * 0.145f),
                cornerRadius = CornerRadius(r * 0.018f),
            )
            drawRect(Color(0xFFE7C76B), topLeft = Offset(-r * 0.032f, r * 0.015f), size = Size(r * 0.064f, r * 0.02f))
            drawCircle(Color(0xFFFF5A5F), radius = max(2f, r * 0.012f), center = Offset(0f, r * 0.115f))
        }
    }

    // Brass gimbal base at the pivot.
    drawCircle(Color(0x66000000), radius = r * 0.132f, center = Offset(0f, r * 0.014f))
    drawCircle(
        brush = Brush.radialGradient(
            listOf(Color(0xFF36322E), Color(0xFF171514)),
            center = Offset(-r * 0.03f, -r * 0.03f), radius = r * 0.125f,
        ),
        radius = r * 0.124f,
        center = Offset.Zero,
    )
    drawCircle(
        brush = Brush.radialGradient(
            0f to Color(0xFFF5DF9A), 0.6f to Color(0xFFC79C3B), 1f to Color(0xFF7B5B17),
            center = Offset(-r * 0.025f, -r * 0.025f), radius = r * 0.095f,
        ),
        radius = r * 0.092f,
        center = Offset.Zero,
    )
    drawCircle(Color(0xFF1B1918), radius = r * 0.044f, center = Offset.Zero)
    drawCircle(Color(0xFFEBD07C), radius = r * 0.020f, center = Offset.Zero)
}
