package com.varun.obsidian.features.home.data.repository

import android.util.Log
import com.varun.obsidian.core.data.repository.DownloadRepository
import com.varun.obsidian.core.data.repository.MlTrack
import com.varun.obsidian.core.data.repository.RecommendationEngine
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.features.home.data.local.HomeDao
import com.varun.obsidian.features.home.data.local.model.toEntity
import com.varun.obsidian.features.home.data.remote.HomeNetworkService
import com.varun.obsidian.features.home.domain.model.HomeFeedResult
import com.varun.obsidian.features.home.domain.model.HomeShelf
import com.varun.obsidian.features.home.domain.model.HomeTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

sealed class Resource<T> {
    class Loading<T>(val data: T? = null) : Resource<T>()
    class Success<T>(val data: T) : Resource<T>()
    class Error<T>(val message: String, val data: T? = null, val confirmedOffline: Boolean = false) : Resource<T>()
}

internal fun shouldConfirmHomeOffline(observedOnline: Boolean, currentRouteOnline: Boolean?): Boolean =
    !observedOnline && currentRouteOnline == false

@Singleton
class HomeRepository @Inject constructor(
    private val homeDao: HomeDao,
    private val networkService: HomeNetworkService,
    private val recommendationEngine: RecommendationEngine,
    private val musicService: MusicService,
    private val downloadRepository: DownloadRepository
) {
    companion object {
        private const val TAG = "HomeRepository"

        internal fun hasDiscovery(shelves: List<HomeShelf>): Boolean =
            shelves.any { it.id != "shelf_listen_again" && it.id != "shelf_user_playlists" && it.tracks.isNotEmpty() }
    }

    private val discoveryPages = kotlinx.coroutines.flow.MutableStateFlow<List<HomeTrack>>(emptyList())
    internal fun discoverFromPagedHome(): List<HomeTrack> = discoveryPages.value

    /**
     * Offline-first home feed with adaptive recommendations.
     * All shelves are saved to the Room database cache for offline availability.
     */
    fun getHomeFeed(
        authToken: String? = null,
        filterParams: String? = null,
        categoryLabel: String? = null
    ): Flow<Resource<HomeFeedResult>> = flow {

        // 1. Immediately emit cached shelves for the default "All" view so user never sees blank screen
        val initialCache = if (filterParams == null) {
            try {
                homeDao.getAllHomeShelvesOnce().map { it.toDomainModel() }
            } catch (e: android.database.sqlite.SQLiteException) {
                Log.w(TAG, "Could not read home cache", e)
                emptyList()
            }
        } else emptyList()

        val cachedFeed = initialCache.takeIf { it.isNotEmpty() }?.let { HomeFeedResult(it) }
        emit(Resource.Loading(cachedFeed))

        if (shouldConfirmHomeOffline(
                downloadRepository.isNetworkConnected(),
                downloadRepository.currentDefaultNetworkConnected(),
            )
        ) {
            // The initial load can race the default-network callback. Keep loading (or show cache)
            // while the route settles, rather than turning a transient snapshot into a Retry screen.
            delay(400L)
            if (shouldConfirmHomeOffline(
                    downloadRepository.isNetworkConnected(),
                    downloadRepository.currentDefaultNetworkConnected(),
                )
            ) {
                emit(Resource.Error("Offline", cachedFeed, confirmedOffline = true))
                return@flow
            }
        }


        val result = try {
            val feed = networkService.fetchHomeFeed(authToken, filterParams, categoryLabel)
            val fresh = filterAndDeduplicateShelves(feed.shelves)
            val receivedDiscovery = hasDiscovery(fresh)
            if (filterParams == null && receivedDiscovery) {
                try {
                    saveShelvesToDatabase(fresh)
                } catch (e: android.database.sqlite.SQLiteException) {
                    // A full disk should not hide an otherwise valid response.
                    Log.w(TAG, "Could not cache home shelves", e)
                }
            }
            val shelves = if (filterParams == null && !receivedDiscovery && initialCache.isNotEmpty()) {
                // Local history and the synthetic liked card can survive a complete catalog outage.
                fresh + initialCache.filterNot { cached ->
                    cached.id == "shelf_user_playlists" || fresh.any { it.id == cached.id }
                }
            } else fresh
            if (shelves.isEmpty()) Resource.Error<HomeFeedResult>("No home content available")
            else Resource.Success(feed.copy(shelves = shelves))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.e(TAG, "Feed fetch failed", e)
            Resource.Error(e.localizedMessage ?: "Network error", cachedFeed)
        }
        emit(result)
    }.flowOn(Dispatchers.IO)

    suspend fun loadMoreHome(continuationToken: String, allowPodcasts: Boolean = false): HomeFeedResult = withContext(Dispatchers.IO) {
        val feedResult = networkService.fetchMoreHome(continuationToken, allowPodcasts = allowPodcasts)
        val filtered = filterAndDeduplicateShelves(feedResult.shelves)
        if (!allowPodcasts) {
            discoveryPages.value = (discoveryPages.value + filtered.flatMap { it.tracks }.filter { it.type == "song" })
                .distinctBy { it.videoId }.takeLast(160)
        }
        HomeFeedResult(filtered, feedResult.continuationToken)
    }

    /**
     * Deduplicates tracks across shelves and removes duplicate shelves so identical sections don't repeat on Home screen.
     */
    private fun filterAndDeduplicateShelves(shelves: List<HomeShelf>): List<HomeShelf> {
        val seenShelfTitles = mutableSetOf<String>()
        return shelves.mapNotNull { shelf ->
            val normalizedTitle = shelf.title.lowercase().trim()
            if (normalizedTitle.isNotEmpty() && !seenShelfTitles.add(normalizedTitle)) {
                return@mapNotNull null
            }
            val uniqueTracks = shelf.tracks.distinctBy { it.videoId }
            if (uniqueTracks.isNotEmpty()) {
                shelf.copy(tracks = uniqueTracks)
            } else null
        }
    }

    /** Atomically replaces the DB cache with the fresh network data. */
    private suspend fun saveShelvesToDatabase(shelves: List<HomeShelf>) {
        val shelfEntities = shelves.mapIndexed { index, shelf ->
            shelf.toEntity(displayOrder = index)
        }
        val trackEntities = shelves.flatMap { shelf ->
            shelf.tracks.mapIndexed { index, track ->
                track.toEntity(shelfId = shelf.id, displayOrder = index)
            }
        }
        homeDao.replaceHomeData(shelfEntities, trackEntities)
    }
}
