package com.varun.obsidian.features.search

import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.core.music.SearchFilter
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.utils.TrackNormalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal fun sanitizeSearchResultItem(item: SearchResult): SearchResult {
    val sanitizedType = catalogType(item.videoId, item.type)

    val (cleanArtist, parsedViews) = TrackNormalizer.parseSubtitleArtistAndViews(item.uploader)
    val finalUploader = when {
        cleanArtist.isNotBlank() && !TrackNormalizer.isMetadataNoiseToken(cleanArtist) -> cleanArtist
        !TrackNormalizer.isMetadataNoiseToken(item.uploader) -> item.uploader
        else -> ""
    }
    val finalViews = if (item.views > 0L) item.views else parsedViews

    return item.copy(
        type = sanitizedType,
        uploader = finalUploader,
        views = finalViews,
        subtitle = null,
    )
}

internal data class SongSearchOutcome(
    val results: List<SearchResult>,
    val unavailable: Boolean,
    val continuationToken: String? = null,
    val spellCorrection: String? = null,
)

/**
 * Shared ranked song search pipeline used identically by both the main Search screen
 * ("All -> Songs" and "Songs" tab) and Discover search. Suggestion entities are used
 * strictly to seed ranking — query suggestion strings are never returned to Discover.
 */
internal class RankedSongSearch(
    private val musicService: MusicService,
    private val requests: SearchRequests = SearchRequests(),
) {
    suspend fun searchSongs(rawQuery: String, songsOnly: Boolean = false): SongSearchOutcome = coroutineScope {
        val trimmed = rawQuery.trim()
        if (trimmed.isBlank()) return@coroutineScope SongSearchOutcome(emptyList(), unavailable = false)
        val intent = SearchRanking.analyzeQuery(trimmed)
        val suggestionsDeferred = async {
            runCatching { requests.run { musicService.getSearchSuggestions(trimmed) } }
                .getOrElse { if (it is CancellationException) throw it else null }
        }
        val response = requests.run { musicService.searchYouTubeMusic(trimmed, null, SearchFilter.SONGS.params, rank = false) }
        val baseSanitized = response.results.map(::sanitizeSearchResultItem)
        val suggestions = suggestionsDeferred.await()
        val suggestionEntities = suggestions?.entities.orEmpty().map(::sanitizeSearchResultItem)
        val topSuggestionQuery = suggestions?.queries.orEmpty()
            .firstOrNull { !it.equals(trimmed, ignoreCase = true) }
        val ranked = buildRankedSongs(
            rawQuery = trimmed,
            intent = intent,
            baseSongs = baseSanitized,
            suggestionEntities = suggestionEntities,
            topSuggestionQuery = topSuggestionQuery,
            knownPlaylists = emptyList(),
            songsOnly = songsOnly,
        ).filter { if (songsOnly) it.type == "song" else (it.type == "song" || it.type == "video") }
        SongSearchOutcome(ranked, response.unavailable, response.continuationToken, response.spellCorrection)
    }

    /**
     * Builds the unified ranked song list used identically by "All -> Songs", the "Songs" tab,
     * and Discover search, seeding with YT Music's live search suggestion entities/queries
     * before merging filtered results.
     */
    suspend fun buildRankedSongs(
        rawQuery: String,
        intent: SearchRanking.QueryIntent,
        baseSongs: List<SearchResult>,
        suggestionEntities: List<SearchResult>,
        topSuggestionQuery: String?,
        knownPlaylists: List<SearchResult>,
        songsOnly: Boolean = false,
    ): List<SearchResult> {
        val suggestionPlayables = suggestionEntities.filter { if (songsOnly) it.type == "song" else (it.type == "song" || it.type == "video") }
        val suggestionCollections = suggestionEntities.filter {
            (it.type == "playlist" || it.type == "album") &&
                (it.videoId.startsWith("VL") || it.videoId.startsWith("PL") ||
                    it.videoId.startsWith("MPRE") || it.videoId.startsWith("OLAK"))
        }
        val seedSongs = (suggestionPlayables + baseSongs)
            .map(::sanitizeSearchResultItem)
            .filter { if (songsOnly) it.type == "song" else (it.type == "song" || it.type == "video") }
        val supplement = if (!SearchRanking.hasStrongMatches(seedSongs, rawQuery) ||
            intent.wantsEditorialOrSoundtrack ||
            intent.preferLatest ||
            (suggestionPlayables.isNotEmpty() && seedSongs.distinctBy { it.videoId }.size < 10)
        ) {
            fetchBroadSongSupplement(
                rawQuery = rawQuery,
                intent = intent,
                knownPlaylists = (suggestionCollections + knownPlaylists).distinctBy { it.videoId },
                topSuggestionQuery = topSuggestionQuery,
                includeVideos = !songsOnly,
            ).map(::sanitizeSearchResultItem)
        } else {
            emptyList()
        }
        val suggestedIds = suggestionPlayables.mapTo(HashSet()) { it.videoId }
        return withContext(Dispatchers.Default) {
            SearchRanking.rankResults(
                seedSongs + supplement.filter { if (songsOnly) it.type == "song" else (it.type == "song" || it.type == "video") },
                rawQuery,
                suggestedIds,
            )
        }
    }

    /**
     * Supplements thin SONGS results for broad, latest, artist, movie, or soundtrack queries
     * via stripped core queries, YT Music's top autocomplete query, videos, and top playlists/albums.
     */
    private suspend fun fetchBroadSongSupplement(
        rawQuery: String,
        intent: SearchRanking.QueryIntent,
        knownPlaylists: List<SearchResult>,
        topSuggestionQuery: String? = null,
        includeVideos: Boolean = true,
    ): List<SearchResult> = coroutineScope {
        val coreQuery = intent.coreQuery
        val coreSongsDeferred: Deferred<List<SearchResult>>? =
            if (coreQuery.isNotBlank() && !coreQuery.equals(rawQuery, ignoreCase = true)) {
                async {
                    runCatching {
                        requests.run { musicService.searchYouTubeMusic(coreQuery, null, SearchFilter.SONGS.params, rank = false).results }
                    }.getOrElse { if (it is CancellationException) throw it else emptyList() }
                }
            } else {
                null
            }
        val suggestionQueryDeferred: Deferred<List<SearchResult>>? =
            if (!topSuggestionQuery.isNullOrBlank() &&
                !topSuggestionQuery.equals(rawQuery, ignoreCase = true) &&
                !topSuggestionQuery.equals(coreQuery, ignoreCase = true)
            ) {
                async {
                    runCatching {
                        requests.run { musicService.searchYouTubeMusic(topSuggestionQuery, null, SearchFilter.SONGS.params, rank = false).results }
                    }.getOrElse { if (it is CancellationException) throw it else emptyList() }
                }
            } else {
                null
            }
        val videosDeferred = if (includeVideos) async {
            runCatching {
                requests.run { musicService.searchYouTubeMusic(rawQuery, null, SearchFilter.VIDEOS.params, rank = false).results }
            }.getOrElse { if (it is CancellationException) throw it else emptyList() }
        } else null
        val playlistTracksDeferred: Deferred<List<SearchResult>>? =
            if (intent.wantsEditorialOrSoundtrack || intent.preferLatest) {
                async {
                    val collections = knownPlaylists.ifEmpty {
                        runCatching {
                            requests.run { musicService.searchYouTubeMusic(rawQuery, null, SearchFilter.PLAYLISTS.params).results }
                        }.getOrElse { if (it is CancellationException) throw it else emptyList() }
                    }
                    collections
                        .filter {
                            it.videoId.startsWith("VL") || it.videoId.startsWith("PL") ||
                                it.videoId.startsWith("MPRE") || it.videoId.startsWith("OLAK")
                        }
                        .take(2)
                        .map { collection ->
                            async {
                                runCatching {
                                    withTimeoutOrNull(3500L) {
                                        requests.run { musicService.getFolder(collection.videoId)?.tracks?.take(40) }
                                    }.orEmpty()
                                }.getOrElse { if (it is CancellationException) throw it else emptyList() }
                            }
                        }
                        .awaitAll()
                        .flatten()
                        .filter { it.videoId.isNotBlank() && it.type in setOf("song", "video") }
                }
            } else {
                null
            }

        val coreSongs = coreSongsDeferred?.await().orEmpty()
        val suggestionQuerySongs = suggestionQueryDeferred?.await().orEmpty()
        val videos = videosDeferred?.await().orEmpty()
        val playlistTracks = playlistTracksDeferred?.await().orEmpty()
        suggestionQuerySongs + coreSongs + playlistTracks + videos
    }
}
