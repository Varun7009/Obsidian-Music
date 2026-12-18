package com.varun.obsidian.features.player

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.varun.obsidian.core.ui.LocalHazeState
import com.varun.obsidian.core.ui.optimizedHazeEffect
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import kotlinx.coroutines.delay
import java.text.Normalizer
import java.util.Locale
import kotlin.math.roundToInt

/**
 * One name in a credit line.
 */
data class ArtistCredit(
    val name: String,
    val browseId: String? = null,
)

/**
 * One stretch of the credit line as it will be drawn: either a credit, which can
 * be tapped, or plain text — the punctuation between credits — which cannot.
 */
data class CreditSegment(
    val text: String,
    val credit: ArtistCredit? = null,
)

/** The press shape of anything in the player that links somewhere. */
val LinkPressShape = RoundedCornerShape(6.dp)

/** How fast the title/artist marquee crawls — unhurried, not a ticker. */
const val MARQUEE_DP_PER_SEC = 26f

/** Clear air between the tail of the line and the copy chasing it round. */
val MARQUEE_GAP = 48.dp

/** How long a line sits back at its start before the next pass — the "5 seconds" rest. */
const val MARQUEE_REST_MS = 5_000L

/** Artist's head start is ceded to the title when both are scrolling, so they don't start as one block. */
const val MARQUEE_ARTIST_STAGGER_MS = 3_000L

/**
 * A link in the player that responds to touch with [LinkPressShape].
 */
fun Modifier.opensPage(onClick: (() -> Unit)?): Modifier =
    if (onClick == null) {
        this
    } else {
        clip(LinkPressShape).clickable { onClick() }
    }

fun Modifier.opensPage(browseId: String?, onOpen: ((String) -> Unit)?): Modifier =
    if (onOpen == null || browseId.isNullOrBlank()) {
        this
    } else {
        clip(LinkPressShape).clickable { onOpen(browseId) }
    }

fun normalizedArtistName(raw: String): String =
    Normalizer.normalize(raw, Normalizer.Form.NFD)
        .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        .lowercase(Locale.ROOT)
        .replace(Regex("\\s+"), " ")
        .trim()

private val CREDIT_JOINER_REGEX = Regex(
    """\s*[,，;•·・、]\s*|\s+(?:&|＆|/|\+)\s+|(?i)\s+(?:(?:feat|ft|featuring|vs|with)\.?|x|and)\s+"""
)

fun splitCreditLine(
    artist: String,
    primaryArtistId: String? = null,
    artistBrowseIds: Map<String, String> = emptyMap(),
): List<ArtistCredit> {
    val text = artist.trim()
    if (text.isEmpty()) return emptyList()

    fun browseIdFor(name: String, isFirst: Boolean): String? =
        artistBrowseIds[normalizedArtistName(name)] ?: if (isFirst) primaryArtistId else null

    // Preserve single mapped artist/duo/group names that include joiner tokens (e.g. "Above & Beyond").
    if (artistBrowseIds.containsKey(normalizedArtistName(text))) {
        return listOf(ArtistCredit(name = text, browseId = browseIdFor(text, isFirst = true)))
    }

    val cuts = CREDIT_JOINER_REGEX.findAll(text).toList()
    if (cuts.isEmpty()) {
        return listOf(ArtistCredit(name = text, browseId = browseIdFor(text, isFirst = true)))
    }

    val out = mutableListOf<ArtistCredit>()
    var start = 0
    var cutIdx = 0
    while (cutIdx < cuts.size) {
        // Check longest slice from `start` ending at a later cut (or string end) that matches a mapped artist.
        var matchedName: String? = null
        var nextCutIdx = cutIdx + 1
        if (artistBrowseIds.isNotEmpty()) {
            for (endIdx in cuts.size downTo (cutIdx + 1)) {
                val endPos = if (endIdx < cuts.size) cuts[endIdx].range.first else text.length
                val candidate = text.substring(start, endPos).trim()
                if (candidate.isNotEmpty() && artistBrowseIds.containsKey(normalizedArtistName(candidate))) {
                    matchedName = candidate
                    nextCutIdx = endIdx
                    break
                }
            }
        }
        if (matchedName != null) {
            out += ArtistCredit(
                name = matchedName,
                browseId = browseIdFor(matchedName, isFirst = out.isEmpty()),
            )
            if (nextCutIdx >= cuts.size) {
                start = text.length
                break
            }
            start = cuts[nextCutIdx].range.last + 1
            cutIdx = nextCutIdx + 1
            continue
        }

        val cut = cuts[cutIdx]
        val name = text.substring(start, cut.range.first).trim()
        if (name.isNotEmpty()) {
            out += ArtistCredit(
                name = name,
                browseId = browseIdFor(name, isFirst = out.isEmpty()),
            )
        }
        start = cut.range.last + 1
        cutIdx++
    }
    if (start < text.length) {
        val tail = text.substring(start).trim()
        if (tail.isNotEmpty()) {
            out += ArtistCredit(name = tail, browseId = browseIdFor(tail, isFirst = out.isEmpty()))
        }
    }
    if (out.isEmpty()) out += ArtistCredit(name = text, browseId = browseIdFor(text, isFirst = true))
    return out
}

fun creditSegments(text: String, credits: List<ArtistCredit>): List<CreditSegment> {
    val names = credits
        .filter { it.name.isNotBlank() }
        .distinctBy { normalizedArtistName(it.name) }
        .sortedByDescending { it.name.length }
    if (text.isEmpty()) return emptyList()
    if (names.isEmpty()) return listOf(CreditSegment(text))

    val out = mutableListOf<CreditSegment>()
    val plain = StringBuilder()
    var index = 0
    while (index < text.length) {
        val hit = names.firstOrNull { text.startsWithIgnoringCase(it.name, index) }
        if (hit == null) {
            plain.append(text[index])
            index++
            continue
        }
        if (plain.isNotEmpty()) {
            out += CreditSegment(plain.toString())
            plain.clear()
        }
        out += CreditSegment(text.substring(index, index + hit.name.length), hit)
        index += hit.name.length
    }
    if (plain.isNotEmpty()) out += CreditSegment(plain.toString())
    return out
}

private fun String.startsWithIgnoringCase(prefix: String, at: Int): Boolean =
    regionMatches(at, prefix, 0, prefix.length, ignoreCase = true)

fun readArtistBrowseIdsFromExtras(extras: android.os.Bundle?): Map<String, String> {
    val bundle = extras?.getBundle("artistBrowseIds") ?: return emptyMap()
    val keys = bundle.keySet() ?: return emptyMap()
    if (keys.isEmpty()) return emptyMap()
    val map = LinkedHashMap<String, String>(keys.size)
    for (k in keys) {
        val v = bundle.getString(k)
        if (!k.isNullOrBlank() && !v.isNullOrBlank()) {
            map[normalizedArtistName(k)] = v
        }
    }
    return map
}

fun shouldFetchTrackLinks(videoId: String): Boolean =
    com.varun.obsidian.core.data.repository.AudioStreamRepository.isValidYouTubeVideoId(videoId)

fun resolveClickedArtistTarget(
    clickedBrowseId: String?,
    clickedName: String,
    primaryArtistId: String? = null,
    artistBrowseIds: Map<String, String> = emptyMap(),
    credits: List<ArtistCredit> = emptyList(),
): String {
    clickedBrowseId?.takeIf { it.isNotBlank() }?.let { return it }
    artistBrowseIds[normalizedArtistName(clickedName)]?.takeIf { it.isNotBlank() }?.let { return it }
    val isPrimaryArtist = credits.size <= 1 ||
        normalizedArtistName(clickedName) == normalizedArtistName(credits.first().name)
    if (isPrimaryArtist) {
        primaryArtistId?.takeIf { it.isNotBlank() }?.let { return it }
    }
    return clickedName
}

/**
 * Renders typography with live frosted backdrop blur strictly masked inside the text glyphs.
 * Uses BlendMode.DstIn in an offscreen buffer so the blur is clipped 1:1 to the letter paths
 * with zero surrounding block, zero halo, and zero external glow.
 */
@Composable
private fun FrostedGlyphText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = false,
    maxLines: Int = 1,
    enableTextBlur: Boolean = true,
    hazeState: HazeState? = LocalHazeState.current,
) {
    if (enableTextBlur && hazeState != null) {
        Box(
            modifier = modifier.graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
            },
            contentAlignment = Alignment.CenterStart
        ) {
            // 1. Live backdrop blur layer (matching exact text dimensions)
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .optimizedHazeEffect(
                        state = hazeState,
                        style = HazeStyle(
                            backgroundColor = Color.Transparent,
                            tints = listOf(
                                HazeTint(Color.White.copy(alpha = 0.55f))
                            ),
                            blurRadius = 26.dp,
                            noiseFactor = 0f
                        )
                    )
            )

            // 2. Text mask: blendMode = BlendMode.DstIn clips the blur EXACTLY to the text glyph contours
            // Zero blur or glow exists outside the letter strokes!
            Text(
                text = text,
                style = style.copy(shadow = null),
                color = Color.White,
                maxLines = maxLines,
                softWrap = softWrap,
                overflow = overflow,
                modifier = Modifier.graphicsLayer {
                    blendMode = BlendMode.DstIn
                }
            )

            // 3. Crisp translucent typography sheen overlay
            Text(
                text = text,
                style = style.copy(shadow = null),
                color = color.copy(alpha = (color.alpha * 0.40f).coerceAtLeast(0.20f)),
                maxLines = maxLines,
                softWrap = softWrap,
                overflow = overflow,
            )
        }
    } else {
        // Crisp text without any blur, block, or glow
        Text(
            text = text,
            style = style.copy(shadow = null),
            color = color,
            maxLines = maxLines,
            softWrap = softWrap,
            overflow = overflow,
            modifier = modifier,
        )
    }
}

/**
 * A single line of text that scrolls in place, only when it is too long for width to show in full.
 */
@Composable
fun MarqueeText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    startDelayMillis: Long = 0L,
    leading: (@Composable () -> Unit)? = null,
    onOverflowChange: (Boolean) -> Unit = {},
    enableTextBlur: Boolean = true,
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(6.dp))
        }
        if (!enabled) {
            FrostedGlyphText(
                text = text,
                style = style,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                enableTextBlur = enableTextBlur,
                modifier = Modifier.weight(1f, fill = false),
            )
            return@Row
        }
        BoxWithConstraints(Modifier.weight(1f, fill = false).clipToBounds()) {
            val maxWidthPx = constraints.maxWidth
            val layout = remember(text, style, maxWidthPx) {
                textMeasurer.measure(text = text, style = style, maxLines = 1, softWrap = false)
            }
            val overflowing = layout.size.width > maxWidthPx
            LaunchedEffect(overflowing) { onOverflowChange(overflowing) }

            val travelPx = if (overflowing) {
                layout.size.width + with(density) { MARQUEE_GAP.roundToPx() }
            } else {
                0
            }

            val offsetX = remember { Animatable(0f) }
            LaunchedEffect(text, travelPx, startDelayMillis) {
                offsetX.snapTo(0f)
                if (travelPx <= 0) return@LaunchedEffect
                val pxPerMs = with(density) { MARQUEE_DP_PER_SEC.dp.toPx() } / 1000f
                val scrollMs = (travelPx / pxPerMs).roundToInt().coerceAtLeast(400)
                delay(startDelayMillis)
                while (true) {
                    offsetX.animateTo(-travelPx.toFloat(), tween(scrollMs, easing = LinearEasing))
                    offsetX.snapTo(0f)
                    delay(MARQUEE_REST_MS)
                }
            }

            Row(
                modifier = Modifier
                    .wrapContentWidth(align = Alignment.Start, unbounded = true)
                    .offset { IntOffset(offsetX.value.roundToInt(), 0) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MarqueeLine(text = text, style = style, color = color, enableTextBlur = enableTextBlur)
                if (overflowing) {
                    Spacer(Modifier.width(MARQUEE_GAP))
                    MarqueeLine(text = text, style = style, color = color, enableTextBlur = enableTextBlur)
                }
            }
        }
    }
}

@Composable
private fun MarqueeLine(
    text: String,
    style: TextStyle,
    color: Color,
    enableTextBlur: Boolean = false,
) {
    FrostedGlyphText(
        text = text,
        style = style,
        color = color,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Clip,
        enableTextBlur = enableTextBlur,
    )
}

/**
 * The artist line: MarqueeText with every credited artist name in it tappable.
 */
@Composable
fun ArtistCreditsMarquee(
    text: String,
    credits: List<ArtistCredit>,
    style: TextStyle,
    color: Color,
    onOpenArtist: (browseId: String?, name: String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    startDelayMillis: Long = 0L,
    enableTextBlur: Boolean = true,
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val segments = remember(text, credits) { creditSegments(text, credits) }

    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        if (!enabled) {
            CreditLine(segments = segments, style = style, color = color, onOpenArtist = onOpenArtist, enableTextBlur = enableTextBlur)
            return@Row
        }
        BoxWithConstraints(Modifier.weight(1f, fill = false).clipToBounds()) {
            val maxWidthPx = constraints.maxWidth
            val layout = remember(text, style, maxWidthPx) {
                textMeasurer.measure(text = text, style = style, maxLines = 1, softWrap = false)
            }
            val overflowing = layout.size.width > maxWidthPx
            val travelPx = if (overflowing) {
                layout.size.width + with(density) { MARQUEE_GAP.roundToPx() }
            } else {
                0
            }

            val offsetX = remember { Animatable(0f) }
            LaunchedEffect(text, travelPx, startDelayMillis) {
                offsetX.snapTo(0f)
                if (travelPx <= 0) return@LaunchedEffect
                val pxPerMs = with(density) { MARQUEE_DP_PER_SEC.dp.toPx() } / 1000f
                val scrollMs = (travelPx / pxPerMs).roundToInt().coerceAtLeast(400)
                delay(startDelayMillis)
                while (true) {
                    offsetX.animateTo(-travelPx.toFloat(), tween(scrollMs, easing = LinearEasing))
                    offsetX.snapTo(0f)
                    delay(MARQUEE_REST_MS)
                }
            }

            Row(
                modifier = Modifier
                    .wrapContentWidth(align = Alignment.Start, unbounded = true)
                    .offset { IntOffset(offsetX.value.roundToInt(), 0) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CreditLine(segments = segments, style = style, color = color, onOpenArtist = onOpenArtist, enableTextBlur = enableTextBlur)
                if (overflowing) {
                    Spacer(Modifier.width(MARQUEE_GAP))
                    CreditLine(segments = segments, style = style, color = color, onOpenArtist = onOpenArtist, enableTextBlur = enableTextBlur)
                }
            }
        }
    }
}

@Composable
private fun CreditLine(
    segments: List<CreditSegment>,
    style: TextStyle,
    color: Color,
    onOpenArtist: (browseId: String?, name: String) -> Unit,
    enableTextBlur: Boolean = false,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        segments.forEach { segment ->
            val credit = segment.credit
            val itemModifier = if (credit == null) {
                Modifier
            } else {
                Modifier
                    .clip(LinkPressShape)
                    .clickable { onOpenArtist(credit.browseId, credit.name) }
            }
            FrostedGlyphText(
                text = segment.text,
                style = style,
                color = color,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
                enableTextBlur = enableTextBlur,
                modifier = itemModifier,
            )
        }
    }
}
