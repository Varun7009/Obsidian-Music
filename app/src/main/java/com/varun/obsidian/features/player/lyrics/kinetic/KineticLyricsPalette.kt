package com.varun.obsidian.features.player.lyrics.kinetic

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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import com.varun.obsidian.core.components.extractMeshColors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@Immutable
data class KineticPalette(
    val accent: Color,
    val onAccent: Color,
    val secondaryGlow: Color,
    val outlineStroke: Color,
    val backdropTint: Color
) {
    companion object {
        val Default = KineticPalette(
            accent = Color(0xFFFF6EC7),
            onAccent = Color(0xFF0A0B0E),
            secondaryGlow = Color(0xFF8B1D68),
            outlineStroke = Color(0xFFFAD0EC),
            backdropTint = Color(0xFF1A0814)
        )
    }
}

/**
 * Normalizes extracted album swatches into a vibrant, readable [KineticPalette]
 * with guaranteed contrast between the solid accent box highlight and its cutout text.
 */
object KineticPaletteResolver {
    private const val MIN_CONTRAST_RATIO = 4.5
    private val DARK_INK = Color(0xFF090A0D)
    private val LIGHT_INK = Color(0xFFFFFFFF)

    fun fromMeshColors(meshColors: Array<Color>): KineticPalette {
        if (meshColors.isEmpty()) return KineticPalette.Default
        val primary = meshColors[0]
        val secondary = meshColors.getOrElse(1) { primary }
        val deepBase = meshColors.getOrElse(2) { primary }

        val accent = boostAccentColor(primary)
        val onAccent = pickContrastingInk(accent)
        val secondaryGlow = toneDownForGlow(secondary, fallback = accent)
        val outlineStroke = lerp(accent, LIGHT_INK, 0.45f)
        val backdropTint = createDeepBackdrop(deepBase, secondaryGlow)

        return KineticPalette(
            accent = accent,
            onAccent = onAccent,
            secondaryGlow = secondaryGlow,
            outlineStroke = outlineStroke,
            backdropTint = backdropTint
        )
    }

    internal fun pickContrastingInk(background: Color): Color {
        val bgLum = background.luminance()
        val darkContrast = contrastRatio(DARK_INK.luminance(), bgLum)
        val lightContrast = contrastRatio(LIGHT_INK.luminance(), bgLum)
        return when {
            darkContrast >= MIN_CONTRAST_RATIO && darkContrast >= lightContrast -> DARK_INK
            lightContrast >= MIN_CONTRAST_RATIO -> LIGHT_INK
            darkContrast >= lightContrast -> DARK_INK
            else -> LIGHT_INK
        }
    }

    internal fun boostAccentColor(raw: Color): Color {
        val (h, s, l) = toHsl(raw)
        // If monochrome / grayscale artwork, keep crisp luminous silver-white instead of injecting fake hue
        return if (s < 0.08f) {
            Color.hsl(0f, 0f, l.coerceIn(0.74f, 0.88f))
        } else {
            Color.hsl(h, s.coerceIn(0.62f, 0.96f), l.coerceIn(0.56f, 0.72f))
        }
    }

    private fun toneDownForGlow(raw: Color, fallback: Color): Color {
        var (h, s, l) = toHsl(raw)
        if (s < 0.06f) {
            val fb = toHsl(fallback)
            h = fb[0]; s = fb[1]; l = fb[2]
        }
        return Color.hsl(h, (s * 0.9f).coerceIn(0f, 0.85f), l.coerceIn(0.24f, 0.42f))
    }

    private fun createDeepBackdrop(raw: Color, accentFallback: Color): Color {
        var (h, s, l) = toHsl(raw)
        if (s < 0.06f) {
            val fb = toHsl(accentFallback)
            h = fb[0]; s = fb[1]; l = fb[2]
        }
        return Color.hsl(h, s.coerceAtMost(0.60f), l.coerceIn(0.05f, 0.13f))
    }

    private fun contrastRatio(lumA: Float, lumB: Float): Double {
        val lighter = max(lumA, lumB).toDouble()
        val darker = min(lumA, lumB).toDouble()
        return (lighter + 0.05) / (darker + 0.05)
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
fun rememberAnimatedKineticPalette(artworkUri: String?): KineticPalette {
    val context = LocalContext.current
    var target by remember { mutableStateOf(KineticPalette.Default) }

    LaunchedEffect(artworkUri) {
        if (artworkUri.isNullOrBlank()) {
            target = KineticPalette.Default
            return@LaunchedEffect
        }
        val mesh = extractMeshColors(context, artworkUri)
        if (mesh != null) {
            target = KineticPaletteResolver.fromMeshColors(mesh)
        }
    }

    val spec = tween<Color>(durationMillis = 720, easing = FastOutSlowInEasing)
    val accent by animateColorAsState(target.accent, spec, label = "kinetic_accent")
    val onAccent by animateColorAsState(target.onAccent, spec, label = "kinetic_on_accent")
    val secondaryGlow by animateColorAsState(target.secondaryGlow, spec, label = "kinetic_glow")
    val outlineStroke by animateColorAsState(target.outlineStroke, spec, label = "kinetic_outline")
    val backdropTint by animateColorAsState(target.backdropTint, spec, label = "kinetic_backdrop")

    return KineticPalette(
        accent = accent,
        onAccent = onAccent,
        secondaryGlow = secondaryGlow,
        outlineStroke = outlineStroke,
        backdropTint = backdropTint
    )
}
