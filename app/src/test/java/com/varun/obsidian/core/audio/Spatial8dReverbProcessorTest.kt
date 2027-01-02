package com.varun.obsidian.core.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class Spatial8dReverbProcessorTest {

    @Test
    fun `passthrough is bit exact when both 8D and reverb are disabled`() {
        val processor = Spatial8dReverbProcessor()
        processor.configure(48_000, 2)
        processor.applyConfig(Spatial8dReverbConfig(enabled8d = false, reverbEnabled = false))
        assertFalse(processor.isProcessing)

        val block = AudioBlock(channelCount = 2, capacityFrames = 256)
        block.reset(64)
        for (i in 0 until block.sampleCount) {
            block.samples[i] = sin(i * 0.13f) * 0.5f
        }
        val expected = block.samples.copyOf(block.sampleCount)
        processor.process(block)

        for (i in expected.indices) {
            assertEquals(expected[i], block.samples[i], 0f)
        }
    }

    @Test
    fun `8D panning smoothly moves energy between left and right channels`() {
        val sampleRate = 48_000
        val processor = Spatial8dReverbProcessor()
        processor.configure(sampleRate, 2)
        processor.applyConfig(
            Spatial8dReverbConfig(
                enabled8d = true,
                speedHz = 0.25f, // 4s orbit -> +90° at 1s, -90° at 3s
                reverbEnabled = false,
            )
        )
        processor.snapParametersToTarget()
        processor.resetPhase()

        val block = AudioBlock(channelCount = 2, capacityFrames = 480)
        var maxImbalance = 0f
        var sawLeftDominant = false
        var sawRightDominant = false

        // Simulate 4 full seconds (one full 360° orbit).
        val totalBlocks = (sampleRate * 4) / block.capacityFrames
        repeat(totalBlocks) { b ->
            block.reset(block.capacityFrames)
            for (f in 0 until block.frameCount) {
                val sample = sin(2.0 * PI * 440.0 * (b * block.capacityFrames + f) / sampleRate).toFloat() * 0.45f
                block.samples[f * 2] = sample
                block.samples[f * 2 + 1] = sample
            }
            processor.process(block)
            var rmsL = 0.0
            var rmsR = 0.0
            for (f in 0 until block.frameCount) {
                val l = block.samples[f * 2]
                val r = block.samples[f * 2 + 1]
                assertTrue("No NaN/Inf in 8D output", l.isFinite() && r.isFinite())
                rmsL += l * l
                rmsR += r * r
            }
            val lLevel = sqrt(rmsL / block.frameCount).toFloat()
            val rLevel = sqrt(rmsR / block.frameCount).toFloat()
            val diff = lLevel - rLevel
            if (abs(diff) > maxImbalance) maxImbalance = abs(diff)
            if (diff > 0.08f) sawLeftDominant = true
            if (diff < -0.08f) sawRightDominant = true
        }

        assertTrue("Expected left-dominant phase during orbit", sawLeftDominant)
        assertTrue("Expected right-dominant phase during orbit", sawRightDominant)
        assertTrue("Expected audible stereo panning imbalance (got $maxImbalance)", maxImbalance > 0.10f)
    }

    @Test
    fun `reverb produces decaying stereo tail without NaN Inf or explosion across sample rates`() {
        val sampleRates = intArrayOf(44_100, 48_000, 96_000)
        for (sr in sampleRates) {
            val processor = Spatial8dReverbProcessor()
            processor.configure(sr, 2)
            processor.applyConfig(
                Spatial8dReverbConfig(
                    enabled8d = false,
                    reverbEnabled = true,
                    reverbPreset = ReverbPreset.ARENA,
                    reverbRoomSize = ReverbPreset.ARENA.roomSize,
                    reverbDamping = ReverbPreset.ARENA.damping,
                    reverbMix = ReverbPreset.ARENA.mix,
                )
            )
            processor.snapParametersToTarget()
            assertTrue(processor.isProcessing)

            val block = AudioBlock(channelCount = 2, capacityFrames = 512)
            // Send a short impulse burst then silence and verify a finite decaying stereo tail.
            block.reset(512)
            block.samples.fill(0f, 0, block.sampleCount)
            block.samples[0] = 0.8f
            block.samples[1] = 0.8f
            processor.process(block)

            var tailEnergy = 0.0
            var stereoDiff = 0.0
            repeat(8) {
                block.reset(512)
                block.samples.fill(0f, 0, block.sampleCount)
                processor.process(block)
                for (f in 0 until block.frameCount) {
                    val l = block.samples[f * 2]
                    val r = block.samples[f * 2 + 1]
                    assertTrue("Finite output at $sr Hz", l.isFinite() && r.isFinite())
                    assertTrue("Bounded amplitude at $sr Hz: l=$l r=$r", abs(l) <= 1.01f && abs(r) <= 1.01f)
                    tailEnergy += l * l + r * r
                    stereoDiff += abs(l - r)
                }
            }
            assertTrue("Expected audible reverb tail at $sr Hz", tailEnergy > 0.01)
            assertTrue("Expected stereo decorrelation from Freeverb spread at $sr Hz", stereoDiff > 0.01)
        }
    }

    @Test
    fun `offline processPcm16Le transforms stereo bytes cleanly with 8D and reverb active`() {
        val sampleRate = 48_000
        val frames = 2048
        val pcm = ByteArray(frames * 4)
        for (f in 0 until frames) {
            val s = (sin(2.0 * PI * 330.0 * f / sampleRate) * 14_000.0).toInt().toShort().toInt()
            val b = f * 4
            pcm[b] = (s and 0xFF).toByte()
            pcm[b + 1] = ((s shr 8) and 0xFF).toByte()
            pcm[b + 2] = (s and 0xFF).toByte()
            pcm[b + 3] = ((s shr 8) and 0xFF).toByte()
        }
        val original = pcm.copyOf()

        val processor = Spatial8dReverbProcessor().apply {
            configure(sampleRate, 2)
            applyConfig(
                Spatial8dReverbConfig(
                    enabled8d = true,
                    speedHz = 0.2f,
                    reverbEnabled = true,
                    reverbPreset = ReverbPreset.HALL,
                    reverbRoomSize = ReverbPreset.HALL.roomSize,
                    reverbDamping = ReverbPreset.HALL.damping,
                    reverbMix = ReverbPreset.HALL.mix,
                )
            )
            snapParametersToTarget()
            resetPhase()
        }
        processor.processPcm16Le(pcm, channels = 2)

        assertFalse("Expected PCM16 bytes to be processed", pcm.contentEquals(original))
    }

    @Test
    fun `Media3 BaseAudioProcessor queueInput handles PCM16 cleanly`() {
        val processor = Spatial8dReverbProcessor()
        val format = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        val outFormat = processor.configure(format)
        assertEquals(48_000, outFormat.sampleRate)
        assertEquals(2, outFormat.channelCount)
        assertEquals(C.ENCODING_PCM_16BIT, outFormat.encoding)
        processor.applyConfig(Spatial8dReverbConfig(enabled8d = true, reverbEnabled = true))
        processor.flush()

        val input = ByteBuffer.allocateDirect(64).order(ByteOrder.LITTLE_ENDIAN)
        repeat(16) {
            input.putShort(12_000)
            input.putShort(-8_000)
        }
        input.flip()

        processor.queueInput(input)
        val output = processor.output
        assertEquals(64, output.remaining())
    }

    @Test
    fun `reset followed by reconfigure preserves target config and processes PCM16 for Android Auto`() {
        val processor = Spatial8dReverbProcessor()
        processor.applyConfig(Spatial8dReverbConfig(enabled8d = true, speedHz = 0.25f, reverbEnabled = true))
        processor.configure(48_000, 2)
        processor.reset()
        processor.configure(44_100, 2)
        processor.snapParametersToTarget()
        assertTrue(processor.isProcessing)

        val block = AudioBlock(channelCount = 2, capacityFrames = 256)
        block.reset(256)
        for (f in 0 until block.frameCount) {
            val s = sin(2.0 * PI * 440.0 * f / 44_100.0).toFloat() * 0.5f
            block.samples[f * 2] = s
            block.samples[f * 2 + 1] = s
        }
        val original = block.samples.copyOf(block.sampleCount)
        processor.process(block)
        var changed = false
        for (i in original.indices) {
            if (abs(block.samples[i] - original[i]) > 1e-4f) {
                changed = true
                break
            }
        }
        assertTrue("Expected 8D+Reverb to process audio after reset+reconfigure", changed)
    }

    @Test
    fun `modified flags reflect tuning changes without depending on toggle state`() {
        val base = Spatial8dReverbConfig(enabled8d = true, reverbEnabled = true)
        assertFalse(base.is8dModified)
        assertFalse(base.isReverbModified)
        assertTrue(base.copy(speedHz = 0.25f).is8dModified)
        assertTrue(base.copy(reverbPreset = ReverbPreset.HALL).isReverbModified)
        assertTrue(base.copy(reverbMix = 0.40f).isReverbModified)
    }

    @Test
    fun `static speaker placement positions left and right cleanly without NaN`() {
        val sr = 48_000
        fun stereoRms(placement: SpeakerPlacement): Pair<Float, Float> {
            val p = Spatial8dReverbProcessor()
            p.configure(sr, 2)
            p.applyConfig(Spatial8dReverbConfig(speakerPlacement = placement))
            p.snapParametersToTarget()
            val block = AudioBlock(channelCount = 2, capacityFrames = 512)
            var sumL = 0.0
            var sumR = 0.0
            var total = 0
            repeat(6) { b ->
                block.reset(512)
                for (f in 0 until block.frameCount) {
                    val s = sin(2.0 * PI * 600.0 * (b * 512 + f) / sr).toFloat() * 0.45f
                    block.samples[f * 2] = s
                    block.samples[f * 2 + 1] = s
                }
                p.process(block)
                if (b >= 2) {
                    for (f in 0 until block.frameCount) {
                        val l = block.samples[f * 2]
                        val r = block.samples[f * 2 + 1]
                        assertTrue(l.isFinite() && r.isFinite())
                        sumL += l * l
                        sumR += r * r
                        total++
                    }
                }
            }
            return sqrt(sumL / total).toFloat() to sqrt(sumR / total).toFloat()
        }

        val (leftL, leftR) = stereoRms(SpeakerPlacement.LEFT)
        val (rightL, rightR) = stereoRms(SpeakerPlacement.RIGHT)
        assertTrue("LEFT placement should favor left channel ($leftL vs $leftR)", leftL > leftR * 1.5f)
        assertTrue("RIGHT placement should favor right channel ($rightL vs $rightR)", rightR > rightL * 1.5f)
    }

    @Test
    fun `static behind placement darkens highs and far placement adds distance tail`() {
        val sr = 48_000
        fun highFreqRms(placement: SpeakerPlacement): Float {
            val p = Spatial8dReverbProcessor()
            p.configure(sr, 2)
            p.applyConfig(Spatial8dReverbConfig(speakerPlacement = placement))
            p.snapParametersToTarget()
            val block = AudioBlock(channelCount = 2, capacityFrames = 512)
            var sum = 0.0
            var count = 0
            repeat(4) { b ->
                block.reset(512)
                for (f in 0 until block.frameCount) {
                    val s = sin(2.0 * PI * 9_000.0 * (b * 512 + f) / sr).toFloat() * 0.4f
                    block.samples[f * 2] = s
                    block.samples[f * 2 + 1] = s
                }
                p.process(block)
                if (b >= 1) {
                    for (f in 0 until block.frameCount) {
                        sum += block.samples[f * 2] * block.samples[f * 2]
                        count++
                    }
                }
            }
            return sqrt(sum / count).toFloat()
        }

        val nearRms = highFreqRms(SpeakerPlacement.NEAR)
        val behindRms = highFreqRms(SpeakerPlacement.BEHIND)
        val farRms = highFreqRms(SpeakerPlacement.FAR)
        assertTrue("BEHIND should darken highs relative to NEAR ($behindRms vs $nearRms)", behindRms < nearRms)
        assertTrue("FAR should attenuate highs relative to NEAR ($farRms vs $nearRms)", farRms < nearRms)
    }

    @Test
    fun `resolveActivePlacement defaults cleanly for multi-speaker and unknown names`() {
        assertEquals(SpeakerPlacement.DEFAULT_8D_REVERB, SpeakerPlacement.fromName("unknown"))
        val bt1 = AudioRouting.BluetoothOutputDevice(1, "Speaker A", "speaker a", "Bluetooth Audio", false)
        val bt2 = AudioRouting.BluetoothOutputDevice(2, "Speaker B", "speaker b", "Bluetooth Audio", false)
        assertEquals(
            SpeakerPlacement.DEFAULT_8D_REVERB,
            AudioRouting.resolveActivePlacement(emptyList(), mapOf("speaker a" to SpeakerPlacement.LEFT)),
        )
        assertEquals(
            SpeakerPlacement.LEFT,
            AudioRouting.resolveActivePlacement(listOf(bt1), mapOf("speaker a" to SpeakerPlacement.LEFT)),
        )
        assertEquals(
            SpeakerPlacement.DEFAULT_8D_REVERB,
            AudioRouting.resolveActivePlacement(
                listOf(bt1, bt2),
                mapOf("speaker a" to SpeakerPlacement.LEFT, "speaker b" to SpeakerPlacement.RIGHT),
            ),
        )
        assertEquals(
            SpeakerPlacement.BEHIND,
            AudioRouting.resolveActivePlacement(
                listOf(bt1, bt2),
                mapOf("speaker a" to SpeakerPlacement.BEHIND, "speaker b" to SpeakerPlacement.BEHIND),
            ),
        )
    }
}
