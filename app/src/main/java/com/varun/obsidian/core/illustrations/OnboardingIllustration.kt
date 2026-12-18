package com.varun.obsidian.core.illustrations

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

@Composable
fun OnboardingIllustration(
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val width = size.width
            val height = size.height
            val center = Offset(width / 2f, height / 2f)
            val radius = minOf(width, height) * 0.42f

            // 1. Large background circle (warm soft yellow/cream)
            drawCircle(
                color = Color(0xFFFFF5D6),
                radius = radius,
                center = center
            )

            // 2. Character Head (Peach/Warm Cream skin tone)
            val headRadius = radius * 0.72f
            val headCenter = Offset(center.x - radius * 0.08f, center.y + radius * 0.05f)
            drawCircle(
                color = Color(0xFFFFD1A4),
                radius = headRadius,
                center = headCenter
            )

            // 3. Rosy Cheeks
            drawCircle(
                color = Color(0xFFFF8A8A),
                radius = headRadius * 0.18f,
                center = Offset(headCenter.x - headRadius * 0.35f, headCenter.y + headRadius * 0.2f)
            )
            drawCircle(
                color = Color(0xFFFF8A8A),
                radius = headRadius * 0.18f,
                center = Offset(headCenter.x + headRadius * 0.35f, headCenter.y + headRadius * 0.2f)
            )

            // 4. Yellow Hair Tufts
            drawCircle(
                color = Color(0xFFFFE047),
                radius = headRadius * 0.65f,
                center = Offset(headCenter.x, headCenter.y - headRadius * 0.45f)
            )
            drawCircle(
                color = Color(0xFFFFE047),
                radius = headRadius * 0.4f,
                center = Offset(headCenter.x + headRadius * 0.5f, headCenter.y - headRadius * 0.3f)
            )
            drawCircle(
                color = Color(0xFFFFE047),
                radius = headRadius * 0.35f,
                center = Offset(headCenter.x - headRadius * 0.5f, headCenter.y - headRadius * 0.3f)
            )

            // 5. Green Headphones Band
            val headbandPath = Path().apply {
                arcTo(
                    rect = androidx.compose.ui.geometry.Rect(
                        left = headCenter.x - headRadius * 0.85f,
                        top = headCenter.y - headRadius * 1.1f,
                        right = headCenter.x + headRadius * 0.85f,
                        bottom = headCenter.y + headRadius * 0.6f
                    ),
                    startAngleDegrees = 200f,
                    sweepAngleDegrees = 140f,
                    forceMoveTo = false
                )
            }
            drawPath(
                path = headbandPath,
                color = Color(0xFF009663),
                style = Stroke(width = headRadius * 0.28f, cap = StrokeCap.Round)
            )

            // White stripes on headband
            drawPath(
                path = headbandPath,
                color = Color.White,
                style = Stroke(width = headRadius * 0.06f, cap = StrokeCap.Round)
            )

            // 6. Right Ear Cup (Green with pink pattern)
            val cupCenter = Offset(headCenter.x + headRadius * 0.75f, headCenter.y + headRadius * 0.05f)
            drawCircle(
                color = Color(0xFF009663),
                radius = headRadius * 0.35f,
                center = cupCenter
            )
            // Inner pink sprinkled pattern
            drawCircle(
                color = Color(0xFFFF527B),
                radius = headRadius * 0.22f,
                center = cupCenter
            )
            // Pink sprinkles
            for (i in 0 until 5) {
                val angle = Math.toRadians((i * 72).toDouble())
                val sprinklePos = Offset(
                    cupCenter.x + (headRadius * 0.12f * Math.cos(angle)).toFloat(),
                    cupCenter.y + (headRadius * 0.12f * Math.sin(angle)).toFloat()
                )
                drawCircle(color = Color.White, radius = headRadius * 0.035f, center = sprinklePos)
            }

            // Left Ear Cup
            val leftCupCenter = Offset(headCenter.x - headRadius * 0.75f, headCenter.y + headRadius * 0.05f)
            drawCircle(
                color = Color(0xFF009663),
                radius = headRadius * 0.35f,
                center = leftCupCenter
            )

            // 7. Floating Music Notes on Top Right
            val noteColor = Color(0xFF1E1E24)
            val noteBase = Offset(center.x + radius * 0.55f, center.y - radius * 0.55f)

            // Note 1 (Quarter note)
            drawCircle(color = noteColor, radius = 10.dp.toPx(), center = noteBase)
            drawLine(
                color = noteColor,
                start = Offset(noteBase.x + 8.dp.toPx(), noteBase.y),
                end = Offset(noteBase.x + 8.dp.toPx(), noteBase.y - 32.dp.toPx()),
                strokeWidth = 4.dp.toPx(),
                cap = StrokeCap.Round
            )

            // Note 2 (Eighth note higher up)
            val note2Base = Offset(center.x + radius * 0.25f, center.y - radius * 0.75f)
            drawCircle(color = noteColor, radius = 8.dp.toPx(), center = note2Base)
            drawLine(
                color = noteColor,
                start = Offset(note2Base.x + 6.dp.toPx(), note2Base.y),
                end = Offset(note2Base.x + 6.dp.toPx(), note2Base.y - 26.dp.toPx()),
                strokeWidth = 3.5.dp.toPx(),
                cap = StrokeCap.Round
            )
        }
    }
}
