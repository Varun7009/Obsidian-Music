package com.varun.obsidian.core.data.repository

import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.regex.Pattern

enum class SpotifyEntityType {
    PLAYLIST,
    ALBUM,
    TRACK
}

data class SpotifyTarget(
    val type: SpotifyEntityType,
    val id: String,
    val canonicalUrl: String
)

@kotlinx.serialization.Serializable
data class ScrapedTrack(
    val title: String,
    val artist: String,
    val allArtists: String,
    val album: String,
    val durationSec: Int,
    val isExplicit: Boolean?,
    val coverArtUrl: String?,
    val spotifyUri: String,
    val orderIndex: Int,
    val isrc: String? = null,
    val language: String? = null,
    val unavailable: Boolean = false
)

data class ScrapedSpotifyResult(
    val title: String,
    val author: String?,
    val coverArtUrl: String?,
    val target: SpotifyTarget,
    val tracks: List<ScrapedTrack>,
    val verifiedEnd: Boolean = true
)

/**
 * 100% Anonymous, zero-token public Spotify scraper.
 * Extracts tracks from Spotify Playlists, Albums, and Tracks without requiring
 * any login, user credentials, or sp_dc cookies.
 */
object SpotifyScraper {

    private const val TAG = "SpotifyScraper"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private const val PLAYLIST_QUERY_HASH = "91d4c2bc3e0cd1bc672281c4f1f59f43ff55ba726ca04a45810d99bd091f3f0e"

    /**
     * Parses any Spotify URL (web, embed, share, or URI) into a structured [SpotifyTarget].
     */
    fun parseTarget(rawInput: String?): SpotifyTarget? {
        if (rawInput.isNullOrBlank()) return null
        val trimmed = rawInput.trim()

        // 1. URI format: spotify:playlist:xxx, spotify:album:xxx, spotify:track:xxx
        val uriRegex = Regex("""^spotify:(playlist|album|track):([a-zA-Z0-9]{22})$""", RegexOption.IGNORE_CASE)
        val uriMatch = uriRegex.find(trimmed)
        if (uriMatch != null) {
            val typeStr = uriMatch.groupValues[1].uppercase()
            val id = uriMatch.groupValues[2]
            val type = runCatching { SpotifyEntityType.valueOf(typeStr) }.getOrNull()
            if (type != null) {
                return SpotifyTarget(type, id, "https://open.spotify.com/${type.name.lowercase()}/$id")
            }
        }

        // 2. Web URL format: open.spotify.com/(intl-[a-z]+/)?(embed/)?(playlist|album|track)/[id]
        val urlRegex = Regex(
            """^(?:https?://)?open\.spotify\.com/(?:[a-zA-Z]{2,5}-[a-zA-Z]{2,5}/)?(?:embed/)?(playlist|album|track)/([a-zA-Z0-9]{22})/?(?:[?#].*)?$""",
            RegexOption.IGNORE_CASE
        )
        val urlMatch = urlRegex.find(trimmed)
        if (urlMatch != null) {
            val typeStr = urlMatch.groupValues[1].uppercase()
            val id = urlMatch.groupValues[2]
            val type = runCatching { SpotifyEntityType.valueOf(typeStr) }.getOrNull()
            if (type != null) {
                return SpotifyTarget(type, id, "https://open.spotify.com/${type.name.lowercase()}/$id")
            }
        }

        return null
    }

    /**
     * Resolves a raw Spotify input or shortlink (`spotify.link/...` / `spotify.app.link/...`)
     * into a structured [SpotifyTarget].
     */
    suspend fun resolveTarget(rawInput: String?): SpotifyTarget? = withContext(Dispatchers.IO) {
        val trimmed = rawInput?.trim()?.takeIf { it.isNotBlank() } ?: return@withContext null
        parseTarget(trimmed)?.let { return@withContext it }

        if (trimmed.contains("spotify.link/", ignoreCase = true) ||
            trimmed.contains("spotify.app.link/", ignoreCase = true)
        ) {
            val urlStr = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "https://$trimmed"
            var current = urlStr
            repeat(5) {
                val url = runCatching { URL(current) }.getOrNull() ?: return@withContext null
                if (url.protocol != "https" || url.host.lowercase() !in setOf("spotify.link", "spotify.app.link") ||
                    url.userInfo != null || url.port !in listOf(-1, 443)) return@withContext null
                val conn = url.openConnection() as HttpURLConnection
                try {
                    conn.instanceFollowRedirects = false
                    conn.requestMethod = "GET"
                    conn.connectTimeout = 6000
                    conn.readTimeout = 6000
                    conn.setRequestProperty("User-Agent", USER_AGENT)
                    val code = conn.responseCode
                    if (code in 300..399) {
                        val location = conn.getHeaderField("Location").orEmpty().trim()
                        if (location.isBlank()) return@withContext null
                        current = URL(URL(current), location).toString()
                        parseTarget(current)?.let { return@withContext it }
                    } else {
                        return@withContext null
                    }
                } catch (_: Exception) {
                    return@withContext null
                } finally {
                    conn.disconnect()
                }
            }
        }
        parseTarget(trimmed)
    }

    /**
     * Scrapes public metadata and tracks from Spotify anonymously without login or credentials.
     */
    suspend fun scrape(target: SpotifyTarget): ScrapedSpotifyResult = withContext(Dispatchers.IO) {
        val embedUrlStr = "https://open.spotify.com/embed/${target.type.name.lowercase()}/${target.id}"
        val html = fetchHtml(embedUrlStr)

        val nextDataJson = extractNextDataJson(html)
        if (nextDataJson != null) {
            try {
                val preview = parseNextData(target, nextDataJson)
                if (preview.verifiedEnd || target.type != SpotifyEntityType.PLAYLIST) return@withContext preview
                val token = extractSessionToken(nextDataJson, html) ?: fetchAnonymousEmbedToken()
                    ?: return@withContext preview
                return@withContext try {
                    fetchPlaylistViaGraphQL(target, token, preview.title, preview.coverArtUrl, embedUrlStr)
                } catch (e: IOException) {
                    // A preview cannot replace a previously verified snapshot.
                    if (preview.tracks.isEmpty()) throw e
                    preview
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException || e is IOException) throw e
                ObsidianLog.w(TAG, "Unable to parse embed metadata")
            }
        }

        // Fallback for playlists: try anonymous access token regex / token endpoint + GraphQL
        if (target.type == SpotifyEntityType.PLAYLIST) {
            val token = extractAccessTokenRegex(html) ?: fetchAnonymousEmbedToken()
            if (token != null) {
                val (metaTitle, metaCover) = extractMetaFallback(html)
                return@withContext fetchPlaylistViaGraphQL(target, token, metaTitle, metaCover, embedUrlStr)
            }
        }

        throw Exception("Could not retrieve tracks from this Spotify ${target.type.name.lowercase()}. Ensure the link is public and active.")
    }

    private fun fetchHtml(urlString: String): String {
        val url = URL(urlString)
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9")

            val code = conn.responseCode
            if (code == 404) {
                throw Exception("Spotify ${url.path.substringAfterLast("/")} was not found or is private.")
            }
            if (code != 200) {
                throw Exception("Failed to connect to Spotify (HTTP $code). Please check your internet connection.")
            }

            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchAnonymousEmbedToken(): String? {
        val url = URL("https://open.spotify.com/get_access_token?reason=transport&productType=embed")
        val conn = url.openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 6000
            conn.readTimeout = 8000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "application/json")
            if (conn.responseCode != 200) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            if (!body.trimStart().startsWith("{")) return null
            JSONObject(body).optString("accessToken").takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    internal fun extractNextDataJson(html: String): JSONObject? {
        val pattern = Pattern.compile("""<script\b[^>]*\bid=["']__NEXT_DATA__["'][^>]*>(.*?)</script>""", Pattern.DOTALL)
        val matcher = pattern.matcher(html)
        if (matcher.find()) {
            val jsonStr = matcher.group(1)?.trim() ?: return null
            if (!jsonStr.startsWith("{")) return null
            return runCatching { JSONObject(jsonStr) }.getOrNull()
        }
        return null
    }

    private fun extractMetaFallback(html: String): Pair<String?, String?> {
        val titleMatcher = Pattern.compile("""<meta\s+property=["']og:title["']\s+content=["']([^"']+)["']""", Pattern.CASE_INSENSITIVE).matcher(html)
        val coverMatcher = Pattern.compile("""<meta\s+property=["']og:image["']\s+content=["']([^"']+)["']""", Pattern.CASE_INSENSITIVE).matcher(html)
        val title = if (titleMatcher.find()) titleMatcher.group(1)?.takeIf { it.isNotBlank() } else null
        val cover = if (coverMatcher.find()) coverMatcher.group(1)?.takeIf { it.isNotBlank() } else null
        return title to cover
    }

    internal fun extractSessionToken(nextDataJson: JSONObject?, html: String): String? {
        val jsonToken = nextDataJson
            ?.optJSONObject("props")
            ?.optJSONObject("pageProps")
            ?.optJSONObject("state")
            ?.optJSONObject("settings")
            ?.optJSONObject("session")
            ?.text("accessToken")
        return jsonToken ?: extractAccessTokenRegex(html)
    }

    private fun refreshTokenFromEmbed(embedUrlStr: String?): String? {
        if (!embedUrlStr.isNullOrBlank()) {
            val freshHtml = runCatching { fetchHtml(embedUrlStr) }.getOrNull()
            if (freshHtml != null) {
                extractSessionToken(extractNextDataJson(freshHtml), freshHtml)?.let { return it }
            }
        }
        return fetchAnonymousEmbedToken()
    }

    private fun extractAccessTokenRegex(html: String): String? {
        val pattern = Pattern.compile("\"accessToken\"\\s*:\\s*\"([^\"]+)\"")
        val matcher = pattern.matcher(html)
        return if (matcher.find()) matcher.group(1) else null
    }

    internal suspend fun parseNextData(target: SpotifyTarget, root: JSONObject): ScrapedSpotifyResult {
        val props = root.optJSONObject("props") ?: JSONObject()
        val pageProps = props.optJSONObject("pageProps") ?: JSONObject()
        val state = pageProps.optJSONObject("state") ?: JSONObject()
        val data = state.optJSONObject("data") ?: JSONObject()
        val entity = data.optJSONObject("entity") ?: JSONObject()

        val rawTitle = entity.optString("name", "").ifBlank { entity.optString("title", "Untitled") }
        val author = entity.optString("subtitle", "").takeIf { it.isNotBlank() }

        // Cover image resolution
        var coverUrl: String? = null
        val vis = entity.optJSONObject("visualIdentity") ?: data.optJSONObject("visualIdentity")
        val images = vis?.optJSONArray("image")
        if (images != null && images.length() > 0) {
            // Pick highest resolution or last entry
            coverUrl = images.optJSONObject(images.length() - 1)?.optString("url")
                ?: images.optJSONObject(0)?.optString("url")
        }

        val expectedUri = "spotify:${target.type.name.lowercase()}:${target.id}"
        if (entity.text("uri")?.let { it != expectedUri } == true) throw IOException("Incorrect Spotify source.")
        if (target.type == SpotifyEntityType.TRACK) {
            val track = parseRow(entity, 0, coverUrl, fallbackArtist = author)
            return ScrapedSpotifyResult(rawTitle, author, coverUrl, target,
                listOf(track.copy(spotifyUri = expectedUri)))
        }
        val alternate = entity.optJSONObject("tracks")
        val items = entity.optJSONArray("trackList")?.takeIf { it.length() > 0 }
            ?: alternate?.optJSONArray("items") ?: entity.optJSONArray("trackList")
            ?: error("Missing Spotify entries")
        val tracks = List(items.length()) { i ->
            val row = items.optJSONObject(i)
            val track = if (row?.has("track") == true) row.optJSONObject("track") else row
            val album = target.type == SpotifyEntityType.ALBUM
            parseRow(track, i, coverUrl, if (album) rawTitle else null, if (album) author else null)
        }
        val total = listOf(entity.optInt("totalCount", -1), entity.optInt("trackCount", -1),
            entity.optInt("totalTracks", -1), alternate?.optInt("total", -1) ?: -1).maxOrNull() ?: -1
        if (tracks.isEmpty() && total != 0) error("Empty Spotify preview")
        val verified = total == tracks.size && entity.optBoolean("hasNextPage", false).not() &&
            alternate?.text("next") == null
        return ScrapedSpotifyResult(rawTitle, author, coverUrl, target, tracks, verified)
    }

    private fun JSONObject.text(key: String) =
        optString(key, "").trim().takeIf { it.isNotEmpty() && it != "null" }

    internal fun parseRow(row: JSONObject?, index: Int, cover: String? = null, album: String? = null,
                         fallbackArtist: String? = null): ScrapedTrack {
        val item = row ?: JSONObject()
        val uri = item.text("uri").orEmpty()
        val type = item.text("__typename") ?: item.text("type")
        val rawTitle = (item.text("name") ?: item.text("title").orEmpty()).replace('\u00A0', ' ').trim()
        // Keep real spotify:track items that have metadata even when Spotify's anonymous US token flags
        // playability.playable=false, since our catalog can still resolve region-blocked Spotify tracks.
        val unavailable = row == null || (type != null && !type.equals("track", true)) ||
            (uri.isNotEmpty() && !uri.startsWith("spotify:track:")) ||
            rawTitle.isBlank()
        val artists = item.optJSONArray("artists") ?: item.optJSONObject("artists")?.optJSONArray("items")
        val names = (0 until (artists?.length() ?: 0)).mapNotNull {
            val artist = artists?.optJSONObject(it)
            (artist?.text("name") ?: artist?.optJSONObject("profile")?.text("name"))?.replace('\u00A0', ' ')?.trim()
        }.distinct()
        val credits = names.joinToString(", ").ifBlank {
            (item.text("subtitle") ?: fallbackArtist.orEmpty()).replace('\u00A0', ' ').trim()
        }
        val duration = item.optJSONObject("trackDuration")?.optInt("totalMilliseconds")
            ?: item.optInt("duration_ms", item.optInt("duration", 0))
        val rating = item.opt("isExplicit") as? Boolean ?: item.opt("explicit") as? Boolean ?:
            when (item.optJSONObject("contentRating")?.text("label")) {
                "EXPLICIT" -> true
                "CLEAN" -> false
                else -> null
            }
        val disc = item.optJSONObject("albumOfTrack") ?: item.optJSONObject("album")
        return ScrapedTrack(
            title = rawTitle,
            artist = names.firstOrNull() ?: credits,
            allArtists = credits,
            album = (disc?.text("name") ?: album.orEmpty()).replace('\u00A0', ' ').trim(),
            durationSec = duration / 1000,
            isExplicit = rating,
            coverArtUrl = disc?.optJSONObject("coverArt")?.optJSONArray("sources")
                ?.optJSONObject(0)?.text("url") ?: cover,
            spotifyUri = uri,
            orderIndex = index,
            isrc = item.text("isrc") ?: item.optJSONObject("external_ids")?.text("isrc"),
            language = item.text("audioLanguage") ?: item.text("language"),
            unavailable = unavailable
        )
    }

    internal suspend fun readPages(fetch: suspend (Int) -> JSONObject): List<ScrapedTrack> {
        val tracks = mutableListOf<ScrapedTrack>()
        var expected: Int? = null
        val seenEntries = HashSet<String>()
        do {
            currentCoroutineContext().ensureActive()
            val offset = tracks.size
            val page = fetch(offset)
            val total = page.optInt("totalCount", -1)
            val items = page.optJSONArray("items") ?: throw IOException("Missing Spotify page")
            if (page.optInt("offset", offset) != offset || total < 0 || expected?.let { it != total } == true ||
                items.length() > total - offset || (items.length() == 0 && offset < total)) {
                throw IOException("Incomplete or changed Spotify playlist. Try syncing again.")
            }
            expected = total
            for (i in 0 until items.length()) {
                val row = items.optJSONObject(i)
                // uid identifies a playlist occurrence. Duplicate track URIs are valid.
                val uid = row?.text("uid")
                if (uid != null && !seenEntries.add(uid)) throw IOException("Repeated Spotify page")
                val track = row?.optJSONObject("itemV2")?.optJSONObject("data")
                tracks.add(parseRow(track, offset + i))
            }
        } while (tracks.size < total)
        return tracks
    }

    private suspend fun fetchPlaylistViaGraphQL(
        target: SpotifyTarget,
        token: String,
        fallbackTitle: String?,
        fallbackCover: String?,
        embedUrlStr: String? = null,
    ): ScrapedSpotifyResult {
        var playlistTitle = fallbackTitle ?: "Spotify Playlist"
        var coverUrl = fallbackCover
        var accessToken = token
        var refreshed = false
        var revision: String? = null
        val tracks = readPages { offset ->
            val limit = 100
            val variables = JSONObject().apply {
                put("uri", "spotify:playlist:${target.id}")
                put("offset", offset)
                put("limit", limit)
            }.toString()

            val extensions = JSONObject().apply {
                val persistedQuery = JSONObject().apply {
                    put("version", 1)
                    put("sha256Hash", PLAYLIST_QUERY_HASH)
                }
                put("persistedQuery", persistedQuery)
            }.toString()

            val queryUrl = URL(
                "https://api-partner.spotify.com/pathfinder/v1/query?operationName=fetchPlaylist" +
                    "&variables=${URLEncoder.encode(variables, "UTF-8")}" +
                    "&extensions=${URLEncoder.encode(extensions, "UTF-8")}"
            )

            var parsed: JSONObject? = null
            for (attempt in 0..2) {
                currentCoroutineContext().ensureActive()
                val conn = queryUrl.openConnection() as HttpURLConnection
                val code: Int
                val retryAfter: String?
                try {
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = 8000
                    conn.readTimeout = 10000
                    conn.setRequestProperty("Authorization", "Bearer $accessToken")
                    conn.setRequestProperty("User-Agent", USER_AGENT)
                    code = conn.responseCode
                    retryAfter = conn.getHeaderField("Retry-After")
                    if (code == 200) {
                        val body = conn.inputStream.bufferedReader().use { it.readText() }
                        parsed = runCatching { JSONObject(body) }.getOrNull()
                        break
                    }
                } finally {
                    conn.disconnect()
                }
                if (attempt == 2) break
                when {
                    code == 401 && !refreshed -> {
                        refreshed = true
                        val fresh = refreshTokenFromEmbed(embedUrlStr) ?: break
                        if (fresh == accessToken) break
                        accessToken = fresh
                    }
                    code == 429 || code in 500..599 -> {
                        val wait = if (retryAfter == null) 1L shl attempt else retryAfter.toLongOrNull() ?: break
                        if (wait !in 0L..10L) break
                        delay(wait * 1000L)
                    }
                    else -> throw IOException("Spotify playlist request failed (HTTP $code).")
                }
            }
            val playlist = parsed?.optJSONObject("data")?.optJSONObject("playlistV2")
                ?: throw IOException("Unable to fetch Spotify page at entry ${offset + 1}.")
            if ((parsed?.optJSONArray("errors")?.length() ?: 0) > 0 ||
                playlist.text("uri")?.let { it != "spotify:playlist:${target.id}" } == true) {
                throw IOException("Spotify playlist response was incomplete.")
            }
            val version = playlist.text("revisionId")
            if (revision != null && revision != version) throw IOException("Playlist changed while importing.")
            revision = version
            playlistTitle = playlist.text("name") ?: playlistTitle
            coverUrl = playlist.optJSONObject("images")?.optJSONArray("items")?.optJSONObject(0)
                ?.optJSONArray("sources")?.optJSONObject(0)?.text("url") ?: coverUrl
            playlist.optJSONObject("content") ?: throw IOException("Missing Spotify playlist contents.")
        }
        return ScrapedSpotifyResult(playlistTitle, "Spotify", coverUrl, target, tracks)
    }
}
