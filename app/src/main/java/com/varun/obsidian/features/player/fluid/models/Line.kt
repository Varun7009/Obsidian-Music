package com.varun.obsidian.features.player.fluid.models

/**
 * Represents a full line of lyrics composed of multiple [Word]s.
 */
data class Line(
    /** The list of words that make up this line. */
    val words: List<Word>,
    /** The official start time of the line in milliseconds. */
    val startMs: Long,
    /** Optional identifier for the singer (agent). */
    val agent: String? = null,
    /** If true, this is a background vocal line. */
    val isBackground: Boolean = false,
    /** If true, the line should be aligned to the opposite side (e.g., right-aligned for harmonies). */
    val oppositeAligned: Boolean = false,
    /** If true, this line contains songwriter information rather than lyrics. */
    val isSongwriter: Boolean = false,
    /** If true, this line represents an instrumental interlude. */
    val isInterlude: Boolean = false,
    /** Explicit end time for interludes, as they might not have words. */
    val interludeEndMs: Long = -1L,
    /** Reserved for a future translation feature; not yet displayed. */
    val translatedText: String? = null,
    /**
     * Whole-line romanization fallback (e.g. from an inline `<span ttm:role="x-roman">`),
     * captured when the per-word transliteration metadata doesn't cover this line. Not
     * currently rendered — per-word [Word.romanizedText] (metadata-derived or on-device) is
     * used for display; this is reserved for a future line-level fallback path.
     */
    val romanizedFull: String? = null,
) {
    /** 
     * The end time of the line. 
     * For interludes, it uses [interludeEndMs]. 
     * Otherwise, it uses the end time of the last word. 
     */
    val endMs: Long
        get() = if (isInterlude && interludeEndMs > 0) interludeEndMs else words.lastOrNull()?.endMs ?: startMs

    /** The duration of the entire line in milliseconds, guaranteed to be at least 1ms. */
    val duration: Long
        get() = (endMs - startMs).coerceAtLeast(1)
}
