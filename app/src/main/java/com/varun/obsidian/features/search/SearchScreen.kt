package com.varun.obsidian.features.search

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.hilt.navigation.compose.hiltViewModel
import com.varun.obsidian.core.components.TrackActionRow
import com.varun.obsidian.core.components.TrackActionViewModel
import com.varun.obsidian.core.components.SwipeToQueueContainer
import com.varun.obsidian.core.components.LikeButton
import com.varun.obsidian.core.ui.FrostedGlassBox
import com.varun.obsidian.core.utils.TrackNormalizer
import com.varun.obsidian.core.utils.isLandscapeViewport
import com.varun.obsidian.core.utils.landscapeSafeHorizontalPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import android.Manifest
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.animation.animateContentSize
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NorthWest
import com.varun.obsidian.core.components.PlayPauseButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Shadow
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.snapshotFlow
import com.varun.obsidian.core.music.SearchFilter
import com.varun.obsidian.core.music.MoodGenre
import com.varun.obsidian.core.music.MoodGenreSection
import com.varun.obsidian.core.music.MoodCategoryCurator
import com.varun.obsidian.core.music.CuratedMoodInfo
import com.varun.obsidian.theme.SectionHeadingFontFamily
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import com.varun.obsidian.core.utils.ArtworkUtils
import com.varun.obsidian.core.components.ObsidianSearchBar
import com.varun.obsidian.core.components.elasticListOverscrollItem
import com.varun.obsidian.core.components.pressableScale
import com.varun.obsidian.core.components.tapHapticClickable
import com.varun.obsidian.core.components.rememberElasticListOverscroll
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.theme.GradientAEnd
import com.varun.obsidian.theme.GradientAStart
import com.varun.obsidian.theme.GradientBEnd
import com.varun.obsidian.theme.GradientBStart
import com.varun.obsidian.theme.GradientCEnd
import com.varun.obsidian.theme.GradientCStart
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.statusBarsPadding
import com.varun.obsidian.core.utils.animatedStatusBarsPadding

import com.varun.obsidian.ui.main.AppViewModel

@Composable
fun SearchScreen(
    onTrackPlay: (Boolean) -> Unit,
    onCategoryNavigate: (title: String, browseId: String, params: String?) -> Unit = { _, _, _ -> },
    onArtistNavigate: (String) -> Unit = {},
    onAlbumNavigate: (String) -> Unit = {},
    onPlaylistNavigate: (String) -> Unit = {},
    viewModel: SearchViewModel = hiltViewModel(),
    appViewModel: AppViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val currentlyPlayingId by viewModel.currentlyPlayingId.collectAsStateWithLifecycle()
    val selectedFilter by viewModel.selectedFilter.collectAsStateWithLifecycle()
    val searchResultsList by viewModel.searchResultsList.collectAsStateWithLifecycle()
    val loadingMore by viewModel.loadingMore.collectAsStateWithLifecycle()
    val artistResults by viewModel.artistResults.collectAsStateWithLifecycle()
    val albumResults by viewModel.albumResults.collectAsStateWithLifecycle()
    val playlistResults by viewModel.playlistResults.collectAsStateWithLifecycle()
    val searchSuggestions by viewModel.searchSuggestions.collectAsStateWithLifecycle()
    val typeaheadResults by viewModel.typeaheadResults.collectAsStateWithLifecycle()
    val topMatch by viewModel.topMatch.collectAsStateWithLifecycle()
    val playbackState by viewModel.playbackState.collectAsStateWithLifecycle()
    val resetTrigger by appViewModel.searchTabResetTrigger.collectAsStateWithLifecycle()
    val exploreState by viewModel.exploreState.collectAsStateWithLifecycle()
    val recentSearches by viewModel.searchHistory.collectAsStateWithLifecycle()
    val isHistoryLoaded by viewModel.isHistoryLoaded.collectAsStateWithLifecycle()

    var searchQuery by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var isSearchFocused by remember { mutableStateOf(false) }
    val idleListState = rememberLazyListState()
    var loadingTrackId by remember { mutableStateOf<String?>(null) }
    val filterScrollState = androidx.compose.runtime.saveable.rememberSaveable(saver = androidx.compose.foundation.ScrollState.Saver) { androidx.compose.foundation.ScrollState(0) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val context = LocalContext.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current

    fun openResult(result: SearchResult) {
        focusManager.clearFocus()
        when (result.resolveBrowseKind()) {
            SearchBrowseKind.ARTIST -> onArtistNavigate(result.videoId)
            SearchBrowseKind.PLAYLIST -> onPlaylistNavigate(result.videoId)
            SearchBrowseKind.ALBUM -> onAlbumNavigate(result.videoId)
            SearchBrowseKind.SONG_OR_VIDEO -> {
                loadingTrackId = result.videoId
                onTrackPlay(true)
                viewModel.playTrack(
                    result = result,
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
    }

    val voiceSearchManager = remember { VoiceSearchManager(context) }
    val voiceSearchState by voiceSearchManager.state.collectAsStateWithLifecycle()
    val voiceAmplitude by voiceSearchManager.voiceAmplitude.collectAsStateWithLifecycle()

    DisposableEffect(Unit) {
        onDispose { voiceSearchManager.cleanup() }
    }

    LaunchedEffect(Unit) {
        viewModel.refreshRegion()
        idleListState.scrollToItem(0, 0)
    }

    LaunchedEffect(recentSearches.size) {
        if (recentSearches.isNotEmpty() && idleListState.firstVisibleItemIndex != 0) {
            idleListState.scrollToItem(0, 0)
        }
    }

    var handledReset by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(0L) }
    LaunchedEffect(resetTrigger) {
        if (resetTrigger > handledReset) {
            handledReset = resetTrigger
            searchQuery = ""
            isSearchFocused = false
            viewModel.clearSearch()
            voiceSearchManager.reset()
            focusManager.clearFocus()
            idleListState.scrollToItem(0, 0)
        }
    }

    LaunchedEffect(voiceSearchState) {
        when (val state = voiceSearchState) {
            is VoiceSearchState.Success -> {
                val resultText = state.text
                searchQuery = resultText
                viewModel.performSearch(resultText)
                focusManager.clearFocus()
                kotlinx.coroutines.delay(1200)
                voiceSearchManager.reset()
            }
            is VoiceSearchState.Error -> {
                // Keep the top banner visible for 4.5 seconds or until dismissed/retried
                kotlinx.coroutines.delay(4500)
                voiceSearchManager.reset()
            }
            else -> {}
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF000000))) {
        val recordAudioPermissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
            contract = androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
        ) { isGranted ->
            if (isGranted) {
                voiceSearchManager.startListening()
            } else {
                scope.launch { snackbarHostState.showSnackbar("Microphone permission is required for voice search.") }
            }
        }

        Column(modifier = Modifier.fillMaxSize().animatedStatusBarsPadding().landscapeSafeHorizontalPadding()) {
            // Search bar
            com.varun.obsidian.core.components.ObsidianSearchBar(
                query = searchQuery,
                onQueryChange = { q ->
                    searchQuery = q
                    viewModel.onQueryChanged(q)
                },
                onSearch = { q ->
                    searchQuery = q
                    viewModel.performSearch(q)
                    focusManager.clearFocus()
                },
                onVoiceSearchClick = {
                    when (voiceSearchState) {
                        is VoiceSearchState.Listening -> {
                            voiceSearchManager.stopListening()
                        }
                        is VoiceSearchState.Processing -> {
                            // Currently finalizing speech recognition
                        }
                        else -> {
                            val hasPermission = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED

                            if (hasPermission) {
                                voiceSearchManager.startListening()
                            } else {
                                recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }
                    }
                },
                onClearClick = {
                    searchQuery = ""
                    isSearchFocused = false
                    viewModel.clearSearch()
                    voiceSearchManager.reset()
                    focusManager.clearFocus()
                    scope.launch { idleListState.scrollToItem(0, 0) }
                },
                voiceSearchState = voiceSearchState,
                voiceAmplitude = voiceAmplitude,
                onFocusChange = { isSearchFocused = it },
                modifier = Modifier.padding(top = 8.dp, start = 16.dp, end = 16.dp)
            )

            // Sleek top-anchored glassmorphic error/feedback pill
            AnimatedVisibility(
                visible = voiceSearchState is VoiceSearchState.Error,
                enter = fadeIn(tween(250)) + slideInVertically(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessLow
                    ),
                    initialOffsetY = { -it / 2 }
                ),
                exit = fadeOut(tween(200)) + slideOutVertically(
                    animationSpec = tween(200),
                    targetOffsetY = { -it / 2 }
                )
            ) {
                val errorMessage = (voiceSearchState as? VoiceSearchState.Error)?.message ?: "Didn't catch that, try again."
                VoiceSearchFeedbackBanner(
                    message = errorMessage,
                    onRetry = {
                        val hasPermission = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED

                        if (hasPermission) {
                            voiceSearchManager.startListening()
                        } else {
                            recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onDismiss = {
                        voiceSearchManager.reset()
                    },
                    modifier = Modifier
                        .padding(top = 10.dp, start = 16.dp, end = 16.dp)
                        .fillMaxWidth()
                )
            }

            Spacer(modifier = Modifier.height(if (voiceSearchState is VoiceSearchState.Error) 10.dp else 12.dp))

            val isSearchActive = uiState !is SearchUiState.Idle
            if (isSearchActive) {
                SearchFilterTabs(
                    filter = selectedFilter,
                    onFilterChange = { newFilter -> viewModel.onFilterChange(newFilter) },
                    scrollState = filterScrollState,
                    modifier = Modifier.padding(bottom = 6.dp)
                )
            }

            AnimatedContent(
                targetState = uiState,
                contentKey = { it::class },
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "search_content",
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
            ) { state ->
                when (state) {
                    is SearchUiState.Idle -> {
                        val recentSearches by viewModel.searchHistory.collectAsStateWithLifecycle()
                        if (searchQuery.isNotEmpty()) {
                            val typeaheadListState = rememberLazyListState()
                            val typeaheadOverscroll = rememberElasticListOverscroll(typeaheadListState, headerCount = 0)
                            CompositionLocalProvider(LocalOverscrollFactory provides typeaheadOverscroll.factory) {
                                LazyColumn(
                                    state = typeaheadListState,
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(top = 8.dp, bottom = 160.dp)
                                ) {
                                    itemsIndexed(
                                        items = searchSuggestions.take(4),
                                        key = { index, term -> "suggest_${index}_$term" }
                                    ) { index, term ->
                                        val isQueryAction = index == 0
                                        Box(modifier = Modifier.elasticListOverscrollItem(typeaheadOverscroll, "suggest_${index}_$term")) {
                                            SuggestionRow(
                                                term = term,
                                                isQueryAction = isQueryAction,
                                                onFill = if (!isQueryAction) {
                                                    {
                                                        searchQuery = term
                                                        viewModel.onQueryChanged(term)
                                                    }
                                                } else null,
                                                onClick = {
                                                    searchQuery = term
                                                    viewModel.performSearch(term)
                                                    focusManager.clearFocus()
                                                }
                                            )
                                        }
                                    }

                                    if (typeaheadResults.isNotEmpty()) {
                                        item(key = "typeahead_divider") {
                                            HorizontalDivider(
                                                modifier = Modifier
                                                    .elasticListOverscrollItem(typeaheadOverscroll, "typeahead_divider")
                                                    .padding(horizontal = 20.dp, vertical = 6.dp),
                                                thickness = 0.5.dp,
                                                color = Color.White.copy(alpha = 0.15f)
                                            )
                                        }
                                        itemsIndexed(
                                            items = typeaheadResults,
                                            key = { index, it -> "ta_${it.type}_${it.videoId}_$index" }
                                        ) { index, result ->
                                            Box(modifier = Modifier.elasticListOverscrollItem(typeaheadOverscroll, "ta_${result.type}_${result.videoId}_$index")) {
                                                when (result.type) {
                                                    "artist" -> {
                                                        TypeaheadBrowseRow(
                                                            item = result,
                                                            isCircle = true,
                                                            onClick = {
                                                                onArtistNavigate(result.videoId)
                                                                focusManager.clearFocus()
                                                            }
                                                        )
                                                    }
                                                    "album" -> {
                                                        TypeaheadBrowseRow(
                                                            item = result,
                                                            isCircle = false,
                                                            onClick = {
                                                                onAlbumNavigate(result.videoId)
                                                                focusManager.clearFocus()
                                                            }
                                                        )
                                                    }
                                                    "playlist" -> {
                                                        TypeaheadBrowseRow(
                                                            item = result,
                                                            isCircle = false,
                                                            onClick = {
                                                                onPlaylistNavigate(result.videoId)
                                                                focusManager.clearFocus()
                                                            }
                                                        )
                                                    }
                                                    else -> {
                                                        TypeaheadSongRow(
                                                            song = result,
                                                            isCurrent = result.videoId == currentlyPlayingId,
                                                            isPlaying = playbackState.isPlaying && result.videoId == currentlyPlayingId,
                                                            onClick = { openResult(result) }
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } else if (isHistoryLoaded) {
                            val top5Recents = remember(recentSearches) { recentSearches.take(5) }
                            val remainingRecents = remember(recentSearches) { recentSearches.drop(5) }
                            val isLandscape = isLandscapeViewport()
                            val screenWidth = LocalConfiguration.current.screenWidthDp.dp
                            val columns = remember(screenWidth, isLandscape) {
                                moodColumns(if (isLandscape) (screenWidth - 48.dp).coerceAtLeast(320.dp) else screenWidth)
                            }

                            // Keep only one section in the list. The keyboard and the list no
                            // longer compete with a full-grid blur or an animated list-item height.
                            val browseVisibility = remember { MutableTransitionState(isSearchFocused) }
                            browseVisibility.targetState = isSearchFocused
                            val browseTransition = rememberTransition(browseVisibility, label = "search_browse_categories")
                            val browseExit = browseTransition.animateFloat(
                                transitionSpec = { tween(155, easing = FastOutSlowInEasing) },
                                label = "browse_layer_exit"
                            ) { focused -> if (focused) 1f else 0f }
                            val showBrowse = !isSearchFocused || !browseVisibility.currentState
                            val browseRows = remember(exploreState, columns) {
                                (exploreState as? ExploreUiState.Success)?.sections.orEmpty()
                                    .flatMap { it.items }
                                    .distinctBy { it.browseId to it.params }
                                    .chunked(columns)
                            }
                            val browseMotion = Modifier.graphicsLayer {
                                val exit = browseExit.value
                                alpha = 1f - exit
                                translationY = 20.dp.toPx() * exit
                            }

                            val idleOverscroll = rememberElasticListOverscroll(idleListState, headerCount = 0)
                            CompositionLocalProvider(LocalOverscrollFactory provides idleOverscroll.factory) {
                            LazyColumn(
                                state = idleListState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(top = 8.dp, bottom = 160.dp)
                            ) {
                                // 1. Recents section directly below search box (shows latest 5 songs)
                                if (recentSearches.isNotEmpty()) {
                                    item(key = "recents_header") {
                                        Row(
                                            modifier = Modifier
                                                .elasticListOverscrollItem(idleOverscroll, "recents_header")
                                                .fillMaxWidth()
                                                .padding(horizontal = 20.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "Recents",
                                                style = MaterialTheme.typography.headlineLarge.copy(
                                                    fontFamily = SectionHeadingFontFamily,
                                                    fontSize = 20.sp,
                                                    fontWeight = FontWeight.Bold
                                                ),
                                                color = Color.White
                                            )
                                            if (isSearchFocused) {
                                                Text(
                                                    text = "Cancel",
                                                    style = MaterialTheme.typography.bodyMedium.copy(
                                                        color = MaterialTheme.colorScheme.primary,
                                                        fontWeight = FontWeight.SemiBold
                                                    ),
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .clickable {
                                                            focusManager.clearFocus()
                                                            isSearchFocused = false
                                                        }
                                                        .padding(horizontal = 6.dp, vertical = 4.dp)
                                                )
                                            }
                                        }
                                    }
                                    itemsIndexed(
                                        items = top5Recents,
                                        key = { index, item -> "recent_top_${item.videoId}_$index" }
                                    ) { index, result ->
                                        Box(modifier = Modifier.elasticListOverscrollItem(idleOverscroll, "recent_top_${result.videoId}_$index")) {
                                            SearchHistoryItemRow(
                                                result = result,
                                                isPlaying = playbackState.isPlaying && result.videoId == currentlyPlayingId,
                                                onTrackClick = ::openResult,
                                                onRemoveItem = { res ->
                                                    viewModel.removeSearchTrack(res.videoId)
                                                }
                                            )
                                        }
                                    }
                                }

                                // Browse is split into lazy rows. Only visible rows draw the same
                                // fade and slide, and the section is swapped once it is invisible.
                                if (showBrowse) {
                                    item(key = "browse_heading") {
                                        Text(
                                            text = "Browse Categories",
                                            style = MaterialTheme.typography.headlineLarge.copy(
                                                fontFamily = SectionHeadingFontFamily,
                                                fontSize = 20.sp,
                                                fontWeight = FontWeight.Bold,
                                            ),
                                            color = Color.White,
                                            modifier = browseMotion.padding(horizontal = 20.dp, vertical = 8.dp),
                                        )
                                    }
                                    when (val currentExploreState = exploreState) {
                                        is ExploreUiState.Loading -> {
                                            items(6, key = { index -> "browse_skeleton_$index" }) {
                                                ExploreSkeletonRow(columns, browseMotion.padding(horizontal = 20.dp))
                                            }
                                        }
                                        is ExploreUiState.Error -> {
                                            item(key = "browse_error") {
                                                Column(
                                                    modifier = browseMotion.fillMaxWidth().padding(32.dp),
                                                    horizontalAlignment = Alignment.CenterHorizontally,
                                                ) {
                                                    Text(
                                                        text = currentExploreState.message,
                                                        color = Color.Gray,
                                                        style = MaterialTheme.typography.bodyLarge,
                                                    )
                                                    Spacer(Modifier.height(16.dp))
                                                    Text(
                                                        text = "Retry",
                                                        color = MaterialTheme.colorScheme.primary,
                                                        fontWeight = FontWeight.Bold,
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(8.dp))
                                                            .clickable(enabled = !isSearchFocused) { viewModel.loadExplore() }
                                                            .padding(8.dp),
                                                    )
                                                }
                                            }
                                        }
                                        is ExploreUiState.Success -> {
                                            itemsIndexed(
                                                items = browseRows,
                                                key = { index, _ -> "browse_category_$index" },
                                                contentType = { _, _ -> "browse_category_row" },
                                            ) { _, row ->
                                                MoodGenreRow(
                                                    row = row,
                                                    columns = columns,
                                                    modifier = browseMotion,
                                                    enabled = !isSearchFocused,
                                                    onCategoryClick = { category ->
                                                        onCategoryNavigate(category.title, category.browseId, category.params)
                                                    },
                                                )
                                            }
                                        }
                                    }
                                } else if (remainingRecents.isNotEmpty()) {
                                    itemsIndexed(
                                        items = remainingRecents,
                                        key = { index, item -> "recent_extra_${item.videoId}_$index" },
                                        contentType = { _, _ -> "search_history_row" },
                                    ) { _, result ->
                                        SearchHistoryItemRow(
                                            result = result,
                                            isPlaying = playbackState.isPlaying && result.videoId == currentlyPlayingId,
                                            onTrackClick = ::openResult,
                                            onRemoveItem = { viewModel.removeSearchTrack(it.videoId) },
                                        )
                                    }
                                } else if (recentSearches.isEmpty()) {
                                    item(key = "search_history_empty") {
                                        Box(
                                            modifier = Modifier.fillMaxWidth().padding(48.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text("No recent searches", style = MaterialTheme.typography.bodyMedium, color = Color.Gray)
                                        }
                                    }
                                }
                            }
                            }
                        }
                    }

                    is SearchUiState.Loading -> SearchSkeletonLoader()

                    is SearchUiState.Success -> Column(modifier = Modifier.fillMaxSize()) {
                        if (state.spellCorrection != null) {
                            Text(
                                text = "Showing results for: ${state.spellCorrection}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                            )
                        }
                        RealSearchResults(
                            searchResults = searchResultsList,
                            filter = selectedFilter,
                            topMatch = topMatch,
                            loadingMore = loadingMore,
                            onLoadMore = { viewModel.loadMoreSearchResults() },
                            onFilterChange = { newFilter -> viewModel.onFilterChange(newFilter) },
                            currentlyPlayingId = currentlyPlayingId,
                            loadingTrackId = loadingTrackId,
                            isBuffering = playbackState.isBuffering,
                            isPlaying = playbackState.isPlaying,
                            onArtistNavigate = onArtistNavigate,
                            onAlbumNavigate = onAlbumNavigate,
                            onPlaylistNavigate = onPlaylistNavigate,
                            onTrackClick = ::openResult
                        )
                    }

                    is SearchUiState.Empty -> Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = Color(0xFF3A3D44),
                                modifier = Modifier.size(64.dp)
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                "No results found",
                                style = MaterialTheme.typography.titleLarge,
                                color = Color(0xFF94A3B8)
                            )
                            Text(
                                "Try a different search term",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color(0xFF64748B)
                            )
                        }
                    }

                    is SearchUiState.Error -> Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.MusicNote,
                                contentDescription = null,
                                tint = Color(0xFF3A3D44),
                                modifier = Modifier.size(64.dp)
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                "Something went wrong",
                                style = MaterialTheme.typography.titleLarge,
                                color = Color(0xFF94A3B8)
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                state.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF64748B),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                        }
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .landscapeSafeHorizontalPadding()
                .padding(bottom = 160.dp)
        )
    }
}

/**
 * Shimmer skeleton loader — shows while search results are loading.
 * Uses an InfiniteTransition to animate a sweeping highlight gradient.
 */
@Composable
fun SearchSkeletonLoader() {
    val shimmerTransition = rememberInfiniteTransition(label = "shimmer")
    val shimmerX by shimmerTransition.animateFloat(
        initialValue = -300f,
        targetValue = 1200f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmer_x"
    )

    val shimmerBrush = Brush.linearGradient(
        colors = listOf(
            Color(0xFF1A1D2B),
            Color(0xFF262938),
            Color(0xFF1A1D2B)
        ),
        start = Offset(shimmerX, 0f),
        end = Offset(shimmerX + 400f, 200f)
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 160.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        userScrollEnabled = false
    ) {
        items(8) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFF141620))
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Thumbnail placeholder
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(shimmerBrush)
                )
                Spacer(modifier = Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    // Title placeholder
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.7f)
                            .height(14.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(shimmerBrush)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    // Subtitle placeholder
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.45f)
                            .height(11.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(shimmerBrush)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                // Play button placeholder
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(shimmerBrush)
                )
            }
        }
    }
}

@Composable
private fun TopMatchCard(
    item: SearchResult,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isBuffering: Boolean,
    onArtistNavigate: (String) -> Unit,
    onAlbumNavigate: (String) -> Unit,
    onTrackClick: (SearchResult) -> Unit
) {
    val isArtist = item.type == "artist" && (item.videoId.startsWith("UC") || item.videoId.startsWith("FE"))
    val isAlbum = item.type == "album" && (item.videoId.startsWith("MPRE") || item.videoId.startsWith("OLAK5uy_"))
    val isSong = !isArtist && !isAlbum

    FrostedGlassBox(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        shape = RoundedCornerShape(20.dp),
        backgroundColor = Color(0xFF22242B).copy(alpha = 0.85f),
        borderColor = Color.Transparent,
        borderWidth = 0.dp,
        blurRadius = 24.dp,
        onClick = {
            when {
                isArtist -> onArtistNavigate(item.videoId)
                isAlbum -> onAlbumNavigate(item.videoId)
                else -> onTrackClick(item)
            }
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
        Box(modifier = Modifier.size(76.dp)) {
            if (item.thumbnailUrl.isNotBlank()) {
                val context = LocalContext.current
                AsyncImage(
                    model = remember(item.thumbnailUrl) {
                        ArtworkUtils.buildFastThumbnailModel(context, item.thumbnailUrl, 250)
                    },
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(if (isArtist) CircleShape else RoundedCornerShape(12.dp))
                        .background(Color(0xFF1E212E))
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(if (isArtist) CircleShape else RoundedCornerShape(12.dp))
                        .background(Color(0xFF1E212E))
                )
            }
            if (isSong && isCurrent && isPlaying) {
                SearchPlayingBars(Modifier.align(Alignment.Center))
            }
        }

        Spacer(modifier = Modifier.width(16.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                color = if (isSong && isCurrent) PlayingAccent else Color.White,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = when {
                    isArtist -> if (item.uploader.isNotBlank() && item.uploader != item.title && !item.uploader.equals("artist", ignoreCase = true)) item.uploader else "Artist"
                    isAlbum -> if (item.uploader.isNotBlank() && !item.uploader.equals("album", ignoreCase = true)) "Album • ${item.uploader}" else "Album"
                    else -> {
                        val viewsPart = if (item.views > 0L) " • ${TrackNormalizer.formatViews(item.views)}" else ""
                        if (item.uploader.isNotBlank()) "Song • ${item.uploader}$viewsPart" else "Song$viewsPart"
                    }
                },
                color = Color(0xFF94A3B8),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        if (isSong) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(Color.White)
                    .clickable { onTrackClick(item) },
                contentAlignment = Alignment.Center
            ) {
                PlayPauseButton(
                    isPlaying = isCurrent && isPlaying,
                    isBuffering = isBuffering,
                    tint = Color.Black,
                    iconSize = 24.dp
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (isArtist) "Artist" else "Album",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    ),
                    color = Color(0xFFE2E8F0)
                )
            }
        }
    }
}
}

private enum class SearchBrowseKind { SONG_OR_VIDEO, ARTIST, ALBUM, PLAYLIST }

private fun SearchResult.resolveBrowseKind(): SearchBrowseKind = when {
    (type == "artist" || videoId.startsWith("UC") || videoId.startsWith("FE")) &&
        (videoId.startsWith("UC") || videoId.startsWith("FE")) -> SearchBrowseKind.ARTIST
    (type == "album" || videoId.startsWith("MPRE") || videoId.startsWith("OLAK5uy_")) &&
        (videoId.startsWith("MPRE") || videoId.startsWith("OLAK5uy_")) -> SearchBrowseKind.ALBUM
    (type == "playlist" || type == "chart" || videoId.startsWith("VL") || videoId.startsWith("PL")) &&
        (videoId.startsWith("VL") || videoId.startsWith("PL")) -> SearchBrowseKind.PLAYLIST
    else -> SearchBrowseKind.SONG_OR_VIDEO
}

private data class SearchSection(val title: String?, val filter: SearchFilter?, val rows: List<SearchResult>)

private fun searchSections(rows: List<SearchResult>, filter: SearchFilter): List<SearchSection> {
    if (filter != SearchFilter.ALL) return listOf(SearchSection(null, null, rows))
    val audioSongs = rows.filter { it.type == "song" }
    val topSongs = if (audioSongs.size >= 8) {
        audioSongs.take(8)
    } else {
        (audioSongs + rows.filter { it.type == "video" }).distinctBy { it.videoId }.take(8)
    }
    val topSongIds = topSongs.mapTo(HashSet()) { it.videoId }
    return listOf(
        SearchSection("Songs", SearchFilter.SONGS, topSongs),
        SearchSection("Artists", SearchFilter.ARTISTS, rows.filter { it.type == "artist" }.take(6)),
        SearchSection("Albums", SearchFilter.ALBUMS, rows.filter { it.type == "album" }.take(6)),
        SearchSection("Videos", SearchFilter.VIDEOS, rows.filter { it.type == "video" && it.videoId !in topSongIds }.take(6)),
        SearchSection("Playlists", SearchFilter.PLAYLISTS, rows.filter { it.type == "playlist" }.take(6)),
    ).filter { it.rows.isNotEmpty() }
}

@Composable
fun SearchFilterTabs(
    filter: SearchFilter,
    onFilterChange: (SearchFilter) -> Unit,
    scrollState: ScrollState = rememberScrollState(),
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(scrollState)
            .padding(horizontal = 20.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SearchFilter.entries.forEach { entry ->
            val selected = entry == filter
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (selected) Color.White
                        else Color(0xFF1E212E)
                    )
                    .clickable {
                        onFilterChange(entry)
                    }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            ) {
                Text(
                    text = entry.label,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 13.sp
                    ),
                    color = if (selected) Color(0xFF0F111A)
                    else Color(0xFFCBD5E1),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun SearchSongRow(
    item: SearchResult,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isBuffering: Boolean,
    onClick: () -> Unit,
    trackActionViewModel: TrackActionViewModel = hiltViewModel()
) {
    SwipeToQueueContainer(
        onSwipeToQueue = { trackActionViewModel.addToQueue(item) },
        surfaceColor = Color(0xFF000000)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF000000))
                .clickable { onClick() }
                .padding(horizontal = 20.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(52.dp)) {
                val context = LocalContext.current
                AsyncImage(
                    model = remember(item.thumbnailUrl) {
                        ArtworkUtils.buildFastThumbnailModel(context, item.thumbnailUrl, 160)
                    },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF1E212A)),
                )
                if (isCurrent && isPlaying) {
                    SearchPlayingBars(Modifier.align(Alignment.Center))
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp
                    ),
                    color = if (isCurrent) PlayingAccent else Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                val subtitle = when {
                    item.views > 0L -> "${item.uploader.ifBlank { "Song" }} • ${TrackNormalizer.formatViews(item.views)}"
                    else -> item.uploader.ifBlank { "Song" }
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                    color = Color(0xFF94A3B8),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(4.dp))
            TrackActionRow(
                track = item,
                iconSize = 18.dp,
                showLikeButton = false
            )
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(if (isCurrent && isPlaying) PlayingAccent.copy(alpha = 0.2f) else Color(0xFF1E212E))
                    .clickable { onClick() },
                contentAlignment = Alignment.Center
            ) {
                PlayPauseButton(
                    isPlaying = isCurrent && isPlaying,
                    isBuffering = isBuffering,
                    iconSize = 18.dp,
                    tint = if (isCurrent && isPlaying) PlayingAccent else Color.White
                )
            }
        }
    }
}

@Composable
private fun SearchBrowseRow(
    item: SearchResult,
    onClick: () -> Unit
) {
    val isArtist = item.type == "artist"
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 20.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val context = LocalContext.current
        AsyncImage(
            model = remember(item.thumbnailUrl) {
                ArtworkUtils.buildFastThumbnailModel(context, item.thumbnailUrl, 160)
            },
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(52.dp)
                .clip(if (isArtist) CircleShape else RoundedCornerShape(8.dp))
                .background(Color(0xFF1E212A)),
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp
                ),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = item.uploader.ifBlank {
                    item.type.replaceFirstChar { it.uppercase() }
                },
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                color = Color(0xFF94A3B8),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(Color.White.copy(alpha = 0.08f))
                .padding(horizontal = 10.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = item.type.replaceFirstChar { it.uppercase() },
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Medium,
                    fontSize = 11.sp
                ),
                color = Color(0xFFCBD5E1)
            )
        }
        if (!isArtist) {
            Spacer(Modifier.width(8.dp))
            LikeButton(
                track = item,
                iconSize = 18.dp
            )
        }
    }
}

@Composable
fun RealSearchResults(
    searchResults: List<SearchResult>,
    filter: SearchFilter,
    topMatch: SearchResult? = null,
    loadingMore: Boolean = false,
    onLoadMore: () -> Unit = {},
    onFilterChange: (SearchFilter) -> Unit = {},
    currentlyPlayingId: String?,
    loadingTrackId: String?,
    isBuffering: Boolean,
    isPlaying: Boolean = false,
    onArtistNavigate: (String) -> Unit = {},
    onAlbumNavigate: (String) -> Unit = {},
    onPlaylistNavigate: (String) -> Unit = {},
    onTrackClick: (SearchResult) -> Unit
) {
    val listState = rememberLazyListState()

    LaunchedEffect(listState, searchResults, loadingMore) {
        snapshotFlow {
            val layout = listState.layoutInfo
            (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) to layout.totalItemsCount
        }.collect { (lastVisible, total) ->
            if (!loadingMore && total > 0 && lastVisible >= total - 4) {
                onLoadMore()
            }
        }
    }

    if (searchResults.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 60.dp),
            contentAlignment = Alignment.TopCenter
        ) {
            Text(
                text = "No results found",
                style = MaterialTheme.typography.bodyLarge,
                color = Color(0xFF94A3B8)
            )
        }
        return
    }

    val listOverscroll = rememberElasticListOverscroll(listState, headerCount = 0)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
    ) {
        CompositionLocalProvider(LocalOverscrollFactory provides listOverscroll.factory) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 0.dp, end = 0.dp, top = 8.dp, bottom = 160.dp),
            ) {
                if (filter == SearchFilter.ALL) {
                    val effectiveTopMatch = topMatch ?: searchResults.firstOrNull()
                    if (effectiveTopMatch != null) {
                        item(key = "top_match_section") {
                            Column(modifier = Modifier.elasticListOverscrollItem(listOverscroll, "top_match_section")) {
                                Text(
                                    text = "Top Match",
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontFamily = SectionHeadingFontFamily,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 18.sp
                                    ),
                                    color = Color.White,
                                    modifier = Modifier.padding(start = 20.dp, top = 8.dp, bottom = 8.dp)
                                )

                                TopMatchCard(
                                    item = effectiveTopMatch,
                                    isCurrent = effectiveTopMatch.videoId == currentlyPlayingId,
                                    isPlaying = isPlaying && effectiveTopMatch.videoId == currentlyPlayingId,
                                    isBuffering = isBuffering && effectiveTopMatch.videoId == currentlyPlayingId,
                                    onArtistNavigate = onArtistNavigate,
                                    onAlbumNavigate = onAlbumNavigate,
                                    onTrackClick = onTrackClick
                                )
                                Spacer(modifier = Modifier.height(14.dp))
                            }
                        }
                    }

                    val rowsWithoutTopMatch = if (effectiveTopMatch != null &&
                        effectiveTopMatch.type !in setOf("song", "video")
                    ) {
                        searchResults.filter { it.videoId != effectiveTopMatch.videoId }
                    } else {
                        searchResults
                    }

                    val sections = searchSections(rowsWithoutTopMatch, filter)
                    sections.forEach { section ->
                        section.title?.let { title ->
                            item(key = "search_section_$title") {
                                Row(
                                    modifier = Modifier
                                        .elasticListOverscrollItem(listOverscroll, "search_section_$title")
                                        .fillMaxWidth()
                                        .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = title,
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontFamily = SectionHeadingFontFamily,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 18.sp
                                        ),
                                        color = Color.White
                                    )
                                    section.filter?.let { targetFilter ->
                                        Text(
                                            text = "See all",
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 13.sp
                                            ),
                                            color = Color(0xFF94A3B8),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .clickable { onFilterChange(targetFilter) }
                                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }

                        itemsIndexed(
                            items = section.rows,
                            key = { index, item -> "${section.title}_${item.videoId}_$index" }
                        ) { index, row ->
                            Column(modifier = Modifier.elasticListOverscrollItem(listOverscroll, "${section.title}_${row.videoId}_$index")) {
                                val kind = row.resolveBrowseKind()
                                if (kind == SearchBrowseKind.SONG_OR_VIDEO) {
                                    SearchSongRow(
                                        item = row,
                                        isCurrent = row.videoId == currentlyPlayingId,
                                        isPlaying = isPlaying && row.videoId == currentlyPlayingId,
                                        isBuffering = isBuffering && row.videoId == currentlyPlayingId,
                                        onClick = { onTrackClick(row) }
                                    )
                                } else {
                                    SearchBrowseRow(
                                        item = row,
                                        onClick = {
                                            when (kind) {
                                                SearchBrowseKind.ARTIST -> onArtistNavigate(row.videoId)
                                                SearchBrowseKind.ALBUM -> onAlbumNavigate(row.videoId)
                                                SearchBrowseKind.PLAYLIST -> onPlaylistNavigate(row.videoId)
                                                SearchBrowseKind.SONG_OR_VIDEO -> onTrackClick(row)
                                            }
                                        }
                                    )
                                }

                                if (index < section.rows.lastIndex) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 86.dp, end = 20.dp),
                                        thickness = 0.5.dp,
                                        color = Color.White.copy(alpha = 0.08f)
                                    )
                                }
                            }
                        }
                    }
                } else {
                    // Dedicated category view: full list without section header
                    itemsIndexed(
                        items = searchResults,
                        key = { index, item -> "category_${item.videoId}_$index" }
                    ) { index, row ->
                        Column(modifier = Modifier.elasticListOverscrollItem(listOverscroll, "category_${row.videoId}_$index")) {
                            val kind = row.resolveBrowseKind()
                            if (kind == SearchBrowseKind.SONG_OR_VIDEO) {
                                SearchSongRow(
                                    item = row,
                                    isCurrent = row.videoId == currentlyPlayingId,
                                    isPlaying = isPlaying && row.videoId == currentlyPlayingId,
                                    isBuffering = isBuffering && row.videoId == currentlyPlayingId,
                                    onClick = { onTrackClick(row) }
                                )
                            } else {
                                SearchBrowseRow(
                                    item = row,
                                    onClick = {
                                        when (kind) {
                                            SearchBrowseKind.ARTIST -> onArtistNavigate(row.videoId)
                                            SearchBrowseKind.ALBUM -> onAlbumNavigate(row.videoId)
                                            SearchBrowseKind.PLAYLIST -> onPlaylistNavigate(row.videoId)
                                            SearchBrowseKind.SONG_OR_VIDEO -> onTrackClick(row)
                                        }
                                    }
                                )
                            }

                            if (index < searchResults.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = 86.dp, end = 20.dp),
                                    thickness = 0.5.dp,
                                    color = Color.White.copy(alpha = 0.08f)
                                )
                            }
                        }
                    }
                }

                if (loadingMore) {
                    item(key = "loading_more_indicator") {
                        Row(
                            modifier = Modifier
                                .elasticListOverscrollItem(listOverscroll, "loading_more_indicator")
                                .fillMaxWidth()
                                .padding(vertical = 16.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(24.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = "Loading more...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color(0xFF64748B)
                            )
                        }
                    }
                }
            }
        }
    }
}

private const val MOOD_CARD_ASPECT = 1.72f
private val MOOD_CARD_SHAPE = RoundedCornerShape(18.dp)
private val MOOD_SPACING = 12.dp
private val MOOD_MIN_CARD_WIDTH = 220.dp
private const val MOOD_MAX_COLUMNS = 6

private fun moodColumns(available: Dp): Int {
    val row = available - 40.dp
    return ((row + MOOD_SPACING) / (MOOD_MIN_CARD_WIDTH + MOOD_SPACING)).toInt().coerceIn(2, MOOD_MAX_COLUMNS)
}

@Composable
fun BrowseExploreCategories(
    exploreState: ExploreUiState,
    onCategoryClick: (MoodGenre) -> Unit,
    onRetry: () -> Unit
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val columns = moodColumns(maxWidth)
        LazyColumn(
            contentPadding = PaddingValues(top = 12.dp, bottom = 160.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            item {
                Text(
                    text = "Browse Categories",
                    style = MaterialTheme.typography.headlineLarge.copy(
                        fontFamily = SectionHeadingFontFamily,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )
            }
            when (exploreState) {
                is ExploreUiState.Loading -> {
                    item { ExploreSkeletonRows(columns) }
                }
                is ExploreUiState.Error -> {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = exploreState.message,
                                color = Color.Gray,
                                style = MaterialTheme.typography.bodyLarge
                            )
                            Spacer(Modifier.height(16.dp))
                            Text(
                                text = "Retry",
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onRetry() }
                                    .padding(8.dp)
                            )
                        }
                    }
                }
                is ExploreUiState.Success -> {
                    val rows = exploreState.sections.flatMap { it.items }
                        .distinctBy { it.browseId to it.params }
                        .chunked(columns)
                    itemsIndexed(
                        items = rows,
                        key = { index, row -> row.firstOrNull()?.let { "${it.browseId}|${it.params}_$index" } ?: "row_$index" }
                    ) { _, row ->
                        MoodGenreRow(
                            row = row,
                            columns = columns,
                            onCategoryClick = onCategoryClick
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MoodGenreRow(
    row: List<MoodGenre>,
    columns: Int,
    onCategoryClick: (MoodGenre) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(MOOD_SPACING),
        modifier = modifier
            .padding(horizontal = 20.dp)
            .padding(bottom = MOOD_SPACING)
    ) {
        row.forEach { item ->
            MoodGenreCard(
                item = item,
                onClick = onCategoryClick,
                modifier = Modifier.weight(1f),
                enabled = enabled,
            )
        }
        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
    }
}

@Composable
private fun MoodGenreCard(
    item: MoodGenre,
    onClick: (MoodGenre) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val info = remember(item.title) { MoodCategoryCurator.curate(item) }

    Box(
        modifier = modifier
            .aspectRatio(MOOD_CARD_ASPECT)
            .clip(MOOD_CARD_SHAPE)
            .background(
                Brush.linearGradient(
                    colors = info.gradientColors,
                    start = Offset(0f, 0f),
                    end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
                )
            )
            .pressableScale(pressedScale = 0.96f, enabled = enabled, hapticsEnabled = false)
            .tapHapticClickable(enabled = enabled) { onClick(item.copy(title = info.title)) }
    ) {
        // Real pipeline album artwork at bottom-right (tilted badge, only if resolved from pipeline)
        if (!item.thumbnailUrl.isNullOrBlank()) {
            AsyncImage(
                model = item.thumbnailUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 10.dp, y = 8.dp)
                    .size(68.dp)
                    .graphicsLayer { rotationZ = -18f }
                    .shadow(elevation = 8.dp, shape = RoundedCornerShape(6.dp))
                    .clip(RoundedCornerShape(6.dp))
            )
        }

        // Clean bold Title at top-left
        Text(
            text = info.title,
            style = MaterialTheme.typography.titleMedium.copy(
                fontFamily = SectionHeadingFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                lineHeight = 20.sp,
                shadow = Shadow(
                    color = Color.Black.copy(alpha = 0.45f),
                    offset = Offset(0f, 1f),
                    blurRadius = 4f
                )
            ),
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 14.dp, top = 14.dp, end = 44.dp)
        )
    }
}

@Composable
private fun ExploreSkeletonRows(columns: Int) {
    Column(Modifier.padding(horizontal = 20.dp)) {
        repeat(6) { ExploreSkeletonRow(columns) }
    }
}

@Composable
private fun ExploreSkeletonRow(columns: Int, modifier: Modifier = Modifier) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(MOOD_SPACING),
        modifier = modifier.padding(bottom = MOOD_SPACING),
    ) {
        repeat(columns) {
            Box(
                modifier = Modifier.weight(1f).aspectRatio(MOOD_CARD_ASPECT)
                    .clip(MOOD_CARD_SHAPE).background(Color.White.copy(alpha = 0.06f)),
            )
        }
    }
}

@Composable
fun SearchHistoryItemRow(
    result: SearchResult,
    isPlaying: Boolean,
    onTrackClick: (SearchResult) -> Unit,
    onRemoveItem: (SearchResult) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onTrackClick(result) }
            .padding(horizontal = 20.dp, vertical = 6.dp),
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
            AsyncImage(
                model = remember(result.thumbnailUrl) { ArtworkUtils.buildFastThumbnailModel(context, result.thumbnailUrl, 160) },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = result.title,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontWeight = FontWeight.SemiBold,
                    color = if (isPlaying) MaterialTheme.colorScheme.primary else Color.White
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Song • ${result.uploader}",
                style = MaterialTheme.typography.bodyMedium.copy(color = Color.Gray),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = "Remove",
            tint = Color.Gray,
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .clickable { onRemoveItem(result) }
                .padding(4.dp)
        )
    }
}

@Composable
fun SearchHistoryList(
    historyItems: List<SearchResult>,
    currentlyPlayingId: String?,
    onTrackClick: (SearchResult) -> Unit,
    onRemoveItem: (SearchResult) -> Unit
) {
    Column {
        Text(
            text = "Recents",
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold),
            color = Color.White,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
        )
        
        if (historyItems.isEmpty()) {
            Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                Text("No recent searches", style = MaterialTheme.typography.bodyMedium, color = Color.Gray)
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 120.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                itemsIndexed(
                    historyItems,
                    key = { index, item -> "${item.videoId}_$index" }
                ) { _, result ->
                    val isPlaying = result.videoId == currentlyPlayingId
                    SearchHistoryItemRow(
                        result = result,
                        isPlaying = isPlaying,
                        onTrackClick = onTrackClick,
                        onRemoveItem = onRemoveItem
                    )
                }
            }
        }
    }
}

@Composable
fun HorizontalShelf(
    title: String,
    results: List<SearchResult>,
    isCircular: Boolean,
    onTrackClick: (SearchResult) -> Unit
) {
    if (results.isEmpty()) return

    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp
            ),
            color = Color.White,
            modifier = Modifier.padding(start = 20.dp, bottom = 12.dp)
        )
        
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            items(results) { result ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .width(if (isCircular) 100.dp else 120.dp)
                        .pressableScale(hapticsEnabled = false)
                        .tapHapticClickable { onTrackClick(result) }
                ) {
                    AsyncImage(
                        model = result.thumbnailUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(if (isCircular) 100.dp else 120.dp)
                            .clip(if (isCircular) CircleShape else RoundedCornerShape(12.dp))
                            .background(Color(0xFF1E212A))
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = result.title,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = Color(0xFFE2E8F0),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!isCircular) {
                        Text(
                            text = result.uploader,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF94A3B8),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun VoiceSearchFeedbackBanner(
    message: String,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xFF161824).copy(alpha = 0.95f))
            .border(
                width = 1.dp,
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        Color(0xFFF43F5E).copy(alpha = 0.6f),
                        Color(0xFFFB7185).copy(alpha = 0.25f),
                        Color(0xFFF43F5E).copy(alpha = 0.4f)
                    )
                ),
                shape = RoundedCornerShape(20.dp)
            )
            .clickable { onRetry() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(Color(0xFFF43F5E).copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Mic,
                contentDescription = null,
                tint = Color(0xFFFB7185),
                modifier = Modifier.size(17.dp)
            )
        }

        Spacer(modifier = Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp
                ),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "Tap to speak again",
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Normal
                ),
                color = Color(0xFF94A3B8)
            )
        }

        Spacer(modifier = Modifier.width(8.dp))

        // "Try again" action chip
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFFF43F5E).copy(alpha = 0.22f))
                .clickable { onRetry() }
                .padding(horizontal = 10.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "Try again",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                ),
                color = Color(0xFFFF859B)
            )
        }

        Spacer(modifier = Modifier.width(6.dp))

        // Dismiss cross icon
        Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = "Dismiss",
            tint = Color(0xFF64748B),
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .clickable { onDismiss() }
                .padding(4.dp)
        )
    }
}

private val PlayingAccent = Color(0xFF6E6963)

@Composable
fun SearchPlayingBars(modifier: Modifier = Modifier) {
    val isCovered = com.varun.obsidian.features.player.LocalFullPlayerCoveredState.current?.value
        ?: com.varun.obsidian.features.player.LocalFullPlayerCovered.current
    val heightStates = if (!isCovered) {
        val transition = rememberInfiniteTransition(label = "search_playing_bars")
        listOf(0.38f, 0.78f, 0.52f).mapIndexed { index, minimum ->
            transition.animateFloat(
                initialValue = minimum,
                targetValue = 1f - (index * 0.12f),
                animationSpec = infiniteRepeatable(
                    animation = keyframes {
                        durationMillis = 520 + index * 130
                        minimum at 0
                        1f at (260 + index * 50)
                        minimum at durationMillis
                    },
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "search bar height $index",
            )
        }
    } else {
        null
    }
    Box(
        modifier = modifier
            .size(24.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(Color.Black.copy(alpha = 0.52f)),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.height(14.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            for (index in 0 until 3) {
                val fallback = if (index == 0) 0.38f else if (index == 1) 0.78f else 0.52f
                Box(
                    Modifier
                        .width(3.dp)
                        .height(14.dp)
                        .graphicsLayer {
                            transformOrigin = TransformOrigin(0.5f, 1f)
                            scaleY = (heightStates?.getOrNull(index)?.value ?: fallback).coerceIn(0.1f, 1f)
                        }
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White),
                )
            }
        }
    }
}

@Composable
private fun SuggestionRow(
    term: String,
    isQueryAction: Boolean,
    onFill: (() -> Unit)?,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 20.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = Color(0xFF94A3B8),
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(16.dp))
        Text(
            text = if (isQueryAction) "Search \"$term\"" else term,
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (onFill != null) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onFill),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.NorthWest,
                    contentDescription = "Fill suggestion",
                    tint = Color(0xFF94A3B8),
                    modifier = Modifier.size(18.dp),
                )
            }
        } else {
            Spacer(Modifier.size(40.dp))
        }
    }
}

@Composable
private fun TypeaheadSongRow(
    song: SearchResult,
    onClick: () -> Unit,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
    trackActionViewModel: TrackActionViewModel = hiltViewModel()
) {
    SwipeToQueueContainer(
        onSwipeToQueue = { trackActionViewModel.addToQueue(song) },
        surfaceColor = Color(0xFF000000)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF000000))
                .clickable(onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(52.dp)) {
                val context = LocalContext.current
                AsyncImage(
                    model = remember(song.thumbnailUrl) {
                        ArtworkUtils.buildFastThumbnailModel(context, song.thumbnailUrl, 160)
                    },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF1E212A)),
                )
                if (isCurrent && isPlaying) {
                    SearchPlayingBars(Modifier.align(Alignment.Center))
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isCurrent) PlayingAccent else Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                val viewsPart = if (song.views > 0L) " • ${TrackNormalizer.formatViews(song.views)}" else ""
                val displaySubtitle = if (song.uploader.isNotBlank()) "Song • ${song.uploader}$viewsPart" else "Song$viewsPart"
                Text(
                    text = displaySubtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFF94A3B8),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            TrackActionRow(
                track = song,
                iconSize = 18.dp,
                showLikeButton = true
            )
        }
    }
}

@Composable
private fun TypeaheadBrowseRow(
    item: SearchResult,
    isCircle: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = item.thumbnailUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(52.dp)
                .clip(if (isCircle) CircleShape else RoundedCornerShape(8.dp))
                .background(Color(0xFF1E212A)),
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = item.uploader.ifBlank { item.type.replaceFirstChar { it.uppercase() } },
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFF94A3B8),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
