package com.varun.obsidian.core.playback

import androidx.media3.common.MediaItem
import java.util.UUID
import kotlin.random.Random

const val EXTRA_QUEUE_ENTRY_ID = "obsidian_queue_entry_id"

/** Attaches a unique instance UUID to each queued MediaItem so duplicate tracks are distinctly identified. */
fun MediaItem.withQueueEntryId(id: String = UUID.randomUUID().toString()): MediaItem {
    return try {
        val currentExtras = mediaMetadata.extras ?: android.os.Bundle()
        val newExtras = android.os.Bundle(currentExtras).apply {
            putString(EXTRA_QUEUE_ENTRY_ID, id)
        }
        val newMetadata = mediaMetadata.buildUpon()
            .setExtras(newExtras)
            .build()
        buildUpon()
            .setMediaMetadata(newMetadata)
            .build()
    } catch (_: Throwable) {
        this
    }
}

/** Retrieves the unique queue instance identifier or falls back to mediaId. */
fun MediaItem.queueEntryId(): String {
    return try {
        mediaMetadata.extras?.getString(EXTRA_QUEUE_ENTRY_ID) ?: mediaId
    } catch (_: Throwable) {
        mediaId
    }
}

/**
 * Explicit identity of the queue a playback session was started from.
 *
 * Every playback start (playlist, liked songs, album, artist, folder, search, single track)
 * authors one of these and hands it to [QueueManager], which owns the corresponding
 * [QueueSession]. A playlist may continue to radio only after the final occurrence.
 */
enum class QueueSourceType {
    PLAYLIST,
    LIKED_SONGS,
    ALBUM,
    ARTIST,
    FOLDER,
    SEARCH,
    REMOTE_PLAYLIST,
    SINGLE_TRACK,
    HOME_FEED
}

/**
 * Immutable description of a playback source, authored at queue-start time.
 */
data class QueueContext(
    val sourceType: QueueSourceType,
    /** Playlist row id, "liked", videoId for single tracks, null for contextless lists. */
    val sourceId: String? = null,
    /** The ordered media IDs the source contains (original, unshuffled order). */
    val orderedMediaIds: List<String>,
    /** Index into [orderedMediaIds] the user started playback at. */
    val startIndex: Int = 0,
    /**
     * Per-session entropy mixed into the shuffle seed. Deterministic within one session
     * (the order can always be re-derived and never drifts), but every NEW session of the
     * same source produces a DIFFERENT order — pressing Shuffle twice never replays the
     * previous session's sequence. 0 = fully identity-determined (legacy behavior).
     */
    val sessionNonce: Long = 0L,
    /** Whether this playback session is a video music session or pure audio session. */
    val isVideo: Boolean = false,
    val selectedRow: Boolean = false
) {
    val continuesAfterPlaylist: Boolean
        get() = !isVideo && (sourceType == QueueSourceType.PLAYLIST || sourceType == QueueSourceType.REMOTE_PLAYLIST)

    fun mayAppendRadio(ended: Boolean, repeating: Boolean, index: Int, count: Int, onRadio: Boolean): Boolean =
        !repeating && index in 0 until count && (!isBounded(sourceType) ||
            (continuesAfterPlaylist && (onRadio || (ended && index == count - 1))))

    val size: Int get() = orderedMediaIds.size

    fun mediaIdAt(index: Int): String? = orderedMediaIds.getOrNull(index)

    companion object {
        /** Playlist/Liked-Song/Album/Folder sources stay bounded until their last entry ends.
         *  SINGLE_TRACK, SEARCH, and HOME_FEED are unbounded continuous AutoPlay sessions. */
        fun isBounded(type: QueueSourceType): Boolean =
            type != QueueSourceType.SINGLE_TRACK &&
            type != QueueSourceType.SEARCH &&
            type != QueueSourceType.HOME_FEED
    }
}

/**
 * Pure, testable shuffle-session model: a deterministic permutation of the context's media
 * IDs that every track is consumed from exactly once per cycle, then (for continuous
 * shuffle) a fresh deterministic cycle is generated.
 *
 * Deterministic: the order derives from a seed of the context identity
 * (sourceType + sourceId + ordered IDs). The SAME source always produces the SAME shuffle
 * order, so a session can be restored identically and never drifts; two different sources
 * never correlate.
 *
 * No-repeat guarantee: within a cycle every index appears exactly once
 * ([Fisher-Yates] over a copy of the original order), so a consumed track cannot
 * reappear before the cycle is exhausted.
 */
object QueueSession {
    fun <T> startingAt(source: List<T>, index: Int): List<T> =
        if (index == 0) source else source.drop(index) + source.take(index)

    /** Only permute surviving source occurrences. User-queued items keep their slots. */
    fun <T> pendingOrder(
        pending: List<T>, ranks: Map<String, Int>, shuffle: Boolean, seed: Long, key: (T) -> String
    ): List<T> {
        val slots = pending.indices.filter { key(pending[it]) in ranks }
        if (slots.size < 2) return pending
        val order = if (shuffle) {
            val shuffled = slots.shuffled(Random(seed))
            if (shuffled == slots) startingAt(slots, 1) else shuffled
        } else slots.sortedBy { ranks.getValue(key(pending[it])) }
        return pending.toMutableList().apply {
            slots.forEachIndexed { i, slot -> this[slot] = pending[order[i]] }
        }
    }


    /**
     * Deterministic shuffle order of [count] items starting from identity [0 until count],
     * seeded by [seed]. Guaranteed to contain every integer in 0 until count exactly once.
     */
    fun shuffleOrder(count: Int, seed: Long): List<Int> {
        require(count >= 0)
        if (count <= 1) return List(count) { it }
        val order = MutableList(count) { it }
        val effectiveSeed = if (seed == 0L) 0x6a09e667f3bcc908L else seed
        val rng = Random(effectiveSeed)
        // Fisher-Yates shuffle
        for (i in count - 1 downTo 1) {
            val j = rng.nextInt(i + 1)
            val tmp = order[i]
            order[i] = order[j]
            order[j] = tmp
        }
        return order
    }

    /**
     * Stable session seed from the source identity. Same source -> same seed -> same shuffle
     * order; different sources -> decorrelated seeds.
     */
    fun seedFor(context: QueueContext): Long {
        var h = 1125899906842597L // 31^10-ish offset
        h = 31 * h + context.sourceType.ordinal.toLong()
        h = 31 * h + (context.sourceId?.hashCode()?.toLong() ?: 0L)
        h = 31 * h + context.orderedMediaIds.hashCode().toLong()
        h = 31 * h + context.sessionNonce
        return h
    }
}
