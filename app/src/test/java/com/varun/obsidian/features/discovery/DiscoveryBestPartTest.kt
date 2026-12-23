package com.varun.obsidian.features.discovery

import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.core.playback.AutomixPlanner
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiscoveryBestPartTest {
    @get:Rule val temp = TemporaryFolder()

    private val id = "peakSong123"
    private val curve = Heatmap(2000, List(100) { when (it) {
        0 -> 1f
        in 35..45 -> 0.8f
        else -> 0.1f
    } })
    private fun line(at: Long, text: String) = LyricLine(at, at + 1000, text)
    private val lyrics = listOf(line(8_000, "intro"), line(22_000, "Echo"), line(27_000, "Here we go"),
        line(70_400, "a different line"), line(98_000, "ECHO!"), line(102_000, "Here we go."))

    private fun response(video: String = id, legacy: Boolean = false, skip: Int = -1): JsonObject {
        val points = buildJsonArray {
            for (i in curve.intensity.indices.reversed()) {
                if (i == skip) continue
                val marker = buildJsonObject {
                    put(if (legacy) "timeRangeStartMillis" else "startMillis", (i * 2000).toString())
                    put("durationMillis", 2000)
                    put(if (legacy) "heatMarkerIntensityScoreNormalized" else "intensityScoreNormalized", curve.intensity[i])
                }
                if (legacy) addJsonObject { put("heatMarkerRenderer", marker) } else add(marker)
            }
        }
        return buildJsonObject {
            putJsonObject("currentVideoEndpoint") { putJsonObject("watchEndpoint") { put("videoId", video) } }
            if (legacy) putJsonObject("heatmapRenderer") { put("heatMarkers", points) }
            else putJsonArray("mutations") {
                addJsonObject {
                    putJsonObject("macroMarkersListEntity") {
                        putJsonObject("markersList") {
                            put("markerType", "MARKER_TYPE_HEATMAP")
                            put("markers", points)
                        }
                    }
                }
            }
        }
    }

    @Test fun parsesBothWebFormatsInOrderAndRejectsMissingSegments() {
        assertEquals(curve, BestPart.parseHeatmap(response()))
        assertEquals(curve, BestPart.parseHeatmap(response(legacy = true)))
        assertNull(BestPart.parseHeatmap(response(skip = 20)))
        assertNull(BestPart.parseHeatmap(buildJsonObject {}))
    }

    @Test fun realPeakBeatsIntroAndEarlierChorusThenSnapsToLine() {
        assertEquals(70_000L, BestPart.peakMs(curve))
        val evidence = DiscoveryEvidence(curve, lyrics)
        assertEquals(BestPartStart.Source.HEATMAP, evidence.pick(200_000).source)
        assertEquals(70_150L..100_150L, evidence.range(200_000))
        assertEquals(69_000L..99_000L, DiscoveryEvidence(curve).range(200_000))
    }

    @Test fun flatOrWrongLengthCurveUsesChorusIncludingShortHooks() {
        val flat = Heatmap(2000, List(100) { 0.4f })
        assertEquals(BestPartStart.Source.LYRICS, DiscoveryEvidence(flat, lyrics).pick(200_000).source)
        assertEquals(21_750L..51_750L, DiscoveryEvidence(curve, lyrics).range(180_000))
        assertEquals(21_750L..51_750L, DiscoveryEvidence(lines = lyrics.reversed()).range(200_000))
    }

    @Test fun noEvidenceKeepsOriginalSampleAndNeverOverruns() {
        val empty = DiscoveryEvidence()
        assertEquals(BestPartStart.Source.FALLBACK, empty.pick(200_000).source)
        assertEquals(60_000L..90_000L, empty.range(200_000))
        assertNull(empty.range(0L))
        assertNull(empty.range(29_999L))
        assertEquals(0L..30_000L, empty.range(30_000))
        assertEquals(4_000L..34_000L, empty.range(35_000))
        val tail = Heatmap(2000, List(100) { if (it in 85..91) 1f else 0.1f })
        assertEquals(170_000L..200_000L, DiscoveryEvidence(tail, listOf(line(171_000, "end"))).range(200_000))
    }

    @Test fun everyDetectedRangeFitsTheActualMediaDuration() {
        for (ms in listOf(60_000L, 74_000L, 180_000L, 246_000L, 329_000L, 620_000L)) {
            for (peak in 0 until 100 step 3) {
                val heat = Heatmap(ms / 100, List(100) { if (it in peak..peak + 5) 1f else 0.17f })
                val evidence = DiscoveryEvidence(heat, listOf(line(peak * heat.segmentMs + 950L, "snap")))
                val clip = requireNotNull(evidence.range(ms))
                assertTrue(clip.first >= 0 && clip.last <= ms)
                assertEquals(30_000L, clip.last - clip.first)
            }
        }
    }

    @Test fun weakDataAndInvalidTimingCannotForceAPeak() {
        val weak = Heatmap(2000, List(100) { if (it in 35..45) 0.11f else 0.1f })
        assertNull(BestPart.peakMs(weak))
        assertNull(BestPart.peakMs(Heatmap(0, curve.intensity), 200_000L))
        assertNull(BestPart.peakMs(Heatmap(10_000, listOf(1f, 0f, 0.1f)), 200_000L))
        val mismatched = lyrics + line(300_000L, "a longer recording")
        assertEquals(BestPartStart.Source.FALLBACK, DiscoveryEvidence(weak, mismatched).pick(200_000).source)
        assertEquals(69_000L..99_000L, DiscoveryEvidence(curve, mismatched).range(200_000))
    }

    @Test fun successSurvivesReopeningAndStaleCacheSurvivesNetworkFailure() = runBlocking {
        val folder = temp.newFolder()
        var calls = 0
        val cache = DiscoveryHeatmaps(folder) { calls++; response() }
        assertEquals(curve, cache.load(id))
        val reopened = DiscoveryHeatmaps(folder) { calls++; throw IOException() }
        assertEquals(curve, reopened.load(id))
        assertEquals(1, calls)
        assertTrue(folder.listFiles()!!.single().setLastModified(1000L))
        assertEquals(curve, reopened.load(id))
        assertEquals(2, calls)
    }

    @Test fun noCachingGuessesAndNeverUseAnotherVideosMarkers() = runBlocking {
        var calls = 0
        val cache = DiscoveryHeatmaps(temp.newFolder()) {
            when (++calls) {
                1 -> null
                2 -> response("otherSong12")
                3 -> buildJsonObject {}
                else -> response()
            }
        }
        assertNull(cache.load("content://media/x"))
        assertEquals(0, calls)
        repeat(3) { assertNull(cache.load(id)) }
        assertEquals(curve, cache.load(id))
        assertEquals(4, calls)
    }

    @Test(expected = CancellationException::class)
    fun swipingCancelsLookupInsteadOfReturningFallback() {
        runBlocking {
            DiscoveryHeatmaps(temp.newFolder()) { throw CancellationException("swiped") }.load(id)
        }
    }

    @Test fun fadeUsesAutoMixOnlyInFinalFourSeconds() {
        assertEquals(26_000L, DISCOVER_FADE_START_MS)
        assertEquals(1f, discoveryGain(26_000L), 0f)
        assertEquals(AutomixPlanner.mixFall(0.5f), discoveryGain(28_000L), 0.0001f)
        var last = 1f
        for (time in 0L..30_000L step 10L) {
            val gain = discoveryGain(time)
            assertTrue(gain in 0f..last)
            last = gain
        }
        assertEquals(0f, discoveryGain(30_000L), 0f)
        assertEquals(1f, discoveryGain(0L), 0f)
    }
}
