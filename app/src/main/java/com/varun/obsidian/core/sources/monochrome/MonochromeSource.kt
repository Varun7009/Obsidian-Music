package com.varun.obsidian.core.sources.monochrome

import com.varun.obsidian.core.audio.FlacStreamInfoParser
import com.varun.obsidian.core.data.local.UserPreferencesManager
import com.varun.obsidian.core.network.ObsidianDns
import com.varun.obsidian.core.sources.MusicSource
import com.varun.obsidian.core.sources.SourceCandidate
import com.varun.obsidian.core.sources.SourceConfig
import com.varun.obsidian.core.sources.SourceHealth
import com.varun.obsidian.core.sources.SourceKind
import com.varun.obsidian.core.sources.SourceResolver
import com.varun.obsidian.core.sources.SourceStream
import com.varun.obsidian.core.sources.StreamFormat
import com.varun.obsidian.core.sources.StreamRequest
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

class MonochromeSource(
    val config: SourceConfig,
    private val prefsManager: UserPreferencesManager? = null,
) : MusicSource {

    override val configId: String get() = config.id
    override val kind: SourceKind get() = SourceKind.MONOCHROME
    override val displayName: String get() = config.label.ifBlank { SourceKind.MONOCHROME.label }

    companion object {
        private const val TAG = "MonochromeSource"
        private const val PROBE_TIMEOUT_MS = 2_500L
        const val API_V2_DEFAULT_BASE = "https://apiv2.monochrome.st/default"
        const val API_V2_CATALOG_BASE = "https://apiv2.monochrome.st/catalog"
        const val API_V2_LISTEN_BASE = "https://apiv2.monochrome.st/listen"
        const val SESSION_ENDPOINT = "https://apiv2.monochrome.st/session"
        const val CHALLENGE_URL = "https://monochrome.st/challenge"
        private const val USER_AGENT = "ObsidianMusic/3.5.5 (Android)"
        private val NUMERIC_SNOWFLAKE_REGEX = Regex("""^\d{17,20}$""")

        private val _sessionRequiredAlert = MutableStateFlow(false)
        val sessionRequiredAlert: StateFlow<Boolean> = _sessionRequiredAlert.asStateFlow()

        internal fun clearSessionAlert() {
            _sessionRequiredAlert.value = false
        }

        internal fun markSessionRequired() {
            _sessionRequiredAlert.value = true
        }

        internal fun isMonochromeHostUrl(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            return runCatching {
                val host = java.net.URI(url).host?.lowercase(Locale.ROOT).orEmpty()
                host == "monochrome.st" || host.endsWith(".monochrome.st")
            }.getOrDefault(false)
        }

        internal fun extractSessionTokenFromUrl(url: String?): String? {
            if (url.isNullOrBlank()) return null
            val query = url.substringAfter('?', missingDelimiterValue = "")
            if (query.isEmpty()) return null
            for (part in query.split('&')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                if (part.substring(0, eq) == "s") {
                    return runCatching {
                        java.net.URLDecoder.decode(part.substring(eq + 1), "UTF-8")
                    }.getOrNull()?.takeIf { it.isNotBlank() }
                }
            }
            return null
        }

        internal fun invalidateSessionIfCurrent(
            prefs: UserPreferencesManager?,
            failedToken: String?,
            reason: String,
        ): Boolean {
            val current = prefs?.monochromeSessionToken.orEmpty()
            // Ignore stale 401s from an older request after the session has already renewed.
            val matches = failedToken.isNullOrBlank() || current.isBlank() || current == failedToken
            if (!matches) return false
            prefs?.clearMonochromeSession()
            _sessionRequiredAlert.value = true
            MonochromeSessionManager.notifySessionNeeded(reason)
            return true
        }

        private val httpClient: OkHttpClient by lazy {
            com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
                .connectTimeout(7, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .callTimeout(20, TimeUnit.SECONDS)
                .followRedirects(true)
                .build()
        }

        internal fun normalizeTrackId(rawId: String): String =
            rawId.trim().replace(Regex("^(?:tracks|mono):(?:track:)?"), "")

        internal fun isNumericSnowflakeId(rawTrackId: String): Boolean =
            NUMERIC_SNOWFLAKE_REGEX.matches(normalizeTrackId(rawTrackId))

        internal fun parseCatalogSearchResponse(body: String, limit: Int): List<SourceCandidate> {
            if (body.isBlank()) return emptyList()
            return runCatching {
                val root = JSONObject(body)
                val dataObj = root.optJSONObject("data")
                val arr: JSONArray = root.optJSONArray("tracks")
                    ?: dataObj?.optJSONArray("items")
                    ?: root.optJSONArray("items")
                    ?: return emptyList()

                buildList(minOf(arr.length(), limit)) {
                    for (i in 0 until arr.length()) {
                        if (size >= limit) break
                        val obj = arr.optJSONObject(i) ?: continue
                        val id = obj.optString("id").ifBlank { obj.optString("trackId") }.trim()
                        val title = obj.optString("title").trim()
                        if (id.isEmpty() || title.isEmpty()) continue
                        if (obj.optBoolean("playable", true).not()) continue

                        val artist = extractPrimaryArtist(obj)
                        val album = obj.optString("albumTitle").trim().ifBlank {
                            obj.optJSONObject("album")?.optString("title")?.trim().orEmpty()
                        }.ifBlank { null }

                        val rawDuration = obj.optLong("duration", 0L)
                        val durationSec = when {
                            rawDuration <= 0L -> null
                            rawDuration > 1_800L -> (rawDuration / 1000L).toInt().coerceAtLeast(1)
                            else -> rawDuration.toInt()
                        }
                        val thumb = obj.optString("artwork").trim().ifBlank { null }
                        val explicit = if (obj.has("explicit")) obj.optBoolean("explicit") else null
                        val isrc = obj.optString("isrc").trim().ifBlank { null }

                        add(
                            SourceCandidate(
                                trackId = id,
                                title = title,
                                artist = artist,
                                album = album,
                                durationSec = durationSec,
                                durationText = durationSec?.let { secs ->
                                    String.format(Locale.ROOT, "%d:%02d", secs / 60, secs % 60)
                                },
                                thumbnailUrl = thumb,
                                format = "flac",
                                isLossless = true,
                                isDolbyAtmos = false,
                                isExplicit = explicit,
                                sourceQuality = obj.optString("audioQuality").ifBlank { "LOSSLESS" },
                                isrc = isrc,
                            )
                        )
                    }
                }
            }.getOrElse {
                ObsidianLog.w(TAG, "Failed parsing Monochrome search JSON: ${it.message}")
                emptyList()
            }
        }

        private fun extractPrimaryArtist(obj: JSONObject): String {
            val namesArr = obj.optJSONArray("artistNames")
            if (namesArr != null && namesArr.length() > 0) {
                val first = namesArr.optString(0).trim()
                if (first.isNotEmpty()) return first
            }
            val artistsArr = obj.optJSONArray("artists")
            if (artistsArr != null && artistsArr.length() > 0) {
                val a0 = artistsArr.optJSONObject(0)
                val n = a0?.optString("name").orEmpty().trim()
                    .ifBlank { a0?.optString("displayName").orEmpty().trim() }
                if (n.isNotEmpty()) return n
            }
            return obj.optJSONObject("artist")?.optString("name")?.trim().orEmpty()
        }

        internal fun buildListenUrl(
            rawTrackId: String,
            tier: MonochromeFocusQuality,
            sessionToken: String,
            attempt: Int = 0,
        ): String {
            val clean = normalizeTrackId(rawTrackId)
            val encodedId = URLEncoder.encode(clean, "UTF-8")
            val sb = StringBuilder("$API_V2_LISTEN_BASE/$encodedId?q=${tier.listenParam}")
            if (attempt > 0) {
                sb.append("&n=").append(attempt)
            }
            if (sessionToken.isNotBlank()) {
                sb.append("&s=").append(URLEncoder.encode(sessionToken, "UTF-8"))
            }
            return sb.toString()
        }

        internal fun buildDefaultTrackUrl(rawTrackId: String, sessionToken: String): String {
            val clean = normalizeTrackId(rawTrackId)
            val sb = StringBuilder("$API_V2_DEFAULT_BASE/track/$clean")
            if (sessionToken.isNotBlank()) {
                sb.append("?s=").append(URLEncoder.encode(sessionToken, "UTF-8"))
            }
            return sb.toString()
        }

        internal fun buildStreamUrl(rawTrackId: String, tier: MonochromeFocusQuality, sessionToken: String): String =
            buildListenUrl(rawTrackId, tier, sessionToken, attempt = 0)

        internal fun parseStreamFormat(
            head: ByteArray,
            contentType: String,
            tier: MonochromeFocusQuality,
            headerBitrateKbps: Int? = null,
        ): StreamFormat? {
            val ct = contentType.lowercase(Locale.ROOT)
            if (ct.contains("text/html") || ct.contains("application/json")) return null
            if (head.isNotEmpty()) {
                val leading = head[0].toInt().toChar()
                if (leading == '<' || leading == '{') return null
            }

            val flacInfo = FlacStreamInfoParser.parse(head)
            if (flacInfo != null) {
                val estKbps = if (flacInfo.sampleRateHz > 0 && flacInfo.bitDepth > 0 && flacInfo.channels > 0) {
                    ((flacInfo.sampleRateHz.toLong() * flacInfo.bitDepth * flacInfo.channels) / 2000L)
                        .toInt()
                        .coerceAtLeast(320)
                } else {
                    null
                }
                return StreamFormat(
                    codec = "flac",
                    kbps = estKbps,
                    sampleRateHz = flacInfo.sampleRateHz,
                    bitDepth = flacInfo.bitDepth,
                    channels = flacInfo.channels,
                    isLossless = true,
                )
            }

            if (ct.contains("flac")) {
                return StreamFormat(
                    codec = "flac",
                    sampleRateHz = 44_100,
                    bitDepth = 16,
                    channels = 2,
                    isLossless = true,
                )
            }

            if (ct.contains("ec-3") || ct.contains("eac3")) {
                return StreamFormat(
                    codec = "eac3",
                    kbps = headerBitrateKbps ?: 448,
                    channels = 6,
                    isLossless = false,
                    isDolbyAtmos = true,
                )
            }

            val hasFtyp = head.size >= 8 &&
                head[4] == 'f'.code.toByte() &&
                head[5] == 't'.code.toByte() &&
                head[6] == 'y'.code.toByte() &&
                head[7] == 'p'.code.toByte()
            if (hasFtyp || ct.contains("mp4") || ct.contains("aac")) {
                return StreamFormat(
                    codec = "aac",
                    kbps = headerBitrateKbps ?: if (tier.listenParam == "low") 96 else 320,
                    isLossless = false,
                )
            }

            val hasId3 = head.size >= 3 &&
                head[0] == 'I'.code.toByte() &&
                head[1] == 'D'.code.toByte() &&
                head[2] == '3'.code.toByte()
            val hasMpegSync = head.size >= 2 &&
                head[0] == 0xFF.toByte() &&
                (head[1].toInt() and 0xE0) == 0xE0
            if (hasId3 || hasMpegSync || ct.contains("mpeg")) {
                return StreamFormat(
                    codec = "mp3",
                    kbps = headerBitrateKbps ?: 320,
                    isLossless = false,
                )
            }

            val hasOgg = head.size >= 4 &&
                head[0] == 'O'.code.toByte() &&
                head[1] == 'g'.code.toByte() &&
                head[2] == 'g'.code.toByte() &&
                head[3] == 'S'.code.toByte()
            if (hasOgg || ct.contains("ogg") || ct.contains("opus")) {
                return StreamFormat(
                    codec = "ogg",
                    kbps = headerBitrateKbps ?: 160,
                    isLossless = false,
                )
            }

            return when (tier.listenParam) {
                "lossless" -> StreamFormat(
                    codec = "flac",
                    sampleRateHz = 44_100,
                    bitDepth = 16,
                    channels = 2,
                    isLossless = true,
                )
                "high" -> StreamFormat(
                    codec = "aac",
                    kbps = headerBitrateKbps ?: 320,
                    isLossless = false,
                )
                else -> StreamFormat(
                    codec = "aac",
                    kbps = headerBitrateKbps ?: 96,
                    isLossless = false,
                )
            }
        }

        internal fun normalizeSessionExpiryEpochSec(
            rawExpires: Long,
            nowEpochSec: Long = System.currentTimeMillis() / 1000L,
        ): Long = when {
            rawExpires <= 0L -> 0L
            rawExpires > 10_000_000_000L -> rawExpires / 1000L
            rawExpires < 100_000_000L -> nowEpochSec + rawExpires
            else -> rawExpires
        }

        private val exchangeClient: OkHttpClient by lazy {
            httpClient.newBuilder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .callTimeout(18, TimeUnit.SECONDS)
                .build()
        }

        suspend fun exchangeChallengeToken(turnstileToken: String): Result<Pair<String, Long>> = withContext(Dispatchers.IO) {
            runCatching {
                val payload = JSONObject().put("token", turnstileToken).toString()
                val req = Request.Builder()
                    .url(SESSION_ENDPOINT)
                    .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .header("User-Agent", USER_AGENT)
                    .build()
                exchangeClient.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        ObsidianLog.w(TAG, "Native Lossless session check failed HTTP ${resp.code}: ${raw.take(180)}")
                        error("Native Lossless session check failed (HTTP ${resp.code})")
                    }
                    val json = JSONObject(raw)
                    val session = json.optString("session", "").trim()
                    val expires = normalizeSessionExpiryEpochSec(json.optLong("expires", 0L))
                    if (session.isEmpty()) {
                        ObsidianLog.w(TAG, "Native Lossless returned an empty session")
                        error("Native Lossless returned an empty session")
                    }
                    _sessionRequiredAlert.value = false
                    ObsidianLog.i(TAG, "Native Lossless session verified (expires=$expires)")
                    session to expires
                }
            }
        }
    }

    override suspend fun health(): SourceHealth = withContext(Dispatchers.IO) {
        val prefs = prefsManager
        if (prefs != null && !prefs.hasValidMonochromeSession()) {
            MonochromeSessionManager.notifySessionNeeded("health_check")
            val msg = when (MonochromeSessionManager.status.value) {
                MonochromeSessionManager.VerificationStatus.VERIFYING ->
                    "Verifying Native Lossless session in background…"
                MonochromeSessionManager.VerificationStatus.INTERACTIVE_REQUIRED ->
                    "Verification action required in Profile Settings"
                else ->
                    "Session verification required — renewing automatically"
            }
            return@withContext SourceHealth.Rejected(msg)
        }
        runCatching {
            val req = Request.Builder()
                .url("$API_V2_CATALOG_BASE/search/tracks?q=test&limit=1")
                .header("User-Agent", USER_AGENT)
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) SourceHealth.Ok("Native Lossless Online")
                else SourceHealth.Unreachable("HTTP ${resp.code}")
            }
        }.getOrElse { e -> SourceHealth.Unreachable(e.message ?: "Unreachable") }
    }

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
    ): List<SourceCandidate> = withContext(Dispatchers.IO) {
        if (!config.enabled || query.isBlank()) return@withContext emptyList()
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val url = "$API_V2_CATALOG_BASE/search/tracks?q=$encoded&limit=${limit.coerceIn(1, 25)}"
        runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    ObsidianLog.w(TAG, "Search failed HTTP ${resp.code} for '$query'")
                    return@withContext emptyList()
                }
                val body = resp.body?.string().orEmpty()
                parseCatalogSearchResponse(body, limit)
            }
        }.getOrElse { e ->
            ObsidianLog.w(TAG, "Search error for '$query': ${e.message}")
            emptyList()
        }
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? = withContext(Dispatchers.IO) {
        if (!config.enabled || trackId.isBlank()) return@withContext null
        val prefs = prefsManager
        val nowSec = System.currentTimeMillis() / 1000L
        if (prefs != null && !prefs.hasValidMonochromeSession(nowSec)) {
            _sessionRequiredAlert.value = true
            MonochromeSessionManager.notifySessionNeeded("stream_unverified")
            return@withContext null
        }
        val expiresAtSec = prefs?.monochromeSessionExpiresAtSec ?: 0L
        if (expiresAtSec > 0L && expiresAtSec - MonochromeSessionManager.REFRESH_BEFORE_EXPIRY_SEC <= nowSec) {
            MonochromeSessionManager.notifySessionNeeded("stream_near_expiry")
        }
        val sessionToken = prefs?.monochromeSessionToken.orEmpty()
        val focusQuality = prefs?.monochromeFocusQuality ?: MonochromeFocusQuality.HI_RES_LOSSLESS
        val chain = focusQuality.fallbackChain(allowDolbyAtmos = request.wantsDolbyAtmos)
            .distinctBy { it.listenParam }
        val isSnowflake = isNumericSnowflakeId(trackId)

        for (tier in chain) {
            val candidates = buildList {
                add(buildListenUrl(trackId, tier, sessionToken, attempt = 0))
                if (tier.listenParam == "lossless" && isSnowflake) {
                    add(buildDefaultTrackUrl(trackId, sessionToken))
                }
                add(buildListenUrl(trackId, tier, sessionToken, attempt = 1))
            }
            var skipListenRetries = false
            for (probeUrl in candidates) {
                if (skipListenRetries && probeUrl.startsWith(API_V2_LISTEN_BASE)) continue
                if (SourceResolver.isStreamUrlOrHostCooledDown(probeUrl)) continue
                when (val outcome = probeCandidateUrl(trackId, probeUrl, sessionToken, tier, focusQuality, prefs)) {
                    is ProbeResult.Found -> return@withContext outcome.stream
                    ProbeResult.SessionRequired -> return@withContext null
                    ProbeResult.NotFoundOnListen -> {
                        skipListenRetries = true
                        continue
                    }
                    ProbeResult.RetryNextCandidate -> continue
                }
            }
        }
        null
    }

    private fun probeCandidateUrl(
        trackId: String,
        probeUrl: String,
        sessionToken: String,
        tier: MonochromeFocusQuality,
        focusQuality: MonochromeFocusQuality,
        prefs: UserPreferencesManager?,
    ): ProbeResult {
        val req = Request.Builder()
            .url(probeUrl)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "audio/*, */*")
            .header("Range", "bytes=0-63")
            .build()

        return runCatching {
            httpClient.newCall(req).apply {
                timeout().timeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }.execute().use { resp ->
                if (resp.code == 401 || resp.code == 403) {
                    val errBody = resp.body?.string().orEmpty()
                    if (errBody.contains("SESSION_REQUIRED", ignoreCase = true) || resp.code == 401) {
                        val invalidated = invalidateSessionIfCurrent(prefs, sessionToken, "probe_http_${resp.code}")
                        if (invalidated) {
                            ObsidianLog.w(TAG, "Monochrome playback session required/expired (HTTP ${resp.code}); renewing in background")
                        }
                        return@use ProbeResult.SessionRequired
                    }
                    return@use ProbeResult.RetryNextCandidate
                }
                if (resp.code == 404) {
                    ObsidianLog.d(TAG, "Monochrome HTTP 404 for $trackId q=${tier.listenParam}")
                    return@use if (probeUrl.startsWith(API_V2_LISTEN_BASE)) {
                        ProbeResult.NotFoundOnListen
                    } else {
                        ProbeResult.RetryNextCandidate
                    }
                }
                if (!resp.isSuccessful && resp.code != 206) {
                    ObsidianLog.w(TAG, "Monochrome HTTP ${resp.code} for $trackId url=${probeUrl.substringBefore('?')}")
                    return@use ProbeResult.RetryNextCandidate
                }

                val contentType = resp.header("Content-Type").orEmpty()
                val headerBitrate = resp.header("X-Bitrate")?.trim()?.toIntOrNull()?.takeIf { it > 0 }
                val head = resp.body?.bytes() ?: ByteArray(0)
                val format = parseStreamFormat(
                    head = head,
                    contentType = contentType,
                    tier = tier,
                    headerBitrateKbps = headerBitrate,
                ) ?: run {
                    ObsidianLog.w(TAG, "Monochrome rejected non-audio payload (ct=$contentType) for $trackId")
                    return@use ProbeResult.RetryNextCandidate
                }

                _sessionRequiredAlert.value = false
                val belowRequest = when {
                    focusQuality.isDolbyAtmosTier -> !format.isDolbyAtmos
                    focusQuality.isHiResTier -> format.isLossless != true || ((format.bitDepth ?: 16) <= 16 && (format.sampleRateHz ?: 44100) <= 48000)
                    focusQuality.isLosslessTier -> format.isLossless != true
                    else -> tier != focusQuality
                }
                ProbeResult.Found(
                    SourceStream(
                        url = probeUrl,
                        format = format,
                        headers = mapOf("User-Agent" to USER_AGENT),
                        belowRequest = belowRequest,
                        sourceConfigId = configId,
                    )
                )
            }
        }.getOrElse { e ->
            ObsidianLog.w(TAG, "Probe failed for $trackId at ${tier.listenParam}: ${e.message}")
            ProbeResult.RetryNextCandidate
        }
    }

    private sealed interface ProbeResult {
        data class Found(val stream: SourceStream) : ProbeResult
        data object SessionRequired : ProbeResult
        data object NotFoundOnListen : ProbeResult
        data object RetryNextCandidate : ProbeResult
    }
}
