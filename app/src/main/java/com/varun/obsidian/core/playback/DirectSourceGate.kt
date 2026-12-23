package com.varun.obsidian.core.playback

import com.varun.obsidian.core.sources.SourceResolver
import com.varun.obsidian.core.sources.SourceStream
import com.varun.obsidian.core.sources.TrackMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates direct addon/lossless resolution so:
 * 1. Prewarm and playback share a single in-flight lookup per `videoId` (no duplicate searches).
 * 2. Lookups wait up to [LOOKUP_TIMEOUT_MS] so healthy higher-quality sources start from second 0
 *    without a mid-song quality-upgrade swap seam.
 * 3. Lookups still running past the wait deadline stay alive and are handed off via [stillLooking]
 *    so background quality upgrades reuse the exact same request.
 * 4. Speculative next-track fetches wait until playback enters the [WINDOW_MS] lookahead window.
 */
object DirectSourceGate {

    const val WINDOW_MS = 25_000L
    const val LOOKUP_TIMEOUT_MS = 4_500L
    internal const val MAX_LOOKUP_LIFETIME_MS = 25_000L

    private data class OpenWindow(val playing: Set<String>, val next: String?)
    private class Lookup(val work: Deferred<SourceStream?>, val startedAtMs: Long)

    @Volatile
    internal var clockMs: () -> Long = { System.nanoTime() / 1_000_000L }

    private val open = MutableStateFlow(OpenWindow(emptySet(), null))
    private val bypass = ThreadLocal<Boolean>()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val lookups = ConcurrentHashMap<String, Lookup>()

    fun onPlaying(mediaIds: Set<String>): Boolean {
        val now = open.value
        if (now.playing == mediaIds) return false
        open.value = OpenWindow(mediaIds, now.next?.takeIf { it in mediaIds })
        return true
    }

    fun openNext(mediaId: String): Boolean {
        val now = open.value
        if (mediaId.isBlank() || now.next == mediaId || mediaId in now.playing) return false
        open.value = now.copy(next = mediaId)
        return true
    }

    fun isAdmitted(mediaId: String): Boolean {
        val state = open.value
        return state.playing.isEmpty() || mediaId in state.playing || mediaId == state.next
    }

    suspend fun awaitOpen(mediaId: String) {
        if (bypass.get() == true || isAdmitted(mediaId)) return
        open.first { state ->
            state.playing.isEmpty() || mediaId in state.playing || mediaId == state.next
        }
    }

    fun <T> ungated(block: () -> T): T {
        val prev = bypass.get()
        bypass.set(true)
        return try {
            block()
        } finally {
            bypass.set(prev)
        }
    }

    suspend fun lookup(
        videoId: String,
        target: TrackMatcher.Target,
        timeoutMs: Long = LOOKUP_TIMEOUT_MS,
        resolver: suspend (TrackMatcher.Target) -> SourceStream? = { t ->
            SourceResolver.substituteForYouTube(t, forDownload = false, rejectManifests = false)
        },
    ): SourceStream? {
        if (videoId.isBlank() || target.title.isBlank() || target.isVideo || target.isDirectYouTube) {
            return null
        }
        val fresh = Lookup(
            work = scope.async(start = CoroutineStart.LAZY) {
                try {
                    withTimeoutOrNull(MAX_LOOKUP_LIFETIME_MS) {
                        resolver(target)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            },
            startedAtMs = clockMs(),
        )
        val running = lookups.putIfAbsent(videoId, fresh)
        if (running != null) {
            fresh.work.cancel()
        } else {
            fresh.work.invokeOnCompletion { lookups.remove(videoId, fresh) }
            fresh.work.start()
        }
        val lookup = running ?: fresh
        val elapsed = (clockMs() - lookup.startedAtMs).coerceAtLeast(0L)
        val remaining = timeoutMs - elapsed
        if (remaining <= 0L) {
            return if (lookup.work.isCompleted) withTimeoutOrNull(1L) { lookup.work.await() } else null
        }
        return withTimeoutOrNull(remaining) { lookup.work.await() }
    }

    fun stillLooking(videoId: String): Deferred<SourceStream?>? = lookups[videoId]?.work

    fun forget(videoId: String) {
        lookups.remove(videoId)?.work?.cancel()
    }

    fun clear() {
        val entries = lookups.values.toList()
        lookups.clear()
        entries.forEach { it.work.cancel() }
        open.value = OpenWindow(emptySet(), null)
    }
}
