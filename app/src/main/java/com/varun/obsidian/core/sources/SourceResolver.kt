package com.varun.obsidian.core.sources

import android.net.Uri
import com.varun.obsidian.core.audio.DeviceCodecs
import com.varun.obsidian.core.audio.MusicQuality
import com.varun.obsidian.core.data.local.UserPreferencesManager
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

object SourceResolver {
    private const val TAG = "SourceResolver"
    internal const val HOST_TRANSIENT_COOLDOWN_MS = 90_000L
    internal const val URL_FAILURE_COOLDOWN_MS = 5 * 60 * 1000L
    internal const val REJECTED_CANDIDATE_TTL_MS = 30 * 60 * 1000L
    internal const val LOSSLESS_SIBLING_GRACE_MS = 2_000L
    internal const val PARTIAL_BEST_SIBLING_GRACE_MS = 3_500L
    internal const val HIGHER_RANK_GRACE_MS = 1_500L

    private var prefsManager: UserPreferencesManager? = null
    private val cooledDownHosts = com.varun.obsidian.core.playback.boundedLruMap<String, Long>(64)
    private val failedAlternativeUrls = com.varun.obsidian.core.playback.boundedLruMap<String, Long>(64)
    private val rejectedCandidateUrls = com.varun.obsidian.core.playback.boundedLruMap<String, Long>(256)
    private val rejectedCandidateKeys = com.varun.obsidian.core.playback.boundedLruMap<String, Long>(256)
    private val resolvedCandidateKeyByUrl = com.varun.obsidian.core.playback.boundedLruMap<String, String>(256)

    internal val preferencesManager: UserPreferencesManager?
        get() = prefsManager

    fun init(manager: UserPreferencesManager) {
        prefsManager = manager
    }

    internal fun extractHost(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return runCatching { java.net.URI(url).host?.lowercase()?.takeIf { it.isNotBlank() } }.getOrNull()
    }

    internal fun isFirstPartyYouTubeHost(host: String): Boolean =
        host.endsWith("googlevideo.com") ||
            host.endsWith("youtube.com") ||
            host.endsWith("youtu.be") ||
            host.endsWith("googleapis.com")

    fun reportHostHttpFailure(
        url: String?,
        httpStatus: Int?,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (url.isNullOrBlank() || httpStatus == null) return
        val host = extractHost(url) ?: return
        if (isFirstPartyYouTubeHost(host)) return
        failedAlternativeUrls[url] = nowMs + URL_FAILURE_COOLDOWN_MS
        if (httpStatus == 503 || httpStatus == 502 || httpStatus == 504 || httpStatus == 429) {
            cooledDownHosts[host] = nowMs + HOST_TRANSIENT_COOLDOWN_MS
        }
    }

    fun isStreamUrlOrHostCooledDown(
        url: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (url.isNullOrBlank()) return false
        val urlUntil = failedAlternativeUrls[url]
        if (urlUntil != null) {
            if (nowMs < urlUntil) return true
            failedAlternativeUrls.remove(url)
        }
        val host = extractHost(url) ?: return false
        if (isFirstPartyYouTubeHost(host)) return false
        val hostUntil = cooledDownHosts[host] ?: return false
        if (nowMs < hostUntil) return true
        cooledDownHosts.remove(host)
        return false
    }

    private fun candidateKeyOf(sourceConfigId: String, trackId: String): String =
        "$sourceConfigId|$trackId"

    private fun scopedUrlKey(mediaId: String?, url: String): String =
        if (!mediaId.isNullOrBlank()) "$mediaId|$url" else url

    /**
     * Remembers which `(sourceConfigId, trackId)` produced [streamUrl] so a later format/codec
     * rejection can skip both the URL and the candidate even if the provider re-signs the URL.
     */
    internal fun recordResolvedCandidate(
        streamUrl: String,
        sourceConfigId: String,
        trackId: String,
    ) {
        if (streamUrl.isBlank() || sourceConfigId.isBlank() || trackId.isBlank()) return
        synchronized(resolvedCandidateKeyByUrl) {
            resolvedCandidateKeyByUrl[streamUrl] = candidateKeyOf(sourceConfigId, trackId)
        }
    }

    /**
     * Rejects a specific mislabeled or undecodable candidate URL/key for the session without
     * blacklisting the entire track or provider host.
     */
    fun rejectCandidateStream(
        mediaId: String? = null,
        streamUrl: String? = null,
        candidateKey: String? = null,
        reason: String = "unsupported_audio",
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val until = nowMs + REJECTED_CANDIDATE_TTL_MS
        val cleanUrl = streamUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanUrl != null) {
            synchronized(rejectedCandidateUrls) {
                rejectedCandidateUrls[scopedUrlKey(mediaId, cleanUrl)] = until
                rejectedCandidateUrls[cleanUrl] = until
            }
            val mappedKey = synchronized(resolvedCandidateKeyByUrl) { resolvedCandidateKeyByUrl[cleanUrl] }
            if (mappedKey != null) {
                synchronized(rejectedCandidateKeys) {
                    if (!mediaId.isNullOrBlank()) {
                        rejectedCandidateKeys["$mediaId|$mappedKey"] = until
                    }
                    rejectedCandidateKeys[mappedKey] = until
                }
            }
        }
        val cleanKey = candidateKey?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanKey != null) {
            synchronized(rejectedCandidateKeys) {
                if (!mediaId.isNullOrBlank()) {
                    rejectedCandidateKeys["$mediaId|$cleanKey"] = until
                }
                rejectedCandidateKeys[cleanKey] = until
            }
        }
        if (cleanUrl != null || cleanKey != null) {
            ObsidianLog.w(TAG, "Rejected candidate for mediaId=$mediaId reason=$reason key=${cleanKey ?: "url"}")
        }
    }

    fun isCandidateRejected(
        mediaId: String? = null,
        sourceConfigId: String? = null,
        candidateTrackId: String? = null,
        streamUrl: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (!sourceConfigId.isNullOrBlank() && !candidateTrackId.isNullOrBlank()) {
            val baseKey = candidateKeyOf(sourceConfigId, candidateTrackId)
            val scopedKey = if (!mediaId.isNullOrBlank()) "$mediaId|$baseKey" else null
            synchronized(rejectedCandidateKeys) {
                if (scopedKey != null) {
                    val until = rejectedCandidateKeys[scopedKey]
                    if (until != null) {
                        if (nowMs < until) return true
                        rejectedCandidateKeys.remove(scopedKey)
                    }
                }
                val until = rejectedCandidateKeys[baseKey]
                if (until != null) {
                    if (nowMs < until) return true
                    rejectedCandidateKeys.remove(baseKey)
                }
            }
        }
        val cleanUrl = streamUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val scoped = scopedUrlKey(mediaId, cleanUrl)
        synchronized(rejectedCandidateUrls) {
            val scopedUntil = rejectedCandidateUrls[scoped]
            if (scopedUntil != null) {
                if (nowMs < scopedUntil) return true
                rejectedCandidateUrls.remove(scoped)
            }
            val urlUntil = rejectedCandidateUrls[cleanUrl]
            if (urlUntil != null) {
                if (nowMs < urlUntil) return true
                rejectedCandidateUrls.remove(cleanUrl)
            }
        }
        return false
    }

    internal fun clearCooldownsForTest() {
        cooledDownHosts.clear()
        failedAlternativeUrls.clear()
        rejectedCandidateUrls.clear()
        rejectedCandidateKeys.clear()
        resolvedCandidateKeyByUrl.clear()
    }

    fun clearHostCooldown(host: String) {
        val targetHost = host.trim().lowercase()
        if (targetHost.isEmpty()) return
        val hostIterator = cooledDownHosts.keys.iterator()
        while (hostIterator.hasNext()) {
            val h = hostIterator.next()
            if (h == targetHost || h.endsWith(".$targetHost")) {
                hostIterator.remove()
            }
        }
        val iterator = failedAlternativeUrls.keys.iterator()
        while (iterator.hasNext()) {
            val urlHost = extractHost(iterator.next())
            if (urlHost == targetHost || (urlHost != null && urlHost.endsWith(".$targetHost"))) {
                iterator.remove()
            }
        }
    }

    fun requestForNow(): StreamRequest {
        val manager = prefsManager ?: return StreamRequest.Lossless()
        val wantsDolby = manager.dolbyAtmos
        val wantsLossless = manager.effectiveAudioQuality.isLossless ||
            MusicQuality.isLossless(manager.musicQuality)
        return if (wantsLossless) {
            StreamRequest.Lossless(wantsDolbyAtmos = wantsDolby)
        } else when (manager.effectiveAudioQuality) {
            com.varun.obsidian.core.settings.AudioQuality.HIGH -> StreamRequest.Best(wantsDolbyAtmos = wantsDolby)
            com.varun.obsidian.core.settings.AudioQuality.MEDIUM -> StreamRequest.Capped(192, wantsDolbyAtmos = wantsDolby)
            com.varun.obsidian.core.settings.AudioQuality.LOW -> StreamRequest.Capped(96, wantsDolbyAtmos = wantsDolby)
            else -> StreamRequest.Best(wantsDolbyAtmos = wantsDolby)
        }
    }

    fun canSubstituteForYouTube(forDownload: Boolean = false): Boolean {
        val active = if (forDownload) SourceRegistry.activeForDownloads() else SourceRegistry.activeForPlayback()
        return active.any { it.kind != SourceKind.YOUTUBE }
    }

    fun targetIn(uri: Uri): TrackMatcher.Target = TrackMatcher.Target(
        title = uri.getQueryParameter("n").orEmpty(),
        artist = uri.getQueryParameter("a").orEmpty(),
        durationSec = uri.getQueryParameter("d")?.toIntOrNull(),
        album = uri.getQueryParameter("l"),
        isExplicit = uri.getQueryParameter("e")?.let { it == "1" },
        isVideo = uri.getQueryParameter("m") == "1",
        isDirectYouTube = uri.getQueryParameter("direct") == "1" || uri.getQueryParameter("fallback") == "1",
    )

    suspend fun substituteForYouTube(
        target: TrackMatcher.Target,
        request: StreamRequest = requestForNow(),
        forDownload: Boolean = false,
        rejectManifests: Boolean = forDownload,
    ): SourceStream? = withContext(Dispatchers.IO) {
        if (target.title.isBlank() || target.isVideo) return@withContext null
        val active = if (forDownload) SourceRegistry.activeForDownloads() else SourceRegistry.activeForPlayback()

        // Sources ranked above YouTube (Addon > JioSaavn > YouTube)
        val candidateSources = active.filter { it.kind != SourceKind.YOUTUBE }
        if (candidateSources.isEmpty()) return@withContext null

        val perSourceBudgetMs = if (forDownload) 6_000L else 10_000L
        val maxCandidates = if (forDownload) 2 else 3
        resolveCandidateSourcesParallel(
            candidateSources = candidateSources,
            perSourceBudgetMs = perSourceBudgetMs,
        ) { source ->
            matchAndStream(
                source = source,
                target = target,
                request = request,
                rejectManifests = rejectManifests,
                maxCandidates = maxCandidates,
            )
        }?.let { (source, stream) ->
            ObsidianLog.i(
                TAG,
                "Substituted '${target.title}' with ${source.displayName} (${stream.format.summary})"
            )
            stream
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal suspend fun resolveCandidateSourcesParallel(
        candidateSources: List<MusicSource>,
        perSourceBudgetMs: Long,
        priorityGraceMs: Long = HIGHER_RANK_GRACE_MS,
        resolver: suspend (MusicSource) -> SourceStream?,
    ): Pair<MusicSource, SourceStream>? = coroutineScope {
        if (candidateSources.isEmpty()) return@coroutineScope null
        val rankByJob = LinkedHashMap<Deferred<Pair<MusicSource, SourceStream>?>, Int>(candidateSources.size)
        val pending = ArrayList<Deferred<Pair<MusicSource, SourceStream>?>>(candidateSources.size)
        for ((index, source) in candidateSources.withIndex()) {
            val job = async {
                try {
                    withTimeoutOrNull(perSourceBudgetMs) {
                        resolver(source)
                    }?.let { source to it }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ObsidianLog.w(TAG, "Candidate source ${source.displayName} failed: ${e.message}")
                    null
                }
            }
            rankByJob[job] = index
            pending.add(job)
        }

        var bestRank = Int.MAX_VALUE
        var bestWinner: Pair<MusicSource, SourceStream>? = null
        var graceDeadlineNano: Long? = null
        val effectiveGraceMs = priorityGraceMs.coerceIn(0L, perSourceBudgetMs.coerceAtLeast(0L))

        try {
            while (pending.isNotEmpty()) {
                val hasPendingHigherRank = bestWinner != null && pending.any { rankByJob.getValue(it) < bestRank }
                if (bestWinner != null && !hasPendingHigherRank) {
                    return@coroutineScope bestWinner
                }

                val remainingGraceMs = if (hasPendingHigherRank) {
                    val deadline = graceDeadlineNano ?: (System.nanoTime() + effectiveGraceMs * 1_000_000L).also {
                        graceDeadlineNano = it
                    }
                    ((deadline - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L)
                } else {
                    Long.MAX_VALUE
                }
                if (hasPendingHigherRank && remainingGraceMs <= 0L) {
                    return@coroutineScope bestWinner
                }

                val completed = select<Deferred<Pair<MusicSource, SourceStream>?>?> {
                    pending.forEach { job -> job.onAwait { job } }
                    if (hasPendingHigherRank) {
                        onTimeout(remainingGraceMs) { null }
                    }
                } ?: return@coroutineScope bestWinner

                // Fold in any siblings that finished alongside this completion so rank order wins ties.
                val ready = ArrayList<Deferred<Pair<MusicSource, SourceStream>?>>()
                ready.add(completed)
                pending.forEach { other ->
                    if (other !== completed && other.isCompleted) ready.add(other)
                }
                pending.removeAll(ready.toSet())
                for (job in ready) {
                    val result = job.await() ?: continue
                    val rank = rankByJob.getValue(job)
                    if (rank < bestRank) {
                        bestRank = rank
                        bestWinner = result
                    }
                }
                if (bestRank == 0) {
                    return@coroutineScope bestWinner
                }
            }
            bestWinner
        } finally {
            pending.forEach { it.cancel() }
        }
    }

    enum class AudioQualityTier(val rank: Int) {
        STANDARD(1),       // Lossy < 256kbps (e.g. Opus 160, AAC 128)
        HIGH(2),           // Lossy >= 256kbps (e.g. 320kbps AAC/MP3)
        LOSSLESS(3),       // 16-bit / 44.1-48kHz FLAC
        HI_RES_LOSSLESS(4) // >16-bit (24-bit) FLAC or >48kHz (96/192kHz) FLAC
    }

    fun qualityTierOf(format: StreamFormat?): AudioQualityTier {
        if (format == null) return AudioQualityTier.STANDARD
        val isLossless = format.isLossless == true || NerdStats.isLosslessMime(format.codec)
        if (isLossless) {
            val depth = format.bitDepth ?: 16
            val rate = format.sampleRateHz ?: 44100
            return if (depth > 16 || rate > 48000) {
                AudioQualityTier.HI_RES_LOSSLESS
            } else {
                AudioQualityTier.LOSSLESS
            }
        }
        val kbps = format.kbps ?: 160
        return if (kbps >= 256) {
            AudioQualityTier.HIGH
        } else {
            AudioQualityTier.STANDARD
        }
    }

    internal fun wantsLosslessForPlayback(): Boolean {
        val manager = prefsManager ?: return true
        return manager.effectiveAudioQuality.isLossless ||
            MusicQuality.isLossless(manager.musicQuality)
    }

    internal fun losslessCodecPreferenceRank(format: StreamFormat): Int {
        val c = format.codec?.lowercase(java.util.Locale.ROOT).orEmpty()
        return when {
            c.contains("flac") -> 3
            c.contains("wav") || c.contains("pcm") || c.contains("aiff") -> 2
            c.contains("alac") -> 1
            c.contains("ape") -> 0
            else -> 1
        }
    }

    internal fun isPreferredSameTierCandidate(
        candidate: StreamFormat,
        current: StreamFormat,
    ): Boolean {
        val candTier = qualityTierOf(candidate)
        if (candTier != qualityTierOf(current)) return false
        if (candTier != AudioQualityTier.LOSSLESS && candTier != AudioQualityTier.HI_RES_LOSSLESS) {
            return false
        }
        return losslessCodecPreferenceRank(candidate) > losslessCodecPreferenceRank(current)
    }

    fun isBetterQuality(
        candidate: StreamFormat,
        current: StreamFormat?,
        wantsDolby: Boolean = prefsManager?.dolbyAtmos == true,
        wantsLossless: Boolean = wantsLosslessForPlayback(),
    ): Boolean {
        if (!DeviceCodecs.canDecodeFormat(candidate)) return false
        if (current == null) return wantsLossless || (wantsDolby && candidate.isDolbyAtmos)

        if (!wantsDolby && candidate.isDolbyAtmos && !current.isDolbyAtmos) {
            return false
        }

        if (wantsDolby) {
            // When Dolby Atmos toggle is on, prioritize genuine Dolby Atmos streams
            if (candidate.isDolbyAtmos && !current.isDolbyAtmos) {
                return true
            }
            if (current.isDolbyAtmos && !candidate.isDolbyAtmos) {
                return false
            }
            if (candidate.isDolbyAtmos && current.isDolbyAtmos) {
                val candKbps = candidate.kbps ?: 448
                val currKbps = current.kbps ?: 448
                return candKbps > currKbps
            }
        }

        // Only Lossless tier allows stereo upgrades (High / Lossless / Hi-Res); Medium / Low / High stay untouched
        // unless upgrading specifically to Dolby Atmos above.
        if (!wantsLossless) {
            return false
        }

        val candTier = qualityTierOf(candidate)
        val currTier = qualityTierOf(current)

        // Monotonic quality rule: candidate must NEVER be a lower tier!
        if (candTier.rank < currTier.rank) {
            return false
        }

        // Strictly higher tier (e.g. Standard -> High/Lossless/Hi-Res, High -> Lossless/Hi-Res, Lossless -> Hi-Res)
        if (candTier.rank > currTier.rank) {
            return true
        }

        // Same tier comparisons
        return when (currTier) {
            AudioQualityTier.HI_RES_LOSSLESS -> {
                // If already at Hi-Res Lossless, only swap if candidate has strictly higher bit depth or sample rate
                val candBits = candidate.bitDepth ?: 24
                val currBits = current.bitDepth ?: 24
                val candRate = candidate.sampleRateHz ?: 48000
                val currRate = current.sampleRateHz ?: 48000
                (candBits > currBits && candRate >= currRate) || (candRate > currRate && candBits >= currBits)
            }
            AudioQualityTier.LOSSLESS -> {
                // Both are standard 16-bit/44.1-48kHz FLAC; do not swap equal lossless streams
                false
            }
            AudioQualityTier.HIGH -> {
                val candKbps = candidate.kbps ?: 256
                val currKbps = current.kbps ?: 256
                candKbps >= currKbps + 64
            }
            AudioQualityTier.STANDARD -> {
                // Don't swap standard for standard
                false
            }
        }
    }

    private fun isSourceCapableOfBeating(
        source: MusicSource,
        playingTier: AudioQualityTier,
        wantsDolby: Boolean,
        wantsLossless: Boolean,
    ): Boolean {
        if (source.kind == SourceKind.YOUTUBE) return false
        if (wantsDolby && source.kind == SourceKind.ADDON) return true
        if (!wantsLossless) return false
        // JioSaavn streams max out at 320kbps AAC (HIGH tier); querying it for HIGH/LOSSLESS tracks is futile.
        if (source.kind == SourceKind.JIOSAAVN && playingTier.rank >= AudioQualityTier.HIGH.rank) {
            return false
        }
        return true
    }

    fun canUpgradeBeyond(
        playing: StreamFormat?,
        wantsDolby: Boolean = prefsManager?.dolbyAtmos == true,
        wantsLossless: Boolean = wantsLosslessForPlayback(),
    ): Boolean {
        if (playing?.isDolbyAtmos == true) return false
        if (!wantsDolby && !wantsLossless) return false
        val currentTier = qualityTierOf(playing)
        if (!wantsDolby && currentTier == AudioQualityTier.HI_RES_LOSSLESS) return false
        return SourceRegistry.activeForPlayback().any { isSourceCapableOfBeating(it, currentTier, wantsDolby, wantsLossless) }
    }

    suspend fun upgradeFor(
        target: TrackMatcher.Target,
        playing: StreamFormat?,
        servedBy: String?,
        forceLossless: Boolean = false,
    ): SourceStream? = withContext(Dispatchers.IO) {
        if (target.title.isBlank()) return@withContext null
        val wantsDolby = prefsManager?.dolbyAtmos == true
        val wantsLossless = forceLossless || wantsLosslessForPlayback()
        if (playing?.isDolbyAtmos == true) {
            ObsidianLog.d(TAG, "Already playing Dolby Atmos for '${target.title}'; no scan needed")
            return@withContext null
        }
        if (!wantsDolby && !wantsLossless) {
            return@withContext null
        }
        val currentTier = qualityTierOf(playing)
        // If already playing Hi-Res Lossless, never scan for downgrade or alternate sources unless user wants Dolby Atmos
        if (!wantsDolby && currentTier == AudioQualityTier.HI_RES_LOSSLESS) {
            ObsidianLog.d(TAG, "Already playing Hi-Res Lossless for '${target.title}'; no scan needed")
            return@withContext null
        }
        val active = SourceRegistry.activeForPlayback()
        val request = if (forceLossless) StreamRequest.Lossless(wantsDolbyAtmos = wantsDolby) else requestForNow()

        val candidates = active.filter {
            it.configId != servedBy && isSourceCapableOfBeating(it, currentTier, wantsDolby, wantsLossless)
        }
        if (candidates.isEmpty()) return@withContext null
        val bestStream = resolveBestUpgradeStream(
            candidateSources = candidates,
            playing = playing,
            wantsDolby = wantsDolby,
            wantsLossless = wantsLossless,
            perSourceBudgetMs = UPGRADE_SOURCE_BUDGET_MS,
        ) { source ->
            matchAndStream(source, target, request, maxCandidates = 4, minBaseline = playing)
        }
        if (bestStream != null) {
            ObsidianLog.i(
                TAG,
                "Found upgrade for '${target.title}': ${bestStream.format.summary} (tier=${qualityTierOf(bestStream.format)}, atmos=${bestStream.format.isDolbyAtmos})"
            )
        }
        bestStream
    }

    private const val UPGRADE_SOURCE_BUDGET_MS = 28_000L

    internal suspend fun resolveBestUpgradeStream(
        candidateSources: List<MusicSource>,
        playing: StreamFormat?,
        wantsDolby: Boolean,
        wantsLossless: Boolean = wantsLosslessForPlayback(),
        perSourceBudgetMs: Long = UPGRADE_SOURCE_BUDGET_MS,
        resolver: suspend (MusicSource) -> SourceStream?,
    ): SourceStream? = coroutineScope {
        if (candidateSources.isEmpty()) return@coroutineScope null
        val results = kotlinx.coroutines.channels.Channel<SourceStream?>(candidateSources.size)
        val jobs = candidateSources.map { source ->
            async {
                val stream = try {
                    withTimeoutOrNull(perSourceBudgetMs) { resolver(source) }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                results.trySend(stream)
            }
        }
        var bestStream: SourceStream? = null
        var bestFormat = playing
        try {
            repeat(candidateSources.size) {
                val stream = results.receive() ?: return@repeat
                if (!DeviceCodecs.canDecodeFormat(stream.format)) return@repeat
                val currentBest = bestFormat
                val strictlyBetter = isBetterQuality(
                    candidate = stream.format,
                    current = currentBest,
                    wantsDolby = wantsDolby,
                    wantsLossless = wantsLossless,
                )
                val sameTierCodecBetter = bestStream != null &&
                    currentBest != null &&
                    !strictlyBetter &&
                    !isBetterQuality(
                        candidate = currentBest,
                        current = stream.format,
                        wantsDolby = wantsDolby,
                        wantsLossless = wantsLossless,
                    ) &&
                    isPreferredSameTierCandidate(stream.format, currentBest)
                if (strictlyBetter || sameTierCodecBetter) {
                    bestStream = stream
                    bestFormat = stream.format
                    val reachedTopTier = (wantsDolby && bestFormat?.isDolbyAtmos == true) ||
                        (!wantsDolby &&
                            qualityTierOf(bestFormat) == AudioQualityTier.HI_RES_LOSSLESS &&
                            bestFormat?.let { losslessCodecPreferenceRank(it) >= 3 } == true)
                    if (reachedTopTier) {
                        jobs.forEach { it.cancel() }
                        return@coroutineScope bestStream
                    }
                }
            }
        } finally {
            results.close()
        }
        bestStream
    }

    internal suspend fun matchAndStream(
        source: MusicSource,
        target: TrackMatcher.Target,
        request: StreamRequest,
        rejectManifests: Boolean = false,
        maxCandidates: Int = 3,
        minBaseline: StreamFormat? = null,
        siblingGraceAfterLosslessMs: Long = LOSSLESS_SIBLING_GRACE_MS,
        siblingGraceAfterAnyMatchMs: Long = PARTIAL_BEST_SIBLING_GRACE_MS,
    ): SourceStream? {
        val queries = TrackMatcher.queries(target)
        val attemptedTrackIds = HashSet<String>()
        val wantsDolby = request.wantsDolbyAtmos
        val wantsLossless = request is StreamRequest.Lossless
        for (q in queries) {
            try {
                val results = source.search(q, limit = 10, request = request)
                val rankedMatches = TrackMatcher.ranked(results, target).take(maxCandidates)
                val toProbe = rankedMatches.filter { attemptedTrackIds.add(it.trackId) }
                if (toProbe.isEmpty()) continue
                val bestStream = resolveCandidateBatch(
                    source = source,
                    candidates = toProbe,
                    target = target,
                    request = request,
                    rejectManifests = rejectManifests,
                    minBaseline = minBaseline,
                    wantsDolby = wantsDolby,
                    wantsLossless = wantsLossless,
                    siblingGraceAfterLosslessMs = siblingGraceAfterLosslessMs,
                    siblingGraceAfterAnyMatchMs = siblingGraceAfterAnyMatchMs,
                )
                if (bestStream != null) {
                    return bestStream
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                ObsidianLog.w(TAG, "${source.displayName} query failed for '$q': ${e.message}")
            }
        }
        return null
    }

    private suspend fun validateCandidateStream(
        source: MusicSource,
        candidate: SourceCandidate,
        target: TrackMatcher.Target,
        request: StreamRequest,
        rejectManifests: Boolean,
        minBaseline: StreamFormat?,
    ): SourceStream? {
        if (isCandidateRejected(sourceConfigId = source.configId, candidateTrackId = candidate.trackId)) {
            ObsidianLog.w(TAG, "${source.displayName} candidate ${candidate.trackId} was previously rejected for '${target.title}'; skipping")
            return null
        }
        val stream = source.stream(candidate.trackId, request) ?: return null
        recordResolvedCandidate(stream.url, source.configId, candidate.trackId)
        if (isCandidateRejected(sourceConfigId = source.configId, candidateTrackId = candidate.trackId, streamUrl = stream.url)) {
            ObsidianLog.w(TAG, "${source.displayName} returned previously rejected URL for '${target.title}'; skipping")
            return null
        }
        if (!DeviceCodecs.canDecodeFormat(stream.format)) {
            ObsidianLog.w(TAG, "${source.displayName} returned undecodable format (${stream.format.summary}) for '${target.title}'; skipping")
            return null
        }
        if (isStreamUrlOrHostCooledDown(stream.url)) {
            ObsidianLog.w(TAG, "${source.displayName} returned cooled-down stream host/url for '${target.title}'; skipping")
            return null
        }
        if (rejectManifests && com.varun.obsidian.core.playback.StreamContainer.isManifest(stream.url)) {
            ObsidianLog.w(TAG, "${source.displayName} returned manifest stream for '${target.title}'; skipping for download")
            return null
        }
        if (minBaseline != null && !isBetterQuality(
                candidate = stream.format,
                current = minBaseline,
                wantsDolby = request.wantsDolbyAtmos,
                wantsLossless = request is StreamRequest.Lossless,
            )
        ) {
            return null
        }
        if (TrackMatcher.isPreviewUrl(stream.url)) {
            ObsidianLog.w(TAG, "${source.displayName} returned a preview URL for '${target.title}'; skipping")
            return null
        }
        val streamDuration = stream.durationSec ?: candidate.durationSec
        if (streamDuration != null && streamDuration <= TrackMatcher.MIN_FULL_TRACK_SEC) {
            val targetExpected = target.durationSec
            if (targetExpected == null || targetExpected > TrackMatcher.MIN_FULL_TRACK_SEC) {
                ObsidianLog.w(TAG, "${source.displayName} stream too short (${streamDuration}s) for '${target.title}'; skipping")
                return null
            }
        }
        return stream
    }

    private suspend fun resolveCandidateBatch(
        source: MusicSource,
        candidates: List<SourceCandidate>,
        target: TrackMatcher.Target,
        request: StreamRequest,
        rejectManifests: Boolean,
        minBaseline: StreamFormat?,
        wantsDolby: Boolean,
        wantsLossless: Boolean,
        siblingGraceAfterLosslessMs: Long = LOSSLESS_SIBLING_GRACE_MS,
        siblingGraceAfterAnyMatchMs: Long = PARTIAL_BEST_SIBLING_GRACE_MS,
    ): SourceStream? = coroutineScope {
        val results = Channel<Pair<Int, SourceStream?>>(candidates.size)
        val jobs = candidates.mapIndexed { idx, candidate ->
            async {
                val stream = try {
                    validateCandidateStream(source, candidate, target, request, rejectManifests, minBaseline)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    null
                }
                results.trySend(idx to stream)
            }
        }
        var bestIdx = Int.MAX_VALUE
        var bestStream: SourceStream? = null
        var bestMatchGraceDeadlineMs: Long? = null
        try {
            repeat(candidates.size) {
                val item = if (bestMatchGraceDeadlineMs == null) {
                    results.receive()
                } else {
                    val remainingMs = bestMatchGraceDeadlineMs!! - (System.nanoTime() / 1_000_000L)
                    if (remainingMs <= 0L) {
                        jobs.forEach { it.cancel() }
                        return@coroutineScope bestStream
                    }
                    withTimeoutOrNull(remainingMs) { results.receive() } ?: run {
                        jobs.forEach { it.cancel() }
                        return@coroutineScope bestStream
                    }
                }
                val (idx, stream) = item
                if (stream == null) return@repeat
                val currentBest = bestStream
                val isStrictlyBetter = currentBest == null || isBetterQuality(
                    candidate = stream.format,
                    current = currentBest.format,
                    wantsDolby = wantsDolby,
                    wantsLossless = wantsLossless,
                )
                val isSameTierEqual = currentBest != null &&
                    !isStrictlyBetter &&
                    !isBetterQuality(
                        candidate = currentBest.format,
                        current = stream.format,
                        wantsDolby = wantsDolby,
                        wantsLossless = wantsLossless,
                    )
                val isSameTierCodecPreferred = isSameTierEqual &&
                    isPreferredSameTierCandidate(stream.format, currentBest!!.format)
                val isSameTierHigherRank = isSameTierEqual &&
                    !isPreferredSameTierCandidate(currentBest!!.format, stream.format) &&
                    idx < bestIdx
                if (isStrictlyBetter || isSameTierCodecPreferred || isSameTierHigherRank) {
                    bestIdx = idx
                    bestStream = stream
                }
                val topFormat = bestStream?.format ?: return@repeat
                val reachedTopTier = (!wantsLossless && !wantsDolby) ||
                    (wantsDolby && topFormat.isDolbyAtmos) ||
                    (!wantsDolby &&
                        qualityTierOf(topFormat) == AudioQualityTier.HI_RES_LOSSLESS &&
                        losslessCodecPreferenceRank(topFormat) >= 3)
                if (reachedTopTier) {
                    jobs.forEach { it.cancel() }
                    return@coroutineScope bestStream
                }
                val graceWindowMs = if (!wantsDolby && qualityTierOf(topFormat) == AudioQualityTier.LOSSLESS) {
                    siblingGraceAfterLosslessMs
                } else {
                    siblingGraceAfterAnyMatchMs
                }.coerceAtLeast(0L)
                val candidateDeadlineMs = (System.nanoTime() / 1_000_000L) + graceWindowMs
                bestMatchGraceDeadlineMs = bestMatchGraceDeadlineMs?.let { minOf(it, candidateDeadlineMs) } ?: candidateDeadlineMs
            }
        } finally {
            results.close()
        }
        bestStream
    }

    fun worthSwapping(candidate: StreamFormat, playing: StreamFormat?): Boolean =
        isBetterQuality(candidate, playing)

    fun sameRecordingAs(candidateSec: Int?, expectedSec: Int?): Boolean {
        if (candidateSec == null || expectedSec == null) return true
        return kotlin.math.abs(candidateSec - expectedSec) <= 4
    }
}
