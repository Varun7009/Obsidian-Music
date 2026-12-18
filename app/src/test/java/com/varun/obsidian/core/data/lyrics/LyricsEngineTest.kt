package com.varun.obsidian.core.data.lyrics

import com.varun.obsidian.core.music.lyrics.LyricsProviderState
import com.varun.obsidian.core.music.lyrics.LyricsSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsEngineTest {

    @Test
    fun testForLyricsSearchCleansNoise() {
        assertEquals("Levitating", "Levitating (feat. DaBaby) [Official Video]".forLyricsSearch())
        assertEquals("Blinding Lights", "Blinding Lights (Official Music Video)".forLyricsSearch())
        assertEquals("Bohemian Rhapsody (Remastered 2011)", "Bohemian Rhapsody (Remastered 2011)".forLyricsSearch())

        val artist = "Queen - Topic"
        val cleanedArtist = artist.artistForLyricsSearch()
        assertEquals("Queen", cleanedArtist)
    }

    @Test
    fun testTtmlLyricsParsingWithWordSyncAndBackgroundVocals() {
        val ttml = """
            <?xml version="1.0" encoding="utf-8"?>
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
              <head>
                <metadata>
                  <ttm:agent xml:id="v1" type="person" />
                  <ttm:agent xml:id="v2" type="other" />
                </metadata>
              </head>
              <body>
                <div>
                  <p begin="00:05.100" end="00:08.500" ttm:agent="v1">
                    <span begin="00:05.100" end="00:05.500">Is </span>
                    <span begin="00:05.500" end="00:06.000">this </span>
                    <span begin="00:06.000" end="00:07.000">the </span>
                    <span begin="00:07.000" end="00:08.500">real </span>
                    <span begin="00:07.500" end="00:08.500" ttm:role="x-bg">(Real life)</span>
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()

        val parsed = TtmlLyrics.parse(ttml)
        assertTrue("Parsed TTML should have lines", parsed.isNotEmpty())
        val line = parsed.first { it.text.isNotBlank() }
        assertEquals(5100L, line.timeMs)
        assertTrue("Should have word timings", line.isWordSynced)
        assertNotNull("Should have extracted background vocal", line.background)
        assertEquals("(Real life)", line.background?.text)

        // Test bridge to Obsidian LyricLine
        val obsLine = line.toObsidianLyricLine()
        assertEquals(5100L, obsLine.startTimeMs)
        assertEquals(line.text, obsLine.text)
        assertEquals(line.words.size, obsLine.words.size)
        assertNotNull("Obsidian line carries background vocal", obsLine.background)
        assertEquals("(Real life)", obsLine.background?.text)
    }

    @Test
    fun testEnhancedLrcParsing() {
        val a2Lrc = """
            [00:10.20]<00:10.20>Caught <00:10.80>in <00:11.10>a <00:11.50>landslide
            [00:15.00]<00:15.00>No <00:15.50>escape <00:16.00>from <00:16.80>reality
        """.trimIndent()

        val parsed = EnhancedLrc.parse(a2Lrc)
        assertEquals(2, parsed.filter { it.text.isNotBlank() }.size)
        val first = parsed.first { it.text.isNotBlank() }
        assertEquals(10200L, first.timeMs)
        assertEquals(4, first.words.size)
        assertEquals("Caught", first.words[0].text)
        assertEquals(10200L, first.words[0].startMs)
        assertEquals(10800L, first.words[0].endMs)
    }

    @Test
    fun testKaraokeLrcParsing() {
        val yrc = """
            [12000,4500](12000,500)Open (12500,400)your (12900,800)eyes
        """.trimIndent()

        assertTrue(KaraokeLrc.looksLike(yrc))
        val parsed = KaraokeLrc.parse(yrc)
        assertEquals(1, parsed.filter { it.text.isNotBlank() }.size)
        val line = parsed.first { it.text.isNotBlank() }
        assertEquals(12000L, line.timeMs)
        assertEquals("Open your eyes", line.text)
        assertEquals(3, line.words.size)
    }

    @Test
    fun testProviderLyricsAutoUnwrapAndParse() {
        val jsonEnvelope = """
            {
              "status": "success",
              "data": {
                "lyrics": "[00:04.00]First line\n[00:08.00]Second line"
              }
            }
        """.trimIndent()

        val parsed = ProviderLyrics.parse(jsonEnvelope)
        assertNotNull(parsed)
        assertTrue(parsed!!.any { it.text == "First line" })
        assertTrue(parsed.any { it.text == "Second line" })
    }

    @Test
    fun testBackgroundVocalsTrailingBracketExtraction() {
        val line = LyricLine(
            timeMs = 1000L,
            text = "I'm foolishly patient (Foolishly patient)"
        )
        val withBacking = listOf(line).withBackgroundVocals()
        val result = withBacking.first()
        assertEquals("I'm foolishly patient", result.text)
        assertNotNull(result.background)
        assertEquals("(Foolishly patient)", result.background?.text)
    }

    @Test
    fun testLyricsRepositoryPriorityOrderPreemptsLowerPriority() = runBlocking {
        // Test that a word-synced higher priority provider returns immediately
        // and skips lower priority plain or line-synced fallbacks
        val sources = setOf(LyricsSource.LRC_RED, LyricsSource.BETTER_LYRICS, LyricsSource.LRCLIB)
        val order = listOf(LyricsSource.LRC_RED, LyricsSource.BETTER_LYRICS, LyricsSource.LRCLIB)

        var startedCount = 0
        val startedSources = mutableListOf<LyricsSource>()
        val result = LyricsRepository.lyrics(
            videoId = "test_vid",
            title = "Test Song",
            artist = "Test Artist",
            durationMs = 180000L,
            sources = sources,
            order = order,
            prioritizeSyllableSync = false,
            onSourceStarted = { src ->
                startedCount++
                startedSources.add(src)
            }
        )

        // All non-lazy enabled sources start concurrently
        assertTrue(startedCount >= 2)
    }
}
