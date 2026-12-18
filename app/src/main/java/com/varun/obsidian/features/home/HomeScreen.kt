package com.varun.obsidian.features.home

import com.varun.obsidian.core.ui.backdropSource
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.LocalConfiguration
import com.varun.obsidian.core.utils.landscapeSafeHorizontalPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.pullrefresh.pullRefresh
import androidx.compose.material.pullrefresh.rememberPullRefreshState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.varun.obsidian.R
import com.varun.obsidian.theme.SectionHeadingFontFamily
import com.varun.obsidian.core.components.FluidPullRefreshIndicator
import com.varun.obsidian.core.components.PulseLoader
import com.varun.obsidian.core.components.TrackActionRow
import com.varun.obsidian.core.components.elasticListOverscrollItem
import com.varun.obsidian.core.components.obsidianClickable
import com.varun.obsidian.core.components.pressableScale
import com.varun.obsidian.core.components.tapHapticClickable
import com.varun.obsidian.core.components.rememberElasticListOverscroll
import com.varun.obsidian.core.components.shimmer
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.notifications.NotificationManager
import com.varun.obsidian.core.utils.ArtworkUtils
import com.varun.obsidian.core.utils.animatedStatusBarsPadding
import com.varun.obsidian.features.auth.YouTubeLoginDialog
import com.varun.obsidian.features.home.domain.model.HomeShelf
import com.varun.obsidian.features.home.domain.model.HomeTrack
import com.varun.obsidian.features.supporters.SupportDeveloperHostOverlay
import com.varun.obsidian.features.supporters.SupportDeveloperPillButton
import androidx.core.content.res.ResourcesCompat
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.launch

private data class HalftoneDot(
    val x: Float,
    val y: Float,
    val baseRadius: Float,
    val baseAlpha: Float,
    val phase: Float,
    val tier: Int
)

private val halftoneDotsCache = ConcurrentHashMap<String, Pair<List<HalftoneDot>, Pair<androidx.compose.ui.unit.Dp, androidx.compose.ui.unit.Dp>>>()

private fun computeHalftoneDots(
    fontSizePx: Float,
    dotSpacingPx: Float,
    typeface: Typeface,
    letterSpacingEm: Float,
    density: androidx.compose.ui.unit.Density,
    midDotRadius: Float,
    maxDotRadius: Float,
    minDotRadius: Float
): Pair<List<HalftoneDot>, Pair<androidx.compose.ui.unit.Dp, androidx.compose.ui.unit.Dp>> {
    val paint = AndroidPaint().apply {
        isAntiAlias = true
        textSize = fontSizePx
        this.typeface = typeface
        letterSpacing = letterSpacingEm
        color = android.graphics.Color.WHITE
    }
    val text = "OBSIDIAN"
    val bounds = android.graphics.Rect()
    paint.getTextBounds(text, 0, text.length, bounds)

    val textWidth = paint.measureText(text)
    val textHeight = bounds.height().toFloat()

    // Symmetrical padding for perfect vertical and horizontal centering
    val padX = with(density) { 6.dp.toPx() }
    val padY = with(density) { 4.dp.toPx() }
    val bitmapW = (textWidth + padX * 2).toInt().coerceAtLeast(10)
    val bitmapH = (textHeight + padY * 2).toInt().coerceAtLeast(10)

    val bitmap = Bitmap.createBitmap(bitmapW, bitmapH, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bitmap)
    canvas.drawText(text, padX - bounds.left, -bounds.top.toFloat() + padY, paint)

    val maxCheck = with(density) { 2.6.dp.toPx() }.toInt().coerceIn(4, 9)
    val list = ArrayList<HalftoneDot>()

    var x = dotSpacingPx / 2f
    while (x < bitmapW) {
        var y = dotSpacingPx / 2f
        while (y < bitmapH) {
            val ix = x.toInt().coerceIn(0, bitmapW - 1)
            val iy = y.toInt().coerceIn(0, bitmapH - 1)
            val pixel = bitmap.getPixel(ix, iy)
            val alpha = (pixel ushr 24) and 0xFF

            if (alpha >= 45) {
                // Compute distance to stroke boundary for smooth multi-tier particle sizing
                var minSq = (maxCheck * maxCheck).toFloat()
                for (dy in -maxCheck..maxCheck) {
                    val py = (iy + dy).coerceIn(0, bitmapH - 1)
                    for (dx in -maxCheck..maxCheck) {
                        val px = (ix + dx).coerceIn(0, bitmapW - 1)
                        val sampleA = (bitmap.getPixel(px, py) ushr 24) and 0xFF
                        if (sampleA < 35) {
                            val dSq = (dx * dx + dy * dy).toFloat()
                            if (dSq < minSq) minSq = dSq
                        }
                    }
                }
                val dist = kotlin.math.sqrt(minSq)
                val normDist = (dist / maxCheck).coerceIn(0f, 1f)

                // Three depth tiers: core luminous dots, mid body dots, feathering edge dots
                val (tier, baseR, baseA) = when {
                    normDist >= 0.58f -> {
                        val w = ((normDist - 0.58f) / 0.42f).coerceIn(0f, 1f)
                        Triple(2, midDotRadius + (maxDotRadius - midDotRadius) * w, 0.95f + 0.05f * w)
                    }
                    normDist >= 0.22f -> {
                        val w = ((normDist - 0.22f) / 0.36f).coerceIn(0f, 1f)
                        Triple(1, minDotRadius + (midDotRadius - minDotRadius) * w, 0.72f + 0.23f * w)
                    }
                    else -> {
                        val w = (normDist / 0.22f).coerceIn(0f, 1f)
                        Triple(0, minDotRadius * (0.80f + 0.20f * w), 0.42f + 0.30f * w)
                    }
                }

                // Unique spatial phase for harmonic micro-twinkle
                val phase = (x * 0.035f) + (y * 0.058f) + (tier * 0.8f)
                list.add(HalftoneDot(x, y, baseR, baseA, phase, tier))
            }
            y += dotSpacingPx
        }
        x += dotSpacingPx
    }
    bitmap.recycle()
    return Pair(list, with(density) { Pair(bitmapW.toDp(), bitmapH.toDp()) })
}

@Composable
fun DottedObsidianWordmark(
    modifier: Modifier = Modifier,
    fontSizeSp: Float = 29f,
    letterSpacingEm: Float = 0.16f
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val fontSizePx = with(density) { fontSizeSp.sp.toPx() }
    val dotSpacingPx = with(density) { 2.80.dp.toPx() }
    val minDotRadius = with(density) { 0.65.dp.toPx() }
    val midDotRadius = with(density) { 0.90.dp.toPx() }
    val maxDotRadius = with(density) { 1.15.dp.toPx() }

    val typeface = remember(context) {
        try {
            ResourcesCompat.getFont(context, R.font.obsidian_display_heavy)
                ?: Typeface.create("sans-serif-black", Typeface.BOLD)
        } catch (e: Throwable) {
            Typeface.create("sans-serif-black", Typeface.BOLD)
        }
    }

    // Pre-sample halftone dots from the letterforms of "OBSIDIAN" off the Main thread
    val cacheKey = "$fontSizePx-$dotSpacingPx-${typeface.hashCode()}"
    val dotsState = produceState(
        initialValue = halftoneDotsCache[cacheKey],
        key1 = fontSizePx,
        key2 = dotSpacingPx,
        key3 = typeface
    ) {
        if (value != null) return@produceState
        val computed = withContext(Dispatchers.Default) {
            computeHalftoneDots(
                fontSizePx = fontSizePx,
                dotSpacingPx = dotSpacingPx,
                typeface = typeface,
                letterSpacingEm = letterSpacingEm,
                density = density,
                midDotRadius = midDotRadius,
                maxDotRadius = maxDotRadius,
                minDotRadius = minDotRadius
            )
        }
        halftoneDotsCache[cacheKey] = computed
        value = computed
    }

    val dots = dotsState.value
    if (dots == null) {
        Spacer(modifier = modifier)
        return
    }
    val dotList = dots.first
    val (widthDp, heightDp) = dots.second

    // 3.2-second perpetual seamless wave loop (continuous spatial wave across "OBSIDIAN" letters)
    val infiniteTransition = rememberInfiniteTransition(label = "dotted_obsidian_wave")
    val time by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * Math.PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "time"
    )

    Canvas(modifier = modifier.size(widthDp, heightDp)) {
        dotList.forEach { dot ->
            // Continuous travelling wave moving letter-by-letter across the wordmark (left to right)
            val wavePhase = (dot.x * 0.028f) - time + (dot.y * 0.015f)
            val wave = kotlin.math.sin(wavePhase)
            val crest = ((wave + 1f) / 2f)
            val gleam = crest * crest

            // Discrete, non-overlapping breathing radius
            val r = dot.baseRadius * (0.88f + 0.22f * gleam)

            // Dynamic luminescence wave with micro-twinkle
            val twinkle = kotlin.math.sin(time * 2f + dot.phase) * 0.07f
            val alpha = (dot.baseAlpha * (0.64f + 0.36f * gleam) + twinkle).coerceIn(0.25f, 1f)

            // Primary circular dot (solid typographic coordinates, no blurring drift)
            drawCircle(
                color = Color.White.copy(alpha = alpha),
                radius = r,
                center = Offset(dot.x, dot.y)
            )

            // Tactile 3D Luminous Specular highlight when wave gleam passes over core/body dots
            if (dot.tier >= 1 && gleam > 0.45f) {
                drawCircle(
                    color = Color.White.copy(alpha = (alpha * 0.92f).coerceIn(0f, 1f)),
                    radius = r * 0.38f,
                    center = Offset(dot.x - r * 0.15f, dot.y - r * 0.15f)
                )
            }
        }
    }
}


@Composable
fun AnimatedObsidianLogo(
    modifier: Modifier = Modifier
) {
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
        androidx.compose.ui.viewinterop.AndroidView(
            modifier = modifier,
            factory = { ctx ->
                android.widget.ImageView(ctx).apply {
                    scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    try {
                        val source = android.graphics.ImageDecoder.createSource(
                            ctx.resources,
                            com.varun.obsidian.R.raw.logo_animated
                        )
                        val drawable = android.graphics.ImageDecoder.decodeDrawable(source)
                        setImageDrawable(drawable)
                        if (drawable is android.graphics.drawable.AnimatedImageDrawable) {
                            drawable.repeatCount = android.graphics.drawable.AnimatedImageDrawable.REPEAT_INFINITE
                            drawable.registerAnimationCallback(object : android.graphics.drawable.Animatable2.AnimationCallback() {
                                override fun onAnimationEnd(d: android.graphics.drawable.Drawable?) {
                                    (d as? android.graphics.drawable.AnimatedImageDrawable)?.start()
                                }
                            })
                            drawable.start()
                        }
                    } catch (e: Throwable) {
                        setImageResource(com.varun.obsidian.R.raw.logo_animated)
                    }
                }
            },
            update = { imageView ->
                val drawable = imageView.drawable
                if (drawable is android.graphics.drawable.AnimatedImageDrawable && !drawable.isRunning) {
                    drawable.start()
                }
            }
        )
    } else {
        AsyncImage(
            model = com.varun.obsidian.R.raw.logo_animated,
            contentDescription = "Obsidian Logo",
            modifier = modifier,
            contentScale = ContentScale.Fit
        )
    }
}

@OptIn(ExperimentalMaterialApi::class)
@Composable
fun HomeScreen(
    hazeState: HazeState? = null,
    onTrackLoadingChanged: (Boolean) -> Unit = {},
    onArtistNavigate: (String) -> Unit = {},
    onAlbumNavigate: (String) -> Unit = {},
    onPlaylistNavigate: (String) -> Unit = {},
    onLikedSongsNavigate: () -> Unit = {},
    onDownloadedPlaylistNavigate: (Long) -> Unit = {},
    onProfileClick: () -> Unit = {},
) {
    val viewModel: HomeViewModel = hiltViewModel()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val account by viewModel.accountState.collectAsStateWithLifecycle()
    val loadingTrackId by viewModel.loadingTrackId.collectAsStateWithLifecycle()
    val currentlyPlayingId by viewModel.currentlyPlayingId.collectAsStateWithLifecycle()
    val playbackState by viewModel.playbackState.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val selectedCategory by viewModel.selectedCategory.collectAsStateWithLifecycle()
    val isLoadingMore by viewModel.isLoadingMore.collectAsStateWithLifecycle()
    val isOffline by viewModel.isOffline.collectAsStateWithLifecycle()
    val offlineDownloadedPlaylists by viewModel.offlineDownloadedPlaylists.collectAsStateWithLifecycle()

    var showLoginDialog by remember { mutableStateOf(false) }
    var showSupportDialog by remember { mutableStateOf(false) }
    var isSupportOverlayVisible by remember { mutableStateOf(false) }
    var homeRootCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var supportPillCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(account) {
        if (account != null && (account?.name == "YouTube User" || account?.avatarUrl.isNullOrBlank())) {
            viewModel.userAccountManager.refreshAccountDetails()
        }
    }

    val isRefreshing = uiState is AdvancedHomeUiState.Loading ||
            (uiState as? AdvancedHomeUiState.CachedDataSuccess)?.isFetchingFresh == true
    val pullRefreshState = rememberPullRefreshState(
        refreshing = isRefreshing,
        onRefresh = { viewModel.loadHomeData() }
    )

    val localHazeState = remember { HazeState() }
    val homeListState = androidx.compose.foundation.lazy.rememberLazyListState()

    val currentShelves = remember(uiState) {
        when (val state = uiState) {
            is AdvancedHomeUiState.FreshDataSuccess -> state.shelves
            is AdvancedHomeUiState.CachedDataSuccess -> state.shelves
            is AdvancedHomeUiState.Error -> state.cachedShelves ?: emptyList()
            is AdvancedHomeUiState.Loading -> emptyList()
        }
    }

    LaunchedEffect(selectedCategory) {
        try {
            homeListState.scrollToItem(0)
        } catch (e: Throwable) {
            // Safe catch on rapid category switches
        }
    }

    // Unified item click router: routes collections to detail screens and plays songs/videos
    val handleTrackClick: (HomeTrack, List<HomeTrack>) -> Unit = { track, _ ->
        val targetId = track.browseId ?: track.videoId
        when {
            targetId == "VLLM" || targetId == "LM" -> {
                onLikedSongsNavigate()
            }
            track.type == "artist" || targetId.startsWith("UC") || targetId.startsWith("FEmusic_artist") -> {
                onArtistNavigate(targetId)
            }
            track.type == "playlist" || track.type == "chart" || targetId.startsWith("VL") || targetId.startsWith("PL") || targetId.startsWith("RDAMPL") -> {
                onPlaylistNavigate(targetId)
            }
            track.type == "album" || track.type == "single" || track.type == "ep" || targetId.startsWith("MPRE") || targetId.startsWith("OLAK") -> {
                onAlbumNavigate(targetId)
            }
            track.videoId.isNotBlank() -> {
                onTrackLoadingChanged(true)
                viewModel.playTrack(
                    track = track,
                    onTrackStart = { onTrackLoadingChanged(false) },
                    onError = { msg ->
                        onTrackLoadingChanged(false)
                        scope.launch { snackbarHostState.showSnackbar(msg) }
                    }
                )
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF000000))
            .animatedStatusBarsPadding()
            .landscapeSafeHorizontalPadding()
            .onGloballyPositioned { homeRootCoords = it }
            .pullRefresh(pullRefreshState)
    ) {
        val pullOpenThresholdPx = with(LocalDensity.current) { 40.dp.toPx() }
        var isYouTubeExpanded by remember { mutableStateOf(false) }
        val hasYouTubeShelf = remember(currentShelves, isOffline) {
            !isOffline && currentShelves.any { it.id == "shelf_user_playlists" && it.tracks.isNotEmpty() }
        }
        val twoStagePullState = remember { object { var accumPx = 0f; var holdFirstPull = false } }

        // Minor scroll down collapses expanded YouTube card smoothly back into its compact pill
        LaunchedEffect(homeListState, hasYouTubeShelf) {
            if (!hasYouTubeShelf) {
                isYouTubeExpanded = false
                return@LaunchedEffect
            }
            androidx.compose.runtime.snapshotFlow {
                homeListState.firstVisibleItemIndex > 0 || homeListState.firstVisibleItemScrollOffset > 36
            }.collect { scrolledDown ->
                if (scrolledDown && isYouTubeExpanded) {
                    isYouTubeExpanded = false
                }
            }
        }

        val twoStagePullConnection = remember(hasYouTubeShelf, pullOpenThresholdPx, homeListState) {
            object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
                override fun onPostScroll(
                    consumed: Offset,
                    available: Offset,
                    source: androidx.compose.ui.input.nestedscroll.NestedScrollSource
                ): Offset {
                    val atTop = homeListState.firstVisibleItemIndex == 0 && homeListState.firstVisibleItemScrollOffset == 0
                    if (source == androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput &&
                        hasYouTubeShelf &&
                        atTop &&
                        available.y > 0f &&
                        (!isYouTubeExpanded || twoStagePullState.holdFirstPull)
                    ) {
                        twoStagePullState.accumPx += available.y
                        if (!isYouTubeExpanded && twoStagePullState.accumPx >= pullOpenThresholdPx) {
                            isYouTubeExpanded = true
                            twoStagePullState.holdFirstPull = true
                        }
                        return Offset(0f, available.y)
                    }
                    return Offset.Zero
                }

                override suspend fun onPostFling(
                    consumed: androidx.compose.ui.unit.Velocity,
                    available: androidx.compose.ui.unit.Velocity
                ): androidx.compose.ui.unit.Velocity {
                    twoStagePullState.accumPx = 0f
                    twoStagePullState.holdFirstPull = false
                    return androidx.compose.ui.unit.Velocity.Zero
                }
            }
        }

        // ── LAYER 1: Scrollable content (haze source) ─────────────────────────
        Column(
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(twoStagePullConnection)
                .backdropSource(localHazeState)
        ) {
            if (currentShelves.isNotEmpty() || (isOffline && offlineDownloadedPlaylists.isNotEmpty())) {
                ShelvesLazyColumn(
                    listState = homeListState,
                    shelves = currentShelves,
                    offlineDownloadedPlaylists = if (isOffline) offlineDownloadedPlaylists else emptyList(),
                    isOffline = isOffline,
                    isYouTubeExpanded = isYouTubeExpanded,
                    onToggleYouTubeExpanded = {
                        isYouTubeExpanded = !isYouTubeExpanded
                    },
                    loadingTrackId = loadingTrackId,
                    currentlyPlayingId = currentlyPlayingId,
                    isBuffering = playbackState.isBuffering,
                    isLoadingMore = isLoadingMore && !isOffline,
                    onLoadMore = { viewModel.loadMoreHome() },
                    onTrackClick = handleTrackClick,
                    onDownloadedPlaylistClick = { folder -> onDownloadedPlaylistNavigate(folder.id) },
                    onPlayDownloadedPlaylist = { folder -> viewModel.playDownloadedPlaylist(folder) },
                    supportPillAlpha = if (isSupportOverlayVisible) 0f else 1f,
                    onSupportPillPositioned = { supportPillCoords = it },
                    onSupportClick = { showSupportDialog = true },
                )
            } else if (uiState is AdvancedHomeUiState.Loading) {
                HomeScreenLoading()
            } else if (uiState is AdvancedHomeUiState.Error) {
                val errorState = uiState as AdvancedHomeUiState.Error
                val errMsg = if (errorState.confirmedOffline && isOffline) {
                    "You're offline. Download playlists in Library to listen offline."
                } else {
                    errorState.message
                }
                HomeScreenError(errMsg) { viewModel.loadHomeData() }
            }
        }

        // Pull-refresh indicator
        FluidPullRefreshIndicator(
            refreshing = isRefreshing,
            state = pullRefreshState,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 70.dp),
            color = MaterialTheme.colorScheme.primary
        )

        // ── LAYER 2: Floating Top Bar with Progressive Fog ──
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .height(68.dp)
                .background(
                    Brush.verticalGradient(
                        0.00f to Color.Black.copy(alpha = 0.96f),
                        0.60f to Color.Black.copy(alpha = 0.70f),
                        1.00f to Color.Transparent
                    )
                )
        ) {
            // Continuous half-pill black fog backdrop (C1-smooth shader SDF, cut flat at left bezel, zero banding or outlines)
            val pillDensity = LocalDensity.current
            val pillFogConfig = remember(pillDensity) {
                val xCenterPx = with(pillDensity) { 29.dp.roundToPx().toFloat() }
                val yCenterPx = with(pillDensity) { 27.dp.toPx() }
                val rPx = with(pillDensity) { 28.dp.toPx() }

                val leftBrush = Brush.verticalGradient(
                    0.000f to Color.Transparent,
                    0.010f to Color.Black.copy(alpha = 0.03f),
                    0.030f to Color.Black.copy(alpha = 0.10f),
                    0.055f to Color.Black.copy(alpha = 0.24f),
                    0.090f to Color.Black.copy(alpha = 0.45f),
                    0.130f to Color.Black.copy(alpha = 0.68f),
                    0.175f to Color.Black.copy(alpha = 0.86f),
                    0.225f to Color.Black.copy(alpha = 0.96f),
                    0.275f to Color.Black,
                    0.725f to Color.Black,
                    0.775f to Color.Black.copy(alpha = 0.96f),
                    0.825f to Color.Black.copy(alpha = 0.86f),
                    0.870f to Color.Black.copy(alpha = 0.68f),
                    0.910f to Color.Black.copy(alpha = 0.45f),
                    0.945f to Color.Black.copy(alpha = 0.24f),
                    0.970f to Color.Black.copy(alpha = 0.10f),
                    0.990f to Color.Black.copy(alpha = 0.03f),
                    1.000f to Color.Transparent,
                    startY = yCenterPx - rPx,
                    endY = yCenterPx + rPx
                )
                val rightBrush = Brush.radialGradient(
                    0.00f to Color.Black,
                    0.45f to Color.Black,
                    0.55f to Color.Black.copy(alpha = 0.96f),
                    0.65f to Color.Black.copy(alpha = 0.86f),
                    0.74f to Color.Black.copy(alpha = 0.68f),
                    0.82f to Color.Black.copy(alpha = 0.45f),
                    0.89f to Color.Black.copy(alpha = 0.24f),
                    0.94f to Color.Black.copy(alpha = 0.10f),
                    0.98f to Color.Black.copy(alpha = 0.03f),
                    1.00f to Color.Transparent,
                    center = Offset(xCenterPx, yCenterPx),
                    radius = rPx
                )
                Triple(xCenterPx, leftBrush, rightBrush)
            }

            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .size(width = 60.dp, height = 58.dp)
                    .drawBehind {
                        val (xCenterPx, leftBrush, rightBrush) = pillFogConfig
                        clipRect(left = 0f, top = 0f, right = xCenterPx, bottom = size.height) {
                            drawRect(
                                brush = leftBrush,
                                topLeft = Offset.Zero,
                                size = Size(xCenterPx, size.height)
                            )
                        }
                        clipRect(left = xCenterPx, top = 0f, right = size.width, bottom = size.height) {
                            drawRect(
                                brush = rightBrush,
                                topLeft = Offset(xCenterPx, 0f),
                                size = Size(size.width - xCenterPx, size.height)
                            )
                        }
                    }
            )

            // Left animated logo (infinite hardware-accelerated loop, centered inside half-pill fog)
            AnimatedObsidianLogo(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(top = 8.dp, start = 10.dp)
                    .size(38.dp)
            )

            // Floating Category Pills: Centered with action buttons, progressive horizontal fog on both sides
            HomeCategoryChips(
                categories = categories,
                selectedCategory = selectedCategory,
                onSelectCategory = { cat -> viewModel.selectCategory(cat) },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(top = 6.dp, start = 58.dp, end = 114.dp)
                    .height(42.dp)
            )

            // Top-right floating Profile / Sign-in button (top = 6.dp, center Y = 27dp)
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 6.dp, end = 16.dp)
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF18181B))
                    .border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape)
                    .obsidianClickable {
                        if (account != null) {
                            onProfileClick()
                        } else {
                            showLoginDialog = true
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (account != null && account?.avatarUrl?.isNotBlank() == true) {
                    AsyncImage(
                        model = account?.avatarUrl,
                        contentDescription = "User Profile",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.AccountCircle,
                        contentDescription = "Sign in",
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }

        // ── LAYER 3: NotificationMorphingBox Overlay (Full-screen scope for morphing dialog) ──
        NotificationMorphingBox(
            hazeState = localHazeState,
            topPadding = 6.dp,
            endPadding = 66.dp,
            isHistoryOpen = false
        )

        if (showLoginDialog) {
            YouTubeLoginDialog(
                userAccountManager = viewModel.userAccountManager,
                onDismissRequest = { showLoginDialog = false },
                onLoginSuccess = {
                    showLoginDialog = false
                    viewModel.loadHomeData()
                }
            )
        }

        val liveSupportSourceRect = run {
            val rootCoords = homeRootCoords
            val pillCoords = supportPillCoords
            if (rootCoords != null && rootCoords.isAttached && pillCoords != null && pillCoords.isAttached) {
                rootCoords.localBoundingBoxOf(pillCoords, clipBounds = false)
            } else null
        }

        SupportDeveloperHostOverlay(
            visible = showSupportDialog,
            sourceRect = liveSupportSourceRect,
            onDismiss = { showSupportDialog = false },
            onOverlayVisibleChange = { isSupportOverlayVisible = it },
        )

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 120.dp)
        )
    }
}

private val PlayingAccent = Color(0xFF6E6963)

@Composable
private fun SearchPlayingBars(modifier: Modifier = Modifier) {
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
            .background(Color.Black.copy(alpha = 0.55f)),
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
                    modifier = Modifier
                        .width(3.dp)
                        .height(14.dp)
                        .graphicsLayer {
                            transformOrigin = TransformOrigin(0.5f, 1f)
                            scaleY = (heightStates?.getOrNull(index)?.value ?: fallback).coerceIn(0.1f, 1f)
                        }
                        .clip(RoundedCornerShape(1.dp))
                        .background(PlayingAccent)
                )
            }
        }
    }
}


// ── Shelves list ──────────────────────────────────────────────────────────────
internal fun computeHomeFocalShelfIndex(
    firstVisibleIndex: Int,
    firstVisibleOffsetPx: Int,
    visibleItems: List<Triple<Int, Int, Int>>, // index, offsetPx, sizePx
    viewportHeightPx: Int
): Int {
    if (visibleItems.isEmpty() || viewportHeightPx <= 0) return -1
    if (firstVisibleIndex == 0 && firstVisibleOffsetPx < 36) return -1
    val focalY = (viewportHeightPx * 0.34f).toInt()
    return visibleItems.minByOrNull { (_, offset, size) ->
        val center = offset + (size / 2)
        kotlin.math.abs(center - focalY)
    }?.first ?: -1
}

@Composable
private fun ShelvesLazyColumn(
    listState: androidx.compose.foundation.lazy.LazyListState,
    shelves: List<HomeShelf>,
    offlineDownloadedPlaylists: List<OfflineDownloadedPlaylist>,
    isOffline: Boolean,
    isYouTubeExpanded: Boolean,
    onToggleYouTubeExpanded: () -> Unit,
    loadingTrackId: String?,
    currentlyPlayingId: String?,
    isBuffering: Boolean,
    isLoadingMore: Boolean,
    onLoadMore: () -> Unit,
    onTrackClick: (HomeTrack, List<HomeTrack>) -> Unit,
    onDownloadedPlaylistClick: (OfflineDownloadedPlaylist) -> Unit,
    onPlayDownloadedPlaylist: (OfflineDownloadedPlaylist) -> Unit,
    supportPillAlpha: Float = 1f,
    onSupportPillPositioned: (LayoutCoordinates) -> Unit = {},
    onSupportClick: () -> Unit = {},
) {
    val hasOfflinePlaylists = isOffline && offlineDownloadedPlaylists.isNotEmpty()
    val displayShelves = remember(shelves, isOffline) {
        shelves.filter { it.tracks.isNotEmpty() }
    }

    LaunchedEffect(listState, isLoadingMore) {
        androidx.compose.runtime.snapshotFlow {
            try {
                val layout = listState.layoutInfo
                val total = layout.totalItemsCount
                val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
                lastVisible to total
            } catch (e: Throwable) {
                -1 to 0
            }
        }.collect { (lastVisible, total) ->
            if (!isLoadingMore && total > 0 && lastVisible >= total - 3) {
                onLoadMore()
            }
        }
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
                contentPadding = PaddingValues(top = 58.dp, bottom = 140.dp)
            ) {
                item(key = "home_support_developer_pill") {
                    Box(modifier = Modifier.elasticListOverscrollItem(listOverscroll, "home_support_developer_pill")) {
                        SupportDeveloperPillButton(
                            onClick = onSupportClick,
                            pillAlpha = supportPillAlpha,
                            onPositioned = onSupportPillPositioned,
                        )
                    }
                }
                if (hasOfflinePlaylists) {
                    item(key = "shelf_offline_downloaded_playlists") {
                        Column(
                            modifier = Modifier
                                .elasticListOverscrollItem(listOverscroll, "shelf_offline_downloaded_playlists")
                                .padding(bottom = 26.dp)
                        ) {
                    Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
                        Text(
                            text = "Downloaded Playlists",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontFamily = SectionHeadingFontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 22.sp
                            ),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Available offline",
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                            color = Color(0xFF94A3B8),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    OfflineDownloadedPlaylistsRow(
                        playlists = offlineDownloadedPlaylists,
                        onPlaylistClick = onDownloadedPlaylistClick,
                        onPlayClick = onPlayDownloadedPlaylist
                    )
                }
            }
        }

        items(
            count = displayShelves.size,
            key = { index ->
                val shelf = displayShelves.getOrNull(index)
                if (shelf != null) "${shelf.id}_${shelf.title}_$index" else "shelf_$index"
            }
        ) { index ->
            val shelf = displayShelves.getOrNull(index) ?: return@items
            val itemKey = "${shelf.id}_${shelf.title}_$index"
            val isYouTubeLibraryShelf = shelf.id == "shelf_user_playlists"

            Box(modifier = Modifier.elasticListOverscrollItem(listOverscroll, itemKey)) {
                if (isYouTubeLibraryShelf) {
                    MorphingYouTubeLibrarySection(
                        shelf = shelf,
                        isExpanded = isYouTubeExpanded,
                        loadingTrackId = loadingTrackId,
                        currentlyPlayingId = currentlyPlayingId,
                        isBuffering = isBuffering,
                        onToggle = onToggleYouTubeExpanded,
                        onTrackClick = onTrackClick
                    )
                } else {
                    val isQuickPicks = shelf.id == "shelf_quick_picks" ||
                        shelf.title.equals("Quick Picks", ignoreCase = true) ||
                        (index == 0 && shelf.id != "shelf_user_playlists")
                    val isHeroShelfTitle = shelf.title.contains("Featured", ignoreCase = true) ||
                        shelf.title.contains("Mixed", ignoreCase = true) ||
                        shelf.title.contains("Today's Hits", ignoreCase = true) ||
                        shelf.title.contains("Charts", ignoreCase = true) ||
                        shelf.title.contains("Trending", ignoreCase = true)

                    when {
                        isQuickPicks -> {
                            RecentShelfSection(
                                shelf = shelf,
                                loadingTrackId = loadingTrackId,
                                currentlyPlayingId = currentlyPlayingId,
                                isBuffering = isBuffering,
                                onTrackClick = onTrackClick
                            )
                        }
                        isHeroShelfTitle -> {
                            HeroShelfSection(
                                shelf = shelf,
                                loadingTrackId = loadingTrackId,
                                currentlyPlayingId = currentlyPlayingId,
                                isBuffering = isBuffering,
                                onTrackClick = onTrackClick
                            )
                        }
                        else -> {
                            StandardShelfSection(
                                shelf = shelf,
                                loadingTrackId = loadingTrackId,
                                currentlyPlayingId = currentlyPlayingId,
                                isBuffering = isBuffering,
                                onTrackClick = onTrackClick
                            )
                        }
                    }
                }
            }
        }

        if (isLoadingMore) {
            item(key = "loading_more_shimmer") {
                Box(modifier = Modifier.elasticListOverscrollItem(listOverscroll, "loading_more_shimmer")) {
                    LoadingMoreShelfShimmer()
                }
            }
        }
            }
        }
    }
}

@Composable
private fun MorphingYouTubeLibrarySection(
    shelf: HomeShelf,
    isExpanded: Boolean,
    loadingTrackId: String?,
    currentlyPlayingId: String?,
    isBuffering: Boolean,
    onToggle: () -> Unit,
    onTrackClick: (HomeTrack, List<HomeTrack>) -> Unit
) {
    val bounceScale = remember { Animatable(1f) }
    var initialized by remember { mutableStateOf(false) }

    LaunchedEffect(isExpanded) {
        if (!initialized) {
            initialized = true
            return@LaunchedEffect
        }
        if (isExpanded) {
            bounceScale.snapTo(0.95f)
            bounceScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.62f, stiffness = 360f)
            )
        } else {
            bounceScale.snapTo(1.02f)
            bounceScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.84f, stiffness = 420f)
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                val s = bounceScale.value
                scaleX = s
                scaleY = s
            }
    ) {
        AnimatedContent(
            targetState = isExpanded,
            transitionSpec = {
                (fadeIn(tween(220)) + androidx.compose.animation.scaleIn(
                    initialScale = 0.94f,
                    animationSpec = spring(dampingRatio = 0.72f, stiffness = 360f)
                )).togetherWith(
                    fadeOut(tween(140)) + androidx.compose.animation.scaleOut(
                        targetScale = 0.94f,
                        animationSpec = tween(140)
                    )
                ).using(
                    androidx.compose.animation.SizeTransform(clip = false) { _, _ ->
                        spring(dampingRatio = 0.76f, stiffness = 340f)
                    }
                )
            },
            label = "yt_library_pill_morph"
        ) { expanded ->
            if (!expanded) {
                Box(
                    modifier = Modifier
                        .padding(horizontal = 20.dp, vertical = 8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color.Black)
                            .obsidianClickable(onClick = onToggle)
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = shelf.title,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = SectionHeadingFontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp
                            ),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            } else {
                StandardShelfSection(
                    shelf = shelf,
                    loadingTrackId = loadingTrackId,
                    currentlyPlayingId = currentlyPlayingId,
                    isBuffering = isBuffering,
                    onTrackClick = onTrackClick,
                    showHeader = true
                )
            }
        }
    }
}

@Composable
private fun OfflineDownloadedPlaylistsRow(
    playlists: List<OfflineDownloadedPlaylist>,
    onPlaylistClick: (OfflineDownloadedPlaylist) -> Unit,
    onPlayClick: (OfflineDownloadedPlaylist) -> Unit
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(
            count = playlists.size,
            key = { idx -> "offline_dl_${playlists[idx].id}" }
        ) { idx ->
            val folder = playlists[idx]
            Column(
                modifier = Modifier
                    .width(148.dp)
                    .obsidianClickable { onPlaylistClick(folder) }
            ) {
                Box(
                    modifier = Modifier
                        .size(148.dp)
                        .shadow(8.dp, RoundedCornerShape(14.dp))
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF1E212B)),
                    contentAlignment = Alignment.Center
                ) {
                    if (folder.coverUrl.isNotBlank()) {
                        AsyncImage(
                            model = folder.coverUrl,
                            contentDescription = folder.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.DownloadDone,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(38.dp)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp)
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.72f))
                            .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                            .obsidianClickable { onPlayClick(folder) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "Play ${folder.name}",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = folder.name,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${folder.tracks.size} downloaded",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF94A3B8),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun LoadingMoreShelfShimmer() {
    Column(modifier = Modifier.padding(bottom = 28.dp)) {
        Box(
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .width(160.dp)
                .height(22.dp)
                .clip(RoundedCornerShape(6.dp))
                .shimmer()
        )
        Spacer(modifier = Modifier.height(12.dp))
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            items(4) {
                Column {
                    Box(
                        modifier = Modifier
                            .size(148.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .shimmer()
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .width(110.dp)
                            .height(15.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .shimmer()
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Box(
                        modifier = Modifier
                            .width(70.dp)
                            .height(12.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .shimmer()
                    )
                }
            }
        }
    }
}


// ── Recent / Quick Picks Section (Obsidian 4-to-a-column pager) ──────────────
@Composable
private fun RecentShelfSection(
    shelf: HomeShelf,
    loadingTrackId: String?,
    currentlyPlayingId: String?,
    isBuffering: Boolean,
    onTrackClick: (HomeTrack, List<HomeTrack>) -> Unit,
    showHeader: Boolean = true
) {
    val subtitleText = if (shelf.subtitle.isNotBlank()) shelf.subtitle else "Listen now"
    Column(modifier = Modifier.padding(bottom = if (showHeader) 28.dp else 4.dp)) {
        if (showHeader) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp)
            ) {
                Text(
                    text = shelf.title,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontFamily = SectionHeadingFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 24.sp
                    ),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 14.sp
                    ),
                    color = Color(0xFF94A3B8),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
        }

        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val columnWidth = minOf(maxWidth * 0.88f, 380.dp)
            LazyRow(
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                val columns = shelf.tracks.chunked(4)
                items(
                    count = columns.size,
                    key = { columnIndex -> "${shelf.id}_col_${columnIndex}" }
                ) { columnIndex ->
                    val columnTracks = columns.getOrNull(columnIndex) ?: return@items
                    Column(modifier = Modifier.width(columnWidth)) {
                        columnTracks.forEach { track ->
                            val isCurrent = track.videoId == currentlyPlayingId
                            val isLoading = (track.videoId == loadingTrackId) || (isCurrent && isBuffering)
                            CompactTrackRow(
                                track = track,
                                isCurrent = isCurrent,
                                isLoading = isLoading,
                                onClick = { onTrackClick(track, shelf.tracks) }
                            )
                        }
                    }
                }
            }
        }
    }
}


// ── Compact Track Row (48x48dp rounded art, title, artist, live equalizer) ────
@Composable
private fun CompactTrackRow(
    track: HomeTrack,
    isCurrent: Boolean,
    isLoading: Boolean,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val pressAlpha by animateFloatAsState(
        targetValue = if (isPressed) 0.08f else 0f,
        animationSpec = tween(durationMillis = 120),
        label = "compact_track_press"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressableScale(pressedScale = 0.98f, hapticsEnabled = false)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = pressAlpha))
            .tapHapticClickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(vertical = 5.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(Color(0xFF1E212B)),
            contentAlignment = Alignment.Center
        ) {
            val context = LocalContext.current
            if (track.thumbnailUrl.isNotBlank()) {
                AsyncImage(
                    model = remember(track.thumbnailUrl) {
                        ArtworkUtils.buildFastThumbnailModel(context, track.thumbnailUrl, 180)
                    },
                    contentDescription = track.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = Color(0xFF64748B),
                    modifier = Modifier.size(24.dp)
                )
            }

            if (isLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.55f)),
                    contentAlignment = Alignment.Center
                ) {
                    PulseLoader(
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                }
            } else if (isCurrent) {
                SearchPlayingBars(modifier = Modifier.align(Alignment.Center))
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = if (isCurrent) PlayingAccent else Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = track.artist,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 13.sp
                ),
                color = Color(0xFF94A3B8),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.width(8.dp))

        TrackActionRow(
            track = SearchResult(
                videoId = track.videoId,
                title = track.title,
                uploader = track.artist,
                thumbnailUrl = track.thumbnailUrl,
                type = track.type
            ),
            iconSize = 18.dp
        )
    }
}

// ── Hero Shelf Section (Big cards with dark gradient overlay) ─────────────────
@Composable
private fun HeroShelfSection(
    shelf: HomeShelf,
    loadingTrackId: String?,
    currentlyPlayingId: String?,
    isBuffering: Boolean,
    onTrackClick: (HomeTrack, List<HomeTrack>) -> Unit,
    showHeader: Boolean = true
) {
    Column(modifier = Modifier.padding(bottom = if (showHeader) 26.dp else 4.dp)) {
        if (showHeader) {
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
                Text(
                    text = shelf.title,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontFamily = SectionHeadingFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 22.sp
                    ),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (shelf.subtitle.isNotBlank()) {
                    Text(
                        text = shelf.subtitle,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 14.sp
                        ),
                        color = Color(0xFF94A3B8),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
        }

        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val config = LocalConfiguration.current
            val isLandscape = config.screenWidthDp > config.screenHeightDp
            val cardWidth = if (isLandscape) {
                minOf(maxWidth * 0.34f, (config.screenHeightDp * 0.50f).dp, 240.dp).coerceAtLeast(150.dp)
            } else {
                minOf(maxWidth * 0.72f, 320.dp)
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                items(
                    count = shelf.tracks.size,
                    key = { index ->
                        val track = shelf.tracks.getOrNull(index)
                        "${shelf.id}_hero_${track?.videoId ?: "track"}_$index"
                    }
                ) { index ->
                    val track = shelf.tracks.getOrNull(index) ?: return@items
                    val isCurrent = track.videoId == currentlyPlayingId
                    val isLoading = (track.videoId == loadingTrackId) || (isCurrent && isBuffering)
                    HeroCard(
                        track = track,
                        modifier = Modifier.width(cardWidth),
                        isCurrent = isCurrent,
                        isLoading = isLoading,
                        onClick = { onTrackClick(track, shelf.tracks) }
                    )
                }
            }
        }
    }
}


// ── Hero Card (0.92 aspect ratio, 18dp corners, bottom gradient scrim) ───────
@Composable
private fun HeroCard(
    track: HomeTrack,
    modifier: Modifier = Modifier,
    isCurrent: Boolean,
    isLoading: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .aspectRatio(0.92f)
            .shadow(10.dp, RoundedCornerShape(18.dp))
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xFF1E212B))
            .obsidianClickable(onClick = onClick)
    ) {
        val context = LocalContext.current
        if (track.thumbnailUrl.isNotBlank()) {
            AsyncImage(
                model = remember(track.thumbnailUrl) {
                    ArtworkUtils.buildFastThumbnailModel(context, track.thumbnailUrl, 480)
                },
                contentDescription = track.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = Color(0xFF64748B),
                modifier = Modifier
                    .size(48.dp)
                    .align(Alignment.Center)
            )
        }

        if (isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.55f)),
                contentAlignment = Alignment.Center
            ) {
                PulseLoader(
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(36.dp)
                )
            }
        } else if (isCurrent) {
            SearchPlayingBars(modifier = Modifier.align(Alignment.Center))
        }

        // Bottom gradient scrim overlay with title and subtitle
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomStart)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))
                    )
                )
                .padding(start = 16.dp, end = 16.dp, top = 36.dp, bottom = 14.dp)
        ) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = if (isCurrent) PlayingAccent else Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (track.artist.isNotBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = track.artist,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 13.sp
                    ),
                    color = Color.White.copy(alpha = 0.75f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}


// ── Standard Shelf Section (148x148dp square artwork, circular for artists) ───
@Composable
private fun StandardShelfSection(
    shelf: HomeShelf,
    loadingTrackId: String?,
    currentlyPlayingId: String?,
    isBuffering: Boolean,
    onTrackClick: (HomeTrack, List<HomeTrack>) -> Unit,
    showHeader: Boolean = true
) {
    val cardSize = 148.dp
    Column(modifier = Modifier.padding(bottom = if (showHeader) 26.dp else 4.dp)) {
        if (showHeader) {
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
                Text(
                    text = shelf.title,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontFamily = SectionHeadingFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 22.sp
                    ),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (shelf.subtitle.isNotBlank()) {
                    Text(
                        text = shelf.subtitle,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 14.sp
                        ),
                        color = Color(0xFF94A3B8),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            items(
                count = shelf.tracks.size,
                key = { index ->
                    val track = shelf.tracks.getOrNull(index)
                    "${shelf.id}_std_${track?.videoId ?: "track"}_$index"
                }
            ) { index ->
                val track = shelf.tracks.getOrNull(index) ?: return@items
                val isArtist = track.type == "artist"
                val isCollection = track.type in setOf("album", "single", "ep", "playlist", "chart") ||
                    track.browseId != null
                val isPlayableTrack = !isArtist && !isCollection &&
                    (track.type == "song" || track.type == "video")
                val isCurrent = isPlayableTrack && track.videoId == currentlyPlayingId
                val isLoading = isPlayableTrack && ((track.videoId == loadingTrackId) || (isCurrent && isBuffering))

                Column(
                    modifier = Modifier
                        .width(cardSize)
                        .obsidianClickable { onTrackClick(track, shelf.tracks) },
                    horizontalAlignment = if (isArtist) Alignment.CenterHorizontally else Alignment.Start
                ) {
                    Box(
                        modifier = Modifier
                            .size(cardSize)
                            .shadow(8.dp, if (isArtist) CircleShape else RoundedCornerShape(12.dp))
                            .clip(if (isArtist) CircleShape else RoundedCornerShape(12.dp))
                            .background(Color(0xFF1E212B)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.MusicNote,
                            contentDescription = null,
                            tint = Color(0xFF334155),
                            modifier = Modifier.size(36.dp)
                        )
                        if (track.thumbnailUrl.isNotEmpty()) {
                            val context = LocalContext.current
                            AsyncImage(
                                model = remember(track.thumbnailUrl) { ArtworkUtils.buildFastThumbnailModel(context, track.thumbnailUrl, 360) },
                                contentDescription = track.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        if (isLoading) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = 0.55f)),
                                contentAlignment = Alignment.Center
                            ) {
                                PulseLoader(
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(32.dp)
                                )
                            }
                        } else if (isCurrent) {
                            SearchPlayingBars(modifier = Modifier.align(Alignment.Center))
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    if (isArtist) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.Bold, fontSize = 15.sp
                            ),
                            color = if (isCurrent) PlayingAccent else Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Artist",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF94A3B8),
                            maxLines = 1
                        )
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = track.title,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = if (isCurrent) PlayingAccent else Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val secondaryText = when {
                                    track.artist.isNotBlank() && track.artist != "Unknown" -> track.artist
                                    track.type in setOf("album", "single", "ep") -> track.type.replaceFirstChar { it.uppercase() }
                                    track.type == "playlist" || track.type == "chart" -> "Playlist"
                                    else -> ""
                                }
                                Text(
                                    text = secondaryText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFF94A3B8),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (isPlayableTrack) {
                                Spacer(modifier = Modifier.width(4.dp))
                                TrackActionRow(
                                    track = SearchResult(
                                        videoId = track.videoId,
                                        title = track.title,
                                        uploader = track.artist,
                                        thumbnailUrl = track.thumbnailUrl,
                                        type = track.type
                                    ),
                                    iconSize = 16.dp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}


// ── Loading ───────────────────────────────────────────────────────────────────
@Composable
private fun HomeScreenLoading() {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 58.dp, bottom = 140.dp)
    ) {
        // Shimmer for quick picks (4 stacked rows in columns)
        item(key = "loading_quick_picks") {
            Column(modifier = Modifier.padding(bottom = 28.dp)) {
                Box(
                    modifier = Modifier
                        .padding(horizontal = 20.dp)
                        .width(140.dp)
                        .height(24.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .shimmer()
                )
                Spacer(modifier = Modifier.height(12.dp))
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(2) {
                        Column(modifier = Modifier.width(320.dp)) {
                            repeat(4) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(RoundedCornerShape(7.dp))
                                            .shimmer()
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Box(
                                            modifier = Modifier
                                                .width(160.dp)
                                                .height(16.dp)
                                                .clip(RoundedCornerShape(4.dp))
                                                .shimmer()
                                        )
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Box(
                                            modifier = Modifier
                                                .width(100.dp)
                                                .height(12.dp)
                                                .clip(RoundedCornerShape(4.dp))
                                                .shimmer()
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        items(2) {
            Column(modifier = Modifier.padding(bottom = 28.dp)) {
                Box(
                    modifier = Modifier
                        .padding(horizontal = 20.dp)
                        .width(160.dp)
                        .height(24.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .shimmer()
                )
                Spacer(modifier = Modifier.height(12.dp))
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(4) {
                        Column {
                            Box(
                                modifier = Modifier
                                    .size(148.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .shimmer()
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Box(
                                modifier = Modifier
                                    .width(120.dp)
                                    .height(16.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .shimmer()
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Box(
                                modifier = Modifier
                                    .width(80.dp)
                                    .height(12.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .shimmer()
                            )
                        }
                    }
                }
            }
        }
    }
}


// ── Error ─────────────────────────────────────────────────────────────────────
@Composable
private fun HomeScreenError(message: String, onRetry: () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFF94A3B8)
            )
            Spacer(modifier = Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
                    .obsidianClickable { onRetry() }
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = Color.White)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Retry", color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

// ── Category Chips with Progressive Fog ─────────────────
@Composable
private fun HomeCategoryChips(
    categories: List<HomeCategory>,
    selectedCategory: HomeCategory,
    onSelectCategory: (HomeCategory) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                // Progressive fog: smooth horizontal fade on left & right edges (no harsh cut!)
                drawRect(
                    brush = Brush.horizontalGradient(
                        0.00f to Color.Transparent,
                        0.05f to Color.Black,
                        0.92f to Color.Black,
                        1.00f to Color.Transparent
                    ),
                    blendMode = BlendMode.DstIn
                )
            },
        contentAlignment = Alignment.CenterStart
    ) {
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items(
                count = categories.size,
                key = { index -> categories[index].name }
            ) { index ->
                val category = categories[index]
                val isSelected = category == selectedCategory

                val interactionSource = remember { MutableInteractionSource() }
                val isPressed by interactionSource.collectIsPressedAsState()

                val scale by animateFloatAsState(
                    targetValue = if (isPressed) 0.94f else 1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMedium
                    ),
                    label = "cat_scale_${category.name}"
                )

                // Black pill with white text; White pill with black text when selected; NO outline!
                val backgroundColor by animateColorAsState(
                    targetValue = if (isSelected) Color.White else Color(0xFF18181B),
                    animationSpec = tween(durationMillis = 150),
                    label = "cat_bg_${category.name}"
                )
                val textColor by animateColorAsState(
                    targetValue = if (isSelected) Color(0xFF000000) else Color.White,
                    animationSpec = tween(durationMillis = 150),
                    label = "cat_text_${category.name}"
                )

                Box(
                    modifier = Modifier
                        .graphicsLayer {
                            val safeScale = scale.coerceIn(0.90f, 1.05f)
                            scaleX = safeScale
                            scaleY = safeScale
                        }
                        .height(34.dp)
                        .clip(RoundedCornerShape(17.dp))
                        .background(backgroundColor)
                        // No outline / border as requested
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null
                        ) {
                            onSelectCategory(category)
                        }
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = category.name,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 13.5.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                        ),
                        color = textColor,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
