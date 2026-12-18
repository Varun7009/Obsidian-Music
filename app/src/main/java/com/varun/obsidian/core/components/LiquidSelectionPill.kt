package com.varun.obsidian.core.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

/**
 * Liquid Selection Pill for the bottom navigation bar.
 *
 * Implements a fluid, physics-driven translucent selection pill:
 * - Resting State: Sleek, dark glass highlight pill with subtle primary accent gradient.
 * - Lifted / Dragging State: Inflated liquid droplet that expands past resting bounds,
 *   stretches and squashes dynamically with movement acceleration, and displays an illuminated
 *   specular rim and contact shadow.
 */
@Composable
fun LiquidSelectionPill(
    motion: LiquidPillMotion,
    itemCount: Int,
    modifier: Modifier = Modifier
) {
    val validItemCount = itemCount.coerceAtLeast(1)

    Box(
        modifier = modifier
            .fillMaxHeight()
            .fillMaxWidth(1f / validItemCount)
            .graphicsLayer {
                // Translation across tabs in tab coordinates
                translationX = size.width * motion.position

                // Liquid deformation:
                // liftX and liftY expand the pill outward on touch/travel
                // deviation applies acceleration-driven squash/stretch along movement direction
                val liftScaleX = 1f + 0.08f * motion.liftX
                val liftScaleY = 1f + 0.08f * motion.liftY

                scaleX = liftScaleX * (1f + motion.deviation)
                scaleY = liftScaleY * (1f - motion.deviation)
            }
            .then(
                if (motion.liquidPresence > 0.01f) {
                    Modifier.shadow(
                        elevation = 8.dp * motion.liquidPresence,
                        shape = CircleShape,
                        spotColor = Color.Black.copy(alpha = 0.40f * motion.liquidPresence),
                        ambientColor = Color.Black.copy(alpha = 0.35f * motion.liquidPresence)
                    )
                } else Modifier
            )
            .clip(CircleShape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.13f + 0.07f * motion.liquidPresence),
                        Color.White.copy(alpha = 0.08f + 0.04f * motion.liquidPresence)
                    )
                )
            )
            .then(
                if (motion.liquidPresence > 0.02f) {
                    Modifier.border(
                        width = 0.75.dp,
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.24f * motion.liquidPresence),
                                Color.White.copy(alpha = 0.06f * motion.liquidPresence),
                                Color.Transparent
                            )
                        ),
                        shape = CircleShape
                    )
                } else Modifier
            )
    )
}
