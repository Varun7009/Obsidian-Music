package com.varun.obsidian.core.social.listentogether

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.varun.obsidian.core.playback.CrossfadeEngine
import com.varun.obsidian.core.playback.PlaybackController
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

private const val TAG = "ListenTogetherBridge"

private data class RoomSnapshot(
    val track: RoomTrack?,
    val isPlaying: Boolean,
    val position: Long,
    val volume: Float?,
    val queueIds: List<String>,
    val serverTime: Long,
    val syncEventSeq: Long,
)

private data class LivePlayerSnapshot(
    val positionMs: Long,
    val isPlaying: Boolean,
    val isBuffering: Boolean,
    val playWhenReady: Boolean,
)

/**
 * Pure drift-correction decision helper (unit-tested).
 * Always preserves exact 1.00x playback speed (no audible tempo warping):
 * either stays locked or performs a clean cooldown-guarded snap seek.
 */
internal sealed interface DriftAction {
    data object Lock : DriftAction
    data class HardSeek(val targetPosMs: Long) : DriftAction
}

internal object SyncDriftController {
    const val SNAP_THRESHOLD_MS = 200L
    const val STARTUP_SNAP_THRESHOLD_MS = 100L
    const val HARD_SEEK_COOLDOWN_MS = 1_500L

    fun decide(
        expectedPosMs: Long,
        localPosMs: Long,
        isStartupSnap: Boolean,
        msSinceLastHardSeek: Long,
    ): DriftAction {
        val absDrift = abs(expectedPosMs - localPosMs)
        val threshold = if (isStartupSnap) STARTUP_SNAP_THRESHOLD_MS else SNAP_THRESHOLD_MS
        val cooldownMet = isStartupSnap || msSinceLastHardSeek >= HARD_SEEK_COOLDOWN_MS
        return if (absDrift >= threshold && cooldownMet) {
            DriftAction.HardSeek(expectedPosMs.coerceAtLeast(0L))
        } else {
            DriftAction.Lock
        }
    }
}

/**
 * Speaker-time-accurate Listen Together playback bridge:
 * - Playback speed is strictly locked to **1.00x** on both host and guests (never slows/speeds audio).
 * - Host sends `CHANGE_TRACK` immediately so guests pre-buffer in parallel, and sends `PLAY`
 *   ONLY once the host's own ExoPlayer is actively outputting audio (`isPlaying && !isBuffering`).
 * - Host monitors live player state every `150ms` while in a room (independent of UI visibility),
 *   immediately publishing pauses, seeks, post-buffering re-anchors, and gentle `5s` anchors.
 * - Guests snap precisely to `ServerClock.positionAt(...)` right after buffering completes and
 *   correct any drift `>= 200ms` with a single cooldown-guarded seek.
 * - Queue updates while the same track plays only replace upcoming items (zero audio teardown).
 */
class ListenTogetherPlaybackBridge(
    private val session: ListenTogetherSession,
    private val prefs: ListenTogetherPrefs,
    private val playbackController: PlaybackController,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    @Volatile
    private var started = false

    @Volatile
    private var applyingRemote = false

    @Volatile
    private var lastRemoteCommandAtMs = 0L

    @Volatile
    private var guestLocallyPaused = false

    @Volatile
    private var pendingPostBufferSnap = false

    @Volatile
    private var lastHardSeekAtMs = 0L

    private val _isDesyncedFromHost = MutableStateFlow(false)
    val isDesyncedFromHost: StateFlow<Boolean> = _isDesyncedFromHost.asStateFlow()

    private var lastPublishedTrackId: String? = null
    private var lastPublishedPlaying: Boolean? = null
    private var lastAppliedTrackId: String? = null
    private var lastAppliedQueueIds: List<String> = emptyList()
    private var lastRoomPlaying = false
    private var lastAppliedVolume: Float? = null

    fun start() {
        if (started) return
        started = true
        ObsidianLog.i(TAG, "Listen Together playback bridge started (1.0x speaker-time sync)")
        playbackController.onManualUserTrackChange = {
            val s = session.state.value
            if (s.inRoom && !s.isHost && !applyingRemote) {
                enterPersonalListeningMode("manual transport/track action")
            }
        }
        scope.launch { suppressCrossfadeAndNormalizeSpeed() }
        scope.launch { watchRoomForGuests() }
        scope.launch { watchGuestManualTrackChange() }
        scope.launch { resyncGuestOnResume() }
        scope.launch { maintainGuestPhaseLock() }
        scope.launch { snapAfterBufferComplete() }
        scope.launch { publishCurrentStateOnHostStart() }
        scope.launch { publishStateWhenSomeoneArrives() }
        scope.launch { publishQueueAsHost() }
        scope.launch { publishTrackChangesAsHost() }
        scope.launch { runHostLiveMonitor() }
        scope.launch { answerBufferBarrier() }
    }

    /**
     * Explicit user tap on Sync:
     * exits personal listening mode and replaces the guest's track, FULL queue, and live
     * timeline position to match the host exactly.
     */
    fun syncWithHostNow() {
        val s = session.state.value
        if (!s.inRoom || s.isHost) return
        _isDesyncedFromHost.value = false
        guestLocallyPaused = false
        pendingPostBufferSnap = s.isPlaying
        lastAppliedTrackId = null
        lastAppliedQueueIds = emptyList()
        session.requestSync()
        scope.launch {
            val cur = session.state.value
            val track = cur.currentTrack ?: return@launch
            if (!cur.inRoom || cur.isHost) return@launch
            applyingRemote = true
            lastRemoteCommandAtMs = SystemClock.elapsedRealtime()
            try {
                lastAppliedTrackId = track.id
                lastAppliedQueueIds = cur.queue.map { it.id }
                val startAt = if (cur.position <= 0L) 0L else session.positionAt(cur.position, cur.isPlaying)
                applyTrackAndQueue(
                    info = track,
                    startPositionMs = startAt,
                    playWhenReady = cur.isPlaying && !cur.waitingForHostToLoad,
                    forceFullReplace = true,
                )
            } finally {
                lastRemoteCommandAtMs = SystemClock.elapsedRealtime()
                applyingRemote = false
            }
        }
    }

    private suspend fun forceNormalSpeed() {
        withContext(Dispatchers.Main) {
            playbackController.setRemotePlaybackSpeed(1.0f)
        }
    }

    private suspend fun readLivePlayerSnapshot(): LivePlayerSnapshot =
        withContext(Dispatchers.Main) {
            LivePlayerSnapshot(
                positionMs = playbackController.currentRawPositionMs,
                isPlaying = playbackController.currentIsPlaying,
                isBuffering = playbackController.currentIsBuffering,
                playWhenReady = playbackController.currentPlayWhenReady,
            )
        }

    private suspend fun restoreNormalAudioOutput() {
        withContext(Dispatchers.Main) {
            playbackController.setRemotePlaybackSpeed(1.0f)
            playbackController.setRemoteVolume(1.0f)
        }
    }

    private suspend fun suppressCrossfadeAndNormalizeSpeed() {
        session.state
            .map { it.inRoom to it.isHost }
            .distinctUntilChanged()
            .collect { (inRoom, isHost) ->
                CrossfadeEngine.suppressedForListenTogether = inRoom
                // Always guarantee exact 1.00x speed and full player gain on room transitions/disconnect
                restoreNormalAudioOutput()
                if (!inRoom || isHost) {
                    guestLocallyPaused = false
                    pendingPostBufferSnap = false
                    _isDesyncedFromHost.value = false
                }
                if (!inRoom) {
                    lastRoomPlaying = false
                    lastAppliedTrackId = null
                    lastAppliedQueueIds = emptyList()
                    lastAppliedVolume = null
                    lastPublishedTrackId = null
                    lastPublishedPlaying = null
                } else if (!isHost) {
                    session.requestSync()
                }
            }
    }

    private fun enterPersonalListeningMode(reason: String) {
        guestLocallyPaused = false
        pendingPostBufferSnap = false
        if (!_isDesyncedFromHost.value) {
            _isDesyncedFromHost.value = true
            ObsidianLog.i(TAG, "GUEST entered personal listening mode ($reason); host sync paused until Sync")
        }
    }

    /**
     * Backup watcher for manual track changes triggered outside direct controller buttons
     * (e.g. notification skip, Bluetooth controls, queue auto-advance). Never drops events due to
     * remote grace windows when the playing mediaId genuinely differs from [lastAppliedTrackId].
     */
    private suspend fun watchGuestManualTrackChange() {
        playbackController.playbackState
            .map { it.currentMediaItem?.mediaId.orEmpty() }
            .distinctUntilChanged()
            .collect { localMediaId ->
                if (localMediaId.isBlank()) return@collect
                val s = session.state.value
                if (!s.inRoom || s.isHost || applyingRemote) return@collect
                val expectedId = lastAppliedTrackId ?: return@collect
                if (localMediaId != expectedId) {
                    // Never falsely trigger Sync when the guest naturally advances to the room's
                    // own next song or matches the host's active track.
                    val roomTrackId = s.currentTrack?.id
                    val prevIdx = lastAppliedQueueIds.indexOf(expectedId)
                    val nextInRoomQueue = if (prevIdx >= 0 && prevIdx + 1 < lastAppliedQueueIds.size) {
                        lastAppliedQueueIds[prevIdx + 1]
                    } else null
                    if (localMediaId == roomTrackId || localMediaId == nextInRoomQueue) {
                        lastAppliedTrackId = localMediaId
                        return@collect
                    }
                    enterPersonalListeningMode("$localMediaId != $expectedId")
                }
            }
    }

    private suspend fun resyncGuestOnResume() {
        playbackController.playbackState
            .map { it.isPlaying }
            .distinctUntilChanged()
            .collect { locallyPlaying ->
                val state = session.state.value
                if (!state.inRoom || state.isHost || _isDesyncedFromHost.value) return@collect
                val withinRemoteGrace = SystemClock.elapsedRealtime() - lastRemoteCommandAtMs < REMOTE_ECHO_GRACE_MS
                if (applyingRemote || withinRemoteGrace) return@collect

                if (!locallyPlaying) {
                    guestLocallyPaused = true
                } else if (guestLocallyPaused) {
                    guestLocallyPaused = false
                    pendingPostBufferSnap = true
                    session.requestSync()
                }
            }
    }

    // ─────────────────────────── Guest: follow host ───────────────────────────

    private suspend fun watchRoomForGuests() {
        session.state
            .map { s ->
                RoomSnapshot(
                    track = s.currentTrack,
                    isPlaying = s.isPlaying,
                    position = s.position,
                    volume = s.volume,
                    queueIds = s.queue.map { it.id },
                    serverTime = s.lastActionServerTime,
                    syncEventSeq = s.syncEventSeq,
                ) to (s.inRoom && !s.isHost)
            }
            .distinctUntilChanged()
            .collect { (snapshot, shouldFollow) ->
                if (!shouldFollow || _isDesyncedFromHost.value) return@collect
                val (track, isPlaying, position, volume, queueIds, serverTime, _) = snapshot
                val waitingForHost = prefs.waitForHostToLoad.value && session.state.value.waitingForHostToLoad
                applyingRemote = true
                lastRemoteCommandAtMs = SystemClock.elapsedRealtime()
                try {
                    forceNormalSpeed()
                    val actualTrackChanged = track != null && track.id.isNotBlank() && track.id != lastAppliedTrackId
                    val queueChanged = queueIds != lastAppliedQueueIds
                    // While host is loading a song, ALWAYS hold the joiner paused so a faster
                    // joiner connection never starts playing ahead of the host.
                    val playing = if (waitingForHost) false else isPlaying
                    lastRoomPlaying = playing

                    if (actualTrackChanged) {
                        lastAppliedTrackId = track.id
                        lastAppliedQueueIds = queueIds
                        guestLocallyPaused = false
                        pendingPostBufferSnap = playing
                        val startAt = if (position <= 0L) 0L else session.positionAt(position, playing)
                        lastHardSeekAtMs = SystemClock.elapsedRealtime()
                        ObsidianLog.i(
                            TAG,
                            "GUEST load track=${track.id} startAt=$startAt playing=$playing srvT=$serverTime",
                        )
                        applyTrackAndQueue(track, startPositionMs = startAt, playWhenReady = playing)
                    } else {
                if (queueChanged && track != null && track.id.isNotBlank()) {
                    lastAppliedQueueIds = queueIds
                    val canonical = canonicalQueueFromHost(track, session.state.value.queue)
                    val upcoming = canonical.drop(1).map { it.toMediaItem() }
                    withContext(Dispatchers.Main) {
                        playbackController.updateRemoteUpcomingQueue(upcoming)
                    }
                }
                        if (!playing) {
                            guestLocallyPaused = false
                            pendingPostBufferSnap = false
                        }
                        applyTransport(playing, position, forceSnap = !guestLocallyPaused)
                    }

                    if (volume != null && prefs.followHostVolume.value && volume != lastAppliedVolume) {
                        lastAppliedVolume = volume
                        withContext(Dispatchers.Main) {
                            playbackController.setRemoteVolume(volume.coerceIn(0f, 1f))
                        }
                    }
                } catch (e: Exception) {
                    ObsidianLog.w(TAG, "Failed to apply remote state: ${ObsidianLog.describe(e)}")
                } finally {
                    lastRemoteCommandAtMs = SystemClock.elapsedRealtime()
                    applyingRemote = false
                }
            }
    }

    private suspend fun applyTrackAndQueue(
        info: RoomTrack,
        startPositionMs: Long,
        playWhenReady: Boolean,
        forceFullReplace: Boolean = false,
    ) {
        val roomQueue = session.state.value.queue
        val ordered = canonicalQueueFromHost(info, roomQueue)
        val mediaItems = ordered.map { it.toMediaItem() }
        withContext(Dispatchers.Main) {
            playbackController.setRemotePlaybackSpeed(1.0f)
            if (forceFullReplace) {
                playbackController.applyRemoteQueue(
                    items = mediaItems,
                    startPositionMs = startPositionMs.coerceAtLeast(0L),
                    playWhenReady = playWhenReady,
                )
            } else {
                playbackController.playOrSeekRemoteTrack(
                    orderedQueue = mediaItems,
                    targetMediaId = info.id,
                    startPositionMs = startPositionMs.coerceAtLeast(0L),
                    playWhenReady = playWhenReady,
                )
            }
        }
    }

    private suspend fun applyTransport(
        isPlaying: Boolean,
        position: Long,
        forceSnap: Boolean,
    ) {
        val corrected = session.positionAt(position, isPlaying).coerceAtLeast(0L)
        withContext(Dispatchers.Main) {
            if (_isDesyncedFromHost.value) return@withContext
            val localId = playbackController.playbackState.value.currentMediaItem?.mediaId
            val expectedId = lastAppliedTrackId
            // Never seek a joiner's different personal song onto the host's timeline.
            if (!expectedId.isNullOrBlank() && !localId.isNullOrBlank() && localId != expectedId) {
                enterPersonalListeningMode("transport guard $localId != $expectedId")
                return@withContext
            }
            playbackController.setRemotePlaybackSpeed(1.0f)
            val localPos = playbackController.currentRawPositionMs
            val now = SystemClock.elapsedRealtime()
            val drift = abs(localPos - corrected)
            val threshold = if (isPlaying) SyncDriftController.SNAP_THRESHOLD_MS else PAUSED_SEEK_TOLERANCE_MS
            val needsSeek = forceSnap && drift >= threshold && now - lastHardSeekAtMs >= MIN_TRANSPORT_SEEK_GAP_MS
            if (needsSeek) {
                lastHardSeekAtMs = now
                ObsidianLog.i(TAG, "GUEST seek local=$localPos -> target=$corrected (drift=${corrected - localPos}ms) play=$isPlaying")
                playbackController.seekToRemote(corrected)
                if (isPlaying) pendingPostBufferSnap = true
            }
            val currentIntent = playbackController.currentPlayWhenReady
            if (isPlaying && !currentIntent) {
                guestLocallyPaused = false
                pendingPostBufferSnap = true
                playbackController.resumePlayback()
            } else if (!isPlaying && currentIntent) {
                playbackController.pausePlayback()
            }
        }
    }

    private suspend fun snapAfterBufferComplete() {
        session.state
            .map { it.waitingFor.isNotEmpty() }
            .distinctUntilChanged()
            .collect { isWaiting ->
                if (isWaiting) return@collect
                val s = session.state.value
                if (!s.inRoom || s.isHost || guestLocallyPaused || _isDesyncedFromHost.value ||
                    (prefs.waitForHostToLoad.value && s.waitingForHostToLoad) || s.currentTrack == null
                ) return@collect
                applyingRemote = true
                lastRemoteCommandAtMs = SystemClock.elapsedRealtime()
                try {
                    if (s.isPlaying) pendingPostBufferSnap = true
                    applyTransport(s.isPlaying, s.position, forceSnap = true)
                } finally {
                    lastRemoteCommandAtMs = SystemClock.elapsedRealtime()
                    applyingRemote = false
                }
            }
    }

    /**
     * Exact 1.00x guest phase-lock monitor: snaps immediately once buffering finishes
     * and corrects any drift >= 200ms with a clean cooldown-guarded seek.
     */
    private suspend fun maintainGuestPhaseLock() {
        while (true) {
            delay(PHASE_LOCK_POLL_MS)
            val s = session.state.value
            if (!s.inRoom || s.isHost || guestLocallyPaused || _isDesyncedFromHost.value) {
                continue
            }
            if (prefs.waitForHostToLoad.value && s.waitingForHostToLoad) {
                // Enforce paused hold even if guest's faster network finished buffering early.
                val liveIntent = withContext(Dispatchers.Main) { playbackController.currentPlayWhenReady }
                if (liveIntent) {
                    applyingRemote = true
                    lastRemoteCommandAtMs = SystemClock.elapsedRealtime()
                    try {
                        withContext(Dispatchers.Main) { playbackController.pausePlayback() }
                    } finally {
                        lastRemoteCommandAtMs = SystemClock.elapsedRealtime()
                        applyingRemote = false
                    }
                }
                continue
            }
            if (!s.isPlaying || s.waitingFor.isNotEmpty()) {
                continue
            }
            if (s.lastActionServerTime <= 0L || !session.isClockCalibrated()) {
                continue
            }
            val live = readLivePlayerSnapshot()
            if (!live.isPlaying || live.isBuffering) {
                if (live.isBuffering) {
                    pendingPostBufferSnap = true
                }
                continue
            }
            val localId = playbackController.playbackState.value.currentMediaItem?.mediaId
            val expectedId = lastAppliedTrackId
            if (_isDesyncedFromHost.value || (!expectedId.isNullOrBlank() && !localId.isNullOrBlank() && localId != expectedId)) {
                continue
            }

            val expectedPos = session.positionAt(s.position, isPlaying = true).coerceAtLeast(0L)
            val now = SystemClock.elapsedRealtime()
            val isStartup = pendingPostBufferSnap
            val decision = SyncDriftController.decide(
                expectedPosMs = expectedPos,
                localPosMs = live.positionMs,
                isStartupSnap = isStartup,
                msSinceLastHardSeek = now - lastHardSeekAtMs,
            )
            if (isStartup) {
                pendingPostBufferSnap = false
            }
            if (decision is DriftAction.HardSeek) {
                applyingRemote = true
                lastRemoteCommandAtMs = now
                lastHardSeekAtMs = now
                ObsidianLog.i(
                    TAG,
                    "GUEST drift snap startup=$isStartup local=${live.positionMs} -> target=${decision.targetPosMs} (drift=${decision.targetPosMs - live.positionMs}ms)",
                )
                try {
                    withContext(Dispatchers.Main) {
                        playbackController.setRemotePlaybackSpeed(1.0f)
                        playbackController.seekToRemote(decision.targetPosMs)
                    }
                } finally {
                    lastRemoteCommandAtMs = SystemClock.elapsedRealtime()
                    applyingRemote = false
                }
            }
        }
    }

    // ─────────────────────────── Host: publish state ───────────────────────────

    private suspend fun publishCurrentStateOnHostStart() {
        session.state
            .map { it.inRoom && it.isHost }
            .distinctUntilChanged()
            .collect { isHosting ->
                if (isHosting) publishSnapshot()
            }
    }

    private suspend fun publishStateWhenSomeoneArrives() {
        session.state
            .map { it.members.size }
            .distinctUntilChanged()
            .collect { count ->
                val s = session.state.value
                if (s.inRoom && s.isHost && count > 1) {
                    publishSnapshot()
                }
            }
    }

    private suspend fun publishQueueAsHost() {
        playbackController.playbackState
            .map { it.queueItems.map { item -> item.mediaId } }
            .distinctUntilChanged()
            .collect { ids ->
                val s = session.state.value
                if (!s.inRoom || !s.isHost || applyingRemote || ids.isEmpty()) return@collect
                val tracks = playbackController.playbackState.value.queueItems.mapNotNull { it.toTrackInfo() }
                if (tracks.isNotEmpty()) {
                    session.sendQueue(tracks, "")
                }
            }
    }

    private suspend fun publishSnapshot() {
        val pState = playbackController.playbackState.value
        val item = pState.currentMediaItem ?: return
        val info = item.toTrackInfo(pState.duration) ?: return
        lastPublishedTrackId = info.id
        val queue = pState.queueItems.mapNotNull { it.toTrackInfo() }
        val live = readLivePlayerSnapshot()
        // Only send PLAY when host audio is ACTUALLY rendering — never give guests a head start!
        val actuallyPlaying = live.isPlaying && !live.isBuffering
        lastPublishedPlaying = actuallyPlaying
        ObsidianLog.i(
            TAG,
            "HOST snapshot track=${info.id} pos=${live.positionMs} actuallyPlaying=$actuallyPlaying buffering=${live.isBuffering}",
        )
        session.sendPlaybackAction(
            action = PlaybackActions.CHANGE_TRACK,
            trackId = info.id,
            position = live.positionMs,
            trackInfo = info,
            queue = queue,
        )
        val waitMarker = if (!actuallyPlaying && live.playWhenReady && prefs.waitForHostToLoad.value) WAIT_FOR_HOST_MARKER else ""
        session.sendPlaybackAction(
            action = if (actuallyPlaying) PlaybackActions.PLAY else PlaybackActions.PAUSE,
            trackId = "",
            position = live.positionMs,
            trackInfo = null,
            queueTitle = waitMarker,
        )
    }

    private suspend fun publishTrackChangesAsHost() {
        playbackController.playbackState
            .map { it.currentMediaItem?.mediaId.orEmpty() }
            .distinctUntilChanged()
            .collect { mediaId ->
                if (mediaId.isBlank()) return@collect
                val s = session.state.value
                if (!s.inRoom || !s.isHost || applyingRemote) return@collect
                if (mediaId == lastPublishedTrackId) return@collect
                val pState = playbackController.playbackState.value
                val item = pState.currentMediaItem ?: return@collect
                val info = item.toTrackInfo(pState.duration) ?: return@collect
                lastPublishedTrackId = info.id
                // Mark as not yet playing; runHostLiveMonitor will emit PLAY the exact millisecond
                // host audio begins rendering (zero head start for joiners!).
                lastPublishedPlaying = false
                ObsidianLog.i(TAG, "HOST track change track=${info.id} (waiting for actual audio start)")
                val waitMarker = if (prefs.waitForHostToLoad.value) WAIT_FOR_HOST_MARKER else ""
                session.sendPlaybackAction(
                    action = PlaybackActions.CHANGE_TRACK,
                    trackId = info.id,
                    position = 0L,
                    trackInfo = info,
                    queue = pState.queueItems.mapNotNull { it.toTrackInfo() },
                    queueTitle = waitMarker,
                )
                // If host disabled "Wait for host to load", release joiners immediately.
                if (!prefs.waitForHostToLoad.value) {
                    lastPublishedPlaying = true
                    session.sendPlaybackAction(
                        action = PlaybackActions.PLAY,
                        trackId = "",
                        position = 0L,
                        trackInfo = null,
                    )
                }
            }
    }

    /**
     * Authoritative host monitor (runs every `150ms` ONLY while hosting a room, independent of
     * whether the full-screen player UI is open):
     * - Emits `PLAY` the exact moment host ExoPlayer begins real audio output (`isPlaying && !isBuffering`).
     * - Emits `PAUSE` promptly on user pause (never on transient buffering dips).
     * - Detects host seeks (`>= 700ms`), buffering stalls (`>= 350ms`), and sends gentle `5s` anchors
     *   so all joiners remain tightly locked to the host's true speaker position.
     */
    private suspend fun runHostLiveMonitor() {
        var lastPos = 0L
        var lastAt = 0L
        var lastAnchorSentAt = 0L
        var wasActuallyPlaying = false
        var wasBuffering = false

        while (true) {
            delay(HOST_MONITOR_POLL_MS)
            val s = session.state.value
            if (!s.inRoom || !s.isHost || applyingRemote) {
                lastPos = 0L
                lastAt = 0L
                wasActuallyPlaying = false
                wasBuffering = false
                continue
            }

            val live = readLivePlayerSnapshot()
            val now = SystemClock.elapsedRealtime()
            val actuallyPlaying = live.isPlaying && !live.isBuffering

            val waitForHost = prefs.waitForHostToLoad.value
            val isHostLoading = live.playWhenReady && (!live.isPlaying || live.isBuffering)

            // 1. Host started playing OR recovered from buffering -> send exact speaker-time PLAY anchor
            val transitionedToPlaying = actuallyPlaying && (!wasActuallyPlaying || wasBuffering)
            // 2. Host genuinely paused (playWhenReady flipped false) -> send immediate PAUSE
            val transitionedToPaused = !live.playWhenReady && (lastPublishedPlaying == true || wasActuallyPlaying)
            // 3. Host started buffering (when waitForHostToLoad is enabled) -> hold joiners paused
            val transitionedToHostLoading = waitForHost && isHostLoading && !wasBuffering && lastPublishedPlaying != false

            val prevPos = lastPos
            val prevAt = lastAt
            lastPos = live.positionMs
            lastAt = now
            wasActuallyPlaying = actuallyPlaying
            wasBuffering = live.isBuffering || (waitForHost && isHostLoading)

            if (transitionedToPaused) {
                lastPublishedPlaying = false
                lastAnchorSentAt = now
                ObsidianLog.i(TAG, "HOST PAUSE pos=${live.positionMs}")
                session.sendPlaybackAction(
                    action = PlaybackActions.PAUSE,
                    trackId = "",
                    position = live.positionMs,
                    trackInfo = null,
                )
                continue
            }

            if (transitionedToHostLoading) {
                lastPublishedPlaying = false
                lastAnchorSentAt = now
                ObsidianLog.i(TAG, "HOST buffering -> holding joiners (WAIT_FOR_HOST)")
                session.sendPlaybackAction(
                    action = PlaybackActions.PAUSE,
                    trackId = "",
                    position = live.positionMs,
                    trackInfo = null,
                    queueTitle = WAIT_FOR_HOST_MARKER,
                )
                continue
            }

            if (transitionedToPlaying) {
                lastPublishedPlaying = true
                lastAnchorSentAt = now
                ObsidianLog.i(TAG, "HOST PLAY anchor pos=${live.positionMs} srvNow=${session.serverNow()}")
                session.sendPlaybackAction(
                    action = PlaybackActions.PLAY,
                    trackId = "",
                    position = live.positionMs,
                    trackInfo = null,
                )
                continue
            }

            if (actuallyPlaying && prevAt > 0L) {
                val elapsed = now - prevAt
                val expected = prevPos + elapsed
                val jump = abs(live.positionMs - expected)
                val isSeek = jump >= SEEK_DETECT_MS
                val isStall = jump >= HOST_STALL_ANCHOR_MS && now - lastAnchorSentAt >= HOST_STALL_COOLDOWN_MS
                val isPeriodicAnchor = now - lastAnchorSentAt >= HOST_PERIODIC_ANCHOR_MS

                if (isSeek || isStall || isPeriodicAnchor) {
                    lastAnchorSentAt = now
                    lastPublishedPlaying = true
                    if (isSeek) {
                        ObsidianLog.i(TAG, "HOST SEEK pos=${live.positionMs} (jump=${live.positionMs - expected}ms)")
                        session.sendPlaybackAction(
                            action = PlaybackActions.SEEK,
                            trackId = "",
                            position = live.positionMs,
                            trackInfo = null,
                        )
                    } else {
                        ObsidianLog.i(TAG, "HOST re-anchor pos=${live.positionMs} stall=$isStall")
                        session.sendPlaybackAction(
                            action = PlaybackActions.PLAY,
                            trackId = "",
                            position = live.positionMs,
                            trackInfo = null,
                        )
                    }
                }
            }
        }
    }

    // ─────────────────────────── Buffer barrier ───────────────────────────

    private suspend fun answerBufferBarrier() {
        session.state
            .map { it.waitingFor to it.currentTrack?.id }
            .distinctUntilChanged()
            .collect { (waitingFor, trackId) ->
                val s = session.state.value
                if (trackId.isNullOrBlank() || !s.inRoom) return@collect
                if (s.selfUserId !in waitingFor) return@collect
                val ready = withTimeoutOrNull(BUFFER_READY_WAIT_MS) {
                    while (true) {
                        val bufferedEnough = withContext(Dispatchers.Main) {
                            playbackController.currentBufferedPercentage >= READY_BUFFER_PERCENT ||
                                playbackController.currentIsPlaying
                        }
                        if (bufferedEnough) break
                        delay(150L)
                    }
                } != null
                if (ready) {
                    session.reportBufferReady(trackId)
                }
            }
    }

    private fun RoomTrack.toMediaItem(): MediaItem {
        val uriBuilder = Uri.parse("youtube://$id").buildUpon()
        if (title.isNotBlank()) uriBuilder.appendQueryParameter("n", title)
        if (artist.isNotBlank()) uriBuilder.appendQueryParameter("a", artist)
        if (durationMs > 0L) uriBuilder.appendQueryParameter("d", (durationMs / 1000L).toString())
        val metadata = MediaMetadata.Builder()
            .setTitle(title.ifBlank { null })
            .setArtist(artist.ifBlank { null })
            .setAlbumTitle(album.ifBlank { null })
            .apply {
                if (thumbnail.isNotBlank()) {
                    setArtworkUri(Uri.parse(thumbnail))
                }
            }
            .build()
        return MediaItem.Builder()
            .setMediaId(id)
            .setUri(uriBuilder.build())
            .setMediaMetadata(metadata)
            .build()
    }

    private fun MediaItem.toTrackInfo(durationFallbackMs: Long = 0L): TrackInfo? {
        val id = mediaId.trim()
        if (id.isEmpty()) return null
        val meta = mediaMetadata
        return TrackInfo(
            id = id,
            title = meta.title?.toString().orEmpty(),
            artist = meta.artist?.toString().orEmpty(),
            album = meta.albumTitle?.toString().orEmpty(),
            duration = durationFallbackMs.coerceAtLeast(0L),
            thumbnail = meta.artworkUri?.toString().orEmpty(),
        )
    }

    companion object {
        private const val REMOTE_ECHO_GRACE_MS = 1_500L
        private const val PAUSED_SEEK_TOLERANCE_MS = 150L
        private const val MIN_TRANSPORT_SEEK_GAP_MS = 350L
        private const val PHASE_LOCK_POLL_MS = 500L
        private const val HOST_MONITOR_POLL_MS = 150L
        private const val SEEK_DETECT_MS = 700L
        private const val HOST_STALL_ANCHOR_MS = 350L
        private const val HOST_STALL_COOLDOWN_MS = 1_500L
        private const val HOST_PERIODIC_ANCHOR_MS = 5_000L
        private const val READY_BUFFER_PERCENT = 5
        private const val BUFFER_READY_WAIT_MS = 12_000L
    }
}
