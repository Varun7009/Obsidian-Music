package com.varun.obsidian.core.social.listentogether

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalSerializationApi::class)
class MessageCodecTest {
    private val codec = MessageCodec(compressionEnabled = true)
    private val proto = ProtoBuf { encodeDefaults = false }

    @Test
    fun playbackTimingFieldsSurviveRoundTripWithNullTrackInfo() {
        val action = PlaybackActionPayload(
            action = PlaybackActions.PLAY,
            trackId = "track",
            position = 1_234L,
            trackInfo = null,
            serverTime = 9_000L,
            revision = 12L,
            capturedAtServerTime = 8_950L,
        )

        val (type, payload) = codec.decode(codec.encode(MessageTypes.PLAYBACK_ACTION, action))
        val decoded = codec.decodePayload(MessageTypes.SYNC_PLAYBACK, payload) as PlaybackActionPayload

        assertEquals(MessageTypes.PLAYBACK_ACTION, type)
        assertEquals(action.action, decoded.action)
        assertEquals(action.trackId, decoded.trackId)
        assertEquals(action.position, decoded.position)
        assertEquals(action.serverTime, decoded.serverTime)
        assertEquals(action.revision, decoded.revision)
        assertEquals(action.capturedAtServerTime, decoded.capturedAtServerTime)
    }

    @Test
    fun timestampedPingIsEncodedAndPongIsDecoded() {
        val ping = PingPayload(clientTime = 1_000L, sequence = 3L)
        val (_, pingBytes) = codec.decode(codec.encode(MessageTypes.PING, ping))
        val encodedPing = proto.decodeFromByteArray(PingPayload.serializer(), pingBytes)
        assertEquals(1_000L, encodedPing.clientTime)
        assertEquals(3L, encodedPing.sequence)

        val pong = PongPayload(clientTime = 1_000L, serverReceiveTime = 10_000L, serverSendTime = 10_001L, sequence = 3L)
        val envelope = proto.encodeToByteArray(
            Envelope.serializer(),
            Envelope(type = MessageTypes.PONG, payload = proto.encodeToByteArray(PongPayload.serializer(), pong)),
        )

        val (type, pongBytes) = codec.decode(envelope)
        val decoded = codec.decodePayload(type, pongBytes) as PongPayload
        assertEquals(pong, decoded)
    }

    @Test
    fun largeQueueIsGzipCompressedAndRoundTrips() {
        val queue = List(40) { TrackInfo(id = "video$it", title = "Track number $it", artist = "Some artist") }
        val action = PlaybackActionPayload(action = PlaybackActions.SYNC_QUEUE, queue = queue)

        val frame = codec.encode(MessageTypes.PLAYBACK_ACTION, action)
        val envelope = proto.decodeFromByteArray(Envelope.serializer(), frame)
        assertTrue("Expected queue of 40 tracks to be gzip-compressed", envelope.compressed)

        val (_, payload) = codec.decode(frame)
        val decoded = codec.decodePayload(MessageTypes.PLAYBACK_ACTION, payload) as PlaybackActionPayload
        assertEquals(queue, decoded.queue)
    }

    @Test
    fun unknownMessageTypeDecodesToNull() {
        val frame = codec.encode("future_message_type", PingPayload(clientTime = 1L, sequence = 1L))
        val (type, payload) = codec.decode(frame)
        assertEquals("future_message_type", type)
        assertNull(codec.decodePayload(type, payload))
    }

    @Test
    fun envelopeFieldNumbersMatchProtoSchema() {
        val envelope = Envelope(type = "ping", payload = byteArrayOf(1, 2, 3), compressed = true)
        val bytes = proto.encodeToByteArray(Envelope.serializer(), envelope)
        val back = proto.decodeFromByteArray(Envelope.serializer(), bytes)
        assertEquals(envelope, back)
        assertEquals(0x0A.toByte(), bytes[0])
        assertTrue(bytes.contains(0x12.toByte()))
        assertTrue(bytes.contains(0x18.toByte()))
    }

    @Test
    fun capabilityHandshakeUsesServerTypeNames() {
        assertEquals("client_capabilities", MessageTypes.CLIENT_CAPABILITIES)
        assertEquals("server_capabilities", MessageTypes.SERVER_CAPABILITIES)

        val (sentType, sentPayload) = codec.decode(
            codec.encode(
                MessageTypes.CLIENT_CAPABILITIES,
                ClientCapabilities(supportsProtobuf = true, supportsCompression = true, clientVersion = "3.5.4"),
            ),
        )
        assertEquals(MessageTypes.CLIENT_CAPABILITIES, sentType)
        val sent = proto.decodeFromByteArray(ClientCapabilities.serializer(), sentPayload)
        assertTrue(sent.supportsProtobuf)
        assertEquals("3.5.4", sent.clientVersion)

        val answer = proto.encodeToByteArray(
            Envelope.serializer(),
            Envelope(
                type = MessageTypes.SERVER_CAPABILITIES,
                payload = proto.encodeToByteArray(
                    ServerCapabilities.serializer(),
                    ServerCapabilities(supportsProtobuf = true, supportsCompression = true, serverVersion = "1.0"),
                ),
            ),
        )
        val (answerType, answerPayload) = codec.decode(answer)
        val caps = codec.decodePayload(answerType, answerPayload) as? ServerCapabilities
        assertNotNull(caps)
        assertEquals("1.0", caps?.serverVersion)
        assertTrue(caps?.supportsCompression == true)
    }
}
