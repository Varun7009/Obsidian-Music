package com.varun.obsidian.core.components

import com.varun.obsidian.theme.ObsidianChrome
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
    val dirSign = if (androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl) -1f else 1f

    if (ObsidianChrome.lightMode) {
        // One stable opaque layer during rest, drag and settle. Avoid a threshold-gated
        // shadow/rim over frosted glass, which flashes when lift reaches zero.
        Box(
            modifier = modifier
                .fillMaxHeight()
                .fillMaxWidth(1f / validItemCount)
                .graphicsLayer {
                    translationX = dirSign * size.width * motion.position
                    scaleX = (1f + 0.035f * motion.liftX) * (1f + 0.65f * motion.deviation)
                    scaleY = (1f + 0.035f * motion.liftY) * (1f - 0.65f * motion.deviation)
                }
                .shadow(2.dp, CircleShape, ambientColor = Color(0x24171920), spotColor = Color(0x28171920))
                .clip(CircleShape)
                .background(Brush.verticalGradient(listOf(Color(0xFFF2F3F6), Color(0xFFE6E8EE))))
                .border(
                    0.75.dp,
                    Brush.verticalGradient(listOf(Color.White, Color(0xFFC9CDD7))),
                    CircleShape
                )
        )
        return
    }

    Box(
        modifier = modifier
            .fillMaxHeight()
            .fillMaxWidth(1f / validItemCount)
            .graphicsLayer {
                // Translation across tabs in tab coordinates (mirrored cleanly for RTL)
                translationX = dirSign * size.width * motion.position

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
