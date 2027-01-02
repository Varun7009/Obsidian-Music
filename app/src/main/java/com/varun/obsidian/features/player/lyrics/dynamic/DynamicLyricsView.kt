package com.varun.obsidian.features.player.lyrics.dynamic

import com.varun.obsidian.core.ui.backdropSource
import androidx.compose.animation.animateColorAsState

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.graphics.drawable.toBitmap
import androidx.palette.graphics.Palette
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.varun.obsidian.core.music.LyricLine as ObsidianLyricLine
import com.varun.obsidian.core.music.lyrics.LyricsProviderState
import com.varun.obsidian.core.music.lyrics.LyricsSource
import com.varun.obsidian.core.playback.PlaybackState
import dev.chrisbanes.haze.HazeState
import androidx.compose.runtime.CompositionLocalProvider
import com.varun.obsidian.core.ui.LocalHazeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

// --- Swept Lyrics Typography & Physics Constants ---
private const val UNSUNG_ALPHA = 0.42f
private const val GLOW_ALPHA = 0.85f
private const val GLOW_AURA_ALPHA = 0.36f
private val GLOW_RADIUS = 7.dp
private val GLOW_AURA_RADIUS = 14.dp
private val GLOW_ROOM = 12.dp

private val BACKING_FONT_SIZE = 23.sp
private val BACKING_LINE_HEIGHT = 29.sp
private const val BACKING_ALPHA = 0.72f
private const val BACKING_OPEN_MS = 400
private const val BACKING_LEAD_MS = 250L
private const val BACKING_CLOSE_MS = 450
private val BACKING_RISE = 6.dp
private const val BACKING_REST_SCALE = 0.94f
private const val BACKING_FADE_LEAD = 1.6f

private const val PHASE_BEFORE = 0
private const val PHASE_MOVING = 1
private const val PHASE_AFTER = 2
private const val GAP_RUNNING = -1f

private val WIPE_FEATHER = 34.dp
private val WORD_RISE = 3.2.dp
private const val GROW_HEADROOM = 3.5f
private val DUET_LANE = 44.dp

private val GAP_ROW_HEIGHT = 40.dp
private val GAP_ROW_SPACING = 16.dp
private const val GAP_DOTS = 3
private val GAP_DOT_SIZE = 13.dp
private val GAP_DOT_GAP = 5.dp
private const val GAP_DOT_REST = 0.25f
private const val GAP_REST_SCALE = 0.76f

private val LINE_FALLOFF_ALPHA = floatArrayOf(1f, 0.78f, 0.62f, 0.48f, 0.36f)
private val LINE_FALLOFF_BLUR = arrayOf(0.dp, 1.dp, 1.dp, 1.7.dp, 2.4.dp)
private const val BROWSING_ALPHA = 0.8f
private const val INACTIVE_SCALE = 0.98f
private const val PRESSED_SCALE = 0.96f

private const val SCROLL_LEAD_MIN_MS = 380L
private const val SCROLL_LEAD_MAX_MS = 520L
private val LYRIC_EASING = CubicBezierEasing(0.32f, 0.0f, 0.16f, 1.0f)
private const val LYRIC_SETTLE_MS = 420
private const val STAGGER_STEPS = 3
private const val STAGGER_FRACTION = 0.06f

private class ScrollRun(val id: Int, val delta: Float, val durationMs: Int) {
    val spanMs: Float get() = durationMs * (1f + STAGGER_FRACTION * STAGGER_STEPS)
}

private fun scrollLead(lines: List<DynamicLyricLine>, positionMs: Long): Long {
    val current = lines.indexOfLast { it.timeMs <= positionMs }
    if (current < 0) return SCROLL_LEAD_MIN_MS
    val next = lines.getOrNull(current + 1) ?: return SCROLL_LEAD_MIN_MS
    val gap = next.timeMs - lines[current].endMs
    return gap.coerceIn(SCROLL_LEAD_MIN_MS, SCROLL_LEAD_MAX_MS)
}

/**
 * Word-level swept lyrics view built on Compose.
 */
@Composable
fun DynamicLyricsView(
    lyrics: List<ObsidianLyricLine>,
    currentPositionFlow: StateFlow<Long>,
    playbackState: PlaybackState,
    onSeek: (Long) -> Unit,
    artworkUri: String?,
    lyricsBlur: Boolean = true,
    showFluidBackground: Boolean = true,
    syncedLyrics: Boolean = true,
    prioritizeSyllableSync: Boolean = true,
    currentSource: LyricsSource? = null,
    displaySource: LyricsSource? = null,
    isLoading: Boolean = false,
    lyricsProviderStates: Map<LyricsSource, LyricsProviderState> = emptyMap(),
    onSelectLyricsProvider: (LyricsSource) -> Unit = {},
    onRefreshLyricsProviders: (() -> Unit)? = null,
    hazeState: HazeState? = null,
    modifier: Modifier = Modifier
) {
    val effectiveHazeState = hazeState ?: remember { HazeState() }
    var isProviderMenuExpanded by remember { mutableStateOf(false) }

    // Map lyric lines with instrumental gap detection
    val dynamicLines = remember(lyrics) {
        lyrics.toDynamicLyricLines().withInstrumentalGaps()
    }

    val isPlayingState by rememberUpdatedState(playbackState.isPlaying)
    val playhead = remember(currentPositionFlow) {
        DynamicLyricPlayhead(
            positionProvider = { currentPositionFlow.value },
            advancingProvider = { isPlayingState }
        )
    }

    val trackKey = remember(lyrics, displaySource, prioritizeSyllableSync) {
        if (lyrics.isEmpty()) "empty"
        else {
            val hasWordTimings = lyrics.any { it.words.isNotEmpty() && !it.wordsAreSynthetic }
            "${displaySource?.name}_${hasWordTimings}_${lyrics.size}_${lyrics.firstOrNull()?.startTimeMs}_${lyrics.firstOrNull()?.text}"
        }
    }

    val clock = rememberDynamicLyricClock(
        trackKey = trackKey,
        playhead = playhead,
        isPlaying = playbackState.isPlaying
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                // Intercept empty space taps to prevent accidental clicks on player transport
            }
    ) {
        CompositionLocalProvider(LocalHazeState provides effectiveHazeState) {
            if (showFluidBackground) {
            DynamicLiveBackground(
                artworkUri = artworkUri,
                modifier = Modifier
                    .fillMaxSize()
                    .backdropSource(effectiveHazeState)
            )
        }

        val isStillLoading = lyricsProviderStates.values.any { it == com.varun.obsidian.core.music.lyrics.LyricsProviderState.FETCHING }
        if (dynamicLines.isEmpty() || (dynamicLines.size == 1 && (dynamicLines[0].text == "Lyrics not found for this track." || dynamicLines[0].text.startsWith("Lyrics unavailable")))) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = when {
                        dynamicLines.isEmpty() && isStillLoading -> "Loading lyrics..."
                        !syncedLyrics -> "Synced Lyrics Disabled"
                        dynamicLines.isEmpty() -> "No lyrics found"
                        else -> "No lyrics available"
                    },
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Black
                    ),
                    color = Color.White
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = when {
                        dynamicLines.isEmpty() && isStillLoading -> "Searching across providers..."
                        !syncedLyrics -> "Enable Synced Lyrics in Appearance Settings"
                        else -> "Try switching providers below"
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White.copy(alpha = 0.6f),
                    textAlign = TextAlign.Center
                )
            }
        } else {
            DynamicLyricsList(
                lines = dynamicLines,
                clock = clock,
                isPlaying = playbackState.isPlaying,
                onSeekToLine = onSeek,
                lyricsBlur = lyricsBlur,
                isSynced = syncedLyrics,
                modifier = Modifier
                    .fillMaxSize()
                    .backdropSource(effectiveHazeState, zIndex = 2f)
                    .fadingEdges()
            )
        }

        // Full-screen touch interceptor when provider menu is expanded
        if (isProviderMenuExpanded) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { isProviderMenuExpanded = false }
                    )
                    .zIndex(19f)
            )
        }

        // Bottom blur pill for lyrics provider switching
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .windowInsetsPadding(WindowInsets.displayCutout.union(WindowInsets.navigationBars).only(WindowInsetsSides.Horizontal))
                .padding(bottom = 24.dp)
                .zIndex(20f)
        ) {
            com.varun.obsidian.features.player.LyricsProviderPill(
                currentSource = currentSource,
                displaySource = displaySource ?: currentSource,
                states = lyricsProviderStates,
                isExpanded = isProviderMenuExpanded,
                isLoading = isLoading,
                onExpandedChange = { isProviderMenuExpanded = it },
                onSelectSource = onSelectLyricsProvider,
                onRefreshAll = onRefreshLyricsProviders,
                artworkUri = artworkUri,
                hazeState = effectiveHazeState
            )
        }
        }
    }
}

/**
 * The auto-scrolling list of swept lyric lines.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DynamicLyricsList(
    lines: List<DynamicLyricLine>,
    clock: MutableLongState,
    isPlaying: Boolean,
    onSeekToLine: (Long) -> Unit,
    lyricsBlur: Boolean,
    isSynced: Boolean,
    modifier: Modifier = Modifier,
) {
    val duet = remember(lines) { lines.any { it.alignment == DynamicLyricAlignment.End } }

    val activeRows by remember(lines, isSynced) {
        derivedStateOf {
            if (!isSynced) emptyList() else activeLyricRows(lines, clock.longValue)
        }
    }

    val scrollLine = activeRows.firstOrNull() ?: -1

    val leadLine by remember(lines, isSynced) {
        derivedStateOf {
            if (!isSynced) {
                -1
            } else {
                val now = clock.longValue
                activeLyricRows(lines, now + scrollLead(lines, now)).firstOrNull() ?: -1
            }
        }
    }

    val focusLine = if (leadLine >= 0) leadLine else scrollLine
    val listState = rememberLazyListState()
    val viewportHeight by remember(listState) {
        derivedStateOf { listState.layoutInfo.viewportSize.height }
    }

    var browsingByDrag by remember { mutableStateOf(false) }

    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                browsingByDrag = true
            }
        }
    }

    val currentLine by rememberUpdatedState(focusLine)
    val activeOnScreen by remember(listState) {
        derivedStateOf {
            listState.layoutInfo.visibleItemsInfo.any { it.index == currentLine }
        }
    }

    LaunchedEffect(browsingByDrag, activeOnScreen, listState.isScrollInProgress, isPlaying) {
        if (isPlaying && browsingByDrag && activeOnScreen && !listState.isScrollInProgress) {
            delay(600)
            browsingByDrag = false
        }
    }

    LaunchedEffect(browsingByDrag, listState.isScrollInProgress, isPlaying) {
        if (isPlaying && browsingByDrag && !listState.isScrollInProgress) {
            delay(5_000)
            browsingByDrag = false
        }
    }

    var run by remember(lines) { mutableStateOf(ScrollRun(0, 0f, LYRIC_SETTLE_MS)) }
    val since = remember(lines) { mutableFloatStateOf(0f) }

    LaunchedEffect(run.id) {
        if (run.id == 0 || abs(run.delta) <= 1.5f) return@LaunchedEffect
        animate(
            initialValue = 0f,
            targetValue = run.spanMs,
            animationSpec = tween(run.spanMs.toInt(), easing = LinearEasing),
        ) { value, _ -> since.floatValue = value }
    }

    LaunchedEffect(browsingByDrag) {
        if (browsingByDrag && run.delta != 0f) {
            since.floatValue = 0f
            run = ScrollRun(0, 0f, LYRIC_SETTLE_MS)
        }
    }

    var placed by remember(lines) { mutableStateOf(false) }
    val density = LocalDensity.current
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val isLandscape = configuration.screenWidthDp > configuration.screenHeightDp
    val topFocalDp = if (isLandscape) 64.dp else 140.dp
    val bottomPadFraction = if (isLandscape) 0.58f else 0.75f
    val horizontalSafePadding = WindowInsets.displayCutout.union(WindowInsets.navigationBars)
        .only(WindowInsetsSides.Horizontal)
        .asPaddingValues()
    val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    val safeStartDp = if (isLandscape) horizontalSafePadding.calculateStartPadding(layoutDirection) else 0.dp
    val safeEndDp = if (isLandscape) horizontalSafePadding.calculateEndPadding(layoutDirection) else 0.dp
    val targetFocalOffset = remember(density, topFocalDp) {
        with(density) { (topFocalDp - GLOW_ROOM).roundToPx() }
    }

    LaunchedEffect(focusLine, browsingByDrag) {
        if (!isSynced || browsingByDrag || focusLine < 0 || focusLine !in lines.indices) return@LaunchedEffect
        val vpHeight = snapshotFlow { listState.layoutInfo.viewportSize.height }.first { it > 0 }
        if (vpHeight <= 0) return@LaunchedEffect
        val visible = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focusLine }
        when {
            !placed -> {
                since.floatValue = 0f
                run = ScrollRun(0, 0f, LYRIC_SETTLE_MS)
                val targetIndex = (focusLine - 1).coerceAtLeast(0)
                listState.scrollToItem(targetIndex, scrollOffset = 0)
                placed = true
                val itemNow = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focusLine }
                if (itemNow != null) {
                    val delta = (itemNow.offset - targetFocalOffset).toFloat()
                    if (abs(delta) > 1.5f) {
                        listState.scrollBy(delta)
                    }
                }
            }
            visible != null -> {
                val rawDelta = (visible.offset - targetFocalOffset).toFloat()
                // Never run a staggered wave when LazyColumn is clamped at top/bottom edge
                // or when the line won't actually move — eliminates the first-line bounce.
                val blockedByEdge = (rawDelta < 0f && !listState.canScrollBackward) ||
                    (rawDelta > 0f && !listState.canScrollForward)
                if (!blockedByEdge && abs(rawDelta) > 1.5f) {
                    val span = scrollLead(lines, clock.longValue).toInt().coerceIn(380, 520)
                    // Reset since BEFORE updating run so frame 0 has zero jump/bounce.
                    since.floatValue = 0f
                    run = ScrollRun(run.id + 1, rawDelta, span)
                    listState.animateScrollBy(
                        value = rawDelta,
                        animationSpec = tween(durationMillis = span, easing = LYRIC_EASING),
                    )
                } else {
                    since.floatValue = 0f
                    run = ScrollRun(0, 0f, LYRIC_SETTLE_MS)
                }
            }
            else -> {
                since.floatValue = 0f
                run = ScrollRun(0, 0f, LYRIC_SETTLE_MS)
                val targetIndex = (focusLine - 1).coerceAtLeast(0)
                listState.animateScrollToItem(targetIndex, scrollOffset = 0)
                val itemNow = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focusLine }
                if (itemNow != null) {
                    val delta = (itemNow.offset - targetFocalOffset).toFloat()
                    if (abs(delta) > 1.5f) {
                        listState.animateScrollBy(
                            value = delta,
                            animationSpec = tween(durationMillis = 260, easing = LYRIC_EASING),
                        )
                    }
                }
            }
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(
            top = topFocalDp - GLOW_ROOM,
            bottom = with(LocalDensity.current) { viewportHeight.toDp() } * bottomPadFraction,
            start = (24.dp - GLOW_ROOM) + safeStartDp,
            end = (24.dp - GLOW_ROOM) + safeEndDp,
        ),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        itemsIndexed(lines) { index, line ->
            val offset = if (scrollLine < 0) 0 else index - scrollLine
            val distance = abs(offset)
            val isActive = isSynced && index in activeRows
            val step = distance.coerceAtMost(LINE_FALLOFF_ALPHA.lastIndex)

            val blur by animateDpAsState(
                targetValue = when {
                    !isSynced || !lyricsBlur || browsingByDrag || isActive -> 0.dp
                    else -> LINE_FALLOFF_BLUR[step]
                },
                animationSpec = tween(LYRIC_SETTLE_MS, easing = LYRIC_EASING),
                label = "lyricBlur",
            )
            val lineAlpha by animateFloatAsState(
                targetValue = when {
                    !isSynced -> 0.95f
                    isActive -> 1f
                    browsingByDrag -> BROWSING_ALPHA
                    else -> LINE_FALLOFF_ALPHA[step]
                },
                animationSpec = tween(LYRIC_SETTLE_MS, easing = LYRIC_EASING),
                label = "lyricAlpha",
            )

            if (line.isGap) {
                // 3-dot instrumental pulsing interlude
                val until = lines.getOrNull(index + 1)?.timeMs ?: line.endMs
                val gapFill = remember(line, until, clock) {
                    derivedStateOf(structuralEqualityPolicy()) {
                        val now = clock.longValue
                        when {
                            now <= line.timeMs -> 0f
                            now >= until -> 1f
                            else -> GAP_RUNNING
                        }
                    }
                }
                val swell by animateFloatAsState(
                    targetValue = if (isActive) 1f else 0f,
                    animationSpec = tween(
                        durationMillis = if (isActive) 400 else 350,
                        easing = LYRIC_EASING,
                    ),
                    label = "gapSwell",
                )

                Box(
                    contentAlignment = Alignment.CenterStart,
                    modifier = Modifier
                        .height((GAP_ROW_HEIGHT + GAP_ROW_SPACING) * swell)
                        .clipToBounds(),
                ) {
                    Box(
                        modifier = Modifier
                            .blur(blur, BlurredEdgeTreatment.Unbounded)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = isSynced) { onSeekToLine(line.timeMs) }
                            .padding(GLOW_ROOM)
                            .size(
                                width = GAP_DOT_SIZE * 3 + GAP_DOT_GAP * 2,
                                height = GAP_DOT_SIZE,
                            )
                            .graphicsLayer {
                                val grow = GAP_REST_SCALE + (1f - GAP_REST_SCALE) * swell
                                scaleX = grow
                                scaleY = grow
                                transformOrigin = TransformOrigin(0f, 0.5f)
                                alpha = lineAlpha * swell
                            }
                            .drawBehind {
                                val span = (until - line.timeMs).coerceAtLeast(1L)
                                val through = gapFill.value.takeUnless { it == GAP_RUNNING }
                                    ?: ((clock.longValue - line.timeMs).toFloat() / span).coerceIn(0f, 1f)
                                val radius = GAP_DOT_SIZE.toPx() / 2f
                                val stride = (GAP_DOT_SIZE + GAP_DOT_GAP).toPx()
                                repeat(GAP_DOTS) { dot ->
                                    val lit = (through * GAP_DOTS - dot).coerceIn(0f, 1f)
                                    drawCircle(
                                        color = Color.White.copy(
                                            alpha = GAP_DOT_REST + (1f - GAP_DOT_REST) * lit,
                                        ),
                                        radius = radius,
                                        center = Offset(radius + dot * stride, size.height / 2f),
                                    )
                                }
                            }
                            .semantics { contentDescription = "Instrumental Break" }
                    )
                }
            } else {
                val alignEnd = duet && line.alignment == DynamicLyricAlignment.End
                val style = MaterialTheme.typography.headlineLarge.copy(
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 32.sp,
                    lineHeight = 39.sp,
                    fontWeight = FontWeight.ExtraBold,
                    textAlign = if (alignEnd) TextAlign.End else TextAlign.Start,
                )

                val sung = offset < 0
                val behind = if (run.delta >= 0f) index - focusLine else focusLine - index
                val staggerDelay = if (run.id == 0 || abs(run.delta) <= 1.5f) {
                    0f
                } else {
                    behind.coerceIn(0, STAGGER_STEPS) * STAGGER_FRACTION * run.durationMs
                }

                val interaction = remember { MutableInteractionSource() }
                val pressed by interaction.collectIsPressedAsState()
                val scale by animateFloatAsState(
                    targetValue = when {
                        pressed -> PRESSED_SCALE
                        isActive -> 1f
                        else -> INACTIVE_SCALE
                    },
                    animationSpec = tween(
                        durationMillis = if (pressed) 120 else LYRIC_SETTLE_MS,
                        easing = LYRIC_EASING,
                    ),
                    label = "lyricScale",
                )

                val glow by animateFloatAsState(
                    targetValue = if (isActive && lyricsBlur) GLOW_ALPHA else 0f,
                    animationSpec = tween(durationMillis = 420),
                    label = "lyricGlow",
                )

                val shape = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = if (duet && alignEnd) DUET_LANE else 0.dp,
                        end = if (duet && !alignEnd) DUET_LANE else 0.dp,
                    )
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        transformOrigin = TransformOrigin(if (alignEnd) 1f else 0f, 0.5f)
                        alpha = lineAlpha
                        translationY = if (staggerDelay <= 0f) {
                            0f
                        } else {
                            val elapsed = since.floatValue
                            run.delta * (
                                LYRIC_EASING.transform(
                                    (elapsed / run.durationMs).coerceIn(0f, 1f),
                                ) - LYRIC_EASING.transform(
                                    ((elapsed - staggerDelay) / run.durationMs).coerceIn(0f, 1f),
                                )
                            )
                        }
                    }
                    .blur(blur, BlurredEdgeTreatment.Unbounded)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(
                        enabled = isSynced,
                        interactionSource = interaction,
                        indication = null,
                    ) { onSeekToLine(line.timeMs) }

                Column(modifier = shape) {
                    DynamicPanelVoice(
                        line = line,
                        clock = clock,
                        style = style,
                        isActive = isActive,
                        sung = sung,
                        synced = isSynced,
                        browsing = browsingByDrag,
                        glowAlpha = glow,
                        room = GLOW_ROOM,
                        alignEnd = alignEnd,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    line.background?.let { backing ->
                        DynamicPanelVoice(
                            line = backing.withoutBracketPunctuation(),
                            clock = clock,
                            style = style.copy(
                                fontSize = BACKING_FONT_SIZE,
                                lineHeight = BACKING_LINE_HEIGHT,
                            ),
                            isActive = isActive,
                            sung = sung,
                            synced = isSynced,
                            browsing = browsingByDrag,
                            glowAlpha = 0f,
                            room = 0.dp,
                            alignEnd = alignEnd,
                            rise = false,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = GLOW_ROOM, end = GLOW_ROOM, bottom = GLOW_ROOM)
                                .graphicsLayer { alpha = BACKING_ALPHA },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Handles individual voice line presentation: word-synced vs line-synced.
 */
@Composable
private fun DynamicPanelVoice(
    line: DynamicLyricLine,
    clock: MutableLongState,
    style: TextStyle,
    isActive: Boolean,
    sung: Boolean,
    synced: Boolean,
    browsing: Boolean,
    glowAlpha: Float,
    room: Dp,
    alignEnd: Boolean,
    rise: Boolean = true,
    modifier: Modifier = Modifier,
) {
    if (line.isWordSynced && !browsing) {
        val tail by animateFloatAsState(
            targetValue = if (sung) 1f else UNSUNG_ALPHA,
            label = "lyricTail",
        )
        ObsidianSweptLyricLine(
            line = line,
            clock = clock,
            style = style,
            dimAlpha = tail,
            modifier = modifier,
            glowAlpha = glowAlpha,
            glowRoom = room,
            feather = isActive,
            rise = rise,
            alignEnd = alignEnd,
        )
    } else if (line.isWordSynced) {
        val tail by animateFloatAsState(
            targetValue = if (sung) 1f else UNSUNG_ALPHA,
            label = "lyricTail",
        )
        ObsidianSweptLyricLine(
            line = line,
            clock = clock,
            style = style,
            dimAlpha = tail,
            modifier = modifier,
            glowAlpha = 0f,
            glowRoom = room,
            rise = rise,
            alignEnd = alignEnd,
        )
    } else {
        val lit by animateFloatAsState(
            targetValue = if (!synced || sung || isActive) 1f else UNSUNG_ALPHA,
            animationSpec = tween(durationMillis = 360, easing = LYRIC_EASING),
            label = "lyricLit",
        )
        Box(
            modifier = modifier,
            contentAlignment = if (alignEnd) Alignment.TopEnd else Alignment.TopStart,
        ) {
            if (isActive && glowAlpha > 0.01f && !browsing) {
                Text(
                    text = line.text,
                    style = style,
                    color = Color.White,
                    modifier = Modifier
                        .graphicsLayer { alpha = glowAlpha * 0.42f }
                        .blur(radius = GLOW_AURA_RADIUS, edgeTreatment = BlurredEdgeTreatment.Unbounded)
                        .padding(room),
                )
            }
            Text(
                text = line.text,
                style = style,
                color = Color.White.copy(alpha = lit),
                modifier = Modifier.padding(room),
            )
        }
    }
}

/**
 * SweptLyricLine: The core swept-lyrics text renderer.
 * Multi-layer stacked text: dim unsung copy, bright sung copy clipped by syllable sweep,
 * and blooming halo copy for held notes.
 */
@Composable
private fun ObsidianSweptLyricLine(
    line: DynamicLyricLine,
    clock: MutableLongState,
    style: TextStyle,
    dimAlpha: Float,
    modifier: Modifier = Modifier,
    glowAlpha: Float = 0f,
    glowRoom: Dp = 0.dp,
    feather: Boolean = false,
    rise: Boolean = true,
    alignEnd: Boolean = false,
) {
    var layout by remember(line) { mutableStateOf<TextLayoutResult?>(null) }
    val growth = remember { CharGrowth() }

    val phase = remember(line, clock) {
        derivedStateOf(structuralEqualityPolicy()) {
            val now = clock.longValue
            when {
                now < line.animatesFromMs -> PHASE_BEFORE
                now > line.animatesUntilMs -> PHASE_AFTER
                else -> PHASE_MOVING
            }
        }
    }

    val drawnAt: () -> Long = {
        when (phase.value) {
            PHASE_MOVING -> clock.longValue
            PHASE_BEFORE -> line.animatesFromMs - 1
            else -> line.animatesUntilMs + 1
        }
    }

    val roomPadding = if (glowRoom > 0.dp) glowRoom else 0.dp

    val riseAgainst: (Modifier) -> Modifier = { inner ->
        if (!rise) {
            inner
        } else {
            Modifier
                .drawWithContent {
                    val measured = layout
                    if (measured == null || line.words.isEmpty()) {
                        drawContent()
                    } else {
                        riseWith(
                            layout = measured,
                            line = line,
                            positionMs = drawnAt(),
                            inset = glowRoom.toPx(),
                            peak = WORD_RISE.toPx(),
                            growth = growth,
                        )
                    }
                }
                .then(inner)
        }
    }

    val sweep = Modifier.drawWithContent {
        val position = drawnAt()
        when {
            position >= line.endMs -> drawContent()
            position <= line.animatesFromMs -> Unit
            else -> layout?.let {
                val headroomTop = (WORD_RISE.toPx() * GROW_HEADROOM) + 4.dp.toPx()
                val headroomBottom = 6.dp.toPx()
                sweepTo(
                    layout = it,
                    revealedChars = line.revealedChars(position),
                    spans = line.sweepSpans,
                    feather = feather,
                    headroomTop = headroomTop,
                    headroomBottom = headroomBottom,
                )
            }
        }
    }

    Box(
        modifier = modifier,
        contentAlignment = if (alignEnd) Alignment.TopEnd else Alignment.TopStart,
    ) {
        // 1. Dim unsung layer
        Text(
            text = line.text,
            style = style,
            color = Color.White.copy(alpha = dimAlpha),
            onTextLayout = { layout = it },
            modifier = riseAgainst(Modifier.padding(roomPadding)),
        )

        // 2a. Wide soft ambient swept aura across ALL sung words on the active line
        if (glowAlpha > 0.01f) {
            Text(
                text = line.text,
                style = style,
                color = Color.White,
                modifier = Modifier
                    .graphicsLayer { alpha = glowAlpha * GLOW_AURA_ALPHA }
                    .blur(radius = GLOW_AURA_RADIUS, edgeTreatment = BlurredEdgeTreatment.Unbounded)
                    .padding(roomPadding)
                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                    .then(sweep),
            )
        }

        // 2b. Focused per-word blooming glow layer (EVERY active word + heightened held-note bloom)
        if (glowAlpha > 0.01f) {
            Text(
                text = line.text,
                style = style,
                color = Color.White,
                modifier = Modifier
                    .graphicsLayer { alpha = glowAlpha }
                    .blur(radius = GLOW_RADIUS, edgeTreatment = BlurredEdgeTreatment.Unbounded)
                    .padding(roomPadding)
                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                    .drawWithContent {
                        val measured = layout ?: return@drawWithContent
                        glowActiveAndGrown(
                            layout = measured,
                            line = line,
                            positionMs = drawnAt(),
                            inset = glowRoom.toPx(),
                            peak = WORD_RISE.toPx(),
                            growth = growth,
                        )
                    },
            )
        }

        // 3. Bright sung layer with feathered karaoke sweep
        Text(
            text = line.text,
            style = style,
            color = Color.White,
            modifier = riseAgainst(
                Modifier
                    .graphicsLayer(
                        compositingStrategy = if (feather) {
                            CompositingStrategy.Offscreen
                        } else {
                            CompositingStrategy.Auto
                        }
                    )
                    .padding(roomPadding)
                    .then(sweep),
            ),
        )
    }
}

/**
 * Draws luminous glow clipped to every active word AND heightened per-letter bloom
 * for sustained held notes (Apple Music-style continuous per-word halo).
 */
private fun ContentDrawScope.glowActiveAndGrown(
    layout: TextLayoutResult,
    line: DynamicLyricLine,
    positionMs: Long,
    inset: Float,
    peak: Float,
    growth: CharGrowth,
) {
    if (!line.hasActiveWordGlow(positionMs)) return
    val em = layout.layoutInput.style.fontSize.toPx()
    val length = layout.layoutInput.text.length
    val ceilingPad = peak * GROW_HEADROOM
    val floorPad = peak * 1.2f

    // 1. Soft focused halo on every currently sung word
    for (index in line.words.indices) {
        val glow = line.wordGlowIntensity(index, positionMs)
        if (glow <= 0.02f) continue
        if (line.growingAt(index)?.takeIf { positionMs in it.startMs..it.restsAtMs } != null) continue
        val span = line.wordSpans.getOrNull(index) ?: continue
        if (span.first > span.last || span.first >= length) continue
        val lastChar = minOf(span.last, length - 1)
        val visualLine = layout.getLineForOffset(span.first)
        val lineEnd = layout.getLineEnd(visualLine, visibleEnd = true)
        val endOffset = minOf(lastChar + 1, lineEnd)
        val from = layout.xOn(span.first, visualLine, inset)
        val to = layout.xOn(endOffset, visualLine, inset)
        if (to <= from) continue
        val lift = line.wordLift(index, positionMs)
        val popScale = line.wordPopScale(index, positionMs)
        val rowTop = layout.getLineTop(visualLine) + inset
        val rowBottom = layout.getLineBottom(visualLine) + inset
        // Never overlap adjacent wrapped lines: prevents dark/alpha bleed onto line 1 when line 2 glows.
        val clipTop = if (visualLine == 0) rowTop - ceilingPad else rowTop
        val clipBottom = if (visualLine == layout.lineCount - 1) rowBottom + floorPad else rowBottom
        val dy = -lift * peak
        val overhangX = (to - from) * (popScale - 1f) * 0.55f + (to - from) * 0.06f
        val wordPaint = androidx.compose.ui.graphics.Paint().apply {
            alpha = (glow * 0.85f).coerceIn(0f, 1f)
        }
        val layerRect = androidx.compose.ui.geometry.Rect(
            left = from - overhangX,
            top = clipTop,
            right = to + overhangX,
            bottom = clipBottom,
        )
        drawContext.canvas.saveLayer(layerRect, wordPaint)
        clipRect(
            left = layerRect.left,
            top = layerRect.top,
            right = layerRect.right,
            bottom = layerRect.bottom,
        ) {
            translate(top = dy) {
                scale(
                    scaleX = popScale,
                    scaleY = popScale,
                    pivot = Offset((from + to) / 2f, (rowTop + rowBottom) / 2f),
                ) {
                    this@glowActiveAndGrown.drawContent()
                }
            }
        }
        drawContext.canvas.restore()
    }

    // 2. Heightened letter-by-letter bloom on held/sustained notes
    if (!line.isGrowing(positionMs)) return
    for (word in line.growingWords) {
        if (positionMs < word.startMs || positionMs > word.restsAtMs) continue
        val span = line.wordSpans.getOrNull(word.index) ?: continue
        if (span.first > span.last || span.first >= length) continue
        val fall = line.wordFall(word.index, positionMs)
        for (char in span.first..minOf(span.last, length - 1)) {
            word.sampleInto(char - span.first, positionMs, growth)
            if (growth.bloom <= 0.01f) continue
            val visualLine = layout.getLineForOffset(char)
            val from = layout.xOn(char, visualLine, inset)
            val to = layout.xOn(char + 1, visualLine, inset)
            if (to <= from) continue
            val dx = growth.shift * em
            val dy = -growth.rise * peak * fall
            val rowTop = layout.getLineTop(visualLine) + inset
            val rowBottom = layout.getLineBottom(visualLine) + inset
            val clipTop = if (visualLine == 0) rowTop - ceilingPad else rowTop
            val clipBottom = if (visualLine == layout.lineCount - 1) rowBottom + floorPad else rowBottom
            val overhang = (to - from) * (growth.scale - 1f) / 2f
            val charPaint = androidx.compose.ui.graphics.Paint().apply {
                alpha = (growth.bloom * 1.15f).coerceIn(0f, 1f)
            }
            val layerRect = androidx.compose.ui.geometry.Rect(
                left = from - overhang + dx,
                top = clipTop,
                right = to + overhang + dx,
                bottom = clipBottom,
            )
            drawContext.canvas.saveLayer(layerRect, charPaint)
            clipRect(
                left = layerRect.left,
                top = layerRect.top,
                right = layerRect.right,
                bottom = layerRect.bottom,
            ) {
                translate(left = dx, top = dy) {
                    scale(
                        growth.scale,
                        growth.scale,
                        Offset((from + to) / 2f, (rowTop + rowBottom) / 2f),
                    ) {
                        this@glowActiveAndGrown.drawContent()
                    }
                }
            }
            drawContext.canvas.restore()
        }
    }
}

/**
 * Replays line segments with vertical lift for active words and held note swelling.
 */
private fun ContentDrawScope.riseWith(
    layout: TextLayoutResult,
    line: DynamicLyricLine,
    positionMs: Long,
    inset: Float,
    peak: Float,
    growth: CharGrowth,
) {
    if (!line.isLifted(positionMs)) {
        drawContent()
        return
    }
    val em = layout.layoutInput.style.fontSize.toPx()
    for (visualLine in 0 until layout.lineCount) {
        val lineStart = layout.getLineStart(visualLine)
        val lineEnd = layout.getLineEnd(visualLine, visibleEnd = true)
        val top = layout.getLineTop(visualLine) + inset
        val bottom = layout.getLineBottom(visualLine) + inset
        var at = lineStart
        var edge = layout.getLineLeft(visualLine) + inset

        for (index in line.words.indices) {
            val span = line.wordSpans.getOrNull(index) ?: continue
            val start = maxOf(span.first, lineStart)
            val end = minOf(span.last + 1, lineEnd)
            if (start >= end) continue

            val held = line.growingAt(index)?.takeIf { positionMs in it.startMs..it.restsAtMs }
            val lift = line.wordLift(index, positionMs)
            val popScale = line.wordPopScale(index, positionMs)
            if (held == null && lift <= 0.01f && popScale <= 1.002f) continue

            val from = layout.xOn(start, visualLine, inset)
            val to = layout.xOn(end, visualLine, inset)
            if (to <= from) continue

            val ceilPad = peak * GROW_HEADROOM
            val floorPad = peak * 1.2f
            val safeTop = if (visualLine == 0) top - ceilPad else top
            val safeBottom = if (visualLine == layout.lineCount - 1) bottom + floorPad else bottom
            if (start > at) sliceRisen(edge, safeTop, from, safeBottom, 0f)
            if (held != null) {
                growEach(
                    layout, held, line, positionMs, visualLine,
                    start, end, top, bottom, safeTop, safeBottom, inset, peak, em, growth,
                )
            } else {
                val overhangX = (to - from) * (popScale - 1f) * 0.55f
                sliceRisen(
                    from = from - overhangX,
                    top = safeTop,
                    to = to + overhangX,
                    bottom = safeBottom,
                    dy = -lift * peak,
                    popScale = popScale,
                    pivot = Offset((from + to) / 2f, (top + bottom) / 2f),
                )
            }
            at = end
            edge = to
        }
        if (at < lineEnd) {
            val safeTop = if (visualLine == 0) top - peak else top
            val safeBottom = if (visualLine == layout.lineCount - 1) bottom + peak else bottom
            sliceRisen(edge, safeTop, layout.getLineRight(visualLine) + inset, safeBottom, 0f)
        }
    }
}

private fun ContentDrawScope.growEach(
    layout: TextLayoutResult,
    word: GrowingWord,
    line: DynamicLyricLine,
    positionMs: Long,
    visualLine: Int,
    start: Int,
    end: Int,
    top: Float,
    bottom: Float,
    clipTop: Float,
    clipBottom: Float,
    inset: Float,
    peak: Float,
    em: Float,
    growth: CharGrowth,
) {
    val fall = line.wordFall(word.index, positionMs)
    val first = line.wordSpans.getOrNull(word.index)?.first ?: 0
    val middle = (top + bottom) / 2f
    for (char in start until end) {
        word.sampleInto(char - first, positionMs, growth)
        val from = layout.xOn(char, visualLine, inset)
        val to = layout.xOn(char + 1, visualLine, inset)
        if (to <= from) continue
        val dx = growth.shift * em
        val dy = -growth.rise * peak * fall
        val overhang = (to - from) * (growth.scale - 1f) / 2f
        clipRect(
            left = from - overhang + dx,
            top = clipTop,
            right = to + overhang + dx,
            bottom = clipBottom,
        ) {
            translate(left = dx, top = dy) {
                scale(growth.scale, growth.scale, Offset((from + to) / 2f, middle)) {
                    this@growEach.drawContent()
                }
            }
        }
    }
}

private fun TextLayoutResult.xOn(offset: Int, visualLine: Int, inset: Float): Float {
    val left = getLineLeft(visualLine) + inset
    val right = getLineRight(visualLine) + inset
    return when {
        offset <= getLineStart(visualLine) -> left
        offset >= getLineEnd(visualLine, visibleEnd = true) -> right
        else -> (getHorizontalPosition(offset, usePrimaryDirection = true) + inset)
            .coerceIn(left, right)
    }
}

private fun ContentDrawScope.sliceRisen(
    from: Float,
    top: Float,
    to: Float,
    bottom: Float,
    dy: Float,
    popScale: Float = 1f,
    pivot: Offset = Offset((from + to) / 2f, (top + bottom) / 2f),
) {
    if (to <= from) return
    clipRect(left = from, top = top, right = to, bottom = bottom) {
        translate(top = dy) {
            if (popScale > 1.002f) {
                scale(scaleX = popScale, scaleY = popScale, pivot = pivot) {
                    this@sliceRisen.drawContent()
                }
            } else {
                this@sliceRisen.drawContent()
            }
        }
    }
}

private fun horizontalAt(
    layout: TextLayoutResult,
    chars: Float,
    visualLine: Int,
    spans: List<IntRange>,
): Float {
    val lineStart = layout.getLineStart(visualLine)
    val lineEnd = layout.getLineEnd(visualLine, visibleEnd = true)
    val word = spans.firstOrNull { chars >= it.first && chars < it.last + 1 }
    if (word != null && word.first >= lineStart && word.last + 1 <= lineEnd) {
        val from = layout.xOn(word.first, visualLine, 0f)
        val to = layout.xOn(word.last + 1, visualLine, 0f)
        return from + (to - from) * (chars - word.first) / (word.last + 1 - word.first)
    }
    val index = chars.toInt().coerceIn(lineStart, lineEnd)
    val here = layout.xOn(index, visualLine, 0f)
    val next = layout.xOn((index + 1).coerceAtMost(lineEnd), visualLine, 0f)
    return here + (next - here) * (chars - index)
}

/**
 * Continuous horizontal gradient sweep shader transitioning syllable text from dimmed to glowing white.
 */
private fun ContentDrawScope.sweepTo(
    layout: TextLayoutResult,
    revealedChars: Float,
    spans: List<IntRange>,
    feather: Boolean,
    headroomTop: Float = 0f,
    headroomBottom: Float = 0f,
) {
    if (revealedChars <= 0f) return
    if (revealedChars >= layout.layoutInput.text.length) {
        drawContent()
        return
    }
    val featherPx = WIPE_FEATHER.toPx()
    for (visualLine in 0 until layout.lineCount) {
        val start = layout.getLineStart(visualLine)
        if (revealedChars <= start) return
        val end = layout.getLineEnd(visualLine, visibleEnd = true)
        val cut = revealedChars < end
        val lineLeft = layout.getLineLeft(visualLine)
        val lineRight = layout.getLineRight(visualLine)
        val right = if (cut) {
            horizontalAt(layout, revealedChars, visualLine, spans)
        } else {
            lineRight
        }
        val top = if (visualLine == 0) layout.getLineTop(visualLine) - headroomTop else layout.getLineTop(visualLine)
        val bottom = if (visualLine == layout.lineCount - 1) layout.getLineBottom(visualLine) + headroomBottom else layout.getLineBottom(visualLine)
        val clipRight = if (feather && cut) {
            (right + featherPx * 0.25f).coerceAtMost(lineRight + featherPx)
        } else {
            right
        }
        val clipLeft = lineLeft - if (feather) 2f else 0f

        if (!feather || !cut) {
            clipRect(
                left = clipLeft,
                top = top,
                right = clipRight,
                bottom = bottom,
            ) {
                this@sweepTo.drawContent()
            }
            continue
        }

        // Isolate the feathered sweep in its own layer per visual line so line 2's DstIn
        // gradient can NEVER erase or cast a dark shadow onto line 1 of a wrapped sentence.
        val fadeStart = right - featherPx
        val fadeEnd = right + featherPx * 0.25f
        val layerRect = androidx.compose.ui.geometry.Rect(
            left = minOf(clipLeft, fadeStart).coerceAtLeast(lineLeft - featherPx),
            top = top,
            right = fadeEnd,
            bottom = bottom,
        )
        drawContext.canvas.saveLayer(layerRect, androidx.compose.ui.graphics.Paint())
        clipRect(
            left = clipLeft,
            top = top,
            right = clipRight,
            bottom = bottom,
        ) {
            this@sweepTo.drawContent()
        }
        clipRect(
            left = layerRect.left,
            top = top,
            right = fadeEnd,
            bottom = bottom,
        ) {
            drawRect(
                brush = Brush.horizontalGradient(
                    0f to Color.White,
                    0.55f to Color.White.copy(alpha = 0.78f),
                    1f to Color.Transparent,
                    startX = fadeStart,
                    endX = fadeEnd,
                ),
                blendMode = BlendMode.DstIn,
            )
        }
        drawContext.canvas.restore()
    }
}

private fun DynamicLyricLine.withoutBracketPunctuation(): DynamicLyricLine = copy(
    text = text.replace("(", "").replace(")", "").trim(),
    words = words.mapNotNull { word ->
        if (word.text.none { it == '(' || it == ')' }) word
        else {
            val stripped = word.text.replace("(", "").replace(")", "").trim()
            if (stripped.isEmpty()) null else word.copy(text = stripped)
        }
    }
)

/**
 * Applies vertical transparency masking to top and bottom bounds of lyrics viewport.
 */
private fun Modifier.fadingEdges(): Modifier = this
    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
    .drawWithContent {
        drawContent()
        drawRect(
            brush = Brush.verticalGradient(
                0.0f to Color.Transparent,
                0.12f to Color.Black,
                0.86f to Color.Black,
                1.0f to Color.Transparent
            ),
            blendMode = BlendMode.DstIn
        )
    }

/**
 * Fluid animated live background derived from album artwork colors.
 */
@Composable
private fun DynamicLiveBackground(
    artworkUri: String?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var extractedColors by remember {
        mutableStateOf(listOf(Color(0xFF2B1B54), Color(0xFFEE4054), Color(0xFF1D2671), Color(0xFFC33764)))
    }
    LaunchedEffect(artworkUri) {
        if (artworkUri != null) {
            val colors = withContext(Dispatchers.IO) {
                try {
                    val loader = context.imageLoader
                    val req = ImageRequest.Builder(context).data(artworkUri).allowHardware(false).size(400).build()
                    val result = loader.execute(req)
                    if (result is SuccessResult) {
                        val palette = Palette.from(result.drawable.toBitmap()).generate()
                        val dominant = Color(palette.getDominantColor(0xFF2B1B54.toInt()))
                        val vibrant = Color(palette.getVibrantColor(0xFFEE4054.toInt()))
                        val darkVibrant = Color(palette.getDarkVibrantColor(0xFF1D2671.toInt()))
                        val muted = Color(palette.getMutedColor(0xFFC33764.toInt()))
                        listOf(dominant, vibrant, darkVibrant, muted)
                    } else null
                } catch (_: Exception) { null }
            }
            if (colors != null) {
                extractedColors = colors
            }
        }
    }

    val c0 by animateColorAsState(extractedColors[0], tween(1200), label = "lyrics_c0")
    val c2 by animateColorAsState(extractedColors[2], tween(1200), label = "lyrics_c2")

    Box(
        modifier = modifier
            .background(
                Brush.verticalGradient(
                    listOf(
                        c0.copy(alpha = 0.55f),
                        c2.copy(alpha = 0.70f),
                        Color(0xFF000000)
                    )
                )
            )
    )
}
