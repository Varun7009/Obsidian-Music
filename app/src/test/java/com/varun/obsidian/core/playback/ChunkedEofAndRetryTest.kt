package com.varun.obsidian.core.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.varun.obsidian.core.data.repository.AudioStreamRepository
import com.varun.obsidian.core.network.ObsidianDns
import com.varun.obsidian.core.sources.StreamFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.InetAddress

class ChunkedEofAndRetryTest {

    @Test
    fun chunkedDataSource_recoversFromPrematurePassthroughEofViaRangeResume() {
        val payload = ByteArray(100) { (it and 0x7F).toByte() }
        var openedTimes = 0
        var pos = 0

        val upstream = object : BaseDataSource(false) {
            override fun open(dataSpec: DataSpec): Long = error("unused")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (openedTimes == 1 && pos >= 40) return C.RESULT_END_OF_INPUT
                if (pos >= payload.size) return C.RESULT_END_OF_INPUT
                val limit = if (openedTimes == 1) minOf(length, 40 - pos) else minOf(length, payload.size - pos)
                System.arraycopy(payload, pos, buffer, offset, limit)
                pos += limit
                return limit
            }

            override fun getUri(): Uri? = null
            override fun close() = Unit
        }

        val ds = ChunkedDataSource(
            upstream = upstream,
            chunkBytes = 1024L,
            subRangeOpener = { _, startPos, _ ->
                openedTimes++
                pos = startPos.toInt()
                (payload.size - pos).toLong()
            },
        )
        val out = ByteArray(100)
        assertEquals(100L, ds.openResolved(0L, C.LENGTH_UNSET.toLong(), totalClen = null, hostLabel = "cdn.example"))

        var totalRead = 0
        while (totalRead < out.size) {
            val n = ds.read(out, totalRead, out.size - totalRead)
            if (n == C.RESULT_END_OF_INPUT) break
            totalRead += n
        }
        assertEquals(100, totalRead)
        assertEquals(2, openedTimes)
        assertArrayEquals(payload, out)
    }

    @Test
    fun chunkedDataSource_throwsExplicitIoWhenPrematureEofPersistsAfterRecovery() {
        var pos = 0
        val upstream = object : BaseDataSource(false) {
            override fun open(dataSpec: DataSpec): Long = error("unused")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (pos >= 25) return C.RESULT_END_OF_INPUT
                val n = minOf(length, 25 - pos)
                pos += n
                return n
            }

            override fun getUri(): Uri? = null
            override fun close() = Unit
        }

        val ds = ChunkedDataSource(
            upstream = upstream,
            chunkBytes = 1024L,
            subRangeOpener = { _, startPos, _ ->
                pos = startPos.toInt()
                (100 - pos).toLong()
            },
        )
        val buf = ByteArray(64)
        ds.openResolved(0L, C.LENGTH_UNSET.toLong(), totalClen = null, hostLabel = "cdn.example")
        assertEquals(25, ds.read(buf, 0, buf.size))
        assertThrows(IOException::class.java) {
            ds.read(buf, 0, buf.size)
        }
    }

    @Test
    fun chunkedDataSource_chunkedModeFallsBackToPassthroughAndTracksBytesToCleanEof() {
        val payload = ByteArray(90) { (it + 1).toByte() }
        var pos = 0
        var returnEmptyRange = false

        val upstream = object : BaseDataSource(false) {
            override fun open(dataSpec: DataSpec): Long = error("unused")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (returnEmptyRange || pos >= payload.size) return C.RESULT_END_OF_INPUT
                val n = minOf(length, payload.size - pos)
                System.arraycopy(payload, pos, buffer, offset, n)
                pos += n
                return n
            }

            override fun getUri(): Uri? = null
            override fun close() = Unit
        }

        val ds = ChunkedDataSource(
            upstream = upstream,
            chunkBytes = 32L,
            subRangeOpener = { _, startPos, len ->
                pos = startPos.toInt()
                returnEmptyRange = pos >= 32 && len != C.LENGTH_UNSET.toLong()
                (payload.size - pos).toLong()
            },
        )
        assertEquals(90L, ds.openResolved(0L, C.LENGTH_UNSET.toLong(), totalClen = payload.size.toLong(), hostLabel = "cdn.example"))
        val out = ByteArray(90)
        var total = 0
        while (total < out.size) {
            val n = ds.read(out, total, out.size - total)
            if (n == C.RESULT_END_OF_INPUT) break
            total += n
        }
        assertEquals(90, total)
        assertEquals(C.RESULT_END_OF_INPUT, ds.read(out, 0, 1))
        assertArrayEquals(payload, out)
    }

    @Test
    fun selectionHelper_rotatesAwayFromDemotedM4aCodecToOpusOrHls() {
        val m4a = AudioStreamRepository.ResolvedYouTubeStream(
            url = "https://rr2.googlevideo.com/videoplayback?itag=140&sig=new",
            format = StreamFormat(codec = "m4a", kbps = 128, isLossless = false),
        )
        val opus = AudioStreamRepository.ResolvedYouTubeStream(
            url = "https://rr2.googlevideo.com/videoplayback?itag=251&sig=new",
            format = StreamFormat(codec = "opus", kbps = 160, isLossless = false),
        )
        val hls = AudioStreamRepository.ResolvedYouTubeStream(
            url = "https://manifest.googlevideo.com/api/manifest/hls_playlist/index.m3u8",
            format = StreamFormat(codec = "m4a", kbps = 128, isLossless = false),
            isHls = true,
        )

        val selected = AudioStreamRepository.SelectionHelper.selectCandidate(
            candidates = listOf(m4a, opus, hls),
            failedUrls = emptySet(),
            demotedFormatKeys = setOf("m4a"),
        )
        assertEquals(opus, selected)
    }

    @Test
    fun retryBudgetResetsOnlyAfterSustainedPlayback() {
        val state = StreamRetryState()
        repeat(3) {
            assertEquals(it + 1, state.onError("track").attempt)
            state.onPlaybackStable(playingMs = 900L)
        }
        assertFalse(state.onError("track").shouldRetry)
        state.onPlaybackStable(playingMs = 12_000L)
        assertEquals(1, state.onError("track").attempt)
    }

    @Test
    fun streamRetryState_doesNotResetToAttempt1OnRepeatedExhaustedErrors_andForcesFreshOnEof() {
        val state = StreamRetryState(maxRetries = 3)

        val d1 = state.onError("pnJriqNxpcc", forceFreshOnError = true)
        assertTrue(d1.shouldRetry)
        assertEquals(1, d1.attempt)
        assertTrue(d1.forceFresh)

        val d2 = state.onError("pnJriqNxpcc", forceFreshOnError = true)
        assertEquals(2, d2.attempt)
        assertTrue(d2.forceFresh)

        val d3 = state.onError("pnJriqNxpcc", forceFreshOnError = true)
        assertEquals(3, d3.attempt)
        assertTrue(d3.shouldRetry)

        val d4 = state.onError("pnJriqNxpcc", forceFreshOnError = true)
        assertFalse(d4.shouldRetry)
        assertTrue(d4.justExhausted)
        assertTrue(state.isExhausted("pnJriqNxpcc"))

        // Duplicate error / same-track re-set does NOT reset counter back to attempt 1
        state.onTrackChanged("pnJriqNxpcc")
        val d5 = state.onError("pnJriqNxpcc", forceFreshOnError = false)
        assertFalse(d5.shouldRetry)
        assertFalse(d5.justExhausted)

        // Explicit user retry allows a fresh cycle and forces forceFresh=true on attempt 1
        state.onUserPlayRequested("pnJriqNxpcc")
        val manual = state.onError("pnJriqNxpcc", forceFreshOnError = false)
        assertTrue(manual.shouldRetry)
        assertEquals(1, manual.attempt)
        assertTrue(manual.forceFresh)
    }

    @Test
    fun eofThrowableAndAudioPathHelpers_detectNestedEofAndAvoidMinusOneMetadata() {
        val nested = IllegalStateException("playback", IOException("extract", EOFException()))
        assertTrue(isEofThrowable(nested))
        assertFalse(isEofThrowable(IOException("timeout")))

        assertEquals("16", formatAudioBitsLabel(C.ENCODING_PCM_16BIT, null))
        assertEquals("encoded", formatAudioBitsLabel(C.ENCODING_INVALID, null))
        assertEquals("128000", resolveAudioBitrateBps(-1, -1, 128))
        assertEquals("unknown", resolveAudioBitrateBps(-1, -1, null))
    }

    @Test
    fun malformedContainerFallback_detectsAlternativeBeforeClearingAndForcesFreshOnRetry() {
        val mediaId = "kr0fr6RCLDo"
        StreamContainer.clear(mediaId)
        StreamContainer.recordAlternative(mediaId, true)
        assertTrue(PlaybackFallback.isAlternative("youtube://$mediaId", mediaId))

        val retryState = StreamRetryState(maxRetries = 3)
        val decision = retryState.onError(mediaId, forceFreshOnError = true)
        assertTrue(decision.shouldRetry)
        assertEquals(1, decision.attempt)
        assertTrue(decision.forceFresh)

        StreamContainer.clear(mediaId)
        assertFalse(PlaybackFallback.isAlternative("youtube://$mediaId", mediaId))
    }

    @Test
    fun obsidianDns_prefersIpv4BeforeIpv6AndRetainsIpv6Fallback() {
        val v6 = InetAddress.getByAddress(
            "rr2.googlevideo.com",
            byteArrayOf(0x24, 0x05, 0x02, 0x00, 0x16, 0x30, 0x0b, 0xbc.toByte(), 0, 0, 0, 0, 0, 0, 0, 0x0d),
        )
        val v4 = InetAddress.getByAddress("rr2.googlevideo.com", byteArrayOf(142.toByte(), 250.toByte(), 182.toByte(), 10))
        assertEquals(listOf(v4, v6), ObsidianDns.orderAddresses(listOf(v6, v4)))
        assertEquals(listOf(v6), ObsidianDns.orderAddresses(listOf(v6)))
    }

    @Test
    fun chunkedDataSource_failsFastOnWrappedCancellationAndHttp403() {
        var openAttempts = 0
        val cancelledUpstream = object : BaseDataSource(false) {
            override fun open(dataSpec: DataSpec): Long = error("unused")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = 0
            override fun getUri(): Uri? = null
            override fun close() = Unit
        }
        val cancelledDs = ChunkedDataSource(
            upstream = cancelledUpstream,
            chunkBytes = 32L,
            subRangeOpener = { _, _, _ ->
                openAttempts++
                throw IOException("wrapped cancel", InterruptedIOException("canceled"))
            },
        )
        assertThrows(IOException::class.java) {
            cancelledDs.openResolved(0L, C.LENGTH_UNSET.toLong(), totalClen = 128L, hostLabel = "cdn.example")
        }
        assertEquals(1, openAttempts)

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
        val err503 = HttpDataSource.InvalidResponseCodeException(
            503,
            "Service Unavailable",
            null,
            emptyMap(),
            spec,
            ByteArray(0),
        )
        for (status in listOf(400, 401, 403, 404, 410, 429, 500, 502, 503, 504)) {
            val error = HttpDataSource.InvalidResponseCodeException(
                status, "Rejected", null, mapOf("Retry-After" to listOf("120")), spec, ByteArray(0),
            )
            assertTrue(shouldSkipPassthroughFallback(status))
            if (status == 429 || status >= 500) {
                assertTrue(retryAfterDelayMsOf(error) >= 120_000L)
                assertFalse(StreamRetryState().onError("row", httpStatus = status, retryAfterMs = retryAfterDelayMsOf(error)).shouldRetry)
            } else {
                assertTrue(isNonRetryableHttpStatus(status))
                val state = StreamRetryState()
                assertEquals(status != 401, state.onError("row", httpStatus = status).shouldRetry)
                assertFalse(state.onError("row", httpStatus = status).shouldRetry)
            }
        }
        assertEquals(403, httpResponseCodeOf(IOException("wrapped", err403)))
        assertTrue(isNonRetryableHttpStatus(403))
        assertFalse(isNonRetryableHttpStatus(503))
        assertTrue(shouldForceFreshOnPlaybackError(err403))
        assertTrue(shouldForceFreshOnPlaybackError(err503))
        assertTrue(shouldForceFreshOnPlaybackError(IOException("outer", ConnectException("IPv6 down"))))
        assertTrue(isContainerCorruptionErrorCode(androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED))
        assertTrue(isContainerCorruptionErrorCode(androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED))
        assertFalse(isContainerCorruptionErrorCode(androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))

        var httpOpenAttempts = 0
        val httpUpstream = object : BaseDataSource(false) {
            override fun open(dataSpec: DataSpec): Long = error("unused")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = 0
            override fun getUri(): Uri? = null
            override fun close() = Unit
        }
        val httpDs = ChunkedDataSource(
            upstream = httpUpstream,
            chunkBytes = 32L,
            subRangeOpener = { _, _, _ ->
                httpOpenAttempts++
                throw err403
            },
        )
        assertThrows(HttpDataSource.InvalidResponseCodeException::class.java) {
            httpDs.openResolved(0L, C.LENGTH_UNSET.toLong(), totalClen = 128L, hostLabel = "cdn.example")
        }
        assertEquals(1, httpOpenAttempts)

        var readOpens = 0
        val rejectedRead = ChunkedDataSource(
            upstream = object : BaseDataSource(false) {
                override fun open(dataSpec: DataSpec): Long = error("unused")
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int = throw err403
                override fun getUri(): Uri? = null
                override fun close() = Unit
            },
            chunkBytes = 32L,
            subRangeOpener = { _, _, len -> readOpens++; len }
        )
        rejectedRead.openResolved(0L, C.LENGTH_UNSET.toLong(), totalClen = 128L, hostLabel = "cdn.example")
        assertThrows(HttpDataSource.InvalidResponseCodeException::class.java) {
            rejectedRead.read(ByteArray(8), 0, 8)
        }
        assertEquals(1, readOpens)
    }

    @Test
    fun chunkedDataSource_skipsPassthroughFallbackOn503AfterBoundedRangeAttempts_andHotSwapBudgetScales() {
        assertTrue(shouldSkipPassthroughFallback(503))
        assertTrue(shouldSkipPassthroughFallback(429))
        assertTrue(shouldSkipPassthroughFallback(403))
        assertFalse(shouldSkipPassthroughFallback(416))
        assertFalse(shouldSkipPassthroughFallback(null))

        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = unsafeField.get(null)
        val spec = unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, DataSpec::class.java) as DataSpec
        val err503 = HttpDataSource.InvalidResponseCodeException(
            503,
            "Service Unavailable",
            null,
            emptyMap(),
            spec,
            ByteArray(0),
        )

        var open503Attempts = 0
        val upstream503 = object : BaseDataSource(false) {
            override fun open(dataSpec: DataSpec): Long = error("unused")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = 0
            override fun getUri(): Uri? = null
            override fun close() = Unit
        }
        val ds503 = ChunkedDataSource(
            upstream = upstream503,
            chunkBytes = 32L,
            subRangeOpener = { _, _, _ ->
                open503Attempts++
                throw err503
            },
        )
        assertThrows(HttpDataSource.InvalidResponseCodeException::class.java) {
            ds503.openResolved(0L, C.LENGTH_UNSET.toLong(), totalClen = 128L, hostLabel = "addon.example")
        }
        // Only the 2 chunk attempts run; must NOT make a 3rd openPassthroughFromPosition() hit on 503.
        assertEquals(2, open503Attempts)

        assertEquals(28_000L, CrossfadeEngine.hotSwapAuditionTimeoutMs(durationMs = 180_000L, currentPosMs = 30_000L))
        assertEquals(28_000L, CrossfadeEngine.hotSwapAuditionTimeoutMs(durationMs = -1L, currentPosMs = 0L))
        assertEquals(18_000L, CrossfadeEngine.hotSwapAuditionTimeoutMs(durationMs = 60_000L, currentPosMs = 25_000L))
        assertEquals(10_000L, CrossfadeEngine.hotSwapAuditionTimeoutMs(durationMs = 30_000L, currentPosMs = 5_000L))
        assertEquals(7_000L, CrossfadeEngine.hotSwapAuditionTimeoutMs(durationMs = 20_000L, currentPosMs = 6_000L))
        assertEquals(4_000L, CrossfadeEngine.hotSwapAuditionTimeoutMs(durationMs = 20_000L, currentPosMs = 11_000L))
    }

    @Test
    fun chunkedDataSource_recoversMultipleMidStreamTimeoutsAcrossPassthroughProgress() {
        assertFalse(isStreamCancellation(java.net.SocketTimeoutException("Read timed out")))
        assertFalse(isStreamCancellation(InterruptedIOException("timeout")))
        assertTrue(isStreamCancellation(InterruptedIOException("canceled")))

        val payload = ByteArray(120) { (it and 0x7F).toByte() }
        var openedTimes = 0
        var pos = 0

        val upstream = object : BaseDataSource(false) {
            override fun open(dataSpec: DataSpec): Long = error("unused")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (openedTimes == 1 && pos >= 35) throw java.net.SocketTimeoutException("Read timed out")
                if (openedTimes == 2 && pos >= 75) throw InterruptedIOException("timeout")
                if (pos >= payload.size) return C.RESULT_END_OF_INPUT
                val limit = when (openedTimes) {
                    1 -> minOf(length, 35 - pos)
                    2 -> minOf(length, 75 - pos)
                    else -> minOf(length, payload.size - pos)
                }
                System.arraycopy(payload, pos, buffer, offset, limit)
                pos += limit
                return limit
            }

            override fun getUri(): Uri? = null
            override fun close() = Unit
        }

        val ds = ChunkedDataSource(
            upstream = upstream,
            chunkBytes = 1024L,
            subRangeOpener = { _, startPos, _ ->
                openedTimes++
                pos = startPos.toInt()
                (payload.size - pos).toLong()
            },
        )
        val out = ByteArray(120)
        assertEquals(120L, ds.openResolved(0L, C.LENGTH_UNSET.toLong(), totalClen = null, hostLabel = "heroku.example"))
        var totalRead = 0
        while (totalRead < out.size) {
            val n = ds.read(out, totalRead, out.size - totalRead)
            if (n == C.RESULT_END_OF_INPUT) break
            totalRead += n
        }
        assertEquals(120, totalRead)
        assertEquals(3, openedTimes)
        assertArrayEquals(payload, out)
    }

    @Test
    fun chunkedDataSource_passthrough503HonorsRetryAfterAndAvoidsHostCooldownWhenRecovered() {
        val resolver = com.varun.obsidian.core.sources.SourceResolver
        resolver.clearCooldownsForTest()

        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = unsafeField.get(null)
        val spec = unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, DataSpec::class.java) as DataSpec

        val errBusy5s = HttpDataSource.InvalidResponseCodeException(
            503,
            "Service Unavailable",
            null,
            mapOf("Retry-After" to listOf("5")),
            spec,
            ByteArray(0),
        )
        val errBusy3sLowercase = HttpDataSource.InvalidResponseCodeException(
            503,
            "Service Unavailable",
            null,
            mapOf("retry-after" to listOf("3")),
            spec,
            ByteArray(0),
        )

        val sleptMs = mutableListOf<Long>()
        var attempts = 0
        val upstream = object : BaseDataSource(false) {
            override fun open(dataSpec: DataSpec): Long = error("unused")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
            override fun getUri(): Uri? = null
            override fun close() = Unit
        }
        val ds = ChunkedDataSource(
            upstream = upstream,
            chunkBytes = 1024L,
            subRangeOpener = { _, _, _ ->
                attempts++
                when (attempts) {
                    1 -> throw errBusy5s
                    2 -> throw errBusy3sLowercase
                    else -> 44_574_705L
                }
            },
            sleepFn = { sleptMs += it },
        )

        val testUrl = "https://worker-test.addon.example/abc/api/download/xyz/song.flac"
        val opened = ds.openResolved(
            startPos = 0L,
            requestedLength = C.LENGTH_UNSET.toLong(),
            totalClen = null,
            hostLabel = "worker-test.addon.example",
            initialSpec = spec,
            sourceUrl = testUrl,
        )

        assertEquals(44_574_705L, opened)
        assertEquals(3, attempts)
        assertEquals(listOf(5_250L, 3_250L), sleptMs)
        assertFalse(resolver.isStreamUrlOrHostCooledDown(testUrl))

        // Exhausted 503s MUST still trigger SourceResolver cooldown and rethrow after 3 attempts
        var exhaustedAttempts = 0
        val exhaustedSleeps = mutableListOf<Long>()
        val deadDs = ChunkedDataSource(
            upstream = upstream,
            chunkBytes = 1024L,
            subRangeOpener = { _, _, _ ->
                exhaustedAttempts++
                throw errBusy3sLowercase
            },
            sleepFn = { exhaustedSleeps += it },
        )
        assertThrows(HttpDataSource.InvalidResponseCodeException::class.java) {
            deadDs.openResolved(
                startPos = 0L,
                requestedLength = C.LENGTH_UNSET.toLong(),
                totalClen = null,
                hostLabel = "worker-test.addon.example",
                initialSpec = spec,
                sourceUrl = testUrl,
            )
        }
        assertEquals(3, exhaustedAttempts)
        assertEquals(listOf(3_250L, 3_250L), exhaustedSleeps)
        assertTrue(resolver.isStreamUrlOrHostCooledDown(testUrl))
        resolver.clearCooldownsForTest()
    }

    @Test
    fun chunkedDataSource_midStreamPassthroughRecoveryRetriesOn503BusySlot() {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = unsafeField.get(null)
        val spec = unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, DataSpec::class.java) as DataSpec

        val errBusy3s = HttpDataSource.InvalidResponseCodeException(
            503,
            "Service Unavailable",
            null,
            mapOf("retry-after" to listOf("3")),
            spec,
            ByteArray(0),
        )

        val payload = ByteArray(100) { (it and 0x7F).toByte() }
        var openAttempts = 0
        var pos = 0
        val sleptMs = mutableListOf<Long>()

        val upstream = object : BaseDataSource(false) {
            override fun open(dataSpec: DataSpec): Long = error("unused")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (openAttempts == 1 && pos >= 40) throw java.net.SocketTimeoutException("Read timed out")
                if (pos >= payload.size) return C.RESULT_END_OF_INPUT
                val limit = if (openAttempts == 1) minOf(length, 40 - pos) else minOf(length, payload.size - pos)
                System.arraycopy(payload, pos, buffer, offset, limit)
                pos += limit
                return limit
            }

            override fun getUri(): Uri? = null
            override fun close() = Unit
        }

        val ds = ChunkedDataSource(
            upstream = upstream,
            chunkBytes = 1024L,
            subRangeOpener = { _, startPos, _ ->
                openAttempts++
                if (openAttempts == 2) throw errBusy3s
                pos = startPos.toInt()
                (payload.size - pos).toLong()
            },
            sleepFn = { sleptMs += it },
        )

        val out = ByteArray(100)
        assertEquals(100L, ds.openResolved(0L, C.LENGTH_UNSET.toLong(), totalClen = null, hostLabel = "addon.example"))
        var totalRead = 0
        while (totalRead < out.size) {
            val n = ds.read(out, totalRead, out.size - totalRead)
            if (n == C.RESULT_END_OF_INPUT) break
            totalRead += n
        }
        assertEquals(100, totalRead)
        assertEquals(3, openAttempts)
        assertEquals(listOf(3_250L), sleptMs)
        assertArrayEquals(payload, out)
    }
}
