package com.varun.obsidian.core.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val isLikedSongs: Boolean = false,
    val isDownloadFolder: Boolean = false,
    val coverArtUrl: String? = null,
    val trackCount: Int = 0,
    val spotifyPlaylistId: String? = null,
    val syncState: String = "IDLE",
    val syncProgress: Int = 0,
    val syncTotal: Int = 0,
    val lastPlayedTimestamp: Long = 0,
    val customCoverUri: String? = null,
    // True once the user arranged songs by hand. Source syncs then keep that order and
    // add new songs at the end instead of restoring the provider's order.
    @androidx.room.ColumnInfo(defaultValue = "0") val customOrder: Boolean = false,
    // Set by "Use Spotify/YouTube Music order". The next successful source sync restores the
    // provider's order and clears both flags; until then the custom order stays.
    @androidx.room.ColumnInfo(defaultValue = "0") val restoreSourceOrderPending: Boolean = false
) {
    internal fun canSyncSource(): Boolean {
        val tag = spotifyPlaylistId ?: return false
        return !isLikedSongs && !isDownloadFolder && (tag.startsWith("yt:") ||
            tag.removePrefix("spotify:album:").let { it.length == 22 && it.all(Char::isLetterOrDigit) })
    }
}

@Entity(
    tableName = "playlist_tracks",
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index("playlistId"),
        Index(value = ["playlistId", "videoId", "occurrence"], unique = true)
    ]
)
data class PlaylistTrackEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val playlistId: Long,
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String,
    val timestamp: Long = System.currentTimeMillis(),
    // Legacy rows use -1 until first reconciliation. Zero is local. Positive ordinals belong to source rows.
    @androidx.room.ColumnInfo(defaultValue = "0") val occurrence: Int = 0,
    @androidx.room.ColumnInfo(defaultValue = "2147483647") val sourcePosition: Int = Int.MAX_VALUE,
    val recordingLanguage: String? = null
)
