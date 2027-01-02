package com.varun.obsidian.core.artwork

import androidx.compose.ui.graphics.Color
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * What the artist page shows at the top: a hero photograph, usually
 * the artist's title logo drawn over it as a separate image, and for some
 * artists a looping video that stands in for the photograph.
 *
 * [logoUrl] is a transparent PNG, null for artists without one;
 * [logoAspect] is width / height for pre-layout sizing without waiting for decode.
 *
 * [background] and [accent] are the extracted photograph palette colours (as ARGB).
 */
data class MotionArtistArt(
    val heroUrl: String,
    val logoUrl: String?,
    val logoAspect: Float,
    val videoUrl: String?,
    val background: Int,
    val accent: Int,
    /** Accent fill colour for the artist play button; absent for some artists. */
    val keyColor: Int?,
)

/**
 * Finds [MotionArtistArt] from nothing but an artist's name.
 *
 * Two public, unauthenticated requests: iTunes search API resolves the artist id,
 * and the artist metadata page embeds its header art JSON for hydration.
 */
object MotionArtistArtRepository {

    private const val TAG = "MotionArtistArt"
    private const val CACHE_SIZE = 64
    private const val MOTION_MISS_TTL_MS = 15L * 60L * 1000L
    private const val MAX_RESPONSE_BYTES = 4L * 1024L * 1024L
    private const val HERO_WIDTH = 1200
    private const val LOGO_WIDTH = 1000
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0 Safari/537.36"

    private val httpClient = com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    private class Entry(val art: MotionArtistArt?)
    private class MotionCacheEntry(val videoUrl: String?, val cachedAtMs: Long)

    private val cache = object : LinkedHashMap<String, Entry>(CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>) =
            size > CACHE_SIZE
    }

    private val motionCache = object : LinkedHashMap<String, MotionCacheEntry>(CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MotionCacheEntry>) =
            size > CACHE_SIZE
    }
    private val motionInFlight = ConcurrentHashMap<String, CompletableDeferred<String?>>()

    private val _updates = MutableStateFlow(0)
    val updates: StateFlow<Int> = _updates

    /**
     * Resolves the official motion loop video for a specific [artist] and [title]/[album].
     * Returns null if motion artwork is unavailable for this specific release (no artist-wide fallback).
     */
    suspend fun motionArtworkFor(artist: String, title: String, album: String? = null): String? {
        val clean = cleanArtistName(artist)
        if (clean.isBlank() || title.isBlank()) return null
        val cacheKey = "$clean - ${album ?: title}".normalized()
        val now = System.currentTimeMillis()
        synchronized(motionCache) {
            motionCache[cacheKey]?.let { hit ->
                if (hit.videoUrl != null || now - hit.cachedAtMs < MOTION_MISS_TTL_MS) {
                    return hit.videoUrl
                }
            }
        }

        val created = CompletableDeferred<String?>()
        val existing = motionInFlight.putIfAbsent(cacheKey, created)
        if (existing != null) {
            return existing.await()
        }

        return try {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    lookupMotionArtwork(clean, title, album)
                }.onFailure {
                    ObsidianLog.d(TAG, "motionArtwork lookup failed for $clean - $title: $it")
                }.getOrNull()
            }
            if (outcome != null) {
                val (videoUrl, confirmedMiss) = outcome
                if (videoUrl != null || confirmedMiss) {
                    synchronized(motionCache) {
                        motionCache[cacheKey] = MotionCacheEntry(videoUrl, System.currentTimeMillis())
                    }
                }
                created.complete(videoUrl)
                videoUrl
            } else {
                created.complete(null)
                null
            }
        } catch (t: Throwable) {
            created.complete(null)
            throw t
        } finally {
            motionInFlight.remove(cacheKey, created)
        }
    }

    private fun lookupMotionArtwork(cleanArtist: String, title: String, album: String?): Pair<String?, Boolean> {
        val term = "$cleanArtist $title"
        val normArtist = cleanArtist.normalized()
        val normTitle = title.normalized()
        val normAlbum = album?.normalized()?.takeIf { it.isNotBlank() }
        val userCountry = Locale.getDefault().country.lowercase(Locale.ROOT)
            .takeIf { it.length == 2 }
        val countries = listOfNotNull(userCountry, "us", "in").distinct()
        var networkFailed = false
        var sawResult = false

        for (country in countries) {
            val search = get(
                "https://itunes.apple.com/search?term=${URLEncoder.encode(term, "UTF-8")}&entity=song&country=$country&limit=5"
            )
            if (search == null) {
                networkFailed = true
                continue
            }
            val results = JSONObject(search).optJSONArray("results") ?: JSONArray()
            if (results.length() == 0) continue

            var pageUrl: String? = null
            var bestScore = 0
            for (i in 0 until results.length()) {
                val r = results.getJSONObject(i)
                val rArtist = r.optString("artistName").normalized()
                val rTrack = r.optString("trackName").normalized()
                val rAlbum = r.optString("collectionName").normalized()
                val artistOk = normArtist.isNotEmpty() && (rArtist == normArtist || rArtist.contains(normArtist) || normArtist.contains(rArtist))
                val titleOk = normTitle.isNotEmpty() && (rTrack == normTitle || rTrack.contains(normTitle) || normTitle.contains(rTrack))
                if (!artistOk || !titleOk) continue
                val url = (r.optString("collectionViewUrl").takeIf { it.isNotBlank() }
                    ?: r.optString("trackViewUrl").takeIf { it.isNotBlank() })?.substringBefore('?')
                    ?: continue
                var score = 0
                if (rArtist == normArtist) score += 4 else score += 2
                if (rTrack == normTitle) score += 4 else score += 2
                if (normAlbum != null && rAlbum.contains(normAlbum)) score += 2
                if (score > bestScore) {
                    bestScore = score
                    pageUrl = url
                }
            }
            if (pageUrl == null) continue
            sawResult = true

            val html = get(pageUrl)
            if (html == null) {
                networkFailed = true
                continue
            }
            val marker = html.indexOf("id=\"serialized-server-data\"")
            if (marker < 0) continue
            val start = html.indexOf('>', marker) + 1
            val end = html.indexOf("</script>", start)
            if (start <= 0 || end < 0) continue

            val payload = JSONObject(html.substring(start, end).let { "{\"d\":$it}" }).opt("d") ?: continue
            val video = extractPrimaryMotionVideo(payload)
            if (video != null) return video to false
            // Primary verified release found cleanly with no motion artwork.
            return null to true
        }
        return null to (!networkFailed && !sawResult)
    }

    private fun extractPrimaryMotionVideo(node: Any?): String? {
        val header = findReleaseHeader(node)
        if (header != null) {
            extractVideoFromContainer(header)?.let { return it }
        }
        // Fallback: Apple Music often places videoArtwork/editorialVideo on a node without
        // contentDescriptor.kind on the exact same object — search recursively skipping related shelves.
        return extractFallbackMotionVideo(node)
    }

    private fun extractFallbackMotionVideo(node: Any?): String? {
        when (node) {
            is JSONObject -> {
                if (node.has("videoArtwork") || node.has("tallVideoArtwork") || node.has("editorialVideo")) {
                    extractVideoFromContainer(node)?.let { return it }
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (key.contains("shelf", ignoreCase = true) || key.contains("related", ignoreCase = true)) continue
                    extractFallbackMotionVideo(node.opt(key))?.let { return it }
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    extractFallbackMotionVideo(node.opt(i))?.let { return it }
                }
            }
        }
        return null
    }

    private fun findReleaseHeader(node: Any?): JSONObject? {
        when (node) {
            is JSONObject -> {
                val hasVideo = node.has("videoArtwork") ||
                    node.has("tallVideoArtwork") ||
                    node.has("editorialVideo")
                val kind = node.optJSONObject("contentDescriptor")
                    ?.optString("kind")
                    ?.lowercase(Locale.ROOT)
                if (hasVideo && (kind == "album" || kind == "song" || kind == "music-video")) {
                    return node
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    // Skip recommendation shelves ("More by Artist", "You Might Also Like").
                    if (key.contains("shelf", ignoreCase = true) || key.contains("related", ignoreCase = true)) continue
                    findReleaseHeader(node.opt(key))?.let { return it }
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    findReleaseHeader(node.opt(i))?.let { return it }
                }
            }
        }
        return null
    }

    private fun extractVideoFromContainer(node: JSONObject): String? {
        val videoArtwork = node.optJSONObject("videoArtwork")
            ?: node.optJSONObject("tallVideoArtwork")
            ?: node.optJSONObject("editorialVideo")
            ?: return null
        val clip = videoArtwork.optJSONObject("dictionary") ?: videoArtwork
        val motionObj = clip.optJSONObject("motionDetailSquare")
            ?: clip.optJSONObject("motionAlbumSquare1x1")
            ?: clip.optJSONObject("motionSquare")
            ?: clip.optJSONObject("motionDetailTall")
            ?: clip.optJSONObject("motionArtistFullscreen16x9")
        return motionObj?.optString("video")?.takeIf { it.startsWith("http") }
    }

    /**
     * What is already known for [artistName], without a request — null for a
     * name never looked up *and* for one known to have nothing.
     */
    fun cached(artistName: String): MotionArtistArt? {
        val key = cleanArtistName(artistName).normalized()
        return synchronized(cache) { cache[key] }?.art
    }

    /** The header art for [artistName], or null when unavailable. Never throws. */
    suspend fun artFor(artistName: String): MotionArtistArt? {
        val clean = cleanArtistName(artistName)
        val key = clean.normalized()
        if (key.isEmpty()) return null
        synchronized(cache) { cache[key] }?.let { return it.art }

        val entry = withContext(Dispatchers.IO) {
            runCatching { lookupWithFallbacks(clean, key) }
                .onFailure { ObsidianLog.d(TAG, "lookup failed for $clean: $it") }
                .getOrNull()
        } ?: return null
        synchronized(cache) { cache[key] = entry }
        _updates.value++
        return entry.art
    }

    internal fun cleanArtistName(raw: String): String {
        var name = raw.trim()
        val suffixes = listOf(
            " - Topic", " Topic", " - Official", " (Official)", " Official", " VEVO", " - VEVO"
        )
        for (suffix in suffixes) {
            if (name.endsWith(suffix, ignoreCase = true)) {
                name = name.substring(0, name.length - suffix.length).trim()
            }
        }
        return name
    }

    internal fun artistSearchCandidates(raw: String): List<String> {
        val clean = cleanArtistName(raw)
        if (clean.isBlank()) return emptyList()
        val primary = clean
            .split(Regex("\\s+(?:feat\\.?|ft\\.?|featuring|with|x)\\s+|\\s*[,&/]\\s*", RegexOption.IGNORE_CASE))
            .firstOrNull()
            ?.let(::cleanArtistName)
            ?.takeIf { it.isNotBlank() && it != clean }
        return listOfNotNull(clean, primary).distinct()
    }

    private fun lookupWithFallbacks(cleanName: String, primaryKey: String): Entry? {
        val candidates = artistSearchCandidates(cleanName)
        var networkFailed = false
        var bestEntry: Entry? = null

        for (candidate in candidates) {
            val candidateKey = candidate.normalized()
            if (candidateKey.isEmpty()) continue
            for (country in listOf("us", "in")) {
                val res = lookup(candidate, candidateKey, country)
                if (res == null) {
                    networkFailed = true
                    continue
                }
                val art = res.art
                if (art != null) {
                    if (art.videoUrl != null) return res
                    if (bestEntry == null) bestEntry = res
                    // Artist already resolved cleanly in this storefront; keep looking only if a primary-name candidate might do better?
                    // Stop storefront hopping once we already got a matching artist header.
                    break
                }
            }
            if (bestEntry != null) return bestEntry
        }

        return bestEntry ?: if (networkFailed) null else Entry(null)
    }

    private fun lookup(cleanName: String, key: String, country: String): Entry? {
        val search = get(
            "https://itunes.apple.com/search?term=${URLEncoder.encode(cleanName, "UTF-8")}" +
                "&entity=musicArtist&country=$country&limit=5",
        ) ?: return null
        val results = JSONObject(search).optJSONArray("results") ?: JSONArray()
        val exactPages = ArrayList<String>(2)
        var partialPage: String? = null

        for (i in 0 until results.length()) {
            val r = results.getJSONObject(i)
            val rNameNorm = r.optString("artistName").normalized()
            val url = r.optString("artistLinkUrl").substringBefore('?').takeIf { it.isNotBlank() }
                ?: r.optLong("artistId").takeIf { it > 0 }?.let { "https://music.apple.com/$country/artist/$it" }
                ?: continue
            if (rNameNorm == key) {
                if (url !in exactPages) exactPages.add(url)
            } else if (partialPage == null && (rNameNorm.contains(key) || key.contains(rNameNorm))) {
                partialPage = url
            }
        }

        val pagesToCheck = if (exactPages.isNotEmpty()) exactPages.take(2) else listOfNotNull(partialPage)
        if (pagesToCheck.isEmpty()) return Entry(null)

        var anyNetworkFailure = false
        var bestArt: MotionArtistArt? = null
        for (page in pagesToCheck) {
            val html = get(page)
            if (html == null) {
                anyNetworkFailure = true
                continue
            }
            val parsed = parse(html)
            if (parsed != null) {
                if (parsed.videoUrl != null) return Entry(parsed)
                if (bestArt == null) bestArt = parsed
            }
        }

        return when {
            bestArt != null -> Entry(bestArt)
            anyNetworkFailure -> null
            else -> Entry(null)
        }
    }

    private fun parse(html: String): MotionArtistArt? {
        val marker = html.indexOf("id=\"serialized-server-data\"")
        if (marker < 0) return null
        val start = html.indexOf('>', marker) + 1
        val end = html.indexOf("</script>", start)
        if (start <= 0 || end < 0) return null
        return parseArtistHeaderJson(html.substring(start, end))
    }

    internal fun parseArtistHeaderJson(serializedServerDataJson: String): MotionArtistArt? {
        val root = runCatching { JSONObject("{\"d\":$serializedServerDataJson}").opt("d") }.getOrNull()
            ?: return null
        return parseArtistHeader(root)
    }

    internal fun parseArtistHeader(rootNode: Any?): MotionArtistArt? {
        val header = findHeader(rootNode) ?: return null

        val logo = header.optJSONObject("artistLogo")?.let { it.optJSONObject("dictionary") ?: it }
        val motionObj = extractArtistMotionObject(header)
        val hero = (
            header.optJSONObject("artwork")
                ?: header.optJSONObject("colorBackdropArtwork")
                ?: header.optJSONObject("wideArtwork")
                ?: header.optJSONObject("circleArtwork")
                ?: motionObj?.optJSONObject("previewFrame")
            )?.let { it.optJSONObject("dictionary") ?: it }
            ?: return null

        val rawHeroUrl = hero.optString("url")
        val heroW = hero.optInt("width").takeIf { it > 0 } ?: HERO_WIDTH
        val heroH = hero.optInt("height").takeIf { it > 0 } ?: HERO_WIDTH
        val heroUrl = rawHeroUrl.fill(
            HERO_WIDTH,
            (HERO_WIDTH.toLong() * heroH / heroW).toInt().coerceAtLeast(1),
            "jpg",
        ) ?: rawHeroUrl.takeIf { it.startsWith("http") } ?: return null

        val logoW = logo?.optInt("width") ?: 0
        val logoH = logo?.optInt("height") ?: 0
        val logoUrl = if (logo != null && logoW > 0 && logoH > 0) {
            logo.optString("url").fill(LOGO_WIDTH, (LOGO_WIDTH.toLong() * logoH / logoW).toInt().coerceAtLeast(1), "png")
        } else {
            null
        }

        val video = motionObj?.optString("video")?.takeIf { it.startsWith("http") }
        val colours = motionObj?.optJSONObject("previewFrame")?.takeIf { video != null } ?: hero
        val background = colours.optString("bgColor").toArgb()
            ?: hero.optString("bgColor").toArgb()
            ?: 0xFF000000.toInt()
        val accent = colours.optString("textColor1").toArgb() ?: background
        return MotionArtistArt(
            heroUrl = heroUrl,
            logoUrl = logoUrl,
            logoAspect = if (logoUrl != null) logoW.toFloat() / logoH else 1f,
            videoUrl = video,
            background = background,
            accent = accent,
            keyColor = header.optString("keyColor").toArgb(),
        )
    }

    private fun extractArtistMotionObject(header: JSONObject): JSONObject? {
        val containers = listOfNotNull(
            header.optJSONObject("videoArtwork"),
            header.optJSONObject("tallVideoArtwork"),
            header.optJSONObject("wideVideoArtwork"),
            header.optJSONObject("editorialVideo"),
        )
        val preferredMotionKeys = listOf(
            "motionArtistSquare1x1",
            "motionArtistTall",
            "motionDetailTall",
            "motionDetailSquare",
            "motionDetailSquare1x1",
            "motionArtistFullscreen16x9",
            "motionArtistWide16x9",
        )
        for (rawContainer in containers) {
            val clip = rawContainer.optJSONObject("dictionary") ?: rawContainer
            for (motionKey in preferredMotionKeys) {
                val candidate = clip.optJSONObject(motionKey)
                val video = candidate?.optString("video")
                if (!video.isNullOrBlank() && video.startsWith("http")) {
                    return candidate
                }
            }
            val keys = clip.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val child = clip.optJSONObject(key) ?: continue
                val nested = child.optJSONObject("dictionary") ?: child
                val directVideo = nested.optString("video")
                if (directVideo.startsWith("http")) return nested
                if (key.contains("motion", ignoreCase = true) || key.contains("video", ignoreCase = true)) {
                    for (subKey in preferredMotionKeys) {
                        val sub = nested.optJSONObject(subKey)
                        val subVideo = sub?.optString("video")
                        if (!subVideo.isNullOrBlank() && subVideo.startsWith("http")) return sub
                    }
                }
            }
        }
        return null
    }

    private fun findHeader(node: Any?): JSONObject? {
        when (node) {
            is JSONObject -> {
                val hasMedia = node.has("artwork") ||
                    node.has("colorBackdropArtwork") ||
                    node.has("wideArtwork") ||
                    node.has("videoArtwork") ||
                    node.has("wideVideoArtwork") ||
                    node.has("tallVideoArtwork") ||
                    node.has("editorialVideo")
                val isArtistKind = node.optJSONObject("contentDescriptor")
                    ?.optString("kind")
                    .equals("artist", ignoreCase = true)
                if (hasMedia && (node.has("artistLogo") || isArtistKind)) return node
                val keys = node.keys()
                while (keys.hasNext()) findHeader(node.opt(keys.next()))?.let { return it }
            }
            is JSONArray -> for (i in 0 until node.length()) findHeader(node.opt(i))?.let { return it }
        }
        return null
    }

    private fun String.toArgb(): Int? =
        takeIf { it.length == 6 }?.toIntOrNull(16)?.let { 0xFF000000.toInt() or it }

    private fun String.fill(w: Int, h: Int, format: String): String? {
        if (isBlank() || !contains("{w}")) return null
        return replace("{w}", w.toString())
            .replace("{h}", h.toString())
            .replace("{c}", "bb")
            .replace("{f}", format)
    }

    private fun get(url: String): String? {
        val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body ?: return null
            if (body.contentLength() > MAX_RESPONSE_BYTES) return null
            return body.source().use { src ->
                src.request(MAX_RESPONSE_BYTES + 1)
                if (src.buffer.size > MAX_RESPONSE_BYTES) null else src.readUtf8()
            }
        }
    }

    private fun String.normalized(): String =
        java.text.Normalizer.normalize(lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
            .filter { it.isLetterOrDigit() }
}
