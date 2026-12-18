package com.varun.obsidian.core.music.lyrics

/** What the current track's provider picker already knows without another request. */
enum class LyricsProviderState {
    NOT_FETCHED,
    FETCHING,
    FOUND,
    NOT_FOUND,
    UNAVAILABLE,
}
