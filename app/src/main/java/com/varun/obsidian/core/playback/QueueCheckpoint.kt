package com.varun.obsidian.core.playback

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import androidx.media3.common.MediaItem
import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.music.isVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class SavedEntry(
    val entry: String, val id: String, val title: String, val artist: String, val art: String,
    val rank: Int, val video: Boolean = false, val downloaded: Boolean = false,
    val manual: Boolean = false, val album: String? = null, val language: String? = null,
    val durationSeconds: Int = 0, val albumId: String? = null, val artistId: String? = null
)

@Serializable
internal data class SavedQueue(
    val type: String, val sourceId: String?, val shuffled: Boolean, val entries: List<SavedEntry>,
    val selectedRow: Boolean = false, val videoMode: Boolean = false
) {
    fun indexOfEntry(id: String?): Int {
        if (id.isNullOrBlank()) return -1
        val seen = HashSet<String>(entries.size)
        if (entries.any { it.entry.isBlank() || !seen.add(it.entry) }) return -1
        return entries.indexOfFirst { it.entry == id }
    }

    fun sourceIndices() = entries.indices.filter { entries[it].rank >= 0 }.sortedBy { entries[it].rank }
}

internal fun canRestoreQueue(connected: Boolean, count: Int, expected: Long, current: Long) =
    connected && count == 0 && expected == current

internal data class RestoredQueue(
    val context: QueueContext, val source: List<MediaItem>, val items: List<MediaItem>,
    val index: Int, val position: Long, val repeat: Int, val shuffled: Boolean
)

/** Save the order only on edits. Frequent position checkpoints use the occurrence ID
 * so they can never accidentally seek another duplicate or a superseded session. */
internal class QueueCheckpoint(private val context: Context) {
    private val file by lazy { AtomicFile(context.noBackupFilesDir.resolve("playback-queue-v1")) }
    private val progress by lazy { context.getSharedPreferences("queue-position", Context.MODE_PRIVATE) }
    private val lock = Mutex()

    fun update(entry: String, position: Long, repeat: Int) {
        progress.edit().putString("entry", entry).putLong("position", position.coerceAtLeast(0))
            .putInt("repeat", repeat).apply()
    }

    suspend fun save(owner: QueueContext, source: List<MediaItem>, items: List<MediaItem>, shuffled: Boolean) =
        withContext(Dispatchers.IO) {
            lock.withLock {
                try {
                    val ranks = source.withIndex().associate { it.value.queueEntryId() to it.index }
                    val rows = items.map { item ->
                        coroutineContext.ensureActive()
                        val meta = item.mediaMetadata
                        val entry = item.queueEntryId()
                        val art = meta.artworkUri?.let { uri ->
                            if (uri.scheme == "https" || uri.scheme == "http") {
                                uri.buildUpon().clearQuery().fragment(null).build()
                            } else uri
                        }
                        require(validId(item.mediaId))
                        SavedEntry(entry, item.mediaId, meta.title?.toString().orEmpty(),
                            meta.artist?.toString().orEmpty(), art?.toString().orEmpty(), ranks[entry] ?: -1,
                            item.isVideo, meta.extras?.getBoolean("isDownloaded") == true,
                            meta.extras?.getBoolean("isUserQueued") == true, meta.albumTitle?.toString(),
                            meta.extras?.getString("recordingLanguage"),
                            item.localConfiguration?.uri?.takeIf { it.scheme == "youtube" }
                                ?.getQueryParameter("d")?.toIntOrNull() ?: 0,
                            meta.extras?.getString("albumId"), meta.extras?.getString("artistId"))
                    }
                    val data = SavedQueue(owner.sourceType.name, owner.sourceId, shuffled, rows,
                        owner.selectedRow, owner.isVideo)
                    val bytes = Json.encodeToString(SavedQueue.serializer(), data).toByteArray()
                    coroutineContext.ensureActive()
                    val stream = file.startWrite()
                    try {
                        stream.write(bytes)
                        file.finishWrite(stream)
                    } catch (failure: Exception) {
                        file.failWrite(stream)
                        throw failure
                    }
                } catch (failure: Exception) {
                    if (failure is kotlinx.coroutines.CancellationException) throw failure
                    Log.w("QueueCheckpoint", "Cannot save queue (${failure.javaClass.simpleName})")
                }
            }
        }

    private fun validId(id: String) = AudioStreamRepository.isValidYouTubeVideoId(id) ||
        AudioStreamRepository.isLocalMediaId(id)

    suspend fun read(music: MusicService): RestoredQueue? = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                val saved = Json.decodeFromString(SavedQueue.serializer(), file.readFully().decodeToString())
                val index = saved.indexOfEntry(progress.getString("entry", null))
                if (index < 0 || saved.entries.any { !validId(it.id) }) return@withLock null
                val items = saved.entries.map { row ->
                    coroutineContext.ensureActive()
                    val track = SearchResult(row.id, row.title, row.artist, row.art,
                        type = if (row.video) "video" else "song", canonicalId = "",
                        albumName = row.album, recordingLanguage = row.language, durationSeconds = row.durationSeconds,
                        albumId = row.albumId, artistId = row.artistId)
                    music.buildMediaItem(track, row.downloaded).withQueueEntryId(row.entry).also {
                        if (row.manual) it.mediaMetadata.extras?.putBoolean("isUserQueued", true)
                    }
                }
                val source = saved.sourceIndices().map { items[it] }.ifEmpty { items }
                val owner = QueueContext(QueueSourceType.valueOf(saved.type), saved.sourceId,
                    items.map { it.mediaId }, index, isVideo = saved.videoMode, selectedRow = saved.selectedRow)
                RestoredQueue(owner, source, items, index, progress.getLong("position", 0L).coerceAtLeast(0),
                    progress.getInt("repeat", 0).coerceIn(0, 2), saved.shuffled)
            } catch (_: java.io.FileNotFoundException) {
                null
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                Log.w("QueueCheckpoint", "Cannot restore queue (${failure.javaClass.simpleName})")
                null
            }
        }
    }
}
