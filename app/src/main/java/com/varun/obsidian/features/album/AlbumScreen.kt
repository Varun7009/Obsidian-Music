package com.varun.obsidian.features.album

import com.varun.obsidian.theme.LocalBottomChromeClearance
import com.varun.obsidian.theme.ObsidianLayout
import com.varun.obsidian.theme.ObsidianChrome
import com.varun.obsidian.theme.ReportLightDetailTint
import com.varun.obsidian.core.ui.backdropSource
import com.varun.obsidian.core.components.detailBackGlass
import com.varun.obsidian.core.components.detailBackGlassSource
import android.os.Build
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.ui.focus.onFocusChanged
import com.varun.obsidian.core.components.lightChromeOutline
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.varun.obsidian.core.components.SwipeToQueueContainer
import com.varun.obsidian.core.components.TrackActionRow
import com.varun.obsidian.core.components.TrackActionViewModel
import com.varun.obsidian.core.components.LikeButton
import com.varun.obsidian.core.components.elasticListOverscrollItem
import com.varun.obsidian.core.components.pressableScale
import com.varun.obsidian.core.components.tapHapticClickable
import com.varun.obsidian.core.components.rememberElasticListOverscroll
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.ui.LocalHazeState
import com.varun.obsidian.core.ui.optimizedHazeEffect
import com.varun.obsidian.core.utils.ArtworkUtils
import com.varun.obsidian.core.utils.landscapeSafeHorizontalPadding
import com.varun.obsidian.features.category.FolderUiState
import com.varun.obsidian.features.category.FolderViewModel
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// Obsidian design constants
internal const val SLEEVE_RATIO = 0.92f
internal val HEADER_DROP = 44.dp
internal val HEADER_GUTTER = 24.dp
internal val ABOUT_GUTTER = 22.dp
internal val NUMBERED_ROW_DIVIDER_INSET = 56.dp

data class AlbumArtworkPalette(
    val wash: Color,
    val onBackground: Color = Color.White,
    val onBackgroundVariant: Color = Color.White.copy(alpha = 0.70f),
    val accent: Color = Color.White,
    val divider: Color = Color.White.copy(alpha = 0.12f),
    val elevated: Color = Color.White.copy(alpha = 0.08f),
)

internal fun albumArtworkPalette(dominant: Color): AlbumArtworkPalette =
    if (ObsidianChrome.lightMode) AlbumArtworkPalette(
        wash = ObsidianChrome.detailWash(dominant),
        onBackground = ObsidianChrome.lightInk,
        onBackgroundVariant = ObsidianChrome.lightMuted,
        accent = androidx.compose.ui.graphics.lerp(ObsidianChrome.lightInk, dominant, 0.23f),
        divider = Color.Black.copy(alpha = 0.11f),
        elevated = Color.Black.copy(alpha = 0.06f)
    ) else AlbumArtworkPalette(
        wash = dominant,
        onBackground = Color.White,
        onBackgroundVariant = Color.White.copy(alpha = 0.70f),
        accent = Color.White,
        divider = Color.White.copy(alpha = 0.10f),
        elevated = Color.White.copy(alpha = 0.08f)
    )

@Composable
fun AlbumScreen(
    browseId: String,
    onNavigateBack: () -> Unit,
    onArtistClick: ((String) -> Unit)? = null
) {
    val viewModel: FolderViewModel = hiltViewModel()
    val trackActionViewModel: TrackActionViewModel = hiltViewModel()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val playbackState by viewModel.playbackState.collectAsStateWithLifecycle()
    val currentTrackId = playbackState.currentMediaItem?.mediaId
    val isPlaybackPlaying = playbackState.isPlaying
    var loadingTrackId by remember { mutableStateOf<String?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    com.varun.obsidian.core.utils.RobustImmersiveMode(enabled = true)

    LaunchedEffect(browseId) {
        if (browseId.startsWith("MPRE") || browseId.startsWith("OLAK5uy_") || browseId.startsWith("VL") || browseId.startsWith("PL")) {
            viewModel.loadFolder(browseId, "album")
        } else {
            viewModel.loadAlbumByName(browseId, null)
        }
    }

    var dominantColor by remember { mutableStateOf(Color(0xFF121212)) }
    val albumHazeState = remember { HazeState() }

    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }

    val palette = albumArtworkPalette(dominantColor)
    ReportLightDetailTint(palette.wash)

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = palette.wash
    ) { _ ->
        CompositionLocalProvider(LocalHazeState provides albumHazeState) {
            Box(modifier = Modifier.fillMaxSize()) {
                when (val state = uiState) {
                    is FolderUiState.Loading -> {
                        ReleaseLoadingSkeleton(albumHazeState, palette, withCredit = true, withSaveAction = true)
                    }
                    is FolderUiState.Error -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(text = state.message, color = Color.Gray)
                                Spacer(Modifier.height(16.dp))
                                TextButton(onClick = {
                                    if (browseId.startsWith("MPRE") || browseId.startsWith("OLAK5uy_") || browseId.startsWith("VL") || browseId.startsWith("PL")) {
                                        viewModel.loadFolder(browseId, "album")
                                    } else {
                                        viewModel.loadAlbumByName(browseId, null)
                                    }
                                }) {
                                    Text(text = "Retry", color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                    is FolderUiState.Success -> {
                        val allTracks = state.tracks
                        val effectiveThumbnail = remember(state.thumbnailUrl, allTracks, playbackState.currentMediaItem) {
                            state.thumbnailUrl.takeIf { it.isNotBlank() }
                                ?: allTracks.firstOrNull { it.thumbnailUrl.isNotBlank() }?.thumbnailUrl
                                ?: playbackState.currentMediaItem?.mediaMetadata?.artworkUri?.toString()
                                ?: ""
                        }
                        val filteredTracks = remember(allTracks, query) {
                            if (query.isBlank()) allTracks else allTracks.filter {
                                it.title.contains(query, ignoreCase = true) ||
                                it.uploader.contains(query, ignoreCase = true)
                            }
                        }

                        // Determine primary artist credit and release metadata
                        val creditLine = remember(state.subtitle, allTracks) {
                            state.subtitle.takeIf { it.isNotBlank() && it != "Unknown" }
                                ?: allTracks.firstOrNull()?.uploader.orEmpty()
                        }
                        val trackCountLabel = androidx.compose.ui.res.pluralStringResource(
                            com.varun.obsidian.R.plurals.refactor_tracks_count,
                            allTracks.size,
                            allTracks.size
                        )
                        val metaLine = remember(allTracks, trackCountLabel) {
                            if (allTracks.isNotEmpty()) {
                                val totalSeconds = allTracks.sumOf { it.durationSeconds }
                                val mins = totalSeconds / 60
                                if (mins > 0) "Album • $trackCountLabel, ${mins} min"
                                else "Album • $trackCountLabel"
                            } else "Album"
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
                                    .detailBackGlassSource(albumHazeState)
                            ) {
                                // Artwork dissolving into page wash background
                                PageBackground(
                                    thumbnailUrl = effectiveThumbnail,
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
                                // Header
                                item(key = "header") {
                                    ReleaseHeader(
                                        title = state.title,
                                        credit = creditLine,
                                        meta = metaLine,
                                        palette = palette,
                                        artHeight = artHeight,
                                        songs = allTracks,
                                        releaseResult = SearchResult(
                                            videoId = browseId,
                                            title = state.title,
                                            uploader = creditLine,
                                            thumbnailUrl = effectiveThumbnail,
                                            type = "album"
                                        ),
                                        onPlay = {
                                            allTracks.firstOrNull()?.let { first ->
                                                loadingTrackId = first.videoId
                                                viewModel.playTrack(
                                                    track = first,
                                                    list = allTracks,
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
                                            val startTrack = allTracks.randomOrNull() ?: allTracks.firstOrNull()
                                            startTrack?.let { first ->
                                                loadingTrackId = first.videoId
                                                viewModel.playTrack(
                                                    track = first,
                                                    list = allTracks,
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
                                        },
                                        onArtistClick = onArtistClick
                                    )
                                }

                                // Search Field (when active)
                                if (searching) {
                                    item(key = "search") {
                                        Box(Modifier.elasticListOverscrollItem(listOverscroll, "search")) {
                                            DetailSearchField(
                                                query = query,
                                                onQueryChange = { query = it },
                                                palette = palette
                                            )
                                        }
                                    }
                                }

                                // Editorial "About album" section
                                if (!state.description.isNullOrBlank()) {
                                    item(key = "about_album") {
                                        Box(Modifier.elasticListOverscrollItem(listOverscroll, "about_album")) {
                                            AboutSection(
                                                title = "About album",
                                                text = state.description,
                                                palette = palette
                                            )
                                        }
                                    }
                                }

                                // Clean Numbered Tracklist with Chart-Style Features
                                itemsIndexed(
                                    items = filteredTracks,
                                    key = { position, song -> "${song.videoId}_$position" }
                                ) { position, song ->
                                    val trackNumber = position + 1
                                    val isCurrent = song.videoId == currentTrackId
                                    val itemKey = "${song.videoId}_$position"
                                    Column(Modifier.elasticListOverscrollItem(listOverscroll, itemKey)) {
                                        AlbumTrackItem(
                                            index = trackNumber,
                                            song = song,
                                            albumThumbnailUrl = effectiveThumbnail,
                                            isCurrent = isCurrent,
                                            isPlaying = isPlaybackPlaying,
                                            isLoading = loadingTrackId == song.videoId,
                                            palette = palette,
                                            onClick = {
                                                loadingTrackId = song.videoId
                                                viewModel.playTrack(
                                                    track = song,
                                                    list = allTracks,
                                                    shuffle = false,
                                                    onTrackStart = { loadingTrackId = null },
                                                    onError = { msg ->
                                                        loadingTrackId = null
                                                        scope.launch { snackbarHostState.showSnackbar(msg) }
                                                    }
                                                )
                                            },
                                            onQueue = {
                                                trackActionViewModel.addToQueue(song)
                                            },
                                            trackActionViewModel = trackActionViewModel
                                        )
                                        if (position < filteredTracks.lastIndex) {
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
                    }
                }
            }

                // Floating Frosted Glass Back Arrow (Persistent on scroll, samples albumHazeState)
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .statusBarsPadding()
                        .landscapeSafeHorizontalPadding()
                        .padding(start = 16.dp, top = 12.dp)
                        .zIndex(30f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .detailBackGlass(albumHazeState)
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

@Composable
internal fun PageBackground(
    thumbnailUrl: String,
    palette: AlbumArtworkPalette,
    artHeight: Dp,
    listState: LazyListState,
    onColorExtracted: (Color) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Box(modifier.clipToBounds()) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(artHeight)
                .offset { IntOffset(0, listState.headerTop(artHeight.toPx()).roundToInt()) }
        ) {
            if (thumbnailUrl.isNotBlank()) {
                AsyncImage(
                    model = remember(thumbnailUrl) {
                        ArtworkUtils.buildHeroImageModel(context, thumbnailUrl)
                            ?: coil.request.ImageRequest.Builder(context)
                                .data(thumbnailUrl)
                                .allowHardware(false)
                                .build()
                    },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.TopCenter,
                    onSuccess = { result ->
                        val drawable = result.result.drawable
                        if (drawable is android.graphics.drawable.BitmapDrawable) {
                            val extracted = com.varun.obsidian.features.artist.extractThemeColor(drawable.bitmap)
                            onColorExtracted(extracted)
                        }
                    },
                    modifier = Modifier
                        .matchParentSize()
                        .background(palette.elevated)
                )
            } else {
                Box(modifier = Modifier.matchParentSize().background(palette.elevated))
            }

            // Top scrim for status bar and back button protection
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(110.dp)
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Black.copy(alpha = 0.50f),
                            0.5f to Color.Black.copy(alpha = 0.20f),
                            1.0f to Color.Transparent
                        )
                    )
            )

            // Ends on the page wash color with ease gradient
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            0.45f to Color.Transparent,
                            0.65f to palette.wash.copy(alpha = 0.30f),
                            0.82f to palette.wash.copy(alpha = 0.72f),
                            0.94f to palette.wash.copy(alpha = 0.95f),
                            1.00f to palette.wash,
                        )
                    )
            )
        }
    }
}

internal fun LazyListState.headerTop(artHeightPx: Float): Float =
    if (firstVisibleItemIndex == 0) -firstVisibleItemScrollOffset.toFloat() else -artHeightPx * 2f

@Composable
internal fun ReleaseHeader(
    title: String,
    credit: String,
    meta: String,
    palette: AlbumArtworkPalette,
    artHeight: Dp,
    songs: List<SearchResult>,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    searching: Boolean,
    onSearch: () -> Unit,
    onArtistClick: ((String) -> Unit)? = null,
    releaseResult: SearchResult? = null,
) {
    ReleaseHeaderFrame(artHeight) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                color = palette.onBackground,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = HEADER_GUTTER),
            )

            if (credit.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = credit,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.accent,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(horizontal = HEADER_GUTTER)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            val target = releaseResult?.artistId?.takeIf {
                                it.startsWith("UC") || it.startsWith("FE")
                            } ?: credit
                            onArtistClick?.invoke(target)
                        }
                )
            }

            if (meta.isNotBlank()) {
                Spacer(Modifier.height(5.dp))
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.7.sp),
                    color = palette.onBackgroundVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = HEADER_GUTTER),
                )
            }

            if (songs.isNotEmpty()) {
                val circleSize = ReleaseGeometry.actionSize
                Spacer(Modifier.height(ReleaseGeometry.actionTop))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = HEADER_GUTTER),
                    horizontalArrangement = Arrangement.spacedBy(ReleaseGeometry.actionGap, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Shuffle Circle Button
                    Box(
                        modifier = Modifier
                            .size(circleSize)
                            .clip(CircleShape)
                            .background(ObsidianChrome.detailInk.copy(alpha = 0.14f))
                            .pressableScale(hapticsEnabled = false)
                            .tapHapticClickable(onClick = onShuffle),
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
                            .tapHapticClickable(onClick = onPlay)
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

                    // Search Circle Button
                    Box(
                        modifier = Modifier
                            .size(circleSize)
                            .clip(CircleShape)
                            .background(ObsidianChrome.detailInk.copy(alpha = 0.14f))
                            .pressableScale(hapticsEnabled = false)
                            .tapHapticClickable(onClick = onSearch),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (searching) Icons.Rounded.Close else Icons.Rounded.Search,
                            contentDescription = "Search",
                            tint = ObsidianChrome.detailInk,
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    // Like / Save Circle Button
                    releaseResult?.let { relTrack ->
                        Box(
                            modifier = Modifier
                                .size(circleSize)
                                .clip(CircleShape)
                                .background(ObsidianChrome.detailInk.copy(alpha = 0.14f))
                                .pressableScale(),
                            contentAlignment = Alignment.Center
                        ) {
                            LikeButton(
                                track = relTrack,
                                iconSize = 22.dp,
                                showBackground = false
                            )
                        }
                    }
                }
            }
    }
}

@Composable
internal fun DetailSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    palette: AlbumArtworkPalette,
    placeholder: String = "Search...",
) {
    var searchFocused by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = HEADER_GUTTER, vertical = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(ObsidianChrome.detailInk.copy(alpha = if (ObsidianChrome.lightMode) 0.05f else 0.12f))
            .lightChromeOutline(RoundedCornerShape(12.dp), emphasized = searchFocused)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Rounded.Search, contentDescription = null, tint = palette.onBackgroundVariant, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = ObsidianChrome.detailInk),
            cursorBrush = SolidColor(palette.accent),
            modifier = Modifier.weight(1f).onFocusChanged { searchFocused = it.hasFocus },
            decorationBox = { innerTextField ->
                if (query.isEmpty()) {
                    Text(placeholder, color = palette.onBackgroundVariant, style = MaterialTheme.typography.bodyLarge)
                }
                innerTextField()
            }
        )
        if (query.isNotEmpty()) {
            Icon(
                Icons.Rounded.Close,
                contentDescription = "Clear",
                tint = palette.onBackgroundVariant,
                modifier = Modifier
                    .size(20.dp)
                    .clickable { onQueryChange("") }
            )
        }
    }
}

@Composable
private fun AboutSection(
    title: String,
    text: String?,
    palette: AlbumArtworkPalette,
    horizontalPadding: Dp = ABOUT_GUTTER,
) {
    if (text.isNullOrBlank()) return
    var expanded by remember(text) { mutableStateOf(false) }
    var clipped by remember(text) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 12.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = palette.onBackground,
            modifier = Modifier.padding(bottom = 6.dp)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
            color = palette.onBackgroundVariant,
            maxLines = if (expanded) Int.MAX_VALUE else 3,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { result -> if (!expanded) clipped = result.hasVisualOverflow },
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize()
                .clickable(enabled = clipped || expanded) { expanded = !expanded }
        )
        if (clipped || expanded) {
            Text(
                text = if (expanded) "Show less" else "Read more",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = palette.accent,
                modifier = Modifier
                    .padding(top = 6.dp)
                    .clickable { expanded = !expanded }
            )
        }
    }
}

@Composable
private fun AlbumTrackItem(
    index: Int,
    song: SearchResult,
    albumThumbnailUrl: String,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isLoading: Boolean,
    palette: AlbumArtworkPalette,
    onClick: () -> Unit,
    onQueue: () -> Unit,
    trackActionViewModel: TrackActionViewModel,
) {
    SwipeToQueueContainer(
        onSwipeToQueue = onQueue,
        surfaceColor = palette.wash
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Transparent)
                .clickable(onClick = onClick)
                .padding(horizontal = ReleaseGeometry.rowGutter, vertical = ReleaseGeometry.rowVertical),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Number index or now playing graphic eq
            Box(
                modifier = Modifier.width(ReleaseGeometry.trackNumber),
                contentAlignment = Alignment.CenterStart
            ) {
                if (isCurrent) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.GraphicEq else Icons.Rounded.PlayArrow,
                        contentDescription = "Now Playing",
                        tint = palette.accent,
                        modifier = Modifier.size(18.dp)
                    )
                } else {
                    Text(
                        text = "$index",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = palette.onBackgroundVariant.copy(alpha = 0.65f),
                    )
                }
            }

            // Thumbnail (52.dp, RoundedCornerShape 8.dp) with loading spinner
            Box(modifier = Modifier.size(ReleaseGeometry.trackArt)) {
                val context = androidx.compose.ui.platform.LocalContext.current
                val thumbUrl = song.thumbnailUrl.ifBlank { albumThumbnailUrl }
                AsyncImage(
                    model = remember(thumbUrl) {
                        ArtworkUtils.buildFastThumbnailModel(context, thumbUrl, 160)
                    },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(ReleaseGeometry.trackArtRadius))
                )
                if (isLoading) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(ReleaseGeometry.trackArtRadius)),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            color = palette.accent,
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.dp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(ReleaseGeometry.textGap))

            // Title & Artist
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                        color = if (isCurrent) palette.accent else palette.onBackground
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(ReleaseGeometry.titleMetadataGap))
                Text(
                    text = song.uploader,
                    style = MaterialTheme.typography.bodyMedium.copy(color = palette.onBackgroundVariant),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Like heart & 3-dot action menu
            TrackActionRow(
                track = song,
                iconSize = 18.dp,
                trackActionViewModel = trackActionViewModel
            )
        }
    }
}
