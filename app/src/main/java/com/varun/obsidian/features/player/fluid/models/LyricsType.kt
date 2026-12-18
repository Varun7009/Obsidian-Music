package com.varun.obsidian.features.player.fluid.models

/**
 * The synchronization granularity of a parsed lyrics document, mirroring the

 * - [Syllable]: word/syllable-timed karaoke (full per-word gradient wipe + springs).
 * - [Line]: line-timed; the whole line fills as one gradient sweep.
 * - [Static]: unsynced text; rendered as a plain, non-interactive list.
 */
enum class LyricsType {
    Syllable,
    Line,
    Static,
}
