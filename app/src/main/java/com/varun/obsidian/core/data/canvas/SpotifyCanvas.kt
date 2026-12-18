package com.varun.obsidian.core.data.canvas

import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Searches and retrieves Spotify Canvas .mp4 looping visualizer videos.
 * Obsidian Video Canvas architecture, including:
 * 1. Pathfinder GraphQL search.
 * 2. REST search fallback.
 * 3. Pathfinder GraphQL canvas query.
 * 4. spclient canvaz-cache protobuf fallback with .cnvs.mp4 extraction.
 */
object SpotifyCanvas {

    private const val TAG = "SpotifyCanvas"
    private const val PATHFINDER_CANVAS_URL = "https://api-partner.spotify.com/pathfinder/v2/query"
    private const val PATHFINDER_SEARCH_URL = "https://api-partner.spotify.com/pathfinder/v1/query"
    private const val SEARCH_URL = "https://api.spotify.com/v1/search"
    private const val CANVAS_CACHE_URL = "https://spclient.wg.spotify.com/canvaz-cache/v0/canvases"
    private const val KNOWN_CANVAS_HASH = "575138ab27cd5c1b3e54da54d0a7cc8d85485402de26340c2145f0f6bb5e7a9f"
    private const val PATHFINDER_SEARCH_HASH = "bc1ca2fcd0ba1013a0fc88e6cc4f190af501851e3dafd3e1ef85840297694428"
    private const val SPOTIFY_APP_UA = "Spotify/9.0.34.593 iOS/18.4 (iPhone15,3)"

    internal const val NETWORK_COOLDOWN_MS = 30_000L
    private const val NETWORK_FAILURE_THRESHOLD = 2

    private val CANVAS_URL_REGEX = Regex("""https://[^"'\s\x00-\x1F]+\.cnvs\.mp4""")

    @Volatile private var networkCooldownUntilMs = 0L
    @Volatile private var consecutiveNetworkFailures = 0

    internal fun isNetworkCoolingDown(nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs < networkCooldownUntilMs

    internal fun recordNetworkSuccess() {
        consecutiveNetworkFailures = 0
        networkCooldownUntilMs = 0L
    }

    internal fun recordNetworkFailure(isOfflineOrDns: Boolean = false, nowMs: Long = System.currentTimeMillis()) {
        val next = consecutiveNetworkFailures + 1
        if (isOfflineOrDns || next >= NETWORK_FAILURE_THRESHOLD) {
            networkCooldownUntilMs = nowMs + NETWORK_COOLDOWN_MS
            consecutiveNetworkFailures = 0
        } else {
            consecutiveNetworkFailures = next
        }
    }

    private fun isOfflineOrTransportFailure(e: Exception): Boolean =
        e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.SocketTimeoutException

    private val httpClient = com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun search(
        title: String,
        artist: String,
        spdcCookie: String,
        album: String? = null
    ): String? = withContext(Dispatchers.IO) {
        if (isNetworkCoolingDown()) return@withContext null
        repeat(2) { attempt ->
            val token = SpotifyToken.accessToken(spdcCookie) ?: return@withContext null
            try {
                val uri = searchViaPathfinder(title, artist, album, token)
                    ?: if (!isNetworkCoolingDown()) searchViaRest(title, artist, token) else null
                if (uri == null) return@withContext null
                return@withContext fetchCanvasViaPathfinder(uri, token) ?: fetchCanvasViaCanvaz(uri, token)
            } catch (rejection: Rejected) {
                SpotifyToken.reject(token, rejection.code, rejection.retryAfterSeconds, attempt > 0)
                if (!shouldRefreshCanvas(rejection.code, attempt)) return@withContext null
            }
        }
        null
    }

    private class Rejected(val code: Int, val retryAfterSeconds: Long?) : Exception()

    private fun okhttp3.Response.checkAccess() {
        if (code == 401 || code == 403 || code == 429) {
            throw Rejected(code, header("Retry-After")?.toLongOrNull())
        }
    }

    private suspend fun authHeaders(token: String): Map<String, String> {
        val headers = mutableMapOf(
            "Authorization" to "Bearer $token",
            "User-Agent" to SpotifyToken.CANVAS_UA,
        )
        SpotifyToken.clientToken()?.let { headers["Client-Token"] = it }
        return headers
    }

    private suspend fun searchViaPathfinder(title: String, artist: String, album: String?, token: String): String? {
        val clientToken = SpotifyToken.clientToken() ?: return null
        return try {
            val searchTerm = listOfNotNull(title, artist, album).filter { it.isNotBlank() }.joinToString(" ")
            val variables = JSONObject().apply {
                put("searchTerm", searchTerm)
                put("offset", 0)
                put("limit", 10)
                put("numberOfTopResults", 5)
                put("includeAudiobooks", false)
                put("includePreReleases", false)
            }.toString()

            val extensions = JSONObject().apply {
                put("persistedQuery", JSONObject().apply {
                    put("version", 1)
                    put("sha256Hash", PATHFINDER_SEARCH_HASH)
                })
            }.toString()

            val url = PATHFINDER_SEARCH_URL.toHttpUrl().newBuilder()
                .addQueryParameter("operationName", "searchTracks")
                .addQueryParameter("variables", variables)
                .addQueryParameter("extensions", extensions)
                .build()
                .toString()

            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .header("Client-Token", clientToken)
                .header("App-platform", "WebPlayer")
                .header("Accept", "application/json")
                .header("User-Agent", SpotifyToken.CANVAS_UA)
                .build()

            httpClient.newCall(request).execute().use { response ->
                response.checkAccess()
                if (!response.isSuccessful) return null
                val body = response.body?.string() ?: return null
                val root = JSONObject(body)
                val firstItem = root.optJSONObject("data")
                    ?.optJSONObject("searchV2")
                    ?.optJSONObject("tracksV2")
                    ?.optJSONArray("items")
                    ?.optJSONObject(0)
                    ?.optJSONObject("item")
                    ?.optJSONObject("data") ?: return null

                val uri = firstItem.optString("uri").takeIf { it.isNotBlank() }
                    ?: firstItem.optString("id").takeIf { it.isNotBlank() }?.let { "spotify:track:$it" }
                recordNetworkSuccess()
                uri
            }
        } catch (e: Exception) {
            if (e is Rejected || e is kotlinx.coroutines.CancellationException) throw e
            recordNetworkFailure(isOfflineOrDns = isOfflineOrTransportFailure(e))
            ObsidianLog.w(TAG, "Pathfinder search failed: ${e.message}")
            null
        }
    }

    @Volatile private var liveCanvasHash: String? = null
    @Volatile private var hashCheckedAt = 0L

    private val WEB_PLAYER_SCRIPT_REGEX =
        Regex("""https://open\.spotifycdn\.com/cdn/build/web-player/[A-Za-z0-9._~-]+\.js""")
    private val OPERATION_DECLARATION_REGEX =
        Regex("""["'](\w+)["']\s*,\s*["']query["']\s*,\s*["']([0-9a-f]{64})["']""")

    private fun getCanvasHash(forceRefresh: Boolean = false): String {
        val current = liveCanvasHash
        val age = System.currentTimeMillis() - hashCheckedAt
        if (!forceRefresh && hashCheckedAt != 0L && age < (if (current != null) 12L * 3600 * 1000 else 30L * 60 * 1000)) {
            return current ?: KNOWN_CANVAS_HASH
        }
        hashCheckedAt = System.currentTimeMillis()
        val found = lookupLiveHash()
        if (found != null) {
            liveCanvasHash = found
            return found
        }
        return liveCanvasHash ?: KNOWN_CANVAS_HASH
    }

    private fun lookupLiveHash(): String? {
        return try {
            val req = Request.Builder().url("https://open.spotify.com/").header("User-Agent", SpotifyToken.CANVAS_UA).build()
            val html = httpClient.newCall(req).execute().use { if (it.isSuccessful) it.body?.string() else null } ?: return null
            val scripts = WEB_PLAYER_SCRIPT_REGEX.findAll(html).map { it.value }.distinct().take(8).toList()
            for (script in scripts) {
                val scriptReq = Request.Builder().url(script).header("User-Agent", SpotifyToken.CANVAS_UA).build()
                val js = httpClient.newCall(scriptReq).execute().use { if (it.isSuccessful) it.body?.string() else null } ?: continue
                val match = OPERATION_DECLARATION_REGEX.findAll(js).firstOrNull { it.groupValues[1] == "canvas" }
                if (match != null) {
                    return match.groupValues[2]
                }
            }
            null
        } catch (e: Exception) {
            if (e is Rejected || e is kotlinx.coroutines.CancellationException) throw e
            ObsidianLog.w(TAG, "Lookup live canvas hash failed: ${e.message}")
            null
        }
    }

    private fun normalize(s: String): String =
        s.lowercase().replace(Regex("""[^\p{L}\p{N}\p{M}]"""), "")

    private fun isMatch(gotName: String, gotArtists: List<String>, wantName: String, wantArtist: String): Boolean {
        val normGot = normalize(gotName)
        val normWant = normalize(wantName)
        if (normGot.isNotEmpty() && normWant.isNotEmpty()) {
            if (!normGot.contains(normWant) && !normWant.contains(normGot)) return false
        }
        val normWantArtist = normalize(wantArtist)
        if (normWantArtist.isEmpty()) return true
        return gotArtists.any {
            val normA = normalize(it)
            normA.isNotEmpty() && (normA.contains(normWantArtist) || normWantArtist.contains(normA))
        }
    }

    private suspend fun searchViaRest(title: String, artist: String, token: String): String? {
        try {
            val query = "$title $artist"
            val url = "$SEARCH_URL?q=${URLEncoder.encode(query, "UTF-8")}&type=track&limit=5"
            val requestBuilder = Request.Builder().url(url)
            authHeaders(token).forEach { (k, v) -> requestBuilder.header(k, v) }

            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                response.checkAccess()
                if (!response.isSuccessful) return null
                val body = response.body?.string() ?: return null
                val root = JSONObject(body)
                val items = root.optJSONObject("tracks")?.optJSONArray("items") ?: return null

                for (i in 0 until items.length()) {
                    val track = items.optJSONObject(i) ?: continue
                    val uri = track.optString("uri", "")
                    if (!uri.startsWith("spotify:track:")) continue
                    val name = track.optString("name", "")
                    val artistsArray = track.optJSONArray("artists")
                    val artistsList = mutableListOf<String>()
                    if (artistsArray != null) {
                        for (a in 0 until artistsArray.length()) {
                            artistsArray.optJSONObject(a)?.optString("name")?.let { artistsList.add(it) }
                        }
                    }
                    if (isMatch(name, artistsList, title, artist)) {
                        recordNetworkSuccess()
                        return uri
                    }
                }
                recordNetworkSuccess()
            }
        } catch (e: Exception) {
            if (e is Rejected || e is kotlinx.coroutines.CancellationException) throw e
            recordNetworkFailure(isOfflineOrDns = isOfflineOrTransportFailure(e))
            ObsidianLog.w(TAG, "Spotify REST search failed: ${e.message}")
        }
        return null
    }

    private suspend fun fetchCanvasViaPathfinder(trackUri: String, token: String, isRetry: Boolean = false): String? {
        try {
            val hash = getCanvasHash(forceRefresh = isRetry)
            val bodyJson = JSONObject().apply {
                put("operationName", "canvas")
                put("variables", JSONObject().apply { put("trackUri", trackUri) })
                put("extensions", JSONObject().apply {
                    put("persistedQuery", JSONObject().apply {
                        put("version", 1)
                        put("sha256Hash", hash)
                    })
                })
            }

            val requestBuilder = Request.Builder()
                .url(PATHFINDER_CANVAS_URL)
                .post(bodyJson.toString().toByteArray(Charsets.UTF_8).toRequestBody("application/json".toMediaType()))
                .header("App-platform", "WebPlayer")
                .header("Accept", "application/json")

            authHeaders(token).forEach { (k, v) -> requestBuilder.header(k, v) }

            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                response.checkAccess()
                if (!response.isSuccessful) return null
                val body = response.body?.string() ?: return null
                if (body.contains("PersistedQueryNotFound", ignoreCase = true) && !isRetry) {
                    return fetchCanvasViaPathfinder(trackUri, token, isRetry = true)
                }
                val root = JSONObject(body)
                val canvas = root.optJSONObject("data")
                    ?.optJSONObject("trackUnion")
                    ?.optJSONObject("canvas") ?: return null

                val url = canvas.optString("url", "")
                if (url.startsWith("https://") && (url.contains(".mp4") || url.contains(".cnvs.mp4"))) {
                    return url
                }
            }
        } catch (e: Exception) {
            if (e is Rejected || e is kotlinx.coroutines.CancellationException) throw e
            ObsidianLog.w(TAG, "Pathfinder canvas fetch failed: ${e.message}")
        }
        return null
    }

    private suspend fun fetchCanvasViaCanvaz(trackUri: String, token: String): String? {
        return try {
            val requestBody = encodeCanvasRequest(trackUri)
                .toRequestBody("application/protobuf".toMediaType())
            val requestBuilder = Request.Builder()
                .url(CANVAS_CACHE_URL)
                .post(requestBody)
                .header("Accept", "application/protobuf")
                .header("Accept-Language", "en")

            authHeaders(token).forEach { (k, v) -> requestBuilder.header(k, v) }
            requestBuilder.header("User-Agent", SPOTIFY_APP_UA)

            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                response.checkAccess()
                if (!response.isSuccessful) return null
                val bytes = response.body?.bytes() ?: return null
                CANVAS_URL_REGEX.find(String(bytes, Charsets.ISO_8859_1))?.value
            }
        } catch (e: Exception) {
            if (e is Rejected || e is kotlinx.coroutines.CancellationException) throw e
            ObsidianLog.w(TAG, "canvaz-cache fetch failed: ${e.message}")
            null
        }
    }

    private fun writeVarint(out: ByteArrayOutputStream, value: Int) {
        var v = value
        while ((v and 0x7F.inv()) != 0) {
            out.write((v and 0x7F) or 0x80)
            v = v ushr 7
        }
        out.write(v and 0x7F)
    }

    private fun encodeCanvasRequest(trackUri: String): ByteArray {
        val uriBytes = trackUri.toByteArray(Charsets.UTF_8)
        val trackBuf = ByteArrayOutputStream()
        trackBuf.write(0x0a) // tag 1 (field 1, wire type 2: length-delimited)
        writeVarint(trackBuf, uriBytes.size)
        trackBuf.write(uriBytes)
        val trackBytes = trackBuf.toByteArray()

        val reqBuf = ByteArrayOutputStream()
        reqBuf.write(0x0a) // tag 1 (field 1, wire type 2)
        writeVarint(reqBuf, trackBytes.size)
        reqBuf.write(trackBytes)
        return reqBuf.toByteArray()
    }
}

internal fun shouldRefreshCanvas(code: Int, attempt: Int): Boolean = code == 401 && attempt == 0
