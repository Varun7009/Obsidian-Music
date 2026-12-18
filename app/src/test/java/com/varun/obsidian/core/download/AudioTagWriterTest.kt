package com.varun.obsidian.core.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets

class AudioTagWriterTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private val sampleMetadata = DownloadTrackMetadata(
        title = "Midnight City",
        artist = "M83",
        album = "Hurry Up, We're Dreaming",
        albumArtist = "M83",
        trackNumber = 1,
        totalTracks = 12,
        discNumber = 1,
        totalDiscs = 2,
        genre = "Electronic",
        year = "2011-10-18",
        composer = "Anthony Gonzalez",
        lyrics = "Waiting in a car",
    )

    private val sampleArtwork = EmbeddedArtwork(
        bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x01, 0x02, 0x03),
        mimeType = "image/jpeg",
        width = 1000,
        height = 1000,
    )

    @Test
    fun embedMetadata_flac_writesVorbisCommentAndFrontCoverPreservingStreamInfoAndAudio() {
        val raw = tmpDir.newFile("track.flac")
        val tagged = File(tmpDir.root, "track.tagged.flac")

        val streamInfo = ByteArray(34) { 0x11 }
        val audioPayload = byteArrayOf(0xFF.toByte(), 0xF8.toByte(), 0x55, 0x66, 0x77)
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(StandardCharsets.US_ASCII))
        // STREAMINFO (type 0, last=1)
        out.write(0x80)
        out.write(0x00); out.write(0x00); out.write(34)
        out.write(streamInfo)
        out.write(audioPayload)
        raw.writeBytes(out.toByteArray())

        val ok = AudioTagWriter.embedMetadata(raw, "flac", sampleMetadata, sampleArtwork, tagged)
        assertTrue(ok)

        val result = tagged.readBytes()
        assertEquals("fLaC", String(result, 0, 4, StandardCharsets.US_ASCII))
        // Last block flag moved from STREAMINFO to PICTURE
        assertEquals(0x00, result[4].toInt() and 0xFF)
        val resultStr = String(result, StandardCharsets.ISO_8859_1)
        assertTrue(resultStr.contains("TITLE=Midnight City"))
        assertTrue(resultStr.contains("ARTIST=M83"))
        assertTrue(resultStr.contains("ALBUM=Hurry Up, We're Dreaming"))
        assertTrue(resultStr.contains("TRACKTOTAL=12"))
        assertTrue(resultStr.contains("DISCTOTAL=2"))
        assertTrue(resultStr.contains("DATE=2011"))
        assertTrue(resultStr.contains("image/jpeg"))
        // Trailing audio frames intact
        assertTrue(result.takeLast(audioPayload.size).toByteArray().contentEquals(audioPayload))
    }

    @Test
    fun embedMetadata_mp3_writesId3v23AndApicReplacingPriorTagPreservingFrames() {
        val raw = tmpDir.newFile("track.mp3")
        val tagged = File(tmpDir.root, "track.tagged.mp3")

        val audioFrames = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x64, 0x12, 0x34)
        // Prepend tiny old ID3v2 header (size = 4 synchsafe) + 4 dummy bytes
        raw.writeBytes(
            byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0, 0, 0, 0, 4, 1, 2, 3, 4) +
                audioFrames
        )

        val ok = AudioTagWriter.embedMetadata(raw, "mp3", sampleMetadata, sampleArtwork, tagged)
        assertTrue(ok)

        val result = tagged.readBytes()
        assertEquals("ID3", String(result, 0, 3, StandardCharsets.US_ASCII))
        assertEquals(3, result[3].toInt())
        val resultAscii = String(result, StandardCharsets.ISO_8859_1)
        assertTrue(resultAscii.contains("TIT2"))
        assertTrue(resultAscii.contains("TPE1"))
        assertTrue(resultAscii.contains("TALB"))
        assertTrue(resultAscii.contains("APIC"))
        assertTrue(resultAscii.contains("USLT"))
        assertTrue(resultAscii.contains("image/jpeg"))
        assertTrue(result.takeLast(audioFrames.size).toByteArray().contentEquals(audioFrames))
    }

    @Test
    fun embedMetadata_mp4_writesItunesAtomsAndAdjustsStcoWhenMoovBeforeMdat() {
        val raw = tmpDir.newFile("track.m4a")
        val tagged = File(tmpDir.root, "track.tagged.m4a")

        val ftyp = box("ftyp", "M4A ".toByteArray(StandardCharsets.US_ASCII))
        val mdat = box("mdat", byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte()))
        // Original layout: ftyp (12B) + moov + mdat
        val stcoPlaceholder = fullBox("stco", byteArrayOf(0, 0, 0, 1, 0, 0, 0, 0)) // updated below once moov size known
        val moovSkeleton = box("moov", box("trak", box("mdia", box("minf", box("stbl", stcoPlaceholder)))))
        val oldMdatPayloadOffset = ftyp.size + moovSkeleton.size + 8
        // Write actual stco offset pointing into mdat payload
        val stco = fullBox(
            "stco",
            byteArrayOf(
                0, 0, 0, 1,
                ((oldMdatPayloadOffset ushr 24) and 0xFF).toByte(),
                ((oldMdatPayloadOffset ushr 16) and 0xFF).toByte(),
                ((oldMdatPayloadOffset ushr 8) and 0xFF).toByte(),
                (oldMdatPayloadOffset and 0xFF).toByte(),
            )
        )
        val moov = box("moov", box("trak", box("mdia", box("minf", box("stbl", stco)))))
        raw.writeBytes(ftyp + moov + mdat)

        val ok = AudioTagWriter.embedMetadata(raw, "m4a", sampleMetadata, sampleArtwork, tagged)
        assertTrue(ok)

        val result = tagged.readBytes()
        val resultIso = String(result, StandardCharsets.ISO_8859_1)
        assertTrue(resultIso.contains("udta"))
        assertTrue(resultIso.contains("meta"))
        assertTrue(resultIso.contains("ilst"))
        assertTrue(resultIso.contains("covr"))
        assertTrue(resultIso.contains("Midnight City"))

        // Locate shifted stco entry and confirm it now points accurately to the shifted mdat payload!
        val newMdatIndex = resultIso.indexOf("mdat") - 4
        assertTrue(newMdatIndex > ftyp.size + moov.size)
        val expectedNewPayloadOffset = newMdatIndex + 8
        val stcoIdx = resultIso.indexOf("stco")
        val stcoEntryPos = stcoIdx + 4 + 8 // skip type(4) + fullbox(4) + entryCount(4)
        val storedOffset = ((result[stcoEntryPos].toInt() and 0xFF) shl 24) or
            ((result[stcoEntryPos + 1].toInt() and 0xFF) shl 16) or
            ((result[stcoEntryPos + 2].toInt() and 0xFF) shl 8) or
            (result[stcoEntryPos + 3].toInt() and 0xFF)
        assertEquals(expectedNewPayloadOffset, storedOffset)
    }

    @Test
    fun embedMetadata_oggOpus_writesCommentsAndMetadataBlockPictureWithValidCrc() {
        val raw = tmpDir.newFile("track.opus")
        val tagged = File(tmpDir.root, "track.tagged.opus")

        val p0 = oggPage(0x02, 0L, 42, 0, "OpusHead\u0001\u0002".toByteArray(StandardCharsets.US_ASCII))
        val p1 = oggPage(0x00, 0L, 42, 1, "OpusTags\u0000\u0000\u0000\u0000\u0000\u0000\u0000\u0000".toByteArray(StandardCharsets.US_ASCII))
        val p2 = oggPage(0x04, 960L, 42, 2, byteArrayOf(0x01, 0x02, 0x03, 0x04))
        raw.writeBytes(p0 + p1 + p2)

        val ok = AudioTagWriter.embedMetadata(raw, "opus", sampleMetadata, sampleArtwork, tagged)
        assertTrue(ok)

        val result = tagged.readBytes()
        val resultIso = String(result, StandardCharsets.ISO_8859_1)
        assertTrue(resultIso.contains("OpusHead"))
        assertTrue(resultIso.contains("OpusTags"))
        assertTrue(resultIso.contains("TITLE=Midnight City"))
        assertTrue(resultIso.contains("METADATA_BLOCK_PICTURE="))
    }

    @Test
    fun embedMetadata_unsupportedOrInvalidSource_returnsFalseSafely() {
        val bad = tmpDir.newFile("bad.webm")
        val tagged = File(tmpDir.root, "bad.tagged.webm")
        bad.writeBytes(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()))
        assertFalse(AudioTagWriter.embedMetadata(bad, "webm", sampleMetadata, sampleArtwork, tagged))
    }

    @Test
    fun embedMetadata_fragmentedMp4_shiftsTfhdBaseDataOffsetAfterMoovGrowth() {
        val raw = tmpDir.newFile("frag.m4a")
        val tagged = File(tmpDir.root, "frag.tagged.m4a")

        val ftyp = box("ftyp", "dash".toByteArray(StandardCharsets.US_ASCII))
        val moov = box("moov", box("mvhd", ByteArray(16)))
        val preMdatPayload = byteArrayOf(0x11, 0x22, 0x33, 0x44)
        // Dummy moof size calculation to locate mdat right after moof
        val tfhdPlaceholder = fullBoxWithFlags("tfhd", flags = 0x000001, content = byteArrayOf(0, 0, 0, 1) + ByteArray(8))
        val moofSkeleton = box("moof", box("traf", tfhdPlaceholder))
        val mdatOffsetBefore = (ftyp.size + moov.size + moofSkeleton.size + 8).toLong()
        val tfhd = fullBoxWithFlags(
            "tfhd",
            flags = 0x000001,
            content = byteArrayOf(0, 0, 0, 1) + longToBeBytes(mdatOffsetBefore),
        )
        val moof = box("moof", box("traf", tfhd))
        val mdat = box("mdat", preMdatPayload)
        raw.writeBytes(ftyp + moov + moof + mdat)

        val ok = AudioTagWriter.embedMetadata(raw, "m4a", sampleMetadata, sampleArtwork, tagged)
        assertTrue(ok)

        val outBytes = tagged.readBytes()
        val iso = String(outBytes, StandardCharsets.ISO_8859_1)
        assertTrue(iso.contains("covr"))
        val newMdatHeaderIdx = iso.indexOf("mdat") - 4
        val expectedNewBaseOffset = (newMdatHeaderIdx + 8).toLong()
        val tfhdIdx = iso.indexOf("tfhd")
        val storedBaseOffset = beBytesToLong(outBytes, tfhdIdx + 4 + 4 + 4)
        assertEquals(expectedNewBaseOffset, storedBaseOffset)
    }

    @Test
    fun embedMetadataResolvingExtension_webmOpus_remuxesToOggOpusWithFullTagsAndCoverArt() {
        val raw = tmpDir.newFile("stream.webm")
        val tagged = File(tmpDir.root, "stream.tagged.webm")

        // Valid 19-byte RFC 7845 OpusHead packet
        val opusHead = "OpusHead".toByteArray(StandardCharsets.US_ASCII) +
            byteArrayOf(1, 2, 0x38, 0x01, 0x80.toByte(), 0xBB.toByte(), 0, 0, 0, 0, 0)
        // Minimal WebM file with two Clusters (second using unknown EBML size 0x01FFFFFFFFFFFFFF)
        val opusFrame20ms = byteArrayOf((28 shl 3).toByte(), 0xAA.toByte(), 0xBB.toByte()) // config 28, c=0 -> 960 samples
        val opusFrame10msX2 = byteArrayOf(((24 shl 3) or 1).toByte(), 0xCC.toByte(), 0xDD.toByte()) // config 24, c=1 -> 2*480=960 samples

        val trackEntry = ebmlElement(
            0xAE,
            ebmlElement(0xD7, byteArrayOf(1)) + // TrackNumber = 1
                ebmlElement(0x83, byteArrayOf(2)) + // TrackType = Audio (2)
                ebmlElement(0x86, "A_OPUS".toByteArray(StandardCharsets.US_ASCII)) +
                ebmlElement(0x63A2, opusHead),
        )
        val tracks = ebmlElement(0x1654AE6B, trackEntry)

        // Track 1 VINT (0x81), relative timecode (0x00, 0x00), flags = 0x80 (no lacing)
        val block1 = byteArrayOf(0x81.toByte(), 0x00, 0x00, 0x80.toByte()) + opusFrame20ms
        val cluster1 = ebmlElement(
            0x1F43B675,
            ebmlElement(0xE7, byteArrayOf(0)) + ebmlElement(0xA3, block1),
        )
        val block2 = byteArrayOf(0x81.toByte(), 0x00, 0x14, 0x80.toByte()) + opusFrame10msX2
        // Unknown-size Cluster with BlockGroup -> Block
        val cluster2 = ebmlUnknownSizeElement(
            0x1F43B675,
            ebmlElement(0xE7, byteArrayOf(20)) +
                ebmlElement(0xA0, ebmlElement(0xA1, block2)),
        )
        val ebmlHeader = ebmlElement(0x1A45DFA3, byteArrayOf(0x42, 0x86.toByte(), 0x81.toByte(), 0x01))
        val segment = ebmlUnknownSizeElement(0x18538067, tracks + cluster1 + cluster2)
        raw.writeBytes(ebmlHeader + segment)

        val result = AudioTagWriter.embedMetadataResolvingExtension(
            sourceFile = raw,
            extension = "webm",
            mimeType = "audio/webm",
            metadata = sampleMetadata,
            artwork = sampleArtwork,
            outputFile = tagged,
        )

        assertTrue(result.success)
        assertEquals("opus", result.resolvedExtension)
        assertEquals("audio/opus", result.resolvedMimeType)

        val outBytes = tagged.readBytes()
        val iso = String(outBytes, StandardCharsets.ISO_8859_1)
        assertTrue(iso.startsWith("OggS"))
        assertTrue(iso.contains("OpusHead"))
        assertTrue(iso.contains("OpusTags"))
        assertTrue(iso.contains("TITLE=Midnight City"))
        assertTrue(iso.contains("ARTIST=M83"))
        assertTrue(iso.contains("ALBUM=Hurry Up, We're Dreaming"))
        assertTrue(iso.contains("GENRE=Electronic"))
        assertTrue(iso.contains("TRACKNUMBER=1"))
        assertTrue(iso.contains("TRACKTOTAL=12"))
        assertTrue(iso.contains("LYRICS=Waiting in a car"))
        assertTrue(iso.contains("METADATA_BLOCK_PICTURE="))

        // Verify every OggS page CRC-32 and verify total 48kHz granule (960 + 960 = 1920) on EOS page
        var pos = 0
        var lastHeaderType = 0
        var lastGranule = -1L
        var pages = 0
        while (pos < outBytes.size) {
            assertEquals("OggS", String(outBytes, pos, 4, StandardCharsets.US_ASCII))
            lastHeaderType = outBytes[pos + 5].toInt() and 0xFF
            lastGranule = leBytesToLong(outBytes, pos + 6)
            val storedCrc = leBytesToInt(outBytes, pos + 22)
            val segCount = outBytes[pos + 26].toInt() and 0xFF
            var bodyLen = 0
            for (i in 0 until segCount) bodyLen += outBytes[pos + 27 + i].toInt() and 0xFF
            val pageSize = 27 + segCount + bodyLen
            val pageCopy = outBytes.copyOfRange(pos, pos + pageSize)
            pageCopy[22] = 0; pageCopy[23] = 0; pageCopy[24] = 0; pageCopy[25] = 0
            assertEquals(storedCrc, AudioTagWriter.computeOggCrc32(pageCopy))
            pos += pageSize
            pages++
        }
        assertTrue(pages >= 3)
        assertEquals(0x04, lastHeaderType and 0x04) // Final page marked EOS
        assertEquals(1920L, lastGranule)
    }

    private fun box(type: String, content: ByteArray): ByteArray {
        val len = 8 + content.size
        return byteArrayOf(
            ((len ushr 24) and 0xFF).toByte(),
            ((len ushr 16) and 0xFF).toByte(),
            ((len ushr 8) and 0xFF).toByte(),
            (len and 0xFF).toByte(),
        ) + type.toByteArray(StandardCharsets.US_ASCII) + content
    }

    private fun fullBox(type: String, content: ByteArray): ByteArray =
        box(type, byteArrayOf(0, 0, 0, 0) + content)

    private fun fullBoxWithFlags(type: String, flags: Int, content: ByteArray): ByteArray =
        box(
            type,
            byteArrayOf(
                0,
                ((flags ushr 16) and 0xFF).toByte(),
                ((flags ushr 8) and 0xFF).toByte(),
                (flags and 0xFF).toByte(),
            ) + content,
        )

    private fun ebmlElement(id: Int, payload: ByteArray): ByteArray {
        val idBytes = when {
            id <= 0xFF -> byteArrayOf(id.toByte())
            id <= 0xFFFF -> byteArrayOf((id ushr 8).toByte(), id.toByte())
            id <= 0xFFFFFF -> byteArrayOf((id ushr 16).toByte(), (id ushr 8).toByte(), id.toByte())
            else -> byteArrayOf((id ushr 24).toByte(), (id ushr 16).toByte(), (id ushr 8).toByte(), id.toByte())
        }
        val sz = payload.size
        val sizeBytes = when {
            sz < 0x7F -> byteArrayOf((0x80 or sz).toByte())
            sz < 0x3FFF -> byteArrayOf((0x40 or (sz ushr 8)).toByte(), (sz and 0xFF).toByte())
            else -> byteArrayOf(
                (0x10 or (sz ushr 24)).toByte(),
                ((sz ushr 16) and 0xFF).toByte(),
                ((sz ushr 8) and 0xFF).toByte(),
                (sz and 0xFF).toByte(),
            )
        }
        return idBytes + sizeBytes + payload
    }

    private fun ebmlUnknownSizeElement(id: Int, payload: ByteArray): ByteArray {
        val idBytes = byteArrayOf((id ushr 24).toByte(), (id ushr 16).toByte(), (id ushr 8).toByte(), id.toByte())
        val unknownSize = byteArrayOf(0x01, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
        return idBytes + unknownSize + payload
    }

    private fun longToBeBytes(v: Long): ByteArray = ByteArray(8) { i -> ((v ushr (56 - i * 8)) and 0xFF).toByte() }

    private fun beBytesToLong(b: ByteArray, offset: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (b[offset + i].toLong() and 0xFF)
        return v
    }

    private fun leBytesToInt(b: ByteArray, offset: Int): Int =
        (b[offset].toInt() and 0xFF) or
            ((b[offset + 1].toInt() and 0xFF) shl 8) or
            ((b[offset + 2].toInt() and 0xFF) shl 16) or
            ((b[offset + 3].toInt() and 0xFF) shl 24)

    private fun leBytesToLong(b: ByteArray, offset: Int): Long {
        var v = 0L
        for (i in 7 downTo 0) v = (v shl 8) or (b[offset + i].toLong() and 0xFF)
        return v
    }

    private fun oggPage(headerType: Int, granule: Long, serial: Int, seq: Int, body: ByteArray): ByteArray {
        val hdr = ByteArray(28 + body.size)
        "OggS".toByteArray(StandardCharsets.US_ASCII).copyInto(hdr, 0)
        hdr[5] = headerType.toByte()
        for (i in 0 until 8) hdr[6 + i] = ((granule ushr (i * 8)) and 0xFF).toByte()
        for (i in 0 until 4) hdr[14 + i] = ((serial ushr (i * 8)) and 0xFF).toByte()
        for (i in 0 until 4) hdr[18 + i] = ((seq ushr (i * 8)) and 0xFF).toByte()
        hdr[26] = 1
        hdr[27] = body.size.toByte()
        body.copyInto(hdr, 28)
        val crc = AudioTagWriter.computeOggCrc32(hdr)
        for (i in 0 until 4) hdr[22 + i] = ((crc ushr (i * 8)) and 0xFF).toByte()
        return hdr
    }
}
