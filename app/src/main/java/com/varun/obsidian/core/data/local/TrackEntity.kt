package com.varun.obsidian.core.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "tracks",
    indices = [
        Index(value = ["spotifyTrackId"], unique = true)
    ]
)
data class TrackEntity(
    @PrimaryKey
    val id: String, // Can be youtube videoId or a generated UUID for Spotify fallback
    val title: String,
    val artist: String,
    val thumbnailUrl: String,
    val spotifyTrackId: String? = null,
    val videoId: String? = null // For linking back to YouTube streams
)
