package com.varun.obsidian.core.playback.auto

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import com.varun.obsidian.core.data.local.DownloadEntity
import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.data.repository.DownloadRepository
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.playback.QueueCheckpoint
import com.varun.obsidian.core.playback.QueueContext
import com.varun.obsidian.core.playback.QueueManager
import com.varun.obsidian.core.playback.QueueSourceType
import com.varun.obsidian.core.playback.withQueueEntryId
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Resolves Android Auto item taps and playback resumption into full Obsidian queues,
 * keeping [QueueManager] and [QueueCheckpoint] synchronized with phone playback.
 */
@Singleton
@androidx.annotation.OptIn(UnstableApi::class)
class AutoPlaybackResolver @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dataSource: RoomAutoLibraryDataSource,
    private val musicService: MusicService,
    private val queueManager: QueueManager,
    private val downloadRepository: DownloadRepository,
) {
    data class ResumptionResult(
        val itemsWithStartPosition: MediaItemsWithStartPosition,
        val repeatMode: Int,
    )
    suspend fun resolveMediaItems(
        mediaItems: List<MediaItem>,
        requestedStartIndex: Int,
        requestedStartPositionMs: Long,
        searchResultLookup: ((String) -> List<SearchResult>?)? = null,
    ): MediaItemsWithStartPosition = withContext(Dispatchers.IO) {
        if (mediaItems.isEmpty()) {
            return@withContext MediaItemsWithStartPosition(emptyList(), C.INDEX_UNSET, C.TIME_UNSET)
        }

        if (mediaItems.size == 1) {
            val single = mediaItems.first()
            val resolvedSingle = resolveSingleAutoTarget(single, searchResultLookup)
            if (resolvedSingle != null) {
                return@withContext resolvedSingle
            }
            if (AutoMediaIds.isAutoId(single.mediaId)) {
                return@withContext MediaItemsWithStartPosition(emptyList(), C.INDEX_UNSET, C.TIME_UNSET)
            }
        }

        // Multiple items or non-auto items: build/enrich preserving order, skipping non-playable containers.
        val downloadsById = dataSource.getCompletedDownloads().associateBy { it.videoId }
        val built = mediaItems.mapNotNull { item ->
            val rawId = extractRawTrackId(item.mediaId) ?: return@mapNotNull null
            val dl = downloadsById[rawId]
            val result = SearchResult(
                videoId = rawId,
                title = item.mediaMetadata.title?.toString().orEmpty(),
                uploader = item.mediaMetadata.artist?.toString().orEmpty(),
                thumbnailUrl = unwrapAutoArtworkUri(item.mediaMetadata.artworkUri?.toString()),
                type = item.mediaMetadata.extras?.getString("type") ?: "song",
                albumName = item.mediaMetadata.albumTitle?.toString(),
            )
            musicService.buildMediaItem(result, preferLocalDownload = hasValidLocalFile(dl))
                .withQueueEntryId()
        }
        if (built.isEmpty()) {
            return@withContext MediaItemsWithStartPosition(emptyList(), C.INDEX_UNSET, C.TIME_UNSET)
        }
        val safeIndex = requestedStartIndex.coerceIn(0, (built.size - 1).coerceAtLeast(0))
        syncQueueManager(
            sourceType = QueueSourceType.SINGLE_TRACK,
            sourceId = built.getOrNull(safeIndex)?.mediaId,
            items = built,
            startIndex = safeIndex,
        )
        MediaItemsWithStartPosition(built, safeIndex, requestedStartPositionMs)
    }

    private suspend fun resolveSingleAutoTarget(
        item: MediaItem,
        searchResultLookup: ((String) -> List<SearchResult>?)?,
    ): MediaItemsWithStartPosition? {
        val downloadsById = dataSource.getCompletedDownloads().associateBy { it.videoId }

        return when (val parsed = AutoMediaIds.parse(item.mediaId)) {
            is ParsedAutoId.PlayPlaylist -> {
                resolvePlaylistQueue(parsed.playlistId, parsed.videoId, downloadsById)
            }
            is ParsedAutoId.Playlist -> {
                resolvePlaylistQueue(parsed.playlistId, null, downloadsById)
            }
            is ParsedAutoId.PlayHome -> {
                resolveHomeShelfQueue(parsed.shelfId, parsed.videoId, downloadsById)
            }
            is ParsedAutoId.HomeShelf -> {
                resolveHomeShelfQueue(parsed.shelfId, null, downloadsById)
            }
            is ParsedAutoId.PlayDownload -> {
                resolveDownloadsQueue(parsed.videoId)
            }
            ParsedAutoId.DownloadsAll -> {
                resolveDownloadsQueue(null)
            }
            is ParsedAutoId.PlayLocal -> {
                resolveLocalFolderQueue(parsed.folderPath, parsed.mediaId)
            }
            is ParsedAutoId.LocalFolder -> {
                resolveLocalFolderQueue(parsed.folderPath, null)
            }
            is ParsedAutoId.PlayHistory -> {
                resolveHistoryQueue(parsed.videoId, downloadsById)
            }
            ParsedAutoId.TabHistory, ParsedAutoId.RecentRoot -> {
                resolveHistoryQueue(null, downloadsById)
            }
            is ParsedAutoId.PlaySearch -> {
                val cachedList = searchResultLookup?.invoke(parsed.videoId)
                if (!cachedList.isNullOrEmpty()) {
                    val built = cachedList.map { res ->
                        musicService.buildMediaItem(res, preferLocalDownload = hasValidLocalFile(downloadsById[res.videoId]))
                            .withQueueEntryId()
                    }
                    val idx = built.indexOfFirst { it.mediaId == parsed.videoId }.coerceAtLeast(0)
                    syncQueueManager(QueueSourceType.SEARCH, parsed.videoId, built, idx)
                    MediaItemsWithStartPosition(built, idx, C.TIME_UNSET)
                } else {
                    resolveSingleTrackFallback(parsed.videoId, item, downloadsById, QueueSourceType.SEARCH)
                }
            }
            is ParsedAutoId.RawTrack -> {
                resolveSingleTrackFallback(parsed.rawId, item, downloadsById, QueueSourceType.SINGLE_TRACK)
            }
            else -> null
        }
    }

    private suspend fun resolvePlaylistQueue(
        playlistId: Long,
        targetVideoId: String?,
        downloadsById: Map<String, DownloadEntity>,
    ): MediaItemsWithStartPosition? {
        val playlist = dataSource.getPlaylistById(playlistId)
        val tracks = dataSource.getTracksForPlaylist(playlistId)
        if (tracks.isEmpty()) return null

        val built = tracks.map { track ->
            val dl = downloadsById[track.videoId]
            val result = SearchResult(
                videoId = track.videoId,
                title = track.title,
                uploader = track.artist,
                thumbnailUrl = track.thumbnailUrl,
                recordingLanguage = track.recordingLanguage,
            )
            musicService.buildMediaItem(result, preferLocalDownload = hasValidLocalFile(dl))
                .withQueueEntryId()
        }
        val startIdx = if (targetVideoId != null) {
            built.indexOfFirst { it.mediaId == targetVideoId }.coerceAtLeast(0)
        } else 0
        val sourceType = if (playlist?.isLikedSongs == true) {
            QueueSourceType.LIKED_SONGS
        } else {
            QueueSourceType.PLAYLIST
        }
        syncQueueManager(sourceType, playlistId.toString(), built, startIdx)
        return MediaItemsWithStartPosition(built, startIdx, C.TIME_UNSET)
    }

    private suspend fun resolveHomeShelfQueue(
        shelfId: String,
        targetVideoId: String?,
        downloadsById: Map<String, DownloadEntity>,
    ): MediaItemsWithStartPosition? {
        val shelf = dataSource.getHomeShelves().firstOrNull { it.shelf.id == shelfId } ?: return null
        val tracks = shelf.tracks
            .sortedBy { it.displayOrder }
            .filter { it.videoId.isNotBlank() && it.type != "playlist" && it.type != "album" && it.type != "artist" }
        if (tracks.isEmpty()) return null

        val built = tracks.map { track ->
            val dl = downloadsById[track.videoId]
            val result = SearchResult(
                videoId = track.videoId,
                title = track.title,
                uploader = track.artist,
                thumbnailUrl = track.thumbnailUrl,
                durationSeconds = track.durationSeconds,
                type = track.type,
            )
            musicService.buildMediaItem(result, preferLocalDownload = hasValidLocalFile(dl))
                .withQueueEntryId()
        }
        val startIdx = if (targetVideoId != null) {
            built.indexOfFirst { it.mediaId == targetVideoId }.coerceAtLeast(0)
        } else 0
        syncQueueManager(QueueSourceType.HOME_FEED, shelfId, built, startIdx)
        return MediaItemsWithStartPosition(built, startIdx, C.TIME_UNSET)
    }

    private suspend fun resolveDownloadsQueue(targetVideoId: String?): MediaItemsWithStartPosition? {
        val downloads = dataSource.getCompletedDownloads()
        if (downloads.isEmpty()) return null

        val built = downloads.map { dl ->
            val result = SearchResult(
                videoId = dl.videoId,
                title = dl.title,
                uploader = dl.artist,
                thumbnailUrl = dl.thumbnailUrl,
            )
            musicService.buildMediaItem(result, preferLocalDownload = true).withQueueEntryId()
        }
        val startIdx = if (targetVideoId != null) {
            built.indexOfFirst { it.mediaId == targetVideoId }.coerceAtLeast(0)
        } else 0
        syncQueueManager(QueueSourceType.PLAYLIST, "downloads", built, startIdx)
        return MediaItemsWithStartPosition(built, startIdx, C.TIME_UNSET)
    }

    private suspend fun resolveLocalFolderQueue(
        folderPath: String,
        targetMediaId: String?,
    ): MediaItemsWithStartPosition? {
        val songs = dataSource.getSongsInLocalFolder(folderPath)
        if (songs.isEmpty()) return null

        val built = songs.map { song ->
            musicService.buildMediaItem(song, preferLocalDownload = true).withQueueEntryId()
        }
        val startIdx = if (targetMediaId != null) {
            built.indexOfFirst { it.mediaId == targetMediaId }.coerceAtLeast(0)
        } else 0
        syncQueueManager(QueueSourceType.FOLDER, folderPath, built, startIdx)
        return MediaItemsWithStartPosition(built, startIdx, C.TIME_UNSET)
    }

    private suspend fun resolveHistoryQueue(
        targetVideoId: String?,
        downloadsById: Map<String, DownloadEntity>,
    ): MediaItemsWithStartPosition? {
        val seen = HashSet<String>()
        val history = dataSource.getHistory()
            .filter { it.videoId.isNotBlank() && seen.add(it.videoId) }
        if (history.isEmpty()) return null

        val built = history.map { entry ->
            val dl = downloadsById[entry.videoId]
            musicService.buildMediaItem(entry.toSearchResult(), preferLocalDownload = hasValidLocalFile(dl))
                .withQueueEntryId()
        }
        val startIdx = if (targetVideoId != null) {
            built.indexOfFirst { it.mediaId == targetVideoId }.coerceAtLeast(0)
        } else 0
        syncQueueManager(QueueSourceType.HOME_FEED, "history", built, startIdx)
        return MediaItemsWithStartPosition(built, startIdx, C.TIME_UNSET)
    }

    private suspend fun resolveSingleTrackFallback(
        trackId: String,
        item: MediaItem,
        downloadsById: Map<String, DownloadEntity>,
        sourceType: QueueSourceType,
    ): MediaItemsWithStartPosition? {
        if (trackId.isBlank()) return null
        val dl = downloadsById[trackId]
        val historyEntry = if (dl == null) dataSource.getHistory().firstOrNull { it.videoId == trackId } else null

        val result = when {
            dl != null -> SearchResult(
                videoId = dl.videoId,
                title = dl.title,
                uploader = dl.artist,
                thumbnailUrl = dl.thumbnailUrl,
            )
            historyEntry != null -> historyEntry.toSearchResult()
            AudioStreamRepository.isValidYouTubeVideoId(trackId) || AudioStreamRepository.isLocalMediaId(trackId) -> SearchResult(
                videoId = trackId,
                title = item.mediaMetadata.title?.toString().orEmpty(),
                uploader = item.mediaMetadata.artist?.toString().orEmpty(),
                thumbnailUrl = unwrapAutoArtworkUri(item.mediaMetadata.artworkUri?.toString()),
            )
            else -> return null
        }

        val built = listOf(
            musicService.buildMediaItem(result, preferLocalDownload = hasValidLocalFile(dl))
                .withQueueEntryId()
        )
        syncQueueManager(sourceType, trackId, built, 0)
        return MediaItemsWithStartPosition(built, 0, C.TIME_UNSET)
    }

    suspend fun resolvePlaybackResumption(): ResumptionResult? = withContext(Dispatchers.IO) {
        val restored = QueueCheckpoint(context).read(musicService)
        if (restored != null && restored.items.isNotEmpty()) {
            withContext(Dispatchers.Main.immediate) {
                queueManager.setContext(restored.context, restored.shuffled, restored.source)
            }
            return@withContext ResumptionResult(
                itemsWithStartPosition = MediaItemsWithStartPosition(
                    restored.items,
                    restored.index.coerceIn(0, restored.items.lastIndex),
                    restored.position,
                ),
                repeatMode = restored.repeat,
            )
        }

        val downloadsById = dataSource.getCompletedDownloads().associateBy { it.videoId }
        val historyFallback = dataSource.getHistory().take(20)
        if (historyFallback.isNotEmpty()) {
            val built = historyFallback.map { entry ->
                musicService.buildMediaItem(
                    entry.toSearchResult(),
                    preferLocalDownload = hasValidLocalFile(downloadsById[entry.videoId]),
                ).withQueueEntryId()
            }
            syncQueueManager(QueueSourceType.HOME_FEED, "resumption_history", built, 0)
            return@withContext ResumptionResult(
                itemsWithStartPosition = MediaItemsWithStartPosition(built, 0, C.TIME_UNSET),
                repeatMode = Player.REPEAT_MODE_OFF,
            )
        }

        val downloadFallback = dataSource.getCompletedDownloads().take(20)
        if (downloadFallback.isNotEmpty()) {
            val built = downloadFallback.map { dl ->
                musicService.buildMediaItem(
                    SearchResult(dl.videoId, dl.title, dl.artist, dl.thumbnailUrl),
                    preferLocalDownload = true,
                ).withQueueEntryId()
            }
            syncQueueManager(QueueSourceType.PLAYLIST, "resumption_downloads", built, 0)
            return@withContext ResumptionResult(
                itemsWithStartPosition = MediaItemsWithStartPosition(built, 0, C.TIME_UNSET),
                repeatMode = Player.REPEAT_MODE_OFF,
            )
        }

        null
    }

    private suspend fun syncQueueManager(
        sourceType: QueueSourceType,
        sourceId: String?,
        items: List<MediaItem>,
        startIndex: Int,
    ) {
        if (items.isEmpty()) return
        val ctx = QueueContext(
            sourceType = sourceType,
            sourceId = sourceId,
            orderedMediaIds = items.map { it.mediaId },
            startIndex = startIndex.coerceIn(0, items.lastIndex),
            isVideo = false,
        )
        withContext(Dispatchers.Main.immediate) {
            queueManager.setContext(ctx, shuffle = false, source = items)
        }
    }

    private fun extractRawTrackId(mediaId: String): String? {
        return when (val parsed = AutoMediaIds.parse(mediaId)) {
            is ParsedAutoId.PlayHome -> parsed.videoId
            is ParsedAutoId.PlayPlaylist -> parsed.videoId
            is ParsedAutoId.PlayDownload -> parsed.videoId
            is ParsedAutoId.PlayLocal -> parsed.mediaId
            is ParsedAutoId.PlayHistory -> parsed.videoId
            is ParsedAutoId.PlaySearch -> parsed.videoId
            is ParsedAutoId.RawTrack -> parsed.rawId
            else -> null
        }
    }

    private fun unwrapAutoArtworkUri(rawUri: String?): String {
        if (rawUri.isNullOrBlank()) return ""
        val uri = runCatching { Uri.parse(rawUri) }.getOrNull() ?: return rawUri
        if (uri.scheme.equals("content", ignoreCase = true) &&
            uri.authority.equals(AutoArtworkUris.authority(context), ignoreCase = true)
        ) {
            return when (val req = AutoArtworkUris.parseArtworkRequest(uri.pathSegments)) {
                is ArtworkRequest.Remote -> req.url
                is ArtworkRequest.Local -> req.target
                null -> ""
            }
        }
        return rawUri
    }

    private fun hasValidLocalFile(dl: DownloadEntity?): Boolean {
        val path = dl?.localFilePath ?: return false
        return downloadRepository.resolveValidLocalUri(path) != null
    }
}
