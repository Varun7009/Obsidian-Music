package com.varun.obsidian.core.data.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/** Rich word timing, with line-synced fallback, from Musixmatch's web API. */
object Musixmatch {

    private const val BASE = "https://apic.musixmatch.com/ws/1.1"
    private const val APP_ID = "mobile-app-v1.0"
    private const val SEARCH_PAGE = "https://www.musixmatch.com/search"
    private const val BROWSER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val tokenMutex = Mutex()
    private val cachedSecret = AtomicReference<String?>(null)
    private val cachedToken = AtomicReference<String?>(null)
    private val processGuid = UUID.randomUUID().toString()

    private val client by lazy {
        com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
            .callTimeout(8, TimeUnit.SECONDS)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    suspend fun lyrics(
        title: String,
        artist: String,
        durationMs: Long,
    ): List<LyricLine>? = withContext(Dispatchers.IO) {
        val seconds = (durationMs / 1000).toInt()
        val track = bestTrack(title, artist, seconds) ?: return@withContext null

        if (track.hasRichSync != 0) {
            val rich = fetchRichSync(track.trackId)
            if (!rich.isNullOrEmpty()) return@withContext rich
        }
        if (track.hasSubtitles != 0) {
            val subtitles = fetchSubtitles(track.trackId)
            if (!subtitles.isNullOrEmpty()) return@withContext subtitles
        }
        null
    }

    private suspend fun bestTrack(title: String, artist: String, seconds: Int): Track? {
        val candidates = search(title, artist) ?: return null
        val scored = candidates
            .filter { it.hasSubtitles != 0 || it.hasRichSync != 0 }
            .map { it to score(it, title, artist, seconds) }
            .filter { it.second >= 10 }
            .sortedByDescending { it.second }
        return scored.firstOrNull()?.first
    }

    private suspend fun search(title: String, artist: String): List<Track>? {
        val cleanTitle = title.clean()
        val cleanArtist = artist.clean()
        val exact = searchWith(
            listOf("q_track" to cleanTitle, "q_artist" to cleanArtist, "s_track_rating" to "desc"),
        )
        if (!exact.isNullOrEmpty()) return exact

        return searchWith(
            listOf("q" to "$cleanArtist $cleanTitle".trim(), "s_track_rating" to "desc"),
        )
    }

    private suspend fun searchWith(parameters: List<Pair<String, String>>): List<Track>? {
        val token = token() ?: return null
        val query = parameters + listOf("usertoken" to token, "app_id" to APP_ID)
        val body = get("track.search", query) ?: return null
        val response = runCatching { lyricsJson.decodeFromString<SearchResponse>(body) }.getOrNull()
            ?: return null
        return response.message?.body?.trackList?.mapNotNull { it.track }
    }

    private suspend fun fetchRichSync(trackId: Long): List<LyricLine>? {
        val token = token() ?: return null
        val query = listOf("track_id" to trackId.toString(), "usertoken" to token, "app_id" to APP_ID)
        val body = get("track.richsync.get", query) ?: return null
        val response = runCatching { lyricsJson.decodeFromString<RichSyncResponse>(body) }.getOrNull()
            ?: return null
        val raw = response.message?.body?.richsync?.richsyncBody ?: return null
        val lines = runCatching { lyricsJson.decodeFromString<List<RichSyncLine>>(raw) }.getOrNull()
            ?: return null
        return parseRichSync(lines).takeIf { it.isNotEmpty() }
    }

    private suspend fun fetchSubtitles(trackId: Long): List<LyricLine>? {
        val token = token() ?: return null
        val query = listOf("track_id" to trackId.toString(), "usertoken" to token, "app_id" to APP_ID)
        val body = get("track.subtitle.get", query) ?: return null
        val response = runCatching { lyricsJson.decodeFromString<SubtitleResponse>(body) }.getOrNull()
            ?: return null
        val raw = response.message?.body?.subtitle?.subtitleBody ?: return null
        return LrcLib.parseLrc(raw).takeIf { it.isNotEmpty() }
    }

    private fun parseRichSync(lines: List<RichSyncLine>): List<LyricLine> {
        val parsed = lines.mapNotNull { line ->
            val startMs = (line.ts * 1000).toLong()
            val endMs = (line.te * 1000).toLong()
            val rawWords = line.l.orEmpty()
            val runs = rawWords.mapNotNull { word ->
                val from = (word.o * 1000).toLong()
                val wordStart = startMs + from
                val wordEnd = wordStart + (word.d * 1000).toLong()
                TimedRun(wordStart, wordEnd, word.c).takeIf { word.c.isNotEmpty() }
            }
            val words = wordsFromRuns(runs)
            if (words.isEmpty()) return@mapNotNull null
            LyricLine(
                timeMs = minOf(startMs, words.first().startMs),
                text = words.joinToString(" ") { it.text },
                words = words,
                sungUntilMs = maxOf(endMs, words.last().endMs),
            )
        }.sortedBy { it.timeMs }
        return parsed.withInstrumentalGaps()
    }

    private suspend fun get(endpoint: String, parameters: List<Pair<String, String>>): String? {
        val base = "$BASE/$endpoint"
        val signedUrl = sign(base, parameters) ?: return null
        val request = Request.Builder()
            .url(signedUrl)
            .header("User-Agent", BROWSER_AGENT)
            .header("Accept", "application/json")
            .build()
        return runCatching {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) response.body?.string() else null
            }
        }.getOrNull()
    }

    private suspend fun token(): String? = cachedToken.get() ?: tokenMutex.withLock {
        cachedToken.get() ?: fetchToken()?.also(cachedToken::set)
    }

    private suspend fun fetchToken(): String? {
        val query = listOf("app_id" to APP_ID, "guid" to processGuid)
        val body = get("token.get", query) ?: return null
        val response = runCatching { lyricsJson.decodeFromString<TokenResponse>(body) }.getOrNull()
            ?: return null
        return response.message?.body?.userToken?.takeIf { it.isNotBlank() }
    }

    private suspend fun sign(url: String, parameters: List<Pair<String, String>>): String? {
        val secret = secret() ?: return null
        val fullUrl = url.toHttpUrl().newBuilder().apply {
            parameters.forEach { (name, value) -> addQueryParameter(name, value) }
        }.build().toString()

        val date = SimpleDateFormat("yyyyMMdd", Locale.ROOT).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())
        val message = (fullUrl + date).toByteArray(Charsets.UTF_8)
        val mac = Mac.getInstance("HmacSHA1").apply {
            init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA1"))
        }
        val signature = Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(message))
        return fullUrl.toHttpUrl().newBuilder().addQueryParameter("signature", signature)
            .addQueryParameter("signature_protocol", "sha1")
            .build().toString()
    }

    private suspend fun secret(): String? = cachedSecret.get() ?: tokenMutex.withLock {
        cachedSecret.get() ?: scrapeSecret()?.also(cachedSecret::set)
    }

    private fun scrapeSecret(): String? {
        val request = Request.Builder()
            .url(SEARCH_PAGE)
            .header("User-Agent", BROWSER_AGENT)
            .build()
        val html = runCatching {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) response.body?.string() else null
            }
        }.getOrNull() ?: return null

        val match = SCRIPT_SRC.findAll(html).firstNotNullOfOrNull { script ->
            val src = script.groupValues[1]
            val absolute = if (src.startsWith("http")) src else "https://www.musixmatch.com$src"
            val body = runCatching {
                val scriptRequest = Request.Builder().url(absolute).header("User-Agent", BROWSER_AGENT).build()
                client.newCall(scriptRequest).execute().use { response ->
                    if (response.isSuccessful) response.body?.string() else null
                }
            }.getOrNull() ?: return@firstNotNullOfOrNull null
            SECRET_PATTERN.find(body)?.groupValues?.get(1)
        }
        return match
    }

    private fun score(candidate: Track, title: String, artist: String, seconds: Int): Int {
        val targetTitle = title.normalize()
        val candidateTitle = candidate.trackName.normalize()
        val targetArtist = artist.normalize()
        val candidateArtist = candidate.artistName.normalize()

        var points = 0
        if (candidateTitle == targetTitle) points += 60
        else if (candidateTitle.contains(targetTitle) || targetTitle.contains(candidateTitle)) points += 35

        if (targetArtist.isNotEmpty() && candidateArtist.isNotEmpty()) {
            if (candidateArtist == targetArtist) points += 40
            else if (candidateArtist.contains(targetArtist) || targetArtist.contains(candidateArtist)) points += 25
        }

        if (seconds > 0 && candidate.trackLength > 0) {
            val diff = abs(seconds - candidate.trackLength)
            when {
                diff <= 2 -> points += 30
                diff <= 5 -> points += 20
                diff <= 10 -> points += 10
                diff > 30 -> points -= 25
            }
        }
        return points
    }

    private fun String.clean(): String = this
        .replace(Regex("""\(feat\..*?\)|\(ft\..*?\)|\(with.*?\)|\[.*?\]""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s+"""), " ")
        .trim()
        .ifBlank { this }

    private fun String.normalize(): String = lowercase(Locale.ROOT)
        .replace(Regex("""\(feat\..*?\)|\(ft\..*?\)|\(with.*?\)|\[.*?\]"""), "")
        .replace(Regex("""[^a-z0-9]"""), "")
        .trim()

    private val SCRIPT_SRC = Regex("""<script[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val SECRET_PATTERN = Regex("""["']([a-f0-9]{32})["']""")

    @Serializable
    private data class SearchResponse(val message: SearchMessage? = null)

    @Serializable
    private data class SearchMessage(val body: SearchBody? = null)

    @Serializable
    private data class SearchBody(@SerialName("track_list") val trackList: List<TrackContainer>? = null)

    @Serializable
    private data class TrackContainer(val track: Track? = null)

    @Serializable
    private data class Track(
        @SerialName("track_id") val trackId: Long = 0L,
        @SerialName("track_name") val trackName: String = "",
        @SerialName("artist_name") val artistName: String = "",
        @SerialName("track_length") val trackLength: Int = 0,
        @SerialName("has_subtitles") val hasSubtitles: Int = 0,
        @SerialName("has_richsync") val hasRichSync: Int = 0,
    )

    @Serializable
    private data class TokenResponse(val message: TokenMessage? = null)

    @Serializable
    private data class TokenMessage(val body: TokenBody? = null)

    @Serializable
    private data class TokenBody(@SerialName("user_token") val userToken: String? = null)

    @Serializable
    private data class SubtitleResponse(val message: SubtitleMessage? = null)

    @Serializable
    private data class SubtitleMessage(val body: SubtitleBody? = null)

    @Serializable
    private data class SubtitleBody(val subtitle: SubtitleData? = null)

    @Serializable
    private data class SubtitleData(@SerialName("subtitle_body") val subtitleBody: String? = null)

    @Serializable
    private data class RichSyncResponse(val message: RichSyncMessage? = null)

    @Serializable
    private data class RichSyncMessage(val body: RichSyncBody? = null)

    @Serializable
    private data class RichSyncBody(val richsync: RichSyncData? = null)

    @Serializable
    private data class RichSyncData(@SerialName("richsync_body") val richsyncBody: String? = null)

    @Serializable
    private data class RichSyncLine(val ts: Double, val te: Double, val l: List<RichSyncWord>? = null)

    @Serializable
    private data class RichSyncWord(val c: String, val o: Double, val d: Double)
}
