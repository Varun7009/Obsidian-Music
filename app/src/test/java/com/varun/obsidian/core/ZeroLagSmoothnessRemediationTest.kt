package com.varun.obsidian.core

import androidx.compose.runtime.Immutable
import com.varun.obsidian.core.components.BlurMaskFilterCache
import com.varun.obsidian.core.data.lyrics.LyricLine
import com.varun.obsidian.core.data.lyrics.LyricSyllable
import com.varun.obsidian.core.data.lyrics.LyricWord
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.music.TrackLinks
import com.varun.obsidian.core.playback.AnalysisStore
import com.varun.obsidian.core.playback.TrackAnalysis
import com.varun.obsidian.features.home.domain.model.HomeFeedResult
import com.varun.obsidian.features.home.domain.model.HomeShelf
import com.varun.obsidian.features.home.domain.model.HomeTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Validates zero-lag smoothness optimization contracts and model stability annotations.
 */
class ZeroLagSmoothnessRemediationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `domain models have Immutable annotation for Compose skipping in compiled bytecode`() {
        val models = listOf(
            HomeShelf::class.java,
            HomeTrack::class.java,
            HomeFeedResult::class.java,
            SearchResult::class.java,
            TrackLinks::class.java,
            LyricLine::class.java,
            LyricWord::class.java,
            LyricSyllable::class.java,
        )

        for (clazz in models) {
            val resourcePath = clazz.name.replace('.', '/') + ".class"
            val classStream = clazz.classLoader?.getResourceAsStream(resourcePath)
            assertNotNull("Class bytecode resource must exist for ${clazz.simpleName}", classStream)
            val bytes = classStream!!.use { it.readBytes() }
            val bytecodeString = String(bytes, Charsets.ISO_8859_1)
            assertTrue(
                "${clazz.simpleName} bytecode must contain Landroidx/compose/runtime/Immutable; annotation",
                bytecodeString.contains("Landroidx/compose/runtime/Immutable;")
            )
        }
    }

    @Test
    fun `LyricWord charsSungAt calculation handles boundary conditions`() {
        val word = LyricWord(
            startMs = 1000L,
            endMs = 2000L,
            text = "Smoothness",
            syllables = listOf(
                LyricSyllable(startMs = 1000L, endMs = 1500L, startChar = 0, endChar = 6),
                LyricSyllable(startMs = 1500L, endMs = 2000L, startChar = 6, endChar = 10),
            )
        )

        assertTrue(word.charsSungAt(500L) == 0f)
        assertTrue(word.charsSungAt(1000L) == 0f)
        assertTrue(word.charsSungAt(1250L) > 0f && word.charsSungAt(1250L) < 6f)
        assertTrue(word.charsSungAt(1500L) == 6f)
        assertTrue(word.charsSungAt(2000L) == 10f)
        assertTrue(word.charsSungAt(2500L) == 10f)
    }

    @Test
    fun `LyricLine isLifted respects timing boundaries without relayout`() {
        val line = LyricLine(
            timeMs = 1000L,
            text = "Zero Lag Obsidian",
            words = listOf(
                LyricWord(1000L, 1500L, "Zero"),
                LyricWord(1500L, 2000L, "Lag"),
                LyricWord(2000L, 2500L, "Obsidian")
            )
        )

        assertTrue(!line.isLifted(500L))
        assertTrue(line.isLifted(1500L))
        assertTrue(line.isLifted(2200L))
    }

    @Test
    fun `BlurMaskFilterCache handles edge cases including zero, negative, and NaN radii`() {
        val f1 = BlurMaskFilterCache.get(10f)
        val f2 = BlurMaskFilterCache.get(10f)
        assertSame("BlurMaskFilterCache must return cached singleton instance for identical radius", f1, f2)

        val fBucket1 = BlurMaskFilterCache.get(4.1f)
        val fBucket2 = BlurMaskFilterCache.get(4.2f)
        assertSame("BlurMaskFilterCache must quantize nearby radii to same 0.5 bucket", fBucket1, fBucket2)

        // Robustness: zero, negative, and NaN
        val fZero = BlurMaskFilterCache.get(0f)
        assertNotNull(fZero)

        val fNeg = BlurMaskFilterCache.get(-5f)
        assertNotNull(fNeg)

        val fNan = BlurMaskFilterCache.get(Float.NaN)
        assertNotNull(fNan)
    }

    @Test
    fun `AnalysisStore memoryCache serves cached analysis and persists safely`() {
        val storeDir = tempFolder.newFolder("analysis_test")
        val store = AnalysisStore { storeDir }

        val analysis = TrackAnalysis(
            status = TrackAnalysis.STATUS_READY,
            trackId = "track_smoothness_1",
            duration = 180.0,
            bpm = 120.0,
            beatInterval = 0.5,
            beatConfidence = 0.9,
            firstBeat = 0.5,
            key = "C",
            keyConfidence = 0.9
        )

        store.save("track_smoothness_1", analysis)

        val loaded = store.load("track_smoothness_1")
        assertNotNull("Loaded analysis from memoryCache must not be null", loaded)
        assertEquals("track_smoothness_1", loaded?.trackId)
        assertEquals(120.0, loaded?.bpm ?: 0.0, 0.001)
        assertEquals(180.0, loaded?.duration ?: 0.0, 0.001)
    }
}
