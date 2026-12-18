package com.varun.obsidian.core.playback

import com.varun.obsidian.core.sources.SourceCandidate
import com.varun.obsidian.core.sources.TrackMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomixTimingAndAntiRemixTest {

    private val planner = AutomixPlanner()

    private fun create3MinTrackAnalysis(id: String, bpm: Double = 120.0): TrackAnalysis {
        val duration = 180.0
        val beat = 60.0 / bpm
        val downbeats = generateSequence(0.5) { it + 4 * beat }.takeWhile { it < duration - 1 }.toList()
        val energy = (0 until (duration * 2).toInt()).map { EnergySample(it / 2.0, 1.0) }
        val mixOut = downbeats.getOrNull(downbeats.size - 4) ?: (duration - 8.0)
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
            key = "C",
            keyConfidence = 0.9,
            audibleStartTime = 0.5,
            contentEndTime = duration - 1.5,
            mixInTime = downbeats[4],
            mixOutTime = mixOut,
            mixOutCandidates = listOf(
                MixCandidate(120.0, 0.95, "outro_start"), // Pathological candidate 60s before end
                MixCandidate(176.0, 0.75, "content_end")
            ),
            energyCurve = energy,
            vocalProbability = 0.5,
        )
    }

    @Test
    fun testAutomixTransitionWindowClampedToOutroOn3MinTrack() {
        val curAnalysis = create3MinTrackAnalysis("track-1")
        val nxtAnalysis = create3MinTrackAnalysis("track-2")

        // Test at 2:00 (120s into 180s track)
        val planAt2Min = planner.planTransition(
            durationMs = 180_000L,
            positionMs = 120_000L,
            currentTrackId = "track-1",
            nextTrackId = "track-2",
            currentAnalysis = curAnalysis,
            nextAnalysis = nxtAnalysis
        )

        // At 2 minutes (120s), 60 seconds are still remaining!
        // It MUST NOT trigger transition!
        assertFalse(
            "Automix must not trigger at 2:00 when 60 seconds are remaining in 3-minute song",
            planAt2Min.shouldStart
        )

        // The transition start marker must be in the final 18 seconds (>= 162,000 ms)
        assertTrue(
            "Transition start must be within the last 18 seconds (>= 162s), got ${planAt2Min.transitionStartMs / 1000}s",
            planAt2Min.transitionStartMs >= 162_000L
        )

        // At 2:45 (165s), approaching outro
        val planNearEnd = planner.planTransition(
            durationMs = 180_000L,
            positionMs = 175_000L,
            currentTrackId = "track-1",
            nextTrackId = "track-2",
            currentAnalysis = curAnalysis,
            nextAnalysis = nxtAnalysis
        )
        assertTrue(
            "Automix should be ready to start at 175s when 5s remain",
            planNearEnd.shouldStart
        )
    }

    @Test
    fun testRankMixOutCandidatesRejectsCandidatesMoreThan12SecondsEarly() {
        val analysis = create3MinTrackAnalysis("track-1")
        val ranked = rankMixOutCandidates(analysis, contentEnd = 178.5, duration = 180.0)

        // The candidate at 120.0s is 58.5s away from contentEnd and MUST be filtered out!
        assertTrue(
            "No candidate should be more than 12 seconds before contentEnd",
            ranked.all { (178.5 - it.time) <= MAX_DISCARDED_MUSIC_SECONDS }
        )
    }

    @Test
    fun testAntiRemixStrictMatchingInTitleSimilar() {
        // Target: original studio song
        val original = "Kesariya"

        // Candidate variants that must NEVER match
        val danceRemix = "Kesariya (Dance Remix)"
        val clubMix = "Kesariya (Club Mix)"
        val slowedReverb = "Kesariya - Slowed + Reverb"
        val acousticCover = "Kesariya (Acoustic Cover)"
        val livePerformance = "Kesariya (Live in Concert)"
        val lofiFlip = "Kesariya - Lofi Flip"
        val bassBoosted = "Kesariya [Bass Boosted]"

        assertFalse(TrackMatcher.isTitleSimilar(original, danceRemix))
        assertFalse(TrackMatcher.isTitleSimilar(original, clubMix))
        assertFalse(TrackMatcher.isTitleSimilar(original, slowedReverb))
        assertFalse(TrackMatcher.isTitleSimilar(original, acousticCover))
        assertFalse(TrackMatcher.isTitleSimilar(original, livePerformance))
        assertFalse(TrackMatcher.isTitleSimilar(original, lofiFlip))
        assertFalse(TrackMatcher.isTitleSimilar(original, bassBoosted))

        // Legitimate title variations of original SHOULD match
        val officialAudio = "Kesariya (Official Audio)"
        val lyricVideo = "Kesariya - Lyrical Video"
        val cleanSong = "Kesariya | Brahmastra"
        assertTrue(TrackMatcher.isTitleSimilar(original, officialAudio))
        assertTrue(TrackMatcher.isTitleSimilar(original, lyricVideo))
        assertTrue(TrackMatcher.isTitleSimilar(original, cleanSong))
    }

    @Test
    fun testRequestedRemixMatchesRemix() {
        // If user explicitly asks for a remix, the remix SHOULD match
        val targetRemix = "Levitating (Remix)"
        val candidateRemix = "Levitating - Remix by Blessed Madonna"
        assertTrue(TrackMatcher.isTitleSimilar(targetRemix, candidateRemix))

        // But original should not match when remix was explicitly wanted
        val original = "Levitating"
        assertFalse(TrackMatcher.isTitleSimilar(targetRemix, original))
    }

    @Test
    fun testExtractVersionsComprehensive() {
        val tags = TrackMatcher.extractVersions("Song (Dance Remix) [Slowed + Reverb] (Acoustic Cover)")
        assertTrue(tags.contains("remix"))
        assertTrue(tags.contains("dance"))
        assertTrue(tags.contains("slowed"))
        assertTrue(tags.contains("reverb"))
        assertTrue(tags.contains("acoustic"))
        assertTrue(tags.contains("cover"))
    }

    @Test
    fun testShouldStartNeverRevertsAfterPassingInteriorMixAnchor() {
        val analyzer = TrackAnalyzer({ java.io.File(System.getProperty("java.io.tmpdir") ?: ".", "test_smart_anchor") })
        try {
            val outgoingDurationMs = 205_361L
            val curAnalysis = analyzer.synthesizeAnalysis("YcDsm21VkGA", outgoingDurationMs)
            val nxtAnalysis = analyzer.synthesizeAnalysis("uplEN0YY7MM", 169_090L)

            var enteredWindow = false
            var firstStartMs = -1L
            var revertedAtMs = -1L
            var pos = 185_000L
            while (pos <= outgoingDurationMs - 500L) {
                val plan = planner.planTransition(
                    durationMs = outgoingDurationMs,
                    positionMs = pos,
                    currentTrackId = "YcDsm21VkGA",
                    nextTrackId = "uplEN0YY7MM",
                    analysisEnabled = true,
                    currentAnalysis = curAnalysis,
                    nextAnalysis = nxtAnalysis,
                )
                if (plan.shouldStart) {
                    if (!enteredWindow) {
                        enteredWindow = true
                        firstStartMs = pos
                    }
                } else if (enteredWindow) {
                    revertedAtMs = pos
                    break
                }
                pos += 250L
            }

            assertTrue("Automix should enter trigger window before track end", enteredWindow)
            assertEquals(
                "Once playback enters Automix window ($firstStartMs ms), shouldStart must not revert to false at $revertedAtMs ms",
                -1L,
                revertedAtMs,
            )
        } finally {
            analyzer.release()
        }
    }
}
