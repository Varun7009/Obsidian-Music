package com.varun.obsidian.core.sources.addon

import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class AddonClient(
    rawBaseUrl: String,
    private val customHeaders: Map<String, String> = emptyMap(),
    private val onStatusChanged: (() -> Unit)? = null,
) {

    class HttpStatusException(val code: Int, message: String) : IllegalStateException(message)

    val baseUrl: String = normalizeBase(rawBaseUrl)
    private val baseQueryParams: List<Pair<String, String>> = rawBaseUrl.trim().toHttpUrlOrNull()?.let { http ->
        (0 until http.querySize).map { i -> http.queryParameterName(i) to (http.queryParameterValue(i) ?: "") }
    } ?: emptyList()

    companion object {
        private const val TAG = "AddonClient"
        const val TIER_LOSSLESS = "lossless"
        const val TIER_HIGH = "high"
        const val TIER_LOW = "low"
        const val QUALITY_KEY = "quality"
        const val ATMOS_KEY = "atmos"
        private const val AUTH_BLOCK_COOLDOWN_MS = 60_000L
        private const val AUTH_BACKOFF_STEP2_MS = 3 * 60_000L
        private const val AUTH_BACKOFF_MAX_MS = 10 * 60_000L
        private const val RATE_LIMIT_COOLDOWN_MS = 60_000L
        private const val SERVICE_UNAVAILABLE_COOLDOWN_MS = 60_000L
        private const val TRANSIENT_COOLDOWN_MS = 45_000L
        private const val TRANSIENT_FAILURE_THRESHOLD = 3
        private const val MAX_REDIRECTS = 5
        private const val ADDON_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        /**
         * Resolves a redirect [location] against [requestUrl] while preserving any leading token/path
         * prefix from [baseUrl] (e.g. `/<token>` before `/music/...`) if an intermediate balancer
         * strips that prefix when forwarding to a worker host.
         */
        internal fun resolveRedirectUrl(
            baseUrl: String,
            requestUrl: okhttp3.HttpUrl,
            location: String,
        ): okhttp3.HttpUrl? {
            val resolved = requestUrl.resolve(location) ?: return null
            val baseHttp = baseUrl.toHttpUrlOrNull() ?: return resolved
            val baseSegs = baseHttp.encodedPathSegments.filter { it.isNotEmpty() }
            if (baseSegs.size < 2) return resolved
            val reqSegs = requestUrl.encodedPathSegments.filter { it.isNotEmpty() }
            if (reqSegs.size <= baseSegs.size || reqSegs.subList(0, baseSegs.size) != baseSegs) {
                return resolved
            }
            val locSegs = resolved.encodedPathSegments.filter { it.isNotEmpty() }
            for (k in 1 until baseSegs.size) {
                if (locSegs == reqSegs.subList(k, reqSegs.size)) {
                    val restoredPath = "/" + (baseSegs.subList(0, k) + locSegs).joinToString("/")
                    return resolved.newBuilder().encodedPath(restoredPath).build()
                }
            }
            return resolved
        }

        fun normalizeBase(rawUrl: String): String =
            rawUrl.trim()
                .substringBefore('?')
                .trimEnd('/')
                .replace(Regex("/manifest\\.json$", RegexOption.IGNORE_CASE), "")
                .trimEnd('/')

        /** Normalizes addon URLs for storage while keeping query credentials/tokens intact. */
        fun normalizeStoredUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim()
            val cleanBase = normalizeBase(trimmed)
            val query = trimmed.substringAfter('?', missingDelimiterValue = "").trim()
            return if (query.isNotEmpty() && cleanBase.isNotEmpty()) "$cleanBase?$query" else cleanBase
        }

        fun manifestUrl(base: String): String = "$base/manifest.json"

        internal fun isSystemicPerTrackFailure(error: Throwable): Boolean {
            if (error is org.json.JSONException ||
                error is java.net.UnknownHostException ||
                error is java.net.SocketTimeoutException ||
                error is java.net.ConnectException ||
                error is javax.net.ssl.SSLException
            ) {
                return true
            }
            val msg = error.message.orEmpty().lowercase(java.util.Locale.ROOT)
            return msg.contains("non-json") ||
                msg.contains("not valid json") ||
                msg.contains("invalid json") ||
                msg.contains("<!doctype") ||
                msg.contains("<html") ||
                msg.contains("empty response") ||
                msg.contains("timed out")
        }

        internal fun parseJsonObjectSafe(body: String): JSONObject {
            val trimmed = body.trimStart()
            if (!trimmed.startsWith("{")) {
                throw IllegalStateException("Addon returned non-JSON payload (${trimmed.take(40).replace('\n', ' ')})")
            }
            return JSONObject(trimmed)
        }

        internal data class ErrorSummary(
            val isRejected: Boolean,
            val reason: String,
        )

        internal fun isAllowedUrlScheme(url: okhttp3.HttpUrl): Boolean {
            if (url.scheme.equals("https", ignoreCase = true)) return true
            if (!url.scheme.equals("http", ignoreCase = true)) return false
            val host = url.host.lowercase(java.util.Locale.ROOT)
            if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]" || host.endsWith(".local")) {
                return true
            }
            val octets = host.split('.')
            if (octets.size == 4) {
                val a = octets[0].toIntOrNull()
                val b = octets[1].toIntOrNull()
                if (a != null && b != null && octets.all { it.toIntOrNull() in 0..255 }) {
                    return a == 10 || (a == 192 && b == 168) || (a == 172 && b in 16..31)
                }
            }
            return false
        }

        internal fun followRedirectsPreservingPrefix(
            chain: okhttp3.Interceptor.Chain,
            baseUrl: String,
            initialRequest: Request,
            maxRedirects: Int = MAX_REDIRECTS,
        ): okhttp3.Response {
            var req = initialRequest
            var response = chain.proceed(req)
            var redirects = 0
            while (response.isRedirect && redirects < maxRedirects) {
                val location = response.header("Location") ?: break
                val nextUrl = resolveRedirectUrl(baseUrl, req.url, location) ?: break
                val status = response.code
                response.close()
                if (!isAllowedUrlScheme(nextUrl)) {
                    throw IllegalStateException("Insecure HTTP redirect blocked (${nextUrl.host}) — HTTPS required")
                }
                redirects++
                val nextBuilder = req.newBuilder().url(nextUrl)
                if (status != 307 && status != 308 && req.method != "GET" && req.method != "HEAD") {
                    nextBuilder.method("GET", null)
                }
                if (nextUrl.host != req.url.host) {
                    nextBuilder.removeHeader("Authorization")
                }
                req = nextBuilder.build()
                response = chain.proceed(req)
            }
            return response
        }

        internal fun extractErrorMessage(json: JSONObject): String? {
            val subsonic = json.optJSONObject("subsonic-response")
            if (subsonic != null) {
                val status = subsonic.optString("status", "")
                if (!status.equals("ok", ignoreCase = true)) {
                    val errObj = subsonic.optJSONObject("error")
                    val errMsg = errObj?.optString("message", "").orEmpty().trim()
                    val errCode = errObj?.optInt("code", 0) ?: 0
                    val codeSuffix = if (errCode > 0) " (code $errCode)" else ""
                    return "Subsonic error$codeSuffix: ${errMsg.ifBlank { status.ifBlank { "request failed" } }}"
                }
            }
            if (json.has("error") && !json.isNull("error")) {
                val errVal = json.opt("error")
                val errText = when (errVal) {
                    is JSONObject -> errVal.optString("message", "").ifBlank { errVal.optString("error", "") }
                    is Boolean -> if (errVal) json.optString("message", "").ifBlank { "error" } else ""
                    else -> errVal?.toString().orEmpty()
                }.trim()
                if (errText.isNotBlank() && !errText.equals("false", ignoreCase = true) && !errText.equals("null", ignoreCase = true)) {
                    return "Addon error: $errText"
                }
            }
            val statusStr = json.optString("status", "").trim().lowercase(java.util.Locale.ROOT)
            if (statusStr in setOf("error", "fail", "failed", "not_found")) {
                val msg = json.optString("message", "").ifBlank { json.optString("detail", "") }.trim()
                return "Addon error: ${msg.ifBlank { statusStr }}"
            }
            val hasTrackKeys = listOf(
                "subsonic-response", "Items", "tracks", "items", "results",
                "songs", "records", "entries", "list", "data", "result", "payload", "response",
                "resources", "id", "ServerName"
            ).any { json.has(it) }
            if (!hasTrackKeys) {
                val detail = json.optString("detail", "").trim()
                if (detail.isNotBlank()) return "Addon error: $detail"
            }
            return null
        }

        internal fun describeError(error: Throwable, context: String? = null): ErrorSummary {
            val rawMsg = error.message.orEmpty().trim()
            val code = (error as? HttpStatusException)?.code
                ?: Regex("""\bHTTP\s+(\d{3})\b""", RegexOption.IGNORE_CASE)
                    .find(rawMsg)
                    ?.groupValues
                    ?.getOrNull(1)
                    ?.toIntOrNull()

            val summary = when {
                code == 401 || code == 403 -> ErrorSummary(
                    isRejected = true,
                    reason = "Auth failed (HTTP $code) — check credentials or token",
                )
                code == 404 || code == 410 -> ErrorSummary(
                    isRejected = true,
                    reason = "Not found (HTTP $code) — addon or endpoint missing",
                )
                code == 400 || code == 422 -> ErrorSummary(
                    isRejected = true,
                    reason = "Invalid request (HTTP $code)",
                )
                code == 429 -> ErrorSummary(
                    isRejected = false,
                    reason = "Rate limited (HTTP 429)",
                )
                code != null && code in 500..599 -> ErrorSummary(
                    isRejected = false,
                    reason = "Server error (HTTP $code)",
                )
                code != null -> ErrorSummary(
                    isRejected = code in 400..499,
                    reason = "HTTP $code error",
                )
                error is java.net.UnknownHostException -> ErrorSummary(
                    isRejected = false,
                    reason = "Host not found (DNS lookup failed)",
                )
                error is java.net.SocketTimeoutException -> ErrorSummary(
                    isRejected = false,
                    reason = "Connection timed out",
                )
                error is java.net.ConnectException -> ErrorSummary(
                    isRejected = false,
                    reason = "Connection refused by server",
                )
                error is javax.net.ssl.SSLException -> ErrorSummary(
                    isRejected = true,
                    reason = "SSL/TLS certificate error",
                )
                error is IllegalArgumentException -> ErrorSummary(
                    isRejected = true,
                    reason = rawMsg.ifBlank { "Invalid addon URL" },
                )
                else -> {
                    val lower = rawMsg.lowercase(java.util.Locale.ROOT)
                    val isPayloadRejection = lower.contains("non-json") ||
                        lower.contains("not valid json") ||
                        lower.contains("invalid json") ||
                        lower.contains("unrecognized json") ||
                        lower.contains("declares [") ||
                        lower.contains("addon error:") ||
                        lower.contains("subsonic error") ||
                        lower.contains("empty response") ||
                        lower.contains("json object") ||
                        lower.contains("https required") ||
                        lower.contains("insecure http") ||
                        lower.contains("fake lossless") ||
                        lower.contains("identical") ||
                        lower.contains("video, not")
                    ErrorSummary(
                        isRejected = isPayloadRejection,
                        reason = rawMsg.ifBlank { "Connection failed" },
                    )
                }
            }
            val prefixed = if (!context.isNullOrBlank() && !summary.reason.startsWith(context, ignoreCase = true)) {
                "$context: ${summary.reason}"
            } else {
                summary.reason
            }
            return summary.copy(reason = prefixed)
        }

        internal fun matchTier(
            wanted: String,
            options: List<String>,
            wantsDolbyAtmos: Boolean = false,
        ): String? {
            if (options.isEmpty()) return null
            if (wantsDolbyAtmos && wanted == TIER_LOSSLESS) {
                options.firstOrNull { opt ->
                    opt.contains("atmos", ignoreCase = true) ||
                        opt.contains("dolby", ignoreCase = true)
                }?.let { return it }
            }
            return when (wanted) {
                // Prefer Hi-Res / 24-bit / Master options before generic 16-bit lossless/flac options
                TIER_LOSSLESS -> options.firstOrNull { opt ->
                    opt.contains("hi-res", ignoreCase = true) ||
                        opt.contains("hi_res", ignoreCase = true) ||
                        opt.contains("hires", ignoreCase = true) ||
                        opt.contains("24-bit", ignoreCase = true) ||
                        opt.contains("24bit", ignoreCase = true) ||
                        opt.contains("max", ignoreCase = true) ||
                        opt.contains("master", ignoreCase = true) ||
                        opt.contains("studio", ignoreCase = true) ||
                        opt.contains("ultra", ignoreCase = true)
                } ?: options.firstOrNull { opt ->
                    opt.contains("lossless", ignoreCase = true) ||
                        opt.contains("flac", ignoreCase = true) ||
                        opt.contains("alac", ignoreCase = true) ||
                        opt.contains("wav", ignoreCase = true) ||
                        opt.contains("aiff", ignoreCase = true) ||
                        opt.contains("cd", ignoreCase = true)
                }
                TIER_HIGH -> options.firstOrNull {
                    it.contains("high", ignoreCase = true) ||
                        it.contains("320", ignoreCase = true)
                }
                TIER_LOW -> options.firstOrNull {
                    it.contains("low", ignoreCase = true) ||
                        it.contains("128", ignoreCase = true)
                }
                else -> null
            } ?: options.firstOrNull { it.equals(wanted, ignoreCase = true) }
        }

        internal fun extractTrackArray(rawBody: String): List<AddonTrack> {
            val trimmed = rawBody.trimStart()
            if (trimmed.isEmpty()) return emptyList()
            if (trimmed.startsWith("[")) {
                val arr = runCatching { org.json.JSONArray(trimmed) }.getOrNull() ?: return emptyList()
                return parseTrackArray(arr)
            }
            val json = parseJsonObjectSafe(trimmed)
            extractErrorMessage(json)?.let { throw IllegalStateException(it) }

            // OpenSubsonic / Subsonic: { "subsonic-response": { "searchResult3": { "song": [...] | {...} } } }
            val subsonic = json.optJSONObject("subsonic-response")
            if (subsonic != null) {
                val searchRes = subsonic.optJSONObject("searchResult3") ?: subsonic.optJSONObject("searchResult2")
                val songArr = searchRes?.optJSONArray("song")
                if (songArr != null) return parseTrackArray(songArr)
                val singleSong = searchRes?.optJSONObject("song")
                if (singleSong != null) return listOf(AddonTrack.fromJson(singleSong))
                return emptyList()
            }

            // Jellyfin / Emby: { "Items": [...] }
            json.optJSONArray("Items")?.let { return parseTrackArray(it) }

            val topKeys = listOf("tracks", "items", "results", "songs", "records", "entries", "list")
            for (k in topKeys) {
                json.optJSONArray(k)?.let { return parseTrackArray(it) }
            }
            for (wrapper in listOf("data", "result", "payload", "response")) {
                json.optJSONArray(wrapper)?.let { return parseTrackArray(it) }
                val nested = json.optJSONObject(wrapper) ?: continue
                for (k in topKeys) {
                    nested.optJSONArray(k)?.let { return parseTrackArray(it) }
                }
            }
            return emptyList()
        }

        internal fun streamRetryDelayMs(
            statusCode: Int,
            retryAfterSeconds: Long?,
            isPreparingBody: Boolean,
        ): Long = when {
            statusCode == 503 && (retryAfterSeconds != null || isPreparingBody) ->
                (retryAfterSeconds?.coerceIn(1L, 5L) ?: 3L) * 1000L
            else -> 350L
        }

        private fun parseTrackArray(arr: org.json.JSONArray): List<AddonTrack> {
            val tracks = mutableListOf<AddonTrack>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                tracks.add(AddonTrack.fromJson(obj))
            }
            return tracks
        }
    }

    private val httpClient = com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        // Keep readTimeout > callTimeout so silent cold-caching
        // addons are bounded by callTimeout (45s) rather than timing out early.
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor { chain ->
            val orig = chain.request()
            val builder = orig.newBuilder()
                .header("User-Agent", ADDON_USER_AGENT)
            if (orig.header("Accept") == null) {
                builder.header("Accept", "application/json")
            }
            val baseHost = baseUrl.toHttpUrlOrNull()?.host
            if (baseHost == null || orig.url.host.equals(baseHost, ignoreCase = true)) {
                customHeaders.forEach { (k, v) ->
                    if (k.isNotBlank() && v.isNotBlank()) builder.header(k, v)
                }
            }
            val req = builder.build()
            followRedirectsPreservingPrefix(chain, baseUrl, req)
        }
        .build()

    private val searchCache = ConcurrentHashMap<String, List<AddonTrack>>()
    private var cachedManifest: AddonManifest? = null
    @Volatile
    private var cooldownUntilMs: Long = 0L
    @Volatile
    private var cooldownNetworkKey: String = com.varun.obsidian.core.network.AndroidNetworkKey.UNKNOWN
    @Volatile
    private var consecutiveFailures: Int = 0
    @Volatile
    private var consecutiveAuthFailures: Int = 0
    @Volatile
    private var lastAuthHttpCode: Int? = null
    @Volatile
    internal var lastRuntimeError: ErrorSummary? = null
    @Volatile
    internal var lastErrorAtMs: Long = 0L
    @Volatile
    internal var lastSuccessAtMs: Long = 0L

    internal fun latestManifest(): AddonManifest? = cachedManifest

    private fun clearCooldown() {
        consecutiveFailures = 0
        consecutiveAuthFailures = 0
        lastAuthHttpCode = null
        cooldownUntilMs = 0L
        cooldownNetworkKey = com.varun.obsidian.core.network.AndroidNetworkKey.UNKNOWN
    }

    internal fun isCoolingDown(nowMs: Long = System.currentTimeMillis()): Boolean {
        val currentKey = com.varun.obsidian.core.network.AndroidNetworkKey.current()
        if (currentKey != com.varun.obsidian.core.network.AndroidNetworkKey.UNKNOWN &&
            cooldownNetworkKey != com.varun.obsidian.core.network.AndroidNetworkKey.UNKNOWN &&
            cooldownNetworkKey != currentKey
        ) {
            clearCooldown()
            return false
        }
        return nowMs < cooldownUntilMs
    }

    internal fun authRejectionCode(nowMs: Long = System.currentTimeMillis()): Int? =
        if (nowMs < cooldownUntilMs) lastAuthHttpCode else null

    internal fun recordSuccess(nowMs: Long = System.currentTimeMillis()) {
        val hadRuntimeError = lastRuntimeError != null
        consecutiveFailures = 0
        consecutiveAuthFailures = 0
        lastAuthHttpCode = null
        cooldownUntilMs = 0L
        lastRuntimeError = null
        lastSuccessAtMs = nowMs
        if (hadRuntimeError) onStatusChanged?.invoke()
    }

    internal fun recordFailure(
        error: Throwable,
        retryAfterSeconds: Long? = null,
        isPerTrackStreamFailure: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (!isPerTrackStreamFailure) {
            lastRuntimeError = describeError(error)
            lastErrorAtMs = nowMs
            onStatusChanged?.invoke()
        }
        val code = (error as? HttpStatusException)?.code
        val routeKey = com.varun.obsidian.core.network.AndroidNetworkKey.current()
        when {
            code == 401 || code == 403 -> {
                consecutiveAuthFailures++
                lastAuthHttpCode = code
                val backoffMs = when {
                    consecutiveAuthFailures <= 1 -> AUTH_BLOCK_COOLDOWN_MS
                    consecutiveAuthFailures == 2 -> AUTH_BACKOFF_STEP2_MS
                    else -> AUTH_BACKOFF_MAX_MS
                }
                cooldownNetworkKey = routeKey
                cooldownUntilMs = nowMs + backoffMs
            }
            code == 429 -> {
                val waitMs = retryAfterSeconds?.coerceIn(5L, 120L)?.times(1000L) ?: RATE_LIMIT_COOLDOWN_MS
                cooldownNetworkKey = routeKey
                cooldownUntilMs = nowMs + waitMs
            }
            code == 502 || code == 503 || code == 504 -> {
                // Single-track /stream 502/503/504 frequently reflects one unavailable upstream ID;
                // AddonSource caches that trackId in unavailableTracks without freezing the whole addon.
                if (!isPerTrackStreamFailure) {
                    val waitMs = retryAfterSeconds?.coerceIn(5L, 120L)?.times(1000L) ?: SERVICE_UNAVAILABLE_COOLDOWN_MS
                    cooldownNetworkKey = routeKey
                    cooldownUntilMs = nowMs + waitMs
                }
            }
            else -> {
                if (!isPerTrackStreamFailure || isSystemicPerTrackFailure(error)) {
                    consecutiveFailures++
                    if (consecutiveFailures >= TRANSIENT_FAILURE_THRESHOLD) {
                        cooldownNetworkKey = routeKey
                        cooldownUntilMs = nowMs + TRANSIENT_COOLDOWN_MS
                        consecutiveFailures = 0
                    }
                }
            }
        }
    }

    private fun okhttp3.HttpUrl.Builder.applyBaseQueryParams(): okhttp3.HttpUrl.Builder {
        baseQueryParams.forEach { (k, v) -> setQueryParameter(k, v) }
        return this
    }

    private fun fetchManifestUrl(url: okhttp3.HttpUrl): AddonManifest {
        val req = Request.Builder().url(url).build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw HttpStatusException(resp.code, "HTTP ${resp.code} fetching manifest")
            }
            val body = resp.body?.string().orEmpty()
            val json = parseJsonObjectSafe(body)
            extractErrorMessage(json)?.let { throw IllegalStateException(it) }
            return AddonManifest.fromJson(json)
        }
    }

    suspend fun manifest(forceRefresh: Boolean = false): Result<AddonManifest> = withContext(Dispatchers.IO) {
        if (!forceRefresh) {
            cachedManifest?.let { return@withContext Result.success(it) }
            authRejectionCode()?.let { authCode ->
                return@withContext Result.failure(HttpStatusException(authCode, "HTTP $authCode (addon auth cooldown)"))
            }
        }
        runCatching {
            val primaryUrl = manifestUrl(baseUrl).toHttpUrlOrNull()?.newBuilder()
                ?.applyBaseQueryParams()
                ?.build()
                ?: throw IllegalArgumentException("Invalid manifest URL: $baseUrl")
            val m = runCatching { fetchManifestUrl(primaryUrl) }.getOrElse { primaryErr ->
                val primaryCode = (primaryErr as? HttpStatusException)?.code
                if (primaryCode == 401 || primaryCode == 403) {
                    recordFailure(primaryErr)
                    throw primaryErr
                }
                var subsonicErr: Throwable? = null
                val subsonicBase = if (baseUrl.endsWith("/rest", ignoreCase = true)) baseUrl else "$baseUrl/rest"
                val pingUrl = "$subsonicBase/ping.view".toHttpUrlOrNull()?.newBuilder()
                    ?.applyBaseQueryParams()
                    ?.apply {
                        if (baseQueryParams.none { it.first == "f" }) addQueryParameter("f", "json")
                        if (baseQueryParams.none { it.first == "v" }) addQueryParameter("v", "1.16.1")
                        if (baseQueryParams.none { it.first == "c" }) addQueryParameter("c", "Obsidian")
                    }
                    ?.build()
                val subsonicManifest = pingUrl?.let { u ->
                    runCatching { fetchManifestUrl(u) }
                        .onFailure { err ->
                            if (err.message?.contains("Subsonic error", ignoreCase = true) == true) {
                                subsonicErr = err
                            }
                        }
                        .getOrNull()
                        ?.takeIf { it.protocol == AddonProtocol.OPENSUBSONIC }
                }
                if (subsonicManifest != null) {
                    subsonicManifest
                } else {
                    val jfUrl = "$baseUrl/System/Info/Public".toHttpUrlOrNull()?.newBuilder()
                        ?.applyBaseQueryParams()
                        ?.build()
                    val jfManifest = jfUrl?.let { u ->
                        runCatching { fetchManifestUrl(u) }.getOrNull()?.takeIf { it.protocol == AddonProtocol.JELLYFIN }
                    }
                    jfManifest ?: throw (subsonicErr ?: primaryErr)
                }
            }
            cachedManifest = m
            m
        }
    }

    private suspend fun settingsFor(tier: String, wantsDolbyAtmos: Boolean = false): Map<String, String> {
        val declared = manifest().getOrNull()?.settings.orEmpty()
        val params = LinkedHashMap<String, String>()
        declared.forEach { setting ->
            val key = setting.key.takeIf { it.isNotBlank() } ?: return@forEach
            setting.defaultValue?.let { params[key] = it }
        }
        if (tier.isNotBlank()) {
            val options = declared.firstOrNull { it.key == QUALITY_KEY }?.options.orEmpty()
            params[QUALITY_KEY] = matchTier(tier, options, wantsDolbyAtmos) ?: tier
        }
        if (wantsDolbyAtmos) {
            val atmosOptions = declared.firstOrNull { it.key == ATMOS_KEY }?.options.orEmpty()
            val atmosVal = atmosOptions.firstOrNull {
                it.equals("always", ignoreCase = true) ||
                it.equals("true", ignoreCase = true) ||
                it.equals("on", ignoreCase = true)
            } ?: "always"
            params[ATMOS_KEY] = atmosVal
        } else {
            params.putIfAbsent(ATMOS_KEY, "auto")
        }
        return params
    }

    suspend fun probeSearch(forceRefresh: Boolean = true): Result<Int> = withContext(Dispatchers.IO) {
        probeSearchTracks(forceRefresh = forceRefresh).map { it.size }
    }

    suspend fun probeSearchTracks(
        forceRefresh: Boolean = true,
        wantsDolbyAtmos: Boolean = false,
    ): Result<List<AddonTrack>> = withContext(Dispatchers.IO) {
        search("test", TIER_LOSSLESS, wantsDolbyAtmos = wantsDolbyAtmos, skipCache = forceRefresh, bypassCooldown = forceRefresh)
    }

    suspend fun search(
        query: String,
        tier: String,
        wantsDolbyAtmos: Boolean = false,
        skipCache: Boolean = false,
        bypassCooldown: Boolean = false,
    ): Result<List<AddonTrack>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext Result.success(emptyList())

        val cacheKey = "$trimmed|$tier|$wantsDolbyAtmos"
        if (!skipCache) {
            searchCache[cacheKey]?.let { return@withContext Result.success(it) }
        }
        if (!bypassCooldown && isCoolingDown()) {
            val cooldownReason = lastRuntimeError?.reason ?: "Addon temporarily in cooldown after recent error"
            return@withContext Result.failure(IllegalStateException(cooldownReason))
        }

        var retryAfterSec: Long? = null
        runCatching {
            val protocol = manifest().getOrNull()?.protocol ?: AddonProtocol.REST
            val urlBuilder = when (protocol) {
                AddonProtocol.OPENSUBSONIC -> {
                    val subsonicBase = if (baseUrl.endsWith("/rest", ignoreCase = true)) baseUrl else "$baseUrl/rest"
                    "$subsonicBase/search3.view".toHttpUrlOrNull()?.newBuilder()
                        ?.applyBaseQueryParams()
                        ?.apply {
                            if (baseQueryParams.none { it.first == "f" }) addQueryParameter("f", "json")
                            if (baseQueryParams.none { it.first == "v" }) addQueryParameter("v", "1.16.1")
                            if (baseQueryParams.none { it.first == "c" }) addQueryParameter("c", "Obsidian")
                            setQueryParameter("query", trimmed)
                            setQueryParameter("songCount", "20")
                        }
                }
                AddonProtocol.JELLYFIN -> {
                    "$baseUrl/Items".toHttpUrlOrNull()?.newBuilder()
                        ?.applyBaseQueryParams()
                        ?.apply {
                            setQueryParameter("searchTerm", trimmed)
                            setQueryParameter("IncludeItemTypes", "Audio")
                            setQueryParameter("Recursive", "true")
                            setQueryParameter("Limit", "20")
                            setQueryParameter("Fields", "MediaSources")
                        }
                }
                AddonProtocol.REST -> {
                    "$baseUrl/search".toHttpUrlOrNull()?.newBuilder()
                        ?.applyBaseQueryParams()
                        ?.apply {
                            val params = settingsFor(tier, wantsDolbyAtmos)
                            params.forEach { (k, v) -> addQueryParameter(k, v) }
                            setQueryParameter("q", trimmed)
                        }
                }
            } ?: throw IllegalArgumentException("Invalid URL: $baseUrl/search")

            val req = Request.Builder().url(urlBuilder.build()).build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    retryAfterSec = resp.header("Retry-After")?.toLongOrNull()
                    throw HttpStatusException(resp.code, "HTTP ${resp.code} searching addon")
                }
                val body = resp.body?.string().orEmpty()
                val tracks = extractTrackArray(body)
                recordSuccess()
                searchCache[cacheKey] = tracks
                tracks
            }
        }.onFailure { err ->
            recordFailure(err, retryAfterSec)
        }
    }

    private suspend fun executeStreamCall(
        req: Request,
        retryTransient5xx: Boolean = true,
    ): Triple<JSONObject?, Int, Long?> {
        var lastCode = 0
        var retryAfter: Long? = null
        var json: JSONObject? = null
        for (attempt in 0..2) {
            var isPreparingBody = false
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    json = parseJsonObjectSafe(resp.body?.string().orEmpty())
                    return Triple(json, resp.code, retryAfter)
                }
                lastCode = resp.code
                retryAfter = resp.header("Retry-After")?.toLongOrNull()
                if (lastCode == 503) {
                    val errBody = runCatching { resp.body?.string().orEmpty() }.getOrDefault("")
                    isPreparingBody = errBody.contains("prepared", ignoreCase = true) ||
                        errBody.contains("queued", ignoreCase = true)
                }
            }
            val canRetry5xx = retryTransient5xx && (lastCode == 502 || lastCode == 503 || lastCode == 504)
            if (!canRetry5xx) break
            val allowThirdAttempt = lastCode == 503 && (retryAfter != null || isPreparingBody)
            if (attempt == 0 || (attempt == 1 && allowThirdAttempt)) {
                kotlinx.coroutines.delay(streamRetryDelayMs(lastCode, retryAfter, isPreparingBody))
            } else {
                break
            }
        }
        return Triple(null, lastCode, retryAfter)
    }

    suspend fun stream(
        trackId: String,
        tier: String,
        wantsDolbyAtmos: Boolean = false,
        retryTransient5xx: Boolean = true,
    ): Result<AddonStream> = withContext(Dispatchers.IO) {
        if (isCoolingDown()) {
            return@withContext Result.failure(IllegalStateException("Addon temporarily in cooldown after recent error"))
        }
        var retryAfterSec: Long? = null
        runCatching {
            val protocol = manifest().getOrNull()?.protocol ?: AddonProtocol.REST
            if (protocol == AddonProtocol.OPENSUBSONIC) {
                val subsonicBase = if (baseUrl.endsWith("/rest", ignoreCase = true)) baseUrl else "$baseUrl/rest"
                val streamUrl = "$subsonicBase/stream.view".toHttpUrlOrNull()?.newBuilder()
                    ?.applyBaseQueryParams()
                    ?.apply {
                        if (baseQueryParams.none { it.first == "v" }) addQueryParameter("v", "1.16.1")
                        if (baseQueryParams.none { it.first == "c" }) addQueryParameter("c", "Obsidian")
                        setQueryParameter("id", trackId)
                        if (tier == TIER_LOSSLESS) {
                            setQueryParameter("format", "raw")
                        } else if (tier == TIER_LOW) {
                            setQueryParameter("maxBitRate", "128")
                        }
                    }
                    ?.build()
                    ?.toString()
                    ?: throw IllegalArgumentException("Invalid Subsonic URL for stream: $trackId")
                recordSuccess()
                return@runCatching AddonStream(
                    url = streamUrl,
                    quality = if (tier == TIER_LOSSLESS) "LOSSLESS" else tier.uppercase(java.util.Locale.ROOT),
                )
            }
            if (protocol == AddonProtocol.JELLYFIN) {
                val encodedId = java.net.URLEncoder.encode(trackId, "UTF-8")
                val streamUrl = "$baseUrl/Audio/$encodedId/stream".toHttpUrlOrNull()?.newBuilder()
                    ?.applyBaseQueryParams()
                    ?.setQueryParameter("static", "true")
                    ?.build()
                    ?.toString()
                    ?: throw IllegalArgumentException("Invalid Jellyfin URL for stream: $trackId")
                recordSuccess()
                return@runCatching AddonStream(
                    url = streamUrl,
                    quality = if (tier == TIER_LOSSLESS) "LOSSLESS" else tier.uppercase(java.util.Locale.ROOT),
                )
            }

            val encodedId = java.net.URLEncoder.encode(trackId, "UTF-8")
            val params = settingsFor(tier, wantsDolbyAtmos)
            val pathUrl = "$baseUrl/stream/$encodedId".toHttpUrlOrNull()?.newBuilder()
                ?.applyBaseQueryParams()
                ?.apply { params.forEach { (k, v) -> addQueryParameter(k, v) } }
                ?.build()
            val queryFallbackUrl = "$baseUrl/stream".toHttpUrlOrNull()?.newBuilder()
                ?.applyBaseQueryParams()
                ?.setQueryParameter("id", trackId)
                ?.apply { params.forEach { (k, v) -> addQueryParameter(k, v) } }
                ?.build()

            val primaryReq = (pathUrl ?: queryFallbackUrl)?.let { Request.Builder().url(it).build() }
                ?: throw IllegalArgumentException("Invalid URL for stream: $trackId")

            var (streamJson, lastStreamCode, retry1) = executeStreamCall(primaryReq, retryTransient5xx)
            retryAfterSec = retry1

            // Compatibility fallback: some addons expose `/stream?id=...` instead of `/stream/<id>`
            if (streamJson == null && (lastStreamCode == 404 || lastStreamCode == 405) && pathUrl != null && queryFallbackUrl != null) {
                val (fallbackJson, fallbackCode, retry2) = executeStreamCall(Request.Builder().url(queryFallbackUrl).build(), retryTransient5xx)
                if (fallbackJson != null) {
                    streamJson = fallbackJson
                } else {
                    lastStreamCode = fallbackCode
                    retryAfterSec = retry2 ?: retryAfterSec
                }
            }

            val parsed = streamJson
                ?: throw HttpStatusException(lastStreamCode, "HTTP $lastStreamCode fetching stream for $trackId")
            recordSuccess()
            AddonStream.fromStreamResponse(parsed, tier = tier, wantsDolbyAtmos = wantsDolbyAtmos)
        }.onFailure { err ->
            recordFailure(err, retryAfterSec, isPerTrackStreamFailure = true)
        }
    }

    /**
     * Verifies a resolved audio [streamUrl] using HTTPS checks and a bounded `Range: bytes=0-63`
     * fetch to reject 404s, HTML/JSON error pages, `video/mp4` troll streams, and fake FLAC headers.
     */
    internal suspend fun inspectAudioStream(
        streamUrl: String,
        headers: Map<String, String> = emptyMap(),
        claimedCodec: String? = null,
        claimedIsLossless: Boolean = false,
    ): ErrorSummary? = withContext(Dispatchers.IO) {
        if (streamUrl.startsWith("data:", ignoreCase = true)) {
            val mime = com.varun.obsidian.core.playback.StreamContainer.manifestMimeOf(streamUrl)
            return@withContext if (mime != null) null else ErrorSummary(true, "Invalid inline stream manifest")
        }
        val parsed = streamUrl.toHttpUrlOrNull()
            ?: return@withContext ErrorSummary(true, "Invalid stream URL")
        if (!isAllowedUrlScheme(parsed)) {
            return@withContext ErrorSummary(true, "Stream URL must use HTTPS (plain http:// not allowed)")
        }
        runCatching {
            val builder = Request.Builder()
                .url(parsed)
                .header("Accept", "*/*")
                .header("Range", "bytes=0-63")
            headers.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) builder.header(k, v)
            }
            httpClient.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    if (resp.code == 416) {
                        // Some CDNs reject Range: bytes=0-63 with 416; retry with a normal GET and read only 64 bytes.
                        val noRangeReq = builder.removeHeader("Range").build()
                        return@runCatching httpClient.newCall(noRangeReq).execute().use { retryResp ->
                            if (!retryResp.isSuccessful) {
                                return@use describeError(HttpStatusException(retryResp.code, "HTTP ${retryResp.code} reading audio stream"))
                            }
                            validateAudioStreamResponse(streamUrl, retryResp, claimedCodec, claimedIsLossless)
                        }
                    }
                    return@runCatching describeError(HttpStatusException(resp.code, "HTTP ${resp.code} reading audio stream"))
                }
                validateAudioStreamResponse(streamUrl, resp, claimedCodec, claimedIsLossless)
            }
        }.getOrElse { err ->
            describeError(err, context = "Stream check failed")
        }
    }

    private fun validateAudioStreamResponse(
        streamUrl: String,
        resp: okhttp3.Response,
        claimedCodec: String?,
        claimedIsLossless: Boolean,
    ): ErrorSummary? {
        val contentType = resp.header("Content-Type").orEmpty().lowercase(java.util.Locale.ROOT)
        if (contentType.contains("text/html") || contentType.contains("application/json")) {
            return ErrorSummary(true, "Stream URL returned $contentType instead of audio")
        }
        val buf = ByteArray(64)
        var total = 0
        val bodyStream = resp.body?.byteStream()
        while (bodyStream != null && total < buf.size) {
            val read = bodyStream.read(buf, total, buf.size - total)
            if (read <= 0) break
            total += read
        }
        if (total <= 0) {
            return ErrorSummary(true, "Stream URL returned empty audio payload")
        }
        val asciiHead = String(buf, 0, total, Charsets.US_ASCII).trimStart().lowercase(java.util.Locale.ROOT)
        if (asciiHead.startsWith("<!doctype") || asciiHead.startsWith("<html") || asciiHead.startsWith("{")) {
            return ErrorSummary(true, "Stream URL returned non-audio text/HTML")
        }
        val isManifest = com.varun.obsidian.core.playback.StreamContainer.isManifest(streamUrl) ||
            contentType.contains("mpegurl") ||
            contentType.contains("dash+xml")
        if (isManifest) {
            return if (asciiHead.startsWith("#extm3u") || asciiHead.contains("<mpd")) {
                null
            } else {
                ErrorSummary(true, "Invalid HLS/DASH manifest stream ($contentType)")
            }
        }
        if (contentType.startsWith("video/")) {
            return ErrorSummary(true, "Fake audio stream: server returned $contentType video, not audio")
        }
        val isFlacMagic = total >= 4 && buf[0] == 0x66.toByte() && buf[1] == 0x4C.toByte() && buf[2] == 0x61.toByte() && buf[3] == 0x43.toByte()
        val isId3Magic = total >= 3 && buf[0] == 0x49.toByte() && buf[1] == 0x44.toByte() && buf[2] == 0x33.toByte()
        val isWavMagic = total >= 4 && buf[0] == 0x52.toByte() && buf[1] == 0x49.toByte() && buf[2] == 0x46.toByte() && buf[3] == 0x46.toByte()
        val isMp4Ftyp = total >= 8 && buf[4] == 0x66.toByte() && buf[5] == 0x74.toByte() && buf[6] == 0x79.toByte() && buf[7] == 0x70.toByte()
        val isOggMagic = total >= 4 && buf[0] == 0x4F.toByte() && buf[1] == 0x67.toByte() && buf[2] == 0x67.toByte() && buf[3] == 0x53.toByte()
        val codecLower = claimedCodec.orEmpty().lowercase(java.util.Locale.ROOT)
        // Lossless streams served inside fMP4/MP4 containers (e.g. FLAC/ALAC-in-MP4 with audio/mp4 or
        // octet-stream) are genuine on many providers; reject only video/*, OGG, or non-audio garbage.
        val isAudioOrBinaryMp4 = isMp4Ftyp && (
            contentType.startsWith("audio/") ||
                contentType.contains("octet-stream") ||
                contentType.isBlank() ||
                codecLower.contains("alac") ||
                codecLower.contains("m4a") ||
                codecLower.contains("mp4") ||
                codecLower.contains("flac")
            )
        if (codecLower.contains("flac")) {
            if (isOggMagic || (!isFlacMagic && !isAudioOrBinaryMp4 && !(isId3Magic && contentType.contains("flac")))) {
                val actual = when {
                    isMp4Ftyp -> "MP4"
                    isOggMagic -> "OGG"
                    else -> contentType.ifBlank { "non-FLAC" }
                }
                return ErrorSummary(true, "Fake lossless stream: claimed FLAC but served $actual")
            }
        } else if (claimedIsLossless && isOggMagic) {
            return ErrorSummary(true, "Fake lossless stream: server served lossy OGG")
        }
        // If the server explicitly declared a lossless codec or returned real audio magic bytes, accept it.
        if (isFlacMagic || isWavMagic || isAudioOrBinaryMp4 || contentType.startsWith("audio/")) {
            return null
        }
        return null
    }
}
