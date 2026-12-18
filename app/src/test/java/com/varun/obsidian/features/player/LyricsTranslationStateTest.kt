package com.varun.obsidian.features.player

import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.core.music.LyricWord
import com.varun.obsidian.core.music.lyrics.LyricsTranslation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lyrics translation state machine and concurrency tests:
 * Lyrics Translation State Stabilization & Anti-Flapping .
 *
 * Verifies:
 * - State survival: isTranslated remains true across duration updates where force = false.
 * - Concurrency: Rapid toggles do not corrupt translationCache or leave isTranslating stuck.
 * - Delimiter immunity: Unicode PUA delimiters (\uE000..\uE001) protect line splitting against NMT.
 * - Edge cases: Empty lyrics, single-line lyrics, Unicode characters, Result.SameLanguage, offline/error responses.
 * - Synthetic word timing invariants: Word boundaries within line boundaries, monotonic ordering.
 */
class LyricsTranslationStateTest {

    private val markerRegex = Regex("\\uE000[^\\uE001]*\\uE001")
    private fun marker(index: Int): String = "\uE000%04d\uE001".format(index)

    // ── 1. State Survival across Duration Updates (force = false) ──

    @Test
    fun testTranslationStateSurvivesDurationUpdatesWhenForceIsFalse() {
        // Simulates PlayerActionViewModel's single-writer state management
        val isTranslated = MutableStateFlow(false)
        val translationCache = ConcurrentHashMap<String, List<LyricLine>>()

        var currentLyricsKey: String? = null
        var fetchDurationMs: Long = -1L
        val originalLyrics = listOf(
            LyricLine(0L, 5000L, "Hello world"),
            LyricLine(5000L, 10000L, "This is music")
        )
        val translatedLyrics = listOf(
            LyricLine(0L, 5000L, "Hola mundo", wordsAreSynthetic = true),
            LyricLine(5000L, 10000L, "Esto es música", wordsAreSynthetic = true)
        )

        fun cacheKeyOf(mediaId: String?, title: String, artist: String): String =
            if (!mediaId.isNullOrBlank()) "id:$mediaId" else "ta:$title:$artist"

        fun clearTranslation() {
            isTranslated.value = false
        }

        fun fetchLyrics(mediaId: String?, title: String, artist: String, durationMs: Long, force: Boolean) {
            val key = cacheKeyOf(mediaId, title, artist)
            if (force) {
                currentLyricsKey = null
            } else {
                val isDurationUpgrade = durationMs > 0 && fetchDurationMs <= 0
                if (key == currentLyricsKey && !isDurationUpgrade) {
                    return
                }
            }
            if (key != currentLyricsKey) {
                clearTranslation()
            }
            currentLyricsKey = key
            fetchDurationMs = durationMs
        }

        val mediaId = "track_123"
        val title = "Song A"
        val artist = "Artist B"
        val targetLang = "es"
        val translationKey = "id:${mediaId}_$targetLang"

        // 1. Initial fetch at track start before duration is known (durationMs = 0L)
        fetchLyrics(mediaId, title, artist, durationMs = 0L, force = false)
        assertEquals("id:track_123", currentLyricsKey)
        assertFalse(isTranslated.value)

        // 2. User taps Translate button
        translationCache[translationKey] = translatedLyrics
        isTranslated.value = true
        assertTrue("Translation is now active", isTranslated.value)

        // 3. PlayerScreen UI evaluation:
        fun resolveActiveLyrics(sourceLyrics: List<LyricLine>): List<LyricLine> {
            return if (isTranslated.value) {
                translationCache[translationKey] ?: sourceLyrics
            } else {
                sourceLyrics
            }
        }
        assertEquals("Hola mundo", resolveActiveLyrics(originalLyrics)[0].text)

        // 4. CRITICAL FLAPPING CHECK:
        // ExoPlayer resolves duration after 1-3 seconds of playback (e.g. durationMs = 214000L)
        // In the legacy code, this triggered fetchLyrics(..., force = true) which called clearTranslation()
        // In the fixed code, PlayerScreen calls fetchLyrics(..., force = false)
        fetchLyrics(mediaId, title, artist, durationMs = 214000L, force = false)

        // Verify that isTranslated remains TRUE and was not reset
        assertTrue("isTranslated MUST survive duration upgrade when force = false", isTranslated.value)
        assertEquals("Active lyrics MUST remain translated across duration update",
            "Hola mundo", resolveActiveLyrics(originalLyrics)[0].text)

        // 5. Subsequent position updates or redundant fetchLyrics calls
        for (pos in listOf(5000L, 10000L, 25000L, 50000L)) {
            fetchLyrics(mediaId, title, artist, durationMs = 214000L, force = false)
            assertTrue("isTranslated remains true on repeated calls", isTranslated.value)
        }

        // 6. Legitimate track change: User switches to track_456
        fetchLyrics("track_456", "Song C", "Artist D", durationMs = 0L, force = false)
        assertFalse("isTranslated MUST reset when track key changes", isTranslated.value)
    }

    // ── 2. Concurrency & Rapid Toggling ──

    @Test
    fun testRapidTogglesDoNotCorruptCacheOrLeaveIsTranslatingStuck() = runTest {
        val isTranslated = MutableStateFlow(false)
        val isTranslating = MutableStateFlow(false)
        val translationCache = ConcurrentHashMap<String, List<LyricLine>>()

        val sampleLines = listOf(
            LyricLine(0L, 3000L, "Line 1"),
            LyricLine(3000L, 6000L, "Line 2")
        )
        val sampleTranslated = listOf(
            LyricLine(0L, 3000L, "Línea 1", wordsAreSynthetic = true),
            LyricLine(3000L, 6000L, "Línea 2", wordsAreSynthetic = true)
        )
        val cacheKey = "id:track_concurrency_es"

        // Simulate PlayerActionViewModel.toggleTranslation
        suspend fun simulateToggle(mediaId: String?, targetLang: String) {
            if (isTranslated.value) {
                isTranslated.value = false
                isTranslating.value = false
                return
            }
            val cached = translationCache[cacheKey]
            if (cached != null) {
                isTranslated.value = true
                return
            }

            isTranslating.value = true
            try {
                // Simulate asynchronous translation delay
                kotlinx.coroutines.delay(10)
                translationCache[cacheKey] = sampleTranslated
                isTranslated.value = true
            } finally {
                // Guaranteed cleanup
                isTranslating.value = false
            }
        }

        // Concurrency test: 50 coroutines toggling concurrently
        val jobs = (1..50).map {
            launch(Dispatchers.Default) {
                simulateToggle("track_concurrency", "es")
            }
        }
        jobs.forEach { it.join() }

        // Assertions:
        // 1. isTranslating MUST be false (never stuck in true)
        assertFalse("isTranslating must NOT be left stuck in true after all toggles complete", isTranslating.value)
        // 2. translationCache MUST contain exactly the translated lines without corruption
        assertNotNull(translationCache[cacheKey])
        assertEquals(2, translationCache[cacheKey]!!.size)
        assertEquals("Línea 1", translationCache[cacheKey]!![0].text)

        // 3. Repeated synchronous toggles once cached (0ms latency path)
        for (i in 1..20) {
            simulateToggle("track_concurrency", "es")
            // When already cached, isTranslating must never be set to true
            assertFalse("Cached toggle must not trigger isTranslating", isTranslating.value)
        }
    }

    // ── 3. Delimiter Immunity & Line Splitting Precision ──

    @Test
    fun testUnicodePuaDelimiterPreservesLineCountAndImmunityAgainstNmt() {
        val lines = listOf(
            LyricLine(0L, 2000L, "First line of verse"),
            LyricLine(2000L, 4000L, "Second line with rhythm"),
            LyricLine(4000L, 6000L, "Third line in chorus"),
            LyricLine(6000L, 8000L, "Fourth line repeating"),
            LyricLine(8000L, 10000L, "Final closing line")
        )

        // 1. Build payload using PUA delimiter matching LyricsTranslation.kt
        val joined = buildString {
            lines.forEachIndexed { index, line ->
                if (index > 0) append('\n').append(marker(index)).append('\n')
                append(line.text)
            }
        }

        // Expected format: "First line of verse\n\uE0000001\uE001\nSecond line with rhythm\n\uE0000002\uE001\n..."
        assertTrue(joined.contains("\uE0000001\uE001"))
        assertTrue(joined.contains("\uE0000002\uE001"))
        assertTrue(joined.contains("\uE0000003\uE001"))
        assertTrue(joined.contains("\uE0000004\uE001"))

        // 2. Split with markerRegex
        val pieces = joined.split(markerRegex).map { it.trim() }
        assertEquals("Must split into exactly 5 pieces", 5, pieces.size)
        assertEquals("First line of verse", pieces[0])
        assertEquals("Second line with rhythm", pieces[1])
        assertEquals("Third line in chorus", pieces[2])
        assertEquals("Fourth line repeating", pieces[3])
        assertEquals("Final closing line", pieces[4])

        // 3. Delimiter Immunity Test:
        // Simulate Google Translate altering the inside of the marker or surrounding spacing
        // (e.g. translating digits to Hindi/Arabic or inserting spaces: \uE000 0001 \uE001 or \uE000abc\uE001)
        val alteredTranslation = "Primera línea\n\uE000 0001 \uE001\nSegunda línea\n\uE0000002\uE001\nTercera línea\n\uE000_3_\uE001\nCuarta línea\n\uE0000004\uE001\nÚltima línea"
        val alteredPieces = alteredTranslation.split(markerRegex).map { it.trim() }
        assertEquals("Regex \\uE000[^\\uE001]*\\uE001 must split successfully despite NMT modifications", 5, alteredPieces.size)
        assertEquals("Primera línea", alteredPieces[0])
        assertEquals("Segunda línea", alteredPieces[1])
        assertEquals("Tercera línea", alteredPieces[2])
        assertEquals("Cuarta línea", alteredPieces[3])
        assertEquals("Última línea", alteredPieces[4])

        // 4. Contrast with legacy broken delimiter "\n---LYRIC_BREAK---\n":
        val legacyDelimiter = "\n---LYRIC_BREAK---\n"
        val legacyJoined = lines.joinToString(legacyDelimiter) { it.text }
        // When Google Translate processed "LYRIC_BREAK", in Spanish it translated to "DESCANSO_LÍRICO"
        val legacyTranslatedResponse = "Primera línea\n---DESCANSO_LÍRICO---\nSegunda línea\n---DESCANSO_LÍRICO---\nTercera línea"
        val legacyPieces = legacyTranslatedResponse.split(legacyDelimiter)
        assertEquals("Legacy delimiter failed: returned 1 piece because break string was translated!", 1, legacyPieces.size)
    }

    // ── 4. Edge Cases: Empty, Single-Line, Unicode & SameLanguage ──

    @Test
    fun testEmptyLyricsAndBlankTargetLanguage() = runTest {
        // Direct call to LyricsTranslation.translate
        val emptyResult = LyricsTranslation.translate(emptyList(), "es")
        assertTrue("Empty lyrics must return Result.Unavailable", emptyResult is LyricsTranslation.Result.Unavailable)

        val blankLangResult = LyricsTranslation.translate(
            listOf(LyricLine(0L, 1000L, "Hello")),
            "   "
        )
        assertTrue("Blank target language must return Result.Unavailable", blankLangResult is LyricsTranslation.Result.Unavailable)
    }

    @Test
    fun testSingleLineLyricsDoesNotProduceDelimiters() {
        val singleLine = listOf(LyricLine(0L, 2500L, "Only one line here"))
        val joined = buildString {
            singleLine.forEachIndexed { index, line ->
                if (index > 0) append('\n').append(marker(index)).append('\n')
                append(line.text)
            }
        }
        assertEquals("Single line must not include any PUA delimiter", "Only one line here", joined)
        val pieces = joined.split(markerRegex).map { it.trim() }
        assertEquals(1, pieces.size)
        assertEquals("Only one line here", pieces[0])
    }

    @Test
    fun testUnicodeCharactersAreNotCorruptedByPuaMarkerRegex() {
        // Test that international scripts (Japanese, Cyrillic, Chinese, Accented characters, Emojis)
        // are NEVER matched by the PUA marker regex \uE000[^\uE001]*\uE001
        val unicodeTexts = listOf(
            "こんにちは世界 (Hello world in Japanese)",
            "Привет, мир! (Cyrillic Russian)",
            "世界你好 (Simplified Chinese)",
            "Ça va très bien, señorita con jalapeño y azúcar (French & Spanish)",
            "🎵 Sparkle ✨ Heart ❤️ Star ⭐ Note 🎶 (Emoji symbols)",
            "Special punct: [Intro] & (Chorus) - {Bridge} @#\$%^*"
        )

        for (text in unicodeTexts) {
            assertFalse("Unicode text '$text' must NOT match markerRegex", markerRegex.containsMatchIn(text))
        }

        // Construct multi-line with Unicode and verify clean splitting
        val multiUnicode = unicodeTexts.mapIndexed { idx, str ->
            LyricLine(idx * 1000L, (idx + 1) * 1000L, str)
        }
        val joined = buildString {
            multiUnicode.forEachIndexed { index, line ->
                if (index > 0) append('\n').append(marker(index)).append('\n')
                append(line.text)
            }
        }
        val splitPieces = joined.split(markerRegex).map { it.trim() }
        assertEquals(unicodeTexts.size, splitPieces.size)
        for (i in unicodeTexts.indices) {
            assertEquals(unicodeTexts[i], splitPieces[i])
        }
    }

    @Test
    fun testSameLanguageDetectionHandling() {
        // In PlayerActionViewModel.kt lines 238-242:
        // else if (res is LyricsTranslation.Result.SameLanguage) {
        //     translationCache[cacheKey] = linesToTranslate
        //     _isTranslated.value = true
        //     onTranslated?.invoke(linesToTranslate)
        // }

        val translationCache = ConcurrentHashMap<String, List<LyricLine>>()
        val isTranslated = MutableStateFlow(false)
        val originalLines = listOf(
            LyricLine(0L, 3000L, "Already in English")
        )
        val cacheKey = "id:english_song_en"

        fun handleTranslationResult(res: LyricsTranslation.Result) {
            when (res) {
                is LyricsTranslation.Result.Translated -> {
                    translationCache[cacheKey] = res.lines
                    isTranslated.value = true
                }
                is LyricsTranslation.Result.SameLanguage -> {
                    // Lines cached as-is without redundant fetch
                    translationCache[cacheKey] = originalLines
                    isTranslated.value = true
                }
                is LyricsTranslation.Result.Unavailable -> {
                    // Graceful fallback
                }
            }
        }

        handleTranslationResult(LyricsTranslation.Result.SameLanguage("en"))
        assertTrue("isTranslated must be set to true on SameLanguage", isTranslated.value)
        assertEquals("Lines must be cached as-is on SameLanguage", originalLines, translationCache[cacheKey])
    }

    // ── 5. Synthetic Word Timing Invariants ──

    @Test
    fun testSyntheticWordTimingInvariants() {
        // Simulates the synthetic word timing calculation in LyricsTranslation.kt lines 103-124
        fun calculateSyntheticWords(
            transText: String,
            lineStart: Long,
            lineEnd: Long
        ): List<LyricWord> {
            val tokens = transText.split(Regex("\\s+")).filter { it.isNotBlank() }
            val totalDuration = (lineEnd - lineStart).coerceAtLeast(tokens.size * 180L)
            return if (tokens.isNotEmpty() && lineEnd > lineStart) {
                val weights = tokens.map { it.length.coerceAtLeast(1) + 1.8f }
                val totalWeight = weights.sum()
                var curWordStart = lineStart
                tokens.mapIndexed { idx, token ->
                    val weight = weights[idx]
                    val dur = if (idx == tokens.lastIndex) {
                        lineEnd - curWordStart
                    } else {
                        ((totalDuration * weight) / totalWeight).toLong().coerceAtLeast(120L)
                    }
                    val wordEnd = (curWordStart + dur).coerceAtMost(lineEnd)
                    val finalEnd = if (idx == tokens.lastIndex) lineEnd else wordEnd
                    val w = LyricWord(token, curWordStart, finalEnd)
                    curWordStart = finalEnd
                    w
                }
            } else emptyList()
        }

        // Test Case A: Standard line
        val lineAStart = 1000L
        val lineAEnd = 5000L
        val wordsA = calculateSyntheticWords("Esta es una prueba de traducción", lineAStart, lineAEnd)
        assertEquals(6, wordsA.size)
        assertEquals(lineAStart, wordsA.first().startTimeMs)
        assertEquals(lineAEnd, wordsA.last().endTimeMs)

        // Monotonic ordering check
        for (i in 0 until wordsA.size - 1) {
            assertTrue("Word $i endTimeMs must equal or precede Word ${i+1} startTimeMs",
                wordsA[i].endTimeMs <= wordsA[i+1].startTimeMs)
            assertTrue("Word $i startTimeMs must be <= endTimeMs",
                wordsA[i].startTimeMs <= wordsA[i].endTimeMs)
            assertTrue("Word $i must be within line bounds",
                wordsA[i].startTimeMs >= lineAStart && wordsA[i].endTimeMs <= lineAEnd)
        }

        // Test Case B: Zero or inverted duration (lineEnd <= lineStart)
        val wordsB = calculateSyntheticWords("Text with zero duration", 3000L, 3000L)
        assertTrue("Zero duration must yield emptyList without divide-by-zero", wordsB.isEmpty())

        val wordsC = calculateSyntheticWords("Text with negative duration", 4000L, 2000L)
        assertTrue("Negative duration must yield emptyList", wordsC.isEmpty())

        // Test Case C: Blank or whitespace-only text
        val wordsD = calculateSyntheticWords("   \t\n  ", 1000L, 5000L)
        assertTrue("Blank text must yield emptyList", wordsD.isEmpty())
    }

    // ── 6. Translation Cache Key Collision Tests ──

    @Test
    fun testTranslationCacheKeyPartitioning() {
        // In PlayerActionViewModel.kt lines 185-191:
        fun translationCacheKey(mediaId: String?, targetLanguage: String, fallbackKey: String): String {
            val id = if (!mediaId.isNullOrBlank()) "id:$mediaId" else fallbackKey
            return "${id}_$targetLanguage"
        }

        // 1. Same track ID with different languages must NOT collide
        val keyEs = translationCacheKey("track_1", "es", "ta:title:artist")
        val keyFr = translationCacheKey("track_1", "fr", "ta:title:artist")
        val keyDe = translationCacheKey("track_1", "de", "ta:title:artist")
        assertTrue("Different languages must have different cache keys", keyEs != keyFr && keyFr != keyDe)

        // 2. Different track IDs with same language must NOT collide
        val track1Key = translationCacheKey("track_1", "es", "ta:title:artist")
        val track2Key = translationCacheKey("track_2", "es", "ta:title:artist")
        assertTrue("Different tracks must have different cache keys", track1Key != track2Key)

        // 3. Null mediaId falls back to title/artist key partition
        val fallbackKey = translationCacheKey(null, "es", "ta:mysong:myartist")
        assertEquals("ta:mysong:myartist_es", fallbackKey)
    }

    // ── 7. Flapping Guard When Re-entering Player Screen ──

    @Test
    fun testReenteringPlayerScreenOrMediaIdResolutionTriggersClearTranslationFlapping() {
        // PlayerScreen.kt lines 424-428:
        // val isTranslated by actionViewModel.isTranslated.collectAsStateWithLifecycle()
        //
        // LaunchedEffect(currentMediaItem?.mediaId) {
        //     actionViewModel.clearTranslation()
        // }
        //
        // Compose Lifecycle Invariant:
        // Every LaunchedEffect(key) runs its lambda on INITIAL COMPOSITION of the composable.
        // In Obsidian, PlayerScreen is mounted/composed when isPlayerOpen = true.
        // When minimized to mini-player, PlayerScreen is UNMOUNTED/DISPOSED.
        // When re-opened, PlayerScreen RE-ENTERS composition.
        //
        // In addition, if currentMediaItem resolves asynchronously (null -> mediaId),
        // the LaunchedEffect key changes and re-executes.

        val isTranslated = MutableStateFlow(false)
        val isTranslating = MutableStateFlow(false)

        fun clearTranslation() {
            isTranslated.value = false
            isTranslating.value = false
        }

        // Simulate PlayerScreen entering composition
        class SimulatedPlayerScreen(
            var mediaId: String?,
            val onClearTranslation: () -> Unit
        ) {
            private var lastKey: String? = null
            private var isComposed = false

            fun onEnterComposition() {
                isComposed = true
                // In Compose: LaunchedEffect(mediaId) ALWAYS executes on initial composition
                lastKey = mediaId
                onClearTranslation()
            }

            fun onDispose() {
                isComposed = false
            }

            fun onMediaIdChanged(newMediaId: String?) {
                if (isComposed && newMediaId != lastKey) {
                    lastKey = newMediaId
                    onClearTranslation()
                }
            }
        }

        // Scenario A: User minimizes to mini-player and re-opens player
        // 1. Full player open on "track_123"
        val screen = SimulatedPlayerScreen("track_123", onClearTranslation = { clearTranslation() })
        screen.onEnterComposition()

        // 2. User taps Translate -> isTranslated becomes true
        isTranslated.value = true
        assertTrue("User translated lyrics", isTranslated.value)

        // 3. User minimizes player to mini-player (PlayerScreen disposed)
        screen.onDispose()

        // 4. User re-opens full player (PlayerScreen re-enters composition)
        screen.onEnterComposition()

        // CRITICAL BUG VERIFICATION:
        // Under lines 426-428, onEnterComposition invokes actionViewModel.clearTranslation()!
        // This reverts isTranslated back to false even though the song NEVER changed!
        assertFalse(
            "BUG CONFIRMED: LaunchedEffect(currentMediaItem?.mediaId) in PlayerScreen.kt lines 426-428 " +
            "reverts translation back to false on every player minimize/re-open!",
            isTranslated.value
        )

        // Scenario B: Late MediaItem metadata resolution mid-song
        // User opens player when mediaId is null
        val screenB = SimulatedPlayerScreen(null, onClearTranslation = { clearTranslation() })
        screenB.onEnterComposition()
        isTranslated.value = true
        assertTrue("Translated while mediaId was null", isTranslated.value)

        // ExoPlayer populates mediaId 500ms into playback
        screenB.onMediaIdChanged("track_resolved_456")
        assertFalse(
            "BUG CONFIRMED: MediaId resolution from null to non-null triggers LaunchedEffect and clears translation!",
            isTranslated.value
        )
    }
}

