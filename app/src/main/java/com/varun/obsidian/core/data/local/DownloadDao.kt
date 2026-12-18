package com.varun.obsidian.core.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

data class DownloadFolderCounts(val total: Int, val completed: Int, val running: Int) {
    val state: String get() = when {
        total == 0 -> "IDLE"
        running > 0 -> "SYNCING"
        completed == total -> "COMPLETED"
        else -> "ERROR"
    }
}

@Dao
interface DownloadDao {
    @Query("""
        SELECT COUNT(*) AS total,
            COUNT(CASE WHEN d.status = 'COMPLETED' AND LENGTH(TRIM(d.localFilePath)) > 0 THEN 1 END) AS completed,
            COUNT(CASE WHEN d.status IN ('PENDING', 'DOWNLOADING') THEN 1 END) AS running
        FROM playlist_tracks t LEFT JOIN downloads d ON d.videoId = t.videoId
        WHERE t.playlistId = :folderId
    """)
    suspend fun folderCounts(folderId: Long): DownloadFolderCounts

    @Query("SELECT * FROM downloads WHERE videoId IN (:ids)")
    suspend fun getDownloads(ids: List<String>): List<DownloadEntity>

    @Query("""
        SELECT t.videoId FROM playlist_tracks t JOIN downloads d ON d.videoId = t.videoId
        WHERE t.playlistId = :folderId AND d.status = 'DOWNLOADING'
    """)
    suspend fun activeTrackIds(folderId: Long): List<String>

    @Query("SELECT id FROM playlists WHERE isDownloadFolder = 1")
    suspend fun folderIds(): List<Long>

    @Query("SELECT * FROM downloads ORDER BY addedAt DESC")
    fun getAllDownloads(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads")
    suspend fun getAllDownloadsSync(): List<DownloadEntity>

    @Query("SELECT * FROM downloads WHERE videoId = :videoId")
    fun getDownload(videoId: String): Flow<DownloadEntity?>

    @Query("SELECT * FROM downloads WHERE videoId = :videoId LIMIT 1")
    suspend fun getDownloadSync(videoId: String): DownloadEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDownload(download: DownloadEntity)

    @Query("UPDATE downloads SET progress = :progress, status = :status WHERE videoId = :videoId")
    suspend fun updateProgress(videoId: String, progress: Float, status: String)

    @Query("UPDATE downloads SET localFilePath = :path, localArtworkPath = :artworkPath, status = 'COMPLETED', progress = 1.0 WHERE videoId = :videoId")
    suspend fun markCompleted(videoId: String, path: String, artworkPath: String?)

    @Query("UPDATE downloads SET localFilePath = :path, localArtworkPath = :artworkPath, title = :title, artist = :artist, thumbnailUrl = COALESCE(NULLIF(:thumbnailUrl, ''), thumbnailUrl), status = 'COMPLETED', progress = 1.0 WHERE videoId = :videoId")
    suspend fun markCompletedWithMetadata(
        videoId: String,
        path: String,
        artworkPath: String?,
        title: String,
        artist: String,
        thumbnailUrl: String,
    ): Int

    @Query("UPDATE downloads SET localArtworkPath = :artworkPath WHERE videoId = :videoId")
    suspend fun updateArtworkPath(videoId: String, artworkPath: String)

    @Query("UPDATE downloads SET status = 'FAILED', progress = 0 WHERE videoId = :videoId")
    suspend fun markFailed(videoId: String)

    @Query("UPDATE downloads SET status = 'FAILED', progress = 0 WHERE status IN ('PENDING', 'DOWNLOADING')")
    suspend fun resetInterruptedDownloads(): Int

    @Query("DELETE FROM downloads WHERE videoId = :videoId AND status = 'FAILED'")
    suspend fun deleteFailedDownload(videoId: String): Int

    @Query("""
        UPDATE playlists SET syncState = 'SYNCING',
            syncTotal = (SELECT COUNT(*) FROM playlist_tracks WHERE playlistId = :folderId),
            syncProgress = (SELECT COUNT(*) FROM playlist_tracks t JOIN downloads d ON d.videoId = t.videoId
                WHERE t.playlistId = :folderId AND d.status = 'COMPLETED' AND LENGTH(TRIM(d.localFilePath)) > 0)
        WHERE id = :folderId AND isDownloadFolder = 1 AND syncState != 'SYNCING'
    """)
    suspend fun beginTransfer(folderId: Long)

    @Query("DELETE FROM downloads WHERE videoId = :videoId")
    suspend fun deleteDownload(videoId: String)
}
