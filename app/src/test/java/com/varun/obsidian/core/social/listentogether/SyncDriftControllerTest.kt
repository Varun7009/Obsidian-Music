package com.varun.obsidian.core.social.listentogether

import org.junit.Assert.assertEquals
import org.junit.Test

class SyncDriftControllerTest {
    @Test
    fun locksWhenDriftIsWithinThreshold() {
        assertEquals(
            DriftAction.Lock,
            SyncDriftController.decide(
                expectedPosMs = 10_150L,
                localPosMs = 10_000L,
                isStartupSnap = false,
                msSinceLastHardSeek = 5_000L,
            ),
        )
    }

    @Test
    fun startupSnapUsesTighterThresholdEvenDuringCooldown() {
        assertEquals(
            DriftAction.HardSeek(10_120L),
            SyncDriftController.decide(
                expectedPosMs = 10_120L,
                localPosMs = 10_000L,
                isStartupSnap = true,
                msSinceLastHardSeek = 100L,
            ),
        )
        assertEquals(
            DriftAction.Lock,
            SyncDriftController.decide(
                expectedPosMs = 10_080L,
                localPosMs = 10_000L,
                isStartupSnap = true,
                msSinceLastHardSeek = 100L,
            ),
        )
    }

    @Test
    fun snapsWhenOverThresholdAndRespectsCooldown() {
        assertEquals(
            DriftAction.HardSeek(10_250L),
            SyncDriftController.decide(
                expectedPosMs = 10_250L,
                localPosMs = 10_000L,
                isStartupSnap = false,
                msSinceLastHardSeek = 2_000L,
            ),
        )
        assertEquals(
            DriftAction.Lock,
            SyncDriftController.decide(
                expectedPosMs = 10_250L,
                localPosMs = 10_000L,
                isStartupSnap = false,
                msSinceLastHardSeek = 400L,
            ),
        )
    }
}
