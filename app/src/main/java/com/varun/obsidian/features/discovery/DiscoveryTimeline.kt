package com.varun.obsidian.features.discovery

import com.varun.obsidian.core.playback.AutomixPlanner

internal val DISCOVERY_CLIP_DURATIONS_SEC = listOf(5, 10, 15, 30)
internal const val DEFAULT_DISCOVERY_CLIP_SECONDS = 30

internal fun normalizeDiscoveryClipSeconds(seconds: Int): Int =
    if (seconds in DISCOVERY_CLIP_DURATIONS_SEC) seconds else DEFAULT_DISCOVERY_CLIP_SECONDS

internal fun discoveryClipDurationMs(seconds: Int): Long =
    normalizeDiscoveryClipSeconds(seconds) * 1_000L

internal const val DISCOVER_FADE_IN_MS = 380L

internal fun discoveryFadeDurationMs(clipDurationMs: Long): Long = when {
    clipDurationMs <= 0L -> 0L
    clipDurationMs <= 5_000L -> 1_200L
    clipDurationMs <= 10_000L -> 2_000L
    clipDurationMs <= 15_000L -> 2_500L
    else -> AutomixPlanner.MIN_FADE_MS
}

internal fun discoveryFadeStartMs(clipDurationMs: Long): Long =
    (clipDurationMs - discoveryFadeDurationMs(clipDurationMs)).coerceAtLeast(0L)

/**
 * Full automix/crossfade gain envelope for both live Discover/Story looping and exported Instagram audio:
 * gentle equal-power blend-in at clip start + full level + smooth DJ equal-power finish at clip end.
 */
internal fun discoveryFadeEnvelopeGain(
    positionMs: Long,
    clipDurationMs: Long,
    fadeInMs: Long = DISCOVER_FADE_IN_MS,
): Float {
    if (clipDurationMs <= 0L) return 0f
    val clamped = positionMs.coerceIn(0L, clipDurationMs)
    val effFadeIn = minOf(fadeInMs.coerceAtLeast(0L), clipDurationMs / 6L)
    val fadeInGain = if (effFadeIn <= 0L || clamped >= effFadeIn) {
        1f
    } else {
        AutomixPlanner.mixRise(clamped.toFloat() / effFadeIn.toFloat())
    }
    val fadeOutGain = discoveryGain(clamped, clipDurationMs)
    return (fadeInGain * fadeOutGain).coerceIn(0f, 1f)
}

internal fun discoveryStrongListenMs(clipDurationMs: Long): Long =
    (clipDurationMs * 4L / 5L).coerceAtLeast(1L)

internal fun clampTimelineStartMs(
    startMs: Long,
    totalDurationMs: Long,
    clipDurationMs: Long,
): Long {
    if (totalDurationMs <= 0L || clipDurationMs <= 0L) return 0L
    val maxStart = (totalDurationMs - clipDurationMs).coerceAtLeast(0L)
    return startMs.coerceIn(0L, maxStart)
}

internal fun clampTimelineRange(
    startMs: Long,
    totalDurationMs: Long,
    clipDurationMs: Long,
): LongRange? {
    if (totalDurationMs <= 0L || clipDurationMs <= 0L) return null
    val effectiveClip = minOf(clipDurationMs, totalDurationMs)
    val start = clampTimelineStartMs(startMs, totalDurationMs, effectiveClip)
    return start..(start + effectiveClip)
}

internal fun formatDiscoveryClock(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1_000L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "$minutes:${seconds.toString().padStart(2, '0')}"
}

internal fun bestPartLabel(source: BestPartStart.Source): String = when (source) {
    BestPartStart.Source.HEATMAP -> "Best part · Most replayed"
    BestPartStart.Source.LYRICS -> "Best part · Chorus"
    BestPartStart.Source.FALLBACK -> "Best part · Highlight"
}

/** Replay intensity when available, a regular time ruler otherwise. */
internal fun discoveryTimelineBars(bars: Int, heatmap: Heatmap?): List<Float> {
    if (bars <= 0) return emptyList()
    val points = heatmap?.intensity.orEmpty()
    return List(bars) { index ->
        if (points.isEmpty()) {
            if (index % 5 == 0) 0.65f else 0.32f
        } else {
            val start = index * points.size / bars
            val end = ((index + 1) * points.size / bars).coerceAtLeast(start + 1)
            val peak = points.subList(start, end).maxOrNull() ?: 0f
            0.22f + 0.78f * peak.coerceIn(0f, 1f)
        }
    }
}

internal fun encodeCustomTimelineStarts(starts: Map<String, Long>, limit: Int = 80): String =
    starts.entries
        .filter { it.key.isNotBlank() && it.value >= 0L }
        .toList()
        .takeLast(limit)
        .joinToString("\n") { (id, startMs) ->
            "${id.replace("\n", "").replace("\t", "")}\t$startMs"
        }

internal fun decodeCustomTimelineStarts(raw: String?): Map<String, Long> {
    if (raw.isNullOrBlank()) return emptyMap()
    val out = linkedMapOf<String, Long>()
    raw.lineSequence().forEach { line ->
        val sep = line.indexOf('\t')
        if (sep <= 0) return@forEach
        val id = line.substring(0, sep)
        val startMs = line.substring(sep + 1).toLongOrNull() ?: return@forEach
        if (id.isNotBlank() && startMs >= 0L) out[id] = startMs
    }
    return out
}

internal fun discoverySearchStaggerDelayMs(index: Int): Long =
    index.coerceIn(0, 6) * 42L

internal fun discoveryResultFilterSongs(
    results: List<com.varun.obsidian.core.music.SearchResult>,
    limit: Int = 15,
): List<com.varun.obsidian.core.music.SearchResult> = results.asSequence()
    .filter { it.type.equals("song", ignoreCase = true) && it.videoId.isNotBlank() && it.title.isNotBlank() }
    .distinctBy { it.videoId }
    .take(limit.coerceAtLeast(0))
    .toList()
