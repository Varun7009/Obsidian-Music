package com.varun.obsidian.core.music.lyrics

import com.varun.obsidian.core.playback.PlaybackController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * THE single authoritative playback clock for every lyrics surface in the app.
 *
 * There must be exactly ONE position authority: Media3/ExoPlayer. This class anchors on every
 * position emission from [PlaybackController] (which mirrors the player, including seek
 * discontinuities) and extrapolates forward using elapsed REAL time scaled by the player's
 * actual playback speed. All timing logic lives in [AnchorClock]; this singleton provides the
 * app-wide instance every lyrics surface falls back to.
 *
 * Semantics (deterministic under every playback discontinuity):
 *  - New anchor on every emission → seek corrects lyric position IMMEDIATELY.
 *  - `speed` from [PlaybackController.PlaybackState.playbackSpeed] → no drift at 1.5×/0.5×.
 *  - Paused → extrapolation is suppressed, [positionAt] returns the frozen anchor.
 *  - Buffered/stalled (playing=false while playWhenReady) → frozen as well; resumes from the
 *    actual player position when playback resumes.
 *  - Before the first anchor arrives, [positionAt] returns 0 — never a stale track's position.
 */
@Singleton
class PlaybackClock @Inject constructor(
    playbackController: PlaybackController
) {

    private val clock = AnchorClock()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        // Position emissions (~100ms cadence + every discontinuity/seek/pause/track-change).
        scope.launch {
            playbackController.currentPosition.collect { pos ->
                val state = playbackController.playbackState.value
                clock.reAnchor(pos, state.playbackSpeed, state.isPlaying)
            }
        }
        // Pause/resume and speed changes also re-anchor (state flips may not be distinguishable
        // from a new position value).
        scope.launch {
            playbackController.playbackState.collect { state ->
                val pos = playbackController.currentPosition.value.coerceAtLeast(0L)
                clock.reAnchor(pos, state.playbackSpeed, state.isPlaying)
            }
        }
    }

    /** Authoritative lyric position for wall-clock instant [nowNanos]. */
    fun positionAt(nowNanos: Long): Long = clock.positionAt(nowNanos)

    /** Current authoritative position sampled "now" — for non-frame callers. */
    fun currentPosition(): Long = clock.currentPosition()

    /** True when the player is actually advancing (used to freeze dot animations etc.). */
    val isPlaying: Boolean get() = clock.isPlaying
}
