package com.varun.obsidian.features.home.data.remote

import com.varun.obsidian.core.utils.ObsidianLog
import com.varun.obsidian.core.utils.TrackNormalizer
import com.varun.obsidian.core.data.HistoryRepository
import com.varun.obsidian.core.data.local.PlaylistDao
import com.varun.obsidian.core.data.local.UserAccountManager
import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.data.repository.RecommendationEngine
import com.varun.obsidian.core.data.repository.RecommendationProfile
import com.varun.obsidian.core.data.repository.RecommendationTrack
import com.varun.obsidian.core.data.repository.recommendationTrack
import com.varun.obsidian.core.data.repository.MlTrack
import com.varun.obsidian.core.music.Chip
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.features.home.domain.model.HomeShelf
import com.varun.obsidian.features.home.domain.model.HomeTrack
import com.varun.obsidian.features.home.domain.model.HomeFeedResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Calendar
import javax.inject.Inject

class HomeNetworkService @Inject constructor(
    private val musicService: MusicService,
    private val historyRepository: HistoryRepository,
    private val recommendationEngine: RecommendationEngine,
    private val userAccountManager: UserAccountManager,
    private val playlistDao: PlaylistDao
) {
    companion object {
        private val NON_MUSIC_KEYWORDS = listOf(
            "episode", "ep.", "ep #", "ep1", "ep2", "ep3", "ep4", "ep5",
            "podcast", "talk show", "audiobook", "speech", "interview",
            "commentary", "reaction", "voiceover", "asmr", "full episode",
            "ch.", "chapter", "voice note", "speaking", "lecture", "news",
            "voice", "talk"
        )
        private const val DISCOVERY_TIMEOUT_MS = 4_500L
        private const val YT_ALBUM_SEARCH_PARAMS = "EgWKAQIYAWoKEAkQBRAKEAMQBA=="
        private const val YT_ARTIST_SEARCH_PARAMS = "EgWKAQIgAWoKEAkQBRAKEAMQBA=="
        private const val YT_SONG_SEARCH_PARAMS = "EgWKAQIIAWoKEAkQBRAKEAMQBA=="

        internal fun isPodcastCategoryLabel(label: String?): Boolean {
            val clean = label?.trim()?.lowercase() ?: return false
            return clean == "podcast" || clean == "podcasts"
        }
    }

    /** Helper to verify if a search result is strictly a music track (not a podcast/episode/voice clip). */
    private fun isStrictMusicTrack(result: SearchResult): Boolean {
        if (result.type == "podcast" || result.type == "episode" || result.type == "audiobook") {
            return false
        }

        val titleLower = result.title.lowercase()
        val artistLower = result.uploader.lowercase()

        for (keyword in NON_MUSIC_KEYWORDS) {
            if (titleLower.contains(keyword) || artistLower.contains(keyword)) {
                return false
            }
        }

        if (result.durationSeconds > 900 && result.type != "song") {
            return false
        }

        return true
    }

    private enum class Daypart(val displayAdjective: String) {
        MORNING("morning"),
        AFTERNOON("afternoon"),
        EVENING("evening"),
        NIGHT("late-night")
    }

    private fun getDaypart(hour: Int): Daypart = when (hour) {
        in 5..11 -> Daypart.MORNING
        in 12..16 -> Daypart.AFTERNOON
        in 17..21 -> Daypart.EVENING
        else -> Daypart.NIGHT
    }

    private data class AggregatedHistoryTrack(
        val result: SearchResult,
        val totalPlayCount: Int,
        val daypartPlayCount: Int,
        val latestTimestampMs: Long,
        val daypartsPlayed: Set<Daypart>
    )

    private fun <T> selectDiverse(
        candidates: List<T>,
        artistOf: (T) -> String,
        maxCount: Int,
        maxPerArtist: Int = 2
    ): List<T> {
        val selected = mutableListOf<T>()
        val artistCounts = mutableMapOf<String, Int>()
        val overflow = mutableListOf<T>()

        for (candidate in candidates) {
            val rawArtist = artistOf(candidate)
            val artistKey = TrackNormalizer.normalizeArtist(rawArtist).ifBlank { rawArtist.lowercase().trim() }
            val count = artistCounts.getOrDefault(artistKey, 0)
            if (count < maxPerArtist && selected.size < maxCount) {
                selected.add(candidate)
                artistCounts[artistKey] = count + 1
            } else {
                overflow.add(candidate)
            }
        }

        for (candidate in overflow) {
            if (selected.size >= maxCount) break
            selected.add(candidate)
        }
        return selected
    }

    private fun toHomeTrack(result: SearchResult): HomeTrack {
        val id = result.videoId
        val resolvedType = when {
            result.type in setOf("album", "single", "ep", "playlist", "chart", "artist", "song", "video", "podcast", "episode") -> result.type
            id.startsWith("MPSP") -> "podcast"
            id.startsWith("MPRE") || id.startsWith("OLAK") -> "album"
            id.startsWith("VL") || id.startsWith("PL") || id.startsWith("RDAMPL") -> "playlist"
            id.startsWith("UC") || id.startsWith("FE") -> "artist"
            else -> "song"
        }
        val resolvedBrowseId = when (resolvedType) {
            "album", "single", "ep" -> id.takeIf { it.startsWith("MPRE") || it.startsWith("OLAK") } ?: result.albumId
            "podcast" -> id.takeIf { it.startsWith("MPSP") || it.startsWith("VL") || it.startsWith("PL") } ?: id
            "playlist", "chart" -> id.takeIf { it.startsWith("VL") || it.startsWith("PL") || it.startsWith("RDAMPL") } ?: id
            "artist" -> id.takeIf { it.startsWith("UC") || it.startsWith("FE") } ?: result.artistId
            else -> null
        }
        val safeArtist = when {
            result.uploader.isNotBlank() && result.uploader != "Unknown" -> result.uploader
            resolvedType == "album" -> "Album"
            resolvedType == "playlist" -> "Playlist"
            resolvedType == "podcast" -> "Podcast"
            resolvedType == "episode" -> "Episode"
            resolvedType == "artist" -> "Artist"
            else -> ""
        }
        return HomeTrack(
            videoId = id,
            title = result.title,
            artist = safeArtist,
            thumbnailUrl = result.thumbnailUrl,
            durationSeconds = result.durationSeconds,
            isOfficial = true,
            type = resolvedType,
            browseId = resolvedBrowseId
        )
    }

    private fun isValidAlbumResult(result: SearchResult): Boolean {
        val id = result.videoId
        val isAlbumType = result.type == "album" || result.type == "single" || result.type == "ep"
        val hasAlbumId = id.startsWith("MPRE") || id.startsWith("OLAK") ||
            result.albumId?.startsWith("MPRE") == true || result.albumId?.startsWith("OLAK") == true
        return isAlbumType && hasAlbumId
    }

    /** Interleaves lists round-robin so no single seed dominates the top slots. */
    private fun <T> interleave(lists: List<List<T>>): List<T> {
        if (lists.isEmpty()) return emptyList()
        val maxLen = lists.maxOf { it.size }
        val out = mutableListOf<T>()
        for (i in 0 until maxLen) {
            for (list in lists) {
                if (i < list.size) out.add(list[i])
            }
        }
        return out
    }

    // Limit secondary requests independently of the Home page and include queue time in the budget.
    private val discoverySlots = Semaphore(3)

    private suspend fun <T> discover(block: suspend () -> T): T? =
        withTimeoutOrNull(DISCOVERY_TIMEOUT_MS) { discoverySlots.withPermit { block() } }

    /** Searches YouTube Music for an ML track and maps it to a playable HomeTrack. */
    private suspend fun resolveToYouTubeTrack(track: MlTrack): SearchResult? {
        return try {
            val expected = TrackNormalizer.createTrackKey(track.name, track.artists)
            val response = discover {
                musicService.searchYouTubeMusic("${track.name} ${track.artists}", null, YT_SONG_SEARCH_PARAMS)
            } ?: return null
            response.results.firstOrNull {
                it.type == "song" && isStrictMusicTrack(it) && AudioStreamRepository.isValidYouTubeVideoId(it.videoId) &&
                    TrackNormalizer.createTrackKey(it.title, it.uploader) == expected
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ObsidianLog.w("Obsidian", "Operation failed", e)
            null
        }
    }

    /**
     * Builds the adaptive Home feed:
     * - Quick Picks: fresh discovery songs tuned to the user's current time-of-day (Morning / Afternoon / Evening / Night)
     *   listening genre & artists, excluding already-liked and replayed songs.
     * - Heavy Rotation, Genuine Recommended Albums (MPRE/OLAK browseIds), Made For You, Listen Again, and YT Music shelves.
     */
    suspend fun fetchHomeFeed(
        authToken: String? = null,
        filterParams: String? = null,
        categoryLabel: String? = null
    ): HomeFeedResult = withContext(Dispatchers.IO) {
        val finalShelves = mutableListOf<HomeShelf>()
        val seenShelfTitles = mutableSetOf<String>()
        var continuationToken: String? = null
        var homeChips: List<Chip> = emptyList()

        val likedTracks = try {
            val liked = playlistDao.getLikedSongsPlaylist()
            if (liked != null) playlistDao.getTracksForPlaylist(liked.id).firstOrNull().orEmpty() else emptyList()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emptyList()
        }
        val likedVideoIds = likedTracks.mapTo(HashSet()) { it.videoId }
        val likedKeys = likedTracks.mapTo(HashSet()) { TrackNormalizer.createTrackKey(it.title, it.artist) }
        val likedArtists = likedTracks
            .groupBy { TrackNormalizer.normalizeArtist(it.artist) }
            .filterKeys { it.isNotBlank() }
            .entries
            .sortedByDescending { it.value.size }
            .mapNotNull { entry -> entry.value.firstOrNull()?.artist?.trim()?.takeIf { it.isNotBlank() && it != "Unknown" } }

        val fullHistory = historyRepository.history.value.filter { isStrictMusicTrack(it.result) }
        val historyVideoIds = fullHistory.mapTo(HashSet()) { it.result.videoId }
        val historyKeys = fullHistory.mapTo(HashSet()) { TrackNormalizer.createTrackKey(it.result.title, it.result.uploader) }
        val knownTrackKeys = HashSet<String>(likedKeys.size + historyKeys.size).apply {
            addAll(likedKeys)
            addAll(historyKeys)
        }
        val knownVideoIds = HashSet<String>(likedVideoIds.size + historyVideoIds.size).apply {
            addAll(likedVideoIds)
            addAll(historyVideoIds)
        }

        val isPodcastTab = isPodcastCategoryLabel(categoryLabel)
        if (filterParams == null) {
            val now = System.currentTimeMillis()
            val currentDaypart = getDaypart(Calendar.getInstance().get(Calendar.HOUR_OF_DAY))

            // Aggregate listening history with counts specifically inside the active daypart
            val aggregatedTracks = fullHistory
                .groupBy { TrackNormalizer.createTrackKey(it.result.title, it.result.uploader) }
                .map { (_, items) ->
                    val latest = items.maxByOrNull { it.timestampMs } ?: items.first()
                    val totalPlays = items.sumOf { it.playCount.coerceAtLeast(1) }
                    var daypartCount = 0
                    val dayparts = mutableSetOf<Daypart>()
                    for (item in items) {
                        val cal = Calendar.getInstance().apply { timeInMillis = item.timestampMs }
                        val dp = getDaypart(cal.get(Calendar.HOUR_OF_DAY))
                        dayparts.add(dp)
                        if (dp == currentDaypart) {
                            daypartCount += item.playCount.coerceAtLeast(1)
                        }
                    }
                    AggregatedHistoryTrack(
                        result = latest.result,
                        totalPlayCount = totalPlays,
                        daypartPlayCount = daypartCount,
                        latestTimestampMs = latest.timestampMs,
                        daypartsPlayed = dayparts
                    )
                }

            val onlineCandidates = aggregatedTracks.filter { AudioStreamRepository.isValidYouTubeVideoId(it.result.videoId) }
            val daypartMatches = onlineCandidates.filter { currentDaypart in it.daypartsPlayed }
            val hasDaypartTaste = daypartMatches.isNotEmpty()

            // Prioritize tracks actively played in the current time-of-day window, then top history
            val rankedDaypartSeeds = (if (daypartMatches.size >= 2) daypartMatches else onlineCandidates)
                .sortedByDescending { track ->
                    val ageHours = ((now - track.latestTimestampMs).coerceAtLeast(0L)) / (1000.0 * 60 * 60)
                    val recency = if (ageHours < 48) 3.0 else if (ageHours < 168) 1.5 else 0.3
                    (track.daypartPlayCount * 4.0) + (track.totalPlayCount * 1.5) + recency
                }

            val seedTracks = selectDiverse(
                candidates = rankedDaypartSeeds,
                artistOf = { it.result.uploader },
                maxCount = 4,
                maxPerArtist = 1
            )

            val daypartArtists = rankedDaypartSeeds
                .map { it.result.uploader.replace(Regex("""(?i)\s*-\s*topic\b"""), "").trim() }
                .filter { it.isNotBlank() && it != "Unknown" }
                .distinct()

            val overallTopArtists = historyRepository.getTopArtists(6)
            val blendedArtists = (daypartArtists + overallTopArtists + likedArtists)
                .map { it.replace(Regex("""(?i)\s*-\s*topic\b"""), "").trim() }
                .filter { it.isNotBlank() && it != "Unknown" }
                .distinct()

            // Online seeds for Radio (fall back to online liked songs if history has only local songs)
            val radioSeedIds = (seedTracks.map { it.result.videoId } +
                likedTracks.map { it.videoId }.filter { AudioStreamRepository.isValidYouTubeVideoId(it) })
                .distinct()
                .take(3)

            val seeds = (seedTracks.map { it.result.recommendationTrack() } +
                likedTracks.take(64).map { RecommendationTrack(it.videoId, it.title, it.artist, language = it.recordingLanguage) } +
                rankedDaypartSeeds.take(64).map { it.result.recommendationTrack() }).distinctBy { it.id }
            val profile = RecommendationProfile(seeds)
            fun ranked(pool: List<SearchResult>, limit: Int): List<HomeTrack> {
                val eligible = pool.filter {
                    it.type in setOf("song", "video") && AudioStreamRepository.isValidYouTubeVideoId(it.videoId) &&
                        it.videoId !in knownVideoIds && TrackNormalizer.createTrackKey(it.title, it.uploader) !in knownTrackKeys
                }.distinctBy { it.videoId }.associateBy { it.videoId }
                return profile.rank(eligible.values.map { it.recommendationTrack() }, limit, artistCap = 2)
                    .map { toHomeTrack(eligible.getValue(it)) }
            }

            coroutineScope {
                val homeDeferred = async { withTimeoutOrNull(12_000L) { musicService.getHome("FEmusic_home") } }
                val newReleasesDeferred = async { discover { musicService.getHome("FEmusic_new_releases") } }
                val chartsDeferred = async { discover { musicService.getHome("FEmusic_charts") } }
                val playlistsDeferred = if (userAccountManager.isLoggedIn) {
                    async { discover { musicService.getUserPlaylists() } }
                } else null

                val radioDeferred = async {
                    radioSeedIds.map { seedId ->
                        async {
                            discover {
                                musicService.getRadioTracks(seedId).results
                            }.orEmpty()
                        }
                    }.awaitAll()
                }

                val mlDeferred = async {
                    val mlTracks = try {
                        recommendationEngine.getRecommendations(
                            limit = 6,
                            seeds = seeds,
                            excludeKeys = knownTrackKeys
                        )
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        ObsidianLog.w("HomeNetworkService", "Optional recommendations unavailable", e)
                        emptyList()
                    }
                    mlTracks.map { track -> async { resolveToYouTubeTrack(track) } }
                        .awaitAll()
                        .filterNotNull()
                }

                val artistCardsDeferred = async {
                    blendedArtists.take(6).map { artistName ->
                        async {
                            discover {
                                val response = musicService.searchYouTubeMusic(artistName, null, YT_ARTIST_SEARCH_PARAMS)
                                val artistMatch = response.results.firstOrNull { it.type == "artist" }
                                    ?: musicService.searchYouTubeMusic(artistName).results.firstOrNull { it.type == "artist" }
                                artistMatch?.let { toHomeTrack(it).copy(artist = "Artist", browseId = it.videoId) }
                            }
                        }
                    }.awaitAll().filterNotNull().distinctBy { it.browseId ?: TrackNormalizer.normalizeArtist(it.title) }
                }

                val albumsDeferred = async {
                    blendedArtists.take(4).map { artistName ->
                        async {
                            discover {
                                musicService.searchYouTubeMusic(artistName, null, YT_ALBUM_SEARCH_PARAMS).results
                                    .filter { isValidAlbumResult(it) }
                                    .take(4)
                            }.orEmpty()
                        }
                    }.awaitAll().flatten()
                }

                val userPlaylists = playlistsDeferred?.await().orEmpty()
                if (userAccountManager.isLoggedIn) {
                    val hasLikedCard = userPlaylists.any {
                        val cid = it.videoId.removePrefix("VL")
                        cid.equals("LM", ignoreCase = true) || cid.equals("VLLM", ignoreCase = true)
                    }
                    val likedItem = if (!hasLikedCard) {
                        val thumb = likedTracks.firstOrNull { it.thumbnailUrl.isNotBlank() }?.thumbnailUrl.orEmpty()
                        toHomeTrack(
                            com.varun.obsidian.core.music.SearchResult(
                                videoId = "VLLM",
                                title = "Liked Songs",
                                uploader = "YouTube Music",
                                thumbnailUrl = thumb,
                                type = "playlist"
                            )
                        ).copy(type = "playlist", browseId = "VLLM")
                    } else null
                    val playlistTracks = listOfNotNull(likedItem) +
                        userPlaylists.map { toHomeTrack(it).copy(type = "playlist", browseId = it.videoId) }
                    if (playlistTracks.isNotEmpty()) {
                        seenShelfTitles.add("your playlists")
                        finalShelves.add(
                            HomeShelf(
                                id = "shelf_user_playlists",
                                title = "Your Playlists",
                                tracks = playlistTracks
                            )
                        )
                    }
                }

                // Build adaptive discovery tracks (excluding ALREADY liked or recently played songs!)
                val radioRawLists = radioDeferred.await()
                val allDiscoveryPool = interleave(radioRawLists).filter { isStrictMusicTrack(it) } + mlDeferred.await()

                val homePage = homeDeferred.await()
                val newReleasesPage = newReleasesDeferred.await()
                val chartsPage = chartsDeferred.await()

                if (homePage != null) {
                    homeChips = homePage.chips
                    continuationToken = homePage.continuationToken
                }

                val remoteSongPool = listOfNotNull(homePage, chartsPage)
                    .flatMap { it.sections }
                    .flatMap { it.items }
                    .filter { isStrictMusicTrack(it) }
                val quickPickTracks = ranked(allDiscoveryPool + remoteSongPool, 12)

                val quickPickSubtitle = when {
                    hasDaypartTaste && daypartArtists.isNotEmpty() ->
                        "Fresh ${currentDaypart.displayAdjective} picks · ${daypartArtists.take(2).joinToString(" & ")}"
                    hasDaypartTaste -> "Fresh ${currentDaypart.displayAdjective} picks for you"
                    blendedArtists.isNotEmpty() -> "New ${currentDaypart.displayAdjective} finds · ${blendedArtists.first()}"
                    else -> "Discover new music"
                }

                if (quickPickTracks.isNotEmpty()) {
                    seenShelfTitles.add("quick picks")
                    finalShelves.add(
                        HomeShelf(
                            id = "shelf_quick_picks",
                            title = "Quick Picks",
                            tracks = quickPickTracks,
                            subtitle = quickPickSubtitle
                        )
                    )
                }

                // Listen Again: familiar history songs (separate from discovery Quick Picks)
                if (aggregatedTracks.isNotEmpty()) {
                    val quickPickKeys = quickPickTracks.mapTo(HashSet()) { TrackNormalizer.createTrackKey(it.title, it.artist) }
                    val listenAgainCandidates = aggregatedTracks
                        .filter { TrackNormalizer.createTrackKey(it.result.title, it.result.uploader) !in quickPickKeys }
                        .sortedByDescending { track ->
                            val ageHours = ((now - track.latestTimestampMs).coerceAtLeast(0L)) / (1000.0 * 60 * 60)
                            val ageDays = ageHours / 24.0
                            val loyaltyScore = track.totalPlayCount.coerceAtMost(10) * 3.0
                            val rediscoveryScore = when {
                                ageDays in 2.0..30.0 -> 6.0
                                ageDays > 30.0 -> 3.0
                                ageHours in 12.0..48.0 -> 1.5
                                else -> 0.5
                            }
                            loyaltyScore + rediscoveryScore
                        }

                    val listenAgainTracks = selectDiverse(
                        candidates = listenAgainCandidates,
                        artistOf = { it.result.uploader },
                        maxCount = 16,
                        maxPerArtist = 2
                    ).map { toHomeTrack(it.result) }

                    if (listenAgainTracks.isNotEmpty()) {
                        seenShelfTitles.add("listen again")
                        finalShelves.add(
                            HomeShelf(
                                id = "shelf_listen_again",
                                title = "Listen Again",
                                tracks = listenAgainTracks,
                                subtitle = "Rediscover your favorites"
                            )
                        )
                    }
                }

                val artistTracks = artistCardsDeferred.await()
                if (artistTracks.isNotEmpty()) {
                    seenShelfTitles.add("your heavy rotation")
                    finalShelves.add(
                        HomeShelf(
                            id = "shelf_heavy_rotation",
                            title = "Your Heavy Rotation",
                            tracks = artistTracks,
                            subtitle = "Artists shaping your ${currentDaypart.displayAdjective} listening"
                        )
                    )
                }

                // Genuine Recommended Albums (strictly MPRE/OLAK albums so clicking opens AlbumScreen!)
                val remoteAlbumPool = listOfNotNull(homePage, newReleasesPage)
                    .flatMap { it.sections }
                    .flatMap { it.items }
                    .filter { isValidAlbumResult(it) }

                val artistAlbums = albumsDeferred.await()
                val combinedAlbums = (artistAlbums + remoteAlbumPool)
                    .map { toHomeTrack(it) }
                    .filter { it.type in setOf("album", "single", "ep") && !it.browseId.isNullOrBlank() }
                    .distinctBy { it.browseId ?: it.videoId }

                val diverseAlbums = selectDiverse(
                    candidates = combinedAlbums,
                    artistOf = { it.artist },
                    maxCount = 14,
                    maxPerArtist = 2
                )
                if (diverseAlbums.isNotEmpty()) {
                    seenShelfTitles.add("recommended albums")
                    finalShelves.add(
                        HomeShelf(
                            id = "shelf_recommended_albums",
                            title = "Recommended Albums",
                            tracks = diverseAlbums,
                            subtitle = "Full albums matching your taste"
                        )
                    )
                }

                // Made For You: remaining fresh discovery songs not already placed in Quick Picks
                val usedQuickIds = quickPickTracks.mapTo(HashSet()) { it.videoId }
                val quickKeys = quickPickTracks.mapTo(hashSetOf()) { TrackNormalizer.createTrackKey(it.title, it.artist) }
                val madeForYouTracks = ranked(allDiscoveryPool.filter {
                    it.videoId !in usedQuickIds && TrackNormalizer.createTrackKey(it.title, it.uploader) !in quickKeys
                }, 14)
                if (madeForYouTracks.isNotEmpty()) {
                    seenShelfTitles.add("made for you")
                    finalShelves.add(
                        HomeShelf(
                            id = "shelf_made_for_you",
                            title = "Made For You",
                            tracks = madeForYouTracks,
                            subtitle = "More new discoveries beyond your library"
                        )
                    )
                }

                // Remote curated shelves (Home, New Releases, Charts)
                val allRemoteSections = mutableListOf<com.varun.obsidian.core.music.HomeSection>()
                homePage?.let { allRemoteSections.addAll(it.sections) }
                newReleasesPage?.let { allRemoteSections.addAll(it.sections) }
                chartsPage?.let { allRemoteSections.addAll(it.sections) }

                appendRemoteShelves(allRemoteSections, finalShelves, seenShelfTitles)
            }
        } else {
            // Mood / Genre / Podcasts Filter Tab
            try {
                val filteredPage = musicService.getHome("FEmusic_home", filterParams = filterParams)
                homeChips = filteredPage.chips
                continuationToken = filteredPage.continuationToken
                appendRemoteShelves(filteredPage.sections, finalShelves, seenShelfTitles, allowPodcasts = isPodcastTab)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                ObsidianLog.w("Obsidian", "Filtered home fetch failed", e)
            }

            if (isPodcastTab && finalShelves.size < 2) {
                coroutineScope {
                    val showsDeferred = async {
                        discover { musicService.searchYouTubeMusic("popular podcasts").results }.orEmpty()
                    }
                    val episodesDeferred = async {
                        discover { musicService.searchYouTubeMusic("trending podcast episodes").results }.orEmpty()
                    }
                    val shows = showsDeferred.await()
                        .filter { it.type == "podcast" || it.videoId.startsWith("MPSP") || it.type == "playlist" }
                        .map { toHomeTrack(it) }
                    if (shows.isNotEmpty() && seenShelfTitles.add("popular podcasts")) {
                        finalShelves.add(
                            HomeShelf(
                                id = "shelf_podcast_shows",
                                title = "Popular Podcasts",
                                tracks = shows.take(14),
                                subtitle = "Shows to explore"
                            )
                        )
                    }
                    val episodes = episodesDeferred.await()
                        .filter { AudioStreamRepository.isValidYouTubeVideoId(it.videoId) }
                        .map { toHomeTrack(it.copy(type = if (it.type == "podcast") "episode" else it.type)) }
                    if (episodes.isNotEmpty() && seenShelfTitles.add("podcast episodes")) {
                        finalShelves.add(
                            0,
                            HomeShelf(
                                id = "shelf_podcast_episodes",
                                title = "Latest Episodes",
                                tracks = episodes.take(14),
                                subtitle = "Listen now"
                            )
                        )
                    }
                }
            } else if (!isPodcastTab && finalShelves.size < 2 && !categoryLabel.isNullOrBlank()) {
                val topArtist = historyRepository.getTopArtists(2).firstOrNull().orEmpty()
                val songQuery = if (topArtist.isNotBlank()) "$categoryLabel $topArtist" else "$categoryLabel hits music"
                val playlistQuery = "$categoryLabel mood mix"
                coroutineScope {
                    val moodSongsDeferred = async {
                        discover { musicService.searchYouTubeMusic(songQuery, null, YT_SONG_SEARCH_PARAMS).results }.orEmpty()
                    }
                    val moodPlaylistsDeferred = async {
                        discover { musicService.searchYouTubeMusic(playlistQuery).results }.orEmpty()
                    }

                    val moodSongs = moodSongsDeferred.await()
                        .filter { isStrictMusicTrack(it) && it.type in setOf("song", "video") }
                        .filter {
                            val key = TrackNormalizer.createTrackKey(it.title, it.uploader)
                            it.videoId !in knownVideoIds && key !in knownTrackKeys
                        }
                        .map { toHomeTrack(it) }
                    if (moodSongs.isNotEmpty() && seenShelfTitles.add("$categoryLabel picks".lowercase())) {
                        finalShelves.add(
                            0,
                            HomeShelf(
                                id = "shelf_mood_${categoryLabel.lowercase()}",
                                title = "$categoryLabel Picks",
                                tracks = moodSongs.take(12),
                                subtitle = "Fresh $categoryLabel discovery"
                            )
                        )
                    }

                    val moodCollections = moodPlaylistsDeferred.await()
                        .filter { isStrictMusicTrack(it) && (it.type == "playlist" || it.type == "album") }
                        .map { toHomeTrack(it) }
                    if (moodCollections.isNotEmpty() && seenShelfTitles.add("$categoryLabel mixes".lowercase())) {
                        finalShelves.add(
                            HomeShelf(
                                id = "shelf_mood_mixes_${categoryLabel.lowercase()}",
                                title = "$categoryLabel Mixes & Albums",
                                tracks = moodCollections.take(12),
                                subtitle = "Playlists and releases for $categoryLabel"
                            )
                        )
                    }
                }
            }
        }

        if (finalShelves.isEmpty() && !isPodcastTab) {
            try {
                val fallback = discover { musicService.searchYouTubeMusic("Trending Global Music").results }
                val fallbackTracks = fallback.orEmpty().filter {
                    it.type in setOf("song", "video") && isStrictMusicTrack(it) &&
                        AudioStreamRepository.isValidYouTubeVideoId(it.videoId)
                }.map { toHomeTrack(it) }
                if (fallbackTracks.isNotEmpty()) {
                    finalShelves.add(HomeShelf("shelf_fallback", "Trending Music", fallbackTracks))
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                ObsidianLog.w("Obsidian", "Fallback search failed", e)
            }
        }

        if (finalShelves.isEmpty() && !isPodcastTab) {
            throw Exception("Failed to fetch home feed content")
        }

        HomeFeedResult(shelves = finalShelves, continuationToken = continuationToken, chips = homeChips)
    }

    private fun appendRemoteShelves(
        sections: List<com.varun.obsidian.core.music.HomeSection>,
        target: MutableList<HomeShelf>,
        seenShelfTitles: MutableSet<String>,
        allowPodcasts: Boolean = false,
    ) {
        val regionalTitles = listOf("Top Charts", "Trending Now", "Popular Artists", "Featured Playlists", "New Releases")
        var titleIndex = 0
        sections.forEachIndexed { index, section ->
            val tracks = section.items
                .filter { allowPodcasts || isStrictMusicTrack(it) }
                .map { toHomeTrack(it) }
            if (tracks.isNotEmpty()) {
                val rawTitle = section.title.takeIf { it.isNotBlank() && it != "Section" }
                    ?: if (titleIndex < regionalTitles.size) regionalTitles[titleIndex++] else "Recommended"
                val normTitle = rawTitle.lowercase().trim()
                if (seenShelfTitles.add(normTitle)) {
                    target.add(HomeShelf("shelf_remote_$index", rawTitle, tracks, subtitle = section.subtitle))
                }
            }
        }
    }

    suspend fun fetchMoreHome(continuationToken: String, allowPodcasts: Boolean = false): HomeFeedResult = withContext(Dispatchers.IO) {
        try {
            val page = musicService.getHome(continuationToken = continuationToken)
            val remoteShelves = page.sections.mapIndexedNotNull { index, section ->
                val tracks = section.items
                    .filter { allowPodcasts || isStrictMusicTrack(it) }
                    .map { toHomeTrack(it) }
                if (tracks.isNotEmpty()) {
                    HomeShelf("shelf_more_${System.currentTimeMillis()}_$index", section.title, tracks, subtitle = section.subtitle)
                } else null
            }
            HomeFeedResult(shelves = remoteShelves, continuationToken = page.continuationToken, chips = page.chips)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ObsidianLog.w("HomeNetworkService", "Error loading more home shelves", e)
            HomeFeedResult(shelves = emptyList(), continuationToken = null)
        }
    }
}
