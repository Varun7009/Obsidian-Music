package com.varun.obsidian.core.data.repository

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.varun.obsidian.core.audio.AudioQuality
import com.varun.obsidian.core.audio.AudioQualityStore
import com.varun.obsidian.core.audio.FlacStreamInfoParser
import com.varun.obsidian.core.audio.FlacTranscoder
import com.varun.obsidian.core.audio.MusicQuality
import com.varun.obsidian.core.download.DownloadQuality
import com.varun.obsidian.core.data.local.DownloadState
import com.varun.obsidian.core.data.local.UserAccountManager
import com.varun.obsidian.core.data.local.UserPreferencesManager
import com.varun.obsidian.core.network.BasicDownloader
import com.varun.obsidian.core.playback.AudioCache
import com.varun.obsidian.core.playback.DirectSourceGate
import com.varun.obsidian.core.playback.StreamChoice
import com.varun.obsidian.core.playback.StreamContainer
import com.varun.obsidian.core.sources.NerdStats
import com.varun.obsidian.core.sources.QualityUpgrade
import com.varun.obsidian.core.sources.SourceRegistry
import com.varun.obsidian.core.sources.SourceResolver
import com.varun.obsidian.core.sources.SourceStream
import com.varun.obsidian.core.sources.StreamFormat
import com.varun.obsidian.core.sources.StreamHealthProber
import com.varun.obsidian.core.sources.TrackMatcher
import com.varun.obsidian.core.sources.YouTubeInnertubeResolver
import com.varun.obsidian.core.utils.ObsidianLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AudioStreamRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val downloadRepository: DownloadRepository,
    private val userPreferencesManager: UserPreferencesManager,
    private val flacTranscoder: FlacTranscoder? = null,
    private val audioQualityStore: AudioQualityStore,
    private val userAccountManager: UserAccountManager? = null,
) {
    enum class StreamFailureReason(
        val allowsAlternative: Boolean,
        val isCooldownOnly: Boolean,
        val userMessage: String,
    ) {
        INVALID_ID(false, false, "This item is a playlist/browse entry and cannot be played directly."),
        PRIVATE(false, false, "This track is private or unavailable on YouTube."),
        REGIONAL(true, false, "The provider has restricted this recording in your region."),
        LOGIN_REQUIRED(true, false, "Sign in to the audio provider to play this track."),
        RATE_LIMITED(true, true, "The provider has temporarily limited requests. Please wait before retrying."),
        AGE_RESTRICTED(true, false, "This age-restricted video cannot play anonymously."),
        MUSIC_PREMIUM(true, false, "This track requires YouTube Music Premium."),
        BOT_VERIFICATION(true, true, "YouTube needs verification for this track. Try again shortly."),
        SESSION_EXPIRED(true, false, "Your YouTube session expired. Sign in to YouTube again."),
        OFFLINE(false, true, "No internet connection. Check your network and try again."),
        NETWORK_TIMEOUT(false, true, "Connection is slow or timed out. Tap Play to retry."),
        EXTRACT_COOLDOWN(true, true, "Stream temporarily unavailable from source. Try again shortly."),
        LOCAL_UNAVAILABLE(false, false, "Local audio file is unreadable or permission expired."),
    }

    class NonRetryableStreamException(
        val reason: StreamFailureReason,
        message: String,
    ) : java.io.IOException(message)

    companion object {
        private const val TAG = "AudioStreamRepo"
        internal const val SYNC_RESOLVE_TIMEOUT_MS = 2_500L
        internal const val DOWNLOAD_RESOLVE_TIMEOUT_MS = 7_500L
        private const val PREWARM_TIMEOUT_MS = 20_000L
        // Keep slow user resolves alive long enough for client and fallback retries to finish
        // instead of cutting them off early with PREWARM_TIMEOUT_MS.
        internal const val USER_RESOLVE_TIMEOUT_MS = 120_000L
        internal const val BOT_COOLDOWN_MS = 30_000L
        internal const val NETWORK_COOLDOWN_MS = 3_000L
        internal const val NETWORK_FAILURE_PREWARM_PAUSE_MS = 15_000L
        // Fallback extraction retry count and base linear backoff delay.
        internal const val MAX_NEWPIPE_FALLBACK_ATTEMPTS = 3
        internal const val NEWPIPE_RETRY_DELAY_MS = 1_000L
        // Cache TTL for permanently unplayable tracks (10 minutes).
        internal const val PERMANENT_BLOCK_TTL_MS = 10 * 60_000L

        internal fun failureBlockTtlMs(reason: StreamFailureReason): Long = when (reason) {
            StreamFailureReason.OFFLINE,
            StreamFailureReason.NETWORK_TIMEOUT -> NETWORK_COOLDOWN_MS
            StreamFailureReason.EXTRACT_COOLDOWN -> NETWORK_COOLDOWN_MS
            StreamFailureReason.BOT_VERIFICATION,
            StreamFailureReason.RATE_LIMITED -> BOT_COOLDOWN_MS
            else -> PERMANENT_BLOCK_TTL_MS
        }

        internal fun isNetworkFailure(reason: StreamFailureReason?): Boolean =
            reason == StreamFailureReason.OFFLINE || reason == StreamFailureReason.NETWORK_TIMEOUT
        private const val MAX_STREAM_URL_CACHE = 48
        private const val MAX_FAILURE_TRACK_CACHE = 64
        private const val MAX_TARGET_CACHE = 128
        internal const val UPGRADE_SERVE_LOG_COOLDOWN_MS = 15_000L
        private val YOUTUBE_VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")

        internal fun syncResolveTimeoutMs(
            downloadQuality: DownloadQuality?,
            forceLossless: Boolean,
        ): Long = if (downloadQuality != null || forceLossless) {
            DOWNLOAD_RESOLVE_TIMEOUT_MS
        } else {
            SYNC_RESOLVE_TIMEOUT_MS
        }

        internal fun shouldTriggerPlaybackUpgrade(
            downloadQuality: DownloadQuality?,
            wantsLossless: Boolean,
            isDirectYouTube: Boolean?,
            canSubstitute: Boolean,
            wantsAtmos: Boolean = false,
        ): Boolean =
            downloadQuality == null &&
                (wantsLossless || wantsAtmos) &&
                isDirectYouTube != true &&
                canSubstitute

        internal fun syncSubstituteRequest(
            downloadQuality: DownloadQuality?,
            forceLossless: Boolean,
            dolbyAtmos: Boolean,
        ): com.varun.obsidian.core.sources.StreamRequest? = when {
            forceLossless || downloadQuality?.keepsLossless == true ->
                com.varun.obsidian.core.sources.StreamRequest.Lossless(wantsDolbyAtmos = dolbyAtmos)
            downloadQuality == DownloadQuality.HIGH ->
                com.varun.obsidian.core.sources.StreamRequest.Best(wantsDolbyAtmos = dolbyAtmos)
            else -> null
        }

        internal fun syncFallbackBestRequest(
            downloadQuality: DownloadQuality?,
            initialRequest: com.varun.obsidian.core.sources.StreamRequest?,
            dolbyAtmos: Boolean,
        ): com.varun.obsidian.core.sources.StreamRequest.Best? =
            if (initialRequest is com.varun.obsidian.core.sources.StreamRequest.Lossless &&
                downloadQuality?.keepsLossless == true
            ) {
                com.varun.obsidian.core.sources.StreamRequest.Best(wantsDolbyAtmos = dolbyAtmos)
            } else {
                null
            }

        internal fun shouldLogUpgradeServe(
            lastLoggedUrl: String?,
            lastLoggedAtMs: Long?,
            incomingUrl: String,
            nowMs: Long,
        ): Boolean =
            lastLoggedUrl != incomingUrl ||
                lastLoggedAtMs == null ||
                (nowMs - lastLoggedAtMs) >= UPGRADE_SERVE_LOG_COOLDOWN_MS

        internal fun normalizeBitrateBps(rawBitrate: Int): Int =
            if (rawBitrate in 1..999) rawBitrate * 1000 else rawBitrate

        internal fun <T> selectStreamForPlaybackQuality(
            streamsDescending: List<T>,
            quality: com.varun.obsidian.core.settings.AudioQuality,
            rawBitrateOf: (T) -> Int,
            sampleRateHzOf: (T) -> Int? = { null },
        ): T? {
            if (streamsDescending.isEmpty()) return null
            val sorted = streamsDescending.sortedByDescending { normalizeBitrateBps(rawBitrateOf(it)) }
            return when (quality) {
                com.varun.obsidian.core.settings.AudioQuality.LOW -> {
                    val lowFullBand = sorted.filter { item ->
                        val bps = normalizeBitrateBps(rawBitrateOf(item))
                        val sr = sampleRateHzOf(item)
                        bps in 56_000..96_000 && (sr == null || sr >= 44_100)
                    }
                    lowFullBand.lastOrNull()
                        ?: sorted.lastOrNull { item ->
                            val bps = normalizeBitrateBps(rawBitrateOf(item))
                            val sr = sampleRateHzOf(item)
                            bps >= 56_000 && (sr == null || sr >= 44_100)
                        }
                        ?: sorted.lastOrNull { normalizeBitrateBps(rawBitrateOf(it)) >= 56_000 }
                        ?: sorted.lastOrNull()
                }
                com.varun.obsidian.core.settings.AudioQuality.MEDIUM -> {
                    sorted.firstOrNull { normalizeBitrateBps(rawBitrateOf(it)) in 96_000..175_000 }
                        ?: sorted.firstOrNull { normalizeBitrateBps(rawBitrateOf(it)) <= 175_000 }
                        ?: sorted.firstOrNull()
                }
                com.varun.obsidian.core.settings.AudioQuality.HIGH,
                com.varun.obsidian.core.settings.AudioQuality.LOSSLESS,
                com.varun.obsidian.core.settings.AudioQuality.MONOCHROME_LOSSLESS -> sorted.firstOrNull()
            }
        }

        internal fun <T> selectStreamForDownloadQuality(
            streams: List<T>,
            downloadQuality: DownloadQuality,
            isMusicContainer: (T) -> Boolean,
            rawBitrateOf: (T) -> Int,
        ): T? {
            if (streams.isEmpty()) return null
            val sortedDescending = streams.sortedWith(
                compareByDescending<T> { normalizeBitrateBps(rawBitrateOf(it)) }
                    .thenByDescending { isMusicContainer(it) }
            )
            return when {
                downloadQuality == DownloadQuality.STANDARD -> {
                    sortedDescending.firstOrNull {
                        isMusicContainer(it) && normalizeBitrateBps(rawBitrateOf(it)) in 100_000..165_000
                    }
                        ?: sortedDescending.firstOrNull { isMusicContainer(it) }
                        ?: sortedDescending.firstOrNull { normalizeBitrateBps(rawBitrateOf(it)) in 100_000..165_000 }
                        ?: sortedDescending.lastOrNull()
                        ?: sortedDescending.firstOrNull()
                }
                downloadQuality == DownloadQuality.HIGH || downloadQuality.keepsLossless ->
                    sortedDescending.firstOrNull()
                else -> sortedDescending.firstOrNull()
            }
        }

        fun isValidYouTubeVideoId(id: String?): Boolean {
            val t = id?.trim() ?: return false
            if (t.all { it.isDigit() }) return false
            return YOUTUBE_VIDEO_ID_REGEX.matches(t)
        }

        fun isCollectionBrowseId(id: String?): Boolean {
            val t = id?.trim() ?: return false
            if (isValidYouTubeVideoId(t)) return false
            return t.startsWith("MPRE") ||
                t.startsWith("OLAK") ||
                t.startsWith("MPSP") ||
                t.startsWith("VL") ||
                t.startsWith("PL") ||
                t.startsWith("RDAMPL") ||
                t.startsWith("UC") ||
                t.startsWith("FE")
        }

        internal fun classifyYouTubeError(error: Throwable?): StreamFailureReason? {
            if (error == null) return null
            val causes = generateSequence(error) { it.cause }.take(8).toList()
            if (causes.any { it is BasicDownloader.RateLimitedException }) return StreamFailureReason.RATE_LIMITED
            for (cause in causes) {
                val name = cause.javaClass.simpleName
                val msg = cause.message.orEmpty()
                when {
                    cause is java.net.UnknownHostException ->
                        return StreamFailureReason.OFFLINE
                    cause is java.net.SocketTimeoutException ||
                        cause is java.net.ConnectException ||
                        cause is java.net.SocketException ||
                        cause is javax.net.ssl.SSLException ||
                        cause is java.io.InterruptedIOException ->
                        return StreamFailureReason.NETWORK_TIMEOUT
                    cause is java.io.IOException && (
                        msg.contains("timed out", ignoreCase = true) ||
                            msg.contains("timeout", ignoreCase = true) ||
                            msg.contains("connection reset", ignoreCase = true) ||
                            msg.contains("connection refused", ignoreCase = true) ||
                            msg.contains("connection abort", ignoreCase = true) ||
                            msg.contains("failed to connect", ignoreCase = true) ||
                            msg.contains("unreachable", ignoreCase = true) ||
                            msg.contains("broken pipe", ignoreCase = true)
                        ) ->
                        return StreamFailureReason.NETWORK_TIMEOUT
                    name.contains("SignInConfirmNotBot", ignoreCase = true) ||
                        name.contains("ReCaptcha", ignoreCase = true) ||
                        msg.contains("not a bot", ignoreCase = true) ->
                        return StreamFailureReason.BOT_VERIFICATION
                    name.contains("YoutubeMusicPremium", ignoreCase = true) ||
                        msg.contains("Music Premium", ignoreCase = true) ->
                        return StreamFailureReason.MUSIC_PREMIUM
                    name.contains("AgeRestricted", ignoreCase = true) ||
                        msg.contains("age-restricted", ignoreCase = true) ->
                        return StreamFailureReason.AGE_RESTRICTED
                    cause is org.schabi.newpipe.extractor.exceptions.PaidContentException ->
                        return StreamFailureReason.MUSIC_PREMIUM
                    name.contains("GeographicRestriction", true) || name.contains("UnsupportedContentInCountry", true) ->
                        return StreamFailureReason.REGIONAL
                    name.contains("PrivateContent", true) || name.contains("AccountTerminated", true) ->
                        return StreamFailureReason.PRIVATE
                    else -> classifyPlayability(null, msg)?.let { return it }
                }
            }
            return null
        }

        internal fun formatRemainingWait(remainingMs: Long): String {
            if (remainingMs <= 0L) return "shortly"
            val totalSeconds = ((remainingMs + 999L) / 1000L).coerceAtLeast(1L)
            if (totalSeconds < 60L) return "${totalSeconds}s"
            val minutes = totalSeconds / 60L
            val seconds = totalSeconds % 60L
            return if (seconds == 0L) "${minutes}m" else "${minutes}m ${seconds}s"
        }

        internal fun formatUserMessageFor(
            reason: StreamFailureReason,
            isSignedIn: Boolean,
            needsRelogin: Boolean,
            remainingWaitMs: Long,
        ): String {
            if (reason == StreamFailureReason.SESSION_EXPIRED ||
                (needsRelogin && (reason == StreamFailureReason.BOT_VERIFICATION || reason == StreamFailureReason.LOGIN_REQUIRED))
            ) {
                return StreamFailureReason.SESSION_EXPIRED.userMessage
            }
            return when (reason) {
                StreamFailureReason.BOT_VERIFICATION -> {
                    val wait = formatRemainingWait(remainingWaitMs)
                    when {
                        !isSignedIn && remainingWaitMs > 0L ->
                            "Sign in to YouTube to play this track, or try again in $wait."
                        !isSignedIn ->
                            "Sign in to YouTube to play this track."
                        remainingWaitMs > 0L ->
                            "YouTube needs verification for this track. Try again in $wait."
                        else ->
                            reason.userMessage
                    }
                }
                StreamFailureReason.RATE_LIMITED -> {
                    if (remainingWaitMs > 0L) {
                        "The provider temporarily limited requests. Try again in ${formatRemainingWait(remainingWaitMs)}."
                    } else {
                        reason.userMessage
                    }
                }
                else -> reason.userMessage
            }
        }

        internal fun classifyPlayability(status: String?, reason: String?): StreamFailureReason? {
            val r = reason.orEmpty()
            val s = status.orEmpty()
            return when {
                s.equals(YouTubeInnertubeResolver.STATUS_SESSION_EXPIRED, true) ->
                    StreamFailureReason.SESSION_EXPIRED
                s.equals("RATE_LIMITED", true) -> StreamFailureReason.RATE_LIMITED
                YouTubeInnertubeResolver.isBotCheckMessage(r) ->
                    StreamFailureReason.BOT_VERIFICATION
                r.contains("Music Premium", ignoreCase = true) -> StreamFailureReason.MUSIC_PREMIUM
                r.contains("age-restricted", true) || r.contains("confirm your age", true) ->
                    StreamFailureReason.AGE_RESTRICTED
                r.contains("not available in your country", true) || r.contains("not available in your region", true) ||
                    r.contains("unavailable in your country", true) ||
                    r.contains("not made this video available in your country", true) ||
                    r.contains("not made this video available in your region", true) -> StreamFailureReason.REGIONAL
                r.contains("private", true) ||
                    r.contains("video is not available", true) ||
                    r.contains("video is unavailable", true) ||
                    r.contains("this video has been removed", true) -> StreamFailureReason.PRIVATE
                s.equals("LOGIN_REQUIRED", true) || r.contains("LOGIN_REQUIRED", true) -> StreamFailureReason.LOGIN_REQUIRED
                else -> null
            }
        }

        fun isLocalMediaId(id: String?): Boolean {
            val t = id?.trim() ?: return false
            return t.startsWith("content://", ignoreCase = true) ||
                t.startsWith("file://", ignoreCase = true) ||
                t.startsWith("content:/", ignoreCase = true) ||
                t.startsWith("file:/", ignoreCase = true) ||
                t.startsWith("content%3A", ignoreCase = true) ||
                t.startsWith("file%3A", ignoreCase = true) ||
                t.startsWith("/")
        }

        /** True for any local/scheme-bearing/MediaStore numeric token that must never hit YouTube extraction. */
        fun isNonYouTubeMediaId(id: String?): Boolean {
            val t = id?.trim() ?: return true
            if (t.isEmpty() || isLocalMediaId(t)) return true
            return t.equals("content", ignoreCase = true) ||
                t.equals("file", ignoreCase = true) ||
                t.contains("://") ||
                t.contains("%3A", ignoreCase = true) ||
                t.all { it.isDigit() } ||
                !isValidYouTubeVideoId(t)
        }

        fun toLocalMediaUri(id: String): Uri =
            when {
                id.startsWith("/") -> Uri.fromFile(File(id))
                id.startsWith("content%3A", true) || id.startsWith("file%3A", true) -> Uri.parse(Uri.decode(id))
                else -> Uri.parse(id)
            }

        internal fun unwrapLocalUriStringFromYouTubeScheme(uriString: String): String? {
            if (!uriString.startsWith("youtube://", ignoreCase = true)) return null
            var raw = uriString.substring("youtube://".length)
            if (raw.startsWith("content%3A%2F%2F", ignoreCase = true)) {
                raw = "content://" + raw.substring("content%3A%2F%2F".length)
            } else if (raw.startsWith("file%3A%2F%2F", ignoreCase = true)) {
                raw = "file://" + raw.substring("file%3A%2F%2F".length)
            }
            if (!isLocalMediaId(raw)) return null
            return raw.replace(Regex("[?&](n|a|d|m|direct|fallback|q|manifest_reopen)=.*$"), "")
        }

        fun unwrapLocalUriFromYouTubeScheme(uri: Uri): Uri? {
            if (uri.scheme != "youtube") return null
            val clean = unwrapLocalUriStringFromYouTubeScheme(uri.toString()) ?: return null
            return toLocalMediaUri(clean)
        }
    }

    init {
        SourceResolver.init(userPreferencesManager)
        SourceRegistry.init(userPreferencesManager)
        YouTubeInnertubeResolver.networkScopeProvider = {
            com.varun.obsidian.core.network.AndroidNetworkKey.current()
                .takeIf { it != com.varun.obsidian.core.network.AndroidNetworkKey.UNKNOWN }
                ?: currentActiveNetworkHandle()?.toString()
                ?: "default"
        }
        if (userAccountManager != null) {
            YouTubeInnertubeResolver.sessionProvider = {
                userAccountManager.toInnertubeAuthSession()?.copy(
                    onCookieRejected = { sourceKey, cookie ->
                        val activeCookie = userAccountManager.getActiveCookie()
                        if (activeCookie != null && cookie == activeCookie) {
                            userAccountManager.recordCookieRejected(sourceKey, activeCookie)
                        }
                        userAccountManager.needsRelogin.value
                    },
                    onCookieAccepted = { cookie ->
                        userAccountManager.recordCookieAccepted(cookie)
                    },
                )
            }
            userAccountManager.addSessionChangeListener { onSessionChanged() }
        }
    }

    private val extractionGate = Mutex()

    internal data class ResolvedYouTubeStream(
        val url: String,
        val format: StreamFormat,
        val headers: Map<String, String> = emptyMap(),
        val isHls: Boolean = false
    )

    private data class CachedStream(
        val candidates: List<ResolvedYouTubeStream>,
        val quality: com.varun.obsidian.core.settings.AudioQuality,
        val timestampMs: Long,
        val networkHandle: Long? = null,
    )

    private val streamUrlCache = com.varun.obsidian.core.playback.boundedLruMap<String, CachedStream>(MAX_STREAM_URL_CACHE)
    private val failedStreamUrls = com.varun.obsidian.core.playback.boundedLruMap<String, MutableSet<String>>(MAX_FAILURE_TRACK_CACHE)
    private val demotedFormats = com.varun.obsidian.core.playback.boundedLruMap<String, MutableSet<String>>(MAX_FAILURE_TRACK_CACHE)
    private val demotedClients = com.varun.obsidian.core.playback.boundedLruMap<String, MutableSet<String>>(MAX_FAILURE_TRACK_CACHE)
    private val blockedTracks = com.varun.obsidian.core.playback.boundedLruMap<String, Pair<StreamFailureReason, Long>>(MAX_TARGET_CACHE)
    private val targetCache = com.varun.obsidian.core.playback.boundedLruMap<String, TrackMatcher.Target>(MAX_TARGET_CACHE)
    private val lastUpgradeServeLogs = com.varun.obsidian.core.playback.boundedLruMap<String, Pair<String, Long>>(MAX_FAILURE_TRACK_CACHE)
    private val inFlight = ConcurrentHashMap<String, Deferred<List<ResolvedYouTubeStream>>>()
    private val prewarmGate = Mutex()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    internal object SelectionHelper {
        internal const val STREAM_URL_MAX_AGE_MS = 4 * 3600 * 1000L
        internal const val ALTERNATIVE_URL_MAX_AGE_MS = 15 * 60 * 1000L
        internal const val EXPIRY_SAFETY_BUFFER_MS = 120_000L
        private val URL_EXPIRE_PARAM_REGEX = Regex(
            """(?:[?&](?:expire|expires)=|/expire/)(\d+)""",
            RegexOption.IGNORE_CASE,
        )

        internal fun extractUrlExpiryMs(url: String): Long? {
            val raw = URL_EXPIRE_PARAM_REGEX.find(url)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: return null
            if (raw < 1_000_000_000L) return null
            return if (raw >= 1_000_000_000_000L) raw else raw * 1000L
        }

        internal fun isStreamUrlStale(
            url: String,
            cachedAtMs: Long,
            nowMs: Long = System.currentTimeMillis(),
            maxAgeMs: Long = STREAM_URL_MAX_AGE_MS,
            expiryBufferMs: Long = EXPIRY_SAFETY_BUFFER_MS,
        ): Boolean {
            if (cachedAtMs <= 0L || nowMs - cachedAtMs >= maxAgeMs) return true
            val urlExpiryMs = extractUrlExpiryMs(url)
            if (urlExpiryMs != null && nowMs >= (urlExpiryMs - expiryBufferMs)) return true
            return false
        }

        internal fun hasNetworkChanged(cachedHandle: Long?, currentHandle: Long?): Boolean =
            cachedHandle != null && currentHandle != null && cachedHandle != currentHandle

        internal fun formatKey(candidate: ResolvedYouTubeStream): String =
            if (candidate.isHls) "hls" else candidate.format.codec.orEmpty().lowercase()

        internal fun extractClientTag(url: String): String? =
            YouTubeInnertubeResolver.clientTagOfStreamUrl(url)

        internal fun inferFormatKeyFromUrl(url: String): String? {
            val lower = url.lowercase()
            return when {
                lower.contains(".m3u8") || lower.contains("/hls") -> "hls"
                lower.contains("mime=audio%2fwebm") || lower.contains("mime=audio/webm") ||
                    lower.contains("itag=249") || lower.contains("itag=250") || lower.contains("itag=251") ||
                    lower.contains("opus") -> "opus"
                lower.contains("mime=audio%2fmp4") || lower.contains("mime=audio/mp4") ||
                    lower.contains("itag=139") || lower.contains("itag=140") || lower.contains("itag=141") ||
                    lower.contains("m4a") -> "m4a"
                else -> null
            }
        }

        internal fun isClientDemoted(clientTag: String?, demotedClientTags: Set<String>): Boolean =
            clientTag != null && demotedClientTags.contains(clientTag)

        internal fun previewOrder(
            candidates: List<ResolvedYouTubeStream>, cap: Int?,
        ): List<ResolvedYouTubeStream> {
            if (cap == null) return candidates
            // Prefer a full-band audio rendition. Leave unknown formats and manifests
            // available for the existing expiry, failed URL and codec checks.
            val audio = candidates.filter { !it.isHls && (it.format.kbps ?: 0) > 0 }
            val preferred = if (cap <= 96) {
                audio.filter { it.format.kbps!! in 48..cap }.minByOrNull { it.format.kbps!! }
            } else audio.filter { it.format.kbps!! <= cap }.maxByOrNull { it.format.kbps!! }
            val first = preferred ?: audio.minByOrNull { it.format.kbps!! } ?: return candidates
            return listOf(first) + candidates.filterNot { it === first }
        }

        fun selectCandidate(
            candidates: List<ResolvedYouTubeStream>,
            failedUrls: Set<String>,
            demotedFormatKeys: Set<String> = emptySet(),
            demotedClientTags: Set<String> = emptySet(),
            cachedAtMs: Long? = null,
            nowMs: Long = System.currentTimeMillis(),
            requireNonDemotedClient: Boolean = false,
        ): ResolvedYouTubeStream? {
            val available = candidates.filter { cand ->
                cand.url !in failedUrls &&
                    !isStreamUrlStale(cand.url, cachedAtMs ?: nowMs, nowMs)
            }
            if (available.isEmpty()) return null
            if (demotedFormatKeys.isEmpty() && demotedClientTags.isEmpty()) return available.first()
            return available.firstOrNull {
                !isClientDemoted(extractClientTag(it.url), demotedClientTags) && formatKey(it) !in demotedFormatKeys
            }
                ?: available.firstOrNull { !isClientDemoted(extractClientTag(it.url), demotedClientTags) }
                ?: if (requireNonDemotedClient && demotedClientTags.isNotEmpty()) {
                    null
                } else {
                    available.firstOrNull { formatKey(it) !in demotedFormatKeys }
                        ?: available.first()
                }
        }
    }

    @Volatile
    private var lastBlockedNetworkHandle: Long? = null

    @Volatile
    private var lastObservedNetworkHandle: Long? = null

    /**
     * Clears route-scoped playback cooldowns and IP-bound cached stream URLs
     * when the active network or VPN route changes.
     */
    fun onNetworkRouteChanged() {
        val currentHandle = currentActiveNetworkHandle()
        if (currentHandle != null) {
            lastObservedNetworkHandle = currentHandle
            lastBlockedNetworkHandle = currentHandle
        }
        lastNetworkFailureAtMs = 0L
        blockedTracks.entries.removeIf { (_, entry) ->
            val r = entry.first
            r == StreamFailureReason.BOT_VERIFICATION ||
                r == StreamFailureReason.RATE_LIMITED ||
                r == StreamFailureReason.EXTRACT_COOLDOWN ||
                r == StreamFailureReason.OFFLINE ||
                r == StreamFailureReason.NETWORK_TIMEOUT
        }
        streamUrlCache.clear()
        synchronized(failedStreamUrls) { failedStreamUrls.clear() }
        demotedFormats.clear()
        demotedClients.clear()
        StreamChoice.clear()
    }

    private fun clearTemporaryCooldownsIfNetworkChanged() {
        val currentHandle = currentActiveNetworkHandle() ?: return
        val prevObserved = lastObservedNetworkHandle
        val previousHandle = lastBlockedNetworkHandle
        if (prevObserved == null) {
            lastObservedNetworkHandle = currentHandle
        }
        val routeSwitched = (prevObserved != null && prevObserved != currentHandle) ||
            (previousHandle != null && previousHandle != currentHandle)
        if (!routeSwitched) return
        lastObservedNetworkHandle = currentHandle
        lastBlockedNetworkHandle = currentHandle
        if (!com.varun.obsidian.core.network.AndroidNetworkKey.dispatchRouteChanged()) {
            com.varun.obsidian.core.network.ObsidianDns.clearCache()
            com.varun.obsidian.core.network.NetworkModule.evictAllConnectionPools()
            YouTubeInnertubeResolver.onNetworkChanged()
            onNetworkRouteChanged()
        }
    }

    @Volatile
    private var lastNetworkFailureAtMs: Long = 0L

    fun isNetworkFailureCooldownActive(nowMs: Long = System.currentTimeMillis()): Boolean {
        val last = lastNetworkFailureAtMs
        return last > 0L && nowMs - last in 0 until NETWORK_FAILURE_PREWARM_PAUSE_MS
    }

    fun isBackgroundResolvePaused(): Boolean {
        clearTemporaryCooldownsIfNetworkChanged()
        return isNetworkFailureCooldownActive() || YouTubeInnertubeResolver.isPlaybackRequestRateLimited()
    }

    fun userMessageFor(reason: StreamFailureReason, videoId: String? = null): String {
        val waitMs = when (reason) {
            StreamFailureReason.RATE_LIMITED -> YouTubeInnertubeResolver.remainingPlaybackRateLimitMs()
            StreamFailureReason.BOT_VERIFICATION -> videoId?.let { blockedTracks[it] }
                ?.takeIf { it.first == reason }
                ?.let { (it.second + failureBlockTtlMs(reason) - System.currentTimeMillis()).coerceAtLeast(0L) } ?: 0L
            else -> 0L
        }
        return formatUserMessageFor(
            reason = reason,
            isSignedIn = userAccountManager?.isLoggedIn == true,
            needsRelogin = userAccountManager?.needsRelogin?.value == true,
            remainingWaitMs = waitMs,
        )
    }

    fun activeFailureReason(videoId: String): StreamFailureReason? {
        val local = isLocalMediaId(videoId)
        if (!local && !isValidYouTubeVideoId(videoId)) return StreamFailureReason.INVALID_ID
        if (!local) clearTemporaryCooldownsIfNetworkChanged()
        val entry = blockedTracks[videoId]
        if (entry != null) {
            val (reason, recordedAtMs) = entry
            if (System.currentTimeMillis() - recordedAtMs in 0 until failureBlockTtlMs(reason)) {
                return reason
            }
            blockedTracks.remove(videoId, entry)
        }
        return if (!local && YouTubeInnertubeResolver.isPlaybackRequestRateLimited()) {
            StreamFailureReason.RATE_LIMITED
        } else null
    }

    private fun recordTrackBlocked(videoId: String, reason: StreamFailureReason) {
        lastBlockedNetworkHandle = currentActiveNetworkHandle() ?: lastBlockedNetworkHandle
        blockedTracks[videoId] = reason to System.currentTimeMillis()
    }

    fun prewarm(videoId: String, target: TrackMatcher.Target? = null) {
        if (!isValidYouTubeVideoId(videoId)) return
        target?.let { targetCache[videoId] = it }
        if (isBackgroundResolvePaused() || activeFailureReason(videoId) != null) return
        if (inFlight.containsKey(videoId)) return
        val currentQuality = userPreferencesManager.effectiveAudioQuality
        val cached = streamUrlCache[videoId]
        val nowMs = System.currentTimeMillis()
        val netChanged = SelectionHelper.hasNetworkChanged(cached?.networkHandle, currentActiveNetworkHandle())
        if (cached != null &&
            !netChanged &&
            cached.quality == currentQuality &&
            SelectionHelper.selectCandidate(cached.candidates, failedStreamUrls[videoId] ?: emptySet(), cachedAtMs = cached.timestampMs, nowMs = nowMs) != null
        ) {
            return
        }

        if (!prewarmGate.tryLock()) return
        cleanupScope.launch {
            try {
                if (!isNetworkConnected()) return@launch
                resolveStreamUrl(videoId, isUserInitiated = false)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                ObsidianLog.w(TAG, "Prewarm failed for track: ${ObsidianLog.describe(e)}")
            } finally {
                prewarmGate.unlock()
            }
        }
    }

    suspend fun getStreamUrl(videoId: String, target: TrackMatcher.Target? = null): String? =
        getStream(videoId, target)?.url

    suspend fun getStream(
        videoId: String,
        target: TrackMatcher.Target? = null,
        forceLossless: Boolean = false,
        downloadQuality: DownloadQuality? = null,
        preferLocalDownload: Boolean = false,
        isUserInitiated: Boolean = true,
        previewMaxKbps: Int? = null,
    ): SourceStream? = withContext(Dispatchers.IO) {
        target?.let { targetCache[videoId] = it }
        clearTemporaryCooldownsIfNetworkChanged()
        ObsidianLog.d(TAG, "getStream videoId=$videoId preference=${userPreferencesManager.musicQuality} downloadQuality=$downloadQuality preferLocalDownload=$preferLocalDownload")

        val localId = isLocalMediaId(videoId)
        val networkConnected = !localId && isNetworkConnected()

        // 1. Local downloaded file — only when explicitly launched from a Download folder
        // (preferLocalDownload = true). Home/Search taps always fetch and stream online.
        if (preferLocalDownload && downloadQuality == null && !forceLossless && !localId) {
            try {
                val download = downloadRepository.getDownloadSync(videoId)
                if (download != null && download.status == DownloadState.COMPLETED.name && !download.localFilePath.isNullOrBlank()) {
                    val resolvedLocalUri = downloadRepository.resolveValidLocalUri(download.localFilePath)
                    if (resolvedLocalUri != null) {
                        buildLocalSourceStream(videoId, resolvedLocalUri)?.let { return@withContext it }
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                ObsidianLog.w(TAG, "Download lookup failed: ${ObsidianLog.describe(e)}")
            }
        }

        if (localId) {
            if (activeFailureReason(videoId) == StreamFailureReason.LOCAL_UNAVAILABLE) return@withContext null
            val uri = downloadRepository.resolveValidLocalUri(toLocalMediaUri(videoId).toString())
            if (uri == null) {
                markLocalFileUnplayable(videoId)
                return@withContext null
            }
            return@withContext buildLocalSourceStream(videoId, uri)
        }

        // Fast-fail if device is offline and track is not downloaded, allowing a brief grace wait
        // for momentary VPN / Wi-Fi↔cellular handovers on user-initiated playback.
        if (!networkConnected) {
            val recovered = isUserInitiated && downloadQuality == null && awaitNetworkDuringHandover()
            if (!recovered) {
                ObsidianLog.d(TAG, "Device is offline and track $videoId is not downloaded. Skipping remote extraction.")
                return@withContext null
            }
        }

        if (!isValidYouTubeVideoId(videoId)) return@withContext null

        // A preview can request a smaller rendition without changing playback settings
        // or reordering the full-track cache shared by other screens.
        val previewCap = previewMaxKbps?.let {
            if (userPreferencesManager.effectiveAudioQuality == com.varun.obsidian.core.settings.AudioQuality.LOW)
                minOf(it, 96) else it
        }
        val wantsLossless = if (previewCap != null) false else if (downloadQuality != null) {
            downloadQuality.keepsLossless
        } else {
            forceLossless ||
                userPreferencesManager.effectiveAudioQuality.isLossless ||
                MusicQuality.isLossless(userPreferencesManager.musicQuality)
        }
        val wantsLosslessOrManual = wantsLossless || (previewCap == null && downloadQuality == null && QualityUpgrade.isHandAsked(videoId))
        val wantsAtmos = previewCap == null && downloadQuality == null && userPreferencesManager.dolbyAtmos

        // 2. Shelved/Upgraded stream check (only when Lossless, Dolby Atmos, or manual user upgrade is desired)
        if ((wantsLosslessOrManual || wantsAtmos) && target?.isDirectYouTube != true && downloadQuality != DownloadQuality.STANDARD) {
            QualityUpgrade.forcedStream(videoId)?.takeUnless {
                it.url in failedStreamUrls[videoId].orEmpty() ||
                    SelectionHelper.isStreamUrlStale(it.url, System.currentTimeMillis()) ||
                    (downloadQuality != null && StreamContainer.isManifest(it.url)) ||
                    (!wantsLosslessOrManual && !it.format.isDolbyAtmos) ||
                    (!wantsAtmos && it.format.isDolbyAtmos)
            }?.let { upgraded ->
                val now = System.currentTimeMillis()
                val prev = lastUpgradeServeLogs[videoId]
                if (shouldLogUpgradeServe(prev?.first, prev?.second, upgraded.url, now)) {
                    lastUpgradeServeLogs[videoId] = upgraded.url to now
                    ObsidianLog.i(TAG, "UPGRADE_SERVE videoId=$videoId format=${upgraded.format.summary}")
                }
                // Do NOT publish Lossless/Hi-Res telemetry while CrossfadeEngine is still auditioning
                // on standbyPlayer; ObsidianPlaybackService commits NerdStats & audioQualityStore only
                // once the swap actually succeeds.
                if (!QualityUpgrade.isAuditioning(videoId)) {
                    if (downloadQuality == null) {
                        QualityUpgrade.markServedDirectly(videoId, upgraded)
                    }
                    val sourceName = upgraded.sourceConfigId?.let { SourceRegistry.config(it)?.displayName } ?: "Source Upgrade"
                    NerdStats.onSourceStream(videoId, upgraded.format, sourceName)
                    StreamContainer.recordAlternative(videoId, true)
                    if (upgraded.format.isLossless == true) {
                        audioQualityStore.publish(
                            videoId,
                            AudioQuality.flac(upgraded.format.bitDepth ?: 16, upgraded.format.sampleRateHz ?: 44100, upgraded.format.channels ?: 2, sourceName)
                        )
                    } else {
                        audioQualityStore.clear(videoId)
                    }
                }
                return@withContext upgraded
            }
        }

        val canUpgrade = previewCap == null && shouldTriggerPlaybackUpgrade(
            downloadQuality = downloadQuality,
            wantsLossless = wantsLossless,
            isDirectYouTube = target?.isDirectYouTube,
            canSubstitute = SourceResolver.canSubstituteForYouTube(),
            wantsAtmos = wantsAtmos,
        ) && !StreamChoice.substitutesRefused(videoId)

        val syncRequest = syncSubstituteRequest(
            downloadQuality = downloadQuality,
            forceLossless = forceLossless,
            dolbyAtmos = userPreferencesManager.dolbyAtmos,
        )
        val substituteRequest = previewCap?.let { com.varun.obsidian.core.sources.StreamRequest.Capped(it) }
            ?: syncRequest ?: SourceResolver.requestForNow()
        val resolveTimeoutMs = syncResolveTimeoutMs(downloadQuality, forceLossless)

        val isForDownload = downloadQuality != null
        val heldByYouTubeCache = downloadQuality == null && AudioCache.heldByYouTube(videoId)

        // 2b. Continuation pin: keep reading from the same source that owns this track's active entry.
        if (downloadQuality == null && previewCap == null && target?.isDirectYouTube != true && !forceLossless) {
            StreamChoice.of(videoId)?.takeUnless {
                it.url in failedStreamUrls[videoId].orEmpty() ||
                    SelectionHelper.isStreamUrlStale(it.url, System.currentTimeMillis()) ||
                    (StreamChoice.isSubstitute(videoId) && (StreamChoice.substitutesRefused(videoId) || heldByYouTubeCache))
            }?.let { pinned ->
                val isSub = StreamChoice.isSubstitute(videoId)
                val sourceName = pinned.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
                    ?: if (isSub) "Source" else "YouTube Music"
                if (pinned.format != StreamFormat()) {
                    NerdStats.onSourceStream(videoId, pinned.format, sourceName)
                }
                NerdStats.recordSource(videoId, sourceName)
                StreamContainer.recordAlternative(videoId, isSub)
                return@withContext pinned
            }
        }

        // 3. Start YouTube playback first on live playback (do NOT block active start on a parallel
        //    Lossless/addon lookup). ObsidianPlaybackService triggers the Lossless upgrade cleanly
        //    in the background once isPlaying && !isBuffering.

        // Metadata and playback share one resolution, including a failed attempt.
        // Live playback always starts YouTube first and lets ObsidianPlaybackService upgrade
        // cleanly after playback starts; only downloads substitute synchronously up front.
        var metadataStream: ResolvedYouTubeStream? = null
        var resolvedForMetadata = false
        if (isForDownload && target?.isDirectYouTube != true && syncRequest != null && SourceResolver.canSubstituteForYouTube(forDownload = true)) {
            if (target == null && targetCache[videoId] == null) {
                resolvedForMetadata = true
                metadataStream = resolveStreamUrl(videoId, downloadQuality, previewCap, isUserInitiated)
            }
            val resolvedTarget = target?.copy(durationSec = target.durationSec ?: targetCache[videoId]?.durationSec)
                ?: targetCache[videoId]
            if (resolvedTarget != null) {
                var substituted = withTimeoutOrNull(resolveTimeoutMs) {
                    SourceResolver.substituteForYouTube(
                        resolvedTarget,
                        request = substituteRequest,
                        forDownload = isForDownload,
                        rejectManifests = isForDownload,
                    )
                }
                if (substituted == null) {
                    val bestRequest = syncFallbackBestRequest(
                        downloadQuality = downloadQuality,
                        initialRequest = syncRequest,
                        dolbyAtmos = userPreferencesManager.dolbyAtmos,
                    )
                    if (bestRequest != null) {
                        substituted = withTimeoutOrNull(minOf(4_000L, resolveTimeoutMs)) {
                            SourceResolver.substituteForYouTube(
                                resolvedTarget,
                                request = bestRequest,
                                forDownload = isForDownload,
                                rejectManifests = isForDownload,
                            )
                        }
                    }
                }
                if (substituted != null) {
                    val sourceName = substituted.sourceConfigId?.let { SourceRegistry.config(it)?.displayName } ?: "Source"
                    NerdStats.onSourceStream(videoId, substituted.format, sourceName)
                    StreamContainer.recordAlternative(videoId, true)
                    if (substituted.format.isLossless == true) {
                        audioQualityStore.publish(
                            videoId,
                            AudioQuality.flac(substituted.format.bitDepth ?: 16, substituted.format.sampleRateHz ?: 44100, substituted.format.channels ?: 2, sourceName)
                        )
                    } else {
                        audioQualityStore.clear(videoId)
                        if (canUpgrade) {
                            QualityUpgrade.settledForLess(videoId, resolvedTarget, substituted.format, substituted.sourceConfigId)
                        }
                    }
                    return@withContext substituted
                } else if (downloadQuality != null) {
                    ObsidianLog.w(TAG, "Lossless/addon substitution timed out or returned null for $videoId within ${resolveTimeoutMs}ms; falling back")
                }
            }
        }

        // 4. Cached native YouTube stream URL (crackle-free Opus/AAC)
        if (downloadQuality == null) {
            val currentQuality = userPreferencesManager.effectiveAudioQuality
            val cached = streamUrlCache[videoId]
            if (cached != null) {
                val nowMs = System.currentTimeMillis()
                val netChanged = SelectionHelper.hasNetworkChanged(cached.networkHandle, currentActiveNetworkHandle())
                val matchesQuality = cached.quality == currentQuality
                val failedForTrack = failedStreamUrls[videoId] ?: emptySet()
                val demotedForTrack = demotedFormats[videoId] ?: emptySet()
                val demotedClientForTrack = demotedClients[videoId] ?: emptySet()
                val candidate = if (!netChanged && matchesQuality) {
                    SelectionHelper.selectCandidate(
                        candidates = SelectionHelper.previewOrder(cached.candidates, previewCap),
                        failedUrls = failedForTrack,
                        demotedFormatKeys = demotedForTrack,
                        demotedClientTags = demotedClientForTrack,
                        cachedAtMs = cached.timestampMs,
                        nowMs = nowMs,
                        requireNonDemotedClient = demotedClientForTrack.isNotEmpty(),
                    )
                } else {
                    if (netChanged) streamUrlCache.remove(videoId, cached)
                    null
                }
                if (candidate != null) {
                    val cachedUrl = candidate.url
                    val cachedFormat = candidate.format
                    if (candidate.isHls) {
                        StreamContainer.declare(cachedUrl, "hls")
                    }
                    logQualitySource(videoId, "cached_stream_url", sourceCodecOf(cachedUrl), null)
                    NerdStats.recordSource(videoId, "YouTube Music")
                    NerdStats.onSourceStream(videoId, cachedFormat, "YouTube Music")
                    StreamContainer.recordAlternative(videoId, false)
                    val ytStream = SourceStream(
                        url = cachedUrl,
                        format = cachedFormat,
                        headers = candidate.headers
                    )
                    StreamChoice.remember(videoId, ytStream, substituted = false)
                    audioQualityStore.clear(videoId)
                    return@withContext ytStream
                } else {
                    streamUrlCache.remove(videoId, cached)
                }
            }
        }

        val resolved = if (resolvedForMetadata) metadataStream
            else resolveStreamUrl(videoId, downloadQuality, previewCap, isUserInitiated)
        if (resolved == null) {
            // If YouTube rejected playback (e.g. Music Premium / private / bot / unavailable) and a non-YouTube
            // catalog (JioSaavn / addon) is configured, attempt metadata-based fallback when target is known.
            val reasonAfter = activeFailureReason(videoId)
            val fallbackTarget = target ?: targetCache[videoId]
            if (fallbackTarget != null &&
                fallbackTarget.title.isNotBlank() &&
                fallbackTarget.isDirectYouTube != true &&
                downloadQuality != DownloadQuality.STANDARD &&
                !fallbackTarget.isVideo &&
                fallbackTarget.artist.isNotBlank() &&
                (reasonAfter == null || reasonAfter.allowsAlternative) &&
                SourceResolver.canSubstituteForYouTube(forDownload = isForDownload)
            ) {
                val substituted = withTimeoutOrNull(resolveTimeoutMs) {
                    SourceResolver.substituteForYouTube(
                        fallbackTarget,
                        request = substituteRequest,
                        forDownload = isForDownload,
                        rejectManifests = isForDownload,
                    )
                }
                if (substituted != null) {
                    val sourceName = substituted.sourceConfigId?.let { SourceRegistry.config(it)?.displayName } ?: "Source"
                    NerdStats.onSourceStream(videoId, substituted.format, sourceName)
                    StreamContainer.recordAlternative(videoId, true)
                    if (downloadQuality == null && previewCap == null) {
                        StreamChoice.remember(videoId, substituted, substituted = true)
                    }
                    if (substituted.format.isLossless == true) {
                        audioQualityStore.publish(
                            videoId,
                            AudioQuality.flac(substituted.format.bitDepth ?: 16, substituted.format.sampleRateHz ?: 44100, substituted.format.channels ?: 2, sourceName)
                        )
                    } else {
                        audioQualityStore.clear(videoId)
                    }
                    return@withContext substituted
                }
            }
            return@withContext null
        }
        if (resolved.isHls) {
            StreamContainer.declare(resolved.url, "hls")
        }
        logQualitySource(videoId, "remote_stream", sourceCodecOf(resolved.url), null)
        NerdStats.recordSource(videoId, "YouTube Music")
        NerdStats.onSourceStream(videoId, resolved.format, "YouTube Music")
        StreamContainer.recordAlternative(videoId, false)
        val ytStream = SourceStream(
            url = resolved.url,
            format = resolved.format,
            headers = resolved.headers
        )
        if (downloadQuality == null && previewCap == null) {
            StreamChoice.remember(videoId, ytStream, substituted = false)
        }
        audioQualityStore.clear(videoId)
        lastNetworkFailureAtMs = 0L

        ytStream
    }

    private fun logQualitySource(videoId: String, source: String, codec: String?, extra: String?) {
        ObsidianLog.d(
            TAG,
            "[QualityTrace] mediaId=$videoId served=$source codec=${codec ?: "unknown"} " +
                "preference=${userPreferencesManager.musicQuality}" + (extra?.let { " $it" } ?: "")
        )
    }

    private fun sourceCodecOf(url: String): String = when {
        url.contains("opus", ignoreCase = true) || url.contains("webm", ignoreCase = true) -> "Opus/WebM audio"
        url.contains("mp4", ignoreCase = true) || url.contains("m4a", ignoreCase = true) -> "AAC/MP4 audio"
        url.startsWith("file:") -> "Local file"
        else -> "stream"
    }

    private val userInFlightIds = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    /** Cancels in-flight user-initiated stream resolves for tracks superseded by [activeVideoId]. */
    fun cancelSupersededUserResolves(activeVideoId: String?) {
        val staleIds = userInFlightIds.filter { it != activeVideoId }
        for (id in staleIds) {
            userInFlightIds.remove(id)
            inFlight.remove(id)?.cancel()
            YouTubeInnertubeResolver.cancelResolve(id)
        }
    }

    private suspend fun resolveStreamUrl(
        videoId: String,
        downloadQuality: DownloadQuality? = null,
        previewCap: Int? = null,
        isUserInitiated: Boolean,
    ): ResolvedYouTubeStream? {
        if (activeFailureReason(videoId) != null) return null
        if (!isUserInitiated && isNetworkFailureCooldownActive() && !inFlight.containsKey(videoId)) return null
        val candidates = if (downloadQuality != null) {
            resolveOnceWithRetry(videoId, downloadQuality, isUserInitiated)
        } else {
            val created = cleanupScope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                val route = currentActiveNetworkHandle()
                val quality = userPreferencesManager.effectiveAudioQuality
                val timeoutMs = if (isUserInitiated) USER_RESOLVE_TIMEOUT_MS else PREWARM_TIMEOUT_MS
                val timedOutOrResult = withTimeoutOrNull(timeoutMs) {
                    resolveOnceWithRetry(videoId, null, isUserInitiated)
                }
                if (timedOutOrResult == null && isUserInitiated) {
                    lastNetworkFailureAtMs = System.currentTimeMillis()
                    recordTrackBlocked(videoId, StreamFailureReason.NETWORK_TIMEOUT)
                }
                val result = timedOutOrResult.orEmpty()
                if (SelectionHelper.hasNetworkChanged(route, currentActiveNetworkHandle())) return@async emptyList()
                if (result.isNotEmpty()) {
                    streamUrlCache[videoId] = CachedStream(result, quality, System.currentTimeMillis(), route)
                }
                result
            }
            val existing = inFlight.putIfAbsent(videoId, created)
            if (existing == null) {
                if (isUserInitiated) {
                    userInFlightIds.add(videoId)
                }
                // A canceled prewarm waiter must not evict a resolution still needed by playback.
                created.invokeOnCompletion {
                    if (inFlight.remove(videoId, created) && isUserInitiated) userInFlightIds.remove(videoId)
                }
                created.await()
            } else {
                created.cancel()
                existing.await()
            }
        }
        // Never fall back to the same rejected URL after all candidates failed.
        return SelectionHelper.selectCandidate(
            SelectionHelper.previewOrder(candidates, previewCap),
            failedStreamUrls[videoId].orEmpty(),
            demotedFormats[videoId].orEmpty(),
            demotedClients[videoId].orEmpty(),
        )
    }

    private suspend fun resolveOnceWithRetry(
        videoId: String,
        downloadQuality: DownloadQuality?,
        isUserInitiated: Boolean,
    ): List<ResolvedYouTubeStream> {
        var lastError: Exception? = null
        var innertubeBlockReason: StreamFailureReason? = null
        BasicDownloader.ensureInitialized(context.cacheDir.resolve("newpipe_cache"))
        val failedForTrack = failedStreamUrls[videoId] ?: emptySet()
        val preferMusicContainer = downloadQuality == DownloadQuality.STANDARD
        val resolveContext = currentCoroutineContext()
        val innertube = YouTubeInnertubeResolver.resolve(
            videoId, preferMusicContainer, userPreferencesManager.region,
            isActive = { resolveContext.isActive },
        )
        resolveContext.ensureActive()
        if (innertube != null) {
            if (innertube.title.isNotBlank()) {
                targetCache[videoId] = TrackMatcher.Target(
                    title = innertube.title,
                    artist = innertube.artist,
                    durationSec = innertube.durationSec
                )
            }
            if (innertube.candidates.isEmpty()) {
                val reason = classifyPlayability(innertube.blockedStatus, innertube.blockedReason)
                if (reason != null) {
                    if (reason == StreamFailureReason.BOT_VERIFICATION && isUserInitiated) {
                        // Allow the BravePipe/NewPipe watch-page fallback to try once before reporting bot-verification.
                        innertubeBlockReason = reason
                        lastError = NonRetryableStreamException(
                            reason = reason,
                            message = innertube.blockedReason ?: userMessageFor(reason),
                        )
                    } else {
                        // 429 already has a provider deadline. A second timer would prolong it.
                        if (reason != StreamFailureReason.RATE_LIMITED) recordTrackBlocked(videoId, reason)
                        return emptyList()
                    }
                }
            }
            val firstVerified = innertube.candidates.firstOrNull()
            val directAudio = innertube.candidates.filter { !it.isHls }
            val hlsStreams = innertube.candidates.filter { it.isHls }
            val preferredFirst = if (firstVerified?.isHls == true) {
                null
            } else if (downloadQuality != null) {
                selectStreamForDownloadQuality(
                    streams = directAudio,
                    downloadQuality = downloadQuality,
                    isMusicContainer = { it.format.codec == "m4a" || it.format.codec == "flac" },
                    rawBitrateOf = { it.bitrateBps },
                )
            } else {
                selectStreamForPlaybackQuality(
                    streamsDescending = directAudio,
                    quality = userPreferencesManager.effectiveAudioQuality,
                    rawBitrateOf = { it.bitrateBps },
                    sampleRateHzOf = { it.format.sampleRateHz },
                ) ?: directAudio.firstOrNull()
            }
            val orderedInnertube = buildList {
                if (firstVerified?.isHls == true) {
                    hlsStreams.forEach { hls ->
                        StreamContainer.declare(hls.url, "hls")
                        add(
                            ResolvedYouTubeStream(
                                url = hls.url,
                                format = hls.format,
                                headers = hls.headers,
                                isHls = true
                            )
                        )
                    }
                    directAudio.forEach { cand ->
                        add(
                            ResolvedYouTubeStream(
                                url = cand.url,
                                format = cand.format,
                                headers = cand.headers,
                                isHls = false
                            )
                        )
                    }
                } else {
                    if (preferredFirst != null) {
                        add(
                            ResolvedYouTubeStream(
                                url = preferredFirst.url,
                                format = preferredFirst.format,
                                headers = preferredFirst.headers,
                                isHls = false
                            )
                        )
                    }
                    directAudio.forEach { cand ->
                        if (cand !== preferredFirst) {
                            add(
                                ResolvedYouTubeStream(
                                    url = cand.url,
                                    format = cand.format,
                                    headers = cand.headers,
                                    isHls = false
                                )
                            )
                        }
                    }
                    hlsStreams.forEach { hls ->
                        StreamContainer.declare(hls.url, "hls")
                        add(
                            ResolvedYouTubeStream(
                                url = hls.url,
                                format = hls.format,
                                headers = hls.headers,
                                isHls = true
                            )
                        )
                    }
                }
            }
            if (orderedInnertube.any { it.url !in failedForTrack }) return orderedInnertube
        }

        // Only an inconclusive player response can reach the watch-page fallback.
        val maxNewPipeAttempts = if (isUserInitiated) MAX_NEWPIPE_FALLBACK_ATTEMPTS else 1
        for (attempt in 0 until maxNewPipeAttempts) {
            resolveContext.ensureActive()
            if (YouTubeInnertubeResolver.isPlaybackRequestRateLimited()) {
                return emptyList()
            }
            try {
                val extractedData = extractionGate.withLock {
                    if (YouTubeInnertubeResolver.isPlaybackRequestRateLimited()) {
                        return emptyList()
                    }
                    val extractor = ServiceList.YouTube.getStreamExtractor(
                        "https://www.youtube.com/watch?v=$videoId"
                    )
                    extractor.fetchPage()
                    val audioOnly = extractor.audioStreams.filter {
                        !it.content.isNullOrBlank() &&
                            it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP
                    }
                    val muxedOnly = if (audioOnly.isEmpty()) {
                        runCatching {
                            extractor.videoStreams.filter { it.isVideoOnly == false && !it.content.isNullOrBlank() }
                        }.getOrDefault(emptyList())
                    } else {
                        emptyList()
                    }
                    val hls = runCatching { extractor.hlsUrl }.getOrNull()?.takeIf { it.isNotBlank() }
                    val dur = runCatching { extractor.length.toInt() }.getOrNull()?.takeIf { it > 0 }
                    val name = extractor.name.orEmpty()
                    val uploader = extractor.uploaderName.orEmpty()
                    ExtractionSnapshot(name, uploader, dur, audioOnly, muxedOnly, hls)
                }
                resolveContext.ensureActive()
                val durationSec = extractedData.durationSec
                targetCache[videoId] = TrackMatcher.Target(
                    title = extractedData.title,
                    artist = extractedData.artist,
                    durationSec = durationSec
                )

                val isNewPipeMusicContainer = { stream: org.schabi.newpipe.extractor.stream.AudioStream ->
                    val codec = stream.codec.orEmpty()
                    val fmt = stream.format?.name.orEmpty()
                    val mime = stream.format?.mimeType.orEmpty()
                    codec.contains("mp4a", ignoreCase = true) ||
                        codec.contains("aac", ignoreCase = true) ||
                        fmt.contains("M4A", ignoreCase = true) ||
                        fmt.contains("MP4", ignoreCase = true) ||
                        mime.contains("mp4", ignoreCase = true)
                }
                val sortedStreams = extractedData.audioStreams.sortedWith(
                    compareByDescending<org.schabi.newpipe.extractor.stream.AudioStream> {
                        preferMusicContainer && isNewPipeMusicContainer(it)
                    }
                        .thenByDescending { normalizeBitrateBps(it.averageBitrate.takeIf { avg -> avg > 0 } ?: it.bitrate) }
                        .thenByDescending {
                            !preferMusicContainer && (
                                it.codec?.contains("opus", ignoreCase = true) == true ||
                                    it.format?.name?.contains("OPUS", ignoreCase = true) == true
                                )
                        }
                )
                val primaryAudio = if (downloadQuality != null) {
                    selectStreamForDownloadQuality(
                        streams = sortedStreams,
                        downloadQuality = downloadQuality,
                        isMusicContainer = isNewPipeMusicContainer,
                        rawBitrateOf = { it.averageBitrate.takeIf { avg -> avg > 0 } ?: it.bitrate },
                    )
                } else {
                    selectStreamForPlaybackQuality(
                        streamsDescending = sortedStreams,
                        quality = userPreferencesManager.effectiveAudioQuality,
                        rawBitrateOf = { it.averageBitrate.takeIf { avg -> avg > 0 } ?: it.bitrate },
                        sampleRateHzOf = { audio ->
                            if (audio.codec?.contains("opus", ignoreCase = true) == true ||
                                audio.format?.name?.contains("OPUS", ignoreCase = true) == true
                            ) 48_000 else null
                        },
                    )
                } ?: sortedStreams.firstOrNull()

                val orderedAudioStreams = buildList {
                    if (primaryAudio != null) add(primaryAudio)
                    sortedStreams.forEach { if (it !== primaryAudio) add(it) }
                }

                val muxedFallbacks = extractedData.videoStreams
                    .sortedWith(
                        compareBy<org.schabi.newpipe.extractor.stream.VideoStream> {
                            when {
                                it.resolution?.contains("360") == true -> 1
                                it.resolution?.contains("480") == true -> 2
                                it.resolution?.contains("720") == true -> 3
                                else -> 4
                            }
                        }
                    )

                val candidates = LinkedHashMap<String, ResolvedYouTubeStream>()
                orderedAudioStreams.forEach { audio ->
                    val url = audio.content ?: return@forEach
                    val clen = runCatching { Uri.parse(url).getQueryParameter("clen")?.toLongOrNull() }.getOrNull()
                    if (YouTubeInnertubeResolver.isStubContentLength(durationSec, clen)) return@forEach
                    val mime = audio.format?.mimeType.orEmpty()
                    val codecRaw = audio.codec.orEmpty()
                    val detectedCodec = when {
                        codecRaw.contains("flac", ignoreCase = true) || mime.contains("flac", ignoreCase = true) -> "flac"
                        codecRaw.contains("mp4a", ignoreCase = true) || codecRaw.contains("aac", ignoreCase = true) || mime.contains("mp4", ignoreCase = true) -> "m4a"
                        mime.contains("webm", ignoreCase = true) || codecRaw.contains("opus", ignoreCase = true) -> "opus"
                        else -> "m4a"
                    }
                    val rawBitrate = audio.averageBitrate.takeIf { it > 0 } ?: audio.bitrate.takeIf { it > 0 } ?: 160_000
                    val kbps = if (rawBitrate > 1000) rawBitrate / 1000 else rawBitrate
                    val knownSampleRateHz = if (detectedCodec == "opus") 48_000 else null
                    candidates.putIfAbsent(
                        url,
                        ResolvedYouTubeStream(
                            url = url,
                            format = StreamFormat(
                                codec = detectedCodec,
                                kbps = kbps,
                                sampleRateHz = knownSampleRateHz,
                                isLossless = detectedCodec == "flac",
                            ),
                            headers = YouTubeInnertubeResolver.clientHeadersForStreamUrl(url)
                        )
                    )
                }
                muxedFallbacks.forEach { video ->
                    val url = video.content ?: return@forEach
                    val clen = runCatching { Uri.parse(url).getQueryParameter("clen")?.toLongOrNull() }.getOrNull()
                    if (YouTubeInnertubeResolver.isStubContentLength(durationSec, clen)) return@forEach
                    val mime = video.format?.mimeType.orEmpty()
                    val detectedCodec = if (mime.contains("webm", ignoreCase = true)) "opus" else "m4a"
                    candidates.putIfAbsent(
                        url,
                        ResolvedYouTubeStream(
                            url = url,
                            format = StreamFormat(codec = detectedCodec, kbps = 128, isLossless = false),
                            headers = YouTubeInnertubeResolver.clientHeadersForStreamUrl(url)
                        )
                    )
                }
                val hlsFallback = extractedData.hlsUrl
                if (hlsFallback != null) {
                    StreamContainer.declare(hlsFallback, "hls")
                    candidates.putIfAbsent(
                        hlsFallback,
                        ResolvedYouTubeStream(
                            url = hlsFallback,
                            format = StreamFormat(codec = "m4a", kbps = 128, isLossless = false),
                            headers = YouTubeInnertubeResolver.clientHeadersForStreamUrl(hlsFallback),
                            isHls = true
                        )
                    )
                }

                if (candidates.isNotEmpty()) {
                    val verified = filterAndPrioritizeProbedCandidates(
                        videoId = videoId,
                        candidates = candidates.values.filter { it.url !in failedForTrack },
                    )
                    resolveContext.ensureActive()
                    if (YouTubeInnertubeResolver.isPlaybackRequestRateLimited()) return emptyList()
                    if (verified.isNotEmpty()) {
                        return verified
                    }
                }
                lastError = lastError ?: IllegalStateException("No usable audio stream in response for $videoId")
            } catch (e: LinkageError) {
                // Convert third-party extractor/Rhino linkage errors
                // into IOException so ExoPlayer's loader thread fails the track instead of crashing.
                val wrapped = java.io.IOException("Extractor cannot run on this device: $e", e)
                lastError = wrapped
                ObsidianLog.w(TAG, "Extractor linkage failure for $videoId: ${e.javaClass.name}: ${e.message}")
                break
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                resolveContext.ensureActive()
                lastError = e
                val reason = classifyYouTubeError(e)
                if (reason == StreamFailureReason.RATE_LIMITED) {
                    if (!YouTubeInnertubeResolver.isPlaybackRequestRateLimited()) {
                        val rejection = generateSequence<Throwable>(e) { it.cause }.take(8)
                            .filterIsInstance<BasicDownloader.RateLimitedException>().firstOrNull()
                        YouTubeInnertubeResolver.recordPlaybackRateLimit(rejection?.retryAfter)
                    }
                    return emptyList()
                }
                if (reason != null && (reason != StreamFailureReason.NETWORK_TIMEOUT || attempt + 1 == maxNewPipeAttempts)) {
                    if (isNetworkFailure(reason)) lastNetworkFailureAtMs = System.currentTimeMillis()
                    if (isPermanentYouTubeError(e) || attempt + 1 == maxNewPipeAttempts) {
                        recordTrackBlocked(videoId, innertubeBlockReason ?: reason)
                        return emptyList()
                    }
                }
            }
            if (attempt + 1 < maxNewPipeAttempts) {
                // Linear backoff: 1s, 2s.
                kotlinx.coroutines.delay(NEWPIPE_RETRY_DELAY_MS * (attempt + 1))
            }
        }
        lastError?.let { ObsidianLog.w(TAG, "Stream extraction failed: ${ObsidianLog.describe(it)}") }
        if (!YouTubeInnertubeResolver.isPlaybackRequestRateLimited()) {
            recordTrackBlocked(videoId, innertubeBlockReason ?: StreamFailureReason.EXTRACT_COOLDOWN)
        }
        return emptyList()
    }

    private fun isPermanentYouTubeError(e: Exception): Boolean {
        if (e is org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException ||
            e is org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException ||
            e is org.schabi.newpipe.extractor.exceptions.UnsupportedContentInCountryException ||
            e is org.schabi.newpipe.extractor.exceptions.PaidContentException ||
            e is org.schabi.newpipe.extractor.exceptions.YoutubeMusicPremiumContentException ||
            e is org.schabi.newpipe.extractor.exceptions.PrivateContentException ||
            e is org.schabi.newpipe.extractor.exceptions.AccountTerminatedException ||
            e is org.schabi.newpipe.extractor.exceptions.SoundCloudGoPlusContentException ||
            e is org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException ||
            e is org.schabi.newpipe.extractor.exceptions.ReCaptchaException
        ) return true
        val classified = classifyYouTubeError(e)
        return classified != null && classified != StreamFailureReason.NETWORK_TIMEOUT
    }

    private fun buildLocalSourceStream(videoId: String, resolvedLocalUri: String): SourceStream? {
        val isContentUri = resolvedLocalUri.startsWith("content://")
        val extension = if (isContentUri) {
            val uri = Uri.parse(resolvedLocalUri)
            val docNameExt = runCatching { DocumentFile.fromSingleUri(context, uri)?.name }.getOrNull()
                ?.substringAfterLast(".", "")?.lowercase()?.takeIf { it.isNotBlank() }
            val mimeExt = runCatching { context.contentResolver.getType(uri) }.getOrNull()?.let { mime ->
                when {
                    mime.contains("flac", ignoreCase = true) -> "flac"
                    mime.contains("webm", ignoreCase = true) || mime.contains("opus", ignoreCase = true) -> "webm"
                    else -> "m4a"
                }
            }
            docNameExt ?: mimeExt ?: "m4a"
        } else {
            File(Uri.parse(resolvedLocalUri).path ?: resolvedLocalUri).extension.lowercase().ifBlank { "m4a" }
        }

        val isLosslessExt = extension.equals("flac", ignoreCase = true)
        val flacInfo = if (isLosslessExt) {
            if (isContentUri) {
                try {
                    context.contentResolver.openInputStream(Uri.parse(resolvedLocalUri))?.use { FlacStreamInfoParser.parse(it) }
                } catch (_: Exception) { null }
            } else {
                FlacStreamInfoParser.parse(File(Uri.parse(resolvedLocalUri).path ?: resolvedLocalUri))
            }
        } else null

        val sourceLabel = if (isLocalMediaId(videoId)) "Local Storage" else "Downloaded File"
        logQualitySource(videoId, "local_download", "${extension.uppercase()} file", null)
        NerdStats.recordSource(videoId, sourceLabel)
        return if (flacInfo != null) {
            audioQualityStore.publish(
                videoId,
                AudioQuality.flac(flacInfo.bitDepth, flacInfo.sampleRateHz, flacInfo.channels, sourceLabel)
            )
            val fmt = StreamFormat(
                codec = "flac",
                isLossless = true,
                bitDepth = flacInfo.bitDepth,
                sampleRateHz = flacInfo.sampleRateHz,
                channels = flacInfo.channels,
                kbps = if (flacInfo.sampleRateHz > 0 && flacInfo.bitDepth > 0) ((flacInfo.sampleRateHz.toLong() * flacInfo.bitDepth * flacInfo.channels) / 2000).toInt() else 900
            )
            NerdStats.onSourceStream(videoId, fmt, sourceLabel)
            SourceStream(url = resolvedLocalUri, format = fmt.copy(kbps = null))
        } else if (isLosslessExt) {
            audioQualityStore.publish(videoId, AudioQuality.flac(16, 44100, 2, sourceLabel))
            NerdStats.onSourceStream(
                videoId,
                StreamFormat(codec = "flac", isLossless = true, bitDepth = 16, sampleRateHz = 44100, channels = 2, kbps = 900),
                sourceLabel
            )
            SourceStream(
                url = resolvedLocalUri,
                format = StreamFormat(codec = "flac", isLossless = true, bitDepth = 16, sampleRateHz = 44100, channels = 2),
            )
        } else {
            audioQualityStore.clear(videoId)
            val fmt = StreamFormat(
                codec = extension,
                isLossless = false,
                kbps = if (extension.equals("m4a", ignoreCase = true)) 256 else 160
            )
            NerdStats.onSourceStream(videoId, fmt, sourceLabel)
            SourceStream(url = resolvedLocalUri, format = fmt)
        }
    }

    fun getTarget(videoId: String): TrackMatcher.Target? = targetCache[videoId]

    fun cacheTarget(videoId: String, target: TrackMatcher.Target) {
        targetCache[videoId] = target
    }

    fun hasUntriedAlternativeCandidate(videoId: String, avoidUrl: String? = null): Boolean {
        val cached = streamUrlCache[videoId] ?: return false
        if (SelectionHelper.hasNetworkChanged(cached.networkHandle, currentActiveNetworkHandle())) return false
        if (cached.quality != userPreferencesManager.effectiveAudioQuality) return false
        val failed = failedStreamUrls[videoId] ?: emptySet()
        val nowMs = System.currentTimeMillis()
        val avoidClient = avoidUrl?.let(SelectionHelper::extractClientTag)
        val avoidFormat = avoidUrl?.let(SelectionHelper::inferFormatKeyFromUrl)
        return cached.candidates.any { cand ->
            if (cand.url in failed || SelectionHelper.isStreamUrlStale(cand.url, cached.timestampMs, nowMs)) {
                return@any false
            }
            val candClient = SelectionHelper.extractClientTag(cand.url)
            val candFormat = SelectionHelper.formatKey(cand)
            cand.isHls ||
                (avoidClient != null && candClient != avoidClient) ||
                (avoidFormat != null && candFormat != avoidFormat)
        }
    }

    fun markStreamFailed(
        videoId: String,
        failedUrl: String?,
        demoteCodec: Boolean = false,
        demoteClient: Boolean = false,
    ) {
        if (videoId.isBlank()) return
        if (!failedUrl.isNullOrBlank()) {
            QualityUpgrade.clearUnappliedUpgrade(videoId, failedUrl)
            synchronized(failedStreamUrls) {
                val urls = failedStreamUrls.getOrPut(videoId) {
                    java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
                }
                if (urls.size >= 24) urls.firstOrNull()?.let(urls::remove)
                urls.add(failedUrl)
            }
        }
        if (demoteCodec) {
            val formatKey = streamUrlCache[videoId]?.candidates?.firstOrNull { it.url == failedUrl }
                ?.let(SelectionHelper::formatKey)
                ?: failedUrl?.let(SelectionHelper::inferFormatKeyFromUrl)
            if (!formatKey.isNullOrBlank()) {
                if (demotedFormats.size >= 64 && !demotedFormats.containsKey(videoId)) {
                    demotedFormats.clear()
                }
                val demoted = demotedFormats.getOrPut(videoId) {
                    java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
                }
                demoted.add(formatKey)
            }
        }
        if (demoteClient && !failedUrl.isNullOrBlank()) {
            val clientTag = SelectionHelper.extractClientTag(failedUrl)
            if (!clientTag.isNullOrBlank()) {
                if (demotedClients.size >= 64 && !demotedClients.containsKey(videoId)) {
                    demotedClients.clear()
                }
                val clients = demotedClients.getOrPut(videoId) {
                    java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
                }
                clients.add(clientTag)
            }
        }
    }

    private data class ExtractionSnapshot(
        val title: String,
        val artist: String,
        val durationSec: Int?,
        val audioStreams: List<org.schabi.newpipe.extractor.stream.AudioStream>,
        val videoStreams: List<org.schabi.newpipe.extractor.stream.VideoStream>,
        val hlsUrl: String?,
    )

    private fun filterAndPrioritizeProbedCandidates(
        videoId: String,
        candidates: List<ResolvedYouTubeStream>,
    ): List<ResolvedYouTubeStream> {
        if (!StreamHealthProber.enabled || candidates.isEmpty()) return candidates
        val refused = HashSet<String>()
        var sawUnreachable = false
        var working: ResolvedYouTubeStream? = null
        // Probe up to 3 diverse candidates (primary, alternate codec, HLS) before rejecting.
        val toProbe = buildList {
            candidates.firstOrNull()?.let { first ->
                add(first)
                candidates.firstOrNull { !it.isHls && SelectionHelper.formatKey(it) != SelectionHelper.formatKey(first) }
                    ?.let(::add)
            }
            candidates.firstOrNull { it.isHls }?.let { hls ->
                if (hls !in this) add(hls)
            }
        }
        for (cand in toProbe) {
            when (StreamHealthProber.probe(cand.url, cand.headers, isHls = cand.isHls, allowVideoMime = true)) {
                StreamHealthProber.Verdict.RATE_LIMITED -> return emptyList()
                StreamHealthProber.Verdict.OK -> {
                    working = cand
                    break
                }
                StreamHealthProber.Verdict.REFUSED -> {
                    refused += cand.url
                    YouTubeInnertubeResolver.clientTagOfStreamUrl(cand.url)?.let { clientTag ->
                        YouTubeInnertubeResolver.excludeClientForTrack(videoId, clientTag)
                    }
                    markStreamFailed(
                        videoId = videoId,
                        failedUrl = cand.url,
                        demoteCodec = true,
                        demoteClient = true,
                    )
                }
                StreamHealthProber.Verdict.UNREACHABLE -> {
                    sawUnreachable = true
                    break
                }
            }
        }
        val winner = working ?: return if (sawUnreachable) {
            candidates.filter { it.url !in refused }
        } else {
            emptyList()
        }
        val dropUnprobedProgressive = winner.isHls && refused.isNotEmpty()
        return buildList {
            add(winner)
            candidates.forEach {
                if (it !== winner && it.url !in refused && (!dropUnprobedProgressive || it.isHls)) {
                    add(it)
                }
            }
        }
    }

    fun onStreamHttpRefused(url: String, statusCode: Int, videoIdHint: String? = null) {
        if (url.isBlank()) return
        SourceResolver.reportHostHttpFailure(url, statusCode)
        val matchedId = videoIdHint?.takeIf { it.isNotBlank() }
            ?: streamUrlCache.entries.firstOrNull { (_, cached) ->
                cached.candidates.any { it.url == url }
            }?.key
            ?: return

        markStreamFailed(
            videoId = matchedId,
            failedUrl = url,
            demoteCodec = true,
            demoteClient = true,
        )
        YouTubeInnertubeResolver.clientTagOfStreamUrl(url)?.let { clientTag ->
            YouTubeInnertubeResolver.excludeClientForTrack(matchedId, clientTag)
        }
        val cached = streamUrlCache[matchedId]
        if (cached != null && cached.candidates.none { it.url != url && it.url !in failedStreamUrls[matchedId].orEmpty() }) {
            streamUrlCache.remove(matchedId, cached)
        }
    }

    fun hasUntriedYouTubeClient(videoId: String): Boolean {
        if (!isValidYouTubeVideoId(videoId)) return false
        return hasUntriedAlternativeCandidate(videoId) || YouTubeInnertubeResolver.hasUntriedClients(videoId)
    }

    fun isCachedHlsStream(videoId: String): Boolean {
        if (StreamContainer.manifestServing(videoId) != null) return true
        val cached = streamUrlCache[videoId] ?: return false
        val selected = SelectionHelper.selectCandidate(
            cached.candidates,
            failedStreamUrls[videoId] ?: emptySet(),
            demotedFormats[videoId] ?: emptySet(),
            demotedClients[videoId] ?: emptySet(),
            cachedAtMs = cached.timestampMs,
        )
        return selected?.isHls == true
    }

    fun onSessionChanged() {
        streamUrlCache.clear()
        failedStreamUrls.clear()
        demotedFormats.clear()
        demotedClients.clear()
        blockedTracks.clear()
        StreamChoice.clear()
    }

    fun markLocalFileUnplayable(videoId: String) {
        if (videoId.isBlank()) return
        recordTrackBlocked(videoId, StreamFailureReason.LOCAL_UNAVAILABLE)
    }

    fun invalidateStreamOnly(videoId: String) {
        streamUrlCache.remove(videoId)
        StreamChoice.forget(videoId)
        StreamContainer.clear(videoId)
    }

    fun invalidateCache(videoId: String) {
        streamUrlCache.remove(videoId)
        targetCache.remove(videoId)
        lastUpgradeServeLogs.remove(videoId)
        StreamChoice.forget(videoId)
        DirectSourceGate.forget(videoId)
        QualityUpgrade.clear(videoId)
        StreamContainer.clear(videoId)
    }

    fun invalidateAll() {
        streamUrlCache.clear()
        failedStreamUrls.clear()
        demotedFormats.clear()
        demotedClients.clear()
        blockedTracks.clear()
        targetCache.clear()
        lastUpgradeServeLogs.clear()
        StreamChoice.clear()
        DirectSourceGate.clear()
        QualityUpgrade.clear()
        StreamContainer.clearAll()
    }

    fun trimMemory() {
        streamUrlCache.clear()
        lastUpgradeServeLogs.clear()
        QualityUpgrade.trimMemory()
    }

    private fun currentActiveNetworkHandle(): Long? = try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        cm?.activeNetwork?.networkHandle
    } catch (_: Exception) {
        null
    }

    private suspend fun awaitNetworkDuringHandover(maxWaitMs: Long = 500L, stepMs: Long = 100L): Boolean {
        val deadlineMs = System.currentTimeMillis() + maxWaitMs
        while (System.currentTimeMillis() < deadlineMs) {
            kotlinx.coroutines.delay(stepMs)
            if (isNetworkConnected()) return true
        }
        return isNetworkConnected()
    }

    private fun isNetworkConnected(): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val net = cm?.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true
        }
    }
}
