package com.varun.obsidian.features.player.lyrics.kinetic

import androidx.compose.runtime.Immutable
import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.core.music.LyricWord
import java.text.BreakIterator
import java.text.Normalizer
import java.util.Locale

enum class KineticTokenRole {
    DISPLAY_SOLID,
    DISPLAY_BOXED,
    DISPLAY_OUTLINED,
    CONNECTOR_ITALIC
}

@Immutable
enum class KineticScriptProfile {
    LATIN_EDITORIAL,
    COMPLEX_INDIC_SEA,
    RTL_COMPLEX,
    CJK_HANGUL
}

@Immutable
data class KineticToken(
    val id: String,
    val displayText: String,
    val rawText: String,
    val role: KineticTokenRole,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val indexInBlock: Int,
    val scriptProfile: KineticScriptProfile = KineticScriptProfile.LATIN_EDITORIAL,
    val hasCombiningMarks: Boolean = false
)

@Immutable
data class KineticVisualRow(
    val rowIndex: Int,
    val tokens: List<KineticToken>,
    val rowStartMs: Long,
    val rowEndMs: Long
)

@Immutable
data class KineticLyricsBlock(
    val blockIndex: Int,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val rawText: String,
    val rows: List<KineticVisualRow>,
    val isBackgroundVocal: Boolean = false,
    val hasGenuineWordSync: Boolean = false,
    val isInstrumentalGap: Boolean = false,
    val scriptProfile: KineticScriptProfile = KineticScriptProfile.LATIN_EDITORIAL,
    val isRtl: Boolean = false
)

/**
 * Pure deterministic planner converting Obsidian [LyricLine]s into kinetic typography
 * phrase blocks inspired by expressive editorial motion lyrics.
 */
object KineticLyricsPlanner {
    internal const val MIN_INSTRUMENTAL_GAP_MS = 4_000L

    private val CONNECTOR_WORDS = setOf(
        "into", "with", "the", "a", "an", "to", "of", "on", "in", "for",
        "and", "or", "but", "by", "at", "from", "as", "my", "her", "his",
        "our", "your", "their", "it", "is", "are", "was", "were", "be", "im", "i'm"
    )

    private val PUNCT_TRIM_REGEX = Regex("""^[\p{Punct}&&[^']]|[\p{Punct}&&[^']]$""")
    private val WHITESPACE_REGEX = Regex("""\s+""")

    fun isLyricsTimelineSynced(lines: List<LyricLine>): Boolean {
        if (lines.isEmpty()) return false
        if (lines.size == 1) return lines[0].startTimeMs > 0L
        return lines.count { it.startTimeMs > 0L } >= 2 ||
            (lines.size >= 2 && lines.drop(1).any { it.startTimeMs > lines.first().startTimeMs })
    }

    fun isPlaceholderOrUnavailable(lines: List<LyricLine>): Boolean {
        if (lines.isEmpty()) return true
        if (lines.size == 1) {
            val txt = lines[0].text.trim()
            if (txt.isEmpty() ||
                txt.equals("Lyrics not found for this track.", ignoreCase = true) ||
                txt.startsWith("Lyrics unavailable", ignoreCase = true)
            ) {
                return true
            }
        }
        return lines.all { it.text.isBlank() }
    }

    fun buildBlocks(
        lines: List<LyricLine>,
        maxCharsPerRow: Int = 15,
        isSyncedTimeline: Boolean = isLyricsTimelineSynced(lines)
    ): List<KineticLyricsBlock> {
        if (isPlaceholderOrUnavailable(lines)) return emptyList()

        val validLines = lines.filter { it.text.isNotBlank() }
        if (validLines.isEmpty()) return emptyList()

        val rowCharBudget = maxCharsPerRow.coerceIn(10, 28)

        val vocalBlocks = validLines.mapIndexed { blockIdx, line ->
            val nextStart = validLines.getOrNull(blockIdx + 1)?.startTimeMs
            val lineStartMs = if (isSyncedTimeline) line.startTimeMs.coerceAtLeast(0L) else (blockIdx * 3_000L)
            val fallbackEnd = when {
                !isSyncedTimeline -> lineStartMs + 3_000L
                line.endTimeMs > lineStartMs + 180L -> line.endTimeMs
                nextStart != null && nextStart > lineStartMs + 180L -> nextStart
                else -> lineStartMs + 3_200L
            }

            val wordSlices = extractMergedWordSlices(
                line = line,
                lineStartMs = lineStartMs,
                lineEndMs = fallbackEnd,
                isSyncedTimeline = isSyncedTimeline
            )

            val normalizedLineText = normalizeNfc(line.text.trim())
            val blockScriptProfile = classifyScriptProfile(normalizedLineText)
            val blockIsRtl = isRtlDominant(normalizedLineText)
            val useEditorialLatin = blockScriptProfile == KineticScriptProfile.LATIN_EDITORIAL

            val roles = assignTokenRoles(
                words = wordSlices.map { it.text },
                hasComplexScript = !useEditorialLatin,
                blockSeed = blockIdx
            )

            val tokens = wordSlices.mapIndexed { i, slice ->
                val role = roles[i]
                val tokenProfile = classifyScriptProfile(slice.text)
                val tokenHasCombining = hasCombiningMarksOrExtendedDiacritics(slice.text)
                val displayText = formatDisplayText(slice.text, role, tokenProfile)
                KineticToken(
                    id = "${blockIdx}_${i}_${slice.startMs}",
                    displayText = displayText,
                    rawText = slice.text,
                    role = role,
                    startTimeMs = slice.startMs,
                    endTimeMs = slice.endMs,
                    indexInBlock = i,
                    scriptProfile = tokenProfile,
                    hasCombiningMarks = tokenHasCombining
                )
            }

            val rows = groupIntoVisualRows(tokens, rowCharBudget)

            KineticLyricsBlock(
                blockIndex = blockIdx,
                startTimeMs = lineStartMs,
                endTimeMs = fallbackEnd,
                rawText = normalizedLineText,
                rows = rows,
                isBackgroundVocal = line.isBackground,
                hasGenuineWordSync = isSyncedTimeline && line.words.isNotEmpty() && !line.wordsAreSynthetic,
                scriptProfile = blockScriptProfile,
                isRtl = blockIsRtl
            )
        }

        if (!isSyncedTimeline || vocalBlocks.isEmpty()) return vocalBlocks

        val withGaps = ArrayList<KineticLyricsBlock>(vocalBlocks.size + 4)
        if (vocalBlocks.first().startTimeMs >= MIN_INSTRUMENTAL_GAP_MS) {
            withGaps += KineticLyricsBlock(
                blockIndex = 0,
                startTimeMs = 0L,
                endTimeMs = vocalBlocks.first().startTimeMs,
                rawText = "",
                rows = emptyList(),
                isInstrumentalGap = true
            )
        }
        vocalBlocks.forEachIndexed { idx, block ->
            withGaps += block
            val next = vocalBlocks.getOrNull(idx + 1) ?: return@forEachIndexed
            val gapSpan = next.startTimeMs - block.endTimeMs
            if (gapSpan >= MIN_INSTRUMENTAL_GAP_MS && block.endTimeMs > block.startTimeMs) {
                withGaps += KineticLyricsBlock(
                    blockIndex = 0,
                    startTimeMs = block.endTimeMs,
                    endTimeMs = next.startTimeMs,
                    rawText = "",
                    rows = emptyList(),
                    isInstrumentalGap = true
                )
            }
        }
        return withGaps.mapIndexed { index, item -> item.copy(blockIndex = index) }
    }

    private data class WordSlice(
        val text: String,
        val startMs: Long,
        val endMs: Long
    )

    private fun extractMergedWordSlices(
        line: LyricLine,
        lineStartMs: Long,
        lineEndMs: Long,
        isSyncedTimeline: Boolean
    ): List<WordSlice> {
        val normLine = normalizeNfc(line.text.trim())
        if (isSyncedTimeline && line.words.isNotEmpty()) {
            val merged = mergeSyllablesIntoWords(normLine, line.words, lineStartMs, lineEndMs)
            if (merged.isNotEmpty()) {
                return refineMultilingualSlices(merged)
            }
        }
        val spaceTokens = normLine
            .split(WHITESPACE_REGEX)
            .filter { it.isNotEmpty() }
        if (spaceTokens.isEmpty()) return emptyList()

        val expanded = ArrayList<String>(spaceTokens.size + 4)
        for (token in spaceTokens) {
            if (shouldSegmentUnspacedWord(token)) {
                expanded.addAll(segmentUnspacedWordRun(token))
            } else {
                expanded.add(token)
            }
        }
        val rawTokens = attachOrphanPunctuationStrings(expanded)
        if (rawTokens.isEmpty()) return emptyList()

        val totalSpan = (lineEndMs - lineStartMs).coerceAtLeast(rawTokens.size * 120L)
        val totalWeight = rawTokens.sumOf { visualWidthUnits(it).coerceAtLeast(2) }.coerceAtLeast(1)
        var cursor = lineStartMs

        return rawTokens.mapIndexed { idx, word ->
            val weight = visualWidthUnits(word).coerceAtLeast(2)
            val sliceSpan = if (idx == rawTokens.lastIndex) {
                (lineStartMs + totalSpan - cursor).coerceAtLeast(90L)
            } else {
                ((totalSpan * weight) / totalWeight).coerceAtLeast(90L)
            }
            val start = cursor
            val end = (cursor + sliceSpan).coerceAtLeast(start + 80L)
            cursor = end
            WordSlice(text = word, startMs = start, endMs = end)
        }
    }

    /**
     * Merges sub-word syllable spans (TTML/KRC/Enhanced LRC) into complete word timings cleanly
     * across Unicode NFC combining marks, and guarantees detached combining marks/punctuation
     * never render as standalone word boxes.
     */
    private fun mergeSyllablesIntoWords(
        normLineText: String,
        words: List<LyricWord>,
        lineStartMs: Long,
        lineEndMs: Long
    ): List<WordSlice> {
        val result = mutableListOf<WordSlice>()
        val buf = StringBuilder()
        var currentStart = -1L
        var currentEnd = -1L
        var lineOffset = 0

        fun flush() {
            val text = buf.toString().trim()
            if (text.isNotEmpty()) {
                val safeStart = currentStart.coerceAtLeast(lineStartMs)
                val safeEnd = maxOf(currentEnd, safeStart + 90L).coerceAtMost(maxOf(lineEndMs, safeStart + 90L))
                result.add(WordSlice(text = text, startMs = safeStart, endMs = safeEnd))
            }
            buf.clear()
            currentStart = -1L
            currentEnd = -1L
        }

        for (w in words) {
            val raw = normalizeNfc(w.text)
            if (raw.isEmpty()) continue
            val startsWithSpace = raw.first().isWhitespace()
            val endsWithSpace = raw.last().isWhitespace()
            val clean = raw.trim()

            // Detached combining mark / matra must always cling to the current word buffer
            val startsWithCombiningMark = clean.isNotEmpty() && isCombiningCodepoint(clean.codePointAt(0))
            var precededBySpaceInLine = startsWithSpace && !startsWithCombiningMark

            if (clean.isNotEmpty() && !precededBySpaceInLine && !startsWithCombiningMark && lineOffset < normLineText.length) {
                val matchIdx = normLineText.indexOf(clean, lineOffset)
                if (matchIdx >= 0) {
                    if (matchIdx > lineOffset && normLineText.substring(lineOffset, matchIdx).any { it.isWhitespace() }) {
                        precededBySpaceInLine = true
                    }
                    lineOffset = matchIdx + clean.length
                } else {
                    // Only split on mismatch when not gluing an unspaced-less syllable within a combining/spaced word
                    val lastBufCp = if (buf.isNotEmpty()) Character.codePointBefore(buf, buf.length) else -1
                    val endsWithVirama = lastBufCp == 0x094D || lastBufCp == 0x09CD || lastBufCp == 0x0A4D ||
                        lastBufCp == 0x0ACD || lastBufCp == 0x0B4D || lastBufCp == 0x0BCD ||
                        lastBufCp == 0x0C4D || lastBufCp == 0x0CCD || lastBufCp == 0x0D4D
                    precededBySpaceInLine = buf.isNotEmpty() && !endsWithVirama && clean.any { it.isUnspacedBreakChar() }
                }
            }

            if (precededBySpaceInLine && buf.isNotEmpty()) {
                flush()
            }
            if (clean.isNotEmpty()) {
                if (currentStart < 0L) currentStart = w.startTimeMs
                currentEnd = maxOf(currentEnd, w.endTimeMs)
                buf.append(clean)
            }
            if (endsWithSpace && buf.isNotEmpty()) {
                flush()
            }
        }
        if (buf.isNotEmpty()) flush()
        return result
    }

    private fun refineMultilingualSlices(slices: List<WordSlice>): List<WordSlice> {
        if (slices.isEmpty()) return slices
        val expanded = ArrayList<WordSlice>(slices.size + 4)
        for (slice in slices) {
            if (shouldSegmentUnspacedWord(slice.text)) {
                val parts = segmentUnspacedWordRun(slice.text)
                if (parts.size > 1) {
                    val totalSpan = (slice.endMs - slice.startMs).coerceAtLeast(parts.size * 90L)
                    val totalW = parts.sumOf { visualWidthUnits(it).coerceAtLeast(2) }.coerceAtLeast(1)
                    var cur = slice.startMs
                    parts.forEachIndexed { idx, part ->
                        val w = visualWidthUnits(part).coerceAtLeast(2)
                        val dur = if (idx == parts.lastIndex) {
                            (slice.endMs - cur).coerceAtLeast(90L)
                        } else {
                            ((totalSpan * w) / totalW).coerceAtLeast(90L)
                        }
                        val end = (cur + dur).coerceAtLeast(cur + 80L)
                        expanded.add(WordSlice(part, cur, end))
                        cur = end
                    }
                    continue
                }
            }
            expanded.add(slice)
        }

        // Attach orphan punctuation or stray combining-mark slices to the previous slice cleanly
        val merged = ArrayList<WordSlice>(expanded.size)
        for (slice in expanded) {
            val trimText = slice.text.trim()
            if (trimText.isEmpty()) continue
            val isPunctOrMark = trimText.all { isPunctuationOrSymbol(it) || isCombiningCodepoint(it.code) }
            if (isPunctOrMark && merged.isNotEmpty()) {
                val prev = merged.removeAt(merged.lastIndex)
                val sep = if (trimText.length == 1 && trimText[0] in listOf('।', '॥', ',', '.', '!', '?', '؟', '、', '。', '…', ')', ']')) "" else ""
                merged.add(
                    prev.copy(
                        text = prev.text + sep + trimText,
                        endMs = maxOf(prev.endMs, slice.endMs)
                    )
                )
            } else {
                merged.add(slice.copy(text = trimText))
            }
        }
        return merged
    }

    internal fun assignTokenRoles(
        words: List<String>,
        hasComplexScript: Boolean,
        blockSeed: Int = 0
    ): List<KineticTokenRole> {
        if (words.isEmpty()) return emptyList()
        if (words.size == 1) return listOf(KineticTokenRole.DISPLAY_SOLID)

        val roles = MutableList(words.size) { KineticTokenRole.DISPLAY_SOLID }

        // 1. Assign lowercase italic serif connectors on multi-word Latin editorial phrases only
        if (!hasComplexScript && words.size >= 3) {
            for (i in 1 until words.lastIndex) {
                val bare = PUNCT_TRIM_REGEX.replace(words[i], "").lowercase(Locale.ROOT)
                if (bare in CONNECTOR_WORDS && roles[i - 1] != KineticTokenRole.CONNECTOR_ITALIC) {
                    roles[i] = KineticTokenRole.CONNECTOR_ITALIC
                }
            }
        }

        val displayIndices = roles.indices.filter { roles[it] == KineticTokenRole.DISPLAY_SOLID }
        if (displayIndices.isEmpty()) return roles

        // 2. Pick ONE focal boxed word (vibrant solid rectangle highlight behind high-contrast cutout ink)
        val boxedIdx = when {
            displayIndices.size >= 3 -> {
                val preferredInterior = displayIndices.drop(1).filter { idx ->
                    val len = graphemeCount(PUNCT_TRIM_REGEX.replace(words[idx], ""))
                    len in 2..11
                }
                preferredInterior.getOrNull(blockSeed % preferredInterior.size.coerceAtLeast(1))
                    ?: displayIndices[1]
            }
            displayIndices.size == 2 && blockSeed % 2 == 0 -> displayIndices[1]
            displayIndices.size == 2 -> displayIndices[0]
            else -> displayIndices[0]
        }
        roles[boxedIdx] = KineticTokenRole.DISPLAY_BOXED

        // 3. Pick ONE outlined/stroked punch word only on Latin editorial phrases (avoid distorting complex scripts)
        if (!hasComplexScript) {
            val remainingDisplay = displayIndices.filter { it != boxedIdx }
            if (remainingDisplay.size >= 3) {
                val afterBoxed = remainingDisplay.firstOrNull { it > boxedIdx && words[it].length in 4..10 }
                    ?: remainingDisplay.lastOrNull { it != 0 && words[it].length >= 4 }
                if (afterBoxed != null) {
                    roles[afterBoxed] = KineticTokenRole.DISPLAY_OUTLINED
                }
            }
        }

        return roles
    }

    private fun formatDisplayText(
        raw: String,
        role: KineticTokenRole,
        scriptProfile: KineticScriptProfile
    ): String {
        if (scriptProfile != KineticScriptProfile.LATIN_EDITORIAL) return raw
        return when (role) {
            KineticTokenRole.CONNECTOR_ITALIC -> raw.lowercase(Locale.ROOT)
            KineticTokenRole.DISPLAY_SOLID,
            KineticTokenRole.DISPLAY_BOXED,
            KineticTokenRole.DISPLAY_OUTLINED -> raw.uppercase(Locale.ROOT)
        }
    }

    private fun groupIntoVisualRows(
        tokens: List<KineticToken>,
        maxCharsPerRow: Int
    ): List<KineticVisualRow> {
        if (tokens.isEmpty()) return emptyList()
        val rows = mutableListOf<KineticVisualRow>()
        var currentRow = mutableListOf<KineticToken>()
        var currentWeight = 0

        for (token in tokens) {
            val baseWeight = visualWidthUnits(token.displayText)
            val weight = if (token.role == KineticTokenRole.CONNECTOR_ITALIC) {
                (baseWeight * 0.65f).toInt().coerceAtLeast(2)
            } else {
                baseWeight
            }
            val space = if (currentRow.isEmpty()) 0 else 1
            val maxItemsInRow = if (token.scriptProfile == KineticScriptProfile.LATIN_EDITORIAL) 4 else 5
            val wouldOverflow = currentRow.isNotEmpty() &&
                (currentWeight + space + weight > maxCharsPerRow || currentRow.size >= maxItemsInRow)

            if (wouldOverflow) {
                rows.add(
                    KineticVisualRow(
                        rowIndex = rows.size,
                        tokens = currentRow.toList(),
                        rowStartMs = currentRow.first().startTimeMs,
                        rowEndMs = currentRow.last().endTimeMs
                    )
                )
                currentRow = mutableListOf(token)
                currentWeight = weight
            } else {
                currentRow.add(token)
                currentWeight += space + weight
            }
        }

        if (currentRow.isNotEmpty()) {
            rows.add(
                KineticVisualRow(
                    rowIndex = rows.size,
                    tokens = currentRow.toList(),
                    rowStartMs = currentRow.first().startTimeMs,
                    rowEndMs = currentRow.last().endTimeMs
                )
            )
        }
        return rows
    }

    internal fun classifyScriptProfile(text: String): KineticScriptProfile {
        var hasIndicOrSea = false
        var hasRtl = false
        var hasCjk = false
        for (i in text.indices) {
            val ch = text[i]
            val code = ch.code
            if (isRtlCodePoint(code)) {
                hasRtl = true
            } else if (isIndicOrSeaCodePoint(code)) {
                hasIndicOrSea = true
            } else if (isCjkOrHangulCodePoint(code)) {
                hasCjk = true
            }
        }
        return when {
            hasRtl -> KineticScriptProfile.RTL_COMPLEX
            hasIndicOrSea -> KineticScriptProfile.COMPLEX_INDIC_SEA
            hasCjk -> KineticScriptProfile.CJK_HANGUL
            else -> KineticScriptProfile.LATIN_EDITORIAL
        }
    }

    internal fun isRtlDominant(text: String): Boolean {
        var firstStrongRtl: Boolean? = null
        var rtlCount = 0
        var ltrCount = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val dir = Character.getDirectionality(cp)
            when (dir) {
                Character.DIRECTIONALITY_RIGHT_TO_LEFT,
                Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> {
                    if (firstStrongRtl == null) firstStrongRtl = true
                    rtlCount++
                }
                Character.DIRECTIONALITY_LEFT_TO_RIGHT -> {
                    if (firstStrongRtl == null) firstStrongRtl = false
                    ltrCount++
                }
            }
            i += Character.charCount(cp)
        }
        return when {
            rtlCount == 0 -> false
            firstStrongRtl == true -> true
            else -> rtlCount * 2 >= (rtlCount + ltrCount)
        }
    }

    private fun shouldSegmentUnspacedWord(token: String): Boolean {
        if (token.length < 5) return false
        return token.any { it.isUnspacedBreakChar() }
    }

    internal fun segmentUnspacedWordRun(token: String): List<String> {
        val locale = when {
            token.any { it.code in 0x3040..0x30FF } -> Locale.JAPANESE
            token.any { it.code in 0x0E00..0x0E7F } -> Locale.forLanguageTag("th")
            token.any { it.code in 0x0E80..0x0EFF } -> Locale.forLanguageTag("lo")
            token.any { it.code in 0x1000..0x109F } -> Locale.forLanguageTag("my")
            token.any { it.code in 0x1780..0x17FF } -> Locale.forLanguageTag("km")
            else -> Locale.CHINESE
        }
        val iterator = BreakIterator.getWordInstance(locale)
        iterator.setText(token)
        val raw = mutableListOf<String>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            val part = token.substring(start, end).trim()
            if (part.isNotEmpty()) {
                raw.add(part)
            }
            start = end
            end = iterator.next()
        }
        if (raw.isEmpty()) return listOf(token)

        val attached = attachOrphanPunctuationStrings(raw)
        // Guard: on desktop JVM (or rare un-dictionary Thai/CJK fallback), avoid 1-glyph fragmentation of an entire line
        if (attached.size >= 6 && attached.all { graphemeCount(it) <= 1 }) {
            return attached.chunked(2).map { it.joinToString("") }
        }
        return attached
    }

    private fun attachOrphanPunctuationStrings(tokens: List<String>): List<String> {
        if (tokens.size <= 1) return tokens
        val out = ArrayList<String>(tokens.size)
        for (token in tokens) {
            if (out.isNotEmpty() && token.all { isPunctuationOrSymbol(it) || isCombiningCodepoint(it.code) }) {
                val prev = out.removeAt(out.lastIndex)
                out.add(prev + token)
            } else {
                out.add(token)
            }
        }
        return out
    }

    internal fun visualWidthUnits(text: String): Int {
        if (text.isEmpty()) return 0
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        var units = 0f
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            val cluster = text.substring(start, end)
            val cp = cluster.codePointAt(0)
            units += when {
                isCjkOrHangulCodePoint(cp) -> 1.85f
                isIndicOrSeaCodePoint(cp) || isRtlCodePoint(cp) -> 1.32f
                else -> 1f
            }
            start = end
            end = iterator.next()
        }
        return kotlin.math.ceil(units.toDouble()).toInt().coerceAtLeast(1)
    }

    private fun graphemeCount(text: String): Int {
        if (text.isEmpty()) return 0
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        var count = 0
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            count++
            end = iterator.next()
        }
        return count
    }

    private fun normalizeNfc(text: String): String {
        if (text.isEmpty() || Normalizer.isNormalized(text, Normalizer.Form.NFC)) return text
        return Normalizer.normalize(text, Normalizer.Form.NFC)
    }

    private fun hasCombiningMarksOrExtendedDiacritics(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (isCombiningCodepoint(cp) || cp in 0x1E00..0x1EFF) return true
            i += Character.charCount(cp)
        }
        return false
    }

    private fun isCombiningCodepoint(cp: Int): Boolean {
        if (cp in 0x0300..0x036F || cp in 0x1AB0..0x1AFF || cp in 0x1DC0..0x1DFF ||
            cp in 0x20D0..0x20FF || cp in 0xFE20..0xFE2F
        ) return true
        val type = Character.getType(cp)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
    }

    private fun isIndicOrSeaCodePoint(code: Int): Boolean =
        code in 0x0900..0x109F ||
            code in 0x1780..0x17FF ||
            code in 0x1CD0..0x1CFF ||
            code in 0xA8E0..0xA8FF ||
            code in 0xAA60..0xAA7F ||
            code in 0xAB00..0xAB2F ||
            code in 0x1200..0x137F

    private fun isRtlCodePoint(code: Int): Boolean =
        code in 0x0590..0x08FF || code in 0xFB1D..0xFEFF

    private fun isCjkOrHangulCodePoint(code: Int): Boolean =
        code in 0x1100..0x11FF ||
            code in 0x2E80..0x33FF ||
            code in 0x3400..0x9FFF ||
            code in 0xAC00..0xD7AF ||
            code in 0xF900..0xFAFF ||
            code in 0xFE30..0xFE4F ||
            code in 0xFF00..0xFFEF

    private fun Char.isUnspacedBreakChar(): Boolean {
        val code = this.code
        return code in 0x3040..0x30FF ||
            code in 0x3400..0x9FFF ||
            code in 0xF900..0xFAFF ||
            code in 0x0E00..0x109F ||
            code in 0x1780..0x17FF
    }

    private fun isPunctuationOrSymbol(ch: Char): Boolean {
        val type = Character.getType(ch)
        return type == Character.OTHER_PUNCTUATION.toInt() ||
            type == Character.END_PUNCTUATION.toInt() ||
            type == Character.START_PUNCTUATION.toInt() ||
            type == Character.DASH_PUNCTUATION.toInt() ||
            type == Character.CONNECTOR_PUNCTUATION.toInt() ||
            type == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.INITIAL_QUOTE_PUNCTUATION.toInt()
    }
}
