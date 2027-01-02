package com.varun.obsidian.core.social.listentogether

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Encodes and decodes proto3 Listen Together envelopes with optional gzip compression.
 * Uses `encodeDefaults = false` to match Go/protoc proto3 wire semantics and prevent
 * optional nested message null-serialization errors.
 */
@OptIn(ExperimentalSerializationApi::class)
internal class MessageCodec(
    private val compressionEnabled: Boolean = true,
) {
    private val proto = ProtoBuf { encodeDefaults = false }

    fun encode(msgType: String, payload: Any?): ByteArray {
        val payloadBytes = payload?.let(::encodePayload) ?: ByteArray(0)
        val shouldCompress = compressionEnabled && payloadBytes.size > COMPRESSION_THRESHOLD
        val body = if (shouldCompress) gzip(payloadBytes) else payloadBytes
        return proto.encodeToByteArray(
            Envelope.serializer(),
            Envelope(type = msgType, payload = body, compressed = shouldCompress),
        )
    }

    fun decode(data: ByteArray): Pair<String, ByteArray> {
        val envelope = proto.decodeFromByteArray(Envelope.serializer(), data)
        val body = if (envelope.compressed) gunzip(envelope.payload) ?: envelope.payload else envelope.payload
        return envelope.type to body
    }

    fun decodePayload(msgType: String, payloadBytes: ByteArray): Any? = when (msgType) {
        MessageTypes.CREATE_ROOM -> decodeMsg(CreateRoomPayload.serializer(), payloadBytes)
        MessageTypes.JOIN_ROOM -> decodeMsg(JoinRoomPayload.serializer(), payloadBytes)
        MessageTypes.APPROVE_JOIN -> decodeMsg(ApproveJoinPayload.serializer(), payloadBytes)
        MessageTypes.REJECT_JOIN -> decodeMsg(RejectJoinPayload.serializer(), payloadBytes)
        MessageTypes.PLAYBACK_ACTION,
        MessageTypes.SYNC_PLAYBACK -> decodeMsg(PlaybackActionPayload.serializer(), payloadBytes)
        MessageTypes.BUFFER_READY -> decodeMsg(BufferReadyPayload.serializer(), payloadBytes)
        MessageTypes.KICK_USER -> decodeMsg(KickUserPayload.serializer(), payloadBytes)
        MessageTypes.TRANSFER_HOST -> decodeMsg(TransferHostPayload.serializer(), payloadBytes)
        MessageTypes.PING -> decodeMsg(PingPayload.serializer(), payloadBytes)
        MessageTypes.PONG -> decodeMsg(PongPayload.serializer(), payloadBytes)
        MessageTypes.RECONNECT -> decodeMsg(ReconnectPayload.serializer(), payloadBytes)
        MessageTypes.SUGGEST_TRACK -> decodeMsg(SuggestTrackPayload.serializer(), payloadBytes)
        MessageTypes.APPROVE_SUGGESTION -> decodeMsg(ApproveSuggestionPayload.serializer(), payloadBytes)
        MessageTypes.REJECT_SUGGESTION -> decodeMsg(RejectSuggestionPayload.serializer(), payloadBytes)

        MessageTypes.ROOM_CREATED -> decodeMsg(RoomCreatedPayload.serializer(), payloadBytes)
        MessageTypes.JOIN_REQUEST -> decodeMsg(JoinRequestPayload.serializer(), payloadBytes)
        MessageTypes.JOIN_APPROVED -> decodeMsg(JoinApprovedPayload.serializer(), payloadBytes)
        MessageTypes.JOIN_REJECTED -> decodeMsg(JoinRejectedPayload.serializer(), payloadBytes)
        MessageTypes.USER_JOINED -> decodeMsg(UserJoinedPayload.serializer(), payloadBytes)
        MessageTypes.USER_LEFT -> decodeMsg(UserLeftPayload.serializer(), payloadBytes)
        MessageTypes.BUFFER_WAIT -> decodeMsg(BufferWaitPayload.serializer(), payloadBytes)
        MessageTypes.BUFFER_COMPLETE -> decodeMsg(BufferCompletePayload.serializer(), payloadBytes)
        MessageTypes.ERROR -> decodeMsg(ErrorPayload.serializer(), payloadBytes)
        MessageTypes.HOST_CHANGED -> decodeMsg(HostChangedPayload.serializer(), payloadBytes)
        MessageTypes.KICKED -> decodeMsg(KickedPayload.serializer(), payloadBytes)
        MessageTypes.SYNC_STATE -> decodeMsg(SyncStatePayload.serializer(), payloadBytes)
        MessageTypes.RECONNECTED -> decodeMsg(ReconnectedPayload.serializer(), payloadBytes)
        MessageTypes.USER_RECONNECTED -> decodeMsg(UserReconnectedPayload.serializer(), payloadBytes)
        MessageTypes.USER_DISCONNECTED -> decodeMsg(UserDisconnectedPayload.serializer(), payloadBytes)
        MessageTypes.SUGGESTION_RECEIVED -> decodeMsg(SuggestionReceivedPayload.serializer(), payloadBytes)
        MessageTypes.SUGGESTION_APPROVED -> decodeMsg(SuggestionApprovedPayload.serializer(), payloadBytes)
        MessageTypes.SUGGESTION_REJECTED -> decodeMsg(SuggestionRejectedPayload.serializer(), payloadBytes)

        MessageTypes.SERVER_CAPABILITIES -> decodeMsg(ServerCapabilities.serializer(), payloadBytes)
        else -> null
    }

    private fun encodePayload(payload: Any): ByteArray = when (payload) {
        is CreateRoomPayload -> proto.encodeToByteArray(CreateRoomPayload.serializer(), payload)
        is JoinRoomPayload -> proto.encodeToByteArray(JoinRoomPayload.serializer(), payload)
        is LeaveRoomPayload -> ByteArray(0)
        is ApproveJoinPayload -> proto.encodeToByteArray(ApproveJoinPayload.serializer(), payload)
        is RejectJoinPayload -> proto.encodeToByteArray(RejectJoinPayload.serializer(), payload)
        is PlaybackActionPayload -> proto.encodeToByteArray(PlaybackActionPayload.serializer(), payload)
        is PingPayload -> proto.encodeToByteArray(PingPayload.serializer(), payload)
        is BufferReadyPayload -> proto.encodeToByteArray(BufferReadyPayload.serializer(), payload)
        is KickUserPayload -> proto.encodeToByteArray(KickUserPayload.serializer(), payload)
        is TransferHostPayload -> proto.encodeToByteArray(TransferHostPayload.serializer(), payload)
        is SuggestTrackPayload -> proto.encodeToByteArray(SuggestTrackPayload.serializer(), payload)
        is ApproveSuggestionPayload -> proto.encodeToByteArray(ApproveSuggestionPayload.serializer(), payload)
        is RejectSuggestionPayload -> proto.encodeToByteArray(RejectSuggestionPayload.serializer(), payload)
        is ReconnectPayload -> proto.encodeToByteArray(ReconnectPayload.serializer(), payload)
        is ClientCapabilities -> proto.encodeToByteArray(ClientCapabilities.serializer(), payload)
        else -> ByteArray(0)
    }

    private fun <T> decodeMsg(serializer: DeserializationStrategy<T>, bytes: ByteArray): T? =
        runCatching { proto.decodeFromByteArray(serializer, bytes) }.getOrNull()

    private fun gzip(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size)
        GZIPOutputStream(out).use { it.write(data) }
        return out.toByteArray()
    }

    private fun gunzip(data: ByteArray): ByteArray? = runCatching {
        GZIPInputStream(ByteArrayInputStream(data)).use { input ->
            val out = ByteArrayOutputStream(data.size * 2)
            val buffer = ByteArray(4096)
            var read = input.read(buffer)
            while (read >= 0) {
                out.write(buffer, 0, read)
                read = input.read(buffer)
            }
            out.toByteArray()
        }
    }.getOrNull()

    companion object {
        const val COMPRESSION_THRESHOLD = 100
    }
}
