package com.varun.obsidian.features.home.domain.model

import androidx.compose.runtime.Immutable
import com.varun.obsidian.core.music.Chip

@Immutable
data class HomeShelf(
    val id: String,
    val title: String,
    val tracks: List<HomeTrack>,
    val subtitle: String = ""
)

@Immutable
data class HomeTrack(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String,
    val durationSeconds: Int,
    val isOfficial: Boolean,
    val type: String,
    val browseId: String? = null
)

@Immutable
data class HomeFeedResult(
    val shelves: List<HomeShelf>,
    val continuationToken: String? = null,
    val chips: List<Chip> = emptyList()
)
