package com.varun.obsidian.features.player.fluid.parser

import com.varun.obsidian.core.music.hasComplexScript
import com.varun.obsidian.features.player.fluid.RenderConfig
import com.varun.obsidian.features.player.fluid.models.Letter
import com.varun.obsidian.features.player.fluid.models.Line
import com.varun.obsidian.features.player.fluid.models.Word

/**
 * Splits sufficiently long syllables into per-letter timings for the "held word"
 * This runs at render time (not parse time) because letter capability depends on the
 * active [RenderConfig] (thresholds differ per quality mode) and on whether romanized
 * text is currently displayed (letters are split over the *displayed* string).
 */
object LetterSynthesizer {

    /**
     * @param romanized when true, letters are split over each word's romanized text (if present).
     */
    fun apply(lines: List<Line>, config: RenderConfig, romanized: Boolean): List<Line> {
        return lines.map { line ->
            if (line.isInterlude || line.isSongwriter) {
                line
            } else {
                line.copy(words = line.words.map { synthesize(it, config, romanized) })
            }
        }
    }

    private fun synthesize(word: Word, config: RenderConfig, romanized: Boolean): Word {
        val display = if (romanized) (word.romanizedText ?: word.text) else word.text
        val len = display.length

        // Reference (IsLetterCapable.ts) has no lower length bound — even a single-character
        // held word (e.g. "I", "oh") gets the letter treatment if held long enough.
        // Complex scripts (Hindi, Bengali, Tamil, Thai, Arabic, etc.) cannot be split into
        // individual characters as doing so breaks HarfBuzz ligatures and causes dotted circles (◌).
        val capable = config.lettersEnabled &&
            word.duration >= config.letterDurationThresholdMs &&
            len in 1..config.letterMaxLength &&
            !RtlDetector.isRtl(display) &&
            !display.hasComplexScript()

        if (!capable) {
            return if (word.isLetterGroup) word.copy(isLetterGroup = false, letters = emptyList()) else word
        }

        // Emphasized word timing subtractions: the emphasized WORD's own window is shrunk too,
        // not just the letters — normal mode trims 250ms off the tail (the "breather"); simple
        // mode nudges the window by {Start:-21, End:-40} (i.e. +21ms/+40ms).
        val subStartMs = if (config.isSimple) -21L else 0L
        val subEndMs = if (config.isSimple) -40L else 250L
        val windowStart = word.startMs - subStartMs
        val windowEnd = (word.endMs - subEndMs).coerceAtLeast(windowStart + 1L)
        val span = (windowEnd - windowStart).toFloat() / len

        // Every character — including punctuation — is split into its own timed letter and
        // animated identically, with no exclusion for punctuation.
        val letters = display.mapIndexed { i, ch ->
            Letter(
                char = ch.toString(),
                startMs = windowStart + (i * span).toLong(),
                endMs = windowStart + ((i + 1) * span).toLong(),
            )
        }
        return word.copy(startMs = windowStart, endMs = windowEnd, isLetterGroup = true, letters = letters)
    }
}
