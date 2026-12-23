package com.varun.obsidian.features.discovery

import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.varun.obsidian.core.components.fadingEdge
import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.core.music.hasComplexScript
import com.varun.obsidian.core.utils.ArtworkUtils
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

// ── 2. Kinetic — Rotating artwork spotlight disc + editorial mixed typography + cascade scroll ──

private enum class StoryKineticRole { CONNECTOR_ITALIC, SOLID, OUTLINED, BOXED }

@Immutable
private data class StoryKineticToken(
    val displayText: String,
    val startMs: Long,
    val endMs: Long,
    val role: StoryKineticRole,
    val complexScript: Boolean,
)

private val STORY_CONNECTOR_WORDS = setOf(
    "a", "an", "the", "and", "or", "but", "to", "of", "in", "on", "at", "for", "by", "as", "is", "it",
    "be", "my", "me", "we", "us", "so", "if", "no", "up", "go", "oh", "ah", "uh", "yeah", "hey", "with",
    "from", "into", "that", "this", "your", "when", "then",
)

private fun buildStoryKineticTokens(row: StoryLyricRow): List<StoryKineticToken> {
    if (row.isGap || row.words.isEmpty()) return emptyList()
    val heroIdx = row.words.indices.maxByOrNull { row.words[it].text.length } ?: 0
    val outlineIdx = if (row.words.size >= 3) {
        row.words.indices.firstOrNull { it != heroIdx && row.words[it].text.length >= 4 } ?: -1
    } else -1
    return row.words.mapIndexed { idx, w ->
        val complex = w.text.hasComplexScript()
        val lower = w.text.trim().lowercase().trimEnd(',', '.', '!', '?', ';', ':')
        val role = when {
            idx == heroIdx && w.text.length >= 3 -> StoryKineticRole.BOXED
            !complex && idx == outlineIdx -> StoryKineticRole.OUTLINED
            !complex && row.words.size >= 3 && lower in STORY_CONNECTOR_WORDS -> StoryKineticRole.CONNECTOR_ITALIC
            else -> StoryKineticRole.SOLID
        }
        val text = if (role == StoryKineticRole.CONNECTOR_ITALIC || complex) w.text else w.text.uppercase()
        StoryKineticToken(text, w.startMs, w.endMs, role, complex)
    }
}

private val STORY_KINETIC_BLUR = arrayOf(0.dp, 1.1.dp, 1.8.dp, 2.5.dp)
private const val STORY_KINETIC_STAGGER_STEPS = 4
private const val STORY_KINETIC_STAGGER_FRAC = 0.085f

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StoryKineticLyrics(
    rows: List<StoryLyricRow>,
    positionProvider: () -> Long,
    isPlaying: Boolean,
    artworkUri: String?,
    palette: StoryLyricsPalette,
    fullPage: Boolean,
    reducedEffects: Boolean,
    modifier: Modifier = Modifier,
) {
    val activeIdx by remember(rows) {
        derivedStateOf(structuralEqualityPolicy()) {
            storyActiveRowIndex(rows, positionProvider())
        }
    }
    val leadIdx by remember(rows) {
        derivedStateOf(structuralEqualityPolicy()) {
            val now = positionProvider()
            storyActiveRowIndex(rows, now + storyScrollLeadMs(rows, now).coerceAtLeast(360L))
        }
    }
    val focusIdx = if (leadIdx >= 0) leadIdx else activeIdx
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val context = LocalContext.current

    var discRotation by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isPlaying, reducedEffects) {
        if (!isPlaying || reducedEffects) return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (last != 0L) {
                    val dt = ((now - last) / 1_000_000_000f).coerceIn(0f, 0.08f)
                    discRotation = (discRotation + dt * 13f) % 360f
                }
                last = now
            }
        }
    }

    var scrollRun by remember(rows) { mutableStateOf(StoryScrollRun(0, 0f, 460, STORY_KINETIC_STAGGER_STEPS, STORY_KINETIC_STAGGER_FRAC)) }
    val scrollElapsed = remember(rows) { mutableFloatStateOf(0f) }
    var placed by remember(rows) { mutableStateOf(false) }

    LaunchedEffect(scrollRun.id) {
        if (scrollRun.id == 0) return@LaunchedEffect
        animate(
            initialValue = 0f,
            targetValue = scrollRun.spanMs,
            animationSpec = tween(scrollRun.spanMs.toInt().coerceAtLeast(1), easing = LinearEasing),
        ) { value, _ -> scrollElapsed.floatValue = value }
    }

    val tokenized = remember(rows) { rows.map(::buildStoryKineticTokens) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds(),
    ) {
        val vpHeight = maxHeight
        val centerY = vpHeight * 0.50f
        val centerYPx = with(density) { centerY.toPx() }
        val discSize = minOf(maxWidth * 0.72f, vpHeight * 0.62f).coerceIn(120.dp, 260.dp)

        // Centered rotating blurred artwork spotlight disc (feathered radially — zero hard circle seam).
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(discSize)
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(
                        brush = Brush.radialGradient(
                            0.00f to Color.Black,
                            0.56f to Color.Black,
                            0.84f to Color.Black.copy(alpha = 0.42f),
                            1.00f to Color.Transparent,
                            center = center,
                            radius = size.minDimension * 0.50f,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                },
        ) {
            if (!artworkUri.isNullOrBlank()) {
                AsyncImage(
                    model = remember(artworkUri) { ArtworkUtils.buildArtworkModel(context, artworkUri) },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            rotationZ = discRotation
                            scaleX = 1.06f
                            scaleY = 1.06f
                            alpha = 0.52f
                        }
                        .then(
                            if (!reducedEffects && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                Modifier.blur(9.dp)
                            } else Modifier
                        ),
                )
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.radialGradient(
                            listOf(
                                palette.accent.copy(alpha = 0.22f),
                                palette.backdropTint.copy(alpha = 0.34f),
                                Color.Transparent,
                            )
                        )
                    )
            )
        }

        fun centerDeltaPx(offset: Int, size: Int): Float {
            val top = offset - listState.layoutInfo.viewportStartOffset
            return (top + size * 0.5f) - centerYPx
        }

        LaunchedEffect(focusIdx, centerYPx) {
            val target = focusIdx.coerceIn(0, rows.lastIndex)
            snapshotFlow { listState.layoutInfo.viewportSize.height }.first { it > 0 }
            val visible = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
            when {
                !placed || (visible == null && abs(listState.firstVisibleItemIndex - target) > 2) -> {
                    listState.scrollToItem((target - 1).coerceAtLeast(0), 0)
                    placed = true
                    listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }?.let { item ->
                        val delta = centerDeltaPx(item.offset, item.size)
                        if (abs(delta) > 1.5f) listState.scrollBy(delta)
                    }
                }
                visible != null -> {
                    val delta = centerDeltaPx(visible.offset, visible.size)
                    if (abs(delta) > 1.5f) {
                        val span = storyScrollLeadMs(rows, positionProvider()).toInt().coerceIn(320, 520)
                        scrollElapsed.floatValue = 0f
                        scrollRun = StoryScrollRun(scrollRun.id + 1, delta, span, STORY_KINETIC_STAGGER_STEPS, STORY_KINETIC_STAGGER_FRAC)
                        listState.animateScrollBy(delta, tween(span, easing = StoryKineticEasing))
                    }
                }
                else -> {
                    listState.animateScrollToItem((target - 1).coerceAtLeast(0), 0)
                    listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }?.let { item ->
                        val delta = centerDeltaPx(item.offset, item.size)
                        if (abs(delta) > 1.5f) listState.animateScrollBy(delta, tween(250, easing = StoryKineticEasing))
                    }
                }
            }
        }

        val primarySp = if (fullPage) 22.sp else 18.sp
        val connectorSp = if (fullPage) 16.sp else 13.5.sp
        val strokePx = with(density) { (if (fullPage) 1.4.dp else 1.2.dp).toPx() }
        val repelPx = with(density) { (if (fullPage) 14.dp else 10.dp).toPx() }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .fadingEdge(StoryKineticFadeMask),
        ) {
            LazyColumn(
                state = listState,
                userScrollEnabled = false,
                contentPadding = PaddingValues(
                    top = (centerY - 22.dp).coerceAtLeast(0.dp),
                    bottom = (vpHeight - centerY + 18.dp).coerceAtLeast(48.dp),
                    start = 14.dp,
                    end = 14.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(if (fullPage) 20.dp else 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxSize(),
            ) {
                itemsIndexed(
                    items = rows,
                    key = { idx, item -> "k_${idx}_${item.startMs}_${item.isGap}" },
                ) { index, row ->
                    val isWordActive = index == activeIdx
                    val refFocus = if (focusIdx >= 0) focusIdx else activeIdx
                    val isFocused = index == refFocus
                    val distance = if (refFocus < 0) 1 else abs(index - refFocus)
                    val isUpcoming = refFocus < 0 || index > refFocus
                    val blurDp by animateDpAsState(
                        targetValue = if (reducedEffects || isFocused) 0.dp else STORY_KINETIC_BLUR[distance.coerceAtMost(STORY_KINETIC_BLUR.lastIndex)],
                        animationSpec = tween(420, easing = StoryKineticEasing),
                        label = "kin_blur",
                    )
                    val blockAlpha by animateFloatAsState(
                        targetValue = when {
                            isFocused -> 1f
                            distance == 1 -> if (isUpcoming) 0.44f else 0.34f
                            distance == 2 -> 0.22f
                            else -> 0.12f
                        },
                        animationSpec = tween(if (isFocused) 240 else 440, easing = StoryKineticEasing),
                        label = "kin_alpha",
                    )
                    val blockScale by animateFloatAsState(
                        targetValue = when {
                            isFocused -> 1f
                            distance == 1 -> 0.84f
                            else -> 0.74f
                        },
                        animationSpec = tween(440, easing = StoryKineticEasing),
                        label = "kin_scale",
                    )
                    val repel by animateFloatAsState(
                        targetValue = when {
                            refFocus < 0 || index == refFocus -> 0f
                            index < refFocus -> -1f
                            else -> 1f
                        },
                        animationSpec = tween(460, easing = StoryKineticEasing),
                        label = "kin_repel",
                    )
                    val stepBehind = if (scrollRun.deltaPx >= 0f) (index - focusIdx + 1) else (focusIdx - index + 1)

                    val cascadeMod = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            translationY = storyCascadeOffsetPx(
                                elapsedMs = scrollElapsed.floatValue,
                                durationMs = scrollRun.durationMs,
                                deltaPx = scrollRun.deltaPx,
                                stepBehind = stepBehind,
                                maxSteps = scrollRun.steps,
                                staggerFrac = scrollRun.staggerFrac,
                                easing = StoryKineticEasing,
                            ) + repel * repelPx
                            scaleX = blockScale
                            scaleY = blockScale
                            alpha = blockAlpha
                            transformOrigin = TransformOrigin(0.5f, 0.5f)
                        }
                        .then(
                            if (!reducedEffects && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurDp > 0.05.dp) {
                                Modifier.blur(blurDp)
                            } else Modifier
                        )

                    if (row.isGap) {
                        StoryKineticEqBars(
                            row = row,
                            isActive = isWordActive || isFocused,
                            positionProvider = positionProvider,
                            accent = palette.accent,
                            modifier = cascadeMod,
                        )
                    } else {
                        val tokens = tokenized[index]
                        val hlExit by animateFloatAsState(
                            targetValue = if (isWordActive) 1f else 0f,
                            animationSpec = tween(if (isWordActive) 150 else 320, easing = StoryKineticEasing),
                            label = "kin_hl_exit",
                        )
                        Row(
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = cascadeMod.padding(horizontal = 4.dp, vertical = 4.dp),
                        ) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(if (fullPage) 7.dp else 5.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(if (fullPage) 5.dp else 4.dp, Alignment.CenterVertically),
                                modifier = Modifier.weight(1f, fill = false),
                            ) {
                                tokens.forEach { tok ->
                                    StoryKineticWord(
                                        token = tok,
                                        isActive = isWordActive,
                                        isFocused = isFocused,
                                        isDone = !isUpcoming && !isWordActive && !isFocused,
                                        highlightAlpha = hlExit,
                                        positionProvider = positionProvider,
                                        palette = palette,
                                        primarySp = primarySp,
                                        connectorSp = connectorSp,
                                        strokePx = strokePx,
                                    )
                                }
                            }
                            Spacer(Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .width(2.5.dp)
                                    .height(if (fullPage) 22.dp else 18.dp)
                                    .graphicsLayer {
                                        val now = positionProvider()
                                        val span = (row.endMs - row.startMs).coerceAtLeast(1L)
                                        val p = ((now - row.startMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
                                        val pulse = if (isWordActive) 0.55f + 0.45f * sin(p * 12f) else 0f
                                        alpha = if (isWordActive) pulse * hlExit else 0f
                                    }
                                    .clip(CircleShape)
                                    .background(palette.accent)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StoryKineticWord(
    token: StoryKineticToken,
    isActive: Boolean,
    isFocused: Boolean,
    isDone: Boolean,
    highlightAlpha: Float,
    positionProvider: () -> Long,
    palette: StoryLyricsPalette,
    primarySp: androidx.compose.ui.unit.TextUnit,
    connectorSp: androidx.compose.ui.unit.TextUnit,
    strokePx: Float,
) {
    val wordMod = Modifier.graphicsLayer {
        if (isActive || isFocused) {
            val now = positionProvider()
            val effectiveStart = token.startMs - 85L
            val span = (token.endMs - effectiveStart).coerceAtLeast(140L)
            val raw = ((now - effectiveStart).toFloat() / span.toFloat()).coerceIn(0f, 1.3f)
            val enter = EaseOutCubic.transform(raw.coerceIn(0f, 1f))
            alpha = 0.48f + 0.52f * enter
            translationY = (1f - enter) * (if (token.role == StoryKineticRole.CONNECTOR_ITALIC) 5.dp else 9.dp).toPx()
            val punch = if (raw in 0.01f..0.38f) 0.94f + 0.10f * (raw / 0.38f) else 1f
            scaleX = punch
            scaleY = punch
        }
    }

    val boxWipeProvider: () -> Float = {
        when {
            isActive -> {
                val now = positionProvider()
                val ramp = (token.endMs - token.startMs).coerceIn(130L, 260L).toFloat()
                EaseOutCubic.transform(((now - token.startMs).toFloat() / ramp).coerceIn(0f, 1f))
            }
            isDone && highlightAlpha > 0.02f -> 1f
            else -> 0f
        }
    }

    when (token.role) {
        StoryKineticRole.CONNECTOR_ITALIC -> Text(
            text = token.displayText,
            style = TextStyle(
                fontFamily = FontFamily.Serif,
                fontStyle = FontStyle.Italic,
                fontWeight = FontWeight.Medium,
                fontSize = connectorSp,
                color = Color.White.copy(alpha = 0.90f),
            ),
            maxLines = 1,
            modifier = wordMod,
        )
        StoryKineticRole.BOXED -> {
            val covered by remember(token, isActive, isDone) {
                derivedStateOf { highlightAlpha > 0.35f && boxWipeProvider() > 0.40f }
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = wordMod
                    .drawBehind {
                        val w = boxWipeProvider()
                        if (w > 0.01f && highlightAlpha > 0.01f) {
                            drawRoundRect(
                                color = palette.accent.copy(alpha = highlightAlpha),
                                size = Size(size.width * w, size.height),
                                cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx()),
                            )
                        }
                    }
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = token.displayText,
                    style = TextStyle(
                        fontFamily = if (token.complexScript) FontFamily.SansSerif else StoryDisplayFont,
                        fontWeight = FontWeight.Black,
                        fontSize = primarySp,
                        letterSpacing = if (token.complexScript) 0.sp else (-0.6).sp,
                        color = if (covered) palette.onAccent else Color.White,
                    ),
                    maxLines = 1,
                )
            }
        }
        StoryKineticRole.OUTLINED -> {
            val lit by remember(token, isActive, isDone) {
                derivedStateOf { highlightAlpha > 0.20f && boxWipeProvider() > 0.14f }
            }
            Text(
                text = token.displayText,
                style = TextStyle(
                    fontFamily = StoryDisplayFont,
                    fontWeight = FontWeight.Black,
                    fontSize = primarySp,
                    letterSpacing = (-0.6).sp,
                    color = if (lit) palette.accentAlt else Color.White.copy(alpha = 0.72f),
                    drawStyle = Stroke(width = strokePx, join = StrokeJoin.Round),
                ),
                maxLines = 1,
                modifier = wordMod,
            )
        }
        StoryKineticRole.SOLID -> Text(
            text = token.displayText,
            style = TextStyle(
                fontFamily = if (token.complexScript) FontFamily.SansSerif else StoryDisplayFont,
                fontWeight = FontWeight.Black,
                fontSize = primarySp,
                letterSpacing = if (token.complexScript) 0.sp else (-0.6).sp,
                color = Color.White,
                shadow = if (isActive) Shadow(Color.White.copy(alpha = 0.30f), Offset.Zero, 10f) else null,
            ),
            maxLines = 1,
            modifier = wordMod,
        )
    }
}

@Composable
private fun StoryKineticEqBars(
    row: StoryLyricRow,
    isActive: Boolean,
    positionProvider: () -> Long,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val swell by animateFloatAsState(
        targetValue = if (isActive) 1f else 0f,
        animationSpec = tween(320, easing = StoryKineticEasing),
        label = "kin_eq_swell",
    )
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(34.dp * swell)
            .clipToBounds(),
    ) {
        if (swell > 0.02f) {
            Box(
                modifier = Modifier
                    .size(width = 66.dp, height = 24.dp)
                    .graphicsLayer { alpha = swell }
                    .drawBehind {
                        val now = positionProvider()
                        val span = (row.endMs - row.startMs).coerceAtLeast(1L)
                        val prog = ((now - row.startMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
                        val phase = (now % 1_400L) / 1_400f * (2f * PI.toFloat())
                        val gap = 6.dp.toPx()
                        val barW = ((size.width - gap * 4) / 5f).coerceAtLeast(3.dp.toPx())
                        repeat(5) { idx ->
                            val lit = (prog * 5f - idx).coerceIn(0f, 1f)
                            val wave = 0.5f + 0.5f * sin(phase - idx * 0.72f)
                            val h = size.height * (0.28f + 0.44f * wave + 0.28f * lit).coerceIn(0.24f, 1f)
                            drawRoundRect(
                                color = accent.copy(alpha = 0.30f + 0.70f * lit),
                                topLeft = Offset(idx * (barW + gap), (size.height - h) * 0.5f),
                                size = Size(barW, h),
                                cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                            )
                        }
                    }
            )
        }
    }
}

// ── 3. Timeline — Measured 2D Bezier stepped ribbon + smooth camera + comet + node bloom ──────────

@Immutable
private data class StoryTimelineWordSlot(
    val word: StoryTimedWord,
    val localLeftPx: Float,
    val widthPx: Float,
    val centerXPx: Float,
    val normalLayout: TextLayoutResult,
    val activeLayout: TextLayoutResult,
)

@Immutable
private data class StoryTimelinePhraseNode(
    val row: StoryLyricRow,
    val words: List<StoryTimelineWordSlot>,
    val entryX: Float,
    val exitX: Float,
    val worldY: Float,
)

@Composable
internal fun StoryTimelineLyrics(
    rows: List<StoryLyricRow>,
    positionProvider: () -> Long,
    isPlaying: Boolean,
    palette: StoryLyricsPalette,
    fullPage: Boolean,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val wordSp = if (fullPage) 16.sp else 14.sp
    val normalStyle = remember(wordSp) {
        TextStyle(
            fontFamily = StoryDisplayFont,
            fontSize = wordSp,
            fontWeight = FontWeight.Normal,
            letterSpacing = 0.2.sp,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
        )
    }
    val activeMeasureStyle = remember(normalStyle) {
        normalStyle.copy(fontWeight = FontWeight.ExtraBold)
    }

    val nodes = remember(rows, normalStyle, activeMeasureStyle, density) {
        // Wide graceful S-curve geometry (connector > stepDrop so the rail sweeps smoothly, never kinks).
        val wordGapPx = with(density) { (if (fullPage) 26.dp else 22.dp).toPx() }
        val railPadPx = with(density) { 14.dp.toPx() }
        val stepDropPx = with(density) { (if (fullPage) 58.dp else 44.dp).toPx() }
        val connectorPx = with(density) { (if (fullPage) 74.dp else 56.dp).toPx() }
        val gapStridePx = with(density) { 36.dp.toPx() }
        val emptyNormal = measurer.measure("", style = normalStyle, maxLines = 1, softWrap = false)
        val emptyActive = measurer.measure("", style = activeMeasureStyle, maxLines = 1, softWrap = false)
        var prevExitX = 0f

        rows.mapIndexed { idx, row ->
            val worldY = -idx * stepDropPx
            if (row.isGap) {
                val width = gapStridePx * 2f + railPadPx * 2.8f
                val entryX = if (idx == 0) 0f else prevExitX + connectorPx
                val exitX = entryX + width
                val slots = (0..2).map { d ->
                    val cx = railPadPx * 1.4f + d * gapStridePx
                    val wStart = row.startMs + ((row.endMs - row.startMs) * d / 3L)
                    val wEnd = row.startMs + ((row.endMs - row.startMs) * (d + 1) / 3L)
                    StoryTimelineWordSlot(StoryTimedWord("•", wStart, wEnd, 0..0), cx - 6f, 12f, cx, emptyNormal, emptyActive)
                }
                prevExitX = exitX
                StoryTimelinePhraseNode(row, slots, entryX, exitX, worldY)
            } else {
                val measured = row.words.map { w ->
                    Triple(
                        w,
                        measurer.measure(w.text, style = normalStyle, maxLines = 1, softWrap = false),
                        measurer.measure(w.text, style = activeMeasureStyle, maxLines = 1, softWrap = false),
                    )
                }
                val totalW = measured.sumOf { it.third.size.width.toDouble() }.toFloat() +
                    wordGapPx * (measured.size - 1).coerceAtLeast(0)
                val phraseW = maxOf(totalW + railPadPx * 2f, with(density) { 96.dp.toPx() })
                val entryX = if (idx == 0) 0f else prevExitX + connectorPx
                val exitX = entryX + phraseW
                var cursor = railPadPx
                val slots = measured.map { (w, nLayout, aLayout) ->
                    val wp = aLayout.size.width.toFloat()
                    val slot = StoryTimelineWordSlot(w, cursor, wp, cursor + wp * 0.5f, nLayout, aLayout)
                    cursor += wp + wordGapPx
                    slot
                }
                prevExitX = exitX
                StoryTimelinePhraseNode(row, slots, entryX, exitX, worldY)
            }
        }
    }

    val phraseWordOffsets = remember(nodes) {
        IntArray(nodes.size).also { off ->
            var acc = 0
            for (i in nodes.indices) {
                off[i] = acc
                acc += nodes[i].words.size
            }
        }
    }
    val totalDots = remember(nodes) { nodes.sumOf { it.words.size } }
    val dotGlow = remember(nodes) { FloatArray(totalDots) }
    val dotPast = remember(nodes) { FloatArray(totalDots) }
    val wordGlow = remember(nodes) { FloatArray(totalDots) }
    val phraseReveal = remember(nodes) { FloatArray(nodes.size) { idx -> if (idx == 0) 1f else 0f } }
    val camX = remember(nodes) { mutableFloatStateOf(nodes.firstOrNull()?.entryX ?: 0f) }
    val camY = remember(nodes) { mutableFloatStateOf(nodes.firstOrNull()?.worldY ?: 0f) }
    val frameTick = remember(nodes) { mutableLongStateOf(0L) }
    var camReady by remember(nodes) { mutableStateOf(false) }

    fun phraseColor(i: Int): Color = when ((i % 3 + 3) % 3) {
        0 -> palette.accent
        1 -> palette.accentAlt
        else -> palette.accentSoft
    }

    fun targetPoint(nowMs: Long): Triple<Int, Offset, Float> {
        val activeIdx = storyActiveRowIndex(rows, nowMs).coerceIn(0, nodes.lastIndex)
        val m = nodes[activeIdx]
        val wIdx = m.words.indexOfLast { it.word.startMs <= nowMs }.coerceAtLeast(0)
        val curSlot = m.words.getOrNull(wIdx)
        val nextSlot = m.words.getOrNull(wIdx + 1)
        val baseX = m.entryX
        val nodeX = when {
            curSlot == null -> m.entryX
            nowMs >= m.row.endMs -> m.exitX
            nextSlot != null && nowMs > curSlot.word.endMs -> {
                val t = ((nowMs - curSlot.word.endMs).toFloat() / (nextSlot.word.startMs - curSlot.word.endMs).coerceAtLeast(1L)).coerceIn(0f, 1f)
                baseX + curSlot.centerXPx + (nextSlot.centerXPx - curSlot.centerXPx) * StoryFluidEasing.transform(t)
            }
            nextSlot != null -> {
                val t = ((nowMs - curSlot.word.startMs).toFloat() / (curSlot.word.endMs - curSlot.word.startMs).coerceAtLeast(1L)).coerceIn(0f, 1f)
                baseX + curSlot.centerXPx + (nextSlot.centerXPx - curSlot.centerXPx) * (t * 0.25f)
            }
            else -> {
                val t = ((nowMs - curSlot.word.startMs).toFloat() / (m.row.endMs - curSlot.word.startMs).coerceAtLeast(1L)).coerceIn(0f, 1f)
                baseX + curSlot.centerXPx + (m.exitX - (baseX + curSlot.centerXPx)) * (t * 0.65f)
            }
        }
        val connFrac = if (activeIdx < nodes.lastIndex && nowMs > m.row.endMs) {
            val nextStart = nodes[activeIdx + 1].row.startMs
            // Enforce at least 260ms glide window so phrase transitions never whiplash.
            val span = (nextStart - m.row.endMs).coerceAtLeast(260L)
            ((nowMs - m.row.endMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
        } else 0f
        val pt = if (connFrac > 0.02f && activeIdx < nodes.lastIndex) {
            val n = nodes[activeIdx + 1]
            val t = StoryFluidEasing.transform(connFrac)
            val u = 1f - t
            val dx = n.entryX - m.exitX
            val c1x = m.exitX + dx * 0.5f
            val c2x = n.entryX - dx * 0.5f
            // Follow the exact cubic Bezier S-curve instead of cutting diagonally across space.
            val bx = u * u * u * m.exitX + 3f * u * u * t * c1x + 3f * u * t * t * c2x + t * t * t * n.entryX
            val by = u * u * u * m.worldY + 3f * u * u * t * m.worldY + 3f * u * t * t * n.worldY + t * t * t * n.worldY
            Offset(bx, by)
        } else Offset(nodeX, m.worldY)
        return Triple(activeIdx, pt, connFrac)
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .fadingEdge(StoryTimelineVerticalMask)
            .fadingEdge(StoryTimelineHorizontalMask),
    ) {
        val vpWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(240f)

        LaunchedEffect(nodes, isPlaying, vpWidthPx) {
            var lastNanos = 0L
            while (true) {
                withFrameNanos { now ->
                    val dt = if (lastNanos == 0L) 0.016f else ((now - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                    lastNanos = now
                    val nowMs = positionProvider()
                    val (activeIdxNow, pt, connF) = targetPoint(nowMs)
                    val curNode = nodes[activeIdxNow]
                    val nextNode = nodes.getOrNull(activeIdxNow + 1)
                    // Camera framing matching real TimelineLyricsView: gently frames prev/next tails on diagonal.
                    val curCenter = (curNode.entryX + curNode.exitX) * 0.5f
                    val anchorX = if (connF > 0f && nextNode != null) {
                        val nextCenter = (nextNode.entryX + nextNode.exitX) * 0.5f
                        curCenter + (nextCenter - curCenter) * StoryFluidEasing.transform(connF)
                    } else curCenter
                    val phraseW = (curNode.exitX - curNode.entryX)
                    val followW = (phraseW / (vpWidthPx * 0.65f)).coerceIn(0.45f, 0.88f)
                    val camTargetX = anchorX + ((pt.x + vpWidthPx * 0.04f) - anchorX) * followW
                    val camTargetY = pt.y

                    val bigJump = !camReady || abs(camTargetX - camX.floatValue) > 650f || abs(camTargetY - camY.floatValue) > 220f
                    if (bigJump) {
                        camX.floatValue = camTargetX
                        camY.floatValue = camTargetY
                        for (k in phraseReveal.indices) {
                            phraseReveal[k] = if (k <= activeIdxNow) 1f else 0f
                        }
                        camReady = true
                    } else {
                        val a = (1f - exp(-8.2f * dt)).coerceIn(0f, 1f)
                        camX.floatValue += (camTargetX - camX.floatValue) * a
                        camY.floatValue += (camTargetY - camY.floatValue) * a
                        for (k in phraseReveal.indices) {
                            val targetRev = if (k <= activeIdxNow + 1) 1f else 0f
                            val speed = if (k <= activeIdxNow) dt / 0.24f else if (targetRev > phraseReveal[k]) dt / 0.65f else dt / 0.34f
                            phraseReveal[k] = if (targetRev > phraseReveal[k]) {
                                (phraseReveal[k] + speed).coerceAtMost(1f)
                            } else {
                                (phraseReveal[k] - speed).coerceAtLeast(0f)
                            }
                        }
                    }

                    // Exponential attack/decay smoothing for dots and words (zero binary pops).
                    val attackA = (1f - exp(-18f * dt)).coerceIn(0f, 1f)
                    val decayA = (1f - exp(-5.0f * dt)).coerceIn(0f, 1f)
                    val wordAttackA = (1f - exp(-16f * dt)).coerceIn(0f, 1f)
                    val wordReleaseA = (1f - exp(-5.8f * dt)).coerceIn(0f, 1f)
                    val resetA = if (bigJump) 1f else (1f - exp(-22f * dt)).coerceIn(0f, 1f)
                    for (k in nodes.indices) {
                        val m = nodes[k]
                        val off = phraseWordOffsets[k]
                        val activeW = m.words.indexOfLast { it.word.startMs <= nowMs }.coerceAtLeast(0)
                        for (w in m.words.indices) {
                            val fi = off + w
                            val isLit = k == activeIdxNow && connF <= 0.12f && w == activeW && nowMs >= m.row.startMs - 50L
                            val reached = k < activeIdxNow || (k == activeIdxNow && nowMs >= m.words[w].word.startMs - 40L)
                            val tg = if (isLit) 1f else 0f
                            val tp = if (reached && !isLit) 1f else 0f
                            val tw = if (!m.row.isGap && isLit) 1f else 0f
                            dotGlow[fi] += (tg - dotGlow[fi]) * (if (isLit) attackA else if (!reached) resetA else decayA)
                            dotPast[fi] += (tp - dotPast[fi]) * (if (!reached) resetA else if (isLit) attackA else decayA)
                            wordGlow[fi] += (tw - wordGlow[fi]) * (if (tw > 0f) wordAttackA else if (!reached) resetA else wordReleaseA)
                        }
                    }
                    frameTick.longValue = now
                }
            }
        }

        Canvas(modifier = Modifier.fillMaxSize()) {
            @Suppress("UNUSED_VARIABLE")
            val tick = frameTick.longValue
            val nowMs = positionProvider()
            val (activeIdx, nodePt, connFrac) = targetPoint(nowMs)
            val cx = camX.floatValue
            val cy = camY.floatValue
            val midX = size.width * 0.50f
            val midY = size.height * 0.48f
            fun sx(wx: Float) = (wx - cx) + midX
            fun sy(wy: Float) = (wy - cy) + midY

            // Soft focal tint halo so bold stepped rail pops vividly over any album art (no opaque slab).
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(phraseColor(activeIdx).copy(alpha = 0.14f), Color.Transparent),
                    center = Offset(midX, midY),
                    radius = size.maxDimension * 0.62f,
                )
            )

            val strokeW = (if (fullPage) 4.6.dp else 3.8.dp).toPx()
            val dotR = (if (fullPage) 8.4.dp else 7.2.dp).toPx()
            val railStroke = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val outlineStroke = Stroke(width = (if (fullPage) 2.8.dp else 2.4.dp).toPx())
            val railOffsetPx = (if (fullPage) 25.dp else 20.dp).toPx()
            val pulseSec = ((frameTick.longValue / 1_000_000_000.0) % 10.0).toFloat()

            val firstVis = (activeIdx - 2).coerceAtLeast(0)
            val lastVis = (activeIdx + 2).coerceAtMost(nodes.lastIndex)

            // 1. Ahead stepped colored rails switching right at the bigger End Dot, with spark tip.
            for (k in firstVis..lastVis) {
                val reveal = StoryFluidEasing.transform(phraseReveal.getOrElse(k) { 1f }.coerceIn(0f, 1f))
                if (reveal <= 0.01f) continue
                val m = nodes[k]
                val segColor = phraseColor(k)
                val x0 = sx(m.entryX)
                val xEndDot = m.words.lastOrNull()?.let { sx(m.entryX + it.centerXPx) } ?: sx(m.exitX)
                val x1 = sx(m.exitX)
                val yk = sy(m.worldY)
                val path = Path()
                var tipX = xEndDot
                var tipY = yk
                if (k == firstVis) {
                    path.moveTo(x0, yk)
                } else {
                    val prev = nodes[k - 1]
                    val pxEnd = prev.words.lastOrNull()?.let { sx(prev.entryX + it.centerXPx) } ?: sx(prev.exitX)
                    val px1 = sx(prev.exitX)
                    val py1 = sy(prev.worldY)
                    val dx = x0 - px1
                    path.moveTo(pxEnd, py1)
                    path.lineTo(px1, py1)
                    if (reveal >= 0.99f) {
                        path.cubicTo(px1 + dx * 0.5f, py1, x0 - dx * 0.5f, yk, x0, yk)
                    } else {
                        val t = (reveal / 0.45f).coerceIn(0f, 1f)
                        val ex = px1 + (x0 - px1) * t
                        val ey = py1 + (yk - py1) * StoryFluidEasing.transform(t)
                        path.cubicTo(px1 + dx * 0.25f * t, py1, ex - dx * 0.15f * t, ey, ex, ey)
                        tipX = ex
                        tipY = ey
                    }
                }
                if (reveal >= 0.42f || k == firstVis) {
                    val railFrac = if (k == firstVis || reveal >= 0.99f) 1f else ((reveal - 0.42f) / 0.58f).coerceIn(0f, 1f)
                    val tx = x0 + (xEndDot - x0) * railFrac
                    path.lineTo(tx, yk)
                    tipX = tx
                    tipY = yk
                }
                val segAlpha = (if (k <= activeIdx + 1) 0.90f else 0.40f) * (reveal / 0.28f).coerceIn(0f, 1f)
                drawPath(path, color = segColor.copy(alpha = segAlpha), style = railStroke)
                if (reveal in 0.04f..0.95f) {
                    val sparkFade = sin(reveal * PI.toFloat()).coerceIn(0f, 1f)
                    val sparkR = dotR * 2.2f
                    drawCircle(
                        brush = Brush.radialGradient(
                            0.0f to Color.White.copy(alpha = 0.88f * sparkFade),
                            0.42f to segColor.copy(alpha = 0.44f * sparkFade),
                            1.0f to Color.Transparent,
                            center = Offset(tipX, tipY),
                            radius = sparkR,
                        ),
                        radius = sparkR,
                        center = Offset(tipX, tipY),
                        blendMode = BlendMode.Plus,
                    )
                }
                if (k == nodes.lastIndex && reveal >= 0.95f) {
                    drawLine(
                        color = segColor.copy(alpha = segAlpha),
                        start = Offset(xEndDot, yk),
                        end = Offset(xEndDot + (x1 - xEndDot) * reveal, yk),
                        strokeWidth = strokeW,
                        cap = StrokeCap.Round,
                    )
                }
            }

            // 2. Passed pastel-tinted rail up to active node
            val pastPath = Path()
            val nodeSx = sx(nodePt.x)
            val activeTheme = phraseColor(activeIdx)
            val pastColor = lerpColor(Color.White, activeTheme, 0.54f)
            for (k in firstVis..activeIdx.coerceAtMost(lastVis)) {
                val m = nodes[k]
                val x0 = sx(m.entryX)
                val x1 = sx(m.exitX)
                val yk = sy(m.worldY)
                if (k == firstVis) {
                    pastPath.moveTo(x0, yk)
                } else {
                    val prev = nodes[k - 1]
                    val px1 = sx(prev.exitX)
                    val py1 = sy(prev.worldY)
                    val dx = x0 - px1
                    pastPath.cubicTo(px1 + dx * 0.5f, py1, x0 - dx * 0.5f, yk, x0, yk)
                }
                if (k < activeIdx) {
                    pastPath.lineTo(x1, yk)
                } else if (connFrac > 0.02f && k < nodes.lastIndex) {
                    pastPath.lineTo(x1, yk)
                    val n = nodes[k + 1]
                    val nx0 = sx(n.entryX)
                    val ny = sy(n.worldY)
                    val dx = nx0 - x1
                    pastPath.cubicTo(x1 + dx * 0.5f, yk, nx0 - dx * 0.5f, ny, nodeSx, sy(nodePt.y))
                } else {
                    pastPath.lineTo(nodeSx, yk)
                }
            }
            drawPath(pastPath, color = pastColor, style = railStroke)

            // 3. Large dark-core outlined dots, blazing 4-stop active orb, pastel passed dots & crisp words
            val darkCore = Color(0xFF06070A)
            for (k in firstVis..lastVis) {
                val m = nodes[k]
                val reveal = StoryDecelEasing.transform(phraseReveal.getOrElse(k) { 1f }.coerceIn(0f, 1f))
                if (reveal <= 0.01f) continue
                val segColor = phraseColor(k)
                val nextTheme = if (k < nodes.lastIndex) phraseColor(k + 1) else segColor
                val pastDotFill = lerpColor(Color(0xFFC8CCD6), segColor, 0.26f)
                val by = sy(m.worldY)
                val dist = k - activeIdx
                val phraseAlpha = when {
                    k == activeIdx -> 1f
                    abs(dist) == 1 -> if (dist < 0) 0.44f else 0.56f
                    else -> 0.24f
                }
                val baseOff = phraseWordOffsets[k]

                m.words.forEachIndexed { wIdx, slot ->
                    val bx = sx(m.entryX + slot.centerXPx)
                    if (bx < -140f || bx > size.width + 140f) return@forEachIndexed
                    val wGateStart = 0.30f + (wIdx.toFloat() / (m.words.size + 1).coerceAtLeast(1)) * 0.40f
                    val wRev = if (reveal >= 0.99f) 1f else StoryDecelEasing.transform(((reveal - wGateStart) / (1f - wGateStart).coerceAtLeast(0.18f)).coerceIn(0f, 1f))
                    if (wRev <= 0.01f) return@forEachIndexed
                    val fi = baseOff + wIdx
                    val g = dotGlow.getOrElse(fi) { 0f }.coerceIn(0f, 1f)
                    val past = dotPast.getOrElse(fi) { 0f }.coerceIn(0f, 1f)
                    val wg = wordGlow.getOrElse(fi) { 0f }.coerceIn(0f, 1f)
                    val isEnd = !m.row.isGap && wIdx == m.words.lastIndex
                    val breathe = if (m.row.isGap && isPlaying) 0.5f + 0.5f * sin(pulseSec * 4.5f - wIdx * 0.95f) else 0.3f
                    val baseR = when {
                        m.row.isGap -> dotR * wRev * (0.94f + 0.12f * breathe)
                        isEnd -> dotR * 1.28f * wRev
                        else -> dotR * wRev
                    }
                    val r = baseR * (1f + 0.28f * g)
                    val effGlow = maxOf(g, if (m.row.isGap && k == activeIdx && isPlaying) 0.22f * breathe * (1f - past) else 0f)

                    if (effGlow > 0.01f) {
                        val haloR = r * 4.3f
                        drawCircle(
                            brush = Brush.radialGradient(
                                0.00f to Color.White.copy(alpha = 0.98f * effGlow),
                                0.22f to Color.White.copy(alpha = 0.72f * effGlow),
                                0.45f to lerpColor(Color.White, segColor, 0.55f).copy(alpha = 0.42f * effGlow),
                                0.70f to segColor.copy(alpha = 0.14f * effGlow),
                                1.00f to Color.Transparent,
                                center = Offset(bx, by),
                                radius = haloR,
                            ),
                            radius = haloR,
                            center = Offset(bx, by),
                            blendMode = BlendMode.Plus,
                        )
                    }
                    val restFill = lerpColor(darkCore, pastDotFill, past)
                    val fill = lerpColor(restFill, Color.White, g)
                    drawCircle(color = fill.copy(alpha = wRev), radius = r, center = Offset(bx, by))
                    val outAlpha = (maxOf(1f - past, g) * wRev).coerceIn(0f, 1f)
                    if (outAlpha > 0.01f) {
                        val outBase = if (isEnd) lerpColor(Color.White, nextTheme, 0.35f) else segColor
                        drawCircle(
                            color = lerpColor(outBase, Color.White, 0.85f * g).copy(alpha = outAlpha),
                            radius = r,
                            center = Offset(bx, by),
                            style = outlineStroke,
                        )
                    }

                    if (!m.row.isGap) {
                        val isActiveWord = wg > 0.35f
                        val wordScale = (1f + 0.13f * wg) * (if (k == activeIdx) 1f else 0.88f) * (0.92f + 0.08f * wRev)
                        val liftY = -2.dp.toPx() * wg + (1f - wRev) * 11.dp.toPx()
                        val wordAlpha = (when {
                            isActiveWord -> 1f
                            k == activeIdx && past > 0.5f -> 0.82f
                            k == activeIdx -> 0.88f
                            else -> phraseAlpha
                        }) * wRev
                        val wx = sx(m.entryX + slot.localLeftPx)
                        val wy = by + railOffsetPx + liftY
                        val color = if (wg > 0.08f) lerpColor(Color.White.copy(alpha = wordAlpha), lerpColor(Color.White, segColor, 0.34f), wg) else Color.White.copy(alpha = wordAlpha)
                        // Render inactive/past words with crisp regular weight, active word with bold glowing weight.
                        val textLayout = if (isActiveWord) slot.activeLayout else slot.normalLayout
                        val activeW = textLayout.size.width.toFloat()
                        val centeredX = wx + (slot.widthPx - activeW) * 0.5f
                        withTransform({
                            translate(left = centeredX, top = wy)
                            scale(wordScale, wordScale, pivot = Offset(activeW * 0.5f, 0f))
                        }) {
                            drawText(
                                textLayoutResult = textLayout,
                                color = color,
                                shadow = if (wg > 0.05f) Shadow(lerpColor(Color.White, segColor, 0.45f).copy(alpha = 0.88f * wg), Offset.Zero, 12f) else null,
                            )
                        }
                    }
                }
            }
        }
    }
}

// ── 5. Obsidian Style — Rounded font + spring window + per-char wave bloom + glass rain ───────────

@Composable
internal fun StoryObsidianLyrics(
    rawLines: List<LyricLine>,
    rows: List<StoryLyricRow>,
    positionProvider: () -> Long,
    isPlaying: Boolean,
    fullPage: Boolean,
    reducedEffects: Boolean,
    modifier: Modifier = Modifier,
) {
    val activeIdx by remember(rows) {
        derivedStateOf(structuralEqualityPolicy()) {
            storyActiveRowIndex(rows, positionProvider()).coerceAtLeast(0)
        }
    }
    val activeBg by remember(rawLines) {
        derivedStateOf {
            val pos = positionProvider()
            rawLines.firstOrNull { it.isBackground && pos in it.startTimeMs..it.endTimeMs }
        }
    }

    // Real multi-depth winter snowfall phase (zero ExoPlayer contention, buttery in PixelCopy!).
    var snowTimeSec by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isPlaying, reducedEffects) {
        if (!isPlaying || reducedEffects) return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (last != 0L) {
                    val dt = ((now - last) / 1_000_000_000f).coerceIn(0f, 0.08f)
                    snowTimeSec = (snowTimeSec + dt) % 600f
                }
                last = now
            }
        }
    }

    val radius = if (fullPage) 1 else 1
    val fontSizeSp = if (fullPage) 25.sp else 20.5.sp
    val lineHeightSp = fontSizeSp * 1.28f
    val rowSpring = remember { spring<Float>(dampingRatio = 0.72f, stiffness = 92f) }
    val sizeSpring = remember { spring<IntSize>(dampingRatio = 0.72f, stiffness = 92f) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .fadingEdge(StoryObsidianFadeMask),
        contentAlignment = Alignment.Center,
    ) {
        // Multi-layer soft winter snowfall drifting gently behind Obsidian rounded lyrics.
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawStorySnowflakes(count = 46, timeSec = snowTimeSec, maxAlpha = 0.52f)
        }

        Column(
            horizontalAlignment = Alignment.Start,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (fullPage) 22.dp else 18.dp, vertical = 14.dp),
        ) {
            AnimatedContent(
                targetState = activeBg,
                transitionSpec = {
                    (fadeIn(tween(450)) + slideInVertically(spring(0.7f, 100f)) { -22 }) togetherWith
                        (fadeOut(tween(320)) + slideOutVertically(spring(0.7f, 100f)) { -22 }) using SizeTransform(clip = false)
                },
                label = "story_obs_bg",
            ) { bg ->
                if (bg != null) {
                    Text(
                        text = bg.text,
                        style = TextStyle(
                            fontFamily = StoryRoundedBoldFont,
                            fontSize = 13.sp,
                            color = Color.White.copy(alpha = 0.65f),
                        ),
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
            }

            rows.forEachIndexed { idx, row ->
                if (idx !in (activeIdx - 3)..(activeIdx + 4)) return@forEachIndexed
                androidx.compose.runtime.key("${idx}_${row.startMs}_${row.isGap}") {
                val visible = idx in (activeIdx - radius)..(activeIdx + if (fullPage) 2 else radius)
                AnimatedVisibility(
                    visible = visible,
                    enter = fadeIn(tween(460, easing = LinearOutSlowInEasing)) + expandVertically(sizeSpring, expandFrom = Alignment.Top),
                    exit = fadeOut(tween(380, easing = FastOutSlowInEasing)) + shrinkVertically(sizeSpring, shrinkTowards = Alignment.Top),
                ) {
                    val isActive = idx == activeIdx
                    val targetAlpha = if (isActive) 1f else 0.42f
                    val targetScale = if (isActive) 1f else 0.86f
                    val animAlpha by animateFloatAsState(targetAlpha, tween(420), label = "obs_a")
                    val animScale by animateFloatAsState(targetScale, rowSpring, label = "obs_s")
                    val activeMult = ((animAlpha - 0.42f) / 0.58f).coerceIn(0f, 1f)

                    if (row.isGap) {
                        StoryObsidianBouncingDots(
                            isActive = isActive,
                            alpha = animAlpha,
                            scale = animScale,
                            row = row,
                            positionProvider = positionProvider,
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = if (fullPage) 9.dp else 6.dp)
                                .then(
                                    if (!isActive && !reducedEffects && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                        Modifier.blur(2.0.dp)
                                    } else Modifier
                                )
                                .graphicsLayer {
                                    alpha = animAlpha
                                    scaleX = animScale
                                    scaleY = animScale
                                    transformOrigin = TransformOrigin(0f, 0.5f)
                                },
                        ) {
                            val now = positionProvider()
                            val hasGenuine = !row.sourceLine.wordsAreSynthetic && row.words.isNotEmpty()
                            if (!hasGenuine) {
                                val span = (row.endMs - row.startMs).coerceAtLeast(1L)
                                val prog = ((now - row.startMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
                                val sweepA = 1f - 0.62f * activeMult + 0.62f * activeMult * prog
                                val glowA = (0.36f * prog * activeMult).coerceIn(0f, 0.36f)
                                Text(
                                    text = row.text,
                                    style = TextStyle(
                                        fontFamily = StoryRoundedBoldFont,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = fontSizeSp,
                                        lineHeight = lineHeightSp,
                                        color = Color.White.copy(alpha = sweepA),
                                        shadow = if (glowA > 0.02f) Shadow(
                                            color = Color.White.copy(alpha = glowA),
                                            offset = Offset.Zero,
                                            blurRadius = 9f * prog * activeMult,
                                        ) else null,
                                    ),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            } else {
                                Text(
                                    text = buildAnnotatedString {
                                        row.words.forEachIndexed { wIdx, w ->
                                            val dur = (w.endMs - w.startMs).coerceAtLeast(1L)
                                            if (w.text.hasComplexScript()) {
                                                val wp = ((now - w.startMs).toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                                                val wave = sin(wp * PI).toFloat() * activeMult
                                                withStyle(
                                                    SpanStyle(
                                                        color = Color.White.copy(alpha = 1f - 0.62f * activeMult + 0.62f * activeMult * wp),
                                                        baselineShift = BaselineShift(0.08f * wave),
                                                        shadow = if (wp * activeMult > 0.02f) Shadow(
                                                            Color.White.copy(alpha = 0.36f * wp * activeMult),
                                                            Offset.Zero,
                                                            9f * wp * activeMult,
                                                        ) else null,
                                                    )
                                                ) { append(w.text) }
                                            } else {
                                                val charCount = w.text.length.coerceAtLeast(1)
                                                val charDur = dur.toFloat() / charCount
                                                val fadeWin = (charDur * 3f).coerceIn(140f, 360f)
                                                w.text.forEachIndexed { cIdx, ch ->
                                                    val cStart = w.startMs + (cIdx * charDur).toLong()
                                                    val cp = ((now - cStart).toFloat() / fadeWin).coerceIn(0f, 1f)
                                                    val wave = sin(cp * PI).toFloat() * activeMult
                                                    withStyle(
                                                        SpanStyle(
                                                            color = Color.White.copy(alpha = 1f - 0.62f * activeMult + 0.62f * activeMult * cp),
                                                            baselineShift = BaselineShift(0.08f * wave),
                                                            shadow = if (cp * activeMult > 0.02f) Shadow(
                                                                Color.White.copy(alpha = 0.36f * cp * activeMult),
                                                                Offset.Zero,
                                                                9f * cp * activeMult,
                                                            ) else null,
                                                        )
                                                    ) { append(ch) }
                                                }
                                            }
                                            if (wIdx < row.words.lastIndex) {
                                                val sp = ((now - w.endMs).toFloat() / 180f).coerceIn(0f, 1f)
                                                withStyle(SpanStyle(color = Color.White.copy(alpha = 1f - 0.62f * activeMult + 0.62f * activeMult * sp))) {
                                                    append(' ')
                                                }
                                            }
                                        }
                                    },
                                    style = TextStyle(
                                        fontFamily = StoryRoundedBoldFont,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = fontSizeSp,
                                        lineHeight = lineHeightSp,
                                    ),
                                    modifier = Modifier.fillMaxWidth(),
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

@Composable
private fun StoryObsidianBouncingDots(
    isActive: Boolean,
    alpha: Float,
    scale: Float,
    row: StoryLyricRow,
    positionProvider: () -> Long,
) {
    val span = ((row.endMs - row.startMs - 250L).coerceAtLeast(150L)) / 3f
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .graphicsLayer {
                this.alpha = alpha
                scaleX = scale
                scaleY = scale
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            repeat(3) { i ->
                var entered by remember { mutableStateOf(false) }
                LaunchedEffect(isActive) {
                    if (isActive) {
                        delay(i * 85L)
                        entered = true
                    } else entered = false
                }
                val enter by animateFloatAsState(
                    targetValue = if (entered) 1f else 0f,
                    animationSpec = spring(dampingRatio = 0.56f, stiffness = 260f),
                    label = "obs_dot_enter",
                )
                val now = positionProvider()
                val dStart = row.startMs + (i * span).toLong()
                val dEnd = row.startMs + ((i + 1) * span).toLong()
                val dProg = if (!isActive) 0f else ((now - dStart).toFloat() / span.coerceAtLeast(1f)).coerceIn(0f, 1f)
                val settle = if (now > dEnd) (1f - (now - dEnd) / span.coerceAtLeast(1f)).coerceIn(0f, 1f) else 1f
                val rise = sin(dProg * 0.5f * PI).toFloat().let { it * it }
                val peak = if (!isActive) 0f else if (dProg >= 1f) settle else rise
                val breathe = rememberInfiniteTransition(label = "obs_dot_b").animateFloat(
                    initialValue = 0.86f,
                    targetValue = 1f,
                    animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
                    label = "obs_dot_b_s",
                ).value

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(28.dp)
                        .graphicsLayer {
                            translationY = -12f * peak
                            val s = (if (isActive) 1f + 0.28f * peak else 0.9f) * enter.coerceAtLeast(0.01f)
                            scaleX = s
                            scaleY = s
                        },
                ) {
                    if (isActive && peak > 0.05f) {
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .graphicsLayer { scaleX = breathe; scaleY = breathe }
                                .background(
                                    Brush.radialGradient(
                                        listOf(
                                            Color.White.copy(alpha = 0.24f * peak),
                                            Color.White.copy(alpha = 0.06f * peak),
                                            Color.Transparent,
                                        )
                                    )
                                )
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = (if (isActive) 0.30f + 0.70f * peak else 0.22f) * enter))
                    )
                }
            }
        }
    }
}

// ── Winter snow visual helpers matching clean matte seasonal snow & window frost ────────────────

private fun snowHash(i: Int, seed: Int): Float {
    var x = (i * 374761393 + seed * 668265263) xor (i shl 13)
    x = (x xor (x ushr 13)) * 1274126177
    x = x xor (x ushr 16)
    return (x and 0x7FFFFFFF) / 2147483647f
}

/**
 * Generates an organic, finely bumpy matte snowbank silhouette matching crisp seasonal UI snow
 * (many small irregular ripples, never cartoon hills or glowing blobs).
 */
private fun buildNaturalSnowPath(
    width: Float,
    height: Float,
    samples: Int,
    baseTopFraction: Float,
    bumpAmplitudeFraction: Float,
    seed: Int,
    shoulderTaper: Boolean,
): Path {
    val path = Path()
    val startY = if (shoulderTaper) height * 0.96f else height * baseTopFraction
    path.moveTo(0f, startY)
    val count = samples.coerceAtLeast(16)
    val heights = FloatArray(count + 1)
    for (i in 0..count) {
        val u = i.toFloat() / count.toFloat()
        val wave = sin(u * 2f * PI.toFloat() * 1.8f + seed * 0.9f) * 0.24f +
            sin(u * 2f * PI.toFloat() * 4.7f + seed * 1.7f) * 0.22f +
            sin(u * 2f * PI.toFloat() * 9.3f + seed * 2.3f) * 0.16f +
            (snowHash(i, seed) - 0.5f) * 0.58f
        val shoulder = if (shoulderTaper) {
            val edge = minOf(u, 1f - u)
            // Softly curves down over the rounded top shoulders of the music artwork tile.
            (edge / 0.10f).coerceIn(0f, 1f).let { t -> t * t * (3f - 2f * t) }
        } else 1f
        val rawTop = height * (baseTopFraction - wave * bumpAmplitudeFraction)
        heights[i] = if (shoulderTaper) {
            height * 0.98f + (rawTop - height * 0.98f) * shoulder
        } else {
            rawTop
        }.coerceIn(0f, height * 0.98f)
    }
    for (i in 1..count) {
        val xPrev = (i - 1).toFloat() / count * width
        val xCur = i.toFloat() / count * width
        val midX = (xPrev + xCur) * 0.5f
        val midY = (heights[i - 1] + heights[i]) * 0.5f
        path.quadraticTo(xPrev, heights[i - 1], midX, midY)
    }
    path.lineTo(width, heights[count])
    path.lineTo(width, height)
    path.lineTo(0f, height)
    path.close()
    return path
}

/**
 * Clean, crisp falling snowflakes (tiny solid dots at varying depths & opacity — zero radial glow halos).
 */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawStorySnowflakes(
    count: Int,
    timeSec: Float,
    maxAlpha: Float,
) {
    val flakeColor = Color(0xFFF0F5FC)
    for (i in 0 until count) {
        val depth = i % 3 // 0 = distant speck, 1 = mid flake, 2 = foreground crisp flake
        val seedX = snowHash(i, 11)
        val seedY = snowHash(i, 29)
        val speedY = when (depth) {
            0 -> 0.028f + snowHash(i, 41) * 0.016f
            1 -> 0.048f + snowHash(i, 53) * 0.024f
            else -> 0.072f + snowHash(i, 67) * 0.032f
        }
        val swayAmp = when (depth) {
            0 -> 4.dp.toPx()
            1 -> 8.dp.toPx()
            else -> 13.dp.toPx()
        }
        val swayFreq = 0.50f + snowHash(i, 79) * 0.70f
        val yNorm = (seedY + timeSec * speedY) % 1.06f - 0.03f
        val x = (size.width * seedX + sin(timeSec * swayFreq + i * 1.9f) * swayAmp + size.width) % size.width
        val y = yNorm * size.height
        val radius = when (depth) {
            0 -> (0.75f + snowHash(i, 83) * 0.35f).dp.toPx()
            1 -> (1.15f + snowHash(i, 89) * 0.45f).dp.toPx()
            else -> (1.65f + snowHash(i, 97) * 0.55f).dp.toPx()
        }
        val alpha = maxAlpha * when (depth) {
            0 -> 0.30f + snowHash(i, 101) * 0.20f
            1 -> 0.52f + snowHash(i, 103) * 0.24f
            else -> 0.74f + snowHash(i, 107) * 0.24f
        }
        drawCircle(
            color = flakeColor.copy(alpha = alpha.coerceIn(0f, 0.94f)),
            radius = radius,
            center = Offset(x, y),
        )
    }
}

/**
 * Natural bumpy matte snow ridge sitting flush above the music artwork's top border —
 * exact match to crisp seasonal UI snow (zero glowing blobs, zero cartoon outlines).
 */
@Composable
internal fun StoryArtworkSnowCap(
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val capH = if (compact) 10.dp else 18.dp
    Canvas(modifier = modifier.fillMaxWidth().height(capH)) {
        val path = buildNaturalSnowPath(
            width = size.width,
            height = size.height,
            samples = if (compact) 28 else 52,
            baseTopFraction = 0.20f,
            bumpAmplitudeFraction = 0.16f,
            seed = if (compact) 17 else 7,
            shoulderTaper = true,
        )
        drawPath(
            path = path,
            brush = Brush.verticalGradient(
                0.00f to Color(0xFFF6FAFE),
                0.52f to Color(0xFFEBF2FA),
                1.00f to Color(0xFFD5E1EF),
            ),
        )
    }
}

/**
 * Delicate frozen window-frost crystal overlay clipped strictly to the TOP edge and upper corners
 * of the music artwork card right beneath the snow cap, leaving the center cover clear.
 */
@Composable
internal fun StoryArtworkFrostOverlay(
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val frostTint = Color(0xFFEBF4FD)

        // Subtle icy mist strictly along the top border right beneath the snow.
        drawRect(
            brush = Brush.verticalGradient(
                0.00f to frostTint.copy(alpha = 0.28f),
                0.10f to frostTint.copy(alpha = 0.14f),
                0.24f to Color.Transparent,
            ),
        )
        // Soft corner frost washes on upper-left and upper-right edges only.
        val cornerR = w * 0.42f
        drawCircle(
            brush = Brush.radialGradient(
                0.00f to frostTint.copy(alpha = 0.30f),
                0.55f to frostTint.copy(alpha = 0.08f),
                1.00f to Color.Transparent,
                center = Offset(0f, 0f),
                radius = cornerR,
            ),
            radius = cornerR,
            center = Offset(0f, 0f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                0.00f to frostTint.copy(alpha = 0.30f),
                0.55f to frostTint.copy(alpha = 0.08f),
                1.00f to Color.Transparent,
                center = Offset(w, 0f),
                radius = cornerR,
            ),
            radius = cornerR,
            center = Offset(w, 0f),
        )

        // Fine hairline crystalline ice needles radiating subtly from the top rim & upper corners.
        val needleCount = if (compact) 12 else 28
        val strokeBase = (if (compact) 0.55f else 0.75f).dp.toPx()
        for (i in 0 until needleCount) {
            val u = (i + 0.5f) / needleCount
            val nearCorner = (u < 0.24f || u > 0.76f)
            val startX = u * w
            val startY = if (nearCorner) snowHash(i, 211) * h * 0.10f else 0f
            val lenFrac = (if (nearCorner) 0.13f else 0.06f) + snowHash(i, 223) * (if (nearCorner) 0.16f else 0.08f)
            val len = h * lenFrac
            val tilt = when {
                u < 0.24f -> 0.35f + snowHash(i, 227) * 0.65f
                u > 0.76f -> -0.35f - snowHash(i, 229) * 0.65f
                else -> (snowHash(i, 233) - 0.5f) * 1.1f
            }
            val endX = (startX + len * tilt).coerceIn(0f, w)
            val endY = (startY + len).coerceIn(0f, h * 0.36f)
            val alpha = (if (nearCorner) 0.34f else 0.20f) * (0.65f + snowHash(i, 239) * 0.35f)

            drawLine(
                color = frostTint.copy(alpha = alpha),
                start = Offset(startX, startY),
                end = Offset(endX, endY),
                strokeWidth = strokeBase,
                cap = StrokeCap.Round,
            )
            // Tiny secondary crystal barb on longer corner needles.
            if (!compact && nearCorner && i % 2 == 0) {
                val midX = startX + (endX - startX) * 0.52f
                val midY = startY + (endY - startY) * 0.52f
                val barbLen = len * 0.34f
                val side = if (u < 0.5f) 1f else -1f
                drawLine(
                    color = frostTint.copy(alpha = alpha * 0.75f),
                    start = Offset(midX, midY),
                    end = Offset((midX + side * barbLen * 0.65f).coerceIn(0f, w), (midY + barbLen * 0.45f).coerceIn(0f, h * 0.36f)),
                    strokeWidth = strokeBase * 0.8f,
                    cap = StrokeCap.Round,
                )
            }
        }

        // Fine rime frost speckles dense along the top edge & upper corners, fading swiftly downward.
        val speckCount = if (compact) 40 else 150
        for (i in 0 until speckCount) {
            val sx = snowHash(i, 307) * w
            val edgeBias = abs((sx / w.coerceAtLeast(1f)) - 0.5f) * 2f // 0 center, 1 corners
            val maxY = h * (0.13f + edgeBias * edgeBias * 0.21f)
            val dyNorm = snowHash(i, 311).let { it * it } // cluster tightly against the top edge
            val sy = dyNorm * maxY
            val rad = (0.45f + snowHash(i, 313) * 0.65f).dp.toPx()
            val alpha = (1f - dyNorm) * (0.28f + edgeBias * 0.26f) * (0.55f + snowHash(i, 317) * 0.45f)
            drawCircle(
                color = Color.White.copy(alpha = alpha.coerceIn(0f, 0.58f)),
                radius = rad,
                center = Offset(sx, sy),
            )
        }
    }
}

/**
 * Edge-to-edge natural bumpy matte snowbank along the bottom of the 9:16 Story card,
 * using the EXACT same organic silhouette & flat winter shading as [StoryArtworkSnowCap].
 */
@Composable
internal fun StoryBottomSnowDrift(
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.fillMaxWidth().height(48.dp)) {
        val bank = buildNaturalSnowPath(
            width = size.width,
            height = size.height,
            samples = 72,
            baseTopFraction = 0.16f,
            bumpAmplitudeFraction = 0.10f,
            seed = 31,
            shoulderTaper = false,
        )
        drawPath(
            path = bank,
            brush = Brush.verticalGradient(
                0.00f to Color(0xFFF6FAFE),
                0.45f to Color(0xFFEBF2FA),
                1.00f to Color(0xFFD5E1EF),
            ),
        )
    }
}

/** Crisp falling foreground snow drifting across the full 9:16 card (matches reference style). */
@Composable
internal fun StoryFullCardSnowOverlay(
    isPlaying: Boolean,
    reducedEffects: Boolean,
    modifier: Modifier = Modifier,
) {
    if (reducedEffects) return
    var tSec by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (last != 0L) {
                    val dt = ((now - last) / 1_000_000_000f).coerceIn(0f, 0.08f)
                    tSec = (tSec + dt) % 600f
                }
                last = now
            }
        }
    }
    Canvas(modifier = modifier.fillMaxSize()) {
        drawStorySnowflakes(count = 32, timeSec = tSec + 17f, maxAlpha = 0.72f)
    }
}
