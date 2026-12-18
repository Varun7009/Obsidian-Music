package com.varun.obsidian.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import com.varun.obsidian.core.ui.backdropEffect

/**
 * Renders an authentic Frosted Liquid Glass surface:
 * 1. Physical depth elevation with soft ambient and spot drop shadows
 * 2. Real-time frosted backdrop blur via Haze with deep Gaussian diffusion (32.dp)
 * 3. Frosted translucent base veil so the glass never appears as a clear transparent hole
 * 4. Specular surface sheen gradient simulating directional overhead light
 * 5. Crisp multi-stop directional specular reflection rim border
 */
@Composable
fun Modifier.frostedLiquidGlass(
    shape: Shape,
    tint: Color = Color.White,
    baseColor: Color = Color(0xFF1E222D),
    hazeState: HazeState? = null,
    elevation: Dp = 0.dp,
    borderWidth: Dp = 1.dp,
    blurRadius: Dp = 32.dp,
    frostedOpacity: Float = 0.60f,
    rimAlphaTop: Float = 0.70f,
    rimAlphaBottom: Float = 0.16f,
): Modifier {
    val rimBrush = remember(rimAlphaTop, rimAlphaBottom) {
        Brush.linearGradient(
            0.0f to Color.White.copy(alpha = rimAlphaTop),
            0.5f to Color.White.copy(alpha = rimAlphaBottom),
            1.0f to Color.White.copy(alpha = rimAlphaTop * 0.75f),
        )
    }

    val specularSheenGradient = remember(tint) {
        Brush.verticalGradient(
            0.0f to tint.copy(alpha = 0.24f),
            0.45f to tint.copy(alpha = 0.12f),
            1.0f to tint.copy(alpha = 0.04f),
        )
    }

    val hazeStyle = remember(baseColor, tint, blurRadius, frostedOpacity) {
        HazeStyle(
            blurRadius = blurRadius,
            backgroundColor = baseColor.copy(alpha = frostedOpacity),
            tint = HazeTint(tint.copy(alpha = 0.12f)),
            noiseFactor = 0.05f
        )
    }

    return this
        .then(
            if (elevation > 0.dp) {
                Modifier.shadow(
                    elevation = elevation,
                    shape = shape,
                    ambientColor = Color.Black.copy(alpha = 0.40f),
                    spotColor = Color.Black.copy(alpha = 0.60f),
                )
            } else {
                Modifier
            }
        )
        .clip(shape)
        .then(
            if (hazeState != null) {
                Modifier
                    .background(baseColor.copy(alpha = frostedOpacity * 0.75f))
                    .backdropEffect(
                        state = hazeState,
                        style = hazeStyle,
                    )
            } else {
                Modifier.background(baseColor.copy(alpha = frostedOpacity))
            }
        )
        .background(brush = specularSheenGradient, shape = shape)
        .border(width = borderWidth, brush = rimBrush, shape = shape)
}
