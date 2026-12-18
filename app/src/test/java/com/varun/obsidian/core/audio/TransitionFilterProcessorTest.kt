package com.varun.obsidian.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class TransitionFilterProcessorTest {

    private val sampleRate = 44_100
    private val channelCount = 2

    private fun generateSineTone(hz: Double, seconds: Double): AudioBlock {
        val frames = (sampleRate * seconds).toInt()
        val block = AudioBlock(channelCount = channelCount, capacityFrames = frames)
        block.setFrameCount(frames)
        for (i in 0 until frames) {
            val sample = (sin(2.0 * PI * hz * i / sampleRate) * 0.5).toFloat()
            block.samples[i * channelCount] = sample
            block.samples[i * channelCount + 1] = sample
        }
        return block
    }

    private fun calculateRms(block: AudioBlock): Float {
        var sum = 0.0
        val total = block.sampleCount
        for (i in 0 until total) {
            val v = block.samples[i].toDouble()
            sum += v * v
        }
        return sqrt(sum / total).toFloat()
    }

    @Test
    fun `open filter passes audio through untouched`() {
        val processor = TransitionFilterProcessor()
        processor.configure(sampleRate, channelCount)
        processor.open()

        val tone = generateSineTone(1_000.0, 0.2)
        val initialRms = calculateRms(tone)

        processor.process(tone)
        val processedRms = calculateRms(tone)

        assertFalse("Open filter should not be filtering", processor.isFiltering)
        assertEquals(initialRms, processedRms, initialRms * 0.01f)
    }

    @Test
    fun `closing low-pass filter attenuates high frequencies and preserves low frequencies`() {
        val processor = TransitionFilterProcessor()
        processor.configure(sampleRate, channelCount)
        processor.setCutoffs(lowPassHz = 300f, highPassHz = TransitionFilterProcessor.OFF_HZ)

        assertTrue(processor.isFiltering)

        // Warm up / settle the filter cutoffs across multiple blocks
        val warmup = generateSineTone(300.0, 0.2)
        processor.process(warmup)

        val highTone = generateSineTone(8_000.0, 0.5)
        val highBefore = calculateRms(highTone)
        processor.process(highTone)
        val highAfter = calculateRms(highTone)

        val lowTone = generateSineTone(150.0, 0.5)
        val lowBefore = calculateRms(lowTone)
        processor.process(lowTone)
        val lowAfter = calculateRms(lowTone)

        // 8kHz is well beyond 300Hz 4th-order cutoff -> heavily attenuated
        assertTrue("8kHz should be heavily attenuated: $highAfter vs $highBefore", highAfter < highBefore * 0.25f)
        // 150Hz is inside 300Hz passband -> preserved
        assertTrue("150Hz should be preserved in passband: $lowAfter vs $lowBefore", lowAfter > lowBefore * 0.7f)
    }

    @Test
    fun `high-pass filter attenuates low frequencies and preserves high frequencies`() {
        val processor = TransitionFilterProcessor()
        processor.configure(sampleRate, channelCount)
        processor.setCutoffs(lowPassHz = TransitionFilterProcessor.OPEN_HZ, highPassHz = 1_200f)

        assertTrue(processor.isFiltering)

        val warmup = generateSineTone(1_200.0, 0.2)
        processor.process(warmup)

        val lowTone = generateSineTone(150.0, 0.5)
        val lowBefore = calculateRms(lowTone)
        processor.process(lowTone)
        val lowAfter = calculateRms(lowTone)

        val highTone = generateSineTone(4_000.0, 0.5)
        val highBefore = calculateRms(highTone)
        processor.process(highTone)
        val highAfter = calculateRms(highTone)

        assertTrue("150Hz should be heavily cut by 1.2kHz high-pass: $lowAfter vs $lowBefore", lowAfter < lowBefore * 0.25f)
        assertTrue("4kHz should be preserved in passband: $highAfter vs $highBefore", highAfter > highBefore * 0.7f)
    }

    @Test
    fun `headroom trim attenuates output by exact scaling factor`() {
        val processor = TransitionFilterProcessor()
        processor.configure(sampleRate, channelCount)
        processor.open()

        val trim = 0.7071f // -3 dB
        processor.setHeadroomTrim(trim)

        val tone = generateSineTone(1_000.0, 0.1)
        val beforeRms = calculateRms(tone)
        processor.process(tone)
        val afterRms = calculateRms(tone)

        val expectedRms = beforeRms * trim
        assertEquals(expectedRms, afterRms, expectedRms * 0.02f)
    }

    @Test
    fun `tape echo repeats decay smoothly without clipping or NaN`() {
        val processor = TransitionFilterProcessor()
        processor.configure(sampleRate, channelCount)
        processor.setEcho(delaySeconds = 0.1f, send = 0.5f, dry = 0.5f)

        assertTrue(processor.isFiltering)

        val tone = generateSineTone(500.0, 0.3)
        processor.process(tone)

        for (i in 0 until tone.sampleCount) {
            val sample = tone.samples[i]
            assertFalse("Sample must not be NaN", sample.isNaN())
            assertTrue("Sample must not blow up: $sample", abs(sample) < 2.0f)
        }

        processor.parkEcho()
        processor.open()
        assertFalse(processor.isFiltering)
    }
}
