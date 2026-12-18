package com.varun.obsidian.features.onboarding

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varun.obsidian.R
import kotlinx.coroutines.delay

@Composable
fun SplashScreen(
    onSplashComplete: () -> Unit
) {
    var startAnimation by remember { mutableStateOf(false) }
    var isGlowVisible by remember { mutableStateOf(false) }
    // Smooth scale-in for the icon
    val iconScale by animateFloatAsState(
        targetValue = if (startAnimation) 1f else 0.8f,
        animationSpec = tween(durationMillis = 800, easing = FastOutSlowInEasing),
        label = "icon_scale"
    )

    // Fade-in for the icon
    val iconAlpha by animateFloatAsState(
        targetValue = if (startAnimation) 1f else 0f,
        animationSpec = tween(durationMillis = 800, easing = FastOutSlowInEasing),
        label = "icon_alpha"
    )

    // Fade-in and stagger for the wordmark
    val textAlpha by animateFloatAsState(
        targetValue = if (startAnimation) 1f else 0f,
        animationSpec = tween(durationMillis = 800, delayMillis = 300, easing = FastOutSlowInEasing),
        label = "text_alpha"
    )
    
    val textOffset by animateDpAsState(
        targetValue = if (startAnimation) 0.dp else 10.dp,
        animationSpec = tween(durationMillis = 800, delayMillis = 300, easing = FastOutSlowInEasing),
        label = "text_offset"
    )

    // Pulsing glow ring
    val infiniteTransition = rememberInfiniteTransition(label = "glow_pulse")
    val glowAlpha by infiniteTransition.animateFloat(
        initialValue = 0.3f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "glow_alpha"
    )
    val glowScale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.18f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "glow_scale"
    )

    LaunchedEffect(Unit) {
        startAnimation = true
        delay(120)
        isGlowVisible = true
        delay(1800)
        onSplashComplete()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0E0E10))
            .let { mod ->
                val isLandscape = androidx.compose.ui.platform.LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
                if (isLandscape) mod.padding(horizontal = 24.dp, vertical = 12.dp) else mod
            },
        contentAlignment = Alignment.Center
    ) {
        // Pulsing glow halo behind icon
        if (isGlowVisible) {
            Canvas(
                modifier = Modifier
                    .size(140.dp)
                    .scale(glowScale)
                    .alpha(glowAlpha * iconAlpha)
            ) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            com.varun.obsidian.theme.MoltenOrange.copy(alpha = 0.5f),
                            com.varun.obsidian.theme.MoltenOrange.copy(alpha = 0.0f)
                        )
                    )
                )
            }
        }

        // Icon container with dark background matching adaptive icon
        Box(
            modifier = Modifier
                .size(100.dp)
                .scale(iconScale)
                .alpha(iconAlpha)
                .clip(CircleShape)
                .background(Color(0xFF0a0a0a)),
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(id = R.mipmap.ic_launcher_foreground),
                contentDescription = "Obsidian Icon",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit
            )
        }

        // Wordmark "Obsidian" below icon
        Text(
            text = "Obsidian",
            style = MaterialTheme.typography.displaySmall.copy(
                fontStyle = FontStyle.Italic,
                fontWeight = FontWeight.Black,
                letterSpacing = 2.sp
            ),
            color = Color.White,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(top = 180.dp)
                .offset(y = textOffset)
                .alpha(textAlpha)
        )

        val taglineAlpha by animateFloatAsState(
            targetValue = if (startAnimation) 1f else 0f,
            animationSpec = tween(durationMillis = 800, delayMillis = 450, easing = FastOutSlowInEasing),
            label = "tagline_alpha"
        )
        
        val taglineOffset by animateDpAsState(
            targetValue = if (startAnimation) 0.dp else 10.dp,
            animationSpec = tween(durationMillis = 800, delayMillis = 450, easing = FastOutSlowInEasing),
            label = "tagline_offset"
        )

        // Tagline
        Text(
            text = "Music Without Limits",
            style = MaterialTheme.typography.labelMedium.copy(
                letterSpacing = 1.8.sp
            ),
            color = Color(0xFF6B7280),
            modifier = Modifier
                .align(Alignment.Center)
                .padding(top = 230.dp)
                .offset(y = taglineOffset)
                .alpha(taglineAlpha)
        )
    }
}
