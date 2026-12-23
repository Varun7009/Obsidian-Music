package com.varun.obsidian.features.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerMotionArtworkCandidatesTest {

    @Test
    fun triesRawPairFirstThenStrippedTitleAndPrimaryArtist() {
        val candidates = motionArtworkQueryCandidates(
            artist = "The Weeknd, Playboi Carti",
            title = "Timeless (Official Music Video) [4K] | XO",
        )
        assertEquals(
            listOf(
                "The Weeknd, Playboi Carti" to "Timeless (Official Music Video) [4K] | XO",
                "The Weeknd, Playboi Carti" to "Timeless",
                "The Weeknd" to "Timeless",
            ),
            candidates,
        )
    }

    @Test
    fun deduplicatesWhenArtistAndTitleAreAlreadyClean() {
        val candidates = motionArtworkQueryCandidates(
            artist = "Daft Punk",
            title = "Get Lucky",
        )
        assertEquals(listOf("Daft Punk" to "Get Lucky"), candidates)
    }

    @Test
    fun stripsTrailingFeatSuffixWithoutDroppingCleanTitle() {
        val candidates = motionArtworkQueryCandidates(
            artist = "Metro Boomin",
            title = "Superhero feat. Future & Chris Brown",
        )
        assertEquals(
            listOf(
                "Metro Boomin" to "Superhero feat. Future & Chris Brown",
                "Metro Boomin" to "Superhero",
            ),
            candidates,
        )
    }
}
