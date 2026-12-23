package com.varun.obsidian.features.discovery

import com.varun.obsidian.features.home.domain.model.HomeTrack
import kotlin.math.abs

internal data class DiscoveryPosition(val videoId: String? = null, val index: Int = 0)

internal data class DiscoveryCheckpoint(
    val id: String,
    val offsetMs: Long,
    val range: LongRange,
    val clipDurationMs: Long = DISCOVER_SAMPLE_MS,
) {
    fun offsetFor(videoId: String) =
        if (id == videoId && offsetMs in 0L until clipDurationMs) offsetMs else 0L
}

internal fun resolveDiscoveryPosition(tracks: List<HomeTrack>, saved: DiscoveryPosition): Int {
    if (tracks.isEmpty()) return 0
    val target = saved.videoId?.let { id -> tracks.indexOfFirst { it.videoId == id } } ?: -1
    return if (target >= 0) target else saved.index.coerceIn(tracks.indices)
}

/** One instance per real pointer gesture. A horizontal/upward start cannot arm later. */
internal class DiscoverRefreshGesture(
    private val eligible: Boolean,
    private val slop: Float,
    private val distance: Float,
) {
    private var rejected = false
    private var armed = false
    private var finished = false
    var fraction = 0f
        private set

    fun move(dx: Float, dy: Float) {
        if (!eligible || rejected || finished) return
        if (!armed && (abs(dx) > slop || abs(dy) > slop)) {
            armed = dy > 0f && dy >= abs(dx) * 1.4f
            rejected = !armed
        }
        if (armed && abs(dx) > dy.coerceAtLeast(slop) * 0.9f) rejected = true
        fraction = if (armed && !rejected) (dy / distance).coerceIn(0f, 1f) else 0f
    }

    fun finish(atTop: Boolean, elapsedMs: Long): Boolean {
        if (finished) return false
        finished = true
        return eligible && armed && !rejected && atTop && fraction >= 1f && elapsedMs >= 140L
    }
}

internal fun discoverPageKey(tracks: List<HomeTrack>, index: Int): String =
    tracks.getOrNull(index)?.let { "track:${it.videoId}" } ?: "transition:$index"