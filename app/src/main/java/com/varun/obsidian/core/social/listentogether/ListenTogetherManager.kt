package com.varun.obsidian.core.social.listentogether

import android.net.Uri
import com.varun.obsidian.BuildConfig
import com.varun.obsidian.core.playback.PlaybackController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * App-wide Hilt facade for the Listen Together feature.
 * Coordinates preferences, WebSocket transport, room state machine, playback bridge,
 * and incoming deep links.
 */
@Singleton
class ListenTogetherManager @Inject constructor(
    val prefs: ListenTogetherPrefs,
    private val playbackController: PlaybackController,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val client = ListenTogetherClient(
        clientVersion = BuildConfig.VERSION_NAME,
        userAgent = "ObsidianMusic/${BuildConfig.VERSION_NAME}",
        serverUrl = { prefs.effectiveServerUrl() },
    )

    private val session = ListenTogetherSession(
        client = client,
        isBlockedName = { name -> prefs.isBlocked(name) },
    )

    private val bridge = ListenTogetherPlaybackBridge(
        session = session,
        prefs = prefs,
        playbackController = playbackController,
        scope = scope,
    )

    val room: StateFlow<ListenTogetherRoom> = session.state
        .map { it.toRoom() }
        .stateIn(scope, SharingStarted.Eagerly, ListenTogetherRoom())

    val isDesyncedFromHost: StateFlow<Boolean> = bridge.isDesyncedFromHost

    private val _roomCodeInput = MutableStateFlow("")
    val roomCodeInput: StateFlow<String> = _roomCodeInput.asStateFlow()

    private val _formProblems = MutableStateFlow<Set<RoomFormProblem>>(emptySet())
    val formProblems: StateFlow<Set<RoomFormProblem>> = _formProblems.asStateFlow()

    private val _connectingForAction = MutableStateFlow(false)
    val connectingForAction: StateFlow<Boolean> = _connectingForAction.asStateFlow()

    private val _incomingDeepLinkCode = MutableStateFlow<String?>(null)
    val incomingDeepLinkCode: StateFlow<String?> = _incomingDeepLinkCode.asStateFlow()

    private var pendingActionJob: Job? = null

    init {
        bridge.start()
        scope.launch {
            prefs.autoApproveJoins.collect { session.autoApproveJoins = it }
        }
        scope.launch {
            prefs.autoApproveSuggestions.collect { session.autoApproveSuggestions = it }
        }
    }

    fun onDisplayNameChange(value: String) {
        prefs.setDisplayName(value)
        if (value.isNotBlank()) {
            _formProblems.update { it - RoomFormProblem.NAME_MISSING }
        }
    }

    fun onRoomCodeChange(value: String) {
        val pasted = if (value.length > ROOM_CODE_LENGTH) roomCodeFromText(value) else null
        val code = pasted ?: value.uppercase().filter { it.isLetterOrDigit() }.take(ROOM_CODE_LENGTH)
        _roomCodeInput.value = code
        if (code.length == ROOM_CODE_LENGTH) {
            _formProblems.update { it - RoomFormProblem.CODE_INCOMPLETE }
        }
    }

    fun connect() = session.connect()

    fun disconnect() {
        pendingActionJob?.cancel()
        _connectingForAction.value = false
        session.disconnect()
    }

    fun createRoom() {
        val name = prefs.displayName.value.trim()
        val problems = roomFormProblems(name)
        _formProblems.value = problems
        if (problems.isNotEmpty()) return
        whenConnected { session.createRoom(name) }
    }

    fun joinRoom() {
        val name = prefs.displayName.value.trim()
        val code = _roomCodeInput.value
        val problems = roomFormProblems(name, code)
        _formProblems.value = problems
        if (problems.isNotEmpty()) return
        whenConnected { session.joinRoom(code, name) }
    }

    fun leaveRoom() {
        session.leaveRoom()
        _roomCodeInput.value = ""
    }

    fun cancelJoin() = session.cancelJoin()

    fun approveJoin(userId: String) = session.approveJoin(userId)

    fun rejectJoin(userId: String) = session.rejectJoin(userId)

    fun approveSuggestion(id: String) = session.approveSuggestion(id)

    fun rejectSuggestion(id: String) = session.rejectSuggestion(id)

    fun kickUser(userId: String) = session.kickUser(userId)

    fun blockAndKick(userId: String, username: String) {
        prefs.blockName(username)
        session.kickUser(userId, "Blocked by host")
    }

    fun transferHost(userId: String) = session.transferHost(userId)

    fun requestSync() = session.requestSync()

    fun syncWithHostNow() = bridge.syncWithHostNow()

    fun suggestCurrentTrack(): Boolean {
        val pState = playbackController.playbackState.value
        val item = pState.currentMediaItem ?: return false
        val id = item.mediaId.trim()
        if (id.isEmpty()) return false
        val meta = item.mediaMetadata
        session.suggestTrack(
            RoomTrack(
                id = id,
                title = meta.title?.toString().orEmpty(),
                artist = meta.artist?.toString().orEmpty(),
                album = meta.albumTitle?.toString().orEmpty(),
                durationMs = pState.duration.coerceAtLeast(0L),
                thumbnail = meta.artworkUri?.toString().orEmpty(),
            ),
        )
        return true
    }

    fun clearError() = session.clearError()

    fun setServerUrl(url: String): Boolean {
        if (!isValidServerUrl(url)) return false
        prefs.setServerUrl(url)
        // Reconnect against the new server if currently connected/connecting and not in a room
        if (!room.value.inRoom && (room.value.isConnected || room.value.connection is RoomConnection.Connecting)) {
            disconnect()
            connect()
        }
        return true
    }

    fun useDefaultServer() {
        prefs.useDefaultServer()
        if (!room.value.inRoom && (room.value.isConnected || room.value.connection is RoomConnection.Connecting)) {
            disconnect()
            connect()
        }
    }

    fun handleIncomingLink(uri: Uri?): Boolean {
        if (uri == null) return false
        val code = roomCodeFromText(uri.toString()) ?: return false
        val currentRoom = room.value
        if (currentRoom.inRoom) return currentRoom.roomCode == code
        _roomCodeInput.value = code
        _formProblems.update { it - RoomFormProblem.CODE_INCOMPLETE }
        if (prefs.displayName.value.isBlank()) {
            _formProblems.update { it + RoomFormProblem.NAME_MISSING }
        }
        _incomingDeepLinkCode.value = code
        if (currentRoom.connection is RoomConnection.Disconnected || currentRoom.connection is RoomConnection.Failed) {
            connect()
        }
        return true
    }

    fun consumeIncomingDeepLinkCode() {
        _incomingDeepLinkCode.value = null
    }

    private fun whenConnected(action: () -> Unit) {
        if (room.value.isConnected) {
            action()
            return
        }
        if (pendingActionJob?.isActive == true) return
        pendingActionJob = scope.launch {
            _connectingForAction.value = true
            try {
                if (room.value.connection !is RoomConnection.Connecting) {
                    session.connect()
                }
                val connected = withTimeoutOrNull(CONNECT_WAIT_MS) {
                    room.map { it.connection }
                        .dropWhile { it is RoomConnection.Disconnected || it is RoomConnection.Failed }
                        .first { it !is RoomConnection.Connecting } is RoomConnection.Connected
                }
                if (connected == true) {
                    action()
                }
            } finally {
                _connectingForAction.value = false
            }
        }
    }

    companion object {
        private const val CONNECT_WAIT_MS = 20_000L
    }
}
