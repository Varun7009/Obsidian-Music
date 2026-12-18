package com.varun.obsidian.core.illustrations

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

@Composable
fun Top10SongSticker(
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color.White)
            .padding(12.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val width = size.width
            val height = size.height

            // Pink background inside frame
            drawRoundRect(
                color = Color(0xFFFF527B),
                size = Size(width, height),
                cornerRadius = CornerRadius(16.dp.toPx(), 16.dp.toPx())
            )

            // Vinyl Record (Top Right)
            val vinylCenter = Offset(width * 0.72f, height * 0.35f)
            val vinylRadius = minOf(width, height) * 0.28f
            drawCircle(color = Color(0xFF1E1E24), radius = vinylRadius, center = vinylCenter)
            drawCircle(color = Color.White, radius = vinylRadius * 0.35f, center = vinylCenter)
            drawCircle(color = Color(0xFFAEA69B), radius = vinylRadius * 0.15f, center = vinylCenter)

            // Microphone (Left)
            val micCenter = Offset(width * 0.32f, height * 0.42f)
            val micRadius = minOf(width, height) * 0.18f
            // Mic Grid
            drawRoundRect(
                color = Color(0xFF4EE2EC),
                topLeft = Offset(micCenter.x - micRadius * 0.6f, micCenter.y - micRadius * 1.2f),
                size = Size(micRadius * 1.2f, micRadius * 1.8f),
                cornerRadius = CornerRadius(micRadius * 0.6f, micRadius * 0.6f)
            )
            // Mic Handle
            drawRoundRect(
                color = Color(0xFF1E1E24),
                topLeft = Offset(micCenter.x - micRadius * 0.25f, micCenter.y + micRadius * 0.6f),
                size = Size(micRadius * 0.5f, micRadius * 1.2f),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
            )

            // Rock Hand (Bottom Right)
            val handCenter = Offset(width * 0.62f, height * 0.72f)
            drawCircle(color = Color(0xFFFFD1A4), radius = minOf(width, height) * 0.22f, center = handCenter)
        }
    }
}

@Composable
fun MostPopularSticker(
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color.White)
            .padding(12.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val width = size.width
            val height = size.height

            // Yellow/Golden Background inside frame
            drawRoundRect(
                color = Color(0xFFFFC107),
                size = Size(width, height),
                cornerRadius = CornerRadius(16.dp.toPx(), 16.dp.toPx())
            )

            // Cool Avatar Face
            val avatarCenter = Offset(width * 0.5f, height * 0.55f)
            val avatarRadius = minOf(width, height) * 0.32f
            
            // Purple Hair
            drawCircle(color = Color(0xFF8E44AD), radius = avatarRadius * 1.1f, center = Offset(avatarCenter.x, avatarCenter.y - 6.dp.toPx()))
            // Face
            drawCircle(color = Color(0xFFFFD1A4), radius = avatarRadius, center = avatarCenter)
            // Headphones
            drawCircle(color = Color(0xFF1E1E24), radius = avatarRadius * 0.4f, center = Offset(avatarCenter.x - avatarRadius * 0.85f, avatarCenter.y))
            drawCircle(color = Color(0xFF1E1E24), radius = avatarRadius * 0.4f, center = Offset(avatarCenter.x + avatarRadius * 0.85f, avatarCenter.y))
        }
    }
}
