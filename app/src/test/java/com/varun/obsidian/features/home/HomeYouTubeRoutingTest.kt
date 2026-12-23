package com.varun.obsidian.features.home

import com.varun.obsidian.features.home.domain.model.HomeTrack
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeYouTubeRoutingTest {
    private fun track(id: String, type: String = "song", browseId: String? = null) =
        HomeTrack(id, "Track", "Artist", "", 188, true, type, browseId)

    @Test fun validVideoIdsAreNotCollectionsJustBecauseOfTheirPrefix() {
        listOf("UCabcdefghi", "FEabcdefghi", "PLabcdefghi", "VLabcdefghi", "MPREabcdefg", "OLAKabcdefg").forEach { id ->
            assertEquals(id, HomeCardAction.PLAY, homeCardAction(track(id)))
        }
    }

    @Test fun explicitCollectionKindAndSeparateBrowseEndpointStillNavigate() {
        assertEquals(HomeCardAction.ARTIST, homeCardAction(track("UCabcdefghi", "artist")))
        assertEquals(HomeCardAction.PLAYLIST, homeCardAction(track("PLabcdefghi", "playlist")))
        assertEquals(HomeCardAction.ALBUM, homeCardAction(track("UCabcdefghi", browseId = "MPREb_long_collection")))
        assertEquals(HomeCardAction.LIKED, homeCardAction(track("VLLM", "playlist")))
        assertEquals(HomeCardAction.PLAY, homeCardAction(track("content://media/external/audio/media/1")))
    }
}
