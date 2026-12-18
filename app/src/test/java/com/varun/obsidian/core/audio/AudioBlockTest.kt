package com.varun.obsidian.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AudioBlockTest {

    @Test
    fun audioBlockInitializationAndReset() {
        val block = AudioBlock(channelCount = 2, capacityFrames = 1024)
        assertEquals(2, block.channelCount)
        assertEquals(1024, block.capacityFrames)
        assertEquals(0, block.frameCount)
        assertEquals(0, block.sampleCount)
        assertEquals(2048, block.samples.size)

        block.reset(512)
        assertEquals(512, block.frameCount)
        assertEquals(1024, block.sampleCount)

        assertThrows(IllegalArgumentException::class.java) {
            block.reset(1025)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AudioBlock(channelCount = 0, capacityFrames = 1024)
        }
    }

    @Test
    fun audioBlockCopyFrom() {
        val src = AudioBlock(channelCount = 2, capacityFrames = 100)
        val dst = AudioBlock(channelCount = 2, capacityFrames = 100)

        src.reset(4)
        src.samples[0] = 0.1f
        src.samples[1] = 0.2f
        src.samples[2] = 0.3f
        src.samples[3] = 0.4f
        src.samples[4] = 0.5f
        src.samples[5] = 0.6f
        src.samples[6] = 0.7f
        src.samples[7] = 0.8f

        dst.copyFrom(source = src, sourceStartFrame = 1, destStartFrame = 0, frames = 2)
        assertEquals(2, dst.frameCount)
        assertEquals(0.3f, dst.samples[0], 0.0001f)
        assertEquals(0.4f, dst.samples[1], 0.0001f)
        assertEquals(0.5f, dst.samples[2], 0.0001f)
        assertEquals(0.6f, dst.samples[3], 0.0001f)
    }

    @Test
    fun audioBlockClearFillsSilence() {
        val block = AudioBlock(channelCount = 1, capacityFrames = 10)
        block.reset(4)
        block.samples[0] = 0.9f
        block.samples[1] = 0.8f
        block.samples[2] = 0.7f
        block.samples[3] = 0.6f

        block.clear()
        assertEquals(0, block.frameCount)
        assertEquals(0.0f, block.samples[0], 0.0f)
        assertEquals(0.0f, block.samples[1], 0.0f)
        assertEquals(0.0f, block.samples[2], 0.0f)
        assertEquals(0.0f, block.samples[3], 0.0f)
    }

    @Test
    fun pcmBoundaryFloatSanitization() {
        assertEquals(0.0f, PcmBoundary.sanitizeFloat(Float.NaN), 0.0f)
        assertEquals(1.0f, PcmBoundary.sanitizeFloat(Float.POSITIVE_INFINITY), 0.0f)
        assertEquals(-1.0f, PcmBoundary.sanitizeFloat(Float.NEGATIVE_INFINITY), 0.0f)
        assertEquals(0.42f, PcmBoundary.sanitizeFloat(0.42f), 0.0001f)
    }

    @Test
    fun pcmBoundaryClamping() {
        // 16-bit
        assertEquals(Short.MAX_VALUE, PcmBoundary.clamp16FromFloat(1.5f))
        assertEquals(Short.MIN_VALUE, PcmBoundary.clamp16FromFloat(-1.5f))
        assertEquals(0.toShort(), PcmBoundary.clamp16FromFloat(Float.NaN))

        // 24-bit
        assertEquals(8388607, PcmBoundary.clamp24FromFloat(1.5f))
        assertEquals(-8388608, PcmBoundary.clamp24FromFloat(-1.5f))
        assertEquals(0, PcmBoundary.clamp24FromFloat(Float.NaN))

        // 32-bit
        assertEquals(Int.MAX_VALUE, PcmBoundary.clamp32FromFloat(1.5f))
        assertEquals(Int.MIN_VALUE, PcmBoundary.clamp32FromFloat(-1.5f))
        assertEquals(0, PcmBoundary.clamp32FromFloat(Float.NaN))
    }

    @Test
    fun pcm16DecodeEncodeRoundTrip() {
        val block = AudioBlock(channelCount = 2, capacityFrames = 16)
        val inBuf = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)

        // 4 stereo frames (8 shorts)
        inBuf.putShort(0)
        inBuf.putShort(16384)
        inBuf.putShort(-16384)
        inBuf.putShort(32767)
        inBuf.putShort(-32768)
        inBuf.putShort(100)
        inBuf.putShort(-100)
        inBuf.putShort(0)
        inBuf.flip()

        val decoded = PcmBoundary.decode(inBuf, PcmEncoding.PCM_16BIT, block)
        assertEquals(4, decoded)
        assertEquals(4, block.frameCount)
        assertEquals(0.0f, block.samples[0], 0.001f)
        assertEquals(0.5f, block.samples[1], 0.001f)
        assertEquals(-0.5f, block.samples[2], 0.001f)

        val outBuf = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        val encoded = PcmBoundary.encode(block, PcmEncoding.PCM_16BIT, outBuf)
        assertEquals(4, encoded)

        outBuf.flip()
        assertEquals(0.toShort(), outBuf.getShort())
        assertEquals(16384.toShort(), outBuf.getShort())
        assertEquals((-16384).toShort(), outBuf.getShort())
        assertEquals(32767.toShort(), outBuf.getShort())
        assertEquals((-32768).toShort(), outBuf.getShort())
    }

    @Test
    fun pcmFloatDecodeLeavesTrailingBytes() {
        val block = AudioBlock(channelCount = 2, capacityFrames = 16)
        // 1 full frame (8 bytes) + 3 dangling bytes = 11 bytes
        val inBuf = ByteBuffer.allocate(11).order(ByteOrder.LITTLE_ENDIAN)
        inBuf.putFloat(0.75f)
        inBuf.putFloat(-0.75f)
        inBuf.put(1.toByte())
        inBuf.put(2.toByte())
        inBuf.put(3.toByte())
        inBuf.flip()

        val decoded = PcmBoundary.decode(inBuf, PcmEncoding.PCM_FLOAT, block)
        assertEquals(1, decoded)
        assertEquals(3, inBuf.remaining()) // Left trailing bytes
        assertEquals(0.75f, block.samples[0], 0.0001f)
        assertEquals(-0.75f, block.samples[1], 0.0001f)
    }
}
