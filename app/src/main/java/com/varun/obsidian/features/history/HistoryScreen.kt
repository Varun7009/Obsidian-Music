package com.varun.obsidian.features.history

import com.varun.obsidian.theme.obsidian
import com.varun.obsidian.theme.LocalBottomChromeClearance
import com.varun.obsidian.theme.ObsidianLayout
import com.varun.obsidian.theme.ObsidianChrome

import android.graphics.drawable.BitmapDrawable
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.palette.graphics.Palette
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import com.varun.obsidian.core.components.ObsidianDialog
import com.varun.obsidian.core.components.elasticListOverscrollItem
import com.varun.obsidian.core.components.rememberElasticListOverscroll
import com.varun.obsidian.core.data.HistoryItem
import com.varun.obsidian.core.data.local.HistoryEntity
import com.varun.obsidian.core.utils.animatedStatusBarsPadding
import com.varun.obsidian.core.utils.landscapeSafeHorizontalPadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.absoluteValue
import kotlin.math.cos
import kotlin.math.sin

enum class HistoryCardType {
    MINUTES,
    TOP_SONGS,
    TOP_ARTISTS,
    TOP_ALBUMS
}

@Composable
fun HistoryScreen(
    onNavigateBack: () -> Unit,
    onNavigateToArtist: ((String) -> Unit)? = null,
    onNavigateToAlbum: ((String) -> Unit)? = null,
    viewModel: HistoryViewModel = hiltViewModel()
) {
    val historyItems by viewModel.history.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    var showClearDialog by remember { mutableStateOf(false) }
    var activeCardPage by remember { mutableStateOf<HistoryCardType?>(null) }

    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current

    // Dominant artwork color extracted directly from the most listened track
    var themeColor by remember { mutableStateOf(Color(0xFF261D38)) }

    val topArtworkUrl = stats.topSong?.thumbnailUrl
        ?: historyItems.firstOrNull()?.result?.thumbnailUrl.orEmpty()

    LaunchedEffect(topArtworkUrl) {
        if (topArtworkUrl.isBlank()) return@LaunchedEffect
        val color = withContext(Dispatchers.IO) {
            try {
                val request = ImageRequest.Builder(context)
                    .data(topArtworkUrl)
                    .size(128)
                    .allowHardware(false)
                    .build()
                val result = context.imageLoader.execute(request)
                val drawable = result.drawable
                if (drawable is BitmapDrawable && !drawable.bitmap.isRecycled) {
                    val palette = Palette.from(drawable.bitmap).maximumColorCount(24).generate()
                    val swatch = palette.dominantSwatch
                        ?: palette.vibrantSwatch
                        ?: palette.mutedSwatch
                        ?: palette.lightVibrantSwatch
                    swatch?.let { Color(it.rgb) }
                } else null
            } catch (_: Exception) { null }
        }
        if (color != null) {
            themeColor = color
        }
    }

    val animatedThemeColor by animateColorAsState(
        targetValue = ObsidianChrome.artworkWash(themeColor),
        animationSpec = tween(700, easing = FastOutSlowInEasing),
        label = "themeColor"
    )

    // Handle back button when inside a card detail page
    BackHandler(enabled = activeCardPage != null) {
        activeCardPage = null
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.obsidian.bgCanvas)
    ) {
        AnimatedContent(
            targetState = activeCardPage,
            transitionSpec = {
                fadeIn(animationSpec = tween(280)) togetherWith fadeOut(animationSpec = tween(200))
            },
            label = "CardPageTransition"
        ) { cardPage ->
            if (cardPage == null) {
                // ═══════════════════════════════════════════════════════════════
                // MAIN HISTORY SCREEN
                // ═══════════════════════════════════════════════════════════════
                Box(modifier = Modifier.fillMaxSize()) {
                    // ── Floating Solid Black Back & Clear Controls (No Blur) ──
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .animatedStatusBarsPadding()
                            .landscapeSafeHorizontalPadding()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .zIndex(20f),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Solid black back button (NO blur)
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(ObsidianChrome.background)
                                .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.22f), CircleShape)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = ripple(bounded = true, color = ObsidianChrome.ink.copy(alpha = 0.2f)),
                                    onClick = onNavigateBack
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Back",
                                tint = ObsidianChrome.ink,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        // Solid black clear history button (NO blur)
                        if (historyItems.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(CircleShape)
                                    .background(ObsidianChrome.background)
                                    .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.22f), CircleShape)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = ripple(bounded = true, color = ObsidianChrome.ink.copy(alpha = 0.2f)),
                                        onClick = { showClearDialog = true }
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "Clear History",
                                    tint = ObsidianChrome.ink,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }

                    // ── Scrollable Body Content ───────────────────────────────
                    val listOverscroll = rememberElasticListOverscroll(listState, headerCount = 1)
                    CompositionLocalProvider(LocalOverscrollFactory provides listOverscroll.factory) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .landscapeSafeHorizontalPadding(),
                        contentPadding = PaddingValues(bottom = LocalBottomChromeClearance.current)
                    ) {
                        // ── 1. Grand History Header (Above Most Listened Card) ─
                        item(key = "grand_history_header") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        Brush.verticalGradient(
                                            0.0f to animatedThemeColor.copy(alpha = 0.70f),
                                            0.60f to animatedThemeColor.copy(alpha = 0.25f),
                                            1.0f to Color.Transparent
                                        )
                                    )
                                    .animatedStatusBarsPadding()
                                    .padding(start = 20.dp, end = 20.dp, top = 56.dp, bottom = 12.dp)
                            ) {
                                Column {
                                    Text(
                                        text = "History",
                                        style = MaterialTheme.typography.headlineMedium.copy(
                                            fontWeight = FontWeight.ExtraBold,
                                            fontSize = 30.sp
                                        ),
                                        color = ObsidianChrome.ink
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = if (historyItems.isEmpty()) "Your listening activity will be tracked here"
                                        else "${androidx.compose.ui.res.pluralStringResource(com.varun.obsidian.R.plurals.refactor_tracks_count, historyItems.size, historyItems.size)} played",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = ObsidianChrome.ink.copy(alpha = 0.60f)
                                    )
                                }
                            }
                        }

                        // ── 2. Most Listened Music Card (Landscape Card Shape) ─
                        item(key = "hero_cover_section") {
                            Box(
                                modifier = Modifier
                                    .elasticListOverscrollItem(listOverscroll, "hero_cover_section")
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 8.dp)
                                    .height(160.dp)
                                    .shadow(24.dp, RoundedCornerShape(22.dp), spotColor = animatedThemeColor.copy(alpha = 0.6f))
                                    .clip(RoundedCornerShape(22.dp))
                                    .background(
                                        Brush.linearGradient(
                                            listOf(
                                                animatedThemeColor.copy(alpha = 0.45f),
                                                ObsidianChrome.neutral(Color(0xFF161822), ObsidianChrome.lightRaised)
                                            )
                                        )
                                    )
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = ripple(bounded = true, color = ObsidianChrome.ink.copy(alpha = 0.15f)),
                                        onClick = {
                                            stats.topSong?.let { viewModel.playEntity(it) }
                                        }
                                    )
                            ) {
                                // Ambient artwork backdrop with soft vignette
                                if (topArtworkUrl.isNotBlank()) {
                                    AsyncImage(
                                        model = topArtworkUrl,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .graphicsLayer { alpha = 0.22f }
                                    )
                                }

                                // Protective dark gradient
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(
                                            Brush.horizontalGradient(
                                                0.0f to Color.Black.copy(alpha = 0.75f),
                                                0.50f to Color.Black.copy(alpha = 0.50f),
                                                1.0f to Color.Black.copy(alpha = 0.65f)
                                            )
                                        )
                                )

                                // Content inside the card-shaped container
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    // Artwork preview
                                    Box(
                                        modifier = Modifier
                                            .size(132.dp)
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(ObsidianChrome.neutral(Color(0xFF1A1C24), Color(0xFFEDE8E0))),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (topArtworkUrl.isNotBlank()) {
                                            AsyncImage(
                                                model = ImageRequest.Builder(context)
                                                    .data(topArtworkUrl)
                                                    .allowHardware(false)
                                                    .build(),
                                                contentDescription = stats.topSong?.title ?: "Most Listened Track",
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Rounded.MusicNote,
                                                contentDescription = null,
                                                tint = ObsidianChrome.ink.copy(alpha = 0.35f),
                                                modifier = Modifier.size(48.dp)
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.width(16.dp))

                                    // Track metadata and action
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight(),
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Surface(
                                            shape = CircleShape,
                                            color = Color.White.copy(alpha = 0.12f),
                                            modifier = Modifier.padding(bottom = 6.dp)
                                        ) {
                                            Text(
                                                text = "MOST LISTENED",
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontWeight = FontWeight.Bold,
                                                    letterSpacing = 1.2.sp,
                                                    fontSize = 9.5.sp
                                                ),
                                                color = Color.White.copy(alpha = 0.90f),
                                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                                            )
                                        }

                                        Text(
                                            text = stats.topSong?.title ?: "Your Listening History",
                                            style = MaterialTheme.typography.titleMedium.copy(
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 17.sp,
                                                lineHeight = 21.sp
                                            ),
                                            color = Color.White,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )

                                        Spacer(modifier = Modifier.height(3.dp))

                                        Text(
                                            text = stats.topSong?.uploader ?: "Play tracks to generate stats",
                                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                                            color = Color.White.copy(alpha = 0.65f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )

                                        if (stats.topSong != null) {
                                            Spacer(modifier = Modifier.height(6.dp))
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(
                                                    imageVector = Icons.Rounded.PlayCircle,
                                                    contentDescription = null,
                                                    tint = if (ObsidianChrome.lightMode) Color.White.copy(alpha = 0.90f) else animatedThemeColor.copy(alpha = 0.90f),
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text(
                                                    text = "${stats.topSong?.playCount} plays • Tap to play",
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        fontWeight = FontWeight.Medium,
                                                        fontSize = 11.sp
                                                    ),
                                                    color = Color.White.copy(alpha = 0.70f)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // ── 3. Single Experience Card with 3D Scroll & Animated Dots ────
                        item(key = "listening_experience_section") {
                            val pagerState = rememberPagerState(pageCount = { 4 })

                            val infiniteTransition = rememberInfiniteTransition(label = "liveGradient")
                            val animOffset by infiniteTransition.animateFloat(
                                initialValue = 0f,
                                targetValue = 1f,
                                animationSpec = infiniteRepeatable(
                                    animation = tween(durationMillis = 9000, easing = LinearEasing),
                                    repeatMode = RepeatMode.Reverse
                                ),
                                label = "animOffset"
                            )

                            Column(
                                modifier = Modifier
                                    .elasticListOverscrollItem(listOverscroll, "listening_experience_section")
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 14.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text(
                                            text = "Your Listening Experience",
                                            style = MaterialTheme.typography.titleMedium.copy(
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 18.sp
                                            ),
                                            color = ObsidianChrome.ink
                                        )
                                        Text(
                                            text = "Tap any card to view detailed breakdown",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = ObsidianChrome.ink.copy(alpha = 0.50f)
                                        )
                                    }

                                    // Active card position indicator pill
                                    Surface(
                                        shape = CircleShape,
                                        color = ObsidianChrome.ink.copy(alpha = 0.10f),
                                        modifier = Modifier.padding(start = 8.dp)
                                    ) {
                                        Text(
                                            text = "${pagerState.currentPage + 1} of 4",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            color = ObsidianChrome.ink.copy(alpha = 0.85f),
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(14.dp))

                                // Single card container with VerticalPager and animated interactive dots
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    VerticalPager(
                                        state = pagerState,
                                        contentPadding = PaddingValues(vertical = if (ObsidianChrome.lightMode) 6.dp else 0.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(if (ObsidianChrome.lightMode) 197.dp else 185.dp)
                                    ) { page ->
                                        val pageOffset = ((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction)
                                        val absOffset = pageOffset.absoluteValue.coerceIn(0f, 1f)

                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .graphicsLayer {
                                                    // 3D Tilt and scale transition as cards scroll vertically
                                                    val scale = 1f - (absOffset * 0.08f)
                                                    scaleX = scale
                                                    scaleY = scale
                                                    alpha = 1f - (absOffset * 0.45f)
                                                    rotationX = pageOffset * 14f
                                                    cameraDistance = 14f * density
                                                }
                                        ) {
                                            when (page) {
                                                0 -> {
                                                    // Card 1: Minutes Listened -> Tapping opens Minutes Detail Page
                                                    val minutesText = if (stats.totalMinutes >= 60) {
                                                        "${stats.totalMinutes / 60}h ${stats.totalMinutes % 60}m"
                                                    } else {
                                                        "${stats.totalMinutes} mins"
                                                    }
                                                    ListeningExperienceCreditCard(
                                                        label = "Minutes Listened",
                                                        value = minutesText,
                                                        detail = if (historyItems.isNotEmpty()) {
                                                            "${androidx.compose.ui.res.pluralStringResource(com.varun.obsidian.R.plurals.refactor_total_plays_count, historyItems.size, historyItems.size)} • Tap for details"
                                                        } else "No listening activity yet",
                                                        holder = "OBSIDIAN LISTENER",
                                                        icon = Icons.Rounded.Schedule,
                                                        gradientColors = listOf(
                                                            Color(0xFFFFD194),
                                                            Color(0xFFD1913C),
                                                            Color(0xFF70587C),
                                                            animatedThemeColor
                                                        ),
                                                        offsetFraction = animOffset,
                                                        onClick = null // Informational only; displays metrics directly on history page
                                                    )
                                                }
                                                1 -> {
                                                    // Card 2: Top Song -> Tapping opens Top Songs Page
                                                    ListeningExperienceCreditCard(
                                                        label = "Top Song",
                                                        value = stats.topSong?.title ?: "No plays yet",
                                                        detail = if (stats.topSong != null) "${stats.topSong?.uploader} • Tap for chart" else "Listen to tracks",
                                                        holder = stats.topSong?.uploader?.ifBlank { "FEATURED TRACK" } ?: "OBSIDIAN LISTENER",
                                                        icon = Icons.Rounded.MusicNote,
                                                        gradientColors = listOf(
                                                            Color(0xFF89F7FE),
                                                            ObsidianChrome.artworkWash(Color(0xFF66A6FF)),
                                                            Color(0xFF533885),
                                                            animatedThemeColor
                                                        ),
                                                        offsetFraction = animOffset,
                                                        thumbnailUrl = stats.topSong?.thumbnailUrl,
                                                        onClick = {
                                                            activeCardPage = HistoryCardType.TOP_SONGS
                                                        }
                                                    )
                                                }
                                                2 -> {
                                                    // Card 3: Top Artist -> Tapping opens Top Artists Page
                                                    ListeningExperienceCreditCard(
                                                        label = "Top Artist",
                                                        value = stats.topArtist ?: "No artist yet",
                                                        detail = if (stats.topArtist != null) "${stats.topArtistPlays} library plays • Tap for artists" else "Play tracks to build stats",
                                                        holder = stats.topArtist?.ifBlank { "ARTIST PROFILE" } ?: "OBSIDIAN LISTENER",
                                                        icon = Icons.Rounded.Person,
                                                        gradientColors = listOf(
                                                            Color(0xFFFF9A9E),
                                                            ObsidianChrome.artworkWash(Color(0xFFF6416C)),
                                                            Color(0xFF48285B),
                                                            animatedThemeColor
                                                        ),
                                                        offsetFraction = animOffset,
                                                        thumbnailUrl = stats.topArtistArtworkUrl,
                                                        onClick = {
                                                            activeCardPage = HistoryCardType.TOP_ARTISTS
                                                        }
                                                    )
                                                }
                                                3 -> {
                                                    // Card 4: Top Album -> Tapping opens Top Albums Page
                                                    ListeningExperienceCreditCard(
                                                        label = "Top Album",
                                                        value = stats.topAlbum ?: "No album yet",
                                                        detail = if (stats.topAlbumArtist != null) "${stats.topAlbumArtist} • Tap for albums" else "Featured Collection",
                                                        holder = stats.topAlbumArtist?.ifBlank { "COLLECTION" } ?: "OBSIDIAN LISTENER",
                                                        icon = Icons.Rounded.Album,
                                                        gradientColors = listOf(
                                                            Color(0xFFB19FFF),
                                                            ObsidianChrome.artworkWash(Color(0xFF7A68FA)),
                                                            Color(0xFF382963),
                                                            animatedThemeColor
                                                        ),
                                                        offsetFraction = animOffset,
                                                        thumbnailUrl = stats.topAlbumArtworkUrl,
                                                        onClick = {
                                                            activeCardPage = HistoryCardType.TOP_ALBUMS
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.width(10.dp))

                                    // Continuously animated vertical indicator dots
                                    val currentPage = pagerState.currentPage
                                    val offsetFraction = pagerState.currentPageOffsetFraction

                                    Column(
                                        modifier = Modifier.padding(vertical = 4.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        repeat(4) { index ->
                                            val pageDiff = (currentPage - index) + offsetFraction
                                            val distance = pageDiff.absoluteValue.coerceIn(0f, 1f)
                                            val progress = (1f - distance).coerceIn(0f, 1f)

                                            val dotHeight = 6.dp + (16.dp * progress)
                                            val dotAlpha = 0.22f + (0.78f * progress)

                                            Box(
                                                modifier = Modifier
                                                    .width(5.dp)
                                                    .height(dotHeight)
                                                    .clip(RoundedCornerShape(3.dp))
                                                    .background(ObsidianChrome.ink.copy(alpha = dotAlpha))
                                                    .clickable {
                                                        coroutineScope.launch {
                                                            pagerState.animateScrollToPage(index)
                                                        }
                                                    }
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // ── 4. All History Section ───────────────────────────────────────
                        item(key = "all_history_header") {
                            Row(
                                modifier = Modifier
                                    .elasticListOverscrollItem(listOverscroll, "all_history_header")
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "All History",
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 18.sp
                                    ),
                                    color = ObsidianChrome.ink
                                )

                                if (historyItems.isNotEmpty()) {
                                    Text(
                                        text = "${historyItems.size} items",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = ObsidianChrome.ink.copy(alpha = 0.45f)
                                    )
                                }
                            }
                        }

                        if (historyItems.isEmpty()) {
                            item(key = "empty_history") {
                                Box(
                                    modifier = Modifier
                                        .elasticListOverscrollItem(listOverscroll, "empty_history")
                                        .fillMaxWidth()
                                        .padding(vertical = 48.dp, horizontal = 24.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Icon(
                                            imageVector = Icons.Rounded.History,
                                            contentDescription = null,
                                            tint = ObsidianChrome.ink.copy(alpha = 0.30f),
                                            modifier = Modifier.size(48.dp)
                                        )
                                        Spacer(modifier = Modifier.height(12.dp))
                                        Text(
                                            text = "No History Yet",
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = ObsidianChrome.ink.copy(alpha = 0.70f)
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = "Tracks you play will appear here",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = ObsidianChrome.ink.copy(alpha = 0.40f)
                                        )
                                    }
                                }
                            }
                        } else {
                            itemsIndexed(
                                items = historyItems,
                                key = { index, item -> "${item.result.videoId}_${item.timestamp}_$index" }
                            ) { index, item ->
                                HistoryTrackRow(
                                    item = item,
                                    onClick = { viewModel.playTrack(item) },
                                    onDelete = { viewModel.removeTrack(item.result.videoId) },
                                    modifier = Modifier
                                        .elasticListOverscrollItem(listOverscroll, "${item.result.videoId}_${item.timestamp}_$index")
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 2.dp)
                                    )
                            }
                        }
                    }
                    }
                }
            } else {
                // ═══════════════════════════════════════════════════════════════
                // DEDICATED CARD DETAIL PAGES (Obsidian Logic & Layout)
                // ═══════════════════════════════════════════════════════════════
                when (cardPage) {
                    HistoryCardType.TOP_SONGS -> {
                        TopSongsDetailPage(
                            stats = stats,
                            themeColor = animatedThemeColor,
                            onBack = { activeCardPage = null },
                            onPlaySong = { viewModel.playEntity(it) }
                        )
                    }
                    HistoryCardType.TOP_ARTISTS -> {
                        TopArtistsDetailPage(
                            stats = stats,
                            themeColor = animatedThemeColor,
                            onBack = { activeCardPage = null },
                            onOpenArtist = { artistName ->
                                onNavigateToArtist?.invoke(artistName)
                            }
                        )
                    }
                    HistoryCardType.TOP_ALBUMS -> {
                        TopAlbumsDetailPage(
                            stats = stats,
                            themeColor = animatedThemeColor,
                            onBack = { activeCardPage = null },
                            onOpenAlbum = { album ->
                                val target = album.albumId ?: album.title
                                onNavigateToAlbum?.invoke(target)
                            }
                        )
                    }
                    else -> Unit
                }
            }
        }

        // ── Clear History Dialog (100% Solid Black, Zero Blur, Zero Transparency) ──
        ObsidianDialog(
            visible = showClearDialog,
            useDialogWindow = false,
            hazeState = null, // Zero blur
            containerColor = ObsidianChrome.background, // 100% Solid Black, not transparent, not purple
            onDismissRequest = { showClearDialog = false },
            title = "Clear All History?",
            confirmText = "Clear",
            dismissText = "Cancel",
            isDestructive = true,
            onConfirm = {
                viewModel.clearHistory()
                showClearDialog = false
            }
        ) {
            Text(
                text = "This will permanently remove all playback history, recorded plays, and listening statistics from this device.",
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                color = ObsidianChrome.neutral(Color(0xFF94A3B8), ObsidianChrome.lightMuted),
                modifier = Modifier.padding(bottom = 12.dp)
            )
        }
    }
}

// ═══════════════════════════════════════════════════════════════════════════════
// DEDICATED PAGE 1: TOP SONGS (Top 10 Songs of All Time)
// ═══════════════════════════════════════════════════════════════════════════════
@Composable
private fun TopSongsDetailPage(
    stats: HistoryStats,
    themeColor: Color,
    onBack: () -> Unit,
    onPlaySong: (HistoryEntity) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        ObsidianChrome.artworkWash(Color(0xFF081B2E)),
                        ObsidianChrome.artworkWash(Color(0xFF040E18)),
                        ObsidianChrome.artworkWash(Color(0xFF06090E)),
                        ObsidianChrome.background
                    )
                )
            )
    ) {
        // Floating Solid Black Back Arrow (No Blur, Pinned at top-left)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .animatedStatusBarsPadding()
                .landscapeSafeHorizontalPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .zIndex(20f)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(ObsidianChrome.background)
                    .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.22f), CircleShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(bounded = true, color = ObsidianChrome.ink.copy(alpha = 0.2f)),
                        onClick = onBack
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = ObsidianChrome.ink,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        val topSongsListState = rememberLazyListState()
        val topSongsOverscroll = rememberElasticListOverscroll(topSongsListState, headerCount = 1)
        CompositionLocalProvider(LocalOverscrollFactory provides topSongsOverscroll.factory) {
        LazyColumn(
            state = topSongsListState,
            modifier = Modifier
                .fillMaxSize()
                .landscapeSafeHorizontalPadding(),
            contentPadding = PaddingValues(bottom = LocalBottomChromeClearance.current)
        ) {
            item(key = "top_songs_spacer") {
                Spacer(
                    modifier = Modifier
                        .animatedStatusBarsPadding()
                        .height(58.dp)
                )
            }

            item(key = "top_songs_hero") {
                // Hero #1 Song Card
                stats.topSong?.let { topSong ->
                    Box(
                        modifier = Modifier
                            .elasticListOverscrollItem(topSongsOverscroll, "top_songs_hero")
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 10.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        ObsidianChrome.artworkWash(Color(0xFF66A6FF)).copy(alpha = 0.85f),
                                        ObsidianChrome.artworkWash(Color(0xFF1E2028))
                                    )
                                )
                            )
                            .clickable { onPlaySong(topSong) }
                            .padding(22.dp)
                    ) {
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "#1 MOST PLAYED SONG",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.4.sp
                                    ),
                                    color = ObsidianChrome.ink.copy(alpha = 0.85f)
                                )
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(ObsidianChrome.background),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.MusicNote,
                                        contentDescription = null,
                                        tint = ObsidianChrome.ink,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(16.dp))

                            Text(
                                text = topSong.title,
                                style = MaterialTheme.typography.headlineMedium.copy(
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 26.sp
                                ),
                                color = ObsidianChrome.ink,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )

                            Spacer(modifier = Modifier.height(4.dp))

                            Text(
                                text = "${topSong.uploader} • ${topSong.playCount} plays",
                                style = MaterialTheme.typography.bodyMedium,
                                color = ObsidianChrome.ink.copy(alpha = 0.75f)
                            )
                        }
                    }
                }
            }

            item(key = "top_songs_heading") {
                Text(
                    text = "Top 10 Songs of All Time",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
                    ),
                    color = ObsidianChrome.ink,
                    modifier = Modifier
                        .elasticListOverscrollItem(topSongsOverscroll, "top_songs_heading")
                        .padding(horizontal = 20.dp, vertical = 14.dp)
                )
            }

            // Top 10 Songs of All Time
            itemsIndexed(stats.rankedSongs.take(10), key = { index, song -> "top_song_${song.videoId}_$index" }) { index, song ->
                Row(
                    modifier = Modifier
                        .elasticListOverscrollItem(topSongsOverscroll, "top_song_${song.videoId}_$index")
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onPlaySong(song) }
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${index + 1}",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = if (index == 0) ObsidianChrome.artworkWash(Color(0xFF66A6FF)) else ObsidianChrome.ink.copy(alpha = 0.40f),
                        modifier = Modifier.width(32.dp)
                    )

                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(ObsidianChrome.artworkWash(Color(0xFF1E2028))),
                        contentAlignment = Alignment.Center
                    ) {
                        if (song.thumbnailUrl.isNotBlank()) {
                            AsyncImage(
                                model = song.thumbnailUrl,
                                contentDescription = song.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.MusicNote,
                                contentDescription = null,
                                tint = ObsidianChrome.ink.copy(alpha = 0.40f),
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = song.title,
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = ObsidianChrome.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = song.uploader,
                            style = MaterialTheme.typography.bodySmall,
                            color = ObsidianChrome.ink.copy(alpha = 0.60f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Surface(
                        shape = CircleShape,
                        color = ObsidianChrome.ink.copy(alpha = 0.08f)
                    ) {
                        Text(
                            text = "${song.playCount} plays",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = ObsidianChrome.ink.copy(alpha = 0.70f),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
        }
    }
}

// ═══════════════════════════════════════════════════════════════════════════════
// DEDICATED PAGE 3: TOP ARTISTS (Only Top 10 Artists of All Time)
// ═══════════════════════════════════════════════════════════════════════════════
@Composable
private fun TopArtistsDetailPage(
    stats: HistoryStats,
    themeColor: Color,
    onBack: () -> Unit,
    onOpenArtist: (String) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        ObsidianChrome.artworkWash(Color(0xFF2A0D1B)),
                        ObsidianChrome.artworkWash(Color(0xFF16060E)),
                        ObsidianChrome.artworkWash(Color(0xFF0D060A)),
                        ObsidianChrome.background
                    )
                )
            )
    ) {
        // Floating Solid Black Back Arrow (No Blur, Pinned at top-left)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .animatedStatusBarsPadding()
                .landscapeSafeHorizontalPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .zIndex(20f)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(ObsidianChrome.background)
                    .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.22f), CircleShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(bounded = true, color = ObsidianChrome.ink.copy(alpha = 0.2f)),
                        onClick = onBack
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = ObsidianChrome.ink,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        val topArtistsListState = rememberLazyListState()
        val topArtistsOverscroll = rememberElasticListOverscroll(topArtistsListState, headerCount = 1)
        CompositionLocalProvider(LocalOverscrollFactory provides topArtistsOverscroll.factory) {
        LazyColumn(
            state = topArtistsListState,
            modifier = Modifier
                .fillMaxSize()
                .landscapeSafeHorizontalPadding(),
            contentPadding = PaddingValues(bottom = LocalBottomChromeClearance.current)
        ) {
            item(key = "top_artists_spacer") {
                Spacer(
                    modifier = Modifier
                        .animatedStatusBarsPadding()
                        .height(58.dp)
                )
            }

            item(key = "top_artists_hero") {
                // Hero Top Artist
                stats.rankedArtists.firstOrNull()?.let { topArtist ->
                    Box(
                        modifier = Modifier
                            .elasticListOverscrollItem(topArtistsOverscroll, "top_artists_hero")
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 10.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        ObsidianChrome.artworkWash(Color(0xFFF6416C)).copy(alpha = 0.85f),
                                        ObsidianChrome.artworkWash(Color(0xFF1E2028))
                                    )
                                )
                            )
                            .clickable { onOpenArtist(topArtist.name) }
                            .padding(22.dp)
                    ) {
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "#1 MOST PLAYED ARTIST",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.4.sp
                                    ),
                                    color = ObsidianChrome.ink.copy(alpha = 0.85f)
                                )
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(ObsidianChrome.background),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Person,
                                        contentDescription = null,
                                        tint = ObsidianChrome.ink,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(16.dp))

                            Text(
                                text = topArtist.name,
                                style = MaterialTheme.typography.headlineMedium.copy(
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 28.sp
                                ),
                                color = ObsidianChrome.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )

                            Spacer(modifier = Modifier.height(4.dp))

                            Text(
                                text = "${androidx.compose.ui.res.pluralStringResource(com.varun.obsidian.R.plurals.refactor_total_plays_count, topArtist.totalPlays, topArtist.totalPlays)} across ${androidx.compose.ui.res.pluralStringResource(com.varun.obsidian.R.plurals.refactor_tracks_count, topArtist.trackCount, topArtist.trackCount)}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = ObsidianChrome.ink.copy(alpha = 0.75f)
                            )
                        }
                    }
                }
            }

            item(key = "top_artists_heading") {
                Text(
                    text = "Top 10 Artists of All Time",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
                    ),
                    color = ObsidianChrome.ink,
                    modifier = Modifier
                        .elasticListOverscrollItem(topArtistsOverscroll, "top_artists_heading")
                        .padding(horizontal = 20.dp, vertical = 14.dp)
                )
            }

            // Only Top 10 Artists of All Time
            itemsIndexed(stats.rankedArtists.take(10), key = { index, artist -> "top_artist_${artist.name}_$index" }) { index, artist ->
                Row(
                    modifier = Modifier
                        .elasticListOverscrollItem(topArtistsOverscroll, "top_artist_${artist.name}_$index")
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onOpenArtist(artist.name) }
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${index + 1}",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = if (index == 0) ObsidianChrome.artworkWash(Color(0xFFF6416C)) else ObsidianChrome.ink.copy(alpha = 0.40f),
                        modifier = Modifier.width(32.dp)
                    )

                    // Circular Artist Avatar
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(ObsidianChrome.artworkWash(Color(0xFF1E2028))),
                        contentAlignment = Alignment.Center
                    ) {
                        if (!artist.artworkUrl.isNullOrBlank()) {
                            AsyncImage(
                                model = artist.artworkUrl,
                                contentDescription = artist.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Person,
                                contentDescription = null,
                                tint = ObsidianChrome.ink.copy(alpha = 0.40f),
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(14.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = artist.name,
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = ObsidianChrome.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${androidx.compose.ui.res.pluralStringResource(com.varun.obsidian.R.plurals.refactor_tracks_count, artist.trackCount, artist.trackCount)} in history",
                            style = MaterialTheme.typography.bodySmall,
                            color = ObsidianChrome.ink.copy(alpha = 0.60f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Surface(
                        shape = CircleShape,
                        color = ObsidianChrome.ink.copy(alpha = 0.08f)
                    ) {
                        Text(
                            text = "${artist.totalPlays} plays",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = ObsidianChrome.ink.copy(alpha = 0.70f),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
        }
    }
}

// ═══════════════════════════════════════════════════════════════════════════════
// DEDICATED PAGE 4: TOP ALBUMS & RELEASES (Actual Albums from Music History)
// ═══════════════════════════════════════════════════════════════════════════════
@Composable
private fun TopAlbumsDetailPage(
    stats: HistoryStats,
    themeColor: Color,
    onBack: () -> Unit,
    onOpenAlbum: (AlbumStat) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        ObsidianChrome.artworkWash(Color(0xFF1A0E30)),
                        ObsidianChrome.artworkWash(Color(0xFF0D0619)),
                        ObsidianChrome.artworkWash(Color(0xFF0A0612)),
                        ObsidianChrome.background
                    )
                )
            )
    ) {
        // Floating Solid Black Back Arrow (No Blur, Pinned at top-left)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .animatedStatusBarsPadding()
                .landscapeSafeHorizontalPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .zIndex(20f)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(ObsidianChrome.background)
                    .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.22f), CircleShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(bounded = true, color = ObsidianChrome.ink.copy(alpha = 0.2f)),
                        onClick = onBack
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = ObsidianChrome.ink,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        val topAlbumsListState = rememberLazyListState()
        val topAlbumsOverscroll = rememberElasticListOverscroll(topAlbumsListState, headerCount = 1)
        CompositionLocalProvider(LocalOverscrollFactory provides topAlbumsOverscroll.factory) {
        LazyColumn(
            state = topAlbumsListState,
            modifier = Modifier
                .fillMaxSize()
                .landscapeSafeHorizontalPadding(),
            contentPadding = PaddingValues(bottom = LocalBottomChromeClearance.current)
        ) {
            item(key = "top_albums_spacer") {
                Spacer(
                    modifier = Modifier
                        .animatedStatusBarsPadding()
                        .height(58.dp)
                )
            }

            item(key = "top_albums_hero") {
                // Hero #1 Most Played Album
                stats.rankedAlbums.firstOrNull()?.let { topAlbum ->
                    Box(
                        modifier = Modifier
                            .elasticListOverscrollItem(topAlbumsOverscroll, "top_albums_hero")
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 10.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        ObsidianChrome.artworkWash(Color(0xFF7A68FA)).copy(alpha = 0.85f),
                                        ObsidianChrome.artworkWash(Color(0xFF1E2028))
                                    )
                                )
                            )
                            .clickable { onOpenAlbum(topAlbum) }
                            .padding(22.dp)
                    ) {
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "#1 MOST PLAYED ALBUM",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.4.sp
                                    ),
                                    color = ObsidianChrome.ink.copy(alpha = 0.85f)
                                )
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(ObsidianChrome.background),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Album,
                                        contentDescription = null,
                                        tint = ObsidianChrome.ink,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(16.dp))

                            Text(
                                text = topAlbum.title,
                                style = MaterialTheme.typography.headlineMedium.copy(
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 26.sp
                                ),
                                color = ObsidianChrome.ink,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )

                            Spacer(modifier = Modifier.height(4.dp))

                            Text(
                                text = "${topAlbum.artist} • ${topAlbum.totalPlays} plays across ${topAlbum.trackCount} track${if (topAlbum.trackCount > 1) "s" else ""}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = ObsidianChrome.ink.copy(alpha = 0.75f)
                            )
                        }
                    }
                }
            }

            item(key = "top_albums_heading") {
                Text(
                    text = "Top Albums & Releases",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
                    ),
                    color = ObsidianChrome.ink,
                    modifier = Modifier
                        .elasticListOverscrollItem(topAlbumsOverscroll, "top_albums_heading")
                        .padding(horizontal = 20.dp, vertical = 14.dp)
                )
            }

            itemsIndexed(stats.rankedAlbums, key = { index, album -> "top_album_${album.title}_${album.artist}_$index" }) { index, album ->
                Row(
                    modifier = Modifier
                        .elasticListOverscrollItem(topAlbumsOverscroll, "top_album_${album.title}_${album.artist}_$index")
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onOpenAlbum(album) }
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${index + 1}",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = if (index == 0) ObsidianChrome.artworkWash(Color(0xFF7A68FA)) else ObsidianChrome.ink.copy(alpha = 0.40f),
                        modifier = Modifier.width(32.dp)
                    )

                    // Square rounded album artwork
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(ObsidianChrome.artworkWash(Color(0xFF1E2028))),
                        contentAlignment = Alignment.Center
                    ) {
                        if (!album.artworkUrl.isNullOrBlank()) {
                            AsyncImage(
                                model = album.artworkUrl,
                                contentDescription = album.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Album,
                                contentDescription = null,
                                tint = ObsidianChrome.ink.copy(alpha = 0.40f),
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(14.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = album.title,
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = ObsidianChrome.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${album.artist} • ${album.trackCount} track${if (album.trackCount > 1) "s" else ""}",
                            style = MaterialTheme.typography.bodySmall,
                            color = ObsidianChrome.ink.copy(alpha = 0.60f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Surface(
                        shape = CircleShape,
                        color = ObsidianChrome.ink.copy(alpha = 0.08f)
                    ) {
                        Text(
                            text = "${album.totalPlays} plays",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = ObsidianChrome.ink.copy(alpha = 0.70f),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
        }
    }
}

/**
 * Single Featured Card with animated live gradient, pure white symbol inside black circle,
 * zero card outline, and high-contrast typography.
 */
@Composable
private fun ListeningExperienceCreditCard(
    label: String,
    value: String,
    detail: String?,
    holder: String = "OBSIDIAN LISTENER",
    icon: ImageVector,
    gradientColors: List<Color>,
    offsetFraction: Float,
    thumbnailUrl: String? = null,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val angle = offsetFraction * Math.PI.toFloat() * 2f
    val startX = 200f + 160f * cos(angle)
    val startY = 80f + 60f * sin(angle)
    val endX = 750f - 160f * cos(angle)
    val endY = 550f - 60f * sin(angle)

    val lightMode = ObsidianChrome.lightMode
    val liveBrush = remember(gradientColors, offsetFraction, lightMode) {
        Brush.linearGradient(
            colors = gradientColors.map(ObsidianChrome::artworkWash),
            start = Offset(startX, startY),
            end = Offset(endX, endY)
        )
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(185.dp)
            .then(
                if (lightMode) Modifier.shadow(
                    elevation = 3.dp,
                    shape = RoundedCornerShape(22.dp),
                    clip = false,
                    ambientColor = Color(0x150F172A),
                    spotColor = Color(0x24152034)
                ) else Modifier.shadow(16.dp, RoundedCornerShape(22.dp), clip = false)
            )
            .clip(RoundedCornerShape(22.dp))
            .background(liveBrush)
            .then(if (lightMode) Modifier.border(1.dp, Color(0x150F172A), RoundedCornerShape(22.dp)) else Modifier)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(bounded = true, color = ObsidianChrome.ink.copy(alpha = 0.20f)),
                        onClick = onClick
                    )
                } else Modifier
            )
    ) {
        // Deepening gradient overlay for high contrast and readability
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to ObsidianChrome.neutral(Color.Black.copy(alpha = 0.20f), Color.Transparent),
                        0.45f to ObsidianChrome.neutral(Color.Black.copy(alpha = 0.38f), Color.Transparent),
                        1.0f to ObsidianChrome.neutral(Color.Black.copy(alpha = 0.68f), Color.Transparent)
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 16.dp)
        ) {
            // Header Row: Tracked title on left, White icon inside black circle on right
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "YOUR LISTENING EXPERIENCE",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp,
                        fontSize = 10.5.sp
                    ),
                    color = ObsidianChrome.ink.copy(alpha = 0.78f)
                )

                // White symbol inside solid black circle
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(ObsidianChrome.background),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = ObsidianChrome.ink,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            // Headline Value
            Text(
                text = value,
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 24.sp,
                    lineHeight = 28.sp
                ),
                color = ObsidianChrome.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(2.dp))

            // Subtitle label
            Text(
                text = label.uppercase(Locale.getDefault()),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.6.sp,
                    fontSize = 10.sp
                ),
                color = ObsidianChrome.ink.copy(alpha = 0.70f)
            )

            Spacer(modifier = Modifier.weight(0.9f))

            // Footer Row: Holder name on left, detail on right
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = holder.uppercase(Locale.getDefault()),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 1.2.sp,
                            fontSize = 11.sp
                        ),
                        color = ObsidianChrome.ink.copy(alpha = 0.90f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!detail.isNullOrBlank()) {
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = ObsidianChrome.ink.copy(alpha = 0.65f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (!thumbnailUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = thumbnailUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(6.dp))
                    )
                }
            }
        }
    }
}

/**
 * Single Track row in History with artwork, title, artist, timestamp, and improved circular delete button.
 */
@Composable
private fun HistoryTrackRow(
    item: HistoryItem,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = true, color = ObsidianChrome.ink.copy(alpha = 0.15f)),
                onClick = onClick
            )
            .padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Thumbnail Artwork
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(ObsidianChrome.artworkWash(Color(0xFF1E2028))),
            contentAlignment = Alignment.Center
        ) {
            if (!item.result.thumbnailUrl.isNullOrBlank()) {
                AsyncImage(
                    model = item.result.thumbnailUrl,
                    contentDescription = item.result.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = ObsidianChrome.ink.copy(alpha = 0.50f),
                    modifier = Modifier.size(24.dp)
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        // Title and Uploader
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.result.title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = ObsidianChrome.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = item.result.uploader.ifBlank { "Unknown Artist" },
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                color = ObsidianChrome.ink.copy(alpha = 0.60f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Timestamp
        if (item.timestamp.isNotBlank()) {
            Text(
                text = item.timestamp,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = ObsidianChrome.neutral(Color.White.copy(alpha = 0.40f), Color(0xFF6A6258)),
                modifier = Modifier.padding(horizontal = 6.dp)
            )
        }

        // Improved circular delete button
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(ObsidianChrome.ink.copy(alpha = 0.08f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(bounded = true, color = Color(0xFFFF5252).copy(alpha = 0.30f)),
                    onClick = onDelete
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Remove from history",
                tint = ObsidianChrome.ink.copy(alpha = 0.75f),
                modifier = Modifier.size(16.dp)
            )
        }
    }
}
