package com.varun.obsidian.features.category

import com.varun.obsidian.core.ui.backdropSource
import com.varun.obsidian.core.components.detailBackGlass
import com.varun.obsidian.core.components.detailBackGlassSource
import android.os.Build
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import coil.imageLoader
import com.varun.obsidian.core.components.SwipeToQueueContainer
import com.varun.obsidian.core.components.TrackActionRow
import com.varun.obsidian.core.components.TrackActionViewModel
import com.varun.obsidian.core.components.elasticListOverscrollItem
import com.varun.obsidian.core.components.pressableScale
import com.varun.obsidian.core.components.tapHapticClickable
import com.varun.obsidian.core.components.rememberElasticListOverscroll
import com.varun.obsidian.core.music.HomeSection
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.ui.LocalHazeState
import com.varun.obsidian.core.ui.optimizedHazeEffect
import com.varun.obsidian.core.utils.ArtworkUtils
import com.varun.obsidian.core.utils.RobustImmersiveMode
import com.varun.obsidian.core.utils.landscapeSafeHorizontalPadding
import com.varun.obsidian.features.album.AlbumArtworkPalette
import com.varun.obsidian.features.album.ReleaseHeader
import com.varun.obsidian.features.album.PageBackground
import com.varun.obsidian.features.album.DetailSearchField
import com.varun.obsidian.features.album.SLEEVE_RATIO
import androidx.compose.foundation.lazy.rememberLazyListState
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import kotlinx.coroutines.launch



@Composable
fun CategoryScreen(
    categoryName: String,
    browseId: String? = null,
    params: String? = null,
    onBackClick: () -> Unit,
    onTrackPlay: (Boolean) -> Unit,
    onArtistNavigate: (String) -> Unit = {},
    onAlbumNavigate: (String) -> Unit = {},
    onPlaylistNavigate: (String) -> Unit = {},
    viewModel: CategoryViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val playbackState by viewModel.playbackState.collectAsStateWithLifecycle()
    val currentTrackId = playbackState.currentMediaItem?.mediaId
    val isPlaybackPlaying = playbackState.isPlaying
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var loadingTrackId by remember { mutableStateOf<String?>(null) }
    val categoryHazeState = remember { HazeState() }

    RobustImmersiveMode(enabled = true)

    LaunchedEffect(categoryName, browseId, params) {
        viewModel.loadCategory(categoryName, browseId, params)
    }
    
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = Color(0xFF000000)
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(if (uiState is CategoryUiState.Loading || uiState is CategoryUiState.Error) paddingValues else PaddingValues(0.dp))
        ) {
            when (val state = uiState) {
                is CategoryUiState.Loading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }
                }
                is CategoryUiState.Error -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                                                        .padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        IconButton(
                            onClick = onBackClick,
                            modifier = Modifier
                                .align(Alignment.Start)
                                .detailBackGlass()
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White)
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        Text(text = state.message, color = Color.Gray, style = MaterialTheme.typography.bodyLarge)
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
                is CategoryUiState.ArtistSuccess -> {
                    com.varun.obsidian.features.artist.SharedArtistProfileContent(
                        artistName = state.artistName,
                        artistImageUrl = state.artistImageUrl,
                        results = state.results,
                        latestRelease = state.latestRelease,
                        albums = state.albums,
                        loadingTrackId = loadingTrackId,
                        isFavorite = state.isFavorite,
                        onFavoriteClick = { viewModel.toggleFavoriteArtist() },
                        onBackClick = onBackClick,
                        onAlbumClick = onAlbumNavigate,
                        onTrackClick = { result ->
                            loadingTrackId = result.videoId
                            onTrackPlay(true)
                            viewModel.playTrack(
                                result = result,
                                shuffle = false,
                                onMiniPlayerShow = {
                                    loadingTrackId = null
                                    onTrackPlay(false)
                                },
                                onError = { msg ->
                                    loadingTrackId = null
                                    onTrackPlay(false)
                                    scope.launch { snackbarHostState.showSnackbar(msg) }
                                }
                            )
                        },
                        onShuffleClick = {
                            val startTrack = state.results.randomOrNull() ?: state.results.firstOrNull()
                            startTrack?.let { firstTrack ->
                                onTrackPlay(true)
                                viewModel.playTrack(
                                    result = firstTrack,
                                    shuffle = true,
                                    onMiniPlayerShow = {
                                        onTrackPlay(false)
                                    },
                                    onError = { msg ->
                                        onTrackPlay(false)
                                        scope.launch { snackbarHostState.showSnackbar(msg) }
                                    }
                                )
                            }
                        }
                    )
                }

                is CategoryUiState.ShelvesSuccess -> {
                    CategoryShelvesContent(
                        title = state.title,
                        sections = state.sections,
                        loadingTrackId = loadingTrackId,
                        hazeState = categoryHazeState,
                        onBackClick = onBackClick,
                        onTrackClick = { result ->
                            if (result.type == "artist" || result.videoId.startsWith("UC") || result.videoId.startsWith("FEmusic_artist")) {
                                onArtistNavigate(result.videoId)
                            } else if (result.type == "playlist" || result.type == "chart" || result.videoId.startsWith("VL") || result.videoId.startsWith("PL")) {
                                onPlaylistNavigate(result.videoId)
                            } else if (result.type == "album" || result.videoId.startsWith("MPRE") || result.videoId.startsWith("OLAK")) {
                                onAlbumNavigate(result.videoId)
                            } else {
                                loadingTrackId = result.videoId
                                onTrackPlay(true)
                                viewModel.playTrack(
                                    result = result,
                                    shuffle = false,
                                    onMiniPlayerShow = {
                                        loadingTrackId = null
                                        onTrackPlay(false)
                                    },
                                    onError = { msg ->
                                        loadingTrackId = null
                                        onTrackPlay(false)
                                        scope.launch { snackbarHostState.showSnackbar(msg) }
                                    }
                                )
                            }
                        }
                    )
                }

                is CategoryUiState.CategorySuccess -> {
                    StandardCategoryContent(
                        title = state.title,
                        results = state.results,
                        loadingTrackId = loadingTrackId,
                        currentTrackId = currentTrackId,
                        isPlaying = isPlaybackPlaying,
                        hazeState = categoryHazeState,
                        onBackClick = onBackClick,
                        onTrackClick = { result ->
                            if (result.type == "artist" || result.videoId.startsWith("UC") || result.videoId.startsWith("FEmusic_artist")) {
                                onArtistNavigate(result.videoId)
                            } else if (result.type == "playlist" || result.type == "chart" || result.videoId.startsWith("VL") || result.videoId.startsWith("PL")) {
                                onPlaylistNavigate(result.videoId)
                            } else if (result.type == "album" || result.videoId.startsWith("MPRE")) {
                                onAlbumNavigate(result.videoId)
                            } else {
                                loadingTrackId = result.videoId
                                onTrackPlay(true)
                                viewModel.playTrack(
                                    result = result,
                                    shuffle = false,
                                    onMiniPlayerShow = {
                                        loadingTrackId = null
                                        onTrackPlay(false)
                                    },
                                    onError = { msg ->
                                        loadingTrackId = null
                                        onTrackPlay(false)
                                        scope.launch { snackbarHostState.showSnackbar(msg) }
                                    }
                                )
                            }
                        },
                        onPlayAllClick = { tracks ->
                            val startTrack = tracks.firstOrNull() ?: state.results.firstOrNull()
                            startTrack?.let { firstTrack ->
                                loadingTrackId = firstTrack.videoId
                                onTrackPlay(true)
                                viewModel.playTrack(
                                    result = firstTrack,
                                    shuffle = false,
                                    onMiniPlayerShow = {
                                        loadingTrackId = null
                                        onTrackPlay(false)
                                    },
                                    onError = { msg ->
                                        loadingTrackId = null
                                        onTrackPlay(false)
                                        scope.launch { snackbarHostState.showSnackbar(msg) }
                                    }
                                )
                            }
                        },
                        onShuffleClick = { tracks ->
                            val startTrack = tracks.randomOrNull() ?: tracks.firstOrNull() ?: state.results.randomOrNull()
                            startTrack?.let { firstTrack ->
                                loadingTrackId = firstTrack.videoId
                                onTrackPlay(true)
                                viewModel.playTrack(
                                    result = firstTrack,
                                    shuffle = true,
                                    onMiniPlayerShow = {
                                        loadingTrackId = null
                                        onTrackPlay(false)
                                    },
                                    onError = { msg ->
                                        loadingTrackId = null
                                        onTrackPlay(false)
                                        scope.launch { snackbarHostState.showSnackbar(msg) }
                                    }
                                )
                            }
                        },
                        onArtistClick = onArtistNavigate
                    )
                }
            }
        }
    }
}

@Composable
private fun StandardCategoryContent(
    title: String,
    results: List<SearchResult>,
    loadingTrackId: String?,
    currentTrackId: String?,
    isPlaying: Boolean,
    hazeState: HazeState,
    onBackClick: () -> Unit,
    onTrackClick: (SearchResult) -> Unit,
    onPlayAllClick: (List<SearchResult>) -> Unit = {},
    onShuffleClick: (List<SearchResult>) -> Unit = {},
    onArtistClick: ((String) -> Unit)? = null
) {
    var dominantColor by remember { mutableStateOf(Color(0xFF121212)) }
    val palette = remember(dominantColor) {
        AlbumArtworkPalette(
            wash = dominantColor,
            onBackground = Color.White,
            onBackgroundVariant = Color.White.copy(alpha = 0.70f),
            accent = Color.White,
            divider = Color.White.copy(alpha = 0.10f),
            elevated = Color.White.copy(alpha = 0.08f)
        )
    }
    val firstImageUrl = results.firstOrNull { it.thumbnailUrl.isNotEmpty() }?.thumbnailUrl

    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    val filteredTracks = remember(results, query) {
        if (query.isBlank()) results
        else results.filter {
            it.title.contains(query, ignoreCase = true) || it.uploader.contains(query, ignoreCase = true)
        }
    }

    val metaLine = remember(results.size) {
        if (results.size == 1) "Chart • 1 track" else "Chart • ${results.size} tracks"
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.wash)
    ) {
        val artHeight = (maxWidth / SLEEVE_RATIO).coerceAtMost(maxHeight * 0.6f)

        // Dedicated hazeSource container for background + scrolling list (excluding back button)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .detailBackGlassSource(hazeState)
        ) {
            // Top backdrop artwork dissolving into page wash background
            PageBackground(
                thumbnailUrl = firstImageUrl.orEmpty(),
                palette = palette,
                artHeight = artHeight,
                listState = listState,
                onColorExtracted = { col -> dominantColor = col },
                modifier = Modifier.matchParentSize()
            )

            val listOverscroll = rememberElasticListOverscroll(listState, headerCount = 1)
            CompositionLocalProvider(LocalOverscrollFactory provides listOverscroll.factory) {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(bottom = 140.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .landscapeSafeHorizontalPadding()
                ) {
                // Header item with centered title, meta, 50.dp Shuffle circle, 50.dp Play pill, 50.dp Search circle
                item(key = "header") {
                    ReleaseHeader(
                        title = title,
                        credit = "",
                        meta = metaLine,
                        palette = palette,
                        artHeight = artHeight,
                        songs = results,
                        onPlay = { onPlayAllClick(filteredTracks) },
                        onShuffle = { onShuffleClick(filteredTracks) },
                        searching = searching,
                        onSearch = {
                            searching = !searching
                            if (!searching) query = ""
                        },
                        onArtistClick = onArtistClick
                    )
                }

                // Search Field (when active)
                if (searching) {
                    item(key = "search") {
                        Box(modifier = Modifier.elasticListOverscrollItem(listOverscroll, "search")) {
                            DetailSearchField(
                                query = query,
                                onQueryChange = { query = it },
                                palette = palette,
                                placeholder = "Search in $title..."
                            )
                        }
                    }
                }

                itemsIndexed(filteredTracks, key = { index, item -> "${item.videoId}_$index" }) { index, result ->
                    Column(modifier = Modifier.elasticListOverscrollItem(listOverscroll, "${result.videoId}_$index")) {
                        CategoryTrackItem(
                            index = index + 1,
                            result = result,
                            isLoading = loadingTrackId == result.videoId,
                            surfaceColor = palette.wash,
                            isCurrent = result.videoId == currentTrackId,
                            isPlaying = isPlaying,
                            onClick = { onTrackClick(result) }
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
            }
            }
        }

        // Floating Frosted Glass Back Arrow (outside hazeSource, samples hazeState safely)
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
                    .detailBackGlass(hazeState)
                    .pressableScale(hapticsEnabled = false)
                    .tapHapticClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onBackClick
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

@Composable
fun CategoryTrackItem(
    index: Int,
    result: SearchResult,
    isLoading: Boolean,
    onClick: () -> Unit,
    surfaceColor: Color = Color(0xFF000000),
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
    trackActionViewModel: TrackActionViewModel = hiltViewModel()
) {
    SwipeToQueueContainer(
        onSwipeToQueue = { trackActionViewModel.addToQueue(result) },
        surfaceColor = surfaceColor
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Transparent)
                .clickable(onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.width(28.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (isCurrent) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.GraphicEq else Icons.Rounded.PlayArrow,
                        contentDescription = "Now Playing",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                } else {
                    Text(
                        text = "$index",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = Color.White.copy(alpha = 0.65f),
                    )
                }
            }

            Box(modifier = Modifier.size(52.dp)) {
                val context = LocalContext.current
                AsyncImage(
                    model = remember(result.thumbnailUrl) {
                        ArtworkUtils.buildFastThumbnailModel(context, result.thumbnailUrl, 160)
                    },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(8.dp))
                )
                if (isLoading) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            color = Color.White,
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.dp
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = result.title,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                        color = if (isCurrent) MaterialTheme.colorScheme.primary else Color.White
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = result.uploader,
                    style = MaterialTheme.typography.bodyMedium.copy(color = Color.White.copy(alpha = 0.70f)),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            TrackActionRow(
                track = result,
                iconSize = 18.dp,
                trackActionViewModel = trackActionViewModel
            )
        }
    }
}

@Composable
private fun CategoryShelvesContent(
    title: String,
    sections: List<HomeSection>,
    loadingTrackId: String?,
    hazeState: HazeState,
    onBackClick: () -> Unit,
    onTrackClick: (SearchResult) -> Unit
) {
    Box(
        modifier = Modifier.fillMaxSize()
    ) {
        val shelvesListState = rememberLazyListState()
        val shelvesOverscroll = rememberElasticListOverscroll(shelvesListState, headerCount = 1)
        CompositionLocalProvider(LocalOverscrollFactory provides shelvesOverscroll.factory) {
            LazyColumn(
                state = shelvesListState,
                modifier = Modifier
                    .fillMaxSize()
                    .landscapeSafeHorizontalPadding()
                    .detailBackGlassSource(hazeState),
                contentPadding = PaddingValues(top = 64.dp, bottom = 160.dp)
            ) {
                item(key = "category_shelves_title") {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 12.dp)
                    )
                }

                sections.forEach { shelf ->
                    if (shelf.items.isNotEmpty()) {
                        item(key = "shelf_${shelf.title}") {
                            Column(
                                modifier = Modifier
                                    .elasticListOverscrollItem(shelvesOverscroll, "shelf_${shelf.title}")
                                    .padding(top = 16.dp)
                            ) {
                                Text(
                                    text = shelf.title,
                                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = 20.sp),
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                                )
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 20.dp),
                                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                                ) {
                                    itemsIndexed(shelf.items, key = { index, item -> "${shelf.title}_${item.videoId}_$index" }) { index, item ->
                                        CategoryShelfCard(
                                            item = item,
                                            isLoading = item.videoId == loadingTrackId,
                                            onClick = { onTrackClick(item) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Floating Frosted Glass Back Arrow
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
                    .detailBackGlass(hazeState)
                    .pressableScale(hapticsEnabled = false)
                    .tapHapticClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onBackClick
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

@Composable
private fun CategoryShelfCard(
    item: SearchResult,
    isLoading: Boolean,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(150.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .size(150.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.White.copy(alpha = 0.05f))
        ) {
            AsyncImage(
                model = item.thumbnailUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            if (isLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.5f)),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp),
                        strokeWidth = 2.dp
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = item.title,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (item.uploader.isNotBlank()) {
            Text(
                text = item.uploader,
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
