package com.varun.obsidian.features.category

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.core.music.SearchFilter
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.music.FolderDetails
import com.varun.obsidian.core.playback.PlaybackController
import com.varun.obsidian.core.playback.QueueSourceType
import dagger.hilt.android.lifecycle.HiltViewModel
import com.varun.obsidian.core.data.repository.PlaylistRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import javax.inject.Inject

sealed class FolderUiState {
    object Loading : FolderUiState()
    data class Success(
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
        val viewsText: String? = null,
        val isFavorite: Boolean = false,
        val playlistId: Long? = null,
        val isLoadingMore: Boolean = false,
        val continuationIncomplete: Boolean = false
    ) : FolderUiState()
    data class Error(val message: String) : FolderUiState()
}

@HiltViewModel
class FolderViewModel @Inject constructor(
    private val musicService: MusicService,
    private val playlistRepository: PlaylistRepository,
    private val playbackController: PlaybackController
) : ViewModel() {

    private val _uiState = MutableStateFlow<FolderUiState>(FolderUiState.Loading)
    val uiState: StateFlow<FolderUiState> = _uiState.asStateFlow()
    val playbackState: StateFlow<com.varun.obsidian.core.playback.PlaybackState> = playbackController.playbackState

    /** Source identity of the loaded folder, authored at load time and used for playback context. */
    private var sourceType: QueueSourceType = QueueSourceType.REMOTE_PLAYLIST
    private var sourceId: String? = null

    
    fun toggleFavoriteArtist() {
        val currentState = _uiState.value as? FolderUiState.Success ?: return
        viewModelScope.launch {
            if (currentState.isFavorite && currentState.playlistId != null) {
                playlistRepository.removeArtistFavoritePlaylist(currentState.playlistId, currentState.title)
                _uiState.value = currentState.copy(isFavorite = false, playlistId = null)
            } else {
                val newPlaylistId = playlistRepository.createArtistFavoritePlaylist(
                    title = currentState.title,
                    tracks = currentState.tracks
                )
                _uiState.value = currentState.copy(isFavorite = newPlaylistId > 0, playlistId = newPlaylistId.takeIf { it > 0 })
            }
        }
    }

    
    fun openArtist(target: String) {
        val clean = target.trim()
        if (clean.startsWith("UC") || clean.startsWith("FE") || clean.startsWith("VL")) {
            loadFolder(clean, "artist")
        } else {
            loadArtistByName(clean)
        }
    }

    fun loadArtistByName(artistName: String) {
        val cleanName = artistName.trim()
        if (cleanName.startsWith("UC") || cleanName.startsWith("FE") || cleanName.startsWith("VL")) {
            loadFolder(cleanName, "artist")
            return
        }
        viewModelScope.launch {
            _uiState.value = FolderUiState.Loading
            try {
                val primaryName = extractPrimaryArtistName(cleanName)
                var searchResult = musicService.searchYouTubeMusic(cleanName, null, SearchFilter.ARTISTS.params).results
                if (searchResult.isEmpty() && !primaryName.equals(cleanName, ignoreCase = true)) {
                    searchResult = musicService.searchYouTubeMusic(primaryName, null, SearchFilter.ARTISTS.params).results
                }

                // If filtered artist search fails, fall back to generic search and match either artist items or track artistIds
                var genericResults = emptyList<SearchResult>()
                if (searchResult.isEmpty()) {
                    genericResults = musicService.searchYouTubeMusic(cleanName).results
                    if (genericResults.isEmpty() && !primaryName.equals(cleanName, ignoreCase = true)) {
                        genericResults = musicService.searchYouTubeMusic(primaryName).results
                    }
                    searchResult = genericResults.filter {
                        it.type == "artist" || it.videoId.startsWith("UC") || it.videoId.startsWith("FE")
                    }
                }

                val browseId = resolveArtistBrowseId(cleanName, searchResult, genericResults)
                android.util.Log.d("FolderViewModel", "loadArtistByName($cleanName): found browseId=$browseId from searchResult size=${searchResult.size}")

                if (browseId != null) {
                    loadFolder(browseId, "artist")
                } else {
                    val artistSongs = genericResults.filter {
                        it.type == "song" && (
                            it.uploader.contains(primaryName, ignoreCase = true) ||
                                (it.uploader.isNotBlank() && primaryName.contains(it.uploader, ignoreCase = true)) ||
                                it.title.contains(primaryName, ignoreCase = true)
                            )
                    }
                    val artistAlbums = genericResults.filter {
                        it.type == "album" && (
                            it.uploader.contains(primaryName, ignoreCase = true) ||
                                (it.uploader.isNotBlank() && primaryName.contains(it.uploader, ignoreCase = true))
                            )
                    }
                    if (artistSongs.isNotEmpty() || artistAlbums.isNotEmpty()) {
                        _uiState.value = FolderUiState.Success(
                            title = cleanName,
                            subtitle = "Search Results",
                            thumbnailUrl = (artistAlbums.firstOrNull() ?: artistSongs.firstOrNull())?.thumbnailUrl ?: "",
                            tracks = artistSongs,
                            latestRelease = null,
                            albums = artistAlbums,
                            isFavorite = false,
                            playlistId = null
                        )
                    } else {
                        _uiState.value = FolderUiState.Error("Artist not found")
                    }
                }
            } catch (e: Exception) {
                _uiState.value = FolderUiState.Error(e.message ?: "Failed to find artist")
            }
        }
    }

    fun loadAlbumByName(albumName: String, artistName: String?) {
        if (albumName.startsWith("MPRE") || albumName.startsWith("OLAK5uy_")) {
            loadFolder(albumName, "album")
            return
        }
        viewModelScope.launch {
            _uiState.value = FolderUiState.Loading
            sourceType = QueueSourceType.REMOTE_PLAYLIST
            try {
                val query = if (!artistName.isNullOrBlank() && artistName != "Unknown") "$albumName $artistName" else albumName
                var searchResult = musicService.searchYouTubeMusic(query, null, SearchFilter.ALBUMS.params).results
                if (searchResult.isEmpty()) {
                    val generic = musicService.searchYouTubeMusic(query).results
                    searchResult = generic.filter { it.type == "album" || it.videoId.startsWith("MPRE") || it.videoId.startsWith("OLAK5uy_") }
                }
                val hitId = searchResult.firstOrNull { it.type == "album" || it.videoId.startsWith("MPRE") || it.videoId.startsWith("OLAK5uy_") }?.videoId
                    ?: musicService.searchYouTubeMusic(query, null, SearchFilter.SONGS.params).results
                        .firstOrNull { !it.albumId.isNullOrBlank() }?.albumId
                if (hitId != null) {
                    loadFolder(hitId, "album")
                } else {
                    _uiState.value = FolderUiState.Error("No album found")
                }
            } catch (e: Exception) {
                _uiState.value = FolderUiState.Error(e.message ?: "Failed to find album")
            }
        }
    }

    private var folderJob: kotlinx.coroutines.Job? = null
    private var playJob: kotlinx.coroutines.Job? = null
    @Volatile private var folderRequest = 0

    fun loadFolder(browseId: String, type: String) {
        val request = ++folderRequest
        val sameRemote = type == "playlist" && sourceType == QueueSourceType.REMOTE_PLAYLIST && sourceId == browseId
        var previous = (_uiState.value as? FolderUiState.Success).takeIf { sameRemote }
        folderJob?.cancel()
        if (!sameRemote) playJob?.cancel()
        folderJob = viewModelScope.launch {
            _uiState.value = previous?.copy(isLoadingMore = true, continuationIncomplete = false) ?: FolderUiState.Loading
            // Author the playback context identity at LOAD time: artist pages and remote
            // playlists are distinct bounded sources.
            if (type == "artist") {
                sourceType = QueueSourceType.ARTIST
                sourceId = browseId
            } else {
                sourceType = if (type == "album") QueueSourceType.ALBUM else QueueSourceType.REMOTE_PLAYLIST
                sourceId = browseId
            }
            try {
                if (type == "artist") {
                    val folderDetails = musicService.getFolder(browseId)
                    val artistName = folderDetails?.title ?: "Unknown Artist"
                    val allPlaylists = playlistRepository.allPlaylists.first()
                    val existingPlaylist = allPlaylists.find {
                        com.varun.obsidian.core.data.repository.PlaylistRepository.isArtistFavoritePlaylist(it, artistName)
                    }
                    
                    val combinedTracks = mutableListOf<SearchResult>()
                    if (folderDetails?.tracks != null) {
                        combinedTracks.addAll(folderDetails.tracks.filter { it.type == "song" })
                    }
                    
                    // Only fallback to global search if the artist page didn't provide enough top songs.
                    // We must STRICTLY filter these, because YouTube search returns covers and unrelated hits.
                    if (combinedTracks.size < 6) {
                        val allSongs = musicService.getArtistSongs(artistName)
                        val strictSongs = allSongs.filter { song ->
                            song.uploader.equals(artistName, ignoreCase = true) ||
                            song.title.contains(artistName, ignoreCase = true) ||
                            artistName.contains(song.uploader, ignoreCase = true)
                        }
                        combinedTracks.addAll(strictSongs.filter { song -> combinedTracks.none { it.videoId == song.videoId } })
                    }
                    
                    val parsedAlbums = folderDetails?.albums ?: emptyList()
                    val normalizedArtistAlbums = normalizeArtistAlbums(parsedAlbums, artistName)

                    val candidateRelease = folderDetails?.latestRelease ?: folderDetails?.singles?.firstOrNull()
                    val actualLatestSong = musicService.getArtistLatestSong(artistName, candidateRelease)
                        ?: combinedTracks.firstOrNull()
                    
                    _uiState.value = FolderUiState.Success(
                        title = artistName,
                        subtitle = "All Songs",
                        thumbnailUrl = folderDetails?.thumbnailUrl ?: "",
                        tracks = combinedTracks,
                        latestRelease = actualLatestSong,
                        albums = normalizedArtistAlbums.filter { it.videoId != actualLatestSong?.videoId },
                        singles = folderDetails?.singles ?: emptyList(),
                        featuredOn = folderDetails?.featuredOn ?: emptyList(),
                        similarArtists = folderDetails?.similarArtists ?: emptyList(),
                        description = folderDetails?.description,
                        subscriberCountText = folderDetails?.subscriberCountText,
                        monthlyListenerCount = folderDetails?.monthlyListenerCount,
                        viewsText = folderDetails?.viewsText,
                        isFavorite = existingPlaylist != null,
                        playlistId = existingPlaylist?.id
                    )

                    // Fetch animated cover poster asynchronously so it doesn't block the UI loading!
                    viewModelScope.launch {
                        try {
                            val motionPoster = musicService.getMotionArtistPoster(artistName)
                            if (motionPoster != null) {
                                val current = _uiState.value as? FolderUiState.Success
                                if (current != null && current.title == artistName) {
                                    _uiState.value = current.copy(thumbnailUrl = motionPoster)
                                }
                            }
                        } catch (e: Exception) {
                            // ignore poster failure
                        }
                    }
                } else {
                    fun snapshot(details: FolderDetails, stillLoading: Boolean) = FolderUiState.Success(
                        title = details.title,
                        subtitle = details.subtitle,
                        thumbnailUrl = details.thumbnailUrl.ifBlank {
                            details.tracks.firstOrNull { it.thumbnailUrl.isNotBlank() }?.thumbnailUrl.orEmpty()
                        },
                        tracks = details.tracks,
                        description = details.description,
                        isLoadingMore = stillLoading,
                    )
                    val details = musicService.getFolder(browseId) { _, partial ->
                        if (request != folderRequest) return@getFolder
                        val next = snapshot(partial, stillLoading = true)
                        if (type != "playlist" || shouldPublishRemotePlaylistPage(previous?.tracks?.size, next.tracks.size)) {
                            if (type == "playlist") previous = next
                            _uiState.value = next
                        }
                    }
                    ensureActive()
                    if (request != folderRequest) return@launch
                    val complete = details?.let { snapshot(it, stillLoading = false) }
                    _uiState.value = if (type == "playlist") finishRemotePlaylist(previous, complete)
                    else complete ?: FolderUiState.Error("Failed to load folder details.")
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (request == folderRequest) {
                    _uiState.value = if (type == "playlist") finishRemotePlaylist(previous, null)
                    else FolderUiState.Error(e.localizedMessage ?: "Unknown error occurred")
                }
            }
        }
    }

    fun playTrack(
        track: SearchResult,
        list: List<SearchResult>,
        shuffle: Boolean = false,
        selectedRow: Boolean = false,
        onTrackStart: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        val isLoadingMore = (_uiState.value as? FolderUiState.Success)?.isLoadingMore == true
        val snapshotContainsTrack = list.any { it === track || it.videoId == track.videoId }
        if (isLoadingMore && !canPlayPartialRemoteRow(sourceType, selectedRow, snapshotContainsTrack)) {
            onError("Still loading playlist. Please wait until all pages are available.")
            return
        }
        playJob?.cancel()
        playJob = viewModelScope.launch {
            try {
                val position = list.indexOfFirst { it === track }.takeIf { it >= 0 }
                    ?: list.indexOfFirst { it.videoId == track.videoId }
                val fullList = if (position < 0) listOf(track) + list else list
                val index = position.coerceAtLeast(0)
                val mediaItems = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    fullList.map {
                        ensureActive()
                        musicService.buildMediaItem(it)
                    }
                }
                if (mediaItems.isNotEmpty()) {
                    // Bounded source session — NEVER pre-shuffled here. The controller
                    // materializes the deterministic per-session order when shuffle=true.
                    playbackController.playPlaylist(
                        mediaItems = mediaItems,
                        startIndex = index,
                        sourceType = sourceType,
                        sourceId = sourceId,
                        shuffle = shuffle,
                        selectedRow = selectedRow
                    )
                    onTrackStart()
                } else {
                    onError("No playable tracks found")
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                onError(e.localizedMessage ?: "Playback error")
            }
        }
    }

    internal companion object {
        private val ARTIST_SPLIT_REGEX = Regex("\\s*(?:,|&|\\bfeat\\.?\\b|\\bft\\.?\\b|\\bfeaturing\\b|\\bx\\b)\\s*", RegexOption.IGNORE_CASE)

        internal fun extractPrimaryArtistName(rawName: String): String {
            val clean = rawName.trim()
            if (clean.isEmpty()) return clean
            return ARTIST_SPLIT_REGEX.split(clean, limit = 2).firstOrNull()?.trim()?.takeIf { it.isNotBlank() } ?: clean
        }

        internal fun resolveArtistBrowseId(
            artistName: String,
            artistResults: List<SearchResult>,
            genericResults: List<SearchResult> = emptyList(),
        ): String? {
            val primary = extractPrimaryArtistName(artistName)
            val directMatch = artistResults.firstOrNull {
                it.title.equals(artistName.trim(), ignoreCase = true) ||
                    it.title.equals(primary, ignoreCase = true)
            } ?: artistResults.firstOrNull { !it.title.contains(" - Topic", ignoreCase = true) }
                ?: artistResults.firstOrNull()
            if (directMatch != null && (directMatch.videoId.startsWith("UC") || directMatch.videoId.startsWith("FE"))) {
                return directMatch.videoId
            }
            return genericResults.firstOrNull { item ->
                val aId = item.artistId
                !aId.isNullOrBlank() &&
                    (aId.startsWith("UC") || aId.startsWith("FE")) &&
                    (item.uploader.contains(primary, ignoreCase = true) || primary.contains(item.uploader, ignoreCase = true))
            }?.artistId
        }

        internal fun normalizeArtistAlbums(
            parsedAlbums: List<SearchResult>,
            artistName: String,
        ): List<SearchResult> {
            return parsedAlbums.map { album ->
                val normalizedUploader = MusicService.normalizeArtistReleaseUploader(album.uploader, artistName)
                if (normalizedUploader != album.uploader) {
                    album.copy(uploader = normalizedUploader)
                } else {
                    album
                }
            }.filterNot { album ->
                album.uploader.contains("Various Artists", ignoreCase = true) &&
                    !artistName.contains("Various Artists", ignoreCase = true)
            }
        }
    }
}

/** The reader can restart at an earlier page on retry; never regress a visible remote list. */
internal fun shouldPublishRemotePlaylistPage(previousSize: Int?, incomingSize: Int): Boolean =
    previousSize == null || incomingSize > previousSize

internal fun finishRemotePlaylist(previous: FolderUiState.Success?, complete: FolderUiState.Success?): FolderUiState =
    when {
        complete != null && complete.tracks.size >= (previous?.tracks?.size ?: 0) -> complete
        previous != null -> previous.copy(isLoadingMore = false, continuationIncomplete = true)
        else -> FolderUiState.Error("Couldn't load this playlist.")
    }

internal fun canPlayPartialRemoteRow(sourceType: QueueSourceType, selectedRow: Boolean, snapshotContainsTrack: Boolean): Boolean =
    sourceType == QueueSourceType.REMOTE_PLAYLIST && selectedRow && snapshotContainsTrack