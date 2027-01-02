package com.varun.obsidian.core.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundWebViewSafetyTest {

    @Test
    fun api30Plus_disablesOnlyWhenPreviousExitWasNativeCrash() {
        val nativeCrash = BackgroundWebViewSafety.evaluateStartupState(
            wasPendingFromPreviousLaunch = true,
            previousStreak = 0,
            storedDisabledVersion = -1,
            currentVersionCode = 19,
            sdkInt = 30,
            wasPreviousExitNativeCrash = true,
        )
        assertTrue(nativeCrash.shouldDisable)
        assertTrue(nativeCrash.persistDisabled)
        assertEquals(0, nativeCrash.nextStreak)

        val userSwipeOrNormalExit = BackgroundWebViewSafety.evaluateStartupState(
            wasPendingFromPreviousLaunch = true,
            previousStreak = 0,
            storedDisabledVersion = -1,
            currentVersionCode = 19,
            sdkInt = 34,
            wasPreviousExitNativeCrash = false,
        )
        assertFalse(userSwipeOrNormalExit.shouldDisable)
        assertFalse(userSwipeOrNormalExit.persistDisabled)
        assertEquals(0, userSwipeOrNormalExit.nextStreak)
    }

    @Test
    fun api29AndBelow_requiresTwoConsecutiveCanaryHitsBeforeDisabling() {
        val firstHit = BackgroundWebViewSafety.evaluateStartupState(
            wasPendingFromPreviousLaunch = true,
            previousStreak = 0,
            storedDisabledVersion = -1,
            currentVersionCode = 19,
            sdkInt = 29,
            wasPreviousExitNativeCrash = false,
        )
        assertFalse(firstHit.shouldDisable)
        assertFalse(firstHit.persistDisabled)
        assertEquals(1, firstHit.nextStreak)

        val secondHit = BackgroundWebViewSafety.evaluateStartupState(
            wasPendingFromPreviousLaunch = true,
            previousStreak = firstHit.nextStreak,
            storedDisabledVersion = -1,
            currentVersionCode = 19,
            sdkInt = 29,
            wasPreviousExitNativeCrash = false,
        )
        assertTrue(secondHit.shouldDisable)
        assertTrue(secondHit.persistDisabled)
        assertEquals(0, secondHit.nextStreak)
    }

    @Test
    fun cleanLaunchResetsLegacyStreakAndStaysEnabled() {
        val clean = BackgroundWebViewSafety.evaluateStartupState(
            wasPendingFromPreviousLaunch = false,
            previousStreak = 1,
            storedDisabledVersion = -1,
            currentVersionCode = 19,
            sdkInt = 29,
            wasPreviousExitNativeCrash = false,
        )
        assertFalse(clean.shouldDisable)
        assertFalse(clean.persistDisabled)
        assertEquals(0, clean.nextStreak)
    }

    @Test
    fun staysDisabledForSameVersionAndReEnablesOnUpdatedVersion() {
        val sameVersion = BackgroundWebViewSafety.evaluateStartupState(
            wasPendingFromPreviousLaunch = false,
            previousStreak = 0,
            storedDisabledVersion = 19,
            currentVersionCode = 19,
            sdkInt = 35,
            wasPreviousExitNativeCrash = false,
        )
        assertTrue(sameVersion.shouldDisable)
        assertFalse(sameVersion.persistDisabled)

        val updatedVersion = BackgroundWebViewSafety.evaluateStartupState(
            wasPendingFromPreviousLaunch = false,
            previousStreak = 0,
            storedDisabledVersion = 18,
            currentVersionCode = 19,
            sdkInt = 35,
            wasPreviousExitNativeCrash = false,
        )
        assertFalse(updatedVersion.shouldDisable)
        assertFalse(updatedVersion.persistDisabled)
    }

    @Test
    fun rendererPriorityWaivedOnlyOnApi30AndBelowOrReducedEffects() {
        assertTrue(BackgroundWebViewSafety.shouldWaiveRendererPriority(sdkInt = 29, reducedEffects = false))
        assertTrue(BackgroundWebViewSafety.shouldWaiveRendererPriority(sdkInt = 30, reducedEffects = false))
        assertFalse(BackgroundWebViewSafety.shouldWaiveRendererPriority(sdkInt = 31, reducedEffects = false))
        assertFalse(BackgroundWebViewSafety.shouldWaiveRendererPriority(sdkInt = 35, reducedEffects = false))
        assertTrue(BackgroundWebViewSafety.shouldWaiveRendererPriority(sdkInt = 35, reducedEffects = true))
    }
}
