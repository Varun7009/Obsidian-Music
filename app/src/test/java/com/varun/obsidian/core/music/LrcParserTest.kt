package com.varun.obsidian.core.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcParserTest {

    @Test
    fun parseLrc_standardTimestamps_correctlyExtracted() {
        val sampleLrc = """
            [ti:Movements]
            [ar:Pham]
            [00:15.50]Yeah
            [00:18.20]That body's a blessin', girl
            [00:22.00]I ain't tryna pressure her
        """.trimIndent()

        val parsed = LrcParser.parseLrc(sampleLrc, audioDurationMs = 210000L)
        assertEquals(3, parsed.size)
        assertEquals(15500L, parsed[0].startTimeMs)
        assertEquals("Yeah", parsed[0].text)
        assertEquals(18200L, parsed[1].startTimeMs)
        assertEquals("That body's a blessin', girl", parsed[1].text)
        assertEquals(22000L, parsed[2].startTimeMs)
        assertEquals("I ain't tryna pressure her", parsed[2].text)
    }

    @Test
    fun parseLrc_regression_timestampsNeverWarpedByLengthTagOrAudioDuration() {
        // When length header tag is 02:00 (120000L) but actual audio duration is 03:30 (210000L),
        // previously speedRatio warped all timestamps causing progressive desynchronization.
        val sampleLrc = """
            [length:02:00.00]
            [01:00.00]Halfway mark exactly
            [02:00.00]End of lyric
        """.trimIndent()

        val parsed = LrcParser.parseLrc(sampleLrc, audioDurationMs = 210000L)
        assertEquals(2, parsed.size)
        // Timestamp must remain exactly 60,000 ms, NOT stretched to 105,000 ms
        assertEquals(60000L, parsed[0].startTimeMs)
        assertEquals(120000L, parsed[1].startTimeMs)
    }

    @Test
    fun parseLrc_wordByWordEnhancedTimestamps() {
        val sampleLrc = """
            [00:10.00]Hello <00:10.50>world <00:11.00>again
        """.trimIndent()

        val parsed = LrcParser.parseLrc(sampleLrc)
        assertEquals(1, parsed.size)
        assertEquals(10000L, parsed[0].startTimeMs)
        assertTrue(parsed[0].words.isNotEmpty())
    }
}
