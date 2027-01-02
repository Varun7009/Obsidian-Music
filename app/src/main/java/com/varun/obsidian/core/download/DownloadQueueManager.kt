package com.varun.obsidian.core.download

import java.util.ArrayDeque

/**
 * Pure-Kotlin download coordinator for adaptive concurrency, fair multi-playlist queueing,
 * retry backoff, and download-only cooldowns for blocked YouTube clients (e.g. VISIONOS HTTP 403).
 *
 * Strictly scoped to offline downloads — never alters live streaming playback.
 */
internal class DownloadQueueManager<T>(
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    data class Entry<T>(
        val videoId: String,
        val folderId: Long,
        val payload: T,
    )

    private val lock = Any()
    private val queuesByFolder = LinkedHashMap<Long, ArrayDeque<Entry<T>>>()
    private val folderOrder = ArrayDeque<Long>()
    private val queuedIds = HashSet<String>()
    private val activeIds = HashSet<String>()

    private var slowdownUntilMs: Long = 0L

    private data class ClientStats(var refusals: Int = 0, var firstRefusalAtMs: Long = 0L, var cooldownUntilMs: Long = 0L)
    private val clientHealth = HashMap<String, ClientStats>()

    /** Number of songs currently waiting in queue across all playlists. */
    fun queuedCount(): Int = synchronized(lock) { queuedIds.size }

    /** Number of songs currently transferring across all playlists. */
    fun activeCount(): Int = synchronized(lock) { activeIds.size }

    /** Distinct playlist/folder IDs that currently have queued songs waiting. */
    fun queuedFolderIds(): Set<Long> = synchronized(lock) { queuesByFolder.keys.toSet() }

    /**
     * Enqueues [entry] in FIFO order within its playlist folder.
     * Returns false if [entry.videoId] is already active or queued.
     */
    fun enqueue(entry: Entry<T>): Boolean = synchronized(lock) {
        if (entry.videoId in activeIds || entry.videoId in queuedIds) return false
        val bucket = queuesByFolder.getOrPut(entry.folderId) {
            folderOrder.addLast(entry.folderId)
            ArrayDeque()
        }
        bucket.addLast(entry)
        queuedIds.add(entry.videoId)
        true
    }

    /** Removes a queued song before it starts. Returns true if a pending item was removed. */
    fun removeQueued(videoId: String): Boolean = synchronized(lock) {
        if (!queuedIds.remove(videoId)) return false
        val it = queuesByFolder.entries.iterator()
        while (it.hasNext()) {
            val (folderId, bucket) = it.next()
            val removed = bucket.removeIf { entry -> entry.videoId == videoId }
            if (removed && bucket.isEmpty()) {
                it.remove()
                folderOrder.remove(folderId)
            }
            if (removed) return true
        }
        return false
    }

    /**
     * Adaptive parallelism limit:
     * - Metered/cellular/unknown or recent slow-transfer/timeout: 1 download at a time so
     *   connections stay steady and songs finish instead of starving each other.
     * - Healthy unmetered Wi-Fi: up to 2 simultaneous downloads.
     */
    fun maxConcurrency(metered: Boolean?, now: Long = nowMs()): Int = synchronized(lock) {
        if (metered != false) return 1
        if (now < slowdownUntilMs) return 1
        return MAX_WIFI_CONCURRENCY
    }

    /**
     * Pops the next song using fair round-robin across queued playlist folders
     * so downloading 2+ playlists progresses all of them without starvation.
     */
    fun pollNext(metered: Boolean?, now: Long = nowMs()): Entry<T>? = synchronized(lock) {
        if (activeIds.size >= maxConcurrency(metered, now)) return null
        while (folderOrder.isNotEmpty()) {
            val folderId = folderOrder.removeFirst()
            val bucket = queuesByFolder[folderId] ?: continue
            val entry = bucket.pollFirst()
            if (bucket.isEmpty()) {
                queuesByFolder.remove(folderId)
            } else {
                folderOrder.addLast(folderId)
            }
            if (entry != null) {
                queuedIds.remove(entry.videoId)
                activeIds.add(entry.videoId)
                return entry
            }
        }
        return null
    }

    /** Marks an active transfer finished so its slot can be reused. */
    fun markFinished(videoId: String) = synchronized(lock) {
        activeIds.remove(videoId)
    }

    /** Drops concurrency to 1 temporarily after a timeout or sluggish transfer on Wi-Fi. */
    fun reportSlowNetwork(now: Long = nowMs()) = synchronized(lock) {
        slowdownUntilMs = maxOf(slowdownUntilMs, now + SLOWDOWN_DURATION_MS)
    }

    /** Records a download-only HTTP refusal (403/404/410) for a YouTube client tag (e.g. VISIONOS). */
    fun recordClientRefusal(clientTag: String?, now: Long = nowMs()) {
        val key = clientTag?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: return
        synchronized(lock) {
            val stats = clientHealth.getOrPut(key) { ClientStats() }
            if (stats.firstRefusalAtMs == 0L || now - stats.firstRefusalAtMs > CLIENT_REFUSAL_WINDOW_MS) {
                stats.firstRefusalAtMs = now
                stats.refusals = 1
            } else {
                stats.refusals++
            }
            if (stats.refusals >= CLIENT_REFUSAL_THRESHOLD) {
                stats.cooldownUntilMs = now + CLIENT_COOLDOWN_MS
            }
        }
    }

    /** Clears cooldown state for a YouTube client tag after a successful download. */
    fun recordClientSuccess(clientTag: String?) {
        val key = clientTag?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: return
        synchronized(lock) {
            clientHealth.remove(key)
        }
    }

    /** Returns client tags currently in download-only cooldown (e.g. VISIONOS during a 403 wave). */
    fun cooledDownClientTags(now: Long = nowMs()): Set<String> = synchronized(lock) {
        val result = HashSet<String>()
        val it = clientHealth.entries.iterator()
        while (it.hasNext()) {
            val (tag, stats) = it.next()
            if (stats.cooldownUntilMs > now) {
                result.add(tag)
            } else if (stats.cooldownUntilMs > 0L) {
                it.remove()
            }
        }
        result
    }

    /** Resets all temporary cooldowns and slow-network throttling on network route change. */
    fun onNetworkRouteChanged() = synchronized(lock) {
        slowdownUntilMs = 0L
        clientHealth.clear()
    }

    companion object {
        const val MAX_WIFI_CONCURRENCY = 2
        const val SLOWDOWN_DURATION_MS = 45_000L
        const val CLIENT_REFUSAL_WINDOW_MS = 60_000L
        const val CLIENT_REFUSAL_THRESHOLD = 2
        const val CLIENT_COOLDOWN_MS = 90_000L

        /** Smooth backoff for transient network failures (attempt is 1-based). */
        fun retryDelayMs(attempt: Int): Long = when (attempt.coerceAtLeast(1)) {
            1 -> 1_200L
            2 -> 3_000L
            else -> 6_000L
        }
    }
}
