package com.varun.obsidian.features.discovery

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.varun.obsidian.features.home.domain.model.HomeTrack

internal const val DISCOVERY_MEMORY_RETENTION_MS = 30L * 24L * 60L * 60L * 1000L

/** Separate from play history so a short preview never counts as a full play. */
internal class DiscoveryMemory(context: Context) : SQLiteOpenHelper(context, "discover.db", null, 3) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE heard (id TEXT PRIMARY KEY, recording TEXT NOT NULL, seen_at INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_heard_seen_at ON heard(seen_at)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE heard ADD COLUMN seen_at INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 3) {
            db.execSQL("UPDATE heard SET seen_at = ? WHERE seen_at <= 0", arrayOf(System.currentTimeMillis()))
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_heard_seen_at ON heard(seen_at)")
        }
    }

    fun read(
        nowMs: Long = System.currentTimeMillis(),
        retentionMs: Long = DISCOVERY_MEMORY_RETENTION_MS,
    ): Pair<Set<String>, Set<String>> {
        val cutoff = (nowMs - retentionMs).coerceAtLeast(0L)
        writableDatabase.delete("heard", "seen_at <= 0 OR seen_at < ?", arrayOf(cutoff.toString()))
        val ids = hashSetOf<String>()
        val keys = hashSetOf<String>()
        readableDatabase.rawQuery(
            "SELECT id, recording FROM heard ORDER BY seen_at DESC LIMIT 2000",
            null,
        ).use {
            while (it.moveToNext()) {
                ids += it.getString(0)
                keys += it.getString(1)
            }
        }
        return ids to keys
    }

    fun record(track: HomeTrack, nowMs: Long = System.currentTimeMillis()) {
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO heard (id, recording, seen_at) VALUES (?, ?, ?)",
            arrayOf(track.videoId, recordingKey(track), nowMs),
        )
    }
}
