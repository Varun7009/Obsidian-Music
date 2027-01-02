package com.varun.obsidian.core.network

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Adaptive, priority-based loading coordinator so slow 4G/5G connections never choke
 * by loading audio, artwork, lyrics, and background shelves all at the same time.
 *
 * Priority order when a song is tapped:
 *   1. [LoadPriority.AUDIO_STREAM]      — active music stream loads first
 *   2. [LoadPriority.ARTWORK_ACTIVE]    — active song's cover & background image second
 *   3. [LoadPriority.LYRICS_AND_EXTRAS] — lyrics, Canvas, and hi-res upgrades third
 *   4. [LoadPriority.BACKGROUND]        — Home shelves, Search artwork, Browse categories, prewarms last
 *
 * Every gate has a bounded safety timeout so no screen or request can ever stall forever.
 */
object AdaptiveLoadManager {

    enum class LoadPriority(val level: Int) {
        AUDIO_STREAM(0),
        ARTWORK_ACTIVE(1),
        LYRICS_AND_EXTRAS(2),
        BACKGROUND(3),
    }

    enum class ActiveScreen {
        HOME,
        SEARCH,
        CATEGORY,
        LIBRARY,
        PLAYER,
        OTHER,
    }

    data class Snapshot(
        val audioLoading: Boolean = false,
        val audioLoadingSinceMs: Long = 0L,
        val activeTrackId: String? = null,
        val activeArtworkLoading: Boolean = false,
        val activeArtworkSinceMs: Long = 0L,
        val activeScreen: ActiveScreen = ActiveScreen.HOME,
    )

    internal const val AUDIO_GATE_MAX_WAIT_MS = 12_000L
    internal const val ARTWORK_GATE_MAX_WAIT_MS = 6_000L
    internal const val LYRICS_MAX_WAIT_MS = 6_000L
    internal const val BACKGROUND_MAX_WAIT_MS = 8_000L

    private val _state = MutableStateFlow(Snapshot())
    val state: StateFlow<Snapshot> = _state.asStateFlow()

    @Volatile
    private var clockMs: () -> Long = { System.currentTimeMillis() }

    /** Allows unit tests to supply a deterministic clock. */
    internal fun setClockForTest(provider: () -> Long) {
        clockMs = provider
    }

    fun setAudioLoading(loading: Boolean, trackId: String? = null) {
        val now = clockMs()
        val prev = _state.value
        if (loading) {
            if (prev.audioLoading && prev.activeTrackId == trackId) return
            _state.value = prev.copy(
                audioLoading = true,
                audioLoadingSinceMs = now,
                activeTrackId = trackId ?: prev.activeTrackId,
            )
        } else {
            if (!prev.audioLoading) return
            _state.value = prev.copy(
                audioLoading = false,
                audioLoadingSinceMs = 0L,
            )
        }
    }

    fun setActiveArtworkLoading(loading: Boolean) {
        val now = clockMs()
        val prev = _state.value
        if (loading) {
            if (prev.activeArtworkLoading) return
            _state.value = prev.copy(
                activeArtworkLoading = true,
                activeArtworkSinceMs = now,
            )
        } else {
            if (!prev.activeArtworkLoading) return
            _state.value = prev.copy(
                activeArtworkLoading = false,
                activeArtworkSinceMs = 0L,
            )
        }
    }

    fun setActiveScreen(screen: ActiveScreen) {
        val prev = _state.value
        if (prev.activeScreen == screen) return
        _state.value = prev.copy(activeScreen = screen)
    }

    /**
     * Lowest-priority band allowed to start immediately right now.
     * Expires stale loading flags automatically if an upstream callback was missed.
     */
    fun currentCeiling(nowMs: Long = clockMs()): LoadPriority {
        val s = _state.value
        val audioActive = s.audioLoading && (nowMs - s.audioLoadingSinceMs) < AUDIO_GATE_MAX_WAIT_MS
        val artworkActive = s.activeArtworkLoading && (nowMs - s.activeArtworkSinceMs) < ARTWORK_GATE_MAX_WAIT_MS
        return when {
            audioActive -> LoadPriority.AUDIO_STREAM
            artworkActive -> LoadPriority.ARTWORK_ACTIVE
            else -> LoadPriority.BACKGROUND
        }
    }

    /** Returns true when a request at [priority] can proceed immediately without yielding. */
    fun canProceed(priority: LoadPriority, nowMs: Long = clockMs()): Boolean =
        priority.level <= currentCeiling(nowMs).level

    /** Non-suspending fast check for background prewarms/loops. */
    fun isLowPriorityPaused(nowMs: Long = clockMs()): Boolean =
        !canProceed(LoadPriority.BACKGROUND, nowMs)

    /**
     * Adaptive concurrency budget based on priority and whether active playback is competing
     * for bandwidth (keeps slow mobile data responsive).
     */
    fun recommendedConcurrency(priority: LoadPriority, nowMs: Long = clockMs()): Int {
        val ceiling = currentCeiling(nowMs)
        return when (priority) {
            LoadPriority.AUDIO_STREAM -> 1
            LoadPriority.ARTWORK_ACTIVE -> if (ceiling == LoadPriority.AUDIO_STREAM) 1 else 2
            LoadPriority.LYRICS_AND_EXTRAS -> if (ceiling == LoadPriority.BACKGROUND) 2 else 1
            LoadPriority.BACKGROUND -> if (ceiling == LoadPriority.BACKGROUND) 2 else 1
        }
    }

    private fun defaultMaxWaitMs(priority: LoadPriority): Long = when (priority) {
        LoadPriority.AUDIO_STREAM -> 0L
        LoadPriority.ARTWORK_ACTIVE -> 2_500L
        LoadPriority.LYRICS_AND_EXTRAS -> LYRICS_MAX_WAIT_MS
        LoadPriority.BACKGROUND -> BACKGROUND_MAX_WAIT_MS
    }

    /**
     * Waits politely until [priority] is allowed to run (or [maxWaitMs] elapses so nothing
     * ever starves), then runs [block].
     */
    suspend fun <T> withPriority(
        priority: LoadPriority,
        maxWaitMs: Long = defaultMaxWaitMs(priority),
        block: suspend () -> T,
    ): T {
        awaitTurn(priority, maxWaitMs)
        return block()
    }

    suspend fun awaitTurn(
        priority: LoadPriority,
        maxWaitMs: Long = defaultMaxWaitMs(priority),
    ) {
        if (priority == LoadPriority.AUDIO_STREAM || maxWaitMs <= 0L || canProceed(priority)) return
        withTimeoutOrNull(maxWaitMs) {
            _state.first { canProceed(priority) }
            // Tiny settle gap so active audio/artwork frames grab sockets cleanly before lower tiers.
            if (priority == LoadPriority.BACKGROUND) delay(80L)
        }
    }

    /** Resets all state (for tests and idle recovery). */
    fun reset() {
        _state.value = Snapshot()
    }
}
