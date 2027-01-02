package com.varun.obsidian.features.home

import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import com.varun.obsidian.theme.obsidian
import com.varun.obsidian.theme.LocalBottomChromeClearance
import com.varun.obsidian.core.components.LikedSongsCover
import com.varun.obsidian.core.components.LIKED_SONGS_TITLE
import com.varun.obsidian.core.components.rememberSelectionFeedback
import com.varun.obsidian.theme.ObsidianChrome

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
import androidx.compose.foundation.layout.widthIn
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
import com.varun.obsidian.core.components.FluidPullRefreshIndicator
import com.varun.obsidian.core.components.PulseLoader
import com.varun.obsidian.core.components.TrackActionRow
import com.varun.obsidian.core.components.elasticListOverscrollItem
import com.varun.obsidian.core.components.obsidianClickable
import com.varun.obsidian.core.components.pressableScale
import com.varun.obsidian.core.components.tapHapticClickable
import com.varun.obsidian.core.components.lightChromeOutline
import com.varun.obsidian.core.components.rememberElasticListOverscroll
import com.varun.obsidian.core.components.shimmer
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.utils.ArtworkUtils
import com.varun.obsidian.core.utils.animatedStatusBarsPadding
import com.varun.obsidian.features.auth.YouTubeLoginDialog
import com.varun.obsidian.features.home.domain.model.HomeShelf
import com.varun.obsidian.features.home.domain.model.HomeTrack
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


// Exact upper-metallic "O" tint from ic_launcher_foreground.png (#BCB6AD, RGB 188/182/173),
// preserving full transparency and 3D luminance shading (77% midtones map to #918C86).
private val DARK_MODE_LOGO_MATRIX_VALUES = floatArrayOf(
    0.1567f, 0.5273f, 0.0532f, 0f, 0f,
    0.1517f, 0.5105f, 0.0515f, 0f, 0f,
    0.1442f, 0.4852f, 0.0490f, 0f, 0f,
    0f, 0f, 0f, 1f, 0f,
)

private val LIGHT_MODE_LOGO_MATRIX_VALUES = floatArrayOf(
    -0.1956f, -0.6580f, -0.0664f, 0f, 252f,
    -0.1956f, -0.6580f, -0.0664f, 0f, 252f,
    -0.1956f, -0.6580f, -0.0664f, 0f, 252f,
    0f, 0f, 0f, 1f, 0f,
)

@Composable
fun AnimatedObsidianLogo(
    modifier: Modifier = Modifier,
    lightMode: Boolean = false,
) {
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
        val activeFilter = remember(lightMode) {
            android.graphics.ColorMatrixColorFilter(
                android.graphics.ColorMatrix(
                    if (lightMode) LIGHT_MODE_LOGO_MATRIX_VALUES else DARK_MODE_LOGO_MATRIX_VALUES
                )
            )
        }
        androidx.compose.ui.viewinterop.AndroidView(
            modifier = modifier,
            factory = { ctx ->
                android.widget.ImageView(ctx).apply {
                    scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    colorFilter = activeFilter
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
                imageView.colorFilter = activeFilter
                val drawable = imageView.drawable
                if (drawable is android.graphics.drawable.AnimatedImageDrawable && !drawable.isRunning) {
                    drawable.start()
                }
            }
        )
    } else {
        val activeComposeFilter = remember(lightMode) {
            androidx.compose.ui.graphics.ColorFilter.colorMatrix(
                androidx.compose.ui.graphics.ColorMatrix(
                    if (lightMode) LIGHT_MODE_LOGO_MATRIX_VALUES else DARK_MODE_LOGO_MATRIX_VALUES
                )
            )
        }
        AsyncImage(
            model = com.varun.obsidian.R.raw.logo_animated,
            contentDescription = "Obsidian Logo",
            modifier = modifier,
            contentScale = ContentScale.Fit,
            colorFilter = activeComposeFilter,
        )
    }
}

@OptIn(ExperimentalMaterialApi::class)
@Composable
fun HomeScreen(
    onDiscoverRefresh: () -> Unit = {},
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
    var showPlaybackSmoothnessTip by remember { mutableStateOf(viewModel.shouldShowPlaybackSmoothnessTip()) }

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
        onRefresh = {
            onDiscoverRefresh()
            viewModel.loadHomeData()
        }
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
        val targetId = track.browseId?.trim()?.takeIf { it.isNotEmpty() } ?: track.videoId.trim()
        when (homeCardAction(track)) {
            HomeCardAction.LIKED -> onLikedSongsNavigate()
            HomeCardAction.ARTIST -> onArtistNavigate(targetId)
            HomeCardAction.PLAYLIST -> onPlaylistNavigate(targetId)
            HomeCardAction.ALBUM -> onAlbumNavigate(targetId)
            HomeCardAction.PLAY -> {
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
            HomeCardAction.NONE -> Unit
        }
    }

    val homeLightHeaderTint = Color(0xFFF9F9FA)
    val homeStatusBarInset = WindowInsets.statusBars.getTop(LocalDensity.current)
    val useHomeLightHeader = ObsidianChrome.lightMode
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.obsidian.bgCanvas)
            .drawBehind {
                if (useHomeLightHeader && homeStatusBarInset > 0) {
                    drawRect(homeLightHeaderTint, size = Size(size.width, homeStatusBarInset.toFloat()))
                }
            }
            .animatedStatusBarsPadding()
            .landscapeSafeHorizontalPadding()
            .pullRefresh(pullRefreshState)
    ) {
        val density = LocalDensity.current
        val pullOpenThresholdPx = with(density) { 40.dp.toPx() }
        val pullCloseThresholdPx = with(density) { 24.dp.toPx() }
        val localTouchSlop = androidx.compose.ui.platform.LocalViewConfiguration.current.touchSlop
        var isYouTubeExpanded by remember { mutableStateOf(false) }
        val hasYouTubeShelf = remember(currentShelves, isOffline) {
            !isOffline && currentShelves.any { it.id == "shelf_user_playlists" && it.tracks.isNotEmpty() }
        }
        val pullCycle = remember(localTouchSlop, pullOpenThresholdPx, pullCloseThresholdPx) {
            YouTubeShelfPullCycle(localTouchSlop, pullOpenThresholdPx, pullCloseThresholdPx)
        }
        LaunchedEffect(hasYouTubeShelf) {
            if (!hasYouTubeShelf) {
                pullCycle.reset()
                isYouTubeExpanded = false
            }
        }
        val shelfPullConnection = remember(hasYouTubeShelf, homeListState, pullCycle) {
            object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
                override fun onPostScroll(
                    consumed: Offset,
                    available: Offset,
                    source: androidx.compose.ui.input.nestedscroll.NestedScrollSource
                ): Offset {
                    if (!hasYouTubeShelf || source != androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput ||
                        homeListState.firstVisibleItemIndex != 0 || homeListState.firstVisibleItemScrollOffset != 0
                    ) return Offset.Zero
                    val result = pullCycle.topDown(available.y, isYouTubeExpanded)
                    if (result.open) isYouTubeExpanded = true
                    return if (result.consume) Offset(0f, available.y) else Offset.Zero
                }
            }
        }

        // ── LAYER 1: Scrollable content (haze source) ─────────────────────────
        Column(
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(shelfPullConnection)
                .pointerInput(hasYouTubeShelf, pullCycle) {
                    if (!hasYouTubeShelf) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        pullCycle.begin()
                        var released = false
                        try {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    released = true
                                    break
                                }
                                if (event.changes.count { it.pressed } > 1) break
                                val delta = change.position - down.position
                                if (pullCycle.move(delta.x, delta.y, isYouTubeExpanded)) isYouTubeExpanded = false
                            }
                        } finally {
                            pullCycle.end(completed = released)
                        }
                    }
                }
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
                        pullCycle.reset()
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

        val lightHeader = useHomeLightHeader
        val headerFog = ObsidianChrome.neutral(ObsidianChrome.background, homeLightHeaderTint)

        // Pull-refresh indicator
        FluidPullRefreshIndicator(
            refreshing = isRefreshing,
            state = pullRefreshState,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 70.dp),
            color = MaterialTheme.colorScheme.primary,
            lightBackground = lightHeader
        )

        // ── LAYER 2: Floating Top Bar with Progressive Fog ──
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .height(68.dp)
                .background(
                    if (lightHeader) Brush.verticalGradient(
                        0.00f to headerFog,
                        0.55f to headerFog,
                        0.76f to headerFog.copy(alpha = 0.76f),
                        1.00f to headerFog.copy(alpha = 0f)
                    ) else Brush.verticalGradient(
                        0.00f to headerFog.copy(alpha = 0.96f),
                        0.60f to headerFog.copy(alpha = 0.70f),
                        1.00f to Color.Transparent
                    )
                )
        ) {
            // Continuous half-pill black fog backdrop (C1-smooth shader SDF, cut flat at left bezel, zero banding or outlines)
            val pillDensity = LocalDensity.current
            val logoFogColor = headerFog
            val pillFogConfig = remember(pillDensity, logoFogColor) {
                val xCenterPx = with(pillDensity) { 29.dp.roundToPx().toFloat() }
                val yCenterPx = with(pillDensity) { 27.dp.toPx() }
                val rPx = with(pillDensity) { 28.dp.toPx() }

                val leftBrush = Brush.verticalGradient(
                    0.000f to Color.Transparent,
                    0.010f to logoFogColor.copy(alpha = 0.03f),
                    0.030f to logoFogColor.copy(alpha = 0.10f),
                    0.055f to logoFogColor.copy(alpha = 0.24f),
                    0.090f to logoFogColor.copy(alpha = 0.45f),
                    0.130f to logoFogColor.copy(alpha = 0.68f),
                    0.175f to logoFogColor.copy(alpha = 0.86f),
                    0.225f to logoFogColor.copy(alpha = 0.96f),
                    0.275f to logoFogColor,
                    0.725f to logoFogColor,
                    0.775f to logoFogColor.copy(alpha = 0.96f),
                    0.825f to logoFogColor.copy(alpha = 0.86f),
                    0.870f to logoFogColor.copy(alpha = 0.68f),
                    0.910f to logoFogColor.copy(alpha = 0.45f),
                    0.945f to logoFogColor.copy(alpha = 0.24f),
                    0.970f to logoFogColor.copy(alpha = 0.10f),
                    0.990f to logoFogColor.copy(alpha = 0.03f),
                    1.000f to Color.Transparent,
                    startY = yCenterPx - rPx,
                    endY = yCenterPx + rPx
                )
                val rightBrush = Brush.radialGradient(
                    0.00f to logoFogColor,
                    0.45f to logoFogColor,
                    0.55f to logoFogColor.copy(alpha = 0.96f),
                    0.65f to logoFogColor.copy(alpha = 0.86f),
                    0.74f to logoFogColor.copy(alpha = 0.68f),
                    0.82f to logoFogColor.copy(alpha = 0.45f),
                    0.89f to logoFogColor.copy(alpha = 0.24f),
                    0.94f to logoFogColor.copy(alpha = 0.10f),
                    0.98f to logoFogColor.copy(alpha = 0.03f),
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
                        if (lightHeader) return@drawBehind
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
                lightMode = lightHeader,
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
                    .background(homeHeaderControlSurface)
                    .border(1.dp, homeHeaderInk.copy(alpha = 0.12f), CircleShape)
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
                        tint = homeHeaderInk.copy(alpha = 0.85f),
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }

        // The coffee action inherits the original Home bell's morph origin and timing.
        HomeSupportMorph(topPadding = 6.dp, endPadding = 66.dp)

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

        PlaybackSmoothnessTipDialog(
            visible = showPlaybackSmoothnessTip && !showLoginDialog,
            onConfirm = {
                viewModel.markPlaybackSmoothnessTipSeen()
                showPlaybackSmoothnessTip = false
            }
        )

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = LocalBottomChromeClearance.current)
        )
    }
}


@Composable
private fun PlaybackSmoothnessTipDialog(
    visible: Boolean,
    onConfirm: () -> Unit,
) {
    var isDialogWindowPresent by remember { mutableStateOf(visible) }
    var isVisible by remember { mutableStateOf(false) }
    var remainingSeconds by remember { androidx.compose.runtime.mutableIntStateOf(3) }

    LaunchedEffect(visible) {
        if (visible) {
            remainingSeconds = 3
            isDialogWindowPresent = true
            androidx.compose.runtime.withFrameNanos { }
            isVisible = true
            while (remainingSeconds > 0) {
                kotlinx.coroutines.delay(1_000L)
                remainingSeconds--
            }
        } else {
            isVisible = false
            kotlinx.coroutines.delay(240L)
            isDialogWindowPresent = false
        }
    }

    if (!isDialogWindowPresent) return

    val canDismiss = remainingSeconds == 0
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.SideEffect {
        val window = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        if (window != null) {
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                window.setBackgroundBlurRadius(80)
            }
        }
    }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = { if (canDismiss) onConfirm() },
        properties = androidx.compose.ui.window.DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = canDismiss,
            dismissOnClickOutside = false,
        )
    ) {
        val cardShape = RoundedCornerShape(32.dp)
        val cardBg = ObsidianChrome.neutral(Color.Black, com.varun.obsidian.core.components.LightModalStyle.surface)
        val cardBorder = ObsidianChrome.neutral(Color.White.copy(alpha = 0.10f), com.varun.obsidian.core.components.LightModalStyle.border)
        val titleColor = ObsidianChrome.neutral(Color.White, com.varun.obsidian.core.components.LightModalStyle.title)
        val bodyColor = ObsidianChrome.neutral(Color.White.copy(alpha = 0.78f), com.varun.obsidian.core.components.LightModalStyle.supporting)
        val quietColor = ObsidianChrome.neutral(Color.White.copy(alpha = 0.52f), com.varun.obsidian.core.components.LightModalStyle.quiet)
        val iconBadgeBg = ObsidianChrome.neutral(Color(0xFF1A1A1F), Color(0xFFEDE8DF))
        val calloutBg = ObsidianChrome.neutral(Color(0xFF141418), com.varun.obsidian.core.components.LightModalStyle.disabled)
        val buttonBg = ObsidianChrome.neutral(Color.White, com.varun.obsidian.core.components.LightModalStyle.title)
        val buttonText = ObsidianChrome.neutral(Color.Black, Color.White)
        val disabledBtnBg = ObsidianChrome.neutral(Color.White.copy(alpha = 0.12f), Color.Black.copy(alpha = 0.08f))
        val disabledBtnText = ObsidianChrome.neutral(Color.White.copy(alpha = 0.55f), com.varun.obsidian.core.components.LightModalStyle.quiet)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.42f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = canDismiss,
                    onClick = onConfirm
                )
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center
        ) {
            AnimatedVisibility(
                visible = isVisible,
                enter = fadeIn(tween(240)) + androidx.compose.animation.scaleIn(
                    initialScale = 0.92f,
                    animationSpec = spring(dampingRatio = 0.80f, stiffness = Spring.StiffnessMediumLow)
                ),
                exit = fadeOut(tween(180)) + androidx.compose.animation.scaleOut(
                    targetScale = 0.94f,
                    animationSpec = tween(180)
                )
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 460.dp)
                        .clip(cardShape)
                        .background(cardBg)
                        .border(1.dp, cardBorder, cardShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {}
                        )
                        .padding(horizontal = 24.dp, vertical = 24.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(CircleShape)
                                .background(iconBadgeBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MusicNote,
                                contentDescription = null,
                                tint = titleColor,
                                modifier = Modifier.size(24.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        Text(
                            text = "Smooth Playback Tip",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 19.sp
                            ),
                            color = titleColor,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        Text(
                            text = "For the smoothest, uninterrupted listening, we recommend Standard/Original audio instead of Lossless addons or Native Lossless.",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = 14.sp,
                                lineHeight = 20.sp
                            ),
                            color = bodyColor,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(14.dp))

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(calloutBg)
                                .padding(horizontal = 16.dp, vertical = 14.dp)
                        ) {
                            Text(
                                text = "Lossless streams use more data and rely on external provider servers. On slower internet or busy servers, tracks may buffer longer or occasionally play silent audio.",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp
                                ),
                                color = bodyColor,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Text(
                            text = "You can change audio quality or addons anytime in Settings → Audio Quality.",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 12.sp,
                                lineHeight = 17.sp
                            ),
                            color = quietColor,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(20.dp))

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .clip(CircleShape)
                                .background(if (canDismiss) buttonBg else disabledBtnBg)
                                .then(
                                    if (canDismiss) {
                                        Modifier
                                            .pressableScale(0.96f)
                                            .clickable(onClick = onConfirm)
                                    } else {
                                        Modifier
                                    }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            AnimatedContent(
                                targetState = remainingSeconds,
                                transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(120)) },
                                label = "playback_tip_countdown"
                            ) { sec ->
                                Text(
                                    text = if (sec > 0) "OK (${sec}s)" else "OK",
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 15.sp
                                    ),
                                    color = if (sec > 0) disabledBtnText else buttonText
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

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
                        .background(MaterialTheme.obsidian.accentPrimary)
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
                contentPadding = PaddingValues(top = 58.dp, bottom = LocalBottomChromeClearance.current)
            ) {
                if (hasOfflinePlaylists) {
                    item(key = "shelf_offline_downloaded_playlists") {
                        Column(
                            modifier = Modifier
                                .elasticListOverscrollItem(listOverscroll, "shelf_offline_downloaded_playlists")
                                .padding(bottom = 26.dp)
                        ) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                        Text(
                            text = "Downloaded Playlists",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 22.sp
                            ),
                            color = MaterialTheme.obsidian.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Available offline",
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                            color = MaterialTheme.obsidian.textSecondary,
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
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(MaterialTheme.obsidian.bgCanvas)
                            .obsidianClickable(onClick = onToggle)
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = shelf.title,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp
                            ),
                            color = MaterialTheme.obsidian.textPrimary,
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
                        .background(MaterialTheme.obsidian.bgSurfaceElevated),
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
                    color = MaterialTheme.obsidian.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${folder.tracks.size} downloaded",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.obsidian.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun LoadingMoreShelfShimmer() {
    HomeAlbumShelfPlaceholder()
}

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
    Column(modifier = Modifier.padding(bottom = if (showHeader) (if (ObsidianChrome.lightMode) 32.dp else 28.dp) else 4.dp)) {
        if (showHeader) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            ) {
                Text(
                    text = shelf.title,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp
                    ),
                    color = MaterialTheme.obsidian.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 13.sp
                    ),
                    color = MaterialTheme.obsidian.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(if (ObsidianChrome.lightMode) 8.dp else 12.dp))
        }

        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val columnWidth = minOf(maxWidth * 0.88f, 380.dp)
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(if (ObsidianChrome.lightMode) 8.dp else 14.dp)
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
    val isLikedSongs = (track.browseId ?: track.videoId) in listOf("LM", "VLLM")
    val displayTitle = if (isLikedSongs) LIKED_SONGS_TITLE else track.title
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
            .padding(vertical = if (ObsidianChrome.lightMode) 4.dp else 5.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.obsidian.bgSurfaceElevated),
            contentAlignment = Alignment.Center
        ) {
            val context = LocalContext.current
            if (isLikedSongs) {
                LikedSongsCover(Modifier.fillMaxSize())
            } else if (track.thumbnailUrl.isNotBlank()) {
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
                    tint = MaterialTheme.obsidian.textSecondary,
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
                text = displayTitle,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = if (isCurrent) MaterialTheme.obsidian.accentPrimary else MaterialTheme.obsidian.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = track.artist,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 13.sp
                ),
                color = MaterialTheme.obsidian.textSecondary,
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
    Column(modifier = Modifier.padding(bottom = if (showHeader) (if (ObsidianChrome.lightMode) 32.dp else 26.dp) else 4.dp)) {
        if (showHeader) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text(
                    text = shelf.title,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 22.sp
                    ),
                    color = MaterialTheme.obsidian.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (shelf.subtitle.isNotBlank()) {
                    Text(
                        text = shelf.subtitle,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 13.sp
                        ),
                        color = MaterialTheme.obsidian.textSecondary,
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
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(if (ObsidianChrome.lightMode) 8.dp else 14.dp)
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
            .background(MaterialTheme.obsidian.bgSurfaceElevated)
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
                tint = MaterialTheme.obsidian.textSecondary,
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
                color = Color.White,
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
    Column(modifier = Modifier.padding(bottom = if (showHeader) (if (ObsidianChrome.lightMode) 32.dp else 26.dp) else 4.dp)) {
        if (showHeader) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text(
                    text = shelf.title,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 22.sp
                    ),
                    color = MaterialTheme.obsidian.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (shelf.subtitle.isNotBlank()) {
                    Text(
                        text = shelf.subtitle,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 13.sp
                        ),
                        color = MaterialTheme.obsidian.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(if (ObsidianChrome.lightMode) 8.dp else 14.dp)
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
                            .background(MaterialTheme.obsidian.bgSurfaceElevated),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.MusicNote,
                            contentDescription = null,
                            tint = Color(0xFF334155),
                            modifier = Modifier.size(36.dp)
                        )
                        if ((track.browseId ?: track.videoId) in listOf("LM", "VLLM")) {
                            LikedSongsCover(Modifier.fillMaxSize())
                        } else if (track.thumbnailUrl.isNotEmpty()) {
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
                            text = if ((track.browseId ?: track.videoId) in listOf("LM", "VLLM")) LIKED_SONGS_TITLE else track.title,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.Bold, fontSize = 15.sp
                            ),
                            color = if (isCurrent) MaterialTheme.obsidian.accentPrimary else MaterialTheme.obsidian.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Artist",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.obsidian.textSecondary,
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
                                    text = if ((track.browseId ?: track.videoId) in listOf("LM", "VLLM")) LIKED_SONGS_TITLE else track.title,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = if (isCurrent) MaterialTheme.obsidian.accentPrimary else MaterialTheme.obsidian.textPrimary,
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
                                    color = MaterialTheme.obsidian.textSecondary,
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
    val light = ObsidianChrome.lightMode
    val gap = if (light) 8.dp else 14.dp
    val token = MaterialTheme.obsidian.bgSurfaceElevated
    LazyColumn(
        modifier = Modifier.fillMaxSize().semantics { contentDescription = "Loading" },
        contentPadding = PaddingValues(top = 58.dp, bottom = LocalBottomChromeClearance.current),
        userScrollEnabled = false,
    ) {
        item(key = "loading_quick_picks") {
            Column(Modifier.padding(bottom = if (light) 32.dp else 28.dp)) {
                HomeShelfLoadingHeading(140.dp, if (light) 8.dp else 12.dp)
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val columnWidth = minOf(maxWidth * 0.88f, 380.dp)
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(gap),
                        userScrollEnabled = false,
                    ) {
                        items(2) {
                            Column(Modifier.width(columnWidth)) {
                                repeat(4) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = if (light) 4.dp else 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(Modifier.size(48.dp).background(token, RoundedCornerShape(8.dp)))
                                        Spacer(Modifier.width(14.dp))
                                        Column(Modifier.weight(1f)) {
                                            Box(Modifier.fillMaxWidth(0.57f).height(20.dp).background(token, RoundedCornerShape(4.dp)))
                                            Spacer(Modifier.height(2.dp))
                                            Box(Modifier.fillMaxWidth(0.33f).height(16.dp).background(token, RoundedCornerShape(4.dp)))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        item(key = "loading_featured") {
            Column(Modifier.padding(bottom = if (light) 32.dp else 26.dp)) {
                HomeShelfLoadingHeading(160.dp, 10.dp)
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val config = LocalConfiguration.current
                    val cardWidth = if (config.screenWidthDp > config.screenHeightDp) {
                        minOf(maxWidth * 0.34f, (config.screenHeightDp * 0.50f).dp, 240.dp).coerceAtLeast(150.dp)
                    } else minOf(maxWidth * 0.72f, 320.dp)
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(gap),
                        userScrollEnabled = false,
                    ) {
                        items(3) {
                            Box(Modifier.width(cardWidth).aspectRatio(0.92f).background(token, RoundedCornerShape(18.dp)),
                                contentAlignment = Alignment.BottomStart) {
                                Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) {
                                    Box(Modifier.fillMaxWidth(0.60f).height(20.dp).background(MaterialTheme.obsidian.bgSurface, RoundedCornerShape(4.dp)))
                                    Spacer(Modifier.height(2.dp))
                                    Box(Modifier.fillMaxWidth(0.34f).height(16.dp).background(MaterialTheme.obsidian.bgSurface, RoundedCornerShape(4.dp)))
                                }
                            }
                        }
                    }
                }
            }
        }
        item(key = "loading_album_shelf") { HomeAlbumShelfPlaceholder() }
    }
}

@Composable
private fun HomeShelfLoadingHeading(width: androidx.compose.ui.unit.Dp, after: androidx.compose.ui.unit.Dp) {
    val token = MaterialTheme.obsidian.bgSurfaceElevated
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Box(Modifier.width(width).height(24.dp).background(token, RoundedCornerShape(6.dp)))
        Spacer(Modifier.height(2.dp))
        Box(Modifier.width(width * 0.60f).height(16.dp).background(token, RoundedCornerShape(4.dp)))
    }
    Spacer(Modifier.height(after))
}

@Composable
private fun HomeAlbumShelfPlaceholder() {
    val light = ObsidianChrome.lightMode
    val token = MaterialTheme.obsidian.bgSurfaceElevated
    Column(Modifier.padding(bottom = if (light) 32.dp else 26.dp)) {
        HomeShelfLoadingHeading(160.dp, 10.dp)
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(if (light) 8.dp else 14.dp),
            userScrollEnabled = false,
        ) {
            items(4) {
                Column(Modifier.width(148.dp)) {
                    Box(Modifier.size(148.dp).background(token, RoundedCornerShape(12.dp)))
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.width(112.dp).height(20.dp).background(token, RoundedCornerShape(4.dp)))
                    Spacer(Modifier.height(2.dp))
                    Box(Modifier.width(74.dp).height(16.dp).background(token, RoundedCornerShape(4.dp)))
                }
            }
        }
    }
}


@Composable
private fun HomeScreenError(message: String, onRetry: () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.obsidian.textSecondary
            )
            Spacer(modifier = Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
                    .obsidianClickable { onRetry() }
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = Color.White)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Retry", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

internal val homeHeaderControlSurface: Color
    get() = ObsidianChrome.neutral(Color(0xFF18181B), Color(0xFFF0F0F2))

internal val homeHeaderInk: Color
    get() = ObsidianChrome.neutral(Color.White, Color(0xFF1C1D20))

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
                        (if (ObsidianChrome.lightMode) 0.025f else 0.05f) to Color.Black,
                        (if (ObsidianChrome.lightMode) 0.97f else 0.92f) to Color.Black,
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
                val categoryFeedback = rememberSelectionFeedback()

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

                // Preserve the original chip colors independently of the screen-wide palette.
                val backgroundColor by animateColorAsState(
                    targetValue = if (isSelected) ObsidianChrome.neutral(Color.White, Color(0xFFE0E1E5)) else homeHeaderControlSurface,
                    animationSpec = tween(durationMillis = 150),
                    label = "cat_bg_${category.name}"
                )
                val textColor by animateColorAsState(
                    targetValue = if (isSelected) ObsidianChrome.neutral(Color.Black, Color(0xFF1C1D20)) else homeHeaderInk,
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
                        .lightChromeOutline(RoundedCornerShape(17.dp), emphasized = isSelected)
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null
                        ) {
                            if (!isSelected) {
                                categoryFeedback()
                                onSelectCategory(category)
                            }
                        }
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = category.name,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 13.5.sp,
                            lineHeight = 20.sp,
                            letterSpacing = 0.25.sp,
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
