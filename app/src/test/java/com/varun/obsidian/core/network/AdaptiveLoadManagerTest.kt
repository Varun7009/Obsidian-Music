package com.varun.obsidian.core.network

import com.varun.obsidian.core.network.AdaptiveLoadManager.ActiveScreen
import com.varun.obsidian.core.network.AdaptiveLoadManager.LoadPriority
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AdaptiveLoadManagerTest {

    private var fakeNowMs = 1_000L

    @Before
    fun setUp() {
        fakeNowMs = 1_000L
        AdaptiveLoadManager.setClockForTest { fakeNowMs }
        AdaptiveLoadManager.reset()
    }

    @After
    fun tearDown() {
        AdaptiveLoadManager.setClockForTest { System.currentTimeMillis() }
        AdaptiveLoadManager.reset()
    }

    @Test
    fun idleAllowsAllPriorities() {
        assertEquals(LoadPriority.BACKGROUND, AdaptiveLoadManager.currentCeiling())
        assertTrue(AdaptiveLoadManager.canProceed(LoadPriority.AUDIO_STREAM))
        assertTrue(AdaptiveLoadManager.canProceed(LoadPriority.ARTWORK_ACTIVE))
        assertTrue(AdaptiveLoadManager.canProceed(LoadPriority.LYRICS_AND_EXTRAS))
        assertTrue(AdaptiveLoadManager.canProceed(LoadPriority.BACKGROUND))
        assertFalse(AdaptiveLoadManager.isLowPriorityPaused())
    }

    @Test
    fun audioLoadingPrioritizesStreamOverArtworkLyricsAndBackground() {
        AdaptiveLoadManager.setAudioLoading(true, trackId = "track1")

        assertEquals(LoadPriority.AUDIO_STREAM, AdaptiveLoadManager.currentCeiling())
        assertTrue(AdaptiveLoadManager.canProceed(LoadPriority.AUDIO_STREAM))
        assertFalse(AdaptiveLoadManager.canProceed(LoadPriority.ARTWORK_ACTIVE))
        assertFalse(AdaptiveLoadManager.canProceed(LoadPriority.LYRICS_AND_EXTRAS))
        assertFalse(AdaptiveLoadManager.canProceed(LoadPriority.BACKGROUND))
        assertTrue(AdaptiveLoadManager.isLowPriorityPaused())
        assertEquals(1, AdaptiveLoadManager.recommendedConcurrency(LoadPriority.BACKGROUND))
    }

    @Test
    fun artworkLoadingStillPausesLyricsAndBackground() {
        AdaptiveLoadManager.setActiveArtworkLoading(true)

        assertEquals(LoadPriority.ARTWORK_ACTIVE, AdaptiveLoadManager.currentCeiling())
        assertTrue(AdaptiveLoadManager.canProceed(LoadPriority.AUDIO_STREAM))
        assertTrue(AdaptiveLoadManager.canProceed(LoadPriority.ARTWORK_ACTIVE))
        assertFalse(AdaptiveLoadManager.canProceed(LoadPriority.LYRICS_AND_EXTRAS))
        assertFalse(AdaptiveLoadManager.canProceed(LoadPriority.BACKGROUND))
    }

    @Test
    fun staleLoadingFlagsAutoExpireSoNothingStallsForever() {
        AdaptiveLoadManager.setAudioLoading(true, trackId = "stuck")
        assertFalse(AdaptiveLoadManager.canProceed(LoadPriority.BACKGROUND))

        fakeNowMs += AdaptiveLoadManager.AUDIO_GATE_MAX_WAIT_MS + 1L
        assertEquals(LoadPriority.BACKGROUND, AdaptiveLoadManager.currentCeiling())
        assertTrue(AdaptiveLoadManager.canProceed(LoadPriority.BACKGROUND))
    }

    @Test
    fun activeScreenTracksNavigation() {
        AdaptiveLoadManager.setActiveScreen(ActiveScreen.SEARCH)
        assertEquals(ActiveScreen.SEARCH, AdaptiveLoadManager.state.value.activeScreen)
        AdaptiveLoadManager.setActiveScreen(ActiveScreen.PLAYER)
        assertEquals(ActiveScreen.PLAYER, AdaptiveLoadManager.state.value.activeScreen)
    }

    @Test
    fun awaitTurnResumesAsSoonAsAudioAndArtworkFinish() = runTest {
        AdaptiveLoadManager.setAudioLoading(true, trackId = "t1")
        AdaptiveLoadManager.setActiveArtworkLoading(true)

        var lyricsResumed = false
        val job = async {
            AdaptiveLoadManager.awaitTurn(LoadPriority.LYRICS_AND_EXTRAS, maxWaitMs = 5_000L)
            lyricsResumed = true
        }

        delay(20L)
        assertFalse(lyricsResumed)

        AdaptiveLoadManager.setAudioLoading(false)
        delay(20L)
        assertFalse(lyricsResumed)

        AdaptiveLoadManager.setActiveArtworkLoading(false)
        job.await()
        assertTrue(lyricsResumed)
    }
}
