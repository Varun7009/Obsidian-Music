package com.varun.obsidian.features.home.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.varun.obsidian.features.home.data.local.model.HomeShelfEntity
import com.varun.obsidian.features.home.data.local.model.HomeShelfWithTracks
import com.varun.obsidian.features.home.data.local.model.HomeTrackEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface HomeDao {
    
    @Transaction
    @Query("SELECT * FROM home_shelves ORDER BY displayOrder ASC")
    fun getHomeShelves(): Flow<List<HomeShelfWithTracks>>

    @Transaction
    @Query("SELECT * FROM home_shelves ORDER BY displayOrder ASC")
    suspend fun getAllHomeShelvesOnce(): List<HomeShelfWithTracks>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertShelves(shelves: List<HomeShelfEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTracks(tracks: List<HomeTrackEntity>)

    @Query("DELETE FROM home_shelves")
    suspend fun clearShelves()

    @Query("DELETE FROM home_tracks")
    suspend fun clearTracks()

    @Transaction
    suspend fun replaceHomeData(shelves: List<HomeShelfEntity>, tracks: List<HomeTrackEntity>) {
        clearShelves()
        clearTracks()
        insertShelves(shelves)
        insertTracks(tracks)
    }
}
