package com.varun.obsidian.features.discovery

import android.content.Context
import android.net.Uri
import com.varun.obsidian.core.utils.ArtworkUtils
import com.varun.obsidian.features.player.normalizedArtistName
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import androidx.lifecycle.ViewModel
import com.varun.obsidian.core.sources.TrackMatcher
import com.varun.obsidian.core.sources.SourceStream
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import com.varun.obsidian.core.data.local.HistoryDao
import com.varun.obsidian.core.network.LyricsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.withTimeoutOrNull
import androidx.lifecycle.viewModelScope
import com.varun.obsidian.core.data.local.PlaylistDao
import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.data.repository.PlaylistRepository
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.music.SearchFilter
import com.varun.obsidian.features.home.data.repository.HomeRepository
import com.varun.obsidian.core.playback.PlaybackController
import com.varun.obsidian.features.home.data.local.HomeDao
import com.varun.obsidian.features.home.domain.model.HomeTrack
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class ArtistPortrait(val name: String, val target: String, val thumbnail: String? = null)

internal fun matchDiscoveryArtist(name: String, mapped: String?, rows: List<SearchResult>): ArtistPortrait {
    val artistRows = rows.filter { it.type == "artist" || it.videoId.startsWith("UC") }
    val match = mapped?.let { id -> artistRows.firstOrNull { it.videoId == id } }
        ?: artistRows.firstOrNull { normalizedArtistName(it.title) == normalizedArtistName(name) &&
            (mapped == null || it.videoId == mapped) }
    return ArtistPortrait(name, mapped ?: match?.videoId?.takeIf { it.isNotBlank() } ?: name,
        match?.thumbnailUrl?.takeIf { it.isNotBlank() })
}

internal data class DiscoverySearchState(
    val query: String = "",
    val results: List<HomeTrack> = emptyList(),
    val loading: Boolean = false,
    val error: Boolean = false,
    val resultGeneration: Int = 0,
)

internal data class DiscoveryState(
    val tracks: List<HomeTrack> = emptyList(),
    val loading: Boolean = true,
    val failed: Boolean = false,
    val refreshGeneration: Int = 0,
    val noNewTracks: Boolean = false,
    val following: Boolean = false,
)

internal data class StoryLyricsState(
    val videoId: String = "",
    val lines: List<com.varun.obsidian.core.music.LyricLine> = emptyList(),
    val matchedSource: com.varun.obsidian.core.music.lyrics.LyricsSource? = null,
    val providerStates: Map<com.varun.obsidian.core.music.lyrics.LyricsSource, com.varun.obsidian.core.music.lyrics.LyricsProviderState> = emptyMap(),
    val loading: Boolean = false,
    val completed: Boolean = false,
)

@HiltViewModel
internal class DiscoveryViewModel @Inject constructor(
    private val homeDao: HomeDao,
    private val homeRepository: HomeRepository,
    private val historyDao: HistoryDao,
    private val playlistDao: PlaylistDao,
    private val music: MusicService,
    private val playback: PlaybackController,
    private val library: PlaylistRepository,
    private val streams: AudioStreamRepository,
    private val lyrics: LyricsRepository,
    @ApplicationContext private val context: Context,
    preferences: com.varun.obsidian.core.data.local.UserPreferencesManager,
) : ViewModel() {
    private val _state = MutableStateFlow(DiscoveryState())
    val state = _state.asStateFlow()
    private val _storyLyrics = MutableStateFlow(StoryLyricsState())
    val storyLyrics = _storyLyrics.asStateFlow()
    private var storyLyricsJob: Job? = null
    private var storyLyricsTrackId: String? = null
    val playlists = library.allPlaylists
    val normalPlayback = playback.playbackState
    val motionArtworkEnabled = kotlinx.coroutines.flow.combine(
        preferences.showCanvasFlow,
        preferences.canvasOverCellularFlow,
        preferences.meteredConnectionFlow,
    ) { show, cellular, metered ->
        com.varun.obsidian.core.data.repository.SpotifyRepository.isAnimatedArtworkAllowedOnNetwork(
            showCanvas = show,
            canvasOverCellular = cellular,
            meteredConnection = metered,
        )
    }.stateIn(
        viewModelScope,
        kotlinx.coroutines.flow.SharingStarted.Eagerly,
        com.varun.obsidian.core.data.repository.SpotifyRepository.isAnimatedArtworkAllowedOnNetwork(
            showCanvas = preferences.showCanvas,
            canvasOverCellular = preferences.canvasOverCellular,
            meteredConnection = preferences.meteredConnection,
        ),
    )
    val audioEffectConfigFlow = preferences.spatial8dReverbConfigFlow
    fun currentAudioEffectConfig(): com.varun.obsidian.core.audio.Spatial8dReverbConfig =
        audioEffectConfigFlow.value
    private val memory = DiscoveryMemory(context)
    private val bestPart by lazy { DiscoveryBestPart(context.cacheDir, lyrics, viewModelScope) }
    private val shownIds = hashSetOf<String>()
    private val shownRecords = hashSetOf<String>()
    private val inventory = linkedMapOf<String, HomeTrack>()
    private val topics = mutableMapOf<String, String>()
    private val credits = mutableMapOf<String, Map<String, String>>()

    fun artistsFor(track: HomeTrack): List<String> {
        val mapped = credits[track.videoId] ?: return discoveryArtists(track.artist)
        return com.varun.obsidian.features.player.splitCreditLine(track.artist, artistBrowseIds = mapped)
            .map { it.name.trim() }.distinctBy(::artistKey)
    }
    private val related = mutableMapOf<String, Int>()
    private val genreCache = context.getSharedPreferences("discover_catalog_genres", Context.MODE_PRIVATE)
    private val tastePrefs = context.getSharedPreferences("discover_taste", Context.MODE_PRIVATE)
    private val radioTokenPrefs = context.getSharedPreferences("discover_radio_tokens", Context.MODE_PRIVATE)
    private val radioTokens = linkedMapOf<String, String>()
    private val radioDryPages = mutableMapOf<String, Int>()
    private val exhaustedRadios = mutableSetOf<String>()
    private val checkedGenres = mutableSetOf<String>()
    private var genreWork: Job? = null
    private val queries = mutableSetOf<String>()
    private val taste = DiscoveryTaste()
    private val engaged = mutableSetOf<String>()
    private val heard = mutableSetOf<String>()
    private var profile: DiscoveryProfile? = null
    private var observer: Job? = null
    private var fetch: Job? = null
    private var ranking: Job? = null
    private var current: HomeTrack? = null
    private var position = DiscoveryPosition()
    private var checkpoint: DiscoveryCheckpoint? = null
    fun initialPage() = resolveDiscoveryPosition(_state.value.tracks, position)
    fun checkpointFor(track: HomeTrack) = checkpoint?.takeIf { it.id == track.videoId }
    private var furthest = -1
    private var listenedMs = 0L
    private var seed: String? = null
    private var topicIndex = discoveryTopics.indices.random()
    private var pendingReset = false
    private var artistSeed: String? = null
    private val followedDisplayNames = mutableMapOf<String, String>()
    private val topicSettings = context.getSharedPreferences("discover_topics", Context.MODE_PRIVATE)
    private val _topicWeights = MutableStateFlow<Map<String, Int>>(emptyMap())
    val topicWeights = _topicWeights.asStateFlow()
    private val _clipSeconds = MutableStateFlow(DEFAULT_DISCOVERY_CLIP_SECONDS)
    val clipSeconds = _clipSeconds.asStateFlow()
    private val customTimelineStarts = linkedMapOf<String, Long>()
    private val _searchState = MutableStateFlow(DiscoverySearchState())
    val searchState = _searchState.asStateFlow()
    private val rankedSongSearch by lazy { com.varun.obsidian.features.search.RankedSongSearch(music) }
    private var searchJob: Job? = null
    private var queuedInterest = false
    private var preferredTopic: String? = null

    fun setClipSeconds(seconds: Int) {
        val normalized = normalizeDiscoveryClipSeconds(seconds)
        if (_clipSeconds.value == normalized) return
        _clipSeconds.value = normalized
        checkpoint = null
        topicSettings.edit().putInt("clip_seconds", normalized).apply()
    }

    fun customStartFor(videoId: String): Long? = synchronized(customTimelineStarts) {
        customTimelineStarts[videoId]
    }

    fun setCustomStart(videoId: String, startMs: Long) {
        if (videoId.isBlank()) return
        val safe = startMs.coerceAtLeast(0L)
        val encoded = synchronized(customTimelineStarts) {
            customTimelineStarts.remove(videoId)
            customTimelineStarts[videoId] = safe
            while (customTimelineStarts.size > 80) {
                customTimelineStarts.remove(customTimelineStarts.keys.first())
            }
            encodeCustomTimelineStarts(customTimelineStarts)
        }
        topicSettings.edit().putString("custom_starts", encoded).apply()
    }

    fun clearCustomStart(videoId: String) {
        val encoded = synchronized(customTimelineStarts) {
            if (customTimelineStarts.remove(videoId) == null) return
            encodeCustomTimelineStarts(customTimelineStarts)
        }
        topicSettings.edit().putString("custom_starts", encoded).apply()
    }

    fun updateSearchQuery(query: String) = requestSongs(query, submit = false)

    fun submitSearchQuery(query: String) = requestSongs(query, submit = true)

    private fun requestSongs(query: String, submit: Boolean) {
        val trimmed = query.trim()
        val previous = _searchState.value
        if (trimmed.isEmpty()) {
            clearSearch()
            return
        }
        if (previous.query.trim() == trimmed && !previous.error && (!submit || !previous.loading)) {
            _searchState.update { it.copy(query = query) }
            return
        }
        searchJob?.cancel()
        val generation = previous.resultGeneration + 1
        _searchState.value = DiscoverySearchState(query = query, loading = true, resultGeneration = generation)
        searchJob = viewModelScope.launch {
            if (!submit) delay(220)
            val outcome = try {
                withTimeoutOrNull(10_000L) { rankedSongSearch.searchSongs(trimmed, songsOnly = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            currentCoroutineContext().ensureActive()
            if (_searchState.value.resultGeneration != generation) return@launch
            val mapped = discoveryResultFilterSongs(outcome?.results.orEmpty()).map { result ->
                if (result.artistBrowseIds.isNotEmpty()) credits[result.videoId] = result.artistBrowseIds
                HomeTrack(
                    videoId = result.videoId,
                    title = result.title,
                    artist = result.uploader,
                    thumbnailUrl = ArtworkUtils.stripFastTier(result.thumbnailUrl),
                    durationSeconds = result.durationSeconds,
                    isOfficial = false,
                    type = "song",
                )
            }
            _searchState.update {
                it.copy(
                    results = mapped,
                    loading = false,
                    error = outcome == null || (outcome.unavailable && mapped.isEmpty()),
                )
            }
        }
    }

    fun clearSearch() {
        searchJob?.cancel()
        searchJob = null
        _searchState.update { DiscoverySearchState(resultGeneration = it.resultGeneration + 1) }
    }

    fun insertAndSelectTrack(track: HomeTrack, currentIndex: Int) {
        // An in-flight rerank captured the old deck. It must not remove the selected
        // item while the pager is jumping, or append a second copy after the jump.
        ranking?.cancel()
        pendingReset = false
        val currentList = _state.value.tracks
        val existing = currentList.indexOfFirst { it.videoId == track.videoId }
        val targetIndex: Int
        if (existing >= 0) {
            targetIndex = existing
            furthest = maxOf(furthest, existing)
        } else {
            val insertAt = if (currentList.isEmpty()) 0 else (currentIndex + 1).coerceIn(0, currentList.size)
            val updated = currentList.toMutableList().apply { add(insertAt, track) }
            targetIndex = insertAt
            furthest = if (insertAt <= furthest) furthest + 1 else insertAt
            _state.update { it.copy(tracks = updated, noNewTracks = false) }
        }
        // Only mark the explicitly chosen song as shown/removed so skipped-over queued tracks stay intact.
        shownIds += track.videoId
        shownRecords += recordingKey(track)
        inventory.remove(track.videoId)
        position = DiscoveryPosition(track.videoId, targetIndex)
        checkpoint = null
    }

    suspend fun resolveBestPartEvidence(track: HomeTrack): DiscoveryEvidence = try {
        bestPart.resolve(track)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ObsidianLog.w("DiscoverBestPart", e.javaClass.simpleName)
        DiscoveryEvidence()
    }

    fun matchedLyricsSource(track: HomeTrack): com.varun.obsidian.core.music.lyrics.LyricsSource? =
        lyrics.getMatchedSourceForTrack(track.title, track.artist)

    /**
     * Triggers all enabled lyrics providers in parallel (e.g. immediately when tapping the
     * Instagram button in Timeline) and live-selects the best synced lyrics — preferring
     * genuine word-synced lyrics over line-synced lyrics.
     */
    fun prefetchStoryLyrics(track: HomeTrack, forceRefresh: Boolean = false) {
        val current = _storyLyrics.value
        if (!forceRefresh && storyLyricsTrackId == track.videoId) {
            if (storyLyricsJob?.isActive == true || current.lines.isNotEmpty() || current.completed) {
                return
            }
        }
        storyLyricsJob?.cancel()
        storyLyricsTrackId = track.videoId
        _storyLyrics.value = StoryLyricsState(videoId = track.videoId, loading = true)

        storyLyricsJob = viewModelScope.launch {
            var bestLines: List<com.varun.obsidian.core.music.LyricLine> = emptyList()
            var bestSource: com.varun.obsidian.core.music.lyrics.LyricsSource? = null
            var bestIsWordSynced = false
            val durationMs = track.durationSeconds.coerceAtLeast(0) * 1_000L

            try {
                val winner = lyrics.getAdvancedLyricsWithProgress(
                    trackName = track.title,
                    artistName = track.artist,
                    durationMs = durationMs,
                    videoId = track.videoId,
                    onSourceStarted = { source ->
                        if (storyLyricsTrackId != track.videoId) return@getAdvancedLyricsWithProgress
                        _storyLyrics.update { st ->
                            if (st.videoId != track.videoId) st
                            else st.copy(providerStates = st.providerStates + (source to com.varun.obsidian.core.music.lyrics.LyricsProviderState.FETCHING))
                        }
                    },
                    onSourceResult = { source, state, found ->
                        if (storyLyricsTrackId != track.videoId) return@getAdvancedLyricsWithProgress
                        val timed = found?.filter { !it.isBackground && it.text.isNotBlank() && it.startTimeMs >= 0L }.orEmpty()
                        val hasTimed = timed.count { it.startTimeMs > 0L } >= 2
                        val hasWordSync = timed.any { !it.wordsAreSynthetic && it.words.isNotEmpty() }
                        val shouldPromote = when {
                            !hasTimed -> false
                            bestLines.isEmpty() -> true
                            hasWordSync && !bestIsWordSynced -> true
                            else -> false
                        }
                        if (shouldPromote) {
                            bestLines = found.orEmpty()
                            bestSource = source
                            bestIsWordSynced = hasWordSync
                        }
                        _storyLyrics.update { st ->
                            if (st.videoId != track.videoId) st
                            else st.copy(
                                lines = if (shouldPromote) bestLines else st.lines,
                                matchedSource = if (shouldPromote) bestSource else st.matchedSource,
                                providerStates = st.providerStates + (source to state),
                            )
                        }
                    },
                )
                if (storyLyricsTrackId != track.videoId) return@launch
                val finalLines = when {
                    bestIsWordSynced && bestLines.isNotEmpty() -> bestLines
                    winner.any { !it.wordsAreSynthetic && it.words.isNotEmpty() } -> winner
                    bestLines.isNotEmpty() -> bestLines
                    else -> winner
                }
                val finalSource = if (finalLines === winner) {
                    lyrics.getMatchedSourceForTrack(track.title, track.artist) ?: bestSource
                } else {
                    bestSource ?: lyrics.getMatchedSourceForTrack(track.title, track.artist)
                }
                _storyLyrics.update { st ->
                    if (st.videoId != track.videoId) st
                    else st.copy(
                        lines = finalLines,
                        matchedSource = finalSource,
                        loading = false,
                        completed = true,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                ObsidianLog.w("DiscoveryStory", "Auto lyrics prefetch failed: ${err.javaClass.simpleName}")
                if (storyLyricsTrackId == track.videoId) {
                    _storyLyrics.update { st ->
                        if (st.videoId != track.videoId) st
                        else st.copy(loading = false, completed = true)
                    }
                }
            }
        }
    }

    suspend fun fetchLyricsFromSource(
        track: HomeTrack,
        source: com.varun.obsidian.core.music.lyrics.LyricsSource,
        forceRefresh: Boolean = false,
    ): Pair<com.varun.obsidian.core.music.lyrics.LyricsProviderState, List<com.varun.obsidian.core.music.LyricLine>?> =
        try {
            lyrics.querySpecificSourceWithState(
                source = source,
                trackName = track.title,
                artistName = track.artist,
                durationMs = track.durationSeconds * 1_000L,
                videoId = track.videoId,
                forceRefresh = forceRefresh,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            com.varun.obsidian.core.music.lyrics.LyricsProviderState.UNAVAILABLE to null
        }

    fun adjustTopic(topic: String, direction: Int) {
        if (topic !in discoveryTopics || direction !in -1..1) return
        val value = if (_topicWeights.value[topic] == direction) 0 else direction
        topicSettings.edit().putInt(topic, value).apply()
        _topicWeights.update { it + (topic to value) }
        if (value > 0) {
            preferredTopic = topic
            queries.remove("$topic songs")
            requestInterest()
        }
        rerank()
    }

    private fun requestInterest() {
        if (observer?.isActive != true) return
        if (fetch?.isActive == true) queuedInterest = true else load()
    }

    private var loadedMemory = false
    private var lastTail: String? = null

    private fun readPersistedState(): Triple<Triple<Map<String, Int>, Map<String, Int>, String?>, Map<String, String>, Pair<Set<String>, Set<String>>> {
        val savedArtists = decodeDiscoveryWeights(tastePrefs.getString("artists", null))
        val savedTopics = decodeDiscoveryWeights(tastePrefs.getString("topics", null))
        val savedFocus = tastePrefs.getString("focus", null)
        val savedTokens = decodeDiscoveryTokens(radioTokenPrefs.getString("tokens", null))
        val heardPair = memory.read()
        return Triple(Triple(savedArtists, savedTopics, savedFocus), savedTokens, heardPair)
    }

    private fun saveTaste() {
        tastePrefs.edit()
            .putString("artists", encodeDiscoveryWeights(taste.artists))
            .putString("topics", encodeDiscoveryWeights(taste.topics))
            .putString("focus", taste.focus)
            .apply()
    }

    private fun saveRadioTokens() {
        while (radioTokens.size > 12) {
            radioTokens.remove(radioTokens.keys.first())
        }
        radioTokenPrefs.edit()
            .putString("tokens", encodeDiscoveryTokens(radioTokens))
            .apply()
    }

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    fun resume() {
        if (observer?.isActive == true) return
        observer = viewModelScope.launch {
            try {
                if (!loadedMemory) {
                    val loadedSettings = withContext(Dispatchers.IO) {
                        Triple(
                            discoveryTopics.associateWith { topicSettings.getInt(it, 0) },
                            normalizeDiscoveryClipSeconds(topicSettings.getInt("clip_seconds", DEFAULT_DISCOVERY_CLIP_SECONDS)),
                            decodeCustomTimelineStarts(topicSettings.getString("custom_starts", null)),
                        )
                    }
                    _topicWeights.value = loadedSettings.first
                    _clipSeconds.value = loadedSettings.second
                    synchronized(customTimelineStarts) {
                        customTimelineStarts.clear()
                        customTimelineStarts.putAll(loadedSettings.third)
                    }
                    val (savedTaste, savedTokens, heardPair) = withContext(Dispatchers.IO) {
                        readPersistedState()
                    }
                    taste.restore(savedTaste.first, savedTaste.second, savedTaste.third)
                    radioTokens.clear()
                    radioTokens.putAll(savedTokens)
                    shownIds += heardPair.first
                    shownRecords += heardPair.second
                    loadedMemory = true
                }
                val shelves = withContext(Dispatchers.IO) { homeDao.getAllHomeShelvesOnce()
                    .filterNot { it.shelf.id in setOf("shelf_listen_again", "shelf_user_playlists") }
                    .map { it.toDomainModel() } }
                shelves.forEach { shelf -> add(shelf.tracks, discoveryTopic(shelf.title)) }
                add(homeRepository.discoverFromPagedHome(), null)
                combine(playlistDao.discoveryLibrary(), historyDao.getRecentHistory(400), playlists) { rows, history, lists ->
                    val signals = rows.map { DiscoveryAffinity(it.videoId, it.title, it.artist, it.liked, it.artistCollection, it.playlist) }
                    val recent = history.map { DiscoveryHistory(it.videoId, it.title, it.uploader, it.playCount) }
                    val favoriteEntries = lists.mapNotNull { entry ->
                        com.varun.obsidian.features.library.favoriteArtistKey(entry)?.let { key ->
                            key to com.varun.obsidian.features.library.favoriteArtistTitle(entry)
                        }
                    }
                    val favorites = favoriteEntries.map { it.first }.toSet()
                    val next = DiscoveryProfile(signals, recent, favorites)
                    val labels = next.samples.mapNotNull { sample ->
                        (genreCache.getString(sample.id, null) ?: sample.topic)?.let { sample.id to it }
                    }.toMap()
                    Triple(next, labels, favoriteEntries.toMap())
                }.debounce(250L).distinctUntilChanged { old, new ->
                    old.first.knownIds == new.first.knownIds &&
                        old.first.likes == new.first.likes &&
                        old.first.followed == new.first.followed &&
                        old.second == new.second
                }.flowOn(Dispatchers.Default).collect { (next, labels, displayMap) ->
                    val before = profile
                    val first = before == null
                    val changed = before?.likes != next.likes
                    val newHistory = next.likes.isEmpty() && before?.samples?.firstOrNull() != next.samples.firstOrNull()
                    val added = next.followed - before?.followed.orEmpty()
                    profile = next
                    displayMap.forEach { (k, title) -> followedDisplayNames[artistKey(k)] = title }
                    topics.putAll(labels)
                    if (first || changed || newHistory) seed = next.radioSeeds().firstOrNull()?.id
                    if (added.isNotEmpty()) artistSeed = added.first()
                    val newlySaved = current?.takeIf {
                        it.videoId in next.saved && it.videoId !in before?.saved.orEmpty()
                    }
                    if (newlySaved != null) positive(newlySaved)
                    else if (first || changed || newHistory || added.isNotEmpty() || _state.value.tracks.isEmpty()) requestInterest()
                    rerank()
                    learnGenres(next)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ObsidianLog.w("Discover", e.javaClass.simpleName)
                _state.update { it.copy(loading = false, failed = true) }
            }
        }
    }

    // Use the same verified catalog matcher as downloads. Read a bounded, diverse
    // sample in the background, never uploading playlist names or local file IDs.
    private fun learnGenres(user: DiscoveryProfile) {
        genreWork?.cancel()
        genreWork = viewModelScope.launch {
            var requested = false
            for (sample in user.radioSeeds().filter { it.id !in topics && it.id !in checkedGenres }.take(10)) {
                delay(450)
                if (streams.isBackgroundResolvePaused()) break
                val genre = try {
                    ArtworkUtils.fetchVerifiedCatalogMetadata(sample.title, sample.artist)?.genre?.let(::discoveryTopic)
                } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                currentCoroutineContext().ensureActive()
                checkedGenres += sample.id
                if (genre == null) continue
                topics[sample.id] = genre
                genreCache.edit().putString(sample.id, genre).apply()
                current?.takeIf { sample.id == it.videoId && sample.id in engaged }?.let {
                    taste.react(it, genre, 10)
                    saveTaste()
                }
                rerank()
                if (!requested && "$genre songs" !in queries && !_state.value.following) {
                    requested = true
                    preferredTopic = genre
                    requestInterest()
                }
            }
        }
    }

    private fun add(tracks: List<HomeTrack>, topic: String?, similarity: Int = 0) {
        for (track in tracks) {
            if (track.type != "song" || !AudioStreamRepository.isValidYouTubeVideoId(track.videoId)) continue
            if (track.videoId in shownIds || recordingKey(track) in shownRecords || profile?.accepts(track) == false) continue
            inventory.putIfAbsent(track.videoId, track)
            if (similarity > 0) related[track.videoId] = maxOf(related[track.videoId] ?: 0, similarity)
            (topic ?: discoveryTopic(track.title))?.let { topics.putIfAbsent(track.videoId, it) }
        }
        while (inventory.size > 300) {
            val userProfile = profile
            // Evict the lowest-affinity item instead of blindly dropping the oldest inserted song.
            val evictKey = inventory.entries.minByOrNull { (id, item) ->
                val artistScore = discoveryArtists(item.artist).maxOfOrNull { a ->
                    val k = artistKey(a)
                    (userProfile?.artistScores?.get(k) ?: 0) + (taste.artists[k] ?: 0)
                } ?: 0
                val topicScore = topics[id]?.let { taste.topics[it] ?: 0 } ?: 0
                (related[id] ?: 0) + artistScore + topicScore
            }?.key ?: inventory.keys.first()
            inventory.remove(evictKey)
            related.remove(evictKey)
            credits.remove(evictKey)
            if (evictKey !in shownIds && evictKey !in userProfile?.knownIds.orEmpty()) topics.remove(evictKey)
        }
    }

    // Network responses can arrive after several swipes. Only replace the unseen suffix.
    private fun rerank() {
        val user = profile ?: return
        ranking?.cancel()
        val snapshot = _state.value
        val reset = pendingReset
        val pinned = if (reset) emptyList() else snapshot.tracks.take(furthest + 1)
        val pool = inventory.values.toList()
        val recentKeys = shownRecords.toHashSet()
        val labels = topics.toMap()
        val similarity = related.toMap()
        val mood = taste.snapshot()
        _topicWeights.value.forEach { (topic, weight) ->
            mood.topics[topic] = (mood.topics[topic] ?: 0) + weight * 32
        }
        val previous = current
        ranking = viewModelScope.launch {
            val tail = withContext(Dispatchers.Default) {
                rankDiscoveryTracks(pool, profile = user, taste = mood, topics = labels, excludedRecordings = recentKeys,
                    previous = previous, followingOnly = snapshot.following, related = similarity)
            }
            if (reset && tail.isEmpty() && fetch?.isActive == true) return@launch
            if (reset && tail.isNotEmpty()) {
                current = null
                position = DiscoveryPosition()
                checkpoint = null
                furthest = -1
                listenedMs = 0
                lastTail = null
                pendingReset = false
                _state.update { it.copy(tracks = tail, refreshGeneration = it.refreshGeneration + 1, noNewTracks = false) }
            } else if (!reset) {
                _state.update { it.copy(tracks = pinned + tail, noNewTracks = tail.isEmpty() && !it.loading) }
            } else {
                pendingReset = false
                _state.update { it.copy(noNewTracks = true) }
            }
        }
    }

    fun setFollowing(value: Boolean) {
        if (_state.value.following == value) return
        fetch?.cancel()
        fetch = null
        current = null
        position = DiscoveryPosition()
        checkpoint = null
        furthest = -1
        lastTail = null
        pendingReset = false
        queries.clear()
        _state.value = DiscoveryState(following = value, refreshGeneration = _state.value.refreshGeneration + 1)
        rerank()
        load()
    }

    fun load(replace: Boolean = false) {
        val user = profile ?: return resume()
        if (fetch?.isActive == true) {
            if (!replace) return
            fetch?.cancel()
        }
        pendingReset = pendingReset || replace
        _state.update { it.copy(loading = true, failed = false, noNewTracks = false) }
        fetch = viewModelScope.launch {
            var failed = false
            val before = inventory.size
            try {
                add(homeRepository.discoverFromPagedHome(), null)
                val following = _state.value.following
                val options = mutableListOf<Pair<String, String?>>()
                fun artist(name: String) {
                    val display = followedDisplayNames[artistKey(name)] ?: name
                    options += ("$display songs" to null)
                }
                fun genre(name: String) { options += ("$name songs" to name) }
                val styles = user.styleScores(topics)
                val favorites = user.followed.shuffled()
                val radios = user.radioSeeds()
                val alternate = discoveryTopics.indices.map { discoveryTopics[(topicIndex + it) % discoveryTopics.size] }
                    .filter { it != taste.lastTopic && (_topicWeights.value[it] ?: 0) >= 0 }
                    .sortedBy { if (it in styles) 1 else 0 }
                    .firstOrNull { "$it songs" !in queries }
                    ?: discoveryTopics.first { it != taste.lastTopic }.also { queries.clear() }
                topicIndex = (discoveryTopics.indexOf(alternate) + 1) % discoveryTopics.size
                if (!following) {
                    if (taste.explore || taste.periodic) genre(alternate)
                    preferredTopic?.let(::genre)
                    preferredTopic = null
                    taste.focus?.let(::genre)
                    seed?.takeIf { AudioStreamRepository.isValidYouTubeVideoId(it) }?.let {
                        options += ("radio:$it" to topics[it])
                    }
                }
                artistSeed?.let(::artist)
                artistSeed = null
                favorites.firstOrNull()?.let(::artist)
                if (!following) {
                    _topicWeights.value.filterValues { it > 0 }.keys.forEach(::genre)
                    styles.entries.sortedByDescending { it.value }.take(3).forEach { genre(it.key) }
                    radios.take(3).forEach { options += ("radio:" + it.id to (topics[it.id] ?: it.topic)) }
                }
                favorites.drop(1).take(5).forEach(::artist)
                if (!following) {
                    user.artistScores.entries.sortedByDescending { it.value }.take(5).forEach { artist(it.key) }
                    radios.drop(3).forEach { options += ("radio:" + it.id to (topics[it.id] ?: it.topic)) }
                    if (user.samples.isEmpty()) options += "trending songs" to null
                    genre(alternate)
                    options += "new releases songs" to null
                }
                val fresh = options.distinctBy { it.first }.filter { (key, _) ->
                    if (key.startsWith("radio:")) {
                        val seedId = key.substringAfter(':')
                        seedId !in exhaustedRadios && (key !in queries || seedId in radioTokens)
                    } else {
                        key !in queries
                    }
                }
                val chosen = fresh.ifEmpty {
                    queries.removeAll { !it.startsWith("radio:") }
                    val retryNonRadio = options.distinctBy { it.first }.filter { !it.first.startsWith("radio:") }
                    if (retryNonRadio.isNotEmpty()) retryNonRadio else {
                        queries.clear()
                        exhaustedRadios.clear()
                        radioDryPages.clear()
                        options.distinctBy { it.first }
                    }
                }
                val maxQueries = if (following) 4 else 3
                var attempted = 0
                for ((query, topic) in chosen) {
                    if (attempted >= maxQueries) break
                    attempted++
                    val isRadio = query.startsWith("radio:")
                    val seedId = if (isRadio) query.substringAfter(':') else ""
                    val prevToken = if (isRadio) radioTokens[seedId] else null
                    val response = try {
                        withTimeoutOrNull(9_000L) {
                            if (isRadio) music.getRadioTracks(seedId, continuationToken = prevToken)
                            else music.searchYouTubeMusic(query, filterParams = SearchFilter.SONGS.params)
                        }
                    } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                    if (response == null) { failed = true; continue }
                    val found = response.results
                    val beforeQuery = inventory.size
                    found.filter { it.artistBrowseIds.isNotEmpty() }.forEach { credits[it.videoId] = it.artistBrowseIds }
                    add(found.filter { it.type == "song" }.map {
                        HomeTrack(it.videoId, it.title, it.uploader, ArtworkUtils.stripFastTier(it.thumbnailUrl), it.durationSeconds, false, "song")
                    }, topic, similarity = when {
                        !isRadio -> 0
                        seedId in engaged -> 34
                        user.likesFirst -> 21
                        else -> 14
                    })
                    if (isRadio) {
                        val addedCount = inventory.size - beforeQuery
                        val step = nextRadioContinuationStep(
                            prevToken = prevToken,
                            nextToken = response.continuationToken,
                            addedCount = addedCount,
                            priorDryPages = radioDryPages[seedId] ?: 0,
                        )
                        if (step.token != null) {
                            radioTokens.remove(seedId)
                            radioTokens[seedId] = step.token
                            radioDryPages[seedId] = step.dryPages
                            saveRadioTokens()
                        } else {
                            radioTokens.remove(seedId)
                            radioDryPages.remove(seedId)
                            exhaustedRadios += seedId
                            queries += query
                            saveRadioTokens()
                        }
                    } else {
                        queries += query
                    }
                    rerank()
                    if (inventory.size >= before + 12 && !following && !taste.explore && before > 0 && !isRadio) break
                }
            } finally {
                if (isActive) {
                    _state.update { it.copy(loading = false, failed = failed && inventory.size <= before) }
                    fetch = null
                    rerank()
                    if (queuedInterest) {
                        queuedInterest = false
                        viewModelScope.launch { kotlinx.coroutines.yield(); if (observer?.isActive == true) load() }
                    }
                }
            }
        }
    }

    fun approachEnd(index: Int) {
        val state = _state.value
        val last = state.tracks.lastOrNull()?.videoId ?: return
        if (state.loading || index < state.tracks.lastIndex - 5 || lastTail == last) return
        lastTail = last
        load()
    }

    fun cardSettled(track: HomeTrack, index: Int) {
        position = DiscoveryPosition(track.videoId, index)
        if (current?.videoId == track.videoId) return
        checkpoint = null
        val prior = current
        if (prior != null && index > furthest) {
            val activeClipMs = discoveryClipDurationMs(_clipSeconds.value)
            taste.advance(prior, topics[prior.videoId], listenedMs, prior.videoId in engaged, activeClipMs)
            saveTaste()
            if (listenedMs >= discoveryStrongListenMs(activeClipMs)) {
                seed = prior.videoId
                if (prior.videoId !in exhaustedRadios) queries.remove("radio:${prior.videoId}")
            }
        }
        current = track
        listenedMs = 0
        heard(track)
        val keys = _state.value.tracks.asSequence().drop(furthest + 1).take((index - furthest).coerceAtLeast(0))
            .filter { it.videoId !in shownIds }.map { item ->
                shownIds += item.videoId
                recordingKey(item)
            }.toSet()
        furthest = maxOf(furthest, index)
        shownRecords += keys
        if (keys.isNotEmpty()) inventory.values.removeAll { it.videoId in shownIds }
        rerank()
        if (((taste.explore || taste.periodic) && !_state.value.following) || (seed != null && seed == prior?.videoId)) requestInterest()
    }

    fun heard(track: HomeTrack) {
        if (!heard.add(track.videoId)) return
        viewModelScope.launch(Dispatchers.IO) {
            try { memory.record(track) } catch (e: android.database.SQLException) {
                ObsidianLog.w("Discover", e.javaClass.simpleName)
            }
        }
    }

    fun listened(
        track: HomeTrack,
        position: Long,
        range: LongRange,
        clipDurationMs: Long = discoveryClipDurationMs(_clipSeconds.value),
    ) {
        if (track.videoId == current?.videoId) {
            listenedMs = maxOf(listenedMs, position)
            checkpoint = DiscoveryCheckpoint(track.videoId, position, range, clipDurationMs)
        }
    }

    fun positive(track: HomeTrack) {
        if (!engaged.add(track.videoId)) return
        heard(track)
        seed = track.videoId
        if (track.videoId !in exhaustedRadios) queries.remove("radio:${track.videoId}")
        val topic = topics[track.videoId] ?: discoveryTopic(track.title)?.also { topics[track.videoId] = it }
        taste.react(track, topic, 10)
        if (topic != null) {
            genreCache.edit().putString(track.videoId, topic).apply()
        } else if (!streams.isBackgroundResolvePaused() && track.videoId !in checkedGenres) {
            viewModelScope.launch {
                val genre = try {
                    withTimeoutOrNull(5_000L) {
                        ArtworkUtils.fetchVerifiedCatalogMetadata(track.title, track.artist)?.genre?.let(::discoveryTopic)
                    }
                } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                checkedGenres += track.videoId
                if (genre != null) {
                    topics[track.videoId] = genre
                    genreCache.edit().putString(track.videoId, genre).apply()
                    // Apply only the newly discovered topic weight — artist score was already added above.
                    taste.topics[genre] = ((taste.topics[genre] ?: 0) + 10).coerceIn(-24, 24)
                    saveTaste()
                    preferredTopic = genre
                    rerank()
                    requestInterest()
                }
            }
        }
        saveTaste()
        rerank()
        requestInterest()
    }

    fun lessLike(track: HomeTrack) {
        heard(track)
        taste.react(track, topics[track.videoId], -18)
        saveTaste()
        rerank()
        load()
    }

    private fun HomeTrack.target() = TrackMatcher.Target(title, artist, durationSeconds.takeIf { it > 0 })

    suspend fun resolveClip(
        track: HomeTrack,
        attempt: Int,
        low: Boolean,
        preload: Boolean,
        saved: LongRange?,
        maxKbpsOverride: Int? = if (low) 96 else 160,
    ): DiscoveryClip? = withContext(Dispatchers.IO) {
        if (preload && streams.isBackgroundResolvePaused()) return@withContext null
        val clipMs = discoveryClipDurationMs(_clipSeconds.value)
        val customStart = customStartFor(track.videoId)
        val evidence = if (!preload || (saved == null && customStart == null)) {
            async { resolveBestPartEvidence(track) }
        } else null
        try {
            val source = withTimeoutOrNull(if (low) 16_000L else 12_000L) {
                streams.getStream(track.videoId, track.target(), preferLocalDownload = attempt == 0,
                    isUserInitiated = !preload, previewMaxKbps = maxKbpsOverride)
            } ?: return@withContext null
            val uri = Uri.parse(source.url)
            val duration = if (canReadDiscoveryAudio(uri.scheme, uri.authority)) {
                localDiscoveryDuration(context, uri)
            } else null
            val ms = duration ?: (source.durationSec?.takeIf { it > 0 }
                ?: streams.getTarget(track.videoId)?.durationSec?.takeIf { it > 0 } ?: track.durationSeconds) * 1000L
            if (ms in 1 until clipMs) return@withContext null
            val usable = saved?.takeIf { (it.last - it.first) == clipMs && (ms <= 0L || it.last <= ms) }
            // Keep pre-start wait tightly bounded so music starts promptly even on slow lyrics/heatmap links.
            val detected = when {
                evidence != null -> withTimeoutOrNull(if (preload) 4_000L else 1_200L) { evidence.await() } ?: DiscoveryEvidence()
                ms in 1 until BestPart.MIN_SONG_MS -> DiscoveryEvidence()
                else -> withTimeoutOrNull(if (preload) 4_000L else 1_200L) { resolveBestPartEvidence(track) } ?: DiscoveryEvidence()
            }
            val bestPart = if (ms > 0L) detected.pick(ms) else BestPartStart(0L, BestPartStart.Source.FALLBACK)
            val bestRange = if (ms > 0L) detected.range(ms, clipMs) else null
            val customRange = if (customStart != null && ms > 0L) clampTimelineRange(customStart, ms, clipMs) else null
            val chosenRange = customRange ?: usable ?: bestRange
            DiscoveryClip(
                source = source,
                range = chosenRange,
                evidence = detected,
                durationMs = ms,
                bestPartRange = bestRange,
                bestPartSource = bestPart.source,
                isCustomRange = customRange != null,
            )
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            ObsidianLog.w("DiscoverPreview", e.javaClass.simpleName)
            null
        } finally {
            evidence?.cancel()
        }
    }

    fun rejectSource(track: HomeTrack, source: SourceStream) {
        if (source.url.startsWith("https://") || source.url.startsWith("http://"))
            streams.markStreamFailed(track.videoId, source.url)
    }

    fun onStreamRefused(track: HomeTrack, url: String, statusCode: Int) {
        if (url.startsWith("https://") || url.startsWith("http://")) {
            streams.onStreamHttpRefused(url, statusCode, track.videoId)
        }
    }

    private val artworkLikesInFlight = mutableSetOf<String>()

    fun likeFromArtwork(track: HomeTrack, onResult: (Boolean) -> Unit) {
        if (!artworkLikesInFlight.add(track.videoId)) return
        viewModelScope.launch {
            try {
                // Like is add-only; the repository's playlist track insertion is idempotent.
                library.likeTrack(track.asDiscoveryResult())
                positive(track)
                onResult(true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onResult(false)
            } finally {
                artworkLikesInFlight.remove(track.videoId)
            }
        }
    }

    fun close() {
        observer?.cancel()
        genreWork?.cancel()
        ranking?.cancel()
        fetch?.cancel()
        clearSearch()
        fetch = null
        observer = null
        queuedInterest = false
        pendingReset = false
        lastTail = null
        _state.update { it.copy(loading = false) }
    }

    fun homeRefreshed() {
        close()
        current = null
        checkpoint = null
        position = DiscoveryPosition()
        furthest = -1
        listenedMs = 0L
        inventory.clear()
        related.clear()
        queries.clear()
        _state.value = DiscoveryState(following = _state.value.following,
            refreshGeneration = _state.value.refreshGeneration + 1)
    }

    override fun onCleared() {
        memory.close()
    }

    private val portraitRequests = Semaphore(2)
    private val portraits = linkedMapOf<String, ArtistPortrait>()
    private val portraitFailedAt = mutableMapOf<String, Long>()

    fun artistFor(track: HomeTrack, name: String): ArtistPortrait {
        val mapped = credits[track.videoId]?.get(normalizedArtistName(name))
        return portraits[mapped ?: artistKey(name)]?.copy(name = name) ?: ArtistPortrait(name, mapped ?: name)
    }

    suspend fun resolvePortrait(track: HomeTrack, name: String): ArtistPortrait = portraitRequests.withPermit {
        val mapped = credits[track.videoId]?.get(normalizedArtistName(name))
        val key = mapped ?: artistKey(name)
        portraits[key]?.let { return@withPermit it.copy(name = name) }
        val lastFail = portraitFailedAt[key]
        if (lastFail != null && System.currentTimeMillis() - lastFail < 2L * 60_000L) {
            return@withPermit ArtistPortrait(name, mapped ?: name)
        }
        val rows = try {
            withTimeoutOrNull(3_500L) {
                music.searchYouTubeMusic(name, filterParams = SearchFilter.ARTISTS.params).results
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        currentCoroutineContext().ensureActive()
        val result = matchDiscoveryArtist(name, mapped, rows.orEmpty())
        if (rows != null) {
            portraitFailedAt.remove(key)
            if (portraits.size >= 160) portraits.remove(portraits.keys.first())
            portraits[key] = result
        } else {
            portraitFailedAt[key] = System.currentTimeMillis()
        }
        result
    }

    fun toggleArtist(name: String, track: HomeTrack, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            try {
                val favorite = playlists.firstOrNull().orEmpty()
                    .firstOrNull { PlaylistRepository.isArtistFavoritePlaylist(it, name) }
                val changed = if (favorite != null) library.removeArtistFavoritePlaylist(favorite.id, name)
                    else library.createArtistFavoritePlaylist(name, listOf(track.asDiscoveryResult())) > 0L
                if (changed && favorite == null) {
                    artistSeed = name
                    engaged += track.videoId
                    taste.artists[artistKey(name)] = 16
                    saveTaste()
                    rerank()
                } else if (changed) {
                    taste.artists.remove(artistKey(name))
                    saveTaste()
                    rerank()
                }
                onResult(changed)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onResult(false)
            }
        }
    }

    fun createAndAdd(name: String, track: HomeTrack, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            try {
                val id = library.createPlaylist(name)
                onResult(id > 0 && library.addTrackToPlaylist(id, track.asDiscoveryResult()))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onResult(false)
            }
        }
    }

    fun addToPlaylist(id: Long, track: HomeTrack, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            try {
                onResult(library.addTrackToPlaylist(id, track.asDiscoveryResult()))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onResult(false)
            }
        }
    }

    fun play(track: HomeTrack, onFailure: () -> Unit) {
        viewModelScope.launch {
            try {
                val item = music.buildMediaItem(
                    track.asDiscoveryResult()
                )
                playback.playTrack(item)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onFailure()
            }
        }
    }
}

internal fun HomeTrack.asDiscoveryResult() = SearchResult(videoId, title, artist, thumbnailUrl, type = type, durationSeconds = durationSeconds)

internal data class RadioContinuationStep(val token: String?, val dryPages: Int)

internal fun nextRadioContinuationStep(
    prevToken: String?,
    nextToken: String?,
    addedCount: Int,
    priorDryPages: Int,
    maxDryPages: Int = 2,
): RadioContinuationStep {
    val cleanNext = nextToken?.takeIf { it.isNotBlank() && it != prevToken } ?: return RadioContinuationStep(null, 0)
    val dryPages = if (addedCount > 0) 0 else priorDryPages + 1
    return if (dryPages >= maxDryPages) RadioContinuationStep(null, dryPages) else RadioContinuationStep(cleanNext, dryPages)
}

internal fun encodeDiscoveryWeights(weights: Map<String, Int>, limit: Int = 60): String =
    weights.entries
        .filter { it.key.isNotBlank() && it.value != 0 }
        .sortedByDescending { kotlin.math.abs(it.value) }
        .take(limit)
        .joinToString("\n") { (key, value) ->
            "${key.replace("\n", " ").replace("\t", " ")}\t${value.coerceIn(-24, 24)}"
        }

internal fun decodeDiscoveryWeights(raw: String?): Map<String, Int> {
    if (raw.isNullOrBlank()) return emptyMap()
    val out = linkedMapOf<String, Int>()
    raw.lineSequence().forEach { line ->
        val sep = line.indexOf('\t')
        if (sep <= 0) return@forEach
        val key = line.substring(0, sep)
        val value = line.substring(sep + 1).toIntOrNull() ?: return@forEach
        if (value != 0) out[key] = value.coerceIn(-24, 24)
    }
    return out
}

internal fun encodeDiscoveryTokens(tokens: Map<String, String>, limit: Int = 12): String =
    tokens.entries
        .filter { it.key.isNotBlank() && it.value.isNotBlank() }
        .toList()
        .takeLast(limit)
        .joinToString("\n") { (key, value) ->
            "${key.replace("\n", "").replace("\t", "")}\t${value.replace("\n", "").replace("\t", "")}"
        }

internal fun decodeDiscoveryTokens(raw: String?): Map<String, String> = buildMap {
    if (raw.isNullOrBlank()) return@buildMap
    raw.lineSequence().forEach { line ->
        val sep = line.indexOf('\t')
        if (sep <= 0) return@forEach
        val key = line.substring(0, sep)
        val value = line.substring(sep + 1)
        if (key.isNotBlank() && value.isNotBlank()) put(key, value)
    }
}
