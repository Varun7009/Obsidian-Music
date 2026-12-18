package com.varun.obsidian.features.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.varun.obsidian.core.data.HistoryItem
import com.varun.obsidian.core.data.HistoryRepository
import com.varun.obsidian.core.data.local.HistoryDao
import com.varun.obsidian.core.data.local.HistoryEntity
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.core.music.TrackLinks
import com.varun.obsidian.core.playback.PlaybackController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ArtistStat(
    val name: String,
    val totalPlays: Int,
    val trackCount: Int,
    val artworkUrl: String?
)

data class AlbumStat(
    val title: String,
    val artist: String,
    val totalPlays: Int,
    val trackCount: Int,
    val artworkUrl: String?,
    val albumId: String?,
    val videoId: String
)

data class HistoryStats(
    val totalMinutes: Long = 0,
    val totalPlays: Int = 0,
    val uniqueTracksCount: Int = 0,
    val topSong: HistoryEntity? = null,
    val topArtist: String? = null,
    val topArtistPlays: Int = 0,
    val topArtistArtworkUrl: String? = null,
    val topAlbum: String? = null,
    val topAlbumArtworkUrl: String? = null,
    val topAlbumArtist: String? = null,
    val topAlbumId: String? = null,
    val rankedSongs: List<HistoryEntity> = emptyList(),
    val rankedArtists: List<ArtistStat> = emptyList(),
    val rankedAlbums: List<AlbumStat> = emptyList()
)

@HiltViewModel
class HistoryViewModel @Inject constructor(
    private val historyRepository: HistoryRepository,
    private val historyDao: HistoryDao,
    private val playbackController: PlaybackController,
    private val musicService: MusicService
) : ViewModel() {

    val history: StateFlow<List<HistoryItem>> = historyRepository.history

    private val resolvedLinks = MutableStateFlow<Map<String, TrackLinks>>(emptyMap())

    init {
        viewModelScope.launch {
            historyDao.getRecentHistory(150).collect { list ->
                val topTracks = list.sortedByDescending { it.playCount }.take(15)
                topTracks.forEach { song ->
                    if (!resolvedLinks.value.containsKey(song.videoId)) {
                        launch(Dispatchers.IO) {
                            try {
                                val links = musicService.getTrackLinks(song.videoId)
                                if (links != null) {
                                    resolvedLinks.update { current -> current + (song.videoId to links) }
                                }
                            } catch (_: Exception) {}
                        }
                    }
                }
            }
        }
    }

    val stats: StateFlow<HistoryStats> = combine(
        historyDao.getRecentHistory(150),
        resolvedLinks
    ) { list, linksMap ->
        if (list.isEmpty()) return@combine HistoryStats()

        // 1. Minutes listened: sum of playCount * song duration (or average 210s)
        val totalSeconds = list.sumOf { entity ->
            val trackDuration = entity.toSearchResult().durationSeconds
            val sec = if (trackDuration > 0) trackDuration else 210
            sec.toLong() * entity.playCount
        }
        val totalMinutes = totalSeconds / 60
        val totalPlays = list.sumOf { it.playCount }
        val uniqueTracksCount = list.size

        // 2. Ranked songs
        val rankedSongs = list.sortedByDescending { it.playCount }
        val topSong = rankedSongs.firstOrNull()

        // 3. Ranked artists: aggregate plays across tracks by uploader
        val artistGroups = list.groupBy {
            it.uploader.replace(Regex("""(?i)\s*-\s*topic\b"""), "").trim()
        }.filterKeys { it.isNotBlank() }

        val rankedArtists = artistGroups.map { (artist, tracks) ->
            ArtistStat(
                name = artist,
                totalPlays = tracks.sumOf { it.playCount },
                trackCount = tracks.size,
                artworkUrl = tracks.firstOrNull()?.thumbnailUrl
            )
        }.sortedByDescending { it.totalPlays }

        val topArtistEntry = rankedArtists.firstOrNull()
        val topArtistName = topArtistEntry?.name
        val topArtistPlays = topArtistEntry?.totalPlays ?: 0
        val topArtistArtwork = topArtistEntry?.artworkUrl

        // 4. Ranked albums: aggregate tracks into actual albums
        val albumGroups = rankedSongs.groupBy { song ->
            val link = linksMap[song.videoId]
            val realAlbum = link?.albumName?.trim()
            if (!realAlbum.isNullOrBlank() && !realAlbum.equals("Unknown", ignoreCase = true)) {
                val cleanArtist = (link.artist.takeIf { it.isNotBlank() && it != "Unknown" } ?: song.uploader)
                    .replace(Regex("""(?i)\s*-\s*topic\b"""), "").trim()
                "album:${realAlbum.lowercase()}::${cleanArtist.lowercase()}"
            } else {
                val cleanTitle = song.title
                    .replace(Regex("""(?i)\s*[\(\[](official\s*(music\s*)?video|audio|remix|lyrics|4k|hq|visualizer)[\)\]]"""), "")
                    .replace(Regex("""(?i)\s*-\s*topic\b"""), "")
                    .trim()
                val cleanArtist = song.uploader.replace(Regex("""(?i)\s*-\s*topic\b"""), "").trim()
                "single:${cleanTitle.lowercase()}::${cleanArtist.lowercase()}"
            }
        }

        val rankedAlbums = albumGroups.map { (_, songsInAlbum) ->
            val firstSong = songsInAlbum.first()
            val link = linksMap[firstSong.videoId]
            val realAlbum = link?.albumName?.trim()
            val isRealAlbum = !realAlbum.isNullOrBlank() && !realAlbum.equals("Unknown", ignoreCase = true)

            val title = if (isRealAlbum) {
                realAlbum!!
            } else {
                val cleanTitle = firstSong.title
                    .replace(Regex("""(?i)\s*[\(\[](official\s*(music\s*)?video|audio|remix|lyrics|4k|hq|visualizer)[\)\]]"""), "")
                    .replace(Regex("""(?i)\s*-\s*topic\b"""), "")
                    .trim()
                "$cleanTitle - Single"
            }

            val artist = if (isRealAlbum && !link?.artist.isNullOrBlank() && link?.artist != "Unknown") {
                link!!.artist.replace(Regex("""(?i)\s*-\s*topic\b"""), "").trim()
            } else {
                firstSong.uploader.replace(Regex("""(?i)\s*-\s*topic\b"""), "").trim()
            }

            val albumId = link?.albumId?.takeIf { it.isNotBlank() }

            AlbumStat(
                title = title,
                artist = artist,
                totalPlays = songsInAlbum.sumOf { it.playCount },
                trackCount = songsInAlbum.size,
                artworkUrl = firstSong.thumbnailUrl,
                albumId = albumId,
                videoId = firstSong.videoId
            )
        }.sortedByDescending { it.totalPlays }

        val topAlbumStat = rankedAlbums.firstOrNull()

        HistoryStats(
            totalMinutes = totalMinutes,
            totalPlays = totalPlays,
            uniqueTracksCount = uniqueTracksCount,
            topSong = topSong,
            topArtist = topArtistName,
            topArtistPlays = topArtistPlays,
            topArtistArtworkUrl = topArtistArtwork,
            topAlbum = topAlbumStat?.title,
            topAlbumArtworkUrl = topAlbumStat?.artworkUrl,
            topAlbumArtist = topAlbumStat?.artist,
            topAlbumId = topAlbumStat?.albumId,
            rankedSongs = rankedSongs,
            rankedArtists = rankedArtists,
            rankedAlbums = rankedAlbums
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HistoryStats())

    fun playTrack(item: HistoryItem) {
        viewModelScope.launch {
            try {
                val mediaItem = musicService.buildMediaItem(item.result)
                playbackController.playTrack(mediaItem)
            } catch (_: Exception) {}
        }
    }

    fun playEntity(entity: HistoryEntity) {
        viewModelScope.launch {
            try {
                val mediaItem = musicService.buildMediaItem(entity.toSearchResult())
                playbackController.playTrack(mediaItem)
            } catch (_: Exception) {}
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            historyDao.clearHistory()
        }
    }

    fun removeTrack(videoId: String) {
        viewModelScope.launch {
            historyDao.deleteTrack(videoId)
        }
    }
}
