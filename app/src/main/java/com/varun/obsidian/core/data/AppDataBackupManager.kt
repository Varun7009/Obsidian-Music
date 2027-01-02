package com.varun.obsidian.core.data

import com.varun.obsidian.core.data.local.AppDatabase
import com.varun.obsidian.core.data.local.HistoryEntity
import com.varun.obsidian.core.data.local.PlaylistEntity
import com.varun.obsidian.core.data.local.PlaylistTrackEntity
import com.varun.obsidian.core.data.local.SearchHistoryEntity
import com.varun.obsidian.features.home.data.local.model.HomeShelfEntity
import com.varun.obsidian.features.home.data.local.model.HomeTrackEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.room.withTransaction
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AppDataBackupManager @Inject constructor(
    private val database: AppDatabase
) {
    suspend fun exportData(outputStream: OutputStream): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val history = database.historyDao().getAllHistory()
            val searchHistory = database.searchHistoryDao().getAllSearchHistory()
            val homeShelves = database.homeDao().getAllHomeShelvesOnce()

            val root = JSONObject().apply {
                put("version", 1)
                put("exportedAt", System.currentTimeMillis())
                put("appName", "Obsidian")

                // History
                val historyArray = JSONArray()
                history.forEach { item ->
                    val obj = JSONObject().apply {
                        put("videoId", item.videoId)
                        put("title", item.title)
                        put("uploader", item.uploader)
                        put("thumbnailUrl", item.thumbnailUrl)
                        put("timestampMs", item.timestampMs)
                        put("timestampStr", item.timestampStr)
                        put("playCount", item.playCount)
                        put("lastSource", item.lastSource)
                    }
                    historyArray.put(obj)
                }
                put("history", historyArray)

                // Search History
                val searchArray = JSONArray()
                searchHistory.forEach { item ->
                    val obj = JSONObject().apply {
                        put("videoId", item.videoId)
                        put("title", item.title)
                        put("uploader", item.uploader)
                        put("thumbnailUrl", item.thumbnailUrl)
                        put("timestampMs", item.timestampMs)
                        put("type", item.type)
                        put("views", item.views)
                        put("durationSeconds", item.durationSeconds)
                        item.albumId?.let { put("albumId", it) }
                        item.artistId?.let { put("artistId", it) }
                        item.isExplicit?.let { put("isExplicit", it) }
                    }
                    searchArray.put(obj)
                }
                put("searchHistory", searchArray)

                // Home Shelves & Tracks
                val shelvesArray = JSONArray()
                val tracksArray = JSONArray()
                homeShelves.forEach { shelfWithTracks ->
                    val s = shelfWithTracks.shelf
                    val sObj = JSONObject().apply {
                        put("id", s.id)
                        put("title", s.title)
                        put("displayOrder", s.displayOrder)
                    }
                    shelvesArray.put(sObj)

                    shelfWithTracks.tracks.forEach { t ->
                        val tObj = JSONObject().apply {
                            put("videoId", t.videoId)
                            put("shelfId", t.shelfId)
                            put("title", t.title)
                            put("artist", t.artist)
                            put("thumbnailUrl", t.thumbnailUrl)
                            put("durationSeconds", t.durationSeconds)
                            put("isOfficial", t.isOfficial)
                            put("type", t.type)
                            put("displayOrder", t.displayOrder)
                        }
                        tracksArray.put(tObj)
                    }
                }
                put("homeShelves", shelvesArray)
                put("homeTracks", tracksArray)

                // Library Playlists & Online Tracks (do not drop playlists containing a local song)
                val libraryPlaylists = database.playlistDao().getAllLibraryPlaylistsSync()
                val playlistsArray = JSONArray()
                libraryPlaylists.filter { !it.isDownloadFolder }.forEach { p ->
                    val pObj = JSONObject().apply {
                        put("name", p.name)
                        put("isLikedSongs", p.isLikedSongs)
                        put("spotifyPlaylistId", p.spotifyPlaylistId)
                        put("coverArtUrl", p.coverArtUrl)
                        put("customCoverUri", p.customCoverUri)
                        put("customOrder", p.customOrder)

                        val tracks = database.playlistDao().getTracksForPlaylistSync(p.id)
                        val pTracksArray = JSONArray()
                        tracks.forEach { t ->
                            if (!t.videoId.startsWith("content:") && !t.videoId.startsWith("file:") && !t.videoId.startsWith("/")) {
                                val tObj = JSONObject().apply {
                                    put("videoId", t.videoId)
                                    put("title", t.title)
                                    put("artist", t.artist)
                                    put("thumbnailUrl", t.thumbnailUrl)
                                    put("timestamp", t.timestamp)
                                    put("occurrence", t.occurrence)
                                    put("recordingLanguage", t.recordingLanguage)
                                    put("sourcePosition", t.sourcePosition)
                                }
                                pTracksArray.put(tObj)
                            }
                        }
                        put("tracks", pTracksArray)
                    }
                    playlistsArray.put(pObj)
                }
                put("playlists", playlistsArray)
            }

            outputStream.bufferedWriter().use { writer ->
                writer.write(root.toString(2))
            }
            Result.success(history.size)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun importData(inputStream: InputStream): Result<String> = withContext(Dispatchers.IO) {
        try {
            val jsonStr = inputStream.bufferedReader().use { it.readText() }
            val root = JSONObject(jsonStr)

            var historyCount = 0
            if (root.has("history")) {
                val historyArray = root.getJSONArray("history")
                val historyList = mutableListOf<HistoryEntity>()
                for (i in 0 until historyArray.length()) {
                    val obj = historyArray.getJSONObject(i)
                    historyList.add(
                        HistoryEntity(
                            videoId = obj.getString("videoId"),
                            title = obj.optString("title", ""),
                            uploader = obj.optString("uploader", ""),
                            thumbnailUrl = obj.optString("thumbnailUrl", ""),
                            timestampMs = obj.optLong("timestampMs", System.currentTimeMillis()),
                            timestampStr = obj.optString("timestampStr", ""),
                            playCount = obj.optInt("playCount", 1),
                            lastSource = obj.optString("lastSource", "home")
                        )
                    )
                }
                if (historyList.isNotEmpty()) {
                    database.historyDao().insertAll(historyList)
                    historyCount = historyList.size
                }
            }

            if (root.has("searchHistory")) {
                val searchArray = root.getJSONArray("searchHistory")
                val searchList = mutableListOf<SearchHistoryEntity>()
                for (i in 0 until searchArray.length()) {
                    val obj = searchArray.getJSONObject(i)
                    searchList.add(
                        SearchHistoryEntity(
                            videoId = obj.getString("videoId"),
                            title = obj.optString("title", ""),
                            uploader = obj.optString("uploader", ""),
                            thumbnailUrl = obj.optString("thumbnailUrl", ""),
                            timestampMs = obj.optLong("timestampMs", System.currentTimeMillis()),
                            type = obj.optString("type", "song").ifBlank { "song" },
                            views = obj.optLong("views", 0L),
                            durationSeconds = obj.optInt("durationSeconds", 0),
                            albumId = if (obj.has("albumId") && !obj.isNull("albumId")) obj.optString("albumId").takeIf { it.isNotBlank() } else null,
                            artistId = if (obj.has("artistId") && !obj.isNull("artistId")) obj.optString("artistId").takeIf { it.isNotBlank() } else null,
                            isExplicit = if (obj.has("isExplicit") && !obj.isNull("isExplicit")) obj.optBoolean("isExplicit") else null
                        )
                    )
                }
                if (searchList.isNotEmpty()) {
                    database.searchHistoryDao().insertAll(searchList)
                }
            }

            var shelfCount = 0
            if (root.has("homeShelves") && root.has("homeTracks")) {
                val shelvesArray = root.getJSONArray("homeShelves")
                val tracksArray = root.getJSONArray("homeTracks")
                val shelvesList = mutableListOf<HomeShelfEntity>()
                val tracksList = mutableListOf<HomeTrackEntity>()

                for (i in 0 until shelvesArray.length()) {
                    val obj = shelvesArray.getJSONObject(i)
                    shelvesList.add(
                        HomeShelfEntity(
                            id = obj.getString("id"),
                            title = obj.optString("title", ""),
                            displayOrder = obj.optInt("displayOrder", i)
                        )
                    )
                }

                for (i in 0 until tracksArray.length()) {
                    val obj = tracksArray.getJSONObject(i)
                    tracksList.add(
                        HomeTrackEntity(
                            videoId = obj.optString("videoId", obj.optString("id", "")),
                            shelfId = obj.getString("shelfId"),
                            title = obj.optString("title", ""),
                            artist = obj.optString("artist", obj.optString("uploader", "")),
                            thumbnailUrl = obj.optString("thumbnailUrl", ""),
                            durationSeconds = obj.optInt("durationSeconds", 0),
                            isOfficial = obj.optBoolean("isOfficial", false),
                            type = obj.optString("type", "SONG"),
                            displayOrder = obj.optInt("displayOrder", i)
                        )
                    )
                }

                if (shelvesList.isNotEmpty()) {
                    database.homeDao().replaceHomeData(shelvesList, tracksList)
                    shelfCount = shelvesList.size
                }
            }

            var playlistCount = 0
            if (root.has("playlists")) {
                val playlistsArray = root.getJSONArray("playlists")
                for (i in 0 until playlistsArray.length()) {
                    val pObj = playlistsArray.getJSONObject(i)
                    val pName = pObj.optString("name", "")
                    if (pName.isBlank()) continue
                    val isLikedSongs = pObj.optBoolean("isLikedSongs", false)
                    val spotifyId = pObj.optString("spotifyPlaylistId", "").takeIf { it.isNotBlank() }
                    val coverArtUrl = pObj.optString("coverArtUrl", "").takeIf { it.isNotBlank() }
                    val customCoverUri = pObj.optString("customCoverUri", "").takeIf { it.isNotBlank() }
                    val customOrder = pObj.optBoolean("customOrder", false)

                    database.withTransaction {
                        val targetPlaylistId: Long = if (isLikedSongs) {
                            database.playlistDao().ensureLikedSongs()
                        } else {
                            val existing = if (spotifyId != null) {
                                database.playlistDao().getPlaylistBySpotifyId(spotifyId)
                            } else {
                                database.playlistDao().getPlaylistByName(pName)
                            }
                            existing?.id ?: database.playlistDao().insertPlaylist(
                                PlaylistEntity(
                                    name = pName,
                                    isLikedSongs = false,
                                    isDownloadFolder = false,
                                    coverArtUrl = coverArtUrl,
                                    spotifyPlaylistId = spotifyId,
                                    customCoverUri = customCoverUri,
                                    customOrder = customOrder
                                )
                            )
                        }

                        if (pObj.has("tracks")) {
                            val tArray = pObj.getJSONArray("tracks")
                            val trackList = mutableListOf<PlaylistTrackEntity>()
                            for (j in 0 until tArray.length()) {
                                val tObj = tArray.getJSONObject(j)
                                val vId = tObj.optString("videoId", "")
                                if (vId.isNotBlank() && !vId.startsWith("content:") && !vId.startsWith("file:") && !vId.startsWith("/")) {
                                    trackList.add(
                                        PlaylistTrackEntity(
                                            playlistId = targetPlaylistId,
                                            videoId = vId,
                                            title = tObj.optString("title", ""),
                                            artist = tObj.optString("artist", ""),
                                            thumbnailUrl = tObj.optString("thumbnailUrl", ""),
                                            timestamp = tObj.optLong("timestamp", System.currentTimeMillis()),
                                            occurrence = if (isLikedSongs || spotifyId == null) 0 else tObj.optInt("occurrence", -1).coerceAtLeast(-1),
                                            recordingLanguage = tObj.optString("recordingLanguage").takeIf { it.isNotBlank() && it != "null" },
                                            sourcePosition = tObj.optInt("sourcePosition", Int.MAX_VALUE).coerceAtLeast(0)
                                        )
                                    )
                                }
                            }
                            if (trackList.isNotEmpty()) {
                                database.playlistDao().insertTracks(trackList)
                                database.playlistDao().updateTrackCount(targetPlaylistId)
                            }
                        }
                    }
                    playlistCount++
                }
            }

            Result.success("Restored $historyCount history items, $playlistCount playlists & $shelfCount feed shelves successfully!")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
