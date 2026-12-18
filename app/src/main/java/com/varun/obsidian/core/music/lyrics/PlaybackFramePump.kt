package com.varun.obsidian.core.music.lyrics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos

/**
 * Authoritative per-frame playback position for frame-driven lyrics surfaces.
 *
 * WHY THIS EXISTS: `derivedStateOf { clock.positionAt(System.nanoTime()) }` has ZERO snapshot
 * dependencies — AnchorClock's anchor is a plain @Volatile field and System.nanoTime() is not
 * snapshot state — so Compose evaluates the derived value once and never again: lyrics render
 * statically ("frozen"). The fix is an explicit pump: a snapshot-visible frame tick written
 * every animation frame via withFrameNanos, read inside the derived calculation so Compose
 * invalidates and re-evaluates it each frame.
 *
 * WHAT IT OWNS (one place for every frame-driven lyrics surface):
 *  - The AnchorClock instance and its re-anchoring: on every authoritative position emission
 *    AND on speed/pause changes, so seek/pause/resume take effect immediately.
 *  - The frame tick loop (single withFrameNanos coroutine while composed).
 *
 * RESULT: State<Long> of the extrapolated position. Reading `.value` in composition makes the
 * reading scope re-compose per frame — keep the reading scope as small as possible (ideally
 * read it inside a derivedStateOf or a graphicsLayer/draw lambda, not in an outer composable).
 * When the player is paused the extrapolation is frozen, so the value stops changing and
 * Compose skips redundant recompositions automatically.
 */
internal fun shouldRunPlaybackFramePump(isPlaying: Boolean): Boolean = isPlaying

@Composable
fun rememberPlaybackPosition(
    currentPositionFlow: kotlinx.coroutines.flow.StateFlow<Long>,
    speed: Float,
    isPlaying: Boolean
): State<Long> {
    // Snapshot-visible mirrors so anchor changes (seek/pause/speed) participate in snapshot
    // invalidation — reading them inside the derived calculation makes seeks re-render in the
    // same frame the emission arrives, even without a new frame tick in between.
    val anchorPos = remember { mutableLongStateOf(0L) }
    val anchorSpeed = remember { mutableFloatStateOf(1f) }
    val anchorPlaying = remember { mutableStateOf(false) }
    val frameTick = remember { mutableLongStateOf(0L) }

    val clock = remember { AnchorClock() }

    // Re-anchor on every authoritative emission from the player flow.
    LaunchedEffect(currentPositionFlow) {
        currentPositionFlow.collect { raw ->
            val pos = raw.coerceAtLeast(0L)
            clock.reAnchor(pos, speed, isPlaying)
            anchorPos.longValue = pos
            anchorSpeed.floatValue = speed
            anchorPlaying.value = isPlaying
        }
    }

    // Speed / pause-resume transitions must re-anchor even when no new emission arrives.
    // The clock is re-anchored at its CURRENT extrapolated position so the switch is seamless.
    LaunchedEffect(speed, isPlaying) {
        clock.reAnchor(clock.currentPosition(), speed, isPlaying)
        anchorPos.longValue = clock.anchoredPositionMs
        anchorSpeed.floatValue = speed
        anchorPlaying.value = isPlaying
    }

    // THE PUMP: writes frameTick once per animation frame while playing & composed.
    LaunchedEffect(isPlaying) {
        if (!shouldRunPlaybackFramePump(isPlaying)) return@LaunchedEffect
        while (true) {
            withFrameNanos { now -> frameTick.longValue = now }
        }
    }

    return remember {
        derivedStateOf {
            // Reads that establish snapshot dependencies: the frame tick (per-frame
            // invalidation) + the anchor mirrors (immediate invalidation on seek/pause/speed).
            @Suppress("UNUSED_EXPRESSION")
            frameTick.longValue
            @Suppress("UNUSED_EXPRESSION")
            anchorPos.longValue
            @Suppress("UNUSED_EXPRESSION")
            anchorSpeed.floatValue
            @Suppress("UNUSED_EXPRESSION")
            anchorPlaying.value
            // Extrapolation stays entirely in the clock algorithm (speed-scaled, clamped,
            // frozen while paused). No independent timing source exists anywhere else.
            clock.positionAt(System.nanoTime())
        }
    }
}
