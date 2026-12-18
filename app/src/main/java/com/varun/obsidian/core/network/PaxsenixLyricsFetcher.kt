package com.varun.obsidian.core.network

import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder

class PaxsenixLyricsFetcher(private val client: OkHttpClient) {

    private var cachedToken: String? = null

    suspend fun getLyrics(title: String, artist: String, durationMs: Long = -1): String? = withContext(Dispatchers.IO) {
        kotlinx.coroutines.withTimeoutOrNull(3500L) {
            try {
                val searchQueries = listOf("$title $artist", title)
                var bestFallbackLrc: String? = null
                
                for (query in searchQueries) {
                    val encodedQuery = URLEncoder.encode(query, "UTF-8")
                    
                    val searchUrl = "https://itunes.apple.com/search?term=$encodedQuery&entity=song&limit=6"
                    val searchReq = Request.Builder()
                        .url(searchUrl)
                        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                        .build()
                        
                    val searchBody = client.newCall(searchReq).execute().use { searchRes ->
                        if (!searchRes.isSuccessful) null else searchRes.body?.string()
                    } ?: continue
                    val searchJson = JSONObject(searchBody)
                    val songsData = searchJson.optJSONArray("results")
                    if (songsData == null || songsData.length() == 0) continue
                
                    val sortedSongs = mutableListOf<JSONObject>()
                    for (i in 0 until songsData.length()) {
                        sortedSongs.add(songsData.getJSONObject(i))
                    }
                    if (durationMs > 0) {
                        sortedSongs.sortBy { Math.abs(it.optLong("trackTimeMillis", 0) - durationMs) }
                    }
                    
                    // Cap to top 2 candidate songs to prevent multi-second serial fanout
                    val candidateLimit = minOf(2, sortedSongs.size)
                    for (i in 0 until candidateLimit) {
                        val song = sortedSongs[i]
                        val songId = song.optString("trackId")
                        if (songId.isNullOrEmpty() || songId == "0") continue
                        
                        val hosts = listOf(
                            "https://lyrics.paxsenix.org/apple-music/lyrics?id=$songId&ttml=true",
                            "https://api.paxsenix.biz.id/apple-music/lyrics?id=$songId"
                        )
                        for (lyricsUrl in hosts) {
                            try {
                                val lyricsReq = Request.Builder()
                                    .url(lyricsUrl)
                                    .header("User-Agent", "Obsidian/3.0.3")
                                    .build()
                                val lyricsBody = client.newCall(lyricsReq).execute().use { lyricsRes ->
                                    if (!lyricsRes.isSuccessful) null else lyricsRes.body?.string()
                                } ?: continue
                                val lyricsJson = runCatching { JSONObject(lyricsBody) }.getOrNull() ?: continue
                                if (lyricsJson.optBoolean("error", false) || lyricsJson.optBoolean("isError", false)) continue
                                val msg = lyricsJson.optString("message", "")
                                if (msg.contains("error", ignoreCase = true) || msg.contains("busy", ignoreCase = true)) continue

                                val ttml = lyricsJson.optString("ttmlContent", "").ifBlank { lyricsJson.optString("ttml", "") }
                                if (ttml.isNotEmpty()) return@withTimeoutOrNull ttml
                                
                                val elrcMulti = lyricsJson.optString("elrcMultiPerson", "")
                                if (elrcMulti.isNotEmpty()) return@withTimeoutOrNull elrcMulti
                                
                                val elrc = lyricsJson.optString("elrc", "")
                                if (elrc.isNotEmpty()) return@withTimeoutOrNull elrc
                                
                                val plain = lyricsJson.optString("plain", "").ifBlank { lyricsJson.optString("lrc", "") }
                                if (bestFallbackLrc == null && plain.isNotEmpty()) {
                                    bestFallbackLrc = plain
                                }
                                if (bestFallbackLrc != null) break
                            } catch (e: Exception) {
                                if (e is kotlinx.coroutines.CancellationException) throw e
                            }
                        }
                    }
                    // If this query found results (even if no lyrics), don't waste time on fallback search
                    if (sortedSongs.isNotEmpty()) break
                }
                
                bestFallbackLrc
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                com.varun.obsidian.core.utils.ObsidianLog.w("Obsidian", "Operation failed", e)
                null
            }
        }
    }

    private fun getToken(): String? {
        cachedToken?.let { return it }
        try {
            val mainReq = Request.Builder().url("https://beta.music.apple.com").build()
            val mainBody = client.newCall(mainReq).execute().use { mainRes ->
                if (!mainRes.isSuccessful) null else mainRes.body?.string()
            } ?: return null
            
            val indexJsRegex = Regex("""/assets/index~[^/]+\.js""")
            val indexJsMatch = indexJsRegex.find(mainBody) ?: return null
            val indexJsUri = indexJsMatch.value
            
            val jsReq = Request.Builder().url("https://beta.music.apple.com$indexJsUri").build()
            val jsBody = client.newCall(jsReq).execute().use { jsRes ->
                if (!jsRes.isSuccessful) null else jsRes.body?.string()
            } ?: return null
            
            val tokenRegex = Regex("""eyJh([^"]*)""")
            val tokenMatch = tokenRegex.find(jsBody) ?: return null
            val token = tokenMatch.value
            cachedToken = token
            return token
        } catch (e: Exception) {
            com.varun.obsidian.core.utils.ObsidianLog.w("Obsidian", "Operation failed", e)
            return null
        }
    }
}
