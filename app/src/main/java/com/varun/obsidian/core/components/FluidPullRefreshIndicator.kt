package com.varun.obsidian.core.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material.pullrefresh.PullRefreshState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterialApi::class)
@Composable
fun FluidPullRefreshIndicator(
    refreshing: Boolean,
    state: PullRefreshState,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    lightBackground: Boolean = false
) {
    val rawProgress = state.progress.coerceIn(0f, 1.5f)

    // Smooth drop animation: follows finger when dragging, stays at resting drop when refreshing, springs away when done
    val dropProgress by animateFloatAsState(
        targetValue = if (refreshing) 1f else rawProgress.coerceAtMost(1f),
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "pull_drop_progress"
    )

    val visibilityAlpha by animateFloatAsState(
        targetValue = if (refreshing || rawProgress > 0.05f) 1f else 0f,
        animationSpec = tween(durationMillis = 180, easing = LinearEasing),
        label = "pull_alpha"
    )

    val scale by animateFloatAsState(
        targetValue = if (refreshing) 1f else (0.5f + 0.5f * rawProgress.coerceAtMost(1f)),
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "pull_scale"
    )

    if (visibilityAlpha <= 0.001f) return

    val maxDrop = 54.dp

    Box(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = visibilityAlpha
                translationY = maxDrop.toPx() * dropProgress
                scaleX = scale
                scaleY = scale
            },
        contentAlignment = Alignment.TopCenter
    ) {
        // Floating glass capsule badge
        Box(
            modifier = Modifier
                .size(44.dp)
                .shadow(
                    elevation = 10.dp,
                    shape = CircleShape,
                    spotColor = Color.Black.copy(alpha = if (lightBackground) 0.18f else 0.6f)
                )
                .clip(CircleShape)
                .background(if (lightBackground) Color(0xFFF0F0F2) else Color(0xF018181A))
                .border(
                    width = 0.75.dp,
                    color = if (lightBackground) Color.Black.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.12f),
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            SwirlingLoader(
                modifier = Modifier.size(26.dp),
                color = color
            )
        }
    }
}
