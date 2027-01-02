package com.varun.obsidian.core.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.varun.obsidian.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Fluid per-triangle Skip (Next / Previous) button with
 * continuous conveyor motion and magnetic docking attachment bounce.
 *
 * For Next:
 * - Lead right triangle glides forward and shrinks from normal (1.0) down to 0 while fading out.
 * - Center traveling triangle glides smoothly from slot 0 to slot 1, overshooting slightly
 *   and bouncing into place as it attaches alongside the entering triangle.
 * - Entering triangle emerges at slot 0 from miniature (0.0) expanding to full size (1.0)
 *   and locking in sync with the docking bounce.
 *
 * For Previous:
 * - Lead left triangle glides backward and shrinks from normal (1.0) down to 0 while fading out.
 * - Center traveling triangle glides smoothly from slot 1 to slot 0, overshooting slightly
 *   and bouncing into place as it attaches alongside the entering triangle.
 * - Entering triangle emerges at slot 1 from miniature (0.0) expanding to full size (1.0)
 *   and locking in sync with the docking bounce.
 */
@Composable
fun ObsidianSkipButton(
    isNext: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconSize: Dp = 38.dp,
    tint: Color = Color.White,
    enabled: Boolean = true
) {
    val coroutineScope = rememberCoroutineScope()
    val anim = remember { Animatable(0f) }
    var animJob by remember { mutableStateOf<Job?>(null) }

    // Double-arrow aspect ratio: width=39, height=34.
    // Each single arrow viewport width=19.5149.
    val triangleWidth = iconSize * (19.5149f / 39f)
    val triangleHeight = iconSize * (34f / 39f)
    val slotSpacing = iconSize - triangleWidth

    Box(
        modifier = modifier
            .then(if (enabled) Modifier.pressableScale() else Modifier)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                onClick = {
                    onClick()
                    animJob?.cancel()
                    animJob = coroutineScope.launch {
                        anim.snapTo(0f)
                        anim.animateTo(
                            targetValue = 1f,
                            animationSpec = tween(
                                durationMillis = 470,
                                easing = CubicBezierEasing(0.20f, 0.0f, 0.20f, 1.0f)
                            )
                        )
                        anim.snapTo(0f)
                    }
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        // Inner Box keeps physical LTR coordinates so conveyor triangles align identically in RTL locales.
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr
        ) {
        Box(
            modifier = Modifier.size(width = iconSize, height = triangleHeight),
            contentAlignment = Alignment.CenterStart
        ) {
            val progress = anim.value

            // Exit timeline: 0.0 -> 0.45 (fades out gracefully early in flight)
            val tExit = (progress / 0.45f).coerceIn(0f, 1f)
            val scaleOut = (1f - tExit).coerceAtLeast(0.001f)
            val alphaOut = (1f - tExit).coerceIn(0f, 1f)

            // Emergence timeline: 0.10 -> 1.0 (emerges smoothly from 0.0 to 1.0)
            val tEnter = ((progress - 0.10f) / 0.90f).coerceIn(0f, 1f)
            val scaleIn = tEnter.coerceAtLeast(0.001f)
            val alphaIn = tEnter.coerceIn(0f, 1f)

            // Attachment bounce timeline: 0.65 -> 1.0 (when the 2nd triangle attaches to the 1st)
            val dockP = ((progress - 0.65f) / 0.35f).coerceIn(0f, 1f)
            val sinDock = kotlin.math.sin(dockP * Math.PI.toFloat())

            val dockOvershoot = if (progress > 0.65f) (sinDock * 2.2f).dp else 0.dp
            val scaleTravel = if (progress > 0.65f) {
                1.0f + 0.06f * sinDock
            } else {
                (1f - 0.06f * kotlin.math.sin((progress / 0.65f) * Math.PI.toFloat())).coerceIn(0.94f, 1f)
            }

            val dockInScale = if (progress > 0.65f) {
                (scaleIn + 0.04f * sinDock).coerceIn(0.001f, 1.05f)
            } else {
                scaleIn
            }
            val dockInShift = if (progress > 0.65f) (sinDock * 0.8f).dp else 0.dp

            if (isNext) {
                // Next: arrows flow to the right (▶ ▶)

                // 1. Exiting triangle (lead right): glides forward and shrinks to 0
                if (tExit < 1f) {
                    Box(
                        modifier = Modifier
                            .offset(x = slotSpacing + slotSpacing * 0.50f * tExit)
                            .size(width = triangleWidth, height = triangleHeight)
                            .graphicsLayer {
                                scaleX = scaleOut
                                scaleY = scaleOut
                                alpha = alphaOut
                                transformOrigin = TransformOrigin(0.5f, 0.5f)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_player_single_arrow),
                            contentDescription = null,
                            tint = tint,
                            modifier = Modifier.size(width = triangleWidth, height = triangleHeight)
                        )
                    }
                }

                // 2. Traveling triangle (2nd triangle): glides from slot 0 to slot 1, executing the docking bounce on attachment
                Box(
                    modifier = Modifier
                        .offset(x = (slotSpacing * progress) + dockOvershoot)
                        .size(width = triangleWidth, height = triangleHeight)
                        .graphicsLayer {
                            scaleX = scaleTravel
                            scaleY = scaleTravel
                            transformOrigin = TransformOrigin(0.5f, 0.5f)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_player_single_arrow),
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(width = triangleWidth, height = triangleHeight)
                    )
                }

                // 3. Entering triangle: emerges behind traveling triangle, settling in lockstep with the attachment bounce
                if (tEnter > 0f) {
                    Box(
                        modifier = Modifier
                            .offset(x = (-slotSpacing * 0.20f * (1f - tEnter)) - dockInShift)
                            .size(width = triangleWidth, height = triangleHeight)
                            .graphicsLayer {
                                scaleX = dockInScale
                                scaleY = dockInScale
                                alpha = alphaIn
                                transformOrigin = TransformOrigin(0.5f, 0.5f)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_player_single_arrow),
                            contentDescription = "Next",
                            tint = tint,
                            modifier = Modifier.size(width = triangleWidth, height = triangleHeight)
                        )
                    }
                }
            } else {
                // Previous: arrows flow to the left (◀ ◀)

                // 1. Exiting triangle (lead left): glides left and shrinks to 0
                if (tExit < 1f) {
                    Box(
                        modifier = Modifier
                            .offset(x = -slotSpacing * 0.50f * tExit)
                            .size(width = triangleWidth, height = triangleHeight)
                            .graphicsLayer {
                                scaleX = scaleOut
                                scaleY = scaleOut
                                alpha = alphaOut
                                transformOrigin = TransformOrigin(0.5f, 0.5f)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_player_single_arrow_left),
                            contentDescription = null,
                            tint = tint,
                            modifier = Modifier.size(width = triangleWidth, height = triangleHeight)
                        )
                    }
                }

                // 2. Traveling triangle (2nd triangle): glides from slot 1 left into slot 0, executing the docking bounce on attachment
                Box(
                    modifier = Modifier
                        .offset(x = (slotSpacing * (1f - progress)) - dockOvershoot)
                        .size(width = triangleWidth, height = triangleHeight)
                        .graphicsLayer {
                            scaleX = scaleTravel
                            scaleY = scaleTravel
                            transformOrigin = TransformOrigin(0.5f, 0.5f)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_player_single_arrow_left),
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(width = triangleWidth, height = triangleHeight)
                    )
                }

                // 3. Entering triangle: emerges behind traveling triangle, settling in lockstep with the attachment bounce
                if (tEnter > 0f) {
                    Box(
                        modifier = Modifier
                            .offset(x = (slotSpacing + slotSpacing * 0.20f * (1f - tEnter)) + dockInShift)
                            .size(width = triangleWidth, height = triangleHeight)
                            .graphicsLayer {
                                scaleX = dockInScale
                                scaleY = dockInScale
                                alpha = alphaIn
                                transformOrigin = TransformOrigin(0.5f, 0.5f)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_player_single_arrow_left),
                            contentDescription = "Previous",
                            tint = tint,
                            modifier = Modifier.size(width = triangleWidth, height = triangleHeight)
                        )
                    }
                }
            }
        }
        }
    }
}
