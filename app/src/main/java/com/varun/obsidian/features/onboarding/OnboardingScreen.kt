package com.varun.obsidian.features.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varun.obsidian.core.components.PrimaryButton
import com.varun.obsidian.core.illustrations.OnboardingIllustration

@Composable
fun OnboardingScreen(
    onFinish: () -> Unit
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFFAFAFC)) // Off-white clean background per image
    ) {
        val isLandscape = maxWidth > maxHeight
        if (!isLandscape) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp, vertical = 40.dp),
                horizontalAlignment = Alignment.Start
            ) {
                Spacer(modifier = Modifier.height(48.dp))

                // Center Illustration (Character with headphones)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    OnboardingIllustration(
                        modifier = Modifier.size(280.dp)
                    )
                }

                Spacer(modifier = Modifier.height(24.dp))

                // Headline Text matching image: "Feel the Rhythm \nLive the Beat"
                Text(
                    text = "Feel the Rhythm\nLive the Beat 📻🎧",
                    style = MaterialTheme.typography.displayLarge.copy(
                        fontSize = 32.sp,
                        lineHeight = 40.sp,
                        fontWeight = FontWeight.Black
                    ),
                    color = Color(0xFF1E1E24),
                    modifier = Modifier.padding(bottom = 32.dp)
                )

                // Molten Orange Button: "Get Start ▶"
                PrimaryButton(
                    text = "Get Start",
                    onClick = onFinish,
                    showTrailingBadge = true,
                    modifier = Modifier.fillMaxWidth()
                )
                
                Spacer(modifier = Modifier.height(16.dp))
            }
        } else {
            val illustrationSize = minOf(maxHeight * 0.68f, 260.dp).coerceAtLeast(140.dp)
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.Center
                ) {
                    OnboardingIllustration(
                        modifier = Modifier.size(illustrationSize)
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.Start,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = "Feel the Rhythm\nLive the Beat 📻🎧",
                        style = MaterialTheme.typography.displayLarge.copy(
                            fontSize = 28.sp,
                            lineHeight = 34.sp,
                            fontWeight = FontWeight.Black
                        ),
                        color = Color(0xFF1E1E24),
                        modifier = Modifier.padding(bottom = 24.dp)
                    )
                    PrimaryButton(
                        text = "Get Start",
                        onClick = onFinish,
                        showTrailingBadge = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}
