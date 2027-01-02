package com.varun.obsidian.core.sources

import android.net.Uri
import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages second-look quality upgrades for tracks playing at lower bitrates.
 *
 * Ensures tracks upgrade seamlessly without audio dropouts, and once upgraded
 * to Lossless or Hi-Res Lossless, locks permanently without oscillation or downgrade.
 */
object QualityUpgrade {

    private const val TAG = "QualityUpgrade"

    /** The marker that distinguishes an upgraded item from the one it replaced. */
    const val MARKER = "q"
    private const val UPGRADED = "hifi"
    private const val ORIGINAL = "original"
    private const val DIRECT_YOUTUBE_PARAMETER = "direct_youtube"

    private data class Pending(
        val target: TrackMatcher.Target,
        val inFlight: Deferred<SourceStream?>? = null,
        val playing: StreamFormat? = null,
        val servedBy: String? = null,
    )

    private const val MAX_UPGRADE_CACHE = 64
    private const val MAX_TRACKED_ID_CACHE = 128

    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private val runningJobs = ConcurrentHashMap<String, kotlinx.coroutines.Job>()
    private val prewarmJobs = ConcurrentHashMap<String, Deferred<SourceStream?>>()
    private val pending = ConcurrentHashMap<String, Pending>()
    private val followUps = ConcurrentHashMap<String, Pending>()
    private val forced = com.varun.obsidian.core.playback.boundedLruMap<String, SourceStream>(MAX_UPGRADE_CACHE)
    private val forcedCachedAtMs = com.varun.obsidian.core.playback.boundedLruMap<String, Long>(MAX_UPGRADE_CACHE)
    private val shelved = com.varun.obsidian.core.playback.boundedLruMap<String, SourceStream>(MAX_UPGRADE_CACHE)
    private val shelvedCachedAtMs = com.varun.obsidian.core.playback.boundedLruMap<String, Long>(MAX_UPGRADE_CACHE)
    private val auditioning = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val refused = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val asked = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val handAsked = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val nextApplyToken = java.util.concurrent.atomic.AtomicLong(1L)
    private val applyingTokens = ConcurrentHashMap<String, Long>()

    private data class ScannedVerdict(
        val fingerprint: String,
        val scannedAtMs: Long,
        val ttlMs: Long = SCAN_CACHE_TTL_MS,
    )

    private const val SCAN_CACHE_TTL_MS = 10 * 60 * 1000L
    private const val FAILED_SCAN_RETRY_TTL_MS = 30 * 1000L
    internal const val LOAD_HANDOFF_DEDUP_MS = 5_000L
    private val scannedVerdicts = com.varun.obsidian.core.playback.boundedLruMap<String, ScannedVerdict>(MAX_TRACKED_ID_CACHE)

    private fun currentSourceFingerprint(): String {
        val sourcesSig = SourceRegistry.activeForPlayback().map { it.configId }.sorted().joinToString(",")
        val monoSig = SourceResolver.preferencesManager?.let {
            "${it.monochromeFocusQuality.name}:${it.hasValidMonochromeSession()}"
        }.orEmpty()
        return "$sourcesSig|${SourceResolver.requestForNow()}|$monoSig"
    }

    internal fun isScanningOrApplying(mediaId: String?): Boolean {
        if (mediaId.isNullOrBlank()) return false
        return pending.containsKey(mediaId) ||
            runningJobs[mediaId]?.isActive == true ||
            applyingTokens.containsKey(mediaId)
    }

    private fun syncRacingState(mediaId: String) {
        if (mediaId.isBlank()) return
        if (isScanningOrApplying(mediaId)) {
            NerdStats.onLosslessRaceStart(mediaId)
        } else {
            NerdStats.onLosslessRaceEnd(mediaId)
        }
    }

    fun beginApplying(mediaId: String): Long {
        if (mediaId.isBlank()) return 0L
        val token = nextApplyToken.incrementAndGet()
        applyingTokens[mediaId] = token
        NerdStats.onLosslessRaceStart(mediaId)
        return token
    }

    fun endApplying(mediaId: String, token: Long? = null) {
        if (mediaId.isBlank()) return
        if (token == null || token <= 0L) {
            applyingTokens.remove(mediaId)
        } else {
            applyingTokens.remove(mediaId, token)
        }
        syncRacingState(mediaId)
    }

    fun onUpgradeSettingsChanged() {
        scannedVerdicts.clear()
        asked.clear()
    }

    internal fun recordCompletedScan(
        mediaId: String,
        nowMs: Long = System.currentTimeMillis(),
        fingerprint: String = currentSourceFingerprint(),
        ttlMs: Long = SCAN_CACHE_TTL_MS,
    ) {
        scannedVerdicts[mediaId] = ScannedVerdict(fingerprint = fingerprint, scannedAtMs = nowMs, ttlMs = ttlMs)
    }

    internal fun hasRecentScanVerdict(
        mediaId: String,
        nowMs: Long = System.currentTimeMillis(),
        fingerprint: String = currentSourceFingerprint(),
    ): Boolean {
        if (mediaId in handAsked) return false
        val verdict = scannedVerdicts[mediaId] ?: return false
        if (verdict.fingerprint != fingerprint) return false
        return (nowMs - verdict.scannedAtMs) < verdict.ttlMs
    }

    var onStreamUpgraded: ((mediaId: String, stream: SourceStream) -> Unit)? = null

    internal fun needsLosslessFollowUp(format: StreamFormat): Boolean {
        val wantsDolby = SourceResolver.preferencesManager?.dolbyAtmos == true
        if (wantsDolby && !format.isDolbyAtmos) return SourceResolver.canUpgradeBeyond(format)
        val request = SourceResolver.requestForNow()
        return request is StreamRequest.Lossless &&
            format.isLossless != true &&
            !format.isDolbyAtmos &&
            SourceResolver.canUpgradeBeyond(format)
    }

    fun beginAudition(mediaId: String) {
        auditioning += mediaId
    }

    fun endAudition(mediaId: String) {
        auditioning -= mediaId
    }

    fun isAuditioning(videoId: String?): Boolean = videoId != null && videoId in auditioning

    private fun takeIfFresh(
        map: MutableMap<String, SourceStream>,
        timestamps: MutableMap<String, Long>,
        mediaId: String,
    ): SourceStream? {
        val stream = map[mediaId] ?: return null
        val cachedAt = timestamps[mediaId] ?: 0L
        if (AudioStreamRepository.SelectionHelper.isStreamUrlStale(
                url = stream.url,
                cachedAtMs = cachedAt,
                maxAgeMs = AudioStreamRepository.SelectionHelper.ALTERNATIVE_URL_MAX_AGE_MS,
            ) || SourceResolver.isStreamUrlOrHostCooledDown(stream.url)
        ) {
            map.remove(mediaId)
            timestamps.remove(mediaId)
            return null
        }
        return stream
    }

    private fun capIdSet(set: MutableSet<String>) {
        if (set.size > MAX_TRACKED_ID_CACHE) {
            set.clear()
        }
    }

    fun trimMemory() {
        scannedVerdicts.clear()
        capIdSet(asked)
        capIdSet(refused)
        capIdSet(handAsked)
    }

    fun shelve(mediaId: String, stream: SourceStream) {
        shelved[mediaId] = stream
        shelvedCachedAtMs[mediaId] = System.currentTimeMillis()
        asked -= mediaId
    }

    fun shelvedFor(mediaId: String): SourceStream? = takeIfFresh(shelved, shelvedCachedAtMs, mediaId)

    fun unshelve(mediaId: String) {
        shelved.remove(mediaId)
        shelvedCachedAtMs.remove(mediaId)
    }

    /** Promotes [stream] to [forced] and clears any pending [shelved] entry once opened directly. */
    fun markServedDirectly(mediaId: String, stream: SourceStream) {
        if (mediaId.isBlank()) return
        force(mediaId, stream)
        unshelve(mediaId)
    }

    fun settledForLess(
        mediaId: String,
        target: TrackMatcher.Target,
        playing: StreamFormat? = null,
        servedBy: String? = null,
    ): Boolean = settledForLess(mediaId, target, null, playing, servedBy)

    private val auditionCooldownUntilMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun recordAuditionCooldown(mediaId: String, cooldownMs: Long, nowMs: Long = System.currentTimeMillis()) {
        if (mediaId.isBlank() || cooldownMs <= 0L) return
        if (auditionCooldownUntilMs.size >= 128) {
            auditionCooldownUntilMs.entries.removeIf { nowMs >= it.value }
            if (auditionCooldownUntilMs.size >= 128) auditionCooldownUntilMs.clear()
        }
        auditionCooldownUntilMs[mediaId] = nowMs + cooldownMs
    }

    fun clearAuditionCooldown(mediaId: String) {
        auditionCooldownUntilMs.remove(mediaId)
    }

    fun isAuditionCoolingDown(mediaId: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val until = auditionCooldownUntilMs[mediaId] ?: return false
        if (nowMs >= until) {
            auditionCooldownUntilMs.remove(mediaId)
            return false
        }
        return true
    }

    fun settledForLess(
        mediaId: String,
        target: TrackMatcher.Target,
        inFlight: Deferred<SourceStream?>? = null,
        playing: StreamFormat? = null,
        servedBy: String? = null,
    ): Boolean {
        if (target.title.isBlank() ||
            com.varun.obsidian.core.data.repository.AudioStreamRepository.isCollectionBrowseId(mediaId) ||
            com.varun.obsidian.core.data.repository.AudioStreamRepository.isLocalMediaId(mediaId) ||
            mediaId in refused ||
            mediaId in asked ||
            isAuditionCoolingDown(mediaId) ||
            pending.containsKey(mediaId) ||
            runningJobs[mediaId]?.isActive == true ||
            hasRecentScanVerdict(mediaId) ||
            !SourceResolver.canUpgradeBeyond(playing)
        ) {
            inFlight?.cancel()
            return false
        }
        val wantsDolby = SourceResolver.preferencesManager?.dolbyAtmos == true
        if (playing?.isDolbyAtmos == true) {
            inFlight?.cancel()
            return false
        }
        val currentTier = SourceResolver.qualityTierOf(playing)
        if (!wantsDolby && currentTier == SourceResolver.AudioQualityTier.HI_RES_LOSSLESS) {
            inFlight?.cancel()
            return false
        }
        val existingUpgrade = forcedStream(mediaId)
        if (existingUpgrade != null) {
            val existingTier = SourceResolver.qualityTierOf(existingUpgrade.format)
            if (!needsLosslessFollowUp(existingUpgrade.format) ||
                (!wantsDolby && existingTier == SourceResolver.AudioQualityTier.HI_RES_LOSSLESS)
            ) {
                inFlight?.cancel()
                return false
            }
        }
        val activePrewarm = if (inFlight == null) prewarmJobs[mediaId]?.takeIf { it.isActive } else null
        pending[mediaId] = Pending(target, inFlight ?: activePrewarm, playing, servedBy)
        NerdStats.onLosslessRaceStart(mediaId)
        ObsidianLog.d(TAG, "settledForLess: '${target.title}' playing ${playing?.summary ?: "lossy"}; starting upgrade search")

        runningJobs[mediaId] = scope.launch {
            try {
                val upgraded = lookAgain(mediaId, target.durationSec)
                if (upgraded != null && SourceResolver.worthSwapping(upgraded.format, playing)) {
                    force(mediaId, upgraded)
                    shelve(mediaId, upgraded)
                    val sourceName = upgraded.sourceConfigId?.let { SourceRegistry.config(it)?.displayName } ?: "Upgrade"
                    // Do NOT publish to NerdStats before onStreamUpgraded swaps the player:
                    // ObsidianPlaybackService reads NerdStats.current.value to verify the upgrade beats
                    // the currently playing stream, then publishes NerdStats after the swap succeeds.
                    ObsidianLog.i(TAG, "Upgrade found for $mediaId: ${upgraded.format.summary} from $sourceName")
                    onStreamUpgraded?.invoke(mediaId, upgraded)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ObsidianLog.w(TAG, "Background upgrade search failed for $mediaId: ${e.message}")
            } finally {
                pending.remove(mediaId)
                runningJobs.remove(mediaId)
                syncRacingState(mediaId)
            }
        }
        return true
    }

    fun isPending(mediaId: String?): Boolean = mediaId != null && pending.containsKey(mediaId)

    fun isHandAsked(mediaId: String?): Boolean = mediaId != null && mediaId in handAsked

    fun refuseUpgrades(mediaId: String) {
        handAsked -= mediaId
        refused += mediaId
        ObsidianLog.d(TAG, "$mediaId broke on its upgrade; refused for session")
    }

    fun couldStillUpgrade(mediaId: String, uri: Uri?): Boolean {
        if (uri == null) return false
        val vParam = uri.getQueryParameter("v") ?: uri.lastPathSegment
        if (vParam.isNullOrBlank()) return false
        // Already upgraded to hifi: this IS the better copy, lock permanently!
        if (mediaId !in handAsked && uri.getQueryParameter(MARKER) != null) return false
        if (mediaId in asked || mediaId in refused || pending.containsKey(mediaId)) return false
        return SourceResolver.canSubstituteForYouTube()
    }

    fun adoptUnresolved(
        mediaId: String,
        uri: Uri,
        target: TrackMatcher.Target,
        playingMime: String?,
        playing: StreamFormat?,
    ): Boolean {
        if (!couldStillUpgrade(mediaId, uri)) return false
        val wantsDolby = SourceResolver.preferencesManager?.dolbyAtmos == true
        if (playing?.isDolbyAtmos == true) {
            asked += mediaId
            return false
        }
        if (!wantsDolby && NerdStats.isLosslessMime(playingMime)) {
            asked += mediaId
            return false
        }
        if (target.title.isBlank()) {
            asked += mediaId
            return false
        }
        pending[mediaId] = Pending(target, inFlight = null, playing = playing)
        NerdStats.onLosslessRaceStart(mediaId)
        return true
    }

    suspend fun lookAgain(mediaId: String, playingDurationSec: Int?): SourceStream? {
        val waiting = pending[mediaId] ?: return null
        var found: SourceStream? = null
        var answered = false
        val expectedSec = waiting.target.durationSec
        val effectiveDurationSec = playingDurationSec ?: expectedSec

        return try {
            waiting.inFlight?.let { lookup ->
                val late = runCatching { lookup.await() }.getOrNull()
                if (late != null &&
                    SourceResolver.worthSwapping(late.format, waiting.playing) &&
                    SourceResolver.sameRecordingAs(late.durationSec, effectiveDurationSec)
                ) {
                    found = late
                    // If late in-flight stream won but is lossy while lossless was requested,
                    // check if a lossless upgrade is available BEFORE swapping so we swap in one clean step!
                    if (needsLosslessFollowUp(late.format)) {
                        val losslessCandidate = SourceResolver.upgradeFor(
                            waiting.target.copy(durationSec = effectiveDurationSec),
                            playing = late.format,
                            servedBy = late.sourceConfigId
                        )
                        if (losslessCandidate != null && SourceResolver.worthSwapping(losslessCandidate.format, late.format)) {
                            found = losslessCandidate
                            answered = true
                            return losslessCandidate
                        }
                        followUps[mediaId] = waiting.copy(
                            target = waiting.target.copy(durationSec = effectiveDurationSec),
                            inFlight = null,
                            playing = late.format,
                            servedBy = late.sourceConfigId,
                        )
                    }
                    answered = true
                    return late
                }
            }

            SourceResolver.upgradeFor(
                waiting.target.copy(durationSec = effectiveDurationSec),
                playing = waiting.playing,
                servedBy = waiting.servedBy,
            ).also {
                found = it
                if (it != null && needsLosslessFollowUp(it.format)) {
                    followUps[mediaId] = waiting.copy(
                        target = waiting.target.copy(durationSec = effectiveDurationSec),
                        inFlight = null,
                        playing = it.format,
                        servedBy = it.sourceConfigId,
                    )
                }
                answered = true
            }
        } finally {
            if (answered) {
                pending.remove(mediaId)
                if (found == null) {
                    recordCompletedScan(mediaId, ttlMs = FAILED_SCAN_RETRY_TTL_MS)
                }
            }
            if (found == null) syncRacingState(mediaId)
        }
    }

    /**
     * Marks a resolved upgrade as actually applied to active playback so transient/unapplied
     * lookups or non-lossless intermediates never lock [mediaId] out from follow-up scans.
     */
    fun confirmUpgradeApplied(mediaId: String, format: StreamFormat) {
        if (mediaId.isBlank()) return
        unshelve(mediaId)
        if (needsLosslessFollowUp(format)) return
        recordCompletedScan(mediaId)
        val wantsDolby = SourceResolver.preferencesManager?.dolbyAtmos == true
        val reachedTopTier = (wantsDolby && format.isDolbyAtmos) ||
            (!wantsDolby && SourceResolver.qualityTierOf(format) == SourceResolver.AudioQualityTier.HI_RES_LOSSLESS)
        if (reachedTopTier) {
            asked += mediaId
        }
    }

    /**
     * Pre-resolves the next upcoming queue item in the background so gapless/automix/skip-next
     * transitions open directly on Lossless / Hi-Res Lossless without needing a mid-track swap.
     */
    fun prewarmNext(mediaId: String, target: TrackMatcher.Target) {
        if (mediaId.isBlank() || target.title.isBlank()) return
        if (com.varun.obsidian.core.data.repository.AudioStreamRepository.isCollectionBrowseId(mediaId) ||
            com.varun.obsidian.core.data.repository.AudioStreamRepository.isLocalMediaId(mediaId)
        ) return
        if (mediaId in refused || mediaId in asked || hasRecentScanVerdict(mediaId)) return
        if (forcedStream(mediaId) != null || shelvedFor(mediaId) != null || isPending(mediaId)) return
        if (runningJobs[mediaId]?.isActive == true || prewarmJobs[mediaId]?.isActive == true) return

        val request = SourceResolver.requestForNow()
        if (request !is StreamRequest.Lossless && !request.wantsDolbyAtmos) return
        if (!SourceResolver.canSubstituteForYouTube()) return

        val deferred = scope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                val upgraded = SourceResolver.upgradeFor(target, playing = null, servedBy = null)
                handlePrewarmOutcome(mediaId, upgraded)
                upgraded
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ObsidianLog.d(TAG, "Prewarm next skipped for $mediaId: ${e.message}")
                null
            }
        }
        val existing = prewarmJobs.putIfAbsent(mediaId, deferred)
        if (existing != null) {
            deferred.cancel()
            return
        }
        deferred.invokeOnCompletion { prewarmJobs.remove(mediaId, deferred) }
        deferred.start()
    }

    internal fun registerPrewarmJobForTest(mediaId: String, deferred: Deferred<SourceStream?>) {
        prewarmJobs[mediaId] = deferred
        deferred.invokeOnCompletion { prewarmJobs.remove(mediaId, deferred) }
    }

    internal fun handlePrewarmOutcome(mediaId: String, upgraded: SourceStream?) {
        if (upgraded == null) {
            recordCompletedScan(mediaId, ttlMs = FAILED_SCAN_RETRY_TTL_MS)
            return
        }
        recordCompletedScan(mediaId)
        val tier = SourceResolver.qualityTierOf(upgraded.format)
        if (upgraded.format.isDolbyAtmos ||
            tier.rank >= SourceResolver.AudioQualityTier.HIGH.rank
        ) {
            force(mediaId, upgraded)
            shelve(mediaId, upgraded)
            ObsidianLog.i(TAG, "Prewarmed next lossless stream for $mediaId: ${upgraded.format.summary}")
            // If track became active while prewarming without settledForLess attaching, notify listener now.
            if (!pending.containsKey(mediaId) && runningJobs[mediaId]?.isActive != true) {
                onStreamUpgraded?.invoke(mediaId, upgraded)
            }
        }
    }

    fun onPlaybackStarted(mediaId: String, rendition: String?) {
        if (rendition != null) return
        asked -= mediaId
    }

    /**
     * Clears transient retry/scan lockouts when a track starts or repeats on Standard
     * (i.e. when no upgraded stream is currently locked in [forced]) so Next, Previous,
     * Repeat, and explicit clicks reliably re-attempt a quality upgrade.
     */
    fun prepareFreshPlaybackAttempt(
        mediaId: String,
        preserveScanNewerThanMs: Long = 0L,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (mediaId.isBlank()) return
        asked -= mediaId
        refused -= mediaId
        if (preserveScanNewerThanMs > 0L) {
            val existing = scannedVerdicts[mediaId]
            if (existing != null &&
                existing.fingerprint == currentSourceFingerprint() &&
                (nowMs - existing.scannedAtMs) < preserveScanNewerThanMs
            ) {
                return
            }
        }
        scannedVerdicts.remove(mediaId)
    }

    fun askByHand(mediaId: String) {
        handAsked += mediaId
        asked -= mediaId
        refused -= mediaId
        scannedVerdicts.remove(mediaId)
    }

    fun forget(mediaId: String) {
        runningJobs.remove(mediaId)?.cancel()
        prewarmJobs.remove(mediaId)?.cancel()
        pending.remove(mediaId)?.inFlight?.cancel()
        followUps.remove(mediaId)?.inFlight?.cancel()
        forced.remove(mediaId)
        forcedCachedAtMs.remove(mediaId)
        shelved.remove(mediaId)
        shelvedCachedAtMs.remove(mediaId)
        scannedVerdicts.remove(mediaId)
        asked -= mediaId
        refused -= mediaId
        auditioning -= mediaId
        handAsked -= mediaId
        applyingTokens.remove(mediaId)
        NerdStats.onLosslessRaceEnd(mediaId)
    }

    fun forgetLastSession() {
        runningJobs.values.forEach { it.cancel() }
        runningJobs.clear()
        prewarmJobs.values.forEach { it.cancel() }
        prewarmJobs.clear()
        val ids = synchronized(forced) { forced.keys.toList() } +
            synchronized(shelved) { shelved.keys.toList() } +
            pending.keys + followUps.keys + auditioning
        ids.distinct().forEach(::forget)
        scannedVerdicts.clear()
        asked.clear()
        refused.clear()
        applyingTokens.clear()
    }

    fun clear(videoId: String? = null) {
        if (videoId != null) {
            forget(videoId)
        } else {
            forgetLastSession()
        }
    }

    fun force(mediaId: String, stream: SourceStream) {
        forced[mediaId] = stream
        forcedCachedAtMs[mediaId] = System.currentTimeMillis()
    }

    fun clearUnappliedUpgrade(mediaId: String, streamUrl: String) {
        var clearedAny = false
        synchronized(forced) {
            if (forced[mediaId]?.url == streamUrl) {
                forced.remove(mediaId)
                forcedCachedAtMs.remove(mediaId)
                clearedAny = true
            }
        }
        synchronized(shelved) {
            if (shelved[mediaId]?.url == streamUrl) {
                shelved.remove(mediaId)
                shelvedCachedAtMs.remove(mediaId)
                clearedAny = true
            }
        }
        if (clearedAny) {
            asked -= mediaId
            scannedVerdicts.remove(mediaId)
        }
    }

    fun cancelStaleSearches(keepMediaIds: Set<String>) {
        val staleIds = (runningJobs.keys + prewarmJobs.keys + pending.keys).filterTo(HashSet()) { it !in keepMediaIds }
        for (id in staleIds) {
            runningJobs.remove(id)?.cancel()
            prewarmJobs.remove(id)?.cancel()
            pending.remove(id)?.inFlight?.cancel()
            followUps.remove(id)?.inFlight?.cancel()
            applyingTokens.remove(id)
            NerdStats.onLosslessRaceEnd(id)
        }
    }

    fun forcedStream(videoId: String): SourceStream? =
        takeIfFresh(forced, forcedCachedAtMs, videoId)
            ?: takeIfFresh(shelved, shelvedCachedAtMs, videoId)

    fun forcedStream(uri: Uri): SourceStream? {
        if (uri.getQueryParameter(MARKER)?.startsWith(UPGRADED) != true) return null
        val vParam = uri.getQueryParameter("v") ?: uri.lastPathSegment
        return vParam?.let { forcedStream(it) }
    }

    fun upgradedUri(uri: String): String {
        val cleanUri = com.varun.obsidian.core.playback.PlaybackFallback.withoutDirectFlags(uri)
        val fragmentAt = cleanUri.indexOf('#')
        val withoutFragment = if (fragmentAt >= 0) cleanUri.substring(0, fragmentAt) else cleanUri
        val fragment = if (fragmentAt >= 0) cleanUri.substring(fragmentAt) else ""
        val queryAt = withoutFragment.indexOf('?')
        val base = if (queryAt >= 0) withoutFragment.substring(0, queryAt) else withoutFragment
        var previous: String? = null
        val kept = if (queryAt >= 0) {
            withoutFragment.substring(queryAt + 1)
                .split('&')
                .filter { part ->
                    if (part.isBlank()) return@filter false
                    val key = part.substringBefore('=')
                    when (key) {
                        MARKER -> {
                            val value = part.substringAfter('=', missingDelimiterValue = "")
                            if (value.isNotBlank() && value != ORIGINAL) previous = value
                            false
                        }
                        DIRECT_YOUTUBE_PARAMETER -> false
                        else -> true
                    }
                }
        } else {
            emptyList()
        }
        val previousGeneration = previous
            ?.removePrefix("$UPGRADED-")
            ?.toIntOrNull()
            ?: 1
        val tag = if (previous == null) UPGRADED else "$UPGRADED-${previousGeneration + 1}"
        val params = kept + "$MARKER=$tag"
        return "$base?${params.joinToString("&")}$fragment"
    }

    fun cacheTag(uri: Uri): String? = uri.getQueryParameter(MARKER)
}
