package com.varun.obsidian.features.discovery

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import com.varun.obsidian.core.audio.Spatial8dReverbConfig
import com.varun.obsidian.core.audio.Spatial8dReverbProcessor
import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.core.playback.AutomixPlanner
import com.varun.obsidian.core.utils.ObsidianLog
import com.varun.obsidian.features.home.domain.model.HomeTrack

import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.varun.obsidian.core.network.NetworkModule
import com.varun.obsidian.core.playback.ChunkedDataSource
import com.varun.obsidian.core.playback.StreamContainer
import com.varun.obsidian.core.playback.httpResponseCodeOf
import com.varun.obsidian.core.playback.isNonRetryableHttpStatus
import com.varun.obsidian.core.sources.SourceStream
import com.varun.obsidian.core.sources.StreamHealthProber
import com.varun.obsidian.core.sources.YouTubeInnertubeResolver
import kotlinx.coroutines.*

internal data class DiscoveryClip(
    val source: SourceStream,
    val range: LongRange?,
    val evidence: DiscoveryEvidence,
    val durationMs: Long = 0L,
    val bestPartRange: LongRange? = null,
    val bestPartSource: BestPartStart.Source = BestPartStart.Source.FALLBACK,
    val isCustomRange: Boolean = false,
)

internal const val DISCOVER_SAMPLE_MS = 30_000L
internal const val DISCOVER_STRONG_LISTEN_MS = DISCOVER_SAMPLE_MS * 4 / 5
internal const val DISCOVER_PRELOAD_MS = 3_000L
internal const val DISCOVER_FADE_START_MS = DISCOVER_SAMPLE_MS - AutomixPlanner.MIN_FADE_MS

internal fun discoveryGain(positionMs: Long, clipDurationMs: Long = DISCOVER_SAMPLE_MS): Float {
    val fadeMs = discoveryFadeDurationMs(clipDurationMs)
    val fadeStartMs = discoveryFadeStartMs(clipDurationMs)
    return when {
        positionMs <= fadeStartMs -> 1f
        positionMs >= clipDurationMs || fadeMs <= 0L -> 0f
        else -> AutomixPlanner.mixFall((positionMs - fadeStartMs).toFloat() / fadeMs.toFloat())
    }
}

/** Fallback for instrumentals and recordings without reliable timing. */
internal fun selectDiscoverySample(durationMs: Long, clipDurationMs: Long = DISCOVER_SAMPLE_MS): LongRange? {
    if (durationMs < clipDurationMs || clipDurationMs <= 0L) return null
    val margin = if (durationMs >= clipDurationMs + 2_000L) 1_000L else 0L
    val proposed = if (durationMs >= BestPart.MIN_SONG_MS) BestPart.fallbackMs(durationMs)
        else durationMs * 3L / 10L
    val start = proposed.coerceIn(margin, durationMs - clipDurationMs - margin)
    return start..(start + clipDurationMs)
}

internal fun canReadDiscoveryAudio(scheme: String?, authority: String?): Boolean =
    (scheme == "file" && authority.isNullOrBlank()) ||
        (scheme == "content" && authority in setOf("media", "com.android.externalstorage.documents", "com.android.providers.media.documents"))

internal fun localDiscoveryDuration(context: Context, uri: Uri): Long? {
    if (!canReadDiscoveryAudio(uri.scheme, uri.authority)) return null
    return runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        } finally {
            retriever.release()
        }
    }.getOrNull()
}

internal fun discoveryBufferLimitMs(standby: Boolean) =
    if (standby) DISCOVER_PRELOAD_MS else 12_000L

internal fun discoveryCanPreload(bufferedMs: Long, remainingMs: Long, low: Boolean): Boolean =
    bufferedMs >= minOf(if (low) 7_000L else 3_500L, remainingMs.coerceAtLeast(1))

internal fun discoveryLowBandwidth(estimateBps: Long, stallMs: Long, wasLow: Boolean): Boolean =
    stallMs >= 3_000L || estimateBps in 1L..(if (wasLow) 600_000L else 320_000L)

// Media3 calls these on the playback thread. Only the standby player is limited to
// three seconds. A decoder may finish a packet or segment after crossing the target.
@OptIn(UnstableApi::class)
private class ReelLoadControl : DefaultLoadControl() {
    @Volatile var standby = false

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean =
        parameters.bufferedDurationUs < discoveryBufferLimitMs(standby) * 1_000 &&
            super.shouldContinueLoading(parameters)

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean =
        parameters.bufferedDurationUs >= (if (parameters.rebuffering) 1_250_000L else 450_000L) ||
            super.shouldStartPlayback(parameters)
}

internal data class DiscoveryTransport(
    val available: Boolean,
    val playing: Boolean,
    val buffering: Boolean,
    val failed: Boolean,
    val lowBandwidth: Boolean,
    val position: LongState,
    val clipDurationMs: Long = DISCOVER_SAMPLE_MS,
    val fullDurationMs: Long = 0L,
    val activeRange: LongRange? = null,
    val bestPartRange: LongRange? = null,
    val bestPartSource: BestPartStart.Source = BestPartStart.Source.FALLBACK,
    val heatmap: Heatmap? = null,
    val isCustomRange: Boolean = false,
    val lyrics: List<LyricLine> = emptyList(),
    val audioSource: SourceStream? = null,
    val toggle: () -> Unit,
    val block: () -> Unit,
    val replay: () -> Unit = {},
    val previewWindow: (startMs: Long, persist: Boolean) -> Unit = { _, _ -> },
    val applyDuration: (seconds: Int) -> Unit = {},
    val resetTimeline: () -> Unit = {},
    val setAudioEffectOverride: (Spatial8dReverbConfig?) -> Unit = {},
)

@OptIn(UnstableApi::class)
private class DiscoveryPlayers(
    val context: Context, val viewModel: DiscoveryViewModel, val scope: CoroutineScope,
) {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val meter = DefaultBandwidthMeter.getSingletonInstance(context)
    private var slowUntil = 0L
    private var stallCount = 0
    private var lastStallAt = 0L
    var low by mutableStateOf(discoveryLowBandwidth(meter.bitrateEstimate, 0, false))
        private set
    private var enabled by mutableStateOf(false)
    private var paused = false
    @Volatile private var audioEffectOverride: Spatial8dReverbConfig? = null
    private var current by mutableStateOf(Slot())
    private var upcoming: Slot? = null

    init {
        scope.launch {
            viewModel.audioEffectConfigFlow.collect {
                applyEffectiveAudioEffect()
            }
        }
    }

    private fun effectiveAudioEffectConfig(): Spatial8dReverbConfig =
        audioEffectOverride ?: viewModel.currentAudioEffectConfig()

    private fun applyEffectiveAudioEffect() {
        val cfg = effectiveAudioEffectConfig()
        current.spatial8dReverb.applyConfig(cfg)
        upcoming?.spatial8dReverb?.applyConfig(cfg)
    }

    private inner class Slot {
        val control = ReelLoadControl()
        val spatial8dReverb = Spatial8dReverbProcessor().apply {
            applyConfig(effectiveAudioEffectConfig())
        }
        val player = ExoPlayer.Builder(
            context,
            object : DefaultRenderersFactory(context) {
                override fun buildAudioSink(
                    ctx: Context,
                    enableFloatOutput: Boolean,
                    enableAudioTrackPlaybackParams: Boolean,
                ): AudioSink = DefaultAudioSink.Builder(ctx)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessorChain(
                        DefaultAudioSink.DefaultAudioProcessorChain(
                            arrayOf<AudioProcessor>(spatial8dReverb),
                            SilenceSkippingAudioProcessor(),
                            SonicAudioProcessor(),
                        )
                    )
                    .build()
            }
        ).setLoadControl(control).setBandwidthMeter(meter).build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            setHandleAudioBecomingNoisy(true)
            repeatMode = Player.REPEAT_MODE_OFF
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        }
        var track: HomeTrack? = null
        var prepared by mutableStateOf(false)
        var failed by mutableStateOf(false)
        var playing by mutableStateOf(false)
        var buffering by mutableStateOf(false)
        val position = mutableLongStateOf(0L)
        var job: Job? = null
        var finished = false
        var activeRange by mutableStateOf<LongRange?>(null)
        var activeClipMs by mutableLongStateOf(discoveryClipDurationMs(viewModel.clipSeconds.value))
        var fullDurationMs by mutableLongStateOf(0L)
        var bestPartRange by mutableStateOf<LongRange?>(null)
        var bestPartSource by mutableStateOf(BestPartStart.Source.FALLBACK)
        var heatmap by mutableStateOf<Heatmap?>(null)
        var isCustomRange by mutableStateOf(false)
        var cachedSource: SourceStream? = null
        var cachedFactory: DefaultMediaSourceFactory? = null
        var cachedEvidence: DiscoveryEvidence = DiscoveryEvidence()
        @Volatile var error = false
        @Volatile var rejectableError = false
        @Volatile var lastHttpRefusalCode: Int? = null
        var startedBuffering = 0L
        var reclipGeneration = 0

        init {
            player.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    playing = isPlaying
                    if (isPlaying && this@Slot === current) track?.let(viewModel::heard)
                }
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED) {
                        val range = activeRange
                        val clipLen = activeClipMs
                        if (range == null || player.currentPosition < (clipLen - 1_000L).coerceAtLeast(1_000L)) {
                            error = true
                        } else {
                            // Record completed loop, then smoothly restart with automix fade-in instead of stopping.
                            if (this@Slot === current) track?.let { viewModel.listened(it, clipLen, range, clipLen) }
                            finished = false
                            position.longValue = 0L
                            player.volume = discoveryFadeEnvelopeGain(0L, clipLen)
                            player.seekTo(0L)
                            if (enabled && !paused && this@Slot === current && audio.mode == AudioManager.MODE_NORMAL) {
                                player.play()
                            } else {
                                player.pause()
                            }
                        }
                    }
                    if (state == Player.STATE_BUFFERING) startedBuffering = SystemClock.elapsedRealtime()
                    buffering = state == Player.STATE_BUFFERING || (!prepared && !failed && track != null)
                }
                override fun onPlayWhenReadyChanged(ready: Boolean, reason: Int) {
                    if (this@Slot === current && !ready &&
                        (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS ||
                            reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)) paused = true
                }
                override fun onPlayerError(e: PlaybackException) {
                    ObsidianLog.w("DiscoverPreview", e.errorCodeName)
                    error = true
                    val httpCode = httpResponseCodeOf(e)
                    if (DiscoveryStreamEngine.shouldAbortImmediately(httpCode)) {
                        lastHttpRefusalCode = httpCode
                    }
                    val isDecoderOrContainer = e.errorCode in setOf(
                        PlaybackException.ERROR_CODE_DECODING_FAILED,
                        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                    )
                    // Never blacklist healthy URLs on transient VPN/IO drops or timeouts.
                    rejectableError = isNonRetryableHttpStatus(httpCode) || isDecoderOrContainer
                }
            })
        }

        fun clear() {
            job?.cancel()
            job = null
            track = null
            activeRange = null
            activeClipMs = discoveryClipDurationMs(viewModel.clipSeconds.value)
            fullDurationMs = 0L
            bestPartRange = null
            bestPartSource = BestPartStart.Source.FALLBACK
            heatmap = null
            isCustomRange = false
            cachedSource = null
            cachedFactory = null
            cachedEvidence = DiscoveryEvidence()
            finished = false
            reclipGeneration++
            player.volume = 1f
            player.pause()
            player.stop()
            player.clearMediaItems()
            prepared = false
            failed = false
            buffering = false
            playing = false
            position.longValue = 0L
        }

        fun applyClip(newRange: LongRange, newClipMs: Long, custom: Boolean, autoResume: Boolean = true): Boolean {
            val song = track ?: return false
            val source = cachedSource ?: return false
            val factory = cachedFactory ?: return false
            val dur = fullDurationMs
            val target = if (dur > 0L) clampTimelineRange(newRange.first, dur, newClipMs) ?: return false else newRange
            reclipGeneration++
            activeRange = target
            activeClipMs = (target.last - target.first).coerceAtLeast(1_000L)
            isCustomRange = custom
            finished = false
            error = false
            position.longValue = 0L
            player.volume = discoveryFadeEnvelopeGain(0L, activeClipMs)
            val item = MediaItem.Builder().setMediaId(song.videoId).setUri(source.url)
                .setMimeType(StreamContainer.manifestMimeOf(source.url))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(target.first)
                        .setEndPositionMs(target.last)
                        .build()
                ).build()
            player.setMediaSource(factory.createMediaSource(item), 0L)
            startedBuffering = SystemClock.elapsedRealtime()
            player.prepare()
            prepared = true
            buffering = true
            if (autoResume) {
                paused = false
            }
            if (this@Slot === current) {
                viewModel.listened(song, 0L, target, activeClipMs)
                sync()
            }
            return true
        }

        fun load(song: HomeTrack, standby: Boolean) {
            clear()
            control.standby = standby
            track = song
            buffering = true
            val desiredClipMs = discoveryClipDurationMs(viewModel.clipSeconds.value)
            activeClipMs = desiredClipMs
            fullDurationMs = (song.durationSeconds.coerceAtLeast(0)) * 1_000L
            job = scope.launch {
                if (!standby) delay(65)
                val checkpoint = if (standby) null else viewModel.checkpointFor(song)
                val matchingCheckpoint = checkpoint?.takeIf { it.clipDurationMs == desiredClipMs }
                var resumeMs = matchingCheckpoint?.offsetFor(song.videoId) ?: 0L
                finished = matchingCheckpoint?.offsetMs == desiredClipMs
                position.longValue = if (finished) desiredClipMs else resumeMs
                val customStart = viewModel.customStartFor(song.videoId)
                var chosenRange: LongRange? = matchingCheckpoint?.range
                val hadHttpRefusal = java.util.concurrent.atomic.AtomicBoolean(false)
                repeat(DiscoveryStreamEngine.MAX_ATTEMPTS) { attempt ->
                    val refusedPreviously = hadHttpRefusal.get()
                    val light = low || (attempt > 0 && !refusedPreviously)
                    val maxKbps = DiscoveryStreamEngine.previewCapForAttempt(attempt, light, refusedPreviously)
                    val clip = viewModel.resolveClip(song, attempt, light, control.standby, chosenRange, maxKbps)
                    if (clip == null) {
                        if (control.standby) return@launch fail()
                        delay(160)
                        return@repeat
                    }
                    val source = clip.source
                    error = false
                    rejectableError = false
                    lastHttpRefusalCode = null
                    try {
                        val factory = DiscoveryStreamEngine.createMediaSourceFactory(
                            context = context,
                            source = source,
                            onHttpRefused = { refusedUrl, statusCode ->
                                hadHttpRefusal.set(true)
                                lastHttpRefusalCode = statusCode
                                viewModel.onStreamRefused(song, refusedUrl, statusCode)
                            },
                        )
                        cachedSource = source
                        cachedFactory = factory
                        cachedEvidence = clip.evidence
                        heatmap = clip.evidence.heat
                        val item = MediaItem.Builder().setMediaId(song.videoId).setUri(source.url)
                            .setMimeType(StreamContainer.manifestMimeOf(source.url))
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                            .setMaxAudioBitrate(if (maxKbps == null) Int.MAX_VALUE else if (light) 96_000 else 160_000).build()
                        val fallbackKnownDur = song.durationSeconds.takeIf { it > 0 }?.times(1_000L) ?: 0L
                        val resolvedDur = when {
                            clip.durationMs > 0L -> clip.durationMs
                            fallbackKnownDur > 0L -> fallbackKnownDur
                            else -> {
                                player.setMediaSource(factory.createMediaSource(item.build()))
                                player.prepare()
                                withTimeoutOrNull(8_000L) {
                                    while (player.duration <= 0 && !error) delay(60)
                                    player.duration
                                } ?: 0L
                            }
                        }
                        if (resolvedDur > 0L) {
                            fullDurationMs = resolvedDur
                        }
                        val bestPart = if (fullDurationMs > 0L) {
                            clip.evidence.pick(fullDurationMs)
                        } else BestPartStart(0L, clip.bestPartSource)
                        val resolvedBestRange = clip.bestPartRange ?: if (fullDurationMs > 0L) {
                            clip.evidence.range(fullDurationMs, desiredClipMs)
                        } else null
                        bestPartSource = bestPart.source
                        bestPartRange = resolvedBestRange
                        val range = when {
                            clip.range != null -> clip.range
                            customStart != null && fullDurationMs > 0L ->
                                clampTimelineRange(customStart, fullDurationMs, desiredClipMs)
                            resolvedBestRange != null -> resolvedBestRange
                            fullDurationMs > 0L -> clip.evidence.range(fullDurationMs, desiredClipMs)
                            else -> null
                        }
                        if (range != null && !error) {
                            val clipLen = (range.last - range.first).coerceAtLeast(1_000L)
                            activeClipMs = clipLen
                            isCustomRange = customStart != null || clip.isCustomRange
                            if (chosenRange != null && range != chosenRange) resumeMs = 0L
                            resumeMs = resumeMs.coerceIn(0L, clipLen)
                            chosenRange = range
                            activeRange = range
                            player.volume = discoveryFadeEnvelopeGain(resumeMs, clipLen)
                            item.setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(range.first).setEndPositionMs(range.last).build())
                            player.setMediaSource(factory.createMediaSource(item.build()), resumeMs)
                            startedBuffering = SystemClock.elapsedRealtime()
                            player.prepare()
                            prepared = true
                            if (this@Slot === current) sync()
                            while (!error) {
                                val currentClipLen = activeClipMs
                                val currentRange = activeRange ?: range
                                val currentFadeStart = discoveryFadeStartMs(currentClipLen)
                                val now = SystemClock.elapsedRealtime()
                                if (player.playbackState == Player.STATE_BUFFERING) {
                                    val stall = now - startedBuffering
                                    if (stall > 16_000L) break
                                    if (!light && stall >= 3_000L && !control.standby &&
                                        source.url.startsWith("http") && (source.format.kbps ?: 160) > 96) {
                                        if (now - lastStallAt <= 15_000L) stallCount++ else stallCount = 1
                                        lastStallAt = now
                                        if (stallCount >= 2) {
                                            slowUntil = now + 18_000L
                                            low = true
                                            stallCount = 0
                                        }
                                        resumeMs = position.longValue
                                        break
                                    }
                                }
                                if (!control.standby && playing) {
                                    val pos = player.currentPosition.coerceIn(0L, currentClipLen)
                                    position.longValue = pos
                                    val targetGain = discoveryFadeEnvelopeGain(pos, currentClipLen)
                                    if (pos <= DISCOVER_FADE_IN_MS + 60L || pos >= currentFadeStart) {
                                        player.volume = targetGain
                                    } else if (player.volume < 0.99f) {
                                        player.volume = 1f
                                    }
                                    viewModel.listened(song, pos, currentRange, currentClipLen)
                                }
                                delay(when {
                                    control.standby || !playing -> 200L
                                    position.longValue <= DISCOVER_FADE_IN_MS + 100L || position.longValue >= currentFadeStart - 100L -> 24L
                                    else -> 100L
                                })
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ObsidianLog.w("DiscoverPreview", e.javaClass.simpleName)
                        error = true
                    }
                    player.pause()
                    player.stop()
                    prepared = false
                    if (control.standby) return@launch fail()
                    // Only blacklist confirmed HTTP refusals or decoder/container errors — never transient VPN/IO drops.
                    if (error && rejectableError) {
                        val refusal = lastHttpRefusalCode
                        if (refusal != null) {
                            hadHttpRefusal.set(true)
                            viewModel.onStreamRefused(song, source.url, refusal)
                        } else {
                            viewModel.rejectSource(song, source)
                        }
                    }
                    resumeMs = position.longValue
                    delay(if (lastHttpRefusalCode != null) 40 else 100)
                }
                fail()
            }
        }

        fun fail() {
            failed = true
            buffering = false
            prepared = false
        }

        fun release() {
            job?.cancel()
            player.release()
        }
    }

    fun select(song: HomeTrack?) {
        if (song == null) {
            current.clear()
            upcoming?.clear()
            return
        }
        if (current.track?.videoId == song.videoId) return
        paused = false
        val next = upcoming
        val desiredClipMs = discoveryClipDurationMs(viewModel.clipSeconds.value)
        if (next != null && next.track?.videoId == song.videoId && !next.failed && next.activeClipMs == desiredClipMs) {
            current.clear()
            upcoming = current
            current = next
            next.control.standby = false
            sync()
        } else {
            next?.clear()
            current.load(song, false)
        }
    }

    fun setPlaybackAllowed(value: Boolean) {
        enabled = value
        sync()
    }

    private fun sync() {
        if (enabled && !paused && !current.finished && current.prepared && audio.mode == AudioManager.MODE_NORMAL)
            current.player.play() else current.player.pause()
    }

    fun updateNext(next: HomeTrack?) {
        val now = SystemClock.elapsedRealtime()
        low = now < slowUntil || discoveryLowBandwidth(meter.bitrateEstimate, 0, low)
        val standby = upcoming
        if (standby?.track != null && standby.track?.videoId != next?.videoId) standby.clear()
        if (current.buffering && standby?.track != null) {
            standby.control.standby = true
            standby.player.pause()
            return
        }
        if (!enabled || !current.playing || next == null || current.track?.videoId == next.videoId ||
            standby?.track?.videoId == next.videoId) return
        if (!discoveryCanPreload(current.player.totalBufferedDuration,
                current.activeClipMs - current.position.longValue, low)) return
        val slot = standby ?: Slot().also { upcoming = it }
        slot.load(next, true)
    }

    fun transport() = DiscoveryTransport(
        available = enabled && (current.prepared || current.failed),
        playing = current.playing, buffering = current.buffering, failed = current.failed,
        lowBandwidth = low, position = current.position,
        clipDurationMs = current.activeClipMs,
        fullDurationMs = current.fullDurationMs,
        activeRange = current.activeRange,
        bestPartRange = current.bestPartRange,
        bestPartSource = current.bestPartSource,
        heatmap = current.heatmap,
        isCustomRange = current.isCustomRange,
        lyrics = current.cachedEvidence.lines,
        audioSource = current.cachedSource,
        toggle = {
            if (current.failed) {
                paused = false
                current.track?.let { current.load(it, false) }
            } else if (current.finished) {
                current.finished = false
                paused = false
                current.player.volume = discoveryFadeEnvelopeGain(0L, current.activeClipMs)
                current.position.longValue = 0L
                current.player.seekTo(0L)
                sync()
            } else {
                paused = current.player.playWhenReady
                sync()
            }
        },
        block = { paused = true; sync() },
        replay = {
            paused = false
            if (current.failed) {
                current.track?.let { current.load(it, false) }
            } else if (current.prepared) {
                current.finished = false
                current.position.longValue = 0L
                current.player.volume = discoveryFadeEnvelopeGain(0L, current.activeClipMs)
                current.player.seekTo(0L)
                sync()
            }
        },
        previewWindow = { startMs, persist ->
            val song = current.track ?: return@DiscoveryTransport
            val clipMs = discoveryClipDurationMs(viewModel.clipSeconds.value)
            val dur = current.fullDurationMs
            val target = clampTimelineRange(startMs, dur, clipMs) ?: return@DiscoveryTransport
            if (current.applyClip(target, clipMs, custom = true, autoResume = true) && persist) {
                viewModel.setCustomStart(song.videoId, target.first)
            }
        },
        applyDuration = { seconds ->
            val song = current.track
            val normalized = normalizeDiscoveryClipSeconds(seconds)
            val clipMs = discoveryClipDurationMs(normalized)
            if (normalized == viewModel.clipSeconds.value) return@DiscoveryTransport
            viewModel.setClipSeconds(normalized)
            if (song != null) {
                if (!current.prepared) {
                    current.load(song, false)
                    return@DiscoveryTransport
                }
                val dur = current.fullDurationMs
                val updatedBest = if (dur > 0L) current.cachedEvidence.range(dur, clipMs) else null
                current.bestPartRange = updatedBest
                val targetRange = when {
                    dur <= 0L -> null
                    current.isCustomRange -> {
                        val anchor = current.activeRange?.first ?: viewModel.customStartFor(song.videoId) ?: 0L
                        clampTimelineRange(anchor, dur, clipMs)
                    }
                    updatedBest != null -> updatedBest
                    else -> selectDiscoverySample(dur, clipMs)
                }
                if (targetRange != null) {
                    if (current.isCustomRange) {
                        viewModel.setCustomStart(song.videoId, targetRange.first)
                    }
                    if (!current.applyClip(targetRange, clipMs, custom = current.isCustomRange, autoResume = true)) {
                        current.load(song, false)
                    }
                } else {
                    current.activeClipMs = clipMs
                }
            }
        },
        resetTimeline = {
            val song = current.track ?: return@DiscoveryTransport
            val clipMs = discoveryClipDurationMs(viewModel.clipSeconds.value)
            viewModel.clearCustomStart(song.videoId)
            val dur = current.fullDurationMs
            if (dur > 0L) {
                val applyBest: (DiscoveryEvidence) -> Unit = { evidence ->
                    current.cachedEvidence = evidence
                    current.heatmap = evidence.heat
                    val part = evidence.pick(dur)
                    val best = evidence.range(dur, clipMs) ?: selectDiscoverySample(dur, clipMs)
                    current.bestPartSource = part.source
                    current.bestPartRange = best
                    if (best != null && current.track?.videoId == song.videoId) {
                        if (!current.applyClip(best, clipMs, custom = false, autoResume = true)) {
                            current.load(song, false)
                        }
                    }
                }
                if (current.cachedEvidence.heat != null || current.cachedEvidence.lines.isNotEmpty()) {
                    applyBest(current.cachedEvidence)
                } else {
                    applyBest(current.cachedEvidence)
                    val slot = current
                    val revision = slot.reclipGeneration
                    scope.launch {
                        val refreshed = viewModel.resolveBestPartEvidence(song)
                        // A subsequent drag, duration change, reset or page switch supersedes this lookup.
                        if (current === slot && slot.reclipGeneration == revision &&
                            !slot.isCustomRange && slot.activeClipMs == clipMs &&
                            refreshed.pick(dur).source != BestPartStart.Source.FALLBACK
                        ) applyBest(refreshed)
                    }
                }
            }
        },
        setAudioEffectOverride = { overrideCfg ->
            audioEffectOverride = overrideCfg
            applyEffectiveAudioEffect()
        },
    )

    fun release() {
        current.release()
        upcoming?.release()
    }
}

@Composable
@OptIn(UnstableApi::class)
internal fun rememberDiscoveryTransport(
    track: HomeTrack?, next: HomeTrack?, scrolling: Boolean, dialogActive: Boolean, viewModel: DiscoveryViewModel,
): DiscoveryTransport {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val stage by lifecycle.currentStateFlow.collectAsState()
    val normalPlayback by viewModel.normalPlayback.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val players = remember(context, lifecycle, viewModel) { DiscoveryPlayers(context, viewModel, scope) }
    val foreground = stage.isAtLeast(Lifecycle.State.RESUMED)
    val active = foreground && !dialogActive && !scrolling && !normalPlayback.isPlaying
    DisposableEffect(players) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) players.setPlaybackAllowed(false)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            players.release()
        }
    }
    LaunchedEffect(players, foreground, active, track?.videoId, next?.videoId) {
        if (!active) players.setPlaybackAllowed(false)
        // Never wipe the loaded track/range/lyrics just because the app paused to Instagram Story!
        if (track != null) players.select(track)
        if (active) players.setPlaybackAllowed(true)
        while (active && isActive) {
            players.updateNext(next)
            delay(250)
        }
    }
    return players.transport()
}
