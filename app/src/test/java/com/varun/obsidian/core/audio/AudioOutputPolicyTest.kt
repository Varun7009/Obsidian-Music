package com.varun.obsidian.core.audio

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioOutputPolicyTest {

    @Test
    fun floatRequiresPreferredUsbRouteAndAdvertisedSupport() {
        assertTrue(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                isPreferredUsbRoute = true,
                advertisesPcmFloat = true,
            ),
        )
    }

    @Test
    fun floatFallsBackOnSpeakerEvenWhenRequested() {
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                isPreferredUsbRoute = false,
                advertisesPcmFloat = true,
            ),
        )
    }

    @Test
    fun floatFallsBackWhenUsbDoesNotAdvertiseIt() {
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                isPreferredUsbRoute = true,
                advertisesPcmFloat = false,
            ),
        )
    }

    @Test
    fun pcm16NeverRequestsFloat() {
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.PCM_16,
                isPreferredUsbRoute = true,
                advertisesPcmFloat = true,
            ),
        )
    }

    @Test
    fun routeAwarePhoneIsAlwaysCappedAt16Bit() {
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.PHONE,
                advertisesPcmFloat = true,
            ),
        )
    }

    @Test
    fun routeAwareUsbAllowsFloatWhenAdvertised() {
        assertTrue(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.USB,
                advertisesPcmFloat = true,
            ),
        )
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.USB,
                advertisesPcmFloat = false,
            ),
        )
    }

    @Test
    fun routeAwareBluetoothAllowsFloatOnlyWhenAdvertised() {
        assertTrue(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.BLUETOOTH,
                advertisesPcmFloat = true,
            ),
        )
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.BLUETOOTH,
                advertisesPcmFloat = false,
            ),
        )
    }

    @Test
    fun routeAwarePcm16AlwaysReturnsFalse() {
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.PCM_16,
                routeKind = AudioRouting.Kind.BLUETOOTH,
                advertisesPcmFloat = true,
            ),
        )
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.PCM_16,
                routeKind = AudioRouting.Kind.USB,
                advertisesPcmFloat = true,
            ),
        )
    }

    @Test
    fun samsungVendorFlacDecoderIsBlockedForFloatOutput() {
        assertTrue(AudioOutputPolicy.isUnsafeFloatFlacDecoder("c2.sec.flac.decoder"))
        assertTrue(AudioOutputPolicy.isUnsafeFloatFlacDecoder("OMX.SEC.FLAC.Decoder"))
        assertFalse(AudioOutputPolicy.isUnsafeFloatFlacDecoder("c2.android.flac.decoder"))
    }

    @Test
    fun bitPerfectEncodingPreserves16BitAndPicksNative24BitOnUsb() {
        assertEquals(
            PcmEncoding.PCM_16BIT,
            AudioOutputPolicy.resolveBitPerfectEncoding(
                inputEncoding = PcmEncoding.PCM_16BIT,
                routeKind = AudioRouting.Kind.USB,
                routeSupports24Bit = true,
                routeSupportsFloat = true,
            ),
        )
        assertEquals(
            PcmEncoding.PCM_24BIT_PACKED,
            AudioOutputPolicy.resolveBitPerfectEncoding(
                inputEncoding = PcmEncoding.PCM_24BIT_PACKED,
                routeKind = AudioRouting.Kind.USB,
                routeSupports24Bit = true,
                routeSupportsFloat = true,
            ),
        )
        assertEquals(
            PcmEncoding.PCM_FLOAT,
            AudioOutputPolicy.resolveBitPerfectEncoding(
                inputEncoding = PcmEncoding.PCM_24BIT_PACKED,
                routeKind = AudioRouting.Kind.USB,
                routeSupports24Bit = false,
                routeSupportsFloat = true,
            ),
        )
        assertEquals(
            PcmEncoding.PCM_16BIT,
            AudioOutputPolicy.resolveBitPerfectEncoding(
                inputEncoding = PcmEncoding.PCM_24BIT_PACKED,
                routeKind = AudioRouting.Kind.PHONE,
                routeSupports24Bit = true,
                routeSupportsFloat = true,
            ),
        )
    }

    @Test
    fun selectBestBitPerfectMixerFormatPrioritizesExactRateChannelAndEncoding() {
        val stereoMask = 0xC // 2 channels
        val candidates = listOf(
            AudioOutputPolicy.MixerCandidate(index = 0, encoding = C.ENCODING_PCM_16BIT, sampleRate = 48_000, channelMask = stereoMask, isBitPerfect = true),
            AudioOutputPolicy.MixerCandidate(index = 1, encoding = C.ENCODING_PCM_24BIT, sampleRate = 96_000, channelMask = stereoMask, isBitPerfect = true),
            AudioOutputPolicy.MixerCandidate(index = 2, encoding = C.ENCODING_PCM_16BIT, sampleRate = 96_000, channelMask = stereoMask, isBitPerfect = false),
            AudioOutputPolicy.MixerCandidate(index = 3, encoding = C.ENCODING_PCM_24BIT, sampleRate = 44_100, channelMask = stereoMask, isBitPerfect = true),
            AudioOutputPolicy.MixerCandidate(index = 4, encoding = C.ENCODING_PCM_16BIT, sampleRate = 44_100, channelMask = stereoMask, isBitPerfect = true),
        )

        val chosen16 = AudioOutputPolicy.selectBestBitPerfectMixerFormat(
            candidates = candidates,
            targetSampleRate = 44_100,
            targetMedia3Encoding = C.ENCODING_PCM_16BIT,
            targetChannelCount = 2,
        )
        assertEquals(4, chosen16?.index)

        val chosen24 = AudioOutputPolicy.selectBestBitPerfectMixerFormat(
            candidates = candidates,
            targetSampleRate = 96_000,
            targetMedia3Encoding = C.ENCODING_PCM_24BIT,
            targetChannelCount = 2,
        )
        assertEquals(1, chosen24?.index)

        assertNull(
            AudioOutputPolicy.selectBestBitPerfectMixerFormat(
                candidates = candidates,
                targetSampleRate = 192_000,
                targetMedia3Encoding = C.ENCODING_PCM_24BIT,
                targetChannelCount = 2,
            ),
        )
    }
}
