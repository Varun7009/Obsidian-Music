package com.varun.obsidian.core.sources

import java.util.Locale

/**
 * A candidate track returned from a music source search.
 */
data class SourceCandidate(
    val trackId: String,
    val title: String,
    val artist: String = "",
    val album: String? = null,
    val durationSec: Int? = null,
    val durationText: String? = null,
    val thumbnailUrl: String? = null,
    val format: String? = null,
    val isLossless: Boolean = false,
    val isDolbyAtmos: Boolean = false,
    val isExplicit: Boolean? = null,
    val sourceQuality: String = "HIGH",
    val isrc: String? = null,
)

/**
 * Audio stream metadata describing format, rate, and bit depth.
 */
data class StreamFormat(
    val codec: String? = null,
    val kbps: Int? = null,
    val sampleRateHz: Int? = null,
    val bitDepth: Int? = null,
    val channels: Int? = null,
    val isLossless: Boolean? = null,
    val isDolbyAtmos: Boolean = false,
) {
    val summary: String
        get() = buildString {
            if (isDolbyAtmos) append("Dolby Atmos ")
            else if (isLossless == true) append("Lossless ")
            codec?.let { append(it.uppercase(Locale.ROOT)).append(" ") }
            bitDepth?.let { append("${it}-bit ") }
            sampleRateHz?.let { append("${it / 1000}kHz ") }
            kbps?.let { append("${it}kbps") }
        }.trim().ifEmpty { "Audio Stream" }
}

/**
 * A resolved stream openable by ExoPlayer.
 */
data class SourceStream(
    val url: String,
    val format: StreamFormat = StreamFormat(),
    val headers: Map<String, String> = emptyMap(),
    val belowRequest: Boolean = false,
    val durationSec: Int? = null,
    val sourceConfigId: String? = null,
)

/**
 * Audio quality requested for streaming or downloading.
 */
sealed interface StreamRequest {
    val wantsDolbyAtmos: Boolean get() = false

    data class Lossless(override val wantsDolbyAtmos: Boolean = false) : StreamRequest
    data class Capped(val maxKbps: Int, override val wantsDolbyAtmos: Boolean = false) : StreamRequest
    data class Best(override val wantsDolbyAtmos: Boolean = false) : StreamRequest

    val tier: String
        get() = when (this) {
            is Lossless -> "lossless"
            is Best -> "high"
            is Capped -> if (maxKbps <= 128) "low" else "medium"
        }
}

/**
 * Reachability and health of a music source.
 */
sealed interface SourceHealth {
    data class Ok(val detail: String? = null) : SourceHealth
    data class Unreachable(val reason: String) : SourceHealth
    data class Rejected(val reason: String) : SourceHealth

    val isOk: Boolean get() = this is Ok
}

/**
 * A music source capable of searching its catalog and returning playable streams.
 */
interface MusicSource {
    val configId: String
    val kind: SourceKind
    val displayName: String

    suspend fun health(): SourceHealth

    suspend fun search(
        query: String,
        limit: Int = 25,
        waitForAll: Boolean = false,
        request: StreamRequest? = null,
    ): List<SourceCandidate>

    suspend fun stream(trackId: String, request: StreamRequest): SourceStream?
}
