package com.varun.obsidian.features.player.lyrics.dynamic

import com.varun.obsidian.core.music.LyricLine as ObsidianLyricLine

/**
 * Which side of the panel a line is sung from (duet alignment).
 */
enum class DynamicLyricAlignment { Start, End }

data class DynamicLyricSyllable(
    val startMs: Long,
    val endMs: Long,
    val startChar: Int,
    val endChar: Int,
) {
    companion object {
        fun normalized(parts: List<DynamicLyricSyllable>, length: Int): List<DynamicLyricSyllable> {
            val usable = parts
                .filter { it.endChar > it.startChar && it.startChar < length }
                .sortedBy { it.startChar }
            if (usable.size < 2) return emptyList()
            return usable.mapIndexed { index, part ->
                DynamicLyricSyllable(
                    startMs = part.startMs,
                    endMs = maxOf(part.startMs, part.endMs),
                    startChar = if (index == 0) 0 else part.startChar,
                    endChar = usable.getOrNull(index + 1)?.startChar ?: length,
                )
            }
        }
    }
}

/**
 * One word of a line, with the stretch of the song it is sung over.
 */
data class DynamicLyricWord(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val syllables: List<DynamicLyricSyllable> = emptyList(),
) {
    /**
     * How many of [text]'s characters have been sung at [positionMs], as a fraction.
     */
    fun charsSungAt(positionMs: Long): Float {
        if (positionMs <= startMs) return 0f
        if (positionMs >= endMs) return text.length.toFloat()
        if (syllables.isEmpty()) {
            val span = (endMs - startMs).coerceAtLeast(1L)
            return (positionMs - startMs).toFloat() / span * text.length
        }
        for (syllable in syllables) {
            if (positionMs < syllable.startMs) return syllable.startChar.toFloat()
            if (positionMs < syllable.endMs) {
                val span = (syllable.endMs - syllable.startMs).coerceAtLeast(1L)
                val through = (positionMs - syllable.startMs).toFloat() / span
                return syllable.startChar + through * (syllable.endChar - syllable.startChar)
            }
        }
        return text.length.toFloat()
    }
}

/**
 * One synchronized line rendered in swept lyric style.
 */
data class DynamicLyricLine(
    val timeMs: Long,
    val text: String,
    val words: List<DynamicLyricWord> = emptyList(),
    val sungUntilMs: Long? = null,
    val background: DynamicLyricLine? = null,
    val alignment: DynamicLyricAlignment = DynamicLyricAlignment.Start,
    val timingSource: DynamicLyricLine? = null,
    val wordsAreSynthetic: Boolean = false,
) {
    val isGap: Boolean get() = text.isEmpty()
    val isWordSynced: Boolean get() = words.isNotEmpty() && !wordsAreSynthetic

    val wordSpans: List<IntRange> by lazy(LazyThreadSafetyMode.NONE) {
        var offset = 0
        words.map { word ->
            val rawText = word.text
            val trimmed = rawText.trim()
            val match = if (trimmed.isNotEmpty()) {
                val exactIdx = text.indexOf(rawText, offset)
                if (exactIdx >= 0) {
                    val leadWs = rawText.length - rawText.trimStart().length
                    val trailWs = rawText.length - rawText.trimEnd().length
                    val s = exactIdx + leadWs
                    val e = exactIdx + rawText.length - trailWs
                    offset = exactIdx + rawText.length
                    s until maxOf(s, e)
                } else {
                    val trimIdx = text.indexOf(trimmed, offset)
                    if (trimIdx >= 0) {
                        offset = trimIdx + trimmed.length
                        trimIdx until (trimIdx + trimmed.length)
                    } else {
                        val s = offset.coerceAtMost(text.length)
                        s until s
                    }
                }
            } else {
                val s = offset.coerceAtMost(text.length)
                s until s
            }
            match
        }
    }

    val sweepSpans: List<IntRange> by lazy(LazyThreadSafetyMode.NONE) {
        words.flatMapIndexed { index, word ->
            val span = wordSpans.getOrNull(index) ?: (0 until word.text.length)
            if (span.first > span.last) {
                emptyList()
            } else if (word.syllables.isEmpty()) {
                listOf(span)
            } else {
                word.syllables.map { (span.first + it.startChar) until (span.first + it.endChar) }
            }
        }
    }

    fun isLifted(positionMs: Long): Boolean {
        val first = words.firstOrNull() ?: return false
        if (positionMs <= first.startMs) return false
        return positionMs < words.last().endMs + RISE_MS || isGrowing(positionMs)
    }

    /**
     * Whether ANY word glow envelope is active on this line at [positionMs].
     */
    fun hasActiveWordGlow(positionMs: Long): Boolean {
        val first = words.firstOrNull() ?: return false
        if (positionMs < first.startMs - WORD_GLOW_LEAD_MS) return false
        return positionMs <= words.last().endMs + WORD_GLOW_TAIL_MS || isGrowing(positionMs)
    }

    /**
     * Smooth [0..1] luminous glow intensity for word [index] at [positionMs].
     * Unlike [GrowingWord] (which only blooms long-held notes), this lights EVERY
     * word gently as it is sung, creating a continuous Apple Music-style glow wave.
     */
    fun wordGlowIntensity(index: Int, positionMs: Long): Float {
        val word = words.getOrNull(index) ?: return 0f
        val start = word.startMs - WORD_GLOW_LEAD_MS
        val end = maxOf(word.endMs, word.startMs + WORD_GLOW_MIN_HOLD_MS)
        val tailEnd = end + WORD_GLOW_TAIL_MS
        if (positionMs <= start || positionMs >= tailEnd) return 0f
        val dur = (end - start).coerceAtLeast(1L).toFloat()
        val attackMs = minOf(WORD_GLOW_ATTACK_MS, dur * 0.45f).coerceAtLeast(40f)
        val attack = ((positionMs - start) / attackMs).coerceIn(0f, 1f)
        val release = (1f - (positionMs - end) / WORD_GLOW_TAIL_MS.toFloat()).coerceIn(0f, 1f)
        val weight = liftHeight(word)
        return (0.45f + 0.55f * weight) * smooth(minOf(attack, release))
    }

    val animatesFromMs: Long by lazy(LazyThreadSafetyMode.NONE) {
        minOf(timeMs, words.firstOrNull()?.startMs ?: timeMs)
    }

    val animatesUntilMs: Long by lazy(LazyThreadSafetyMode.NONE) {
        val settled = words.lastOrNull()?.let { it.endMs + maxOf(RISE_MS.toLong(), WORD_GLOW_TAIL_MS) } ?: endMs
        val grown = growingWords.maxOfOrNull { it.restsAtMs } ?: Long.MIN_VALUE
        maxOf(endMs, settled, grown)
    }

    fun wordLift(index: Int, positionMs: Long): Float {
        val word = words.getOrNull(index) ?: return 0f
        val riseMs = (word.endMs - word.startMs).toFloat().coerceIn(RISE_MIN_MS, RISE_MS)
        val rising = ((positionMs - word.startMs) / riseMs).coerceIn(0f, 1f)
        val falling = (1f - (positionMs - word.endMs) / RISE_MS).coerceIn(0f, 1f)
        return liftHeight(word) * smooth(minOf(rising, falling))
    }

    /**
     * Smooth forward "toward-user" scale factor for word [index] at [positionMs].
     * Gently pops each sung word forward (1.0 -> ~1.045–1.06) as the highlight moves
     * across it, then settles seamlessly back to 1.0 as the highlight leaves.
     */
    fun wordPopScale(index: Int, positionMs: Long): Float {
        val word = words.getOrNull(index) ?: return 1f
        val start = word.startMs - WORD_POP_LEAD_MS
        val end = maxOf(word.endMs, word.startMs + WORD_POP_MIN_HOLD_MS)
        val tailEnd = end + WORD_POP_RELEASE_MS
        if (positionMs <= start || positionMs >= tailEnd) return 1f
        val dur = (end - start).coerceAtLeast(1L).toFloat()
        val attackMs = minOf(WORD_POP_ATTACK_MS, dur * 0.45f).coerceAtLeast(50f)
        val attack = ((positionMs - start) / attackMs).coerceIn(0f, 1f)
        val release = (1f - (positionMs - end) / WORD_POP_RELEASE_MS.toFloat()).coerceIn(0f, 1f)
        val envelope = smooth(minOf(attack, release))
        val weight = liftHeight(word)
        return 1f + (WORD_POP_MIN_BOOST + WORD_POP_RANGE_BOOST * weight) * envelope
    }

    val hasKnownEnd: Boolean get() = words.isNotEmpty() || sungUntilMs != null

    val endMs: Long
        get() {
            val lead = words.lastOrNull()?.endMs ?: sungUntilMs ?: timeMs
            return maxOf(lead, background?.endMs ?: lead)
        }

    fun revealedChars(positionMs: Long): Float {
        timingSource?.let { source ->
            if (source.text.isEmpty()) return 0f
            return (source.revealedChars(positionMs) / source.text.length)
                .coerceIn(0f, 1f) * text.length
        }
        if (words.isEmpty()) return if (positionMs >= timeMs) text.length.toFloat() else 0f
        words.forEachIndexed { index, word ->
            val span = wordSpans.getOrNull(index) ?: return@forEachIndexed
            val start = span.first
            val end = (span.last + 1).coerceAtLeast(start)
            if (end <= start) return@forEachIndexed
            if (positionMs < word.startMs) return start.toFloat()
            if (positionMs < word.endMs) {
                val frac = (word.charsSungAt(positionMs) / word.text.length.coerceAtLeast(1)).coerceIn(0f, 1f)
                return start + frac * (end - start)
            }
            val next = words.getOrNull(index + 1)
            val nextSpan = wordSpans.getOrNull(index + 1)
            if (next != null && nextSpan != null && positionMs < next.startMs) {
                val gapStart = nextSpan.first.coerceAtLeast(end)
                val pause = (next.startMs - word.endMs).coerceAtLeast(1L)
                val through = (positionMs - word.endMs).toFloat() / pause
                return end + through * (gapStart - end)
            }
        }
        return text.length.toFloat()
    }

    fun wordFall(index: Int, positionMs: Long): Float {
        val word = words.getOrNull(index) ?: return 0f
        val falling = (1f - (positionMs - word.endMs) / RISE_MS).coerceIn(0f, 1f)
        return liftHeight(word) * smooth(falling)
    }

    val growingWords: List<GrowingWord> by lazy(LazyThreadSafetyMode.NONE) {
        words.mapIndexedNotNull { index, word ->
            if (word.canGrow()) GrowingWord(index, word) else null
        }
    }

    fun growingAt(index: Int): GrowingWord? =
        growingWords.firstOrNull { it.index == index }

    fun isGrowing(positionMs: Long): Boolean = growingWords.any {
        positionMs >= it.startMs && positionMs <= it.restsAtMs
    }
}

/**
 * One word held long enough to be animated a letter at a time with glowing halo.
 */
class GrowingWord internal constructor(
    val index: Int,
    word: DynamicLyricWord,
) {
    val startMs: Long = word.startMs
    val endMs: Long = word.endMs

    private val chars: Int = word.text.length
    private val scalePeak = FloatArray(chars)
    private val shiftPeak = FloatArray(chars)
    private val risePeak = FloatArray(chars)
    private val bloomPeak = FloatArray(chars)

    val restsAtMs: Long

    init {
        val held = (endMs - startMs).coerceAtLeast(1L).toFloat()
        val earned = ((held - GROW_RAMP_MIN_MS) / (GROW_RAMP_MAX_MS - GROW_RAMP_MIN_MS))
            .coerceIn(0f, 1f)
            .let { it * it * it }
        val decay = decayRate(chars, held)
        val bloomPace = minOf(GROW_BLOOM_PACE_MAX, held / GROW_BLOOM_PACE_MS)
        val bloomSpread = when {
            chars <= 3 -> GROW_BLOOM_SHORT
            chars >= 6 -> GROW_BLOOM_LONG
            else -> 1f
        }
        val base = if (chars <= 3) GROW_BASE_SHORT else GROW_BASE_LONG
        val liftPace = (held / GROW_LIFT_PACE_MS).coerceIn(GROW_LIFT_FLOOR, 1f)

        for (i in 0 until chars) {
            val place = if (chars > 1) i.toFloat() / (chars - 1) else 0f
            val reach = earned * (1f - place * decay)
            val scale = 1f + base + reach * GROW_SCALE_RANGE
            scalePeak[i] = scale * GROW_SCALE_TRIM
            bloomPeak[i] = (GROW_BLOOM_FLOOR + reach * GROW_BLOOM_RANGE) * bloomPace * bloomSpread
            risePeak[i] = ((scale - 1f) / GROW_SCALE_CEILING) * liftPace
            val centre = (i + 0.5f) / chars
            shiftPeak[i] = (centre - 0.5f) * 2f * (scale - 1f) * GROW_SHIFT_EM * GROW_SCALE_TRIM
        }

        val last = (chars - 1).coerceAtLeast(0) * GROW_STAGGER + GROW_SPAN
        restsAtMs = startMs + (held * last).toLong()
    }

    fun sampleInto(charIndex: Int, positionMs: Long, into: CharGrowth) {
        val span = (endMs - startMs).coerceAtLeast(1L).toFloat()
        val elapsed = positionMs - startMs - charIndex * span * GROW_STAGGER
        val phase = (elapsed / (span * GROW_SPAN)).coerceIn(0f, 1f)
        val peakScale = scalePeak.getOrElse(charIndex) { 1f }
        when {
            phase < GROW_IN -> {
                val t = smooth(phase / GROW_IN)
                into.scale = 1f + (peakScale - 1f) * t
                into.shift = shiftPeak.getOrElse(charIndex) { 0f } * t
                into.rise = risePeak.getOrElse(charIndex) { 0f } * t
                into.bloom = bloomPeak.getOrElse(charIndex) { 0f } * t
            }
            phase < GROW_HOLD -> {
                into.scale = peakScale
                into.shift = shiftPeak.getOrElse(charIndex) { 0f }
                into.rise = risePeak.getOrElse(charIndex) { 0f }
                into.bloom = bloomPeak.getOrElse(charIndex) { 0f }
            }
            phase < GROW_OUT -> {
                val t = smooth((phase - GROW_HOLD) / (GROW_OUT - GROW_HOLD))
                val rPeak = risePeak.getOrElse(charIndex) { 0f }
                val sPeak = shiftPeak.getOrElse(charIndex) { 0f }
                val bPeak = bloomPeak.getOrElse(charIndex) { 0f }
                into.scale = peakScale + (1f - peakScale) * t
                into.shift = sPeak * (1f - t)
                into.rise = rPeak + (GROW_REST - rPeak) * t
                into.bloom = bPeak * (1f - t)
            }
            else -> {
                into.scale = 1f
                into.shift = 0f
                into.rise = GROW_REST
                into.bloom = 0f
            }
        }
    }
}

class CharGrowth {
    var scale: Float = 1f
    var shift: Float = 0f
    var rise: Float = 0f
    var bloom: Float = 0f
}

private const val RISE_MS = 650f
private const val RISE_MIN_MS = 220f
private const val LIFT_QUICK_MS = 140f
private const val LIFT_HELD_MS = 820f
private const val LIFT_FLOOR = 0.30f

private const val WORD_GLOW_LEAD_MS = 60L
private const val WORD_GLOW_ATTACK_MS = 160f
private const val WORD_GLOW_MIN_HOLD_MS = 160L
private const val WORD_GLOW_TAIL_MS = 520L

private const val WORD_POP_LEAD_MS = 40L
private const val WORD_POP_ATTACK_MS = 150f
private const val WORD_POP_MIN_HOLD_MS = 150L
private const val WORD_POP_RELEASE_MS = 380L
private const val WORD_POP_MIN_BOOST = 0.028f
private const val WORD_POP_RANGE_BOOST = 0.032f

private fun liftHeight(word: DynamicLyricWord): Float {
    val held = (word.endMs - word.startMs).toFloat()
    val through = ((held - LIFT_QUICK_MS) / (LIFT_HELD_MS - LIFT_QUICK_MS)).coerceIn(0f, 1f)
    return LIFT_FLOOR + (1f - LIFT_FLOOR) * smooth(through)
}

private fun smooth(fraction: Float) = fraction * fraction * (3f - 2f * fraction)

private fun DynamicLyricWord.canGrow(): Boolean {
    val length = text.length
    if (length == 0 || length > GROW_MAX_CHARS) return false
    if ('-' in text || text.any { it.isBlockScript() || it.isJoinedScript() }) return false
    val held = endMs - startMs
    return when {
        length == 1 -> held >= GROW_MIN_SOLO_MS
        length <= 3 -> held >= GROW_MIN_SHORT_MS + (length - 2) * GROW_SHORT_STEP_MS
        length == 4 -> held >= GROW_MIN_FOUR_MS
        else -> held >= GROW_MIN_LONG_MS && held >= length * GROW_MS_PER_CHAR
    }
}

private fun decayRate(length: Int, heldMs: Float): Float {
    val long = length > GROW_DECAY_LONG_CHARS
    val quick = heldMs < GROW_DECAY_QUICK_MS
    if (!long && !quick) return 0f
    var strength = 0f
    if (long) {
        strength += minOf((length - GROW_DECAY_LONG_CHARS) / 5f, 1f) * GROW_DECAY_LONG
    }
    if (quick) {
        val short = maxOf(0f, 1f - (heldMs - GROW_DECAY_QUICK_FLOOR_MS) / 400f)
        strength += short * if (length > 3) GROW_DECAY_QUICK else GROW_DECAY_QUICK_TINY
    }
    return minOf(strength, GROW_DECAY_MAX)
}

private fun Char.isBlockScript(): Boolean =
    this in '一'..'鿿' || this in '぀'..'ゟ' ||
        this in '゠'..'ヿ' || this in '가'..'힯'

private fun Char.isJoinedScript(): Boolean =
    this in '֐'..'ࣿ'

private const val GROW_MAX_CHARS = 9
private const val GROW_MIN_SOLO_MS = 750L
private const val GROW_MIN_SHORT_MS = 900L
private const val GROW_SHORT_STEP_MS = 110L
private const val GROW_MIN_FOUR_MS = 850L
private const val GROW_MIN_LONG_MS = 800L
private const val GROW_MS_PER_CHAR = 135L

private const val GROW_DECAY_LONG_CHARS = 5
private const val GROW_DECAY_QUICK_MS = 1_200f
private const val GROW_DECAY_QUICK_FLOOR_MS = 800f
private const val GROW_DECAY_LONG = 0.4f
private const val GROW_DECAY_QUICK = 0.3f
private const val GROW_DECAY_QUICK_TINY = 0.1f
private const val GROW_DECAY_MAX = 0.7f

private const val GROW_STAGGER = 0.09f
private const val GROW_SPAN = 1.5f
private const val GROW_IN = 0.25f
private const val GROW_HOLD = 0.30f
private const val GROW_OUT = 0.75f
private const val GROW_REST = 1f
private const val GROW_RAMP_MIN_MS = 400f
private const val GROW_RAMP_MAX_MS = 3_000f
private const val GROW_BASE_SHORT = 0.05f
private const val GROW_BASE_LONG = 0.04f
private const val GROW_SCALE_RANGE = 0.08f
private const val GROW_SCALE_CEILING = 0.1f
private const val GROW_SCALE_TRIM = 0.98f
private const val GROW_SHIFT_EM = 25f / 34f
private const val GROW_BLOOM_FLOOR = 0.35f
private const val GROW_BLOOM_RANGE = 0.45f
private const val GROW_BLOOM_PACE_MS = 1_500f
private const val GROW_BLOOM_PACE_MAX = 1.1f
private const val GROW_BLOOM_SHORT = 0.85f
private const val GROW_BLOOM_LONG = 1.1f
private const val GROW_LIFT_PACE_MS = 2_000f
private const val GROW_LIFT_FLOOR = 0.3f

/**
 * Converts [ObsidianLyricLine] list to [DynamicLyricLine] list.
 */
fun List<ObsidianLyricLine>.toDynamicLyricLines(): List<DynamicLyricLine> {
    if (isEmpty()) return emptyList()
    return map { obs ->
        val dynamicWords = if (obs.wordsAreSynthetic) {
            emptyList()
        } else {
            obs.words
                .filter { it.text.isNotBlank() }
                .map { w ->
                    DynamicLyricWord(
                        startMs = w.startTimeMs,
                        endMs = maxOf(w.endTimeMs, w.startTimeMs),
                        text = w.text,
                    )
                }
        }
        DynamicLyricLine(
            timeMs = obs.startTimeMs,
            text = obs.text,
            words = dynamicWords,
            sungUntilMs = obs.endTimeMs.takeIf { it > obs.startTimeMs },
            background = obs.background?.let { bg ->
                val bgWords = if (bg.wordsAreSynthetic) {
                    emptyList()
                } else {
                    bg.words
                        .filter { it.text.isNotBlank() }
                        .map { w ->
                            DynamicLyricWord(
                                startMs = w.startTimeMs,
                                endMs = maxOf(w.endTimeMs, w.startTimeMs),
                                text = w.text,
                            )
                        }
                }
                DynamicLyricLine(
                    timeMs = bg.startTimeMs,
                    text = bg.text,
                    words = bgWords,
                    sungUntilMs = bg.endTimeMs.takeIf { it > bg.startTimeMs },
                    background = null,
                    alignment = DynamicLyricAlignment.End,
                    wordsAreSynthetic = bg.wordsAreSynthetic,
                )
            },
            alignment = if (obs.isBackground) DynamicLyricAlignment.End else DynamicLyricAlignment.Start,
            wordsAreSynthetic = obs.wordsAreSynthetic,
        )
    }
}
