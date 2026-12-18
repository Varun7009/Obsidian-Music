package com.varun.obsidian.core.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class DownloadState {
    PENDING, DOWNLOADING, COMPLETED, FAILED
}

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey val videoId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String,
    val localArtworkPath: String? = null,
    val localFilePath: String? = null,
    val progress: Float = 0f,
    val status: String = DownloadState.PENDING.name,
    val addedAt: Long = System.currentTimeMillis()
)
