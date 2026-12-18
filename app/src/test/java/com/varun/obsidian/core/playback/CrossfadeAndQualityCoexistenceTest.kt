package com.varun.obsidian.core.playback

import com.varun.obsidian.core.sources.QualityUpgrade
import com.varun.obsidian.core.sources.SourceStream
import com.varun.obsidian.core.sources.StreamFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossfadeAndQualityCoexistenceTest {

    @Test
    fun `effectiveHotSwapReserveMs protects AutoMix and Crossfade lead windows`() {
        assertEquals(
            12_000L,
            CrossfadeEngine.effectiveHotSwapReserveMs(
                isTransitionEnabled = false,
                isAutomix = false,
                crossfadeDurationSec = 5,
                automixTransitionSec = 8,
                automixAnalysisEnabled = true,
            ),
        )
        assertEquals(
            18_000L,
            CrossfadeEngine.effectiveHotSwapReserveMs(
                isTransitionEnabled = true,
                isAutomix = false,
                crossfadeDurationSec = 12,
                automixTransitionSec = 8,
                automixAnalysisEnabled = true,
            ),
        )
        assertEquals(
            24_000L,
            CrossfadeEngine.effectiveHotSwapReserveMs(
                isTransitionEnabled = true,
                isAutomix = true,
                crossfadeDurationSec = 5,
                automixTransitionSec = 8,
                automixAnalysisEnabled = true,
            ),
        )
        assertEquals(
            31_000L,
            CrossfadeEngine.effectiveHotSwapReserveMs(
                isTransitionEnabled = true,
                isAutomix = true,
                crossfadeDurationSec = 5,
                automixTransitionSec = 25,
                automixAnalysisEnabled = false,
            ),
        )
    }

    @Test
    fun `effectiveHotSwapAuditionBudgetMs yields inside transition reserve without starving standby`() {
        val reserveMs = 24_000L
        assertEquals(
            18_000L,
            CrossfadeEngine.effectiveHotSwapAuditionBudgetMs(
                durationMs = 210_000L,
                currentPosMs = 30_000L,
                reserveMs = reserveMs,
            ),
        )
        // Inside reserve window (20s left < 24s reserve): hot-swap yields immediately to preserve AutoMix/Crossfade
        assertEquals(
            0L,
            CrossfadeEngine.effectiveHotSwapAuditionBudgetMs(
                durationMs = 210_000L,
                currentPosMs = 190_000L,
                reserveMs = reserveMs,
            ),
        )
        // Near reserve window (30s left): budget tightens cleanly instead of eating 18s into transition lead
        val tightBudget = CrossfadeEngine.effectiveHotSwapAuditionBudgetMs(
            durationMs = 210_000L,
            currentPosMs = 180_000L,
            reserveMs = reserveMs,
        )
        assertTrue("Expected tightly bounded budget <= 9000ms, got $tightBudget", tightBudget in 3_000L..9_000L)
    }

    @Test
    fun `confirmUpgradeApplied clears shelved entry while retaining forced upgrade stream`() {
        val id = "coexist_track_1"
        try {
            val hiRes = SourceStream(
                url = "https://lossless.example/coexist_track_1.flac",
                format = StreamFormat(codec = "flac", isLossless = true, bitDepth = 24, sampleRateHz = 96000),
            )
            QualityUpgrade.force(id, hiRes)
            QualityUpgrade.shelve(id, hiRes)

            QualityUpgrade.confirmUpgradeApplied(id, hiRes.format)

            assertNull("Confirmed swap should unshelve pending swap entry", QualityUpgrade.shelvedFor(id))
            assertEquals(hiRes, QualityUpgrade.forcedStream(id))
        } finally {
            QualityUpgrade.clear(id)
        }
    }

    @Test
    fun `resolveCrossfadeProgress ignores premature posProgress spikes on manual skip`() {
        // Manual skip with pre-cued/jittered standby posProgress must still progress smoothly on wall clock
        assertEquals(
            0.12f,
            CrossfadeEngine.resolveCrossfadeProgress(
                isManualSkip = true,
                activeEndedOrFinished = false,
                timeProgress = 0.12f,
                posProgress = 1.0f,
            ),
            0.0001f,
        )
        // Natural AutoMix continues honoring posProgress ahead of timeProgress
        assertEquals(
            0.85f,
            CrossfadeEngine.resolveCrossfadeProgress(
                isManualSkip = false,
                activeEndedOrFinished = false,
                timeProgress = 0.12f,
                posProgress = 0.85f,
            ),
            0.0001f,
        )
    }

    @Test
    fun `resolvePreviousAction returns from handed-off mix cleanly without wrong restart`() {
        // Post-midpoint active mix: user already hears/sees incoming B -> Previous seeks back to A
        assertEquals(
            CrossfadeEngine.PreviousAction.SEEK_PREVIOUS,
            CrossfadeEngine.resolvePreviousAction(
                wasCrossfading = true,
                wasHandedOff = true,
                isRapidPrevious = false,
                currentPositionMs = 4500L,
            ),
        )
        // Pre-midpoint mix or steady playback >3s (non-rapid) restarts active track cleanly
        assertEquals(
            CrossfadeEngine.PreviousAction.RESTART_CURRENT,
            CrossfadeEngine.resolvePreviousAction(
                wasCrossfading = true,
                wasHandedOff = false,
                isRapidPrevious = false,
                currentPositionMs = 15_000L,
            ),
        )
        // Rapid double-tap Previous seeks to previous item even past 3s
        assertEquals(
            CrossfadeEngine.PreviousAction.SEEK_PREVIOUS,
            CrossfadeEngine.resolvePreviousAction(
                wasCrossfading = false,
                wasHandedOff = false,
                isRapidPrevious = true,
                currentPositionMs = 15_000L,
            ),
        )
    }

    @Test
    fun `loadControlConfigFor prioritizes time over size thresholds across all quality tiers`() {
        com.varun.obsidian.core.settings.AudioQuality.entries.forEach { quality ->
            val cfg = loadControlConfigFor(quality)
            assertTrue("$quality should prioritize time over size thresholds", cfg.prioritizeTimeOverSizeThresholds)
            assertTrue("$quality rebuffer threshold should exceed playback start threshold", cfg.bufferForPlaybackAfterRebufferMs > cfg.bufferForPlaybackMs)
        }
        assertTrue(CrossfadeEngine.STANDBY_PREPARE_LEAD_MS >= 16_000L)
        assertEquals(CrossfadeEngine.HotSwapOutcome.ABORTED_NO_ERROR, CrossfadeEngine.resolveHotSwapAbortOutcome(true))
    }
}
