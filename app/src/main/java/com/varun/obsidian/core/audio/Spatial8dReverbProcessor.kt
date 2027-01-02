package com.varun.obsidian.core.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Curated acoustic presets for the stereo Freeverb engine.
 * Selecting [CUSTOM] preserves the user's manual room size, damping, and wet mix sliders.
 */
enum class ReverbPreset(
    val label: String,
    val roomSize: Float,
    val damping: Float,
    val mix: Float,
) {
    STUDIO("Studio", roomSize = 0.34f, damping = 0.62f, mix = 0.16f),
    ROOM("Room", roomSize = 0.56f, damping = 0.48f, mix = 0.25f),
    HALL("Hall", roomSize = 0.78f, damping = 0.38f, mix = 0.36f),
    ARENA("Arena", roomSize = 0.90f, damping = 0.30f, mix = 0.44f),
    CHURCH("Church", roomSize = 0.95f, damping = 0.24f, mix = 0.50f),
    CUSTOM("Custom", roomSize = 0.62f, damping = 0.45f, mix = 0.28f);

    companion object {
        fun fromName(raw: String?): ReverbPreset =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: ROOM
    }
}

/**
 * Spatial placement profile for connected Bluetooth speakers.
 * [DEFAULT_8D_REVERB] keeps the user's normal rotating 8D orbit and reverb settings.
 * Directional/distance profiles apply psychoacoustic ITD, equal-power panning,
 * head-shadow darkening, and distance-balanced reverb on the active audio stream.
 */
enum class SpeakerPlacement(
    val label: String,
    val description: String,
    val pan: Float = 0f,
    val frontBack: Float = 1f,
    val distance: Float = 0f,
) {
    DEFAULT_8D_REVERB("Default (8D & Reverb)", "Full rotating 8D + reverb", pan = 0f, frontBack = 1f, distance = 0f),
    FRONT("Front", "Centered ahead, clear focus", pan = 0f, frontBack = 1f, distance = 0.20f),
    FRONT_LEFT("Front Left", "Angled ahead-left", pan = -0.58f, frontBack = 0.78f, distance = 0.28f),
    FRONT_RIGHT("Front Right", "Angled ahead-right", pan = 0.58f, frontBack = 0.78f, distance = 0.28f),
    LEFT("Left", "Wide left stage", pan = -0.94f, frontBack = 0f, distance = 0.30f),
    RIGHT("Right", "Wide right stage", pan = 0.94f, frontBack = 0f, distance = 0.30f),
    BEHIND("Behind", "Rear surround depth", pan = 0f, frontBack = -1f, distance = 0.45f),
    REAR_LEFT("Rear Left", "Surround behind-left", pan = -0.68f, frontBack = -0.78f, distance = 0.48f),
    REAR_RIGHT("Rear Right", "Surround behind-right", pan = 0.68f, frontBack = -0.78f, distance = 0.48f),
    NEAR("Near", "Close, intimate, dry", pan = 0f, frontBack = 0.90f, distance = 0f),
    FAR("Far Distance", "Distant, airy, spacious", pan = 0f, frontBack = -0.35f, distance = 0.88f),
    AMBIENT("Ambient Surround", "Wide diffused hall field", pan = 0f, frontBack = -0.25f, distance = 0.70f);

    val isDirectional: Boolean get() = this != DEFAULT_8D_REVERB

    companion object {
        fun fromName(raw: String?): SpeakerPlacement =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: DEFAULT_8D_REVERB
    }
}

/**
 * Immutable snapshot of 8D spatial rotation + customizable stereo reverb parameters.
 * Shared cleanly across full music playback, Discover preview, and Story/Reel MP4 export.
 */
data class Spatial8dReverbConfig(
    val enabled8d: Boolean = false,
    val speedHz: Float = DEFAULT_8D_SPEED_HZ,
    val depth8d: Float = DEFAULT_8D_DEPTH,
    val reverbEnabled: Boolean = false,
    val reverbPreset: ReverbPreset = ReverbPreset.ROOM,
    val reverbRoomSize: Float = ReverbPreset.ROOM.roomSize,
    val reverbDamping: Float = ReverbPreset.ROOM.damping,
    val reverbMix: Float = ReverbPreset.ROOM.mix,
    val speakerPlacement: SpeakerPlacement = SpeakerPlacement.DEFAULT_8D_REVERB,
) {
    val isActive: Boolean get() = enabled8d || reverbEnabled || speakerPlacement.isDirectional

    val is8dModified: Boolean
        get() = abs(speedHz - DEFAULT_8D_SPEED_HZ) > 0.001f ||
            abs(depth8d - DEFAULT_8D_DEPTH) > 0.001f

    val isReverbModified: Boolean
        get() = reverbPreset != ReverbPreset.ROOM ||
            abs(reverbRoomSize - ReverbPreset.ROOM.roomSize) > 0.001f ||
            abs(reverbDamping - ReverbPreset.ROOM.damping) > 0.001f ||
            abs(reverbMix - ReverbPreset.ROOM.mix) > 0.001f

    fun sanitized(): Spatial8dReverbConfig = copy(
        speedHz = if (speedHz.isFinite()) speedHz.coerceIn(MIN_8D_SPEED_HZ, MAX_8D_SPEED_HZ) else DEFAULT_8D_SPEED_HZ,
        depth8d = if (depth8d.isFinite()) depth8d.coerceIn(0.20f, 1.0f) else DEFAULT_8D_DEPTH,
        reverbRoomSize = if (reverbRoomSize.isFinite()) reverbRoomSize.coerceIn(0.10f, 0.98f) else ReverbPreset.ROOM.roomSize,
        reverbDamping = if (reverbDamping.isFinite()) reverbDamping.coerceIn(0.05f, 0.95f) else ReverbPreset.ROOM.damping,
        reverbMix = if (reverbMix.isFinite()) reverbMix.coerceIn(0.0f, 0.75f) else ReverbPreset.ROOM.mix,
    )

    companion object {
        const val MIN_8D_SPEED_HZ = 0.05f // 20s per orbit
        const val MAX_8D_SPEED_HZ = 0.35f // ~2.85s per orbit
        const val DEFAULT_8D_SPEED_HZ = 0.125f // 8s smooth studio orbit
        const val DEFAULT_8D_DEPTH = 0.88f

        fun rotationSeconds(speedHz: Float): Float =
            1f / speedHz.coerceIn(MIN_8D_SPEED_HZ, MAX_8D_SPEED_HZ)
    }
}

/**
 * Studio-smooth psychoacoustic **8D Audio + Canonical Freeverb Stereo Reverb** processor.
 *
 * Works identically in:
 * - [DspChain] / [PrecisionAudioSink] (`process(block: AudioBlock)`) for all music playback
 * - ExoPlayer's `DefaultAudioSink` processor chain (`queueInput`) for Discover & Story preview
 * - Offline 16-bit LE PCM transcoding (`processPcm16Le`) for Story/Reel MP4 exports
 *
 * DSP architecture (zero heap allocations in the audio path):
 * 1. **8D Orbit Stage**: Smooth continuous azimuth LFO driving equal-power panning (with subtle
 *    far-ear crossfeed bleed), Woodworth fractional-sample ITD delay lines (~0.68 ms max),
 *    dynamic 1-pole head-shadow low-pass on the far ear, and subtle rear-hemisphere darkening.
 * 2. **Stereo Freeverb Stage**: 8 parallel lowpass-damped comb filters + 4 series Schroeder
 *    allpass filters per channel using Jezar Dreampoint's canonical 44.1 kHz delay ratios scaled
 *    to the active sample rate, with denormal guards, ~35 ms parameter smoothing (zero zipper noise),
 *    and transparent soft-knee limiting above 0.94 to eliminate digital clipping.
 */
@UnstableApi
class Spatial8dReverbProcessor : BaseAudioProcessor() {

    @Volatile
    private var targetConfig: Spatial8dReverbConfig = Spatial8dReverbConfig()

    private var sampleRate: Int = 0
    private var channelCount: Int = 0
    private var encoding: Int = C.ENCODING_PCM_16BIT

    // Continuous 8D orbit phase in radians [0, 2π)
    private var phaseRad: Double = 0.0

    // One-pole smoothing state (~35 ms time constant) so toggling/dragging sliders never clicks.
    private var smoothCoeff: Float = 0.001f
    private var curMix8d: Float = 0f
    private var curSpeedHz: Float = Spatial8dReverbConfig.DEFAULT_8D_SPEED_HZ
    private var curDepth8d: Float = Spatial8dReverbConfig.DEFAULT_8D_DEPTH
    private var curRevWet: Float = 0f
    private var curRevRoom: Float = ReverbPreset.ROOM.roomSize
    private var curRevDamp: Float = ReverbPreset.ROOM.damping
    private var curStaticMix: Float = 0f
    private var curStaticPan: Float = 0f
    private var curStaticFrontBack: Float = 1f
    private var curStaticDistance: Float = 0f

    // ITD circular delay buffers (left & right), sized for ~1.4 ms max delay.
    private var itdBufL = FloatArray(0)
    private var itdBufR = FloatArray(0)
    private var itdWriteIdx = 0
    private var maxItdSamples = 0f

    // 1-pole head-shadow + rear darkening filter states
    private var shadowStateL = 0f
    private var shadowStateR = 0f

    // Freeverb comb + allpass banks (8 combs + 4 allpasses per stereo channel)
    private var combBufL: Array<FloatArray> = emptyArray()
    private var combBufR: Array<FloatArray> = emptyArray()
    private var combIdxL = IntArray(NUM_COMBS)
    private var combIdxR = IntArray(NUM_COMBS)
    private var combStoreL = FloatArray(NUM_COMBS)
    private var combStoreR = FloatArray(NUM_COMBS)

    private var allpassBufL: Array<FloatArray> = emptyArray()
    private var allpassBufR: Array<FloatArray> = emptyArray()
    private var allpassIdxL = IntArray(NUM_ALLPASSES)
    private var allpassIdxR = IntArray(NUM_ALLPASSES)

    // Reverb tail countdown (frames) so zero-copy bypass stays open while the tail naturally decays.
    private var tailFramesRemaining = 0

    // Reusable float scratch for offline PCM16LE processing
    private var pcmScratchL = 0f
    private var pcmScratchR = 0f

    /** True whenever 8D or Reverb is enabled, ramping down, or carrying an audible reverb tail. */
    val isProcessing: Boolean
        get() = targetConfig.isActive ||
            curMix8d > ACTIVE_EPS ||
            curStaticMix > ACTIVE_EPS ||
            curRevWet > ACTIVE_EPS ||
            tailFramesRemaining > 0

    fun applyConfig(config: Spatial8dReverbConfig) {
        targetConfig = config.sanitized()
    }

    fun currentConfig(): Spatial8dReverbConfig = targetConfig

    /** Snaps smoothed coefficients to the current target (useful for offline export at t=0). */
    fun snapParametersToTarget() {
        val cfg = targetConfig
        curMix8d = if (cfg.enabled8d) 1f else 0f
        curSpeedHz = cfg.speedHz
        curDepth8d = cfg.depth8d
        curRevWet = if (cfg.reverbEnabled) cfg.reverbMix else 0f
        curRevRoom = cfg.reverbRoomSize
        curRevDamp = cfg.reverbDamping
        if (cfg.speakerPlacement.isDirectional) {
            curStaticMix = 1f
            curStaticPan = cfg.speakerPlacement.pan
            curStaticFrontBack = cfg.speakerPlacement.frontBack
            curStaticDistance = cfg.speakerPlacement.distance
        } else {
            curStaticMix = 0f
            curStaticPan = 0f
            curStaticFrontBack = 1f
            curStaticDistance = 0f
        }
    }

    fun resetPhase() {
        phaseRad = 0.0
    }

    fun configure(sampleRate: Int, channelCount: Int) {
        val srChanged = this.sampleRate != sampleRate
        val chChanged = this.channelCount != channelCount
        this.sampleRate = sampleRate
        this.channelCount = channelCount

        if (sampleRate <= 0 || channelCount <= 0) {
            releaseBuffers()
            return
        }
        if (!srChanged && !chChanged && combBufL.isNotEmpty()) {
            return
        }

        // ~35 ms one-pole smoothing coefficient
        smoothCoeff = (1.0 - exp(-1.0 / (sampleRate * 0.035))).toFloat().coerceIn(0.0001f, 0.05f)

        // ITD max delay ≈ 0.68 ms (Woodworth: a/c*(π/2 + 1) ≈ 0.09/343*2.57 ≈ 0.000675 s)
        maxItdSamples = (sampleRate * 0.000675f).coerceAtLeast(1f)
        val itdCap = (sampleRate * 0.002f).roundToInt().coerceAtLeast(16)
        itdBufL = FloatArray(itdCap)
        itdBufR = FloatArray(itdCap)
        itdWriteIdx = 0

        // Sample-rate-scaled canonical Freeverb delay lengths
        val scale = sampleRate.toDouble() / 44_100.0
        val spread = (STEREO_SPREAD_44K * scale).roundToInt().coerceAtLeast(1)
        combBufL = Array(NUM_COMBS) { i -> FloatArray((COMB_TUNINGS_44K[i] * scale).roundToInt().coerceAtLeast(16)) }
        combBufR = Array(NUM_COMBS) { i -> FloatArray(((COMB_TUNINGS_44K[i] * scale).roundToInt() + spread).coerceAtLeast(16)) }
        allpassBufL = Array(NUM_ALLPASSES) { i -> FloatArray((ALLPASS_TUNINGS_44K[i] * scale).roundToInt().coerceAtLeast(8)) }
        allpassBufR = Array(NUM_ALLPASSES) { i -> FloatArray(((ALLPASS_TUNINGS_44K[i] * scale).roundToInt() + spread).coerceAtLeast(8)) }
        clearFilterStates()
    }

    /** Processes interleaved Float32 samples inside [block] in-place with zero heap allocations. */
    fun process(block: AudioBlock) {
        if (block.frameCount == 0 || sampleRate <= 0) return
        if (!isProcessing) return
        if (block.channelCount != 2 && block.channelCount != 1) return
        if (combBufL.isEmpty() || itdBufL.isEmpty()) return

        val samples = block.samples
        val frames = block.frameCount
        if (block.channelCount == 2) {
            var i = 0
            repeat(frames) {
                processStereoFrame(samples[i], samples[i + 1])
                samples[i] = pcmScratchL
                samples[i + 1] = pcmScratchR
                i += 2
            }
        } else {
            repeat(frames) { idx ->
                val s = samples[idx]
                processStereoFrame(s, s)
                samples[idx] = (pcmScratchL + pcmScratchR) * 0.5f
            }
        }
    }

    /**
     * Offline interleaved 16-bit little-endian PCM processing for Story/Reel MP4 export.
     * Call [configure], [applyConfig], [snapParametersToTarget], and [resetPhase] once before
     * streaming consecutive chunks through this method.
     */
    fun processPcm16Le(pcm: ByteArray, channels: Int) {
        if (channels !in 1..2 || sampleRate <= 0) return
        if (!isProcessing) return
        val frameBytes = channels * 2
        if (pcm.size < frameBytes) return
        val totalFrames = pcm.size / frameBytes
        val invScale = 1f / 32768f

        for (frame in 0 until totalFrames) {
            val base = frame * frameBytes
            val lLo = pcm[base].toInt() and 0xFF
            val lHi = pcm[base + 1].toInt() shl 8
            val inL = (lHi or lLo).toShort().toFloat() * invScale
            val inR = if (channels == 2) {
                val rLo = pcm[base + 2].toInt() and 0xFF
                val rHi = pcm[base + 3].toInt() shl 8
                (rHi or rLo).toShort().toFloat() * invScale
            } else inL

            processStereoFrame(inL, inR)

            if (channels == 2) {
                writePcm16Sample(pcm, base, clamp16FromFloat(pcmScratchL))
                writePcm16Sample(pcm, base + 2, clamp16FromFloat(pcmScratchR))
            } else {
                writePcm16Sample(pcm, base, clamp16FromFloat((pcmScratchL + pcmScratchR) * 0.5f))
            }
        }
    }

    private fun writePcm16Sample(buf: ByteArray, offset: Int, value: Short) {
        val v = value.toInt()
        buf[offset] = (v and 0xFF).toByte()
        buf[offset + 1] = ((v shr 8) and 0xFF).toByte()
    }

    private fun processStereoFrame(rawL: Float, rawR: Float) {
        val inL = sanitizeFloat(rawL)
        val inR = sanitizeFloat(rawR)
        val cfg = targetConfig
        val sc = smoothCoeff

        val placement = cfg.speakerPlacement
        val targetStaticMix = if (placement.isDirectional) 1f else 0f
        val targetMix8d = if (cfg.enabled8d && !placement.isDirectional) 1f else 0f
        val targetRevBase = if (cfg.reverbEnabled) cfg.reverbMix else 0f
        val targetRevFromDistance = if (placement.isDirectional && placement.distance > 0.15f) {
            (placement.distance * 0.42f).coerceIn(0f, 0.48f)
        } else 0f
        val targetRevWet = maxOf(targetRevBase, targetRevFromDistance)
        val targetRevRoom = if (placement.isDirectional && placement.distance > 0.35f) {
            maxOf(cfg.reverbRoomSize, 0.50f + placement.distance * 0.38f).coerceIn(0.10f, 0.96f)
        } else cfg.reverbRoomSize

        curMix8d += sc * (targetMix8d - curMix8d)
        curSpeedHz += sc * (cfg.speedHz - curSpeedHz)
        curDepth8d += sc * (cfg.depth8d - curDepth8d)
        curStaticMix += sc * (targetStaticMix - curStaticMix)
        if (placement.isDirectional) {
            curStaticPan += sc * (placement.pan - curStaticPan)
            curStaticFrontBack += sc * (placement.frontBack - curStaticFrontBack)
            curStaticDistance += sc * (placement.distance - curStaticDistance)
        }
        curRevWet += sc * (targetRevWet - curRevWet)
        curRevRoom += sc * (targetRevRoom - curRevRoom)
        curRevDamp += sc * (cfg.reverbDamping - curRevDamp)

        if (targetMix8d == 0f && curMix8d < 0.0002f) curMix8d = 0f
        if (targetStaticMix == 0f && curStaticMix < 0.0002f) curStaticMix = 0f
        if (targetRevWet == 0f && curRevWet < 0.0002f) {
            curRevWet = 0f
        }
        if (targetRevWet > 0.001f) {
            // Keep tail window alive while reverb is engaged (~2.2 s decay headroom after turning off).
            tailFramesRemaining = (sampleRate * (0.8f + curRevRoom * 2.0f)).roundToInt()
        } else if (tailFramesRemaining > 0) {
            tailFramesRemaining--
        }

        // ── Stage 1: Psychoacoustic 8D rotation or static speaker placement (ITD + pan + head shadow) ──
        var stageL = inL
        var stageR = inR

        val useStatic = curStaticMix > ACTIVE_EPS
        val stageMix = if (useStatic) curStaticMix else curMix8d
        if (stageMix > ACTIVE_EPS) {
            val pan: Float
            val frontBack: Float
            val distanceAtten: Float
            if (useStatic) {
                pan = curStaticPan.coerceIn(-1f, 1f)
                frontBack = curStaticFrontBack.coerceIn(-1f, 1f)
                distanceAtten = (1f - curStaticDistance.coerceIn(0f, 1f) * 0.34f).coerceIn(0.62f, 1f)
            } else {
                val sinPhase = sin(phaseRad).toFloat()
                val cosPhase = cos(phaseRad).toFloat()
                phaseRad += (2.0 * PI * curSpeedHz.toDouble()) / sampleRate.toDouble()
                if (phaseRad >= TWO_PI) phaseRad -= TWO_PI
                pan = (sinPhase * curDepth8d).coerceIn(-1f, 1f) // -1 left .. +1 right
                frontBack = cosPhase // +1 front .. -1 behind head
                distanceAtten = 1f
            }

            // Slightly cohere stereo image so the whole track orbits cleanly while keeping lush width.
            val mid = (inL + inR) * 0.5f
            val side = (inL - inR) * 0.5f
            val coherentL = mid + side * 0.72f
            val coherentR = mid - side * 0.72f

            // Store coherent stereo signal in ITD circular delay lines.
            val itdSize = itdBufL.size
            itdBufL[itdWriteIdx] = coherentL
            itdBufR[itdWriteIdx] = coherentR

            // Woodworth ITD approximation: sound on right delays left ear, and vice versa.
            val theta = abs(pan) * HALF_PI
            val itdFrac = ((theta + sin(theta)) / (HALF_PI + 1f)) * maxItdSamples
            val delayL = if (pan > 0f) itdFrac else 0f
            val delayR = if (pan < 0f) itdFrac else 0f

            val delayedL = readFractionalDelay(itdBufL, itdWriteIdx, delayL, itdSize)
            val delayedR = readFractionalDelay(itdBufR, itdWriteIdx, delayR, itdSize)
            itdWriteIdx++
            if (itdWriteIdx >= itdSize) itdWriteIdx = 0

            // Subtle dynamic head-shadow low-pass on the far ear + gentle behind-the-head darkening.
            val behindFactor = ((1f - frontBack) * 0.5f).coerceIn(0f, 1f) // 0 front, 1 rear
            val farRight = pan.coerceAtLeast(0f)
            val farLeft = (-pan).coerceAtLeast(0f)
            val distDarken = if (useStatic) curStaticDistance.coerceIn(0f, 1f) * 2_400f else 0f
            val cutoffL = (18_500f - farRight * 12_800f - behindFactor * 4_200f - distDarken).coerceIn(2_800f, 19_000f)
            val cutoffR = (18_500f - farLeft * 12_800f - behindFactor * 4_200f - distDarken).coerceIn(2_800f, 19_000f)
            val alphaL = onePoleAlpha(cutoffL)
            val alphaR = onePoleAlpha(cutoffR)
            shadowStateL = killDenormal(shadowStateL + alphaL * (delayedL - shadowStateL))
            shadowStateR = killDenormal(shadowStateR + alphaR * (delayedR - shadowStateR))

            // Equal-power constant-loudness pan law with subtle far-ear bleed (prevents dead-ear fatigue).
            val panAngle = (pan + 1f) * QUARTER_PI
            val nearL = cos(panAngle)
            val nearR = sin(panAngle)
            val bleed = if (useStatic) 0.08f else 0.16f
            val gainL = (nearL * (1f - bleed) + bleed) * distanceAtten
            val gainR = (nearR * (1f - bleed) + bleed) * distanceAtten

            val cross = if (useStatic) 0.06f else 0.14f
            val wet8dL = shadowStateL * gainL + shadowStateR * (cross * farLeft)
            val wet8dR = shadowStateR * gainR + shadowStateL * (cross * farRight)

            stageL = inL + (wet8dL - inL) * stageMix
            stageR = inR + (wet8dR - inR) * stageMix
        }

        // ── Stage 2: Canonical Freeverb stereo reverb (8 parallel combs + 4 series allpasses) ──
        var outL = stageL
        var outR = stageR

        if (curRevWet > ACTIVE_EPS || tailFramesRemaining > 0) {
            val feedback = (OFFSET_ROOM + curRevRoom * SCALE_ROOM).coerceIn(0.70f, 0.982f)
            val damp1 = (curRevDamp * SCALE_DAMP).coerceIn(0.02f, 0.40f)
            val damp2 = 1f - damp1
            val monoIn = (stageL + stageR) * FIXED_GAIN

            var accL = 0f
            var accR = 0f

            for (c in 0 until NUM_COMBS) {
                val bufL = combBufL[c]
                val idxL = combIdxL[c]
                val yL = killDenormal(bufL[idxL])
                val sL = killDenormal(yL * damp2 + combStoreL[c] * damp1)
                combStoreL[c] = sL
                bufL[idxL] = monoIn + sL * feedback
                val nextIdxL = idxL + 1
                combIdxL[c] = if (nextIdxL >= bufL.size) 0 else nextIdxL
                accL += yL

                val bufR = combBufR[c]
                val idxR = combIdxR[c]
                val yR = killDenormal(bufR[idxR])
                val sR = killDenormal(yR * damp2 + combStoreR[c] * damp1)
                combStoreR[c] = sR
                bufR[idxR] = monoIn + sR * feedback
                val nextIdxR = idxR + 1
                combIdxR[c] = if (nextIdxR >= bufR.size) 0 else nextIdxR
                accR += yR
            }

            for (a in 0 until NUM_ALLPASSES) {
                val bufL = allpassBufL[a]
                val idxL = allpassIdxL[a]
                val apOutL = killDenormal(bufL[idxL])
                bufL[idxL] = accL + apOutL * ALLPASS_FEEDBACK
                accL = apOutL - accL
                val nextIdxL = idxL + 1
                allpassIdxL[a] = if (nextIdxL >= bufL.size) 0 else nextIdxL

                val bufR = allpassBufR[a]
                val idxR = allpassIdxR[a]
                val apOutR = killDenormal(bufR[idxR])
                bufR[idxR] = accR + apOutR * ALLPASS_FEEDBACK
                accR = apOutR - accR
                val nextIdxR = idxR + 1
                allpassIdxR[a] = if (nextIdxR >= bufR.size) 0 else nextIdxR
            }

            // Classic Freeverb stereo width cross-matrix with balanced wet/dry loudness compensation.
            val wet = curRevWet
            val wetGain = wet * 2.15f
            val dryGain = 1f - wet * 0.34f
            outL = stageL * dryGain + (accL * WET_SELF + accR * WET_CROSS) * wetGain
            outR = stageR * dryGain + (accR * WET_SELF + accL * WET_CROSS) * wetGain
        }

        pcmScratchL = softLimit(outL)
        pcmScratchR = softLimit(outR)
    }

    private fun readFractionalDelay(buf: FloatArray, writeIdx: Int, delaySamples: Float, size: Int): Float {
        if (delaySamples <= 0.001f) return buf[writeIdx]
        val clamped = delaySamples.coerceIn(0f, (size - 2).toFloat())
        val intPart = clamped.toInt()
        val frac = clamped - intPart
        var idx0 = writeIdx - intPart
        if (idx0 < 0) idx0 += size
        var idx1 = idx0 - 1
        if (idx1 < 0) idx1 += size
        return buf[idx0] + (buf[idx1] - buf[idx0]) * frac
    }

    private fun onePoleAlpha(cutoffHz: Float): Float {
        val sr = sampleRate.coerceAtLeast(8_000).toFloat()
        val omega = (TWO_PI * cutoffHz.toDouble() / sr.toDouble()).toFloat()
        return (omega / (1f + omega)).coerceIn(0.05f, 0.99f)
    }

    /** Transparent below 0.92; smoothly compresses peaks approaching ±1.0 so loud tracks never clip. */
    private fun softLimit(x: Float): Float {
        val v = sanitizeFloat(x)
        val a = abs(v)
        if (a <= 0.92f) return v
        val sign = if (v >= 0f) 1f else -1f
        return sign * (0.92f + 0.08f * tanh(((a - 0.92f) / 0.16f).toDouble()).toFloat())
    }

    private fun killDenormal(x: Float): Float = if (abs(x) < 1e-18f) 0f else x

    private fun sanitizeFloat(f: Float): Float = when {
        f.isNaN() -> 0f
        f == Float.POSITIVE_INFINITY -> 1f
        f == Float.NEGATIVE_INFINITY -> -1f
        else -> f
    }

    private fun clamp16FromFloat(f: Float): Short {
        if (f.isNaN()) return 0
        val scaled = f * 32768f
        if (scaled <= -32768f) return Short.MIN_VALUE
        if (scaled >= 32767f) return Short.MAX_VALUE
        return Math.round(scaled).toShort()
    }

    private fun clearFilterStates() {
        itdBufL.fill(0f)
        itdBufR.fill(0f)
        itdWriteIdx = 0
        shadowStateL = 0f
        shadowStateR = 0f
        for (c in 0 until NUM_COMBS) {
            combBufL.getOrNull(c)?.fill(0f)
            combBufR.getOrNull(c)?.fill(0f)
        }
        combIdxL.fill(0)
        combIdxR.fill(0)
        combStoreL.fill(0f)
        combStoreR.fill(0f)
        for (a in 0 until NUM_ALLPASSES) {
            allpassBufL.getOrNull(a)?.fill(0f)
            allpassBufR.getOrNull(a)?.fill(0f)
        }
        allpassIdxL.fill(0)
        allpassIdxR.fill(0)
        tailFramesRemaining = 0
    }

    private fun releaseBuffers() {
        itdBufL = FloatArray(0)
        itdBufR = FloatArray(0)
        combBufL = emptyArray()
        combBufR = emptyArray()
        allpassBufL = emptyArray()
        allpassBufR = emptyArray()
        shadowStateL = 0f
        shadowStateR = 0f
        tailFramesRemaining = 0
        curMix8d = 0f
        curStaticMix = 0f
        curRevWet = 0f
    }

    // ── Media3 BaseAudioProcessor contract (used by DiscoveryPreview's ExoPlayer) ──

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if ((inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) ||
            inputAudioFormat.channelCount !in 1..2
        ) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        this.encoding = inputAudioFormat.encoding
        configure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    override fun onFlush() {
        clearFilterStates()
    }

    override fun onReset() {
        releaseBuffers()
        phaseRad = 0.0
        sampleRate = 0
        channelCount = 0
        encoding = C.ENCODING_PCM_16BIT
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        if (!isProcessing || combBufL.isEmpty() || itdBufL.isEmpty()) {
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }

        val isFloat = encoding == C.ENCODING_PCM_FLOAT
        val bytesPerSample = if (isFloat) 4 else 2
        val bytesPerFrame = channelCount * bytesPerSample
        if (bytesPerFrame <= 0) return
        val frameCount = remaining / bytesPerFrame
        if (frameCount <= 0) return

        inputBuffer.order(ByteOrder.nativeOrder())
        val out = replaceOutputBuffer(frameCount * bytesPerFrame).order(ByteOrder.nativeOrder())
        val invScale = 1f / 32768f

        if (isFloat) {
            if (channelCount == 2) {
                repeat(frameCount) {
                    val l = inputBuffer.float
                    val r = inputBuffer.float
                    processStereoFrame(l, r)
                    out.putFloat(pcmScratchL)
                    out.putFloat(pcmScratchR)
                }
            } else {
                repeat(frameCount) {
                    val s = inputBuffer.float
                    processStereoFrame(s, s)
                    out.putFloat((pcmScratchL + pcmScratchR) * 0.5f)
                }
            }
        } else {
            if (channelCount == 2) {
                repeat(frameCount) {
                    val l = inputBuffer.short.toFloat() * invScale
                    val r = inputBuffer.short.toFloat() * invScale
                    processStereoFrame(l, r)
                    out.putShort(clamp16FromFloat(pcmScratchL))
                    out.putShort(clamp16FromFloat(pcmScratchR))
                }
            } else {
                repeat(frameCount) {
                    val s = inputBuffer.short.toFloat() * invScale
                    processStereoFrame(s, s)
                    out.putShort(clamp16FromFloat((pcmScratchL + pcmScratchR) * 0.5f))
                }
            }
        }
        out.flip()
    }

    private companion object {
        const val NUM_COMBS = 8
        const val NUM_ALLPASSES = 4
        const val STEREO_SPREAD_44K = 23
        const val FIXED_GAIN = 0.015f
        const val OFFSET_ROOM = 0.70f
        const val SCALE_ROOM = 0.28f
        const val SCALE_DAMP = 0.40f
        const val ALLPASS_FEEDBACK = 0.5f
        const val WET_SELF = 0.88f
        const val WET_CROSS = 0.12f
        const val ACTIVE_EPS = 0.0005f
        const val TWO_PI = 2.0 * PI
        const val HALF_PI = (PI / 2.0).toFloat()
        const val QUARTER_PI = (PI / 4.0).toFloat()

        val COMB_TUNINGS_44K = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
        val ALLPASS_TUNINGS_44K = intArrayOf(556, 441, 341, 225)
    }
}
