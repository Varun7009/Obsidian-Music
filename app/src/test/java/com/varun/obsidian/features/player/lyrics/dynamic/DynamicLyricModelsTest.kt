package com.varun.obsidian.features.player.lyrics.dynamic

import com.varun.obsidian.core.music.LyricLine as ObsidianLyricLine
import com.varun.obsidian.core.music.LyricWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DynamicLyricModelsTest {

    @Test
    fun syntheticWordsStayLineSyncedWhileRealWordsEnablePerWordAnimation() {
        val synthetic = ObsidianLyricLine(
            startTimeMs = 1_000L,
            endTimeMs = 4_000L,
            text = "Hold me close",
            words = listOf(
                LyricWord("Hold", 1_000L, 2_000L),
                LyricWord("me", 2_000L, 3_000L),
                LyricWord("close", 3_000L, 4_000L),
            ),
            wordsAreSynthetic = true,
        )
        val realWordSynced = synthetic.copy(wordsAreSynthetic = false)

        val converted = listOf(synthetic, realWordSynced).toDynamicLyricLines()
        assertFalse(converted[0].isWordSynced)
        assertTrue(converted[0].words.isEmpty())
        assertTrue(converted[1].isWordSynced)
        assertEquals(3, converted[1].words.size)
    }

    @Test
    fun wordSpansTrimWhitespaceAndMatchDuplicateWordsWithoutDrift() {
        val line = DynamicLyricLine(
            timeMs = 0L,
            text = "la la love",
            words = listOf(
                DynamicLyricWord(0L, 300L, "la "),
                DynamicLyricWord(300L, 600L, "la "),
                DynamicLyricWord(600L, 1_200L, "love"),
            ),
        )
        assertEquals(listOf(0 until 2, 3 until 5, 6 until 10), line.wordSpans)
        assertEquals(0f, line.revealedChars(-10L), 0.01f)
        assertEquals(1f, line.revealedChars(150L), 0.01f)
        assertEquals(4f, line.revealedChars(450L), 0.01f)
        assertEquals(10f, line.revealedChars(1_200L), 0.01f)
    }

    @Test
    fun everyWordEmitsSmoothGlowEnvelopeNotJustHeldWords() {
        val line = DynamicLyricLine(
            timeMs = 1_000L,
            text = "fast beat drop",
            words = listOf(
                DynamicLyricWord(1_000L, 1_200L, "fast"),
                DynamicLyricWord(1_200L, 1_450L, "beat"),
                DynamicLyricWord(1_450L, 1_750L, "drop"),
            ),
        )
        assertTrue(line.growingWords.isEmpty())
        assertFalse(line.hasActiveWordGlow(800L))
        assertTrue(line.hasActiveWordGlow(1_050L))
        assertEquals(0f, line.wordGlowIntensity(0, 800L), 0.001f)
        assertTrue(line.wordGlowIntensity(0, 1_100L) > 0.3f)
        assertTrue(line.wordGlowIntensity(1, 1_325L) > 0.3f)
        assertTrue(line.wordGlowIntensity(2, 1_600L) > 0.3f)
        assertEquals(0f, line.wordGlowIntensity(2, 2_500L), 0.001f)
    }

    @Test
    fun pickupWordStartingBeforeLineTimeAnimatesFromFirstWordStart() {
        val line = DynamicLyricLine(
            timeMs = 2_000L,
            text = "Oh yeah",
            words = listOf(
                DynamicLyricWord(1_800L, 2_200L, "Oh"),
                DynamicLyricWord(2_200L, 2_800L, "yeah"),
            ),
        )
        assertEquals(1_800L, line.animatesFromMs)
        assertTrue(line.revealedChars(2_000L) > 0.5f)
    }

    @Test
    fun everyActiveWordPopsForwardAndSettlesSmoothly() {
        val line = DynamicLyricLine(
            timeMs = 1_000L,
            text = "step forward now",
            words = listOf(
                DynamicLyricWord(1_000L, 1_300L, "step"),
                DynamicLyricWord(1_300L, 1_700L, "forward"),
                DynamicLyricWord(1_700L, 2_200L, "now"),
            ),
        )
        assertEquals(1f, line.wordPopScale(0, 800L), 0.001f)
        assertTrue(line.wordPopScale(0, 1_150L) > 1.02f)
        assertTrue(line.wordPopScale(1, 1_500L) > 1.03f)
        assertEquals(1f, line.wordPopScale(0, 2_000L), 0.001f)
        assertEquals(1f, line.wordPopScale(2, 3_000L), 0.001f)
    }
}
