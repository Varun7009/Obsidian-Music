package com.varun.obsidian.features.library

import com.varun.obsidian.theme.obsidian
import com.varun.obsidian.theme.LocalBottomChromeClearance
import com.varun.obsidian.theme.ObsidianLayout
import com.varun.obsidian.theme.ObsidianChrome

import com.varun.obsidian.core.components.detailBackGlass
import com.varun.obsidian.core.components.detailBackGlassSource
import com.varun.obsidian.core.ui.backdropSource
import dev.chrisbanes.haze.HazeState

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.*
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import com.varun.obsidian.core.utils.animatedStatusBarsPadding
import com.varun.obsidian.core.utils.isLandscapeViewport
import com.varun.obsidian.core.utils.landscapeSafeHorizontalPadding
import kotlinx.coroutines.delay
import androidx.compose.foundation.border
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import com.varun.obsidian.core.components.ObsidianDialog

import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.varun.obsidian.core.components.pressableScale
import com.varun.obsidian.core.components.tapHapticClickable
import com.varun.obsidian.core.components.TrackActionRow
import com.varun.obsidian.core.components.TrackActionViewModel
import com.varun.obsidian.core.components.elasticListOverscrollItem
import com.varun.obsidian.core.components.rememberElasticListOverscroll
import com.varun.obsidian.core.components.SwipeToQueueContainer
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import androidx.compose.ui.platform.LocalContext
import com.varun.obsidian.core.utils.ArtworkUtils
import com.varun.obsidian.core.data.local.PlaylistTrackEntity
import com.varun.obsidian.core.playback.PlaybackController
import com.varun.obsidian.core.music.SearchResult
import androidx.compose.material.icons.rounded.Search

@Composable
fun LikedSongsScreen(
    onNavigateBack: () -> Unit,
    playbackController: PlaybackController,
    isSelectionModeActive: Boolean = false,
    onSelectionModeChange: (Boolean) -> Unit = {},
    onAlbumNavigate: (String) -> Unit = {},
    onPlaylistNavigate: (String) -> Unit = {},
    viewModel: LikedSongsViewModel = hiltViewModel(),
    trackActionViewModel: TrackActionViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val tracks by viewModel.likedTracks.collectAsStateWithLifecycle()
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    var selectedTracks by remember { mutableStateOf(setOf<String>()) }
    var trackToDelete by remember { mutableStateOf<com.varun.obsidian.core.data.local.PlaylistTrackEntity?>(null) }
    var showBulkDeleteConfirm by remember { mutableStateOf(false) }

    com.varun.obsidian.core.utils.RobustImmersiveMode(enabled = true)


    DisposableEffect(Unit) {
        onDispose {
            onSelectionModeChange(false)
        }
    }

    // Playlist-scoped search: filters ONLY the liked-songs list. Purely local.
    var showSearch by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    val searchFocusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(showSearch) {
        if (showSearch) {
            delay(150L)
            try {
                searchFocusRequester.requestFocus()
                keyboardController?.show()
            } catch (_: Exception) {}
        } else {
            keyboardController?.hide()
        }
    }

    val filteredTracks = remember(tracks, searchQuery) {
        if (searchQuery.isBlank()) tracks
        else tracks.filter {
            it.title.contains(searchQuery, ignoreCase = true) ||
                it.artist.contains(searchQuery, ignoreCase = true)
        }
    }

    val isLandscape = isLandscapeViewport()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianChrome.background)
            .landscapeSafeHorizontalPadding()
    ) {
        val backGlassBackdrop = remember { HazeState() }
        val likedListState = rememberLazyListState()
        val listOverscroll = rememberElasticListOverscroll(likedListState, headerCount = 1)
        CompositionLocalProvider(LocalOverscrollFactory provides listOverscroll.factory) {
            LazyColumn(
            state = likedListState,
            modifier = Modifier
                .fillMaxSize()
                .detailBackGlassSource(backGlassBackdrop)
                .background(ObsidianChrome.background),
            contentPadding = PaddingValues(bottom = LocalBottomChromeClearance.current)
        ) {
        item(key = "liked_hero_header") {
            // Hero Header
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (isLandscape) 200.dp else 300.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF673AB7).copy(alpha = 0.6f),
                            ObsidianChrome.background
                        )
                    )
                )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 40.dp, start = 20.dp, end = 20.dp, bottom = 20.dp),
            ) {
                Spacer(modifier = Modifier.height(48.dp))

                Spacer(modifier = Modifier.weight(1f))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "Liked Songs",
                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                        color = ObsidianChrome.ink,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    val trackCountText = when (tracks.size) {
                        1 -> "Playlist • 1 track"
                        else -> "Playlist • ${tracks.size} tracks"
                    }
                    Text(
                        text = trackCountText,
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.7.sp),
                        color = ObsidianChrome.ink.copy(alpha = 0.70f),
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    val circleSize = 50.dp
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Shuffle Circle Button
                        Box(
                            modifier = Modifier
                                .size(circleSize)
                                .clip(CircleShape)
                                .background(ObsidianChrome.ink.copy(alpha = 0.14f))
                                .pressableScale(hapticsEnabled = false)
                                .tapHapticClickable {
                                    if (tracks.isNotEmpty()) {
                                        val playList = tracks.map { t ->
                                            SearchResult(videoId = t.videoId, title = t.title, uploader = t.artist, thumbnailUrl = t.thumbnailUrl, recordingLanguage = t.recordingLanguage, canonicalId = "")
                                        }
                                        viewModel.playPlaylist(playList, shuffle = true)
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Shuffle,
                                contentDescription = "Shuffle",
                                tint = ObsidianChrome.ink,
                                modifier = Modifier.size(24.dp)
                            )
                        }

                        // Play Pill Button
                        Box(
                            modifier = Modifier
                                .height(circleSize)
                                .clip(RoundedCornerShape(25.dp))
                                .background(ObsidianChrome.primaryButton)
                                .pressableScale(hapticsEnabled = false)
                                .tapHapticClickable {
                                    if (tracks.isNotEmpty()) {
                                        val playList = tracks.map { t ->
                                            SearchResult(videoId = t.videoId, title = t.title, uploader = t.artist, thumbnailUrl = t.thumbnailUrl, recordingLanguage = t.recordingLanguage, canonicalId = "")
                                        }
                                        viewModel.playPlaylist(playList)
                                    }
                                }
                                .padding(horizontal = 26.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = "Play",
                                    tint = ObsidianChrome.onPrimaryButton,
                                    modifier = Modifier.size(26.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "Play",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    color = ObsidianChrome.onPrimaryButton
                                )
                            }
                        }

                        // Search Circle Button
                        Box(
                            modifier = Modifier
                                .size(circleSize)
                                .clip(CircleShape)
                                .background(ObsidianChrome.ink.copy(alpha = 0.14f))
                                .pressableScale(hapticsEnabled = false)
                                .tapHapticClickable {
                                    showSearch = !showSearch
                                    if (!showSearch) searchQuery = ""
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (showSearch) Icons.Rounded.Close else Icons.Rounded.Search,
                                contentDescription = "Search",
                                tint = ObsidianChrome.ink,
                                modifier = Modifier.size(22.dp)
                            )
                        }

                        // Download Circle Button
                        Box(
                            modifier = Modifier
                                .size(circleSize)
                                .clip(CircleShape)
                            .background(ObsidianChrome.ink.copy(alpha = 0.14f))
                            .pressableScale(hapticsEnabled = false)
                            .tapHapticClickable {
                                viewModel.startBatchDownload { msg ->
                                    android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                                }
                            },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FileDownload,
                                contentDescription = "Download Playlist",
                                tint = ObsidianChrome.ink,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }
        }
        } // Close item block

        // Playlist-scoped search field (animated expansion below the header)
        item(key = "liked_songs_search_box") {
            AnimatedVisibility(
                visible = showSearch,
                modifier = Modifier.elasticListOverscrollItem(listOverscroll, "liked_songs_search_box"),
                enter = expandVertically(
                    animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
                    expandFrom = Alignment.Top
                ) + fadeIn(animationSpec = tween(250)),
                exit = shrinkVertically(
                    animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
                    shrinkTowards = Alignment.Top
                ) + fadeOut(animationSpec = tween(200))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp)
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search in liked songs", color = ObsidianChrome.ink.copy(alpha = 0.5f), fontSize = 14.sp) },
                        singleLine = true,
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.Search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        },
                        trailingIcon = {
                            AnimatedVisibility(
                                visible = searchQuery.isNotEmpty(),
                                enter = fadeIn() + scaleIn(initialScale = 0.8f),
                                exit = fadeOut() + scaleOut(targetScale = 0.8f)
                            ) {
                                IconButton(onClick = { searchQuery = "" }, modifier = Modifier.size(28.dp)) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = "Clear",
                                        tint = ObsidianChrome.ink.copy(alpha = 0.7f),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(searchFocusRequester),
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = ObsidianChrome.ink.copy(alpha = 0.15f),
                            focusedContainerColor = ObsidianChrome.neutral(Color(0xFF16181F), MaterialTheme.obsidian.bgSurface),
                            unfocusedContainerColor = ObsidianChrome.neutral(Color(0xFF121318), MaterialTheme.obsidian.bgSurfaceElevated),
                            focusedTextColor = ObsidianChrome.ink,
                            unfocusedTextColor = ObsidianChrome.ink,
                            cursorColor = MaterialTheme.colorScheme.primary
                        )
                    )
                    if (searchQuery.isNotBlank() && filteredTracks.isEmpty()) {
                        Text(
                            text = "No songs match \"$searchQuery\" in liked songs",
                            style = MaterialTheme.typography.bodyMedium,
                            color = ObsidianChrome.ink.copy(alpha = 0.5f),
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp)
                        )
                    }
                }
            }
        }

        // Track List (filtered by the scoped search when active)
        itemsIndexed(filteredTracks, key = { index, track -> "${track.id}_$index" }) { index, track ->
            val download = downloads.find { it.videoId == track.videoId }
            val searchResult = remember(track) {
                SearchResult(
                    videoId = track.videoId,
                    title = track.title,
                    uploader = track.artist,
                    thumbnailUrl = track.thumbnailUrl
                )
            }
            Box(modifier = Modifier.elasticListOverscrollItem(listOverscroll, "${track.id}_$index")) {
                SwipeToQueueContainer(
                    enabled = !isSelectionModeActive,
                    onSwipeToQueue = { trackActionViewModel.addToQueue(searchResult) },
                    surfaceColor = ObsidianChrome.background
                ) {
                    LikedTrackItem(
                        track = track,
                        downloadEntity = download,
                        showDownloadStatus = false,
                        onDelete = { trackToDelete = track }
                    ) {
                        when {
                            track.videoId.startsWith("VL") || track.videoId.startsWith("PL") -> onPlaylistNavigate(track.videoId)
                            track.videoId.startsWith("MPRE") || track.videoId.startsWith("OLAK") -> onAlbumNavigate(track.videoId)
                            else -> viewModel.playTrack(searchResult)
                        }
                    }
                }
            }
        }
        } // End of LazyColumn
        } // End of CompositionLocalProvider

        IconButton(
            onClick = onNavigateBack,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(top = 40.dp, start = 20.dp)
                .zIndex(30f)
                .detailBackGlass(backGlassBackdrop)
        ) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = ObsidianChrome.ink)
        }

        // Right-edge fast-scroll bar for the liked-songs list (drag or tap to jump).
        com.varun.obsidian.core.components.FastScrollBar(
            listState = likedListState,
            itemCount = filteredTracks.size,
            headerCount = 2,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .animatedStatusBarsPadding()
                .padding(top = 56.dp, bottom = 100.dp)
        )

    } // End of Box

    com.varun.obsidian.core.components.ObsidianDialog(
        visible = trackToDelete != null,
        title = "Delete Song",
        showButtons = false,
        useDialogWindow = false,
        onDismissRequest = { trackToDelete = null }
    ) {
        Column {
            Text(
                text = "Are you sure you want to remove '${trackToDelete?.title}'?",
                color = ObsidianChrome.muted,
                modifier = Modifier.padding(bottom = 24.dp)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = { trackToDelete = null }) {
                    Text("Cancel", color = ObsidianChrome.muted)
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = {
                        trackToDelete?.let { viewModel.removeTrack(it.videoId) }
                        trackToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ObsidianChrome.neutral(MaterialTheme.colorScheme.error, Color(0xFFAD2229)))
                ) {
                    Text("Delete", color = Color.White)
                }
            }
        }
    }

    com.varun.obsidian.core.components.ObsidianDialog(
        visible = showBulkDeleteConfirm,
        title = "Delete  Songs",
        showButtons = false,
        useDialogWindow = false,
        onDismissRequest = { showBulkDeleteConfirm = false }
    ) {
        Column {
            Text(
                text = "Are you sure you want to remove the selected songs?",
                color = ObsidianChrome.muted,
                modifier = Modifier.padding(bottom = 24.dp)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = { showBulkDeleteConfirm = false }) {
                    Text("Cancel", color = ObsidianChrome.muted)
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = {
                        viewModel.removeTracks(selectedTracks.toList())
                        selectedTracks = emptySet()
                        onSelectionModeChange(false)
                        showBulkDeleteConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ObsidianChrome.neutral(MaterialTheme.colorScheme.error, Color(0xFFAD2229)))
                ) {
                    Text("Delete", color = Color.White)
                }
            }
        }
    }

} // End of Screen function

@Composable
fun LikedTrackItem(
    track: PlaylistTrackEntity,
    downloadEntity: com.varun.obsidian.core.data.local.DownloadEntity? = null,
    showDownloadStatus: Boolean = false,
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    onSelect: (Boolean) -> Unit = {},
    onDelete: () -> Unit = {},
    onClick: () -> Unit
) {
    var showMenu by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(ObsidianChrome.background)
            .clickable { onClick() }
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center
        ) {
            com.varun.obsidian.core.components.MusicCardSkeleton(
                modifier = Modifier.fillMaxSize(),
                showIcon = true,
                shape = RoundedCornerShape(8.dp)
            )
            val context = LocalContext.current
            var localArtFailed by remember(downloadEntity?.localArtworkPath) { mutableStateOf(false) }
            val localArt = downloadEntity?.localArtworkPath?.takeIf { it.isNotBlank() && !localArtFailed }
            val effectiveThumb = localArt ?: track.thumbnailUrl.takeIf { it.isNotBlank() }
            if (!effectiveThumb.isNullOrBlank()) {
                AsyncImage(
                    model = remember(effectiveThumb) {
                        ArtworkUtils.buildFastThumbnailModel(context, effectiveThumb, 180)
                    },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    onError = {
                        if (localArt != null) {
                            localArtFailed = true
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        
        Spacer(modifier = Modifier.width(16.dp))
        
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = ObsidianChrome.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Favorite,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(12.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = track.artist,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ObsidianChrome.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } // Close Row
        } // Close Column

        Spacer(modifier = Modifier.width(8.dp))
        
        AnimatedVisibility(visible = isSelectionMode) {
            Checkbox(
                checked = isSelected,
                onCheckedChange = onSelect,
                colors = CheckboxDefaults.colors(
                    checkedColor = MaterialTheme.colorScheme.primary,
                    uncheckedColor = ObsidianChrome.muted,
                    checkmarkColor = ObsidianChrome.ink
                )
            )
        }

        AnimatedVisibility(visible = !isSelectionMode) {
            TrackActionRow(
                track = SearchResult(
                    videoId = track.videoId,
                    title = track.title,
                    uploader = track.artist,
                    thumbnailUrl = track.thumbnailUrl
                ),
                iconSize = 18.dp,
                extraMenuItems = { closeMenu ->
                    DropdownMenuItem(
                        text = { Text("Remove from Liked", color = Color(0xFFEF5350)) },
                        onClick = {
                            closeMenu()
                            onDelete()
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.Delete,
                                contentDescription = null,
                                tint = Color(0xFFEF5350)
                            )
                        }
                    )
                }
            )
        }

        if (showDownloadStatus) {
            if (downloadEntity?.status == "DOWNLOADING") {
                androidx.compose.material3.CircularProgressIndicator(
                    progress = { downloadEntity.progress.coerceIn(0.02f, 1f) },
                    modifier = Modifier.size(24.dp).padding(start = 8.dp),
                    color = MaterialTheme.colorScheme.primary,
                    strokeWidth = 2.dp
                )
            } else if (downloadEntity?.status == "PENDING") {
                androidx.compose.material3.CircularProgressIndicator(
                    modifier = Modifier.size(24.dp).padding(start = 8.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                    strokeWidth = 2.dp
                )
            } else if (downloadEntity?.status == "COMPLETED") {
                Icon(
                    imageVector = Icons.Rounded.DownloadDone,
                    contentDescription = "Downloaded",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp).padding(start = 8.dp)
                )
            }
        }
    }
}
