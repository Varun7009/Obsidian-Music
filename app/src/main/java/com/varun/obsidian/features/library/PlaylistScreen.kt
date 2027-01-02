package com.varun.obsidian.features.library

import com.varun.obsidian.theme.obsidian
import com.varun.obsidian.theme.LocalBottomChromeClearance
import com.varun.obsidian.theme.ObsidianLayout
import com.varun.obsidian.theme.ObsidianChrome
import com.varun.obsidian.theme.ReportLightDetailTint
import com.varun.obsidian.core.ui.backdropSource
import com.varun.obsidian.core.components.detailBackGlass
import com.varun.obsidian.core.components.detailBackGlassSource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.HazeInputScale
import com.varun.obsidian.core.ui.optimizedHazeEffect
import com.varun.obsidian.core.components.pressableScale
import com.varun.obsidian.core.components.tapHapticClickable
import com.varun.obsidian.core.ui.LocalHazeState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import com.varun.obsidian.core.components.ObsidianDialog
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import androidx.compose.ui.platform.LocalContext
import com.varun.obsidian.core.utils.ArtworkUtils
import com.varun.obsidian.core.data.local.PlaylistTrackEntity
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.components.TrackActionRow
import com.varun.obsidian.core.components.TrackActionViewModel
import com.varun.obsidian.core.components.SwipeToQueueContainer
import com.varun.obsidian.core.components.elasticListOverscrollItem
import com.varun.obsidian.core.components.rememberElasticListOverscroll
import com.varun.obsidian.core.playback.PlaybackController
import com.varun.obsidian.core.ui.FrostedGlassBox
import com.varun.obsidian.core.utils.animatedStatusBarsPadding
import com.varun.obsidian.core.utils.isLandscapeViewport
import com.varun.obsidian.core.utils.landscapeSafeHorizontalPadding

enum class SongSort(val label: String) {
    DEFAULT("Default"),
    TITLE_ASC("Title (A–Z)"),
    TITLE_DESC("Title (Z–A)"),
    DATE_ADDED_DESC("Date added (newest)"),
    DATE_ADDED_ASC("Date added (oldest)");
}

private fun List<PlaylistTrackEntity>.sortedWithOrder(sort: SongSort): List<PlaylistTrackEntity> = when (sort) {
    SongSort.DEFAULT -> this
    SongSort.TITLE_ASC -> sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    SongSort.TITLE_DESC -> sortedWith(compareByDescending(String.CASE_INSENSITIVE_ORDER) { it.title })
    SongSort.DATE_ADDED_ASC -> withIndex()
        .sortedWith(
            compareBy<IndexedValue<PlaylistTrackEntity>> { it.value.timestamp }
                .thenBy { it.index }
        )
        .map { it.value }
    SongSort.DATE_ADDED_DESC -> withIndex()
        .sortedWith(
            compareByDescending<IndexedValue<PlaylistTrackEntity>> { it.value.timestamp }
                .thenByDescending { it.index }
        )
        .map { it.value }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistScreen(
    onNavigateBack: () -> Unit,
    playbackController: com.varun.obsidian.core.playback.PlaybackController,
    isSelectionModeActive: Boolean = false,
    onSelectionModeChange: (Boolean) -> Unit = {},
    viewModel: PlaylistViewModel = hiltViewModel(),
    actionViewModel: com.varun.obsidian.features.player.PlayerActionViewModel = hiltViewModel(),
    trackActionViewModel: TrackActionViewModel = hiltViewModel()
) {
    val playlist by viewModel.playlist.collectAsStateWithLifecycle()
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val downloads by actionViewModel.downloads.collectAsStateWithLifecycle()
    val recommendations by viewModel.recommendations.collectAsStateWithLifecycle()
    val isRecommendationsLoading by viewModel.isRecommendationsLoading.collectAsStateWithLifecycle()
    val addedRecommendationIds by viewModel.addedRecommendationIds.collectAsStateWithLifecycle()
    var selectedTracks by remember { mutableStateOf(setOf<Long>()) }
    var trackToDelete by remember { mutableStateOf<com.varun.obsidian.core.data.local.PlaylistTrackEntity?>(null) }
    var showBulkDeleteConfirm by remember { mutableStateOf(false) }

    com.varun.obsidian.core.utils.RobustImmersiveMode(enabled = true)

    var showEditDialog by remember { mutableStateOf(false) }
    var editName by remember { mutableStateOf("") }
    var editCoverUri by remember { mutableStateOf<Uri?>(null) }
    var shouldResetCover by remember { mutableStateOf(false) }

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
        }
        pendingMediaDeletes = emptyList()
    }
    val requestPendingMediaDeletes: (List<com.varun.obsidian.core.data.repository.DownloadRepository.PendingMediaDelete>) -> Unit = { items ->
        if (items.isNotEmpty()) {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                runCatching {
                    val intent = android.provider.MediaStore.createDeleteRequest(
                        context.contentResolver,
                        items.map { it.uri }
                    )
                    pendingMediaDeletes = items
                    mediaDeleteLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(intent.intentSender).build())
                }
            } else {
                val firstSender = items.firstOrNull { it.fallbackIntentSender != null }?.fallbackIntentSender
                if (firstSender != null) {
                    pendingMediaDeletes = items
                    mediaDeleteLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(firstSender).build())
                }
            }
        }
    }

    val lightDetail = ObsidianChrome.lightMode
    val artworkModel = playlist?.customCoverUri?.takeIf { it.isNotBlank() }
        ?: playlist?.coverArtUrl?.split(",")?.firstOrNull { it.isNotBlank() }
    var artworkColor by remember(artworkModel) { mutableStateOf<Color?>(null) }
    LaunchedEffect(artworkModel, lightDetail) {
        if (lightDetail && artworkModel != null) {
            val request = coil.request.ImageRequest.Builder(context).data(artworkModel).size(128).allowHardware(false).build()
            val result = coil.Coil.imageLoader(context).execute(request) as? coil.request.SuccessResult
            val bitmap = (result?.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
            if (bitmap != null) artworkColor = com.varun.obsidian.features.artist.extractThemeColor(bitmap)
        }
    }
    val playlistBase = if (lightDetail) artworkColor?.let(ObsidianChrome::detailWash) ?: ObsidianChrome.lightBase else Color.Black
    ReportLightDetailTint(playlistBase)

    val listState = rememberLazyListState()

    // Playlist-scoped search: button in the header expands an inline field that filters
    // ONLY this playlist's tracks. Purely local — never touches the global library.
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

    val canSort = playlist?.isLikedSongs != true
    val sortOrder by viewModel.sortOrder.collectAsStateWithLifecycle()
    var sortMenuOpen by remember { mutableStateOf(false) }
    val canReorder = canSort && tracks.size > 1
    val isSyncedPlaylist = playlist?.canSyncSource() == true
    val sourceName = if (playlist?.spotifyPlaylistId?.startsWith("yt:") == true) "YouTube Music" else "Spotify"
    // Synced playlists keep a hand-made order through syncs until the user restores the source order.
    val canRestoreSourceOrder = isSyncedPlaylist && playlist?.customOrder == true
    var showReorderDialog by remember { mutableStateOf(false) }

    val sortedTracks = remember(tracks, sortOrder, canSort) {
        if (canSort) tracks.sortedWithOrder(sortOrder) else tracks
    }

    val filteredTracks = remember(sortedTracks, searchQuery) {
        if (searchQuery.isBlank()) sortedTracks
        else sortedTracks.filter {
            it.title.contains(searchQuery, ignoreCase = true) ||
                it.artist.contains(searchQuery, ignoreCase = true)
        }
    }

    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(Unit) {
        val window = (view.context as? android.app.Activity)?.window ?: generateSequence(view.context) {
            (it as? android.content.ContextWrapper)?.baseContext
        }.firstNotNullOfOrNull { it as? android.app.Activity }?.window
        val insetsController = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        com.varun.obsidian.core.utils.StatusBarVisibilityCoordinator.apply(
            window = window,
            controller = insetsController,
            hide = true,
        )
        onDispose {
            onSelectionModeChange(false)
        }
    }
    val topBarAlpha by remember {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) 1f
            else (listState.firstVisibleItemScrollOffset / 500f).coerceIn(0f, 1f)
        }
    }

    val isLandscape = isLandscapeViewport()
    val localHazeState = remember { dev.chrisbanes.haze.HazeState() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(playlistBase)
            .landscapeSafeHorizontalPadding()
    ) {
        val listOverscroll = rememberElasticListOverscroll(listState, headerCount = 1)
        CompositionLocalProvider(
            LocalHazeState provides localHazeState,
            LocalOverscrollFactory provides listOverscroll.factory
        ) {
            LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .detailBackGlassSource(localHazeState)
                .background(playlistBase),
            contentPadding = PaddingValues(bottom = LocalBottomChromeClearance.current)
        ) {
        item(key = "playlist_hero_header") {
            // Hero Header
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            if (lightDetail) artworkColor?.let { androidx.compose.ui.graphics.lerp(playlistBase, it, 0.12f) } ?: playlistBase
                            else MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                            playlistBase.copy(alpha = 0.95f),
                            playlistBase
                        )
                    )
                )
        ) {
            val rawUrls = playlist?.coverArtUrl?.split(",")?.filter { it.isNotBlank() } ?: emptyList()
            val localArtworkByUrl = remember(downloads) {
                buildMap<String, String> {
                    for (dl in downloads) {
                        val art = dl.localArtworkPath?.takeIf { it.isNotBlank() } ?: continue
                        if (dl.thumbnailUrl.isNotBlank()) {
                            put(dl.thumbnailUrl, art)
                            com.varun.obsidian.core.artwork.ArtworkKey.parse(dl.thumbnailUrl)?.value?.let { key ->
                                put(key, art)
                            }
                        }
                    }
                }
            }
            val urls = remember(rawUrls, localArtworkByUrl) {
                rawUrls.map { url ->
                    localArtworkByUrl[url]
                        ?: com.varun.obsidian.core.artwork.ArtworkKey.parse(url)?.value?.let { localArtworkByUrl[it] }
                        ?: url
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        top = if (isLandscape) 24.dp else 56.dp,
                        start = 20.dp,
                        end = 20.dp,
                        bottom = if (isLandscape) 12.dp else 18.dp
                    )
            ) {
                // 1st: Art or Playlist Image (Centered with Glow)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = if (isLandscape) 4.dp else 10.dp, bottom = if (isLandscape) 12.dp else 20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(if (isLandscape) 120.dp else 175.dp)
                            .shadow(
                                elevation = 42.dp,
                                shape = RoundedCornerShape(16.dp),
                                ambientColor = MaterialTheme.colorScheme.primary,
                                spotColor = MaterialTheme.colorScheme.primary
                            )
                            .clip(RoundedCornerShape(16.dp))
                            .background(ObsidianChrome.neutral(Color(0xFF1E2028), ObsidianChrome.lightRaised)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MusicNote,
                            contentDescription = null,
                            tint = ObsidianChrome.detailInk.copy(alpha = 0.45f),
                            modifier = Modifier.size(64.dp)
                        )
                        if (!playlist?.customCoverUri.isNullOrBlank()) {
                            AsyncImage(
                                model = playlist?.customCoverUri,
                                contentDescription = "Playlist Cover",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else if (urls.isNotEmpty()) {
                            com.varun.obsidian.core.components.CompositePlaylistCover(
                                urls = urls,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }

                // 2nd: Below it the playlist name and near it pencil icon
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                ) {
                    Text(
                        text = playlist?.name ?: "Playlist",
                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                        color = ObsidianChrome.detailInk,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    IconButton(
                        onClick = {
                            editName = playlist?.name.orEmpty()
                            editCoverUri = null
                            shouldResetCover = false
                            showEditDialog = true
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = "Edit Playlist",
                            tint = ObsidianChrome.detailInk.copy(alpha = 0.7f),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                val trackCountText = when (tracks.size) {
                    1 -> "Playlist • 1 track"
                    else -> "Playlist • ${tracks.size} tracks"
                }
                Text(
                    text = trackCountText,
                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.7.sp),
                    color = ObsidianChrome.detailInk.copy(alpha = 0.70f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                )

                Spacer(modifier = Modifier.height(16.dp))

                // 3rd: Centered Action Buttons (Shuffle, Play Pill, Sort, Search, Sync, Download)
                // With both Sort and Sync visible, this becomes a six-item row that overflows narrow phones.
                val compactActions = canSort &&
                    playlist?.canSyncSource() == true &&
                    androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 440
                val circleSize = if (compactActions) 40.dp else 46.dp
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = if (compactActions) 10.dp else 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(if (compactActions) 8.dp else 10.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Shuffle Circle Button
                    Box(
                        modifier = Modifier
                            .size(circleSize)
                            .clip(CircleShape)
                            .background(ObsidianChrome.detailInk.copy(alpha = 0.14f))
                            .pressableScale(hapticsEnabled = false)
                            .tapHapticClickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { viewModel.playShuffled(sortedTracks) }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shuffle,
                            contentDescription = "Shuffle",
                            tint = ObsidianChrome.detailInk,
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    // Play Pill Button
                    Box(
                        modifier = Modifier
                            .height(circleSize)
                            .clip(RoundedCornerShape(25.dp))
                            .background(ObsidianChrome.detailInk)
                            .pressableScale(hapticsEnabled = false)
                            .tapHapticClickable {
                                if (sortedTracks.isNotEmpty()) {
                                    val firstTrack = SearchResult(
                                        videoId = sortedTracks.first().videoId,
                                        title = sortedTracks.first().title,
                                        uploader = sortedTracks.first().artist,
                                        thumbnailUrl = sortedTracks.first().thumbnailUrl
                                    )
                                    viewModel.playTrack(firstTrack, sortedTracks)
                                }
                            }
                            .padding(horizontal = if (compactActions) 14.dp else 22.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "Play",
                                tint = ObsidianChrome.neutral(Color.Black, Color.White),
                                modifier = Modifier.size(26.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Play",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = ObsidianChrome.neutral(Color.Black, Color.White)
                            )
                        }
                    }

                    if (canSort) {
                        // Sort Circle Button with anchored DropdownMenu
                        Box {
                            Box(
                                modifier = Modifier
                                    .size(circleSize)
                                    .clip(CircleShape)
                                    .background(ObsidianChrome.detailInk.copy(alpha = 0.14f))
                                    .pressableScale(hapticsEnabled = false)
                                    .tapHapticClickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = { sortMenuOpen = true }
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Sort,
                                    contentDescription = "Sort tracks",
                                    tint = ObsidianChrome.detailInk,
                                    modifier = Modifier.size(22.dp)
                                )
                            }

                            DropdownMenu(
                                expanded = sortMenuOpen,
                                onDismissRequest = { sortMenuOpen = false },
                                shape = RoundedCornerShape(16.dp),
                                containerColor = ObsidianChrome.neutral(Color(0xFF141416), MaterialTheme.obsidian.bgSurfaceElevated),
                                border = androidx.compose.foundation.BorderStroke(1.dp, ObsidianChrome.detailInk.copy(alpha = 0.15f)),
                                modifier = Modifier.width(240.dp)
                            ) {
                                SongSort.entries.forEach { option ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = option.label,
                                                color = if (option == sortOrder) MaterialTheme.colorScheme.primary else ObsidianChrome.detailInk,
                                                fontWeight = if (option == sortOrder) FontWeight.Bold else FontWeight.Normal,
                                                fontSize = 14.sp,
                                                maxLines = 1
                                            )
                                        },
                                        trailingIcon = {
                                            if (option == sortOrder) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Check,
                                                    contentDescription = "Selected",
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            } else {
                                                Spacer(modifier = Modifier.size(18.dp))
                                            }
                                        },
                                        onClick = {
                                            viewModel.updateSortOrder(option)
                                            sortMenuOpen = false
                                        }
                                    )
                                }
                                if (canReorder) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(vertical = 4.dp),
                                        color = ObsidianChrome.detailInk.copy(alpha = 0.12f)
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = "Edit order…",
                                                color = ObsidianChrome.detailInk,
                                                fontSize = 14.sp,
                                                maxLines = 1
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Rounded.DragHandle,
                                                contentDescription = null,
                                                tint = ObsidianChrome.detailInk,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        },
                                        onClick = {
                                            sortMenuOpen = false
                                            showReorderDialog = true
                                        }
                                    )
                                }
                                if (canRestoreSourceOrder) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = "Use $sourceName order",
                                                color = ObsidianChrome.detailInk,
                                                fontSize = 14.sp,
                                                maxLines = 1
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Rounded.Refresh,
                                                contentDescription = null,
                                                tint = ObsidianChrome.detailInk,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        },
                                        onClick = {
                                            sortMenuOpen = false
                                            viewModel.restoreSourceOrder { msg ->
                                                android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // Search Circle Button
                    Box(
                        modifier = Modifier
                            .size(circleSize)
                            .clip(CircleShape)
                            .background(ObsidianChrome.detailInk.copy(alpha = 0.14f))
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
                            tint = ObsidianChrome.detailInk,
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    // Sync Circle Button (Spotify / YouTube imported playlist)
                    val hasSourceSync = playlist?.canSyncSource() == true
                    if (hasSourceSync) {
                        val isSyncingSource = playlist?.syncState == "SYNCING"
                        val rotation = if (isSyncingSource) rememberInfiniteTransition(label = "sync_rotate").animateFloat(
                            initialValue = 0f,
                            targetValue = 360f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(1000, easing = LinearEasing),
                                repeatMode = RepeatMode.Restart
                            ),
                            label = "rotation"
                        ) else null

                        Box(
                            modifier = Modifier
                                .size(circleSize)
                                .clip(CircleShape)
                                .background(ObsidianChrome.detailInk.copy(alpha = 0.14f))
                                .pressableScale(hapticsEnabled = false)
                                .tapHapticClickable {
                                    viewModel.syncSourcePlaylist { msg ->
                                        android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Sync playlist",
                                tint = if (isSyncingSource) MaterialTheme.colorScheme.primary else ObsidianChrome.detailInk,
                                modifier = Modifier
                                    .size(22.dp)
                                    .graphicsLayer { rotationZ = rotation?.value ?: 0f }
                            )
                        }
                    }

                    // Smart Delta Download Circle Button (Library triggers cleanly via Toast; live progress UI stays in Downloads)
                    val isDownloadFolder = playlist?.isDownloadFolder == true
                    val showDownloadIndicators = shouldShowDownloadTrackIndicators(isDownloadFolder)
                    val completedVideoIds = remember(downloads) {
                        downloads.filter { it.status == "COMPLETED" }.map { it.videoId }.toSet()
                    }
                    val missingTracks = remember(tracks, completedVideoIds) {
                        tracks.filter { it.videoId !in completedVideoIds }
                    }
                    val isFullyDownloaded = tracks.isNotEmpty() && missingTracks.isEmpty()
                    val isAnyDownloading = remember(downloads, tracks, showDownloadIndicators) {
                        showDownloadIndicators &&
                            tracks.any { t -> downloads.any { d -> d.videoId == t.videoId && (d.status == "DOWNLOADING" || d.status == "PENDING") } }
                    }

                    Box(
                        modifier = Modifier
                            .size(circleSize)
                            .clip(CircleShape)
                            .background(ObsidianChrome.detailInk.copy(alpha = 0.14f))
                            .pressableScale(hapticsEnabled = false)
                            .tapHapticClickable {
                                if (isFullyDownloaded) {
                                    android.widget.Toast.makeText(
                                        context,
                                        if (tracks.size == 1) "This song is already downloaded offline!"
                                        else "All ${tracks.size} songs are already downloaded offline!",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    viewModel.startBatchDownload { msg ->
                                        android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (isAnyDownloading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = MaterialTheme.colorScheme.primary,
                                strokeWidth = 2.dp
                            )
                        } else {
                            val showCheck = showDownloadIndicators && isFullyDownloaded
                            Icon(
                                imageVector = if (showCheck) Icons.Rounded.Check else Icons.Rounded.FileDownload,
                                contentDescription = if (showCheck) "All Downloaded" else "Download Playlist",
                                tint = if (showCheck) MaterialTheme.colorScheme.primary else ObsidianChrome.detailInk,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }
        }
        } // Close item block

        val syncMessage = playlist?.syncState.orEmpty()
        if (syncMessage.startsWith("Spotify ") || (syncMessage == "ERROR" && !playlist?.spotifyPlaylistId.isNullOrBlank())) {
            item(key = "playlist_sync_result") {
                Text(
                    text = if (syncMessage == "ERROR") "Import interrupted. Tap sync to retry." else syncMessage,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = ObsidianChrome.detailInk
                )
            }
        }

        // Background sync progress indicator (Spotify / YouTube imported playlist)
        if (playlist?.syncState == "SYNCING") {
            item(key = "playlist_sync_progress") {
                val progress = if ((playlist?.syncTotal ?: 0) > 0) {
                    (playlist?.syncProgress?.toFloat() ?: 0f) / (playlist?.syncTotal?.toFloat() ?: 1f)
                } else 0f
                Column(
                    modifier = Modifier
                        .elasticListOverscrollItem(listOverscroll, "playlist_sync_progress")
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                color = MaterialTheme.colorScheme.primary,
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Syncing songs from Spotify...",
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
                                color = ObsidianChrome.detailInk
                            )
                        }
                        Text(
                            text = "${playlist?.syncProgress ?: 0} / ${playlist?.syncTotal ?: 0}",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = ObsidianChrome.detailInk.copy(alpha = 0.12f)
                    )
                }
            }
        }

        // Playlist-scoped search field (animated expansion below the header)
        item(key = "playlist_search_box") {
            AnimatedVisibility(
                visible = showSearch,
                modifier = Modifier.elasticListOverscrollItem(listOverscroll, "playlist_search_box"),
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
                        placeholder = { Text("Search in this playlist", color = ObsidianChrome.detailInk.copy(alpha = 0.5f), fontSize = 14.sp) },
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
                                        tint = ObsidianChrome.detailInk.copy(alpha = 0.7f),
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
                            unfocusedBorderColor = ObsidianChrome.detailInk.copy(alpha = 0.15f),
                            focusedContainerColor = ObsidianChrome.neutral(Color(0xFF16181F), MaterialTheme.obsidian.bgSurface),
                            unfocusedContainerColor = ObsidianChrome.neutral(Color(0xFF121318), MaterialTheme.obsidian.bgSurfaceElevated),
                            focusedTextColor = ObsidianChrome.detailInk,
                            unfocusedTextColor = ObsidianChrome.detailInk,
                            cursorColor = MaterialTheme.colorScheme.primary
                        )
                    )
                    if (searchQuery.isNotBlank() && filteredTracks.isEmpty()) {
                        Text(
                            text = "No songs match \"$searchQuery\" in this playlist",
                            style = MaterialTheme.typography.bodyMedium,
                            color = ObsidianChrome.detailInk.copy(alpha = 0.5f),
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp)
                        )
                    }
                }
            }
        }

        // Track List (filtered by the playlist-scoped search when active)
        val showDownloadIndicators = shouldShowDownloadTrackIndicators(playlist?.isDownloadFolder == true)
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
                    surfaceColor = playlistBase
                ) {
                    PlaylistTrackItem(
                        track = track,
                        downloadEntity = download,
                        showDownloadStatus = showDownloadIndicators,
                        isSelectionMode = isSelectionModeActive,
                        isSelected = selectedTracks.contains(track.id),
                        onSelect = { selected ->
                            if (selected) {
                                selectedTracks = selectedTracks + track.id
                            } else {
                                selectedTracks = selectedTracks - track.id
                            }
                        },
                        onDelete = { trackToDelete = track },
                        onRetryDownload = if (showDownloadIndicators) {
                            { viewModel.retryDownload(track) }
                        } else null
                    ) {
                        viewModel.playTrack(searchResult, sortedTracks, selectedId = track.id)
                    }
                }
            }
        }

        // ── SPOTIFY PLAYLIST EXTENDER: RECOMMENDED SONGS (ONLINE ONLY - NEVER FOR LOCAL FOLDERS/FILES) ──
        val isLocalPlaylist = playlist?.isDownloadFolder == true || tracks.any {
            it.videoId.startsWith("content:") || it.videoId.startsWith("file:") || it.videoId.startsWith("/")
        }
        if (!isSelectionModeActive && searchQuery.isBlank() && !isLocalPlaylist) {
            item(key = "section_recommendations_header") {
                Column(
                    modifier = Modifier
                        .elasticListOverscrollItem(listOverscroll, "section_recommendations_header")
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 32.dp, bottom = 12.dp)
                ) {
                    Text(
                        text = "Recommended",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp
                        ),
                        color = ObsidianChrome.detailInk
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Based on the music in this playlist",
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 13.sp
                        ),
                        color = ObsidianChrome.detailInk.copy(alpha = 0.55f)
                    )
                }
            }

            if (recommendations.isNotEmpty()) {
                itemsIndexed(recommendations, key = { index, recTrack -> "rec_${recTrack.videoId}_$index" }) { index, recTrack ->
                    val isAdded = addedRecommendationIds.contains(recTrack.videoId) ||
                            tracks.any { it.videoId == recTrack.videoId }
                    RecommendedTrackRow(
                        modifier = Modifier
                            .elasticListOverscrollItem(listOverscroll, "rec_${recTrack.videoId}_$index")
                            .animateItem(),
                        track = recTrack,
                        isAdded = isAdded,
                        onAddClick = { viewModel.addRecommendedTrack(recTrack) },
                        onClick = { viewModel.playRecommendedTrack(recTrack) }
                    )
                }
            } else if (isRecommendationsLoading) {
                item(key = "recommendations_loading_indicator") {
                    Box(
                        modifier = Modifier
                            .elasticListOverscrollItem(listOverscroll, "recommendations_loading_indicator")
                            .fillMaxWidth()
                            .padding(vertical = 28.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = MaterialTheme.colorScheme.primary,
                                strokeWidth = 2.dp
                            )
                            Text(
                                text = "Finding recommendations...",
                                fontSize = 13.sp,
                                color = ObsidianChrome.detailInk.copy(alpha = 0.6f)
                            )
                        }
                    }
                }
            }

            // Refresh recommendations button
            item(key = "recommendations_refresh_action") {
                Box(
                    modifier = Modifier
                        .elasticListOverscrollItem(listOverscroll, "recommendations_refresh_action")
                        .fillMaxWidth()
                        .padding(top = 18.dp, bottom = 28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        modifier = Modifier
                            .clip(CircleShape)
                            .pressableScale(hapticsEnabled = false)
                            .tapHapticClickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                enabled = !isRecommendationsLoading,
                                onClick = { viewModel.refreshRecommendations() }
                            ),
                        shape = CircleShape,
                        color = ObsidianChrome.neutral(Color(0xFF18181A), ObsidianChrome.detailInk.copy(alpha = 0.08f)),
                        border = null
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (isRecommendationsLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    color = ObsidianChrome.detailInk,
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "Refresh recommendations",
                                    tint = ObsidianChrome.detailInk,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                            Text(
                                text = if (isRecommendationsLoading) "Refreshing..." else "Refresh",
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ObsidianChrome.detailInk
                            )
                        }
                    }
                }
            }
        }
    }

    // Right-edge fast-scroll bar for the track list (drag or tap to jump).
    com.varun.obsidian.core.components.FastScrollBar(
        listState = listState,
        itemCount = filteredTracks.size,
        headerCount = 2,
        modifier = Modifier
            .align(Alignment.CenterEnd)
            .fillMaxHeight()
            .padding(top = 16.dp, bottom = 100.dp)
    )

    // Sticky Top Bar
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .zIndex(30f)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .detailBackGlass(localHazeState)
                    .pressableScale(hapticsEnabled = false)
                    .tapHapticClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onNavigateBack
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = ObsidianChrome.detailInk, modifier = Modifier.size(22.dp))
            }
            
            Surface(
                shape = CircleShape,
                color = ObsidianChrome.neutral(
                    Color.Black.copy(alpha = topBarAlpha.coerceAtLeast(0.3f)),
                    playlistBase
                ),
                modifier = Modifier
                    .clip(CircleShape)
                    .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f), CircleShape)
                    .clickable {
                        onSelectionModeChange(!isSelectionModeActive)
                    }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (isSelectionModeActive) Icons.Rounded.Close else Icons.Rounded.Delete,
                        contentDescription = "Edit",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isSelectionModeActive) "Done" else "Delete Songs",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }

    // Bulk Action Selection Pill
    AnimatedVisibility(
        visible = isSelectionModeActive,
        enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
        modifier = Modifier.align(Alignment.BottomCenter)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, bottom = 12.dp)
                .navigationBarsPadding(),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp)
                    .shadow(18.dp, CircleShape, spotColor = Color.Black.copy(alpha = 0.5f))
                    .clip(CircleShape)
                    .background(ObsidianChrome.neutral(Color(0xFF141414), ObsidianChrome.lightRaised))
                    .border(1.dp, Color(0xFF242424), CircleShape)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = {
                        if (selectedTracks.size == tracks.size) {
                            selectedTracks = emptySet()
                        } else {
                            selectedTracks = tracks.map { it.id }.toSet()
                        }
                    }) {
                        Text(
                            text = if (selectedTracks.size == tracks.size) "Deselect All" else "Select All",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = ObsidianChrome.detailInk
                        )
                    }

                    Box(
                        modifier = Modifier
                            .height(40.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFEF5350))
                            .clickable {
                                if (selectedTracks.isNotEmpty()) {
                                    showBulkDeleteConfirm = true
                                }
                            }
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Delete, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                "Delete (${selectedTracks.size})",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = ObsidianChrome.detailInk
                            )
                        } // end Row
                    } // end Box (delete button)
                } // end Row (selection bar layout)
            } // end Box (selection bar background)
        } // end AnimatedVisibility
        

    } // End of Box
} // End of Screen function


    if (showReorderDialog) {
        PlaylistReorderDialog(
            tracks = tracks,
            subtitle = if (isSyncedPlaylist) {
                "Your order is kept when this syncs. New songs go at the end."
            } else {
                "Drag the handles to reorder"
            },
            onDismiss = { showReorderDialog = false },
            onSave = { orderedRowIds ->
                viewModel.saveCustomOrder(orderedRowIds)
                showReorderDialog = false
            }
        )
    }

    com.varun.obsidian.core.components.ObsidianDialog(
        visible = trackToDelete != null,
        title = "Delete Song",
        showButtons = false,
        useDialogWindow = false,
        hazeState = localHazeState,
        onDismissRequest = { trackToDelete = null }
    ) {
        Column {
            Text(
                text = "Are you sure you want to remove '${trackToDelete?.title}'?",
                color = ObsidianChrome.neutral(Color.Gray, MaterialTheme.obsidian.textSecondary),
                modifier = Modifier.padding(bottom = 24.dp)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = { trackToDelete = null }) {
                    Text("Cancel", color = ObsidianChrome.neutral(Color.Gray, MaterialTheme.obsidian.textSecondary))
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = {
                        trackToDelete?.let { viewModel.removeTracks(listOf(it), requestPendingMediaDeletes) }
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
        hazeState = localHazeState,
        onDismissRequest = { showBulkDeleteConfirm = false }
    ) {
        Column {
            Text(
                text = "Are you sure you want to remove the selected songs?",
                color = ObsidianChrome.neutral(Color.Gray, MaterialTheme.obsidian.textSecondary),
                modifier = Modifier.padding(bottom = 24.dp)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = { showBulkDeleteConfirm = false }) {
                    Text("Cancel", color = ObsidianChrome.neutral(Color.Gray, MaterialTheme.obsidian.textSecondary))
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = {
                        viewModel.removeTracks(tracks.filter { it.id in selectedTracks }, requestPendingMediaDeletes)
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

    val currentCustomCover = playlist?.customCoverUri
    val hasCustomCoverActive = (editCoverUri != null || (!currentCustomCover.isNullOrBlank() && !shouldResetCover))
    val previewModel: Any? = when {
        editCoverUri != null -> editCoverUri
        shouldResetCover -> null
        !currentCustomCover.isNullOrBlank() -> currentCustomCover
        else -> null
    }

    ObsidianDialog(
        visible = showEditDialog,
        useLightThemePalette = true,
        useDialogWindow = true,
        hazeState = null,
        scrollableContent = true,
        onDismissRequest = {
            showEditDialog = false
            editCoverUri = null
            shouldResetCover = false
        },
        title = "Edit Playlist",
        confirmText = "Save",
        onConfirm = {
            val p = playlist
            if (p != null && editName.isNotBlank()) {
                if (shouldResetCover) {
                    viewModel.updatePlaylist(editName, null, resetCover = true)
                } else if (editCoverUri != null) {
                    val savedPath = ArtworkUtils.savePlaylistCover(context, p.id, editCoverUri!!)
                    viewModel.updatePlaylist(editName, savedPath, resetCover = false)
                } else {
                    viewModel.updatePlaylist(editName, p.customCoverUri, resetCover = false)
                }
            }
            showEditDialog = false
            editCoverUri = null
            shouldResetCover = false
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Artwork Preview Card
            Box(
                modifier = Modifier
                    .size(110.dp)
                    .shadow(12.dp, RoundedCornerShape(16.dp))
                    .clip(RoundedCornerShape(16.dp))
                    .background(ObsidianChrome.neutral(Color(0xFF1E2028), ObsidianChrome.lightRaised))
                    .border(1.dp, ObsidianChrome.detailInk.copy(alpha = 0.12f), RoundedCornerShape(16.dp))
                    .clickable { galleryLauncher.launch("image/*") },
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
                    val urls = playlist?.coverArtUrl?.split(",")?.filter { it.isNotBlank() } ?: emptyList()
                    if (urls.isNotEmpty()) {
                        com.varun.obsidian.core.components.CompositePlaylistCover(
                            urls = urls,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.MusicNote,
                            contentDescription = null,
                            tint = ObsidianChrome.detailInk.copy(alpha = 0.4f),
                            modifier = Modifier.size(44.dp)
                        )
                    }
                }

                // Camera overlay badge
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

            // Dynamic Image Actions
            if (hasCustomCoverActive) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { galleryLauncher.launch("image/*") },
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.primary
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PhotoLibrary,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Change Image",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            shouldResetCover = true
                            editCoverUri = null
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = ObsidianChrome.neutral(Color(0xFFEF5350), Color(0xFF9A252B))
                        ),
                        border = BorderStroke(1.dp, Color(0xFFEF5350).copy(alpha = 0.4f)),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.RestartAlt,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Reset",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
            } else {
                OutlinedButton(
                    onClick = { galleryLauncher.launch("image/*") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(38.dp),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = ObsidianChrome.detailInk.copy(alpha = 0.85f)
                    ),
                    border = BorderStroke(1.dp, ObsidianChrome.detailInk.copy(alpha = 0.2f)),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AddPhotoAlternate,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Choose Cover from Gallery",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            OutlinedTextField(
                value = editName,
                onValueChange = { editName = it },
                label = { Text("Playlist Name", fontSize = 13.sp) },
                placeholder = { Text("Enter playlist name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = ObsidianChrome.detailInk.copy(alpha = 0.15f),
                    focusedTextColor = ObsidianChrome.detailInk,
                    unfocusedTextColor = ObsidianChrome.detailInk,
                    cursorColor = MaterialTheme.colorScheme.primary
                )
            )
        }
    }
    }

}
internal fun shouldShowDownloadTrackIndicators(isDownloadFolder: Boolean): Boolean = isDownloadFolder

@Composable
fun PlaylistTrackItem(
    track: PlaylistTrackEntity,
    downloadEntity: com.varun.obsidian.core.data.local.DownloadEntity? = null,
    showDownloadStatus: Boolean = true,
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    onSelect: (Boolean) -> Unit = {},
    onDelete: () -> Unit = {},
    onRetryDownload: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    var showMenu by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(ObsidianChrome.neutral(Color.Black, Color.Transparent))
            .clickable { 
                if (isSelectionMode) onSelect(!isSelected) else onClick()
            }
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .shadow(4.dp, RoundedCornerShape(8.dp))
                .clip(RoundedCornerShape(8.dp))
                .background(ObsidianChrome.neutral(Color(0xFF1E2028), ObsidianChrome.lightRaised)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = ObsidianChrome.detailInk.copy(alpha = 0.4f),
                modifier = Modifier.size(24.dp)
            )
            var localArtFailed by remember(downloadEntity?.localArtworkPath) { mutableStateOf(false) }
            val localArt = downloadEntity?.localArtworkPath?.takeIf { it.isNotBlank() && !localArtFailed }
            val effectiveThumb = localArt ?: track.thumbnailUrl.takeIf { it.isNotBlank() }
            if (!effectiveThumb.isNullOrBlank()) {
                val context = LocalContext.current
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
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                color = ObsidianChrome.detailInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = track.artist,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = Color(0xFFA0A0A0),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.width(16.dp))

        AnimatedContent(
            targetState = isSelectionMode,
            label = "selectionModeAnimation"
        ) { selectionMode ->
            if (selectionMode) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { onSelect(it) },
                    colors = CheckboxDefaults.colors(
                        checkedColor = MaterialTheme.colorScheme.primary,
                        uncheckedColor = Color.Gray
                    )
                )
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (showDownloadStatus) {
                        if (downloadEntity?.status == "DOWNLOADING") {
                            androidx.compose.material3.CircularProgressIndicator(
                                progress = { downloadEntity.progress.coerceIn(0.02f, 1f) },
                                modifier = Modifier.size(24.dp).padding(end = 8.dp),
                                color = MaterialTheme.colorScheme.primary,
                                strokeWidth = 2.dp
                            )
                        } else if (downloadEntity?.status == "PENDING") {
                            androidx.compose.material3.CircularProgressIndicator(
                                modifier = Modifier.size(24.dp).padding(end = 8.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                                strokeWidth = 2.dp
                            )
                        } else if (downloadEntity?.status == "COMPLETED") {
                            Icon(
                                imageVector = Icons.Rounded.DownloadDone,
                                contentDescription = "Downloaded",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(24.dp).padding(end = 8.dp)
                            )
                        } else if ((downloadEntity == null || downloadEntity.status == "FAILED") && onRetryDownload != null) {
                            IconButton(
                                onClick = onRetryDownload,
                                modifier = Modifier.size(28.dp).padding(end = 4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "Retry download",
                                    tint = Color(0xFFEF5350),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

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
                                text = { Text("Delete", color = ObsidianChrome.neutral(Color(0xFFEF5350), Color(0xFF9A252B))) },
                                onClick = {
                                    closeMenu()
                                    onDelete()
                                },
                                leadingIcon = {
                                    Icon(Icons.Rounded.Delete, contentDescription = null, tint = ObsidianChrome.neutral(Color(0xFFEF5350), Color(0xFF9A252B)))
                                }
                            )
                        }
                    )
                } // Row
            }
        }

    }
}

@Composable
private fun RecommendedTrackRow(
    track: SearchResult,
    isAdded: Boolean = false,
    modifier: Modifier = Modifier,
    onAddClick: () -> Unit,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(ObsidianChrome.neutral(Color.Black, Color.Transparent))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Thumbnail
        Box(
            modifier = Modifier
                .size(52.dp)
                .shadow(3.dp, RoundedCornerShape(8.dp))
                .clip(RoundedCornerShape(8.dp))
                .background(ObsidianChrome.neutral(Color(0xFF1E2028), ObsidianChrome.lightRaised)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = ObsidianChrome.detailInk.copy(alpha = 0.4f),
                modifier = Modifier.size(24.dp)
            )
            if (!track.thumbnailUrl.isNullOrBlank()) {
                val context = LocalContext.current
                AsyncImage(
                    model = remember(track.thumbnailUrl) {
                        ArtworkUtils.buildFastThumbnailModel(context, track.thumbnailUrl, 160)
                    },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        Spacer(modifier = Modifier.width(14.dp))

        // Title & Artist
        Column(
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = track.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontWeight = FontWeight.Medium,
                    fontSize = 15.sp
                ),
                color = ObsidianChrome.detailInk
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = track.uploader,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 12.5.sp
                ),
                color = ObsidianChrome.detailInk.copy(alpha = 0.55f)
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        // Plain '+' or Checkmark Button (without circle outline)
        Box(
            modifier = Modifier
                .size(40.dp)
                .pressableScale(hapticsEnabled = false)
                .tapHapticClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = !isAdded,
                    onClick = onAddClick
                ),
            contentAlignment = Alignment.Center
        ) {
            if (isAdded) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "Added to playlist",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "Add to playlist",
                    tint = ObsidianChrome.detailInk,
                    modifier = Modifier.size(26.dp)
                )
            }
        }
    }
}



