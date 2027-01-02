package com.varun.obsidian.core.data.repository

import com.varun.obsidian.core.utils.ObsidianLog
import com.varun.obsidian.core.data.local.PlaylistDao
import com.varun.obsidian.core.data.local.PlaylistEntity
import com.varun.obsidian.core.data.local.PlaylistTrackEntity
import com.varun.obsidian.core.music.SearchResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import com.varun.obsidian.core.music.MusicService

@Singleton
class PlaylistRepository @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    private val playlistDao: PlaylistDao,
    private val youTubePlaylistRepository: Provider<YouTubePlaylistRepository>,
    private val musicService: Provider<MusicService>
) {
    val allPlaylists: Flow<List<PlaylistEntity>> = playlistDao.getAllPlaylists()
    val onlinePlaylists: Flow<List<PlaylistEntity>> = playlistDao.getOnlinePlaylists()
    val localPlaylists: Flow<List<PlaylistEntity>> = playlistDao.getLocalPlaylists()
    
    val likedVideoIds: Flow<Set<String>> = combine(
        playlistDao.getLikedVideoIds(),
        playlistDao.getSavedExternalPlaylistIds()
    ) { trackIds, externalIds ->
        val set = trackIds.toMutableSet()
        for (tag in externalIds) {
            if (tag.startsWith("yt:")) {
                val clean = tag.removePrefix("yt:")
                set.add(clean)
                set.add("VL$clean")
            } else if (tag.startsWith("album:")) {
                val clean = tag.removePrefix("album:")
                set.add(clean)
            }
        }
        set
    }.distinctUntilChanged()

    suspend fun createPlaylist(name: String): Long {
        return withContext(Dispatchers.IO) {
            val cleanName = name.trim()
            if (cleanName.isBlank()) return@withContext -1L
            val existing = playlistDao.getPlaylistByName(cleanName)
            if (existing != null) {
                ObsidianLog.d("PlaylistRepository", "Playlist '$cleanName' already exists (id=${existing.id}), reusing")
                return@withContext existing.id
            }
            val entity = PlaylistEntity(name = cleanName, isLikedSongs = false)
            playlistDao.insertPlaylist(entity)
        }
    }

    /**
     * Imports local audio tracks into a local-only playlist atomically inside a single database
     * transaction so the playlist never momentarily appears in Online collections or collides
     * with an existing online playlist sharing the folder's name.
     */
    suspend fun importLocalPlaylist(folderName: String, tracks: List<SearchResult>): Long {
        return withContext(Dispatchers.IO) {
            val cleanName = folderName.trim().ifBlank { "Local Folder" }
            val existingLocal = playlistDao.getLocalPlaylistByName(cleanName)
                ?: playlistDao.getLocalPlaylistByName("$cleanName (Local)")
            val newEntity = if (existingLocal == null) {
                val uniqueName = resolveUniquePlaylistName(playlistDao, cleanName, "Local")
                PlaylistEntity(name = uniqueName, isLikedSongs = false, isDownloadFolder = false)
            } else null
            val entities = tracks.distinctBy { it.videoId }.map { track ->
                PlaylistTrackEntity(
                    playlistId = existingLocal?.id ?: 0L,
                    videoId = track.videoId,
                    title = track.title,
                    artist = track.uploader,
                    thumbnailUrl = track.thumbnailUrl, recordingLanguage = track.recordingLanguage
                )
            }
            playlistDao.upsertLocalPlaylistWithTracks(
                existingPlaylistId = existingLocal?.id,
                newPlaylist = newEntity,
                tracks = entities
            )
        }
    }

    suspend fun getPlaylistByName(name: String): PlaylistEntity? {
        return withContext(Dispatchers.IO) {
            playlistDao.getPlaylistByName(name.trim())
        }
    }

    suspend fun canCreatePlaylist(name: String): Boolean {
        return withContext(Dispatchers.IO) {
            val clean = name.trim()
            if (clean.isBlank()) return@withContext false
            playlistDao.getPlaylistByName(clean) == null
        }
    }

    suspend fun canRenamePlaylist(playlistId: Long, newName: String): Boolean {
        return withContext(Dispatchers.IO) {
            val clean = newName.trim()
            if (clean.isBlank()) return@withContext false
            playlistDao.getOtherPlaylistByName(clean, playlistId) == null
        }
    }

    suspend fun ensureLikedSongsPlaylist(): Long {
        return withContext(Dispatchers.IO) {
            val id = playlistDao.ensureLikedSongs()
            playlistDao.cleanInvalidLikedTracks(id)
            id
        }
    }

    suspend fun addTrackToPlaylist(playlistId: Long, track: SearchResult): Boolean {
        return withContext(Dispatchers.IO) {
            if (track.type in setOf("artist", "playlist", "album") ||
                (!isLocalTrackId(track.videoId) && !AudioStreamRepository.isValidYouTubeVideoId(track.videoId))
            ) return@withContext false
            val entity = PlaylistTrackEntity(
                playlistId = playlistId,
                videoId = track.videoId,
                title = track.title,
                artist = track.uploader,
                thumbnailUrl = track.thumbnailUrl, recordingLanguage = track.recordingLanguage
            )
            if (playlistDao.insertTrack(entity) == -1L) return@withContext false
            playlistDao.updateTrackCount(playlistId)
            refreshCoverArt(playlistId)
            return@withContext true
        }
    }

    suspend fun deletePlaylist(playlistId: Long) {
        withContext(Dispatchers.IO) {
            val playlist = playlistDao.getPlaylistByIdSync(playlistId) ?: return@withContext
            check(!playlist.isLikedSongs && !playlist.isDownloadFolder)
            // Room cascades the row deletion to tracks. Only clean the cover after commit.
            if (playlist.spotifyPlaylistId?.startsWith("yt:") == true) {
                youTubePlaylistRepository.get().removeFromLibrary(playlist)
            } else {
                playlistDao.deletePlaylist(playlistId)
            }
            deleteOwnedCover(context.filesDir, playlistId, playlist.customCoverUri)
            ObsidianLog.i("PlaylistRepository", "Deleted playlist id=$playlistId")
        }
    }

    suspend fun renamePlaylist(playlistId: Long, newName: String): Boolean {
        return withContext(Dispatchers.IO) {
            val cleanName = newName.trim()
            if (cleanName.isBlank()) return@withContext false
            val playlist = playlistDao.getPlaylistByIdSync(playlistId) ?: return@withContext false
            val collision = if (playlist.isDownloadFolder) {
                playlistDao.getOtherDownloadFolderByName(cleanName, playlistId)
            } else {
                playlistDao.getOtherPlaylistByName(cleanName, playlistId)
            }
            if (collision != null) {
                ObsidianLog.w("PlaylistRepository", "Cannot rename to '$cleanName', already taken by id=${collision.id}")
                return@withContext false
            }
            playlistDao.renamePlaylist(playlistId, cleanName)
            if (playlist.isDownloadFolder && playlist.name != cleanName) {
                DownloadRepository.instance?.onDownloadFolderRenamed(playlistId, playlist.name, cleanName)
            }
            return@withContext true
        }
    }

    suspend fun updatePlaylistDetails(playlistId: Long, newName: String, customCoverUri: String?): Boolean {
        return withContext(Dispatchers.IO) {
            val cleanName = newName.trim()
            if (cleanName.isBlank()) return@withContext false
            val playlist = playlistDao.getPlaylistByIdSync(playlistId) ?: return@withContext false
            val collision = if (playlist.isDownloadFolder) {
                playlistDao.getOtherDownloadFolderByName(cleanName, playlistId)
            } else {
                playlistDao.getOtherPlaylistByName(cleanName, playlistId)
            }
            if (collision != null) {
                ObsidianLog.w("PlaylistRepository", "Cannot update name to '$cleanName', already taken by id=${collision.id}")
                return@withContext false
            }
            playlistDao.updatePlaylistDetails(playlistId, cleanName, customCoverUri)
            if (playlist.isDownloadFolder && playlist.name != cleanName) {
                DownloadRepository.instance?.onDownloadFolderRenamed(playlistId, playlist.name, cleanName)
            }
            return@withContext true
        }
    }

    suspend fun resetPlaylistCover(playlistId: Long) {
        withContext(Dispatchers.IO) {
            val current = playlistDao.getPlaylistByIdSync(playlistId)
            playlistDao.updateCustomCoverUri(playlistId, null)
            deleteOwnedCover(context.filesDir, playlistId, current?.customCoverUri)
        }
    }

    suspend fun reorderTracks(playlistId: Long, orderedRowIds: List<Long>) {
        withContext(Dispatchers.IO) {
            if (playlistDao.reorderTracks(playlistId, orderedRowIds)) {
                // The generated cover is built from the first tracks, so it follows the new order.
                refreshCoverArt(playlistId)
            }
        }
    }

    /**
     * Marks the hand-made order to be dropped by the next successful source sync. The order is
     * not touched here, so it survives a sync that fails, is cancelled or happens offline.
     */
    suspend fun requestSourceOrderRestore(playlistId: Long) {
        withContext(Dispatchers.IO) { playlistDao.requestSourceOrderRestore(playlistId) }
    }

    suspend fun removeTrackFromPlaylist(playlistId: Long, videoId: String, occurrenceId: Long? = null) {
        withContext(Dispatchers.IO) {
            playlistDao.removeTrack(playlistId, videoId, occurrenceId)
            playlistDao.updateTrackCount(playlistId)
            refreshCoverArt(playlistId)
        }
    }

    suspend fun likeTrack(track: SearchResult) {
        val cleanVideoId = track.videoId.trim()
        val isPlaylist = track.type == "playlist" || (cleanVideoId.length != 11 && (cleanVideoId.startsWith("VL") || cleanVideoId.startsWith("PL")))
        val isAlbum = track.type == "album" || (cleanVideoId.length != 11 && (cleanVideoId.startsWith("MPRE") || cleanVideoId.startsWith("OLAK")))

        if (isPlaylist) {
            likePlaylist(track)
            return
        }
        if (isAlbum) {
            likeAlbum(track)
            return
        }

        withContext(Dispatchers.IO) {
            val likedPlaylistId = ensureLikedSongsPlaylist()
            addTrackToPlaylist(likedPlaylistId, track)
        }
    }

    suspend fun unlikeTrack(videoId: String, type: String? = null) {
        val cleanVideoId = videoId.trim()
        val isPlaylist = type == "playlist" || (cleanVideoId.length != 11 && (cleanVideoId.startsWith("VL") || cleanVideoId.startsWith("PL")))
        val isAlbum = type == "album" || (cleanVideoId.length != 11 && (cleanVideoId.startsWith("MPRE") || cleanVideoId.startsWith("OLAK")))

        if (isPlaylist) {
            unlikePlaylist(cleanVideoId)
            return
        }
        if (isAlbum) {
            unlikeAlbum(cleanVideoId)
            return
        }

        withContext(Dispatchers.IO) {
            val likedPlaylistId = ensureLikedSongsPlaylist()
            removeTrackFromPlaylist(likedPlaylistId, cleanVideoId)
        }
    }

    suspend fun likePlaylist(track: SearchResult) {
        withContext(Dispatchers.IO) {
            val rawId = track.videoId.trim()
            val cleanId = rawId.removePrefix("VL")
            if (YouTubePlaylistRepository.isSystemNonMusicPlaylist(cleanId, track.title)) {
                ObsidianLog.i("PlaylistRepository", "Skipped non-music system playlist '$cleanId' (${track.title})")
                return@withContext
            }
            val ytTag = "yt:$cleanId"

            val existing = playlistDao.getPlaylistBySpotifyId(ytTag)
            if (existing != null) {
                ObsidianLog.d("PlaylistRepository", "Playlist '$cleanId' already in library (id=${existing.id})")
                return@withContext
            }

            try {
                youTubePlaylistRepository.get().importPlaylist(cleanId)
                ObsidianLog.i("PlaylistRepository", "Successfully liked & imported playlist '$cleanId' into Library")
            } catch (e: Exception) {
                ObsidianLog.w("PlaylistRepository", "Failed to import liked playlist '$cleanId': ${e.message}")
            }
        }
    }

    suspend fun unlikePlaylist(videoId: String) {
        withContext(Dispatchers.IO) {
            val cleanId = videoId.trim().removePrefix("VL")
            val ytTag = "yt:$cleanId"
            val existing = playlistDao.getPlaylistBySpotifyId(ytTag)
            if (existing != null) {
                deletePlaylist(existing.id)
                ObsidianLog.i("PlaylistRepository", "Unliked playlist '$cleanId' (deleted playlist id=${existing.id})")
            }
        }
    }

    suspend fun likeAlbum(track: SearchResult) {
        withContext(Dispatchers.IO) {
            val albumId = track.videoId.trim()
            val albumTag = "album:$albumId"

            val existing = playlistDao.getPlaylistBySpotifyId(albumTag)
            if (existing != null) {
                ObsidianLog.d("PlaylistRepository", "Album '$albumId' already in library (id=${existing.id})")
                return@withContext
            }

            try {
                val folderDetails = musicService.get().getFolder(albumId)
                val albumTitle = folderDetails?.title?.takeIf { it.isNotBlank() } ?: track.title
                val coverArt = folderDetails?.thumbnailUrl?.takeIf { it.isNotBlank() } ?: track.thumbnailUrl
                val albumTracks = folderDetails?.tracks?.takeIf { it.isNotEmpty() } ?: error("Album unavailable")

                val playlistEntity = PlaylistEntity(
                    name = albumTitle,
                    isLikedSongs = false,
                    isDownloadFolder = false,
                    coverArtUrl = coverArt,
                    spotifyPlaylistId = albumTag,
                    lastPlayedTimestamp = System.currentTimeMillis()
                )
                val rows = albumTracks.map { item ->
                    PlaylistTrackEntity(
                        playlistId = 0, videoId = item.videoId, title = item.title,
                        artist = item.uploader.ifBlank { albumTitle },
                        thumbnailUrl = item.thumbnailUrl.ifBlank { coverArt }, recordingLanguage = item.recordingLanguage
                    )
                }
                val playlistId = playlistDao.commitRemotePlaylist(playlistEntity, null, rows)?.first ?: return@withContext
                ObsidianLog.i("PlaylistRepository", "Successfully liked & saved album '$albumId' ('$albumTitle', ${albumTracks.size} tracks) into Library (id=$playlistId)")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                ObsidianLog.w("PlaylistRepository", "Failed to import liked album '$albumId': ${e.message}")
            }
        }
    }

    suspend fun unlikeAlbum(videoId: String) {
        withContext(Dispatchers.IO) {
            val albumId = videoId.trim()
            val albumTag = "album:$albumId"
            val existing = playlistDao.getPlaylistBySpotifyId(albumTag)
            if (existing != null) {
                playlistDao.deletePlaylist(existing.id)
                ObsidianLog.i("PlaylistRepository", "Unliked album '$albumId' (deleted playlist id=${existing.id})")
            }
        }
    }

    // Expose tracks for a specific playlist
    fun getTracksForPlaylist(playlistId: Long): Flow<List<PlaylistTrackEntity>> {
        return playlistDao.getTracksForPlaylist(playlistId)
    }

    suspend fun getTracksForPlaylistSync(playlistId: Long): List<PlaylistTrackEntity> {
        return withContext(Dispatchers.IO) {
            playlistDao.getTracksForPlaylistSync(playlistId)
        }
    }

    fun getPlaylistById(playlistId: Long): Flow<PlaylistEntity?> {
        return playlistDao.getPlaylistById(playlistId)
    }
    
    suspend fun getPlaylistByIdSync(playlistId: Long): PlaylistEntity? {
        return withContext(Dispatchers.IO) {
            playlistDao.getPlaylistByIdSync(playlistId)
        }
    }
    
    suspend fun updateSyncState(playlistId: Long, state: String, progress: Int, total: Int) {
        withContext(Dispatchers.IO) {
            playlistDao.updateSyncState(playlistId, state, progress, total)
        }
    }
    
    suspend fun incrementSyncProgress(playlistId: Long) {
        withContext(Dispatchers.IO) {
            playlistDao.incrementSyncProgress(playlistId)
        }
    }

    private suspend fun refreshCoverArt(playlistId: Long) {
        val topThumbnails = playlistDao.getTopThumbnailsForPlaylist(playlistId)
        val joinedUrls = if (topThumbnails.isEmpty()) null else topThumbnails.joinToString(",")
        playlistDao.updateCoverArtUrl(playlistId, joinedUrls)
    }

    suspend fun updateLastPlayed(playlistId: Long, timestamp: Long) {
        withContext(Dispatchers.IO) {
            playlistDao.updateLastPlayed(playlistId, timestamp)
        }
    }

    suspend fun createArtistFavoritePlaylist(title: String, tracks: List<SearchResult>): Long {
        return withContext(Dispatchers.IO) {
            val cleanTitle = title.trim()
            if (cleanTitle.isBlank()) return@withContext -1L
            val artistTag = artistFavoriteTag(cleanTitle)
            val existing = playlistDao.getPlaylistBySpotifyId(artistTag)
            if (existing != null) return@withContext existing.id

            val uniqueName = resolveUniquePlaylistName(playlistDao, cleanTitle, "Artist")
            val newId = playlistDao.insertPlaylist(
                PlaylistEntity(
                    name = uniqueName,
                    isLikedSongs = false,
                    isDownloadFolder = false,
                    spotifyPlaylistId = artistTag
                )
            )
            for (track in tracks) {
                addTrackToPlaylist(newId, track)
            }
            newId
        }
    }

    suspend fun removeArtistFavoritePlaylist(playlistId: Long, title: String): Boolean {
        return withContext(Dispatchers.IO) {
            val target = playlistDao.getPlaylistByIdSync(playlistId)
            if (target == null || !isArtistFavoritePlaylist(target, title)) {
                ObsidianLog.w(
                    "PlaylistRepository",
                    "Refusing to delete playlist id=$playlistId on artist un-favorite (tag=${target?.spotifyPlaylistId})"
                )
                return@withContext false
            }
            deletePlaylist(playlistId)
            true
        }
    }

    companion object {
        internal const val ARTIST_FAVORITE_PREFIX = "artist:"

        internal fun artistFavoriteTag(name: String): String =
            "$ARTIST_FAVORITE_PREFIX${name.trim().lowercase()}"

        internal fun isArtistFavoritePlaylist(playlist: PlaylistEntity, title: String): Boolean =
            playlist.spotifyPlaylistId == artistFavoriteTag(title)

        internal fun isLocalTrackId(videoId: String): Boolean =
            videoId.startsWith("content:") ||
                videoId.startsWith("file:") ||
                videoId.startsWith("/") ||
                videoId.startsWith("local:")

        internal fun isPureLocalPlaylist(
            playlist: PlaylistEntity,
            trackIds: List<String>,
        ): Boolean {
            if (playlist.isDownloadFolder || playlist.isLikedSongs || !playlist.spotifyPlaylistId.isNullOrBlank()) {
                return false
            }
            return trackIds.isNotEmpty() && trackIds.all(::isLocalTrackId)
        }

        internal fun separateOnlineAndLocalPlaylists(
            allPlaylists: List<PlaylistEntity>,
            trackIdsByPlaylist: Map<Long, List<String>>
        ): Pair<List<PlaylistEntity>, List<PlaylistEntity>> {
            val nonFolders = allPlaylists.filter { !it.isDownloadFolder }
            return nonFolders.partition { playlist ->
                val trackIds = trackIdsByPlaylist[playlist.id].orEmpty()
                !isPureLocalPlaylist(playlist, trackIds)
            }
        }

        internal inline fun nextAvailablePlaylistName(
            baseName: String,
            disambiguator: String,
            exists: (String) -> Boolean
        ): String {
            val clean = baseName.trim().ifBlank { "Playlist" }
            if (!exists(clean)) return clean
            val tagged = "$clean ($disambiguator)"
            if (!exists(tagged)) return tagged
            var index = 2
            while (exists("$clean ($disambiguator $index)")) {
                index++
            }
            return "$clean ($disambiguator $index)"
        }

        internal suspend fun resolveUniquePlaylistName(
            playlistDao: PlaylistDao,
            baseName: String,
            disambiguator: String
        ): String = nextAvailablePlaylistName(baseName, disambiguator) { candidate ->
            playlistDao.getPlaylistByName(candidate) != null
        }
    }
}

internal fun ownedCover(filesDir: java.io.File, id: Long, path: String): java.io.File? {
    val raw = path.removePrefix("file://")
    if ("://" in raw || !java.io.File(raw).isAbsolute) return null
    val file = java.io.File(raw).canonicalFile
    val directory = java.io.File(filesDir.canonicalFile, "playlist_covers")
    return file.takeIf { it.parentFile == directory && Regex("""cover_${id}_[0-9]+\.jpg""").matches(it.name) }
}

internal fun deleteOwnedCover(filesDir: java.io.File, id: Long, path: String?) {
    if (path == null) return
    try {
        val file = ownedCover(filesDir, id, path) ?: return
        if (file.isFile && !file.delete()) ObsidianLog.w("Playlist", "Cover cleanup deferred")
    } catch (e: java.io.IOException) {
        ObsidianLog.w("Playlist", "Could not resolve cover", e)
    }
}
