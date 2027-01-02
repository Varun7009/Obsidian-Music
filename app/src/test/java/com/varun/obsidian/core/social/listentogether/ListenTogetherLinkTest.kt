package com.varun.obsidian.core.social.listentogether

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenTogetherLinkTest {
    @Test
    fun parsesOnlyBareCodesAndObsidianInviteLinks() {
        assertEquals("ABCD1234", roomCodeFromText("abcd1234"))
        assertEquals("ABCD1234", roomCodeFromText("Join obsidian://listen-together?code=abCD1234 now"))
        assertNull(roomCodeFromText("otherapp://listen-together?code=zxcv9876"))
        assertNull(roomCodeFromText("https://evil.example.com/listen?code=abcd1234"))
        assertNull(roomCodeFromText("too-short"))
    }

    @Test
    fun validatesServerUrls() {
        assertTrue(isValidServerUrl(""))
        assertTrue(isValidServerUrl("wss://room.example.com/ws"))
        assertTrue(isValidServerUrl("ws://localhost:8080/ws"))
        assertFalse(isValidServerUrl("https://room.example.com/ws"))
        assertFalse(isValidServerUrl("not a url"))
    }

    @Test
    fun validatesFormProblems() {
        assertEquals(setOf(RoomFormProblem.NAME_MISSING), roomFormProblems(""))
        assertEquals(setOf(RoomFormProblem.NAME_MISSING, RoomFormProblem.CODE_INCOMPLETE), roomFormProblems(" ", "ABC"))
        assertTrue(roomFormProblems("Varun", "ABCD1234").isEmpty())
    }
}
