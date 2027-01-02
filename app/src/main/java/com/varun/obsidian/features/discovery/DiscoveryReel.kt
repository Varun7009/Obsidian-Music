package com.varun.obsidian.features.discovery

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.zIndex
import androidx.compose.material.icons.rounded.Check
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.varun.obsidian.core.utils.ArtworkUtils
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.border
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.hilt.navigation.compose.hiltViewModel
import com.varun.obsidian.core.data.repository.PlaylistRepository
import com.varun.obsidian.features.player.PlayerActionViewModel
import kotlinx.coroutines.launch
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.varun.obsidian.core.artwork.MotionArtistArtRepository
import com.varun.obsidian.features.artist.ArtistCanvasPlayer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.varun.obsidian.core.components.LikeButton
import com.varun.obsidian.core.ui.backdropSource
import com.varun.obsidian.core.ui.optimizedHazeEffect
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import com.varun.obsidian.core.components.ObsidianDialog
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.HourglassEmpty
import com.varun.obsidian.features.home.domain.model.HomeTrack
import com.varun.obsidian.theme.obsidian
import kotlin.math.abs

internal fun discoveryPullCommits(x: Float, y: Float, threshold: Float, isRtl: Boolean = false): Boolean {
    val inward = if (isRtl) x else -x
    return inward >= threshold && inward >= abs(y) * 1.55f
}

@Composable
internal fun DiscoveryEdgeHandle(modifier: Modifier = Modifier, onOpen: () -> Unit) {
    val open by rememberUpdatedState(onOpen)
    val colors = MaterialTheme.obsidian
    val isRtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp)
    Box(
        modifier.size(52.dp, 52.dp)
            .systemGestureExclusion()
            .semantics {
                contentDescription = "Discover music"
                role = Role.Button
                onClick("Open Discover") { open(); true }
            }
            .pointerInput(isRtl) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    var allowed = true
                    var dragging = false
                    var opened = false
                    val threshold = 34.dp.toPx()
                    do {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed) break
                        val delta = change.position - down.position
                        val inward = if (isRtl) delta.x else -delta.x
                        if (!dragging && delta.getDistance() > viewConfiguration.touchSlop) {
                            if (inward > 0f && inward > abs(delta.y) * 1.55f) dragging = true
                            else allowed = false
                        }
                        if (allowed && dragging) {
                            change.consume()
                            if (!opened && discoveryPullCommits(delta.x, delta.y, threshold, isRtl)) {
                                opened = true
                                open()
                            }
                        } else if (allowed && !change.pressed && delta.getDistance() <= viewConfiguration.touchSlop) {
                            change.consume()
                            open()
                        }
                    } while (change.pressed)
                }
            },
        contentAlignment = Alignment.CenterEnd,
    ) {
        Box(
            Modifier.size(37.dp, 46.dp).clip(shape)
                .background(colors.bgSurfaceElevated)
                .border(1.dp, colors.textTertiary.copy(alpha = 0.32f), shape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                null,
                tint = colors.textPrimary,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
internal fun DiscoveryReel(
    viewModel: DiscoveryViewModel,
    reducedEffects: Boolean,
    onArtistOpen: (String) -> Unit,
    onPlayFull: (HomeTrack) -> Unit,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val downloadActions: PlayerActionViewModel = hiltViewModel()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle(initialValue = emptyList())
    val downloadFolders by downloadActions.downloadFolders.collectAsStateWithLifecycle()
    var moreTrack by remember { mutableStateOf<HomeTrack?>(null) }
    var downloadTrack by remember { mutableStateOf<HomeTrack?>(null) }
    var creating by remember { mutableStateOf(false) }
    var draftName by remember { mutableStateOf("") }
    var artistBusy by remember { mutableStateOf(false) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val visibleTracks = state.tracks
    val pager = key(state.refreshGeneration) {
        val initial = remember { viewModel.initialPage() }
        rememberPagerState(initialPage = initial) { state.tracks.size }
    }
    var pullFraction by remember { mutableFloatStateOf(0f) }
    val refreshing by rememberUpdatedState(state.loading && state.tracks.isEmpty())
    val atEnd = visibleTracks.isNotEmpty() && pager.settledPage >= visibleTracks.lastIndex
    var artistTrack by remember { mutableStateOf<HomeTrack?>(null) }
    var profileTrack by remember { mutableStateOf<HomeTrack?>(null) }
    var preferences by remember { mutableStateOf(false) }
    var timelineOpen by remember { mutableStateOf(false) }
    var storyOpen by remember { mutableStateOf(false) }
    var searchOpen by remember { mutableStateOf(false) }
    var searchPresent by remember { mutableStateOf(false) }
    val searchBackdrop = remember { HazeState() }
    var pendingJumpTrackId by remember { mutableStateOf<String?>(null) }
    var rootTopY by remember { mutableFloatStateOf(0f) }
    var bottomTitleTopY by remember { mutableFloatStateOf(0f) }
    var message by remember { mutableStateOf<String?>(null) }
    val searchState by viewModel.searchState.collectAsStateWithLifecycle()
    val clipSeconds by viewModel.clipSeconds.collectAsStateWithLifecycle()
    fun closeSearch() {
        searchOpen = false
    }
    fun star(name: String, track: HomeTrack) {
        artistBusy = true
        viewModel.toggleArtist(name, track) { updated ->
            artistBusy = false
            if (!updated) message = "Couldn't update favorites for this artist."
        }
    }
    val latestDecks by rememberUpdatedState(state)
    var playlistTrack by remember { mutableStateOf<HomeTrack?>(null) }
    val showMotionArtwork by viewModel.motionArtworkEnabled.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val backdrop = remember { HazeState() }
    val settledTrack = visibleTracks.getOrNull(pager.settledPage)
    val photos = remember(settledTrack?.videoId) { mutableStateMapOf<String, ArtistPortrait>() }
    val actionPanelOpen = profileTrack != null || preferences || timelineOpen || storyOpen || searchPresent || artistTrack != null || playlistTrack != null || moreTrack != null || downloadTrack != null
    val pausePreview = profileTrack != null || searchPresent || pendingJumpTrackId != null || artistTrack != null || playlistTrack != null || moreTrack != null || downloadTrack != null
    val latestPanelOpen by rememberUpdatedState(actionPanelOpen)
    val nextTrack = visibleTracks.getOrNull(pager.settledPage + 1)
    val preview = rememberDiscoveryTransport(settledTrack, nextTrack, pager.isScrollInProgress, pausePreview, viewModel)
    LaunchedEffect(visibleTracks, pendingJumpTrackId, state.refreshGeneration, state.loading) {
        val targetId = pendingJumpTrackId ?: return@LaunchedEffect
        val idx = visibleTracks.indexOfFirst { it.videoId == targetId }
        if (idx >= 0) {
            pager.scrollToPage(idx)
            pendingJumpTrackId = null
        } else if (viewModel.state.value.tracks.none { it.videoId == targetId }) {
            pendingJumpTrackId = null
        }
    }
    LaunchedEffect(settledTrack?.videoId, pager.isScrollInProgress, lifecycleState, profileTrack, artistTrack, preview.playing, preview.failed) {
        val track = settledTrack ?: return@LaunchedEffect
        if (pager.isScrollInProgress || !lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
        val expanded = profileTrack != null || artistTrack != null
        if (!expanded && !preview.playing && !preview.failed) return@LaunchedEffect
        if (!expanded) kotlinx.coroutines.delay(if (preview.lowBandwidth) 750 else 320)
        val names = viewModel.artistsFor(track)
        for (name in if (expanded) names else names.take(2)) {
            if (photos[name]?.thumbnail == null) launch {
                photos[name] = viewModel.resolvePortrait(track, name)
            }
        }
    }
    val useMotion = showMotionArtwork && !preview.lowBandwidth && !reducedEffects && !pager.isScrollInProgress && !actionPanelOpen &&
        lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val artworkUrl by produceState<Pair<String, String>?>(null, settledTrack?.videoId, useMotion) {
        value = null
        val track = settledTrack ?: return@produceState
        if (useMotion && track.artist.isNotBlank() && track.title.isNotBlank()) {
            kotlinx.coroutines.delay(300)
            value = MotionArtistArtRepository.motionArtworkFor(track.artist, track.title)?.let { track.videoId to it }
        }
    }
    LaunchedEffect(settledTrack?.videoId, pager.isScrollInProgress, pager) {
        if (!pager.isScrollInProgress && settledTrack != null) {
            viewModel.cardSettled(settledTrack, pager.settledPage)
        }
    }
    LaunchedEffect(pager.settledPage, visibleTracks.size, state.loading, pager.isScrollInProgress) {
        if (!pager.isScrollInProgress && !state.loading) viewModel.approachEnd(pager.settledPage)
    }
    var failures by remember(pager) { mutableIntStateOf(0) }
    var lastAutoSkippedFrom by remember(pager) { mutableStateOf<String?>(null) }
    LaunchedEffect(settledTrack?.videoId) {
        val id = settledTrack?.videoId
        if (id != null && id != lastAutoSkippedFrom) {
            failures = 0
        }
        lastAutoSkippedFrom = null
    }
    LaunchedEffect(preview.failed, preview.playing, nextTrack?.videoId, actionPanelOpen, pager.isScrollInProgress, lifecycleState) {
        if (preview.playing) failures = 0
        if (preview.failed && nextTrack != null && !actionPanelOpen && !pager.isScrollInProgress &&
            failures < 2 && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) {
            kotlinx.coroutines.delay(1000)
            failures++
            lastAutoSkippedFrom = nextTrack.videoId
            pager.scrollToPage(pager.settledPage + 1)
        }
    }
    DisposableEffect(viewModel) {
        viewModel.resume()
        onDispose { viewModel.close() }
    }
    Dialog(
        onDismissRequest = {
            when {
                searchPresent -> closeSearch()
                storyOpen -> storyOpen = false
                timelineOpen -> timelineOpen = false
                preferences -> preferences = false
                else -> onClose()
            }
        },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0xFF0C0D13))
                .onGloballyPositioned { rootTopY = it.boundsInRoot().top }
        ) {
            // Sample the entire reel for search, including controls. The individual
            // glass buttons keep their own artwork source to avoid a feedback loop.
            val reelSource = if (searchPresent && !reducedEffects) Modifier.backdropSource(searchBackdrop) else Modifier
            Box(Modifier.fillMaxSize().then(reelSource)) {
                if (visibleTracks.isNotEmpty()) {
                    key(state.refreshGeneration) {
                        val tracksForPager = { latestDecks.tracks }
                        VerticalPager(
                            state = pager,
                            userScrollEnabled = !actionPanelOpen,
                            modifier = Modifier.fillMaxSize().pointerInput(pager) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                    val startAtTop = !latestPanelOpen && pager.settledPage == 0 && pager.currentPage == 0 &&
                                        abs(pager.currentPageOffsetFraction) < 0.02f && !pager.isScrollInProgress && !refreshing &&
                                        down.position.x < size.width - 75.dp.toPx() && down.position.y < size.height * 0.76f &&
                                        down.position.y > 56.dp.toPx()
                                    val pull = DiscoverRefreshGesture(startAtTop, viewConfiguration.touchSlop, 72.dp.toPx())
                                    try {
                                        while (true) {
                                            val changes = awaitPointerEvent(PointerEventPass.Initial).changes
                                            if (changes.count { it.pressed } > 1) break
                                            val change = changes.firstOrNull { it.id == down.id } ?: break
                                            val delta = change.position - down.position
                                            pull.move(delta.x, delta.y)
                                            pullFraction = pull.fraction
                                            if (!change.pressed) {
                                                if (pull.finish(pager.settledPage == 0 && pager.currentPage == 0, change.uptimeMillis - down.uptimeMillis) && !refreshing) {
                                                    viewModel.load(replace = true)
                                                }
                                                break
                                            }
                                        }
                                    } finally {
                                        pullFraction = 0f
                                    }
                                }
                            },
                            key = { discoverPageKey(tracksForPager(), it) },
                        ) { index ->
                            val track = tracksForPager().getOrNull(index) ?: return@VerticalPager
                            val artists = remember(track) { viewModel.artistsFor(track) }
                            DiscoveryCard(
                                track = track,
                                backdrop = if (pager.settledPage == index && !reducedEffects) backdrop else null,
                                reducedEffects = reducedEffects,
                                motionArtworkUrl = artworkUrl?.takeIf { useMotion && it.first == track.videoId }?.second,
                                previousEnabled = index > 0 && pager.settledPage == index && !pager.isScrollInProgress,
                                nextEnabled = index < visibleTracks.lastIndex && pager.settledPage == index && !pager.isScrollInProgress,
                                onPrevious = { scope.launch { if (reducedEffects) pager.scrollToPage(index - 1) else pager.animateScrollToPage(index - 1) } },
                                onNext = { scope.launch { if (reducedEffects) pager.scrollToPage(index + 1) else pager.animateScrollToPage(index + 1) } },
                                portraits = artists.take(5).map { name ->
                                    if (track.videoId == settledTrack?.videoId) photos[name] ?: viewModel.artistFor(track, name)
                                    else viewModel.artistFor(track, name)
                                },
                                artistStarred = artists.any { name -> playlists.any { PlaylistRepository.isArtistFavoritePlaylist(it, name) } },
                                artistEnabled = !artistBusy && track.artist.isNotBlank(),
                                onArtist = { profileTrack = track },
                                onStar = {
                                    if (artists.size > 1) artistTrack = track
                                    else artists.firstOrNull()?.let { star(it, track) }
                                },
                                preview = preview.takeIf { pager.settledPage == index },
                                onArtworkLike = { done -> viewModel.likeFromArtwork(track, done) },
                                onMore = { moreTrack = track },
                                onAdd = { playlistTrack = track },
                                onBottomTitleTopY = if (pager.settledPage == index) { y -> bottomTitleTopY = y } else null,
                            )
                        }
                    }
                } else {
                    Column(Modifier.align(Alignment.Center).padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (state.loading) {
                            DiscoverLoadingGlyph(reducedEffects, Modifier.size(26.dp))
                            Spacer(Modifier.height(12.dp))
                        }
                        Text(
                            if (state.loading) "Finding music…"
                            else if (state.failed) "Couldn't load Discover."
                            else if (state.following) "No new songs from favorite artists yet."
                            else "No new songs right now.",
                            color = Color.White, style = MaterialTheme.typography.titleMedium,
                        )
                        if (!state.loading) {
                            TextButton(onClick = { viewModel.load(replace = true) }) { Text("Refresh", color = Color.White) }
                        }
                    }
                }
            }
            DiscoverySearchTopBarAndOverlay(
                following = state.following,
                hasTracks = visibleTracks.isNotEmpty(),
                searchOpen = searchOpen,
                searchPresent = searchPresent,
                searchState = searchState,
                backdrop = if (reducedEffects) null else searchBackdrop,
                reducedEffects = reducedEffects,
                blurCutoffPx = (bottomTitleTopY - rootTopY).takeIf { bottomTitleTopY > rootTopY },
                onTitleClick = { scope.launch { pager.scrollToPage(0) } },
                onOpenSearch = {
                    searchPresent = true
                    searchOpen = true
                },
                onCloseSearch = { closeSearch() },
                onClosed = {
                    searchPresent = false
                    viewModel.clearSearch()
                },
                onOpenPreferences = { preferences = true },
                onQueryChange = viewModel::updateSearchQuery,
                onSubmitQuery = viewModel::submitSearchQuery,
                onSelectResult = { chosen ->
                    if (searchOpen) {
                        viewModel.insertAndSelectTrack(chosen, pager.settledPage.coerceAtLeast(0))
                        if (settledTrack?.videoId == chosen.videoId) preview.replay()
                        else pendingJumpTrackId = chosen.videoId
                        closeSearch()
                    }
                },
                onBackClick = onClose,
                onNotice = { notice -> message = notice },
            )
            if (!searchPresent && visibleTracks.isNotEmpty() && (pullFraction > 0f || (atEnd && (state.loading || state.noNewTracks || state.failed)))) {
                val note = when {
                    state.loading -> "Finding more music"
                    pullFraction >= 1f -> "Release to refresh"
                    pullFraction > 0f -> "Pull to refresh"
                    state.failed -> "Couldn't load more songs"
                    else -> "No new tracks right now"
                }
                Row(
                    modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 62.dp)
                        .clip(RoundedCornerShape(24.dp)).background(Color(0xE521202B)).padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.loading) DiscoverLoadingGlyph(reducedEffects, Modifier.size(16.dp))
                    Text(note, color = Color.White, style = MaterialTheme.typography.labelMedium)
                    if (!state.loading && atEnd && pullFraction == 0f) {
                        TextButton(onClick = { viewModel.load() }) { Text("Retry", color = Color.White) }
                    }
                }
            }
            if (preferences && !timelineOpen) {
                val weights by viewModel.topicWeights.collectAsStateWithLifecycle()
                DiscoveryPreferencesDarkOverlay(
                    track = settledTrack,
                    preview = preview,
                    clipSeconds = clipSeconds,
                    following = state.following,
                    weights = weights,
                    onOpenTimeline = { if (settledTrack != null) timelineOpen = true },
                    onSelectFollowing = { viewModel.setFollowing(it) },
                    onAdjustTopic = { topic, value -> viewModel.adjustTopic(topic, value) },
                    onDismiss = { preferences = false },
                )
            }
            if (timelineOpen && !storyOpen) {
                val activeTrack = settledTrack
                if (activeTrack != null) {
                    DiscoveryTimelinePopup(
                        track = activeTrack,
                        preview = preview,
                        clipSeconds = clipSeconds,
                        reducedEffects = reducedEffects,
                        onResetTimeline = preview.resetTimeline,
                        onOpenInstagramStory = {
                            viewModel.prefetchStoryLyrics(activeTrack)
                            storyOpen = true
                        },
                        onBack = { timelineOpen = false },
                    )
                } else {
                    LaunchedEffect(Unit) { timelineOpen = false }
                }
            }
            if (storyOpen) {
                val activeTrack = settledTrack
                if (activeTrack != null) {
                    DiscoveryStoryComposer(
                        track = activeTrack,
                        preview = preview,
                        clipSeconds = clipSeconds,
                        viewModel = viewModel,
                        reducedEffects = reducedEffects,
                        onBack = { storyOpen = false },
                        onMessage = { msg -> message = msg },
                    )
                } else {
                    LaunchedEffect(Unit) { storyOpen = false }
                }
            }
            // Drawn above Discovery overlays (preferences, timeline, Story Composer) so every alert is visible.
            message?.let { notice ->
                val isSavedGallery = notice.startsWith("Saved to Gallery", ignoreCase = true)
                LaunchedEffect(notice) {
                    kotlinx.coroutines.delay(if (isSavedGallery) 4500 else 3000)
                    message = null
                }
                if (isSavedGallery) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(20f)
                            .background(Color.Black.copy(alpha = 0.62f))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { message = null },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .padding(horizontal = 24.dp)
                                .clip(CircleShape)
                                .background(Color(0xF5191B23))
                                .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape)
                                .padding(horizontal = 26.dp, vertical = 15.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = Color(0xFF4ADE80),
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = notice,
                                color = Color.White,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                } else {
                    val isSuccess = notice.startsWith("Saved", ignoreCase = true) ||
                        notice.startsWith("Added", ignoreCase = true)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .zIndex(10f)
                            .statusBarsPadding()
                            .padding(top = 70.dp, start = 20.dp, end = 20.dp)
                            .clip(CircleShape)
                            .background(Color(0xF21A1C22))
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                    ) {
                        if (isSuccess) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = Color(0xFF4ADE80),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Text(
                            text = notice,
                            color = Color.White,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            profileTrack?.let { track ->
                ObsidianDialog(onDismissRequest = { profileTrack = null }, title = "Artists", showButtons = false) {
                    val ink = LocalContentColor.current
                    LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 340.dp)) {
                        items(viewModel.artistsFor(track), key = { it }) { name ->
                            val artist = photos[name] ?: viewModel.artistFor(track, name)
                            TextButton(onClick = {
                                preview.block()
                                profileTrack = null
                                onArtistOpen(artist.target)
                            }, modifier = Modifier.fillMaxWidth()) {
                                ArtistPhoto(artist)
                                Spacer(Modifier.width(12.dp))
                                Text(name, Modifier.weight(1f), color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    DiscoveryPill("Done") { profileTrack = null }
                }
            }
            artistTrack?.let { track ->
                ObsidianDialog(onDismissRequest = { artistTrack = null }, title = "Favorite artists", showButtons = false) {
                    LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 340.dp)) {
                        items(viewModel.artistsFor(track), key = { it }) { name ->
                            val selected = playlists.any { PlaylistRepository.isArtistFavoritePlaylist(it, name) }
                            TextButton(onClick = { star(name, track) }, enabled = !artistBusy, modifier = Modifier.fillMaxWidth()) {
                                ArtistPhoto(photos[name] ?: viewModel.artistFor(track, name))
                                Spacer(Modifier.width(12.dp))
                                Text(name, color = MaterialTheme.obsidian.textPrimary, modifier = Modifier.weight(1f))
                                Icon(if (selected) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                                    if (selected) "Unfavorite $name" else "Favorite $name", tint = MaterialTheme.obsidian.textPrimary)
                            }
                        }
                    }
                    DiscoveryPill("Done") { artistTrack = null }
                }
            }
            moreTrack?.let { track ->
                ObsidianDialog(
                    onDismissRequest = { moreTrack = null },
                    title = track.title,
                    showButtons = false,
                ) {
                    val ink = LocalContentColor.current
                    TextButton(
                        onClick = {
                            preview.block()
                            moreTrack = null
                            viewModel.positive(track)
                            onPlayFull(track)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Play full track", color = ink, modifier = Modifier.fillMaxWidth()) }
                    TextButton(
                        onClick = { moreTrack = null; downloadTrack = track },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Download", color = ink, modifier = Modifier.fillMaxWidth()) }
                    TextButton(onClick = { moreTrack = null; viewModel.positive(track) }, modifier = Modifier.fillMaxWidth()) {
                        Text("More like this", color = ink, modifier = Modifier.fillMaxWidth())
                    }
                    TextButton(onClick = {
                        moreTrack = null
                        val nextTargetId = visibleTracks.getOrNull(pager.settledPage + 1)?.videoId
                        viewModel.lessLike(track)
                        scope.launch {
                            kotlinx.coroutines.delay(150)
                            val targetIdx = nextTargetId?.let { id ->
                                latestDecks.tracks.indexOfFirst { it.videoId == id }
                            }?.takeIf { it >= 0 } ?: (pager.settledPage + 1)
                            if (targetIdx < pager.pageCount) pager.scrollToPage(targetIdx)
                        }
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text("Not interested", color = ink, modifier = Modifier.fillMaxWidth())
                    }
                    DiscoveryPill("Cancel") { moreTrack = null }
                }
            }
            downloadTrack?.let { track ->
                ObsidianDialog(onDismissRequest = { downloadTrack = null }, title = "Download to folder", showButtons = false) {
                    val ink = LocalContentColor.current
                    if (downloadFolders.isEmpty()) Text("Create a download folder in Library first.")
                    else LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 320.dp)) {
                        items(downloadFolders, key = { it.id }) { folder ->
                            TextButton(onClick = {
                                downloadTrack = null
                                downloadActions.startDownload(folder.id, track.videoId, track.title, track.artist, track.thumbnailUrl)
                                message = "Downloading to ${folder.name}…"
                            }, modifier = Modifier.fillMaxWidth()) {
                                Text(folder.name, color = ink, modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                    DiscoveryPill("Cancel") { downloadTrack = null }
                }
            }
            playlistTrack?.let { track ->
                val targets = playlists.filterNot { it.isDownloadFolder || it.isLikedSongs ||
                    com.varun.obsidian.features.library.isFavoriteArtistEntry(it) }
                fun closePicker() {
                    playlistTrack = null
                    creating = false
                    draftName = ""
                }
                ObsidianDialog(onDismissRequest = { closePicker() },
                    title = if (creating) "Create playlist" else "Add to playlist", showButtons = false) {
                    val ink = LocalContentColor.current
                    if (creating) {
                        OutlinedTextField(
                            value = draftName, onValueChange = { draftName = it.take(80) },
                            label = { Text("Playlist name") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                            colors = OutlinedTextFieldDefaults.colors(focusedTextColor = ink, unfocusedTextColor = ink,
                                focusedLabelColor = ink, unfocusedLabelColor = ink.copy(alpha = 0.75f),
                                focusedBorderColor = ink.copy(alpha = 0.65f), cursorColor = ink),
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            DiscoveryPill("Back", Modifier.weight(1f)) { creating = false }
                            DiscoveryPill("Create and add", Modifier.weight(1.5f), enabled = draftName.isNotBlank()) {
                                val name = draftName.trim()
                                closePicker()
                                viewModel.createAndAdd(name, track) { ok ->
                                    message = if (ok) "Added to $name." else "Couldn't add to that playlist."
                                }
                            }
                        }
                    } else {
                        TextButton(onClick = { draftName = ""; creating = true }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Rounded.Add, null, tint = ink)
                            Spacer(Modifier.width(10.dp))
                            Text("Create playlist", color = ink, modifier = Modifier.weight(1f))
                        }
                        LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 320.dp)) {
                            items(targets, key = { it.id }) { playlist ->
                                TextButton(onClick = {
                                    closePicker()
                                    viewModel.addToPlaylist(playlist.id, track) { added ->
                                        message = if (added) "Added to ${playlist.name}." else "Already added or unavailable."
                                    }
                                }, modifier = Modifier.fillMaxWidth()) {
                                    Text(playlist.name, color = ink, modifier = Modifier.fillMaxWidth(),
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        DiscoveryPill("Cancel") { closePicker() }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscoveryPill(
    label: String, modifier: Modifier = Modifier.fillMaxWidth(), enabled: Boolean = true, onClick: () -> Unit,
) {
    val ink = LocalContentColor.current
    Button(onClick = onClick, enabled = enabled, shape = CircleShape,
        modifier = modifier.padding(top = 10.dp).heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color(0x55898991), contentColor = ink,
            disabledContainerColor = Color(0x33898991), disabledContentColor = ink.copy(alpha = 0.42f),
        )) { Text(label, style = MaterialTheme.typography.labelLarge) }
}

@Composable
private fun discoveryGlass(backdrop: HazeState?): Modifier {
    val style = remember {
        HazeStyle(backgroundColor = Color.Transparent, blurRadius = 20.dp, noiseFactor = 0f,
            tints = listOf(HazeTint(Color.White.copy(alpha = 0.07f))),
            fallbackTint = HazeTint(Color(0x55777883)))
    }
    return Modifier.size(48.dp).clip(CircleShape)
        .then(if (backdrop == null) Modifier else Modifier.optimizedHazeEffect(backdrop, style))
        .background(Color.White.copy(alpha = if (backdrop == null) 0.18f else 0.12f), CircleShape)
        .border(0.75.dp, Color.White.copy(alpha = 0.2f), CircleShape)
}

@Composable
private fun DiscoverLoadingGlyph(reducedEffects: Boolean, modifier: Modifier = Modifier) {
    if (reducedEffects) {
        Icon(Icons.Rounded.HourglassEmpty, "Loading", modifier = modifier, tint = Color(0xFFE8E7F1))
    } else {
        CircularProgressIndicator(modifier = modifier, color = Color(0xFFE8E7F1),
            trackColor = Color(0xFF3B3849), strokeWidth = 2.dp)
    }
}

@Composable
private fun ArtistPhoto(artist: ArtistPortrait, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val image = remember(context, artist.thumbnail) {
        ArtworkUtils.buildFastThumbnailModel(context, artist.thumbnail, sizePx = 88)
    }
    Box(modifier.size(36.dp).shadow(3.dp, CircleShape).clip(CircleShape)
        .background(Color(0xFF45454E)).border(1.dp, Color.White.copy(alpha = 0.42f), CircleShape),
        contentAlignment = Alignment.Center) {
        Text(artist.name.take(1).uppercase(), color = Color.White, fontSize = 14.sp)
        if (image != null) AsyncImage(model = image, contentDescription = null,
            contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

@Composable
private fun ArtistStack(artists: List<ArtistPortrait>, onOpen: () -> Unit) {
    val step = if (artists.size <= 3) 18 else 13
    val width = 48 + (artists.size - 1).coerceAtLeast(0) * step
    Box(Modifier.size(width.dp, 48.dp).clip(CircleShape)
        .clickable(role = Role.Button, onClick = onOpen)
        .semantics { contentDescription = "View artists " + artists.joinToString { it.name } },
        contentAlignment = Alignment.CenterStart) {
        artists.forEachIndexed { index, artist ->
            ArtistPhoto(artist, Modifier.offset(x = (6 + index * step).dp).zIndex(-index.toFloat()))
        }
    }
}

@Composable
private fun DiscoveryCard(
    portraits: List<ArtistPortrait>,
    track: HomeTrack, backdrop: HazeState?, reducedEffects: Boolean, motionArtworkUrl: String?, previousEnabled: Boolean, nextEnabled: Boolean,
    onPrevious: () -> Unit, onNext: () -> Unit, artistStarred: Boolean, artistEnabled: Boolean,
    onArtist: () -> Unit, onStar: () -> Unit, preview: DiscoveryTransport?, onMore: () -> Unit, onAdd: () -> Unit,
    onArtworkLike: ((Boolean) -> Unit) -> Unit,
    onBottomTitleTopY: ((Float) -> Unit)? = null,
) {
    var confirmedLikes by remember(track.videoId) { mutableIntStateOf(0) }
    var tapPosition by remember(track.videoId) { mutableStateOf<Offset?>(null) }
    val heartAlpha = remember(track.videoId) { Animatable(0f) }
    val heartScale = remember(track.videoId) { Animatable(1f) }
    val transport by rememberUpdatedState(preview)
    val like by rememberUpdatedState(onArtworkLike)
    val view = androidx.compose.ui.platform.LocalView.current
    val triggerLike: (Offset?) -> Unit = { position ->
        like { success ->
            if (success) {
                tapPosition = position
                confirmedLikes++
                com.varun.obsidian.core.components.ObsidianHaptics.perform(
                    view,
                    com.varun.obsidian.core.components.HapticProfile.CONFIRM,
                )
            }
        }
    }
    LaunchedEffect(confirmedLikes, reducedEffects) {
        if (confirmedLikes == 0) return@LaunchedEffect
        heartAlpha.snapTo(1f)
        if (reducedEffects) {
            heartScale.snapTo(1f)
            kotlinx.coroutines.delay(260)
            heartAlpha.snapTo(0f)
        } else {
            heartScale.snapTo(0.62f)
            heartScale.animateTo(1.20f, tween(125, easing = FastOutSlowInEasing))
            heartScale.animateTo(1f, tween(160, easing = FastOutSlowInEasing))
            kotlinx.coroutines.delay(150)
            heartAlpha.animateTo(0f, tween(230))
        }
    }
    BoxWithConstraints(
        Modifier.fillMaxSize().semantics {
            customActions = listOf(CustomAccessibilityAction("Like track") { triggerLike(null); true })
        }.pointerInput(track.videoId) {
            detectTapGestures(
                onTap = { transport?.takeIf { it.available }?.toggle?.invoke() },
                onDoubleTap = { triggerLike(it) },
            )
        }
    ) {
        val artworkSize = minOf(maxWidth * 0.78f, maxHeight * 0.55f, 420.dp)
        val action = discoveryGlass(backdrop)
        val context = LocalContext.current
        // Keep buttons outside the sampled layer to prevent recursive blur and feedback.
        val hdArtwork = remember(track.thumbnailUrl) {
            ArtworkUtils.getUltraArtworkUrl(track.thumbnailUrl)?.takeIf { it.isNotBlank() } ?: track.thumbnailUrl
        }
        val blurBgArtwork = remember(context, track.thumbnailUrl) {
            ArtworkUtils.buildFastThumbnailModel(context, track.thumbnailUrl, sizePx = 220)
        }
        Box(Modifier.fillMaxSize().then(if (backdrop == null) Modifier else Modifier.backdropSource(backdrop))) {
            if (blurBgArtwork != null || hdArtwork.isNotBlank()) {
                AsyncImage(
                    model = blurBgArtwork ?: hdArtwork, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().then(if (reducedEffects) Modifier else Modifier.blur(28.dp)),
                )
            }
            Box(
                Modifier.fillMaxSize().background(Brush.verticalGradient(
                    0f to Color(0xD80B0B11), 0.36f to Color(0x660B0B11),
                    0.58f to Color(0x880B0B11), 1f to Color(0xFF0B0B11),
                ))
            )
            Box(
                Modifier.align(Alignment.Center).offset(y = (-28).dp).size(artworkSize),
                contentAlignment = Alignment.Center,
            ) {
            AsyncImage(
                model = hdArtwork, contentDescription = null, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
                    .clip(RoundedCornerShape(20.dp)).background(Color(0xFF1E1E28))
                    .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(20.dp)),
            )
            if (motionArtworkUrl != null) {
                ArtistCanvasPlayer(
                    videoUrl = motionArtworkUrl,
                    isPlaying = preview?.playing == true,
                    modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(20.dp)),
                )
            }
            }
        }
        val halfIcon = 60.dp
        val tapDp = with(androidx.compose.ui.platform.LocalDensity.current) {
            tapPosition?.let { it.x.toDp() to it.y.toDp() }
        }
        val heartPlacement = if (tapDp == null) Modifier.align(Alignment.Center)
        else Modifier.offset(
            x = (tapDp.first - halfIcon).coerceIn(0.dp, (maxWidth - halfIcon * 2).coerceAtLeast(0.dp)),
            y = (tapDp.second - halfIcon).coerceIn(0.dp, (maxHeight - halfIcon * 2).coerceAtLeast(0.dp)),
        )
        Icon(
            Icons.Rounded.Favorite, null, tint = Color(0xFFFF6E9F),
            modifier = heartPlacement.size(halfIcon * 2).graphicsLayer {
                alpha = heartAlpha.value
                scaleX = heartScale.value
                scaleY = heartScale.value
            }.padding(17.dp)
        )
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 12.dp, bottom = 22.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Column(
                Modifier
                    .weight(1f)
                    .padding(end = 12.dp)
                    .then(
                        if (onBottomTitleTopY != null) {
                            Modifier.onGloballyPositioned { onBottomTitleTopY(it.boundsInRoot().top) }
                        } else Modifier
                    ),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(track.title, style = MaterialTheme.typography.headlineSmall, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (portraits.isNotEmpty()) ArtistStack(portraits, onArtist)
                    Text(track.artist, Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialTheme.typography.bodyLarge,
                        color = Color(0xFFE4E1EA), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    IconButton(onClick = onStar, enabled = artistEnabled, modifier = Modifier.size(48.dp)) {
                        Icon(if (artistStarred) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                            if (discoveryArtists(track.artist).size > 1) "Choose favorite artists" else if (artistStarred) "Remove favorite artist" else "Favorite artist", tint = Color.White)
                    }
                }
                if (preview != null) DiscoveryProgress(preview)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LikeButton(track.asDiscoveryResult(), modifier = action, unlikedColor = Color.White, likedColor = Color(0xFFFF7893))
                IconButton(onClick = onNext, enabled = nextEnabled, modifier = action) {
                    Icon(Icons.Rounded.KeyboardArrowDown, "Next recommendation", tint = if (nextEnabled) Color.White else Color(0xFFAAAAB5))
                }
                IconButton(onClick = { preview?.toggle?.invoke() }, enabled = preview?.available == true, modifier = action) {
                    val playing = preview?.playing == true
                    if (preview?.buffering == true) DiscoverLoadingGlyph(reducedEffects, Modifier.size(18.dp))
                    else Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        when {
                            playing -> "Pause preview"
                            preview?.available == true -> "Play preview"
                            else -> "No preview available for this track"
                        }, tint = if (preview?.available == true) Color.White else Color(0xFFAAAAB5))
                }
                IconButton(onClick = onPrevious, enabled = previousEnabled, modifier = action) {
                    Icon(Icons.Rounded.KeyboardArrowUp, "Previous recommendation", tint = if (previousEnabled) Color.White else Color(0xFFAAAAB5))
                }
                IconButton(onClick = onAdd, modifier = action) {
                    Icon(Icons.Rounded.Add, "Add to playlist", tint = Color.White)
                }
                IconButton(onClick = onMore, modifier = action) {
                    Icon(Icons.Rounded.MoreVert, "More track options", tint = Color.White)
                }
            }
        }
    }
}

@Composable
private fun DiscoveryProgress(preview: DiscoveryTransport) {
    val totalMs = preview.clipDurationMs.coerceAtLeast(1_000L)
    val totalSec = totalMs / 1_000L
    val seconds by remember(preview.position) { derivedStateOf { preview.position.longValue / 1_000L } }
    val timer = formatDiscoveryClock(seconds.coerceAtMost(totalSec) * 1_000L) + " / " + formatDiscoveryClock(totalSec * 1_000L)
    Text(when {
        preview.failed -> "Audio unavailable · Tap play to retry"
        preview.buffering -> "$timer · Loading"
        else -> timer
    }, style = MaterialTheme.typography.labelMedium, color = Color(0xFFD1D0DC))
    LinearProgressIndicator(
        progress = { (preview.position.longValue / totalMs.toFloat()).coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth().height(2.dp),
        color = Color.White, trackColor = Color.White.copy(alpha = 0.22f),
    )
}
