package com.varun.obsidian.core.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.varun.obsidian.core.music.SearchResult

@Entity(tableName = "search_history")
data class SearchHistoryEntity(
    @PrimaryKey
    val videoId: String,
    val title: String,
    val uploader: String,
    val thumbnailUrl: String,
    val timestampMs: Long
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
        fun fromSearchResult(result: SearchResult, timestampMs: Long): SearchHistoryEntity {
            return SearchHistoryEntity(
                videoId = result.videoId,
                title = result.title,
                uploader = result.uploader,
                thumbnailUrl = result.thumbnailUrl,
                timestampMs = timestampMs
            )
        }
    }
}
