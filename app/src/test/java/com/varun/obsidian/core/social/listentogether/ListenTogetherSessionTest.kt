package com.varun.obsidian.core.social.listentogether

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenTogetherSessionTest {
    private fun newSession(blocked: Set<String> = emptySet()): ListenTogetherSession {
        val client = ListenTogetherClient(
            clientVersion = "test",
            userAgent = "ObsidianTest/1.0",
        )
        return ListenTogetherSession(
            client = client,
            isBlockedName = { name -> blocked.any { it.equals(name, ignoreCase = true) } },
        )
    }

    @Test
    fun roomLifecycleUpdatesHostMembersBufferAndKickState() {
        val session = newSession()

        session.handleEventForTest(ListenTogetherEvent.Connected("1.0", compressionEnabled = true, resumed = false))
        assertTrue(session.state.value.isConnected)

        session.handleEventForTest(
            ListenTogetherEvent.Message(
                MessageTypes.ROOM_CREATED,
                RoomCreatedPayload(roomCode = "ROOM1234", userId = "host-1", sessionToken = "tok-1"),
            ),
        )
        assertEquals("ROOM1234", session.state.value.roomCode)
        assertTrue(session.state.value.isHost)

        session.handleEventForTest(
            ListenTogetherEvent.Message(
                MessageTypes.USER_JOINED,
                UserJoinedPayload(userId = "guest-1", username = ObsidianRoomGuard.tagForGuest("Alice", "ROOM1234")),
            ),
        )
        assertEquals(2, session.state.value.members.size)

        session.handleEventForTest(
            ListenTogetherEvent.Message(
                MessageTypes.BUFFER_WAIT,
                BufferWaitPayload(trackId = "vid1", waitingFor = listOf("guest-1")),
            ),
        )
        assertEquals(listOf("Alice"), session.state.value.toRoom().waitingForNames)
        assertTrue(session.state.value.members.first { it.userId == "guest-1" }.isBuffering)

        session.handleEventForTest(
            ListenTogetherEvent.Message(
                MessageTypes.BUFFER_COMPLETE,
                BufferCompletePayload(trackId = "vid1"),
            ),
        )
        assertTrue(session.state.value.waitingFor.isEmpty())

        session.handleEventForTest(
            ListenTogetherEvent.Message(
                MessageTypes.HOST_CHANGED,
                HostChangedPayload(newHostId = "guest-1", newHostName = "Alice"),
            ),
        )
        assertFalse(session.state.value.isHost)

        session.handleEventForTest(
            ListenTogetherEvent.Message(
                MessageTypes.KICKED,
                KickedPayload(reason = "Removed"),
            ),
        )
        assertNull(session.state.value.roomCode)
        assertEquals("Removed", session.state.value.error)
    }

    @Test
    fun reconnectedAndSyncVolumeUpdateStateProperly() {
        val session = newSession()
        val track = TrackInfo(id = "abc", title = "Song", artist = "Artist", duration = 180_000L)

        session.handleEventForTest(ListenTogetherEvent.Connected("1.0", compressionEnabled = true, resumed = true))
        session.handleEventForTest(
            ListenTogetherEvent.Message(
                MessageTypes.RECONNECTED,
                ReconnectedPayload(
                    roomCode = "JOIN5678",
                    userId = "me",
                    isHost = false,
                    state = RoomState(
                        roomCode = "JOIN5678",
                        hostId = "h1",
                        users = listOf(
                            UserInfo("h1", "Host", isHost = true, isConnected = true),
                            UserInfo("me", "Guest", isHost = false, isConnected = true),
                        ),
                        currentTrack = track,
                        isPlaying = true,
                        position = 42_000L,
                        queue = listOf(track),
                    ),
                ),
            ),
        )
        assertEquals("JOIN5678", session.state.value.roomCode)
        assertEquals("abc", session.state.value.currentTrack?.id)
        assertTrue(session.state.value.isPlaying)
        assertEquals(42_000L, session.state.value.position)

        session.handleEventForTest(
            ListenTogetherEvent.Message(
                MessageTypes.SYNC_PLAYBACK,
                PlaybackActionPayload(action = PlaybackActions.SET_VOLUME, volume = 0.65f),
            ),
        )
        assertEquals(0.65f, session.state.value.volume!!, 0.001f)
        // SET_VOLUME must not zero out track position
        assertEquals(42_000L, session.state.value.position)
    }

    @Test
    fun blockedUserJoinRequestIsNotShownToHost() {
        val session = newSession(blocked = setOf("spammer"))
        session.handleEventForTest(
            ListenTogetherEvent.Message(
                MessageTypes.ROOM_CREATED,
                RoomCreatedPayload(roomCode = "ROOM1234", userId = "host-1", sessionToken = "tok-1"),
            ),
        )
        session.handleEventForTest(
            ListenTogetherEvent.Message(
                MessageTypes.JOIN_REQUEST,
                JoinRequestPayload(userId = "u1", username = ObsidianRoomGuard.tagForGuest("Spammer", "ROOM1234")),
            ),
        )
        assertTrue(session.state.value.joinRequests.isEmpty())

        session.handleEventForTest(
            ListenTogetherEvent.Message(
                MessageTypes.JOIN_REQUEST,
                JoinRequestPayload(userId = "u2", username = ObsidianRoomGuard.tagForGuest("Friend", "ROOM1234")),
            ),
        )
        assertEquals(1, session.state.value.joinRequests.size)
        assertEquals("Friend", session.state.value.joinRequests.first().username)
    }

    @Test
    fun nonObsidianJoinRequestsAndRoomsAreRejected() {
        val session = newSession()
        session.handleEventForTest(
            ListenTogetherEvent.Message(
                MessageTypes.ROOM_CREATED,
                RoomCreatedPayload(roomCode = "ROOM1234", userId = "host-1", sessionToken = "tok-1"),
            ),
        )
        // Untrusted client without Obsidian verification tag must be rejected immediately
        session.handleEventForTest(
            ListenTogetherEvent.Message(
                MessageTypes.JOIN_REQUEST,
                JoinRequestPayload(userId = "ext-1", username = "OutsideUser"),
            ),
        )
        assertTrue(session.state.value.joinRequests.isEmpty())

        // Joining a room whose host lacks an Obsidian tag must exit cleanly with error
        val guestSession = newSession()
        guestSession.handleEventForTest(
            ListenTogetherEvent.Message(
                MessageTypes.JOIN_APPROVED,
                JoinApprovedPayload(
                    roomCode = "EXT99999",
                    userId = "me",
                    sessionToken = "t",
                    state = RoomState(
                        roomCode = "EXT99999",
                        hostId = "other-host",
                        users = listOf(UserInfo("other-host", "OtherHost", isHost = true, isConnected = true)),
                    ),
                ),
            ),
        )
        assertEquals(null, guestSession.state.value.roomCode)
        assertEquals("This room is only accessible from Obsidian Music", guestSession.state.value.error)
    }

    @Test
    fun staleRevisionsAreIgnoredAndServerTimeFallbacksWork() {
        val session = newSession()

        session.handleEventForTest(
            ListenTogetherEvent.Message(
                MessageTypes.SYNC_PLAYBACK,
                PlaybackActionPayload(
                    action = PlaybackActions.PLAY,
                    position = 25_000L,
                    serverTime = 1_000_500L,
                    revision = 10L,
                ),
            ),
        )
        assertEquals(25_000L, session.state.value.position)
        assertTrue(session.state.value.isPlaying)
        assertEquals(1_000_500L, session.state.value.lastActionServerTime)
        assertEquals(10L, session.state.value.lastRevision)
        val seqAfterRev10 = session.state.value.syncEventSeq

        // Out-of-order stale command from rapid toggle burst must be ignored
        session.handleEventForTest(
            ListenTogetherEvent.Message(
                MessageTypes.SYNC_PLAYBACK,
                PlaybackActionPayload(
                    action = PlaybackActions.PAUSE,
                    position = 12_000L,
                    serverTime = 1_000_100L,
                    revision = 8L,
                ),
            ),
        )
        assertEquals(25_000L, session.state.value.position)
        assertTrue(session.state.value.isPlaying)
        assertEquals(10L, session.state.value.lastRevision)
        assertEquals(seqAfterRev10, session.state.value.syncEventSeq)

        // Newer SYNC_STATE must apply lastUpdate as authoritative timestamp
        session.handleEventForTest(
            ListenTogetherEvent.Message(
                MessageTypes.SYNC_STATE,
                SyncStatePayload(
                    isPlaying = true,
                    position = 30_000L,
                    lastUpdate = 1_005_000L,
                    revision = 12L,
                ),
            ),
        )
        assertEquals(30_000L, session.state.value.position)
        assertEquals(1_005_000L, session.state.value.lastActionServerTime)
        assertEquals(12L, session.state.value.lastRevision)
        assertTrue(session.state.value.syncEventSeq > seqAfterRev10)
    }

    @Test
    fun canonicalQueuePreservesHostOrderAndWaitMarkerTogglesCleanly() {
        val t1 = RoomTrack("a", "Song A", "Art")
        val t2 = RoomTrack("b", "Song B", "Art")
        val t3 = RoomTrack("c", "Song C", "Art")
        val t4 = RoomTrack("d", "Song D", "Art")

        // When host is at Song C, upcoming must be [C, D] — never scrambled [C, A, B, D]
        val ordered = canonicalQueueFromHost(t3, listOf(t1, t2, t3, t4))
        assertEquals(listOf("c", "d"), ordered.map { it.id })

        // CHANGE_TRACK always holds joiner in waitingForHostToLoad even if queueTitle is stripped
        val session = newSession()
        session.handleEventForTest(
            ListenTogetherEvent.Message(
                MessageTypes.SYNC_PLAYBACK,
                PlaybackActionPayload(action = PlaybackActions.CHANGE_TRACK, trackInfo = t3.toProto(), queueTitle = ""),
            ),
        )
        assertTrue(session.state.value.waitingForHostToLoad)
        assertFalse(session.state.value.isPlaying)

        // PLAY from host releases the hold immediately
        session.handleEventForTest(
            ListenTogetherEvent.Message(
                MessageTypes.SYNC_PLAYBACK,
                PlaybackActionPayload(action = PlaybackActions.PLAY, position = 1_000L),
            ),
        )
        assertFalse(session.state.value.waitingForHostToLoad)
        assertTrue(session.state.value.isPlaying)

        // WAIT_FOR_HOST_MARKER on PAUSE also sets waitingForHostToLoad; plain PAUSE clears it
        session.handleEventForTest(
            ListenTogetherEvent.Message(
                MessageTypes.SYNC_PLAYBACK,
                PlaybackActionPayload(action = PlaybackActions.PAUSE, queueTitle = WAIT_FOR_HOST_MARKER),
            ),
        )
        assertTrue(session.state.value.waitingForHostToLoad)
        assertFalse(session.state.value.isPlaying)

        session.handleEventForTest(
            ListenTogetherEvent.Message(
                MessageTypes.SYNC_PLAYBACK,
                PlaybackActionPayload(action = PlaybackActions.PAUSE, queueTitle = ""),
            ),
        )
        assertFalse(session.state.value.waitingForHostToLoad)
    }
}
