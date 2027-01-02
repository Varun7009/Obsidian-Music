package com.varun.obsidian.core.sources

import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.data.repository.AudioStreamRepository.StreamFailureReason
import com.varun.obsidian.core.utils.ObsidianLog
import okhttp3.CacheControl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import com.varun.obsidian.core.playback.retryAfterDelayMs

/** Shared by playback extraction paths so a new track or client cannot ignore a provider wait. */
internal class PlaybackRequestCooldown(private val elapsedMs: () -> Long) {
    private val blockedUntilMs = AtomicLong(0L)

    fun isActive(): Boolean = elapsedMs() < blockedUntilMs.get()

    fun remainingMs(): Long = (blockedUntilMs.get() - elapsedMs()).coerceAtLeast(0L)

    fun reset() {
        blockedUntilMs.set(0L)
    }

    fun record(retryAfter: String?) {
        val now = elapsedMs().coerceAtLeast(0L)
        val wait = retryAfterDelayMs(retryAfter, 30_000L).coerceAtLeast(1_000L)
        val deadline = now + wait.coerceAtMost(Long.MAX_VALUE - now)
        blockedUntilMs.updateAndGet { maxOf(it, deadline) }
    }
}


/**
 * Direct InnerTube resolver that rotates through authenticated and anonymous
 * first-party player clients, attaches PoTokens and cipher timestamps when needed,
 * aligns media fetch headers (`User-Agent`, `Origin`, `Referer`) with each URL's
 * minting client, and verifies stream health via pre-flight probing before playback.
 */
object YouTubeInnertubeResolver {

    private const val TAG = "YTInnertube"
    private const val VISITOR_TTL_MS = 30L * 60L * 1000L
    private const val VISITOR_FAILURE_TTL_MS = 2_500L
    internal const val CLIENT_FAILURE_COOLDOWN_MS = 3L * 60L * 1000L
    internal const val CLIENT_TRANSIENT_COOLDOWN_MS = 10_000L
    private const val TRACK_CLIENT_EXCLUDE_MS = 10L * 60L * 1000L
    private const val MAX_CLIENT_SCOPES = 8
    private const val MAX_EXCLUDED_TRACKS = 128
    private const val WEB_MAX_RANGE_BYTES = 10L * 1024L * 1024L
    internal const val STATUS_SESSION_EXPIRED = "SESSION_EXPIRED"
    private const val SINGLE_FLIGHT_WAIT_MS = 55_000L
    internal const val HEDGE_DELAY_MS = 5_000L
    internal const val SIGNED_IN_FAILURE_LIMIT = 3
    internal const val SIGNED_IN_PAUSE_MS = 30L * 60L * 1000L

    private val YOUTUBE_VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
    private val STREAM_CLIENT_PARAM_REGEX = Regex("""(?:(?:[?&]|^)c=|/c/)([^/?&#]+)""", RegexOption.IGNORE_CASE)
    private val STREAM_N_PARAM_REGEX = Regex("""(?:[?&]|^)n=""", RegexOption.IGNORE_CASE)

    private const val YOUTUBE_ORIGIN = "https://www.youtube.com"
    private const val MUSIC_ORIGIN = "https://music.youtube.com"

    internal const val WEB_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"
    private const val TV_USER_AGENT =
        "Mozilla/5.0(SMART-TV; Linux; Tizen 4.0.0.2) AppleWebkit/605.1.15 " +
            "(KHTML, like Gecko) SamsungBrowser/9.2 TV Safari/605.1.15"

    const val VISIONOS_USER_AGENT =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"
    const val ANDROID_VR_USER_AGENT =
        "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
    const val IOS_USER_AGENT =
        "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
    const val IOS_RECENT_USER_AGENT =
        "com.google.ios.youtube/21.29.1 (iPhone16,2; U; CPU iOS 18_5 like Mac OS X;)"
    const val ANDROID_VR_LEGACY_USER_AGENT =
        "com.google.android.apps.youtube.vr.oculus/1.43.32 (Linux; U; Android 12; en_US; Quest 3; Build/SQ3A.220605.009.A1; Cronet/107.0.5284.2)"
    const val ANDROID_MUSIC_USER_AGENT =
        "com.google.android.apps.youtube.music/8.39.42 (Linux; U; Android 15; en_US; Pixel 9 Pro; Build/AP4A.250205.002) gzip"
    const val ANDROID_USER_AGENT =
        "com.google.android.youtube/21.26.364 (Linux; U; Android 15; en_US; Pixel 9 Pro; Build/AP4A.250205.002; Cronet/132.0.6834.79) gzip"

    data class AuthSession(
        val cookie: String,
        val authUser: String? = null,
        val pageId: String? = null,
        val visitorData: String? = null,
        val sapisidHashFor: ((origin: String) -> String?)? = null,
        val onCookieRejected: ((sourceKey: String, cookie: String) -> Boolean)? = null,
        val onCookieAccepted: ((cookie: String) -> Unit)? = null,
    )

    @Volatile
    var sessionProvider: (() -> AuthSession?)? = null

    @Volatile
    internal var networkScopeProvider: (() -> String)? = null

    @Volatile
    internal var poTokenAvailabilityProvider: () -> Boolean = { ObsidianPoTokenBridge.isWarmReady() }

    @Volatile
    internal var visitorDataFetcherOverride: ((String) -> String?)? = null

    @Volatile
    internal var clockMs: () -> Long = { System.currentTimeMillis() }

    @Volatile
    internal var anonymousHedgeOverride: Boolean? = null

    @Volatile
    internal var hedgeDelayMsOverride: Long? = null

    private val hedgeExecutor: java.util.concurrent.ExecutorService =
        java.util.concurrent.ThreadPoolExecutor(
            0,
            8,
            30L,
            TimeUnit.SECONDS,
            java.util.concurrent.SynchronousQueue(),
            { runnable ->
                Thread(runnable, "ObsidianYTHedge").apply { isDaemon = true }
            },
            java.util.concurrent.ThreadPoolExecutor.AbortPolicy(),
        )

    private data class PlayerClient(
        val key: String,
        val clientName: String,
        val clientVersion: String,
        val clientId: String,
        val userAgent: String,
        val deviceFields: Map<String, Any>,
        val origin: String? = null,
        val playerEndpointHost: String = YOUTUBE_ORIGIN,
        val supportsCookie: Boolean = false,
        val supportsPoToken: Boolean = false,
        val requiresPoToken: Boolean = false,
        val requiresSignatureTimestamp: Boolean = false,
        val maxRangeBytes: Long = Long.MAX_VALUE,
    ) {
        val referer: String? get() = origin?.let { "$it/" }

        fun mediaHeaders(): Map<String, String> = buildMap {
            put("User-Agent", userAgent)
            origin?.let { put("Origin", it) }
            referer?.let { put("Referer", it) }
        }
    }

    private val ANDROID_VR_CLIENT = PlayerClient(
        key = "ANDROID_VR",
        clientName = "ANDROID_VR",
        clientVersion = "1.65.10",
        clientId = "28",
        userAgent = ANDROID_VR_USER_AGENT,
        deviceFields = mapOf(
            "androidSdkVersion" to 32,
            "deviceMake" to "Oculus",
            "deviceModel" to "Quest 3",
            "osName" to "Android",
            "osVersion" to "12L",
        ),
    )

    private val ANDROID_VR_LEGACY_CLIENT = ANDROID_VR_CLIENT.copy(
        clientVersion = "1.43.32",
        userAgent = ANDROID_VR_LEGACY_USER_AGENT,
    )

    private val IOS_CLIENT = PlayerClient(
        key = "IOS",
        clientName = "IOS",
        clientVersion = "21.26.4",
        clientId = "5",
        userAgent = IOS_USER_AGENT,
        deviceFields = mapOf(
            "deviceMake" to "Apple",
            "deviceModel" to "iPhone16,2",
            "osName" to "iPhone",
            "osVersion" to "18.3.2.22D82",
        ),
        supportsPoToken = false,
    )

    private val IOS_RECENT_CLIENT = IOS_CLIENT.copy(
        clientVersion = "21.29.1",
        userAgent = IOS_RECENT_USER_AGENT,
    )

    private val ANDROID_MUSIC_CLIENT = PlayerClient(
        key = "ANDROID_MUSIC",
        clientName = "ANDROID_MUSIC",
        clientVersion = "8.39.42",
        clientId = "21",
        userAgent = ANDROID_MUSIC_USER_AGENT,
        deviceFields = mapOf(
            "androidSdkVersion" to 35,
            "deviceMake" to "Google",
            "deviceModel" to "Pixel 9 Pro",
            "osName" to "Android",
            "osVersion" to "15",
        ),
        playerEndpointHost = MUSIC_ORIGIN,
        supportsCookie = true,
        supportsPoToken = true,
    )

    private val ANDROID_CLIENT = PlayerClient(
        key = "ANDROID",
        clientName = "ANDROID",
        clientVersion = "21.26.364",
        clientId = "3",
        userAgent = ANDROID_USER_AGENT,
        deviceFields = mapOf(
            "androidSdkVersion" to 35,
            "deviceMake" to "Google",
            "deviceModel" to "Pixel 9 Pro",
            "osName" to "Android",
            "osVersion" to "15",
        ),
        supportsCookie = true,
        supportsPoToken = true,
    )

    private val WEB_REMIX_CLIENT = PlayerClient(
        key = "WEB_REMIX",
        clientName = "WEB_REMIX",
        clientVersion = "1.20260707.12.00",
        clientId = "67",
        userAgent = WEB_USER_AGENT,
        deviceFields = mapOf(
            "platform" to "DESKTOP",
        ),
        origin = MUSIC_ORIGIN,
        playerEndpointHost = MUSIC_ORIGIN,
        supportsCookie = true,
        supportsPoToken = true,
        requiresPoToken = true,
        requiresSignatureTimestamp = true,
        maxRangeBytes = WEB_MAX_RANGE_BYTES,
    )

    private val TVHTML5_CLIENT = PlayerClient(
        key = "TVHTML5",
        clientName = "TVHTML5",
        clientVersion = "7.20260707.07.00",
        clientId = "7",
        userAgent = TV_USER_AGENT,
        deviceFields = mapOf(
            "platform" to "TV",
        ),
        origin = YOUTUBE_ORIGIN,
        supportsCookie = true,
        supportsPoToken = true,
        requiresSignatureTimestamp = true,
        maxRangeBytes = WEB_MAX_RANGE_BYTES,
    )

    private val WEB_CLIENT = PlayerClient(
        key = "WEB",
        clientName = "WEB",
        clientVersion = "2.20260708.00.00",
        clientId = "1",
        userAgent = WEB_USER_AGENT,
        deviceFields = mapOf(
            "platform" to "DESKTOP",
        ),
        origin = YOUTUBE_ORIGIN,
        supportsCookie = true,
        supportsPoToken = true,
        requiresPoToken = true,
        requiresSignatureTimestamp = true,
        maxRangeBytes = WEB_MAX_RANGE_BYTES,
    )

    private val VISIONOS_CLIENT = PlayerClient(
        key = "VISIONOS",
        clientName = "VISIONOS",
        clientVersion = "1.02",
        clientId = "101",
        userAgent = VISIONOS_USER_AGENT,
        deviceFields = mapOf(
            "deviceMake" to "Apple",
            "deviceModel" to "RealityDevice17,1",
            "osName" to "visionOS",
            "osVersion" to "26.5.23O471",
        ),
    )

    /** Default client rotation; healthy client moves to the front per network/session. */
    private val CLIENTS = listOf(
        VISIONOS_CLIENT,
        IOS_CLIENT,
        ANDROID_VR_CLIENT,
        ANDROID_MUSIC_CLIENT,
        WEB_REMIX_CLIENT,
        TVHTML5_CLIENT,
        ANDROID_CLIENT,
        WEB_CLIENT,
    )

    fun clientTagOfStreamUrl(url: String): String? {
        val m = STREAM_CLIENT_PARAM_REGEX.find(url) ?: return null
        val raw = m.groupValues.getOrNull(1)?.takeIf { it.isNotEmpty() }
            ?: m.groupValues.getOrNull(2)?.takeIf { it.isNotEmpty() }
            ?: return null
        return raw.trim().uppercase(Locale.ROOT)
    }

    internal fun isYouTubeMediaHost(url: String): Boolean {
        val host = url.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT)
            ?: runCatching { java.net.URI(url).host?.lowercase(Locale.ROOT) }.getOrNull()
            ?: return false
        return host == "googlevideo.com" || host.endsWith(".googlevideo.com") ||
            host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be"
    }

    private fun profileForClientTag(tag: String, version: String? = null): PlayerClient? = when {
        tag == "ANDROID_VR" ->
            if (version == ANDROID_VR_LEGACY_CLIENT.clientVersion) ANDROID_VR_LEGACY_CLIENT else ANDROID_VR_CLIENT
        tag == "ANDROID_MUSIC" -> ANDROID_MUSIC_CLIENT
        tag.startsWith("IOS") ->
            if (version == IOS_RECENT_CLIENT.clientVersion) IOS_RECENT_CLIENT else IOS_CLIENT
        tag == "VISIONOS" -> VISIONOS_CLIENT
        tag == "WEB_REMIX" || tag == "MWEB" -> WEB_REMIX_CLIENT
        tag.startsWith("TVHTML5") -> TVHTML5_CLIENT
        tag.startsWith("WEB") -> WEB_CLIENT
        tag.startsWith("ANDROID") -> ANDROID_CLIENT
        else -> null
    }

    /**
     * Returns client-aligned request headers (`User-Agent`, plus `Origin`/`Referer`
     * for browser-shaped clients) so `googlevideo.com` media fetches match the
     * client encoded in the URL's `c=` / `cver=` parameters.
     */
    fun clientHeadersForStreamUrl(url: String): Map<String, String> {
        if (!isYouTubeMediaHost(url)) return emptyMap()
        val tag = clientTagOfStreamUrl(url) ?: return emptyMap()
        return profileForClientTag(tag, url.toHttpUrlOrNull()?.queryParameter("cver"))?.mediaHeaders().orEmpty()
    }

    fun maxRangeBytesForStreamUrl(url: String): Long {
        val tag = clientTagOfStreamUrl(url) ?: return Long.MAX_VALUE
        return profileForClientTag(tag)?.maxRangeBytes ?: Long.MAX_VALUE
    }

    data class ExtractedCandidate(
        val url: String,
        val format: StreamFormat,
        val headers: Map<String, String> = emptyMap(),
        val isHls: Boolean = false,
        val bitrateBps: Int = 0
    )

    data class ExtractionResult(
        val title: String,
        val artist: String,
        val durationSec: Int?,
        val candidates: List<ExtractedCandidate>,
        val blockedStatus: String? = null,
        val blockedReason: String? = null,
    )

    private val resolverPool = okhttp3.ConnectionPool(4, 30, TimeUnit.SECONDS).also {
        com.varun.obsidian.core.network.NetworkModule.registerConnectionPool(it)
    }

    private val client: OkHttpClient = com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
        .connectionPool(resolverPool)
        // Timeouts: 15s connect, 20s socket/read, 30s call.
        .pingInterval(5, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val jsPlayerLock = java.util.concurrent.locks.ReentrantLock()
    private const val JS_PLAYER_LOCK_WAIT_MS = 1_500L

    private inline fun <T> withJsPlayerLock(
        timeoutMs: Long = JS_PLAYER_LOCK_WAIT_MS,
        block: () -> T,
    ): T? {
        val acquired = try {
            jsPlayerLock.tryLock(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return null
        }
        if (!acquired) return null
        return try {
            block()
        } finally {
            jsPlayerLock.unlock()
        }
    }

    @Volatile
    private var cachedVisitorData: String? = null

    @Volatile
    private var visitorFetchedAtMs: Long = 0L

    private data class ScopeKey(
        val networkId: String,
        val sessionId: String,
    )

    private data class ScopeClientHealth(
        @Volatile var preferredClientKey: String? = null,
        val cooldownUntilMs: ConcurrentHashMap<String, Long> = ConcurrentHashMap(),
        @Volatile var lastUsedAtMs: Long = 0L,
    )

    private data class ResolveFlightKey(
        val videoId: String,
        val preferMusicContainer: Boolean,
        val country: String,
        val scopeKey: ScopeKey,
    )

    private val scopedHealth = ConcurrentHashMap<ScopeKey, ScopeClientHealth>()
    private val playbackClockOriginNs = System.nanoTime()
    @Volatile internal var playbackRequestCooldown = PlaybackRequestCooldown {
        (System.nanoTime() - playbackClockOriginNs) / 1_000_000L
    }

    internal fun isPlaybackRequestRateLimited(): Boolean = playbackRequestCooldown.isActive()

    internal fun remainingPlaybackRateLimitMs(): Long = playbackRequestCooldown.remainingMs()

    internal fun recordPlaybackRateLimit(retryAfter: String?) {
        playbackRequestCooldown.record(retryAfter)
    }
    private class FlightHandle(
        val future: java.util.concurrent.CompletableFuture<ExtractionResult?> = java.util.concurrent.CompletableFuture(),
        val stopSignal: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean(false),
        val activeCalls: MutableSet<okhttp3.Call> = ConcurrentHashMap.newKeySet(),
    ) {
        fun cancel() {
            stopSignal.set(true)
            val snapshot = activeCalls.toList()
            activeCalls.clear()
            for (call in snapshot) {
                runCatching { call.cancel() }
            }
        }
    }

    private val inFlightResolves = ConcurrentHashMap<ResolveFlightKey, FlightHandle>()
    private val excludedTrackClients = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()

    @Volatile
    private var signedInFailures = 0

    @Volatile
    private var signedInPausedUntilMs = 0L

    internal fun isSignedInPaused(nowMs: Long = clockMs()): Boolean = nowMs < signedInPausedUntilMs

    internal fun recordSignedInClientSuccess() {
        signedInFailures = 0
        signedInPausedUntilMs = 0L
    }

    internal fun recordSignedInClientFailure(nowMs: Long = clockMs()): Boolean {
        if (++signedInFailures < SIGNED_IN_FAILURE_LIMIT) return false
        signedInFailures = 0
        signedInPausedUntilMs = nowMs + SIGNED_IN_PAUSE_MS
        ObsidianLog.w(TAG, "Signed-in clients failed $SIGNED_IN_FAILURE_LIMIT times in a row; trying anonymous clients first for 30m")
        return true
    }

    /** Immediately aborts in-flight InnerTube resolution and live OkHttp calls for [videoId]. */
    fun cancelResolve(videoId: String) {
        val cleanId = videoId.trim()
        if (cleanId.isEmpty()) return
        for ((key, handle) in inFlightResolves) {
            if (key.videoId == cleanId) {
                handle.cancel()
            }
        }
    }

    private fun currentScopeKey(authSession: AuthSession? = sessionProvider?.invoke()): ScopeKey {
        val netId = networkScopeProvider?.invoke()?.takeIf { it.isNotBlank() } ?: "default"
        val cookie = authSession?.cookie?.takeIf { it.isNotBlank() }
        val sessId = if (cookie != null) "auth:${cookie.hashCode()}" else "anon"
        return ScopeKey(networkId = netId, sessionId = sessId)
    }

    private fun healthForScope(scope: ScopeKey): ScopeClientHealth {
        val now = clockMs()
        val existing = scopedHealth[scope]
        if (existing != null) {
            existing.lastUsedAtMs = now
            return existing
        }
        if (scopedHealth.size >= MAX_CLIENT_SCOPES) {
            scopedHealth.entries.minByOrNull { it.value.lastUsedAtMs }?.key?.let(scopedHealth::remove)
        }
        return scopedHealth.getOrPut(scope) { ScopeClientHealth(lastUsedAtMs = now) }.also {
            it.lastUsedAtMs = now
        }
    }

    private fun throttled() = ExtractionResult("", "", null, emptyList(), blockedStatus = "RATE_LIMITED")

    internal fun isBotCheckMessage(text: String?): Boolean {
        val msg = text.orEmpty()
        if (msg.isBlank()) return false
        return msg.contains("not a bot", ignoreCase = true) ||
            msg.contains("recaptcha", ignoreCase = true) ||
            msg.contains("human verification", ignoreCase = true) ||
            msg.contains("unusual traffic", ignoreCase = true) ||
            msg.contains("not a robot", ignoreCase = true)
    }

    /** Rejects impossibly small stub payloads (< 12 kbps total, e.g. 127 KB for a 250s track). */
    fun isStubContentLength(durationSec: Int?, contentLength: Long?): Boolean {
        val dur = durationSec ?: return false
        val clen = contentLength ?: return false
        return dur >= 30 && clen in 1L until (dur.toLong() * 1500L)
    }

    /** Clears cached visitor session, client cooldowns, and IP-bound rate-limit timer when the network route changes. */
    fun onNetworkChanged() {
        synchronized(visitorLock) {
            cachedVisitorData = null
            visitorFetchedAtMs = 0L
            visitorCountry = null
            inFlightVisitorFuture = null
            inFlightVisitorCountry = null
        }
        scopedHealth.clear()
        excludedTrackClients.clear()
        signedInFailures = 0
        signedInPausedUntilMs = 0L
        playbackRequestCooldown.reset()
        ObsidianPoTokenBridge.onNetworkChanged()
    }

    /** Clears session-scoped client state when the user signs in or out of YouTube. */
    fun onSessionChanged() {
        synchronized(visitorLock) {
            cachedVisitorData = null
            visitorFetchedAtMs = 0L
            visitorCountry = null
            inFlightVisitorFuture = null
            inFlightVisitorCountry = null
        }
        scopedHealth.clear()
        excludedTrackClients.clear()
        signedInFailures = 0
        signedInPausedUntilMs = 0L
        ObsidianPoTokenBridge.onSessionChanged()
    }

    fun excludeClientForTrack(videoId: String, clientTagOrKey: String?) {
        val cleanId = videoId.trim()
        val rawTag = clientTagOrKey?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return
        val normalizedKey = profileForClientTag(rawTag)?.key ?: rawTag
        val now = clockMs()
        if (excludedTrackClients.size >= MAX_EXCLUDED_TRACKS && !excludedTrackClients.containsKey(cleanId)) {
            excludedTrackClients.entries.removeIf { (_, perClient) ->
                perClient.entries.removeIf { (_, until) -> now >= until }
                perClient.isEmpty()
            }
            if (excludedTrackClients.size >= MAX_EXCLUDED_TRACKS) {
                excludedTrackClients.entries
                    .minByOrNull { it.value.values.maxOrNull() ?: 0L }
                    ?.key
                    ?.let(excludedTrackClients::remove)
            }
        }
        val map = excludedTrackClients.getOrPut(cleanId) { ConcurrentHashMap() }
        map[normalizedKey] = now + TRACK_CLIENT_EXCLUDE_MS
        val scope = currentScopeKey()
        scopedHealth[scope]?.let { h ->
            if (h.preferredClientKey == normalizedKey) {
                h.preferredClientKey = null
            }
        }
    }

    fun hasUntriedClients(videoId: String): Boolean {
        val cleanId = videoId.trim()
        if (!YOUTUBE_VIDEO_ID_REGEX.matches(cleanId)) return false
        val now = clockMs()
        val authSession = sessionProvider?.invoke()
        val scope = currentScopeKey(authSession)
        val health = scopedHealth[scope]
        return !isPlaybackRequestRateLimited() && orderedClientsForTieredSelection(
            hasSession = !authSession?.cookie.isNullOrBlank(),
            poTokenAvailable = poTokenAvailabilityProvider(),
            preferredKey = health?.preferredClientKey,
            excludedKeys = excludedKeysForTrack(cleanId, now),
            cooldownUntilByClient = health?.cooldownUntilMs.orEmpty(),
            nowMs = now,
        ).isNotEmpty()
    }

    private fun excludedKeysForTrack(videoId: String, nowMs: Long = clockMs()): Set<String> {
        val map = excludedTrackClients[videoId] ?: return emptySet()
        map.entries.removeIf { it.value <= nowMs }
        return map.keys.toSet()
    }

    internal fun peekCachedVisitorData(): String? = synchronized(visitorLock) {
        cachedVisitorData?.takeIf { it.isNotBlank() }
    }

    internal fun invalidateVisitorData(country: String, staleToken: String? = null) {
        synchronized(visitorLock) {
            if (visitorCountry == country && (staleToken == null || cachedVisitorData == staleToken)) {
                cachedVisitorData = null
                visitorFetchedAtMs = 0L
            }
        }
    }

    internal fun extractHttpErrorSummary(errorBody: String): Pair<String?, String> {
        if (errorBody.isBlank()) return null to ""
        return runCatching {
            val err = JSONObject(errorBody).optJSONObject("error") ?: return@runCatching null to ""
            val status = err.optString("status").takeIf { it.isNotBlank() }
            val msg = err.optString("message").lineSequence().firstOrNull().orEmpty().take(120)
            val summary = listOfNotNull(status, msg.takeIf { it.isNotBlank() }).joinToString(": ")
            status to summary
        }.getOrDefault(null to "")
    }

    internal sealed interface PlayerOutcome {
        data class Success(val result: ExtractionResult?) : PlayerOutcome
        data class HttpFailure(val code: Int, val errorStatus: String?, val summary: String, val retryAfter: String? = null) : PlayerOutcome
        object Throttled : PlayerOutcome
        object PoTokenUnavailable : PlayerOutcome
        object Cancelled : PlayerOutcome
        object Failed : PlayerOutcome
    }

    internal interface PlayerExecutor {
        fun execute(
            clientKey: String,
            supportsCookie: Boolean,
            requiresPoToken: Boolean,
            videoId: String,
            visitorData: String?,
            country: String,
            useCookie: Boolean,
        ): PlayerOutcome
    }

    @Volatile
    internal var playerExecutorOverride: PlayerExecutor? = null

    private fun orderedClientsForTieredSelection(
        hasSession: Boolean,
        prioritizeAuth: Boolean = hasSession,
        poTokenAvailable: Boolean,
        preferredKey: String?,
        excludedKeys: Set<String>,
        cooldownUntilByClient: Map<String, Long>,
        nowMs: Long,
    ): List<PlayerClient> {
        // Filtering is final. A cooled or explicitly excluded client is never a recovery probe.
        return CLIENTS.filter { client ->
            (hasSession || client != ANDROID_MUSIC_CLIENT) &&
                client.key !in excludedKeys &&
                (cooldownUntilByClient[client.key] ?: 0L) <= nowMs &&
                (poTokenAvailable || !client.requiresPoToken)
        }.sortedWith(
            compareByDescending<PlayerClient> { hasSession && prioritizeAuth && it.supportsCookie }
                .thenByDescending { it.key == preferredKey }
        )
    }

    internal fun orderedClientKeysForTest(
        hasSession: Boolean,
        prioritizeAuth: Boolean = hasSession,
        poTokenAvailable: Boolean,
        preferredKey: String? = null,
        excludedKeys: Set<String> = emptySet(),
        cooledDownKeys: Set<String> = emptySet(),
        nowMs: Long = 10_000L,
    ): List<String> {
        val cooldowns = cooledDownKeys.associateWith { nowMs + CLIENT_FAILURE_COOLDOWN_MS }
        return orderedClientsForTieredSelection(
            hasSession = hasSession,
            prioritizeAuth = prioritizeAuth,
            poTokenAvailable = poTokenAvailable,
            preferredKey = preferredKey,
            excludedKeys = excludedKeys,
            cooldownUntilByClient = cooldowns,
            nowMs = nowMs,
        ).map { it.key }
    }

    private fun markClientHealthy(key: String, scope: ScopeKey) {
        val health = healthForScope(scope)
        health.preferredClientKey = key
        health.cooldownUntilMs.remove(key)
    }

    private fun markClientFailed(
        key: String,
        scope: ScopeKey,
        cooldownMs: Long = CLIENT_FAILURE_COOLDOWN_MS,
    ) {
        val health = healthForScope(scope)
        health.cooldownUntilMs[key] = clockMs() + cooldownMs
        if (cooldownMs >= CLIENT_FAILURE_COOLDOWN_MS && health.preferredClientKey == key) {
            health.preferredClientKey = null
        }
    }

    internal fun buildPlayerAuthOriginHeaders(
        clientKey: String,
        activeCookie: String?,
        authSession: AuthSession?,
    ): Map<String, String> = buildMap {
        val playerClient = CLIENTS.firstOrNull { it.key == clientKey } ?: return@buildMap
        playerClient.origin?.let { origin ->
            put("Origin", origin)
            put("X-Origin", origin)
            put("Referer", "$origin/")
        }
        if (activeCookie != null && authSession != null) {
            val authOrigin = playerClient.origin ?: playerClient.playerEndpointHost
            authSession.sapisidHashFor?.invoke(authOrigin)?.let { hash ->
                put("Authorization", hash)
            }
            authSession.authUser?.takeIf { it.isNotBlank() && it.all(Char::isDigit) }
                ?.let { put("X-Goog-AuthUser", it) }
            authSession.pageId?.takeIf { it.isNotBlank() && it != "null" && it != "undefined" }
                ?.let { put("X-Goog-PageId", it) }
        }
    }

    private fun executePlayer(
        playerClient: PlayerClient,
        videoId: String,
        visitorData: String?,
        country: String,
        preferMusicContainer: Boolean,
        authSession: AuthSession?,
        useCookie: Boolean,
        stopSignal: java.util.concurrent.atomic.AtomicBoolean? = null,
        activeCalls: MutableSet<okhttp3.Call>? = null,
    ): PlayerOutcome {
        if (stopSignal?.get() == true) return PlayerOutcome.Cancelled
        val activeCookie = if (useCookie && playerClient.supportsCookie) authSession?.cookie?.takeIf { it.isNotBlank() } else null
        val poTokenPair = if (playerClient.supportsPoToken && !visitorData.isNullOrBlank() &&
            (playerClient.requiresPoToken || activeCookie == null)
        ) {
            ObsidianPoTokenBridge.mintBlocking(videoId, visitorData, activeCookie)
        } else {
            null
        }
        if (stopSignal?.get() == true) return PlayerOutcome.Cancelled
        if (playerClient.requiresPoToken && poTokenPair == null) {
            // Skip PoToken-mandatory web clients cleanly when WebView minter is unavailable or timed out.
            return PlayerOutcome.PoTokenUnavailable
        }

        val signatureTimestamp = if (playerClient.requiresSignatureTimestamp) {
            obtainSignatureTimestamp(videoId)
        } else {
            null
        }
        if (stopSignal?.get() == true) return PlayerOutcome.Cancelled

        val payload = buildPayloadFor(
            playerClient = playerClient,
            videoId = videoId,
            visitorData = visitorData,
            country = country,
            sessionPoToken = poTokenPair?.sessionPoToken,
            signatureTimestamp = signatureTimestamp,
        )
        val reqBuilder = Request.Builder()
            .url("${playerClient.playerEndpointHost}/youtubei/v1/player?prettyPrint=false")
            .cacheControl(CacheControl.FORCE_NETWORK)
            .header("User-Agent", playerClient.userAgent)
            .header("Content-Type", "application/json")
            .header("X-YouTube-Client-Name", playerClient.clientId)
            .header("X-YouTube-Client-Version", playerClient.clientVersion)

        // Send browser consent cookies (SOCS/CONSENT) only to web-shaped clients;
        // native mobile API clients receive auth cookies without browser-only consent cookies.
        if (playerClient.origin != null) {
            val effectiveCookie = com.varun.obsidian.core.music.MusicService.resolveEffectiveCookie(
                userCookie = activeCookie,
                forceAnonymous = activeCookie == null,
            )
            reqBuilder.header("Cookie", effectiveCookie)
        } else if (activeCookie != null) {
            val mobileCookie = stripBrowserConsentCookies(activeCookie)
            if (mobileCookie.isNotBlank()) {
                reqBuilder.header("Cookie", mobileCookie)
            }
        }
        buildPlayerAuthOriginHeaders(playerClient.key, activeCookie, authSession).forEach { (k, v) ->
            reqBuilder.header(k, v)
        }
        if (!visitorData.isNullOrBlank()) {
            reqBuilder.header("X-Goog-Visitor-Id", visitorData)
        }

        val req = reqBuilder
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()

        if (stopSignal?.get() == true) return PlayerOutcome.Cancelled
        if (isPlaybackRequestRateLimited()) return PlayerOutcome.Throttled
        val call = client.newCall(req)
        activeCalls?.add(call)
        return try {
            if (stopSignal?.get() == true) {
                call.cancel()
                return PlayerOutcome.Cancelled
            }
            call.execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    if (body.isBlank()) {
                        PlayerOutcome.Failed
                    } else {
                        PlayerOutcome.Success(
                            parsePlayerResponse(
                                jsonBody = body,
                                streamHeaders = playerClient.mediaHeaders(),
                                preferMusicContainer = preferMusicContainer,
                                videoId = videoId,
                                contentPoToken = poTokenPair?.contentPoToken,
                            ) ?: parseBlockedMetadata(body)
                        )
                    }
                } else {
                    val errorBody = if (resp.code in setOf(400, 401, 403)) {
                        runCatching { resp.body?.string().orEmpty() }.getOrDefault("")
                    } else ""
                    val (errStatus, errSummary) = extractHttpErrorSummary(errorBody)
                    val suffix = if (errSummary.isNotBlank()) " (gl=$country: $errSummary)" else ""
                    ObsidianLog.w(TAG, "${playerClient.clientName} player HTTP ${resp.code} for $videoId$suffix")
                    PlayerOutcome.HttpFailure(resp.code, errStatus, errSummary, resp.header("Retry-After"))
                }
            }
        } catch (e: Exception) {
            if (stopSignal?.get() == true || call.isCanceled()) {
                PlayerOutcome.Cancelled
            } else {
                ObsidianLog.w(TAG, "${playerClient.clientName} player error for $videoId: ${ObsidianLog.describe(e)}")
                PlayerOutcome.Failed
            }
        } finally {
            activeCalls?.remove(call)
        }
    }

    private fun obtainSignatureTimestamp(videoId: String): Int? = withJsPlayerLock {
        runCatching { YoutubeJavaScriptPlayerManager.getSignatureTimestamp(videoId) }.getOrNull()
    }

    fun resolve(
        videoId: String,
        preferMusicContainer: Boolean = false,
        region: String = Locale.getDefault().country,
        isActive: () -> Boolean = { true },
    ): ExtractionResult? {
        val cleanId = videoId.trim()
        if (!YOUTUBE_VIDEO_ID_REGEX.matches(cleanId) || !isActive()) return null
        if (isPlaybackRequestRateLimited()) return throttled()
        val initialCountry = com.varun.obsidian.core.music.MusicService.normalizeMusicRegionCode(region)
        val authSessionSnapshot = sessionProvider?.invoke()
        val initialScope = currentScopeKey(authSessionSnapshot)
        val flightKey = ResolveFlightKey(
            videoId = cleanId,
            preferMusicContainer = preferMusicContainer,
            country = initialCountry,
            scopeKey = initialScope,
        )
        val existing = inFlightResolves[flightKey]
        if (existing != null) {
            return runCatching { existing.future.get(SINGLE_FLIGHT_WAIT_MS, TimeUnit.MILLISECONDS) }.getOrNull()
        }
        val created = FlightHandle()
        val raced = inFlightResolves.putIfAbsent(flightKey, created)
        if (raced != null) {
            return runCatching { raced.future.get(SINGLE_FLIGHT_WAIT_MS, TimeUnit.MILLISECONDS) }.getOrNull()
        }
        return try {
            resolveWithAnonymousHedge(
                cleanId = cleanId,
                preferMusicContainer = preferMusicContainer,
                initialCountry = initialCountry,
                scopeKey = initialScope,
                outerStopSignal = created.stopSignal,
                activeCalls = created.activeCalls,
                isActive = isActive,
            ).also { created.future.complete(it) }
        } catch (t: Throwable) {
            created.future.complete(null)
            if (t is Exception) {
                ObsidianLog.w(TAG, "InnerTube resolve error for $cleanId: ${ObsidianLog.describe(t)}")
                null
            } else {
                throw t
            }
        } finally {
            created.activeCalls.clear()
            inFlightResolves.remove(flightKey, created)
        }
    }

    private fun resolveWithAnonymousHedge(
        cleanId: String,
        preferMusicContainer: Boolean,
        initialCountry: String,
        scopeKey: ScopeKey,
        outerStopSignal: java.util.concurrent.atomic.AtomicBoolean,
        activeCalls: MutableSet<okhttp3.Call>,
        isActive: () -> Boolean,
    ): ExtractionResult? {
        val hedgeEnabled = anonymousHedgeOverride ?: false
        if (!hedgeEnabled) {
            return resolveInternal(
                cleanId = cleanId,
                preferMusicContainer = preferMusicContainer,
                initialCountry = initialCountry,
                scopeKey = scopeKey,
                stopSignal = outerStopSignal,
                activeCalls = activeCalls,
                isActive = isActive,
            )
        }

        val stopSignal = outerStopSignal
        val primaryOnAnonVisionOs = java.util.concurrent.atomic.AtomicBoolean(false)
        val hedgeDelayMs = (hedgeDelayMsOverride ?: HEDGE_DELAY_MS).coerceAtLeast(1L)
        val primaryFuture = try {
            java.util.concurrent.CompletableFuture.supplyAsync(
                { resolveInternal(cleanId, preferMusicContainer, initialCountry, scopeKey, stopSignal, primaryOnAnonVisionOs, activeCalls, isActive) },
                hedgeExecutor,
            )
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            return resolveInternal(cleanId, preferMusicContainer, initialCountry, scopeKey, stopSignal, primaryOnAnonVisionOs, activeCalls, isActive)
        }

        val primaryCompletedEarly = try {
            return primaryFuture.get(hedgeDelayMs, TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.TimeoutException) {
            false
        } catch (e: java.util.concurrent.ExecutionException) {
            val cause = e.cause
            if (cause is Error) throw cause
            ObsidianLog.w(TAG, "InnerTube primary resolve error for $cleanId: ${ObsidianLog.describe(cause ?: e)}")
            true
        }
        if (primaryCompletedEarly) return null

        val shouldHedge = isActive() && !isPlaybackRequestRateLimited() &&
            !primaryOnAnonVisionOs.get() &&
            VISIONOS_CLIENT.key !in excludedKeysForTrack(cleanId, clockMs())
        if (!shouldHedge) {
            return runCatching { primaryFuture.get(SINGLE_FLIGHT_WAIT_MS, TimeUnit.MILLISECONDS) }.getOrNull()
        }

        ObsidianLog.d(TAG, "$cleanId: no playable stream after ${hedgeDelayMs}ms; hedging anonymous VISIONOS")
        val hedgeFuture = try {
            java.util.concurrent.CompletableFuture.supplyAsync(
                { resolveAnonymousVisionOs(cleanId, preferMusicContainer, initialCountry, scopeKey, stopSignal, activeCalls) },
                hedgeExecutor,
            )
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            return runCatching { primaryFuture.get(SINGLE_FLIGHT_WAIT_MS, TimeUnit.MILLISECONDS) }.getOrNull()
        }

        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SINGLE_FLIGHT_WAIT_MS)
        var primaryResult: ExtractionResult? = null
        var primaryDone = false
        var hedgeDone = false
        while (!primaryDone || !hedgeDone) {
            if (!primaryDone && primaryFuture.isDone) {
                primaryDone = true
                primaryResult = runCatching { primaryFuture.get() }.getOrNull()
                if (primaryResult != null && primaryResult.candidates.isNotEmpty()) {
                    stopSignal.set(true)
                    return primaryResult
                }
            }
            if (!hedgeDone && hedgeFuture.isDone) {
                hedgeDone = true
                val hedgeResult = runCatching { hedgeFuture.get() }.getOrNull()
                if (hedgeResult != null && hedgeResult.candidates.isNotEmpty()) {
                    stopSignal.set(true)
                    return hedgeResult
                }
            }
            if (primaryDone && hedgeDone) break
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime())
            if (remainingMs <= 0L) break
            try {
                val pending = buildList {
                    if (!primaryDone) add(primaryFuture)
                    if (!hedgeDone) add(hedgeFuture)
                }.toTypedArray()
                java.util.concurrent.CompletableFuture.anyOf(*pending)
                    .get(remainingMs.coerceAtMost(250L), TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                // Loop re-checks completion and deadline.
            }
        }
        stopSignal.set(true)
        return primaryResult
    }

    private fun resolveAnonymousVisionOs(
        cleanId: String,
        preferMusicContainer: Boolean,
        initialCountry: String,
        scopeKey: ScopeKey,
        stopSignal: java.util.concurrent.atomic.AtomicBoolean,
        activeCalls: MutableSet<okhttp3.Call>? = null,
    ): ExtractionResult? {
        if (stopSignal.get() || isPlaybackRequestRateLimited()) return null
        val visitor = fetchOrReuseVisitorData(initialCountry)
        if (stopSignal.get() || isPlaybackRequestRateLimited()) return null
        val outcome = playerExecutorOverride?.execute(
            clientKey = VISIONOS_CLIENT.key,
            supportsCookie = VISIONOS_CLIENT.supportsCookie,
            requiresPoToken = VISIONOS_CLIENT.requiresPoToken,
            videoId = cleanId,
            visitorData = visitor,
            country = initialCountry,
            useCookie = false,
        ) ?: executePlayer(
            playerClient = VISIONOS_CLIENT,
            videoId = cleanId,
            visitorData = visitor,
            country = initialCountry,
            preferMusicContainer = preferMusicContainer,
            authSession = null,
            useCookie = false,
            stopSignal = stopSignal,
            activeCalls = activeCalls,
        )
        if (stopSignal.get() || outcome is PlayerOutcome.Cancelled) return null
        when (outcome) {
            is PlayerOutcome.Success -> {
                val result = outcome.result
                if (result != null && result.candidates.isNotEmpty()) {
                    val verified = verifyCandidatesWithProbe(cleanId, VISIONOS_CLIENT, result, stopSignal)
                    if (stopSignal.get()) return null
                    if (verified != null) {
                        markClientHealthy(VISIONOS_CLIENT.key, scopeKey)
                        return verified
                    }
                    excludeClientForTrack(cleanId, VISIONOS_CLIENT.key)
                } else if (result?.blockedStatus.equals("RATE_LIMITED", ignoreCase = true)) {
                    recordPlaybackRateLimit(null)
                }
            }
            is PlayerOutcome.HttpFailure -> {
                if (outcome.code == 429) recordPlaybackRateLimit(outcome.retryAfter)
            }
            else -> Unit
        }
        return null
    }

    private fun resolveInternal(
        cleanId: String,
        preferMusicContainer: Boolean,
        initialCountry: String,
        scopeKey: ScopeKey,
        stopSignal: java.util.concurrent.atomic.AtomicBoolean? = null,
        anonVisionOsActive: java.util.concurrent.atomic.AtomicBoolean? = null,
        activeCalls: MutableSet<okhttp3.Call>? = null,
        isActive: () -> Boolean,
    ): ExtractionResult? {
        val nowMs = clockMs()
        val health = healthForScope(scopeKey)
        if (isPlaybackRequestRateLimited()) return throttled()
        var country = initialCountry
        var bestBlocked: ExtractionResult? = null
        var botBlockedClients = 0
        val authSession = sessionProvider?.invoke()
        val hasCookie = !authSession?.cookie.isNullOrBlank()
        val prioritizeAuth = hasCookie && !isSignedInPaused(nowMs)
        if (currentScopeKey(authSession) != scopeKey) return null
        val excludedForTrack = excludedKeysForTrack(cleanId, nowMs)
        var poTokenAvailable = poTokenAvailabilityProvider()

        val clientsToTry = orderedClientsForTieredSelection(
            hasSession = hasCookie,
            prioritizeAuth = prioritizeAuth,
            poTokenAvailable = poTokenAvailable,
            preferredKey = health.preferredClientKey,
            excludedKeys = excludedForTrack,
            cooldownUntilByClient = health.cooldownUntilMs,
            nowMs = nowMs,
        )
        for (playerClient in clientsToTry) {
            if (!isActive() || stopSignal?.get() == true) return null
            if (playerClient.requiresPoToken && !poTokenAvailable) continue
            // A temporary account pause can start during this very resolution.
            val activeSession = authSession?.takeIf { playerClient.supportsCookie && hasCookie }
            val useCookie = activeSession != null
            val needsVisitor = playerClient.supportsPoToken || playerClient.key == VISIONOS_CLIENT.key
            var attempt = 0

            while (attempt < 2) {
                if (!isActive() || stopSignal?.get() == true) return null
                if (activeSession != null && sessionProvider?.invoke()?.cookie != activeSession.cookie) break
                if (isPlaybackRequestRateLimited()) return throttled()
                if (playerClient.key == VISIONOS_CLIENT.key && !useCookie) {
                    anonVisionOsActive?.set(true)
                }
                attempt++
                val visitor = when {
                    !needsVisitor -> null
                    activeSession != null -> com.varun.obsidian.core.music.MusicService.sanitizeVisitorData(activeSession.visitorData)
                    else -> fetchOrReuseVisitorData(country)
                }
                if (!isActive() || stopSignal?.get() == true) return null

                if (isPlaybackRequestRateLimited()) return throttled()
                val outcome = playerExecutorOverride?.execute(
                    clientKey = playerClient.key,
                    supportsCookie = playerClient.supportsCookie,
                    requiresPoToken = playerClient.requiresPoToken,
                    videoId = cleanId,
                    visitorData = visitor,
                    country = country,
                    useCookie = useCookie,
                ) ?: executePlayer(
                    playerClient = playerClient,
                    videoId = cleanId,
                    visitorData = visitor,
                    country = country,
                    preferMusicContainer = preferMusicContainer,
                    authSession = activeSession,
                    useCookie = useCookie,
                    stopSignal = stopSignal,
                    activeCalls = activeCalls,
                )
                if (stopSignal?.get() == true || outcome is PlayerOutcome.Cancelled) return null
                if (outcome is PlayerOutcome.HttpFailure && outcome.code == 429) {
                    recordPlaybackRateLimit(outcome.retryAfter)
                    return throttled()
                }
                if (!isActive()) return null
                when (outcome) {
                    is PlayerOutcome.Success -> {
                        val result = outcome.result
                        if (result != null && result.candidates.isNotEmpty()) {
                            val verified = verifyCandidatesWithProbe(cleanId, playerClient, result, stopSignal)
                            if (!isActive() || stopSignal?.get() == true) return null
                            if (isPlaybackRequestRateLimited()) return throttled()
                            if (verified != null) {
                                if (useCookie) recordSignedInClientSuccess()
                                activeSession?.onCookieAccepted?.invoke(activeSession.cookie)
                                markClientHealthy(playerClient.key, scopeKey)
                                return verified
                            }
                            if (useCookie) recordSignedInClientFailure()
                            excludeClientForTrack(cleanId, playerClient.key)
                            break
                        }
                        val status = result?.blockedStatus
                        val reason = result?.blockedReason
                        when (AudioStreamRepository.classifyPlayability(status, reason)) {
                            StreamFailureReason.RATE_LIMITED -> {
                                recordPlaybackRateLimit(null)
                                return throttled()
                            }
                            StreamFailureReason.BOT_VERIFICATION -> {
                                if (useCookie) recordSignedInClientFailure()
                                markClientFailed(playerClient.key, scopeKey)
                                bestBlocked = result
                                if (++botBlockedClients >= 2) {
                                    ObsidianLog.w(TAG, "Stopping client chain for $cleanId after $botBlockedClients bot-check rejections")
                                    return bestBlocked
                                }
                                break
                            }
                            StreamFailureReason.LOGIN_REQUIRED -> {
                                if (activeSession == null) return result
                                recordSignedInClientFailure()
                                markClientFailed(playerClient.key, scopeKey)
                                if (activeSession.onCookieRejected?.invoke(playerClient.key, activeSession.cookie) == true) {
                                    return result?.copy(blockedStatus = STATUS_SESSION_EXPIRED)
                                }
                                bestBlocked = result
                                break
                            }
                            null -> Unit
                            else -> return result
                        }
                        if (status == "FAILED_PRECONDITION" && country != "US" && attempt < 2) {
                            country = "US"
                            continue
                        }
                        if (!useCookie && !visitor.isNullOrBlank() &&
                            playerClient.key == VISIONOS_CLIENT.key && status == "BAD_REQUEST" && attempt < 2
                        ) {
                            invalidateVisitorData(country, visitor)
                            continue
                        }

                        if (bestBlocked == null) bestBlocked = result
                        break
                    }
                    is PlayerOutcome.HttpFailure -> {
                        if (isBotCheckMessage(outcome.summary)) {
                            markClientFailed(playerClient.key, scopeKey)
                            val botResult = ExtractionResult("", "", null, emptyList(), "LOGIN_REQUIRED", outcome.summary)
                            if (useCookie) {
                                recordSignedInClientFailure()
                                bestBlocked = botResult
                                if (++botBlockedClients >= 2) {
                                    ObsidianLog.w(TAG, "Stopping client chain for $cleanId after $botBlockedClients bot-check HTTP rejections")
                                    return bestBlocked
                                }
                                break
                            }
                            return botResult
                        }
                        if ((outcome.code == 401 || outcome.code == 403) && activeSession != null) {
                            recordSignedInClientFailure()
                            markClientFailed(playerClient.key, scopeKey)
                            if (activeSession.onCookieRejected?.invoke(playerClient.key, activeSession.cookie) == true) {
                                return ExtractionResult("", "", null, emptyList(), STATUS_SESSION_EXPIRED)
                            }
                            break
                        }
                        if (outcome.code == 400 && !useCookie && needsVisitor && attempt < 2) {
                            val isRegionPrecondition = outcome.errorStatus == "FAILED_PRECONDITION" && country != "US"
                            val retryCountry = if (isRegionPrecondition) "US" else country
                            invalidateVisitorData(country, visitor)
                            if (isRegionPrecondition) country = retryCountry
                            continue
                        }
                        markClientFailed(
                            playerClient.key,
                            scopeKey,
                            if (outcome.code in 500..599) CLIENT_TRANSIENT_COOLDOWN_MS else CLIENT_FAILURE_COOLDOWN_MS,
                        )
                        break
                    }
                    PlayerOutcome.Throttled -> return throttled()
                    PlayerOutcome.Cancelled -> return null
                    PlayerOutcome.PoTokenUnavailable -> {
                        poTokenAvailable = false
                        break
                    }
                    PlayerOutcome.Failed -> {
                        markClientFailed(playerClient.key, scopeKey, CLIENT_TRANSIENT_COOLDOWN_MS)
                        break
                    }
                }
            }
        }

        if (isPlaybackRequestRateLimited()) return throttled()
        bestBlocked?.let { return it }
        return null
    }

    /**
     * Probes extracted candidates so dead/403-after-1MB URLs are discarded before
     * playback or caching, rotating within the same client (Opus <-> M4A <-> HLS)
     * before failing over to the next client in the catalog.
     */
    private fun verifyCandidatesWithProbe(
        videoId: String,
        playerClient: PlayerClient,
        result: ExtractionResult,
        stopSignal: java.util.concurrent.atomic.AtomicBoolean? = null,
    ): ExtractionResult? {
        if (!StreamHealthProber.enabled) return result
        if (stopSignal?.get() == true) return null
        val progressive = result.candidates.filter { !it.isHls }
        val hls = result.candidates.filter { it.isHls }

        // Test the top candidate first; if refused, check one alternate codec from the same client.
        val probeOrder = buildList {
            progressive.firstOrNull()?.let { first ->
                add(first)
                progressive.firstOrNull { it.format.codec != first.format.codec }?.let(::add)
            }
            hls.firstOrNull()?.let(::add)
        }

        var workingPrimary: ExtractedCandidate? = null
        val refusedUrls = HashSet<String>()
        var sawUnreachable = false

        for (candidate in probeOrder) {
            if (stopSignal?.get() == true) return null
            when (StreamHealthProber.probe(candidate.url, candidate.headers, isHls = candidate.isHls, allowVideoMime = true)) {
                StreamHealthProber.Verdict.RATE_LIMITED -> return null
                StreamHealthProber.Verdict.OK -> {
                    workingPrimary = candidate
                    break
                }
                StreamHealthProber.Verdict.REFUSED -> {
                    refusedUrls += candidate.url
                }
                StreamHealthProber.Verdict.UNREACHABLE -> {
                    sawUnreachable = true
                    break
                }
            }
        }

        if (workingPrimary == null) {
            if (sawUnreachable) {
                val surviving = result.candidates.filter { it.url !in refusedUrls }
                if (surviving.isNotEmpty()) {
                    ObsidianLog.w(
                        TAG,
                        "${playerClient.clientName} pre-flight probe was unreachable for $videoId; keeping ${surviving.size} non-refused candidate(s) for ExoPlayer"
                    )
                    return result.copy(candidates = surviving)
                }
            }
            ObsidianLog.w(
                TAG,
                "${playerClient.clientName} candidates refused by pre-flight probe for $videoId; trying next client"
            )
            return null
        }

        val orderedRemaining = buildList {
            add(workingPrimary)
            // When progressive probes were explicitly REFUSED (403) and HLS succeeded, drop any remaining
            // unprobed progressive formats from the same client response so ExoPlayer opens HLS directly.
            val dropUnprobedProgressive = workingPrimary.isHls && progressive.any { it.url in refusedUrls }
            result.candidates.forEach { cand ->
                if (cand !== workingPrimary &&
                    cand.url !in refusedUrls &&
                    (!dropUnprobedProgressive || cand.isHls)
                ) {
                    add(cand)
                }
            }
        }
        return result.copy(candidates = orderedRemaining)
    }

    internal fun buildAndroidVrPayload(videoId: String, country: String): String =
        buildPayloadFor(ANDROID_VR_CLIENT, videoId, null, country)

    private fun buildPayloadFor(
        playerClient: PlayerClient,
        videoId: String,
        visitorData: String?,
        country: String,
        sessionPoToken: String? = null,
        signatureTimestamp: Int? = null,
    ): String {
        val clientObj = JSONObject().apply {
            put("clientName", playerClient.clientName)
            put("clientVersion", playerClient.clientVersion)
            put("hl", "en")
            put("gl", country)
            for ((key, value) in playerClient.deviceFields) {
                put(key, value)
            }
            if (!visitorData.isNullOrBlank()) {
                put("visitorData", visitorData)
            }
        }
        return JSONObject().apply {
            put("context", JSONObject().apply { put("client", clientObj) })
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            if (!sessionPoToken.isNullOrBlank()) {
                put("serviceIntegrityDimensions", JSONObject().apply {
                    put("poToken", sessionPoToken)
                })
            }
            if (signatureTimestamp != null) {
                put("playbackContext", JSONObject().apply {
                    put("contentPlaybackContext", JSONObject().apply {
                        put("html5Preference", "HTML5_PREF_WANTS")
                        put("signatureTimestamp", signatureTimestamp)
                    })
                })
            }
        }.toString()
    }

    internal fun parseBlockedMetadata(jsonBody: String): ExtractionResult? {
        val root = runCatching { JSONObject(jsonBody) }.getOrNull() ?: return null
        val playability = root.optJSONObject("playabilityStatus")
        val status = playability?.optString("status").orEmpty()
        if (status == "OK") return null
        val reason = playability?.optString("reason")?.takeIf { it.isNotBlank() }
        val details = root.optJSONObject("videoDetails")
        val title = details?.optString("title").orEmpty()
        val artist = details?.optString("author").orEmpty()
        val durationSec = details?.optString("lengthSeconds")?.toIntOrNull()?.takeIf { it > 0 }
        if (status.isBlank() && title.isBlank()) return null
        return ExtractionResult(
            title = title,
            artist = artist,
            durationSec = durationSec,
            candidates = emptyList(),
            blockedStatus = status.ifBlank { null },
            blockedReason = reason,
        )
    }

    internal fun parsePlayerResponse(
        jsonBody: String,
        streamHeaders: Map<String, String> = mapOf("User-Agent" to VISIONOS_USER_AGENT),
        preferMusicContainer: Boolean = false,
        videoId: String? = null,
        contentPoToken: String? = null,
    ): ExtractionResult? {
        val root = runCatching { JSONObject(jsonBody) }.getOrNull() ?: return null
        val status = root.optJSONObject("playabilityStatus")?.optString("status").orEmpty()
        if (status != "OK") {
            return null
        }

        val details = root.optJSONObject("videoDetails")
        val title = details?.optString("title").orEmpty()
        val artist = details?.optString("author").orEmpty()
        val durationSec = details?.optString("lengthSeconds")?.toIntOrNull()?.takeIf { it > 0 }

        val streamingData = root.optJSONObject("streamingData") ?: return null
        val audioCandidates = mutableListOf<ExtractedCandidate>()
        val adaptive = streamingData.optJSONArray("adaptiveFormats")
        if (adaptive != null) {
            for (i in 0 until adaptive.length()) {
                val item = adaptive.optJSONObject(i) ?: continue
                val mime = item.optString("mimeType").orEmpty()
                if (!mime.startsWith("audio/", ignoreCase = true)) continue
                val clen = item.optString("contentLength").toLongOrNull()
                if (isStubContentLength(durationSec, clen)) continue
                val url = resolveItemUrl(item, videoId, contentPoToken) ?: continue

                val codec = when {
                    mime.contains("flac", ignoreCase = true) -> "flac"
                    mime.contains("opus", ignoreCase = true) || mime.contains("webm", ignoreCase = true) -> "opus"
                    else -> "m4a"
                }
                val bitrateBps = item.optInt("averageBitrate", 0).takeIf { it > 0 }
                    ?: item.optInt("bitrate", 0).takeIf { it > 0 }
                    ?: 128_000
                val kbps = if (bitrateBps > 1000) bitrateBps / 1000 else bitrateBps
                val sampleRateHz = item.optString("audioSampleRate").toIntOrNull()?.takeIf { it > 0 }
                val channels = item.optInt("audioChannels", 0).takeIf { it > 0 }

                audioCandidates += ExtractedCandidate(
                    url = url,
                    format = StreamFormat(
                        codec = codec,
                        kbps = kbps,
                        sampleRateHz = sampleRateHz,
                        channels = channels,
                        isLossless = codec == "flac"
                    ),
                    headers = streamHeaders,
                    isHls = false,
                    bitrateBps = bitrateBps
                )
            }
        }

        val sortedAudio = audioCandidates.sortedWith(
            compareByDescending<ExtractedCandidate> {
                preferMusicContainer && (it.format.codec == "m4a" || it.format.codec == "flac")
            }
                .thenByDescending { it.bitrateBps }
                .thenByDescending { !preferMusicContainer && it.format.codec == "opus" }
        )

        val muxedFallbacks = mutableListOf<ExtractedCandidate>()
        val formats = streamingData.optJSONArray("formats")
        if (formats != null && sortedAudio.isEmpty()) {
            for (i in 0 until formats.length()) {
                val item = formats.optJSONObject(i) ?: continue
                val mime = item.optString("mimeType").orEmpty()
                if (!mime.contains("mp4a", ignoreCase = true) &&
                    !mime.contains("opus", ignoreCase = true) &&
                    !mime.contains("audio", ignoreCase = true) &&
                    !mime.startsWith("video/", ignoreCase = true)
                ) continue
                val clen = item.optString("contentLength").toLongOrNull()
                if (isStubContentLength(durationSec, clen)) continue
                val url = resolveItemUrl(item, videoId, contentPoToken) ?: continue
                val codec = if (mime.contains("webm", ignoreCase = true)) "opus" else "m4a"
                val bitrateBps = item.optInt("bitrate", 128_000)
                muxedFallbacks += ExtractedCandidate(
                    url = url,
                    format = StreamFormat(codec = codec, kbps = 128, isLossless = false),
                    headers = streamHeaders,
                    isHls = false,
                    bitrateBps = bitrateBps
                )
            }
        }

        val hlsUrl = streamingData.optString("hlsManifestUrl").takeIf { it.isNotBlank() }
        val deduped = LinkedHashMap<String, ExtractedCandidate>()
        sortedAudio.forEach { deduped.putIfAbsent(it.url, it) }
        muxedFallbacks.forEach { deduped.putIfAbsent(it.url, it) }
        if (hlsUrl != null) {
            deduped.putIfAbsent(
                hlsUrl,
                ExtractedCandidate(
                    url = hlsUrl,
                    format = StreamFormat(codec = "m4a", kbps = 128, isLossless = false),
                    headers = streamHeaders,
                    isHls = true,
                    bitrateBps = 128_000
                )
            )
        }

        if (deduped.isEmpty()) return null
        return ExtractionResult(
            title = title,
            artist = artist,
            durationSec = durationSec,
            candidates = deduped.values.toList()
        )
    }

    private fun resolveItemUrl(
        item: JSONObject,
        videoId: String?,
        contentPoToken: String?,
    ): String? {
        val directUrl = item.optString("url").takeIf { it.isNotBlank() }
        var resolvedUrl = directUrl ?: run {
            val cipherRaw = item.optString("signatureCipher").takeIf { it.isNotBlank() }
                ?: item.optString("cipher").takeIf { it.isNotBlank() }
                ?: return null
            if (videoId.isNullOrBlank()) return null
            decodeSignatureCipherUrl(videoId, cipherRaw) ?: return null
        }

        if (!videoId.isNullOrBlank() && STREAM_N_PARAM_REGEX.containsMatchIn(resolvedUrl)) {
            resolvedUrl = withJsPlayerLock {
                runCatching {
                    YoutubeJavaScriptPlayerManager.getUrlWithThrottlingParameterDeobfuscated(videoId, resolvedUrl)
                }.getOrDefault(resolvedUrl)
            } ?: resolvedUrl
        }

        if (!contentPoToken.isNullOrBlank() && !resolvedUrl.contains("pot=")) {
            resolvedUrl = resolvedUrl.toHttpUrlOrNull()
                ?.newBuilder()
                ?.addQueryParameter("pot", contentPoToken)
                ?.build()
                ?.toString()
                ?: resolvedUrl
        }
        return resolvedUrl
    }

    internal fun decodeSignatureCipherUrl(videoId: String, cipherQuery: String): String? {
        val params = parseQueryParams(cipherQuery)
        val baseUrl = params["url"]?.takeIf { it.isNotBlank() } ?: return null
        val obfuscatedSig = params["s"]?.takeIf { it.isNotBlank() }
        val sigParam = params["sp"]?.takeIf { it.isNotBlank() } ?: "signature"
        if (obfuscatedSig == null) return baseUrl

        val decodedSig = withJsPlayerLock {
            runCatching {
                YoutubeJavaScriptPlayerManager.deobfuscateSignature(videoId, obfuscatedSig)
            }.getOrNull()
        } ?: return null

        return baseUrl.toHttpUrlOrNull()
            ?.newBuilder()
            ?.setQueryParameter(sigParam, decodedSig)
            ?.build()
            ?.toString()
    }

    internal fun stripBrowserConsentCookies(cookie: String): String =
        cookie.split(';')
            .map { it.trim() }
            .filter { pair ->
                if (pair.isEmpty()) return@filter false
                val name = pair.substringBefore('=').trim().uppercase(Locale.ROOT)
                name != "SOCS" && name != "CONSENT" && name != "PREF"
            }
            .joinToString("; ")

    internal fun parseQueryParams(rawQuery: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        rawQuery.split('&').forEach { pair ->
            if (pair.isBlank()) return@forEach
            val idx = pair.indexOf('=')
            val key = if (idx >= 0) pair.substring(0, idx) else pair
            val value = if (idx >= 0) pair.substring(idx + 1) else ""
            val decodedKey = runCatching { URLDecoder.decode(key, "UTF-8") }.getOrDefault(key)
            val decodedVal = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
            out[decodedKey] = decodedVal
        }
        return out
    }

    private val visitorLock = Any()

    @Volatile
    private var visitorCountry: String? = null

    @Volatile
    private var inFlightVisitorCountry: String? = null

    @Volatile
    private var inFlightVisitorFuture: java.util.concurrent.CompletableFuture<String?>? = null

    /**
     * Fetches or reuses visitorData using lock-free cache reads and single-flight
     * CompletableFuture coalescing so no JVM monitor lock is ever held across network I/O.
     */
    internal fun fetchOrReuseVisitorData(country: String): String? {
        if (isPlaybackRequestRateLimited()) return null
        return fetchOrReuseVisitorDataWith(visitorDataFetcherOverride ?: ::fetchVisitorDataFromNetwork)(country)
    }

    internal fun fetchOrReuseVisitorDataWith(
        fetcher: (String) -> String?
    ): (String) -> String? = { country ->
        val fastNow = System.currentTimeMillis()
        val fastCached = cachedVisitorData.takeIf { visitorCountry == country }
        val fastTtl = if (fastCached == null) VISITOR_FAILURE_TTL_MS else VISITOR_TTL_MS
        if (inFlightVisitorFuture == null &&
            visitorCountry == country &&
            visitorFetchedAtMs > 0L &&
            fastNow - visitorFetchedAtMs in 0 until fastTtl
        ) {
            fastCached
        } else {
            var isLeader = false
            var futureToAwait: java.util.concurrent.CompletableFuture<String?>? = null
            var immediateResult: String? = null
            var hasImmediate = false
            var fallbackCached: String? = null

            synchronized(visitorLock) {
                val freshNow = System.currentTimeMillis()
                val freshCached = cachedVisitorData.takeIf { visitorCountry == country }
                val ttl = if (freshCached == null) VISITOR_FAILURE_TTL_MS else VISITOR_TTL_MS
                if (inFlightVisitorCountry == country && inFlightVisitorFuture != null) {
                    futureToAwait = inFlightVisitorFuture
                    fallbackCached = freshCached
                } else if (visitorCountry == country && visitorFetchedAtMs > 0L && freshNow - visitorFetchedAtMs in 0 until ttl) {
                    immediateResult = freshCached
                    hasImmediate = true
                } else {
                    fallbackCached = freshCached
                    val created = java.util.concurrent.CompletableFuture<String?>()
                    inFlightVisitorCountry = country
                    inFlightVisitorFuture = created
                    futureToAwait = created
                    isLeader = true
                }
            }

            if (hasImmediate) {
                immediateResult
            } else if (!isLeader) {
                try {
                    futureToAwait?.get(6_500L, TimeUnit.MILLISECONDS) ?: fallbackCached
                } catch (_: Exception) {
                    fallbackCached
                }
            } else {
                val created = futureToAwait!!
                var resolved: String? = null
                try {
                    val fetched = fetcher(country)
                    synchronized(visitorLock) {
                        if (inFlightVisitorFuture === created) {
                            visitorCountry = country
                            visitorFetchedAtMs = System.currentTimeMillis()
                            resolved = fetched?.takeIf { it.isNotBlank() } ?: fallbackCached
                            cachedVisitorData = resolved
                        }
                    }
                } finally {
                    synchronized(visitorLock) {
                        if (inFlightVisitorFuture === created) {
                            inFlightVisitorFuture = null
                            inFlightVisitorCountry = null
                        }
                    }
                    created.complete(resolved)
                }
                resolved
            }
        }
    }

    private fun fetchVisitorDataFromNetwork(country: String): String? {
        val body = JSONObject().apply {
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", VISIONOS_CLIENT.clientName)
                    put("clientVersion", VISIONOS_CLIENT.clientVersion)
                    put("hl", "en")
                    put("gl", country)
                    for ((key, value) in VISIONOS_CLIENT.deviceFields) put(key, value)
                })
            })
        }.toString()
        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false")
            .cacheControl(CacheControl.FORCE_NETWORK)
            .header("User-Agent", VISIONOS_USER_AGENT)
            .header("Content-Type", "application/json")
            .header("X-YouTube-Client-Name", VISIONOS_CLIENT.clientId)
            .header("X-YouTube-Client-Version", VISIONOS_CLIENT.clientVersion)
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()

        return try {
            client.newCall(req).apply { timeout().timeout(6, TimeUnit.SECONDS) }.execute().use { resp ->
                if (resp.code == 429) recordPlaybackRateLimit(resp.header("Retry-After"))
                if (!resp.isSuccessful) return null
                val json = JSONObject(resp.body?.string().orEmpty())
                json.optJSONObject("responseContext")?.optString("visitorData")
                    ?.takeIf { it.isNotBlank() }
            }
        } catch (_: Exception) {
            null
        }
    }

    internal fun buildPlayerPayload(videoId: String, visitorData: String?, country: String): String =
        buildPayloadFor(VISIONOS_CLIENT, videoId, visitorData, country)
}
