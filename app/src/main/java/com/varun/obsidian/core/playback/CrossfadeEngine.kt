package com.varun.obsidian.core.playback

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import com.varun.obsidian.core.audio.TransitionFilterProcessor
import com.varun.obsidian.core.audio.TransitionFilters
import com.varun.obsidian.core.data.local.UserPreferencesManager
import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.sources.QualityUpgrade
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "CrossfadeEngine"

class CrossfadeEngine(
    private val userPreferencesManager: UserPreferencesManager,
    private val crossfadeCoordinator: CrossfadeCoordinator? = null,
    private val audioStreamRepository: AudioStreamRepository? = null,
    private val transitionFilters: TransitionFilters? = null,
    private val trackAnalyzer: TrackAnalyzer? = null,
    private val onRoleSwapped: ((newActive: ExoPlayer, oldActive: ExoPlayer) -> Unit)? = null,
    private val standbyProvider: (() -> ExoPlayer)? = null,
    private val onReplayManifest: ((player: Player, item: MediaItem, uri: android.net.Uri?, positionMs: Long, required: ManifestTypeRequired?) -> Boolean)? = null,
    private val onSessionPlayerSwitch: ((Player) -> Unit)? = null,
    private val onCacheOriginMismatch: ((player: Player, item: MediaItem, uri: android.net.Uri?, mismatch: CacheOriginMismatchReopen) -> Boolean)? = null,
    private val audioOutputSnapshotProvider: ((ExoPlayer) -> StandbyAudioOutputSnapshot?)? = null,
) {
    private class Render(
        val style: TransitionStyle = TransitionStyle.EQUAL_POWER,
        val bassSwap: Boolean = false,
        bassSwapFraction: Double = 0.7,
        val filterSweep: Double = 0.0,
        val filterVariant: FilterTransitionVariant = FilterTransitionVariant.SWEEP,
        val vocalOverlap: Double = 0.0,
        val advanced: Boolean = false,
        beats: Double = 0.0,
        lockPhase: Boolean = false,
        val echoSeconds: Double = 0.0,
    ) {
        private val grid = if (advanced && beats >= 2.0) beats else 0.0
        val clash = vocalOverlap.coerceIn(0.0, 1.0)
        val echo = grid > 0 && echoSeconds > 0.0
        val echoSecondsF = echoSeconds.toFloat()
        val echoTailMs = (echoTailSeconds(echoSeconds) * 1000).toFloat()
        val phaseLock = advanced && lockPhase
        val swapAt = onBeat(bassSwapFraction.coerceIn(0.05, 0.95))
        val swapWidth = if (grid > 0) SWAP_BEATS / grid else 2 * BASS_SWAP_WIDTH
        val swapFrom = if (grid > 0) swapAt - swapWidth else swapAt - BASS_SWAP_WIDTH
        val entryOpenBy = onBar(
            when (filterVariant) {
                FilterTransitionVariant.SWEEP -> ENTRY_OPEN_BY
                FilterTransitionVariant.BASS_HANDOFF -> 0.38
                FilterTransitionVariant.ECHO_RIDE -> 0.52
            },
        )
        val vocalEntryOpenBy = onBar(entryOpenBy + (VOCAL_SAFE_ENTRY_OPEN_BY - entryOpenBy) * clash)
        val blendEntryOpenBy = onBar(BLEND_ENTRY_OPEN_BY + (BLEND_ENTRY_CLASH_OPEN_BY - BLEND_ENTRY_OPEN_BY) * clash)
        val blendExitFrom = onBar(BLEND_EXIT_FROM + (BLEND_EXIT_CLASH_FROM - BLEND_EXIT_FROM) * clash)
        val filterSwapAt = onBar(
            when (filterVariant) {
                FilterTransitionVariant.SWEEP -> FILTER_BASS_SWAP_AT
                FilterTransitionVariant.BASS_HANDOFF -> 0.43
                FilterTransitionVariant.ECHO_RIDE -> 0.58
            },
        )
        val filterSwapAtF = filterSwapAt.toFloat()
        val echoAt = onBar(FILTER_ECHO_AT)
        val echoFrom = if (grid > 0) echoAt - 1.0 / grid else echoAt
        val echoKill = if (grid > 0) ECHO_KILL_BEATS / grid else 0.0
        val holdFaders = (1.0 - clash).toFloat()
        val swapAtF = swapAt.toFloat()
        val handoffAt = when {
            !advanced -> HANDOFF_AT
            style == TransitionStyle.DJ_BLEND && bassSwap -> swapAtF
            style == TransitionStyle.DJ_FILTER && filterVariant == FilterTransitionVariant.BASS_HANDOFF -> filterSwapAtF
            else -> HANDOFF_AT
        }

        private fun onBeat(fraction: Double): Double =
            if (grid > 0) (round(fraction * grid) / grid).coerceIn(1.0 / grid, 1.0 - 1.0 / grid) else fraction

        private fun onBar(fraction: Double): Double =
            if (grid >= 8.0) {
                (round(fraction * grid / 4.0) * 4.0 / grid).coerceIn(4.0 / grid, 1.0 - 4.0 / grid)
            } else {
                onBeat(fraction)
            }
    }
    private var initialPlayerA: ExoPlayer? = null
    private var activePlayer: ExoPlayer? = null
    private var standbyPlayer: ExoPlayer? = null
    private var mediaSession: MediaSession? = null

    val activePlayerInstance: ExoPlayer? get() = activePlayer
    val standbyPlayerInstance: ExoPlayer? get() = standbyPlayer

    val automixPlanner = AutomixPlanner()
    val isTransitionEnabled: Boolean
        get() = !suppressedForListenTogether && (userPreferencesManager.automixEnabled || userPreferencesManager.crossfadeEnabled)
    private val dynamicMix: Boolean
        get() = userPreferencesManager.automixEnabled && userPreferencesManager.automixAnalysisEnabled
    private val timedFadeSeconds: Int
        get() = if (userPreferencesManager.automixEnabled) userPreferencesManager.automixTransitionTime.coerceIn(5, 30)
                else userPreferencesManager.crossfadeDuration.coerceIn(1, 12)

    private data class Cue(
        val outgoing: String?, val incoming: String, val duration: Long,
        val dynamic: Boolean, val seconds: Int, val plan: AutomixPlan,
        val analyzed: Boolean = false,
    )
    private var cue: Cue? = null
    private var cueAnalysisJob: Job? = null
    private var cueAnalysisKey: String? = null
    private var nextCheckMs = 250L

    private fun itemDurationMsOf(item: MediaItem): Long =
        item.mediaMetadata.extras?.getLong("duration")?.takeIf { it > 0L }
            ?: (item.localConfiguration?.uri?.getQueryParameter("d")?.toLongOrNull()?.times(1000L))
            ?: 0L

    private fun transitionWindowFor(plan: AutomixPlan, duration: Long): ClosedFloatingPointRange<Float>? =
        if (!plan.blocked && duration > 0L && plan.transitionEndMs > plan.transitionStartMs) {
            (plan.transitionStartMs.toFloat() / duration)..(plan.transitionEndMs.toFloat() / duration)
        } else null

    private fun ensureCueAnalyzed(
        active: ExoPlayer,
        nextIndex: Int,
        currentId: String?,
        nextMediaId: String,
        duration: Long,
        position: Long,
        seconds: Int,
    ) {
        val analyzer = trackAnalyzer ?: return
        if (currentId.isNullOrBlank() || duration <= 0L || nextIndex !in 0 until active.mediaItemCount) return
        val existing = cue
        if (existing != null && existing.analyzed && existing.dynamic &&
            existing.outgoing == currentId && existing.incoming == nextMediaId &&
            existing.duration == duration && existing.seconds == seconds
        ) return
        val key = "$currentId|$nextMediaId|$duration|$seconds"
        if (cueAnalysisKey == key && cueAnalysisJob?.isActive == true) return
        cueAnalysisJob?.cancel()
        cueAnalysisKey = key
        val nextDurationMs = itemDurationMsOf(active.getMediaItemAt(nextIndex))
        cueAnalysisJob = scope.launch {
            val analyzedPlan = withContext(automixPlanner.analysisDispatcher) {
                val curAnalysis = analyzer.analysisFor(currentId, duration)
                val nxtAnalysis = analyzer.analysisFor(nextMediaId, nextDurationMs)
                automixPlanner.planTransition(
                    durationMs = duration,
                    positionMs = position,
                    currentTrackId = currentId,
                    nextTrackId = nextMediaId,
                    analysisEnabled = true,
                    customTransitionSec = seconds,
                    currentAnalysis = curAnalysis,
                    nextAnalysis = nxtAnalysis,
                )
            }
            if (active !== activePlayer || !dynamicMix || isCrossfading || isHotSwapping) return@launch
            if (active.currentMediaItem?.mediaId != currentId) return@launch
            if (active.duration != duration || timedFadeSeconds != seconds) return@launch
            val timeline = active.currentTimeline
            val curNextIndex = if (!timeline.isEmpty) {
                timeline.getNextWindowIndex(active.currentMediaItemIndex, active.repeatMode, active.shuffleModeEnabled)
            } else {
                androidx.media3.common.C.INDEX_UNSET
            }
            if (curNextIndex == androidx.media3.common.C.INDEX_UNSET || active.getMediaItemAt(curNextIndex).mediaId != nextMediaId) return@launch
            val currentCue = cue
            if (currentCue != null && currentCue.analyzed && currentCue.outgoing == currentId &&
                currentCue.incoming == nextMediaId && currentCue.duration == duration &&
                active.currentPosition >= currentCue.plan.transitionStartMs
            ) return@launch
            val updated = Cue(currentId, nextMediaId, duration, true, seconds, analyzedPlan, analyzed = true)
            cue = updated
            crossfadeCoordinator?.setTransitionWindow(transitionWindowFor(analyzedPlan, duration))
        }
    }

    val isCrossfadingState: Boolean
        get() = isCrossfading

    fun transitionLeadReserveMs(): Long = effectiveHotSwapReserveMs(
        isTransitionEnabled = isTransitionEnabled,
        isAutomix = userPreferencesManager.automixEnabled,
        crossfadeDurationSec = userPreferencesManager.crossfadeDuration,
        automixTransitionSec = userPreferencesManager.automixTransitionTime,
        automixAnalysisEnabled = userPreferencesManager.automixAnalysisEnabled,
    )

    val isTransitionOrHoldActive: Boolean
        get() = isCrossfading || (activePlayer?.pauseAtEndOfMediaItems == true && standbyHoldStartedAtMs > 0L)

    @Volatile private var isCrossfading = false
    @Volatile private var isHandedOff = false
    @Volatile private var currentProgress = 0f
    @Volatile private var isHotSwapping = false
    @Volatile private var hotSwapStandbyFailed = false
    @Volatile private var isManualSkip = false
    @Volatile private var standbyPrepared = false
    private val isTransitionStarting = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var preparingMediaId: String? = null
    @Volatile private var standbyMediaId: String? = null
    // Updated by player callbacks and role changes; loader threads must not query ExoPlayer.
    @Volatile private var activeResolveMediaId: String? = null
    private var standbyPreparedCueMs: Long = 0L
    private var standbyHoldStartedAtMs: Long = 0L
    @Volatile private var standbyPrepareBaseline: StandbyAudioOutputSnapshot? = null
    @Volatile private var pausedAtEndBySentinel = false
    private var failedStandbyRetryId: String? = null
    private var failedStandbyRetryCount: Int = 0
    private var failedStandbyFallbackToYouTubeId: String? = null
    private var failedStandbyExhaustedId: String? = null
    private var currentExpectedNextIndex: Int = -1
    /** The mediaId the running fade believes it is fading IN — completion must match or abort. */
    @Volatile private var currentExpectedIncomingId: String? = null
    private var activePlan: AutomixPlan? = null
    private var currentRender = Render()
    private var aimIncoming = true
    private var aimOutgoing = true
    private val beatScratch = DoubleArray(2)
    private var lastPublishedBlend: MixBlend? = null
    private var outgoingAnalysis = TrackAnalysis()
    private var incomingAnalysis = TrackAnalysis()
    private var nudgeUntil = 0L
    private var lockQuietUntil = 0L
    private var lockCount = 0
    private val lockErrors = DoubleArray(LOCK_SAMPLES)

    // Ignore Media3 source updates. A playlist edit invalidates a prepared second timeline.
    private var queueRevision = 0L

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var positionTickerJob: Job? = null
    private var crossfadeJob: Job? = null
    private var prepareStandbyJob: Job? = null
    private var skipPrepareJob: Job? = null
    private var pendingManualSkipTargetIndex: Int = -1
    private var cleanupStandbyJob: Job? = null

    private val activePlayerListener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (isCrossfading) {
                // Ignore end-of-media-item pauses from outgoing player reaching track end during blend
                pausedAtEndBySentinel = !playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
                if (pausedAtEndBySentinel) return
                standbyPlayer?.playWhenReady = playWhenReady
                Log.d(TAG, "Crossfade sync onPlayWhenReadyChanged: playWhenReady=$playWhenReady (reason=$reason)")
            } else if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                pausedAtEndBySentinel = true
                if (isTransitionEnabled) {
                    checkPlaybackPosition()
                }
            } else if (playWhenReady) {
                pausedAtEndBySentinel = false
                if (isTransitionEnabled) startPositionTicker()
            } else {
                pausedAtEndBySentinel = false
                if (!isHotSwapping) {
                    stopAndClearStandby()
                }
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY && isTransitionEnabled && !isCrossfading) {
                startPositionTicker()
            } else if (playbackState == Player.STATE_IDLE) {
                cue = null
                crossfadeCoordinator?.setTransitionWindow(null)
                pausedAtEndBySentinel = false
                if (isCrossfading) {
                    Log.d(TAG, "Active player stopped (STATE_IDLE) during crossfade -> completing forward")
                    completeCrossfadeImmediately()
                }
            } else if (playbackState == Player.STATE_ENDED && !isCrossfading && isTransitionEnabled) {
                pausedAtEndBySentinel = true
                checkPlaybackPosition()
            }
        }

        // A seek that does NOT route through crossfadeEngine.onSeek() (e.g. seekToNextMediaItem,
        // seekTo(index) from the queue UI) lands here.
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            if (!isCrossfading) {
                pausedAtEndBySentinel = false
                if (reason == Player.DISCONTINUITY_REASON_SEEK && isTransitionEnabled) startPositionTicker()
            }
            if (isCrossfading && reason == Player.DISCONTINUITY_REASON_SEEK) {
                Log.d(TAG, "External seek during crossfade -> completing forward")
                completeCrossfadeImmediately()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            activeResolveMediaId = mediaItem?.mediaId
            if (!isCrossfading) {
                pausedAtEndBySentinel = false
                cue = null
                crossfadeCoordinator?.setTransitionWindow(null)
                scheduleStandbyPrepareIfEnabled()
            }
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                queueRevision++
                // The standby carries a complete copy of the old order, even when
                // the very next song did not change. Never swap that stale tail in.
                if (isHotSwapping) return
                if (isCrossfading && !isHandedOff) abortCrossfadeInPlace()
                if (!isCrossfading) {
                    skipPrepareJob?.cancel()
                    skipPrepareJob = null
                    stopAndClearStandby()
                }
            }
            if (!isCrossfading) scheduleStandbyPrepareIfEnabled()
        }
    }

    private fun clearStandbyErrorState() {
        failedStandbyRetryId = null
        failedStandbyRetryCount = 0
        failedStandbyFallbackToYouTubeId = null
        failedStandbyExhaustedId = null
    }

    private fun rejectUnsupportedStandby(
        failedId: String?,
        reason: String,
        tracks: List<AudioTrackSummary>,
        fallbackEligible: Boolean = true,
    ) {
        val standby = standbyPlayer
        val failedUri = standby?.currentMediaItem?.localConfiguration?.uri?.toString().orEmpty()
        val lastServedUrl = failedId?.takeIf { it.isNotBlank() }?.let(StreamContainer::lastServedUrl)
        val servedUrl = lastServedUrl ?: failedUri
        Log.w(
            TAG,
            "Rejecting standby for $failedId (reason=$reason tracks=${formatAudioTrackSummaries(tracks)}); " +
                "preventing transition into silent deck"
        )
        preparingMediaId = null
        standbyPrepared = false
        standbyPrepareBaseline = null
        standby?.let { p ->
            p.volume = 0f
            p.stop()
            p.clearMediaItems()
        }

        val canFallbackToOriginal = fallbackEligible &&
            !failedId.isNullOrBlank() &&
            failedStandbyFallbackToYouTubeId != failedId &&
            !PlaybackFallback.shouldSkipFallback(failedId, servedUrl)

        if (canFallbackToOriginal) {
            val id = failedId!!
            val priorCount = if (failedStandbyRetryId == id) failedStandbyRetryCount else 0
            com.varun.obsidian.core.sources.SourceResolver.rejectCandidateStream(
                mediaId = id,
                streamUrl = lastServedUrl,
                reason = reason,
            )
            audioStreamRepository?.markStreamFailed(
                videoId = id,
                failedUrl = lastServedUrl,
                demoteCodec = true,
            )
            if (lastServedUrl != null) {
                QualityUpgrade.clearUnappliedUpgrade(id, lastServedUrl)
            }
            QualityUpgrade.clear(id)
            QualityUpgrade.refuseUpgrades(id)
            QualityUpgrade.recordAuditionCooldown(id, STANDBY_UNSUPPORTED_COOLDOWN_MS)
            StreamContainer.clear(id)
            failedStandbyFallbackToYouTubeId = id
            failedStandbyRetryId = id
            failedStandbyRetryCount = priorCount + 1
            standbyMediaId = null
            if (isTransitionEnabled && !isCrossfading && !isHotSwapping) {
                Log.i(TAG, "Re-preparing standby for $id using Original Audio fallback")
                scheduleStandbyPrepare()
            }
            return
        }

        if (!failedId.isNullOrBlank()) {
            failedStandbyExhaustedId = failedId
        }
        standbyMediaId = null
        val active = activePlayer
        if (!isCrossfading && active != null && active.pauseAtEndOfMediaItems) {
            active.pauseAtEndOfMediaItems = false
            standbyHoldStartedAtMs = 0L
            if (pausedAtEndBySentinel ||
                (active.playWhenReady && active.playbackState == Player.STATE_ENDED)
            ) {
                advancePastCurrentTrack()
            }
        }
    }

    private val standbyPlayerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                if (isHotSwapping) return
                val standby = standbyPlayer
                if (standby != null) {
                    val tracks = extractAudioTrackSummaries(standby)
                    if (!hasSelectedSupportedAudioTrack(tracks)) {
                        rejectUnsupportedStandby(
                            failedId = standbyMediaId ?: standby.currentMediaItem?.mediaId,
                            reason = "no_supported_audio_track_on_ready",
                            tracks = tracks,
                        )
                        return
                    }
                }
                preparingMediaId = null
                standbyPrepared = true
                standbyHoldStartedAtMs = 0L
                clearStandbyErrorState()
                if (!isCrossfading && isTransitionEnabled) {
                    checkPlaybackPosition()
                }
            }
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            val failedId = standbyMediaId
            val failedStandbyItem = standbyPlayer?.currentMediaItem
            val failedUri = failedStandbyItem?.localConfiguration?.uri
            val failedUriString = failedUri?.toString().orEmpty()
            val lastServedUrl = failedId?.takeIf { it.isNotBlank() }?.let(StreamContainer::lastServedUrl)
            val httpStatus = httpResponseCodeOf(error)
            if (httpStatus == 401 &&
                com.varun.obsidian.core.sources.monochrome.MonochromeSource.isMonochromeHostUrl(lastServedUrl ?: failedUriString)
            ) {
                val failedToken = com.varun.obsidian.core.sources.monochrome.MonochromeSource
                    .extractSessionTokenFromUrl(lastServedUrl ?: failedUriString)
                com.varun.obsidian.core.sources.monochrome.MonochromeSource.invalidateSessionIfCurrent(
                    prefs = com.varun.obsidian.core.sources.SourceResolver.preferencesManager,
                    failedToken = failedToken,
                    reason = "crossfade_http_401",
                )
            }
            val manifestRequest = findCausalException<ManifestTypeRequired>(error)
            if (!isHotSwapping &&
                (manifestRequest != null || error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED) &&
                standbyPlayer != null &&
                failedStandbyItem != null &&
                onReplayManifest?.invoke(standbyPlayer!!, failedStandbyItem, failedUri, 0L, manifestRequest) == true
            ) {
                Log.d(TAG, "Switching standby to the manifest source for $failedId")
                return
            }
            val originMismatch = findCausalException<CacheOriginMismatchReopen>(error)
            if (!isHotSwapping &&
                originMismatch != null &&
                standbyPlayer != null &&
                failedStandbyItem != null &&
                onCacheOriginMismatch?.invoke(standbyPlayer!!, failedStandbyItem, failedUri, originMismatch) == true
            ) {
                Log.d(TAG, "Reopening standby $failedId into isolated cache bucket")
                return
            }
            if (isHotSwapping) {
                hotSwapStandbyFailed = true
                Log.w(TAG, "Standby hot-swap audition error for $failedId: ${error.message}")
                standbyPrepared = false
                standbyPlayer?.let { p ->
                    p.stop()
                    p.clearMediaItems()
                }
                return
            }
            Log.w(TAG, "Standby player error for $failedId: ${error.message}")
            standbyPrepared = false
            standbyPlayer?.let { p ->
                p.stop()
                p.clearMediaItems()
            }
            val servedUrl = lastServedUrl ?: failedUriString
            val servedIsNativeYouTube = servedUrl.contains("googlevideo.com", ignoreCase = true)
            val isAlternativeOrUpgraded = !failedId.isNullOrBlank() &&
                !servedIsNativeYouTube &&
                !PlaybackFallback.shouldSkipFallback(failedId, failedUriString) && (
                    PlaybackFallback.isAlternative(servedUrl, failedId) ||
                        StreamContainer.isAlternative(failedId, servedUrl) ||
                        failedUriString.contains("q=hifi") ||
                        com.varun.obsidian.core.sources.NerdStats.isLosslessFileUri(servedUrl) ||
                        QualityUpgrade.forcedStream(failedId) != null
                    )
            val priorCount = if (!failedId.isNullOrBlank() && failedStandbyRetryId == failedId) {
                failedStandbyRetryCount
            } else {
                0
            }
            val isNonRetryableStreamError = httpStatus == 429 || generateSequence<Throwable>(error) { it.cause }
                .take(12)
                .any { it is AudioStreamRepository.NonRetryableStreamException }
            val policy = resolveStandbyErrorPolicy(
                failedId = failedId,
                priorRetryCount = priorCount,
                isCrossfading = isCrossfading,
                isTransitionEnabled = isTransitionEnabled,
                isAlternativeOrUpgraded = isAlternativeOrUpgraded,
                isNonRetryableStreamError = isNonRetryableStreamError,
            )
            if (policy.shouldMarkStreamFailed && !failedId.isNullOrBlank()) {
                val isHttpReject = httpStatus == 401 || httpStatus == 403 || httpStatus == 404 || httpStatus == 410
                val isContainerOrDecoderError =
                    error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                        error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                        error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED ||
                        error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
                if (isHttpReject) {
                    audioStreamRepository?.onStreamHttpRefused(
                        url = lastServedUrl ?: failedUriString,
                        statusCode = httpStatus!!,
                        videoIdHint = failedId,
                    )
                    StreamContainer.clear(failedId)
                } else if (isContainerOrDecoderError) {
                    audioStreamRepository?.markStreamFailed(
                        videoId = failedId,
                        failedUrl = lastServedUrl,
                        demoteCodec = true,
                    )
                    StreamContainer.clear(failedId)
                }
                if (policy.shouldFallbackToYouTube) {
                    QualityUpgrade.clear(failedId)
                    failedStandbyFallbackToYouTubeId = failedId
                }
            }
            if (policy.shouldRetry && !failedId.isNullOrBlank()) {
                failedStandbyRetryId = failedId
                failedStandbyRetryCount = priorCount + 1
                standbyMediaId = null
                scheduleStandbyPrepare()
            } else {
                if (policy.isExhausted && !failedId.isNullOrBlank()) {
                    failedStandbyExhaustedId = failedId
                }
                standbyMediaId = null
                // If active player was held at track end waiting for errored standby, advance cleanly instead of hanging silent
                val active = activePlayer
                if (!isCrossfading && active != null && active.pauseAtEndOfMediaItems) {
                    active.pauseAtEndOfMediaItems = false
                    standbyHoldStartedAtMs = 0L
                    if (pausedAtEndBySentinel ||
                        (active.playWhenReady && active.playbackState == Player.STATE_ENDED)
                    ) {
                        advancePastCurrentTrack()
                    }
                }
            }
        }
    }

    fun attach(active: ExoPlayer, standby: ExoPlayer?, session: MediaSession) {
        if (activePlayer != null || standbyPlayer != null) detachPlayers()
        initialPlayerA = active
        activePlayer = active
        activeResolveMediaId = active.currentMediaItem?.mediaId
        standbyPlayer = standby
        mediaSession = session

        active.addListener(activePlayerListener)
        standby?.addListener(standbyPlayerListener)

        startPositionTicker()
    }

    private fun obtainOrCreateStandby(): ExoPlayer? {
        standbyPlayer?.let { return it }
        val created = standbyProvider?.invoke() ?: return null
        standbyPlayer = created
        created.removeListener(standbyPlayerListener)
        created.addListener(standbyPlayerListener)
        return created
    }

    private fun detachPlayers() {
        queueRevision++
        positionTickerJob?.cancel()
        prepareStandbyJob?.cancel()
        prepareStandbyJob = null
        // Listener roles switch before the engine fields at midpoint.
        for (player in listOfNotNull(activePlayer, standbyPlayer)) {
            player.removeListener(activePlayerListener)
            player.removeListener(standbyPlayerListener)
        }
        cueAnalysisJob?.cancel()
        cueAnalysisJob = null
        cueAnalysisKey = null
        abortCrossfadeInPlace()
        cue = null
    }

    fun release() {
        detachPlayers()
        scope.cancel()
        automixPlanner.release()
        transitionFilters?.open()
        transitionFilters?.parkEchoes()
        transitionFilters?.setHeadroomTrim(1.0f)
        initialPlayerA = null
        activePlayer = null
        activeResolveMediaId = null
        standbyPlayer = null
        mediaSession = null
    }

    fun onQueueChanged() {
        if (isCrossfading) return
        scheduleStandbyPrepare()
    }

    fun pauseForAudioFocusLoss() {
        val wasActive = activePlayer
        val wasStandby = standbyPlayer
        if (isCrossfading) {
            cancelCrossfade()
        }
        wasActive?.playWhenReady = false
        wasStandby?.playWhenReady = false
        if (!isHotSwapping) {
            stopAndClearStandby()
        }
    }

    fun onSeek(positionMs: Long) {
        skipPrepareJob?.cancel()
        skipPrepareJob = null
        // The player discontinuity already handled any interrupted transition.
        if (isCrossfading || !isTransitionEnabled) return
        val active = activePlayer ?: return
        val duration = active.duration
        val nearEnd = duration > 0L && (duration - positionMs) <= STANDBY_PREPARE_LEAD_MS
        if (active.hasNextMediaItem() && nearEnd && active.playbackState == Player.STATE_READY) {
            ensureStandbyPrepared(active)
        }
    }

    fun completeCrossfadeImmediately() {
        val job = crossfadeJob
        crossfadeJob = null
        job?.cancel()

        val active = activePlayer
        val standby = standbyPlayer
        val expectedIdx = currentExpectedNextIndex
        val wasHandedOff = isHandedOff
        if (active != null && standby != null && expectedIdx != -1) {
            finishTransition(expectedIdx, wasHandedOff = wasHandedOff)
        } else if (active != null && standby != null) {
            finishTransition(standby.currentMediaItemIndex, wasHandedOff = wasHandedOff)
        }
    }

    fun skipWithCrossfade(onFallbackAdvance: (() -> Unit)? = null): Boolean {
        if (!isTransitionEnabled) return false
        if (isCrossfading || skipPrepareJob?.isActive == true) {
            val handedOffNow = isCrossfading && isHandedOff
            val inFlightTarget = if (isCrossfading && currentExpectedNextIndex >= 0) {
                currentExpectedNextIndex
            } else {
                pendingManualSkipTargetIndex
            }
            val preAbortActive = activePlayer
            Log.d(
                TAG,
                "skipWithCrossfade rapid-tap (isCrossfading=$isCrossfading, handedOff=$handedOffNow, inFlightTarget=$inFlightTarget) -> advancing atomically"
            )
            abortCrossfadeInPlace()
            val liveActive = activePlayer ?: return false
            if (!handedOffNow && preAbortActive != null && liveActive === preAbortActive &&
                inFlightTarget in 0 until liveActive.mediaItemCount
            ) {
                val timeline = liveActive.currentTimeline
                val nextAfterInFlight = if (!timeline.isEmpty) {
                    timeline.getNextWindowIndex(inFlightTarget, liveActive.repeatMode, liveActive.shuffleModeEnabled)
                } else {
                    androidx.media3.common.C.INDEX_UNSET
                }
                val targetIndex = if (nextAfterInFlight != androidx.media3.common.C.INDEX_UNSET &&
                    nextAfterInFlight in 0 until liveActive.mediaItemCount
                ) {
                    nextAfterInFlight
                } else {
                    inFlightTarget
                }
                pausedAtEndBySentinel = false
                liveActive.seekTo(targetIndex, 0L)
                if (!liveActive.isPlaying) {
                    liveActive.prepare()
                    liveActive.play()
                }
                if (isTransitionEnabled) {
                    scheduleStandbyPrepare()
                }
                return true
            }
            return advancePastCurrentTrack()
        }
        val active = activePlayer ?: return false
        val standby = standbyPlayer ?: return false
        if (!active.hasNextMediaItem()) return false

        val timeline = active.currentTimeline
        if (timeline.isEmpty) return false
        val nextIndex = timeline.getNextWindowIndex(active.currentMediaItemIndex, active.repeatMode, active.shuffleModeEnabled)
        if (nextIndex == androidx.media3.common.C.INDEX_UNSET) return false

        val nextItem = active.getMediaItemAt(nextIndex)
        val isAutomix = dynamicMix
        val crossfadeMs = timedFadeSeconds * 1000L
        val targetMs = if (isAutomix) (userPreferencesManager.automixTransitionTime * 1000L).coerceIn(2000L, 8000L) else crossfadeMs.coerceIn(1000L, 4000L)
        val skipDuration = minOf(targetMs, if (isAutomix) 3000L else 2800L).coerceAtLeast(1200L)

        fun buildSkipPlan(): AutomixPlan? = if (isAutomix) {
            val curAnalysis = active.currentMediaItem?.mediaId?.let { trackAnalyzer?.analysisFor(it, active.duration) }
            val nxtAnalysis = trackAnalyzer?.analysisFor(nextItem.mediaId, itemDurationMsOf(nextItem))
            automixPlanner.planTransition(
                durationMs = active.duration,
                positionMs = active.currentPosition,
                currentTrackId = active.currentMediaItem?.mediaId,
                nextTrackId = nextItem.mediaId,
                analysisEnabled = userPreferencesManager.automixAnalysisEnabled,
                customTransitionSec = userPreferencesManager.automixTransitionTime,
                currentAnalysis = curAnalysis,
                nextAnalysis = nxtAnalysis
            )?.copy(
                incomingCueTimeMs = 0L,
                incomingPlaybackRate = 1.0
            )
        } else null

        if (standbyPrepared && standby.playbackState == Player.STATE_READY && standbyMediaId == nextItem.mediaId) {
            Log.d(TAG, "Triggering manual skip crossfade (${skipDuration}ms, isAutomix=$isAutomix) to ${nextItem.mediaId}")
            startCrossfade(
                dynamicCrossfadeDurationMs = skipDuration,
                expectedNextIndex = nextIndex,
                isAutomix = isAutomix,
                plan = buildSkipPlan(),
                isManualSkip = true
            )
            return true
        }

        // Standby is not ready yet; advance immediately so manual Next reacts without delay.
        return false
    }

    /**
     * Atomically cancels any active or preparing transition without completing forward onto standby
     * and executes Previous (restart >3s or seek to previous media item) on the active session player.
     */
    fun skipPreviousWithCleanup(isRapidPrevious: Boolean): Boolean {
        val wasCrossfading = isCrossfading
        val wasHandedOff = wasCrossfading && (isHandedOff || (crossfadeCoordinator?.crossfadeState?.value?.progress ?: 0f) >= 0.5f)
        abortCrossfadeInPlace()
        val active = activePlayer ?: return false
        val action = resolvePreviousAction(
            wasCrossfading = wasCrossfading,
            wasHandedOff = wasHandedOff,
            isRapidPrevious = isRapidPrevious,
            currentPositionMs = active.currentPosition.coerceAtLeast(0L)
        )
        pausedAtEndBySentinel = false
        when (action) {
            PreviousAction.RESTART_CURRENT -> active.seekTo(0L)
            PreviousAction.SEEK_PREVIOUS -> active.seekToPreviousMediaItem()
        }
        if (!active.isPlaying) {
            active.prepare()
            active.play()
        }
        if (isTransitionEnabled) {
            scheduleStandbyPrepare()
        }
        return true
    }

    /**
     * Shared fallback for rapid Next taps: if a follow-up crossfade cannot start (standby
     * not READY for the new next item, queue end, etc.) the skip still MUST happen — a
     * rapid tap is never silently dropped. Advances to the next item immediately so the
     * authoritative media-item transition fires and the UI updates in the same tick.
     */
    fun advancePastCurrentTrack(): Boolean {
        val active = activePlayer ?: return false
        if (!active.hasNextMediaItem()) return false
        val timeline = active.currentTimeline
        if (timeline.isEmpty) return false
        val nextIndex = timeline.getNextWindowIndex(active.currentMediaItemIndex, active.repeatMode, active.shuffleModeEnabled)
        if (nextIndex == androidx.media3.common.C.INDEX_UNSET) return false
        Log.d(TAG, "Fallback plain advance to index $nextIndex (crossfade skipped)")
        pausedAtEndBySentinel = false
        active.seekToNextMediaItem()
        if (!active.isPlaying) {
            active.prepare()
            active.play()
        }
        return true
    }

    fun onManualSkip() {
        skipPrepareJob?.cancel()
        skipPrepareJob = null
        if (isCrossfading) {
            completeCrossfadeImmediately()
        }
        cancelCrossfade()
        // Synchronous reset on caller's (main) thread: no post-cancellation launch,
        // no window where standby player keeps a resolved media item.
        stopAndClearStandby()
        if (isTransitionEnabled) {
            scheduleStandbyPrepare()
        }
    }

    fun onCrossfadeSettingChanged() {
        cueAnalysisJob?.cancel()
        cueAnalysisJob = null
        cueAnalysisKey = null
        cue = null
        crossfadeCoordinator?.setTransitionWindow(null)
        if (!isTransitionEnabled) {
            cancelCrossfade()
            stopAndClearStandby()
        } else if (!isCrossfading && !isHotSwapping) {
            stopAndClearStandby()
            startPositionTicker()
        }
    }

    private fun startPositionTicker() {
        positionTickerJob?.cancel()
        positionTickerJob = scope.launch {
            while (isActive) {
                nextCheckMs = 250L
                checkPlaybackPosition()
                delay(nextCheckMs)
            }
        }
    }

    /**
     * Checks the active player's position and triggers standby preparation or the crossfade itself.
     * Returns true if playback is within the transition lead window (caller tightens polling).
     */
    private fun checkPlaybackPosition() {
        val active = activePlayer ?: return
        if (!shouldManageStandbyDuringPlayback(isCrossfading = isCrossfading, isHotSwapping = isHotSwapping)) {
            return
        }
        if (skipPrepareJob?.isActive == true) return
        val isHoldingAtEnd = active.pauseAtEndOfMediaItems &&
            (pausedAtEndBySentinel || (active.playWhenReady && active.playbackState == Player.STATE_ENDED))
        if (!isHoldingAtEnd && (!active.playWhenReady || active.playbackState != Player.STATE_READY)) return

        val duration = active.duration
        val position = active.currentPosition
        if (duration <= 0L || position < 0L) return

        val remainingMs = duration - position
        val isAutomix = dynamicMix

        if (!isTransitionEnabled) {
            if (active.pauseAtEndOfMediaItems) {
                active.pauseAtEndOfMediaItems = false
            }
            crossfadeCoordinator?.setTransitionWindow(null)
            if (standbyPrepared || standbyMediaId != null) {
                prepareStandbyJob?.cancel()
                prepareStandbyJob = null
                standbyPrepared = false
                standbyMediaId = null
                standbyPlayer?.stop()
                standbyPlayer?.clearMediaItems()
            }
            return
        }

        ensureStandbyPrepared(active)

        val timeline = active.currentTimeline
        val nextIndex = if (!timeline.isEmpty) {
            timeline.getNextWindowIndex(active.currentMediaItemIndex, active.repeatMode, active.shuffleModeEnabled)
        } else androidx.media3.common.C.INDEX_UNSET

        if (nextIndex == androidx.media3.common.C.INDEX_UNSET) {
            if (active.pauseAtEndOfMediaItems) {
                active.pauseAtEndOfMediaItems = false
            }
            crossfadeCoordinator?.setTransitionWindow(null)
            return
        }

        val standby = standbyPlayer
        val currentId = active.currentMediaItem?.mediaId
        val nextMediaId = active.getMediaItemAt(nextIndex).mediaId
        val standbyTracks = standby?.let { extractAudioTrackSummaries(it) }.orEmpty()
        val standbyHasSupportedAudio = hasSelectedSupportedAudioTrack(standbyTracks)
        val isStandbyReady = standbyPrepared && standbyMediaId == nextMediaId &&
            standby?.playbackState == Player.STATE_READY && standby.currentMediaItemIndex == nextIndex &&
            standby.currentMediaItem?.queueEntryId() == active.getMediaItemAt(nextIndex).queueEntryId() &&
            standbyHasSupportedAudio
        if (standbyPrepared && standbyMediaId == nextMediaId &&
            standby?.playbackState == Player.STATE_READY && !standbyHasSupportedAudio
        ) {
            rejectUnsupportedStandby(
                failedId = nextMediaId,
                reason = "no_supported_audio_track_on_check",
                tracks = standbyTracks,
            )
            return
        }

        val hasStandbyError = standby?.playerError != null
        val isRetryingStandby = failedStandbyRetryId == nextMediaId &&
            failedStandbyExhaustedId != nextMediaId &&
            prepareStandbyJob?.isActive == true
        val inStandbyLead = isActiveWithinStandbyWindow(active)

        fun evaluateStandbyHoldAndShouldAdvance(isTimingReady: Boolean): Boolean {
            val shouldHoldAtEnd = shouldHoldActiveAtEndForStandby(
                isTimingReady = isTimingReady,
                isStandbyReady = isStandbyReady,
                nextMediaId = nextMediaId,
                failedStandbyRetryId = failedStandbyRetryId,
                failedStandbyRetryCount = failedStandbyRetryCount,
                failedStandbyExhaustedId = failedStandbyExhaustedId,
                hasStandbyError = hasStandbyError && !isRetryingStandby,
            )
            // Arm pauseAtEndOfMediaItems proactively inside the lead window so container-duration
            // overestimates or 50ms ticker gaps never let ExoPlayer auto-advance before AutoMix starts.
            val standbyActivelyLoading = isStandbyReady || standby?.playbackState == Player.STATE_BUFFERING
            val canArmEndPause = inStandbyLead &&
                standbyActivelyLoading &&
                failedStandbyExhaustedId != nextMediaId &&
                !(failedStandbyRetryId == nextMediaId && failedStandbyRetryCount > 0) &&
                !(hasStandbyError && !isRetryingStandby)
            val shouldPauseAtEnd = shouldHoldAtEnd || canArmEndPause
            if (shouldPauseAtEnd) {
                if (!active.pauseAtEndOfMediaItems) active.pauseAtEndOfMediaItems = true
            } else if (active.pauseAtEndOfMediaItems) {
                active.pauseAtEndOfMediaItems = false
            }
            if (isHoldingAtEnd && !isStandbyReady) {
                val now = SystemClock.elapsedRealtime()
                if (standbyHoldStartedAtMs == 0L) standbyHoldStartedAtMs = now
                if (!shouldHoldAtEnd || now - standbyHoldStartedAtMs >= STANDBY_END_HOLD_TIMEOUT_MS) {
                    Log.w(TAG, "Standby timed out while active held at end -> advancing cleanly")
                    active.pauseAtEndOfMediaItems = false
                    standbyHoldStartedAtMs = 0L
                    advancePastCurrentTrack()
                    return true
                }
            } else {
                standbyHoldStartedAtMs = 0L
            }
            return false
        }

        val seconds = timedFadeSeconds
        val current = cue?.takeIf {
            it.outgoing == currentId && it.incoming == nextMediaId && it.duration == duration &&
                it.dynamic == isAutomix && it.seconds == seconds
        } ?: Cue(currentId, nextMediaId, duration, isAutomix, seconds, automixPlanner.planTransition(
            duration, position, currentId, nextMediaId, isAutomix, seconds
        ), analyzed = false).also { cue = it }
        if (isAutomix && !current.analyzed) {
            ensureCueAnalyzed(active, nextIndex, currentId, nextMediaId, duration, position, seconds)
        }
        val plan = current.plan
        val start = plan.transitionStartMs
        val window = transitionWindowFor(plan, duration)
        crossfadeCoordinator?.setTransitionWindow(window)

        val due = position >= start || isHoldingAtEnd
        if (evaluateStandbyHoldAndShouldAdvance(due)) return
        if (canStartAtMarker(plan, position, active.playWhenReady, isHoldingAtEnd,
                isStandbyReady, nextMediaId, standbyMediaId)) {
            val fadeMs = if (isHoldingAtEnd) 250L else minOf(plan.fadeDurationMs, remainingMs.coerceAtLeast(200L))
            startCrossfade(fadeMs, nextIndex, isAutomix, if (isAutomix) plan.copy(incomingCueTimeMs = standbyPreparedCueMs) else null)
            return
        }
        nextCheckMs = if (due) 50L else markerDelayMs(start - position, active.playbackParameters.speed)
    }

    internal fun isResolvingForStandby(videoId: String): Boolean {
        val activeId = activeResolveMediaId
        if (activeId == videoId) return false
        return standbyMediaId == videoId || preparingMediaId == videoId
    }

    private fun isActiveWithinStandbyWindow(active: ExoPlayer): Boolean {
        if (audioStreamRepository?.isBackgroundResolvePaused() == true) return false
        val isPlayingOrHolding =
            (active.playWhenReady && active.playbackState == Player.STATE_READY) || active.pauseAtEndOfMediaItems
        val leadMs = if (userPreferencesManager.automixEnabled) {
            standbyPrepareLeadMsFor(
                analysisEnabled = userPreferencesManager.automixAnalysisEnabled,
                automixTransitionSec = userPreferencesManager.automixTransitionTime,
            )
        } else {
            maxOf(STANDBY_PREPARE_LEAD_MS, (userPreferencesManager.crossfadeDuration.coerceIn(1, 12) * 1000L) + 10_000L)
        }
        return shouldPrepareStandbyForWindow(
            isTransitionEnabled = isTransitionEnabled,
            isPlayingOrHolding = isPlayingOrHolding,
            durationMs = active.duration,
            positionMs = active.currentPosition,
            hasNextItem = active.hasNextMediaItem(),
            leadWindowMs = leadMs,
        )
    }

    private fun ensureStandbyPrepared(active: ExoPlayer) {
        if (!shouldManageStandbyDuringPlayback(isCrossfading = isCrossfading, isHotSwapping = isHotSwapping)) return
        if (!isActiveWithinStandbyWindow(active)) {
            if (standbyPrepared || standbyMediaId != null || preparingMediaId != null || failedStandbyRetryId != null || failedStandbyExhaustedId != null) {
                stopAndClearStandby()
            }
            return
        }
        val timeline = active.currentTimeline
        if (timeline.isEmpty) return
        val nextIndex = timeline.getNextWindowIndex(active.currentMediaItemIndex, active.repeatMode, active.shuffleModeEnabled)
        if (nextIndex == androidx.media3.common.C.INDEX_UNSET) return
        val nextItem = active.getMediaItemAt(nextIndex)
        val nextId = nextItem.mediaId
        if (failedStandbyRetryId != null && failedStandbyRetryId != nextId) {
            clearStandbyErrorState()
        }
        if (failedStandbyExhaustedId == nextId) return
        val standby = standbyPlayer
        val hasError = standby?.playerError != null
        // Guard active background IO/retry prep BEFORE standbyMediaId commits so the 50ms ticker never self-cancels.
        if (!hasError && prepareStandbyJob?.isActive == true && preparingMediaId == nextId) return
        val standbyReadyAtRightSlot = standby != null &&
            standby.currentMediaItemIndex == nextIndex &&
            standby.currentMediaItem?.queueEntryId() == nextItem.queueEntryId() &&
            ((standbyPrepared && standby.playbackState == Player.STATE_READY) ||
                standby.playbackState == Player.STATE_BUFFERING ||
                prepareStandbyJob?.isActive == true)
        if (!hasError && standbyMediaId == nextId && standbyReadyAtRightSlot) return
        scheduleStandbyPrepare()
    }

    /** Event-driven prepare used by listeners — respects transition preferences and breaker state. */
    private fun scheduleStandbyPrepareIfEnabled() {
        if (!shouldManageStandbyDuringPlayback(isCrossfading = isCrossfading, isHotSwapping = isHotSwapping)) return
        if (!isTransitionEnabled || audioStreamRepository?.isBackgroundResolvePaused() == true) {
            if (!isCrossfading && !isHotSwapping) {
                activePlayer?.let { p ->
                    if (p.volume < 0.99f) p.volume = 1f
                }
                transitionFilters?.open()
                transitionFilters?.setHeadroomTrim(1.0f)
            }
            stopAndClearStandby()
            return
        }
        scheduleStandbyPrepare()
    }

    private fun resetStandbyIfLoaded(standby: ExoPlayer) {
        if (standby.playbackState != Player.STATE_IDLE || standby.mediaItemCount > 0) {
            standby.stop()
            standby.clearMediaItems()
        }
        standby.volume = 0f
    }

    private fun stopAndClearStandby() {
        cleanupStandbyJob?.cancel()
        cleanupStandbyJob = null
        prepareStandbyJob?.cancel()
        prepareStandbyJob = null
        preparingMediaId = null
        standbyPrepared = false
        standbyMediaId = null
        standbyPrepareBaseline = null
        standbyPreparedCueMs = 0L
        standbyHoldStartedAtMs = 0L
        pausedAtEndBySentinel = false
        clearStandbyErrorState()
        standbyPlayer?.let(::resetStandbyIfLoaded)
    }

    private fun scheduleStandbyPrepare() {
        if (isHotSwapping || isCrossfading || skipPrepareJob?.isActive == true) return
        if (audioStreamRepository?.isBackgroundResolvePaused() == true) {
            stopAndClearStandby()
            return
        }
        val currentActive = activePlayer
        if (currentActive == null || !isActiveWithinStandbyWindow(currentActive)) {
            stopAndClearStandby()
            return
        }
        cleanupStandbyJob?.cancel()
        cleanupStandbyJob = null
        prepareStandbyJob?.cancel()
        val earlyTimeline = currentActive.currentTimeline
        val earlyNextIdx = if (!earlyTimeline.isEmpty) {
            earlyTimeline.getNextWindowIndex(currentActive.currentMediaItemIndex, currentActive.repeatMode, currentActive.shuffleModeEnabled)
        } else androidx.media3.common.C.INDEX_UNSET
        val earlyNextId = if (earlyNextIdx in 0 until currentActive.mediaItemCount) {
            currentActive.getMediaItemAt(earlyNextIdx).mediaId
        } else null
        var activeTargetId = earlyNextId
        preparingMediaId = earlyNextId
        prepareStandbyJob = scope.launch {
            try {
                val active = activePlayer ?: return@launch

                val timeline = active.currentTimeline
                if (timeline.isEmpty) return@launch
                val nextIndex = timeline.getNextWindowIndex(active.currentMediaItemIndex, active.repeatMode, active.shuffleModeEnabled)
                if (nextIndex == androidx.media3.common.C.INDEX_UNSET) return@launch
                val standby = obtainOrCreateStandby() ?: return@launch

                val item = active.getMediaItemAt(nextIndex)
                val nextId = item.mediaId
                activeTargetId = nextId
                preparingMediaId = nextId
                if (failedStandbyExhaustedId == nextId) return@launch

                if (failedStandbyRetryId == nextId && failedStandbyRetryCount > 0) {
                    delay(if (failedStandbyFallbackToYouTubeId == nextId) 60L else 300L)
                }

                if (standbyMediaId == nextId && standbyPrepared && standby.playbackState == Player.STATE_READY && standby.currentMediaItemIndex == nextIndex &&
                    standby.currentMediaItem?.queueEntryId() == item.queueEntryId()) {
                    return@launch
                }

                val isAutomix = dynamicMix
                val cueMs: Long
                val playbackSpeed: Float

                if (isAutomix) {
                    val currentTrackId = active.currentMediaItem?.mediaId
                    val activeDuration = active.duration
                    val activePosition = active.currentPosition
                    automixPlanner.setPerformanceMode(userPreferencesManager.automixPerformanceMode)
                    val itemDurationMs = itemDurationMsOf(item)
                    val seconds = timedFadeSeconds
                    val analyzed = withContext(Dispatchers.IO) {
                        automixPlanner.planTransition(
                            activeDuration, activePosition, currentTrackId, nextId, true, seconds,
                            currentTrackId?.let { trackAnalyzer?.analysisFor(it, activeDuration) },
                            trackAnalyzer?.analysisFor(nextId, itemDurationMs)
                        )
                    }
                    if (active !== activePlayer || currentTrackId != active.currentMediaItem?.mediaId ||
                        nextIndex !in 0 until active.mediaItemCount || active.getMediaItemAt(nextIndex).mediaId != nextId ||
                        !dynamicMix || isCrossfading || isHotSwapping) return@launch
                    // Never move a visible *analyzed* cue after playback has already reached it.
                    val reached = cue?.takeIf {
                        it.analyzed && it.dynamic && it.outgoing == currentTrackId && it.incoming == nextId &&
                            it.duration == activeDuration && active.currentPosition >= it.plan.transitionStartMs
                    }
                    val selected = reached ?: Cue(currentTrackId, nextId, activeDuration, true, seconds, analyzed, analyzed = true)
                    cue = selected
                    crossfadeCoordinator?.setTransitionWindow(transitionWindowFor(selected.plan, activeDuration))
                    cueMs = selected.plan.incomingCueTimeMs
                    playbackSpeed = selected.plan.incomingPlaybackRate.toFloat()
                } else {
                    cueMs = 0L
                    playbackSpeed = 1.0f
                }

                standbyPrepared = false
                standbyMediaId = nextId
                standbyPreparedCueMs = cueMs
                standbyHoldStartedAtMs = 0L
                if (nextIndex !in 0 until active.mediaItemCount ||
                    active.getMediaItemAt(nextIndex).queueEntryId() != item.queueEntryId()) return@launch
                val items = List(active.mediaItemCount, active::getMediaItemAt)
                val standbyItemsBase = if (failedStandbyFallbackToYouTubeId == nextId) {
                    val fallbackItem = item.toYouTubeFallbackMediaItem() ?: item
                    items.toMutableList().apply { set(nextIndex, fallbackItem) }
                } else if (nextIndex == active.currentMediaItemIndex) {
                    val rawUri = item.localConfiguration?.uri?.toString()
                    if (rawUri != null && (rawUri.contains("direct=1") || rawUri.contains("fallback=1"))) {
                        val cleanRepeatItem = item.buildUpon()
                            .setUri(android.net.Uri.parse(PlaybackFallback.withoutDirectFlags(rawUri)))
                            .setMimeType(null)
                            .build()
                        items.toMutableList().apply { set(nextIndex, cleanRepeatItem) }
                    } else {
                        items
                    }
                } else {
                    items
                }
                val standbyTargetItem = standbyItemsBase[nextIndex]
                val targetUriString = standbyTargetItem.localConfiguration?.uri?.toString()
                val isFallbackToYouTube = failedStandbyFallbackToYouTubeId == nextId
                val forcedUpgradeUrl = if (isFallbackToYouTube) null else QualityUpgrade.forcedStream(nextId)?.url
                val resolvedManifestMime = resolveStandbyManifestMime(
                    itemMimeType = standbyTargetItem.localConfiguration?.mimeType,
                    itemUri = targetUriString,
                    isFallbackToYouTube = isFallbackToYouTube,
                    forcedUpgradeUrl = forcedUpgradeUrl,
                    isCachedHlsStream = audioStreamRepository?.isCachedHlsStream(nextId) == true,
                )
                val standbyItems = if (resolvedManifestMime != null) {
                    val baseUri = targetUriString?.let(StreamContainer::withoutManifestReopen)
                    val hlsDeclared = standbyTargetItem.buildUpon()
                        .apply {
                            if (baseUri != null && standbyTargetItem.localConfiguration?.uri?.scheme == "youtube") {
                                setUri(android.net.Uri.parse(StreamContainer.markedForManifestReopen(baseUri, resolvedManifestMime)))
                            }
                        }
                        .setMimeType(resolvedManifestMime)
                        .build()
                    standbyItemsBase.toMutableList().apply { set(nextIndex, hlsDeclared) }
                } else if (standbyTargetItem.localConfiguration?.mimeType != null ||
                    targetUriString?.contains("manifest_reopen=") == true
                ) {
                    val cleaned = standbyTargetItem.buildUpon()
                        .apply {
                            if (targetUriString != null) {
                                setUri(android.net.Uri.parse(StreamContainer.withoutManifestReopen(targetUriString)))
                            }
                        }
                        .setMimeType(null)
                        .build()
                    standbyItemsBase.toMutableList().apply { set(nextIndex, cleaned) }
                } else {
                    standbyItemsBase
                }
                resetStandbyIfLoaded(standby)
                standby.playWhenReady = false // PREVENT SILENT BACKGROUND PLAYBACK!
                standby.repeatMode = active.repeatMode
                standby.shuffleModeEnabled = active.shuffleModeEnabled
                standby.setPlaybackSpeed(playbackSpeed)
                standbyPrepareBaseline = captureStandbyAudioOutputSnapshot(standby)
                standby.setMediaItems(standbyItems, nextIndex, cueMs)
                standby.prepare()
            } finally {
                if (preparingMediaId == activeTargetId || standbyPrepared) {
                    preparingMediaId = null
                }
            }
        }
    }

    private fun startCrossfade(
        dynamicCrossfadeDurationMs: Long,
        expectedNextIndex: Int,
        isAutomix: Boolean,
        plan: AutomixPlan? = null,
        isManualSkip: Boolean = false
    ) {
        if (isCrossfading || !isTransitionStarting.compareAndSet(false, true)) return

        val active = activePlayer
        val standby = standbyPlayer
        if (active == null || standby == null) {
            isTransitionStarting.set(false)
            return
        }

        if (standby.playbackState != Player.STATE_READY) {
            Log.w(TAG, "Cannot start crossfade: standby is not STATE_READY (state=${standby.playbackState})")
            isTransitionStarting.set(false)
            return
        }

        val incomingIdCheck = if (expectedNextIndex in 0 until active.mediaItemCount) {
            active.getMediaItemAt(expectedNextIndex).mediaId
        } else {
            standby.currentMediaItem?.mediaId
        }
        val preStartTracks = extractAudioTrackSummaries(standby)
        if (!hasSelectedSupportedAudioTrack(preStartTracks)) {
            rejectUnsupportedStandby(
                failedId = incomingIdCheck,
                reason = "no_supported_audio_track_before_crossfade",
                tracks = preStartTracks,
            )
            isTransitionStarting.set(false)
            return
        }

        val transitionPrepareBaseline = standbyPrepareBaseline
        val enforceTransitionPipelineCounters = audioOutputSnapshotProvider != null && transitionPrepareBaseline != null

        try {
            // Lock in whether Player A is outgoing before starting transition
            transitionFilters?.setOutgoingIsA(active === initialPlayerA)

            val startingAtEnd = pausedAtEndBySentinel || active.playbackState == Player.STATE_ENDED
            isCrossfading = true
            isHandedOff = false
            currentProgress = 0f
            activePlan = plan
            currentExpectedNextIndex = expectedNextIndex
            currentExpectedIncomingId =
                if (expectedNextIndex < active.mediaItemCount) active.getMediaItemAt(expectedNextIndex).mediaId
                else null

            val startingIndex = active.currentMediaItemIndex
            val outgoingItem = active.currentMediaItem
            val incomingItem = if (expectedNextIndex < active.mediaItemCount) active.getMediaItemAt(expectedNextIndex) else null
            val outgoingId = outgoingItem?.mediaId
            val incomingId = incomingItem?.mediaId
            val outgoingTitle = outgoingItem?.mediaMetadata?.title?.toString()
            val incomingTitle = incomingItem?.mediaMetadata?.title?.toString()
            val outgoingArtist = outgoingItem?.mediaMetadata?.artist?.toString()
            val incomingArtist = incomingItem?.mediaMetadata?.artist?.toString()
            val outgoingArtworkUri = outgoingItem?.mediaMetadata?.artworkUri?.toString()
            val incomingArtworkUri = incomingItem?.mediaMetadata?.artworkUri?.toString()

            val cueMs = if (isManualSkip) 0L else (plan?.incomingCueTimeMs ?: standbyPreparedCueMs)
            if (isManualSkip) {
                standby.setPlaybackSpeed(1f)
                if (standby.currentPosition > 400L) {
                    standby.seekTo(0L)
                }
            } else if (abs(standby.currentPosition - cueMs) > 250L) {
                standby.seekTo(cueMs)
            }

            active.pauseAtEndOfMediaItems = true
            standby.volume = 0f
            standby.playWhenReady = active.playWhenReady || startingAtEnd

            val initialIncomingPos = cueMs

            crossfadeCoordinator?.setTransitionWindow(null)

            val curAnalysis = outgoingId?.takeIf { isAutomix }?.let { trackAnalyzer?.analysisFor(it, active.duration) } ?: TrackAnalysis()
            val nxtAnalysis = incomingId?.takeIf { isAutomix }?.let { trackAnalyzer?.analysisFor(it, standby.duration) } ?: TrackAnalysis()
            outgoingAnalysis = curAnalysis
            incomingAnalysis = nxtAnalysis
            nudgeUntil = 0L
            lockQuietUntil = 0L
            lockCount = 0

            val transitionBeats = plan?.transitionPlan?.transitionBeats ?: 0
            currentRender = if (isAutomix && plan != null) {
                val effectiveStyle = if (plan.transitionStyle == TransitionStyle.EQUAL_POWER) {
                    TransitionStyle.DJ_FILTER
                } else {
                    plan.transitionStyle
                }
                val effectiveSweep = if (effectiveStyle == TransitionStyle.DJ_FILTER && plan.filterSweep <= 0.0) {
                    0.85
                } else {
                    plan.filterSweep
                }
                val effectiveVariant = if (plan.filterVariant == FilterTransitionVariant.ECHO_RIDE) {
                    FilterTransitionVariant.SWEEP
                } else {
                    plan.filterVariant
                }
                Render(
                    style = effectiveStyle,
                    bassSwap = plan.bassSwap || effectiveStyle == TransitionStyle.DJ_FILTER,
                    bassSwapFraction = plan.bassSwapFraction,
                    filterSweep = effectiveSweep,
                    filterVariant = effectiveVariant,
                    vocalOverlap = plan.vocalOverlap,
                    advanced = true,
                    beats = if (transitionBeats > 0) transitionBeats.toDouble() else (if (plan.beatSeconds > 0) (plan.fadeDurationMs / 1000.0) / plan.beatSeconds else 0.0),
                    lockPhase = plan.phaseLock,
                    echoSeconds = 0.0,
                )
            } else if (isAutomix) {
                Render(
                    style = TransitionStyle.DJ_FILTER,
                    bassSwap = true,
                    bassSwapFraction = 0.5,
                    filterSweep = 1.0,
                    filterVariant = FilterTransitionVariant.SWEEP,
                    advanced = true,
                    beats = 16.0,
                    lockPhase = false,
                    echoSeconds = 0.0,
                )
            } else {
                Render(style = TransitionStyle.EQUAL_POWER, advanced = false)
            }

            // Arm filters at start (progress 0f)
            if (isAutomix) {
                rideFilters(incomingAt = 0f, outgoingAt = null, render = currentRender)
            }

            publishBlend(active, standby, force = true)

            // Immediately notify coordinator with progress 0f
            crossfadeCoordinator?.updateProgress(
                isCrossfading = true,
                progress = 0f,
                outgoingTrackId = outgoingId,
                incomingTrackId = incomingId,
                outgoingTitle = outgoingTitle,
                incomingTitle = incomingTitle,
                outgoingArtist = outgoingArtist,
                incomingArtist = incomingArtist,
                outgoingArtworkUri = outgoingArtworkUri,
                incomingArtworkUri = incomingArtworkUri,
                outgoingPositionMs = active.currentPosition.coerceAtLeast(0L),
                incomingPositionMs = initialIncomingPos,
                isAutomix = isAutomix
            )

            crossfadeJob = scope.launch {
                val totalDurationMs = dynamicCrossfadeDurationMs.coerceAtLeast(200L)
                val wallSpan = if (isAutomix && plan != null && plan.incomingPlaybackRate > 0) {
                    (totalDurationMs * plan.incomingPlaybackRate).toFloat()
                } else {
                    totalDurationMs.toFloat()
                }
                var maxIncomingPos = initialIncomingPos
                var handedOff = false
                var outgoingSilenced = false
                var lastAppliedOutVol = -1f
                var lastAppliedInVol = -1f
                val fadeStartTime = SystemClock.elapsedRealtime()
                var pausedDurationMs = 0L
                var pauseStartedTime = 0L
                var standbyBufferingStartedTime = 0L
                var standbyBufferingTotalMs = 0L
                var standbyAudioConfirmed = false
                var standbyAudioWaitStartedTime = 0L
                var standbyAudioWaitTotalMs = 0L
                var abortedForSilentIncoming = false
                var silentAbortReason: String? = null
                var silentAbortTracks: List<AudioTrackSummary> = emptyList()

                fun silenceOutgoingOnce() {
                    if (!outgoingSilenced) {
                        if (lastAppliedOutVol != 0f) {
                            active.volume = 0f
                            lastAppliedOutVol = 0f
                        }
                        outgoingSilenced = true
                    }
                }

                while (isActive) {
                    if (active.currentMediaItemIndex != startingIndex) break
                    if (active.playbackState == ExoPlayer.STATE_ENDED) {
                        silenceOutgoingOnce()
                    }
                    if (active.playbackState == ExoPlayer.STATE_IDLE) break

                    // When activePlayer is paused by USER, pause standbyPlayer; when resumed, resume standbyPlayer
                    // BUT if activePlayer ended or reached track end, NEVER pause standbyPlayer!
                    val isUserPaused = !active.playWhenReady && !standby.playWhenReady
                    val activePausedAtEndAfterHandoff = handedOff &&
                        !isUserPaused &&
                        active.playbackState == Player.STATE_READY &&
                        !active.isPlaying &&
                        !active.isLoading &&
                        active.duration > 0L &&
                        (active.duration - active.currentPosition) <= 1_500L
                    val activeEndedOrFinished = outgoingSilenced ||
                        active.playbackState == ExoPlayer.STATE_ENDED ||
                        activePausedAtEndAfterHandoff ||
                        (!active.playWhenReady && active.pauseAtEndOfMediaItems &&
                            (pausedAtEndBySentinel || (handedOff && standby.playWhenReady)))

                    if (activeEndedOrFinished) {
                        silenceOutgoingOnce()
                        if (!handedOff && !standby.playWhenReady) standby.playWhenReady = true
                        if (!handedOff) {
                            handedOff = true
                            isHandedOff = true
                            performMidpointHandoff(expectedNextIndex)
                        }
                    } else if (handedOff) {
                        if (standby.playWhenReady != active.playWhenReady) {
                            active.playWhenReady = standby.playWhenReady
                        }
                    } else {
                        if (active.playWhenReady != standby.playWhenReady) {
                            standby.playWhenReady = active.playWhenReady
                        }
                    }

                    if (isUserPaused) {
                        if (pauseStartedTime == 0L) {
                            pauseStartedTime = SystemClock.elapsedRealtime()
                        }
                        delay(50)
                        continue
                    } else if (pauseStartedTime > 0L) {
                        pausedDurationMs += SystemClock.elapsedRealtime() - pauseStartedTime
                        pauseStartedTime = 0L
                    }

                    // Hold fade clock briefly (up to 2.5s) if standby is still buffering pre-handoff so outgoing doesn't fade into silence
                    val standbyBuffering = !handedOff && !activeEndedOrFinished &&
                        standby.playbackState == Player.STATE_BUFFERING &&
                        standbyBufferingTotalMs < 2500L
                    if (standbyBuffering) {
                        val now = SystemClock.elapsedRealtime()
                        if (standbyBufferingStartedTime == 0L) {
                            standbyBufferingStartedTime = now
                        } else {
                            standbyBufferingTotalMs += (now - standbyBufferingStartedTime).coerceAtLeast(0L)
                            standbyBufferingStartedTime = now
                        }
                        delay(20)
                        continue
                    } else if (standbyBufferingStartedTime > 0L) {
                        pausedDurationMs += SystemClock.elapsedRealtime() - standbyBufferingStartedTime
                        standbyBufferingStartedTime = 0L
                    }

                    // Mid-transition audio-output safety gate: do NOT fade active out until standby
                    // proves it still has a selected supported audio track AND is pushing decoded PCM
                    // buffers into PrecisionAudioSink.
                    if (!handedOff && !activeEndedOrFinished && !standbyAudioConfirmed) {
                        val curSnap = captureStandbyAudioOutputSnapshot(standby)
                        val trackOk = hasSelectedSupportedAudioTrack(curSnap.selectedAudioTracks)
                        val readiness = if (enforceTransitionPipelineCounters && transitionPrepareBaseline != null) {
                            evaluateHotSwapStandbyReadiness(
                                readyAndPlaying = standby.playbackState == Player.STATE_READY && standby.isPlaying,
                                posDeltaMs = 25L, // Clock progress isn't required here; sink PCM proof is.
                                baseline = transitionPrepareBaseline,
                                current = curSnap,
                                enforcePipelineCounters = true,
                            )
                        } else if (trackOk) {
                            StandbyReadiness.READY
                        } else {
                            StandbyReadiness.NO_SUPPORTED_AUDIO_TRACK
                        }
                        if (readiness == StandbyReadiness.READY) {
                            standbyAudioConfirmed = true
                            if (standbyAudioWaitStartedTime > 0L) {
                                pausedDurationMs += SystemClock.elapsedRealtime() - standbyAudioWaitStartedTime
                                standbyAudioWaitStartedTime = 0L
                            }
                        } else if (!trackOk) {
                            abortedForSilentIncoming = true
                            silentAbortReason = "lost_supported_audio_track_mid_transition"
                            silentAbortTracks = curSnap.selectedAudioTracks
                            break
                        } else {
                            val now = SystemClock.elapsedRealtime()
                            if (standbyAudioWaitStartedTime == 0L) {
                                standbyAudioWaitStartedTime = now
                            } else {
                                standbyAudioWaitTotalMs += (now - standbyAudioWaitStartedTime).coerceAtLeast(0L)
                                standbyAudioWaitStartedTime = now
                            }
                            if (standbyAudioWaitTotalMs >= CROSSFADE_AUDIO_OUTPUT_GATE_MS) {
                                abortedForSilentIncoming = true
                                silentAbortReason = "silent_incoming_${readiness.name.lowercase()}"
                                silentAbortTracks = curSnap.selectedAudioTracks
                                break
                            }
                            if (lastAppliedOutVol != 1f) {
                                active.volume = 1f
                                lastAppliedOutVol = 1f
                            }
                            if (lastAppliedInVol != 0f) {
                                standby.volume = 0f
                                lastAppliedInVol = 0f
                            }
                            delay(20)
                            continue
                        }
                    }

                    // Monotonic wall-clock progress immune to container duration discrepancies
                    val realElapsedMs = (SystemClock.elapsedRealtime() - fadeStartTime - pausedDurationMs).coerceAtLeast(0L).toFloat()
                    val timeProgress = (realElapsedMs / totalDurationMs.toFloat()).coerceIn(0f, 1f)

                    val elapsedPos = (standby.currentPosition - cueMs).coerceAtLeast(0L).toFloat()
                    val posProgress = (elapsedPos / wallSpan).coerceIn(0f, 1f)

                    val t = resolveCrossfadeProgress(
                        isManualSkip = isManualSkip,
                        activeEndedOrFinished = activeEndedOrFinished,
                        timeProgress = timeProgress,
                        posProgress = posProgress
                    )
                    currentProgress = t

                    val incomingLead = (transitionFilters?.incomingLeadMs() ?: 0L).toFloat()
                    val outgoingLead = (transitionFilters?.outgoingLeadMs() ?: 0L).toFloat()
                    val incomingAt = ((realElapsedMs + incomingLead) / wallSpan).coerceIn(0f, 1f)
                    val outgoingAt = (t + outgoingLead / totalDurationMs.toFloat()).coerceIn(0f, 1f)

                    if (t >= 1f) {
                        if ((!outgoingSilenced && active.volume > 0.02f) || standby.volume < 0.98f) {
                            val startActive = if (outgoingSilenced) 0f else active.volume
                            val startStandby = standby.volume
                            val steps = 3
                            for (s in 1..steps) {
                                val f = s.toFloat() / steps
                                if (!outgoingSilenced) {
                                    active.volume = (startActive * (1f - f)).coerceIn(0f, 1f)
                                }
                                standby.volume = (startStandby + (1f - startStandby) * f).coerceIn(0f, 1f)
                                delay(5)
                            }
                        }
                        silenceOutgoingOnce()
                        standby.volume = 1f
                        val finalIncomingPos = maxOf(maxIncomingPos, standby.currentPosition.coerceAtLeast(0L))
                        crossfadeCoordinator?.updateProgress(
                            isCrossfading = true,
                            progress = 1f,
                            outgoingTrackId = outgoingId,
                            incomingTrackId = incomingId,
                            outgoingTitle = outgoingTitle,
                            incomingTitle = incomingTitle,
                            outgoingArtist = outgoingArtist,
                            incomingArtist = incomingArtist,
                            outgoingArtworkUri = outgoingArtworkUri,
                            incomingArtworkUri = incomingArtworkUri,
                            outgoingPositionMs = active.currentPosition.coerceAtLeast(0L),
                            incomingPositionMs = finalIncomingPos,
                            isAutomix = isAutomix
                        )
                        break
                    }

                    val outDurationMs = active.duration
                    val outPositionMs = active.currentPosition
                    val outgoingRemainingMs = if (outDurationMs > 0L && outPositionMs >= 0L) {
                        (outDurationMs - outPositionMs).coerceAtLeast(0L)
                    } else {
                        Long.MAX_VALUE
                    }
                    val endFadeScale = computeOutgoingEndFadeScale(
                        isManualSkip = isManualSkip,
                        outgoingRemainingMs = outgoingRemainingMs,
                    )
                    val rawFadeOutVol: Float
                    val rawFadeInVol: Float

                    if (isAutomix) {
                        rawFadeInVol = mixRise(t, currentRender).coerceIn(0f, 1f)
                        rawFadeOutVol = if (activeEndedOrFinished || outgoingSilenced) {
                            0f
                        } else {
                            (mixFall(t, currentRender) * endFadeScale).coerceIn(0f, 1f)
                        }
                        // Concurrent volumes are capped to <= 1.0 linear sum below, so keep PCM headroom at unity
                        // to avoid double-attenuating mid-fade transitions.
                        transitionFilters?.setHeadroomTrim(1f)
                        rideFilters(incomingAt, outgoingAt, currentRender)
                        if (currentRender.phaseLock) {
                            holdPhase(active, standby, t, currentRender)
                        }
                    } else {
                        // Smooth equal-power cosine/sine curve for plain Crossfade so midpoint energy never dips
                        val angle = t.coerceIn(0f, 1f) * (PI / 2.0)
                        rawFadeOutVol = if (activeEndedOrFinished || outgoingSilenced) {
                            0f
                        } else {
                            (cos(angle).toFloat() * endFadeScale).coerceIn(0f, 1f)
                        }
                        rawFadeInVol = sin(angle).toFloat().coerceIn(0f, 1f)
                    }

                    val (fadeOutVol, fadeInVol) = normalizeConcurrentVolumes(rawFadeOutVol, rawFadeInVol)
                    if (!outgoingSilenced) {
                        if (fadeOutVol <= 0.005f && endFadeScale < 1f) {
                            silenceOutgoingOnce()
                        } else if (shouldEmitVolumeUpdate(lastAppliedOutVol, fadeOutVol)) {
                            active.volume = fadeOutVol
                            lastAppliedOutVol = fadeOutVol
                        }
                    }
                    if (shouldEmitVolumeUpdate(lastAppliedInVol, fadeInVol)) {
                        standby.volume = fadeInVol
                        lastAppliedInVol = fadeInVol
                    }

                    if (!handedOff && (t >= currentRender.handoffAt || t >= 0.5f)) {
                        handedOff = true
                        isHandedOff = true
                        performMidpointHandoff(expectedNextIndex)
                    }

                    publishBlend(active, standby, force = false)

                    val rawStandbyPos = standby.currentPosition.coerceAtLeast(0L)
                    maxIncomingPos = maxOf(maxIncomingPos, rawStandbyPos)
                    val standbyPos = maxOf(maxIncomingPos, initialIncomingPos)
                    crossfadeCoordinator?.updateProgress(
                        isCrossfading = true,
                        progress = t,
                        outgoingTrackId = outgoingId,
                        incomingTrackId = incomingId,
                        outgoingTitle = outgoingTitle,
                        incomingTitle = incomingTitle,
                        outgoingArtist = outgoingArtist,
                        incomingArtist = incomingArtist,
                        outgoingArtworkUri = outgoingArtworkUri,
                        incomingArtworkUri = incomingArtworkUri,
                        outgoingPositionMs = active.currentPosition.coerceAtLeast(0L),
                        incomingPositionMs = standbyPos,
                        isAutomix = isAutomix
                    )

                    delay(VOLUME_RAMP_TICK_MS)
                }

                if (abortedForSilentIncoming && !handedOff) {
                    Log.w(
                        TAG,
                        "Aborting crossfade for $incomingId before silence: reason=$silentAbortReason " +
                            "tracks=${formatAudioTrackSummaries(silentAbortTracks)}"
                    )
                    abortCrossfadeInPlace()
                    rejectUnsupportedStandby(
                        failedId = incomingId,
                        reason = silentAbortReason ?: "silent_incoming_track",
                        tracks = silentAbortTracks,
                    )
                    return@launch
                }

                // NON-REVERSION LAW:
                // Once the crossfade loop exits for ANY reason, always complete FORWARD to the new track.
                // Never resurrect the old track!
                finishTransition(expectedNextIndex, wasHandedOff = handedOff)
            }
        } finally {
            isTransitionStarting.set(false)
        }
    }

    private fun trackIncoming(lowPassHz: Float, highPassHz: Float) {
        if (!aimIncoming) return
        transitionFilters?.incoming(lowPassHz, highPassHz)
    }

    private fun trackOutgoing(lowPassHz: Float, highPassHz: Float) {
        if (!aimOutgoing) return
        transitionFilters?.outgoing(lowPassHz, highPassHz)
    }

    private fun trackOutgoingEcho(delaySeconds: Float, send: Float, dry: Float) {
        if (!aimOutgoing) return
        transitionFilters?.outgoingEcho(delaySeconds, send, dry)
    }

    private fun rideFilters(incomingAt: Float, outgoingAt: Float?, render: Render) {
        if (outgoingAt == incomingAt && outgoingAt != null) {
            rideStyle(incomingAt, render)
            return
        }
        aimOutgoing = false
        rideStyle(incomingAt, render)
        aimOutgoing = true
        if (outgoingAt == null) return
        aimIncoming = false
        rideStyle(outgoingAt, render)
        aimIncoming = true
    }

    private fun rideStyle(progress: Float, render: Render) {
        when (render.style) {
            TransitionStyle.DJ_FILTER -> when (render.filterVariant) {
                FilterTransitionVariant.BASS_HANDOFF -> rideFallbackBassHandoff(progress, render)
                FilterTransitionVariant.SWEEP,
                FilterTransitionVariant.ECHO_RIDE -> rideFilterSweep(progress, render)
            }
            TransitionStyle.DJ_BLEND ->
                if (render.bassSwap) rideBassSwap(progress, render) else rideVocalSeparation(progress, render)
            TransitionStyle.GAPLESS -> transitionFilters?.open()
            TransitionStyle.EQUAL_POWER -> rideVocalSeparation(progress, render)
        }
        if (render.echo) rideEchoOut(progress, render)
    }

    private fun rideEchoOut(progress: Float, render: Render) {
        val p = progress.toDouble()
        val handover = ((p - (render.echoAt - render.swapWidth)) / render.swapWidth.coerceAtLeast(0.001)).coerceIn(0.0, 1.0)
        trackOutgoing(TransitionFilterProcessor.OPEN_HZ, bassCutoff(handover))
        if (p < render.echoFrom) return
        val denom = render.echoAt - render.echoFrom
        val send = if (p >= render.echoAt) 0.0 else if (denom > 0) (p - render.echoFrom) / denom else 0.0
        trackOutgoingEcho(render.echoSecondsF, send.toFloat(), echoDry(progress, render))
    }

    private fun echoDry(progress: Float, render: Render): Float {
        if (render.echoKill <= 0.0) return if (progress >= render.echoAt) 0f else 1f
        return (1.0 - ((progress - render.echoAt) / render.echoKill).coerceIn(0.0, 1.0)).toFloat()
    }

    private fun outgoingLevel(progress: Float, wallSpan: Float, render: Render): Float {
        if (!render.echo) return mixFall(progress, render)
        val sinceEcho = (progress - render.echoAt.toFloat()) * wallSpan
        val repeats = if (sinceEcho > 0f && render.echoSecondsF > 0f) sinceEcho / (render.echoSecondsF * 1000f) else 0f
        val wet = if (sinceEcho > 0f) ECHO_LEVEL * ECHO_DECAY.pow(repeats) else 0f
        return maxOf(echoDry(progress, render), wet)
    }

    private fun rideVocalSeparation(progress: Float, render: Render) {
        val amount = render.vocalOverlap.coerceIn(0.0, 1.0)
        if (amount <= 0.0) {
            transitionFilters?.open()
            return
        }
        val open = TransitionFilterProcessor.OPEN_HZ.toDouble()
        val floor = glide(open, VOCAL_SEPARATION_FLOOR_HZ, amount)
        trackOutgoing(
            glide(open, floor, progress.toDouble().pow(FILTER_SWEEP_SHAPE)).toFloat(),
            TransitionFilterProcessor.OFF_HZ,
        )
        trackIncoming(
            TransitionFilterProcessor.OPEN_HZ,
            entryHighPass(progress, amount, VOCAL_SEPARATION_HIGH_PASS_HZ, ENTRY_OPEN_BY),
        )
    }

    private fun rideFilterSweep(progress: Float, render: Render) {
        val sweep = render.filterSweep.coerceIn(0.0, 1.0)
        if (sweep <= 0.0) {
            transitionFilters?.open()
            return
        }
        val open = TransitionFilterProcessor.OPEN_HZ.toDouble()
        val entry = glide(open, FILTER_ENTRY_HZ, sweep)
        val floor = glide(open, FILTER_FLOOR_HZ, sweep)
        val cutoff = glide(entry, floor, progress.toDouble().pow(FILTER_SWEEP_SHAPE))
        val entryCorner = entryHighPass(
            progress,
            sweep,
            glide(ENTRY_HIGH_PASS_HZ, VOCAL_SAFE_ENTRY_HIGH_PASS_HZ, render.clash),
            render.vocalEntryOpenBy,
        )
        if (!render.advanced) {
            trackOutgoing(cutoff.toFloat(), TransitionFilterProcessor.OFF_HZ)
            trackIncoming(TransitionFilterProcessor.OPEN_HZ, entryCorner)
            return
        }
        val handover = ((progress - (render.filterSwapAt - render.swapWidth)) / render.swapWidth.coerceAtLeast(0.001)).coerceIn(0.0, 1.0)
        trackOutgoing(cutoff.toFloat(), bassCutoff(handover))
        trackIncoming(TransitionFilterProcessor.OPEN_HZ, maxOf(entryCorner, bassCutoff(1.0 - handover)))
    }

    private fun rideFallbackBassHandoff(progress: Float, render: Render) {
        val p = progress.toDouble()
        val handover = ((p - (render.filterSwapAt - render.swapWidth)) / render.swapWidth.coerceAtLeast(0.001)).coerceIn(0.0, 1.0)
        val denom = 1.0 - render.filterSwapAt
        val exitAmount = if (denom > 0) ((p - render.filterSwapAt) / denom).coerceIn(0.0, 1.0) else 1.0
        val handoffTone = glide(
            TransitionFilterProcessor.OPEN_HZ.toDouble(),
            FALLBACK_HANDOFF_FLOOR_HZ,
            exitAmount.pow(FALLBACK_HANDOFF_SHAPE),
        )
        val vocalTone = glide(
            TransitionFilterProcessor.OPEN_HZ.toDouble(),
            VOCAL_SEPARATION_FLOOR_HZ,
            render.clash * p.pow(VOCAL_SAFE_EXIT_SHAPE),
        )
        val outgoingTone = minOf(handoffTone, vocalTone).toFloat()
        val incomingEntry = entryHighPass(
            progress,
            1.0,
            glide(FALLBACK_HANDOFF_ENTRY_HZ, VOCAL_SAFE_ENTRY_HIGH_PASS_HZ, render.clash),
            render.vocalEntryOpenBy,
        )
        trackOutgoing(outgoingTone, bassCutoff(handover))
        trackIncoming(TransitionFilterProcessor.OPEN_HZ, maxOf(incomingEntry, bassCutoff(1.0 - handover)))
    }

    private fun rideBassSwap(progress: Float, render: Render) {
        val handover = ((progress - render.swapFrom) / render.swapWidth.coerceAtLeast(0.001)).coerceIn(0.0, 1.0)
        val clash = render.vocalOverlap.coerceIn(0.0, 1.0)
        val entry = maxOf(
            bassCutoff(1.0 - handover),
            entryHighPass(
                progress,
                1.0,
                glide(BLEND_ENTRY_HIGH_PASS_HZ, BLEND_ENTRY_CLASH_HIGH_PASS_HZ, clash),
                render.blendEntryOpenBy,
            ),
        )
        trackIncoming(TransitionFilterProcessor.OPEN_HZ, entry)
        trackOutgoing(blendExitLowPass(progress, clash, render), bassCutoff(handover))
    }

    private fun blendExitLowPass(progress: Float, clash: Double, render: Render): Float {
        val from = render.blendExitFrom
        val denom = 1.0 - from
        val amount = if (denom > 0) ((progress - from) / denom).coerceIn(0.0, 1.0) else 1.0
        val floor = glide(BLEND_EXIT_LOW_PASS_HZ, BLEND_EXIT_CLASH_LOW_PASS_HZ, clash)
        return glide(TransitionFilterProcessor.OPEN_HZ.toDouble(), floor, amount).toFloat()
    }

    private fun entryHighPass(progress: Float, amount: Double, topHz: Double, openBy: Double): Float {
        val denom = openBy.coerceAtLeast(0.001)
        val remaining = (1.0 - progress / denom).coerceIn(0.0, 1.0)
        return glide(TransitionFilterProcessor.OFF_HZ.toDouble(), topHz, amount * remaining.pow(ENTRY_SHAPE)).toFloat()
    }

    private fun bassCutoff(amount: Double): Float =
        glide(TransitionFilterProcessor.OFF_HZ.toDouble(), BASS_SWAP_HZ, amount).toFloat()

    private fun glide(from: Double, to: Double, amount: Double): Double =
        from * (to / from).pow(amount.coerceIn(0.0, 1.0))

    private fun riseGain(progress: Float): Float =
        sin(progress.coerceIn(0f, 1f) * PI.toFloat() / 2f)

    private fun fallGain(progress: Float): Float =
        cos(progress.coerceIn(0f, 1f) * PI.toFloat() / 2f)

    private fun held(plain: Float, dj: Float, holdFaders: Float): Float =
        plain + (dj - plain) * holdFaders

    private fun mixRise(progress: Float, render: Render): Float {
        if (!render.advanced) return riseGain(progress)
        val styled = when (render.style) {
            TransitionStyle.DJ_BLEND ->
                if (render.bassSwap) held(riseGain(progress), riseGain(progress / render.swapAtF.coerceAtLeast(0.001f)), render.holdFaders)
                else riseGain(progress)
            TransitionStyle.DJ_FILTER -> when (render.filterVariant) {
                FilterTransitionVariant.BASS_HANDOFF -> riseGain(progress / render.filterSwapAtF.coerceAtLeast(0.001f))
                FilterTransitionVariant.ECHO_RIDE -> riseGain(progress.pow(ECHO_RIDE_RISE_SHAPE))
                FilterTransitionVariant.SWEEP -> riseGain(progress.pow(FILTER_RISE_SHAPE))
            }
            else -> riseGain(progress)
        }
        val vocalSafe = riseGain(progress.pow(VOCAL_SAFE_RISE_SHAPE))
        return styled + (vocalSafe - styled) * render.clash.toFloat()
    }

    private fun mixFall(progress: Float, render: Render): Float {
        if (!render.advanced) return fallGain(progress)
        if (render.echo) return 1f
        val styled = when (render.style) {
            TransitionStyle.DJ_BLEND -> {
                if (!render.bassSwap) {
                    fallGain(progress)
                } else {
                    val swap = render.swapAtF
                    held(
                        fallGain(progress),
                        if (progress <= swap) 1f else fallGain((progress - swap) / (1f - swap).coerceAtLeast(0.001f)),
                        render.holdFaders
                    )
                }
            }
            TransitionStyle.DJ_FILTER -> when (render.filterVariant) {
                FilterTransitionVariant.BASS_HANDOFF -> {
                    val swap = render.filterSwapAtF
                    if (progress <= swap) 1f else fallGain((progress - swap) / (1f - swap).coerceAtLeast(0.001f))
                }
                FilterTransitionVariant.ECHO_RIDE -> fallGain(progress.pow(ECHO_RIDE_FALL_SHAPE))
                FilterTransitionVariant.SWEEP -> fallGain(progress.pow(FILTER_FALL_SHAPE))
            }
            else -> fallGain(progress)
        }
        val vocalSafe = fallGain(progress.pow(VOCAL_SAFE_FALL_SHAPE))
        return styled + (vocalSafe - styled) * render.clash.toFloat()
    }

    private fun headroomFor(incomingGain: Float, outgoingGain: Float): Float {
        val sum = incomingGain + outgoingGain
        return if (sum <= 1f) 1f else 1f / sqrt(sum)
    }

    private fun holdPhase(out: ExoPlayer, into: ExoPlayer, progress: Float, render: Render) {
        val now = SystemClock.elapsedRealtime()
        if (nudgeUntil != 0L) {
            if (now < nudgeUntil && into.isPlaying) return
            nudgeUntil = 0L
            into.setPlaybackSpeed(incomingBaseSpeed())
            lockQuietUntil = now + LOCK_SETTLE_MS
            lockCount = 0
            return
        }
        if (progress >= LOCK_UNTIL || now < lockQuietUntil) return
        if (!out.isPlaying || !into.isPlaying) {
            lockCount = 0
            return
        }
        val error = phaseError(out, into)
        if (error.isNaN()) return
        lockErrors[lockCount++] = error
        if (lockCount < LOCK_SAMPLES) return
        lockCount = 0
        lockErrors.sort()
        val median = lockErrors[LOCK_SAMPLES / 2]
        if (abs(median) < LOCK_DEADBAND_SECONDS) {
            lockQuietUntil = now + LOCK_IN_PHASE_MS
            return
        }
        val base = incomingBaseSpeed()
        val factor = if (median > 0) {
            1f - NUDGE
        } else {
            minOf(1f + NUDGE, (MAX_TOTAL_SPEED_UP / (activePlan?.incomingPlaybackRate ?: 1.0)).toFloat())
        }
        if (factor <= 1f && median < 0) return
        into.setPlaybackSpeed(base * factor)
        nudgeUntil = now + (abs(median) / (base * abs(factor - 1f)) * 1000).roundToLong().coerceIn(1L, MAX_NUDGE_MS)
    }

    private fun incomingBaseSpeed(): Float =
        ((activePlan?.incomingPlaybackRate ?: 1.0) * (activePlayer?.playbackParameters?.speed?.toDouble() ?: 1.0)).toFloat().coerceAtLeast(0.25f)

    private fun phaseError(out: ExoPlayer, into: ExoPlayer): Double {
        if (!beatAt(outgoingAnalysis, out.currentPosition / 1000.0)) return Double.NaN
        val outSince = beatScratch[0]
        val outBeat = beatScratch[1]
        if (!beatAt(incomingAnalysis, into.currentPosition / 1000.0)) return Double.NaN
        val rate = activePlan?.incomingPlaybackRate?.takeIf { it > 0 } ?: 1.0
        val period = minOf(outBeat, beatScratch[1] / rate)
        var diff = (beatScratch[0] / rate - outSince) % period
        if (diff > period / 2) diff -= period else if (diff < -period / 2) diff += period
        if (abs(diff) > period * LOCK_MAX_BEATS) return Double.NaN
        return diff * rate
    }

    private fun publishBlend(out: ExoPlayer, into: ExoPlayer, force: Boolean = false) {
        if (!isCrossfading) return
        val playing = out.isPlaying || into.isPlaying
        val last = lastPublishedBlend
        if (!force && last != null && !playing && !last.playing) return

        val sides = listOf(outgoingAnalysis to out, incomingAnalysis to into)
        var beatMs = 0f
        var anchor = 0L
        for ((analysis, player) in sides) {
            if (!beatAt(analysis, player.currentPosition / 1000.0)) continue
            val rate = player.playbackParameters.speed.toDouble().takeIf { it > 0.0 } ?: 1.0
            val sinceBeat = beatScratch[0]
            beatMs = (beatScratch[1] * 1000.0 / rate).toFloat()
            anchor = System.nanoTime() - (sinceBeat / rate * 1e9).toLong()
            break
        }
        if (!force && last != null && last.playing == playing && sameGrid(last, beatMs, anchor)) return
        val newBlend = MixBlend(
            beatMs = beatMs,
            beatAnchorNanos = anchor,
            playing = playing,
        )
        lastPublishedBlend = newBlend
        crossfadeCoordinator?.setMixBlend(newBlend)
    }

    private fun sameGrid(last: MixBlend, beatMs: Float, anchor: Long): Boolean {
        if (beatMs <= 0f || last.beatMs <= 0f) return beatMs <= 0f && last.beatMs <= 0f
        if (abs(beatMs - last.beatMs) > beatMs * TEMPO_TOLERANCE) return false
        val beatNanos = (beatMs * 1_000_000.0).toLong().coerceAtLeast(1L)
        val offset = Math.floorMod(anchor - last.beatAnchorNanos, beatNanos)
        return minOf(offset, beatNanos - offset) <= ANCHOR_TOLERANCE_NANOS
    }

    private fun beatAt(analysis: TrackAnalysis, positionSec: Double): Boolean {
        val fromTempo = if (analysis.bpm > 0.0) 60.0 / analysis.bpm else 0.0
        val interval = analysis.beatInterval
        val nominal = when {
            interval > 0.0 && (fromTempo <= 0.0 || abs(interval / fromTempo - 1.0) < 0.25) -> interval
            fromTempo > 0.0 -> fromTempo
            else -> return false
        }
        val downbeats = analysis.downbeats
        val next = downbeats.binarySearch(positionSec).let { if (it >= 0) it + 1 else -it - 1 }
        val origin: Double
        var beat = nominal
        if (next in 1 until downbeats.size) {
            origin = downbeats[next - 1]
            val bar = downbeats[next] - origin
            val beatsInBar = (bar / nominal).roundToInt()
            if (beatsInBar in 1..8) beat = bar / beatsInBar
        } else {
            origin = if (next >= 1) downbeats[next - 1] else analysis.firstBeat
        }
        if (beat <= 0.0 || !beat.isFinite()) return false
        beatScratch[0] = ((positionSec - origin) % beat + beat) % beat
        beatScratch[1] = beat
        return true
    }

    private fun easePlaybackSpeedBackToNormal(player: ExoPlayer, fromRate: Float) {
        if (abs(fromRate - 1.0f) < 0.005f) {
            player.setPlaybackSpeed(1.0f)
            return
        }
        scope.launch {
            var currentRate = fromRate
            val step = if (fromRate > 1.0f) -0.005f else 0.005f
            while (isActive && abs(currentRate - 1.0f) >= 0.005f) {
                currentRate += step
                player.setPlaybackSpeed(currentRate)
                delay(100)
            }
            player.setPlaybackSpeed(1.0f)
        }
    }

    private fun performMidpointHandoff(expectedNextIndex: Int) {
        val oldActive  = activePlayer ?: return
        val oldStandby = standbyPlayer ?: return
        val session    = mediaSession ?: return

        if (!isCrossfading || currentExpectedIncomingId == null ||
            oldStandby.currentMediaItem?.mediaId != currentExpectedIncomingId ||
            expectedNextIndex !in 0 until oldActive.mediaItemCount ||
            oldStandby.currentMediaItem?.queueEntryId() != oldActive.getMediaItemAt(expectedNextIndex).queueEntryId()
        ) {
            return
        }

        oldActive.removeListener(activePlayerListener)
        oldStandby.removeListener(standbyPlayerListener)

        activeResolveMediaId = oldStandby.currentMediaItem?.mediaId
        oldStandby.addListener(activePlayerListener)
        oldActive.addListener(standbyPlayerListener)

        oldStandby.repeatMode = oldActive.repeatMode
        oldStandby.shuffleModeEnabled = oldActive.shuffleModeEnabled

        // Audio focus is managed centrally by ObsidianPlaybackService; only transfer becoming-noisy.
        oldStandby.setHandleAudioBecomingNoisy(true)
        oldActive.setHandleAudioBecomingNoisy(false)

        onRoleSwapped?.invoke(oldStandby, oldActive)
        if (onSessionPlayerSwitch != null) {
            onSessionPlayerSwitch.invoke(oldStandby)
        } else {
            session.setPlayer(oldStandby)
        }

        // Truncate outgoing player queue at current item to prevent ExoPlayer auto-advancing
        // or triggering end-of-media pause on the incoming track (Obsidian line 1434 parity)
        if (oldActive.mediaItemCount > oldActive.currentMediaItemIndex + 1) {
            oldActive.removeMediaItems(oldActive.currentMediaItemIndex + 1, oldActive.mediaItemCount)
        }
    }

    private fun finishTransition(expectedNextIndex: Int, wasHandedOff: Boolean) {
        val oldActive  = activePlayer ?: return
        val oldStandby = standbyPlayer ?: return

        if (!isCrossfading) return

        if (!wasHandedOff && !isHandedOff) {
            performMidpointHandoff(expectedNextIndex)
        }

        oldActive.pauseAtEndOfMediaItems = false
        oldStandby.pauseAtEndOfMediaItems = false

        activePlayer  = oldStandby
        standbyPlayer = oldActive

        oldStandby.volume = 1f
        oldStandby.playWhenReady = true
        if (oldStandby.playbackState == Player.STATE_READY && !oldStandby.isPlaying) {
            oldStandby.play()
        }

        oldActive.volume = 0f
        oldActive.playWhenReady = false
        oldActive.stop()
        oldActive.clearMediaItems()
        // oldActive.volume MUST remain 0f! Never reset to 1f!

        transitionFilters?.open()
        transitionFilters?.parkEchoes()
        transitionFilters?.setHeadroomTrim(1.0f)

        val previousPlan = activePlan
        activePlan = null
        if (previousPlan != null && previousPlan.incomingPlaybackRate != 1.0) {
            easePlaybackSpeedBackToNormal(oldStandby, previousPlan.incomingPlaybackRate.toFloat())
        }

        isCrossfading = false
        isHandedOff = false
        currentProgress = 0f
        currentExpectedNextIndex = -1
        currentExpectedIncomingId = null
        standbyPrepared = false
        standbyMediaId = null
        standbyPrepareBaseline = null
        standbyPreparedCueMs = 0L
        standbyHoldStartedAtMs = 0L
        pausedAtEndBySentinel = false
        clearStandbyErrorState()
        crossfadeCoordinator?.setTransitionWindow(null)
        crossfadeCoordinator?.setMixBlend(null)
        lastPublishedBlend = null
        nudgeUntil = 0L
        currentRender = Render()
        crossfadeCoordinator?.endCrossfade()

        scheduleStandbyPrepare()
    }

    fun abortCrossfadeInPlace() {
        skipPrepareJob?.cancel()
        skipPrepareJob = null
        pendingManualSkipTargetIndex = -1
        crossfadeJob?.cancel()
        crossfadeJob = null
        cleanupStandbyJob?.cancel()
        cleanupStandbyJob = null

        val wasHandedOff = isHandedOff
        val oldActive = activePlayer
        val oldStandby = standbyPlayer

        currentExpectedNextIndex = -1
        currentExpectedIncomingId = null
        isHandedOff = false
        currentProgress = 0f

        oldActive?.pauseAtEndOfMediaItems = false
        oldStandby?.pauseAtEndOfMediaItems = false

        if (wasHandedOff && oldStandby != null) {
            // Midpoint handoff already assigned MediaSession + active listener + full queue to oldStandby.
            activePlayer = oldStandby
            standbyPlayer = oldActive
            oldStandby.volume = 1f
            oldStandby.setPlaybackSpeed(1f)
            oldStandby.playWhenReady = true
            oldActive?.let {
                it.volume = 0f
                it.playWhenReady = false
                it.stop()
                it.clearMediaItems()
                it.setPlaybackSpeed(1f)
            }
        } else {
            oldActive?.volume = 1f
            oldActive?.setPlaybackSpeed(1f)
            oldStandby?.let {
                it.volume = 0f
                it.playWhenReady = false
                it.stop()
                it.clearMediaItems()
                it.setPlaybackSpeed(1f)
            }
        }

        transitionFilters?.open()
        transitionFilters?.parkEchoes()
        transitionFilters?.setHeadroomTrim(1.0f)

        activePlan = null
        isCrossfading = false
        preparingMediaId = null
        standbyPrepared = false
        standbyMediaId = null
        standbyPrepareBaseline = null
        standbyPreparedCueMs = 0L
        standbyHoldStartedAtMs = 0L
        pausedAtEndBySentinel = false
        clearStandbyErrorState()
        crossfadeCoordinator?.setTransitionWindow(null)
        crossfadeCoordinator?.setMixBlend(null)
        lastPublishedBlend = null
        nudgeUntil = 0L
        currentRender = Render()
        crossfadeCoordinator?.reset()
    }

    fun cancelCrossfade(forceForward: Boolean = false) {
        if (forceForward && isCrossfading) {
            Log.d(TAG, "cancelCrossfade intercepted during crossfade -> enforcing non-reversion law: completing forward")
            completeCrossfadeImmediately()
            return
        }
        abortCrossfadeInPlace()
    }

    enum class HotSwapOutcome {
        SWAPPED,
        ABORTED_NO_ERROR,
        FAILED_STREAM,
        AUDITION_TIMEOUT,
    }

    val isHotSwappingActive: Boolean
        get() = isHotSwapping

    /**
     * Seamlessly hot-swaps the active playing stream with an upgraded media item (e.g. Standard -> Lossless/Hi-Res)
     * using the dual-player architecture.
     */
    suspend fun hotSwapActiveStream(
        upgradedItem: MediaItem,
        mediaId: String
    ): Boolean = hotSwapActiveStreamOutcome(upgradedItem, mediaId) == HotSwapOutcome.SWAPPED

    suspend fun hotSwapActiveStreamOutcome(
        upgradedItem: MediaItem,
        mediaId: String
    ): HotSwapOutcome {
        if (upgradedItem.localConfiguration == null) {
            Log.e(TAG, "hotSwapActiveStream aborted: upgradedItem.localConfiguration is null for $mediaId")
            return HotSwapOutcome.ABORTED_NO_ERROR
        }
        if (suppressedForListenTogether) {
            Log.d(TAG, "hotSwapActiveStream skipped: suppressed for Listen Together room")
            return HotSwapOutcome.ABORTED_NO_ERROR
        }
        if (isCrossfading || isHotSwapping) {
            Log.d(TAG, "hotSwapActiveStream skipped: isCrossfading=$isCrossfading, isHotSwapping=$isHotSwapping")
            return HotSwapOutcome.ABORTED_NO_ERROR
        }
        val active = activePlayer ?: return HotSwapOutcome.ABORTED_NO_ERROR
        val session = mediaSession ?: return HotSwapOutcome.ABORTED_NO_ERROR

        if (active.currentMediaItem?.mediaId != mediaId) {
            Log.d(TAG, "hotSwapActiveStream aborted: active mediaId (${active.currentMediaItem?.mediaId}) != target $mediaId")
            return HotSwapOutcome.ABORTED_NO_ERROR
        }

        val currentUri = active.currentMediaItem?.localConfiguration?.uri?.toString()
        val targetUri = upgradedItem.localConfiguration?.uri?.toString()
        if (currentUri != null && currentUri == targetUri) {
            Log.d(TAG, "hotSwapActiveStream skipped: already playing $targetUri")
            return HotSwapOutcome.ABORTED_NO_ERROR
        }
        val standby = obtainOrCreateStandby() ?: return HotSwapOutcome.ABORTED_NO_ERROR

        val revision = queueRevision
        val originalEntry = active.currentMediaItem?.queueEntryId()
        val currentPos = active.currentPosition
        val duration = active.duration
        val reserveMs = transitionLeadReserveMs()
        if (duration > 0 && duration - currentPos < reserveMs) {
            Log.d(TAG, "hotSwapActiveStream skipped to preserve transition window (${duration - currentPos}ms < ${reserveMs}ms)")
            return HotSwapOutcome.ABORTED_NO_ERROR
        }

        // If AutoMix speed ease is still returning active playback speed to 1.0f, wait briefly so standby matches steady pitch
        var speedWaitMs = 0L
        while (abs(active.playbackParameters.speed - 1.0f) > 0.01f &&
            active.currentMediaItem?.mediaId == mediaId &&
            !isCrossfading &&
            speedWaitMs < 2_500L
        ) {
            delay(50)
            speedWaitMs += 50L
        }
        if (isCrossfading || active.currentMediaItem?.mediaId != mediaId) {
            return HotSwapOutcome.ABORTED_NO_ERROR
        }

        skipPrepareJob?.cancel()
        skipPrepareJob = null
        cleanupStandbyJob?.cancel()
        cleanupStandbyJob = null
        prepareStandbyJob?.cancel()
        prepareStandbyJob = null
        preparingMediaId = null

        isHotSwapping = true
        hotSwapStandbyFailed = false
        QualityUpgrade.beginAudition(mediaId)
        try {
            standbyPrepared = false
            standbyMediaId = mediaId
            resetStandbyIfLoaded(standby)
            standby.playWhenReady = false

            val activeIndex = active.currentMediaItemIndex
            val items = (0 until active.mediaItemCount).map { i ->
                if (i == activeIndex) upgradedItem else active.getMediaItemAt(i)
            }
            standby.repeatMode = active.repeatMode
            standby.shuffleModeEnabled = active.shuffleModeEnabled
            standby.setPlaybackSpeed(active.playbackParameters.speed)
            val standbyOutputBaseline = captureStandbyAudioOutputSnapshot(standby)
            val startPos = active.currentPosition.coerceAtLeast(0L)
            standby.setMediaItems(items, activeIndex, startPos)
            standby.prepare()

            // Reserve tail lead time so AutoMix / Crossfade always prepares the next song smoothly
            val auditionBudgetMs = effectiveHotSwapAuditionBudgetMs(duration, active.currentPosition, reserveMs)
            val maxExtendedBudgetMs = when {
                auditionBudgetMs >= 28_000L -> 40_000L
                auditionBudgetMs >= 18_000L -> 28_000L
                else -> auditionBudgetMs
            }
            val startWait = SystemClock.elapsedRealtime()
            var lastBufferedPos = active.currentPosition.coerceAtLeast(0L)
            var lastProgressAt = startWait
            var isReady = false
            var yieldedForTransition = false
            while (auditionBudgetMs > 0L) {
                val now = SystemClock.elapsedRealtime()
                val bufferedPos = standby.bufferedPosition
                if (bufferedPos > lastBufferedPos + 256L) {
                    lastBufferedPos = bufferedPos
                    lastProgressAt = now
                }
                val hasBufferedProgress = lastBufferedPos > currentPos.coerceAtLeast(0L) + 256L
                if (duration > 0 && duration - active.currentPosition.coerceAtLeast(0L) <= reserveMs - 2_000L) {
                    Log.d(TAG, "Hot-swap yielding cleanly for upcoming transition window on $mediaId")
                    yieldedForTransition = true
                    break
                }
                if (!shouldContinueHotSwapWait(
                        elapsedMs = now - startWait,
                        baseBudgetMs = auditionBudgetMs,
                        maxExtendedBudgetMs = maxExtendedBudgetMs,
                        sinceLastProgressMs = now - lastProgressAt,
                        hasBufferedProgress = hasBufferedProgress,
                    )
                ) {
                    break
                }
                if (revision != queueRevision || active.currentMediaItem?.queueEntryId() != originalEntry) {
                    Log.d(TAG, "Track changed during hot swap audition for $mediaId; aborting")
                    break
                }
                if (hotSwapStandbyFailed || standby.playerError != null) {
                    Log.w(TAG, "Standby player error during hot swap audition for $mediaId: ${standby.playerError?.message ?: "listener error"}")
                    break
                }
                if (standby.playbackState == Player.STATE_READY) {
                    isReady = true
                    break
                }
                delay(20)
            }

            val trackChanged = revision != queueRevision || active.currentMediaItem?.queueEntryId() != originalEntry
            val hadStandbyError = hotSwapStandbyFailed || standby.playerError != null
            val prepareElapsedMs = (SystemClock.elapsedRealtime() - startWait).coerceAtLeast(0L)
            if (!isReady || trackChanged) {
                if (!yieldedForTransition && !trackChanged) {
                    Log.w(
                        TAG,
                        "Hot-swap standby audition unverified for $mediaId " +
                            "(trackChanged=false hadError=$hadStandbyError); retaining active stream cleanly"
                    )
                }
                standby.stop()
                standby.clearMediaItems()
                standbyPrepared = false
                standbyMediaId = null
                return resolveHotSwapAuditionOutcome(
                    trackChangedOrYielded = trackChanged || yieldedForTransition,
                    hadStandbyError = hadStandbyError,
                )
            }

            // Standby is ready! Align paused standby cleanly without triggering a seek-chase loop:
            // on slow-starting 900-2900kbps FLAC/Hi-Res streams, seek once with a small prepare-aware
            // lead so active arrives just as the range request finishes settling.
            val wasPlaying = active.isPlaying || active.playWhenReady
            val standbyDuration = standby.duration
            val outOfRangeForStandby = standbyDuration > 0L && active.currentPosition >= standbyDuration - 2_000L
            if (wasPlaying) {
                val alignmentLeadMs = computeHotSwapAlignmentLeadMs(prepareElapsedMs)
                for (attempt in 0 until 2) {
                    val activeNow = active.currentPosition.coerceAtLeast(0L)
                    val standbyNow = standby.currentPosition.coerceAtLeast(0L)
                    if (outOfRangeForStandby) {
                        if (standbyNow > 500L) {
                            standby.seekTo(activeIndex, 0L)
                        }
                        break
                    }
                    val leadCap = if (active.isPlaying) maxOf(alignmentLeadMs, HOT_SWAP_PAUSE_LEAD_MS * 2) else HOT_SWAP_SEEK_TOLERANCE_MS
                    if (standbyNow in (activeNow - HOT_SWAP_SEEK_TOLERANCE_MS)..(activeNow + leadCap)) {
                        break
                    }
                    val effectiveCap = listOf(duration, standbyDuration).filter { it > 0L }.minOrNull() ?: 0L
                    val seekTarget = (activeNow + if (active.isPlaying) alignmentLeadMs else 0L).let { raw ->
                        if (effectiveCap > 0L) raw.coerceAtMost((effectiveCap - 1000L).coerceAtLeast(0L)) else raw
                    }
                    val isCachedAhead = standby.bufferedPosition >= seekTarget + HOT_SWAP_SEEK_TOLERANCE_MS
                    standby.seekTo(activeIndex, seekTarget)
                    val settleStart = SystemClock.elapsedRealtime()
                    var lastSettleBufferedPos = if (isCachedAhead) standby.bufferedPosition else seekTarget
                    var lastSettleProgressAt = settleStart
                    var settleYielded = false
                    while (
                        active.currentMediaItem?.mediaId == mediaId &&
                        !hotSwapStandbyFailed &&
                        standby.playerError == null &&
                        standby.playbackState != Player.STATE_READY &&
                        standby.playbackState != Player.STATE_IDLE
                    ) {
                        val now = SystemClock.elapsedRealtime()
                        if (duration > 0 && duration - active.currentPosition.coerceAtLeast(0L) <= reserveMs - 2_000L) {
                            settleYielded = true
                            break
                        }
                        val bufPos = standby.bufferedPosition
                        if (bufPos > lastSettleBufferedPos + 256L) {
                            lastSettleBufferedPos = bufPos
                            lastSettleProgressAt = now
                        }
                        val hasSettleProgress = lastSettleBufferedPos > seekTarget + 256L
                        if (!shouldContinueHotSwapSettleWait(
                                elapsedMs = now - settleStart,
                                baseSettleMs = HOT_SWAP_ALIGN_BASE_SETTLE_MS,
                                maxSettleMs = HOT_SWAP_ALIGN_MAX_SETTLE_MS,
                                sinceLastProgressMs = now - lastSettleProgressAt,
                                hasBufferedProgress = hasSettleProgress,
                            )
                        ) {
                            break
                        }
                        delay(20)
                    }
                    if (settleYielded) {
                        Log.d(TAG, "Hot-swap alignment yielded for upcoming transition window on $mediaId")
                        standby.stop()
                        standby.clearMediaItems()
                        standbyPrepared = false
                        standbyMediaId = null
                        return HotSwapOutcome.ABORTED_NO_ERROR
                    }
                    val settleDurationMs = SystemClock.elapsedRealtime() - settleStart
                    val driftedAfterSettle = active.currentPosition.coerceAtLeast(0L) - standby.currentPosition.coerceAtLeast(0L)
                    // Avoid chasing a slow range request with repeated seeks while it just finished settling.
                    if (standby.playbackState != Player.STATE_READY ||
                        (attempt == 0 && (settleDurationMs > 2_500L && driftedAfterSettle <= HOT_SWAP_MAX_ACCEPTABLE_DRIFT_AFTER_SLOW_SETTLE_MS))
                    ) {
                        break
                    }
                }

                // If paused standby sits slightly ahead, wait until active reaches it before unpausing.
                if (!outOfRangeForStandby) {
                    val catchupWindowMs = if (alignmentLeadMs > HOT_SWAP_PAUSE_LEAD_MS * 2) {
                        (alignmentLeadMs + 500L).coerceAtMost(3_000L)
                    } else {
                        260L
                    }
                    val catchupDeadline = SystemClock.elapsedRealtime() + catchupWindowMs
                    while (
                        active.isPlaying &&
                        active.currentMediaItem?.mediaId == mediaId &&
                        standby.playbackState == Player.STATE_READY &&
                        standby.currentPosition - active.currentPosition > HOT_SWAP_SEEK_TOLERANCE_MS &&
                        SystemClock.elapsedRealtime() < catchupDeadline
                    ) {
                        delay(5)
                    }
                }

                val trackChangedAlign = active.currentMediaItem?.mediaId != mediaId
                if (trackChangedAlign || hotSwapStandbyFailed || standby.playerError != null) {
                    Log.w(TAG, "Standby became invalid during alignment for $mediaId (trackChanged=$trackChangedAlign); aborting hot-swap cleanly")
                    standby.stop()
                    standby.clearMediaItems()
                    standbyPrepared = false
                    standbyMediaId = null
                    return resolveHotSwapAbortOutcome(trackChangedAlign)
                }

                standby.playWhenReady = true
                standby.play()
                val startStandbyPos = standby.currentPosition.coerceAtLeast(0L)
                val gateStart = SystemClock.elapsedRealtime()
                var lastGateBufferedPos = standby.bufferedPosition.coerceAtLeast(startStandbyPos)
                var lastGateProgressAt = gateStart
                var standbyReadiness = StandbyReadiness.CLOCK_NOT_ADVANCING
                var standbySnap = standbyOutputBaseline
                var gateYielded = false
                while (
                    standby.playbackState != Player.STATE_IDLE &&
                    !hotSwapStandbyFailed &&
                    standby.playerError == null &&
                    active.currentMediaItem?.mediaId == mediaId
                ) {
                    val now = SystemClock.elapsedRealtime()
                    if (duration > 0 && duration - active.currentPosition.coerceAtLeast(0L) <= reserveMs - 2_000L) {
                        gateYielded = true
                        break
                    }
                    val bufPos = standby.bufferedPosition
                    if (bufPos > lastGateBufferedPos + 256L) {
                        lastGateBufferedPos = bufPos
                        lastGateProgressAt = now
                    }
                    val hasGateBufferedProgress = lastGateBufferedPos > startStandbyPos + 256L
                    val readyAndPlaying = standby.playbackState == Player.STATE_READY && standby.isPlaying
                    val progressed = standby.currentPosition.coerceAtLeast(0L) - startStandbyPos >= 25L
                    standbySnap = captureStandbyAudioOutputSnapshot(standby)
                    standbyReadiness = evaluateHotSwapStandbyReadiness(
                        readyAndPlaying = readyAndPlaying,
                        posDeltaMs = standby.currentPosition.coerceAtLeast(0L) - startStandbyPos,
                        baseline = standbyOutputBaseline,
                        current = standbySnap,
                        enforcePipelineCounters = audioOutputSnapshotProvider != null,
                    )
                    if (progressed && standbyReadiness == StandbyReadiness.READY) {
                        break
                    }
                    val bufferingWithVerifiedAudio = standby.playbackState == Player.STATE_BUFFERING &&
                        hasSelectedSupportedAudioTrack(standbySnap.selectedAudioTracks) &&
                        standbySnap.audioInputFormatChangedCount > standbyOutputBaseline.audioInputFormatChangedCount &&
                        standbySnap.sinkConfigureCount > standbyOutputBaseline.sinkConfigureCount &&
                        standbySnap.sinkBuffersReceived > standbyOutputBaseline.sinkBuffersReceived
                    if (!shouldContinueHotSwapReadinessWait(
                            elapsedMs = now - gateStart,
                            baseGateMs = HOT_SWAP_AUDIO_OUTPUT_GATE_MS,
                            maxExtendedGateMs = HOT_SWAP_AUDIO_OUTPUT_MAX_BUFFER_WAIT_MS,
                            isBufferingWithVerifiedAudio = bufferingWithVerifiedAudio,
                            hasBufferedProgress = hasGateBufferedProgress,
                            sinceLastProgressMs = now - lastGateProgressAt,
                        )
                    ) {
                        break
                    }
                    delay(15)
                }
                if (gateYielded) {
                    Log.d(TAG, "Hot-swap audio-output gate yielded cleanly for transition window on $mediaId")
                    standby.stop()
                    standby.clearMediaItems()
                    standbyPrepared = false
                    standbyMediaId = null
                    return HotSwapOutcome.ABORTED_NO_ERROR
                }
                // Never fade out or destroy the active stream until the standby stream has proven
                // it has a selected, supported audio track AND is actually pushing decoded PCM
                // buffers into AudioSink (not just advancing ExoPlayer's silent internal clock).
                if (standbyReadiness != StandbyReadiness.READY || hotSwapStandbyFailed || standby.playerError != null ||
                    active.currentMediaItem?.mediaId != mediaId
                ) {
                    val trackChangedRun = active.currentMediaItem?.mediaId != mediaId
                    val hadError = hotSwapStandbyFailed || standby.playerError != null
                    val outcome = resolveHotSwapGateFailureOutcome(
                        readiness = standbyReadiness,
                        playbackState = standby.playbackState,
                        hasSelectedSupportedAudioTrack = hasSelectedSupportedAudioTrack(standbySnap.selectedAudioTracks),
                        hadError = hadError,
                        trackChanged = trackChangedRun,
                    )
                    Log.w(
                        TAG,
                        "Hot-swap standby failed audio-output gate for $mediaId " +
                            "(reason=$standbyReadiness outcome=$outcome state=${standby.playbackState} isPlaying=${standby.isPlaying} " +
                            "posDelta=${standby.currentPosition - startStandbyPos}ms " +
                            "inFmtDelta=${standbySnap.audioInputFormatChangedCount - standbyOutputBaseline.audioInputFormatChangedCount} " +
                            "sinkCfgDelta=${standbySnap.sinkConfigureCount - standbyOutputBaseline.sinkConfigureCount} " +
                            "sinkBufDelta=${standbySnap.sinkBuffersReceived - standbyOutputBaseline.sinkBuffersReceived} " +
                            "tracks=${formatAudioTrackSummaries(standbySnap.selectedAudioTracks)} " +
                            "trackChanged=$trackChangedRun); keeping active stream playing"
                    )
                    standby.stop()
                    standby.clearMediaItems()
                    standbyPrepared = false
                    standbyMediaId = null
                    return outcome
                }
            } else {
                val latestPos = active.currentPosition.coerceAtLeast(0L)
                if (shouldSeekHotSwapAlignment(standby.currentPosition, latestPos)) {
                    standby.seekTo(activeIndex, latestPos)
                    val settleDeadline = SystemClock.elapsedRealtime() + 700L
                    while (
                        standby.playbackState != Player.STATE_READY &&
                        active.currentMediaItem?.mediaId == mediaId &&
                        !hotSwapStandbyFailed &&
                        standby.playerError == null &&
                        SystemClock.elapsedRealtime() < settleDeadline
                    ) {
                        delay(10)
                    }
                }
                val pausedTracks = captureStandbyAudioOutputSnapshot(standby).selectedAudioTracks
                if (!hasSelectedSupportedAudioTrack(pausedTracks)) {
                    Log.w(
                        TAG,
                        "Paused hot-swap standby has no selected supported audio track for $mediaId " +
                            "(tracks=${formatAudioTrackSummaries(pausedTracks)}); keeping active stream"
                    )
                    standby.stop()
                    standby.clearMediaItems()
                    standbyPrepared = false
                    standbyMediaId = null
                    return HotSwapOutcome.FAILED_STREAM
                }
            }

            // Re-verify supported audio track right before lowering active.volume.
            val preFadeSnap = captureStandbyAudioOutputSnapshot(standby)
            if (wasPlaying && !hasSelectedSupportedAudioTrack(preFadeSnap.selectedAudioTracks)) {
                Log.w(
                    TAG,
                    "Standby lost selected supported audio track before fade for $mediaId " +
                        "(tracks=${formatAudioTrackSummaries(preFadeSnap.selectedAudioTracks)}); aborting cleanly"
                )
                standby.stop()
                standby.clearMediaItems()
                standbyPrepared = false
                standbyMediaId = null
                return HotSwapOutcome.FAILED_STREAM
            }

            val postSwapBaselineBuffers = preFadeSnap.sinkBuffersReceived

            // Crisp 65ms equal-power de-click handoff once phase-aligned (eliminates 550ms double-beat echo)
            val swapCrossfadeMs = HOT_SWAP_CROSSFADE_MS
            val fadeStart = SystemClock.elapsedRealtime()
            val rawActiveVol = active.volume.coerceIn(0f, 1f)
            // Never carry a stuck low/zero transition volume onto the upgraded stream.
            val initialVol = if (rawActiveVol > 0.05f) rawActiveVol else 1.0f
            if (wasPlaying && initialVol > 0.01f) {
                var lastOut = -1f
                var lastIn = -1f
                transitionFilters?.setHeadroomTrim(1f)
                while (true) {
                    if (hotSwapStandbyFailed || standby.playerError != null ||
                        standby.playbackState == Player.STATE_IDLE
                    ) {
                        Log.w(TAG, "Standby dropped during hot-swap crossfade for $mediaId; restoring active stream")
                        active.volume = initialVol
                        standby.volume = 0f
                        standby.stop()
                        standby.clearMediaItems()
                        standbyPrepared = false
                        standbyMediaId = null
                        return HotSwapOutcome.FAILED_STREAM
                    }
                    val elapsed = SystemClock.elapsedRealtime() - fadeStart
                    val progress = (elapsed.toFloat() / swapCrossfadeMs).coerceIn(0f, 1f)
                    val inGain = sin(progress * (PI / 2.0)).toFloat()
                    val outGain = cos(progress * (PI / 2.0)).toFloat()
                    val (outVol, inVol) = normalizeConcurrentVolumes(
                        outGain * initialVol,
                        inGain * initialVol
                    )
                    if (shouldEmitVolumeUpdate(lastOut, outVol)) {
                        active.volume = outVol
                        lastOut = outVol
                    }
                    if (shouldEmitVolumeUpdate(lastIn, inVol)) {
                        standby.volume = inVol
                        lastIn = inVol
                    }
                    if (progress >= 1f) break
                    delay(HOT_SWAP_VOLUME_TICK_MS)
                }
            }
            if (revision != queueRevision || active.currentMediaItem?.queueEntryId() != originalEntry) {
                active.volume = initialVol
                stopAndClearStandby()
                return HotSwapOutcome.ABORTED_NO_ERROR
            }
            active.volume = 0f
            standby.volume = initialVol
            transitionFilters?.setHeadroomTrim(1f)

            // Role swap
            val oldActive = active
            val oldStandby = standby

            oldActive.removeListener(activePlayerListener)
            oldStandby.removeListener(standbyPlayerListener)

            activeResolveMediaId = oldStandby.currentMediaItem?.mediaId
            oldStandby.addListener(activePlayerListener)
            oldActive.addListener(standbyPlayerListener)

            oldStandby.repeatMode = oldActive.repeatMode
            oldStandby.shuffleModeEnabled = oldActive.shuffleModeEnabled

            // Audio focus is managed centrally by ObsidianPlaybackService; only transfer becoming-noisy.
            oldActive.setHandleAudioBecomingNoisy(false)
            oldStandby.setHandleAudioBecomingNoisy(true)

            activePlayer = oldStandby
            standbyPlayer = oldActive

            // Follow the user's live intent: a quality upgrade must never start paused playback,
            // including a pause pressed while the upgraded stream was still buffering or crossfading.
            val keepPlaying = oldActive.playWhenReady
            oldStandby.playWhenReady = keepPlaying
            if (keepPlaying && oldStandby.playbackState == Player.STATE_READY && !oldStandby.isPlaying) {
                oldStandby.play()
            }
            oldStandby.volume = initialVol

            if (onSessionPlayerSwitch != null) {
                onSessionPlayerSwitch.invoke(oldStandby)
            } else {
                session.setPlayer(oldStandby)
            }
            onRoleSwapped?.invoke(oldStandby, oldActive)

            Log.i(
                TAG,
                "Hot-swap handoff $mediaId: state=${oldStandby.playbackState} isPlaying=${oldStandby.isPlaying} " +
                    "pwr=${oldStandby.playWhenReady} pos=${oldStandby.currentPosition} vol=${oldStandby.volume} " +
                    "session=${oldStandby.audioSessionId} err=${oldStandby.playerError?.message}"
            )

            // Post-swap watchdog: keep oldActive paused in memory until oldStandby proves it keeps
            // advancing after taking audio focus and MediaSession ownership. If oldStandby stalls
            // or drops silent (e.g. broken provider stream or focus drop), roll back automatically.
            if (keepPlaying) {
                val postSwapStartPos = oldStandby.currentPosition.coerceAtLeast(0L)
                val watchdogDeadline = SystemClock.elapsedRealtime() + HOT_SWAP_POST_WATCHDOG_MS
                var postSwapHealthy = false
                var userCancelled = false
                var latestPostSwapSnap = preFadeSnap
                while (SystemClock.elapsedRealtime() < watchdogDeadline) {
                    if (activePlayer !== oldStandby ||
                        oldStandby.currentMediaItem?.queueEntryId() != originalEntry ||
                        !oldStandby.playWhenReady
                    ) {
                        userCancelled = true
                        break
                    }
                    if (oldStandby.playerError != null || oldStandby.playbackState == Player.STATE_IDLE) {
                        break
                    }
                    latestPostSwapSnap = captureStandbyAudioOutputSnapshot(oldStandby)
                    val delta = oldStandby.currentPosition.coerceAtLeast(0L) - postSwapStartPos
                    val buffersDelta = latestPostSwapSnap.sinkBuffersReceived - postSwapBaselineBuffers
                    val trackSupported = hasSelectedSupportedAudioTrack(latestPostSwapSnap.selectedAudioTracks)
                    if (isHotSwapHealthyAfterHandoff(
                            playbackState = oldStandby.playbackState,
                            isPlaying = oldStandby.isPlaying,
                            posDeltaMs = delta,
                            hasSelectedSupportedAudioTrack = trackSupported,
                            buffersDelta = if (audioOutputSnapshotProvider != null) buffersDelta else 1L,
                        )
                    ) {
                        postSwapHealthy = true
                        break
                    }
                    delay(40)
                }

                if (!userCancelled && !postSwapHealthy) {
                    val resumePos = maxOf(oldActive.currentPosition.coerceAtLeast(0L), oldStandby.currentPosition.coerceAtLeast(0L))
                    Log.w(
                        TAG,
                        "Hot-swap watchdog rollback for $mediaId: state=${oldStandby.playbackState} " +
                            "isPlaying=${oldStandby.isPlaying} pwr=${oldStandby.playWhenReady} " +
                            "posDelta=${oldStandby.currentPosition - postSwapStartPos}ms " +
                            "bufDelta=${latestPostSwapSnap.sinkBuffersReceived - postSwapBaselineBuffers} " +
                            "tracks=${formatAudioTrackSummaries(latestPostSwapSnap.selectedAudioTracks)} " +
                            "vol=${oldStandby.volume} session=${oldStandby.audioSessionId} " +
                            "err=${oldStandby.playerError?.message}; restoring previous stream at ${resumePos}ms"
                    )
                    // Roll back player roles cleanly to oldActive
                    oldStandby.removeListener(activePlayerListener)
                    oldActive.removeListener(standbyPlayerListener)
                    activeResolveMediaId = oldActive.currentMediaItem?.mediaId
                    oldActive.addListener(activePlayerListener)
                    oldStandby.addListener(standbyPlayerListener)

                    oldStandby.setHandleAudioBecomingNoisy(false)
                    oldStandby.playWhenReady = false
                    oldStandby.volume = 0f

                    oldActive.setHandleAudioBecomingNoisy(true)
                    oldActive.volume = initialVol
                    activePlayer = oldActive
                    standbyPlayer = oldStandby
                    if (resumePos > 0L) {
                        oldActive.seekTo(resumePos)
                    }
                    oldActive.playWhenReady = true
                    oldActive.play()
                    if (onSessionPlayerSwitch != null) {
                        onSessionPlayerSwitch.invoke(oldActive)
                    } else {
                        session.setPlayer(oldActive)
                    }
                    onRoleSwapped?.invoke(oldActive, oldStandby)

                    oldStandby.stop()
                    oldStandby.clearMediaItems()
                    oldStandby.setPlaybackSpeed(1f)
                    standbyPrepared = false
                    standbyMediaId = null
                    return HotSwapOutcome.FAILED_STREAM
                }
            }

            oldActive.playWhenReady = false
            oldActive.stop()
            oldActive.clearMediaItems()
            oldActive.setPlaybackSpeed(1f)
            oldActive.volume = 0f

            standbyPrepared = false
            standbyMediaId = null
            Log.i(TAG, "Hot-swap succeeded for $mediaId to upgraded stream at ${oldStandby.currentPosition}ms")
            return HotSwapOutcome.SWAPPED
        } catch (ce: kotlinx.coroutines.CancellationException) {
            // Never leave the active player muted/attenuated if hot-swap cancels mid-fade.
            if (activePlayer === active && active.volume < 0.99f) {
                active.volume = 1f
            }
            standby.volume = 0f
            standby.stop()
            standby.clearMediaItems()
            standbyPrepared = false
            standbyMediaId = null
            throw ce
        } catch (e: Throwable) {
            if (activePlayer === active && active.volume < 0.99f) {
                active.volume = 1f
            }
            Log.e(TAG, "hotSwapActiveStream failed safely for $mediaId: ${e.message}", e)
            return if (activePlayer?.currentMediaItem?.mediaId != mediaId) {
                HotSwapOutcome.ABORTED_NO_ERROR
            } else {
                HotSwapOutcome.FAILED_STREAM
            }
        } finally {
            QualityUpgrade.endAudition(mediaId)
            hotSwapStandbyFailed = false
            isHotSwapping = false
            scheduleStandbyPrepare()
        }
    }

    data class AudioTrackSummary(
        val isSelected: Boolean,
        val isSupported: Boolean,
        val mimeType: String? = null,
        val codecs: String? = null,
        val sampleRateHz: Int = -1,
        val channelCount: Int = -1,
    )

    data class StandbyAudioOutputSnapshot(
        val audioInputFormatChangedCount: Long = 0L,
        val sinkConfigureCount: Long = 0L,
        val sinkBuffersReceived: Long = 0L,
        val configuredMimeType: String? = null,
        val selectedAudioTracks: List<AudioTrackSummary> = emptyList(),
    )

    internal enum class StandbyReadiness {
        READY,
        CLOCK_NOT_ADVANCING,
        NO_SUPPORTED_AUDIO_TRACK,
        NO_AUDIO_INPUT_FORMAT,
        SINK_NOT_CONFIGURED,
        NO_DECODED_PCM_BUFFERS,
    }

    private fun captureStandbyAudioOutputSnapshot(player: ExoPlayer): StandbyAudioOutputSnapshot {
        val provided = audioOutputSnapshotProvider?.invoke(player)
        if (provided != null) {
            return if (provided.selectedAudioTracks.isNotEmpty()) {
                provided
            } else {
                provided.copy(selectedAudioTracks = extractAudioTrackSummaries(player))
            }
        }
        return StandbyAudioOutputSnapshot(
            selectedAudioTracks = extractAudioTrackSummaries(player),
        )
    }

    internal enum class PreviousAction {
        RESTART_CURRENT,
        SEEK_PREVIOUS,
    }

    companion object {
        @Volatile
        var suppressedForListenTogether: Boolean = false

        internal const val HOT_SWAP_AUDIO_OUTPUT_GATE_MS = 1_800L
        internal const val HOT_SWAP_AUDIO_OUTPUT_BUFFER_GRACE_MS = 4_000L
        internal const val HOT_SWAP_AUDIO_OUTPUT_MAX_BUFFER_WAIT_MS = 16_000L
        internal const val HOT_SWAP_ALIGN_BASE_SETTLE_MS = 3_500L
        internal const val HOT_SWAP_ALIGN_MAX_SETTLE_MS = 14_000L
        internal const val HOT_SWAP_MAX_ACCEPTABLE_DRIFT_AFTER_SLOW_SETTLE_MS = 3_500L
        internal const val CROSSFADE_AUDIO_OUTPUT_GATE_MS = 1_500L
        internal const val STANDBY_UNSUPPORTED_COOLDOWN_MS = 60_000L
        internal const val HOT_SWAP_POST_WATCHDOG_MS = 1_600L
        internal const val HOT_SWAP_POST_ADVANCE_MS = 150L

        internal fun computeHotSwapAlignmentLeadMs(prepareElapsedMs: Long): Long =
            (HOT_SWAP_PAUSE_LEAD_MS + (prepareElapsedMs.coerceAtLeast(0L) / 6L))
                .coerceIn(HOT_SWAP_PAUSE_LEAD_MS, 2_500L)

        internal fun shouldContinueHotSwapSettleWait(
            elapsedMs: Long,
            baseSettleMs: Long = HOT_SWAP_ALIGN_BASE_SETTLE_MS,
            maxSettleMs: Long = HOT_SWAP_ALIGN_MAX_SETTLE_MS,
            sinceLastProgressMs: Long,
            hasBufferedProgress: Boolean,
            stallToleranceMs: Long = HOT_SWAP_PROGRESS_STALL_TOLERANCE_MS,
        ): Boolean = when {
            elapsedMs < baseSettleMs -> true
            elapsedMs >= maxSettleMs -> false
            hasBufferedProgress && sinceLastProgressMs <= stallToleranceMs -> true
            else -> false
        }

        internal fun shouldContinueHotSwapReadinessWait(
            elapsedMs: Long,
            baseGateMs: Long = HOT_SWAP_AUDIO_OUTPUT_GATE_MS,
            maxExtendedGateMs: Long = HOT_SWAP_AUDIO_OUTPUT_MAX_BUFFER_WAIT_MS,
            isBufferingWithVerifiedAudio: Boolean,
            hasBufferedProgress: Boolean,
            sinceLastProgressMs: Long,
            stallToleranceMs: Long = HOT_SWAP_PROGRESS_STALL_TOLERANCE_MS,
        ): Boolean = when {
            elapsedMs < baseGateMs -> true
            elapsedMs >= maxExtendedGateMs -> false
            isBufferingWithVerifiedAudio && hasBufferedProgress && sinceLastProgressMs <= stallToleranceMs -> true
            else -> false
        }

        internal fun resolveHotSwapGateFailureOutcome(
            readiness: StandbyReadiness,
            playbackState: Int,
            hasSelectedSupportedAudioTrack: Boolean,
            hadError: Boolean,
            trackChanged: Boolean,
        ): HotSwapOutcome = when {
            trackChanged -> HotSwapOutcome.ABORTED_NO_ERROR
            !hadError &&
                hasSelectedSupportedAudioTrack &&
                playbackState == Player.STATE_BUFFERING &&
                readiness == StandbyReadiness.CLOCK_NOT_ADVANCING -> HotSwapOutcome.AUDITION_TIMEOUT
            else -> HotSwapOutcome.FAILED_STREAM
        }

        internal fun resolveStandbyManifestMime(
            itemMimeType: String?,
            itemUri: String?,
            isFallbackToYouTube: Boolean,
            forcedUpgradeUrl: String?,
            isCachedHlsStream: Boolean,
        ): String? {
            if (forcedUpgradeUrl != null) {
                return StreamContainer.manifestMimeOf(forcedUpgradeUrl)
            }
            val uriIsUpgrade = itemUri?.contains("${QualityUpgrade.MARKER}=") == true ||
                itemUri?.contains("q=hifi") == true
            if (uriIsUpgrade) {
                return null
            }
            if (itemMimeType != null) {
                return itemMimeType
            }
            return if (isCachedHlsStream) androidx.media3.common.MimeTypes.APPLICATION_M3U8 else null
        }

        internal fun extractAudioTrackSummaries(player: Player): List<AudioTrackSummary> = try {
            val out = ArrayList<AudioTrackSummary>()
            for (group in player.currentTracks.groups) {
                if (group.type != C.TRACK_TYPE_AUDIO) continue
                for (trackIndex in 0 until group.length) {
                    val fmt = group.getTrackFormat(trackIndex)
                    out.add(
                        AudioTrackSummary(
                            isSelected = group.isSelected && group.isTrackSelected(trackIndex),
                            isSupported = group.isTrackSupported(trackIndex),
                            mimeType = fmt.sampleMimeType,
                            codecs = fmt.codecs,
                            sampleRateHz = fmt.sampleRate,
                            channelCount = fmt.channelCount,
                        ),
                    )
                }
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }

        internal fun formatAudioTrackSummaries(tracks: List<AudioTrackSummary>): String {
            if (tracks.isEmpty()) return "none"
            return tracks.joinToString(separator = ",") {
                "${it.mimeType ?: "?"}(sel=${it.isSelected},sup=${it.isSupported},sr=${it.sampleRateHz},ch=${it.channelCount})"
            }
        }

        internal fun hasSelectedSupportedAudioTrack(tracks: List<AudioTrackSummary>): Boolean =
            tracks.any { it.isSelected && it.isSupported }

        internal fun hasStandbyAudioOutput(
            baseline: StandbyAudioOutputSnapshot,
            current: StandbyAudioOutputSnapshot,
        ): Boolean =
            hasSelectedSupportedAudioTrack(current.selectedAudioTracks) &&
                current.audioInputFormatChangedCount > baseline.audioInputFormatChangedCount &&
                current.sinkConfigureCount > baseline.sinkConfigureCount &&
                current.sinkBuffersReceived > baseline.sinkBuffersReceived

        internal fun evaluateHotSwapStandbyReadiness(
            readyAndPlaying: Boolean,
            posDeltaMs: Long,
            baseline: StandbyAudioOutputSnapshot,
            current: StandbyAudioOutputSnapshot,
            enforcePipelineCounters: Boolean = true,
        ): StandbyReadiness = when {
            !readyAndPlaying || posDeltaMs < 25L -> StandbyReadiness.CLOCK_NOT_ADVANCING
            !hasSelectedSupportedAudioTrack(current.selectedAudioTracks) -> StandbyReadiness.NO_SUPPORTED_AUDIO_TRACK
            enforcePipelineCounters && current.audioInputFormatChangedCount <= baseline.audioInputFormatChangedCount ->
                StandbyReadiness.NO_AUDIO_INPUT_FORMAT
            enforcePipelineCounters && current.sinkConfigureCount <= baseline.sinkConfigureCount ->
                StandbyReadiness.SINK_NOT_CONFIGURED
            enforcePipelineCounters && current.sinkBuffersReceived <= baseline.sinkBuffersReceived ->
                StandbyReadiness.NO_DECODED_PCM_BUFFERS
            else -> StandbyReadiness.READY
        }

        internal fun isHotSwapHealthyAfterHandoff(
            playbackState: Int,
            isPlaying: Boolean,
            posDeltaMs: Long,
        ): Boolean =
            playbackState == Player.STATE_READY &&
                isPlaying &&
                posDeltaMs >= HOT_SWAP_POST_ADVANCE_MS

        internal fun isHotSwapHealthyAfterHandoff(
            playbackState: Int,
            isPlaying: Boolean,
            posDeltaMs: Long,
            hasSelectedSupportedAudioTrack: Boolean,
            buffersDelta: Long,
        ): Boolean =
            isHotSwapHealthyAfterHandoff(playbackState, isPlaying, posDeltaMs) &&
                hasSelectedSupportedAudioTrack &&
                buffersDelta > 0L

        internal fun markerDelayMs(distanceMs: Long, speed: Float): Long =
            (distanceMs / speed.coerceAtLeast(0.1f)).toLong().coerceIn(1L, 250L)

        internal fun canStartAtMarker(
            plan: AutomixPlan, position: Long, playWhenReady: Boolean, naturalEnd: Boolean,
            standbyReady: Boolean, nextId: String, standbyId: String?
        ): Boolean = !plan.blocked && standbyReady && nextId == standbyId &&
            (naturalEnd || (playWhenReady && position >= plan.transitionStartMs))

        internal fun resolveHotSwapAbortOutcome(trackChanged: Boolean): HotSwapOutcome =
            if (trackChanged) HotSwapOutcome.ABORTED_NO_ERROR else HotSwapOutcome.FAILED_STREAM

        internal fun resolveHotSwapAuditionOutcome(
            trackChangedOrYielded: Boolean,
            hadStandbyError: Boolean,
        ): HotSwapOutcome = when {
            trackChangedOrYielded -> HotSwapOutcome.ABORTED_NO_ERROR
            hadStandbyError -> HotSwapOutcome.FAILED_STREAM
            else -> HotSwapOutcome.AUDITION_TIMEOUT
        }

        internal fun effectiveHotSwapReserveMs(
            isTransitionEnabled: Boolean,
            isAutomix: Boolean,
            crossfadeDurationSec: Int,
            automixTransitionSec: Int,
            automixAnalysisEnabled: Boolean,
        ): Long {
            if (!isTransitionEnabled) return 12_000L
            val fadeWindowMs = if (isAutomix) {
                if (automixAnalysisEnabled) 18_000L else (automixTransitionSec.coerceIn(5, 30) * 1000L)
            } else {
                (crossfadeDurationSec.coerceIn(1, 12) * 1000L)
            }
            return maxOf(16_000L, fadeWindowMs + 6_000L)
        }

        internal fun effectiveHotSwapAuditionBudgetMs(
            durationMs: Long,
            currentPosMs: Long,
            reserveMs: Long,
        ): Long {
            val base = hotSwapAuditionTimeoutMs(durationMs, currentPosMs)
            if (durationMs <= 0L) return base
            val remaining = (durationMs - currentPosMs.coerceAtLeast(0L)).coerceAtLeast(0L)
            if (remaining <= reserveMs) return 0L
            return minOf(base, (remaining - reserveMs + 3_000L).coerceAtLeast(3_000L))
        }

        internal fun shouldManageStandbyDuringPlayback(
            isCrossfading: Boolean,
            isHotSwapping: Boolean,
        ): Boolean = !isCrossfading && !isHotSwapping
        const val FILTER_ENTRY_HZ = 7_000.0
        const val FILTER_FLOOR_HZ = 300.0
        const val BASS_SWAP_HZ = 200.0
        const val BASS_SWAP_WIDTH = 0.10
        const val SWAP_BEATS = 0.5
        const val FILTER_BASS_SWAP_AT = 0.5
        const val FILTER_FALL_SHAPE = 1.6f
        const val FILTER_RISE_SHAPE = 0.8f
        const val FALLBACK_HANDOFF_ENTRY_HZ = 900.0
        const val FALLBACK_HANDOFF_FLOOR_HZ = 1_600.0
        const val FALLBACK_HANDOFF_SHAPE = 0.8
        const val VOCAL_SAFE_ENTRY_HIGH_PASS_HZ = 2_400.0
        const val VOCAL_SAFE_ENTRY_OPEN_BY = 0.78

        internal const val HOT_SWAP_NO_PROGRESS_CUTOFF_MS = 22_000L
        internal const val HOT_SWAP_PROGRESS_STALL_TOLERANCE_MS = 8_000L

        internal fun hotSwapAuditionTimeoutMs(durationMs: Long, currentPosMs: Long): Long {
            if (durationMs <= 0L) return 28_000L
            val remainingMs = (durationMs - currentPosMs.coerceAtLeast(0L)).coerceAtLeast(0L)
            return when {
                remainingMs >= 45_000L -> 28_000L
                remainingMs >= 30_000L -> 18_000L
                remainingMs >= 22_000L -> 10_000L
                else -> (remainingMs - 5_000L).coerceIn(3_500L, 7_000L)
            }
        }

        internal fun shouldContinueHotSwapWait(
            elapsedMs: Long,
            baseBudgetMs: Long,
            maxExtendedBudgetMs: Long,
            sinceLastProgressMs: Long,
            hasBufferedProgress: Boolean,
        ): Boolean {
            if (elapsedMs < baseBudgetMs) {
                // Only bail early on truly dead sockets that buffer zero bytes past 22s,
                // giving slow-starting 900-2900 kbps FLAC/ALAC streams from any addon time to start.
                if (!hasBufferedProgress &&
                    elapsedMs >= HOT_SWAP_NO_PROGRESS_CUTOFF_MS &&
                    baseBudgetMs > HOT_SWAP_NO_PROGRESS_CUTOFF_MS
                ) return false
                return true
            }
            return elapsedMs < maxExtendedBudgetMs &&
                hasBufferedProgress &&
                sinceLastProgressMs <= HOT_SWAP_PROGRESS_STALL_TOLERANCE_MS
        }
        const val VOCAL_SAFE_EXIT_SHAPE = 0.55
        const val VOCAL_SAFE_RISE_SHAPE = 1.65f
        const val VOCAL_SAFE_FALL_SHAPE = 0.65f
        const val ECHO_RIDE_RISE_SHAPE = 0.7f
        const val ECHO_RIDE_FALL_SHAPE = 1.35f
        const val ECHO_KILL_BEATS = 0.25
        const val ECHO_LEVEL = 0.5f
        const val ECHO_DECAY = 0.4f
        const val LOCK_START_MS = 300L
        const val LOCK_SAMPLES = 5
        const val LOCK_DEADBAND_SECONDS = 0.008
        const val LOCK_SETTLE_MS = 400L
        const val LOCK_IN_PHASE_MS = 500L
        const val NUDGE = 0.03f
        const val MAX_NUDGE_MS = 1_500L
        const val LOCK_UNTIL = 0.9f
        const val LOCK_MAX_BEATS = 0.3
        const val TEMPO_STEP_PER_BEAT = 0.0075
        const val MAX_TOTAL_SPEED_UP = 1.12
        const val EASE_DONE = 1e-4
        const val EASE_FALLBACK_STEP_MS = 500L
        const val SPEED_NOTCH_STEPS = 2
        const val SPEED_NOTCH_STEP_MS = 2L
        const val SPEED_NOTCH_HOLD_MS = 2L
        const val SPEED_CHANGE_EPSILON = 0.0001f
        const val FILTER_SWEEP_SHAPE = 0.75
        const val ENTRY_HIGH_PASS_HZ = 1_200.0
        const val ENTRY_OPEN_BY = 0.6
        const val ENTRY_SHAPE = 0.35
        const val VOCAL_SEPARATION_FLOOR_HZ = 1_600.0
        const val VOCAL_SEPARATION_HIGH_PASS_HZ = 700.0
        const val BLEND_ENTRY_HIGH_PASS_HZ = 520.0
        const val BLEND_ENTRY_OPEN_BY = 0.45
        const val BLEND_ENTRY_CLASH_HIGH_PASS_HZ = 950.0
        const val BLEND_ENTRY_CLASH_OPEN_BY = 0.7
        const val BLEND_EXIT_CLASH_FROM = 0.12
        const val BLEND_EXIT_CLASH_LOW_PASS_HZ = 1_100.0
        const val BLEND_EXIT_FROM = 0.3
        const val BLEND_EXIT_LOW_PASS_HZ = 2_200.0
        const val HANDOFF_AT = 0.5f
        const val HANDOFF_GUARD_MS = 400L
        const val ANCHOR_TOLERANCE_NANOS = 25_000_000L
        const val TEMPO_TOLERANCE = 0.005f
        const val STANDBY_PREPARE_LEAD_MS = 30_000L
        const val MAX_STANDBY_RETRIES = 2
        const val VOLUME_RAMP_TICK_MS = 33L
        const val VOLUME_UPDATE_MIN_DELTA = 0.01f
        const val HOT_SWAP_SEEK_TOLERANCE_MS = 30L
        const val HOT_SWAP_PAUSE_LEAD_MS = 120L
        const val HOT_SWAP_CROSSFADE_MS = 65L
        const val HOT_SWAP_VOLUME_TICK_MS = 10L
        const val STANDBY_END_HOLD_TIMEOUT_MS = 1_200L

        internal fun shouldHoldActiveAtEndForStandby(
            isTimingReady: Boolean,
            isStandbyReady: Boolean,
            nextMediaId: String?,
            failedStandbyRetryId: String?,
            failedStandbyRetryCount: Int,
            failedStandbyExhaustedId: String?,
            hasStandbyError: Boolean,
        ): Boolean {
            if (!isTimingReady || isStandbyReady || hasStandbyError) return false
            if (nextMediaId != null && failedStandbyExhaustedId == nextMediaId) return false
            if (nextMediaId != null && failedStandbyRetryId == nextMediaId && failedStandbyRetryCount > 0) return false
            return true
        }

        internal data class StandbyErrorPolicy(
            val shouldMarkStreamFailed: Boolean,
            val shouldFallbackToYouTube: Boolean,
            val shouldRetry: Boolean,
            val isExhausted: Boolean,
        )

        internal fun resolveStandbyErrorPolicy(
            failedId: String?,
            priorRetryCount: Int,
            isCrossfading: Boolean,
            isTransitionEnabled: Boolean,
            isAlternativeOrUpgraded: Boolean,
            isNonRetryableStreamError: Boolean = false,
        ): StandbyErrorPolicy {
            if (failedId.isNullOrBlank()) {
                return StandbyErrorPolicy(
                    shouldMarkStreamFailed = false,
                    shouldFallbackToYouTube = false,
                    shouldRetry = false,
                    isExhausted = false,
                )
            }
            val canRetry = !isNonRetryableStreamError &&
                !isCrossfading &&
                isTransitionEnabled &&
                priorRetryCount < MAX_STANDBY_RETRIES
            return StandbyErrorPolicy(
                shouldMarkStreamFailed = true,
                shouldFallbackToYouTube = isAlternativeOrUpgraded && !isNonRetryableStreamError,
                shouldRetry = canRetry,
                isExhausted = !canRetry && !isCrossfading && isTransitionEnabled,
            )
        }

        internal fun standbyPrepareLeadMsFor(analysisEnabled: Boolean, automixTransitionSec: Int): Long {
            if (analysisEnabled) return STANDBY_PREPARE_LEAD_MS
            val manualMs = automixTransitionSec.coerceIn(5, 30) * 1000L
            return maxOf(STANDBY_PREPARE_LEAD_MS, manualMs + 10_000L)
        }

        internal fun computeOutgoingEndFadeScale(
            isManualSkip: Boolean,
            outgoingRemainingMs: Long,
            tailBufferMs: Long = 600L,
        ): Float {
            if (isManualSkip || tailBufferMs <= 0L || outgoingRemainingMs > tailBufferMs) return 1f
            if (outgoingRemainingMs <= 0L) return 0f
            return (outgoingRemainingMs.toFloat() / tailBufferMs.toFloat()).coerceIn(0f, 1f)
        }

        internal fun shouldSeekHotSwapAlignment(standbyPosMs: Long, activePosMs: Long): Boolean {
            if (activePosMs < 0L || standbyPosMs < 0L) return true
            return kotlin.math.abs(activePosMs - standbyPosMs) > HOT_SWAP_SEEK_TOLERANCE_MS
        }

        internal fun normalizeConcurrentVolumes(rawOut: Float, rawIn: Float): Pair<Float, Float> {
            val outClamped = rawOut.coerceIn(0f, 1f)
            val inClamped = rawIn.coerceIn(0f, 1f)
            val sum = outClamped + inClamped
            if (sum <= 1.0f) return outClamped to inClamped
            val scale = 1.0f / sum
            return (outClamped * scale).coerceIn(0f, 1f) to (inClamped * scale).coerceIn(0f, 1f)
        }

        internal fun shouldEmitVolumeUpdate(previousVolume: Float, nextVolume: Float): Boolean {
            if (previousVolume < 0f) return true
            val clampedNext = nextVolume.coerceIn(0f, 1f)
            if ((clampedNext == 0f || clampedNext == 1f) && previousVolume != clampedNext) return true
            return kotlin.math.abs(clampedNext - previousVolume) >= VOLUME_UPDATE_MIN_DELTA
        }

        internal fun resolvePreviousAction(
            wasCrossfading: Boolean,
            wasHandedOff: Boolean,
            isRapidPrevious: Boolean,
            currentPositionMs: Long,
        ): PreviousAction {
            if (wasCrossfading && wasHandedOff) {
                return PreviousAction.SEEK_PREVIOUS
            }
            return if (!isRapidPrevious && currentPositionMs > 3000L) {
                PreviousAction.RESTART_CURRENT
            } else {
                PreviousAction.SEEK_PREVIOUS
            }
        }

        internal fun resolveCrossfadeProgress(
            isManualSkip: Boolean,
            activeEndedOrFinished: Boolean,
            timeProgress: Float,
            posProgress: Float,
        ): Float {
            if (isManualSkip) {
                return if (activeEndedOrFinished) {
                    maxOf(timeProgress, 0.5f).coerceIn(0f, 1f)
                } else {
                    timeProgress.coerceIn(0f, 1f)
                }
            }
            return if (activeEndedOrFinished) {
                maxOf(timeProgress, posProgress, 0.5f).coerceIn(0f, 1f)
            } else {
                maxOf(timeProgress, posProgress).coerceIn(0f, 1f)
            }
        }

        internal const val SHOULD_INIT_STANDBY_EAGERLY = false

        internal fun shouldPrepareStandbyForWindow(
            isTransitionEnabled: Boolean,
            isPlayingOrHolding: Boolean,
            durationMs: Long,
            positionMs: Long,
            hasNextItem: Boolean,
            leadWindowMs: Long = STANDBY_PREPARE_LEAD_MS,
        ): Boolean {
            if (!isTransitionEnabled || !isPlayingOrHolding || !hasNextItem) return false
            if (durationMs <= 0L || positionMs < 0L) return false
            return (durationMs - positionMs).coerceAtLeast(0L) <= leadWindowMs
        }
    }
}
