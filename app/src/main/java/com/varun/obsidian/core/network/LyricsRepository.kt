package com.varun.obsidian.core.network

import com.varun.obsidian.core.data.local.UserPreferencesManager
import com.varun.obsidian.core.data.lyrics.toObsidianLyricLines
import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.core.music.lyrics.LyricsProviderState
import com.varun.obsidian.core.music.lyrics.LyricsSource
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LyricsRepository @Inject constructor(
    private val userPreferencesManager: UserPreferencesManager
) {
    @Volatile
    var lastMatchedSource: LyricsSource? = null
        private set

    private val fetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cacheMutex = Mutex()
    private val lyricsCache = object : LinkedHashMap<String, List<LyricLine>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<LyricLine>>): Boolean = size > MAX_CACHE_ENTRIES
    }
    private val inFlight = mutableMapOf<String, Deferred<List<LyricLine>?>>()

    /** Per-provider-per-song cache: keyed "query:SOURCENAME" → lines. */
    private val perProviderCache = java.util.concurrent.ConcurrentHashMap<String, List<LyricLine>>(64)
    private val trackMatchedSource = java.util.concurrent.ConcurrentHashMap<String, LyricsSource>(32)

    fun getMatchedSourceForTrack(trackName: String, artistName: String): LyricsSource? =
        trackMatchedSource[cacheQueryKey(trackName, artistName)]

    suspend fun getAdvancedLyrics(trackName: String, artistName: String, durationMs: Long = -1): List<LyricLine> {
        if (!userPreferencesManager.syncedLyrics) return emptyList()
        val activeSources = userPreferencesManager.lyricsSources
        if (activeSources.isEmpty()) return emptyList()

        val query = cacheQueryKey(trackName, artistName)
        val deferred: Deferred<List<LyricLine>?> = cacheMutex.withLock {
            lyricsCache[query]?.let { return it }
            inFlight.getOrPut(query) {
                var self: Deferred<List<LyricLine>?>? = null
                val created: Deferred<List<LyricLine>?> = fetchScope.async {
                    try {
                        val result = getAdvancedLyricsInternal(trackName, artistName, durationMs)
                        if (result != null && result.isNotEmpty()) {
                            cacheMutex.withLock { lyricsCache[query] = result }
                            lastMatchedSource?.let { matched ->
                                trackMatchedSource[query] = matched
                                perProviderCache["$query:${matched.name}"] = result
                            }
                        }
                        result
                    } finally {
                        cacheMutex.withLock {
                            val d = self
                            if (d == null || inFlight[query] === d) {
                                inFlight.remove(query)
                            }
                        }
                    }
                }
                self = created
                created
            }
        }
        return deferred.await() ?: emptyList()
    }

    private suspend fun getAdvancedLyricsInternal(trackName: String, artistName: String, durationMs: Long): List<LyricLine>? {
        val result = getAdvancedLyricsWithProgress(trackName, artistName, durationMs)
        return if (result.isNotEmpty()) result else null
    }

    suspend fun getAdvancedLyricsWithProgress(
        trackName: String,
        artistName: String,
        durationMs: Long = -1L,
        videoId: String = "",
        onSourceStarted: ((LyricsSource) -> Unit)? = null,
        onSourceResult: ((LyricsSource, LyricsProviderState, List<LyricLine>?) -> Unit)? = null,
        onSourceCancelled: ((LyricsSource) -> Unit)? = null
    ): List<LyricLine> = withContext(Dispatchers.IO) {
        if (!userPreferencesManager.syncedLyrics) return@withContext emptyList()
        val enabledSet = userPreferencesManager.lyricsSources.mapNotNull { name ->
            LyricsSource.fromName(name) ?: runCatching { LyricsSource.valueOf(name.uppercase()) }.getOrNull()
        }.toSet()
        if (enabledSet.isEmpty()) return@withContext emptyList()

        val savedOrder = userPreferencesManager.lyricsSourceOrder.mapNotNull { name ->
            LyricsSource.fromName(name) ?: runCatching { LyricsSource.valueOf(name.uppercase()) }.getOrNull()
        }
        val activeSources = (savedOrder + LyricsSource.entries)
            .distinct()
            .filter { it in enabledSet }
        if (activeSources.isEmpty()) return@withContext emptyList()

        val query = cacheQueryKey(trackName, artistName)
        cacheMutex.withLock {
            lyricsCache[query]?.let { cached ->
                val src = trackMatchedSource[query]
                if (src != null) onSourceResult?.invoke(src, LyricsProviderState.FOUND, cached)
                return@withContext cached
            }
        }
        val localMatched = java.util.concurrent.atomic.AtomicReference<LyricsSource?>(null)

        try {
            val result = com.varun.obsidian.core.data.lyrics.LyricsRepository.lyrics(
                videoId = videoId,
                title = trackName,
                artist = artistName,
                durationMs = durationMs,
                sources = enabledSet,
                order = activeSources,
                prioritizeSyllableSync = userPreferencesManager.prioritizeSyllableSync,
                onSourceStarted = { source ->
                    onSourceStarted?.invoke(source)
                },
                onSourceResult = { source, res ->
                    val lines = res?.lines?.toObsidianLyricLines()
                    val state = if (lines != null && lines.isNotEmpty()) {
                        val provKey = "$query:${source.name}"
                        perProviderCache[provKey] = lines
                        if (localMatched.compareAndSet(null, source)) {
                            trackMatchedSource[query] = source
                            lastMatchedSource = source
                        }
                        LyricsProviderState.FOUND
                    } else {
                        LyricsProviderState.NOT_FOUND
                    }
                    onSourceResult?.invoke(source, state, lines)
                },
                onSourceCancelled = { source ->
                    onSourceCancelled?.invoke(source)
                }
            )

            if (result != null && result.lines.isNotEmpty()) {
                val obsLines = result.lines.toObsidianLyricLines()
                lastMatchedSource = result.source
                trackMatchedSource[query] = result.source
                cacheMutex.withLock { lyricsCache[query] = obsLines }
                obsLines
            } else {
                emptyList()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            ObsidianLog.e("LyricsRepository", "Error fetching lyrics", e)
            emptyList()
        }
    }

    suspend fun querySpecificSourceWithState(
        source: LyricsSource,
        trackName: String,
        artistName: String,
        durationMs: Long,
        videoId: String = "",
        forceRefresh: Boolean = false
    ): Pair<LyricsProviderState, List<LyricLine>?> = withContext(Dispatchers.IO) {
        val query = cacheQueryKey(trackName, artistName)
        val provKey = "$query:${source.name}"
        if (!forceRefresh) {
            perProviderCache[provKey]?.let { cached ->
                return@withContext LyricsProviderState.FOUND to cached
            }
        } else {
            perProviderCache.remove(provKey)
        }

        try {
            val res = com.varun.obsidian.core.data.lyrics.LyricsRepository.fetchSpecific(
                source = source,
                videoId = videoId,
                title = trackName,
                artist = artistName,
                durationMs = durationMs,
            )
            val lines = res?.lines?.toObsidianLyricLines()
            if (lines != null && lines.isNotEmpty()) {
                perProviderCache[provKey] = lines
                LyricsProviderState.FOUND to lines
            } else {
                LyricsProviderState.NOT_FOUND to null
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            ObsidianLog.w("LyricsRepository", "Failed querying source $source", e)
            LyricsProviderState.UNAVAILABLE to null
        }
    }

    fun getCachedForProvider(trackName: String, artistName: String, source: LyricsSource): List<LyricLine>? =
        perProviderCache["${cacheQueryKey(trackName, artistName)}:${source.name}"]

    private fun cacheQueryKey(trackName: String, artistName: String): String {
        val cleanTitle = trackName.trim()
        val cleanArtist = artistName.trim().takeIf { it.isNotBlank() && !it.equals("Unknown", ignoreCase = true) }.orEmpty()
        return "$cleanTitle - $cleanArtist"
    }

    suspend fun invalidateCache(trackName: String? = null, artistName: String? = null) {
        cacheMutex.withLock {
            if (trackName != null && artistName != null) {
                val prefix = cacheQueryKey(trackName, artistName)
                val keysToRemove = lyricsCache.keys.filter { it.startsWith(prefix) }
                keysToRemove.forEach { lyricsCache.remove(it) }
                val provKeysToRemove = perProviderCache.keys.filter { it.startsWith(prefix) }
                provKeysToRemove.forEach { perProviderCache.remove(it) }
            } else {
                lyricsCache.clear()
                perProviderCache.clear()
            }
        }
    }

    private companion object {
        const val MAX_CACHE_ENTRIES = 32
    }
}