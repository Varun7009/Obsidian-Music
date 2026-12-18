package com.varun.obsidian.core.sources

import androidx.media3.common.C
import androidx.media3.common.Format
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

object NerdStats {

    class Snapshot(
        val mimeType: String?,
        val bitrateKbps: Int?,
        val sampleRateHz: Int?,
        val channels: Int?,
        val bitDepth: Int? = null,
        val claimed: StreamFormat? = null,
        val sourceName: String? = null,
        val container: String? = null,
        val pcmDataRateKbps: Int? = null,
        val decoderName: String? = null,
    ) {
        val isLossless: Boolean
            get() = when {
                isLosslessMime(mimeType) -> true
                isKnownLossyMime(mimeType) || isDolbyAtmosMime(mimeType) -> false
                else -> claimed?.isLossless == true
            }

        val isDolbyAtmos: Boolean
            get() = isDolbyAtmosMime(mimeType) || claimed?.isDolbyAtmos == true

        val isHiRes: Boolean
            get() = isLossless && ((bitDepth ?: claimed?.bitDepth ?: 0) > 16 || (sampleRateHz ?: claimed?.sampleRateHz ?: 0) > 48_000)

        val isHiQuality: Boolean
            get() = !isLossless && (bitrateKbps ?: claimed?.kbps ?: 0) >= 256

        val isMediumQuality: Boolean
            get() = !isLossless && (bitrateKbps ?: claimed?.kbps ?: 0) in 96..255

        val isLowQuality: Boolean
            get() = !isLossless && (bitrateKbps ?: claimed?.kbps ?: 0) < 96
    }

    private val _current = MutableStateFlow<Snapshot?>(null)
    val current: StateFlow<Snapshot?> = _current.asStateFlow()

    private val _racingLossless = MutableStateFlow<Set<String>>(emptySet())
    val racingLossless: StateFlow<Set<String>> = _racingLossless.asStateFlow()

    private data class DecodedAudioMeta(
        val sampleRateHz: Int,
        val channels: Int,
    )

    private val recordedSources = ConcurrentHashMap<String, String>()
    private val declaredFormats = ConcurrentHashMap<String, StreamFormat>()
    private val recordedDecoders = ConcurrentHashMap<String, String>()
    private val recordedAudioMeta = ConcurrentHashMap<String, DecodedAudioMeta>()

    @Volatile
    private var activeMediaId: String? = null

    @Volatile
    private var lastKnown: Snapshot? = null

    @Volatile
    private var playbackStateLabel: String = "Idle / No track active"

    private fun publishCurrent(snap: Snapshot?) {
        _current.value = snap
        if (snap != null) {
            lastKnown = snap
        }
    }

    fun recordPlaybackState(state: String) {
        if (state.isNotBlank()) {
            playbackStateLabel = state
        }
    }

    fun currentPlaybackState(): String = playbackStateLabel

    fun lastKnownSnapshot(): Snapshot? = _current.value ?: lastKnown

    fun setActiveMediaId(mediaId: String?) {
        val previous = activeMediaId
        activeMediaId = mediaId
        if (mediaId == null) {
            publishCurrent(null)
        } else if (previous != mediaId) {
            val declared = declaredFormats[mediaId]
            val source = recordedSources[mediaId]
            val decoder = recordedDecoders[mediaId]
            val decodedMeta = recordedAudioMeta[mediaId]
            if (declared != null) {
                publishCurrent(
                    Snapshot(
                        mimeType = declared.codec,
                        bitrateKbps = declared.kbps,
                        sampleRateHz = declared.sampleRateHz ?: decodedMeta?.sampleRateHz,
                        channels = declared.channels ?: decodedMeta?.channels,
                        bitDepth = declared.bitDepth,
                        claimed = declared,
                        sourceName = source ?: "Stream",
                        container = declared.codec,
                        pcmDataRateKbps = null,
                        decoderName = decoder
                    )
                )
            } else {
                publishCurrent(null)
            }
        }
    }

    fun activeMediaId(): String? = activeMediaId

    fun recordDecoder(mediaId: String?, decoderName: String) {
        if (mediaId.isNullOrBlank()) return
        recordedDecoders[mediaId] = decoderName
        if (mediaId == activeMediaId) {
            val currentSnap = _current.value
            if (currentSnap != null) {
                _current.value = Snapshot(
                    mimeType = currentSnap.mimeType,
                    bitrateKbps = currentSnap.bitrateKbps,
                    sampleRateHz = currentSnap.sampleRateHz,
                    channels = currentSnap.channels,
                    bitDepth = currentSnap.bitDepth,
                    claimed = currentSnap.claimed,
                    sourceName = currentSnap.sourceName,
                    container = currentSnap.container,
                    pcmDataRateKbps = currentSnap.pcmDataRateKbps,
                    decoderName = decoderName
                )
            }
        }
    }

    fun onLosslessRaceStart(mediaId: String) {
        if (mediaId.isBlank()) return
        _racingLossless.update { it + mediaId }
    }

    fun onLosslessRaceEnd(mediaId: String) {
        if (mediaId.isBlank()) return
        _racingLossless.update { it - mediaId }
    }

    fun recordSource(mediaId: String?, sourceName: String) {
        if (mediaId.isNullOrBlank()) return
        recordedSources[mediaId] = sourceName
    }

    fun onSourceStream(mediaId: String?, format: StreamFormat, sourceName: String?) {
        if (mediaId.isNullOrBlank()) return
        sourceName?.let { recordedSources[mediaId] = it }
        declaredFormats[mediaId] = format

        // ONLY the active playing track can update the public telemetry snapshot.
        // Standby/preloaded tracks record their metadata above but never pollute current.
        if (activeMediaId != null && mediaId != activeMediaId) {
            return
        }

        val currentSnap = _current.value
        val sameStreamFormat = currentSnap?.claimed == format
        val decodedMeta = recordedAudioMeta[mediaId]
        val effectiveSource = sourceName ?: recordedSources[mediaId] ?: currentSnap?.sourceName ?: "Stream"
        publishCurrent(
            Snapshot(
                mimeType = if (sameStreamFormat) currentSnap?.mimeType ?: format.codec else format.codec,
                bitrateKbps = format.kbps ?: if (sameStreamFormat) currentSnap?.bitrateKbps else null,
                sampleRateHz = format.sampleRateHz ?: (if (sameStreamFormat) currentSnap?.sampleRateHz else null) ?: decodedMeta?.sampleRateHz,
                channels = format.channels ?: (if (sameStreamFormat) currentSnap?.channels else null) ?: decodedMeta?.channels,
                bitDepth = format.bitDepth ?: if (sameStreamFormat) currentSnap?.bitDepth else null,
                claimed = format,
                sourceName = effectiveSource,
                container = format.codec,
                pcmDataRateKbps = if (sameStreamFormat) currentSnap?.pcmDataRateKbps else null,
                decoderName = if (sameStreamFormat) currentSnap?.decoderName else null
            )
        )
    }

    /**
     * Records decoded PCM sample rate / channel count directly from an audible [PrecisionAudioSink],
     * filling container streams whose demuxed metadata omits sampleRateHz (e.g., AAC/Opus).
     */
    fun recordDecodedPcmFormat(sampleRateHz: Int, channels: Int) {
        if (sampleRateHz <= 0 || channels <= 0) return
        val id = activeMediaId ?: return
        recordedAudioMeta[id] = DecodedAudioMeta(sampleRateHz, channels)
        val snap = _current.value ?: return
        if (snap.sampleRateHz == null || snap.sampleRateHz <= 0 || snap.channels == null || snap.channels <= 0) {
            val effRate = snap.sampleRateHz?.takeIf { it > 0 } ?: sampleRateHz
            val effCh = snap.channels?.takeIf { it > 0 } ?: channels
            val pcmRate = snap.bitDepth?.let { ((effRate.toLong() * it * effCh) / 1000).toInt() } ?: snap.pcmDataRateKbps
            _current.value = Snapshot(
                mimeType = snap.mimeType,
                bitrateKbps = snap.bitrateKbps,
                sampleRateHz = effRate,
                channels = effCh,
                bitDepth = snap.bitDepth,
                claimed = snap.claimed,
                sourceName = snap.sourceName,
                container = snap.container,
                pcmDataRateKbps = pcmRate,
                decoderName = snap.decoderName,
            )
        }
    }

    fun onAudioInputFormatChanged(format: Format, mediaId: String? = null, decoder: String? = null) {
        val rawId = mediaId ?: activeMediaId
        if (rawId != null && format.sampleRate > 0 && format.channelCount > 0) {
            recordedAudioMeta[rawId] = DecodedAudioMeta(format.sampleRate, format.channelCount)
        }
        // Discard events originating from standby/preloaded players
        if (activeMediaId != null && mediaId != null && mediaId != activeMediaId) {
            return
        }

        val effectiveId = mediaId ?: activeMediaId
        val rawClaimed = effectiveId?.let { declaredFormats[it] } ?: _current.value?.claimed
        val demuxedMime = format.sampleMimeType ?: rawClaimed?.codec
        val rawPcmBits = when (format.pcmEncoding) {
            C.ENCODING_PCM_16BIT -> 16
            C.ENCODING_PCM_24BIT -> 24
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 32
            else -> null
        }
        val demuxedIsLossless = isLosslessMime(demuxedMime)
        val claimed = when {
            rawClaimed != null && isKnownLossyMime(demuxedMime) && rawClaimed.isLossless == true -> {
                rawClaimed.copy(
                    codec = demuxedMime ?: rawClaimed.codec,
                    kbps = format.bitrate.takeIf { it > 0 }?.div(1000),
                    bitDepth = null,
                    sampleRateHz = format.sampleRate.takeIf { it > 0 },
                    isLossless = false
                ).also { updated -> if (effectiveId != null) declaredFormats[effectiveId] = updated }
            }
            demuxedIsLossless && rawClaimed?.isLossless != true -> {
                StreamFormat(
                    codec = demuxedMime ?: rawClaimed?.codec ?: "flac",
                    kbps = format.bitrate.takeIf { it > 0 }?.div(1000),
                    bitDepth = rawPcmBits,
                    sampleRateHz = format.sampleRate.takeIf { it > 0 },
                    channels = format.channelCount.takeIf { it > 0 },
                    isLossless = true
                ).also { updated -> if (effectiveId != null) declaredFormats[effectiveId] = updated }
            }
            else -> rawClaimed
        }
        val pcmBits = rawPcmBits ?: claimed?.bitDepth
        val source = effectiveId?.let { recordedSources[it] } ?: _current.value?.sourceName ?: "Stream"
        val fallbackMeta = effectiveId?.let { recordedAudioMeta[it] }

        val rate = format.sampleRate.takeIf { it > 0 } ?: claimed?.sampleRateHz ?: fallbackMeta?.sampleRateHz
        val channels = format.channelCount.takeIf { it > 0 } ?: claimed?.channels ?: fallbackMeta?.channels
        val bitrate = when {
            format.bitrate > 0 -> format.bitrate / 1000
            demuxedIsLossless -> claimed?.takeIf { it.isLossless == true }?.kbps
            else -> claimed?.kbps
        }

        val pcmRate = if (rate != null && pcmBits != null && channels != null) {
            ((rate.toLong() * pcmBits * channels) / 1000).toInt()
        } else null

        val effectiveDecoder = decoder ?: effectiveId?.let { recordedDecoders[it] } ?: _current.value?.decoderName

        publishCurrent(
            Snapshot(
                mimeType = demuxedMime,
                bitrateKbps = bitrate,
                sampleRateHz = rate,
                channels = channels,
                bitDepth = pcmBits,
                claimed = claimed,
                sourceName = source,
                container = claimed?.codec,
                pcmDataRateKbps = pcmRate,
                decoderName = effectiveDecoder
            )
        )
    }

    @JvmOverloads
    fun clear(mediaId: String? = null, clearHistory: Boolean = false) {
        if (mediaId != null) {
            recordedSources.remove(mediaId)
            declaredFormats.remove(mediaId)
            recordedDecoders.remove(mediaId)
            recordedAudioMeta.remove(mediaId)
            onLosslessRaceEnd(mediaId)
            if (mediaId == activeMediaId) {
                publishCurrent(null)
            }
        } else {
            recordedDecoders.clear()
            recordedAudioMeta.clear()
            publishCurrent(null)
            activeMediaId = null
            if (clearHistory) {
                recordedSources.clear()
                declaredFormats.clear()
                lastKnown = null
                playbackStateLabel = "Idle / No track active"
            }
        }
    }

    private val LOSSLESS_TOKEN = Regex(
        """(?:^|[^a-z0-9])(flac|x-flac|alac|wav|x-wav|wave|aiff|x-aiff|aif|pcm|lpcm|ape|x-ape|monkeys?|wavpack|x-wavpack|wv|dsd|dsf|dff|mqa|lossless)(?:$|[^a-z0-9])""",
        RegexOption.IGNORE_CASE
    )
    private val LOSSLESS_EXTENSION = Regex("""\.(flac|alac|wav|aiff|aif|ape|wv|dsf|dff)(?:[?#]|$)""", RegexOption.IGNORE_CASE)

    fun isLosslessMime(mime: String?): Boolean {
        if (mime.isNullOrBlank()) return false
        return LOSSLESS_TOKEN.containsMatchIn(mime)
    }

    internal fun isLosslessFileUri(uri: String?): Boolean {
        if (uri.isNullOrBlank()) return false
        return LOSSLESS_EXTENSION.containsMatchIn(uri)
    }

    internal fun losslessCodecFromExtension(ext: String?): String? {
        val clean = ext?.trim()?.trimStart('.')?.lowercase(Locale.ROOT) ?: return null
        return when (clean) {
            "flac", "alac", "wav", "aiff", "ape", "wv", "dsf", "dff" -> clean
            "aif" -> "aiff"
            else -> null
        }
    }

    internal fun losslessCodecFromUri(uri: String?): String? {
        if (uri.isNullOrBlank()) return null
        val match = LOSSLESS_EXTENSION.find(uri) ?: return null
        return losslessCodecFromExtension(match.groupValues.getOrNull(1))
    }

    fun isKnownLossyMime(mime: String?): Boolean {
        if (mime == null) return false
        if (isLosslessMime(mime)) return false
        val lower = mime.lowercase(Locale.ROOT)
        return lower.contains("mp4a") ||
            lower.contains("aac") ||
            lower.contains("opus") ||
            lower.contains("mpeg") ||
            lower.contains("mp3") ||
            lower.contains("vorbis") ||
            lower.contains("m4a") ||
            (lower.contains("eac3") && !isDolbyAtmosMime(lower))
    }

    fun isDolbyAtmosMime(mime: String?): Boolean {
        if (mime == null) return false
        val lower = mime.lowercase(Locale.ROOT)
        return lower.contains("eac3-joc") ||
            (lower.contains("eac3") && lower.contains("joc")) ||
            lower.contains("ac4") ||
            lower.contains("ac-4") ||
            lower.contains("true-hd") ||
            lower.contains("truehd") ||
            lower.contains("atmos")
    }

    fun codecLabel(mime: String?): String? {
        if (mime == null) return null
        val lower = mime.lowercase(Locale.ROOT)
        return when {
            lower.contains("flac") -> "FLAC"
            lower.contains("alac") -> "ALAC"
            lower.contains("aiff") || lower == "aif" -> "AIFF"
            lower.contains("wavpack") || lower == "wv" -> "WavPack"
            lower.contains("x-ape") || lower == "ape" || lower.contains("monkey") -> "APE"
            lower.contains("dsf") || lower.contains("dff") || lower.contains("dsd") -> "DSD"
            lower.contains("mqa") -> "MQA"
            lower.contains("lpcm") || lower.contains("pcm") -> "PCM"
            lower.contains("wav") || lower.contains("wave") -> "WAV"
            lower.contains("opus") -> "Opus"
            lower.contains("mp4a") || lower.contains("aac") -> "AAC"
            lower.contains("ac4") || lower.contains("ac-4") -> "Dolby AC-4 (Atmos)"
            lower.contains("true-hd") || lower.contains("truehd") -> "Dolby TrueHD"
            lower.contains("eac3-joc") -> "E-AC-3 JOC (Atmos)"
            lower.contains("eac3") -> "E-AC-3"
            lower.contains("ac3") || lower.contains("ac-3") -> "Dolby Digital (AC-3)"
            lower.contains("dts") -> "DTS"
            lower.contains("mp3") || lower.contains("mpeg") -> "MP3"
            lower.contains("vorbis") -> "Vorbis"
            else -> mime.substringAfterLast('/').uppercase(Locale.ROOT)
        }
    }

    fun megahertzLabel(hz: Int?): String? {
        if (hz == null || hz <= 0) return null
        return "${"%.1f".format(Locale.ROOT, hz / 1000f).removeSuffix(".0")} kHz"
    }
}
