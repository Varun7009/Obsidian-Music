package com.varun.obsidian.core.music

import com.varun.obsidian.core.utils.ObsidianLog
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import com.varun.obsidian.core.utils.ArtworkUtils
import com.varun.obsidian.core.utils.TrackNormalizer
import com.varun.obsidian.features.search.SearchRanking
import java.util.Calendar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.data.repository.DownloadRepository
import com.varun.obsidian.core.data.local.DownloadState
import com.varun.obsidian.core.data.local.UserPreferencesManager
import com.varun.obsidian.core.data.local.UserAccountManager
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
open class MusicService @Inject constructor(
    private val downloadRepository: DownloadRepository,
    private val userPreferencesManager: UserPreferencesManager,
    private val userAccountManager: UserAccountManager
) {
    private val publicClient = com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    // YouTube session headers must never follow a redirect or travel to an artwork provider.
    private val client = publicClient.newBuilder()
        .followRedirects(false)
        .addInterceptor { chain ->
            val original = chain.request()
            if (!original.url.isHttps || original.url.host != "music.youtube.com" || original.url.port != 443) {
                return@addInterceptor chain.proceed(original)
            }
            val forceAnonymous = original.header(HEADER_ANONYMOUS) != null
            val builder = original.newBuilder()
                .removeHeader(HEADER_ANONYMOUS)
                .header("Accept", "application/json")
                .header("User-Agent", com.varun.obsidian.core.sources.YouTubeInnertubeResolver.WEB_USER_AGENT)
                .header("X-Origin", MUSIC_ORIGIN)
                .header("Origin", MUSIC_ORIGIN)
                .header("Referer", "$MUSIC_ORIGIN/")
                .header("X-YouTube-Client-Name", WEB_REMIX_CLIENT_ID)
                .header("X-YouTube-Client-Version", WEB_REMIX_CLIENT_VERSION)
            val region = normalizeMusicRegionCode(userPreferencesManager.region)
            val activeCookie = userAccountManager.getActiveCookie()
            val authHeader = if (!forceAnonymous && !activeCookie.isNullOrBlank()) {
                userAccountManager.getAuthHeaderForRawCookie(activeCookie, MUSIC_ORIGIN)
            } else {
                null
            }
            val sendAuthenticated = !forceAnonymous && authHeader != null
            val effectiveCookie = resolveEffectiveCookie(if (sendAuthenticated) activeCookie else null, forceAnonymous = !sendAuthenticated)
            builder.header("Cookie", effectiveCookie)

            val visitorData = resolveVisitorDataForRequest(
                authenticated = sendAuthenticated,
                region = region,
                accountVisitorData = userAccountManager.getVisitorData(),
            )
            if (!visitorData.isNullOrBlank()) {
                builder.header("X-Goog-Visitor-Id", visitorData)
            }
            if (authHeader != null) {
                builder.header("Authorization", authHeader)
                userAccountManager.getAuthUser()?.trim()
                    ?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
                    ?.let { builder.header("X-Goog-AuthUser", it) }
                userAccountManager.getPageId()?.trim()
                    ?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) && !it.equals("undefined", ignoreCase = true) && it.none(Char::isISOControl) }
                    ?.let { builder.header("X-Goog-PageId", it) }
            }
            chain.proceed(builder.build())
        }
        .build()

    internal enum class ArtistShelfKind {
        LATEST_RELEASE,
        SINGLES,
        ALBUMS,
        FEATURED_ON,
        SIMILAR_ARTISTS,
        SONGS_OR_OTHER,
    }

    internal companion object {
        private const val HEADER_ANONYMOUS = "X-Obsidian-Anonymous"
        private const val MUSIC_ORIGIN = "https://music.youtube.com"
        private const val WEB_REMIX_CLIENT_ID = "67"
        internal const val WEB_REMIX_CLIENT_VERSION = "1.20260707.12.00"
        internal const val WEB_CLIENT_VERSION = "2.20260120.01.00"
        internal const val DEFAULT_CONSENT_COOKIE = "SOCS=CAI"
        internal const val USER_LIBRARY_LANDING_BROWSE_ID = "FEmusic_library_landing"
        private val AUTH_REQUIRED_BROWSE_IDS = setOf(
            "FEmusic_liked_playlists",
            "FEmusic_library_landing",
            "FEmusic_liked_videos",
            "FEmusic_history",
            "FElibrary_playlists",
            "FEplaylist_aggregation",
            "VLLM",
        )
        private const val DNS_WARN_COOLDOWN_MS = 5_000L
        @Volatile
        private var lastDnsWarnAtMs: Long = 0L

        // Circuit breaker for repeated HTTP 400 from music.youtube.com (unsupported region / block).
        internal const val CATALOG_400_WINDOW_MS = 2 * 60_000L
        internal const val CATALOG_400_PAUSE_THRESHOLD = 4
        internal const val CATALOG_400_PAUSE_MS = 30_000L
        @Volatile private var catalog400Count: Int = 0
        @Volatile private var catalog400WindowStartMs: Long = 0L
        @Volatile private var catalogPausedUntilMs: Long = 0L
        @Volatile private var catalogRegionBlocked: Boolean = false

        internal fun nextCatalog400Count(
            currentCount: Int,
            windowStartMs: Long,
            nowMs: Long,
            windowMs: Long = CATALOG_400_WINDOW_MS,
        ): Int = if (windowStartMs == 0L || nowMs - windowStartMs > windowMs) 1 else currentCount + 1

        internal fun shouldPauseCatalogFor400(
            count: Int,
            threshold: Int = CATALOG_400_PAUSE_THRESHOLD,
        ): Boolean = count >= threshold

        internal fun isCatalogPaused(nowMs: Long = System.currentTimeMillis()): Boolean =
            nowMs < catalogPausedUntilMs

        internal fun noteCatalogHttpStatus(code: Int, operationName: String) {
            val now = System.currentTimeMillis()
            if (code in 200..299) {
                catalog400Count = 0
                catalogPausedUntilMs = 0L
                catalogRegionBlocked = false
                return
            }
            if (code != 400) return
            val count = nextCatalog400Count(catalog400Count, catalog400WindowStartMs, now)
            if (catalog400WindowStartMs == 0L || count == 1) {
                catalog400WindowStartMs = now
            }
            catalog400Count = count
            if (shouldPauseCatalogFor400(count)) {
                catalogPausedUntilMs = now + CATALOG_400_PAUSE_MS
                catalogRegionBlocked = true
                catalog400Count = 0
                catalog400WindowStartMs = 0L
                ObsidianLog.w(
                    "Obsidian",
                    "YouTube Music is not supported in your region right now ($operationName HTTP 400). " +
                        "Pausing catalog requests for ${CATALOG_400_PAUSE_MS / 1_000} seconds."
                )
            }
        }

        internal fun catalogUnsupportedMessage(): String? =
            if (catalogRegionBlocked && isCatalogPaused()) {
                "YouTube Music is not supported in your region right now. Try again later."
            } else {
                null
            }

        internal fun resolveEffectiveCookie(userCookie: String?, forceAnonymous: Boolean = false): String {
            if (forceAnonymous || userCookie.isNullOrBlank()) return DEFAULT_CONSENT_COOKIE
            return if (userCookie.contains("SOCS=", ignoreCase = true)) {
                userCookie
            } else {
                "$userCookie; $DEFAULT_CONSENT_COOKIE"
            }
        }

        internal fun classifyArtistShelf(
            shelfTitle: String,
            browsePageType: String = "",
            browseParams: String = "",
            moreBrowsePageType: String = "",
            moreBrowseParams: String = "",
        ): ArtistShelfKind {
            val title = shelfTitle.trim().lowercase()
            val pageType = browsePageType.ifBlank { moreBrowsePageType }
            val params = browseParams.ifBlank { moreBrowseParams }

            val isDiscographyEndpoint = pageType == "MUSIC_PAGE_TYPE_ARTIST_DISCOGRAPHY"
            if (title.contains("latest release") ||
                title.contains("new release") ||
                title.contains("último lanzamiento") ||
                title.contains("ultimo lanzamiento") ||
                title.contains("neueste veröffentlichung") ||
                title.contains("dernière sortie") ||
                title.contains("último lançamento") ||
                title.contains("последний релиз") ||
                title.contains("नवीनतम") ||
                title.contains("最新リリース") ||
                title.contains("최신 발매")
            ) {
                return ArtistShelfKind.LATEST_RELEASE
            }
            if ((isDiscographyEndpoint && params.contains("IAhoCAQI")) ||
                title.contains("single") ||
                EP_SHELF_HEADER_REGEX.containsMatchIn(title) ||
                title.contains("sencillo") ||
                title.contains("singol") ||
                title.contains("सिंगल") ||
                title.contains("сингл") ||
                title.contains("シングル") ||
                title.contains("싱글") ||
                title.contains("أغنية منفردة")
            ) {
                return ArtistShelfKind.SINGLES
            }
            if ((isDiscographyEndpoint && params.contains("ARoCAQI")) ||
                title == "albums" ||
                title.startsWith("album") ||
                title.contains("álbum") ||
                title.contains("alben") ||
                title.contains("अल्बम") ||
                title.contains("एल्बम") ||
                title.contains("альбом") ||
                title.contains("アルバム") ||
                title.contains("앨범") ||
                title.contains("ألبوم")
            ) {
                return ArtistShelfKind.ALBUMS
            }
            if (title.contains("appears on") ||
                title.contains("featured on") ||
                title.contains("featuring") ||
                title.contains("aparece en") ||
                title.contains("apparaît sur") ||
                title.contains("participa en") ||
                title.contains("zu hören auf") ||
                title.contains("участвует") ||
                title.contains("参加作品") ||
                title.contains("참여 작품") ||
                title.contains("피처링")
            ) {
                return ArtistShelfKind.FEATURED_ON
            }
            if (title.contains("fans might") ||
                title.contains("similar") ||
                title.contains("related") ||
                title.contains("artistas similares") ||
                title.contains("similaires") ||
                title.contains("ähnliche künstler") ||
                title.contains("artisti simili") ||
                title.contains("похожие") ||
                title.contains("関連アーティスト") ||
                title.contains("비슷한 아티스트") ||
                title.contains("मिलते-जुलते")
            ) {
                return ArtistShelfKind.SIMILAR_ARTISTS
            }
            return ArtistShelfKind.SONGS_OR_OTHER
        }

        internal fun normalizeRegionCode(raw: String?): String {
            val upper = raw?.trim()?.uppercase()?.takeIf { it.length == 2 && it.all { c -> c in 'A'..'Z' } } ?: return "US"
            return when (upper) {
                "UK" -> "GB"
                "XX", "ZZ", "EU", "AP", "AN", "T1", "XA", "XB", "EN" -> "US"
                else -> upper
            }
        }

        private val UNSUPPORTED_MUSIC_REGIONS = setOf(
            "CU", "IR", "KP", "LY", "MM", "PS", "SD", "SS", "SY", "XK"
        )

        /** Maps territories unsupported by music.youtube.com (which return HTTP 400) to US. */
        internal fun normalizeMusicRegionCode(raw: String?): String {
            val normalized = normalizeRegionCode(raw)
            return if (normalized in UNSUPPORTED_MUSIC_REGIONS) "US" else normalized
        }

        internal fun normalizeLanguageCode(raw: String): String = when (val code = raw.trim().lowercase()) {
            "iw" -> "he"
            "in" -> "id"
            "ji" -> "yi"
            else -> code.takeIf { it.length in 2..3 && it.all { c -> c in 'a'..'z' } } ?: "en"
        }

        internal fun formatArtistsDisplay(artists: List<String>, fallback: String = "Unknown"): String {
            val cleaned = artists.map { it.trim() }.filter { it.isNotBlank() }.distinct()
            return when (cleaned.size) {
                0 -> fallback
                1 -> cleaned[0]
                2 -> "${cleaned[0]} & ${cleaned[1]}"
                else -> "${cleaned.dropLast(1).joinToString(", ")} & ${cleaned.last()}"
            }
        }

        private val GENERIC_RELEASE_SUBTITLE_TOKENS = setOf(
            "song", "video", "album", "albums", "single", "singles", "ep", "eps", "playlist",
            "álbum", "alben", "sencillo", "singolo", "अल्बम", "एल्बम", "सिंगल",
            "альбом", "сингл", "アルバム", "シングル", "앨범", "싱글", "ألبوم"
        )
        private val DIGITS_ONLY_REGEX = Regex("^\\d+$")
        private val EP_SHELF_HEADER_REGEX = Regex("\\beps?\\b")

        internal fun extractSectionShelves(section: org.json.JSONObject?): List<org.json.JSONObject> {
            if (section == null) return emptyList()
            val directShelf = section.optJSONObject("musicShelfRenderer")
                ?: section.optJSONObject("musicPlaylistShelfRenderer")
                ?: section.optJSONObject("musicCarouselShelfRenderer")
                ?: section.optJSONObject("musicGridRenderer")
                ?: section.optJSONObject("playlistVideoListRenderer")
                ?: section.optJSONObject("gridRenderer")
            if (directShelf != null) return listOf(directShelf)
            val itemSection = section.optJSONObject("itemSectionRenderer") ?: return emptyList()
            val nested = itemSection.optJSONArray("contents") ?: return emptyList()
            val out = mutableListOf<org.json.JSONObject>()
            for (idx in 0 until nested.length()) {
                out.addAll(extractSectionShelves(nested.optJSONObject(idx)))
            }
            return out
        }

        private val NON_MUSIC_WEB_KEYWORDS = listOf(
            "tutorial", "how to", "unboxing", "review", "gameplay", "walkthrough",
            "vlog", "podcast", "episode", "audiobook", "lecture", "syllabus", "course",
            "coding", "programming", "python", "java", "javascript", "c++", "dbms",
            "computer fundamentals", "emerging technology", "data structure", "algorithm",
            "explained", "interview", "commentary", "reaction", "asmr", "speech",
            "news", "trailer", "highlights", "workout", "youtuber", "minecraft", "bgmi",
            "pubg", "free fire", "#shorts", "voiceover", "speaking", "ncert", "cbse",
            "exam", "comedy", "prank", "roast", "unbox"
        )
        private val NON_MUSIC_EPISODE_REGEX = Regex("""\bep\.?\s*#?\d+\b""", RegexOption.IGNORE_CASE)
        internal fun hasNonMusicKeyword(title: String, channel: String = ""): Boolean {
            val titleLower = title.trim().lowercase()
            val channelLower = channel.trim().lowercase()
            if (NON_MUSIC_EPISODE_REGEX.containsMatchIn(titleLower)) return true
            for (kw in NON_MUSIC_WEB_KEYWORDS) {
                if (titleLower.contains(kw) || channelLower.contains(kw)) return true
            }
            return false
        }

        internal fun extractTextField(obj: org.json.JSONObject?): String {
            if (obj == null) return ""
            obj.optString("content", "").trim().takeIf { it.isNotEmpty() }?.let { return it }
            obj.optString("simpleText", "").trim().takeIf { it.isNotEmpty() }?.let { return it }
            val runs = obj.optJSONArray("runs") ?: return ""
            val sb = StringBuilder()
            for (i in 0 until runs.length()) {
                sb.append(runs.optJSONObject(i)?.optString("text", "") ?: "")
            }
            return sb.toString().trim()
        }

        internal fun isGenericReleaseSubtitleToken(text: String): Boolean {
            val trimmed = text.trim()
            return trimmed.isEmpty() ||
                trimmed.equals("Unknown", ignoreCase = true) ||
                DIGITS_ONLY_REGEX.matches(trimmed) ||
                trimmed.lowercase() in GENERIC_RELEASE_SUBTITLE_TOKENS
        }

        internal fun normalizeArtistReleaseUploader(rawUploader: String, fallbackArtist: String?): String {
            val trimmed = rawUploader.trim()
            return if (isGenericReleaseSubtitleToken(trimmed)) {
                fallbackArtist?.takeIf { it.isNotBlank() } ?: "Unknown"
            } else {
                trimmed
            }
        }

        internal fun shouldFallbackToGlobalRegion(
            currentGl: String,
            isEmptyResult: Boolean,
            currentLanguage: String = "en",
        ): Boolean = isEmptyResult &&
            (!currentGl.equals("US", ignoreCase = true) || !currentLanguage.equals("en", ignoreCase = true))

        internal fun isAuthRequiredBrowseId(browseId: String?): Boolean =
            browseId != null && browseId in AUTH_REQUIRED_BROWSE_IDS

        internal fun sanitizeVisitorData(raw: String?): String? =
            raw?.trim()?.takeIf {
                it.isNotEmpty() &&
                    !it.equals("null", ignoreCase = true) &&
                    !it.equals("undefined", ignoreCase = true) &&
                    it.none(Char::isISOControl)
            }

        internal fun resolveVisitorDataForRequest(
            authenticated: Boolean,
            region: String,
            accountVisitorData: String?,
            cachedAnonVisitorData: String? = com.varun.obsidian.core.sources.YouTubeInnertubeResolver.peekCachedVisitorData(),
            fetchAnonVisitorData: ((String) -> String?)? = { gl ->
                if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
                    com.varun.obsidian.core.sources.YouTubeInnertubeResolver.fetchOrReuseVisitorData(gl)
                } else null
            },
        ): String? {
            if (authenticated) {
                return sanitizeVisitorData(accountVisitorData)
            }
            return sanitizeVisitorData(cachedAnonVisitorData)
                ?: sanitizeVisitorData(fetchAnonVisitorData?.invoke(region))
        }

        internal fun shouldRetryAnonymously(
            httpStatusCode: Int?,
            allowAnonymousRetry: Boolean,
            hasUserCookie: Boolean,
        ): Boolean {
            return allowAnonymousRetry && hasUserCookie &&
                (httpStatusCode == 401 || httpStatusCode == 403 || httpStatusCode == 200)
        }

        internal fun parseJsonObjectSafe(body: String?): org.json.JSONObject? {
            val trimmed = body?.trimStart() ?: return null
            if (!trimmed.startsWith("{")) return null
            return try {
                org.json.JSONObject(trimmed)
            } catch (_: Exception) {
                null
            }
        }

        private fun org.json.JSONObject.optNonBlank(key: String): String? =
            optString(key).takeIf { it.isNotBlank() && it != "null" }

        private fun org.json.JSONArray.joinRunText(): String =
            (0 until length()).joinToString("") { optJSONObject(it)?.optString("text").orEmpty() }.trim()

        private fun detectTitleScriptLanguage(title: String): String = when {
            title.any { it in '\u0900'..'\u097F' } -> "hi"
            title.any { it in '\u0B80'..'\u0BFF' } -> "ta"
            title.any { it in '\u0C00'..'\u0C7F' } -> "te"
            title.any { it in '\u0A80'..'\u0AFF' } -> "gu"
            title.any { it in '\u0A00'..'\u0A7F' } -> "pa"
            title.any { it in '\u0980'..'\u09FF' } -> "bn"
            else -> "en"
        }

        internal fun parseSearchSuggestionsJson(jsonResponse: org.json.JSONObject): SearchSuggestionsData {
            val queries = mutableListOf<String>()
            val entities = mutableListOf<SearchResult>()

            val contents = jsonResponse.optJSONArray("contents") ?: return SearchSuggestionsData()
            for (i in 0 until contents.length()) {
                val section = contents.optJSONObject(i)?.optJSONObject("searchSuggestionsSectionRenderer") ?: continue
                val itemsArray = section.optJSONArray("contents") ?: continue

                for (j in 0 until itemsArray.length()) {
                    val item = itemsArray.optJSONObject(j) ?: continue

                    // 1. Query suggestion (regular or signed-in history suggestion)
                    val suggestionRenderer = item.optJSONObject("searchSuggestionRenderer")
                        ?: item.optJSONObject("historySuggestionRenderer")
                    if (suggestionRenderer != null) {
                        val text = suggestionRenderer.optJSONObject("navigationEndpoint")
                            ?.optJSONObject("searchEndpoint")
                            ?.optNonBlank("query")
                            ?: suggestionRenderer.optJSONObject("suggestion")?.optJSONArray("runs")?.joinRunText()

                        if (!text.isNullOrBlank()) {
                            queries.add(text)
                        }
                        continue
                    }

                    // 2. Live media entity (artist, track, album, playlist)
                    val m = item.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                    val flexColumns = m.optJSONArray("flexColumns") ?: continue
                    val titleRuns = flexColumns.optJSONObject(0)
                        ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                        ?.optJSONObject("text")
                        ?.optJSONArray("runs")

                    val title = titleRuns?.joinRunText()?.takeIf { it.isNotBlank() } ?: "Unknown"

                    val subtitleRuns = flexColumns.optJSONObject(1)
                        ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                        ?.optJSONObject("text")
                        ?.optJSONArray("runs")

                    val subtitle = subtitleRuns?.joinRunText().orEmpty()

                    val thumbRenderer = m.optJSONObject("thumbnail")?.optJSONObject("musicThumbnailRenderer")
                    val isCircle = thumbRenderer?.optString("thumbnailCrop") == "MUSIC_THUMBNAIL_CROP_CIRCLE"
                    val thumbArray = thumbRenderer?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                    val thumbUrl = if (thumbArray != null && thumbArray.length() > 0) {
                        thumbArray.optJSONObject(thumbArray.length() - 1)?.optString("url") ?: ""
                    } else {
                        ""
                    }

                    val navEndpoint = m.optJSONObject("navigationEndpoint")
                    val browseEndpoint = navEndpoint?.optJSONObject("browseEndpoint")
                    val browseId = browseEndpoint?.optNonBlank("browseId")
                    val pageType = browseEndpoint?.optJSONObject("browseEndpointContextSupportedConfigs")
                        ?.optJSONObject("browseEndpointContextMusicConfig")?.optString("pageType")

                    val watchEndpoint = navEndpoint?.optJSONObject("watchEndpoint")
                    val watchVideoId = watchEndpoint?.optNonBlank("videoId")
                    val playVideoId = m.optJSONObject("overlay")
                        ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                        ?.optJSONObject("content")
                        ?.optJSONObject("musicPlayButtonRenderer")
                        ?.optJSONObject("playNavigationEndpoint")
                        ?.optJSONObject("watchEndpoint")
                        ?.optNonBlank("videoId")

                    val resolvedVideoId = watchVideoId ?: playVideoId ?: browseId ?: continue

                    val subtitleLower = subtitle.lowercase(java.util.Locale.ROOT)
                    val resolvedType = when {
                        isCircle || pageType == "MUSIC_PAGE_TYPE_ARTIST" || resolvedVideoId.startsWith("UC") || resolvedVideoId.startsWith("FEmusic_artist") -> "artist"
                        resolvedVideoId.startsWith("MPRE") || resolvedVideoId.startsWith("OLAK") -> "album"
                        resolvedVideoId.startsWith("VL") || resolvedVideoId.startsWith("PL") || resolvedVideoId.startsWith("RD") || resolvedVideoId.startsWith("UU") -> "playlist"
                        subtitleLower.startsWith("video") || subtitleLower.contains("• video") || subtitleLower.contains("video •") -> "video"
                        else -> "song"
                    }

                    val (cleanArtist, parsedViews) = TrackNormalizer.parseSubtitleArtistAndViews(subtitle)
                    val finalArtist = if (cleanArtist.isNotBlank() && !TrackNormalizer.isMetadataNoiseToken(cleanArtist)) {
                        cleanArtist
                    } else {
                        if (resolvedType == "artist") title else ""
                    }

                    entities.add(
                        SearchResult(
                            videoId = resolvedVideoId,
                            title = title,
                            uploader = finalArtist,
                            thumbnailUrl = thumbUrl,
                            views = parsedViews,
                            type = resolvedType,
                            playableId = watchVideoId ?: playVideoId,
                            canonicalId = generateCanonicalId(title, finalArtist),
                            language = detectTitleScriptLanguage(title),
                            qualityScore = 0,
                            durationSeconds = 0,
                            recencyScore = 0f,
                            trendingScore = 0f,
                            subtitle = null
                        )
                    )
                }
            }

            return SearchSuggestionsData(
                queries = queries.distinctBy { it.trim().lowercase(java.util.Locale.ROOT) },
                entities = entities.distinctBy { it.videoId }
            )
        }

        internal fun parseGoogleSuggestJson(body: String?): List<String> {
            val trimmed = body?.trimStart() ?: return emptyList()
            if (!trimmed.startsWith("[")) return emptyList()
            return try {
                val root = org.json.JSONArray(trimmed)
                val suggestions = root.optJSONArray(1) ?: return emptyList()
                buildList {
                    for (i in 0 until suggestions.length()) {
                        val value = suggestions.optString(i).trim()
                        if (value.isNotEmpty()) add(value)
                    }
                }.distinctBy { it.lowercase(java.util.Locale.ROOT) }
            } catch (_: Exception) {
                emptyList()
            }
        }
    }

    private val rejectedMusicLocales = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    private class CatalogAttempt(val region: String, val language: String) {
        var canFallback = true
        var lastHttpStatus: Int? = null
    }

    private fun localCatalog(): CatalogAttempt {
        val region = normalizeMusicRegionCode(userPreferencesManager.region)
        val language = normalizeLanguageCode(java.util.Locale.getDefault().language)
        if ("$region/$language" in rejectedMusicLocales) {
            return CatalogAttempt("US", "en")
        }
        return CatalogAttempt(region, language)
    }

    private fun buildWebRemixContext(catalog: CatalogAttempt, hlOverride: String? = null): org.json.JSONObject {
        val gl = catalog.region
        val hl = hlOverride?.takeIf { it.isNotBlank() } ?: catalog.language
        return org.json.JSONObject().apply {
            put("client", org.json.JSONObject().apply {
                put("clientName", "WEB_REMIX")
                put("clientVersion", WEB_REMIX_CLIENT_VERSION)
                put("gl", gl)
                put("hl", hl)
            })
        }
    }

    private suspend fun <T> withGlobalRegionFallback(
        isEmpty: (T) -> Boolean,
        fallbackOnHttp400Only: Boolean = false,
        block: suspend (CatalogAttempt) -> T,
    ): T {
        val local = localCatalog()
        val primary = block(local)
        if (!local.canFallback ||
            (fallbackOnHttp400Only && local.lastHttpStatus != 400) ||
            !shouldFallbackToGlobalRegion(local.region, isEmpty(primary), local.language)
        ) return primary
        // Repeating a rejected locale with only the country changed can fail identically.
        val fallbackAttempt = CatalogAttempt("US", "en")
        val fallback = block(fallbackAttempt)
        if (local.lastHttpStatus == 400 && (!isEmpty(fallback) || fallbackAttempt.lastHttpStatus != 400)) {
            if (rejectedMusicLocales.size < 32) {
                rejectedMusicLocales.add("${local.region}/${local.language}")
            }
        }
        return if (isEmpty(fallback)) primary else fallback
    }

    private suspend fun CatalogAttempt.executeJsonObject(
        request: okhttp3.Request,
        operationName: String,
        allowAnonymousRetry: Boolean = true,
        recordCatalog400: Boolean = true,
    ): org.json.JSONObject? {
        var lastHttpStatus: Int? = null
        val startAnon = request.header(HEADER_ANONYMOUS) != null
        val activeCookieAtStart = userAccountManager.getActiveCookie()
        val hasValidAuthAtStart = !activeCookieAtStart.isNullOrBlank() &&
            userAccountManager.getAuthHeader(MUSIC_ORIGIN) != null

        suspend fun executeOnce(req: okhttp3.Request, isAnonAttempt: Boolean): org.json.JSONObject? {
            if (MusicService.isCatalogPaused()) return null
            val sentUserAuth = !isAnonAttempt && hasValidAuthAtStart
            val (code, body) = try {
                suspendCancellableCoroutine<Pair<Int, String?>> { continuation ->
                    val call = client.newCall(req)
                    continuation.invokeOnCancellation { call.cancel() }
                    call.enqueue(object : okhttp3.Callback {
                        override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                            continuation.resumeWith(Result.failure(e))
                        }

                        override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                            continuation.resumeWith(runCatching {
                                response.use { it.code to if (it.isSuccessful) it.body?.string() else null }
                            })
                        }
                    })
                }
            } catch (e: java.io.IOException) {
                canFallback = false
                if (e !is java.net.UnknownHostException) throw e
                val now = System.currentTimeMillis()
                if (now - lastDnsWarnAtMs >= DNS_WARN_COOLDOWN_MS) {
                    lastDnsWarnAtMs = now
                    ObsidianLog.w("Obsidian", "$operationName DNS lookup failed for ${req.url.host}")
                }
                return null
            }
            lastHttpStatus = code
            this@executeJsonObject.lastHttpStatus = code
            if (code in 200..299 || (recordCatalog400 && (!isAnonAttempt || startAnon))) {
                MusicService.noteCatalogHttpStatus(code, operationName)
            }
            if (sentUserAuth) {
                activeCookieAtStart?.let { authCookie ->
                    if (code in 200..299) {
                        userAccountManager.recordCookieAccepted(authCookie)
                    } else if (code == 401 || code == 403) {
                        userAccountManager.recordCookieRejected(
                            "MusicService:$operationName",
                            authCookie,
                        )
                    }
                }
            }
            if (code !in 200..299) {
                if (code != 400) canFallback = false
                ObsidianLog.w("Obsidian", "$operationName HTTP $code from ${req.url.host}")
                return null
            }
            val parsed = parseJsonObjectSafe(body)
            if (parsed == null) {
                ObsidianLog.w("Obsidian", "$operationName returned unreadable response (HTTP $code)")
            }
            return parsed
        }

        val primary = executeOnce(request, isAnonAttempt = startAnon)
        if (primary != null) return primary
        if (!startAnon && shouldRetryAnonymously(lastHttpStatus, allowAnonymousRetry, hasValidAuthAtStart)) {
            val anonReq = request.newBuilder().header(HEADER_ANONYMOUS, "1").build()
            return executeOnce(anonReq, isAnonAttempt = true)
        }
        return null
    }

    private fun org.json.JSONObject.recordingLanguage(): String? =
        optString("audioLanguage", optString("defaultAudioLanguage", "")).takeIf { it.isNotBlank() && it != "null" }

    private fun org.json.JSONObject.explicitRating(): Boolean? {
        if (!isNull("isExplicit")) return opt("isExplicit") as? Boolean
        val badges = optJSONArray("badges") ?: return null
        for (i in 0 until badges.length()) {
            val icon = badges.optJSONObject(i)?.optJSONObject("musicInlineBadgeRenderer")
                ?.optJSONObject("icon")?.optString("iconType")
            if (icon == "MUSIC_EXPLICIT_BADGE") return true
        }
        return null
    }

    data class SearchResponse(
        val results: List<SearchResult>,
        val continuationToken: String?,
        val spellCorrection: String? = null,
        val topMatch: SearchResult? = null,
        val unavailable: Boolean = false
    )

    suspend fun searchYouTubeMusic(
        query: String,
        continuationToken: String? = null,
        filterParams: String? = null,
        rank: Boolean = true,
    ): SearchResponse =
        if (continuationToken != null) {
            searchYouTubeMusicInternal(query, continuationToken, filterParams, localCatalog(), rank)
        } else {
            withGlobalRegionFallback(isEmpty = { it.results.isEmpty() && it.topMatch == null }) { catalog ->
                searchYouTubeMusicInternal(query, continuationToken, filterParams, catalog, rank)
            }
        }

    private suspend fun searchYouTubeMusicInternal(
        query: String,
        continuationToken: String?,
        filterParams: String?,
        catalog: CatalogAttempt,
        rank: Boolean = true,
    ): SearchResponse = withContext(Dispatchers.IO) {
        val startedAtMs = System.currentTimeMillis()
        try {
            val jsonBody = org.json.JSONObject().apply {
                put("context", buildWebRemixContext(catalog))
                if (continuationToken != null) {
                    put("continuation", continuationToken)
                } else {
                    put("query", query)
                    if (filterParams != null) {
                        put("params", filterParams)
                    }
                }
            }
            
            val requestBody = jsonBody.toString().toRequestBody("application/json".toMediaType())
            
            val request = okhttp3.Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/search?prettyPrint=false")
                .post(requestBody)
                .build()
                
            val jsonObject = catalog.executeJsonObject(request, "searchYouTubeMusic")
                ?: return@withContext SearchResponse(emptyList(), null, unavailable = true)
            
            val allItemsArray = org.json.JSONArray()
            var nextToken: String? = null
            var spellCorrection: String? = null
            var parsedTopMatch: SearchResult? = null
            
            if (continuationToken != null) {
                // Continuation response format
                val continuationContents = jsonObject.optJSONObject("continuationContents")
                if (continuationContents != null) {
                    val shelf = continuationContents.optJSONObject("musicShelfContinuation")
                    val arr = shelf?.optJSONArray("contents")
                    if (arr != null) {
                        for (i in 0 until arr.length()) allItemsArray.put(arr.optJSONObject(i))
                    }
                    nextToken = shelf?.optJSONArray("continuations")?.optJSONObject(0)
                        ?.optJSONObject("nextContinuationData")?.optNonBlank("continuation")
                }
            } else {
                // Initial response format
                val sectionListContents = jsonObject.optJSONObject("contents")
                    ?.optJSONObject("tabbedSearchResultsRenderer")
                    ?.optJSONArray("tabs")?.optJSONObject(0)
                    ?.optJSONObject("tabRenderer")
                    ?.optJSONObject("content")
                    ?.optJSONObject("sectionListRenderer")
                    ?.optJSONArray("contents")
                    
                if (sectionListContents != null) {
                    for (i in 0 until sectionListContents.length()) {
                        val section = sectionListContents.optJSONObject(i)
                        
                        // Check for Did You Mean / Spell Correction
                        val itemSection = section.optJSONObject("itemSectionRenderer")
                        if (itemSection != null) {
                            val contents = itemSection.optJSONArray("contents")
                            if (contents != null && contents.length() > 0) {
                                val firstItem = contents.optJSONObject(0)
                                if (firstItem?.has("didYouMeanRenderer") == true) {
                                    spellCorrection = firstItem.optJSONObject("didYouMeanRenderer")?.optJSONObject("correctedQuery")?.optJSONArray("runs")?.joinRunText()?.takeIf { it.isNotBlank() }
                                } else if (firstItem?.has("showingResultsForRenderer") == true) {
                                    spellCorrection = firstItem.optJSONObject("showingResultsForRenderer")?.optJSONObject("correctedQuery")?.optJSONArray("runs")?.joinRunText()?.takeIf { it.isNotBlank() }
                                } else if (firstItem?.has("musicResponsiveListItemRenderer") == true) {
                                    for (j in 0 until contents.length()) allItemsArray.put(contents.optJSONObject(j))
                                }
                            }
                        }
                        
                        // Check for Top Result (Artist/Card/Song/Album)
                        val cardShelf = section.optJSONObject("musicCardShelfRenderer")
                        if (cardShelf != null) {
                            val cardTitleRuns = cardShelf.optJSONObject("title")?.optJSONArray("runs")
                            val cardTitle = cardTitleRuns?.joinRunText().orEmpty()

                            val cardSubtitleRuns = cardShelf.optJSONObject("subtitle")?.optJSONArray("runs")
                            val cardSubtitle = cardSubtitleRuns?.let { runs ->
                                (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() }
                            }.orEmpty()

                            val cardThumbnails = cardShelf.optJSONObject("thumbnail")?.optJSONObject("musicThumbnailRenderer")
                                ?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                            val cardThumb = cardThumbnails?.let { thumbs ->
                                if (thumbs.length() > 0) thumbs.optJSONObject(thumbs.length() - 1)?.optString("url").orEmpty() else ""
                            }.orEmpty()

                            val songVideoId = cardShelf.optJSONObject("onTap")?.optJSONObject("watchEndpoint")?.optNonBlank("videoId")
                                ?: cardTitleRuns?.optJSONObject(0)?.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint")?.optNonBlank("videoId")
                                ?: cardShelf.optJSONArray("buttons")?.optJSONObject(0)?.optJSONObject("musicPlayButtonRenderer")?.optJSONObject("playNavigationEndpoint")?.optJSONObject("watchEndpoint")?.optNonBlank("videoId")

                            val browseId = cardShelf.optJSONObject("onTap")?.optJSONObject("browseEndpoint")?.optNonBlank("browseId")
                                ?: cardTitleRuns?.optJSONObject(0)?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optNonBlank("browseId")
                            val pageType = cardShelf.optJSONObject("onTap")?.optJSONObject("browseEndpoint")
                                ?.optJSONObject("browseEndpointContextSupportedConfigs")
                                ?.optJSONObject("browseEndpointContextMusicConfig")?.optString("pageType").orEmpty()

                            val cardSubtitleLower = cardSubtitle.lowercase()
                            val isCardExplicitSong = cardSubtitleLower.startsWith("song") || cardSubtitleLower.contains("• song") || cardSubtitleLower.contains("song •")
                            val isCardExplicitVideo = cardSubtitleLower.startsWith("video") || cardSubtitleLower.contains("• video") || cardSubtitleLower.contains("video •")

                            val (cleanArtist, parsedViews) = TrackNormalizer.parseSubtitleArtistAndViews(cardSubtitle)

                            if (!songVideoId.isNullOrBlank() || isCardExplicitSong || isCardExplicitVideo) {
                                val finalSongId = songVideoId?.takeIf { it.isNotBlank() } ?: browseId.orEmpty()
                                if (AudioStreamRepository.isValidYouTubeVideoId(finalSongId)) {
                                    parsedTopMatch = SearchResult(
                                        videoId = finalSongId,
                                        title = cardTitle,
                                        uploader = cleanArtist.ifBlank { "Song" },
                                        views = parsedViews,
                                        thumbnailUrl = ArtworkUtils.stripFastTier(cardThumb),
                                        type = if (isCardExplicitVideo) "video" else "song"
                                    )
                                }
                            } else if (!browseId.isNullOrBlank()) {
                                val isRealArtist = (browseId.startsWith("UC") || browseId.startsWith("FE")) && ("ARTIST" in pageType || cardSubtitleLower.contains("artist"))
                                val isRealAlbum = (browseId.startsWith("MPRE") || browseId.startsWith("OLAK")) && ("ALBUM" in pageType || cardSubtitleLower.contains("album") || cardSubtitleLower.contains("single") || cardSubtitleLower.contains("ep"))
                                val isRealPlaylist = browseId.startsWith("VL") || browseId.startsWith("PL") ||
                                    browseId.startsWith("RD") || browseId.startsWith("UU")

                                val entityType = when {
                                    isRealArtist -> "artist"
                                    isRealAlbum -> "album"
                                    isRealPlaylist -> "playlist"
                                    AudioStreamRepository.isValidYouTubeVideoId(browseId) -> "song"
                                    else -> null
                                }
                                if (entityType != null) {
                                    parsedTopMatch = SearchResult(
                                        videoId = browseId,
                                        title = cardTitle,
                                        uploader = if (isRealArtist) {
                                            if (cleanArtist.isNotBlank() && !cleanArtist.equals("artist", ignoreCase = true)) cleanArtist else cardTitle
                                        } else {
                                            cleanArtist.ifBlank { entityType.replaceFirstChar { it.uppercase() } }
                                        },
                                        views = parsedViews,
                                        thumbnailUrl = ArtworkUtils.stripFastTier(cardThumb),
                                        type = entityType
                                    )
                                }
                            }

                            // parsedTopMatch already holds full metadata (id, artwork, artist, views, type)
                        }
                        
                        // Check for Music Shelf (the actual results if filtered by params)
                        val shelf = section.optJSONObject("musicShelfRenderer")
                        if (shelf != null) {
                            val contents = shelf.optJSONArray("contents") ?: shelf.optJSONArray("items")
                            if (contents != null) {
                                for (j in 0 until contents.length()) allItemsArray.put(contents.optJSONObject(j))
                            }
                            
                            val continuations = shelf.optJSONArray("continuations")
                            if (continuations != null && continuations.length() > 0) {
                                nextToken = continuations.optJSONObject(0)?.optJSONObject("nextContinuationData")?.optNonBlank("continuation")
                            }
                        }
                    }
                }
            }
                
            if (allItemsArray.length() == 0 && parsedTopMatch == null) {
                return@withContext SearchResponse(emptyList(), null, spellCorrection, null)
            }
                
            val results = mutableListOf<SearchResult>()
            if (parsedTopMatch != null && parsedTopMatch.videoId.isNotBlank()) {
                results.add(parsedTopMatch)
            }
            
            for (i in 0 until allItemsArray.length()) {
                val item = allItemsArray.optJSONObject(i)?.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                val titleRuns = item.optJSONArray("flexColumns")?.optJSONObject(0)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")?.optJSONArray("runs")
                var browseId = item.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")
                if (browseId.isNullOrBlank()) {
                    browseId = titleRuns?.optJSONObject(0)?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")
                }
                val overlayWatchId = item.optJSONObject("overlay")
                    ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                    ?.optJSONObject("content")
                    ?.optJSONObject("musicPlayButtonRenderer")
                    ?.optJSONObject("playNavigationEndpoint")
                    ?.optJSONObject("watchEndpoint")
                    ?.optString("videoId")
                val fallbackVideoId = item.optJSONObject("playlistItemData")?.optString("videoId")?.takeIf { it.isNotBlank() }
                    ?: item.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint")?.optString("videoId")?.takeIf { it.isNotBlank() }
                    ?: overlayWatchId?.takeIf { it.isNotBlank() }
                    ?: titleRuns?.optJSONObject(0)?.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint")?.optString("videoId")?.takeIf { it.isNotBlank() }
                    
                val videoId = if (!browseId.isNullOrBlank() && (browseId.startsWith("VL") || browseId.startsWith("PL") || browseId.startsWith("MPRE") || browseId.startsWith("OLAK") || browseId.startsWith("UC") || browseId.startsWith("FE"))) {
                    browseId
                } else {
                    fallbackVideoId ?: browseId
                }
                
                if (videoId.isNullOrBlank()) continue

                
                val flexColumns = item.optJSONArray("flexColumns")
                
                val title = if (titleRuns != null && titleRuns.length() > 0) {
                    val sb = StringBuilder()
                    for (rIdx in 0 until titleRuns.length()) {
                        sb.append(titleRuns.optJSONObject(rIdx)?.optString("text") ?: "")
                    }
                    sb.toString().trim().ifBlank { "Unknown" }
                } else {
                    "Unknown"
                }
                    
                var uploader = "Unknown"
                var type = when {
                    videoId.startsWith("VL") || videoId.startsWith("PL") || videoId.startsWith("RDAMPL") -> "playlist"
                    videoId.startsWith("MPRE") || videoId.startsWith("OLAK5uy_") || videoId.startsWith("OLAK") -> "album"
                    videoId.startsWith("UC") || videoId.startsWith("FEmusic_artist") || videoId.startsWith("FE") -> "artist"
                    else -> "song"
                }
                var views: Long = 0
                var durationSeconds = 0
                var recencyScore = 0f
                var trendingScore = 0f
                var language = "en"
                var qualityScore = 0
                var extractedAlbumId: String? = null
                var extractedAlbumName: String? = null
                var extractedArtistId: String? = null
                val extractedArtistBrowseIds = LinkedHashMap<String, String>()

                val titleLower = title.lowercase()
                val queryLower = query.lowercase()
                val queryHasRemix = queryLower.contains("remix") || queryLower.contains("mix") || queryLower.contains("dj")
                val queryHasCover = queryLower.contains("cover")
                val queryHasSlowed = queryLower.contains("slowed") || queryLower.contains("reverb")
                val queryHasLofi = queryLower.contains("lofi") || queryLower.contains("lo-fi")

                if (titleLower.contains("nonstop") || titleLower.contains("dj mix") || titleLower.contains("mashup") || titleLower.contains("compilation") || titleLower.contains("jukebox")) {
                    qualityScore -= 3
                }
                if (!queryHasRemix && (titleLower.contains("remix") || titleLower.contains("club mix") || titleLower.contains("dance mix") || titleLower.contains("flip") || titleLower.contains("bass boosted") || titleLower.contains("8d"))) {
                    qualityScore -= 4
                }
                if (!queryHasCover && (titleLower.contains("cover") || titleLower.contains("tribute") || titleLower.contains("parody") || titleLower.contains("karaoke"))) {
                    qualityScore -= 4
                }
                if (!queryHasSlowed && (titleLower.contains("slowed") || titleLower.contains("reverb") || titleLower.contains("sped up"))) {
                    qualityScore -= 4
                }
                if (!queryHasLofi && (titleLower.contains("lofi") || titleLower.contains("lo-fi"))) {
                    qualityScore -= 3
                }
                if (title.equals(query.trim(), ignoreCase = true)) {
                    qualityScore += 5
                }
                
                language = detectTitleScriptLanguage(title)
                
                val artistRuns = flexColumns?.optJSONObject(1)
                    ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                    ?.optJSONObject("text")
                    ?.optJSONArray("runs")
                
                if (artistRuns != null && artistRuns.length() > 0) {
                    val fullSubText = StringBuilder()
                    for (j in 0 until artistRuns.length()) {
                        fullSubText.append(artistRuns.optJSONObject(j)?.optString("text") ?: "")
                    }
                    val subText = fullSubText.toString().lowercase()
                    if (type == "song") {
                        type = when {
                            subText.startsWith("video") -> "video"
                            subText.startsWith("artist") -> "artist"
                            subText.startsWith("album") -> "album"
                            subText.startsWith("playlist") -> "playlist"
                            else -> "song"
                        }
                    }
                    
                    // Extract all artists by checking their browseId, or fallback to text parsing
                    val parsedArtists = mutableListOf<String>()
                    var reachedSeparator = false

                    val numCols = flexColumns?.length() ?: 0
                    for (cIdx in 1 until numCols) {
                        val cRuns = flexColumns?.optJSONObject(cIdx)
                            ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                            ?.optJSONObject("text")
                            ?.optJSONArray("runs") ?: continue
                        for (rIdx in 0 until cRuns.length()) {
                            val rObj = cRuns.optJSONObject(rIdx) ?: continue
                            val rBrowse = rObj.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
                            val rId = rBrowse?.optString("browseId")
                            val rType = rBrowse?.optJSONObject("browseEndpointContextSupportedConfigs")
                                ?.optJSONObject("browseEndpointContextMusicConfig")?.optString("pageType").orEmpty()
                            if (!rId.isNullOrBlank()) {
                                if (rId.startsWith("MPRE") || rId.startsWith("OLAK") || "ALBUM" in rType) {
                                    if (extractedAlbumId == null) {
                                        extractedAlbumId = rId
                                        extractedAlbumName = rObj.optString("text").trim()
                                    }
                                } else if (rId.startsWith("UC") || rId.startsWith("FE") || "ARTIST" in rType) {
                                    val rText = rObj.optString("text").trim()
                                    if (rText.isNotBlank()) {
                                        extractedArtistBrowseIds.putIfAbsent(
                                            com.varun.obsidian.features.player.normalizedArtistName(rText),
                                            rId
                                        )
                                    }
                                    if (extractedArtistId == null) {
                                        extractedArtistId = rId
                                    }
                                }
                            }
                        }
                    }

                    for (j in 0 until artistRuns.length()) {
                        val runObj = artistRuns.optJSONObject(j) ?: continue
                        val text = runObj.optString("text", "")
                        
                        if (text == " • " || text == " · " || text.trim() == "•" || text.trim() == "·" || text.trim() == "\u2022") {
                            // If we already found artists, reaching a dot usually means album or year is next
                            if (parsedArtists.isNotEmpty()) {
                                reachedSeparator = true
                            }
                            continue
                        }
                        
                        val browseId = runObj.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")
                        if (browseId != null && (browseId.startsWith("UC") || browseId.startsWith("FE") || browseId.startsWith("FEmusic_artist"))) {
                            val cleanName = text.trim()
                            if (cleanName.isNotBlank()) {
                                extractedArtistBrowseIds.putIfAbsent(
                                    com.varun.obsidian.features.player.normalizedArtistName(cleanName),
                                    browseId
                                )
                                if (extractedArtistId == null) extractedArtistId = browseId
                                if (!parsedArtists.contains(cleanName)) parsedArtists.add(cleanName)
                            }
                        } else if (!reachedSeparator && text.isNotBlank() && text != "&" && text != "," && text.lowercase() != "song" && text.lowercase() != "video" && text.lowercase() != "album") {
                            // Fallback if no browseId but it's in the first section (before first bullet)
                            // Ignore standalone '&' or ','
                            val cleanText = text.replace(",", "").replace("&", "").trim()
                            if (cleanText.isNotBlank() && !parsedArtists.contains(cleanText)) {
                                parsedArtists.add(cleanText)
                            }
                        }
                    }
                    
                    if (parsedArtists.isNotEmpty()) {
                        uploader = formatArtistsDisplay(parsedArtists)
                    } else {
                        var foundArtist = false
                        for (j in 0 until artistRuns.length()) {
                            val t = artistRuns.optJSONObject(j)?.optString("text")?.trim() ?: ""
                            if (!TrackNormalizer.isMetadataNoiseToken(t) && !t.contains("•") && !t.contains("·")) {
                                uploader = t
                                foundArtist = true
                                break
                            }
                        }
                        if (!foundArtist) {
                            uploader = ""
                        }
                    }

                    // Scan ALL metadata flex columns (1..N) so play/view counts and release years in extra columns are captured
                    val currentYear = Calendar.getInstance().get(Calendar.YEAR)
                    for (cIdx in 1 until numCols) {
                        val cRuns = flexColumns?.optJSONObject(cIdx)
                            ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                            ?.optJSONObject("text")
                            ?.optJSONArray("runs") ?: continue
                        for (j in 0 until cRuns.length()) {
                            val text = cRuns.optJSONObject(j)?.optString("text")?.trim() ?: ""
                            if (text.isEmpty()) continue
                            val textLower = text.lowercase()

                            if (textLower.contains("play") || textLower.contains("view")) {
                                val parsedCount = TrackNormalizer.parseSubtitleArtistAndViews(text).second
                                if (parsedCount > views) views = parsedCount
                            } else if (text.matches(Regex("\\d{1,2}:\\d{2}(:\\d{2})?"))) {
                                val parts = text.split(":")
                                durationSeconds = if (parts.size == 3) {
                                    parts[0].toInt() * 3600 + parts[1].toInt() * 60 + parts[2].toInt()
                                } else {
                                    parts[0].toInt() * 60 + parts[1].toInt()
                                }
                            } else if (textLower.contains("ago")) {
                                val num = textLower.replace(Regex("[^0-9]"), "").toFloatOrNull() ?: 0f
                                val days = when {
                                    textLower.contains("hour") || textLower.contains("minute") -> 0f
                                    textLower.contains("day") -> num
                                    textLower.contains("week") -> num * 7f
                                    textLower.contains("month") -> num * 30f
                                    textLower.contains("year") -> num * 365f
                                    else -> 180f
                                }
                                recencyScore = maxOf(recencyScore, maxOf(0f, 1f - (days / 365f)))
                            } else {
                                val yearMatch = Regex("""\b((?:19|20)\d{2})\b""").find(text)
                                val year = yearMatch?.groupValues?.get(1)?.toIntOrNull()
                                if (year != null && year <= currentYear + 1) {
                                    val ageYears = (currentYear - year).coerceAtLeast(0)
                                    val yearScore = when (ageYears) {
                                        0 -> 1.0f
                                        1 -> 0.85f
                                        2 -> 0.68f
                                        3, 4 -> 0.45f
                                        in 5..8 -> 0.25f
                                        else -> 0.08f
                                    }
                                    recencyScore = maxOf(recencyScore, yearScore)
                                }
                            }
                        }
                    }
                    
                    if (uploader.endsWith(" - Topic") || item.optJSONArray("badges")?.let { it.length() > 0 } == true) {
                        qualityScore += 3
                    }
                    
                    trendingScore = if (recencyScore > 0.8f && views > 1_000_000) 1f
                        else if (recencyScore > 0.5f && views > 10_000_000) 0.8f
                        else if (views > 100_000_000) 0.5f
                        else 0f
                }
                
                var thumbnailUrl = ""
                val thumbnails = item.optJSONObject("thumbnail")
                    ?.optJSONObject("musicThumbnailRenderer")
                    ?.optJSONObject("thumbnail")
                    ?.optJSONArray("thumbnails")
                
                val fallbackThumb = if (AudioStreamRepository.isValidYouTubeVideoId(videoId)) {
                    "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
                } else {
                    ""
                }
                if (thumbnails != null && thumbnails.length() > 0) {
                    val rawUrl = thumbnails.optJSONObject(thumbnails.length() - 1)?.optString("url") ?: ""
                    thumbnailUrl = when {
                        rawUrl.contains("=w") || rawUrl.contains("=s") -> {
                            qualityScore += 2
                            ArtworkUtils.stripFastTier(rawUrl)
                        }
                        rawUrl.isNotEmpty() -> ArtworkUtils.stripFastTier(rawUrl)
                        else -> {
                            qualityScore -= 2
                            fallbackThumb
                        }
                    }
                } else {
                    qualityScore -= 2
                    thumbnailUrl = fallbackThumb
                }
                results.add(
                    SearchResult(
                        videoId = videoId,
                        title = title,
                        uploader = uploader,
                        thumbnailUrl = thumbnailUrl,
                        views = views,
                        type = type,
                        playableId = null,
                        canonicalId = generateCanonicalId(title, uploader),
                        language = language,
                        qualityScore = qualityScore,
                        durationSeconds = durationSeconds,
                        recencyScore = recencyScore,
                        trendingScore = trendingScore,
                        subtitle = null,
                        albumId = extractedAlbumId,
                        albumName = extractedAlbumName,
                        artistId = extractedArtistId,
                        artistBrowseIds = extractedArtistBrowseIds,
                        isrc = item.optString("isrc", "").takeIf { it.isNotBlank() && it != "null" },
                        isExplicit = item.explicitRating(),
                        recordingLanguage = item.recordingLanguage()
                    )
                )
            }
            
            val rankedResults = if (rank && continuationToken == null && results.size > 1 && (filterParams == SearchFilter.SONGS.params || filterParams == SearchFilter.VIDEOS.params)) {
                SearchRanking.rankResults(results, query)
            } else {
                results.distinctBy { it.videoId }
            }
            
            ObsidianLog.d(
                "MusicService",
                "searchYouTubeMusic: results=" + rankedResults.size +
                    " items=" + allItemsArray.length() +
                    " next=" + (nextToken != null) +
                    " ms=" + (System.currentTimeMillis() - startedAtMs)
            )
            SearchResponse(rankedResults, nextToken, spellCorrection, parsedTopMatch)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            com.varun.obsidian.core.utils.ObsidianLog.w("Obsidian", "Operation failed", e)
            SearchResponse(emptyList(), null, unavailable = true)
        }
    }

    open fun buildMediaItem(
        result: SearchResult,
        preferLocalDownload: Boolean = false
    ): androidx.media3.common.MediaItem {
        // ARTWORK IDENTITY CONTRACT: MediaItems carry the provider's ORIGINAL thumbnail URL
        // when streaming online, or the verified local artwork/audio file when launched from
        // Downloads or while offline.
        val isVideo = result.isVideo
        val isLocalSourceId = AudioStreamRepository.isLocalMediaId(result.videoId)
        // Only play a downloaded local copy when explicitly launched from a Download folder
        // (preferLocalDownload = true) or for device-local files. Home/Search taps always stream online.
        val downloaded = if (preferLocalDownload) {
            downloadRepository.getCompletedLocalAudioUri(result.videoId)
        } else null
        val localAudioUri = downloaded ?: if (isLocalSourceId) {
            AudioStreamRepository.toLocalMediaUri(result.videoId).toString()
        } else null
        val localArtworkUri = if (localAudioUri != null || preferLocalDownload) {
            downloadRepository.getCompletedLocalArtworkUri(result.videoId)
        } else {
            null
        }
        val extras = android.os.Bundle().apply {
            putBoolean("isVideo", isVideo)
            putBoolean("isDownloaded", localAudioUri != null)
            putString("type", result.type)
            result.recordingLanguage?.let { putString("recordingLanguage", it) }
            result.albumId?.let { putString("albumId", it) }
            result.albumName?.let { putString("albumName", it) }
            result.artistId?.let { putString("artistId", it) }
            if (result.artistBrowseIds.isNotEmpty()) {
                putBundle(
                    "artistBrowseIds",
                    android.os.Bundle().apply {
                        result.artistBrowseIds.forEach { (k, v) -> putString(k, v) }
                    }
                )
            }
        }
        val (cleanArtist, _) = TrackNormalizer.parseSubtitleArtistAndViews(result.uploader)
        val finalArtist = if (cleanArtist.isNotBlank() && !cleanArtist.equals("song", ignoreCase = true) && !cleanArtist.equals("video", ignoreCase = true)) {
            cleanArtist
        } else {
            result.uploader.ifBlank { "Unknown" }
        }
        val effectiveArtwork = localArtworkUri ?: result.thumbnailUrl
        val metadata = MediaMetadata.Builder()
            .setTitle(result.title)
            .setArtist(finalArtist)
            .apply {
                result.albumName?.let { setAlbumTitle(it) }
                if (effectiveArtwork.isNotBlank()) {
                    setArtworkUri(Uri.parse(effectiveArtwork))
                }
            }
            .setExtras(extras)
            .build()
        val playbackUri = if (localAudioUri != null) {
            Uri.parse(localAudioUri)
        } else {
            val uriBuilder = Uri.parse("youtube://${result.videoId}").buildUpon()
            if (result.title.isNotBlank()) uriBuilder.appendQueryParameter("n", result.title)
            if (finalArtist.isNotBlank()) uriBuilder.appendQueryParameter("a", finalArtist)
            if (result.durationSeconds > 0) uriBuilder.appendQueryParameter("d", result.durationSeconds.toString())
            if (isVideo) uriBuilder.appendQueryParameter("m", "1")
            if (preferLocalDownload) uriBuilder.appendQueryParameter("prefer_download", "1")
            uriBuilder.build()
        }
        return MediaItem.Builder()
            .setMediaId(result.videoId)
            .setUri(playbackUri)
            .setMediaMetadata(metadata)
            .build()
    }

    suspend fun getRecommendations(seedTrack: androidx.media3.common.MediaItem, centroidKeyword: String? = null): List<SearchResult> {
        val title = seedTrack.mediaMetadata.title?.toString() ?: ""
        val artist = seedTrack.mediaMetadata.artist?.toString() ?: ""
        val query = if (!centroidKeyword.isNullOrBlank() && centroidKeyword != artist) {
            "$title by $artist similar to $centroidKeyword radio"
        } else {
            "$title by $artist radio"
        }
        return searchYouTubeMusic(query).results
    }

    suspend fun getHome(browseId: String = "FEmusic_home", continuationToken: String? = null, filterParams: String? = null): HomePage =
        if (isAuthRequiredBrowseId(browseId)) {
            getHomeInternal(browseId, continuationToken, filterParams, localCatalog())
        } else {
            withGlobalRegionFallback(isEmpty = { it.sections.isEmpty() }) { catalog ->
                getHomeInternal(browseId, continuationToken, filterParams, catalog)
            }
        }

    private suspend fun getHomeInternal(
        browseId: String,
        continuationToken: String?,
        filterParams: String?,
        catalog: CatalogAttempt,
    ): HomePage = withContext(Dispatchers.IO) {
        try {
            val jsonBody = org.json.JSONObject().apply {
                put("context", buildWebRemixContext(catalog))
                if (!continuationToken.isNullOrBlank()) {
                    put("continuation", continuationToken)
                } else {
                    put("browseId", browseId)
                    if (!filterParams.isNullOrBlank()) {
                        put("params", filterParams)
                    }
                }
            }
            
            val requestBody = jsonBody.toString().toRequestBody("application/json".toMediaType())
            
            val request = okhttp3.Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/browse?prettyPrint=false")
                .post(requestBody)
                .build()
                
            val jsonObject = catalog.executeJsonObject(
                request = request,
                operationName = "getHome",
                allowAnonymousRetry = continuationToken == null && !isAuthRequiredBrowseId(browseId),
            )
                ?: return@withContext HomePage()
            
            var nextToken: String? = null
            val chips = mutableListOf<Chip>()
            val sections = mutableListOf<HomeSection>()
            
            val sectionListContents = if (continuationToken != null) {
                val appended = PlaylistPage.continuation(jsonObject)
                val continuationContents = jsonObject.optJSONObject("continuationContents")
                val contShelf = continuationContents?.optJSONObject("sectionListContinuation")
                    ?: continuationContents?.optJSONObject("gridContinuation")
                    ?: continuationContents?.optJSONObject("musicShelfContinuation")
                    ?: continuationContents?.optJSONObject("musicPlaylistShelfContinuation")
                nextToken = contShelf?.optJSONArray("continuations")?.optJSONObject(0)
                    ?.optJSONObject("nextContinuationData")?.optString("continuation")
                if (appended != null && contShelf == null) {
                    nextToken = appended.next
                    org.json.JSONArray().put(org.json.JSONObject().put("gridRenderer",
                        org.json.JSONObject().put("items", appended.items)))
                } else if (contShelf != null &&
                    (continuationContents?.optJSONObject("gridContinuation") != null ||
                        continuationContents?.optJSONObject("musicShelfContinuation") != null ||
                        continuationContents?.optJSONObject("musicPlaylistShelfContinuation") != null)
                ) {
                    // Wrap direct grid/shelf continuation as a synthetic section so the unified shelf loop parses it
                    org.json.JSONArray().put(org.json.JSONObject().put("gridRenderer", contShelf))
                } else {
                    contShelf?.optJSONArray("contents")
                }
            } else {
                val browseTabs = jsonObject.optJSONObject("contents")
                    ?.optJSONObject("singleColumnBrowseResultsRenderer")
                    ?.optJSONArray("tabs")
                val twoCol = jsonObject.optJSONObject("contents")?.optJSONObject("twoColumnBrowseResultsRenderer")
                val contents = browseTabs?.optJSONObject(0)
                    ?.optJSONObject("tabRenderer")
                    ?.optJSONObject("content")
                    ?.optJSONObject("sectionListRenderer")
                    ?: twoCol?.optJSONObject("secondaryContents")?.optJSONObject("sectionListRenderer")
                    ?: twoCol?.optJSONArray("tabs")?.optJSONObject(0)
                        ?.optJSONObject("tabRenderer")?.optJSONObject("content")?.optJSONObject("sectionListRenderer")

                nextToken = contents?.optJSONArray("continuations")?.optJSONObject(0)
                    ?.optJSONObject("nextContinuationData")?.optString("continuation")

                val chipArray = contents?.optJSONObject("header")
                    ?.optJSONObject("chipCloudRenderer")
                    ?.optJSONArray("chips")

                if (chipArray != null) {
                    for (i in 0 until chipArray.length()) {
                        val chipData = chipArray.optJSONObject(i)?.optJSONObject("chipCloudChipRenderer")
                        val text = chipData?.optJSONObject("text")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                        val params = chipData?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("params")
                        if (text != null) {
                            chips.add(Chip(text, params))
                        }
                    }
                }
                contents?.optJSONArray("contents")
            }

            if (sectionListContents != null) {
                for (i in 0 until sectionListContents.length()) {
                    val sectionRenderer = sectionListContents.optJSONObject(i)
                    // Unwrap itemSectionRenderer -> gridRenderer / musicShelfRenderer / musicPlaylistShelfRenderer
                    val shelves = extractSectionShelves(sectionRenderer)
                    for (carousel in shelves) {
                        val basicHeader = carousel.optJSONObject("header")?.optJSONObject("musicCarouselShelfBasicHeaderRenderer")
                            ?: carousel.optJSONObject("header")?.optJSONObject("musicShelfHeaderRenderer")
                            ?: carousel.optJSONObject("header")?.optJSONObject("gridHeaderRenderer")
                        val titleRuns = basicHeader?.optJSONObject("title")?.optJSONArray("runs")
                        val title = if (titleRuns != null && titleRuns.length() > 0) {
                            val sb = StringBuilder()
                            for (r in 0 until titleRuns.length()) {
                                sb.append(titleRuns.optJSONObject(r)?.optString("text", "") ?: "")
                            }
                            sb.toString().trim()
                        } else {
                            basicHeader?.optJSONObject("title")?.optString("simpleText", "")?.trim() ?: "Playlists"
                        }

                        val straplineRuns = basicHeader?.optJSONObject("strapline")?.optJSONArray("runs")
                        val subtitle = if (straplineRuns != null && straplineRuns.length() > 0) {
                            val sb = StringBuilder()
                            for (r in 0 until straplineRuns.length()) {
                                sb.append(straplineRuns.optJSONObject(r)?.optString("text", "") ?: "")
                            }
                            sb.toString().trim()
                        } else {
                            basicHeader?.optJSONObject("strapline")?.optString("simpleText", "")?.trim() ?: ""
                        }

                        val contents = carousel.optJSONArray("contents") ?: carousel.optJSONArray("items")
                        val sectionItems = mutableListOf<SearchResult>()

                        if (contents != null) {
                            for (j in 0 until contents.length()) {
                                val item = contents.optJSONObject(j)
                                if (nextToken.isNullOrBlank()) {
                                    item?.optJSONObject("continuationItemRenderer")
                                        ?.optJSONObject("continuationEndpoint")
                                        ?.optJSONObject("continuationCommand")
                                        ?.optString("token")
                                        ?.takeIf { it.isNotBlank() }
                                        ?.let { nextToken = it }
                                }
                                val twoRow = item?.optJSONObject("musicTwoRowItemRenderer")
                                val responsive = item?.optJSONObject("musicResponsiveListItemRenderer")
                                val multiRow = item?.optJSONObject("musicMultiRowListItemRenderer")

                                val parsed = when {
                                    multiRow != null -> parseMultiRowPodcastItem(multiRow)
                                    twoRow != null -> parseHomeItem(twoRow, true)
                                    responsive != null -> parseHomeItem(responsive, false)
                                    else -> null
                                }
                                if (parsed != null) sectionItems.add(parsed)
                            }
                        }
                        if (nextToken.isNullOrBlank()) {
                            nextToken = carousel.optJSONArray("continuations")?.optJSONObject(0)
                                ?.optJSONObject("nextContinuationData")?.optString("continuation")
                                ?.takeIf { it.isNotBlank() }
                        }
                        if (sectionItems.isNotEmpty()) {
                            sections.add(HomeSection(title, sectionItems, subtitle))
                        }
                    }
                }
            }
            
            HomePage(chips, sections, nextToken)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            com.varun.obsidian.core.utils.ObsidianLog.w("Obsidian", "Operation failed", e)
            HomePage()
        }
    }

    private val moodGenreShelfCache = ConcurrentHashMap<String, HomePage>()

    suspend fun getMoodAndGenres(): List<MoodGenreSection> =
        withGlobalRegionFallback(isEmpty = { it.isEmpty() }) { catalog ->
            getMoodAndGenresInternal(catalog)
        }

    private suspend fun getMoodAndGenresInternal(catalog: CatalogAttempt): List<MoodGenreSection> = withContext(Dispatchers.IO) {
        try {
            val jsonBody = org.json.JSONObject().apply {
                put("context", buildWebRemixContext(catalog))
                put("browseId", "FEmusic_moods_and_genres")
            }

            val requestBody = jsonBody.toString().toRequestBody("application/json".toMediaType())
            val request = okhttp3.Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/browse?prettyPrint=false")
                .post(requestBody)
                .build()

            val jsonObject = catalog.executeJsonObject(request, "getMoodsAndGenres")
                ?: return@withContext emptyList()
            val sectionList = jsonObject.optJSONObject("contents")
                ?.optJSONObject("singleColumnBrowseResultsRenderer")
                ?.optJSONArray("tabs")?.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents") ?: return@withContext emptyList()

            val parsedSections = mutableListOf<MoodGenreSection>()
            for (i in 0 until sectionList.length()) {
                val section = sectionList.optJSONObject(i) ?: continue
                val grid = section.optJSONObject("gridRenderer") ?: continue
                val headerRuns = grid.optJSONObject("header")
                    ?.optJSONObject("gridHeaderRenderer")
                    ?.optJSONObject("title")
                    ?.optJSONArray("runs")

                val titleBuilder = StringBuilder()
                if (headerRuns != null) {
                    for (r in 0 until headerRuns.length()) {
                        titleBuilder.append(headerRuns.optJSONObject(r)?.optString("text", "") ?: "")
                    }
                }
                val sectionTitle = titleBuilder.toString().trim()
                val itemsArray = grid.optJSONArray("items") ?: continue
                val itemsList = mutableListOf<MoodGenre>()

                for (j in 0 until itemsArray.length()) {
                    val item = itemsArray.optJSONObject(j) ?: continue
                    val button = item.optJSONObject("musicNavigationButtonRenderer") ?: continue
                    val endpoint = button.optJSONObject("clickCommand")?.optJSONObject("browseEndpoint")
                        ?: button.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
                        ?: continue
                    val browseId = endpoint.optString("browseId").takeIf { it.isNotBlank() } ?: continue
                    val params = endpoint.optString("params").takeIf { it.isNotBlank() }

                    val textRuns = button.optJSONObject("buttonText")?.optJSONArray("runs")
                    val labelBuilder = StringBuilder()
                    if (textRuns != null) {
                        for (r in 0 until textRuns.length()) {
                            labelBuilder.append(textRuns.optJSONObject(r)?.optString("text", "") ?: "")
                        }
                    }
                    val label = labelBuilder.toString().trim()
                    if (label.isBlank()) continue

                    val stripeColor = button.optJSONObject("solid")?.optString("leftStripeColor")?.toLongOrNull()
                    itemsList.add(
                        MoodGenre(
                            title = label,
                            browseId = browseId,
                            params = params,
                            stripeColor = stripeColor
                        )
                    )
                }

                if (sectionTitle.isNotBlank() && itemsList.isNotEmpty()) {
                    parsedSections.add(MoodGenreSection(sectionTitle, itemsList))
                }
            }

            // Drop shortcut duplicates and 'For you' when parsing mood & genre categories
            parsedSections.filterIndexed { index, section ->
                val later = parsedSections.drop(index + 1)
                    .flatMapTo(HashSet()) { s -> s.items.map { item -> item.browseId to item.params } }
                val shortcuts = section.items.any { (it.browseId to it.params) in later }
                !shortcuts && !section.title.equals("For you", ignoreCase = true)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            com.varun.obsidian.core.utils.ObsidianLog.w("MusicService", "Failed to fetch moodAndGenres", e)
            emptyList()
        }
    }

    suspend fun getMoodGenreShelves(browseId: String, params: String?): HomePage {
        val key = "${userPreferencesManager.region}/${java.util.Locale.getDefault().toLanguageTag()}/" +
            "${System.identityHashCode(userAccountManager.accountState.value)}/$browseId:${params.orEmpty()}"
        moodGenreShelfCache[key]?.let { return it }
        val page = getHome(browseId = browseId, filterParams = params)
        if (page.sections.isNotEmpty()) {
            if (moodGenreShelfCache.size >= 48) moodGenreShelfCache.clear()
            moodGenreShelfCache[key] = page
        }
        return page
    }

    suspend fun getMoodGenreArtwork(browseId: String, params: String?): String? {
        val page = getMoodGenreShelves(browseId, params)
        return page.sections.asSequence()
            .flatMap { it.items.asSequence() }
            .mapNotNull { it.thumbnailUrl.takeIf { url -> url.isNotBlank() } }
            .firstOrNull()
    }

    suspend fun getUserPlaylists(): List<SearchResult> = withContext(Dispatchers.IO) {
        if (!userAccountManager.isLoggedIn) return@withContext emptyList()
        try {
            val results = mutableListOf<SearchResult>()
            val seenIds = mutableSetOf<String>()

            fun collectFromSections(sections: List<HomeSection>) {
                for (section in sections) {
                    for (item in section.items) {
                        val cleanId = item.videoId.removePrefix("VL")
                        val isPlaylist = item.type == "playlist" && !AudioStreamRepository.isValidYouTubeVideoId(item.videoId)
                        if (isPlaylist && cleanId.isNotBlank() && seenIds.add(cleanId)) {
                            results.add(item)
                        }
                    }
                }
            }

            for (browse in listOf(USER_LIBRARY_LANDING_BROWSE_ID, "FEmusic_liked_playlists")) {
                val visited = HashSet<String>()
                var cursor: String? = null
                do {
                    val page = getHome(browse, continuationToken = cursor)
                    collectFromSections(page.sections)
                    cursor = page.continuationToken?.takeIf { it.isNotBlank() }
                    check(cursor == null || visited.add(cursor)) { "Repeated library cursor" }
                } while (cursor != null)
            }

            results
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            com.varun.obsidian.core.utils.ObsidianLog.w("MusicService", "Failed to fetch user playlists", e)
            emptyList()
        }
    }

    suspend fun getUserLikedSongs(): List<SearchResult> = withContext(Dispatchers.IO) {
        if (!userAccountManager.isLoggedIn) return@withContext emptyList()
        try {
            val tracks = mutableListOf<SearchResult>()
            val seenIds = HashSet<String>()

            fun appendSections(sections: List<HomeSection>) {
                for (section in sections) {
                    for (item in section.items) {
                        if (AudioStreamRepository.isValidYouTubeVideoId(item.videoId) && seenIds.add(item.videoId)) {
                            tracks.add(item)
                        }
                    }
                }
            }

            var token: String? = null
            val visited = HashSet<String>()
            do {
                val page = getHome("FEmusic_liked_videos", continuationToken = token)
                if (token != null && page.sections.isEmpty()) return@withContext emptyList()
                appendSections(page.sections)
                token = page.continuationToken?.takeIf { it.isNotBlank() }
                check(token == null || visited.add(token)) { "Repeated likes cursor" }
            } while (token != null)

            // Fallback via VLLM playlist browse if FEmusic_liked_videos returned empty
            if (tracks.isEmpty()) {
                getFolder("VLLM")?.tracks?.forEach { item ->
                    if (AudioStreamRepository.isValidYouTubeVideoId(item.videoId) && seenIds.add(item.videoId)) {
                        tracks.add(item)
                    }
                }
            }
            tracks
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            com.varun.obsidian.core.utils.ObsidianLog.w("MusicService", "Failed to fetch user liked songs", e)
            emptyList()
        }
    }

    private fun parseHomeItem(item: org.json.JSONObject, isTwoRow: Boolean, fallbackArtist: String? = null): SearchResult? {
        if (!item.optBoolean("isPlayable", true) ||
            item.optString("musicItemRendererDisplayPolicy").endsWith("_GREY_OUT")) return null
        val titleRuns = item.optJSONObject("title")?.optJSONArray("runs") ?: 
            (if (!isTwoRow) item.optJSONArray("flexColumns")?.optJSONObject(0)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")?.optJSONArray("runs") else null)
            
        val navBrowseEndpoint = item.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
            ?: titleRuns?.optJSONObject(0)?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
        val browseId = navBrowseEndpoint?.optString("browseId")
        val browsePageType = navBrowseEndpoint
            ?.optJSONObject("browseEndpointContextSupportedConfigs")
            ?.optJSONObject("browseEndpointContextMusicConfig")
            ?.optString("pageType")
            .orEmpty()

        val fallbackVideoId = item.optJSONObject("playlistItemData")?.optString("videoId")
            ?: item.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint")?.optString("videoId")
            ?: titleRuns?.optJSONObject(0)?.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint")?.optString("videoId")
            
        var playlistId = item.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint")?.optString("playlistId")
        if (playlistId.isNullOrBlank()) {
            playlistId = titleRuns?.optJSONObject(0)?.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint")?.optString("playlistId")
        }

        val isCollectionBrowseId = !browseId.isNullOrBlank() && (
            browseId.startsWith("VL") ||
                browseId.startsWith("PL") ||
                browseId.startsWith("MPSP") ||
                browseId.startsWith("MPRE") ||
                browseId.startsWith("OLAK") ||
                browseId.startsWith("UC") ||
                browseId.startsWith("FE") ||
                "ALBUM" in browsePageType ||
                "PLAYLIST" in browsePageType ||
                "PODCAST" in browsePageType ||
                "ARTIST" in browsePageType
            )

        val videoId = if (isCollectionBrowseId) {
            browseId
        } else if (!fallbackVideoId.isNullOrBlank()) {
            fallbackVideoId
        } else if (!playlistId.isNullOrBlank() && (playlistId.startsWith("OLAK5uy_") || playlistId.startsWith("PL") || playlistId.startsWith("VL"))) {
            playlistId
        } else {
            browseId
        }
            
        if (videoId.isNullOrBlank()) return null
        
        val title = titleRuns?.optJSONObject(0)?.optString("text") ?: "Unknown"
        
        val subtitleRuns = item.optJSONObject("subtitle")?.optJSONArray("runs") ?:
            (if (!isTwoRow) item.optJSONArray("flexColumns")?.optJSONObject(1)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")?.optJSONArray("runs") else null)
            
        var uploader = "Unknown"
        var type = when {
            !isCollectionBrowseId && "EPISODE" in browsePageType && AudioStreamRepository.isValidYouTubeVideoId(fallbackVideoId) -> "episode"
            !isCollectionBrowseId && AudioStreamRepository.isValidYouTubeVideoId(fallbackVideoId) -> "song"
            "PODCAST" in browsePageType || videoId.startsWith("MPSP") -> "podcast"
            "ARTIST" in browsePageType || videoId.startsWith("UC") || videoId.startsWith("FEmusic_artist") -> "artist"
            "ALBUM" in browsePageType || videoId.startsWith("MPRE") || videoId.startsWith("OLAK5uy_") -> "album"
            "PLAYLIST" in browsePageType || videoId.startsWith("VL") || videoId.startsWith("PL") -> "playlist"
            else -> "song"
        }
        
        if (subtitleRuns != null && subtitleRuns.length() > 0) {
            val fullSubText = java.lang.StringBuilder()
            for (j in 0 until subtitleRuns.length()) {
                fullSubText.append(subtitleRuns.optJSONObject(j)?.optString("text") ?: "")
            }
            val subText = fullSubText.toString().lowercase()
            if (type == "song") {
                type = when {
                    subText.startsWith("video") -> "video"
                    (subText.startsWith("artist") || subText == "artist") && (videoId.startsWith("UC") || videoId.startsWith("FE")) -> "artist"
                    (subText.startsWith("album") || subText.startsWith("single") || subText.startsWith("ep")) && (videoId.startsWith("MPRE") || videoId.startsWith("OLAK5uy_")) -> "album"
                    subText.startsWith("playlist") && (videoId.startsWith("VL") || videoId.startsWith("PL")) -> "playlist"
                    else -> "song"
                }
            }
            
            // Extract all artists by checking their browseId, or fallback to text parsing
            val parsedArtists = mutableListOf<String>()
            var reachedSeparator = false
            for (j in 0 until subtitleRuns.length()) {
                val runObj = subtitleRuns.optJSONObject(j) ?: continue
                val text = runObj.optString("text", "")
                
                if (text == " • " || text == " · " || text.trim() == "•" || text.trim() == "·" || text.trim() == "\u2022") {
                    if (parsedArtists.isNotEmpty()) {
                        reachedSeparator = true
                    }
                    continue
                }
                
                val navId = runObj.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")
                if (navId != null && (navId.startsWith("UC") || navId.startsWith("FE") || navId.startsWith("FEmusic_artist"))) {
                    parsedArtists.add(text.trim())
                } else if (!reachedSeparator && text.isNotBlank() && text != "&" && text != "," && !isGenericReleaseSubtitleToken(text)) {
                    val cleanText = text.replace(",", "").replace("&", "").trim()
                    if (cleanText.isNotBlank() && !parsedArtists.contains(cleanText)) {
                        parsedArtists.add(cleanText)
                    }
                }
            }
            
            if (parsedArtists.isNotEmpty()) {
                uploader = formatArtistsDisplay(parsedArtists)
            } else {
                var foundArtist = false
                for (j in 0 until subtitleRuns.length()) {
                    val t = subtitleRuns.optJSONObject(j)?.optString("text") ?: ""
                    if (t.isNotBlank() && !t.contains("•") && !t.contains("·") && !isGenericReleaseSubtitleToken(t)) {
                        uploader = t
                        foundArtist = true
                        break
                    }
                }
                if (!foundArtist && subtitleRuns.length() > 0) {
                    uploader = subtitleRuns.optJSONObject(0)?.optString("text") ?: "Unknown"
                }
            }
        }
        
        uploader = normalizeArtistReleaseUploader(uploader, fallbackArtist)

        var extractedAlbumId: String? = null
        var extractedAlbumName: String? = null
        var extractedArtistId: String? = null
        val extractedArtistBrowseIds = LinkedHashMap<String, String>()

        val allRuns = mutableListOf<org.json.JSONObject>()
        if (subtitleRuns != null) {
            for (idx in 0 until subtitleRuns.length()) {
                subtitleRuns.optJSONObject(idx)?.let { allRuns.add(it) }
            }
        }
        val flexCols = item.optJSONArray("flexColumns")
        if (flexCols != null) {
            for (cIdx in 0 until flexCols.length()) {
                val cRuns = flexCols.optJSONObject(cIdx)
                    ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                    ?.optJSONObject("text")
                    ?.optJSONArray("runs") ?: continue
                for (rIdx in 0 until cRuns.length()) {
                    cRuns.optJSONObject(rIdx)?.let { allRuns.add(it) }
                }
            }
        }
        for (runObj in allRuns) {
            val rBrowse = runObj.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
            val rId = rBrowse?.optString("browseId")
            val rType = rBrowse?.optJSONObject("browseEndpointContextSupportedConfigs")
                ?.optJSONObject("browseEndpointContextMusicConfig")?.optString("pageType").orEmpty()
            if (!rId.isNullOrBlank()) {
                if (rId.startsWith("MPRE") || rId.startsWith("OLAK") || "ALBUM" in rType) {
                    if (extractedAlbumId == null) {
                        extractedAlbumId = rId
                        extractedAlbumName = runObj.optString("text").trim()
                    }
                } else if (rId.startsWith("UC") || rId.startsWith("FE") || "ARTIST" in rType) {
                    val rText = runObj.optString("text").trim()
                    if (rText.isNotBlank()) {
                        extractedArtistBrowseIds.putIfAbsent(
                            com.varun.obsidian.features.player.normalizedArtistName(rText),
                            rId
                        )
                    }
                    if (extractedArtistId == null) {
                        extractedArtistId = rId
                    }
                }
            }
        }
        
        var thumbnailUrl = ""
        val thumbnails = item.optJSONObject("thumbnailRenderer")?.optJSONObject("musicThumbnailRenderer")?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            ?: item.optJSONObject("thumbnail")?.optJSONObject("musicThumbnailRenderer")?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            ?: item.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            ?: item.optJSONObject("thumbnail")?.optJSONObject("croppedSquareThumbnailRenderer")?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            
        val isVideoTrack = AudioStreamRepository.isValidYouTubeVideoId(videoId)
        if (thumbnails != null && thumbnails.length() > 0) {
            val rawUrl = thumbnails.optJSONObject(thumbnails.length() - 1)?.optString("url") ?: ""
            thumbnailUrl = if (rawUrl.isNotBlank()) {
                ArtworkUtils.getFastThumbnailUrl(rawUrl) ?: rawUrl
            } else if (isVideoTrack) {
                "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
            } else {
                ""
            }
        } else if (isVideoTrack) {
            thumbnailUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
        }
        
        return SearchResult(
            videoId = videoId,
            title = title,
            uploader = uploader,
            thumbnailUrl = thumbnailUrl,
            views = 0,
            type = type,
            playableId = fallbackVideoId,
            canonicalId = generateCanonicalId(title, uploader),
            language = "en",
            qualityScore = 0,
            durationSeconds = 0,
            recencyScore = 0f,
            trendingScore = 0f,
            subtitle = null,
            albumId = extractedAlbumId,
            albumName = extractedAlbumName,
            artistId = extractedArtistId,
            artistBrowseIds = extractedArtistBrowseIds,
            isrc = item.optString("isrc", "").takeIf { it.isNotBlank() && it != "null" },
            isExplicit = item.explicitRating(),
            recordingLanguage = item.recordingLanguage()
        )
    }

    internal fun parseMultiRowPodcastItem(
        item: org.json.JSONObject,
        fallbackArtist: String? = null,
    ): SearchResult? {
        val titleObj = item.optJSONObject("title")
        val titleRuns = titleObj?.optJSONArray("runs")
        val title = extractTextField(titleObj).ifBlank { "Unknown" }

        val navEndpoint = item.optJSONObject("onTap")
            ?: titleRuns?.optJSONObject(0)?.optJSONObject("navigationEndpoint")
            ?: item.optJSONObject("navigationEndpoint")
        val watchVideoId = navEndpoint?.optJSONObject("watchEndpoint")?.optString("videoId")?.takeIf { it.isNotBlank() }
            ?: item.optJSONObject("overlay")
                ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("musicPlayButtonRenderer")
                ?.optJSONObject("playNavigationEndpoint")
                ?.optJSONObject("watchEndpoint")
                ?.optString("videoId")
                ?.takeIf { it.isNotBlank() }
            ?: item.optJSONObject("playbackProgress")
                ?.optJSONObject("musicPlaybackProgressRenderer")
                ?.optString("videoId")
                ?.takeIf { it.isNotBlank() }

        val browseEndpoint = navEndpoint?.optJSONObject("browseEndpoint")
            ?: titleRuns?.optJSONObject(0)?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
        val browseId = browseEndpoint?.optString("browseId")?.takeIf { it.isNotBlank() }

        val isPodcastShow = !AudioStreamRepository.isValidYouTubeVideoId(watchVideoId) &&
            browseId != null && (browseId.startsWith("MPSP") || browseId.startsWith("VL") || browseId.startsWith("PL"))
        val resolvedId = if (AudioStreamRepository.isValidYouTubeVideoId(watchVideoId)) {
            watchVideoId!!
        } else if (isPodcastShow) {
            browseId!!
        } else {
            return null
        }

        val secondTitle = extractTextField(item.optJSONObject("secondTitle"))
        val subtitleText = extractTextField(item.optJSONObject("subtitle"))
        val uploader = secondTitle.takeIf { it.isNotBlank() }
            ?: subtitleText.split("•", "·").firstOrNull()?.trim()?.takeIf { it.isNotBlank() && !isGenericReleaseSubtitleToken(it) }
            ?: fallbackArtist?.takeIf { it.isNotBlank() }
            ?: "Podcast"

        val thumbs = item.optJSONObject("thumbnail")
            ?.optJSONObject("musicThumbnailRenderer")
            ?.optJSONObject("thumbnail")
            ?.optJSONArray("thumbnails")
            ?: item.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        val rawThumb = thumbs?.takeIf { it.length() > 0 }?.optJSONObject(thumbs.length() - 1)?.optString("url").orEmpty()
        val thumbUrl = when {
            rawThumb.isNotBlank() -> ArtworkUtils.getFastThumbnailUrl(rawThumb) ?: rawThumb
            AudioStreamRepository.isValidYouTubeVideoId(resolvedId) -> "https://i.ytimg.com/vi/$resolvedId/hqdefault.jpg"
            else -> ""
        }

        return SearchResult(
            videoId = resolvedId,
            title = title,
            uploader = uploader,
            thumbnailUrl = thumbUrl,
            views = 0,
            type = if (isPodcastShow) "podcast" else "episode",
            playableId = watchVideoId,
            canonicalId = generateCanonicalId(title, uploader),
            language = "en",
            qualityScore = 0,
            durationSeconds = 0,
            recencyScore = 0f,
            trendingScore = 0f,
            subtitle = subtitleText.takeIf { it.isNotBlank() },
            albumId = browseId?.takeIf { it.startsWith("MPSP") },
        )
    }

    open suspend fun getRadioTracks(videoId: String, continuationToken: String? = null, isVideoMode: Boolean = false): SearchResponse =
        withGlobalRegionFallback(isEmpty = { it.results.isEmpty() }) { catalog ->
            getRadioTracksInternal(videoId, continuationToken, isVideoMode, catalog)
        }

    private suspend fun getRadioTracksInternal(
        videoId: String,
        continuationToken: String?,
        isVideoMode: Boolean,
        catalog: CatalogAttempt,
    ): SearchResponse = withContext(Dispatchers.IO) {
        try {
            val jsonBody = org.json.JSONObject().apply {
                put("context", buildWebRemixContext(catalog))
                if (continuationToken != null) {
                    put("continuation", continuationToken)
                } else {
                    put("videoId", videoId)
                    put("playlistId", "RDAMVM$videoId")
                    if (!isVideoMode) {
                        put("isAudioOnly", true)
                    }
                }
            }

            val requestBody = jsonBody.toString().toRequestBody("application/json".toMediaType())
            val request = okhttp3.Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/next?prettyPrint=false")
                .post(requestBody)
                .build()

            val jsonObject = catalog.executeJsonObject(request, "getRadio")
                ?: return@withContext SearchResponse(emptyList(), null, null)
            val results = mutableListOf<SearchResult>()
            val renderers = mutableListOf<org.json.JSONObject>()
            collectPlaylistPanelVideoRenderers(jsonObject, renderers)
            val nextToken = findNextContinuationToken(jsonObject)

            for (item in renderers) {
                val id = item.optString("videoId")
                if (id.isNullOrBlank()) continue

                val title = item.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text") ?: "Unknown"
                
                var artist = "Unknown"
                var artistId: String? = null
                var albumId: String? = null
                var albumName: String? = null
                val parsedRadioArtists = mutableListOf<String>()
                val radioArtistBrowseIds = LinkedHashMap<String, String>()

                val longByline = item.optJSONObject("longBylineText")?.optJSONArray("runs")
                    ?: item.optJSONObject("shortBylineText")?.optJSONArray("runs")
                if (longByline != null) {
                    var reachedMetaDot = false
                    for (bIdx in 0 until longByline.length()) {
                        val bRun = longByline.optJSONObject(bIdx) ?: continue
                        val text = bRun.optString("text", "")
                        if (text.trim() == "•" || text.trim() == "·" || text.trim() == "\u2022") {
                            if (parsedRadioArtists.isNotEmpty()) reachedMetaDot = true
                            continue
                        }
                        val bEndpoint = bRun.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
                        val bId = bEndpoint?.optString("browseId")
                        val bType = bEndpoint?.optJSONObject("browseEndpointContextSupportedConfigs")
                            ?.optJSONObject("browseEndpointContextMusicConfig")?.optString("pageType").orEmpty()
                        if (!bId.isNullOrBlank()) {
                            if (bId.startsWith("MPRE") || bId.startsWith("OLAK") || "ALBUM" in bType) {
                                if (albumId == null) {
                                    albumId = bId
                                    albumName = text.trim()
                                }
                            } else if (bId.startsWith("UC") || bId.startsWith("FE") || "ARTIST" in bType) {
                                val cleanName = text.trim()
                                if (cleanName.isNotBlank()) {
                                    radioArtistBrowseIds.putIfAbsent(
                                        com.varun.obsidian.features.player.normalizedArtistName(cleanName),
                                        bId
                                    )
                                    if (!parsedRadioArtists.contains(cleanName)) {
                                        parsedRadioArtists.add(cleanName)
                                    }
                                }
                                if (artistId == null) {
                                    artistId = bId
                                }
                            }
                        } else if (!reachedMetaDot && text.isNotBlank() && text.trim() != "&" && text.trim() != "," &&
                            !text.contains("view", ignoreCase = true) && !text.contains("like", ignoreCase = true)
                        ) {
                            val cleanText = text.replace(",", "").replace("&", "").trim()
                            if (cleanText.isNotBlank() && !parsedRadioArtists.contains(cleanText)) {
                                parsedRadioArtists.add(cleanText)
                            }
                        }
                    }
                    if (parsedRadioArtists.isNotEmpty()) {
                        artist = formatArtistsDisplay(parsedRadioArtists)
                    } else if (artist == "Unknown" && longByline.length() > 0) {
                        artist = longByline.optJSONObject(0)?.optString("text") ?: "Unknown"
                    }
                }

                var thumbnailUrl = ""
                val thumbnails = item.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                if (thumbnails != null && thumbnails.length() > 0) {
                    thumbnailUrl = thumbnails.optJSONObject(thumbnails.length() - 1)?.optString("url") ?: ""
                }

                val musicVideoType = item.optJSONObject("navigationEndpoint")
                    ?.optJSONObject("watchEndpoint")
                    ?.optJSONObject("watchEndpointMusicSupportedConfigs")
                    ?.optJSONObject("watchEndpointMusicConfig")
                    ?.optString("musicVideoType") ?: ""

                val isItemVideo = when {
                    musicVideoType == "MUSIC_VIDEO_TYPE_OMV" ||
                    musicVideoType == "MUSIC_VIDEO_TYPE_UGC" ||
                    musicVideoType == "MUSIC_VIDEO_TYPE_OFFICIAL_SOURCE_MUSIC_VIDEO" -> true
                    musicVideoType == "MUSIC_VIDEO_TYPE_ATV" -> false
                    isVideoMode -> true
                    else -> false
                }

                results.add(SearchResult(
                    videoId = id,
                    title = title,
                    uploader = artist,
                    thumbnailUrl = thumbnailUrl,
                    durationSeconds = 0,
                    type = if (isItemVideo) "video" else "song",
                    canonicalId = generateCanonicalId(title, artist),
                    language = "en",
                    views = 0,
                    qualityScore = 1, // assume radio tracks are decent
                    trendingScore = 0f,
                    recencyScore = 0f,
                    subtitle = null,
                    albumId = albumId,
                    albumName = albumName,
                    artistId = artistId,
                    artistBrowseIds = radioArtistBrowseIds,
                    isrc = item.optString("isrc", "").takeIf { it.isNotBlank() && it != "null" },
                    isExplicit = item.explicitRating(),
                    recordingLanguage = item.recordingLanguage()
                ))
            }
            SearchResponse(results, nextToken, null)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            com.varun.obsidian.core.utils.ObsidianLog.w("Obsidian", "Operation failed", e)
            SearchResponse(emptyList(), null, null)
        }
    }

    private val trackLinksCache = java.util.concurrent.ConcurrentHashMap<String, TrackLinks>()

    suspend fun getTrackLinks(videoId: String): TrackLinks? =
        withGlobalRegionFallback(isEmpty = { it == null }) { catalog ->
            getTrackLinksInternal(videoId, catalog)
        }

    private suspend fun getTrackLinksInternal(videoId: String, catalog: CatalogAttempt): TrackLinks? = withContext(Dispatchers.IO) {
        if (!AudioStreamRepository.isValidYouTubeVideoId(videoId)) return@withContext null
        trackLinksCache[videoId]?.let { return@withContext it }
        try {
            val jsonBody = org.json.JSONObject().apply {
                put("context", buildWebRemixContext(catalog))
                put("videoId", videoId)
                put("playlistId", "RDAMVM$videoId")
                put("isAudioOnly", true)
            }

            val requestBody = jsonBody.toString().toRequestBody("application/json".toMediaType())
            val request = okhttp3.Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/next?prettyPrint=false")
                .post(requestBody)
                .build()

            val jsonObject = catalog.executeJsonObject(request, "getTrackLinks")
                ?: return@withContext null
            val renderers = mutableListOf<org.json.JSONObject>()
            collectPlaylistPanelVideoRenderers(jsonObject, renderers)
            val currentRenderer = renderers.firstOrNull { it.optString("videoId") == videoId } ?: renderers.firstOrNull()
                ?: return@withContext null

            val title = currentRenderer.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text") ?: ""
            var artist = "Unknown"
            var artistId: String? = null
            var albumId: String? = null
            var albumName: String? = null
            val artistBrowseIds = LinkedHashMap<String, String>()
            val parsedLinkArtists = mutableListOf<String>()

            val longByline = currentRenderer.optJSONObject("longBylineText")?.optJSONArray("runs")
                ?: currentRenderer.optJSONObject("shortBylineText")?.optJSONArray("runs")
            if (longByline != null) {
                var reachedMetaDot = false
                for (idx in 0 until longByline.length()) {
                    val run = longByline.optJSONObject(idx) ?: continue
                    val text = run.optString("text", "")
                    if (text.trim() == "•" || text.trim() == "·" || text.trim() == "\u2022") {
                        if (parsedLinkArtists.isNotEmpty()) reachedMetaDot = true
                        continue
                    }
                    val browseEndpoint = run.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
                    val bId = browseEndpoint?.optString("browseId")
                    val pageType = browseEndpoint?.optJSONObject("browseEndpointContextSupportedConfigs")
                        ?.optJSONObject("browseEndpointContextMusicConfig")?.optString("pageType").orEmpty()

                    if (!bId.isNullOrBlank()) {
                        if (bId.startsWith("MPRE") || bId.startsWith("OLAK") || "ALBUM" in pageType) {
                            if (albumId == null) {
                                albumId = bId
                                albumName = text.trim()
                            }
                        } else if (bId.startsWith("UC") || bId.startsWith("FE") || "ARTIST" in pageType) {
                            val cleanName = text.trim()
                            if (cleanName.isNotBlank()) {
                                artistBrowseIds.putIfAbsent(
                                    com.varun.obsidian.features.player.normalizedArtistName(cleanName),
                                    bId
                                )
                                if (!parsedLinkArtists.contains(cleanName)) {
                                    parsedLinkArtists.add(cleanName)
                                }
                            }
                            if (artistId == null) {
                                artistId = bId
                            }
                        }
                    } else if (!reachedMetaDot && text.isNotBlank() && text.trim() != "&" && text.trim() != "," &&
                        !text.contains("view", ignoreCase = true) && !text.contains("like", ignoreCase = true)
                    ) {
                        val cleanText = text.replace(",", "").replace("&", "").trim()
                        if (cleanText.isNotBlank() && !parsedLinkArtists.contains(cleanText)) {
                            parsedLinkArtists.add(cleanText)
                        }
                    }
                }
                if (parsedLinkArtists.isNotEmpty()) {
                    artist = formatArtistsDisplay(parsedLinkArtists)
                }
            }
            val links = TrackLinks(
                videoId = videoId,
                title = title,
                artist = artist,
                artistId = artistId,
                albumId = albumId,
                albumName = albumName,
                artistBrowseIds = artistBrowseIds
            )
            trackLinksCache[videoId] = links
            links
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            com.varun.obsidian.core.utils.ObsidianLog.w("Obsidian", "getTrackLinks failed for $videoId", e)
            null
        }
    }

    private fun collectPlaylistPanelVideoRenderers(node: Any?, out: MutableList<org.json.JSONObject>) {
        when (node) {
            is org.json.JSONObject -> {
                val renderer = node.optJSONObject("playlistPanelVideoRenderer")
                if (renderer != null) {
                    out.add(renderer)
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    collectPlaylistPanelVideoRenderers(node.opt(keys.next()), out)
                }
            }
            is org.json.JSONArray -> {
                for (i in 0 until node.length()) {
                    collectPlaylistPanelVideoRenderers(node.opt(i), out)
                }
            }
        }
    }

    private fun findNextContinuationToken(node: Any?): String? {
        when (node) {
            is org.json.JSONObject -> {
                val radioToken = node.optJSONObject("nextRadioContinuationData")?.optString("continuation")
                if (!radioToken.isNullOrBlank()) return radioToken
                val token = node.optJSONObject("nextContinuationData")?.optString("continuation")
                if (!token.isNullOrBlank()) return token
                val reloadToken = node.optJSONObject("reloadContinuationData")?.optString("continuation")
                if (!reloadToken.isNullOrBlank()) return reloadToken
                val keys = node.keys()
                while (keys.hasNext()) {
                    val found = findNextContinuationToken(node.opt(keys.next()))
                    if (found != null) return found
                }
            }
            is org.json.JSONArray -> {
                for (i in 0 until node.length()) {
                    val found = findNextContinuationToken(node.opt(i))
                    if (found != null) return found
                }
            }
        }
        return null
    }

data class SearchSuggestionsData(
    val queries: List<String> = emptyList(),
    val entities: List<SearchResult> = emptyList()
)

    @Volatile
    private var searchSuggestionsCooldownUntilMs: Long = 0L

    private val suggestFallbackClient by lazy {
        publicClient.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    private data class CachedSuggestions(
        val data: SearchSuggestionsData,
        val cachedAtMs: Long,
        val ttlMs: Long = 60_000L,
    )
    private val suggestionsCache = object : LinkedHashMap<String, CachedSuggestions>(33, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedSuggestions>?): Boolean = size > 32
    }

    suspend fun getSearchSuggestions(query: String): SearchSuggestionsData {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return SearchSuggestionsData()
        val local = localCatalog()
        val isSignedIn = userAccountManager.hasValidSessionCookie()
        val authFlag = if (isSignedIn) "1" else "0"
        val cacheKey = "${local.region}/${local.language}/$authFlag/${trimmed.lowercase(java.util.Locale.ROOT)}"
        val now = System.currentTimeMillis()
        synchronized(suggestionsCache) {
            val cached = suggestionsCache[cacheKey]
            if (cached != null && now - cached.cachedAtMs < cached.ttlMs) {
                return cached.data
            }
        }
        var fetched = if (now < searchSuggestionsCooldownUntilMs) {
            SearchSuggestionsData()
        } else {
            withGlobalRegionFallback(
                isEmpty = { it.queries.isEmpty() && it.entities.isEmpty() },
                fallbackOnHttp400Only = true,
            ) { catalog ->
                if (System.currentTimeMillis() < searchSuggestionsCooldownUntilMs) {
                    SearchSuggestionsData()
                } else {
                    getSearchSuggestionsInternal(trimmed, catalog, forceAnonymous = false)
                }
            }
        }
        // Signed-in cookies or stale account visitorData can make get_search_suggestions return empty/400/403.
        if (fetched.queries.isEmpty() && fetched.entities.isEmpty() && isSignedIn &&
            System.currentTimeMillis() >= searchSuggestionsCooldownUntilMs
        ) {
            fetched = getSearchSuggestionsInternal(trimmed, CatalogAttempt(local.region, local.language), forceAnonymous = true)
            if (fetched.queries.isEmpty() && fetched.entities.isEmpty() &&
                shouldFallbackToGlobalRegion(local.region, isEmptyResult = true, currentLanguage = local.language)
            ) {
                fetched = getSearchSuggestionsInternal(trimmed, CatalogAttempt("US", "en"), forceAnonymous = true)
            }
        }
        val usedFallback = fetched.queries.isEmpty()
        if (usedFallback) {
            val fallbackQueries = fetchGoogleSearchSuggestions(trimmed, local)
            if (fallbackQueries.isNotEmpty()) {
                fetched = fetched.copy(queries = fallbackQueries)
            }
        }
        if (fetched.queries.isNotEmpty() || fetched.entities.isNotEmpty()) {
            synchronized(suggestionsCache) {
                suggestionsCache[cacheKey] = CachedSuggestions(
                    data = fetched,
                    cachedAtMs = System.currentTimeMillis(),
                    ttlMs = if (usedFallback) 15_000L else 60_000L,
                )
            }
        }
        return fetched
    }

    private suspend fun getSearchSuggestionsInternal(
        query: String,
        catalog: CatalogAttempt,
        forceAnonymous: Boolean = false,
    ): SearchSuggestionsData = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext SearchSuggestionsData()
        try {
            val jsonBody = org.json.JSONObject().apply {
                put("context", buildWebRemixContext(catalog))
                put("input", query)
            }

            @Suppress("DEPRECATION")
            val requestBuilder = okhttp3.Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/music/get_search_suggestions?prettyPrint=false")
                .post(jsonBody.toString().toRequestBody("application/json".toMediaType()))
            if (forceAnonymous) {
                requestBuilder.header(HEADER_ANONYMOUS, "1")
            }

            val jsonResponse = catalog.executeJsonObject(
                requestBuilder.build(),
                "getSearchSuggestions",
                recordCatalog400 = false,
            ) ?: return@withContext SearchSuggestionsData()

            searchSuggestionsCooldownUntilMs = 0L
            val parsed = parseSearchSuggestionsJson(jsonResponse)
            com.varun.obsidian.core.utils.ObsidianLog.d(
                "MusicService",
                "getSearchSuggestions: anon=$forceAnonymous region=${catalog.region} q=${parsed.queries.size} e=${parsed.entities.size}"
            )
            parsed
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (e is java.io.IOException && !e.message.equals("Canceled", ignoreCase = true)) {
                searchSuggestionsCooldownUntilMs = System.currentTimeMillis() + 2_500L
            }
            com.varun.obsidian.core.utils.ObsidianLog.w("MusicService", "Failed to getSearchSuggestions: ${e.javaClass.simpleName}: ${e.message}")
            SearchSuggestionsData()
        }
    }

    private suspend fun fetchGoogleSearchSuggestions(query: String, catalog: CatalogAttempt): List<String> = withContext(Dispatchers.IO) {
        try {
            val encoded = java.net.URLEncoder.encode(query, "UTF-8")
            val url = "https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&hl=${catalog.language}&gl=${catalog.region}&q=$encoded"
            val request = okhttp3.Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .build()
            val body = suspendCancellableCoroutine<String?> { continuation ->
                val call = suggestFallbackClient.newCall(request)
                continuation.invokeOnCancellation { call.cancel() }
                call.enqueue(object : okhttp3.Callback {
                    override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                        continuation.resumeWith(Result.failure(e))
                    }

                    override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                        continuation.resumeWith(runCatching {
                            response.use { if (it.isSuccessful) it.body?.string() else null }
                        })
                    }
                })
            }
            val parsed = parseGoogleSuggestJson(body)
            com.varun.obsidian.core.utils.ObsidianLog.d(
                "MusicService",
                "getSearchSuggestions fallback: region=${catalog.region} q=${parsed.size}"
            )
            parsed
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            com.varun.obsidian.core.utils.ObsidianLog.w("MusicService", "Failed fallback search suggestions: ${e.javaClass.simpleName}: ${e.message}")
            emptyList()
        }
    }
    suspend fun getMotionArtistPoster(artistName: String): String? = withContext(Dispatchers.IO) {
        try {
            fun normKey(raw: String): String =
                java.text.Normalizer.normalize(raw.lowercase(java.util.Locale.ROOT), java.text.Normalizer.Form.NFD)
                    .filter { it.isLetterOrDigit() }

            val candidates = com.varun.obsidian.core.artwork.MotionArtistArtRepository.artistSearchCandidates(artistName)
            var catalogArtistUrl: String? = null
            for (candidate in candidates) {
                val candKey = normKey(candidate)
                if (candKey.isEmpty()) continue
                val term = java.net.URLEncoder.encode(candidate, "UTF-8")
                val searchUrl = "https://itunes.apple.com/search?term=${term}&entity=musicArtist&limit=5"

                val request = okhttp3.Request.Builder()
                    .url(searchUrl)
                    .build()

                val body = publicClient.newCall(request).execute().use {
                    if (it.isSuccessful) it.body?.string() else null
                } ?: continue
                val results = org.json.JSONObject(body).optJSONArray("results") ?: continue
                var partialUrl: String? = null
                for (i in 0 until results.length()) {
                    val obj = results.optJSONObject(i) ?: continue
                    val rKey = normKey(obj.optString("artistName"))
                    val pageUrl = obj.optString("artistLinkUrl").substringBefore('?').takeIf { it.isNotBlank() }
                        ?: obj.optLong("artistId").takeIf { it > 0 }?.let { "https://music.apple.com/us/artist/$it" }
                        ?: continue
                    if (rKey == candKey) {
                        catalogArtistUrl = pageUrl
                        break
                    }
                    if (partialUrl == null && (rKey.contains(candKey) || candKey.contains(rKey))) {
                        partialUrl = pageUrl
                    }
                }
                if (catalogArtistUrl == null) catalogArtistUrl = partialUrl
                if (catalogArtistUrl != null) break
            }

            if (catalogArtistUrl != null) {
                val catalogRequest = okhttp3.Request.Builder()
                    .url(catalogArtistUrl)
                    .header("User-Agent", "Mozilla/5.0")
                    .build()
                    
                val catalogBody = publicClient.newCall(catalogRequest).execute().use {
                    if (it.isSuccessful) it.body?.string() else null
                } ?: return@withContext null
                
                val imgMatch = Regex("\"url\"\\s*:\\s*\"(https://is\\d+-ssl\\.mzstatic\\.com/image/thumb/AMCArtistImages[^\"]+)\"").find(catalogBody)
                if (imgMatch != null) {
                    val rawUrl = imgMatch.groupValues[1]
                    if (rawUrl.contains(".png/")) {
                        return@withContext rawUrl.split(".png/")[0] + ".png/1200x1600cc.jpg"
                    } else if (rawUrl.contains(".jpg/")) {
                        return@withContext rawUrl.split(".jpg/")[0] + ".jpg/1200x1600cc.jpg"
                    }
                    return@withContext rawUrl.replace("{w}", "1200").replace("{h}", "1600").replace("{c}", "cc").replace("{f}", "jpg")
                }
                
                val ogMatch = Regex("<meta property=\"og:image\" content=\"([^\"]+)\"").find(catalogBody)
                if (ogMatch != null) {
                    val rawOgUrl = ogMatch.groupValues[1]
                    if (rawOgUrl.contains(".png/")) {
                        return@withContext rawOgUrl.split(".png/")[0] + ".png/1200x1600cc.jpg"
                    } else if (rawOgUrl.contains(".jpg/")) {
                        return@withContext rawOgUrl.split(".jpg/")[0] + ".jpg/1200x1600cc.jpg"
                    }
                    return@withContext rawOgUrl
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            com.varun.obsidian.core.utils.ObsidianLog.w("Obsidian", "Operation failed", e)
        }
        return@withContext null
    }

    private fun findFirstObjectWithKey(node: Any?, key: String): org.json.JSONObject? {
        when (node) {
            is org.json.JSONObject -> {
                if (node.has(key)) return node.optJSONObject(key)
                val keys = node.keys()
                while (keys.hasNext()) {
                    val res = findFirstObjectWithKey(node.opt(keys.next()), key)
                    if (res != null) return res
                }
            }
            is org.json.JSONArray -> {
                for (i in 0 until node.length()) {
                    val res = findFirstObjectWithKey(node.opt(i), key)
                    if (res != null) return res
                }
            }
        }
        return null
    }

    suspend fun fetchDiscographyGrid(
        browseId: String,
        params: String?,
        fallbackArtist: String,
        hlOverride: String? = null,
    ): List<SearchResult> =
        withGlobalRegionFallback(isEmpty = { it.isEmpty() }) { catalog ->
            fetchDiscographyGridInternal(browseId, params, fallbackArtist, catalog, hlOverride)
        }

    private suspend fun fetchDiscographyGridInternal(
        browseId: String,
        params: String?,
        fallbackArtist: String,
        catalog: CatalogAttempt,
        hlOverride: String? = null,
    ): List<SearchResult> = withContext(Dispatchers.IO) {
        try {
            val jsonBody = org.json.JSONObject().apply {
                put("context", buildWebRemixContext(catalog, hlOverride = hlOverride))
                put("browseId", browseId)
                if (!params.isNullOrBlank()) {
                    put("params", params)
                }
            }
            val requestBody = jsonBody.toString().toRequestBody("application/json".toMediaType())
            val request = okhttp3.Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/browse?prettyPrint=false")
                .post(requestBody)
                .build()
            val json = catalog.executeJsonObject(request, "browseShelf")
                ?: return@withContext emptyList()
            val items = mutableListOf<SearchResult>()

            fun collectRenderers(node: Any?) {
                when (node) {
                    is org.json.JSONObject -> {
                        val twoRow = node.optJSONObject("musicTwoRowItemRenderer")
                        if (twoRow != null) {
                            val parsed = parseHomeItem(twoRow, isTwoRow = true, fallbackArtist = fallbackArtist.ifBlank { null })
                            if (parsed != null) {
                                items.add(parsed.copy(uploader = normalizeArtistReleaseUploader(parsed.uploader, fallbackArtist)))
                            }
                            return
                        }
                        val responsive = node.optJSONObject("musicResponsiveListItemRenderer")
                        if (responsive != null) {
                            val parsed = parseHomeItem(responsive, isTwoRow = false, fallbackArtist = fallbackArtist.ifBlank { null })
                            if (parsed != null) {
                                items.add(parsed.copy(uploader = normalizeArtistReleaseUploader(parsed.uploader, fallbackArtist)))
                            }
                            return
                        }
                        val keys = node.keys()
                        while (keys.hasNext()) {
                            collectRenderers(node.opt(keys.next()))
                        }
                    }
                    is org.json.JSONArray -> {
                        for (idx in 0 until node.length()) {
                            collectRenderers(node.opt(idx))
                        }
                    }
                }
            }

            collectRenderers(json)

            var currentJson: org.json.JSONObject = json
            val seenTokens = HashSet<String>()
            var page = 0
            val maxPages = 8
            while (page < maxPages) {
                val nextToken = findNextContinuationToken(currentJson)?.takeIf { it.isNotBlank() } ?: break
                if (!seenTokens.add(nextToken)) break
                page++
                val contBody = org.json.JSONObject().apply {
                    put("context", buildWebRemixContext(catalog, hlOverride = hlOverride))
                    put("continuation", nextToken)
                }.toString().toRequestBody("application/json".toMediaType())
                val contReq = okhttp3.Request.Builder()
                    .url("https://music.youtube.com/youtubei/v1/browse?prettyPrint=false")
                    .post(contBody)
                    .build()
                val contJson = catalog.executeJsonObject(contReq, "browseShelfContinuation") ?: break
                collectRenderers(contJson)
                currentJson = contJson
            }

            items.distinctBy { it.videoId }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emptyList()
        }
    }

    suspend fun getFolder(
        browseId: String,
        onBatchLoaded: ((batch: List<SearchResult>, partialDetails: FolderDetails) -> Unit)? = null
    ): FolderDetails? = withGlobalRegionFallback(
        isEmpty = { details ->
            details == null || (
                details.tracks.isEmpty() &&
                    details.albums.isEmpty() &&
                    details.singles.isEmpty() &&
                    details.featuredOn.isEmpty() &&
                    details.similarArtists.isEmpty() &&
                    details.latestRelease == null
                )
        }
    ) { catalog ->
        var details = getFolderInternal(browseId, onBatchLoaded, catalog)
        val status = catalog.lastHttpStatus
        val retryable = details == null && (status == null || status == 200 || status >= 500)
        if (retryable) {
            delay(400)
            details = getFolderInternal(browseId, onBatchLoaded, catalog)
        }
        details
    }

    private suspend fun getFolderInternal(
        browseId: String,
        onBatchLoaded: ((batch: List<SearchResult>, partialDetails: FolderDetails) -> Unit)?,
        catalog: CatalogAttempt,
        hlOverride: String? = null,
    ): FolderDetails? = withContext(Dispatchers.IO) {
        try {
            val actualBrowseId = if (browseId.startsWith("OLAK") || browseId.startsWith("PL")) {
                "VL$browseId"
            } else {
                browseId
            }
            val effectiveHl = hlOverride?.takeIf { it.isNotBlank() } ?: catalog.language
            val jsonBody = org.json.JSONObject().apply {
                put("context", buildWebRemixContext(catalog, hlOverride = effectiveHl))
                put("browseId", actualBrowseId)
            }
            
            val requestBody = jsonBody.toString().toRequestBody("application/json".toMediaType())
            
            val request = okhttp3.Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/browse?prettyPrint=false")
                .post(requestBody)
                .build()
                
            val jsonObject = catalog.executeJsonObject(
                request,
                "getBrowseDetails",
                allowAnonymousRetry = !isAuthRequiredBrowseId(actualBrowseId) && !actualBrowseId.startsWith("FEmusic_liked"),
            ) ?: return@withContext null
            
            var title = "Unknown"
            var subtitle = "Unknown"
            var thumbnailUrl = ""
            val tracks = mutableListOf<SearchResult>()
            var latestRelease: SearchResult? = null
            val albums = mutableListOf<SearchResult>()
            val singles = mutableListOf<SearchResult>()
            val featuredOn = mutableListOf<SearchResult>()
            val similarArtists = mutableListOf<SearchResult>()
            
            val rawHeader = jsonObject.optJSONObject("header")
            val responsiveHeader = jsonObject.optJSONObject("contents")
                ?.optJSONObject("twoColumnBrowseResultsRenderer")
                ?.optJSONArray("tabs")?.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents")?.optJSONObject(0)
                ?.optJSONObject("musicResponsiveHeaderRenderer")
                
            val header = rawHeader?.optJSONObject("musicDetailHeaderRenderer") 
                ?: rawHeader?.optJSONObject("musicVisualHeaderRenderer")
                ?: rawHeader?.optJSONObject("musicImmersiveHeaderRenderer")
                ?: rawHeader?.optJSONObject("musicHeaderRenderer")
                ?: rawHeader?.optJSONObject("musicEditablePlaylistDetailHeaderRenderer")?.optJSONObject("header")?.optJSONObject("musicDetailHeaderRenderer")
                ?: responsiveHeader
                
            val immersiveHeader = rawHeader?.optJSONObject("musicImmersiveHeaderRenderer") ?: header
            val subBtn2 = immersiveHeader?.optJSONObject("subscriptionButton2")?.optJSONObject("subscribeButtonRenderer")
            val subBtn1 = immersiveHeader?.optJSONObject("subscriptionButton")?.optJSONObject("subscribeButtonRenderer")
            val subscriberCountText = subBtn2?.optJSONObject("subscriberCountWithSubscribeText")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                ?: subBtn1?.optJSONObject("longSubscriberCountText")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                ?: subBtn1?.optJSONObject("shortSubscriberCountText")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
            val monthlyListenerCount = immersiveHeader?.optJSONObject("monthlyListenerCount")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")

            var descriptionText: String? = null
            var viewsText: String? = null
            val descShelf = findFirstObjectWithKey(jsonObject, "musicDescriptionShelfRenderer")
            val descRuns = descShelf?.optJSONObject("description")?.optJSONArray("runs")
                ?: header?.optJSONObject("description")?.optJSONArray("runs")
            if (descRuns != null && descRuns.length() > 0) {
                val sb = StringBuilder()
                for (dIdx in 0 until descRuns.length()) {
                    sb.append(descRuns.optJSONObject(dIdx)?.optString("text") ?: "")
                }
                descriptionText = sb.toString().trim().takeIf { it.isNotBlank() }
            }
            val subheaderRuns = descShelf?.optJSONObject("subheader")?.optJSONArray("runs")
            if (subheaderRuns != null && subheaderRuns.length() > 0) {
                val sb = StringBuilder()
                for (sIdx in 0 until subheaderRuns.length()) {
                    sb.append(subheaderRuns.optJSONObject(sIdx)?.optString("text") ?: "")
                }
                viewsText = sb.toString().trim().takeIf { it.isNotBlank() }
            }

            val isArtistPage = (rawHeader?.optJSONObject("musicImmersiveHeaderRenderer") != null) ||
                browseId.startsWith("UC") || browseId.startsWith("FEmusic_artist")

            var trueArtist: String? = null
                
            if (header != null) {
                title = header.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text") ?: "Unknown"
                
                // Extract full subtitle by joining all runs
                val subtitleRuns = header.optJSONObject("subtitle")?.optJSONArray("runs")
                if (subtitleRuns != null) {
                    val sb = StringBuilder()
                    for (i in 0 until subtitleRuns.length()) {
                        val text = subtitleRuns.optJSONObject(i)?.optString("text") ?: ""
                        sb.append(text)
                        // Try to find the artist in the subtitle runs (usually the first text that isn't Album/Single/EP and isn't punctuation)
                        val textLower = text.lowercase().trim()
                        if (textLower != "album" && textLower != "single" && textLower != "ep" && textLower != "playlist" && textLower != "•" && textLower.isNotBlank() && trueArtist == null) {
                            // If it's a number, it might be the year, but usually artist comes first
                            if (!textLower.matches(Regex("\\d+"))) {
                                trueArtist = text.trim()
                            }
                        }
                    }
                    subtitle = sb.toString()
                }
                
                // straplineTextOne is the most reliable source for artist on new YouTube Music album pages
                val straplineArtist = header.optJSONObject("straplineTextOne")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                if (!straplineArtist.isNullOrBlank()) {
                    trueArtist = straplineArtist
                }
                
                val thumbnails = header.optJSONObject("thumbnail")?.optJSONObject("croppedSquareThumbnailRenderer")?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                    ?: header.optJSONObject("thumbnail")?.optJSONObject("musicThumbnailRenderer")?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                    ?: header.optJSONArray("thumbnail")?.optJSONObject(0)?.optJSONArray("thumbnails")
                if (thumbnails != null && thumbnails.length() > 0) {
                    val rawUrl = thumbnails.optJSONObject(thumbnails.length() - 1)?.optString("url") ?: ""
                    // ARTIST HERO CONTRACT: the folder/artist header image is rendered full-bleed
                    // on the Artist Page (device-height hero). Store the ORIGINAL highest-res
                    // URL here — do NOT downgrade to the 360px fast tier, or the hero renders a
                    // stretched 360px bitmap. Size tiers are chosen at render time
                    // (ArtworkUtils.tierUrl), not at extraction time.
                    thumbnailUrl = ArtworkUtils.stripFastTier(rawUrl)
                }
            }
            
            if (title == "Unknown") {
                // Fallback for title and thumbnail from microformat
                val microformat = jsonObject.optJSONObject("microformat")?.optJSONObject("microformatDataRenderer")
                if (microformat != null) {
                    title = microformat.optString("title", "Unknown")
                    val thumbs = microformat.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                    if (thumbs != null && thumbs.length() > 0 && thumbnailUrl.isEmpty()) {
                        val rawUrl = thumbs.optJSONObject(thumbs.length() - 1)?.optString("url") ?: ""
                        // Same hero contract: keep the original resolution for folder headers.
                        thumbnailUrl = ArtworkUtils.stripFastTier(rawUrl)
                    }
                }
            }
            
            // Album browse page parsing
            // When browsing an official album release (MPREb_...), YouTube Music provides rich editorial
            // metadata (Wikipedia blurb, year, cover art, artist credits) in the album page, while the
            // complete, authoritative tracklist is hosted in its backing playlist (VL<playlistId>).
            if (browseId.startsWith("MPRE")) {
                val backingPlaylistId = findBackingPlaylistId(jsonObject.optJSONObject("header"))
                    ?: findBackingPlaylistId(jsonObject.optJSONObject("contents")?.optJSONObject("twoColumnBrowseResultsRenderer")?.optJSONArray("tabs"))
                if (backingPlaylistId != null && backingPlaylistId.startsWith("OLAK")) {
                    val backingDetails = getFolder("VL$backingPlaylistId")
                    if (backingDetails != null && backingDetails.tracks.isNotEmpty()) {
                        val albumTracks = backingDetails.tracks.map {
                            it.copy(
                                thumbnailUrl = if (it.thumbnailUrl.isNotBlank()) it.thumbnailUrl else thumbnailUrl,
                                uploader = if (it.uploader.isNotBlank() && it.uploader != "Unknown") it.uploader else (trueArtist ?: title)
                            )
                        }
                        val finalThumbnail = thumbnailUrl.takeIf { it.isNotBlank() }
                            ?: backingDetails.thumbnailUrl.takeIf { it.isNotBlank() }
                            ?: albumTracks.firstOrNull { it.thumbnailUrl.isNotBlank() }?.thumbnailUrl.orEmpty()
                        return@withContext FolderDetails(
                            title = if (title != "Unknown") title else backingDetails.title,
                            subtitle = if (subtitle != "Unknown") subtitle else backingDetails.subtitle,
                            thumbnailUrl = finalThumbnail,
                            tracks = albumTracks,
                            latestRelease = null,
                            albums = emptyList(),
                            singles = emptyList(),
                            featuredOn = emptyList(),
                            similarArtists = emptyList(),
                            description = descriptionText,
                            subscriberCountText = null,
                            monthlyListenerCount = null,
                            viewsText = viewsText
                        )
                    }
                }
            }
            
            // Look for track contents
            var sectionListRenderer = jsonObject.optJSONObject("contents")
                ?.optJSONObject("singleColumnBrowseResultsRenderer")
                ?.optJSONArray("tabs")?.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                
            if (sectionListRenderer == null) {
                sectionListRenderer = jsonObject.optJSONObject("contents")
                    ?.optJSONObject("twoColumnBrowseResultsRenderer")
                    ?.optJSONObject("secondaryContents")
                    ?.optJSONObject("sectionListRenderer")
            }
            
            if (sectionListRenderer == null) {
                sectionListRenderer = jsonObject.optJSONObject("contents")
                    ?.optJSONObject("twoColumnBrowseResultsRenderer")
                    ?.optJSONArray("tabs")?.optJSONObject(0)
                    ?.optJSONObject("tabRenderer")
                    ?.optJSONObject("content")
                    ?.optJSONObject("sectionListRenderer")
            }
                
            val sections = sectionListRenderer?.optJSONArray("contents")
            
            var moreSongsBrowseId: String? = null
            var albumsMoreBrowseId: String? = null
            var albumsMoreParams: String? = null
            var singlesMoreBrowseId: String? = null
            var singlesMoreParams: String? = null

            if (sections != null) {
                for (i in 0 until sections.length()) {
                    val section = sections.optJSONObject(i)
                    val shelves = extractSectionShelves(section)
                    for (shelf in shelves) {
                        if (!isArtistPage && (section.has("musicCarouselShelfRenderer") || section.has("gridRenderer"))) continue
                        // Accurately extract shelf title, pageType, and params
                        var shelfTitle = ""
                        var browsePageType = ""
                        var browseParams = ""

                        val headerObj = shelf.optJSONObject("header")
                        val basicHeader = headerObj?.optJSONObject("musicCarouselShelfBasicHeaderRenderer")
                        val musicHeader = headerObj?.optJSONObject("musicHeaderRenderer")
                        val gridHeader = headerObj?.optJSONObject("gridHeaderRenderer")
                        val titleObj = basicHeader?.optJSONObject("title")
                            ?: musicHeader?.optJSONObject("title")
                            ?: gridHeader?.optJSONObject("title")
                            ?: shelf.optJSONObject("title")

                        if (titleObj != null) {
                            val runs = titleObj.optJSONArray("runs")
                            if (runs != null && runs.length() > 0) {
                                val sb = StringBuilder()
                                for (k in 0 until runs.length()) {
                                    sb.append(runs.optJSONObject(k)?.optString("text") ?: "")
                                }
                                shelfTitle = sb.toString().trim().lowercase()

                                val browseEp = runs.optJSONObject(0)?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
                                browsePageType = browseEp?.optJSONObject("browseEndpointContextSupportedConfigs")
                                    ?.optJSONObject("browseEndpointContextMusicConfig")
                                    ?.optString("pageType") ?: ""
                                browseParams = browseEp?.optString("params") ?: ""
                            }
                        }

                        // Also check accessibility label if runs was empty
                        if (shelfTitle.isEmpty()) {
                            shelfTitle = basicHeader?.optJSONObject("accessibilityData")
                                ?.optJSONObject("accessibilityData")?.optString("label", "")?.trim()?.lowercase() ?: ""
                        }

                        // Extract moreEndpoint across header variations
                        val moreBtn = basicHeader?.optJSONObject("moreContentButton")?.optJSONObject("buttonRenderer")
                            ?: basicHeader?.optJSONObject("moreContentButton")?.optJSONObject("musicMoreContentButtonRenderer")
                        val moreEp = moreBtn?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
                            ?: titleObj?.optJSONArray("runs")?.optJSONObject(0)?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
                            ?: shelf.optJSONObject("bottomEndpoint")?.optJSONObject("browseEndpoint")

                        val shelfMoreBrowseId = moreEp?.optString("browseId")?.takeIf { it.isNotBlank() }
                        val shelfMoreParams = moreEp?.optString("params")?.takeIf { it.isNotBlank() }
                        val moreBrowsePageType = moreEp
                            ?.optJSONObject("browseEndpointContextSupportedConfigs")
                            ?.optJSONObject("browseEndpointContextMusicConfig")
                            ?.optString("pageType")
                            ?: ""
                        val moreBrowseParams = shelfMoreParams ?: ""

                        if (moreSongsBrowseId == null && isArtistPage) {
                            val songsMoreEp = shelf.optJSONObject("bottomEndpoint")?.optJSONObject("browseEndpoint")
                                ?: titleObj?.optJSONArray("runs")?.optJSONObject(0)?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
                            val candSongs = songsMoreEp?.optString("browseId")?.takeIf { it.isNotBlank() && (it.startsWith("VL") || it.startsWith("PL")) }
                            if (candSongs != null) {
                                moreSongsBrowseId = candSongs
                            }
                        }

                        val shelfKind = classifyArtistShelf(
                            shelfTitle = shelfTitle,
                            browsePageType = browsePageType,
                            browseParams = browseParams,
                            moreBrowsePageType = moreBrowsePageType,
                            moreBrowseParams = moreBrowseParams,
                        )
                        val isSinglesShelf = shelfKind == ArtistShelfKind.SINGLES
                        val isAlbumsShelf = shelfKind == ArtistShelfKind.ALBUMS
                        val isLatestReleaseShelf = shelfKind == ArtistShelfKind.LATEST_RELEASE
                        val isFeaturedShelf = shelfKind == ArtistShelfKind.FEATURED_ON
                        val isSimilarShelf = shelfKind == ArtistShelfKind.SIMILAR_ARTISTS

                        if (isAlbumsShelf && shelfMoreBrowseId != null && albumsMoreBrowseId == null) {
                            albumsMoreBrowseId = shelfMoreBrowseId
                            albumsMoreParams = shelfMoreParams
                        }
                        if (isSinglesShelf && shelfMoreBrowseId != null && singlesMoreBrowseId == null) {
                            singlesMoreBrowseId = shelfMoreBrowseId
                            singlesMoreParams = shelfMoreParams
                        }

                        // Filter out non-music shelves like playlists by user or about
                        if (shelfTitle.contains("about") || 
                            shelfTitle.contains("playlists by") || 
                            shelfTitle.contains("more from")) {
                            continue
                        }

                        // For album/playlist responses: only take the main tracklist shelf, ignoring suggestions or carousels
                        if (!isArtistPage) {
                            if (section?.optJSONObject("musicCarouselShelfRenderer") != null) continue
                            if (shelfTitle.contains("suggestion") || 
                                shelfTitle.contains("similar") || 
                                shelfTitle.contains("related") || 
                                shelfTitle.contains("other version") || 
                                shelfTitle.contains("you might like") || 
                                shelfTitle.contains("fans might")) {
                                continue
                            }
                            if (tracks.isNotEmpty()) {
                                break
                            }
                        }
                            
                        val contents = shelf.optJSONArray("contents") ?: shelf.optJSONArray("items")
                        if (contents != null) {
                            for (j in 0 until contents.length()) {
                                val item = contents.optJSONObject(j)
                                val responsive = item.optJSONObject("musicResponsiveListItemRenderer")
                                val twoRow = item.optJSONObject("musicTwoRowItemRenderer")
                                val multiRow = item.optJSONObject("musicMultiRowListItemRenderer")
                                val artistName = title.takeIf { it != "Unknown" } ?: trueArtist ?: ""
                                val parsed = when {
                                    multiRow != null -> parseMultiRowPodcastItem(multiRow, fallbackArtist = artistName.ifBlank { null })
                                    responsive != null -> parseHomeItem(responsive, false, fallbackArtist = artistName.ifBlank { null })
                                    twoRow != null -> parseHomeItem(twoRow, true, fallbackArtist = artistName.ifBlank { null })
                                    else -> null
                                }

                                if (parsed != null) {
                                    if (isLatestReleaseShelf) {
                                        if (latestRelease == null) latestRelease = parsed
                                    } else if (isSinglesShelf) {
                                        val uploader = normalizeArtistReleaseUploader(parsed.uploader, artistName)
                                        singles.add(parsed.copy(uploader = uploader))
                                    } else if (isAlbumsShelf) {
                                        val uploader = normalizeArtistReleaseUploader(parsed.uploader, artistName)
                                        albums.add(parsed.copy(uploader = if (artistName.isNotBlank()) artistName else uploader))
                                    } else if (isFeaturedShelf) {
                                        featuredOn.add(parsed)
                                    } else if (isSimilarShelf) {
                                        similarArtists.add(parsed)
                                    } else if (isArtistPage && parsed.type == "artist" && (parsed.videoId.startsWith("UC") || parsed.videoId.startsWith("FE"))) {
                                        similarArtists.add(parsed)
                                    } else if ((parsed.type == "song" || parsed.type == "video" || parsed.type == "episode") && AudioStreamRepository.isValidYouTubeVideoId(parsed.videoId)) {
                                        val trackThumb = if (parsed.thumbnailUrl.isNotBlank()) parsed.thumbnailUrl else thumbnailUrl
                                        val trackArtist = if (parsed.uploader.isNotBlank() && parsed.uploader != "Unknown") parsed.uploader else (artistName.ifBlank { "Unknown" })
                                        tracks.add(parsed.copy(thumbnailUrl = trackThumb, uploader = trackArtist))
                                    }
                                }
                            }
                        }

                        // For album/playlist responses, follow continuation tokens to fetch all songs
                        if (!isArtistPage) {
                            var nextContinuationToken = PlaylistPage.fromShelf(shelf)?.next

                            val currentPartial = {
                                FolderDetails(
                                    title = title,
                                    subtitle = subtitle,
                                    thumbnailUrl = thumbnailUrl,
                                    tracks = tracks.toList(),
                                    description = descriptionText,
                                    viewsText = viewsText
                                )
                            }

                            // Deliver the initial batch immediately to the caller
                            if (tracks.isNotEmpty()) {
                                onBatchLoaded?.invoke(tracks.toList(), currentPartial())
                            }

                            val cursors = HashSet<String>()
                            while (!nextContinuationToken.isNullOrBlank()) {
                                if (!cursors.add(nextContinuationToken)) return@withContext null
                                try {
                                    val contJsonBody = org.json.JSONObject().apply {
                                        put("context", buildWebRemixContext(catalog, effectiveHl))
                                        put("continuation", nextContinuationToken)
                                    }

                                    val contRequestBody = contJsonBody.toString().toRequestBody("application/json".toMediaType())
                                    val contRequest = okhttp3.Request.Builder()
                                        .url("https://music.youtube.com/youtubei/v1/browse?prettyPrint=false")
                                        .post(contRequestBody)
                                        .build()

                                    val contJson = catalog.executeJsonObject(
                                        contRequest,
                                        "getBrowseDetailsContinuation",
                                        allowAnonymousRetry = !isAuthRequiredBrowseId(actualBrowseId) && !actualBrowseId.startsWith("FEmusic_liked"),
                                    ) ?: return@withContext null
                                    val page = PlaylistPage.continuation(contJson) ?: return@withContext null
                                    val pageItems = page.items
                                    val pageTracks = mutableListOf<SearchResult>()
                                    for (pIdx in 0 until pageItems.length()) {
                                        val pItem = pageItems.optJSONObject(pIdx) ?: return@withContext null
                                        val responsive = pItem.optJSONObject("musicResponsiveListItemRenderer")
                                        val twoRow = pItem.optJSONObject("musicTwoRowItemRenderer")
                                        val renderer = responsive ?: twoRow
                                        if (renderer != null) {
                                            val artistName = title.takeIf { it != "Unknown" } ?: trueArtist ?: ""
                                            val parsed = parseHomeItem(renderer, twoRow != null, fallbackArtist = artistName.ifBlank { null })
                                            if (parsed != null && (parsed.type == "song" || parsed.type == "video") && AudioStreamRepository.isValidYouTubeVideoId(parsed.videoId)) {
                                                val trackThumb = if (parsed.thumbnailUrl.isNotBlank()) parsed.thumbnailUrl else thumbnailUrl
                                                val trackArtist = if (parsed.uploader.isNotBlank() && parsed.uploader != "Unknown") parsed.uploader else (artistName.ifBlank { "Unknown" })
                                                pageTracks.add(parsed.copy(thumbnailUrl = trackThumb, uploader = trackArtist))
                                            }
                                        }
                                    }

                                    nextContinuationToken = page.next
                                    if (pageTracks.isNotEmpty()) {
                                        tracks.addAll(pageTracks)
                                        onBatchLoaded?.invoke(pageTracks, currentPartial())
                                    }
                                } catch (e: Exception) {
                                    if (e is CancellationException) throw e
                                    ObsidianLog.w("Obsidian", "Incomplete playlist at page ${cursors.size}", e)
                                    return@withContext null
                                }
                            }

                            if (tracks.isNotEmpty()) {
                                break
                            }
                        }
                    }
                }
            }

            // If this is an artist page, fetch the official Top Songs playlist and full discography grids in parallel
            if (isArtistPage) {
                try {
                    val artistDisplayName = title.takeIf { it != "Unknown" } ?: trueArtist ?: ""
                    coroutineScope {
                        val topSongsDeferred = if (!moreSongsBrowseId.isNullOrBlank()) {
                            async {
                                runCatching {
                                    getFolder(moreSongsBrowseId)?.tracks?.take(25)
                                }.getOrNull()
                            }
                        } else null

                        val albumsDeferred = if (!albumsMoreBrowseId.isNullOrBlank()) {
                            async {
                                runCatching {
                                    fetchDiscographyGrid(albumsMoreBrowseId, albumsMoreParams, artistDisplayName, hlOverride = effectiveHl)
                                }.getOrNull()
                            }
                        } else null

                        val singlesDeferred = if (!singlesMoreBrowseId.isNullOrBlank()) {
                            async {
                                runCatching {
                                    fetchDiscographyGrid(singlesMoreBrowseId, singlesMoreParams, artistDisplayName, hlOverride = effectiveHl)
                                }.getOrNull()
                            }
                        } else null

                        val fullTopSongs = topSongsDeferred?.await()
                        val fullAlbums = albumsDeferred?.await()
                        val fullSingles = singlesDeferred?.await()

                        if (!fullTopSongs.isNullOrEmpty()) {
                            tracks.clear()
                            tracks.addAll(fullTopSongs)
                        }
                        if (!fullAlbums.isNullOrEmpty()) {
                            albums.clear()
                            albums.addAll(fullAlbums)
                        }
                        if (!fullSingles.isNullOrEmpty()) {
                            singles.clear()
                            singles.addAll(fullSingles)
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    com.varun.obsidian.core.utils.ObsidianLog.w("Obsidian", "Failed fetching full artist discography", e)
                }
            }
            
            // If a non-English locale returned an artist's tracks/related artists without any
            // discography shelves, retry once with hl="en" so translated headers/subtitles resolve.
            if (isArtistPage &&
                !effectiveHl.equals("en", ignoreCase = true) &&
                albums.isEmpty() &&
                singles.isEmpty() &&
                featuredOn.isEmpty() &&
                (tracks.isNotEmpty() || similarArtists.isNotEmpty() || moreSongsBrowseId != null)
            ) {
                val enDetails = getFolderInternal(browseId, onBatchLoaded = null, catalog = catalog, hlOverride = "en")
                if (enDetails != null && (enDetails.albums.isNotEmpty() || enDetails.singles.isNotEmpty() || enDetails.featuredOn.isNotEmpty())) {
                    return@withContext enDetails
                }
            }

            if (title == "Unknown" && tracks.isEmpty() && albums.isEmpty() && singles.isEmpty()) {
                ObsidianLog.w("Obsidian", "getBrowseDetails returned no usable folder data")
                return@withContext null
            }
            
            // Final cleanup: if any tracks are still Unknown but we have a valid folder trueArtist, apply it
            val cleanedTracks = tracks.map { 
                if (it.uploader == "Unknown" && !trueArtist.isNullOrBlank()) it.copy(uploader = trueArtist!!) else it 
            }
            
            FolderDetails(
                title = title,
                subtitle = subtitle,
                thumbnailUrl = thumbnailUrl,
                tracks = cleanedTracks,
                latestRelease = latestRelease,
                albums = albums,
                singles = singles,
                featuredOn = featuredOn,
                similarArtists = similarArtists,
                description = descriptionText,
                subscriberCountText = subscriberCountText,
                monthlyListenerCount = monthlyListenerCount,
                viewsText = viewsText
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            com.varun.obsidian.core.utils.ObsidianLog.w("Obsidian", "Operation failed", e)
            null
        }
    }

    private fun findBackingPlaylistId(node: Any?): String? {
        when (node) {
            is org.json.JSONObject -> {
                val playBtn = node.optJSONObject("musicPlayButtonRenderer")
                val ep = playBtn?.optJSONObject("playNavigationEndpoint")
                val watchEp = ep?.optJSONObject("watchEndpoint") ?: ep?.optJSONObject("watchPlaylistEndpoint")
                val plId = watchEp?.optString("playlistId")
                if (!plId.isNullOrBlank() && (plId.startsWith("OLAK") || plId.startsWith("PL") || plId.startsWith("VL"))) {
                    return plId.removePrefix("VL")
                }
                val canonical = node.optJSONObject("microformat")?.optJSONObject("microformatDataRenderer")?.optString("urlCanonical")
                if (!canonical.isNullOrBlank() && canonical.contains("list=")) {
                    val listId = canonical.substringAfter("list=").substringBefore('&')
                    if (listId.isNotBlank()) return listId.removePrefix("VL")
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val res = findBackingPlaylistId(node.opt(keys.next()))
                    if (res != null) return res
                }
            }
            is org.json.JSONArray -> {
                for (i in 0 until node.length()) {
                    val res = findBackingPlaylistId(node.opt(i))
                    if (res != null) return res
                }
            }
        }
        return null
    }

    suspend fun getFirstTrackOfRelease(browseId: String): SearchResult? = withContext(Dispatchers.IO) {
        try {
            val folder = getFolder(browseId)
            folder?.tracks?.firstOrNull()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
    }

    suspend fun getArtistLatestSong(artistName: String, candidateRelease: SearchResult?): SearchResult? = withContext(Dispatchers.IO) {
        try {
            // 1. If candidate is already a playable song with a videoId (not an album/playlist container)
            if (candidateRelease != null && candidateRelease.type == "song" && 
                !candidateRelease.videoId.startsWith("MPRE") && 
                !candidateRelease.videoId.startsWith("OLAK") && 
                !candidateRelease.videoId.startsWith("UC") && 
                !candidateRelease.videoId.startsWith("VL") &&
                candidateRelease.videoId.isNotBlank()
            ) {
                return@withContext candidateRelease
            }

            // 2. If candidate is an album / single container (MPRE... or OLAK...), fetch its first track
            if (candidateRelease != null && (candidateRelease.videoId.startsWith("MPRE") || candidateRelease.videoId.startsWith("OLAK"))) {
                val track = getFirstTrackOfRelease(candidateRelease.videoId)
                if (track != null) {
                    return@withContext track.copy(
                        uploader = if (track.uploader == "Unknown" && artistName.isNotBlank()) artistName else track.uploader,
                        thumbnailUrl = if (track.thumbnailUrl.isBlank() || track.thumbnailUrl.contains("hqdefault")) candidateRelease.thumbnailUrl else track.thumbnailUrl
                    )
                }
            }

            // 3. Query YouTube Music for the artist's latest released song directly
            if (artistName.isNotBlank()) {
                val query = "$artistName latest song"
                val response = try {
                    searchYouTubeMusic(query, null, SearchFilter.SONGS.params)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    searchYouTubeMusic(query)
                }
                val match = response.results.firstOrNull { song ->
                    song.type == "song" && (
                        song.uploader.contains(artistName, ignoreCase = true) ||
                        (song.uploader.isNotBlank() && artistName.contains(song.uploader, ignoreCase = true)) ||
                        song.title.contains(artistName, ignoreCase = true)
                    )
                }
                if (match != null) return@withContext match
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            com.varun.obsidian.core.utils.ObsidianLog.w("Obsidian", "Operation failed", e)
        }
        candidateRelease
    }

    suspend fun getArtistSongs(artistName: String): List<SearchResult> = withContext(Dispatchers.IO) {
        try {
            val hitsQuery = "$artistName hit songs"
            val songsQuery = "$artistName songs"
            
            val hitsResponse = try {
                searchYouTubeMusic(hitsQuery, null, SearchFilter.SONGS.params)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                searchYouTubeMusic(hitsQuery)
            }
            
            val songsResponse = try {
                searchYouTubeMusic(songsQuery, null, SearchFilter.SONGS.params)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                searchYouTubeMusic(songsQuery)
            }
            
            val allSongs = mutableListOf<SearchResult>()
            allSongs.addAll(hitsResponse.results.filter { (it.type == "song" || it.type == "video") && AudioStreamRepository.isValidYouTubeVideoId(it.videoId) })
            allSongs.addAll(songsResponse.results.filter { (it.type == "song" || it.type == "video") && AudioStreamRepository.isValidYouTubeVideoId(it.videoId) })
            
            // Remove duplicates by videoId
            allSongs.distinctBy { it.videoId }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            com.varun.obsidian.core.utils.ObsidianLog.w("Obsidian", "Operation failed", e)
            emptyList()
        }
    }

}



