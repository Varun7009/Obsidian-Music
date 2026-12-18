package com.varun.obsidian.core.data.repository

import android.content.Context
import com.varun.obsidian.core.data.local.PlaylistDao
import com.varun.obsidian.core.data.local.PlaylistEntity
import com.varun.obsidian.core.data.local.PlaylistTrackEntity
import com.varun.obsidian.core.domain.DataResult
import com.varun.obsidian.core.music.ImportReconciliation
import com.varun.obsidian.core.music.PlaylistPage
import com.varun.obsidian.core.utils.ArtworkUtils
import com.varun.obsidian.core.utils.ObsidianLog
import com.varun.obsidian.core.data.local.UserAccountManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Imports YouTube Music playlists into the local library.
 *
 * Error contract: throws only [ImportException] (typed, user-presentable). One
 * malformed track entry never destroys an import — partially valid playlists import
 * with every track that could be parsed, and the outcome reports what was skipped.
 */
@Singleton
class YouTubePlaylistRepository @Inject constructor(
    private val playlistDao: PlaylistDao,
    @ApplicationContext private val context: Context,
    private val userAccountManager: UserAccountManager,
    private val musicService: Provider<com.varun.obsidian.core.music.MusicService>
) {
    /** Typed import failure. [userMessage] is safe to display verbatim. */
    class ImportException(val userMessage: String, cause: Throwable? = null) : Exception(userMessage, cause)

    private val client = com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .addInterceptor { chain ->
            val original = chain.request()
            val isWebYouTube = original.url.host.equals("www.youtube.com", ignoreCase = true)
            val origin = if (isWebYouTube) "https://www.youtube.com" else "https://music.youtube.com"
            val clientNameId = if (isWebYouTube) "1" else "67"
            val clientVersion = if (isWebYouTube) {
                com.varun.obsidian.core.music.MusicService.WEB_CLIENT_VERSION
            } else {
                com.varun.obsidian.core.music.MusicService.WEB_REMIX_CLIENT_VERSION
            }
            val builder = original.newBuilder()
                .header("Accept", "application/json")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                .header("X-Origin", origin)
                .header("Origin", origin)
                .header("Referer", "$origin/")
                .header("X-YouTube-Client-Name", clientNameId)
                .header("X-YouTube-Client-Version", clientVersion)
            val cookie = userAccountManager.getActiveCookie()
            val authHeader = if (!cookie.isNullOrBlank()) userAccountManager.getAuthHeader(origin) else null
            builder.header("Cookie", com.varun.obsidian.core.music.MusicService.resolveEffectiveCookie(if (authHeader != null) cookie else null))
            if (authHeader != null) {
                builder.header("Authorization", authHeader)
                userAccountManager.getAuthUser()?.takeIf { it.isNotBlank() }?.let {
                    builder.header("X-Goog-AuthUser", it)
                }
                userAccountManager.getPageId()?.takeIf { it.isNotBlank() }?.let {
                    builder.header("X-Goog-PageId", it)
                }
            }
            // Visitor data also applies to anonymous sync so it matches extraction.
            userAccountManager.getVisitorData()?.takeIf { it.isNotBlank() }?.let {
                builder.header("X-Goog-Visitor-Id", it)
            }
            chain.proceed(builder.build())
        }
        .build()

    internal data class TrackParseStats(
        var rawRows: Int = 0,
        var duplicates: Int = 0,
        var unavailable: Int = 0,
        var unresolved: Int = 0,
    )

    sealed class YouTubeImportTarget {
        data class Playlist(val playlistId: String) : YouTubeImportTarget()
        data class Track(val videoId: String) : YouTubeImportTarget()
    }

    companion object {
        internal fun removalKey(account: String, id: String) = "$account:yt:${id.removePrefix("VL")}"

        private const val TAG = "YouTubePlaylistRepository"
        private val SYSTEM_NON_MUSIC_PLAYLIST_IDS = setOf("SE", "SS", "SP", "SR", "WL")
        private val SYSTEM_NON_MUSIC_PLAYLIST_TITLES = setOf(
            "episodes for later",
            "sounds from shorts",
            "watch later"
        )
        private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")

        /**
         * Parses any YouTube or YouTube Music URL / bare ID into either a [YouTubeImportTarget.Playlist]
         * or a [YouTubeImportTarget.Track].
         *
         * Transient auto-mix params (`list=RD...` excluding `RDCLAK5uy_`, `LL`, `WL`) on a
         * watch URL are treated as single-track shares rather than saved playlists.
         * User Liked Music (`list=LM` / `VLLM`) is treated as a playlist target.
         */
        fun parseYouTubeImportTarget(rawInput: String?): YouTubeImportTarget? {
            val trimmed = rawInput?.trim()?.takeIf { it.isNotBlank() } ?: return null

            if (trimmed.equals("LM", ignoreCase = true) || trimmed.equals("VLLM", ignoreCase = true)) {
                return YouTubeImportTarget.Playlist("LM")
            }

            // Direct playlist ID formats (PL..., VLPL..., OLAK5uy_..., RDCLAK5uy_...)
            if (trimmed.startsWith("PL") || trimmed.startsWith("VL") ||
                trimmed.startsWith("OLAK5uy_") || trimmed.startsWith("RDCLAK5uy_")
            ) {
                val clean = if (trimmed.startsWith("VL")) trimmed.substring(2) else trimmed
                if (clean.length in 3..128 && clean.matches(Regex("[A-Za-z0-9_-]+"))) {
                    return YouTubeImportTarget.Playlist(clean)
                }
            }

            // Direct 11-char video ID
            if (VIDEO_ID_REGEX.matches(trimmed)) {
                return YouTubeImportTarget.Track(trimmed)
            }

            val normalizedInput = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                trimmed
            } else {
                "https://$trimmed"
            }
            val uri = runCatching { java.net.URI(normalizedInput) }.getOrNull()
            val host = uri?.host?.lowercase(Locale.ROOT).orEmpty()
            val isYouTubeHost = host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be"
            if (!isYouTubeHost) return null
            val path = uri?.path.orEmpty()

            fun queryParam(name: String): String? {
                val match = Regex("""(?:^|&)$name=([A-Za-z0-9_-]+)(?:&|$)""").find(uri?.rawQuery.orEmpty())
                return match?.groupValues?.getOrNull(1)
            }

            val rawList = queryParam("list")
            val cleanList = rawList?.let { if (it.startsWith("VL")) it.substring(2) else it }
            val queryVideoId = queryParam("v")?.takeIf { VIDEO_ID_REGEX.matches(it) }

            val pathPlaylist = Regex("""^/playlist/([A-Za-z0-9_-]+)/?$""").find(path)?.groupValues?.getOrNull(1)
                ?.let { if (it.startsWith("VL")) it.substring(2) else it }
            if (path.startsWith("/playlist") || pathPlaylist != null) {
                val id = cleanList ?: pathPlaylist
                if (!id.isNullOrBlank()) return YouTubeImportTarget.Playlist(id)
            }

            val pathVideoId = when {
                host.endsWith("youtu.be") -> path.trim('/').substringBefore('/').takeIf { VIDEO_ID_REGEX.matches(it) }
                path.startsWith("/shorts/") || path.startsWith("/live/") || path.startsWith("/embed/") ->
                    path.trim('/').split('/').getOrNull(1)?.takeIf { VIDEO_ID_REGEX.matches(it) }
                else -> null
            }
            val resolvedVideoId = queryVideoId ?: pathVideoId

            val isTransientMix = cleanList != null && (
                (cleanList.startsWith("RD") && !cleanList.startsWith("RDCLAK5uy_")) ||
                    cleanList.equals("LL", ignoreCase = true) ||
                    cleanList.equals("WL", ignoreCase = true)
                )

            if (cleanList != null && !isTransientMix && (isYouTubeHost || trimmed.contains("list="))) {
                return YouTubeImportTarget.Playlist(cleanList)
            }

            if (resolvedVideoId != null && (isYouTubeHost || pathVideoId != null)) {
                return YouTubeImportTarget.Track(resolvedVideoId)
            }

            if (cleanList != null && !isTransientMix) {
                return YouTubeImportTarget.Playlist(cleanList)
            }
            return null
        }

        internal const val LIKED_SYNC_COOLDOWN_MS = 2 * 60_000L
        internal const val PLAYLIST_SYNC_COOLDOWN_MS = 3 * 60_000L

        internal fun shouldSkipSyncedWindow(
            lastSyncedAtMs: Long?,
            nowMs: Long,
            cooldownMs: Long,
            force: Boolean,
        ): Boolean = !force && lastSyncedAtMs != null && (nowMs - lastSyncedAtMs) in 0 until cooldownMs

        fun extractPlaylistId(rawInput: String?): String? =
            (parseYouTubeImportTarget(rawInput) as? YouTubeImportTarget.Playlist)?.playlistId

        internal fun isSystemNonMusicPlaylist(cleanId: String, title: String? = null): Boolean {
            val normalizedId = cleanId.trim().removePrefix("VL").uppercase(Locale.ROOT)
            if (normalizedId in SYSTEM_NON_MUSIC_PLAYLIST_IDS) return true
            val normalizedTitle = title?.trim()?.lowercase(Locale.ROOT)
            return normalizedTitle != null && normalizedTitle in SYSTEM_NON_MUSIC_PLAYLIST_TITLES
        }

        internal fun reconcileImportRows(
            rawRows: Int,
            withinResponseDuplicates: Int,
            parseUnavailable: Int,
            nonMusicCount: Int,
            unresolvedCount: Int,
            truncated: Boolean,
            insertRowIds: List<Long>
        ): ImportReconciliation {
            val newlyInsertedCount = insertRowIds.count { it != -1L }
            val dbExistingCount = insertRowIds.count { it == -1L }
            return ImportReconciliation(
                source = rawRows,
                processed = rawRows,
                imported = newlyInsertedCount,
                alreadyExisting = withinResponseDuplicates + dbExistingCount,
                unavailable = parseUnavailable,
                nonMusic = nonMusicCount,
                unresolved = unresolvedCount,
                failed = 0,
                truncated = truncated
            )
        }

        internal fun allRowsTemporarilyBlocked(rawRows: Int, unavailable: Int, parsedCount: Int): Boolean =
            rawRows > 0 && parsedCount == 0 && unavailable >= rawRows

        internal fun isRetryableSyncError(error: Throwable): Boolean {
            val causes = generateSequence(error) { it.cause }.take(6)
            if (causes.any { it is java.io.IOException }) return true
            val msg = error.message.orEmpty().lowercase(Locale.ROOT)
            if (msg.contains("removed from this library") ||
                msg.contains("private or deleted") ||
                msg.contains("sign in") ||
                msg.contains("please use a youtube") ||
                msg.contains("not valid")
            ) {
                return false
            }
            return msg.contains("busy") ||
                msg.contains("rate limit") ||
                msg.contains("interrupted") ||
                msg.contains("timed out") ||
                msg.contains("connection")
        }

        internal fun parseTrackItemsInto(
            items: JSONArray,
            outList: MutableList<ScrapedTrack>,
            seenVideoIds: MutableSet<String>,
            stats: TrackParseStats,
        ) {
            for (i in 0 until items.length()) {
                val rawItem = items.optJSONObject(i)
                if (rawItem == null) { stats.rawRows++; stats.unresolved++; continue }
                val item = rawItem.optJSONObject("richItemRenderer")?.optJSONObject("content") ?: rawItem
                if (item.has("continuationItemRenderer")) continue
                stats.rawRows++
                try {
                    val renderer = item.optJSONObject("musicResponsiveListItemRenderer")
                        ?: item.optJSONObject("playlistVideoRenderer")
                        ?: item.optJSONObject("compactVideoRenderer")
                        ?: item.optJSONObject("videoRenderer")
                    if (renderer == null) {
                        stats.unresolved++
                        continue
                    }

                    if (renderer.has("isPlayable") && !renderer.optBoolean("isPlayable", true)) {
                        stats.unavailable++
                        continue
                    }
                    if (renderer.optString("musicItemRendererDisplayPolicy")
                            .equals("MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT", ignoreCase = true)
                    ) {
                        stats.unavailable++
                        continue
                    }

                    val videoId = renderer.optJSONObject("playlistItemData")?.optString("videoId")?.takeIf { it.isNotBlank() }
                        ?: renderer.optString("videoId").takeIf { it.isNotBlank() }
                        ?: renderer.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint")?.optString("videoId")
                    if (videoId.isNullOrBlank()) {
                        stats.unavailable++
                        continue
                    }
                    if (!AudioStreamRepository.isValidYouTubeVideoId(videoId)) {
                        stats.unresolved++
                        continue
                    }
                    // Distinct playlist rows can point to the same video. Only a repeated source
                    // row token is evidence of transport replay.
                    val rowKey = renderer.optJSONObject("playlistItemData")?.optString("playlistSetVideoId")
                        ?: renderer.optString("setVideoId")
                    if (!rowKey.isNullOrBlank() && !seenVideoIds.add(rowKey)) {
                        stats.duplicates++
                        continue
                    }

                    var title = "Unknown"
                    var artist = "Unknown Artist"
                    val flexCols = renderer.optJSONArray("flexColumns")
                    if (flexCols != null) {
                        val titleRuns = flexCols.optJSONObject(0)
                            ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                            ?.optJSONObject("text")
                            ?.optJSONArray("runs")
                        title = titleRuns?.optJSONObject(0)?.optString("text").orEmpty().trim()
                        if (title.isBlank()) { stats.unresolved++; continue }

                        if (flexCols.length() > 1) {
                            val artistRuns = flexCols.optJSONObject(1)
                                ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                                ?.optJSONObject("text")
                                ?.optJSONArray("runs")

                            if (artistRuns != null) {
                                val artistsList = mutableListOf<String>()
                                for (j in 0 until artistRuns.length()) {
                                    val text = artistRuns.optJSONObject(j)?.optString("text", "") ?: ""
                                    val trimmed = text.trim()
                                    if (trimmed == "•" || trimmed == "·" || trimmed.isEmpty() ||
                                        trimmed.equals("Song", ignoreCase = true) ||
                                        trimmed.equals("Video", ignoreCase = true) ||
                                        trimmed.matches(Regex("\\d+:\\d+"))
                                    ) {
                                        if (trimmed == "•" || trimmed == "·") break
                                        continue
                                    }
                                    artistsList.add(trimmed)
                                }
                                if (artistsList.isNotEmpty()) {
                                    artist = artistsList.joinToString(", ")
                                }
                            }
                        }
                    } else {
                        // Standard www.youtube.com playlistVideoRenderer / videoRenderer / compactVideoRenderer
                        val parsedTitle = com.varun.obsidian.core.music.MusicService.extractTextField(
                            renderer.optJSONObject("title") ?: renderer.optJSONObject("headline")
                        )
                        if (parsedTitle.isBlank()) {
                            stats.unresolved++
                            continue
                        }
                        if (parsedTitle.equals("[Deleted video]", ignoreCase = true) ||
                            parsedTitle.equals("[Private video]", ignoreCase = true)
                        ) {
                            stats.unavailable++
                            continue
                        }
                        title = parsedTitle
                        val parsedArtist = com.varun.obsidian.core.music.MusicService.extractTextField(
                            renderer.optJSONObject("shortBylineText")
                                ?: renderer.optJSONObject("longBylineText")
                                ?: renderer.optJSONObject("ownerText")
                        ).replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "").trim()
                        if (parsedArtist.isNotBlank()) {
                            artist = parsedArtist
                        }
                    }

                    var thumbnailUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
                    val thumbs = renderer.optJSONObject("thumbnail")
                        ?.optJSONObject("musicThumbnailRenderer")
                        ?.optJSONObject("thumbnail")
                        ?.optJSONArray("thumbnails")
                        ?: renderer.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                    if (thumbs != null && thumbs.length() > 0) {
                        val rawThumb = thumbs.optJSONObject(thumbs.length() - 1)?.optString("url")
                        if (!rawThumb.isNullOrBlank()) {
                            val normalized = if (rawThumb.startsWith("//")) "https:$rawThumb" else rawThumb
                            thumbnailUrl = ArtworkUtils.getFastThumbnailUrl(normalized) ?: normalized
                        }
                    }

                    outList.add(
                        ScrapedTrack(
                            videoId = videoId,
                            title = title,
                            artist = artist,
                            thumbnailUrl = thumbnailUrl,
                            recordingLanguage = renderer.optString("audioLanguage", renderer.optString("defaultAudioLanguage"))
                                .takeIf { it.isNotBlank() && it != "null" }
                        )
                    )
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    stats.unresolved++
                }
            }
        }
    }

    private val libraryWrites = Mutex()
    private val removals by lazy { context.getSharedPreferences("removed_playlists", Context.MODE_PRIVATE) }
    private fun removalKeyFor(id: String): String {
        val account = userAccountManager.accountState.value
        return removalKey(account?.pageId ?: account?.email.orEmpty(), id)
    }

    suspend fun removeFromLibrary(playlist: PlaylistEntity) = libraryWrites.withLock {
        val id = requireNotNull(playlist.spotifyPlaylistId).removePrefix("yt:")
        val key = removalKeyFor(id)
        check(removals.edit().putBoolean(key, true).commit())
        try {
            playlistDao.deletePlaylist(playlist.id)
        } catch (e: Exception) {
            removals.edit().remove(key).apply()
            throw e
        }
    }

    private val inFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    data class ScrapedTrack(
        val videoId: String,
        val title: String,
        val artist: String,
        val thumbnailUrl: String,
        val recordingLanguage: String? = null
    )

    data class ImportResult(
        val playlistId: Long,
        val playlistName: String,
        val trackCount: Int,
        val skippedUnavailable: Int = 0,
        val skippedUnresolved: Int = 0,
        val alreadyExisting: Int = 0
    ) {
        val summary: String get() = buildString {
            if (skippedUnresolved > 0 || skippedUnavailable > 0) append("Partial import • ")
            append(playlistName)
            append(" • ${trackCount - alreadyExisting} imported, $alreadyExisting existing")
            if (skippedUnavailable > 0) append(", $skippedUnavailable unavailable")
            if (skippedUnresolved > 0) append(", $skippedUnresolved unresolved")
        }
    }

    private fun httpResponse(request: Request): okhttp3.Response =
        client.newCall(request).execute()

    private suspend fun fetchBrowseJsonWithRetry(
        browseId: String?,
        continuationToken: String?,
        useWebClient: Boolean,
        maxAttempts: Int = 3,
    ): Pair<Int, JSONObject?> {
        for (attempt in 0 until maxAttempts) {
            try {
                return fetchBrowseJson(browseId, continuationToken, useWebClient = useWebClient)
            } catch (e: java.io.IOException) {
                if (attempt == maxAttempts - 1) throw e
                delay(500L shl attempt)
            }
        }
        return 0 to null
    }

    private fun fetchBrowseJson(
        browseId: String?,
        continuationToken: String?,
        useWebClient: Boolean
    ): Pair<Int, JSONObject?> {
        val jsonBody = JSONObject().apply {
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", if (useWebClient) "WEB" else "WEB_REMIX")
                    put(
                        "clientVersion",
                        if (useWebClient) com.varun.obsidian.core.music.MusicService.WEB_CLIENT_VERSION
                        else com.varun.obsidian.core.music.MusicService.WEB_REMIX_CLIENT_VERSION
                    )
                    val rawRegion = Locale.getDefault().country
                    val gl = if (useWebClient) {
                        com.varun.obsidian.core.music.MusicService.normalizeRegionCode(rawRegion)
                    } else {
                        com.varun.obsidian.core.music.MusicService.normalizeMusicRegionCode(rawRegion)
                    }
                    put("gl", gl)
                    put("hl", com.varun.obsidian.core.music.MusicService.normalizeLanguageCode(Locale.getDefault().language))
                })
            })
            if (!continuationToken.isNullOrBlank()) {
                put("continuation", continuationToken)
            } else if (!browseId.isNullOrBlank()) {
                put("browseId", browseId)
            }
        }
        val baseUrl = if (useWebClient) {
            "https://www.youtube.com/youtubei/v1/browse?prettyPrint=false"
        } else {
            "https://music.youtube.com/youtubei/v1/browse?prettyPrint=false"
        }
        val request = Request.Builder()
            .url(baseUrl)
            .post(jsonBody.toString().toRequestBody("application/json".toMediaType()))
            .build()

        val response = httpResponse(request)
        val body = try { response.body?.string() } finally { response.close() }
        val json = if (response.isSuccessful) {
            com.varun.obsidian.core.music.MusicService.parseJsonObjectSafe(body)
        } else null
        return response.code to json
    }

    /**
     * Resolves a single YouTube / YouTube Music video into a playable [SearchResult] for
     * playlist-picker import or direct library addition.
     */
    suspend fun resolveSingleTrack(videoId: String): com.varun.obsidian.core.music.SearchResult =
        withContext(Dispatchers.IO) {
            val cleanId = videoId.trim()
            if (!VIDEO_ID_REGEX.matches(cleanId)) {
                throw ImportException("That YouTube link does not point to a valid song or video.")
            }

            // 1. Query YTM watch metadata (cleanest artist / album tags when track is on YT Music)
            val links = runCatching { musicService.get().getTrackLinks(cleanId) }.getOrNull()
            // 2. Query YouTube player Innertube (works on both music.youtube.com and regular www.youtube.com)
            val playerInfo = runCatching {
                com.varun.obsidian.core.sources.YouTubeInnertubeResolver.resolve(cleanId)
            }.getOrNull()

            var title = links?.title?.takeIf { it.isNotBlank() && it != "Unknown" }
                ?: playerInfo?.title?.takeIf { it.isNotBlank() }
                ?: ""
            var artist = links?.artist?.takeIf { it.isNotBlank() && it != "Unknown" }
                ?: playerInfo?.artist?.takeIf { it.isNotBlank() }
                ?: ""
            var durationSec = playerInfo?.durationSec ?: 0

            // 3. Extractor fallback if both lightweight Innertube calls had blank metadata
            if (title.isBlank()) {
                val streamInfo = runCatching {
                    org.schabi.newpipe.extractor.ServiceList.YouTube.let { yt ->
                        org.schabi.newpipe.extractor.stream.StreamInfo.getInfo(
                            yt,
                            "https://www.youtube.com/watch?v=$cleanId"
                        )
                    }
                }.getOrNull()
                if (streamInfo != null) {
                    title = streamInfo.name.orEmpty()
                    if (artist.isBlank()) artist = streamInfo.uploaderName.orEmpty()
                    if (durationSec <= 0) durationSec = streamInfo.duration.toInt().coerceAtLeast(0)
                }
            }

            val finalTitle = title.trim()
            if (finalTitle.isBlank()) {
                throw ImportException("Could not load details for that YouTube link (it may be private or unavailable).")
            }
            val cleanArtist = artist
                .replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "")
                .trim()
                .ifBlank { "YouTube" }
            val thumbUrl = "https://i.ytimg.com/vi/$cleanId/hqdefault.jpg"

            com.varun.obsidian.core.music.SearchResult(
                videoId = cleanId,
                title = finalTitle,
                uploader = cleanArtist,
                thumbnailUrl = thumbUrl,
                views = 0L,
                type = "song",
                durationSeconds = durationSec,
                albumId = links?.albumId,
                albumName = links?.albumName,
                artistId = links?.artistId,
                artistBrowseIds = links?.artistBrowseIds ?: emptyMap()
            )
        }

    suspend fun importPlaylist(rawPlaylistId: String, refresh: Boolean = false): ImportResult = withContext(Dispatchers.IO) {
        val cleanId = rawPlaylistId.trim().removePrefix("VL")
        val removalKey = removalKeyFor(cleanId)
        if (cleanId.isEmpty()) {
            throw ImportException("That playlist link looks incomplete.")
        }
        if (cleanId.length > 128 || !cleanId.matches(Regex("[A-Za-z0-9_-]+"))) {
            throw ImportException("That playlist link is not valid.")
        }
        if (cleanId.equals("LM", ignoreCase = true)) {
            if (!userAccountManager.isLoggedIn) {
                throw ImportException("Sign in to YouTube Music to sync your Liked Music playlist.")
            }
            val added = syncLikedSongs(force = true)
            val likedPlaylistId = playlistDao.ensureLikedSongs()
            val totalCount = playlistDao.getTracksForPlaylistSync(likedPlaylistId).size
            val existingCount = (totalCount - added).coerceAtLeast(0)
            return@withContext ImportResult(
                playlistId = likedPlaylistId,
                playlistName = "Liked Music",
                trackCount = totalCount,
                alreadyExisting = existingCount,
            )
        }
        if (cleanId.startsWith("MPRE") || cleanId.startsWith("UC") || cleanId.startsWith("FE") ||
            cleanId.length < 3 || AudioStreamRepository.isValidYouTubeVideoId(cleanId)) {
            throw ImportException("Please use a YouTube playlist link.")
        }
        if (isSystemNonMusicPlaylist(cleanId)) {
            throw ImportException("Skipped non-music YouTube playlist.")
        }
        if (!inFlight.add(removalKey)) throw ImportException("Playlist sync is already running.")
        try {
            fetchAndCommit(cleanId, removalKey, refresh)
        } finally {
            inFlight.remove(removalKey)
        }
    }

    private suspend fun fetchAndCommit(cleanId: String, removalKey: String, refresh: Boolean): ImportResult {
        val browseId = "VL$cleanId"
        val ytTag = "yt:$cleanId"
        val previous = playlistDao.getPlaylistBySpotifyId(ytTag)
        val wasRemoved = removals.contains(removalKey)
        if (refresh && wasRemoved) throw ImportException("Playlist removed from this library.")

        fun findTargetShelf(root: JSONObject): JSONObject? {
            val contentsObj = root.optJSONObject("contents")
            val candidates = listOfNotNull(
                contentsObj?.optJSONObject("twoColumnBrowseResultsRenderer")
                    ?.optJSONObject("secondaryContents")
                    ?.optJSONObject("sectionListRenderer")
                    ?.optJSONArray("contents"),
                contentsObj?.optJSONObject("singleColumnBrowseResultsRenderer")
                    ?.optJSONArray("tabs")?.optJSONObject(0)
                    ?.optJSONObject("tabRenderer")
                    ?.optJSONObject("content")
                    ?.optJSONObject("sectionListRenderer")
                    ?.optJSONArray("contents"),
                contentsObj?.optJSONObject("twoColumnBrowseResultsRenderer")
                    ?.optJSONArray("tabs")?.optJSONObject(0)
                    ?.optJSONObject("tabRenderer")
                    ?.optJSONObject("content")
                    ?.optJSONObject("sectionListRenderer")
                    ?.optJSONArray("contents")
            )
            fun playlistShelf(section: JSONObject): JSONObject? {
                section.optJSONObject("musicPlaylistShelfRenderer")?.let { return it }
                section.optJSONObject("playlistVideoListRenderer")?.let { return it }
                val nested = section.optJSONObject("itemSectionRenderer")?.optJSONArray("contents") ?: return null
                for (index in 0 until nested.length()) {
                    playlistShelf(nested.optJSONObject(index) ?: continue)?.let { return it }
                }
                return null
            }
            for (sectionList in candidates) {
                for (i in 0 until sectionList.length()) {
                    playlistShelf(sectionList.optJSONObject(i) ?: continue)?.let { return it }
                }
            }
            return null
        }

        // 1. Initial Request: try WEB_REMIX (music.youtube.com), falling back to WEB (www.youtube.com)
        var activeWebClient = false
        val (ytmCode, ytmJson) = fetchBrowseJsonWithRetry(browseId, null, useWebClient = false)
        var jsonObject = ytmJson
        var targetShelf = jsonObject?.let(::findTargetShelf)

        if (ytmCode == 429) throw ImportException("YouTube is busy. Retry later.")
        if (targetShelf == null) {
            val (webCode, webJson) = fetchBrowseJsonWithRetry(browseId, null, useWebClient = true)
            val webShelf = webJson?.let(::findTargetShelf)
            if (webShelf != null) {
                jsonObject = webJson
                targetShelf = webShelf
                activeWebClient = true
            } else if (jsonObject == null && webJson == null) {
                val effectiveCode = if (ytmCode in 200..299) webCode else ytmCode
                throw when (effectiveCode) {
                    400 -> ImportException("YouTube Music is not supported in your region right now. Retry later.")
                    429 -> ImportException("YouTube is rate limiting requests. Try again in a few minutes.")
                    403, 404 -> ImportException("This playlist is unavailable (it may be private or deleted).")
                    else -> ImportException("YouTube request failed ($effectiveCode).")
                }
            } else if (jsonObject == null) {
                jsonObject = webJson
                activeWebClient = true
            }
        }
        val resolvedRoot = jsonObject
            ?: throw ImportException("YouTube sent an empty or unreadable response. Try again.")

        // 2. Extract Playlist Title & Thumbnail
        var title = "YouTube Playlist"
        var coverUrl: String? = null

        val microformat = resolvedRoot.optJSONObject("microformat")?.optJSONObject("microformatDataRenderer")
        if (microformat != null) {
            val microTitle = microformat.optString("title")
            if (microTitle.isNotBlank() && microTitle != "Unknown") {
                title = microTitle
            }
            val thumbs = microformat.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            if (thumbs != null && thumbs.length() > 0) {
                val rawUrl = thumbs.optJSONObject(thumbs.length() - 1)?.optString("url")
                if (!rawUrl.isNullOrBlank()) {
                    coverUrl = ArtworkUtils.getFastThumbnailUrl(rawUrl) ?: rawUrl
                }
            }
        }

        val contentsObj = resolvedRoot.optJSONObject("contents")
        val responsiveHeader = contentsObj?.optJSONObject("twoColumnBrowseResultsRenderer")
            ?.optJSONArray("tabs")?.optJSONObject(0)
            ?.optJSONObject("tabRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("sectionListRenderer")
            ?.optJSONArray("contents")?.optJSONObject(0)
            ?.optJSONObject("musicResponsiveHeaderRenderer")

        val rawHeader = resolvedRoot.optJSONObject("header")
        val header = rawHeader?.optJSONObject("musicDetailHeaderRenderer")
            ?: rawHeader?.optJSONObject("musicEditablePlaylistDetailHeaderRenderer")?.optJSONObject("header")?.optJSONObject("musicDetailHeaderRenderer")
            ?: rawHeader?.optJSONObject("musicHeaderRenderer")
            ?: rawHeader?.optJSONObject("playlistHeaderRenderer")
            ?: responsiveHeader

        val fallbackHeaderTitle = com.varun.obsidian.core.music.MusicService.extractTextField(header?.optJSONObject("title"))
            .ifBlank { rawHeader?.optJSONObject("pageHeaderRenderer")?.optString("pageTitle", "").orEmpty().trim() }
        if (title == "YouTube Playlist" && fallbackHeaderTitle.isNotBlank()) {
            title = fallbackHeaderTitle
        }
        if (isSystemNonMusicPlaylist(cleanId, title)) {
            throw ImportException("Skipped non-music YouTube playlist.")
        }

        val shelf = targetShelf ?: throw ImportException("YouTube did not return this playlist. Check access and retry.")
        val advertisedId = shelf.optString("playlistId").removePrefix("VL")
        if (advertisedId.isNotBlank() && advertisedId != cleanId) throw ImportException("YouTube returned a different playlist.")
        val expectedCount = header?.optString("numVideos")?.toIntOrNull()
            ?: shelf.optString("totalVideos").toIntOrNull()
        val first = PlaylistPage.fromShelf(shelf) ?: throw ImportException("Playlist tracks unavailable. Retry later.")
        val scrapedTracks = mutableListOf<ScrapedTrack>()
        val sourceRows = HashSet<String>()
        val stats = TrackParseStats()
        val visited = HashSet<String>()
        var page = first
        while (true) {
            parseTrackItemsInto(page.items, scrapedTracks, sourceRows, stats)
            val cursor = page.next ?: break
            if (!visited.add(cursor) || stats.duplicates > 0) {
                throw ImportException("YouTube repeated a page. Retry to refresh the playlist.")
            }
            if (removalKey != removalKeyFor(cleanId)) throw ImportException("Account changed during sync.")
            delay(35)
            page = loadNextPage(cursor, activeWebClient)
        }
        if (stats.duplicates > 0 || (expectedCount != null && stats.rawRows != expectedCount)) {
            throw ImportException("Playlist changed or incomplete. Retry to sync.")
        }
        if (stats.rawRows == 0 && expectedCount != 0) {
            throw ImportException("No tracks could be verified. Check access and retry.")
        }
        if (allRowsTemporarilyBlocked(stats.rawRows, stats.unavailable, scrapedTracks.size)) {
            // All rows came back greyed/unplayable: this is a temporary YouTube block (bot/region), not deleted tracks.
            throw ImportException("YouTube temporarily blocked this playlist sync. Tracks are kept and will retry later.")
        }
        if ((previous != null && stats.unresolved > 0) || (stats.rawRows > 0 && scrapedTracks.isEmpty())) {
            throw ImportException("Playlist unchanged • ${stats.unavailable} unavailable, ${stats.unresolved} unresolved. Retry later.")
        }
        val entities = scrapedTracks.map { track ->
            PlaylistTrackEntity(
                playlistId = previous?.id ?: 0L, videoId = track.videoId, title = track.title,
                artist = track.artist, thumbnailUrl = track.thumbnailUrl, recordingLanguage = track.recordingLanguage
            )
        }
        val (localPlaylistId, insertRowIds) = libraryWrites.withLock {
            if (removalKey != removalKeyFor(cleanId) || removals.contains(removalKey) != wasRemoved) {
                throw ImportException("This library changed during sync.")
            }
            val name = previous?.name ?: PlaylistRepository.resolveUniquePlaylistName(playlistDao, title, "YouTube")
            val parent = PlaylistEntity(name = name, coverArtUrl = coverUrl, spotifyPlaylistId = ytTag)
            val result = playlistDao.commitRemotePlaylist(parent, previous?.id, entities)
                ?: throw ImportException("Playlist changed or removed during sync.")
            if (wasRemoved) removals.edit().remove(removalKey).apply()
            result
        }
        val reconciliation = reconcileImportRows(
            stats.rawRows, stats.duplicates, stats.unavailable, 0, stats.unresolved, false, insertRowIds
        )
        ObsidianLog.i(TAG, "${reconciliation.summaryLine("IMPORT_SUMMARY")} playlist=$cleanId")
        if (stats.unavailable > 0 || stats.unresolved > 0) {
            ObsidianLog.w(
                TAG,
                "Playlist '$title' ($cleanId) skipped ${stats.unavailable} unavailable, ${stats.unresolved} unresolved of ${stats.rawRows} tracks"
            )
        }
        return ImportResult(localPlaylistId, previous?.name ?: title, entities.size,
            stats.unavailable, stats.unresolved, reconciliation.alreadyExisting)
    }

    private suspend fun loadNextPage(cursor: String, web: Boolean): PlaylistPage {
        for (attempt in 0..2) {
            val (code, root) = try {
                fetchBrowseJson(null, cursor, useWebClient = web)
            } catch (e: java.io.IOException) {
                if (attempt == 2) throw ImportException("Playlist download interrupted. Check connection and retry.", e)
                delay(500L shl attempt)
                continue
            }
            if (code in 400..499) {
                throw ImportException(if (code == 429) "YouTube is busy. Retry later." else "Playlist access failed ($code). Check access and retry.")
            }
            val parsed = root?.let { PlaylistPage.continuation(it) }
            if (parsed != null) return parsed
            if (attempt < 2) delay(500L shl attempt)
        }
        throw ImportException("Playlist incomplete. Retry to load missing pages.")
    }

    private val lastLikedSyncAtMs = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val lastPlaylistSyncAtMs = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val isSyncingPlaylists = AtomicBoolean(false)
    private val syncRetryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var pendingSyncRetryJob: Job? = null

    /**
     * Automatically discovers all playlists in the user's YouTube Music account
     * (created and saved playlists) and imports any missing ones into the local
     * database so they appear and behave as standard online library playlists.
     *
     * Thread-safe and guarded against concurrent or redundant back-to-back syncs.
     * Returns the count of newly added tracks.
     */
    suspend fun syncLikedSongs(force: Boolean = false): Int = withContext(Dispatchers.IO) {
        if (!userAccountManager.isLoggedIn) return@withContext 0
        val account = removalKeyFor("LM")
        if (shouldSkipSyncedWindow(lastLikedSyncAtMs[account], System.currentTimeMillis(), LIKED_SYNC_COOLDOWN_MS, force)) {
            ObsidianLog.d(TAG, "Skipping duplicate YouTube Liked Songs sync inside cooldown")
            return@withContext 0
        }
        if (!inFlight.add(account)) return@withContext 0
        try {
            val likedTracks = musicService.get().getUserLikedSongs()
            if (likedTracks.isEmpty() || account != removalKeyFor("LM")) return@withContext 0

            val likedPlaylistId = playlistDao.ensureLikedSongs()
            val baseTimestamp = System.currentTimeMillis()
            val entities = likedTracks.mapIndexed { index, track ->
                PlaylistTrackEntity(
                    playlistId = likedPlaylistId,
                    videoId = track.videoId,
                    title = track.title,
                    artist = track.uploader.ifBlank { "Unknown" },
                    thumbnailUrl = track.thumbnailUrl, recordingLanguage = track.recordingLanguage,
                    timestamp = baseTimestamp + index
                )
            }
            // Never remove existing local likes or a song re-liked locally with a different row ID.
            val key = "liked:$likedPlaylistId:$account"
            val previous = removals.getStringSet(key, emptySet()).orEmpty().mapNotNull { token ->
                token.substringAfter(':').toLongOrNull()?.let { token.substringBefore(':') to it }
            }.toMap()
            if (account != removalKeyFor("LM")) return@withContext 0
            val updated = playlistDao.refreshImportedLikes(likedPlaylistId, entities, previous)
            removals.edit().putStringSet(key, updated.mapTo(hashSetOf()) { (id, row) -> "$id:$row" }).apply()
            lastLikedSyncAtMs[account] = System.currentTimeMillis()
            val countAdded = updated.keys.count { it !in previous }
            ObsidianLog.i(TAG, "Synced YouTube Liked Songs: ${likedTracks.size} fetched, $countAdded newly added")
            countAdded
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ObsidianLog.w(TAG, "Failed syncing YouTube Liked Songs", e)
            0
        } finally {
            inFlight.remove(account)
        }
    }

    /**
     * Full post-login sync: synchronizes both YouTube Liked Songs (`isLikedSongs = true`)
     * and all user YouTube playlists into the local library database.
     */
    suspend fun syncAllAfterLogin(): Int = withContext(Dispatchers.IO) {
        if (!userAccountManager.isLoggedIn) return@withContext 0
        val likedAdded = syncLikedSongs(force = false)
        val playlistsImported = syncUserYouTubePlaylists(syncLikedFirst = false, force = false)
        playlistsImported + likedAdded
    }

    /**
     * Automatically discovers all playlists in the user's YouTube Music and regular YouTube account
     * (created and saved playlists), imports missing ones, and refreshes existing ones.
     * Also syncs Liked Songs cleanly into the local Liked Songs collection.
     */
    suspend fun syncUserYouTubePlaylists(
        onProgress: ((current: Int, total: Int) -> Unit)? = null,
        syncLikedFirst: Boolean = true,
        force: Boolean = false
    ): Int = withContext(Dispatchers.IO) {
        if (!userAccountManager.isLoggedIn) return@withContext 0
        val account = removalKeyFor("LM")
        if (shouldSkipSyncedWindow(lastPlaylistSyncAtMs[account], System.currentTimeMillis(), PLAYLIST_SYNC_COOLDOWN_MS, force)) {
            ObsidianLog.d(TAG, "Skipping duplicate YouTube playlist sync inside cooldown")
            return@withContext 0
        }
        if (!isSyncingPlaylists.compareAndSet(false, true)) {
            ObsidianLog.d(TAG, "syncUserYouTubePlaylists already running; skipping duplicate trigger")
            return@withContext 0
        }

        try {
            // Ensure Liked Songs stays synced whenever playlist sync runs (login or Library open)
            if (syncLikedFirst) {
                syncLikedSongs(force = force)
            }

            val userPlaylists = try {
                musicService.get().getUserPlaylists()
            } catch (e: java.io.IOException) {
                delay(500L)
                musicService.get().getUserPlaylists()
            }
            if (userPlaylists.isEmpty()) return@withContext 0

            var importedCount = 0
            var failedPlaylists = 0
            var skippedTracksTotal = 0
            val total = userPlaylists.size

            userPlaylists.forEachIndexed { index, playlistItem ->
                if (removalKeyFor("LM") != account) return@withContext importedCount
                onProgress?.invoke(index + 1, total)
                val rawId = playlistItem.videoId
                val cleanId = rawId.removePrefix("VL")
                // "LM"/"VLLM" (YT Music Likes) and "LL"/"VLLL" (YouTube Likes) are synced into Liked Songs,
                // never as separate duplicate playlists.
                if (cleanId.equals("LM", ignoreCase = true) ||
                    cleanId.equals("VLLM", ignoreCase = true) ||
                    cleanId.equals("LL", ignoreCase = true) ||
                    cleanId.equals("VLLL", ignoreCase = true)
                ) {
                    return@forEachIndexed
                }
                if (cleanId.isNotBlank() && !removals.contains(removalKeyFor(cleanId)) && !isSystemNonMusicPlaylist(cleanId, playlistItem.title)) {
                    val ytTag = "yt:$cleanId"
                    val existingByTag = playlistDao.getPlaylistBySpotifyId(ytTag)
                    var lastErr: Exception? = null
                    var result: ImportResult? = null
                    for (attempt in 0..1) {
                        try {
                            result = importPlaylist(cleanId, refresh = true)
                            lastErr = null
                            break
                        } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            lastErr = e
                            if (attempt == 0 && isRetryableSyncError(e) && removalKeyFor("LM") == account) {
                                delay(500L)
                            } else {
                                break
                            }
                        }
                    }
                    if (result != null) {
                        skippedTracksTotal += result.skippedUnavailable + result.skippedUnresolved
                        if (existingByTag == null) {
                            importedCount++
                            ObsidianLog.i(TAG, "Auto-imported YouTube playlist: '${playlistItem.title}' (id=$cleanId)")
                        } else {
                            ObsidianLog.d(TAG, "Refreshed existing YouTube playlist '$cleanId' (${playlistItem.title})")
                        }
                    } else if (lastErr != null) {
                        failedPlaylists++
                        ObsidianLog.w(TAG, "Failed auto-syncing YouTube playlist '$cleanId' (${playlistItem.title}): ${lastErr.message}")
                    }
                }
            }
            if (failedPlaylists == 0 && removalKeyFor("LM") == account) {
                lastPlaylistSyncAtMs[account] = System.currentTimeMillis()
            }
            if (failedPlaylists > 0 || skippedTracksTotal > 0) {
                ObsidianLog.w(TAG, "YouTube sync summary: imported=$importedCount/$total failedPlaylists=$failedPlaylists skippedTracks=$skippedTracksTotal")
            }
            if (failedPlaylists > 0 && pendingSyncRetryJob?.isActive != true) {
                val retryAccount = account
                pendingSyncRetryJob = syncRetryScope.launch {
                    delay(PLAYLIST_SYNC_COOLDOWN_MS)
                    if (userAccountManager.isLoggedIn && removalKeyFor("LM") == retryAccount) {
                        syncUserYouTubePlaylists(syncLikedFirst = false, force = true)
                    }
                }
            }
            importedCount
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ObsidianLog.w(TAG, "Error during user YouTube playlist synchronization", e)
            0
        } finally {
            isSyncingPlaylists.set(false)
        }
    }
}
