package com.varun.obsidian.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.varun.obsidian.core.components.rememberElasticOverscrollFactory

val LocalForceDarkTheme = compositionLocalOf { false }

private val LightColorScheme = lightColorScheme(
    primary = MoltenOrange,
    onPrimary = SurfaceLight0,
    primaryContainer = AccentLight,
    onPrimaryContainer = AccentDark,
    secondary = MoltenOrangeAlt,
    background = SurfaceLight0,
    onBackground = TextPrimaryLight,
    surface = SurfaceLight0,
    onSurface = TextPrimaryLight,
    surfaceVariant = SurfaceLight1,
    onSurfaceVariant = TextSecondaryLight,
    error = ErrorRed,
    onError = SurfaceLight0,
    outline = DividerLight,
    surfaceTint = MoltenOrange
)

private val DarkColorScheme = darkColorScheme(
    primary = MoltenOrange,
    onPrimary = TextPrimaryDark,
    primaryContainer = AccentDark,
    onPrimaryContainer = AccentLight,
    secondary = MoltenOrangeAlt,
    background = Surface0,
    onBackground = TextPrimaryDark,
    surface = Surface1,
    onSurface = TextPrimaryDark,
    surfaceVariant = Surface2,
    onSurfaceVariant = TextSecondaryDark,
    error = ErrorRed,
    onError = TextPrimaryDark,
    outline = BorderDark,
    surfaceTint = MoltenOrange
)

@Composable
fun ObsidianTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    forceDarkTheme: Boolean = LocalForceDarkTheme.current,
    content: @Composable () -> Unit
) {
    val isDark = true
    val colorScheme = DarkColorScheme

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
        colorScheme = io.github.alexzhirkevich.cupertino.theme.darkColorScheme()
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = ObsidianTypography,
            shapes = ObsidianShapes
        ) {
            CompositionLocalProvider(
                LocalOverscrollFactory provides overscrollFactory,
                content = content
            )
        }
    }
}

