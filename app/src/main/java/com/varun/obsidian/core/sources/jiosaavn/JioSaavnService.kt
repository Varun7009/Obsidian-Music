package com.varun.obsidian.core.sources.jiosaavn

import android.util.Base64
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

data class SaavnSongItem(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationSec: Int?,
    val image: String,
    val encryptedMediaUrl: String,
    val supports320: Boolean,
    val isExplicit: Boolean
)

data class SaavnStream(
    val url: String,
    val kbps: Int?
)

object JioSaavnService {
    private const val TAG = "JioSaavnService"
    private const val BASE_URL = "https://www.jiosaavn.com/api.php"
    internal const val COOLDOWN_MS = 45_000L
    internal const val FAILURE_THRESHOLD = 3

    private val httpClient = com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    @Volatile private var cooldownUntilMs = 0L
    @Volatile private var consecutiveFailures = 0

    internal fun isCoolingDown(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs < cooldownUntilMs

    internal fun recordSuccess() {
        consecutiveFailures = 0
        cooldownUntilMs = 0L
    }

    internal fun recordFailure(nowMs: Long = System.currentTimeMillis()) {
        val next = consecutiveFailures + 1
        if (next >= FAILURE_THRESHOLD) {
            cooldownUntilMs = nowMs + COOLDOWN_MS
            consecutiveFailures = 0
        } else {
            consecutiveFailures = next
        }
    }

    private suspend fun fetchSaavnJson(url: String, actionLabel: String): JSONObject? {
        if (isCoolingDown()) return null
        var lastError: Exception? = null
        for (attempt in 0..1) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                    .header("Accept", "application/json")
                    .header("X-Forwarded-For", "49.36.0.1")
                    .build()

                return httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        if (resp.code >= 500 || resp.code == 429) recordFailure()
                        return null
                    }
                    val body = resp.body?.string().orEmpty()
                    val json = JSONObject(body)
                    recordSuccess()
                    json
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                lastError = e
                val retryable = e is java.net.SocketTimeoutException || e is java.net.SocketException
                if (attempt == 0 && retryable) {
                    delay(250L)
                    continue
                }
                break
            }
        }
        recordFailure()
        ObsidianLog.w(TAG, "Saavn $actionLabel error: ${lastError?.message}")
        return null
    }

    private fun decryptUrl(encryptedUrl: String): String {
        if (encryptedUrl.isBlank()) return ""
        return try {
            val key = "38346591" // DES 8-byte key
            val secretKey = SecretKeySpec(key.toByteArray(Charsets.UTF_8), "DES")
            val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey)
            val decodedBytes = Base64.decode(encryptedUrl, Base64.DEFAULT)
            val decryptedBytes = cipher.doFinal(decodedBytes)
            String(decryptedBytes, Charsets.UTF_8).trim()
        } catch (e: Exception) {
            ObsidianLog.e(TAG, "JioSaavn URL decryption failed: ${e.message}")
            ""
        }
    }

    internal fun selectBestSaavnStream(decryptedUrl: String, supports320: Boolean): SaavnStream? {
        if (decryptedUrl.isBlank()) return null
        val rendition = Regex(
            "_(48|96|160|320)\\.(mp4|aac|mp3)(?=[?#]|$)",
            RegexOption.IGNORE_CASE,
        ).find(decryptedUrl) ?: return SaavnStream(decryptedUrl, null)

        val offered = rendition.groupValues[1].toIntOrNull()
        if (!supports320) return SaavnStream(decryptedUrl, offered)

        val extension = rendition.groupValues[2]
        return SaavnStream(
            decryptedUrl.replaceRange(rendition.range, "_320.$extension"),
            320,
        )
    }

    suspend fun searchSongs(query: String): List<SaavnSongItem> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext emptyList()

        val url = "$BASE_URL?__call=search.getResults&_format=json&_marker=0&api_version=4&ctx=android&q=${java.net.URLEncoder.encode(trimmed, "UTF-8")}&p=1&n=10"
        val json = fetchSaavnJson(url, "search") ?: return@withContext emptyList()
        val resultsArr = json.optJSONArray("results") ?: JSONArray()
        val items = mutableListOf<SaavnSongItem>()

        for (i in 0 until resultsArr.length()) {
            val obj = resultsArr.optJSONObject(i) ?: continue
            val moreInfo = obj.optJSONObject("more_info") ?: JSONObject()
            val artistMap = moreInfo.optJSONObject("artistMap") ?: JSONObject()
            val primaryArtistsArr = artistMap.optJSONArray("primary_artists") ?: JSONArray()

            val artists = mutableListOf<String>()
            for (a in 0 until primaryArtistsArr.length()) {
                primaryArtistsArr.optJSONObject(a)?.optString("name")?.let { if (it.isNotBlank()) artists.add(it) }
            }
            val artistName = artists.joinToString(", ").ifBlank { obj.optString("artist", "Unknown Artist") }
            val durSec = moreInfo.optString("duration", "").toIntOrNull()
            val has320 = moreInfo.optString("320kbps", "false").equals("true", ignoreCase = true)
            val encUrl = moreInfo.optString("encrypted_media_url", "")
            val explicit = obj.optString("explicit_content", "0") == "1"

            items.add(
                SaavnSongItem(
                    id = obj.optString("id", ""),
                    title = obj.optString("title", ""),
                    artist = artistName,
                    album = moreInfo.optString("album", ""),
                    durationSec = durSec,
                    image = obj.optString("image", "").replace(Regex("150x150|50x50"), "500x500"),
                    encryptedMediaUrl = encUrl,
                    supports320 = has320,
                    isExplicit = explicit
                )
            )
        }
        items
    }

    suspend fun getStreamUrl(saavnSongId: String): SaavnStream? = withContext(Dispatchers.IO) {
        val url = "$BASE_URL?__call=song.getDetails&_format=json&_marker=0&api_version=4&ctx=android&pids=$saavnSongId"
        val json = fetchSaavnJson(url, "getStreamUrl") ?: return@withContext null

        // Could be {"songs": [...]} or {"<saavnSongId>": {...}}
        val songObj = json.optJSONArray("songs")?.optJSONObject(0)
            ?: json.optJSONObject(saavnSongId)
            ?: run {
                val keys = json.keys()
                if (keys.hasNext()) json.optJSONObject(keys.next()) else null
            }
            ?: return@withContext null

        val moreInfo = songObj.optJSONObject("more_info") ?: JSONObject()
        val encUrl = moreInfo.optString("encrypted_media_url", "")
        val has320 = moreInfo.optString("320kbps", "false").equals("true", ignoreCase = true)

        val decrypted = decryptUrl(encUrl)
        selectBestSaavnStream(decrypted, has320)
    }
}
