package com.varun.obsidian.features.player.lyrics.kinetic

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.varun.obsidian.core.data.local.LyricsStyleNormalizer
import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.core.music.LyricWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KineticLyricsModelsTest {

    @Test
    fun lyricsStyleNormalizer_normalizesKineticVariants() {
        assertEquals(LyricsStyleNormalizer.KINETIC, LyricsStyleNormalizer.normalize("Kinetic"))
        assertEquals(LyricsStyleNormalizer.KINETIC, LyricsStyleNormalizer.normalize("Kinetic Type"))
        assertEquals(LyricsStyleNormalizer.DYNAMIC, LyricsStyleNormalizer.normalize("LegacyStyle"))
        assertEquals(LyricsStyleNormalizer.DYNAMIC, LyricsStyleNormalizer.normalize("Dynamic"))
    }

    @Test
    fun buildBlocks_assignsConnectorsBoxedAndOutlinedRolesAndRespectsRowWidth() {
        val line = LyricLine(
            startTimeMs = 1_000L,
            endTimeMs = 4_000L,
            text = "Cut that ivory into skinny pieces"
        )
        val blocks = KineticLyricsPlanner.buildBlocks(
            lines = listOf(
                line,
                LyricLine(startTimeMs = 4_200L, endTimeMs = 7_000L, text = "Then she clean it with her face")
            ),
            maxCharsPerRow = 15,
            isSyncedTimeline = true
        )

        assertEquals(2, blocks.size)
        val first = blocks[0]
        val allTokens = first.rows.flatMap { it.tokens }
        assertEquals(6, allTokens.size)

        val intoToken = allTokens.first { it.rawText.equals("into", ignoreCase = true) }
        assertEquals(KineticTokenRole.CONNECTOR_ITALIC, intoToken.role)
        assertEquals("into", intoToken.displayText)

        assertEquals(1, allTokens.count { it.role == KineticTokenRole.DISPLAY_BOXED })
        assertTrue(allTokens.count { it.role == KineticTokenRole.DISPLAY_OUTLINED } <= 1)
        assertTrue(first.rows.size >= 2)
        assertTrue(allTokens.all { it.startTimeMs >= 1_000L && it.endTimeMs >= it.startTimeMs })
    }

    @Test
    fun buildBlocks_mergesTtmlSyllablesIntoSingleWordsWhileKeepingWholeWordsSeparate() {
        val syllableLine = LyricLine(
            startTimeMs = 500L,
            endTimeMs = 2_500L,
            text = "Supernova night",
            words = listOf(
                LyricWord("Su", 500L, 700L),
                LyricWord("per", 700L, 950L),
                LyricWord("no", 950L, 1_200L),
                LyricWord("va", 1_200L, 1_500L),
                LyricWord("night", 1_600L, 2_200L)
            )
        )
        val blocks = KineticLyricsPlanner.buildBlocks(listOf(syllableLine), maxCharsPerRow = 18, isSyncedTimeline = true)
        val tokens = blocks.first().rows.flatMap { it.tokens }
        assertEquals(listOf("SUPERNOVA", "NIGHT"), tokens.map { it.displayText })
        assertEquals(500L, tokens[0].startTimeMs)
        assertEquals(1_500L, tokens[0].endTimeMs)
        assertEquals(1_600L, tokens[1].startTimeMs)
    }

    @Test
    fun buildBlocks_detectsUnsyncedAndHandlesNonLatinCleanly() {
        val unsynced = listOf(
            LyricLine(0L, 0L, "First verse line"),
            LyricLine(0L, 0L, "प्यार दीवाना होता है")
        )
        assertFalse(KineticLyricsPlanner.isLyricsTimelineSynced(unsynced))

        val blocks = KineticLyricsPlanner.buildBlocks(unsynced, maxCharsPerRow = 14)
        assertEquals(2, blocks.size)
        val hindiTokens = blocks[1].rows.flatMap { it.tokens }
        assertFalse(hindiTokens.any { it.role == KineticTokenRole.CONNECTOR_ITALIC })
    }

    @Test
    fun paletteResolver_picksReadableInkOnBrightAndDarkAccentsAndDerivesFullPalette() {
        val neonPink = Color(0xFFFF6EC7)
        val deepBlue = Color(0xFF1A237E)
        val onPink = KineticPaletteResolver.pickContrastingInk(neonPink)
        val onBlue = KineticPaletteResolver.pickContrastingInk(deepBlue)
        assertEquals(Color(0xFF090A0D), onPink)
        assertEquals(Color.White, onBlue)

        val derived = KineticPaletteResolver.fromMeshColors(
            arrayOf(Color(0xFFE91E63), Color(0xFF6A1B9A), Color(0xFF1B0A14), Color(0xFF0D060A))
        )
        assertTrue(derived.accent.alpha == 1f)
        assertTrue(derived.backdropTint.alpha == 1f)
    }

    @Test
    fun buildBlocks_injectsInstrumentalGapsForLongIntrosAndBreaks() {
        val lines = listOf(
            LyricLine(startTimeMs = 5_000L, endTimeMs = 7_500L, text = "First line after intro"),
            LyricLine(startTimeMs = 13_000L, endTimeMs = 15_500L, text = "Second line after long solo"),
            LyricLine(startTimeMs = 16_000L, endTimeMs = 18_000L, text = "Immediate follow up")
        )
        val blocks = KineticLyricsPlanner.buildBlocks(lines, maxCharsPerRow = 16, isSyncedTimeline = true)

        assertEquals(5, blocks.size)
        assertTrue(blocks[0].isInstrumentalGap)
        assertEquals(0L, blocks[0].startTimeMs)
        assertEquals(5_000L, blocks[0].endTimeMs)

        assertFalse(blocks[1].isInstrumentalGap)
        assertTrue(blocks[2].isInstrumentalGap)
        assertEquals(7_500L, blocks[2].startTimeMs)
        assertEquals(13_000L, blocks[2].endTimeMs)

        assertFalse(blocks[3].isInstrumentalGap)
        assertFalse(blocks[4].isInstrumentalGap)
    }

    @Test
    fun resolveKineticDiscGeometry_portraitCentersDiscWithinAdaptiveBounds() {
        val geo = resolveKineticDiscGeometry(
            screenWidthDp = 411.dp,
            screenHeightDp = 891.dp,
            statusTopDp = 36.dp,
            navBottomDp = 24.dp,
            safeStartDp = 0.dp,
            safeEndDp = 0.dp,
            activeBlockHeightDp = 120.dp
        )

        assertFalse(geo.isLandscape)
        assertTrue(geo.diameterDp >= geo.minDiameterDp)
        assertTrue(geo.diameterDp <= geo.maxDiameterDp)
        assertEquals(205.5f, geo.centerXDp.value, 0.05f)
        assertEquals(geo.centerXDp.value - (geo.diameterDp.value / 2f), geo.startXDp.value, 0.05f)
        assertEquals(0f, geo.stageStartXDp.value, 0.01f)
    }

    @Test
    fun resolveKineticDiscGeometry_landscapeSplitsLeftDiscAndRightStageWithoutOverlap() {
        val compactPhone = resolveKineticDiscGeometry(
            screenWidthDp = 891.dp,
            screenHeightDp = 411.dp,
            statusTopDp = 0.dp,
            navBottomDp = 20.dp,
            safeStartDp = 36.dp,
            safeEndDp = 24.dp
        )

        assertTrue(compactPhone.isLandscape)
        assertTrue(compactPhone.diameterDp in 180.dp..380.dp)
        assertTrue(compactPhone.stageStartXDp >= compactPhone.leftPaneWidthDp + 36.dp)
        assertTrue(compactPhone.centerXDp + (compactPhone.diameterDp / 2f) <= compactPhone.stageStartXDp)

        val tablet = resolveKineticDiscGeometry(
            screenWidthDp = 1280.dp,
            screenHeightDp = 800.dp,
            statusTopDp = 24.dp,
            navBottomDp = 24.dp,
            safeStartDp = 0.dp,
            safeEndDp = 0.dp
        )

        assertTrue(tablet.isLandscape)
        assertTrue(tablet.diameterDp in 180.dp..380.dp)
        assertTrue(tablet.stageWidthDp >= 200.dp)
        assertTrue(tablet.centerXDp + (tablet.diameterDp / 2f) < tablet.stageStartXDp)
    }

    @Test
    fun buildBlocks_hindiPreservesWholeWordsMergesNfcSyllablesAndPacksMultiWordRows() {
        val plainHindiLine = LyricLine(
            startTimeMs = 1_000L,
            endTimeMs = 4_500L,
            text = "हम तेरे बिन अब रह नहीं सकते"
        )
        val nfdSyllableHindiLine = LyricLine(
            startTimeMs = 5_000L,
            endTimeMs = 8_500L,
            text = "ज़िन्दगी बन गए",
            words = listOf(
                LyricWord("ज\u093C\u093F", 5_000L, 5_600L),
                LyricWord("न्द", 5_600L, 6_100L),
                LyricWord("गी ", 6_100L, 6_600L),
                LyricWord("बन ", 6_700L, 7_400L),
                LyricWord("गए", 7_400L, 8_400L)
            )
        )

        val blocks = KineticLyricsPlanner.buildBlocks(
            lines = listOf(plainHindiLine, nfdSyllableHindiLine),
            maxCharsPerRow = 16,
            isSyncedTimeline = true
        )

        val firstBlock = blocks.first { !it.isInstrumentalGap }
        assertEquals(KineticScriptProfile.COMPLEX_INDIC_SEA, firstBlock.scriptProfile)
        assertFalse(firstBlock.isRtl)
        val firstTokens = firstBlock.rows.flatMap { it.tokens }
        assertEquals(listOf("हम", "तेरे", "बिन", "अब", "रह", "नहीं", "सकते"), firstTokens.map { it.displayText })
        assertTrue(firstBlock.rows.first().tokens.size >= 3)
        assertFalse(firstTokens.any { it.role == KineticTokenRole.DISPLAY_OUTLINED || it.role == KineticTokenRole.CONNECTOR_ITALIC })

        val secondBlock = blocks.last()
        val mergedWords = secondBlock.rows.flatMap { it.tokens }.map { it.displayText }
        assertEquals(listOf("ज़िन्दगी", "बन", "गए"), mergedWords)
    }

    @Test
    fun buildBlocks_arabicSetsRtlDirectionAndOmitsHollowStrokes() {
        val arabicLine = LyricLine(
            startTimeMs = 1_000L,
            endTimeMs = 4_000L,
            text = "أحبك يا عمري كل يوم"
        )
        val blocks = KineticLyricsPlanner.buildBlocks(listOf(arabicLine), maxCharsPerRow = 16, isSyncedTimeline = true)
        val block = blocks.first()
        assertEquals(KineticScriptProfile.RTL_COMPLEX, block.scriptProfile)
        assertTrue(block.isRtl)
        val tokens = block.rows.flatMap { it.tokens }
        assertEquals(listOf("أحبك", "يا", "عمري", "كل", "يوم"), tokens.map { it.displayText })
        assertFalse(tokens.any { it.role == KineticTokenRole.DISPLAY_OUTLINED || it.role == KineticTokenRole.CONNECTOR_ITALIC })
    }

    @Test
    fun buildBlocks_segmentsCjkKoreanAndThaiCleanlyWithoutLetterBoxing() {
        val japaneseLine = LyricLine(startTimeMs = 1_000L, endTimeMs = 4_000L, text = "こんなに好きになっちゃっていいの")
        val koreanLine = LyricLine(startTimeMs = 4_200L, endTimeMs = 7_000L, text = "어제보다 빛나는 오늘")
        val thaiLine = LyricLine(startTimeMs = 7_200L, endTimeMs = 10_000L, text = "ฉันคิดถึงเธอทุกวัน")

        val blocks = KineticLyricsPlanner.buildBlocks(
            lines = listOf(japaneseLine, koreanLine, thaiLine),
            maxCharsPerRow = 16,
            isSyncedTimeline = true
        )

        assertEquals(KineticScriptProfile.CJK_HANGUL, blocks[0].scriptProfile)
        assertTrue(blocks[0].rows.flatMap { it.tokens }.size >= 2)
        assertFalse(blocks[0].rows.flatMap { it.tokens }.any { it.role == KineticTokenRole.DISPLAY_OUTLINED })

        assertEquals(KineticScriptProfile.CJK_HANGUL, blocks[1].scriptProfile)
        assertEquals(listOf("어제보다", "빛나는", "오늘"), blocks[1].rows.flatMap { it.tokens }.map { it.displayText })

        assertEquals(KineticScriptProfile.COMPLEX_INDIC_SEA, blocks[2].scriptProfile)
        assertTrue(blocks[2].rows.flatMap { it.tokens }.isNotEmpty())
    }
}
