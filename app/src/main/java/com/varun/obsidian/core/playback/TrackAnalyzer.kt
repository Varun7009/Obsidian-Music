package com.varun.obsidian.core.playback

import android.content.Context
import com.varun.obsidian.core.audio.AutomixPerformanceMode
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Thread-safe O(1) access-ordered LRU map bounded to [maxEntries].
 * Used across playback caches so long listening sessions cannot grow heap unboundedly.
 */
internal fun <K, V> boundedLruMap(maxEntries: Int): MutableMap<K, V> {
    val limit = maxEntries.coerceAtLeast(1)
    return java.util.Collections.synchronizedMap(
        object : LinkedHashMap<K, V>(limit + 1, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean =
                size > limit
        }
    )
}

/**
 * Produces and caches [TrackAnalysis] for tracks that are about to be mixed.
 */
class TrackAnalyzer(
    private val directoryProvider: () -> File,
    private val performanceModeProvider: () -> AutomixPerformanceMode = { AutomixPerformanceMode.BALANCED },
) {
    private companion object {
        const val MAX_MEMORY_ANALYSES = 48
    }

    private val store by lazy { AnalysisStore(directoryProvider) }
    private val results = boundedLruMap<String, TrackAnalysis>(MAX_MEMORY_ANALYSES)
    private val running = ConcurrentHashMap.newKeySet<String>()

    private var worker: ExecutorService = Executors.newFixedThreadPool(
        performanceModeProvider().inferenceThreads
    )

    fun setPerformanceMode(mode: AutomixPerformanceMode) {
        try {
            worker.shutdown()
        } catch (_: Exception) {}
        worker = Executors.newFixedThreadPool(mode.inferenceThreads)
    }

    fun isAnalysing(trackId: String): Boolean {
        if (trackId.isBlank()) return false
        return running.contains(trackId)
    }

    fun analysisFor(trackId: String, durationMs: Long = 0L): TrackAnalysis {
        if (trackId.isBlank()) return TrackAnalysis()
        val cached = results[trackId] ?: restored(trackId)
        if (cached != null) {
            val durationSec = durationMs / 1000.0
            if (durationSec > 0.0 && cached.duration > 0.0 && kotlin.math.abs(cached.duration - durationSec) > 5.0) {
                val synth = synthesizeAnalysis(trackId, durationMs)
                registerAnalysis(trackId, synth)
                return synth
            }
            return cached
        }
        return if (durationMs > 0L) {
            val synth = synthesizeAnalysis(trackId, durationMs)
            registerAnalysis(trackId, synth)
            synth
        } else {
            TrackAnalysis(trackId = trackId)
        }
    }

    private fun restored(trackId: String): TrackAnalysis? {
        return store.load(trackId)?.also { results[trackId] = it }
    }

    fun isAnalysed(trackId: String): Boolean {
        if (trackId.isBlank()) return false
        return results.containsKey(trackId) || restored(trackId) != null
    }

    fun registerAnalysis(trackId: String, analysis: TrackAnalysis) {
        if (trackId.isBlank()) return
        results[trackId] = analysis
        try {
            worker.execute {
                store.save(trackId, analysis)
            }
        } catch (_: Exception) {
            // Worker may be shutting down
        }
    }

    fun synthesizeAnalysis(trackId: String, durationMs: Long): TrackAnalysis {
        val durationSec = durationMs / 1000.0
        val hash = kotlin.math.abs(trackId.hashCode())
        val bpm = 85.0 + (hash % 61)
        val beatInterval = 60.0 / bpm
        val downbeats = generateSequence(0.5) { it + 4 * beatInterval }
            .takeWhile { it < durationSec - 1.0 }
            .toList()
        val phrases = downbeats.filterIndexed { idx, _ -> idx % 8 == 0 }

        val pickup = 0.45
        val contentEnd = (durationSec - 1.5).coerceAtLeast(0.0)
        // Synthesized metadata is heuristic (not real DSP), so enter cleanly at lead-in pickup
        // and keep beatConfidence below MIN_BEATMATCH_CONFIDENCE to avoid fake tempo-warping.
        val mixIn = pickup
        val mixOut = if (downbeats.size > 8) downbeats[downbeats.size - 4] else contentEnd

        val keys = listOf("C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B")
        val key = keys[(hash / 61) % keys.size] + if ((hash % 2) == 0) " m" else ""

        val energyCurve = ArrayList<EnergySample>()
        val lowEnergyCurve = ArrayList<EnergySample>()
        val vocalMask = ArrayList<Double>()
        val step = 0.5
        var t = 0.0
        while (t <= durationSec) {
            val introFade = (t / 12.0).coerceIn(0.1, 1.0)
            val outroFade = ((durationSec - t) / 12.0).coerceIn(0.1, 1.0)
            val baseEnergy = introFade * outroFade * (0.4 + 0.6 * kotlin.math.sin(2 * kotlin.math.PI * t / 16.0).let { it * it })
            val lowEnergy = baseEnergy * (0.5 + 0.5 * kotlin.math.cos(2 * kotlin.math.PI * t / 8.0).let { it * it })
            energyCurve.add(EnergySample(t, baseEnergy))
            lowEnergyCurve.add(EnergySample(t, lowEnergy))
            val isVocalSection = t in 15.0..(durationSec - 15.0) && (t % 16.0 < 10.0)
            vocalMask.add(if (isVocalSection) 0.75 else 0.2)
            t += step
        }

        return TrackAnalysis(
            status = TrackAnalysis.STATUS_READY,
            trackId = trackId,
            duration = durationSec,
            bpm = bpm,
            beatInterval = beatInterval,
            beatConfidence = 0.45,
            downbeats = downbeats,
            phraseBoundaries = phrases,
            firstBeat = 0.5,
            key = key,
            keyConfidence = 0.0,
            audibleStartTime = pickup,
            pickupTime = pickup,
            contentEndTime = contentEnd,
            mixInTime = mixIn,
            mixOutTime = mixOut,
            mixInCandidates = listOf(
                MixCandidate(pickup, 0.85, "pickup")
            ),
            mixOutCandidates = listOf(
                MixCandidate(mixOut, 0.9, "outro_start"),
                MixCandidate(contentEnd, 0.75, "content_end")
            ),
            energyCurve = energyCurve,
            lowEnergyCurve = lowEnergyCurve,
            vocalActivityMask = vocalMask,
            vocalProbability = 0.7,
        )
    }

    fun requestAnalysis(trackId: String, durationMs: Long) {
        if (trackId.isBlank() || durationMs <= 0) return
        if (isAnalysed(trackId) || !running.add(trackId)) return

        worker.execute {
            try {
                val analysis = synthesizeAnalysis(trackId, durationMs)
                registerAnalysis(trackId, analysis)
            } finally {
                running.remove(trackId)
            }
        }
    }

    fun trimMemory() {
        results.clear()
    }

    fun release() {
        try {
            worker.shutdown()
        } catch (_: Exception) {}
        results.clear()
        running.clear()
    }
}
