package com.varun.obsidian.features.library

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.varun.obsidian.core.data.local.PlaylistEntity
import com.varun.obsidian.core.data.local.PlaylistTrackEntity
import com.varun.obsidian.core.data.repository.PlaylistRepository
import com.varun.obsidian.core.data.repository.RecommendationProfile
import com.varun.obsidian.core.data.repository.RecommendationTrack
import com.varun.obsidian.core.data.repository.recommendationTrack
import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.data.repository.DownloadRepository
import com.varun.obsidian.core.download.DownloadManager
import com.varun.obsidian.core.playback.PlaybackController
import com.varun.obsidian.core.playback.QueueSourceType
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import javax.inject.Inject

@HiltViewModel
class PlaylistViewModel @Inject constructor(
    private val playlistRepository: PlaylistRepository,
    private val downloadRepository: DownloadRepository,
    private val downloadManager: DownloadManager,
    private val spotifyRepository: com.varun.obsidian.core.data.repository.SpotifyRepository,
    private val youTubePlaylistRepository: com.varun.obsidian.core.data.repository.YouTubePlaylistRepository,
    private val musicService: MusicService,
    private val playbackController: PlaybackController,
    private val userPreferencesManager: com.varun.obsidian.core.data.local.UserPreferencesManager,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val playlistId: Long = savedStateHandle.get<Long>("playlistId") ?: -1L

    private val _playlist = MutableStateFlow<PlaylistEntity?>(null)
    val playlist: StateFlow<PlaylistEntity?> = _playlist.asStateFlow()

    private val _tracks = MutableStateFlow<List<PlaylistTrackEntity>>(emptyList())
    val tracks: StateFlow<List<PlaylistTrackEntity>> = _tracks.asStateFlow()

    private val _recommendations = MutableStateFlow<List<SearchResult>>(emptyList())
    val recommendations: StateFlow<List<SearchResult>> = _recommendations.asStateFlow()

    private val _isRecommendationsLoading = MutableStateFlow(false)
    val isRecommendationsLoading: StateFlow<Boolean> = _isRecommendationsLoading.asStateFlow()

    private val _addedRecommendationIds = MutableStateFlow<Set<String>>(emptySet())
    val addedRecommendationIds: StateFlow<Set<String>> = _addedRecommendationIds.asStateFlow()

    // ── Persisted per-playlist sort order ────────────────────────────────────
    private val _sortOrder = MutableStateFlow(
        SongSort.entries.find { it.name == userPreferencesManager.getPlaylistSortOrder(playlistId) }
            ?: SongSort.DEFAULT
    )
    val sortOrder: StateFlow<SongSort> = _sortOrder.asStateFlow()

    fun updateSortOrder(sort: SongSort) {
        _sortOrder.value = sort
        userPreferencesManager.setPlaylistSortOrder(playlistId, sort.name)
    }

    // In-memory session tracking for skipped recommendations (Playlist Extender logic)
    private val skippedTrackIds = mutableSetOf<String>()
    private val candidateBuffer = mutableListOf<SearchResult>()
    private var seedTrackIndex = 0
    private var isFetchingCandidates = false
    private var initialRecommendationsTriggered = false

    private fun isLocalPlaylist(): Boolean {
        val entity = _playlist.value
        if (entity != null && entity.isDownloadFolder) return true
        return _tracks.value.any {
            it.videoId.startsWith("content:") || it.videoId.startsWith("file:") || it.videoId.startsWith("/")
        }
    }

    init {
        if (playlistId != -1L) {
            viewModelScope.launch {
                combine(
                    playlistRepository.getPlaylistById(playlistId),
                    playlistRepository.getTracksForPlaylist(playlistId)
                ) { entity, trackList ->
                    Pair(entity, trackList)
                }.collectLatest { (entity, trackList) ->
                    _playlist.value = entity
                    _tracks.value = trackList
                    if (entity != null && !entity.isDownloadFolder && !isLocalPlaylist() && !initialRecommendationsTriggered) {
                        initialRecommendationsTriggered = true
                        fetchInitialRecommendations()
                    }
                }
            }
        }
    }

    private fun fetchInitialRecommendations() {
        if (playlistId == -1L || isLocalPlaylist()) return
        val entity = _playlist.value
        if (entity != null && entity.isDownloadFolder) return

        viewModelScope.launch {
            if (_recommendations.value.isNotEmpty() || _isRecommendationsLoading.value) return@launch
            _isRecommendationsLoading.value = true
            try {
                populateCandidateBufferIfNeeded()
                displayNextRecommendationBatch()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                com.varun.obsidian.core.utils.ObsidianLog.e("PlaylistViewModel", "Failed to fetch recommendations", e)
            } finally {
                _isRecommendationsLoading.value = false
            }
        }
    }

    private suspend fun populateCandidateBufferIfNeeded() {
        if (isFetchingCandidates || isLocalPlaylist()) return
        isFetchingCandidates = true
        try {
            val currentTracks = _tracks.value
            val currentPlaylistIds = currentTracks.map { it.videoId }.toSet()
            val existingIds = currentPlaylistIds + skippedTrackIds + _addedRecommendationIds.value +
                candidateBuffer.map { it.videoId } + _recommendations.value.map { it.videoId }
            val playlistName = _playlist.value?.name.orEmpty()
            val seed = if (currentTracks.isEmpty()) null else currentTracks[seedTrackIndex++ % currentTracks.size]
            val ranked = withContext(Dispatchers.IO) {
                val profile = RecommendationProfile(currentTracks.map {
                    RecommendationTrack(it.videoId, it.title, it.artist, language = it.recordingLanguage)
                })
                val pool = linkedMapOf<String, SearchResult>()
                fun add(tracks: List<SearchResult>) {
                    tracks.filter { it.type == "song" && it.videoId !in existingIds &&
                        AudioStreamRepository.isValidYouTubeVideoId(it.videoId) }
                        .forEach { pool[it.videoId] = it }
                }
                fun select() = profile.rank(pool.values.map { it.recommendationTrack() }, 15)
                if (seed != null && AudioStreamRepository.isValidYouTubeVideoId(seed.videoId)) {
                    add(musicService.getRadioTracks(seed.videoId).results)
                }
                var ids = select()
                if (ids.size < 5) {
                    val query = when {
                        seed != null -> "${seed.artist} radio"
                        playlistName.isNotBlank() && !playlistName.startsWith("My Playlist") -> "$playlistName songs"
                        else -> "top songs music"
                    }
                    add(musicService.searchYouTubeMusic(query).results)
                    ids = select()
                }
                ids.map { pool.getValue(it) }
            }
            // Candidate buffer belongs to Main. Discard results after a concurrent refresh or deletion.
            if (_playlist.value != null && _tracks.value == currentTracks) candidateBuffer.addAll(ranked)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            com.varun.obsidian.core.utils.ObsidianLog.e("PlaylistViewModel", "Candidate buffer pop error", e)
        } finally {
            isFetchingCandidates = false
        }
    }

    private fun displayNextRecommendationBatch() {
        val currentPlaylistIds = _tracks.value.map { it.videoId }.toSet()
        val excludedIds = currentPlaylistIds + skippedTrackIds + _addedRecommendationIds.value

        candidateBuffer.removeAll { it.videoId in excludedIds }

        val batch = candidateBuffer.take(5)
        candidateBuffer.removeAll(batch.toSet())
        _recommendations.value = batch
    }

    /**
     * Playlist Extender refresh logic:
     * 1. Add visible unadded recommendations to skippedTrackIds session blacklist.
     * 2. Pull next 5 unseen candidates (refilling buffer if needed).
     * 3. Update recommendations.
     */
    fun refreshRecommendations() {
        if (playlistId == -1L || isLocalPlaylist() || _isRecommendationsLoading.value) return
        val entity = _playlist.value
        if (entity != null && entity.isDownloadFolder) return

        viewModelScope.launch {
            _isRecommendationsLoading.value = true
            try {
                val currentBatch = _recommendations.value
                val addedIds = _addedRecommendationIds.value
                currentBatch.forEach { track ->
                    if (track.videoId !in addedIds) {
                        skippedTrackIds.add(track.videoId)
                    }
                }

                val currentPlaylistIds = _tracks.value.map { it.videoId }.toSet()
                val excludedIds = currentPlaylistIds + skippedTrackIds + addedIds
                candidateBuffer.removeAll { it.videoId in excludedIds }

                if (candidateBuffer.size < 5) {
                    populateCandidateBufferIfNeeded()
                }

                displayNextRecommendationBatch()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                com.varun.obsidian.core.utils.ObsidianLog.e("PlaylistViewModel", "Refresh failed", e)
            } finally {
                _isRecommendationsLoading.value = false
            }
        }
    }

    fun addRecommendedTrack(track: SearchResult) {
        if (playlistId == -1L) return
        viewModelScope.launch {
            val added = playlistRepository.addTrackToPlaylist(playlistId, track)
            if (added) {
                _addedRecommendationIds.value = _addedRecommendationIds.value + track.videoId

                // Remove the added track immediately and bring 1 fresh candidate from the buffer
                val currentList = _recommendations.value.toMutableList()
                val index = currentList.indexOfFirst { it.videoId == track.videoId }

                val currentPlaylistIds = _tracks.value.map { it.videoId }.toSet() + track.videoId
                val excludedIds = currentPlaylistIds + skippedTrackIds + _addedRecommendationIds.value
                candidateBuffer.removeAll { it.videoId in excludedIds }

                if (candidateBuffer.isEmpty()) {
                    populateCandidateBufferIfNeeded()
                    candidateBuffer.removeAll { it.videoId in excludedIds }
                }

                val nextTrack = candidateBuffer.firstOrNull()
                if (nextTrack != null) {
                    candidateBuffer.removeAt(0)
                    if (index != -1) {
                        currentList[index] = nextTrack
                    } else {
                        currentList.add(nextTrack)
                    }
                } else if (index != -1) {
                    currentList.removeAt(index)
                }

                _recommendations.value = currentList

                // Keep candidate buffer replenished in background
                if (candidateBuffer.size < 5) {
                    populateCandidateBufferIfNeeded()
                }
            }
        }
    }

    fun playRecommendedTrack(track: SearchResult) {
        viewModelScope.launch {
            val mediaItem = musicService.buildMediaItem(track)
            playbackController.playTrack(mediaItem)
        }
    }

    fun removeTracks(
        tracks: List<PlaylistTrackEntity>,
        onPendingMediaDeletes: (List<com.varun.obsidian.core.data.repository.DownloadRepository.PendingMediaDelete>) -> Unit = {},
    ) {
        if (playlistId == -1L) return
        val isDownloadFolder = _playlist.value?.isDownloadFolder == true
        viewModelScope.launch {
            if (isDownloadFolder) {
                val pending = mutableListOf<com.varun.obsidian.core.data.repository.DownloadRepository.PendingMediaDelete>()
                tracks.forEach { track ->
                    pending += downloadRepository.deleteDownloadFromFolder(playlistId, track.videoId, track.id)
                }
                if (pending.isNotEmpty()) {
                    onPendingMediaDeletes(pending)
                }
            } else {
                tracks.forEach { track ->
                    playlistRepository.removeTrackFromPlaylist(playlistId, track.videoId, track.id)
                }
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

    /**
     * Saves the order from the reorder editor and switches this playlist to the
     * Default (custom) order so the user sees the result straight away.
     */
    fun saveCustomOrder(orderedRowIds: List<Long>) {
        if (playlistId == -1L || orderedRowIds.isEmpty()) return
        updateSortOrder(SongSort.DEFAULT)
        viewModelScope.launch {
            playlistRepository.reorderTracks(playlistId, orderedRowIds)
        }
    }

    /**
     * Asks for the provider's order back and starts a sync. The custom order is only dropped
     * when that sync (or a later one) succeeds; see PlaylistDao.replaceRemoteTracks.
     */
    fun restoreSourceOrder(onMessage: ((String) -> Unit)? = null) {
        if (playlistId == -1L) return
        viewModelScope.launch {
            playlistRepository.requestSourceOrderRestore(playlistId)
            syncSourcePlaylist(onMessage)
        }
    }

    fun retryDownload(track: PlaylistTrackEntity) {
        val current = _playlist.value ?: return
        if (!current.isDownloadFolder) return
        val folderName = current.name
        val currentPlaylistId = playlistId
        viewModelScope.launch {
            if (currentPlaylistId == -1L) return@launch
            downloadManager.startDownload(
                videoId = track.videoId,
                title = track.title,
                artist = track.artist,
                thumbnailUrl = track.thumbnailUrl,
                playlistName = folderName,
                folderId = currentPlaylistId,
                bypassRejectedCooldown = true,
                onComplete = {
                    if (currentPlaylistId != -1L) {
                        downloadRepository.reconcileFolderSyncState(currentPlaylistId)
                    }
                }
            )
        }
    }

    private var playJob: kotlinx.coroutines.Job? = null

    fun playTrack(track: SearchResult, overrideTracks: List<PlaylistTrackEntity>? = null, selectedId: Long? = null) {
        val list = overrideTracks ?: _tracks.value
        val start = list.indexOfFirst { if (selectedId == null) it.videoId == track.videoId else it.id == selectedId }
        if (start >= 0) playEntries(list, start, shuffle = false)
    }

    fun playShuffled(overrideTracks: List<PlaylistTrackEntity>? = null) {
        playEntries(overrideTracks ?: _tracks.value, 0, shuffle = true)
    }

    private fun playEntries(tracks: List<PlaylistTrackEntity>, start: Int, shuffle: Boolean) {
        if (tracks.isEmpty()) return
        val preferLocal = _playlist.value?.isDownloadFolder == true
        playJob?.cancel()
        playJob = viewModelScope.launch {
            val allTracks = withContext(Dispatchers.IO) {
                tracks.map {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    musicService.buildMediaItem(
                        SearchResult(it.videoId, it.title, it.artist, it.thumbnailUrl, canonicalId = "", recordingLanguage = it.recordingLanguage),
                        preferLocalDownload = preferLocal
                    )
                }
            }
            playlistRepository.updateLastPlayed(playlistId, System.currentTimeMillis())
            playbackController.playPlaylist(
                mediaItems = allTracks,
                startIndex = start,
                sourceType = QueueSourceType.PLAYLIST,
                sourceId = playlistId.toString(),
                selectedRow = !shuffle && start != 0,
                shuffle = shuffle
            )
        }
    }

    fun startBatchDownload(onMessage: ((String) -> Unit)? = null) {
        if (playlistId == -1L) return
        viewModelScope.launch {
            val currentPlaylist = _playlist.value ?: return@launch
            downloadRepository.enqueueBatchFolderDownload(
                playlistName = currentPlaylist.name,
                tracks = _tracks.value,
                onMessage = onMessage
            )
        }
    }

    fun syncSourcePlaylist(onMessage: ((String) -> Unit)? = null) {
        val currentPlaylist = _playlist.value ?: return
        val sourceId = currentPlaylist.spotifyPlaylistId ?: return
        // A killed worker may leave stale progress. The repositories check live work.
        if (!currentPlaylist.canSyncSource()) return
        viewModelScope.launch {
            try {
                if (sourceId.startsWith("yt:")) {
                    onMessage?.invoke("Syncing latest songs from YouTube Music...")
                    val cleanId = sourceId.removePrefix("yt:")
                    val result = youTubePlaylistRepository.importPlaylist(cleanId, refresh = true)
                    onMessage?.invoke(result.summary)
                } else {
                    onMessage?.invoke("Syncing latest songs from Spotify...")
                    spotifyRepository.importPlaylistViaEmbed(sourceId)
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                com.varun.obsidian.core.utils.ObsidianLog.w("PlaylistViewModel", "Playlist sync failed", e)
                onMessage?.invoke("Playlist sync failed: ${e.message}")
            }
        }
    }

    fun updatePlaylist(newName: String, customCoverUri: String?, resetCover: Boolean) {
        if (playlistId == -1L || newName.isBlank()) return
        viewModelScope.launch {
            if (resetCover) {
                playlistRepository.resetPlaylistCover(playlistId)
                playlistRepository.renamePlaylist(playlistId, newName.trim())
            } else {
                playlistRepository.updatePlaylistDetails(playlistId, newName.trim(), customCoverUri)
            }
        }
    }
}
