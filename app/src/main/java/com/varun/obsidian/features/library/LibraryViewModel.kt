package com.varun.obsidian.features.library

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.varun.obsidian.core.data.local.DownloadEntity
import com.varun.obsidian.core.data.local.DownloadState
import com.varun.obsidian.core.data.local.PlaylistEntity
import com.varun.obsidian.core.data.repository.PlaylistRepository
import com.varun.obsidian.core.data.repository.DownloadRepository
import com.varun.obsidian.core.data.repository.computeFolderActiveProgress
import com.varun.obsidian.core.data.repository.SpotifyRepository
import com.varun.obsidian.core.data.repository.YouTubePlaylistRepository
import com.varun.obsidian.core.download.DownloadManager
import com.varun.obsidian.core.music.LocalFolderItem
import com.varun.obsidian.core.music.LocalFolderScanner
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.utils.ObsidianLog
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class LibraryUiState(
    val onlinePlaylists: List<PlaylistEntity> = LibraryViewModel.cachedOnlinePlaylists,
    val localPlaylists: List<PlaylistEntity> = LibraryViewModel.cachedLocalPlaylists,
    val downloadFolders: List<PlaylistEntity> = LibraryViewModel.cachedDownloadFolders,
    val localFolders: List<LocalFolderItem> = LibraryViewModel.cachedLocalFolders,
    val activeDownloads: List<DownloadEntity> = emptyList(),
    val folderActiveProgress: Map<Long, Float> = emptyMap(),
    val localArtworkByUrl: Map<String, String> = emptyMap(),
    val hasStoragePermission: Boolean = false,
    val isLoading: Boolean = LibraryViewModel.cachedOnlinePlaylists.isEmpty(),
    val isImporting: Boolean = false,
    val importMessage: String? = null
)

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val playlistRepository: PlaylistRepository,
    private val downloadRepository: DownloadRepository,
    private val downloadManager: DownloadManager,
    private val spotifyRepository: SpotifyRepository,
    private val youTubePlaylistRepository: YouTubePlaylistRepository,
    private val musicService: MusicService,
    private val userAccountManager: com.varun.obsidian.core.data.local.UserAccountManager,
    @ApplicationContext private val context: Context
) : ViewModel() {

    companion object {
        var cachedOnlinePlaylists: List<PlaylistEntity> = emptyList()
        var cachedLocalPlaylists: List<PlaylistEntity> = emptyList()
        var cachedDownloadFolders: List<PlaylistEntity> = emptyList()
        var cachedLocalFolders: List<LocalFolderItem> = emptyList()
    }

    private val _uiState = MutableStateFlow(LibraryUiState())
    val uiState: StateFlow<LibraryUiState> = _uiState.asStateFlow()

    private val _pendingTrackForPlaylist = MutableStateFlow<SearchResult?>(null)
    val pendingTrackForPlaylist: StateFlow<SearchResult?> = _pendingTrackForPlaylist.asStateFlow()

    fun dismissPendingImportedTrack() {
        _pendingTrackForPlaylist.value = null
    }

    fun confirmAddImportedTrack(
        playlist: PlaylistEntity,
        onSuccess: (String) -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        val track = _pendingTrackForPlaylist.value ?: return
        _pendingTrackForPlaylist.value = null
        viewModelScope.launch {
            try {
                val added = playlistRepository.addTrackToPlaylist(playlist.id, track)
                if (added) {
                    onSuccess("Added '${track.title}' to '${playlist.name}'")
                } else {
                    onSuccess("'${track.title}' is already in '${playlist.name}'")
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                onError(e.message ?: "Failed to add song to '${playlist.name}'")
            }
        }
    }

    fun createPlaylistAndAddImportedTrack(
        name: String,
        onSuccess: (String) -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        val cleanName = name.trim()
        if (cleanName.isBlank()) return
        val track = _pendingTrackForPlaylist.value ?: return
        _pendingTrackForPlaylist.value = null
        viewModelScope.launch {
            try {
                val playlistId = playlistRepository.createPlaylist(cleanName)
                if (playlistId > 0L) {
                    playlistRepository.addTrackToPlaylist(playlistId, track)
                    onSuccess("Added '${track.title}' to '$cleanName'")
                } else {
                    onError("Could not create playlist '$cleanName'")
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                onError(e.message ?: "Failed to add song to '$cleanName'")
            }
        }
    }

    init {
        viewModelScope.launch {
            combine(
                playlistRepository.onlinePlaylists,
                playlistRepository.localPlaylists,
                downloadRepository.getDownloadFolders()
            ) { onlineLibrary, local, folders ->
                val sortedLibrary = onlineLibrary.sortedByDescending { it.lastPlayedTimestamp }
                val sortedLocal = local.sortedByDescending { it.lastPlayedTimestamp }
                cachedOnlinePlaylists = sortedLibrary
                cachedLocalPlaylists = sortedLocal
                cachedDownloadFolders = folders
                Triple(sortedLibrary, sortedLocal, folders)
            }.collect { (library, local, folders) ->
                _uiState.update { current ->
                    current.copy(
                        onlinePlaylists = library,
                        localPlaylists = local,
                        downloadFolders = folders,
                        isLoading = false
                    )
                }
            }
        }
        viewModelScope.launch {
            playlistRepository.ensureLikedSongsPlaylist()
        }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            combine(
                downloadRepository.getAllDownloads(),
                downloadRepository.getDownloadFolders()
            ) { allDownloads, folders ->
                Pair(allDownloads, folders)
            }.collect { (allDownloads, folders) ->
                val active = allDownloads.filter {
                    it.status == DownloadState.DOWNLOADING.name || it.status == DownloadState.PENDING.name
                }
                val artworkMap = buildMap<String, String> {
                    for (dl in allDownloads) {
                        val art = dl.localArtworkPath?.takeIf { it.isNotBlank() } ?: continue
                        if (dl.thumbnailUrl.isNotBlank()) {
                            put(dl.thumbnailUrl, art)
                            com.varun.obsidian.core.artwork.ArtworkKey.parse(dl.thumbnailUrl)?.value?.let { key ->
                                put(key, art)
                            }
                        }
                    }
                }
                val folderProgress = if (active.isEmpty()) {
                    emptyMap()
                } else {
                    folders
                        .filter { it.syncState == "SYNCING" }
                        .associate { folder ->
                            val trackIds = downloadRepository.activeTrackIds(folder.id)
                            folder.id to computeFolderActiveProgress(
                                folderTrackIds = trackIds,
                                activeDownloads = active,
                                syncProgress = folder.syncProgress,
                                syncTotal = folder.syncTotal
                            )
                        }
                }
                _uiState.update {
                    it.copy(
                        activeDownloads = active,
                        folderActiveProgress = folderProgress,
                        localArtworkByUrl = artworkMap
                    )
                }
            }
        }
        viewModelScope.launch {
            var lastSyncedCookie: String? = null
            userAccountManager.accountState.collect { account ->
                val cookie = account?.cookie?.takeIf { userAccountManager.isLoggedIn && it.isNotBlank() }
                if (cookie != null && cookie != lastSyncedCookie) {
                    lastSyncedCookie = cookie
                    syncYouTubePlaylists()
                } else if (cookie == null) {
                    lastSyncedCookie = null
                }
            }
        }
        refreshLocalFolders()
    }

    private var resolvingFavorite: kotlinx.coroutines.Job? = null

    fun openFavoriteArtist(artist: PlaylistEntity, onArtist: (String) -> Unit, onUnavailable: () -> Unit) {
        resolvingFavorite?.cancel()
        resolvingFavorite = viewModelScope.launch {
            val expected = favoriteArtistKey(artist)
            val artistId = try {
                val representative = playlistRepository.getTracksForPlaylistSync(artist.id)
                    .firstOrNull { it.artist.trim().lowercase() == expected && !PlaylistRepository.isLocalTrackId(it.videoId) }
                representative?.let { track ->
                    musicService.getTrackLinks(track.videoId)?.let { links ->
                        links.artistBrowseIds.entries.firstOrNull { it.key.trim().lowercase() == expected }?.value
                            ?: links.artistId?.takeIf { links.artist.trim().lowercase() == expected }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (artistId.isNullOrBlank()) onUnavailable() else onArtist(artistId)
        }
    }

    fun syncYouTubePlaylists() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                youTubePlaylistRepository.syncUserYouTubePlaylists()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                ObsidianLog.w("LibraryViewModel", "Background YouTube playlist sync failed: ${e.message}")
            }
        }
    }

    fun cancelDownload(videoId: String) {
        downloadManager.cancelDownload(videoId)
    }

    fun refreshLocalFolders() {
        viewModelScope.launch {
            val hasPerm = LocalFolderScanner.hasStoragePermission(context)
            val folders = if (hasPerm) LocalFolderScanner.scanFolders(context) else emptyList()
            cachedLocalFolders = folders
            _uiState.update { it.copy(localFolders = folders, hasStoragePermission = hasPerm) }
        }
    }

    fun createPlaylist(name: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            playlistRepository.createPlaylist(name)
        }
    }
    
    fun createDownloadFolder(name: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            downloadRepository.createDownloadFolder(name)
        }
    }

    fun downloadOnlinePlaylist(playlistId: Long, onMessage: ((String) -> Unit)? = null) {
        viewModelScope.launch {
            val playlist = playlistRepository.getPlaylistByIdSync(playlistId) ?: return@launch
            val tracks = playlistRepository.getTracksForPlaylistSync(playlistId)
            downloadRepository.enqueueBatchFolderDownload(
                playlistName = playlist.name,
                tracks = tracks,
                onMessage = onMessage
            )
        }
    }

    fun deleteLibraryItem(
        item: PlaylistEntity,
        onPendingMediaDeletes: (List<com.varun.obsidian.core.data.repository.DownloadRepository.PendingMediaDelete>) -> Unit = {},
        onError: (String) -> Unit,
    ) {
        viewModelScope.launch {
            try {
                if (item.isDownloadFolder) {
                    val pending = downloadRepository.deleteDownloadFolder(item.id)
                    if (pending.isNotEmpty()) {
                        onPendingMediaDeletes(pending)
                    }
                } else {
                    playlistRepository.deletePlaylist(item.id)
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                ObsidianLog.w("LibraryViewModel", "Library deletion failed for ${item.id}", e)
                onError("Could not delete ${item.name}. Please try again.")
            }
        }
    }

    fun finalizePendingMediaDeletes(
        items: List<com.varun.obsidian.core.data.repository.DownloadRepository.PendingMediaDelete>
    ) {
        if (items.isEmpty()) return
        viewModelScope.launch {
            downloadRepository.finalizePendingDeletes(items)
        }
    }

    fun renamePlaylist(playlistId: Long, newName: String) {
        if (newName.isBlank()) return
        viewModelScope.launch {
            playlistRepository.renamePlaylist(playlistId, newName.trim())
        }
    }

    fun updatePlaylist(playlistId: Long, newName: String, customCoverUri: String?, resetCover: Boolean) {
        if (newName.isBlank()) return
        viewModelScope.launch {
            if (resetCover) {
                playlistRepository.resetPlaylistCover(playlistId)
                playlistRepository.renamePlaylist(playlistId, newName.trim())
            } else {
                playlistRepository.updatePlaylistDetails(playlistId, newName.trim(), customCoverUri)
            }
        }
    }

    fun importLocalFolder(treeUri: Uri, onSuccess: (String) -> Unit = {}, onError: (String) -> Unit = {}) {
        viewModelScope.launch {
            try {
                _uiState.update { it.copy(isImporting = true, importMessage = "Scanning selected folder...") }
                // Without this the picker's read access ends with the process and imported songs stop playing.
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        treeUri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }.onFailure { ObsidianLog.w("LibraryViewModel", "Folder access could not be persisted", it) }
                val (folderName, songs) = LocalFolderScanner.scanDocumentTree(context, treeUri)
                if (songs.isEmpty()) {
                    onError("No audio files found in selected folder.")
                    return@launch
                }
                _uiState.update { it.copy(importMessage = "Creating playlist '$folderName'...") }
                playlistRepository.importLocalPlaylist(folderName, songs)
                refreshLocalFolders()
                val songLabel = context.resources.getQuantityString(
                    com.varun.obsidian.R.plurals.refactor_songs_count,
                    songs.size,
                    songs.size,
                )
                onSuccess("Imported $songLabel from '$folderName'")
            } catch (e: Exception) {
                onError(e.message ?: "Failed to import folder")
            } finally {
                _uiState.update { it.copy(isImporting = false, importMessage = null) }
            }
        }
    }

    fun importLocalFolderAsPlaylist(folder: LocalFolderItem, onSuccess: (Long) -> Unit = {}, onError: (String) -> Unit = {}) {
        viewModelScope.launch {
            try {
                _uiState.update { it.copy(isImporting = true, importMessage = "Loading folder songs...") }
                val songs = LocalFolderScanner.getSongsInFolder(context, folder.folderPath)
                if (songs.isEmpty()) {
                    onError("No songs found in ${folder.folderName}")
                    return@launch
                }
                val playlistId = playlistRepository.importLocalPlaylist(folder.folderName, songs)
                onSuccess(playlistId)
            } catch (e: Exception) {
                onError(e.message ?: "Failed to open folder")
            } finally {
                _uiState.update { it.copy(isImporting = false, importMessage = null) }
            }
        }
    }

    fun importSpotifyPlaylist(urlOrId: String, onSuccess: (String) -> Unit = {}, onError: (String) -> Unit = {}) {
        val targetUrl = urlOrId.trim()
        if (targetUrl.isBlank()) {
            onError("Please enter a valid Spotify link.")
            return
        }

        // Auto-reroute to YouTube import if a YouTube link was passed
        if (Regex("""^(?:https?://)?(?:[\w-]+\.)?(?:youtube\.com|youtu\.be)/""", RegexOption.IGNORE_CASE).containsMatchIn(targetUrl)
        ) {
            importYouTubePlaylist(targetUrl, onSuccess, onError)
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isImporting = true, importMessage = "Inspecting Spotify link...") }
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
                    onError("Could not extract a valid Spotify Playlist, Album, or Track link.")
                    return@launch
                }

                if (target.type == com.varun.obsidian.core.data.repository.SpotifyEntityType.TRACK) {
                    _uiState.update { it.copy(importMessage = "Matching Spotify track...") }
                    val matched = spotifyRepository.resolveSingleSpotifyTrack(target)
                    playlistRepository.ensureLikedSongsPlaylist()
                    _pendingTrackForPlaylist.value = matched
                } else {
                    val typeLabel = when (target.type) {
                        com.varun.obsidian.core.data.repository.SpotifyEntityType.ALBUM -> "album"
                        else -> "playlist"
                    }
                    _uiState.update { it.copy(importMessage = "Importing Spotify $typeLabel...") }
                    val result = spotifyRepository.importSpotify(target.canonicalUrl)
                    onSuccess("Queued '${result.title}' for matching (${result.tracks.size} entries). Check the playlist for results.")
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                ObsidianLog.w("SpotifyImport", "Failed Spotify import", e)
                onError(e.message ?: "Failed to import from Spotify.")
            } finally {
                _uiState.update { it.copy(isImporting = false, importMessage = null) }
            }
        }
    }

    fun importYouTubePlaylist(urlOrId: String, onSuccess: (String) -> Unit = {}, onError: (String) -> Unit = {}) {
        val targetUrl = urlOrId.trim()
        if (targetUrl.isBlank()) {
            onError("Please enter a valid YouTube or YouTube Music link.")
            return
        }

        // Auto-reroute Spotify links if pasted inside the YouTube dialog
        if (Regex("""^(?:https?://)?(?:open\.spotify\.com|spotify\.(?:app\.)?link)/""", RegexOption.IGNORE_CASE).containsMatchIn(targetUrl) ||
            targetUrl.startsWith("spotify:", ignoreCase = true)
        ) {
            importSpotifyPlaylist(targetUrl, onSuccess, onError)
            return
        }

        when (val target = YouTubePlaylistRepository.parseYouTubeImportTarget(targetUrl)) {
            is YouTubePlaylistRepository.YouTubeImportTarget.Playlist -> {
                viewModelScope.launch {
                    _uiState.update { it.copy(isImporting = true, importMessage = "Importing YouTube playlist...") }
                    try {
                        val result = youTubePlaylistRepository.importPlaylist(target.playlistId)
                        onSuccess(result.summary)
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        val message = (e as? YouTubePlaylistRepository.ImportException)?.userMessage
                            ?: e.message
                            ?: "Failed to import YouTube playlist. Check your connection and try again."
                        onError(message)
                    } finally {
                        _uiState.update { it.copy(isImporting = false, importMessage = null) }
                    }
                }
            }
            is YouTubePlaylistRepository.YouTubeImportTarget.Track -> {
                viewModelScope.launch {
                    _uiState.update { it.copy(isImporting = true, importMessage = "Fetching YouTube song details...") }
                    try {
                        val resolvedTrack = youTubePlaylistRepository.resolveSingleTrack(target.videoId)
                        playlistRepository.ensureLikedSongsPlaylist()
                        _pendingTrackForPlaylist.value = resolvedTrack
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        val message = (e as? YouTubePlaylistRepository.ImportException)?.userMessage
                            ?: e.message
                            ?: "Failed to load YouTube song details. Check your connection and try again."
                        onError(message)
                    } finally {
                        _uiState.update { it.copy(isImporting = false, importMessage = null) }
                    }
                }
            }
            null -> {
                onError("Could not extract a valid YouTube Playlist or Song link.")
            }
        }
    }
}
