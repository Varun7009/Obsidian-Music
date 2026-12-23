package com.varun.obsidian.core.components

import com.varun.obsidian.theme.ObsidianChrome
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.*
import com.varun.obsidian.core.components.ObsidianDialog
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.features.player.PlayerActionViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackActionRow(
    track: SearchResult,
    modifier: Modifier = Modifier,
    iconSize: Dp = 18.dp,
    spacing: Dp = 8.dp,
    showLikeButton: Boolean = true,
    extraMenuItems: (@Composable ColumnScope.(() -> Unit) -> Unit)? = null,
    trackActionViewModel: TrackActionViewModel = hiltViewModel(),
    playerActionViewModel: PlayerActionViewModel = hiltViewModel(),
    overflowTint: Color = Color(0xFF94A3B8)
) {
    // Queue state
    // We need to collect the playback state to know if it's queued
    // But for performance, it's better if we just do a quick check and rely on a simpler state,
    // or just let the viewmodel expose it. Actually, we can just use a local mutableState to avoid expensive recompositions of the whole list.
    var isQueued by remember { mutableStateOf(trackActionViewModel.isQueued(track.videoId)) }
    var showRemoveQueuePopup by remember { mutableStateOf(false) }

    // Download state
    val context = androidx.compose.ui.platform.LocalContext.current
    var isDownloadTriggered by remember { mutableStateOf(false) }
    var showDownloadSheet by remember { mutableStateOf(false) }
    val downloadFolders by playerActionViewModel.downloadFolders.collectAsStateWithLifecycle()
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }

    // Playlist state
    var showPlaylistSheet by remember { mutableStateOf(false) }
    val playlists by playerActionViewModel.playlists.collectAsStateWithLifecycle()
    var showNewPlaylistDialog by remember { mutableStateOf(false) }
    var newPlaylistName by remember { mutableStateOf("") }

    var showMenu by remember { mutableStateOf(false) }

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(spacing),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 1. Like Button
        if (showLikeButton) {
            LikeButton(
                track = track,
                iconSize = iconSize,
                showBackground = false
            )
        }

        // 2. 3-Dot Options Button
        Box(contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(iconSize + 12.dp)
                    .clip(CircleShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        isQueued = trackActionViewModel.isQueued(track.videoId)
                        showMenu = true
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "Options",
                    tint = overflowTint,
                    modifier = Modifier.size(iconSize + 2.dp)
                )
            }

            DropdownMenu(
                expanded = showMenu,
                onDismissRequest = { showMenu = false },
                modifier = Modifier
                    .background(ObsidianChrome.neutral(Color(0xFF1E212E), LightModalStyle.surface), RoundedCornerShape(16.dp))
                    .border(BorderStroke(1.dp, ObsidianChrome.neutral(Color.White.copy(alpha = 0.08f), LightModalStyle.border)), RoundedCornerShape(16.dp))
            ) {
                // Queue Option
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (isQueued) "Remove from Queue" else "Add to Queue",
                            color = ObsidianChrome.neutral(Color.White, LightModalStyle.title),
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (isQueued) Icons.Rounded.Check else Icons.Rounded.QueueMusic,
                            contentDescription = null,
                            tint = if (isQueued) MaterialTheme.colorScheme.primary else Color.White
                        )
                    },
                    onClick = {
                        showMenu = false
                        if (isQueued) {
                            showRemoveQueuePopup = true
                        } else {
                            trackActionViewModel.addToQueue(track)
                            isQueued = true
                        }
                    }
                )

                // Download Option
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (isDownloadTriggered) "Downloaded" else "Download",
                            color = ObsidianChrome.neutral(Color.White, LightModalStyle.title),
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (isDownloadTriggered) Icons.Rounded.Check else Icons.Rounded.FileDownload,
                            contentDescription = null,
                            tint = if (isDownloadTriggered) MaterialTheme.colorScheme.primary else Color.White
                        )
                    },
                    onClick = {
                        showMenu = false
                        showDownloadSheet = true
                    }
                )

                // Add to Playlist Option
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "Add to Playlist",
                            color = ObsidianChrome.neutral(Color.White, LightModalStyle.title),
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            tint = ObsidianChrome.neutral(Color.White, LightModalStyle.title)
                        )
                    },
                    onClick = {
                        showMenu = false
                        showPlaylistSheet = true
                    }
                )

                // Extra custom items (e.g. Remove from Playlist or Remove from Liked)
                extraMenuItems?.invoke(this) {
                    showMenu = false
                }
            }
        }
    }

    // Remove from Queue Popup
    ObsidianDialog(
        visible = showRemoveQueuePopup,
        onDismissRequest = { showRemoveQueuePopup = false },
        title = "Remove from Queue",
        message = "Are you sure you want to remove this music from the queue?",
        confirmText = "Remove",
        isDestructive = true,
        useDialogWindow = true,
        onConfirm = {
            trackActionViewModel.removeFromQueue(track.videoId)
            isQueued = false
            showRemoveQueuePopup = false
        }
    )

    // Download Sheet
    ObsidianDialog(
        visible = showDownloadSheet,
        onDismissRequest = { showDownloadSheet = false },
        title = "Download to Folder",
        showButtons = false,
        useDialogWindow = true
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp)
        ) {
            LazyColumn {
                items(downloadFolders) { folder ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                isDownloadTriggered = true
                                playerActionViewModel.startDownload(
                                    folderId = folder.id,
                                    videoId = track.videoId,
                                    title = track.title,
                                    artist = track.uploader,
                                    thumbnailUrl = track.thumbnailUrl ?: "",
                                    albumName = track.albumName.orEmpty(),
                                )
                                android.widget.Toast.makeText(
                                    context,
                                    "Downloading '${track.title}'...",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                                showDownloadSheet = false
                            }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(ObsidianChrome.neutral(Color(0xFF2A2D35), LightModalStyle.disabled)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FileDownload,
                                contentDescription = null,
                                tint = ObsidianChrome.neutral(Color.White, LightModalStyle.title),
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(16.dp))
                        Text(
                            text = folder.name,
                            style = MaterialTheme.typography.bodyLarge,
                            color = ObsidianChrome.neutral(Color.White, LightModalStyle.title)
                        )
                    }
                }
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { 
                                showNewFolderDialog = true 
                                showDownloadSheet = false
                            }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(ObsidianChrome.neutral(Color(0xFF2A2D35), LightModalStyle.disabled)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = null,
                                tint = ObsidianChrome.neutral(Color.White, LightModalStyle.title),
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(16.dp))
                        Text(
                            text = "New Folder",
                            style = MaterialTheme.typography.bodyLarge,
                            color = ObsidianChrome.neutral(Color.White, LightModalStyle.title)
                        )
                    }
                }
            }
        }
    }

    ObsidianDialog(
        visible = showNewFolderDialog,
        onDismissRequest = {
            showNewFolderDialog = false
            newFolderName = ""
        },
        title = "New Folder",
        confirmText = "Create",
        cancelButtonRed = true,
        useDialogWindow = true,
        scrollableContent = true,
        onConfirm = {
            if (newFolderName.isNotBlank()) {
                isDownloadTriggered = true
                playerActionViewModel.createDownloadFolder(newFolderName) { newId ->
                    playerActionViewModel.startDownload(
                        folderId = newId,
                        videoId = track.videoId,
                        title = track.title,
                        artist = track.uploader,
                        thumbnailUrl = track.thumbnailUrl ?: "",
                        albumName = track.albumName.orEmpty(),
                    )
                }
                android.widget.Toast.makeText(
                    context,
                    "Downloading '${track.title}'...",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
                showNewFolderDialog = false
                newFolderName = ""
            }
        }
    ) {
        OutlinedTextField(
            value = newFolderName,
            onValueChange = { newFolderName = it },
            placeholder = { Text("Enter folder name", color = ObsidianChrome.neutral(Color.Gray, LightModalStyle.quiet)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            colors = if (ObsidianChrome.lightMode) lightModalTextFieldColors() else OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = Color.DarkGray,
                cursorColor = MaterialTheme.colorScheme.primary
            )
        )
    }

    // Add to Playlist Sheet
    ObsidianDialog(
        visible = showPlaylistSheet,
        onDismissRequest = { showPlaylistSheet = false },
        title = "Add to Playlist",
        showButtons = false,
        useDialogWindow = true
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp)
        ) {
            LazyColumn {
                items(playlists) { playlist ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                playerActionViewModel.addTrackToPlaylist(
                                    playlistId = playlist.id,
                                    videoId = track.videoId,
                                    title = track.title,
                                    artist = track.uploader,
                                    thumbnailUrl = track.thumbnailUrl ?: ""
                                )
                                showPlaylistSheet = false
                            }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(ObsidianChrome.neutral(Color(0xFF2A2D35), LightModalStyle.disabled)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.QueueMusic,
                                contentDescription = null,
                                tint = ObsidianChrome.neutral(Color.White, LightModalStyle.title),
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(16.dp))
                        Text(
                            text = playlist.name,
                            style = MaterialTheme.typography.bodyLarge,
                            color = ObsidianChrome.neutral(Color.White, LightModalStyle.title)
                        )
                    }
                }
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                showNewPlaylistDialog = true
                                showPlaylistSheet = false
                            }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(ObsidianChrome.neutral(Color(0xFF2A2D35), LightModalStyle.disabled)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = null,
                                tint = ObsidianChrome.neutral(Color.White, LightModalStyle.title),
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(16.dp))
                        Text(
                            text = "New Playlist",
                            style = MaterialTheme.typography.bodyLarge,
                            color = ObsidianChrome.neutral(Color.White, LightModalStyle.title)
                        )
                    }
                }
            }
        }
    }

    // New Playlist Dialog
    ObsidianDialog(
        visible = showNewPlaylistDialog,
        onDismissRequest = {
            showNewPlaylistDialog = false
            newPlaylistName = ""
        },
        title = "New Playlist",
        confirmText = "Create",
        cancelButtonRed = true,
        useDialogWindow = true,
        scrollableContent = true,
        onConfirm = {
            if (newPlaylistName.isNotBlank()) {
                playerActionViewModel.createPlaylist(newPlaylistName) { newPlaylistId ->
                    playerActionViewModel.addTrackToPlaylist(
                        playlistId = newPlaylistId,
                        videoId = track.videoId,
                        title = track.title,
                        artist = track.uploader,
                        thumbnailUrl = track.thumbnailUrl ?: ""
                    )
                }
                showNewPlaylistDialog = false
                newPlaylistName = ""
            }
        }
    ) {
        OutlinedTextField(
            value = newPlaylistName,
            onValueChange = { newPlaylistName = it },
            placeholder = { Text("Enter playlist name", color = ObsidianChrome.neutral(Color.Gray, LightModalStyle.quiet)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            colors = if (ObsidianChrome.lightMode) lightModalTextFieldColors() else OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = Color.DarkGray,
                cursorColor = MaterialTheme.colorScheme.primary
            )
        )
    }
}
