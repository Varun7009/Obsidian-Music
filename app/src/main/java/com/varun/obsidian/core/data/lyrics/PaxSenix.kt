package com.varun.obsidian.core.data.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/** Public synced lyrics plus optional authenticated Spotify and Musixmatch routes. */
object PaxSenix {
    private const val API = "https://api.paxsenix.org"
    private const val PUBLIC_PROXY = "https://lyrics.paxsenix.org"
    private const val CATALOG_SEARCH = "https://amp-api.music.apple.com/v1/catalog/us/search"
    private const val MINIMUM_MATCH_SCORE = 10

    private val tokenMutex = Mutex()
    private val cachedCatalogToken = AtomicReference<String?>(null)

    @Volatile
    private var apiKey: String = ""

    fun setApiKey(value: String) {
        apiKey = normalizePaxSenixApiKey(value)
    }

    suspend fun lyrics(
        title: String,
        artist: String,
        durationMs: Long,
        album: String? = null,
    ): List<LyricLine>? = withContext(Dispatchers.IO) {
        val id = searchPublicCatalogTrackId(title, artist, durationMs)
            ?: return@withContext null
        val url = publicUrl("apple-music/lyrics")
            .addQueryParameter("id", id)
            .addQueryParameter("ttml", "true")
            .build()
        lyricsGet(url.toString())
            ?.let(::parseResponse)
    }

    suspend fun spotifyLyrics(
        title: String,
        artist: String,
        durationMs: Long,
    ): List<LyricLine>? = withContext(Dispatchers.IO) {
        val id = searchTrackId("spotify/search", title, artist, durationMs)
        id?.let {
            apiBody(apiUrl("lyrics/spotify").addQueryParameter("id", it).build())
                ?.let(::parseResponse)
        } ?: genericAuthenticatedLyrics(title, artist, durationMs)
    }

    suspend fun musixmatchLyrics(
        title: String,
        artist: String,
        durationMs: Long,
    ): List<LyricLine>? = withContext(Dispatchers.IO) {
        val query: HttpUrl.Builder.() -> Unit = {
            addQueryParameter("t", title)
            addQueryParameter("a", artist)
            addQueryParameter("d", (durationMs / 1000).toString())
        }
        apiBody(apiUrl("lyrics/musixmatch").apply(query).build())
            ?.let(::parseResponse)
            ?: genericAuthenticatedLyrics(title, artist, durationMs)
    }

    private suspend fun searchPublicCatalogTrackId(
        title: String,
        artist: String,
        durationMs: Long,
    ): String? {
        val token = catalogToken() ?: return null
        val url = CATALOG_SEARCH.toHttpUrl().newBuilder()
            .addQueryParameter("term", "$title $artist")
            .addQueryParameter("types", "songs")
            .addQueryParameter("limit", "10")
            .addQueryParameter("l", "en-US")
            .build()
        val root = lyricsGetAuthorized(url.toString(), token)
            ?.let { runCatching { lyricsJson.parseToJsonElement(it) }.getOrNull() }
            ?: return null
        return bestCandidate(root, title, artist, durationMs)?.id
    }

    private suspend fun catalogToken(): String? = cachedCatalogToken.get() ?: tokenMutex.withLock {
        cachedCatalogToken.get() ?: scrapeCatalogToken()?.also(cachedCatalogToken::set)
    }

    private fun scrapeCatalogToken(): String? {
        val html = lyricsGet("https://music.apple.com/us/browse") ?: return null
        val script = CATALOG_INDEX_JS.find(html)?.groupValues?.get(1) ?: return null
        val scriptBody = lyricsGet(script) ?: return null
        return CATALOG_DEVELOPER_TOKEN.find(scriptBody)?.groupValues?.get(1)
    }

    private suspend fun searchTrackId(
        route: String,
        title: String,
        artist: String,
        durationMs: Long,
    ): String? {
        val root = apiBody(
            apiUrl(route)
                .addQueryParameter("q", "$title $artist")
                .build(),
        )?.let { runCatching { lyricsJson.parseToJsonElement(it) }.getOrNull() }
            ?: return null
        return bestCandidate(root, title, artist, durationMs)?.id
    }

    private suspend fun genericAuthenticatedLyrics(
        title: String,
        artist: String,
        durationMs: Long,
    ): List<LyricLine>? {
        val query: HttpUrl.Builder.() -> Unit = {
            addQueryParameter("title", title)
            addQueryParameter("artist", artist)
            val seconds = durationMs / 1000
            if (seconds > 0) addQueryParameter("duration", seconds.toString())
        }
        return apiBody(apiUrl("lyrics").apply(query).build())?.let(::parseResponse)
    }

    private fun publicUrl(path: String) = PUBLIC_PROXY.toHttpUrl().newBuilder().addPathSegments(path)

    private fun apiUrl(path: String) = API.toHttpUrl().newBuilder().addPathSegments(path)

    private fun apiBody(url: HttpUrl): String? {
        val key = apiKey.takeIf { it.isNotBlank() } ?: return null
        return lyricsGetBearer(url.toString(), key)
    }

    private fun parseResponse(raw: String): List<LyricLine>? {
        val body = runCatching { lyricsJson.parseToJsonElement(raw) }.getOrNull()
        if (body is JsonObject && body["status"]?.let { it is JsonPrimitive && it.booleanOrNull == false } == true) {
            return null
        }
        return ProviderLyrics.parse(raw)
    }

    private fun bestCandidate(
        root: JsonElement,
        title: String,
        artist: String,
        durationMs: Long,
    ): Candidate? = candidates(root)
        .map { candidate -> candidate to score(candidate, title, artist, durationMs) }
        .filter { it.second >= MINIMUM_MATCH_SCORE }
        .maxByOrNull { it.second }
        ?.first

    private fun candidates(element: JsonElement): List<Candidate> {
        val direct = parseCandidates(element)
        if (direct.isNotEmpty()) return direct

        val unwrapped = when (element) {
            is JsonObject -> listOf("data", "results", "songs", "tracks", "items", "candidates")
                .firstNotNullOfOrNull { key -> element[key] }
            else -> null
        } ?: return emptyList()

        return parseCandidates(unwrapped).ifEmpty {
            if (unwrapped is JsonObject) {
                unwrapped.values.flatMap(::candidates)
            } else {
                emptyList()
            }
        }
    }

    private fun parseCandidates(element: JsonElement): List<Candidate> {
        val array = when (element) {
            is JsonArray -> element
            is JsonObject -> element["data"] as? JsonArray
                ?: element["items"] as? JsonArray
                ?: element["tracks"] as? JsonArray
                ?: element["candidates"] as? JsonArray
            else -> null
        } ?: return emptyList()

        return array.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val attributes = obj["attributes"] as? JsonObject
            val id = (obj["id"] as? JsonPrimitive)?.contentOrNull
                ?: (attributes?.get("id") as? JsonPrimitive)?.contentOrNull
                ?: (obj["trackId"] as? JsonPrimitive)?.contentOrNull
                ?: return@mapNotNull null
            val name = (attributes?.get("name") as? JsonPrimitive)?.contentOrNull
                ?: (obj["name"] as? JsonPrimitive)?.contentOrNull
                ?: (obj["title"] as? JsonPrimitive)?.contentOrNull
                ?: (attributes?.get("title") as? JsonPrimitive)?.contentOrNull
                ?: ""
            val artistName = (attributes?.get("artistName") as? JsonPrimitive)?.contentOrNull
                ?: (obj["artistName"] as? JsonPrimitive)?.contentOrNull
                ?: (obj["artist"] as? JsonPrimitive)?.contentOrNull
                ?: extractFirstArtist(obj["artists"])
                ?: ""
            val duration = (attributes?.get("durationInMillis") as? JsonPrimitive)?.longOrNull
                ?: (obj["durationInMillis"] as? JsonPrimitive)?.longOrNull
                ?: (obj["duration_ms"] as? JsonPrimitive)?.longOrNull
                ?: (obj["duration"] as? JsonPrimitive)?.longOrNull?.let { it * 1000 }
            Candidate(id, name, artistName, duration)
        }
    }

    private fun extractFirstArtist(element: JsonElement?): String? = when (element) {
        is JsonArray -> (element.firstOrNull() as? JsonObject)?.get("name")?.let { it as? JsonPrimitive }?.contentOrNull
        is JsonPrimitive -> element.contentOrNull
        else -> null
    }

    private fun score(candidate: Candidate, title: String, artist: String, durationMs: Long): Int {
        val targetTitle = normalize(title)
        val candidateTitle = normalize(candidate.title)
        val targetArtist = normalize(artist)
        val candidateArtist = normalize(candidate.artist)

        var points = 0
        if (candidateTitle == targetTitle) points += 60
        else if (candidateTitle.contains(targetTitle) || targetTitle.contains(candidateTitle)) points += 35

        if (targetArtist.isNotEmpty() && candidateArtist.isNotEmpty()) {
            if (candidateArtist == targetArtist) points += 40
            else if (candidateArtist.contains(targetArtist) || targetArtist.contains(candidateArtist)) points += 25
        }

        if (durationMs > 0 && candidate.durationMs != null && candidate.durationMs > 0) {
            val diff = abs(durationMs - candidate.durationMs)
            when {
                diff <= 1_500 -> points += 30
                diff <= 3_500 -> points += 20
                diff <= 8_000 -> points += 10
                diff > 20_000 -> points -= 25
            }
        }

        return points
    }

    private fun normalize(value: String): String = value.lowercase()
        .replace(Regex("""\(feat\..*?\)|\(ft\..*?\)|\(with.*?\)|\[.*?\]"""), "")
        .replace(Regex("""[^a-z0-9]"""), "")
        .trim()

    private val CATALOG_INDEX_JS = Regex("""/assets/index-[^"]+\.js""")
    private val CATALOG_DEVELOPER_TOKEN = Regex("""(?i)(?:developerToken|jwt)\s*[:=]\s*["']([^"']+)["']""")

    private data class Candidate(
        val id: String,
        val title: String,
        val artist: String,
        val durationMs: Long?,
    )
}

fun normalizePaxSenixApiKey(value: String): String {
    val trimmed = value.trim()
    return if (trimmed.startsWith("Bearer ", ignoreCase = true)) {
        trimmed.substring(7).trim()
    } else {
        trimmed
    }
}
