package com.varun.obsidian.core.playback.auto

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.core.music.SearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

interface OnlineMusicSearcher {
    suspend fun search(query: String): List<SearchResult>
}

@Singleton
class MusicServiceOnlineSearcher @Inject constructor(
    private val musicService: MusicService,
) : OnlineMusicSearcher {
    override suspend fun search(query: String): List<SearchResult> {
        val rankedSongs = musicService.searchYouTubeMusic(
            query,
            continuationToken = null,
            filterParams = com.varun.obsidian.core.music.SearchFilter.SONGS.params,
        )
        val source = if (rankedSongs.results.isNotEmpty() || rankedSongs.topMatch != null) {
            rankedSongs
        } else {
            musicService.searchYouTubeMusic(query)
        }
        val combined = buildList {
            source.topMatch?.let { add(it) }
            addAll(source.results)
        }.distinctBy { it.videoId }
        return combined.filter {
            it.videoId.isNotBlank() &&
                (it.type.equals("song", ignoreCase = true) ||
                    it.type.equals("video", ignoreCase = true) ||
                    it.type.isBlank())
        }
    }
}

/**
 * Handles Google Assistant voice search and Android Auto in-car search.
 *
 * 1. Offline-first pass searches local downloads, playlists, and history immediately.
 * 2. Online augmentation runs with a bounded 4.5s timeout and merges deduplicated results.
 * 3. Caches results in a bounded LRU map (with 5-minute TTL) for `onGetSearchResult` pagination.
 */
@Singleton
@androidx.annotation.OptIn(UnstableApi::class)
class AutoSearchHandler(
    private val dataSource: AutoLibraryDataSource,
    private val onlineSearcher: OnlineMusicSearcher,
    private val artworkResolver: AutoArtworkUriResolver,
    private val onlineTimeoutMs: Long = DEFAULT_ONLINE_TIMEOUT_MS,
) {
    @Inject
    constructor(
        dataSource: RoomAutoLibraryDataSource,
        onlineSearcher: MusicServiceOnlineSearcher,
        artworkResolver: AndroidAutoArtworkUriResolver,
    ) : this(
        dataSource = dataSource as AutoLibraryDataSource,
        onlineSearcher = onlineSearcher as OnlineMusicSearcher,
        artworkResolver = artworkResolver as AutoArtworkUriResolver,
    )

    companion object {
        internal const val DEFAULT_ONLINE_TIMEOUT_MS = 4_500L
        private const val CACHE_TTL_MS = 5 * 60_000L
        private const val MAX_CACHED_QUERIES = 16
        private const val MAX_RESULTS = 40
    }

    private data class CachedSearch(
        val mediaItems: List<MediaItem>,
        val searchResults: List<SearchResult>,
        val cachedAtMs: Long,
    )

    private val cache = object : LinkedHashMap<String, CachedSearch>(MAX_CACHED_QUERIES + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedSearch>?): Boolean {
            return size > MAX_CACHED_QUERIES
        }
    }
    @Volatile
    private var lastSearchResults: List<SearchResult> = emptyList()

    suspend fun search(query: String): List<MediaItem> = withContext(Dispatchers.IO) {
        val normalized = query.trim().lowercase()
        if (normalized.isEmpty()) return@withContext emptyList()

        val cached = synchronized(cache) { cache[normalized] }
        if (cached != null && (System.currentTimeMillis() - cached.cachedAtMs) < CACHE_TTL_MS) {
            lastSearchResults = cached.searchResults
            return@withContext cached.mediaItems
        }

        val downloads = dataSource.getCompletedDownloads()
        val offlineResults = searchLocalLibrary(normalized, downloads)
        val onlineResults = withTimeoutOrNull(onlineTimeoutMs) {
            runCatching { onlineSearcher.search(query.trim()) }.getOrDefault(emptyList())
        }.orEmpty()

        val merged = LinkedHashMap<String, SearchResult>()
        for (item in offlineResults) {
            if (item.videoId.isNotBlank()) merged.putIfAbsent(item.videoId, item)
        }
        for (item in onlineResults) {
            if (item.videoId.isNotBlank()) merged.putIfAbsent(item.videoId, item)
        }

        val finalResults = merged.values.take(MAX_RESULTS)
        val downloadsById = downloads.associateBy { it.videoId }

        val mediaItems = finalResults.map { res ->
            val dl = downloadsById[res.videoId]
            val isDownloaded = dl != null
            val extras = runCatching {
                Bundle().apply {
                    putBoolean("_probe", true)
                    remove("_probe")
                }
            }.getOrNull()?.apply {
                if (isDownloaded) {
                    putLong(
                        MediaConstants.EXTRAS_KEY_DOWNLOAD_STATUS,
                        MediaConstants.EXTRAS_VALUE_STATUS_DOWNLOADED,
                    )
                }
            }
            val artUri = artworkResolver.trackArtworkUri(res.thumbnailUrl, dl?.localArtworkPath)
            val metadata = MediaMetadata.Builder()
                .setTitle(res.title.ifBlank { "Unknown Track" })
                .setArtist(res.uploader.ifBlank { "Unknown" })
                .apply {
                    if (artUri != null) setArtworkUri(artUri)
                    if (extras != null) setExtras(extras)
                }
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                .build()
            MediaItem.Builder()
                .setMediaId(AutoMediaIds.playSearch(res.videoId))
                .setMediaMetadata(metadata)
                .build()
        }

        synchronized(cache) {
            cache[normalized] = CachedSearch(mediaItems, finalResults, System.currentTimeMillis())
        }
        lastSearchResults = finalResults
        mediaItems
    }

    suspend fun getSearchResult(query: String, page: Int, pageSize: Int): List<MediaItem> {
        val items = search(query)
        if (items.isEmpty() || page < 0 || pageSize <= 0) return emptyList()
        val fromIndex = page.toLong() * pageSize.toLong()
        if (fromIndex >= items.size) return emptyList()
        val toIndex = minOf(fromIndex + pageSize.toLong(), items.size.toLong()).toInt()
        return items.subList(fromIndex.toInt(), toIndex)
    }

    fun findSearchResultsForVideoId(videoId: String): List<SearchResult>? {
        val current = lastSearchResults
        if (current.any { it.videoId == videoId }) return current
        val values = synchronized(cache) { cache.values.toList() }
        return values.firstOrNull { entry ->
            entry.searchResults.any { it.videoId == videoId }
        }?.searchResults
    }

    private suspend fun searchLocalLibrary(
        normalizedQuery: String,
        downloads: List<com.varun.obsidian.core.data.local.DownloadEntity>,
    ): List<SearchResult> {
        val results = mutableListOf<SearchResult>()
        val tokens = normalizedQuery.split(Regex("\\s+")).filter { it.isNotBlank() }
        fun matches(vararg fields: String): Boolean {
            val haystack = fields.joinToString(" ").lowercase()
            return tokens.all { haystack.contains(it) }
        }

        // 1. Completed downloads
        for (dl in downloads) {
            if (matches(dl.title, dl.artist)) {
                results.add(
                    SearchResult(
                        videoId = dl.videoId,
                        title = dl.title,
                        uploader = dl.artist,
                        thumbnailUrl = dl.thumbnailUrl,
                    )
                )
            }
        }

        // 2. Playlists (match playlist name -> include its tracks, plus matching individual tracks)
        val playlists = dataSource.getAllLibraryPlaylists().filter { !it.isDownloadFolder }
        for (playlist in playlists) {
            val playlistMatches = matches(playlist.name)
            val tracks = dataSource.getTracksForPlaylist(playlist.id)
            for (track in tracks) {
                if (playlistMatches || matches(track.title, track.artist)) {
                    results.add(
                        SearchResult(
                            videoId = track.videoId,
                            title = track.title,
                            uploader = track.artist,
                            thumbnailUrl = track.thumbnailUrl,
                            recordingLanguage = track.recordingLanguage,
                        )
                    )
                }
            }
        }

        // 3. Recent history
        for (entry in dataSource.getHistory()) {
            if (matches(entry.title, entry.uploader)) {
                results.add(entry.toSearchResult())
            }
        }

        return results
    }
}
