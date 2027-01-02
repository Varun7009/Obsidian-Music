package com.varun.obsidian.features.discovery

import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.palette.graphics.Palette
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.varun.obsidian.R
import com.varun.obsidian.core.components.fadingEdge
import com.varun.obsidian.core.data.local.LyricsStyleNormalizer
import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.theme.ObsidianDisplayFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

// ── Shared Story typography, curves, and edge fade masks ──────────────────────────────────────────

internal val StoryDynamicEasing = CubicBezierEasing(0.41f, 0f, 0.12f, 1f)
internal val StoryKineticEasing = CubicBezierEasing(0.28f, 0f, 0.14f, 1f)
internal val StoryFluidEasing = CubicBezierEasing(0.32f, 0f, 0.16f, 1f)
internal val StoryDecelEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

internal val StoryRoundedBoldFont: FontFamily = FontFamily(Font(R.font.obsidian_rounded_bold))
internal val StoryDisplayFont: FontFamily = ObsidianDisplayFontFamily

private val StoryDynamicFadeMask = Brush.verticalGradient(
    0.00f to Color.Transparent,
    0.16f to Color.Black,
    0.78f to Color.Black,
    1.00f to Color.Transparent,
)

internal val StoryKineticFadeMask = Brush.verticalGradient(
    0.00f to Color.Transparent,
    0.18f to Color.Black,
    0.78f to Color.Black,
    1.00f to Color.Transparent,
)

internal val StoryObsidianFadeMask = Brush.verticalGradient(
    0.00f to Color.Transparent,
    0.20f to Color.Black,
    0.70f to Color.Black,
    1.00f to Color.Transparent,
)

internal val StoryTimelineVerticalMask = Brush.verticalGradient(
    0.00f to Color.Transparent,
    0.12f to Color.Black,
    0.86f to Color.Black,
    1.00f to Color.Transparent,
)

internal val StoryTimelineHorizontalMask = Brush.horizontalGradient(
    0.00f to Color.Transparent,
    0.07f to Color.Black,
    0.93f to Color.Black,
    1.00f to Color.Transparent,
)

private val STORY_DYNAMIC_ALPHA = floatArrayOf(1f, 0.78f, 0.60f, 0.44f, 0.28f)
private val STORY_DYNAMIC_BLUR = arrayOf(0.dp, 0.7.dp, 1.1.dp, 1.5.dp, 1.9.dp)
private val STORY_CLASSIC_ALPHA = floatArrayOf(1f, 0.68f, 0.48f, 0.32f, 0.20f)
private val STORY_CLASSIC_BLUR = arrayOf(0.dp, 0.5.dp, 0.9.dp, 1.3.dp, 1.7.dp)

private const val STORY_DYNAMIC_STAGGER_STEPS = 3
private const val STORY_DYNAMIC_STAGGER_FRAC = 0.065f
private const val STORY_SCROLL_LEAD_MIN_MS = 300L
private const val STORY_SCROLL_LEAD_MAX_MS = 480L
private val STORY_GLOW_ROOM = 12.dp
private val STORY_GLOW_RADIUS = 7.dp
private val STORY_WIPE_FEATHER = 28.dp

internal class StoryScrollRun(val id: Int, val deltaPx: Float, val durationMs: Int, val steps: Int, val staggerFrac: Float) {
    val spanMs: Float get() = durationMs * (1f + staggerFrac * steps)
}

@Immutable
internal data class StoryLyricsPalette(
    val accent: Color = Color(0xFFF2F2F5),
    val accentAlt: Color = Color(0xFFD0D4DE),
    val accentSoft: Color = Color(0xFFB4BAC8),
    val backdropTint: Color = Color(0xFF141418),
    val onAccent: Color = Color(0xFF0A0A0D),
)

@Composable
internal fun rememberStoryLyricsPalette(artworkUri: String?): StoryLyricsPalette {
    val context = LocalContext.current
    var target by remember(artworkUri) { mutableStateOf(StoryLyricsPalette()) }
    LaunchedEffect(artworkUri) {
        if (artworkUri.isNullOrBlank()) {
            target = StoryLyricsPalette()
            return@LaunchedEffect
        }
        val extracted = withContext(Dispatchers.IO) {
            runCatching {
                val req = ImageRequest.Builder(context)
                    .data(artworkUri)
                    .allowHardware(false)
                    .size(160)
                    .build()
                val res = context.imageLoader.execute(req) as? SuccessResult ?: return@runCatching null
                val pal = Palette.from(res.drawable.toBitmap()).generate()
                val fallback = 0xFFEAECEF.toInt()
                val primaryRaw = Color(pal.getLightVibrantColor(pal.getVibrantColor(pal.getDominantColor(fallback))))
                val altRaw = Color(pal.getVibrantColor(pal.getLightMutedColor(pal.getMutedColor(0xFFC8CDD8.toInt()))))
                val softRaw = Color(pal.getLightMutedColor(pal.getMutedColor(0xFFAEB5C4.toInt())))
                val darkRaw = Color(pal.getDarkMutedColor(pal.getDarkVibrantColor(0xFF141418.toInt())))
                // Lift accents gently so text/rails stay vivid and luminous over dark blurred covers.
                val accent = liftStoryColor(primaryRaw, 0.56f)
                val accentAlt = liftStoryColor(altRaw, 0.50f)
                val accentSoft = liftStoryColor(softRaw, 0.48f)
                val onAccent = if (accent.luminance() > 0.44f) Color(0xFF09090C) else Color.White
                StoryLyricsPalette(
                    accent = accent,
                    accentAlt = accentAlt,
                    accentSoft = accentSoft,
                    backdropTint = darkRaw,
                    onAccent = onAccent,
                )
            }.getOrNull()
        }
        if (extracted != null) target = extracted
    }
    val accent by animateColorAsState(target.accent, tween(550), label = "story_pal_a")
    val accentAlt by animateColorAsState(target.accentAlt, tween(550), label = "story_pal_b")
    val accentSoft by animateColorAsState(target.accentSoft, tween(550), label = "story_pal_c")
    val tint by animateColorAsState(target.backdropTint, tween(550), label = "story_pal_t")
    val onAccent = if (accent.luminance() > 0.44f) Color(0xFF09090C) else Color.White
    return StoryLyricsPalette(accent = accent, accentAlt = accentAlt, accentSoft = accentSoft, backdropTint = tint, onAccent = onAccent)
}

private fun liftStoryColor(c: Color, minLuma: Float): Color {
    val l = c.luminance()
    if (l >= minLuma) return c
    val t = ((minLuma - l) / (1f - l).coerceAtLeast(0.01f)).coerceIn(0f, 0.72f)
    return Color(
        red = c.red + (1f - c.red) * t,
        green = c.green + (1f - c.green) * t,
        blue = c.blue + (1f - c.blue) * t,
        alpha = 1f,
    )
}

// ── Pure timing, enrichment, cascade & sweep helpers (tested in DiscoveryStoryTest) ───────────────

internal fun storyActiveLineIndex(lines: List<LyricLine>, absoluteMs: Long): Int {
    if (lines.isEmpty()) return -1
    var found = -1
    for (i in lines.indices) {
        if (lines[i].startTimeMs <= absoluteMs + 40L) found = i else break
    }
    return found
}

internal fun storyLineEndMs(lines: List<LyricLine>, index: Int): Long {
    val line = lines.getOrNull(index) ?: return 0L
    if (line.endTimeMs > line.startTimeMs + 250L) return line.endTimeMs
    val nextStart = lines.getOrNull(index + 1)?.startTimeMs
    if (nextStart != null && nextStart > line.startTimeMs + 250L) return nextStart
    return line.startTimeMs + 3_200L
}

internal fun storyLineProgress(lines: List<LyricLine>, index: Int, absoluteMs: Long): Float {
    val line = lines.getOrNull(index) ?: return 0f
    val end = storyLineEndMs(lines, index)
    val span = (end - line.startTimeMs).coerceAtLeast(1L)
    return ((absoluteMs - line.startTimeMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
}

internal fun storyDisplayWords(line: LyricLine): List<String> =
    if (!line.wordsAreSynthetic && line.words.isNotEmpty()) {
        line.words.map { it.text }.filter { it.isNotBlank() }
    } else {
        line.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    }

internal fun storyContinuousWordProgress(line: LyricLine, lineEndMs: Long, absoluteMs: Long): Float {
    val hasGenuine = !line.wordsAreSynthetic && line.words.isNotEmpty()
    if (hasGenuine) {
        val words = line.words
        var progress = 0f
        for (i in words.indices) {
            val w = words[i]
            val wEnd = if (w.endTimeMs > w.startTimeMs + 20L) w.endTimeMs
            else words.getOrNull(i + 1)?.startTimeMs ?: lineEndMs
            when {
                absoluteMs >= wEnd -> progress = (i + 1).toFloat()
                absoluteMs <= w.startTimeMs -> return progress
                else -> {
                    val span = (wEnd - w.startTimeMs).coerceAtLeast(1L)
                    return i + ((absoluteMs - w.startTimeMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
                }
            }
        }
        return words.size.toFloat()
    }
    val words = storyDisplayWords(line)
    if (words.isEmpty()) return 0f
    val span = (lineEndMs - line.startTimeMs).coerceAtLeast(1L)
    val frac = ((absoluteMs - line.startTimeMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    return frac * words.size.toFloat()
}

internal fun storyLyricWindow(
    lines: List<LyricLine>,
    activeIndex: Int,
    before: Int,
    after: Int,
): List<Pair<Int, LyricLine>> {
    if (lines.isEmpty()) return emptyList()
    val anchor = activeIndex.coerceIn(0, lines.lastIndex)
    val start = (anchor - before).coerceAtLeast(0)
    val end = (anchor + after).coerceAtMost(lines.lastIndex)
    return (start..end).map { idx -> idx to lines[idx] }
}

internal fun storyAdaptiveFontSp(
    baseSp: Float,
    text: String,
    fullPage: Boolean,
): Float {
    val lengthScale = when {
        text.length >= 70 -> 0.72f
        text.length >= 48 -> 0.80f
        text.length >= 30 -> 0.90f
        else -> 1.0f
    }
    val viewportScale = if (fullPage) 1.0f else 0.84f
    return (baseSp * lengthScale * viewportScale).coerceAtLeast(10.5f)
}

internal fun String.isStoryInstrumental(): Boolean {
    val t = trim().lowercase()
    if (t.isEmpty()) return true
    if (t == "..." || t == "…" || t == ". . ." || t == "• • •" || t == "···" || t == "---") return true
    if (t == "instrumental" || t == "[instrumental]" || t == "(instrumental)" || t == "[music]" || t == "(music)") return true
    return t.all { it in setOf('.', ' ', '・', '•', '●', '♪', '♫', '…', '-', '_', '*', '—') }
}

@Immutable
internal data class StoryTimedWord(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val charRange: IntRange,
)

@Immutable
internal data class StoryLyricRow(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val isGap: Boolean,
    val isBackground: Boolean,
    val words: List<StoryTimedWord>,
    val sourceLine: LyricLine,
)

internal fun storyEnrichRows(raw: List<LyricLine>): List<StoryLyricRow> {
    if (raw.isEmpty()) return emptyList()
    val sorted = raw.filter { !it.isBackground && it.text.isNotBlank() }.sortedBy { it.startTimeMs }
    if (sorted.isEmpty()) return emptyList()

    val rows = ArrayList<StoryLyricRow>(sorted.size + 4)
    val first = sorted.first()
    if (first.startTimeMs >= 2_400L && !first.text.isStoryInstrumental()) {
        rows.add(
            StoryLyricRow(
                text = "...",
                startMs = 0L,
                endMs = first.startTimeMs,
                isGap = true,
                isBackground = false,
                words = emptyList(),
                sourceLine = LyricLine(0L, first.startTimeMs, "..."),
            )
        )
    }

    for (i in sorted.indices) {
        val line = sorted[i]
        val nextStart = sorted.getOrNull(i + 1)?.startTimeMs
        val endMs = when {
            line.endTimeMs > line.startTimeMs + 250L && (nextStart == null || line.endTimeMs <= nextStart + 150L) -> line.endTimeMs
            nextStart != null && nextStart > line.startTimeMs + 250L -> (nextStart - 180L).coerceAtLeast(line.startTimeMs + 900L).coerceAtMost(line.startTimeMs + 9_500L)
            else -> line.startTimeMs + 3_200L
        }
        val cleanText = line.text.trim()
        val isGap = cleanText.isStoryInstrumental()
        val timedWords = if (isGap) emptyList() else buildStoryTimedWords(line, cleanText, endMs)
        rows.add(
            StoryLyricRow(
                text = cleanText,
                startMs = line.startTimeMs,
                endMs = endMs,
                isGap = isGap,
                isBackground = line.isBackground,
                words = timedWords,
                sourceLine = line,
            )
        )
        if (nextStart != null && !isGap && !sorted[i + 1].text.isStoryInstrumental()) {
            val gap = nextStart - endMs
            if (gap >= 2_600L) {
                rows.add(
                    StoryLyricRow(
                        text = "...",
                        startMs = endMs,
                        endMs = nextStart,
                        isGap = true,
                        isBackground = false,
                        words = emptyList(),
                        sourceLine = LyricLine(endMs, nextStart, "..."),
                    )
                )
            }
        }
    }
    return rows
}

private fun buildStoryTimedWords(line: LyricLine, text: String, endMs: Long): List<StoryTimedWord> {
    val result = ArrayList<StoryTimedWord>()
    var cursor = 0
    if (!line.wordsAreSynthetic && line.words.isNotEmpty()) {
        for ((idx, w) in line.words.withIndex()) {
            val token = w.text.trim()
            if (token.isEmpty()) continue
            val found = text.indexOf(token, cursor)
            val startIdx = if (found >= 0) found else cursor.coerceAtMost(text.length)
            val endIdx = (startIdx + token.length - 1).coerceAtLeast(startIdx).coerceAtMost((text.length - 1).coerceAtLeast(0))
            val wEnd = if (w.endTimeMs > w.startTimeMs + 20L) w.endTimeMs
            else line.words.getOrNull(idx + 1)?.startTimeMs ?: endMs
            result.add(StoryTimedWord(token, w.startTimeMs, wEnd.coerceAtLeast(w.startTimeMs + 40L), startIdx..endIdx))
            if (found >= 0) cursor = found + token.length
        }
        if (result.isNotEmpty()) return result
    }
    val tokens = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return emptyList()
    val totalChars = tokens.sumOf { it.length.coerceAtLeast(1) }.toFloat()
    val span = (endMs - line.startTimeMs).coerceAtLeast(250L).toFloat()
    var t = line.startTimeMs.toFloat()
    for (token in tokens) {
        val found = text.indexOf(token, cursor)
        val startIdx = if (found >= 0) found else cursor.coerceAtMost(text.length)
        val endIdx = (startIdx + token.length - 1).coerceAtLeast(startIdx).coerceAtMost((text.length - 1).coerceAtLeast(0))
        val dur = span * (token.length.coerceAtLeast(1) / totalChars)
        val wStart = t.toLong()
        val wEnd = (t + dur).toLong().coerceAtLeast(wStart + 50L)
        result.add(StoryTimedWord(token, wStart, wEnd, startIdx..endIdx))
        t += dur
        if (found >= 0) cursor = found + token.length
    }
    return result
}

internal fun storyActiveRowIndex(rows: List<StoryLyricRow>, absoluteMs: Long): Int {
    if (rows.isEmpty()) return -1
    var lo = 0
    var hi = rows.lastIndex
    var found = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (rows[mid].startMs <= absoluteMs + 35L) {
            found = mid
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    return found
}

internal fun storyScrollLeadMs(rows: List<StoryLyricRow>, positionMs: Long): Long {
    val cur = storyActiveRowIndex(rows, positionMs)
    if (cur < 0) return STORY_SCROLL_LEAD_MIN_MS
    val next = rows.getOrNull(cur + 1) ?: return STORY_SCROLL_LEAD_MIN_MS
    val gap = next.startMs - rows[cur].endMs
    return gap.coerceIn(STORY_SCROLL_LEAD_MIN_MS, STORY_SCROLL_LEAD_MAX_MS)
}

internal fun storyRevealedChars(row: StoryLyricRow, positionMs: Long): Float {
    if (row.text.isEmpty() || positionMs <= row.startMs) return 0f
    if (positionMs >= row.endMs) return row.text.length.toFloat()
    val words = row.words
    if (words.isEmpty()) {
        val span = (row.endMs - row.startMs).coerceAtLeast(1L)
        return ((positionMs - row.startMs).toFloat() / span.toFloat()).coerceIn(0f, 1f) * row.text.length
    }
    for (i in words.indices) {
        val w = words[i]
        if (positionMs < w.startMs) {
            return if (i == 0) 0f else (words[i - 1].charRange.last + 1).toFloat()
        }
        if (positionMs <= w.endMs) {
            val span = (w.endMs - w.startMs).coerceAtLeast(1L)
            val frac = ((positionMs - w.startMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
            val len = (w.charRange.last - w.charRange.first + 1).coerceAtLeast(1)
            return w.charRange.first + len * frac
        }
    }
    return row.text.length.toFloat()
}

internal fun storyCascadeOffsetPx(
    elapsedMs: Float,
    durationMs: Int,
    deltaPx: Float,
    stepBehind: Int,
    maxSteps: Int,
    staggerFrac: Float,
    easing: CubicBezierEasing,
): Float {
    if (stepBehind <= 0 || durationMs <= 0 || abs(deltaPx) < 0.5f) return 0f
    val clampedStep = stepBehind.coerceIn(0, maxSteps)
    val delayMs = clampedStep * staggerFrac * durationMs
    val lead = easing.transform((elapsedMs / durationMs).coerceIn(0f, 1f))
    val trail = easing.transform(((elapsedMs - delayMs) / durationMs).coerceIn(0f, 1f))
    return deltaPx * (lead - trail)
}

internal fun GraphicsLayerScope.applyStoryBlur(radiusDp: Float, reducedEffects: Boolean) {
    if (!reducedEffects && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        clip = true
        val px = radiusDp * density
        renderEffect = if (px > 0.35f) {
            AndroidRenderEffect.createBlurEffect(px, px, Shader.TileMode.CLAMP).asComposeRenderEffect()
        } else null
    }
}

// ── Dedicated Story Lyrics Entrypoint (ZERO main-player views, ZERO provider pill, ZERO seams) ────

@Composable
internal fun StoryDedicatedLyricsRenderer(
    styleName: String,
    lines: List<LyricLine>,
    positionProvider: () -> Long,
    isPlaying: Boolean,
    artworkUri: String?,
    fullPage: Boolean,
    reducedEffects: Boolean,
    modifier: Modifier = Modifier,
) {
    if (lines.isEmpty()) return
    val rows = remember(lines) { storyEnrichRows(lines) }
    if (rows.isEmpty()) return
    val palette = rememberStoryLyricsPalette(artworkUri)

    when (styleName) {
        LyricsStyleNormalizer.KINETIC -> StoryKineticLyrics(
            rows = rows,
            positionProvider = positionProvider,
            isPlaying = isPlaying,
            artworkUri = artworkUri,
            palette = palette,
            fullPage = fullPage,
            reducedEffects = reducedEffects,
            modifier = modifier,
        )
        LyricsStyleNormalizer.TIMELINE -> StoryTimelineLyrics(
            rows = rows,
            positionProvider = positionProvider,
            isPlaying = isPlaying,
            palette = palette,
            fullPage = fullPage,
            modifier = modifier,
        )
        LyricsStyleNormalizer.CLASSIC -> StorySweptListLyrics(
            rows = rows,
            positionProvider = positionProvider,
            fullPage = fullPage,
            reducedEffects = reducedEffects,
            isClassic = true,
            modifier = modifier,
        )
        LyricsStyleNormalizer.OBSIDIAN_STYLE -> StoryObsidianLyrics(
            rawLines = lines,
            rows = rows,
            positionProvider = positionProvider,
            isPlaying = isPlaying,
            fullPage = fullPage,
            reducedEffects = reducedEffects,
            modifier = modifier,
        )
        else -> StorySweptListLyrics(
            rows = rows,
            positionProvider = positionProvider,
            fullPage = fullPage,
            reducedEffects = reducedEffects,
            isClassic = false,
            modifier = modifier,
        )
    }
}

// ── 1 & 4. Dynamic & Classic — Real LazyColumn cascade scroll + feathered karaoke sweep + glow ────

@Composable
private fun StorySweptListLyrics(
    rows: List<StoryLyricRow>,
    positionProvider: () -> Long,
    fullPage: Boolean,
    reducedEffects: Boolean,
    isClassic: Boolean,
    modifier: Modifier = Modifier,
) {
    val activeIdx by remember(rows, positionProvider) {
        derivedStateOf(structuralEqualityPolicy()) {
            storyActiveRowIndex(rows, positionProvider())
        }
    }
    val leadIdx by remember(rows, positionProvider) {
        derivedStateOf(structuralEqualityPolicy()) {
            val now = positionProvider()
            storyActiveRowIndex(rows, now + storyScrollLeadMs(rows, now))
        }
    }
    val focusIdx = if (leadIdx >= 0) leadIdx else activeIdx
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val alphaTable = if (isClassic) STORY_CLASSIC_ALPHA else STORY_DYNAMIC_ALPHA
    val blurTable = if (isClassic) STORY_CLASSIC_BLUR else STORY_DYNAMIC_BLUR
    val staggerSteps = if (isClassic) 2 else STORY_DYNAMIC_STAGGER_STEPS
    val staggerFrac = if (isClassic) 0.042f else STORY_DYNAMIC_STAGGER_FRAC
    val easing = if (isClassic) StoryFluidEasing else StoryDynamicEasing

    var scrollRun by remember(rows) { mutableStateOf(StoryScrollRun(0, 0f, 380, staggerSteps, staggerFrac)) }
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

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .fadingEdge(StoryDynamicFadeMask),
    ) {
        val vpHeight = maxHeight
        val focalDp = if (fullPage) vpHeight * 0.30f else vpHeight * 0.32f
        val focalOffsetPx = remember(density, focalDp) {
            with(density) { (focalDp - STORY_GLOW_ROOM).roundToPx() }
        }

        LaunchedEffect(focusIdx, focalOffsetPx) {
            val target = focusIdx.coerceIn(0, rows.lastIndex)
            snapshotFlow { listState.layoutInfo.viewportSize.height }.first { it > 0 }
            fun itemDelta(itemOffset: Int): Float {
                // LazyListItemInfo.offset is relative to beforeContentPadding (viewportStartOffset = -topPad).
                val visualY = itemOffset - listState.layoutInfo.viewportStartOffset
                return (visualY - focalOffsetPx).toFloat()
            }
            val visible = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
            when {
                !placed || (visible == null && abs(listState.firstVisibleItemIndex - target) > 6) -> {
                    listState.scrollToItem((target - 1).coerceAtLeast(0), 0)
                    placed = true
                    listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }?.let { item ->
                        val delta = itemDelta(item.offset)
                        if (abs(delta) > 1f) listState.scrollBy(delta)
                    }
                }
                visible != null -> {
                    val delta = itemDelta(visible.offset)
                    if (abs(delta) > 1f) {
                        val span = storyScrollLeadMs(rows, positionProvider()).toInt()
                        scrollElapsed.floatValue = 0f
                        scrollRun = StoryScrollRun(scrollRun.id + 1, delta, span, staggerSteps, staggerFrac)
                        listState.animateScrollBy(
                            value = delta,
                            animationSpec = tween(durationMillis = span, easing = easing),
                        )
                    }
                }
                else -> {
                    listState.animateScrollToItem((target - 1).coerceAtLeast(0), 0)
                    listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }?.let { item ->
                        val delta = itemDelta(item.offset)
                        if (abs(delta) > 1f) {
                            listState.animateScrollBy(delta, tween(220, easing = easing))
                        }
                    }
                }
            }
        }

        val fontSizeSp = when {
            isClassic && fullPage -> 18.sp
            isClassic -> 15.sp
            fullPage -> 22.5.sp
            else -> 18.5.sp
        }
        val lineHeightSp = fontSizeSp * if (isClassic) 1.28f else 1.24f

        LazyColumn(
            state = listState,
            userScrollEnabled = false,
            contentPadding = PaddingValues(
                top = (focalDp - STORY_GLOW_ROOM).coerceAtLeast(0.dp),
                bottom = (vpHeight * 0.62f).coerceAtLeast(96.dp),
                start = (if (fullPage) 20.dp else 16.dp) - STORY_GLOW_ROOM,
                end = (if (fullPage) 20.dp else 16.dp) - STORY_GLOW_ROOM,
            ),
            verticalArrangement = Arrangement.spacedBy(if (isClassic) 4.dp else 2.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(
                items = rows,
                key = { idx, item -> "${idx}_${item.startMs}_${item.isGap}" },
            ) { index, row ->
                val isActive = index == activeIdx
                val refIdx = if (activeIdx >= 0) activeIdx else 0
                val distance = abs(index - refIdx)
                val step = distance.coerceAtMost(alphaTable.lastIndex)
                val isSung = activeIdx >= 0 && index < activeIdx

                val lineAlpha by animateFloatAsState(
                    targetValue = when {
                        isActive -> 1f
                        activeIdx < 0 && index == 0 -> 0.56f
                        else -> alphaTable[step]
                    },
                    animationSpec = tween(360, easing = easing),
                    label = "story_row_alpha",
                )
                val lineBlur by animateDpAsState(
                    targetValue = if (reducedEffects || isActive) 0.dp else blurTable[step],
                    animationSpec = tween(380, easing = easing),
                    label = "story_row_blur",
                )
                val lineScale by animateFloatAsState(
                    targetValue = if (isActive) 1f else if (isClassic) 0.97f else 0.955f,
                    animationSpec = tween(380, easing = easing),
                    label = "story_row_scale",
                )
                val glowAlpha by animateFloatAsState(
                    targetValue = if (!isClassic && isActive && !reducedEffects) 0.62f else 0f,
                    animationSpec = tween(420),
                    label = "story_row_glow",
                )
                val behind = if (scrollRun.deltaPx >= 0f) index - focusIdx else focusIdx - index

                val cascadeMod = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        scaleX = lineScale
                        scaleY = lineScale
                        transformOrigin = TransformOrigin(0f, 0.5f)
                        alpha = lineAlpha
                        translationY = storyCascadeOffsetPx(
                            elapsedMs = scrollElapsed.floatValue,
                            durationMs = scrollRun.durationMs,
                            deltaPx = scrollRun.deltaPx,
                            stepBehind = behind,
                            maxSteps = scrollRun.steps,
                            staggerFrac = scrollRun.staggerFrac,
                            easing = easing,
                        )
                    }
                    .then(
                        if (!reducedEffects && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && lineBlur > 0.05.dp) {
                            Modifier.blur(lineBlur)
                        } else Modifier
                    )

                if (row.isGap) {
                    StoryDynamicGapDots(
                        row = row,
                        isActive = isActive,
                        positionProvider = positionProvider,
                        modifier = cascadeMod,
                    )
                } else {
                    StoryFeatheredSweptLine(
                        row = row,
                        positionProvider = positionProvider,
                        isActive = isActive,
                        isSung = isSung,
                        glowAlpha = glowAlpha,
                        risePx = with(density) { (if (isClassic) 1.dp else 2.2.dp).toPx() },
                        style = TextStyle(
                            fontFamily = StoryDisplayFont,
                            fontSize = fontSizeSp,
                            lineHeight = lineHeightSp,
                            fontWeight = if (isClassic) FontWeight.Bold else FontWeight.ExtraBold,
                        ),
                        modifier = cascadeMod,
                    )
                }
            }
        }
    }
}

@Composable
private fun StoryDynamicGapDots(
    row: StoryLyricRow,
    isActive: Boolean,
    positionProvider: () -> Long,
    modifier: Modifier = Modifier,
) {
    val swell by animateFloatAsState(
        targetValue = if (isActive) 1f else 0f,
        animationSpec = tween(durationMillis = if (isActive) 380 else 300, easing = StoryDynamicEasing),
        label = "story_gap_swell",
    )
    // Fixed height keeps item 1 (the first lyric line) from jumping upward when the intro gap fades out.
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .height(30.dp)
            .clipToBounds(),
    ) {
        if (swell > 0.02f) {
            Box(
                modifier = Modifier
                    .padding(STORY_GLOW_ROOM)
                    .size(width = 42.dp, height = 10.dp)
                    .graphicsLayer {
                        val s = 0.72f + 0.28f * swell
                        scaleX = s
                        scaleY = s
                        alpha = swell
                        transformOrigin = TransformOrigin(0f, 0.5f)
                    }
                    .drawBehind {
                        val span = (row.endMs - row.startMs).coerceAtLeast(1L)
                        val prog = ((positionProvider() - row.startMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
                        val r = 4.2.dp.toPx()
                        val stride = 14.dp.toPx()
                        repeat(3) { i ->
                            val lit = (prog * 3f - i).coerceIn(0f, 1f)
                            val pulse = if (isActive) sin(lit * PI).toFloat() else 0f
                            drawCircle(
                                color = Color.White.copy(alpha = 0.28f + 0.72f * lit),
                                radius = r * (1f + 0.22f * pulse),
                                center = Offset(r + i * stride, size.height * 0.5f - pulse * 2.dp.toPx()),
                            )
                        }
                    }
            )
        }
    }
}

/**
 * Pixel-accurate feathered karaoke sweep across `TextLayoutResult`, matching DynamicLyricsView:
 * unsung base layer + post-sweep blurred active glow layer (never clipped by clipRect) +
 * crisp bright white swept layer with a soft horizontal feather edge.
 */
@Composable
private fun StoryFeatheredSweptLine(
    row: StoryLyricRow,
    positionProvider: () -> Long,
    isActive: Boolean,
    isSung: Boolean,
    glowAlpha: Float,
    risePx: Float,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    var layout by remember(row) { mutableStateOf<TextLayoutResult?>(null) }
    val dimAlpha by animateFloatAsState(
        targetValue = if (isSung) 0.92f else 0.42f,
        animationSpec = tween(260),
        label = "story_swept_dim",
    )

    val riseModifier = Modifier.graphicsLayer {
        translationY = if (!isActive) 0f else {
            val span = (row.endMs - row.startMs).coerceAtLeast(1L)
            val p = ((positionProvider() - row.startMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
            -sin((p * PI).coerceIn(0.0, PI)).toFloat() * risePx
        }
    }

    Box(modifier = modifier) {
        // 1. Dim unsung base layer
        Text(
            text = row.text,
            style = style,
            color = Color.White.copy(alpha = dimAlpha),
            onTextLayout = { layout = it },
            modifier = Modifier
                .padding(STORY_GLOW_ROOM)
                .then(riseModifier),
        )

        // 2. Soft post-sweep glow layer: mask FIRST, THEN blur inside generous room padding
        // so the glow spreads smoothly past lineLeft/top/bottom/right with ZERO blocky cuts.
        // Uses Bounded Rectangle edge treatment to preserve exact PixelCopy export bounds.
        if (glowAlpha > 0.01f) {
            val canRenderBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            Text(
                text = row.text,
                style = if (canRenderBlur) style else style.copy(
                    shadow = Shadow(
                        color = Color.White.copy(alpha = glowAlpha),
                        offset = Offset.Zero,
                        blurRadius = 18f,
                    ),
                ),
                color = Color.White,
                modifier = Modifier
                    .graphicsLayer { alpha = glowAlpha }
                    .then(
                        if (canRenderBlur) {
                            Modifier.blur(
                                radius = STORY_GLOW_RADIUS,
                                edgeTreatment = BlurredEdgeTreatment.Rectangle,
                            )
                        } else Modifier
                    )
                    .padding(STORY_GLOW_ROOM)
                    .then(riseModifier)
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        val pos = positionProvider()
                        when {
                            pos >= row.endMs || isSung -> drawContent()
                            pos <= row.startMs -> Unit
                            else -> layout?.let {
                                storySweepClip(it, storyRevealedChars(row, pos), feather = true)
                            }
                        }
                    },
            )
        }

        // 3. Crisp bright white sung layer (no shadow here, so clipRect never slices a glow halo)
        Text(
            text = row.text,
            style = style,
            color = Color.White,
            modifier = Modifier
                .padding(STORY_GLOW_ROOM)
                .then(riseModifier)
                .graphicsLayer {
                    compositingStrategy = if (isActive) CompositingStrategy.Offscreen else CompositingStrategy.Auto
                }
                .drawWithContent {
                    val pos = positionProvider()
                    when {
                        pos >= row.endMs || isSung -> drawContent()
                        pos <= row.startMs -> Unit
                        else -> layout?.let {
                            storySweepClip(it, storyRevealedChars(row, pos), feather = isActive)
                        }
                    }
                },
        )
    }
}

private fun ContentDrawScope.storySweepClip(
    layout: TextLayoutResult,
    revealedChars: Float,
    feather: Boolean,
) {
    val textLen = layout.layoutInput.text.length
    if (revealedChars <= 0f || textLen == 0) return
    if (revealedChars >= textLen) {
        drawContent()
        return
    }
    val featherPx = STORY_WIPE_FEATHER.toPx()
    for (visualLine in 0 until layout.lineCount) {
        val lineStart = layout.getLineStart(visualLine)
        if (revealedChars <= lineStart) return
        val lineEnd = layout.getLineEnd(visualLine, visibleEnd = true)
        val cut = revealedChars < lineEnd
        val lineLeft = layout.getLineLeft(visualLine)
        val lineRight = layout.getLineRight(visualLine)
        val right = if (cut) {
            val idx = revealedChars.toInt().coerceIn(lineStart, lineEnd)
            val here = if (idx <= lineStart) lineLeft else layout.getHorizontalPosition(idx, true).coerceIn(lineLeft, lineRight)
            val nextIdx = (idx + 1).coerceAtMost(lineEnd)
            val next = if (nextIdx >= lineEnd) lineRight else layout.getHorizontalPosition(nextIdx, true).coerceIn(lineLeft, lineRight)
            here + (next - here) * (revealedChars - idx).coerceIn(0f, 1f)
        } else {
            lineRight
        }
        val top = layout.getLineTop(visualLine)
        val bottom = layout.getLineBottom(visualLine)

        // Extend slightly past lineLeft so glyphs starting at x=0 never clip anti-aliased edges.
        val clipLeft = (lineLeft - 2f).coerceAtLeast(0f)
        clipRect(left = clipLeft, top = top, right = right, bottom = bottom) {
            this@storySweepClip.drawContent()
        }
        if (feather && cut) {
            clipRect(left = clipLeft, top = top, right = right, bottom = bottom) {
                drawRect(
                    brush = Brush.horizontalGradient(
                        0f to Color.White,
                        1f to Color.Transparent,
                        startX = (right - featherPx).coerceAtLeast(clipLeft),
                        endX = right,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            }
        }
    }
}
