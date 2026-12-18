package com.varun.obsidian.features.player.lyrics.dynamic

/**
 * Keep every unfinished vocal visible, including overlaps spanning multiple rows.
 */
internal fun activeLyricRows(lines: List<DynamicLyricLine>, positionMs: Long): List<Int> {
    val latest = lines.indexOfLast { it.timeMs <= positionMs }
    if (latest < 0) return emptyList()
    return (0..latest).filter { index ->
        val line = lines[index]
        index == latest || (!line.isGap &&
            (line.hasKnownEnd || line.background?.hasKnownEnd == true) &&
            line.timeMs <= positionMs && positionMs < line.endMs)
    }
}
