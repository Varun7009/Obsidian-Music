package com.varun.obsidian.features.player.lyrics.dynamic

internal const val MIN_GAP_MS = 4_000L

/**
 * Injects blank lines for instrumental breaks, allowing the 3-dot
 * pulsing break animation to count down into the next verse.
 */
internal fun List<DynamicLyricLine>.withInstrumentalGaps(): List<DynamicLyricLine> {
    if (isEmpty()) return this
    val out = ArrayList<DynamicLyricLine>(size + 4)
    // Intro gap if singing starts after 4 seconds
    if (first().timeMs >= MIN_GAP_MS) out += DynamicLyricLine(0L, "")
    forEachIndexed { index, line ->
        out += line
        val next = getOrNull(index + 1) ?: return@forEachIndexed
        if (!line.hasKnownEnd) return@forEachIndexed
        val silence = next.timeMs - line.endMs
        if (silence >= MIN_GAP_MS && line.endMs > line.timeMs) {
            out += DynamicLyricLine(line.endMs, "")
        }
    }
    return out
}
