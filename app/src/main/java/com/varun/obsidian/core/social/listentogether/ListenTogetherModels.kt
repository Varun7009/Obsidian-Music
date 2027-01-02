package com.varun.obsidian.core.social.listentogether

import java.net.URI

const val LISTEN_TOGETHER_APP_PATH = "listen-together"
const val ROOM_CODE_LENGTH = 8
const val MAX_LISTEN_TOGETHER_USERNAME_LENGTH = ObsidianRoomGuard.MAX_DISPLAY_NAME_LENGTH
const val WAIT_FOR_HOST_MARKER = "__OB_WAIT_HOST__"

private val ROOM_CODE_REGEX = Regex("[A-Za-z0-9]{$ROOM_CODE_LENGTH}")
private val WHITESPACE_REGEX = Regex("\\s+")

sealed interface RoomConnection {
    data object Disconnected : RoomConnection
    data object Connecting : RoomConnection
    data class Connected(val serverVersion: String) : RoomConnection
    data class Failed(val reason: String) : RoomConnection
}

data class RoomMember(
    val userId: String,
    val username: String,
    val isHost: Boolean,
    val isConnected: Boolean,
    val isBuffering: Boolean = false,
)

data class RoomJoinRequest(
    val userId: String,
    val username: String,
)

data class RoomTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val thumbnail: String = "",
)

data class RoomSuggestion(
    val suggestionId: String,
    val fromUsername: String,
    val track: RoomTrack,
)

data class ListenTogetherRoom(
    val connection: RoomConnection = RoomConnection.Disconnected,
    val roomCode: String? = null,
    val selfUserId: String = "",
    val isHost: Boolean = false,
    val members: List<RoomMember> = emptyList(),
    val joinRequests: List<RoomJoinRequest> = emptyList(),
    val suggestions: List<RoomSuggestion> = emptyList(),
    val currentTrack: RoomTrack? = null,
    val queue: List<RoomTrack> = emptyList(),
    val isPlaying: Boolean = false,
    val position: Long = 0L,
    val volume: Float? = null,
    val waitingFor: List<String> = emptyList(),
    val waitingForHostToLoad: Boolean = false,
    val pendingJoinCode: String? = null,
    val error: String? = null,
) {
    val inRoom: Boolean get() = roomCode != null
    val isConnected: Boolean get() = connection is RoomConnection.Connected
    val waitingForNames: List<String>
        get() = waitingFor.mapNotNull { id -> members.firstOrNull { it.userId == id }?.username }
}

enum class RoomFormProblem {
    NAME_MISSING,
    CODE_INCOMPLETE,
}

fun listenTogetherLink(roomCode: String): String =
    "obsidian://$LISTEN_TOGETHER_APP_PATH?code=${roomCode.trim().uppercase()}"

fun normalizedRoomCode(code: String?): String? =
    code?.trim()?.takeIf { ROOM_CODE_REGEX.matches(it) }?.uppercase()

/**
 * Extracts a valid 8-character room code from bare codes or Obsidian Music invite links.
 */
fun roomCodeFromText(text: String): String? {
    val trimmed = text.trim()
    normalizedRoomCode(trimmed)?.let { return it }
    return trimmed
        .split(WHITESPACE_REGEX)
        .filter { "://" in it }
        .firstNotNullOfOrNull(::roomCodeFromLink)
}

private fun roomCodeFromLink(link: String): String? {
    val uri = runCatching { URI(link) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    val host = uri.host?.lowercase().orEmpty()
    val isRoomLink = scheme == "obsidian" && host == LISTEN_TOGETHER_APP_PATH
    if (!isRoomLink) return null
    val query = uri.rawQuery.orEmpty()
    val code = query.split('&')
        .mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null else pair.substring(0, idx) to pair.substring(idx + 1)
        }
        .firstOrNull { (k, _) -> k.equals("code", ignoreCase = true) }
        ?.second
    return normalizedRoomCode(code)
}

fun roomFormProblems(displayName: String, roomCode: String? = null): Set<RoomFormProblem> = buildSet {
    if (displayName.isBlank()) add(RoomFormProblem.NAME_MISSING)
    if (roomCode != null && normalizedRoomCode(roomCode) == null) add(RoomFormProblem.CODE_INCOMPLETE)
}

/**
 * Preserves the host's exact queue order starting at [currentTrack], preventing previously
 * played tracks from being scrambled into upcoming slots.
 */
fun canonicalQueueFromHost(
    currentTrack: RoomTrack,
    roomQueue: List<RoomTrack>,
): List<RoomTrack> {
    val cleanQueue = roomQueue.filter { it.id.isNotBlank() }.distinctBy { it.id }
    val currentIdx = cleanQueue.indexOfFirst { it.id == currentTrack.id }
    return if (currentIdx >= 0) {
        cleanQueue.drop(currentIdx)
    } else {
        (listOf(currentTrack) + cleanQueue.filter { it.id != currentTrack.id })
            .filter { it.id.isNotBlank() }
            .distinctBy { it.id }
    }
}

fun isValidServerUrl(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return true // empty means use default
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase() ?: return false
    return (scheme == "wss" || scheme == "ws") && !uri.host.isNullOrBlank()
}
