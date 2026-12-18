package com.varun.obsidian.core.workers

import com.varun.obsidian.core.utils.ObsidianLog
import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.varun.obsidian.core.data.local.PlaylistDao
import com.varun.obsidian.core.data.local.PlaylistTrackEntity
import com.varun.obsidian.core.music.MusicService
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.*
import com.varun.obsidian.core.data.repository.ScrapedTrack
import com.varun.obsidian.core.data.repository.SpotifyRepository
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import java.io.IOException
import java.security.MessageDigest
import java.io.File

// Hilt requires @EntryPoint interfaces to be top-level (not nested inside a Worker class)
// Moving it outside fixes the ClassNotFoundException crash at app startup.
@EntryPoint
@InstallIn(SingletonComponent::class)
interface SpotifySyncWorkerEntryPoint {
    fun playlistDao(): PlaylistDao
    fun musicService(): MusicService
}

class SpotifySyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    // Older app versions also enqueued expedited imports on Android 11 and below.
    override suspend fun getForegroundInfo(): androidx.work.ForegroundInfo {
        val channelId = "playlist_import"
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val manager = applicationContext.getSystemService(android.app.NotificationManager::class.java)
            manager?.createNotificationChannel(
                android.app.NotificationChannel(channelId, "Playlist imports", android.app.NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification = androidx.core.app.NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(com.varun.obsidian.R.drawable.ic_notification)
            .setContentTitle("Importing playlist")
            .setOngoing(true)
            .setProgress(0, 0, true)
            .build()
        return androidx.work.ForegroundInfo(id.hashCode() or 1, notification,
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val playlistId = inputData.getLong("playlistId", -1L)
        val entryPoint = EntryPointAccessors.fromApplication(applicationContext, SpotifySyncWorkerEntryPoint::class.java)
        val dao = entryPoint.playlistDao()
        val parent = dao.getPlaylistByIdSync(playlistId) ?: return@withContext Result.failure()
        val tag = inputData.getString("source")
        val name = inputData.getString("file")
        // Legacy append-only jobs cannot establish that their input is a complete snapshot.
        if (tag == null || name == null || name != File(name).name || !name.startsWith("spotify_${playlistId}_")) {
            if (parent.syncState == "SYNCING") dao.updateSyncState(playlistId, "ERROR", 0, parent.syncTotal)
            return@withContext Result.failure()
        }
        if (parent.spotifyPlaylistId != tag) return@withContext Result.failure()
        val source = File(applicationContext.noBackupFilesDir, name)
        val journal = File(applicationContext.noBackupFilesDir, "spotify_${playlistId}.matches")
        val verifiedEnd = inputData.getBoolean("verifiedEnd", false)
        var total = 0
        var processed = 0
        try {
            val tracks = Json.decodeFromString<List<ScrapedTrack>>(source.readText())
            total = tracks.size
            check(total > 0 || verifiedEnd)
            val service = entryPoint.musicService()
            val digest = MessageDigest.getInstance("SHA-256")
            val keys = tracks.map { row ->
                val identity = Json.encodeToString(row.copy(orderIndex = 0, coverArtUrl = null))
                java.math.BigInteger(1, digest.digest(identity.toByteArray())).toString(16)
            }
            val checkpoint = SpotifyMatchJournal(name)
            val matches = checkpoint.matches
            val missed = checkpoint.missed
            if (journal.isFile) journal.forEachLine { checkpoint.read(it) }
            val currentKeys = keys.toHashSet()
            matches.keys.retainAll(currentKeys)
            missed.retainAll(currentKeys)
            val compact = File(journal.parentFile, journal.name + ".tmp")
            compact.bufferedWriter().use { writer ->
                for ((key, videoId) in matches) writer.appendLine("$key $videoId")
                for (key in missed) writer.appendLine("$key ?$name")
            }
            check(compact.renameTo(journal)) { "Unable to checkpoint matches" }
            dao.updateSyncState(playlistId, "SYNCING", 0, total)
            var failures = 0
            var unresolved = 0
            var unavailable = 0
            val rows = ArrayList<PlaylistTrackEntity>(total)
            // Yield before WorkManager stops a long import. Rebuild the prefix from
            // cached outcomes, without repeating unresolved queries in this work item.
            val deadline = android.os.SystemClock.elapsedRealtime() + 4 * 60_000L
            val indexedTracks = tracks.withIndex().toList()
            val batchSize = 4
            var hitDeadline = false
            java.io.FileOutputStream(journal, true).bufferedWriter().use { writer ->
                for (batch in indexedTracks.chunked(batchSize)) {
                    ensureActive()
                    if (dao.getPlaylistByIdSync(playlistId)?.spotifyPlaylistId != tag) {
                        source.delete()
                        journal.delete()
                        return@withContext Result.failure()
                    }
                    if (android.os.SystemClock.elapsedRealtime() >= deadline) {
                        dao.updateSyncState(playlistId, "SYNCING", processed, total)
                        hitDeadline = true
                        break
                    }
                    val needsNetwork = batch.any { (index, track) ->
                        !track.unavailable && matches[keys[index]] == null && keys[index] !in missed
                    }
                    val batchOutcomes = coroutineScope {
                        batch.map { (index, track) ->
                            async {
                                if (track.unavailable) {
                                    return@async Triple<com.varun.obsidian.core.music.SearchResult?, Boolean, Boolean>(null, false, false)
                                }
                                val key = keys[index]
                                if (matches[key] != null || key in missed) {
                                    return@async Triple<com.varun.obsidian.core.music.SearchResult?, Boolean, Boolean>(null, false, false)
                                }
                                try {
                                    val res = SpotifyRepository.matchTrack(service, track)
                                    Triple(res, false, true)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    if (!isTransientMatchException(e)) {
                                        ObsidianLog.w("SpotifySyncWorker", "Non-IO transient match error for ${track.title}", e)
                                    }
                                    Triple(null, true, true)
                                }
                            }
                        }.awaitAll()
                    }
                    val batchHadTransientError = batchOutcomes.any { it.second }
                    var batchFailed = false
                    for ((offset, item) in batch.withIndex()) {
                        val (index, track) = item
                        val (networkResult, failedTransient, queriedNetwork) = batchOutcomes[offset]
                        if (failedTransient) {
                            failures++
                            batchFailed = true
                            break
                        }
                        processed++
                        if (track.unavailable) {
                            unavailable++
                            continue
                        }
                        val key = keys[index]
                        var videoId = matches[key]
                        var thumbnail = track.coverArtUrl.orEmpty()
                        var language = track.language
                        if (videoId == null && key !in missed && queriedNetwork) {
                            if (networkResult == null) {
                                // Never persist a ?missed tombstone when another parallel query in the same
                                // batch hit a transient failure (rate-limit / HTTP / JSON error), so retries run cleanly.
                                if (shouldPersistMissedTombstone(key !in missed, true, batchHadTransientError)) {
                                    missed.add(key)
                                    writer.appendLine("$key ?$name")
                                    writer.flush()
                                }
                            } else {
                                videoId = networkResult.videoId
                                matches[key] = videoId
                                writer.appendLine("$key $videoId")
                                writer.flush()
                                thumbnail = networkResult.thumbnailUrl.ifBlank { thumbnail }
                                language = language ?: networkResult.recordingLanguage
                            }
                        }
                        if (videoId == null) unresolved++ else rows.add(
                            PlaylistTrackEntity(
                                playlistId = playlistId,
                                videoId = videoId,
                                title = track.title,
                                artist = track.allArtists.ifBlank { track.artist },
                                thumbnailUrl = thumbnail,
                                recordingLanguage = language
                            )
                        )
                    }
                    if (batchFailed) break
                    dao.updateSyncState(playlistId, "SYNCING", processed, total)
                    if (needsNetwork) delay(60)
                }
            }
            if (hitDeadline) return@withContext Result.retry()
            if (failures > 0 && runAttemptCount < 2) return@withContext Result.retry()
            val pending = total - processed
            val outcomes = SpotifyImportSummary(rows.size, 0, unavailable, unresolved, failures, pending, 0, verifiedEnd)
            ensureActive()
            // Allow updating a partially synced playlist if the new sync resolves strictly more tracks
            // cleanly with zero catalog failures, while still protecting existing playlists from shrinkage.
            val previousRemoteCount = dao.getTracksForPlaylistSync(playlistId).count { it.occurrence != 0 }
            val allowPartialUpgrade = verifiedEnd && failures == 0 && pending == 0 && rows.size > previousRemoteCount
            val ids = dao.replaceRemoteTracks(
                playlistId, tag, rows, parent.coverArtUrl,
                onlyIfEmpty = !(outcomes.safeToReconcile || allowPartialUpgrade)
            ) ?: return@withContext Result.failure()
            val imported = ids.count { it != -1L }
            val unchanged = ids.size - imported
            val staged = rows.size - ids.size
            val summary = outcomes.copy(imported = imported, unchanged = unchanged, staged = staged)
            check(summary.total == total)
            dao.updateSyncState(playlistId, summary.message(), processed, total)
            ObsidianLog.i("SpotifySyncWorker", "IMPORT_SUMMARY " + summary.message())
            source.delete()
            if (summary.complete) journal.delete()
            if (summary.complete) Result.success() else Result.failure()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ObsidianLog.w("SpotifySyncWorker", "Import interrupted (${e.javaClass.simpleName})")
            dao.updateSyncState(playlistId, "ERROR", processed, total)
            Result.failure()
        }
    }

}

internal fun isTransientMatchException(t: Throwable): Boolean =
    t is IOException ||
        t is org.json.JSONException ||
        t is TimeoutCancellationException ||
        t is java.util.concurrent.TimeoutException ||
        t is IllegalStateException

internal fun shouldPersistMissedTombstone(
    notYetMissed: Boolean,
    queriedNetwork: Boolean,
    batchHadTransientError: Boolean,
): Boolean = notYetMissed && queriedNetwork && !batchHadTransientError

internal class SpotifyMatchJournal(private val inputName: String) {
    val matches = mutableMapOf<String, String>()
    val missed = HashSet<String>()
    fun read(line: String) {
        val key = line.substringBefore(' ')
        val value = line.substringAfter(' ', "")
        if (value == "?$inputName") missed.add(key)
        else if (com.varun.obsidian.core.data.repository.AudioStreamRepository.isValidYouTubeVideoId(value)) {
            matches[key] = value
        }
    }
}

internal data class SpotifyImportSummary(
    val imported: Int, val unchanged: Int, val unavailable: Int, val unresolved: Int,
    val failed: Int, val pending: Int, val staged: Int, val verifiedEnd: Boolean
) {
    val total get() = imported + unchanged + unavailable + unresolved + failed + pending + staged
    val safeToReconcile get() = verifiedEnd && unresolved + failed + pending + staged == 0 &&
        (total == 0 || imported + unchanged > 0)
    val complete get() = verifiedEnd && unavailable + unresolved + failed + pending + staged == 0
    fun message() = buildString {
        append(if (complete) "Spotify synced" else "Spotify incomplete")
        append(" · $imported imported · $unchanged unchanged · $unavailable unavailable")
        append(" · $unresolved unresolved · $failed failed")
        if (staged > 0) append(" · $staged verified but held to protect the previous playlist")
        if (pending > 0) append(" · $pending pending")
        if (!verifiedEnd) append(" · source total unconfirmed")
        if (!complete) append(". Tap sync to retry.")
    }
}
