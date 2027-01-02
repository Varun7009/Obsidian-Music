package com.varun.obsidian.core.social.listentogether

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext

data class ListenTogetherState(
    val connection: RoomConnection = RoomConnection.Disconnected,
    val roomCode: String? = null,
    val selfUserId: String = "",
    val isHost: Boolean = false,
    val members: List<RoomMember> = emptyList(),
    val joinRequests: List<RoomJoinRequest> = emptyList(),
    val suggestions: List<RoomSuggestion> = emptyList(),
    val currentTrack: RoomTrack? = null,
    val isPlaying: Boolean = false,
    val position: Long = 0L,
    val volume: Float? = null,
    val queue: List<RoomTrack> = emptyList(),
    val waitingFor: List<String> = emptyList(),
    val waitingForHostToLoad: Boolean = false,
    val lastActionServerTime: Long = 0L,
    val lastRevision: Long = 0L,
    val syncEventSeq: Long = 0L,
    val pendingJoinCode: String? = null,
    val error: String? = null,
) {
    val inRoom: Boolean get() = roomCode != null
    val isConnected: Boolean get() = connection is RoomConnection.Connected

    fun toRoom(): ListenTogetherRoom = ListenTogetherRoom(
        connection = connection,
        roomCode = roomCode,
        selfUserId = selfUserId,
        isHost = isHost,
        members = members,
        joinRequests = joinRequests,
        suggestions = suggestions,
        currentTrack = currentTrack,
        queue = queue,
        isPlaying = isPlaying,
        position = position,
        volume = volume,
        waitingFor = waitingFor,
        waitingForHostToLoad = waitingForHostToLoad,
        pendingJoinCode = pendingJoinCode,
        error = error,
    )
}

/**
 * Pure room state machine driven by [ListenTogetherClient.events].
 */
class ListenTogetherSession(
    private val client: ListenTogetherClient,
    private val isBlockedName: (String) -> Boolean = { false },
    dispatcher: CoroutineContext = Dispatchers.Default,
) : CoroutineScope {
    override val coroutineContext: CoroutineContext = SupervisorJob() + dispatcher

    private val _state = MutableStateFlow(ListenTogetherState())
    val state: StateFlow<ListenTogetherState> = _state.asStateFlow()

    private var pumpJob: Job? = null

    @Volatile
    var autoApproveJoins: Boolean = false

    @Volatile
    var autoApproveSuggestions: Boolean = false

    @Volatile
    private var pendingUsername: String = ""

    fun connect() {
        if (pumpJob?.isActive != true) {
            pumpJob = launch { client.events.collect(::onEvent) }
        }
        _state.update { it.copy(connection = RoomConnection.Connecting, error = null) }
        client.connect()
    }

    fun disconnect() {
        client.disconnect()
        _state.value = ListenTogetherState()
    }

    fun createRoom(username: String) = launch {
        pendingUsername = ObsidianRoomGuard.displayUsername(username)
        val wireName = ObsidianRoomGuard.tagForHost(pendingUsername)
        val sent = client.send(MessageTypes.CREATE_ROOM, CreateRoomPayload(username = wireName))
        if (!sent) {
            _state.update { it.copy(error = "Not connected to room server") }
        }
    }

    fun joinRoom(roomCode: String, username: String) = launch {
        pendingUsername = ObsidianRoomGuard.displayUsername(username)
        val code = roomCode.trim().uppercase()
        val wireName = ObsidianRoomGuard.tagForGuest(pendingUsername, code)
        _state.update { it.copy(pendingJoinCode = code, error = null) }
        val sent = client.send(
            MessageTypes.JOIN_ROOM,
            JoinRoomPayload(roomCode = code, username = wireName),
        )
        if (!sent) {
            _state.update { it.copy(pendingJoinCode = null, error = "Not connected to room server") }
        }
    }

    fun cancelJoin() {
        _state.update { it.copy(pendingJoinCode = null) }
    }

    fun leaveRoom() = launch {
        client.send(MessageTypes.LEAVE_ROOM, LeaveRoomPayload())
        _state.update {
            it.copy(
                roomCode = null,
                isHost = false,
                members = emptyList(),
                joinRequests = emptyList(),
                suggestions = emptyList(),
                currentTrack = null,
                queue = emptyList(),
                isPlaying = false,
                position = 0L,
                waitingFor = emptyList(),
                waitingForHostToLoad = false,
                pendingJoinCode = null,
            )
        }
    }

    fun approveJoin(userId: String) = launch {
        client.send(MessageTypes.APPROVE_JOIN, ApproveJoinPayload(userId = userId))
        _state.update { s -> s.copy(joinRequests = s.joinRequests.filterNot { it.userId == userId }) }
    }

    fun rejectJoin(userId: String, reason: String = "") = launch {
        client.send(MessageTypes.REJECT_JOIN, RejectJoinPayload(userId = userId, reason = reason))
        _state.update { s -> s.copy(joinRequests = s.joinRequests.filterNot { it.userId == userId }) }
    }

    fun approveSuggestion(suggestionId: String) = launch {
        client.send(MessageTypes.APPROVE_SUGGESTION, ApproveSuggestionPayload(suggestionId = suggestionId))
        dropSuggestion(suggestionId)
    }

    fun rejectSuggestion(suggestionId: String, reason: String = "") = launch {
        client.send(MessageTypes.REJECT_SUGGESTION, RejectSuggestionPayload(suggestionId = suggestionId, reason = reason))
        dropSuggestion(suggestionId)
    }

    fun kickUser(userId: String, reason: String = "") = launch {
        client.send(MessageTypes.KICK_USER, KickUserPayload(userId = userId, reason = reason))
    }

    fun transferHost(userId: String) = launch {
        client.send(MessageTypes.TRANSFER_HOST, TransferHostPayload(newHostId = userId))
    }

    fun suggestTrack(track: RoomTrack) = launch {
        client.send(MessageTypes.SUGGEST_TRACK, SuggestTrackPayload(trackInfo = track.toProto()))
    }

    fun sendPlaybackAction(
        action: String,
        trackId: String,
        position: Long,
        trackInfo: TrackInfo?,
        queue: List<TrackInfo> = emptyList(),
        queueTitle: String = "",
        volume: Float = 0f,
    ) = launch {
        client.send(
            MessageTypes.PLAYBACK_ACTION,
            PlaybackActionPayload(
                action = action,
                trackId = trackId,
                position = position,
                trackInfo = trackInfo,
                queue = queue,
                queueTitle = queueTitle,
                volume = volume,
                capturedAtServerTime = client.serverNow() ?: 0L,
            ),
        )
    }

    fun sendQueue(tracks: List<TrackInfo>, queueTitle: String) = launch {
        client.send(
            MessageTypes.PLAYBACK_ACTION,
            PlaybackActionPayload(
                action = PlaybackActions.SYNC_QUEUE,
                queue = tracks,
                queueTitle = queueTitle,
                capturedAtServerTime = client.serverNow() ?: 0L,
            ),
        )
    }

    fun positionAt(position: Long, isPlaying: Boolean): Long =
        client.positionAt(position, _state.value.lastActionServerTime, isPlaying)

    fun isClockCalibrated(): Boolean = client.serverNow() != null

    fun serverNow(): Long? = client.serverNow()

    fun requestSync() = launch {
        client.send(MessageTypes.REQUEST_SYNC, null)
    }

    fun reportBufferReady(trackId: String) = launch {
        client.send(MessageTypes.BUFFER_READY, BufferReadyPayload(trackId = trackId))
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    fun release() {
        client.release()
        pumpJob = null
    }

    internal fun handleEventForTest(event: ListenTogetherEvent) = onEvent(event)

    private fun dropSuggestion(id: String) {
        _state.update { s -> s.copy(suggestions = s.suggestions.filterNot { it.suggestionId == id }) }
    }

    private fun onEvent(event: ListenTogetherEvent) {
        when (event) {
            is ListenTogetherEvent.Connected -> {
                _state.update { it.copy(connection = RoomConnection.Connected(event.serverVersion)) }
            }
            ListenTogetherEvent.ClockReady -> Unit
            is ListenTogetherEvent.Disconnected -> {
                _state.update {
                    if (event.willRetry) {
                        it.copy(connection = RoomConnection.Connecting)
                    } else {
                        ListenTogetherState(connection = RoomConnection.Failed(event.reason ?: "Disconnected"))
                    }
                }
            }
            is ListenTogetherEvent.Message -> onMessage(event.type, event.payload)
        }
    }

    private fun onMessage(type: String, payload: Any?) {
        when (type) {
            MessageTypes.LEAVE_ROOM -> Unit
            MessageTypes.ROOM_CREATED -> {
                val p = payload as? RoomCreatedPayload ?: return
                _state.update {
                    it.copy(
                        roomCode = p.roomCode,
                        selfUserId = p.userId,
                        isHost = true,
                        pendingJoinCode = null,
                        lastRevision = 0L,
                        lastActionServerTime = 0L,
                        syncEventSeq = it.syncEventSeq + 1L,
                        members = listOf(
                            RoomMember(
                                userId = p.userId,
                                username = pendingUsername.ifBlank { "Host" },
                                isHost = true,
                                isConnected = true,
                            ),
                        ),
                        error = null,
                    )
                }
            }
            MessageTypes.JOIN_APPROVED -> {
                val p = payload as? JoinApprovedPayload ?: return
                val hostUser = p.state?.users?.firstOrNull { it.isHost }
                if (hostUser != null && !ObsidianRoomGuard.isVerifiedHost(hostUser.username)) {
                    launch { client.send(MessageTypes.LEAVE_ROOM, LeaveRoomPayload()) }
                    _state.update {
                        it.copy(
                            pendingJoinCode = null,
                            roomCode = null,
                            isHost = false,
                            members = emptyList(),
                            error = "This room is only accessible from Obsidian Music",
                        )
                    }
                    return
                }
                launch { client.send(MessageTypes.REQUEST_SYNC, null) }
                _state.update {
                    val stateTime = p.state?.lastUpdate?.takeIf { t -> t > 0L } ?: 0L
                    it.copy(
                        roomCode = p.roomCode,
                        selfUserId = p.userId,
                        isHost = false,
                        pendingJoinCode = null,
                        members = p.state?.users.orEmpty().map { u -> u.toDomain() },
                        queue = p.state?.queue.orEmpty().map { t -> t.toDomain() },
                        currentTrack = p.state?.currentTrack?.toDomain(),
                        isPlaying = p.state?.isPlaying ?: false,
                        position = p.state?.position ?: 0L,
                        volume = p.state?.volume?.takeIf { v -> v > 0f },
                        lastActionServerTime = stateTime,
                        lastRevision = p.state?.revision ?: 0L,
                        syncEventSeq = it.syncEventSeq + 1L,
                        error = null,
                    )
                }
            }
            MessageTypes.RECONNECTED -> {
                val p = payload as? ReconnectedPayload ?: return
                launch { client.send(MessageTypes.REQUEST_SYNC, null) }
                _state.update {
                    val stateTime = p.state?.lastUpdate?.takeIf { t -> t > 0L } ?: it.lastActionServerTime
                    it.copy(
                        roomCode = p.roomCode.ifBlank { it.roomCode },
                        selfUserId = p.userId.ifBlank { it.selfUserId },
                        isHost = p.isHost,
                        pendingJoinCode = null,
                        members = p.state?.users?.map { u -> u.toDomain() } ?: it.members,
                        queue = p.state?.queue?.map { t -> t.toDomain() } ?: it.queue,
                        currentTrack = p.state?.currentTrack?.toDomain() ?: it.currentTrack,
                        isPlaying = p.state?.isPlaying ?: it.isPlaying,
                        position = p.state?.position ?: it.position,
                        volume = p.state?.volume?.takeIf { v -> v > 0f } ?: it.volume,
                        lastActionServerTime = stateTime,
                        lastRevision = p.state?.revision?.takeIf { r -> r > 0L } ?: it.lastRevision,
                        syncEventSeq = it.syncEventSeq + 1L,
                        error = null,
                    )
                }
            }
            MessageTypes.JOIN_REJECTED -> {
                val reason = (payload as? JoinRejectedPayload)?.reason?.ifBlank { null }
                    ?: "The host declined your request"
                _state.update { it.copy(pendingJoinCode = null, error = reason) }
            }
            MessageTypes.JOIN_REQUEST -> {
                val p = payload as? JoinRequestPayload ?: return
                val activeRoomCode = _state.value.roomCode.orEmpty()
                if (!ObsidianRoomGuard.isVerifiedGuest(p.username, activeRoomCode)) {
                    rejectJoin(p.userId, "Obsidian Music only")
                    return
                }
                val displayName = ObsidianRoomGuard.displayUsername(p.username)
                if (isBlockedName(displayName)) {
                    rejectJoin(p.userId, "Blocked by host")
                    return
                }
                if (autoApproveJoins) {
                    approveJoin(p.userId)
                    return
                }
                _state.update { s ->
                    if (s.joinRequests.any { it.userId == p.userId }) s
                    else s.copy(joinRequests = s.joinRequests + RoomJoinRequest(p.userId, displayName))
                }
            }
            MessageTypes.USER_JOINED -> {
                val p = payload as? UserJoinedPayload ?: return
                val cur = _state.value
                if (cur.isHost && p.userId != cur.selfUserId &&
                    !ObsidianRoomGuard.isVerifiedGuest(p.username, cur.roomCode.orEmpty())
                ) {
                    kickUser(p.userId, "Obsidian Music only")
                    return
                }
                val displayName = ObsidianRoomGuard.displayUsername(p.username)
                _state.update { s ->
                    if (s.members.any { it.userId == p.userId }) s
                    else s.copy(
                        members = s.members + RoomMember(p.userId, displayName, isHost = false, isConnected = true),
                    )
                }
            }
            MessageTypes.USER_LEFT -> {
                val p = payload as? UserLeftPayload ?: return
                _state.update { s -> s.copy(members = s.members.filterNot { it.userId == p.userId }) }
            }
            MessageTypes.USER_DISCONNECTED -> {
                val p = payload as? UserDisconnectedPayload ?: return
                _state.update { s ->
                    s.copy(members = s.members.map { if (it.userId == p.userId) it.copy(isConnected = false) else it })
                }
            }
            MessageTypes.USER_RECONNECTED -> {
                val p = payload as? UserReconnectedPayload ?: return
                _state.update { s ->
                    s.copy(members = s.members.map { if (it.userId == p.userId) it.copy(isConnected = true) else it })
                }
            }
            MessageTypes.HOST_CHANGED -> {
                val p = payload as? HostChangedPayload ?: return
                _state.update { s ->
                    s.copy(
                        isHost = p.newHostId == s.selfUserId,
                        members = s.members.map { it.copy(isHost = it.userId == p.newHostId) },
                    )
                }
            }
            MessageTypes.KICKED -> {
                val reason = (payload as? KickedPayload)?.reason?.ifBlank { null } ?: "Removed from the room"
                _state.value = ListenTogetherState(
                    connection = _state.value.connection,
                    error = reason,
                )
            }
            MessageTypes.BUFFER_WAIT -> {
                val p = payload as? BufferWaitPayload ?: return
                _state.update { s ->
                    s.copy(
                        waitingFor = p.waitingFor,
                        members = s.members.map { it.copy(isBuffering = it.userId in p.waitingFor) },
                    )
                }
            }
            MessageTypes.BUFFER_COMPLETE -> {
                _state.update { s ->
                    s.copy(
                        waitingFor = emptyList(),
                        members = s.members.map { it.copy(isBuffering = false) },
                    )
                }
            }
            MessageTypes.SYNC_STATE -> {
                val p = payload as? SyncStatePayload ?: return
                _state.update {
                    // Reject stale out-of-order state packets
                    if (p.revision > 0L && it.lastRevision > 0L && p.revision < it.lastRevision) {
                        return@update it
                    }
                    val effectiveTime = when {
                        p.lastUpdate > 0L -> p.lastUpdate
                        else -> it.lastActionServerTime
                    }
                    it.copy(
                        currentTrack = p.currentTrack?.toDomain() ?: it.currentTrack,
                        isPlaying = p.isPlaying,
                        position = p.position,
                        queue = if (p.queue.isNotEmpty()) p.queue.map { t -> t.toDomain() } else it.queue,
                        volume = p.volume.takeIf { v -> v > 0f } ?: it.volume,
                        lastActionServerTime = effectiveTime,
                        lastRevision = if (p.revision > 0L) p.revision else it.lastRevision,
                        syncEventSeq = it.syncEventSeq + 1L,
                    )
                }
            }
            MessageTypes.SYNC_PLAYBACK,
            MessageTypes.PLAYBACK_ACTION -> {
                val p = payload as? PlaybackActionPayload ?: return
                _state.update {
                    // Reject stale out-of-order playback commands during rapid start/stop bursts
                    if (p.revision > 0L && it.lastRevision > 0L && p.revision < it.lastRevision) {
                        return@update it
                    }
                    val isMetaOnly = p.action == PlaybackActions.SYNC_QUEUE || p.action == PlaybackActions.SET_VOLUME
                    val effectiveTime = when {
                        isMetaOnly -> it.lastActionServerTime
                        p.capturedAtServerTime > 0L -> p.capturedAtServerTime
                        p.serverTime > 0L -> p.serverTime
                        else -> client.serverNow() ?: it.lastActionServerTime
                    }
                    it.copy(
                        currentTrack = p.trackInfo?.toDomain() ?: it.currentTrack,
                        isPlaying = when (p.action) {
                            PlaybackActions.PAUSE -> false
                            PlaybackActions.PLAY -> true
                            else -> it.isPlaying
                        },
                        waitingForHostToLoad = when {
                            p.action == PlaybackActions.PLAY -> false
                            p.action == PlaybackActions.CHANGE_TRACK -> true
                            p.action == PlaybackActions.PAUSE -> p.queueTitle == WAIT_FOR_HOST_MARKER
                            p.action == PlaybackActions.SEEK && p.queueTitle == WAIT_FOR_HOST_MARKER -> true
                            else -> it.waitingForHostToLoad
                        },
                        position = if (isMetaOnly) it.position else p.position,
                        volume = if (p.action == PlaybackActions.SET_VOLUME) {
                            p.volume.coerceIn(0f, 1f)
                        } else it.volume,
                        queue = if (p.queue.isNotEmpty()) p.queue.map { t -> t.toDomain() } else it.queue,
                        lastActionServerTime = if (p.action == PlaybackActions.CHANGE_TRACK && p.position <= 0L) 0L else effectiveTime,
                        lastRevision = if (p.revision > 0L) p.revision else it.lastRevision,
                        syncEventSeq = it.syncEventSeq + 1L,
                    )
                }
            }
            MessageTypes.SUGGESTION_RECEIVED -> {
                val p = payload as? SuggestionReceivedPayload ?: return
                val track = p.trackInfo?.toDomain() ?: return
                if (autoApproveSuggestions) {
                    approveSuggestion(p.suggestionId)
                    return
                }
                _state.update { s ->
                    if (s.suggestions.any { it.suggestionId == p.suggestionId }) s
                    else s.copy(
                        suggestions = s.suggestions + RoomSuggestion(
                            suggestionId = p.suggestionId,
                            fromUsername = ObsidianRoomGuard.displayUsername(p.fromUsername),
                            track = track,
                        ),
                    )
                }
            }
            MessageTypes.ERROR -> {
                val p = payload as? ErrorPayload ?: return
                if (p.code != "rate_limited") {
                    _state.update {
                        it.copy(
                            pendingJoinCode = null,
                            error = p.message.ifBlank { p.code },
                        )
                    }
                }
            }
        }
    }
}

private fun UserInfo.toDomain(): RoomMember =
    RoomMember(
        userId = userId,
        username = ObsidianRoomGuard.displayUsername(username),
        isHost = isHost,
        isConnected = isConnected,
    )

internal fun TrackInfo.toDomain(): RoomTrack =
    RoomTrack(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationMs = duration,
        thumbnail = thumbnail,
    )

internal fun RoomTrack.toProto(): TrackInfo =
    TrackInfo(
        id = id,
        title = title,
        artist = artist,
        album = album,
        duration = durationMs,
        thumbnail = thumbnail,
    )
