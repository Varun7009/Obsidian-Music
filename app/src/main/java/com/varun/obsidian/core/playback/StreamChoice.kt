package com.varun.obsidian.core.playback

import com.varun.obsidian.core.sources.SourceStream

/**
 * Pins which source owns a track's active stream/cache entry for a bounded window.
 *
 * Ensures continuation fetches after pauses, seeks, or chunk boundaries keep reading
 * from the same server/container instead of mixing bytes from two different sources.
 */
object StreamChoice {

    internal const val TTL_MS = 15L * 60L * 1000L
    internal const val REFUSAL_TTL_MS = 10L * 60L * 1000L
    private const val MAX_ENTRIES = 64

    @Volatile
    internal var clockMs: () -> Long = { System.currentTimeMillis() }

    private data class Entry(
        val stream: SourceStream,
        val substituted: Boolean,
        val chosenAtMs: Long,
    )

    private val choices = boundedLruMap<String, Entry>(MAX_ENTRIES)
    private val refusedUntilMs = boundedLruMap<String, Long>(MAX_ENTRIES)

    @Synchronized
    fun remember(mediaId: String, stream: SourceStream, substituted: Boolean) {
        if (mediaId.isBlank()) return
        choices[mediaId] = Entry(stream = stream, substituted = substituted, chosenAtMs = clockMs())
    }

    @Synchronized
    fun of(mediaId: String): SourceStream? {
        val entry = choices[mediaId] ?: return null
        if (clockMs() - entry.chosenAtMs > TTL_MS) {
            choices.remove(mediaId)
            return null
        }
        return entry.stream
    }

    @Synchronized
    fun isSubstitute(mediaId: String): Boolean {
        val entry = choices[mediaId] ?: return false
        if (clockMs() - entry.chosenAtMs > TTL_MS) {
            choices.remove(mediaId)
            return false
        }
        return entry.substituted
    }

    @Synchronized
    fun forget(mediaId: String) {
        choices.remove(mediaId)
    }

    @Synchronized
    fun refuseSubstitutes(mediaId: String) {
        if (mediaId.isBlank()) return
        refusedUntilMs[mediaId] = clockMs() + REFUSAL_TTL_MS
    }

    @Synchronized
    fun substitutesRefused(mediaId: String): Boolean {
        val until = refusedUntilMs[mediaId] ?: return false
        if (clockMs() >= until) {
            refusedUntilMs.remove(mediaId)
            return false
        }
        return true
    }

    @Synchronized
    fun clear() {
        choices.clear()
        refusedUntilMs.clear()
    }
}
