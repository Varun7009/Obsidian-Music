package com.varun.obsidian.core.components

import android.view.HapticFeedbackConstants
import org.junit.Assert.assertEquals
import org.junit.Test

class SelectionFeedbackTest {
    @Test
    fun successfulNativeFeedbackDoesNotAlsoFireFallback() {
        val calls = mutableListOf<Int>()
        dispatchSystemSelection { type -> calls.add(type); true }
        assertEquals(listOf(HapticFeedbackConstants.CONTEXT_CLICK), calls)
    }

    @Test
    fun nativeFallbackIsTriedOnlyOnceWhenPrimaryIsUnavailable() {
        val calls = mutableListOf<Int>()
        dispatchSystemSelection { type -> calls.add(type); false }
        assertEquals(listOf(HapticFeedbackConstants.CONTEXT_CLICK, HapticFeedbackConstants.CLOCK_TICK), calls)
    }

    @Test
    fun nativeFeedbackOnlyRunsWhenCustomDidNotDispatch() {
        var nativeCalls = 0
        dispatchSelection({ true }) { nativeCalls++ }
        assertEquals(0, nativeCalls)
        dispatchSelection({ false }) { nativeCalls++ }
        assertEquals(1, nativeCalls)
        dispatchSelection(null) { nativeCalls++ }
        assertEquals(2, nativeCalls)
    }

    @Test
    fun onlyShortReportedHardwarePrimitivesAreUsed() {
        val click = android.os.VibrationEffect.Composition.PRIMITIVE_CLICK
        val tick = android.os.VibrationEffect.Composition.PRIMITIVE_TICK
        assertEquals(click, shortNavPrimitive(15, 9))
        assertEquals(tick, shortNavPrimitive(35, 9))
        assertEquals(null, shortNavPrimitive(0, 25))
    }
}
