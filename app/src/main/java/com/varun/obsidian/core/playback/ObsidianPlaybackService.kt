package com.varun.obsidian.core.playback

import android.app.PendingIntent
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.varun.obsidian.core.audio.PcmEncoding
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.varun.obsidian.core.playback.auto.AutoBrowseTree
import com.varun.obsidian.core.playback.auto.AutoConnectionTracker
import com.varun.obsidian.core.playback.auto.AutoPlaybackResolver
import com.varun.obsidian.core.playback.auto.AutoSearchHandler
import com.varun.obsidian.core.playback.auto.ObsidianLibrarySessionCallback
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import com.varun.obsidian.MainActivity
import com.varun.obsidian.R
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import com.varun.obsidian.core.audio.AudioOutputPolicy
import com.varun.obsidian.core.audio.AudioOutputStatus
import com.varun.obsidian.core.audio.AudioRouting
import com.varun.obsidian.core.audio.DspChain
import com.varun.obsidian.core.audio.Spatial8dReverbConfig
import com.varun.obsidian.core.audio.Spatial8dReverbProcessor
import com.varun.obsidian.core.audio.OutputPcmMode
import com.varun.obsidian.core.audio.PrecisionAudioSink
import com.varun.obsidian.core.audio.PrecisionAudioSink.Companion.toMedia3PcmEncoding
import com.varun.obsidian.core.audio.SpatialAudioProcessor
import com.varun.obsidian.core.audio.TransitionFilterProcessor
import com.varun.obsidian.core.audio.TransitionFilters
import com.varun.obsidian.core.audio.AudioQuality
import com.varun.obsidian.core.audio.AudioQualityStore
import com.varun.obsidian.core.sources.NerdStats
import com.varun.obsidian.core.sources.QualityUpgrade
import com.varun.obsidian.core.sources.SourceRegistry
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.varun.obsidian.core.sources.SourceResolver
import com.varun.obsidian.core.sources.SourceStream
import com.varun.obsidian.core.sources.StreamFormat
import com.varun.obsidian.core.sources.TrackMatcher
import com.varun.obsidian.core.data.local.UserPreferencesManager
import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.data.repository.PlaylistRepository
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.core.music.SearchResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.migration.OptionalInject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import javax.inject.Inject

/** Custom session command sent by PlaybackController on any manual skip. */
internal const val ACTION_CANCEL_CROSSFADE = "ACTION_CANCEL_CROSSFADE"
internal const val ACTION_CROSSFADE_SKIP_NEXT = "ACTION_CROSSFADE_SKIP_NEXT"
internal const val ACTION_CROSSFADE_SKIP_PREVIOUS = "ACTION_CROSSFADE_SKIP_PREVIOUS"
internal const val EXTRA_RAPID_PREVIOUS = "extra_rapid_previous"
internal const val ACTION_SEEK = "ACTION_SEEK"
internal const val ACTION_SWAP_VERSION = "com.varun.obsidian.action.SWAP_VERSION"
internal const val EXTRA_SWAP_MEDIA_ITEM = "swap_media_item"
internal const val ACTION_MANUAL_QUALITY_UPGRADE = "com.varun.obsidian.action.MANUAL_QUALITY_UPGRADE"
internal const val ACTION_REVERT_ORIGINAL_AUDIO = "com.varun.obsidian.action.REVERT_ORIGINAL_AUDIO"

internal data class StreamRetryDecision(
    val shouldRetry: Boolean,
    val attempt: Int,
    val forceFresh: Boolean,
    val backoffMs: Long,
    val justExhausted: Boolean,
)

/**
 * Bounded per-track playback retry coordinator.
 * Prevents retry counters from resetting back to attempt 1 (`forceFresh=false`)
 * after exhaustion on the same broken track, while allowing explicit user retry.
 */
internal class StreamRetryState(
    private val maxRetries: Int = 3,
    private val exhaustedCooldownMs: Long = 120_000L,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private var currentMediaId: String? = null
    private var attempts: Int = 0
    private val exhaustedMediaIds = LinkedHashMap<String, Long>()
    private var forceFreshNext: Boolean = false

    val consecutiveErrors: Int get() = attempts

    private fun pruneIfExpired(mediaId: String): Boolean {
        val exhaustedAt = exhaustedMediaIds[mediaId] ?: return false
        if (exhaustedCooldownMs > 0L && clockMs() - exhaustedAt >= exhaustedCooldownMs) {
            exhaustedMediaIds.remove(mediaId)
            if (mediaId == currentMediaId) {
                attempts = 0
                forceFreshNext = true
            }
            return false
        }
        return true
    }

    private fun markKeyExhausted(mediaId: String) {
        if (!exhaustedMediaIds.containsKey(mediaId) && exhaustedMediaIds.size >= 64) {
            exhaustedMediaIds.iterator().let { it.next(); it.remove() }
        }
        exhaustedMediaIds[mediaId] = clockMs()
    }

    fun isExhausted(mediaId: String?): Boolean =
        mediaId != null && pruneIfExpired(mediaId)

    fun onTrackChanged(mediaId: String?) {
        if (mediaId != currentMediaId) {
            currentMediaId = mediaId
            attempts = 0
            forceFreshNext = false
        }
    }

    fun onPlaybackStable(playingMs: Long) {
        if (playingMs >= 12_000L) {
            attempts = 0
            currentMediaId?.let { exhaustedMediaIds.remove(it) }
            forceFreshNext = false
        }
    }

    fun onUserPlayRequested(mediaId: String?): Boolean {
        if (mediaId != null && exhaustedMediaIds.remove(mediaId) != null) {
            attempts = 0
            forceFreshNext = true
            return true
        }
        return false
    }

    fun markExhausted(mediaId: String?) {
        currentMediaId = mediaId
        if (mediaId != null) {
            markKeyExhausted(mediaId)
        }
        attempts = maxRetries + 1
        forceFreshNext = true
    }

    fun onError(
        mediaId: String?,
        forceFreshOnError: Boolean = false,
        httpStatus: Int? = null,
        retryAfterMs: Long = 0L,
        allowClientRotation: Boolean = false,
    ): StreamRetryDecision {
        if (mediaId != currentMediaId) {
            currentMediaId = mediaId
            attempts = 0
            forceFreshNext = false
        }
        if (mediaId != null && pruneIfExpired(mediaId)) {
            return StreamRetryDecision(
                shouldRetry = false,
                attempt = attempts,
                forceFresh = true,
                backoffMs = 0L,
                justExhausted = false,
            )
        }
        attempts++
        val attempt = attempts
        // A fresh signed URL may repair a stale rejection. Do not cycle rejected requests
        // unless untried YouTube client profiles remain for rotation.
        val limit = when {
            httpStatus == 401 || retryAfterMs > 10_000L -> 0
            httpStatus == 403 && allowClientRotation -> maxRetries
            isNonRetryableHttpStatus(httpStatus) || httpStatus == 429 -> minOf(1, maxRetries)
            else -> maxRetries
        }
        if (attempt > limit) {
            if (mediaId != null) {
                markKeyExhausted(mediaId)
            }
            forceFreshNext = true
            return StreamRetryDecision(
                shouldRetry = false,
                attempt = attempt,
                forceFresh = true,
                backoffMs = 0L,
                justExhausted = true,
            )
        }
        val forceFresh = forceFreshNext || forceFreshOnError || attempt >= 2
        forceFreshNext = false
        val backoffMs = maxOf(retryAfterMs, (350L shl (attempt - 1)) + kotlin.random.Random.nextLong(151L))
        return StreamRetryDecision(
            shouldRetry = true,
            attempt = attempt,
            forceFresh = forceFresh,
            backoffMs = backoffMs,
            justExhausted = false,
        )
    }
}

internal fun shouldHoldPlaybackLocks(
    isPlaying: Boolean,
    playWhenReady: Boolean,
    playbackState: Int,
    hasError: Boolean,
    isTransitionActive: Boolean = false,
): Boolean {
    if (hasError) return false
    if (isTransitionActive) return true
    if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
        return false
    }
    return isPlaying || (playWhenReady && (playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_READY))
}

internal fun shouldReleaseLocksAfterDebounce(
    holdNow: Boolean,
    releaseRequestedAtMs: Long,
    nowElapsedMs: Long,
    debounceMs: Long = 1_500L,
): Boolean {
    if (holdNow) return false
    return (nowElapsedMs - releaseRequestedAtMs) >= debounceMs
}

internal fun shouldRenewWakeLock(
    holdLocks: Boolean,
    isHeld: Boolean,
    lastRenewedElapsedMs: Long,
    nowElapsedMs: Long,
    renewIntervalMs: Long = 15 * 60 * 1000L,
): Boolean {
    if (!holdLocks) return false
    if (!isHeld || lastRenewedElapsedMs < 0L) return true
    return (nowElapsedMs - lastRenewedElapsedMs) >= renewIntervalMs
}

internal enum class BufferingStallAction { NONE, FALLBACK_TO_YOUTUBE, REFRESH_STREAM }

internal fun bufferingWatchdogTimeoutMs(isAlternativeSource: Boolean): Long = 14_000L

/**
 * Only prefetch the YouTube base cache bucket when playback won't try to start directly
 * on a higher-quality alternative source (otherwise Opus prefetch bytes sit at offset 0
 * and prevent DirectSourceGate from starting the next song on Lossless/Atmos).
 */
internal fun shouldPrefetchYouTubeCache(
    uriDirectOrFallback: Boolean,
    wantsHigherQualityFromAlt: Boolean,
    substitutesRefused: Boolean,
): Boolean = uriDirectOrFallback || !wantsHigherQualityFromAlt || substitutesRefused

class CacheOriginMismatchReopen(
    val requestUri: Uri,
    val mediaId: String,
    val reopenAsDirectYouTube: Boolean,
) : java.io.IOException("Cache origin mismatch for $mediaId (direct=$reopenAsDirectYouTube)")

internal fun selectBufferingStallAction(
    isAlternativeSource: Boolean,
    isLocalFile: Boolean,
    mediaId: String?,
    stallRecoveriesOnTrack: Int,
    maxStallRecoveries: Int = 2,
): BufferingStallAction {
    if (mediaId.isNullOrBlank() || isLocalFile) return BufferingStallAction.NONE
    if (stallRecoveriesOnTrack >= maxStallRecoveries) return BufferingStallAction.NONE
    return if (isAlternativeSource && stallRecoveriesOnTrack >= 1) {
        BufferingStallAction.FALLBACK_TO_YOUTUBE
    } else {
        BufferingStallAction.REFRESH_STREAM
    }
}

internal fun resolveStreamRetryKey(mediaId: String?, queueEntryId: String?): String? =
    mediaId?.takeIf { it.isNotBlank() } ?: queueEntryId?.takeIf { it.isNotBlank() }

internal fun streamRetryKey(item: MediaItem?): String? =
    resolveStreamRetryKey(item?.mediaId, item?.queueEntryId())

internal fun isConfirmedUnavailableReason(
    reason: AudioStreamRepository.StreamFailureReason?,
    isLocalFile: Boolean = false,
    errorCode: Int = 0,
): Boolean =
    reason == AudioStreamRepository.StreamFailureReason.INVALID_ID ||
        reason == AudioStreamRepository.StreamFailureReason.PRIVATE ||
        reason == AudioStreamRepository.StreamFailureReason.REGIONAL ||
        reason == AudioStreamRepository.StreamFailureReason.AGE_RESTRICTED ||
        reason == AudioStreamRepository.StreamFailureReason.MUSIC_PREMIUM ||
        reason == AudioStreamRepository.StreamFailureReason.LOCAL_UNAVAILABLE ||
        (isLocalFile && (
            errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
                errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION
            ))

internal class ServiceToastThrottle(
    private val sameMessageWindowMs: Long = 8_000L,
    private val errorBurstWindowMs: Long = 3_500L,
) {
    private var lastMessage: String? = null
    private var lastShownAtMs: Long = Long.MIN_VALUE
    private var lastErrorShownAtMs: Long = Long.MIN_VALUE

    @Synchronized
    fun shouldShow(message: String, isError: Boolean, nowMs: Long): Boolean {
        val clean = message.trim()
        if (clean.isEmpty()) return false
        if (lastShownAtMs != Long.MIN_VALUE &&
            clean == lastMessage &&
            nowMs - lastShownAtMs < sameMessageWindowMs
        ) {
            return false
        }
        if (isError &&
            lastErrorShownAtMs != Long.MIN_VALUE &&
            nowMs - lastErrorShownAtMs < errorBurstWindowMs
        ) {
            return false
        }
        lastMessage = clean
        lastShownAtMs = nowMs
        if (isError) {
            lastErrorShownAtMs = nowMs
        }
        return true
    }
}

internal fun inferLocalStreamFormat(
    uri: String,
    explicitMimeType: String? = null,
): StreamFormat? {
    val cleanUri = uri.substringBefore('?').substringBefore('#')
    val lastSegment = cleanUri.substringAfterLast('/', "")
    val ext = if (lastSegment.contains('.')) {
        lastSegment.substringAfterLast('.').lowercase(java.util.Locale.ROOT)
            .takeIf { it.length in 2..5 && it.all(Char::isLetterOrDigit) }
    } else null

    val mime = explicitMimeType?.trim()?.lowercase(java.util.Locale.ROOT)?.takeIf { it.isNotBlank() }
    val losslessCodec = NerdStats.losslessCodecFromExtension(ext)
        ?: mime?.takeIf(NerdStats::isLosslessMime)?.let { NerdStats.codecLabel(it)?.lowercase(java.util.Locale.ROOT) ?: it }
    if (losslessCodec != null) {
        return StreamFormat(
            codec = losslessCodec,
            isLossless = true,
            bitDepth = null,
            sampleRateHz = null,
            channels = null,
            kbps = null,
        )
    }

    val resolvedLossy = when {
        ext == "webm" || ext == "opus" || mime?.contains("opus") == true || mime?.contains("webm") == true -> "opus"
        ext != null -> ext
        mime != null -> mime
        else -> return null
    }
    return StreamFormat(
        codec = resolvedLossy,
        isLossless = false,
        bitDepth = null,
        sampleRateHz = null,
        channels = null,
        kbps = null,
    )
}

internal fun shouldAdvanceQueueAfterTrackError(
    hasNextMediaItem: Boolean,
    confirmedUnavailable: Boolean,
    consecutiveErrorSkips: Int,
): Boolean = confirmedUnavailable && hasNextMediaItem && consecutiveErrorSkips < 2

/**
 * Smoother queue-advancement policy for exhausted per-track playback errors:
 * skips silently past broken/blocked tracks (up to [maxConsecutiveSkips] in a row)
 * instead of stalling playback with error toasts, while still pausing cleanly when
 * the user is offline, signed out, or actively rate-limited.
 */
internal fun shouldQuietlySkipOnTrackError(
    hasNextMediaItem: Boolean,
    isOffline: Boolean,
    reason: AudioStreamRepository.StreamFailureReason?,
    consecutiveErrorSkips: Int,
    maxConsecutiveSkips: Int = 3,
): Boolean {
    if (!hasNextMediaItem || isOffline || consecutiveErrorSkips >= maxConsecutiveSkips) return false
    return reason != AudioStreamRepository.StreamFailureReason.SESSION_EXPIRED &&
        reason != AudioStreamRepository.StreamFailureReason.RATE_LIMITED
}

internal fun needsPlaybackForeground(hasItem: Boolean, playWhenReady: Boolean, state: Int): Boolean =
    hasItem && playWhenReady && (state == Player.STATE_BUFFERING || state == Player.STATE_READY)

internal enum class ForegroundStartDisposition {
    KEEP_ACTIVE,
    PROMOTE_PLAYBACK,
    DEFER_MEDIA_BUTTON,
    STOP_IDLE,
}

internal fun resolveStartCommandDisposition(
    hasSession: Boolean,
    isOngoing: Boolean,
    hasItem: Boolean,
    playWhenReady: Boolean,
    playbackState: Int,
    action: String?,
): ForegroundStartDisposition {
    if (!hasSession) return ForegroundStartDisposition.STOP_IDLE
    if (isOngoing) return ForegroundStartDisposition.KEEP_ACTIVE
    if (needsPlaybackForeground(hasItem, playWhenReady, playbackState)) {
        return ForegroundStartDisposition.PROMOTE_PLAYBACK
    }
    return if (action == Intent.ACTION_MEDIA_BUTTON) {
        ForegroundStartDisposition.DEFER_MEDIA_BUTTON
    } else {
        ForegroundStartDisposition.STOP_IDLE
    }
}

internal data class LoadControlConfig(
    val minBufferMs: Int,
    val maxBufferMs: Int,
    val bufferForPlaybackMs: Int,
    val bufferForPlaybackAfterRebufferMs: Int,
    val targetBufferBytes: Int,
    val prioritizeTimeOverSizeThresholds: Boolean,
)

internal fun loadControlConfigFor(quality: com.varun.obsidian.core.settings.AudioQuality): LoadControlConfig =
    when (quality) {
        com.varun.obsidian.core.settings.AudioQuality.LOW -> LoadControlConfig(
            minBufferMs = 10_000,
            maxBufferMs = 25_000,
            bufferForPlaybackMs = 750,
            bufferForPlaybackAfterRebufferMs = 1_500,
            targetBufferBytes = 2 * 1024 * 1024,
            prioritizeTimeOverSizeThresholds = true,
        )
        com.varun.obsidian.core.settings.AudioQuality.MEDIUM -> LoadControlConfig(
            minBufferMs = 15_000,
            maxBufferMs = 45_000,
            bufferForPlaybackMs = 1_000,
            bufferForPlaybackAfterRebufferMs = 2_200,
            targetBufferBytes = 4 * 1024 * 1024,
            prioritizeTimeOverSizeThresholds = true,
        )
        com.varun.obsidian.core.settings.AudioQuality.HIGH -> LoadControlConfig(
            minBufferMs = 20_000,
            maxBufferMs = 50_000,
            bufferForPlaybackMs = 1_000,
            bufferForPlaybackAfterRebufferMs = 2_200,
            targetBufferBytes = 8 * 1024 * 1024,
            prioritizeTimeOverSizeThresholds = true,
        )
        com.varun.obsidian.core.settings.AudioQuality.LOSSLESS,
        com.varun.obsidian.core.settings.AudioQuality.MONOCHROME_LOSSLESS -> LoadControlConfig(
            minBufferMs = 25_000,
            maxBufferMs = 60_000,
            bufferForPlaybackMs = 1_200,
            bufferForPlaybackAfterRebufferMs = 2_800,
            targetBufferBytes = 12 * 1024 * 1024,
            prioritizeTimeOverSizeThresholds = true,
        )
    }

internal fun shouldDeferWatchdogDuringResolve(
    currentPosMs: Long,
    bufferedPosMs: Long,
    watchedId: String,
    activeResolveMediaId: String?,
): Boolean = currentPosMs <= 0L && bufferedPosMs <= 0L && watchedId.isNotBlank() && activeResolveMediaId == watchedId

internal fun shouldResumeRadio(ended: Boolean, playWhenReady: Boolean, index: Int, count: Int) =
    ended && playWhenReady && count > 0 && index == count - 1

internal fun radioHistoryToRemove(index: Int, repeating: Boolean, shuffled: Boolean, transitioning: Boolean): Int =
    if (index >= 140 && !repeating && !shuffled && !transitioning) index - 100 else 0

internal fun shouldTriggerRadioPrefetch(
    radioModeActive: Boolean,
    isLoading: Boolean,
    currentIndex: Int,
    totalItems: Int,
    bufferThreshold: Int = 2,
): Boolean {
    if (!radioModeActive || isLoading || currentIndex !in 0 until totalItems) return false
    return (totalItems - currentIndex) <= bufferThreshold
}

internal data class HeadsetConnectDecision(
    val isDuplicate: Boolean,
    val wasPlayingBeforeDisconnect: Boolean,
    val elapsedMs: Long?,
    val shouldAutoResume: Boolean,
)

/**
 * Tracks wired/Bluetooth headset disconnect -> reconnect transitions using monotonic time,
 * deduplicating concurrent AudioDeviceCallback + BroadcastReceiver events and avoiding epoch elapsed bugs.
 */
internal class HeadsetConnectionTracker(
    private val minEventGapMs: Long = 750L,
    private val autoResumeWindowMs: Long = 1_800_000L,
) {
    private var wasPlayingBeforeDisconnect = false
    private var disconnectAtElapsedMs: Long = -1L
    private var lastDisconnectEventMs: Long = Long.MIN_VALUE
    private var lastConnectEventMs: Long = Long.MIN_VALUE

    @Synchronized
    fun onDisconnected(wasPlaying: Boolean, nowElapsedMs: Long): Boolean {
        if (lastDisconnectEventMs != Long.MIN_VALUE && (nowElapsedMs - lastDisconnectEventMs) < minEventGapMs) {
            return false
        }
        lastDisconnectEventMs = nowElapsedMs
        if (wasPlaying) {
            wasPlayingBeforeDisconnect = true
            disconnectAtElapsedMs = nowElapsedMs
        }
        return true
    }

    @Synchronized
    fun onBecomingNoisy(nowElapsedMs: Long) {
        wasPlayingBeforeDisconnect = true
        disconnectAtElapsedMs = nowElapsedMs
        lastDisconnectEventMs = nowElapsedMs
    }

    @Synchronized
    fun onConnected(nowElapsedMs: Long): HeadsetConnectDecision {
        if (lastConnectEventMs != Long.MIN_VALUE && (nowElapsedMs - lastConnectEventMs) < minEventGapMs) {
            return HeadsetConnectDecision(
                isDuplicate = true,
                wasPlayingBeforeDisconnect = false,
                elapsedMs = null,
                shouldAutoResume = false,
            )
        }
        lastConnectEventMs = nowElapsedMs
        val wasPlaying = wasPlayingBeforeDisconnect
        val elapsed = if (disconnectAtElapsedMs >= 0L) (nowElapsedMs - disconnectAtElapsedMs).coerceAtLeast(0L) else null
        val shouldResume = wasPlaying && elapsed != null && elapsed in 0L..autoResumeWindowMs
        if (shouldResume || !wasPlaying) {
            wasPlayingBeforeDisconnect = false
            disconnectAtElapsedMs = -1L
        }
        return HeadsetConnectDecision(
            isDuplicate = false,
            wasPlayingBeforeDisconnect = wasPlaying,
            elapsedMs = elapsed,
            shouldAutoResume = shouldResume,
        )
    }

    @Synchronized
    internal fun clearPendingAutoResume() {
        wasPlayingBeforeDisconnect = false
        disconnectAtElapsedMs = -1L
    }

    companion object {
        internal fun shouldClearAutoResumeOnPlayWhenReadyChange(
            reason: Int,
            isProgrammaticHeadsetPause: Boolean,
        ): Boolean =
            reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST && !isProgrammaticHeadsetPause
    }
}

internal inline fun <reified T : Throwable> findCausalException(error: Throwable?): T? =
    generateSequence(error) { it.cause }
        .take(12)
        .filterIsInstance<T>()
        .firstOrNull()

class ManifestTypeRequired(
    val requestUri: Uri,
    val resolvedUri: Uri,
    val headers: Map<String, String>,
    val mimeType: String,
) : java.io.IOException("Playback source must be opened as $mimeType")

internal fun isEofThrowable(error: Throwable?): Boolean =
    generateSequence(error) { it.cause }
        .take(12)
        .any {
            it is java.io.EOFException ||
                it.message?.contains("EOFException", ignoreCase = true) == true
        }

internal fun shouldForceFreshOnPlaybackError(error: Throwable?): Boolean {
    if (isEofThrowable(error)) return true
    if (error is PlaybackException && error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED) {
        return true
    }
    val statusCode = httpResponseCodeOf(error)
    if (isNonRetryableHttpStatus(statusCode) || statusCode == 503) return true
    return generateSequence(error) { it.cause }
        .take(12)
        .any { it is java.net.ConnectException }
}

internal fun formatAudioBitsLabel(pcmEncoding: Int, fallbackBitDepth: Int?): String = when (pcmEncoding) {
    C.ENCODING_PCM_8BIT -> "8"
    C.ENCODING_PCM_16BIT -> "16"
    C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> "24"
    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> "32"
    else -> fallbackBitDepth?.takeIf { it > 0 }?.toString() ?: "encoded"
}

internal fun resolveAudioBitrateBps(
    formatBitrate: Int,
    averageBitrate: Int,
    statsKbps: Int?,
): String {
    val bps = formatBitrate.takeIf { it > 0 }
        ?: averageBitrate.takeIf { it > 0 }
        ?: statsKbps?.takeIf { it > 0 }?.let { it * 1000 }
    return bps?.toString() ?: "unknown"
}

@AndroidEntryPoint
@OptionalInject
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ObsidianPlaybackService : MediaLibraryService() {

    @Inject lateinit var audioStreamRepository: AudioStreamRepository
    @Inject lateinit var downloadRepository: com.varun.obsidian.core.data.repository.DownloadRepository
    @Inject lateinit var playlistRepository: PlaylistRepository
    @Inject lateinit var userPreferencesManager: UserPreferencesManager
    @Inject lateinit var crossfadeCoordinator: CrossfadeCoordinator
    @Inject lateinit var audioQualityStore: AudioQualityStore
    @Inject lateinit var queueManager: QueueManager
    @Inject lateinit var jadooDspManager: com.varun.obsidian.core.audio.dsp.JadooDspManager
    @Inject lateinit var autoBrowseTree: AutoBrowseTree
    @Inject lateinit var autoPlaybackResolver: AutoPlaybackResolver
    @Inject lateinit var autoSearchHandler: AutoSearchHandler
    @Inject lateinit var autoConnectionTracker: AutoConnectionTracker

    // ── Dual-player architecture ──────────────────────────────────────────────
    /** Player A — active player bound to MediaSession at startup. */
    private lateinit var playerA: ExoPlayer
    /** Player B — silent standby, lazily created on first transition or lossless hot-swap. */
    private var playerB: ExoPlayer? = null

    private var mediaSession: MediaLibrarySession? = null
    /** Stable Player facade exposed to MediaSession across dual-player handoffs and rebuilds. */
    private var sessionFacade: StableSessionPlayer? = null
    private var librarySessionCallback: ObsidianLibrarySessionCallback? = null

    private fun activePlayerOrNull(): Player? =
        sessionFacade?.current ?: mediaSession?.player

    private fun activeExoPlayerOrNull(): ExoPlayer? =
        (sessionFacade?.current as? ExoPlayer)
            ?: (mediaSession?.player as? ExoPlayer)
            ?: if (::playerA.isInitialized) playerA else null
    private var notificationGeneration = 0L
    private lateinit var crossfadeEngine: CrossfadeEngine
    private lateinit var trackAnalyzer: TrackAnalyzer
    private lateinit var spatialAudioEngine: SpatialAudioEngine
    private val spatialAudioProcessorA = SpatialAudioProcessor()
    private val spatialAudioProcessorB = SpatialAudioProcessor()
    private val transitionFilterProcessorA = TransitionFilterProcessor()
    private val transitionFilterProcessorB = TransitionFilterProcessor()
    private lateinit var playerListener: Player.Listener
    private lateinit var telemetryListener: androidx.media3.exoplayer.analytics.AnalyticsListener
    private var verboseAnalyticsListener: androidx.media3.exoplayer.analytics.AnalyticsListener? = null
    private var precisionAudioSinkA: PrecisionAudioSink? = null
    private var precisionAudioSinkB: PrecisionAudioSink? = null
    private var activeUpgradeJob: Job? = null
    private var manualQualityJob: Job? = null
    private val autoHotSwapRetryCounts = boundedLruMap<String, Int>(128)
    private val serviceToastThrottle = ServiceToastThrottle()
    private val mainToastHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var activeServiceToast: android.widget.Toast? = null
    @Volatile private var inFlightUpgradeId: String? = null
    @Volatile private var inFlightUpgradeTier: com.varun.obsidian.core.sources.SourceResolver.AudioQualityTier? = null

    private var currentLikedVideoIds: Set<String> = emptySet()
    private val likeCommand         = SessionCommand("ACTION_LIKE", Bundle.EMPTY)
    private val cancelXfadeCmd      = SessionCommand(ACTION_CANCEL_CROSSFADE, Bundle.EMPTY)
    private val skipNextXfadeCmd    = SessionCommand(ACTION_CROSSFADE_SKIP_NEXT, Bundle.EMPTY)
    private val skipPrevXfadeCmd    = SessionCommand(ACTION_CROSSFADE_SKIP_PREVIOUS, Bundle.EMPTY)
    private val seekCmd             = SessionCommand(ACTION_SEEK, Bundle.EMPTY)
    private val swapVersionCmd      = SessionCommand(ACTION_SWAP_VERSION, Bundle.EMPTY)
    private val manualUpgradeCmd    = SessionCommand(ACTION_MANUAL_QUALITY_UPGRADE, Bundle.EMPTY)
    private val revertOriginalCmd   = SessionCommand(ACTION_REVERT_ORIGINAL_AUDIO, Bundle.EMPTY)

    // ── Headset & Earbuds In-Ear Detection Auto-Resume ───────────────────────
    private val headsetTracker = HeadsetConnectionTracker()
    private var isProgrammaticHeadsetPause = false

    // ── Bounded error recovery ──
    private val streamRetryState = StreamRetryState(maxRetries = MAX_STREAM_RETRIES)
    private var errorRecoveryJob: Job? = null
    private var bufferingWatchdogJob: Job? = null
    private var directWindowJob: Job? = null
    private var radioPrefetchJob: Job? = null
    private var radioGeneration = -1L
    private var prefetchedRadio = emptyList<MediaItem>()
    private var stablePlaybackJob: Job? = null
    private var stallRecoveryTrackId: String? = null
    private var stallRecoveriesOnTrack: Int = 0
    private var consecutiveTrackSkipsOnError: Int = 0
    private val mediaItemTargets = boundedLruMap<String, TrackMatcher.Target>(128)
    private val directFallbackMediaIds = java.util.Collections.synchronizedSet(HashSet<String>())
    @Volatile private var lastObservedMediaId: String? = null
    @Volatile private var resolvingMediaId: String? = null

    private companion object {
        const val MAX_STREAM_RETRIES = 3
        const val LOCK_RELEASE_DEBOUNCE_MS = 1_500L
        const val WAKELOCK_TIMEOUT_MS = 60 * 60 * 1000L
        const val WAKELOCK_RENEW_INTERVAL_MS = 15 * 60 * 1000L
        const val ALT_BUFFERING_STALL_TIMEOUT_MS = 6_000L
        const val BUFFERING_STALL_TIMEOUT_MS = 14_000L
        const val STREAM_RESOLVE_TIMEOUT_MS = 20_000L
        const val DEFAULT_STREAM_USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"

        val PREFER_SOFTWARE: MediaCodecSelector = MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
            val candidates = MediaCodecSelector.DEFAULT.getDecoderInfos(
                mimeType,
                requiresSecureDecoder,
                requiresTunnelingDecoder,
            )
            candidates.sortedBy { if (it.softwareOnly || it.name.startsWith("c2.android") || it.name.startsWith("OMX.google")) 0 else 1 }
        }
    }

    private var audioManager: AudioManager? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private var headsetBroadcastReceiver: BroadcastReceiver? = null
    private var dspRouteSettleJob: Job? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // Both players manage Wi-Fi via WAKE_MODE_NETWORK. The bounded CPU lock bridges handoffs.
    private var wakeLock: PowerManager.WakeLock? = null
    private var lockReleaseJob: Job? = null
    private var wakeLockRenewJob: Job? = null
    @Volatile private var lastWakeLockRenewElapsedMs: Long = -1L

    @Synchronized
    private fun syncLocks(immediateRelease: Boolean = false) {
        val player = activePlayerOrNull()
        val playbackLabel = when {
            player == null -> "Idle / No track active"
            player.playerError != null -> "Error (${player.playerError?.errorCodeName ?: "PlaybackException"})"
            player.playbackState == Player.STATE_BUFFERING -> "Buffering"
            player.isPlaying -> "Active (Playing)"
            player.playbackState == Player.STATE_ENDED -> "Ended"
            player.currentMediaItem != null && player.playbackState == Player.STATE_READY ->
                if (player.playWhenReady) "Active (Starting)" else "Paused"
            else -> "Idle / No track active"
        }
        NerdStats.recordPlaybackState(playbackLabel)
        val transitionActive = ::crossfadeEngine.isInitialized && crossfadeEngine.isTransitionOrHoldActive
        // ExoPlayer's C.WAKE_MODE_NETWORK already holds CPU + Wi-Fi locks during steady playback;
        // only acquire the manual CPU WakeLock to bridge dual-player crossfade handoffs.
        val hold = player != null && transitionActive && shouldHoldPlaybackLocks(
            isPlaying = player.isPlaying,
            playWhenReady = player.playWhenReady,
            playbackState = player.playbackState,
            hasError = player.playerError != null,
            isTransitionActive = true,
        )
        if (hold) {
            lockReleaseJob?.cancel()
            lockReleaseJob = null
            acquireLocks()
            if (wakeLockRenewJob?.isActive != true) {
                wakeLockRenewJob = serviceScope.launch(Dispatchers.Main) {
                    while (isActive) {
                        delay(WAKELOCK_RENEW_INTERVAL_MS)
                        val latest = activePlayerOrNull()
                        val latestTransition = ::crossfadeEngine.isInitialized && crossfadeEngine.isTransitionOrHoldActive
                        val stillHold = latest != null && latestTransition && shouldHoldPlaybackLocks(
                            isPlaying = latest.isPlaying,
                            playWhenReady = latest.playWhenReady,
                            playbackState = latest.playbackState,
                            hasError = latest.playerError != null,
                            isTransitionActive = true,
                        )
                        if (!stillHold) break
                        acquireLocks()
                    }
                }
            }
        } else if (immediateRelease) {
            lockReleaseJob?.cancel()
            lockReleaseJob = null
            releaseLocks()
        } else if (lockReleaseJob?.isActive != true) {
            // Debounce transient stalls and seeks before releasing the CPU lock.
            lockReleaseJob = serviceScope.launch(Dispatchers.Main) {
                delay(LOCK_RELEASE_DEBOUNCE_MS)
                val latest = activePlayerOrNull()
                val latestTransition = ::crossfadeEngine.isInitialized && crossfadeEngine.isTransitionOrHoldActive
                val stillHold = latest != null && latestTransition && shouldHoldPlaybackLocks(
                    isPlaying = latest.isPlaying,
                    playWhenReady = latest.playWhenReady,
                    playbackState = latest.playbackState,
                    hasError = latest.playerError != null,
                    isTransitionActive = true,
                )
                if (!stillHold) {
                    releaseLocks()
                }
            }
        }
    }

    @Synchronized
    private fun acquireLocks() {
        val nowElapsed = SystemClock.elapsedRealtime()
        try {
            val isHeld = wakeLock?.isHeld == true
            if (shouldRenewWakeLock(
                    holdLocks = true,
                    isHeld = isHeld,
                    lastRenewedElapsedMs = lastWakeLockRenewElapsedMs,
                    nowElapsedMs = nowElapsed,
                    renewIntervalMs = WAKELOCK_RENEW_INTERVAL_MS,
                )
            ) {
                wakeLock?.acquire(WAKELOCK_TIMEOUT_MS)
                lastWakeLockRenewElapsedMs = nowElapsed
                Log.d("ObsidianService", if (isHeld) "WakeLock renewed" else "WakeLock acquired")
            }
        } catch (e: Exception) {
            Log.e("ObsidianService", "Failed to acquire WakeLock", e)
        }
    }

    @Synchronized
    private fun releaseLocks() {
        lockReleaseJob?.cancel()
        lockReleaseJob = null
        wakeLockRenewJob?.cancel()
        wakeLockRenewJob = null
        lastWakeLockRenewElapsedMs = -1L
        bufferingWatchdogJob?.cancel()
        bufferingWatchdogJob = null
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
                Log.d("ObsidianService", "WakeLock released")
            }
        } catch (e: Exception) {
            Log.e("ObsidianService", "Failed to release WakeLock", e)
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Buffering stall watchdog (recovers hung CDN sockets or slow-drip feeds)
    // ─────────────────────────────────────────────────────────────────────────

    private fun scheduleBufferingWatchdog() {
        val active = activePlayerOrNull()
        if (active == null || !active.playWhenReady || active.playbackState != Player.STATE_BUFFERING) {
            bufferingWatchdogJob?.cancel()
            bufferingWatchdogJob = null
            return
        }
        val watchedItem = active.currentMediaItem ?: return
        val watchedId = watchedItem.mediaId
        if (watchedId.isBlank()) return
        val entryId = watchedItem.queueEntryId()
        if (bufferingWatchdogJob?.isActive == true && stallRecoveryTrackId == entryId) return
        if (stallRecoveryTrackId != entryId) {
            stallRecoveryTrackId = entryId
            stallRecoveriesOnTrack = 0
        }
        val watchedUri = watchedItem.localConfiguration?.uri?.toString().orEmpty()
        val isAltInitially = !PlaybackFallback.shouldSkipFallback(watchedId, watchedUri) && (
            PlaybackFallback.isAlternative(watchedUri, watchedId) ||
                watchedUri.contains("q=hifi") ||
                NerdStats.isLosslessFileUri(watchedUri) ||
                QualityUpgrade.forcedStream(watchedId) != null
            )
        val timeoutMs = bufferingWatchdogTimeoutMs(isAltInitially)
        val startPos = active.currentPosition.coerceAtLeast(0L)
        val initialBuffered = active.bufferedPosition
        bufferingWatchdogJob?.cancel()
        bufferingWatchdogJob = serviceScope.launch(Dispatchers.Main) {
            delay(timeoutMs)
            val live = activePlayerOrNull() ?: return@launch
            val liveItem = live.currentMediaItem ?: return@launch
            bufferingWatchdogJob = null
            if (live !== active || liveItem.queueEntryId() != entryId || !live.playWhenReady || live.playbackState != Player.STATE_BUFFERING) {
                return@launch
            }
            if (kotlin.math.abs(live.currentPosition.coerceAtLeast(0L) - startPos) >= 500L ||
                live.bufferedPosition - initialBuffered >= 500L ||
                shouldDeferWatchdogDuringResolve(
                    currentPosMs = live.currentPosition.coerceAtLeast(0L),
                    bufferedPosMs = live.bufferedPosition,
                    watchedId = watchedId,
                    activeResolveMediaId = resolvingMediaId,
                )
            ) {
                scheduleBufferingWatchdog()
                return@launch
            }
            val uriString = liveItem.localConfiguration?.uri?.toString().orEmpty()
            val isLocal = AudioStreamRepository.isLocalMediaId(watchedId) ||
                uriString.startsWith("file:") || uriString.startsWith("content:")
            val isAlt = !PlaybackFallback.shouldSkipFallback(watchedId, uriString) && (
                PlaybackFallback.isAlternative(uriString, watchedId) ||
                    uriString.contains("q=hifi") ||
                    NerdStats.isLosslessFileUri(uriString) ||
                    QualityUpgrade.forcedStream(watchedId) != null
                )
            val action = selectBufferingStallAction(
                isAlternativeSource = isAlt,
                isLocalFile = isLocal,
                mediaId = watchedId,
                stallRecoveriesOnTrack = stallRecoveriesOnTrack,
            )
            val fallbackItem = if (action == BufferingStallAction.FALLBACK_TO_YOUTUBE) {
                liveItem.toYouTubeFallbackMediaItem()
            } else null
            val retryKey = streamRetryKey(liveItem)
            if (action == BufferingStallAction.NONE ||
                (action == BufferingStallAction.FALLBACK_TO_YOUTUBE && fallbackItem == null) ||
                !streamRetryState.onError(retryKey, forceFreshOnError = true).shouldRetry
            ) {
                streamRetryState.markExhausted(retryKey)
                live.pause()
                live.stop()
                syncLocks(immediateRelease = true)
                showPlaybackErrorToast("Audio stopped loading. Press Play to retry.")
                return@launch
            }
            stallRecoveriesOnTrack++
            val curPos = live.currentPosition.coerceAtLeast(0L)
            val idx = live.currentMediaItemIndex
            when (action) {
                BufferingStallAction.FALLBACK_TO_YOUTUBE -> {
                    Log.w("ObsidianService", "Buffering stalled >${timeoutMs}ms on alt source for $watchedId; falling back to YouTube at ${curPos}ms")
                    StreamContainer.lastServedUrl(watchedId)?.let { failedUrl ->
                        audioStreamRepository.markStreamFailed(watchedId, failedUrl)
                    }
                    QualityUpgrade.clear(watchedId)
                    QualityUpgrade.refuseUpgrades(watchedId)
                    StreamChoice.refuseSubstitutes(watchedId)
                    StreamChoice.forget(watchedId)
                    directFallbackMediaIds += watchedId
                    audioQualityStore.clear(watchedId)
                    NerdStats.clear(null)
                    audioStreamRepository.invalidateStreamOnly(watchedId)
                    liveItem.localConfiguration?.uri?.let { stalledUri ->
                        serviceScope.launch(Dispatchers.IO) { AudioCache.discard(stalledUri, keepComplete = false) }
                    }
                    live.replaceMediaItem(idx, checkNotNull(fallbackItem))
                    live.seekTo(idx, curPos)
                    live.prepare()
                    live.play()
                }
                BufferingStallAction.REFRESH_STREAM -> {
                    Log.w("ObsidianService", "Buffering stalled >${timeoutMs}ms for $watchedId (isAlt=$isAlt); re-preparing at ${curPos}ms")
                    if (!isAlt) {
                        StreamContainer.lastServedUrl(watchedId)?.let { failedUrl ->
                            audioStreamRepository.markStreamFailed(watchedId, failedUrl)
                        }
                        audioStreamRepository.invalidateStreamOnly(watchedId)
                    }
                    liveItem.localConfiguration?.uri?.let { stalledUri ->
                        serviceScope.launch(Dispatchers.IO) { AudioCache.discard(stalledUri, keepComplete = true) }
                    }
                    live.stop()
                    if (curPos > 0L) live.seekTo(idx, curPos)
                    live.prepare()
                    live.play()
                }
                BufferingStallAction.NONE -> Unit
            }
            scheduleBufferingWatchdog()
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Background radio continuation (survives UI destruction / Doze)
    // ─────────────────────────────────────────────────────────────────────────

    private fun maybeFetchMoreRadioTracks() {
        val active = activePlayerOrNull() ?: return
        val generation = queueManager.sessionGeneration
        if (generation != radioGeneration) {
            radioPrefetchJob?.cancel()
            radioGeneration = generation
            prefetchedRadio = emptyList()
        }
        if (active.repeatMode != Player.REPEAT_MODE_OFF) return
        if (!shouldTriggerRadioPrefetch(
                queueManager.radioModeActive(), radioPrefetchJob?.isActive == true,
                active.currentMediaItemIndex, active.mediaItemCount
            )
        ) return
        radioPrefetchJob = serviceScope.launch {
            if (generation != queueManager.sessionGeneration) return@launch
            // Queue state stays on Main. MusicService dispatches network and parsing to IO.
            var items = prefetchedRadio.ifEmpty { queueManager.loadMoreTracks() }
            if (items.isEmpty() && generation == queueManager.sessionGeneration) {
                delay(1_200L)
                if (generation != queueManager.sessionGeneration) return@launch
                items = queueManager.loadMoreTracks()
            }
            if (items.isEmpty() || generation != queueManager.sessionGeneration) return@launch
            val live = activePlayerOrNull() ?: return@launch
            val context = queueManager.currentContext() ?: return@launch
            val onRadio = live.currentMediaItem?.queueEntryId()?.startsWith("radio:") == true
            if (!context.mayAppendRadio(
                    live.playbackState == Player.STATE_ENDED, live.repeatMode != Player.REPEAT_MODE_OFF,
                    live.currentMediaItemIndex, live.mediaItemCount, onRadio
                )
            ) {
                // A seek, repeat, or manual addition can delay exhaustion after the request began.
                prefetchedRadio = items
                return@launch
            }
            prefetchedRadio = emptyList()
            val remove = if (context.continuesAfterPlaylist && !onRadio) 0 else radioHistoryToRemove(
                live.currentMediaItemIndex, live.repeatMode != Player.REPEAT_MODE_OFF,
                live.shuffleModeEnabled, crossfadeEngine.isTransitionOrHoldActive || crossfadeEngine.isHotSwappingActive
            )
            if (remove > 0) live.removeMediaItems(0, remove)
            live.appendRadioTracks(items)
        }
    }

    private fun monitorPlaybackRecovery() {
        stablePlaybackJob?.cancel()
        val player = activePlayerOrNull() ?: return
        if (!player.isPlaying || (streamRetryState.consecutiveErrors == 0 &&
                stallRecoveriesOnTrack == 0 && consecutiveTrackSkipsOnError == 0)) return
        val retryKey = streamRetryKey(player.currentMediaItem) ?: return
        stablePlaybackJob = serviceScope.launch {
            delay(12_000L)
            if (activePlayerOrNull() !== player || !player.isPlaying || streamRetryKey(player.currentMediaItem) != retryKey) return@launch
            streamRetryState.onPlaybackStable(playingMs = 12_000L)
            stallRecoveriesOnTrack = 0
            consecutiveTrackSkipsOnError = 0
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Like-button helpers
    // ─────────────────────────────────────────────────────────────────────────

    private fun updateLikeButton() {
        val currentMediaId = (activePlayerOrNull() ?: playerA).currentMediaItem?.mediaId
        val isLiked = currentMediaId != null && currentLikedVideoIds.contains(currentMediaId)

        val likeButton = CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setDisplayName(if (isLiked) "Unlike" else "Like")
            .setSessionCommand(likeCommand)
            .setCustomIconResId(if (isLiked) R.drawable.ic_favorite_notification else R.drawable.ic_favorite_border_notification)
            .build()

        val session = mediaSession ?: return
        session.setCustomLayout(ImmutableList.of(likeButton))
        val callback = librarySessionCallback
        if (callback != null && ::autoConnectionTracker.isInitialized && autoConnectionTracker.isAndroidAutoConnected.value) {
            val autoLayout = callback.buildAutoCustomLayout()
            session.connectedControllers.forEach { controller ->
                if (autoConnectionTracker.isAutoController(session, controller)) {
                    session.setCustomLayout(controller, autoLayout)
                }
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  onCreate
    // ─────────────────────────────────────────────────────────────────────────

    private lateinit var sharedAudioAttributes: AudioAttributes
    private lateinit var sharedDataSourceFactory: androidx.media3.datasource.DataSource.Factory
    private val manifestSequence = java.util.concurrent.atomic.AtomicLong()
    private val pendingManifests = java.util.concurrent.ConcurrentHashMap<String, ManifestTypeRequired>()
    private var isRebuildingPlayers = false
    private var configuredFloatOutput = false
    private var outputReconfigureJob: kotlinx.coroutines.Job? = null
    @Volatile
    private var lastBitPerfectMixerDevice: AudioDeviceInfo? = null

    private fun resolveActiveOutputDevice(): AudioDeviceInfo? {
        val manager = audioManager ?: return null
        val infos = runCatching { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull() ?: return null
        return AudioRouting.activeOf(infos, AudioRouting.selectedId.value)
    }

    private fun resolveActiveRouteKind(device: AudioDeviceInfo?): AudioRouting.Kind {
        if (device == null) return AudioRouting.Kind.PHONE
        return AudioRouting.kindOf(device.type) ?: AudioRouting.Kind.PHONE
    }

    private fun effectiveSkipSilenceEnabled(): Boolean =
        !userPreferencesManager.bitPerfectMode && userPreferencesManager.skipSilenceEnabled

    private fun applySkipSilenceSetting() {
        val enabled = effectiveSkipSilenceEnabled()
        if (::playerA.isInitialized) playerA.skipSilenceEnabled = enabled
        playerB?.skipSilenceEnabled = enabled
    }

    private fun platformMediaAudioAttributes(): android.media.AudioAttributes =
        android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

    private fun clearHardwareBitPerfectMixer() {
        val previousDevice = lastBitPerfectMixerDevice
        lastBitPerfectMixerDevice = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && previousDevice != null) {
            clearApi34MixerAttributes(previousDevice)
        }
        AudioOutputStatus.publishHardwareBitPerfect(active = false, detail = null)
    }

    private fun isAndroidAutoActive(): Boolean {
        if (!::autoConnectionTracker.isInitialized) return false
        val session = mediaSession
        return if (session != null) {
            autoConnectionTracker.refreshFromSession(session)
        } else {
            autoConnectionTracker.isAndroidAutoConnected.value
        }
    }

    private fun negotiateHardwareBitPerfectMixer(
        sampleRate: Int,
        media3Encoding: Int,
        channelCount: Int,
    ) {
        if (!userPreferencesManager.bitPerfectMode || isAndroidAutoActive()) {
            clearHardwareBitPerfectMixer()
            return
        }
        val activeDevice = resolveActiveOutputDevice()
        val previousDevice = lastBitPerfectMixerDevice
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            previousDevice != null &&
            previousDevice.id != activeDevice?.id
        ) {
            clearApi34MixerAttributes(previousDevice)
            lastBitPerfectMixerDevice = null
        }
        val routeKind = resolveActiveRouteKind(activeDevice)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            activeDevice == null ||
            routeKind != AudioRouting.Kind.USB
        ) {
            AudioOutputStatus.publishHardwareBitPerfect(active = false, detail = null)
            return
        }
        negotiateApi34UsbMixerAttributes(activeDevice, sampleRate, media3Encoding, channelCount)
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun clearApi34MixerAttributes(device: AudioDeviceInfo) {
        val manager = audioManager ?: return
        runCatching {
            manager.clearPreferredMixerAttributes(platformMediaAudioAttributes(), device)
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun negotiateApi34UsbMixerAttributes(
        device: AudioDeviceInfo,
        sampleRate: Int,
        media3Encoding: Int,
        channelCount: Int,
    ) {
        val manager = audioManager ?: return
        val supported = runCatching { manager.getSupportedMixerAttributes(device) }.getOrNull().orEmpty()
        val candidates = supported.mapIndexed { idx, attrs ->
            val fmt = attrs.format
            AudioOutputPolicy.MixerCandidate(
                index = idx,
                encoding = fmt.encoding,
                sampleRate = fmt.sampleRate,
                channelMask = fmt.channelMask,
                isBitPerfect = attrs.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT,
            )
        }
        val best = AudioOutputPolicy.selectBestBitPerfectMixerFormat(
            candidates = candidates,
            targetSampleRate = sampleRate,
            targetMedia3Encoding = media3Encoding,
            targetChannelCount = channelCount,
        )
        if (best == null) {
            clearApi34MixerAttributes(device)
            lastBitPerfectMixerDevice = null
            AudioOutputStatus.publishHardwareBitPerfect(
                active = false,
                detail = "OS mixer (USB DAC did not advertise API 34+ bit-perfect)",
            )
            return
        }
        val chosen = supported[best.index]
        val applied = runCatching {
            manager.setPreferredMixerAttributes(platformMediaAudioAttributes(), device, chosen)
        }.getOrDefault(false)
        if (applied) {
            lastBitPerfectMixerDevice = device
            val name = device.productName?.toString()?.takeIf { it.isNotBlank() } ?: "USB DAC"
            AudioOutputStatus.publishHardwareBitPerfect(
                active = true,
                detail = "$name · ${chosen.format.sampleRate} Hz",
            )
        } else {
            AudioOutputStatus.publishHardwareBitPerfect(
                active = false,
                detail = "OS mixer (USB DAC rejected bit-perfect mixer)",
            )
        }
    }

    private fun resolvePreferredOutputEncoding(format: Format): PcmEncoding? {
        if (isAndroidAutoActive()) {
            return PcmEncoding.PCM_16BIT
        }
        val activeDevice = resolveActiveOutputDevice()
        val routeKind = resolveActiveRouteKind(activeDevice)
        if (userPreferencesManager.bitPerfectMode) {
            val inputPcm = PrecisionAudioSink.mapToPcmEncoding(format.pcmEncoding)
            val routeSupports24Bit = activeDevice?.encodings?.contains(C.ENCODING_PCM_24BIT) == true
            val routeSupportsFloat = activeDevice?.encodings?.contains(AudioFormat.ENCODING_PCM_FLOAT) == true
            return AudioOutputPolicy.resolveBitPerfectEncoding(
                inputEncoding = inputPcm,
                routeKind = routeKind,
                routeSupports24Bit = routeSupports24Bit,
                routeSupportsFloat = routeSupportsFloat,
                isAndroidAutoActive = isAndroidAutoActive(),
            )
        }
        if (routeKind == AudioRouting.Kind.PHONE) {
            return PcmEncoding.PCM_16BIT
        }
        if (shouldEnableFloatOutput()) {
            return PcmEncoding.PCM_FLOAT
        }
        return null
    }

    private fun shouldEnableFloatOutput(): Boolean {
        val activeDevice = resolveActiveOutputDevice()
        val routeKind = resolveActiveRouteKind(activeDevice)
        val advertisesFloat = activeDevice?.encodings?.contains(AudioFormat.ENCODING_PCM_FLOAT) == true
        val effectiveMode = if (userPreferencesManager.bitPerfectMode) {
            OutputPcmMode.FLOAT_32
        } else {
            userPreferencesManager.outputPcmMode
        }
        return AudioOutputPolicy.shouldUseFloatOutput(
            requestedMode = effectiveMode,
            routeKind = routeKind,
            advertisesPcmFloat = advertisesFloat,
            isAndroidAutoActive = isAndroidAutoActive(),
        )
    }

    private fun requestOutputReconfiguration(forceRebuild: Boolean = false) {
        outputReconfigureJob?.cancel()
        outputReconfigureJob = serviceScope.launch {
            while (::crossfadeEngine.isInitialized && crossfadeEngine.isCrossfadingState) {
                delay(50)
            }
            val targetFloat = shouldEnableFloatOutput()
            if (forceRebuild || targetFloat != configuredFloatOutput) {
                rebuildPlayersForOutputPrecision(userPreferencesManager.outputPcmMode, forceRebuild = forceRebuild)
            }
        }
    }

    private fun createRenderersFactory(
        processor: SpatialAudioProcessor,
        transitionProcessor: TransitionFilterProcessor,
        isFloat: Boolean,
        isAudible: () -> Boolean,
    ): DefaultRenderersFactory {
        return object : DefaultRenderersFactory(this) {
            init {
                setEnableAudioFloatOutput(isFloat)
                setEnableDecoderFallback(true)
                // Audio-only players do not need an asynchronous callback thread per codec.
                forceDisableMediaCodecAsynchronousQueueing()
                setMediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
                    val selector = if (mimeType == MimeTypes.AUDIO_FLAC) {
                        ObsidianPlaybackService.PREFER_SOFTWARE
                    } else {
                        MediaCodecSelector.DEFAULT
                    }
                    val candidates = selector.getDecoderInfos(
                        mimeType,
                        requiresSecureDecoder,
                        requiresTunnelingDecoder,
                    )
                    if (mimeType == MimeTypes.AUDIO_FLAC) {
                        candidates.filterNot { AudioOutputPolicy.isUnsafeFloatFlacDecoder(it.name) }
                    } else {
                        candidates
                    }
                }
            }

            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): androidx.media3.exoplayer.audio.AudioSink {
                val defaultSink = DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams || enableFloatOutput)
                    .setAudioTrackBufferSizeProvider(
                        DefaultAudioTrackBufferSizeProvider.Builder()
                            .setMinPcmBufferDurationUs(750_000)
                            .setMaxPcmBufferDurationUs(1_500_000)
                            .setPcmBufferMultiplicationFactor(4)
                            .build()
                    )
                    .setAudioProcessorChain(
                        DefaultAudioSink.DefaultAudioProcessorChain(
                            emptyArray<androidx.media3.common.audio.AudioProcessor>(),
                            SilenceSkippingAudioProcessor(
                                1_000_000L,
                                SilenceSkippingAudioProcessor.DEFAULT_SILENCE_RETENTION_RATIO,
                                SilenceSkippingAudioProcessor.DEFAULT_MAX_SILENCE_TO_KEEP_DURATION_US,
                                SilenceSkippingAudioProcessor.DEFAULT_MIN_VOLUME_TO_KEEP_PERCENTAGE,
                                SilenceSkippingAudioProcessor.DEFAULT_SILENCE_THRESHOLD_LEVEL,
                            ),
                            SonicAudioProcessor(),
                        )
                    )
                    .build()

                // Each PrecisionAudioSink owns its own Spatial8dReverbProcessor so releasing a
                // superseded player/sink on ExoPlayer's thread can never wipe the active sink's
                // delay/reverb buffers during output precision or Auto route rebuilds.
                val fx8dRevProcessor = Spatial8dReverbProcessor().apply {
                    applyConfig(userPreferencesManager.spatial8dReverbConfigFlow.value)
                }
                val dspChain = DspChain(
                    spatial = processor,
                    spatial8dReverb = fx8dRevProcessor,
                    transition = transitionProcessor,
                )
                val sink = PrecisionAudioSink(
                    delegate = defaultSink,
                    dspChain = dspChain,
                    enableFloatOutput = enableFloatOutput,
                    preferredOutputEncodingProvider = { format -> resolvePreferredOutputEncoding(format) },
                    isAudible = isAudible,
                    isBitPerfectEnabled = { userPreferencesManager.bitPerfectMode },
                    onTargetConfigured = { configuredFormat, targetEncoding ->
                        negotiateHardwareBitPerfectMixer(
                            sampleRate = configuredFormat.sampleRate,
                            media3Encoding = targetEncoding.toMedia3PcmEncoding(),
                            channelCount = configuredFormat.channelCount,
                        )
                    },
                )
                if (processor === spatialAudioProcessorA) {
                    precisionAudioSinkA = sink
                } else {
                    precisionAudioSinkB = sink
                }
                return sink
            }

            override fun buildVideoRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                eventHandler: android.os.Handler,
                eventListener: androidx.media3.exoplayer.video.VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long,
                out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>
            ) {
                // Audio-only service: do not instantiate MediaCodecVideoRenderer.
                // Prevents hardware video decoder initialization failure (BAD_VALUE, c2.unisoc.vp9.decoder) on budget devices.
            }
        }
    }

    private fun createLoadControl(): androidx.media3.exoplayer.DefaultLoadControl {
        val cfg = loadControlConfigFor(userPreferencesManager.effectiveAudioQuality)
        return androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                cfg.minBufferMs,
                cfg.maxBufferMs,
                cfg.bufferForPlaybackMs,
                cfg.bufferForPlaybackAfterRebufferMs
            )
            .setTargetBufferBytes(cfg.targetBufferBytes)
            .setPrioritizeTimeOverSizeThresholds(cfg.prioritizeTimeOverSizeThresholds)
            .setBackBuffer(10_000, /* retainBackBufferFromKeyframe = */ true)
            .build()
    }

    private fun createPlayer(
        renderersFactory: DefaultRenderersFactory,
        handleAudioFocus: Boolean
    ): ExoPlayer {
        val trackSelector = androidx.media3.exoplayer.trackselection.DefaultTrackSelector(this).apply {
            parameters = buildUponParameters()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                .build()
        }
        return ExoPlayer.Builder(this, renderersFactory)
            .setTrackSelector(trackSelector)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(this)
                    .setDataSourceFactory(sharedDataSourceFactory)
                    .setLoadErrorHandlingPolicy(object : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy() {
                        override fun getRetryDelayMsFor(
                            loadErrorInfo: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
                        ): Long {
                            // Hand rejected URLs to the existing track recovery path immediately.
                            if (shouldSkipPassthroughFallback(httpResponseCodeOf(loadErrorInfo.exception)) ||
                                findCausalException<ManifestTypeRequired>(loadErrorInfo.exception) != null ||
                                findCausalException<CacheOriginMismatchReopen>(loadErrorInfo.exception) != null ||
                                findCausalException<AudioStreamRepository.NonRetryableStreamException>(loadErrorInfo.exception) != null ||
                                loadErrorInfo.errorCount > 1
                            ) return C.TIME_UNSET
                            return super.getRetryDelayMsFor(loadErrorInfo)
                        }
                    })
            )
            .setAudioAttributes(sharedAudioAttributes, handleAudioFocus)
            .setHandleAudioBecomingNoisy(handleAudioFocus)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setLoadControl(createLoadControl())
            .build()
    }

    private fun rebuildPlayersForOutputPrecision(mode: OutputPcmMode, forceRebuild: Boolean = false) {
        if (isRebuildingPlayers) return
        isRebuildingPlayers = true
        serviceScope.launch {
            try {
                // Wait for any active crossfade to settle before rebuilding renderers
                while (::crossfadeEngine.isInitialized &&
                    (crossfadeEngine.isTransitionOrHoldActive || crossfadeEngine.isHotSwappingActive)
                ) {
                    delay(50)
                }
                val isFloat = shouldEnableFloatOutput()
                if (!forceRebuild && isFloat == configuredFloatOutput) {
                    return@launch
                }

                val oldActive = activeExoPlayerOrNull() ?: playerA
                val oldStandby = if (oldActive === playerA) playerB else playerA
                val initialVol = oldActive.volume
                // Smoothly micro-fade out old active player to prevent hardware DAC pop / click
                if (oldActive.isPlaying && initialVol > 0.05f) {
                    for (step in 1..4) {
                        oldActive.volume = initialVol * (1f - step / 4f)
                        delay(10)
                    }
                }
                // Capture after the suspending fade. A user seek, pause or queue edit wins.
                if (activePlayerOrNull() !== oldActive || crossfadeEngine.isTransitionOrHoldActive ||
                    crossfadeEngine.isHotSwappingActive
                ) {
                    if (activePlayerOrNull() === oldActive) oldActive.volume = initialVol
                    return@launch
                }
                val wasPlaying = oldActive.playWhenReady
                val position = oldActive.currentPosition.coerceAtLeast(0L)
                val currentIndex = oldActive.currentMediaItemIndex.takeIf { it != C.INDEX_UNSET } ?: 0
                val items = List(oldActive.mediaItemCount) { oldActive.getMediaItemAt(it) }

                val rfA = createRenderersFactory(spatialAudioProcessorA, transitionFilterProcessorA, isFloat, isAudible = { (activePlayerOrNull() ?: playerA) === playerA })

                val newPlayerA = try {
                    createPlayer(rfA, true)
                } catch (e: Exception) {
                    oldActive.volume = initialVol
                    throw e
                }

                newPlayerA.skipSilenceEnabled = effectiveSkipSilenceEnabled()
                newPlayerA.repeatMode = oldActive.repeatMode
                newPlayerA.shuffleModeEnabled = oldActive.shuffleModeEnabled
                newPlayerA.playbackParameters = oldActive.playbackParameters
                newPlayerA.volume = if (wasPlaying) 0f else initialVol
                if (items.isNotEmpty()) {
                    newPlayerA.setMediaItems(items, currentIndex.coerceIn(items.indices), position)
                }

                oldActive.removeListener(playerListener)
                oldStandby?.removeListener(playerListener)
                oldActive.playWhenReady = false
                configuredFloatOutput = isFloat
                playerA = newPlayerA
                playerB = null
                precisionAudioSinkB = null
                transferActiveAnalyticsListeners(oldActive, newPlayerA)
                mediaSession?.let { session ->
                    val facade = sessionFacade
                    if (facade != null) {
                        facade.switchTo(newPlayerA)
                    } else {
                        session.player = newPlayerA
                    }
                    crossfadeEngine.attach(newPlayerA, null, session)
                }
                oldActive.release()
                oldStandby?.release()
                // Bind Spatial Audio and JadooDSP on newPlayerA's session BEFORE prepare()/play()
                // so the first rendered buffers do not bypass effects or double-attach 20ms later.
                if (userPreferencesManager.bitPerfectMode) {
                    spatialAudioEngine.closeSession()
                } else {
                    spatialAudioEngine.attachPlayerA(newPlayerA.audioSessionId)
                }
                applySpatialAudio()
                updateAudioEffectSession(forcePreparingSession = items.isNotEmpty())
                newPlayerA.addListener(playerListener)
                if (items.isNotEmpty()) {
                    newPlayerA.prepare()
                    if (wasPlaying) {
                        newPlayerA.play()
                        serviceScope.launch {
                            for (step in 1..4) {
                                delay(10)
                                if (activePlayerOrNull() !== newPlayerA) return@launch
                                newPlayerA.volume = initialVol * step / 4f
                            }
                        }
                    }
                    crossfadeEngine.onQueueChanged()
                }
                updateLikeButton()

                val routeKind = resolveActiveRouteKind(resolveActiveOutputDevice())
                Log.d("ObsidianService", "Rebuilt AudioTrack sink for OutputPrecision: $mode (float=$isFloat, route=$routeKind)")
            } catch (e: Exception) {
                Log.e("ObsidianService", "Failed to rebuild players for OutputPrecision: $mode", e)
            } finally {
                isRebuildingPlayers = false
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Android can create the service with a plain Application during a restore.
        if (!::audioStreamRepository.isInitialized) {
            Log.w("ObsidianService", "Playback unavailable outside the initialized application")
            stopSafelyAfterForegroundStart()
            return
        }

        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        wakeLock = powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Obsidian::PlaybackWakeLock")?.apply {
            setReferenceCounted(false)
        }

        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        setupHeadsetDetection()

        // ── Notification provider (unchanged layout logic) ────────────────────
        val notificationProvider = object : DefaultMediaNotificationProvider(this) {
            override fun getNotificationChannelInfo(): MediaNotification.Provider.NotificationChannelInfo =
                MediaNotification.Provider.NotificationChannelInfo(
                    DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
                    getString(R.string.app_name)
                )

            override fun getMediaButtons(
                session: MediaSession,
                playerCommands: Player.Commands,
                customLayout: ImmutableList<CommandButton>,
                showPauseButton: Boolean
            ): ImmutableList<CommandButton> {
                val defaultButtons = super.getMediaButtons(session, playerCommands, customLayout, showPauseButton)
                val likeButton    = customLayout.find { it.sessionCommand?.customAction == "ACTION_LIKE" }
                val prevButton    = defaultButtons.find { it.playerCommand == Player.COMMAND_SEEK_TO_PREVIOUS }
                val playPause     = defaultButtons.find { it.playerCommand == Player.COMMAND_PLAY_PAUSE }
                val nextButton    = defaultButtons.find { it.playerCommand == Player.COMMAND_SEEK_TO_NEXT }
                val repeatButton  = defaultButtons.find { it.playerCommand == Player.COMMAND_SET_REPEAT_MODE }

                val buttons = mutableListOf<CommandButton>()
                if (prevButton   != null) buttons.add(prevButton)
                if (playPause    != null) buttons.add(playPause)
                if (nextButton   != null) buttons.add(nextButton)
                if (repeatButton != null) buttons.add(repeatButton)
                if (likeButton   != null) buttons.add(likeButton)
                for (btn in defaultButtons) { if (!buttons.contains(btn)) buttons.add(btn) }
                return ImmutableList.copyOf(buttons)
            }
        }
        notificationProvider.setSmallIcon(R.drawable.ic_notification)
        val safeNotificationProvider = object : MediaNotification.Provider {
            override fun getNotificationChannelInfo(): MediaNotification.Provider.NotificationChannelInfo =
                notificationProvider.notificationChannelInfo

            override fun createNotification(
                mediaSession: MediaSession,
                mediaButtonPreferences: ImmutableList<CommandButton>,
                actionFactory: MediaNotification.ActionFactory,
                onNotificationChangedCallback: MediaNotification.Provider.Callback
            ): MediaNotification {
                val player = activePlayerOrNull() ?: mediaSession.player
                val generation = ++notificationGeneration
                val requestedId = player.currentMediaItem?.queueEntryId()
                val requestedPlayWhenReady = player.playWhenReady
                val safeCallback = MediaNotification.Provider.Callback { updated ->
                    // A late bitmap must not restart the service for a stale notification.
                    if (generation != notificationGeneration ||
                        this@ObsidianPlaybackService.mediaSession !== mediaSession ||
                        player.playbackState == Player.STATE_IDLE ||
                        player.playbackState == Player.STATE_ENDED ||
                        (activePlayerOrNull() ?: mediaSession.player) !== player ||
                        !isCurrentNotificationArtwork(
                            requestedId, player.currentMediaItem?.queueEntryId(),
                            requestedPlayWhenReady, player.playWhenReady
                        )
                    ) return@Callback
                    // Media3 1.10+ catches foreground-start denials from this async callback
                    // and reports them through MediaSessionService.Listener.
                    onNotificationChangedCallback.onNotificationChanged(updated)
                }
                return notificationProvider.createNotification(
                    mediaSession,
                    mediaButtonPreferences,
                    actionFactory,
                    safeCallback
                )
            }

            override fun handleCustomCommand(
                session: MediaSession,
                action: String,
                extras: Bundle
            ): Boolean = notificationProvider.handleCustomCommand(session, action, extras)
        }
        setMediaNotificationProvider(safeNotificationProvider)
        setListener(object : Listener {
            override fun onForegroundServiceStartNotAllowedException() {
                onPromotionDenied()
            }
        })

        // 🎵 Shared audio attributes
        sharedAudioAttributes = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .build()

        // ── Shared resolving data source factory (OkHttp for high-throughput crackle-free FLAC streaming)
        // No fixed callTimeout here: open-ended Lossless/ALAC HTTP streams run for minutes across chunks/pauses.
        val okHttpClient = com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(25, java.util.concurrent.TimeUnit.SECONDS)
            .writeTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        // No factory-level user agent: set per-request to avoid contradictory duplicate headers
        val httpDataSourceFactory = androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(okHttpClient)

        // Adaptive chunk sizes: 256KB on Data Saver/Low (arrives 4x faster), 512KB on Medium, 1024KB on High/Lossless
        val chunkedDataSourceFactory = ChunkedDataSource.Factory(
            upstream = httpDataSourceFactory,
            chunkBytesProvider = {
                when (userPreferencesManager.effectiveAudioQuality) {
                    com.varun.obsidian.core.settings.AudioQuality.LOW -> 256L * 1024L
                    com.varun.obsidian.core.settings.AudioQuality.MEDIUM -> 512L * 1024L
                    com.varun.obsidian.core.settings.AudioQuality.HIGH,
                    com.varun.obsidian.core.settings.AudioQuality.LOSSLESS,
                    com.varun.obsidian.core.settings.AudioQuality.MONOCHROME_LOSSLESS -> 1024L * 1024L
                }
            },
            maxRangeBytesProvider = { url ->
                com.varun.obsidian.core.sources.YouTubeInnertubeResolver.maxRangeBytesForStreamUrl(url)
            },
            onStreamRefused = { url, statusCode ->
                val vid = StreamContainer.mediaIdForUrl(url) ?: resolvingMediaId
                audioStreamRepository.onStreamHttpRefused(url, statusCode, vid)
            },
        )

        val defaultDataSourceFactory = DefaultDataSource.Factory(this, chunkedDataSourceFactory)

        AudioCache.init(applicationContext)
        val resolvingFactory = ResolvingDataSource.Factory(
            defaultDataSourceFactory,
            ResolvingDataSource.Resolver { dataSpec ->
                if (dataSpec.uri.scheme == "youtube") {
                    AudioStreamRepository.unwrapLocalUriFromYouTubeScheme(dataSpec.uri)?.let { localUri ->
                        return@Resolver dataSpec.buildUpon().setUri(localUri).build()
                    }
                    val videoId = dataSpec.uri.host
                    if (videoId != null) {
                        val manifestKey = dataSpec.uri.toString()
                        pendingManifests[manifestKey]?.let { ready ->
                            StreamContainer.served(videoId, ready.resolvedUri.toString())
                            return@Resolver dataSpec.buildUpon()
                                .setUri(ready.resolvedUri)
                                .setHttpRequestHeaders(dataSpec.httpRequestHeaders + ready.headers)
                                .build()
                        }
                        if (AudioStreamRepository.isNonYouTubeMediaId(videoId)) {
                            throw java.io.IOException("Cannot resolve non-YouTube mediaId via youtube:// scheme ($videoId)")
                        }
                        val uriDirect = dataSpec.uri.getQueryParameter("direct") == "1" ||
                            dataSpec.uri.getQueryParameter("fallback") == "1"
                        val resolvedTarget = SourceResolver.targetIn(dataSpec.uri).takeIf { it.title.isNotBlank() }
                            ?: mediaItemTargets[videoId]
                            ?: audioStreamRepository.getTarget(videoId)
                        val target = when {
                            uriDirect && resolvedTarget != null && !resolvedTarget.isDirectYouTube ->
                                resolvedTarget.copy(isDirectYouTube = true)
                            uriDirect && resolvedTarget == null ->
                                com.varun.obsidian.core.sources.TrackMatcher.Target(title = "", isDirectYouTube = true)
                            else -> resolvedTarget
                        }
                        val preferLocalDownload = dataSpec.uri.getQueryParameter("prefer_download") == "1"
                        val isPrefetchRequest = dataSpec.uri.getQueryParameter("prefetch") == "1"
                        val isStandbyRequest = isPrefetchRequest || (::crossfadeEngine.isInitialized && crossfadeEngine.isResolvingForStandby(videoId))
                        resolvingMediaId = videoId
                        val resolved = try {
                            runBlocking(Dispatchers.IO) {
                                withTimeoutOrNull(STREAM_RESOLVE_TIMEOUT_MS) {
                                    Result.success(
                                        audioStreamRepository.getStream(
                                            videoId = videoId,
                                            target = target,
                                            preferLocalDownload = preferLocalDownload,
                                            isUserInitiated = !isStandbyRequest,
                                        )
                                    )
                                }
                            }
                        } finally {
                            if (resolvingMediaId == videoId) resolvingMediaId = null
                        } ?: throw java.io.IOException("Stream resolution timed out after ${STREAM_RESOLVE_TIMEOUT_MS}ms for $videoId")
                        val stream = resolved.getOrThrow()
                        if (stream != null) {
                            val isAltServed = StreamContainer.isAlternative(videoId, stream.url)
                            StreamContainer.served(videoId, stream.url)
                            val originOk = AudioCache.recordServed(
                                dataSpec = dataSpec,
                                resolvedUrl = stream.url,
                                isAlternative = isAltServed,
                            )
                            if (!originOk && dataSpec.uri.getQueryParameter("direct") == null &&
                                dataSpec.uri.getQueryParameter("fallback") == null &&
                                dataSpec.uri.getQueryParameter("manifest_reopen") == null &&
                                (dataSpec.uri.getQueryParameter(QualityUpgrade.MARKER)?.removePrefix("hifi-")?.toIntOrNull() ?: 0) < 3
                            ) {
                                // Stop before CacheDataSource appends mismatched container bytes into the locked span.
                                throw CacheOriginMismatchReopen(
                                    requestUri = dataSpec.uri,
                                    mediaId = videoId,
                                    reopenAsDirectYouTube = !isAltServed,
                                )
                            }
                            val inferredHeaders =
                                com.varun.obsidian.core.sources.YouTubeInnertubeResolver.clientHeadersForStreamUrl(stream.url)
                            val effectiveHeaders = com.varun.obsidian.core.sources.StreamHealthProber
                                .mergeHeadersForProbe(stream.url, stream.headers)
                            val builder = dataSpec.buildUpon()
                                .setUri(android.net.Uri.parse(stream.url))
                            val hasUserAgent = effectiveHeaders.keys.any { it.equals("User-Agent", ignoreCase = true) } ||
                                dataSpec.httpRequestHeaders.keys.any { it.equals("User-Agent", ignoreCase = true) }
                            val isLocalStream = AudioStreamRepository.isLocalMediaId(videoId) ||
                                stream.url.startsWith("file:") ||
                                stream.url.startsWith("content:")
                            if (effectiveHeaders.isNotEmpty() || (!hasUserAgent && !isLocalStream) || inferredHeaders.isNotEmpty()) {
                                val combinedHeaders = HashMap<String, String>(dataSpec.httpRequestHeaders).apply {
                                    putAll(effectiveHeaders)
                                    if (!hasUserAgent && !isLocalStream) {
                                        put("User-Agent", DEFAULT_STREAM_USER_AGENT)
                                    }
                                }
                                builder.setHttpRequestHeaders(combinedHeaders)
                            }
                            val ready = builder.build()
                            val manifestMime = StreamContainer.manifestMimeOf(stream.url)
                            if (manifestMime != null &&
                                dataSpec.uri.getQueryParameter("manifest_reopen") == null
                            ) {
                                // Stop before the progressive extractor reads playlist bytes.
                                throw ManifestTypeRequired(dataSpec.uri, ready.uri, ready.httpRequestHeaders, manifestMime)
                            }
                            return@Resolver ready
                        } else {
                            val cm = getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                            val isOnline = cm?.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
                            if (!isOnline) {
                                val msg = if (preferLocalDownload) {
                                    "Downloaded file is missing or unreadable. Reconnect to stream or re-download it."
                                } else {
                                    "This song is not downloaded and you are offline."
                                }
                                showPlaybackErrorToast(msg)
                            }
                            audioStreamRepository.failureReasonAfterEmptyStream(videoId, isStandby = isStandbyRequest)?.let { reason ->
                                throw AudioStreamRepository.NonRetryableStreamException(
                                    reason = reason,
                                    message = audioStreamRepository.userMessageFor(reason),
                                )
                            }
                            throw java.io.IOException("Stream extraction failed for $videoId (isOnline=$isOnline)")
                        }
                    }
                }
                val urlStr = dataSpec.uri.toString()
                val host = dataSpec.uri.host?.lowercase(java.util.Locale.ROOT).orEmpty()
                if ((dataSpec.uri.scheme == "http" || dataSpec.uri.scheme == "https") &&
                    (host.endsWith("googlevideo.com") || host.endsWith("youtube.com")) &&
                    !dataSpec.httpRequestHeaders.keys.any { it.equals("User-Agent", ignoreCase = true) }
                ) {
                    val clientHeaders = com.varun.obsidian.core.sources.YouTubeInnertubeResolver.clientHeadersForStreamUrl(urlStr)
                    if (clientHeaders.isNotEmpty()) {
                        val combined = HashMap<String, String>(dataSpec.httpRequestHeaders).apply {
                            putAll(clientHeaders)
                        }
                        return@Resolver dataSpec.buildUpon().setHttpRequestHeaders(combined).build()
                    }
                }
                dataSpec
            }
        )
        AudioCache.setUpstream(resolvingFactory)
        sharedDataSourceFactory = AudioCache.playbackFactory(
            upstream = resolvingFactory,
            offlineHasDownload = { id -> downloadRepository.hasCachedCompletedDownload(id) },
        )

        // ── Renderers factories (with SpatialAudioProcessor & OutputPrecision) ──
        configuredFloatOutput = shouldEnableFloatOutput()
        val renderersFactoryA = createRenderersFactory(spatialAudioProcessorA, transitionFilterProcessorA, configuredFloatOutput, isAudible = { (activePlayerOrNull() ?: playerA) === playerA })

        // ── Player A (active; standby playerB is lazily allocated in ensureStandbyPlayer()) ──
        playerA = createPlayer(renderersFactoryA, true)
        playerA.skipSilenceEnabled = effectiveSkipSilenceEnabled()

        // ── Audio-path diagnostics (debug builds) ─────────────────────────────
        // Logs the ACTUAL decoder output format (codec, sample rate, channel count, PCM
        // encoding) and audio underruns per player, so FLAC/lossless claims can be
        // verified against reality in logcat. No output format is ever forced here —
        // Media3's sink keeps negotiating the device's real capabilities.
        telemetryListener = object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onAudioDecoderInitialized(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                val activePlayer = activePlayerOrNull() ?: playerA
                val currentMediaId = activePlayer.currentMediaItem?.mediaId
                NerdStats.recordDecoder(currentMediaId, decoderName)
            }

            override fun onAudioInputFormatChanged(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                format: androidx.media3.common.Format,
                decoderReuse: androidx.media3.exoplayer.DecoderReuseEvaluation?
            ) {
                val activePlayer = activePlayerOrNull() ?: playerA
                publishDecoderInputFormat(format, activePlayer.currentMediaItem?.mediaId)
            }
        }
        playerA.addAnalyticsListener(telemetryListener)

        if (com.varun.obsidian.BuildConfig.VERBOSE_LOGGING) {
            val analyticsListener = object : androidx.media3.exoplayer.analytics.AnalyticsListener {
                override fun onPlaybackStateChanged(
                    eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                    state: Int
                ) {
                    if (state == androidx.media3.common.Player.STATE_READY) {
                        val activePlayer = activePlayerOrNull() ?: playerA
                        // Duration + speed truth for the Lossless timing audit: Media3's
                        // reported duration must match the source (~3 min stays ~3 min)
                        // and speed must always be 1.0.
                        android.util.Log.d("ObsidianAudioPath",
                            "media3-ready durA=${playerA.duration} durB=${playerB?.duration ?: -1L}" +
                                " speed=${playerA.playbackParameters.speed}/${playerB?.playbackParameters?.speed ?: 1f}" +
                                " posMs=${eventTime.currentPlaybackPositionMs}")
                        val cur = activePlayer.currentMediaItem?.localConfiguration?.uri?.toString()
                        if (NerdStats.isLosslessFileUri(cur)) {
                            android.util.Log.i("ObsidianAudioPath",
                                "LOSSLESS_PLAYBACK_STARTED mediaId=${activePlayer.currentMediaItem?.mediaId} durMs=${activePlayer.duration} speed=${activePlayer.playbackParameters.speed}")
                        }
                    }
                }
                override fun onAudioInputFormatChanged(
                    eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                    format: androidx.media3.common.Format,
                    decoderReuse: androidx.media3.exoplayer.DecoderReuseEvaluation?
                ) {
                    val activePlayer = activePlayerOrNull() ?: playerA
                    val mediaId = activePlayer.currentMediaItem?.mediaId
                    val quality = mediaId?.let { audioQualityStore.qualityFor(it) }
                    val stats = NerdStats.current.value
                    val bits = formatAudioBitsLabel(format.pcmEncoding, quality?.bitDepth ?: stats?.bitDepth)
                    val bitrate = resolveAudioBitrateBps(
                        format.bitrate,
                        format.averageBitrate,
                        stats?.bitrateKbps ?: stats?.claimed?.kbps,
                    )
                    android.util.Log.d(
                        "ObsidianAudioPath",
                        "audio-in codec=${format.sampleMimeType} sr=${format.sampleRate} ch=${format.channelCount} " +
                            "bits=$bits br=$bitrate posMs=${eventTime.currentPlaybackPositionMs}"
                    )
                }

                override fun onAudioUnderrun(
                    eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                    bufferSize: Int,
                    bufferSizeBytes: Long,
                    elapsedSinceLastFeedMs: Long
                ) {
                    android.util.Log.w("ObsidianAudioPath",
                        "AUDIO UNDERRUN bufferSize=$bufferSize (${bufferSizeBytes}B) sinceFeedMs=$elapsedSinceLastFeedMs")
                }
            }
            verboseAnalyticsListener = analyticsListener
            playerA.addAnalyticsListener(analyticsListener)
        }

        // ── Spatial Audio & Dolby Atmos Engine ────────────────────────────────
        spatialAudioEngine = SpatialAudioEngine(this)
        updateAudioEffectSession()

        // ── Shared Player Listener ────────────────────────────────────────────
        playerListener = object : Player.Listener {
            override fun onRepeatModeChanged(repeatMode: Int) {
                updateLikeButton()
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                activeUpgradeJob?.cancel(null)
                inFlightUpgradeId = null
                inFlightUpgradeTier = null
                errorRecoveryJob?.cancel()
                errorRecoveryJob = null
                streamRetryState.onTrackChanged(streamRetryKey(mediaItem))
                NerdStats.setActiveMediaId(mediaItem?.mediaId)
                val activeForTransition = activePlayerOrNull() ?: playerA
                val previousMediaId = lastObservedMediaId
                lastObservedMediaId = mediaItem?.mediaId
                val transitionUri = mediaItem?.localConfiguration?.uri
                val transitionUriStr = transitionUri?.toString().orEmpty()
                val isSameTrackFallbackReplacement =
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                        mediaItem?.mediaId != null &&
                        mediaItem.mediaId == previousMediaId &&
                        (transitionUri?.getQueryParameter("direct") == "1" ||
                            transitionUri?.getQueryParameter("fallback") == "1") &&
                        activeForTransition.currentPosition > 1_500L

                stripStaleDirectFlagsForFreshStart(
                    player = activeForTransition,
                    currentId = mediaItem?.mediaId,
                    reason = reason,
                    preserveCurrentDirectFallback = isSameTrackFallbackReplacement,
                )

                mediaItem?.mediaId?.let { id ->
                    val currentItemNow = activeForTransition.currentMediaItem
                    val currentUriStr = currentItemNow?.localConfiguration?.uri?.toString().orEmpty()
                    val isDirectRetryNow = isSameTrackFallbackReplacement ||
                        currentUriStr.contains("direct=1") ||
                        currentUriStr.contains("fallback=1")
                    val rendition = currentItemNow?.localConfiguration?.uri?.getQueryParameter(QualityUpgrade.MARKER)
                    QualityUpgrade.onPlaybackStarted(id, rendition)
                    val alreadyLosslessOrAtmos =
                        QualityUpgrade.forcedStream(id) != null ||
                            audioQualityStore.qualityFor(id)?.lossless == true
                    if (!isDirectRetryNow && !alreadyLosslessOrAtmos) {
                        autoHotSwapRetryCounts.remove(id)
                        QualityUpgrade.prepareFreshPlaybackAttempt(
                            id,
                            preserveScanNewerThanMs = QualityUpgrade.LOAD_HANDOFF_DEDUP_MS,
                        )
                    }
                }
                publishLocalFileQuality(mediaItem)
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    // Gapless playback opens the next track's decoder ahead of time, so its format was
                    // reported while the previous track was still current. Attribute it to this track.
                    (activeForTransition as? ExoPlayer)?.audioFormat?.let {
                        publishDecoderInputFormat(it, mediaItem?.mediaId)
                    }
                }
                updateAudioEffectSession()
                updateLikeButton()

                val activePlayer = activePlayerOrNull() ?: playerA
                val activeSink = if (activePlayer === playerA) precisionAudioSinkA else precisionAudioSinkB
                val currentId = mediaItem?.mediaId
                val nextId = if (activePlayer.hasNextMediaItem()) {
                    val nextIdx = activePlayer.nextMediaItemIndex
                    if (nextIdx != androidx.media3.common.C.INDEX_UNSET) activePlayer.getMediaItemAt(nextIdx).mediaId else null
                } else null
                activeSink?.dspChain?.loudness?.track(currentId, nextId)
                QualityUpgrade.cancelStaleSearches(activeUpgradeWindowIds(activePlayer))

                // Notify engine that the queue position changed → re-prepare standby
                if (stallRecoveryTrackId != mediaItem?.queueEntryId()) {
                    stallRecoveryTrackId = mediaItem?.queueEntryId()
                    stallRecoveriesOnTrack = 0
                }
                monitorPlaybackRecovery()
                bufferingWatchdogJob?.cancel()
                bufferingWatchdogJob = null
                scheduleBufferingWatchdog()
                currentId?.let { queueManager.updateCurrentSeed(it) }
                maybeFetchMoreRadioTracks()
                syncLocks()
                crossfadeEngine.onQueueChanged()
                syncDirectSourceWindow(activePlayer)
                prewarmUpcomingStreams()
                scheduleUpgradeCheckForActiveTrack(activePlayer)
            }

            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                // Queue items added/removed
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                    crossfadeEngine.onQueueChanged()
                    prewarmUpcomingStreams()
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                val activePlayer = activePlayerOrNull() ?: playerA
                if (oldPosition.mediaItemIndex != newPosition.mediaItemIndex) {
                    queueManager.recordListeningOutcome(oldPosition.mediaItem, oldPosition.positionMs, reason)
                }
                val sameTrackRestart = reason == Player.DISCONTINUITY_REASON_SEEK &&
                    oldPosition.mediaItemIndex == newPosition.mediaItemIndex &&
                    oldPosition.positionMs > 2_500L &&
                    newPosition.positionMs < 1_500L
                if (!sameTrackRestart) return
                val currentItem = activePlayer.currentMediaItem ?: return
                val mediaId = currentItem.mediaId
                if (mediaId.isBlank() || AudioStreamRepository.isLocalMediaId(mediaId)) return
                val uriStr = currentItem.localConfiguration?.uri?.toString().orEmpty()
                if (uriStr.startsWith("file:") || uriStr.startsWith("content:")) return
                val alreadyLossless =
                    QualityUpgrade.forcedStream(mediaId) != null ||
                        audioQualityStore.qualityFor(mediaId)?.lossless == true
                if (!alreadyLossless && !QualityUpgrade.isPending(mediaId)) {
                    QualityUpgrade.prepareFreshPlaybackAttempt(mediaId)
                    if (uriStr.contains("direct=1") || uriStr.contains("fallback=1")) {
                        directFallbackMediaIds -= mediaId
                        val cleanUri = PlaybackFallback.withoutDirectFlags(uriStr)
                        val cleanItem = currentItem.buildUpon()
                            .setUri(Uri.parse(cleanUri))
                            .setMimeType(null)
                            .build()
                        val idx = activePlayer.currentMediaItemIndex
                        if (idx in 0 until activePlayer.mediaItemCount) {
                            activePlayer.replaceMediaItem(idx, cleanItem)
                            activePlayer.seekTo(idx, newPosition.positionMs.coerceAtLeast(0L))
                            activePlayer.prepare()
                        }
                    }
                    scheduleUpgradeCheckForActiveTrack(activePlayer)
                }
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                updateAudioEffectSession()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                updateAudioEffectSession()
                if (!playWhenReady) {
                    errorRecoveryJob?.cancel()
                    errorRecoveryJob = null
                }
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST ||
                    reason == Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE
                ) {
                    // Clear auto-resume on explicit user action, never during our own headset disconnect pause
                    if (HeadsetConnectionTracker.shouldClearAutoResumeOnPlayWhenReadyChange(reason, isProgrammaticHeadsetPause)) {
                        headsetTracker.clearPendingAutoResume()
                    }
                    if (playWhenReady) {
                        consecutiveTrackSkipsOnError = 0
                        val activePlayer = activePlayerOrNull() ?: playerA
                        val item = activePlayer.currentMediaItem
                        val wasExhausted = item != null && streamRetryState.onUserPlayRequested(streamRetryKey(item))
                        if (item != null && (wasExhausted || activePlayer.playbackState == Player.STATE_IDLE)) {
                            stallRecoveriesOnTrack = 0
                            audioStreamRepository.clearFailures(item.mediaId)
                            if (wasExhausted) audioStreamRepository.invalidateStreamOnly(item.mediaId)
                        }
                        if (item != null && activePlayer.playbackState == Player.STATE_IDLE) activePlayer.prepare()
                    }
                } else if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) {
                    // Earbuds unplugged / removed
                    headsetTracker.onBecomingNoisy(SystemClock.elapsedRealtime())
                }
                syncLocks()
                scheduleBufferingWatchdog()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                monitorPlaybackRecovery()
                updateAudioEffectSession()
                syncLocks()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                updateAudioEffectSession()
                syncLocks()
                scheduleBufferingWatchdog()
                if (playbackState == Player.STATE_ENDED && queueManager.radioModeActive()) {
                    maybeFetchMoreRadioTracks()
                }
                if (playbackState == Player.STATE_READY) {
                    val player = activePlayerOrNull() ?: playerA
                    val item = player.currentMediaItem
                    if (item != null) {
                        val durationMs = player.duration
                        val uriString = item.localConfiguration?.uri?.toString().orEmpty()
                        val isAlternative = PlaybackFallback.isAlternative(uriString, item.mediaId)
                        if (isAlternative && durationMs in 1..45_000L) {
                            val target = audioStreamRepository.getTarget(item.mediaId)
                            val expectedSec = target?.durationSec ?: 0
                            if (expectedSec > 45 || expectedSec == 0) {
                                Log.w("ObsidianService", "Alternative source served preview duration (${durationMs}ms) for ${item.mediaId}; auto-recovering to native YouTube.")
                                val fallbackItem = item.toYouTubeFallbackMediaItem()
                                if (fallbackItem != null) {
                                    val curPos = player.currentPosition
                                    player.replaceMediaItem(player.currentMediaItemIndex, fallbackItem)
                                    player.seekTo(curPos)
                                    player.prepare()
                                }
                            }
                        }
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                bufferingWatchdogJob?.cancel()
                bufferingWatchdogJob = null

                val active = activePlayerOrNull() ?: playerA
                val failedItem = active.currentMediaItem
                val videoId = failedItem?.mediaId
                val entryId = failedItem?.queueEntryId()
                val retryKey = streamRetryKey(failedItem)
                errorRecoveryJob?.cancel()
                errorRecoveryJob = null
                if (!active.playWhenReady) return
                val position = active.currentPosition.coerceAtLeast(0L)
                val uri = failedItem?.localConfiguration?.uri
                val uriString = uri?.toString() ?: ""

                val manifestRequest = findCausalException<ManifestTypeRequired>(error)
                if (manifestRequest != null && failedItem != null &&
                    !streamRetryState.isExhausted(retryKey) &&
                    replayAsManifest(active, failedItem, uri, position, required = manifestRequest)
                ) return

                val originMismatch = findCausalException<CacheOriginMismatchReopen>(error)
                if (originMismatch != null && failedItem != null && originMismatch.mediaId == videoId) {
                    if (reopenForCacheOriginMismatch(active, failedItem, uri, position, originMismatch, isStandby = false)) {
                        return
                    }
                }

                // If a downloaded file was deleted, had permission revoked, or is corrupt/unreadable,
                // forget the stale download record and stream online (when connected) instead of failing.
                val isRecoverableLocalError = error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                if (isRecoverableLocalError &&
                    failedItem != null &&
                    restreamMissingLocalFile(active, failedItem, uri, position)
                ) return

                Log.e("ObsidianService", "Playback error in service: ${error.errorCodeName} (${error.errorCode})", error)
                NerdStats.recordPlaybackState("Error (${error.errorCodeName})")
                // 1. If served a DASH/HLS manifest through progressive extractor, reopen properly as manifest
                //    BEFORE clearing StreamContainer or burning StreamRetryState attempts.
                if (!streamRetryState.isExhausted(retryKey) &&
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED &&
                    failedItem != null &&
                    replayAsManifest(active, failedItem, uri, position)
                ) {
                    Log.w("ObsidianService", "Reopening manifest after container unsupported error for $videoId")
                    return
                }

                val status = httpResponseCodeOf(error)
                val isEof = isEofThrowable(error)
                val isMalformedContainer =
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
                val lastServedUrl = if (videoId != null) StreamContainer.lastServedUrl(videoId) else null
                if (status == 401 &&
                    com.varun.obsidian.core.sources.monochrome.MonochromeSource.isMonochromeHostUrl(lastServedUrl ?: uriString)
                ) {
                    val failedToken = com.varun.obsidian.core.sources.monochrome.MonochromeSource
                        .extractSessionTokenFromUrl(lastServedUrl ?: uriString)
                    com.varun.obsidian.core.sources.monochrome.MonochromeSource.invalidateSessionIfCurrent(
                        prefs = userPreferencesManager,
                        failedToken = failedToken,
                        reason = "playback_http_401",
                    )
                }

                val isDirectYouTube = uriString.contains("direct=1") ||
                    uriString.contains("fallback=1") ||
                    (videoId != null && mediaItemTargets[videoId]?.isDirectYouTube == true)

                val isLocalFile = uriString.startsWith("file:", ignoreCase = true) ||
                    uriString.startsWith("content:", ignoreCase = true) ||
                    AudioStreamRepository.isLocalMediaId(videoId)
                val isAlternativeOrLossless = !isDirectYouTube && !isLocalFile && (
                    PlaybackFallback.isAlternative(uriString, videoId ?: "") ||
                    StreamContainer.isAlternative(videoId ?: "", uriString) ||
                    uriString.contains("q=hifi") ||
                    NerdStats.isLosslessFileUri(uriString) ||
                    QualityUpgrade.forcedStream(videoId ?: "") != null
                )

                val isHttpReject = status == 401 || status == 403 || status == 404 || status == 410
                if (videoId != null) {
                    if (isHttpReject) {
                        audioStreamRepository.onStreamHttpRefused(
                            url = lastServedUrl ?: uriString,
                            statusCode = status!!,
                            videoIdHint = videoId,
                        )
                    } else {
                        audioStreamRepository.markStreamFailed(
                            videoId = videoId,
                            failedUrl = lastServedUrl,
                            demoteCodec = isEof || isMalformedContainer ||
                                error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED,
                            demoteClient = false,
                        )
                    }
                    StreamContainer.clear(videoId)
                }

                // 2. An alternative/addon/lossless stream gets one clean chance. If it fails
                //    (including HTTP 401/403/404), fall back directly to YouTube without spending
                //    YouTube's retry budget on an alternative provider's refusal.
                if (failedItem != null && isAlternativeOrLossless) {
                    if (fallbackFailedAlternativeToYouTube(active, failedItem, uri, position, knownAlternative = true)) {
                        Log.w("ObsidianService", "Alternative/lossless source failed (status=$status) for $videoId; falling back cleanly to YouTube at ${position}ms")
                        return
                    }
                }

                val canRotateYouTubeClient = !isLocalFile &&
                    status == 403 &&
                    videoId != null &&
                    audioStreamRepository.hasUntriedYouTubeClient(videoId)
                val decision = streamRetryState.onError(
                    retryKey,
                    shouldForceFreshOnPlaybackError(error),
                    status,
                    if (isTransientBusyHttpStatus(status)) retryAfterDelayMsOf(error) else 0L,
                    allowClientRotation = canRotateYouTubeClient,
                )

                // 2b. Permanent YouTube / ID / restriction failures must NOT burn retry attempts.
                val nonRetryable = findCausalException<AudioStreamRepository.NonRetryableStreamException>(error)
                    ?: videoId?.let { audioStreamRepository.activeFailureReason(it) }?.let { reason ->
                        AudioStreamRepository.NonRetryableStreamException(
                            reason = reason,
                            message = "Blocked by permanent failure (${reason.name})"
                        )
                    }
                if (nonRetryable != null || !decision.shouldRetry || failedItem == null) {
                    streamRetryState.markExhausted(retryKey)
                    if (videoId != null) {
                        if (isLocalFile && AudioStreamRepository.isLocalMediaId(videoId) &&
                            (error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
                                error.errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION)
                        ) audioStreamRepository.markLocalFileUnplayable(videoId)
                        audioStreamRepository.invalidateStreamOnly(videoId)
                    }
                    val reason = nonRetryable?.reason
                    val isOffline = findCausalException<java.net.UnknownHostException>(error) != null
                    val message = reason?.let { audioStreamRepository.userMessageFor(it) } ?: when {
                        isLocalFile && !AudioStreamRepository.isLocalMediaId(videoId) && !downloadRepository.isNetworkConnected() ->
                            "Downloaded file is missing or unreadable. Reconnect to stream or re-download it."
                        isLocalFile -> "Unable to read local audio. Check the file and permissions."
                        status == 429 -> "Provider rate limit reached. Please wait a moment."
                        status == 401 -> "The audio provider needs sign-in."
                        status == 403 -> "The audio provider denied access."
                        status != null -> "Audio provider returned HTTP $status."
                        isOffline -> "Cannot reach the audio provider. Check your connection."
                        else -> "Playback failed (${error.errorCodeName})."
                    }
                    val suggestRetry = isOffline || reason == null || (
                        reason != AudioStreamRepository.StreamFailureReason.SESSION_EXPIRED &&
                            reason != AudioStreamRepository.StreamFailureReason.BOT_VERIFICATION &&
                            reason != AudioStreamRepository.StreamFailureReason.RATE_LIMITED &&
                            reason != AudioStreamRepository.StreamFailureReason.LOGIN_REQUIRED
                        )
                    val effectiveReason = reason ?: when (status) {
                        401 -> AudioStreamRepository.StreamFailureReason.SESSION_EXPIRED
                        429 -> AudioStreamRepository.StreamFailureReason.RATE_LIMITED
                        else -> null
                    }
                    pauseOrAdvanceOnTerminalTrackError(
                        active, error, message,
                        isConfirmedUnavailableReason(reason, isLocalFile, error.errorCode),
                        suggestRetry = suggestRetry,
                        reason = effectiveReason,
                        isOffline = isOffline,
                    )
                    return
                }

                // The repository already selects same-track alternatives during resolution.
                // Never restart after a user pause or seek back over a more recent seek.
                val keepCompleteCache = error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
                    AudioCache.isOffline()
                errorRecoveryJob = serviceScope.launch {
                    delay(decision.backoffMs)
                    if (uri != null) {
                        withContext(Dispatchers.IO) {
                            AudioCache.discard(uri, keepComplete = keepCompleteCache)
                        }
                    }
                    val current = activePlayerOrNull() ?: return@launch
                    if (current !== active || !current.playWhenReady || current.currentMediaItem?.queueEntryId() != entryId ||
                        current.playbackState != Player.STATE_IDLE
                    ) return@launch
                    if (decision.forceFresh &&
                        !audioStreamRepository.hasUntriedAlternativeCandidate(failedItem.mediaId, lastServedUrl)
                    ) {
                        audioStreamRepository.invalidateStreamOnly(failedItem.mediaId)
                    }
                    current.prepare()
                }
            }
        }
        
        playerA.addListener(playerListener)

        // ── Liked-songs stream ────────────────────────────────────────────────
        serviceScope.launch {
            playlistRepository.likedVideoIds.collect { ids ->
                currentLikedVideoIds = ids
                updateLikeButton()
            }
        }

        // ── Spatial Audio Mode stream ─────────────────────────────────────────
        applySpatialAudio()
        serviceScope.launch {
            userPreferencesManager.dolbyAtmosFlow.collect {
                applySpatialAudio()
            }
        }
        serviceScope.launch {
            userPreferencesManager.effectiveAudioQualityFlow.drop(1).collect {
                applySpatialAudio()
                requestOutputReconfiguration()
                refreshUpgradesForActivePlayback()
            }
        }
        serviceScope.launch {
            userPreferencesManager.monochromeFocusQualityFlow.drop(1).collect {
                refreshUpgradesForActivePlayback()
            }
        }
        serviceScope.launch {
            userPreferencesManager.monochromeSessionTokenFlow.drop(1).collect { token ->
                if (token.isNotBlank()) {
                    com.varun.obsidian.core.sources.monochrome.MonochromeSource.clearSessionAlert()
                    SourceResolver.clearHostCooldown("monochrome.st")
                    refreshUpgradesForActivePlayback()
                }
            }
        }
        serviceScope.launch {
            userPreferencesManager.spatialAudioEnabledFlow.collect {
                applySpatialAudio()
            }
        }
        serviceScope.launch {
            userPreferencesManager.spatial8dReverbConfigFlow.collect {
                applySpatial8dReverb()
            }
        }
        serviceScope.launch {
            NerdStats.current.collect {
                applySpatialAudio()
            }
        }

        // ── Skip Silence stream ────────────────────────────────────────────────
        serviceScope.launch {
            userPreferencesManager.skipSilenceEnabledFlow.collect {
                applySkipSilenceSetting()
            }
        }

        // ── Crossfade & AutoMix Reactivity streams ────────────────────────────
        serviceScope.launch {
            kotlinx.coroutines.flow.merge(
                userPreferencesManager.crossfadeEnabledFlow.drop(1),
                userPreferencesManager.automixEnabledFlow.drop(1),
                userPreferencesManager.automixAnalysisEnabledFlow.drop(1),
                userPreferencesManager.automixTransitionTimeFlow.drop(1),
                userPreferencesManager.crossfadeDurationFlow.drop(1)
            ).collect {
                if (::crossfadeEngine.isInitialized) crossfadeEngine.onCrossfadeSettingChanged()
            }
        }
        serviceScope.launch {
            userPreferencesManager.outputPcmModeFlow.drop(1).collect {
                requestOutputReconfiguration()
            }
        }
        serviceScope.launch {
            userPreferencesManager.bitPerfectModeFlow.drop(1).collect { enabled ->
                applySkipSilenceSetting()
                applySpatialAudio()
                if (!enabled) {
                    clearHardwareBitPerfectMixer()
                }
                requestOutputReconfiguration(forceRebuild = true)
            }
        }
        serviceScope.launch {
            jadooDspManager.masterEnabled.drop(1).collect {
                updateAudioEffectSession()
            }
        }

        // ── Stream Quality Upgrade listener ───────────────────────────────────
        QualityUpgrade.onStreamUpgraded = { mediaId, stream ->
            val applyToken = QualityUpgrade.beginApplying(mediaId)
            serviceScope.launch(Dispatchers.Main) {
                try {
                    handleStreamUpgrade(mediaId, stream)
                } finally {
                    QualityUpgrade.endApplying(mediaId, applyToken)
                }
            }
        }

        // ── Session activity intent ───────────────────────────────────────────
        val intent = Intent(this, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pendingIntent = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val initialLikeButton = CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setDisplayName("Like")
            .setSessionCommand(likeCommand)
            .setCustomIconResId(R.drawable.ic_favorite_border_notification)
            .build()

        // ── MediaLibrarySession (bound to playerA at start) ───────────────────
        val callback = ObsidianLibrarySessionCallback(
            serviceScope = serviceScope,
            browseTree = autoBrowseTree,
            playbackResolver = autoPlaybackResolver,
            searchHandler = autoSearchHandler,
            autoConnectionTracker = autoConnectionTracker,
            sessionCommands = ObsidianLibrarySessionCallback.SessionCommandsConfig(
                likeCommand = likeCommand,
                cancelXfadeCmd = cancelXfadeCmd,
                skipNextXfadeCmd = skipNextXfadeCmd,
                skipPrevXfadeCmd = skipPrevXfadeCmd,
                seekCmd = seekCmd,
                swapVersionCmd = swapVersionCmd,
                manualUpgradeCmd = manualUpgradeCmd,
                revertOriginalCmd = revertOriginalCmd,
            ),
            host = object : ObsidianLibrarySessionCallback.ServiceHost {
                override fun enrichSessionMediaItem(item: MediaItem): MediaItem =
                    this@ObsidianPlaybackService.enrichSessionMediaItem(item)

                override fun isCurrentTrackLiked(): Boolean {
                    val currentId = (activePlayerOrNull() ?: playerA).currentMediaItem?.mediaId
                    return currentId != null && currentLikedVideoIds.contains(currentId)
                }

                override fun getRepeatMode(): Int =
                    (activePlayerOrNull() ?: playerA).repeatMode

                override fun onCycleRepeatMode(): Int {
                    val player = activePlayerOrNull() ?: playerA
                    val nextMode = when (player.repeatMode) {
                        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                        else -> Player.REPEAT_MODE_OFF
                    }
                    player.repeatMode = nextMode
                    return nextMode
                }

                override fun onLike() = handleLikeCommand()

                override fun onCancelCrossfade() {
                    if (::crossfadeEngine.isInitialized) {
                        crossfadeEngine.abortCrossfadeInPlace()
                    } else {
                        crossfadeCoordinator.reset()
                    }
                }

                override fun onSkipPreviousCrossfade(isRapidPrevious: Boolean) {
                    val handled = ::crossfadeEngine.isInitialized &&
                        crossfadeEngine.skipPreviousWithCleanup(isRapidPrevious)
                    if (!handled) {
                        val player = activePlayerOrNull() ?: playerA
                        crossfadeCoordinator.reset()
                        player.volume = 1f
                        if (!isRapidPrevious && player.currentPosition > 3000L) {
                            player.seekTo(0L)
                        } else {
                            player.seekToPreviousMediaItem()
                        }
                        if (!player.isPlaying) {
                            player.prepare()
                            player.play()
                        }
                    }
                }

                override fun onSkipNextCrossfade() {
                    fun triggerUiSkipAndAdvance() {
                        crossfadeCoordinator.reset()
                        val player = activePlayerOrNull() ?: playerA
                        if (player.hasNextMediaItem()) {
                            player.seekToNextMediaItem()
                            if (!player.isPlaying) {
                                player.prepare()
                                player.play()
                            }
                        } else if (queueManager.currentContext()?.continuesAfterPlaylist == true &&
                            player.repeatMode == Player.REPEAT_MODE_OFF && player.duration > 0L
                        ) {
                            player.seekTo(player.duration)
                        }
                    }
                    val handled = ::crossfadeEngine.isInitialized &&
                        crossfadeEngine.skipWithCrossfade(onFallbackAdvance = ::triggerUiSkipAndAdvance)
                    if (!handled) {
                        if (::crossfadeEngine.isInitialized) {
                            crossfadeEngine.abortCrossfadeInPlace()
                        }
                        triggerUiSkipAndAdvance()
                    }
                }

                override fun onSeek(positionMs: Long) {
                    crossfadeEngine.onSeek(positionMs)
                }

                override fun onSwapVersion(args: Bundle) {
                    val bundle = args.getBundle(EXTRA_SWAP_MEDIA_ITEM) ?: return
                    val rawItem = MediaItem.fromBundle(bundle)
                    val uriStr = bundle.getString("uri") ?: rawItem.localConfiguration?.uri?.toString()
                    val mimeType = bundle.getString("mimeType") ?: rawItem.localConfiguration?.mimeType
                    val mediaId = bundle.getString("mediaId") ?: rawItem.mediaId

                    val effectiveUri = uriStr ?: if (AudioStreamRepository.isLocalMediaId(mediaId)) {
                        AudioStreamRepository.toLocalMediaUri(mediaId).toString()
                    } else {
                        "youtube://$mediaId?q=reload-${System.currentTimeMillis()}"
                    }
                    val targetItem = rawItem.buildUpon()
                        .setMediaId(mediaId)
                        .setUri(
                            Uri.parse(
                                if (mimeType != null && effectiveUri.startsWith("youtube://"))
                                    StreamContainer.markedForManifestReopen(effectiveUri, mimeType)
                                else effectiveUri
                            )
                        )
                        .apply { if (mimeType != null) setMimeType(mimeType) }
                        .build()

                    serviceScope.launch(Dispatchers.Main) {
                        try {
                            if (::crossfadeEngine.isInitialized && !crossfadeEngine.isCrossfadingState) {
                                val swapOutcome = crossfadeEngine.hotSwapActiveStreamOutcome(targetItem, mediaId)
                                if (swapOutcome == CrossfadeEngine.HotSwapOutcome.SWAPPED) {
                                    val uri = targetItem.localConfiguration?.uri?.toString().orEmpty()
                                    if (uri.startsWith("youtube://") || !PlaybackFallback.isAlternative(uri, mediaId)) {
                                        audioQualityStore.clear(mediaId)
                                        NerdStats.onSourceStream(mediaId, StreamFormat(codec = "opus", isLossless = false, kbps = 160, sampleRateHz = 48_000), "YouTube")
                                    } else {
                                        val forced = QualityUpgrade.forcedStream(mediaId)
                                        if (forced?.format?.isLossless == true) {
                                            val srcName = forced.sourceConfigId?.let { com.varun.obsidian.core.sources.SourceRegistry.config(it)?.displayName } ?: "Source Upgrade"
                                            val badgeLabel = NerdStats.codecLabel(forced.format.codec) ?: "FLAC"
                                            audioQualityStore.publish(
                                                mediaId,
                                                AudioQuality(
                                                    codec = badgeLabel,
                                                    lossless = true,
                                                    bitDepth = forced.format.bitDepth ?: 16,
                                                    sampleRateHz = forced.format.sampleRateHz ?: 44100,
                                                    channels = forced.format.channels ?: 2,
                                                    sourceName = srcName
                                                )
                                            )
                                        }
                                    }
                                    updateAudioEffectSession()
                                    QualityUpgrade.unshelve(mediaId)
                                } else if (swapOutcome == CrossfadeEngine.HotSwapOutcome.FAILED_STREAM &&
                                    PlaybackFallback.isAlternative(effectiveUri, mediaId)
                                ) {
                                    QualityUpgrade.clearUnappliedUpgrade(mediaId, effectiveUri)
                                }
                            }
                        } catch (e: Exception) {
                            Log.e("ObsidianService", "Error during ACTION_SWAP_VERSION: ${e.message}", e)
                        }
                    }
                }

                override fun onManualQualityUpgrade() = manualUpgradeCurrentTrack()

                override fun onRevertOriginalAudio() = revertCurrentTrackToOriginalAudio()

                override fun onAutoConnectionChanged(connected: Boolean) {
                    mainToastHandler.post {
                        if (connected) {
                            clearHardwareBitPerfectMixer()
                        }
                        applySpatialAudio()
                        requestOutputReconfiguration(forceRebuild = true)
                    }
                }

                override fun isControllerAllowed(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): Boolean {
                    val pkg = controller.packageName
                    val hasGrant = ObsidianLibrarySessionCallback.hasNotificationListenerGrant(
                        this@ObsidianPlaybackService,
                        pkg,
                    )
                    return ObsidianLibrarySessionCallback.isControllerAllowed(
                        packageName = pkg,
                        ownPackage = packageName,
                        trusted = controller.isTrusted,
                        automotive = session.isAutomotiveController(controller),
                        autoCompanion = session.isAutoCompanionController(controller),
                        mediaControlGranted = hasGrant,
                    )
                }
            },
        )
        librarySessionCallback = callback

        val facade = StableSessionPlayer(playerA)
        sessionFacade = facade
        mediaSession = MediaLibrarySession.Builder(this, facade, callback)
            .setBitmapLoader(CoilBitmapLoader(this))
            .setSessionActivity(pendingIntent)
            .setCustomLayout(ImmutableList.of(initialLikeButton))
            .setPeriodicPositionUpdateEnabled(false)
            .build()

        trackAnalyzer = TrackAnalyzer(
            directoryProvider = { java.io.File(filesDir, "smart_analysis") },
            performanceModeProvider = { userPreferencesManager.automixPerformanceMode }
        )

        // ── TransitionFilters routing ─────────────────────────────────────────
        val transitionFilters = object : TransitionFilters {
            private var outgoingIsA: Boolean = true

            override fun setOutgoingIsA(isA: Boolean) {
                outgoingIsA = isA
            }

            private fun outgoingProcessor(): TransitionFilterProcessor =
                if (outgoingIsA) transitionFilterProcessorA else transitionFilterProcessorB

            private fun incomingProcessor(): TransitionFilterProcessor =
                if (outgoingIsA) transitionFilterProcessorB else transitionFilterProcessorA

            override fun outgoing(lowPassHz: Float, highPassHz: Float) {
                outgoingProcessor().setCutoffs(lowPassHz, highPassHz)
            }

            override fun incoming(lowPassHz: Float, highPassHz: Float) {
                incomingProcessor().setCutoffs(lowPassHz, highPassHz)
            }

            override fun incomingLeadMs(): Long = incomingProcessor().leadUs / 1000L
            override fun outgoingLeadMs(): Long = outgoingProcessor().leadUs / 1000L

            override fun outgoingEcho(delaySeconds: Float, send: Float, dry: Float) {
                outgoingProcessor().setEcho(delaySeconds, send, dry)
            }

            override fun incomingEcho(delaySeconds: Float, send: Float, dry: Float) {
                incomingProcessor().setEcho(delaySeconds, send, dry)
            }

            override fun parkEchoes() {
                transitionFilterProcessorA.parkEcho()
                transitionFilterProcessorB.parkEcho()
            }

            override fun open() {
                transitionFilterProcessorA.open()
                transitionFilterProcessorB.open()
                precisionAudioSinkA?.dspChain?.loudness?.setBlendTrim(1.0f)
                precisionAudioSinkB?.dspChain?.loudness?.setBlendTrim(1.0f)
            }

            override fun setHeadroomTrim(trim: Float) {
                transitionFilterProcessorA.setHeadroomTrim(trim)
                transitionFilterProcessorB.setHeadroomTrim(trim)
                precisionAudioSinkA?.dspChain?.loudness?.setBlendTrim(trim)
                precisionAudioSinkB?.dspChain?.loudness?.setBlendTrim(trim)
            }
        }

        // ── CrossfadeEngine ───────────────────────────────────────────────────
        crossfadeEngine = CrossfadeEngine(
            userPreferencesManager = userPreferencesManager,
            crossfadeCoordinator = crossfadeCoordinator,
            audioStreamRepository = audioStreamRepository,
            transitionFilters = transitionFilters,
            trackAnalyzer = trackAnalyzer,
            onRoleSwapped = { newActive, oldActive ->
                onPlayerSwapped(newActive, oldActive)
            },
            standbyProvider = ::ensureStandbyPlayer,
            onReplayManifest = { p, item, uri, pos, required ->
                replayAsManifest(p, item, uri, pos, isStandby = true, required = required)
            },
            onSessionPlayerSwitch = { next ->
                sessionFacade?.switchTo(next)
            },
            onCacheOriginMismatch = { p, item, uri, mismatch ->
                reopenForCacheOriginMismatch(p, item, uri, 0L, mismatch, isStandby = true)
            },
        )
        crossfadeEngine.attach(
            active  = playerA,
            standby = null,
            session = mediaSession!!
        )

        startDirectSourceWindowWatcher()
        syncDspRouteAndVolume(forceReattach = false)
        updateAudioEffectSession()
        updateLikeButton()
    }

    private fun syncDirectSourceWindow(player: Player) {
        val ids = LinkedHashSet<String>(2)
        player.currentMediaItem?.mediaId?.takeIf { it.isNotBlank() }?.let { ids.add(it) }
        if (::crossfadeEngine.isInitialized && crossfadeEngine.isTransitionOrHoldActive) {
            crossfadeEngine.standbyPlayerInstance?.currentMediaItem?.mediaId?.takeIf { it.isNotBlank() }?.let { ids.add(it) }
        }
        DirectSourceGate.onPlaying(ids)
    }

    private fun startDirectSourceWindowWatcher() {
        directWindowJob?.cancel()
        directWindowJob = serviceScope.launch(Dispatchers.Main) {
            while (isActive) {
                delay(1_000L)
                val player = activePlayerOrNull() ?: continue
                if (!player.isPlaying) continue
                syncDirectSourceWindow(player)
                val duration = player.duration
                if (duration > 0L && duration - player.currentPosition <= DirectSourceGate.WINDOW_MS) {
                    val timeline = player.currentTimeline
                    val curIdx = player.currentMediaItemIndex
                    if (!timeline.isEmpty && curIdx != C.INDEX_UNSET) {
                        val nextIdx = timeline.getNextWindowIndex(curIdx, player.repeatMode, player.shuffleModeEnabled)
                        if (nextIdx != C.INDEX_UNSET && nextIdx != curIdx && nextIdx in 0 until player.mediaItemCount) {
                            val nextItem = player.getMediaItemAt(nextIdx)
                            val nextId = nextItem.mediaId
                            if (nextId.isNotBlank() && DirectSourceGate.openNext(nextId)) {
                                nextItem.localConfiguration?.uri?.takeIf { it.scheme == "youtube" }?.let { nextUri ->
                                    if (canPrefetchYouTubeBase(nextId, nextUri)) {
                                        AudioCache.prefetch(nextUri)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Prewarm stream URLs for the next few queue entries so track transitions
     * never block ExoPlayer's loading thread on a cold network resolve.
     */
    private fun prewarmUpcomingStreams() {
        if (audioStreamRepository.isBackgroundResolvePaused()) return
        val player = activePlayerOrNull() ?: return
        val timeline = player.currentTimeline
        if (timeline.isEmpty || player.mediaItemCount == 0) return
        var cursor = player.currentMediaItemIndex
        repeat(1) { step ->
            val nextIdx = timeline.getNextWindowIndex(cursor, player.repeatMode, player.shuffleModeEnabled)
            if (nextIdx == androidx.media3.common.C.INDEX_UNSET || nextIdx == player.currentMediaItemIndex) return
            cursor = nextIdx
            val item = player.getMediaItemAt(nextIdx)
            val id = item.mediaId
            val uri = item.localConfiguration?.uri
            if (id.isNotBlank() && uri?.scheme == "youtube") {
                val dur = uri.getQueryParameter("d")?.toIntOrNull()
                    ?: item.mediaMetadata.extras?.getInt("durationSeconds")?.takeIf { it > 0 }
                    ?: (item.mediaMetadata.extras?.getLong("duration")?.div(1000))?.toInt()?.takeIf { it > 0 }
                val target = TrackMatcher.Target(
                    title = item.mediaMetadata.title?.toString().orEmpty(),
                    artist = item.mediaMetadata.artist?.toString().orEmpty(),
                    durationSec = dur
                )
                audioStreamRepository.prewarm(id, target)
                if (step <= 1) {
                    QualityUpgrade.prewarmNext(id, target)
                }
                if (player.duration > 0L && player.duration - player.currentPosition <= DirectSourceGate.WINDOW_MS) {
                    DirectSourceGate.openNext(id)
                    if (canPrefetchYouTubeBase(id, uri)) {
                        AudioCache.prefetch(uri)
                    }
                }
            }
        }
    }

    private fun canPrefetchYouTubeBase(videoId: String, uri: Uri): Boolean {
        val isDirectOrFallback = uri.getQueryParameter("direct") == "1" || uri.getQueryParameter("fallback") == "1"
        val wantsHigher = (SourceResolver.wantsLosslessForPlayback() || userPreferencesManager.dolbyAtmos) &&
            SourceResolver.canSubstituteForYouTube()
        return shouldPrefetchYouTubeCache(
            uriDirectOrFallback = isDirectOrFallback,
            wantsHigherQualityFromAlt = wantsHigher,
            substitutesRefused = StreamChoice.substitutesRefused(videoId),
        )
    }

    private fun transferActiveAnalyticsListeners(oldActive: Player?, newActive: ExoPlayer) {
        if (::telemetryListener.isInitialized) {
            (oldActive as? ExoPlayer)?.removeAnalyticsListener(telemetryListener)
            newActive.addAnalyticsListener(telemetryListener)
        }
        verboseAnalyticsListener?.let { listener ->
            (oldActive as? ExoPlayer)?.removeAnalyticsListener(listener)
            newActive.addAnalyticsListener(listener)
        }
    }

    private fun publishDecoderInputFormat(format: Format, mediaId: String?) {
        NerdStats.onAudioInputFormatChanged(format, mediaId)
        if (mediaId != null &&
            NerdStats.isKnownLossyMime(format.sampleMimeType) &&
            audioQualityStore.qualityFor(mediaId)?.lossless == true
        ) {
            audioQualityStore.clear(mediaId)
        }
    }

    /** Local files never pass through stream resolution, so their real format is published when they become active. */
    private fun publishLocalFileQuality(mediaItem: MediaItem?) {
        val uri = mediaItem?.localConfiguration?.uri?.toString()
        if (uri != null && (uri.startsWith("file:") || uri.startsWith("content:"))) {
            val mediaId = mediaItem.mediaId
            val inferred = inferLocalStreamFormat(uri, mediaItem.localConfiguration?.mimeType)
            NerdStats.recordSource(mediaId, "Downloaded File")
            if (inferred != null) {
                NerdStats.onSourceStream(mediaId, inferred, "Downloaded File")
            }
            if (inferred?.isLossless == true) {
                val badgeLabel = NerdStats.codecLabel(inferred.codec)
                    ?: inferred.codec?.uppercase(java.util.Locale.ROOT)
                    ?: "FLAC"
                audioQualityStore.publish(
                    mediaId,
                    com.varun.obsidian.core.audio.AudioQuality(
                        codec = badgeLabel,
                        lossless = true,
                        bitDepth = inferred.bitDepth ?: 16,
                        sampleRateHz = inferred.sampleRateHz ?: 44100,
                        channels = inferred.channels ?: 2,
                        sourceName = "Downloaded File"
                    )
                )
                android.util.Log.i("ObsidianAudioPath",
                    "LOSSLESS_MEDIA_ITEM_CREATED mediaId=" + mediaId +
                        " uri=" + uri.substringAfterLast('/') + " ($badgeLabel via Media3)")
            } else {
                audioQualityStore.clear(mediaId)
            }
        }
    }

    private fun onPlayerSwapped(newActive: ExoPlayer, oldActive: ExoPlayer) {
        errorRecoveryJob?.cancel()
        bufferingWatchdogJob?.cancel()
        bufferingWatchdogJob = null
        oldActive.removeListener(playerListener)
        newActive.addListener(playerListener)
        transferActiveAnalyticsListeners(oldActive, newActive)
        NerdStats.setActiveMediaId(newActive.currentMediaItem?.mediaId)
        // The swapped-in player loaded its item and opened its decoder while on standby, before these
        // listeners were attached. Replay both events or the quality badge falls back to "Standard".
        publishLocalFileQuality(newActive.currentMediaItem)
        newActive.audioFormat?.let { publishDecoderInputFormat(it, newActive.currentMediaItem?.mediaId) }
        val currentId = newActive.currentMediaItem?.mediaId
        lastObservedMediaId = currentId
        // A prepared standby can predate a late radio append. Preserve the new tail on handoff.
        val preparedCount = newActive.mediaItemCount
        if (queueManager.radioModeActive() && preparedCount in 1 until oldActive.mediaItemCount &&
            (0 until preparedCount).all { newActive.getMediaItemAt(it).queueEntryId() == oldActive.getMediaItemAt(it).queueEntryId() }
        ) {
            newActive.addMediaItems((preparedCount until oldActive.mediaItemCount).map(oldActive::getMediaItemAt))
        }
        // Crossfade hands off the listener before MediaSession switches players.
        serviceScope.launch {
            if (activePlayerOrNull() !== newActive || newActive.currentMediaItem?.mediaId != currentId) return@launch
            streamRetryState.onTrackChanged(streamRetryKey(newActive.currentMediaItem))
            currentId?.let(queueManager::updateCurrentSeed)
            maybeFetchMoreRadioTracks()
            monitorPlaybackRecovery()
            syncLocks()
            scheduleBufferingWatchdog()
        }
        stripStaleDirectFlagsForFreshStart(
            player = newActive,
            currentId = currentId,
            reason = Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
            preserveCurrentDirectFallback = false,
        )
        if (currentId != null) {
            val curUri = newActive.currentMediaItem?.localConfiguration?.uri
            val rendition = curUri?.getQueryParameter(QualityUpgrade.MARKER)
            QualityUpgrade.onPlaybackStarted(currentId, rendition)
            val alreadyLossless = QualityUpgrade.forcedStream(currentId) != null ||
                audioQualityStore.qualityFor(currentId)?.lossless == true
            val isDirectNow = curUri?.getQueryParameter("direct") == "1" ||
                curUri?.getQueryParameter("fallback") == "1"
            if (!isDirectNow && !alreadyLossless && !QualityUpgrade.isPending(currentId)) {
                QualityUpgrade.prepareFreshPlaybackAttempt(
                    currentId,
                    preserveScanNewerThanMs = QualityUpgrade.LOAD_HANDOFF_DEDUP_MS,
                )
            }
        }
        QualityUpgrade.cancelStaleSearches(activeUpgradeWindowIds(newActive))
        if (newActive === playerA) {
            precisionAudioSinkA?.refreshTelemetry()
        } else {
            precisionAudioSinkB?.refreshTelemetry()
        }
        updateAudioEffectSession()
        applySpatialAudio()
        updateLikeButton()
        val fromHotSwap = ::crossfadeEngine.isInitialized && crossfadeEngine.isHotSwappingActive
        if (!fromHotSwap) {
            prewarmUpcomingStreams()
            scheduleUpgradeCheckForActiveTrack(newActive)
        }
    }

    private fun stripStaleDirectFlagsForFreshStart(
        player: Player,
        currentId: String?,
        reason: Int,
        preserveCurrentDirectFallback: Boolean,
    ) {
        if (directFallbackMediaIds.isEmpty()) return
        val currentIndex = player.currentMediaItemIndex
        val count = player.mediaItemCount
        val snapshot = synchronized(directFallbackMediaIds) { directFallbackMediaIds.toList() }
        for (trackedId in snapshot) {
            if (preserveCurrentDirectFallback && trackedId == currentId) continue
            // While staying on the fallback track's own index (unless explicitly repeating), keep its active URI.
            var cleanedAnyForId = false
            var stillActiveAtCurrent = false
            for (i in 0 until count) {
                val item = player.getMediaItemAt(i)
                if (item.mediaId != trackedId) continue
                val uriStr = item.localConfiguration?.uri?.toString().orEmpty()
                val hasDirect = uriStr.contains("direct=1") || uriStr.contains("fallback=1")
                if (!hasDirect) continue
                val isCurrent = i == currentIndex
                if (isCurrent && reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                    stillActiveAtCurrent = true
                    continue
                }
                val cleanItem = item.buildUpon()
                    .setUri(Uri.parse(PlaybackFallback.withoutDirectFlags(uriStr)))
                    .setMimeType(null)
                    .build()
                player.replaceMediaItem(i, cleanItem)
                if (isCurrent && reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                    player.seekTo(i, 0L)
                    player.prepare()
                }
                cleanedAnyForId = true
            }
            if (!stillActiveAtCurrent && (cleanedAnyForId || trackedId != currentId)) {
                directFallbackMediaIds -= trackedId
            }
        }
    }

    private fun applySpatialAudio() {
        if (isAndroidAutoActive()) {
            spatialAudioProcessorA.enabled = false
            spatialAudioProcessorB.enabled = false
            // Keep user-configured 8D Audio & Reverb active on Android Auto (PCM16-safe in DspChain).
            applySpatial8dReverb()
            if (::spatialAudioEngine.isInitialized) {
                spatialAudioEngine.applyDolbyAtmos(false)
            }
            updateAudioEffectSession()
            return
        }
        val bitPerfect = userPreferencesManager.bitPerfectMode
        val streamIsDolby = NerdStats.current.value?.isDolbyAtmos == true
        val isDolby = userPreferencesManager.dolbyAtmos && (
            streamIsDolby || (!bitPerfect && com.varun.obsidian.core.audio.DeviceCodecs.playsDolbyAtmos)
        )
        val enabled = if (bitPerfect) {
            streamIsDolby && isDolby
        } else {
            userPreferencesManager.spatialAudioEnabled || isDolby
        }
        spatialAudioProcessorA.enabled = enabled
        spatialAudioProcessorB.enabled = enabled
        applySpatial8dReverb()
        spatialAudioEngine.applyDolbyAtmos(isDolby)
        updateAudioEffectSession()
    }

    private fun applySpatial8dReverb() {
        val cfg = userPreferencesManager.spatial8dReverbConfigFlow.value
        precisionAudioSinkA?.dspChain?.spatial8dReverb?.applyConfig(cfg)
        precisionAudioSinkB?.dspChain?.spatial8dReverb?.applyConfig(cfg)
        precisionAudioSinkA?.refreshTelemetry()
        precisionAudioSinkB?.refreshTelemetry()
    }

    private fun defaultRouteName(kind: AudioRouting.Kind): String = when (kind) {
        AudioRouting.Kind.BLUETOOTH -> "Bluetooth Earbuds / Audio"
        AudioRouting.Kind.WIRED -> "Wired Headphones"
        AudioRouting.Kind.USB -> "USB Audio"
        AudioRouting.Kind.HDMI -> "HDMI Audio"
        AudioRouting.Kind.PHONE -> "Phone Speaker"
        AudioRouting.Kind.OTHER -> "Audio Output"
    }

    private fun syncDspRouteAndVolume(forceReattach: Boolean = false) {
        val device = resolveActiveOutputDevice()
        val kind = resolveActiveRouteKind(device)
        val deviceName = device?.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: defaultRouteName(kind)
        val active = activeExoPlayerOrNull()
        val sampleRate = (
            active?.audioFormat?.sampleRate?.takeIf { it > 0 }
                ?: device?.sampleRates?.firstOrNull()?.takeIf { it > 0 }
                ?: 48_000
            ).toFloat()
        val am = audioManager
        val maxVol = am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.takeIf { it > 0 } ?: 15
        val curVol = am?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: (maxVol * 7 / 10)
        val volFraction = (curVol.toFloat() / maxVol.toFloat()).coerceIn(0f, 1f)
        jadooDspManager.updateRouteContext(
            com.varun.obsidian.core.audio.dsp.DspRouteContext(
                kind = kind,
                deviceName = deviceName,
                sampleRateHz = sampleRate,
                volumeFraction = volFraction,
            ),
            forceReattach = forceReattach,
        )
    }

    private fun scheduleDspRouteSettle(willRebuildPlayers: Boolean = false) {
        if (!willRebuildPlayers) {
            syncDspRouteAndVolume(forceReattach = true)
        }
        dspRouteSettleJob?.cancel()
        dspRouteSettleJob = serviceScope.launch {
            delay(350)
            if (!isRebuildingPlayers && !userPreferencesManager.bitPerfectMode) {
                syncDspRouteAndVolume(forceReattach = true)
                updateAudioEffectSession()
            }
        }
    }

    private fun updateAudioEffectSession(forcePreparingSession: Boolean = false) {
        val active = activeExoPlayerOrNull() ?: return
        val sessionId = active.audioSessionId
        val bitPerfect = userPreferencesManager.bitPerfectMode
        val shouldAdvertise = !bitPerfect &&
            active.playWhenReady &&
            (active.playbackState == Player.STATE_BUFFERING || active.playbackState == Player.STATE_READY) &&
            sessionId != C.AUDIO_SESSION_ID_UNSET && sessionId > 0
        val curUri = active.currentMediaItem?.localConfiguration?.uri?.toString() ?: ""
        val isLossless = NerdStats.current.value?.let { it.isLossless || it.isHiRes } == true ||
            curUri.contains("q=hifi", ignoreCase = true) ||
            NerdStats.isLosslessFileUri(curUri) ||
            NerdStats.isLosslessMime(active.audioFormat?.sampleMimeType)
        val isFloat = configuredFloatOutput || active.audioFormat?.pcmEncoding == C.ENCODING_PCM_FLOAT
        // Suppress competing system AudioEffect broadcasts when Obsidian Equalizer owns the session
        // so OEM SoundAlive / system EQ does not override or double-process Bluetooth earbuds.
        val advertiseExternalEffects = shouldAdvertise && !jadooDspManager.masterEnabled.value
        spatialAudioEngine.updateSession(
            sessionId = sessionId,
            shouldAdvertise = advertiseExternalEffects,
            isLossless = isLossless || bitPerfect,
            isFloat = isFloat,
        )
        syncDspRouteAndVolume(forceReattach = false)
        val canAttachDsp = shouldAttachDspSession(
            bitPerfectMode = bitPerfect,
            sessionId = sessionId,
            playbackState = active.playbackState,
            mediaItemCount = active.mediaItemCount,
            forcePreparingSession = forcePreparingSession,
        )
        if (bitPerfect) {
            jadooDspManager.detach("Bypassed (Bit-Perfect mode)")
        } else if (canAttachDsp) {
            jadooDspManager.attach(sessionId)
        } else {
            jadooDspManager.detach("Idle (No active stream)")
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Like command handler (extracted for clarity)
    // ─────────────────────────────────────────────────────────────────────────

    private fun handleLikeCommand() {
        // Read from the *active* player — after a role swap sessionFacade.current == new active
        val currentMediaItem = activePlayerOrNull()?.currentMediaItem ?: return
        serviceScope.launch(Dispatchers.IO) {
            val videoId = currentMediaItem.mediaId
            if (currentLikedVideoIds.contains(videoId)) {
                playlistRepository.unlikeTrack(videoId)
            } else {
                val searchResult = SearchResult(
                    videoId    = videoId,
                    title      = currentMediaItem.mediaMetadata.title?.toString() ?: "",
                    uploader   = currentMediaItem.mediaMetadata.artist?.toString() ?: "",
                    thumbnailUrl = currentMediaItem.mediaMetadata.artworkUri?.toString() ?: "",
                    durationSeconds = 0,
                    type       = "song",
                    canonicalId = "",
                    language   = "en",
                    views      = 0,
                    qualityScore   = 0,
                    trendingScore  = 0f,
                    recencyScore   = 0f
                )
                val likedPlaylistId = playlistRepository.ensureLikedSongsPlaylist()
                playlistRepository.addTrackToPlaylist(likedPlaylistId, searchResult)
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  MediaSessionService overrides
    // ─────────────────────────────────────────────────────────────────────────

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaSession

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val session = mediaSession
        if (session == null) {
            stopSafelyAfterForegroundStart(startId)
            return START_NOT_STICKY
        }
        try {
            super.onStartCommand(intent, flags, startId)
            // Media3 can enqueue a start just before pause, stop, teardown or an audio error,
            // and dispatches ACTION_MEDIA_BUTTON asynchronously onto the player applicationLooper.
            // Satisfy startForegroundService contracts synchronously before stopping an idle start.
            val player = activePlayerOrNull() ?: session.player
            when (
                resolveStartCommandDisposition(
                    hasSession = true,
                    isOngoing = isPlaybackOngoing(),
                    hasItem = player.currentMediaItem != null,
                    playWhenReady = player.playWhenReady,
                    playbackState = player.playbackState,
                    action = intent?.action,
                )
            ) {
                ForegroundStartDisposition.KEEP_ACTIVE -> Unit
                ForegroundStartDisposition.PROMOTE_PLAYBACK -> {
                    onUpdateNotification(session, true)
                }
                ForegroundStartDisposition.DEFER_MEDIA_BUTTON -> {
                    promoteMinimalForegroundSafely()
                    android.os.Handler(player.applicationLooper).post {
                        val latest = mediaSession
                        if (latest == null) {
                            stopSafelyAfterForegroundStart(startId)
                        } else if (!isPlaybackOngoing() &&
                            !needsPlaybackForeground(
                                latest.player.currentMediaItem != null,
                                latest.player.playWhenReady,
                                latest.player.playbackState
                            )
                        ) {
                            stopSafelyAfterForegroundStart(startId)
                        }
                    }
                }
                ForegroundStartDisposition.STOP_IDLE -> {
                    stopSafelyAfterForegroundStart(startId)
                }
            }
        } catch (e: Exception) {
            if (!isPlaybackOngoing()) stopSafelyAfterForegroundStart(startId)
            Log.e("ObsidianService", "Playback service command failed", e)
        }
        syncLocks()
        return START_NOT_STICKY
    }

    private fun promoteMinimalForegroundSafely(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        return runCatching {
            val notificationManager = getSystemService(android.app.NotificationManager::class.java)
            if (notificationManager != null &&
                notificationManager.getNotificationChannel(DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID) == null
            ) {
                val channel = android.app.NotificationChannel(
                    DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
                    getString(R.string.app_name),
                    android.app.NotificationManager.IMPORTANCE_LOW
                )
                notificationManager.createNotificationChannel(channel)
            }
            val notification = androidx.core.app.NotificationCompat.Builder(
                this,
                DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
            )
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.app_name))
                .setSilent(true)
                .build()
            val foregroundServiceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                0
            }
            androidx.core.app.ServiceCompat.startForeground(
                this,
                DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID,
                notification,
                foregroundServiceType
            )
            true
        }.getOrElse { false }
    }

    private fun stopSafelyAfterForegroundStart(startId: Int? = null) {
        if (promoteMinimalForegroundSafely() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                androidx.core.app.ServiceCompat.stopForeground(
                    this,
                    androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE
                )
            }
        }
        if (startId != null) {
            stopSelfResult(startId)
        } else {
            stopSelf()
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = activePlayerOrNull()
        val isMusicActive = player != null && (player.isPlaying || player.playWhenReady) &&
                player.playbackState != Player.STATE_IDLE && player.playbackState != Player.STATE_ENDED
        if (!isMusicActive && !isAndroidAutoActive()) {
            Log.d("ObsidianService", "App dismissed and playback inactive -> stopping service")
            releaseLocks()
            stopSelf()
        } else {
            Log.d("ObsidianService", "App dismissed but playback or Android Auto is ACTIVE -> keeping service running")
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!::audioStreamRepository.isInitialized) return
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        ) {
            if (::trackAnalyzer.isInitialized) {
                trackAnalyzer.trimMemory()
            }
            audioStreamRepository.trimMemory()
            val activeId = (activePlayerOrNull() ?: if (::playerA.isInitialized) playerA else null)?.currentMediaItem?.mediaId
            synchronized(mediaItemTargets) {
                val keep = activeId?.let { it to mediaItemTargets[it] }
                mediaItemTargets.clear()
                if (keep?.second != null) {
                    mediaItemTargets[keep.first] = keep.second!!
                }
            }
        }
    }

    override fun onDestroy() {
        if (!::audioStreamRepository.isInitialized) {
            serviceScope.cancel()
            super.onDestroy()
            return
        }
        dspRouteSettleJob?.cancel()
        directWindowJob?.cancel()
        AudioCache.cancelPrefetch()
        DirectSourceGate.clear()
        mainToastHandler.post {
            activeServiceToast?.cancel()
            activeServiceToast = null
        }
        jadooDspManager.detach("Service stopped")
        outputReconfigureJob?.cancel()
        QualityUpgrade.onStreamUpgraded = null
        NerdStats.recordPlaybackState("Idle / No track active")
        NerdStats.clear()
        releaseLocks()
        audioDeviceCallback?.let { callback ->
            audioManager?.unregisterAudioDeviceCallback(callback)
        }
        headsetBroadcastReceiver?.let { receiver ->
            try {
                unregisterReceiver(receiver)
            } catch (e: Exception) {
                // Ignore if not registered
            }
        }
        serviceScope.cancel()
        clearHardwareBitPerfectMixer()
        if (::trackAnalyzer.isInitialized) {
            trackAnalyzer.release()
        }
        notificationGeneration++
        if (::playerListener.isInitialized) {
            if (::playerA.isInitialized) playerA.removeListener(playerListener)
            playerB?.removeListener(playerListener)
        }
        if (::crossfadeEngine.isInitialized) crossfadeEngine.release()
        if (::spatialAudioEngine.isInitialized) spatialAudioEngine.release()
        if (::autoConnectionTracker.isInitialized) {
            autoConnectionTracker.clear()
        }
        librarySessionCallback = null
        mediaSession?.run {
            release()
            mediaSession = null
        }
        sessionFacade?.release()
        sessionFacade = null
        if (::playerA.isInitialized) {
            playerA.release()
        }
        playerB?.release()
        playerB = null
        super.onDestroy()
    }

    private fun ensureStandbyPlayer(): ExoPlayer {
        playerB?.let { return it }
        val rfB = createRenderersFactory(
            spatialAudioProcessorB,
            transitionFilterProcessorB,
            configuredFloatOutput,
            isAudible = { (activePlayerOrNull() ?: playerA) === playerB }
        )
        return createPlayer(rfB, false).also { newPlayerB ->
            newPlayerB.skipSilenceEnabled = effectiveSkipSilenceEnabled()
            newPlayerB.volume = 0f
            playerB = newPlayerB
            if (::spatialAudioEngine.isInitialized) {
                spatialAudioEngine.attachPlayerB(newPlayerB.audioSessionId)
                applySpatialAudio()
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Headset / Earbuds In-Ear Auto-Pause & Auto-Resume Detection
    // ─────────────────────────────────────────────────────────────────────────

    private fun isHeadsetDevice(device: AudioDeviceInfo): Boolean {
        if (!device.isSink) return false
        val t = device.type
        return t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
               t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
               t == AudioDeviceInfo.TYPE_BLE_HEADSET ||
               t == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
               t == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
               t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
               t == AudioDeviceInfo.TYPE_USB_HEADSET ||
               t == AudioDeviceInfo.TYPE_USB_DEVICE ||
               t == AudioDeviceInfo.TYPE_HEARING_AID
    }

    private fun handleHeadsetDisconnected() {
        val player = activePlayerOrNull()
        val wasPlaying = player != null && (player.isPlaying || player.playWhenReady)
        if (!headsetTracker.onDisconnected(wasPlaying, SystemClock.elapsedRealtime())) return
        if (wasPlaying) {
            Log.d("ObsidianService", "Headset disconnected/removed while playing -> auto-pausing")
            isProgrammaticHeadsetPause = true
            try {
                player?.pause()
            } finally {
                isProgrammaticHeadsetPause = false
            }
            syncLocks()
        }
    }

    private fun handleHeadsetReconnected() {
        val decision = headsetTracker.onConnected(SystemClock.elapsedRealtime())
        if (decision.isDuplicate) return
        val elapsedText = decision.elapsedMs?.let { "${it}ms" } ?: "none"
        Log.d("ObsidianService", "Headset connected/inserted. wasPlaying=${decision.wasPlayingBeforeDisconnect}, elapsed=$elapsedText")
        if (decision.shouldAutoResume) {
            serviceScope.launch {
                // Allow audio HAL 350ms to complete hardware routing to the headset sink
                delay(350)
                val player = activePlayerOrNull()
                if (player != null &&
                    !player.isPlaying &&
                    player.mediaItemCount > 0 &&
                    player.playerError == null &&
                    !streamRetryState.isExhausted(streamRetryKey(player.currentMediaItem))
                ) {
                    Log.d("ObsidianService", "Auto-resuming playback after headset reconnection")
                    player.play()
                }
            }
        }
    }

    private fun setupHeadsetDetection() {
        audioDeviceCallback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                if (addedDevices?.any { it.isSink } != true) return
                AudioRouting.forget()
                val willRebuild = shouldEnableFloatOutput() != configuredFloatOutput
                requestOutputReconfiguration()
                scheduleDspRouteSettle(willRebuildPlayers = willRebuild)
                if (addedDevices.any { isHeadsetDevice(it) }) {
                    handleHeadsetReconnected()
                }
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                if (removedDevices?.any { it.isSink } != true) return
                if (removedDevices.any { it.id == AudioRouting.selectedId.value }) {
                    AudioRouting.forget()
                }
                val willRebuild = shouldEnableFloatOutput() != configuredFloatOutput
                requestOutputReconfiguration()
                scheduleDspRouteSettle(willRebuildPlayers = willRebuild)
                if (removedDevices.any { isHeadsetDevice(it) }) {
                    handleHeadsetDisconnected()
                }
            }
        }
        audioManager?.registerAudioDeviceCallback(audioDeviceCallback, android.os.Handler(android.os.Looper.getMainLooper()))

        headsetBroadcastReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (isInitialStickyBroadcast) return
                when (intent?.action) {
                    AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                        handleHeadsetDisconnected()
                    }
                    Intent.ACTION_HEADSET_PLUG -> {
                        val state = intent.getIntExtra("state", -1)
                        if (state == 1) {
                            handleHeadsetReconnected()
                        } else if (state == 0) {
                            handleHeadsetDisconnected()
                        }
                    }
                    BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
                    BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                        val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                        if (state == BluetoothProfile.STATE_CONNECTED) {
                            handleHeadsetReconnected()
                        } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                            handleHeadsetDisconnected()
                        }
                    }
                    "android.media.VOLUME_CHANGED_ACTION" -> {
                        if (intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) == AudioManager.STREAM_MUSIC) {
                            syncDspRouteAndVolume(forceReattach = false)
                        }
                    }
                }
            }
        }

        val filter = IntentFilter().apply {
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            addAction(Intent.ACTION_HEADSET_PLUG)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction("android.media.VOLUME_CHANGED_ACTION")
        }
        // RECEIVER_NOT_EXPORTED: these broadcasts come from the system/Bluetooth stack.
        // Other apps must not be able to inject fake disconnect/connect events.
        // (System broadcasts are still delivered to not-exported receivers on API 33+.)
        ContextCompat.registerReceiver(this, headsetBroadcastReceiver!!, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun enrichSessionMediaItem(item: MediaItem): MediaItem {
        val currentUri = item.localConfiguration?.uri
        val unwrappedLocal = currentUri?.let { AudioStreamRepository.unwrapLocalUriFromYouTubeScheme(it) }
        if (AudioStreamRepository.isLocalMediaId(item.mediaId) || unwrappedLocal != null) {
            val resolvedLocal = unwrappedLocal ?: AudioStreamRepository.toLocalMediaUri(item.mediaId)
            return if (currentUri == null || currentUri.scheme == "youtube") {
                item.buildUpon().setUri(resolvedLocal).build()
            } else {
                item
            }
        }
        val title = item.mediaMetadata.title?.toString().orEmpty()
        val artist = item.mediaMetadata.artist?.toString().orEmpty()
        val dur = currentUri?.getQueryParameter("d")?.toIntOrNull()
            ?: item.mediaMetadata.extras?.getInt("durationSeconds")?.takeIf { it > 0 }
            ?: (item.mediaMetadata.extras?.getLong("duration")?.div(1000))?.toInt()?.takeIf { it > 0 }

        if (title.isNotBlank()) {
            val target = TrackMatcher.Target(title = title, artist = artist, durationSec = dur)
            mediaItemTargets[item.mediaId] = target
            audioStreamRepository.cacheTarget(item.mediaId, target)
        }
        return if (currentUri != null && currentUri.scheme == "youtube" && currentUri.getQueryParameter("n").isNullOrBlank() && title.isNotBlank()) {
            val builder = currentUri.buildUpon().appendQueryParameter("n", title)
            if (artist.isNotBlank()) builder.appendQueryParameter("a", artist)
            if (dur != null && dur > 0) builder.appendQueryParameter("d", dur.toString())
            item.buildUpon().setUri(builder.build()).build()
        } else {
            item
        }
    }

    private fun extractTrackTarget(item: MediaItem): TrackMatcher.Target? {
        val uri = item.localConfiguration?.uri
        val fromUri = uri?.let { com.varun.obsidian.core.sources.SourceResolver.targetIn(it) }?.takeIf { it.title.isNotBlank() }
        val cached = mediaItemTargets[item.mediaId] ?: audioStreamRepository.getTarget(item.mediaId)
        if (fromUri != null) {
            return if (fromUri.durationSec != null) fromUri else fromUri.copy(durationSec = cached?.durationSec)
        }
        if (cached != null && cached.title.isNotBlank()) return cached
        val title = item.mediaMetadata.title?.toString()?.trim().orEmpty()
        if (title.isBlank()) return null
        val dur = uri?.getQueryParameter("d")?.toIntOrNull()
            ?: item.mediaMetadata.extras?.getInt("durationSeconds")?.takeIf { it > 0 }
            ?: (item.mediaMetadata.extras?.getLong("duration")?.div(1000))?.toInt()?.takeIf { it > 0 }
        return TrackMatcher.Target(
            title = title,
            artist = item.mediaMetadata.artist?.toString()?.trim().orEmpty(),
            durationSec = dur,
            album = item.mediaMetadata.albumTitle?.toString()?.trim()?.ifBlank { null },
        )
    }

    private fun refreshUpgradesForActivePlayback() {
        val livePlayer = activePlayerOrNull() ?: if (::playerA.isInitialized) playerA else return
        QualityUpgrade.onUpgradeSettingsChanged()
        livePlayer.currentMediaItem?.mediaId?.takeIf { it.isNotBlank() }?.let { autoHotSwapRetryCounts.remove(it) }
        prewarmUpcomingStreams()
        scheduleUpgradeCheckForActiveTrack(livePlayer)
    }

    private fun scheduleUpgradeCheckForActiveTrack(player: Player) {
        val currentItem = player.currentMediaItem ?: return
        val mediaId = currentItem.mediaId
        if (mediaId.isBlank() || AudioStreamRepository.isLocalMediaId(mediaId)) return
        val uri = currentItem.localConfiguration?.uri
        val uriStr = uri?.toString().orEmpty()
        if (uriStr.startsWith("file:") || uriStr.startsWith("content:")) return

        // Post when a Crossfade handoff is active so session.setPlayer() commits first; otherwise
        // run immediately on Main so Upgrading Quality state attaches in the same frame as transition.
        val dispatchContext = if (::crossfadeEngine.isInitialized && crossfadeEngine.isCrossfadingState) {
            Dispatchers.Main
        } else {
            Dispatchers.Main.immediate
        }
        serviceScope.launch(dispatchContext) {
            val activePlayer = activePlayerOrNull() ?: return@launch
            val activeItem = activePlayer.currentMediaItem ?: return@launch
            if (activeItem.mediaId != mediaId) return@launch

            val shelved = QualityUpgrade.shelvedFor(mediaId)
            if (shelved != null) {
                val shelveToken = QualityUpgrade.beginApplying(mediaId)
                try {
                    if (StreamContainer.lastServedUrl(mediaId) == shelved.url) {
                        QualityUpgrade.markServedDirectly(mediaId, shelved)
                        return@launch
                    }
                    // If the active player is still opening this track via youtube:// (not yet STATE_READY),
                    // ResolvingDataSource is about to serve forcedStream(mediaId) directly. Wait briefly for
                    // open resolution so we do not trigger a redundant self-hot-swap onto the same URL.
                    if (activePlayer.playbackState != Player.STATE_READY &&
                        QualityUpgrade.forcedStream(mediaId)?.url == shelved.url
                    ) {
                        var waitedMs = 0L
                        while (waitedMs < 2_500L &&
                            isActive &&
                            (activePlayerOrNull() ?: activePlayer).currentMediaItem?.mediaId == mediaId &&
                            (activePlayerOrNull() ?: activePlayer).playbackState != Player.STATE_READY &&
                            StreamContainer.lastServedUrl(mediaId) != shelved.url
                        ) {
                            kotlinx.coroutines.delay(25L)
                            waitedMs += 25L
                        }
                        val liveNow = activePlayerOrNull() ?: return@launch
                        if (liveNow.currentMediaItem?.mediaId != mediaId) return@launch
                        if (StreamContainer.lastServedUrl(mediaId) == shelved.url) {
                            QualityUpgrade.markServedDirectly(mediaId, shelved)
                            return@launch
                        }
                    }
                    handleStreamUpgrade(mediaId, shelved)
                } finally {
                    QualityUpgrade.endApplying(mediaId, shelveToken)
                }
                return@launch
            }

            val existingForced = QualityUpgrade.forcedStream(mediaId)
            if ((existingForced != null && !QualityUpgrade.needsLosslessFollowUp(existingForced.format)) ||
                QualityUpgrade.isPending(mediaId)
            ) {
                return@launch
            }
            if (uri?.getQueryParameter("direct") == "1" ||
                uri?.getQueryParameter("fallback") == "1" ||
                uri?.getQueryParameter("prefer_download") == "1"
            ) return@launch

            val request = com.varun.obsidian.core.sources.SourceResolver.requestForNow()
            if (request !is com.varun.obsidian.core.sources.StreamRequest.Lossless && !request.wantsDolbyAtmos) return@launch
            if (!com.varun.obsidian.core.sources.SourceResolver.canSubstituteForYouTube()) return@launch

            val currentPlayingFormat = inferCurrentPlayingFormat(
                currentQuality = audioQualityStore.qualityFor(mediaId),
                curUri = uriStr,
                nerd = NerdStats.current.value,
            )
            if (currentPlayingFormat.isDolbyAtmos) return@launch
            if (currentPlayingFormat.isLossless == true &&
                com.varun.obsidian.core.sources.SourceResolver.qualityTierOf(currentPlayingFormat) ==
                com.varun.obsidian.core.sources.SourceResolver.AudioQualityTier.HI_RES_LOSSLESS
            ) {
                return@launch
            }

            val target = extractTrackTarget(activeItem) ?: return@launch
            QualityUpgrade.settledForLess(mediaId, target, currentPlayingFormat, "youtube")
        }
    }

    private fun activeUpgradeWindowIds(player: Player): Set<String> {
        val ids = LinkedHashSet<String>(4)
        player.currentMediaItem?.mediaId?.takeIf { it.isNotBlank() }?.let { ids.add(it) }
        val timeline = player.currentTimeline
        val curIdx = player.currentMediaItemIndex
        if (!timeline.isEmpty && curIdx != C.INDEX_UNSET) {
            val prevIdx = timeline.getPreviousWindowIndex(curIdx, player.repeatMode, player.shuffleModeEnabled)
            if (prevIdx != C.INDEX_UNSET && prevIdx in 0 until player.mediaItemCount) {
                player.getMediaItemAt(prevIdx).mediaId.takeIf { it.isNotBlank() }?.let { ids.add(it) }
            }
            var cursor = curIdx
            repeat(2) {
                val nextIdx = timeline.getNextWindowIndex(cursor, player.repeatMode, player.shuffleModeEnabled)
                if (nextIdx == C.INDEX_UNSET || nextIdx !in 0 until player.mediaItemCount) return@repeat
                player.getMediaItemAt(nextIdx).mediaId.takeIf { it.isNotBlank() }?.let { ids.add(it) }
                cursor = nextIdx
            }
        }
        return ids
    }

    private fun handleStreamUpgrade(
        mediaId: String,
        stream: SourceStream,
        notifyUser: Boolean = false,
        allowRetryOnFailure: Boolean = true,
    ) {
        if (AudioStreamRepository.isLocalMediaId(mediaId)) return
        val incomingTier = com.varun.obsidian.core.sources.SourceResolver.qualityTierOf(stream.format)

        val activePlayer = activePlayerOrNull() ?: if (::playerA.isInitialized) playerA else return
        val currentItem = activePlayer.currentMediaItem
        if (currentItem?.mediaId != mediaId) {
            Log.d("ObsidianService", "Upgrade ready for $mediaId but current item is ${currentItem?.mediaId}")
            return
        }
        if (StreamContainer.lastServedUrl(mediaId) == stream.url) {
            QualityUpgrade.markServedDirectly(mediaId, stream)
            QualityUpgrade.confirmUpgradeApplied(mediaId, stream.format)
            if (notifyUser) showQualityToast("Already playing ${stream.format.summary}")
            return
        }

        // Monotonic check against currently playing format (never infer Lossless FLAC from ?q=hifi marker alone,
        // because lossy AAC 320kbps upgrades also use the ?q=hifi URI tag and clear audioQualityStore).
        val currentPlayingFormat = inferCurrentPlayingFormat(
            currentQuality = audioQualityStore.qualityFor(mediaId),
            curUri = currentItem.localConfiguration?.uri?.toString().orEmpty(),
            nerd = NerdStats.current.value,
        )

        val allowLosslessUpgrade = com.varun.obsidian.core.sources.SourceResolver.wantsLosslessForPlayback() ||
            QualityUpgrade.isHandAsked(mediaId)
        if (!com.varun.obsidian.core.sources.SourceResolver.isBetterQuality(
                candidate = stream.format,
                current = currentPlayingFormat,
                wantsLossless = allowLosslessUpgrade,
            )
        ) {
            Log.d("ObsidianService", "Ignoring upgrade for $mediaId: incoming ${stream.format.summary} is not better than current ${currentPlayingFormat.summary}")
            if (notifyUser) showQualityToast("No higher quality stream found")
            return
        }

        // Check against in-flight upgrade (never block Dolby Atmos behind a non-Atmos upgrade)
        if (inFlightUpgradeId == mediaId && inFlightUpgradeTier != null) {
            if (!stream.format.isDolbyAtmos && incomingTier.rank <= inFlightUpgradeTier!!.rank) {
                Log.d("ObsidianService", "Ignoring upgrade for $mediaId: tier $incomingTier <= in-flight tier $inFlightUpgradeTier")
                return
            }
        }

        // Cancel previous in-flight upgrade if incoming is strictly higher tier (e.g. Hi-Res superseding 16-bit Lossless)
        activeUpgradeJob?.cancel(null)

        val swapToken = QualityUpgrade.beginApplying(mediaId)
        activeUpgradeJob = serviceScope.launch(Dispatchers.Main) {
            val myJob = coroutineContext[kotlinx.coroutines.Job]
            inFlightUpgradeId = mediaId
            inFlightUpgradeTier = incomingTier

            try {
                // If crossfade or a cancelling prior hot-swap is active, wait briefly until idle
                var waited = 0L
                while (::crossfadeEngine.isInitialized &&
                    (crossfadeEngine.isCrossfadingState || crossfadeEngine.isHotSwappingActive) &&
                    waited < 16_000L
                ) {
                    kotlinx.coroutines.delay(50)
                    waited += 50
                    val livePlayer = activePlayerOrNull() ?: activePlayer
                    if (livePlayer.currentMediaItem?.mediaId != mediaId || !isActive) return@launch
                }
                val liveNow = activePlayerOrNull() ?: activePlayer
                if (liveNow.currentMediaItem?.mediaId != mediaId || !isActive) return@launch

                // Wait if AutoMix speed-ease is still settling to 1.0f so hot-swap standby matches steady pitch
                var speedWaitMs = 0L
                while (kotlin.math.abs(liveNow.playbackParameters.speed - 1.0f) > 0.01f &&
                    liveNow.currentMediaItem?.mediaId == mediaId &&
                    isActive &&
                    speedWaitMs < 2_500L
                ) {
                    kotlinx.coroutines.delay(50)
                    speedWaitMs += 50L
                }
                if (liveNow.currentMediaItem?.mediaId != mediaId || !isActive) return@launch

                val currentPos = liveNow.currentPosition
                val reserveMs = if (::crossfadeEngine.isInitialized) crossfadeEngine.transitionLeadReserveMs() else 12_000L
                // Reserve AutoMix/Crossfade tail lead window while preserving cached upgrade for replay/future play
                if (!notifyUser && liveNow.duration > 0 && liveNow.duration - currentPos < reserveMs) {
                    Log.d("ObsidianService", "Upgrade deferred for $mediaId: ${liveNow.duration - currentPos}ms < transition reserve ${reserveMs}ms; keeping cached")
                    QualityUpgrade.force(mediaId, stream)
                    QualityUpgrade.unshelve(mediaId)
                    return@launch
                }

                val currentUri = currentItem.localConfiguration?.uri?.toString() ?: "youtube://$mediaId"
                val upgradedUri = QualityUpgrade.upgradedUri(currentUri)

                val declaredMime = StreamContainer.manifestServing(mediaId) ?: StreamContainer.manifestMimeOf(stream.url)
                val upgradedItem = currentItem.buildUpon()
                    .setUri(Uri.parse(
                        if (declaredMime != null) StreamContainer.markedForManifestReopen(upgradedUri, declaredMime)
                        else upgradedUri
                    ))
                    .apply {
                        if (declaredMime != null) {
                            setMimeType(declaredMime)
                        }
                    }
                    .build()

                val previousForced = QualityUpgrade.forcedStream(mediaId)
                QualityUpgrade.force(mediaId, stream)
                QualityUpgrade.shelve(mediaId, stream)

                // If paused on an explicit manual upgrade, replace item cleanly preserving pause state.
                if (notifyUser && !liveNow.isPlaying && !liveNow.playWhenReady) {
                    replaceCurrentItemPreservingPosition(liveNow, upgradedItem, currentPos, preservePlayState = true)
                    autoHotSwapRetryCounts.remove(mediaId)
                    publishUpgradedStreamState(mediaId, stream)
                    showQualityToast("Upgraded to ${stream.format.summary}")
                    return@launch
                }

                // ── Seamless Dual-Player Hot-Swap (Zero audio dropout & smooth 65ms blend) ──
                val swapOutcome = if (::crossfadeEngine.isInitialized &&
                    !crossfadeEngine.isCrossfadingState &&
                    !crossfadeEngine.isHotSwappingActive
                ) {
                    crossfadeEngine.hotSwapActiveStreamOutcome(upgradedItem, mediaId)
                } else {
                    CrossfadeEngine.HotSwapOutcome.ABORTED_NO_ERROR
                }

                when (swapOutcome) {
                    CrossfadeEngine.HotSwapOutcome.SWAPPED -> {
                        autoHotSwapRetryCounts.remove(mediaId)
                        publishUpgradedStreamState(mediaId, stream)
                        if (notifyUser) showQualityToast("Upgraded to ${stream.format.summary}")
                        return@launch
                    }
                    CrossfadeEngine.HotSwapOutcome.FAILED_STREAM -> {
                        audioStreamRepository.markStreamFailed(mediaId, stream.url, demoteCodec = false)
                        QualityUpgrade.clearUnappliedUpgrade(mediaId, stream.url)
                        if (previousForced != null && previousForced.url != stream.url) {
                            QualityUpgrade.force(mediaId, previousForced)
                        }
                        Log.d("ObsidianService", "Hot-swap standby audition failed for $mediaId; cleared unapplied upgrade")
                        val isMonochromeSessionIssue =
                            com.varun.obsidian.core.sources.monochrome.MonochromeSource.sessionRequiredAlert.value &&
                                com.varun.obsidian.core.sources.monochrome.MonochromeSource.isMonochromeHostUrl(stream.url)
                        if (isMonochromeSessionIssue) {
                            if (notifyUser) showQualityToast("Native Lossless session expired — verify in Profile Settings")
                            return@launch
                        }
                        val retryTarget = extractTrackTarget(liveNow.currentMediaItem ?: currentItem)?.copy(isDirectYouTube = false)
                        if (allowRetryOnFailure && retryTarget != null && retryTarget.title.isNotBlank()) {
                            if (notifyUser) {
                                val nextStream = withContext(Dispatchers.IO) {
                                    SourceResolver.upgradeFor(
                                        target = retryTarget,
                                        playing = currentPlayingFormat,
                                        servedBy = null,
                                        forceLossless = true,
                                    )
                                }
                                val liveAfterSearch = activePlayerOrNull() ?: liveNow
                                if (isActive && liveAfterSearch.currentMediaItem?.mediaId == mediaId && nextStream != null && nextStream.url != stream.url) {
                                    activeUpgradeJob = null
                                    handleStreamUpgrade(
                                        mediaId = mediaId,
                                        stream = nextStream,
                                        notifyUser = true,
                                        allowRetryOnFailure = false,
                                    )
                                    return@launch
                                }
                            } else if ((autoHotSwapRetryCounts[mediaId] ?: 0) < 1) {
                                autoHotSwapRetryCounts[mediaId] = 1
                                QualityUpgrade.settledForLess(mediaId, retryTarget, currentPlayingFormat, "youtube")
                                return@launch
                            }
                        }
                        if (notifyUser) showQualityToast("Upgrade stream failed to play")
                        return@launch
                    }
                    CrossfadeEngine.HotSwapOutcome.ABORTED_NO_ERROR -> {
                        val liveAfter = activePlayerOrNull() ?: activePlayer
                        if (liveAfter.currentMediaItem?.mediaId == mediaId) {
                            QualityUpgrade.unshelve(mediaId)
                        }
                        Log.d("ObsidianService", "Hot-swap aborted without stream error for $mediaId; preserving cached upgrade")
                        if (notifyUser) showQualityToast("Upgrade queued for next play")
                        return@launch
                    }
                }
            } finally {
                if (activeUpgradeJob === myJob) {
                    inFlightUpgradeId = null
                    inFlightUpgradeTier = null
                    activeUpgradeJob = null
                }
                QualityUpgrade.endApplying(mediaId, swapToken)
            }
        }
    }

    private fun reopenForCacheOriginMismatch(
        player: Player,
        item: MediaItem,
        uri: Uri?,
        position: Long,
        mismatch: CacheOriginMismatchReopen,
        isStandby: Boolean,
    ): Boolean {
        val uriString = uri?.toString() ?: return false
        val targetUri = if (mismatch.reopenAsDirectYouTube) {
            Uri.parse(PlaybackFallback.directYouTubeSourceUri(uriString))
        } else {
            Uri.parse(QualityUpgrade.upgradedUri(uriString))
        }
        if (targetUri.toString() == uriString) return false
        val reopenedItem = item.buildUpon()
            .setUri(targetUri)
            .setMimeType(null)
            .build()
        val entryId = item.queueEntryId()
        Log.w(
            "ObsidianService",
            "Reopening ${mismatch.mediaId} into isolated cache bucket (direct=${mismatch.reopenAsDirectYouTube}, standby=$isStandby)"
        )
        val action: suspend () -> Unit = {
            delay(150)
            withContext(Dispatchers.IO) { AudioCache.discardKey(AudioCache.cacheKeyOf(uri)) }
            if (isStandby) {
                if (::crossfadeEngine.isInitialized &&
                    player === crossfadeEngine.standbyPlayerInstance &&
                    player.currentMediaItem?.queueEntryId() == entryId
                ) {
                    val idx = player.currentMediaItemIndex
                    if (idx in 0 until player.mediaItemCount) {
                        player.replaceMediaItem(idx, reopenedItem)
                        if (position > 0L) player.seekTo(idx, position)
                        player.prepare()
                    }
                }
            } else {
                val current = activePlayerOrNull()
                if (current != null &&
                    current === player &&
                    current.playWhenReady &&
                    current.currentMediaItem?.queueEntryId() == entryId
                ) {
                    val idx = current.currentMediaItemIndex
                    if (idx in 0 until current.mediaItemCount) {
                        current.replaceMediaItem(idx, reopenedItem)
                        current.seekTo(idx, position)
                        current.prepare()
                        current.play()
                    }
                }
            }
        }
        if (isStandby) {
            serviceScope.launch(Dispatchers.Main) { action() }
        } else {
            errorRecoveryJob = serviceScope.launch(Dispatchers.Main) { action() }
        }
        return true
    }

    private fun replayAsManifest(
        player: Player,
        item: MediaItem,
        uri: Uri?,
        position: Long,
        isStandby: Boolean = false,
        required: ManifestTypeRequired? = null,
    ): Boolean {
        val mediaId = item.mediaId
        if (item.localConfiguration?.mimeType != null) return false
        val playbackUri = uri ?: return false
        if (required != null && required.requestUri != playbackUri) return false
        val mime = required?.mimeType ?: StreamContainer.manifestServing(mediaId) ?: return false
        val markedUri = StreamContainer.markedForManifestReopen(playbackUri.toString(), mime)
        if (markedUri == playbackUri.toString()) return false
        val reopenedUri = if (required != null) {
            val key = Uri.parse(markedUri).buildUpon()
                .appendQueryParameter("manifest_ticket", manifestSequence.incrementAndGet().toString())
                .build().toString()
            if (pendingManifests.size >= 48) {
                val oldest = pendingManifests.keys.minByOrNull {
                    Uri.parse(it).getQueryParameter("manifest_ticket")?.toLongOrNull() ?: 0L
                }
                oldest?.let(pendingManifests::remove)
            }
            pendingManifests[key] = required
            key
        } else markedUri

        if (required != null) {
            Log.d("ObsidianService", "Opening $mediaId as $mime before reading playlist (standby=$isStandby)")
        } else {
            Log.w("ObsidianService", "Reopening $mediaId as $mime after format failure (standby=$isStandby)")
        }
        val declared = item.buildUpon()
            .setUri(Uri.parse(reopenedUri))
            .setMimeType(mime)
            .build()
        val action: () -> Unit = {
            serviceScope.launch(Dispatchers.IO) {
                delay(300)
                AudioCache.discard(playbackUri, keepComplete = false)
            }
            if (isStandby) {
                if (::crossfadeEngine.isInitialized &&
                    player === crossfadeEngine.standbyPlayerInstance &&
                    player.currentMediaItem?.queueEntryId() == item.queueEntryId()
                ) {
                    val idx = player.currentMediaItemIndex
                    if (idx in 0 until player.mediaItemCount) {
                        player.replaceMediaItem(idx, declared)
                        if (position > 0L) player.seekTo(idx, position)
                        player.prepare()
                    }
                }
            } else {
                val live = activePlayerOrNull()
                if (live != null && live === player && live.playWhenReady && live.currentMediaItem?.queueEntryId() == item.queueEntryId()) {
                    val resumeAt = live.currentPosition.takeIf { it >= 0 } ?: position
                    val idx = live.currentMediaItemIndex
                    live.replaceMediaItem(idx, declared)
                    live.seekTo(idx, resumeAt)
                    live.prepare()
                    live.play()
                }
            }
        }
        if (isStandby) {
            serviceScope.launch(Dispatchers.Main) { action() }
        } else {
            errorRecoveryJob = serviceScope.launch(Dispatchers.Main) { action() }
        }
        return true
    }

    private fun onPromotionDenied() {
        Log.w("ObsidianService", "Background playback start denied by Android")
        // Do not retry promotion from a still-buffering player, or interrupt an existing session.
        if (!isPlaybackOngoing()) {
            val player = activePlayerOrNull()
            if (player?.playWhenReady == true) {
                player.pause()
                showPlaybackErrorToast("Open Obsidian and press Play to resume playback.")
            }
            syncLocks(immediateRelease = true)
            stopSelf()
        }
    }

    private fun isForegroundServiceStartNotAllowed(t: Throwable): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            t is android.app.ForegroundServiceStartNotAllowedException
        ) {
            return true
        }
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            t is SecurityException
    }

    override fun startForegroundService(service: Intent?): ComponentName? =
        runWithForegroundGuard(
            shouldSuppress = ::isForegroundServiceStartNotAllowed,
            onSuppressed = { onPromotionDenied() },
            fallback = { null },
            block = { super.startForegroundService(service) }
        )

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        runWithForegroundGuard(
            shouldSuppress = ::isForegroundServiceStartNotAllowed,
            onSuppressed = { onPromotionDenied() },
            fallback = {},
            block = { super.onUpdateNotification(session, startInForegroundRequired) }
        )
    }

    private fun restreamMissingLocalFile(
        player: Player,
        item: MediaItem,
        uri: Uri?,
        position: Long,
    ): Boolean {
        val mediaId = item.mediaId
        val canRestream = PlaybackFallback.canRestreamMissingDownload(
            mediaId = mediaId,
            uriScheme = uri?.scheme,
            isLocalLibraryId = AudioStreamRepository.isLocalMediaId(mediaId),
            isValidRemoteVideoId = AudioStreamRepository.isValidYouTubeVideoId(mediaId),
        )
        if (!canRestream) return false
        // If offline, don't swap to a youtube:// URI that would just report a misleading network error.
        if (!downloadRepository.isNetworkConnected() && AudioCache.isOffline()) return false

        val restreamUri = Uri.Builder()
            .scheme("youtube")
            .authority(mediaId)
            .apply {
                item.mediaMetadata.title?.toString()?.takeIf { it.isNotBlank() }?.let { appendQueryParameter("n", it) }
                item.mediaMetadata.artist?.toString()?.takeIf { it.isNotBlank() }?.let { appendQueryParameter("a", it) }
                item.mediaMetadata.albumTitle?.toString()?.takeIf { it.isNotBlank() }?.let { appendQueryParameter("l", it) }
            }
            .build()
        val restreamItem = item.buildUpon()
            .setUri(restreamUri)
            .setMimeType(null)
            .build()

        Log.w("ObsidianService", "Downloaded file missing ($uri) for $mediaId; forgetting stale record and streaming online at ${position}ms")
        streamRetryState.onTrackChanged(null)
        streamRetryState.onTrackChanged(streamRetryKey(restreamItem))
        audioStreamRepository.clearFailures(mediaId)
        errorRecoveryJob = serviceScope.launch(Dispatchers.Main) {
            withContext(Dispatchers.IO) { downloadRepository.forgetMissingDownload(mediaId) }
            val current = activePlayerOrNull() ?: return@launch
            if (current !== player || !current.playWhenReady || current.currentMediaItem?.queueEntryId() != item.queueEntryId()) return@launch
            val idx = current.currentMediaItemIndex
            if (idx !in 0 until current.mediaItemCount) return@launch
            current.replaceMediaItem(idx, restreamItem)
            current.seekTo(idx, position.coerceAtLeast(0L))
            current.prepare()
            current.play()
        }
        return true
    }

    private fun fallbackFailedAlternativeToYouTube(
        player: Player,
        item: MediaItem,
        uri: Uri?,
        position: Long,
        knownAlternative: Boolean = false,
    ): Boolean {
        val mediaId = item.mediaId
        val uriString = uri?.toString() ?: ""
        if (AudioStreamRepository.isLocalMediaId(mediaId) ||
            uriString.startsWith("file:", ignoreCase = true) ||
            uriString.startsWith("content:", ignoreCase = true)
        ) {
            return false
        }
        val isDirectYouTube = uriString.contains("direct=1") ||
            uriString.contains("fallback=1") ||
            mediaItemTargets[mediaId]?.isDirectYouTube == true
        if (isDirectYouTube) return false

        val isAlternativeOrLossless = knownAlternative ||
            PlaybackFallback.isAlternative(uriString, mediaId) ||
            uriString.contains("q=hifi") ||
            NerdStats.isLosslessFileUri(uriString) ||
            QualityUpgrade.forcedStream(mediaId) != null

        if (!isAlternativeOrLossless) return false

        val fallbackItem = item.toYouTubeFallbackMediaItem()
            ?: item.buildUpon()
                .setUri(Uri.parse("youtube://$mediaId?direct=1"))
                .setMimeType(null)
                .build()

        QualityUpgrade.clear(mediaId)
        QualityUpgrade.unshelve(mediaId)
        StreamChoice.refuseSubstitutes(mediaId)
        StreamChoice.forget(mediaId)
        directFallbackMediaIds += mediaId
        NerdStats.clear(null)
        audioStreamRepository.invalidateCache(mediaId)
        // Only the replacement MediaItem URI carries `direct=1` for this attempt; keep the shared
        // Target clean (`isDirectYouTube = false`) so future replays still attempt lossless/addons.
        mediaItemTargets.putIfAbsent(
            mediaId,
            TrackMatcher.Target(title = item.mediaMetadata.title?.toString() ?: "")
        )

        Log.w(
            "ObsidianService",
            "$mediaId failed on an alternative source; falling back cleanly to YouTube at ${position}ms"
        )
        errorRecoveryJob = serviceScope.launch(Dispatchers.Main) {
            kotlinx.coroutines.delay(300)
            if (uri != null) {
                withContext(Dispatchers.IO) { AudioCache.discard(uri, keepComplete = false) }
            }
            val current = activePlayerOrNull() ?: return@launch
            if (current !== player || !current.playWhenReady || current.currentMediaItem?.queueEntryId() != item.queueEntryId()) return@launch
            val resumeAt = current.currentPosition.takeIf { it >= 0 } ?: position
            val idx = current.currentMediaItemIndex
            current.replaceMediaItem(idx, fallbackItem)
            current.seekTo(idx, resumeAt)
            current.prepare()
            current.play()
        }
        return true
    }

    private fun pauseOrAdvanceOnTerminalTrackError(
        player: Player,
        error: PlaybackException,
        message: String,
        confirmedUnavailable: Boolean,
        suggestRetry: Boolean = true,
        reason: AudioStreamRepository.StreamFailureReason? = null,
        isOffline: Boolean = false,
    ) {
        val canMoveNext = player.playWhenReady && player.repeatMode != Player.REPEAT_MODE_ONE &&
            player.hasNextMediaItem() && player.nextMediaItemIndex != player.currentMediaItemIndex
        val confirmedAdvance = shouldAdvanceQueueAfterTrackError(
            canMoveNext,
            confirmedUnavailable,
            consecutiveTrackSkipsOnError,
        )
        val quietSkip = shouldQuietlySkipOnTrackError(
            hasNextMediaItem = canMoveNext,
            isOffline = isOffline,
            reason = reason,
            consecutiveErrorSkips = consecutiveTrackSkipsOnError,
        )
        val advance = confirmedAdvance || quietSkip
        com.varun.obsidian.core.utils.AppDiagnosticManager.recordEvent(
            "WARN", "ObsidianService", "Playback ${error.errorCodeName}, advance=$advance, skips=$consecutiveTrackSkipsOnError"
        )
        if (advance) {
            consecutiveTrackSkipsOnError++
            Log.w("ObsidianService", "Skipping unplayable track quietly ($consecutiveTrackSkipsOnError): $message")
            player.seekToNextMediaItem()
            player.prepare()
        } else {
            player.pause()
            syncLocks(immediateRelease = true)
            val toastText = if (suggestRetry) "$message Press Play to retry." else message
            showPlaybackErrorToast(toastText)
        }
    }

    private fun showQualityToast(message: String) {
        postThrottledToast(message, android.widget.Toast.LENGTH_SHORT, isError = false)
    }

    private fun publishUpgradedStreamState(mediaId: String, stream: SourceStream) {
        val sourceName = stream.sourceConfigId
            ?.let { com.varun.obsidian.core.sources.SourceRegistry.config(it)?.displayName }
            ?: "Upgrade"
        if (stream.format.isLossless == true) {
            val badgeLabel = NerdStats.codecLabel(stream.format.codec) ?: "FLAC"
            audioQualityStore.publish(
                mediaId,
                AudioQuality(
                    codec = badgeLabel,
                    lossless = true,
                    bitDepth = stream.format.bitDepth ?: 16,
                    sampleRateHz = stream.format.sampleRateHz ?: 44100,
                    channels = stream.format.channels ?: 2,
                    sourceName = sourceName
                )
            )
        } else {
            audioQualityStore.clear(mediaId)
        }
        NerdStats.onSourceStream(mediaId, stream.format, sourceName)
        StreamContainer.recordAlternative(mediaId, true)
        QualityUpgrade.confirmUpgradeApplied(mediaId, stream.format)
        QualityUpgrade.unshelve(mediaId)
        applySpatialAudio()
    }

    private fun replaceCurrentItemPreservingPosition(
        player: Player,
        item: MediaItem,
        positionMs: Long,
        preservePlayState: Boolean,
    ) {
        val idx = player.currentMediaItemIndex
        if (idx == C.INDEX_UNSET) return
        val wasPlayWhenReady = player.playWhenReady
        player.replaceMediaItem(idx, item)
        player.seekTo(idx, positionMs.coerceAtLeast(0L))
        player.prepare()
        if (preservePlayState) {
            player.playWhenReady = wasPlayWhenReady
        }
    }

    private fun manualUpgradeCurrentTrack() {
        val livePlayer = activePlayerOrNull() ?: if (::playerA.isInitialized) playerA else return
        val currentItem = livePlayer.currentMediaItem ?: return
        val mediaId = currentItem.mediaId
        val curUri = currentItem.localConfiguration?.uri?.toString().orEmpty()
        if (mediaId.isBlank() || PlaybackFallback.shouldSkipFallback(mediaId, curUri)) {
            showQualityToast("Local files cannot be upgraded")
            return
        }
        if (!com.varun.obsidian.core.sources.SourceResolver.canSubstituteForYouTube()) {
            showQualityToast("No higher-quality sources enabled")
            return
        }
        val currentPlayingFormat = inferCurrentPlayingFormat(
            currentQuality = audioQualityStore.qualityFor(mediaId),
            curUri = curUri,
            nerd = NerdStats.current.value,
        )
        val wantsDolby = userPreferencesManager.dolbyAtmos
        if (currentPlayingFormat.isDolbyAtmos ||
            (!wantsDolby &&
                com.varun.obsidian.core.sources.SourceResolver.qualityTierOf(currentPlayingFormat) ==
                com.varun.obsidian.core.sources.SourceResolver.AudioQualityTier.HI_RES_LOSSLESS)
        ) {
            showQualityToast("Already playing highest quality")
            return
        }
        val baseTarget = extractTrackTarget(currentItem)
        if (baseTarget == null || baseTarget.title.isBlank()) {
            showQualityToast("Track info unavailable for upgrade")
            return
        }

        manualQualityJob?.cancel()
        if (inFlightUpgradeId == mediaId) {
            activeUpgradeJob?.cancel(null)
        }
        autoHotSwapRetryCounts.remove(mediaId)
        QualityUpgrade.askByHand(mediaId)
        QualityUpgrade.unshelve(mediaId)
        StreamContainer.lastServedUrl(mediaId)?.let { QualityUpgrade.clearUnappliedUpgrade(mediaId, it) }
        audioStreamRepository.invalidateCache(mediaId)

        val servedBy = if (PlaybackFallback.isAlternative(curUri, mediaId)) {
            QualityUpgrade.forcedStream(mediaId)?.sourceConfigId
        } else {
            "youtube"
        }
        val cleanTarget = baseTarget.copy(isDirectYouTube = false)

        manualQualityJob = serviceScope.launch(Dispatchers.Main) {
            val manualToken = QualityUpgrade.beginApplying(mediaId)
            try {
                showQualityToast("Searching for higher quality...")
                val upgraded = withContext(Dispatchers.IO) {
                    com.varun.obsidian.core.sources.SourceResolver.upgradeFor(
                        target = cleanTarget,
                        playing = currentPlayingFormat,
                        servedBy = servedBy,
                        forceLossless = true,
                    )
                }
                if (!isActive) return@launch
                val nowPlayer = activePlayerOrNull() ?: livePlayer
                if (nowPlayer.currentMediaItem?.mediaId != mediaId) return@launch
                if (upgraded == null) {
                    val msg = if (com.varun.obsidian.core.sources.monochrome.MonochromeSource.sessionRequiredAlert.value &&
                        userPreferencesManager.isMonochromeSelectedAnywhere
                    ) {
                        when (com.varun.obsidian.core.sources.monochrome.MonochromeSessionManager.status.value) {
                            com.varun.obsidian.core.sources.monochrome.MonochromeSessionManager.VerificationStatus.VERIFYING ->
                                "Verifying Native Lossless in background…"
                            com.varun.obsidian.core.sources.monochrome.MonochromeSessionManager.VerificationStatus.INTERACTIVE_REQUIRED ->
                                "Native Lossless needs quick verification in Profile Settings"
                            else ->
                                "Native Lossless session expired — renewing in background"
                        }
                    } else {
                        "No higher quality stream found"
                    }
                    showQualityToast(msg)
                    return@launch
                }
                handleStreamUpgrade(mediaId, upgraded, notifyUser = true)
            } finally {
                QualityUpgrade.endApplying(mediaId, manualToken)
            }
        }
    }

    private fun revertCurrentTrackToOriginalAudio() {
        val livePlayer = activePlayerOrNull() ?: if (::playerA.isInitialized) playerA else return
        val currentItem = livePlayer.currentMediaItem ?: return
        val mediaId = currentItem.mediaId
        val curUri = currentItem.localConfiguration?.uri?.toString().orEmpty()
        if (mediaId.isBlank() || PlaybackFallback.shouldSkipFallback(mediaId, curUri)) {
            showQualityToast("Local files already use original audio")
            return
        }

        manualQualityJob?.cancel()
        if (inFlightUpgradeId == mediaId) {
            activeUpgradeJob?.cancel(null)
        }
        autoHotSwapRetryCounts.remove(mediaId)
        QualityUpgrade.forget(mediaId)
        QualityUpgrade.refuseUpgrades(mediaId)
        StreamChoice.refuseSubstitutes(mediaId)
        StreamChoice.forget(mediaId)
        audioStreamRepository.invalidateCache(mediaId)

        val alreadyDirectYouTube = (curUri.contains("direct=1") || curUri.contains("fallback=1")) &&
            audioQualityStore.qualityFor(mediaId) == null &&
            !PlaybackFallback.isAlternative(curUri, mediaId) &&
            NerdStats.current.value?.sourceName == "YouTube"
        if (alreadyDirectYouTube) {
            showQualityToast("Already playing Original Audio")
            return
        }

        StreamContainer.recordAlternative(mediaId, false)
        val baseUri = if (curUri.startsWith("youtube://")) curUri else "youtube://$mediaId"
        val originalUri = "${PlaybackFallback.directYouTubeSourceUri(baseUri)}&orig_ts=${System.currentTimeMillis()}"
        val originalItem = currentItem.buildUpon()
            .setUri(Uri.parse(originalUri))
            .setMimeType(null)
            .build()

        manualQualityJob = serviceScope.launch(Dispatchers.Main) {
            val nowPlayer = activePlayerOrNull() ?: livePlayer
            if (nowPlayer.currentMediaItem?.mediaId != mediaId) return@launch
            val pos = nowPlayer.currentPosition.coerceAtLeast(0L)
            val outcome = if ((nowPlayer.isPlaying || nowPlayer.playWhenReady) &&
                ::crossfadeEngine.isInitialized &&
                !crossfadeEngine.isCrossfadingState &&
                !crossfadeEngine.isHotSwappingActive
            ) {
                crossfadeEngine.hotSwapActiveStreamOutcome(originalItem, mediaId)
            } else {
                CrossfadeEngine.HotSwapOutcome.ABORTED_NO_ERROR
            }

            if (outcome == CrossfadeEngine.HotSwapOutcome.ABORTED_NO_ERROR) {
                replaceCurrentItemPreservingPosition(nowPlayer, originalItem, pos, preservePlayState = true)
            } else if (outcome == CrossfadeEngine.HotSwapOutcome.FAILED_STREAM) {
                showQualityToast("Could not switch to Original Audio")
                return@launch
            }

            audioQualityStore.clear(mediaId)
            NerdStats.onSourceStream(mediaId, StreamFormat(codec = "opus", isLossless = false, kbps = 160), "YouTube")
            updateAudioEffectSession()
            showQualityToast("Switched to Original Audio")
        }
    }

    private fun postThrottledToast(message: String, duration: Int, isError: Boolean) {
        if (!serviceToastThrottle.shouldShow(message, isError, SystemClock.elapsedRealtime())) return
        mainToastHandler.post {
            activeServiceToast?.cancel()
            activeServiceToast = android.widget.Toast.makeText(applicationContext, message, duration).also {
                it.show()
            }
        }
    }

    private fun showPlaybackErrorToast(message: String) {
        postThrottledToast(message, android.widget.Toast.LENGTH_LONG, isError = true)
    }
}

internal fun inferCurrentPlayingFormat(
    currentQuality: com.varun.obsidian.core.audio.AudioQuality?,
    curUri: String,
    nerd: com.varun.obsidian.core.sources.NerdStats.Snapshot?,
): StreamFormat {
    if (currentQuality != null) {
        return StreamFormat(
            codec = currentQuality.codec,
            isLossless = currentQuality.lossless,
            bitDepth = currentQuality.bitDepth,
            sampleRateHz = currentQuality.sampleRateHz,
            channels = currentQuality.channels
        )
    }
    if (nerd != null) {
        return StreamFormat(
            codec = nerd.mimeType ?: nerd.container ?: "opus",
            kbps = nerd.bitrateKbps ?: if (nerd.isLossless) null else 160,
            sampleRateHz = nerd.sampleRateHz,
            bitDepth = nerd.bitDepth,
            channels = nerd.channels,
            isLossless = nerd.isLossless,
            isDolbyAtmos = nerd.isDolbyAtmos
        )
    }
    NerdStats.losslessCodecFromUri(curUri)?.let { losslessCodec ->
        return StreamFormat(
            codec = losslessCodec,
            isLossless = true,
            bitDepth = 16,
            sampleRateHz = 44100
        )
    }
    return StreamFormat(codec = "opus", isLossless = false, kbps = 160)
}

internal fun isCurrentNotificationArtwork(
    requestedId: String?,
    currentId: String?,
    requestedPlayWhenReady: Boolean,
    currentPlayWhenReady: Boolean,
): Boolean = requestedId != null && requestedId == currentId && requestedPlayWhenReady == currentPlayWhenReady

/**
 * Executes [block] and converts OS background foreground-start denials matched by [shouldSuppress]
 * into [fallback] after invoking [onSuppressed]; unrelated throwables propagate unchanged.
 */
internal inline fun <T> runWithForegroundGuard(
    shouldSuppress: (Throwable) -> Boolean,
    onSuppressed: (Throwable) -> Unit,
    fallback: () -> T,
    block: () -> T
): T {
    return try {
        block()
    } catch (t: Throwable) {
        if (shouldSuppress(t)) {
            onSuppressed(t)
            fallback()
        } else {
            throw t
        }
    }
}

internal fun shouldAttachDspSession(
    bitPerfectMode: Boolean,
    sessionId: Int,
    playbackState: Int,
    mediaItemCount: Int,
    forcePreparingSession: Boolean = false,
): Boolean {
    if (bitPerfectMode || sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId <= 0) return false
    if (mediaItemCount <= 0) return false
    return playbackState == Player.STATE_BUFFERING ||
        playbackState == Player.STATE_READY ||
        forcePreparingSession
}
