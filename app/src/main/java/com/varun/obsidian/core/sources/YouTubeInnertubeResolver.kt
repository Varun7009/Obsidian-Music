package com.varun.obsidian.core.sources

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
    internal const val CLIENT_FAILURE_COOLDOWN_MS = 3L * 60L * 1000L
    private const val TRACK_CLIENT_EXCLUDE_MS = 10L * 60L * 1000L
    private const val MAX_CLIENT_SCOPES = 8
    private const val MAX_EXCLUDED_TRACKS = 128
    private const val WEB_MAX_RANGE_BYTES = 10L * 1024L * 1024L
    internal const val STATUS_SESSION_EXPIRED = "SESSION_EXPIRED"
    private const val SINGLE_FLIGHT_WAIT_MS = 22_000L
    internal const val HEDGE_DELAY_MS = 1_500L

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
        "com.google.ios.youtube/21.29.1 (iPhone16,2; U; CPU iOS 18_5 like Mac OS X;)"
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
    internal var poTokenAvailabilityProvider: () -> Boolean = { ObsidianPoTokenBridge.isAvailable() }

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

    private val IOS_CLIENT = PlayerClient(
        key = "IOS",
        clientName = "IOS",
        clientVersion = "20.10.4",
        clientId = "5",
        userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
        deviceFields = mapOf(
            "deviceMake" to "Apple",
            "deviceModel" to "iPhone16,2",
            "osName" to "iPhone",
            "osVersion" to "18.3.2.22D82",
        ),
        supportsPoToken = false,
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

    private fun isYouTubeMediaHost(url: String): Boolean {
        val host = url.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT)
            ?: runCatching { java.net.URI(url).host?.lowercase(Locale.ROOT) }.getOrNull()
            ?: return false
        return host.endsWith("googlevideo.com") ||
            host.endsWith("youtube.com") ||
            host.endsWith("youtu.be")
    }

    private fun profileForClientTag(tag: String): PlayerClient? = when {
        tag == "ANDROID_VR" -> ANDROID_VR_CLIENT
        tag == "ANDROID_MUSIC" -> ANDROID_MUSIC_CLIENT
        tag.startsWith("IOS") -> IOS_CLIENT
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
     * client encoded in the URL's `c=` parameter.
     */
    fun clientHeadersForStreamUrl(url: String): Map<String, String> {
        val tag = clientTagOfStreamUrl(url)
        if (tag == null) {
            return if (isYouTubeMediaHost(url)) IOS_CLIENT.mediaHeaders() else emptyMap()
        }
        profileForClientTag(tag)?.let { return it.mediaHeaders() }
        return if (isYouTubeMediaHost(url)) IOS_CLIENT.mediaHeaders() else emptyMap()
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

    private val client: OkHttpClient = com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
        .connectionPool(okhttp3.ConnectionPool(4, 30, TimeUnit.SECONDS))
        .callTimeout(9, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val jsPlayerLock = Any()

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

    internal fun recordPlaybackRateLimit(retryAfter: String?) {
        playbackRequestCooldown.record(retryAfter)
    }
    private val inFlightResolves = ConcurrentHashMap<ResolveFlightKey, java.util.concurrent.CompletableFuture<ExtractionResult?>>()
    private val excludedTrackClients = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()

    private fun currentScopeKey(authSession: AuthSession? = sessionProvider?.invoke()): ScopeKey {
        val netId = networkScopeProvider?.invoke()?.takeIf { it.isNotBlank() } ?: "default"
        val cookie = authSession?.cookie?.takeIf { it.isNotBlank() }
        val sessId = if (cookie != null) "auth:${cookie.hashCode()}" else "anon"
        return ScopeKey(networkId = netId, sessionId = sessId)
    }

    private fun healthForScope(scope: ScopeKey): ScopeClientHealth {
        if (scopedHealth.size >= MAX_CLIENT_SCOPES && !scopedHealth.containsKey(scope)) {
            scopedHealth.clear()
        }
        return scopedHealth.getOrPut(scope) { ScopeClientHealth() }
    }

    private fun throttled() = ExtractionResult("", "", null, emptyList(), blockedStatus = "RATE_LIMITED")

    internal fun isBotCheckMessage(text: String?): Boolean {
        val msg = text.orEmpty()
        if (msg.isBlank()) return false
        return msg.contains("not a bot", ignoreCase = true) ||
            msg.contains("recaptcha", ignoreCase = true) ||
            msg.contains("human verification", ignoreCase = true) ||
            msg.contains("unusual traffic", ignoreCase = true) ||
            msg.contains("robot", ignoreCase = true)
    }

    /** Rejects impossibly small stub payloads (< 12 kbps total, e.g. 127 KB for a 250s track). */
    fun isStubContentLength(durationSec: Int?, contentLength: Long?): Boolean {
        val dur = durationSec ?: return false
        val clen = contentLength ?: return false
        return dur >= 30 && clen in 1L until (dur.toLong() * 1500L)
    }

    /** Clears cached visitor session & client cooldowns when the underlying network route changes. */
    fun onNetworkChanged() {
        synchronized(visitorLock) {
            cachedVisitorData = null
            visitorFetchedAtMs = 0L
            visitorCountry = null
        }
        scopedHealth.clear()
    }

    /** Clears session-scoped client state when the user signs in or out of YouTube. */
    fun onSessionChanged() {
        synchronized(visitorLock) {
            cachedVisitorData = null
            visitorFetchedAtMs = 0L
            visitorCountry = null
        }
        scopedHealth.clear()
        excludedTrackClients.clear()
        ObsidianPoTokenBridge.onSessionChanged()
    }

    fun excludeClientForTrack(videoId: String, clientTagOrKey: String?) {
        val cleanId = videoId.trim()
        val rawTag = clientTagOrKey?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return
        val normalizedKey = profileForClientTag(rawTag)?.key ?: rawTag
        if (excludedTrackClients.size >= MAX_EXCLUDED_TRACKS && !excludedTrackClients.containsKey(cleanId)) {
            excludedTrackClients.clear()
        }
        val map = excludedTrackClients.getOrPut(cleanId) { ConcurrentHashMap() }
        map[normalizedKey] = clockMs() + TRACK_CLIENT_EXCLUDE_MS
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
        val excluded = excludedKeysForTrack(cleanId, now)
        return CLIENTS.any { c ->
            c.key !in excluded && ((health?.cooldownUntilMs?.get(c.key) ?: 0L) <= now)
        }
    }

    private fun excludedKeysForTrack(videoId: String, nowMs: Long = clockMs()): Set<String> {
        val map = excludedTrackClients[videoId] ?: return emptySet()
        map.entries.removeIf { it.value <= nowMs }
        return map.keys.toSet()
    }

    fun ensureVisitorData(country: String = "US"): String? {
        sessionProvider?.invoke()?.visitorData?.takeIf { it.isNotBlank() }?.let { return it }
        return fetchOrReuseVisitorData(country)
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
        prioritizeAuth: Boolean,
        poTokenAvailable: Boolean,
        preferredKey: String?,
        excludedKeys: Set<String>,
        cooldownUntilByClient: Map<String, Long>,
        nowMs: Long,
    ): List<PlayerClient> {
        if (hasSession && prioritizeAuth) {
            val cookieAll = CLIENTS.filter { it.supportsCookie }
            // Keep non-PoToken cookie clients ahead of Web clients when PO token minting is unavailable.
            val orderedCookieBase = if (poTokenAvailable) {
                cookieAll
            } else {
                cookieAll.filter { !it.requiresPoToken } + cookieAll.filter { it.requiresPoToken }
            }
            val promotedCookie = if (preferredKey != null) {
                val pref = orderedCookieBase.firstOrNull {
                    it.key == preferredKey && (poTokenAvailable || !it.requiresPoToken)
                }
                if (pref != null) listOf(pref) + orderedCookieBase.filter { it.key != pref.key } else orderedCookieBase
            } else {
                orderedCookieBase
            }
            val activeCookie = promotedCookie.filter { c ->
                c.key !in excludedKeys && (cooldownUntilByClient[c.key] ?: 0L) <= nowMs &&
                    (poTokenAvailable || !c.requiresPoToken)
            }.ifEmpty {
                // Ensure a signed-in user never ends up with zero cookie-supporting clients.
                val nonExcludedCookie = promotedCookie.filter { c -> c.key !in excludedKeys }
                val recoveryPool = nonExcludedCookie.ifEmpty { promotedCookie }
                val fallbackCookie = recoveryPool
                    .filter { !it.requiresPoToken }
                    .minByOrNull { cooldownUntilByClient[it.key] ?: 0L }
                    ?: recoveryPool.minByOrNull { cooldownUntilByClient[it.key] ?: 0L }
                listOfNotNull(fallbackCookie)
            }

            val anonAll = CLIENTS.filter { !it.supportsCookie }
            val activeAnon = anonAll.filter { c ->
                c.key !in excludedKeys && (cooldownUntilByClient[c.key] ?: 0L) <= nowMs
            }
            return activeCookie + activeAnon
        }

        val anonEligible = CLIENTS.filter { it.key != ANDROID_MUSIC_CLIENT.key }
        val orderedAnonBase = if (poTokenAvailable) {
            anonEligible
        } else {
            anonEligible.filter { !it.requiresPoToken } + anonEligible.filter { it.requiresPoToken }
        }
        val withPreferred = if (preferredKey != null) {
            val pref = orderedAnonBase.firstOrNull {
                it.key == preferredKey && (poTokenAvailable || !it.requiresPoToken)
            }
            if (pref != null) listOf(pref) + orderedAnonBase.filter { it.key != pref.key } else orderedAnonBase
        } else {
            orderedAnonBase
        }
        return withPreferred.filter { c ->
            c.key !in excludedKeys && (cooldownUntilByClient[c.key] ?: 0L) <= nowMs &&
                (poTokenAvailable || !c.requiresPoToken)
        }.ifEmpty {
            // Keep one least-cooled-down probe client so track-level blocks still report accurate status.
            val nonExcluded = withPreferred.filter { it.key !in excludedKeys }.ifEmpty { withPreferred }
            listOfNotNull(
                nonExcluded.filter { !it.requiresPoToken }.minByOrNull { cooldownUntilByClient[it.key] ?: 0L }
                    ?: nonExcluded.minByOrNull { cooldownUntilByClient[it.key] ?: 0L }
            )
        }
    }

    internal fun orderedClientKeysForTest(
        hasSession: Boolean,
        prioritizeAuth: Boolean,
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

    private fun markClientFailed(key: String, scope: ScopeKey) {
        val health = healthForScope(scope)
        health.cooldownUntilMs[key] = clockMs() + CLIENT_FAILURE_COOLDOWN_MS
        if (health.preferredClientKey == key) {
            health.preferredClientKey = null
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
    ): PlayerOutcome {
        val activeCookie = if (useCookie && playerClient.supportsCookie) authSession?.cookie?.takeIf { it.isNotBlank() } else null
        val poTokenPair = if (playerClient.supportsPoToken && !visitorData.isNullOrBlank() &&
            (playerClient.requiresPoToken || activeCookie == null)
        ) {
            ObsidianPoTokenBridge.mintBlocking(videoId, visitorData, activeCookie)
        } else {
            null
        }
        if (playerClient.requiresPoToken && poTokenPair == null) {
            // Skip PoToken-mandatory web clients cleanly when WebView minter is unavailable or timed out.
            return PlayerOutcome.PoTokenUnavailable
        }

        val signatureTimestamp = if (playerClient.requiresSignatureTimestamp) {
            obtainSignatureTimestamp(videoId)
        } else {
            null
        }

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

        playerClient.origin?.let { origin ->
            reqBuilder.header("Origin", origin)
            reqBuilder.header("X-Origin", origin)
            reqBuilder.header("Referer", "$origin/")
        }

        // Send consent cookie only to web-shaped clients; mobile app clients reject/distrust browser SOCS cookies.
        if (activeCookie != null || playerClient.origin != null) {
            val effectiveCookie = com.varun.obsidian.core.music.MusicService.resolveEffectiveCookie(
                userCookie = activeCookie,
                forceAnonymous = activeCookie == null,
            )
            reqBuilder.header("Cookie", effectiveCookie)
        }
        if (activeCookie != null && authSession != null) {
            val authOrigin = playerClient.origin ?: YOUTUBE_ORIGIN
            authSession.sapisidHashFor?.invoke(authOrigin)?.let { reqBuilder.header("Authorization", it) }
            authSession.authUser?.takeIf { it.isNotBlank() && it.all(Char::isDigit) }
                ?.let { reqBuilder.header("X-Goog-AuthUser", it) }
            authSession.pageId?.takeIf { it.isNotBlank() && it != "null" && it != "undefined" }
                ?.let { reqBuilder.header("X-Goog-PageId", it) }
        }
        if (!visitorData.isNullOrBlank()) {
            reqBuilder.header("X-Goog-Visitor-Id", visitorData)
        }

        val req = reqBuilder
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()

        if (isPlaybackRequestRateLimited()) return PlayerOutcome.Throttled
        return try {
            client.newCall(req).execute().use { resp ->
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
                    val errorBody = if (resp.code == 400 || resp.code == 403) {
                        runCatching { resp.body?.string().orEmpty() }.getOrDefault("")
                    } else ""
                    val (errStatus, errSummary) = extractHttpErrorSummary(errorBody)
                    val suffix = if (errSummary.isNotBlank()) " (gl=$country: $errSummary)" else ""
                    ObsidianLog.w(TAG, "${playerClient.clientName} player HTTP ${resp.code} for $videoId$suffix")
                    PlayerOutcome.HttpFailure(resp.code, errStatus, errSummary, resp.header("Retry-After"))
                }
            }
        } catch (e: Exception) {
            ObsidianLog.w(TAG, "${playerClient.clientName} player error for $videoId: ${ObsidianLog.describe(e)}")
            PlayerOutcome.Failed
        }
    }

    private fun obtainSignatureTimestamp(videoId: String): Int? = synchronized(jsPlayerLock) {
        runCatching { YoutubeJavaScriptPlayerManager.getSignatureTimestamp(videoId) }.getOrNull()
    }

    private fun isMoreInformativeBlocked(candidate: ExtractionResult, current: ExtractionResult?): Boolean {
        if (current == null) return true
        val candidateBot = candidate.blockedReason.orEmpty().contains("bot", ignoreCase = true)
        val currentBot = current.blockedReason.orEmpty().contains("bot", ignoreCase = true)
        if (candidateBot != currentBot) return candidateBot
        return current.blockedReason.isNullOrBlank() && !candidate.blockedReason.isNullOrBlank()
    }

    fun resolve(
        videoId: String,
        preferMusicContainer: Boolean = false,
        region: String = Locale.getDefault().country
    ): ExtractionResult? {
        val cleanId = videoId.trim()
        if (!YOUTUBE_VIDEO_ID_REGEX.matches(cleanId)) return null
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
            return runCatching { existing.get(SINGLE_FLIGHT_WAIT_MS, TimeUnit.MILLISECONDS) }.getOrNull()
        }
        val created = java.util.concurrent.CompletableFuture<ExtractionResult?>()
        val raced = inFlightResolves.putIfAbsent(flightKey, created)
        if (raced != null) {
            return runCatching { raced.get(SINGLE_FLIGHT_WAIT_MS, TimeUnit.MILLISECONDS) }.getOrNull()
        }
        return try {
            resolveWithAnonymousHedge(
                cleanId = cleanId,
                preferMusicContainer = preferMusicContainer,
                initialCountry = initialCountry,
                scopeKey = initialScope,
            ).also { created.complete(it) }
        } catch (t: Throwable) {
            created.complete(null)
            if (t is Exception) {
                ObsidianLog.w(TAG, "InnerTube resolve error for $cleanId: ${ObsidianLog.describe(t)}")
                null
            } else {
                throw t
            }
        } finally {
            inFlightResolves.remove(flightKey, created)
        }
    }

    private fun resolveWithAnonymousHedge(
        cleanId: String,
        preferMusicContainer: Boolean,
        initialCountry: String,
        scopeKey: ScopeKey,
    ): ExtractionResult? {
        val hedgeEnabled = anonymousHedgeOverride ?: (playerExecutorOverride == null)
        if (!hedgeEnabled) {
            return resolveInternal(cleanId, preferMusicContainer, initialCountry, scopeKey)
        }

        val stopSignal = java.util.concurrent.atomic.AtomicBoolean(false)
        val primaryOnAnonVisionOs = java.util.concurrent.atomic.AtomicBoolean(false)
        val hedgeDelayMs = (hedgeDelayMsOverride ?: HEDGE_DELAY_MS).coerceAtLeast(1L)
        val primaryFuture = try {
            java.util.concurrent.CompletableFuture.supplyAsync(
                { resolveInternal(cleanId, preferMusicContainer, initialCountry, scopeKey, stopSignal, primaryOnAnonVisionOs) },
                hedgeExecutor,
            )
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            return resolveInternal(cleanId, preferMusicContainer, initialCountry, scopeKey, stopSignal, primaryOnAnonVisionOs)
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

        val shouldHedge = !isPlaybackRequestRateLimited() &&
            !primaryOnAnonVisionOs.get() &&
            VISIONOS_CLIENT.key !in excludedKeysForTrack(cleanId, clockMs())
        if (!shouldHedge) {
            return runCatching { primaryFuture.get(SINGLE_FLIGHT_WAIT_MS, TimeUnit.MILLISECONDS) }.getOrNull()
        }

        ObsidianLog.d(TAG, "$cleanId: no playable stream after ${hedgeDelayMs}ms; hedging anonymous VISIONOS")
        val hedgeFuture = try {
            java.util.concurrent.CompletableFuture.supplyAsync(
                { resolveAnonymousVisionOs(cleanId, preferMusicContainer, initialCountry, scopeKey, stopSignal) },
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
        )
        if (stopSignal.get()) return null
        when (outcome) {
            is PlayerOutcome.Success -> {
                val result = outcome.result
                if (result != null && result.candidates.isNotEmpty()) {
                    val verified = verifyCandidatesWithProbe(cleanId, VISIONOS_CLIENT, result)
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
    ): ExtractionResult? {
        val nowMs = clockMs()
        val health = healthForScope(scopeKey)
        if (isPlaybackRequestRateLimited()) return throttled()
        var country = initialCountry
        var bestBlocked: ExtractionResult? = null
        val authSession = sessionProvider?.invoke()
        val hasCookie = !authSession?.cookie.isNullOrBlank()
        val excludedForTrack = excludedKeysForTrack(cleanId, nowMs)
        var poTokenAvailable = poTokenAvailabilityProvider()

        val clientsToTry = orderedClientsForTieredSelection(
            hasSession = hasCookie,
            prioritizeAuth = hasCookie,
            poTokenAvailable = poTokenAvailable,
            preferredKey = health.preferredClientKey,
            excludedKeys = excludedForTrack,
            cooldownUntilByClient = health.cooldownUntilMs,
            nowMs = nowMs,
        )
        var cookieSessionActive = hasCookie

        for (playerClient in clientsToTry) {
            if (stopSignal?.get() == true) return null
            if (!poTokenAvailable && playerClient.requiresPoToken) continue
            // If a signed-in user loses valid session mid-loop or all cookie clients are done, stop sending stale cookies.
            val activeSession = if (cookieSessionActive && playerClient.supportsCookie) authSession else null
            val useCookie = activeSession != null
            val needsVisitor = playerClient.supportsPoToken || playerClient.key == VISIONOS_CLIENT.key
            var visitorRetried = false
            var attempt = 0

            while (attempt < 2) {
                if (stopSignal?.get() == true) return null
                if (isPlaybackRequestRateLimited()) return throttled()
                if (playerClient.key == VISIONOS_CLIENT.key && !useCookie) {
                    anonVisionOsActive?.set(true)
                }
                attempt++
                val visitor = if (needsVisitor) {
                    (activeSession?.visitorData)
                        ?.takeIf { it.isNotBlank() }
                        ?: fetchOrReuseVisitorData(country)
                } else null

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
                )
                when (outcome) {
                    is PlayerOutcome.Success -> {
                        val result = outcome.result
                        if (result != null && result.candidates.isNotEmpty()) {
                            val verified = verifyCandidatesWithProbe(cleanId, playerClient, result)
                            if (verified != null) {
                                activeSession?.onCookieAccepted?.invoke(activeSession.cookie)
                                markClientHealthy(playerClient.key, scopeKey)
                                return verified
                            }
                            excludeClientForTrack(cleanId, playerClient.key)
                            break
                        }
                        val status = result?.blockedStatus
                        val reason = result?.blockedReason
                        if (status.equals("RATE_LIMITED", ignoreCase = true)) {
                            recordPlaybackRateLimit(null)
                            return throttled()
                        }
                        if (status == "FAILED_PRECONDITION" && country != "US" && attempt < 2) {
                            country = "US"
                            continue
                        }
                        if (result != null && (!status.isNullOrBlank() || !reason.isNullOrBlank())) {
                            if (isMoreInformativeBlocked(result, bestBlocked)) bestBlocked = result
                        }
                        val isBotOrRateBlock = isBotCheckMessage(reason) || status == "RATE_LIMITED"
                        if (!isBotOrRateBlock &&
                            needsVisitor &&
                            !useCookie &&
                            !visitorRetried &&
                            !visitor.isNullOrBlank() &&
                            playerClient.key == VISIONOS_CLIENT.key &&
                            (status == "LOGIN_REQUIRED" || status == "BAD_REQUEST")
                        ) {
                            invalidateVisitorData(country, visitor)
                            visitorRetried = true
                            continue
                        }

                        val isClearLoginReject = status.equals("LOGIN_REQUIRED", ignoreCase = true) &&
                            !isBotOrRateBlock &&
                            !reason.orEmpty().contains("confirm your age", ignoreCase = true) &&
                            !reason.orEmpty().contains("age-restricted", ignoreCase = true)

                        if (activeSession != null && isClearLoginReject) {
                            markClientFailed(playerClient.key, scopeKey)
                            val expired = activeSession.onCookieRejected?.invoke(playerClient.key, activeSession.cookie) == true
                            if (expired) {
                                cookieSessionActive = false
                                return ExtractionResult(
                                    title = result?.title.orEmpty(),
                                    artist = result?.artist.orEmpty(),
                                    durationSec = result?.durationSec,
                                    candidates = emptyList(),
                                    blockedStatus = STATUS_SESSION_EXPIRED,
                                    blockedReason = "Your YouTube session expired. Sign in to YouTube again.",
                                )
                            }
                        } else if (isBotOrRateBlock || status.equals("LOGIN_REQUIRED", ignoreCase = true)) {
                            markClientFailed(playerClient.key, scopeKey)
                        }

                        ObsidianLog.w(
                            TAG,
                            "${playerClient.clientName} blocked for $cleanId: status=$status reason=${reason.orEmpty().take(120)}"
                        )
                        break
                    }
                    is PlayerOutcome.HttpFailure -> {
                        if (outcome.code == 429) {
                            recordPlaybackRateLimit(outcome.retryAfter)
                            return throttled()
                        }
                        if ((outcome.code == 401 || outcome.code == 403) && activeSession != null) {
                            markClientFailed(playerClient.key, scopeKey)
                            if (!isBotCheckMessage(outcome.summary)) {
                                val expired = activeSession.onCookieRejected?.invoke(playerClient.key, activeSession.cookie) == true
                                if (expired) {
                                    cookieSessionActive = false
                                    return ExtractionResult(
                                        title = bestBlocked?.title.orEmpty(),
                                        artist = bestBlocked?.artist.orEmpty(),
                                        durationSec = bestBlocked?.durationSec,
                                        candidates = emptyList(),
                                        blockedStatus = STATUS_SESSION_EXPIRED,
                                        blockedReason = "Your YouTube session expired. Sign in to YouTube again.",
                                    )
                                }
                            }
                            break
                        }
                        if (outcome.code == 400 && needsVisitor && attempt < 2) {
                            val isRegionPrecondition = outcome.errorStatus == "FAILED_PRECONDITION" && country != "US"
                            val retryCountry = if (isRegionPrecondition) "US" else country
                            invalidateVisitorData(country, visitor)
                            if (isRegionPrecondition) country = retryCountry
                            visitorRetried = true
                            continue
                        }
                        markClientFailed(playerClient.key, scopeKey)
                        break
                    }
                    PlayerOutcome.Throttled -> return throttled()
                    PlayerOutcome.PoTokenUnavailable -> {
                        poTokenAvailable = false
                        break
                    }
                    PlayerOutcome.Failed -> {
                        markClientFailed(playerClient.key, scopeKey)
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
    ): ExtractionResult? {
        if (!StreamHealthProber.enabled) return result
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
        val rejectedUrls = HashSet<String>()
        var sawUnreachable = false

        for (candidate in probeOrder) {
            when (StreamHealthProber.probe(candidate.url, candidate.headers, isHls = candidate.isHls, allowVideoMime = true)) {
                StreamHealthProber.Verdict.OK -> {
                    workingPrimary = candidate
                    break
                }
                StreamHealthProber.Verdict.REFUSED -> {
                    rejectedUrls += candidate.url
                }
                StreamHealthProber.Verdict.UNREACHABLE -> {
                    rejectedUrls += candidate.url
                    sawUnreachable = true
                }
            }
        }

        if (workingPrimary == null) {
            ObsidianLog.w(
                TAG,
                "${playerClient.clientName} candidates failed pre-flight probe for $videoId (unreachable=$sawUnreachable); trying next client"
            )
            return null
        }

        val orderedRemaining = buildList {
            add(workingPrimary)
            // When progressive probes were explicitly REFUSED (403) and HLS succeeded, drop any remaining
            // unprobed progressive formats from the same client response so ExoPlayer opens HLS directly.
            val dropUnprobedProgressive = workingPrimary.isHls && progressive.any { it.url in rejectedUrls }
            result.candidates.forEach { cand ->
                if (cand !== workingPrimary &&
                    cand.url !in rejectedUrls &&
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
            resolvedUrl = synchronized(jsPlayerLock) {
                runCatching {
                    YoutubeJavaScriptPlayerManager.getUrlWithThrottlingParameterDeobfuscated(videoId, resolvedUrl)
                }.getOrDefault(resolvedUrl)
            }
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

        val decodedSig = synchronized(jsPlayerLock) {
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
    private fun fetchOrReuseVisitorData(country: String): String? =
        fetchOrReuseVisitorDataWith { fetchCountry ->
            visitorDataFetcherOverride?.invoke(fetchCountry) ?: fetchVisitorDataFromNetwork(fetchCountry)
        }(country)

    internal fun fetchOrReuseVisitorDataWith(
        fetcher: (String) -> String?
    ): (String) -> String? = { country ->
        val fastNow = System.currentTimeMillis()
        val fastCached = cachedVisitorData.takeIf { visitorCountry == country }
        val fastTtl = if (fastCached == null) 30_000L else VISITOR_TTL_MS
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
                val ttl = if (freshCached == null) 30_000L else VISITOR_TTL_MS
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
                    futureToAwait?.get(4_500L, TimeUnit.MILLISECONDS) ?: fallbackCached
                } catch (_: Exception) {
                    fallbackCached
                }
            } else {
                val created = futureToAwait!!
                var resolved: String? = fallbackCached
                try {
                    val fetched = fetcher(country)
                    synchronized(visitorLock) {
                        visitorCountry = country
                        visitorFetchedAtMs = System.currentTimeMillis()
                        if (!fetched.isNullOrBlank()) {
                            cachedVisitorData = fetched
                            resolved = fetched
                        } else {
                            cachedVisitorData = fallbackCached
                            resolved = fallbackCached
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
            .header("Cookie", com.varun.obsidian.core.music.MusicService.DEFAULT_CONSENT_COOKIE)
            .header("X-YouTube-Client-Name", VISIONOS_CLIENT.clientId)
            .header("X-YouTube-Client-Version", VISIONOS_CLIENT.clientVersion)
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()

        return try {
            client.newCall(req).apply { timeout().timeout(3, TimeUnit.SECONDS) }.execute().use { resp ->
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
