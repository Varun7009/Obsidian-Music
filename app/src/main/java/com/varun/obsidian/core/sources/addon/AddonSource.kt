package com.varun.obsidian.core.sources.addon

import com.varun.obsidian.core.sources.MusicSource
import com.varun.obsidian.core.sources.NerdStats
import com.varun.obsidian.core.sources.SourceCandidate
import com.varun.obsidian.core.sources.SourceConfig
import com.varun.obsidian.core.sources.SourceHealth
import com.varun.obsidian.core.sources.SourceKind
import com.varun.obsidian.core.sources.SourceStream
import com.varun.obsidian.core.sources.StreamFormat
import com.varun.obsidian.core.sources.StreamRequest
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

class AddonSource(
    val config: SourceConfig,
    private val onStatusChanged: (() -> Unit)? = null,
) : MusicSource {

    override val configId: String get() = config.id
    override val kind: SourceKind get() = config.kind
    override val displayName: String get() = config.displayName

    private data class UnavailableEntry(
        val recordedAtMs: Long,
        val ttlMs: Long,
    )

    private val client = AddonClient(config.baseUrl, config.customHeaders, onStatusChanged)
    private val cachedRows = ConcurrentHashMap<String, AddonTrack>()
    private val unavailableTracks = ConcurrentHashMap<String, UnavailableEntry>()
    @Volatile
    private var observedLossless: Boolean? = if (config.supportsLossless || config.checkValidLossless) true else null
    @Volatile
    private var observedHiRes: Boolean = config.supportsHiRes
    @Volatile
    private var observedDolbyAtmos: Boolean = config.supportsDolbyAtmos

    companion object {
        private const val TAG = "AddonSource"
        private const val UNAVAILABLE_TTL_MS = 10 * 60_000L
        internal const val TRANSIENT_UNAVAILABLE_TTL_MS = 15_000L

        internal fun unavailableTtlMs(error: Throwable?, detailMessage: String?): Long {
            val code = (error as? AddonClient.HttpStatusException)?.code
            if (code == 502 || code == 503 || code == 504 || code == 429) {
                return TRANSIENT_UNAVAILABLE_TTL_MS
            }
            val msg = (detailMessage ?: error?.message).orEmpty().lowercase(Locale.ROOT)
            if (msg.contains("prepared") || msg.contains("queued") ||
                msg.contains("timeout") || msg.contains("timed out") ||
                msg.contains("non-json") || msg.contains("<!doctype") || msg.contains("<html")
            ) {
                return TRANSIENT_UNAVAILABLE_TTL_MS
            }
            return UNAVAILABLE_TTL_MS
        }

        internal fun inferredAtmosCodec(
            answer: AddonStream?,
            url: String,
            cachedFormat: String? = null,
        ): String {
            val haystack = listOfNotNull(
                answer?.statedCodec,
                answer?.statedContainer,
                answer?.format,
                answer?.qualityText,
                answer?.audioMode,
                answer?.mimeType,
                cachedFormat,
                url
            ).joinToString(" ").lowercase(Locale.ROOT)
            return when {
                haystack.contains("ac4") || haystack.contains("ac-4") -> "ac4"
                haystack.contains("truehd") || haystack.contains("true-hd") -> "truehd"
                else -> "eac3-joc"
            }
        }

        internal fun inferredLosslessCodec(
            answer: AddonStream?,
            url: String,
            cachedFormat: String? = null,
        ): String? {
            if (answer?.isDolbyAtmos == true) return null
            val haystack = listOfNotNull(
                answer?.format,
                answer?.mimeType,
                answer?.mediaType,
                answer?.qualityText,
                cachedFormat,
            ).joinToString(" ").lowercase(Locale.ROOT)
            val fromMeta = when {
                haystack.contains("alac") -> "alac"
                haystack.contains("aiff") || haystack.contains("x-aiff") -> "aiff"
                haystack.contains("wavpack") -> "wv"
                haystack.contains("x-ape") || haystack.contains("monkey") -> "ape"
                haystack.contains("lpcm") -> "lpcm"
                haystack.contains("pcm") -> "pcm"
                haystack.contains("dsf") -> "dsf"
                haystack.contains("dff") -> "dff"
                haystack.contains("dsd") -> "dsd"
                haystack.contains("mqa") -> "mqa"
                haystack.contains("wav") || haystack.contains("wave") -> "wav"
                haystack.contains("flac") -> "flac"
                else -> null
            }
            return fromMeta ?: com.varun.obsidian.core.sources.NerdStats.losslessCodecFromUri(url)
        }

        internal fun normalizeFlacMetadata(
            codec: String,
            statedBits: Int?,
            statedSampleRateHz: Int?,
            statedKbps: Int?,
            inferredLossless: Boolean,
            isDolbyAtmos: Boolean = false,
        ): StreamFormat {
            val bits = statedBits ?: if (inferredLossless && (statedKbps ?: 0) > 1420) 24 else 16
            val rate = statedSampleRateHz ?: when {
                inferredLossless && (statedKbps ?: 0) > 2350 -> 96_000
                inferredLossless && (statedKbps ?: 0) > 1420 -> 48_000
                else -> 44_100
            }
            val pcmCeiling = ((rate.toLong() * bits * 2) / 1000L).toInt()
            val cleanKbps = when {
                statedKbps != null && inferredLossless && pcmCeiling > 0 && statedKbps > pcmCeiling -> pcmCeiling
                statedKbps != null -> statedKbps
                inferredLossless -> ((rate.toLong() * bits * 2 * 65L) / 100_000L).toInt().coerceAtLeast(900)
                else -> 320
            }
            return StreamFormat(
                codec = codec,
                sampleRateHz = rate,
                bitDepth = bits,
                kbps = cleanKbps,
                isLossless = inferredLossless,
                isDolbyAtmos = isDolbyAtmos,
            )
        }
    }

    internal fun currentManifest(): AddonManifest? = client.latestManifest()

    internal fun capabilities(health: SourceHealth? = currentRuntimeHealth()): com.varun.obsidian.core.sources.SourceCapabilities {
        val manifest = client.latestManifest()
        val isHealthy = config.enabled && (health == null || health.isOk)
        val downloadsAllowed = config.allowDownloads && (manifest?.downloadsAllowed ?: true)
        val lossless = when {
            observedLossless == false -> false
            observedLossless == true -> true
            manifest != null -> manifest.supportsLossless
            else -> config.supportsLossless || config.checkValidLossless
        }
        val hiRes = observedHiRes || (manifest?.supportsHiRes == true) || config.supportsHiRes
        val dolbyAtmos = observedDolbyAtmos || (manifest?.supportsDolbyAtmos == true) || config.supportsDolbyAtmos
        return com.varun.obsidian.core.sources.SourceCapabilities(
            lossless = (lossless || hiRes) && isHealthy,
            hiRes = hiRes && isHealthy,
            dolbyAtmos = dolbyAtmos && isHealthy,
            downloads = downloadsAllowed && isHealthy,
            verified = config.enabled && (health is SourceHealth.Ok),
        )
    }

    private fun recordObservedTracks(tracks: List<AddonTrack>) {
        if (tracks.any { it.isHiRes }) observedHiRes = true
        if (tracks.any { it.isLossless }) observedLossless = true
        if (tracks.any { it.isDolbyAtmos }) observedDolbyAtmos = true
    }

    internal fun currentRuntimeHealth(): SourceHealth? {
        val err = client.lastRuntimeError ?: return null
        if (client.lastSuccessAtMs > client.lastErrorAtMs) return null
        return if (err.isRejected) SourceHealth.Rejected(err.reason) else SourceHealth.Unreachable(err.reason)
    }

    override suspend fun health(): SourceHealth = withContext(Dispatchers.IO) {
        if (config.baseUrl.isBlank()) {
            return@withContext SourceHealth.Rejected("An addon URL is required")
        }
        val parsedBase = config.baseUrl.toHttpUrlOrNull()
            ?: return@withContext SourceHealth.Rejected("Invalid addon URL")
        if (!AddonClient.isAllowedUrlScheme(parsedBase)) {
            return@withContext SourceHealth.Rejected("HTTPS required — plain http:// is not allowed for remote addons")
        }
        val manifestResult = client.manifest(forceRefresh = true)
        val manifest = manifestResult.getOrNull()
        if (manifest != null) {
            if (manifest.resources.isNotEmpty() && !manifest.isPlayable) {
                val declared = manifest.resources.joinToString(", ")
                val msg = "Addon declares [$declared] — Obsidian requires search capability"
                client.recordFailure(IllegalStateException(msg))
                return@withContext SourceHealth.Rejected(msg)
            }
            val searchResult = client.probeSearchTracks(forceRefresh = true, wantsDolbyAtmos = manifest.supportsDolbyAtmos)
            val tracks = searchResult.getOrNull()
            if (tracks != null) {
                recordObservedTracks(tracks)
                val detail = listOfNotNull(
                    manifest.displayName.takeIf { it.isNotBlank() },
                    manifest.version.takeIf { it.isNotBlank() }?.let { "v$it" }
                ).joinToString(" ").ifBlank { null }
                return@withContext SourceHealth.Ok(detail)
            }
            val searchErr = searchResult.exceptionOrNull()!!
            val summary = AddonClient.describeError(searchErr, context = "Search failed")
            return@withContext if (summary.isRejected) {
                SourceHealth.Rejected(summary.reason)
            } else {
                SourceHealth.Unreachable(summary.reason)
            }
        }

        val manifestErr = manifestResult.exceptionOrNull()!!
        val manifestAuthCode = (manifestErr as? AddonClient.HttpStatusException)?.code?.takeIf { it == 401 || it == 403 }
        if (manifestAuthCode != null) {
            val summary = AddonClient.describeError(manifestErr)
            return@withContext SourceHealth.Rejected(summary.reason)
        }

        // Fallback for simple REST servers without /manifest.json: probe /search directly
        val searchResult = client.probeSearchTracks(forceRefresh = true)
        val fallbackTracks = searchResult.getOrNull()
        if (fallbackTracks != null) {
            recordObservedTracks(fallbackTracks)
            return@withContext SourceHealth.Ok("Connected (search works)")
        }
        val searchErr = searchResult.exceptionOrNull()
        val manifestCode = (manifestErr as? AddonClient.HttpStatusException)?.code
        val chosenErr = if (manifestCode == 404 && searchErr != null) searchErr else (searchErr ?: manifestErr)
        val summary = AddonClient.describeError(chosenErr)
        client.recordFailure(chosenErr)
        if (summary.isRejected) {
            SourceHealth.Rejected(summary.reason)
        } else {
            SourceHealth.Unreachable(summary.reason)
        }
    }

    private data class StreamProbeOutcome(
        val resolvedUrl: String? = null,
        val okHealth: SourceHealth.Ok? = null,
        val errorHealth: SourceHealth? = null,
        val hardReject: Boolean = false,
    )

    /**
     * Deep pre-save verification used by Settings -> Sources: runs a single HTTPS + manifest check,
     * a single uncached search, and parallel single-shot `/stream` + `Range: bytes=0-63` checks so
     * verification finishes in a few seconds while catching 404s, spoofed MP4s, and prank URLs.
     */
    suspend fun verifyDeep(): SourceHealth = withContext(Dispatchers.IO) {
        if (config.baseUrl.isBlank()) {
            return@withContext SourceHealth.Rejected("An addon URL is required")
        }
        val parsedBase = config.baseUrl.toHttpUrlOrNull()
            ?: return@withContext SourceHealth.Rejected("Invalid addon URL")
        if (!AddonClient.isAllowedUrlScheme(parsedBase)) {
            return@withContext SourceHealth.Rejected("HTTPS required — plain http:// is not allowed for remote addons")
        }

        val manifestRes = client.manifest(forceRefresh = true)
        val manifest = manifestRes.getOrNull()
        if (manifest != null && manifest.resources.isNotEmpty() && !manifest.isPlayable) {
            val declared = manifest.resources.joinToString(", ")
            return@withContext SourceHealth.Rejected("Addon declares [$declared] — Obsidian requires search capability")
        }
        val manifestErr = manifestRes.exceptionOrNull()
        val manifestAuthCode = (manifestErr as? AddonClient.HttpStatusException)?.code?.takeIf { it == 401 || it == 403 }
        if (manifestAuthCode != null) {
            return@withContext SourceHealth.Rejected(AddonClient.describeError(manifestErr).reason)
        }

        val searchRes = client.search("test", AddonClient.TIER_LOSSLESS, skipCache = true, bypassCooldown = true)
        if (searchRes.isFailure) {
            val searchErr = searchRes.exceptionOrNull()!!
            val summary = AddonClient.describeError(searchErr, context = if (manifest != null) "Search failed" else null)
            return@withContext if (summary.isRejected) SourceHealth.Rejected(summary.reason) else SourceHealth.Unreachable(summary.reason)
        }
        var tracks = searchRes.getOrNull().orEmpty()
        if (tracks.isEmpty()) {
            tracks = client.search("love", AddonClient.TIER_LOSSLESS, skipCache = true, bypassCooldown = true).getOrNull().orEmpty()
        }
        if (tracks.isEmpty()) {
            return@withContext SourceHealth.Rejected("Addon search returned no playable tracks")
        }
        recordObservedTracks(tracks)

        val baseLabel = manifest?.let {
            listOfNotNull(
                it.displayName.takeIf { d -> d.isNotBlank() },
                it.version.takeIf { v -> v.isNotBlank() }?.let { v -> "v$v" }
            ).joinToString(" ").ifBlank { null }
        } ?: "Connected"

        val candidates = tracks
            .filter { it.id.isNotBlank() }
            .sortedWith(
                compareByDescending<AddonTrack> { !it.id.startsWith("swap_", ignoreCase = true) }
                    .thenByDescending { it.isLossless || it.isDolbyAtmos }
            )
            .take(3)

        coroutineScope {
            val results = Channel<StreamProbeOutcome>(candidates.size)
            val jobs = candidates.map { track ->
                async {
                    val outcome = withTimeoutOrNull(25_000L) {
                        probeSingleStreamCandidate(track, baseLabel)
                    } ?: StreamProbeOutcome(errorHealth = SourceHealth.Unreachable("Stream check timed out"))
                    results.trySend(outcome)
                }
            }
            val seenUrls = HashSet<String>()
            var firstOk: SourceHealth.Ok? = null
            var lastRejected: SourceHealth.Rejected? = null
            var lastUnreachable: SourceHealth.Unreachable? = null
            var remaining = candidates.size
            try {
                while (remaining > 0) {
                    val outcome = if (firstOk == null) {
                        results.receive()
                    } else {
                        withTimeoutOrNull(2_000L) { results.receive() } ?: break
                    }
                    remaining--
                    if (outcome.resolvedUrl != null && !seenUrls.add(outcome.resolvedUrl)) {
                        jobs.forEach { it.cancel() }
                        return@coroutineScope SourceHealth.Rejected("Invalid/prank addon: serves identical audio URL for different tracks")
                    }
                    if (outcome.hardReject && outcome.errorHealth is SourceHealth.Rejected) {
                        // Only abort immediately for unambiguous prank/fake/DRM/insecure-URL failures.
                        // Individual missing/404 tracks let sibling candidates finish.
                        val reasonLower = outcome.errorHealth.reason.lowercase(Locale.ROOT)
                        val isDefinitePrankOrSecurity = reasonLower.contains("fake ") ||
                            reasonLower.contains("identical") ||
                            reasonLower.contains("https") ||
                            reasonLower.contains("insecure http") ||
                            reasonLower.contains("drm")
                        if (isDefinitePrankOrSecurity) {
                            jobs.forEach { it.cancel() }
                            return@coroutineScope outcome.errorHealth
                        }
                        lastRejected = outcome.errorHealth
                    } else if (outcome.errorHealth is SourceHealth.Rejected) {
                        lastRejected = outcome.errorHealth
                    } else if (outcome.errorHealth is SourceHealth.Unreachable) {
                        lastUnreachable = outcome.errorHealth
                    }
                    if (outcome.okHealth != null && firstOk == null) {
                        firstOk = outcome.okHealth
                        if (seenUrls.size >= 2) break
                    }
                }
                firstOk ?: lastUnreachable ?: lastRejected
                    ?: SourceHealth.Rejected("Could not verify a working audio stream from addon")
            } finally {
                jobs.forEach { it.cancel() }
                results.close()
            }.also { result ->
                if (result is SourceHealth.Ok) {
                    if (observedLossless == null) observedLossless = true
                } else if (result is SourceHealth.Rejected) {
                    observedLossless = false
                }
            }
        }
    }

    private suspend fun probeSingleStreamCandidate(
        track: AddonTrack,
        baseLabel: String,
    ): StreamProbeOutcome {
        val streamRes = client.stream(
            trackId = track.id,
            tier = AddonClient.TIER_LOSSLESS,
            wantsDolbyAtmos = false,
            retryTransient5xx = false,
        )
        val answer = streamRes.getOrNull()
        val rawUrl = answer?.resolvedStreamUrl ?: track.streamURL?.ifBlank { null }
        if (answer?.isEncrypted == true) {
            return StreamProbeOutcome(
                errorHealth = SourceHealth.Rejected("Addon returned DRM-encrypted stream"),
                hardReject = true,
            )
        }
        if (rawUrl == null) {
            val err = streamRes.exceptionOrNull()
            val healthErr = if (err != null) {
                val summary = AddonClient.describeError(err, context = "Stream check failed")
                if (summary.isRejected) SourceHealth.Rejected(summary.reason) else SourceHealth.Unreachable(summary.reason)
            } else {
                SourceHealth.Rejected("Addon stream response contained no playable URL")
            }
            return StreamProbeOutcome(errorHealth = healthErr)
        }

        val resolvedUrl = if (rawUrl.startsWith("/")) "${config.baseUrl.trimEnd('/')}$rawUrl" else rawUrl
        val codec = answer?.statedCodec
            ?: answer?.statedContainer
            ?: inferredLosslessCodec(answer, resolvedUrl, track.format)
            ?: if (answer?.isDolbyAtmos == true) inferredAtmosCodec(answer, resolvedUrl, track.format)
            else if (answer?.isLossless == true || track.isLossless) "flac"
            else track.format.ifBlank { "" }
        val inferredLossless = when {
            answer?.isDolbyAtmos == true -> false
            codec.isNotBlank() && NerdStats.isKnownLossyMime(codec) -> false
            codec.isNotBlank() && NerdStats.isLosslessMime(codec) -> answer?.isLossless ?: true
            else -> answer?.isLossless ?: track.isLossless
        }
        val headers = mergeOriginHeaders(resolvedUrl, answer?.headers)

        val headerErr = client.inspectAudioStream(
            streamUrl = resolvedUrl,
            headers = headers,
            claimedCodec = codec.ifBlank { null },
            claimedIsLossless = inferredLossless,
        )
        if (headerErr != null) {
            val healthErr = if (headerErr.isRejected) SourceHealth.Rejected(headerErr.reason) else SourceHealth.Unreachable(headerErr.reason)
            return StreamProbeOutcome(
                resolvedUrl = resolvedUrl,
                errorHealth = healthErr,
                hardReject = headerErr.isRejected,
            )
        }
        // Reject only when the addon explicitly returns a known lossy codec instead of lossless.
        // Healthy addons that omit format metadata in JSON (or serve valid audio bytes) are allowed.
        val hasExplicitLossyCodec = codec.isNotBlank() && NerdStats.isKnownLossyMime(codec)
        if (!inferredLossless && answer?.isDolbyAtmos != true && hasExplicitLossyCodec) {
            return StreamProbeOutcome(
                resolvedUrl = resolvedUrl,
                errorHealth = SourceHealth.Rejected("Addon returned lossy audio (${codec.uppercase(Locale.ROOT)}), not Lossless"),
            )
        }
        val codecBadge = codec.takeIf { it.isNotBlank() }?.let { NerdStats.codecLabel(it) ?: it.uppercase(Locale.ROOT) }
        observedLossless = inferredLossless || (!hasExplicitLossyCodec && answer?.isDolbyAtmos != true)
        if (answer?.isDolbyAtmos == true || track.isDolbyAtmos) {
            observedDolbyAtmos = true
        }
        if (track.isHiRes || (answer?.bits ?: 0) > 16 || (answer?.sampleRateHz ?: 0) > 48_000) {
            observedHiRes = true
        }
        val verifiedDetail = when {
            codecBadge != null && (inferredLossless || !hasExplicitLossyCodec) -> "$baseLabel · Lossless ($codecBadge) verified"
            answer?.isDolbyAtmos == true -> "$baseLabel · Dolby Atmos verified"
            else -> "$baseLabel · Audio stream verified"
        }
        return StreamProbeOutcome(
            resolvedUrl = resolvedUrl,
            okHealth = SourceHealth.Ok(verifiedDetail),
        )
    }

    private fun mergeOriginHeaders(url: String, responseHeaders: Map<String, String>?): Map<String, String> {
        val baseOriginHost = runCatching { java.net.URI(config.baseUrl).host }.getOrNull()
        val streamOriginHost = runCatching { java.net.URI(url).host }.getOrNull()
        return buildMap {
            if (config.customHeaders.isNotEmpty() && !baseOriginHost.isNullOrBlank() && baseOriginHost.equals(streamOriginHost, ignoreCase = true)) {
                putAll(config.customHeaders)
            }
            responseHeaders?.let { putAll(it) }
        }
    }

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?
    ): List<SourceCandidate> = withContext(Dispatchers.IO) {
        if (query.isBlank() || !config.enabled) return@withContext emptyList()
        if (client.isCoolingDown()) {
            ObsidianLog.d(TAG, "${config.displayName}: skipping search during cooldown")
            return@withContext emptyList()
        }
        val tier = request?.tier ?: "lossless"
        val wantsDolby = request?.wantsDolbyAtmos == true
        val result = client.search(query, tier, wantsDolby).getOrElse {
            ObsidianLog.w(TAG, "${config.displayName}: search failed — ${it.message}")
            return@withContext emptyList()
        }
        recordObservedTracks(result)

        result.take(limit).map { track ->
            cachedRows[track.id] = track
            SourceCandidate(
                trackId = track.id,
                title = track.title,
                artist = track.artist,
                album = track.album.ifBlank { null },
                durationSec = track.durationSec,
                durationText = track.durationSec?.let {
                    "${it / 60}:${"%02d".format(Locale.ROOT, it % 60)}"
                },
                thumbnailUrl = track.artworkURL,
                format = track.format,
                isLossless = track.isLossless,
                isDolbyAtmos = track.isDolbyAtmos,
                sourceQuality = when {
                    track.isDolbyAtmos -> "DOLBY_ATMOS"
                    track.isHiRes -> "HI_RES_LOSSLESS"
                    track.isLossless -> "LOSSLESS"
                    else -> "HIGH"
                },
                isrc = track.isrc,
            )
        }
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? = withContext(Dispatchers.IO) {
        if (!config.enabled) return@withContext null
        val cachedStreamUrl = cachedRows[trackId]?.streamURL?.ifBlank { null }
        val now = System.currentTimeMillis()
        unavailableTracks[trackId]?.let { entry ->
            if ((now - entry.recordedAtMs) < entry.ttlMs && cachedStreamUrl == null) {
                return@withContext null
            }
            unavailableTracks.remove(trackId)
        }
        if (client.isCoolingDown() && cachedStreamUrl == null) {
            return@withContext null
        }

        val tier = request.tier
        val wantsDolby = request.wantsDolbyAtmos
        val streamResult = if (client.isCoolingDown()) null else client.stream(trackId, tier, wantsDolby)
        val answer = streamResult?.getOrNull()
        val rawUrl = answer?.resolvedStreamUrl ?: cachedStreamUrl
        if (rawUrl == null || answer?.isEncrypted == true) {
            if (unavailableTracks.size >= 128) unavailableTracks.clear()
            val detail = streamResult?.exceptionOrNull()?.message
                ?: answer?.error
                ?: if (answer?.isEncrypted == true) "DRM-encrypted stream" else "no stream URL"
            val ttl = unavailableTtlMs(streamResult?.exceptionOrNull(), answer?.error)
            unavailableTracks[trackId] = UnavailableEntry(recordedAtMs = now, ttlMs = ttl)
            ObsidianLog.w(TAG, "${config.displayName}: unavailable for $trackId ($detail)")
            return@withContext null
        }
        val url = if (rawUrl.startsWith("/")) "${config.baseUrl.trimEnd('/')}$rawUrl" else rawUrl

        val codec = answer?.statedCodec
            ?: answer?.statedContainer
            ?: inferredLosslessCodec(answer, url, cachedRows[trackId]?.format)
            ?: if (answer?.isDolbyAtmos == true) inferredAtmosCodec(answer, url, cachedRows[trackId]?.format)
            else if (answer?.isLossless == true) "flac"
            else cachedRows[trackId]?.format?.ifBlank { null }
            ?: "m4a"

        val inferredLossless = when {
            answer?.isDolbyAtmos == true -> false
            com.varun.obsidian.core.sources.NerdStats.isKnownLossyMime(codec) -> false
            com.varun.obsidian.core.sources.NerdStats.isLosslessMime(codec) -> answer?.isLossless ?: true
            else -> answer?.isLossless ?: cachedRows[trackId]?.isLossless ?: false
        }

        val format = normalizeFlacMetadata(
            codec = codec,
            statedBits = answer?.bits,
            statedSampleRateHz = answer?.sampleRateHz,
            statedKbps = answer?.kbps,
            inferredLossless = inferredLossless,
            isDolbyAtmos = answer?.isDolbyAtmos ?: cachedRows[trackId]?.isDolbyAtmos ?: false,
        )
        if (format.isDolbyAtmos) {
            observedDolbyAtmos = true
        } else if (format.isLossless == true) {
            observedLossless = true
            if ((format.bitDepth ?: 16) > 16 || (format.sampleRateHz ?: 44100) > 48_000) {
                observedHiRes = true
            }
        }

        val transport = answer?.transport
        transport?.let { com.varun.obsidian.core.playback.StreamContainer.declare(url, it) }

        val baseOriginHost = runCatching { java.net.URI(config.baseUrl).host }.getOrNull()
        val streamOriginHost = runCatching { java.net.URI(url).host }.getOrNull()
        val mergedHeaders = buildMap {
            if (config.customHeaders.isNotEmpty() && !baseOriginHost.isNullOrBlank() && baseOriginHost.equals(streamOriginHost, ignoreCase = true)) {
                putAll(config.customHeaders)
            }
            answer?.headers?.let { putAll(it) }
        }

        SourceStream(
            url = url,
            format = format,
            headers = mergedHeaders,
            durationSec = cachedRows[trackId]?.durationSec,
            sourceConfigId = configId
        )
    }
}
