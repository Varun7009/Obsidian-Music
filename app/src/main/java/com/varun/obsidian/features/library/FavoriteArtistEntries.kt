package com.varun.obsidian.features.library

import com.varun.obsidian.core.data.local.PlaylistEntity
import com.varun.obsidian.core.data.repository.PlaylistRepository

internal fun favoriteArtistKey(item: PlaylistEntity): String? =
    item.spotifyPlaylistId?.takeIf { it.startsWith(PlaylistRepository.ARTIST_FAVORITE_PREFIX) }
        ?.removePrefix(PlaylistRepository.ARTIST_FAVORITE_PREFIX)?.trim()?.takeIf { it.isNotBlank() }

internal fun isFavoriteArtistEntry(item: PlaylistEntity): Boolean = favoriteArtistKey(item) != null

internal fun favoriteArtistTitle(item: PlaylistEntity): String =
    item.name.removeSuffix(" (Artist)").ifBlank { item.name }

internal fun favoriteArtistEntries(items: List<PlaylistEntity>): List<PlaylistEntity> =
    items.filter(::isFavoriteArtistEntry).distinctBy(::favoriteArtistKey)
        .sortedBy { favoriteArtistTitle(it).lowercase() }
