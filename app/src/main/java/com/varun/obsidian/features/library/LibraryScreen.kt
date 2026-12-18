package com.varun.obsidian.features.library

import com.varun.obsidian.core.ui.backdropSource
import android.Manifest
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.res.painterResource
import com.varun.obsidian.R
import com.varun.obsidian.theme.SectionHeadingFontFamily
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.varun.obsidian.core.components.CompositePlaylistCover
import com.varun.obsidian.core.components.ObsidianDialog
import com.varun.obsidian.core.components.elasticListOverscrollItem
import com.varun.obsidian.core.components.obsidianGlassEffect
import com.varun.obsidian.core.components.pressableScale
import com.varun.obsidian.core.components.tapHapticClickable
import com.varun.obsidian.core.components.rememberElasticListOverscroll
import com.varun.obsidian.core.data.local.DownloadEntity
import com.varun.obsidian.core.data.local.DownloadState
import com.varun.obsidian.core.data.local.PlaylistEntity
import com.varun.obsidian.core.music.LocalFolderItem
import com.varun.obsidian.core.utils.ArtworkUtils
import com.varun.obsidian.core.utils.animatedStatusBarsPadding
import com.varun.obsidian.core.utils.isLandscapeViewport
import com.varun.obsidian.core.utils.landscapeSafeHorizontalPadding
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue
import kotlin.math.roundToInt

@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel = hiltViewModel(),
    onNavigateToLikedSongs: () -> Unit = {},
    onNavigateToPlaylist: (Long) -> Unit = {},
    onNavigateToHistory: () -> Unit = {}
) {
    LibraryScreenContent(
        viewModel = viewModel,
        onNavigateToLikedSongs = onNavigateToLikedSongs,
        onNavigateToPlaylist = onNavigateToPlaylist,
        onNavigateToHistory = onNavigateToHistory
    )
}

@Stable
private class LibraryDialogState {
    var showCreateDialog by mutableStateOf(false)
    var playlistToRename by mutableStateOf<PlaylistEntity?>(null)
    var renamePlaylistName by mutableStateOf("")
    var playlistToEdit by mutableStateOf<PlaylistEntity?>(null)
    var playlistToDelete by mutableStateOf<PlaylistEntity?>(null)
    var showSpotifyImportDialog by mutableStateOf(false)
    var showYouTubeImportDialog by mutableStateOf(false)
}

@Composable
private fun LibraryScreenContent(
    viewModel: LibraryViewModel,
    onNavigateToLikedSongs: () -> Unit,
    onNavigateToPlaylist: (Long) -> Unit,
    onNavigateToHistory: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var selectedTab by remember { mutableStateOf("Library") }
    val libraryListState = rememberLazyListState()

    LaunchedEffect(Unit) {
        libraryListState.scrollToItem(0, 0)
        viewModel.syncYouTubePlaylists()
    }

    LaunchedEffect(selectedTab) {
        if (selectedTab == "Library") {
            libraryListState.scrollToItem(0, 0)
        }
    }

    val dialogState = remember { LibraryDialogState() }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val openDocumentTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.importLocalFolder(
                treeUri = uri,
                onSuccess = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
                onError = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }
            )
        }
    }

    val storagePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            viewModel.refreshLocalFolders()
        } else {
            scope.launch { snackbarHostState.showSnackbar("Storage permission needed to view local music folders.") }
        }
    }

    val localHazeState = remember { dev.chrisbanes.haze.HazeState() }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .backdropSource(state = localHazeState)
                .background(Color(0xFF000000))
                .animatedStatusBarsPadding()
                .landscapeSafeHorizontalPadding()
                .padding(top = 12.dp)
        ) {
            LibraryHeaderBar(
                selectedTab = selectedTab,
                onSelectTab = { selectedTab = it },
                onNavigateToHistory = onNavigateToHistory
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Direction-Aware AnimatedContent for switching between Library and Downloads
            AnimatedContent(
                targetState = selectedTab,
                transitionSpec = {
                    if (targetState == "Downloads") {
                        (slideInHorizontally { it / 3 } + fadeIn(tween(250))).togetherWith(
                            slideOutHorizontally { -it / 3 } + fadeOut(tween(200))
                        )
                    } else {
                        (slideInHorizontally { -it / 3 } + fadeIn(tween(250))).togetherWith(
                            slideOutHorizontally { it / 3 } + fadeOut(tween(200))
                        )
                    }
                },
                label = "library_tab_content_transition",
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
            ) { currentTab ->
                if (currentTab == "Downloads") {
                    val currentList = uiState.downloadFolders
                    val downloadsListState = rememberLazyListState()
                    val downloadsOverscroll = rememberElasticListOverscroll(downloadsListState, headerCount = 0)
                    CompositionLocalProvider(LocalOverscrollFactory provides downloadsOverscroll.factory) {
                        LazyColumn(
                            state = downloadsListState,
                            contentPadding = PaddingValues(bottom = 150.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            if (currentList.isEmpty()) {
                                item(key = "downloads_empty") {
                                    Column(
                                        modifier = Modifier
                                            .elasticListOverscrollItem(downloadsOverscroll, "downloads_empty")
                                            .fillMaxWidth()
                                            .padding(top = 40.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(80.dp)
                                                .clip(CircleShape)
                                                .background(Color(0xFF1E2028)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.FileDownload,
                                                contentDescription = null,
                                                tint = Color(0xFF3A3D44),
                                                modifier = Modifier.size(40.dp)
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(20.dp))
                                        Text(
                                            text = "Your download folders will appear here",
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = Color(0xFF6B7280)
                                        )
                                    }
                                }
                            } else {
                                itemsIndexed(currentList, key = { index, playlist -> "${playlist.id}_$index" }) { index, playlist ->
                                    Box(modifier = Modifier.elasticListOverscrollItem(downloadsOverscroll, "${playlist.id}_$index")) {
                                        PlaylistListItem(
                                            playlist = playlist,
                                            onClick = { onNavigateToPlaylist(playlist.id) },
                                            onEdit = { dialogState.playlistToEdit = playlist },
                                            onRename = { 
                                                dialogState.renamePlaylistName = playlist.name
                                                dialogState.playlistToRename = playlist
                                            },
                                            onDelete = { dialogState.playlistToDelete = playlist },
                                            activeDownloads = uiState.activeDownloads,
                                            folderActiveProgress = uiState.folderActiveProgress[playlist.id] ?: 0f,
                                            localArtworkByUrl = uiState.localArtworkByUrl
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // LIBRARY VIEW (3 Sections: Playlists, Local, Import)
                    val likedPlaylist = uiState.onlinePlaylists.firstOrNull { it.isLikedSongs }
                    val userPlaylists = uiState.onlinePlaylists.filterNot { it.isLikedSongs }
                    val allOnlinePlaylists = listOfNotNull(likedPlaylist) + userPlaylists

                    var hadInitialPlaylists by remember { mutableStateOf(allOnlinePlaylists.isNotEmpty()) }
                    LaunchedEffect(allOnlinePlaylists.isNotEmpty()) {
                        if (!hadInitialPlaylists && allOnlinePlaylists.isNotEmpty()) {
                            hadInitialPlaylists = true
                            if (libraryListState.firstVisibleItemIndex != 0) {
                                libraryListState.scrollToItem(0, 0)
                            }
                        }
                    }

                    val libraryOverscroll = rememberElasticListOverscroll(libraryListState, headerCount = 0)
                    CompositionLocalProvider(LocalOverscrollFactory provides libraryOverscroll.factory) {
                    LazyColumn(
                        state = libraryListState,
                        contentPadding = PaddingValues(bottom = 160.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        // ── 1. PLAYLISTS SECTION (ONLINE ONLY - ALWAYS RENDERED FIRST ABOVE LOCAL) ──
                        item(key = "section_playlists_header") {
                            Box(modifier = Modifier.elasticListOverscrollItem(libraryOverscroll, "section_playlists_header")) {
                                SectionHeader(
                                    title = "Playlists",
                                    subtitle = if (allOnlinePlaylists.isNotEmpty()) "${allOnlinePlaylists.size} online collections" else "Online collections"
                                )
                            }
                        }

                        if (allOnlinePlaylists.isEmpty()) {
                            item(key = "section_playlists_empty") {
                                Text(
                                    text = "No online playlists yet. Tap + above to create one, or like a song.",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                                    color = Color(0xFF64748B),
                                    modifier = Modifier
                                        .elasticListOverscrollItem(libraryOverscroll, "section_playlists_empty")
                                        .padding(horizontal = 20.dp, vertical = 8.dp)
                                )
                            }
                        } else {
                            item(key = "online_playlists_carousel") {
                                BoxWithConstraints(
                                    modifier = Modifier
                                        .elasticListOverscrollItem(libraryOverscroll, "online_playlists_carousel")
                                        .fillMaxWidth()
                                ) {
                                    val columnWidth = minOf(maxWidth * 0.90f, 380.dp)
                                    val columns = allOnlinePlaylists.chunked(if (isLandscapeViewport()) 3 else 5)
                                    LazyRow(
                                        contentPadding = PaddingValues(horizontal = 20.dp),
                                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp)
                                    ) {
                                        items(
                                            count = columns.size,
                                            key = { colIdx -> "online_col_$colIdx" }
                                        ) { colIdx ->
                                            val colPlaylists = columns[colIdx]
                                            Column(modifier = Modifier.width(columnWidth)) {
                                                colPlaylists.forEach { playlist ->
                                                    if (playlist.isLikedSongs) {
                                                        CompactPlaylistRow(
                                                            modifier = Modifier.fillMaxWidth(),
                                                            title = "Liked Songs",
                                                            subtitle = "${playlist.trackCount} favorite tracks",
                                                            isLikedSongs = true,
                                                            coverArtUrl = null,
                                                            customCoverUri = null,
                                                            isSyncing = false,
                                                            onClick = onNavigateToLikedSongs
                                                        )
                                                    } else {
                                                        CompactPlaylistRow(
                                                            modifier = Modifier.fillMaxWidth(),
                                                            title = playlist.name,
                                                            subtitle = when (playlist.trackCount) {
                                                                1 -> "1 song"
                                                                else -> "${playlist.trackCount} songs"
                                                            },
                                                            isLikedSongs = false,
                                                            coverArtUrl = playlist.coverArtUrl,
                                                            customCoverUri = playlist.customCoverUri,
                                                            isSyncing = playlist.syncState == "SYNCING",
                                                            syncProgress = playlist.syncProgress,
                                                            syncTotal = playlist.syncTotal,
                                                            onClick = { onNavigateToPlaylist(playlist.id) },
                                                            onEditClick = { dialogState.playlistToEdit = playlist },
                                                            onRenameClick = {
                                                                dialogState.renamePlaylistName = playlist.name
                                                                dialogState.playlistToRename = playlist
                                                            },
                                                            onDeleteClick = { dialogState.playlistToDelete = playlist },
                                                            onDownloadClick = {
                                                                viewModel.downloadOnlinePlaylist(playlist.id) { msg ->
                                                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                                                }
                                                            }
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        item(key = "divider_after_playlists") {
                            Spacer(
                                modifier = Modifier
                                    .elasticListOverscrollItem(libraryOverscroll, "divider_after_playlists")
                                    .height(26.dp)
                            )
                        }

                        // ── 2. LOCAL SECTION (Device music folders - MAX 5 PER ROW IN HORIZONTAL CAROUSEL) ──
                        val scannedFolderNamesLower = uiState.localFolders
                            .mapTo(HashSet()) { it.folderName.trim().lowercase() }
                        val importedLocalPlaylists = uiState.localPlaylists.filterNot { lp ->
                            val cleanLower = lp.name.trim().lowercase()
                            cleanLower in scannedFolderNamesLower ||
                                cleanLower.removeSuffix(" (local)") in scannedFolderNamesLower
                        }
                        val localItemCount = uiState.localFolders.size + importedLocalPlaylists.size

                        item(key = "section_local_header") {
                            Box(modifier = Modifier.elasticListOverscrollItem(libraryOverscroll, "section_local_header")) {
                                SectionHeader(
                                    title = "Local",
                                    subtitle = if (uiState.hasStoragePermission || importedLocalPlaylists.isNotEmpty()) {
                                        "$localItemCount folders on device"
                                    } else {
                                        "Folders in phone's local memory"
                                    }
                                )
                            }
                        }

                        if (!uiState.hasStoragePermission) {
                            item(key = "local_permission_card") {
                                Box(modifier = Modifier.elasticListOverscrollItem(libraryOverscroll, "local_permission_card")) {
                                    LocalPermissionCard(
                                        onRequest = {
                                            val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                                Manifest.permission.READ_MEDIA_AUDIO
                                            } else {
                                                Manifest.permission.READ_EXTERNAL_STORAGE
                                            }
                                            storagePermissionLauncher.launch(perm)
                                        }
                                    )
                                }
                            }
                        } else if (uiState.localFolders.isEmpty() && importedLocalPlaylists.isEmpty()) {
                            item(key = "local_empty_hint") {
                                Text(
                                    text = "No audio folders detected in local storage. Use '+ Import local folder' below to add any directory.",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                                    color = Color(0xFF64748B),
                                    modifier = Modifier
                                        .elasticListOverscrollItem(libraryOverscroll, "local_empty_hint")
                                        .padding(horizontal = 20.dp, vertical = 6.dp)
                                )
                            }
                        }

                        if (uiState.localFolders.isNotEmpty() || importedLocalPlaylists.isNotEmpty()) {
                            // Auto-scanned device storage folders & imported local folders (max 5 per row, scroll horizontal way)
                            item(key = "local_folders_carousel") {
                                BoxWithConstraints(
                                    modifier = Modifier
                                        .elasticListOverscrollItem(libraryOverscroll, "local_folders_carousel")
                                        .fillMaxWidth()
                                ) {
                                    val columnWidth = minOf(maxWidth * 0.90f, 380.dp)
                                    val perColumn = if (isLandscapeViewport()) 3 else 5
                                    val combinedEntries = remember(uiState.localFolders, importedLocalPlaylists) {
                                        uiState.localFolders.map { EitherLocalEntry.Scanned(it) } +
                                            importedLocalPlaylists.map { EitherLocalEntry.Imported(it) }
                                    }
                                    val columns = combinedEntries.chunked(perColumn)
                                    LazyRow(
                                        contentPadding = PaddingValues(horizontal = 20.dp),
                                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp)
                                    ) {
                                        items(
                                            count = columns.size,
                                            key = { colIdx -> "local_col_$colIdx" }
                                        ) { colIdx ->
                                            val colEntries = columns[colIdx]
                                            Column(modifier = Modifier.width(columnWidth)) {
                                                colEntries.forEach { entry ->
                                                    when (entry) {
                                                        is EitherLocalEntry.Scanned -> {
                                                            LocalFolderRow(
                                                                modifier = Modifier.fillMaxWidth(),
                                                                folder = entry.folder,
                                                                onClick = {
                                                                    viewModel.importLocalFolderAsPlaylist(
                                                                        folder = entry.folder,
                                                                        onSuccess = { playlistId ->
                                                                            onNavigateToPlaylist(playlistId)
                                                                        },
                                                                        onError = { msg ->
                                                                            scope.launch { snackbarHostState.showSnackbar(msg) }
                                                                        }
                                                                    )
                                                                }
                                                            )
                                                        }
                                                        is EitherLocalEntry.Imported -> {
                                                            val lp = entry.playlist
                                                            CompactPlaylistRow(
                                                                modifier = Modifier.fillMaxWidth(),
                                                                title = lp.name,
                                                                subtitle = when (lp.trackCount) {
                                                                    1 -> "1 song • On device"
                                                                    else -> "${lp.trackCount} songs • On device"
                                                                },
                                                                isLikedSongs = false,
                                                                coverArtUrl = lp.coverArtUrl,
                                                                customCoverUri = lp.customCoverUri,
                                                                onClick = { onNavigateToPlaylist(lp.id) },
                                                                onEditClick = { dialogState.playlistToEdit = lp },
                                                                onRenameClick = {
                                                                    dialogState.renamePlaylistName = lp.name
                                                                    dialogState.playlistToRename = lp
                                                                },
                                                                onDeleteClick = { dialogState.playlistToDelete = lp }
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        item(key = "divider_after_local") {
                            Spacer(
                                modifier = Modifier
                                    .elasticListOverscrollItem(libraryOverscroll, "divider_after_local")
                                    .height(26.dp)
                            )
                        }

                        // ── 3. IMPORT SECTION (Listen Again card style) ───────────────
                        item(key = "section_import_header") {
                            Box(modifier = Modifier.elasticListOverscrollItem(libraryOverscroll, "section_import_header")) {
                                SectionHeader(
                                    title = "Import",
                                    subtitle = "Import collections from other sources"
                                )
                            }
                        }

                        item(key = "import_cards_carousel") {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                modifier = Modifier
                                    .elasticListOverscrollItem(libraryOverscroll, "import_cards_carousel")
                                    .fillMaxWidth()
                                    .padding(top = 4.dp, bottom = 12.dp)
                            ) {
                                // 1st: + Import local folder card
                                item(key = "card_import_local_folder") {
                                    ListenAgainImportCard(
                                        title = "Import local folder",
                                        icon = {
                                            Box(
                                                modifier = Modifier
                                                    .size(54.dp)
                                                    .clip(CircleShape)
                                                    .background(Color.Black),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Add,
                                                    contentDescription = "Import Folder",
                                                    tint = Color.White,
                                                    modifier = Modifier.size(28.dp)
                                                )
                                            }
                                        },
                                        onClick = {
                                            openDocumentTreeLauncher.launch(null)
                                        }
                                    )
                                }

                                // 2nd: Spotify import card
                                item(key = "card_import_spotify") {
                                    ListenAgainImportCard(
                                        title = "Spotify import",
                                        icon = {
                                            Box(
                                                modifier = Modifier
                                                    .size(54.dp)
                                                    .clip(CircleShape)
                                                    .background(Color.Black),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                SpotifyLogo(
                                                    modifier = Modifier.size(28.dp),
                                                    tint = Color.White
                                                )
                                            }
                                        },
                                        onClick = {
                                            dialogState.showSpotifyImportDialog = true
                                        }
                                    )
                                }

                                // 3rd: YouTube import card
                                item(key = "card_import_youtube") {
                                    ListenAgainImportCard(
                                        title = "YouTube import",
                                        icon = {
                                            Box(
                                                modifier = Modifier
                                                    .size(54.dp)
                                                    .clip(CircleShape)
                                                    .background(Color.Black),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                YouTubeLogo(
                                                    modifier = Modifier.size(28.dp),
                                                    tint = Color.White
                                                )
                                            }
                                        },
                                        onClick = {
                                            dialogState.showYouTubeImportDialog = true
                                        }
                                    )
                                }
                            }
                        }
                    }
                    }
                }
            }
        }

        // Circular '+' Floating Action Button
        val haptic = LocalHapticFeedback.current
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .landscapeSafeHorizontalPadding()
                .padding(end = 20.dp, bottom = 86.dp)
                .size(56.dp)
                .shadow(16.dp, CircleShape, spotColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
                .obsidianGlassEffect(localHazeState, CircleShape, blurRadius = 25.dp)
                .pressableScale(hapticsEnabled = false)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    dialogState.showCreateDialog = true
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = if (selectedTab == "Library") "Create Playlist" else "Create Download Folder",
                tint = Color.White,
                modifier = Modifier.size(26.dp)
            )
        }

        // Snackbar Host
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .landscapeSafeHorizontalPadding()
                .padding(bottom = 90.dp)
        )
    }

    LibraryDialogsHost(
        dialogState = dialogState,
        selectedTab = selectedTab,
        uiState = uiState,
        viewModel = viewModel,
        localHazeState = localHazeState,
        snackbarHostState = snackbarHostState
    )
}

@Composable
private fun LibraryHeaderBar(
    selectedTab: String,
    onSelectTab: (String) -> Unit,
    onNavigateToHistory: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .width(236.dp)
                .height(44.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.08f))
                .padding(4.dp)
        ) {
            val tabWidth = 114.dp
            val density = LocalDensity.current
            val tabWidthPx = with(density) { tabWidth.toPx() }
            val haptic = LocalHapticFeedback.current
            val coroutineScope = rememberCoroutineScope()

            val isDownloads = selectedTab == "Downloads"
            val offsetAnimatable = remember {
                Animatable(if (isDownloads) tabWidthPx else 0f)
            }
            var isDragging by remember { mutableStateOf(false) }
            var hasInitializedOffset by remember { mutableStateOf(false) }

            LaunchedEffect(selectedTab, tabWidthPx) {
                if (tabWidthPx > 0f) {
                    val target = if (selectedTab == "Downloads") tabWidthPx else 0f
                    if (!hasInitializedOffset) {
                        offsetAnimatable.snapTo(target)
                        hasInitializedOffset = true
                    } else if (!isDragging) {
                        offsetAnimatable.animateTo(
                            targetValue = target,
                            animationSpec = spring(
                                dampingRatio = 0.82f,
                                stiffness = Spring.StiffnessMediumLow
                            )
                        )
                    }
                }
            }

            val currentOffset = offsetAnimatable.value
            val progress = (currentOffset / tabWidthPx.coerceAtLeast(1f)).coerceIn(0f, 1f)

            val indicatorColor = lerp(MaterialTheme.colorScheme.primary, Color(0xFF0284C7), progress)
            val libraryTextColor = lerp(Color.White, Color.White.copy(alpha = 0.6f), progress)
            val downloadsTextColor = lerp(Color.White.copy(alpha = 0.6f), Color.White, progress)

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(tabWidthPx, selectedTab) {
                        val velocityTracker = VelocityTracker()
                        val touchSlop = viewConfiguration.touchSlop
                        val maxOvershoot = 12f.dp.toPx()

                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            velocityTracker.resetTracking()
                            velocityTracker.addPosition(down.uptimeMillis, down.position)

                            val downX = down.position.x
                            val startOffset = offsetAnimatable.value
                            var hasDragged = false

                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break

                                    if (!change.pressed) {
                                        if (!hasDragged) {
                                            val tapIsDownloads = change.position.x >= tabWidthPx
                                            val targetName = if (tapIsDownloads) "Downloads" else "Library"
                                            if (targetName != selectedTab) {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                onSelectTab(targetName)
                                            }
                                            coroutineScope.launch {
                                                offsetAnimatable.animateTo(
                                                    targetValue = if (tapIsDownloads) tabWidthPx else 0f,
                                                    animationSpec = spring(
                                                        dampingRatio = 0.82f,
                                                        stiffness = Spring.StiffnessMediumLow
                                                    )
                                                )
                                            }
                                        } else {
                                            isDragging = false
                                            val velocityX = velocityTracker.calculateVelocity().x
                                            val curOffset = offsetAnimatable.value
                                            val targetName = when {
                                                velocityX > 600f -> "Downloads"
                                                velocityX < -600f -> "Library"
                                                else -> if (curOffset > tabWidthPx * 0.5f) "Downloads" else "Library"
                                            }

                                            if (targetName != selectedTab) {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                onSelectTab(targetName)
                                            }

                                            coroutineScope.launch {
                                                offsetAnimatable.animateTo(
                                                    targetValue = if (targetName == "Downloads") tabWidthPx else 0f,
                                                    animationSpec = spring(
                                                        dampingRatio = 0.82f,
                                                        stiffness = Spring.StiffnessMediumLow
                                                    ),
                                                    initialVelocity = velocityX
                                                )
                                            }
                                        }
                                        break
                                    } else {
                                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                                        val totalDeltaX = change.position.x - downX

                                        if (!hasDragged) {
                                            if (totalDeltaX.absoluteValue > touchSlop) {
                                                hasDragged = true
                                                isDragging = true
                                                change.consume()
                                            }
                                        } else {
                                            change.consume()
                                            val rawOffset = startOffset + totalDeltaX
                                            val clampedOffset = when {
                                                rawOffset < 0f -> (rawOffset * 0.2f).coerceAtLeast(-maxOvershoot)
                                                rawOffset > tabWidthPx -> tabWidthPx + ((rawOffset - tabWidthPx) * 0.2f).coerceAtMost(maxOvershoot)
                                                else -> rawOffset
                                            }
                                            coroutineScope.launch {
                                                offsetAnimatable.snapTo(clampedOffset)
                                            }
                                        }
                                    }
                                }
                            } finally {
                                if (isDragging) {
                                    isDragging = false
                                    coroutineScope.launch {
                                        val targetName = if (offsetAnimatable.value > tabWidthPx * 0.5f) "Downloads" else "Library"
                                        if (targetName != selectedTab) {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onSelectTab(targetName)
                                        }
                                        offsetAnimatable.animateTo(
                                            targetValue = if (targetName == "Downloads") tabWidthPx else 0f,
                                            animationSpec = spring(
                                                dampingRatio = 0.82f,
                                                stiffness = Spring.StiffnessMediumLow
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    }
            ) {
                Box(
                    modifier = Modifier
                        .offset { IntOffset(offsetAnimatable.value.roundToInt(), 0) }
                        .width(tabWidth)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(indicatorColor)
                )

                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(2f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.LibraryMusic,
                                contentDescription = null,
                                tint = libraryTextColor,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Library",
                                color = libraryTextColor,
                                fontFamily = SectionHeadingFontFamily,
                                fontWeight = if (progress < 0.5f) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 13.sp
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.FileDownload,
                                contentDescription = null,
                                tint = downloadsTextColor,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "Downloads",
                                color = downloadsTextColor,
                                fontFamily = SectionHeadingFontFamily,
                                fontWeight = if (progress >= 0.5f) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.08f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(bounded = true, color = Color.White.copy(alpha = 0.2f)),
                    onClick = onNavigateToHistory
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.History,
                contentDescription = "History",
                tint = Color.White,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
private fun LibraryDialogsHost(
    dialogState: LibraryDialogState,
    selectedTab: String,
    uiState: LibraryUiState,
    viewModel: LibraryViewModel,
    localHazeState: dev.chrisbanes.haze.HazeState,
    snackbarHostState: SnackbarHostState
) {
    val pendingTrackForPlaylist by viewModel.pendingTrackForPlaylist.collectAsStateWithLifecycle()
    var newPlaylistName by remember { mutableStateOf("") }
    var editPlaylistName by remember { mutableStateOf("") }
    var editCoverUri by remember { mutableStateOf<Uri?>(null) }
    var shouldResetCover by remember { mutableStateOf(false) }
    var spotifyLinkText by remember { mutableStateOf("") }
    var youtubeLinkText by remember { mutableStateOf("") }

    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            editCoverUri = uri
            shouldResetCover = false
        }
    }

    var activeEditPlaylist by remember { mutableStateOf<PlaylistEntity?>(null) }
    LaunchedEffect(dialogState.playlistToEdit) {
        if (dialogState.playlistToEdit != null) {
            activeEditPlaylist = dialogState.playlistToEdit
            editPlaylistName = dialogState.playlistToEdit?.name.orEmpty()
            editCoverUri = null
            shouldResetCover = false
        }
    }

    var activeDeletePlaylist by remember { mutableStateOf<PlaylistEntity?>(null) }
    LaunchedEffect(dialogState.playlistToDelete) {
        if (dialogState.playlistToDelete != null) activeDeletePlaylist = dialogState.playlistToDelete
    }

    var activeRenamePlaylist by remember { mutableStateOf<PlaylistEntity?>(null) }
    LaunchedEffect(dialogState.playlistToRename) {
        if (dialogState.playlistToRename != null) activeRenamePlaylist = dialogState.playlistToRename
    }

    LaunchedEffect(dialogState.showSpotifyImportDialog) {
        if (dialogState.showSpotifyImportDialog) spotifyLinkText = ""
    }
    LaunchedEffect(dialogState.showYouTubeImportDialog) {
        if (dialogState.showYouTubeImportDialog) youtubeLinkText = ""
    }

    BackHandler(
        enabled = dialogState.showCreateDialog ||
            dialogState.playlistToEdit != null ||
            dialogState.playlistToRename != null ||
            dialogState.playlistToDelete != null ||
            dialogState.showSpotifyImportDialog ||
            dialogState.showYouTubeImportDialog ||
            pendingTrackForPlaylist != null
    ) {
        dialogState.showCreateDialog = false
        dialogState.playlistToEdit = null
        editCoverUri = null
        shouldResetCover = false
        dialogState.playlistToRename = null
        dialogState.playlistToDelete = null
        dialogState.showSpotifyImportDialog = false
        dialogState.showYouTubeImportDialog = false
        viewModel.dismissPendingImportedTrack()
    }

    LibraryDeleteDialog(
        visible = dialogState.playlistToDelete != null,
        selectedTab = selectedTab,
        playlist = activeDeletePlaylist,
        hazeState = localHazeState,
        onDismiss = { dialogState.playlistToDelete = null },
        onConfirm = { toDelete ->
            viewModel.deleteLibraryItem(toDelete) { message ->
                scope.launch { snackbarHostState.showSnackbar(message) }
            }
            dialogState.playlistToDelete = null
        }
    )

    LibraryRenameDialog(
        visible = dialogState.playlistToRename != null,
        selectedTab = selectedTab,
        playlist = activeRenamePlaylist,
        renameText = dialogState.renamePlaylistName,
        onTextChange = { dialogState.renamePlaylistName = it },
        existingFolders = uiState.downloadFolders,
        existingPlaylists = uiState.onlinePlaylists,
        hazeState = localHazeState,
        onDismiss = { dialogState.playlistToRename = null },
        onConfirm = { target, newName ->
            viewModel.renamePlaylist(target.id, newName)
            dialogState.playlistToRename = null
        }
    )

    LibraryEditPlaylistDialog(
        visible = dialogState.playlistToEdit != null,
        playlist = activeEditPlaylist,
        editName = editPlaylistName,
        onNameChange = { editPlaylistName = it },
        editCoverUri = editCoverUri,
        shouldResetCover = shouldResetCover,
        onPickCover = { galleryLauncher.launch("image/*") },
        onResetCover = {
            shouldResetCover = true
            editCoverUri = null
        },
        existingPlaylists = uiState.onlinePlaylists,
        hazeState = localHazeState,
        onDismiss = {
            dialogState.playlistToEdit = null
            editCoverUri = null
            shouldResetCover = false
        },
        onConfirm = { target, newName, coverUri, resetCover ->
            if (resetCover) {
                viewModel.updatePlaylist(target.id, newName, null, resetCover = true)
            } else if (coverUri != null) {
                val savedPath = ArtworkUtils.savePlaylistCover(context, target.id, coverUri)
                viewModel.updatePlaylist(target.id, newName, savedPath, resetCover = false)
            } else {
                viewModel.updatePlaylist(target.id, newName, target.customCoverUri, resetCover = false)
            }
            dialogState.playlistToEdit = null
            editCoverUri = null
            shouldResetCover = false
        }
    )

    LibraryCreateDialog(
        visible = dialogState.showCreateDialog,
        selectedTab = selectedTab,
        name = newPlaylistName,
        onNameChange = { newPlaylistName = it },
        existingFolders = uiState.downloadFolders,
        existingPlaylists = uiState.onlinePlaylists,
        hazeState = localHazeState,
        onDismiss = {
            dialogState.showCreateDialog = false
            newPlaylistName = ""
        },
        onConfirm = { trimmedName ->
            if (selectedTab == "Library") {
                viewModel.createPlaylist(trimmedName)
            } else {
                viewModel.createDownloadFolder(trimmedName)
            }
            dialogState.showCreateDialog = false
            newPlaylistName = ""
        }
    )

    LibrarySpotifyImportDialog(
        visible = dialogState.showSpotifyImportDialog,
        linkText = spotifyLinkText,
        onLinkTextChange = { spotifyLinkText = it },
        hazeState = localHazeState,
        onDismiss = {
            dialogState.showSpotifyImportDialog = false
            spotifyLinkText = ""
        },
        onConfirm = { link ->
            viewModel.importSpotifyPlaylist(
                urlOrId = link,
                onSuccess = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
                onError = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }
            )
            dialogState.showSpotifyImportDialog = false
            spotifyLinkText = ""
        }
    )

    LibraryYouTubeImportDialog(
        visible = dialogState.showYouTubeImportDialog,
        linkText = youtubeLinkText,
        onLinkTextChange = { youtubeLinkText = it },
        hazeState = localHazeState,
        onDismiss = {
            dialogState.showYouTubeImportDialog = false
            youtubeLinkText = ""
        },
        onConfirm = { link ->
            viewModel.importYouTubePlaylist(
                urlOrId = link,
                onSuccess = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
                onError = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }
            )
            dialogState.showYouTubeImportDialog = false
            youtubeLinkText = ""
        }
    )

    LibraryImportingProgressDialog(
        isImporting = uiState.isImporting,
        message = uiState.importMessage,
        hazeState = localHazeState
    )

    com.varun.obsidian.core.components.ImportTargetPlaylistPickerDialog(
        pendingTrack = pendingTrackForPlaylist,
        playlists = uiState.onlinePlaylists,
        onDismiss = { viewModel.dismissPendingImportedTrack() },
        onSelectPlaylist = { playlist ->
            viewModel.confirmAddImportedTrack(
                playlist = playlist,
                onSuccess = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
                onError = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }
            )
        },
        onCreatePlaylist = { name ->
            viewModel.createPlaylistAndAddImportedTrack(
                name = name,
                onSuccess = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
                onError = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }
            )
        }
    )
}

@Composable
private fun LibraryDeleteDialog(
    visible: Boolean,
    selectedTab: String,
    playlist: PlaylistEntity?,
    hazeState: dev.chrisbanes.haze.HazeState,
    onDismiss: () -> Unit,
    onConfirm: (PlaylistEntity) -> Unit
) {
    if (!visible || playlist == null) return
    ObsidianDialog(
        visible = true,
        useDialogWindow = true,
        hazeState = null,
        onDismissRequest = onDismiss,
        title = if (selectedTab == "Library") "Delete Playlist" else "Delete Folder",
        message = if (selectedTab == "Downloads") {
            "Are you sure you want to delete '${playlist.name}'? This will also delete downloaded songs."
        } else {
            "Are you sure you want to delete '${playlist.name}'?"
        },
        confirmText = "Delete",
        isDestructive = true,
        onConfirm = { onConfirm(playlist) }
    )
}

@Composable
private fun LibraryRenameDialog(
    visible: Boolean,
    selectedTab: String,
    playlist: PlaylistEntity?,
    renameText: String,
    onTextChange: (String) -> Unit,
    existingFolders: List<PlaylistEntity>,
    existingPlaylists: List<PlaylistEntity>,
    hazeState: dev.chrisbanes.haze.HazeState,
    onDismiss: () -> Unit,
    onConfirm: (PlaylistEntity, String) -> Unit
) {
    if (!visible || playlist == null) return
    val context = LocalContext.current
    ObsidianDialog(
        visible = true,
        useDialogWindow = true,
        hazeState = null,
        onDismissRequest = onDismiss,
        title = if (selectedTab == "Library") "Rename Playlist" else "Rename Folder",
        confirmText = "Save",
        scrollableContent = true,
        onConfirm = {
            val trimmed = renameText.trim()
            if (trimmed.isNotBlank()) {
                val isFolder = playlist.isDownloadFolder || selectedTab == "Downloads"
                val duplicate = if (isFolder) {
                    existingFolders.any { it.id != playlist.id && it.name.trim().equals(trimmed, ignoreCase = true) }
                } else {
                    existingPlaylists.any { it.id != playlist.id && it.name.trim().equals(trimmed, ignoreCase = true) }
                }
                if (duplicate) {
                    val label = if (isFolder) "download folder" else "playlist"
                    android.widget.Toast.makeText(context, "A $label named '$trimmed' already exists", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    onConfirm(playlist, trimmed)
                }
            } else {
                onDismiss()
            }
        }
    ) {
        OutlinedTextField(
            value = renameText,
            onValueChange = onTextChange,
            placeholder = { Text(if (selectedTab == "Library") "New name" else "New folder name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun LibraryEditPlaylistDialog(
    visible: Boolean,
    playlist: PlaylistEntity?,
    editName: String,
    onNameChange: (String) -> Unit,
    editCoverUri: Uri?,
    shouldResetCover: Boolean,
    onPickCover: () -> Unit,
    onResetCover: () -> Unit,
    existingPlaylists: List<PlaylistEntity>,
    hazeState: dev.chrisbanes.haze.HazeState,
    onDismiss: () -> Unit,
    onConfirm: (PlaylistEntity, String, Uri?, Boolean) -> Unit
) {
    if (!visible || playlist == null) return
    val context = LocalContext.current
    val currentCustomCover = playlist.customCoverUri
    val hasCustomCoverActive = (editCoverUri != null || (!currentCustomCover.isNullOrBlank() && !shouldResetCover))
    val previewModel: Any? = when {
        editCoverUri != null -> editCoverUri
        shouldResetCover -> null
        !currentCustomCover.isNullOrBlank() -> currentCustomCover
        else -> null
    }

    ObsidianDialog(
        visible = true,
        useDialogWindow = true,
        hazeState = null,
        onDismissRequest = onDismiss,
        title = "Edit Playlist",
        confirmText = "Save",
        scrollableContent = true,
        onConfirm = {
            val trimmed = editName.trim()
            if (trimmed.isNotBlank()) {
                val duplicate = existingPlaylists.any {
                    it.id != playlist.id && it.name.trim().equals(trimmed, ignoreCase = true)
                }
                if (duplicate) {
                    android.widget.Toast.makeText(context, "A playlist named '$trimmed' already exists", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    onConfirm(playlist, trimmed, editCoverUri, shouldResetCover)
                }
            } else {
                onDismiss()
            }
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(110.dp)
                    .shadow(12.dp, RoundedCornerShape(16.dp))
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF1E2028))
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(16.dp))
                    .clickable { onPickCover() },
                contentAlignment = Alignment.Center
            ) {
                if (previewModel != null) {
                    AsyncImage(
                        model = previewModel,
                        contentDescription = "Cover Preview",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    val urls = playlist.coverArtUrl?.split(",")?.filter { it.isNotBlank() } ?: emptyList()
                    if (urls.isNotEmpty()) {
                        CompositePlaylistCover(
                            urls = urls,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.MusicNote,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.4f),
                            modifier = Modifier.size(44.dp)
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.75f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PhotoCamera,
                        contentDescription = "Change cover",
                        tint = Color.White,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            if (hasCustomCoverActive) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onPickCover,
                        modifier = Modifier.weight(1f).height(38.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Icon(imageVector = Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(text = "Change", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }

                    OutlinedButton(
                        onClick = onResetCover,
                        modifier = Modifier.weight(1f).height(38.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFEF5350)),
                        border = BorderStroke(1.dp, Color(0xFFEF5350).copy(alpha = 0.4f)),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Icon(imageVector = Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(text = "Reset", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            } else {
                OutlinedButton(
                    onClick = onPickCover,
                    modifier = Modifier.fillMaxWidth().height(38.dp),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White.copy(alpha = 0.85f)),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Icon(imageVector = Icons.Rounded.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = "Choose Cover from Gallery", fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            OutlinedTextField(
                value = editName,
                onValueChange = onNameChange,
                label = { Text("Playlist Name", fontSize = 13.sp) },
                placeholder = { Text("Enter playlist name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            )
        }
    }
}

@Composable
private fun LibraryCreateDialog(
    visible: Boolean,
    selectedTab: String,
    name: String,
    onNameChange: (String) -> Unit,
    existingFolders: List<PlaylistEntity>,
    existingPlaylists: List<PlaylistEntity>,
    hazeState: dev.chrisbanes.haze.HazeState,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    if (!visible) return
    val context = LocalContext.current
    ObsidianDialog(
        visible = true,
        useDialogWindow = true,
        hazeState = null,
        onDismissRequest = onDismiss,
        title = if (selectedTab == "Library") "New Playlist" else "New Download Folder",
        confirmText = "Create",
        cancelButtonRed = true,
        scrollableContent = true,
        onConfirm = {
            val trimmed = name.trim()
            if (trimmed.isNotBlank()) {
                val duplicate = if (selectedTab == "Library") {
                    existingPlaylists.any { it.name.trim().equals(trimmed, ignoreCase = true) }
                } else {
                    existingFolders.any { it.name.trim().equals(trimmed, ignoreCase = true) }
                }
                if (duplicate) {
                    val label = if (selectedTab == "Library") "playlist" else "download folder"
                    android.widget.Toast.makeText(context, "A $label named '$trimmed' already exists", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    onConfirm(trimmed)
                }
            } else {
                onDismiss()
            }
        }
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = onNameChange,
            placeholder = { Text(if (selectedTab == "Library") "Playlist name" else "Folder name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun LibrarySpotifyImportDialog(
    visible: Boolean,
    linkText: String,
    onLinkTextChange: (String) -> Unit,
    hazeState: dev.chrisbanes.haze.HazeState,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    if (!visible) return
    ObsidianDialog(
        visible = true,
        useDialogWindow = true,
        hazeState = null,
        onDismissRequest = onDismiss,
        title = "Import from Spotify",
        confirmText = "Import",
        scrollableContent = true,
        onConfirm = {
            val link = linkText.trim()
            if (link.isNotBlank()) {
                onConfirm(link)
            } else {
                onDismiss()
            }
        }
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Paste any public Spotify link (Playlist, Album, or Track). No login or token required.",
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                color = Color(0xFF94A3B8),
                modifier = Modifier.padding(bottom = 12.dp)
            )
            OutlinedTextField(
                value = linkText,
                onValueChange = onLinkTextChange,
                placeholder = { Text("https://open.spotify.com/playlist/..., album/..., or track/...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            )
        }
    }
}

@Composable
private fun LibraryYouTubeImportDialog(
    visible: Boolean,
    linkText: String,
    onLinkTextChange: (String) -> Unit,
    hazeState: dev.chrisbanes.haze.HazeState,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    if (!visible) return
    ObsidianDialog(
        visible = true,
        useDialogWindow = true,
        hazeState = null,
        onDismissRequest = onDismiss,
        title = "Import from YouTube",
        confirmText = "Import",
        scrollableContent = true,
        onConfirm = {
            val link = linkText.trim()
            if (link.isNotBlank()) {
                onConfirm(link)
            } else {
                onDismiss()
            }
        }
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Paste a YouTube or YouTube Music playlist or song link to import.",
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                color = Color(0xFF94A3B8),
                modifier = Modifier.padding(bottom = 12.dp)
            )
            OutlinedTextField(
                value = linkText,
                onValueChange = onLinkTextChange,
                placeholder = { Text("https://music.youtube.com/... or youtube.com/watch?v=...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            )
        }
    }
}

@Composable
private fun LibraryImportingProgressDialog(
    isImporting: Boolean,
    message: String?,
    hazeState: dev.chrisbanes.haze.HazeState
) {
    if (!isImporting) return
    ObsidianDialog(
        visible = true,
        useDialogWindow = true,
        hazeState = null,
        onDismissRequest = {},
        title = "Importing",
        showButtons = false,
        scrollableContent = true
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(36.dp)
            )
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = message ?: "Please wait...",
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                color = Color.White,
                textAlign = TextAlign.Center
            )
        }
    }
}

// ── Components ────────────────────────────────────────────────────────────────

@Composable
private fun SectionHeader(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge.copy(
                fontFamily = SectionHeadingFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 22.sp
            ),
            color = Color.White
        )
        if (!subtitle.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                color = Color(0xFF94A3B8)
            )
        }
    }
}

@Composable
private fun CompactPlaylistRow(
    title: String,
    subtitle: String,
    isLikedSongs: Boolean,
    coverArtUrl: String?,
    customCoverUri: String?,
    modifier: Modifier = Modifier,
    isSyncing: Boolean = false,
    syncProgress: Int = 0,
    syncTotal: Int = 0,
    onClick: () -> Unit,
    onEditClick: (() -> Unit)? = null,
    onRenameClick: (() -> Unit)? = null,
    onDeleteClick: (() -> Unit)? = null,
    onDownloadClick: (() -> Unit)? = null
) {
    var showMenu by remember { mutableStateOf(false) }

    Row(
        modifier = modifier
            .pressableScale(0.98f, hapticsEnabled = false)
            .tapHapticClickable(onClick = onClick)
            .padding(vertical = 5.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF1E212B)),
            contentAlignment = Alignment.Center
        ) {
            when {
                !customCoverUri.isNullOrBlank() -> {
                    AsyncImage(
                        model = customCoverUri,
                        contentDescription = title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                isLikedSongs -> {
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
                            contentDescription = "Liked Songs",
                            tint = Color.White,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                else -> {
                    val urls = coverArtUrl?.split(",")?.filter { it.isNotBlank() } ?: emptyList()
                    if (urls.isNotEmpty()) {
                        CompositePlaylistCover(
                            urls = urls,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.MusicNote,
                            contentDescription = null,
                            tint = Color(0xFF64748B),
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                    color = Color(0xFF94A3B8),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (isSyncing) {
                    Spacer(modifier = Modifier.width(6.dp))
                    CircularProgressIndicator(
                        modifier = Modifier.size(10.dp),
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 1.5.dp
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "$syncProgress/$syncTotal",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        if (!isLikedSongs && (onEditClick != null || onDeleteClick != null || onDownloadClick != null)) {
            Box {
                IconButton(
                    onClick = { showMenu = true },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Options",
                        tint = Color(0xFF94A3B8),
                        modifier = Modifier.size(19.dp)
                    )
                }
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false },
                    modifier = Modifier.background(Color(0xFF1E2028))
                ) {
                    if (onDownloadClick != null) {
                        DropdownMenuItem(
                            text = { Text("Download", color = Color.White) },
                            onClick = {
                                showMenu = false
                                onDownloadClick()
                            },
                            leadingIcon = { Icon(Icons.Rounded.FileDownload, contentDescription = null, tint = Color.White) }
                        )
                    }
                    if (onEditClick != null) {
                        DropdownMenuItem(
                            text = { Text("Edit Cover", color = Color.White) },
                            onClick = {
                                showMenu = false
                                onEditClick()
                            },
                            leadingIcon = { Icon(Icons.Rounded.PhotoCamera, contentDescription = null, tint = Color.White) }
                        )
                    }
                    if (onRenameClick != null) {
                        DropdownMenuItem(
                            text = { Text("Rename", color = Color.White) },
                            onClick = {
                                showMenu = false
                                onRenameClick()
                            },
                            leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null, tint = Color.White) }
                        )
                    }
                    if (onDeleteClick != null) {
                        DropdownMenuItem(
                            text = { Text("Delete", color = Color(0xFFEF5350)) },
                            onClick = {
                                showMenu = false
                                onDeleteClick()
                            },
                            leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null, tint = Color(0xFFEF5350)) }
                        )
                    }
                }
            }
        }
    }
}

private sealed interface EitherLocalEntry {
    data class Scanned(val folder: LocalFolderItem) : EitherLocalEntry
    data class Imported(val playlist: PlaylistEntity) : EitherLocalEntry
}

@Composable
private fun LocalFolderRow(
    folder: LocalFolderItem,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .pressableScale(0.98f, hapticsEnabled = false)
            .tapHapticClickable(onClick = onClick)
            .padding(vertical = 5.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF1E212B)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.5f),
                modifier = Modifier.size(24.dp)
            )
            var imageLoadFailed by remember(folder.albumArtUri) { mutableStateOf(false) }
            if (!folder.albumArtUri.isNullOrBlank() && !imageLoadFailed) {
                AsyncImage(
                    model = folder.albumArtUri,
                    contentDescription = folder.folderName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                    onError = { imageLoadFailed = true }
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = folder.folderName,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "${folder.songCount} songs • On device",
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                color = Color(0xFF94A3B8),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = Color(0xFF64748B),
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun LocalPermissionCard(
    onRequest: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color.Black)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Image(
            painter = painterResource(id = R.drawable.ic_local_file_logo),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(28.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Show Local Device Folders",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "Grant storage access to scan audio files on this phone.",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF94A3B8)
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF262833))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(bounded = true, color = Color.White.copy(alpha = 0.2f)),
                    onClick = onRequest
                )
                .padding(horizontal = 14.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "Grant",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White
            )
        }
    }
}

@Composable
private fun ListenAgainImportCard(
    title: String,
    icon: @Composable () -> Unit,
    cardColor: Color = Color(0xFF1E2028),
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier.width(144.dp)
    ) {
        Box(
            modifier = Modifier
                .size(144.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(cardColor)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(bounded = true),
                    onClick = onClick
                ),
            contentAlignment = Alignment.Center
        ) {
            icon()
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Bold
            ),
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
        )
    }
}

@Composable
fun SpotifyLogo(modifier: Modifier = Modifier, tint: Color = Color.White) {
    Icon(
        painter = painterResource(id = R.drawable.ic_spotify_mono),
        contentDescription = "Spotify",
        tint = tint,
        modifier = modifier
    )
}

@Composable
fun YouTubeLogo(modifier: Modifier = Modifier, tint: Color = Color.White) {
    Icon(
        painter = painterResource(id = R.drawable.ic_youtube_mono),
        contentDescription = "YouTube",
        tint = tint,
        modifier = modifier
    )
}

@Composable
fun PlaylistListItem(
    playlist: PlaylistEntity,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    activeDownloads: List<DownloadEntity> = emptyList(),
    folderActiveProgress: Float? = null,
    localArtworkByUrl: Map<String, String> = emptyMap()
) {
    val isSyncing = playlist.syncState == "SYNCING"
    var showMenu by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressableScale(0.98f, hapticsEnabled = false)
            .tapHapticClickable { onClick() }
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .shadow(6.dp, RoundedCornerShape(8.dp))
                .clip(RoundedCornerShape(8.dp))
        ) {
            if (!playlist.customCoverUri.isNullOrBlank()) {
                AsyncImage(
                    model = playlist.customCoverUri,
                    contentDescription = playlist.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else if (playlist.isLikedSongs) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Brush.linearGradient(listOf(Color(0xFF4527A0), Color(0xFF7E57C2)))),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Rounded.Favorite,
                        contentDescription = "Liked Songs",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }
            } else {
                val rawUrls = playlist.coverArtUrl?.split(",")?.filter { it.isNotBlank() } ?: emptyList()
                val urls = remember(rawUrls, localArtworkByUrl) {
                    rawUrls.map { url ->
                        localArtworkByUrl[url]
                            ?: com.varun.obsidian.core.artwork.ArtworkKey.parse(url)?.value?.let { localArtworkByUrl[it] }
                            ?: url
                    }
                }
                CompositePlaylistCover(
                    urls = urls,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        
        Spacer(modifier = Modifier.width(14.dp))
        
        Column(
            modifier = Modifier
                .weight(1f)
                .wrapContentHeight(),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = playlist.name,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                ),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            if (isSyncing) {
                val activeContribution = if (playlist.isDownloadFolder) {
                    folderActiveProgress ?: if (activeDownloads.isNotEmpty()) {
                        activeDownloads.sumOf { it.progress.toDouble() }.toFloat().coerceAtMost((playlist.syncTotal - playlist.syncProgress).toFloat())
                    } else 0f
                } else 0f
                val progress = if (playlist.syncTotal > 0) {
                    ((playlist.syncProgress.toFloat() + activeContribution) / playlist.syncTotal.toFloat()).coerceIn(0.02f, 1f)
                } else 0.05f
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val label = if (playlist.isDownloadFolder) "Downloading" else "Syncing"
                    Text(
                        text = "$label ${playlist.syncProgress}/${playlist.syncTotal} songs",
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${(progress * 100).toInt()}%",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(CircleShape),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = Color.White.copy(alpha = 0.12f)
                )
            } else {
                val trackCountText = if (playlist.isDownloadFolder && playlist.syncState == "ERROR") {
                    "${playlist.syncProgress}/${playlist.syncTotal} downloaded · Open to retry"
                } else when (playlist.trackCount) {
                    1 -> "1 song"
                    else -> "${playlist.trackCount} songs"
                }
                Text(
                    text = trackCountText,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                    color = Color(0xFF94A3B8),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        
        Box {
            IconButton(
                onClick = { showMenu = true },
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    Icons.Rounded.MoreVert, 
                    contentDescription = "Options", 
                    tint = Color.White.copy(alpha = 0.75f),
                    modifier = Modifier.size(20.dp)
                )
            }
            DropdownMenu(
                expanded = showMenu,
                onDismissRequest = { showMenu = false },
                modifier = Modifier.background(Color(0xFF1E2028))
            ) {
                DropdownMenuItem(
                    text = { Text("Rename", color = Color.White) },
                    onClick = {
                        showMenu = false
                        onRename()
                    },
                    leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null, tint = Color.White) }
                )
                DropdownMenuItem(
                    text = { Text("Delete", color = Color(0xFFEF5350)) },
                    onClick = {
                        showMenu = false
                        onDelete()
                    },
                    leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null, tint = Color(0xFFEF5350)) }
                )
            }
        }
    }
}
