package com.varun.obsidian.features.library

import com.varun.obsidian.theme.obsidian
import com.varun.obsidian.theme.LocalBottomChromeClearance
import com.varun.obsidian.core.components.LikedSongsCover
import com.varun.obsidian.core.components.LIKED_SONGS_TITLE
import com.varun.obsidian.core.components.rememberSelectionFeedback
import androidx.compose.ui.res.pluralStringResource
import com.varun.obsidian.theme.ObsidianChrome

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
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.Person
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.painterResource
import com.varun.obsidian.R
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.varun.obsidian.core.components.CompositePlaylistCover
import com.varun.obsidian.core.components.ObsidianDialog
import com.varun.obsidian.core.components.lightModalTextFieldColors
import com.varun.obsidian.core.components.LightModalStyle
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
    onNavigateToHistory: () -> Unit = {},
    onNavigateToArtist: (String) -> Unit = {}
) {
    LibraryScreenContent(
        viewModel = viewModel,
        onNavigateToLikedSongs = onNavigateToLikedSongs,
        onNavigateToPlaylist = onNavigateToPlaylist,
        onNavigateToHistory = onNavigateToHistory,
        onNavigateToArtist = onNavigateToArtist,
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
    onNavigateToHistory: () -> Unit,
    onNavigateToArtist: (String) -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var selectedTab by remember { mutableStateOf("Library") }
    val libraryListState = rememberLazyListState()
    var favoritesExpanded by rememberSaveable { mutableStateOf(false) }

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
                .background(MaterialTheme.obsidian.bgCanvas)
                .animatedStatusBarsPadding()
                .landscapeSafeHorizontalPadding()
                .padding(top = 12.dp)
        ) {
            LibraryHeaderBar(
                selectedTab = selectedTab,
                onSelectTab = { selectedTab = it },
                onNavigateToHistory = onNavigateToHistory,
                onCreate = { dialogState.showCreateDialog = true }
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
                            contentPadding = PaddingValues(bottom = LocalBottomChromeClearance.current),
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
                                                .background(ObsidianChrome.neutral(Color(0xFF1E2028), MaterialTheme.obsidian.bgSurfaceElevated)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.FileDownload,
                                                contentDescription = null,
                                                tint = ObsidianChrome.neutral(Color(0xFF3A3D44), MaterialTheme.obsidian.textSecondary),
                                                modifier = Modifier.size(40.dp)
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(20.dp))
                                        Text(
                                            text = "Your download folders will appear here",
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = ObsidianChrome.neutral(Color(0xFF6B7280), MaterialTheme.obsidian.textSecondary)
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
                    val favoriteArtists = remember(uiState.onlinePlaylists) { favoriteArtistEntries(uiState.onlinePlaylists) }
                    val allOnlinePlaylists = remember(uiState.onlinePlaylists) {
                        uiState.onlinePlaylists.filterNot(::isFavoriteArtistEntry).sortedByDescending { it.isLikedSongs }
                    }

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
                        contentPadding = PaddingValues(bottom = LocalBottomChromeClearance.current),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        // ── 1. PLAYLISTS SECTION (ONLINE ONLY - ALWAYS RENDERED FIRST ABOVE LOCAL) ──
                        item(key = "section_playlists_header") {
                            Box(modifier = Modifier.elasticListOverscrollItem(libraryOverscroll, "section_playlists_header")) {
                                SectionHeader(
                                    title = "Playlists",
                                    subtitle = if (allOnlinePlaylists.isNotEmpty()) {
                                        pluralStringResource(R.plurals.refactor_online_collections_count, allOnlinePlaylists.size, allOnlinePlaylists.size)
                                    } else "Online collections"
                                )
                            }
                        }

                        if (allOnlinePlaylists.isEmpty()) {
                            item(key = "section_playlists_empty") {
                                Text(
                                    text = "No online playlists yet. Tap + above to create one, or like a song.",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                                    color = MaterialTheme.obsidian.textSecondary,
                                    modifier = Modifier
                                        .elasticListOverscrollItem(libraryOverscroll, "section_playlists_empty")
                                        .padding(horizontal = 16.dp, vertical = 8.dp)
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
                                        contentPadding = PaddingValues(horizontal = 16.dp),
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
                                                            title = LIKED_SONGS_TITLE,
                                                            subtitle = pluralStringResource(R.plurals.refactor_favorite_tracks_count, playlist.trackCount, playlist.trackCount),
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
                                                                else -> pluralStringResource(R.plurals.refactor_songs_count, playlist.trackCount, playlist.trackCount)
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

                        // ── 1b. FAVORITE ARTISTS SECTION (HORIZONTAL CAROUSEL, MAX 5 PER COLUMN) ──
                        item(key = "divider_before_favorite_artists") {
                            Spacer(
                                modifier = Modifier
                                    .elasticListOverscrollItem(libraryOverscroll, "divider_before_favorite_artists")
                                    .height(22.dp)
                            )
                        }
                        item(key = "favorite_artists_header") {
                            Box(modifier = Modifier.elasticListOverscrollItem(libraryOverscroll, "favorite_artists_header")) {
                                SectionHeader(
                                    title = "Favorite Artists",
                                    subtitle = if (favoriteArtists.isNotEmpty()) "${favoriteArtists.size} starred artists" else "Star an artist to pin them here"
                                )
                            }
                        }
                        if (favoriteArtists.isEmpty()) {
                            item(key = "favorite_artists_empty") {
                                Text(
                                    text = "Star an artist to see them here.",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                                    color = MaterialTheme.obsidian.textSecondary,
                                    modifier = Modifier
                                        .elasticListOverscrollItem(libraryOverscroll, "favorite_artists_empty")
                                        .padding(horizontal = 16.dp, vertical = 8.dp)
                                )
                            }
                        } else {
                            item(key = "favorite_artists_carousel") {
                                BoxWithConstraints(
                                    modifier = Modifier
                                        .elasticListOverscrollItem(libraryOverscroll, "favorite_artists_carousel")
                                        .fillMaxWidth()
                                ) {
                                    val columnWidth = minOf(maxWidth * 0.90f, 380.dp)
                                    val columns = favoriteArtists.chunked(if (isLandscapeViewport()) 3 else 5)
                                    LazyRow(
                                        contentPadding = PaddingValues(horizontal = 16.dp),
                                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp)
                                    ) {
                                        items(
                                            count = columns.size,
                                            key = { colIdx -> "fav_artist_col_$colIdx" }
                                        ) { colIdx ->
                                            val colArtists = columns[colIdx]
                                            Column(modifier = Modifier.width(columnWidth)) {
                                                colArtists.forEach { artist ->
                                                    val colors = MaterialTheme.obsidian
                                                    val artUri = artist.customCoverUri?.takeIf { it.isNotBlank() }
                                                        ?: artist.coverArtUrl?.takeIf { it.isNotBlank() }
                                                    Row(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .clip(RoundedCornerShape(12.dp))
                                                            .tapHapticClickable(onClick = {
                                                                viewModel.openFavoriteArtist(artist, onNavigateToArtist) {
                                                                    onNavigateToPlaylist(artist.id)
                                                                }
                                                            })
                                                            .padding(vertical = 7.dp, horizontal = 4.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                    ) {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(50.dp)
                                                                .clip(CircleShape)
                                                                .background(colors.bgSurface),
                                                            contentAlignment = Alignment.Center,
                                                        ) {
                                                            if (artUri != null) {
                                                                AsyncImage(
                                                                    model = remember(artUri) {
                                                                        ArtworkUtils.buildFastThumbnailModel(context, artUri, 150)
                                                                    },
                                                                    contentDescription = favoriteArtistTitle(artist),
                                                                    contentScale = ContentScale.Crop,
                                                                    modifier = Modifier.fillMaxSize().clip(CircleShape),
                                                                )
                                                            } else {
                                                                Icon(
                                                                    imageVector = Icons.Rounded.Person,
                                                                    contentDescription = null,
                                                                    tint = colors.textSecondary,
                                                                    modifier = Modifier.size(24.dp),
                                                                )
                                                            }
                                                        }
                                                        Spacer(Modifier.width(12.dp))
                                                        Column(modifier = Modifier.weight(1f)) {
                                                            Text(
                                                                text = favoriteArtistTitle(artist),
                                                                color = colors.textPrimary,
                                                                style = MaterialTheme.typography.bodyLarge.copy(
                                                                    fontWeight = FontWeight.SemiBold,
                                                                    fontSize = 15.sp,
                                                                ),
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                            )
                                                            Text(
                                                                text = if (artist.trackCount > 0) {
                                                                    "Artist · ${pluralStringResource(R.plurals.refactor_songs_count, artist.trackCount, artist.trackCount)}"
                                                                } else "Artist",
                                                                color = colors.textSecondary,
                                                                style = MaterialTheme.typography.bodySmall,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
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
                            lp.isLikedSongs || !lp.spotifyPlaylistId.isNullOrBlank() || run {
                                val cleanLower = lp.name.trim().lowercase()
                                cleanLower in scannedFolderNamesLower ||
                                    cleanLower.removeSuffix(" (local)") in scannedFolderNamesLower
                            }
                        }
                        val localItemCount = uiState.localFolders.size + importedLocalPlaylists.size

                        item(key = "section_local_header") {
                            Box(modifier = Modifier.elasticListOverscrollItem(libraryOverscroll, "section_local_header")) {
                                SectionHeader(
                                    title = "Local",
                                    subtitle = if (uiState.hasStoragePermission || importedLocalPlaylists.isNotEmpty()) {
                                        pluralStringResource(R.plurals.refactor_folders_on_device_count, localItemCount, localItemCount)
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
                                    color = MaterialTheme.obsidian.textSecondary,
                                    modifier = Modifier
                                        .elasticListOverscrollItem(libraryOverscroll, "local_empty_hint")
                                        .padding(horizontal = 16.dp, vertical = 6.dp)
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
                                        contentPadding = PaddingValues(horizontal = 16.dp),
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
                                                                    else -> pluralStringResource(R.plurals.refactor_device_songs_count, lp.trackCount, lp.trackCount)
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
                                contentPadding = PaddingValues(horizontal = 16.dp),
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
                                                    .background(MaterialTheme.obsidian.bgCanvas),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Add,
                                                    contentDescription = "Import Folder",
                                                    tint = MaterialTheme.obsidian.textPrimary,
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
                                                    .background(MaterialTheme.obsidian.bgCanvas),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                SpotifyLogo(
                                                    modifier = Modifier.size(28.dp),
                                                    tint = MaterialTheme.obsidian.textPrimary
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
                                                    .background(MaterialTheme.obsidian.bgCanvas),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                YouTubeLogo(
                                                    modifier = Modifier.size(28.dp),
                                                    tint = MaterialTheme.obsidian.textPrimary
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

        // Snackbar Host
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .landscapeSafeHorizontalPadding()
                .padding(bottom = LocalBottomChromeClearance.current)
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
    onNavigateToHistory: () -> Unit,
    onCreate: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .height(48.dp)
                .clip(CircleShape)
                .background(MaterialTheme.obsidian.bgSurfaceElevated)
                .padding(4.dp)
        ) {
            val showTabIcons = maxWidth >= 230.dp
            val tabWidth = maxWidth / 2
            val density = LocalDensity.current
            val tabWidthPx = with(density) { tabWidth.toPx() }
            val selectionFeedback = rememberSelectionFeedback()
            val coroutineScope = rememberCoroutineScope()

            val isDownloads = selectedTab == "Downloads"
            val isRtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
            val dirSign = if (isRtl) -1f else 1f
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

            val indicatorColor = MaterialTheme.obsidian.accentMuted
            val libraryTextColor = lerp(MaterialTheme.obsidian.textPrimary, MaterialTheme.obsidian.textPrimary.copy(alpha = 0.6f), progress)
            val downloadsTextColor = lerp(MaterialTheme.obsidian.textPrimary.copy(alpha = 0.6f), MaterialTheme.obsidian.textPrimary, progress)

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(tabWidthPx, selectedTab, isRtl) {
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
                                            val xFromStart = if (isRtl) size.width - change.position.x else change.position.x
                                            val tapIsDownloads = xFromStart >= tabWidthPx
                                            val targetName = if (tapIsDownloads) "Downloads" else "Library"
                                            if (targetName != selectedTab) {
                                                selectionFeedback()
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
                                            val velocityX = dirSign * velocityTracker.calculateVelocity().x
                                            val curOffset = offsetAnimatable.value
                                            val targetName = when {
                                                velocityX > 600f -> "Downloads"
                                                velocityX < -600f -> "Library"
                                                else -> if (curOffset > tabWidthPx * 0.5f) "Downloads" else "Library"
                                            }

                                            if (targetName != selectedTab) {
                                                selectionFeedback()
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
                                        val totalDeltaX = dirSign * (change.position.x - downX)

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
                                        val targetName = selectedTab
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
                            .fillMaxHeight()
                            .semantics(mergeDescendants = true) {
                                role = Role.Tab
                                selected = !isDownloads
                                onClick {
                                    if (isDownloads) {
                                        selectionFeedback()
                                        onSelectTab("Library")
                                    }
                                    true
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (showTabIcons) {
                                Icon(
                                    imageVector = Icons.Rounded.LibraryMusic,
                                    contentDescription = null,
                                    tint = libraryTextColor,
                                    modifier = Modifier.size(24.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text(
                                text = "Library",
                                color = libraryTextColor,
                                fontWeight = if (progress < 0.5f) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .semantics(mergeDescendants = true) {
                                role = Role.Tab
                                selected = isDownloads
                                onClick {
                                    if (!isDownloads) {
                                        selectionFeedback()
                                        onSelectTab("Downloads")
                                    }
                                    true
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (showTabIcons) {
                                Icon(
                                    imageVector = Icons.Rounded.FileDownload,
                                    contentDescription = null,
                                    tint = downloadsTextColor,
                                    modifier = Modifier.size(24.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text(
                                text = "Downloads",
                                color = downloadsTextColor,
                                fontWeight = if (progress >= 0.5f) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(MaterialTheme.obsidian.bgSurfaceElevated)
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
                tint = MaterialTheme.obsidian.textPrimary,
                modifier = Modifier.size(24.dp)
            )
        }
        Box(
            modifier = Modifier.size(48.dp).clip(CircleShape)
                .background(MaterialTheme.obsidian.bgSurfaceElevated)
                .tapHapticClickable(onClick = onCreate),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Rounded.Add,
                contentDescription = if (selectedTab == "Library") "Create Playlist" else "Create Download Folder",
                tint = MaterialTheme.obsidian.textPrimary,
                modifier = Modifier.size(24.dp)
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

    var pendingMediaDeletes by remember {
        mutableStateOf<List<com.varun.obsidian.core.data.repository.DownloadRepository.PendingMediaDelete>>(emptyList())
    }
    val mediaDeleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK && pendingMediaDeletes.isNotEmpty()) {
            viewModel.finalizePendingMediaDeletes(pendingMediaDeletes)
        } else if (pendingMediaDeletes.isNotEmpty()) {
            scope.launch { snackbarHostState.showSnackbar("Permission denied — audio files remain in storage.") }
        }
        pendingMediaDeletes = emptyList()
    }
    val requestPendingMediaDeletes: (List<com.varun.obsidian.core.data.repository.DownloadRepository.PendingMediaDelete>) -> Unit = { items ->
        if (items.isNotEmpty()) {
            val launched = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                runCatching {
                    val intent = android.provider.MediaStore.createDeleteRequest(
                        context.contentResolver,
                        items.map { it.uri }
                    )
                    pendingMediaDeletes = items
                    mediaDeleteLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(intent.intentSender).build())
                    true
                }.getOrDefault(false)
            } else {
                val firstSender = items.firstOrNull { it.fallbackIntentSender != null }?.fallbackIntentSender
                if (firstSender != null) {
                    pendingMediaDeletes = items
                    mediaDeleteLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(firstSender).build())
                    true
                } else false
            }
            if (!launched) {
                scope.launch { snackbarHostState.showSnackbar("Could not remove audio files from storage.") }
            }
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
            viewModel.deleteLibraryItem(
                item = toDelete,
                onPendingMediaDeletes = requestPendingMediaDeletes,
                onError = { message ->
                    scope.launch { snackbarHostState.showSnackbar(message) }
                }
            )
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
        useLightThemePalette = true,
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
        useLightThemePalette = true,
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
            colors = if (ObsidianChrome.lightMode) lightModalTextFieldColors() else androidx.compose.material3.OutlinedTextFieldDefaults.colors(),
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
        useLightThemePalette = true,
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
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = ObsidianChrome.neutral(Color(0xFFEF5350), LightModalStyle.destructive)),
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
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = ObsidianChrome.neutral(Color.White.copy(alpha = 0.85f), LightModalStyle.supporting)),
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
        useLightThemePalette = true,
        visible = true,
        useDialogWindow = true,
        hazeState = null,
        onDismissRequest = onDismiss,
        title = if (selectedTab == "Library") "New Playlist" else "New Download Folder",
        confirmText = "Create",
        confirmEnabled = !ObsidianChrome.lightMode || name.isNotBlank(),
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
            colors = if (ObsidianChrome.lightMode) lightModalTextFieldColors() else androidx.compose.material3.OutlinedTextFieldDefaults.colors(),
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
        useLightThemePalette = true,
        visible = true,
        useDialogWindow = true,
        hazeState = null,
        onDismissRequest = onDismiss,
        title = "Import from Spotify",
        confirmText = "Import",
        confirmEnabled = !ObsidianChrome.lightMode || linkText.isNotBlank(),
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
                color = MaterialTheme.obsidian.textSecondary,
                modifier = Modifier.padding(bottom = 12.dp)
            )
            OutlinedTextField(
                value = linkText,
                onValueChange = onLinkTextChange,
                placeholder = { Text("https://open.spotify.com/playlist/..., album/..., or track/...") },
                colors = if (ObsidianChrome.lightMode) lightModalTextFieldColors() else androidx.compose.material3.OutlinedTextFieldDefaults.colors(),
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
        useLightThemePalette = true,
        visible = true,
        useDialogWindow = true,
        hazeState = null,
        onDismissRequest = onDismiss,
        title = "Import from YouTube",
        confirmText = "Import",
        confirmEnabled = !ObsidianChrome.lightMode || linkText.isNotBlank(),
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
                color = MaterialTheme.obsidian.textSecondary,
                modifier = Modifier.padding(bottom = 12.dp)
            )
            OutlinedTextField(
                value = linkText,
                onValueChange = onLinkTextChange,
                placeholder = { Text("https://music.youtube.com/... or youtube.com/watch?v=...") },
                colors = if (ObsidianChrome.lightMode) lightModalTextFieldColors() else androidx.compose.material3.OutlinedTextFieldDefaults.colors(),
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
        useLightThemePalette = true,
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
                color = MaterialTheme.obsidian.textPrimary,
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
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 22.sp
            ),
            color = MaterialTheme.obsidian.textPrimary
        )
        if (!subtitle.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                color = MaterialTheme.obsidian.textSecondary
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
                .background(MaterialTheme.obsidian.bgSurfaceElevated),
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
                isLikedSongs -> LikedSongsCover(Modifier.fillMaxSize())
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
                            tint = MaterialTheme.obsidian.textSecondary,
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
                color = MaterialTheme.obsidian.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                    color = MaterialTheme.obsidian.textSecondary,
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
                        tint = MaterialTheme.obsidian.textSecondary,
                        modifier = Modifier.size(19.dp)
                    )
                }
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false },
                    containerColor = ObsidianChrome.neutral(Color(0xFF1E2028), MaterialTheme.obsidian.bgSurfaceElevated)
                ) {
                    if (onDownloadClick != null) {
                        DropdownMenuItem(
                            text = { Text("Download", color = ObsidianChrome.neutral(Color.White, MaterialTheme.obsidian.textPrimary)) },
                            onClick = {
                                showMenu = false
                                onDownloadClick()
                            },
                            leadingIcon = { Icon(Icons.Rounded.FileDownload, contentDescription = null, tint = ObsidianChrome.neutral(Color.White, MaterialTheme.obsidian.textPrimary)) }
                        )
                    }
                    if (onEditClick != null) {
                        DropdownMenuItem(
                            text = { Text("Edit Cover", color = ObsidianChrome.neutral(Color.White, MaterialTheme.obsidian.textPrimary)) },
                            onClick = {
                                showMenu = false
                                onEditClick()
                            },
                            leadingIcon = { Icon(Icons.Rounded.PhotoCamera, contentDescription = null, tint = ObsidianChrome.neutral(Color.White, MaterialTheme.obsidian.textPrimary)) }
                        )
                    }
                    if (onRenameClick != null) {
                        DropdownMenuItem(
                            text = { Text("Rename", color = ObsidianChrome.neutral(Color.White, MaterialTheme.obsidian.textPrimary)) },
                            onClick = {
                                showMenu = false
                                onRenameClick()
                            },
                            leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null, tint = ObsidianChrome.neutral(Color.White, MaterialTheme.obsidian.textPrimary)) }
                        )
                    }
                    if (onDeleteClick != null) {
                        DropdownMenuItem(
                            text = { Text("Delete", color = ObsidianChrome.neutral(Color(0xFFEF5350), Color(0xFF9A252B))) },
                            onClick = {
                                showMenu = false
                                onDeleteClick()
                            },
                            leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null, tint = ObsidianChrome.neutral(Color(0xFFEF5350), Color(0xFF9A252B))) }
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
                .background(MaterialTheme.obsidian.bgSurfaceElevated),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = ObsidianChrome.neutral(Color.White.copy(alpha = 0.5f), ObsidianChrome.lightMuted),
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
                color = MaterialTheme.obsidian.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "${pluralStringResource(R.plurals.refactor_songs_count, folder.songCount, folder.songCount)} • On device",
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                color = MaterialTheme.obsidian.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.obsidian.textSecondary,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun LocalPermissionCard(
    onRequest: () -> Unit
) {
    val cardBg = ObsidianChrome.neutral(MaterialTheme.obsidian.bgCanvas, ObsidianChrome.lightRaised)
    val grantBg = ObsidianChrome.neutral(Color(0xFF262833), ObsidianChrome.ink)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(cardBg)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Image(
            painter = painterResource(id = R.drawable.ic_local_file_logo),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(MaterialTheme.obsidian.textPrimary),
            modifier = Modifier.size(28.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Show Local Device Folders",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.obsidian.textPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "Grant storage access to scan audio files on this phone.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.obsidian.textSecondary
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(grantBg)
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
    cardColor: Color = ObsidianChrome.neutral(Color(0xFF1E2028), ObsidianChrome.lightRaised),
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
            color = MaterialTheme.obsidian.textPrimary,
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
            .padding(horizontal = 16.dp, vertical = 8.dp),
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
                LikedSongsCover(Modifier.fillMaxSize())
            } else {
                val rawUrls = playlist.coverArtUrl?.split(",")?.filter { it.isNotBlank() } ?: emptyList()
                val urls = remember(rawUrls, localArtworkByUrl) {
                    rawUrls.map { url ->
                        localArtworkByUrl[url]
                            ?: com.varun.obsidian.core.artwork.ArtworkKey.parse(url)?.value?.let { localArtworkByUrl[it] }
                            ?: url
                    }
                }
                if (ObsidianChrome.lightMode && playlist.isDownloadFolder && urls.isEmpty()) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.obsidian.bgSurfaceElevated),
                        contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Rounded.Folder,
                            contentDescription = null,
                            tint = MaterialTheme.obsidian.textSecondary,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                } else {
                    CompositePlaylistCover(urls = urls, modifier = Modifier.fillMaxSize())
                }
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
                color = MaterialTheme.obsidian.textPrimary,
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
                    trackColor = ObsidianChrome.neutral(Color.White.copy(alpha = 0.12f), MaterialTheme.obsidian.textSecondary.copy(alpha = 0.18f))
                )
            } else {
                val trackCountText = if (playlist.isDownloadFolder && playlist.syncState == "ERROR") {
                    "${playlist.syncProgress}/${playlist.syncTotal} downloaded · Open to retry"
                } else when (playlist.trackCount) {
                    1 -> "1 song"
                    else -> pluralStringResource(R.plurals.refactor_songs_count, playlist.trackCount, playlist.trackCount)
                }
                Text(
                    text = trackCountText,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                    color = MaterialTheme.obsidian.textSecondary,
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
                    tint = ObsidianChrome.neutral(Color.White.copy(alpha = 0.75f), MaterialTheme.obsidian.textSecondary),
                    modifier = Modifier.size(20.dp)
                )
            }
            DropdownMenu(
                expanded = showMenu,
                onDismissRequest = { showMenu = false },
                containerColor = ObsidianChrome.neutral(Color(0xFF1E2028), MaterialTheme.obsidian.bgSurfaceElevated)
            ) {
                DropdownMenuItem(
                    text = { Text("Rename", color = ObsidianChrome.neutral(Color.White, MaterialTheme.obsidian.textPrimary)) },
                    onClick = {
                        showMenu = false
                        onRename()
                    },
                    leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null, tint = ObsidianChrome.neutral(Color.White, MaterialTheme.obsidian.textPrimary)) }
                )
                DropdownMenuItem(
                    text = { Text("Delete", color = ObsidianChrome.neutral(Color(0xFFEF5350), Color(0xFF9A252B))) },
                    onClick = {
                        showMenu = false
                        onDelete()
                    },
                    leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null, tint = ObsidianChrome.neutral(Color(0xFFEF5350), Color(0xFF9A252B))) }
                )
            }
        }
    }
}
