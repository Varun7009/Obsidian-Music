package com.varun.obsidian.features.discovery

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class DiscoveryStreamEngineTest {

    @Suppress("UNCHECKED_CAST")
    private fun allocateDummyDataSpec(): DataSpec {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val f = unsafeClass.getDeclaredField("theUnsafe")
        f.isAccessible = true
        val unsafe = f.get(null)
        return unsafeClass.getMethod("allocateInstance", Class::class.java)
            .invoke(unsafe, DataSpec::class.java) as DataSpec
    }

    @Test
    fun previewCapDropsLimitAfterHttpRefusal() {
        assertEquals(160, DiscoveryStreamEngine.previewCapForAttempt(attempt = 0, low = false, hadHttpRefusal = false))
        assertEquals(96, DiscoveryStreamEngine.previewCapForAttempt(attempt = 0, low = true, hadHttpRefusal = false))
        assertEquals(96, DiscoveryStreamEngine.previewCapForAttempt(attempt = 1, low = true, hadHttpRefusal = false))
        assertNull(DiscoveryStreamEngine.previewCapForAttempt(attempt = 1, low = false, hadHttpRefusal = true))
        assertNull(DiscoveryStreamEngine.previewCapForAttempt(attempt = 2, low = true, hadHttpRefusal = true))
    }

    @Test
    fun shouldAbortImmediatelyOnlyOnRefusalsAndRateLimits() {
        assertTrue(DiscoveryStreamEngine.shouldAbortImmediately(403))
        assertTrue(DiscoveryStreamEngine.shouldAbortImmediately(404))
        assertTrue(DiscoveryStreamEngine.shouldAbortImmediately(410))
        assertTrue(DiscoveryStreamEngine.shouldAbortImmediately(429))
        assertFalse(DiscoveryStreamEngine.shouldAbortImmediately(500))
        assertFalse(DiscoveryStreamEngine.shouldAbortImmediately(503))
        assertFalse(DiscoveryStreamEngine.shouldAbortImmediately(null))
    }

    @Test
    fun rangeDataSourceFailsFastAndReports403Once() {
        var refusedUrl: String? = null
        var refusedCode = -1
        var openCalls = 0
        val url = "https://rr1.googlevideo.com/videoplayback?itag=251&clen=2000000"

        val fakeUpstream = object : BaseDataSource(false) {
            override fun open(dataSpec: DataSpec): Long = error("unused")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
            override fun getUri(): Uri? = null
            override fun close() = Unit
        }

        val ds = DiscoveryStreamEngine.DiscoveryRangeDataSource(
            upstream = fakeUpstream,
            chunkBytes = 512L * 1024L,
            maxRangeBytesProvider = { Long.MAX_VALUE },
            onHttpRefused = { u, code ->
                refusedUrl = u
                refusedCode = code
            },
            subRangeOpener = { _, _, _ ->
                openCalls++
                throw HttpDataSource.InvalidResponseCodeException(
                    403,
                    "Forbidden",
                    IOException("403"),
                    emptyMap(),
                    allocateDummyDataSpec(),
                    ByteArray(0),
                )
            },
        )

        try {
            ds.openResolved(
                url = url,
                host = "rr1.googlevideo.com",
                startPos = 1050000L,
                requestedLength = 65536L,
                totalClen = 2000000L,
            )
            fail("Expected InvalidResponseCodeException")
        } catch (expected: HttpDataSource.InvalidResponseCodeException) {
            assertEquals(403, expected.responseCode)
        } finally {
            ds.close()
        }

        assertEquals(1, openCalls)
        assertEquals(url, refusedUrl)
        assertEquals(403, refusedCode)
    }

    @Test
    fun rangeDataSourceStreamsMultipleChunksCleanly() {
        val fullPayload = ByteArray(10) { it.toByte() }
        val url = "https://rr1.googlevideo.com/videoplayback?itag=251&clen=10"
        val requestedRanges = mutableListOf<Pair<Long, Long>>()
        var pos = 0
        var rem = 0

        val fakeUpstream = object : BaseDataSource(false) {
            override fun open(dataSpec: DataSpec): Long = error("unused")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (rem <= 0) return C.RESULT_END_OF_INPUT
                val n = minOf(length, rem)
                System.arraycopy(fullPayload, pos, buffer, offset, n)
                pos += n
                rem -= n
                return n
            }
            override fun getUri(): Uri? = null
            override fun close() = Unit
        }

        val ds = DiscoveryStreamEngine.DiscoveryRangeDataSource(
            upstream = fakeUpstream,
            chunkBytes = 4L,
            maxRangeBytesProvider = { Long.MAX_VALUE },
            onHttpRefused = { _, _ -> fail("Unexpected refusal") },
            subRangeOpener = { _, start, len ->
                pos = start.toInt()
                rem = minOf(len.toInt(), fullPayload.size - pos)
                requestedRanges += start to len
                rem.toLong()
            },
        )

        val out = ByteArray(10)
        var total = 0
        try {
            ds.openResolved(
                url = url,
                host = "rr1.googlevideo.com",
                startPos = 0L,
                requestedLength = 10L,
                totalClen = 10L,
            )
            while (total < out.size) {
                val n = ds.read(out, total, out.size - total)
                if (n == C.RESULT_END_OF_INPUT) break
                total += n
            }
        } finally {
            ds.close()
        }

        assertEquals(10, total)
        assertArrayEquals(fullPayload, out)
        assertEquals(listOf(0L to 4L, 4L to 4L, 8L to 2L), requestedRanges)
    }
}
