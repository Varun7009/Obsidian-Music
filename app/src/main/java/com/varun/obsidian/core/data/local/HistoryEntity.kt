package com.varun.obsidian.core.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.varun.obsidian.core.music.SearchResult

@Entity(tableName = "history")
data class HistoryEntity(
    @PrimaryKey
    val videoId: String,
    val title: String,
    val uploader: String,
    val thumbnailUrl: String,
    val timestampMs: Long,
    val timestampStr: String,
    val playCount: Int = 1,
    val lastSource: String = "home"
) {
    fun toSearchResult(): SearchResult {
        return SearchResult(
            videoId = videoId,
            title = title,
            uploader = uploader,
            thumbnailUrl = thumbnailUrl
        )
    }

    companion object {
        fun fromSearchResult(result: SearchResult, timestampMs: Long, timestampStr: String, playCount: Int = 1, source: String = "home"): HistoryEntity {
            return HistoryEntity(
                videoId = result.videoId,
                title = result.title,
                uploader = result.uploader,
                thumbnailUrl = result.thumbnailUrl,
                timestampMs = timestampMs,
                timestampStr = timestampStr,
                playCount = playCount,
                lastSource = source
            )
        }
    }
}
