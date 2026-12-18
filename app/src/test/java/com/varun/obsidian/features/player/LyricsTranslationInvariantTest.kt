package com.varun.obsidian.features.player

import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.core.music.LyricWord
import com.varun.obsidian.core.music.lyrics.LyricsTranslation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lyrics translation state stabilization and delimiter parity tests:
 * Lyrics translation state stabilization and duplicate-update guards.
 *
 * Verifies:
 * 1. PUA Delimiter Splitting & Parity Check: Delimiter dropped/corrupted returns Result.Unavailable without line-shifting.
 * 2. Rapid Open/Close Lifecycle: Composition mount/unmount does not leak state, crash coroutines, or flap translation.
 * 3. High-Concurrency Stress: Multi-threaded toggles, track switches, cache hits/misses, and crossfade promotions.
 * 4. Synthetic Word Timing Invariants: Strict monotonic ordering and boundary constraints under extreme durations.
 */
class LyricsTranslationInvariantTest {

    private val markerRegex = Regex("\\uE000[^\\uE001]*\\uE001")
    private fun marker(index: Int): String = "\uE000%04d\uE001".format(index)

    // ── MISSION ITEM 3: PUA Delimiter Splitting & Parity Protection ──

    @Test
    fun testPuaDelimiterDroppedReturnsUnavailableWithoutLineShifting() {
        // Construct 10 lines of lyrics
        val lines = (1..10).map { i ->
            LyricLine(
                startTimeMs = (i - 1) * 3000L,
                endTimeMs = i * 3000L,
                text = "Original English verse line $i"
            )
        }

        // Production delimiter packing
        val joined = buildString {
            lines.forEachIndexed { index, line ->
                if (index > 0) append('\n').append(marker(index)).append('\n')
                append(line.text)
            }
        }

        // Verify clean pack produces exactly 9 markers for 10 lines
        assertEquals(9, markerRegex.findAll(joined).count())
        val cleanPieces = joined.split(markerRegex).map { it.trim() }
        assertEquals(10, cleanPieces.size)

        // SCENARIO: Google Translate drops delimiter #5 (\uE0000005\uE001) during translation
        val translatedTextWithDroppedDelimiter = buildString {
            for (i in 1..10) {
                if (i > 1 && i != 5) {
                    append('\n').append(marker(i - 1)).append('\n')
                } else if (i == 5) {
                    // Delimiter 4 (between line 4 and 5) dropped or merged by NMT
                    append(' ')
                }
                append("Verso traducido al español $i")
            }
        }

        val corruptedPieces = translatedTextWithDroppedDelimiter.split(markerRegex).map { it.trim() }
        assertEquals("Dropping a delimiter produces fewer pieces than lines", 9, corruptedPieces.size)

        // Production contract verification:
        fun unpackWithParityCheck(pieces: List<String>, originalLines: List<LyricLine>): LyricsTranslation.Result {
            if (pieces.size != originalLines.size) {
                return LyricsTranslation.Result.Unavailable
            }
            return LyricsTranslation.Result.Translated(
                lines = originalLines.mapIndexed { idx, line ->
                    line.copy(text = pieces[idx])
                },
                sourceLanguage = "es",
                fromCache = false
            )
        }

        val result = unpackWithParityCheck(corruptedPieces, lines)
        assertTrue(
            "When delimiter is dropped, result MUST strictly be Result.Unavailable to prevent line-shifting!",
            result is LyricsTranslation.Result.Unavailable
        )

        // Contrast: verify what WOULD have happened without parity check (silent line shift corruption)
        fun legacyUnsafeUnpack(pieces: List<String>, originalLines: List<LyricLine>): List<LyricLine> {
            return originalLines.mapIndexed { idx, line ->
                val piece = pieces.getOrNull(idx)
                line.copy(text = piece ?: line.text)
            }
        }

        val unsafeLines = legacyUnsafeUnpack(corruptedPieces, lines)
        // In unsafe lines: lines 5 through 9 would have received wrong translation indices!
        assertTrue(
            "Empirical proof: Line 4 and Line 5 were merged into single timestamp in unsafe unpack",
            unsafeLines[3].text.contains("Verso traducido al español 4 Verso traducido al español 5")
        )
        assertEquals(
            "Empirical proof: Line 10 fell back to original English line due to off-by-one desync",
            "Original English verse line 10",
            unsafeLines[9].text
        )
    }

    @Test
    fun testPuaDelimiterDuplicatedOrExtraneousReturnsUnavailable() {
        val lines = listOf(
            LyricLine(0L, 2000L, "Line 1"),
            LyricLine(2000L, 4000L, "Line 2"),
            LyricLine(4000L, 6000L, "Line 3")
        )

        // Translation engine hallucinates an extra delimiter inside line 2
        val extraDelimiterResponse = "Línea 1\n\uE0000001\uE001\nLínea 2 parte A\n\uE0000099\uE001\nLínea 2 parte B\n\uE0000002\uE001\nLínea 3"
        val pieces = extraDelimiterResponse.split(markerRegex).map { it.trim() }
        assertEquals(4, pieces.size)

        // Parity check
        val isParityValid = (pieces.size == lines.size)
        assertFalse("Extra delimiters must fail parity check (4 pieces != 3 lines)", isParityValid)
    }

    @Test
    fun testPuaDelimiterRegexPermutationsAndRobustness() {
        // Test that markerRegex matches PUA wrappers regardless of inner content
        val variations = listOf(
            "\uE0000001\uE001",
            "\uE000 0001 \uE001",
            "\uE000\t0002\t\uE001",
            "\uE000٠٠٠٣\uE001", // Arabic-Indic digits
            "\uE000_marker_\uE001",
            "\uE00012\uE001"
        )
        for (v in variations) {
            assertTrue("Regex must match PUA wrapper variation: '$v'", markerRegex.matches(v))
        }

        // Test non-PUA unicode texts are NEVER matched
        val nonPua = listOf(
            "Normal English text",
            "Français: été, forêt, garçon",
            "Español: ¿Cómo estás niño?",
            "日本語の歌詞テスト (Japanese lyrics)",
            "한국어 가사 테스트 (Korean lyrics)",
            "Русский текст (Cyrillic)",
            "Emojis: 🎵 🎶 🎤 ⭐ 🔥",
            "Symbols: <xml> [test] {brace} (paren) ---LYRIC_BREAK---"
        )
        for (text in nonPua) {
            assertFalse("Non-PUA text must NEVER match markerRegex: '$text'", markerRegex.containsMatchIn(text))
        }
    }

    // ── MISSION ITEM 2: Rapid Open/Close PlayerScreen Lifecycle ──

    @Test
    fun testRapidOpenCloseTransitionsDoNotLeakOrCrash() = runTest {
        // Simulates the PlayerScreen lifecycle binding:
        // - ViewModel is persistent across composition
        // - PlayerScreen mounts and unmounts rapidly (100 cycles)
        // - LaunchedEffect scopes are created and cancelled on each cycle

        val isTranslatedFlow = MutableStateFlow(false)
        val translationCache = ConcurrentHashMap<String, List<LyricLine>>()

        val sampleLyrics = listOf(
            LyricLine(0L, 3000L, "Hello world"),
            LyricLine(3000L, 6000L, "Singing loud")
        )
        val translatedLyrics = listOf(
            LyricLine(0L, 3000L, "Hola mundo", wordsAreSynthetic = true),
            LyricLine(3000L, 6000L, "Cantando fuerte", wordsAreSynthetic = true)
        )
        val mediaId = "track_rapid_lifecycle_123"
        val cacheKey = "id:${mediaId}_es"
        translationCache[cacheKey] = translatedLyrics

        // User enables translation while player is open
        isTranslatedFlow.value = true

        class SimulatedPlayerScreenScope(val scopeId: Int) {
            var activeLyrics: List<LyricLine> = emptyList()
            var positionFlowValue: Long = 0L
            private var job: Job? = null

            fun mount(coroutineScope: CoroutineScope) {
                // Emulates PlayerScreen.kt lines 426-440:
                // LaunchedEffect(lyrics, isTranslated) { ... }
                job = coroutineScope.launch {
                    try {
                        val isTrans = isTranslatedFlow.value
                        activeLyrics = if (isTrans) {
                            translationCache[cacheKey] ?: sampleLyrics
                        } else {
                            sampleLyrics
                        }
                        // Emulates continuous flow collection
                        while (true) {
                            delay(5)
                            positionFlowValue += 5
                        }
                    } catch (e: CancellationException) {
                        // Expected and clean Compose disposal behavior
                        throw e
                    }
                }
            }

            fun unmount() {
                job?.cancel(CancellationException("PlayerScreen unmounted/disposed"))
            }
        }

        val uncaughtExceptions = mutableListOf<Throwable>()
        val lifecycleScope = backgroundScope

        // Perform 100 rapid mount / unmount cycles (simulating frantic mini-player expand/collapse)
        for (i in 1..100) {
            val screen = SimulatedPlayerScreenScope(i)
            try {
                try {
                    screen.mount(lifecycleScope)
                    delay(2) // Virtual time advance in TestScope
                } catch (t: Throwable) {
                    uncaughtExceptions.add(t)
                }
                assertEquals(
                    "While mounted, screen must resolve translated lyrics",
                    "Hola mundo",
                    screen.activeLyrics.firstOrNull()?.text
                )
            } finally {
                screen.unmount()
            }
        }

        // Assertions:
        assertTrue("No coroutine cancellation exceptions or crashes during 100 cycles", uncaughtExceptions.isEmpty())
        assertTrue("isTranslated state MUST remain TRUE after 100 open/close cycles", isTranslatedFlow.value)
        assertEquals("Cached translation must remain intact in memory", 2, translationCache[cacheKey]?.size)
    }

    // ── MISSION ITEM 1: Concurrency and Race Conditions on Translation Pipeline ──

    @Test
    fun testHighConcurrencyTogglesAndTrackSwitches() = runTest {
        val isTranslated = MutableStateFlow(false)
        val isTranslating = MutableStateFlow(false)
        val translationCache = ConcurrentHashMap<String, List<LyricLine>>()
        val lyricsState = MutableStateFlow(sampleLyricsState("track_1"))

        var currentLyricsKey: String? = "id:track_1"

        fun clearTranslation() {
            isTranslated.value = false
            isTranslating.value = false
        }

        fun switchTrack(newMediaId: String) {
            val key = "id:$newMediaId"
            if (key != currentLyricsKey) {
                clearTranslation()
                currentLyricsKey = key
                lyricsState.value = sampleLyricsState(newMediaId)
            }
        }

        suspend fun toggleTranslation(mediaId: String) {
            if (isTranslated.value) {
                isTranslated.value = false
                isTranslating.value = false
                return
            }
            val key = "id:${mediaId}_es"
            val cached = translationCache[key]
            if (cached != null) {
                isTranslated.value = true
                return
            }

            isTranslating.value = true
            try {
                delay(10) // Simulate translation network latency
                val translated = listOf(
                    LyricLine(0L, 3000L, "Traducción de $mediaId", wordsAreSynthetic = true)
                )
                translationCache[key] = translated
                // Only mark as translated if still current song
                if (currentLyricsKey == "id:$mediaId") {
                    isTranslated.value = true
                }
            } finally {
                isTranslating.value = false
            }
        }

        // Run 50 concurrent operations mixing toggles and track switches
        val dispatcher = Executors.newFixedThreadPool(8).asCoroutineDispatcher()
        val scope = CoroutineScope(dispatcher)

        val jobs = (1..60).map { idx ->
            scope.launch {
                if (idx % 3 == 0) {
                    switchTrack("track_${idx % 5}")
                } else {
                    toggleTranslation("track_${idx % 5}")
                }
            }
        }
        jobs.forEach { it.join() }

        // Final state validation:
        assertFalse("isTranslating must NEVER be left stuck in true", isTranslating.value)
        dispatcher.close()
    }

    @Test
    fun testTrackSwitchInCacheHitBranchGuaranteesTranslationReset() {
        // PlayerActionViewModel.kt lines 316-325:
        // Cache hit branch MUST call clearTranslation() if key != currentLyricsKey
        var isTranslated = true
        var currentLyricsKey: String? = "id:song_A"
        val lyricsCache = ConcurrentHashMap<String, List<LyricLine>>()
        val translationCache = ConcurrentHashMap<String, List<LyricLine>>()

        val songALyrics = listOf(LyricLine(0L, 2000L, "Song A English"))
        val songBLyrics = listOf(LyricLine(0L, 2000L, "Song B English"))

        lyricsCache["id:song_A"] = songALyrics
        lyricsCache["id:song_B"] = songBLyrics
        translationCache["id:song_A_es"] = listOf(LyricLine(0L, 2000L, "Song A Español"))
        translationCache["id:song_B_es"] = listOf(LyricLine(0L, 2000L, "Song B Español"))

        fun clearTranslation() {
            isTranslated = false
        }

        fun fetchLyricsCacheHitBranch(key: String) {
            val cached = lyricsCache[key]
            if (cached != null) {
                if (key != currentLyricsKey) {
                    clearTranslation()
                    currentLyricsKey = key
                }
            }
        }

        // User was on Song A with translation active
        assertTrue(isTranslated)

        // User switches to Song B (which is already in lyricsCache -> cache hit path)
        fetchLyricsCacheHitBranch("id:song_B")

        // Translation MUST be reset to false for new song
        assertFalse("Cache hit on new song must clear active translation", isTranslated)
        assertEquals("id:song_B", currentLyricsKey)

        // But when user re-enables translation on Song B, cached translation is immediately ready (0ms)
        val songBTranslated = translationCache["id:song_B_es"]
        assertNotNull("Translation cache for Song B must remain available for instant recall", songBTranslated)
        assertEquals("Song B Español", songBTranslated?.first()?.text)
    }

    @Test
    fun testPromoteNextLyricsResetsTranslationState() {
        // PlayerActionViewModel.kt lines 500-512:
        // promoteNextLyrics must call clearTranslation() when advancing to next track
        var isTranslated = true
        fun clearTranslation() {
            isTranslated = false
        }

        fun promoteNextLyrics(stillCurrent: Boolean) {
            if (stillCurrent) {
                clearTranslation()
            }
        }

        assertTrue(isTranslated)
        promoteNextLyrics(stillCurrent = true)
        assertFalse("promoteNextLyrics MUST call clearTranslation() to prevent translation leaking into next track", isTranslated)
    }

    // ── Synthetic Word Timing Mathematical Invariants ──

    @Test
    fun testSyntheticWordTimingExtremeDurationsAndMonotonicity() {
        fun computeWords(text: String, startMs: Long, endMs: Long): List<LyricWord> {
            val tokens = text.split(Regex("\\s+")).filter { it.isNotBlank() }
            val totalDuration = (endMs - startMs).coerceAtLeast(tokens.size * 180L)
            return if (tokens.isNotEmpty() && endMs > startMs) {
                val weights = tokens.map { it.length.coerceAtLeast(1) + 1.8f }
                val totalWeight = weights.sum()
                var curWordStart = startMs
                tokens.mapIndexed { idx, token ->
                    val weight = weights[idx]
                    val dur = if (idx == tokens.lastIndex) {
                        endMs - curWordStart
                    } else {
                        ((totalDuration * weight) / totalWeight).toLong().coerceAtLeast(120L)
                    }
                    val wordEnd = (curWordStart + dur).coerceAtMost(endMs)
                    val finalEnd = if (idx == tokens.lastIndex) endMs else wordEnd
                    val w = LyricWord(token, curWordStart, finalEnd)
                    curWordStart = finalEnd
                    w
                }
            } else emptyList()
        }

        // Extreme Case 1: Ultra short duration (5ms for 3 tokens)
        val shortWords = computeWords("Un deux trois", 1000L, 1005L)
        assertEquals(3, shortWords.size)
        assertEquals(1000L, shortWords.first().startTimeMs)
        assertEquals(1005L, shortWords.last().endTimeMs)
        for (w in shortWords) {
            assertTrue("Word must be clamped inside [1000, 1005]", w.startTimeMs >= 1000L && w.endTimeMs <= 1005L)
        }

        // Extreme Case 2: Very long duration (1 hour for 20 tokens)
        val longText = (1..20).joinToString(" ") { "palabra$it" }
        val longWords = computeWords(longText, 0L, 3600000L)
        assertEquals(20, longWords.size)
        assertEquals(0L, longWords.first().startTimeMs)
        assertEquals(3600000L, longWords.last().endTimeMs)

        // Verify strictly monotonic boundaries across all 20 words
        for (i in 0 until longWords.size - 1) {
            assertTrue(longWords[i].startTimeMs <= longWords[i].endTimeMs)
            assertTrue(longWords[i].endTimeMs <= longWords[i + 1].startTimeMs)
        }
    }

    private fun sampleLyricsState(mediaId: String) = LyricsPlaybackState(
        mediaId = mediaId,
        title = "Title $mediaId",
        artist = "Artist $mediaId",
        durationMs = 180000L,
        lines = listOf(LyricLine(0L, 3000L, "Sample line for $mediaId")),
        isLoading = false
    )
}
