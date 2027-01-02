package com.varun.obsidian.features.profile

import com.varun.obsidian.core.utils.ObsidianLog
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.varun.obsidian.core.data.local.PlaylistEntity
import com.varun.obsidian.core.data.repository.PlaylistRepository
import com.varun.obsidian.core.data.repository.SpotifyRepository
import com.varun.obsidian.core.data.repository.YouTubePlaylistRepository
import com.varun.obsidian.core.music.SearchResult
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

import com.varun.obsidian.core.playback.PlaybackController
import com.varun.obsidian.core.data.local.UserPreferencesManager

sealed class UiState<out T> {
    object Idle : UiState<Nothing>()
    object Loading : UiState<Nothing>()
    data class Success<out T>(val data: T) : UiState<T>()
    data class Error(val message: String) : UiState<Nothing>()
}

@HiltViewModel
class SpotifyIntegrationViewModel @Inject constructor(
    private val spotifyRepository: SpotifyRepository,
    private val youTubePlaylistRepository: YouTubePlaylistRepository,
    private val playlistRepository: PlaylistRepository,
    val userPreferencesManager: UserPreferencesManager,
    val playbackController: PlaybackController,
    val backupManager: com.varun.obsidian.core.data.AppDataBackupManager,
    val discordRpcManager: com.varun.obsidian.core.social.discord.DiscordRpcManager,
    val listenTogetherManager: com.varun.obsidian.core.social.listentogether.ListenTogetherManager,
) : ViewModel() {

    val playlists: StateFlow<List<PlaylistEntity>> = playlistRepository.onlinePlaylists
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _pendingTrackForPlaylist = MutableStateFlow<SearchResult?>(null)
    val pendingTrackForPlaylist: StateFlow<SearchResult?> = _pendingTrackForPlaylist.asStateFlow()

    fun dismissPendingImportedTrack() {
        _pendingTrackForPlaylist.value = null
    }

    fun confirmAddImportedTrack(
        playlist: PlaylistEntity,
        onResult: (String) -> Unit = {}
    ) {
        val track = _pendingTrackForPlaylist.value ?: return
        _pendingTrackForPlaylist.value = null
        viewModelScope.launch {
            try {
                val added = playlistRepository.addTrackToPlaylist(playlist.id, track)
                val msg = if (added) {
                    "Added '${track.title}' to '${playlist.name}'"
                } else {
                    "'${track.title}' is already in '${playlist.name}'"
                }
                onResult(msg)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                onResult(e.message ?: "Failed to add song to '${playlist.name}'")
            }
        }
    }

    fun createPlaylistAndAddImportedTrack(
        name: String,
        onResult: (String) -> Unit = {}
    ) {
        val cleanName = name.trim()
        if (cleanName.isBlank()) return
        val track = _pendingTrackForPlaylist.value ?: return
        _pendingTrackForPlaylist.value = null
        viewModelScope.launch {
            try {
                val id = playlistRepository.createPlaylist(cleanName)
                if (id > 0L) {
                    playlistRepository.addTrackToPlaylist(id, track)
                    onResult("Added '${track.title}' to '$cleanName'")
                } else {
                    onResult("Could not create playlist '$cleanName'")
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                onResult(e.message ?: "Failed to add song to '$cleanName'")
            }
        }
    }

    // ── Tab Selection (0 = Spotify, 1 = YouTube Music) ────────────────────────
    private val _selectedIntegrationTab = MutableStateFlow(0)
    val selectedIntegrationTab: StateFlow<Int> = _selectedIntegrationTab.asStateFlow()

    fun selectIntegrationTab(index: Int) {
        _selectedIntegrationTab.value = index
    }

    // ── Spotify State ────────────────────────────────────────────────────────
    private val _linkImportState = MutableStateFlow<UiState<Unit>>(UiState.Idle)
    val linkImportState: StateFlow<UiState<Unit>> = _linkImportState.asStateFlow()

    private val _importUrl = MutableStateFlow("")
    val importUrl: StateFlow<String> = _importUrl.asStateFlow()

    fun updateImportUrl(url: String) {
        _importUrl.value = url
        // Auto-detect YouTube / YouTube Music link if pasted in Spotify tab
        val trimmed = url.trim()
        if (trimmed.contains("youtube.com", ignoreCase = true) ||
            trimmed.contains("youtu.be", ignoreCase = true)
        ) {
            _ytImportUrl.value = url
            _importUrl.value = ""
            _selectedIntegrationTab.value = 1
        }
    }

    fun clearImportUrl() {
        _importUrl.value = ""
    }

    fun resetLinkImportState() {
        _linkImportState.value = UiState.Idle
    }

    fun quickImport(url: String? = null) {
        val targetUrl = (url ?: _importUrl.value).trim()
        if (targetUrl.isBlank()) {
            _linkImportState.value = UiState.Error("Please enter a valid Spotify link.")
            return
        }

        // Auto-reroute to YouTube import if a YouTube link was passed
        if (Regex("""^(?:https?://)?(?:[\w-]+\.)?(?:youtube\.com|youtu\.be)/""", RegexOption.IGNORE_CASE).containsMatchIn(targetUrl)
        ) {
            quickImportYouTube(targetUrl)
            return
        }

        viewModelScope.launch {
            _linkImportState.value = UiState.Loading
            _importUrl.value = ""
            try {
                val target = com.varun.obsidian.core.data.repository.SpotifyScraper.resolveTarget(targetUrl)
                    ?: if (targetUrl.length == 22 && targetUrl.matches(Regex("[a-zA-Z0-9]+"))) {
                        com.varun.obsidian.core.data.repository.SpotifyTarget(
                            com.varun.obsidian.core.data.repository.SpotifyEntityType.PLAYLIST,
                            targetUrl,
                            "https://open.spotify.com/playlist/$targetUrl"
                        )
                    } else null

                if (target == null) {
                    _linkImportState.value = UiState.Error("Could not extract a valid Spotify Playlist, Album, or Track link.")
                    return@launch
                }

                if (target.type == com.varun.obsidian.core.data.repository.SpotifyEntityType.TRACK) {
                    val matched = spotifyRepository.resolveSingleSpotifyTrack(target)
                    playlistRepository.ensureLikedSongsPlaylist()
                    _pendingTrackForPlaylist.value = matched
                    _linkImportState.value = UiState.Idle
                } else {
                    spotifyRepository.importSpotify(target.canonicalUrl)
                    _linkImportState.value = UiState.Success(Unit)
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                com.varun.obsidian.core.utils.ObsidianLog.w("Obsidian", "Spotify import failed", e)
                _linkImportState.value = UiState.Error(e.message ?: "Failed to fetch Spotify content via link.")
            }
        }
    }

    // ── YouTube / YouTube Music State ────────────────────────────────────────
    private val _ytLinkImportState = MutableStateFlow<UiState<String>>(UiState.Idle)
    val ytLinkImportState: StateFlow<UiState<String>> = _ytLinkImportState.asStateFlow()

    private val _ytImportUrl = MutableStateFlow("")
    val ytImportUrl: StateFlow<String> = _ytImportUrl.asStateFlow()

    fun updateYtImportUrl(url: String) {
        _ytImportUrl.value = url
        // Auto-detect Spotify link if pasted in YouTube tab
        val trimmed = url.trim()
        if (trimmed.contains("open.spotify.com", ignoreCase = true) ||
            trimmed.contains("spotify.link", ignoreCase = true) ||
            trimmed.startsWith("spotify:", ignoreCase = true)
        ) {
            _importUrl.value = url
            _ytImportUrl.value = ""
            _selectedIntegrationTab.value = 0
        }
    }

    fun clearYtImportUrl() {
        _ytImportUrl.value = ""
    }

    fun resetYtLinkImportState() {
        _ytLinkImportState.value = UiState.Idle
    }

    fun quickImportYouTube(url: String? = null) {
        val targetUrl = (url ?: _ytImportUrl.value).trim()
        if (targetUrl.isBlank()) {
            _ytLinkImportState.value = UiState.Error("Please enter a valid YouTube or YouTube Music link.")
            return
        }

        if (Regex("""^(?:https?://)?(?:open\.spotify\.com|spotify\.(?:app\.)?link)/""", RegexOption.IGNORE_CASE).containsMatchIn(targetUrl) ||
            targetUrl.startsWith("spotify:", ignoreCase = true)
        ) {
            quickImport(targetUrl)
            return
        }

        when (val target = YouTubePlaylistRepository.parseYouTubeImportTarget(targetUrl)) {
            is YouTubePlaylistRepository.YouTubeImportTarget.Playlist -> {
                Log.d("YouTubeImport", "Extracted pure Playlist ID: ${target.playlistId}")
                quickImportYouTubePlaylist(target.playlistId)
            }
            is YouTubePlaylistRepository.YouTubeImportTarget.Track -> {
                viewModelScope.launch {
                    _ytLinkImportState.value = UiState.Loading
                    _ytImportUrl.value = ""
                    try {
                        val resolved = youTubePlaylistRepository.resolveSingleTrack(target.videoId)
                        playlistRepository.ensureLikedSongsPlaylist()
                        _pendingTrackForPlaylist.value = resolved
                        _ytLinkImportState.value = UiState.Idle
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        val message = (e as? YouTubePlaylistRepository.ImportException)?.userMessage
                            ?: "Failed to load YouTube song details. Check your connection and try again."
                        _ytLinkImportState.value = UiState.Error(message)
                    }
                }
            }
            null -> {
                _ytLinkImportState.value = UiState.Error("Could not extract a valid Playlist or Song link.")
            }
        }
    }

    private fun quickImportYouTubePlaylist(playlistId: String) {
        viewModelScope.launch {
            _ytLinkImportState.value = UiState.Loading
            // When music sync starts in library, wipe out the link from the text box immediately
            _ytImportUrl.value = ""
            
            try {
                val result = youTubePlaylistRepository.importPlaylist(playlistId)
                _ytLinkImportState.value = UiState.Success(result.summary)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // ImportException messages are user-presentable by contract; anything else
                // maps to a generic message (never a raw stack trace).
                val message = (e as? com.varun.obsidian.core.data.repository.YouTubePlaylistRepository.ImportException)?.userMessage
                    ?: "Failed to import YouTube Music playlist. Check your connection and try again."
                _ytLinkImportState.value = UiState.Error(message)
            }
        }
    }
    
    fun updateMusicQuality(quality: String) {
        userPreferencesManager.musicQuality = quality
        playbackController.reloadCurrentQuality()
    }
}
