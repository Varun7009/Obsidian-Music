package com.varun.obsidian.core.music

/**
 * A mood or genre category button and the exact browse request that it represents.
 * Matches Obsidian's MoodGenre structure.
 */
data class MoodGenre(
    val title: String,
    val browseId: String,
    val params: String?,
    /** First real cover from the category's playlist shelves, loaded in the background. */
    val thumbnailUrl: String? = null,
    /** YouTube Music's own stripe colour for the button, as ARGB; null when the button carries none. */
    val stripeColor: Long? = null
)

/** One server-defined group of mood/genre buttons shown on Explore / Browse Categories. */
data class MoodGenreSection(
    val title: String,
    val items: List<MoodGenre>
)
