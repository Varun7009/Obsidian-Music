package com.varun.obsidian.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.varun.obsidian.core.components.rememberElasticOverscrollFactory

val LocalForceDarkTheme = compositionLocalOf { false }

/** App chrome only. Album art and artist heroes still own their local washes. */
internal data class ObsidianPalette(
    val bgCanvas: Color,
    val bgSurface: Color,
    val bgSurfaceElevated: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val accentPrimary: Color,
    val accentMuted: Color,
    val onAccent: Color,
    val outline: Color,
)

internal val ObsidianLightPalette = ObsidianPalette(
    bgCanvas = Color.White, bgSurface = Color(0xFFF6F6F8), bgSurfaceElevated = Color(0xFFEEEEF2),
    textPrimary = Color(0xFF1C1D20), textSecondary = Color(0xFF50535D), textTertiary = Color(0xFF626772),
    accentPrimary = Color(0xFF494BB8), accentMuted = Color(0xFFE6E6FA), onAccent = Color.White,
    outline = Color(0xFFD5D6DE),
)
internal val ObsidianDarkPalette = ObsidianPalette(
    bgCanvas = Color(0xFF0B0B0F), bgSurface = Color(0xFF15151B), bgSurfaceElevated = Color(0xFF202028),
    textPrimary = Color(0xFFF5F5F8), textSecondary = Color(0xFFBCBEC8), textTertiary = Color(0xFF9E9FAB),
    accentPrimary = Color(0xFFB8B8FF), accentMuted = Color(0xFF2E2D55), onAccent = Color(0xFF191946),
    outline = Color(0xFF383842),
)
internal val LocalObsidianPalette = compositionLocalOf { ObsidianDarkPalette }
internal val MaterialTheme.obsidian: ObsidianPalette
    @Composable get() = LocalObsidianPalette.current

/** Bottom chrome metrics shared by layout, content clearance and player morph. */
internal object ObsidianLayout {
    val inset = 16.dp
    val gutter = 8.dp
    val section = 24.dp
    val row = 8.dp
    val touch = 48.dp
    val artworkSmall = 8.dp
    val artworkLarge = 12.dp
    val pill = 24.dp
    val tabRailHeight = 56.dp
    val playerHeight = 60.dp
    val playerArt = 40.dp
    val playerProgress = 2.dp
    val playerControlsEnd = 8.dp

    val compactHeight = 58.dp
    val classicMargin = 12.dp

    fun stackedDockHeight(railFraction: Float, compactFraction: Float): Dp {
        val rail = railFraction.coerceIn(0f, 1.04f)
        val compact = compactFraction.coerceIn(0f, 1f)
        return (playerHeight.value - 2f * compact +
            (tabRailHeight.value + gutter.value) * (1f - compact) * rail).dp
    }

    fun chromeClearance(systemInset: Dp, tabs: Boolean, player: Boolean, classic: Boolean = false, compact: Boolean = false): Dp =
        if ((classic || (compact && tabs && player)) && (tabs || player))
            systemInset + section + compactHeight + (if (classic) classicMargin else gutter)
        else
        systemInset + section + (if (tabs || player) gutter else 0.dp) +
            (if (tabs) tabRailHeight else 0.dp) + (if (tabs && player) gutter else 0.dp) +
            (if (player) playerHeight else 0.dp)
}
internal val LocalClassicMiniPlayerDock = compositionLocalOf { false }
internal val LocalBottomChromeClearance = compositionLocalOf { ObsidianLayout.section }

private fun ObsidianPalette.colorScheme(dark: Boolean): androidx.compose.material3.ColorScheme {
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = accentPrimary, onPrimary = onAccent, primaryContainer = accentMuted,
        onPrimaryContainer = textPrimary, secondary = accentPrimary, onSecondary = onAccent,
        secondaryContainer = accentMuted, onSecondaryContainer = textPrimary,
        tertiary = accentPrimary, onTertiary = onAccent, tertiaryContainer = accentMuted,
        onTertiaryContainer = textPrimary, background = bgCanvas, onBackground = textPrimary,
        surface = bgSurface, onSurface = textPrimary, surfaceVariant = bgSurfaceElevated,
        onSurfaceVariant = textSecondary, surfaceTint = Color.Transparent, outline = outline,
        outlineVariant = outline, surfaceDim = bgCanvas, surfaceBright = bgSurfaceElevated,
        surfaceContainerLowest = bgCanvas, surfaceContainerLow = bgSurface,
        surfaceContainer = bgSurface, surfaceContainerHigh = bgSurfaceElevated,
        surfaceContainerHighest = bgSurfaceElevated,
    )
}
private val LightColorScheme = ObsidianLightPalette.colorScheme(false)
private val DarkColorScheme = ObsidianDarkPalette.colorScheme(true)

@Composable
internal fun ObsidianArtworkTheme(onLightTint: (Color) -> Unit, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalDetailTintSink provides onLightTint, content = content)
}

@Composable
fun ObsidianTheme(
    darkTheme: Boolean = true,
    forceDarkTheme: Boolean = LocalForceDarkTheme.current,
    content: @Composable () -> Unit
) {
    val isDark = darkTheme || forceDarkTheme
    val colorScheme = if (isDark) DarkColorScheme else LightColorScheme

    val view = LocalView.current
    if (!view.isInEditMode) {
        DisposableEffect(view, isDark) {
            val activity = (view.context as? Activity) ?: generateSequence(view.context) {
                (it as? android.content.ContextWrapper)?.baseContext
            }.firstNotNullOfOrNull { it as? Activity }
            val window = activity?.window
            if (window != null) {
                window.statusBarColor = Color.Transparent.toArgb()
                window.navigationBarColor = Color.Transparent.toArgb()
                val insetsController = WindowCompat.getInsetsController(window, view)
                insetsController.isAppearanceLightStatusBars = !isDark
                insetsController.isAppearanceLightNavigationBars = !isDark
            }
            onDispose {}
        }
    }

    val overscrollFactory = rememberElasticOverscrollFactory()
    io.github.alexzhirkevich.cupertino.theme.CupertinoTheme(
        colorScheme = if (isDark) io.github.alexzhirkevich.cupertino.theme.darkColorScheme() else io.github.alexzhirkevich.cupertino.theme.lightColorScheme()
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = ObsidianTypography,
            shapes = ObsidianShapes
        ) {
            CompositionLocalProvider(
                LocalOverscrollFactory provides overscrollFactory,
                LocalObsidianPalette provides if (isDark) ObsidianDarkPalette else ObsidianLightPalette,
                content = content
            )
        }
    }
}

