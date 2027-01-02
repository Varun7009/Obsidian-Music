package com.varun.obsidian.core.data.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * Word-synced TTML lookup matching on recording/ISRC or track metadata.
 */
object BiniLyrics {

    private const val BASE = "https://lyrics-api.binimum.org/"

    data class Match(val isrc: String?, val lines: List<LyricLine>)

    internal suspend fun identify(
        title: String,
        artist: String,
        durationMs: Long,
        album: String? = null,
        isrc: String? = null,
    ): Hit? = withContext(Dispatchers.IO) {
        val url = BASE.toHttpUrl().newBuilder()
            .apply {
                if (!isrc.isNullOrBlank()) {
                    addQueryParameter("isrc", isrc)
                } else {
                    addQueryParameter("track", title)
                    addQueryParameter("artist", artist)
                    if (!album.isNullOrBlank()) addQueryParameter("album", album)
                    val seconds = durationMs / 1000
                    if (seconds > 0) addQueryParameter("duration", seconds.toString())
                }
            }
            .build()

        val body = lyricsGet(url.toString()) ?: return@withContext null
        val response = runCatching { lyricsJson.decodeFromString<Response>(body) }.getOrNull()
            ?: return@withContext null
        val candidates = response.results.orEmpty()
        if (candidates.isEmpty()) return@withContext null
        if (!isrc.isNullOrBlank()) return@withContext candidates.firstOrNull { it.isrc.equals(isrc, ignoreCase = true) } ?: candidates.firstOrNull()
        val normTitle = title.lowercase().filter { it.isLetterOrDigit() }
        val normArtist = artist.lowercase().filter { it.isLetterOrDigit() }
        val expectedSec = (durationMs / 1000L).toInt().takeIf { it > 0 }
        candidates
            .filter { hit ->
                val hitDur = hit.duration?.takeIf { it > 0 }
                expectedSec == null || hitDur == null || kotlin.math.abs(hitDur - expectedSec) <= 15
            }
            .maxByOrNull { hit ->
                val hTitle = hit.trackName.orEmpty().lowercase().filter { it.isLetterOrDigit() }
                val hArtist = hit.artistName.orEmpty().lowercase().filter { it.isLetterOrDigit() }
                var score = 0
                if (normTitle.isNotEmpty() && hTitle == normTitle) score += 5
                else if (normTitle.isNotEmpty() && (hTitle.contains(normTitle) || normTitle.contains(hTitle))) score += 2
                if (normArtist.isNotEmpty() && hArtist == normArtist) score += 5
                else if (normArtist.isNotEmpty() && (hArtist.contains(normArtist) || normArtist.contains(hArtist))) score += 2
                if (expectedSec != null && hit.duration != null && kotlin.math.abs(hit.duration - expectedSec) <= 4) score += 2
                score
            }
            ?.takeIf { hit ->
                val hTitle = hit.trackName.orEmpty().lowercase().filter { it.isLetterOrDigit() }
                val hArtist = hit.artistName.orEmpty().lowercase().filter { it.isLetterOrDigit() }
                val titleOk = normTitle.isEmpty() || hTitle == normTitle || hTitle.contains(normTitle) || normTitle.contains(hTitle)
                val artistOk = normArtist.isEmpty() || hArtist == normArtist || hArtist.contains(normArtist) || normArtist.contains(hArtist)
                titleOk && artistOk
            }
    }

    suspend fun lyricsFor(
        hit: Hit,
        get: suspend (String) -> String? = { lyricsGet(it) },
    ): Match? = withContext(Dispatchers.IO) {
        val document = hit.lyricsUrl?.takeIf { it.isNotBlank() } ?: return@withContext null
        val ttml = get(document) ?: return@withContext null
        val lines = TtmlLyrics.parse(ttml).takeIf { it.isNotEmpty() } ?: return@withContext null
        Match(hit.isrc?.takeIf { it.isNotBlank() }, lines)
    }

    suspend fun lyrics(
        title: String,
        artist: String,
        durationMs: Long,
        album: String? = null,
        isrc: String? = null,
        get: suspend (String) -> String? = { lyricsGet(it) },
    ): Match? = identify(title, artist, durationMs, album, isrc)?.let { lyricsFor(it, get) }

    @Serializable
    data class Response(
        val total: Int? = null,
        val source: String? = null,
        val results: List<Hit>? = null,
    )

    @Serializable
    data class Hit(
        @SerialName("track_name") val trackName: String? = null,
        @SerialName("artist_name") val artistName: String? = null,
        @SerialName("album_name") val albumName: String? = null,
        val duration: Int? = null,
        val isrc: String? = null,
        @SerialName("timing_type") val timingType: String? = null,
        val lyricsUrl: String? = null,
    )
}
