package com.varun.obsidian.core.components


import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import com.varun.obsidian.R
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalAnimationApi::class)
@Composable
fun PlayPauseButton(
    isPlaying: Boolean,
    isBuffering: Boolean,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    iconSize: Dp = 24.dp,
    tint: Color = Color.White,
    circleBackgroundColor: Color? = null,
    pressable: Boolean = false
) {
    val transition = updateTransition(targetState = isBuffering, label = "PlayPauseBuffering")

    val iconAlpha by transition.animateFloat(
        transitionSpec = { tween(250, easing = FastOutSlowInEasing) },
        label = "icon_alpha"
    ) { buffering -> if (buffering) 0f else 1f }

    val loaderAlpha by transition.animateFloat(
        transitionSpec = { tween(250, easing = FastOutSlowInEasing) },
        label = "loader_alpha"
    ) { buffering -> if (buffering) 1f else 0f }

    val iconScale by transition.animateFloat(
        transitionSpec = { tween(300, easing = FastOutSlowInEasing) },
        label = "icon_scale"
    ) { buffering -> if (buffering) 0.6f else 1f }

    val loaderScale by transition.animateFloat(
        transitionSpec = { tween(300, easing = FastOutSlowInEasing) },
        label = "loader_scale"
    ) { buffering -> if (buffering) 1f else 0.6f }

    Box(
        modifier = modifier
            .then(
                if (pressable) {
                    Modifier.pressableScale(enabled = enabled)
                } else Modifier
            )
            .then(
                if (circleBackgroundColor != null) {
                    // Draw circle backdrop directly on PlayPauseButton's own DrawScope so circle + symbol form one atomic element.
                    Modifier.drawBehind {
                        drawCircle(color = circleBackgroundColor)
                    }
                } else Modifier
            )
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = enabled,
                        onClick = onClick
                    )
                } else Modifier
            ),
        contentAlignment = Alignment.Center
    ) {
        if (iconAlpha > 0f) {
            Box(
                modifier = Modifier
                    .size(iconSize)
                    .graphicsLayer {
                        scaleX = iconScale
                        scaleY = iconScale
                        alpha = iconAlpha
                    },
                contentAlignment = Alignment.Center
            ) {
                AnimatedContent(
                    targetState = isPlaying,
                    transitionSpec = {
                        val enterSpec = spring<Float>(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = 450f
                        )
                        val enterFadeSpec = tween<Float>(durationMillis = 260, easing = FastOutSlowInEasing)
                        val exitSpec = tween<Float>(durationMillis = 200, easing = FastOutSlowInEasing)

                        (scaleIn(initialScale = 0.40f, animationSpec = enterSpec) + fadeIn(animationSpec = enterFadeSpec)) togetherWith
                        (scaleOut(targetScale = 0.40f, animationSpec = exitSpec) + fadeOut(animationSpec = exitSpec))
                    },
                    label = "PlayPauseAnim"
                ) { playing ->
                    Icon(
                        painter = painterResource(if (playing) R.drawable.ic_player_pause else R.drawable.ic_player_play),
                        contentDescription = if (playing) "Pause" else "Play",
                        tint = tint,
                        modifier = Modifier.size(iconSize)
                    )
                }
            }
        }

        if (loaderAlpha > 0f) {
            PulseLoader(
                color = tint,
                modifier = Modifier
                    .size(iconSize)
                    .graphicsLayer {
                        scaleX = loaderScale
                        scaleY = loaderScale
                        alpha = loaderAlpha
                    }
            )
        }
    }
}
