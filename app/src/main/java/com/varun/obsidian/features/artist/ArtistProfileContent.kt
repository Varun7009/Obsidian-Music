package com.varun.obsidian.features.artist

import com.varun.obsidian.theme.LocalBottomChromeClearance
import com.varun.obsidian.theme.ObsidianLayout
import com.varun.obsidian.theme.ObsidianChrome
import com.varun.obsidian.theme.ReportLightDetailTint
import com.varun.obsidian.core.ui.backdropSource
import com.varun.obsidian.core.components.detailBackGlass
import com.varun.obsidian.core.components.detailBackGlassSource
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaCodecList
import android.os.Build
import android.view.TextureView
import android.view.ViewGroup
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.Lifecycle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.varun.obsidian.features.player.CanvasVideoConfig
import com.varun.obsidian.features.player.LocalFullPlayerCovered
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.SuccessResult
import coil.size.Scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import coil.compose.AsyncImagePainter
import com.varun.obsidian.core.ui.FrostedGlassBox
import com.varun.obsidian.core.ui.LocalHazeState
import com.varun.obsidian.core.ui.optimizedHazeEffect
import com.varun.obsidian.core.components.obsidianClickable
import com.varun.obsidian.core.components.pressableScale
import com.varun.obsidian.core.components.tapHapticClickable
import com.varun.obsidian.core.utils.landscapeSafeHorizontalPadding
import androidx.compose.runtime.CompositionLocalProvider
import coil.request.ImageRequest
import com.varun.obsidian.core.artwork.MotionArtistArt
import com.varun.obsidian.core.artwork.MotionArtistArtRepository
import com.varun.obsidian.core.shows.ArtistShow
import com.varun.obsidian.core.shows.ArtistShowsRepository
import com.varun.obsidian.core.components.TrackActionRow
import com.varun.obsidian.core.components.elasticGridOverscrollItem
import com.varun.obsidian.core.components.elasticListOverscrollItem
import com.varun.obsidian.core.components.rememberElasticGridOverscroll
import com.varun.obsidian.core.components.rememberElasticListOverscroll
import com.varun.obsidian.theme.SectionHeadingFontFamily
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.utils.ArtworkUtils
import com.varun.obsidian.core.utils.ObsidianLog
import com.varun.obsidian.features.player.captureLandscapeCroppedBitmap
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.hazeEffect
import kotlin.math.roundToInt

internal object ArtistProfileGeometry {
    val titleOverlap = 20.dp
    val titleHorizontalPadding = 24.dp
    val titleVerticalPadding = 14.dp
    val actionHorizontalPadding = 20.dp
    val actionVerticalPadding = 14.dp
    val actionGap = 22.dp
    val outerActionSize = 50.dp
    val playActionSize = 56.dp
    val afterActions = 10.dp
    val sectionHeadingGutter = 18.dp
    val sectionHeadingTop = 6.dp
    val sectionHeadingBottom = 12.dp
    val songArtworkSize = 48.dp
    val songArtworkGap = 12.dp
    val songArtworkRadius = 8.dp
    val songHorizontalPadding = 4.dp
    val songVerticalPadding = 5.dp
    val backGutter = 16.dp
    val backTop = 12.dp
    val backFace = 42.dp

    fun heroHeight(widthDp: Int, heightDp: Int): Dp =
        (widthDp.dp / 0.82f).coerceAtMost(heightDp.dp * 0.54f)

    fun songsColumnWidth(widthDp: Int): Dp =
        (widthDp.dp - 44.dp).coerceIn(0.dp, 360.dp)
}

// ---- Palette Dark Adaptation (Obsidian Spec) ----
private fun Color.withHsl(
    saturation: (Float) -> Float = { it },
    lightness: (Float) -> Float = { it },
): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(this.toArgb(), hsl)
    hsl[1] = saturation(hsl[1]).coerceIn(0f, 1f)
    hsl[2] = lightness(hsl[2]).coerceIn(0f, 1f)
    return Color(ColorUtils.HSLToColor(hsl))
}

private fun adaptedArtworkSaturation(source: Float, minimum: Float, maximum: Float): Float {
    val saturation = source.coerceIn(0f, 1f)
    return if (saturation < 0.12f) {
        saturation
    } else {
        saturation.coerceIn(minimum, maximum)
    }
}

/**
 * Clamps lightness to deep dark levels (0.10f) so the page never washes out white,
 * even when the artist photo has a pure white or bright background.
 */
private fun darkAdapt(color: Color): Color {
    return color.withHsl(
        saturation = { adaptedArtworkSaturation(it, minimum = 0.18f, maximum = 0.55f) },
        lightness = { 0.10f }
    )
}

/**
 * Mid-toned wash dissolving hero into dynamicBg.
 */
private fun washAdapt(color: Color): Color {
    return color.withHsl(
        saturation = { adaptedArtworkSaturation(it, minimum = 0.16f, maximum = 0.50f) },
        lightness = { it.coerceIn(0.14f, 0.22f) }
    )
}

/**
 * Bright, vibrant accent color that is always clearly legible against dark surfaces.
 */
private fun accentAdapt(color: Color): Color {
    return color.withHsl(
        saturation = { adaptedArtworkSaturation(it, minimum = 0.55f, maximum = 1f) },
        lightness = { it.coerceIn(0.65f, 0.85f) }
    )
}

fun extractThemeColor(sourceBitmap: Bitmap): Color {
    return try {
        val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            sourceBitmap.config == Bitmap.Config.HARDWARE
        ) {
            sourceBitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return Color(0xFF000000)
        } else {
            sourceBitmap
        }

        if (bitmap.isRecycled) return Color(0xFF000000)

        var r = 0L
        var g = 0L
        var b = 0L
        var count = 0

        val startY = (bitmap.height * 0.8).toInt()
        val endY = bitmap.height
        val step = maxOf(1, bitmap.width / 20)
        val yStep = maxOf(1, (endY - startY) / 10)

        for (x in 0 until bitmap.width step step) {
            for (y in startY until endY step yStep) {
                val pixel = bitmap.getPixel(x, y)
                r += android.graphics.Color.red(pixel)
                g += android.graphics.Color.green(pixel)
                b += android.graphics.Color.blue(pixel)
                count++
            }
        }
        if (count == 0) return Color(0xFF000000)

        val avgR = (r / count) * 0.4f
        val avgG = (g / count) * 0.4f
        val avgB = (b / count) * 0.4f

        Color(avgR / 255f, avgG / 255f, avgB / 255f, 1f)
    } catch (e: Exception) {
        Color(0xFF000000)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SharedArtistProfileContent(
    artistName: String,
    artistImageUrl: String,
    results: List<SearchResult>,
    latestRelease: SearchResult?,
    albums: List<SearchResult>,
    singles: List<SearchResult> = emptyList(),
    featuredOn: List<SearchResult> = emptyList(),
    similarArtists: List<SearchResult> = emptyList(),
    loadingTrackId: String? = null,
    description: String? = null,
    subscriberCountText: String? = null,
    monthlyListenerCount: String? = null,
    viewsText: String? = null,
    currentTrackId: String? = null,
    isPlaying: Boolean = false,
    isFavorite: Boolean = false,
    onFavoriteClick: () -> Unit = {},
    onBackClick: () -> Unit,
    onTrackClick: (SearchResult) -> Unit,
    onShuffleClick: () -> Unit,
    onAlbumClick: (String) -> Unit,
    onArtistClick: ((String) -> Unit)? = null
) {
    // Motion Art lookup for hero photo, transparent title logo, and palette colors
    val motionArtUpdates by MotionArtistArtRepository.updates.collectAsState()
    var motionArt by remember(artistName, motionArtUpdates) {
        mutableStateOf(MotionArtistArtRepository.cached(artistName))
    }
    LaunchedEffect(artistName) {
        motionArt = MotionArtistArtRepository.artFor(artistName) ?: motionArt
    }

    val lightDetail = ObsidianChrome.lightMode
    val paletteContext = LocalContext.current
    val artworkUrl = motionArt?.heroUrl?.takeIf { it.isNotBlank() } ?: artistImageUrl
    val motionTone = remember(motionArt) {
        motionArt?.let { chooseLightArtistTone(Color(it.background), it.keyColor?.let(::Color), Color(it.accent)) }
    }
    var stillArtworkTone by remember(artistName, artworkUrl, lightDetail) { mutableStateOf<Color?>(null) }
    LaunchedEffect(artworkUrl, lightDetail, motionTone) {
        if (!lightDetail || motionTone != null || artworkUrl.isNullOrBlank()) return@LaunchedEffect
        // A small independent decode avoids reading/copying the high-resolution hardware hero.
        val request = ImageRequest.Builder(paletteContext)
            .data(artworkUrl)
            .size(80, 80)
            .scale(Scale.FIT)
            .allowHardware(false)
            .build()
        val drawable = (paletteContext.imageLoader.execute(request) as? SuccessResult)?.drawable
        val bitmap = (drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap ?: return@LaunchedEffect
        stillArtworkTone = withContext(Dispatchers.Default) {
            if (bitmap.isRecycled || bitmap.width == 0 || bitmap.height == 0) return@withContext null
            val stepX = (bitmap.width / 16).coerceAtLeast(1)
            val stepY = (bitmap.height / 16).coerceAtLeast(1)
            val samples = ArrayList<Int>(18 * 18)
            for (y in stepY / 2 until bitmap.height step stepY) {
                for (x in stepX / 2 until bitmap.width step stepX) {
                    samples.add(bitmap.getPixel(x, y))
                }
            }
            sampleLightArtistTone(samples)
        }
    }
    val lightPalette = remember(lightDetail, motionTone, stillArtworkTone) {
        if (lightDetail) lightArtistPalette(motionTone ?: stillArtworkTone, ObsidianChrome.lightBase, ObsidianChrome.lightInk)
        else null
    }
    val dynamicBg = lightPalette?.body
        ?: remember(motionArt) { motionArt?.let { darkAdapt(Color(it.background)) } ?: Color(0xFF000000) }
    ReportLightDetailTint(dynamicBg)
    val dynamicAccent = lightPalette?.accent ?: remember(motionArt) {
        motionArt?.let { accentAdapt(Color(it.accent)) } ?: Color.White
    }
    val playColor = remember(motionArt) {
        motionArt?.keyColor?.let { Color(it) } ?: Color.White
    }
    val wash = lightPalette?.hero ?: remember(motionArt, dynamicBg) {
        motionArt?.let { washAdapt(Color(it.background)) } ?: dynamicBg.copy(alpha = 0.95f)
    }

    val configuration = LocalConfiguration.current
    val artHeight = ArtistProfileGeometry.heroHeight(configuration.screenWidthDp, configuration.screenHeightDp)
    val listState = rememberLazyListState()
    val artHeightPx = with(LocalDensity.current) { artHeight.toPx() }
    val pageHazeState = remember { HazeState() }
    var showAllSection by remember(artistName) { mutableStateOf<Pair<String, List<SearchResult>>?>(null) }

    val showsUpdates by ArtistShowsRepository.updates.collectAsState()
    var showsResult by remember(artistName, showsUpdates) {
        mutableStateOf(ArtistShowsRepository.cached(artistName))
    }
    LaunchedEffect(artistName) {
        showsResult = ArtistShowsRepository.showsFor(artistName) ?: showsResult
    }
    var selectedShowState by remember(artistName) { mutableStateOf<Pair<ArtistShow, Rect?>?>(null) }
    var isShowOverlayExpanded by remember(artistName) { mutableStateOf(false) }
    var rootBoxCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val heroUrl = remember(motionArt, artistImageUrl) {
        motionArt?.heroUrl ?: artistImageUrl
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(dynamicBg)
            .onGloballyPositioned { rootBoxCoords = it }
    ) {
        CompositionLocalProvider(LocalHazeState provides pageHazeState) {
        val headerOffset = remember {
            derivedStateOf {
                if (listState.firstVisibleItemIndex == 0) {
                    -listState.firstVisibleItemScrollOffset.toFloat()
                } else {
                    -artHeightPx * 2f
                }
            }
        }

        // Inner Box that acts as hazeSource for the entire screen (hero image + scrolling list items)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .detailBackGlassSource(pageHazeState)
                .background(dynamicBg)
        ) {
            // ---- 1. PARALLAX HERO BACKDROP ----
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(artHeight)
                    .offset { IntOffset(0, headerOffset.value.roundToInt()) }
            ) {
                val context = LocalContext.current
                AsyncImage(
                    model = remember(heroUrl) {
                        ArtworkUtils.buildHeroImageModel(context, heroUrl)
                    },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.TopCenter,
                    modifier = Modifier.fillMaxSize()
                )

                // Looping Motion Artwork Canvas
                val canvasVideoUrl = motionArt?.videoUrl
                if (!canvasVideoUrl.isNullOrBlank()) {
                    val isCovered = com.varun.obsidian.features.player.LocalFullPlayerCoveredState.current?.value
                        ?: LocalFullPlayerCovered.current
                    ArtistCanvasPlayer(
                        videoUrl = canvasVideoUrl,
                        isPlaying = !isCovered,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                // Soft blurred foot merge (Obsidian aesthetic - active only when no canvas video,
                // because a still blurred over a moving video would freeze the bottom of the video)
                val softenFoot = canvasVideoUrl.isNullOrBlank() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                if (softenFoot) {
                    AsyncImage(
                        model = remember(heroUrl) {
                            ArtworkUtils.buildHeroImageModel(context, heroUrl)
                        },
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        alignment = Alignment.TopCenter,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                            .drawWithContent {
                                drawContent()
                                drawRect(
                                    brush = Brush.verticalGradient(
                                        0.35f to Color.Transparent,
                                        0.75f to Color.Black
                                    ),
                                    blendMode = BlendMode.DstIn
                                )
                            }
                            .blur(48.dp)
                    )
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

                // Smooth gradient dissolving hero into the palette wash
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            if (lightDetail) Brush.verticalGradient(
                                0.36f to Color.Transparent,
                                0.62f to wash.copy(alpha = 0.42f),
                                0.80f to wash.copy(alpha = 0.91f),
                                0.94f to dynamicBg.copy(alpha = 0.99f),
                                1.00f to dynamicBg,
                            ) else Brush.verticalGradient(
                                0.40f to Color.Transparent,
                                0.65f to wash.copy(alpha = 0.35f),
                                0.82f to wash.copy(alpha = 0.75f),
                                0.95f to dynamicBg.copy(alpha = 0.95f),
                                1.00f to dynamicBg,
                            )
                        )
                )
            }

            // ---- 2. MAIN SCROLLABLE CONTENT ----
            val listOverscroll = rememberElasticListOverscroll(
                listState = listState,
                headerCount = if (results.isNotEmpty()) 2 else 1
            )
            CompositionLocalProvider(LocalOverscrollFactory provides listOverscroll.factory) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .landscapeSafeHorizontalPadding(),
                contentPadding = PaddingValues(bottom = LocalBottomChromeClearance.current)
            ) {
                // Header Spacer & Logo / Name
                item(key = "artist_header") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(artHeight + ArtistProfileGeometry.titleOverlap),
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        val logoUrl = motionArt?.logoUrl
                        var logoLoaded by remember(logoUrl) { mutableStateOf(false) }

                        if (motionArt != null && logoUrl != null) {
                            val aspect = motionArt!!.logoAspect.coerceIn(0.4f, 6f)
                            val maxLogoHeight = artHeight * 0.38f
                            val context = LocalContext.current
                            val logoRequest = remember(logoUrl) {
                                ImageRequest.Builder(context)
                                    .data(logoUrl)
                                    .size(coil.size.Size.ORIGINAL)
                                    .build()
                            }

                            AsyncImage(
                                model = logoRequest,
                                contentDescription = artistName,
                                colorFilter = if (lightDetail) androidx.compose.ui.graphics.ColorFilter.tint(ObsidianChrome.lightInk) else null,
                                contentScale = ContentScale.Fit,
                                onState = { state ->
                                    if (state is AsyncImagePainter.State.Success) {
                                        logoLoaded = true
                                    }
                                },
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 18.dp)
                                    .then(
                                        if (lightDetail) Modifier.background(
                                            Brush.verticalGradient(listOf(dynamicBg.copy(alpha = 0.80f), dynamicBg.copy(alpha = 0.97f))),
                                            RoundedCornerShape(18.dp)
                                        ).padding(8.dp) else Modifier
                                    )
                                    .layout { measurable, constraints ->
                                        val widest = constraints.maxWidth * 0.78f
                                        val height = minOf(widest / aspect, maxLogoHeight.toPx()).roundToInt()
                                        val width = (height * aspect).roundToInt()
                                        val placeable = measurable.measure(Constraints.fixed(width, height))
                                        layout(width, height) { placeable.place(0, 0) }
                                    }
                            )
                        }

                        if (!logoLoaded) {
                            Text(
                                text = artistName,
                                style = MaterialTheme.typography.displayMedium.copy(
                                    fontWeight = FontWeight.Black,
                                    letterSpacing = (-1.0).sp
                                ),
                                color = ObsidianChrome.detailInk,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(horizontal = ArtistProfileGeometry.titleHorizontalPadding, vertical = ArtistProfileGeometry.titleVerticalPadding)
                            )
                        }
                    }
                }

                // ---- 3. ACTION ROW (Translucent Buttons) ----
                if (results.isNotEmpty()) {
                    item(key = "artist_actions") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = ArtistProfileGeometry.actionHorizontalPadding, vertical = ArtistProfileGeometry.actionVerticalPadding),
                            horizontalArrangement = Arrangement.spacedBy(ArtistProfileGeometry.actionGap, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Shuffle Button
                            Box(
                                modifier = Modifier
                                    .size(ArtistProfileGeometry.outerActionSize)
                                    .clip(CircleShape)
                                    .background(ObsidianChrome.detailInk.copy(alpha = 0.16f), CircleShape)
                                    .pressableScale(hapticsEnabled = false)
                                    .tapHapticClickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = onShuffleClick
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

                            // Play Button
                            Box(
                                modifier = Modifier
                                    .size(ArtistProfileGeometry.playActionSize)
                                    .shadow(
                                        elevation = 8.dp,
                                        shape = CircleShape,
                                        spotColor = playColor.copy(alpha = 0.50f),
                                        ambientColor = Color.Black.copy(alpha = 0.40f)
                                    )
                                    .clip(CircleShape)
                                    .background(playColor)
                                    .clickable { results.firstOrNull()?.let { onTrackClick(it) } },
                                contentAlignment = Alignment.Center
                            ) {
                                val playIconTint = if (playColor.luminance() > 0.35f) Color.Black else Color.White
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = "Play",
                                    tint = playIconTint,
                                    modifier = Modifier.size(34.dp)
                                )
                            }

                            // Favorite / Subscribe Button
                            Box(
                                modifier = Modifier
                                    .size(ArtistProfileGeometry.outerActionSize)
                                    .clip(CircleShape)
                                    .background(
                                        if (isFavorite) Color(0xFFFFD700).copy(alpha = 0.20f)
                                        else ObsidianChrome.detailInk.copy(alpha = 0.16f),
                                        CircleShape
                                    )
                                    .pressableScale(hapticsEnabled = false)
                                    .tapHapticClickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = onFavoriteClick
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                    contentDescription = "Favorite",
                                    tint = if (isFavorite) Color(0xFFFFD700) else ObsidianChrome.detailInk,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(ArtistProfileGeometry.afterActions))
                    }
                }

                // ---- 4. TOP RELEASE CARD (Translucent Card) ----
                if (latestRelease != null) {
                    item(key = "top_release_card") {
                        Column(modifier = Modifier.elasticListOverscrollItem(listOverscroll, "top_release_card")) {
                            val context = LocalContext.current
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 18.dp, vertical = 6.dp)
                                    .clip(RoundedCornerShape(22.dp))
                                    .background(ObsidianChrome.detailInk.copy(alpha = 0.08f))
                                    .border(1.dp, ObsidianChrome.detailInk.copy(alpha = 0.12f), RoundedCornerShape(22.dp))
                                    .clickable { onTrackClick(latestRelease) }
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AsyncImage(
                                    model = remember(latestRelease.thumbnailUrl) {
                                        ArtworkUtils.buildFastThumbnailModel(context, latestRelease.thumbnailUrl, 240)
                                    },
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(82.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(ObsidianChrome.detailInk.copy(alpha = 0.08f))
                                )

                                Spacer(Modifier.width(14.dp))

                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = "Latest Release",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontFamily = SectionHeadingFontFamily,
                                            fontWeight = FontWeight.Bold
                                        ),
                                        color = dynamicAccent.copy(alpha = 0.90f)
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = latestRelease.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = ObsidianChrome.detailInk,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (latestRelease.uploader.isNotBlank()) {
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = latestRelease.uploader,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = ObsidianChrome.detailInk.copy(alpha = 0.65f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                Spacer(Modifier.width(10.dp))

                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(ObsidianChrome.detailInk.copy(alpha = 0.14f))
                                        .border(1.dp, ObsidianChrome.detailInk.copy(alpha = 0.18f), CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = "Play",
                                        tint = ObsidianChrome.detailInk,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.height(14.dp))
                        }
                    }
                }

                // ---- 5. TOP SONGS (4-per-column Horizontal Pager) ----
                if (results.isNotEmpty()) {
                    item(key = "top_songs_heading") {
                        Box(modifier = Modifier.elasticListOverscrollItem(listOverscroll, "top_songs_heading")) {
                            SectionHeading(
                                title = "Top Songs",
                                onShowAll = if (results.size > 20) ({ showAllSection = "Top Songs" to results }) else null,
                                horizontalPadding = 18.dp
                            )
                        }
                    }

                    item(key = "top_songs_pager") {
                        Column(modifier = Modifier.elasticListOverscrollItem(listOverscroll, "top_songs_pager")) {
                            val topSongs = remember(results) { results.take(20) }
                            val columnWidth = ArtistProfileGeometry.songsColumnWidth(configuration.screenWidthDp)

                            LazyRow(
                                contentPadding = PaddingValues(horizontal = ObsidianLayout.inset),
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                items(topSongs.chunked(4)) { column ->
                                    Column(Modifier.width(columnWidth)) {
                                        column.forEach { song ->
                                            val isCurrent = song.videoId == currentTrackId
                                            CompactSongRow(
                                                song = song,
                                                isCurrent = isCurrent,
                                                isPlaying = isCurrent && isPlaying,
                                                accentColor = dynamicAccent,
                                                onClick = { onTrackClick(song) }
                                            )
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(24.dp))
                        }
                    }
                }

                // ---- 6. ALBUMS SHELF CAROUSEL ----
                if (albums.isNotEmpty()) {
                    item(key = "albums_section") {
                        Column(modifier = Modifier.elasticListOverscrollItem(listOverscroll, "albums_section")) {
                            SectionHeading(
                                title = "Albums",
                                onShowAll = if (albums.size > 4) ({ showAllSection = "Albums" to albums }) else null,
                                horizontalPadding = 18.dp
                            )
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = ObsidianLayout.inset),
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                items(albums) { album ->
                                    MediaShelfCard(
                                        item = album,
                                        onClick = { onAlbumClick(album.videoId) }
                                    )
                                }
                            }
                            Spacer(Modifier.height(24.dp))
                        }
                    }
                }

                // ---- 7. SINGLES & EPS SHELF CAROUSEL ----
                if (singles.isNotEmpty()) {
                    item(key = "singles_section") {
                        Column(modifier = Modifier.elasticListOverscrollItem(listOverscroll, "singles_section")) {
                            SectionHeading(
                                title = "Singles & EPs",
                                onShowAll = if (singles.size > 4) ({ showAllSection = "Singles & EPs" to singles }) else null,
                                horizontalPadding = 18.dp
                            )
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = ObsidianLayout.inset),
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                items(singles) { single ->
                                    MediaShelfCard(
                                        item = single,
                                        onClick = { onAlbumClick(single.videoId) }
                                    )
                                }
                            }
                            Spacer(Modifier.height(24.dp))
                        }
                    }
                }

                // ---- 8. FEATURED ON SHELF CAROUSEL ----
                if (featuredOn.isNotEmpty()) {
                    item(key = "featured_on_section") {
                        Column(modifier = Modifier.elasticListOverscrollItem(listOverscroll, "featured_on_section")) {
                            SectionHeading(
                                title = "Featured On",
                                onShowAll = if (featuredOn.size > 4) ({ showAllSection = "Featured On" to featuredOn }) else null,
                                horizontalPadding = 18.dp
                            )
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = ObsidianLayout.inset),
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                items(featuredOn) { item ->
                                    MediaShelfCard(
                                        item = item,
                                        onClick = { onAlbumClick(item.videoId) }
                                    )
                                }
                            }
                            Spacer(Modifier.height(24.dp))
                        }
                    }
                }

                // ---- 9. FANS MIGHT ALSO LIKE (Related Artists) ----
                if (similarArtists.isNotEmpty()) {
                    item(key = "similar_artists_section") {
                        Column(modifier = Modifier.elasticListOverscrollItem(listOverscroll, "similar_artists_section")) {
                            SectionHeading(title = "Fans Might Also Like", horizontalPadding = 18.dp)
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = ObsidianLayout.inset),
                                horizontalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                items(similarArtists) { artist ->
                                    val context = LocalContext.current
                                    Column(
                                        modifier = Modifier
                                            .width(120.dp)
                                            .obsidianClickable {
                                                val target = artist.videoId.takeIf {
                                                    it.startsWith("UC") || it.startsWith("FE")
                                                } ?: artist.title
                                                onArtistClick?.invoke(target)
                                            },
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        AsyncImage(
                                            model = remember(artist.thumbnailUrl) {
                                                ArtworkUtils.buildFastThumbnailModel(context, artist.thumbnailUrl, 240)
                                            },
                                            contentDescription = artist.title,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .size(110.dp)
                                                .clip(CircleShape)
                                                .background(ObsidianChrome.detailInk.copy(alpha = 0.08f))
                                        )
                                        Spacer(Modifier.height(8.dp))
                                        Text(
                                            text = artist.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = ObsidianChrome.detailInk,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            textAlign = TextAlign.Center
                                        )
                                        Text(
                                            text = "Artist",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = ObsidianChrome.detailInk.copy(alpha = 0.55f),
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(24.dp))
                        }
                    }
                }

                // ---- 10. ABOUT ARTIST SECTION (Editorial Bio + Vertical List Stats) ----
                val hasStats = !subscriberCountText.isNullOrBlank() || !monthlyListenerCount.isNullOrBlank() || !viewsText.isNullOrBlank()
                val showAbout = !description.isNullOrBlank() || hasStats

                if (showAbout) {
                    item(key = "about_artist_section") {
                        Box(modifier = Modifier.elasticListOverscrollItem(listOverscroll, "about_artist_section")) {
                            AboutArtistBlock(
                                artistName = artistName,
                                description = description,
                                subscriberCountText = subscriberCountText,
                                monthlyListenerCount = monthlyListenerCount,
                                viewsText = viewsText
                            )
                        }
                    }
                }

                // ---- 11. ARTIST SHOWS / TOUR DATES (Bottom horizontal carousel) ----
                val activeShows = showsResult
                if (activeShows != null && activeShows.shows.isNotEmpty()) {
                    item(key = "artist_shows_section") {
                        Column(modifier = Modifier.elasticListOverscrollItem(listOverscroll, "artist_shows_section")) {
                            if (showAbout) {
                                Spacer(Modifier.height(16.dp))
                            }
                            ArtistShowsSection(
                                showsResult = activeShows,
                                fallbackArtistImageUrl = heroUrl,
                                accentColor = dynamicAccent,
                                hiddenShowId = selectedShowState?.first?.id,
                                rootCoordinates = rootBoxCoords,
                                onShowSelected = { show, bounds ->
                                    selectedShowState = show to bounds
                                    isShowOverlayExpanded = true
                                }
                            )
                        }
                    }
                }
            }
            }
        }

        // ---- 11. FLOATING FROSTED GLASS BACK ARROW (Samples pageHazeState across whole page) ----
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .landscapeSafeHorizontalPadding()
                .padding(start = ArtistProfileGeometry.backGutter, top = ArtistProfileGeometry.backTop, end = ArtistProfileGeometry.backGutter)
                .zIndex(30f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(ArtistProfileGeometry.backFace)
                    .detailBackGlass(pageHazeState)
                    .pressableScale(hapticsEnabled = false)
                    .tapHapticClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onBackClick
                    ),
                contentAlignment = Alignment.Center
            ) {
                @Suppress("DEPRECATION")
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = ObsidianChrome.detailInk,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
        }

        val activeShowAll = showAllSection
        if (activeShowAll != null) {
            val showAllSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            val screenHeightDp = LocalConfiguration.current.screenHeightDp
            val sheetMaxListHeight = remember(screenHeightDp) {
                (screenHeightDp * 0.70f).dp.coerceIn(260.dp, 620.dp)
            }
            // Keep scroll and fling momentum strictly inside the inner list so overscrolling at top
            // never accidentally triggers ModalBottomSheet's swipe-to-dismiss while scrolling up/down.
            val preventSheetDismissOnListScroll = remember {
                object : NestedScrollConnection {
                    override fun onPostScroll(
                        consumed: Offset,
                        available: Offset,
                        source: NestedScrollSource
                    ): Offset = Offset(0f, available.y)

                    override suspend fun onPostFling(
                        consumed: Velocity,
                        available: Velocity
                    ): Velocity = Velocity(0f, available.y)
                }
            }
            ModalBottomSheet(
                onDismissRequest = { showAllSection = null },
                sheetState = showAllSheetState,
                shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
                containerColor = ObsidianChrome.neutral(Color(0xFF121212), dynamicBg),
                contentColor = ObsidianChrome.detailInk,
                dragHandle = {
                    BottomSheetDefaults.DragHandle(
                        color = ObsidianChrome.detailInk.copy(alpha = 0.25f)
                    )
                }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 18.dp)
                ) {
                    val uniqueItems = remember(activeShowAll) { activeShowAll.second.distinctBy { it.videoId } }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${activeShowAll.first} (${uniqueItems.size})",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            color = ObsidianChrome.detailInk,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(ObsidianChrome.detailInk.copy(alpha = 0.09f))
                                .obsidianClickable { showAllSection = null },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Close",
                                tint = ObsidianChrome.detailInk.copy(alpha = 0.85f),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = sheetMaxListHeight)
                            .clipToBounds()
                            .nestedScroll(preventSheetDismissOnListScroll)
                    ) {
                        if (activeShowAll.first == "Top Songs") {
                            val sheetListState = rememberLazyListState()
                            val sheetListOverscroll = rememberElasticListOverscroll(sheetListState, headerCount = 0)
                            CompositionLocalProvider(LocalOverscrollFactory provides sheetListOverscroll.factory) {
                                LazyColumn(
                                    state = sheetListState,
                                    modifier = Modifier.fillMaxWidth(),
                                    contentPadding = PaddingValues(bottom = 24.dp)
                                ) {
                                    items(uniqueItems, key = { it.videoId }) { song ->
                                        val isCurrent = song.videoId == currentTrackId
                                        Box(modifier = Modifier.elasticListOverscrollItem(sheetListOverscroll, song.videoId)) {
                                            CompactSongRow(
                                                song = song,
                                                isCurrent = isCurrent,
                                                isPlaying = isCurrent && isPlaying,
                                                accentColor = dynamicAccent,
                                                onClick = {
                                                    showAllSection = null
                                                    onTrackClick(song)
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            val sheetGridState = rememberLazyGridState()
                            val sheetGridOverscroll = rememberElasticGridOverscroll(sheetGridState, headerCount = 0)
                            CompositionLocalProvider(LocalOverscrollFactory provides sheetGridOverscroll.factory) {
                                LazyVerticalGrid(
                                    state = sheetGridState,
                                    columns = GridCells.Fixed(2),
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(18.dp),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    contentPadding = PaddingValues(bottom = 24.dp)
                                ) {
                                    gridItems(uniqueItems, key = { it.videoId }) { release ->
                                        MediaShelfCard(
                                            item = release,
                                            modifier = Modifier
                                                .elasticGridOverscrollItem(sheetGridOverscroll, release.videoId)
                                                .fillMaxWidth(),
                                            onClick = {
                                                showAllSection = null
                                                onAlbumClick(release.videoId)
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

        ArtistShowMorphOverlay(
            show = selectedShowState?.first,
            sourceBounds = selectedShowState?.second,
            isExpanded = isShowOverlayExpanded,
            fallbackArtistImageUrl = heroUrl,
            accentColor = dynamicAccent,
            backgroundColor = dynamicBg,
            onDismissRequest = { isShowOverlayExpanded = false },
            onCollapseFinished = { selectedShowState = null },
            modifier = Modifier.zIndex(20f)
        )
    }
}

@Composable
private fun SectionHeading(
    title: String,
    onShowAll: (() -> Unit)? = null,
    horizontalPadding: Dp = ArtistProfileGeometry.sectionHeadingGutter
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = horizontalPadding, end = horizontalPadding, top = ArtistProfileGeometry.sectionHeadingTop, bottom = ArtistProfileGeometry.sectionHeadingBottom),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge.copy(
                fontFamily = SectionHeadingFontFamily,
                fontWeight = FontWeight.Bold
            ),
            color = ObsidianChrome.detailInk
        )
        if (onShowAll != null) {
            Text(
                text = "Show all",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clickable(onClick = onShowAll)
                    .padding(4.dp)
            )
        }
    }
}

/**
 * Compact Song Row for the 4-per-column Top Songs grid.
 */
@Composable
private fun CompactSongRow(
    song: SearchResult,
    isCurrent: Boolean,
    isPlaying: Boolean,
    accentColor: Color,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .obsidianClickable(onClick = onClick)
            .padding(vertical = ArtistProfileGeometry.songVerticalPadding, horizontal = ArtistProfileGeometry.songHorizontalPadding),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.size(ArtistProfileGeometry.songArtworkSize)) {
            AsyncImage(
                model = remember(song.thumbnailUrl) {
                    ArtworkUtils.buildFastThumbnailModel(context, song.thumbnailUrl, 144)
                },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(ArtistProfileGeometry.songArtworkRadius))
                    .background(ObsidianChrome.detailInk.copy(alpha = 0.08f))
            )
            if (isCurrent && isPlaying) {
                SearchPlayingBars(Modifier.align(Alignment.Center))
            }
        }

        Spacer(Modifier.width(ArtistProfileGeometry.songArtworkGap))

        Column(Modifier.weight(1f)) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = if (isCurrent) accentColor else ObsidianChrome.detailInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (song.uploader.isNotBlank()) {
                Text(
                    text = song.uploader,
                    style = MaterialTheme.typography.bodySmall,
                    color = ObsidianChrome.detailInk.copy(alpha = 0.6f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        TrackActionRow(
            track = song,
            iconSize = 18.dp
        )
    }
}

/**
 * Shelf card for Albums, Singles, and Featured collections.
 */
@Composable
private fun MediaShelfCard(
    item: SearchResult,
    modifier: Modifier = Modifier.width(144.dp),
    onClick: () -> Unit
) {
    val context = LocalContext.current
    Column(
        modifier = modifier
            .obsidianClickable(onClick = onClick)
    ) {
        AsyncImage(
            model = remember(item.thumbnailUrl) {
                ArtworkUtils.buildFastThumbnailModel(context, item.thumbnailUrl, 300)
            },
            contentDescription = item.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(12.dp))
                .background(ObsidianChrome.detailInk.copy(alpha = 0.08f))
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = item.title,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = ObsidianChrome.detailInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (item.uploader.isNotBlank()) {
            Text(
                text = item.uploader,
                style = MaterialTheme.typography.bodySmall,
                color = ObsidianChrome.detailInk.copy(alpha = 0.55f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Editorial bio with "More/Less" expand toggle and vertical list form stats chips.
 */
@Composable
private fun AboutArtistBlock(
    artistName: String,
    description: String?,
    subscriberCountText: String?,
    monthlyListenerCount: String?,
    viewsText: String?,
) {
    var expanded by remember(description) { mutableStateOf(false) }
    var clipped by remember(description) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 8.dp)
    ) {
        Text(
            text = "About $artistName",
            style = MaterialTheme.typography.titleLarge.copy(
                fontFamily = SectionHeadingFontFamily,
                fontWeight = FontWeight.Bold
            ),
            color = ObsidianChrome.detailInk,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        if (!description.isNullOrBlank()) {
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = ObsidianChrome.detailInk.copy(alpha = 0.75f),
                maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { result ->
                    if (!expanded) clipped = result.hasVisualOverflow
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize()
                    .clickable(enabled = clipped || expanded) { expanded = !expanded }
            )

            if (clipped || expanded) {
                Text(
                    text = if (expanded) "Less" else "More",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clickable { expanded = !expanded }
                        .padding(vertical = 4.dp)
                )
            }
        }

        val hasStats = !subscriberCountText.isNullOrBlank() || !monthlyListenerCount.isNullOrBlank() || !viewsText.isNullOrBlank()
        if (hasStats) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.Start
            ) {
                if (!subscriberCountText.isNullOrBlank()) {
                    val cleanSubscribers = if (subscriberCountText.lowercase().contains("subscriber")) {
                        subscriberCountText
                    } else {
                        "$subscriberCountText subscribers"
                    }
                    FrostedStatChip(
                        icon = Icons.Rounded.Person,
                        text = cleanSubscribers
                    )
                }
                if (!monthlyListenerCount.isNullOrBlank()) {
                    val cleanMonthly = if (monthlyListenerCount.lowercase().contains("listener") || monthlyListenerCount.lowercase().contains("audience")) {
                        monthlyListenerCount
                    } else {
                        "$monthlyListenerCount monthly listeners"
                    }
                    FrostedStatChip(
                        icon = Icons.Rounded.GraphicEq,
                        text = cleanMonthly
                    )
                }
                if (!viewsText.isNullOrBlank()) {
                    val cleanViews = if (viewsText.lowercase().contains("view")) {
                        viewsText
                    } else {
                        "$viewsText views"
                    }
                    FrostedStatChip(
                        icon = Icons.Rounded.Visibility,
                        text = cleanViews
                    )
                }
            }
        }
    }
}

/**
 * Frosted translucent pill chip for statistics in list form.
 */
@Composable
private fun FrostedStatChip(
    icon: ImageVector,
    text: String,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(CircleShape)
            .background(ObsidianChrome.detailInk.copy(alpha = 0.08f))
            .border(1.dp, ObsidianChrome.detailInk.copy(alpha = 0.12f), CircleShape)
            .padding(horizontal = 14.dp, vertical = 7.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = ObsidianChrome.detailInk.copy(alpha = 0.85f),
            modifier = Modifier.size(16.dp)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = ObsidianChrome.detailInk.copy(alpha = 0.90f),
            fontWeight = FontWeight.Medium
        )
    }
}

/**
 * Animated audio playing bars indicator.
 */
@Composable
fun SearchPlayingBars(modifier: Modifier = Modifier, color: Color = ObsidianChrome.detailInk) {
    val isCovered = com.varun.obsidian.features.player.LocalFullPlayerCoveredState.current?.value
        ?: com.varun.obsidian.features.player.LocalFullPlayerCovered.current
    Row(
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(4.dp))
            .padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        if (!isCovered) {
            val infiniteTransition = rememberInfiniteTransition(label = "playing_bars")
            val h1State = infiniteTransition.animateFloat(
                initialValue = 4f / 16f, targetValue = 14f / 16f,
                animationSpec = infiniteRepeatable(tween(400, easing = LinearEasing), RepeatMode.Reverse),
                label = "b1"
            )
            val h2State = infiniteTransition.animateFloat(
                initialValue = 14f / 16f, targetValue = 6f / 16f,
                animationSpec = infiniteRepeatable(tween(550, easing = LinearEasing), RepeatMode.Reverse),
                label = "b2"
            )
            val h3State = infiniteTransition.animateFloat(
                initialValue = 6f / 16f, targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(480, easing = LinearEasing), RepeatMode.Reverse),
                label = "b3"
            )
            Box(Modifier.width(2.5.dp).height(16.dp).graphicsLayer { transformOrigin = TransformOrigin(0.5f, 1f); scaleY = h1State.value }.background(color, RoundedCornerShape(1.dp)))
            Box(Modifier.width(2.5.dp).height(16.dp).graphicsLayer { transformOrigin = TransformOrigin(0.5f, 1f); scaleY = h2State.value }.background(color, RoundedCornerShape(1.dp)))
            Box(Modifier.width(2.5.dp).height(16.dp).graphicsLayer { transformOrigin = TransformOrigin(0.5f, 1f); scaleY = h3State.value }.background(color, RoundedCornerShape(1.dp)))
        } else {
            Box(Modifier.width(2.5.dp).height(16.dp).graphicsLayer { transformOrigin = TransformOrigin(0.5f, 1f); scaleY = 0.45f }.background(color, RoundedCornerShape(1.dp)))
            Box(Modifier.width(2.5.dp).height(16.dp).graphicsLayer { transformOrigin = TransformOrigin(0.5f, 1f); scaleY = 0.85f }.background(color, RoundedCornerShape(1.dp)))
            Box(Modifier.width(2.5.dp).height(16.dp).graphicsLayer { transformOrigin = TransformOrigin(0.5f, 1f); scaleY = 0.60f }.background(color, RoundedCornerShape(1.dp)))
        }
    }
}

internal fun restoreAndClearVideoTextureView(
    player: ExoPlayer,
    view: TextureView?,
    exoListener: TextureView.SurfaceTextureListener?,
) {
    if (view == null) return
    if (exoListener != null) {
        if (view.surfaceTextureListener !== exoListener) {
            view.surfaceTextureListener = exoListener
        }
        player.clearVideoTextureView(view)
    } else if (view.surfaceTextureListener != null) {
        view.surfaceTextureListener = null
    }
}

internal fun releaseVideoPlayerSafely(
    player: ExoPlayer,
    view: TextureView?,
    exoListener: TextureView.SurfaceTextureListener?,
    savedSurfaceTextureRef: java.util.concurrent.atomic.AtomicReference<SurfaceTexture?>? = null,
) {
    runCatching { player.playWhenReady = false }
    runCatching { restoreAndClearVideoTextureView(player, view, exoListener) }
    runCatching { player.clearVideoSurface() }
    runCatching { player.stop() }
    runCatching { player.clearMediaItems() }
    runCatching { player.release() }
    // Release any retained SurfaceTexture strictly after ExoPlayer/MediaCodec release finishes.
    savedSurfaceTextureRef?.getAndSet(null)?.let { st ->
        val alreadyReleased = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O && st.isReleased
        if (!alreadyReleased) {
            runCatching { st.release() }
        }
    }
}

internal object ArtistCanvasSupport {
    private const val MAX_FAILED_URLS = 128
    private val DIMENSION_REGEX = Regex("_(\\d{3,4})x(\\d{3,4})(?:\\D|$)")
    private val failedUrls = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    private val tempFailedUrls = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private const val TEMP_FAIL_COOLDOWN_MS = 30_000L
    @Volatile
    private var cachedHevcSupportedSizes: Set<Pair<Int, Int>>? = null
    private val hevcLock = Any()

    fun supportsVideoUrlNonBlocking(url: String): Boolean {
        if (url.isBlank() || isBlocked(url)) return false
        val cached = cachedHevcSupportedSizes ?: return true
        val dims = parseDimensionsFromUrl(url)
        if (dims != null &&
            maxOf(dims.first, dims.second) > 1920 &&
            url.contains("mvod.itunes.apple.com", ignoreCase = true) &&
            dims !in cached
        ) {
            markFailed(url)
            return false
        }
        return true
    }

    fun warmUpHevcCapabilities(widthsToProbe: List<Pair<Int, Int>> = listOf(2048 to 2732, 3840 to 2160)) {
        if (cachedHevcSupportedSizes != null) return
        synchronized(hevcLock) {
            if (cachedHevcSupportedSizes != null) return
            val supported = LinkedHashSet<Pair<Int, Int>>()
            for ((w, h) in widthsToProbe) {
                if (hasHevcDecoderForSize(w, h)) {
                    supported.add(w to h)
                }
            }
            cachedHevcSupportedSizes = supported
        }
    }

    fun parseDimensionsFromUrl(url: String): Pair<Int, Int>? {
        val m = DIMENSION_REGEX.find(url) ?: return null
        val w = m.groupValues.getOrNull(1)?.toIntOrNull() ?: return null
        val h = m.groupValues.getOrNull(2)?.toIntOrNull() ?: return null
        return if (w > 0 && h > 0) w to h else null
    }

    fun isCapabilitiesExceededError(errorCode: Int, messageChain: String): Boolean =
        errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
            messageChain.contains("NO_EXCEEDS_CAPABILITIES", ignoreCase = true) ||
            messageChain.contains("EXCEEDS_CAPABILITIES", ignoreCase = true)

    fun isTransientMemoryError(errorCode: Int, messageChain: String): Boolean =
        messageChain.contains("NO_MEMORY", ignoreCase = true) ||
            messageChain.contains("0xfffffff4", ignoreCase = true)

    fun isPermanentCodecOrFormatError(errorCode: Int, messageChain: String): Boolean =
        isCapabilitiesExceededError(errorCode, messageChain) ||
            (!isTransientMemoryError(errorCode, messageChain) && (
                messageChain.contains("Decoder init failed", ignoreCase = true) ||
                    errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                    errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                    errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                    errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
                ))

    fun markTransientFailed(url: String) {
        if (tempFailedUrls.size >= MAX_FAILED_URLS) tempFailedUrls.clear()
        tempFailedUrls[url] = System.currentTimeMillis()
    }

    fun markFailed(url: String) {
        synchronized(failedUrls) {
            if (failedUrls.size >= MAX_FAILED_URLS && !failedUrls.contains(url)) {
                val it = failedUrls.iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                }
            }
            failedUrls.add(url)
        }
    }

    fun isBlocked(url: String): Boolean {
        if (url in failedUrls) return true
        val cooledAt = tempFailedUrls[url] ?: return false
        if (System.currentTimeMillis() - cooledAt < TEMP_FAIL_COOLDOWN_MS) return true
        tempFailedUrls.remove(url)
        return false
    }

    fun clearForTest() {
        failedUrls.clear()
        cachedHevcSupportedSizes = null
    }

    fun supportsVideoUrl(
        url: String,
        hevcSizeCheck: (Int, Int) -> Boolean = ::hasHevcDecoderForSize,
    ): Boolean {
        if (url.isBlank() || isBlocked(url)) return false
        val dims = parseDimensionsFromUrl(url)
        if (dims != null &&
            maxOf(dims.first, dims.second) > 1920 &&
            url.contains("mvod.itunes.apple.com", ignoreCase = true) &&
            !hevcSizeCheck(dims.first, dims.second)
        ) {
            markFailed(url)
            return false
        }
        return true
    }

    private fun hasHevcDecoderForSize(width: Int, height: Int): Boolean {
        return try {
            val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            codecs.any { info ->
                !info.isEncoder &&
                    info.supportedTypes.any { it.equals(MimeTypes.VIDEO_H265, ignoreCase = true) } &&
                    runCatching {
                        val caps = info.getCapabilitiesForType(MimeTypes.VIDEO_H265)
                        val vCaps = caps.videoCapabilities ?: return@runCatching false
                        vCaps.isSizeSupported(width, height) || vCaps.isSizeSupported(height, width)
                    }.getOrDefault(false)
            }
        } catch (_: Throwable) {
            // Unavailable on non-Android JVM unit tests: assume supported unless runtime fails.
            true
        }
    }
}

/**
 * Renders looping, silent motion artwork canvas with smooth alpha fade-in
 * and hardware center-crop transform.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun ArtistCanvasPlayer(
    videoUrl: String,
    modifier: Modifier = Modifier,
    isPlaying: Boolean = true,
    frameCapturePx: Int = 160,
    frameCaptureIntervalMs: Long = 33L,
    onFrameCaptured: ((ImageBitmap) -> Unit)? = null,
    onAmbientColorsCaptured: ((List<androidx.compose.ui.graphics.Color>) -> Unit)? = null,
    onSnapshotProviderChanged: (((() -> Bitmap?)?) -> Unit)? = null
) {
    var blockedForSession by remember(videoUrl) {
        mutableStateOf(!ArtistCanvasSupport.supportsVideoUrlNonBlocking(videoUrl))
    }
    if (blockedForSession) return

    val context = LocalContext.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val effectiveIsPlaying = isPlaying && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    var rendered by remember { mutableStateOf(false) }
    var hasFirstFrame by remember { mutableStateOf(false) }
    var clipAspect by remember { mutableFloatStateOf(0f) }
    var textureView by remember { mutableStateOf<TextureView?>(null) }
    var lastResetUrl by remember { mutableStateOf(videoUrl) }
    var preparedUrl by remember { mutableStateOf<String?>(null) }
    val exoDelegateRef = remember { java.util.concurrent.atomic.AtomicReference<TextureView.SurfaceTextureListener?>(null) }
    val currentVideoUrl by rememberUpdatedState(videoUrl)
    val currentOnFrameCaptured by rememberUpdatedState(onFrameCaptured)
    val currentOnAmbientColorsCaptured by rememberUpdatedState(onAmbientColorsCaptured)
    val currentOnSnapshotProviderChanged by rememberUpdatedState(onSnapshotProviderChanged)
    val currentIsPlaying by rememberUpdatedState(effectiveIsPlaying)
    var lastFrameCaptureNs by remember { mutableLongStateOf(0L) }
    var lastAmbientCaptureNs by remember { mutableLongStateOf(0L) }

    DisposableEffect(textureView, onSnapshotProviderChanged) {
        val view = textureView
        if (view != null && onSnapshotProviderChanged != null) {
            onSnapshotProviderChanged {
                view.takeIf {
                    rendered && hasFirstFrame && it.isAvailable && clipAspect > 0f && preparedUrl == currentVideoUrl
                }?.captureScaledBitmap(960, clipAspect)
            }
        } else {
            onSnapshotProviderChanged?.invoke(null)
        }
        onDispose {
            currentOnSnapshotProviderChanged?.invoke(null)
        }
    }

    // Synchronously hide and clear stale frame/aspect on track switches before AndroidView.update runs.
    if (lastResetUrl != videoUrl) {
        lastResetUrl = videoUrl
        preparedUrl = null
        rendered = false
        hasFirstFrame = false
        clipAspect = 0f
        lastAmbientCaptureNs = 0L
        textureView?.alpha = 0f
    }

    val player = remember {
        val okHttpFactory = androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(
            com.varun.obsidian.core.network.NetworkModule.sharedClient
        )
        CanvasVideoConfig.buildExoPlayer(
            context = context,
            maxWidth = 1440,
            maxHeight = 1440,
            maxBitrateBps = CanvasVideoConfig.MAX_BITRATE_BPS,
            mediaSourceFactory = DefaultMediaSourceFactory(
                androidx.media3.datasource.DefaultDataSource.Factory(context, okHttpFactory)
            ),
        )
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (preparedUrl != currentVideoUrl) return
                val width = videoSize.width * videoSize.pixelWidthHeightRatio
                val aspect = if (width.isFinite() && width > 0f && videoSize.height > 0) {
                    width / videoSize.height
                } else 0f
                clipAspect = aspect
                if (aspect <= 0f) {
                    rendered = false
                    return
                }
                val view = textureView
                if (view != null && view.applyContentTransform(aspect) && hasFirstFrame) {
                    rendered = true
                }
            }

            override fun onRenderedFirstFrame() {
                if (preparedUrl != currentVideoUrl) return
                hasFirstFrame = true
                val aspect = clipAspect
                val view = textureView
                if (aspect > 0f && view != null && view.applyContentTransform(aspect)) {
                    rendered = true
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val failedUrl = currentVideoUrl
                val chain = generateSequence<Throwable>(error) { it.cause }
                    .take(6)
                    .joinToString(" | ") { it.message.orEmpty() }
                if (ArtistCanvasSupport.isCapabilitiesExceededError(error.errorCode, chain)) {
                    ArtistCanvasSupport.markFailed(failedUrl)
                    blockedForSession = true
                    ObsidianLog.w("ArtistCanvasPlayer", "Canvas video exceeds device codec capabilities; disabling for session: $failedUrl")
                } else {
                    if (ArtistCanvasSupport.isTransientMemoryError(error.errorCode, chain)) {
                        ArtistCanvasSupport.markTransientFailed(failedUrl)
                        blockedForSession = true
                        ObsidianLog.w("ArtistCanvasPlayer", "Canvas decoder temporarily out of memory; cooling down: $failedUrl")
                    } else if (ArtistCanvasSupport.isPermanentCodecOrFormatError(error.errorCode, chain)) {
                        ArtistCanvasSupport.markFailed(failedUrl)
                        blockedForSession = true
                    }
                    ObsidianLog.e("ArtistCanvasPlayer", "Player error for $failedUrl", error)
                }
                rendered = false
                hasFirstFrame = false
                player.stop()
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            releaseVideoPlayerSafely(player, textureView, exoDelegateRef.getAndSet(null))
        }
    }

    LaunchedEffect(videoUrl) {
        preparedUrl = null
        rendered = false
        hasFirstFrame = false
        clipAspect = 0f
        lastAmbientCaptureNs = 0L
        textureView?.alpha = 0f
        player.stop()
        player.clearMediaItems()
        val supported = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            ArtistCanvasSupport.supportsVideoUrl(videoUrl)
        }
        if (!supported) {
            blockedForSession = true
            return@LaunchedEffect
        }
        val item = MediaItem.Builder()
            .setUri(videoUrl)
            .apply {
                if (videoUrl.contains(".m3u8", ignoreCase = true)) {
                    setMimeType(MimeTypes.APPLICATION_M3U8)
                }
            }
            .build()
        preparedUrl = videoUrl
        player.setMediaItem(item)
        player.playWhenReady = currentIsPlaying
        player.prepare()
    }

    LaunchedEffect(player, effectiveIsPlaying, videoUrl) {
        player.playWhenReady = effectiveIsPlaying
    }

    val alpha by animateFloatAsState(
        targetValue = if (rendered) 1f else 0f,
        animationSpec = tween(durationMillis = 350, easing = androidx.compose.animation.core.FastOutSlowInEasing),
        label = "artistCanvasAlpha"
    )

    AndroidView(
        factory = { viewContext ->
            TextureView(viewContext).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                isOpaque = false
                this.alpha = 0f
                addOnLayoutChangeListener { view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                    if ((right - left) != (oldRight - oldLeft) || (bottom - top) != (oldBottom - oldTop)) {
                        val aspect = clipAspect
                        if (aspect > 0f && (view as TextureView).applyContentTransform(aspect) && hasFirstFrame) {
                            rendered = true
                        }
                    }
                }
                player.setVideoTextureView(this)
                val delegate = surfaceTextureListener
                exoDelegateRef.set(delegate)
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                        delegate?.onSurfaceTextureAvailable(surface, width, height)
                        applyContentTransform(clipAspect)
                    }

                    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                        delegate?.onSurfaceTextureSizeChanged(surface, width, height)
                        applyContentTransform(clipAspect)
                    }

                    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                        rendered = false
                        hasFirstFrame = false
                        // Keep the listener attached for surface recreation. Disposal clears it.
                        return delegate?.onSurfaceTextureDestroyed(surface) ?: true
                    }

                    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                        delegate?.onSurfaceTextureUpdated(surface)
                        if (preparedUrl != currentVideoUrl) return
                        hasFirstFrame = true
                        if (!rendered && clipAspect > 0f && applyContentTransform(clipAspect)) {
                            rendered = true
                        }
                        val callback = currentOnFrameCaptured
                        val ambientCallback = currentOnAmbientColorsCaptured
                        if ((callback != null || ambientCallback != null) && rendered && currentIsPlaying && clipAspect > 0f) {
                            val nowNs = System.nanoTime()
                            val captureIntervalNs = frameCaptureIntervalMs.coerceAtLeast(33L) * 1_000_000L
                            if (callback != null && nowNs - lastFrameCaptureNs >= captureIntervalNs) {
                                lastFrameCaptureNs = nowNs
                                captureScaledBitmap(frameCapturePx, clipAspect)?.asImageBitmap()?.let(callback)
                            }
                            if (ambientCallback != null && nowNs - lastAmbientCaptureNs >= 400_000_000L) {
                                lastAmbientCaptureNs = nowNs
                                captureScaledBitmap(24, clipAspect)?.let { sample ->
                                    try {
                                        com.varun.obsidian.core.components.extractAmbientQuadrantColors(sample)
                                            ?.let(ambientCallback)
                                    } finally {
                                        sample.recycle()
                                    }
                                }
                            }
                        }
                    }
                }
                textureView = this
            }
        },
        update = { view ->
            textureView = view
            val transformed = clipAspect > 0f && view.applyContentTransform(clipAspect)
            view.alpha = if (rendered && transformed) alpha else 0f
        },
        onRelease = { view ->
            runCatching {
                restoreAndClearVideoTextureView(
                    player = player,
                    view = view,
                    exoListener = exoDelegateRef.getAndSet(null),
                )
            }
            if (textureView === view) textureView = null
        },
        modifier = modifier
    )
}

/**
 * Center-crop matrix transform for TextureView to eliminate black bars or stretching,
 * matching ContentScale.Crop.
 */
private fun TextureView.applyContentTransform(clipAspect: Float): Boolean {
    val viewWidth = width.toFloat()
    val viewHeight = height.toFloat()
    if (viewWidth <= 0f || viewHeight <= 0f || !clipAspect.isFinite() || clipAspect <= 0f) {
        setTransform(Matrix())
        return false
    }
    val viewAspect = viewWidth / viewHeight
    val pivotX = viewWidth / 2f
    val pivotY = viewHeight / 2f
    val matrix = Matrix()
    if (clipAspect > viewAspect) {
        // Video is wider than view: scale X so height matches and width crops
        matrix.setScale(clipAspect / viewAspect, 1f, pivotX, pivotY)
    } else {
        // Video is taller than view: scale Y so width matches and height crops
        matrix.setScale(1f, viewAspect / clipAspect, pivotX, pivotY)
    }
    setTransform(matrix)
    return true
}

private fun TextureView.captureScaledBitmap(maxPx: Int, clipAspect: Float): Bitmap? {
    val viewW = width
    val viewH = height
    if (viewW <= 0 || viewH <= 0 || !isAvailable) return null
    val viewAspect = viewW.toFloat() / viewH
    return runCatching {
        if (clipAspect > 0f && viewAspect > clipAspect * 1.02f) {
            return@runCatching captureLandscapeCroppedBitmap(maxPx, viewAspect, clipAspect)
        }
        val scale = maxPx.toFloat() / maxOf(viewW, viewH)
        if (scale >= 1f) {
            getBitmap()
        } else {
            getBitmap(
                (viewW * scale).roundToInt().coerceAtLeast(1),
                (viewH * scale).roundToInt().coerceAtLeast(1)
            )
        }
    }.getOrNull()
}
