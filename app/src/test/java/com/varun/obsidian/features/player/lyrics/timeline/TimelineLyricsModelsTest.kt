package com.varun.obsidian.features.player.lyrics.timeline

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import com.varun.obsidian.core.data.local.LyricsStyleNormalizer
import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.core.music.LyricWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineLyricsModelsTest {
    @Test
    fun shortGapNeverRestartsTheConnectorAtTheVocalTail() {
        val lines = listOf(
            TimelinePhrase(0, 0L, 1000L, "one", listOf(TimelineWord("a", "one", 0L, 1000L, 0))),
            TimelinePhrase(1, 1060L, 2000L, "two", listOf(TimelineWord("b", "two", 1060L, 2000L, 0)))
        )
        val progress = (720L..1059L).map { TimelinePlaybackInterpolator.sample(lines, it).connectorFraction }
        assertTrue(progress.zipWithNext().all { (a, b) -> b >= a })
        assertTrue(progress.last() > 0.99f)
    }


    @Test
    fun lyricsStyleNormalizer_normalizesTimelineVariantsAndKeepsKineticSeparate() {
        assertEquals(LyricsStyleNormalizer.TIMELINE, LyricsStyleNormalizer.normalize("Timeline"))
        assertEquals(LyricsStyleNormalizer.TIMELINE, LyricsStyleNormalizer.normalize("Timeline Track"))
        assertEquals(LyricsStyleNormalizer.TIMELINE, LyricsStyleNormalizer.normalize("Timeline Lyrics"))
        assertEquals(LyricsStyleNormalizer.KINETIC, LyricsStyleNormalizer.normalize("Kinetic"))
        assertNotEquals(LyricsStyleNormalizer.TIMELINE, LyricsStyleNormalizer.KINETIC)
    }

    @Test
    fun buildPhrases_synthesizesMonotonicWordTimingsFromLineTimestamps() {
        val lines = listOf(
            LyricLine(startTimeMs = 1_000L, endTimeMs = 3_400L, text = "Running up that hill"),
            LyricLine(startTimeMs = 3_600L, endTimeMs = 6_200L, text = "With no problems")
        )

        assertTrue(TimelineLyricsPlanner.isLyricsTimelineSynced(lines))
        val phrases = TimelineLyricsPlanner.buildPhrases(lines, isSyncedTimeline = true)

        assertEquals(2, phrases.size)
        val firstWords = phrases[0].words
        assertEquals(listOf("Running", "up", "that", "hill"), firstWords.map { it.text })
        assertEquals(1_000L, firstWords.first().startMs)
        assertTrue(firstWords.zipWithNext().all { (a, b) -> a.endMs <= b.startMs && a.startMs < a.endMs })
        assertFalse(phrases[0].hasGenuineWordSync)
    }

    @Test
    fun buildPhrases_mergesSyllablesIntoCombinedWordsAndPreservesGenuineSync() {
        val syllableLine = LyricLine(
            startTimeMs = 500L,
            endTimeMs = 2_400L,
            text = "Supernova night",
            words = listOf(
                LyricWord("Su", 500L, 700L),
                LyricWord("per", 700L, 950L),
                LyricWord("no", 950L, 1_200L),
                LyricWord("va", 1_200L, 1_500L),
                LyricWord("night", 1_600L, 2_200L)
            ),
            wordsAreSynthetic = false
        )

        val phrases = TimelineLyricsPlanner.buildPhrases(listOf(syllableLine), isSyncedTimeline = true)
        assertEquals(1, phrases.size)
        assertTrue(phrases[0].hasGenuineWordSync)
        assertEquals(listOf("Supernova", "night"), phrases[0].words.map { it.text })
        assertEquals(500L, phrases[0].words[0].startMs)
        assertEquals(1_500L, phrases[0].words[0].endMs)
        assertEquals(1_600L, phrases[0].words[1].startMs)
    }

    @Test
    fun buildPhrases_insertsThreeDotInstrumentalGapsOnIntroInterludesAndOutroAtFourSeconds() {
        val shortBreakLines = listOf(
            LyricLine(startTimeMs = 2_500L, endTimeMs = 5_000L, text = "Opening phrase"),
            LyricLine(startTimeMs = 7_200L, endTimeMs = 10_000L, text = "After short breath")
        )
        val noDotsForShortBreak = TimelineLyricsPlanner.buildPhrases(
            lines = shortBreakLines,
            isSyncedTimeline = true,
            trackDurationMs = 12_500L
        )
        assertEquals(2, noDotsForShortBreak.size)
        assertTrue(noDotsForShortBreak.none { it.isInstrumentalGap })

        val longInterludeLines = listOf(
            LyricLine(startTimeMs = 5_000L, endTimeMs = 7_500L, text = "After five second intro"),
            LyricLine(startTimeMs = 13_500L, endTimeMs = 16_500L, text = "After six second solo")
        )

        val phrases = TimelineLyricsPlanner.buildPhrases(
            lines = longInterludeLines,
            isSyncedTimeline = true,
            trackDurationMs = 22_000L
        )
        assertEquals(5, phrases.size)
        assertTrue(phrases[0].isInstrumentalGap)
        assertEquals(3, phrases[0].words.size)
        assertEquals(0L, phrases[0].words.first().startMs)
        assertEquals(5_000L, phrases[0].words.last().endMs)
        assertFalse(phrases[1].isInstrumentalGap)
        assertTrue(phrases[2].isInstrumentalGap)
        assertEquals(3, phrases[2].words.size)
        assertFalse(phrases[3].isInstrumentalGap)
        assertTrue(phrases[4].isInstrumentalGap)
        assertEquals(3, phrases[4].words.size)
        assertEquals(22_000L, phrases[4].words.last().endMs)
    }

    @Test
    fun buildPhrases_supportsHindiWordsArabicRtlJapaneseUnspacedAndUnsynced() {
        val unsynced = listOf(
            LyricLine(0L, 0L, "प्यार दीवाना होता है"),
            LyricLine(0L, 0L, "حبك في قلبي دائما"),
            LyricLine(0L, 0L, "夜に駆ける君と")
        )
        assertFalse(TimelineLyricsPlanner.isLyricsTimelineSynced(unsynced))

        val phrases = TimelineLyricsPlanner.buildPhrases(unsynced, isSyncedTimeline = false)
        assertEquals(3, phrases.size)
        assertEquals(listOf("प्यार", "दीवाना", "होता", "है"), phrases[0].words.map { it.text })
        assertFalse(phrases[0].isRtl)
        assertTrue(phrases[1].isRtl)
        assertTrue(phrases[2].words.size >= 2)

        assertTrue(
            TimelineLyricsPlanner.isPlaceholderOrUnavailable(
                listOf(LyricLine(0L, 0L, "Lyrics not found for this track."))
            )
        )
        assertTrue(
            TimelineLyricsPlanner.buildPhrases(
                listOf(LyricLine(0L, 0L, "Lyrics not found for this track."))
            ).isEmpty()
        )
    }

    @Test
    fun interpolator_tracksLeadInWordsConnectorGlideAndBackwardSeek() {
        val lines = listOf(
            LyricLine(startTimeMs = 1_000L, endTimeMs = 3_000L, text = "One two three"),
            LyricLine(startTimeMs = 4_000L, endTimeMs = 6_000L, text = "Four five")
        )
        val phrases = TimelineLyricsPlanner.buildPhrases(lines, isSyncedTimeline = true)

        val beforeStart = TimelinePlaybackInterpolator.sample(phrases, 400L)
        assertTrue(beforeStart.isLeadInBeforeStart)
        assertEquals(0f, beforeStart.phraseRailFraction, 0.0001f)

        val insideSamples = listOf(1_100L, 1_800L, 2_400L, 2_900L).map {
            TimelinePlaybackInterpolator.sample(phrases, it)
        }
        assertTrue(insideSamples.all { it.activePhraseIndex == 0 && !it.isLeadInBeforeStart })
        assertTrue(insideSamples.zipWithNext().all { (a, b) -> b.phraseRailFraction >= a.phraseRailFraction })

        val midConnector = TimelinePlaybackInterpolator.sample(phrases, 3_500L)
        assertEquals(0, midConnector.activePhraseIndex)
        assertEquals(1f, midConnector.phraseRailFraction, 0.0001f)
        assertEquals(0.5f, midConnector.connectorFraction, 0.05f)

        val enteredNext = TimelinePlaybackInterpolator.sample(phrases, 4_100L)
        assertEquals(1, enteredNext.activePhraseIndex)
        assertEquals(0f, enteredNext.connectorFraction, 0.0001f)

        val seekedBack = TimelinePlaybackInterpolator.sample(phrases, 1_500L)
        assertEquals(0, seekedBack.activePhraseIndex)
    }

    @Test
    fun interpolator_reservesSmoothConnectorGlideWindowForZeroGapLrcLines() {
        val zeroGapLrc = listOf(
            LyricLine(startTimeMs = 1_000L, endTimeMs = 3_000L, text = "First line zero gap"),
            LyricLine(startTimeMs = 3_000L, endTimeMs = 5_000L, text = "Second line starts right away")
        )
        val phrases = TimelineLyricsPlanner.buildPhrases(zeroGapLrc, isSyncedTimeline = true)

        val midPhrase = TimelinePlaybackInterpolator.sample(phrases, 2_000L)
        assertEquals(0, midPhrase.activePhraseIndex)
        assertEquals(0f, midPhrase.connectorFraction, 0.0001f)
        assertTrue(midPhrase.phraseRailFraction > 0.45f)

        val duringScurve = TimelinePlaybackInterpolator.sample(phrases, 2_940L)
        assertEquals(0, duringScurve.activePhraseIndex)
        assertEquals(1f, duringScurve.phraseRailFraction, 0.0001f)
        assertTrue(duringScurve.connectorFraction in 0.25f..0.90f)

        val nextStart = TimelinePlaybackInterpolator.sample(phrases, 3_020L)
        assertEquals(1, nextStart.activePhraseIndex)
        assertEquals(0f, nextStart.connectorFraction, 0.0001f)

        // Verify balanced acoustic weights prevent 1-letter words from rushing wildly faster than adjacent words
        val cadencePhrases = TimelineLyricsPlanner.buildPhrases(
            listOf(LyricLine(1_000L, 4_000L, "I talkin' money")),
            isSyncedTimeline = true
        )
        val w0Dur = cadencePhrases[0].words[0].let { it.endMs - it.startMs }
        val w1Dur = cadencePhrases[0].words[1].let { it.endMs - it.startMs }
        assertTrue(w0Dur >= 500L)
        assertTrue(w1Dur >= w0Dur)
    }

    @Test
    fun resolveTimelineMetrics_scalesCleanlyAcrossFormFactorsAndOrientations() {
        val phonePortrait = resolveTimelineMetrics(390.dp, 844.dp, 32.dp, 24.dp)
        val phoneLandscape = resolveTimelineMetrics(844.dp, 390.dp, 0.dp, 24.dp)
        val tabletPortrait = resolveTimelineMetrics(800.dp, 1280.dp, 28.dp, 24.dp)
        val tabletLandscape = resolveTimelineMetrics(1280.dp, 800.dp, 28.dp, 24.dp)

        assertFalse(phonePortrait.isLandscape)
        assertFalse(phonePortrait.isTablet)
        assertTrue(phoneLandscape.isLandscape)
        assertFalse(phoneLandscape.isTablet)
        assertFalse(tabletPortrait.isLandscape)
        assertTrue(tabletPortrait.isTablet)
        assertTrue(tabletLandscape.isLandscape)
        assertTrue(tabletLandscape.isTablet)

        assertTrue(tabletLandscape.primaryFontSize.value > phonePortrait.primaryFontSize.value)
        assertTrue(tabletLandscape.connectorSpanDp > phonePortrait.connectorSpanDp)
        assertTrue(phoneLandscape.stepDropDp < tabletPortrait.stepDropDp)
        assertTrue(phonePortrait.connectorSpanDp > phonePortrait.stepDropDp)
        assertTrue(phoneLandscape.connectorSpanDp > phoneLandscape.stepDropDp)
        assertTrue(tabletPortrait.connectorSpanDp > tabletPortrait.stepDropDp)
        assertTrue(tabletLandscape.connectorSpanDp > tabletLandscape.stepDropDp)
        assertTrue(phonePortrait.primaryFontSize.value >= 22f)
        assertTrue(phonePortrait.lineStrokeDp >= 7.4.dp)
        assertTrue(tabletLandscape.lineStrokeDp >= 8.6.dp)
        assertTrue(phonePortrait.ringRadiusDp >= 11.4.dp)
    }

    @Test
    fun paletteResolver_ensuresTwoToneGradientContrastDarkWashAndMonoFallback() {
        val defaultPalette = TimelinePaletteResolver.fromMeshColors(emptyArray())
        assertEquals(TimelinePalette.Default, defaultPalette)

        val singleHuePalette = TimelinePaletteResolver.fromMeshColors(
            arrayOf(Color(0xFFE53935), Color(0xFFD32F2F), Color(0xFFB71C1C))
        )
        assertNotEquals(singleHuePalette.accentStart, singleHuePalette.accentEnd)
        assertTrue(singleHuePalette.ambientWashBottom.luminance() < 0.08f)

        val monoPalette = TimelinePaletteResolver.fromMeshColors(
            arrayOf(Color(0xFF888888), Color(0xFF777777), Color(0xFF444444))
        )
        assertEquals(Color.White, monoPalette.nodeRing)
    }

    @Test
    fun paletteResolver_prefersContrastingSecondaryAccentsAndLuminousRingOnRedBackdrop() {
        val redBlueCover = TimelinePaletteResolver.fromMeshColors(
            arrayOf(Color(0xFFD01010), Color(0xFFF2CA1E), Color(0xFF1E88E5), Color(0xFF9C27B0))
        )
        assertNotEquals(redBlueCover.accentStart, redBlueCover.accentEnd)
        assertNotEquals(redBlueCover.accentTertiary, redBlueCover.accentEnd)
        assertNotEquals(redBlueCover.accentTertiary, redBlueCover.accentStart)
        assertTrue(redBlueCover.accentEnd.blue > 0.35f)
        assertTrue(redBlueCover.nodeRing.luminance() > 0.35f)
        assertTrue(redBlueCover.ambientWashBottom.luminance() < 0.08f)
    }

    @Test
    fun sampleTimelineStaircaseY_tracksFlatRailsAndSmoothConnectorsForLtrAndRtl() {
        val ltrSpans = listOf(
            TimelineStaircaseSpan(entryX = 0f, exitX = 200f, y = 0f),
            TimelineStaircaseSpan(entryX = 300f, exitX = 500f, y = -100f)
        )
        assertEquals(0f, sampleTimelineStaircaseY(ltrSpans, 100f), 0.001f)
        assertEquals(-50f, sampleTimelineStaircaseY(ltrSpans, 250f), 0.001f)
        assertEquals(-100f, sampleTimelineStaircaseY(ltrSpans, 420f), 0.001f)
        assertEquals(0f, sampleTimelineStaircaseY(ltrSpans, -50f), 0.001f)
        assertEquals(-100f, sampleTimelineStaircaseY(ltrSpans, 700f), 0.001f)

        val rtlSpans = listOf(
            TimelineStaircaseSpan(entryX = 0f, exitX = -200f, y = 0f),
            TimelineStaircaseSpan(entryX = -300f, exitX = -500f, y = -100f)
        )
        assertEquals(0f, sampleTimelineStaircaseY(rtlSpans, -120f), 0.001f)
        assertEquals(-50f, sampleTimelineStaircaseY(rtlSpans, -250f), 0.001f)
        assertEquals(-100f, sampleTimelineStaircaseY(rtlSpans, -450f), 0.001f)
    }

    @Test
    fun interpolator_stepsThroughInstrumentalThreeDotBeatsSmoothly() {
        val lines = listOf(
            LyricLine(startTimeMs = 6_000L, endTimeMs = 8_500L, text = "First vocal word")
        )
        val phrases = TimelineLyricsPlanner.buildPhrases(lines, isSyncedTimeline = true, trackDurationMs = 15_000L)
        assertEquals(3, phrases.size) // 6s intro gap + vocal + 6.5s outro gap

        val beat0 = TimelinePlaybackInterpolator.sample(phrases, 500L)
        val beat1 = TimelinePlaybackInterpolator.sample(phrases, 2_500L)
        val beat2 = TimelinePlaybackInterpolator.sample(phrases, 4_500L)
        val glideToVocal = TimelinePlaybackInterpolator.sample(phrases, 5_800L)
        val vocal = TimelinePlaybackInterpolator.sample(phrases, 6_200L)
        val outroBeat = TimelinePlaybackInterpolator.sample(phrases, 12_000L)

        assertEquals(0, beat0.activePhraseIndex)
        assertEquals(0, beat0.activeWordIndex)
        assertEquals(1, beat1.activeWordIndex)
        assertEquals(2, beat2.activeWordIndex)
        assertTrue(glideToVocal.connectorFraction > 0.1f)
        assertEquals(1, vocal.activePhraseIndex)
        assertEquals(2, outroBeat.activePhraseIndex)
    }
}
