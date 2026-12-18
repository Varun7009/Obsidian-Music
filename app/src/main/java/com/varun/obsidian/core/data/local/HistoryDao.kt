package com.varun.obsidian.core.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface HistoryDao {
    @Query("SELECT * FROM history ORDER BY timestampMs DESC LIMIT :limit")
    fun getRecentHistory(limit: Int = 50): Flow<List<HistoryEntity>>

    @Query("SELECT * FROM history ORDER BY timestampMs DESC")
    suspend fun getAllHistory(): List<HistoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(history: List<HistoryEntity>)

    @Query("SELECT * FROM history WHERE videoId = :videoId LIMIT 1")
    suspend fun getTrackById(videoId: String): HistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdate(historyEntity: HistoryEntity)

    @Transaction
    suspend fun recordPlay(entry: HistoryEntity, previousId: String?) {
        insertOrUpdate(entry)
        if (previousId != null && previousId != entry.videoId) deleteTrack(previousId)
    }

    @Query("DELETE FROM history WHERE videoId = :videoId")
    suspend fun deleteTrack(videoId: String)

    @Query("SELECT SUM(playCount) FROM history")
    fun getTotalPlayedCount(): Flow<Int?>

    // Used for Centroid logic: get most played artists
    @Query("SELECT uploader FROM history GROUP BY uploader ORDER BY SUM(playCount) DESC LIMIT :limit")
    suspend fun getTopArtists(limit: Int = 5): List<String>

    @Query("DELETE FROM history")
    suspend fun clearHistory()
}
