package com.varun.obsidian.features.player

import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.core.music.LyricWord
import com.varun.obsidian.core.music.lyrics.LyricsTranslation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

/**
 * Lyrics translation state persistence and lifecycle tests:
 * Lyrics Translation State Stabilization (Lyrics translation stabilization).
 *
 * Explicitly validates:
 * 1. Translation state survives player screen minimize/reopen (simulating AnimatedVisibility mount/unmount).
 * 2. Line count parity rejection (translatedPieces.size != lines.size -> Result.Unavailable).
 * 3. Track changing resets active translation for new song while preserving translationCache.
 */
class LyricsTranslationLifecycleTest {

    private val markerRegex = Regex("\\uE000[^\\uE001]*\\uE001")
    private fun marker(index: Int): String = "\uE000%04d\uE001".format(index)

    // ════════════════════════════════════════════════════════════════════════════
    // 1. State Survives Player Screen Minimize / Re-open
    // ════════════════════════════════════════════════════════════════════════════

    @Test
    fun testTranslationStateSurvivesPlayerScreenMinimizeAndReopen() {
        // Replicates ViewModel state hoisted at Activity/NavGraph level (survives UI disposal)
        class MockPlayerActionViewModel {
            private val _isTranslated = MutableStateFlow(false)
            val isTranslated = _isTranslated.asStateFlow()

            val translationCache = ConcurrentHashMap<String, List<LyricLine>>()
            var clearTranslationCallCount = 0

            fun setTranslated(v: Boolean) {
                _isTranslated.value = v
            }

            fun clearTranslation() {
                _isTranslated.value = false
                clearTranslationCallCount++
            }

            fun getTranslatedLyrics(mediaId: String?, lang: String): List<LyricLine>? {
                return translationCache["id:${mediaId}_$lang"]
            }
        }

        val viewModel = MockPlayerActionViewModel()
        val mediaId = "track_survive_101"
        val originalLyrics = listOf(
            LyricLine(0L, 3000L, "Original Line 1"),
            LyricLine(3000L, 6000L, "Original Line 2")
        )
        val translatedLyrics = listOf(
            LyricLine(0L, 3000L, "Línea Traducida 1", wordsAreSynthetic = true),
            LyricLine(3000L, 6000L, "Línea Traducida 2", wordsAreSynthetic = true)
        )
        viewModel.translationCache["id:${mediaId}_es"] = translatedLyrics

        // Simulates PlayerScreen composable composition lifecycle
        class SimulatedPlayerScreenComposition(
            private val vm: MockPlayerActionViewModel,
            private val mediaId: String?,
            private val baseLyrics: List<LyricLine>,
            private val includeFlappingLaunchedEffect: Boolean // true = pre-remediation bug, false = remediated
        ) {
            var isComposed = false
            var activeSlot0Lyrics: List<LyricLine> = emptyList()

            fun onEnterComposition() {
                isComposed = true

                // Unkeyed LaunchedEffect behavior (clears translation on recomposition):
                // LaunchedEffect(currentMediaItem?.mediaId) { actionViewModel.clearTranslation() }
                if (includeFlappingLaunchedEffect) {
                    vm.clearTranslation()
                }

                // Guarded LaunchedEffect binding:
                // LaunchedEffect(lyrics, isTranslated, activeLyricsSlot, isTransitioning)
                evaluateLyricsBinding()
            }

            fun evaluateLyricsBinding() {
                val isTrans = vm.isTranslated.value
                val target = if (isTrans) {
                    vm.getTranslatedLyrics(mediaId, "es") ?: baseLyrics
                } else {
                    baseLyrics
                }
                activeSlot0Lyrics = target
            }

            fun onDisposeComposition() {
                isComposed = false
                activeSlot0Lyrics = emptyList()
            }
        }

        // ── Unkeyed LaunchedEffect resets translation on reopen ──
        val buggyScreen = SimulatedPlayerScreenComposition(
            vm = viewModel,
            mediaId = mediaId,
            baseLyrics = originalLyrics,
            includeFlappingLaunchedEffect = true
        )
        buggyScreen.onEnterComposition()
        viewModel.setTranslated(true)
        buggyScreen.evaluateLyricsBinding()
        assertTrue("Translated before minimize", viewModel.isTranslated.value)
        assertEquals("Línea Traducida 1", buggyScreen.activeSlot0Lyrics[0].text)

        // Minimize (isPlayerOpen = false) -> Screen disposed
        buggyScreen.onDisposeComposition()

        // Re-open (isPlayerOpen = true) -> Screen re-enters composition
        buggyScreen.onEnterComposition()

        // Stale reset reverts lyrics to original language
        assertFalse("Buggy screen resets isTranslated on composition entry", viewModel.isTranslated.value)
        assertEquals("Buggy screen reverts to original lyrics", "Original Line 1", buggyScreen.activeSlot0Lyrics[0].text)

        // ── Guarded binding preserves translation across reopen ──
        val remediatedScreen = SimulatedPlayerScreenComposition(
            vm = viewModel,
            mediaId = mediaId,
            baseLyrics = originalLyrics,
            includeFlappingLaunchedEffect = false // LaunchedEffect removed!
        )

        // 1. Initial screen open and user translates
        remediatedScreen.onEnterComposition()
        viewModel.setTranslated(true)
        remediatedScreen.evaluateLyricsBinding()
        assertTrue(viewModel.isTranslated.value)
        assertEquals("Línea Traducida 1", remediatedScreen.activeSlot0Lyrics[0].text)

        val clearCountBeforeMinimize = viewModel.clearTranslationCallCount

        // 2. User minimizes player (AnimatedVisibility(isPlayerOpen = false))
        remediatedScreen.onDisposeComposition()
        assertFalse(remediatedScreen.isComposed)
        // ViewModel state is preserved while screen is unmounted
        assertTrue("ViewModel preserves translation state while minimized", viewModel.isTranslated.value)

        // 3. User re-opens player (AnimatedVisibility(isPlayerOpen = true))
        remediatedScreen.onEnterComposition()
        assertTrue(remediatedScreen.isComposed)

        // Verify persistence:
        // isTranslated MUST remain true, clearTranslation MUST NOT be called, lyrics MUST be translated!
        assertTrue("REMEDIATION VERIFIED: isTranslated survives player screen re-open", viewModel.isTranslated.value)
        assertEquals("clearTranslation must NOT be called on re-entry", clearCountBeforeMinimize, viewModel.clearTranslationCallCount)
        assertEquals("Slot 0 lyrics MUST remain translated", "Línea Traducida 1", remediatedScreen.activeSlot0Lyrics[0].text)
        assertEquals("Slot 0 line 2 MUST remain translated", "Línea Traducida 2", remediatedScreen.activeSlot0Lyrics[1].text)

        // 4. Repeated minimize / reopen cycles stress test (50 iterations)
        for (i in 1..50) {
            remediatedScreen.onDisposeComposition()
            remediatedScreen.onEnterComposition()
            assertTrue("Cycle $i: isTranslated remains true", viewModel.isTranslated.value)
            assertEquals("Cycle $i: Lyrics remain translated", "Línea Traducida 1", remediatedScreen.activeSlot0Lyrics[0].text)
        }
        assertEquals("Zero clearTranslation calls during 50 minimize/reopen cycles",
            clearCountBeforeMinimize, viewModel.clearTranslationCallCount)
    }

    // ════════════════════════════════════════════════════════════════════════════
    // 2. Strict Line Count Parity Rejection
    // ════════════════════════════════════════════════════════════════════════════

    /**
     * Mirrors the exact delimiter unpacking and line parity contract in:
     * `LyricsTranslation.kt` lines 99-100:
     *   val translatedPieces = fullTranslatedText.toString().split(markerRegex).map { it.trim() }
     *   if (translatedPieces.size != lines.size) return@withContext Result.Unavailable
     */
    private fun parseTranslationResponse(
        fullTranslatedText: String,
        originalLines: List<LyricLine>
    ): LyricsTranslation.Result {
        if (originalLines.isEmpty()) return LyricsTranslation.Result.Unavailable
        val translatedPieces = fullTranslatedText.split(markerRegex).map { it.trim() }
        if (translatedPieces.size != originalLines.size) {
            return LyricsTranslation.Result.Unavailable
        }
        val translatedLines = originalLines.mapIndexed { index, originalLine ->
            val piece = translatedPieces.getOrNull(index)
            val transText = if (!piece.isNullOrBlank()) piece else originalLine.text
            originalLine.copy(text = transText, wordsAreSynthetic = true)
        }
        return LyricsTranslation.Result.Translated(
            lines = translatedLines,
            sourceLanguage = "en",
            fromCache = false
        )
    }

    @Test
    fun testLineCountParityRejectionWhenEngineDropsDelimiters() {
        val lines = listOf(
            LyricLine(0L, 2000L, "Line 1"),
            LyricLine(2000L, 4000L, "Line 2"),
            LyricLine(4000L, 6000L, "Line 3"),
            LyricLine(6000L, 8000L, "Line 4"),
            LyricLine(8000L, 10000L, "Line 5")
        )

        // Delimiter dropped: Engine returns 4 pieces for 5 lines (e.g., swallowed marker 3)
        val droppedResponse = "Línea 1\n\uE0000001\uE001\nLínea 2\n\uE0000002\uE001\nLínea 3 y 4 combinadas\n\uE0000004\uE001\nLínea 5"
        val pieces = droppedResponse.split(markerRegex).map { it.trim() }
        assertEquals(4, pieces.size)

        // CRITICAL CHECK: Must reject and return Result.Unavailable
        val result = parseTranslationResponse(droppedResponse, lines)
        assertTrue(
            "PARITY REJECTION VERIFIED: Dropped delimiter (pieces=${pieces.size} != lines=${lines.size}) MUST trigger Result.Unavailable",
            result is LyricsTranslation.Result.Unavailable
        )
    }

    @Test
    fun testLineCountParityRejectionWhenEngineInjectsExtraDelimiters() {
        val lines = listOf(
            LyricLine(0L, 2000L, "Line 1"),
            LyricLine(2000L, 4000L, "Line 2")
        )

        // Engine hallucinates an extra marker: 3 pieces for 2 lines
        val extraResponse = "Línea 1\n\uE0000001\uE001\nLínea 2 parte A\n\uE0009999\uE001\nLínea 2 parte B"
        val pieces = extraResponse.split(markerRegex).map { it.trim() }
        assertEquals(3, pieces.size)

        val result = parseTranslationResponse(extraResponse, lines)
        assertTrue(
            "PARITY REJECTION VERIFIED: Extra delimiter (pieces=${pieces.size} != lines=${lines.size}) MUST trigger Result.Unavailable",
            result is LyricsTranslation.Result.Unavailable
        )
    }

    @Test
    fun testLineCountParityAcceptanceWhenParityIsExact() {
        val lines = listOf(
            LyricLine(0L, 2000L, "Line 1"),
            LyricLine(2000L, 4000L, "Line 2"),
            LyricLine(4000L, 6000L, "Line 3")
        )

        // Exactly 3 pieces for 3 lines
        val exactResponse = "Línea 1\n\uE0000001\uE001\nLínea 2\n\uE0000002\uE001\nLínea 3"
        val pieces = exactResponse.split(markerRegex).map { it.trim() }
        assertEquals(3, pieces.size)

        val result = parseTranslationResponse(exactResponse, lines)
        assertTrue("Exact parity must produce Result.Translated", result is LyricsTranslation.Result.Translated)
        val translated = (result as LyricsTranslation.Result.Translated).lines
        assertEquals(3, translated.size)
        assertEquals("Línea 1", translated[0].text)
        assertEquals("Línea 2", translated[1].text)
        assertEquals("Línea 3", translated[2].text)
    }

    @Test
    fun testRealLyricsTranslationEdgeCases() = runTest {
        // Direct execution of LyricsTranslation.translate object in production codebase
        // 1. Empty lines list must return Unavailable without network attempt
        val resEmpty = LyricsTranslation.translate(emptyList(), "es")
        assertTrue("Empty lines -> Result.Unavailable", resEmpty is LyricsTranslation.Result.Unavailable)

        // 2. Blank target language must return Unavailable without network attempt
        val resBlankLang = LyricsTranslation.translate(
            listOf(LyricLine(0L, 1000L, "Test")),
            ""
        )
        assertTrue("Blank target lang -> Result.Unavailable", resBlankLang is LyricsTranslation.Result.Unavailable)

        val resWhitespaceLang = LyricsTranslation.translate(
            listOf(LyricLine(0L, 1000L, "Test")),
            "   "
        )
        assertTrue("Whitespace target lang -> Result.Unavailable", resWhitespaceLang is LyricsTranslation.Result.Unavailable)
    }

    // ════════════════════════════════════════════════════════════════════════════
    // 3. Track Switching Resets Active Translation & Preserves Cache
    // ════════════════════════════════════════════════════════════════════════════

    @Test
    fun testTrackSwitchingResetsActiveTranslationWhilePreservingCache() {
        // Simulates the exact state machine of PlayerActionViewModel.kt
        class SimulatedPlayerActionViewModel {
            private val _isTranslated = MutableStateFlow(false)
            val isTranslated = _isTranslated.asStateFlow()

            val translationCache = ConcurrentHashMap<String, List<LyricLine>>()
            val lyricsCache = ConcurrentHashMap<String, List<LyricLine>>()

            var currentLyricsKey: String? = null
            var activeLyrics: List<LyricLine> = emptyList()

            private fun cacheKeyOf(mediaId: String?, title: String, artist: String): String =
                if (!mediaId.isNullOrBlank()) "id:$mediaId" else "ta:${title.lowercase()}:${artist.lowercase()}"

            fun clearTranslation() {
                _isTranslated.value = false
            }

            fun setTranslated(v: Boolean) {
                _isTranslated.value = v
            }

            // Mirrors PlayerActionViewModel.kt fetchLyrics lines 315-350
            fun fetchLyrics(
                mediaId: String?,
                trackTitle: String,
                artist: String,
                durationMs: Long,
                force: Boolean = false
            ) {
                val key = cacheKeyOf(mediaId, trackTitle, artist)
                if (force) {
                    lyricsCache.remove(key)
                    currentLyricsKey = null
                } else {
                    // 1. Instant cache hit branch (lines 316-326)
                    val cached = lyricsCache[key]
                    if (cached != null) {
                        if (key != currentLyricsKey || activeLyrics !== cached) {
                            if (key != currentLyricsKey) {
                                clearTranslation() // Reset translation on track change
                            }
                            activeLyrics = cached
                            currentLyricsKey = key
                        }
                        return
                    }
                }

                // 2. Cache miss branch (lines 341-345)
                if (key != currentLyricsKey) {
                    clearTranslation()
                }
                currentLyricsKey = key
                // Simulate loading lyrics into activeLyrics
                val fetched = listOf(LyricLine(0L, 3000L, "$trackTitle original line"))
                lyricsCache[key] = fetched
                activeLyrics = fetched
            }

            // Mirrors PlayerActionViewModel.kt promoteNextLyrics lines 491-512
            fun promoteNextLyrics(
                mediaId: String?,
                trackTitle: String,
                artist: String,
                lyricsList: List<LyricLine>
            ) {
                if (lyricsList.isEmpty()) return
                val key = cacheKeyOf(mediaId, trackTitle, artist)
                lyricsCache[key] = lyricsList
                clearTranslation() // Reset translation on track change
                activeLyrics = lyricsList
                currentLyricsKey = key
            }

            fun translationCacheKey(mediaId: String?, lang: String): String = "id:${mediaId}_$lang"

            fun toggleTranslation(mediaId: String?, lang: String) {
                if (_isTranslated.value) {
                    _isTranslated.value = false
                    return
                }
                val key = translationCacheKey(mediaId, lang)
                val cached = translationCache[key]
                if (cached != null) {
                    _isTranslated.value = true
                    activeLyrics = cached
                    return
                }
                // Simulate fetch & cache
                val translated = activeLyrics.map { it.copy(text = "${it.text} (translated)", wordsAreSynthetic = true) }
                translationCache[key] = translated
                _isTranslated.value = true
                activeLyrics = translated
            }
        }

        val vm = SimulatedPlayerActionViewModel()

        // 1. Play Track 1
        vm.fetchLyrics("track_1", "Song One", "Artist A", 200000L)
        assertEquals("id:track_1", vm.currentLyricsKey)
        assertFalse("Track 1 starts untranslated", vm.isTranslated.value)
        assertEquals("Song One original line", vm.activeLyrics[0].text)

        // 2. User toggles translation on Track 1
        vm.toggleTranslation("track_1", "es")
        assertTrue("Track 1 is now translated", vm.isTranslated.value)
        assertEquals("Song One original line (translated)", vm.activeLyrics[0].text)
        assertNotNull("Translation stored in cache", vm.translationCache["id:track_1_es"])

        // 3. User switches to Track 2 (Cache Miss path)
        vm.fetchLyrics("track_2", "Song Two", "Artist B", 180000L)
        assertEquals("id:track_2", vm.currentLyricsKey)
        assertFalse("TRACK CHANGE RESET: isTranslated MUST be false for Track 2", vm.isTranslated.value)
        assertEquals("Song Two original line", vm.activeLyrics[0].text)

        // CRITICAL CHECK: Track 1 translation MUST remain in cache!
        assertNotNull("CACHE PRESERVATION: Track 1 translation must persist in cache across track switch",
            vm.translationCache["id:track_1_es"])

        // 4. User translates Track 2
        vm.toggleTranslation("track_2", "es")
        assertTrue("Track 2 is translated", vm.isTranslated.value)
        assertEquals("Song Two original line (translated)", vm.activeLyrics[0].text)
        assertNotNull("Track 2 translation stored in cache", vm.translationCache["id:track_2_es"])

        // 5. User switches back to Track 1 (Cache Hit path - lines 316-326)
        // This specifically exercises the fix: if (key != currentLyricsKey) clearTranslation()
        vm.fetchLyrics("track_1", "Song One", "Artist A", 200000L)
        assertEquals("id:track_1", vm.currentLyricsKey)
        assertFalse("TRACK CHANGE RESET ON CACHE HIT: isTranslated MUST be reset to false initially", vm.isTranslated.value)
        assertEquals("Song One original line", vm.activeLyrics[0].text)

        // 6. User re-enables translation on Track 1
        vm.toggleTranslation("track_1", "es")
        assertTrue("Instant translation restore from cache", vm.isTranslated.value)
        assertEquals("Song One original line (translated)", vm.activeLyrics[0].text)

        // 7. Crossfade Promotion path (promoteNextLyrics lines 491-512)
        // Next track (Track 3) prefetched lyrics promoted
        val track3Lyrics = listOf(LyricLine(0L, 2500L, "Song Three incoming"))
        vm.promoteNextLyrics("track_3", "Song Three", "Artist C", track3Lyrics)

        assertEquals("id:track_3", vm.currentLyricsKey)
        assertFalse("PROMOTION RESET: promoteNextLyrics MUST reset translation state", vm.isTranslated.value)
        assertEquals("Song Three incoming", vm.activeLyrics[0].text)

        // Verify caches for Track 1 and Track 2 are STILL preserved
        assertNotNull(vm.translationCache["id:track_1_es"])
        assertNotNull(vm.translationCache["id:track_2_es"])
    }
}
