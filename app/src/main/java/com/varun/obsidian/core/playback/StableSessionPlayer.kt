package com.varun.obsidian.core.playback

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.ForwardingTimeline
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Single unchanging [Player] identity exposed to [androidx.media3.session.MediaSession]
 * for the entire lifetime of [ObsidianPlaybackService].
 *
 * Dual-player crossfade handoffs, lossless hot-swaps, and output-precision rebuilds
 * call [switchTo] instead of reassigning `mediaSession.player`, so Bluetooth, widgets,
 * Android Auto, and UI controllers never hold a stale reference to a demoted deck.
 */
@OptIn(UnstableApi::class)
class StableSessionPlayer(
    initial: Player,
    looper: Looper = Looper.getMainLooper(),
) : SimpleBasePlayer(looper) {

    @Volatile
    private var delegate: Player = initial

    @Volatile
    private var released = false

    private var playWhenReadyReason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
    private var pendingDiscontinuity: Pair<Int, Long>? = null
    private var seekingSelf = false

    /** The live underlying [Player] (e.g. `playerA` or `playerB`) receiving delegated calls. */
    val current: Player get() = delegate

    private val relay = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            playWhenReadyReason = reason
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (!seekingSelf && oldPosition.mediaItemIndex == newPosition.mediaItemIndex) {
                pendingDiscontinuity = reason to newPosition.positionMs
            }
        }

        override fun onEvents(player: Player, events: Player.Events) {
            invalidateState()
        }
    }

    init {
        delegate.addListener(relay)
    }

    /** Atomically switches controller delegation to [next] while keeping the session identity fixed. */
    fun switchTo(next: Player) {
        if (released || next === delegate) return
        delegate.removeListener(relay)
        delegate = next
        next.addListener(relay)
        invalidateState()
    }

    override fun getState(): State {
        if (released) return State.Builder().build()
        val p = delegate
        val timeline = p.currentTimeline
        // SimpleBasePlayer forbids a non-IDLE, non-ENDED state over an empty timeline.
        val playbackState = p.playbackState.let { state ->
            if (timeline.isEmpty && state != Player.STATE_IDLE && state != Player.STATE_ENDED) {
                Player.STATE_IDLE
            } else {
                state
            }
        }
        return State.Builder()
            .setAvailableCommands(p.availableCommands)
            .setPlayWhenReady(p.playWhenReady, playWhenReadyReason)
            .setPlaybackState(playbackState)
            .setPlaybackSuppressionReason(p.playbackSuppressionReason)
            .setPlayerError(p.playerError)
            .setRepeatMode(p.repeatMode)
            .setShuffleModeEnabled(p.shuffleModeEnabled)
            .setIsLoading(p.isLoading)
            .setSeekBackIncrementMs(p.seekBackIncrement)
            .setSeekForwardIncrementMs(p.seekForwardIncrement)
            .setMaxSeekToPreviousPositionMs(p.maxSeekToPreviousPosition)
            .setPlaybackParameters(p.playbackParameters)
            .setTrackSelectionParameters(p.trackSelectionParameters)
            .setAudioAttributes(p.audioAttributes)
            .setAudioSessionId(p.audioSessionId)
            .setVolume(p.volume)
            .setDeviceInfo(p.deviceInfo)
            .setDeviceVolume(p.deviceVolume)
            .setIsDeviceMuted(p.isDeviceMuted)
            .setPlaylist(
                if (timeline.isEmpty) timeline else QueueOrderTimeline(timeline, p.currentMediaItemIndex),
                p.currentTracks,
                p.mediaMetadata,
            )
            .setPlaylistMetadata(p.playlistMetadata)
            .setCurrentMediaItemIndex(
                if (timeline.isEmpty) C.INDEX_UNSET
                else p.currentMediaItemIndex.coerceIn(0, timeline.windowCount - 1)
            )
            .setContentPositionMs { if (released) 0L else delegate.currentPosition }
            .setContentBufferedPositionMs { if (released) 0L else delegate.bufferedPosition }
            .setTotalBufferedDurationMs { if (released) 0L else delegate.totalBufferedDuration }
            .apply {
                pendingDiscontinuity?.let { (reason, positionMs) ->
                    setPositionDiscontinuity(reason, positionMs)
                }
                pendingDiscontinuity = null
            }
            .build()
    }

    private fun done(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) delegate.play() else delegate.pause()
        return done()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        delegate.prepare()
        return done()
    }

    override fun handleStop(): ListenableFuture<*> {
        delegate.stop()
        return done()
    }

    override fun handleRelease(): ListenableFuture<*> {
        if (!released) {
            released = true
            delegate.removeListener(relay)
            invalidateState()
        }
        return done()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        delegate.repeatMode = repeatMode
        return done()
    }

    override fun handleSetShuffleModeEnabled(enabled: Boolean): ListenableFuture<*> {
        delegate.shuffleModeEnabled = enabled
        return done()
    }

    override fun handleSetPlaybackParameters(parameters: PlaybackParameters): ListenableFuture<*> {
        delegate.playbackParameters = parameters
        return done()
    }

    override fun handleSetTrackSelectionParameters(parameters: TrackSelectionParameters): ListenableFuture<*> {
        delegate.trackSelectionParameters = parameters
        return done()
    }

    override fun handleSetPlaylistMetadata(metadata: MediaMetadata): ListenableFuture<*> {
        delegate.playlistMetadata = metadata
        return done()
    }

    @Deprecated("Deprecated in SimpleBasePlayer")
    override fun handleSetVolume(volume: Float): ListenableFuture<*> {
        delegate.volume = volume
        return done()
    }

    override fun handleSetVolume(volume: Float, flags: Int): ListenableFuture<*> {
        delegate.volume = volume
        return done()
    }

    override fun handleSetDeviceVolume(volume: Int, flags: Int): ListenableFuture<*> {
        delegate.setDeviceVolume(volume, flags)
        return done()
    }

    override fun handleIncreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        delegate.increaseDeviceVolume(flags)
        return done()
    }

    override fun handleDecreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        delegate.decreaseDeviceVolume(flags)
        return done()
    }

    override fun handleSetDeviceMuted(muted: Boolean, flags: Int): ListenableFuture<*> {
        delegate.setDeviceMuted(muted, flags)
        return done()
    }

    override fun handleSetAudioAttributes(
        audioAttributes: AudioAttributes,
        handleAudioFocus: Boolean,
    ): ListenableFuture<*> {
        delegate.setAudioAttributes(audioAttributes, handleAudioFocus)
        return done()
    }

    override fun handleSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> {
        // SimpleBasePlayer passes C.INDEX_UNSET when resetPosition = true.
        if (startIndex == C.INDEX_UNSET) {
            delegate.setMediaItems(mediaItems, /* resetPosition = */ true)
        } else {
            delegate.setMediaItems(mediaItems, startIndex, startPositionMs)
        }
        return done()
    }

    override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>): ListenableFuture<*> {
        delegate.addMediaItems(index, mediaItems)
        return done()
    }

    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> {
        delegate.moveMediaItems(fromIndex, toIndex, newIndex)
        return done()
    }

    override fun handleReplaceMediaItems(
        fromIndex: Int,
        toIndex: Int,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<*> {
        delegate.replaceMediaItems(fromIndex, toIndex, mediaItems)
        return done()
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        delegate.removeMediaItems(fromIndex, toIndex)
        return done()
    }

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int,
    ): ListenableFuture<*> {
        val d = delegate
        seekingSelf = true
        try {
            when (seekCommand) {
                Player.COMMAND_SEEK_TO_NEXT -> d.seekToNext()
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> d.seekToNextMediaItem()
                Player.COMMAND_SEEK_TO_PREVIOUS -> d.seekToPrevious()
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> d.seekToPreviousMediaItem()
                Player.COMMAND_SEEK_BACK -> d.seekBack()
                Player.COMMAND_SEEK_FORWARD -> d.seekForward()
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM -> d.seekTo(positionMs)
                Player.COMMAND_SEEK_TO_DEFAULT_POSITION ->
                    if (mediaItemIndex == C.INDEX_UNSET || mediaItemIndex == d.currentMediaItemIndex) {
                        d.seekToDefaultPosition()
                    } else {
                        d.seekToDefaultPosition(mediaItemIndex)
                    }
                else ->
                    if (mediaItemIndex == C.INDEX_UNSET) d.seekTo(positionMs)
                    else d.seekTo(mediaItemIndex, positionMs)
            }
        } finally {
            seekingSelf = false
        }
        return done()
    }
}

/**
 * Forwarding timeline that always traverses windows in materialized queue order
 * and presents upcoming items as stable placeholders so Android Auto does not
 * repeatedly redraw and scroll the queue back to the top as future items prepare.
 */
@OptIn(UnstableApi::class)
internal class QueueOrderTimeline(
    timeline: Timeline,
    private val current: Int = C.INDEX_UNSET,
) : ForwardingTimeline(timeline) {

    private fun isHiddenUpcoming(windowIndex: Int, placeholder: Boolean): Boolean =
        current != C.INDEX_UNSET && (placeholder || windowIndex > current)

    override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window {
        timeline.getWindow(windowIndex, window, defaultPositionProjectionUs)
        if (isHiddenUpcoming(windowIndex, window.isPlaceholder)) {
            window.durationUs = C.TIME_UNSET
            window.defaultPositionUs = 0L
            window.positionInFirstPeriodUs = 0L
            window.isSeekable = false
            window.isDynamic = true
            window.isPlaceholder = true
        }
        return window
    }

    override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period {
        timeline.getPeriod(periodIndex, period, setIds)
        if (isHiddenUpcoming(period.windowIndex, period.isPlaceholder)) {
            period.id = null
            period.durationUs = C.TIME_UNSET
            period.positionInWindowUs = 0L
            period.isPlaceholder = true
        }
        return period
    }

    override fun getNextWindowIndex(windowIndex: Int, repeatMode: Int, shuffleModeEnabled: Boolean): Int =
        timeline.getNextWindowIndex(windowIndex, repeatMode, /* shuffleModeEnabled = */ false)

    override fun getPreviousWindowIndex(windowIndex: Int, repeatMode: Int, shuffleModeEnabled: Boolean): Int =
        timeline.getPreviousWindowIndex(windowIndex, repeatMode, /* shuffleModeEnabled = */ false)

    override fun getFirstWindowIndex(shuffleModeEnabled: Boolean): Int =
        timeline.getFirstWindowIndex(/* shuffleModeEnabled = */ false)

    override fun getLastWindowIndex(shuffleModeEnabled: Boolean): Int =
        timeline.getLastWindowIndex(/* shuffleModeEnabled = */ false)
}
