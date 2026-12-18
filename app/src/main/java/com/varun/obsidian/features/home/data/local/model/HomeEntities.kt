package com.varun.obsidian.features.home.data.local.model

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Relation
import androidx.room.Embedded
import com.varun.obsidian.features.home.domain.model.HomeShelf
import com.varun.obsidian.features.home.domain.model.HomeTrack

@Entity(tableName = "home_shelves")
data class HomeShelfEntity(
    @PrimaryKey val id: String,
    val title: String,
    val subtitle: String = "",
    val displayOrder: Int
) {
    fun toDomainModel(tracks: List<HomeTrackEntity>) = HomeShelf(
        id = id,
        title = title,
        tracks = tracks.map { it.toDomainModel() },
        subtitle = subtitle
    )
}

@Entity(tableName = "home_tracks", primaryKeys = ["videoId", "shelfId"])
data class HomeTrackEntity(
    val videoId: String,
    val shelfId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String,
    val durationSeconds: Int,
    val isOfficial: Boolean,
    val type: String,
    val browseId: String? = null,
    val displayOrder: Int
) {
    fun toDomainModel() = HomeTrack(
        videoId = videoId,
        title = title,
        artist = artist,
        thumbnailUrl = thumbnailUrl,
        durationSeconds = durationSeconds,
        isOfficial = isOfficial,
        type = type,
        browseId = browseId
    )
}

data class HomeShelfWithTracks(
    @Embedded val shelf: HomeShelfEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "shelfId"
    )
    val tracks: List<HomeTrackEntity>
) {
    fun toDomainModel() = shelf.toDomainModel(tracks.sortedBy { it.displayOrder })
}

// Extension to map from Domain to Entity
fun HomeShelf.toEntity(displayOrder: Int) = HomeShelfEntity(
    id = id,
    title = title,
    subtitle = subtitle,
    displayOrder = displayOrder
)

fun HomeTrack.toEntity(shelfId: String, displayOrder: Int) = HomeTrackEntity(
    videoId = videoId,
    shelfId = shelfId,
    title = title,
    artist = artist,
    thumbnailUrl = thumbnailUrl,
    durationSeconds = durationSeconds,
    isOfficial = isOfficial,
    type = type,
    browseId = browseId,
    displayOrder = displayOrder
)
