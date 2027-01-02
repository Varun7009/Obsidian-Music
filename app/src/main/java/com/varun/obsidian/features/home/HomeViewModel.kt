package com.varun.obsidian.features.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.varun.obsidian.core.data.HistoryRepository
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.playback.PlaybackController
import com.varun.obsidian.core.playback.QueueSourceType
import com.varun.obsidian.features.home.data.repository.HomeRepository
import com.varun.obsidian.features.home.data.repository.Resource
import com.varun.obsidian.features.home.domain.model.HomeShelf
import com.varun.obsidian.features.home.domain.model.HomeTrack
import com.varun.obsidian.core.data.local.PlaylistTrackEntity
import com.varun.obsidian.core.data.local.UserAccountManager
import com.varun.obsidian.core.data.local.UserPreferencesManager
import com.varun.obsidian.core.data.repository.DownloadRepository
import com.varun.obsidian.core.data.repository.PlaylistRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class HomeCategory(
    val name: String,
    val params: String?
)

data class OfflineDownloadedPlaylist(
    val id: Long,
    val name: String,
    val coverUrl: String,
    val tracks: List<PlaylistTrackEntity>
)

sealed class AdvancedHomeUiState {
    object Loading : AdvancedHomeUiState()
    data class CachedDataSuccess(val shelves: List<HomeShelf>, val isFetchingFresh: Boolean) : AdvancedHomeUiState()
    data class FreshDataSuccess(val shelves: List<HomeShelf>) : AdvancedHomeUiState()
    data class Error(val message: String, val cachedShelves: List<HomeShelf>? = null, val confirmedOffline: Boolean = false) : AdvancedHomeUiState()
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val homeRepository: HomeRepository,
    private val musicService: MusicService,
    private val playbackController: PlaybackController,
    private val downloadRepository: DownloadRepository,
    private val playlistRepository: PlaylistRepository,
    val historyRepository: HistoryRepository,
    val userAccountManager: UserAccountManager,
    val userPreferencesManager: UserPreferencesManager
) : ViewModel() {

    fun shouldShowPlaybackSmoothnessTip(): Boolean =
        userPreferencesManager.shouldShowPlaybackSmoothnessTip()

    fun markPlaybackSmoothnessTipSeen() {
        userPreferencesManager.markPlaybackSmoothnessTipSeen()
    }

    private val defaultCategories = listOf(
        HomeCategory("All", null),
        HomeCategory("Energize", "ggNCSgQIDBABSgQIDRABSgQICBABSgQIBBABSgQIDhABSgQIBxABSgQICRADSgQIChABSgQIAxABSgQIBhABSgQIBRAB"),
        HomeCategory("Workout", "ggNCSgQIDBABSgQIDRABSgQICBABSgQIBBADSgQIDhABSgQIBxABSgQICRABSgQIChABSgQIAxABSgQIBhABSgQIBRAB"),
        HomeCategory("Relax", "ggNCSgQIDBABSgQIDRABSgQICBABSgQIBBABSgQIDhABSgQIBxADSgQICRABSgQIChABSgQIAxABSgQIBhABSgQIBRAB"),
        HomeCategory("Focus", "ggNCSgQIDBABSgQIDRABSgQICBABSgQIBBABSgQIDhABSgQIBxABSgQICRABSgQIChABSgQIAxABSgQIBhADSgQIBRAB"),
        HomeCategory("Commute", "ggNCSgQIDBABSgQIDRABSgQICBABSgQIBBABSgQIDhABSgQIBxABSgQICRABSgQIChABSgQIAxADSgQIBhABSgQIBRAB"),
        HomeCategory("Feel good", "ggNCSgQIDBABSgQIDRABSgQICBADSgQIBBABSgQIDhABSgQIBxABSgQICRABSgQIChABSgQIAxABSgQIBhABSgQIBRAB"),
        HomeCategory("Party", "ggNCSgQIDBABSgQIDRABSgQICBABSgQIBBABSgQIDhADSgQIBxABSgQICRABSgQIChABSgQIAxABSgQIBhABSgQIBRAB"),
        HomeCategory("Romance", "ggNCSgQIDBABSgQIDRADSgQICBABSgQIBBABSgQIDhABSgQIBxABSgQICRABSgQIChABSgQIAxABSgQIBhABSgQIBRAB"),
        HomeCategory("Sad", "ggNCSgQIDBABSgQIDRABSgQICBABSgQIBBABSgQIDhABSgQIBxABSgQICRABSgQIChADSgQIAxABSgQIBhABSgQIBRAB"),
        HomeCategory("Sleep", "ggNCSgQIDBABSgQIDRABSgQICBABSgQIBBABSgQIDhABSgQIBxABSgQICRABSgQIChABSgQIAxABSgQIBhABSgQIBRAD")
    )

    private val _categories = MutableStateFlow(defaultCategories)
    val categories: StateFlow<List<HomeCategory>> = _categories.asStateFlow()

    private val _selectedCategory = MutableStateFlow(defaultCategories[0])
    val selectedCategory: StateFlow<HomeCategory> = _selectedCategory.asStateFlow()

    private val _uiState = MutableStateFlow<AdvancedHomeUiState>(AdvancedHomeUiState.Loading)
    val uiState: StateFlow<AdvancedHomeUiState> = _uiState.asStateFlow()

    val accountState: StateFlow<com.varun.obsidian.core.data.local.UserAccount?> = userAccountManager.accountState

    private val _loadingTrackId = MutableStateFlow<String?>(null)
    val loadingTrackId: StateFlow<String?> = _loadingTrackId.asStateFlow()

    private val _currentlyPlayingId = MutableStateFlow<String?>(null)
    val currentlyPlayingId: StateFlow<String?> = _currentlyPlayingId.asStateFlow()

    private val _isLoadingMore = MutableStateFlow(false)
    val isLoadingMore: StateFlow<Boolean> = _isLoadingMore.asStateFlow()

    val isOffline: StateFlow<Boolean> = downloadRepository.observeNetworkConnected()
        .map { !it }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = !downloadRepository.isNetworkConnected()
        )

    val offlineDownloadedPlaylists: StateFlow<List<OfflineDownloadedPlaylist>> =
        downloadRepository.getDownloadFolders()
            .map { folders ->
                withContext(Dispatchers.IO) {
                    folders.mapNotNull { folder ->
                        val tracks = playlistRepository.getTracksForPlaylistSync(folder.id)
                        if (tracks.isEmpty()) return@mapNotNull null
                        val firstTrackArt = tracks.firstOrNull { track ->
                            downloadRepository.getCompletedLocalArtworkUri(track.videoId) != null ||
                                track.thumbnailUrl.isNotBlank()
                        }?.let { track ->
                            downloadRepository.getCompletedLocalArtworkUri(track.videoId) ?: track.thumbnailUrl
                        }.orEmpty()
                        OfflineDownloadedPlaylist(
                            id = folder.id,
                            name = folder.name,
                            coverUrl = folder.customCoverUri ?: folder.coverArtUrl ?: firstTrackArt,
                            tracks = tracks
                        )
                    }
                }
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue = emptyList()
            )

    private var homeContinuation: String? = null
    private var lastRequestedToken: String? = null
    private var lastLoadMoreTime: Long = 0L
    private val homeSeenTitles = mutableSetOf<String>()

    val playbackState = playbackController.playbackState

    init {
        viewModelScope.launch {
            playbackController.playbackState.collect { state ->
                val mediaId = state.currentMediaItem?.mediaId
                if (mediaId != null) {
                    _currentlyPlayingId.value = mediaId
                }
            }
        }
        loadHomeData()
        viewModelScope.launch {
            // Re-fetch only on actual sign-in / sign-out transitions, not avatar metadata refreshes
            userAccountManager.accountState
                .drop(1)
                .distinctUntilChanged { old, new -> old?.cookie == new?.cookie }
                .collect { loadHomeData() }
        }
        viewModelScope.launch {
            isOffline
                .drop(1)
                .distinctUntilChanged()
                .collect { offline ->
                    if (!offline) {
                        loadHomeData()
                    }
                }
        }
    }

    private var homeLoadJob: Job? = null

    fun selectCategory(category: HomeCategory) {
        val allCategory = _categories.value.firstOrNull() ?: defaultCategories[0]
        if (_selectedCategory.value == category) {
            if (category != allCategory) {
                _selectedCategory.value = allCategory
                loadHomeData(categoryParams = null, categoryLabel = null)
            }
            return
        }
        _selectedCategory.value = category
        loadHomeData(
            categoryParams = category.params,
            categoryLabel = category.name.takeUnless { category == allCategory }
        )
    }

    /**
     * Triggers the offline-first repository. 
     * Handles the complex state machine to ensure the user never sees a blank screen if cache exists.
     */
    fun loadHomeData(
        authToken: String? = null,
        categoryParams: String? = _selectedCategory.value.params,
        categoryLabel: String? = _selectedCategory.value.name.takeUnless { it == "All" }
    ) {
        homeContinuation = null
        lastRequestedToken = null
        lastLoadMoreTime = 0L
        homeSeenTitles.clear()
        homeLoadJob?.cancel()
        homeLoadJob = homeRepository.getHomeFeed(
            authToken = authToken,
            filterParams = categoryParams,
            categoryLabel = categoryLabel
        ).onEach { resource ->
            when (resource) {
                is Resource.Loading -> {
                    val data = resource.data?.shelves
                    if (!data.isNullOrEmpty()) {
                        _uiState.value = AdvancedHomeUiState.CachedDataSuccess(
                            shelves = data,
                            isFetchingFresh = true
                        )
                    } else {
                        _uiState.value = AdvancedHomeUiState.Loading
                    }
                }
                is Resource.Success -> {
                    homeContinuation = resource.data.continuationToken
                    resource.data.shelves.forEach { homeSeenTitles.add(it.title.lowercase().trim()) }
                    if (categoryParams == null && resource.data.chips.isNotEmpty()) {
                        val liveChips = resource.data.chips
                            .filter { it.title.isNotBlank() && !it.params.isNullOrBlank() }
                            .map { HomeCategory(it.title, it.params) }
                        if (liveChips.isNotEmpty()) {
                            val seen = hashSetOf("all")
                            val merged = buildList {
                                add(defaultCategories[0])
                                (liveChips + defaultCategories.drop(1)).forEach { chip ->
                                    if (seen.add(chip.name.lowercase().trim())) add(chip)
                                }
                            }
                            _categories.value = merged
                        }
                    }
                    _uiState.value = AdvancedHomeUiState.FreshDataSuccess(shelves = resource.data.shelves)
                }
                is Resource.Error -> {
                    val data = resource.data?.shelves
                    _uiState.value = AdvancedHomeUiState.Error(
                        message = resource.message,
                        cachedShelves = data,
                        confirmedOffline = resource.confirmedOffline,
                    )
                }
            }
        }.launchIn(viewModelScope)
    }

    fun loadMoreHome() {
        val token = homeContinuation ?: return
        if (_isLoadingMore.value) return
        if (token == lastRequestedToken) return

        val now = System.currentTimeMillis()
        if (now - lastLoadMoreTime < 350L) return

        lastLoadMoreTime = now
        lastRequestedToken = token
        _isLoadingMore.value = true

        viewModelScope.launch {
            try {
                com.varun.obsidian.core.network.AdaptiveLoadManager.awaitTurn(
                    com.varun.obsidian.core.network.AdaptiveLoadManager.LoadPriority.BACKGROUND
                )
                val feedResult = homeRepository.loadMoreHome(
                    token,
                    allowPodcasts = com.varun.obsidian.features.home.data.remote.HomeNetworkService.isPodcastCategoryLabel(_selectedCategory.value.name),
                )
                val currentShelves = when (val state = _uiState.value) {
                    is AdvancedHomeUiState.FreshDataSuccess -> state.shelves
                    is AdvancedHomeUiState.CachedDataSuccess -> state.shelves
                    else -> emptyList()
                }

                val addedShelves = feedResult.shelves.filter { shelf ->
                    val norm = shelf.title.lowercase().trim()
                    norm.isNotEmpty() && homeSeenTitles.add(norm)
                }

                homeContinuation = feedResult.continuationToken.takeIf { addedShelves.isNotEmpty() }
                if (addedShelves.isNotEmpty()) {
                    _uiState.value = AdvancedHomeUiState.FreshDataSuccess(currentShelves + addedShelves)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                com.varun.obsidian.core.utils.ObsidianLog.e("HomeViewModel", "Safe catch during pagination", e)
            } finally {
                _isLoadingMore.value = false
            }
        }
    }

    fun playTrack(track: HomeTrack, onTrackStart: () -> Unit, onError: (String) -> Unit) {
        if (com.varun.obsidian.core.data.repository.AudioStreamRepository.isCollectionBrowseId(track.videoId) ||
            track.type in setOf("album", "playlist", "artist", "podcast")
        ) {
            _currentlyPlayingId.value = null
            _loadingTrackId.value = null
            onError("Open this item to view its tracks.")
            return
        }
        _currentlyPlayingId.value = track.videoId
        _loadingTrackId.value = track.videoId
        viewModelScope.launch {
            try {
                val searchResult = SearchResult(
                    videoId = track.videoId.trim(),
                    title = track.title,
                    uploader = track.artist,
                    thumbnailUrl = track.thumbnailUrl,
                    type = track.type,
                    durationSeconds = track.durationSeconds
                )
                val mediaItem = musicService.buildMediaItem(searchResult)
                playbackController.playTrack(mediaItem)
                onTrackStart()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _currentlyPlayingId.value = null
                onError(e.message ?: "Playback error")
            } finally {
                _loadingTrackId.value = null
            }
        }
    }

    fun playPlaylist(tracks: List<HomeTrack>, startIndex: Int, onTrackStart: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            val track = tracks.getOrNull(startIndex) ?: return@launch
            val playableTracks = tracks.filterNot {
                com.varun.obsidian.core.data.repository.AudioStreamRepository.isCollectionBrowseId(it.videoId) ||
                    it.type in setOf("album", "playlist", "artist", "podcast")
            }
            if (playableTracks.isEmpty()) {
                onError("Unable to stream this track. Please try another.")
                return@launch
            }
            val mappedStartIndex = playableTracks.indexOfFirst { it.videoId == track.videoId }.takeIf { it >= 0 } ?: 0
            val startTrack = playableTracks[mappedStartIndex]
            _currentlyPlayingId.value = startTrack.videoId
            _loadingTrackId.value = startTrack.videoId
            try {
                val mediaItems = playableTracks.map { t ->
                    val searchResult = SearchResult(
                        videoId = t.videoId,
                        title = t.title,
                        uploader = t.artist,
                        thumbnailUrl = t.thumbnailUrl,
                        type = t.type
                    )
                    musicService.buildMediaItem(searchResult)
                }
                
                if (mediaItems.isNotEmpty()) {
                    playbackController.playPlaylist(
                        mediaItems = mediaItems,
                        startIndex = mappedStartIndex,
                        sourceType = QueueSourceType.HOME_FEED,
                        sourceId = startTrack.videoId
                    )
                    onTrackStart()
                } else {
                    onError("Unable to stream this track. Please try another.")
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                onError(e.message ?: "Playback error")
            } finally {
                _loadingTrackId.value = null
            }
        }
    }

    fun playDownloadedPlaylist(folder: OfflineDownloadedPlaylist, startIndex: Int = 0) {
        if (folder.tracks.isEmpty()) return
        val clampedStart = startIndex.coerceIn(0, folder.tracks.lastIndex)
        viewModelScope.launch {
            val mediaItems = withContext(Dispatchers.IO) {
                folder.tracks.map { t ->
                    musicService.buildMediaItem(
                        SearchResult(
                            videoId = t.videoId,
                            title = t.title,
                            uploader = t.artist,
                            thumbnailUrl = t.thumbnailUrl
                        ),
                        preferLocalDownload = true
                    )
                }
            }
            if (mediaItems.isNotEmpty()) {
                playbackController.playPlaylist(
                    mediaItems = mediaItems,
                    startIndex = clampedStart,
                    sourceType = QueueSourceType.PLAYLIST,
                    sourceId = folder.id.toString()
                )
            }
        }
    }
}
