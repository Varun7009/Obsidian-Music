package com.varun.obsidian.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.varun.obsidian.core.components.pressableScale
import com.varun.obsidian.core.components.tapHapticClickable
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import com.varun.obsidian.core.ui.backdropEffect

/**
 * CompositionLocal providing the ambient [HazeState] from the nearest screen root or visual backdrop.
 * Allows any nested [FrostedGlassBox] or glass modifier to automatically bind to backdrop blur by default.
 */
val LocalHazeState = compositionLocalOf<HazeState?> { null }

/**
 * A physical frosted glass container with specular sheen optics and isolated layer architecture.
 *
 * Guarantees:
 * 1. Foreground content (text, icons) is drawn in a dedicated crisp layer and can NEVER be blurred.
 * 2. Background is 100% strictly matched to [shape] with zero rectangular shader bleeding.
 * 3. Optical specular sheen gradient and hairline prism rim give an authentic cut-glass look.
 * 4. Zero polygon mesh shadow artifacts (eliminates hardware elevation shadow tessellation glitches).
 * 5. Automatically binds to [LocalHazeState.current] by default for authentic live backdrop blur.
 * 6. Fluid pressable scale response on touch.
 */
@Composable
fun FrostedGlassBox(
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    backgroundColor: Color = Color.White.copy(alpha = 0.16f),
    borderColor: Color = Color.White.copy(alpha = 0.22f),
    borderWidth: Dp = 1.dp,
    blurRadius: Dp = 20.dp,
    elevation: Dp = 0.dp,
    hazeState: HazeState? = LocalHazeState.current,
    useSpecularSheen: Boolean = true,
    onClick: (() -> Unit)? = null,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.() -> Unit
) {
    val hazeStyle = remember(blurRadius, backgroundColor) {
        HazeStyle(
            blurRadius = blurRadius,
            backgroundColor = backgroundColor,
            tint = HazeTint(Color.White.copy(alpha = 0.08f)),
            noiseFactor = 0f
        )
    }

    val backgroundBrush = remember(backgroundColor, useSpecularSheen) {
        if (useSpecularSheen) {
            val topAlpha = (backgroundColor.alpha * 1.35f).coerceAtMost(1f)
            val botAlpha = (backgroundColor.alpha * 0.70f).coerceAtLeast(0f)
            Brush.verticalGradient(
                listOf(
                    backgroundColor.copy(alpha = topAlpha),
                    backgroundColor.copy(alpha = botAlpha)
                )
            )
        } else {
            Brush.verticalGradient(listOf(backgroundColor, backgroundColor))
        }
    }

    val borderBrush = remember(borderColor, useSpecularSheen) {
        if (useSpecularSheen && borderColor != Color.Transparent) {
            val topAlpha = (borderColor.alpha * 1.40f).coerceAtMost(1f)
            val botAlpha = (borderColor.alpha * 0.55f).coerceAtLeast(0f)
            Brush.verticalGradient(
                listOf(
                    borderColor.copy(alpha = topAlpha),
                    borderColor.copy(alpha = botAlpha)
                )
            )
        } else {
            Brush.verticalGradient(listOf(borderColor, borderColor))
        }
    }

    Box(
        modifier = modifier
            .clip(shape)
            .then(
                if (onClick != null) {
                    Modifier
                        .pressableScale(0.96f, hapticsEnabled = false)
                        .tapHapticClickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onClick
                        )
                } else Modifier
            ),
        contentAlignment = contentAlignment
    ) {
        // 1. ISOLATED BACKGROUND LAYER (Blurred & strictly matched to shape)
        Box(
            modifier = Modifier
                .matchParentSize()
                .then(
                    if (hazeState != null) {
                        Modifier
                            .backdropEffect(state = hazeState, style = hazeStyle)
                            .background(backgroundBrush, shape)
                    } else {
                        // High quality frosted optical fallback when no HazeState is active:
                        // Richer translucent base so it never renders as an empty transparent hole
                        Modifier
                            .background(Color(0xFF1E222D).copy(alpha = 0.60f), shape)
                            .background(backgroundBrush, shape)
                    }
                )
                .then(
                    if (borderWidth > 0.dp && borderColor != Color.Transparent) {
                        Modifier.border(borderWidth, borderBrush, shape)
                    } else Modifier
                )
        )

        // 2. ISOLATED FOREGROUND CONTENT LAYER (Always crisp, sharp, unblurred)
        content()
    }
}
