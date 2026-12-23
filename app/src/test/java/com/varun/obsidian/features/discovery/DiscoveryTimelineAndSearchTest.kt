package com.varun.obsidian.features.discovery

import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.core.music.SearchResult
import org.junit.Assert.*
import org.junit.Test

class DiscoveryTimelineAndSearchTest {

    @Test
    fun supportedDurationsAndNormalizationMatchSpec() {
        assertEquals(listOf(5, 10, 15, 30), DISCOVERY_CLIP_DURATIONS_SEC)
        assertEquals(5, normalizeDiscoveryClipSeconds(5))
        assertEquals(10, normalizeDiscoveryClipSeconds(10))
        assertEquals(15, normalizeDiscoveryClipSeconds(15))
        assertEquals(30, normalizeDiscoveryClipSeconds(30))
        assertEquals(30, normalizeDiscoveryClipSeconds(0))
        assertEquals(30, normalizeDiscoveryClipSeconds(20))
        assertEquals(30, normalizeDiscoveryClipSeconds(-5))
        assertEquals(15_000L, discoveryClipDurationMs(15))
    }

    @Test
    fun fadeIsSmoothAndMonotonicForEveryClipDuration() {
        for (sec in DISCOVERY_CLIP_DURATIONS_SEC) {
            val clipMs = sec * 1_000L
            val fadeStart = discoveryFadeStartMs(clipMs)
            assertTrue("fadeStart should be positive for ${sec}s", fadeStart > 0L)
            assertTrue("fadeStart should precede end for ${sec}s", fadeStart < clipMs)
            assertEquals(1f, discoveryGain(0L, clipMs), 0f)
            assertEquals(1f, discoveryGain(fadeStart, clipMs), 0f)
            var last = 1f
            for (ms in 0L..clipMs step 25L) {
                val gain = discoveryGain(ms, clipMs)
                assertTrue("gain out of bounds at $ms/$clipMs: $gain", gain in 0f..last + 0.0001f)
                last = gain
            }
            assertEquals(0f, discoveryGain(clipMs, clipMs), 0f)
        }
    }

    @Test
    fun customDurationRangesAndResetBestPartFitTrackDuration() {
        val heat = Heatmap(2_000L, List(100) { if (it in 40..48) 0.95f else 0.12f })
        val lyrics = listOf(
            LyricLine(10_000L, 12_000L, "intro"),
            LyricLine(81_000L, 83_000L, "chorus hook"),
        )
        val evidence = DiscoveryEvidence(heat, lyrics)
        val trackMs = 200_000L

        for (sec in DISCOVERY_CLIP_DURATIONS_SEC) {
            val clipMs = sec * 1_000L
            val best = requireNotNull(evidence.range(trackMs, clipMs))
            assertEquals(clipMs, best.last - best.first)
            assertTrue(best.first in 0L..(trackMs - clipMs))
            val fallback = requireNotNull(selectDiscoverySample(trackMs, clipMs))
            assertEquals(clipMs, fallback.last - fallback.first)
            assertTrue(fallback.first in 0L..(trackMs - clipMs))
        }

        // Short 12s track supports 5s and 10s clips, rejects 15s and 30s.
        assertNotNull(selectDiscoverySample(12_000L, 5_000L))
        assertNotNull(selectDiscoverySample(12_000L, 10_000L))
        assertNull(selectDiscoverySample(12_000L, 15_000L))
        assertNull(selectDiscoverySample(12_000L, 30_000L))
    }

    @Test
    fun clampingAndCheckpointRespectClipDuration() {
        assertEquals(0L, clampTimelineStartMs(-5_000L, 120_000L, 15_000L))
        assertEquals(105_000L, clampTimelineStartMs(118_000L, 120_000L, 15_000L))
        assertEquals(105_000L..120_000L, clampTimelineRange(200_000L, 120_000L, 15_000L))
        assertEquals(0L, clampTimelineStartMs(8_000L, 10_000L, 15_000L))
        assertNull(clampTimelineRange(0L, 0L, 15_000L))

        val cp = DiscoveryCheckpoint("abc", 4_200L, 10_000L..15_000L, clipDurationMs = 5_000L)
        assertEquals(4_200L, cp.offsetFor("abc"))
        assertEquals(0L, cp.offsetFor("other"))
        val expired = DiscoveryCheckpoint("abc", 6_000L, 10_000L..15_000L, clipDurationMs = 5_000L)
        assertEquals(0L, expired.offsetFor("abc"))
    }

    @Test
    fun customStartsPersistenceRoundTripsSafely() {
        val starts = linkedMapOf(
            "id1" to 12_000L,
            "id2" to 45_500L,
            "bad\nid" to 3_000L,
            " " to 1_000L,
            "neg" to -10L,
        )
        val encoded = encodeCustomTimelineStarts(starts, limit = 10)
        val decoded = decodeCustomTimelineStarts(encoded)
        assertEquals(12_000L, decoded["id1"])
        assertEquals(45_500L, decoded["id2"])
        assertEquals(3_000L, decoded["badid"])
        assertFalse(decoded.containsKey(" "))
        assertFalse(decoded.containsKey("neg"))
        assertTrue(decodeCustomTimelineStarts("").isEmpty())
    }

    @Test
    fun waveformIsDeterministicAndBoostsHeatmapPeak() {
        val quietHeat = Heatmap(2_000L, List(100) { if (it in 50..60) 1.0f else 0.05f })
        val first = discoveryTimelineBars(bars = 68, heatmap = quietHeat)
        val second = discoveryTimelineBars(bars = 68, heatmap = quietHeat)
        assertEquals(first, second)
        val ticks = discoveryTimelineBars(20, null)
        assertTrue(ticks[0] > ticks[1])
        assertEquals(ticks.take(5), ticks.drop(5).take(5))
        assertEquals(68, discoveryTimelineBars(68, Heatmap(1_000, listOf(0.2f))).size)
        assertEquals(68, first.size)
        assertTrue(first.all { it in 0.20f..1.0f })
        val peakAvg = first.subList(34, 41).average()
        val quietAvg = first.subList(5, 15).average()
        assertTrue("Expected heatmap peak ($peakAvg) > quiet ($quietAvg)", peakAvg > quietAvg)
    }

    @Test
    fun clockAndBestPartLabelsFormatCleanly() {
        assertEquals("0:00", formatDiscoveryClock(0L))
        assertEquals("0:05", formatDiscoveryClock(5_000L))
        assertEquals("0:30", formatDiscoveryClock(30_000L))
        assertEquals("1:05", formatDiscoveryClock(65_000L))
        assertEquals("3:42", formatDiscoveryClock(222_900L))
        assertTrue(bestPartLabel(BestPartStart.Source.HEATMAP).contains("Most replayed"))
        assertTrue(bestPartLabel(BestPartStart.Source.LYRICS).contains("Chorus"))
        assertTrue(bestPartLabel(BestPartStart.Source.FALLBACK).contains("Highlight"))
    }

    @Test
    fun searchHelpersFilterStaggerAndBlurCleanly() {
        assertEquals(0L, discoverySearchStaggerDelayMs(0))
        assertTrue(discoverySearchStaggerDelayMs(2) > discoverySearchStaggerDelayMs(1))
        assertEquals(discoverySearchStaggerDelayMs(12), discoverySearchStaggerDelayMs(50))

        assertEquals(0f, searchMidMorphBlurDp(0f), 0f)
        assertEquals(0f, searchMidMorphBlurDp(1f), 0f)
        assertEquals(0f, searchMidMorphBlurDp(-0.2f), 0f)
        assertEquals(0f, searchMidMorphBlurDp(1.3f), 0f)
        assertTrue(searchMidMorphBlurDp(0.5f) > 10f)

        val rows = listOf(
            SearchResult("v1", "Video", "Art", "", type = "video"),
            SearchResult("s1", "Song One", "Artist A", "", type = "song"),
            SearchResult("s1", "Duplicate", "Artist A", "", type = "song"),
            SearchResult("", "Missing ID", "Artist B", "", type = "song"),
            SearchResult("s2", "Song Two", "Artist B", "", type = "song"),
        )
        assertEquals(listOf("s1", "s2"), discoveryResultFilterSongs(rows).map { it.videoId })
        assertTrue(discoveryResultFilterSongs(listOf(rows.first())).isEmpty())
        val nonSongs = listOf("video", "playlist", "artist", "album", "suggestion", "").map {
            rows.first().copy(type = it)
        }
        assertTrue(discoveryResultFilterSongs(nonSongs).isEmpty())
        assertEquals("s1", discoveryResultFilterSongs(nonSongs + rows, limit = 1).single().videoId)
    }
}
