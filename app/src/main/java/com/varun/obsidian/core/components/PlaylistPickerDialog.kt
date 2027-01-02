package com.varun.obsidian.core.components

import com.varun.obsidian.theme.ObsidianChrome
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.varun.obsidian.core.data.local.PlaylistEntity
import com.varun.obsidian.core.music.SearchResult

/**
 * Reusable Obsidian playlist destination picker shown when a user imports a single song/video
 * URL from YouTube, YouTube Music, or Spotify so they can choose where to save it.
 */
@Composable
fun ImportTargetPlaylistPickerDialog(
    pendingTrack: SearchResult?,
    playlists: List<PlaylistEntity>,
    onDismiss: () -> Unit,
    onSelectPlaylist: (PlaylistEntity) -> Unit,
    onCreatePlaylist: (String) -> Unit
) {
    var retainedTrack by remember { mutableStateOf(pendingTrack) }
    if (pendingTrack != null) retainedTrack = pendingTrack
    val displayTrack = pendingTrack ?: retainedTrack ?: return

    var step by remember(displayTrack.videoId) { mutableIntStateOf(0) }
    var newPlaylistName by remember(displayTrack.videoId) { mutableStateOf("") }
    val context = LocalContext.current

    ObsidianDialog(
        visible = pendingTrack != null,
        useDialogWindow = true,
        hazeState = null,
        onDismissRequest = onDismiss,
        title = if (step == 0) "Add to Playlist" else "New Playlist",
        showButtons = step == 1,
        cancelButtonRed = step == 1,
        confirmText = "Create & Add",
        scrollableContent = step == 1,
        modifier = Modifier
            .fillMaxWidth(0.92f)
            .heightIn(max = 520.dp),
        onConfirm = {
            val trimmed = newPlaylistName.trim()
            if (trimmed.isNotBlank()) {
                val duplicate = playlists.any { it.name.trim().equals(trimmed, ignoreCase = true) }
                if (duplicate) {
                    Toast.makeText(
                        context,
                        "A playlist named '$trimmed' already exists",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    onCreatePlaylist(trimmed)
                }
            }
        }
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Compact preview of the resolved song
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ObsidianChrome.neutral(Color.White.copy(alpha = 0.06f), LightModalStyle.disabled))
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(ObsidianChrome.neutral(Color(0xFF2A2D35), LightModalStyle.disabled)),
                    contentAlignment = Alignment.Center
                ) {
                    if (displayTrack.thumbnailUrl.isNotBlank()) {
                        AsyncImage(
                            model = displayTrack.thumbnailUrl,
                            contentDescription = displayTrack.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.MusicNote,
                            contentDescription = null,
                            tint = ObsidianChrome.neutral(Color.Gray, LightModalStyle.supporting),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayTrack.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = ObsidianChrome.neutral(Color.White, LightModalStyle.title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = displayTrack.uploader.ifBlank { "Unknown Artist" },
                        style = MaterialTheme.typography.bodySmall,
                        color = ObsidianChrome.neutral(Color(0xFF94A3B8), LightModalStyle.supporting),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            AnimatedContent(
                targetState = step,
                transitionSpec = {
                    (fadeIn(spring(stiffness = 300f)) + slideInHorizontally(spring(stiffness = 300f)) { it / 2 })
                        .togetherWith(fadeOut(spring(stiffness = 300f)) + slideOutHorizontally(spring(stiffness = 300f)) { -it / 2 })
                },
                label = "import_playlist_picker_step"
            ) { currentStep ->
                if (currentStep == 0) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .obsidianClickable { step = 1 }
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .background(MaterialTheme.colorScheme.primary, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = "New Playlist",
                                    tint = Color.White,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(14.dp))
                            Text(
                                text = "New Playlist",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = ObsidianChrome.neutral(Color.White, LightModalStyle.title)
                            )
                        }

                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 280.dp)
                        ) {
                            items(playlists, key = { it.id }) { playlist ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .obsidianClickable { onSelectPlaylist(playlist) }
                                        .padding(vertical = 8.dp, horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(ObsidianChrome.neutral(Color(0xFF2A2D35), LightModalStyle.disabled)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        val customCover = playlist.customCoverUri
                                        val urls = playlist.coverArtUrl?.split(",")?.filter { it.isNotBlank() } ?: emptyList()
                                        when {
                                            !customCover.isNullOrBlank() -> {
                                                AsyncImage(
                                                    model = customCover,
                                                    contentDescription = playlist.name,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                            }
                                            playlist.isLikedSongs -> {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .background(
                                                            Brush.linearGradient(
                                                                listOf(Color(0xFF6366F1), Color(0xFFA855F7))
                                                            )
                                                        ),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Favorite,
                                                        contentDescription = playlist.name,
                                                        tint = Color.White,
                                                        modifier = Modifier.size(22.dp)
                                                    )
                                                }
                                            }
                                            urls.isNotEmpty() -> {
                                                CompositePlaylistCover(
                                                    urls = urls,
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                            }
                                            else -> {
                                                Icon(
                                                    imageVector = Icons.Rounded.MusicNote,
                                                    contentDescription = null,
                                                    tint = ObsidianChrome.neutral(Color.Gray, LightModalStyle.supporting),
                                                    modifier = Modifier.size(22.dp)
                                                )
                                            }
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(14.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = playlist.name,
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = ObsidianChrome.neutral(Color.White, LightModalStyle.title),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = androidx.compose.ui.res.pluralStringResource(
                                                com.varun.obsidian.R.plurals.refactor_songs_count,
                                                playlist.trackCount,
                                                playlist.trackCount
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = ObsidianChrome.neutral(Color(0xFF94A3B8), LightModalStyle.supporting)
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    OutlinedTextField(
                        value = newPlaylistName,
                        onValueChange = { newPlaylistName = it },
                        placeholder = { Text("Playlist name", color = ObsidianChrome.neutral(Color.Gray, LightModalStyle.quiet)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = if (ObsidianChrome.lightMode) lightModalTextFieldColors() else OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        )
                    )
                }
            }
        }
    }
}
