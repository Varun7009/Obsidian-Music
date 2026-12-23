package com.varun.obsidian.features.home

import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.features.home.domain.model.HomeTrack

internal enum class HomeCardAction { LIKED, ARTIST, PLAYLIST, ALBUM, PLAY, NONE }

internal fun homeCardAction(track: HomeTrack): HomeCardAction {
    val id = track.videoId.trim()
    val target = track.browseId?.trim()?.takeIf { it.isNotEmpty() } ?: id
    if (target == "VLLM" || target == "LM") return HomeCardAction.LIKED
    when (track.type) {
        "artist" -> return HomeCardAction.ARTIST
        "playlist", "chart", "podcast" -> return HomeCardAction.PLAYLIST
        "album", "single", "ep" -> return HomeCardAction.ALBUM
    }
    // An explicit, separate browse endpoint takes precedence. In its absence a valid
    // watch ID must not accidentally match one of the broad browse ID prefixes.
    if (target == id && AudioStreamRepository.isValidYouTubeVideoId(id)) return HomeCardAction.PLAY
    return when {
        target.startsWith("UC") || target.startsWith("FEmusic_artist") -> HomeCardAction.ARTIST
        target.startsWith("VL") || target.startsWith("PL") || target.startsWith("RDAMPL") || target.startsWith("MPSP") -> HomeCardAction.PLAYLIST
        target.startsWith("MPRE") || target.startsWith("OLAK") -> HomeCardAction.ALBUM
        id.isNotBlank() -> HomeCardAction.PLAY
        else -> HomeCardAction.NONE
    }
}
