package com.varun.obsidian.core.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for malformed LRC content: a broken line must never crash the
 * parser or corrupt the parse of surrounding valid lines.
 */
class LrcParserExtensionsTest {

    @Test
    fun `parser survives garbage lines and keeps all valid content`() {
        val lrc = """
            [00:01.00]First line
            this is not an lrc tag at all
            [00:02.00]Second line
            [garbage tag
            [00:03.00]Third line
        """.trimIndent()
        val lines = LrcParser.parseLrc(lrc)
        // Documented behavior: the bare text line is kept as a synthetic (untimed) lyric
        // line so plain-text lyric files still render; "[garbage tag" is skipped as
        // metadata-shaped. 3 timestamped lines + 1 synthetic = 4.
        assertEquals(4, lines.size)
        assertEquals("First line", lines[0].text)
        assertEquals("Third line", lines[2].text)
    }

    @Test
    fun `parser handles empty and whitespace-only content`() {
        assertTrue(LrcParser.parseLrc("").isEmpty())
        assertTrue(LrcParser.parseLrc("   \n  \n").isEmpty())
    }

    @Test
    fun `parser sorts out-of-order timestamps chronologically`() {
        val lrc = """
            [00:05.00]Later
            [00:01.00]Earlier
        """.trimIndent()
        val lines = LrcParser.parseLrc(lrc)
        assertEquals(2, lines.size)
        assertEquals("Earlier", lines[0].text)
        assertEquals("Later", lines[1].text)
    }
}
