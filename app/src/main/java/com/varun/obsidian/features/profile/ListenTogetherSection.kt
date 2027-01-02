package com.varun.obsidian.features.profile

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.HowToReg
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.varun.obsidian.core.components.ObsidianDialog
import com.varun.obsidian.core.components.ObsidianSwitch
import com.varun.obsidian.core.social.listentogether.ListenTogetherManager
import com.varun.obsidian.core.social.listentogether.ListenTogetherPrefs
import com.varun.obsidian.core.social.listentogether.MAX_LISTEN_TOGETHER_USERNAME_LENGTH
import com.varun.obsidian.core.social.listentogether.ROOM_CODE_LENGTH
import com.varun.obsidian.core.social.listentogether.RoomConnection
import com.varun.obsidian.core.social.listentogether.RoomFormProblem
import com.varun.obsidian.core.social.listentogether.RoomJoinRequest
import com.varun.obsidian.core.social.listentogether.RoomMember
import com.varun.obsidian.core.social.listentogether.RoomSuggestion
import com.varun.obsidian.core.social.listentogether.RoomTrack
import com.varun.obsidian.core.social.listentogether.isValidServerUrl
import com.varun.obsidian.core.social.listentogether.listenTogetherLink
import com.varun.obsidian.theme.ObsidianChrome
import kotlin.math.abs

private val AvatarPalette = listOf(
    Color(0xFF6366F1),
    Color(0xFFEC4899),
    Color(0xFF14B8A6),
    Color(0xFFF59E0B),
    Color(0xFF8B5CF6),
    Color(0xFF10B981),
    Color(0xFF3B82F6),
    Color(0xFFEF4444),
)

private fun avatarTintFor(id: String): Color =
    AvatarPalette[abs(id.hashCode()) % AvatarPalette.size]

private fun avatarInitial(name: String): String =
    name.trim().firstOrNull()?.uppercase() ?: "?"

private fun formatRoomCode(code: String): String =
    if (code.length == ROOM_CODE_LENGTH) "${code.substring(0, 4)} ${code.substring(4)}" else code

@Composable
internal fun ListenTogetherSection(
    manager: ListenTogetherManager,
    onShowMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    val room by manager.room.collectAsStateWithLifecycle()
    val isDesynced by manager.isDesyncedFromHost.collectAsStateWithLifecycle()
    val displayName by manager.prefs.displayName.collectAsStateWithLifecycle()
    val roomCodeInput by manager.roomCodeInput.collectAsStateWithLifecycle()
    val formProblems by manager.formProblems.collectAsStateWithLifecycle()
    val connectingForAction by manager.connectingForAction.collectAsStateWithLifecycle()

    val serverUrl by manager.prefs.serverUrl.collectAsStateWithLifecycle()
    val autoApproveJoins by manager.prefs.autoApproveJoins.collectAsStateWithLifecycle()
    val autoApproveSuggestions by manager.prefs.autoApproveSuggestions.collectAsStateWithLifecycle()
    val followHostVolume by manager.prefs.followHostVolume.collectAsStateWithLifecycle()
    val waitForHostToLoad by manager.prefs.waitForHostToLoad.collectAsStateWithLifecycle()
    val blockedNames by manager.prefs.blockedNames.collectAsStateWithLifecycle()

    var managingMember by remember { mutableStateOf<RoomMember?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var serverDraft by remember(serverUrl) { mutableStateOf(serverUrl) }
    var serverUrlError by remember { mutableStateOf<String?>(null) }

    val cardBg = ObsidianChrome.neutral(Color(0xFF141417), Color(0xFFEDE8DF))
    val elevatedBg = ObsidianChrome.neutral(Color(0xFF1C1C21), Color(0xFFE4DDD1))
    val mutedInk = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54))
    val accent = Color(0xFF22C55E)

    val connectionColor = when (room.connection) {
        is RoomConnection.Connected -> accent
        is RoomConnection.Connecting -> Color(0xFFF59E0B)
        is RoomConnection.Failed -> Color(0xFFEF4444)
        is RoomConnection.Disconnected -> mutedInk
    }
    val connectionText = when (val c = room.connection) {
        is RoomConnection.Connected -> if (c.serverVersion.isNotBlank()) "Connected · v${c.serverVersion}" else "Connected"
        is RoomConnection.Connecting -> "Connecting…"
        is RoomConnection.Failed -> c.reason
        is RoomConnection.Disconnected -> "Not connected to room server"
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // ── Connection Status Bar ──
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(cardBg)
                .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(connectionColor),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = connectionText,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontWeight = FontWeight.Medium,
                    fontSize = 12.5.sp,
                ),
                color = if (room.connection is RoomConnection.Failed) Color(0xFFF87171) else ObsidianChrome.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            when (room.connection) {
                is RoomConnection.Disconnected,
                is RoomConnection.Failed -> {
                    TextButton(
                        onClick = { manager.connect() },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    ) {
                        Text("Connect", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = ObsidianChrome.ink)
                    }
                }
                is RoomConnection.Connected -> {
                    if (!room.inRoom) {
                        TextButton(
                            onClick = { manager.disconnect() },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        ) {
                            Text("Disconnect", fontSize = 12.sp, color = mutedInk)
                        }
                    }
                }
                is RoomConnection.Connecting -> {
                    CircularProgressIndicator(
                        color = connectionColor,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        // ── Transient Error Banner ──
        AnimatedVisibility(
            visible = room.error != null,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFFEF4444).copy(alpha = 0.14f))
                    .border(1.dp, Color(0xFFEF4444).copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = room.error.orEmpty(),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                    color = Color(0xFFFCA5A5),
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = { manager.clearError() },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Dismiss error",
                        tint = Color(0xFFFCA5A5),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        if (!room.inRoom) {
            // ── Entry State: Create or Join ──
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(cardBg)
                    .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.08f), RoundedCornerShape(20.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(ObsidianChrome.ink.copy(alpha = 0.10f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Group,
                            contentDescription = null,
                            tint = ObsidianChrome.ink,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Listen Together",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                            ),
                            color = ObsidianChrome.ink,
                        )
                        Text(
                            text = "Sync playback live with friends in a shared room",
                            style = MaterialTheme.typography.bodySmall,
                            color = mutedInk,
                        )
                    }
                }

                OutlinedTextField(
                    value = displayName,
                    onValueChange = { manager.onDisplayNameChange(it) },
                    label = { Text("Your name") },
                    placeholder = { Text("How others see you") },
                    singleLine = true,
                    isError = RoomFormProblem.NAME_MISSING in formProblems,
                    supportingText = if (RoomFormProblem.NAME_MISSING in formProblems) {
                        { Text("Enter a display name first") }
                    } else null,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words,
                        imeAction = ImeAction.Done,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ObsidianChrome.ink,
                        unfocusedBorderColor = ObsidianChrome.ink.copy(alpha = 0.18f),
                        focusedTextColor = ObsidianChrome.ink,
                        unfocusedTextColor = ObsidianChrome.ink,
                        focusedLabelColor = ObsidianChrome.ink,
                        unfocusedLabelColor = mutedInk,
                        cursorColor = ObsidianChrome.ink,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                Text(
                    text = "${displayName.length}/$MAX_LISTEN_TOGETHER_USERNAME_LENGTH",
                    style = MaterialTheme.typography.labelSmall,
                    color = mutedInk,
                    modifier = Modifier.align(Alignment.End),
                )

                Button(
                    onClick = { manager.createRoom() },
                    enabled = !connectingForAction && room.pendingJoinCode == null,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ObsidianChrome.ink,
                        contentColor = ObsidianChrome.background,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    if (connectingForAction) {
                        CircularProgressIndicator(
                            color = ObsidianChrome.background,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text("Connecting…", fontWeight = FontWeight.SemiBold)
                    } else {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Create Room", fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
                    }
                }
            }

            // ── Join Room Card ──
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(cardBg)
                    .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.08f), RoundedCornerShape(20.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Join a Room",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.5.sp,
                    ),
                    color = ObsidianChrome.ink,
                )

                if (room.pendingJoinCode != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(elevatedBg)
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            color = ObsidianChrome.ink,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Waiting for host approval",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = ObsidianChrome.ink,
                            )
                            Text(
                                text = "Room ${formatRoomCode(room.pendingJoinCode.orEmpty())}",
                                style = MaterialTheme.typography.bodySmall,
                                color = mutedInk,
                            )
                        }
                        TextButton(onClick = { manager.cancelJoin() }) {
                            Text("Cancel", color = Color(0xFFEF4444), fontWeight = FontWeight.SemiBold)
                        }
                    }
                } else {
                    OutlinedTextField(
                        value = roomCodeInput,
                        onValueChange = { manager.onRoomCodeChange(it) },
                        label = { Text("Room code or invite link") },
                        placeholder = { Text("8-character code") },
                        singleLine = true,
                        isError = RoomFormProblem.CODE_INCOMPLETE in formProblems,
                        supportingText = if (RoomFormProblem.CODE_INCOMPLETE in formProblems) {
                            { Text("Enter a valid $ROOM_CODE_LENGTH-character room code") }
                        } else null,
                        trailingIcon = {
                            IconButton(
                                onClick = {
                                    val pasted = clipboard.getText()?.text.orEmpty()
                                    if (pasted.isNotBlank()) {
                                        manager.onRoomCodeChange(pasted)
                                    } else {
                                        onShowMessage("Clipboard is empty")
                                    }
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ContentPaste,
                                    contentDescription = "Paste code",
                                    tint = mutedInk,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Characters,
                            imeAction = ImeAction.Go,
                        ),
                        keyboardActions = KeyboardActions(onGo = { manager.joinRoom() }),
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ObsidianChrome.ink,
                            unfocusedBorderColor = ObsidianChrome.ink.copy(alpha = 0.18f),
                            focusedTextColor = ObsidianChrome.ink,
                            unfocusedTextColor = ObsidianChrome.ink,
                            focusedLabelColor = ObsidianChrome.ink,
                            unfocusedLabelColor = mutedInk,
                            cursorColor = ObsidianChrome.ink,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    OutlinedButton(
                        onClick = { manager.joinRoom() },
                        enabled = !connectingForAction,
                        shape = RoundedCornerShape(14.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, ObsidianChrome.ink.copy(alpha = 0.25f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                    ) {
                        Text("Join Room", color = ObsidianChrome.ink, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
                    }
                }
            }
        } else {
            // ── Active Room UI ──
            val code = room.roomCode.orEmpty()
            RoomCodePosterCard(
                roomCode = code,
                isHost = room.isHost,
                memberCount = room.members.size,
                cardBg = cardBg,
                elevatedBg = elevatedBg,
                mutedInk = mutedInk,
                onCopy = {
                    clipboard.setText(AnnotatedString(code))
                    onShowMessage("Room code copied")
                },
                onShare = {
                    val shareText = "Join my Listen Together room on Obsidian Music!\nCode: $code\n${listenTogetherLink(code)}"
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, shareText)
                    }
                    context.startActivity(Intent.createChooser(intent, "Share Room"))
                },
            )

            // Waiting for host to load banner (joiners only)
            AnimatedVisibility(visible = waitForHostToLoad && room.waitingForHostToLoad && !room.isHost) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(ObsidianChrome.ink.copy(alpha = 0.08f))
                        .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.16f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        color = ObsidianChrome.ink,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "Waiting for host to load…",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = ObsidianChrome.ink,
                    )
                }
            }

            // Buffer Barrier Banner
            AnimatedVisibility(visible = room.waitingForNames.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFFF59E0B).copy(alpha = 0.14f))
                        .border(1.dp, Color(0xFFF59E0B).copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        color = Color(0xFFF59E0B),
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "Waiting for ${room.waitingForNames.joinToString(", ")} to buffer…",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = Color(0xFFFCD34D),
                    )
                }
            }

            // Current Room Track Card
            RoomNowPlayingCard(
                track = room.currentTrack,
                isPlaying = room.isPlaying,
                isHost = room.isHost,
                isDesynced = isDesynced,
                queueSize = room.queue.size,
                cardBg = cardBg,
                elevatedBg = elevatedBg,
                mutedInk = mutedInk,
                onSyncNow = {
                    manager.syncWithHostNow()
                    onShowMessage("Syncing song & timeline with host…")
                },
                onSuggestCurrent = {
                    if (manager.suggestCurrentTrack()) {
                        onShowMessage("Suggestion sent to host")
                    } else {
                        onShowMessage("Play a song first to suggest it")
                    }
                },
            )

            // Host-only Join Requests
            if (room.isHost && room.joinRequests.isNotEmpty()) {
                JoinRequestsCard(
                    requests = room.joinRequests,
                    cardBg = cardBg,
                    mutedInk = mutedInk,
                    onApprove = { manager.approveJoin(it) },
                    onReject = { manager.rejectJoin(it) },
                )
            }

            // Host-only Track Suggestions
            if (room.isHost && room.suggestions.isNotEmpty()) {
                SuggestionsCard(
                    suggestions = room.suggestions,
                    cardBg = cardBg,
                    mutedInk = mutedInk,
                    onApprove = { manager.approveSuggestion(it) },
                    onReject = { manager.rejectSuggestion(it) },
                )
            }

            // Members List
            MembersCard(
                members = room.members,
                selfUserId = room.selfUserId,
                isHost = room.isHost,
                cardBg = cardBg,
                mutedInk = mutedInk,
                onManageMember = { managingMember = it },
            )

            // Leave Room Button
            OutlinedButton(
                onClick = { manager.leaveRoom() },
                shape = RoundedCornerShape(14.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.45f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFEF4444)),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
            ) {
                Icon(Icons.AutoMirrored.Rounded.ExitToApp, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Leave Room", fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
            }
        }

        // ── Room & Server Settings (Collapsible) ──
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(cardBg)
                .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.06f), RoundedCornerShape(20.dp)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showSettings = !showSettings }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Dns,
                    contentDescription = null,
                    tint = ObsidianChrome.ink,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Room Settings",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                        ),
                        color = ObsidianChrome.ink,
                    )
                    Text(
                        text = if (serverUrl.isBlank()) "Default room server" else "Custom server",
                        style = MaterialTheme.typography.bodySmall,
                        color = mutedInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    imageVector = if (showSettings) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = mutedInk,
                )
            }

            AnimatedVisibility(
                visible = showSettings,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                ) {
                    HorizontalDivider(
                        color = ObsidianChrome.ink.copy(alpha = 0.06f),
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = serverDraft,
                            onValueChange = {
                                serverDraft = it
                                serverUrlError = null
                            },
                            label = { Text("Server URL (optional)") },
                            placeholder = { Text(ListenTogetherPrefs.DEFAULT_SERVER_URL) },
                            singleLine = true,
                            isError = serverUrlError != null,
                            supportingText = serverUrlError?.let { err -> { Text(err) } },
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = ObsidianChrome.ink,
                                unfocusedBorderColor = ObsidianChrome.ink.copy(alpha = 0.18f),
                                focusedTextColor = ObsidianChrome.ink,
                                unfocusedTextColor = ObsidianChrome.ink,
                                focusedLabelColor = ObsidianChrome.ink,
                                unfocusedLabelColor = mutedInk,
                                cursorColor = ObsidianChrome.ink,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = {
                                    if (manager.setServerUrl(serverDraft)) {
                                        serverUrlError = null
                                        onShowMessage("Server URL saved")
                                    } else {
                                        serverUrlError = "Use a valid ws:// or wss:// URL"
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ObsidianChrome.ink,
                                    contentColor = ObsidianChrome.background,
                                ),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Save Server", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                            if (serverUrl.isNotBlank()) {
                                OutlinedButton(
                                    onClick = {
                                        serverDraft = ""
                                        serverUrlError = null
                                        manager.useDefaultServer()
                                        onShowMessage("Reset to default server")
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Use Default", fontSize = 13.sp, color = ObsidianChrome.ink)
                                }
                            }
                        }
                    }

                    HorizontalDivider(
                        color = ObsidianChrome.ink.copy(alpha = 0.06f),
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    LtToggleRow(
                        icon = Icons.Rounded.HowToReg,
                        title = "Auto-approve joins",
                        subtitle = "Let anyone with the code enter right away",
                        checked = autoApproveJoins,
                        onCheckedChange = { manager.prefs.setAutoApproveJoins(it) },
                    )
                    HorizontalDivider(
                        color = ObsidianChrome.ink.copy(alpha = 0.06f),
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    LtToggleRow(
                        icon = Icons.Rounded.QueueMusic,
                        title = "Auto-approve suggestions",
                        subtitle = "Accept song suggestions automatically",
                        checked = autoApproveSuggestions,
                        onCheckedChange = { manager.prefs.setAutoApproveSuggestions(it) },
                    )
                    HorizontalDivider(
                        color = ObsidianChrome.ink.copy(alpha = 0.06f),
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    LtToggleRow(
                        icon = Icons.Rounded.VolumeUp,
                        title = "Follow host volume",
                        subtitle = "Match host player volume when sent by the room",
                        checked = followHostVolume,
                        onCheckedChange = { manager.prefs.setFollowHostVolume(it) },
                    )
                    HorizontalDivider(
                        color = ObsidianChrome.ink.copy(alpha = 0.06f),
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    LtToggleRow(
                        icon = Icons.Rounded.Sync,
                        title = "Wait for host to load",
                        subtitle = "Hold playback until host finishes loading a song",
                        checked = waitForHostToLoad,
                        onCheckedChange = { manager.prefs.setWaitForHostToLoad(it) },
                    )

                    if (blockedNames.isNotEmpty()) {
                        HorizontalDivider(
                            color = ObsidianChrome.ink.copy(alpha = 0.06f),
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "Blocked Names",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = ObsidianChrome.ink,
                            )
                            blockedNames.forEach { blocked ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(elevatedBg)
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = blocked,
                                        color = ObsidianChrome.ink,
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(
                                        onClick = { manager.prefs.unblockName(blocked) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    ) {
                                        Text("Unblock", fontSize = 12.5.sp, color = ObsidianChrome.ink)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Obsidian-only protection note
        Text(
            text = "Protected for Obsidian Music listeners only. Only track IDs and playback sync state are shared — audio streams directly on each device.",
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 16.sp),
            color = mutedInk.copy(alpha = 0.85f),
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }

    // ── Host Member Actions Dialog ──
    managingMember?.let { member ->
        ObsidianDialog(
            useLightThemePalette = true,
            onDismissRequest = { managingMember = null },
            containerColor = Color.Black,
            borderColor = Color.White.copy(alpha = 0.10f),
            title = member.username,
            confirmText = "Done",
            dismissText = "Close",
            onConfirm = { managingMember = null },
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MemberActionRow(
                        icon = Icons.Rounded.Star,
                        label = "Transfer Host",
                        color = Color(0xFFF59E0B),
                        onClick = {
                            manager.transferHost(member.userId)
                            managingMember = null
                            onShowMessage("Transferred host to ${member.username}")
                        },
                    )
                    MemberActionRow(
                        icon = Icons.Rounded.PersonRemove,
                        label = "Kick from Room",
                        color = Color(0xFFEF4444),
                        onClick = {
                            manager.kickUser(member.userId)
                            managingMember = null
                        },
                    )
                    MemberActionRow(
                        icon = Icons.Rounded.Block,
                        label = "Block & Kick",
                        color = Color(0xFFDC2626),
                        onClick = {
                            manager.blockAndKick(member.userId, member.username)
                            managingMember = null
                            onShowMessage("Blocked ${member.username}")
                        },
                    )
                }
            },
        )
    }
}

@Composable
private fun RoomCodePosterCard(
    roomCode: String,
    isHost: Boolean,
    memberCount: Int,
    cardBg: Color,
    elevatedBg: Color,
    mutedInk: Color,
    onCopy: () -> Unit,
    onShare: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(cardBg)
            .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.10f), RoundedCornerShape(22.dp))
            .padding(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (isHost) Color(0xFFF59E0B).copy(alpha = 0.18f) else ObsidianChrome.ink.copy(alpha = 0.10f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = if (isHost) "HOST" else "GUEST",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                    color = if (isHost) Color(0xFFF59E0B) else ObsidianChrome.ink,
                )
            }
            Text(
                text = "$memberCount ${if (memberCount == 1) "listener" else "listeners"}",
                style = MaterialTheme.typography.bodySmall,
                color = mutedInk,
            )
        }

        Text(
            text = formatRoomCode(roomCode),
            style = MaterialTheme.typography.headlineMedium.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 3.sp,
            ),
            color = ObsidianChrome.ink,
            textAlign = TextAlign.Center,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onCopy,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = elevatedBg,
                    contentColor = ObsidianChrome.ink,
                ),
                modifier = Modifier
                    .weight(1f)
                    .height(42.dp),
            ) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Copy", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
            }
            Button(
                onClick = onShare,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ObsidianChrome.ink,
                    contentColor = ObsidianChrome.background,
                ),
                modifier = Modifier
                    .weight(1f)
                    .height(42.dp),
            ) {
                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Share", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
            }
        }
    }
}

@Composable
private fun RoomNowPlayingCard(
    track: RoomTrack?,
    isPlaying: Boolean,
    isHost: Boolean,
    isDesynced: Boolean,
    queueSize: Int,
    cardBg: Color,
    elevatedBg: Color,
    mutedInk: Color,
    onSyncNow: () -> Unit,
    onSuggestCurrent: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(cardBg)
            .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.08f), RoundedCornerShape(20.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (track != null && track.thumbnail.isNotBlank()) {
                AsyncImage(
                    model = track.thumbnail,
                    contentDescription = track.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(10.dp)),
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(elevatedBg),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = mutedInk)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track?.title?.ifBlank { "Untitled track" } ?: "Nothing playing yet",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = ObsidianChrome.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = when {
                        track == null -> if (isHost) "Start playing any song to sync the room" else "Waiting for the host to start a song"
                        else -> "${track.artist.ifBlank { "Unknown artist" }} · ${if (isPlaying) "Playing" else "Paused"}${if (queueSize > 0) " · $queueSize queued" else ""}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = mutedInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (!isHost) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onSyncNow,
                    shape = RoundedCornerShape(12.dp),
                    border = if (isDesynced) androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFF59E0B)) else ButtonDefaults.outlinedButtonBorder(),
                    colors = if (isDesynced) {
                        ButtonDefaults.outlinedButtonColors(
                            containerColor = Color(0xFFF59E0B).copy(alpha = 0.16f),
                            contentColor = Color(0xFFFCD34D),
                        )
                    } else ButtonDefaults.outlinedButtonColors(),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        Icons.Rounded.Sync,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = if (isDesynced) Color(0xFFFCD34D) else ObsidianChrome.ink,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (isDesynced) "Resync" else "Sync Now",
                        fontSize = 13.sp,
                        color = if (isDesynced) Color(0xFFFCD34D) else ObsidianChrome.ink,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                OutlinedButton(
                    onClick = onSuggestCurrent,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.QueueMusic, contentDescription = null, modifier = Modifier.size(16.dp), tint = ObsidianChrome.ink)
                    Spacer(Modifier.width(6.dp))
                    Text("Suggest Song", fontSize = 13.sp, color = ObsidianChrome.ink, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun JoinRequestsCard(
    requests: List<RoomJoinRequest>,
    cardBg: Color,
    mutedInk: Color,
    onApprove: (String) -> Unit,
    onReject: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(cardBg)
            .border(1.dp, Color(0xFFF59E0B).copy(alpha = 0.28f), RoundedCornerShape(20.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "JOIN REQUESTS (${requests.size})",
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
            ),
            color = Color(0xFFF59E0B),
        )
        requests.forEach { req ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MemberAvatar(id = req.userId, name = req.username)
                Spacer(Modifier.width(10.dp))
                Text(
                    text = req.username,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = ObsidianChrome.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { onReject(req.userId) }) {
                    Icon(Icons.Rounded.Close, contentDescription = "Decline", tint = Color(0xFFEF4444))
                }
                IconButton(onClick = { onApprove(req.userId) }) {
                    Icon(Icons.Rounded.Check, contentDescription = "Approve", tint = Color(0xFF22C55E))
                }
            }
        }
    }
}

@Composable
private fun SuggestionsCard(
    suggestions: List<RoomSuggestion>,
    cardBg: Color,
    mutedInk: Color,
    onApprove: (String) -> Unit,
    onReject: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(cardBg)
            .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.08f), RoundedCornerShape(20.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "TRACK SUGGESTIONS (${suggestions.size})",
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
            ),
            color = mutedInk,
        )
        suggestions.forEach { sug ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (sug.track.thumbnail.isNotBlank()) {
                    AsyncImage(
                        model = sug.track.thumbnail,
                        contentDescription = sug.track.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(8.dp)),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(ObsidianChrome.ink.copy(alpha = 0.08f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = mutedInk, modifier = Modifier.size(18.dp))
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = sug.track.title,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = ObsidianChrome.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${sug.track.artist} · from ${sug.fromUsername}",
                        style = MaterialTheme.typography.bodySmall,
                        color = mutedInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = { onReject(sug.suggestionId) }) {
                    Icon(Icons.Rounded.Close, contentDescription = "Decline suggestion", tint = Color(0xFFEF4444))
                }
                IconButton(onClick = { onApprove(sug.suggestionId) }) {
                    Icon(Icons.Rounded.Check, contentDescription = "Approve suggestion", tint = Color(0xFF22C55E))
                }
            }
        }
    }
}

@Composable
private fun MembersCard(
    members: List<RoomMember>,
    selfUserId: String,
    isHost: Boolean,
    cardBg: Color,
    mutedInk: Color,
    onManageMember: (RoomMember) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(cardBg)
            .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.08f), RoundedCornerShape(20.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "MEMBERS (${members.size})",
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
            ),
            color = mutedInk,
        )
        members.forEach { member ->
            val isSelf = member.userId == selfUserId
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MemberAvatar(id = member.userId, name = member.username)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = if (isSelf) "${member.username} (You)" else member.username,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = ObsidianChrome.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (member.isHost) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFFF59E0B).copy(alpha = 0.16f))
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = "HOST",
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFF59E0B),
                                )
                            }
                        }
                    }
                    val subtitle = when {
                        !member.isConnected -> "Offline"
                        member.isBuffering -> "Buffering…"
                        else -> "Synced"
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                        color = when {
                            !member.isConnected -> Color(0xFFEF4444)
                            member.isBuffering -> Color(0xFFF59E0B)
                            else -> Color(0xFF22C55E)
                        },
                    )
                }
                if (isHost && !isSelf) {
                    IconButton(onClick = { onManageMember(member) }) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "Manage ${member.username}",
                            tint = mutedInk,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MemberAvatar(id: String, name: String) {
    val tint = avatarTintFor(id)
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(tint.copy(alpha = 0.22f)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = avatarInitial(name),
            color = tint,
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
        )
    }
}

@Composable
private fun LtToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = ObsidianChrome.ink,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = ObsidianChrome.ink,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = ObsidianChrome.neutral(Color(0xFF8E95A5), Color(0xFF5F5B54)),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(10.dp))
        ObsidianSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            activeColor = ObsidianChrome.ink,
        )
    }
}

@Composable
private fun MemberActionRow(
    icon: ImageVector,
    label: String,
    color: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(color.copy(alpha = 0.12f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            text = label,
            color = color,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
        )
    }
}
