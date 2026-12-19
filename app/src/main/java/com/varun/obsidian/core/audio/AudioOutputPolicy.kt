package com.varun.obsidian.core.audio

import androidx.media3.common.C

/**
 * Decides whether Media3 may open a PCM-float AudioTrack, chooses bit-perfect PCM
 * encodings/mixer attributes, and filters unsafe vendor decoders.
 *
 * Float output is not a quality switch that is safe on every Android route.
 * Some OEM speaker paths accept the AudioTrack and then convert it to PCM16 in
 * AudioFlinger; on affected Samsung FLAC decoders that combination can also
 * produce timestamp discontinuities and severely distorted output. Only an
 * explicitly selected external route that advertises PCM float is allowed.
 */
internal object AudioOutputPolicy {
    data class MixerCandidate(
        val index: Int,
        val encoding: Int,
        val sampleRate: Int,
        val channelMask: Int,
        val isBitPerfect: Boolean,
    )

    /** Backwards-compatible USB-specific check. */
    fun shouldUseFloatOutput(
        requestedMode: OutputPcmMode,
        isPreferredUsbRoute: Boolean,
        advertisesPcmFloat: Boolean,
    ): Boolean = requestedMode == OutputPcmMode.FLOAT_32 &&
        isPreferredUsbRoute &&
        advertisesPcmFloat

    /**
     * Route-aware float output decision.
     *
     * - Built-in phone speaker (PHONE) must remain capped at 16-bit to prevent OEM mixer
     *   issues and distortion on affected device paths.
     * - External routes (USB, Bluetooth, Wired, HDMI) are allowed to use Float32 output
     *   if requested and actively advertised by the route's AudioDeviceInfo encodings.
     */
    fun shouldUseFloatOutput(
        requestedMode: OutputPcmMode,
        routeKind: AudioRouting.Kind,
        advertisesPcmFloat: Boolean,
        isAndroidAutoActive: Boolean = false,
    ): Boolean {
        if (isAndroidAutoActive) return false
        if (requestedMode != OutputPcmMode.FLOAT_32) return false
        if (routeKind == AudioRouting.Kind.PHONE) return false
        return advertisesPcmFloat
    }

    /** Samsung's vendor FLAC decoder emits invalid timestamps with PCM float. */
    fun isUnsafeFloatFlacDecoder(name: String): Boolean {
        val normalized = name.lowercase()
        return normalized == "c2.sec.flac.decoder" ||
            (normalized.startsWith("omx.sec.") && normalized.contains("flac"))
    }

    /**
     * Resolves the highest-fidelity PCM target encoding for Bit-Perfect mode without needlessly
     * promoting 16-bit lossless sources to Float32 or violating built-in phone speaker limits.
     */
    fun resolveBitPerfectEncoding(
        inputEncoding: PcmEncoding?,
        routeKind: AudioRouting.Kind,
        routeSupports24Bit: Boolean,
        routeSupportsFloat: Boolean,
        isAndroidAutoActive: Boolean = false,
    ): PcmEncoding? {
        inputEncoding ?: return null
        if (isAndroidAutoActive || inputEncoding == PcmEncoding.PCM_16BIT || routeKind == AudioRouting.Kind.PHONE) {
            return PcmEncoding.PCM_16BIT
        }
        return when (inputEncoding) {
            PcmEncoding.PCM_16BIT -> PcmEncoding.PCM_16BIT
            PcmEncoding.PCM_24BIT_PACKED -> when {
                routeSupports24Bit -> PcmEncoding.PCM_24BIT_PACKED
                routeSupportsFloat -> PcmEncoding.PCM_FLOAT
                else -> PcmEncoding.PCM_16BIT
            }
            PcmEncoding.PCM_32BIT, PcmEncoding.PCM_FLOAT -> when {
                routeSupportsFloat -> PcmEncoding.PCM_FLOAT
                routeSupports24Bit -> PcmEncoding.PCM_24BIT_PACKED
                else -> PcmEncoding.PCM_16BIT
            }
        }
    }

    /**
     * Picks the best Android 14+ hardware [MIXER_BEHAVIOR_BIT_PERFECT] candidate matching the
     * configured track's sample rate, channel count, and PCM encoding.
     */
    fun selectBestBitPerfectMixerFormat(
        candidates: List<MixerCandidate>,
        targetSampleRate: Int,
        targetMedia3Encoding: Int,
        targetChannelCount: Int,
    ): MixerCandidate? {
        if (targetSampleRate <= 0) return null
        return candidates
            .asSequence()
            .filter { it.isBitPerfect && it.sampleRate == targetSampleRate }
            .maxByOrNull { candidate ->
                val chCount = if (candidate.channelMask == 0) 0 else Integer.bitCount(candidate.channelMask)
                val channelScore = when {
                    chCount == targetChannelCount -> 1000
                    candidate.channelMask == 0 -> 500
                    else -> 0
                }
                val encodingScore = when {
                    candidate.encoding == targetMedia3Encoding -> 500
                    targetMedia3Encoding == C.ENCODING_PCM_16BIT -> when (candidate.encoding) {
                        C.ENCODING_PCM_24BIT -> 150
                        C.ENCODING_PCM_32BIT -> 120
                        C.ENCODING_PCM_FLOAT -> 100
                        else -> 0
                    }
                    else -> when (candidate.encoding) {
                        C.ENCODING_PCM_24BIT -> 200
                        C.ENCODING_PCM_FLOAT -> 180
                        C.ENCODING_PCM_32BIT -> 160
                        C.ENCODING_PCM_16BIT -> 50
                        else -> 0
                    }
                }
                channelScore + encodingScore
            }
    }
}
