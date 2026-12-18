package com.varun.obsidian.core.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import com.varun.obsidian.theme.AnimationTokens

/**
 * Applies a spring-based scale-down feedback on press, releasing on lift.
 * Uses custom awaitEachGesture to prevent blocking scroll events (gesture conflicts).
 * Clamped and protected against NaN/collapse under rapid multi-tap.
 */
fun Modifier.pressableScale(
    pressedScale: Float = AnimationTokens.TapSquishScaleDown,
    enabled: Boolean = true,
    hapticsEnabled: Boolean = true,
): Modifier = composed {
    var isPressed by remember { mutableStateOf(false) }
    val haptic = if (hapticsEnabled) LocalHapticFeedback.current else null

    val scale by animateFloatAsState(
        targetValue = if (enabled && isPressed) pressedScale.coerceIn(0.85f, 1f) else 1f,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 450f),
        label = "press_scale"
    )

    val safeScale = if (scale.isNaN() || scale <= 0f) 1f else scale.coerceIn(0.80f, 1.15f)

    this
        .graphicsLayer {
            scaleX = safeScale
            scaleY = safeScale
        }
        .pointerInput(enabled, haptic) {
            if (!enabled) {
                isPressed = false
                return@pointerInput
            }
            awaitEachGesture {
                try {
                    awaitFirstDown(requireUnconsumed = false)
                    isPressed = true
                    haptic?.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    
                    val up = waitForUpOrCancellation()
                    isPressed = false
                    if (up != null) {
                        haptic?.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                } catch (_: Throwable) {
                    isPressed = false
                } finally {
                    isPressed = false
                }
            }
        }
}

