package com.varun.obsidian.core.music

/**
 * Deterministic timestamp→line mapping for synced lyrics (used by every lyrics UI).
 *
 * Contract: given playback position P the active line is the LATEST line whose startTimeMs
 * T satisfies T <= P (ties broken by list order). Before the first line's timestamp the result
 * is -1 (nothing active yet); after the last line it is the last line. Lookup is O(log n) via
 * binary search over a precomputed, sorted start-time array — no full-list scans per frame,
 * no allocations, safe at any frame rate.
 *
 * Generic over the line model (parser [LyricLine], Fluid [com.varun.obsidian.features.player.fluid.models.Line],
 * etc.) via the [startTimeMsOf] accessor. A nullable [isSkip] predicate lets callers exclude
 * lines that must never become the active target (background vocals, songwriter credits);
 * both lambdas run exactly once per element during construction, so per-frame lookups stay a
 * pure array binary search.
 */
class LyricLineLookup<T>(
    lines: List<T>,
    startTimeMsOf: (T) -> Long,
    isSkip: ((T) -> Boolean)? = null,
) {

    private val startTimes: LongArray
    private val originalIndices: IntArray

    val size: Int get() = startTimes.size

    init {
        val times = ArrayList<Long>(lines.size)
        val indices = ArrayList<Int>(lines.size)
        for (i in lines.indices) {
            if (isSkip != null && isSkip(lines[i])) continue
            val t = startTimeMsOf(lines[i])
            if (t < 0L) continue // untimed/synthetic lines never participate in timestamp lookup
            times.add(t)
            indices.add(i)
        }
        // Defensive: contract requires caller-sorted input, but sort anyway (stable) so an
        // accidentally unsorted list degrades to correct (not wrong) lookups.
        val order = indices.indices.sortedBy { times[it] }
        this.startTimes = LongArray(order.size) { times[order[it]] }
        this.originalIndices = IntArray(order.size) { indices[order[it]] }
    }

    /**
     * Index into the ORIGINAL list of the active line at [positionMs], or -1 if [positionMs]
     * is before the first (non-skipped) line.
     */
    fun activeIndexAt(positionMs: Long): Int {
        var low = 0
        var high = startTimes.size - 1
        var result = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (startTimes[mid] <= positionMs) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return if (result == -1) -1 else originalIndices[result]
    }
}
