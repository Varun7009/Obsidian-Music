package com.varun.obsidian.core.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class TrackNormalizerTest {

    @Test
    fun `normalizeTitle strips video and feature tags`() {
        assertEquals("blinding lights", TrackNormalizer.normalizeTitle("Blinding Lights (Official Music Video)"))
        assertEquals("blinding lights", TrackNormalizer.normalizeTitle("Blinding Lights [Official Video]"))
        assertEquals("blinding lights", TrackNormalizer.normalizeTitle("Blinding Lights (Official Audio)"))
        assertEquals("blinding lights", TrackNormalizer.normalizeTitle("Blinding Lights (Audio)"))
        assertEquals("blinding lights", TrackNormalizer.normalizeTitle("Blinding Lights (Lyrics)"))
        assertEquals("stay", TrackNormalizer.normalizeTitle("STAY (feat. Justin Bieber)"))
        assertEquals("stay", TrackNormalizer.normalizeTitle("STAY [ft. Justin Bieber]"))
        assertEquals("industry baby", TrackNormalizer.normalizeTitle("INDUSTRY BABY feat. Jack Harlow"))
    }

    @Test
    fun `normalizeArtist strips topic, vevo and feature tags`() {
        assertEquals("the weeknd", TrackNormalizer.normalizeArtist("The Weeknd - Topic"))
        assertEquals("the weeknd", TrackNormalizer.normalizeArtist("The Weeknd - topic"))
        assertEquals("the weeknd", TrackNormalizer.normalizeArtist("The Weeknd VEVO"))
        assertEquals("the weeknd", TrackNormalizer.normalizeArtist("The Weeknd feat. Daft Punk"))
        assertEquals("the weeknd", TrackNormalizer.normalizeArtist("the weeknd"))
    }

    @Test
    fun `createTrackKey matches identical songs across audio and video sources`() {
        val audioKey = TrackNormalizer.createTrackKey(
            title = "Blinding Lights (Audio)",
            artist = "The Weeknd - Topic"
        )
        val videoKey = TrackNormalizer.createTrackKey(
            title = "Blinding Lights (Official Music Video)",
            artist = "The Weeknd"
        )
        val cleanKey = TrackNormalizer.createTrackKey(
            title = "Blinding Lights",
            artist = "The Weeknd"
        )

        assertEquals(cleanKey, audioKey)
        assertEquals(cleanKey, videoKey)
    }

    @Test
    fun `parseSubtitleArtistAndViews extracts clean artist name and views from card subtitles`() {
        val (artist1, views1) = TrackNormalizer.parseSubtitleArtistAndViews("Song • 1.2M views • The Weeknd")
        assertEquals("The Weeknd", artist1)
        assertEquals(1_200_000L, views1)

        val (artist2, views2) = TrackNormalizer.parseSubtitleArtistAndViews("Video • 45M views • Ed Sheeran")
        assertEquals("Ed Sheeran", artist2)
        assertEquals(45_000_000L, views2)

        val (artist3, views3) = TrackNormalizer.parseSubtitleArtistAndViews("Song • Taylor Swift")
        assertEquals("Taylor Swift", artist3)
        assertEquals(0L, views3)

        val (artist4, views4) = TrackNormalizer.parseSubtitleArtistAndViews("The Weeknd • 2.5B views")
        assertEquals("The Weeknd", artist4)
        assertEquals(2_500_000_000L, views4)

        val (artist5, views5) = TrackNormalizer.parseSubtitleArtistAndViews("song . Artist name . plays")
        assertEquals("Artist name", artist5)
        assertEquals(0L, views5)

        val (artist6, views6) = TrackNormalizer.parseSubtitleArtistAndViews("Song • The Weeknd • 120M plays")
        assertEquals("The Weeknd", artist6)
        assertEquals(120_000_000L, views6)

        val (artist7, views7) = TrackNormalizer.parseSubtitleArtistAndViews("Song - Drake - 50M views")
        assertEquals("Drake", artist7)
        assertEquals(50_000_000L, views7)

        val (artist8, views8) = TrackNormalizer.parseSubtitleArtistAndViews("Song • 142M views • 3:21")
        assertEquals("", artist8)
        assertEquals(142_000_000L, views8)

        val (artist9, views9) = TrackNormalizer.parseSubtitleArtistAndViews("3 years ago • 900K plays")
        assertEquals("", artist9)
        assertEquals(900_000L, views9)
    }

    @Test
    fun `isMetadataNoiseToken flags views, durations, years, and media labels`() {
        assertEquals(true, TrackNormalizer.isMetadataNoiseToken("142M views"))
        assertEquals(true, TrackNormalizer.isMetadataNoiseToken("12K plays"))
        assertEquals(true, TrackNormalizer.isMetadataNoiseToken("Song"))
        assertEquals(true, TrackNormalizer.isMetadataNoiseToken("2025"))
        assertEquals(true, TrackNormalizer.isMetadataNoiseToken("3:45"))
        assertEquals(false, TrackNormalizer.isMetadataNoiseToken("Karan Aujla"))
        assertEquals(false, TrackNormalizer.isMetadataNoiseToken("Coldplay"))
        assertEquals(false, TrackNormalizer.isMetadataNoiseToken("Playboi Carti"))
        assertEquals(false, TrackNormalizer.isMetadataNoiseToken("Cityview"))
        assertEquals(Pair("Coldplay", 1_200_000_000L), TrackNormalizer.parseSubtitleArtistAndViews("Coldplay • 1.2B views"))
        assertEquals(Pair("Playboi Carti", 50_000_000L), TrackNormalizer.parseSubtitleArtistAndViews("Song • Playboi Carti • 50M plays"))
        assertEquals(Pair("Dr. Dre", 1_200_000L), TrackNormalizer.parseSubtitleArtistAndViews("Dr. Dre • 1.2M views"))
        assertEquals(Pair("A. R. Rahman", 0L), TrackNormalizer.parseSubtitleArtistAndViews("Song • A. R. Rahman"))
        assertEquals(Pair("Mr. Probz", 0L), TrackNormalizer.parseSubtitleArtistAndViews("Song • Mr. Probz"))
        assertEquals(false, TrackNormalizer.isMetadataNoiseToken("Live"))
        assertEquals(Pair("Live", 12_000_000L), TrackNormalizer.parseSubtitleArtistAndViews("Song • Live • 12M views"))
    }

    @Test
    fun `normalizeTitle preserves non-Latin combining marks`() {
        assertEquals("तुम ही हो", TrackNormalizer.normalizeTitle("तुम ही हो (Official Video)"))
        assertEquals("केसरिया", TrackNormalizer.normalizeTitle("केसरिया!"))
        assertEquals("काला", TrackNormalizer.normalizeTitle("काला"))
        assertEquals("कला", TrackNormalizer.normalizeTitle("कला"))
        assertEquals(true, TrackNormalizer.normalizeTitle("काला") != TrackNormalizer.normalizeTitle("कला"))
        assertEquals("ка́фе", TrackNormalizer.normalizeTitle("ка́фе"))
        assertEquals("أُمُّ كُلْثُوم", TrackNormalizer.normalizeArtist("أُمُّ كُلْثُوم - Topic"))
    }

    @Test
    fun `formatViews produces concise clean representation`() {
        assertEquals("1.2M views", TrackNormalizer.formatViews(1_200_000L))
        assertEquals("45.0M views", TrackNormalizer.formatViews(45_000_000L))
        assertEquals("2.5B views", TrackNormalizer.formatViews(2_500_000_000L))
        assertEquals("850 views", TrackNormalizer.formatViews(850L))
        assertEquals("", TrackNormalizer.formatViews(0L))
    }
}
