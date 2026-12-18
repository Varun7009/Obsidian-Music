package com.varun.obsidian.core.download

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale

data class DownloadTrackMetadata(
    val title: String,
    val artist: String,
    val album: String = "",
    val albumArtist: String = "",
    val trackNumber: Int? = null,
    val totalTracks: Int? = null,
    val discNumber: Int? = null,
    val totalDiscs: Int? = null,
    val genre: String = "",
    val year: String = "",
    val composer: String = "",
    val lyrics: String = "",
)

data class TagEmbedResult(
    val success: Boolean,
    val resolvedExtension: String,
    val resolvedMimeType: String,
)

class EmbeddedArtwork(
    val bytes: ByteArray,
    val mimeType: String,
    val width: Int = 0,
    val height: Int = 0,
)

/**
 * Pure-Kotlin audio container tagger writing standard metadata and embedded cover art
 * directly into FLAC, MP3 (ID3v2.3), MP4/M4A/ALAC, and OGG/Opus files without
 * external AWT/desktop dependencies.
 *
 * Operates on temporary output files and replaces [targetFile] only after verification
 * so metadata failures can never corrupt or discard downloaded audio.
 */
object AudioTagWriter {

    fun sanitizeText(value: String?): String =
        value.orEmpty().replace("\u0000", "").trim()

    fun embedMetadata(
        sourceFile: File,
        extension: String,
        metadata: DownloadTrackMetadata,
        artwork: EmbeddedArtwork?,
        outputFile: File,
    ): Boolean = embedMetadataResolvingExtension(
        sourceFile = sourceFile,
        extension = extension,
        mimeType = defaultMimeForExtension(extension),
        metadata = metadata,
        artwork = artwork,
        outputFile = outputFile,
    ).success

    fun embedMetadataResolvingExtension(
        sourceFile: File,
        extension: String,
        mimeType: String,
        metadata: DownloadTrackMetadata,
        artwork: EmbeddedArtwork?,
        outputFile: File,
    ): TagEmbedResult {
        val ext = extension.lowercase(Locale.ROOT)
        if (!sourceFile.exists() || sourceFile.length() <= 0L) {
            return TagEmbedResult(false, ext, mimeType)
        }
        val cleanMeta = metadata.copy(
            title = sanitizeText(metadata.title),
            artist = sanitizeText(metadata.artist),
            album = sanitizeText(metadata.album),
            albumArtist = sanitizeText(metadata.albumArtist),
            genre = sanitizeText(metadata.genre),
            year = extractYear(metadata.year),
            composer = sanitizeText(metadata.composer),
            lyrics = sanitizeText(metadata.lyrics),
        )
        var outExt = ext
        var outMime = mimeType
        val ok = runCatching {
            when {
                ext == "flac" || startsWithMagic(sourceFile, byteArrayOf(0x66, 0x4C, 0x61, 0x43)) ->
                    writeFlac(sourceFile, outputFile, cleanMeta, artwork)
                ext == "mp3" || startsWithMagic(sourceFile, byteArrayOf(0x49, 0x44, 0x33)) || isMp3SyncFrame(sourceFile) ->
                    writeMp3Id3v2(sourceFile, outputFile, cleanMeta, artwork)
                ext in setOf("m4a", "mp4", "alac", "aac") || isMp4Container(sourceFile) ->
                    writeMp4Atoms(sourceFile, outputFile, cleanMeta, artwork)
                ext in setOf("ogg", "opus") || startsWithMagic(sourceFile, byteArrayOf(0x4F, 0x67, 0x67, 0x53)) ->
                    writeOggVorbisOrOpus(sourceFile, outputFile, cleanMeta, artwork)
                ext == "webm" || startsWithMagic(sourceFile, byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())) -> {
                    val remuxed = remuxWebmOpusToOggOpus(sourceFile, outputFile, cleanMeta, artwork)
                    if (remuxed) {
                        outExt = "opus"
                        outMime = "audio/opus"
                    }
                    remuxed
                }
                else -> false
            }
        }.getOrDefault(false) && outputFile.exists() && outputFile.length() > 0L

        return TagEmbedResult(
            success = ok,
            resolvedExtension = if (ok) outExt else ext,
            resolvedMimeType = if (ok) outMime else mimeType,
        )
    }

    private fun defaultMimeForExtension(ext: String): String = when (ext.lowercase(Locale.ROOT)) {
        "flac" -> "audio/flac"
        "mp3" -> "audio/mpeg"
        "m4a", "mp4", "alac", "aac" -> "audio/mp4"
        "ogg" -> "audio/ogg"
        "opus" -> "audio/opus"
        "webm" -> "audio/webm"
        else -> "application/octet-stream"
    }

    fun extractYear(raw: String): String {
        val clean = sanitizeText(raw)
        if (clean.isEmpty()) return ""
        val fourDigits = Regex("(\\d{4})").find(clean)?.groupValues?.getOrNull(1)
        return fourDigits ?: clean
    }

    private fun startsWithMagic(file: File, magic: ByteArray): Boolean {
        if (file.length() < magic.size) return false
        FileInputStream(file).use { input ->
            val buf = ByteArray(magic.size)
            val read = input.read(buf)
            return read == magic.size && buf.contentEquals(magic)
        }
    }

    private fun isMp3SyncFrame(file: File): Boolean {
        if (file.length() < 2) return false
        FileInputStream(file).use { input ->
            val b0 = input.read()
            val b1 = input.read()
            return b0 == 0xFF && (b1 and 0xE0) == 0xE0
        }
    }

    private fun isMp4Container(file: File): Boolean {
        if (file.length() < 12) return false
        FileInputStream(file).use { input ->
            val buf = ByteArray(8)
            if (input.read(buf) < 8) return false
            val type = String(buf, 4, 4, StandardCharsets.US_ASCII)
            return type == "ftyp" || type == "moov" || type == "mdat" || type == "free"
        }
    }

    // ───────────────────────────────────────────────────────────────────────────
    // Shared Vorbis Comments & FLAC Picture Block
    // ───────────────────────────────────────────────────────────────────────────

    private fun buildVorbisCommentPayload(
        metadata: DownloadTrackMetadata,
        artwork: EmbeddedArtwork?,
        includeOpusPrefix: Boolean = false,
        includeVorbisHeaderPrefix: Boolean = false,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        if (includeOpusPrefix) {
            out.write("OpusTags".toByteArray(StandardCharsets.US_ASCII))
        } else if (includeVorbisHeaderPrefix) {
            out.write(0x03)
            out.write("vorbis".toByteArray(StandardCharsets.US_ASCII))
        }

        val vendor = "ObsidianMusic".toByteArray(StandardCharsets.UTF_8)
        writeLeInt32(out, vendor.size)
        out.write(vendor)

        val entries = mutableListOf<String>()
        fun addIfNotBlank(key: String, value: String) {
            if (value.isNotEmpty()) entries.add("$key=$value")
        }
        addIfNotBlank("TITLE", metadata.title)
        addIfNotBlank("ARTIST", metadata.artist)
        addIfNotBlank("ALBUM", metadata.album)
        addIfNotBlank("ALBUMARTIST", metadata.albumArtist.ifEmpty { metadata.artist })
        metadata.trackNumber?.takeIf { it > 0 }?.let { entries.add("TRACKNUMBER=$it") }
        metadata.totalTracks?.takeIf { it > 0 }?.let { entries.add("TRACKTOTAL=$it") }
        metadata.discNumber?.takeIf { it > 0 }?.let { entries.add("DISCNUMBER=$it") }
        metadata.totalDiscs?.takeIf { it > 0 }?.let { entries.add("DISCTOTAL=$it") }
        addIfNotBlank("GENRE", metadata.genre)
        addIfNotBlank("DATE", metadata.year)
        addIfNotBlank("COMPOSER", metadata.composer)
        addIfNotBlank("LYRICS", metadata.lyrics)
        if (artwork != null && artwork.bytes.isNotEmpty()) {
            val picBlock = buildFlacPictureBlock(artwork)
            val b64 = Base64.getEncoder().encodeToString(picBlock)
            entries.add("METADATA_BLOCK_PICTURE=$b64")
        }

        writeLeInt32(out, entries.size)
        for (entry in entries) {
            val utf8 = entry.toByteArray(StandardCharsets.UTF_8)
            writeLeInt32(out, utf8.size)
            out.write(utf8)
        }
        if (includeVorbisHeaderPrefix) {
            out.write(0x01) // framing bit per Xiph Vorbis I specification
        }
        return out.toByteArray()
    }

    internal fun buildFlacPictureBlock(artwork: EmbeddedArtwork): ByteArray {
        val out = ByteArrayOutputStream(artwork.bytes.size + 64)
        val mimeBytes = artwork.mimeType.ifBlank { "image/jpeg" }.toByteArray(StandardCharsets.US_ASCII)
        writeBeInt32(out, 3) // Picture Type 3: Cover (front)
        writeBeInt32(out, mimeBytes.size)
        out.write(mimeBytes)
        writeBeInt32(out, 0) // Description length
        writeBeInt32(out, artwork.width.coerceAtLeast(0))
        writeBeInt32(out, artwork.height.coerceAtLeast(0))
        writeBeInt32(out, 24) // Color depth
        writeBeInt32(out, 0) // Indexed color count (0 for non-indexed JPEG/PNG)
        writeBeInt32(out, artwork.bytes.size)
        out.write(artwork.bytes)
        return out.toByteArray()
    }

    // ───────────────────────────────────────────────────────────────────────────
    // 1. FLAC (fLaC): STREAMINFO preserved + VORBIS_COMMENT + PICTURE
    // ───────────────────────────────────────────────────────────────────────────

    private fun writeFlac(
        sourceFile: File,
        outputFile: File,
        metadata: DownloadTrackMetadata,
        artwork: EmbeddedArtwork?,
    ): Boolean {
        val preservedBlocks = mutableListOf<Pair<Int, ByteArray>>()
        var audioOffset = 4L

        RandomAccessFile(sourceFile, "r").use { raf ->
            val magic = ByteArray(4)
            if (raf.read(magic) != 4 || !magic.contentEquals("fLaC".toByteArray(StandardCharsets.US_ASCII))) {
                return false
            }
            var isLast = false
            while (!isLast && raf.filePointer + 4 <= raf.length()) {
                val hdr = ByteArray(4)
                if (raf.read(hdr) != 4) return false
                val b0 = hdr[0].toInt() and 0xFF
                isLast = (b0 and 0x80) != 0
                val blockType = b0 and 0x7F
                val blockLen = ((hdr[1].toInt() and 0xFF) shl 16) or
                    ((hdr[2].toInt() and 0xFF) shl 8) or
                    (hdr[3].toInt() and 0xFF)
                if (raf.filePointer + blockLen > raf.length()) return false

                // Skip old PADDING (1), VORBIS_COMMENT (4), and PICTURE (6); preserve STREAMINFO (0), SEEKTABLE (3), CUESHEET (5), etc.
                if (blockType == 0 || (blockType != 1 && blockType != 4 && blockType != 6)) {
                    val data = ByteArray(blockLen)
                    raf.readFully(data)
                    preservedBlocks.add(blockType to data)
                } else {
                    raf.seek(raf.filePointer + blockLen)
                }
            }
            audioOffset = raf.filePointer
        }

        if (preservedBlocks.none { it.first == 0 }) return false // STREAMINFO missing

        val outBlocks = ArrayList<Pair<Int, ByteArray>>(preservedBlocks.size + 2)
        outBlocks.addAll(preservedBlocks)
        outBlocks.add(4 to buildVorbisCommentPayload(metadata, artwork = null))
        if (artwork != null && artwork.bytes.isNotEmpty()) {
            outBlocks.add(6 to buildFlacPictureBlock(artwork))
        }

        FileOutputStream(outputFile).use { out ->
            out.write("fLaC".toByteArray(StandardCharsets.US_ASCII))
            outBlocks.forEachIndexed { idx, (type, payload) ->
                val lastFlag = if (idx == outBlocks.lastIndex) 0x80 else 0x00
                val len = payload.size
                out.write(lastFlag or (type and 0x7F))
                out.write((len ushr 16) and 0xFF)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
                out.write(payload)
            }
            FileInputStream(sourceFile).use { input ->
                skipExact(input, audioOffset)
                input.copyTo(out, bufferSize = 64 * 1024)
            }
        }
        return true
    }

    // ───────────────────────────────────────────────────────────────────────────
    // 2. MP3: ID3v2.3 Header + Frames + APIC + USLT
    // ───────────────────────────────────────────────────────────────────────────

    private fun writeMp3Id3v2(
        sourceFile: File,
        outputFile: File,
        metadata: DownloadTrackMetadata,
        artwork: EmbeddedArtwork?,
    ): Boolean {
        var audioStart = 0L
        RandomAccessFile(sourceFile, "r").use { raf ->
            if (raf.length() >= 10) {
                val hdr = ByteArray(10)
                raf.readFully(hdr)
                if (hdr[0] == 'I'.code.toByte() && hdr[1] == 'D'.code.toByte() && hdr[2] == '3'.code.toByte()) {
                    val flags = hdr[5].toInt() and 0xFF
                    val tagSize = fromSynchsafe(hdr, 6)
                    val footerSize = if ((flags and 0x10) != 0) 10L else 0L
                    val candidateEnd = 10L + tagSize.toLong() + footerSize
                    if (candidateEnd in 10L..raf.length()) {
                        audioStart = candidateEnd
                    }
                }
            }
        }

        val frames = ByteArrayOutputStream()
        fun writeTextFrame(id: String, value: String) {
            if (value.isEmpty()) return
            val textBytes = value.toByteArray(Charsets.UTF_16)
            val payload = ByteArray(1 + textBytes.size)
            payload[0] = 0x01 // UTF-16 with BOM
            System.arraycopy(textBytes, 0, payload, 1, textBytes.size)
            writeId3Frame(frames, id, payload)
        }

        writeTextFrame("TIT2", metadata.title)
        writeTextFrame("TPE1", metadata.artist)
        writeTextFrame("TALB", metadata.album)
        writeTextFrame("TPE2", metadata.albumArtist.ifEmpty { metadata.artist })
        metadata.trackNumber?.takeIf { it > 0 }?.let { trk ->
            val total = metadata.totalTracks?.takeIf { it > 0 }
            writeTextFrame("TRCK", if (total != null) "$trk/$total" else trk.toString())
        }
        metadata.discNumber?.takeIf { it > 0 }?.let { dsc ->
            val total = metadata.totalDiscs?.takeIf { it > 0 }
            writeTextFrame("TPOS", if (total != null) "$dsc/$total" else dsc.toString())
        }
        writeTextFrame("TCON", metadata.genre)
        writeTextFrame("TYER", metadata.year)
        writeTextFrame("TCOM", metadata.composer)

        if (metadata.lyrics.isNotEmpty()) {
            val lyricOut = ByteArrayOutputStream()
            lyricOut.write(0x01) // UTF-16 with BOM
            lyricOut.write("eng".toByteArray(StandardCharsets.US_ASCII))
            lyricOut.write(0xFE)
            lyricOut.write(0xFF)
            lyricOut.write(0x00)
            lyricOut.write(0x00) // empty description UTF-16BE null terminator matching Charsets.UTF_16
            lyricOut.write(metadata.lyrics.toByteArray(Charsets.UTF_16))
            writeId3Frame(frames, "USLT", lyricOut.toByteArray())
        }

        if (artwork != null && artwork.bytes.isNotEmpty()) {
            val mime = artwork.mimeType.ifBlank { "image/jpeg" }.toByteArray(StandardCharsets.US_ASCII)
            val apicOut = ByteArrayOutputStream(artwork.bytes.size + mime.size + 8)
            apicOut.write(0x00) // ISO-8859-1 encoding for mime & empty desc
            apicOut.write(mime)
            apicOut.write(0x00)
            apicOut.write(0x03) // Picture type: Cover (front)
            apicOut.write(0x00) // Empty description
            apicOut.write(artwork.bytes)
            writeId3Frame(frames, "APIC", apicOut.toByteArray())
        }

        val framesBytes = frames.toByteArray()
        FileOutputStream(outputFile).use { out ->
            out.write("ID3".toByteArray(StandardCharsets.US_ASCII))
            out.write(0x03) // ID3v2.3
            out.write(0x00)
            out.write(0x00) // flags
            out.write(toSynchsafe(framesBytes.size))
            out.write(framesBytes)
            FileInputStream(sourceFile).use { input ->
                skipExact(input, audioStart)
                input.copyTo(out, bufferSize = 64 * 1024)
            }
        }
        return true
    }

    private fun writeId3Frame(out: OutputStream, id: String, payload: ByteArray) {
        out.write(id.toByteArray(StandardCharsets.US_ASCII))
        writeBeInt32(out, payload.size) // ID3v2.3 uses plain 32-bit big-endian frame sizes
        out.write(0x00)
        out.write(0x00)
        out.write(payload)
    }

    // ───────────────────────────────────────────────────────────────────────────
    // 3. MP4 / M4A / ALAC (ISO-BMFF): moov -> udta -> meta -> ilst + stco/co64 shift
    // ───────────────────────────────────────────────────────────────────────────

    private data class Mp4BoxHeader(
        val startOffset: Long,
        val headerSize: Int,
        val totalSize: Long,
        val type: String,
    )

    private fun readBoxHeader(raf: RandomAccessFile, endLimit: Long): Mp4BoxHeader? {
        val pos = raf.filePointer
        if (pos + 8 > endLimit) return null
        val size32 = readBeUInt32(raf)
        val typeBytes = ByteArray(4)
        raf.readFully(typeBytes)
        val type = String(typeBytes, StandardCharsets.US_ASCII)
        val (hdrSize, totalSize) = when (size32) {
            1L -> {
                if (pos + 16 > endLimit) return null
                16 to raf.readLong()
            }
            0L -> 8 to (endLimit - pos)
            else -> 8 to size32
        }
        if (totalSize < hdrSize || pos + totalSize > endLimit) return null
        return Mp4BoxHeader(pos, hdrSize, totalSize, type)
    }

    private fun writeMp4Atoms(
        sourceFile: File,
        outputFile: File,
        metadata: DownloadTrackMetadata,
        artwork: EmbeddedArtwork?,
    ): Boolean {
        val fileLen = sourceFile.length()
        val topBoxes = mutableListOf<Mp4BoxHeader>()
        RandomAccessFile(sourceFile, "r").use { raf ->
            while (raf.filePointer + 8 <= fileLen) {
                val box = readBoxHeader(raf, fileLen) ?: break
                topBoxes.add(box)
                raf.seek(box.startOffset + box.totalSize)
            }
        }
        val moovBox = topBoxes.firstOrNull { it.type == "moov" } ?: return false
        if (moovBox.totalSize > 32L * 1024L * 1024L) return false // sanity cap

        val oldMoovBytes = ByteArray(moovBox.totalSize.toInt())
        RandomAccessFile(sourceFile, "r").use { raf ->
            raf.seek(moovBox.startOffset)
            raf.readFully(oldMoovBytes)
        }

        val ilstChildren = ByteArrayOutputStream()
        fun addTextAtom(fourCcBytes: ByteArray, text: String) {
            if (text.isNotEmpty()) ilstChildren.write(buildItunesTextAtom(fourCcBytes, text))
        }
        addTextAtom(byteArrayOf(0xA9.toByte(), 'n'.code.toByte(), 'a'.code.toByte(), 'm'.code.toByte()), metadata.title)
        addTextAtom(byteArrayOf(0xA9.toByte(), 'A'.code.toByte(), 'R'.code.toByte(), 'T'.code.toByte()), metadata.artist)
        addTextAtom(byteArrayOf(0xA9.toByte(), 'a'.code.toByte(), 'l'.code.toByte(), 'b'.code.toByte()), metadata.album)
        addTextAtom("aART".toByteArray(StandardCharsets.US_ASCII), metadata.albumArtist.ifEmpty { metadata.artist })
        addTextAtom(byteArrayOf(0xA9.toByte(), 'g'.code.toByte(), 'e'.code.toByte(), 'n'.code.toByte()), metadata.genre)
        addTextAtom(byteArrayOf(0xA9.toByte(), 'd'.code.toByte(), 'a'.code.toByte(), 'y'.code.toByte()), metadata.year)
        addTextAtom(byteArrayOf(0xA9.toByte(), 'w'.code.toByte(), 'r'.code.toByte(), 't'.code.toByte()), metadata.composer)
        addTextAtom(byteArrayOf(0xA9.toByte(), 'l'.code.toByte(), 'y'.code.toByte(), 'r'.code.toByte()), metadata.lyrics)
        metadata.trackNumber?.takeIf { it > 0 }?.let { trk ->
            ilstChildren.write(buildItunesPairAtom("trkn", trk, metadata.totalTracks?.takeIf { it > 0 } ?: 0))
        }
        metadata.discNumber?.takeIf { it > 0 }?.let { dsc ->
            ilstChildren.write(buildItunesPairAtom("disk", dsc, metadata.totalDiscs?.takeIf { it > 0 } ?: 0))
        }
        if (artwork != null && artwork.bytes.isNotEmpty()) {
            ilstChildren.write(buildItunesCoverAtom(artwork))
        }

        val newMetaBox = buildMp4MetaBox(ilstChildren.toByteArray())
        val newUdtaBox = rebuildUdtaBox(oldMoovBytes, moovBox.headerSize, newMetaBox)
        val rawNewMoov = rebuildMoovBox(oldMoovBytes, moovBox.headerSize, newUdtaBox)

        val delta = rawNewMoov.size.toLong() - moovBox.totalSize
        val moovOldEnd = moovBox.startOffset + moovBox.totalSize
        // Shift any chunk offsets pointing past the old moov end when mdat follows moov (fast-start)
        if (delta != 0L) {
            shiftMp4ChunkOffsetsInPlace(
                moovBytes = rawNewMoov,
                offset = moovBox.headerSize,
                limit = rawNewMoov.size,
                minOffsetToShift = moovOldEnd,
                delta = delta,
            )
        }

        FileOutputStream(outputFile).use { out ->
            FileInputStream(sourceFile).use { input ->
                copyExactBytes(input, out, moovBox.startOffset)
                out.write(rawNewMoov)
                skipExact(input, moovBox.totalSize)
                if (delta != 0L && topBoxes.any { it.type == "moof" && it.startOffset >= moovOldEnd }) {
                    for (box in topBoxes) {
                        if (box.startOffset < moovOldEnd) continue
                        if (box.type == "moof" && box.totalSize <= 4L * 1024L * 1024L) {
                            val moofBytes = ByteArray(box.totalSize.toInt())
                            if (readExactBytes(input, moofBytes)) {
                                shiftMoofBaseDataOffsetsInPlace(
                                    moofBytes = moofBytes,
                                    offset = box.headerSize,
                                    limit = moofBytes.size,
                                    minOffsetToShift = moovOldEnd,
                                    delta = delta,
                                )
                                out.write(moofBytes)
                            }
                        } else {
                            copyExactBytes(input, out, box.totalSize)
                        }
                    }
                } else {
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            }
        }
        return true
    }

    private fun readExactBytes(input: InputStream, dest: ByteArray): Boolean {
        var offset = 0
        while (offset < dest.size) {
            val n = input.read(dest, offset, dest.size - offset)
            if (n <= 0) return false
            offset += n
        }
        return true
    }

    private fun shiftMoofBaseDataOffsetsInPlace(
        moofBytes: ByteArray,
        offset: Int,
        limit: Int,
        minOffsetToShift: Long,
        delta: Long,
    ) {
        var pos = offset
        while (pos + 8 <= limit) {
            val rawSize = readBeUInt32Array(moofBytes, pos)
            val hdrSize = if (rawSize == 1L) 16 else 8
            val boxSize = readBoxSizeInArray(moofBytes, pos, limit) ?: break
            val type = String(moofBytes, pos + 4, 4, StandardCharsets.US_ASCII)
            val boxEnd = pos + boxSize
            when (type) {
                "traf" -> shiftMoofBaseDataOffsetsInPlace(moofBytes, pos + hdrSize, boxEnd, minOffsetToShift, delta)
                "tfhd" -> {
                    val dataStart = pos + hdrSize
                    if (dataStart + 16 <= boxEnd) {
                        val versionAndFlags = readBeUInt32Array(moofBytes, dataStart).toInt()
                        val tfFlags = versionAndFlags and 0x00FFFFFF
                        if ((tfFlags and 0x000001) != 0) {
                            val baseDataOff = readBeInt64Array(moofBytes, dataStart + 8)
                            if (baseDataOff >= minOffsetToShift) {
                                writeBeInt64ToArray(moofBytes, dataStart + 8, baseDataOff + delta)
                            }
                        }
                    }
                }
            }
            pos = boxEnd
        }
    }

    private fun buildItunesTextAtom(fourCc: ByteArray, value: String): ByteArray {
        val textBytes = value.toByteArray(StandardCharsets.UTF_8)
        val dataSize = 16 + textBytes.size
        val atomSize = 8 + dataSize
        val out = ByteArrayOutputStream(atomSize)
        writeBeInt32(out, atomSize)
        out.write(fourCc)
        writeBeInt32(out, dataSize)
        out.write("data".toByteArray(StandardCharsets.US_ASCII))
        writeBeInt32(out, 1) // type = UTF-8
        writeBeInt32(out, 0) // locale
        out.write(textBytes)
        return out.toByteArray()
    }

    private fun buildItunesPairAtom(fourCc: String, first: Int, total: Int): ByteArray {
        val dataSize = 16 + 8
        val atomSize = 8 + dataSize
        val out = ByteArrayOutputStream(atomSize)
        writeBeInt32(out, atomSize)
        out.write(fourCc.toByteArray(StandardCharsets.US_ASCII))
        writeBeInt32(out, dataSize)
        out.write("data".toByteArray(StandardCharsets.US_ASCII))
        writeBeInt32(out, 0) // binary integer pair
        writeBeInt32(out, 0)
        out.write(0x00); out.write(0x00)
        out.write((first ushr 8) and 0xFF); out.write(first and 0xFF)
        out.write((total ushr 8) and 0xFF); out.write(total and 0xFF)
        out.write(0x00); out.write(0x00)
        return out.toByteArray()
    }

    private fun buildItunesCoverAtom(artwork: EmbeddedArtwork): ByteArray {
        val typeCode = if (artwork.mimeType.contains("png", ignoreCase = true)) 14 else 13
        val dataSize = 16 + artwork.bytes.size
        val atomSize = 8 + dataSize
        val out = ByteArrayOutputStream(atomSize)
        writeBeInt32(out, atomSize)
        out.write("covr".toByteArray(StandardCharsets.US_ASCII))
        writeBeInt32(out, dataSize)
        out.write("data".toByteArray(StandardCharsets.US_ASCII))
        writeBeInt32(out, typeCode)
        writeBeInt32(out, 0)
        out.write(artwork.bytes)
        return out.toByteArray()
    }

    private fun buildMp4MetaBox(ilstChildren: ByteArray): ByteArray {
        val hdlrPayloadSize = 33
        val ilstBoxSize = 8 + ilstChildren.size
        val metaSize = 12 + hdlrPayloadSize + ilstBoxSize
        val out = ByteArrayOutputStream(metaSize)
        writeBeInt32(out, metaSize)
        out.write("meta".toByteArray(StandardCharsets.US_ASCII))
        writeBeInt32(out, 0) // fullbox version + flags

        // hdlr box: mdir appl
        writeBeInt32(out, hdlrPayloadSize)
        out.write("hdlr".toByteArray(StandardCharsets.US_ASCII))
        writeBeInt32(out, 0) // version + flags
        writeBeInt32(out, 0) // pre_defined
        out.write("mdir".toByteArray(StandardCharsets.US_ASCII))
        out.write("appl".toByteArray(StandardCharsets.US_ASCII))
        writeBeInt32(out, 0)
        writeBeInt32(out, 0)
        out.write(0x00) // empty name null-terminator

        writeBeInt32(out, ilstBoxSize)
        out.write("ilst".toByteArray(StandardCharsets.US_ASCII))
        out.write(ilstChildren)
        return out.toByteArray()
    }

    private fun rebuildUdtaBox(oldMoov: ByteArray, moovHdrSize: Int, newMetaBox: ByteArray): ByteArray {
        val udtaChildrenOut = ByteArrayOutputStream()
        var pos = moovHdrSize
        while (pos + 8 <= oldMoov.size) {
            val childSize = readBoxSizeInArray(oldMoov, pos, oldMoov.size) ?: break
            val childType = String(oldMoov, pos + 4, 4, StandardCharsets.US_ASCII)
            if (childType == "udta") {
                val hdrSize = if (readBeUInt32Array(oldMoov, pos) == 1L) 16 else 8
                var uPos = pos + hdrSize
                val uEnd = pos + childSize
                while (uPos + 8 <= uEnd) {
                    val uChildSize = readBoxSizeInArray(oldMoov, uPos, uEnd) ?: break
                    val uChildType = String(oldMoov, uPos + 4, 4, StandardCharsets.US_ASCII)
                    if (uChildType != "meta") {
                        udtaChildrenOut.write(oldMoov, uPos, uChildSize)
                    }
                    uPos += uChildSize
                }
                break
            }
            pos += childSize
        }
        udtaChildrenOut.write(newMetaBox)
        val inner = udtaChildrenOut.toByteArray()
        val out = ByteArrayOutputStream(8 + inner.size)
        writeBeInt32(out, 8 + inner.size)
        out.write("udta".toByteArray(StandardCharsets.US_ASCII))
        out.write(inner)
        return out.toByteArray()
    }

    private fun rebuildMoovBox(oldMoov: ByteArray, moovHdrSize: Int, newUdtaBox: ByteArray): ByteArray {
        val childrenOut = ByteArrayOutputStream(oldMoov.size + newUdtaBox.size)
        var pos = moovHdrSize
        while (pos + 8 <= oldMoov.size) {
            val childSize = readBoxSizeInArray(oldMoov, pos, oldMoov.size) ?: break
            val childType = String(oldMoov, pos + 4, 4, StandardCharsets.US_ASCII)
            if (childType != "udta" && childType != "meta") {
                childrenOut.write(oldMoov, pos, childSize)
            }
            pos += childSize
        }
        childrenOut.write(newUdtaBox)
        val inner = childrenOut.toByteArray()
        val out = ByteArrayOutputStream(8 + inner.size)
        writeBeInt32(out, 8 + inner.size)
        out.write("moov".toByteArray(StandardCharsets.US_ASCII))
        out.write(inner)
        return out.toByteArray()
    }

    private fun shiftMp4ChunkOffsetsInPlace(
        moovBytes: ByteArray,
        offset: Int,
        limit: Int,
        minOffsetToShift: Long,
        delta: Long,
    ) {
        var pos = offset
        while (pos + 8 <= limit) {
            val rawSize = readBeUInt32Array(moovBytes, pos)
            val hdrSize = if (rawSize == 1L) 16 else 8
            val boxSize = readBoxSizeInArray(moovBytes, pos, limit) ?: break
            val type = String(moovBytes, pos + 4, 4, StandardCharsets.US_ASCII)
            val boxEnd = pos + boxSize
            when (type) {
                "trak", "mdia", "minf", "stbl" ->
                    shiftMp4ChunkOffsetsInPlace(moovBytes, pos + hdrSize, boxEnd, minOffsetToShift, delta)
                "stco" -> {
                    val dataStart = pos + hdrSize
                    if (dataStart + 8 <= boxEnd) {
                        val entryCount = readBeUInt32Array(moovBytes, dataStart + 4).toInt()
                        var ePos = dataStart + 8
                        for (i in 0 until entryCount) {
                            if (ePos + 4 > boxEnd) break
                            val chunkOff = readBeUInt32Array(moovBytes, ePos)
                            if (chunkOff >= minOffsetToShift) {
                                writeBeInt32ToArray(moovBytes, ePos, (chunkOff + delta).toInt())
                            }
                            ePos += 4
                        }
                    }
                }
                "co64" -> {
                    val dataStart = pos + hdrSize
                    if (dataStart + 8 <= boxEnd) {
                        val entryCount = readBeUInt32Array(moovBytes, dataStart + 4).toInt()
                        var ePos = dataStart + 8
                        for (i in 0 until entryCount) {
                            if (ePos + 8 > boxEnd) break
                            val chunkOff = readBeInt64Array(moovBytes, ePos)
                            if (chunkOff >= minOffsetToShift) {
                                writeBeInt64ToArray(moovBytes, ePos, chunkOff + delta)
                            }
                            ePos += 8
                        }
                    }
                }
            }
            pos = boxEnd
        }
    }

    // ───────────────────────────────────────────────────────────────────────────
    // 4. OGG / OPUS (OggS): Replace Vorbis/Opus comment packet + CRC-32 re-indexing
    // ───────────────────────────────────────────────────────────────────────────

    private data class OggPage(
        val headerType: Int,
        val granulePos: Long,
        val serial: Int,
        val pageSeq: Int,
        val segments: List<Int>,
        val body: ByteArray,
    )

    private fun readOggPage(raf: RandomAccessFile): OggPage? {
        if (raf.filePointer + 27 > raf.length()) return null
        val hdr = ByteArray(27)
        raf.readFully(hdr)
        if (hdr[0] != 'O'.code.toByte() || hdr[1] != 'g'.code.toByte() || hdr[2] != 'g'.code.toByte() || hdr[3] != 'S'.code.toByte()) {
            return null
        }
        val headerType = hdr[5].toInt() and 0xFF
        val granulePos = readLeInt64Array(hdr, 6)
        val serial = readLeInt32Array(hdr, 14)
        val pageSeq = readLeInt32Array(hdr, 18)
        val numSegments = hdr[26].toInt() and 0xFF
        if (raf.filePointer + numSegments > raf.length()) return null
        val segTable = ByteArray(numSegments)
        raf.readFully(segTable)
        var bodySize = 0
        val segs = ArrayList<Int>(numSegments)
        for (b in segTable) {
            val s = b.toInt() and 0xFF
            segs.add(s)
            bodySize += s
        }
        if (raf.filePointer + bodySize > raf.length()) return null
        val body = ByteArray(bodySize)
        raf.readFully(body)
        return OggPage(headerType, granulePos, serial, pageSeq, segs, body)
    }

    private fun writeOggVorbisOrOpus(
        sourceFile: File,
        outputFile: File,
        metadata: DownloadTrackMetadata,
        artwork: EmbeddedArtwork?,
    ): Boolean {
        var headerPage0Bytes: ByteArray? = null
        var firstTagPacketHeader: ByteArray? = null
        var streamSerial = 0
        var audioPagesStartOffset = 0L
        var isOpus = false
        var isVorbis = false

        RandomAccessFile(sourceFile, "r").use { raf ->
            val page0 = readOggPage(raf) ?: return false
            streamSerial = page0.serial
            val bosPacket = page0.body
            isOpus = bosPacket.size >= 8 && String(bosPacket, 0, 8, StandardCharsets.US_ASCII) == "OpusHead"
            isVorbis = bosPacket.size >= 7 && bosPacket[0] == 0x01.toByte() &&
                String(bosPacket, 1, 6, StandardCharsets.US_ASCII) == "vorbis"
            if (!isOpus && !isVorbis) return false

            headerPage0Bytes = buildOggPageBytes(
                headerType = page0.headerType,
                granulePos = page0.granulePos,
                serial = page0.serial,
                pageSeq = 0,
                lacing = page0.segments,
                body = page0.body,
            )

            // Consume packet 1 (OpusTags or \x03vorbis) which may span multiple continuation pages,
            // plus verify whether packet 2 (Vorbis setup header) started on that same last comment page.
            val commentStartPage = readOggPage(raf) ?: return false
            val p1Check = commentStartPage.body
            val matchesComment = (isOpus && p1Check.size >= 8 && String(p1Check, 0, 8, StandardCharsets.US_ASCII) == "OpusTags") ||
                (isVorbis && p1Check.size >= 7 && p1Check[0] == 0x03.toByte() && String(p1Check, 1, 6, StandardCharsets.US_ASCII) == "vorbis")
            if (!matchesComment) return false

            val trailingBodiesAfterComment = ByteArrayOutputStream()
            var lastPageHadEnd = commentStartPage.segments.lastOrNull()?.let { it < 255 } ?: true
            // Count segments belonging to packet 1 on commentStartPage
            var p1LenOnStart = 0
            var p1EndedOnStart = false
            for (seg in commentStartPage.segments) {
                p1LenOnStart += seg
                if (seg < 255) {
                    p1EndedOnStart = true
                    break
                }
            }
            if (p1EndedOnStart && p1LenOnStart < commentStartPage.body.size) {
                trailingBodiesAfterComment.write(
                    commentStartPage.body,
                    p1LenOnStart,
                    commentStartPage.body.size - p1LenOnStart,
                )
            }
            while (!p1EndedOnStart && !lastPageHadEnd) {
                val contPage = readOggPage(raf) ?: break
                var consumed = 0
                for (seg in contPage.segments) {
                    consumed += seg
                    if (seg < 255) {
                        p1EndedOnStart = true
                        break
                    }
                }
                if (p1EndedOnStart && consumed < contPage.body.size) {
                    trailingBodiesAfterComment.write(contPage.body, consumed, contPage.body.size - consumed)
                }
                lastPageHadEnd = contPage.segments.lastOrNull()?.let { it < 255 } ?: true
            }

            audioPagesStartOffset = raf.filePointer
            firstTagPacketHeader = trailingBodiesAfterComment.toByteArray()
        }

        val p0Bytes = headerPage0Bytes ?: return false
        val trailingPacket = firstTagPacketHeader ?: ByteArray(0)
        val commentPayload = buildVorbisCommentPayload(
            metadata = metadata,
            artwork = artwork,
            includeOpusPrefix = isOpus,
            includeVorbisHeaderPrefix = isVorbis,
        )

        val commentPages = packetizeOggCommentPages(
            commentPacket = commentPayload,
            trailingPacketBytes = trailingPacket,
            serial = streamSerial,
            startSeq = 1,
        )

        var nextSeq = 1 + commentPages.size
        FileOutputStream(outputFile).use { out ->
            out.write(p0Bytes)
            commentPages.forEach { out.write(it) }

            RandomAccessFile(sourceFile, "r").use { raf ->
                raf.seek(audioPagesStartOffset)
                while (raf.filePointer < raf.length()) {
                    val page = readOggPage(raf) ?: return false
                    out.write(
                        buildOggPageBytes(
                            headerType = page.headerType,
                            granulePos = page.granulePos,
                            serial = page.serial,
                            pageSeq = nextSeq++,
                            lacing = page.segments,
                            body = page.body,
                        )
                    )
                }
            }
        }
        return true
    }

    private fun packetizeOggCommentPages(
        commentPacket: ByteArray,
        trailingPacketBytes: ByteArray,
        serial: Int,
        startSeq: Int,
    ): List<ByteArray> {
      
        val allSegs = ArrayList<Int>()
        var rem = commentPacket.size
        while (rem >= 255) {
            allSegs.add(255)
            rem -= 255
        }
        allSegs.add(rem) // terminating segment < 255 (may be 0 if exact multiple of 255)

        val pages = ArrayList<ByteArray>()
        var segIdx = 0
        var byteOffset = 0
        var seq = startSeq
        var continued = false

        while (segIdx < allSegs.size) {
            val maxSegsPerPage = 250
            val pageSegs = ArrayList<Int>(maxSegsPerPage)
            var pageBytes = 0
            while (segIdx < allSegs.size && pageSegs.size < maxSegsPerPage) {
                val s = allSegs[segIdx++]
                pageSegs.add(s)
                pageBytes += s
            }
            val bodySlice = ByteArray(pageBytes)
            if (pageBytes > 0) {
                System.arraycopy(commentPacket, byteOffset, bodySlice, 0, pageBytes)
                byteOffset += pageBytes
            }
            val headerType = if (continued) 0x01 else 0x00
            pages.add(buildOggPageBytes(headerType, granulePos = 0L, serial = serial, pageSeq = seq++, lacing = pageSegs, body = bodySlice))
            continued = true
        }

        // Preserve any packet 2 setup header (Vorbis comment page often co-packed with setup packet) cleanly on its own page
        if (trailingPacketBytes.isNotEmpty()) {
            val segs = ArrayList<Int>()
            var r = trailingPacketBytes.size
            while (r >= 255) {
                segs.add(255)
                r -= 255
            }
            segs.add(r)
            pages.add(buildOggPageBytes(0x00, granulePos = 0L, serial = serial, pageSeq = seq, lacing = segs, body = trailingPacketBytes))
        }
        return pages
    }

    private fun buildOggPageBytes(
        headerType: Int,
        granulePos: Long,
        serial: Int,
        pageSeq: Int,
        lacing: List<Int>,
        body: ByteArray,
    ): ByteArray {
        val headerSize = 27 + lacing.size
        val page = ByteArray(headerSize + body.size)
        page[0] = 'O'.code.toByte()
        page[1] = 'g'.code.toByte()
        page[2] = 'g'.code.toByte()
        page[3] = 'S'.code.toByte()
        page[4] = 0x00 // stream_structure_version
        page[5] = headerType.toByte()
        writeLeInt64ToArray(page, 6, granulePos)
        writeLeInt32ToArray(page, 14, serial)
        writeLeInt32ToArray(page, 18, pageSeq)
        // CRC placeholder bytes 22..25 stay zero during CRC calculation
        page[26] = lacing.size.toByte()
        for (i in lacing.indices) {
            page[27 + i] = lacing[i].toByte()
        }
        System.arraycopy(body, 0, page, headerSize, body.size)
        val crc = computeOggCrc32(page)
        writeLeInt32ToArray(page, 22, crc)
        return page
    }

    private val OGG_CRC_TABLE = IntArray(256).apply {
        for (i in 0 until 256) {
            var r = i shl 24
            for (bit in 0 until 8) {
                r = if ((r and 0x80000000.toInt()) != 0) (r shl 1) xor 0x04C11DB7 else (r shl 1)
            }
            this[i] = r
        }
    }

    internal fun computeOggCrc32(pageBytes: ByteArray): Int {
        var crc = 0
        for (b in pageBytes) {
            crc = (crc shl 8) xor OGG_CRC_TABLE[((crc ushr 24) xor (b.toInt() and 0xFF)) and 0xFF]
        }
        return crc
    }

    // ───────────────────────────────────────────────────────────────────────────
    // 5. WEBM (EBML A_OPUS) -> OGG OPUS (.opus): Lossless container remux + tags
    // ───────────────────────────────────────────────────────────────────────────

    private fun remuxWebmOpusToOggOpus(
        sourceFile: File,
        outputFile: File,
        metadata: DownloadTrackMetadata,
        artwork: EmbeddedArtwork?,
    ): Boolean {
        val fileLen = sourceFile.length()
        if (fileLen < 24L) return false

        var opusTrackNumber = -1L
        var opusHead: ByteArray? = null

        RandomAccessFile(sourceFile, "r").use { raf ->
            while (raf.filePointer < fileLen) {
                val elem = readEbmlElementHeader(raf, fileLen) ?: break
                val elemEnd = resolveEbmlEnd(elem.dataOffset, elem.size, fileLen)
                when (elem.id) {
                    0x1A45DFA3L -> raf.seek(elemEnd) // EBML header
                    0x18538067L -> {
                        // Segment: walk top-level Segment children until Tracks is resolved
                        while (raf.filePointer < elemEnd) {
                            val child = readEbmlElementHeader(raf, elemEnd) ?: break
                            val childEnd = resolveEbmlEnd(child.dataOffset, child.size, elemEnd)
                            when (child.id) {
                                0x1654AE6BL -> { // Tracks
                                    val trackInfo = parseWebmOpusTrack(raf, childEnd)
                                    if (trackInfo != null) {
                                        opusTrackNumber = trackInfo.first
                                        opusHead = trackInfo.second
                                    }
                                    raf.seek(childEnd)
                                    if (opusTrackNumber > 0L && opusHead != null) break
                                }
                                else -> raf.seek(childEnd)
                            }
                        }
                        break
                    }
                    else -> raf.seek(elemEnd)
                }
            }
        }

        val headPacket = opusHead ?: return false
        if (opusTrackNumber <= 0L || headPacket.size < 19) return false
        if (String(headPacket, 0, 8, StandardCharsets.US_ASCII) != "OpusHead") return false

        val serial = (System.nanoTime() xor sourceFile.length()).toInt().takeIf { it != 0 } ?: 0x4F425349
        val commentPayload = buildVorbisCommentPayload(
            metadata = metadata,
            artwork = artwork,
            includeOpusPrefix = true,
            includeVorbisHeaderPrefix = false,
        )
        val headSegs = buildXiphLacing(headPacket.size)
        val bosPage = buildOggPageBytes(
            headerType = 0x02,
            granulePos = 0L,
            serial = serial,
            pageSeq = 0,
            lacing = headSegs,
            body = headPacket,
        )
        val commentPages = packetizeOggCommentPages(
            commentPacket = commentPayload,
            trailingPacketBytes = ByteArray(0),
            serial = serial,
            startSeq = 1,
        )

        var nextSeq = 1 + commentPages.size
        var granulePos = 0L
        var packetCount = 0L

        val pendingBody = ByteArrayOutputStream(16 * 1024)
        val pendingSegs = ArrayList<Int>(64)

        fun flushAudioPage(isEos: Boolean, out: OutputStream) {
            if (pendingSegs.isEmpty()) return
            out.write(
                buildOggPageBytes(
                    headerType = if (isEos) 0x04 else 0x00,
                    granulePos = granulePos,
                    serial = serial,
                    pageSeq = nextSeq++,
                    lacing = pendingSegs.toList(),
                    body = pendingBody.toByteArray(),
                )
            )
            pendingBody.reset()
            pendingSegs.clear()
        }

        fun emitMatroskaBlock(block: ByteArray, out: OutputStream) {
            extractMatroskaBlockFrames(block, opusTrackNumber).forEach { frame ->
                val segs = buildXiphLacing(frame.size)
                if (pendingSegs.isNotEmpty() && pendingSegs.size + segs.size > 48) {
                    flushAudioPage(isEos = false, out = out)
                }
                packetCount++
                granulePos += parseOpusPacketSamples48k(frame)
                pendingSegs.addAll(segs)
                pendingBody.write(frame)
            }
        }

        FileOutputStream(outputFile).use { out ->
            out.write(bosPage)
            commentPages.forEach { out.write(it) }

            RandomAccessFile(sourceFile, "r").use { raf ->
                while (raf.filePointer < fileLen) {
                    val elem = readEbmlElementHeader(raf, fileLen) ?: break
                    val elemEnd = resolveEbmlEnd(elem.dataOffset, elem.size, fileLen)
                    if (elem.id != 0x18538067L) {
                        raf.seek(elemEnd)
                        continue
                    }
                    // Walk Segment children for Cluster elements
                    while (raf.filePointer < elemEnd) {
                        val segChild = readEbmlElementHeader(raf, elemEnd) ?: break
                        val segChildEnd = resolveEbmlEnd(segChild.dataOffset, segChild.size, elemEnd)
                        if (segChild.id == 0x1F43B675L) { // Cluster
                            var brokeClusterEarly = false
                            while (raf.filePointer < segChildEnd) {
                                val clChildPos = raf.filePointer
                                val clChild = readEbmlElementHeader(raf, segChildEnd) ?: break
                                if (!isClusterChildElementId(clChild.id)) {
                                    // Reached next top-level Segment element when Cluster used unknown size
                                    raf.seek(clChildPos)
                                    brokeClusterEarly = true
                                    break
                                }
                                val clChildEnd = resolveEbmlEnd(clChild.dataOffset, clChild.size, segChildEnd)
                                when (clChild.id) {
                                    0xA3L -> { // SimpleBlock
                                        val size = clChild.size
                                        if (size in 5L..(8L * 1024L * 1024L)) {
                                            val block = ByteArray(size.toInt())
                                            raf.readFully(block)
                                            emitMatroskaBlock(block, out)
                                        }
                                    }
                                    0xA0L -> { // BlockGroup
                                        while (raf.filePointer < clChildEnd) {
                                            val bgChild = readEbmlElementHeader(raf, clChildEnd) ?: break
                                            val bgChildEnd = resolveEbmlEnd(bgChild.dataOffset, bgChild.size, clChildEnd)
                                            if (bgChild.id == 0xA1L && bgChild.size in 5L..(8L * 1024L * 1024L)) {
                                                val block = ByteArray(bgChild.size.toInt())
                                                raf.readFully(block)
                                                emitMatroskaBlock(block, out)
                                            }
                                            raf.seek(bgChildEnd)
                                        }
                                    }
                                }
                                raf.seek(clChildEnd)
                            }
                            if (!brokeClusterEarly) raf.seek(segChildEnd)
                        } else {
                            raf.seek(segChildEnd)
                        }
                    }
                }
            }
            if (packetCount == 0L) return false
            flushAudioPage(isEos = true, out = out)
        }
        return true
    }

    private data class EbmlElementHeader(
        val id: Long,
        val size: Long, // -1 indicates unknown size
        val dataOffset: Long,
    )

    private fun resolveEbmlEnd(dataOffset: Long, size: Long, parentLimit: Long): Long =
        if (size < 0L) parentLimit else minOf(parentLimit, dataOffset + size)

    private fun readEbmlElementHeader(raf: RandomAccessFile, limit: Long): EbmlElementHeader? {
        if (raf.filePointer >= limit) return null
        val id = readEbmlId(raf, limit) ?: return null
        val size = readEbmlSize(raf, limit) ?: return null
        return EbmlElementHeader(id = id, size = size, dataOffset = raf.filePointer)
    }

    private fun readEbmlId(raf: RandomAccessFile, limit: Long): Long? {
        if (raf.filePointer >= limit) return null
        val first = raf.read()
        if (first <= 0) return null
        val width = Integer.numberOfLeadingZeros(first) - 24 + 1
        if (width !in 1..4 || raf.filePointer + (width - 1) > limit) return null
        var value = first.toLong()
        for (i in 1 until width) {
            val b = raf.read()
            if (b < 0) return null
            value = (value shl 8) or b.toLong()
        }
        return value
    }

    private fun readEbmlSize(raf: RandomAccessFile, limit: Long): Long? {
        if (raf.filePointer >= limit) return null
        val first = raf.read()
        if (first <= 0) return null
        val width = Integer.numberOfLeadingZeros(first) - 24 + 1
        if (width !in 1..8 || raf.filePointer + (width - 1) > limit) return null
        val mask = (1 shl (8 - width)) - 1
        var value = (first and mask).toLong()
        var allOnes = value == mask.toLong()
        for (i in 1 until width) {
            val b = raf.read()
            if (b < 0) return null
            if (b != 0xFF) allOnes = false
            value = (value shl 8) or b.toLong()
        }
        return if (allOnes) -1L else value
    }

    private fun parseWebmOpusTrack(raf: RandomAccessFile, tracksEnd: Long): Pair<Long, ByteArray>? {
        while (raf.filePointer < tracksEnd) {
            val entry = readEbmlElementHeader(raf, tracksEnd) ?: break
            val entryEnd = resolveEbmlEnd(entry.dataOffset, entry.size, tracksEnd)
            if (entry.id == 0xAEL) { // TrackEntry
                var trackNum = -1L
                var trackType = -1L
                var codecId = ""
                var codecPrivate: ByteArray? = null
                while (raf.filePointer < entryEnd) {
                    val field = readEbmlElementHeader(raf, entryEnd) ?: break
                    val fieldEnd = resolveEbmlEnd(field.dataOffset, field.size, entryEnd)
                    val len = field.size
                    when (field.id) {
                        0xD7L -> if (len in 1L..8L) trackNum = readEbmlUInt(raf, len.toInt())
                        0x83L -> if (len in 1L..8L) trackType = readEbmlUInt(raf, len.toInt())
                        0x86L -> if (len in 1L..64L) {
                            val b = ByteArray(len.toInt())
                            raf.readFully(b)
                            codecId = String(b, StandardCharsets.US_ASCII).trim('\u0000')
                        }
                        0x63A2L -> if (len in 19L..4096L) {
                            val b = ByteArray(len.toInt())
                            raf.readFully(b)
                            codecPrivate = b
                        }
                    }
                    raf.seek(fieldEnd)
                }
                if ((trackType == -1L || trackType == 2L) && codecId == "A_OPUS" && trackNum > 0L && codecPrivate != null) {
                    return trackNum to codecPrivate
                }
            }
            raf.seek(entryEnd)
        }
        return null
    }

    private fun readEbmlUInt(raf: RandomAccessFile, byteLen: Int): Long {
        var v = 0L
        for (i in 0 until byteLen) {
            v = (v shl 8) or (raf.read().toLong() and 0xFFL)
        }
        return v
    }

    private fun isClusterChildElementId(id: Long): Boolean = when (id) {
        0xE7L, // Timecode
        0xA7L, // Position
        0xABL, // PrevSize
        0xA3L, // SimpleBlock
        0xA0L, // BlockGroup
        0x5854L -> true // SilentTracks
        else -> false
    }

    private fun extractMatroskaBlockFrames(block: ByteArray, expectedTrackNum: Long): List<ByteArray> {
        if (block.isEmpty()) return emptyList()
        val first = block[0].toInt() and 0xFF
        if (first == 0) return emptyList()
        val width = Integer.numberOfLeadingZeros(first) - 24 + 1
        if (width !in 1..8 || width + 3 > block.size) return emptyList()
        val mask = (1 shl (8 - width)) - 1
        var trackNum = (first and mask).toLong()
        for (i in 1 until width) {
            trackNum = (trackNum shl 8) or (block[i].toInt() and 0xFF).toLong()
        }
        if (trackNum != expectedTrackNum) return emptyList()

        // Bytes width..(width+1) are int16 relative timecode; byte (width+2) is flags
        val flags = block[width + 2].toInt() and 0xFF
        val lacing = (flags ushr 1) and 0x03
        var pos = width + 3
        if (pos >= block.size) return emptyList()

        return when (lacing) {
            0 -> listOf(block.copyOfRange(pos, block.size))
            1 -> { // Xiph lacing
                val frameCount = (block[pos++].toInt() and 0xFF) + 1
                val sizes = IntArray(frameCount)
                var sum = 0
                for (i in 0 until frameCount - 1) {
                    var sz = 0
                    while (pos < block.size) {
                        val b = block[pos++].toInt() and 0xFF
                        sz += b
                        if (b < 255) break
                    }
                    sizes[i] = sz
                    sum += sz
                }
                val lastSz = block.size - pos - sum
                if (lastSz < 0) return emptyList()
                sizes[frameCount - 1] = lastSz
                sliceFrames(block, pos, sizes)
            }
            2 -> { // Fixed-size lacing
                val frameCount = (block[pos++].toInt() and 0xFF) + 1
                val remaining = block.size - pos
                if (remaining <= 0 || remaining % frameCount != 0) return emptyList()
                val each = remaining / frameCount
                sliceFrames(block, pos, IntArray(frameCount) { each })
            }
            3 -> { // EBML lacing
                val frameCount = (block[pos++].toInt() and 0xFF) + 1
                val sizes = IntArray(frameCount)
                val firstVint = readBufferEbmlVint(block, pos) ?: return emptyList()
                sizes[0] = firstVint.first.toInt()
                pos = firstVint.second
                var prev = firstVint.first
                var sum = sizes[0]
                for (i in 1 until frameCount - 1) {
                    val deltaVint = readBufferEbmlVint(block, pos) ?: return emptyList()
                    val bitLen = (deltaVint.second - pos) * 7
                    val bias = (1L shl (bitLen - 1)) - 1L
                    prev += (deltaVint.first - bias)
                    pos = deltaVint.second
                    if (prev < 0L) return emptyList()
                    sizes[i] = prev.toInt()
                    sum += sizes[i]
                }
                val lastSz = block.size - pos - sum
                if (lastSz < 0) return emptyList()
                sizes[frameCount - 1] = lastSz
                sliceFrames(block, pos, sizes)
            }
            else -> emptyList()
        }
    }

    private fun readBufferEbmlVint(b: ByteArray, start: Int): Pair<Long, Int>? {
        if (start >= b.size) return null
        val first = b[start].toInt() and 0xFF
        if (first == 0) return null
        val width = Integer.numberOfLeadingZeros(first) - 24 + 1
        if (width !in 1..8 || start + width > b.size) return null
        val mask = (1 shl (8 - width)) - 1
        var v = (first and mask).toLong()
        for (i in 1 until width) {
            v = (v shl 8) or (b[start + i].toInt() and 0xFF).toLong()
        }
        return v to (start + width)
    }

    private fun sliceFrames(block: ByteArray, startPos: Int, sizes: IntArray): List<ByteArray> {
        val frames = ArrayList<ByteArray>(sizes.size)
        var pos = startPos
        for (sz in sizes) {
            if (sz <= 0 || pos + sz > block.size) return emptyList()
            frames.add(block.copyOfRange(pos, pos + sz))
            pos += sz
        }
        return frames
    }

    internal fun parseOpusPacketSamples48k(packet: ByteArray): Long {
        if (packet.isEmpty()) return 960L
        val toc = packet[0].toInt() and 0xFF
        val config = (toc ushr 3) and 0x1F
        val frameSamples = when (config) {
            in 16..19 -> 120L
            in 20..23 -> 240L
            in 24..27 -> 480L
            in 28..31 -> 960L
            else -> when (config and 0x03) {
                0 -> 480L
                1 -> 960L
                2 -> 1920L
                else -> 2880L
            }
        }
        val frameCount = when (toc and 0x03) {
            0 -> 1L
            1, 2 -> 2L
            else -> if (packet.size >= 2) (packet[1].toInt() and 0x3F).toLong().coerceAtLeast(1L) else 1L
        }
        return frameSamples * frameCount
    }

    private fun buildXiphLacing(packetSize: Int): List<Int> {
        val segs = ArrayList<Int>()
        var rem = packetSize
        while (rem >= 255) {
            segs.add(255)
            rem -= 255
        }
        segs.add(rem)
        return segs
    }

    // ───────────────────────────────────────────────────────────────────────────
    // Binary IO Helpers
    // ───────────────────────────────────────────────────────────────────────────

    private fun skipExact(input: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                if (input.read() < 0) break
                remaining--
            }
        }
    }

    private fun copyExactBytes(input: InputStream, out: OutputStream, byteCount: Long) {
        var remaining = byteCount
        val buf = ByteArray(64 * 1024)
        while (remaining > 0L) {
            val toRead = minOf(remaining, buf.size.toLong()).toInt()
            val n = input.read(buf, 0, toRead)
            if (n <= 0) break
            out.write(buf, 0, n)
            remaining -= n
        }
    }

    private fun writeBeInt32(out: OutputStream, v: Int) {
        out.write((v ushr 24) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }

    private fun writeLeInt32(out: OutputStream, v: Int) {
        out.write(v and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 24) and 0xFF)
    }

    private fun toSynchsafe(v: Int): ByteArray = byteArrayOf(
        ((v ushr 21) and 0x7F).toByte(),
        ((v ushr 14) and 0x7F).toByte(),
        ((v ushr 7) and 0x7F).toByte(),
        (v and 0x7F).toByte(),
    )

    private fun fromSynchsafe(b: ByteArray, offset: Int): Int =
        ((b[offset].toInt() and 0x7F) shl 21) or
            ((b[offset + 1].toInt() and 0x7F) shl 14) or
            ((b[offset + 2].toInt() and 0x7F) shl 7) or
            (b[offset + 3].toInt() and 0x7F)

    private fun readBeUInt32(raf: RandomAccessFile): Long =
        ((raf.read().toLong() and 0xFF) shl 24) or
            ((raf.read().toLong() and 0xFF) shl 16) or
            ((raf.read().toLong() and 0xFF) shl 8) or
            (raf.read().toLong() and 0xFF)

    private fun readBeUInt32Array(b: ByteArray, offset: Int): Long =
        ((b[offset].toLong() and 0xFF) shl 24) or
            ((b[offset + 1].toLong() and 0xFF) shl 16) or
            ((b[offset + 2].toLong() and 0xFF) shl 8) or
            (b[offset + 3].toLong() and 0xFF)

    private fun readBeInt64Array(b: ByteArray, offset: Int): Long {
        var v = 0L
        for (i in 0 until 8) {
            v = (v shl 8) or (b[offset + i].toLong() and 0xFF)
        }
        return v
    }

    private fun writeBeInt32ToArray(b: ByteArray, offset: Int, v: Int) {
        b[offset] = ((v ushr 24) and 0xFF).toByte()
        b[offset + 1] = ((v ushr 16) and 0xFF).toByte()
        b[offset + 2] = ((v ushr 8) and 0xFF).toByte()
        b[offset + 3] = (v and 0xFF).toByte()
    }

    private fun writeBeInt64ToArray(b: ByteArray, offset: Int, v: Long) {
        for (i in 0 until 8) {
            b[offset + i] = ((v ushr (56 - i * 8)) and 0xFF).toByte()
        }
    }

    private fun readLeInt32Array(b: ByteArray, offset: Int): Int =
        (b[offset].toInt() and 0xFF) or
            ((b[offset + 1].toInt() and 0xFF) shl 8) or
            ((b[offset + 2].toInt() and 0xFF) shl 16) or
            ((b[offset + 3].toInt() and 0xFF) shl 24)

    private fun readLeInt64Array(b: ByteArray, offset: Int): Long {
        var v = 0L
        for (i in 7 downTo 0) {
            v = (v shl 8) or (b[offset + i].toLong() and 0xFF)
        }
        return v
    }

    private fun writeLeInt32ToArray(b: ByteArray, offset: Int, v: Int) {
        b[offset] = (v and 0xFF).toByte()
        b[offset + 1] = ((v ushr 8) and 0xFF).toByte()
        b[offset + 2] = ((v ushr 16) and 0xFF).toByte()
        b[offset + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    private fun writeLeInt64ToArray(b: ByteArray, offset: Int, v: Long) {
        for (i in 0 until 8) {
            b[offset + i] = ((v ushr (i * 8)) and 0xFF).toByte()
        }
    }

    private fun readBoxSizeInArray(b: ByteArray, pos: Int, limit: Int): Int? {
        if (pos + 8 > limit) return null
        val size32 = readBeUInt32Array(b, pos)
        val total = when (size32) {
            0L -> (limit - pos).toLong()
            1L -> if (pos + 16 <= limit) readBeInt64Array(b, pos + 8) else return null
            else -> size32
        }
        if (total < 8 || pos + total > limit) return null
        return total.toInt()
    }
}
