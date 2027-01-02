package com.varun.obsidian.core.audio

import android.media.MediaCodecList
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import com.varun.obsidian.core.sources.StreamFormat
import com.varun.obsidian.core.utils.ObsidianLog
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * What this particular phone can actually decode, asked once and remembered.
 * Detects Dolby Atmos as well as general codec decodability across all audio sources.
 */
object DeviceCodecs {

    private const val TAG = "DeviceCodecs"
    internal val DOLBY_MIMES = listOf("audio/eac3-joc", "audio/eac3", "audio/ac4", "audio/true-hd")

    data class CodecCapability(
        val decoders: List<String>,
        val maxChannelCount: Int? = null,
        val supportsSampleRate: ((Int) -> Boolean)? = null,
        val authoritative: Boolean = true,
    )

    @Volatile
    private var probed: Boolean? = null

    @Volatile
    internal var forced: Boolean? = null

    @Volatile
    internal var forcedDecoderSupport: ((mimeType: String, sampleRateHz: Int?, channelCount: Int?, bitDepth: Int?) -> Boolean)? = null

    private val probeLock = Any()
    private val mimeCapabilities = ConcurrentHashMap<String, CodecCapability>()

    /**
     * Whether an E-AC-3 (JOC) stream would find a decoder on this device.
     */
    val playsDolbyAtmos: Boolean
        get() = forced ?: probed ?: synchronized(probeLock) {
            forced ?: probed ?: probe().also { probed = it }
        }

    fun warmUpOnBackgroundThread() {
        if (forced == null && probed == null) {
            val _ignored = playsDolbyAtmos
        }
        listOf("audio/flac", "audio/alac", "audio/x-ape", "audio/eac3-joc").forEach { mime ->
            val cap = capabilityForMime(mime)
            ObsidianLog.d(
                TAG,
                "Decoder check $mime: ${if (cap.decoders.isEmpty()) "none" else cap.decoders.joinToString()} " +
                    "(maxCh=${cap.maxChannelCount ?: "?"}, auth=${cap.authoritative})",
            )
        }
    }

    /**
     * Maps a provider-reported [StreamFormat] into a canonical Android/Media3 audio MIME type.
     * Returns null when the codec string is absent or unrecognized (callers should allow unknown
     * formats and rely on the runtime hot-swap audio-output gate).
     */
    fun mimeTypeForFormat(format: StreamFormat): String? {
        val raw = format.codec?.trim()?.lowercase(Locale.ROOT)?.substringBefore(';')?.trim()
        if (!raw.isNullOrEmpty()) {
            if (raw.startsWith("audio/")) return raw
            return when {
                raw.contains("alac") -> "audio/alac"
                raw.contains("ape") -> "audio/x-ape"
                raw.contains("flac") -> "audio/flac"
                raw.contains("opus") -> "audio/opus"
                raw.contains("eac3-joc") || raw.contains("ec+3") || raw.contains("atmos") || raw.contains("joc") -> "audio/eac3-joc"
                raw.contains("eac3") || raw.contains("ec-3") || raw.contains("e-ac-3") -> "audio/eac3"
                raw.contains("ac4") || raw.contains("ac-4") -> "audio/ac4"
                raw.contains("truehd") || raw.contains("true-hd") || raw == "mlp" -> "audio/true-hd"
                raw.contains("mp4a") || raw.contains("aac") || raw == "m4a" || raw == "mp4" -> "audio/mp4a-latm"
                raw.contains("mp3") || raw == "mpeg" -> "audio/mpeg"
                raw.contains("vorbis") || raw == "ogg" -> "audio/vorbis"
                raw.contains("dsd") || raw == "dsf" || raw == "dff" -> "audio/dsd"
                raw.contains("wma") -> "audio/x-ms-wma"
                raw.contains("wav") || raw.contains("pcm") || raw == "raw" || raw == "l16" || raw == "aiff" -> "audio/raw"
                else -> null
            }
        }
        return if (format.isDolbyAtmos) "audio/eac3-joc" else null
    }

    /**
     * Checks whether this device advertises a usable decoder for [format] across ALL audio sources.
     */
    fun canDecodeFormat(format: StreamFormat): Boolean {
        val mime = mimeTypeForFormat(format) ?: return true
        return canDecodeMime(
            mimeType = mime,
            sampleRateHz = format.sampleRateHz,
            channelCount = format.channels,
            bitDepth = format.bitDepth,
        )
    }

    fun canDecodeMime(
        mimeType: String,
        sampleRateHz: Int? = null,
        channelCount: Int? = null,
        bitDepth: Int? = null,
    ): Boolean {
        val normalized = mimeType.trim().lowercase(Locale.ROOT).substringBefore(';').trim()
        forcedDecoderSupport?.let { override ->
            return override(normalized, sampleRateHz, channelCount, bitDepth)
        }
        if (normalized == "audio/raw") {
            val srOk = sampleRateHz == null || sampleRateHz in 8_000..192_000
            val chOk = channelCount == null || channelCount in 1..8
            return srOk && chOk
        }
        val capability = capabilityForMime(normalized)
        if (!capability.authoritative) {
            return true
        }
        if (capability.decoders.isEmpty()) {
            return false
        }
        if (channelCount != null && capability.maxChannelCount != null && channelCount > capability.maxChannelCount) {
            return false
        }
        if (sampleRateHz != null && capability.supportsSampleRate != null && !capability.supportsSampleRate.invoke(sampleRateHz)) {
            return false
        }
        return true
    }

    internal fun clearCacheForTest() {
        mimeCapabilities.clear()
        probed = null
        forced = null
        forcedDecoderSupport = null
    }

    private fun capabilityForMime(mimeType: String): CodecCapability {
        val normalized = mimeType.trim().lowercase(Locale.ROOT)
        mimeCapabilities[normalized]?.let { return it }
        val probedCapability = probeMime(normalized)
        if (probedCapability.authoritative) {
            mimeCapabilities.putIfAbsent(normalized, probedCapability)
        }
        return probedCapability
    }

    private fun probeMime(mimeType: String): CodecCapability {
        val viaMedia3 = media3Capability(mimeType)
        if (viaMedia3 != null) {
            return viaMedia3
        }
        return runCatching {
            val matches = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
                !info.isEncoder && info.supportedTypes.any {
                    it.equals(mimeType, ignoreCase = true)
                } && !(mimeType == "audio/flac" && AudioOutputPolicy.isUnsafeFloatFlacDecoder(info.name))
            }
            val names = matches.map { it.name }.distinct()
            val caps = matches.mapNotNull { info ->
                runCatching { info.getCapabilitiesForType(mimeType).audioCapabilities }.getOrNull()
            }
            val maxCh = caps.maxOfOrNull { it.maxInputChannelCount }?.takeIf { it > 0 }
            val srChecker: ((Int) -> Boolean)? = if (caps.isNotEmpty()) {
                { sr -> caps.any { runCatching { it.isSampleRateSupported(sr) }.getOrDefault(false) } }
            } else {
                null
            }
            CodecCapability(
                decoders = names,
                maxChannelCount = maxCh,
                supportsSampleRate = srChecker,
                authoritative = true,
            )
        }.getOrElse {
            ObsidianLog.w(TAG, "could not read codec list for $mimeType; assuming decodable — ${it.message}")
            CodecCapability(decoders = emptyList(), authoritative = false)
        }
    }

    @UnstableApi
    private fun media3Capability(mimeType: String): CodecCapability? = runCatching {
        val rawInfos = MediaCodecUtil.getDecoderInfos(mimeType, false, false)
        val filteredInfos = if (mimeType == "audio/flac") {
            rawInfos.filterNot { AudioOutputPolicy.isUnsafeFloatFlacDecoder(it.name) }
        } else {
            rawInfos
        }
        val names = filteredInfos.map { it.name }.distinct()
        val audioCaps = filteredInfos.mapNotNull { it.capabilities?.audioCapabilities }
        val maxCh = audioCaps.maxOfOrNull { it.maxInputChannelCount }?.takeIf { it > 0 }
        val srChecker: ((Int) -> Boolean)? = if (audioCaps.isNotEmpty()) {
            { sr -> audioCaps.any { runCatching { it.isSampleRateSupported(sr) }.getOrDefault(false) } }
        } else {
            null
        }
        CodecCapability(
            decoders = names,
            maxChannelCount = maxCh,
            supportsSampleRate = srChecker,
            authoritative = true,
        )
    }.getOrElse {
        ObsidianLog.w(TAG, "Media3 could not enumerate decoders for $mimeType — ${it.message}")
        null
    }

    private fun probe(): Boolean {
        val viaMedia3 = media3Decoders()
        if (viaMedia3 != null) {
            ObsidianLog.d(TAG, "Dolby Atmos decoders (Media3): ${if (viaMedia3.isEmpty()) "none" else viaMedia3.joinToString()}")
            return viaMedia3.isNotEmpty()
        }
        return runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
                !info.isEncoder && info.supportedTypes.any {
                    it.lowercase(Locale.ROOT) in DOLBY_MIMES
                }
            }.map { it.name }
        }.onSuccess {
            ObsidianLog.d(TAG, "Dolby Atmos decoders (platform): ${if (it.isEmpty()) "none" else it.joinToString()}")
        }.map {
            it.isNotEmpty()
        }.getOrElse {
            ObsidianLog.w(TAG, "could not read codec list; assuming Dolby Atmos plays — ${it.message}")
            true
        }
    }

    @UnstableApi
    private fun media3Decoders(): List<String>? = runCatching {
        DOLBY_MIMES.flatMap { MediaCodecUtil.getDecoderInfos(it, false, false) }
            .map { it.name }
            .distinct()
    }.getOrElse {
        ObsidianLog.w(TAG, "Media3 could not enumerate Dolby decoders — ${it.message}")
        null
    }
}
