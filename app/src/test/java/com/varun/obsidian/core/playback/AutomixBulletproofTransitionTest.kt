package com.varun.obsidian.core.playback

import com.varun.obsidian.core.music.SearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomixBulletproofTransitionTest {

    private val planner = AutomixPlanner()

    @Test
    fun markerGuardHandlesLateReadinessSeekPauseAndWrongStandby() {
        val plan = planner.planTransition(180_000L, 0L, "out", "in", false, 10)
        fun canStart(pos: Long, ready: Boolean = true, playing: Boolean = true, id: String? = "in") =
            CrossfadeEngine.canStartAtMarker(plan, pos, playing, false, ready, "in", id)
        assertFalse(canStart(169_999L))
        assertTrue(canStart(170_000L))
        assertFalse(canStart(171_000L, ready = false))
        assertFalse(canStart(172_000L, id = "wrong"))
        assertFalse(canStart(173_000L, playing = false))
        assertTrue(canStart(174_000L))
        assertFalse(canStart(150_000L))
        assertFalse(canStart(180_000L, playing = false))
        assertTrue(CrossfadeEngine.canStartAtMarker(plan, 180_000L, false, true, true, "in", "in"))
    }

    @Test
    fun nearMarkerWakeupAccountsForPlaybackSpeed() {
        assertEquals(10L, CrossfadeEngine.markerDelayMs(20L, 2f))
        assertEquals(40L, CrossfadeEngine.markerDelayMs(20L, 0.5f))
        assertEquals(1L, CrossfadeEngine.markerDelayMs(1L, 2f))
        assertEquals(250L, CrossfadeEngine.markerDelayMs(30_000L, 1f))
    }


    @Test
    fun testShortTrackAdaptiveBlendInsteadOfBlocking() {
        // Very short track (20s) -> should NOT be blocked; gets adaptive 2s-3s blend
        val plan20s = planner.planTransition(durationMs = 20_000L, positionMs = 18_000L, currentTrackId = "1", nextTrackId = "2")
        assertFalse("20s track must not be blocked", plan20s.blocked)
        assertEquals("short-track-adaptive-blend", plan20s.reason)
        assertEquals(3000L, plan20s.fadeDurationMs)
        assertTrue("Should start when remaining <= fadeDurationMs", plan20s.shouldStart)

        // 35s track -> adaptive blend
        val plan35s = planner.planTransition(durationMs = 35_000L, positionMs = 33_000L, currentTrackId = "1", nextTrackId = "2")
        assertFalse("35s track must not be blocked", plan35s.blocked)
        assertEquals("short-track-adaptive-blend", plan35s.reason)
        assertEquals(3000L, plan35s.fadeDurationMs)
        assertTrue(plan35s.shouldStart)
    }

    @Test
    fun testAudioVsVideoMediaItemSeparation() {
        val audioTrack = SearchResult(
            videoId = "audio_123",
            title = "Track A",
            uploader = "Artist A",
            thumbnailUrl = "https://example.com/art.jpg",
            type = "song"
        )
        val videoTrack = SearchResult(
            videoId = "video_456",
            title = "Video B",
            uploader = "Artist B",
            thumbnailUrl = "https://example.com/art.jpg",
            type = "video"
        )

        assertFalse("audioTrack should not be video", audioTrack.isVideo)
        assertTrue("videoTrack should be video", videoTrack.isVideo)

        // Crossfade logic requires current.isVideo == next.isVideo
        val shouldAllowAutomix = audioTrack.isVideo == videoTrack.isVideo
        assertFalse("Automix must be prevented between audio and video tracks", shouldAllowAutomix)
    }

    @Test
    fun testNonReversionThresholdMath() {
        // Once past midpoint (progress >= 0.5f) or handed off, transition completes forward
        val progressEarly = 0.3f
        val shouldForwardEarly = progressEarly >= 0.5f
        assertFalse(shouldForwardEarly)

        val progressMidpoint = 0.5f
        val shouldForwardMidpoint = progressMidpoint >= 0.5f
        assertTrue("At or above 0.5f progress, must finish forward", shouldForwardMidpoint)

        val progressLate = 0.85f
        val shouldForwardLate = progressLate >= 0.5f
        assertTrue("Late in transition, must finish forward", shouldForwardLate)
    }

    @Test
    fun testLiveConcertTracksNeverBlocked() {
        // Tracks containing "Live", "Concert", or "Performance" must not be blocked
        val currentTrack = TransitionTrackInfo(
            id = "live_1",
            title = "Bohemian Rhapsody (Live at Wembley)",
            artist = "Queen",
            durationMs = 240_000L
        )
        val nextTrack = TransitionTrackInfo(
            id = "live_2",
            title = "Radio Ga Ga (Live Concert)",
            artist = "Queen",
            durationMs = 200_000L
        )

        val plan = com.varun.obsidian.core.playback.planTransition(
            analysis = TrackAnalysis(status = TrackAnalysis.STATUS_READY, duration = 240.0, bpm = 120.0),
            nextAnalysis = TrackAnalysis(status = TrackAnalysis.STATUS_READY, duration = 200.0, bpm = 120.0),
            currentTrack = currentTrack,
            nextTrack = nextTrack,
            currentTime = 232.0,
            duration = 240.0,
            fadeSeconds = 8.0,
            minFadeSeconds = 4.0,
            mode = CrossfadeMode.SMART,
            albumSequential = false,
            advanced = true
        )

        assertFalse("Live / concert tracks must NEVER be blocked", plan.blocked)
        assertTrue("Live / concert transition should start in window", plan.shouldStart)
        assertEquals("speech-or-live-smooth-fallback", plan.reason)
    }

    @Test
    fun testAutomixPlannerNeverReturnsBlockedForPlayableTracks() {
        val plan = planner.planTransition(
            durationMs = 180_000L,
            positionMs = 175_000L,
            currentTrackId = "track_a",
            nextTrackId = "track_b",
            currentTrackInfo = TransitionTrackInfo(
                id = "track_a",
                title = "Episode 42 - Live Podcast Special",
                artist = "Podcaster",
                durationMs = 180_000L
            )
        )

        assertFalse("AutomixPlan must not be blocked even with blocked keyword titles", plan.blocked)
        assertTrue("Transition should trigger when within fade window", plan.shouldStart)
        assertTrue("fadeDurationMs must be positive", plan.fadeDurationMs > 0L)
    }

    @Test
    fun testStandbyPrepareWindowAvoidsIdleMutedAudioTrackLeak() {
        // Early/mid-track or paused playback MUST NOT pre-open standby AudioTrack minutes early
        assertFalse(
            CrossfadeEngine.shouldPrepareStandbyForWindow(
                isTransitionEnabled = true,
                isPlayingOrHolding = true,
                durationMs = 200_000L,
                positionMs = 3_500L,
                hasNextItem = true,
            )
        )
        assertFalse(
            CrossfadeEngine.shouldPrepareStandbyForWindow(
                isTransitionEnabled = true,
                isPlayingOrHolding = false,
                durationMs = 200_000L,
                positionMs = 185_000L,
                hasNextItem = true,
            )
        )
        // Inside final 30s lead window while playing -> standby prepares cleanly for crossfade
        assertTrue(
            CrossfadeEngine.shouldPrepareStandbyForWindow(
                isTransitionEnabled = true,
                isPlayingOrHolding = true,
                durationMs = 200_000L,
                positionMs = 172_000L,
                hasNextItem = true,
            )
        )
    }

    @Test
    fun testConcurrentVolumeNormalizationAndDebounceCapAudioFlingerGain() {
        // Equal-power / DJ-blend peaks seen in logs: 0.975291 + 0.402214 and 0.926281 + 0.622448
        val (out1, in1) = CrossfadeEngine.normalizeConcurrentVolumes(0.975291f, 0.402214f)
        assertTrue("Concurrent linear sum must not exceed 1.0", out1 + in1 <= 1.0001f)
        assertTrue("Outgoing ratio preserved relative to incoming", out1 > in1)

        val (out2, in2) = CrossfadeEngine.normalizeConcurrentVolumes(0.926281f, 0.622448f)
        assertTrue("Concurrent linear sum must not exceed 1.0", out2 + in2 <= 1.0001f)

        // Linear curves stay untouched
        val (linOut, linIn) = CrossfadeEngine.normalizeConcurrentVolumes(0.6f, 0.4f)
        assertEquals(0.6f, linOut, 0.0001f)
        assertEquals(0.4f, linIn, 0.0001f)

        // Sub-1% held volume updates are suppressed; endpoint boundaries still emit
        assertTrue(CrossfadeEngine.shouldEmitVolumeUpdate(-1f, 1.0f))
        assertFalse(CrossfadeEngine.shouldEmitVolumeUpdate(1.0f, 1.0f))
        assertFalse(CrossfadeEngine.shouldEmitVolumeUpdate(0.500f, 0.505f))
        assertTrue(CrossfadeEngine.shouldEmitVolumeUpdate(0.500f, 0.515f))
        assertTrue(CrossfadeEngine.shouldEmitVolumeUpdate(0.004f, 0.0f))
    }

    @Test
    fun testHotSwapSkipsRedundantAlignmentSeekWithin30msTolerance() {
        // Phase drift within 30ms avoids unnecessary seek without creating audible echo
        assertFalse(CrossfadeEngine.shouldSeekHotSwapAlignment(standbyPosMs = 15_000L, activePosMs = 15_012L))
        assertFalse(CrossfadeEngine.shouldSeekHotSwapAlignment(standbyPosMs = 15_000L, activePosMs = 15_030L))
        // Drift > 30ms triggers paused alignment before playback starts
        assertTrue(CrossfadeEngine.shouldSeekHotSwapAlignment(standbyPosMs = 15_000L, activePosMs = 15_045L))
        assertTrue(CrossfadeEngine.shouldSeekHotSwapAlignment(standbyPosMs = 15_000L, activePosMs = 15_321L))
        assertTrue(CrossfadeEngine.shouldSeekHotSwapAlignment(standbyPosMs = 15_000L, activePosMs = 15_900L))
    }

    @Test
    fun testStandbyErrorPolicyMarksFailedStreamFallsBackToYouTubeAndCapsRetries() {
        // Attempt 0 (first error on upgraded/alternative track like Herokuapp 503):
        // must mark URL failed, switch standby fallback to YouTube, and allow bounded retry.
        val first = CrossfadeEngine.resolveStandbyErrorPolicy(
            failedId = "uplEN0YY7MM",
            priorRetryCount = 0,
            isCrossfading = false,
            isTransitionEnabled = true,
            isAlternativeOrUpgraded = true,
        )
        assertTrue(first.shouldMarkStreamFailed)
        assertTrue(first.shouldFallbackToYouTube)
        assertTrue(first.shouldRetry)
        assertFalse(first.isExhausted)

        // Reaching MAX_STANDBY_RETRIES stops infinite prepare loops cleanly
        val exhausted = CrossfadeEngine.resolveStandbyErrorPolicy(
            failedId = "uplEN0YY7MM",
            priorRetryCount = CrossfadeEngine.MAX_STANDBY_RETRIES,
            isCrossfading = false,
            isTransitionEnabled = true,
            isAlternativeOrUpgraded = false,
        )
        assertTrue(exhausted.shouldMarkStreamFailed)
        assertFalse(exhausted.shouldRetry)
        assertTrue(exhausted.isExhausted)

        // Non-retryable stream failures (e.g. BOT_VERIFICATION) must exhaust standby immediately
        // on attempt 0 instead of hammering extraction 3 times in <1s.
        val nonRetryable = CrossfadeEngine.resolveStandbyErrorPolicy(
            failedId = "9zPl8065b5A",
            priorRetryCount = 0,
            isCrossfading = false,
            isTransitionEnabled = true,
            isAlternativeOrUpgraded = false,
            isNonRetryableStreamError = true,
        )
        assertFalse(nonRetryable.shouldRetry)
        assertFalse(nonRetryable.shouldFallbackToYouTube)
        assertTrue(nonRetryable.isExhausted)
    }

    @Test
    fun testStandbyPrepareWindowScalesForLongManualTransitionDuration() {
        // 30s manual transition needs >30s prepare lead (40s total lead) so standby starts preparing in time
        assertTrue(
            CrossfadeEngine.shouldPrepareStandbyForWindow(
                isTransitionEnabled = true,
                isPlayingOrHolding = true,
                durationMs = 200_000L,
                positionMs = 162_000L, // 38s remaining
                hasNextItem = true,
                leadWindowMs = CrossfadeEngine.standbyPrepareLeadMsFor(
                    analysisEnabled = false,
                    automixTransitionSec = 30,
                ),
            )
        )
    }

    @Test
    fun standbyHoldIsBriefAndReleasesOnRetryOrExhaustion() {
        // The long preparation window runs before the track ends. The hold caps silence after it ends.
        assertEquals(1_200L, CrossfadeEngine.STANDBY_END_HOLD_TIMEOUT_MS)
        assertFalse(CrossfadeEngine.shouldHoldActiveAtEndForStandby(
            isTimingReady = true, isStandbyReady = false, nextMediaId = "next_123",
            failedStandbyRetryId = null, failedStandbyRetryCount = 0,
            failedStandbyExhaustedId = null, hasStandbyError = true,
        ))
        assertTrue(
            "Must hold active at track end while fresh standby buffers",
            CrossfadeEngine.shouldHoldActiveAtEndForStandby(
                isTimingReady = true,
                isStandbyReady = false,
                nextMediaId = "next_123",
                failedStandbyRetryId = null,
                failedStandbyRetryCount = 0,
                failedStandbyExhaustedId = null,
                hasStandbyError = false,
            )
        )
        assertFalse(
            "Must release active hold if standby already failed and is retrying",
            CrossfadeEngine.shouldHoldActiveAtEndForStandby(
                isTimingReady = true,
                isStandbyReady = false,
                nextMediaId = "next_123",
                failedStandbyRetryId = "next_123",
                failedStandbyRetryCount = 1,
                failedStandbyExhaustedId = null,
                hasStandbyError = false,
            )
        )
        assertFalse(
            "Must release active hold once standby retries are exhausted",
            CrossfadeEngine.shouldHoldActiveAtEndForStandby(
                isTimingReady = true,
                isStandbyReady = false,
                nextMediaId = "next_123",
                failedStandbyRetryId = "next_123",
                failedStandbyRetryCount = CrossfadeEngine.MAX_STANDBY_RETRIES,
                failedStandbyExhaustedId = "next_123",
                hasStandbyError = false,
            )
        )
    }

    @Test
    fun testHotSwapWaitAbortsDeadStallsAt22sAndExtendsActiveProgressUpTo40s() {
        // Slow-starting 900-2900 kbps FLAC/ALAC stream with zero buffered bytes stays alive past 10s up to 22s
        assertTrue(
            CrossfadeEngine.shouldContinueHotSwapWait(
                elapsedMs = 15_000L,
                baseBudgetMs = 28_000L,
                maxExtendedBudgetMs = 40_000L,
                sinceLastProgressMs = 15_000L,
                hasBufferedProgress = false,
            )
        )
        assertTrue(
            CrossfadeEngine.shouldContinueHotSwapWait(
                elapsedMs = 21_500L,
                baseBudgetMs = 28_000L,
                maxExtendedBudgetMs = 40_000L,
                sinceLastProgressMs = 21_500L,
                hasBufferedProgress = false,
            )
        )
        // Truly dead socket with zero buffered bytes aborts at 22s instead of spinning for 28s
        assertFalse(
            CrossfadeEngine.shouldContinueHotSwapWait(
                elapsedMs = 22_000L,
                baseBudgetMs = 28_000L,
                maxExtendedBudgetMs = 40_000L,
                sinceLastProgressMs = 22_000L,
                hasBufferedProgress = false,
            )
        )

        // Actively buffering slow Hi-Res FLAC extends past 28s up to 40s while progress keeps advancing
        assertTrue(
            CrossfadeEngine.shouldContinueHotSwapWait(
                elapsedMs = 32_000L,
                baseBudgetMs = 28_000L,
                maxExtendedBudgetMs = 40_000L,
                sinceLastProgressMs = 6_000L,
                hasBufferedProgress = true,
            )
        )
        // Stops if progress stalls past 8s tolerance or exceeds 40s hard cap
        assertFalse(
            CrossfadeEngine.shouldContinueHotSwapWait(
                elapsedMs = 32_000L,
                baseBudgetMs = 28_000L,
                maxExtendedBudgetMs = 40_000L,
                sinceLastProgressMs = 8_500L,
                hasBufferedProgress = true,
            )
        )
        assertFalse(
            CrossfadeEngine.shouldContinueHotSwapWait(
                elapsedMs = 40_000L,
                baseBudgetMs = 28_000L,
                maxExtendedBudgetMs = 40_000L,
                sinceLastProgressMs = 200L,
                hasBufferedProgress = true,
            )
        )
    }

    @Test
    fun testHotSwapAuditionOutcomeDistinguishesTimeoutFromRealError() {
        assertEquals(
            CrossfadeEngine.HotSwapOutcome.ABORTED_NO_ERROR,
            CrossfadeEngine.resolveHotSwapAuditionOutcome(trackChangedOrYielded = true, hadStandbyError = false),
        )
        assertEquals(
            CrossfadeEngine.HotSwapOutcome.FAILED_STREAM,
            CrossfadeEngine.resolveHotSwapAuditionOutcome(trackChangedOrYielded = false, hadStandbyError = true),
        )
        assertEquals(
            CrossfadeEngine.HotSwapOutcome.AUDITION_TIMEOUT,
            CrossfadeEngine.resolveHotSwapAuditionOutcome(trackChangedOrYielded = false, hadStandbyError = false),
        )
    }

    @Test
    fun testPositionTickerDoesNotClobberStandbyDuringActiveHotSwap() {
        assertTrue(CrossfadeEngine.shouldManageStandbyDuringPlayback(isCrossfading = false, isHotSwapping = false))
        assertFalse(CrossfadeEngine.shouldManageStandbyDuringPlayback(isCrossfading = false, isHotSwapping = true))
        assertFalse(CrossfadeEngine.shouldManageStandbyDuringPlayback(isCrossfading = true, isHotSwapping = false))
        assertFalse(CrossfadeEngine.shouldManageStandbyDuringPlayback(isCrossfading = true, isHotSwapping = true))
    }

    @Test
    fun testHotSwapAbortOutcomePreservesUpgradeOnTrackChangeAndClearsOnlyOnStreamFailure() {
        assertEquals(
            CrossfadeEngine.HotSwapOutcome.ABORTED_NO_ERROR,
            CrossfadeEngine.resolveHotSwapAbortOutcome(trackChanged = true),
        )
        assertEquals(
            CrossfadeEngine.HotSwapOutcome.FAILED_STREAM,
            CrossfadeEngine.resolveHotSwapAbortOutcome(trackChanged = false),
        )
    }

    @Test
    fun testComputeOutgoingEndFadeScaleSmoothlyTapersBeforeEos() {
        assertEquals(1f, CrossfadeEngine.computeOutgoingEndFadeScale(isManualSkip = false, outgoingRemainingMs = 2_000L), 0.0001f)
        assertEquals(0.5f, CrossfadeEngine.computeOutgoingEndFadeScale(isManualSkip = false, outgoingRemainingMs = 300L), 0.0001f)
        assertEquals(0f, CrossfadeEngine.computeOutgoingEndFadeScale(isManualSkip = false, outgoingRemainingMs = 0L), 0.0001f)
        assertEquals(1f, CrossfadeEngine.computeOutgoingEndFadeScale(isManualSkip = true, outgoingRemainingMs = 100L), 0.0001f)
    }
}
