package com.varun.obsidian.core.music

data class FolderDetails(
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String,
    val tracks: List<SearchResult>,
    val latestRelease: SearchResult? = null,
    val albums: List<SearchResult> = emptyList(),
    val singles: List<SearchResult> = emptyList(),
    val featuredOn: List<SearchResult> = emptyList(),
    val similarArtists: List<SearchResult> = emptyList(),
    val description: String? = null,
    val subscriberCountText: String? = null,
    val monthlyListenerCount: String? = null,
    val viewsText: String? = null
)
