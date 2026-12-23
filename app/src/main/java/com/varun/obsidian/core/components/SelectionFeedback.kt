package com.varun.obsidian.core.components

import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

/**
 * Two-stage magnetic detent feedback for navigation tabs, category pills, and segmented selectors.
 * Upgrades all selection controls to [HapticProfile.NAV_TAB] while preserving native fallbacks.
 */
@Composable
internal fun rememberSelectionFeedback(custom: Boolean = true): () -> Unit {
    val view = LocalView.current
    return remember(view, custom) {
        {
            val customPulse: (() -> Boolean)? = if (custom) {
                { ObsidianHaptics.perform(view, HapticProfile.NAV_TAB) }
            } else null
            dispatchSelection(customPulse) {
                dispatchSystemSelection { type -> view.performHapticFeedback(type) }
            }
        }
    }
}

internal fun dispatchSelection(customPulse: (() -> Boolean)?, nativePulse: () -> Unit) {
    if (customPulse?.invoke() != true) nativePulse()
}

internal fun dispatchSystemSelection(perform: (Int) -> Boolean) {
    if (!perform(HapticFeedbackConstants.CONTEXT_CLICK)) {
        perform(HapticFeedbackConstants.CLOCK_TICK)
    }
}

internal fun shortNavPrimitive(clickDurationMs: Int, tickDurationMs: Int): Int? = when {
    clickDurationMs in 1..24 -> VibrationEffect.Composition.PRIMITIVE_CLICK
    tickDurationMs in 1..24 -> VibrationEffect.Composition.PRIMITIVE_TICK
    else -> null
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun prepareNavigationPulse(view: View): (() -> Boolean)? {
    val vibrator = view.context.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return null
    if (!vibrator.hasVibrator()) return null
    val click = VibrationEffect.Composition.PRIMITIVE_CLICK
    val tick = VibrationEffect.Composition.PRIMITIVE_TICK
    val durations = vibrator.getPrimitiveDurations(click, tick)
    val primitive = shortNavPrimitive(durations.getOrElse(0) { 0 }, durations.getOrElse(1) { 0 }) ?: return null
    if (!vibrator.areAllPrimitivesSupported(primitive)) return null
    // A single tuned hardware transient. Avoid timer-based buzzes where primitives are missing.
    val effect = VibrationEffect.startComposition()
        .addPrimitive(primitive, if (primitive == click) 0.72f else 0.90f)
        .compose()
    val attributes = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)
    return pulse@{
        if (!view.isAttachedToWindow || !view.isHapticFeedbackEnabled) return@pulse false
        val enabled = try {
            Settings.System.getInt(view.context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 0) == 1
        } catch (_: SecurityException) {
            false
        }
        if (!enabled) return@pulse false
        try {
            vibrator.vibrate(effect, attributes)
            true
        } catch (_: SecurityException) {
            false
        }
    }
}
