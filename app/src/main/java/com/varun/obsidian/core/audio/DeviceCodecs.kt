package com.varun.obsidian.core.audio

import android.media.MediaCodecList
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import com.varun.obsidian.core.utils.ObsidianLog
import java.util.Locale

/**
 * What this particular phone can actually decode, asked once and remembered.
 * Detects whether Dolby Atmos (E-AC-3 and E-AC-3 JOC) can be played on this hardware.
 */
object DeviceCodecs {

    private const val TAG = "DeviceCodecs"
    internal val DOLBY_MIMES = listOf("audio/eac3-joc", "audio/eac3", "audio/ac4", "audio/true-hd")

    @Volatile
    private var probed: Boolean? = null

    @Volatile
    internal var forced: Boolean? = null
    private val probeLock = Any()

    /**
     * Whether an E-AC-3 (JOC) stream would find a decoder on this device.
     */
    val playsDolbyAtmos: Boolean
        get() = forced ?: probed ?: synchronized(probeLock) {
            forced ?: probed ?: probe().also { probed = it }
        }

    fun warmUpOnBackgroundThread() {
        if (forced != null || probed != null) return
        val _ignored = playsDolbyAtmos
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
