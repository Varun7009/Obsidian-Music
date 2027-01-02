package com.varun.obsidian.features.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.varun.obsidian.core.data.local.PlaylistEntity
import com.varun.obsidian.core.data.repository.PlaylistRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.core.music.lyrics.LyricsSource
import com.varun.obsidian.core.music.lyrics.LyricsProviderState
import com.varun.obsidian.core.network.LyricsRepository
import com.varun.obsidian.core.data.repository.DownloadRepository
import com.varun.obsidian.core.download.DownloadManager
import com.varun.obsidian.core.music.lyrics.LyricsTranslation
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import com.varun.obsidian.core.data.local.UserPreferencesManager
import com.varun.obsidian.core.utils.ObsidianLog

/**
 * THE single current-lyrics state (single-writer contract).
 *
 * Everything the lyrics UI needs to know about the CURRENT track's lyrics lives here:
 * which media identity the lyrics belong to, the parsed lines, and the loading flag.
 * No separate async flow may mutate lyrics/loading independently — every update goes
 * through this one state object, so lyrics can never describe a different track than
 * the one being displayed.
 */
data class LyricsPlaybackState(
    /** Media identity (ExoPlayer mediaId) these lyrics belong to. */
    val mediaId: String? = null,
    val title: String? = null,
    val artist: String? = null,
    /** Duration the fetch was gated with (used for provider-side duration matching). */
    val durationMs: Long = -1L,
    val lines: List<LyricLine> = emptyList(),
    val isLoading: Boolean = false,
    /** Which provider's lyrics are currently SELECTED (user's choice or auto-selected). */
    val source: LyricsSource? = null,
    /**
     * Which provider's lyrics are actually DISPLAYED on screen. May differ from [source]
     * when a fallback or the first-arriving provider is shown before the user's preferred
     * provider responds. The provider pill highlights this, not [source].
     */
    val displaySource: LyricsSource? = null
)

@HiltViewModel
class PlayerActionViewModel @Inject constructor(
    private val playlistRepository: PlaylistRepository,
    private val lyricsRepository: LyricsRepository,
    private val downloadRepository: DownloadRepository,
    private val downloadManager: DownloadManager,
    val userPreferencesManager: UserPreferencesManager,
    val crossfadeCoordinator: com.varun.obsidian.core.playback.CrossfadeCoordinator,
    audioQualityStore: com.varun.obsidian.core.audio.AudioQualityStore,
    private val playbackController: com.varun.obsidian.core.playback.PlaybackController,
    val musicService: com.varun.obsidian.core.music.MusicService,
    val jadooDspManager: com.varun.obsidian.core.audio.dsp.JadooDspManager,
    val listenTogetherManager: com.varun.obsidian.core.social.listentogether.ListenTogetherManager,
) : ViewModel() {

    suspend fun getTrackLinks(videoId: String): com.varun.obsidian.core.music.TrackLinks? {
        return musicService.getTrackLinks(videoId)
    }

    private companion object {
        const val TAG = "PlayerActionVM"
    }

    fun updatePositionSilently(position: Long) {
        playbackController.updatePositionSilently(position)
    }

    val playlists: StateFlow<List<PlaylistEntity>> = playlistRepository.onlinePlaylists.map { list ->
        list.filter { !it.isLikedSongs && !it.isDownloadFolder }
    }.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val downloadFolders: StateFlow<List<PlaylistEntity>> = downloadRepository.getDownloadFolders()
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val downloads: StateFlow<List<com.varun.obsidian.core.data.local.DownloadEntity>> = downloadRepository.getAllDownloads()
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val crossfadeState: StateFlow<com.varun.obsidian.core.playback.CrossfadeCoordinator.CrossfadeState> =
        crossfadeCoordinator.crossfadeState

    /**
     * Authoritative per-mediaId audio quality (FLAC bit depth etc.), published by
     * AudioStreamRepository BEFORE the player opens each source — the single source
     * of truth consumed by every quality label, so rapid track switches can never
     * show a stale bit depth.
     */
    val audioQuality: StateFlow<Map<String, com.varun.obsidian.core.audio.AudioQuality>> =
        audioQualityStore.state
            .map { it.byMediaId }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    val incomingPositionFlow: StateFlow<Long> = crossfadeCoordinator.crossfadeState
        .map { it.incomingPositionMs }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0L)

    // ── Lyrics: ONE state object, ONE writer ─────────────────────────────────
    private val _lyricsState = MutableStateFlow(LyricsPlaybackState())
    val lyricsState: StateFlow<LyricsPlaybackState> = _lyricsState.asStateFlow()

    /** UI-compatible derived flow: the current track's lyric lines. */
    val lyrics: StateFlow<List<LyricLine>> = _lyricsState
        .map { it.lines }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val isLyricsLoading: StateFlow<Boolean> = _lyricsState
        .map { it.isLoading }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _lyricsProviderStates = MutableStateFlow<Map<LyricsSource, LyricsProviderState>>(
        LyricsSource.entries.associateWith { LyricsProviderState.NOT_FETCHED }
    )
    val lyricsProviderStates: StateFlow<Map<LyricsSource, LyricsProviderState>> =
        _lyricsProviderStates.asStateFlow()

    val currentLyricsSource: StateFlow<LyricsSource?> = _lyricsState
        .map { it.source }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The provider whose lyrics are actually on screen (may differ from [currentLyricsSource] during auto-fallback). */
    val currentDisplaySource: StateFlow<LyricsSource?> = _lyricsState
        .map { it.displaySource ?: it.source }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Track-isolated cache: keyed strictly by "$songKey:${source.name}" so results never cross between tracks. */
    private val providerCache = java.util.concurrent.ConcurrentHashMap<String, List<LyricLine>>()
    private val trackActiveSourceCache = java.util.concurrent.ConcurrentHashMap<String, LyricsSource>()
    private val trackProviderStatesCache = java.util.concurrent.ConcurrentHashMap<String, Map<LyricsSource, LyricsProviderState>>()
    @Volatile
    private var selectedLyricsSource: LyricsSource? = null
    /** The source whose lines are actually visible — set atomically with each publishIfCurrent call. */
    @Volatile
    private var displayLyricsSource: LyricsSource? = null
    private val manualProviderJobs = mutableMapOf<LyricsSource, Job>()
    @Volatile
    private var lyricsGeneration: Long = 0L

    private fun isPlaceholderNotFound(lines: List<LyricLine>): Boolean =
        lines.isEmpty() || lines.all {
            it.text == "Lyrics not found for this track." || it.text.startsWith("Lyrics unavailable")
        }

    private fun isSamePlaybackTrack(
        mediaId: String?,
        trackTitle: String,
        artist: String,
        state: LyricsPlaybackState
    ): Boolean {
        val cleanNewTitle = trackTitle.trim()
        val cleanOldTitle = state.title?.trim() ?: return false
        if (!cleanNewTitle.equals(cleanOldTitle, ignoreCase = true)) return false
        val newId = mediaId?.takeIf { it.isNotBlank() }
        val oldId = state.mediaId?.takeIf { it.isNotBlank() }
        if (newId != null && oldId != null && newId != oldId) return false
        val newArtist = cleanLyricsArtist(artist)
        val oldArtist = cleanLyricsArtist(state.artist)
        // Trigger fresh fetch if artist metadata arrived or changed between versions
        if (oldArtist != newArtist && newArtist.isNotBlank()) return false
        return true
    }

    private fun cleanLyricsArtist(rawArtist: String?): String =
        rawArtist?.trim()?.takeIf { it.isNotBlank() && !it.equals("Unknown", ignoreCase = true) }.orEmpty()

    private fun hasCompletedProviderScan(songKey: String): Boolean {
        val states = trackProviderStatesCache[songKey] ?: return false
        return states.values.any {
            it == LyricsProviderState.FOUND ||
                it == LyricsProviderState.NOT_FOUND ||
                it == LyricsProviderState.UNAVAILABLE
        }
    }

    private fun restoreTrackProviderUiState(songKey: String, fallbackSource: LyricsSource?): LyricsSource? {
        val savedStates = trackProviderStatesCache[songKey]
        val restoredStates = LyricsSource.entries.associateWith { src ->
            val cachedHere = providerCache.containsKey("$songKey:${src.name}")
            val prev = savedStates?.get(src)
            when {
                cachedHere -> LyricsProviderState.FOUND
                prev == LyricsProviderState.FETCHING -> LyricsProviderState.NOT_FETCHED
                prev != null -> prev
                else -> LyricsProviderState.NOT_FETCHED
            }
        }
        _lyricsProviderStates.value = restoredStates
        val candidateSource = fallbackSource
            ?: trackActiveSourceCache[songKey]
            ?: LyricsSource.entries.firstOrNull { restoredStates[it] == LyricsProviderState.FOUND }
        if (candidateSource != null) {
            selectedLyricsSource = candidateSource
            displayLyricsSource = candidateSource
        }
        return candidateSource
    }

    // ── Next-track prefetch (crossfade pre-join) ────────────────────────────
    private val _nextLyrics = MutableStateFlow<List<LyricLine>>(emptyList())
    val nextLyrics: StateFlow<List<LyricLine>> = _nextLyrics.asStateFlow()

    private var fetchNextLyricsJob: Job? = null

    // ── Lyrics Translation State Hoisting ──────────────────────────────────
    private val _isTranslated = MutableStateFlow(false)
    val isTranslated: StateFlow<Boolean> = _isTranslated.asStateFlow()

    private val _isTranslating = MutableStateFlow(false)
    val isTranslating: StateFlow<Boolean> = _isTranslating.asStateFlow()

    val translationCache = ConcurrentHashMap<String, List<LyricLine>>()

    /**
     * Lyrics cache. KEYED BY MEDIA ID (ExoPlayer mediaId) — the stream identity. A
     * title/artist alias entry is ALSO written so crossfade snapshot lookups that only
     * have title/artist still hit, but the mediaId key is authoritative: two different
     * streams/videos of the "same song" never share lyrics through the primary path.
     */
    private val lyricsCache = java.util.concurrent.ConcurrentHashMap<String, List<LyricLine>>()

    /** Key currently owned by the fetch pipeline (dedupes no-op refetch requests). */
    private var currentLyricsKey: String? = null
    private var fetchLyricsJob: Job? = null

    /** Duration (ms) the active fetch was issued with — used to detect late-arriving real durations. */
    @Volatile
    private var fetchDurationMs: Long = -1L

    private fun normalizeKey(title: String, artist: String): String {
        val cleanTitle = title.lowercase().trim()
            .replace(Regex("\\(.*?\\)|\\[.*?\\]"), "")
            .replace(Regex("[\\p{Punct}\\p{Cntrl}]"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")
        val cleanArtist = artist.lowercase().trim()
            .split(",", "&", "feat", "ft.", "with", ";")
            .firstOrNull()
            ?.replace(Regex("[\\p{Punct}\\p{Cntrl}]"), " ")
            ?.trim()
            ?.replace(Regex("\\s+"), " ") ?: ""
        return "$cleanTitle:$cleanArtist"
    }

    /** Cache key for a track: mediaId when known (authoritative), else title/artist. */
    private fun cacheKeyOf(mediaId: String?, title: String, artist: String): String =
        if (!mediaId.isNullOrBlank()) "id:$mediaId" else "ta:${normalizeKey(title, artist)}"

    init {
        viewModelScope.launch {
            playbackController.playbackState.collect { playback ->
                val nowPlaying = playback.nowPlaying
                val title = nowPlaying.title?.trim()
                val artist = nowPlaying.artist?.trim() ?: ""
                if (!title.isNullOrBlank() && title != "No Track") {
                    val mediaId = nowPlaying.mediaId
                    val duration = playback.duration.takeIf { it > 0 } ?: -1L
                    val isSameTrack = isSamePlaybackTrack(mediaId, title, artist, _lyricsState.value)
                    val isDurationUpgrade = duration > 0 && fetchDurationMs <= 0
                    if (!isSameTrack || isDurationUpgrade) {
                        fetchLyrics(mediaId, title, artist, duration)
                    }
                }
            }
        }
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(
                userPreferencesManager.lyricsSourcesFlow,
                userPreferencesManager.lyricsSourceOrderFlow,
                userPreferencesManager.prioritizeSyllableSyncFlow,
                userPreferencesManager.syncedLyricsFlow
            ) { sources, order, syllable, synced ->
                Triple(sources, order, syllable to synced)
            }.drop(1).collect {
                clearLyricsCache()
                val playback = playbackController.playbackState.value
                val nowPlaying = playback.nowPlaying
                val title = nowPlaying.title?.trim()
                val artist = nowPlaying.artist?.trim() ?: ""
                if (!title.isNullOrBlank() && title != "No Track") {
                    fetchLyrics(nowPlaying.mediaId, title, artist, playback.duration.takeIf { it > 0 } ?: -1L, force = true)
                }
            }
        }
    }

    fun clearLyrics() {
        fetchLyricsJob?.cancel()
        currentLyricsKey = null
        displayLyricsSource = null
        _lyricsState.value = LyricsPlaybackState()
        clearTranslation()
    }

    fun clearNextLyrics() {
        fetchNextLyricsJob?.cancel()
        _nextLyrics.value = emptyList()
    }

    fun translationCacheKey(mediaId: String?, targetLanguage: String): String {
        val id = if (!mediaId.isNullOrBlank()) "id:$mediaId" else {
            val curr = _lyricsState.value
            cacheKeyOf(curr.mediaId, curr.title.orEmpty(), curr.artist.orEmpty())
        }
        return "${id}_$targetLanguage"
    }

    fun getTranslatedLyrics(mediaId: String?, targetLanguage: String): List<LyricLine>? {
        return translationCache[translationCacheKey(mediaId, targetLanguage)]
    }

    fun setTranslated(translated: Boolean) {
        _isTranslated.value = translated
        if (!translated) {
            _isTranslating.value = false
        }
    }

    fun clearTranslation() {
        _isTranslated.value = false
        _isTranslating.value = false
    }

    fun toggleTranslation(
        mediaId: String?,
        currentLyrics: List<LyricLine>,
        targetLanguage: String,
        onTranslated: ((List<LyricLine>) -> Unit)? = null
    ): Job? {
        if (_isTranslated.value) {
            setTranslated(false)
            return null
        }
        val linesToTranslate = if (currentLyrics.isNotEmpty()) currentLyrics else _lyricsState.value.lines
        if (linesToTranslate.isEmpty()) return null

        val cacheKey = translationCacheKey(mediaId, targetLanguage)
        val cached = translationCache[cacheKey]
        if (cached != null) {
            _isTranslated.value = true
            onTranslated?.invoke(cached)
            return null
        }

        _isTranslating.value = true
        return viewModelScope.launch {
            try {
                val res = LyricsTranslation.translate(linesToTranslate, targetLanguage)
                if (res is LyricsTranslation.Result.Translated) {
                    translationCache[cacheKey] = res.lines
                    _isTranslated.value = true
                    onTranslated?.invoke(res.lines)
                } else if (res is LyricsTranslation.Result.SameLanguage) {
                    translationCache[cacheKey] = linesToTranslate
                    _isTranslated.value = true
                    onTranslated?.invoke(linesToTranslate)
                }
            } finally {
                _isTranslating.value = false
            }
        }
    }

    /**
     * Synchronous cache probe. Returns currently loaded lyrics if matching this track,
     * or queries memory caches by mediaId, normalized title+artist, or raw cache key.
     */
    fun getCachedLyrics(mediaId: String?, trackTitle: String, artist: String): List<LyricLine>? {
        if (trackTitle.isBlank() && artist.isBlank() && mediaId.isNullOrBlank()) return null
        val cleanArtist = cleanLyricsArtist(artist)
        val songKey = normalizeKey(trackTitle, cleanArtist)
        // 1. Check if current active state already holds valid lyrics for this exact track
        val curr = _lyricsState.value
        val isCurrent = isSamePlaybackTrack(mediaId, trackTitle, artist, curr)
        if (isCurrent && !isPlaceholderNotFound(curr.lines)) {
            return curr.lines
        }
        // 2. Check lyricsCache by mediaId, raw key, and normalized title+artist (skip placeholders)
        if (!mediaId.isNullOrBlank()) {
            lyricsCache["id:$mediaId"]?.takeUnless(::isPlaceholderNotFound)?.let { return it }
            lyricsCache[mediaId]?.takeUnless(::isPlaceholderNotFound)?.let { return it }
        }
        lyricsCache["ta:$songKey"]?.takeUnless(::isPlaceholderNotFound)?.let { return it }
        lyricsCache[songKey]?.takeUnless(::isPlaceholderNotFound)?.let { return it }
        val key = cacheKeyOf(mediaId, trackTitle, cleanArtist)
        return lyricsCache[key]?.takeUnless(::isPlaceholderNotFound)
    }

    /**
     * Publishes [lyricsList] as the CURRENT lyrics. Validates that the results belong to
     * the currently playing song either by mediaId or by title and artist match.
     */
    private fun publishIfCurrent(
        mediaId: String?,
        trackTitle: String,
        artist: String,
        durationMs: Long,
        lyricsList: List<LyricLine>,
        loading: Boolean,
        source: LyricsSource? = null
    ): Boolean {
        val playing = playbackController.playbackState.value.nowPlaying
        val playingTitle = playing.title?.trim()
        val playingArtist = playing.artist?.trim()
        val targetTitle = trackTitle.trim()
        val targetArtist = artist.trim()

        val idMatch = mediaId != null && playing.mediaId != null && mediaId == playing.mediaId
        val titleMatch = !playingTitle.isNullOrBlank() && playingTitle.equals(targetTitle, ignoreCase = true)
        val artistMatch = playingArtist.isNullOrBlank() || targetArtist.isBlank() ||
                playingArtist.equals(targetArtist, ignoreCase = true)

        val stillCurrent = idMatch || (titleMatch && artistMatch) || (playing.mediaId == null && playingTitle.isNullOrBlank())
        if (!stillCurrent) {
            ObsidianLog.d(TAG, "Lyrics dropped for stale media $mediaId ($targetTitle) playing: ${playing.mediaId} ($playingTitle)")
            return false
        }
        // Track which provider is actually being displayed
        if (lyricsList.isNotEmpty() && source != null) {
            displayLyricsSource = source
        }
        val effectiveDisplaySource = if (lyricsList.isNotEmpty()) (source ?: displayLyricsSource) else displayLyricsSource
        _lyricsState.value = LyricsPlaybackState(
            mediaId = mediaId ?: playing.mediaId,
            title = trackTitle,
            artist = artist,
            durationMs = durationMs,
            lines = lyricsList,
            isLoading = loading,
            source = source ?: _lyricsState.value.source,
            displaySource = effectiveDisplaySource ?: _lyricsState.value.displaySource
        )
        return true
    }

    /**
     * Loads lyrics for the given track. If lyrics are ALREADY loaded for this same track
     * (e.g. restoring full-screen from mini-player or re-focusing), preserves them instantly (0ms)
     * without reloading or wiping provider states.
     */
    fun fetchLyrics(mediaId: String?, trackTitle: String, artist: String, durationMs: Long = -1L, force: Boolean = false) {
        if (trackTitle.isBlank() || trackTitle == "No Track") return
        val cleanArtist = cleanLyricsArtist(artist)
        val songKey = normalizeKey(trackTitle, cleanArtist)
        val key = cacheKeyOf(mediaId, trackTitle, cleanArtist)
        var preserveExistingDisplay = false

        if (force) {
            lyricsCache.remove(key)
            lyricsCache.remove(songKey)
            lyricsCache.remove("ta:$songKey")
            if (mediaId != null) lyricsCache.remove("id:$mediaId")
            trackActiveSourceCache.remove(songKey)
            trackProviderStatesCache.remove(songKey)
            providerCache.keys.removeAll { it.startsWith("$songKey:") }
            viewModelScope.launch {
                lyricsRepository.invalidateCache(trackTitle, cleanArtist)
            }
            currentLyricsKey = null
        } else {
            val curr = _lyricsState.value
            val isSameSong = isSamePlaybackTrack(mediaId, trackTitle, artist, curr)
            val isDurationUpgrade = durationMs > 0 && fetchDurationMs <= 0
            val alreadyScanned = hasCompletedProviderScan(songKey)

            if (isSameSong && !isPlaceholderNotFound(curr.lines) && !isDurationUpgrade) {
                currentLyricsKey = key
                val restored = restoreTrackProviderUiState(songKey, curr.displaySource ?: curr.source)
                if (curr.source == null && restored != null) {
                    publishIfCurrent(mediaId, trackTitle, artist, durationMs, curr.lines, loading = false, source = restored)
                }
                if (alreadyScanned || fetchLyricsJob?.isActive == true) {
                    return
                }
                // Cached/promoted song has valid lines but hasn't scanned pill providers yet -> scan silently in background
                preserveExistingDisplay = true
            } else if (isSameSong && curr.isLoading && !isDurationUpgrade) {
                return
            } else {
                // 1. Instant cache hit (0ms latency, zero reload flicker)
                val cached = getCachedLyrics(mediaId, trackTitle, artist)
                if (cached != null && !isPlaceholderNotFound(cached) && !isDurationUpgrade) {
                    if (key != currentLyricsKey || _lyricsState.value.lines !== cached || _lyricsState.value.source == null) {
                        if (key != currentLyricsKey) {
                            clearTranslation()
                        }
                        val repoSource = lyricsRepository.getMatchedSourceForTrack(trackTitle, cleanArtist)
                        val restoredSource = restoreTrackProviderUiState(songKey, repoSource)
                        publishIfCurrent(mediaId, trackTitle, artist, durationMs, cached, loading = false, source = restoredSource)
                        currentLyricsKey = key
                    }
                    if (alreadyScanned || fetchLyricsJob?.isActive == true) {
                        return
                    }
                    // Prefetched/cached lyrics shown immediately, now auto-refresh pill providers in background
                    preserveExistingDisplay = true
                }
            }
        }

        // 2. Already fetching/loaded for this exact key -> no-op
        val isDurationUpgrade = durationMs > 0 && fetchDurationMs <= 0
        if (!preserveExistingDisplay && key == currentLyricsKey &&
            (_lyricsState.value.isLoading || !isPlaceholderNotFound(_lyricsState.value.lines)) &&
            !isDurationUpgrade && hasCompletedProviderScan(songKey)
        ) {
            return
        }

        // 3. New track or fresh provider scan
        if (key != currentLyricsKey && !preserveExistingDisplay) {
            clearTranslation()
            displayLyricsSource = null
        }
        currentLyricsKey = key
        fetchDurationMs = durationMs
        lyricsGeneration += 1
        val generation = lyricsGeneration
        fetchLyricsJob?.cancel()
        manualProviderJobs.values.forEach(Job::cancel)
        manualProviderJobs.clear()
        if (!preserveExistingDisplay) {
            selectedLyricsSource = null
            _lyricsProviderStates.value = LyricsSource.entries.associateWith { LyricsProviderState.NOT_FETCHED }
            _lyricsState.value = LyricsPlaybackState(
                mediaId = mediaId,
                title = trackTitle,
                artist = artist,
                durationMs = durationMs,
                lines = emptyList(),
                isLoading = true
            )
        } else {
            val baseStates = LyricsSource.entries.associateWith { src ->
                val prev = trackProviderStatesCache[songKey]?.get(src)
                if (providerCache.containsKey("$songKey:${src.name}")) LyricsProviderState.FOUND
                else prev ?: LyricsProviderState.NOT_FETCHED
            }
            _lyricsProviderStates.value = baseStates
        }

        fetchLyricsJob = viewModelScope.launch {
            try {
                // Priority order: active audio first, active artwork second, lyrics third.
                com.varun.obsidian.core.network.AdaptiveLoadManager.awaitTurn(
                    com.varun.obsidian.core.network.AdaptiveLoadManager.LoadPriority.LYRICS_AND_EXTRAS
                )
                if (generation != lyricsGeneration) return@launch
                val advancedLyrics = lyricsRepository.getAdvancedLyricsWithProgress(
                    trackName = trackTitle,
                    artistName = cleanArtist,
                    durationMs = durationMs,
                    videoId = mediaId ?: "",
                    onSourceStarted = { source ->
                        if (generation != lyricsGeneration) return@getAdvancedLyricsWithProgress
                        _lyricsProviderStates.update { it + (source to LyricsProviderState.FETCHING) }
                    },
                    onSourceResult = { source, state, result ->
                        if (generation != lyricsGeneration) return@getAdvancedLyricsWithProgress
                        if (result != null && result.isNotEmpty()) {
                            val providerKey = "$songKey:${source.name}"
                            providerCache[providerKey] = result
                            _lyricsProviderStates.update { map ->
                                (map + (source to LyricsProviderState.FOUND)).also {
                                    trackProviderStatesCache[songKey] = it
                                }
                            }

                            // First-arrival logic: whichever lyrics got loaded first, immediately show that
                            // and set that provider without blocking if user's picked source failed.
                            val currentLines = _lyricsState.value.lines
                            val isCurrentEmpty = currentLines.isEmpty() || currentLines.all {
                                it.text == "Lyrics not found for this track." || it.text.startsWith("Lyrics unavailable")
                            }
                            val selState = selectedLyricsSource?.let { _lyricsProviderStates.value[it] }
                            val canAutoPublish = selectedLyricsSource == null ||
                                selState == LyricsProviderState.NOT_FOUND ||
                                selState == LyricsProviderState.UNAVAILABLE

                            val shouldPublish = selectedLyricsSource == source || (isCurrentEmpty && canAutoPublish)
                            if (shouldPublish) {
                                val published = publishIfCurrent(mediaId, trackTitle, artist, durationMs, result, loading = false, source = source)
                                if (published) {
                                    selectedLyricsSource = source
                                    trackActiveSourceCache[songKey] = source
                                }
                                if (published && durationMs > 0) {
                                    lyricsCache[key] = result
                                    lyricsCache[songKey] = result
                                    lyricsCache["ta:$songKey"] = result
                                    if (mediaId != null) {
                                        lyricsCache["id:$mediaId"] = result
                                    }
                                }
                            }
                        } else {
                            _lyricsProviderStates.update { map ->
                                (map + (source to state)).also {
                                    trackProviderStatesCache[songKey] = it
                                }
                            }
                        }
                    },
                    onSourceCancelled = { source ->
                        if (generation != lyricsGeneration) return@getAdvancedLyricsWithProgress
                        if (manualProviderJobs[source]?.isActive == true) return@getAdvancedLyricsWithProgress
                        _lyricsProviderStates.update { states ->
                            if (states[source] == LyricsProviderState.FETCHING) {
                                states + (source to LyricsProviderState.NOT_FETCHED)
                            } else {
                                states
                            }
                        }
                    }
                ) ?: emptyList()

                if (generation != lyricsGeneration) return@launch

                val currentLines = _lyricsState.value.lines
                val hasAnyValidLyrics = currentLines.isNotEmpty() && !currentLines.all {
                    it.text == "Lyrics not found for this track." || it.text.startsWith("Lyrics unavailable")
                }

                if (!hasAnyValidLyrics) {
                    val matchedSource = lyricsRepository.lastMatchedSource
                    val effectiveResult = selectedLyricsSource?.let { src -> providerCache["$songKey:${src.name}"] }
                        ?: if (advancedLyrics.isNotEmpty()) advancedLyrics else emptyList()
                    val effectiveSource = selectedLyricsSource ?: matchedSource

                    val result = if (effectiveResult.isNotEmpty()) {
                        effectiveResult
                    } else {
                        listOf(LyricLine(0L, 9999999L, "Lyrics not found for this track."))
                    }

                    if (effectiveResult.isNotEmpty() && durationMs > 0) {
                        lyricsCache[key] = result
                        lyricsCache[songKey] = result
                        lyricsCache["ta:$songKey"] = result
                        if (mediaId != null) {
                            lyricsCache["id:$mediaId"] = result
                        }
                    }
                    publishIfCurrent(mediaId, trackTitle, artist, durationMs, result, loading = false, source = effectiveSource)
                } else if (durationMs > 0) {
                    lyricsCache[key] = currentLines
                    lyricsCache[songKey] = currentLines
                    lyricsCache["ta:$songKey"] = currentLines
                    if (mediaId != null) {
                        lyricsCache["id:$mediaId"] = currentLines
                    }
                }
            } finally {
                // Only clear loading and settle states if this request still owns the state.
                if (generation == lyricsGeneration) {
                    if (_lyricsState.value.isLoading) {
                        _lyricsState.value = _lyricsState.value.copy(isLoading = false)
                    }
                    // Settle any remaining FETCHING states owned by this request (preserve active manual fetches)
                    _lyricsProviderStates.update { map ->
                        map.mapValues { (src, state) ->
                            if (state == LyricsProviderState.FETCHING && manualProviderJobs[src]?.isActive != true) {
                                val provKey = "$songKey:${src.name}"
                                if (providerCache.containsKey(provKey)) LyricsProviderState.FOUND else LyricsProviderState.NOT_FETCHED
                            } else state
                        }.also {
                            trackProviderStatesCache[songKey] = it
                        }
                    }
                }
            }
        }
    }

    /**
     * Selects a provider from the lyrics provider pill.
     * Always resolves the CURRENT playing song from PlaybackController so that selecting
     * a provider can NEVER return lyrics of an older song.
     */
    fun selectLyricsProvider(source: LyricsSource) {
        val nowPlaying = playbackController.playbackState.value.nowPlaying
        val title = nowPlaying.title?.trim()?.takeIf { it.isNotBlank() && it != "No Track" }
            ?: _lyricsState.value.title?.trim()?.takeIf { it.isNotBlank() && it != "No Track" }
            ?: return

        val artist = cleanLyricsArtist(nowPlaying.artist)
            .ifBlank { cleanLyricsArtist(_lyricsState.value.artist) }

        val mediaId = nowPlaying.mediaId ?: _lyricsState.value.mediaId
        val durationMs = playbackController.playbackState.value.duration.takeIf { it > 0 }
            ?: _lyricsState.value.durationMs

        val songKey = normalizeKey(title, artist)
        val providerKey = "$songKey:${source.name}"
        val previousState = _lyricsProviderStates.value[source]
        val isExplicitRetry = previousState == LyricsProviderState.NOT_FOUND ||
            previousState == LyricsProviderState.UNAVAILABLE

        selectedLyricsSource = source
        if (_isTranslated.value) {
            clearTranslation()
        }

        if (!isExplicitRetry) {
            // 1. Instant switch if found in ViewModel memory for THIS track (0ms!)
            val vmCached = providerCache[providerKey]
            if (vmCached != null && vmCached.isNotEmpty()) {
                trackActiveSourceCache[songKey] = source
                publishIfCurrent(mediaId, title, artist, durationMs, vmCached, loading = false, source = source)
                _lyricsProviderStates.update { map ->
                    (map + (source to LyricsProviderState.FOUND)).also { trackProviderStatesCache[songKey] = it }
                }
                return
            }

            // 1b. Check repository per-provider cache for THIS track (survives background fetch completion, zero network)
            val repoCached = lyricsRepository.getCachedForProvider(title, artist, source)
            if (repoCached != null && repoCached.isNotEmpty()) {
                providerCache[providerKey] = repoCached
                trackActiveSourceCache[songKey] = source
                publishIfCurrent(mediaId, title, artist, durationMs, repoCached, loading = false, source = source)
                _lyricsProviderStates.update { map ->
                    (map + (source to LyricsProviderState.FOUND)).also { trackProviderStatesCache[songKey] = it }
                }
                return
            }
        }

        // 2. If genuinely in-flight via manual job or active track search, prioritize it without launching duplicates
        if (previousState == LyricsProviderState.FETCHING &&
            (manualProviderJobs[source]?.isActive == true || fetchLyricsJob?.isActive == true)
        ) {
            _lyricsState.value = _lyricsState.value.copy(source = source)
            return
        }

        // 3. Otherwise (NOT_FETCHED, retry on NOT_FOUND / UNAVAILABLE, or stale FETCHING), launch dedicated provider fetch
        val generation = lyricsGeneration
        manualProviderJobs[source]?.cancel()

        _lyricsProviderStates.update { map ->
            (map + (source to LyricsProviderState.FETCHING)).also { trackProviderStatesCache[songKey] = it }
        }
        _lyricsState.value = _lyricsState.value.copy(source = source)

        manualProviderJobs[source] = viewModelScope.launch {
            try {
                val (state, lines) = lyricsRepository.querySpecificSourceWithState(
                    source = source,
                    trackName = title,
                    artistName = artist,
                    durationMs = durationMs,
                    videoId = mediaId ?: "",
                    forceRefresh = isExplicitRetry
                )
                if (generation != lyricsGeneration) return@launch

                val playing = playbackController.playbackState.value.nowPlaying
                val playingTitle = playing.title?.trim()
                if (!playingTitle.isNullOrBlank() && !playingTitle.equals(title, ignoreCase = true)) {
                    return@launch // Song changed while fetching, drop result
                }

                if (lines != null && lines.isNotEmpty()) {
                    providerCache[providerKey] = lines
                    _lyricsProviderStates.update { map ->
                        (map + (source to LyricsProviderState.FOUND)).also { trackProviderStatesCache[songKey] = it }
                    }
                    if (selectedLyricsSource == source) {
                        trackActiveSourceCache[songKey] = source
                        publishIfCurrent(mediaId, title, artist, durationMs, lines, loading = false, source = source)
                    }
                } else {
                    _lyricsProviderStates.update { map ->
                        (map + (source to state)).also { trackProviderStatesCache[songKey] = it }
                    }
                    if (selectedLyricsSource == source) {
                        val fallbackDisplayed = displayLyricsSource
                        if (fallbackDisplayed != null && _lyricsState.value.lines.isNotEmpty()) {
                            selectedLyricsSource = fallbackDisplayed
                            _lyricsState.value = _lyricsState.value.copy(source = fallbackDisplayed)
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (generation != lyricsGeneration) return@launch
                _lyricsProviderStates.update { map ->
                    (map + (source to LyricsProviderState.UNAVAILABLE)).also { trackProviderStatesCache[songKey] = it }
                }
                if (selectedLyricsSource == source) {
                    val fallbackDisplayed = displayLyricsSource
                    if (fallbackDisplayed != null && _lyricsState.value.lines.isNotEmpty()) {
                        selectedLyricsSource = fallbackDisplayed
                        _lyricsState.value = _lyricsState.value.copy(source = fallbackDisplayed)
                    }
                }
            }
        }
    }

    /** Re-runs a full multi-provider search for the currently playing song. */
    fun refreshLyricsSearch() {
        val playback = playbackController.playbackState.value
        val nowPlaying = playback.nowPlaying
        val title = nowPlaying.title?.trim()?.takeIf { it.isNotBlank() && it != "No Track" }
            ?: _lyricsState.value.title?.trim()?.takeIf { it.isNotBlank() && it != "No Track" }
            ?: return
        val artist = cleanLyricsArtist(nowPlaying.artist)
            .ifBlank { cleanLyricsArtist(_lyricsState.value.artist) }
        val duration = playback.duration.takeIf { it > 0 } ?: _lyricsState.value.durationMs
        val songKey = normalizeKey(title, artist)
        trackActiveSourceCache.remove(songKey)
        trackProviderStatesCache.remove(songKey)
        providerCache.keys.removeAll { it.startsWith("$songKey:") }
        fetchLyrics(nowPlaying.mediaId ?: _lyricsState.value.mediaId, title, artist, duration, force = true)
    }

    /** Invalidates in-memory and repository caches when settings (sources, synced, order) change. */
    fun clearLyricsCache() {
        lyricsCache.clear()
        providerCache.clear()
        trackActiveSourceCache.clear()
        trackProviderStatesCache.clear()
        translationCache.clear()
        currentLyricsKey = null
        clearTranslation()
        viewModelScope.launch {
            lyricsRepository.invalidateCache()
        }
    }

    /** Prefetches the next track's lyrics. Keyed/gated by its mediaId. */
    fun fetchNextLyrics(mediaId: String?, trackTitle: String, artist: String, durationMs: Long = -1L) {
        if (trackTitle.isBlank() || trackTitle == "No Track") return
        val cleanArtist = cleanLyricsArtist(artist)
        val songKey = normalizeKey(trackTitle, cleanArtist)
        val key = cacheKeyOf(mediaId, trackTitle, cleanArtist)
        if (lyricsCache[key]?.takeUnless(::isPlaceholderNotFound) != null) {
            lyricsCache[key]?.let { _nextLyrics.value = it }
            return
        }
        if (fetchNextLyricsJob?.isActive == true) return

        fetchNextLyricsJob = viewModelScope.launch {
            com.varun.obsidian.core.network.AdaptiveLoadManager.awaitTurn(
                com.varun.obsidian.core.network.AdaptiveLoadManager.LoadPriority.BACKGROUND
            )
            val advancedLyrics = lyricsRepository.getAdvancedLyrics(trackTitle, cleanArtist, durationMs)
            if (advancedLyrics.isNotEmpty() && !isPlaceholderNotFound(advancedLyrics)) {
                lyricsCache[key] = advancedLyrics
                lyricsCache["ta:$songKey"] = advancedLyrics
                lyricsRepository.getMatchedSourceForTrack(trackTitle, cleanArtist)?.let { matched ->
                    providerCache["$songKey:${matched.name}"] = advancedLyrics
                    trackActiveSourceCache[songKey] = matched
                }
                _nextLyrics.value = advancedLyrics
            } else {
                _nextLyrics.value = emptyList()
            }
        }
    }

    /**
     * Promotes crossfade-prefetched lyrics to the CURRENT lyrics during the transition
     * handoff. Gated by [mediaId] — the incoming track's id — so a stale handoff can never
     * publish lyrics of a track that is no longer incoming.
     */
    fun promoteNextLyrics(mediaId: String?, trackTitle: String, artist: String, lyricsList: List<LyricLine>) {
        if (lyricsList.isEmpty() || isPlaceholderNotFound(lyricsList)) return
        val cleanArtist = cleanLyricsArtist(artist)
        val songKey = normalizeKey(trackTitle, cleanArtist)
        val key = cacheKeyOf(mediaId, trackTitle, cleanArtist)
        lyricsCache[key] = lyricsList
        if (mediaId != null) {
            lyricsCache["ta:$songKey"] = lyricsList
        }
        val playing = playbackController.playbackState.value.nowPlaying
        val stillCurrent = if (mediaId != null) playing.mediaId == mediaId else true
        if (stillCurrent && key == currentLyricsKey || (stillCurrent && _lyricsState.value.lines.isEmpty())) {
            clearTranslation()
            val promotedSource = trackActiveSourceCache[songKey]
                ?: lyricsRepository.getMatchedSourceForTrack(trackTitle, cleanArtist)
            val restoredSource = restoreTrackProviderUiState(songKey, promotedSource)
            _lyricsState.value = LyricsPlaybackState(
                mediaId = mediaId,
                title = trackTitle,
                artist = artist,
                durationMs = _lyricsState.value.durationMs,
                lines = lyricsList,
                isLoading = false,
                source = restoredSource,
                displaySource = restoredSource
            )
            currentLyricsKey = key
            if (!hasCompletedProviderScan(songKey)) {
                fetchLyrics(mediaId, trackTitle, artist, playbackController.playbackState.value.duration.takeIf { it > 0 } ?: -1L)
            }
        }
    }

    fun createPlaylist(name: String, onCreated: (Long) -> Unit) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val id = playlistRepository.createPlaylist(name)
            onCreated(id)
        }
    }

    fun manualUpgradeQuality() {
        playbackController.manualUpgradeQuality()
    }

    fun revertToOriginalAudio() {
        playbackController.revertToOriginalAudio()
    }

    fun addTrackToPlaylist(playlistId: Long, videoId: String, title: String, artist: String, thumbnailUrl: String) {
        viewModelScope.launch {
            val track = com.varun.obsidian.core.music.SearchResult(
                videoId = videoId,
                title = title,
                uploader = artist,
                thumbnailUrl = thumbnailUrl
            )
            playlistRepository.addTrackToPlaylist(playlistId, track)
        }
    }

    fun createDownloadFolder(name: String, onCreated: (Long) -> Unit) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val id = downloadRepository.createDownloadFolder(name)
            onCreated(id)
        }
    }

    fun startDownload(
        folderId: Long,
        videoId: String,
        title: String,
        artist: String,
        thumbnailUrl: String,
        albumName: String = "",
    ) {
        viewModelScope.launch {
            val folder = playlistRepository.getPlaylistByIdSync(folderId)?.takeIf { it.isDownloadFolder } ?: return@launch
            val playlistName = folder.name
            playlistRepository.addTrackToPlaylist(folderId, com.varun.obsidian.core.music.SearchResult(
                videoId = videoId, title = title, uploader = artist, thumbnailUrl = thumbnailUrl
            ))
            val nowPlayingItem = playbackController.playbackState.value.currentMediaItem
            val cachedAlbum = albumName.trim().ifBlank {
                nowPlayingItem?.takeIf { it.mediaId == videoId }
                    ?.mediaMetadata?.albumTitle?.toString()?.takeIf { it.isNotBlank() }.orEmpty()
            }
            val cachedLyrics = _lyricsState.value.takeIf { it.mediaId == videoId && it.lines.isNotEmpty() }
                ?.lines?.joinToString("\n") { it.text }.orEmpty()
            val metadata = com.varun.obsidian.core.download.DownloadTrackMetadata(
                title = title,
                artist = artist,
                album = cachedAlbum,
                lyrics = cachedLyrics,
            )
            downloadManager.startDownload(
                videoId = videoId,
                title = title,
                artist = artist,
                thumbnailUrl = thumbnailUrl,
                playlistName = playlistName,
                metadata = metadata,
                folderId = folderId,
                onComplete = {
                    downloadRepository.reconcileFolderSyncState(folderId)
                }
            )
        }
    }
}
