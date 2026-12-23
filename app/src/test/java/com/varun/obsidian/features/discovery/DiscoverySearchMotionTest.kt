package com.varun.obsidian.features.discovery

import com.varun.obsidian.features.home.domain.model.HomeTrack
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class DiscoverySearchMotionTest {
    @Test fun midBounceLiftsTowardUserAndArrivalSettlesWithoutTouchingBackButton() {
        for (width in listOf(240f, 320f, 360f, 412f, 600f, 840f)) {
            fun at(t: Float, depth: Float = 0f) = discoverySearchLens(width, t, depth)
            assertEquals(SearchLens(width - 108f, width - 60f, 48f), at(0f))
            assertEquals(SearchLens(64f, width - 12f, 48f), at(1f))
            // Mid-bounce swells gently toward the user side rather than dipping under display.
            assertTrue(at(0.44f).height > at(0f).height)
            for (frame in 15..75) {
                assertTrue(at(frame / 100f).height >= 48f)
            }
            // Arrival tuck and inward depth pull slightly inward before settling back to 48dp.
            assertTrue(at(1f, -0.62f).height < at(1f).height)
            assertTrue(at(1f, -1f).left > at(1f).left)
            assertTrue(at(1f, 0.35f).left < at(1f).left)
            for (frame in 0..200) {
                val lens = at(frame / 200f)
                assertTrue(lens.left >= 60f)
                assertTrue(lens.right <= width - 10f)
                assertTrue(lens.right - lens.left >= lens.height - 0.001f)
            }
        }
    }

    @Test fun metadataRemainsClearEvenOnShortScreens() {
        assertEquals(250f, discoverySearchCutoffPx(760f, 280f, 3f), 0.01f)
        assertEquals(740f, discoverySearchCutoffPx(1000f, null, 2f), 0.01f)
        assertEquals(0f, discoverySearchCutoffPx(500f, 16f, 2f), 0.01f)
        assertEquals(0f, searchMidMorphBlurDp(0.95f), 0f)
        assertEquals(0f, searchMidMorphBlurDp(1f), 0f)
    }

    private fun songs(count: Int) = List(count) {
        HomeTrack("id$it", "Song $it", "Artist", "", 210, false, "song")
    }

    @Test fun coversAppearInRankOrderWithoutWaitingForTheLastDownload() = runTest {
        val published = mutableListOf<String>()
        var active = 0
        var peak = 0
        val firstReady = CompletableDeferred<Unit>()
        val releaseLast = CompletableDeferred<Unit>()
        val job = launch {
            revealDiscoveryCovers(songs(12), { song ->
                peak = maxOf(peak, ++active)
                when (song.videoId) {
                    "id0" -> delay(75)
                    "id11" -> releaseLast.await()
                    else -> delay(10)
                }
                active--
                song.videoId.takeUnless { it == "id1" }
            }) { track, image ->
                assertEquals(track.videoId, image)
                published += image
                firstReady.complete(Unit)
            }
        }
        firstReady.await()
        assertFalse(job.isCompleted)
        assertEquals("id0", published.first())
        releaseLast.complete(Unit)
        job.join()
        assertEquals(songs(12).map { it.videoId } - "id1", published)
        assertEquals(4, peak)
    }

    @Test fun cancellingAnOldQueryCannotPublishItsCovers() = runTest {
        val started = CompletableDeferred<Unit>()
        val job = launch {
            revealDiscoveryCovers(songs(6), { track ->
                started.complete(Unit)
                delay(50)
                track.videoId
            }) { _, _ -> fail("Stale result") }
        }
        started.await()
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
    }
}
