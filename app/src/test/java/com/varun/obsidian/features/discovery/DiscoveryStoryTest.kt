package com.varun.obsidian.features.discovery

import com.varun.obsidian.core.data.local.LyricsStyleNormalizer
import com.varun.obsidian.core.music.LyricLine
import org.junit.Assert.*
import org.junit.Test

class DiscoveryStoryTest {

    @Test
    fun storyTimedLyricsFiltersBackgroundBlankAndSorts() {
        val raw = listOf(
            LyricLine(20_000L, 22_000L, "Second"),
            LyricLine(10_000L, 12_000L, "First"),
            LyricLine(15_000L, 16_000L, "bg vocal", isBackground = true),
            LyricLine(18_000L, 19_000L, "   "),
            LyricLine(-500L, 1_000L, "Negative"),
            LyricLine(10_000L, 12_000L, "First"),
        )
        val clean = storyTimedLyrics(raw)
        assertEquals(listOf("First", "Second"), clean.map { it.text })
    }

    @Test
    fun playerLyricStylesMatchExactFullPlayerNormalizer() {
        assertEquals(
            listOf(
                LyricsStyleNormalizer.DYNAMIC,
                LyricsStyleNormalizer.KINETIC,
                LyricsStyleNormalizer.TIMELINE,
                LyricsStyleNormalizer.CLASSIC,
                LyricsStyleNormalizer.OBSIDIAN_STYLE,
            ),
            STORY_PLAYER_LYRIC_STYLES,
        )
        assertEquals(
            listOf(StoryLayoutStyle.ART_TOP, StoryLayoutStyle.LYRICS_TOP, StoryLayoutStyle.CORNER_FULL),
            StoryLayoutStyle.entries,
        )
    }

    @Test
    fun frameExactPtsAndFrameCountsMatchClipDuration() {
        assertEquals(0L, storyVideoPtsUs(0, 24))
        assertEquals(1_000_000L, storyVideoPtsUs(24, 24))
        assertEquals(15_000_000L, storyVideoPtsUs(360, 24))
        assertEquals(120, storyTotalFrames(5_000L, 24))
        assertEquals(360, storyTotalFrames(15_000L, 24))
        assertEquals(720, storyTotalFrames(30_000L, 24))
    }

    @Test
    fun progressAndCaptureBoundsClampSafely() {
        assertEquals(0f, storyProgressFraction(0L, 15_000L), 0f)
        assertEquals(0.5f, storyProgressFraction(7_500L, 15_000L), 0.0001f)
        assertEquals(1f, storyProgressFraction(20_000L, 15_000L), 0f)
        assertEquals(0f, storyProgressFraction(5_000L, 0L), 0f)
        assertNull(clampCaptureBounds(0, 0, 10, 10, 1080, 2400))
        val clamped = requireNotNull(clampCaptureBounds(-20, 100, 1200, 1900, 1080, 2400))
        assertEquals(0, clamped.left)
        assertEquals(1080, clamped.right)
        // PixelCopy mutates Rect in place on Android; toRect() must yield a fresh instance every call.
        val firstRect = clamped.toRect()
        val secondRect = clamped.toRect()
        assertTrue(firstRect !== secondRect)
    }

    @Test
    fun dedicatedStoryLyricsTimingAndAdaptiveSizingWorkCleanly() {
        val lines = listOf(
            LyricLine(10_000L, 14_000L, "I been in the valley"),
            LyricLine(14_000L, 18_000L, "Can't nobody tell me nothin'"),
        )
        assertEquals(-1, storyActiveLineIndex(lines, 5_000L))
        assertEquals(0, storyActiveLineIndex(lines, 10_000L))
        assertEquals(1, storyActiveLineIndex(lines, 14_500L))
        assertEquals(14_000L, storyLineEndMs(lines, 0))
        assertEquals(0.5f, storyLineProgress(lines, 0, 12_000L), 0.001f)
        val prog = storyContinuousWordProgress(lines[0], 14_000L, 12_000L)
        assertEquals(2.5f, prog, 0.01f)
        assertTrue(storyAdaptiveFontSp(22f, "Short", fullPage = false) < storyAdaptiveFontSp(22f, "Short", fullPage = true))
        assertTrue(storyAdaptiveFontSp(22f, "A".repeat(75), fullPage = true) < storyAdaptiveFontSp(22f, "Short", fullPage = true))
        assertEquals(listOf(0, 1), storyLyricWindow(lines, 0, before = 2, after = 2).map { it.first })
    }

    @Test
    fun storyEnrichmentGapInjectionSweepAndCascadeStaySmooth() {
        val raw = listOf(
            LyricLine(startTimeMs = 3_000L, endTimeMs = 5_000L, text = "First line"),
            LyricLine(startTimeMs = 9_000L, endTimeMs = 11_000L, text = "After break"),
        )
        val rows = storyEnrichRows(raw)
        assertEquals(4, rows.size) // intro gap, first, interlude gap, second
        assertTrue(rows[0].isGap)
        assertTrue(!rows[1].isGap)
        assertTrue(rows[2].isGap)
        assertEquals("After break", rows[3].text)
        assertEquals(0, storyActiveRowIndex(rows, 1_000L))
        assertEquals(1, storyActiveRowIndex(rows, 3_500L))
        assertEquals(2, storyActiveRowIndex(rows, 6_500L))
        assertEquals(3, storyActiveRowIndex(rows, 9_200L))
        val midChars = storyRevealedChars(rows[1], 4_000L)
        assertTrue(midChars > 1f && midChars < rows[1].text.length.toFloat())
        assertTrue(
            storyCascadeOffsetPx(
                elapsedMs = 120f,
                durationMs = 400,
                deltaPx = 100f,
                stepBehind = 2,
                maxSteps = 3,
                staggerFrac = 0.06f,
                easing = StoryDynamicEasing,
            ) > 0f
        )
        assertEquals(
            0f,
            storyCascadeOffsetPx(
                elapsedMs = 120f,
                durationMs = 400,
                deltaPx = 100f,
                stepBehind = 0,
                maxSteps = 3,
                staggerFrac = 0.06f,
                easing = StoryDynamicEasing,
            ),
            0.001f,
        )
    }

    @Test
    fun automixFadeEnvelopeAndPcmFadeShapeClipStartAndEnd() {
        // Starts gently at 0, reaches full level in the middle, fades smoothly to 0 at end.
        assertEquals(0f, discoveryFadeEnvelopeGain(0L, 10_000L), 0.001f)
        val midIn = discoveryFadeEnvelopeGain(190L, 10_000L)
        assertTrue(midIn > 0.3f && midIn < 0.99f)
        assertEquals(1f, discoveryFadeEnvelopeGain(2_000L, 10_000L), 0.001f)
        val midOut = discoveryFadeEnvelopeGain(9_000L, 10_000L)
        assertTrue(midOut > 0.3f && midOut < 0.99f)
        assertEquals(0f, discoveryFadeEnvelopeGain(10_000L, 10_000L), 0.001f)

        // Verify 16-bit LE PCM scaling attenuates samples at clip end and leaves mid-clip intact.
        val sample = 10_000.toShort()
        val lo = (sample.toInt() and 0xFF).toByte()
        val hi = ((sample.toInt() shr 8) and 0xFF).toByte()
        val midPcm = byteArrayOf(lo, hi, lo, hi)
        DiscoveryStoryExporter.applyStoryPcmAutomixFade(midPcm, 48_000, 1, startPtsMs = 2_000L, clipDurationMs = 10_000L)
        assertEquals(10_000, ((midPcm[1].toInt() shl 8) or (midPcm[0].toInt() and 0xFF)).toShort().toInt())

        val endPcm = byteArrayOf(lo, hi, lo, hi)
        DiscoveryStoryExporter.applyStoryPcmAutomixFade(endPcm, 48_000, 1, startPtsMs = 10_000L, clipDurationMs = 10_000L)
        assertEquals(0, ((endPcm[1].toInt() shl 8) or (endPcm[0].toInt() and 0xFF)).toShort().toInt())
    }
}
