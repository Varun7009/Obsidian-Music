package com.varun.obsidian.core.data.local

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("ALTER TABLE playlists ADD COLUMN lastPlayedTimestamp INTEGER NOT NULL DEFAULT 0")
    }
}

val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("ALTER TABLE playlists ADD COLUMN isDownloadFolder INTEGER NOT NULL DEFAULT 0")
        database.execSQL("""
            CREATE TABLE IF NOT EXISTS `downloads` (
                `videoId` TEXT NOT NULL,
                `title` TEXT NOT NULL,
                `artist` TEXT NOT NULL,
                `thumbnailUrl` TEXT NOT NULL,
                `localFilePath` TEXT,
                `progress` REAL NOT NULL,
                `status` TEXT NOT NULL,
                `addedAt` INTEGER NOT NULL,
                PRIMARY KEY(`videoId`)
            )
        """        .trimIndent())
    }
}

val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("""
            CREATE TABLE IF NOT EXISTS `search_history` (
                `videoId` TEXT NOT NULL,
                `title` TEXT NOT NULL,
                `uploader` TEXT NOT NULL,
                `thumbnailUrl` TEXT NOT NULL,
                `timestampMs` INTEGER NOT NULL,
                PRIMARY KEY(`videoId`)
            )
        """        .trimIndent())
    }
}

val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("ALTER TABLE playlists ADD COLUMN customCoverUri TEXT DEFAULT NULL")
    }
}

// v9: the former standalone home cache database ("home_database") is merged into the
// main store. These tables are a pure cache (fully refreshed on each Home sync), so a
// CREATE IF NOT EXISTS is the complete, safe migration — no user-authored data.
val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("""
            CREATE TABLE IF NOT EXISTS `home_shelves` (
                `id` TEXT NOT NULL,
                `title` TEXT NOT NULL,
                `displayOrder` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
        """.trimIndent())
        database.execSQL("""
            CREATE TABLE IF NOT EXISTS `home_tracks` (
                `videoId` TEXT NOT NULL,
                `shelfId` TEXT NOT NULL,
                `title` TEXT NOT NULL,
                `artist` TEXT NOT NULL,
                `thumbnailUrl` TEXT NOT NULL,
                `durationSeconds` INTEGER NOT NULL,
                `isOfficial` INTEGER NOT NULL,
                `type` TEXT NOT NULL,
                `displayOrder` INTEGER NOT NULL,
                PRIMARY KEY(`videoId`, `shelfId`)
            )
        """        .trimIndent())
    }
}

val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("DROP INDEX IF EXISTS `index_playlist_tracks_playlistId_videoId`")
        database.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_tracks_playlistId_videoId` ON `playlist_tracks` (`playlistId`, `videoId`)")
    }
}

/**
 * v10 → v12 — consolidated upgrade to the current schema.
 *
 *  1. Spotify data-engine tables (`tracks`, `playlist_track_cross_ref`) created when absent.
 *  2. Cleanup of the (since reverted) playlist-import overhaul leftovers:
 *     `import_jobs` / `import_records` tables and the `playlists.youtubePlaylistId` /
 *     `playlist_tracks.sourcePosition` columns, dropped only when actually present
 *     (SQLite has no `ALTER TABLE ... DROP COLUMN IF EXISTS`, so presence is probed
 *     via PRAGMA table_info).
 *  3. `playlist_tracks (playlistId, videoId)` is normalized to the UNIQUE index the
 *     current entity declares — OnConflictStrategy.IGNORE inserts rely on it for
 *     idempotency. Duplicate rows that accumulated under the old non-unique index
 *     (MIGRATION_9_10) are de-duplicated first (keeping the earliest added row),
 *     otherwise CREATE UNIQUE INDEX would fail the whole migration.
 *
 * User data (playlists, tracks, liked songs, history, downloads) is fully preserved.
 */
val MIGRATION_10_12 = object : Migration(10, 12) {
    override fun migrate(database: SupportSQLiteDatabase) {
        // 1. Spotify data-engine tables.
        database.execSQL("""
            CREATE TABLE IF NOT EXISTS `tracks` (
                `id` TEXT NOT NULL,
                `title` TEXT NOT NULL,
                `artist` TEXT NOT NULL,
                `thumbnailUrl` TEXT NOT NULL,
                `spotifyTrackId` TEXT,
                `videoId` TEXT,
                PRIMARY KEY(`id`)
            )
        """.trimIndent())
        database.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_tracks_spotifyTrackId` ON `tracks` (`spotifyTrackId`)")
        database.execSQL("""
            CREATE TABLE IF NOT EXISTS `playlist_track_cross_ref` (
                `playlistId` INTEGER NOT NULL,
                `trackId` TEXT NOT NULL,
                `orderIndex` INTEGER NOT NULL,
                PRIMARY KEY(`playlistId`, `trackId`),
                FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`) ON DELETE CASCADE,
                FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) ON DELETE CASCADE
            )
        """.trimIndent())
        database.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_track_cross_ref_playlistId` ON `playlist_track_cross_ref` (`playlistId`)")
        database.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_track_cross_ref_trackId` ON `playlist_track_cross_ref` (`trackId`)")

        // 2. Overhaul leftovers — dropped only when present.
        database.execSQL("DROP TABLE IF EXISTS `import_jobs`")
        database.execSQL("DROP TABLE IF EXISTS `import_records`")
        database.execSQL("DROP INDEX IF EXISTS `index_import_records_sourceType_sourcePlaylistId_state`")

        val playlistColumns = mutableListOf<String>()
        database.query("PRAGMA table_info(`playlists`)").use { cursor ->
            while (cursor.moveToNext()) playlistColumns.add(cursor.getString(1))
        }
        if ("youtubePlaylistId" in playlistColumns) {
            database.execSQL("ALTER TABLE `playlists` DROP COLUMN `youtubePlaylistId`")
        }

        val playlistTrackColumns = mutableListOf<String>()
        database.query("PRAGMA table_info(`playlist_tracks`)").use { cursor ->
            while (cursor.moveToNext()) playlistTrackColumns.add(cursor.getString(1))
        }
        if ("sourcePosition" in playlistTrackColumns) {
            database.execSQL("ALTER TABLE `playlist_tracks` DROP COLUMN `sourcePosition`")
        }

        // 3. De-duplicate (playlistId, videoId) — keep the FIRST row by (timestamp, id) —
        // then recreate the composite index as UNIQUE.
        database.execSQL("""
            DELETE FROM `playlist_tracks` WHERE `id` IN (
                SELECT pt.`id` FROM `playlist_tracks` pt
                JOIN (
                    SELECT `playlistId`, `videoId`, MIN(`timestamp` * 100000 + `id`) AS keepKey
                    FROM `playlist_tracks`
                    GROUP BY `playlistId`, `videoId`
                ) d ON pt.`playlistId` = d.`playlistId` AND pt.`videoId` = d.`videoId`
                WHERE (pt.`timestamp` * 100000 + pt.`id`) > d.keepKey
            )
        """.trimIndent())
        database.execSQL("DROP INDEX IF EXISTS `index_playlist_tracks_playlistId_videoId`")
        database.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_playlist_tracks_playlistId_videoId` ON `playlist_tracks` (`playlistId`, `videoId`)")
    }
}

val MIGRATION_12_13 = object : Migration(12, 13) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("ALTER TABLE `downloads` ADD COLUMN `localArtworkPath` TEXT DEFAULT NULL")
    }
}

val MIGRATION_13_14 = object : Migration(13, 14) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("ALTER TABLE `home_shelves` ADD COLUMN `subtitle` TEXT NOT NULL DEFAULT ''")
        database.execSQL("ALTER TABLE `home_tracks` ADD COLUMN `browseId` TEXT DEFAULT NULL")
    }
}

val MIGRATION_14_15 = object : Migration(14, 15) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("ALTER TABLE playlist_tracks ADD COLUMN occurrence INTEGER NOT NULL DEFAULT 0")
        database.execSQL("ALTER TABLE playlist_tracks ADD COLUMN sourcePosition INTEGER NOT NULL DEFAULT 2147483647")
        database.execSQL("ALTER TABLE playlist_tracks ADD COLUMN recordingLanguage TEXT")
        // v14 did not record ownership. Classify uncertain rows only after a verified source refresh.
        database.execSQL("""
            UPDATE playlist_tracks SET occurrence = -1
            WHERE playlistId IN (
                SELECT id FROM playlists WHERE isLikedSongs = 0 AND isDownloadFolder = 0
                AND spotifyPlaylistId IS NOT NULL AND spotifyPlaylistId NOT LIKE 'artist:%'
            ) AND videoId NOT LIKE 'content:%' AND videoId NOT LIKE 'file:%'
              AND videoId NOT LIKE '/%' AND videoId NOT LIKE 'local:%'
        """.trimIndent())
        database.execSQL("DROP INDEX IF EXISTS index_playlist_tracks_playlistId_videoId")
        database.execSQL("CREATE UNIQUE INDEX index_playlist_tracks_playlistId_videoId_occurrence ON playlist_tracks (playlistId, videoId, occurrence)")
    }
}

val MIGRATION_15_16 = object : Migration(15, 16) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("ALTER TABLE search_history ADD COLUMN type TEXT NOT NULL DEFAULT 'song'")
        database.execSQL("ALTER TABLE search_history ADD COLUMN views INTEGER NOT NULL DEFAULT 0")
        database.execSQL("ALTER TABLE search_history ADD COLUMN durationSeconds INTEGER NOT NULL DEFAULT 0")
        database.execSQL("ALTER TABLE search_history ADD COLUMN albumId TEXT")
        database.execSQL("ALTER TABLE search_history ADD COLUMN artistId TEXT")
        database.execSQL("ALTER TABLE search_history ADD COLUMN isExplicit INTEGER")
    }
}

val MIGRATION_16_17 = object : Migration(16, 17) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("ALTER TABLE playlists ADD COLUMN customOrder INTEGER NOT NULL DEFAULT 0")
        database.execSQL("ALTER TABLE playlists ADD COLUMN restoreSourceOrderPending INTEGER NOT NULL DEFAULT 0")
    }
}

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideAppDatabase(@ApplicationContext context: Context): AppDatabase {
        return Room.databaseBuilder(
            context,
            AppDatabase::class.java,
            "obsidian_db"
        )
        .addMigrations(MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17)
        // DATA PROTECTION: versions 1-3 are pre-release builds with no real user data.
        // v11 is a broken intermediate state (identity-hash mismatch) — safe to wipe
        // because the import tables it contained were brand-new and empty.
        .fallbackToDestructiveMigrationFrom(1, 2, 3, 11)
        .build()
    }

    @Provides
    fun provideHistoryDao(appDatabase: AppDatabase): HistoryDao {
        return appDatabase.historyDao()
    }

    @Provides
    fun providePlaylistDao(appDatabase: AppDatabase): PlaylistDao {
        return appDatabase.playlistDao()
    }

    @Provides
    fun provideDownloadDao(appDatabase: AppDatabase): DownloadDao {
        return appDatabase.downloadDao()
    }

    @Provides
    fun provideSearchHistoryDao(appDatabase: AppDatabase): SearchHistoryDao {
        return appDatabase.searchHistoryDao()
    }

    @Provides
    fun provideHomeDao(appDatabase: AppDatabase): com.varun.obsidian.features.home.data.local.HomeDao {
        return appDatabase.homeDao()
    }
}
