package com.varun.obsidian.core.playback

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import androidx.media3.exoplayer.ExoPlayer
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.core.music.isVideo
import com.varun.obsidian.core.data.local.UserPreferencesManager
import com.varun.obsidian.core.data.repository.DownloadRepository
import com.varun.obsidian.core.data.repository.SpotifyRepository
import com.varun.obsidian.core.data.HistoryRepository
import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.utils.ArtworkUtils
import com.varun.obsidian.core.utils.ObsidianLog

/**
 * Atomic NowPlaying unit: mediaId, title, artist and artworkUri captured TOGETHER from one
 * authoritative MediaItem. UI must render metadata exclusively from this — never by combining
 * independently-updated async results — so a rapid Next can never mix track A's title with
 * track C's artwork.
 */
data class NowPlayingState(
    val mediaId: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val artworkUri: String? = null
) {
    /** Captures all four fields from ONE MediaItem — the atomic construction path. */
    constructor(item: MediaItem?) : this(
        mediaId = item?.mediaId,
        title = item?.mediaMetadata?.title?.toString(),
        artist = item?.mediaMetadata?.artist?.toString(),
        artworkUri = DownloadRepository.instance?.resolvePreferredArtworkUri(
            mediaId = item?.mediaId,
            title = item?.mediaMetadata?.title?.toString(),
            artist = item?.mediaMetadata?.artist?.toString(),
            rawArtUri = item?.mediaMetadata?.artworkUri?.toString(),
            mediaUri = item?.localConfiguration?.uri?.toString()
        ) ?: item?.mediaMetadata?.artworkUri?.toString()
    )
}

/**
 * Canonical artwork-transition direction tokens published in [PlaybackState.transitionDirection].
 * - [NEXT_RIGHT_TO_LEFT] (+1): Next skip, Auto-advance, and AutoMix/Crossfade.
 * - [PREVIOUS_LEFT_TO_RIGHT] (-1): Previous skip.
 * - [PICK_UP_TO_DOWN] (2): Direct song selection from Home, Search, Library, Playlists, Queue, etc.
 */
object TrackTransitionDirection {
    const val NEUTRAL = 0
    const val NEXT_RIGHT_TO_LEFT = 1
    const val PREVIOUS_LEFT_TO_RIGHT = -1
    const val PICK_UP_TO_DOWN = 2

    fun forDirectSelection(isTrackSwitch: Boolean, fallbackDirection: Int = NEUTRAL): Int =
        if (isTrackSwitch) PICK_UP_TO_DOWN else fallbackDirection
}

data class PlaybackState(
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val currentMediaItem: MediaItem? = null,
    val duration: Long = 0L,
    val originalQueue: List<MediaItem> = emptyList(),
    val queueItems: List<MediaItem> = emptyList(),
    val currentIndex: Int = -1,
    /**
     * Session shuffle state. ALWAYS the app-side QueueManager session — never Media3's
     * native shuffle (which is permanently disabled; it reshuffles internally and leaks
     * unbounded repeats). One authority for UI, queue and MediaSession.
     */
    val shuffleEnabled: Boolean = false,
    val sleepTimerActive: Boolean = false,
    val sleepTimerEndOfTrack: Boolean = false,
    val currentCanvasUrl: String? = null,
    val nextCanvasUrl: String? = null,
    val shuffleModeEnabled: Boolean = false,
    val repeatMode: Int = androidx.media3.common.Player.REPEAT_MODE_OFF,
    /** Authoritative playback speed from the player — lyrics clock must scale by this. */
    val playbackSpeed: Float = 1.0f,
    /** THE authoritative metadata snapshot. Written only on media-item transition / optimistic setters. */
    val nowPlaying: NowPlayingState = NowPlayingState(),
    val isLoadingRadio: Boolean = false,
    /** +1 for Next/Auto/AutoMix (Right->Left), -1 for Previous (Left->Right), 2 for direct song pick (Up->Down), 0 for neutral. */
    val transitionDirection: Int = TrackTransitionDirection.NEUTRAL,
    /** Monotonic counter incremented on every track change so consecutive skips always trigger UI transitions. */
    val transitionNonce: Long = 0L
)

@Singleton
class PlaybackController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val musicService: MusicService,
    private val queueManager: QueueManager,
    private val userPreferencesManager: UserPreferencesManager,
    private val historyRepository: HistoryRepository,
    private val spotifyRepository: SpotifyRepository,
    private val audioStreamRepository: AudioStreamRepository,
    private val artworkRepository: com.varun.obsidian.core.artwork.ArtworkRepository,
    private val crossfadeCoordinator: CrossfadeCoordinator
) {
    private var mediaControllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null

    private val _playbackState = MutableStateFlow(PlaybackState())
    val playbackState: StateFlow<PlaybackState> = _playbackState.asStateFlow()

    private val _currentPosition = MutableStateFlow(0L)
    val currentPosition: StateFlow<Long> = _currentPosition.asStateFlow()

    private val _bufferedPosition = MutableStateFlow(0L)
    val bufferedPosition: StateFlow<Long> = _bufferedPosition.asStateFlow()

    private val _sleepTimerRemainingMs = MutableStateFlow(0L)
    val sleepTimerRemainingMs: StateFlow<Long> = _sleepTimerRemainingMs.asStateFlow()
    
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    internal var playerUiVisible = false
        set(value) {
            field = value
            if (value && mediaController?.isPlaying == true) {
                progressJob?.cancel()
                startProgressTracker()
            }
        }
    private var progressJob: Job? = null
    private val checkpoint = QueueCheckpoint(context)
    private var saveQueueJob: Job? = null
    private var restoreQueueJob: Job? = null
    private var resumeAfterRestore = false
    private val seenCanonicalIds = mutableSetOf<String>()
    private var sleepTimerJob: Job? = null
    private var stopAtEndOfTrack = false
    
    // History Tracking State
    private var currentTrackIdForHistory: String? = null
    private var playbackMillisForCurrentTrack = 0L
    private var hasAddedToHistoryForCurrentTrack = false
    private var nextTrackIdForCanvas: String? = null
    private var currentCanvasJob: Job? = null
    private var nextCanvasJob: Job? = null
    
    private var isManualSkip = false
    private var lastPreviousClickTime = 0L
    @Volatile private var pendingSkipDirection = 0
    @Volatile private var pendingSkipAtMs = 0L
    private val pendingTrackDirections = LinkedHashMap<String, Int>(8)
    private val skipDirectionLock = Any()
    private var transitionNonceCounter = 0L

    private fun clearPendingSkipDirections() {
        pendingSkipDirection = 0
        pendingSkipAtMs = 0L
        synchronized(skipDirectionLock) {
            pendingTrackDirections.clear()
        }
    }

    private fun recordPendingSkipDirection(direction: Int, targetMediaId: String? = null) {
        pendingSkipDirection = direction
        pendingSkipAtMs = android.os.SystemClock.elapsedRealtime()
        if (!targetMediaId.isNullOrBlank() && direction != 0) {
            synchronized(skipDirectionLock) {
                if (pendingTrackDirections.size >= 8) {
                    val firstKey = pendingTrackDirections.keys.firstOrNull()
                    if (firstKey != null) pendingTrackDirections.remove(firstKey)
                }
                pendingTrackDirections[targetMediaId] = direction
            }
        }
    }

    private fun consumePendingSkipDirection(newMediaId: String?): Int {
        val now = android.os.SystemClock.elapsedRealtime()
        val mapped = if (!newMediaId.isNullOrBlank()) {
            synchronized(skipDirectionLock) {
                pendingTrackDirections.remove(newMediaId)
            }
        } else null
        val fallback = if (pendingSkipDirection != 0 && (now - pendingSkipAtMs) <= 2_500L) {
            pendingSkipDirection
        } else {
            0
        }
        pendingSkipDirection = 0
        pendingSkipAtMs = 0L
        return mapped ?: fallback
    }



    /** Timeline index of the previous media-item transition — used to detect cycle wrap. */
    private var lastTimelineIndexForCycle: Int = -1

    val crossfadeCoordinatorInstance: CrossfadeCoordinator get() = crossfadeCoordinator

    private data class CanvasConfig(
        val show: Boolean,
        val token: String,
        val prioritize: Boolean,
        val cellular: Boolean,
        val metered: Boolean?
    )

    init {
        instance = this
        scope.launch {
            queueManager.loadingRadio.collect { loading ->
                _playbackState.update { it.copy(isLoadingRadio = loading) }
            }
        }
        val initialShuffle = userPreferencesManager.shuffleEnabled
        queueManager.setShuffleEnabled(initialShuffle)
        _playbackState.value = _playbackState.value.copy(
            shuffleEnabled = initialShuffle,
            shuffleModeEnabled = initialShuffle
        )

        // Restore persisted last-played track so PlayerScreen never displays "Unknown Track"
        com.varun.obsidian.features.widget.WidgetPersistence.getPersistedState(context)?.let { persisted ->
            if (!persisted.title.isNullOrBlank()) {
                val mediaId = persisted.mediaId ?: "persisted_${System.currentTimeMillis()}"
                val uri = if (AudioStreamRepository.isLocalMediaId(mediaId)) {
                    AudioStreamRepository.toLocalMediaUri(mediaId)
                } else {
                    Uri.parse("youtube://$mediaId?n=${Uri.encode(persisted.title)}&a=${Uri.encode(persisted.artist)}")
                }
                val resolvedArtUri = DownloadRepository.instance?.resolvePreferredArtworkUri(
                    mediaId = mediaId,
                    title = persisted.title,
                    artist = persisted.artist,
                    rawArtUri = persisted.artworkUri,
                    mediaUri = uri.toString()
                ) ?: persisted.artworkUri
                val metadata = MediaMetadata.Builder()
                    .setTitle(persisted.title)
                    .setArtist(persisted.artist)
                    .apply {
                        if (!resolvedArtUri.isNullOrBlank()) {
                            setArtworkUri(Uri.parse(resolvedArtUri))
                        }
                    }
                    .build()
                val restoredItem = MediaItem.Builder()
                    .setMediaId(mediaId)
                    .setUri(uri)
                    .setMediaMetadata(metadata)
                    .build()
                _playbackState.value = _playbackState.value.copy(
                    currentMediaItem = restoredItem,
                    nowPlaying = NowPlayingState(
                        mediaId = mediaId,
                        title = persisted.title,
                        artist = persisted.artist,
                        artworkUri = resolvedArtUri
                    ),
                    originalQueue = listOf(restoredItem),
                    queueItems = listOf(restoredItem),
                    currentIndex = 0
                )
            }
        }

        initializeController()
        scope.launch {
            var lastPushedKey: WidgetRenderKey? = null
            var pendingUpdateJob: kotlinx.coroutines.Job? = null
            _playbackState.collect { state ->
                val key = state.toWidgetRenderKey()
                if (key == lastPushedKey) {
                    pendingUpdateJob?.cancel()
                    pendingUpdateJob = null
                    return@collect
                }
                pendingUpdateJob?.cancel()
                pendingUpdateJob = scope.launch {
                    delay(150L)
                    if (key != lastPushedKey) {
                        lastPushedKey = key
                        com.varun.obsidian.features.widget.ObsidianWidgetProvider.updateAll(context, state)
                    }
                }
            }
        }
        scope.launch {
            kotlinx.coroutines.flow.combine(
                userPreferencesManager.showCanvasFlow,
                userPreferencesManager.spotifySpdcTokenFlow,
                userPreferencesManager.prioritizeSpotifyCanvasFlow,
                userPreferencesManager.canvasOverCellularFlow,
                userPreferencesManager.meteredConnectionFlow
            ) { show, token, prioritize, cellular, metered ->
                CanvasConfig(show, token, prioritize, cellular, metered)
            }.collect { config ->
                currentCanvasJob?.cancel()
                nextCanvasJob?.cancel()
                nextTrackIdForCanvas = null
                val isAllowed = SpotifyRepository.isAnimatedArtworkAllowedOnNetwork(
                    showCanvas = config.show,
                    canvasOverCellular = config.cellular,
                    meteredConnection = config.metered
                )
                if (!isAllowed) {
                    _playbackState.update {
                        it.copy(
                            currentCanvasUrl = null,
                            nextCanvasUrl = null
                        )
                    }
                } else {
                    _playbackState.update {
                        val sanitizedCurrent = SpotifyRepository.filterEffectiveCanvasUrl(
                            it.currentCanvasUrl,
                            config.show,
                            config.prioritize
                        )
                        it.copy(
                            currentCanvasUrl = sanitizedCurrent,
                            nextCanvasUrl = null
                        )
                    }
                    val mediaItem = mediaController?.currentMediaItem ?: _playbackState.value.currentMediaItem
                    if (mediaItem != null) {
                        val mediaId = mediaItem.mediaId
                        val title = mediaItem.mediaMetadata.title?.toString() ?: ""
                        val artist = mediaItem.mediaMetadata.artist?.toString() ?: ""
                        val album = mediaItem.mediaMetadata.albumTitle?.toString() ?: ""
                        if (title.isNotBlank()) {
                            currentCanvasJob = scope.launch(Dispatchers.IO) {
                                val effectiveUrl = fetchEffectiveCanvasUrl(title, artist, album)
                                withContext(Dispatchers.Main) {
                                    val activeId = resolveActiveTrackIdOnMain()
                                    if (shouldApplyCanvasResult(isCanvasAllowedNow(), mediaId, activeId)) {
                                        _playbackState.update { state ->
                                            if (state.currentMediaItem?.mediaId == mediaId || state.nowPlaying.mediaId == mediaId) {
                                                state.copy(currentCanvasUrl = effectiveUrl)
                                            } else state
                                        }
                                    }
                                }
                            }
                        }
                    }
                    prefetchNextCanvas(mediaController)
                }
            }
        }
    }

    fun ensureServiceStarted() {
        if (mediaController == null && mediaControllerFuture == null) {
            initializeController()
        }
    }

    private fun initializeController() {
        val sessionToken = SessionToken(
            context,
            ComponentName(context, ObsidianPlaybackService::class.java)
        )
        val future = MediaController.Builder(context, sessionToken)
            .setListener(object : MediaController.Listener {
                override fun onDisconnected(controller: MediaController) {
                    if (mediaController !== controller) return
                    restoreQueueJob?.cancel()
                    resumeAfterRestore = false
                    mediaController = null
                    mediaControllerFuture = null
                    progressJob?.cancel()
                    _playbackState.update { it.copy(isPlaying = false, isBuffering = false) }
                }
            })
            .buildAsync()
        mediaControllerFuture = future
        future.addListener({
            if (mediaControllerFuture !== future) return@addListener
            val controller = try {
                future.get()
            } catch (e: Exception) {
                mediaControllerFuture = null
                _playbackState.update { it.copy(isPlaying = false, isBuffering = false) }
                Log.w("PlaybackController", "Connection failed, retry on next playback request", e)
                return@addListener
            }
            mediaController = controller
            controller.shuffleModeEnabled = false
            setupListeners()
            syncInitialState()
            if (controller.mediaItemCount == 0) restoreIfIdle(controller)
        }, ContextCompat.getMainExecutor(context))
    }

    private fun restoreIfIdle(controller: MediaController) {
        val generation = queueManager.sessionGeneration
        restoreQueueJob = scope.launch {
            saveQueueJob?.join()
            val saved = checkpoint.read(musicService)
            val resume = resumeAfterRestore
            resumeAfterRestore = false
            if (!canRestoreQueue(mediaController === controller && controller.isConnected,
                    controller.mediaItemCount, generation, queueManager.sessionGeneration)) return@launch
            if (saved == null) {
                if (resume) _playbackState.value.currentMediaItem?.let(::playTrack)
                return@launch
            }
            try {
                controller.pause()
                controller.repeatMode = saved.repeat
                queueManager.setContext(saved.context, saved.shuffled, saved.source)
                _playbackState.update { it.copy(originalQueue = saved.source) }
                controller.setMediaItems(saved.items, saved.index, saved.position)
                if (resume && !discoveryAudioOwned) controller.play()
            } catch (failure: RuntimeException) {
                if (controller.mediaItemCount == 0) queueManager.invalidate()
                Log.w(TAG, "Could not restore session (${failure.javaClass.simpleName})")
            }
        }
    }

    private fun recordPosition(controller: MediaController) {
        val entry = controller.currentMediaItem?.queueEntryId() ?: return
        checkpoint.update(entry, controller.currentPosition, controller.repeatMode)
    }

    private fun scheduleQueueSave(controller: MediaController) {
        val owner = queueManager.currentContext() ?: return
        val items = _playbackState.value.queueItems
        if (items.isEmpty() || items.size != controller.mediaItemCount) return
        val source = queueManager.sourceItems
        val shuffled = queueManager.isShuffleEnabled()
        recordPosition(controller)
        saveQueueJob?.cancel()
        saveQueueJob = scope.launch {
            delay(180)
            if (queueManager.currentContext() === owner) checkpoint.save(owner, source, items, shuffled)
        }
    }

    private fun whenConnected(action: (MediaController) -> Unit) {
        val pending = mediaControllerFuture ?: return
        val generation = queueManager.sessionGeneration
        pending.addListener({
            if (pending !== mediaControllerFuture || generation != queueManager.sessionGeneration) return@addListener
            try {
                val controller = pending.get()
                if (controller.isConnected) action(controller)
            } catch (e: Exception) {
                Log.w(TAG, "Pending playback request failed", e)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun syncInitialState() {
        mediaController?.let { controller ->
            updateQueue(controller)
            val currentItem = controller.currentMediaItem ?: _playbackState.value.currentMediaItem
            val nowPlayingState = if (controller.currentMediaItem != null) {
                NowPlayingState(controller.currentMediaItem)
            } else {
                _playbackState.value.nowPlaying
            }
            _playbackState.value = _playbackState.value.copy(
                isPlaying = controller.isPlaying,
                isBuffering = controller.playbackState == Player.STATE_BUFFERING,
                currentMediaItem = currentItem,
                nowPlaying = nowPlayingState,
                duration = controller.duration.coerceAtLeast(0L),
                currentIndex = getShuffledIndex(controller),
                shuffleModeEnabled = queueManager.isShuffleEnabled(),
                shuffleEnabled = queueManager.isShuffleEnabled(),
                repeatMode = controller.repeatMode
            )
            if (controller.isPlaying) startProgressTracker()
            prefetchNextCanvas(controller)
        }
    }

    private fun setupListeners() {
        mediaController?.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                val controller = mediaController ?: return
                if (player === controller && events.containsAny(
                        Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_REPEAT_MODE_CHANGED,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION
                    )) recordPosition(controller)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                mediaController?.let { controller ->
                    syncActiveMediaItemIfChanged(controller)
                }
                _playbackState.value = _playbackState.value.copy(isPlaying = isPlaying)
                mediaController?.let { controller ->
                    if (isPlaying || (controller.playWhenReady && controller.playbackState == Player.STATE_READY)) {
                        startProgressTracker()
                    } else if (!isPlaying && !controller.playWhenReady) {
                        progressJob?.cancel()
                    }
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                mediaController?.let { controller ->
                    if (discoveryAudioOwned && playWhenReady) controller.pause()
                    syncActiveMediaItemIfChanged(controller)
                    _playbackState.value = _playbackState.value.copy(isPlaying = controller.isPlaying)
                    if (controller.isPlaying || (playWhenReady && controller.playbackState != Player.STATE_ENDED && controller.playbackState != Player.STATE_IDLE)) {
                        startProgressTracker()
                    } else if (!playWhenReady) {
                        progressJob?.cancel()
                    }
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val isBuffering = playbackState == Player.STATE_BUFFERING
                mediaController?.let { controller ->
                    syncActiveMediaItemIfChanged(controller)
                    val isPlaying = controller.isPlaying
                    _playbackState.value = _playbackState.value.copy(
                        isBuffering = isBuffering,
                        isPlaying = isPlaying
                    )
                    if (isPlaying || (controller.playWhenReady && playbackState == Player.STATE_READY)) {
                        startProgressTracker()
                    }
                } ?: run {
                    _playbackState.value = _playbackState.value.copy(isBuffering = isBuffering)
                }
            }

            override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) {
                mediaController?.let { syncActiveMediaItemIfChanged(it) }
            }

            override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
                // Speed/pitch changes must reach the lyrics clock immediately; otherwise the
                // extrapolated lyric positions drift as soon as the user changes speed.
                _playbackState.value = _playbackState.value.copy(
                    playbackSpeed = playbackParameters.speed.coerceAtLeast(0f)
                )
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                mediaController?.let { controller ->
                    syncActiveMediaItemIfChanged(controller)
                    _currentPosition.value = newPosition.positionMs.coerceAtLeast(0L)
                    _bufferedPosition.value = controller.bufferedPosition.coerceAtLeast(0L)
                    val isPlaying = controller.isPlaying
                    _playbackState.value = _playbackState.value.copy(isPlaying = isPlaying)
                    if (isPlaying || controller.playWhenReady) {
                        startProgressTracker()
                    }
                }
            }

            // Native Media3 shuffle stays permanently disabled; app-side session shuffle
            // never touches the player flag, so this legacy notification is a no-op guard.
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                mediaController?.let { controller ->
                    updateQueue(controller)
                    val isShuffle = queueManager.isShuffleEnabled()
                    _playbackState.value = _playbackState.value.copy(
                        shuffleModeEnabled = isShuffle,
                        shuffleEnabled = isShuffle,
                        currentIndex = getShuffledIndex(controller)
                    )
                }
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                val isShuffle = queueManager.isShuffleEnabled()
                _playbackState.value = _playbackState.value.copy(
                    repeatMode = repeatMode,
                    shuffleEnabled = isShuffle,
                    shuffleModeEnabled = isShuffle
                )
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    isManualSkip = false
                }
                mediaController?.let { controller ->
                    syncActiveMediaItem(controller, reason, mediaItem ?: controller.currentMediaItem)
                }
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                mediaController?.let {
                    updateQueue(it)
                    if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) scheduleQueueSave(it)
                    syncActiveMediaItemIfChanged(it)
                    prefetchNextCanvas(it)
                    _playbackState.value = _playbackState.value.copy(
                        currentIndex = getShuffledIndex(it)
                    )
                }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                // Recovery and stream/upgrade cache invalidation are owned exclusively by
                // ObsidianPlaybackService so transient errors never wipe QualityUpgrade or
                // multi-candidate YouTube fallback state from the UI controller side.
            }
        })
    }
    
    private fun updateQueue(controller: MediaController) {
        val items = ArrayList<MediaItem>(controller.mediaItemCount)
        val timeline = controller.currentTimeline
        if (!timeline.isEmpty) {
            var idx = timeline.getFirstWindowIndex(controller.shuffleModeEnabled)
            var count = 0
            while (idx != androidx.media3.common.C.INDEX_UNSET && count < timeline.windowCount) {
                items.add(controller.getMediaItemAt(idx))
                idx = timeline.getNextWindowIndex(idx, androidx.media3.common.Player.REPEAT_MODE_OFF, controller.shuffleModeEnabled)
                count++
            }
        }
        _playbackState.value = _playbackState.value.copy(queueItems = items)
    }

    private fun syncActiveMediaItemIfChanged(controller: MediaController) {
        val liveItem = controller.currentMediaItem ?: return
        val state = _playbackState.value
        val curItem = state.currentMediaItem
        if (curItem?.queueEntryId() != liveItem.queueEntryId() || hasMediaItemMetadataChanged(state.nowPlaying, curItem, liveItem)) {
            syncActiveMediaItem(controller, reason = null, mediaItem = liveItem)
        }
    }

    private fun syncActiveMediaItem(
        controller: MediaController,
        reason: Int?,
        mediaItem: MediaItem?,
    ) {
        _currentPosition.value = controller.currentPosition.coerceAtLeast(0L)
        _bufferedPosition.value = controller.bufferedPosition.coerceAtLeast(0L)

        // History tracking and Canvas reset for new track
        val newTrackId = mediaItem?.mediaId
        if (newTrackId != currentTrackIdForHistory) {
            currentTrackIdForHistory = newTrackId
            playbackMillisForCurrentTrack = 0L
            hasAddedToHistoryForCurrentTrack = false

            currentCanvasJob?.cancel()
            nextCanvasJob?.cancel()
            val canvasAllowed = isCanvasAllowedNow()
            val preloadedCanvas = if (canvasAllowed) {
                SpotifyRepository.filterEffectiveCanvasUrl(
                    if (newTrackId == nextTrackIdForCanvas) _playbackState.value.nextCanvasUrl else null,
                    userPreferencesManager.showCanvas,
                    userPreferencesManager.prioritizeSpotifyCanvas
                )
            } else null
            _playbackState.value = _playbackState.value.copy(
                currentCanvasUrl = preloadedCanvas,
                nextCanvasUrl = null
            )
            nextTrackIdForCanvas = null

            if (canvasAllowed && mediaItem != null) {
                val title = mediaItem.mediaMetadata.title?.toString() ?: ""
                val artist = mediaItem.mediaMetadata.artist?.toString() ?: ""
                val album = mediaItem.mediaMetadata.albumTitle?.toString() ?: ""
                if (title.isNotBlank() && preloadedCanvas == null) {
                    currentCanvasJob = scope.launch(Dispatchers.IO) {
                        val effectiveUrl = fetchEffectiveCanvasUrl(title, artist, album)
                        if (effectiveUrl != null) {
                            withContext(Dispatchers.Main) {
                                if (shouldApplyCanvasResult(isCanvasAllowedNow(), newTrackId, currentTrackIdForHistory)) {
                                    _playbackState.update { it.copy(currentCanvasUrl = effectiveUrl) }
                                }
                            }
                        }
                    }
                }
            }
            if (mediaItem != null) {
                val title = mediaItem.mediaMetadata.title?.toString() ?: ""
                val artist = mediaItem.mediaMetadata.artist?.toString() ?: ""
                val currentArt = mediaItem.mediaMetadata.artworkUri?.toString() ?: ""
                if (currentArt.isNotBlank() && title.isNotBlank() && newTrackId != null) {
                    triggerStudio4kLookup(newTrackId, title, artist, currentArt)
                }
            }
            prefetchNextCanvas(controller)
        }

        // SINGLE SOURCE OF TRUTH: title/artist/artwork/mediaId are published together,
        // atomically, when the player changes media items (via transition OR session.setPlayer swap).
        val prevState = _playbackState.value
        val prevMediaId = prevState.nowPlaying.mediaId
        val nextMediaId = mediaItem?.mediaId ?: ""
        val newIndex = getShuffledIndex(controller)
        val isTrackSwitch = !prevMediaId.isNullOrBlank() && nextMediaId.isNotBlank() && prevMediaId != nextMediaId
        val resolvedDirection = if (isTrackSwitch) {
            val explicit = consumePendingSkipDirection(nextMediaId)
            when {
                explicit != 0 -> explicit
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> 1
                prevState.currentIndex >= 0 && newIndex >= 0 && newIndex < prevState.currentIndex -> -1
                else -> 1
            }
        } else {
            0
        }
        val nextNonce = if (isTrackSwitch) ++transitionNonceCounter else prevState.transitionNonce

        _playbackState.value = prevState.copy(
            currentMediaItem = mediaItem,
            nowPlaying = NowPlayingState(mediaItem),
            duration = controller.duration.coerceAtLeast(0L),
            currentIndex = newIndex,
            shuffleEnabled = queueManager.isShuffleEnabled(),
            shuffleModeEnabled = queueManager.isShuffleEnabled(),
            transitionDirection = if (isTrackSwitch) resolvedDirection else prevState.transitionDirection,
            transitionNonce = nextNonce
        )
        _currentPosition.value = controller.currentPosition.coerceAtLeast(0L)
        _bufferedPosition.value = controller.bufferedPosition.coerceAtLeast(0L)
        if (stopAtEndOfTrack) {
            stopAtEndOfTrack = false
            controller.pause()
            _playbackState.value = _playbackState.value.copy(
                sleepTimerActive = false,
                sleepTimerEndOfTrack = false
            )
            return
        }

        // Shuffle cycle exhaustion: an AUTO transition into timeline index 0 occurs ONLY
        // when REPEAT_MODE_ALL is active and all songs have played once.
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO &&
            queueManager.isShuffleEnabled() &&
            controller.repeatMode == Player.REPEAT_MODE_ALL
        ) {
            val idx = controller.currentMediaItemIndex
            if (idx == 0 && controller.mediaItemCount > 1 &&
                lastTimelineIndexForCycle == controller.mediaItemCount - 1
            ) {
                queueManager.incrementCycle()
                reorderPending(controller, true)
            }
        }
        lastTimelineIndexForCycle = controller.currentMediaItemIndex
    }

    private fun prefetchNextCanvas(controller: MediaController?) {
        val ctrl = controller ?: return
        if (!isCanvasAllowedNow()) {
            nextCanvasJob?.cancel()
            nextTrackIdForCanvas = null
            _playbackState.value = _playbackState.value.copy(nextCanvasUrl = null)
            return
        }
        val timeline = ctrl.currentTimeline
        if (timeline.isEmpty) return
        val nextIndex = timeline.getNextWindowIndex(
            ctrl.currentMediaItemIndex,
            ctrl.repeatMode,
            ctrl.shuffleModeEnabled
        )
        if (nextIndex != androidx.media3.common.C.INDEX_UNSET && nextIndex < ctrl.mediaItemCount) {
            val nextItem = ctrl.getMediaItemAt(nextIndex)
            val nextId = nextItem.mediaId
            val existingAllowed = SpotifyRepository.filterEffectiveCanvasUrl(
                _playbackState.value.nextCanvasUrl,
                userPreferencesManager.showCanvas,
                userPreferencesManager.prioritizeSpotifyCanvas
            )
            if (nextId == nextTrackIdForCanvas && existingAllowed != null) return
            nextCanvasJob?.cancel()
            if (existingAllowed == null && _playbackState.value.nextCanvasUrl != null) {
                _playbackState.value = _playbackState.value.copy(nextCanvasUrl = null)
            }
            nextTrackIdForCanvas = nextId
            val title = nextItem.mediaMetadata.title?.toString() ?: ""
            val artist = nextItem.mediaMetadata.artist?.toString() ?: ""
            val album = nextItem.mediaMetadata.albumTitle?.toString() ?: ""
            if (title.isNotBlank()) {
                nextCanvasJob = scope.launch(Dispatchers.IO) {
                    val effectiveUrl = fetchEffectiveCanvasUrl(title, artist, album)
                    withContext(Dispatchers.Main) {
                        if (shouldApplyCanvasResult(isCanvasAllowedNow(), nextId, nextTrackIdForCanvas)) {
                            _playbackState.update { it.copy(nextCanvasUrl = effectiveUrl) }
                        }
                    }
                }
            }
        } else {
            nextCanvasJob?.cancel()
            nextTrackIdForCanvas = null
            _playbackState.value = _playbackState.value.copy(nextCanvasUrl = null)
        }
    }

    private fun getShuffledIndex(controller: MediaController): Int {
        val timeline = controller.currentTimeline
        if (timeline.isEmpty) return -1
        val targetIndex = controller.currentMediaItemIndex
        if (!controller.shuffleModeEnabled) return targetIndex
        var idx = timeline.getFirstWindowIndex(controller.shuffleModeEnabled)
        var count = 0
        while (idx != androidx.media3.common.C.INDEX_UNSET && count < timeline.windowCount) {
            if (idx == targetIndex) return count
            idx = timeline.getNextWindowIndex(idx, androidx.media3.common.Player.REPEAT_MODE_OFF, controller.shuffleModeEnabled)
            count++
        }
        return -1
    }

    private fun startProgressTracker() {
        if (progressJob?.isActive == true) return
        progressJob = scope.launch {
            var lastTick = android.os.SystemClock.elapsedRealtime()
            var lastCheckpoint = lastTick
            var lastId = currentTrackIdForHistory
            while (isActive) {
                val controller = mediaController ?: break

                syncActiveMediaItemIfChanged(controller)
                _currentPosition.value = controller.currentPosition.coerceAtLeast(0L)
                _bufferedPosition.value = controller.bufferedPosition.coerceAtLeast(0L)
                if (!controller.isPlaying) break
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastCheckpoint >= 15_000L) {
                    recordPosition(controller)
                    lastCheckpoint = now
                }
                val elapsed = now - lastTick
                lastTick = now

                if (_playbackState.value.duration != controller.duration.coerceAtLeast(0L)) {
                    _playbackState.value = _playbackState.value.copy(
                        duration = controller.duration.coerceAtLeast(0L)
                    )
                }

                // Add track to history after 20 seconds of continuous or cumulative playback
                val mediaItem = controller.currentMediaItem
                if (mediaItem != null) {
                    val videoId = mediaItem.mediaId
                    val sameTrack = lastId == videoId
                    lastId = videoId
                    if (sameTrack && videoId == currentTrackIdForHistory && !hasAddedToHistoryForCurrentTrack) {
                        playbackMillisForCurrentTrack += elapsed
                        if (playbackMillisForCurrentTrack >= 20000L) {
                            hasAddedToHistoryForCurrentTrack = true
                            val title  = mediaItem.mediaMetadata.title?.toString() ?: ""
                            val artist = mediaItem.mediaMetadata.artist?.toString() ?: ""
                            val artwork = mediaItem.mediaMetadata.artworkUri?.toString() ?: ""

                            val searchResult = com.varun.obsidian.core.music.SearchResult(
                                videoId = videoId,
                                title   = title,
                                uploader = artist,
                                thumbnailUrl = artwork
                            )
                            historyRepository.addTrack(searchResult, "auto")
                        }
                    }
                }
                delay(if (playerUiVisible) 100L else 1_000L)
            }
        }
    }

    /**
     * Prefetches the current track's artwork and upgrades it in the background strictly using
     * its own exact canonical 4K artwork URL (never substituting another song's image) once the
     * fast base artwork is already displayed.
     */
    fun triggerStudio4kLookup(trackId: String, title: String, artist: String, originalArtworkUrl: String) {
        if (originalArtworkUrl.isBlank()) return
        val canonicalKey = com.varun.obsidian.core.artwork.ArtworkKey.parse(originalArtworkUrl) ?: return
        artworkRepository.upgradeTo4kSameIdentity(canonicalKey)
    }

    fun prewarmArtwork(artUrl: String?) {
        val key = com.varun.obsidian.core.artwork.ArtworkKey.parse(artUrl) ?: return
        artworkRepository.request(key)
    }

    /**
     * Searches YouTube Music for the track on the widget and plays it fresh from the start,
     * matching the exact search-and-play flow in the app.
     */
    suspend fun playSongFromWidget(title: String, artist: String, mediaId: String? = null) {
        if (_playbackState.value.currentMediaItem != null &&
            (mediaId.isNullOrBlank() || mediaId == _playbackState.value.currentMediaItem?.mediaId)) {
            resumePlayback()
            return
        }
        ensureServiceStarted()
        withContext(Dispatchers.IO) {
            try {
                val cleanTitle = title.trim()
                val cleanArtist = artist.trim()
                if (cleanTitle.isBlank() || cleanTitle.equals("Song title", ignoreCase = true)) {
                    _playbackState.value.currentMediaItem?.let {
                        withContext(Dispatchers.Main) { playTrack(it) }
                    }
                    return@withContext
                }

                val query = if (cleanArtist.isNotBlank() &&
                    !cleanArtist.equals("Unknown", ignoreCase = true) &&
                    !cleanArtist.equals("Obsidian Music", ignoreCase = true) &&
                    !cleanArtist.equals("Artist", ignoreCase = true)) {
                    "$cleanTitle $cleanArtist"
                } else {
                    cleanTitle
                }

                val searchResponse = musicService.searchYouTubeMusic(query)
                val playableResults = searchResponse.results.filter {
                    (it.type == "song" || it.type == "video") &&
                        AudioStreamRepository.isValidYouTubeVideoId(it.videoId)
                }
                val match = (if (!mediaId.isNullOrBlank()) {
                    playableResults.firstOrNull { it.videoId == mediaId }
                } else null) ?: run {
                    val queryVersions = com.varun.obsidian.core.sources.TrackMatcher.extractAlteredVersions(query)
                    val matchingVersions = playableResults.filter { res ->
                        val resVersions = com.varun.obsidian.core.sources.TrackMatcher.extractAlteredVersions(res.title)
                        (resVersions - queryVersions).isEmpty()
                    }
                    val candidates = if (matchingVersions.isNotEmpty()) matchingVersions else playableResults
                    candidates.maxByOrNull { it.qualityScore } ?: playableResults.firstOrNull()
                }

                if (match != null) {
                    val mediaItem = musicService.buildMediaItem(match)
                    withContext(Dispatchers.Main) {
                        playTrack(mediaItem)
                    }
                } else if (!mediaId.isNullOrBlank()) {
                    val uri = if (AudioStreamRepository.isLocalMediaId(mediaId)) {
                        AudioStreamRepository.toLocalMediaUri(mediaId)
                    } else {
                        Uri.parse("youtube://$mediaId").buildUpon()
                            .appendQueryParameter("n", cleanTitle)
                            .appendQueryParameter("a", cleanArtist)
                            .build()
                    }
                    val metadata = MediaMetadata.Builder()
                        .setTitle(cleanTitle)
                        .setArtist(cleanArtist)
                        .build()
                    val fallbackItem = MediaItem.Builder()
                        .setMediaId(mediaId)
                        .setUri(uri)
                        .setMediaMetadata(metadata)
                        .build()
                    withContext(Dispatchers.Main) {
                        playTrack(fallbackItem)
                    }
                }
            } catch (e: Exception) {
                Log.e("PlaybackController", "Failed to playSongFromWidget", e)
            }
        }
    }

    private fun isCollectionContainerItem(item: MediaItem): Boolean {
        if (com.varun.obsidian.core.data.repository.AudioStreamRepository.isCollectionBrowseId(item.mediaId)) {
            return true
        }
        val itemType = item.mediaMetadata.extras?.getString("type")
        return itemType in setOf("album", "playlist", "artist")
    }

    @Volatile
    private var discoveryAudioOwned = false

    /** Pause only Obsidian's normal player. Queue, position and quality settings stay as-is. */
    internal fun setDiscoveryAudioOwned(owned: Boolean) {
        discoveryAudioOwned = owned
        if (!owned) return
        resumeAfterRestore = false
        val controller = mediaController
        if (controller != null) controller.pause()
        else whenConnected { if (discoveryAudioOwned) it.pause() }
    }

    /**
     * Synchronous hook fired whenever the user manually switches tracks or restarts via transport
     * controls so Listen Together joiners enter personal listening mode immediately with zero race.
     */
    @Volatile
    var onManualUserTrackChange: (() -> Unit)? = null

    fun playTrackById(videoId: String) {
        val cleanId = videoId.trim()
        if (!AudioStreamRepository.isValidYouTubeVideoId(cleanId)) return
        val currentId = _playbackState.value.currentMediaItem?.mediaId
        if (currentId == cleanId) {
            resumePlayback()
            return
        }
        ensureServiceStarted()
        resumeAfterRestore = false
        restoreQueueJob?.cancel()
        scope.launch {
            val mediaItem = withContext(Dispatchers.IO) {
                val match = runCatching {
                    musicService.getRadioTracks(cleanId).results.firstOrNull { it.videoId == cleanId }
                }.getOrNull()
                if (match != null) {
                    musicService.buildMediaItem(match)
                } else {
                    MediaItem.Builder()
                        .setMediaId(cleanId)
                        .setUri(Uri.parse("youtube://$cleanId"))
                        .setMediaMetadata(
                            MediaMetadata.Builder()
                                .setTitle("Loading…")
                                .build()
                        )
                        .build()
                }
            }
            playTrack(mediaItem)
        }
    }

    fun playTrack(mediaItem: MediaItem) {
        if (discoveryAudioOwned) return
        if (isCollectionContainerItem(mediaItem)) return
        onManualUserTrackChange?.invoke()
        ensureServiceStarted()
        resumeAfterRestore = false
        restoreQueueJob?.cancel()
        val targetItem = mediaItem.withQueueEntryId() // Original artworkUri preserved — identity owned by ArtworkRepository.
        mediaController?.shuffleModeEnabled = false
        _currentPosition.value = 0L

        // A direct selection starts its own radio session.
        val isVideo = targetItem.isVideo
        queueManager.setContext(
            QueueContext(
                sourceType = QueueSourceType.SINGLE_TRACK,
                sourceId = targetItem.mediaId,
                orderedMediaIds = listOfNotNull(targetItem.mediaId),
                startIndex = 0,
                isVideo = isVideo
            ),
            shuffle = false,
            source = listOf(targetItem)
        )
        val isShuffle = false
        userPreferencesManager.shuffleEnabled = false
        val prevMediaId = _playbackState.value.nowPlaying.mediaId
        val isTrackSwitch = !prevMediaId.isNullOrBlank() && prevMediaId != targetItem.mediaId
        clearPendingSkipDirections()
        _playbackState.value = _playbackState.value.copy(
            isLoadingRadio = false,
            originalQueue = listOf(targetItem),
            queueItems = listOf(targetItem),
            currentMediaItem = targetItem,
            nowPlaying = NowPlayingState(targetItem),
            currentIndex = 0,
            isPlaying = true,
            shuffleEnabled = isShuffle,
            shuffleModeEnabled = isShuffle,
            transitionDirection = TrackTransitionDirection.forDirectSelection(isTrackSwitch),
            transitionNonce = if (isTrackSwitch) ++transitionNonceCounter else _playbackState.value.transitionNonce
        )
        seenCanonicalIds.clear()

        targetItem.mediaMetadata.artworkUri?.toString()?.let { artUrl ->
            prewarmArtwork(artUrl)
        }

        val title = targetItem.mediaMetadata.title?.toString() ?: ""
        val artist = targetItem.mediaMetadata.artist?.toString() ?: ""
        val currentArt = targetItem.mediaMetadata.artworkUri?.toString() ?: ""
        if (targetItem.mediaId.isNotBlank() &&
            targetItem.localConfiguration?.uri?.scheme == "youtube" &&
            !com.varun.obsidian.core.data.repository.AudioStreamRepository.isCollectionBrowseId(targetItem.mediaId)
        ) {
            // Seed metadata only; avoid firing redundant prewarm/prewarmNext on the exact track
            // about to be prepared and played immediately below.
            audioStreamRepository.cacheTarget(targetItem.mediaId, buildTrackTarget(targetItem))
        }
        if (currentArt.isNotBlank() && title.isNotBlank()) {
            triggerStudio4kLookup(targetItem.mediaId, title, artist, currentArt)
        }

        val playAction = { controller: MediaController ->
            controller.volume = 1.0f
            controller.setMediaItem(targetItem)
            controller.prepare()
            controller.play()
        }
        mediaController?.let(playAction) ?: whenConnected(playAction)
    }
    
    fun setPlaylist(mediaItems: List<MediaItem>) {
        // Legacy entry point — treat as a bounded, contextless list (no radio).
        playPlaylist(mediaItems, 0, QueueSourceType.FOLDER, null)
    }
    
    /** Materialize the complete source once. Only the service appends recommendations. */
    fun playPlaylist(
        mediaItems: List<MediaItem>,
        startIndex: Int = 0,
        sourceType: QueueSourceType = QueueSourceType.FOLDER,
        sourceId: String? = null,
        shuffle: Boolean = false,
        selectedRow: Boolean = false
    ) {
        if (discoveryAudioOwned || mediaItems.isEmpty()) return
        onManualUserTrackChange?.invoke()
        val requestedStart = mediaItems.getOrNull(startIndex)
        val playableItems = mediaItems.filterNot(::isCollectionContainerItem)
        if (playableItems.isEmpty()) return
        val adjustedStartIndex = requestedStart?.let { req ->
            playableItems.indexOfFirst { it === req }.takeIf { it >= 0 }
        } ?: startIndex.coerceIn(playableItems.indices)
        ensureServiceStarted()
        resumeAfterRestore = false
        restoreQueueJob?.cancel()

        // Tag every item with a unique queue entry UUID so duplicate songs are distinct entries
        val taggedItems = playableItems.map { it.withQueueEntryId() }
        val effectiveShuffle = shuffle
        userPreferencesManager.shuffleEnabled = effectiveShuffle

        val first = adjustedStartIndex.coerceIn(taggedItems.indices)
        val traversal = if (effectiveShuffle && !selectedRow) taggedItems else QueueSession.startingAt(taggedItems, first)
        val finalQueue = when {
            !effectiveShuffle -> traversal
            selectedRow -> traversal.take(1) + traversal.drop(1).shuffled()
            else -> taggedItems.shuffled()
        }
        val startItem = finalQueue.first()
        val finalStartIndex = 0

        val isVideo = startItem.isVideo
        queueManager.setContext(
            QueueContext(
                sourceType = sourceType,
                sourceId = sourceId,
                orderedMediaIds = taggedItems.map { it.mediaId },
                startIndex = taggedItems.indexOfFirst { it === startItem },
                selectedRow = selectedRow,
                sessionNonce = if (effectiveShuffle) System.nanoTime() else 0L,
                isVideo = isVideo
            ),
            shuffle = effectiveShuffle,
            source = traversal
        )

        mediaController?.shuffleModeEnabled = false
        _currentPosition.value = 0L
        val prevMediaId = _playbackState.value.nowPlaying.mediaId
        val isTrackSwitch = !prevMediaId.isNullOrBlank() && prevMediaId != startItem.mediaId
        clearPendingSkipDirections()
        _playbackState.value = _playbackState.value.copy(
            isLoadingRadio = false,
            originalQueue = traversal,
            queueItems = finalQueue,
            currentMediaItem = startItem,
            nowPlaying = NowPlayingState(startItem),
            currentIndex = finalStartIndex,
            isPlaying = true,
            shuffleEnabled = effectiveShuffle,
            shuffleModeEnabled = effectiveShuffle,
            transitionDirection = TrackTransitionDirection.forDirectSelection(isTrackSwitch),
            transitionNonce = if (isTrackSwitch) ++transitionNonceCounter else _playbackState.value.transitionNonce
        )

        seenCanonicalIds.clear()

        startItem.mediaMetadata.artworkUri?.toString()?.let { artUrl ->
            prewarmArtwork(artUrl)
        }

        val title = startItem.mediaMetadata.title?.toString() ?: ""
        val artist = startItem.mediaMetadata.artist?.toString() ?: ""
        val currentArt = startItem.mediaMetadata.artworkUri?.toString() ?: ""
        if (startItem.mediaId.isNotBlank() && startItem.localConfiguration?.uri?.scheme == "youtube") {
            // Seed metadata only; avoid firing redundant prewarm/prewarmNext on track #1 right before play.
            audioStreamRepository.cacheTarget(startItem.mediaId, buildTrackTarget(startItem))
        }
        if (currentArt.isNotBlank() && title.isNotBlank()) {
            triggerStudio4kLookup(startItem.mediaId, title, artist, currentArt)
        }

        val playAction = { controller: androidx.media3.session.MediaController ->
            controller.volume = 1.0f
            controller.setMediaItems(finalQueue, finalStartIndex, 0L)
            controller.prepare()
            controller.play()
        }

        mediaController?.let(playAction) ?: whenConnected(playAction)
    }

    // Shuffles and apply modes removed.

    fun hasActiveSession(): Boolean {
        val controller = mediaController ?: return false
        return controller.currentMediaItem != null
    }

    fun resumePlayback() {
        if (discoveryAudioOwned) return
        ensureServiceStarted()
        val controller = mediaController
        if (controller == null) {
            whenConnected { resumePlayback() }
        } else if (controller.currentMediaItem != null) {
            if (controller.volume < 0.05f) controller.volume = 1.0f
            if (!controller.isPlaying) controller.play()
        } else if (restoreQueueJob?.isActive == true) {
            resumeAfterRestore = true
        } else {
            _playbackState.value.currentMediaItem?.let(::playTrack)
        }
    }

    fun togglePlayPause() {
        val controller = mediaController
        when {
            resumeAfterRestore -> resumeAfterRestore = false
            controller?.isPlaying == true -> controller.pause()
            else -> resumePlayback()
        }
    }

    private fun mainThreadController(): MediaController? =
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) mediaController else null

    val currentPlayWhenReady: Boolean
        get() = mainThreadController()?.playWhenReady ?: _playbackState.value.isPlaying

    val currentIsPlaying: Boolean
        get() = mainThreadController()?.isPlaying ?: _playbackState.value.isPlaying

    val currentIsBuffering: Boolean
        get() = mainThreadController()?.let { it.playbackState == Player.STATE_BUFFERING }
            ?: _playbackState.value.isBuffering

    val currentRawPositionMs: Long
        get() = (mainThreadController()?.currentPosition ?: _currentPosition.value).coerceAtLeast(0L)

    val currentBufferedPercentage: Int
        get() = mainThreadController()?.bufferedPercentage ?: 0

    fun pausePlayback() {
        resumeAfterRestore = false
        mediaController?.pause()
    }

    fun setRemoteVolume(volume: Float) {
        mediaController?.volume = volume.coerceIn(0f, 1f)
    }

    fun setRemotePlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.90f, 1.10f)
        val controller = mediaController ?: return
        if (kotlin.math.abs(controller.playbackParameters.speed - clamped) >= 0.005f) {
            controller.setPlaybackSpeed(clamped)
        }
    }

    fun seekToRemote(position: Long) {
        val safePos = position.coerceAtLeast(0L)
        _currentPosition.value = safePos
        mediaController?.let { controller ->
            controller.seekTo(safePos)
            if (controller.isPlaying || controller.playWhenReady) {
                startProgressTracker()
            }
        }
    }

    /**
     * Updates only upcoming items after the currently playing index so queue updates from the
     * host never tear down or re-buffer the guest's active track.
     */
    fun updateRemoteUpcomingQueue(upcomingItems: List<MediaItem>) {
        val controller = mediaController ?: return
        val curIdx = controller.currentMediaItemIndex
        if (curIdx < 0 || curIdx >= controller.mediaItemCount) return
        val currentItem = controller.getMediaItemAt(curIdx)
        val taggedUpcoming = upcomingItems
            .filter { it.mediaId.isNotBlank() && it.mediaId != currentItem.mediaId }
            .distinctBy { it.mediaId }
            .map { it.withQueueEntryId() }
        val existingAfter = curIdx + 1
        if (existingAfter < controller.mediaItemCount || taggedUpcoming.isNotEmpty()) {
            controller.replaceMediaItems(existingAfter, controller.mediaItemCount, taggedUpcoming)
        }
        val combined = listOf(currentItem) + taggedUpcoming
        _playbackState.value = _playbackState.value.copy(
            originalQueue = combined,
            queueItems = combined,
            currentIndex = 0,
        )
    }

    /**
     * Smoothly switches a Listen Together guest to [targetMediaId]. If the track already exists
     * inside the guest's active queue, jumps directly to it without clearing or rebuilding the
     * queue; otherwise replaces the queue cleanly at index 0.
     */
    fun playOrSeekRemoteTrack(
        orderedQueue: List<MediaItem>,
        targetMediaId: String,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ) {
        if (discoveryAudioOwned || orderedQueue.isEmpty()) return
        val controller = mediaController
        val existingIdx = if (controller != null) {
            (0 until controller.mediaItemCount).firstOrNull { i ->
                controller.getMediaItemAt(i).mediaId == targetMediaId
            } ?: -1
        } else -1
        if (controller != null && existingIdx >= 0) {
            val safeStart = startPositionMs.coerceAtLeast(0L)
            _currentPosition.value = safeStart
            controller.volume = 1.0f
            controller.seekTo(existingIdx, safeStart)
            controller.playWhenReady = playWhenReady
            if (playWhenReady) controller.play() else controller.pause()
            val targetItem = controller.getMediaItemAt(existingIdx)
            val prevMediaId = _playbackState.value.nowPlaying.mediaId
            val isTrackSwitch = !prevMediaId.isNullOrBlank() && prevMediaId != targetItem.mediaId
            _playbackState.value = _playbackState.value.copy(
                currentMediaItem = targetItem,
                nowPlaying = NowPlayingState(targetItem),
                currentIndex = existingIdx,
                isPlaying = playWhenReady,
                transitionDirection = if (isTrackSwitch) TrackTransitionDirection.NEXT_RIGHT_TO_LEFT else _playbackState.value.transitionDirection,
                transitionNonce = if (isTrackSwitch) ++transitionNonceCounter else _playbackState.value.transitionNonce,
            )
            // Keep upcoming items aligned without interrupting the newly active item
            val upcoming = orderedQueue.dropWhile { it.mediaId != targetMediaId }.drop(1)
            if (upcoming.isNotEmpty()) {
                val taggedUpcoming = upcoming
                    .filter { it.mediaId.isNotBlank() && it.mediaId != targetMediaId }
                    .distinctBy { it.mediaId }
                    .map { it.withQueueEntryId() }
                controller.replaceMediaItems(existingIdx + 1, controller.mediaItemCount, taggedUpcoming)
            }
            return
        }
        applyRemoteQueue(orderedQueue, startPositionMs, playWhenReady)
    }

    /**
     * Replaces the active playback queue for a Listen Together guest session without
     * overwriting the user's saved shuffle preference or dropping the requested start offset.
     */
    fun applyRemoteQueue(
        items: List<MediaItem>,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ) {
        if (discoveryAudioOwned || items.isEmpty()) return
        ensureServiceStarted()
        resumeAfterRestore = false
        restoreQueueJob?.cancel()

        val taggedItems = items.map { it.withQueueEntryId() }
        val startItem = taggedItems.first()
        queueManager.setContext(
            QueueContext(
                sourceType = QueueSourceType.FOLDER,
                sourceId = "listen_together",
                orderedMediaIds = taggedItems.map { it.mediaId },
                startIndex = 0,
                isVideo = startItem.isVideo,
            ),
            shuffle = false,
            source = taggedItems,
        )
        mediaController?.shuffleModeEnabled = false
        val safeStart = startPositionMs.coerceAtLeast(0L)
        _currentPosition.value = safeStart
        val prevMediaId = _playbackState.value.nowPlaying.mediaId
        val isTrackSwitch = !prevMediaId.isNullOrBlank() && prevMediaId != startItem.mediaId
        clearPendingSkipDirections()
        _playbackState.value = _playbackState.value.copy(
            isLoadingRadio = false,
            originalQueue = taggedItems,
            queueItems = taggedItems,
            currentMediaItem = startItem,
            nowPlaying = NowPlayingState(startItem),
            currentIndex = 0,
            isPlaying = playWhenReady,
            shuffleEnabled = false,
            shuffleModeEnabled = false,
            transitionDirection = TrackTransitionDirection.forDirectSelection(isTrackSwitch),
            transitionNonce = if (isTrackSwitch) ++transitionNonceCounter else _playbackState.value.transitionNonce,
        )
        seenCanonicalIds.clear()
        startItem.mediaMetadata.artworkUri?.toString()?.let(::prewarmArtwork)

        val applyAction = { controller: MediaController ->
            controller.volume = 1.0f
            controller.setMediaItems(taggedItems, 0, safeStart)
            controller.playWhenReady = playWhenReady
            controller.prepare()
            if (playWhenReady) controller.play() else controller.pause()
        }
        mediaController?.let(applyAction) ?: whenConnected(applyAction)
    }

    fun seekTo(position: Long) {
        // Optimistic update
        _currentPosition.value = position
        mediaController?.let { controller ->
            controller.seekTo(position)
            if (controller.isPlaying || controller.playWhenReady) {
                startProgressTracker()
            }
        }
        mediaController?.sendCustomCommand(
            SessionCommand("ACTION_SEEK", android.os.Bundle().apply { putLong("position", position) }),
            android.os.Bundle.EMPTY
        )
    }

    /**
     * Synchronously seeds the position flow without issuing an IPC seek command to ExoPlayer.
     * Used during crossfade handoff to avoid stale timestamp leaks.
     */
    fun updatePositionSilently(position: Long) {
        _currentPosition.value = position.coerceAtLeast(0L)
    }

    private fun MediaItem.asManualEntry(): MediaItem {
        val extras = Bundle(mediaMetadata.extras ?: Bundle.EMPTY).apply { putBoolean("isUserQueued", true) }
        return buildUpon().setMediaMetadata(mediaMetadata.buildUpon().setExtras(extras).build()).build()
            .withQueueEntryId()
    }

    fun addToQueue(mediaItem: androidx.media3.common.MediaItem) {
        mediaController?.let { controller ->
            val count = controller.mediaItemCount
            val currentIdx = controller.currentMediaItemIndex
            
            val taggedItem = mediaItem.asManualEntry()

            // Find insertion point: append after the last user-queued track (FIFO order)
            var targetIndex = if (currentIdx >= 0) currentIdx + 1 else count
            for (i in (currentIdx + 1) until count) {
                val item = controller.getMediaItemAt(i)
                val isUserQueued = item.mediaMetadata.extras?.getBoolean("isUserQueued") == true
                if (isUserQueued) {
                    targetIndex = i + 1
                } else {
                    break
                }
            }
            
            controller.addMediaItem(targetIndex.coerceAtMost(count), taggedItem)
        }
    }

    private fun resolveTimelineIndex(controller: MediaController, displayIndex: Int): Int? {
        val timeline = controller.currentTimeline
        if (timeline.isEmpty || displayIndex < 0) return null
        if (!controller.shuffleModeEnabled) {
            return displayIndex.takeIf { it < controller.mediaItemCount }
        }
        var idx = timeline.getFirstWindowIndex(true)
        var step = 0
        while (idx != androidx.media3.common.C.INDEX_UNSET && step < timeline.windowCount) {
            if (step == displayIndex) return idx
            idx = timeline.getNextWindowIndex(idx, androidx.media3.common.Player.REPEAT_MODE_OFF, true)
            step++
        }
        return null
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        mediaController?.let { controller ->
            val fromTimeline = resolveTimelineIndex(controller, fromIndex) ?: return@let
            val toTimeline = resolveTimelineIndex(controller, toIndex) ?: return@let
            val count = controller.mediaItemCount
            if (fromTimeline in 0 until count && toTimeline in 0 until count && fromTimeline != toTimeline) {
                controller.moveMediaItem(fromTimeline, toTimeline)
                updateQueue(controller)
                _playbackState.value = _playbackState.value.copy(currentIndex = getShuffledIndex(controller))
            }
        }
    }

    fun removeQueueItem(displayIndex: Int) {
        mediaController?.let { controller ->
            val timelineIdx = resolveTimelineIndex(controller, displayIndex) ?: return@let
            val count = controller.mediaItemCount
            if (timelineIdx in 0 until count && timelineIdx != controller.currentMediaItemIndex) {
                controller.removeMediaItem(timelineIdx)
                updateQueue(controller)
                _playbackState.value = _playbackState.value.copy(currentIndex = getShuffledIndex(controller))
            }
        }
    }

    fun addToQueueNext(mediaItem: androidx.media3.common.MediaItem) {
        mediaController?.let { controller ->
            val nextIndex = if (controller.mediaItemCount > 0) controller.currentMediaItemIndex + 1 else 0
            controller.addMediaItem(nextIndex, mediaItem.asManualEntry())
        }
    }

    fun removeFromQueue(trackId: String) {
        mediaController?.let { controller ->
            val count = controller.mediaItemCount
            for (i in (controller.currentMediaItemIndex + 1) until count) {
                if (controller.getMediaItemAt(i).mediaId == trackId) {
                    controller.removeMediaItem(i)
                    break
                }
            }
        }
    }

    fun skipToQueueItem(index: Int) {
        onManualUserTrackChange?.invoke()
        ensureServiceStarted()
        sendCancelCrossfade()
        _currentPosition.value = 0L
        mediaController?.let { controller ->
            val timelineIndex = resolveTimelineIndex(controller, index)
            if (timelineIndex != null && timelineIndex in 0 until controller.mediaItemCount) {
                val target = controller.getMediaItemAt(timelineIndex)
                val prevState = _playbackState.value
                val isTrackSwitch = !prevState.nowPlaying.mediaId.isNullOrBlank() &&
                    prevState.nowPlaying.mediaId != target.mediaId
                val dir = TrackTransitionDirection.forDirectSelection(isTrackSwitch, prevState.transitionDirection)
                clearPendingSkipDirections()
                _playbackState.value = prevState.copy(
                    currentMediaItem = target,
                    nowPlaying = NowPlayingState(target),
                    currentIndex = index,
                    isPlaying = true,
                    transitionDirection = dir,
                    transitionNonce = if (isTrackSwitch) ++transitionNonceCounter else prevState.transitionNonce
                )
                target.mediaMetadata.artworkUri?.toString()?.let { artUrl ->
                    prewarmArtwork(artUrl)
                }
                val title = target.mediaMetadata.title?.toString() ?: ""
                val artist = target.mediaMetadata.artist?.toString() ?: ""
                val currentArt = target.mediaMetadata.artworkUri?.toString() ?: ""
                if (target.mediaId.isNotBlank() && target.localConfiguration?.uri?.scheme == "youtube") {
                    val trackTarget = buildTrackTarget(target)
                    audioStreamRepository.cacheTarget(target.mediaId, trackTarget)
                    if (!audioStreamRepository.isBackgroundResolvePaused()) {
                        com.varun.obsidian.core.sources.QualityUpgrade.prewarmNext(target.mediaId, trackTarget)
                    }
                }
                if (currentArt.isNotBlank() && title.isNotBlank()) {
                    triggerStudio4kLookup(target.mediaId, title, artist, currentArt)
                }
                controller.volume = 1.0f
                controller.seekTo(timelineIndex, 0L)
                controller.prepare()
                controller.play()
            }
        }
    }

    private fun buildTrackTarget(item: MediaItem): com.varun.obsidian.core.sources.TrackMatcher.Target {
        val uri = item.localConfiguration?.uri
        val dur = uri?.getQueryParameter("d")?.toIntOrNull()
            ?: item.mediaMetadata.extras?.getInt("durationSeconds")?.takeIf { it > 0 }
            ?: (item.mediaMetadata.extras?.getLong("duration")?.div(1000))?.toInt()?.takeIf { it > 0 }
        return com.varun.obsidian.core.sources.TrackMatcher.Target(
            title = item.mediaMetadata.title?.toString().orEmpty(),
            artist = item.mediaMetadata.artist?.toString().orEmpty(),
            durationSec = dur,
            album = item.mediaMetadata.albumTitle?.toString()?.takeIf { it.isNotBlank() },
        )
    }

    fun skipToNext() {
        onManualUserTrackChange?.invoke()
        ensureServiceStarted()
        _currentPosition.value = 0L
        val controller = mediaController
        val nextItem = controller?.let { ctrl ->
            val nextIdx = ctrl.nextMediaItemIndex
            if (nextIdx != androidx.media3.common.C.INDEX_UNSET && nextIdx in 0 until ctrl.mediaItemCount) {
                ctrl.getMediaItemAt(nextIdx)
            } else null
        }
        nextItem?.mediaMetadata?.artworkUri?.toString()?.let { artUrl ->
            prewarmArtwork(artUrl)
            triggerStudio4kLookup(nextItem.mediaId, nextItem.mediaMetadata.title?.toString() ?: "", nextItem.mediaMetadata.artist?.toString() ?: "", artUrl)
        }
        val atPlaylistEnd = queueManager.currentContext()?.continuesAfterPlaylist == true &&
            controller?.hasNextMediaItem() == false
        if (atPlaylistEnd || userPreferencesManager.crossfadeEnabled || userPreferencesManager.automixEnabled) {
            recordPendingSkipDirection(1, nextItem?.mediaId)
            controller?.sendCustomCommand(
                SessionCommand("ACTION_CROSSFADE_SKIP_NEXT", android.os.Bundle.EMPTY),
                android.os.Bundle.EMPTY
            )
        } else {
            crossfadeCoordinator.reset()
            sendCancelCrossfade()
            controller?.let { ctrl ->
                ctrl.volume = 1.0f
                if (ctrl.hasNextMediaItem()) {
                    recordPendingSkipDirection(1, nextItem?.mediaId)
                    ctrl.seekToNextMediaItem()
                }
            }
        }
    }

    fun skipToPrevious() {
        onManualUserTrackChange?.invoke()
        ensureServiceStarted()
        val now = System.currentTimeMillis()
        val isRapidPrevious = (now - lastPreviousClickTime) < 1200L
        lastPreviousClickTime = now
        _currentPosition.value = 0L
        val controller = mediaController ?: return
        val xfade = crossfadeCoordinator.crossfadeState.value
        val isHandedOffMix = xfade.isCrossfading && xfade.progress >= 0.5f
        val shouldRestartOnly = !isHandedOffMix && !isRapidPrevious && controller.currentPosition > 3000L
        val prevItem = if (!shouldRestartOnly) {
            val prevIdx = controller.previousMediaItemIndex
            if (prevIdx != androidx.media3.common.C.INDEX_UNSET && prevIdx in 0 until controller.mediaItemCount) {
                controller.getMediaItemAt(prevIdx)
            } else null
        } else null
        prevItem?.mediaMetadata?.artworkUri?.toString()?.let { artUrl ->
            prewarmArtwork(artUrl)
            triggerStudio4kLookup(prevItem.mediaId, prevItem.mediaMetadata.title?.toString() ?: "", prevItem.mediaMetadata.artist?.toString() ?: "", artUrl)
        }
        recordPendingSkipDirection(if (shouldRestartOnly) 0 else -1, prevItem?.mediaId)
        controller.volume = 1.0f
        val args = Bundle().apply {
            putBoolean(EXTRA_RAPID_PREVIOUS, isRapidPrevious)
        }
        controller.sendCustomCommand(
            SessionCommand(ACTION_CROSSFADE_SKIP_PREVIOUS, Bundle.EMPTY),
            args
        )
    }

    /**
     * Sends ACTION_CANCEL_CROSSFADE to the service so [CrossfadeEngine] can
     * abort any in-flight fade and reset player volumes before the skip completes.
     */
    private fun sendCancelCrossfade() {
        mediaController?.sendCustomCommand(
            SessionCommand(ACTION_CANCEL_CROSSFADE, Bundle.EMPTY),
            Bundle.EMPTY
        )
    }

    fun startSleepTimer(durationMs: Long) {
        sleepTimerJob?.cancel()
        stopAtEndOfTrack = false
        val endTime = System.currentTimeMillis() + durationMs
        sleepTimerJob = scope.launch(Dispatchers.Main) {
            while (isActive) {
                val remaining = endTime - System.currentTimeMillis()
                if (remaining <= 0) {
                    mediaController?.pause()
                    _sleepTimerRemainingMs.value = 0L
                    _playbackState.value = _playbackState.value.copy(
                        sleepTimerActive = false,
                        sleepTimerEndOfTrack = false
                    )
                    break
                }
                _sleepTimerRemainingMs.value = remaining
                if (!_playbackState.value.sleepTimerActive || _playbackState.value.sleepTimerEndOfTrack) {
                    _playbackState.value = _playbackState.value.copy(
                        sleepTimerActive = true,
                        sleepTimerEndOfTrack = false
                    )
                }
                kotlinx.coroutines.delay(500)
            }
        }
    }

    fun startSleepTimerEndOfTrack() {
        sleepTimerJob?.cancel()
        stopAtEndOfTrack = true
        _sleepTimerRemainingMs.value = 0L
        _playbackState.value = _playbackState.value.copy(
            sleepTimerActive = true,
            sleepTimerEndOfTrack = true
        )
    }

    fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        stopAtEndOfTrack = false
        _sleepTimerRemainingMs.value = 0L
        _playbackState.value = _playbackState.value.copy(
            sleepTimerActive = false,
            sleepTimerEndOfTrack = false
        )
    }

    fun invalidateStreamCaches() {
        audioStreamRepository.invalidateAll()
    }

    fun reloadCurrentQuality() {
        // Quality change must invalidate cached stream URLs
        audioStreamRepository.invalidateAll()
        mediaController?.let { controller ->
            val currentItem = controller.currentMediaItem ?: return@let
            val mediaId = currentItem.mediaId
            val currentScheme = currentItem.localConfiguration?.uri?.scheme
            if (AudioStreamRepository.isLocalMediaId(mediaId) ||
                currentScheme.equals("content", ignoreCase = true) ||
                currentScheme.equals("file", ignoreCase = true)
            ) {
                return@let
            }
            val wasPlaying = controller.isPlaying || controller.playWhenReady

            val effectiveQuality = userPreferencesManager.effectiveAudioQuality
            val wantsLossless = effectiveQuality == com.varun.obsidian.core.settings.AudioQuality.LOSSLESS

            if (!wantsLossless) {
                com.varun.obsidian.core.sources.QualityUpgrade.unshelve(mediaId)
                com.varun.obsidian.core.sources.QualityUpgrade.clear(mediaId)
                audioStreamRepository.invalidateCache(mediaId)
            }

            val targetItem = if (!wantsLossless) {
                currentItem.buildUpon()
                    .setUri(android.net.Uri.parse("youtube://$mediaId?q=reload-${System.currentTimeMillis()}"))
                    .setMimeType(null)
                    .build()
            } else {
                val shelved = com.varun.obsidian.core.sources.QualityUpgrade.forcedStream(mediaId)
                if (shelved != null) {
                    val declaredMime = StreamContainer.manifestServing(mediaId) ?: StreamContainer.manifestMimeOf(shelved.url)
                    currentItem.buildUpon()
                        .setUri(android.net.Uri.parse(shelved.url))
                        .apply { if (declaredMime != null) setMimeType(declaredMime) }
                        .build()
                } else {
                    currentItem.buildUpon()
                        .setUri(android.net.Uri.parse("youtube://$mediaId?q=reload-${System.currentTimeMillis()}"))
                        .setMimeType(null)
                        .build()
                }
            }

            if (wasPlaying) {
                // Send ACTION_SWAP_VERSION to service for seamless dual-player crossfade
                val swapBundle = android.os.Bundle().apply {
                    putBundle(EXTRA_SWAP_MEDIA_ITEM, targetItem.toBundle())
                    putString("uri", targetItem.localConfiguration?.uri?.toString())
                    putString("mimeType", targetItem.localConfiguration?.mimeType)
                    putString("mediaId", mediaId)
                }
                val command = androidx.media3.session.SessionCommand(ACTION_SWAP_VERSION, android.os.Bundle.EMPTY)
                controller.sendCustomCommand(command, swapBundle)
                ObsidianLog.d("PlaybackController", "Requested seamless quality swap for $mediaId (wantsLossless=$wantsLossless)")
            } else {
                val pos = controller.currentPosition.coerceAtLeast(0L)
                val targetIndex = controller.currentMediaItemIndex
                controller.replaceMediaItem(targetIndex, targetItem)
                controller.seekTo(targetIndex, pos)
                controller.prepare()
            }
        }
    }

    fun manualUpgradeQuality() {
        mediaController?.sendCustomCommand(
            androidx.media3.session.SessionCommand(ACTION_MANUAL_QUALITY_UPGRADE, android.os.Bundle.EMPTY),
            android.os.Bundle.EMPTY
        )
    }

    fun revertToOriginalAudio() {
        mediaController?.sendCustomCommand(
            androidx.media3.session.SessionCommand(ACTION_REVERT_ORIGINAL_AUDIO, android.os.Bundle.EMPTY),
            android.os.Bundle.EMPTY
        )
    }

    fun release() {
        mediaController?.let(::recordPosition)
        restoreQueueJob?.cancel()
        resumeAfterRestore = false
        progressJob?.cancel()
        val pending = mediaControllerFuture
        mediaControllerFuture = null
        mediaController = null
        pending?.let { MediaController.releaseFuture(it) }
    }

    /** Player action. Never replace the playing item or seek back to the beginning. */
    fun shuffleUpcoming() {
        val controller = mediaController ?: return
        if (controller.currentMediaItemIndex !in 0 until controller.mediaItemCount) return
        val enabled = !queueManager.isShuffleEnabled()
        queueManager.setShuffleEnabled(enabled)
        userPreferencesManager.shuffleEnabled = enabled
        _playbackState.update { it.copy(shuffleModeEnabled = enabled, shuffleEnabled = enabled) }
        reorderPending(controller, enabled)
        scheduleQueueSave(controller)
    }

    private fun reorderPending(controller: MediaController, shuffle: Boolean) {
        val first = controller.currentMediaItemIndex + 1
        if (first <= 0 || first + 1 >= controller.mediaItemCount) return
        val pending = (first until controller.mediaItemCount).map(controller::getMediaItemAt)
        val ranks = queueManager.sourceItems.withIndex().associate { it.value.queueEntryId() to it.index }
        val ordered = QueueSession.pendingOrder(pending, ranks, shuffle, System.nanoTime()) { it.queueEntryId() }
        if (ordered.indices.any { ordered[it] !== pending[it] }) {
            if (crossfadeCoordinator.crossfadeState.value.isCrossfading) {
                sendCancelCrossfade()
            }
            controller.replaceMediaItems(first, controller.mediaItemCount, ordered)
            updateQueue(controller)
        }
    }

    fun toggleRepeatMode() {
        mediaController?.let { controller ->
            controller.repeatMode = when (controller.repeatMode) {
                androidx.media3.common.Player.REPEAT_MODE_OFF -> androidx.media3.common.Player.REPEAT_MODE_ALL
                androidx.media3.common.Player.REPEAT_MODE_ALL -> androidx.media3.common.Player.REPEAT_MODE_ONE
                else -> androidx.media3.common.Player.REPEAT_MODE_OFF
            }
        }
    }

    private fun resolveActiveTrackIdOnMain(): String? =
        mediaController?.currentMediaItem?.mediaId
            ?: _playbackState.value.currentMediaItem?.mediaId

    private fun isCanvasAllowedNow(): Boolean =
        SpotifyRepository.isAnimatedArtworkAllowedOnNetwork(
            showCanvas = userPreferencesManager.showCanvas,
            canvasOverCellular = userPreferencesManager.canvasOverCellular,
            meteredConnection = userPreferencesManager.meteredConnection,
        )

    private suspend fun fetchEffectiveCanvasUrl(
        title: String,
        artist: String,
        album: String,
    ): String? {
        if (!isCanvasAllowedNow()) return null
        return try {
            val fetched = spotifyRepository.getCanvasUrl(title, artist, album)
            if (!isCanvasAllowedNow()) return null
            SpotifyRepository.filterEffectiveCanvasUrl(
                fetched,
                userPreferencesManager.showCanvas,
                userPreferencesManager.prioritizeSpotifyCanvas,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ObsidianLog.w(TAG, "Canvas lookup failed cleanly", e)
            null
        }
    }

    companion object {
        const val TAG = "PlaybackController"
        @Volatile
        var instance: PlaybackController? = null
            internal set

        internal fun shouldApplyCanvasResult(
            showCanvas: Boolean,
            expectedTrackId: String?,
            activeTrackId: String?,
        ): Boolean {
            if (!showCanvas) return false
            if (expectedTrackId.isNullOrBlank() || activeTrackId.isNullOrBlank()) return false
            return expectedTrackId == activeTrackId
        }

        internal fun hasMediaItemMetadataChanged(
            nowPlaying: NowPlayingState,
            currentItem: MediaItem?,
            liveItem: MediaItem?,
        ): Boolean {
            if (liveItem == null || liveItem === currentItem) return false
            if (liveItem.mediaId != (currentItem?.mediaId ?: nowPlaying.mediaId)) return true
            val liveTitle = liveItem.mediaMetadata.title?.toString()
            val curTitle = currentItem?.mediaMetadata?.title?.toString() ?: nowPlaying.title
            if (liveTitle != curTitle) return true
            val liveArtist = liveItem.mediaMetadata.artist?.toString()
            val curArtist = currentItem?.mediaMetadata?.artist?.toString() ?: nowPlaying.artist
            if (liveArtist != curArtist) return true
            val liveArt = liveItem.mediaMetadata.artworkUri?.toString()
            val curArt = currentItem?.mediaMetadata?.artworkUri?.toString()
            if (curArt != null && liveArt != curArt) return true
            if (curArt == null && liveArt != null && liveArt != nowPlaying.artworkUri) return true
            return false
        }
    }
}

internal data class WidgetRenderKey(
    val mediaId: String?,
    val title: String?,
    val artist: String?,
    val artworkUri: String?,
    val isPlaying: Boolean
)

internal fun PlaybackState.toWidgetRenderKey(): WidgetRenderKey = WidgetRenderKey(
    mediaId = nowPlaying.mediaId,
    title = nowPlaying.title,
    artist = nowPlaying.artist,
    artworkUri = nowPlaying.artworkUri,
    isPlaying = isPlaying
)
