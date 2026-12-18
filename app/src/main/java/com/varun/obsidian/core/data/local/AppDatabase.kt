package com.varun.obsidian.core.data.local

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        HistoryEntity::class,
        PlaylistEntity::class,
        PlaylistTrackEntity::class,
        TrackEntity::class,
        PlaylistTrackCrossRef::class,
        DownloadEntity::class,
        SearchHistoryEntity::class,
        // Merged from the former features/home/data/local AppDatabase ("home_database", v2).
        // The one-database-per-feature split caused a second Room instance, a second
        // connection pool, and a second destructive-migration surface. All app data now
        // lives in the single authoritative store below.
        com.varun.obsidian.features.home.data.local.model.HomeShelfEntity::class,
        com.varun.obsidian.features.home.data.local.model.HomeTrackEntity::class
    ],
    version = 15,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun historyDao(): HistoryDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun downloadDao(): DownloadDao
    abstract fun searchHistoryDao(): SearchHistoryDao
    abstract fun homeDao(): com.varun.obsidian.features.home.data.local.HomeDao
}
