package com.varun.obsidian.features.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerCollapseActionTest {
    @Test
    fun visibleControlClosesLyricsBeforeCollapsingPlayer() {
        assertEquals(PlayerCollapseAction.CloseLyrics, resolvePlayerCollapseAction(true, true, false, true))
        assertEquals(PlayerCollapseAction.Collapse, resolvePlayerCollapseAction(true, true, false, false))
    }

    @Test
    fun arrowHidesInImmersiveAndReturnsWhenControlsOrLyricsAreShown() {
        assertEquals(PlayerCollapseAction.Hidden, resolvePlayerCollapseAction(true, true, false, false, immersive = true))
        assertEquals(PlayerCollapseAction.Collapse, resolvePlayerCollapseAction(true, true, false, false, immersive = false))
        assertEquals(PlayerCollapseAction.CloseLyrics, resolvePlayerCollapseAction(true, true, false, true, immersive = true))
    }

    @Test
    fun noArrowHitWhileDockedInactiveOrBehindModal() {
        for (lyricsOpen in listOf(false, true)) {
            assertEquals(PlayerCollapseAction.Hidden, resolvePlayerCollapseAction(false, true, false, lyricsOpen))
            assertEquals(PlayerCollapseAction.Hidden, resolvePlayerCollapseAction(true, false, false, lyricsOpen))
            assertEquals(PlayerCollapseAction.Hidden, resolvePlayerCollapseAction(true, true, true, lyricsOpen))
        }
    }
}
