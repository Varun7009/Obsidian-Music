package com.varun.obsidian.core.music.lyrics

/**
 * THE single authoritative playback-position algorithm for every lyrics surface.
 *
 * Exactly one timing model exists in the app: an anchor snapshot taken from the authoritative
 * Media3/ExoPlayer position flow (mirrored by [com.varun.obsidian.core.playback.PlaybackController]),
 * extrapolated forward with elapsed REAL time scaled by the player's actual playback speed.
 * No lyrics view may run its own wall-clock counter — that duplication was the root cause of
 * desync (speed mismatch, drift, seek lag, pause/resume divergence).
 *
 * Deterministic under every playback discontinuity:
 *  - Re-anchor on every position emission → seeking corrects lyric position IMMEDIATELY.
 *  - `speed` scales extrapolation → no drift at 1.5×/0.5×/0.75×.
 *  - `playing == false` (paused/buffering/stalled) → frozen at the anchor; resumes from the
 *    real player position when playback advances again.
 *  - Elapsed is clamped so process suspension/GC hiccups can't produce absurd jumps.
 *
 * Thread-safety: [anchor] is @Volatile and swapped by reference — `positionAt` is O(1),
 * allocation-free and safe to call from any thread at any frequency (including per frame).
 *
 * Ownership: there is exactly ONE app-wide instance fed from [com.varun.obsidian.core.playback.PlaybackController]
 * (see [PlaybackClock]). Lyrics surfaces that render transient crossfade slots (outgoing/incoming
 * track positions during a transition) may instantiate additional anchors fed from their slot
 * flows — the slot flows are themselves pumped from the authoritative controller flow, so every
 * anchor ultimately derives from ExoPlayer. Same algorithm everywhere, one source of truth.
 */
open class AnchorClock(private val timeSource: () -> Long = System::nanoTime) {

    /** Immutable anchor snapshot, swapped atomically on every player emission. */
    private data class Anchor(
        val positionMs: Long,
        val atNanos: Long,
        val speed: Float,
        val playing: Boolean
    )

    @Volatile
    private var anchor: Anchor = Anchor(0L, System.nanoTime(), 1.0f, false)

    /** True when the player is actually advancing (used to freeze dot animations etc.). */
    val isPlaying: Boolean get() = anchor.playing

    /** Last anchored player position (the frozen value while paused). */
    val anchoredPositionMs: Long get() = anchor.positionMs

    /**
     * Re-anchor from an authoritative player emission. Call on EVERY position update and on
     * every pause/resume/speed change/track change — the caller decides cadence; this class
     * never samples a clock of its own except to timestamp the anchor.
     */
    fun reAnchor(positionMs: Long, speed: Float, playing: Boolean) {
        anchor = Anchor(
            positionMs = positionMs.coerceAtLeast(0L),
            atNanos = timeSource(),
            speed = if (speed > 0.001f) speed else 1.0f,
            playing = playing
        )
    }

    /**
     * Authoritative lyric position for wall-clock instant [nowNanos] (pass `System.nanoTime()`
     * from the frame loop).
     */
    fun positionAt(nowNanos: Long): Long {
        val a = anchor
        if (!a.playing) return a.positionMs
        val elapsedMs = (nowNanos - a.atNanos) / 1_000_000L
        val clampedElapsed = elapsedMs.coerceIn(0L, 1_000L)
        return a.positionMs + (clampedElapsed * a.speed).toLong()
    }

    /** Current authoritative position sampled "now" — for non-frame callers (seek targets etc.). */
    fun currentPosition(): Long = positionAt(timeSource())
}
