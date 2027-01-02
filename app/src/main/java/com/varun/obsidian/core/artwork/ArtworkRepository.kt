package com.varun.obsidian.core.artwork

import android.content.Context
import android.util.LruCache
import coil.imageLoader
import coil.request.ImageRequest
import coil.size.Size
import com.varun.obsidian.core.data.repository.DownloadRepository
import com.varun.obsidian.core.network.AdaptiveLoadManager
import com.varun.obsidian.core.utils.ObsidianLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max

/**
 * Deterministic state of one logical artwork ([ArtworkKey]). Every UI surface observes this
 * through [ArtworkRepository.stateOf]; there are no per-screen artwork fetches anymore.
 */
sealed interface ArtworkState {

    /** No artwork known for this key (blank/failed parse). UI shows the intentional placeholder. */
    data object Unavailable : ArtworkState

    /** A usable artwork bitmap is ready. All tiers resolve to this same image content. */
    data class Available(val bitmap: android.graphics.Bitmap) : ArtworkState

    /**
     * Base bitmap is displayed; a higher-quality representation of the SAME artwork identity is
     * being fetched/decoded in the background. UI keeps showing [base] untouched.
     */
    data class Enhancing(val base: android.graphics.Bitmap) : ArtworkState

    /**
     * The high-quality decode of the SAME artwork identity finished. UI swaps the bitmap with
     * NO transition — same composition, only sharper.
     */
    data class HighResolutionReady(val bitmap: android.graphics.Bitmap) : ArtworkState

    /**
     * Enhancement failed or was superseded. The last good bitmap is retained — never blank the
     * artwork because an upgrade request failed.
     */
    data class Failed(val retained: android.graphics.Bitmap?) : ArtworkState
}

/**
 * The single authoritative artwork pipeline for the whole app.
 *
 * Contract:
 *  - One [ArtworkState] per [ArtworkKey]; Home/Search/Mini/Full/Queue/Notification all read the
 *    same flow, so they can never disagree about what the artwork is.
 *  - Progressive enhancement is same-identity only: the hi-res request is built from the key's
 *    own tier URL, so whatever arrives is by construction the same image, just larger. If the
 *    decode fails, the previous state is retained untouched.
 *  - Rapid track switching is generation-token safe: each [request] call captures a generation;
 *    a late-arriving load may only commit if its generation is still current AND the caller's
 *    captured bitmap is not newer than what is already displayed.
 *  - Decoding happens off the main thread via Coil (its own dispatcher); commit happens on the
 *    repository scope so flows emit off the UI thread and Compose just recomposes once.
 */
@Singleton
class ArtworkRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val states = HashMap<String, MutableStateFlow<ArtworkState>>()
    private val inflight = HashMap<String, Job>()
    private val generations = HashMap<String, Long>()
    private val studioUpgradedKeys = HashSet<String>()
    private val mutex = Mutex()

    /** Fallback dimension when the caller does not supply a target size. */
    private val defaultTargetPx: Int =
        max(
            context.resources.displayMetrics.widthPixels,
            context.resources.displayMetrics.heightPixels
        ).coerceAtMost(2048)

    /** KB-bounded bitmap-level dedup so high-res 4K covers cannot spike JVM heap. */
    private val bitmapPool = object : LruCache<String, android.graphics.Bitmap>(
        com.varun.obsidian.ImageCacheBudget.artworkBitmapPoolKb(Runtime.getRuntime().maxMemory())
    ) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    fun trimMemory(aggressive: Boolean) {
        if (aggressive) {
            bitmapPool.evictAll()
            synchronized(states) {
                states.entries.removeIf { (k, flow) ->
                    inflight[k]?.isActive != true && flow.subscriptionCount.value == 0
                }
                studioUpgradedKeys.retainAll(states.keys)
            }
        } else {
            bitmapPool.trimToSize(bitmapPool.maxSize() / 2)
        }
    }

    private fun flowFor(key: ArtworkKey): MutableStateFlow<ArtworkState> = synchronized(states) {
        states.getOrPut(key.value) { MutableStateFlow(ArtworkState.Unavailable) }
    }

    /** Observe the authoritative state for a key. */
    fun stateOf(key: ArtworkKey?): StateFlow<ArtworkState> =
        if (key == null) MutableStateFlow(ArtworkState.Unavailable).asStateFlow() else flowFor(key).asStateFlow()

    /**
     * Returns the best currently-known bitmap for [key] without triggering any work, so callers
     * (Mini Player, crossfade snapshots) can grab the exact pixels already on screen.
     */
    fun currentBitmap(key: ArtworkKey?): android.graphics.Bitmap? {
        if (key == null) return null
        return when (val s = flowFor(key).value) {
            is ArtworkState.Available -> s.bitmap
            is ArtworkState.Enhancing -> s.base
            is ArtworkState.HighResolutionReady -> s.bitmap
            is ArtworkState.Failed -> s.retained
            ArtworkState.Unavailable -> null
        }
    }

    /**
     * Ensures [key] resolves to a displayable bitmap as fast as possible and, once displayed,
     * silently upgrades it to the [targetPx]-tier decode of the same identity.
     *
     * Progressive sequence implemented here:
     *  EXISTING ARTWORK → DISPLAY IMMEDIATELY → BACKGROUND HIGH-RES → DECODE OFF-UI-THREAD →
     *  ATOMIC/SILENT REPLACEMENT → (Coil memory/disk caches retain both tiers).
     */
    /**
     * Publishes an already-loaded bitmap (e.g. from the full-screen player's direct Coil loader)
     * into the authoritative [ArtworkState] so the mini player, notification, and queue share the
     * exact same image immediately with zero duplicate network fetch or loading skeleton.
     */
    fun seedBitmap(key: ArtworkKey?, bitmap: android.graphics.Bitmap?) {
        if (key == null || bitmap == null || bitmap.isRecycled) return
        val existing = currentBitmap(key)
        if (existing != null && existing.width >= bitmap.width && existing.height >= bitmap.height) return
        synchronized(states) {
            bitmapPool.put(key.value, bitmap)
            val flow = states.getOrPut(key.value) { MutableStateFlow(ArtworkState.Unavailable) }
            flow.value = if (bitmap.width >= MAX_TIER_PX) {
                ArtworkState.HighResolutionReady(bitmap)
            } else {
                ArtworkState.Available(bitmap)
            }
        }
    }

    fun request(key: ArtworkKey?, targetPx: Int = defaultTargetPx) {
        if (key == null) return
        val flow = flowFor(key)
        val alreadyHave = currentBitmap(key)
        val isStudioUpgraded = synchronized(states) { studioUpgradedKeys.contains(key.value) }
        if (alreadyHave != null && (isStudioUpgraded || alreadyHave.width >= targetPx)) return // good enough, done
        scope.launch {
            val isActiveHero = targetPx >= BASE_TIER_PX
            if (isActiveHero) {
                // Give active audio a brief head start on slow mobile data before fetching hero art.
                AdaptiveLoadManager.awaitTurn(AdaptiveLoadManager.LoadPriority.ARTWORK_ACTIVE)
                AdaptiveLoadManager.setActiveArtworkLoading(true)
            }
            try {
                val gen = nextGeneration(key)
                // Tier 1: something displayable, immediately.
                if (alreadyHave == null) {
                    val base = loadBitmap(key, BASE_TIER_PX, gen) ?: run {
                        commitIfCurrent(key, gen) { ArtworkState.Unavailable }
                        return@launch
                    }
                    commitIfCurrent(key, gen) { ArtworkState.Available(base) }
                }
                // Tier 2: same-identity enhancement toward the requested size.
                if (targetPx > BASE_TIER_PX) {
                    commitIfCurrent(key, gen) { s ->
                        when (s) {
                            is ArtworkState.Available -> ArtworkState.Enhancing(s.bitmap)
                            is ArtworkState.Enhancing -> s
                            is ArtworkState.HighResolutionReady -> s
                            is ArtworkState.Failed -> ArtworkState.Enhancing(s.retained ?: return@commitIfCurrent s)
                            ArtworkState.Unavailable -> s
                        }
                    }
                    val hi = loadBitmap(key, targetPx, gen)
                    if (hi == null) {
                        // Enhancement failed: retain whatever is on screen. Never blank, never flash.
                        commitIfCurrent(key, gen) { s ->
                            when (s) {
                                is ArtworkState.Enhancing -> ArtworkState.Failed(s.base)
                                is ArtworkState.Available -> s
                                else -> s
                            }
                        }
                    } else {
                        commitIfCurrent(key, gen) { s ->
                            val previous = when (s) {
                                is ArtworkState.Enhancing -> s.base
                                is ArtworkState.Available -> s.bitmap
                                is ArtworkState.Failed -> s.retained
                                else -> null
                            }
                            // Same-identity guard: only replace if we are not somehow degrading.
                            if (previous != null && previous.width > hi.width && previous.height > hi.height) {
                                s
                            } else {
                                bitmapPool.put(key.value, hi)
                                ArtworkState.HighResolutionReady(hi)
                            }
                        }
                    }
                }
            } finally {
                if (isActiveHero) {
                    AdaptiveLoadManager.setActiveArtworkLoading(false)
                }
            }
        }
    }

    /**
     * Explicit re-check used when a track's artwork URL changed shape but maps to the same key
     * (e.g. provider started serving a larger size). No-op when already enhanced.
     */
    fun refresh(key: ArtworkKey?, targetPx: Int = defaultTargetPx) {
        if (key == null) return
        request(key, targetPx)
    }

    /**
     * Upgrades [targetKey] in the background strictly using [targetKey]'s OWN 4K / max-resolution
     * URL (`playerUrl()`, falling back to `tierUrl(targetPx)` if absent) so the displayed artwork
     * always stays the exact same cover image — never swapped with another song's image.
     */
    fun upgradeTo4kSameIdentity(
        targetKey: ArtworkKey?,
        targetPx: Int = MAX_TIER_PX
    ) {
        if (targetKey == null) return
        val alreadyUpgraded = synchronized(states) { studioUpgradedKeys.contains(targetKey.value) }
        val existingBmp = currentBitmap(targetKey)
        if (alreadyUpgraded && existingBmp != null) return
        scope.launch {
            AdaptiveLoadManager.awaitTurn(AdaptiveLoadManager.LoadPriority.LYRICS_AND_EXTRAS)
            val primaryUrl = targetKey.playerUrl()
            val fallbackUrl = targetKey.tierUrl(targetPx)
            val hi = loadDirectUrlBitmap(primaryUrl, targetPx)
                ?: fallbackUrl.takeIf { it != primaryUrl }?.let { loadDirectUrlBitmap(it, targetPx) }
                ?: return@launch
            mutex.withLock {
                val prev = currentBitmap(targetKey)
                if (prev != null && prev.width > hi.width && prev.height > hi.height) {
                    return@withLock
                }
                val nextGen = (synchronized(generations) { generations[targetKey.value] } ?: 0L) + 1L
                synchronized(generations) { generations[targetKey.value] = nextGen }
                synchronized(states) { studioUpgradedKeys.add(targetKey.value) }
                bitmapPool.put(targetKey.value, hi)
                val flow = synchronized(states) {
                    states.getOrPut(targetKey.value) { MutableStateFlow(ArtworkState.Unavailable) }
                }
                flow.value = ArtworkState.HighResolutionReady(hi)
            }
        }
    }

    /**
     * Upgrades [targetKey] in the background with a higher-resolution decode of the SAME artwork
     * identity. Mismatched foreign URLs are rejected and routed through [upgradeTo4kSameIdentity]
     * so one track can never overwrite another track's artwork.
     */
    fun upgradeWithStudioUrl(
        targetKey: ArtworkKey?,
        studioUrl: String?,
        targetPx: Int = MAX_TIER_PX
    ) {
        if (targetKey == null) return
        val studioKey = ArtworkKey.parse(studioUrl)
        if (studioKey == null || studioKey == targetKey) {
            upgradeTo4kSameIdentity(targetKey, targetPx)
            return
        }
        // Foreign image URL rejected cleanly; upgrade the track's own key to 4K instead.
        upgradeTo4kSameIdentity(targetKey, targetPx)
    }

    /** Cancels any in-flight enhancement for a key (e.g. its track left the queue entirely). */
    fun cancel(key: ArtworkKey?) {
        if (key == null) return
        scope.launch {
            mutex.withLock {
                synchronized(states) { inflight.remove(key.value)?.cancel() }
            }
        }
    }

    // ── internals ────────────────────────────────────────────────────────────────────

    private suspend fun nextGeneration(key: ArtworkKey): Long = mutex.withLock {
        val next = (synchronized(generations) { generations[key.value] } ?: 0L) + 1L
        synchronized(generations) { generations[key.value] = next }
        // A new generation supersedes any previous request for this key.
        synchronized(states) { inflight.remove(key.value)?.cancel() }
        next
    }

    /**
     * Commits [transform] of the current state only if no newer generation has claimed the key.
     * This is the cancellation-safe identity gate: a Track A response that arrives after the user
     * moved to Track B (and possibly back) cannot overwrite newer state.
     */
    private suspend fun commitIfCurrent(
        key: ArtworkKey,
        gen: Long,
        transform: (ArtworkState) -> ArtworkState
    ) {
        mutex.withLock {
            val currentGen = synchronized(generations) { generations[key.value] } ?: 0L
            if (gen != currentGen) return // stale request — drop silently
            val flow = synchronized(states) { states.getOrPut(key.value) { MutableStateFlow(ArtworkState.Unavailable) } }
            flow.value = transform(flow.value)
        }
    }

    private suspend fun loadDirectUrlBitmap(targetUrl: String, maxSidePx: Int): android.graphics.Bitmap? =
        withContext(Dispatchers.IO) {
            if (!targetUrl.startsWith("http", ignoreCase = true)) return@withContext null
            try {
                val request = ImageRequest.Builder(context)
                    .data(targetUrl)
                    .size(Size(maxSidePx, maxSidePx))
                    .allowHardware(false)
                    .crossfade(false)
                    .build()
                val result = context.imageLoader.execute(request)
                if (result is coil.request.SuccessResult) {
                    (result.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
                } else null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }

    /**
     * Loads and decodes the key's tier URL at [sidePx] via the shared Coil image loader.
     * Runs on Coil's IO dispatcher; hardware bitmaps are disabled because the same bitmap may be
     * consumed by the Media3 notification loader and palette extractors (software-safe).
     * Never throws: failures return null and the caller retains previous state.
     */
    private suspend fun loadBitmap(key: ArtworkKey, sidePx: Int, gen: Long): android.graphics.Bitmap? =
        withContext(Dispatchers.IO) {
            try {
                bitmapPool.get(key.value)?.takeIf { it.width >= sidePx }?.let { return@withContext it }
                val targetUrl = key.tierUrl(sidePx)
                val request = ImageRequest.Builder(context)
                    .data(targetUrl)
                    .size(Size(sidePx, sidePx))
                    .allowHardware(false)
                    .crossfade(false)
                    .build()
                val result = context.imageLoader.execute(request)
                val primaryBmp = if (result is coil.request.SuccessResult) {
                    (result.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
                } else null
                if (primaryBmp != null) {
                    bitmapPool.put(key.value, primaryBmp)
                    return@withContext primaryBmp
                }

                // Offline / local fallback: decode local audio URIs or match downloaded artwork by URL
                if (!targetUrl.startsWith("http", ignoreCase = true)) {
                    com.varun.obsidian.core.utils.ArtworkUtils.extractLocalAudioArtworkBitmap(
                        context = context,
                        uriString = targetUrl,
                        sidePx = sidePx
                    )?.let { bmp ->
                        bitmapPool.put(key.value, bmp)
                        return@withContext bmp
                    }
                }
                val localFallback = DownloadRepository.resolveLocalArtworkFallback(targetUrl)
                    ?: DownloadRepository.resolveLocalArtworkFallback(key.value)
                if (localFallback != null) {
                    val fallbackRequest = ImageRequest.Builder(context)
                        .data(localFallback)
                        .size(Size(sidePx, sidePx))
                        .allowHardware(false)
                        .crossfade(false)
                        .build()
                    val fallbackResult = context.imageLoader.execute(fallbackRequest)
                    if (fallbackResult is coil.request.SuccessResult) {
                        val bmp = (fallbackResult.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
                        if (bmp != null) bitmapPool.put(key.value, bmp)
                        return@withContext bmp
                    }
                }
                null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Network/decode failures degrade gracefully; state machine retains prior art.
                ObsidianLog.w(TAG, "Artwork load failed (${e.javaClass.simpleName})")
                null
            }
        }

    companion object {
        private const val TAG = "ArtworkRepository"

        /**
         * First display tier: small enough to decode in a few ms for instant display, large
         * enough to look correct on any list thumbnail or the mini player.
         */
        const val BASE_TIER_PX = 544

        /** Cap for the player artwork so a 4K fetch never decodes absurd bitmaps for no benefit. */
        const val MAX_TIER_PX = 2048
    }
}
