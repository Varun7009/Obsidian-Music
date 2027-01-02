package com.varun.obsidian.core.data.lyrics

import com.varun.obsidian.core.music.lyrics.LyricsSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Where the player gets its lyrics.
 */
object LyricsRepository {

    /** Lyrics, and which source they turned out to come from. */
    data class Result(val source: LyricsSource, val lines: List<LyricLine>)

    /**
     * [sources] is the user's pick from Settings; anything not in it is not
     * contacted at all. [order] is tried first-to-last.
     *
     * [prioritizeSyllableSync] decides what happens once *something* has come back:
     * off: the highest-priority source's own answer is taken as-is, word-synced or not.
     * on: a line-synced answer is kept only as fallback while searching for word-synced.
     */
    suspend fun lyrics(
        videoId: String,
        title: String,
        artist: String,
        durationMs: Long,
        album: String? = null,
        sources: Set<LyricsSource> = LyricsSource.entries.toSet(),
        order: List<LyricsSource> = LyricsSource.entries,
        prioritizeSyllableSync: Boolean = false,
        isrc: String? = null,
        onSourceStarted: ((LyricsSource) -> Unit)? = null,
        onSourceResult: ((LyricsSource, Result?) -> Unit)? = null,
        onSourceCancelled: ((LyricsSource) -> Unit)? = null,
    ): Result? = coroutineScope {
        val sequence = (order + LyricsSource.offered)
            .distinct()
            .filter { it in sources && !it.hidden }

        val searchTitle = title.forLyricsSearch()
        val searchArtist = artist.artistForLyricsSearch()

        val known = isrc?.takeIf { it.isNotBlank() } ?: isrcs[videoId]
        val needsIsrc = sequence.any {
            it == LyricsSource.BINI_LYRICS || it == LyricsSource.LRC_RED || it == LyricsSource.LYRICS_PLUS
        }
        // Run ISRC identification in parallel so independent providers never stall behind a 2.5 s lookup.
        val hitDeferred: Deferred<BiniLyrics.Hit?>? = if (known == null && needsIsrc) {
            async(Dispatchers.IO) {
                identify(videoId, searchTitle, searchArtist, durationMs, album, sequence)
            }
        } else {
            null
        }
        val documents = SharedDocuments(this)

        val racing: List<Pair<LyricsSource, Deferred<Result?>>> = sequence.map { source ->
            val startMode = if (source == LyricsSource.GENIUS) kotlinx.coroutines.CoroutineStart.LAZY else kotlinx.coroutines.CoroutineStart.DEFAULT
            source to async(Dispatchers.IO, start = startMode) {
                onSourceStarted?.invoke(source)
                try {
                    val srcNeedsIsrc = source == LyricsSource.BINI_LYRICS ||
                        source == LyricsSource.LRC_RED ||
                        source == LyricsSource.LYRICS_PLUS
                    val hit = if (srcNeedsIsrc) hitDeferred?.await() else null
                    val recording = known ?: hit?.isrc?.takeIf { it.isNotBlank() }
                    val found = fetch(
                        source,
                        videoId,
                        searchTitle,
                        searchArtist,
                        durationMs,
                        album,
                        recording,
                        hit,
                        documents::get,
                    )?.let { result(source, it) }
                    onSourceResult?.invoke(source, found)
                    found
                } catch (cancelled: CancellationException) {
                    onSourceCancelled?.invoke(source)
                    throw cancelled
                } catch (_: Exception) {
                    onSourceResult?.invoke(source, null)
                    null
                }
            }
        }

        try {
            if (onSourceResult != null) {
                // Stream all parallel provider states while honoring user order & syllable-sync priority.
                var firstInOrder: Result? = null
                var bestWordSynced: Result? = null
                for ((source, job) in racing) {
                    if ((bestWordSynced != null || firstInOrder != null) && source == LyricsSource.GENIUS) continue
                    val found = runCatching { job.await() }.getOrNull() ?: continue
                    if (firstInOrder == null) firstInOrder = found
                    if (bestWordSynced == null && found.lines.any { it.isWordSynced }) {
                        bestWordSynced = found
                    }
                }
                if (prioritizeSyllableSync) bestWordSynced ?: firstInOrder
                else firstInOrder
            } else {
                var lineSynced: Result? = null
                for ((source, job) in racing) {
                    if (lineSynced != null && source == LyricsSource.GENIUS) continue

                    val found = runCatching { job.await() }.getOrNull() ?: continue
                    if (found.lines.any { it.isWordSynced }) return@coroutineScope found
                    if (!prioritizeSyllableSync && found.lines.any { it.timeMs > 0 }) {
                        return@coroutineScope found
                    }
                    if (lineSynced == null) lineSynced = found
                }
                lineSynced
            }
        } finally {
            hitDeferred?.cancel()
            racing.forEach { it.second.cancel() }
            documents.cancel()
        }
    }

    /** Dedicated single-source fetcher used when a provider is selected on demand. */
    suspend fun fetchSpecific(
        source: LyricsSource,
        videoId: String,
        title: String,
        artist: String,
        durationMs: Long,
        album: String? = null,
        isrc: String? = null,
    ): Result? = coroutineScope {
        val searchTitle = title.forLyricsSearch()
        val searchArtist = artist.artistForLyricsSearch()
        val known = isrc?.takeIf { it.isNotBlank() } ?: isrcs[videoId]
        val needsIsrc = LyricsSource.BINI_LYRICS in listOf(source) ||
            source == LyricsSource.LRC_RED ||
            source == LyricsSource.LYRICS_PLUS
        val hit = if (known == null && needsIsrc) {
            identify(videoId, searchTitle, searchArtist, durationMs, album, listOf(LyricsSource.BINI_LYRICS))
        } else null
        val recording = known ?: hit?.isrc?.takeIf { it.isNotBlank() }
        val documents = SharedDocuments(this)

        try {
            fetch(source, videoId, searchTitle, searchArtist, durationMs, album, recording, hit, documents::get)
                ?.let { result(source, it) }
        } finally {
            documents.cancel()
        }
    }

    private suspend fun fetch(
        source: LyricsSource,
        videoId: String,
        title: String,
        artist: String,
        durationMs: Long,
        album: String?,
        isrc: String?,
        hit: BiniLyrics.Hit?,
        get: suspend (String) -> String?,
    ): List<LyricLine>? {
        val found = when (source) {
            LyricsSource.LRC_RED -> LrcRed.lyrics(title, artist, durationMs, isrc, get)
            LyricsSource.BETTER_LYRICS -> BetterLyrics.lyrics(title, artist, durationMs, album)
            LyricsSource.BETTER_LYRICS_PORTATO -> BetterLyrics.portato(title, artist, durationMs, album)
            LyricsSource.LYRICS_PLUS -> LyricsPlus.lyrics(title, artist, durationMs, album, isrc)
            LyricsSource.BINI_LYRICS ->
                (hit?.let { BiniLyrics.lyricsFor(it, get) }
                    ?: BiniLyrics.lyrics(title, artist, durationMs, album, isrc, get))
                    ?.also { remember(videoId, it.isrc) }
                    ?.lines
            LyricsSource.UNISON -> Unison.lyrics(title, artist, durationMs, album)
            LyricsSource.YOUTUBE_TRANSCRIPT -> YouTubeTranscriptLyrics.lyrics(videoId)
            LyricsSource.YOUTUBE_MUSIC -> YouTubeMusicLyrics.lyrics(videoId)
            LyricsSource.LRCLIB -> LrcLib.lyrics(title, artist, durationMs)
            LyricsSource.MUSIXMATCH -> Musixmatch.lyrics(title, artist, durationMs)
            LyricsSource.PAXSENIX -> PaxSenix.lyrics(title, artist, durationMs, album)
            LyricsSource.PAXSENIX_SPOTIFY -> PaxSenix.spotifyLyrics(title, artist, durationMs)
            LyricsSource.PAXSENIX_MUSIXMATCH -> PaxSenix.musixmatchLyrics(title, artist, durationMs)
            LyricsSource.KUGOU -> KuGou.lyrics(title, artist, durationMs, album)
            LyricsSource.MEGALOBIZ -> Megalobiz.lyrics(title, artist)
            LyricsSource.GENIUS -> Genius.lyrics(title, artist)
        }
        return found
    }

    private fun result(source: LyricsSource, lines: List<LyricLine>) =
        Result(source, lines.withBackgroundVocals())

    private const val IDENTIFY_TIMEOUT_MS = 2_500L

    private suspend fun identify(
        videoId: String,
        title: String,
        artist: String,
        durationMs: Long,
        album: String?,
        sequence: List<LyricsSource>,
    ): BiniLyrics.Hit? {
        if (LyricsSource.BINI_LYRICS !in sequence && LyricsSource.LRC_RED !in sequence && LyricsSource.LYRICS_PLUS !in sequence) return null
        val hit = withTimeoutOrNull(IDENTIFY_TIMEOUT_MS) {
            runCatching { BiniLyrics.identify(title, artist, durationMs, album) }.getOrNull()
        }
        if (hit == null) return null
        remember(videoId, hit.isrc)
        return hit
    }

    private const val REMEMBERED = 100

    private val isrcs: MutableMap<String, String> = Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(REMEMBERED, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, String>) = size > REMEMBERED
        },
    )

    private fun remember(videoId: String, isrc: String?) {
        if (isrc.isNullOrBlank() || videoId.isEmpty()) return
        isrcs.put(videoId, isrc)
    }

    private class SharedDocuments(private val scope: CoroutineScope) {
        private val inFlight = ConcurrentHashMap<String, Deferred<String?>>()

        suspend fun get(url: String): String? =
            inFlight.computeIfAbsent(url) { scope.async(Dispatchers.IO) { lyricsGet(url) } }.await()

        fun cancel() = inFlight.values.forEach { it.cancel() }
    }
}
