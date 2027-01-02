package com.varun.obsidian.core.social.listentogether

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ObsidianRoomGuardTest {
    @Test
    fun verifiesObsidianHostAndGuestTagsAndRejectsSpoofs() {
        val hostWire = ObsidianRoomGuard.tagForHost("Varun")
        assertTrue(ObsidianRoomGuard.isVerifiedHost(hostWire))
        assertEquals("Varun", ObsidianRoomGuard.displayUsername(hostWire))
        assertFalse(ObsidianRoomGuard.isVerifiedHost("Varun"))
        assertFalse(ObsidianRoomGuard.isVerifiedHost("Varun#OB00000"))

        val guestWire = ObsidianRoomGuard.tagForGuest("Alice", "ROOM1234")
        assertTrue(ObsidianRoomGuard.isVerifiedGuest(guestWire, "ROOM1234"))
        assertEquals("Alice", ObsidianRoomGuard.displayUsername(guestWire))
        // Cannot replay tag into a different room code
        assertFalse(ObsidianRoomGuard.isVerifiedGuest(guestWire, "DIFF5678"))
        // Cannot impersonate another name with the same tag
        assertFalse(ObsidianRoomGuard.isVerifiedGuest(guestWire.replace("Alice", "Bob"), "ROOM1234"))
        assertFalse(ObsidianRoomGuard.isVerifiedGuest("Alice", "ROOM1234"))
    }
}
