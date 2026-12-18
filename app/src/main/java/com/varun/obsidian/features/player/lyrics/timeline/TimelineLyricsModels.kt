package com.varun.obsidian.features.player.lyrics.timeline

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.core.music.LyricWord
import java.text.BreakIterator
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

@Immutable
data class TimelineWord(
    val id: String,
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val indexInPhrase: Int
)

@Immutable
data class TimelinePhrase(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val rawText: String,
    val words: List<TimelineWord>,
    val isInstrumentalGap: Boolean = false,
    val isBackground: Boolean = false,
    val isRtl: Boolean = false,
    val hasGenuineWordSync: Boolean = false
)

@Immutable
data class TimelinePlaybackSample(
    val activePhraseIndex: Int,
    val activeWordIndex: Int,
    val activeWordFraction: Float,
    val phraseRailFraction: Float,
    val connectorFraction: Float,
    val isLeadInBeforeStart: Boolean
)

@Immutable
data class TimelineMetrics(
    val isLandscape: Boolean,
    val isTablet: Boolean,
    val primaryFontSize: TextUnit,
    val primaryLineHeight: TextUnit,
    val previewFontSize: TextUnit,
    val previewLineHeight: TextUnit,
    val wordSpacingDp: Dp,
    val railOffsetDp: Dp,
    val stepDropDp: Dp,
    val connectorSpanDp: Dp,
    val ringRadiusDp: Dp,
    val ringStrokeDp: Dp,
    val lineStrokeDp: Dp,
    val edgePaddingDp: Dp,
    val topClearanceDp: Dp,
    val bottomClearanceDp: Dp
)

fun resolveTimelineMetrics(
    screenWidthDp: Dp,
    screenHeightDp: Dp,
    statusTopDp: Dp,
    navBottomDp: Dp
): TimelineMetrics {
    val isLandscape = screenWidthDp > screenHeightDp
    val isTablet = minOf(screenWidthDp, screenHeightDp) >= 600.dp

    return when {
        isTablet && isLandscape -> TimelineMetrics(
            isLandscape = true,
            isTablet = true,
            primaryFontSize = 28.sp,
            primaryLineHeight = 38.sp,
            previewFontSize = 19.sp,
            previewLineHeight = 27.sp,
            wordSpacingDp = 17.dp,
            railOffsetDp = 18.dp,
            stepDropDp = 88.dp,
            connectorSpanDp = 156.dp,
            ringRadiusDp = 13.8.dp,
            ringStrokeDp = 3.5.dp,
            lineStrokeDp = 8.8.dp,
            edgePaddingDp = 38.dp,
            topClearanceDp = maxOf(72.dp, statusTopDp + 44.dp),
            bottomClearanceDp = maxOf(92.dp, navBottomDp + 68.dp)
        )
        isTablet -> TimelineMetrics(
            isLandscape = false,
            isTablet = true,
            primaryFontSize = 26.sp,
            primaryLineHeight = 35.sp,
            previewFontSize = 18.sp,
            previewLineHeight = 25.sp,
            wordSpacingDp = 15.dp,
            railOffsetDp = 17.dp,
            stepDropDp = 82.dp,
            connectorSpanDp = 124.dp,
            ringRadiusDp = 12.8.dp,
            ringStrokeDp = 3.3.dp,
            lineStrokeDp = 8.2.dp,
            edgePaddingDp = 30.dp,
            topClearanceDp = maxOf(96.dp, statusTopDp + 58.dp),
            bottomClearanceDp = maxOf(102.dp, navBottomDp + 72.dp)
        )
        isLandscape -> TimelineMetrics(
            isLandscape = true,
            isTablet = false,
            primaryFontSize = 24.sp,
            primaryLineHeight = 32.sp,
            previewFontSize = 16.sp,
            previewLineHeight = 22.sp,
            wordSpacingDp = 14.dp,
            railOffsetDp = 15.dp,
            stepDropDp = (screenHeightDp * 0.165f).coerceIn(60.dp, 74.dp),
            connectorSpanDp = 122.dp,
            ringRadiusDp = 12.0.dp,
            ringStrokeDp = 3.1.dp,
            lineStrokeDp = 7.6.dp,
            edgePaddingDp = 24.dp,
            topClearanceDp = maxOf(58.dp, statusTopDp + 40.dp),
            bottomClearanceDp = maxOf(74.dp, navBottomDp + 54.dp)
        )
        else -> TimelineMetrics(
            isLandscape = false,
            isTablet = false,
            primaryFontSize = 22.sp,
            primaryLineHeight = 30.sp,
            previewFontSize = 15.sp,
            previewLineHeight = 21.sp,
            wordSpacingDp = 12.dp,
            railOffsetDp = 15.dp,
            stepDropDp = (screenHeightDp * 0.082f).coerceIn(64.dp, 78.dp),
            connectorSpanDp = 88.dp,
            ringRadiusDp = 11.6.dp,
            ringStrokeDp = 3.0.dp,
            lineStrokeDp = 7.4.dp,
            edgePaddingDp = 18.dp,
            topClearanceDp = maxOf(96.dp, statusTopDp + 56.dp),
            bottomClearanceDp = maxOf(98.dp, navBottomDp + 70.dp)
        )
    }
}

object TimelineLyricsPlanner {
    internal const val MIN_INSTRUMENTAL_GAP_MS = 4_000L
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

    fun buildPhrases(
        lines: List<LyricLine>,
        isSyncedTimeline: Boolean = isLyricsTimelineSynced(lines),
        trackDurationMs: Long = 0L
    ): List<TimelinePhrase> {
        if (isPlaceholderOrUnavailable(lines)) return emptyList()
        val valid = lines.filter { it.text.isNotBlank() && it.text.trim() != ". . ." && it.text.trim() != "..." }
        if (valid.isEmpty()) return emptyList()

        val rawPhrases = valid.mapIndexed { idx, line ->
            val nextStart = valid.getOrNull(idx + 1)?.startTimeMs
            val startMs = if (isSyncedTimeline) line.startTimeMs.coerceAtLeast(0L) else (idx * 3_000L)
            val endMs = when {
                !isSyncedTimeline -> startMs + 3_000L
                line.endTimeMs > startMs + 160L -> line.endTimeMs
                nextStart != null && nextStart > startMs + 160L -> nextStart
                else -> startMs + 3_200L
            }
            val normText = normalizeNfc(line.text.trim())
            val rtl = isRtlDominant(normText)
            val slices = extractWordSlices(line, normText, startMs, endMs, isSyncedTimeline)
            val words = slices.mapIndexed { wIdx, slice ->
                TimelineWord(
                    id = "${idx}_${wIdx}_${slice.startMs}",
                    text = slice.text,
                    startMs = slice.startMs,
                    endMs = slice.endMs,
                    indexInPhrase = wIdx
                )
            }
            TimelinePhrase(
                index = idx,
                startMs = startMs,
                endMs = maxOf(endMs, words.lastOrNull()?.endMs ?: (startMs + 200L)),
                rawText = normText,
                words = words,
                isInstrumentalGap = false,
                isBackground = line.isBackground,
                isRtl = rtl,
                hasGenuineWordSync = isSyncedTimeline && line.words.isNotEmpty() && !line.wordsAreSynthetic
            )
        }

        if (!isSyncedTimeline || rawPhrases.isEmpty()) return rawPhrases

        val withGaps = ArrayList<TimelinePhrase>(rawPhrases.size + 6)
        if (rawPhrases.first().startMs >= MIN_INSTRUMENTAL_GAP_MS) {
            withGaps += instrumentalPhrase(0, 0L, rawPhrases.first().startMs)
        }
        rawPhrases.forEachIndexed { idx, phrase ->
            withGaps += phrase
            val next = rawPhrases.getOrNull(idx + 1)
            val vocalTail = maxOf(phrase.words.lastOrNull()?.endMs ?: phrase.endMs, phrase.endMs)
            if (next != null) {
                val gapSpan = next.startMs - vocalTail
                if (gapSpan >= MIN_INSTRUMENTAL_GAP_MS && vocalTail > phrase.startMs) {
                    withGaps += instrumentalPhrase(0, vocalTail, next.startMs)
                }
            } else if (trackDurationMs > vocalTail) {
                val outroSpan = trackDurationMs - vocalTail
                if (outroSpan >= MIN_INSTRUMENTAL_GAP_MS && vocalTail > phrase.startMs) {
                    withGaps += instrumentalPhrase(0, vocalTail, trackDurationMs)
                }
            }
        }
        return withGaps.mapIndexed { i, item -> item.copy(index = i) }
    }

    private fun instrumentalPhrase(index: Int, startMs: Long, endMs: Long): TimelinePhrase {
        val safeEnd = maxOf(endMs, startMs + 600L)
        val step = ((safeEnd - startMs) / 3L).coerceAtLeast(180L)
        val beatWords = List(3) { wIdx ->
            val wStart = startMs + (wIdx * step)
            val wEnd = if (wIdx == 2) safeEnd else (wStart + step)
            TimelineWord(
                id = "gap_${index}_${wIdx}_$startMs",
                text = "",
                startMs = wStart,
                endMs = wEnd,
                indexInPhrase = wIdx
            )
        }
        return TimelinePhrase(
            index = index,
            startMs = startMs,
            endMs = safeEnd,
            rawText = "",
            words = beatWords,
            isInstrumentalGap = true,
            isBackground = false,
            isRtl = false,
            hasGenuineWordSync = true
        )
    }

    private data class WordSlice(val text: String, val startMs: Long, val endMs: Long)

    private fun extractWordSlices(
        line: LyricLine,
        normLine: String,
        lineStartMs: Long,
        lineEndMs: Long,
        isSyncedTimeline: Boolean
    ): List<WordSlice> {
        if (isSyncedTimeline && line.words.isNotEmpty()) {
            val merged = mergeSyllablesIntoWords(normLine, line.words, lineStartMs, lineEndMs)
            if (merged.isNotEmpty()) return refineSlices(merged)
        }
        val splitTokens = normLine.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
        val expanded = ArrayList<String>(splitTokens.size + 4)
        for (tok in splitTokens) {
            if (tok.length >= 5 && tok.any { it.isUnspacedBreakChar() }) {
                expanded.addAll(segmentUnspaced(tok))
            } else {
                expanded.add(tok)
            }
        }
        val cleanTokens = attachOrphanPunctuation(expanded)
        if (cleanTokens.isEmpty()) return listOf(WordSlice(normLine, lineStartMs, lineEndMs))

        val span = (lineEndMs - lineStartMs).coerceAtLeast(cleanTokens.size * 120L)
        val weights = cleanTokens.map { acousticWordWeight(it) }
        val totalW = weights.sum().coerceAtLeast(1)
        var cur = lineStartMs
        return cleanTokens.mapIndexed { idx, txt ->
            val w = weights[idx]
            val dur = if (idx == cleanTokens.lastIndex) {
                (lineStartMs + span - cur).coerceAtLeast(90L)
            } else {
                ((span * w) / totalW).coerceAtLeast(90L)
            }
            val start = cur
            val end = (cur + dur).coerceAtLeast(start + 80L)
            cur = end
            WordSlice(txt, start, end)
        }
    }

    private fun acousticWordWeight(word: String): Int {
        var syllables = 0
        var prevVowel = false
        for (ch in word) {
            val isVowel = ch in "aeiouyAEIOUY" ||
                ch.code in 0x0904..0x094F ||
                ch.code in 0x0621..0x064A ||
                Character.isIdeographic(ch.code)
            if (isVowel) {
                if (!prevVowel) syllables++
                prevVowel = true
            } else {
                prevVowel = false
            }
        }
        val chars = word.length.coerceIn(1, 16)
        return (syllables.coerceAtLeast(1) * 3) + chars + 4
    }

    private fun mergeSyllablesIntoWords(
        normLine: String,
        words: List<LyricWord>,
        lineStartMs: Long,
        lineEndMs: Long
    ): List<WordSlice> {
        val out = mutableListOf<WordSlice>()
        val buf = StringBuilder()
        var start = -1L
        var end = -1L
        var offset = 0

        fun flush() {
            val txt = buf.toString().trim()
            if (txt.isNotEmpty()) {
                val safeS = start.coerceAtLeast(lineStartMs)
                val safeE = maxOf(end, safeS + 80L).coerceAtMost(maxOf(lineEndMs, safeS + 80L))
                out.add(WordSlice(txt, safeS, safeE))
            }
            buf.clear()
            start = -1L
            end = -1L
        }

        for (w in words) {
            val raw = normalizeNfc(w.text)
            if (raw.isEmpty()) continue
            val leadSpace = raw.first().isWhitespace()
            val trailSpace = raw.last().isWhitespace()
            val clean = raw.trim()
            val startsCombining = clean.isNotEmpty() && isCombiningCodepoint(clean.codePointAt(0))
            var separated = leadSpace && !startsCombining
            if (clean.isNotEmpty() && !separated && !startsCombining && offset < normLine.length) {
                val idx = normLine.indexOf(clean, offset)
                if (idx >= 0) {
                    if (idx > offset && normLine.substring(offset, idx).any { it.isWhitespace() }) {
                        separated = true
                    }
                    offset = idx + clean.length
                } else {
                    separated = buf.isNotEmpty() && clean.any { it.isUnspacedBreakChar() }
                }
            }
            if (separated && buf.isNotEmpty()) flush()
            if (clean.isNotEmpty()) {
                if (start < 0L) start = w.startTimeMs
                end = maxOf(end, w.endTimeMs)
                buf.append(clean)
            }
            if (trailSpace && buf.isNotEmpty()) flush()
        }
        if (buf.isNotEmpty()) flush()
        return out
    }

    private fun refineSlices(slices: List<WordSlice>): List<WordSlice> {
        val expanded = ArrayList<WordSlice>(slices.size + 4)
        for (slice in slices) {
            if (slice.text.length >= 5 && slice.text.any { it.isUnspacedBreakChar() }) {
                val parts = segmentUnspaced(slice.text)
                if (parts.size > 1) {
                    val span = (slice.endMs - slice.startMs).coerceAtLeast(parts.size * 90L)
                    val totalW = parts.sumOf { it.length.coerceAtLeast(1) }.coerceAtLeast(1)
                    var cur = slice.startMs
                    parts.forEachIndexed { idx, p ->
                        val dur = if (idx == parts.lastIndex) (slice.endMs - cur).coerceAtLeast(80L)
                        else ((span * p.length.coerceAtLeast(1)) / totalW).coerceAtLeast(80L)
                        expanded.add(WordSlice(p, cur, (cur + dur).coerceAtLeast(cur + 70L)))
                        cur += dur
                    }
                    continue
                }
            }
            expanded.add(slice)
        }
        val merged = ArrayList<WordSlice>(expanded.size)
        for (slice in expanded) {
            val t = slice.text.trim()
            if (t.isEmpty()) continue
            if (merged.isNotEmpty() && t.all { isPunctuation(it) || isCombiningCodepoint(it.code) }) {
                val prev = merged.removeAt(merged.lastIndex)
                merged.add(prev.copy(text = prev.text + t, endMs = maxOf(prev.endMs, slice.endMs)))
            } else {
                merged.add(slice.copy(text = t))
            }
        }
        return merged
    }

    private fun segmentUnspaced(token: String): List<String> {
        val locale = when {
            token.any { it.code in 0x3040..0x30FF } -> Locale.JAPANESE
            token.any { it.code in 0x0E00..0x0E7F } -> Locale.forLanguageTag("th")
            token.any { it.code in 0x0E80..0x0EFF } -> Locale.forLanguageTag("lo")
            token.any { it.code in 0x1000..0x109F } -> Locale.forLanguageTag("my")
            token.any { it.code in 0x1780..0x17FF } -> Locale.forLanguageTag("km")
            else -> Locale.CHINESE
        }
        val iter = BreakIterator.getWordInstance(locale)
        iter.setText(token)
        val out = mutableListOf<String>()
        var s = iter.first()
        var e = iter.next()
        while (e != BreakIterator.DONE) {
            val part = token.substring(s, e).trim()
            if (part.isNotEmpty()) out.add(part)
            s = e
            e = iter.next()
        }
        val attached = attachOrphanPunctuation(out.ifEmpty { listOf(token) })
        return if (attached.size >= 6 && attached.all { it.length <= 1 }) {
            attached.chunked(2).map { it.joinToString("") }
        } else attached
    }

    private fun attachOrphanPunctuation(tokens: List<String>): List<String> {
        if (tokens.size <= 1) return tokens
        val out = ArrayList<String>(tokens.size)
        for (t in tokens) {
            if (out.isNotEmpty() && t.all { isPunctuation(it) || isCombiningCodepoint(it.code) }) {
                out[out.lastIndex] = out.last() + t
            } else {
                out.add(t)
            }
        }
        return out
    }

    internal fun isRtlDominant(text: String): Boolean {
        var firstRtl: Boolean? = null
        var rtl = 0
        var ltr = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            when (Character.getDirectionality(cp)) {
                Character.DIRECTIONALITY_RIGHT_TO_LEFT,
                Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> {
                    if (firstRtl == null) firstRtl = true
                    rtl++
                }
                Character.DIRECTIONALITY_LEFT_TO_RIGHT -> {
                    if (firstRtl == null) firstRtl = false
                    ltr++
                }
            }
            i += Character.charCount(cp)
        }
        return when {
            rtl == 0 -> false
            firstRtl == true -> true
            else -> rtl * 2 >= rtl + ltr
        }
    }

    private fun normalizeNfc(text: String): String =
        if (text.isEmpty() || Normalizer.isNormalized(text, Normalizer.Form.NFC)) text
        else Normalizer.normalize(text, Normalizer.Form.NFC)

    private fun isCombiningCodepoint(cp: Int): Boolean {
        val type = Character.getType(cp)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
    }

    private fun Char.isUnspacedBreakChar(): Boolean {
        val code = this.code
        return code in 0x3040..0x30FF ||
            code in 0x3400..0x9FFF ||
            code in 0xF900..0xFAFF ||
            code in 0x0E00..0x109F ||
            code in 0x1780..0x17FF
    }

    private fun isPunctuation(ch: Char): Boolean {
        val t = Character.getType(ch)
        return t == Character.OTHER_PUNCTUATION.toInt() ||
            t == Character.END_PUNCTUATION.toInt() ||
            t == Character.START_PUNCTUATION.toInt() ||
            t == Character.DASH_PUNCTUATION.toInt() ||
            t == Character.CONNECTOR_PUNCTUATION.toInt()
    }
}

@Immutable
data class TimelineStaircaseSpan(
    val entryX: Float,
    val exitX: Float,
    val y: Float
)

/**
 * Computes continuous staircase Y coordinate for any horizontal browse X coordinate,
 * matching LTR and RTL progression cleanly across rails and S-curve connectors.
 */
fun sampleTimelineStaircaseY(spans: List<TimelineStaircaseSpan>, worldX: Float): Float {
    if (spans.isEmpty()) return 0f
    if (spans.size == 1) return spans[0].y
    val isRtl = spans.last().exitX < spans.first().entryX
    for (i in spans.indices) {
        val cur = spans[i]
        val minSpan = minOf(cur.entryX, cur.exitX)
        val maxSpan = maxOf(cur.entryX, cur.exitX)
        if (worldX in minSpan..maxSpan) return cur.y
        val next = spans.getOrNull(i + 1) ?: break
        val inGap = if (isRtl) {
            worldX <= cur.exitX && worldX >= next.entryX
        } else {
            worldX >= cur.exitX && worldX <= next.entryX
        }
        if (inGap) {
            val dx = (next.entryX - cur.exitX)
            if (abs(dx) < 0.001f) return next.y
            val t = ((worldX - cur.exitX) / dx).coerceIn(0f, 1f)
            val smooth = t * t * (3f - 2f * t)
            return cur.y + (next.y - cur.y) * smooth
        }
    }
    return if (isRtl) {
        if (worldX > spans.first().entryX) spans.first().y else spans.last().y
    } else {
        if (worldX < spans.first().entryX) spans.first().y else spans.last().y
    }
}

/**
 * Pure frame-level piecewise interpolator mapping playback position [positionMs]
 * onto horizontal word rail fraction and S-curve inter-phrase transition fraction.
 */
object TimelinePlaybackInterpolator {
    fun sample(phrases: List<TimelinePhrase>, positionMs: Long): TimelinePlaybackSample {
        if (phrases.isEmpty()) {
            return TimelinePlaybackSample(0, 0, 0f, 0f, 0f, isLeadInBeforeStart = true)
        }

        val firstStart = phrases.first().startMs
        if (positionMs < firstStart) {
            return TimelinePlaybackSample(
                activePhraseIndex = 0,
                activeWordIndex = 0,
                activeWordFraction = 0f,
                phraseRailFraction = 0f,
                connectorFraction = 0f,
                isLeadInBeforeStart = true
            )
        }

        // Binary search last phrase whose startMs <= positionMs
        var lo = 0
        var hi = phrases.lastIndex
        var activeIdx = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (phrases[mid].startMs <= positionMs) {
                activeIdx = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }

        val phrase = phrases[activeIdx]
        val words = phrase.words
        if (words.isEmpty()) {
            return TimelinePlaybackSample(activeIdx, 0, 0f, 0f, 0f, isLeadInBeforeStart = false)
        }

        val next = phrases.getOrNull(activeIdx + 1)
        val vocalTailEnd = maxOf(words.last().endMs, phrase.endMs)

        // Inter-phrase glide along the S-curve connector once the phrase finishes singing
        if (next != null && next.startMs - vocalTailEnd >= 120L && positionMs >= vocalTailEnd) {
            val gap = (next.startMs - vocalTailEnd).coerceAtLeast(1L)
            val connectorFrac = if (gap <= 1_800L) {
                ((positionMs - vocalTailEnd).toFloat() / gap.toFloat()).coerceIn(0f, 1f)
            } else {
                val restDelay = min(320L, gap / 4L)
                val travelWindow = min(1_600L, gap - restDelay).coerceAtLeast(1L)
                val glideStart = next.startMs - travelWindow
                ((positionMs - glideStart).toFloat() / travelWindow.toFloat()).coerceIn(0f, 1f)
            }
            return TimelinePlaybackSample(
                activePhraseIndex = activeIdx,
                activeWordIndex = words.lastIndex,
                activeWordFraction = 1f,
                phraseRailFraction = 1f,
                connectorFraction = connectorFrac,
                isLeadInBeforeStart = false
            )
        }

        // Inside the phrase: track 1:1 with real audio timing (zero artificial rush)
        var wIdx = 0
        for (i in words.indices) {
            if (words[i].startMs <= positionMs) wIdx = i else break
        }
        val curWord = words[wIdx]
        val nextWordStart = words.getOrNull(wIdx + 1)?.startMs
        val segStart = curWord.startMs
        val segEnd = when {
            nextWordStart != null && nextWordStart > segStart -> nextWordStart
            curWord.endMs > segStart -> curWord.endMs
            else -> segStart + 120L
        }
        val segFrac = ((positionMs - segStart).toFloat() / (segEnd - segStart).coerceAtLeast(1L).toFloat())
            .coerceIn(0f, 1f)

        val wordSingEnd = maxOf(curWord.endMs, curWord.startMs + 80L)
        val activeWordFrac = ((positionMs - curWord.startMs).toFloat() / (wordSingEnd - curWord.startMs).toFloat())
            .coerceIn(0f, 1f)

        // When sequential phrases have zero breath gap, launch S-curve glide across final trailing tail of the last word
        val tailConnFrac = if (next != null &&
            next.startMs - vocalTailEnd < 120L &&
            wIdx == words.lastIndex
        ) {
            // One continuous interval across the vocal tail and the following short gap.
            val duration = (curWord.endMs - curWord.startMs).coerceAtLeast(1L)
            val lead = if (phrase.isInstrumentalGap) min(900L, (duration * 3 / 10).coerceAtLeast(180L))
                else (duration * 28 / 100).coerceAtLeast(1L)
            val start = (min(vocalTailEnd, next.startMs) - lead).coerceAtLeast(curWord.startMs)
            ((positionMs - start).toFloat() / (next.startMs - start).coerceAtLeast(1L)).coerceIn(0f, 1f)
        } else 0f

        val railFrac = when {
            tailConnFrac > 0f -> 1f
            words.size == 1 -> segFrac
            else -> ((wIdx.toFloat() + segFrac) / words.size.toFloat()).coerceIn(0f, 1f)
        }

        return TimelinePlaybackSample(
            activePhraseIndex = activeIdx,
            activeWordIndex = wIdx,
            activeWordFraction = activeWordFrac,
            phraseRailFraction = railFrac,
            connectorFraction = tailConnFrac,
            isLeadInBeforeStart = false
        )
    }
}
