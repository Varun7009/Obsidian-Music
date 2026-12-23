package com.varun.obsidian.core.components

import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import java.util.EnumMap

/**
 * Physically tuned haptic profiles for Obsidian Music.
 * Uses hardware LRA primitives (API 30+/31+ VibrationEffect.Composition) with graceful
 * system-constant fallbacks so devices with older motors never fall back to muddy timer buzzes.
 */
enum class HapticProfile {
    /** Crisp, featherlight single transient for standard buttons and rows. */
    TAP,
    /** Two-stage magnetic detent for main navigation tabs and category pills. */
    NAV_TAB,
    /** Bright rising snap for toggling switches/features ON. */
    TOGGLE_ON,
    /** Softer settling drop for toggling switches/features OFF. */
    TOGGLE_OFF,
    /** Whisper-quiet rate-limited detent for sliders, scrubbers, fast scroll, and queue swaps. */
    TICK,
    /** Warm double-beat confirmation for likes, swipe-to-queue lock, presets, and submits. */
    CONFIRM,
    /** Solid physical lift for grabbing a reorder handle. */
    DRAG_GRAB,
    /** Subtle initial contact for pressableScale down. */
    PRESS_DOWN,
    /** Crisp spring release for pressableScale up. */
    PRESS_RELEASE,
}

internal fun shouldFireHapticTick(lastMs: Long, nowMs: Long, minGapMs: Long = 18L): Boolean =
    lastMs == 0L || (nowMs - lastMs) >= minGapMs

internal fun resolveHapticFallbackConstant(profile: HapticProfile, sdkInt: Int = Build.VERSION.SDK_INT): Int =
    when (profile) {
        HapticProfile.TAP, HapticProfile.PRESS_DOWN -> HapticFeedbackConstants.CLOCK_TICK
        HapticProfile.PRESS_RELEASE -> HapticFeedbackConstants.CONTEXT_CLICK
        HapticProfile.NAV_TAB -> HapticFeedbackConstants.CONTEXT_CLICK
        HapticProfile.TOGGLE_ON -> if (sdkInt >= 34) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.CONTEXT_CLICK
        HapticProfile.TOGGLE_OFF -> if (sdkInt >= 34) HapticFeedbackConstants.TOGGLE_OFF else HapticFeedbackConstants.CLOCK_TICK
        HapticProfile.TICK -> if (sdkInt >= 34) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK else HapticFeedbackConstants.CLOCK_TICK
        HapticProfile.CONFIRM -> if (sdkInt >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS
        HapticProfile.DRAG_GRAB -> HapticFeedbackConstants.LONG_PRESS
    }

object ObsidianHaptics {
    @Volatile
    private var cachedVibrator: Vibrator? = null
    @Volatile
    private var cachedEffects: EnumMap<HapticProfile, VibrationEffect>? = null
    @Volatile
    private var lastSettingCheckMs: Long = 0L
    @Volatile
    private var lastSystemEnabled: Boolean = true
    @Volatile
    private var lastTickPulseMs: Long = 0L

    fun perform(view: View, profile: HapticProfile): Boolean {
        if (!view.isAttachedToWindow || !view.isHapticFeedbackEnabled) return false
        if (!isSystemHapticsEnabled(view)) return false
        if (profile == HapticProfile.TICK) {
            val now = SystemClock.elapsedRealtime()
            if (!shouldFireHapticTick(lastTickPulseMs, now)) return true
            lastTickPulseMs = now
        }
        val customPlayed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            playPrimitive(view, profile)
        } else {
            false
        }
        if (customPlayed) return true
        val fallback = resolveHapticFallbackConstant(profile)
        return view.performHapticFeedback(fallback) ||
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun isSystemHapticsEnabled(view: View): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (lastSettingCheckMs != 0L && now - lastSettingCheckMs < 500L) {
            return lastSystemEnabled
        }
        val enabled = try {
            Settings.System.getInt(
                view.context.contentResolver,
                Settings.System.HAPTIC_FEEDBACK_ENABLED,
                1,
            ) == 1
        } catch (_: SecurityException) {
            true
        }
        lastSystemEnabled = enabled
        lastSettingCheckMs = now
        return enabled
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun playPrimitive(view: View, profile: HapticProfile): Boolean {
        val vibrator = ensureVibrator(view) ?: return false
        val effects = ensureEffects(vibrator)
        val effect = effects[profile] ?: return false
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val attrs = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)
                vibrator.vibrate(effect, attrs)
            } else {
                vibrator.vibrate(effect)
            }
            true
        } catch (_: SecurityException) {
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun ensureVibrator(view: View): Vibrator? {
        cachedVibrator?.let { return if (it.hasVibrator()) it else null }
        val vib = view.context.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return null
        cachedVibrator = vib
        return if (vib.hasVibrator()) vib else null
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun ensureEffects(vibrator: Vibrator): EnumMap<HapticProfile, VibrationEffect> {
        cachedEffects?.let { return it }
        return synchronized(this) {
            cachedEffects?.let { return@synchronized it }
            val map = EnumMap<HapticProfile, VibrationEffect>(HapticProfile::class.java)

            val click = VibrationEffect.Composition.PRIMITIVE_CLICK
            val tick = VibrationEffect.Composition.PRIMITIVE_TICK
            val lowTick = VibrationEffect.Composition.PRIMITIVE_LOW_TICK
            val thud = VibrationEffect.Composition.PRIMITIVE_THUD
            val quickRise = VibrationEffect.Composition.PRIMITIVE_QUICK_RISE

            fun supports(vararg primitives: Int): Boolean =
                runCatching { vibrator.areAllPrimitivesSupported(*primitives) }.getOrDefault(false)

            // TAP: ultra-clean single glass tick
            when {
                supports(tick) -> map[HapticProfile.TAP] = VibrationEffect.startComposition()
                    .addPrimitive(tick, 0.54f).compose()
                supports(click) -> map[HapticProfile.TAP] = VibrationEffect.startComposition()
                    .addPrimitive(click, 0.44f).compose()
            }

            // PRESS_DOWN: subtle soft contact
            when {
                supports(lowTick) -> map[HapticProfile.PRESS_DOWN] = VibrationEffect.startComposition()
                    .addPrimitive(lowTick, 0.34f).compose()
                supports(tick) -> map[HapticProfile.PRESS_DOWN] = VibrationEffect.startComposition()
                    .addPrimitive(tick, 0.28f).compose()
            }

            // PRESS_RELEASE: crisp springy release
            when {
                supports(tick) -> map[HapticProfile.PRESS_RELEASE] = VibrationEffect.startComposition()
                    .addPrimitive(tick, 0.56f).compose()
                supports(click) -> map[HapticProfile.PRESS_RELEASE] = VibrationEffect.startComposition()
                    .addPrimitive(click, 0.46f).compose()
            }

            // NAV_TAB: two-stage magnetic detent snap (soft lift -> crisp lock)
            when {
                supports(lowTick, click) -> map[HapticProfile.NAV_TAB] = VibrationEffect.startComposition()
                    .addPrimitive(lowTick, 0.44f, 0)
                    .addPrimitive(click, 0.80f, 28)
                    .compose()
                supports(tick, click) -> map[HapticProfile.NAV_TAB] = VibrationEffect.startComposition()
                    .addPrimitive(tick, 0.42f, 0)
                    .addPrimitive(click, 0.78f, 26)
                    .compose()
                supports(click) -> map[HapticProfile.NAV_TAB] = VibrationEffect.startComposition()
                    .addPrimitive(click, 0.76f).compose()
                supports(tick) -> map[HapticProfile.NAV_TAB] = VibrationEffect.startComposition()
                    .addPrimitive(tick, 0.90f).compose()
            }

            // TOGGLE_ON: bright upward snap
            when {
                supports(quickRise, click) -> map[HapticProfile.TOGGLE_ON] = VibrationEffect.startComposition()
                    .addPrimitive(quickRise, 0.48f, 0)
                    .addPrimitive(click, 0.82f, 32)
                    .compose()
                supports(tick, click) -> map[HapticProfile.TOGGLE_ON] = VibrationEffect.startComposition()
                    .addPrimitive(tick, 0.46f, 0)
                    .addPrimitive(click, 0.80f, 26)
                    .compose()
                supports(click) -> map[HapticProfile.TOGGLE_ON] = VibrationEffect.startComposition()
                    .addPrimitive(click, 0.78f).compose()
            }

            // TOGGLE_OFF: gentle downward settle
            when {
                supports(click, lowTick) -> map[HapticProfile.TOGGLE_OFF] = VibrationEffect.startComposition()
                    .addPrimitive(click, 0.56f, 0)
                    .addPrimitive(lowTick, 0.38f, 28)
                    .compose()
                supports(click, tick) -> map[HapticProfile.TOGGLE_OFF] = VibrationEffect.startComposition()
                    .addPrimitive(click, 0.52f, 0)
                    .addPrimitive(tick, 0.32f, 26)
                    .compose()
                supports(tick) -> map[HapticProfile.TOGGLE_OFF] = VibrationEffect.startComposition()
                    .addPrimitive(tick, 0.42f).compose()
            }

            // TICK: whisper-quiet detent for sliders / scrollbars / lyrics / queue reorder swaps
            when {
                supports(lowTick) -> map[HapticProfile.TICK] = VibrationEffect.startComposition()
                    .addPrimitive(lowTick, 0.38f).compose()
                supports(tick) -> map[HapticProfile.TICK] = VibrationEffect.startComposition()
                    .addPrimitive(tick, 0.32f).compose()
            }

            // CONFIRM: warm, rewarding double-beat (like heart pop, swipe lock, submit)
            when {
                supports(click, thud) -> map[HapticProfile.CONFIRM] = VibrationEffect.startComposition()
                    .addPrimitive(click, 0.62f, 0)
                    .addPrimitive(thud, 0.74f, 42)
                    .compose()
                supports(click, tick) -> map[HapticProfile.CONFIRM] = VibrationEffect.startComposition()
                    .addPrimitive(click, 0.64f, 0)
                    .addPrimitive(tick, 0.86f, 38)
                    .compose()
                supports(click) -> map[HapticProfile.CONFIRM] = VibrationEffect.startComposition()
                    .addPrimitive(click, 0.90f).compose()
            }

            // DRAG_GRAB: solid physical pickup for drag handles
            when {
                supports(thud, tick) -> map[HapticProfile.DRAG_GRAB] = VibrationEffect.startComposition()
                    .addPrimitive(thud, 0.78f, 0)
                    .addPrimitive(tick, 0.44f, 28)
                    .compose()
                supports(click) -> map[HapticProfile.DRAG_GRAB] = VibrationEffect.startComposition()
                    .addPrimitive(click, 0.88f).compose()
            }

            cachedEffects = map
            map
        }
    }
}

@Composable
fun rememberObsidianHaptics(): (HapticProfile) -> Unit {
    val view = LocalView.current
    return remember(view) {
        { profile -> ObsidianHaptics.perform(view, profile) }
    }
}
