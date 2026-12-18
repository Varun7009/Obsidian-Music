package com.varun.obsidian.core.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parser hardening tests: offset applied exactly once, multi-timestamp expansion, duplicate
 * timestamp resolution, malformed line survival, chronological ordering, and stable unsynced
 * fallback. These pin the contract that the synced lyrics UIs depend on.
 */
class LrcParserEdgeCasesTest {

    @Test
    fun parseLrc_offsetTag_appliedExactlyOnce() {
        val lrc = """
            [offset:+2000]
            [00:10.00]First
            [00:20.00]Second
        """.trimIndent()

        val parsed = LrcParser.parseLrc(lrc)
        assertEquals(2, parsed.size)
        assertEquals(12000L, parsed[0].startTimeMs)
        assertEquals(22000L, parsed[1].startTimeMs)
    }

    @Test
    fun parseLrc_negativeOffset_appliedExactlyOnce() {
        val lrc = """
            [offset:-1000]
            [00:10.00]First
        """.trimIndent()

        val parsed = LrcParser.parseLrc(lrc)
        assertEquals(1, parsed.size)
        assertEquals(9000L, parsed[0].startTimeMs)
    }

    @Test
    fun parseLrc_offsetClampsNegativeResultsToZero() {
        val lrc = """
            [offset:-30000]
            [00:10.00]First
        """.trimIndent()

        val parsed = LrcParser.parseLrc(lrc)
        assertEquals(1, parsed.size)
        assertEquals(0L, parsed[0].startTimeMs)
    }

    @Test
    fun parseLrc_multiTimestampLine_expandsToBothTimestamps() {
        val lrc = "[00:10.00][00:35.00]Chorus\n[00:20.00]Verse"

        val parsed = LrcParser.parseLrc(lrc)
        assertEquals(3, parsed.size)
        assertEquals(10000L, parsed[0].startTimeMs)
        assertEquals("Chorus", parsed[0].text)
        assertEquals(20000L, parsed[1].startTimeMs)
        assertEquals("Verse", parsed[1].text)
        assertEquals(35000L, parsed[2].startTimeMs)
        assertEquals("Chorus", parsed[2].text)
    }

    @Test
    fun parseLrc_duplicateTimestamps_deduplicated() {
        val lrc = """
            [00:10.00]First
            [00:10.00]First duplicate
            [00:20.00]Second
        """.trimIndent()

        val parsed = LrcParser.parseLrc(lrc)
        assertEquals(2, parsed.size)
        assertEquals(10000L, parsed[0].startTimeMs)
        // First occurrence wins over the duplicate.
        assertEquals("First", parsed[0].text)
        assertEquals(20000L, parsed[1].startTimeMs)
    }

    @Test
    fun parseLrc_duplicateTimestamp_placeholderReplacedByText() {
        // Blank timestamped line becomes the ". . ." instrumental placeholder; if a real text
        // line shares the same timestamp, the text must win.
        val lrc = """
            [00:10.00]
            [00:10.00]Real words
        """.trimIndent()

        val parsed = LrcParser.parseLrc(lrc)
        assertEquals(1, parsed.size)
        assertEquals("Real words", parsed[0].text)
    }

    @Test
    fun parseLrc_outOfOrderLines_sortedChronologically() {
        val lrc = """
            [00:30.00]Third
            [00:10.00]First
            [00:20.00]Second
        """.trimIndent()

        val parsed = LrcParser.parseLrc(lrc)
        assertEquals(listOf(10000L, 20000L, 30000L), parsed.map { it.startTimeMs })
        assertEquals("First", parsed[0].text)
        assertEquals("Second", parsed[1].text)
        assertEquals("Third", parsed[2].text)
    }

    @Test
    fun parseLrc_malformedTimestampLines_skippedSafely() {
        val lrc = """
            [00:10.00]Good
            [aa:bb.cc]Broken
            [99:Xx.00]Also broken
            [00:20.00]Also good
        """.trimIndent()

        val parsed = LrcParser.parseLrc(lrc)
        assertEquals(listOf("Good", "Also good"), parsed.map { it.text })
    }

    @Test
    fun parseLrc_fullyUnsyncedFile_deterministicStableOrdering() {
        val unsynced = "Line one\nLine two\nLine three"

        val first = LrcParser.parseLrc(unsynced)
        val second = LrcParser.parseLrc(unsynced)

        assertEquals(3, first.size)
        // Fully deterministic: same input → same output ordering, no positional 5s stepping.
        assertEquals(first.map { it.text }, second.map { it.text })
        assertEquals(first.map { it.startTimeMs }, second.map { it.startTimeMs })
        // Deterministic content-derived anchors, NOT position × 5000.
        assertTrue(first[0].startTimeMs != 0L || first[1].startTimeMs != 5000L)
    }

    @Test
    fun parseLrc_interludeLine_endTimeCoversGapUntilNextLine() {
        val lrc = """
            [00:10.00]Before
            [00:12.00]
            [00:20.00]After
        """.trimIndent()

        val parsed = LrcParser.parseLrc(lrc)
        assertEquals(3, parsed.size)
        val interlude = parsed[1]
        assertEquals(". . .", interlude.text)
        // Interlude must span the whole silent gap, not end at its own start.
        assertTrue(interlude.endTimeMs > interlude.startTimeMs)
        assertTrue(interlude.endTimeMs <= 20000L)
    }

    @Test
    fun parseLrc_genuineWordTiming_preservedVerbatim_longHeldWord() {
        // LONG VOCAL TEST from the sync spec: "loooooove" is sung from 1.000s to 3.800s.
        // The parser must preserve the provider's exact word spans - never equal-divide.
        val lrc = "[00:00.00]I <00:00.25>know <00:00.60>you <00:01.00>loooooove <00:03.80>me"

        val parsed = LrcParser.parseLrc(lrc)
        assertEquals(1, parsed.size)
        val line = parsed[0]
        assertEquals(false, line.wordsAreSynthetic)
        assertEquals(5, line.words.size)
        assertEquals(0L, line.words[0].startTimeMs)
        assertEquals(250L, line.words[1].startTimeMs)
        assertEquals(600L, line.words[2].startTimeMs)
        // THE critical assertion: the held word spans 1.000s -> 3.800s verbatim.
        assertEquals(1000L, line.words[3].startTimeMs)
        assertEquals(3800L, line.words[3].endTimeMs)
        assertEquals("loooooove", line.words[3].text)
        assertEquals(3800L, line.words[4].startTimeMs)
    }

    @Test
    fun parseLrc_lineWithoutWordTags_wordsMarkedSynthetic() {
        // Timing hierarchy: line-only timestamps must be marked as a synthetic estimate,
        // never presented as genuine word sync.
        val lrc = "[00:10.00]Just line timing here"

        val parsed = LrcParser.parseLrc(lrc)
        assertEquals(1, parsed.size)
        val line = parsed[0]
        assertTrue(line.words.isNotEmpty())
        assertTrue(line.wordsAreSynthetic)
    }

    @Test
    fun parseLrc_rapidWords_shortSpansNotStretched() {
        // RAPID WORD TEST: five words in ~1.2s must keep their tight relative spacing.
        val lrc = "[00:05.00]come <00:05.15>on <00:05.30>baby <00:05.60>let <00:05.90>us <00:06.10>go"

        val parsed = LrcParser.parseLrc(lrc)
        val words = parsed[0].words
        assertEquals(false, parsed[0].wordsAreSynthetic)
        assertEquals(6, words.size)
        // Spans preserved: word 0 lasts 150ms, not stretched to an even 1s share.
        assertTrue(words[0].endTimeMs - words[0].startTimeMs <= 300L)
        assertEquals(5900L, words[4].startTimeMs)
    }

    @Test
    fun parseLrc_metadataTags_ignored() {
        val lrc = """
            [ti:Title]
            [ar:Artist]
            [al:Album]
            [by:Someone]
            [00:10.00]Real line
        """.trimIndent()

        val parsed = LrcParser.parseLrc(lrc)
        assertEquals(1, parsed.size)
        assertEquals("Real line", parsed[0].text)
    }
}
