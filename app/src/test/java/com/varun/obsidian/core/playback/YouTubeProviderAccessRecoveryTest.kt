package com.varun.obsidian.core.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.varun.obsidian.core.sources.ObsidianPoTokenBridge
import com.varun.obsidian.core.sources.StreamHealthProber
import com.varun.obsidian.core.sources.YouTubeInnertubeResolver
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeProviderAccessRecoveryTest {

    @Test
    fun clientHeadersForStreamUrl_attachesOriginAndRefererForWebClientsOnly() {
        val webRemixHeaders = YouTubeInnertubeResolver.clientHeadersForStreamUrl(
            "https://rr2.googlevideo.com/videoplayback?itag=251&c=WEB_REMIX&clen=4096"
        )
        assertTrue(webRemixHeaders["User-Agent"].orEmpty().contains("Chrome/"))
        assertEquals("https://music.youtube.com", webRemixHeaders["Origin"])
        assertEquals("https://music.youtube.com/", webRemixHeaders["Referer"])

        val webHeaders = YouTubeInnertubeResolver.clientHeadersForStreamUrl(
            "https://rr2.googlevideo.com/videoplayback?itag=251&c=WEB&clen=4096"
        )
        assertEquals("https://www.youtube.com", webHeaders["Origin"])
        assertEquals("https://www.youtube.com/", webHeaders["Referer"])

        val tvHeaders = YouTubeInnertubeResolver.clientHeadersForStreamUrl(
            "https://rr2.googlevideo.com/videoplayback?itag=140&c=TVHTML5&clen=4096"
        )
        assertEquals("https://www.youtube.com", tvHeaders["Origin"])
        assertEquals("https://www.youtube.com/", tvHeaders["Referer"])

        val iosHeaders = YouTubeInnertubeResolver.clientHeadersForStreamUrl(
            "https://rr2.googlevideo.com/videoplayback?itag=140&c=IOS&clen=4096"
        )
        assertTrue(iosHeaders["User-Agent"].orEmpty().contains("com.google.ios.youtube"))
        assertNull(iosHeaders["Origin"])
        assertNull(iosHeaders["Referer"])

        val unknownYoutubeHeaders = YouTubeInnertubeResolver.clientHeadersForStreamUrl(
            "https://rr2.googlevideo.com/videoplayback?itag=140&clen=4096"
        )
        assertTrue(unknownYoutubeHeaders["User-Agent"].orEmpty().contains("com.google.ios.youtube"))

        assertTrue(
            YouTubeInnertubeResolver.clientHeadersForStreamUrl("https://cdn.example.org/track.flac").isEmpty()
        )
    }

    @Test
    fun mergeHeadersForProbe_preservesOriginAndRefererWhenExplicitHasOnlyUserAgent() {
        val url = "https://rr5.googlevideo.com/videoplayback?itag=251&c=WEB_REMIX&clen=4096"
        val merged = StreamHealthProber.mergeHeadersForProbe(
            url = url,
            explicitHeaders = mapOf("user-agent" to "CustomUA/1.0"),
        )
        assertEquals("CustomUA/1.0", merged["user-agent"])
        assertFalse(merged.containsKey("User-Agent"))
        assertEquals("https://music.youtube.com", merged["Origin"])
        assertEquals("https://music.youtube.com/", merged["Referer"])
    }

    @Test
    fun maxRangeBytesForStreamUrl_capsWebClientsAndLeavesNativeUncapped() {
        val tenMb = 10L * 1024L * 1024L
        assertEquals(
            tenMb,
            YouTubeInnertubeResolver.maxRangeBytesForStreamUrl("https://rr1.googlevideo.com/videoplayback?c=WEB_REMIX")
        )
        assertEquals(
            tenMb,
            YouTubeInnertubeResolver.maxRangeBytesForStreamUrl("https://rr1.googlevideo.com/videoplayback?c=TVHTML5")
        )
        assertEquals(
            Long.MAX_VALUE,
            YouTubeInnertubeResolver.maxRangeBytesForStreamUrl("https://rr1.googlevideo.com/videoplayback?c=ANDROID_VR")
        )
    }

    @Test
    fun trackClientExclusion_marksAndDetectsUntriedClients() {
        val trackId = "dQw4w9WgXcQ"
        YouTubeInnertubeResolver.onSessionChanged()
        assertTrue(YouTubeInnertubeResolver.hasUntriedClients(trackId))

        YouTubeInnertubeResolver.excludeClientForTrack(trackId, "ANDROID_VR")
        assertTrue(YouTubeInnertubeResolver.hasUntriedClients(trackId))

        listOf("IOS", "ANDROID_MUSIC", "WEB_REMIX", "TVHTML5", "ANDROID", "VISIONOS", "WEB").forEach {
            YouTubeInnertubeResolver.excludeClientForTrack(trackId, it)
        }
        assertFalse(YouTubeInnertubeResolver.hasUntriedClients(trackId))

        YouTubeInnertubeResolver.onSessionChanged()
        assertTrue(YouTubeInnertubeResolver.hasUntriedClients(trackId))
    }

    @Test
    fun streamRetryState_rotatesOn403WhenUntriedClientsExistAndRespectsDefaultLimit() {
        val defaultState = StreamRetryState(maxRetries = 3)
        assertTrue(defaultState.onError("vid1", httpStatus = 403).shouldRetry)
        assertFalse(defaultState.onError("vid1", httpStatus = 403).shouldRetry)

        val rotatingState = StreamRetryState(maxRetries = 3)
        assertTrue(rotatingState.onError("vid2", httpStatus = 403, allowClientRotation = true).shouldRetry)
        assertTrue(rotatingState.onError("vid2", httpStatus = 403, allowClientRotation = true).shouldRetry)
        assertTrue(rotatingState.onError("vid2", httpStatus = 403, allowClientRotation = true).shouldRetry)
        assertFalse(rotatingState.onError("vid2", httpStatus = 403, allowClientRotation = true).shouldRetry)
    }

    @Test
    fun chunkedDataSource_reports403AndCapsRangeWindowViaProvider() {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = unsafeField.get(null)
        val spec = unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, DataSpec::class.java) as DataSpec

        val err403 = HttpDataSource.InvalidResponseCodeException(
            403,
            "Forbidden",
            null,
            emptyMap(),
            spec,
            ByteArray(0),
        )

        val refusedEvents = mutableListOf<Pair<String, Int>>()
        val requestedLengths = mutableListOf<Long>()
        val upstream = object : BaseDataSource(false) {
            override fun open(dataSpec: DataSpec): Long = error("unused")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = 0
            override fun getUri(): Uri? = null
            override fun close() = Unit
        }
        val ds = ChunkedDataSource(
            upstream = upstream,
            chunkBytes = 1024L,
            subRangeOpener = { _, _, len ->
                requestedLengths += len
                throw err403
            },
            maxRangeBytesProvider = { 256L },
            onStreamRefused = { url, code -> refusedEvents += url to code },
        )

        val cdnUrl = "https://rr2.googlevideo.com/videoplayback?c=WEB_REMIX&clen=4096"
        assertThrows(HttpDataSource.InvalidResponseCodeException::class.java) {
            ds.openResolved(
                startPos = 0L,
                requestedLength = C.LENGTH_UNSET.toLong(),
                totalClen = 4096L,
                hostLabel = "rr2.googlevideo.com",
                initialSpec = spec,
                sourceUrl = cdnUrl,
            )
        }
        assertEquals(listOf(256L), requestedLengths)
        assertEquals(listOf(cdnUrl to 403), refusedEvents)
    }

    @Test
    fun poTokenProtocolHelpers_descrambleAndEncodeWebSafeBase64() {
        val rawChallenge = """[["msg1",["var a=1;"],null,"hash1","prog1","bgGlobal",0,"exp1"]]"""
        val parsed = org.json.JSONObject(ObsidianPoTokenBridge.parseChallengePayload(rawChallenge))
        assertEquals("msg1", parsed.getString("messageId"))
        assertEquals("prog1", parsed.getString("program"))
        assertEquals("bgGlobal", parsed.getString("globalName"))
        assertEquals("var a=1;", parsed.getJSONObject("interpreter").getString("safeScript"))

        // Verify descrambling (+97 shift)
        val plain = """["msg2",["code"],null,"h2","p2","g2",0,"e2"]"""
        val scrambledBytes = plain.toByteArray(Charsets.UTF_8).map { (it - 97).toByte() }.toByteArray()
        val scrambledB64 = scrambledBytes.toByteString().base64().replace('+', '-').replace('/', '_')
        val descrambled = ObsidianPoTokenBridge.descrambleChallenge(scrambledB64)
        assertEquals(plain, descrambled)

        val u8Csv = "255,254,0,65"
        val encoded = ObsidianPoTokenBridge.encodePoTokenBytes(u8Csv)
        assertFalse(encoded.contains('+'))
        assertFalse(encoded.contains('/'))
    }
}
