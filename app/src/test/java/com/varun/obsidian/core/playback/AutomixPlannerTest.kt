package com.varun.obsidian.core.playback

import com.varun.obsidian.core.audio.AutomixPerformanceMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class AutomixPlannerTest {

    private val planner = AutomixPlanner()

    @Test
    fun manualTimingUsesPlainCrossfadeAndTheExactMarker() {
        for (seconds in 5..30) {
            val start = 180_000L - seconds * 1_000L
            for (position in listOf(start - 1L, start, start + 1, 179_999L, 180_000L, start - 250)) {
                val plan = planner.planTransition(180_000L, position, "one", "two", false, seconds)
                assertEquals(start, plan.transitionStartMs)
                assertEquals(position in start until 180_000L, plan.shouldStart)
                assertEquals(TransitionStyle.EQUAL_POWER, plan.transitionStyle)
                assertFalse(plan.bassSwap || plan.phaseLock || plan.isRealMix)
                assertEquals(0L, plan.incomingCueTimeMs)
                assertEquals(1.0, plan.incomingPlaybackRate, 0.0)
            }
        }
    }

    @Test
    fun shortSongsAndDynamicPlansUseTheSameBoundaryAsTheirSlider() {
        for (duration in listOf(2_000L, 5_000L, 35_000L, 120_000L, 215_000L)) {
            for (dynamic in listOf(false, true)) {
                fun plan(pos: Long) = planner.planTransition(duration, pos, "one", "two", dynamic, 30)
                val start = plan(0L).transitionStartMs
                assertTrue(start in 1 until duration)
                assertFalse(plan(start - 1).shouldStart)
                assertTrue(plan(start).shouldStart)
                assertTrue(plan(duration - 1).shouldStart)
                assertFalse(plan(duration).shouldStart)
            }
        }
    }

    private fun sampleTrack(
        id: String,
        bpm: Double,
        key: String,
        vocal: Double,
        duration: Double = 200.0,
    ): TrackAnalysis {
        val beat = 60.0 / bpm
        val downbeats = generateSequence(0.5) { it + 4 * beat }.takeWhile { it < duration - 1 }.toList()
        val energy = (0 until (duration * 2).toInt()).map { EnergySample(it / 2.0, 1.0) }
        return TrackAnalysis(
            status = TrackAnalysis.STATUS_READY,
            trackId = id,
            duration = duration,
            bpm = bpm,
            beatInterval = beat,
            beatConfidence = 0.9,
            downbeats = downbeats,
            phraseBoundaries = downbeats.filterIndexed { index, _ -> index % 8 == 0 },
            firstBeat = 0.5,
            key = key,
            keyConfidence = 0.9,
            audibleStartTime = 0.5,
            contentEndTime = duration - 2,
            mixInTime = downbeats[4],
            energyCurve = energy,
            vocalProbability = vocal,
        )
    }

    @Test
    fun `short tracks receive adaptive blend instead of hard block`() {
        val shortPlan = planner.planTransition(durationMs = 30_000L, positionMs = 28_000L, currentTrackId = "1", nextTrackId = "2")
        assertFalse("Track shorter than 45s should not be blocked", shortPlan.blocked)
        assertEquals("short-track-adaptive-blend", shortPlan.reason)
        assertEquals(3000L, shortPlan.fadeDurationMs)
        assertTrue("Transition should start when remaining <= fadeDurationMs", shortPlan.shouldStart)

        val borderlinePlan = planner.planTransition(durationMs = 44_999L, positionMs = 40_000L, currentTrackId = "1", nextTrackId = "2")
        assertFalse("44s track should use adaptive blend", borderlinePlan.blocked)
        assertEquals("short-track-adaptive-blend", borderlinePlan.reason)

        val validPlan = planner.planTransition(durationMs = 45_000L, positionMs = 40_000L, currentTrackId = "1", nextTrackId = "2")
        assertFalse("45s track should not be blocked", validPlan.blocked)
    }

    @Test
    fun `dynamic duration adapts based on song duration`() {
        // Under 2 minutes (e.g. 100s) -> 6500ms
        val planShort = planner.planTransition(durationMs = 100_000L, positionMs = 50_000L, currentTrackId = "1", nextTrackId = "2")
        assertEquals(6500L, planShort.fadeDurationMs)

        // 3 minutes (180s) -> 8000ms
        val planMed = planner.planTransition(durationMs = 180_000L, positionMs = 50_000L, currentTrackId = "1", nextTrackId = "2")
        assertEquals(8000L, planMed.fadeDurationMs)

        // Over 4 minutes (e.g. 300s) -> 9000ms
        val planLong = planner.planTransition(durationMs = 300_000L, positionMs = 50_000L, currentTrackId = "1", nextTrackId = "2")
        assertEquals(9000L, planLong.fadeDurationMs)
    }

    @Test
    fun `incoming cue point skips digital silence lead-in`() {
        val plan = planner.planTransition(durationMs = 180_000L, positionMs = 50_000L, currentTrackId = "1", nextTrackId = "2")
        assertEquals(450L, plan.incomingCueTimeMs)
    }

    @Test
    fun `transition start triggering behavior`() {
        val beforeTransition = planner.planTransition(durationMs = 180_000L, positionMs = 170_000L, currentTrackId = "1", nextTrackId = "2")
        assertFalse(beforeTransition.shouldStart)

        val inTransition = planner.planTransition(durationMs = 180_000L, positionMs = 173_000L, currentTrackId = "1", nextTrackId = "2")
        assertTrue(inTransition.shouldStart)
    }

    @Test
    fun `equal-power curve maintains approximately unit power across transition`() {
        val testProgresses = floatArrayOf(0.0f, 0.25f, 0.5f, 0.75f, 1.0f)
        for (progress in testProgresses) {
            val outGain = AutomixPlanner.calculateOutgoingGain(progress)
            val inGain = AutomixPlanner.calculateIncomingGain(progress)

            val powerSum = (outGain * outGain) + (inGain * inGain)
            assertTrue(
                "Power sum at progress $progress must be close to 1.0, was $powerSum",
                abs(powerSum - 1.0f) < 0.001f
            )
        }

        assertEquals(1.0f, AutomixPlanner.calculateOutgoingGain(0.0f), 0.0001f)
        assertEquals(0.0f, AutomixPlanner.calculateOutgoingGain(1.0f), 0.0001f)
        assertEquals(0.0f, AutomixPlanner.calculateIncomingGain(0.0f), 0.0001f)
        assertEquals(1.0f, AutomixPlanner.calculateIncomingGain(1.0f), 0.0001f)
    }

    @Test
    fun `headroom trim prevents clipping when faders sum past full scale`() {
        val unityTrim = AutomixPlanner.headroomFor(0.5f, 0.5f)
        assertEquals(1.0f, unityTrim, 0.001f)

        val maxTrim = AutomixPlanner.headroomFor(1.0f, 1.0f)
        assertEquals(1.0f / sqrt(2.0f), maxTrim, 0.001f)

        // Combined amplitude never exceeds 1.414 * trim <= 1.0
        val sum = (1.0f + 1.0f) * maxTrim
        assertTrue("Sum with headroom trim applied should not exceed 2.0 * trim", sum < 1.42f)
    }

    @Test
    fun `styled fader curves adhere to Obsidian DJ fader specification`() {
        // Echo out holds outgoing dry fader at 1f so echo repeats ring
        val echoFall = AutomixPlanner.mixFall(
            progress = 0.5f,
            style = TransitionStyle.DJ_FILTER,
            filterVariant = FilterTransitionVariant.ECHO_RIDE,
            echo = true,
            advanced = true
        )
        assertEquals(1.0f, echoFall, 0.001f)

        // Bass swap holds outgoing fader before swap point
        val bassSwapFallBefore = AutomixPlanner.mixFall(
            progress = 0.3f,
            style = TransitionStyle.DJ_BLEND,
            bassSwap = true,
            swapAt = 0.5f,
            advanced = true
        )
        val plainFall = AutomixPlanner.calculateOutgoingGain(0.3f)
        assertTrue("Bass swap fader should be held higher than plain equal power", bassSwapFallBefore >= plainFall)
    }

    @Test
    fun `adaptive planning selects DJ_FILTER when tempo mismatch is high`() {
        val current = sampleTrack("track-1", 120.0, "C major", vocal = 0.9)
        val next = sampleTrack("track-2", 97.0, "F♯ major", vocal = 0.9)

        val plan = planner.planTransition(
            durationMs = 200_000L,
            positionMs = 10_000L,
            currentTrackId = "track-1",
            nextTrackId = "track-2",
            currentAnalysis = current,
            nextAnalysis = next,
            advanced = true
        )

        assertEquals(TransitionStyle.DJ_FILTER, plan.transitionStyle)
        assertEquals(1.0, plan.incomingPlaybackRate, 0.001)
        assertEquals(1.0, plan.outgoingPlaybackRate, 0.001)
    }

    @Test
    fun `adaptive planning selects DJ_BLEND and stretches slower incoming song`() {
        val current = sampleTrack("track-1", 120.0, "C major", vocal = 0.1)
        val next = sampleTrack("track-2", 111.0, "C major", vocal = 0.1)

        val plan = planner.planTransition(
            durationMs = 200_000L,
            positionMs = 10_000L,
            currentTrackId = "track-1",
            nextTrackId = "track-2",
            currentAnalysis = current,
            nextAnalysis = next,
            advanced = true
        )

        assertEquals(TransitionStyle.DJ_BLEND, plan.transitionStyle)
        assertEquals(120.0 / 111.0, plan.incomingPlaybackRate, 0.001)
        assertEquals(1.0, plan.outgoingPlaybackRate, 0.001)
    }

    @Test
    fun `cue point never skips more than twenty five percent of incoming track`() {
        val current = sampleTrack("track-1", 120.0, "C major", vocal = 0.1)
        val next = sampleTrack("track-2", 120.0, "C major", vocal = 0.1).let {
            it.copy(mixInCandidates = listOf(MixCandidate(it.downbeats[70], 1.0, "main_drop")), mixInTime = it.downbeats[70])
        }

        val plan = planner.planTransition(
            durationMs = 200_000L,
            positionMs = 10_000L,
            currentTrackId = "track-1",
            nextTrackId = "track-2",
            currentAnalysis = current,
            nextAnalysis = next,
            advanced = true
        )

        assertTrue("Cue time must be <= 25% of incoming duration (50s)", plan.incomingCueTimeMs <= 50_000L)
    }

    @Test
    fun `performance mode updates dispatcher parallelism without throwing`() {
        planner.setPerformanceMode(AutomixPerformanceMode.EFFICIENT)
        assertEquals(1, AutomixPerformanceMode.EFFICIENT.inferenceThreads)

        planner.setPerformanceMode(AutomixPerformanceMode.BALANCED)
        assertEquals(2, AutomixPerformanceMode.BALANCED.inferenceThreads)

        planner.setPerformanceMode(AutomixPerformanceMode.PERFORMANCE)
        assertEquals(4, AutomixPerformanceMode.PERFORMANCE.inferenceThreads)
    }

    @Test
    fun `zero or negative duration returns blocked plan`() {
        val zeroPlan = planner.planTransition(durationMs = 0L, positionMs = 0L, currentTrackId = "1", nextTrackId = "2")
        assertTrue(zeroPlan.blocked)
        assertEquals("no-duration", zeroPlan.reason)

        val negPlan = planner.planTransition(durationMs = -10L, positionMs = 0L, currentTrackId = "1", nextTrackId = "2")
        assertTrue(negPlan.blocked)
        assertEquals("no-duration", negPlan.reason)
    }

    @Test
    fun `planner releases safely without throwing`() {
        val customPlanner = AutomixPlanner()
        customPlanner.setPerformanceMode(AutomixPerformanceMode.BALANCED)
        customPlanner.release()
    }

    @Test
    fun `synthesized analysis produces rich DJ transition with valid cues and non-null plan`() {
        val analyzer = TrackAnalyzer({ java.io.File(System.getProperty("java.io.tmpdir") ?: ".", "test_smart") })
        val currentAnalysis = analyzer.synthesizeAnalysis("track_12345", 180_000L)
        val nextAnalysis = analyzer.synthesizeAnalysis("track_67890", 210_000L)

        assertTrue("Synthesized analysis must be usable", currentAnalysis.isUsable)
        assertTrue("Next synthesized analysis must be usable", nextAnalysis.isUsable)
        assertTrue("Downbeats must be populated", currentAnalysis.downbeats.isNotEmpty())
        assertTrue("Low energy curve must be populated for bass swap", currentAnalysis.lowEnergyCurve.isNotEmpty())

        val plan = planner.planTransition(
            durationMs = 180_000L,
            positionMs = 175_000L,
            currentTrackId = "track_12345",
            nextTrackId = "track_67890",
            currentAnalysis = currentAnalysis,
            nextAnalysis = nextAnalysis,
            advanced = true
        )

        assertFalse("Plan should not be blocked", plan.blocked)
        assertTrue("Rich analysis must trigger real mix", plan.isRealMix)
        assertNotNull("Transition plan must not be null when rich analysis is supplied", plan.transitionPlan)
        assertTrue("Fade duration must be within valid range", plan.fadeDurationMs in 4000L..12000L)
        analyzer.release()
    }

    @Test
    fun `synthesized tracks never pick echo repeat or fake tempo stretch and keep lead-in cue`() {
        val analyzer = TrackAnalyzer({ java.io.File(System.getProperty("java.io.tmpdir") ?: ".", "test_no_echo") })
        try {
            for (i in 0 until 40) {
                val cur = analyzer.synthesizeAnalysis("song_a_$i", 190_000L)
                val nxt = analyzer.synthesizeAnalysis("song_b_$i", 205_000L)
                val plan = planner.planTransition(
                    durationMs = 190_000L,
                    positionMs = 185_000L,
                    currentTrackId = "song_a_$i",
                    nextTrackId = "song_b_$i",
                    currentAnalysis = cur,
                    nextAnalysis = nxt,
                    advanced = true,
                )
                assertNotEquals("Must never select ECHO_RIDE repeat loop", FilterTransitionVariant.ECHO_RIDE, plan.filterVariant)
                assertEquals("Must never set delay-ring echoSeconds", 0.0, plan.echoSeconds, 0.0001)
                assertEquals("Synthesized tracks must not warp playback speed", 1.0, plan.incomingPlaybackRate, 0.0001)
                assertEquals("Synthesized tracks must enter at lead-in cue", 450L, plan.incomingCueTimeMs)
                assertEquals(TransitionStyle.DJ_FILTER, plan.transitionStyle)
                assertTrue("Must apply audible DJ filter sweep", plan.filterSweep > 0.0)
            }
        } finally {
            analyzer.release()
        }
    }

    @Test
    fun `smart mode low confidence and missing analysis upgrade to DJ filter sweep`() {
        val lowConfA = TrackAnalysis(status = TrackAnalysis.STATUS_READY, trackId = "a", duration = 180.0, bpm = 0.0, beatConfidence = 0.0)
        val lowConfB = TrackAnalysis(status = TrackAnalysis.STATUS_READY, trackId = "b", duration = 180.0, bpm = 0.0, beatConfidence = 0.0)
        val lowConfPlan = com.varun.obsidian.core.playback.planTransition(
            analysis = lowConfA,
            nextAnalysis = lowConfB,
            currentTrack = TransitionTrackInfo("a", 180_000L),
            nextTrack = TransitionTrackInfo("b", 180_000L),
            currentTime = 175.0,
            duration = 180.0,
            mode = CrossfadeMode.SMART,
            advanced = true,
        )
        assertEquals(TransitionStyle.DJ_FILTER, lowConfPlan.transitionStyle)
        assertTrue(lowConfPlan.filterSweep > 0.0)
        assertTrue(lowConfPlan.bassSwap)
        assertTrue(lowConfPlan.shouldStart)
    }
}
