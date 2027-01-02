package com.varun.obsidian.core.utils

import android.content.Context
import android.net.Uri
import android.util.LruCache
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.varun.obsidian.core.artwork.ArtworkKey
import com.varun.obsidian.core.sources.TrackMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class CatalogTrackMetadata(
    val title: String,
    val artist: String,
    val album: String = "",
    val albumArtist: String = "",
    val genre: String = "",
    val releaseYear: String = "",
    val trackNumber: Int? = null,
    val trackCount: Int? = null,
    val discNumber: Int? = null,
    val discCount: Int? = null,
    val artworkUrl: String? = null,
    val durationSec: Int? = null,
)

/**
 * Artwork URL helpers. All URL-shape knowledge lives in [ArtworkKey]; this object is a thin
 * compatibility + convenience layer.
 *
 * Consistency contract (the fix for "different screens show different artwork"):
 *  - [fastThumbnailUrl] and [ultraArtworkUrl] are both derived from the SAME [ArtworkKey], so
 *    Home/Search (fast tier) and the Player (ultra tier) load different sizes of one image,
 *    never two different images.
 *  - Coil cache keys equal the concrete tier URLs, which are deterministic per
 *    (identity, size bucket) → one cache entry per logical artwork, shared by all screens.
 */
object ArtworkUtils {

    // Fast in-memory caches for resolved studio artwork URLs and verified catalog metadata
    private val studioArtworkCache = LruCache<String, String>(250)
    private val catalogMetadataCache = LruCache<String, CatalogTrackMetadata>(250)
    private val catalogMetadataMissCache = ConcurrentHashMap<String, Long>()
    private const val CATALOG_MISS_TTL_MS = 10L * 60L * 1000L

    // Dedicated fast OkHttpClient for lightweight iTunes metadata lookups
    private val httpClient: OkHttpClient by lazy {
        com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /** Fast tier (lists, search, home): the identity's small representation. */
    fun getFastThumbnailUrl(url: String?, sizePx: Int = FAST_TIER_PX): String? {
        val key = ArtworkKey.parse(url) ?: return url
        return key.tierUrl(sizePx)
    }

    /**
     * Removes any resolution segment from a provider URL WITHOUT choosing a tier — used by
     * the artist/folder header extraction so the DATA layer stores the original
     * highest-resolution URL. The render layer then picks fast (360px, lists) or ultra
     * (2048px, artist hero / full player) per surface. Never feeds a 360px-only URL to a
     * full-bleed hero again.
     */
    fun stripFastTier(url: String?): String {
        if (url.isNullOrBlank()) return ""
        val key = ArtworkKey.parse(url) ?: return url
        // Rebuild at a very large bucket: providers return up to their true max, so the
        // stored value is effectively the original source URL.
        return key.tierUrl(ULTRA_TIER_PX)
    }

    /** Ultra tier (Full Player hero, blurred backgrounds): the identity's large representation. */
    fun getUltraArtworkUrl(url: String?): String? {
        val key = ArtworkKey.parse(url) ?: return url
        return key.tierUrl(ULTRA_TIER_PX)
    }

    /** The canonical identity for a URL (or null for blank input). */
    fun artworkKey(url: String?): ArtworkKey? = ArtworkKey.parse(url)

    /**
     * Builds a standardized Coil [ImageRequest] for the ultra tier.
     * NOTE: no crossfade — quality upgrades must swap silently (transition policy lives in UI).
     */
    fun buildArtworkModel(context: Context, url: String?, maxSizePx: Int = 0): ImageRequest? {
        if (url.isNullOrBlank()) return null
        return ImageRequest.Builder(context)
            .data(if (maxSizePx in 1..FAST_TIER_PX) getFastThumbnailUrl(url, maxSizePx) ?: url else getUltraArtworkUrl(url) ?: url)
            .apply { if (maxSizePx > 0) size(maxSizePx) }
            .crossfade(false)
            .allowHardware(false)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .networkCachePolicy(CachePolicy.ENABLED)
            .transformations(CropLetterboxTransformation())
            .build()
    }

    /**
     * Builds the Artist-Page hero request: the identity's ULTRA tier (provider's largest
     * representation), Coil sized to the actual draw pixels so the source is decoded sharp
     * for the display — never a small cached thumbnail upscaled. Separate cache key from the
     * fast tier, so a 360px list entry can never be reused by the hero.
     */
    fun buildHeroImageModel(context: Context, url: String?): ImageRequest? {
        if (url.isNullOrBlank()) return null
        val heroUrl = getUltraArtworkUrl(url) ?: url
        return ImageRequest.Builder(context)
            .data(heroUrl)
            .crossfade(false)
            .allowHardware(true)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .networkCachePolicy(CachePolicy.ENABLED)
            .build()
    }

    /**
     * Builds a fast Coil [ImageRequest] for lists. Zero transition; downsampled to [sizePx].
     */
    fun buildFastThumbnailModel(
        context: Context,
        url: String?,
        sizePx: Int = 300,
        cropLetterbox: Boolean = false
    ): ImageRequest? {
        if (url.isNullOrBlank()) return null
        val targetSize = if (sizePx > 0) sizePx else FAST_TIER_PX
        val fastUrl = getFastThumbnailUrl(url, targetSize) ?: url
        val builder = ImageRequest.Builder(context)
            .data(fastUrl)
            .crossfade(150)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .networkCachePolicy(CachePolicy.ENABLED)
        if (sizePx > 0) {
            builder.size(sizePx)
        }
        if (cropLetterbox) {
            builder.allowHardware(false)
            builder.transformations(CropLetterboxTransformation())
        } else {
            builder.allowHardware(true)
        }
        return builder.build()
    }

    /**
     * Searches iTunes catalog for official studio artwork for [title]/[artist].
     *
     * IMPORTANT (artwork-identity contract): the result is only ever used as a *display*
     * lookup (or verified offline download cover); it is never written back into an online
     * playback track's MediaItem unless canonical keys match.
     */
    suspend fun fetchStudioArtworkUrl(title: String, artist: String): String? = withContext(Dispatchers.IO) {
        val cleanTitle = CatalogMetadataMatcher.cleanTrackTitle(title)
        val cleanArtist = CatalogMetadataMatcher.cleanArtistName(artist)
        if (cleanTitle.isBlank()) return@withContext null

        val cacheKey = "$cleanTitle - $cleanArtist".lowercase()
        studioArtworkCache.get(cacheKey)?.let { return@withContext it }

        val match = fetchVerifiedCatalogMetadata(title = title, artist = artist)
        val artworkUrl = match?.artworkUrl?.takeIf { it.isNotBlank() } ?: return@withContext null
        studioArtworkCache.put(cacheKey, artworkUrl)
        artworkUrl
    }

    /**
     * Queries iTunes Search API and returns verified catalog metadata (clean title, artist, album,
     * album artist, genre, release year, track/disc numbers, and high-res artwork URL) after scoring
     * and rejecting mismatched covers/karaoke/unrelated edits.
     */
    suspend fun fetchVerifiedCatalogMetadata(
        title: String,
        artist: String,
        albumHint: String = "",
        durationSec: Int? = null,
    ): CatalogTrackMetadata? = withContext(Dispatchers.IO) {
        val cleanTitle = CatalogMetadataMatcher.cleanTrackTitle(TrackMatcher.cleanTitle(title, artist))
            .ifBlank { CatalogMetadataMatcher.cleanTrackTitle(title) }
        val rawCleanArtist = CatalogMetadataMatcher.cleanArtistName(artist)
        if (cleanTitle.isBlank()) return@withContext null

        val cacheKey = "${cleanTitle.lowercase()}|${rawCleanArtist.lowercase()}|${albumHint.trim().lowercase()}|${durationSec ?: -1}"
        catalogMetadataCache.get(cacheKey)?.let { return@withContext it }
        val missedAt = catalogMetadataMissCache[cacheKey]
        if (missedAt != null && System.currentTimeMillis() - missedAt < CATALOG_MISS_TTL_MS) {
            return@withContext null
        }

        val isUsefulArtist = rawCleanArtist.isNotBlank() &&
            !CatalogMetadataMatcher.isGenericArtistName(rawCleanArtist) &&
            !TrackMatcher.isDistributorLabel(rawCleanArtist)
        val primaryArtist = if (isUsefulArtist) TrackMatcher.primaryArtist(rawCleanArtist) else ""

        val queries = buildList {
            if (primaryArtist.isNotBlank()) add("$cleanTitle $primaryArtist")
            add(cleanTitle)
        }.distinct()

        var anyHttpSuccess = false
        for (query in queries) {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "https://itunes.apple.com/search?term=$encoded&entity=song&limit=6"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                .build()
            val body = runCatching {
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) null else {
                        anyHttpSuccess = true
                        response.body?.string()
                    }
                }
            }.getOrNull() ?: continue

            val results = runCatching { JSONObject(body).optJSONArray("results") }.getOrNull() ?: continue
            val matched = CatalogMetadataMatcher.selectBestCatalogMatch(
                results = results,
                queryTitle = cleanTitle,
                queryArtist = rawCleanArtist,
                albumHint = albumHint,
                durationSec = durationSec,
            )
            if (matched != null) {
                catalogMetadataMissCache.remove(cacheKey)
                catalogMetadataCache.put(cacheKey, matched)
                matched.artworkUrl?.takeIf { it.isNotBlank() }?.let { artUrl ->
                    studioArtworkCache.put("$cleanTitle - $rawCleanArtist".lowercase(), artUrl)
                }
                return@withContext matched
            }
        }
        if (anyHttpSuccess) {
            if (catalogMetadataMissCache.size > 250) catalogMetadataMissCache.clear()
            catalogMetadataMissCache[cacheKey] = System.currentTimeMillis()
        }
        null
    }

    fun savePlaylistCover(context: Context, playlistId: Long, sourceUri: Uri): String? {
        return try {
            val coversDir = java.io.File(context.filesDir, "playlist_covers").apply { mkdirs() }
            val destFile = java.io.File(coversDir, "cover_${playlistId}_${System.currentTimeMillis()}.jpg")
            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                destFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            destFile.absolutePath
        } catch (e: Exception) {
            ObsidianLog.w("Obsidian", "Operation failed", e)
            null
        }
    }

    fun deletePlaylistCover(path: String?) {
        if (path.isNullOrBlank()) return
        try {
            val cleanPath = path.removePrefix("file://")
            val file = java.io.File(cleanPath)
            if (file.exists()) {
                file.delete()
            }
        } catch (e: Exception) {
            ObsidianLog.w("Obsidian", "Operation failed", e)
        }
    }

    /**
     * Extracts artwork from a local audio or MediaStore URI (`content://` or `file://`)
     * when Coil's default loader cannot decode album art (e.g. scoped-storage audio URIs or
     * embedded APIC/MP4/FLAC pictures). Safe for low-memory devices via inSampleSize decoding.
     */
    private const val NEGATIVE_PROBE_TTL_MS = 60_000L
    private const val MAX_NEGATIVE_PROBES = 64
    private val failedAudioArtworkProbes = ConcurrentHashMap<String, Long>()

    internal fun isEligibleLocalAudioArtworkUri(uriString: String): Boolean {
        val trimmed = uriString.trim()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase(java.util.Locale.ROOT)
        if (lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower.startsWith("data:") ||
            lower.startsWith("android.resource://") ||
            lower.startsWith("obsidian-artwork://")
        ) {
            return false
        }
        val scheme = trimmed.substringBefore("://", missingDelimiterValue = "")
            .lowercase(java.util.Locale.ROOT)
        if (trimmed.contains("://") && scheme != "content" && scheme != "file") {
            return false
        }
        // MediaStore albumart URIs and plain image files have no ID3/Vorbis embedded audio tags.
        if (lower.contains("/albumart")) return false
        val ext = trimmed.substringBefore('?').substringBefore('#')
            .substringAfterLast('/', "").substringAfterLast('.', "")
            .lowercase(java.util.Locale.ROOT)
        if (ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "avif")) {
            return false
        }
        return true
    }

    internal fun isNegativeProbeCached(
        cache: MutableMap<String, Long>,
        key: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val failedAt = cache[key] ?: return false
        if ((nowMs - failedAt) < NEGATIVE_PROBE_TTL_MS) return true
        cache.remove(key)
        return false
    }

    internal fun recordNegativeProbe(
        cache: MutableMap<String, Long>,
        key: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (cache.size >= MAX_NEGATIVE_PROBES) {
            cache.entries.removeIf { (nowMs - it.value) >= NEGATIVE_PROBE_TTL_MS }
            if (cache.size >= MAX_NEGATIVE_PROBES) cache.clear()
        }
        cache[key] = nowMs
    }

    fun extractLocalAudioArtworkBitmap(
        context: Context,
        uriString: String,
        sidePx: Int = 512
    ): android.graphics.Bitmap? {
        if (!isEligibleLocalAudioArtworkUri(uriString)) return null
        if (isNegativeProbeCached(failedAudioArtworkProbes, uriString)) return null
        val uri = if (uriString.contains("://")) {
            Uri.parse(uriString)
        } else {
            Uri.fromFile(java.io.File(uriString))
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q && uri.scheme == "content") {
            val thumb = runCatching {
                val targetSide = sidePx.coerceAtLeast(128)
                context.contentResolver.loadThumbnail(uri, android.util.Size(targetSide, targetSide), null)
            }.getOrNull()
            if (thumb != null) {
                failedAudioArtworkProbes.remove(uriString)
                return thumb
            }
        }
        val localPath = when (uri.scheme) {
            "file" -> uri.path
            null -> uriString
            else -> null
        }
        if (localPath != null) {
            val file = java.io.File(localPath)
            if (!file.isFile || file.length() <= 0L) {
                recordNegativeProbe(failedAudioArtworkProbes, uriString)
                return null
            }
        }
        val retriever = android.media.MediaMetadataRetriever()
        val extracted = try {
            val embedded = when (uri.scheme) {
                "content" -> {
                    val afd = runCatching {
                        context.contentResolver.openAssetFileDescriptor(uri, "r")
                    }.getOrNull()
                    if (afd == null) null else afd.use { descriptor ->
                        if (descriptor.declaredLength == 0L || descriptor.length == 0L) {
                            null
                        } else if (descriptor.declaredLength > 0L) {
                            retriever.setDataSource(descriptor.fileDescriptor, descriptor.startOffset, descriptor.declaredLength)
                            retriever.embeddedPicture
                        } else {
                            retriever.setDataSource(descriptor.fileDescriptor)
                            retriever.embeddedPicture
                        }
                    }
                }
                "file" -> {
                    val path = uri.path
                    if (path.isNullOrBlank()) null else {
                        retriever.setDataSource(path)
                        retriever.embeddedPicture
                    }
                }
                null -> {
                    retriever.setDataSource(uriString)
                    retriever.embeddedPicture
                }
                else -> null
            }
            if (embedded == null || embedded.isEmpty()) {
                null
            } else if (sidePx <= 0) {
                android.graphics.BitmapFactory.decodeByteArray(embedded, 0, embedded.size)
            } else {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(embedded, 0, embedded.size, bounds)
                var sampleSize = 1
                val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
                while (maxDim / (sampleSize * 2) >= sidePx) {
                    sampleSize *= 2
                }
                val decodeOpts = android.graphics.BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
                }
                android.graphics.BitmapFactory.decodeByteArray(embedded, 0, embedded.size, decodeOpts)
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
        if (extracted != null) {
            failedAudioArtworkProbes.remove(uriString)
        } else {
            recordNegativeProbe(failedAudioArtworkProbes, uriString)
        }
        return extracted
    }

    const val FAST_TIER_PX = 360
    const val ULTRA_TIER_PX = 2048
}

/**
 * Pure-JVM catalog metadata scorer decoupled from Android [LruCache] so unit tests can verify
 * iTunes catalog candidate matching cleanly without Robolectric.
 */
internal object CatalogMetadataMatcher {

    fun cleanTrackTitle(title: String): String {
        return title
            .replace(Regex("(?i)\\(official\\s*(music)?\\s*(video|audio|lyrics|visualizer)?\\)"), "")
            .replace(Regex("(?i)\\[official\\s*(music)?\\s*(video|audio|lyrics|visualizer)?\\]"), "")
            .replace(Regex("(?i)\\(lyric\\s*video\\)"), "")
            .replace(Regex("(?i)\\[lyric\\s*video\\]"), "")
            .replace(Regex("(?i)\\(audio\\)"), "")
            .replace(Regex("(?i)\\[audio\\]"), "")
            .replace(Regex("(?i)\\(visualizer\\)"), "")
            .replace(Regex("(?i)\\[visualizer\\]"), "")
            .replace(Regex("(?i)\\[(hd|4k|remastered)\\]"), "")
            .replace(Regex("(?i)\\((hd|4k|remastered)\\)"), "")
            .replace(Regex("(?i)\\s+(feat\\.|ft\\.|featuring)\\s+.*"), "")
            .trim()
    }

    fun cleanArtistName(artist: String): String {
        return artist
            .replace(Regex("(?i)\\s*-\\s*topic$"), "")
            .replace(Regex("(?i)\\s*vevo$"), "")
            .replace(Regex("(?i)\\s+(feat\\.|ft\\.|featuring)\\s+.*"), "")
            .trim()
    }

    fun selectBestCatalogMatch(
        results: org.json.JSONArray,
        queryTitle: String,
        queryArtist: String,
        albumHint: String = "",
        durationSec: Int? = null,
    ): CatalogTrackMetadata? {
        if (results.length() == 0) return null
        val cleanedQueryTitle = cleanTrackTitle(TrackMatcher.cleanTitle(queryTitle, queryArtist)).ifBlank { queryTitle.trim() }
        val cleanedQueryArtist = cleanArtistName(queryArtist)
        val hasSpecificArtist = cleanedQueryArtist.isNotBlank() &&
            !isGenericArtistName(cleanedQueryArtist) &&
            !TrackMatcher.isDistributorLabel(cleanedQueryArtist)
        val normalizedQueryTitle = TrackMatcher.cleanTitle(cleanedQueryTitle, cleanedQueryArtist).lowercase()
        val normalizedAlbumHint = albumHint.trim().lowercase()

        var best: CatalogTrackMetadata? = null
        var bestScore = Int.MIN_VALUE

        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val kind = item.optString("kind", "song")
            if (kind.isNotBlank() && !kind.equals("song", ignoreCase = true)) continue

            val trackName = item.optString("trackName", "").trim()
            val artistName = item.optString("artistName", "").trim()
            if (trackName.isBlank() || artistName.isBlank()) continue

            if (!TrackMatcher.isTitleSimilar(cleanedQueryTitle, trackName, minOverlapRatio = 0.6)) continue

            val collectionName = item.optString("collectionName", "").trim()
            if (isSpoofOrKaraokeCandidate(trackName, artistName, collectionName, cleanedQueryTitle)) continue

            val collectionArtist = item.optString("collectionArtistName", "").trim()
            val artistMatched = if (hasSpecificArtist) {
                TrackMatcher.sharesArtist(cleanedQueryArtist, artistName) ||
                    (collectionArtist.isNotBlank() && TrackMatcher.sharesArtist(cleanedQueryArtist, collectionArtist)) ||
                    TrackMatcher.sharesArtist(cleanedQueryArtist, trackName)
            } else {
                true
            }
            if (!artistMatched) continue

            val trackDurationSec = (item.optLong("trackTimeMillis", 0L) / 1000L).toInt().takeIf { it > 0 }
            val durationDiffSec = if (durationSec != null && durationSec > 10 && trackDurationSec != null && trackDurationSec > 10) {
                kotlin.math.abs(durationSec - trackDurationSec)
            } else {
                null
            }
            if (durationDiffSec != null && durationDiffSec > 25) continue

            var score = 0
            val candTitleNorm = TrackMatcher.cleanTitle(trackName, artistName).lowercase()
            when {
                candTitleNorm == normalizedQueryTitle -> score += 50
                candTitleNorm.startsWith(normalizedQueryTitle) || normalizedQueryTitle.startsWith(candTitleNorm) -> score += 30
                else -> score += 15
            }

            if (hasSpecificArtist) {
                val primaryWanted = TrackMatcher.primaryArtist(cleanedQueryArtist).lowercase()
                val primaryGot = TrackMatcher.primaryArtist(artistName).lowercase()
                score += if (primaryWanted.isNotBlank() && primaryWanted == primaryGot) 50 else 35
            }

            if (durationDiffSec != null) {
                score += (30 - durationDiffSec * 2).coerceAtLeast(0)
            }

            val collLower = collectionName.lowercase()
            if (normalizedAlbumHint.isNotBlank() && collLower.isNotBlank()) {
                if (collLower == normalizedAlbumHint) {
                    score += 35
                } else if (collLower.contains(normalizedAlbumHint) || normalizedAlbumHint.contains(collLower)) {
                    score += 20
                }
            } else if (isCompilationNoise(collLower)) {
                score -= 15
            }

            val rawArtwork = item.optString("artworkUrl100", "").trim()
            val validArtwork = rawArtwork.takeIf { it.isNotBlank() && it.contains("mzstatic.com", ignoreCase = true) }
            if (validArtwork != null) score += 10

            val minRequiredScore = if (hasSpecificArtist) 75 else 55
            if (score < minRequiredScore) continue

            if (score > bestScore) {
                bestScore = score
                val releaseDateRaw = item.optString("releaseDate", "").trim()
                val releaseYear = Regex("""((?:19|20)\d{2})""").find(releaseDateRaw)?.groupValues?.getOrNull(1).orEmpty()
                val trackNum = item.optInt("trackNumber", 0).takeIf { it > 0 }
                val trackCnt = item.optInt("trackCount", 0).takeIf { it > 0 }
                val discNum = item.optInt("discNumber", 0).takeIf { it > 0 }
                val discCnt = item.optInt("discCount", 0).takeIf { it > 0 }
                best = CatalogTrackMetadata(
                    title = trackName,
                    artist = artistName,
                    album = collectionName,
                    albumArtist = collectionArtist.ifBlank { artistName },
                    genre = item.optString("primaryGenreName", "").trim(),
                    releaseYear = releaseYear,
                    trackNumber = trackNum,
                    trackCount = trackCnt,
                    discNumber = discNum,
                    discCount = discCnt,
                    artworkUrl = validArtwork,
                    durationSec = trackDurationSec,
                )
            }
        }
        return best
    }

    fun isGenericArtistName(artist: String): Boolean {
        val lower = artist.trim().lowercase()
        return lower.isBlank() ||
            lower == "unknown" ||
            lower == "unknown artist" ||
            lower == "youtube" ||
            lower == "various artists"
    }

    private fun isSpoofOrKaraokeCandidate(
        trackName: String,
        artistName: String,
        collectionName: String,
        queryTitle: String,
    ): Boolean {
        val queryLower = queryTitle.lowercase()
        val combined = "$trackName $artistName $collectionName".lowercase()
        val markers = listOf("karaoke", "made famous by", "tribute to", "ringtone", "soundalike", "8-bit", "lullaby version")
        return markers.any { marker -> combined.contains(marker) && !queryLower.contains(marker) }
    }

    private fun isCompilationNoise(albumLower: String): Boolean {
        return albumLower.contains("now that's what i call") ||
            albumLower.contains("greatest hits") ||
            albumLower.contains("best of ") ||
            albumLower.contains("karaoke")
    }
}
