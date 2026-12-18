package com.varun.obsidian.core.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

/**
 * Contracts for the KRC (KuGou word-level karaoke) decrypt + parse pipeline:
 *  - decrypt round-trips the published XOR key + deflate envelope
 *  - word spans preserve REAL durations (held words stay held; rapid words stay rapid)
 *  - provenance: parsed words are genuine (wordsAreSynthetic == false)
 *  - malformed input degrades safely, never throws
 */
class KrcParserTest {

    // ── helpers ─────────────────────────────────────────────────────────────────

    private val key = charArrayOf('@','G','a','w','^','2','t','G','Q','6','1','-','Ω','Ø','†','Í','‹')
        .map { it.code.toByte() }
        .toByteArray()

    /** Builds an encrypted KRC payload the same way KuGou distributes them. */
    private fun encrypt(krcText: String): ByteArray {
        val raw = krcText.toByteArray(Charsets.UTF_8)
        val deflated = ByteArrayOutputStream(raw.size).also { out ->
            val def = Deflater()
            def.setInput(raw)
            def.finish()
            val buf = ByteArray(8192)
            while (!def.finished()) out.write(buf, 0, def.deflate(buf))
            def.end()
        }.toByteArray()
        val out = ByteArray(4 + deflated.size)
        out[0] = 0x6C; out[1] = 0x6E; out[2] = 0x4B; out[3] = 0x47 // "lnKG"
        for (i in deflated.indices) out[i + 4] = (deflated[i].toInt() xor key[i % key.size].toInt()).toByte()
        return out
    }

    // ── decrypt ─────────────────────────────────────────────────────────────────

    @Test
    fun decrypt_roundTripsEncryptedPayload() {
        val krc = "[8200,3400](8200,600,0)I (8800,2600,0)loooooove\n"
        val text = KrcParser.decrypt(encrypt(krc))
        assertEquals(krc, text)
    }

    @Test
    fun decrypt_rejectsNonKrcPayload() {
        assertNull(KrcParser.decrypt("[00:01.00]plain lrc".toByteArray()))
        assertNull(KrcParser.decrypt(ByteArray(0)))
    }

    @Test
    fun decrypt_returnsNullOnCorruptDeflate() {
        val garbage = ByteArray(64) { (it * 37 + 11).toByte() }
        garbage[0] = 0x6C; garbage[1] = 0x6E; garbage[2] = 0x4B; garbage[3] = 0x47
        assertNull(KrcParser.decrypt(garbage))
    }

    // ── parse: the karaoke timing contracts ─────────────────────────────────────

    @Test
    fun parseKrc_longHeldWordKeepsRealDuration() {
        // "loooooove" is sung for 2.6s — the word span MUST keep that span, not be cut to a
        // fixed animation length.
        val parsed = KrcParser.parseKrc("[00:08.200](8200,600,0)I (8800,2600,0)loooooove (11400,300,0)me")
        assertEquals(1, parsed.size)
        val line = parsed[0]
        assertFalse(line.wordsAreSynthetic)
        assertEquals(3, line.words.size)
        val held = line.words[1]
        assertEquals("loooooove", held.text)
        assertEquals(8800L, held.startTimeMs)
        assertEquals(11400L, held.endTimeMs)
        assertEquals(2600L, held.endTimeMs - held.startTimeMs)
    }

    @Test
    fun parseKrc_rapidWordsKeepIndividualSpans() {
        // "come on baby" in ~450ms total — each word must keep its own sub-150ms span.
        val parsed = KrcParser.parseKrc("[00:30.000](30000,150,0)come (30150,150,0)on (30300,150,0)baby")
        val words = parsed[0].words
        assertEquals(3, words.size)
        assertEquals(150L, words[0].endTimeMs - words[0].startTimeMs)
        assertEquals(150L, words[1].endTimeMs - words[1].startTimeMs)
        assertEquals(150L, words[2].endTimeMs - words[2].startTimeMs)
        // Contiguous: no gaps invented, no overlap.
        assertEquals(words[0].endTimeMs, words[1].startTimeMs)
        assertEquals(words[1].endTimeMs, words[2].startTimeMs)
    }

    @Test
    fun parseKrc_preservesTextAndPunctuation() {
        val parsed = KrcParser.parseKrc("[00:05.000](5000,400,0)Don't (5400,400,0)stop (5800,200,0)me (6000,200,0)now!")
        assertEquals("Don't stop me now!", parsed[0].text)
    }

    @Test
    fun parseKrc_offsetAppliedExactlyOnce() {
        val krc = "[offset:+1000]\n[00:05.000](5000,500,0)Hello (5500,500,0)world"
        val parsed = KrcParser.parseKrc(krc)
        assertEquals(6000L, parsed[0].startTimeMs)
        assertEquals(6000L, parsed[0].words[0].startTimeMs)
        assertEquals(7000L, parsed[0].words[1].endTimeMs)
    }

    @Test
    fun parseKrc_blankTimedLineBecomesInstrumental() {
        val parsed = KrcParser.parseKrc("[00:40.000]\n[00:44.000](44000,500,0)Back")
        assertEquals(". . .", parsed[0].text)
        assertEquals(40000L, parsed[0].startTimeMs)
    }

    @Test
    fun parseKrc_metadataAndGarbageSkippedSafely() {
        val krc = "[ti:Song]\n[ar:Artist]\n[hash:abcdef]\nthis line has no tags\n[00:01.000](1000,500,0)Real"
        val parsed = KrcParser.parseKrc(krc)
        assertEquals(1, parsed.size)
        assertEquals("Real", parsed[0].text)
    }

    @Test
    fun parseKrc_duplicateTimestampsFirstWins() {
        val krc = "[00:10.000](10000,500,0)First\n[00:10.000](10000,500,0)Second"
        val parsed = KrcParser.parseKrc(krc)
        assertEquals(1, parsed.size)
        assertEquals("First", parsed[0].text)
    }

    @Test
    fun parseKrc_sortedChronologically() {
        val krc = "[00:20.000](20000,500,0)Late\n[00:05.000](5000,500,0)Early"
        val parsed = KrcParser.parseKrc(krc)
        assertEquals("Early", parsed[0].text)
        assertEquals("Late", parsed[1].text)
    }

    @Test
    fun isEncryptedKrc_detectsMagic() {
        assertTrue(KrcParser.isEncryptedKrc(encrypt("[0,500](0,500,0)x")))
        assertFalse(KrcParser.isEncryptedKrc("[00:01.00]x".toByteArray()))
    }

    @Test
    fun decryptAndParse_endToEnd() {
        val krc = "[offset:-500]\n[00:10.000](10000,2000,0)Heeeeeey"
        val text = KrcParser.decrypt(encrypt(krc))
        assertNotNull(text)
        val parsed = KrcParser.parseKrc(text!!)
        assertEquals(1, parsed.size)
        assertEquals(9500L, parsed[0].words[0].startTimeMs)
        assertEquals(11500L, parsed[0].words[0].endTimeMs)
        assertFalse(parsed[0].wordsAreSynthetic)
    }
}
