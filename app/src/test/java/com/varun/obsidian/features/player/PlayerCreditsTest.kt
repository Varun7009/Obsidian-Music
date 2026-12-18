package com.varun.obsidian.features.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerCreditsTest {

    @Test
    fun `splitCreditLine with single artist keeps primary browseId`() {
        val credits = splitCreditLine("The Weeknd", "UC_weeknd_id")
        assertEquals(1, credits.size)
        assertEquals("The Weeknd", credits[0].name)
        assertEquals("UC_weeknd_id", credits[0].browseId)
    }

    @Test
    fun `splitCreditLine splits comma separated multiple artists`() {
        val credits = splitCreditLine("Calvin Harris, Ellie Goulding", "UC_calvin")
        assertEquals(2, credits.size)
        assertEquals("Calvin Harris", credits[0].name)
        assertEquals("UC_calvin", credits[0].browseId)
        assertEquals("Ellie Goulding", credits[1].name)
        assertNull(credits[1].browseId)
    }

    @Test
    fun `splitCreditLine splits feat and ampersand variations`() {
        val featCredits = splitCreditLine("The Weeknd feat. Daft Punk", "UC_weeknd")
        assertEquals(2, featCredits.size)
        assertEquals("The Weeknd", featCredits[0].name)
        assertEquals("Daft Punk", featCredits[1].name)

        val ampCredits = splitCreditLine("Drake & 21 Savage", "UC_drake")
        assertEquals(2, ampCredits.size)
        assertEquals("Drake", ampCredits[0].name)
        assertEquals("21 Savage", ampCredits[1].name)

        val withCredits = splitCreditLine("Martin Garrix with Bebe Rexha", "UC_garrix")
        assertEquals(2, withCredits.size)
        assertEquals("Martin Garrix", withCredits[0].name)
        assertEquals("Bebe Rexha", withCredits[1].name)
    }

    @Test
    fun `creditSegments preserves exact string and marks credited names`() {
        val text = "Calvin Harris, Ellie Goulding"
        val credits = splitCreditLine(text, "UC_calvin")
        val segments = creditSegments(text, credits)

        // Segment 0: "Calvin Harris" (credited)
        // Segment 1: ", " (plain joiner)
        // Segment 2: "Ellie Goulding" (credited)
        assertEquals(3, segments.size)
        assertEquals("Calvin Harris", segments[0].text)
        assertNotNull(segments[0].credit)
        assertEquals("UC_calvin", segments[0].credit?.browseId)

        assertEquals(", ", segments[1].text)
        assertNull(segments[1].credit)

        assertEquals("Ellie Goulding", segments[2].text)
        assertNotNull(segments[2].credit)
        assertEquals("Ellie Goulding", segments[2].credit?.name)

        // Exact concatenated string reconstruction matches original text character for character
        val reconstructed = segments.joinToString("") { it.text }
        assertEquals(text, reconstructed)
    }

    @Test
    fun `creditSegments with single artist returns single credited segment`() {
        val text = "Dua Lipa"
        val credits = splitCreditLine(text, "UC_dua")
        val segments = creditSegments(text, credits)

        assertEquals(1, segments.size)
        assertEquals("Dua Lipa", segments[0].text)
        assertNotNull(segments[0].credit)
        assertEquals("UC_dua", segments[0].credit?.browseId)
    }

    @Test
    fun `splitCreditLine resolves per-artist browseIds without leaking primary id to co-artists`() {
        val browseIds = mapOf(
            "shashwat sachdev" to "UC_shashwat",
            "arijit singh" to "UC_arijit"
        )
        val credits = splitCreditLine(
            artist = "Shashwat Sachdev, Arijit Singh, Armaan Khan",
            primaryArtistId = "UC_shashwat",
            artistBrowseIds = browseIds
        )

        assertEquals(3, credits.size)
        assertEquals("UC_shashwat", credits[0].browseId)
        assertEquals("UC_arijit", credits[1].browseId)
        assertEquals("Armaan Khan", credits[2].name)
        assertNull("3rd artist must never inherit 1st artist browseId", credits[2].browseId)
    }

    @Test
    fun `resolveClickedArtistTarget never routes co-artist tap to primary artist id`() {
        val credits = splitCreditLine("Drake & 21 Savage & Travis Scott")
        val browseIds = mapOf("21 savage" to "UC_21")

        // Artist 1 falls back to primaryArtistId
        assertEquals(
            "UC_drake",
            resolveClickedArtistTarget(null, "Drake", "UC_drake", browseIds, credits)
        )
        // Mapped Artist 2 resolves its own browseId
        assertEquals(
            "UC_21",
            resolveClickedArtistTarget(null, "21 Savage", "UC_drake", browseIds, credits)
        )
        // Unmapped Artist 3 falls back to its own name, NEVER UC_drake
        assertEquals(
            "Travis Scott",
            resolveClickedArtistTarget(null, "Travis Scott", "UC_drake", browseIds, credits)
        )
    }

    @Test
    fun `shouldFetchTrackLinks fetches for all valid YouTube tracks regardless of albumId`() {
        assertEquals(true, shouldFetchTrackLinks("dQw4w9WgXcQ"))
        assertEquals(false, shouldFetchTrackLinks("content://media/external/audio/1"))
        assertEquals(false, shouldFetchTrackLinks(""))
    }

    @Test
    fun `splitCreditLine handles slash semicolon plus x and separators without breaking ACDC`() {
        val slash = splitCreditLine("Artist 1 / Artist 2; Artist 3 x Artist 4 + Artist 5 and Artist 6")
        assertEquals(
            listOf("Artist 1", "Artist 2", "Artist 3", "Artist 4", "Artist 5", "Artist 6"),
            slash.map { it.name }
        )

        val acdc = splitCreditLine("AC/DC", "UC_acdc")
        assertEquals(1, acdc.size)
        assertEquals("AC/DC", acdc[0].name)
        assertEquals("UC_acdc", acdc[0].browseId)
    }

    @Test
    fun `splitCreditLine preserves real ampersand duo names present in artistBrowseIds`() {
        val singleDuo = splitCreditLine(
            artist = "Above & Beyond",
            primaryArtistId = "UC_ab",
            artistBrowseIds = mapOf("above & beyond" to "UC_ab")
        )
        assertEquals(1, singleDuo.size)
        assertEquals("Above & Beyond", singleDuo[0].name)
        assertEquals("UC_ab", singleDuo[0].browseId)

        val collabWithDuo = splitCreditLine(
            artist = "Martin Garrix, Above & Beyond & Armin van Buuren",
            primaryArtistId = "UC_garrix",
            artistBrowseIds = mapOf(
                "martin garrix" to "UC_garrix",
                "above & beyond" to "UC_ab",
                "armin van buuren" to "UC_avb"
            )
        )
        assertEquals(3, collabWithDuo.size)
        assertEquals("Martin Garrix", collabWithDuo[0].name)
        assertEquals("UC_garrix", collabWithDuo[0].browseId)
        assertEquals("Above & Beyond", collabWithDuo[1].name)
        assertEquals("UC_ab", collabWithDuo[1].browseId)
        assertEquals("Armin van Buuren", collabWithDuo[2].name)
        assertEquals("UC_avb", collabWithDuo[2].browseId)
    }
}
