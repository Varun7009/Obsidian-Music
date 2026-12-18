package com.varun.obsidian.core.illustrations

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

@Composable
fun PlayerHeroArtwork(
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(32.dp))
            .background(Color(0xFF16181E)),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val width = size.width
            val height = size.height
            val center = Offset(width / 2f, height / 2f)

            // 1. Concentric Vinyl Red Ring Backdrop
            val outerRadius = minOf(width, height) * 0.45f
            drawCircle(color = Color(0xFFD32F2F), radius = outerRadius, center = center)
            drawCircle(color = Color(0xFF16181E), radius = outerRadius * 0.72f, center = center)
            drawCircle(color = Color(0xFFD32F2F), radius = outerRadius * 0.45f, center = center)
            drawCircle(color = Color(0xFFAEA69B), radius = outerRadius * 0.22f, center = center)
            drawCircle(color = Color.White, radius = outerRadius * 0.08f, center = center)

            // 2. Waves texture lines on bottom left
            val wavePath = Path().apply {
                moveTo(width * 0.15f, height * 0.75f)
                cubicTo(width * 0.25f, height * 0.7f, width * 0.35f, height * 0.8f, width * 0.45f, height * 0.75f)
            }
            drawPath(path = wavePath, color = Color.White.copy(alpha = 0.6f), style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))

            val wavePath2 = Path().apply {
                moveTo(width * 0.15f, height * 0.82f)
                cubicTo(width * 0.25f, height * 0.77f, width * 0.35f, height * 0.87f, width * 0.45f, height * 0.82f)
            }
            drawPath(path = wavePath2, color = Color.White.copy(alpha = 0.6f), style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))

            // 3. Dancer Character in Yellow Hoodie & Tiger Pants
            val dancerCenter = Offset(center.x + width * 0.05f, center.y - height * 0.02f)

            // Head & Headphones
            drawCircle(color = Color(0xFFFFD1A4), radius = 18.dp.toPx(), center = Offset(dancerCenter.x + 12.dp.toPx(), dancerCenter.y - 70.dp.toPx()))
            drawCircle(color = Color(0xFFFFE047), radius = 12.dp.toPx(), center = Offset(dancerCenter.x + 22.dp.toPx(), dancerCenter.y - 75.dp.toPx())) // Hair/Cap

            // Yellow Hoodie Torso
            val hoodiePath = Path().apply {
                moveTo(dancerCenter.x - 25.dp.toPx(), dancerCenter.y - 50.dp.toPx())
                lineTo(dancerCenter.x + 40.dp.toPx(), dancerCenter.y - 40.dp.toPx())
                lineTo(dancerCenter.x + 20.dp.toPx(), dancerCenter.y + 15.dp.toPx())
                lineTo(dancerCenter.x - 30.dp.toPx(), dancerCenter.y + 5.dp.toPx())
                close()
            }
            drawPath(path = hoodiePath, color = Color(0xFFFFC107))

            // Hoodie Purple Graphic
            drawCircle(color = Color(0xFF7B5CFA), radius = 14.dp.toPx(), center = Offset(dancerCenter.x - 5.dp.toPx(), dancerCenter.y - 20.dp.toPx()))

            // Tiger Pants (Orange/White)
            val pantsPath = Path().apply {
                moveTo(dancerCenter.x - 28.dp.toPx(), dancerCenter.y + 5.dp.toPx())
                lineTo(dancerCenter.x + 18.dp.toPx(), dancerCenter.y + 12.dp.toPx())
                lineTo(dancerCenter.x + 45.dp.toPx(), dancerCenter.y + 60.dp.toPx()) // Right leg extended
                lineTo(dancerCenter.x + 30.dp.toPx(), dancerCenter.y + 65.dp.toPx())
                lineTo(dancerCenter.x - 10.dp.toPx(), dancerCenter.y + 25.dp.toPx())
                lineTo(dancerCenter.x - 40.dp.toPx(), dancerCenter.y + 60.dp.toPx()) // Left leg
                lineTo(dancerCenter.x - 55.dp.toPx(), dancerCenter.y + 52.dp.toPx())
                close()
            }
            drawPath(path = pantsPath, color = Color(0xFFAEA69B))

            // Sneakers
            drawCircle(color = Color.White, radius = 10.dp.toPx(), center = Offset(dancerCenter.x + 42.dp.toPx(), dancerCenter.y + 66.dp.toPx()))
            drawCircle(color = Color.White, radius = 10.dp.toPx(), center = Offset(dancerCenter.x - 50.dp.toPx(), dancerCenter.y + 56.dp.toPx()))
        }
    }
}

@Composable
fun TrackAvatarIllustration(
    seed: Int,
    modifier: Modifier = Modifier
) {
    val bgColors = listOf(
        Color(0xFFFFD1DC), Color(0xFFE8DEFF), Color(0xFFDEF3FF), Color(0xFFFFF3CD)
    )
    val avatarColor = bgColors[seed % bgColors.size]

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(avatarColor),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val r = minOf(size.width, size.height) * 0.35f
            
            // Hair
            drawCircle(color = Color(0xFF8E44AD), radius = r * 0.9f, center = Offset(center.x, center.y - 4.dp.toPx()))
            // Face
            drawCircle(color = Color(0xFFFFD1A4), radius = r * 0.75f, center = center)
            // Headphones
            drawCircle(color = Color(0xFFAEA69B), radius = r * 0.3f, center = Offset(center.x - r * 0.7f, center.y))
            drawCircle(color = Color(0xFFAEA69B), radius = r * 0.3f, center = Offset(center.x + r * 0.7f, center.y))
        }
    }
}
