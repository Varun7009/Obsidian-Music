package com.varun.obsidian.features.player.lyrics.timeline

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import com.varun.obsidian.core.components.extractMeshColors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@Immutable
data class TimelinePalette(
    val accentStart: Color,
    val accentEnd: Color,
    val accentTertiary: Color,
    val nodeRing: Color,
    val nodeCore: Color,
    val haloGlow: Color,
    val ambientWashTop: Color,
    val ambientWashBottom: Color
) {
    companion object {
        val Default = TimelinePalette(
            accentStart = Color(0xFFFF3B8B),
            accentEnd = Color(0xFF47F57A),
            accentTertiary = Color(0xFF4AD2FF),
            nodeRing = Color(0xFF69FF96),
            nodeCore = Color(0xFF0A0D10),
            haloGlow = Color(0xFF39D97A),
            ambientWashTop = Color(0xFF14111E),
            ambientWashBottom = Color(0xFF07090D)
        )
    }
}

object TimelinePaletteResolver {
    fun fromMeshColors(meshColors: Array<Color>): TimelinePalette {
        if (meshColors.isEmpty()) return TimelinePalette.Default
        val c0 = meshColors[0]
        val c1 = meshColors.getOrElse(1) { c0 }
        val c2 = meshColors.getOrElse(2) { c1 }

        val chromaticPool = meshColors.filter { toHsl(it)[1] >= 0.10f }
        if (chromaticPool.isEmpty()) {
            val washTop = createDeepTint(c2, fallback = c0, minL = 0.05f, maxL = 0.11f)
            val washBottom = createDeepTint(c0, fallback = c2, minL = 0.03f, maxL = 0.07f)
            return TimelinePalette(
                accentStart = Color.hsl(0f, 0f, 0.58f),
                accentEnd = Color.hsl(0f, 0f, 0.84f),
                accentTertiary = Color.hsl(0f, 0f, 0.72f),
                nodeRing = Color.White,
                nodeCore = Color(0xFF090B0F),
                haloGlow = Color(0xFFDCE2ED),
                ambientWashTop = washTop,
                ambientWashBottom = washBottom
            )
        }

        val backdropHsl = toHsl(c0)
        val hasNonYellow = chromaticPool.any { toHsl(it)[0] !in 38f..66f }
        // Prefer rich contrasting chromatic swatches while avoiding tiny yellow cover-title bias on multi-color art
        val ranked = chromaticPool.sortedByDescending { swatch ->
            val hsl = toHsl(swatch)
            val hueDistFromBackdrop = abs(hsl[0] - backdropHsl[0]).let { min(it, 360f - it) }
            val contrastBonus = (hueDistFromBackdrop / 180f) * 0.45f
            val midLightBonus = 1f - abs(hsl[2] - 0.52f)
            val yellowTextPenalty = if (hasNonYellow && hsl[0] in 38f..66f) 0.40f else 0f
            hsl[1] * 0.65f + midLightBonus * 0.35f + contrastBonus - yellowTextPenalty
        }

        val rawEnd = ranked.firstOrNull() ?: c0
        val rawStart = ranked.drop(1).firstOrNull { cand ->
            val h1 = toHsl(cand)[0]
            val h2 = toHsl(rawEnd)[0]
            abs(h1 - h2).let { min(it, 360f - it) } >= 34f
        } ?: ranked.getOrElse(1) { c1 }

        val endColor = boostVibrant(rawEnd, targetMinL = 0.64f, targetMaxL = 0.78f)
        val startCandidate = boostVibrant(rawStart, targetMinL = 0.60f, targetMaxL = 0.76f)
        val startColor = ensureGradientContrast(startCandidate, endColor)

        val endHsl = toHsl(endColor)
        val startHsl = toHsl(startColor)
        val rawTertiary = ranked.firstOrNull { cand ->
            val h = toHsl(cand)[0]
            val dEnd = abs(h - endHsl[0]).let { min(it, 360f - it) }
            val dStart = abs(h - startHsl[0]).let { min(it, 360f - it) }
            dEnd >= 42f && dStart >= 42f
        }
        val tertiaryColor = if (rawTertiary != null) {
            boostVibrant(rawTertiary, targetMinL = 0.62f, targetMaxL = 0.78f)
        } else {
            androidx.compose.ui.graphics.lerp(endColor, Color.White, 0.28f)
        }

        val nodeRing = Color.hsl(endHsl[0], (endHsl[1] * 0.94f).coerceIn(0f, 1f), min(0.92f, endHsl[2] + 0.18f))
        val haloGlow = Color.hsl(endHsl[0], (endHsl[1] * 0.96f).coerceIn(0f, 1f), 0.64f)

        val washTop = createDeepTint(c2, fallback = rawEnd, minL = 0.05f, maxL = 0.12f)
        val washBottom = createDeepTint(c0, fallback = c2, minL = 0.03f, maxL = 0.08f)

        return TimelinePalette(
            accentStart = startColor,
            accentEnd = endColor,
            accentTertiary = tertiaryColor,
            nodeRing = nodeRing,
            nodeCore = Color(0xFF090B0F),
            haloGlow = haloGlow,
            ambientWashTop = washTop,
            ambientWashBottom = washBottom
        )
    }

    private fun boostVibrant(raw: Color, targetMinL: Float, targetMaxL: Float): Color {
        val (h, s, l) = toHsl(raw)
        return if (s < 0.08f) {
            Color.hsl(0f, 0f, l.coerceIn(0.76f, 0.90f))
        } else {
            Color.hsl(h, s.coerceIn(0.82f, 1.0f), l.coerceIn(targetMinL, targetMaxL))
        }
    }

    private fun ensureGradientContrast(start: Color, end: Color): Color {
        val sHsl = toHsl(start)
        val eHsl = toHsl(end)
        if (eHsl[1] < 0.08f) {
            return Color.hsl(0f, 0f, 0.58f)
        }
        val hueDiff = abs(sHsl[0] - eHsl[0]).let { min(it, 360f - it) }
        val lumDiff = abs(start.luminance() - end.luminance())
        return if (hueDiff < 54f && lumDiff < 0.18f) {
            Color.hsl(eHsl[0], eHsl[1], (eHsl[2] - 0.12f).coerceIn(0.52f, 0.68f))
        } else start
    }

    private fun createDeepTint(raw: Color, fallback: Color, minL: Float, maxL: Float): Color {
        var (h, s, l) = toHsl(raw)
        if (s < 0.06f) {
            val fb = toHsl(fallback)
            h = fb[0]; s = fb[1]; l = fb[2]
        }
        return Color.hsl(h, s.coerceAtMost(0.55f), l.coerceIn(minL, maxL))
    }

    private fun toHsl(color: Color): FloatArray {
        val r = color.red
        val g = color.green
        val b = color.blue
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val d = maxC - minC
        val l = (maxC + minC) / 2f
        val s = if (d == 0f) 0f else d / (1f - abs(2f * l - 1f)).coerceAtLeast(1e-5f)
        val h = when {
            d == 0f -> 0f
            maxC == r -> 60f * (((g - b) / d) % 6f)
            maxC == g -> 60f * (((b - r) / d) + 2f)
            else -> 60f * (((r - g) / d) + 4f)
        }.let { if (it < 0f) it + 360f else it }
        return floatArrayOf(h.coerceIn(0f, 360f), s.coerceIn(0f, 1f), l.coerceIn(0f, 1f))
    }
}

@Composable
fun rememberAnimatedTimelinePalette(artworkUri: String?): TimelinePalette {
    val context = LocalContext.current
    var target by remember { mutableStateOf(TimelinePalette.Default) }

    LaunchedEffect(artworkUri) {
        if (artworkUri.isNullOrBlank()) {
            target = TimelinePalette.Default
            return@LaunchedEffect
        }
        val mesh = extractMeshColors(context, artworkUri)
        target = mesh?.let(TimelinePaletteResolver::fromMeshColors) ?: TimelinePalette.Default
    }

    val spec = tween<Color>(durationMillis = 720, easing = FastOutSlowInEasing)
    val accentStart by animateColorAsState(target.accentStart, spec, label = "tl_accent_start")
    val accentEnd by animateColorAsState(target.accentEnd, spec, label = "tl_accent_end")
    val accentTertiary by animateColorAsState(target.accentTertiary, spec, label = "tl_accent_tertiary")
    val nodeRing by animateColorAsState(target.nodeRing, spec, label = "tl_node_ring")
    val nodeCore by animateColorAsState(target.nodeCore, spec, label = "tl_node_core")
    val haloGlow by animateColorAsState(target.haloGlow, spec, label = "tl_halo_glow")
    val ambientWashTop by animateColorAsState(target.ambientWashTop, spec, label = "tl_wash_top")
    val ambientWashBottom by animateColorAsState(target.ambientWashBottom, spec, label = "tl_wash_bottom")

    return TimelinePalette(
        accentStart = accentStart,
        accentEnd = accentEnd,
        accentTertiary = accentTertiary,
        nodeRing = nodeRing,
        nodeCore = nodeCore,
        haloGlow = haloGlow,
        ambientWashTop = ambientWashTop,
        ambientWashBottom = ambientWashBottom
    )
}
