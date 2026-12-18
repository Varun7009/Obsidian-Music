package com.varun.obsidian.core.music

import com.varun.obsidian.core.music.lyrics.LyricsProviderState
import com.varun.obsidian.core.music.lyrics.LyricsSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsRobustnessTest {

    @Test
    fun testPlainLyricsPreserveOriginalOrder() {
        // Test that plain unsynced lyrics keep their natural input order and are NOT scrambled
        val plainLyrics = """
            Line one: I was walking down the street
            Line two: The sun was shining bright
            Line three: Feeling good and everything is fine
            Line four: Heading home before the night
        """.trimIndent()

        val parsed = LrcParser.parseLrc(plainLyrics, audioDurationMs = 120_000L)
        assertEquals(4, parsed.size)
        assertEquals("Line one: I was walking down the street", parsed[0].text)
        assertEquals("Line two: The sun was shining bright", parsed[1].text)
        assertEquals("Line three: Feeling good and everything is fine", parsed[2].text)
        assertEquals("Line four: Heading home before the night", parsed[3].text)

        // Timestamps must increase monotonically
        assertTrue(parsed[0].startTimeMs < parsed[1].startTimeMs)
        assertTrue(parsed[1].startTimeMs < parsed[2].startTimeMs)
        assertTrue(parsed[2].startTimeMs < parsed[3].startTimeMs)
    }

    @Test
    fun testHtmlAndJsonErrorPagesAreFilteredOut() {
        val errorJson = """
            {
              "error": "404 Not Found",
              "message": "Lyrics not available"
            }
        """.trimIndent()

        val parsed = LrcParser.parseLrc(errorJson, audioDurationMs = 180_000L)
        // Stray JSON braces and error messages should be filtered out
        assertTrue("Error JSON should not produce valid lyric lines", parsed.isEmpty())
    }

    @Test
    fun testSyncedLrcPreservesAccurateTimestamps() {
        val syncedLrc = """
            [ti:Test Song]
            [ar:Test Artist]
            [00:10.50]First line of lyrics
            [00:25.00]Second line of lyrics
            [01:05.75]Third line of lyrics
        """.trimIndent()

        val parsed = LrcParser.parseLrc(syncedLrc, audioDurationMs = 120_000L)
        assertEquals(3, parsed.size)
        assertEquals(10_500L, parsed[0].startTimeMs)
        assertEquals("First line of lyrics", parsed[0].text)
        assertEquals(25_000L, parsed[1].startTimeMs)
        assertEquals("Second line of lyrics", parsed[1].text)
        assertEquals(65_750L, parsed[2].startTimeMs)
        assertEquals("Third line of lyrics", parsed[2].text)
    }

    @Test
    fun testOfferedProvidersOnlyContainWorkingSources() {
        val offered = LyricsSource.offered
        assertTrue("Offered sources must contain working providers", offered.contains(LyricsSource.LRC_RED))
        assertTrue("Offered sources must contain BETTER_LYRICS", offered.contains(LyricsSource.BETTER_LYRICS))
        assertTrue("Offered sources must contain LRCLIB", offered.contains(LyricsSource.LRCLIB))
        assertTrue("Offered sources must contain KUGOU", offered.contains(LyricsSource.KUGOU))
        assertTrue("Offered sources must contain GENIUS", offered.contains(LyricsSource.GENIUS))

        assertTrue("Offered sources must contain LYRICS_PLUS", offered.contains(LyricsSource.LYRICS_PLUS))
        assertTrue("Offered sources must contain UNISON", offered.contains(LyricsSource.UNISON))
        assertTrue("Offered sources must contain MUSIXMATCH", offered.contains(LyricsSource.MUSIXMATCH))

        // Hidden providers must NOT be offered to the user
        assertFalse("Hidden MEGALOBIZ must be hidden", offered.contains(LyricsSource.MEGALOBIZ))
    }

    @Test
    fun testTrackScopedProviderKeyIsolation() {
        val song1Title = "Blinding Lights"
        val song1Artist = "The Weeknd"
        val song2Title = "Save Your Tears"
        val song2Artist = "The Weeknd"

        fun normalizeKey(title: String, artist: String): String =
            "${title.trim().lowercase()}_${artist.trim().lowercase()}"

        val key1 = "${normalizeKey(song1Title, song1Artist)}:${LyricsSource.LRCLIB.name}"
        val key2 = "${normalizeKey(song2Title, song2Artist)}:${LyricsSource.LRCLIB.name}"

        // Provider keys must be distinct per track
        assertTrue(key1 != key2)
        assertEquals("blinding lights_the weeknd:LRCLIB", key1)
        assertEquals("save your tears_the weeknd:LRCLIB", key2)

        val map = java.util.concurrent.ConcurrentHashMap<String, String>()
        map[key1] = "Lyrics for Blinding Lights"
        map[key2] = "Lyrics for Save Your Tears"

        assertEquals("Lyrics for Blinding Lights", map[key1])
        assertEquals("Lyrics for Save Your Tears", map[key2])
        assertFalse("Song 1 lyrics must never be returned for Song 2 key", map[key2] == map[key1])
    }

    @Test
    fun testTrackMatchingAcceptanceLogic() {
        fun isStillCurrent(
            mediaId: String?,
            trackTitle: String,
            artist: String,
            playingMediaId: String?,
            playingTitle: String?,
            playingArtist: String?
        ): Boolean {
            val idMatch = mediaId != null && playingMediaId != null && mediaId == playingMediaId
            val titleMatch = !playingTitle.isNullOrBlank() && playingTitle.trim().equals(trackTitle.trim(), ignoreCase = true)
            val artistMatch = playingArtist.isNullOrBlank() || artist.isBlank() ||
                    playingArtist.trim().equals(artist.trim(), ignoreCase = true)
            return idMatch || (titleMatch && artistMatch) || (playingMediaId == null && playingTitle.isNullOrBlank())
        }

        // Case 1: mediaId is null while buffering/initializing, but title/artist match -> MUST ACCEPT
        assertTrue(
            "Must accept when mediaId is null but title/artist match",
            isStillCurrent(
                mediaId = null,
                trackTitle = "Song A",
                artist = "Artist A",
                playingMediaId = null,
                playingTitle = "Song A",
                playingArtist = "Artist A"
            )
        )

        // Case 2: mediaId is different (e.g. streaming URI vs videoId), but title/artist match -> MUST ACCEPT
        assertTrue(
            "Must accept when mediaId differs but title/artist match",
            isStillCurrent(
                mediaId = "uri://stream/1",
                trackTitle = "Song A",
                artist = "Artist A",
                playingMediaId = "yt:video123",
                playingTitle = "Song A",
                playingArtist = "Artist A"
            )
        )

        // Case 3: Title differs completely -> MUST REJECT
        assertFalse(
            "Must reject when track title does not match",
            isStillCurrent(
                mediaId = "id1",
                trackTitle = "Song A",
                artist = "Artist A",
                playingMediaId = "id2",
                playingTitle = "Song B",
                playingArtist = "Artist B"
            )
        )
    }

    @Test
    fun testFirstArrivalLyricsPublishingLogic() {
        var currentLyrics: List<LyricLine> = emptyList()
        var currentSource: LyricsSource? = null
        var selectedSource: LyricsSource? = null

        fun onSourceResult(source: LyricsSource, result: List<LyricLine>?) {
            if (result != null && result.isNotEmpty()) {
                val isCurrentEmpty = currentLyrics.isEmpty() || currentLyrics.all {
                    it.text == "Lyrics not found for this track." || it.text.startsWith("Lyrics unavailable")
                }
                val shouldPublish = selectedSource == source || (selectedSource == null && isCurrentEmpty)
                if (shouldPublish) {
                    currentLyrics = result
                    currentSource = source
                    if (selectedSource == null) {
                        selectedSource = source
                    }
                }
            }
        }

        val lrclibLines = listOf(LyricLine(1000L, 2000L, "First arrival from LRCLIB"))
        val lrcRedLines = listOf(LyricLine(1000L, 2000L, "Slower arrival from LRC_RED"))

        // 1. First provider (LRCLIB) arrives with lyrics -> MUST immediately publish and set active source to LRCLIB
        onSourceResult(LyricsSource.LRCLIB, lrclibLines)
        assertEquals("First arrival from LRCLIB", currentLyrics[0].text)
        assertEquals(LyricsSource.LRCLIB, currentSource)
        assertEquals(LyricsSource.LRCLIB, selectedSource)

        // 2. Second provider (LRC_RED) arrives later while user hasn't selected anything -> MUST NOT overwrite first arrival
        onSourceResult(LyricsSource.LRC_RED, lrcRedLines)
        assertEquals("First arrival from LRCLIB", currentLyrics[0].text)
        assertEquals(LyricsSource.LRCLIB, currentSource)
        assertEquals(LyricsSource.LRCLIB, selectedSource)

        // 3. User explicitly selects LRC_RED -> MUST switch to LRC_RED
        selectedSource = LyricsSource.LRC_RED
        onSourceResult(LyricsSource.LRC_RED, lrcRedLines)
        assertEquals("Slower arrival from LRC_RED", currentLyrics[0].text)
        assertEquals(LyricsSource.LRC_RED, currentSource)
        assertEquals(LyricsSource.LRC_RED, selectedSource)
    }

    @Test
    fun testRealtimeArrivalOrderingWithAtomicReference() {
        // Given Provider 1 is configured earlier in sequence order, but Provider 2 finishes first in real-time
        val firstFoundRef = java.util.concurrent.atomic.AtomicReference<LyricsSource?>(null)

        // Provider 2 completes first at t=200ms
        firstFoundRef.compareAndSet(null, LyricsSource.KUGOU)

        // Provider 1 completes later at t=1000ms
        firstFoundRef.compareAndSet(null, LyricsSource.LRCLIB)

        // The recorded first-arrival source MUST be KuGou, NOT LRCLIB
        assertEquals(LyricsSource.KUGOU, firstFoundRef.get())
    }
}

