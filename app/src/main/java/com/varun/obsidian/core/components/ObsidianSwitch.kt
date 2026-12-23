package com.varun.obsidian.core.components

import android.graphics.BlurMaskFilter
import com.varun.obsidian.theme.ObsidianChrome
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/**
 * A luxury animated fluid switch with iOS 18/VisionOS style spring physics,
 * optical blur glow effects, and non-conflicting gesture consumption.
 */
@Composable
fun ObsidianSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    activeColor: Color = MaterialTheme.colorScheme.primary
) {
    val performHaptic = rememberObsidianHaptics()
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val trackWidth = 52.dp
    val trackHeight = 30.dp
    val thumbDiameter = 24.dp
    val thumbPadding = 3.dp
    val maxTravel = trackWidth - thumbDiameter - (thumbPadding * 2) // 22.dp

    // 1. Spring-animated travel position (0f to 1f) with bouncy overshoot
    val transition = updateTransition(targetState = checked, label = "switch_transition")

    val progress by transition.animateFloat(
        transitionSpec = {
            spring(dampingRatio = 0.65f, stiffness = 480f)
        },
        label = "switch_progress"
    ) { targetChecked -> if (targetChecked) 1f else 0f }

    // 2. Dynamic stretch & squash physics (Jelly stretch during peak velocity)
    // Constant-value child animation: kept inside the transition so it advances in lockstep
    // with the progress animation, but the target state itself is intentionally unused.
    @Suppress("UnusedTransitionTargetStateParameter")
    val stretchScaleX by transition.animateFloat(
        transitionSpec = {
            keyframes {
                durationMillis = 320
                1.0f at 0
                1.28f at 120 using FastOutSlowInEasing
                0.94f at 240 using FastOutSlowInEasing
                1.0f at 320
            }
        },
        label = "switch_stretch"
    ) { 1.0f }

    // 3. Press scale reaction (Subtle squash when held down)
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed) 0.90f else 1.0f,
        animationSpec = spring(dampingRatio = 0.70f, stiffness = 600f),
        label = "switch_press"
    )

    val isMonochrome = activeColor == Color.White

    // 4. Track background color & neon backglow
    val trackBgColor by animateColorAsState(
        targetValue = if (checked) activeColor else ObsidianChrome.neutral(Color(0xFF20232D), Color(0xFFE8E2D8)),
        animationSpec = tween(durationMillis = 260, easing = LinearOutSlowInEasing),
        label = "switch_track_bg"
    )

    val trackBorderColor by animateColorAsState(
        targetValue = if (checked) (if (isMonochrome) Color.White else activeColor.copy(alpha = 0.55f)) else ObsidianChrome.neutral(Color(0xFF333746), Color(0xFFD5CBBE)),
        animationSpec = tween(durationMillis = 260),
        label = "switch_track_border"
    )

    val thumbBgColor by animateColorAsState(
        targetValue = if (isMonochrome && checked) Color.Black else Color.White,
        animationSpec = tween(durationMillis = 260),
        label = "switch_thumb_color"
    )

    // 5. Optical Blur Effect Parameters
    val blurGlowAlpha by animateFloatAsState(
        targetValue = if (checked) 0.55f else 0.0f,
        animationSpec = tween(durationMillis = 280),
        label = "switch_blur_alpha"
    )

    val blurRadius by animateFloatAsState(
        targetValue = if (checked) 24f else 8f,
        animationSpec = spring(dampingRatio = 0.70f, stiffness = 420f),
        label = "switch_blur_radius"
    )

    val currentThumbOffset = thumbPadding + (maxTravel * progress.coerceIn(0f, 1f))

    val blurPaint = remember {
        android.graphics.Paint().apply {
            isAntiAlias = true
            style = android.graphics.Paint.Style.FILL
        }
    }

    Box(
        modifier = modifier
            .size(width = trackWidth + 16.dp, height = trackHeight + 16.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                interactionSource = interactionSource,
                indication = null,
                onValueChange = { newValue ->
                    performHaptic(if (newValue) HapticProfile.TOGGLE_ON else HapticProfile.TOGGLE_OFF)
                    onCheckedChange?.invoke(newValue)
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        // Optical Blur Effect Layer (Ambient glowing aura behind track)
        if (blurGlowAlpha > 0.01f) {
            Canvas(
                modifier = Modifier
                    .size(width = trackWidth + 14.dp, height = trackHeight + 14.dp)
            ) {
                drawIntoCanvas { canvas ->
                    blurPaint.color = (if (isMonochrome) Color.Transparent else activeColor.copy(alpha = blurGlowAlpha * 0.45f)).toArgb()
                    blurPaint.maskFilter = BlurMaskFilterCache.get(blurRadius, BlurMaskFilter.Blur.NORMAL)
                    
                    val left = 7.dp.toPx()
                    val top = 7.dp.toPx()
                    val right = left + trackWidth.toPx()
                    val bottom = top + trackHeight.toPx()
                    val rx = 15.dp.toPx()
                    
                    canvas.nativeCanvas.drawRoundRect(
                        left, top, right, bottom, rx, rx, blurPaint
                    )
                }
            }
        }

        // Main Switch Body (Fixed 52dp x 30dp)
        Box(
            modifier = Modifier
                .size(width = trackWidth, height = trackHeight),
            contentAlignment = Alignment.CenterStart
        ) {
            // Track surface with subtle pill border
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(15.dp))
                    .background(trackBgColor)
                    .border(
                        width = 1.dp,
                        color = trackBorderColor,
                        shape = RoundedCornerShape(15.dp)
                    )
            )

            // Dynamic Blur Trail under the sliding thumb
            if (blurGlowAlpha > 0.01f) {
                Canvas(
                    modifier = Modifier.fillMaxSize()
                ) {
                    val thumbPx = thumbDiameter.toPx()
                    val offsetPx = currentThumbOffset.toPx()
                    val centerY = size.height / 2f
                    val centerX = offsetPx + (thumbPx / 2f)

                    drawIntoCanvas { canvas ->
                        blurPaint.color = Color.White.copy(alpha = 0.35f * blurGlowAlpha).toArgb()
                        blurPaint.maskFilter = BlurMaskFilterCache.get(12f, BlurMaskFilter.Blur.NORMAL)
                        canvas.nativeCanvas.drawCircle(
                            centerX, centerY, (thumbPx / 2f) * stretchScaleX, blurPaint
                        )
                    }
                }
            }

            // Fluid Morphing Thumb with Spring Bounce & Jelly Stretch
            Box(
                modifier = Modifier
                    .offset(x = currentThumbOffset)
                    .size(width = thumbDiameter, height = thumbDiameter)
                    .graphicsLayer {
                        scaleX = stretchScaleX * pressScale
                        scaleY = (1f / stretchScaleX.coerceAtLeast(0.6f).coerceAtMost(1.8f)) * pressScale
                    }
                    .shadow(
                        elevation = 4.dp,
                        shape = CircleShape,
                        ambientColor = Color.Black.copy(alpha = 0.35f),
                        spotColor = Color.Black.copy(alpha = 0.55f)
                    )
                    .clip(CircleShape)
                    .background(thumbBgColor)
            )
        }
    }
}
