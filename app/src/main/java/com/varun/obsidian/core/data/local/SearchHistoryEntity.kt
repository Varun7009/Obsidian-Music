package com.varun.obsidian.core.data.local

import androidx.room.ColumnInfo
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
    val timestampMs: Long,
    @ColumnInfo(defaultValue = "'song'")
    val type: String = "song",
    @ColumnInfo(defaultValue = "0")
    val views: Long = 0L,
    @ColumnInfo(defaultValue = "0")
    val durationSeconds: Int = 0,
    val albumId: String? = null,
    val artistId: String? = null,
    val isExplicit: Boolean? = null
) {
    fun toSearchResult(): SearchResult {
        return SearchResult(
            videoId = videoId,
            title = title,
            uploader = uploader,
            thumbnailUrl = thumbnailUrl,
            type = type,
            views = views,
            durationSeconds = durationSeconds,
            albumId = albumId,
            artistId = artistId,
            isExplicit = isExplicit
        )
    }

    companion object {
        fun fromSearchResult(result: SearchResult, timestampMs: Long): SearchHistoryEntity {
            return SearchHistoryEntity(
                videoId = result.videoId,
                title = result.title,
                uploader = result.uploader,
                thumbnailUrl = result.thumbnailUrl,
                timestampMs = timestampMs,
                type = result.type,
                views = result.views,
                durationSeconds = result.durationSeconds,
                albumId = result.albumId,
                artistId = result.artistId,
                isExplicit = result.isExplicit
            )
        }
    }
}
