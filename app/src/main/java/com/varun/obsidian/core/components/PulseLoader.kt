package com.varun.obsidian.core.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt

@Composable
fun PulseLoader(
    modifier: Modifier = Modifier,
    color: Color = Color.White
) {
    val infiniteTransition = rememberInfiniteTransition(label = "pulse_loader")

    Box(
        modifier = modifier,
        contentAlignment = Alignment.BottomCenter
    ) {
        // First Circle (No delay)
        PulseCircle(
            infiniteTransition = infiniteTransition,
            delayMillis = 0,
            color = color
        )
        
        // Second Circle (1s delay)
        PulseCircle(
            infiniteTransition = infiniteTransition,
            delayMillis = 1000,
            color = color
        )
    }
}

@Composable
private fun PulseCircle(
    infiniteTransition: InfiniteTransition,
    delayMillis: Int,
    color: Color
) {
    val scale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = keyframes {
                durationMillis = 2000
                1f at 0
                1f at 1000 with FastOutSlowInEasing
                0f at 2000
            },
            repeatMode = RepeatMode.Restart,
            initialStartOffset = StartOffset(delayMillis)
        ),
        label = "pulse_scale"
    )

    val translateY by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = -0.76f, // Relative to parent height, matching CSS (64px translate inside 84px container)
        animationSpec = infiniteRepeatable(
            animation = keyframes {
                durationMillis = 2000
                0f at 0
                0f at 1000 with FastOutSlowInEasing
                -0.76f at 2000
            },
            repeatMode = RepeatMode.Restart,
            initialStartOffset = StartOffset(delayMillis)
        ),
        label = "pulse_translate"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                // Base size matching 64/84 ratio
                scaleX = scale * 0.76f
                scaleY = scale * 0.76f
                translationY = size.height * translateY
            }
            .clip(CircleShape)
            .background(color)
    )
}
