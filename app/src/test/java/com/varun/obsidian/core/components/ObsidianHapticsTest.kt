package com.varun.obsidian.core.components

import android.os.Build
import android.view.HapticFeedbackConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ObsidianHapticsTest {

    @Test
    fun tickRateLimiterPreventsBuzzingOnRapidDragUpdates() {
        assertTrue(shouldFireHapticTick(lastMs = 0L, nowMs = 100L))
        assertFalse(shouldFireHapticTick(lastMs = 100L, nowMs = 112L, minGapMs = 18L))
        assertTrue(shouldFireHapticTick(lastMs = 100L, nowMs = 118L, minGapMs = 18L))
    }

    @Test
    fun fallbackConstantsMatchInteractionWeightAcrossApiLevels() {
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, resolveHapticFallbackConstant(HapticProfile.TAP, sdkInt = 34))
        assertEquals(HapticFeedbackConstants.CONTEXT_CLICK, resolveHapticFallbackConstant(HapticProfile.NAV_TAB, sdkInt = 34))
        assertEquals(HapticFeedbackConstants.TOGGLE_ON, resolveHapticFallbackConstant(HapticProfile.TOGGLE_ON, sdkInt = 34))
        assertEquals(HapticFeedbackConstants.TOGGLE_OFF, resolveHapticFallbackConstant(HapticProfile.TOGGLE_OFF, sdkInt = 34))
        assertEquals(HapticFeedbackConstants.CONTEXT_CLICK, resolveHapticFallbackConstant(HapticProfile.TOGGLE_ON, sdkInt = 33))
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, resolveHapticFallbackConstant(HapticProfile.TOGGLE_OFF, sdkInt = 33))
        assertEquals(HapticFeedbackConstants.SEGMENT_FREQUENT_TICK, resolveHapticFallbackConstant(HapticProfile.TICK, sdkInt = 34))
        assertEquals(HapticFeedbackConstants.CONFIRM, resolveHapticFallbackConstant(HapticProfile.CONFIRM, sdkInt = Build.VERSION_CODES.R))
        assertEquals(HapticFeedbackConstants.LONG_PRESS, resolveHapticFallbackConstant(HapticProfile.DRAG_GRAB, sdkInt = 34))
    }
}
