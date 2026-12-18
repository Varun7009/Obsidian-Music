package com.varun.obsidian.core.playback

import androidx.media3.common.Player
import com.varun.obsidian.core.data.local.HistoryDao
import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.data.repository.RecommendationProfile
import com.varun.obsidian.core.data.repository.RecommendationTrack
import com.varun.obsidian.core.data.repository.recommendationTrack
import com.varun.obsidian.core.utils.TrackNormalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import androidx.media3.common.MediaItem
import com.varun.obsidian.core.music.MusicService
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Owns the ACTIVE playback session's source context.
 *
 * Architecture (single source of truth chain):
 *
 *   QueueContext (source identity, bounded ID list)
 *     → deterministic QueueSession order (per cycle)
 *       → MATERIALIZED into the Media3 timeline
 *         → ExoPlayer currentMediaItem is the playback authority
 *
 * The shuffle order is materialized into the actual Media3 timeline (native Media3 shuffle
 * stays permanently disabled): the timeline IS the session display order, so every consumer
 * (crossfade engine, skip-to-next, queue UI, artwork/canvas prefetch, MediaSession) reads
 * ONE consistent order with no dual index spaces.
 *
 * Playlist recommendations stay outside the timeline until the final item ends.
 *
 * No-repeat guarantee: each cycle is a Fisher-Yates-Durstenfeld permutation of the source
 * (every track exactly once per cycle). A fresh deterministic cycle (seeded by
 * baseSeed+cycle) is generated when a cycle is exhausted under continuous shuffle.
 */
@Singleton
class QueueManager @Inject constructor(
    private val musicService: MusicService,
    private val historyDao: HistoryDao
) {
    private companion object {
        const val TAG = "QueueManager"
    }

    // ── Session state ────────────────────────────────────────────────────────
    private val loading = MutableStateFlow(false)
    val loadingRadio = loading.asStateFlow()
    var sourceItems: List<MediaItem> = emptyList()
        private set
    private var activeContext: QueueContext? = null
    private var recommendationProfile: RecommendationProfile? = null
    private val feedback = linkedMapOf<String, Pair<String, Int>>()

    fun recordListeningOutcome(item: MediaItem?, positionMs: Long, reason: Int) {
        if (item == null || !isRadioMode) return
        val score = when {
            reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION -> 1
            reason == Player.DISCONTINUITY_REASON_SEEK && positionMs in 0L..30_000L -> -2
            else -> return
        }
        feedback.remove(item.mediaId)
        feedback[item.mediaId] = item.mediaMetadata.artist?.toString().orEmpty() to score
        if (feedback.size > 80) feedback.remove(feedback.keys.first())
    }
    private var shuffleEnabled = false
    private var cycleCount = 0

    // ── Radio continuation state (Unbounded AutoPlay sessions) ───────────────
    private val seenTrackIds = mutableSetOf<String>()
    private val seenCanonicalIds = mutableSetOf<String>()
    private var continuationToken: String? = null
    private var currentSeedId: String? = null
    private var isRadioMode = false
    private var isVideoMode = false

    @Volatile private var fetchMutex = Mutex()

    /** Generation guard: async work from a superseded session must no-op. */
    @Volatile
    var sessionGeneration: Long = 0
        private set

    // ── Context lifecycle ────────────────────────────────────────────────────

    /**
     * Establishes a brand-new session. The previous context, shuffle/cycle state and radio
     * state are fully invalidated — nothing from the old session can leak into the new one.
     * Returns the generation token the caller captures for follow-up async work.
     */
    fun setContext(context: QueueContext, shuffle: Boolean, source: List<MediaItem>): Long {
        val gen = ++sessionGeneration
        loading.value = false
        activeContext = context
        sourceItems = source
        fetchMutex = Mutex()
        shuffleEnabled = shuffle
        cycleCount = 0

        recommendationProfile = null
        feedback.clear()
        seenTrackIds.clear()
        seenCanonicalIds.clear()
        continuationToken = null
        currentSeedId = null
        isVideoMode = context.isVideo
        isRadioMode = !QueueContext.isBounded(context.sourceType) || context.continuesAfterPlaylist
        if (isRadioMode) {
            context.orderedMediaIds.forEach { seenTrackIds.add(it) }
            context.mediaIdAt(context.startIndex)?.let {
                currentSeedId = it
                seenTrackIds.add(it)
            }
        }
        ObsidianLog.d(
            TAG,
            "Session #$gen start: ${context.sourceType} id=${context.sourceId} n=${context.size} shuffle=$shuffle isRadioMode=$isRadioMode isVideo=$isVideoMode"
        )
        return gen
    }

    fun invalidate() {
        val gen = ++sessionGeneration
        loading.value = false
        activeContext = null
        sourceItems = emptyList()
        shuffleEnabled = false
        cycleCount = 0
        recommendationProfile = null
        feedback.clear()
        seenTrackIds.clear()
        seenCanonicalIds.clear()
        continuationToken = null
        currentSeedId = null
        isRadioMode = false
        isVideoMode = false
        ObsidianLog.d(TAG, "Session #$gen invalidated")
    }

    val hasContext: Boolean get() = activeContext != null

    fun currentContext(): QueueContext? = activeContext

    // ── Shuffle session state ────────────────────────────────────────────────

    fun isShuffleEnabled(): Boolean = shuffleEnabled

    fun setShuffleEnabled(enabled: Boolean) {
        shuffleEnabled = enabled
        cycleCount = 0
    }

    /** Deterministic order for the CURRENT cycle (materialized into the timeline). */
    fun currentCycleOrder(count: Int): List<Int> =
        QueueSession.shuffleOrder(count, cycleSeed(count))

    /** Begins a fresh deterministic shuffle cycle (previous cycle fully consumed). */
    fun incrementCycle() {
        cycleCount++
        ObsidianLog.d(TAG, "Shuffle cycle $cycleCount begins (fresh deterministic order)")
    }

    fun cycleSeed(count: Int): Long {
        val base = activeContext?.let { QueueSession.seedFor(it) }
            ?: (currentSeedId?.hashCode()?.toLong() ?: 0L)
        return base + cycleCount * 1_000_003L + count
    }

    // ── Radio continuation (Unbounded AutoPlay sessions: SINGLE_TRACK, SEARCH, HOME_FEED) ──

    /** Updates seen track ids so played tracks are never duplicated in the queue. */
    fun updateCurrentSeed(videoId: String) {
        if (!isRadioMode) return
        seenTrackIds.add(videoId)
    }

    suspend fun loadMoreTracks(): List<MediaItem> {
        val generation = sessionGeneration
        if (!isRadioMode || activeContext == null) return emptyList()
        val seed = currentSeedId ?: return emptyList()

        // An old request must not block the first recommendations for a new shuffle.
        val mutex = fetchMutex
        if (mutex.isLocked) return emptyList()

        return mutex.withLock {
            if (generation != sessionGeneration) return@withLock emptyList()
            try {
                loading.value = true
                val response = musicService.getRadioTracks(seed, continuationToken, isVideoMode = isVideoMode)
                if (generation != sessionGeneration) return@withLock emptyList()
                continuationToken = response.continuationToken

                val newItems = mutableListOf<MediaItem>()
                val source = sourceItems
                val profile = recommendationProfile ?: withContext(Dispatchers.Default) {
                    RecommendationProfile(source.map { item ->
                        val meta = item.mediaMetadata
                        RecommendationTrack(
                            item.mediaId, meta.title?.toString().orEmpty(), meta.artist?.toString().orEmpty(),
                            meta.albumTitle?.toString(), meta.extras?.getString("recordingLanguage"), meta.genre?.toString()
                        )
                    })
                }
                if (generation != sessionGeneration) return@withLock emptyList()
                recommendationProfile = profile
                val recent = try {
                    historyDao.getRecentHistory(40).first()
                } catch (e: android.database.SQLException) {
                    ObsidianLog.w(TAG, "Recent listening unavailable", e)
                    emptyList()
                }
                if (generation != sessionGeneration) return@withLock emptyList()
                val avoid = feedback.filterValues { it.second < 0 }.keys + recent.take(10).map { it.videoId }
                val affinity = recent.groupingBy { TrackNormalizer.normalizeArtist(it.uploader) }.eachCount().toMutableMap()
                for ((artist, score) in feedback.values) {
                    val key = TrackNormalizer.normalizeArtist(artist)
                    affinity[key] = (affinity[key] ?: 0) + score
                }

                suspend fun extractItems(results: List<com.varun.obsidian.core.music.SearchResult>) {
                    val eligible = results.filter {
                        it.type == (if (isVideoMode) "video" else "song") &&
                            AudioStreamRepository.isValidYouTubeVideoId(it.videoId) &&
                            it.videoId !in seenTrackIds && it.canonicalId !in seenCanonicalIds
                    }.distinctBy { it.canonicalId }.associateBy { it.videoId }
                    val ordered = withContext(Dispatchers.Default) {
                        profile.rank(eligible.values.map { it.recommendationTrack() }, 10, affinity, avoid)
                    }
                    if (generation != sessionGeneration) return
                    for (id in ordered) {
                        val track = eligible.getValue(id)
                        newItems.add(musicService.buildMediaItem(track).withQueueEntryId("radio:" + java.util.UUID.randomUUID()))
                        seenTrackIds.add(id)
                        seenCanonicalIds.add(track.canonicalId)
                    }
                }

                extractItems(response.results)
                if (generation != sessionGeneration) return@withLock emptyList()
                if (newItems.isEmpty() && continuationToken == null) {
                    val fallbackSeed = seenTrackIds.lastOrNull { it != seed && it !in avoid &&
                        AudioStreamRepository.isValidYouTubeVideoId(it) } ?: return@withLock emptyList()
                    currentSeedId = fallbackSeed
                    val fallbackResponse = musicService.getRadioTracks(fallbackSeed, null, isVideoMode = isVideoMode)
                    if (generation != sessionGeneration) return@withLock emptyList()
                    continuationToken = fallbackResponse.continuationToken
                    extractItems(fallbackResponse.results)
                    if (generation != sessionGeneration) return@withLock emptyList()
                }

                // Keep seen history bounded so infinite radio never exhausts memory or blocks tracks forever
                if (seenTrackIds.size > 80) {
                    val toRetain = seenTrackIds.toList().takeLast(30)
                    seenTrackIds.clear()
                    seenTrackIds.addAll(toRetain)
                }
                if (seenCanonicalIds.size > 80) {
                    val toRetain = seenCanonicalIds.toList().takeLast(30)
                    seenCanonicalIds.clear()
                    seenCanonicalIds.addAll(toRetain)
                }

                ObsidianLog.d(TAG, "Appended ${newItems.size} continuous radio tracks (isVideo=$isVideoMode)")
                newItems
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                ObsidianLog.w(TAG, "Radio fetch failed", e)
                emptyList()
            } finally {
                if (generation == sessionGeneration) loading.value = false
            }
        }
    }

    /** True when radio continuation is allowed for the active session. */
    fun radioModeActive(): Boolean = isRadioMode
}

internal fun Player.appendRadioTracks(items: List<MediaItem>) {
    val previousCount = mediaItemCount
    if (items.isEmpty() || previousCount == 0) return
    val resume = shouldResumeRadio(playbackState == Player.STATE_ENDED, playWhenReady, currentMediaItemIndex, previousCount)
    addMediaItems(items)
    if (resume && playWhenReady && playbackState == Player.STATE_ENDED && previousCount < mediaItemCount) {
        seekTo(previousCount, 0L)
        prepare()
    }
}
