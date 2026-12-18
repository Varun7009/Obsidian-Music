package com.varun.obsidian.features.player

import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.core.music.LyricWord
import com.varun.obsidian.core.music.lyrics.LyricsTranslation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

/**
 * Lyrics translation delimiter integrity and stress tests:
 * Lyrics Translation State Stabilization & Delimiter Integrity .
 *
 * Evaluates:
 * 1. PUA Delimiter Packing & Regex Unpacking under simulated Google Translate perturbations.
 * 2. Strict Line Count Parity: N input lines -> strictly N output lines.
 * 3. Proportional Word/Syllable Timings Synthesis mathematical validity within [startTimeMs, endTimeMs].
 * 4. Cache retrieval hit rate under repeated toggle requests and duration resolution upgrades.
 * 5. Lifecycle and Recomposition Flapping Vulnerability in UI screen binding.
 */
class LyricsTranslationStressTest {

    // ── Helper math and regex matching production logic ──
    private val markerRegex = Regex("\\uE000[^\\uE001]*\\uE001")
    private fun marker(index: Int): String = "\uE000%04d\uE001".format(index)

    private fun packLines(lines: List<LyricLine>): String = buildString {
        lines.forEachIndexed { index, line ->
            if (index > 0) append('\n').append(marker(index)).append('\n')
            append(line.text)
        }
    }

    private fun synthesizeWords(originalLine: LyricLine, transText: String): List<LyricWord> {
        val tokens = transText.split(Regex("\\s+")).filter { it.isNotBlank() }
        val lineStart = originalLine.startTimeMs
        val lineEnd = originalLine.endTimeMs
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

    private fun unpackTranslatedText(
        fullTranslatedText: String,
        lines: List<LyricLine>
    ): List<LyricLine> {
        val translatedPieces = fullTranslatedText.split(markerRegex).map { it.trim() }
        return lines.mapIndexed { index, originalLine ->
            val piece = translatedPieces.getOrNull(index)
            val transText = if (!piece.isNullOrBlank()) piece else originalLine.text
            val words = synthesizeWords(originalLine, transText)
            originalLine.copy(
                text = transText,
                words = words,
                wordsAreSynthetic = true
            )
        }
    }

    // ════════════════════════════════════════════════════════════════════════════
    // GROUP 1: PUA Delimiter Packing & Regex Unpacking
    // ════════════════════════════════════════════════════════════════════════════

    @Test
    fun testPuaDelimiterFormatAndRegexMatching() {
        // Delimiters must be in Unicode Private Use Area (E000..E001)
        val m1 = marker(1)
        val m42 = marker(42)
        val m999 = marker(999)

        assertEquals("\uE0000001\uE001", m1)
        assertEquals("\uE0000042\uE001", m42)
        assertEquals("\uE0000999\uE001", m999)

        // Regex must match ASCII 4-digit formatting
        assertTrue(markerRegex.matches(m1))
        assertTrue(markerRegex.matches(m42))
        assertTrue(markerRegex.matches(m999))

        // Regex must also match localized numerals (Arabic, Devanagari, or spaced variants)
        // because Google Translate occasionally script-converts digits inside PUA wrappers
        assertTrue(markerRegex.matches("\uE000٠٠٠١\uE001")) // Eastern Arabic numerals
        assertTrue(markerRegex.matches("\uE000०००१\uE001")) // Devanagari numerals
        assertTrue(markerRegex.matches("\uE000 0001 \uE001")) // Extra internal whitespace
        assertTrue(markerRegex.matches("\uE000foo_bar\uE001")) // Arbitrary internal PUA content
    }

    @Test
    fun testDelimiterPreservationAcrossVaryingWhitespaceAndPunctuation() {
        val originalLines = listOf(
            LyricLine(0, 3000, "I see trees of green"),
            LyricLine(3000, 6000, "Red roses too"),
            LyricLine(6000, 9000, "I see them bloom"),
            LyricLine(9000, 12000, "For me and you")
        )

        // Packed representation
        val packed = packLines(originalLines)
        assertEquals(3, markerRegex.findAll(packed).count())

        // Simulated Response A: Standard clean response
        val simA = "Veo árboles verdes\n\uE0000001\uE001\nRosas rojas también\n\uE0000002\uE001\nLos veo florecer\n\uE0000003\uE001\nPara mí y para ti"
        val resA = unpackTranslatedText(simA, originalLines)
        assertEquals(4, resA.size)
        assertEquals("Veo árboles verdes", resA[0].text)
        assertEquals("Rosas rojas también", resA[1].text)
        assertEquals("Los veo florecer", resA[2].text)
        assertEquals("Para mí y para ti", resA[3].text)

        // Simulated Response B: Trailing sentence punctuation right before/after markers
        val simB = "Veo árboles verdes.\uE0000001\uE001\nRosas rojas también,\uE0000002\uE001\n¡Los veo florecer!\uE0000003\uE001\nPara mí y para ti."
        val resB = unpackTranslatedText(simB, originalLines)
        assertEquals(4, resB.size)
        assertEquals("Veo árboles verdes.", resB[0].text)
        assertEquals("Rosas rojas también,", resB[1].text)
        assertEquals("¡Los veo florecer!", resB[2].text)
        assertEquals("Para mí y para ti.", resB[3].text)

        // Simulated Response C: Messy newlines and spaces injected by NMT engine
        val simC = "Veo árboles verdes   \n\n\uE0000001\uE001   \n\n  Rosas rojas también \n\uE0000002\uE001 \n\n Los veo florecer \uE0000003\uE001   Para mí y para ti  "
        val resC = unpackTranslatedText(simC, originalLines)
        assertEquals(4, resC.size)
        assertEquals("Veo árboles verdes", resC[0].text)
        assertEquals("Rosas rojas también", resC[1].text)
        assertEquals("Los veo florecer", resC[2].text)
        assertEquals("Para mí y para ti", resC[3].text)
    }

    @Test
    fun testPackingWithEmptyAndBlankOriginalLines() {
        val linesWithBlanks = listOf(
            LyricLine(0, 1000, ""),
            LyricLine(1000, 3000, "Hello"),
            LyricLine(3000, 4000, "   "),
            LyricLine(4000, 6000, "World")
        )

        val packed = packLines(linesWithBlanks)
        val simResponse = "\n\uE0000001\uE001\nHola\n\uE0000002\uE001\n\n\uE0000003\uE001\nMundo"
        val result = unpackTranslatedText(simResponse, linesWithBlanks)

        assertEquals(4, result.size)
        assertEquals("", result[0].text)
        assertEquals("Hola", result[1].text)
        assertEquals("   ", result[2].text) // Blank piece falls back to original line text
        assertEquals("Mundo", result[3].text)
    }

    // ════════════════════════════════════════════════════════════════════════════
    // GROUP 2: Line Count Parity
    // ════════════════════════════════════════════════════════════════════════════

    @Test
    fun testStrictLineCountParityUnderAllConditions() {
        // N = 1
        val singleLine = listOf(LyricLine(0, 2000, "Solo line"))
        val singleResult = unpackTranslatedText("Línea solitaria", singleLine)
        assertEquals(1, singleResult.size)
        assertEquals("Línea solitaria", singleResult[0].text)

        // N = 20
        val multiLines = (1..20).map { i -> LyricLine((i * 1000).toLong(), ((i + 1) * 1000).toLong(), "Line $i") }
        val simMulti = (1..20).joinToString("\n\uE0009999\uE001\n") { "Línea $it" }
        val multiResult = unpackTranslatedText(simMulti, multiLines)
        assertEquals(20, multiResult.size)
        multiResult.forEachIndexed { idx, line ->
            assertEquals("Línea ${idx + 1}", line.text)
        }

        // Scenario: Translation engine drops some delimiters (e.g., only 12 pieces returned for 20 lines)
        val truncatedSim = (1..12).joinToString("\n\uE0000001\uE001\n") { "Traducida $it" }
        val truncatedResult = unpackTranslatedText(truncatedSim, multiLines)
        assertEquals(20, truncatedResult.size) // MUST strictly remain 20!
        for (i in 0 until 12) {
            assertEquals("Traducida ${i + 1}", truncatedResult[i].text)
        }
        for (i in 12 until 20) {
            // Missing pieces must safely fall back to original text without crashing
            assertEquals("Line ${i + 1}", truncatedResult[i].text)
        }

        // Scenario: Translation engine returns extra pieces
        val excessSim = (1..25).joinToString("\n\uE0000001\uE001\n") { "Extra $it" }
        val excessResult = unpackTranslatedText(excessSim, multiLines)
        assertEquals(20, excessResult.size) // Still strictly bounded by original lines.size!
    }

    // ════════════════════════════════════════════════════════════════════════════
    // GROUP 3: Timings Synthesis Mathematical Validation
    // ════════════════════════════════════════════════════════════════════════════

    @Test
    fun testTimingsSynthesisMathematicalValidity() {
        val testCases = listOf(
            // (lineStart, lineEnd, translatedText)
            Triple(1000L, 5000L, "Esta es una prueba completa de traducción"),
            Triple(2000L, 2500L, "Corta"),
            Triple(3000L, 4200L, "Dos palabras"),
            Triple(5000L, 10000L, "Una frase un poco más extendida con varias palabras y ritmos"),
            Triple(12000L, 12600L, "Rápido rápido rápido")
        )

        for ((startMs, endMs, text) in testCases) {
            val line = LyricLine(startMs, endMs, "Original")
            val words = synthesizeWords(line, text)
            val tokens = text.split(Regex("\\s+")).filter { it.isNotBlank() }

            assertEquals("Words count must match token count", tokens.size, words.size)
            assertTrue("Line must be marked with words", words.isNotEmpty())

            // 1. Boundary check: first word must start exactly at lineStart
            assertEquals("First word startMs must equal line startMs", startMs, words.first().startTimeMs)

            // 2. Boundary check: last word must end exactly at lineEnd
            assertEquals("Last word endMs must equal line endMs", endMs, words.last().endTimeMs)

            // 3. Mathematical validity across all generated words
            words.forEachIndexed { idx, w ->
                assertTrue("Word startTimeMs (${w.startTimeMs}) must be >= lineStart ($startMs)",
                    w.startTimeMs >= startMs)
                assertTrue("Word endTimeMs (${w.endTimeMs}) must be <= lineEnd ($endMs)",
                    w.endTimeMs <= endMs)
                assertTrue("Word startTimeMs (${w.startTimeMs}) must be <= endTimeMs (${w.endTimeMs})",
                    w.startTimeMs <= w.endTimeMs)

                if (idx > 0) {
                    val prev = words[idx - 1]
                    assertTrue("Words must be monotonic: word[$idx].start (${w.startTimeMs}) >= prev.end (${prev.endTimeMs})",
                        w.startTimeMs >= prev.endTimeMs)
                }
            }
        }
    }

    @Test
    fun testTimingsSynthesisEdgeCases() {
        // Edge Case 1: Zero duration line (start == end)
        val zeroLine = LyricLine(1000L, 1000L, "Original")
        val zeroWords = synthesizeWords(zeroLine, "Texto traducido")
        assertTrue("Zero duration line must produce empty words list", zeroWords.isEmpty())

        // Edge Case 2: Inverted line duration (start > end)
        val invLine = LyricLine(2000L, 1000L, "Original")
        val invWords = synthesizeWords(invLine, "Texto traducido")
        assertTrue("Inverted duration line must produce empty words list", invWords.isEmpty())

        // Edge Case 3: Blank translated text
        val validLine = LyricLine(1000L, 4000L, "Original")
        val blankWords = synthesizeWords(validLine, "     ")
        assertTrue("Blank translated text must produce empty words list", blankWords.isEmpty())

        // Edge Case 4: Single word
        val singleWord = synthesizeWords(validLine, "Aleluya")
        assertEquals(1, singleWord.size)
        assertEquals("Aleluya", singleWord[0].text)
        assertEquals(1000L, singleWord[0].startTimeMs)
        assertEquals(4000L, singleWord[0].endTimeMs)

        // Edge Case 5: Extremely short line with multiple words (e.g. 50ms for 5 words)
        val tightLine = LyricLine(1000L, 1050L, "Original")
        val tightWords = synthesizeWords(tightLine, "Uno dos tres cuatro cinco")
        assertEquals(5, tightWords.size)
        tightWords.forEach { w ->
            assertTrue(w.startTimeMs in 1000L..1050L)
            assertTrue(w.endTimeMs in 1000L..1050L)
            assertTrue(w.startTimeMs <= w.endTimeMs)
        }
        assertEquals(1000L, tightWords.first().startTimeMs)
        assertEquals(1050L, tightWords.last().endTimeMs)
    }

    // ════════════════════════════════════════════════════════════════════════════
    // GROUP 4: Cache Retrieval Hit Rate & Toggle Lifecycle
    // ════════════════════════════════════════════════════════════════════════════

    @Test
    fun testCacheRetrievalHitRateUnderRepeatedToggle() {
        val translationCache = ConcurrentHashMap<String, List<LyricLine>>()
        var isTranslated = false
        var isTranslating = false
        var networkCallsCount = 0

        val mediaId = "track_123"
        val targetLang = "es"
        val cacheKey = "id:${mediaId}_$targetLang"

        val originalLyrics = listOf(
            LyricLine(0, 3000, "Hello world"),
            LyricLine(3000, 6000, "Goodbye world")
        )
        val translatedLyrics = listOf(
            LyricLine(0, 3000, "Hola mundo", wordsAreSynthetic = true),
            LyricLine(3000, 6000, "Adiós mundo", wordsAreSynthetic = true)
        )

        fun toggleTranslation(): List<LyricLine>? {
            if (isTranslated) {
                isTranslated = false
                return null
            }
            val cached = translationCache[cacheKey]
            if (cached != null) {
                isTranslated = true
                return cached
            }

            // Simulate network fetch
            networkCallsCount++
            translationCache[cacheKey] = translatedLyrics
            isTranslated = true
            return translatedLyrics
        }

        // Toggle 1: Initial translation (Cache Miss -> Network Fetch)
        assertFalse(isTranslated)
        val res1 = toggleTranslation()
        assertTrue(isTranslated)
        assertEquals(1, networkCallsCount)
        assertEquals("Hola mundo", res1?.get(0)?.text)

        // Toggle 2: Revert to original (Instant 0ms, no network)
        val res2 = toggleTranslation()
        assertFalse(isTranslated)
        assertNull(res2)
        assertEquals(1, networkCallsCount)

        // Toggle 3: Re-apply translation (Cache HIT -> Instant 0ms, no network)
        val res3 = toggleTranslation()
        assertTrue(isTranslated)
        assertEquals(1, networkCallsCount)
        assertEquals("Hola mundo", res3?.get(0)?.text)

        // Stress Loop: Toggle 100 times in rapid succession
        for (i in 1..100) {
            toggleTranslation()
        }

        // Verify: Exactly 1 network call occurred, 100% cache hit rate for all subsequent toggles
        assertEquals("Network must NEVER be called again once cached", 1, networkCallsCount)
        assertNotNull(translationCache[cacheKey])
    }

    @Test
    fun testDurationUpgradeDoesNotPurgeTranslationState() {
        var currentLyricsKey: String? = null
        var fetchDurationMs: Long = -1L
        var clearTranslationCount = 0
        var isTranslated = true
        val translationCache = ConcurrentHashMap<String, List<LyricLine>>()

        val mediaId = "track_xyz"
        val trackTitle = "Bohemian Rhapsody"
        val artist = "Queen"
        val key = "id:$mediaId"
        currentLyricsKey = key
        fetchDurationMs = 0L // Initial fetch with unresolved duration

        translationCache["id:${mediaId}_es"] = listOf(
            LyricLine(0, 5000, "Rapsodia Bohemia", wordsAreSynthetic = true)
        )

        fun fetchLyrics(durationMs: Long, force: Boolean) {
            val isDurationUpgrade = durationMs > 0 && fetchDurationMs <= 0
            if (key == currentLyricsKey && !force && !isDurationUpgrade) {
                return
            }
            if (key != currentLyricsKey) {
                clearTranslationCount++
                isTranslated = false
            }
            currentLyricsKey = key
            fetchDurationMs = durationMs
        }

        // ExoPlayer resolves duration 2.5s into playback (0L -> 354000L) with force = false
        fetchLyrics(durationMs = 354000L, force = false)

        // CRITICAL CHECK: Translation must NOT be cleared when duration upgrades!
        assertEquals("clearTranslation must NOT be called on duration upgrade", 0, clearTranslationCount)
        assertTrue("isTranslated must remain true across duration upgrade", isTranslated)
        assertNotNull("translationCache entry must persist across duration upgrade",
            translationCache["id:${mediaId}_es"])
    }

    @Test
    fun testTrackSwitchClearsTranslationStateCleanly() {
        var currentLyricsKey: String? = "id:track_1"
        var clearTranslationCount = 0
        var isTranslated = true

        fun onTrackChange(newKey: String) {
            if (newKey != currentLyricsKey) {
                clearTranslationCount++
                isTranslated = false
                currentLyricsKey = newKey
            }
        }

        // Switching to a new song must clear translation state
        onTrackChange("id:track_2")
        assertEquals(1, clearTranslationCount)
        assertFalse("Translation must reset to false on track change", isTranslated)
        assertEquals("id:track_2", currentLyricsKey)
    }

    // ════════════════════════════════════════════════════════════════════════════
    // GROUP 5: Recomposition & Lifecycle Flapping Vulnerability
    // ════════════════════════════════════════════════════════════════════════════

    @Test
    fun testPlayerScreenLaunchedEffectVulnerabilityDemonstration() {
        // PlayerScreen.kt lines 426-428:
        //   LaunchedEffect(currentMediaItem?.mediaId) {
        //       actionViewModel.clearTranslation()
        //   }
        //
        // In Jetpack Compose, a LaunchedEffect ALWAYS executes its block when entering
        // the composition.
        // If PlayerScreen is inside AnimatedVisibility(visible = isPlayerOpen):
        // When the user minimizes the player (isPlayerOpen = false), PlayerScreen leaves composition.
        // When the user re-opens the player (isPlayerOpen = true), PlayerScreen enters composition.
        // Because it enters composition anew, LaunchedEffect(mediaId) executes its block and calls
        // clearTranslation(), WIPING OUT the user's active translation even though the track DID NOT CHANGE.

        class SimulatedViewModel {
            private var _isTranslated = false
            val isTranslated: Boolean get() = _isTranslated
            var clearTranslationCalls = 0
            fun clearTranslation() {
                _isTranslated = false
                clearTranslationCalls++
            }
            fun setTranslated(v: Boolean) {
                _isTranslated = v
            }
        }

        val vm = SimulatedViewModel()
        val mediaId = "track_queen_123"

        // 1. User opens player for first time
        vm.clearTranslation() // from LaunchedEffect on first enter
        assertEquals(1, vm.clearTranslationCalls)
        assertFalse(vm.isTranslated)

        // 2. User taps Translate -> isTranslated becomes true
        vm.setTranslated(true)
        assertTrue(vm.isTranslated)

        // 3. User minimizes player screen (leaves composition) and re-opens player (enters composition)
        // If LaunchedEffect(mediaId) runs on re-entering composition for the SAME mediaId:
        fun onPlayerScreenRecomposedSameTrack() {
            // Emulating LaunchedEffect(currentMediaItem?.mediaId) { actionViewModel.clearTranslation() }
            vm.clearTranslation()
        }

        onPlayerScreenRecomposedSameTrack()

        // Simulated unguarded reset on screen recomposition:
        // Calling clearTranslation() on screen composition wipes out the state!
        assertFalse("FLAPPING BUG: Translation was reset to false upon re-entering player screen!", vm.isTranslated)
        assertEquals(2, vm.clearTranslationCalls)

        // CORRECT CONTRACT:
        // Translation reset MUST ONLY occur when mediaId or track key ACTUALLY changes:
        fun correctTrackReset(lastMediaId: String?, newMediaId: String?) {
            if (newMediaId != null && newMediaId != lastMediaId) {
                vm.clearTranslation()
            }
        }

        vm.setTranslated(true)
        // Re-entering screen with SAME mediaId -> MUST NOT call clearTranslation
        correctTrackReset(lastMediaId = mediaId, newMediaId = mediaId)
        assertTrue("Under correct contract, translation remains preserved when mediaId is unchanged", vm.isTranslated)

        // Track changes -> clears translation
        correctTrackReset(lastMediaId = mediaId, newMediaId = "track_different_456")
        assertFalse("Under correct contract, translation clears when track changes", vm.isTranslated)
    }
}
