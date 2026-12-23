package com.varun.obsidian.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

/** Theme-aware neutral colors for existing application chrome. Media scrims stay independent. */
internal object ObsidianChrome {
    var lightMode by mutableStateOf(false)
    val background: Color get() = if (lightMode) lightBase else ObsidianDarkPalette.bgCanvas
    val ink: Color get() = if (lightMode) lightInk else ObsidianDarkPalette.textPrimary
    fun neutral(dark: Color, light: Color): Color = if (lightMode) light else dark
    val lightDockStabilizer get() = lightBase.copy(alpha = 0.86f)
    val lightBase = ObsidianLightPalette.bgCanvas
    val lightInk = ObsidianLightPalette.textPrimary
    val lightMuted = ObsidianLightPalette.textSecondary
    val lightRaised = ObsidianLightPalette.bgSurfaceElevated
    val lightCategoryLabelScrim get() = Color.Black.copy(alpha = 0.56f)
    val detailInk: Color get() = neutral(Color.White, lightInk)
    val detailControlFill: Color get() = neutral(Color.White.copy(alpha = 0.14f), Color.Black.copy(alpha = 0.065f))
    fun detailWash(artwork: Color): Color {
        val srgb = artwork.convert(androidx.compose.ui.graphics.colorspace.ColorSpaces.Srgb)
        fun channel(base: Float, tint: Float): Float = base * 0.90f + tint.coerceIn(0f, 1f) * 0.10f
        return Color(
            red = channel(lightBase.red, srgb.red),
            green = channel(lightBase.green, srgb.green),
            blue = channel(lightBase.blue, srgb.blue)
        )
    }
    val lightLibrarySelection get() = lightRaised

    val primaryButton: Color get() = primaryButtonColor(lightMode)
    val onPrimaryButton: Color get() = onPrimaryButtonColor(lightMode)
    val selectedDock: Color get() = if (lightMode) Color.Black else Color.White
    val unselectedDock: Color get() = neutral(ObsidianDarkPalette.textSecondary, lightMuted)
    val headerSurface: Color get() = neutral(ObsidianDarkPalette.bgSurfaceElevated, lightRaised)

    fun lightMiniPlayerTransition(light: Boolean, progress: Float): Boolean = light && progress < 0.24f

    /**
     * Smooth 0..1 blend from light-mode pill ink (0 = black) to full-screen player ink (1 = white).
     * Holds 0f while the morph surface is still pure pill color, then interpolates in lockstep with
     * the full-screen gradient fade-in (0.40f..0.87f) so buttons never snap color abruptly.
     */
    fun morphInkProgress(light: Boolean, progress: Float): Float {
        if (!light) return 1f
        val raw = ((progress - 0.40f) / (0.78f - 0.40f)).coerceIn(0f, 1f)
        return raw * raw * (3f - 2f * raw)
    }

    /** Exact resting surface color of the mini player / tabs pill for zero-shift morph handoff. */
    fun exactPillSurfaceColor(light: Boolean, detailTint: Color = Color.Unspecified): Color =
        if (light) detailTint.takeUnless { it == Color.Unspecified } ?: lightBase else Color(0xFF08080A)

    fun exactPillBorderBrush(light: Boolean): androidx.compose.ui.graphics.Brush =
        if (light) {
            androidx.compose.ui.graphics.Brush.linearGradient(
                listOf(Color.White.copy(alpha = 0.92f), lightInk.copy(alpha = 0.105f))
            )
        } else {
            androidx.compose.ui.graphics.Brush.linearGradient(
                listOf(Color.White.copy(alpha = 0.12f), Color.White.copy(alpha = 0.02f))
            )
        }

    fun primaryButtonColor(light: Boolean): Color = if (light) Color.Black else Color.White
    fun onPrimaryButtonColor(light: Boolean): Color = if (light) Color.White else Color.Black
    fun artworkWash(dark: Color): Color =
        if (lightMode) androidx.compose.ui.graphics.lerp(dark, background, 0.90f) else dark
    val muted: Color get() = if (lightMode) lightMuted else Color.Gray
}

internal val LocalDetailTintSink = compositionLocalOf<(Color) -> Unit> { {} }
internal val LocalMiniPlayerDetailTint = compositionLocalOf { Color.Unspecified }

@Composable
internal fun ReportLightDetailTint(color: Color) {
    val report = LocalDetailTintSink.current
    if (ObsidianChrome.lightMode) SideEffect { report(color) }
}
