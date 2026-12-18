package com.varun.obsidian.features.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.utils.TrackNormalizer
import com.varun.obsidian.core.playback.PlaybackController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import javax.inject.Inject
import com.varun.obsidian.core.utils.ObsidianLog
import com.varun.obsidian.core.data.local.SearchHistoryDao
import com.varun.obsidian.core.data.local.SearchHistoryEntity
import com.varun.obsidian.core.data.local.UserPreferencesManager
import com.varun.obsidian.core.music.MoodGenre
import com.varun.obsidian.core.music.MoodGenreSection
import com.varun.obsidian.core.music.SearchFilter
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal class SearchRequests {
    private val slots = Semaphore(3)
    suspend fun <T> run(request: suspend () -> T): T = slots.withPermit { request() }
}

internal fun catalogType(id: String, declared: String): String {
    if (declared != "song" && declared != "video") return declared
    if (com.varun.obsidian.core.data.repository.AudioStreamRepository.isValidYouTubeVideoId(id)) return declared
    return when {
        id.startsWith("UC") || id.startsWith("FE") -> "artist"
        id.startsWith("MPRE") || id.startsWith("OLAK5uy_") -> "album"
        id.startsWith("VL") || id.startsWith("PL") || id.startsWith("RD") || id.startsWith("UU") -> "playlist"
        else -> "unknown"
    }
}

sealed class ExploreUiState {
    object Loading : ExploreUiState()
    data class Success(val sections: List<MoodGenreSection>) : ExploreUiState()
    data class Error(val message: String) : ExploreUiState()
}

sealed class SearchUiState {
    object Idle : SearchUiState()
    object Loading : SearchUiState()
    data class Success(val spellCorrection: String? = null) : SearchUiState()
    data class Error(val message: String) : SearchUiState()
    object Empty : SearchUiState()
}

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val musicService: MusicService,
    private val playbackController: PlaybackController,
    private val accountManager: com.varun.obsidian.core.data.local.UserAccountManager,
    val searchHistoryDao: SearchHistoryDao,
    private val userPreferencesManager: UserPreferencesManager
) : ViewModel() {

    companion object {
        @Volatile
        private var cachedExplore: Pair<String, List<MoodGenreSection>>? = null
        @Volatile
        private var cachedSearchHistory: List<SearchResult>? = null
    }

    private val requests = SearchRequests()
    private val catalogKey: String
        get() = userPreferencesManager.region + "/" + java.util.Locale.getDefault().toLanguageTag() +
            "/" + System.identityHashCode(accountManager.accountState.value)
    private val cachedExploreSections get() = cachedExplore?.takeIf { it.first == catalogKey }?.second
    private var exploreJob: Job? = null
    private var activeKey: String? = null

    private val _isHistoryLoaded = MutableStateFlow(cachedSearchHistory != null)
    val isHistoryLoaded: StateFlow<Boolean> = _isHistoryLoaded.asStateFlow()

    private val _exploreState = MutableStateFlow<ExploreUiState>(
        cachedExploreSections?.let { ExploreUiState.Success(it) } ?: ExploreUiState.Loading
    )
    val exploreState: StateFlow<ExploreUiState> = _exploreState.asStateFlow()
    private var artworkJob: Job? = null

    private val _uiState = MutableStateFlow<SearchUiState>(SearchUiState.Idle)
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private val _artistResults = MutableStateFlow<List<SearchResult>>(emptyList())
    val artistResults: StateFlow<List<SearchResult>> = _artistResults.asStateFlow()

    private val _albumResults = MutableStateFlow<List<SearchResult>>(emptyList())
    val albumResults: StateFlow<List<SearchResult>> = _albumResults.asStateFlow()

    private val _playlistResults = MutableStateFlow<List<SearchResult>>(emptyList())
    val playlistResults: StateFlow<List<SearchResult>> = _playlistResults.asStateFlow()

    private val _selectedFilter = MutableStateFlow(SearchFilter.ALL)
    val selectedFilter: StateFlow<SearchFilter> = _selectedFilter.asStateFlow()

    private val _searchResultsList = MutableStateFlow<List<SearchResult>>(emptyList())
    val searchResultsList: StateFlow<List<SearchResult>> = _searchResultsList.asStateFlow()

    private val _loadingMore = MutableStateFlow(false)
    val loadingMore: StateFlow<Boolean> = _loadingMore.asStateFlow()

    private var continuationToken: String? = null
    private var currentSearchQuery: String = ""
    private data class CachedSearch(
        val results: List<SearchResult>,
        val continuation: String?,
        val top: SearchResult?,
        val artists: List<SearchResult>,
        val albums: List<SearchResult>,
        val playlists: List<SearchResult>
    )

    private val searchCache = android.util.LruCache<String, CachedSearch>(12)
    private var pageJob: Job? = null

    private fun cacheCurrentResults(key: String) {
        val rows = _searchResultsList.value
        if (rows.isEmpty()) return
        searchCache.put(key, CachedSearch(rows, continuationToken, _topMatch.value,
            _artistResults.value, _albumResults.value, _playlistResults.value))
    }

    private fun cancelSearchRequests() {
        searchJob?.cancel()
        pageJob?.cancel()
        _loadingMore.value = false
        continuationToken = null
    }

    private val _topMatch = MutableStateFlow<SearchResult?>(null)
    val topMatch: StateFlow<SearchResult?> = _topMatch.asStateFlow()

    // Optimistic: set immediately on tap BEFORE network resolves
    private val _currentlyPlayingId = MutableStateFlow<String?>(null)
    val currentlyPlayingId: StateFlow<String?> = _currentlyPlayingId.asStateFlow()

    val playbackState = playbackController.playbackState
    
    // Lazy-list keys demand unique identity: the search_history table is PRIMARY KEY(videoId),
    // but a corrupted/hand-edited DB or a legacy migration slip must never crash the UI.
    // Dedupe at the data boundary (first = most recent wins) and report anomalies in DEBUG.
    val searchHistory: StateFlow<List<SearchResult>> = searchHistoryDao.getSearchHistory()
        .map { entities ->
            val seen = HashSet<String>(entities.size)
            val deduped = ArrayList<SearchResult>(entities.size)
            for (entity in entities) {
                if (seen.add(entity.videoId)) deduped.add(entity.toSearchResult())
            }
            if (entities.size != deduped.size) {
                val dupes = entities.groupBy { it.videoId }.filter { it.value.size > 1 }.keys.take(5)
                ObsidianLog.w(
                    "SearchHistory",
                    "Duplicate videoIds collapsed at data boundary (raw=" + entities.size +
                        " deduped=" + deduped.size + " first=" + dupes + ")"
                )
            }
            deduped
        }
        .onEach {
            cachedSearchHistory = it
            _isHistoryLoaded.value = true
        }
        .stateIn(
            viewModelScope,
            kotlinx.coroutines.flow.SharingStarted.Eagerly,
            cachedSearchHistory ?: emptyList()
        )

    private val _searchSuggestions = MutableStateFlow<List<String>>(emptyList())
    val searchSuggestions: StateFlow<List<String>> = _searchSuggestions.asStateFlow()

    private val _typeaheadResults = MutableStateFlow<List<SearchResult>>(emptyList())
    val typeaheadResults: StateFlow<List<SearchResult>> = _typeaheadResults.asStateFlow()

    private var suggestionJob: Job? = null
    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(userPreferencesManager.regionFlow, accountManager.accountState) { _, _ ->
                catalogKey
            }.collect { key ->
                if (activeKey != null && activeKey != key) {
                    cancelSearchRequests()
                    suggestionJob?.cancel()
                    searchCache.evictAll()
                    _topMatch.value = null
                    _searchResultsList.value = emptyList()
                    _artistResults.value = emptyList()
                    _albumResults.value = emptyList()
                    _playlistResults.value = emptyList()
                    _typeaheadResults.value = emptyList()
                    _searchSuggestions.value = emptyList()
                    if (currentSearchQuery.isNotBlank() && _uiState.value !is SearchUiState.Idle) {
                        performSearch(currentSearchQuery)
                    }
                }
                activeKey = key
                loadExplore()
            }
        }
        viewModelScope.launch {
            playbackController.playbackState.collect { state ->
                val mediaId = state.currentMediaItem?.mediaId
                if (mediaId != null) {
                    _currentlyPlayingId.value = mediaId
                }
            }
        }
        refreshRegion()
    }

    fun refreshRegion() {
        viewModelScope.launch {
            userPreferencesManager.detectAndSyncNetworkRegion()
        }
    }

    fun loadExplore(force: Boolean = false) {
        val key = catalogKey
        val cached = cachedExploreSections
        exploreJob?.cancel()
        artworkJob?.cancel()
        if (!force && cached != null) {
            _exploreState.value = ExploreUiState.Success(cached)
            return
        }
        exploreJob = viewModelScope.launch {
            if (cached == null) _exploreState.value = ExploreUiState.Loading
            val sections = try {
                requests.run { musicService.getMoodAndGenres() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (cached == null) _exploreState.value = ExploreUiState.Error("Explore unavailable. Tap to retry.")
                return@launch
            }
            ensureActive()
            if (key != catalogKey) return@launch
            if (sections.isNotEmpty()) {
                cachedExplore = key to sections
                _exploreState.value = ExploreUiState.Success(sections)
                loadMoodGenreArtwork(sections)
            } else if (cached == null) {
                _exploreState.value = ExploreUiState.Error("No categories available. Tap to retry.")
            }
        }
    }

    /**
     * Resolves real covers asynchronously using Semaphore(4),
     * borrowing the first real thumbnail from each category's playlist shelves.
     */
    private fun loadMoodGenreArtwork(sections: List<MoodGenreSection>) {
        artworkJob?.cancel()
        artworkJob = viewModelScope.launch {
            val limiter = Semaphore(1)
            val key = catalogKey
            coroutineScope {
                sections.flatMap { it.items }.distinctBy { it.browseId to it.params }.forEach { item ->
                    launch {
                        val artwork = limiter.withPermit {
                            requests.run { musicService.getMoodGenreArtwork(item.browseId, item.params) }
                        } ?: return@launch
                        ensureActive()
                        if (key != catalogKey) return@launch
                        val current = (_exploreState.value as? ExploreUiState.Success)?.sections ?: return@launch
                        val updated = current.map { section ->
                            section.copy(
                                items = section.items.map { currentItem ->
                                    if (currentItem.browseId == item.browseId && currentItem.params == item.params) {
                                        currentItem.copy(thumbnailUrl = artwork)
                                    } else {
                                        currentItem
                                    }
                                }
                            )
                        }
                        cachedExplore = key to updated
                        _exploreState.value = ExploreUiState.Success(updated)
                    }
                }
            }
        }
    }

    /**
     * Called continuously as the user types.
     * Fetches autocomplete suggestions without triggering a full search or leaving the suggestions view.
     */
    fun onQueryChanged(query: String) {
        if (query.trim() != currentSearchQuery) cancelSearchRequests()
        suggestionJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            _searchSuggestions.value = emptyList()
            _typeaheadResults.value = emptyList()
            if (_uiState.value !is SearchUiState.Idle) {
                _uiState.value = SearchUiState.Idle
            }
            return
        }

        // If user was viewing previous search results and started editing query,
        // switch back to Idle so suggestions are visible while typing.
        if (_uiState.value !is SearchUiState.Idle) {
            _uiState.value = SearchUiState.Idle
        }

        suggestionJob = viewModelScope.launch {
            kotlinx.coroutines.delay(120L) // Responsive debounce for typing
            try {
                val data = requests.run { musicService.getSearchSuggestions(trimmed) }
                ensureActive()
                // Keep the query itself as the first suggestion (direct search action)
                val completions = listOf(trimmed) + data.queries.filterNot { it.equals(trimmed, ignoreCase = true) }
                _searchSuggestions.value = completions
                _typeaheadResults.value = data.entities.map(::sanitizeSearchResult).take(6)
            } catch (e: Exception) {
                if (e !is CancellationException) {
                    _searchSuggestions.value = emptyList()
                    _typeaheadResults.value = emptyList()
                }
            }
        }
    }

    /**
     * Called when user commits a search (pressing Enter on keyboard, clicking a suggestion, or voice search).
     */
    fun performSearch(query: String, filter: SearchFilter = _selectedFilter.value) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            clearSearch()
            return
        }

        if (trimmed == currentSearchQuery && filter == _selectedFilter.value && searchJob?.isActive == true) return
        cancelSearchRequests()
        currentSearchQuery = trimmed
        _selectedFilter.value = filter

        suggestionJob?.cancel()
        _searchSuggestions.value = emptyList()
        _typeaheadResults.value = emptyList()

        val cacheKey = "$catalogKey:${filter.name}:$trimmed"
        val cached = searchCache[cacheKey]
        if (cached != null) {
            _searchResultsList.value = cached.results
            continuationToken = cached.continuation
            _topMatch.value = cached.top
            _artistResults.value = cached.artists
            _albumResults.value = cached.albums
            _playlistResults.value = cached.playlists
            _uiState.value = SearchUiState.Success(null)
            return
        }

        _uiState.value = SearchUiState.Loading

        searchJob = viewModelScope.launch {
            val intent = SearchRanking.analyzeQuery(trimmed)
            val unavailable: Boolean
            try {
                val suggestionsDeferred = if (filter == SearchFilter.ALL || filter == SearchFilter.SONGS) {
                    async {
                        runCatching { requests.run { musicService.getSearchSuggestions(trimmed) } }
                            .getOrElse { if (it is CancellationException) throw it else null }
                    }
                } else {
                    null
                }

                if (filter == SearchFilter.ALL) {
                    val unfilteredDeferred = async {
                        runCatching { requests.run { musicService.searchYouTubeMusic(trimmed, null, null) } }
                            .getOrElse { if (it is CancellationException) throw it else null }
                    }
                    val songsDeferred = async {
                        runCatching { requests.run { musicService.searchYouTubeMusic(trimmed, null, SearchFilter.SONGS.params).results } }
                            .getOrElse { if (it is CancellationException) throw it else emptyList() }
                    }
                    val unfiltered = unfilteredDeferred.await()
                    unavailable = unfiltered == null || unfiltered.unavailable
                    val initial = unfiltered?.results.orEmpty().map(::sanitizeSearchResult)
                    val suggestions = suggestionsDeferred?.await()
                    val dedicatedSongs = songsDeferred.await()
                    // Reuse mixed shelves. Avoid another three calls when the provider is down.
                    fun shelf(type: String, category: SearchFilter) = async {
                        val found = initial.filter { it.type == type }
                        if (found.isNotEmpty() || unavailable) found else {
                            runCatching { requests.run { musicService.searchYouTubeMusic(trimmed, null, category.params).results } }
                                .getOrElse { if (it is CancellationException) throw it else emptyList() }
                                .map(::sanitizeSearchResult).filter { it.type == type }
                        }
                    }
                    val artistShelf = shelf("artist", SearchFilter.ARTISTS)
                    val albumShelf = shelf("album", SearchFilter.ALBUMS)
                    val playlistShelf = shelf("playlist", SearchFilter.PLAYLISTS)
                    val artists = artistShelf.await()
                    val albums = albumShelf.await()
                    val playlists = playlistShelf.await()

                    val suggestionEntities = suggestions?.entities.orEmpty().map(::sanitizeSearchResult)
                    val topSuggestionQuery = suggestions?.queries.orEmpty()
                        .firstOrNull { !it.equals(trimmed, ignoreCase = true) }

                    val suggestedArtists = suggestionEntities.filter { it.type == "artist" }
                    val suggestedAlbums = suggestionEntities.filter { it.type == "album" }
                    val suggestedPlaylists = suggestionEntities.filter { it.type == "playlist" }

                    val mergedArtists = (suggestedArtists + artists.map(::sanitizeSearchResult)).distinctBy { it.videoId }
                    val mergedAlbums = (suggestedAlbums + albums.map(::sanitizeSearchResult)).distinctBy { it.videoId }
                    val mergedPlaylists = (suggestedPlaylists + playlists.map(::sanitizeSearchResult)).distinctBy { it.videoId }

                    ensureActive()
                    _artistResults.value = mergedArtists
                    _albumResults.value = mergedAlbums
                    _playlistResults.value = mergedPlaylists

                    val unfilteredPlayable = unfiltered?.results
                        ?.filter { it.type == "song" || it.type == "video" }
                        .orEmpty()
                    val rankedPlayable = if (unavailable && dedicatedSongs.isEmpty()) emptyList() else buildRankedSongs(
                        rawQuery = trimmed,
                        intent = intent,
                        baseSongs = dedicatedSongs + unfilteredPlayable,
                        suggestionEntities = suggestionEntities,
                        topSuggestionQuery = topSuggestionQuery,
                        knownPlaylists = mergedPlaylists
                    )

                    val queryVersions = com.varun.obsidian.core.sources.TrackMatcher.extractAlteredVersions(trimmed)
                    val explicitTop = unfiltered?.topMatch?.let(::sanitizeSearchResult)?.takeIf { top ->
                        val topVersions = com.varun.obsidian.core.sources.TrackMatcher.extractAlteredVersions(top.title)
                        (topVersions - queryVersions).isEmpty()
                    }
                    val enrichedExplicitTop = explicitTop?.let { top ->
                        rankedPlayable.firstOrNull { it.videoId == top.videoId } ?: top
                    }
                    val exactArtist = mergedArtists.firstOrNull {
                        it.title.equals(trimmed, ignoreCase = true) ||
                            TrackNormalizer.normalizeArtist(it.title) == intent.coreQuery
                    }
                    val exactAlbum = mergedAlbums.firstOrNull {
                        it.title.equals(trimmed, ignoreCase = true) ||
                            TrackNormalizer.normalizeTitle(it.title) == intent.coreQuery
                    }
                    val exactSong = rankedPlayable.firstOrNull {
                        it.title.equals(trimmed, ignoreCase = true) ||
                            TrackNormalizer.normalizeTitle(it.title) == intent.coreQuery
                    }
                    val topFamousSong = exactSong ?: rankedPlayable.firstOrNull()
                    val bestSongCandidate = when {
                        exactSong != null -> exactSong
                        enrichedExplicitTop != null &&
                            enrichedExplicitTop.type in setOf("song", "video") &&
                            (topFamousSong == null || enrichedExplicitTop.views >= topFamousSong.views) -> enrichedExplicitTop
                        else -> topFamousSong
                    }

                    val isPureArtistSearch = !intent.wantsSongsExplicitly &&
                        !intent.wantsEditorialOrSoundtrack &&
                        !intent.preferLatest &&
                        exactArtist != null &&
                        (exactArtist.videoId.startsWith("UC") || exactArtist.videoId.startsWith("FE")) &&
                        exactSong == null

                    val resolvedTopMatch = when {
                        (intent.wantsSongsExplicitly || intent.wantsEditorialOrSoundtrack || intent.preferLatest) && bestSongCandidate != null -> bestSongCandidate
                        isPureArtistSearch -> exactArtist
                        bestSongCandidate != null && (exactSong != null || enrichedExplicitTop?.type in setOf("song", "video") || enrichedExplicitTop == null) -> bestSongCandidate
                        enrichedExplicitTop != null -> enrichedExplicitTop
                        exactAlbum != null && (exactAlbum.videoId.startsWith("MPRE") || exactAlbum.videoId.startsWith("OLAK5uy_")) -> exactAlbum
                        suggestionEntities.isNotEmpty() -> suggestionEntities.first()
                        mergedArtists.isNotEmpty() && (mergedArtists.first().videoId.startsWith("UC") || mergedArtists.first().videoId.startsWith("FE")) -> mergedArtists.first()
                        mergedAlbums.isNotEmpty() && (mergedAlbums.first().videoId.startsWith("MPRE") || mergedAlbums.first().videoId.startsWith("OLAK5uy_")) -> mergedAlbums.first()
                        else -> unfiltered?.results?.firstOrNull()?.let(::sanitizeSearchResult)
                    }
                    ensureActive()
                    _topMatch.value = resolvedTopMatch

                    val seen = HashSet<String>()
                    val fullAllResults = ArrayList<SearchResult>()
                    rankedPlayable.forEach { if (seen.add(it.videoId)) fullAllResults.add(it) }
                    unfiltered?.results?.map(::sanitizeSearchResult)
                        ?.forEach { if (seen.add(it.videoId)) fullAllResults.add(it) }
                    mergedArtists.forEach { if (seen.add(it.videoId)) fullAllResults.add(it) }
                    mergedAlbums.forEach { if (seen.add(it.videoId)) fullAllResults.add(it) }
                    mergedPlaylists.forEach { if (seen.add(it.videoId)) fullAllResults.add(it) }

                    _searchResultsList.value = fullAllResults
                    continuationToken = unfiltered?.continuationToken
                    cacheCurrentResults(cacheKey)
                } else {
                    val response = requests.run { musicService.searchYouTubeMusic(trimmed, null, filter.params) }
                    unavailable = response.unavailable
                    val baseSanitized = response.results.map(::sanitizeSearchResult)
                    val finalResults = when (filter) {
                        SearchFilter.SONGS -> {
                            val suggestions = suggestionsDeferred?.await()
                            val suggestionEntities = suggestions?.entities.orEmpty().map(::sanitizeSearchResult)
                            val topSuggestionQuery = suggestions?.queries.orEmpty()
                                .firstOrNull { !it.equals(trimmed, ignoreCase = true) }
                            buildRankedSongs(
                                rawQuery = trimmed,
                                intent = intent,
                                baseSongs = baseSanitized,
                                suggestionEntities = suggestionEntities,
                                topSuggestionQuery = topSuggestionQuery,
                                knownPlaylists = emptyList()
                            )
                        }
                        SearchFilter.VIDEOS -> SearchRanking.rankResults(baseSanitized, trimmed)
                        else -> baseSanitized
                    }
                    ensureActive()
                    _searchResultsList.value = finalResults
                    continuationToken = response.continuationToken
                    cacheCurrentResults(cacheKey)
                }

                _uiState.value = when {
                    _searchResultsList.value.isNotEmpty() || (filter == SearchFilter.ALL && _topMatch.value != null) ->
                        SearchUiState.Success(null)
                    unavailable -> SearchUiState.Error(
                        com.varun.obsidian.core.music.MusicService.catalogUnsupportedMessage()
                            ?: "Search is unavailable. Check your connection and try again."
                    )
                    else -> SearchUiState.Empty
                }
            } catch (e: Exception) {
                if (e !is CancellationException) {
                    _uiState.value = SearchUiState.Error(e.message ?: "Failed to load results")
                }
            }
        }
    }

    /**
     * Builds the unified ranked song list used identically by both "All -> Songs" and the dedicated "Songs" tab,
     * seeding with YT Music's live search suggestion entities/queries before merging filtered results.
     */
    private suspend fun buildRankedSongs(
        rawQuery: String,
        intent: SearchRanking.QueryIntent,
        baseSongs: List<SearchResult>,
        suggestionEntities: List<SearchResult>,
        topSuggestionQuery: String?,
        knownPlaylists: List<SearchResult>
    ): List<SearchResult> {
        val suggestionPlayables = suggestionEntities.filter { it.type == "song" || it.type == "video" }
        val suggestionCollections = suggestionEntities.filter {
            (it.type == "playlist" || it.type == "album") &&
                (it.videoId.startsWith("VL") || it.videoId.startsWith("PL") ||
                    it.videoId.startsWith("MPRE") || it.videoId.startsWith("OLAK"))
        }
        val seedSongs = (suggestionPlayables + baseSongs).map(::sanitizeSearchResult).filter { it.type == "song" || it.type == "video" }
        val supplement = if (!SearchRanking.hasStrongMatches(seedSongs, rawQuery) ||
            intent.wantsEditorialOrSoundtrack ||
            intent.preferLatest ||
            suggestionPlayables.isNotEmpty() && seedSongs.distinctBy { it.videoId }.size < 10
        ) {
            fetchBroadSongSupplement(
                rawQuery = rawQuery,
                intent = intent,
                knownPlaylists = (suggestionCollections + knownPlaylists).distinctBy { it.videoId },
                topSuggestionQuery = topSuggestionQuery
            ).map(::sanitizeSearchResult)
        } else {
            emptyList()
        }
        val suggestedIds = suggestionPlayables.mapTo(HashSet()) { it.videoId }
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            SearchRanking.rankResults(seedSongs + supplement.filter { it.type == "song" || it.type == "video" }, rawQuery, suggestedIds)
        }
    }

    /**
     * Supplements thin SONGS results for broad, latest, artist, movie, or soundtrack queries
     * via stripped core queries, YT Music's top autocomplete query, videos, and top playlists/albums.
     */
    private suspend fun fetchBroadSongSupplement(
        rawQuery: String,
        intent: SearchRanking.QueryIntent,
        knownPlaylists: List<SearchResult>,
        topSuggestionQuery: String? = null
    ): List<SearchResult> = coroutineScope {
        val coreQuery = intent.coreQuery
        val coreSongsDeferred: Deferred<List<SearchResult>>? = if (coreQuery.isNotBlank() && !coreQuery.equals(rawQuery, ignoreCase = true)) {
            async {
                runCatching { requests.run { musicService.searchYouTubeMusic(coreQuery, null, SearchFilter.SONGS.params).results } }
                    .getOrElse { if (it is CancellationException) throw it else emptyList() }
            }
        } else {
            null
        }
        val suggestionQueryDeferred: Deferred<List<SearchResult>>? = if (!topSuggestionQuery.isNullOrBlank() &&
            !topSuggestionQuery.equals(rawQuery, ignoreCase = true) &&
            !topSuggestionQuery.equals(coreQuery, ignoreCase = true)
        ) {
            async {
                runCatching { requests.run { musicService.searchYouTubeMusic(topSuggestionQuery, null, SearchFilter.SONGS.params).results } }
                    .getOrElse { if (it is CancellationException) throw it else emptyList() }
            }
        } else {
            null
        }
        val videosDeferred = async {
            runCatching { requests.run { musicService.searchYouTubeMusic(rawQuery, null, SearchFilter.VIDEOS.params).results } }
                .getOrElse { if (it is CancellationException) throw it else emptyList() }
        }
        val playlistTracksDeferred: Deferred<List<SearchResult>>? = if (intent.wantsEditorialOrSoundtrack || intent.preferLatest) {
            async {
                val collections = knownPlaylists.ifEmpty {
                    runCatching { requests.run { musicService.searchYouTubeMusic(rawQuery, null, SearchFilter.PLAYLISTS.params).results } }
                        .getOrElse { if (it is CancellationException) throw it else emptyList() }
                }
                collections
                    .filter {
                        it.videoId.startsWith("VL") || it.videoId.startsWith("PL") ||
                            it.videoId.startsWith("MPRE") || it.videoId.startsWith("OLAK")
                    }
                    .take(2)
                    .map { collection ->
                        async {
                            runCatching { kotlinx.coroutines.withTimeoutOrNull(3500L) { requests.run { musicService.getFolder(collection.videoId)?.tracks?.take(40) } }.orEmpty() }
                                .getOrElse { if (it is CancellationException) throw it else emptyList() }
                        }
                    }
                    .awaitAll()
                    .flatten()
                    .filter { it.videoId.isNotBlank() && it.type in setOf("song", "video") }
            }
        } else {
            null
        }

        val coreSongs = coreSongsDeferred?.await().orEmpty()
        val suggestionQuerySongs = suggestionQueryDeferred?.await().orEmpty()
        val videos = videosDeferred.await()
        val playlistTracks = playlistTracksDeferred?.await().orEmpty()
        suggestionQuerySongs + coreSongs + playlistTracks + videos
    }

    /**
     * Tapping a search filter pill switches the active category and queries the corresponding filter.
     */
    fun onFilterChange(newFilter: SearchFilter) {
        if (_selectedFilter.value == newFilter) return
        _selectedFilter.value = newFilter
        if (currentSearchQuery.isNotBlank()) {
            performSearch(currentSearchQuery, newFilter)
        }
    }

    /**
     * Loads the next page of results for the currently active filter when scrolling near the end.
     */
    fun loadMoreSearchResults() {
        val token = continuationToken ?: return
        if (_loadingMore.value || currentSearchQuery.isBlank()) return
        _loadingMore.value = true

        val currentFilter = _selectedFilter.value
        val query = currentSearchQuery
        val cacheKey = "$catalogKey:${currentFilter.name}:$query"

        pageJob = viewModelScope.launch {
            try {
                val response = requests.run { musicService.searchYouTubeMusic(query, token, currentFilter.params) }
                ensureActive()
                if (response.unavailable) return@launch
                continuationToken = response.continuationToken?.takeUnless { it == token }
                val currentList = _searchResultsList.value
                val seenIds = currentList.map { it.videoId }.toHashSet()
                val newItems = response.results.map(::sanitizeSearchResult).filter { seenIds.add(it.videoId) }
                val merged = currentList + newItems
                _searchResultsList.value = merged
                cacheCurrentResults(cacheKey)
            } catch (e: Exception) {
                // Continuation network error ignored gracefully
            } finally {
                if (coroutineContext[Job]?.isActive == true) _loadingMore.value = false
            }
        }
    }

    private fun sanitizeSearchResult(item: SearchResult): SearchResult {
        val sanitizedType = catalogType(item.videoId, item.type)

        val (cleanArtist, parsedViews) = TrackNormalizer.parseSubtitleArtistAndViews(item.uploader)
        val finalUploader = when {
            cleanArtist.isNotBlank() && !TrackNormalizer.isMetadataNoiseToken(cleanArtist) -> cleanArtist
            !TrackNormalizer.isMetadataNoiseToken(item.uploader) -> item.uploader
            else -> ""
        }
        val finalViews = if (item.views > 0L) item.views else parsedViews

        return item.copy(
            type = sanitizedType,
            uploader = finalUploader,
            views = finalViews,
            subtitle = null
        )
    }

    /**
     * Compatibility wrapper for performSearch
     */
    fun search(query: String) {
        performSearch(query)
    }

    /**
     * Clears all search results, suggestions, and triggers, returning state to Idle.
     */
    fun clearSearch() {
        suggestionJob?.cancel()
        cancelSearchRequests()
        currentSearchQuery = ""
        _selectedFilter.value = SearchFilter.ALL
        _searchSuggestions.value = emptyList()
        _typeaheadResults.value = emptyList()
        _searchResultsList.value = emptyList()
        _artistResults.value = emptyList()
        _albumResults.value = emptyList()
        _playlistResults.value = emptyList()
        _topMatch.value = null
        continuationToken = null
        _uiState.value = SearchUiState.Idle
        refreshRegion()
    }

    /**
     * The UI morphs instantly on tap; no waiting for network.
     */
    fun playTrack(result: SearchResult, onMiniPlayerShow: () -> Unit, onError: (String) -> Unit) {
        val cleanResult = sanitizeSearchResult(result)
        if (cleanResult.type != "song" && cleanResult.type != "video") {
            onError("Select a playable track.")
            return
        }
        // Optimistic: set the playing ID immediately so the UI reflects the choice instantly
        _currentlyPlayingId.value = cleanResult.videoId
        
        viewModelScope.launch {
            searchHistoryDao.insertOrUpdate(SearchHistoryEntity.fromSearchResult(cleanResult, System.currentTimeMillis()))
        }

        viewModelScope.launch {
            try {
                val mediaItem = musicService.buildMediaItem(cleanResult)
                if (mediaItem != null) {
                    playbackController.playTrack(mediaItem)
                    onMiniPlayerShow()
                } else {
                    _currentlyPlayingId.value = null
                    onError("Playback failed")
                }
            } catch (e: Exception) {
                _currentlyPlayingId.value = null
                onError(e.message ?: "Playback failed")
            }
        }
    }
    
    fun removeSearchTrack(videoId: String) {
        viewModelScope.launch {
            searchHistoryDao.deleteTrack(videoId)
        }
    }
}

