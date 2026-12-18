package com.varun.obsidian.core.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SpotifyScraperTest {

    @Test
    fun testParseTarget_playlistWebUrl() {
        val url = "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=e2f81938bc91"
        val target = SpotifyScraper.parseTarget(url)
        assertNotNull(target)
        assertEquals(SpotifyEntityType.PLAYLIST, target!!.type)
        assertEquals("37i9dQZF1DXcBWIGoYBM5M", target.id)
        assertEquals("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M", target.canonicalUrl)
    }

    @Test
    fun testParseTarget_albumWebUrl() {
        val url = "https://open.spotify.com/album/4eLPsYPBmXABThSJ821sqY?si=821903"
        val target = SpotifyScraper.parseTarget(url)
        assertNotNull(target)
        assertEquals(SpotifyEntityType.ALBUM, target!!.type)
        assertEquals("4eLPsYPBmXABThSJ821sqY", target.id)
        assertEquals("https://open.spotify.com/album/4eLPsYPBmXABThSJ821sqY", target.canonicalUrl)
    }

    @Test
    fun testParseTarget_trackWebUrl() {
        val url = "https://open.spotify.com/track/3zOYmiNOuyDL0ClxJcEJ0T?si=ab12cd34"
        val target = SpotifyScraper.parseTarget(url)
        assertNotNull(target)
        assertEquals(SpotifyEntityType.TRACK, target!!.type)
        assertEquals("3zOYmiNOuyDL0ClxJcEJ0T", target.id)
        assertEquals("https://open.spotify.com/track/3zOYmiNOuyDL0ClxJcEJ0T", target.canonicalUrl)
    }

    @Test
    fun testParseTarget_embedUrl() {
        val url = "https://open.spotify.com/embed/playlist/37i9dQZF1DXcBWIGoYBM5M"
        val target = SpotifyScraper.parseTarget(url)
        assertNotNull(target)
        assertEquals(SpotifyEntityType.PLAYLIST, target!!.type)
        assertEquals("37i9dQZF1DXcBWIGoYBM5M", target.id)
    }

    @Test
    fun testParseTarget_spotifyUris() {
        val playlistUri = "spotify:playlist:37i9dQZF1DXcBWIGoYBM5M"
        val albumUri = "spotify:album:4eLPsYPBmXABThSJ821sqY"
        val trackUri = "spotify:track:3zOYmiNOuyDL0ClxJcEJ0T"

        val pTarget = SpotifyScraper.parseTarget(playlistUri)
        val aTarget = SpotifyScraper.parseTarget(albumUri)
        val tTarget = SpotifyScraper.parseTarget(trackUri)

        assertNotNull(pTarget)
        assertEquals(SpotifyEntityType.PLAYLIST, pTarget!!.type)
        assertEquals("37i9dQZF1DXcBWIGoYBM5M", pTarget.id)

        assertNotNull(aTarget)
        assertEquals(SpotifyEntityType.ALBUM, aTarget!!.type)
        assertEquals("4eLPsYPBmXABThSJ821sqY", aTarget.id)

        assertNotNull(tTarget)
        assertEquals(SpotifyEntityType.TRACK, tTarget!!.type)
        assertEquals("3zOYmiNOuyDL0ClxJcEJ0T", tTarget.id)
    }

    @Test
    fun testParseTarget_invalidInputs() {
        assertNull(SpotifyScraper.parseTarget(null))
        assertNull(SpotifyScraper.parseTarget(""))
        assertNull(SpotifyScraper.parseTarget("   "))
        assertNull(SpotifyScraper.parseTarget("https://music.youtube.com/playlist?list=PL12345"))
        assertNull(SpotifyScraper.parseTarget("https://example.com/not/spotify"))
        assertNull(SpotifyScraper.parseTarget("spotify:invalid:123"))
    }
}
