package com.varun.obsidian.features.playlist

import com.varun.obsidian.features.album.ReleaseLoadingSkeleton
import com.varun.obsidian.features.album.ReleaseGeometry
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.ui.FrostedGlassBox
import com.varun.obsidian.core.ui.LocalHazeState
import androidx.compose.runtime.CompositionLocalProvider
import com.varun.obsidian.features.category.FolderUiState
import com.varun.obsidian.features.category.FolderViewModel
import com.varun.obsidian.features.category.CategoryTrackItem
import kotlinx.coroutines.launch
import androidx.compose.foundation.interaction.MutableInteractionSource
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.HazeInputScale
import com.varun.obsidian.core.ui.optimizedHazeEffect
import com.varun.obsidian.core.components.elasticListOverscrollItem
import com.varun.obsidian.core.components.pressableScale
import com.varun.obsidian.core.components.tapHapticClickable
import androidx.compose.ui.zIndex
import com.varun.obsidian.core.components.rememberElasticListOverscroll
import com.varun.obsidian.features.album.albumArtworkPalette
import com.varun.obsidian.features.album.ReleaseHeader
import com.varun.obsidian.features.album.PageBackground
import com.varun.obsidian.features.album.DetailSearchField
import com.varun.obsidian.features.album.SLEEVE_RATIO
import com.varun.obsidian.core.utils.landscapeSafeHorizontalPadding

@Composable
fun RemotePlaylistScreen(
    browseId: String,
    onNavigateBack: () -> Unit
) {
    val viewModel: FolderViewModel = hiltViewModel()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var loadingTrackId by remember { mutableStateOf<String?>(null) }

    com.varun.obsidian.core.utils.RobustImmersiveMode(enabled = true)


    LaunchedEffect(browseId) {
        viewModel.loadFolder(browseId, "playlist")
    }

    var themeColor by remember { mutableStateOf(Color(0xFF000000)) }
    val playlistHazeState = remember { HazeState() }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = if (ObsidianChrome.lightMode) ObsidianChrome.detailWash(themeColor) else themeColor
    ) { _ ->
        CompositionLocalProvider(LocalHazeState provides playlistHazeState) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
            ) {
            when (val state = uiState) {
                is FolderUiState.Loading -> {
                    ReleaseLoadingSkeleton(playlistHazeState, albumArtworkPalette(Color(0xFF121212)), withCredit = false, withSaveAction = true, onBack = onNavigateBack)
                }
                is FolderUiState.Error -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(text = state.message, color = ObsidianChrome.detailInk)
                            androidx.compose.material3.TextButton(onClick = { viewModel.loadFolder(browseId, "playlist") }) {
                                Text("Retry")
                            }
                            androidx.compose.material3.TextButton(onClick = onNavigateBack) { Text("Back") }
                        }
                    }
                }
                is FolderUiState.Success -> {
                    var dominantColor by remember { mutableStateOf(Color(0xFF121212)) }
                    val palette = albumArtworkPalette(dominantColor)
                    ReportLightDetailTint(palette.wash)

                    var searching by remember { mutableStateOf(false) }
                    var query by remember { mutableStateOf("") }
                    val listState = rememberLazyListState()

                    val filteredTracks = remember(state.tracks, query) {
                        if (query.isBlank()) state.tracks
                        else state.tracks.filter {
                            it.title.contains(query, ignoreCase = true) || it.uploader.contains(query, ignoreCase = true)
                        }
                    }

                    val metaLine = remember(state.tracks.size, state.isLoadingMore) {
                        val base = if (state.tracks.size == 1) "Playlist • 1 track" else "Playlist • ${state.tracks.size} tracks"
                        if (state.isLoadingMore) "$base • Loading more..." else base
                    }

                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(palette.wash)
                    ) {
                        val artHeight = ReleaseGeometry.heroHeight(maxWidth, maxHeight)

                        // Dedicated hazeSource container for background + scrolling list (excluding back button)
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .detailBackGlassSource(playlistHazeState)
                        ) {
                            PageBackground(
                                thumbnailUrl = state.thumbnailUrl,
                                palette = palette,
                                artHeight = artHeight,
                                listState = listState,
                                onColorExtracted = { col -> dominantColor = col },
                                modifier = Modifier.matchParentSize()
                            )

                            val listOverscroll = rememberElasticListOverscroll(listState = listState, headerCount = 1)
                            CompositionLocalProvider(LocalOverscrollFactory provides listOverscroll.factory) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .landscapeSafeHorizontalPadding(),
                                contentPadding = PaddingValues(bottom = LocalBottomChromeClearance.current)
                            ) {
                                item(key = "header") {
                                    ReleaseHeader(
                                        title = state.title,
                                        credit = state.subtitle,
                                        meta = metaLine,
                                        palette = palette,
                                        artHeight = artHeight,
                                        songs = state.tracks,
                                        releaseResult = SearchResult(
                                            videoId = browseId,
                                            title = state.title,
                                            uploader = state.subtitle,
                                            thumbnailUrl = state.thumbnailUrl,
                                            type = "playlist"
                                        ),
                                        onPlay = {
                                            state.tracks.firstOrNull()?.let { first ->
                                                loadingTrackId = first.videoId
                                                viewModel.playTrack(
                                                    track = first,
                                                    list = state.tracks,
                                                    shuffle = false,
                                                    onTrackStart = { loadingTrackId = null },
                                                    onError = { msg ->
                                                        loadingTrackId = null
                                                        scope.launch { snackbarHostState.showSnackbar(msg) }
                                                    }
                                                )
                                            }
                                        },
                                        onShuffle = {
                                            val startTrack = state.tracks.firstOrNull()
                                            startTrack?.let { first ->
                                                loadingTrackId = first.videoId
                                                viewModel.playTrack(
                                                    track = first,
                                                    list = state.tracks,
                                                    shuffle = true,
                                                    onTrackStart = { loadingTrackId = null },
                                                    onError = { msg ->
                                                        loadingTrackId = null
                                                        scope.launch { snackbarHostState.showSnackbar(msg) }
                                                    }
                                                )
                                            }
                                        },
                                        searching = searching,
                                        onSearch = {
                                            searching = !searching
                                            if (!searching) query = ""
                                        }
                                    )
                                }

                                if (searching) {
                                    item(key = "search") {
                                        Box(Modifier.elasticListOverscrollItem(listOverscroll, "search")) {
                                            DetailSearchField(
                                                query = query,
                                                onQueryChange = { query = it },
                                                palette = palette,
                                                placeholder = "Search in playlist..."
                                            )
                                        }
                                    }
                                }

                                itemsIndexed(filteredTracks, key = { index, track -> "${track.videoId}_$index" }) { index, track ->
                                    val itemKey = "${track.videoId}_$index"
                                    Column(Modifier.elasticListOverscrollItem(listOverscroll, itemKey)) {
                                        CategoryTrackItem(
                                            index = index + 1,
                                            result = track,
                                            isLoading = loadingTrackId == track.videoId,
                                            surfaceColor = palette.wash,
                                            onClick = {
                                                loadingTrackId = track.videoId
                                                viewModel.playTrack(
                                                    track = track,
                                                    selectedRow = true,
                                                    list = state.tracks,
                                                    onTrackStart = { loadingTrackId = null },
                                                    onError = { msg ->
                                                        loadingTrackId = null
                                                        scope.launch { snackbarHostState.showSnackbar(msg) }
                                                    }
                                                )
                                            }
                                        )
                                        if (index < filteredTracks.lastIndex) {
                                            HorizontalDivider(
                                                modifier = Modifier.padding(start = 116.dp, end = 20.dp),
                                                thickness = 0.5.dp,
                                                color = palette.divider
                                            )
                                        }
                                    }
                                }

                                if (state.continuationIncomplete) {
                                    item(key = "playlist_partial_retry") {
                                        Row(
                                            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                "The rest of this playlist couldn’t load.",
                                                Modifier.weight(1f),
                                                color = ObsidianChrome.detailInk,
                                            )
                                            androidx.compose.material3.TextButton(onClick = { viewModel.loadFolder(browseId, "playlist") }) {
                                                Text("Retry")
                                            }
                                        }
                                    }
                                }
                                if (state.isLoadingMore) {
                                    item(key = "loading_more_indicator") {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .elasticListOverscrollItem(listOverscroll, "loading_more_indicator")
                                                .padding(vertical = 18.dp),
                                            horizontalArrangement = Arrangement.Center,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(16.dp),
                                                color = MaterialTheme.colorScheme.primary,
                                                strokeWidth = 2.dp
                                            )
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Text(
                                                text = "Loading more tracks...",
                                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                                                color = ObsidianChrome.detailInk.copy(alpha = 0.7f)
                                            )
                                        }
                                    }
                                }
                            }
                            }
                        }

                        // Floating Frosted Glass Back Arrow (outside hazeSource, samples playlistHazeState safely)
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .landscapeSafeHorizontalPadding()
                                .padding(start = 16.dp, top = 12.dp)
                                .zIndex(30f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .detailBackGlass(playlistHazeState)
                                    .pressableScale(hapticsEnabled = false)
                                    .tapHapticClickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = onNavigateBack
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                    contentDescription = "Back",
                                    tint = ObsidianChrome.detailInk,
                                    modifier = Modifier.size(22.dp)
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

