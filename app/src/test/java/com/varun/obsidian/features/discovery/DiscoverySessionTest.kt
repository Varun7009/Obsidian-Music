package com.varun.obsidian.features.discovery

import com.varun.obsidian.features.home.domain.model.HomeTrack
import org.junit.Assert.*
import org.junit.Test

class DiscoverySessionTest {
    private fun track(id: String) = HomeTrack(id, id, "Artist", "", 120, true, "song")

    @Test fun stableIdWinsAndMissingTrackClamps() {
        val tracks = listOf(track("a"), track("b"), track("c"))
        assertEquals(2, resolveDiscoveryPosition(tracks, DiscoveryPosition("c", 0)))
        assertEquals(1, resolveDiscoveryPosition(tracks, DiscoveryPosition("missing", 1)))
        assertEquals(2, resolveDiscoveryPosition(tracks, DiscoveryPosition("gone", 10)))
        assertEquals(0, resolveDiscoveryPosition(emptyList(), DiscoveryPosition("none", 9)))
    }

    @Test fun pagerKeysRemainSafeAcrossShrinkEmptyAndModeSwitch() {
        val six = (0..5).map { track("song-$it") }
        val five = six.dropLast(1)
        assertEquals("track:song-5", discoverPageKey(six, 5))
        assertEquals("transition:5", discoverPageKey(five, 5))
        assertEquals("transition:5", discoverPageKey(emptyList(), 5))
        val otherMode = listOf(track("other-a"), track("other-b"))
        assertEquals("transition:5", discoverPageKey(otherMode, 5))
        assertEquals("track:other-b", discoverPageKey(otherMode, 1))
        assertEquals(4, resolveDiscoveryPosition(five, DiscoveryPosition("song-5", 5)))
    }

    @Test fun onlyDeliberateTopPullCommitsOnceOnRelease() {
        val gesture = DiscoverRefreshGesture(eligible = true, slop = 8f, distance = 72f)
        gesture.move(6f, 20f)
        assertTrue(gesture.fraction < 1f)
        gesture.move(10f, 90f)
        assertTrue(gesture.finish(atTop = true, elapsedMs = 230L))
        assertFalse(gesture.finish(atTop = true, elapsedMs = 300L))
    }

    @Test fun ignoresHigherPageSwipeFastFlickReversedAndHorizontalIntent() {
        fun pull(eligible: Boolean = true, first: Pair<Float, Float>, final: Pair<Float, Float>,
            stillAtTop: Boolean = true, elapsed: Long = 220L): Boolean {
            val gesture = DiscoverRefreshGesture(eligible, 8f, 72f)
            gesture.move(first.first, first.second)
            gesture.move(final.first, final.second)
            return gesture.finish(stillAtTop, elapsed)
        }
        assertFalse(pull(false, 0f to 25f, 10f to 100f))
        assertFalse(pull(first = 24f to 3f, final = 27f to 100f))
        assertFalse(pull(first = 4f to -20f, final = 5f to 100f))
        assertFalse(pull(first = 0f to 25f, final = 0f to 90f, stillAtTop = false))
        assertFalse(pull(first = 0f to 25f, final = 0f to 90f, elapsed = 70L))
    }
}
