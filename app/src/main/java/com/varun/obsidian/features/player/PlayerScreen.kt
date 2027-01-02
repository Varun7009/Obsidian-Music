@file:OptIn(dev.chrisbanes.haze.ExperimentalHazeApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.varun.obsidian.features.player


import com.varun.obsidian.theme.ObsidianChrome
import com.varun.obsidian.core.ui.backdropSource
import com.varun.obsidian.core.ui.detailBackdropPreview
import androidx.compose.material3.ripple
import com.varun.obsidian.features.player.lyrics.dynamic.DynamicLyricsView as ModernDynamicLyricsView
import com.varun.obsidian.features.player.lyrics.kinetic.KineticLyricsView
import com.varun.obsidian.features.player.lyrics.kinetic.KineticStageBackdropWash
import com.varun.obsidian.features.player.lyrics.kinetic.resolveKineticDiscGeometry
import com.varun.obsidian.features.player.lyrics.timeline.TimelineLyricsView
import com.varun.obsidian.core.data.local.LyricsStyleNormalizer
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asAndroidBitmap

import com.varun.obsidian.features.player.lyrics.dynamic.DynamicLyricLine

import com.varun.obsidian.features.player.lyrics.dynamic.toDynamicLyricLines

import com.varun.obsidian.features.player.lyrics.dynamic.withInstrumentalGaps

import com.varun.obsidian.features.player.lyrics.dynamic.activeLyricRows

import com.varun.obsidian.ui.blur.BlurRadiusSpec

import com.varun.obsidian.ui.blur.blur

import androidx.compose.ui.composed

import androidx.compose.ui.graphics.graphicsLayer

import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import com.varun.obsidian.core.utils.landscapeSafeHorizontalPadding

import androidx.compose.ui.draw.clipToBounds

import com.varun.obsidian.core.components.LiquidAnchorEdge
import com.varun.obsidian.core.components.rectInRoot
import com.varun.obsidian.core.components.rememberMixPulse

import kotlinx.coroutines.delay

import kotlinx.coroutines.launch

import com.varun.obsidian.core.playback.queueEntryId
import androidx.compose.runtime.rememberCoroutineScope

import androidx.compose.runtime.withFrameMillis

import androidx.compose.foundation.layout.FlowRow

import androidx.compose.foundation.gestures.animateScrollBy

import androidx.compose.ui.text.font.FontFamily

import androidx.compose.foundation.Canvas

import androidx.compose.ui.graphics.Path

import androidx.compose.ui.geometry.Offset

import androidx.compose.ui.graphics.StrokeCap

import androidx.compose.ui.graphics.StrokeJoin

import androidx.compose.ui.graphics.drawscope.Stroke

import androidx.compose.ui.text.font.FontStyle

import kotlin.math.PI

import kotlin.math.sin

import kotlin.math.sqrt

import kotlin.math.abs
import kotlin.math.roundToInt



import com.varun.obsidian.R
import com.varun.obsidian.core.music.isVideo



import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DownloadDone

import androidx.compose.animation.Crossfade

import androidx.compose.animation.animateColorAsState

import androidx.compose.animation.core.InfiniteRepeatableSpec

import androidx.compose.animation.core.RepeatMode

import androidx.compose.animation.core.Spring

import androidx.compose.animation.core.animateFloat

import androidx.compose.animation.core.animateFloatAsState

import androidx.compose.animation.core.infiniteRepeatable

import androidx.compose.animation.core.rememberInfiniteTransition

import androidx.compose.animation.core.animateDpAsState

import androidx.compose.animation.core.animateDp

import androidx.compose.animation.core.spring

import androidx.compose.animation.core.tween

import androidx.compose.animation.core.FastOutSlowInEasing

import androidx.compose.animation.core.LinearEasing

import androidx.compose.animation.core.CubicBezierEasing

import androidx.compose.animation.togetherWith

import androidx.compose.animation.animateContentSize

import androidx.compose.animation.slideInHorizontally

import androidx.compose.animation.slideOutHorizontally

import androidx.compose.animation.slideInVertically

import androidx.compose.animation.slideOutVertically

import androidx.compose.animation.AnimatedVisibility

import androidx.compose.animation.expandVertically

import androidx.compose.animation.shrinkVertically

import androidx.compose.animation.fadeIn

import androidx.compose.animation.fadeOut

import androidx.compose.animation.scaleIn

import androidx.compose.animation.scaleOut

import androidx.compose.foundation.background

import androidx.compose.foundation.basicMarquee

import androidx.compose.foundation.clickable

import androidx.compose.foundation.interaction.MutableInteractionSource

import androidx.compose.foundation.interaction.DragInteraction

import androidx.compose.foundation.lazy.items

import androidx.compose.foundation.lazy.itemsIndexed

import androidx.compose.foundation.lazy.rememberLazyListState

import androidx.compose.foundation.layout.BoxWithConstraints

import androidx.compose.runtime.derivedStateOf

import androidx.compose.runtime.mutableLongStateOf

import androidx.compose.ui.platform.LocalConfiguration

import androidx.compose.foundation.layout.Arrangement

import androidx.compose.foundation.layout.Box

import androidx.compose.foundation.layout.Column

import androidx.compose.foundation.layout.Row

import androidx.compose.foundation.border

import androidx.compose.foundation.layout.Spacer

import androidx.compose.foundation.layout.fillMaxSize

import androidx.compose.foundation.layout.fillMaxWidth

import androidx.compose.foundation.layout.height

import androidx.compose.foundation.layout.width

import androidx.compose.foundation.layout.padding

import androidx.compose.foundation.layout.size

import androidx.compose.foundation.layout.offset

import androidx.compose.foundation.layout.statusBarsPadding

import androidx.compose.foundation.layout.navigationBarsPadding

import androidx.compose.foundation.layout.fillMaxHeight

import androidx.compose.foundation.layout.heightIn

import androidx.compose.foundation.shape.CircleShape

import androidx.compose.foundation.shape.RoundedCornerShape

import androidx.compose.material.icons.Icons

import androidx.compose.material.icons.rounded.FileDownload

import androidx.compose.material.icons.rounded.ArrowDownward

import androidx.compose.material.icons.rounded.Favorite

import androidx.compose.material.icons.rounded.FavoriteBorder

import androidx.compose.material.icons.rounded.MusicNote

import androidx.compose.material.icons.rounded.Pause

import androidx.compose.material.icons.rounded.PlayArrow

import androidx.compose.material.icons.rounded.Repeat

import androidx.compose.material.icons.rounded.RepeatOne

import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Sync

import androidx.compose.material.icons.rounded.Tune

import androidx.compose.material.icons.rounded.SkipNext

import androidx.compose.material.icons.rounded.SkipPrevious

import androidx.compose.material.icons.rounded.AutoAwesome

import androidx.compose.material.icons.automirrored.rounded.ArrowBack

import androidx.compose.material.icons.rounded.Add

import androidx.compose.material.icons.rounded.Menu

import androidx.compose.material.icons.rounded.DragHandle

import androidx.compose.material.icons.rounded.DeleteSweep

import androidx.compose.material.icons.rounded.KeyboardArrowUp

import androidx.compose.material.icons.rounded.KeyboardArrowDown

import androidx.compose.foundation.lazy.itemsIndexed

import androidx.compose.foundation.gestures.awaitEachGesture

import androidx.compose.foundation.gestures.awaitFirstDown

import androidx.compose.foundation.gestures.detectVerticalDragGestures

import androidx.compose.foundation.gestures.detectTapGestures

import androidx.compose.foundation.gestures.scrollBy

import androidx.compose.ui.hapticfeedback.HapticFeedbackType

import androidx.compose.ui.input.pointer.positionChange

import androidx.compose.ui.layout.onSizeChanged

import androidx.compose.ui.platform.LocalHapticFeedback

import androidx.compose.ui.platform.LocalViewConfiguration

import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.boundsInRoot

import androidx.compose.ui.layout.onGloballyPositioned

import androidx.compose.ui.layout.positionInRoot

import androidx.compose.ui.platform.LocalDensity

import androidx.compose.foundation.layout.WindowInsets

import androidx.compose.foundation.layout.asPaddingValues

import androidx.compose.foundation.layout.navigationBars

import androidx.compose.ui.geometry.Rect

import androidx.compose.ui.geometry.CornerRadius

import androidx.compose.ui.geometry.Size

import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.runtime.SideEffect

import androidx.compose.runtime.withFrameNanos

import androidx.compose.ui.input.pointer.pointerInput

import androidx.compose.ui.input.pointer.PointerEventPass

import androidx.compose.ui.input.pointer.PointerId

import androidx.compose.ui.unit.IntOffset

import androidx.compose.material.icons.rounded.ChatBubbleOutline

import androidx.compose.material.icons.rounded.Bedtime

import androidx.compose.material.icons.rounded.Close

import androidx.compose.material.icons.rounded.MoreVert

import androidx.compose.material.icons.rounded.Translate

import androidx.compose.material3.Icon

import com.varun.obsidian.core.components.PlayPauseButton

import com.varun.obsidian.core.components.ObsidianSkipButton

import com.varun.obsidian.core.components.CrossfadingLyricsContainer

import androidx.compose.material3.MaterialTheme

import androidx.compose.material3.Slider

import androidx.compose.material3.SliderDefaults

import androidx.compose.material3.Text

import androidx.compose.material3.DropdownMenu

import androidx.compose.material3.DropdownMenuItem



import androidx.compose.animation.AnimatedContent

import androidx.compose.material.icons.rounded.ChevronRight

import androidx.compose.material3.OutlinedTextFieldDefaults

import androidx.compose.material3.OutlinedTextField

import androidx.compose.material3.Button

import androidx.compose.material3.ButtonDefaults



import androidx.compose.foundation.layout.PaddingValues

import androidx.compose.runtime.Composable

import androidx.compose.runtime.LaunchedEffect

import androidx.compose.runtime.collectAsState

import androidx.lifecycle.compose.collectAsStateWithLifecycle

import androidx.compose.runtime.getValue

import kotlinx.coroutines.flow.MutableStateFlow

import kotlinx.coroutines.flow.StateFlow

import kotlinx.coroutines.flow.asStateFlow

import kotlinx.coroutines.flow.stateIn

import androidx.compose.ui.Alignment

import androidx.compose.runtime.mutableStateOf

import androidx.compose.runtime.mutableFloatStateOf

import androidx.compose.runtime.remember

import androidx.compose.runtime.setValue

import androidx.compose.runtime.rememberUpdatedState

import androidx.compose.ui.zIndex

import com.varun.obsidian.core.ui.FrostedGlassBox

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

import androidx.compose.ui.draw.alpha

import androidx.compose.ui.draw.clip

import androidx.compose.ui.draw.scale

import androidx.compose.ui.draw.shadow

import androidx.compose.ui.draw.blur

import androidx.compose.ui.draw.BlurredEdgeTreatment

import androidx.compose.ui.draw.drawBehind

import androidx.compose.ui.graphics.Brush

import androidx.compose.ui.graphics.Color

import androidx.compose.ui.layout.ContentScale

import androidx.compose.ui.text.font.FontWeight

import androidx.compose.ui.text.style.TextAlign

import androidx.compose.ui.text.style.TextOverflow

import androidx.compose.ui.text.buildAnnotatedString

import androidx.compose.ui.text.withStyle

import androidx.compose.ui.text.SpanStyle

import androidx.compose.ui.unit.dp

import androidx.compose.ui.unit.sp



import com.varun.obsidian.core.ui.backdropEffect

import dev.chrisbanes.haze.HazeStyle

import dev.chrisbanes.haze.HazeTint

import dev.chrisbanes.haze.hazeChild



import dev.chrisbanes.haze.HazeInputScale

import com.varun.obsidian.core.ui.optimizedHazeEffect

import com.varun.obsidian.core.artwork.MotionArtistArtRepository

import com.varun.obsidian.features.artist.ArtistCanvasPlayer

import com.varun.obsidian.features.player.CanvasArtworkPlayer

import com.varun.obsidian.features.player.CanvasContentMode

import coil.compose.AsyncImage

import com.varun.obsidian.core.music.SearchResult

import com.varun.obsidian.core.components.pressableScale

import com.varun.obsidian.core.components.LikeButton
import com.varun.obsidian.core.components.PlayerHeaderGlassAction

import com.varun.obsidian.core.components.obsidianGlassEffect

import com.varun.obsidian.core.components.lightObsidianGlassEffect

import com.varun.obsidian.core.playback.PlaybackState

import androidx.compose.foundation.gestures.detectVerticalDragGestures

import androidx.compose.ui.input.pointer.pointerInput

import androidx.compose.ui.draw.drawWithContent

import com.varun.obsidian.core.utils.animatedStatusBarsPadding

import com.varun.obsidian.core.utils.CropLetterboxTransformation

import androidx.compose.ui.zIndex

import com.varun.obsidian.core.ui.FrostedGlassBox

import com.varun.obsidian.core.ui.LocalHazeState

import androidx.compose.runtime.CompositionLocalProvider

import androidx.compose.ui.graphics.CompositingStrategy

import androidx.compose.ui.graphics.BlendMode

import com.varun.obsidian.core.components.ProgressiveArtworkCard
import com.varun.obsidian.core.components.SketchArtworkTransition
import com.varun.obsidian.core.components.SketchTransitionSession

import com.varun.obsidian.core.utils.ArtworkUtils

import androidx.compose.ui.platform.LocalContext



fun buildArtworkModel(context: android.content.Context, url: String?): Any? {

    if (url.isNullOrEmpty()) return null

    return coil.request.ImageRequest.Builder(context)

        .data(url)

        .crossfade(true)

        .transformations(CropLetterboxTransformation())

        .build()

}



fun buildBlurredBackgroundModel(context: android.content.Context, url: String?): Any? {

    if (url.isNullOrEmpty()) return null

    return coil.request.ImageRequest.Builder(context)

        .data(url)

        .size(128, 128)

        .crossfade(true)

        .build()

}



@OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)



private val LocalCanvasLiveHazeTick = androidx.compose.runtime.compositionLocalOf<androidx.compose.runtime.State<Int>?> { null }
internal val LocalPlayerMorphSettled = androidx.compose.runtime.compositionLocalOf<androidx.compose.runtime.State<Boolean>?> { null }
internal val LocalPlayerButtonsBlurActive = androidx.compose.runtime.compositionLocalOf<androidx.compose.runtime.State<Boolean>?> { null }

@OptIn(dev.chrisbanes.haze.ExperimentalHazeApi::class)
fun Modifier.whiteGlassEffect(

    hazeState: dev.chrisbanes.haze.HazeState? = null,

    shape: androidx.compose.ui.graphics.Shape,

    blurRadius: androidx.compose.ui.unit.Dp = 24.dp

): Modifier = composed {

    val effectiveHazeState = hazeState ?: LocalHazeState.current
    val morphSettledState = LocalPlayerMorphSettled.current
    val buttonsBlurActiveState = LocalPlayerButtonsBlurActive.current

    val style = remember(blurRadius) {

        HazeStyle(

            blurRadius = blurRadius,

            backgroundColor = Color.Black.copy(alpha = 0.30f),

            tint = HazeTint(Color.Black.copy(alpha = 0.26f)),

            noiseFactor = 0f,

            fallbackTint = HazeTint(Color.Black.copy(alpha = 0.38f))

        )

    }

    if (effectiveHazeState != null) {

        this.clip(shape).backdropEffect(

            state = effectiveHazeState,

            style = style,

            useStyleFallback = true,

        ) {
            val active = buttonsBlurActiveState?.value ?: (morphSettledState?.value ?: true)
            inputScale = dev.chrisbanes.haze.HazeInputScale.Fixed(0.5f)
            blurEnabled = active
            canDrawArea = { active }
        }

    } else {

        this.clip(shape).background(Color.Black.copy(alpha = 0.38f), shape)

    }

}



private val PLAYER_MOTION_TITLE_NOISE_REGEX = Regex(
    """\s*(?:\([^)]*(?:official|lyric|audio|video|visualizer|music video|feat\.?|ft\.?|remaster|extended|radio edit|4k|hd|explicit|clean)[^)]*\)|\[[^\]]*(?:official|lyric|audio|video|visualizer|music video|feat\.?|ft\.?|remaster|extended|radio edit|4k|hd|explicit|clean)[^\]]*])""",
    RegexOption.IGNORE_CASE,
)
private val PLAYER_MOTION_FEAT_SUFFIX_REGEX = Regex(
    """\s+(?:feat\.?|ft\.?|featuring)\s+.+$""",
    RegexOption.IGNORE_CASE,
)
private val PLAYER_MOTION_PRIMARY_ARTIST_REGEX = Regex(
    """\s+(?:feat\.?|ft\.?|featuring|with|x)\s+|\s*[,&/]\s*""",
    RegexOption.IGNORE_CASE,
)

/**
 * Generates Apple Music motion-loop lookup candidates for the full-screen player.
 * Tries the raw (artist, title) pair first so Discover cache keys hit instantly, then falls back
 * to stripped YouTube title noise and primary artist so far more tracks resolve cleanly.
 */
internal fun motionArtworkQueryCandidates(artist: String, title: String): List<Pair<String, String>> {
    val rawArtist = artist.trim()
    val rawTitle = title.trim()
    if (rawArtist.isBlank() || rawTitle.isBlank()) return emptyList()

    val cleanTitle = rawTitle
        .substringBefore(" | ")
        .replace(PLAYER_MOTION_TITLE_NOISE_REGEX, "")
        .replace(PLAYER_MOTION_FEAT_SUFFIX_REGEX, "")
        .replace(Regex("""\s+"""), " ")
        .trim()
        .ifBlank { rawTitle }

    val primaryArtist = rawArtist
        .split(PLAYER_MOTION_PRIMARY_ARTIST_REGEX)
        .firstOrNull()
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?: rawArtist

    return linkedSetOf(
        rawArtist to rawTitle,
        rawArtist to cleanTitle,
        primaryArtist to cleanTitle,
    ).toList()
}

private class PlayerHeaderRenderState(
    val visible: Boolean,
    val lyricsOpen: Boolean,
    val collapseInteractive: Boolean,
    val likeEnabled: Boolean,
    val track: SearchResult,
    val topControlsAlpha: Float,
    val effectiveTopOffsetY: androidx.compose.ui.unit.Dp,
    val isLandscape: Boolean,
    val useUnifiedMorphSlots: Boolean,
    val hazeState: dev.chrisbanes.haze.HazeState,
    val onCollapseClick: () -> Unit,
    val onLikeClick: () -> Unit,
    val expansionProgressProvider: () -> Float,
)

private fun Modifier.playerActionFrost(hazeState: dev.chrisbanes.haze.HazeState): Modifier =
    this.clip(CircleShape)
        .detailBackdropPreview(hazeState, fallback = Color.Black.copy(alpha = 0.34f))

internal enum class PlayerCollapseAction { Hidden, CloseLyrics, Collapse }

internal fun resolvePlayerCollapseAction(
    active: Boolean,
    viewportReady: Boolean,
    modalOpen: Boolean,
    lyricsOpen: Boolean,
    immersive: Boolean = false,
): PlayerCollapseAction = when {
    !active || !viewportReady || modalOpen -> PlayerCollapseAction.Hidden
    lyricsOpen -> PlayerCollapseAction.CloseLyrics
    immersive -> PlayerCollapseAction.Hidden
    else -> PlayerCollapseAction.Collapse
}

@Composable
private fun PlayerCollapseButton(
    lyricsOpen: Boolean,
    interactive: Boolean,
    hazeState: dev.chrisbanes.haze.HazeState,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    PlayerHeaderGlassAction(
        label = if (lyricsOpen) "Close lyrics" else "Collapse player",
        hazeState = hazeState,
        interactive = interactive,
        modifier = modifier,
        onClick = onClick,
    ) {
        Crossfade(targetState = lyricsOpen, label = "back_icon") { isOpen ->
            Icon(
                imageVector = if (isOpen) Icons.Rounded.Close else Icons.Rounded.ArrowDownward,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

private class CrossfadeVisualState {

    var isTransitioning by mutableStateOf(false)

    var outgoingTrackIdSnapshot by mutableStateOf<String?>(null)

    var outgoingArtworkSnapshot by mutableStateOf<String?>(null)

    var outgoingTitleSnapshot by mutableStateOf<String?>(null)

    var outgoingArtistSnapshot by mutableStateOf<String?>(null)

    var outgoingLyricsSnapshot by mutableStateOf<List<com.varun.obsidian.core.music.LyricLine>>(emptyList())

    var outgoingCanvasUrlSnapshot by mutableStateOf<String?>(null)

    var outgoingMotionLoopUrlSnapshot by mutableStateOf<String?>(null)



    var incomingTrackIdSnapshot by mutableStateOf<String?>(null)

    var incomingArtworkSnapshot by mutableStateOf<String?>(null)

    var incomingTitleSnapshot by mutableStateOf<String?>(null)

    var incomingArtistSnapshot by mutableStateOf<String?>(null)

    var incomingLyricsSnapshot by mutableStateOf<List<com.varun.obsidian.core.music.LyricLine>>(emptyList())

    var incomingCanvasUrlSnapshot by mutableStateOf<String?>(null)

    var incomingMotionLoopUrlSnapshot by mutableStateOf<String?>(null)

    var lastSettledTitle by mutableStateOf("")

    var lastSettledArtist by mutableStateOf("")



    fun reset() {

        isTransitioning = false

        lastSettledTitle = ""

        lastSettledArtist = ""

        outgoingTrackIdSnapshot = null

        outgoingArtworkSnapshot = null

        outgoingTitleSnapshot = null

        outgoingArtistSnapshot = null

        outgoingLyricsSnapshot = emptyList()

        outgoingCanvasUrlSnapshot = null

        outgoingMotionLoopUrlSnapshot = null

        incomingTrackIdSnapshot = null

        incomingArtworkSnapshot = null

        incomingTitleSnapshot = null

        incomingArtistSnapshot = null

        incomingLyricsSnapshot = emptyList()

        incomingCanvasUrlSnapshot = null

        incomingMotionLoopUrlSnapshot = null

    }

}



private class CanvasFrameHolder {

    var frame by mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null)

    var previousFrame by mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null)

    var frameSourceUrl by mutableStateOf<String?>(null)

    val frameTickState = androidx.compose.runtime.mutableIntStateOf(0)

    var frameTick by frameTickState

}

internal data class CenterCropSrcRect(
    val offsetX: Int,
    val offsetY: Int,
    val width: Int,
    val height: Int,
)

internal fun computeCenterCropSrcRect(
    srcWidth: Int,
    srcHeight: Int,
    dstWidth: Int,
    dstHeight: Int,
): CenterCropSrcRect {
    if (srcWidth <= 0 || srcHeight <= 0 || dstWidth <= 0 || dstHeight <= 0) {
        return CenterCropSrcRect(0, 0, srcWidth.coerceAtLeast(1), srcHeight.coerceAtLeast(1))
    }
    val srcAspect = srcWidth.toFloat() / srcHeight
    val dstAspect = dstWidth.toFloat() / dstHeight
    return if (srcAspect > dstAspect) {
        val cropW = (srcHeight * dstAspect).roundToInt().coerceIn(1, srcWidth)
        val offsetX = ((srcWidth - cropW) / 2).coerceIn(0, srcWidth - cropW)
        CenterCropSrcRect(offsetX, 0, cropW, srcHeight)
    } else {
        val cropH = (srcWidth / dstAspect).roundToInt().coerceIn(1, srcHeight)
        val offsetY = ((srcHeight - cropH) / 2).coerceIn(0, srcHeight - cropH)
        CenterCropSrcRect(0, offsetY, srcWidth, cropH)
    }
}

internal fun resolveLandscapeImmersiveBlurReveal(
    immersiveBlurAlpha: Float,
    lyricsAnimProgress: Float,
): Float = (immersiveBlurAlpha * (1f - lyricsAnimProgress)).coerceIn(0f, 1f)

internal fun allowAnimatedArtwork(enabled: Boolean, lyricsVisible: Boolean, lyricsEnabled: Boolean) =
    enabled && (!lyricsVisible || lyricsEnabled)

internal fun shouldDrawMotionLoopFrame(
    frameSourceUrl: String?,
    currentMotionLoopUrl: String?,
): Boolean = !currentMotionLoopUrl.isNullOrEmpty() && frameSourceUrl == currentMotionLoopUrl



private class CanvasLightingHolder {

    var lightCenterX by mutableFloatStateOf(0.5f)

    var luminance by mutableFloatStateOf(0.6f)

    var tintColor by mutableStateOf(Color.White)

    var contrast by mutableFloatStateOf(0.5f)

    var sceneLuminance by mutableFloatStateOf(0.5f)

    var maxLuminance by mutableFloatStateOf(0.5f)

    var fullness by mutableFloatStateOf(0.5f)

    var nodes by mutableStateOf<List<CanvasLightingNode>>(
        listOf(
            CanvasLightingNode(0.12f, 0f, Color.White),
            CanvasLightingNode(0.31f, 0f, Color.White),
            CanvasLightingNode(0.50f, 0f, Color.White),
            CanvasLightingNode(0.69f, 0f, Color.White),
            CanvasLightingNode(0.88f, 0f, Color.White),
        )
    )

    fun update(data: CanvasLightingData) {
        sceneLuminance = data.sceneLuminance
        maxLuminance = data.maxLuminance
        fullness = data.fullness
        nodes = if (data.nodes.isEmpty()) {
            listOf(
                CanvasLightingNode(0.12f, 0f, Color.White),
                CanvasLightingNode(0.31f, 0f, Color.White),
                CanvasLightingNode(0.50f, 0f, Color.White),
                CanvasLightingNode(0.69f, 0f, Color.White),
                CanvasLightingNode(0.88f, 0f, Color.White),
            )
        } else {
            data.nodes
        }
    }

}



internal fun isSpotifyCanvasUrl(url: String?): Boolean =
    com.varun.obsidian.core.data.repository.SpotifyRepository.isSpotifyCanvasUrl(url)



internal fun computeCanvasPresentationAlpha(

    isTransitioning: Boolean,

    outUrl: String?,

    inUrl: String?,

    progress: Float,

    canvasFadeAlpha: Float

): Float {

    if (isTransitioning) {

        val isOutCanvas = isSpotifyCanvasUrl(outUrl)

        val isInCanvas = isSpotifyCanvasUrl(inUrl)

        return when {

            isOutCanvas && !isInCanvas -> (1f - progress).coerceIn(0f, 1f)

            !isOutCanvas && isInCanvas -> progress.coerceIn(0f, 1f)

            isOutCanvas && isInCanvas -> 1f

            else -> 0f

        }

    } else {

        return canvasFadeAlpha

    }

}



internal fun computeArtworkBoxTargetAlpha(
    isTransitioning: Boolean,
    outCanvasUrl: String?,
    inCanvasUrl: String?,
    progress: Float,
    isCanvasVisuallyActive: Boolean,
    canvasFadeAlpha: Float,
    isPlayerOpenSettled: Boolean = true
): Float {
    if (!isPlayerOpenSettled) {
        return 1f
    }
    if (isTransitioning) {
        val isOutCanvas = isSpotifyCanvasUrl(outCanvasUrl)
        val isInCanvas = isSpotifyCanvasUrl(inCanvasUrl)
        return when {
            isOutCanvas && isInCanvas -> 0f
            isOutCanvas && !isInCanvas -> progress.coerceIn(0f, 1f)
            !isOutCanvas && isInCanvas -> (1f - progress).coerceIn(0f, 1f)
            else -> 1f
        }
    } else {
        if (isCanvasVisuallyActive && canvasFadeAlpha >= 0.99f) {
            return 0f
        }
        return (1f - canvasFadeAlpha).coerceIn(0f, 1f)
    }
}

internal fun resolveLiveMeshArtworkUri(
    isTransitioning: Boolean,
    transitionProgress: Float,
    incomingArtworkUri: String?,
    currentArtworkUri: String?,
): String? = if (isTransitioning && transitionProgress > 0.35f && !incomingArtworkUri.isNullOrEmpty()) {
    incomingArtworkUri
} else {
    currentArtworkUri
}



internal const val ARTWORK_PAUSE_COLLAPSE_DEBOUNCE_MS = 280L
internal const val SHATTER_NORMAL_PRE_SETTLE_MS = 280L

internal fun shouldResetToNormalForTrackTransition(
    trackTransitionStyle: com.varun.obsidian.core.data.local.TrackTransitionStyle,
    isCanvasMode: Boolean,
): Boolean = trackTransitionStyle == com.varun.obsidian.core.data.local.TrackTransitionStyle.SHATTER && !isCanvasMode

internal fun computeShatterPreTransitionLeadMs(
    crossfadeEnabled: Boolean,
    crossfadeDurationMs: Long,
): Long = if (crossfadeEnabled) (crossfadeDurationMs.coerceAtLeast(0L) + 900L).coerceAtLeast(1500L) else 1200L

internal fun resolveArtworkExpansionOnPlaybackChange(
    isPlaying: Boolean,
    isBuffering: Boolean,
    immersiveModeEnabled: Boolean,
    isCanvasMode: Boolean,
    isLyricsOpen: Boolean
): Boolean? {
    if (isCanvasMode || isLyricsOpen) return null
    if (!immersiveModeEnabled) return false
    if (isPlaying) return true
    if (isBuffering) return null
    return false
}

internal fun shouldHideStatusBarUnified(

    isCanvasMode: Boolean,

    isCanvasMinimized: Boolean,

    isImmersive: Boolean,

    isArtworkExpanded: Boolean,

    isLyricsOpen: Boolean,

    immersiveModeEnabled: Boolean = true

): Boolean {

    if (isLyricsOpen) return false

    return if (isCanvasMode) {

        // In Spotify Canvas mode, status bar hides when arrow and heart hide (controls hidden / minimized)

        // and shows when arrow and heart show up, independently of immersiveModeEnabled.

        isCanvasMinimized

    } else {

        // In Artwork or Motion Loop mode, status bar only hides if immersiveModeEnabled is ON

        (isImmersive || isArtworkExpanded) && immersiveModeEnabled

    }

}



internal fun isArtworkTapExpansionAllowed(

    isCanvasMode: Boolean,

    isLyricsOpen: Boolean,

    artworkBoxAlpha: Float

): Boolean {

    return !isCanvasMode && !isLyricsOpen && artworkBoxAlpha > 0.5f

}



internal fun classifyIncomingVisualUrls(

    nextRawCanvas: String?,

    nextArtist: String?,

    cachedArtistVideoUrl: String?

): Pair<String?, String?> {

    val nextIsSpotify = !nextRawCanvas.isNullOrEmpty() && isSpotifyCanvasUrl(nextRawCanvas)

    val incomingCanvas = if (nextIsSpotify) nextRawCanvas else null

    val incomingMotionLoop = when {

        !nextRawCanvas.isNullOrEmpty() && !nextIsSpotify -> nextRawCanvas

        !nextIsSpotify && !nextArtist.isNullOrBlank() && !cachedArtistVideoUrl.isNullOrEmpty() -> cachedArtistVideoUrl

        else -> null

    }

    return Pair(incomingCanvas, incomingMotionLoop)

}







@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

@Composable

fun PlayerScreen(

    hazeState: dev.chrisbanes.haze.HazeState? = null,

    sharedTransitionScope: androidx.compose.animation.SharedTransitionScope,

    animatedVisibilityScope: androidx.compose.animation.AnimatedVisibilityScope? = null,

    playbackState: PlaybackState,

    currentPositionFlow: kotlinx.coroutines.flow.StateFlow<Long>,

    sleepTimerRemainingMsFlow: kotlinx.coroutines.flow.StateFlow<Long>,

    onPlayPause: () -> Unit,

    onNext: () -> Unit,

    onPrevious: () -> Unit,

    onSeek: (Long) -> Unit,

    onShuffleClick: () -> Unit,

    onRepeatClick: () -> Unit,

    onBack: () -> Unit,

    onSkipToQueueItem: (Int) -> Unit,

    onStartSleepTimer: (Long) -> Unit,

    onStartSleepTimerEndOfTrack: () -> Unit,

    onCancelSleepTimer: () -> Unit,

    onArtistClick: (String) -> Unit = {},

    onAlbumClick: ((String) -> Unit)? = null,

    onMoveQueueItem: ((Int, Int) -> Unit)? = null,

    onRemoveQueueItem: ((Int) -> Unit)? = null,

    onDragDown: ((Float) -> Unit)? = null,

    onReleaseDragDown: ((Float) -> Unit)? = null,

    isArtworkTransitioning: Boolean = false,
    artworkAlphaProvider: (() -> Float)? = null,
    onArtworkBoundsChanged: ((androidx.compose.ui.geometry.Rect) -> Unit)? = null,
    morphController: PlayerMorphController? = null,
    expansionProgressProvider: () -> Float = { 1f },
    isPlayerActive: Boolean = true,
    isPlayerExpandedSettled: Boolean = true,
    isPlayerExpandedSettledProvider: () -> Boolean = { isPlayerExpandedSettled },
    useUnifiedMorphSlots: Boolean = false,
    targetCoordinates: PlayerTargetCoordinates? = null,
    deckState: PlayerOverlayDeckState? = null,
    morphStartRectProvider: (() -> Rect)? = null,
    sharedSketchSession: SketchTransitionSession? = null,
    sharedControlsOverlay: (@Composable BoxScope.() -> Unit)? = null,
    actionViewModel: PlayerActionViewModel = androidx.hilt.navigation.compose.hiltViewModel()

) {

    val localHazeState = remember { dev.chrisbanes.haze.HazeState() }

    val isLiveBackgroundEnabled by actionViewModel.userPreferencesManager.liveBackgroundEnabledFlow.collectAsStateWithLifecycle()

    val rawShowCanvas by actionViewModel.userPreferencesManager.showCanvasFlow.collectAsStateWithLifecycle()
    val canvasOverCellular by actionViewModel.userPreferencesManager.canvasOverCellularFlow.collectAsStateWithLifecycle()
    val meteredConnection by actionViewModel.userPreferencesManager.meteredConnectionFlow.collectAsStateWithLifecycle()
    val showCanvas = com.varun.obsidian.core.data.repository.SpotifyRepository.isAnimatedArtworkAllowedOnNetwork(
        showCanvas = rawShowCanvas,
        canvasOverCellular = canvasOverCellular,
        meteredConnection = meteredConnection,
    )
    val thermalStatus = com.varun.obsidian.core.components.rememberPlayerThermalStatus()
    val canvasSampleMs = when {
        thermalStatus >= android.os.PowerManager.THERMAL_STATUS_SEVERE -> 200L
        thermalStatus >= android.os.PowerManager.THERMAL_STATUS_MODERATE -> 125L
        else -> null
    }

    val prioritizeSpotifyCanvas by actionViewModel.userPreferencesManager.prioritizeSpotifyCanvasFlow.collectAsStateWithLifecycle()

    val showCanvasInLyrics by actionViewModel.userPreferencesManager.showCanvasInLyricsFlow.collectAsStateWithLifecycle()

    val lyricsStyle by actionViewModel.userPreferencesManager.lyricsStyleFlow.collectAsStateWithLifecycle()

    val lyricsBlur by actionViewModel.userPreferencesManager.lyricsBlurFlow.collectAsStateWithLifecycle()

    val spotifyCanvasAutoHide by actionViewModel.userPreferencesManager.spotifyCanvasAutoHideFlow.collectAsStateWithLifecycle()

    val immersiveModeEnabled by actionViewModel.userPreferencesManager.immersiveModeEnabledFlow.collectAsStateWithLifecycle()

    val vinylModeEnabled by actionViewModel.userPreferencesManager.vinylModeEnabledFlow.collectAsStateWithLifecycle()

    val rawTrackTransitionStyle by actionViewModel.userPreferencesManager.trackTransitionStyleFlow.collectAsStateWithLifecycle()
    val reducedEffects by actionViewModel.userPreferencesManager.reducedEffectsFlow.collectAsStateWithLifecycle()
    val trackTransitionStyle = if (reducedEffects) com.varun.obsidian.core.data.local.TrackTransitionStyle.CLASSIC else rawTrackTransitionStyle

    val useSketchTransition = trackTransitionStyle != com.varun.obsidian.core.data.local.TrackTransitionStyle.CLASSIC

    val syncedLyrics by actionViewModel.userPreferencesManager.syncedLyricsFlow.collectAsStateWithLifecycle()

    val crossfadeLiveState by actionViewModel.crossfadeState.collectAsStateWithLifecycle()

    val isEngineCrossfading = crossfadeLiveState.isCrossfading

    val prioritizeSyllableSync by actionViewModel.userPreferencesManager.prioritizeSyllableSyncFlow.collectAsStateWithLifecycle()

    val lyricsSources by actionViewModel.userPreferencesManager.lyricsSourcesFlow.collectAsStateWithLifecycle()

    val lyricsSourceOrder by actionViewModel.userPreferencesManager.lyricsSourceOrderFlow.collectAsStateWithLifecycle()



    val initialLyrics = actionViewModel.lyrics.value

    val mainContentState = remember { PlayerMainContentState(initialLyrics) }

    val coroutineScope = rememberCoroutineScope()



    LaunchedEffect(Unit) {

        actionViewModel.userPreferencesManager.translationLanguageFlow.collect {

            if (actionViewModel.isTranslated.value) {

                actionViewModel.setTranslated(false)

            }

        }

    }

    

    val context = androidx.compose.ui.platform.LocalContext.current

    val isReducedMotion = remember {
        try {
            android.provider.Settings.Global.getFloat(
                context.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) == 0f
        } catch (_: Exception) {
            false
        }
    }

    val allowSpotifyCanvas = showCanvas && prioritizeSpotifyCanvas

    val currentCanvasUrl = com.varun.obsidian.core.data.repository.SpotifyRepository.filterEffectiveCanvasUrl(
        url = playbackState.currentCanvasUrl,
        showCanvas = showCanvas,
        prioritizeSpotifyCanvas = prioritizeSpotifyCanvas,
    )

    val isCurrentVideo = playbackState.currentMediaItem?.isVideo == true

    val isSpotifyCanvas = allowSpotifyCanvas && !isCurrentVideo && !currentCanvasUrl.isNullOrEmpty() && isSpotifyCanvasUrl(currentCanvasUrl)

    val isCanvasActive = isSpotifyCanvas

    val isPlayerOpenSettled = if (animatedVisibilityScope != null) {
        animatedVisibilityScope.transition.currentState == androidx.compose.animation.EnterExitState.Visible &&
            !animatedVisibilityScope.transition.isRunning
    } else {
        isPlayerExpandedSettled
    }

    val canvasPlayer: androidx.media3.exoplayer.ExoPlayer? = null



    val canvasFrameHolder = remember { CanvasFrameHolder() }

    var isCurrentCanvasRendered by remember { mutableStateOf(false) }

    var lastRenderedCanvasUrl by remember { mutableStateOf<String?>(null) }

    var retainedCanvasUrl by remember { mutableStateOf<String?>(null) }

    var isIncomingCanvasRendered by remember { mutableStateOf(false) }



    // Preserve previous frame and track rendered state when canvas URL changes

    LaunchedEffect(currentCanvasUrl) {

        if (currentCanvasUrl != null && (currentCanvasUrl == lastRenderedCanvasUrl || isIncomingCanvasRendered)) {

            isCurrentCanvasRendered = true

            lastRenderedCanvasUrl = currentCanvasUrl

        } else if (currentCanvasUrl != lastRenderedCanvasUrl) {

            isCurrentCanvasRendered = false

        }

        if (canvasFrameHolder.frame != null) {

            canvasFrameHolder.previousFrame = canvasFrameHolder.frame

        }

    }



    LaunchedEffect(mainContentState.xfadeState.isTransitioning) {

        if (!mainContentState.xfadeState.isTransitioning) {

            kotlinx.coroutines.delay(350L)

            isIncomingCanvasRendered = false

        }

    }



    LaunchedEffect(showCanvas, prioritizeSpotifyCanvas) {
        if (!showCanvas || !prioritizeSpotifyCanvas) {
            retainedCanvasUrl = null
            if (isSpotifyCanvasUrl(mainContentState.xfadeState.outgoingCanvasUrlSnapshot)) {
                mainContentState.xfadeState.outgoingCanvasUrlSnapshot = null
            }
            if (isSpotifyCanvasUrl(mainContentState.xfadeState.incomingCanvasUrlSnapshot)) {
                mainContentState.xfadeState.incomingCanvasUrlSnapshot = null
            }
            if (!showCanvas || isSpotifyCanvasUrl(lastRenderedCanvasUrl)) {
                lastRenderedCanvasUrl = null
                isCurrentCanvasRendered = false
                isIncomingCanvasRendered = false
                canvasFrameHolder.frame = null
                canvasFrameHolder.previousFrame = null
            }
        }
    }

    // Gracefully retain outgoing canvas for smooth transition without vanishing or gradient flash

    LaunchedEffect(isCanvasActive, currentCanvasUrl) {

        if (isCanvasActive && isSpotifyCanvas) {

            retainedCanvasUrl = currentCanvasUrl

        } else if (retainedCanvasUrl != null) {

            // Fade out the outgoing canvas smoothly over 350ms

            kotlinx.coroutines.delay(380L)

            if (!isCanvasActive) {

                retainedCanvasUrl = null

            }

        }

    }



    val canvasFadeAlpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (isCanvasActive && isSpotifyCanvas && (isCurrentCanvasRendered || isIncomingCanvasRendered || currentCanvasUrl == lastRenderedCanvasUrl) && (useUnifiedMorphSlots || isPlayerOpenSettled)) 1f else 0f,
        animationSpec = androidx.compose.animation.core.tween(380, easing = androidx.compose.animation.core.FastOutSlowInEasing),
        label = "canvasFadeAlpha"
    )

    val isKineticLyricsStyle = lyricsStyle == LyricsStyleNormalizer.KINETIC
    val isTimelineLyricsStyle = lyricsStyle == LyricsStyleNormalizer.TIMELINE
    val isCollapsingToDock = useUnifiedMorphSlots && morphController?.isCollapsingToDock == true
    LaunchedEffect(isCollapsingToDock) {
        if (isCollapsingToDock && mainContentState.isLyricsOpen) {
            mainContentState.isLyricsOpen = false
        }
    }
    val effectiveLyricsOpen = mainContentState.isLyricsOpen && !isCollapsingToDock
    // System back closes the lyrics first, like the on-screen X, instead of collapsing the whole player.
    androidx.activity.compose.BackHandler(enabled = isPlayerActive && effectiveLyricsOpen) {
        mainContentState.interactionCounter++
        mainContentState.isLyricsOpen = false
    }
    val lyricsAnimProgressState = androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (effectiveLyricsOpen) 1f else 0f,
        animationSpec = when {
            isCollapsingToDock -> androidx.compose.animation.core.tween(durationMillis = 100, easing = FastOutSlowInEasing)
            isReducedMotion -> androidx.compose.animation.core.tween(260)
            isKineticLyricsStyle || isTimelineLyricsStyle -> androidx.compose.animation.core.spring(
                dampingRatio = 0.88f,
                stiffness = 235f,
            )
            else -> androidx.compose.animation.core.spring(dampingRatio = 0.98f, stiffness = 600f)
        },
        label = "lyrics_anim_progress"
    )
    // Dismiss lyrics inside the shrinking pill before it narrows so Lyrics never bleed into the mini-player Pill.
    val lyricsAnimProgressProvider: () -> Float = remember(useUnifiedMorphSlots, morphController) {
        {
            val raw = lyricsAnimProgressState.value
            if (useUnifiedMorphSlots) {
                (raw * phaseProgress(expansionProgressProvider(), 0.78f, 0.96f)).coerceIn(0f, 1f)
            } else {
                raw
            }
        }
    }
    val isLyricsVisible by remember(useUnifiedMorphSlots) {
        androidx.compose.runtime.derivedStateOf {
            effectiveLyricsOpen || (lyricsAnimProgressState.value > 0.005f && (!useUnifiedMorphSlots || expansionProgressProvider() > 0.78f))
        }
    }

    val isCanvasVisuallyActive = (isCanvasActive && isSpotifyCanvas && (isCurrentCanvasRendered || isIncomingCanvasRendered || currentCanvasUrl == lastRenderedCanvasUrl)) ||
        (retainedCanvasUrl != null && canvasFadeAlpha > 0.05f) ||
        (mainContentState.xfadeState.isTransitioning && (isSpotifyCanvasUrl(mainContentState.xfadeState.outgoingCanvasUrlSnapshot) || (isSpotifyCanvasUrl(mainContentState.xfadeState.incomingCanvasUrlSnapshot) && isIncomingCanvasRendered)))



    val isCanvasMode = (isCanvasActive || (retainedCanvasUrl != null && canvasFadeAlpha > 0.05f)) && !mainContentState.isLyricsOpen

    val isCanvasMinimized = isCanvasMode && mainContentState.isControlsHidden

    val isArtworkExpandedShow = !isCanvasMode && mainContentState.isArtworkExpanded && !mainContentState.isLyricsOpen && immersiveModeEnabled

    val isImmersive = if (isCanvasMode) isCanvasMinimized else isArtworkExpandedShow



    // Reset controls to visible when lyrics opens

    LaunchedEffect(mainContentState.isLyricsOpen) {

        if (mainContentState.isLyricsOpen) {

            mainContentState.isControlsHidden = false

            mainContentState.isArtworkExpanded = false

        }

    }



    var pausedMediaIdInFullScreen by remember { mutableStateOf<String?>(null) }

    // Clear stale resume state on every track change; return Immersive -> Normal Mode ONLY for Shatter transitions.
    LaunchedEffect(
        playbackState.currentMediaItem?.mediaId,
        mainContentState.xfadeState.isTransitioning,
        isEngineCrossfading,
        trackTransitionStyle,
        isCanvasMode
    ) {
        pausedMediaIdInFullScreen = null
        if (shouldResetToNormalForTrackTransition(trackTransitionStyle, isCanvasMode)) {
            mainContentState.isControlsHidden = false
            mainContentState.isArtworkExpanded = false
        }
    }

    // Also clear paused tracker immediately whenever the song switches even in non-Shatter modes.
    LaunchedEffect(playbackState.currentMediaItem?.mediaId) {
        pausedMediaIdInFullScreen = null
    }

    // React to play/pause state only when the same settled song is resumed/paused in full screen:
    // prevents buffering on a newly skipped track from snapping right back into Immersive Mode.
    LaunchedEffect(
        playbackState.isPlaying,
        playbackState.isBuffering,
        isCanvasMode,
        mainContentState.isLyricsOpen,
        immersiveModeEnabled
    ) {
        val target = resolveArtworkExpansionOnPlaybackChange(
            isPlaying = playbackState.isPlaying,
            isBuffering = playbackState.isBuffering,
            immersiveModeEnabled = immersiveModeEnabled,
            isCanvasMode = isCanvasMode,
            isLyricsOpen = mainContentState.isLyricsOpen
        ) ?: return@LaunchedEffect

        val curId = playbackState.currentMediaItem?.mediaId
        if (target) {
            val settledInPlayer = !useUnifiedMorphSlots || isPlayerExpandedSettledProvider()
            val isExplicitResumeSameTrack = curId != null && pausedMediaIdInFullScreen == curId
            if (isExplicitResumeSameTrack && settledInPlayer && !mainContentState.xfadeState.isTransitioning && !isEngineCrossfading && !mainContentState.isArtworkSketchActive) {
                pausedMediaIdInFullScreen = null
                mainContentState.isArtworkExpanded = true
            }
        } else {
            pausedMediaIdInFullScreen = curId
            kotlinx.coroutines.delay(ARTWORK_PAUSE_COLLAPSE_DEBOUNCE_MS)
            mainContentState.isArtworkExpanded = false
        }
    }



    // When immersive mode toggle is turned off, immediately collapse artwork expansion

    LaunchedEffect(immersiveModeEnabled) {

        if (!immersiveModeEnabled) {

            mainContentState.isArtworkExpanded = false

        }

    }



    val isAnyOverlayOpen = mainContentState.showPlaylistSheet ||

        mainContentState.showQueueSheet ||

        mainContentState.showMenuSheet ||

        mainContentState.showDownloadSheet ||

        mainContentState.showExtraControls ||

        mainContentState.showAudioPipelineDialog ||

        mainContentState.isLyricsOpen ||

        mainContentState.xfadeState.isTransitioning



    // Unified auto-hide timer:

    // Canvas mode: hides controls to compact pill (5s delay, only when spotifyCanvasAutoHide enabled)

    // Artwork/motion-loop mode: auto-expands card into immersive mode (4s delay) if immersiveModeEnabled

    // Pauses while any popup, sheet, menu, lyrics, or transition is open.

    val autoHideDelayMs = if (isCanvasMode) 5000L else 4000L

    val isMorphVisibleState = remember(morphController, isPlayerActive, useUnifiedMorphSlots) {
        derivedStateOf { if (useUnifiedMorphSlots) morphController?.isVisible == true else isPlayerActive }
    }
    NonInlineBlock {
        val visibleNow = isMorphVisibleState.value
        val settledNow = !useUnifiedMorphSlots || isPlayerExpandedSettledProvider()
        LaunchedEffect(visibleNow) {
            if (!visibleNow) {
                pausedMediaIdInFullScreen = null
                mainContentState.isControlsHidden = false
                mainContentState.isArtworkExpanded = false
                if (mainContentState.isLyricsOpen) {
                    mainContentState.isLyricsOpen = false
                }
                mainContentState.showPlaylistSheet = false
                mainContentState.showQueueSheet = false
                mainContentState.showMenuSheet = false
                mainContentState.showExtraControls = false
                mainContentState.showAudioPipelineDialog = false
            } else if (useUnifiedMorphSlots && !isPlayerExpandedSettledProvider()) {
                // Opening from mini player always lands in normal mode cleanly before auto-hide runs.
                pausedMediaIdInFullScreen = null
                mainContentState.isControlsHidden = false
                mainContentState.isArtworkExpanded = false
            }
        }

        val shouldAutoHide = when {
            !visibleNow -> false
            !settledNow -> false
            mainContentState.isLyricsOpen -> false

            isAnyOverlayOpen -> false

            isEngineCrossfading -> false

            mainContentState.isArtworkSketchActive -> false

            isCanvasMode -> playbackState.isPlaying && spotifyCanvasAutoHide && !mainContentState.isControlsHidden

            else -> !mainContentState.isArtworkExpanded && immersiveModeEnabled

        }

        LaunchedEffect(

            shouldAutoHide,

            mainContentState.interactionCounter,

            playbackState.currentMediaItem?.mediaId

        ) {

            if (!shouldAutoHide) return@LaunchedEffect

            kotlinx.coroutines.delay(autoHideDelayMs)

            if (isCanvasMode) {

                mainContentState.isControlsHidden = true

            } else if (immersiveModeEnabled) {

                mainContentState.isArtworkExpanded = true

            }

        }
    }



    val canvasMinimizeProgress by androidx.compose.animation.core.animateFloatAsState(

        targetValue = if (isCanvasMode && isCanvasMinimized) 1f else 0f,

        animationSpec = androidx.compose.animation.core.tween(

            durationMillis = 420,

            easing = androidx.compose.animation.core.FastOutSlowInEasing

        ),

        label = "canvasMinimizeProgress"

    )

    val cardAnimationSpec = when {
        (isKineticLyricsStyle || isTimelineLyricsStyle) && isLyricsVisible && isReducedMotion ->
            androidx.compose.animation.core.tween<androidx.compose.ui.unit.Dp>(260)
        (isKineticLyricsStyle || isTimelineLyricsStyle) && isLyricsVisible ->
            spring<androidx.compose.ui.unit.Dp>(dampingRatio = 0.88f, stiffness = 235f)
        else -> tween<androidx.compose.ui.unit.Dp>(durationMillis = 260, easing = FastOutSlowInEasing)
    }
    val activeCardAnimationSpec = if (isReducedMotion || (isCanvasVisuallyActive && !isLyricsVisible)) {
        androidx.compose.animation.core.snap()
    } else {
        cardAnimationSpec
    }



    val view = androidx.compose.ui.platform.LocalView.current

    val window = (view.context as? android.app.Activity)?.window



    val shouldHideStatusBar = shouldHideStatusBarUnified(

        isCanvasMode = isCanvasMode,

        isCanvasMinimized = isCanvasMinimized,

        isImmersive = isImmersive,

        isArtworkExpanded = mainContentState.isArtworkExpanded,

        isLyricsOpen = mainContentState.isLyricsOpen,

        immersiveModeEnabled = immersiveModeEnabled

    )



    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current

    val currentShouldHideStatusBar by androidx.compose.runtime.rememberUpdatedState(shouldHideStatusBar)

    val isMorphSettledState = remember(useUnifiedMorphSlots, isPlayerExpandedSettled) {
        derivedStateOf { !useUnifiedMorphSlots || isPlayerExpandedSettledProvider() }
    }
    val isButtonsBlurActiveState = remember(useUnifiedMorphSlots) {
        derivedStateOf { !useUnifiedMorphSlots || expansionProgressProvider() > 0.26f }
    }
    NonInlineBlock {
        val statusBarGate = isMorphSettledState.value
        androidx.compose.runtime.DisposableEffect(window, view, lifecycleOwner, statusBarGate) {
            val insetsController = window?.let { androidx.core.view.WindowInsetsControllerCompat(it, view) }

            fun applyBarState(force: Boolean = false) {
                if (!statusBarGate) return
                com.varun.obsidian.core.utils.StatusBarVisibilityCoordinator.apply(
                    window = window,
                    controller = insetsController,
                    hide = currentShouldHideStatusBar,
                    force = force,
                )
            }

            val focusListener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
                if (hasFocus && statusBarGate) applyBarState(force = true)
            }
            view.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)

            val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && statusBarGate) {
                    applyBarState(force = true)
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)

            onDispose {
                view.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
                lifecycleOwner.lifecycle.removeObserver(observer)
            }
        }

        androidx.compose.runtime.LaunchedEffect(shouldHideStatusBar, statusBarGate, window, view) {
            if (!statusBarGate) return@LaunchedEffect
            val insetsController = window?.let { androidx.core.view.WindowInsetsControllerCompat(it, view) }
            com.varun.obsidian.core.utils.StatusBarVisibilityCoordinator.apply(
                window = window,
                controller = insetsController,
                hide = shouldHideStatusBar,
            )
        }
    }

    

    val lyrics by actionViewModel.lyrics.collectAsStateWithLifecycle()

    val isLyricsLoading by actionViewModel.isLyricsLoading.collectAsStateWithLifecycle()

    val nextLyrics by actionViewModel.nextLyrics.collectAsStateWithLifecycle()



    val currentMediaItem = playbackState.currentMediaItem

    val isRecommended = currentMediaItem?.mediaMetadata?.extras?.getBoolean("isRecommended") == true

    // ATOMIC metadata: title/artist/artwork are derived EXCLUSIVELY from the authoritative

    // NowPlayingState snapshot (published together with currentMediaItem on every media-item

    // transition). No separately-updated async result can mix track A's title with track C's

    // artwork after rapid Next taps — all four fields describe one mediaId by construction.

    val currentTitle = playbackState.nowPlaying.title ?: "No Track"

    val currentArtist = playbackState.nowPlaying.artist ?: "Unknown"

    val artworkUri = playbackState.nowPlaying.artworkUri



    val motionArtUpdates by MotionArtistArtRepository.updates.collectAsState()

    var motionArt by remember(currentArtist, motionArtUpdates) {

        mutableStateOf(MotionArtistArtRepository.cached(currentArtist))

    }

    val motionTrackKey = playbackState.nowPlaying.mediaId?.takeIf { it.isNotBlank() }
        ?: "$currentArtist|$currentTitle"
    var motionArtworkEntry by remember(motionTrackKey) {
        mutableStateOf<Pair<String, String>?>(null)
    }
    var motionLookupDoneKey by remember(motionTrackKey) {
        mutableStateOf<String?>(null)
    }

    LaunchedEffect(motionTrackKey, currentTitle, currentArtist, showCanvas, isCurrentVideo) {
        if (!showCanvas || isCurrentVideo) {
            motionArtworkEntry = null
            motionLookupDoneKey = motionTrackKey
            return@LaunchedEffect
        }
        if (motionArtworkEntry?.first == motionTrackKey) {
            motionLookupDoneKey = motionTrackKey
            return@LaunchedEffect
        }
        if (currentArtist.isNotBlank() && currentArtist != "Unknown" &&
            currentTitle.isNotBlank() && currentTitle != "No Track"
        ) {
            var found: String? = null
            for ((candidateArtist, candidateTitle) in motionArtworkQueryCandidates(currentArtist, currentTitle)) {
                found = MotionArtistArtRepository.motionArtworkFor(candidateArtist, candidateTitle)
                if (found != null) break
            }
            if (found != null) {
                motionArtworkEntry = motionTrackKey to found
            }
        }
        motionLookupDoneKey = motionTrackKey
    }

    LaunchedEffect(currentArtist, motionLookupDoneKey, motionTrackKey, showCanvas, isCurrentVideo) {
        if (currentArtist.isNotBlank() && currentArtist != "Unknown") {
            // Let track-specific Apple Music motion art finish before firing artist hero scrapes on the same pool.
            if (showCanvas && !isCurrentVideo && motionLookupDoneKey != motionTrackKey) {
                kotlinx.coroutines.delay(1500L)
            }
            motionArt = MotionArtistArtRepository.artFor(currentArtist) ?: motionArt
        }
    }

    val resolvedMotionArtworkUrl = motionArtworkEntry
        ?.takeIf { it.first == motionTrackKey }
        ?.second

    val currentMotionLoopUrl = when {

        !showCanvas || isCurrentVideo -> null

        !resolvedMotionArtworkUrl.isNullOrEmpty() -> resolvedMotionArtworkUrl

        motionLookupDoneKey == motionTrackKey && !currentCanvasUrl.isNullOrEmpty() && !isSpotifyCanvasUrl(currentCanvasUrl) -> currentCanvasUrl

        else -> null

    }

    var liveAmbientColors by remember { mutableStateOf<List<Color>?>(null) }
    var liveAmbientSourceKey by remember { mutableStateOf<String?>(null) }
    var lastCanvasAmbientSampleMs by remember { androidx.compose.runtime.mutableLongStateOf(0L) }

    LaunchedEffect(motionTrackKey, isLiveBackgroundEnabled, showCanvas, isCurrentVideo, currentMotionLoopUrl, isCanvasActive) {
        if (!isLiveBackgroundEnabled || !showCanvas || isCurrentVideo ||
            (currentMotionLoopUrl.isNullOrEmpty() && !isCanvasActive) ||
            liveAmbientSourceKey != motionTrackKey
        ) {
            liveAmbientColors = null
            lastCanvasAmbientSampleMs = 0L
        }
    }

    LaunchedEffect(isCanvasActive, retainedCanvasUrl, currentMotionLoopUrl) {
        if (!isCanvasActive && retainedCanvasUrl == null) {
            if (currentMotionLoopUrl.isNullOrEmpty()) {
                canvasFrameHolder.frame = null
                canvasFrameHolder.previousFrame = null
                canvasFrameHolder.frameSourceUrl = null
            } else if (canvasFrameHolder.frameSourceUrl != currentMotionLoopUrl) {
                canvasFrameHolder.frame = null
                canvasFrameHolder.previousFrame = null
            }
        }
    }



    // Next track info for crossfade pre-fetching and transition

    val nextMediaItem = remember(playbackState.queueItems, playbackState.currentIndex) {

        val items = playbackState.queueItems

        val idx = playbackState.currentIndex

        if (idx in 0 until items.lastIndex) items[idx + 1] else null

    }

    val nextTitle = nextMediaItem?.mediaMetadata?.title?.toString()

    val nextArtist = nextMediaItem?.mediaMetadata?.artist?.toString()

    val nextArtworkUri = nextMediaItem?.mediaMetadata?.artworkUri?.toString()



    val crossfadeEnabled = actionViewModel.userPreferencesManager.crossfadeEnabled || actionViewModel.userPreferencesManager.automixEnabled

    val crossfadeTransitionsEnabled = actionViewModel.userPreferencesManager.crossfadeTransitionsEnabled

    val crossfadeDurationSec = actionViewModel.userPreferencesManager.crossfadeDuration

    val crossfadeDurationMs = crossfadeDurationSec * 1000L

    // Pre-transition trigger (Shatter only): return Immersive -> Normal Mode before natural song end / crossfade starts.
    LaunchedEffect(
        trackTransitionStyle,
        isCanvasMode,
        isImmersive,
        mainContentState.isArtworkExpanded,
        playbackState.currentMediaItem?.mediaId,
        playbackState.duration,
        playbackState.isPlaying,
        crossfadeEnabled,
        crossfadeDurationMs
    ) {
        if (!shouldResetToNormalForTrackTransition(trackTransitionStyle, isCanvasMode)) return@LaunchedEffect
        if (!(mainContentState.isArtworkExpanded || isImmersive || mainContentState.isControlsHidden)) return@LaunchedEffect
        if (!playbackState.isPlaying || playbackState.duration <= 0L) return@LaunchedEffect
        val leadMs = computeShatterPreTransitionLeadMs(crossfadeEnabled, crossfadeDurationMs)
        currentPositionFlow.collect { posMs ->
            val remainingMs = playbackState.duration - posMs
            if (remainingMs in 1L..leadMs) {
                mainContentState.isControlsHidden = false
                mainContentState.isArtworkExpanded = false
            }
        }
    }



    val duration = playbackState.duration



    // ONLY use audio engine crossfade state when visual transitions are enabled

    val isVisualTransitionActive = isEngineCrossfading && crossfadeEnabled && crossfadeTransitionsEnabled

    val isCrossfadingNow = isVisualTransitionActive

    val rawProgress = if (isVisualTransitionActive) crossfadeLiveState.progress else 0f



    // Dedicated position flows for Slot 0 and Slot 1 (Ping-Pong double buffer)

    // Ensures zero parameter swapping on SyncedLyricsView, zero clock discontinuities,

    // and seamless audio playback handoff across crossfades and track changes.



    val isTranslated by actionViewModel.isTranslated.collectAsStateWithLifecycle()



    LaunchedEffect(lyrics, isTranslated, mainContentState.activeLyricsSlot, mainContentState.xfadeState.isTransitioning) {

        if (!mainContentState.xfadeState.isTransitioning) {

            val targetLyrics = if (isTranslated) {

                val targetLang = actionViewModel.userPreferencesManager.translationLanguage.ifBlank {

                    java.util.Locale.getDefault().language.ifBlank { "en" }

                }

                actionViewModel.getTranslatedLyrics(currentMediaItem?.mediaId, targetLang) ?: lyrics

            } else {

                lyrics

            }

            if (mainContentState.activeLyricsSlot == 0) {

                mainContentState.slot0Lyrics = targetLyrics

            } else {

                mainContentState.slot1Lyrics = targetLyrics

            }

        }

    }



    LaunchedEffect(currentTitle, currentArtist) {

        if (currentTitle != "No Track" && !mainContentState.xfadeState.isTransitioning) {

            val cached = actionViewModel.getCachedLyrics(currentMediaItem?.mediaId, currentTitle, currentArtist)

            val vmHasCurrentLyrics = actionViewModel.lyricsState.value.title?.trim()?.equals(currentTitle.trim(), ignoreCase = true) == true &&

                actionViewModel.lyricsState.value.lines.isNotEmpty()

            val lyricsToDisplay = cached ?: if (vmHasCurrentLyrics) actionViewModel.lyricsState.value.lines else null

            if (lyricsToDisplay != null) {

                if (mainContentState.activeLyricsSlot == 0) {

                    mainContentState.slot0Lyrics = lyricsToDisplay

                } else {

                    mainContentState.slot1Lyrics = lyricsToDisplay

                }

            } else {

                if (mainContentState.activeLyricsSlot == 0) {

                    mainContentState.slot0Lyrics = emptyList()

                } else {

                    mainContentState.slot1Lyrics = emptyList()

                }

            }

            if (mainContentState.activeLyricsSlot == 0) {

                mainContentState.slot0PositionFlow.value = 0L

            } else {

                mainContentState.slot1PositionFlow.value = 0L

            }

        }

    }



    val transitionProgress by animateFloatAsState(

        targetValue = mainContentState.transitionProgressTarget,

        animationSpec = spring(dampingRatio = 0.9f, stiffness = 150f), // Premium fluid spring, eliminates audio tick stutter completely while remaining responsive

        label = "transition_progress_smooth"

    )



    LaunchedEffect(currentTitle, currentArtist, currentMediaItem?.mediaId) {

        if (currentTitle.isNotEmpty() && currentTitle == mainContentState.xfadeState.lastSettledTitle) {

            mainContentState.xfadeState.lastSettledTitle = ""

        } else if (currentMediaItem?.mediaId != null && currentMediaItem.mediaId != mainContentState.xfadeState.incomingTrackIdSnapshot) {

            mainContentState.xfadeState.lastSettledTitle = ""

        }

        if (currentArtist.isNotEmpty() && currentArtist == mainContentState.xfadeState.lastSettledArtist) {

            mainContentState.xfadeState.lastSettledArtist = ""

        } else if (currentMediaItem?.mediaId != null && currentMediaItem.mediaId != mainContentState.xfadeState.incomingTrackIdSnapshot) {

            mainContentState.xfadeState.lastSettledArtist = ""

        }

    }



    // Continuously stream audio clock positions to the appropriate slot:

    LaunchedEffect(mainContentState.activeLyricsSlot, mainContentState.xfadeState.isTransitioning) {

        currentPositionFlow.collect { rawPos ->

            val currentPos = rawPos.coerceAtLeast(0L)

            if (mainContentState.xfadeState.isTransitioning) {

                val outPos = crossfadeLiveState.outgoingPositionMs.coerceAtLeast(0L)

                if (mainContentState.activeLyricsSlot == 0) {

                    mainContentState.slot0PositionFlow.value = if (outPos > 0L) outPos else currentPos

                } else {

                    mainContentState.slot1PositionFlow.value = if (outPos > 0L) outPos else currentPos

                }

            } else {

                if (mainContentState.activeLyricsSlot == 0) {

                    mainContentState.slot0PositionFlow.value = currentPos

                } else {

                    mainContentState.slot1PositionFlow.value = currentPos

                }

            }

        }

    }



    LaunchedEffect(mainContentState.activeLyricsSlot, mainContentState.xfadeState.isTransitioning, crossfadeLiveState.incomingPositionMs, crossfadeLiveState.outgoingPositionMs) {

        if (mainContentState.xfadeState.isTransitioning) {

            val incPos = crossfadeLiveState.incomingPositionMs.coerceAtLeast(0L)

            val outPos = crossfadeLiveState.outgoingPositionMs.coerceAtLeast(0L)

            if (mainContentState.activeLyricsSlot == 0) {

                if (outPos > 0L) mainContentState.slot0PositionFlow.value = outPos

                mainContentState.slot1PositionFlow.value = incPos

            } else {

                if (outPos > 0L) mainContentState.slot1PositionFlow.value = outPos

                mainContentState.slot0PositionFlow.value = incPos

            }

        }

    }



    // Single cohesive Crossfade Transition Manager:

    // Guarantees zero race conditions, zero premature resets, zero flashing of Song 3, and perfect role swap settlement.

    LaunchedEffect(isCrossfadingNow, rawProgress, currentMediaItem?.mediaId) {

        if (isCrossfadingNow) {

            val outId = crossfadeLiveState.outgoingTrackId ?: currentMediaItem?.mediaId

            val inId = crossfadeLiveState.incomingTrackId ?: nextMediaItem?.mediaId



            // RAPID-NEXT GATE: a transition snapshot is only valid while its outgoing track

            // is still the one captured. If another Next landed mid-fade (engine now reports

            // a different outgoing track), the stale snapshot must never be displayed —

            // reset it and capture the fresh transition below in the same pass.

            if (mainContentState.xfadeState.outgoingTrackIdSnapshot != null && outId != null && outId != mainContentState.xfadeState.outgoingTrackIdSnapshot) {

                mainContentState.xfadeState.reset()

                mainContentState.transitionProgressTarget = 0f

            }



            if (!mainContentState.xfadeState.isTransitioning) {

                mainContentState.xfadeState.isTransitioning = true

                if (mainContentState.activeLyricsSlot == 0) {

                    mainContentState.slot1PositionFlow.value = 0L

                } else {

                    mainContentState.slot0PositionFlow.value = 0L

                }

                mainContentState.xfadeState.outgoingTrackIdSnapshot = outId

                mainContentState.xfadeState.outgoingArtworkSnapshot = crossfadeLiveState.outgoingArtworkUri ?: artworkUri

                mainContentState.xfadeState.outgoingTitleSnapshot = crossfadeLiveState.outgoingTitle ?: currentTitle

                mainContentState.xfadeState.outgoingArtistSnapshot = crossfadeLiveState.outgoingArtist ?: currentArtist

                mainContentState.xfadeState.outgoingLyricsSnapshot = if (lyrics.isNotEmpty()) lyrics else mainContentState.xfadeState.outgoingLyricsSnapshot

                mainContentState.xfadeState.outgoingCanvasUrlSnapshot = currentCanvasUrl

                mainContentState.xfadeState.outgoingMotionLoopUrlSnapshot = currentMotionLoopUrl



                mainContentState.xfadeState.incomingTrackIdSnapshot = inId

                val isNextTarget = (nextMediaItem?.mediaId == inId)

                mainContentState.xfadeState.incomingArtworkSnapshot = crossfadeLiveState.incomingArtworkUri ?: (if (isNextTarget) nextArtworkUri else null)

                mainContentState.xfadeState.incomingTitleSnapshot = crossfadeLiveState.incomingTitle ?: (if (isNextTarget) nextTitle else null)

                mainContentState.xfadeState.incomingArtistSnapshot = crossfadeLiveState.incomingArtist ?: (if (isNextTarget) nextArtist else null)

                val sanitizedNextCanvas = com.varun.obsidian.core.data.repository.SpotifyRepository.filterEffectiveCanvasUrl(
                    url = if (isNextTarget) playbackState.nextCanvasUrl else null,
                    showCanvas = showCanvas,
                    prioritizeSpotifyCanvas = prioritizeSpotifyCanvas,
                )

                val (inCanvas, inLoop) = classifyIncomingVisualUrls(

                    nextRawCanvas = sanitizedNextCanvas,

                    nextArtist = if (isNextTarget) nextArtist else null,

                    cachedArtistVideoUrl = if (isNextTarget && !nextArtist.isNullOrBlank()) MotionArtistArtRepository.cached(nextArtist)?.videoUrl else null

                )

                mainContentState.xfadeState.incomingCanvasUrlSnapshot = inCanvas

                mainContentState.xfadeState.incomingMotionLoopUrlSnapshot = inLoop



                val targetTitle = mainContentState.xfadeState.incomingTitleSnapshot ?: (if (isNextTarget) nextTitle else "") ?: ""

                val targetArtist = mainContentState.xfadeState.incomingArtistSnapshot ?: (if (isNextTarget) nextArtist else "") ?: ""

                val cached = actionViewModel.getCachedLyrics(mainContentState.xfadeState.incomingTrackIdSnapshot, targetTitle, targetArtist)

                mainContentState.xfadeState.incomingLyricsSnapshot = if (!cached.isNullOrEmpty()) cached else (if (isNextTarget) nextLyrics else emptyList())

                val inc = mainContentState.xfadeState.incomingLyricsSnapshot

                if (inc.isNotEmpty()) {

                    if (mainContentState.activeLyricsSlot == 0) {

                        mainContentState.slot1PositionFlow.value = 0L

                        mainContentState.slot1Lyrics = inc

                    } else {

                        mainContentState.slot0PositionFlow.value = 0L

                        mainContentState.slot0Lyrics = inc

                    }

                }

                mainContentState.transitionProgressTarget = rawProgress

            } else {

                // Crossfade actively progressing

                mainContentState.transitionProgressTarget = rawProgress

                val isNextTarget = (nextMediaItem?.mediaId == mainContentState.xfadeState.incomingTrackIdSnapshot)

                val nextRawCanvas = com.varun.obsidian.core.data.repository.SpotifyRepository.filterEffectiveCanvasUrl(
                    url = if (isNextTarget) playbackState.nextCanvasUrl else null,
                    showCanvas = showCanvas,
                    prioritizeSpotifyCanvas = prioritizeSpotifyCanvas,
                )

                val nextIsSpotify = !nextRawCanvas.isNullOrEmpty() && isSpotifyCanvasUrl(nextRawCanvas)

                if (mainContentState.xfadeState.incomingLyricsSnapshot.isEmpty()) {

                    val targetTitle = mainContentState.xfadeState.incomingTitleSnapshot ?: (if (isNextTarget) nextTitle else "") ?: ""

                    val targetArtist = mainContentState.xfadeState.incomingArtistSnapshot ?: (if (isNextTarget) nextArtist else "") ?: ""

                    val cached = actionViewModel.getCachedLyrics(mainContentState.xfadeState.incomingTrackIdSnapshot, targetTitle, targetArtist)

                    if (!cached.isNullOrEmpty()) {

                        mainContentState.xfadeState.incomingLyricsSnapshot = cached

                    } else if (isNextTarget && nextLyrics.isNotEmpty()) {

                        mainContentState.xfadeState.incomingLyricsSnapshot = nextLyrics

                    }

                    val inc = mainContentState.xfadeState.incomingLyricsSnapshot

                    if (inc.isNotEmpty()) {

                        if (mainContentState.activeLyricsSlot == 0) {

                            mainContentState.slot1PositionFlow.value = 0L

                            mainContentState.slot1Lyrics = inc

                        } else {

                            mainContentState.slot0PositionFlow.value = 0L

                            mainContentState.slot0Lyrics = inc

                        }

                    }

                }

                if (mainContentState.xfadeState.incomingArtworkSnapshot.isNullOrEmpty()) {

                    val art = crossfadeLiveState.incomingArtworkUri ?: (if (isNextTarget) nextArtworkUri else null)

                    if (!art.isNullOrEmpty()) {

                        mainContentState.xfadeState.incomingArtworkSnapshot = art

                    }

                }

                if (mainContentState.xfadeState.incomingCanvasUrlSnapshot.isNullOrEmpty() && isNextTarget && nextIsSpotify) {

                    mainContentState.xfadeState.incomingCanvasUrlSnapshot = nextRawCanvas

                }

                if (!nextIsSpotify && mainContentState.xfadeState.incomingMotionLoopUrlSnapshot.isNullOrEmpty() && isNextTarget && !nextArtist.isNullOrBlank()) {

                    val loop = MotionArtistArtRepository.cached(nextArtist)?.videoUrl

                    if (!loop.isNullOrEmpty()) {

                        mainContentState.xfadeState.incomingMotionLoopUrlSnapshot = loop

                    }

                }

            }

        } else {

            // Audio crossfade is not active

            if (mainContentState.xfadeState.isTransitioning) {

                // If crossfade was explicitly cancelled/reset (incomingTrackId is null or progress is 0),

                // or if the current media item has already jumped to an entirely different track (e.g. Previous clicked):

                val isCancelledOrAborted = (crossfadeLiveState.incomingTrackId == null && !crossfadeLiveState.isCrossfading) ||

                        (currentMediaItem?.mediaId != null &&

                         currentMediaItem.mediaId != mainContentState.xfadeState.incomingTrackIdSnapshot &&

                         currentMediaItem.mediaId != mainContentState.xfadeState.outgoingTrackIdSnapshot)



                if (isCancelledOrAborted) {

                    mainContentState.xfadeState.reset()

                    mainContentState.transitionProgressTarget = 0f

                    actionViewModel.clearNextLyrics()

                } else {

                    // Lock incoming song in full view (progress 1.0) while player state syncs

                    mainContentState.transitionProgressTarget = 1f



                    // Wait for MediaController to catch up to the incoming track over IPC before handing off

                    var waitedMs = 0

                    while (currentMediaItem?.mediaId != mainContentState.xfadeState.incomingTrackIdSnapshot && waitedMs < 1_200) {

                        if (currentMediaItem?.mediaId != null &&

                            currentMediaItem?.mediaId != mainContentState.xfadeState.outgoingTrackIdSnapshot &&

                            currentMediaItem?.mediaId != mainContentState.xfadeState.incomingTrackIdSnapshot) {

                            break

                        }

                        delay(40)

                        waitedMs += 40

                    }

                    if (mainContentState.xfadeState.isTransitioning) {

                        if (currentMediaItem?.mediaId == mainContentState.xfadeState.incomingTrackIdSnapshot) {

                            val targetTitle = mainContentState.xfadeState.incomingTitleSnapshot ?: currentTitle

                            val targetArtist = mainContentState.xfadeState.incomingArtistSnapshot ?: currentArtist

                            if (currentTitle != targetTitle) {

                                mainContentState.xfadeState.lastSettledTitle = targetTitle

                            } else {

                                mainContentState.xfadeState.lastSettledTitle = ""

                            }

                            if (currentArtist != targetArtist) {

                                mainContentState.xfadeState.lastSettledArtist = targetArtist

                            } else {

                                mainContentState.xfadeState.lastSettledArtist = ""

                            }

                            if (mainContentState.xfadeState.incomingLyricsSnapshot.isNotEmpty()) {

                                actionViewModel.promoteNextLyrics(

                                    mainContentState.xfadeState.incomingTrackIdSnapshot,

                                    targetTitle,

                                    targetArtist,

                                    mainContentState.xfadeState.incomingLyricsSnapshot

                                )

                            }

                            val cachedForTarget = actionViewModel.getCachedLyrics(mainContentState.xfadeState.incomingTrackIdSnapshot, targetTitle, targetArtist) ?: emptyList()

                            val inc = if (mainContentState.xfadeState.incomingLyricsSnapshot.isNotEmpty()) mainContentState.xfadeState.incomingLyricsSnapshot else cachedForTarget

                            if (inc.isNotEmpty()) {

                                if (mainContentState.activeLyricsSlot == 0) mainContentState.slot1Lyrics = inc else mainContentState.slot0Lyrics = inc

                            }

                            val targetSlot = 1 - mainContentState.activeLyricsSlot

                            val handoffPos = if (targetSlot == 1) mainContentState.slot1PositionFlow.value else mainContentState.slot0PositionFlow.value

                            if (handoffPos > 0L) {

                                actionViewModel.updatePositionSilently(handoffPos)

                            }



                            val newActiveSlot = targetSlot

                            mainContentState.activeLyricsSlot = newActiveSlot

                            // Wipe the inactive slot completely so old or upcoming song lyrics never flash

                            if (newActiveSlot == 0) {

                                mainContentState.slot1Lyrics = emptyList()

                                mainContentState.slot1PositionFlow.value = 0L

                            } else {

                                mainContentState.slot0Lyrics = emptyList()

                                mainContentState.slot0PositionFlow.value = 0L

                            }

                            val incomingCanvas = mainContentState.xfadeState.incomingCanvasUrlSnapshot
                            if (!incomingCanvas.isNullOrEmpty() && isIncomingCanvasRendered) {
                                isCurrentCanvasRendered = true
                                lastRenderedCanvasUrl = incomingCanvas
                            }

                            mainContentState.xfadeState.reset()

                            mainContentState.transitionProgressTarget = 0f

                            actionViewModel.clearNextLyrics()

                        } else {

                            mainContentState.xfadeState.reset()

                            mainContentState.transitionProgressTarget = 0f

                            actionViewModel.clearNextLyrics()

                        }

                    }

                }

            }

        }

    }



    // Pre-fetch next lyrics when queue has a next track, ONLY after active transition has completely settled

    LaunchedEffect(nextTitle, nextArtist, crossfadeEnabled, mainContentState.xfadeState.isTransitioning) {

        if (!mainContentState.xfadeState.isTransitioning && !nextTitle.isNullOrBlank() && !nextArtist.isNullOrBlank() && crossfadeEnabled) {

            actionViewModel.fetchNextLyrics(nextMediaItem?.mediaId, nextTitle, nextArtist)

        }

    }



    LaunchedEffect(

        currentMediaItem?.mediaId,

        currentTitle,

        currentArtist,

        playbackState.duration,

        syncedLyrics,

        prioritizeSyllableSync,

        lyricsSources,

        lyricsSourceOrder

    ) {

        if (currentTitle != "No Track") {

            // Re-runs whenever track changes OR whenever the user adjusts any lyrics settings

            actionViewModel.fetchLyrics(

                currentMediaItem?.mediaId,

                currentTitle,

                currentArtist,

                playbackState.duration,

                force = false

            )

        }

    }



    val screenWidth = LocalConfiguration.current.screenWidthDp.dp

    val screenHeight = LocalConfiguration.current.screenHeightDp.dp

    val isLandscape = screenWidth > screenHeight

    val layoutDirection = LocalLayoutDirection.current

    val horizontalSafePadding = WindowInsets.displayCutout.union(WindowInsets.navigationBars).asPaddingValues()

    val safeStartInset = if (isLandscape) horizontalSafePadding.calculateStartPadding(layoutDirection) else 0.dp

    val safeEndInset = if (isLandscape) horizontalSafePadding.calculateEndPadding(layoutDirection) else 0.dp

    val safeHorizWidth = (screenWidth - safeStartInset - safeEndInset).coerceAtLeast(240.dp)



    // Dynamic artwork size to ensure it looks good and square-ish on all displays

    val maxArtworkSize = (screenWidth - 56.dp).coerceAtMost(500.dp).coerceAtLeast(320.dp)



    // Dynamic top padding to vertically center the artwork in the available space above controls

    val dynamicTopPadding = ((screenHeight - maxArtworkSize - 312.dp) / 2).coerceAtLeast(70.dp)



    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val statusBarTop = WindowInsets.statusBars.union(WindowInsets.displayCutout).asPaddingValues().calculateTopPadding()

    val kineticHeroDiscGeo = remember(screenWidth, screenHeight, statusBarTop, navBarBottom, safeStartInset, safeEndInset) {

        resolveKineticDiscGeometry(

            screenWidthDp = screenWidth,

            screenHeightDp = screenHeight,

            statusTopDp = statusBarTop,

            navBottomDp = navBarBottom,

            safeStartDp = safeStartInset,

            safeEndDp = safeEndInset,

        )

    }

    val useKineticHeroMorphTarget = mainContentState.isLyricsOpen && isKineticLyricsStyle
    val useTimelineBackdropMorphTarget = mainContentState.isLyricsOpen && isTimelineLyricsStyle

    val kineticDiscRadius = kineticHeroDiscGeo.diameterDp / 2f

    val kineticDiscStartPad = (kineticHeroDiscGeo.centerXDp - kineticDiscRadius).coerceAtLeast(0.dp)

    val kineticDiscEndPad = (screenWidth - (kineticHeroDiscGeo.centerXDp + kineticDiscRadius)).coerceAtLeast(0.dp)

    val kineticDiscTopPad = (kineticHeroDiscGeo.centerYDp - kineticDiscRadius).coerceAtLeast(0.dp)



    // Dynamic adaptive immersive dimensions:

    // Expands to the top edge-to-edge header style, adaptively reaching all the way down to

    // meet the music title controls with zero dead zone across any screen height or aspect ratio.

    val controlsTopDp = (screenHeight - navBarBottom - 332.dp).coerceAtLeast(320.dp)

    val immersiveArtworkHeight = (controlsTopDp + 36.dp).coerceAtLeast(maxArtworkSize)



    // Landscape Left-Pane square artwork geometry (leaves right 55% for controls)

    val landscapeTopBarClearance = 56.dp

    val landscapeLeftPaneWidth = (safeHorizWidth * 0.45f).coerceAtLeast(180.dp)

    val landscapeArtSize = minOf(

        (screenHeight - navBarBottom - landscapeTopBarClearance - 24.dp).coerceAtLeast(150.dp),

        (landscapeLeftPaneWidth - 32.dp).coerceAtLeast(150.dp),

        420.dp

    )

    val landscapeArtStartPad = safeStartInset + ((landscapeLeftPaneWidth - landscapeArtSize) / 2f).coerceAtLeast(12.dp)

    val landscapeArtEndPad = (screenWidth - landscapeArtStartPad - landscapeArtSize).coerceAtLeast(0.dp)

    val landscapeArtTopPad = ((screenHeight + landscapeTopBarClearance - navBarBottom - landscapeArtSize) / 2f).coerceAtLeast(landscapeTopBarClearance)



    val isExpandedShow = (mainContentState.isArtworkExpanded || isImmersive) && !isCanvasMode && !mainContentState.isLyricsOpen



    val artworkHeight by animateDpAsState(

        targetValue = when {

            useKineticHeroMorphTarget -> kineticHeroDiscGeo.diameterDp

            useTimelineBackdropMorphTarget -> screenHeight

            mainContentState.isLyricsOpen -> if (isLandscape) 52.dp else 72.dp

            isExpandedShow -> if (isLandscape) screenHeight else immersiveArtworkHeight

            isLandscape -> landscapeArtSize

            else -> maxArtworkSize

        },

        animationSpec = activeCardAnimationSpec,

        label = "artwork_height"

    )

    val artworkWidth by animateDpAsState(

        targetValue = when {

            useKineticHeroMorphTarget -> kineticHeroDiscGeo.diameterDp

            useTimelineBackdropMorphTarget -> screenWidth

            mainContentState.isLyricsOpen -> if (isLandscape) 52.dp else 72.dp

            else -> screenWidth

        },

        animationSpec = activeCardAnimationSpec,

        label = "artwork_width"

    )

    val artworkPaddingStart by animateDpAsState(

        targetValue = when {

            useKineticHeroMorphTarget -> kineticDiscStartPad

            useTimelineBackdropMorphTarget -> 0.dp

            mainContentState.isLyricsOpen || isExpandedShow -> 0.dp

            isLandscape -> landscapeArtStartPad

            else -> ((screenWidth - maxArtworkSize) / 2)

        },

        animationSpec = activeCardAnimationSpec,

        label = "artwork_padding_start"

    )

    val artworkPaddingEnd by animateDpAsState(

        targetValue = when {

            useKineticHeroMorphTarget -> kineticDiscEndPad

            useTimelineBackdropMorphTarget -> 0.dp

            mainContentState.isLyricsOpen -> if (isLandscape) (safeEndInset + 16.dp) else 28.dp // Same inset as the header buttons

            isExpandedShow -> 0.dp

            isLandscape -> landscapeArtEndPad

            else -> ((screenWidth - maxArtworkSize) / 2)

        },

        animationSpec = activeCardAnimationSpec,

        label = "artwork_padding_end"

    )

    val topPadding by animateDpAsState(

        targetValue = when {

            useKineticHeroMorphTarget -> kineticDiscTopPad

            useTimelineBackdropMorphTarget -> 0.dp

            mainContentState.isLyricsOpen -> if (isLandscape) 12.dp else 56.dp

            isExpandedShow -> 0.dp

            isLandscape -> landscapeArtTopPad

            else -> dynamicTopPadding

        },

        animationSpec = activeCardAnimationSpec,

        label = "top_padding"

    )

    val artworkRadius by animateDpAsState(

        targetValue = when {

            useKineticHeroMorphTarget -> kineticDiscRadius

            useTimelineBackdropMorphTarget -> 0.dp

            mainContentState.isLyricsOpen -> 8.dp

            isExpandedShow -> 0.dp

            isLandscape -> 24.dp

            else -> 32.dp

        },

        animationSpec = activeCardAnimationSpec,

        label = "artwork_radius"

    )



    val borderAlpha by animateFloatAsState(

        targetValue = if (isExpandedShow || mainContentState.isLyricsOpen) 0f else 1f,

        animationSpec = tween(400, easing = FastOutSlowInEasing),

        label = "border_alpha"

    )



    val topHeaderAlpha by animateFloatAsState(

        targetValue = if (isImmersive) 0f else 1f,

        animationSpec = tween(durationMillis = 240, delayMillis = if (isImmersive) 180 else 0, easing = FastOutSlowInEasing),

        label = "top_header_alpha"

    )



    // Controls entry animation – already settled when unified morph drives position
    var controlsVisible by remember(useUnifiedMorphSlots) { mutableStateOf(useUnifiedMorphSlots) }

    val controlsOffsetY by animateFloatAsState(

        targetValue = if (controlsVisible) 0f else 28f,

        animationSpec = spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMediumLow),

        label = "controls_entry"

    )

    val controlsAlpha by animateFloatAsState(

        targetValue = if (controlsVisible) 1f else 0f,

        animationSpec = tween(durationMillis = 380, delayMillis = 80, easing = FastOutSlowInEasing),

        label = "controls_alpha"

    )



    // Removed entryBlur to prevent heavy GPU recalculations during shared transition



    LaunchedEffect(Unit) {

        controlsVisible = true

    }



    val densityForDrag = LocalDensity.current
    val screenHeightPxForDrag = with(densityForDrag) { screenHeight.toPx() }
    val dragTravelPx = computeComfortableDragTravelPx(
        screenHeightPx = screenHeightPxForDrag,
        density = densityForDrag.density,
        isLandscape = isLandscape
    )
    val playerRootCoordsHolder = remember { object { var value: LayoutCoordinates? = null } }

    SideEffect {
        deckState?.let { ds ->
            ds.lyricsAnimProgressProvider = lyricsAnimProgressProvider
            ds.canvasMinimizeProgressProvider = { canvasMinimizeProgress }
            ds.isLyricsOpen = mainContentState.isLyricsOpen
            ds.isCanvasMode = isCanvasMode
            ds.isAnyModalSheetOpen = mainContentState.showPlaylistSheet ||
                mainContentState.showQueueSheet ||
                mainContentState.showMenuSheet ||
                mainContentState.showAudioPipelineDialog
        }
    }

    CompositionLocalProvider(
        LocalHazeState provides localHazeState,
        LocalCanvasLiveHazeTick provides canvasFrameHolder.frameTickState,
        LocalPlayerMorphSettled provides isMorphSettledState,
        LocalPlayerButtonsBlurActive provides isButtonsBlurActiveState,
    ) {
        val topControlsImmersive = isImmersive && !mainContentState.isLyricsOpen
        val topControlsAlpha = when {
            mainContentState.isLyricsOpen -> 1f
            isCanvasMode -> (1f - canvasMinimizeProgress).coerceIn(0f, 1f)
            else -> topHeaderAlpha
        }
        val effectiveTopOffsetY = if (isCanvasMode && !mainContentState.isLyricsOpen) (-16.dp * canvasMinimizeProgress) else 0.dp
        val collapseViewportReady by remember(useUnifiedMorphSlots, morphController) {
            derivedStateOf {
                !useUnifiedMorphSlots || (
                    expansionProgressProvider() >= 0.94f &&
                        morphController?.isDragging != true &&
                        morphController?.isCollapsingToDock != true
                    )
            }
        }
        val collapseModalOpen = mainContentState.showPlaylistSheet ||
            mainContentState.showQueueSheet || mainContentState.showMenuSheet ||
            mainContentState.showDownloadSheet || mainContentState.showAudioPipelineDialog
        val action = resolvePlayerCollapseAction(
            active = isPlayerActive,
            viewportReady = collapseViewportReady,
            modalOpen = collapseModalOpen,
            lyricsOpen = mainContentState.isLyricsOpen,
            immersive = topControlsImmersive,
        )
        // A fading arrow is drawn during the original header transition, but cannot
        // receive pointers or be focused until the mode actually permits interaction.
        // Keep the top header (arrow down + heart) visible and un-dimmed above modal scrims
        // while staying below popup cards so tall sheets (like Queue) never overlap it.
        val collapseWithinVisualMorph by remember(useUnifiedMorphSlots) {
            derivedStateOf { !useUnifiedMorphSlots || expansionProgressProvider() > 0.30f }
        }
        val headerVisible = isPlayerActive && collapseWithinVisualMorph &&
            (action != PlayerCollapseAction.Hidden || topControlsAlpha > 0.01f)
        val latestHeaderState by rememberUpdatedState(
            PlayerHeaderRenderState(
                visible = headerVisible,
                lyricsOpen = mainContentState.isLyricsOpen,
                collapseInteractive = action != PlayerCollapseAction.Hidden,
                likeEnabled = action == PlayerCollapseAction.Collapse,
                track = SearchResult(
                    videoId = currentMediaItem?.mediaId ?: "",
                    title = currentTitle,
                    uploader = currentArtist,
                    thumbnailUrl = artworkUri ?: ""
                ),
                topControlsAlpha = topControlsAlpha,
                effectiveTopOffsetY = effectiveTopOffsetY,
                isLandscape = isLandscape,
                useUnifiedMorphSlots = useUnifiedMorphSlots,
                hazeState = localHazeState,
                onCollapseClick = {
                    mainContentState.interactionCounter++
                    if (mainContentState.isLyricsOpen) {
                        mainContentState.isLyricsOpen = false
                    } else if (morphController?.isCollapsingToDock != true) {
                        onBack()
                    }
                },
                onLikeClick = { mainContentState.interactionCounter++ },
                expansionProgressProvider = expansionProgressProvider,
            )
        )
        val headerContent = remember {
            androidx.compose.runtime.movableContentOf {
                val hs = latestHeaderState
                if (hs.visible) {
                    Box(Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .animatedStatusBarsPadding()
                                .landscapeSafeHorizontalPadding()
                                .padding(horizontal = if (hs.isLandscape) 20.dp else 28.dp)
                                .height(if (hs.isLandscape) 56.dp else 72.dp)
                                .graphicsLayer {
                                    val topReveal = if (hs.useUnifiedMorphSlots) {
                                        FluidMorphCurve.transform(phaseProgress(hs.expansionProgressProvider(), 0.30f, 0.86f))
                                    } else 1f
                                    alpha = hs.topControlsAlpha * topReveal
                                    translationY = hs.effectiveTopOffsetY.toPx() + if (hs.useUnifiedMorphSlots) 18.dp.toPx() * (1f - topReveal) else 0f
                                },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PlayerCollapseButton(
                                lyricsOpen = hs.lyricsOpen,
                                interactive = hs.collapseInteractive,
                                hazeState = hs.hazeState,
                                onClick = hs.onCollapseClick,
                            )

                            val likeAlpha by animateFloatAsState(
                                targetValue = if (hs.lyricsOpen) 0f else 1f,
                                animationSpec = tween(200),
                                label = "like_button_alpha",
                            )
                            if (likeAlpha > 0.01f) {
                                LikeButton(
                                    track = hs.track,
                                    modifier = Modifier.graphicsLayer { alpha = likeAlpha },
                                    iconSize = 20.dp,
                                    unlikedColor = Color.White,
                                    likedColor = Color.White,
                                    hazeState = hs.hazeState,
                                    enabled = hs.likeEnabled,
                                    onClick = hs.onLikeClick,
                                    usePlayerHeaderShell = true,
                                )
                            }
                        }
                    }
                }
            }
        }
        var playlistScrimAlpha by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
        var menuScrimAlpha by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
        var queueScrimAlpha by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
        val popupScrimAlpha by remember {
            derivedStateOf { maxOf(playlistScrimAlpha, menuScrimAlpha, queueScrimAlpha) }
        }

        with(sharedTransitionScope) {

        // The collapse hit target is a sibling of this drag surface, never its descendant.
        Box(Modifier.fillMaxSize().onGloballyPositioned { playerRootCoordsHolder.value = it }) {
        Box(

            modifier = Modifier

                .fillMaxSize()
                .pointerInput(morphController, dragTravelPx, mainContentState.isLyricsOpen) {
                    if (mainContentState.isLyricsOpen) return@pointerInput
                    val velocityTracker = androidx.compose.ui.input.pointer.util.VelocityTracker()
                    var accumulatedDrag = 0f
                    var startProgress = 1f
                    var dragActive = false
                    detectVerticalDragGestures(
                        onDragStart = {
                            val currentP = expansionProgressProvider()
                            val blocked = mainContentState.isLyricsOpen ||
                                mainContentState.showQueueSheet ||
                                mainContentState.showMenuSheet ||
                                mainContentState.showPlaylistSheet ||
                                mainContentState.showAudioPipelineDialog
                            if (currentP > 0.02f && !blocked) {
                                dragActive = true
                                accumulatedDrag = 0f
                                startProgress = currentP
                                velocityTracker.resetTracking()
                                morphController?.startDrag(
                                    morphController.activeEntryMode,
                                    fromExpanded = true
                                )
                            } else {
                                dragActive = false
                            }
                        },
                        onDragEnd = {
                            if (dragActive) {
                                val velocityY = velocityTracker.calculateVelocity().y
                                if (morphController != null) {
                                    morphController.releaseDrag(velocityY, coroutineScope, dragTravelPx)
                                } else if (onReleaseDragDown != null) {
                                    onReleaseDragDown(velocityY)
                                } else if (accumulatedDrag > 120f) {
                                    onBack()
                                }
                                dragActive = false
                            }
                        },
                        onDragCancel = {
                            if (dragActive) {
                                if (morphController != null) {
                                    morphController.releaseDrag(0f, coroutineScope, dragTravelPx)
                                } else {
                                    onReleaseDragDown?.invoke(0f)
                                }
                                dragActive = false
                            }
                        },
                        onVerticalDrag = { change, dragAmount ->
                            if (dragActive) {
                                change.consume()
                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                accumulatedDrag += dragAmount
                                if (morphController != null) {
                                    morphController.dragByDelta(accumulatedDrag, dragTravelPx)
                                } else if (accumulatedDrag > 0f) {
                                    onDragDown?.invoke(accumulatedDrag)
                                }
                            }
                        }
                    )
                }

    ) {

        // Background (Artwork or Canvas)



        // 1. Full Screen Live Fluid Dynamic Gradient Background

        val isLiveMeshActive = isLiveBackgroundEnabled

        val allowMotionArt = allowAnimatedArtwork(showCanvas, isLyricsVisible, showCanvasInLyrics)
        val showFullScreenCanvas = allowMotionArt && prioritizeSpotifyCanvas && !isCurrentVideo && (isCanvasActive || (retainedCanvasUrl != null && canvasFadeAlpha > 0.05f) ||
            (mainContentState.xfadeState.isTransitioning && (isSpotifyCanvasUrl(mainContentState.xfadeState.outgoingCanvasUrlSnapshot) || isSpotifyCanvasUrl(mainContentState.xfadeState.incomingCanvasUrlSnapshot))))

        val landscapeImmersiveBlurTarget = if (isLandscape && isExpandedShow && !showFullScreenCanvas && !mainContentState.isLyricsOpen) 1f else 0f
        val landscapeImmersiveBlurAlpha by animateFloatAsState(
            targetValue = landscapeImmersiveBlurTarget,
            animationSpec = tween(durationMillis = 400, easing = FastOutSlowInEasing),
            label = "landscape_immersive_blur"
        )
        val landscapeBackingTarget = if (landscapeImmersiveBlurTarget > 0.5f && !mainContentState.isArtworkSketchActive) 1f else 0f
        val landscapeBackingAlpha by animateFloatAsState(
            targetValue = landscapeBackingTarget,
            animationSpec = tween(durationMillis = if (mainContentState.isArtworkSketchActive) 140 else 320, easing = FastOutSlowInEasing),
            label = "landscape_immersive_backing"
        )



        // Continuous Haze Source Layer: Ensures localHazeState ALWAYS has real drawable pixels

        // (canvas frame when playing Spotify Canvas, or live mesh / artwork when not)

        // Defers frame rendering to Draw phase via drawWithContent so frame updates never trigger recomposition

        Box(

            modifier = Modifier

                .fillMaxSize()

                .backdropSource(
                    localHazeState,
                    retainPreview = true,
                    previewRefreshMs = 240L,
                    previewAllowed = { isMorphSettledState.value },
                )

                .graphicsLayer {
                    // Cross-fade smoothly from the resting pill (light mode) or optimized live Haze blur
                    // (dark mode) into the fullscreen player background with no black flash or raw wash.
                    val startP = if (ObsidianChrome.lightMode) 0.40f else 0.35f
                    alpha = if (useUnifiedMorphSlots) FluidMorphCurve.transform(phaseProgress(expansionProgressProvider(), startP, 0.87f)) else 1f
                }

                .drawWithContent {

                    @Suppress("UNUSED_VARIABLE") val liveTick = canvasFrameHolder.frameTick
                    val f = canvasFrameHolder.frame ?: canvasFrameHolder.previousFrame

                    val canvasAlpha = if (mainContentState.xfadeState.isTransitioning) {

                        val isOutCanvas = isSpotifyCanvasUrl(mainContentState.xfadeState.outgoingCanvasUrlSnapshot)

                        val isInCanvas = isSpotifyCanvasUrl(mainContentState.xfadeState.incomingCanvasUrlSnapshot)

                        when {

                            isOutCanvas && !isInCanvas -> (1f - transitionProgress).coerceIn(0f, 1f)

                            !isOutCanvas && isInCanvas -> transitionProgress.coerceIn(0f, 1f)

                            else -> 1f

                        }

                    } else canvasFadeAlpha



                    if (showFullScreenCanvas && f != null && canvasAlpha > 0.01f) {

                        if (canvasAlpha < 0.999f) {
                            drawContent()
                        }

                        drawImage(

                            image = f,

                            dstSize = androidx.compose.ui.unit.IntSize(size.width.toInt(), size.height.toInt()),

                            filterQuality = androidx.compose.ui.graphics.FilterQuality.Medium,

                            alpha = canvasAlpha

                        )

                    } else if (allowMotionArt && isLandscape && !showFullScreenCanvas && shouldDrawMotionLoopFrame(canvasFrameHolder.frameSourceUrl, currentMotionLoopUrl) && f != null && landscapeBackingAlpha > 0.005f) {

                        drawContent()

                        val srcCrop = computeCenterCropSrcRect(
                            srcWidth = f.width,
                            srcHeight = f.height,
                            dstWidth = size.width.toInt().coerceAtLeast(1),
                            dstHeight = size.height.toInt().coerceAtLeast(1),
                        )

                        drawImage(

                            image = f,

                            srcOffset = androidx.compose.ui.unit.IntOffset(srcCrop.offsetX, srcCrop.offsetY),

                            srcSize = androidx.compose.ui.unit.IntSize(srcCrop.width, srcCrop.height),

                            dstSize = androidx.compose.ui.unit.IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1)),

                            filterQuality = androidx.compose.ui.graphics.FilterQuality.Medium,

                            alpha = landscapeBackingAlpha

                        )

                    } else {

                        drawContent()

                    }

                }

        ) {

            val isCanvasOpaqueCover = showFullScreenCanvas &&
                !mainContentState.xfadeState.isTransitioning &&
                canvasFrameHolder.frame != null &&
                canvasFadeAlpha >= 0.999f

            // This solid backing blends in with the fullscreen background deck.
            Spacer(modifier = Modifier.fillMaxSize().background(Color.Black))

            // Background is always drawn underneath so when canvas fades out, the live mesh/blur is seamlessly revealed

            val meshArtworkUri = resolveLiveMeshArtworkUri(
                isTransitioning = mainContentState.xfadeState.isTransitioning,
                transitionProgress = transitionProgress,
                incomingArtworkUri = mainContentState.xfadeState.incomingArtworkSnapshot,
                currentArtworkUri = artworkUri,
            )

            if (isLiveMeshActive) {

                NonInlineBlock {
                    val isPlayerSurfaceVisible = !useUnifiedMorphSlots || (morphController?.isVisible == true)
                    val isMorphingOrDragging by remember(morphController) {
                        derivedStateOf {
                            morphController?.isDragging == true ||
                                (morphController?.isVisible == true && !morphController.isExpandedSettled)
                        }
                    }
                    com.varun.obsidian.core.components.AnimatedMeshBackground(

                        artworkUri = meshArtworkUri,

                        modifier = Modifier.fillMaxSize(),

                        thermalStatus = thermalStatus,
                        liveAmbientColors = liveAmbientColors.takeIf {
                            isLiveMeshActive && liveAmbientSourceKey == motionTrackKey
                        },
                        isAnimating = !isMorphingOrDragging && com.varun.obsidian.core.components.shouldAnimateMeshBackground(
                            isLiveBackgroundEnabled = isLiveMeshActive,
                            isPlaying = playbackState.isPlaying,
                            isReducedMotion = isReducedMotion,
                            isPlayerVisible = isPlayerSurfaceVisible,
                            isMorphingOrDragging = isMorphingOrDragging,
                            isOccludedByOpaqueCanvas = isCanvasOpaqueCover
                        )

                    )
                }

                // Subtle protective top/bottom vignette so white icons, title, progress bar, and buttons never wash out.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0.0f to Color.Black.copy(alpha = 0.28f),
                                    0.22f to Color.Transparent,
                                    0.58f to Color.Transparent,
                                    1.0f to Color.Black.copy(alpha = 0.38f),
                                )
                            )
                        )
                )

            } else if (!meshArtworkUri.isNullOrEmpty()) {

                var displayedBgUri by remember { mutableStateOf(meshArtworkUri) }
                var incomingBgUri by remember { mutableStateOf<String?>(null) }
                var incomingBgReady by remember { mutableStateOf(false) }
                val dissolveAlpha = remember { androidx.compose.animation.core.Animatable(0f) }

                LaunchedEffect(meshArtworkUri) {
                    if (meshArtworkUri != displayedBgUri) {
                        incomingBgReady = false
                        dissolveAlpha.snapTo(0f)
                        incomingBgUri = meshArtworkUri
                    } else if (incomingBgUri != null) {
                        incomingBgUri = null
                        incomingBgReady = false
                        dissolveAlpha.snapTo(0f)
                    }
                }

                LaunchedEffect(incomingBgUri, incomingBgReady) {
                    val target = incomingBgUri ?: return@LaunchedEffect
                    if (!incomingBgReady) return@LaunchedEffect
                    dissolveAlpha.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(
                            durationMillis = 900,
                            easing = androidx.compose.animation.core.CubicBezierEasing(0.33f, 0.0f, 0.25f, 1.0f),
                        ),
                    )
                    if (incomingBgUri == target) {
                        displayedBgUri = target
                        incomingBgUri = null
                        incomingBgReady = false
                        dissolveAlpha.snapTo(0f)
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .blur(28.dp, BlurredEdgeTreatment.Unbounded),
                ) {
                    // Base layer: stays solid underneath during dissolve so there is never a black flash.
                    AsyncImage(
                        model = remember(displayedBgUri) { buildBlurredBackgroundModel(context, displayedBgUri) },
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )

                    val activeIncoming = incomingBgUri
                    if (!activeIncoming.isNullOrEmpty()) {
                        AsyncImage(
                            model = remember(activeIncoming) { buildBlurredBackgroundModel(context, activeIncoming) },
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            onSuccess = {
                                if (incomingBgUri == activeIncoming) {
                                    incomingBgReady = true
                                }
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = dissolveAlpha.value },
                        )
                    }
                }

                // Mood/contrast scrim drawn once on top so darkness stays steady through the entire dissolve.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0.0f to Color.Black.copy(alpha = 0.56f),
                                    0.35f to Color.Black.copy(alpha = 0.42f),
                                    0.65f to Color.Black.copy(alpha = 0.54f),
                                    1.0f to Color.Black.copy(alpha = 0.72f),
                                )
                            )
                        )
                )

            }

            // Stationary full-screen artwork backing for Landscape Immersive Haze sampling (ducks cleanly during sketch wipe onto live gradient)
            var settledLandscapeArtUri by remember { mutableStateOf<String?>(null) }
            if (isLandscape && !showFullScreenCanvas) {
                val retainedArtUri = settledLandscapeArtUri?.takeIf { it.isNotEmpty() && it != artworkUri }
                if (!retainedArtUri.isNullOrEmpty() && landscapeBackingAlpha > 0.005f) {
                    AsyncImage(
                        model = remember(retainedArtUri) { buildArtworkModel(context, retainedArtUri) },
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = landscapeBackingAlpha }
                    )
                }
                if (!artworkUri.isNullOrEmpty()) {
                    AsyncImage(
                        model = remember(artworkUri) { buildArtworkModel(context, artworkUri) },
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        onSuccess = { settledLandscapeArtUri = artworkUri },
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = landscapeBackingAlpha }
                    )
                }
            }

        }



        // 1. Full-screen clear, sharp Canvas Video Background (Full-screen in main player mode when canvas active)

        if (showFullScreenCanvas) {

            val isTransitioning = mainContentState.xfadeState.isTransitioning

            val outCanvas = if (isTransitioning) {

                mainContentState.xfadeState.outgoingCanvasUrlSnapshot?.takeIf { isSpotifyCanvasUrl(it) }

            } else null

            val inCanvas = if (isTransitioning) {

                mainContentState.xfadeState.incomingCanvasUrlSnapshot?.takeIf { isSpotifyCanvasUrl(it) }

            } else null

            val currentUrl = currentCanvasUrl?.takeIf { isSpotifyCanvas }



            val activeCanvasList = when {

                isTransitioning && outCanvas != null && inCanvas != null -> {

                    val outAlphaProvider: () -> Float = {

                        if (!isIncomingCanvasRendered) 1f else (1f - transitionProgress).coerceIn(0f, 1f)

                    }

                    val inAlphaProvider: () -> Float = {

                        if (!isIncomingCanvasRendered) 0f else transitionProgress.coerceIn(0f, 1f)

                    }

                    listOf(

                        outCanvas to outAlphaProvider,

                        inCanvas to inAlphaProvider

                    )

                }

                isTransitioning && outCanvas != null -> {

                    listOf(outCanvas to { if (transitionProgress < 0.5f) 1f else (1f - (transitionProgress - 0.5f) * 2f).coerceIn(0f, 1f) })

                }

                isTransitioning && inCanvas != null -> {

                    listOf(inCanvas to { transitionProgress.coerceIn(0f, 1f) })

                }

                currentUrl != null -> {

                    listOf(currentUrl to {
                        val morphMix = if (useUnifiedMorphSlots) phaseProgress(expansionProgressProvider(), 0.20f, 0.75f) else 1f
                        canvasFadeAlpha * morphMix
                    })

                }

                else -> emptyList()

            }



            val isCanvasMorphReady by remember(useUnifiedMorphSlots) {
                derivedStateOf { !useUnifiedMorphSlots || expansionProgressProvider() > 0.80f }
            }
            for ((canvasUrl, alphaProvider) in activeCanvasList) {
                androidx.compose.runtime.key(canvasUrl) {
                    val isIncomingItem = (isTransitioning && canvasUrl == inCanvas)
                    CanvasArtworkPlayer(
                        url = canvasUrl,
                        isPlaying = playbackState.isPlaying && (if (useUnifiedMorphSlots) isCanvasMorphReady else isPlayerActive),
                        contentMode = CanvasContentMode.CROP,
                        presentationAlpha = alphaProvider,
                        onRenderedChanged = { isRendered ->
                            if (isRendered) {
                                if (isIncomingItem) {
                                    isIncomingCanvasRendered = true
                                    lastRenderedCanvasUrl = canvasUrl
                                }
                                if (canvasUrl == currentCanvasUrl) {
                                    isCurrentCanvasRendered = true
                                    lastRenderedCanvasUrl = canvasUrl
                                    canvasFrameHolder.previousFrame = null
                                }
                            }
                        },
                        onFrameCaptured = { capturedBitmap ->
                            if (useUnifiedMorphSlots && expansionProgressProvider() < 0.96f) return@CanvasArtworkPlayer
                            val canCapture = when {
                                isTransitioning && outCanvas != null && inCanvas != null -> {
                                    if (isIncomingItem) {
                                        transitionProgress >= 0.5f && isIncomingCanvasRendered
                                    } else {
                                        transitionProgress < 0.5f || !isIncomingCanvasRendered
                                    }
                                }
                                else -> true
                            }
                            if (canCapture) {
                                canvasFrameHolder.frame = capturedBitmap
                                canvasFrameHolder.frameTick++
                                if (isLiveMeshActive && !mainContentState.xfadeState.isTransitioning) {
                                    val nowMs = android.os.SystemClock.elapsedRealtime()
                                    if (nowMs - lastCanvasAmbientSampleMs >= 400L) {
                                        lastCanvasAmbientSampleMs = nowMs
                                        com.varun.obsidian.core.components.extractAmbientQuadrantColors(
                                            capturedBitmap.asAndroidBitmap()
                                        )?.let { sampled ->
                                            liveAmbientSourceKey = motionTrackKey
                                            liveAmbientColors = sampled
                                        }
                                    }
                                }
                            }
                        },
                        onLightingCaptured = { lightingData ->
                            if (!useUnifiedMorphSlots || expansionProgressProvider() >= 0.96f) {
                                mainContentState.canvasLighting.update(lightingData)
                            }
                        },
                        refreshFrameEveryMs = canvasSampleMs,
                        frameCapturePx = 160,
                        pausedForTransition = false,
                        isLyricsOpen = effectiveLyricsOpen && !isCollapsingToDock,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val progress = lyricsAnimProgressProvider()
                                alpha = 1f
                                if (progress > 0.005f && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                                    val blurPx = progress * 48f
                                    renderEffect = androidx.compose.ui.graphics.BlurEffect(
                                        blurPx,
                                        blurPx,
                                        androidx.compose.ui.graphics.TileMode.Clamp
                                    )
                                } else {
                                    renderEffect = null
                                }
                            },
                    )
                }
            }

        }



        // 56% Lower Progressive Blur Deck

        // Covers the lower 56% when controls are expanded, smoothly fading out as controls minimize.

        val renderEffectBlurSupported = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S

        // Keep mounted whenever showFullScreenCanvas is active (even while minimized or in lyrics)
        // so Haze's 48dp RenderEffect buffer stays warm across Portrait/Landscape toggles.
        if (showFullScreenCanvas) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(if (isLandscape) 0.74f else 0.56f)
                    .graphicsLayer {
                        val progress = lyricsAnimProgressProvider()
                        val morphAlpha = if (useUnifiedMorphSlots) phaseProgress(expansionProgressProvider(), 0.42f, 0.92f) else 1f
                        val rawAlpha = ((1f - canvasMinimizeProgress) * (1f - progress) * morphAlpha).coerceIn(0f, 1f)
                        alpha = rawAlpha.coerceAtLeast(0.004f)
                    }
                    .then(
                        if (renderEffectBlurSupported) {
                            Modifier.optimizedHazeEffect(
                                state = localHazeState,
                                style = HazeStyle(
                                    backgroundColor = Color(0xFF0F1117).copy(alpha = 0.35f),
                                    tints = emptyList(),
                                    blurRadius = 48.dp,
                                    noiseFactor = 0f,
                                    fallbackTint = HazeTint(Color.Transparent),
                                ),
                            ) {
                                val active = isButtonsBlurActiveState.value
                                inputScale = dev.chrisbanes.haze.HazeInputScale.Fixed(0.33f)
                                blurEnabled = active
                                canDrawArea = { active }
                                mask = Brush.verticalGradient(
                                    0.00f to Color.Transparent,
                                    0.28f to Color.Black,
                                    1.00f to Color.Black,
                                )
                            }
                        } else {
                            Modifier.background(
                                Brush.verticalGradient(
                                    0.00f to Color.Transparent,
                                    0.28f to Color.Black.copy(alpha = 0.50f),
                                    1.00f to Color.Black.copy(alpha = 0.75f),
                                )
                            )
                        }
                    )
            )
        }



        // 50% Video Dimming Layer while controls are active
        // Locked 1:1 to canvasMinimizeProgress & lyrics progress so it never desyncs from the 56% blur deck.
        if (showFullScreenCanvas) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val morphAlpha = if (useUnifiedMorphSlots) phaseProgress(expansionProgressProvider(), 0.38f, 0.92f) else 1f
                        val lp = lyricsAnimProgressProvider()
                        alpha = (0.5f * (1f - canvasMinimizeProgress) * (1f - lp) * morphAlpha).coerceIn(0f, 1f)
                    }
                    .background(Color.Black)
            )
        }

        if (showFullScreenCanvas && isLyricsVisible) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = lyricsAnimProgressProvider() }
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.25f),
                                Color.Black.copy(alpha = 0.45f),
                                Color.Black.copy(alpha = 0.45f),
                                Color.Black.copy(alpha = 0.30f)
                            )
                        )
                    )
            )
        }



        // 2. Blurred Canvas Video Background is seamlessly handled by the unified Canvas layer above
        // with dynamic progressive blur (0.dp -> 60.dp) driven by lyricsAnimProgress



        // Subtle top atmospheric vignette so top bar controls remain legible over bright artwork

        if (!showFullScreenCanvas) {

            Box(

                modifier = Modifier

                    .fillMaxSize()

                    .background(

                        Brush.verticalGradient(

                            0.00f to Color.Black.copy(alpha = if (mainContentState.isLyricsOpen) 0.45f else 0.16f),

                            0.15f to Color.Black.copy(alpha = if (mainContentState.isLyricsOpen) 0.30f else 0.03f),

                            0.35f to Color.Transparent,

                            1.00f to Color.Transparent

                        )

                    )

            )

        }



        // Separate clean touch handlers for Canvas mode (minimizes to pill) and Artwork/Motion Loop mode (expands card only)

        val onToggleCanvasImmersive: () -> Unit = {

            if (!mainContentState.isLyricsOpen) {

                mainContentState.isControlsHidden = !mainContentState.isControlsHidden

                mainContentState.interactionCounter++

            }

        }



        val onToggleArtworkImmersive: () -> Unit = {

            if (!mainContentState.isLyricsOpen) {

                mainContentState.isArtworkExpanded = !mainContentState.isArtworkExpanded

                mainContentState.interactionCounter++

            }

        }



        // Background click area: ONLY active in Canvas immersive mode to toggle back to normal.

        // In normal mode, this background clickable is disabled so that tapping empty areas

        // below the music name or clicking buttons never accidentally triggers immersive mode.

        Box(

            modifier = Modifier

                .fillMaxSize()

                .then(

                    if (isCanvasMode && mainContentState.isControlsHidden && !mainContentState.isLyricsOpen) {

                        Modifier.clickable(

                            interactionSource = remember { MutableInteractionSource() },

                            indication = null,

                            enabled = true,

                            onClick = onToggleCanvasImmersive

                        )

                    } else Modifier

                )

        )



        // When Spotify Canvas is actively playing in full screen and lyrics are not open, fade out the square artwork box

        // Only hide the artwork box when canvas is visually active and rendered, preventing empty screen flashes

        val targetArtworkBoxAlpha = computeArtworkBoxTargetAlpha(
            isTransitioning = mainContentState.xfadeState.isTransitioning,
            outCanvasUrl = mainContentState.xfadeState.outgoingCanvasUrlSnapshot,
            inCanvasUrl = mainContentState.xfadeState.incomingCanvasUrlSnapshot,
            progress = transitionProgress,
            isCanvasVisuallyActive = isCanvasVisuallyActive && !mainContentState.isLyricsOpen,
            canvasFadeAlpha = canvasFadeAlpha,
            isPlayerOpenSettled = isPlayerOpenSettled
        )

        val kineticArtworkHide = if (isKineticLyricsStyle) {
            phaseProgress(lyricsAnimProgressProvider(), 0.72f, 0.96f)
        } else 0f
        val artworkBoxAlpha = (targetArtworkBoxAlpha * (1f - kineticArtworkHide)).coerceIn(0f, 1f)

        

        // Artwork Box Container: Handles animated dimensions, expanding in immersive mode and shrinking for lyrics
        NonInlineBlock {
            val visibleNow = isMorphVisibleState.value
            val allowPlayerLoop = visibleNow && allowMotionArt && !isCurrentVideo
            // Vinyl adapts cleanly to portrait, landscape, and landscape-lyrics split view;
            // steps aside only for Canvas video and full-screen video tracks.
            val showVinyl = vinylModeEnabled && !isCanvasActive && !isCanvasMode && !isCurrentVideo
            val allowVinylSpin = visibleNow && !reducedEffects
            PlayerArtworkCard(
                st = mainContentState,
                hazeState = localHazeState,
                playbackState = playbackState,
                crossfadeLiveState = crossfadeLiveState,
                geometry = PlayerArtworkGeometry(
                    topPadding = topPadding,
                    artworkWidth = artworkWidth,
                    artworkHeight = artworkHeight,
                    artworkPaddingStart = artworkPaddingStart,
                    artworkPaddingEnd = artworkPaddingEnd,
                    artworkRadius = artworkRadius,
                    artworkBoxAlpha = artworkBoxAlpha,
                    borderAlpha = if (showVinyl) 0f else borderAlpha,
                    transitionProgress = transitionProgress,
                    screenWidthDp = screenWidth,
                    isLandscape = isLandscape,
                    isLyricsOpen = effectiveLyricsOpen && !isCollapsingToDock,
                    lyricsBlur = lyricsBlur,
                ),
                mediaConfig = PlayerArtworkMediaConfig(
                    artworkUri = artworkUri,
                    currentTitle = currentTitle,
                    isCanvasActive = isCanvasActive,
                    isCanvasMode = isCanvasMode,
                    allowSpotifyCanvas = allowSpotifyCanvas && allowMotionArt,
                    allowMotionArt = allowPlayerLoop,
                    fullResolution = visibleNow && !isCurrentVideo && !isCanvasActive,
                    useSketchTransition = useSketchTransition,
                    trackTransitionStyle = trackTransitionStyle,
                    vinylMode = showVinyl,
                    vinylSpinEnabled = allowVinylSpin,
                    motionLoopVideoUrl = currentMotionLoopUrl.takeIf { allowPlayerLoop && !isCanvasActive },
                    onMotionLoopFrameCaptured = if (allowMotionArt && isLandscape && (isExpandedShow || landscapeImmersiveBlurAlpha > 0.01f) && !isCanvasActive && !currentMotionLoopUrl.isNullOrEmpty() && visibleNow) {
                        { capturedBitmap ->
                            canvasFrameHolder.frame = capturedBitmap
                            canvasFrameHolder.frameSourceUrl = currentMotionLoopUrl
                            canvasFrameHolder.frameTick++
                        }
                    } else null,
                    onMotionLoopAmbientColorsCaptured = if (isLiveMeshActive && allowPlayerLoop && !isCanvasActive && !currentMotionLoopUrl.isNullOrEmpty() && visibleNow) {
                        { sampled ->
                            liveAmbientSourceKey = motionTrackKey
                            liveAmbientColors = sampled
                        }
                    } else null,
                ),
                morphConfig = PlayerArtworkMorphConfig(
                    isArtworkTransitioning = isArtworkTransitioning,
                    artworkAlphaProvider = artworkAlphaProvider,
                    onArtworkBoundsChanged = onArtworkBoundsChanged,
                    useUnifiedMorphSlots = useUnifiedMorphSlots,
                    expansionProgressProvider = expansionProgressProvider,
                    isCircleEntryProvider = { morphController?.activeEntryMode == MiniPlayerEntryMode.CIRCLE },
                    morphStartRectProvider = morphStartRectProvider,
                    sharedSketchSession = sharedSketchSession,
                    kineticHeroMorphProvider = if (isKineticLyricsStyle && isLyricsVisible && effectiveLyricsOpen) lyricsAnimProgressProvider else null,
                    timelineBackdropMorphProvider = if (isTimelineLyricsStyle && isLyricsVisible && effectiveLyricsOpen) lyricsAnimProgressProvider else null,
                ),
                onToggleCanvasImmersive = onToggleCanvasImmersive,
                onToggleArtworkImmersive = onToggleArtworkImmersive,
            )
        }

        // Landscape Immersive Elements-Area Live Frosted Blur + Scrim (Music Image & Motion Loop Video)
        if (isLandscape && !showFullScreenCanvas) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxWidth(0.62f)
                    .fillMaxHeight()
                    .zIndex(2f)
                    .graphicsLayer {
                        val reveal = resolveLandscapeImmersiveBlurReveal(
                            immersiveBlurAlpha = landscapeImmersiveBlurAlpha,
                            lyricsAnimProgress = lyricsAnimProgressProvider(),
                        )
                        // Binary alpha prevents HWUI RenderEffect strobing; slide offscreen on toggle instead of fading RenderEffect alpha.
                        alpha = if (reveal > 0.002f) 1f else 0f
                        translationX = size.width * (1f - reveal)
                    }
                    .then(
                        if (renderEffectBlurSupported) {
                            Modifier.optimizedHazeEffect(
                                state = localHazeState,
                                style = HazeStyle(
                                    backgroundColor = Color(0xFF0F1117).copy(alpha = 0.35f),
                                    tints = emptyList(),
                                    blurRadius = 48.dp,
                                    noiseFactor = 0f,
                                    fallbackTint = HazeTint(Color.Transparent),
                                ),
                            ) {
                                val settled = isMorphSettledState.value
                                inputScale = dev.chrisbanes.haze.HazeInputScale.Fixed(0.5f)
                                blurEnabled = settled
                                canDrawArea = { settled }
                                mask = Brush.horizontalGradient(
                                    0.00f to Color.Transparent,
                                    0.26f to Color.Black,
                                    1.00f to Color.Black,
                                )
                            }
                        } else {
                            Modifier
                        }
                    )
                    .background(
                        Brush.horizontalGradient(
                            0.00f to Color.Transparent,
                            0.24f to Color.Black.copy(alpha = 0.48f),
                            1.00f to Color.Black.copy(alpha = 0.72f),
                        )
                    )
            )
        }





        // FULLSCREEN OBSIDIAN LYRICS (True Edge-to-Edge with no insets gaps!)
        val showBlurredCanvas = showFullScreenCanvas && isCanvasActive && isLyricsVisible && !isVisualTransitionActive

        if (lyricsStyle == "Obsidian Style" && isLyricsVisible) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(14f)
                    .graphicsLayer {
                        val progress = lyricsAnimProgressProvider()
                        alpha = progress
                        translationY = if (isReducedMotion) 0f else (size.height * 0.12f * (1f - progress))
                    }
            ) {

                NeonRainLyricsComponent(

                    lyrics = if (mainContentState.activeLyricsSlot == 0) mainContentState.slot0Lyrics else mainContentState.slot1Lyrics,

                    playbackState = playbackState,

                    currentPositionFlow = currentPositionFlow,

                    isLyricsOpen = effectiveLyricsOpen && !isCollapsingToDock,

                    artworkUri = if (mainContentState.xfadeState.isTransitioning) (mainContentState.xfadeState.outgoingArtworkSnapshot ?: artworkUri) else artworkUri,

                    showBlurredCanvas = showBlurredCanvas,

                    canvasPlayer = canvasPlayer,

                    onSeek = onSeek,

                    lyricsBlur = lyricsBlur,

                    syncedLyrics = syncedLyrics,

                    prioritizeSyllableSync = prioritizeSyllableSync,

                    modifier = Modifier.fillMaxSize(),

                    isTransitioning = mainContentState.xfadeState.isTransitioning,

                    transitionProgress = transitionProgress,

                    activeSlot = mainContentState.activeLyricsSlot,

                    slot0Lyrics = mainContentState.slot0Lyrics,

                    slot1Lyrics = mainContentState.slot1Lyrics,

                    outgoingLyrics = if (mainContentState.activeLyricsSlot == 0) mainContentState.slot0Lyrics else mainContentState.slot1Lyrics,

                    incomingLyrics = if (mainContentState.activeLyricsSlot == 0) mainContentState.slot1Lyrics else mainContentState.slot0Lyrics,

                    nextArtworkUri = if (mainContentState.xfadeState.isTransitioning) (mainContentState.xfadeState.incomingArtworkSnapshot ?: crossfadeLiveState.incomingArtworkUri) else null,

                    nextPositionFlow = mainContentState.nextPositionFlow,

                    hazeState = localHazeState

                )



                // Universal LyricsProviderPill

                val currentLyricsSource by actionViewModel.currentLyricsSource.collectAsStateWithLifecycle()

                val currentDisplaySource by actionViewModel.currentDisplaySource.collectAsStateWithLifecycle()

                val lyricsProviderStates by actionViewModel.lyricsProviderStates.collectAsStateWithLifecycle()

                var isObsidianProviderExpanded by remember { mutableStateOf(false) }

                if (isObsidianProviderExpanded) {

                    Box(

                        modifier = Modifier

                            .fillMaxSize()

                            .clickable(

                                interactionSource = remember { MutableInteractionSource() },

                                indication = null,

                                onClick = { isObsidianProviderExpanded = false }

                            )

                            .zIndex(19f)

                    )

                }

                Box(

                    modifier = Modifier

                        .align(Alignment.BottomCenter)

                        .navigationBarsPadding()

                        .landscapeSafeHorizontalPadding()

                        .padding(bottom = if (isLandscape) 12.dp else 24.dp)

                        .zIndex(20f)

                ) {

                    LyricsProviderPill(

                        currentSource = currentLyricsSource,

                        displaySource = currentDisplaySource,

                        states = lyricsProviderStates,

                        isExpanded = isObsidianProviderExpanded,

                        isLoading = isLyricsLoading,

                        onExpandedChange = { isObsidianProviderExpanded = it },

                        onSelectSource = actionViewModel::selectLyricsProvider,

                        onRefreshAll = actionViewModel::refreshLyricsSearch,

                        artworkUri = artworkUri,

                        hazeState = localHazeState

                    )

                }

            }

        } else if ((lyricsStyle == LyricsStyleNormalizer.KINETIC || lyricsStyle == LyricsStyleNormalizer.TIMELINE) && isLyricsVisible) {
            val currentLyricsSource by actionViewModel.currentLyricsSource.collectAsStateWithLifecycle()
            val currentDisplaySource by actionViewModel.currentDisplaySource.collectAsStateWithLifecycle()
            val lyricsProviderStates by actionViewModel.lyricsProviderStates.collectAsStateWithLifecycle()

            val useIncomingEdgeSlot = mainContentState.xfadeState.isTransitioning && transitionProgress >= 0.45f
            val activeEdgeSlot = if (useIncomingEdgeSlot) {
                1 - mainContentState.activeLyricsSlot
            } else {
                mainContentState.activeLyricsSlot
            }
            val edgeLyrics = if (activeEdgeSlot == 0) mainContentState.slot0Lyrics else mainContentState.slot1Lyrics
            val edgePosFlow = if (activeEdgeSlot == 0) mainContentState.slot0PositionFlow else mainContentState.slot1PositionFlow
            val fallbackArt = currentMediaItem?.mediaMetadata?.artworkUri?.toString()
            val edgeTrackKey = if (mainContentState.xfadeState.isTransitioning) {
                if (useIncomingEdgeSlot) {
                    mainContentState.xfadeState.incomingTrackIdSnapshot ?: playbackState.nowPlaying.mediaId ?: currentMediaItem?.mediaId
                } else {
                    mainContentState.xfadeState.outgoingTrackIdSnapshot ?: playbackState.nowPlaying.mediaId ?: currentMediaItem?.mediaId
                }
            } else {
                playbackState.nowPlaying.mediaId ?: currentMediaItem?.mediaId ?: fallbackArt
            }
            val edgeArtworkUri = if (mainContentState.xfadeState.isTransitioning) {
                if (useIncomingEdgeSlot) {
                    mainContentState.xfadeState.incomingArtworkSnapshot ?: crossfadeLiveState.incomingArtworkUri ?: fallbackArt
                } else {
                    mainContentState.xfadeState.outgoingArtworkSnapshot ?: fallbackArt
                }
            } else {
                fallbackArt
            }

            if (lyricsStyle == LyricsStyleNormalizer.KINETIC) {
                KineticStageBackdropWash(
                    artworkUri = edgeArtworkUri,
                    openProgressProvider = lyricsAnimProgressProvider,
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(8f)
                )

                KineticLyricsView(
                    lyrics = edgeLyrics,
                    currentPositionFlow = edgePosFlow,
                    playbackState = playbackState,
                    onSeek = onSeek,
                    artworkUri = edgeArtworkUri,
                    lyricsBlur = lyricsBlur,
                    syncedLyrics = syncedLyrics,
                    currentSource = currentLyricsSource,
                    displaySource = currentDisplaySource,
                    isLoading = isLyricsLoading && edgeLyrics.isEmpty(),
                    lyricsProviderStates = lyricsProviderStates,
                    onSelectLyricsProvider = actionViewModel::selectLyricsProvider,
                    onRefreshLyricsProviders = actionViewModel::refreshLyricsSearch,
                    hazeState = localHazeState,
                    trackKey = edgeTrackKey,
                    openProgressProvider = lyricsAnimProgressProvider,
                    drawAmbientWash = false,
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(14f)
                )
            } else {
                TimelineLyricsView(
                    lyrics = edgeLyrics,
                    currentPositionFlow = edgePosFlow,
                    playbackState = playbackState,
                    onSeek = onSeek,
                    artworkUri = edgeArtworkUri,
                    lyricsBlur = lyricsBlur,
                    syncedLyrics = syncedLyrics,
                    currentSource = currentLyricsSource,
                    displaySource = currentDisplaySource,
                    isLoading = isLyricsLoading && edgeLyrics.isEmpty(),
                    lyricsProviderStates = lyricsProviderStates,
                    onSelectLyricsProvider = actionViewModel::selectLyricsProvider,
                    onRefreshLyricsProviders = actionViewModel::refreshLyricsSearch,
                    hazeState = localHazeState,
                    trackKey = edgeTrackKey,
                    trackDurationMs = playbackState.duration,
                    openProgressProvider = lyricsAnimProgressProvider,
                    drawOwnArtworkBackground = false,
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(14f)
                )
            }
        }



        // LAYER 2: Foreground UI (TopBar + Controls)

        Box(

            modifier = Modifier

                .fillMaxSize()

                // The fading shared deck can still participate in hit testing at alpha zero.
                .zIndex(if (mainContentState.isLyricsOpen || isLyricsVisible) 17f else 15f)

                .navigationBarsPadding()

                .animatedStatusBarsPadding()

        ) {

            // Top bar (floating at the top)

            Box(

                modifier = Modifier

                    .fillMaxWidth()

                    .landscapeSafeHorizontalPadding()

                    .padding(horizontal = if (isLandscape) 20.dp else 28.dp)

                    .height(if (isLandscape) 56.dp else 72.dp)

                    .align(Alignment.TopCenter)

                    .zIndex(20f)

                    .graphicsLayer {

                        val topReveal = if (useUnifiedMorphSlots) FluidMorphCurve.transform(phaseProgress(expansionProgressProvider(), 0.30f, 0.86f)) else 1f
                        alpha = topControlsAlpha * topReveal

                        translationY = effectiveTopOffsetY.toPx() + if (useUnifiedMorphSlots) 18.dp.toPx() * (1f - topReveal) else 0f

                    }

            ) {

                Row(
                    modifier = Modifier.align(Alignment.CenterStart),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    // Reserve space beside the separate collapse hit layer for translation.
                    Spacer(Modifier.width(48.dp))

                    // Translate Button positioned near the X button

                    LyricsTranslateButton(

                        st = mainContentState,

                        fallbackLyrics = lyrics,

                        mediaId = currentMediaItem?.mediaId,

                        actionViewModel = actionViewModel,

                        coroutineScope = coroutineScope

                    )

                }

                

                // Center: Now Playing text anchored DEAD-CENTER on screen (never shifts or jumps when toggling lyrics!)

                val nowPlayingAlpha by androidx.compose.animation.core.animateFloatAsState(

                    targetValue = if (!mainContentState.isLyricsOpen) 1f else 0f,

                    animationSpec = androidx.compose.animation.core.tween(durationMillis = 200),

                    label = "now_playing_alpha"

                )

                if (nowPlayingAlpha > 0.01f) {

                    Text(

                        text = "Now Playing",

                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.5.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),

                        color = Color.White,

                        modifier = Modifier

                            .align(Alignment.Center)

                            .graphicsLayer { alpha = nowPlayingAlpha }

                    )

                }



            }

            var pendingShatterSkipJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
            val dispatchSkipWithShatterNormalMode: (() -> Unit) -> Unit = { skipAction ->
                pendingShatterSkipJob?.cancel()
                pendingShatterSkipJob = null
                pausedMediaIdInFullScreen = null
                val resetForShatter = shouldResetToNormalForTrackTransition(trackTransitionStyle, isCanvasMode)
                val needsRestore = resetForShatter && (mainContentState.isArtworkExpanded || isImmersive || mainContentState.isControlsHidden)
                if (needsRestore && !isReducedMotion) {
                    mainContentState.isControlsHidden = false
                    mainContentState.isArtworkExpanded = false
                    pendingShatterSkipJob = coroutineScope.launch {
                        kotlinx.coroutines.delay(SHATTER_NORMAL_PRE_SETTLE_MS)
                        skipAction()
                    }
                } else {
                    if (resetForShatter) {
                        mainContentState.isControlsHidden = false
                        mainContentState.isArtworkExpanded = false
                    }
                    skipAction()
                }
            }

            PlayerMainContent(

                st = mainContentState,

                hazeState = localHazeState,

                playbackState = playbackState,

                currentPositionFlow = currentPositionFlow,

                currentMediaItem = currentMediaItem,

                lyricsStyle = lyricsStyle,

                lyricsBlur = lyricsBlur,

                currentTitle = currentTitle,

                currentArtist = currentArtist,

                isLyricsLoading = isLyricsLoading,

                showBlurredCanvas = showBlurredCanvas,

                controlsOffsetY = controlsOffsetY,

                controlsAlpha = controlsAlpha,

                crossfadeLiveState = crossfadeLiveState,

                canvasPlayer = canvasPlayer,

                isImmersive = isImmersive,

                isCanvasActive = isCanvasActive,

                isCanvasMode = isCanvasMode,

                isCanvasMinimized = isCanvasMinimized,

                canvasMinimizeProgress = canvasMinimizeProgress,

                canvasFrameTickProvider = { canvasFrameHolder.frameTick },

                onWakeControls = {

                    mainContentState.isControlsHidden = false

                    mainContentState.interactionCounter++

                },

                onToggleCanvasImmersive = onToggleCanvasImmersive,

                onToggleArtworkImmersive = onToggleArtworkImmersive,

                onNext = { dispatchSkipWithShatterNormalMode(onNext) },

                onPrevious = { dispatchSkipWithShatterNormalMode(onPrevious) },

                onPlayPause = onPlayPause,

                onShuffleClick = onShuffleClick,

                onRepeatClick = onRepeatClick,

                transitionProgress = transitionProgress,

                lyricsAnimProgressProvider = lyricsAnimProgressProvider,
                isLyricsVisible = isLyricsVisible,

                onSeek = onSeek,

                onArtistClick = onArtistClick,

                onAlbumClick = onAlbumClick,

                onStartSleepTimer = onStartSleepTimer,

                onStartSleepTimerEndOfTrack = onStartSleepTimerEndOfTrack,

                onCancelSleepTimer = onCancelSleepTimer,
                isReducedMotion = isReducedMotion,
                isPlayerVisible = if (useUnifiedMorphSlots) true else isPlayerActive,
                useUnifiedMorphSlots = useUnifiedMorphSlots,
                expansionProgressProvider = expansionProgressProvider,
                isCircleEntryProvider = { morphController?.activeEntryMode == MiniPlayerEntryMode.CIRCLE },
                targetCoordinates = targetCoordinates,
                deckState = deckState,
                playerRootCoordsProvider = { playerRootCoordsHolder.value },
                actionViewModel = actionViewModel

            )

        } // closes top-level Column

        if (sharedControlsOverlay != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(16f)
            ) {
                sharedControlsOverlay()
            }
        }

        PlayerAlertBanner(
            mainContentState = mainContentState,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .zIndex(30f)
        )

    } // closes the draggable player content

    } // closes the player and separate collapse hit layer

    } // closes with(sharedTransitionScope)

    // Single permanent scrim below the header (zIndex 24) + permanently mounted header (zIndex 25)
    // so arrow-down and heart never reparent or unmount when popups (zIndex 26) open/close.
    if (popupScrimAlpha > 0.001f) {
        Box(
            Modifier
                .fillMaxSize()
                .zIndex(24f)
                .graphicsLayer { alpha = popupScrimAlpha }
                .background(Color.Black.copy(alpha = 0.45f))
        )
    }
    if (headerVisible) {
        Box(Modifier.fillMaxSize().zIndex(25f)) {
            headerContent()
        }
    }

    KeepAliveWhileDialogActive(visible = mainContentState.showPlaylistSheet) {
        PlayerAddToPlaylistDialog(
            visible = mainContentState.showPlaylistSheet,
            onDismiss = { mainContentState.showPlaylistSheet = false },
            hazeState = localHazeState,
            currentMediaItem = currentMediaItem,
            actionViewModel = actionViewModel,
            onAlert = mainContentState::showAlert,
            liquidSourceBounds = mainContentState.playlistTriggerBounds,
            onLiquidTriggerAlpha = { mainContentState.playlistTriggerAlpha = it },
            drawScrim = false,
            onScrimAlphaChanged = { playlistScrimAlpha = it },
            overlayZIndex = 26f,
        )
    }

    KeepAliveWhileDialogActive(visible = mainContentState.showMenuSheet) {
        PlayerMenuSheetDialog(
            showMenuSheet = mainContentState.showMenuSheet,
            onDismiss = { mainContentState.showMenuSheet = false },
            hazeState = localHazeState,
            playbackState = playbackState,
            currentMediaItem = currentMediaItem,
            onStartSleepTimer = onStartSleepTimer,
            onStartSleepTimerEndOfTrack = onStartSleepTimerEndOfTrack,
            onCancelSleepTimer = onCancelSleepTimer,
            actionViewModel = actionViewModel,
            onAlert = mainContentState::showAlert,
            liquidSourceBounds = mainContentState.menuTriggerBounds,
            onLiquidTriggerAlpha = { mainContentState.menuTriggerAlpha = it },
            drawScrim = false,
            onScrimAlphaChanged = { menuScrimAlpha = it },
            overlayZIndex = 26f,
        )
    }

    KeepAliveWhileDialogActive(visible = mainContentState.showQueueSheet) {
        PlayerQueueSheetDialog(
            showQueueSheet = mainContentState.showQueueSheet,
            onDismiss = { mainContentState.showQueueSheet = false },
            hazeState = localHazeState,
            playbackState = playbackState,
            onSkipToQueueItem = onSkipToQueueItem,
            onMoveQueueItem = onMoveQueueItem,
            onRemoveQueueItem = onRemoveQueueItem,
            liquidSourceBounds = mainContentState.queueTriggerBounds,
            onLiquidTriggerAlpha = { mainContentState.queueTriggerAlpha = it },
            drawScrim = false,
            onScrimAlphaChanged = { queueScrimAlpha = it },
            overlayZIndex = 26f,
        )
    }

    }

} // closes PlayerScreen fun (restored after queue-dialog extraction)

@Composable
private fun KeepAliveWhileDialogActive(
    visible: Boolean,
    exitGraceMs: Long = 500L,
    content: @Composable () -> Unit,
) {
    var keepAlive by remember { mutableStateOf(visible) }
    if (visible && !keepAlive) {
        keepAlive = true
    }
    if (keepAlive) {
        LaunchedEffect(visible) {
            if (!visible) {
                delay(exitGraceMs)
                keepAlive = false
            }
        }
        content()
    }
}



internal data class QueueUiEntry(
    val key: String,
    val timelineIndex: Int,
    val mediaItem: androidx.media3.common.MediaItem,
)

/**
 * Builds invariant occurrence-disambiguated keys (`mediaId#occ`) across a section of queue indices
 * so duplicate tracks never collide or recreate Compose rows while dragging.
 */
internal fun <T> buildQueueSectionEntries(
    queueItems: List<T>,
    indices: Iterable<Int>,
    idOf: (T) -> String,
): List<Triple<String, Int, T>> {
    val seenCounts = HashMap<String, Int>()
    val result = mutableListOf<Triple<String, Int, T>>()
    for (idx in indices) {
        val item = queueItems.getOrNull(idx) ?: continue
        val rawId = idOf(item)
        val occ = seenCounts[rawId] ?: 0
        seenCounts[rawId] = occ + 1
        result.add(Triple("$rawId#$occ", idx, item))
    }
    return result
}

internal fun buildQueueMediaEntries(
    queueItems: List<androidx.media3.common.MediaItem>,
    indices: Iterable<Int>,
): List<QueueUiEntry> =
    buildQueueSectionEntries(queueItems, indices) { it.queueEntryId() }
        .map { (key, idx, item) -> QueueUiEntry(key, idx, item) }

internal fun computeQueueEdgeScrollFactor(
    pointerY: Float,
    listHeight: Float,
    edgeZonePx: Float,
    canScrollUp: Boolean,
    canScrollDown: Boolean,
): Float {
    if (!pointerY.isFinite() || listHeight <= 1f || edgeZonePx <= 1f) return 0f
    return when {
        pointerY < edgeZonePx && canScrollUp -> -((edgeZonePx - pointerY.coerceAtLeast(0f)) / edgeZonePx).coerceIn(0f, 1f)
        pointerY > (listHeight - edgeZonePx) && canScrollDown -> ((pointerY - (listHeight - edgeZonePx)) / edgeZonePx).coerceIn(0f, 1f)
        else -> 0f
    }
}

/**
 * Checks whether the dragged item's live visual center crossed an adjacent visible neighbor midpoint
 * and returns `(targetPos, adjustedDragOffsetDelta)`.
 */
internal fun findQueueSwapStep(
    draggedOffset: Float,
    draggedSize: Float,
    dragDeltaY: Float,
    currentPos: Int,
    itemKeys: List<String>,
    visibleBounds: Map<String, Pair<Float, Float>>,
): Pair<Int, Float>? {
    if (currentPos !in itemKeys.indices) return null
    val visualCenterY = draggedOffset + dragDeltaY + (draggedSize * 0.5f)
    if (dragDeltaY > 0f && currentPos < itemKeys.lastIndex) {
        val nextKey = itemKeys[currentPos + 1]
        val next = visibleBounds[nextKey] ?: return null
        // Skip until LazyColumn re-measures updated neighbor order after a swap
        if (next.first <= draggedOffset) return null
        val nextCenterY = next.first + (next.second * 0.5f)
        if (visualCenterY > nextCenterY) {
            val stride = next.first - draggedOffset
            return (currentPos + 1) to (dragDeltaY - stride)
        }
    } else if (dragDeltaY < 0f && currentPos > 0) {
        val prevKey = itemKeys[currentPos - 1]
        val prev = visibleBounds[prevKey] ?: return null
        // Skip until LazyColumn re-measures updated neighbor order after a swap
        if (prev.first >= draggedOffset) return null
        val prevCenterY = prev.first + (prev.second * 0.5f)
        if (visualCenterY < prevCenterY) {
            val stride = draggedOffset - prev.first
            return (currentPos - 1) to (dragDeltaY + stride)
        }
    }
    return null
}

@Composable

fun QueueTrackItem(

    index: Int,

    mediaItem: androidx.media3.common.MediaItem,

    isPlaying: Boolean,

    isActive: Boolean,

    canReorder: Boolean = false,

    canSwipeRemove: Boolean = false,

    entryKey: Any = mediaItem.mediaId,

    isBeingDragged: Boolean = false,

    onDragStart: ((PointerId) -> Unit)? = null,

    onDragEnd: (() -> Unit)? = null,

    onDragCancel: (() -> Unit)? = null,

    onMoveUp: (() -> Unit)? = null,

    onMoveDown: (() -> Unit)? = null,

    onRemove: (() -> Unit)? = null,

    modifier: Modifier = Modifier,

    onClick: () -> Unit

) {

    val title = mediaItem.mediaMetadata.title?.toString() ?: "Unknown"

    val artist = mediaItem.mediaMetadata.artist?.toString() ?: "Unknown"

    val artworkUri = mediaItem.mediaMetadata.artworkUri?.toString() ?: ""

    val performHaptic = com.varun.obsidian.core.components.rememberObsidianHaptics()
    val density = LocalDensity.current
    val viewConfig = LocalViewConfiguration.current
    val scope = rememberCoroutineScope()
    val swipeOffsetX = remember(entryKey) { androidx.compose.animation.core.Animatable(0f) }
    var isActivelySwiping by remember(entryKey) { mutableStateOf(false) }
    var activeSwipeX by remember(entryKey) { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val currentSwipeX = if (isActivelySwiping) activeSwipeX else swipeOffsetX.value
    var rowWidthPx by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val swipeThresholdPx = (rowWidthPx * 0.28f).coerceAtLeast(with(density) { 86.dp.toPx() })
    val hasSwipeModifier = canSwipeRemove && !isActive && onRemove != null
    val canDismissBySwipe = hasSwipeModifier && !isBeingDragged
    val currentOnRemove by rememberUpdatedState(onRemove)
    val currentCanDismiss by rememberUpdatedState(canDismissBySwipe)

    val swipeHandleGuardPx = if (canReorder && !isActive) with(density) { 56.dp.toPx() } else 0f

    val rowSwipeModifier = if (hasSwipeModifier) {
        Modifier.pointerInput(entryKey, swipeHandleGuardPx) {
            val touchSlop = viewConfig.touchSlop
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                // Keep 2-line reorder handle strictly for up/down drag; only allow Left->Right swipe in tap-to-play area
                if (down.position.x < swipeHandleGuardPx) return@awaitEachGesture
                val tracker = androidx.compose.ui.input.pointer.util.VelocityTracker()
                tracker.addPosition(down.uptimeMillis, down.position)
                var totalDx = 0f
                var totalDy = 0f
                var isHorizontalSwiping = false
                var didCrossThreshold = false
                var dragX = 0f

                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            if (isHorizontalSwiping) {
                                change.consume()
                                val velX = tracker.calculateVelocity().x
                                val finalX = dragX
                                val w = rowWidthPx.coerceAtLeast(with(density) { 260.dp.toPx() })
                                val dismiss = finalX >= swipeThresholdPx || (velX > 450f && finalX > w * 0.12f)
                                isActivelySwiping = false
                                scope.launch {
                                    swipeOffsetX.snapTo(finalX)
                                    if (dismiss) {
                                        swipeOffsetX.animateTo(
                                            targetValue = w * 1.15f,
                                            animationSpec = tween(150, easing = FastOutSlowInEasing)
                                        )
                                        currentOnRemove?.invoke()
                                    } else {
                                        swipeOffsetX.animateTo(
                                            targetValue = 0f,
                                            animationSpec = spring(dampingRatio = 0.82f, stiffness = 420f)
                                        )
                                    }
                                }
                            }
                            break
                        }
                        if (!currentCanDismiss) {
                            if (!isHorizontalSwiping) break
                        }
                        val delta = change.positionChange()
                        totalDx += delta.x
                        totalDy += delta.y
                        tracker.addPosition(change.uptimeMillis, change.position)

                        if (!isHorizontalSwiping) {
                            if (totalDx > touchSlop * 0.55f && totalDx > abs(totalDy) * 1.02f) {
                                isHorizontalSwiping = true
                                isActivelySwiping = true
                                dragX = (totalDx - touchSlop * 0.35f).coerceAtLeast(0f)
                                activeSwipeX = dragX
                                change.consume()
                            } else if (abs(totalDy) > touchSlop * 1.15f && abs(totalDy) > abs(totalDx) * 1.25f) {
                                // Vertical scroll owns this gesture
                                break
                            } else if (totalDx < -touchSlop) {
                                // Only left-to-right swipe removes items
                                break
                            }
                        } else {
                            change.consume()
                            val maxSlide = (rowWidthPx.coerceAtLeast(with(density) { 280.dp.toPx() })) * 1.1f
                            dragX = (dragX + delta.x).coerceIn(0f, maxSlide)
                            activeSwipeX = dragX
                            val nowCrossed = dragX >= swipeThresholdPx
                            if (nowCrossed != didCrossThreshold) {
                                didCrossThreshold = nowCrossed
                                if (nowCrossed) {
                                    performHaptic(com.varun.obsidian.core.components.HapticProfile.CONFIRM)
                                }
                            }
                        }
                    }
                } catch (_: Throwable) {
                    isActivelySwiping = false
                    activeSwipeX = 0f
                    scope.launch { swipeOffsetX.snapTo(0f) }
                }
            }
        }
    } else Modifier

    Box(
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged { rowWidthPx = it.width.toFloat() }
            .then(rowSwipeModifier)
    ) {
        if (canSwipeRemove && !isActive) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(RoundedCornerShape(12.dp))
                    .graphicsLayer {
                        val frac = (currentSwipeX / swipeThresholdPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
                        alpha = frac
                    }
                    .background(
                        if (currentSwipeX >= swipeThresholdPx) Color(0xFFDC2626).copy(alpha = 0.42f)
                        else Color(0xFFDC2626).copy(alpha = 0.24f)
                    )
                    .padding(horizontal = 18.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.graphicsLayer {
                        val frac = (currentSwipeX / swipeThresholdPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
                        val s = 0.85f + 0.15f * frac
                        scaleX = s
                        scaleY = s
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteSweep,
                        contentDescription = "Remove from queue",
                        tint = Color(0xFFFCA5A5),
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "Remove",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = Color(0xFFFCA5A5)
                    )
                }
            }
        }

    Row(

        modifier = Modifier

            .fillMaxWidth()

            .graphicsLayer {
                if (canSwipeRemove && !isActive && currentSwipeX > 0f) {
                    val w = rowWidthPx.coerceAtLeast(1f)
                    translationX = currentSwipeX
                    alpha = (1f - (currentSwipeX / (w * 1.15f)) * 0.45f).coerceIn(0.15f, 1f)
                }
            }

            .clip(RoundedCornerShape(12.dp))

            .background(

                if (isBeingDragged) MaterialTheme.colorScheme.primary.copy(alpha = 0.24f)

                else if (isActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)

                else Color.Transparent

            )

            .then(

                if (isBeingDragged) Modifier.border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f), RoundedCornerShape(12.dp))

                else Modifier

            )

            .padding(
                start = if (canReorder && !isActive) 4.dp else 12.dp,
                end = 12.dp,
                top = 6.dp,
                bottom = 6.dp
            ),

        verticalAlignment = Alignment.CenterVertically

    ) {

        if (isActive) {

            Icon(

                imageVector = Icons.Rounded.MusicNote,

                contentDescription = null,

                tint = MaterialTheme.colorScheme.primary,

                modifier = Modifier.size(20.dp)

            )

            Spacer(modifier = Modifier.width(12.dp))

        } else if (canReorder) {

            val currentOnDragStart by rememberUpdatedState(onDragStart)

            val currentOnDragEnd by rememberUpdatedState(onDragEnd)

            val currentOnDragCancel by rememberUpdatedState(onDragCancel)

            var isHandlePressed by remember { mutableStateOf(false) }

            Box(

                modifier = Modifier

                    .size(52.dp)

                    .clip(CircleShape)

                    .pointerInput(entryKey) {
                        val touchSlop = viewConfig.touchSlop
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            isHandlePressed = true
                            var dragStarted = false
                            var pointerActive = true
                            val holdJob = scope.launch {
                                delay(95L)
                                if (pointerActive && !dragStarted) {
                                    dragStarted = true
                                    performHaptic(com.varun.obsidian.core.components.HapticProfile.DRAG_GRAB)
                                    currentOnDragStart?.invoke(down.id)
                                }
                            }

                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id }
                                    if (change == null || !change.pressed) {
                                        change?.consume()
                                        pointerActive = false
                                        holdJob.cancel()
                                        if (dragStarted) {
                                            dragStarted = false
                                            currentOnDragEnd?.invoke()
                                        }
                                        break
                                    }
                                    // Keep events consumed on the handle so LazyColumn scroll / row swipe never steal this gesture
                                    change.consume()
                                    if (!dragStarted) {
                                        val absDy = abs(change.position.y - down.position.y)
                                        val absDx = abs(change.position.x - down.position.x)
                                        if (absDy > touchSlop * 0.4f && absDy >= absDx) {
                                            holdJob.cancel()
                                            dragStarted = true
                                            performHaptic(com.varun.obsidian.core.components.HapticProfile.DRAG_GRAB)
                                            currentOnDragStart?.invoke(down.id)
                                        }
                                    }
                                }
                            } finally {
                                pointerActive = false
                                holdJob.cancel()
                                isHandlePressed = false
                                // Do not abort drag here: LazyColumn's Initial pass ends the drag on pointer release even if scrolled temporarily off-screen.
                                dragStarted = false
                            }
                        }
                    },

                contentAlignment = Alignment.Center

            ) {

                Icon(

                    imageVector = Icons.Rounded.DragHandle,

                    contentDescription = "Hold and drag to reorder track",

                    tint = if (isBeingDragged || isHandlePressed) MaterialTheme.colorScheme.primary else Color(0xFF9CA3AF),

                    modifier = Modifier.size(24.dp)

                )

            }

            Spacer(modifier = Modifier.width(4.dp))

        } else {

            Text(

                text = "$index",

                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),

                color = Color(0xFF4B5563),

                modifier = Modifier.width(24.dp)

            )

            Spacer(modifier = Modifier.width(8.dp))

        }

        // Isolate row click & squish from the 2-line drag handle; stationary outer Box intercepts Left->Right swipe over this area
        val isRowInteractive = !isBeingDragged && currentSwipeX <= 2f
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(10.dp))
                .pressableScale(enabled = isRowInteractive)
                .clickable(enabled = isRowInteractive, onClick = onClick)
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {



        Box(modifier = Modifier.size(48.dp)) {

            // Always drawn: local files report an artwork uri even when they have no embedded cover.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFF1E212E)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = Color.Gray, modifier = Modifier.size(20.dp))
            }
            if (artworkUri.isNotEmpty()) {
                val context = LocalContext.current
                AsyncImage(
                    model = remember(artworkUri) {
                        ArtworkUtils.buildFastThumbnailModel(context, artworkUri, 144)
                    },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(6.dp))
                )
            }
        }



        Spacer(modifier = Modifier.width(16.dp))



        Column(modifier = Modifier.weight(1f)) {

            Text(

                text = title,

                style = MaterialTheme.typography.bodyLarge.copy(

                    fontWeight = if (isActive) androidx.compose.ui.text.font.FontWeight.Bold else FontWeight.SemiBold,

                    color = if (isActive) MaterialTheme.colorScheme.primary else Color.White

                ),

                maxLines = 1,

                overflow = TextOverflow.Ellipsis

            )

            Spacer(modifier = Modifier.height(2.dp))

            Text(

                text = artist,

                style = MaterialTheme.typography.bodyMedium.copy(color = Color(0xFF9CA3AF)),

                maxLines = 1,

                overflow = TextOverflow.Ellipsis

            )

        }

        

        if (isActive && isPlaying) {

            Text(

                text = "Playing",

                style = MaterialTheme.typography.labelSmall.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),

                color = MaterialTheme.colorScheme.primary

            )

        }

        }

    }

    }

}



private const val SCROLL_LEAD_MIN_MS = 350L

private const val SCROLL_LEAD_MAX_MS = 500L



private fun scrollLead(lines: List<DynamicLyricLine>, positionMs: Long): Long {

    val current = lines.indexOfLast { it.timeMs <= positionMs }

    if (current < 0) return SCROLL_LEAD_MIN_MS

    val next = lines.getOrNull(current + 1) ?: return SCROLL_LEAD_MIN_MS

    val gap = next.timeMs - lines[current].endMs

    return gap.coerceIn(SCROLL_LEAD_MIN_MS, SCROLL_LEAD_MAX_MS)

}



@Composable

private fun ClassicInstrumentalWaveLine(

    startTimeMs: Long,

    untilMs: Long,

    livePositionMs: Long,

    onSeek: (Long) -> Unit,

    modifier: Modifier = Modifier

) {

    val isInterludeActive = livePositionMs in startTimeMs until untilMs

    val span = (untilMs - startTimeMs).coerceAtLeast(1L)

    val rawMusicProgress = ((livePositionMs - startTimeMs).toFloat() / span).coerceIn(0f, 1f)



    // Fluid real-time progress interpolation across audio clock ticks

    val musicProgress by animateFloatAsState(

        targetValue = rawMusicProgress,

        animationSpec = tween(durationMillis = 150, easing = LinearEasing),

        label = "wave_progress_${startTimeMs}"

    )



    // Fluid height allocation with gentle bounce

    val swell by animateFloatAsState(

        targetValue = if (isInterludeActive) 1f else 0f,

        animationSpec = spring(

            dampingRatio = 0.82f,

            stiffness = Spring.StiffnessMediumLow

        ),

        label = "wave_swell_${startTimeMs}"

    )



    if (swell > 0.005f) {

        // Continuous fluid wave motion scoped strictly to the visible/expanding interlude window

        val infiniteTransition = rememberInfiniteTransition(label = "wave_interlude_${startTimeMs}")

        val wavePhase by infiniteTransition.animateFloat(

            initialValue = 0f,

            targetValue = (2f * PI).toFloat(),

            animationSpec = infiniteRepeatable(

                animation = tween(durationMillis = 2200, easing = LinearEasing),

                repeatMode = RepeatMode.Restart

            ),

            label = "wave_phase_${startTimeMs}"

        )

        Box(

            contentAlignment = Alignment.CenterStart,

            modifier = modifier

                .fillMaxWidth()

                .height(42.dp * swell)

                .clipToBounds()

                .clickable(

                    interactionSource = remember { MutableInteractionSource() },

                    indication = null,

                    onClick = { onSeek(startTimeMs) }

                )

        ) {

            Canvas(

                modifier = Modifier

                    .width(170.dp)

                    .height(30.dp)

                    .graphicsLayer {

                        alpha = swell

                    }

            ) {

                // Wave line stretches from left to right as the music progresses, bounded at 170dp

                val headX = size.width * musicProgress

                if (headX <= 2f) return@Canvas



                val midY = size.height / 2f

                val waveAmplitude = 3.2.dp.toPx()

                val waveLength = 32.dp.toPx()



                val path = Path()

                var started = false

                val step = 1.5f

                var x = 0f

                while (x <= headX) {

                    val normalX = x / headX

                    // Smooth organic envelope: zero at boundaries so it anchors to baseline cleanly

                    val envelope = sqrt(sin(normalX * PI.toFloat()).coerceIn(0f, 1f))



                    // Dynamic multi-wave liquid undulation: wave crests breathe, ripple, and travel organically

                    val k1 = (x / waveLength) * 2f * PI.toFloat()

                    val wave1 = sin(k1 - wavePhase)

                    val wave2 = sin(2f * k1 - 2f * wavePhase + (PI.toFloat() / 4f)) * kotlin.math.cos(0.5f * k1 - wavePhase)

                    val combinedWave = wave1 * 0.75f + wave2 * 0.25f



                    val y = midY + combinedWave * waveAmplitude * envelope

                    if (!started) {

                        path.moveTo(x, y)

                        started = true

                    } else {

                        path.lineTo(x, y)

                    }

                    x += step

                }



                // Fog gradient stops: dissolves softly into mist at both ends (no hard cuts, no glowing tip dot)

                val leftFog = minOf(headX * 0.15f, 14.dp.toPx())

                val rightFog = minOf(headX * 0.35f, 28.dp.toPx()).coerceAtLeast(2f)



                val p0 = 0f

                val p1 = (leftFog / headX).coerceIn(0f, 0.25f)

                val p2 = ((headX - rightFog) / headX).coerceIn(p1, 0.95f)

                val p3 = 1f



                // Outer ambient fog bloom gradient

                val outerFogBrush = Brush.horizontalGradient(

                    colorStops = arrayOf(

                        p0 to Color.White.copy(alpha = 0f),

                        p1 to Color.White.copy(alpha = 0.22f * swell),

                        p2 to Color.White.copy(alpha = 0.22f * swell),

                        p3 to Color.White.copy(alpha = 0f)

                    ),

                    startX = 0f,

                    endX = headX

                )



                // Core luminous wave gradient (dissolves to 0 alpha at headX like fog)

                val coreFogBrush = Brush.horizontalGradient(

                    colorStops = arrayOf(

                        p0 to Color.White.copy(alpha = 0f),

                        p1 to Color.White.copy(alpha = 0.95f * swell),

                        p2 to Color.White.copy(alpha = 0.95f * swell),

                        p3 to Color.White.copy(alpha = 0f)

                    ),

                    startX = 0f,

                    endX = headX

                )



                // Outer luminous ambient glow (soft bloom)

                drawPath(

                    path = path,

                    brush = outerFogBrush,

                    style = Stroke(

                        width = 4.4.dp.toPx(),

                        cap = StrokeCap.Round,

                        join = StrokeJoin.Round

                    )

                )



                // Core crisp wave line

                drawPath(

                    path = path,

                    brush = coreFogBrush,

                    style = Stroke(

                        width = 1.8.dp.toPx(),

                        cap = StrokeCap.Round,

                        join = StrokeJoin.Round

                    )

                )

            }

        }

    }

}



@Composable

private fun ClassicBackingVocalView(

    backingLine: DynamicLyricLine,

    livePositionMs: Long,

    parentHighlightTransition: Float,

    onSeek: (Long) -> Unit,

    modifier: Modifier = Modifier

) {

    val backingStart = backingLine.timeMs

    val backingEnd = backingLine.endMs

    val isBackingSinging = livePositionMs in backingStart until backingEnd

    val isBackingPassed = livePositionMs >= backingEnd



    val backingTransition by animateFloatAsState(

        targetValue = if (isBackingSinging) 1f else 0f,

        animationSpec = tween(

            durationMillis = if (isBackingSinging) 320 else 550,

            easing = FastOutSlowInEasing

        ),

        label = "backing_transition_${backingStart}"

    )



    // Fluid blur-out as it gets off:

    // When active, blur is 0.dp. As it finishes, blur increases up to 6.dp, softly defocusing and blurring out!

    val blurRadius = ((1f - backingTransition) * 6f).coerceIn(0f, 6f).dp

    val backingDimAlpha = if (isBackingPassed) 0.30f else 0.22f

    val backingAlpha = (backingDimAlpha + (1f - backingDimAlpha) * backingTransition) * (0.35f + 0.65f * parentHighlightTransition)

    val density = LocalDensity.current.density



    Box(

        modifier = modifier

            .fillMaxWidth()

            .padding(start = 12.dp, top = 2.dp, bottom = 4.dp)

            .then(

                if (blurRadius > 0.1.dp) {

                    Modifier.blur(blurRadius, BlurredEdgeTreatment.Unbounded)

                } else Modifier

            )

            .graphicsLayer {

                alpha = backingAlpha

                translationX = 4f * density * backingTransition

            }

            .clickable(

                interactionSource = remember { MutableInteractionSource() },

                indication = null,

                onClick = { onSeek(backingStart) }

            )

    ) {

        Text(

            text = backingLine.text.trim(),

            style = MaterialTheme.typography.bodyMedium.copy(

                fontFamily = FontFamily.SansSerif,

                fontSize = 15.5.sp,

                fontStyle = FontStyle.Italic,

                fontWeight = FontWeight.Normal,

                lineHeight = 22.sp

            ),

            color = Color.White

        )

    }

}



@Composable

fun SyncedLyricsView(

    lyrics: List<com.varun.obsidian.core.music.LyricLine>,

    currentPositionFlow: kotlinx.coroutines.flow.StateFlow<Long>,

    playbackState: PlaybackState,

    onSeek: (Long) -> Unit,

    lyricsBlur: Boolean = true,

    isLoading: Boolean = false,

    syncedLyrics: Boolean = true,

    lyricsSourcesEmpty: Boolean = false,

    prioritizeSyllableSync: Boolean = true,

    currentSource: com.varun.obsidian.core.music.lyrics.LyricsSource? = null,

    displaySource: com.varun.obsidian.core.music.lyrics.LyricsSource? = null,

    lyricsProviderStates: Map<com.varun.obsidian.core.music.lyrics.LyricsSource, com.varun.obsidian.core.music.lyrics.LyricsProviderState> = emptyMap(),

    onSelectLyricsProvider: (com.varun.obsidian.core.music.lyrics.LyricsSource) -> Unit = {},

    onRefreshLyricsProviders: (() -> Unit)? = null,

    hazeState: dev.chrisbanes.haze.HazeState? = null,

    artworkUri: String? = null,

    modifier: Modifier = Modifier

) {

    val currentPosition by currentPositionFlow.collectAsStateWithLifecycle()

    val lyricsKey = remember(lyrics, displaySource) {

        if (lyrics.isEmpty()) "" else {
            val hasWordTimings = lyrics.any { it.words.isNotEmpty() && !it.wordsAreSynthetic }
            "${displaySource?.name}_${hasWordTimings}_${lyrics.size}_${lyrics.firstOrNull()?.startTimeMs}_${lyrics.firstOrNull()?.text}"
        }

    }



    val maxSongMs = remember(lyrics) {

        lyrics.maxOfOrNull { it.endTimeMs.coerceAtLeast(it.startTimeMs) } ?: Long.MAX_VALUE

    }



    val anchorClock = remember(lyricsKey) { com.varun.obsidian.core.music.lyrics.AnchorClock() }



    LaunchedEffect(currentPosition, playbackState.playbackSpeed, playbackState.isPlaying, lyricsKey) {

        val raw = currentPosition.coerceAtLeast(0L)

        if (maxSongMs == Long.MAX_VALUE || raw <= maxSongMs + 2000L) {

            anchorClock.reAnchor(raw, playbackState.playbackSpeed, playbackState.isPlaying)

        }

    }



    var livePositionMs by remember { mutableLongStateOf(currentPosition) }

    LaunchedEffect(playbackState.isPlaying) {

        if (playbackState.isPlaying) {

            while (true) {

                withFrameMillis {

                    livePositionMs = anchorClock.positionAt(System.nanoTime())

                }

            }

        } else {

            livePositionMs = currentPosition

        }

    }

    var isSyncedProviderExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(currentPosition) {

        if (!playbackState.isPlaying) {

            livePositionMs = currentPosition

        }

    }



    Box(

        modifier = modifier.fillMaxSize()

    ) {

        val isNotFound = (lyrics.size == 1 && (lyrics[0].text == "Lyrics not found for this track." || lyrics[0].text.startsWith("Lyrics unavailable"))) || (!isLoading && lyrics.isEmpty())

        if (isNotFound) {

            Column(

                modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),

                verticalArrangement = Arrangement.Center,

                horizontalAlignment = Alignment.CenterHorizontally

            ) {

                Icon(

                    Icons.Rounded.MusicNote, 

                    contentDescription = null, 

                    tint = Color.White.copy(alpha = 0.5f), 

                    modifier = Modifier.size(64.dp)

                )

                Spacer(modifier = Modifier.height(24.dp))

                Text(

                    when {

                        !syncedLyrics -> "Synced Lyrics Disabled"

                        lyricsSourcesEmpty -> "No Lyrics Sources Enabled"

                        else -> "No Lyrics Available"

                    },

                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Black),

                    color = Color.White

                )

                Spacer(modifier = Modifier.height(12.dp))

                Text(

                    when {

                        !syncedLyrics -> "Enable Synced Lyrics in Appearance Settings to follow lyrics along with music."

                        lyricsSourcesEmpty -> "Enable one or more lyrics sources in Settings to fetch synced lyrics."

                        else -> "No lyrics available from this provider. Try switching providers below."

                    },

                    style = MaterialTheme.typography.bodyLarge,

                    color = Color(0xFF6B7280),

                    textAlign = TextAlign.Center

                )

            }

        } else if (isLoading) {

            val infiniteTransition = rememberInfiniteTransition(label = "shimmer")

            val shimmerAlpha by infiniteTransition.animateFloat(

                initialValue = 0.22f,

                targetValue = 0.65f,

                animationSpec = infiniteRepeatable(

                    animation = tween(850, easing = FastOutSlowInEasing),

                    repeatMode = RepeatMode.Reverse

                ),

                label = "shimmer_alpha"

            )

            val skeletonFractions = remember { listOf(0.85f, 0.65f, 0.92f, 0.50f, 0.78f, 0.60f) }

            Column(

                modifier = Modifier.fillMaxSize().padding(horizontal = 28.dp),

                verticalArrangement = Arrangement.Center

            ) {

                skeletonFractions.forEachIndexed { index, fraction ->

                    Box(

                        modifier = Modifier

                            .fillMaxWidth(fraction)

                            .height(34.dp)

                            .alpha(shimmerAlpha)

                            .clip(RoundedCornerShape(12.dp))

                            .background(Color.White)

                    )

                    if (index < skeletonFractions.lastIndex) {

                        Spacer(modifier = Modifier.height(24.dp))

                    }

                }

            }

        } else {

            // Rich swept lyric lines mapping with exact instrumental break gap injection

            val dynamicLines = remember(lyricsKey, prioritizeSyllableSync) {

                if (lyrics.isEmpty()) emptyList()

                else {

                    val sanitized = if (!prioritizeSyllableSync) {

                        lyrics.map { if (it.wordsAreSynthetic) it.copy(words = emptyList()) else it }

                    } else lyrics

                    sanitized.toDynamicLyricLines().withInstrumentalGaps()

                }

            }



            val isSynced = remember(dynamicLines) { dynamicLines.any { it.timeMs > 0 } }



            // Active lyric rows logic (handles multi-row held notes and concurrent overlapping vocals)

            val activeRows by remember(dynamicLines, isSynced) {

                derivedStateOf {

                    if (!isSynced || dynamicLines.isEmpty()) emptyList()

                    else activeLyricRows(dynamicLines, livePositionMs)

                }

            }



            val scrollLine = activeRows.firstOrNull() ?: -1



            // Lead auto-scrolling logic (anticipates next line with 350-500ms lead time)

            val leadLine by remember(dynamicLines, isSynced) {

                derivedStateOf {

                    if (!isSynced || dynamicLines.isEmpty()) -1

                    else {

                        val now = livePositionMs

                        activeLyricRows(dynamicLines, now + scrollLead(dynamicLines, now)).firstOrNull() ?: -1

                    }

                }

            }



            val focusLine = if (leadLine >= 0) leadLine else scrollLine



            val listState = rememberLazyListState()

            val interactionSource = listState.interactionSource

            var isUserDragging by remember { mutableStateOf(false) }



            // Distinguishes genuine user touch drag from programmatic auto-scroll (never self-locks)

            LaunchedEffect(interactionSource) {

                interactionSource.interactions.collect { interaction ->

                    when (interaction) {

                        is DragInteraction.Start -> {

                            isUserDragging = true

                        }

                        is DragInteraction.Stop,

                        is DragInteraction.Cancel -> {

                            delay(3500)

                            isUserDragging = false

                        }

                    }

                }

            }



            // Initial positioning on lyrics load or track switch

            var hasInitiallyPlaced by remember(lyricsKey) { mutableStateOf(false) }

            LaunchedEffect(lyricsKey) {

                if (dynamicLines.isNotEmpty() && isSynced && !hasInitiallyPlaced) {

                    val initialIdx = focusLine.coerceAtLeast(0)

                    listState.scrollToItem((initialIdx - 1).coerceAtLeast(0), 0)

                    hasInitiallyPlaced = true

                }

            }



            // Continuous gliding auto-scroll centering focus line at ~38% viewport height

            LaunchedEffect(focusLine, isUserDragging, isSynced) {

                if (!isSynced || isUserDragging || dynamicLines.isEmpty() || focusLine !in dynamicLines.indices) {

                    return@LaunchedEffect

                }



                delay(20)



                val layoutInfo = listState.layoutInfo

                val visibleItems = layoutInfo.visibleItemsInfo

                val viewportHeight = layoutInfo.viewportSize.height.toFloat()

                if (viewportHeight <= 0f) return@LaunchedEffect



                val goldenCenter = viewportHeight * 0.38f

                val targetItem = visibleItems.find { it.index == focusLine }



                if (targetItem != null) {

                    val itemCenter = targetItem.offset + targetItem.size / 2f

                    val scrollDelta = itemCenter - goldenCenter

                    if (abs(scrollDelta) > 4f) {

                        listState.animateScrollBy(

                            value = scrollDelta,

                            animationSpec = spring(

                                dampingRatio = 0.88f,

                                stiffness = 110f

                            )

                        )

                    }

                } else {

                    val targetIndex = (focusLine - 1).coerceAtLeast(0)

                    listState.animateScrollToItem(targetIndex, scrollOffset = 0)

                    val itemNow = listState.layoutInfo.visibleItemsInfo.find { it.index == focusLine }

                    if (itemNow != null) {

                        val delta = (itemNow.offset + itemNow.size / 2f) - goldenCenter

                        if (abs(delta) > 4f) {

                            listState.animateScrollBy(

                                value = delta,

                                animationSpec = spring(

                                    dampingRatio = 0.88f,

                                    stiffness = 110f

                                )

                            )

                        }

                    }

                }

            }



            val density = LocalDensity.current.density
            val lyricsConfig = LocalConfiguration.current
            val isLyricsLandscape = lyricsConfig.screenWidthDp > lyricsConfig.screenHeightDp
            val lyricsLayoutDir = LocalLayoutDirection.current
            val lyricsHorizSafe = WindowInsets.displayCutout.union(WindowInsets.navigationBars).asPaddingValues()
            val lyricsSafeStart = if (isLyricsLandscape) lyricsHorizSafe.calculateStartPadding(lyricsLayoutDir) else 0.dp
            val lyricsSafeEnd = if (isLyricsLandscape) lyricsHorizSafe.calculateEndPadding(lyricsLayoutDir) else 0.dp

            androidx.compose.foundation.lazy.LazyColumn(

                state = listState,

                modifier = Modifier
                    .fillMaxSize()
                    .then(if (hazeState != null) Modifier.backdropSource(hazeState, zIndex = 2f) else Modifier),

                contentPadding = PaddingValues(

                    top = if (isLyricsLandscape) 64.dp else 100.dp,

                    bottom = if (isLyricsLandscape) 140.dp else 240.dp,

                    start = 28.dp + lyricsSafeStart,

                    end = 28.dp + lyricsSafeEnd

                ),

                verticalArrangement = Arrangement.spacedBy(16.dp)

            ) {

                itemsIndexed(

                    items = dynamicLines,

                    key = { index, line -> if (line.isGap) "gap_${line.timeMs}_${index}" else "${index}_${line.timeMs}" }

                ) { index, line ->

                    if (line.isGap) {

                        val until = dynamicLines.getOrNull(index + 1)?.timeMs ?: line.endMs

                        ClassicInstrumentalWaveLine(

                            startTimeMs = line.timeMs,

                            untilMs = until,

                            livePositionMs = livePositionMs,

                            onSeek = onSeek,

                            modifier = Modifier.padding(vertical = 4.dp, horizontal = 2.dp)

                        )

                    } else {

                        val trimmed = line.text.trim()

                        val backingLine = line.background



                        if (trimmed.isNotEmpty() || backingLine != null) {

                            val isActive = isSynced && index in activeRows

                            val isPassed = isSynced && index < focusLine && !isActive



                            val distance = abs(index - (activeRows.firstOrNull() ?: focusLine))

                            val restingDimAlpha = when (distance) {

                                0 -> 0.38f

                                1 -> 0.35f

                                2 -> 0.30f

                                else -> 0.25f

                            }



                            // Smooth highlight ease-out: 600ms luxurious fade when highlight gets off, 380ms bloom on new line

                            val highlightTransition by animateFloatAsState(

                                targetValue = if (isActive) 1f else 0f,

                                animationSpec = tween(

                                    durationMillis = if (isActive) 380 else 600,

                                    easing = FastOutSlowInEasing

                                ),

                                label = "highlight_transition_${index}"

                            )



                            val currentLineAlpha = restingDimAlpha + (1.0f - restingDimAlpha) * highlightTransition

                            val lineScale = 1.0f + 0.02f * highlightTransition

                            val lineShiftDp = 6.dp * highlightTransition



                            Box(

                                modifier = Modifier

                                    .fillMaxWidth()

                                    .animateContentSize(

                                        animationSpec = spring(

                                            dampingRatio = 0.85f,

                                            stiffness = Spring.StiffnessMediumLow

                                        )

                                    )

                                    .graphicsLayer {

                                        scaleX = lineScale

                                        scaleY = lineScale

                                        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f)

                                    }

                                    .padding(start = lineShiftDp, end = 12.dp)

                                    .padding(vertical = 4.dp)

                            ) {

                                Column(modifier = Modifier.fillMaxWidth()) {

                                    if (line.isWordSynced) {

                                        // Word-synced line (swept highlight with fluid continuous animation)

                                        FlowRow(

                                            modifier = Modifier.fillMaxWidth(),

                                            horizontalArrangement = Arrangement.Start,

                                            verticalArrangement = Arrangement.spacedBy(6.dp)

                                        ) {

                                            line.words.forEach { word ->

                                                val startMs = word.startMs

                                                val endMs = word.endMs

                                                val duration = (endMs - startMs).coerceAtLeast(1L)

                                                val settleDurationMs = 260L

                                                val timeSinceEnd = livePositionMs - endMs



                                                val isSinging = isActive && livePositionMs in startMs until endMs

                                                val isSettling = isActive && timeSinceEnd in 0L..settleDurationMs

                                                val isDone = livePositionMs >= (endMs + settleDurationMs) || (isPassed && !isActive)



                                                // Smooth continuous ease-in during singing (first 75ms or 25% of word)

                                                val inDuration = minOf(75f, duration * 0.25f).coerceAtLeast(1f)

                                                val inProgress = if (isSinging) {

                                                    ((livePositionMs - startMs).toFloat() / inDuration).coerceIn(0f, 1f)

                                                } else if (livePositionMs >= endMs) 1f else 0f

                                                val easeIn = sin(inProgress * (PI.toFloat() / 2f))



                                                // Smooth continuous quadratic decay during settling (starts at 1.0 at endMs, decays to 0.0)

                                                val settleDecay = if (isSettling) {

                                                    val t = 1f - (timeSinceEnd.toFloat() / settleDurationMs).coerceIn(0f, 1f)

                                                    t * t

                                                } else 0f



                                                val wordActivity = if (isSinging) {

                                                    easeIn

                                                } else if (isSettling) {

                                                    settleDecay

                                                } else 0f



                                                val floatY = -2.4f * wordActivity * highlightTransition

                                                val scale = 1f + 0.03f * wordActivity * highlightTransition

                                                val glowAlpha = 0.08f * wordActivity * highlightTransition



                                                // Word alpha: starts at 0.38f, glides continuously to 1.0f as sung, stays 1.0f when settling/done

                                                val wordProgress = if (isSinging) {

                                                    ((livePositionMs - startMs).toFloat() / duration).coerceIn(0f, 1f)

                                                } else if (livePositionMs >= endMs) 1f else 0f



                                                val wordBaseAlpha = when {

                                                    isSinging -> 0.38f + 0.62f * wordProgress

                                                    isSettling || isDone || livePositionMs >= endMs -> 1.0f

                                                    else -> 0.38f

                                                }

                                                val wordAlpha = wordBaseAlpha * currentLineAlpha



                                                Box(

                                                    modifier = Modifier

                                                        .graphicsLayer {

                                                            translationY = floatY * density

                                                            scaleX = scale

                                                            scaleY = scale

                                                            alpha = wordAlpha

                                                        }

                                                        .clip(RoundedCornerShape(6.dp))

                                                        .drawBehind {

                                                            if (glowAlpha > 0.002f) {

                                                                drawRoundRect(

                                                                    color = Color.White.copy(alpha = glowAlpha),

                                                                    cornerRadius = CornerRadius(6f * density, 6f * density)

                                                                )

                                                            }

                                                        }

                                                        .clickable(

                                                            interactionSource = remember { MutableInteractionSource() },

                                                            indication = null,

                                                            onClick = { onSeek(startMs) }

                                                        )

                                                        .padding(horizontal = 2.dp, vertical = 2.dp)

                                                ) {

                                                    Text(

                                                        text = word.text,

                                                        style = MaterialTheme.typography.bodyLarge.copy(

                                                            fontFamily = FontFamily.SansSerif,

                                                            fontSize = 19.5.sp,

                                                            fontWeight = FontWeight.Normal,

                                                            lineHeight = 28.sp,

                                                        ),

                                                        color = Color.White

                                                    )

                                                }

                                            }

                                        }

                                    } else {

                                        // Whole-line synced (line-synced: entire line highlights together)

                                        val words = remember(line.text) {

                                            line.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

                                        }

                                        FlowRow(

                                            modifier = Modifier

                                                .fillMaxWidth()

                                                .clickable(

                                                    interactionSource = remember { MutableInteractionSource() },

                                                    indication = null,

                                                    onClick = { if (isSynced && line.timeMs >= 0) onSeek(line.timeMs) }

                                                ),

                                            horizontalArrangement = Arrangement.Start,

                                            verticalArrangement = Arrangement.spacedBy(6.dp)

                                        ) {

                                            words.forEach { wordText ->

                                                Text(

                                                    text = wordText,

                                                    style = MaterialTheme.typography.bodyLarge.copy(

                                                        fontFamily = FontFamily.SansSerif,

                                                        fontSize = 19.5.sp,

                                                        fontWeight = FontWeight.Normal,

                                                        lineHeight = 28.sp,

                                                    ),

                                                    color = Color.White.copy(alpha = currentLineAlpha),

                                                    modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp)

                                                )

                                            }

                                        }

                                    }



                                    // Background vocal / ad-lib (background vocal styling)

                                    if (backingLine != null) {

                                        ClassicBackingVocalView(

                                            backingLine = backingLine,

                                            livePositionMs = livePositionMs,

                                            parentHighlightTransition = highlightTransition,

                                            onSeek = onSeek

                                        )

                                    }

                                }

                            }

                        }

                    }

                }

            }



            if (isSyncedProviderExpanded) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { isSyncedProviderExpanded = false }
                        )
                        .zIndex(19f)
                )
            }

            Box(

                modifier = Modifier

                    .align(Alignment.BottomCenter)

                    .navigationBarsPadding()

                    .landscapeSafeHorizontalPadding()

                    .padding(bottom = if (isLyricsLandscape) 12.dp else 24.dp)

                    .zIndex(20f)

            ) {

                LyricsProviderPill(

                    currentSource = currentSource,

                    displaySource = displaySource ?: currentSource,

                    states = lyricsProviderStates,

                    isExpanded = isSyncedProviderExpanded,

                    isLoading = isLoading,

                    onExpandedChange = { isSyncedProviderExpanded = it },

                    onSelectSource = onSelectLyricsProvider,

                    onRefreshAll = onRefreshLyricsProviders,

                    artworkUri = artworkUri,

                    hazeState = hazeState

                )

            }

        }

    }

}





/**

 * Gap threshold for a genuine instrumental stretch (ms). Real lyrical pauses between

 * sung lines are typically 0.5–2.5s; anything at or beyond this is a deliberate

 * instrumental section (solos, breakdowns, intros/outros).

 */



private fun getOrSynthesizeWords(

    line: com.varun.obsidian.core.music.LyricLine,

    nextLineStartMs: Long

): List<com.varun.obsidian.core.music.LyricWord> {

    if (line.words.isNotEmpty()) return line.words

    val tokens = line.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

    if (tokens.isEmpty()) return emptyList()

    val lineStart = line.startTimeMs

    val estimatedDuration = (tokens.size * 320L + line.text.length * 40L).coerceIn(1200L, 5000L)

    val effectiveEnd = if (line.endTimeMs > lineStart + 400L) {

        line.endTimeMs

    } else if (nextLineStartMs > lineStart) {

        minOf(nextLineStartMs - 150L, lineStart + estimatedDuration).coerceAtLeast(lineStart + 600L)

    } else {

        lineStart + estimatedDuration

    }

    val totalDuration = (effectiveEnd - lineStart).coerceAtLeast(tokens.size * 140L)

    val weights = tokens.map { it.length.coerceAtLeast(1) + 1.5f }

    val totalWeight = weights.sum()

    var curStart = lineStart

    return tokens.mapIndexed { idx, token ->

        val weight = weights[idx]

        val wordDuration = if (idx == tokens.lastIndex) {

            effectiveEnd - curStart

        } else {

            ((totalDuration * weight) / totalWeight).toLong().coerceAtLeast(120L)

        }

        val end = (curStart + wordDuration).coerceAtMost(effectiveEnd)

        val word = com.varun.obsidian.core.music.LyricWord(token, curStart, end)

        curStart = end

        word

    }

}



internal const val INSTRUMENTAL_GAP_THRESHOLD_MS = 4_000L



/**

 * Inserts explicit interlude lines into [lines] wherever two consecutive VOCAL anchor

 * lines are separated by at least [INSTRUMENTAL_GAP_THRESHOLD_MS] of REAL timestamp space.

 *

 * Contract:

 *  - Pure function of the input timestamps: the interlude spans exactly [prevEnd, nextStart]

 *    as the provider timed them. Nothing is stretched, shifted or estimated.

 *  - NOTHING is dropped: provider interludes (". . ." markers), background vocals and

 *    songwriter lines all pass through verbatim. A provider interlude already models its

 *    stretch, so it resets the anchor (no duplicate synthesized gap over the same span).

 *  - Background/songwriter lines never anchor the vocal timeline (they ride across gaps)

 *    but they are preserved in place.

 *  - Idempotent: running it on its own output yields the identical list (the synthesized

 *    interlude is a provider-style interlude, so it resets the anchor on the second pass).

 */

internal fun synthesizeInstrumentalGaps(

    lines: List<com.varun.obsidian.features.player.fluid.models.Line>

): List<com.varun.obsidian.features.player.fluid.models.Line> {

    if (lines.size < 2) return lines

    val out = ArrayList<com.varun.obsidian.features.player.fluid.models.Line>(lines.size + 4)

    var previousVocalEnd: Long? = null

    for (line in lines) {

        val isVocalAnchor = !line.isInterlude && !line.isSongwriter && !line.isBackground && line.words.isNotEmpty()

        if (isVocalAnchor) {

            val prevEnd = previousVocalEnd

            if (prevEnd != null) {

                val gap = line.startMs - prevEnd

                if (gap >= INSTRUMENTAL_GAP_THRESHOLD_MS) {

                    out += com.varun.obsidian.features.player.fluid.models.Line(

                        words = emptyList(),

                        startMs = prevEnd,

                        isInterlude = true,

                        interludeEndMs = line.startMs

                    )

                }

            }

            out += line

            previousVocalEnd = line.endMs

        } else {

            out += line

            if (line.isInterlude) {

                // Provider-marked stretch: the gap is already represented; do not synthesize

                // a duplicate interlude over the same span.

                previousVocalEnd = null

            }

            // background/songwriter lines leave the anchor untouched.

        }

    }

    return out

}



@Composable

private fun PlayerProgressRow(

    currentPositionFlow: kotlinx.coroutines.flow.StateFlow<Long>,

    duration: Long,

    isPlaying: Boolean,

    isBuffering: Boolean,

    onSeek: (Long) -> Unit,

    progressBarStyle: String,

    musicQuality: String,

    mediaId: String? = null,

    audioQualityMap: Map<String, com.varun.obsidian.core.audio.AudioQuality> = emptyMap(),

    userPreferencesManager: com.varun.obsidian.core.data.local.UserPreferencesManager,

    crossfadeCoordinator: com.varun.obsidian.core.playback.CrossfadeCoordinator,

    dspManager: com.varun.obsidian.core.audio.dsp.JadooDspManager,

    showAudioPipelineDialog: Boolean = false,

    onShowAudioPipelineDialogChange: ((Boolean) -> Unit)? = null,

    onSliderBoundsChanged: ((LayoutCoordinates) -> Unit)? = null,

    isReducedMotion: Boolean = false,

    isPlayerVisible: Boolean = true

) {

    if (showAudioPipelineDialog) {

        AudioPipelineDialog(

            userPreferencesManager = userPreferencesManager,

            crossfadeCoordinator = crossfadeCoordinator,

            dspManager = dspManager,

            onDismiss = { onShowAudioPipelineDialogChange?.invoke(false) }

        )

    }



    fun formatTime(ms: Long): String {

        if (ms <= 0 && isBuffering) return "--:--"

        val totalSeconds = ms / 1000

        val minutes = totalSeconds / 60

        val seconds = totalSeconds % 60

        return String.format("%02d:%02d", minutes, seconds)

    }

    val currentPosition by if (isPlayerVisible) {
        currentPositionFlow.collectAsStateWithLifecycle()
    } else {
        remember(currentPositionFlow) { mutableLongStateOf(currentPositionFlow.value) }
    }

    val crossfadeState by crossfadeCoordinator.crossfadeState.collectAsStateWithLifecycle()

    val mixBlend = crossfadeCoordinator.mixBlend.collectAsStateWithLifecycle()

    val mixPulse = rememberMixPulse(mixBlend = { mixBlend.value }, enabled = !isReducedMotion && isPlayerVisible)

    val isMixing = crossfadeState.isCrossfading && crossfadeState.isAutomix

    

    val sliderProgress = if (duration > 0) {

        (currentPosition.toFloat() / duration.toFloat()).coerceIn(0f, 1f)

    } else 0f



    Column(modifier = Modifier.fillMaxWidth()) {

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coords -> onSliderBoundsChanged?.invoke(coords) }
        ) {
            com.varun.obsidian.core.components.ObsidianSlider(
                value = sliderProgress,
                onValueChange = { progress ->
                    if (duration > 0) onSeek((progress * duration).toLong())
                },
                wavy = progressBarStyle != "Linear",
                animateWave = com.varun.obsidian.core.components.shouldAnimateSquigglySlider(
                    isPlaying = isPlaying,
                    isBuffering = isBuffering,
                    isReducedMotion = isReducedMotion,
                    isPlayerVisible = isPlayerVisible,
                ),
                reducedMotion = isReducedMotion,
                enabled = duration > 0,
                activeColor = Color.White,
                inactiveColor = Color.White.copy(alpha = 0.23f),
                thumbColor = Color.White,
                transitionWindow = crossfadeState.transitionWindow,
                mixPulse = mixPulse,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(modifier = Modifier.height(4.dp))

        Box(

            modifier = Modifier

                .fillMaxWidth()

                .heightIn(min = 32.dp),

            contentAlignment = Alignment.Center

        ) {

            Row(

                modifier = Modifier.fillMaxWidth(),

                horizontalArrangement = Arrangement.SpaceBetween,

                verticalAlignment = Alignment.CenterVertically

            ) {

                Text(

                    formatTime(currentPosition),

                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),

                    color = Color.White.copy(alpha = 0.5f)

                )

                

                Text(

                    if (duration <= 0L) "--:--" else "-" + formatTime(duration - currentPosition),

                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),

                    color = Color.White.copy(alpha = 0.5f)

                )

            }

            

            val trackAudioQuality = remember(mediaId, audioQualityMap) { mediaId?.let { audioQualityMap[it] } }



            Box(

                modifier = Modifier

                    .align(Alignment.Center)

                    .graphicsLayer { alpha = 1f - mixPulse.cover },

                contentAlignment = Alignment.Center

            ) {

                PlaybackQualityLabel(

                    mediaId = mediaId,

                    isBuffering = isBuffering,

                    userPreferencesManager = userPreferencesManager,

                    crossfadeCoordinator = crossfadeCoordinator,

                    trackAudioQuality = trackAudioQuality,

                    onClick = { if (mixPulse.cover <= 0.05f) onShowAudioPipelineDialogChange?.invoke(true) }

                )

            }



            val mixingShown by remember { derivedStateOf { mixPulse.cover > 0f } }

            if (mixingShown) {

                Text(

                    text = "Mixing",

                    modifier = Modifier

                        .align(Alignment.Center)

                        .graphicsLayer { alpha = mixPulse.cover * mixPulse.alpha(1f, restShare = 0.5f) },

                    style = MaterialTheme.typography.labelMedium.copy(

                        fontWeight = FontWeight.SemiBold,

                        fontSize = 12.sp,

                        letterSpacing = 0.5.sp

                    ),

                    color = Color.White.copy(alpha = 0.85f),

                    maxLines = 1

                )

            }

        }

    }

}



@Composable

private fun NonInlineBlock(content: @Composable () -> Unit) {

    content()

}















@Composable

fun InteractiveArtistText(

    artistString: String,

    onArtistClick: (String) -> Unit,

    fontSize: androidx.compose.ui.unit.TextUnit = 18.sp,

    modifier: Modifier = Modifier

) {

    val artists = artistString.split(",").map { it.trim() }.filter { it.isNotEmpty() }

    var expanded by remember { mutableStateOf(false) }



    if (artists.isEmpty()) {

        Text(

            text = "Unknown",

            style = MaterialTheme.typography.titleMedium.copy(

                fontWeight = FontWeight.Medium,

                fontSize = fontSize

            ),

            color = Color.White.copy(alpha = 0.7f),

            maxLines = 1,

            overflow = TextOverflow.Ellipsis,

            modifier = modifier

        )

        return

    }



    if (artists.size <= 2) {

        Row(

            verticalAlignment = Alignment.CenterVertically,

            modifier = modifier.fillMaxWidth()

        ) {

            artists.forEachIndexed { index, artist ->

                Text(

                    text = artist,

                    style = MaterialTheme.typography.titleMedium.copy(

                        fontWeight = FontWeight.Medium,

                        fontSize = fontSize

                    ),

                    color = Color.White.copy(alpha = 0.7f),

                    maxLines = 1,

                    overflow = TextOverflow.Ellipsis,

                    modifier = Modifier

                        .clickable(

                            interactionSource = remember { MutableInteractionSource() },

                            indication = null

                        ) { onArtistClick(artist) }

                )

                if (index < artists.size - 1) {

                    Text(

                        text = ", ",

                        style = MaterialTheme.typography.titleMedium.copy(

                            fontWeight = FontWeight.Medium,

                            fontSize = fontSize

                        ),

                        color = Color.White.copy(alpha = 0.7f)

                    )

                }

            }

        }

    } else {

        val displayStr = artists.take(2).joinToString(", ") + "..."

        

        Box(modifier = modifier) {

            Text(

                text = displayStr,

                style = MaterialTheme.typography.titleMedium.copy(

                    fontWeight = FontWeight.Medium,

                    fontSize = fontSize

                ),

                color = Color.White.copy(alpha = 0.7f),

                maxLines = 1,

                overflow = TextOverflow.Ellipsis,

                modifier = Modifier

                    .clickable(

                        interactionSource = remember { MutableInteractionSource() },

                        indication = null

                    ) { expanded = true }

                    .padding(vertical = 4.dp)

            )



            DropdownMenu(

                expanded = expanded,

                onDismissRequest = { expanded = false },

                modifier = Modifier

                    .background(Color(0xFF1E2028).copy(alpha = 0.98f))

                    .padding(4.dp)

            ) {

                artists.forEach { artist ->

                    DropdownMenuItem(

                        text = {

                            Row(verticalAlignment = Alignment.CenterVertically) {

                                

                                Text(

                                    text = artist,

                                    color = Color.White,

                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium)

                                )

                            }

                        },

                        onClick = {

                            expanded = false

                            onArtistClick(artist)

                        }

                    )

                }

            }

        }

    }

}/**

 * Extracted from PlayerScreen to keep that composable under the ART verifier's

 * method-size limit (VerifyError on class load for very large methods).

 */

@Composable

private fun PlayerQueueSheetDialog(

    showQueueSheet: Boolean,

    onDismiss: () -> Unit,

    hazeState: dev.chrisbanes.haze.HazeState,

    playbackState: PlaybackState,

    onSkipToQueueItem: (Int) -> Unit,

    onMoveQueueItem: ((Int, Int) -> Unit)?,

    onRemoveQueueItem: ((Int) -> Unit)? = null,

    liquidSourceBounds: androidx.compose.ui.geometry.Rect? = null,

    onLiquidTriggerAlpha: ((Float) -> Unit)? = null,

    betweenScrimAndCard: (@Composable () -> Unit)? = null,

    onOverlayMountedChanged: ((Boolean) -> Unit)? = null,

    drawScrim: Boolean = true,

    onScrimAlphaChanged: ((Float) -> Unit)? = null,

    overlayZIndex: Float = 24f

) {

    com.varun.obsidian.core.components.ObsidianDialog(

        visible = showQueueSheet,

        onDismissRequest = onDismiss,

        showButtons = false,

        useDialogWindow = false,

        hazeState = hazeState,

        liquidSourceBounds = liquidSourceBounds,

        liquidAnchorEdge = LiquidAnchorEdge.BOTTOM_CENTER,

        onLiquidTriggerAlpha = onLiquidTriggerAlpha,

        betweenScrimAndCard = betweenScrimAndCard,

        onOverlayMountedChanged = onOverlayMountedChanged,

        drawScrim = drawScrim,

        onScrimAlphaChanged = onScrimAlphaChanged,

        overlayZIndex = overlayZIndex,

        liquidTriggerContent = {
            val compactDeck = LocalConfiguration.current.let {
                it.screenWidthDp > it.screenHeightDp && it.screenHeightDp < 480
            }
            Icon(
                painter = androidx.compose.ui.res.painterResource(com.varun.obsidian.R.drawable.ic_player_queue),
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.8f),
                modifier = Modifier.size(if (compactDeck) 22.dp else 24.dp),
            )
        },

        modifier = Modifier.fillMaxWidth(0.9f).fillMaxHeight(
            if (LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }) 0.70f else 0.76f
        )

    ) {

        Column(

            modifier = Modifier.fillMaxSize()

        ) {

            Row(

                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),

                horizontalArrangement = Arrangement.SpaceBetween,

                verticalAlignment = Alignment.CenterVertically

            ) {

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {

                    Text(

                        text = "Queue",

                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Black, fontSize = 22.sp),

                        color = Color.White

                    )

                    Text(

                        text = "${androidx.compose.ui.res.pluralStringResource(com.varun.obsidian.R.plurals.refactor_tracks_count, playbackState.queueItems.size, playbackState.queueItems.size)} in queue",

                        style = MaterialTheme.typography.labelMedium,

                        color = Color(0xFF9CA3AF)

                    )

                }

                Box(

                    modifier = Modifier

                        .size(34.dp)

                        .clip(CircleShape)

                        .background(Color.White.copy(alpha = 0.09f))

                        .clickable(onClick = onDismiss),

                    contentAlignment = Alignment.Center

                ) {

                    Icon(

                        imageVector = Icons.Rounded.Close,

                        contentDescription = "Close queue",

                        tint = Color(0xFFD1D5DB),

                        modifier = Modifier.size(18.dp)

                    )

                }

            }

            Box(

                modifier = Modifier

                    .fillMaxWidth()

                    .height(1.dp)

                    .background(Color.White.copy(alpha = 0.08f))

            )

            Spacer(modifier = Modifier.height(10.dp))

            

            val currentIndex = playbackState.currentIndex

            val rawNextItems = remember(playbackState.queueItems, currentIndex) {
                buildQueueMediaEntries(
                    queueItems = playbackState.queueItems,
                    indices = ((currentIndex + 1).coerceAtLeast(0)) until playbackState.queueItems.size
                )
            }

            val prevEntries = remember(playbackState.queueItems, currentIndex) {
                buildQueueMediaEntries(
                    queueItems = playbackState.queueItems,
                    indices = 0 until currentIndex.coerceAtLeast(0).coerceAtMost(playbackState.queueItems.size)
                )
            }

            var localNextItems by remember { mutableStateOf(rawNextItems) }

            var draggingKey by remember { mutableStateOf<String?>(null) }

            var dragOffsetY by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }

            var draggedCurrentPos by remember { androidx.compose.runtime.mutableIntStateOf(-1) }

            var draggedStartTimelineIdx by remember { androidx.compose.runtime.mutableIntStateOf(-1) }

            var draggingPointerId by remember { mutableStateOf<PointerId?>(null) }

            var livePointerYInList by remember { androidx.compose.runtime.mutableFloatStateOf(Float.NaN) }

            var dragTouchOffsetInItem by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }

            var listHeightPx by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }

            val queueLazyListState = rememberLazyListState()

            val performQueueHaptic = com.varun.obsidian.core.components.rememberObsidianHaptics()

            val density = LocalDensity.current

            val canSwipeToRemove = onRemoveQueueItem != null

            fun finishDrag() {
                val activeKey = draggingKey ?: return
                val curIdx = playbackState.currentIndex
                if (draggedStartTimelineIdx != -1 && draggedCurrentPos != -1 && localNextItems.getOrNull(draggedCurrentPos)?.key == activeKey) {
                    val targetTimelineIdx = curIdx + 1 + draggedCurrentPos
                    if (draggedStartTimelineIdx != targetTimelineIdx) {
                        onMoveQueueItem?.invoke(draggedStartTimelineIdx, targetTimelineIdx)
                    }
                }
                draggingKey = null
                draggingPointerId = null
                dragOffsetY = 0f
                draggedCurrentPos = -1
                draggedStartTimelineIdx = -1
                dragTouchOffsetInItem = 0f
            }

            fun cancelDrag() {
                if (draggingKey != null) {
                    localNextItems = rawNextItems
                }
                draggingKey = null
                draggingPointerId = null
                dragOffsetY = 0f
                draggedCurrentPos = -1
                draggedStartTimelineIdx = -1
                dragTouchOffsetInItem = 0f
            }

            fun syncDraggedPositionAndSwaps() {
                val activeKey = draggingKey ?: return
                val curPos = draggedCurrentPos
                if (curPos !in localNextItems.indices) return
                val visible = queueLazyListState.layoutInfo.visibleItemsInfo
                if (visible.isEmpty()) return
                val boundsByKey = HashMap<String, Pair<Float, Float>>(visible.size)
                var draggedOffset = 0f
                var draggedSize = 0f
                var foundDragged = false
                for (info in visible) {
                    val k = info.key as? String ?: continue
                    val entryBounds = info.offset.toFloat() to info.size.toFloat()
                    boundsByKey[k] = entryBounds
                    if (k == activeKey) {
                        draggedOffset = info.offset.toFloat()
                        draggedSize = info.size.toFloat()
                        foundDragged = true
                    }
                }
                val keys = localNextItems.map { it.key }
                if (!foundDragged || draggedSize <= 1f) {
                    // Recover gracefully if fast auto-scroll moved the dragged slot out of the viewport
                    val firstVisPos = keys.indexOfFirst { it in boundsByKey }
                    val lastVisPos = keys.indexOfLast { it in boundsByKey }
                    if (firstVisPos in keys.indices && lastVisPos in keys.indices) {
                        val anchorPos = if (curPos < firstVisPos) firstVisPos else if (curPos > lastVisPos) lastVisPos else return
                        val anchorBounds = boundsByKey[keys[anchorPos]] ?: return
                        val list = localNextItems.toMutableList()
                        val moved = list.removeAt(curPos)
                        list.add(anchorPos, moved)
                        localNextItems = list
                        draggedCurrentPos = anchorPos
                        if (livePointerYInList.isFinite()) {
                            val topLimit = maxOf(0f, (boundsByKey[keys.first()]?.first ?: 0f) - 4f)
                            val bottomLimit = (listHeightPx - anchorBounds.second).coerceAtLeast(topLimit)
                            val desiredTop = (livePointerYInList - dragTouchOffsetInItem).coerceIn(topLimit, bottomLimit)
                            dragOffsetY = desiredTop - anchorBounds.first
                        }
                    }
                    return
                }
                // Keep dragged card visually clamped within Next Up / viewport bounds so it never clips under Queue header
                if (livePointerYInList.isFinite()) {
                    val firstNextOffset = boundsByKey[keys.firstOrNull()]?.first
                    val lastNextBounds = boundsByKey[keys.lastOrNull()]
                    val topLimit = if (firstNextOffset != null) maxOf(0f, firstNextOffset - 4f) else 0f
                    val viewportBottom = (listHeightPx - draggedSize).coerceAtLeast(topLimit)
                    val bottomLimit = if (lastNextBounds != null) {
                        minOf(viewportBottom, lastNextBounds.first + lastNextBounds.second - draggedSize + 4f).coerceAtLeast(topLimit)
                    } else {
                        viewportBottom
                    }
                    val desiredVisualTop = (livePointerYInList - dragTouchOffsetInItem).coerceIn(topLimit, bottomLimit)
                    dragOffsetY = desiredVisualTop - draggedOffset
                }
                while (true) {
                    val step = findQueueSwapStep(
                        draggedOffset = draggedOffset,
                        draggedSize = draggedSize,
                        dragDeltaY = dragOffsetY,
                        currentPos = draggedCurrentPos,
                        itemKeys = keys,
                        visibleBounds = boundsByKey
                    ) ?: break
                    val (targetPos, nextDelta) = step
                    val targetBounds = boundsByKey[keys[targetPos]] ?: break
                    val list = localNextItems.toMutableList()
                    val moved = list.removeAt(draggedCurrentPos)
                    list.add(targetPos, moved)
                    localNextItems = list
                    draggedCurrentPos = targetPos
                    dragOffsetY = nextDelta
                    draggedOffset = targetBounds.first
                    performQueueHaptic(com.varun.obsidian.core.components.HapticProfile.TICK)
                    // One swap per layout pass; snapshotFlow on visibleItemsInfo immediately chains subsequent swaps cleanly
                    break
                }
            }

            LaunchedEffect(rawNextItems) {
                if (draggingKey == null) {
                    localNextItems = rawNextItems
                }
            }

            // Auto-scroll to Now Playing on open and smoothly when the active track changes while open
            LaunchedEffect(showQueueSheet) {
                if (showQueueSheet) {
                    queueLazyListState.scrollToItem(0)
                } else {
                    cancelDrag()
                }
            }
            LaunchedEffect(currentIndex) {
                if (showQueueSheet && draggingKey == null && currentIndex >= 0) {
                    queueLazyListState.animateScrollToItem(0)
                }
            }

            // Chain fast multi-row swaps cleanly right after LazyColumn re-measures updated item offsets
            LaunchedEffect(draggingKey) {
                if (draggingKey != null) {
                    androidx.compose.runtime.snapshotFlow { queueLazyListState.layoutInfo.visibleItemsInfo }
                        .collect {
                            syncDraggedPositionAndSwaps()
                        }
                }
            }

            // Smooth 120Hz/60Hz frame-synced edge auto-scroll driven by stationary LazyColumn coordinates
            LaunchedEffect(draggingKey) {
                if (draggingKey != null) {
                    var lastNanoTime = 0L
                    while (true) {
                        val nowNanos = withFrameNanos { it }
                        val dt = if (lastNanoTime == 0L) 0.016f else ((nowNanos - lastNanoTime) / 1_000_000_000f).coerceIn(0.001f, 0.045f)
                        lastNanoTime = nowNanos

                        val curY = livePointerYInList
                        val listH = listHeightPx
                        val edgeZone = with(density) { 104.dp.toPx() }
                        val maxScrollVelocity = with(density) { 700.dp.toPx() }

                        val canScrollUp = queueLazyListState.canScrollBackward
                        val canScrollDown = draggedCurrentPos < localNextItems.lastIndex && queueLazyListState.canScrollForward

                        val speedFactor = computeQueueEdgeScrollFactor(
                            pointerY = curY,
                            listHeight = listH,
                            edgeZonePx = edgeZone,
                            canScrollUp = canScrollUp,
                            canScrollDown = canScrollDown
                        )

                        if (speedFactor != 0f) {
                            val scrollDelta = speedFactor * maxScrollVelocity * dt
                            val consumed = queueLazyListState.dispatchRawDelta(scrollDelta)
                            if (consumed != 0f) {
                                syncDraggedPositionAndSwaps()
                            }
                        }
                    }
                }
            }

            androidx.compose.foundation.lazy.LazyColumn(

                state = queueLazyListState,

                userScrollEnabled = draggingKey == null,

                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),

                verticalArrangement = Arrangement.spacedBy(8.dp),

                modifier = Modifier

                    .weight(1f)

                    .onSizeChanged { size ->
                        listHeightPx = size.height.toFloat()
                    }

                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val trackedId = draggingPointerId
                                val p = if (trackedId != null) {
                                    event.changes.firstOrNull { it.id == trackedId } ?: event.changes.firstOrNull()
                                } else {
                                    event.changes.firstOrNull { it.pressed } ?: event.changes.firstOrNull()
                                }
                                if (p != null) {
                                    val curListY = p.position.y
                                    livePointerYInList = curListY
                                    if (draggingKey != null) {
                                        if (p.pressed) {
                                            syncDraggedPositionAndSwaps()
                                        } else {
                                            finishDrag()
                                        }
                                    }
                                } else if (draggingKey != null) {
                                    finishDrag()
                                }
                            }
                        }
                    }

            ) {

                item(key = "header_now_playing") {

                    Text(

                        text = "Now Playing",

                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.5.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),

                        color = ObsidianChrome.neutral(MaterialTheme.colorScheme.primary, Color(0xFFBAC8FF)),

                        modifier = Modifier.padding(bottom = 8.dp)

                    )

                }

                

                val currentItem = playbackState.currentMediaItem

                if (currentItem != null && currentIndex >= 0) {

                    item(key = "now_playing_${currentItem.mediaId}_$currentIndex") {

                        QueueTrackItem(

                            index = currentIndex + 1,

                            mediaItem = currentItem,

                            isPlaying = playbackState.isPlaying,

                            isActive = true,

                            onClick = {

                                onDismiss()

                            }

                        )

                    }

                }

                

                if (localNextItems.isNotEmpty()) {

                    item(key = "header_next_up") {

                        Spacer(modifier = Modifier.height(12.dp))

                        Row(

                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),

                            horizontalArrangement = Arrangement.SpaceBetween,

                            verticalAlignment = Alignment.CenterVertically

                        ) {

                            Row(verticalAlignment = Alignment.CenterVertically) {

                                Text(

                                    text = "Next Up",

                                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.5.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),

                                    color = Color(0xFF9CA3AF)

                                )

                                if (playbackState.isLoadingRadio) {

                                    Spacer(modifier = Modifier.width(8.dp))

                                    androidx.compose.material3.CircularProgressIndicator(

                                        modifier = Modifier.size(12.dp),

                                        strokeWidth = 1.5.dp,

                                        color = ObsidianChrome.neutral(MaterialTheme.colorScheme.primary, Color(0xFFBAC8FF))

                                    )

                                }

                            }

                            Text(

                                text = if (canSwipeToRemove) "Hold ≡ to move • Swipe →" else "Hold ≡ to move",

                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),

                                color = ObsidianChrome.neutral(Color(0xFF6B7280), Color(0xFFA4A8B2))

                            )

                        }

                    }

                    

                    itemsIndexed(

                        items = localNextItems,

                        key = { _, entry -> entry.key }

                    ) { itemPos, entry ->

                        val isBeingDragged = draggingKey == entry.key

                        val canMoveUp = itemPos > 0

                        val canMoveDown = itemPos < localNextItems.lastIndex

                        QueueTrackItem(

                            index = currentIndex + 1 + itemPos + 1,

                            mediaItem = entry.mediaItem,

                            isPlaying = false,

                            isActive = false,

                            canReorder = true,

                            canSwipeRemove = canSwipeToRemove,

                            entryKey = entry.key,

                            isBeingDragged = isBeingDragged,

                            onDragStart = { pointerId ->
                                draggingKey = entry.key
                                draggingPointerId = pointerId
                                draggedCurrentPos = itemPos
                                draggedStartTimelineIdx = entry.timelineIndex
                                dragOffsetY = 0f
                                val info = queueLazyListState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == entry.key }
                                dragTouchOffsetInItem = if (info != null && livePointerYInList.isFinite()) {
                                    (livePointerYInList - info.offset).coerceIn(0f, info.size.toFloat())
                                } else {
                                    0f
                                }
                            },

                            onDragEnd = { finishDrag() },

                            onDragCancel = { cancelDrag() },

                            onMoveUp = if (canMoveUp) {
                                {
                                    val targetTimelineIdx = entry.timelineIndex - 1
                                    onMoveQueueItem?.invoke(entry.timelineIndex, targetTimelineIdx)
                                }
                            } else null,

                            onMoveDown = if (canMoveDown) {
                                {
                                    val targetTimelineIdx = entry.timelineIndex + 1
                                    onMoveQueueItem?.invoke(entry.timelineIndex, targetTimelineIdx)
                                }
                            } else null,

                            onRemove = if (canSwipeToRemove) {
                                {
                                    val idxInLocal = localNextItems.indexOfFirst { it.key == entry.key }
                                    if (idxInLocal >= 0) {
                                        val currentIdxInQueue = playbackState.currentIndex + 1 + idxInLocal
                                        localNextItems = localNextItems.filterNot { it.key == entry.key }
                                        onRemoveQueueItem?.invoke(currentIdxInQueue)
                                    }
                                }
                            } else null,

                            modifier = Modifier

                                .animateItem(
                                    placementSpec = if (isBeingDragged) null else spring(
                                        dampingRatio = 0.85f,
                                        stiffness = 450f,
                                        visibilityThreshold = IntOffset(1, 1)
                                    )
                                )

                                .zIndex(if (isBeingDragged) 10f else 1f)

                                .graphicsLayer {

                                    translationY = if (isBeingDragged) dragOffsetY else 0f

                                    scaleX = if (isBeingDragged) 1.012f else 1f

                                    scaleY = if (isBeingDragged) 1.015f else 1f

                                },

                            onClick = {

                                if (draggingKey == null) {

                                    val targetIdx = currentIndex + 1 + itemPos

                                    onSkipToQueueItem(targetIdx)

                                    onDismiss()

                                }

                            }

                        )

                    }

                }

                

                if (prevEntries.isNotEmpty()) {

                    item(key = "header_previously_played") {

                        Spacer(modifier = Modifier.height(12.dp))

                        Text(

                            text = "Previously Played",

                            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.5.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),

                            color = ObsidianChrome.neutral(Color(0xFF6B7280), Color(0xFFA4A8B2)),

                            modifier = Modifier.padding(bottom = 8.dp)

                        )

                    }

                    

                    items(
                        items = prevEntries,
                        key = { "prev_${it.key}" }
                    ) { entry ->

                        QueueTrackItem(

                            index = entry.timelineIndex + 1,

                            mediaItem = entry.mediaItem,

                            isPlaying = false,

                            isActive = false,

                            canSwipeRemove = canSwipeToRemove,

                            entryKey = "prev_${entry.key}",

                            onRemove = if (canSwipeToRemove) {
                                { onRemoveQueueItem?.invoke(entry.timelineIndex) }
                            } else null,

                            modifier = Modifier
                                .animateItem()
                                .alpha(0.5f),

                            onClick = {

                                onSkipToQueueItem(entry.timelineIndex)

                                onDismiss()

                            }

                        )

                    }

                }



                if (localNextItems.isEmpty() && playbackState.isLoadingRadio) {

                    item {

                        Spacer(modifier = Modifier.height(12.dp))

                        Text(

                            text = "Next Up • Similar Tracks",

                            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.5.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),

                            color = ObsidianChrome.neutral(Color(0xFF6B7280), Color(0xFFA4A8B2)),

                            modifier = Modifier.padding(bottom = 8.dp)

                        )

                        Box(

                            modifier = Modifier

                                .fillMaxWidth()

                                .padding(vertical = 32.dp),

                            contentAlignment = Alignment.Center

                        ) {

                            Row(

                                verticalAlignment = Alignment.CenterVertically,

                                horizontalArrangement = Arrangement.spacedBy(10.dp)

                            ) {

                                androidx.compose.material3.CircularProgressIndicator(

                                    modifier = Modifier.size(18.dp),

                                    strokeWidth = 2.dp,

                                    color = ObsidianChrome.neutral(MaterialTheme.colorScheme.primary, Color(0xFFBAC8FF))

                                )

                                Text(

                                    text = "Finding similar tracks...",

                                    style = MaterialTheme.typography.bodyMedium,

                                    color = Color(0xFF9CA3AF)

                                )

                            }

                        }

                    }

                }

            }

        }

    }

}



/**

 * Extracted from PlayerScreen to keep that composable under the ART verifier's

 * method-size limit (VerifyError on class load for very large methods).

 */

@Composable

private fun LyricsTranslateButton(

    st: PlayerMainContentState,

    fallbackLyrics: List<com.varun.obsidian.core.music.LyricLine>,

    mediaId: String?,

    actionViewModel: PlayerActionViewModel,

    coroutineScope: kotlinx.coroutines.CoroutineScope

) {

    val isTranslated by actionViewModel.isTranslated.collectAsStateWithLifecycle()

    val isTranslating by actionViewModel.isTranslating.collectAsStateWithLifecycle()



    androidx.compose.animation.AnimatedVisibility(

        visible = st.isLyricsOpen,

        enter = fadeIn() + androidx.compose.animation.scaleIn(initialScale = 0.8f),

        exit = fadeOut() + androidx.compose.animation.scaleOut(targetScale = 0.8f)

    ) {

        val hazeState = LocalHazeState.current
        val morphSettledState = LocalPlayerMorphSettled.current
        val buttonsBlurActiveState = LocalPlayerButtonsBlurActive.current

        Box(

            modifier = Modifier

                .size(42.dp)

                .clip(CircleShape)

                .then(

                    if (hazeState != null) {

                        Modifier.backdropEffect(

                            state = hazeState,

                            style = HazeStyle(

                                backgroundColor = Color.Transparent,

                                tints = listOf(

                                    HazeTint(

                                        if (isTranslated) MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)

                                        else Color.White.copy(alpha = 0.08f)

                                    )

                                ),

                                blurRadius = 24.dp,

                                noiseFactor = 0f,

                                fallbackTint = HazeTint(Color.Transparent)

                            ),

                            useStyleFallback = true,

                        ) {

                            val active = buttonsBlurActiveState?.value ?: (morphSettledState?.value ?: true)
                            inputScale = dev.chrisbanes.haze.HazeInputScale.Fixed(0.5f)

                            blurEnabled = active
                            canDrawArea = { active }

                        }

                    } else Modifier

                )

                .background(

                    if (isTranslated) MaterialTheme.colorScheme.primary.copy(alpha = 0.20f)

                    else Color.White.copy(alpha = 0.06f),

                    CircleShape

                )

                .pressableScale()

                .clickable(

                    interactionSource = remember { MutableInteractionSource() },

                    indication = null,

                    enabled = !isTranslating,

                    onClick = {

                        if (isTranslated) {

                            actionViewModel.setTranslated(false)

                        } else {

                            val activeLyrics = if (st.activeLyricsSlot == 0) st.slot0Lyrics else st.slot1Lyrics

                            val currentLyrics = if (activeLyrics.isNotEmpty()) activeLyrics else fallbackLyrics

                            if (currentLyrics.isNotEmpty()) {

                                val targetLang = actionViewModel.userPreferencesManager.translationLanguage.ifBlank {

                                    java.util.Locale.getDefault().language.ifBlank { "en" }

                                }

                                actionViewModel.toggleTranslation(

                                    mediaId = mediaId,

                                    currentLyrics = currentLyrics,

                                    targetLanguage = targetLang

                                )

                            }

                        }

                    }

                ),

            contentAlignment = Alignment.Center

        ) {

            if (isTranslating) {

                androidx.compose.material3.CircularProgressIndicator(

                    modifier = Modifier.size(20.dp),

                    color = MaterialTheme.colorScheme.primary,

                    strokeWidth = 2.dp

                )

            } else {

                Icon(

                    imageVector = Icons.Rounded.Translate,

                    contentDescription = if (isTranslated) "Show Original Lyrics" else "Translate Lyrics",

                    tint = if (isTranslated) MaterialTheme.colorScheme.primary else Color.White,

                    modifier = Modifier.size(20.dp)

                )

            }

        }

    }

}



@Composable

private fun PlayerAddToPlaylistDialog(

    visible: Boolean,

    onDismiss: () -> Unit,

    hazeState: dev.chrisbanes.haze.HazeState,

    currentMediaItem: androidx.media3.common.MediaItem?,

    actionViewModel: PlayerActionViewModel,

    onAlert: (String) -> Unit = {},

    liquidSourceBounds: androidx.compose.ui.geometry.Rect? = null,

    onLiquidTriggerAlpha: ((Float) -> Unit)? = null,

    betweenScrimAndCard: (@Composable () -> Unit)? = null,

    onOverlayMountedChanged: ((Boolean) -> Unit)? = null,

    drawScrim: Boolean = true,

    onScrimAlphaChanged: ((Float) -> Unit)? = null,

    overlayZIndex: Float = 24f

) {

    var sheetState by remember { mutableStateOf(0) }

    var newPlaylistName by remember { mutableStateOf("") }

    val playlists by actionViewModel.playlists.collectAsStateWithLifecycle()

    LaunchedEffect(visible) {
        if (!visible) {
            delay(360)
            sheetState = 0
            newPlaylistName = ""
        }
    }

    com.varun.obsidian.core.components.ObsidianDialog(

        visible = visible,

        onDismissRequest = {

            onDismiss()

        },

        title = if (sheetState == 0) "Add to Playlist" else "New Playlist",

        showButtons = sheetState == 1,

        cancelButtonRed = sheetState == 1,

        confirmText = "Create",

        useDialogWindow = false,

        hazeState = hazeState,

        scrollableContent = sheetState == 1,

        liquidSourceBounds = liquidSourceBounds,

        liquidAnchorEdge = LiquidAnchorEdge.BOTTOM_CENTER,

        onLiquidTriggerAlpha = onLiquidTriggerAlpha,

        betweenScrimAndCard = betweenScrimAndCard,

        onOverlayMountedChanged = onOverlayMountedChanged,

        drawScrim = drawScrim,

        onScrimAlphaChanged = onScrimAlphaChanged,

        overlayZIndex = overlayZIndex,

        liquidTriggerContent = {
            val compactDeck = LocalConfiguration.current.let {
                it.screenWidthDp > it.screenHeightDp && it.screenHeightDp < 480
            }
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.8f),
                modifier = Modifier.size(if (compactDeck) 24.dp else 28.dp),
            )
        },

        modifier = Modifier.fillMaxWidth(0.9f).heightIn(max = 500.dp),

        onConfirm = {

            if (sheetState == 1 && newPlaylistName.isNotBlank()) {

                val targetPlaylistName = newPlaylistName.trim()

                actionViewModel.createPlaylist(targetPlaylistName) { newPlaylistId ->

                    if (currentMediaItem != null) {

                        val trackId = currentMediaItem.mediaId

                        val trackTitle = currentMediaItem.mediaMetadata.title?.toString() ?: "Unknown"

                        val trackArtist = currentMediaItem.mediaMetadata.artist?.toString() ?: "Unknown"

                        val trackThumb = currentMediaItem.mediaMetadata.artworkUri?.toString() ?: ""

                        actionViewModel.addTrackToPlaylist(newPlaylistId, trackId, trackTitle, trackArtist, trackThumb)

                        onAlert("Added to '$targetPlaylistName'")

                    }

                }

                onDismiss()

                sheetState = 0

                newPlaylistName = ""

            }

        }

    ) {

        androidx.compose.animation.AnimatedContent(

            targetState = sheetState,

            transitionSpec = {

                (androidx.compose.animation.fadeIn(androidx.compose.animation.core.spring(stiffness = 300f)) + androidx.compose.animation.slideInHorizontally(androidx.compose.animation.core.spring(stiffness = 300f)) { it / 2 }).togetherWith(androidx.compose.animation.fadeOut(androidx.compose.animation.core.spring(stiffness = 300f)) + androidx.compose.animation.slideOutHorizontally(androidx.compose.animation.core.spring(stiffness = 300f)) { -it / 2 })

            },

            label = "playlistSheet"

        ) { state ->

            when (state) {

                0 -> {

                    Column {

                        Row(

                            modifier = Modifier

                                .fillMaxWidth()

                                .clip(RoundedCornerShape(12.dp))

                                .pressableScale()

                                .clickable { sheetState = 1 }

                                .padding(vertical = 12.dp),

                            verticalAlignment = Alignment.CenterVertically

                        ) {

                            Box(

                                modifier = Modifier

                                    .size(50.dp)

                                    .background(MaterialTheme.colorScheme.primary, CircleShape),

                                contentAlignment = Alignment.Center

                            ) {

                                Icon(Icons.Rounded.Add, contentDescription = "Create", tint = Color.White, modifier = Modifier.size(24.dp))

                            }

                            Spacer(modifier = Modifier.width(16.dp))

                            Text(

                                text = "New Playlist",

                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),

                                color = Color.White

                            )

                        }



                        androidx.compose.foundation.lazy.LazyColumn(modifier = Modifier.weight(1f, fill = false)) {

                            items(playlists) { playlist ->

                                Row(

                                    modifier = Modifier

                                        .fillMaxWidth()

                                        .clip(RoundedCornerShape(12.dp))

                                        .pressableScale()

                                        .clickable {

                                            if (currentMediaItem != null) {

                                                val trackId = currentMediaItem.mediaId

                                                val trackTitle = currentMediaItem.mediaMetadata.title?.toString() ?: "Unknown"

                                                val trackArtist = currentMediaItem.mediaMetadata.artist?.toString() ?: "Unknown"

                                                val trackThumb = currentMediaItem.mediaMetadata.artworkUri?.toString() ?: ""

                                                actionViewModel.addTrackToPlaylist(playlist.id, trackId, trackTitle, trackArtist, trackThumb)

                                                onAlert("Added to '${playlist.name}'")

                                            }

                                            onDismiss()

                                        }

                                        .padding(vertical = 12.dp),

                                    verticalAlignment = Alignment.CenterVertically

                                ) {

                                    Box(

                                        modifier = Modifier

                                            .size(50.dp)

                                            .clip(RoundedCornerShape(8.dp))

                                            .background(Color(0xFF2A2D35)),

                                        contentAlignment = Alignment.Center

                                    ) {

                                        val customCover = playlist.customCoverUri

                                        val urls = playlist.coverArtUrl?.split(",")?.filter { it.isNotBlank() } ?: emptyList()

                                        if (!customCover.isNullOrBlank()) {

                                            AsyncImage(

                                                model = customCover,

                                                contentDescription = playlist.name,

                                                contentScale = ContentScale.Crop,

                                                modifier = Modifier.fillMaxSize()

                                            )

                                        } else if (urls.isNotEmpty()) {

                                            com.varun.obsidian.core.components.CompositePlaylistCover(

                                                urls = urls,

                                                modifier = Modifier.fillMaxSize()

                                            )

                                        } else {

                                            Icon(

                                                imageVector = Icons.Rounded.MusicNote,

                                                contentDescription = null,

                                                tint = Color.Gray,

                                                modifier = Modifier.size(24.dp)

                                            )

                                        }

                                    }

                                    Spacer(modifier = Modifier.width(16.dp))

                                    Column(modifier = Modifier.weight(1f)) {

                                        Text(

                                            text = playlist.name,

                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),

                                            color = Color.White,

                                            maxLines = 1,

                                            overflow = TextOverflow.Ellipsis

                                        )

                                        Text(

                                            text = androidx.compose.ui.res.pluralStringResource(com.varun.obsidian.R.plurals.refactor_songs_count, playlist.trackCount, playlist.trackCount),

                                            style = MaterialTheme.typography.bodyMedium,

                                            color = Color.White

                                        )

                                    }

                                }

                            }

                        }

                    }

                }

                1 -> {

                    androidx.compose.material3.OutlinedTextField(

                        value = newPlaylistName,

                        onValueChange = { newPlaylistName = it },

                        placeholder = { Text("Playlist name", color = Color.Gray) },

                        singleLine = true,

                        modifier = Modifier.fillMaxWidth(),

                        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(

                            focusedTextColor = Color.White,

                            unfocusedTextColor = Color.White

                        )

                    )

                }

            }

        }

    }

}



/**

 * Extracted from PlayerScreen to keep that composable under the ART verifier's

 * method-size limit (VerifyError on class load for very large methods).

 */

@Composable

private fun PlayerMenuSheetDialog(

    showMenuSheet: Boolean,

    onDismiss: () -> Unit,

    hazeState: dev.chrisbanes.haze.HazeState,

    playbackState: PlaybackState,

    currentMediaItem: androidx.media3.common.MediaItem?,

    onStartSleepTimer: (Long) -> Unit,

    onStartSleepTimerEndOfTrack: () -> Unit,

    onCancelSleepTimer: () -> Unit,

    actionViewModel: PlayerActionViewModel,

    onAlert: (String) -> Unit = {},

    liquidSourceBounds: androidx.compose.ui.geometry.Rect? = null,

    onLiquidTriggerAlpha: ((Float) -> Unit)? = null,

    betweenScrimAndCard: (@Composable () -> Unit)? = null,

    onOverlayMountedChanged: ((Boolean) -> Unit)? = null,

    drawScrim: Boolean = true,

    onScrimAlphaChanged: ((Float) -> Unit)? = null,

    overlayZIndex: Float = 24f

) {

    val context = androidx.compose.ui.platform.LocalContext.current
    val downloadFolders by actionViewModel.downloadFolders.collectAsStateWithLifecycle()

    // Local state for the "New Folder" flow (reset on dismiss/close).

    var newPlaylistName by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }

    var menuContentState by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(0) }

    LaunchedEffect(showMenuSheet) {
        if (!showMenuSheet) {
            delay(360)
            menuContentState = 0
            newPlaylistName = ""
        }
    }

    val closeMenu = {

        onDismiss()

    }





    com.varun.obsidian.core.components.ObsidianDialog(

        visible = showMenuSheet,

        scrollableContent = true,

        liquidSourceBounds = liquidSourceBounds,

        liquidAnchorEdge = LiquidAnchorEdge.TOP_END,

        onLiquidTriggerAlpha = onLiquidTriggerAlpha,

        betweenScrimAndCard = betweenScrimAndCard,

        onOverlayMountedChanged = onOverlayMountedChanged,

        drawScrim = drawScrim,

        onScrimAlphaChanged = onScrimAlphaChanged,

        overlayZIndex = overlayZIndex,

        liquidTriggerContent = {
            Icon(
                imageVector = Icons.Rounded.MoreVert,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(22.dp),
            )
        },

        modifier = Modifier.fillMaxWidth(0.85f),

        onDismissRequest = {

            closeMenu()

        },

        title = when (menuContentState) {

            1, 2 -> "Sleep Timer"

            3 -> "Cancel Sleep Timer"

            4 -> "Download to Folder"

            5 -> "New Folder"

            else -> "Options"

        },

        showButtons = menuContentState == 5,

        cancelButtonRed = menuContentState == 5,

        confirmText = "Create",

        onConfirm = {

            if (menuContentState == 5 && newPlaylistName.isNotBlank()) {

                actionViewModel.createDownloadFolder(newPlaylistName) { newPlaylistId ->

                    if (currentMediaItem != null) {

                        val trackId = currentMediaItem.mediaId

                        val trackTitle = currentMediaItem.mediaMetadata.title?.toString() ?: "Unknown"

                        val trackArtist = currentMediaItem.mediaMetadata.artist?.toString() ?: "Unknown"

                        val trackThumb = currentMediaItem.mediaMetadata.artworkUri?.toString() ?: ""

                        actionViewModel.startDownload(newPlaylistId, trackId, trackTitle, trackArtist, trackThumb)
                        onAlert("Downloading '$trackTitle'")

                    }

                }

                closeMenu()

            }

        },

        useDialogWindow = false,

        hazeState = hazeState

    ) {

        AnimatedContent(

                targetState = menuContentState,

                transitionSpec = { 

                    (androidx.compose.animation.fadeIn(androidx.compose.animation.core.spring(stiffness = 300f)) + androidx.compose.animation.slideInHorizontally(androidx.compose.animation.core.spring(stiffness = 300f)) { it / 2 }).togetherWith(androidx.compose.animation.fadeOut(androidx.compose.animation.core.spring(stiffness = 300f)) + androidx.compose.animation.slideOutHorizontally(androidx.compose.animation.core.spring(stiffness = 300f)) { -it / 2 })

                },

                label = "menuContent"

            ) { state ->

            when (state) {

                0 -> {

                    Column {

                        Row(

                            modifier = Modifier

                                .fillMaxWidth()

                                .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))

                                .clickable(enabled = showMenuSheet) {

                                    if (playbackState.sleepTimerActive) {

                                        menuContentState = 3

                                    } else {

                                        menuContentState = 1

                                    }

                                }

                                .padding(16.dp),

                            verticalAlignment = Alignment.CenterVertically

                        ) {

                            Icon(

                                imageVector = if (playbackState.sleepTimerActive) Icons.Rounded.Close else Icons.Rounded.Bedtime,

                                contentDescription = "Sleep Timer",

                                tint = if (playbackState.sleepTimerActive) ObsidianChrome.neutral(MaterialTheme.colorScheme.primary, Color(0xFFBAC8FF)) else Color.White,

                                modifier = Modifier.size(24.dp)

                            )

                            Spacer(modifier = Modifier.width(16.dp))

                            Text(

                                text = if (playbackState.sleepTimerActive) "Cancel Sleep Timer" else "Sleep Timer",

                                style = MaterialTheme.typography.titleMedium,

                                color = Color.White

                            )

                        }

                        

                        Row(

                            modifier = Modifier

                                .fillMaxWidth()

                                .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))

                                .clickable(enabled = showMenuSheet) {

                                    menuContentState = 4

                                }

                                .padding(16.dp),

                            verticalAlignment = Alignment.CenterVertically

                        ) {

                            Icon(

                                imageVector = Icons.Rounded.FileDownload,

                                contentDescription = "Download to Folder",

                                tint = Color.White,

                                modifier = Modifier.size(24.dp)

                            )

                            Spacer(modifier = Modifier.width(16.dp))

                            Text(

                                text = "Download to Folder",

                                style = MaterialTheme.typography.titleMedium,

                                color = Color.White

                            )

                        }

                        val audioQualityMap by actionViewModel.audioQuality.collectAsStateWithLifecycle()
                        val nerdStats by com.varun.obsidian.core.sources.NerdStats.current.collectAsStateWithLifecycle()
                        val currentMediaId = currentMediaItem?.mediaId ?: playbackState.nowPlaying.mediaId
                        val currentUri = currentMediaItem?.localConfiguration?.uri?.toString().orEmpty()
                        val isLocalTrack = com.varun.obsidian.core.playback.PlaybackFallback.shouldSkipFallback(
                            currentMediaId,
                            currentUri
                        )
                        val currentQuality = audioQualityMap[currentMediaId]
                        val isDirectOriginal = !isLocalTrack &&
                            currentQuality == null &&
                            (currentUri.contains("direct=1") ||
                                currentUri.contains("fallback=1") ||
                                nerdStats?.sourceName.equals("YouTube", ignoreCase = true))

                        val upgradeSubtitle = when {
                            isLocalTrack -> "Not available for local files"
                            nerdStats?.isDolbyAtmos == true -> "Playing Dolby Atmos"
                            currentQuality?.lossless == true || nerdStats?.isLossless == true ->
                                "Playing ${currentQuality?.codec ?: "Lossless"} · Retry higher"
                            !isDirectOriginal && !nerdStats?.sourceName.isNullOrBlank() ->
                                "Playing ${nerdStats?.sourceName} · Retry lossless"
                            else -> "Retry lossless / Hi-Res audio"
                        }
                        val originalSubtitle = when {
                            isLocalTrack -> "Already using local audio"
                            isDirectOriginal -> "Playing original YouTube audio"
                            else -> "Switch to real audio without upgrade"
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                                .clickable(enabled = showMenuSheet && !isLocalTrack) {
                                    actionViewModel.manualUpgradeQuality()
                                    closeMenu()
                                }
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = "Upgrade Quality",
                                tint = if (isLocalTrack) ObsidianChrome.neutral(Color.White.copy(alpha = 0.4f), Color.White.copy(alpha = 0.5f)) else ObsidianChrome.neutral(MaterialTheme.colorScheme.primary, Color(0xFFBAC8FF)),
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(modifier = Modifier.width(16.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Upgrade Quality",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = if (isLocalTrack) Color.White.copy(alpha = 0.4f) else Color.White
                                )
                                Text(
                                    text = upgradeSubtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White.copy(alpha = if (isLocalTrack) 0.3f else 0.65f)
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                                .clickable(enabled = showMenuSheet && !isLocalTrack) {
                                    actionViewModel.revertToOriginalAudio()
                                    closeMenu()
                                }
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MusicNote,
                                contentDescription = "Original Audio",
                                tint = if (isLocalTrack) Color.White.copy(alpha = 0.4f) else Color.White,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(modifier = Modifier.width(16.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Original Audio",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = if (isLocalTrack) Color.White.copy(alpha = 0.4f) else Color.White
                                )
                                Text(
                                    text = originalSubtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White.copy(alpha = if (isLocalTrack) 0.3f else 0.65f)
                                )
                            }
                        }

                    }

                }

                1 -> {

                    // Sleep Timer Presets

                    Column {

                        val presets = listOf(

                            Pair("5 minutes", 5 * 60 * 1000L),

                            Pair("15 minutes", 15 * 60 * 1000L),

                            Pair("30 minutes", 30 * 60 * 1000L),

                            Pair("45 minutes", 45 * 60 * 1000L),

                            Pair("1 hour", 60 * 60 * 1000L)

                        )

                        

                        presets.forEach { (label, durationMs) ->

                            Row(

                                modifier = Modifier

                                    .fillMaxWidth()

                                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))

                                    .clickable {

                                        onStartSleepTimer(durationMs)

                                        closeMenu()

                                    }

                                    .padding(horizontal = 16.dp, vertical = 14.dp),

                                verticalAlignment = Alignment.CenterVertically

                            ) {

                                Text(

                                    text = label,

                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),

                                    color = Color.White

                                )

                            }

                        }

                        

                        Row(

                            modifier = Modifier

                                .fillMaxWidth()

                                .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))

                                .clickable {

                                    onStartSleepTimerEndOfTrack()

                                    closeMenu()

                                }

                                .padding(horizontal = 16.dp, vertical = 14.dp),

                            verticalAlignment = Alignment.CenterVertically

                        ) {

                            Text(

                                text = "Stop at end of track",

                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),

                                color = Color.White

                            )

                        }

                        

                        Spacer(modifier = Modifier.height(16.dp))

                        Spacer(modifier = Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF1F2937)))

                        Spacer(modifier = Modifier.height(16.dp))

                        

                        Row(

                            modifier = Modifier

                                .fillMaxWidth()

                                .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))

                                .clickable { menuContentState = 2 }

                                .padding(horizontal = 16.dp, vertical = 14.dp),

                            verticalAlignment = Alignment.CenterVertically,

                            horizontalArrangement = Arrangement.SpaceBetween

                        ) {

                            Text(

                                text = "Custom",

                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),

                                color = Color.White

                            )

                            Icon(Icons.Rounded.ChevronRight, contentDescription = "Custom", tint = Color.Gray)

                        }

                    }

                }

                2 -> {

                    // Custom Sleep Timer

                    var customMinutes by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("15") }

                    Column {

                        Row(

                            modifier = Modifier

                                .fillMaxWidth()

                                .padding(vertical = 24.dp),

                            horizontalArrangement = Arrangement.Center,

                            verticalAlignment = Alignment.CenterVertically

                        ) {

                            OutlinedTextField(

                                value = customMinutes,

                                onValueChange = { newValue -> 

                                    if (newValue.isEmpty() || newValue.all { it.isDigit() }) {

                                        customMinutes = newValue

                                    }

                                },

                                textStyle = androidx.compose.ui.text.TextStyle(

                                    color = Color.White,

                                    fontSize = 32.sp,

                                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,

                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center

                                ),

                                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),

                                suffix = { Text("min", color = Color.Gray, fontSize = 20.sp) },

                                modifier = Modifier.width(160.dp),

                                colors = OutlinedTextFieldDefaults.colors(

                                    focusedBorderColor = MaterialTheme.colorScheme.primary,

                                    unfocusedBorderColor = Color.White.copy(alpha = 0.3f),

                                    focusedContainerColor = Color.Transparent,

                                    unfocusedContainerColor = Color.Transparent

                                )

                            )

                        }

                        

                        Button(

                            onClick = {

                                val mins = customMinutes.toLongOrNull() ?: 15L

                                onStartSleepTimer(mins * 60 * 1000L)

                                closeMenu()

                            },

                            modifier = Modifier.fillMaxWidth(),

                            colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),

                            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),

                            contentPadding = PaddingValues(vertical = 16.dp)

                        ) {

                            Text("Start Timer", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, fontSize = 16.sp)

                        }

                    }

                }

                3 -> {

                    // Cancel Sleep Timer

                    Column {

                        Text(

                            text = "Are you sure you want to turn off the sleep timer?",

                            color = Color.Gray,

                            modifier = Modifier.padding(bottom = 24.dp)

                        )

                        

                        Row(

                            modifier = Modifier.fillMaxWidth(),

                            horizontalArrangement = Arrangement.End

                        ) {

                            androidx.compose.material3.TextButton(

                                onClick = { menuContentState = 0 }

                            ) {

                                Text("Cancel", color = Color.Gray)

                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            Button(

                                onClick = {

                                    onCancelSleepTimer()

                                    closeMenu()

                                },

                                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)

                            ) {

                                Text("Stop Timer", color = Color.White)

                            }

                        }

                    }

                }

                4 -> {

                    // Download to Folder

                    

                    Column {

                        Row(

                            modifier = Modifier

                                .fillMaxWidth()

                                .clip(RoundedCornerShape(12.dp))

                                .pressableScale()

                                .clickable { menuContentState = 5 }

                                .padding(vertical = 12.dp),

                            verticalAlignment = Alignment.CenterVertically

                        ) {

                            Box(

                                modifier = Modifier

                                    .size(50.dp)

                                    .background(MaterialTheme.colorScheme.primary, CircleShape),

                                contentAlignment = Alignment.Center

                            ) {

                                Icon(Icons.Rounded.Add, contentDescription = "Create", tint = Color.White, modifier = Modifier.size(24.dp))

                            }

                            Spacer(modifier = Modifier.width(16.dp))

                            Text(

                                text = "New Folder",

                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),

                                color = ObsidianChrome.neutral(MaterialTheme.colorScheme.primary, Color(0xFFBAC8FF))

                            )

                        }

                        

                        androidx.compose.foundation.lazy.LazyColumn(modifier = Modifier.heightIn(max = 300.dp)) {

                            items(downloadFolders) { playlist ->

                                Row(

                                    modifier = Modifier

                                        .fillMaxWidth()

                                        .clip(RoundedCornerShape(12.dp))

                                        .pressableScale()

                                        .clickable {

                                            if (currentMediaItem != null) {

                                                val trackId = currentMediaItem.mediaId

                                                val trackTitle = currentMediaItem.mediaMetadata.title?.toString() ?: "Unknown"

                                                val trackArtist = currentMediaItem.mediaMetadata.artist?.toString() ?: "Unknown"

                                                val trackThumb = currentMediaItem.mediaMetadata.artworkUri?.toString() ?: ""

                                                actionViewModel.startDownload(playlist.id, trackId, trackTitle, trackArtist, trackThumb)
                                                onAlert("Downloading '$trackTitle'")

                                            }

                                            closeMenu()

                                        }

                                        .padding(vertical = 12.dp),

                                    verticalAlignment = Alignment.CenterVertically

                                ) {

                                    Box(

                                        modifier = Modifier

                                            .size(50.dp)

                                            .clip(RoundedCornerShape(8.dp))

                                            .background(Color(0xFF2A2D35)),

                                        contentAlignment = Alignment.Center

                                    ) {

                                        Icon(

                                            imageVector = Icons.Rounded.FileDownload,

                                            contentDescription = null,

                                            tint = Color.Gray,

                                            modifier = Modifier.size(24.dp)

                                        )

                                    }

                                    Spacer(modifier = Modifier.width(16.dp))

                                    Column(modifier = Modifier.weight(1f)) {

                                        Text(

                                            text = playlist.name,

                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),

                                            color = Color.White,

                                            maxLines = 1,

                                            overflow = TextOverflow.Ellipsis

                                        )

                                        Text(

                                            text = " songs",

                                            style = MaterialTheme.typography.bodyMedium,

                                            color = Color.White

                                        )

                                    }

                                }

                            }

                        }

                    }

                }

                5 -> {

                    // New Folder text field

                    androidx.compose.material3.OutlinedTextField(

                        value = newPlaylistName,

                        onValueChange = { newPlaylistName = it },

                        placeholder = { Text("Folder name", color = Color.Gray) },

                        singleLine = true,

                        modifier = Modifier.fillMaxWidth(),

                        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(

                            focusedTextColor = Color.White,

                            unfocusedTextColor = Color.White

                        )

                    )

                }

            }

    }

    }

}



/**

 * Shared UI state for the extracted player content composables. Lives across

 * recomposition in PlayerScreen and is mutated by PlayerScreen, PlayerMainContent

 * and PlayerArtworkCard so every half always sees the same values.

 */

@Composable
private fun CrossfadingPlayerLyricsSlots(
    st: PlayerMainContentState,
    lyricsStyle: String,
    playbackState: PlaybackState,
    onSeek: (Long) -> Unit,
    artworkUri: String?,
    lyricsBlur: Boolean,
    isLyricsLoading: Boolean,
    syncedLyrics: Boolean,
    lyricsSourcesEmpty: Boolean,
    prioritizeSyllableSync: Boolean,
    currentSource: com.varun.obsidian.core.music.lyrics.LyricsSource?,
    displaySource: com.varun.obsidian.core.music.lyrics.LyricsSource?,
    lyricsProviderStates: Map<com.varun.obsidian.core.music.lyrics.LyricsSource, com.varun.obsidian.core.music.lyrics.LyricsProviderState>,
    onSelectLyricsProvider: (com.varun.obsidian.core.music.lyrics.LyricsSource) -> Unit,
    onRefreshLyricsProviders: (() -> Unit)? = null,
    hazeState: dev.chrisbanes.haze.HazeState,
    transitionProgress: Float,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier) {
        val lyricsKey0 = remember(st.slot0Lyrics, displaySource, prioritizeSyllableSync) {
            if (st.slot0Lyrics.isEmpty()) "slot0_empty" else {
                val wordSync = st.slot0Lyrics.any { it.words.isNotEmpty() && !it.wordsAreSynthetic }
                "${displaySource?.name}_${wordSync}_${st.slot0Lyrics.size}_${st.slot0Lyrics.firstOrNull()?.startTimeMs}_${st.slot0Lyrics.firstOrNull()?.text}"
            }
        }
        val lyricsKey1 = remember(st.slot1Lyrics, displaySource, prioritizeSyllableSync) {
            if (st.slot1Lyrics.isEmpty()) "slot1_empty" else {
                val wordSync = st.slot1Lyrics.any { it.words.isNotEmpty() && !it.wordsAreSynthetic }
                "${displaySource?.name}_${wordSync}_${st.slot1Lyrics.size}_${st.slot1Lyrics.firstOrNull()?.startTimeMs}_${st.slot1Lyrics.firstOrNull()?.text}"
            }
        }

        CrossfadingLyricsContainer(
            isTransitioning = st.xfadeState.isTransitioning,
            progress = transitionProgress,
            activeSlot = st.activeLyricsSlot,
            slot0Content = {
                androidx.compose.runtime.key(lyricsKey0) {
                    PlayerLyricsSlotView(
                        lyricsStyle = lyricsStyle,
                        lyrics = st.slot0Lyrics,
                        currentPositionFlow = st.slot0PositionFlow,
                        playbackState = playbackState,
                        onSeek = onSeek,
                        artworkUri = artworkUri,
                        lyricsBlur = lyricsBlur,
                        isLoading = isLyricsLoading && st.slot0Lyrics.isEmpty(),
                        syncedLyrics = syncedLyrics,
                        lyricsSourcesEmpty = lyricsSourcesEmpty,
                        prioritizeSyllableSync = prioritizeSyllableSync,
                        currentSource = currentSource,
                        displaySource = displaySource,
                        lyricsProviderStates = lyricsProviderStates,
                        onSelectLyricsProvider = onSelectLyricsProvider,
                        onRefreshLyricsProviders = onRefreshLyricsProviders,
                        hazeState = hazeState
                    )
                }
            },
            slot1Content = {
                androidx.compose.runtime.key(lyricsKey1) {
                    PlayerLyricsSlotView(
                        lyricsStyle = lyricsStyle,
                        lyrics = st.slot1Lyrics,
                        currentPositionFlow = st.slot1PositionFlow,
                        playbackState = playbackState,
                        onSeek = onSeek,
                        artworkUri = artworkUri,
                        lyricsBlur = lyricsBlur,
                        isLoading = isLyricsLoading && st.slot1Lyrics.isEmpty(),
                        syncedLyrics = syncedLyrics,
                        lyricsSourcesEmpty = lyricsSourcesEmpty,
                        prioritizeSyllableSync = prioritizeSyllableSync,
                        currentSource = currentSource,
                        displaySource = displaySource,
                        lyricsProviderStates = lyricsProviderStates,
                        onSelectLyricsProvider = onSelectLyricsProvider,
                        onRefreshLyricsProviders = onRefreshLyricsProviders,
                        hazeState = hazeState
                    )
                }
            }
        )
    }
}

@Composable
private fun PlayerLyricsSlotView(
    lyricsStyle: String,
    lyrics: List<com.varun.obsidian.core.music.LyricLine>,
    currentPositionFlow: kotlinx.coroutines.flow.StateFlow<Long>,
    playbackState: PlaybackState,
    onSeek: (Long) -> Unit,
    artworkUri: String?,
    lyricsBlur: Boolean,
    isLoading: Boolean,
    syncedLyrics: Boolean,
    lyricsSourcesEmpty: Boolean,
    prioritizeSyllableSync: Boolean,
    currentSource: com.varun.obsidian.core.music.lyrics.LyricsSource?,
    displaySource: com.varun.obsidian.core.music.lyrics.LyricsSource?,
    lyricsProviderStates: Map<com.varun.obsidian.core.music.lyrics.LyricsSource, com.varun.obsidian.core.music.lyrics.LyricsProviderState>,
    onSelectLyricsProvider: (com.varun.obsidian.core.music.lyrics.LyricsSource) -> Unit,
    onRefreshLyricsProviders: (() -> Unit)? = null,
    hazeState: dev.chrisbanes.haze.HazeState
) {
    when {
        lyricsStyle == LyricsStyleNormalizer.DYNAMIC -> {
            ModernDynamicLyricsView(
                lyrics = lyrics,
                currentPositionFlow = currentPositionFlow,
                playbackState = playbackState,
                onSeek = onSeek,
                artworkUri = artworkUri,
                lyricsBlur = lyricsBlur,
                showFluidBackground = false,
                syncedLyrics = syncedLyrics,
                prioritizeSyllableSync = prioritizeSyllableSync,
                currentSource = currentSource,
                displaySource = displaySource,
                lyricsProviderStates = lyricsProviderStates,
                onSelectLyricsProvider = onSelectLyricsProvider,
                onRefreshLyricsProviders = onRefreshLyricsProviders,
                hazeState = hazeState,
                modifier = Modifier.fillMaxSize()
            )
        }
        lyricsStyle == LyricsStyleNormalizer.KINETIC -> {
            KineticLyricsView(
                lyrics = lyrics,
                currentPositionFlow = currentPositionFlow,
                playbackState = playbackState,
                onSeek = onSeek,
                artworkUri = artworkUri,
                lyricsBlur = lyricsBlur,
                syncedLyrics = syncedLyrics,
                currentSource = currentSource,
                displaySource = displaySource,
                isLoading = isLoading,
                lyricsProviderStates = lyricsProviderStates,
                onSelectLyricsProvider = onSelectLyricsProvider,
                onRefreshLyricsProviders = onRefreshLyricsProviders,
                hazeState = hazeState,
                modifier = Modifier.fillMaxSize()
            )
        }
        lyricsStyle == LyricsStyleNormalizer.TIMELINE -> {
            TimelineLyricsView(
                lyrics = lyrics,
                currentPositionFlow = currentPositionFlow,
                playbackState = playbackState,
                onSeek = onSeek,
                artworkUri = artworkUri,
                lyricsBlur = lyricsBlur,
                syncedLyrics = syncedLyrics,
                currentSource = currentSource,
                displaySource = displaySource,
                isLoading = isLoading,
                lyricsProviderStates = lyricsProviderStates,
                onSelectLyricsProvider = onSelectLyricsProvider,
                onRefreshLyricsProviders = onRefreshLyricsProviders,
                hazeState = hazeState,
                modifier = Modifier.fillMaxSize()
            )
        }
        else -> {
            SyncedLyricsView(
                lyrics = lyrics,
                currentPositionFlow = currentPositionFlow,
                playbackState = playbackState,
                onSeek = onSeek,
                lyricsBlur = lyricsBlur,
                isLoading = isLoading,
                syncedLyrics = syncedLyrics,
                lyricsSourcesEmpty = lyricsSourcesEmpty,
                prioritizeSyllableSync = prioritizeSyllableSync,
                currentSource = currentSource,
                displaySource = displaySource,
                lyricsProviderStates = lyricsProviderStates,
                onSelectLyricsProvider = onSelectLyricsProvider,
                onRefreshLyricsProviders = onRefreshLyricsProviders,
                hazeState = hazeState,
                artworkUri = artworkUri,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

private class PlayerMainContentState(initialLyrics: List<com.varun.obsidian.core.music.LyricLine> = emptyList()) {

    var isLyricsOpen by androidx.compose.runtime.mutableStateOf(false)

    var showExtraControls by androidx.compose.runtime.mutableStateOf(false)

    var activeLyricsSlot by androidx.compose.runtime.mutableStateOf(0)

    val xfadeState = CrossfadeVisualState()

    val canvasLighting = CanvasLightingHolder()

    var isControlsHidden by androidx.compose.runtime.mutableStateOf(false)

    var isArtworkExpanded by androidx.compose.runtime.mutableStateOf(false)

    var isArtworkSketchActive by androidx.compose.runtime.mutableStateOf(false)

    var slot0Lyrics by androidx.compose.runtime.mutableStateOf<List<com.varun.obsidian.core.music.LyricLine>>(initialLyrics)

    var slot1Lyrics by androidx.compose.runtime.mutableStateOf<List<com.varun.obsidian.core.music.LyricLine>>(emptyList())

    val slot0PositionFlow = kotlinx.coroutines.flow.MutableStateFlow(0L)

    val slot1PositionFlow = kotlinx.coroutines.flow.MutableStateFlow(0L)

    var transitionProgressTarget by androidx.compose.runtime.mutableStateOf(0f)

    var interactionCounter by androidx.compose.runtime.mutableStateOf(0)

    var showPlaylistSheet by androidx.compose.runtime.mutableStateOf(false)

    var showQueueSheet by androidx.compose.runtime.mutableStateOf(false)

    var showMenuSheet by androidx.compose.runtime.mutableStateOf(false)

    var menuTriggerBounds: androidx.compose.ui.geometry.Rect = androidx.compose.ui.geometry.Rect.Zero

    var playlistTriggerBounds: androidx.compose.ui.geometry.Rect = androidx.compose.ui.geometry.Rect.Zero

    var queueTriggerBounds: androidx.compose.ui.geometry.Rect = androidx.compose.ui.geometry.Rect.Zero

    var menuTriggerAlpha by androidx.compose.runtime.mutableStateOf(1f)

    var playlistTriggerAlpha by androidx.compose.runtime.mutableStateOf(1f)

    var queueTriggerAlpha by androidx.compose.runtime.mutableStateOf(1f)

    var showDownloadSheet by androidx.compose.runtime.mutableStateOf(false)

    var showAudioPipelineDialog by androidx.compose.runtime.mutableStateOf(false)

    var alertMessage by androidx.compose.runtime.mutableStateOf<String?>(null)

    var alertCounter by androidx.compose.runtime.mutableStateOf(0)

    fun showAlert(message: String) {
        alertMessage = message
        alertCounter++
    }

    val nextPositionFlow: kotlinx.coroutines.flow.MutableStateFlow<Long>

        get() = if (activeLyricsSlot == 0) slot1PositionFlow else slot0PositionFlow

}

@Composable
private fun PlayerAlertBanner(
    mainContentState: PlayerMainContentState,
    modifier: Modifier = Modifier
) {
    LaunchedEffect(mainContentState.alertCounter) {
        if (mainContentState.alertMessage != null) {
            kotlinx.coroutines.delay(2200L)
            mainContentState.alertMessage = null
        }
    }

    val message = mainContentState.alertMessage
    androidx.compose.animation.AnimatedVisibility(
        visible = message != null,
        enter = androidx.compose.animation.fadeIn(tween(180)) +
            androidx.compose.animation.slideInVertically(tween(220)) { -it / 2 },
        exit = androidx.compose.animation.fadeOut(tween(180)) +
            androidx.compose.animation.slideOutVertically(tween(180)) { -it / 2 },
        modifier = modifier
            .statusBarsPadding()
            .padding(top = 12.dp, start = 24.dp, end = 24.dp)
    ) {
        androidx.compose.material3.Surface(
            shape = RoundedCornerShape(50),
            color = Color(0xEB18181C),
            border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
            shadowElevation = 10.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = message.orEmpty(),
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
            }
        }
    }
}



/**

 * Extracted from PlayerScreen to keep that composable under the ART verifier's

 * method-size limit (VerifyError on class load for very large methods). Holds the

 * lyrics containers (default + swept style) and the controls column. All mutable

 * UI state lives on [PlayerMainContentState] so both halves stay in sync.

 */

@Composable

private fun PlayerMainContent(

    st: PlayerMainContentState,

    hazeState: dev.chrisbanes.haze.HazeState,

    playbackState: PlaybackState,

    currentPositionFlow: kotlinx.coroutines.flow.StateFlow<Long>,

    currentMediaItem: androidx.media3.common.MediaItem?,

    lyricsStyle: String,

    lyricsBlur: Boolean,

    currentTitle: String,

    currentArtist: String,

    isLyricsLoading: Boolean,

    showBlurredCanvas: Boolean,

    controlsOffsetY: Float,

    controlsAlpha: Float,

    crossfadeLiveState: com.varun.obsidian.core.playback.CrossfadeCoordinator.CrossfadeState,

    canvasPlayer: androidx.media3.exoplayer.ExoPlayer? = null,

    isImmersive: Boolean = false,

    isCanvasActive: Boolean = false,

    isCanvasMode: Boolean = false,

    isCanvasMinimized: Boolean = false,

    canvasMinimizeProgress: Float = 0f,

    canvasFrameTickProvider: () -> Int = { 0 },

    onWakeControls: () -> Unit = {},

    onToggleCanvasImmersive: () -> Unit = {},

    onToggleArtworkImmersive: () -> Unit = {},

    onNext: () -> Unit,

    onPrevious: () -> Unit,

    onPlayPause: () -> Unit,

    onShuffleClick: () -> Unit,

    onRepeatClick: () -> Unit,

    transitionProgress: Float,

    lyricsAnimProgressProvider: () -> Float,
    isLyricsVisible: Boolean,
    isReducedMotion: Boolean = false,
    isPlayerVisible: Boolean = true,
    onSeek: (Long) -> Unit,

    onArtistClick: (String) -> Unit,

    onAlbumClick: ((String) -> Unit)? = null,

    onStartSleepTimer: (Long) -> Unit,

    onStartSleepTimerEndOfTrack: () -> Unit,

    onCancelSleepTimer: () -> Unit,

    useUnifiedMorphSlots: Boolean = false,
    expansionProgressProvider: () -> Float = { 1f },
    isCircleEntryProvider: () -> Boolean = { false },
    targetCoordinates: PlayerTargetCoordinates? = null,
    deckState: PlayerOverlayDeckState? = null,
    playerRootCoordsProvider: () -> LayoutCoordinates? = { null },

    actionViewModel: PlayerActionViewModel

) {

    val progressBarStyle by actionViewModel.userPreferencesManager.progressBarStyleFlow.collectAsStateWithLifecycle()

    val musicQuality by actionViewModel.userPreferencesManager.musicQualityFlow.collectAsStateWithLifecycle()

    val audioQualityMap by actionViewModel.audioQuality.collectAsStateWithLifecycle()

    val syncedLyrics by actionViewModel.userPreferencesManager.syncedLyricsFlow.collectAsStateWithLifecycle()

    val crossfadeLiveState by actionViewModel.crossfadeState.collectAsStateWithLifecycle()

    val isEngineCrossfading = crossfadeLiveState.isCrossfading

    val lyricsSources by actionViewModel.userPreferencesManager.lyricsSourcesFlow.collectAsStateWithLifecycle()

    val prioritizeSyllableSync by actionViewModel.userPreferencesManager.prioritizeSyllableSyncFlow.collectAsStateWithLifecycle()

    val currentLyricsSource by actionViewModel.currentLyricsSource.collectAsStateWithLifecycle()

    val currentDisplaySource by actionViewModel.currentDisplaySource.collectAsStateWithLifecycle()

    val lyricsProviderStates by actionViewModel.lyricsProviderStates.collectAsStateWithLifecycle()



    NonInlineBlock {

            Box(modifier = Modifier.fillMaxSize()) {

                // Default/Synced LyricsView: stays inside the masked offscreen box (Swept, Kinetic & Timeline render true edge-to-edge)

                if (lyricsStyle != "Obsidian Style" && lyricsStyle != LyricsStyleNormalizer.KINETIC && lyricsStyle != LyricsStyleNormalizer.TIMELINE && isLyricsVisible) {

                    CrossfadingPlayerLyricsSlots(
                        st = st,
                        lyricsStyle = lyricsStyle,
                        playbackState = playbackState,
                        onSeek = onSeek,
                        artworkUri = currentMediaItem?.mediaMetadata?.artworkUri?.toString(),
                        lyricsBlur = lyricsBlur,
                        isLyricsLoading = isLyricsLoading,
                        syncedLyrics = syncedLyrics,
                        lyricsSourcesEmpty = lyricsSources.isEmpty(),
                        prioritizeSyllableSync = prioritizeSyllableSync,
                        currentSource = currentLyricsSource,
                        displaySource = currentDisplaySource,
                        lyricsProviderStates = lyricsProviderStates,
                        onSelectLyricsProvider = actionViewModel::selectLyricsProvider,
                        onRefreshLyricsProviders = actionViewModel::refreshLyricsSearch,
                        hazeState = hazeState,
                        transitionProgress = transitionProgress,
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(1f)
                            .graphicsLayer {
                                val progress = lyricsAnimProgressProvider()
                                alpha = progress
                                translationY = if (isReducedMotion) 0f else (size.height * 0.12f * (1f - progress))
                            }
                    )

                }



                // Controls View

                val isLandscape = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
                val landscapeCompactDeck = isLandscape && LocalConfiguration.current.screenHeightDp < 480
                val actionBtnSize = if (landscapeCompactDeck) 48.dp else 54.dp
                val actionIconSize = if (landscapeCompactDeck) 22.dp else 24.dp
                val addIconSize = if (landscapeCompactDeck) 24.dp else 28.dp
                val extraOuterSize = if (landscapeCompactDeck) 48.dp else 52.dp
                val extraInnerSize = if (landscapeCompactDeck) 46.dp else 48.dp
                val extraIconSize = if (landscapeCompactDeck) 22.dp else 26.dp

                val isControlsVisible by remember {
                    androidx.compose.runtime.derivedStateOf {
                        !st.isLyricsOpen || lyricsAnimProgressProvider() < 0.995f
                    }
                }

                if (isControlsVisible) {

                    val lyricsPointerBlocker = if (st.isLyricsOpen) {
                        Modifier.pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        }
                    } else Modifier

                    val canvasTapModifier = if (!st.isLyricsOpen && isCanvasMode) {
                        Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onToggleCanvasImmersive
                        )
                    } else Modifier

                    val renderControlsDeck: @Composable (Modifier) -> Unit = { deckContainerModifier ->

                        // Controls container (from minor upper side of music name down to bottom).
                        // Empty space taps and button taps here must NEVER trigger immersive mode.
                        Box(

                            modifier = deckContainerModifier

                                .clickable(

                                    interactionSource = remember { MutableInteractionSource() },

                                    indication = null,

                                    enabled = true,

                                    onClick = { /* Consume clicks in controls & pill area to prevent toggling immersive mode */ }

                                )

                        ) {

                            Column(

                                modifier = Modifier

                                    .fillMaxWidth()

                                    .padding(

                                        start = if (isLandscape && !isCanvasMode) 12.dp else (24.dp - 10.dp * canvasMinimizeProgress).coerceAtLeast(14.dp),

                                        end = if (isLandscape && !isCanvasMode) 24.dp else (24.dp - 10.dp * canvasMinimizeProgress).coerceAtLeast(14.dp),

                                        bottom = if (isLandscape) (8.dp + 4.dp * canvasMinimizeProgress) else (12.dp * canvasMinimizeProgress).coerceAtLeast(0.dp)

                                    )

                            ) {

                                // 1. Title Row & Symmetrical Adaptive Canvas Pill

                                val titleRowHeight = (if (landscapeCompactDeck) 54.dp else 58.dp) + 16.dp * canvasMinimizeProgress

                                Box(

                                    modifier = Modifier

                                        .fillMaxWidth()

                                        .height(titleRowHeight)

                                ) {

                                    // Symmetrical Frosted Glass Pill with Liquid Glass Lensing (1:1 lockstep with Title Row bounds).
                                    // Kept mounted while isCanvasMode so Haze RenderEffect never cold-flashes on Normal <-> Immersive toggle.

                                    if (isCanvasMode) {

                                        val pillRadius = 37.dp

                                        val nodes = st.canvasLighting.nodes
                                        val node0 = nodes.getOrNull(0) ?: CanvasLightingNode(0.12f, 0f, Color.White)
                                        val node1 = nodes.getOrNull(1) ?: CanvasLightingNode(0.31f, 0f, Color.White)
                                        val node2 = nodes.getOrNull(2) ?: CanvasLightingNode(0.50f, 0f, Color.White)
                                        val node3 = nodes.getOrNull(3) ?: CanvasLightingNode(0.69f, 0f, Color.White)
                                        val node4 = nodes.getOrNull(4) ?: CanvasLightingNode(0.88f, 0f, Color.White)

                                        // Complete void threshold: if maxLum < 0.015 (pitch black), voidFactor = 0 (strictly no reflection)
                                        val voidFactor = ((st.canvasLighting.maxLuminance - 0.015f) / 0.035f).coerceIn(0f, 1f)

                                        // Independent animated alpha & tint for each stationary node.
                                        // Fixed spatial locations mean zero horizontal shift/sliding across the rim.
                                        // Smooth 260ms easing ensures smooth animated fade when entering dark/black scenes.
                                        val animatedLum0 by androidx.compose.animation.core.animateFloatAsState(
                                            targetValue = if (node0.luminance >= 0.02f) node0.luminance else 0f,
                                            animationSpec = androidx.compose.animation.core.tween(260, easing = androidx.compose.animation.core.FastOutSlowInEasing),
                                            label = "pill_node0_lum"
                                        )
                                        val animatedTint0 by androidx.compose.animation.animateColorAsState(
                                            targetValue = node0.tintColor,
                                            animationSpec = androidx.compose.animation.core.tween(260, easing = androidx.compose.animation.core.LinearEasing),
                                            label = "pill_node0_tint"
                                        )

                                        val animatedLum1 by androidx.compose.animation.core.animateFloatAsState(
                                            targetValue = if (node1.luminance >= 0.02f) node1.luminance else 0f,
                                            animationSpec = androidx.compose.animation.core.tween(260, easing = androidx.compose.animation.core.FastOutSlowInEasing),
                                            label = "pill_node1_lum"
                                        )
                                        val animatedTint1 by androidx.compose.animation.animateColorAsState(
                                            targetValue = node1.tintColor,
                                            animationSpec = androidx.compose.animation.core.tween(260, easing = androidx.compose.animation.core.LinearEasing),
                                            label = "pill_node1_tint"
                                        )

                                        val animatedLum2 by androidx.compose.animation.core.animateFloatAsState(
                                            targetValue = if (node2.luminance >= 0.02f) node2.luminance else 0f,
                                            animationSpec = androidx.compose.animation.core.tween(260, easing = androidx.compose.animation.core.FastOutSlowInEasing),
                                            label = "pill_node2_lum"
                                        )
                                        val animatedTint2 by androidx.compose.animation.animateColorAsState(
                                            targetValue = node2.tintColor,
                                            animationSpec = androidx.compose.animation.core.tween(260, easing = androidx.compose.animation.core.LinearEasing),
                                            label = "pill_node2_tint"
                                        )

                                        val animatedLum3 by androidx.compose.animation.core.animateFloatAsState(
                                            targetValue = if (node3.luminance >= 0.02f) node3.luminance else 0f,
                                            animationSpec = androidx.compose.animation.core.tween(260, easing = androidx.compose.animation.core.FastOutSlowInEasing),
                                            label = "pill_node3_lum"
                                        )
                                        val animatedTint3 by androidx.compose.animation.animateColorAsState(
                                            targetValue = node3.tintColor,
                                            animationSpec = androidx.compose.animation.core.tween(260, easing = androidx.compose.animation.core.LinearEasing),
                                            label = "pill_node3_tint"
                                        )

                                        val animatedLum4 by androidx.compose.animation.core.animateFloatAsState(
                                            targetValue = if (node4.luminance >= 0.02f) node4.luminance else 0f,
                                            animationSpec = androidx.compose.animation.core.tween(260, easing = androidx.compose.animation.core.FastOutSlowInEasing),
                                            label = "pill_node4_lum"
                                        )
                                        val animatedTint4 by androidx.compose.animation.animateColorAsState(
                                            targetValue = node4.tintColor,
                                            animationSpec = androidx.compose.animation.core.tween(260, easing = androidx.compose.animation.core.LinearEasing),
                                            label = "pill_node4_tint"
                                        )

                                        val morphSettledState = LocalPlayerMorphSettled.current
                                        Box(

                                            modifier = Modifier

                                                .matchParentSize()

                                                .graphicsLayer {
                                                    alpha = canvasMinimizeProgress.coerceAtLeast(0.004f)
                                                }

                                                .clip(RoundedCornerShape(pillRadius))

                                                .background(Color(0xFF0F1117).copy(alpha = 0.52f))

                                                .then(

                                                    Modifier.optimizedHazeEffect(

                                                        state = hazeState,

                                                        style = HazeStyle(

                                                            backgroundColor = Color(0xFF0F1117).copy(alpha = 0.42f),

                                                            tints = listOf(

                                                                HazeTint(Color.White.copy(alpha = 0.08f)),

                                                                HazeTint(Color.Black.copy(alpha = 0.28f))

                                                            ),

                                                            blurRadius = 38.dp,

                                                            noiseFactor = 0f,

                                                            fallbackTint = HazeTint(Color.Transparent)

                                                        )

                                                    ) {

                                                        val settled = morphSettledState?.value ?: true
                                                        inputScale = dev.chrisbanes.haze.HazeInputScale.Fixed(0.5f)

                                                        blurEnabled = settled
                                                        canDrawArea = { settled && canvasMinimizeProgress > 0.005f }

                                                    }

                                                )

                                                .drawWithCache {

                                                    val strokeWidth = 1.35.dp.toPx()

                                                    val inset = strokeWidth / 2f

                                                    val radiusPx = pillRadius.toPx()

                                                    val rimRadiusPx = (radiusPx - inset).coerceAtLeast(0f)

                                                    // Open Top Meniscus Path: Covers only the upward rim and shoulders; zero bottom stroke

                                                    val topMeniscusPath = Path().apply {

                                                        moveTo(inset, inset + rimRadiusPx)

                                                        arcTo(

                                                            rect = Rect(inset, inset, inset + rimRadiusPx * 2f, inset + rimRadiusPx * 2f),

                                                            startAngleDegrees = 180f,

                                                            sweepAngleDegrees = 90f,

                                                            forceMoveTo = false

                                                        )

                                                        lineTo(size.width - inset - rimRadiusPx, inset)

                                                        arcTo(

                                                            rect = Rect(size.width - inset - rimRadiusPx * 2f, inset, size.width - inset, inset + rimRadiusPx * 2f),

                                                            startAngleDegrees = 270f,

                                                            sweepAngleDegrees = 90f,

                                                            forceMoveTo = false

                                                        )

                                                    }

                                                    // Calculate individual alpha for each stationary node:
                                                    // Perceptual response curve makes minor light in dark scenes (0.02 - 0.15) clearly visible (0.28 - 0.45)
                                                    // Each node fades smoothly to 0 over 260ms when the canvas goes black
                                                    val alpha0 = if (animatedLum0 > 0.01f) ((0.15f + 0.80f * java.lang.Math.pow(animatedLum0.toDouble(), 0.65).toFloat()) * voidFactor * canvasMinimizeProgress).coerceIn(0f, 0.95f) else 0f
                                                    val alpha1 = if (animatedLum1 > 0.01f) ((0.15f + 0.80f * java.lang.Math.pow(animatedLum1.toDouble(), 0.65).toFloat()) * voidFactor * canvasMinimizeProgress).coerceIn(0f, 0.95f) else 0f
                                                    val alpha2 = if (animatedLum2 > 0.01f) ((0.15f + 0.80f * java.lang.Math.pow(animatedLum2.toDouble(), 0.65).toFloat()) * voidFactor * canvasMinimizeProgress).coerceIn(0f, 0.95f) else 0f
                                                    val alpha3 = if (animatedLum3 > 0.01f) ((0.15f + 0.80f * java.lang.Math.pow(animatedLum3.toDouble(), 0.65).toFloat()) * voidFactor * canvasMinimizeProgress).coerceIn(0f, 0.95f) else 0f
                                                    val alpha4 = if (animatedLum4 > 0.01f) ((0.15f + 0.80f * java.lang.Math.pow(animatedLum4.toDouble(), 0.65).toFloat()) * voidFactor * canvasMinimizeProgress).coerceIn(0f, 0.95f) else 0f

                                                    // Stationary multi-stop meniscus brush:
                                                    // Nodes are pinned at fixed coordinates (0.12, 0.31, 0.50, 0.69, 0.88), completely eliminating
                                                    // any horizontal shifting/sliding artifacts. Each location on the rim reflects its own light.
                                                    val stationaryLensingBrush = if (alpha0 > 0.01f || alpha1 > 0.01f || alpha2 > 0.01f || alpha3 > 0.01f || alpha4 > 0.01f) {
                                                        Brush.horizontalGradient(
                                                            0.00f to Color.Transparent,
                                                            0.03f to animatedTint0.copy(alpha = alpha0 * 0.5f),
                                                            0.12f to animatedTint0.copy(alpha = alpha0),
                                                            0.31f to animatedTint1.copy(alpha = alpha1),
                                                            0.50f to animatedTint2.copy(alpha = alpha2),
                                                            0.69f to animatedTint3.copy(alpha = alpha3),
                                                            0.88f to animatedTint4.copy(alpha = alpha4),
                                                            0.97f to animatedTint4.copy(alpha = alpha4 * 0.5f),
                                                            1.00f to Color.Transparent
                                                        )
                                                    } else null

                                                    onDrawWithContent {
                                                        drawContent()

                                                        if (stationaryLensingBrush != null) {
                                                            drawPath(
                                                                path = topMeniscusPath,
                                                                brush = stationaryLensingBrush,
                                                                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                                                            )
                                                        }
                                                    }
                                                }
                                        )

                                    }



                                    // Minimal white pill centered directly above the song title (pure graphicsLayer overlay):
                                    // - Shows "Waiting for host…" while the host is loading/buffering a track.
                                    // - Shows "Sync" (black icon + label) when the joiner switched to a different song.
                                    val ltRoomHeader by actionViewModel.listenTogetherManager.room.collectAsStateWithLifecycle()
                                    val ltDesyncedHeader by actionViewModel.listenTogetherManager.isDesyncedFromHost.collectAsStateWithLifecycle()
                                    val ltWaitForHost by actionViewModel.listenTogetherManager.prefs.waitForHostToLoad.collectAsStateWithLifecycle()
                                    val showWaitingPill = ltRoomHeader.inRoom && !ltRoomHeader.isHost &&
                                        !ltDesyncedHeader && ltWaitForHost && ltRoomHeader.waitingForHostToLoad && canvasMinimizeProgress < 0.25f
                                    val showSyncPill = ltRoomHeader.inRoom && !ltRoomHeader.isHost &&
                                        ltDesyncedHeader && canvasMinimizeProgress < 0.25f
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .align(Alignment.TopCenter)
                                            .zIndex(2f)
                                            .graphicsLayer {
                                                translationY = (-36).dp.toPx()
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        androidx.compose.animation.AnimatedVisibility(
                                            visible = showWaitingPill || showSyncPill,
                                            enter = fadeIn(animationSpec = tween(220, easing = FastOutSlowInEasing)) +
                                                scaleIn(initialScale = 0.80f, animationSpec = tween(240, easing = FastOutSlowInEasing)),
                                            exit = fadeOut(animationSpec = tween(180, easing = FastOutSlowInEasing)) +
                                                scaleOut(targetScale = 0.80f, animationSpec = tween(180, easing = FastOutSlowInEasing)),
                                        ) {
                                            if (showWaitingPill) {
                                                Row(
                                                    modifier = Modifier
                                                        .height(30.dp)
                                                        .background(Color.White.copy(alpha = 0.94f), CircleShape)
                                                        .clip(CircleShape)
                                                        .padding(horizontal = 12.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                                ) {
                                                    androidx.compose.material3.CircularProgressIndicator(
                                                        color = Color.Black,
                                                        strokeWidth = 1.8.dp,
                                                        modifier = Modifier.size(12.dp),
                                                    )
                                                    Text(
                                                        text = "Waiting for host to load…",
                                                        color = Color.Black,
                                                        fontSize = 11.5.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        maxLines = 1,
                                                    )
                                                }
                                            } else {
                                                Row(
                                                    modifier = Modifier
                                                        .height(30.dp)
                                                        .background(Color.White.copy(alpha = 0.94f), CircleShape)
                                                        .clip(CircleShape)
                                                        .pressableScale()
                                                        .clickable(
                                                            interactionSource = remember { MutableInteractionSource() },
                                                            indication = ripple(bounded = true, color = Color.Black.copy(alpha = 0.14f)),
                                                            onClick = {
                                                                st.interactionCounter++
                                                                actionViewModel.listenTogetherManager.syncWithHostNow()
                                                            },
                                                        )
                                                        .padding(horizontal = 12.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Sync,
                                                        contentDescription = "Sync",
                                                        tint = Color.Black,
                                                        modifier = Modifier.size(14.dp),
                                                    )
                                                    Text(
                                                        text = "Sync",
                                                        color = Color.Black,
                                                        fontSize = 12.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        maxLines = 1,
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    Row(

                                        modifier = Modifier

                                            .fillMaxSize()

                                            .padding(

                                                start = (18.dp * canvasMinimizeProgress).coerceAtLeast(0.dp),

                                                end = (14.dp * canvasMinimizeProgress).coerceAtLeast(0.dp)

                                            ),

                                        horizontalArrangement = Arrangement.SpaceBetween,

                                        verticalAlignment = Alignment.CenterVertically

                                    ) {

                                    // Title & Artist

                                    val displayTitle = if (st.xfadeState.isTransitioning && transitionProgress > 0.35f && !st.xfadeState.incomingTitleSnapshot.isNullOrEmpty()) {

                                        st.xfadeState.incomingTitleSnapshot!!

                                    } else if (st.xfadeState.lastSettledTitle.isNotEmpty() && (currentMediaItem?.mediaId == st.xfadeState.incomingTrackIdSnapshot || st.xfadeState.incomingTrackIdSnapshot == null)) {

                                        st.xfadeState.lastSettledTitle

                                    } else currentTitle



                                    val displayArtist = if (st.xfadeState.isTransitioning && transitionProgress > 0.35f && !st.xfadeState.incomingArtistSnapshot.isNullOrEmpty()) {

                                        st.xfadeState.incomingArtistSnapshot!!

                                    } else if (st.xfadeState.lastSettledArtist.isNotEmpty() && (currentMediaItem?.mediaId == st.xfadeState.incomingTrackIdSnapshot || st.xfadeState.incomingTrackIdSnapshot == null)) {

                                        st.xfadeState.lastSettledArtist

                                    } else currentArtist



                                    val titleFontSize = ((if (landscapeCompactDeck) 20f else 24f) - (if (landscapeCompactDeck) 4.5f else 7.5f) * canvasMinimizeProgress).sp

                                    val artistFontSize = ((if (landscapeCompactDeck) 15f else 18f) - (if (landscapeCompactDeck) 2.5f else 4.5f) * canvasMinimizeProgress).sp



                                    val currentVideoId = currentMediaItem?.mediaId ?: ""

                                    val rawAlbumId = currentMediaItem?.mediaMetadata?.extras?.getString("albumId")

                                    val albumId = rawAlbumId?.takeIf { it.startsWith("MPRE") || it.startsWith("OLAK") }



                                    var resolvedLinks by remember(currentVideoId) { mutableStateOf<com.varun.obsidian.core.music.TrackLinks?>(null) }

                                    LaunchedEffect(currentVideoId) {

                                        if (shouldFetchTrackLinks(currentVideoId)) {

                                            resolvedLinks = actionViewModel.getTrackLinks(currentVideoId)

                                        }

                                    }

                                    val activeAlbumId = albumId ?: resolvedLinks?.albumId



                                    var titleOverflowing by remember { mutableStateOf(false) }



                                    val titleStyle = MaterialTheme.typography.headlineMedium.copy(
                                        shadow = null,
                                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                                        fontSize = titleFontSize,
                                        lineHeight = titleFontSize * if (landscapeCompactDeck) 1.15f else 1.25f
                                    )
                                    val artistStyle = MaterialTheme.typography.titleMedium.copy(
                                        shadow = null,
                                        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                                        fontSize = artistFontSize
                                    )

                                    val primaryArtistIdFromExtras = currentMediaItem?.mediaMetadata?.extras?.getString("artistId")
                                        ?.takeIf { it.startsWith("UC") || it.startsWith("FE") }
                                    val browseIdsFromExtras = remember(currentMediaItem) {
                                        readArtistBrowseIdsFromExtras(currentMediaItem?.mediaMetadata?.extras)
                                    }
                                    val mergedArtistBrowseIds = remember(browseIdsFromExtras, resolvedLinks) {
                                        if (resolvedLinks?.artistBrowseIds.isNullOrEmpty()) {
                                            browseIdsFromExtras
                                        } else {
                                            browseIdsFromExtras + resolvedLinks!!.artistBrowseIds
                                        }
                                    }

                                    val artistCreditsList = remember(displayArtist, resolvedLinks, primaryArtistIdFromExtras, mergedArtistBrowseIds) {

                                        splitCreditLine(

                                            artist = displayArtist,

                                            primaryArtistId = resolvedLinks?.artistId ?: primaryArtistIdFromExtras,

                                            artistBrowseIds = mergedArtistBrowseIds,

                                        )

                                    }



                                    SideEffect {
                                        deckState?.let { ds ->
                                            ds.displayTitle = displayTitle
                                            ds.albumTargetId = activeAlbumId
                                        }
                                    }

                                    Column(

                                        modifier = Modifier

                                            .weight(1f)

                                            .padding(end = 12.dp),

                                        verticalArrangement = Arrangement.Center

                                    ) {

                                        Box(modifier = Modifier.fillMaxWidth()) {
                                            if (useUnifiedMorphSlots) {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(if (landscapeCompactDeck) 26.dp else 30.dp)
                                                        .onGloballyPositioned { coords ->
                                                            if (canvasMinimizeProgress <= 0.01f) {
                                                                val rootCoords = playerRootCoordsProvider()
                                                                val pos = if (rootCoords != null && rootCoords.isAttached && coords.isAttached) {
                                                                    rootCoords.localPositionOf(coords, Offset.Zero)
                                                                } else {
                                                                    coords.positionInRoot()
                                                                }
                                                                targetCoordinates?.let { tc ->
                                                                    tc.titleTopLeft = pos
                                                                    tc.titleWidthPx = coords.size.width.toFloat()
                                                                }
                                                            }
                                                        }
                                                )
                                            }

                                            Box(
                                                modifier = Modifier.graphicsLayer {
                                                    alpha = if (useUnifiedMorphSlots) computeMorphControlsHandoff(expansionProgressProvider()) else 1f
                                                }
                                            ) {
                                                androidx.compose.animation.AnimatedContent(

                                                    targetState = displayTitle,

                                                    transitionSpec = {

                                                        (fadeIn(tween(350, easing = FastOutSlowInEasing)) +

                                                         slideInVertically(spring(dampingRatio = 0.75f, stiffness = 400f), initialOffsetY = { it / 4 })).togetherWith(

                                                            fadeOut(tween(200, easing = FastOutSlowInEasing)) +

                                                            slideOutVertically(spring(dampingRatio = 0.75f, stiffness = 400f), targetOffsetY = { -it / 4 })

                                                        )

                                                    },

                                                    label = "player_title_anim"

                                                ) { t ->

                                                    MarqueeText(

                                                        text = t,

                                                        style = titleStyle,

                                                        color = Color.White,

                                                        enabled = true,

                                                        enableTextBlur = (canvasMinimizeProgress < 0.05f),

                                                        onOverflowChange = { titleOverflowing = it },

                                                        modifier = Modifier.opensPage(activeAlbumId) { id ->

                                                            onAlbumClick?.invoke(id)

                                                        }

                                                    )

                                                }
                                            }
                                        }

                                        Spacer(modifier = Modifier.height((3.dp * (1f - canvasMinimizeProgress * 0.25f)).coerceAtLeast(2.dp)))

                                        Box(
                                            modifier = Modifier.graphicsLayer {
                                                if (useUnifiedMorphSlots) {
                                                    val p = expansionProgressProvider()
                                                    val artistP = FluidMorphCurve.transform(phaseProgress(p, 0.28f, 0.78f))
                                                    alpha = artistP
                                                    translationY = 14.dp.toPx() * (1f - artistP)
                                                }
                                            }
                                        ) {
                                        androidx.compose.animation.AnimatedContent(

                                            targetState = displayArtist,

                                            transitionSpec = {

                                                (fadeIn(tween(350, easing = FastOutSlowInEasing)) +

                                                 slideInVertically(spring(dampingRatio = 0.75f, stiffness = 400f), initialOffsetY = { it / 4 })).togetherWith(

                                                    fadeOut(tween(200, easing = FastOutSlowInEasing)) +

                                                    slideOutVertically(spring(dampingRatio = 0.75f, stiffness = 400f), targetOffsetY = { -it / 4 })

                                                )

                                            },

                                            label = "player_artist_anim"

                                        ) { a ->

                                            val credits = if (a == displayArtist) artistCreditsList else splitCreditLine(a)

                                            ArtistCreditsMarquee(

                                                text = a,

                                                credits = credits,

                                                style = artistStyle,

                                                color = Color.White.copy(alpha = 0.7f),

                                                enabled = true,

                                                enableTextBlur = (canvasMinimizeProgress < 0.05f),

                                                startDelayMillis = if (titleOverflowing) MARQUEE_ARTIST_STAGGER_MS else 0L,

                                                onOpenArtist = { browseId, name ->

                                                    val target = resolveClickedArtistTarget(

                                                        clickedBrowseId = browseId,

                                                        clickedName = name,

                                                        primaryArtistId = resolvedLinks?.artistId ?: primaryArtistIdFromExtras,

                                                        artistBrowseIds = mergedArtistBrowseIds,

                                                        credits = credits,

                                                    )

                                                    onArtistClick(target)

                                                }

                                            )

                                        }

                                        }

                                    }

                                    

                                    val endActionAreaWidth by androidx.compose.animation.core.animateDpAsState(

                                        targetValue = if (canvasMinimizeProgress > 0.01f) 96.dp else 44.dp,

                                        animationSpec = androidx.compose.animation.core.tween(420, easing = androidx.compose.animation.core.FastOutSlowInEasing),

                                        label = "endActionAreaWidth"

                                    )



                                    // 3-Dot Menu & Symmetrical Compact Play/Pause and Next Buttons

                                    Box(

                                        modifier = Modifier.width(endActionAreaWidth),

                                        contentAlignment = Alignment.CenterEnd

                                    ) {

                                        // 3-Dot Menu Button (kept mounted to avoid whiteGlassEffect cold-mount flicker mid-toggle)

                                        val moreAlpha = (1f - canvasMinimizeProgress * 1.5f).coerceIn(0f, 1f)

                                        Box(

                                            modifier = Modifier

                                                .onGloballyPositioned { coords -> st.menuTriggerBounds = coords.rectInRoot() }

                                                .size(44.dp)

                                                .graphicsLayer {

                                                    val morphReveal = if (useUnifiedMorphSlots) {
                                                        FluidMorphCurve.transform(phaseProgress(expansionProgressProvider(), 0.28f, 0.83f))
                                                    } else 1f
                                                    val effAlpha = (moreAlpha * morphReveal * st.menuTriggerAlpha).coerceIn(0f, 1f)
                                                    alpha = effAlpha.coerceAtLeast(0.004f)
                                                    val s = lerpFloat(0.72f, 1f, morphReveal) * (0.80f + 0.20f * moreAlpha)
                                                    scaleX = s
                                                    scaleY = s
                                                    translationY = if (useUnifiedMorphSlots) 14.dp.toPx() * (1f - morphReveal) else 0f

                                                }

                                                .whiteGlassEffect(hazeState, CircleShape)

                                                .then(if (moreAlpha > 0.1f) Modifier.pressableScale() else Modifier)

                                                .clickable(

                                                    interactionSource = remember { MutableInteractionSource() },

                                                    indication = null,

                                                    enabled = moreAlpha > 0.1f,

                                                    onClick = {

                                                        if (useUnifiedMorphSlots && expansionProgressProvider() < 0.70f) return@clickable

                                                        st.interactionCounter++

                                                        st.showMenuSheet = true

                                                    }

                                                ),

                                            contentAlignment = Alignment.Center

                                        ) {

                                            Icon(

                                                imageVector = Icons.Rounded.MoreVert,

                                                contentDescription = "Options",

                                                tint = Color.White,

                                                modifier = Modifier.size(22.dp)

                                            )

                                        }



                                        if (canvasMinimizeProgress > 0.4f) {

                                            // Symmetrical Compact Play/Pause & Next (centered vertically inside the pill)

                                            val miniControlsAlpha = ((canvasMinimizeProgress - 0.4f) / 0.6f).coerceIn(0f, 1f)

                                            Row(

                                                horizontalArrangement = Arrangement.spacedBy(8.dp),

                                                verticalAlignment = Alignment.CenterVertically,

                                                modifier = Modifier.graphicsLayer {

                                                    alpha = miniControlsAlpha

                                                    translationX = 12.dp.toPx() * (1f - miniControlsAlpha)

                                                    scaleX = 0.85f + 0.15f * miniControlsAlpha

                                                    scaleY = 0.85f + 0.15f * miniControlsAlpha

                                                }

                                            ) {

                                                // Compact Play/Pause: 42.dp unified circle + symbol
                                                PlayPauseButton(
                                                    isPlaying = playbackState.isPlaying,
                                                    isBuffering = playbackState.isBuffering,
                                                    onClick = {
                                                        st.interactionCounter++
                                                        onPlayPause()
                                                    },
                                                    iconSize = 22.dp,
                                                    tint = Color.Black,
                                                    circleBackgroundColor = Color.White,
                                                    pressable = true,
                                                    modifier = Modifier.size(42.dp)
                                                )



                                                // Compact Next: Clean floating next symbol without circle or outline

                                                Box(

                                                    modifier = Modifier.size(42.dp),

                                                    contentAlignment = Alignment.Center

                                                ) {

                                                    ObsidianSkipButton(

                                                        isNext = true,

                                                        iconSize = 22.dp,

                                                        tint = Color.White,

                                                        onClick = {

                                                            st.interactionCounter++

                                                            if (st.xfadeState.isTransitioning) {

                                                                st.xfadeState.reset()

                                                                st.transitionProgressTarget = 0f

                                                                actionViewModel.clearNextLyrics()

                                                            }

                                                            onNext()

                                                        },

                                                        modifier = Modifier.size(42.dp)

                                                    )

                                                }

                                            }

                                        }

                                    }

                                }

                            }

                                

                                androidx.compose.animation.AnimatedVisibility(

                                    visible = !(isCanvasActive && isCanvasMinimized),

                                    enter = androidx.compose.animation.expandVertically(

                                        animationSpec = androidx.compose.animation.core.tween(420, easing = androidx.compose.animation.core.FastOutSlowInEasing),

                                        expandFrom = Alignment.Top

                                    ) + androidx.compose.animation.fadeIn(

                                        animationSpec = androidx.compose.animation.core.tween(250)

                                    ),

                                    exit = androidx.compose.animation.shrinkVertically(

                                        animationSpec = androidx.compose.animation.core.tween(420, easing = androidx.compose.animation.core.FastOutSlowInEasing),

                                        shrinkTowards = Alignment.Top

                                    ) + androidx.compose.animation.fadeOut(

                                        animationSpec = androidx.compose.animation.core.tween(250)

                                    )

                                ) {

                                    Column(modifier = Modifier.fillMaxWidth()) {

                                        Spacer(modifier = Modifier.height(if (landscapeCompactDeck) 4.dp else if (isLandscape) 6.dp else 20.dp))



                                            // 2. Progress & Time

                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .graphicsLayer {
                                                        if (useUnifiedMorphSlots) {
                                                            val p = expansionProgressProvider()
                                                            val isCircle = isCircleEntryProvider()
                                                            if (isCircle) {
                                                                val scrubberReveal = FluidMorphCurve.transform(phaseProgress(p, 0.72f, 0.96f))
                                                                alpha = scrubberReveal
                                                                translationY = 10.dp.toPx() * (1f - scrubberReveal)
                                                            } else {
                                                                val revealP = FluidMorphCurve.transform(phaseProgress(p, 0.40f, 0.92f))
                                                                alpha = revealP
                                                                translationY = 18.dp.toPx() * (1f - revealP)
                                                            }
                                                        }
                                                    }
                                            ) {

                                                PlayerProgressRow(

                                                    currentPositionFlow = currentPositionFlow,

                                                    duration = playbackState.duration,

                                                    isPlaying = playbackState.isPlaying,

                                                    isBuffering = playbackState.isBuffering,

                                                    onSeek = { pos ->

                                                        st.interactionCounter++

                                                        onSeek(pos)

                                                    },

                                                    progressBarStyle = progressBarStyle,

                                                    musicQuality = musicQuality,

                                                    mediaId = currentMediaItem?.mediaId,

                                                    audioQualityMap = audioQualityMap,

                                                    userPreferencesManager = actionViewModel.userPreferencesManager,

                                                    crossfadeCoordinator = actionViewModel.crossfadeCoordinator,

                                                    dspManager = actionViewModel.jadooDspManager,

                                                    showAudioPipelineDialog = st.showAudioPipelineDialog,

                                                    onShowAudioPipelineDialogChange = {

                                                        st.showAudioPipelineDialog = it

                                                        st.interactionCounter++

                                                    },

                                                    onSliderBoundsChanged = { coords ->
                                                        if (useUnifiedMorphSlots && canvasMinimizeProgress <= 0.01f) {
                                                            val root = playerRootCoordsProvider()
                                                            val tc = targetCoordinates
                                                            if (root != null && tc != null && root.isAttached && coords.isAttached) {
                                                                tc.progressTrackRect = root.localBoundingBoxOf(coords, clipBounds = false)
                                                            }
                                                        }
                                                    },

                                                    isReducedMotion = isReducedMotion,

                                                    isPlayerVisible = if (useUnifiedMorphSlots) (LocalPlayerMorphSettled.current?.value ?: true) else isPlayerVisible

                                                )

                                            }



                                            Spacer(modifier = Modifier.height(((if (landscapeCompactDeck) 8.dp else if (isLandscape) 10.dp else 30.dp) * (1f - canvasMinimizeProgress)).coerceAtLeast(0.dp)))



                                            // 3. Playback Controls Row (physical LTR order matches mini player & progress timeline)
                                            androidx.compose.runtime.CompositionLocalProvider(
                                                androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr
                                            ) {
                                            Row(

                                                modifier = Modifier

                                                    .fillMaxWidth()

                                                    .graphicsLayer {

                                                        translationY = controlsOffsetY

                                                        alpha = controlsAlpha * (if (useUnifiedMorphSlots) computeMorphControlsHandoff(expansionProgressProvider()) else 1f)

                                                    },

                                                horizontalArrangement = Arrangement.SpaceEvenly,

                                                verticalAlignment = Alignment.CenterVertically

                                            ) {

                                    ObsidianSkipButton(

                                        isNext = false,

                                        iconSize = if (landscapeCompactDeck) 34.dp else 38.dp,

                                        tint = Color.White,

                                        onClick = {

                                            st.interactionCounter++

                                            if (st.xfadeState.isTransitioning) {

                                                st.xfadeState.reset()

                                                st.transitionProgressTarget = 0f

                                                actionViewModel.clearNextLyrics()

                                            }

                                            onPrevious()

                                        },

                                        modifier = Modifier
                                            .size(if (landscapeCompactDeck) 56.dp else 64.dp)
                                            .onGloballyPositioned { coords ->
                                                if (useUnifiedMorphSlots && canvasMinimizeProgress <= 0.01f) {
                                                    val rootCoords = playerRootCoordsProvider()
                                                    val pos = if (rootCoords != null && rootCoords.isAttached && coords.isAttached) {
                                                        rootCoords.localPositionOf(coords, Offset.Zero)
                                                    } else {
                                                        coords.positionInRoot()
                                                    }
                                                    targetCoordinates?.let { tc ->
                                                        tc.previousCenterX = pos.x + coords.size.width * 0.5f
                                                    }
                                                }
                                            }

                                    )



                                    PlayPauseButton(
                                        isPlaying = playbackState.isPlaying,
                                        isBuffering = playbackState.isBuffering,
                                        onClick = {
                                            st.interactionCounter++
                                            onPlayPause()
                                        },
                                        iconSize = if (landscapeCompactDeck) 38.dp else 44.dp,
                                        tint = Color.Black,
                                        circleBackgroundColor = Color.White,
                                        pressable = true,
                                        modifier = Modifier
                                            .size(if (landscapeCompactDeck) 68.dp else 76.dp)
                                            .onGloballyPositioned { coords ->
                                                if (useUnifiedMorphSlots && canvasMinimizeProgress <= 0.01f) {
                                                    val rootCoords = playerRootCoordsProvider()
                                                    val pos = if (rootCoords != null && rootCoords.isAttached && coords.isAttached) {
                                                        rootCoords.localPositionOf(coords, Offset.Zero)
                                                    } else {
                                                        coords.positionInRoot()
                                                    }
                                                    targetCoordinates?.let { tc ->
                                                        tc.playPauseCenterX = pos.x + coords.size.width * 0.5f
                                                        tc.controlsCenterY = pos.y + coords.size.height * 0.5f
                                                    }
                                                }
                                            }
                                    )



                                    ObsidianSkipButton(

                                        isNext = true,

                                        iconSize = if (landscapeCompactDeck) 34.dp else 38.dp,

                                        tint = Color.White,

                                        onClick = {

                                            st.interactionCounter++

                                            if (st.xfadeState.isTransitioning) {

                                                st.xfadeState.reset()

                                                st.transitionProgressTarget = 0f

                                                actionViewModel.clearNextLyrics()

                                            }

                                            onNext()

                                        },

                                        modifier = Modifier
                                            .size(if (landscapeCompactDeck) 56.dp else 64.dp)
                                            .onGloballyPositioned { coords ->
                                                if (useUnifiedMorphSlots && canvasMinimizeProgress <= 0.01f) {
                                                    val rootCoords = playerRootCoordsProvider()
                                                    val pos = if (rootCoords != null && rootCoords.isAttached && coords.isAttached) {
                                                        rootCoords.localPositionOf(coords, Offset.Zero)
                                                    } else {
                                                        coords.positionInRoot()
                                                    }
                                                    targetCoordinates?.let { tc ->
                                                        tc.nextCenterX = pos.x + coords.size.width * 0.5f
                                                    }
                                                }
                                            }

                                    )

                                } // closes Row 3
                                            } // closes LTR CompositionLocalProvider



                                Spacer(modifier = Modifier.height((if (landscapeCompactDeck) 12.dp else if (isLandscape) 12.dp else 20.dp) * (1f - canvasMinimizeProgress)))

                                // 4. Bottom Action Row

                                Row(

                                    modifier = Modifier

                                        .fillMaxWidth()

                                        .padding(horizontal = if (isLandscape) 8.dp else 24.dp)
                                        .graphicsLayer {
                                            if (useUnifiedMorphSlots) {
                                                val p = expansionProgressProvider()
                                                val revealP = FluidMorphCurve.transform(phaseProgress(p, 0.34f, 0.89f))
                                                alpha = revealP
                                                translationY = 18.dp.toPx() * (1f - revealP)
                                            }
                                        },

                                    horizontalArrangement = Arrangement.SpaceEvenly,

                                    verticalAlignment = Alignment.CenterVertically

                                ) {

                                // Lyrics

                                Box(

                                    modifier = Modifier

                                        .size(actionBtnSize)

                                        .whiteGlassEffect(hazeState, CircleShape)

                                        .background(if (st.isLyricsOpen) Color.White.copy(alpha = 0.16f) else Color.Transparent, CircleShape)

                                        .pressableScale()

                                        .clickable(

                                            interactionSource = remember { MutableInteractionSource() },

                                            indication = null,

                                            onClick = { 

                                                st.interactionCounter++

                                                if (st.isLyricsOpen) {

                                                    st.isLyricsOpen = false

                                                } else {

                                                    st.showPlaylistSheet = false

                                                    st.showQueueSheet = false

                                                    st.showMenuSheet = false

                                                    st.isLyricsOpen = true

                                                }

                                            }

                                        ),

                                    contentAlignment = Alignment.Center

                                ) {

                                    Icon(

                                        painter = androidx.compose.ui.res.painterResource(com.varun.obsidian.R.drawable.ic_player_lyrics),

                                        contentDescription = "Lyrics",

                                        tint = if (st.isLyricsOpen) Color.White else Color.White.copy(alpha = 0.8f),

                                        modifier = Modifier.size(actionIconSize)

                                    )

                                }

                                

                                // Add to Playlist (+)

                                Box(

                                    modifier = Modifier

                                        .onGloballyPositioned { coords -> st.playlistTriggerBounds = coords.rectInRoot() }

                                        .size(actionBtnSize)

                                        .graphicsLayer { alpha = st.playlistTriggerAlpha }

                                        .whiteGlassEffect(hazeState, CircleShape)

                                        .background(Color.Transparent)

                                        .pressableScale()

                                        .clickable(

                                            interactionSource = remember { MutableInteractionSource() },

                                            indication = null,

                                            onClick = { 

                                                st.interactionCounter++

                                                if (st.showPlaylistSheet) {

                                                    st.showPlaylistSheet = false

                                                } else {

                                                    st.isLyricsOpen = false

                                                    st.showQueueSheet = false

                                                    st.showMenuSheet = false

                                                    st.showPlaylistSheet = true 

                                                }

                                            }

                                        ),

                                    contentAlignment = Alignment.Center

                                ) {

                                    Icon(

                                        imageVector = Icons.Rounded.Add,

                                        contentDescription = "Add to Playlist",

                                        tint = Color.White.copy(alpha = 0.8f),

                                        modifier = Modifier.size(addIconSize)

                                    )

                                }

                                

                                // Queue

                                Box(

                                    modifier = Modifier

                                        .onGloballyPositioned { coords -> st.queueTriggerBounds = coords.rectInRoot() }

                                        .size(actionBtnSize)

                                        .graphicsLayer { alpha = st.queueTriggerAlpha }

                                        .whiteGlassEffect(hazeState, CircleShape)

                                        .background(if (st.showQueueSheet) Color.White.copy(alpha = 0.16f) else Color.Transparent, CircleShape)

                                        .pressableScale()

                                        .clickable(

                                            interactionSource = remember { MutableInteractionSource() },

                                            indication = null,

                                            onClick = { 

                                                st.interactionCounter++

                                                if (st.showQueueSheet) {

                                                    st.showQueueSheet = false

                                                } else {

                                                    st.isLyricsOpen = false

                                                    st.showPlaylistSheet = false

                                                    st.showMenuSheet = false

                                                    st.showQueueSheet = true 

                                                }

                                            }

                                        ),

                                    contentAlignment = Alignment.Center

                                ) {

                                    Icon(

                                        painter = androidx.compose.ui.res.painterResource(com.varun.obsidian.R.drawable.ic_player_queue),

                                        contentDescription = "Queue",

                                        tint = if (st.showQueueSheet) Color.White else Color.White.copy(alpha = 0.8f),

                                        modifier = Modifier.size(actionIconSize)

                                    )

                                }



                                // Expandable Extra Controls (Shuffle & Repeat)



                                LaunchedEffect(st.showExtraControls, playbackState.repeatMode) {

                                    if (st.showExtraControls) {

                                        kotlinx.coroutines.delay(4000)

                                        st.showExtraControls = false

                                    }

                                }



                                androidx.compose.animation.AnimatedContent(

                                    targetState = st.showExtraControls,

                                    transitionSpec = {

                                        val offsetSpec = androidx.compose.animation.core.spring<androidx.compose.ui.unit.IntOffset>(

                                            dampingRatio = 0.78f,

                                            stiffness = 300f

                                        )

                                        val floatSpec = androidx.compose.animation.core.spring<Float>(

                                            dampingRatio = 0.78f,

                                            stiffness = 300f

                                        )

                                        

                                        if (targetState) {

                                            (androidx.compose.animation.slideInHorizontally(offsetSpec) { -it / 2 } + 

                                             androidx.compose.animation.fadeIn(floatSpec) + 

                                             androidx.compose.animation.scaleIn(initialScale = 0.85f, animationSpec = floatSpec))

                                                .togetherWith(

                                                    androidx.compose.animation.slideOutHorizontally(offsetSpec) { it / 2 } + 

                                                    androidx.compose.animation.fadeOut(floatSpec) + 

                                                    androidx.compose.animation.scaleOut(targetScale = 0.85f, animationSpec = floatSpec)

                                                )

                                        } else {

                                            (androidx.compose.animation.slideInHorizontally(offsetSpec) { it / 2 } + 

                                             androidx.compose.animation.fadeIn(floatSpec) + 

                                             androidx.compose.animation.scaleIn(initialScale = 0.85f, animationSpec = floatSpec))

                                                .togetherWith(

                                                    androidx.compose.animation.slideOutHorizontally(offsetSpec) { -it / 2 } + 

                                                    androidx.compose.animation.fadeOut(floatSpec) + 

                                                    androidx.compose.animation.scaleOut(targetScale = 0.85f, animationSpec = floatSpec)

                                                )

                                        }.using(

                                            androidx.compose.animation.SizeTransform(clip = false) { _, _ ->

                                                androidx.compose.animation.core.spring(

                                                    dampingRatio = 0.78f,

                                                    stiffness = 300f

                                                )

                                            }

                                        )

                                    },

                                    contentAlignment = Alignment.Center,

                                    label = "ExtraControlsAnim"

                                ) { showControls ->

                                    if (showControls) {

                                        Row(

                                            horizontalArrangement = Arrangement.spacedBy(8.dp),

                                            verticalAlignment = Alignment.CenterVertically,

                                        ) {

                                            // Shuffle

                                            Box(modifier = Modifier.size(extraOuterSize), contentAlignment = Alignment.Center) {

                                                Box(

                                                    modifier = Modifier

                                                        .size(extraInnerSize)

                                                        .whiteGlassEffect(hazeState, CircleShape)

                                                        .pressableScale()

                                                        .clickable(

                                                            interactionSource = remember { MutableInteractionSource() },

                                                            indication = null,

                                                            onClick = {

                                                                st.interactionCounter++

                                                                val nextShuffled = !playbackState.shuffleEnabled

                                                                onShuffleClick()

                                                                st.showAlert(if (nextShuffled) "Shuffled" else "Shuffle Off")

                                                            }

                                                        ),

                                                    contentAlignment = Alignment.Center

                                                ) {

                                                    Icon(

                                                        painter = androidx.compose.ui.res.painterResource(com.varun.obsidian.R.drawable.ic_player_shuffle),

                                                        contentDescription = "Shuffle",

                                                        tint = Color.White,

                                                        modifier = Modifier.size(extraIconSize)

                                                    )

                                                }

                                            }



                                            // Repeat

                                            val repeatMode = playbackState.repeatMode

                                            val isRepeatActive = repeatMode != androidx.media3.common.Player.REPEAT_MODE_OFF




                                            val repeatBgColor by androidx.compose.animation.animateColorAsState(

                                                targetValue = when (repeatMode) {

                                                    androidx.media3.common.Player.REPEAT_MODE_ONE -> Color.White.copy(alpha = 0.30f)

                                                    androidx.media3.common.Player.REPEAT_MODE_ALL -> Color.White.copy(alpha = 0.22f)

                                                    else -> Color.Transparent

                                                },

                                                animationSpec = androidx.compose.animation.core.tween(250, easing = androidx.compose.animation.core.FastOutSlowInEasing),

                                                label = "repeatBg"

                                            )


                                            val repeatIconColor by androidx.compose.animation.animateColorAsState(

                                                targetValue = if (isRepeatActive) Color.White else Color.White.copy(alpha = 0.60f),

                                                animationSpec = androidx.compose.animation.core.tween(200),

                                                label = "repeatTint"

                                            )



                                            Box(modifier = Modifier.size(extraOuterSize), contentAlignment = Alignment.Center) {

                                                Box(

                                                    modifier = Modifier

                                                        .size(extraInnerSize)

                                                        .whiteGlassEffect(hazeState, CircleShape)

                                                        .background(repeatBgColor, CircleShape)


                                                        .pressableScale()

                                                        .clickable(

                                                            interactionSource = remember { MutableInteractionSource() },

                                                            indication = null,

                                                            onClick = {

                                                                st.interactionCounter++

                                                                onRepeatClick()

                                                            }

                                                        ),

                                                    contentAlignment = Alignment.Center

                                                ) {

                                                    androidx.compose.animation.AnimatedContent(

                                                        targetState = repeatMode,

                                                        transitionSpec = {

                                                            val springSpec = androidx.compose.animation.core.spring<Float>(

                                                                dampingRatio = 0.68f,

                                                                stiffness = 450f

                                                            )

                                                            (androidx.compose.animation.scaleIn(initialScale = 0.65f, animationSpec = springSpec) +

                                                             androidx.compose.animation.fadeIn(animationSpec = androidx.compose.animation.core.tween(150)))

                                                                .togetherWith(

                                                                    androidx.compose.animation.scaleOut(targetScale = 0.65f, animationSpec = springSpec) +

                                                                    androidx.compose.animation.fadeOut(animationSpec = androidx.compose.animation.core.tween(80))

                                                                )

                                                        },

                                                        label = "RepeatAnim"

                                                    ) { rMode ->

                                                        Icon(

                                                            painter = androidx.compose.ui.res.painterResource(

                                                                if (rMode == androidx.media3.common.Player.REPEAT_MODE_ONE) com.varun.obsidian.R.drawable.ic_player_repeat_one else com.varun.obsidian.R.drawable.ic_player_repeat

                                                            ),

                                                            contentDescription = "Repeat",

                                                            tint = repeatIconColor,

                                                            modifier = Modifier.size(extraIconSize)

                                                        )

                                                    }

                                                }

                                            }

                                        }

                                    } else {

                                        // Main Expand Button (Tune icon)

                                        val isAnyExtraActive = playbackState.repeatMode != androidx.media3.common.Player.REPEAT_MODE_OFF

                                        val mainBtnBg by androidx.compose.animation.animateColorAsState(

                                            if (isAnyExtraActive) Color.White.copy(alpha = 0.15f) else Color.Transparent,

                                            animationSpec = androidx.compose.animation.core.tween(300),

                                            label = "mainBtnBg"

                                        )

                                        val mainBtnTint by androidx.compose.animation.animateColorAsState(

                                            if (isAnyExtraActive) Color.White else Color.White.copy(alpha = 0.8f),

                                            animationSpec = androidx.compose.animation.core.tween(300),

                                            label = "mainBtnTint"

                                        )

                                        

                                        Box(

                                            modifier = Modifier

                                                .size(actionBtnSize)

                                                .whiteGlassEffect(hazeState, CircleShape)

                                                .background(mainBtnBg, CircleShape)

                                                .pressableScale()

                                                .clickable(

                                                    interactionSource = remember { MutableInteractionSource() },

                                                    indication = null,

                                                    onClick = {

                                                        st.interactionCounter++

                                                        st.showExtraControls = true

                                                    }

                                                ),

                                            contentAlignment = Alignment.Center

                                        ) {

                                            Icon(

                                                imageVector = Icons.Rounded.Tune,

                                                contentDescription = "Extra Controls",

                                                tint = mainBtnTint,

                                                modifier = Modifier.size(actionIconSize)

                                            )

                                        }

                                    }

                                }

                            } // closes Row 4

                        } // closes Column

                    } // closes AnimatedVisibility

                Spacer(modifier = Modifier.height(if (isLandscape) 4.dp else (24.dp * (1f - canvasMinimizeProgress) + 16.dp * canvasMinimizeProgress).coerceAtLeast(0.dp)))

            } // closes Column (main controls column)

        } // closes Box (outer container)

                    } // closes renderControlsDeck

                    if (!isLandscape) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val progress = lyricsAnimProgressProvider()
                                    alpha = (1f - progress).coerceIn(0f, 1f)
                                    translationY = if (isReducedMotion) 0f else ((size.height * 0.12f) * progress)
                                }
                                .then(lyricsPointerBlocker),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Spacer(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .then(canvasTapModifier)
                            )
                            renderControlsDeck(Modifier.fillMaxWidth())
                        }
                    } else if (isCanvasMode) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val progress = lyricsAnimProgressProvider()
                                    alpha = (1f - progress).coerceIn(0f, 1f)
                                    translationY = if (isReducedMotion) 0f else ((size.height * 0.12f) * progress)
                                }
                                .then(lyricsPointerBlocker)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .then(canvasTapModifier)
                            )
                            renderControlsDeck(
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .landscapeSafeHorizontalPadding()
                                    .widthIn(max = 560.dp)
                                    .fillMaxWidth()
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val progress = lyricsAnimProgressProvider()
                                    alpha = (1f - progress).coerceIn(0f, 1f)
                                    translationY = if (isReducedMotion) 0f else ((size.height * 0.12f) * progress)
                                }
                                .then(lyricsPointerBlocker)
                                .landscapeSafeHorizontalPadding()
                        ) {
                            BoxWithConstraints(
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .fillMaxWidth(0.55f)
                                    .padding(
                                        top = when {
                                            st.isArtworkExpanded -> 8.dp
                                            landscapeCompactDeck -> 52.dp
                                            else -> 56.dp
                                        },
                                        bottom = 4.dp
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                val needsFallbackScroll = maxHeight < 252.dp
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .then(if (needsFallbackScroll) Modifier.verticalScroll(rememberScrollState()) else Modifier),
                                    contentAlignment = Alignment.Center
                                ) {
                                    renderControlsDeck(Modifier.fillMaxWidth())
                                }
                            }
                        }
                    }

        } // closes if (isControlsVisible)

    } // closes Box

} // NonInlineBlock

}



/**

 * Extracted from PlayerScreen to keep that composable under the ART verifier's

 * method-size limit. Holds the animated shared-bounds artwork card (crossfade

 * cover-flow, canvas video overlay).

 */

@androidx.compose.runtime.Immutable
private data class PlayerArtworkGeometry(
    val topPadding: androidx.compose.ui.unit.Dp,
    val artworkWidth: androidx.compose.ui.unit.Dp,
    val artworkHeight: androidx.compose.ui.unit.Dp,
    val artworkPaddingStart: androidx.compose.ui.unit.Dp,
    val artworkPaddingEnd: androidx.compose.ui.unit.Dp,
    val artworkRadius: androidx.compose.ui.unit.Dp,
    val artworkBoxAlpha: Float,
    val borderAlpha: Float,
    val transitionProgress: Float,
    val screenWidthDp: androidx.compose.ui.unit.Dp = 400.dp,
    val isLandscape: Boolean = false,
    val isLyricsOpen: Boolean = false,
    val lyricsBlur: Boolean = true,
)

@androidx.compose.runtime.Immutable
private data class PlayerArtworkMediaConfig(
    val artworkUri: String?,
    val currentTitle: String,
    val isCanvasActive: Boolean,
    val isCanvasMode: Boolean = false,
    val allowSpotifyCanvas: Boolean = true,
    val allowMotionArt: Boolean = true,
    val fullResolution: Boolean,
    val useSketchTransition: Boolean = true,
    val trackTransitionStyle: com.varun.obsidian.core.data.local.TrackTransitionStyle =
        if (useSketchTransition) com.varun.obsidian.core.data.local.TrackTransitionStyle.SKETCH else com.varun.obsidian.core.data.local.TrackTransitionStyle.CLASSIC,
    val vinylMode: Boolean = false,
    val vinylSpinEnabled: Boolean = true,
    val motionLoopVideoUrl: String? = null,
    val onMotionLoopFrameCaptured: ((androidx.compose.ui.graphics.ImageBitmap) -> Unit)? = null,
    val onMotionLoopAmbientColorsCaptured: ((List<Color>) -> Unit)? = null,
)

@androidx.compose.runtime.Immutable
private data class PlayerArtworkMorphConfig(
    val isArtworkTransitioning: Boolean = false,
    val artworkAlphaProvider: (() -> Float)? = null,
    val onArtworkBoundsChanged: ((androidx.compose.ui.geometry.Rect) -> Unit)? = null,
    val useUnifiedMorphSlots: Boolean = false,
    val expansionProgressProvider: () -> Float = { 1f },
    val isCircleEntryProvider: () -> Boolean = { true },
    val morphStartRectProvider: (() -> Rect)? = null,
    val sharedSketchSession: SketchTransitionSession? = null,
    val kineticHeroMorphProvider: (() -> Float)? = null,
    val timelineBackdropMorphProvider: (() -> Float)? = null,
)

@Composable
private fun androidx.compose.foundation.layout.BoxScope.PlayerArtworkCard(
    st: PlayerMainContentState,
    hazeState: dev.chrisbanes.haze.HazeState,
    playbackState: PlaybackState,
    crossfadeLiveState: com.varun.obsidian.core.playback.CrossfadeCoordinator.CrossfadeState,
    geometry: PlayerArtworkGeometry,
    mediaConfig: PlayerArtworkMediaConfig,
    morphConfig: PlayerArtworkMorphConfig,
    onToggleCanvasImmersive: () -> Unit = {},
    onToggleArtworkImmersive: () -> Unit = {},
) {
    val surfaceModifier = Modifier
        .fillMaxSize()
        .playerArtworkMorphModifiers(
            isLyricsOpen = geometry.isLyricsOpen,
            isCanvasMode = mediaConfig.isCanvasMode,
            isLandscape = geometry.isLandscape,
            useUnifiedMorphSlots = morphConfig.useUnifiedMorphSlots,
            topPadding = geometry.topPadding,
            artworkPaddingEnd = geometry.artworkPaddingEnd,
            screenWidthDp = geometry.screenWidthDp,
            artworkRadius = geometry.artworkRadius,
            artworkBoxAlpha = geometry.artworkBoxAlpha,
            borderAlpha = geometry.borderAlpha,
            isArtworkTransitioning = morphConfig.isArtworkTransitioning,
            artworkAlphaProvider = morphConfig.artworkAlphaProvider,
            onArtworkBoundsChanged = morphConfig.onArtworkBoundsChanged,
            expansionProgressProvider = morphConfig.expansionProgressProvider,
            isCircleEntryProvider = morphConfig.isCircleEntryProvider,
            morphStartRectProvider = morphConfig.morphStartRectProvider,
            hazeState = hazeState,
            kineticHeroMorphProvider = morphConfig.kineticHeroMorphProvider,
            timelineBackdropMorphProvider = morphConfig.timelineBackdropMorphProvider,
            lyricsBlur = geometry.lyricsBlur,
            isShatterAnimating = (morphConfig.sharedSketchSession?.isTransitionActive ?: st.isArtworkSketchActive) &&
                mediaConfig.trackTransitionStyle == com.varun.obsidian.core.data.local.TrackTransitionStyle.SHATTER &&
                !mediaConfig.isCanvasActive,
            shatterProgressProvider = {
                morphConfig.sharedSketchSession?.wallProgress ?: if (st.isArtworkSketchActive) 0f else 1f
            },
        )
        .background(if (mediaConfig.artworkUri.isNullOrEmpty() && !mediaConfig.vinylMode) Color(0xFF1E2028) else Color.Transparent)
        .clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            enabled = !geometry.isLyricsOpen && morphConfig.kineticHeroMorphProvider == null && morphConfig.timelineBackdropMorphProvider == null,
            onClick = { if (mediaConfig.isCanvasMode) onToggleCanvasImmersive() else onToggleArtworkImmersive() }
        )

    Box(
        modifier = Modifier
            .align(Alignment.TopEnd)
            .zIndex(
                when {
                    morphConfig.timelineBackdropMorphProvider != null -> 3f
                    geometry.isLyricsOpen || morphConfig.kineticHeroMorphProvider != null -> 10f
                    else -> 0f
                }
            )
            .padding(
                top = geometry.topPadding.coerceAtLeast(0.dp),
                start = geometry.artworkPaddingStart.coerceAtLeast(0.dp),
                end = geometry.artworkPaddingEnd.coerceAtLeast(0.dp)
            )
            .width(geometry.artworkWidth.coerceAtLeast(0.dp))
            .height(geometry.artworkHeight.coerceAtLeast(0.dp))
    ) {
        Box(modifier = surfaceModifier, contentAlignment = Alignment.Center) {
            PlayerArtworkCardContent(
                st = st,
                playbackState = playbackState,
                crossfadeLiveState = crossfadeLiveState,
                geometry = geometry,
                mediaConfig = mediaConfig,
                morphConfig = morphConfig,
            )
        }
    }
}

@Composable
private fun PlayerArtworkCardContent(
    st: PlayerMainContentState,
    playbackState: PlaybackState,
    crossfadeLiveState: com.varun.obsidian.core.playback.CrossfadeCoordinator.CrossfadeState,
    geometry: PlayerArtworkGeometry,
    mediaConfig: PlayerArtworkMediaConfig,
    morphConfig: PlayerArtworkMorphConfig,
) {
    // In portrait lyrics the artwork shrinks to a compact header thumbnail, so morph back to the square card.
    // In landscape lyrics the record stays cleanly framed alongside the scrolling lyrics panel.
    // Kinetic/timeline hero morphs always take over cleanly.
    val vinylVisible = mediaConfig.vinylMode &&
        (!geometry.isLyricsOpen || geometry.isLandscape) &&
        morphConfig.kineticHeroMorphProvider == null &&
        morphConfig.timelineBackdropMorphProvider == null
    VinylRecord(
        isPlaying = playbackState.isPlaying,
        enabled = vinylVisible,
        spinEnabled = mediaConfig.vinylSpinEnabled,
    ) {
        PlayerArtworkCardArt(
            st = st,
            playbackState = playbackState,
            crossfadeLiveState = crossfadeLiveState,
            geometry = geometry,
            mediaConfig = mediaConfig,
            morphConfig = morphConfig,
        )
    }
}

@Composable
private fun PlayerArtworkCardArt(
    st: PlayerMainContentState,
    playbackState: PlaybackState,
    crossfadeLiveState: com.varun.obsidian.core.playback.CrossfadeCoordinator.CrossfadeState,
    geometry: PlayerArtworkGeometry,
    mediaConfig: PlayerArtworkMediaConfig,
    morphConfig: PlayerArtworkMorphConfig,
) {
    val artworkUri = mediaConfig.artworkUri
    val currentTitle = mediaConfig.currentTitle
    val outgoingArt = st.xfadeState.outgoingArtworkSnapshot ?: artworkUri
    val incomingArt = if (st.xfadeState.isTransitioning) {
        st.xfadeState.incomingArtworkSnapshot ?: crossfadeLiveState.incomingArtworkUri
    } else artworkUri

    val isIncomingCanvas = mediaConfig.isCanvasActive ||
        (mediaConfig.allowSpotifyCanvas && isSpotifyCanvasUrl(playbackState.currentCanvasUrl)) ||
        (mediaConfig.allowSpotifyCanvas && st.xfadeState.isTransitioning && isSpotifyCanvasUrl(st.xfadeState.incomingCanvasUrlSnapshot))
    val hasSpotifyCanvas = isIncomingCanvas ||
        (mediaConfig.allowSpotifyCanvas && st.xfadeState.isTransitioning && isSpotifyCanvasUrl(st.xfadeState.outgoingCanvasUrlSnapshot))

    if (st.xfadeState.isTransitioning && (hasSpotifyCanvas || !mediaConfig.useSketchTransition) && (!outgoingArt.isNullOrEmpty() || !incomingArt.isNullOrEmpty())) {
        PlayerArtworkTransitionDeck(
            outgoingArt = outgoingArt,
            incomingArt = incomingArt,
            outgoingTitle = st.xfadeState.outgoingTitleSnapshot ?: currentTitle,
            incomingTitle = st.xfadeState.incomingTitleSnapshot ?: currentTitle,
            outgoingLoopUrl = st.xfadeState.outgoingMotionLoopUrlSnapshot.takeIf { mediaConfig.allowMotionArt },
            incomingLoopUrl = st.xfadeState.incomingMotionLoopUrlSnapshot.takeIf { mediaConfig.allowMotionArt },
            isLandscape = geometry.isLandscape,
            isPlaying = playbackState.isPlaying,
            artworkWidth = geometry.artworkWidth,
            artworkRadius = geometry.artworkRadius,
            transitionProgress = geometry.transitionProgress,
        )
    } else {
        val isMixTransition = st.xfadeState.isTransitioning
        val targetTrackId = if (isMixTransition) {
            st.xfadeState.incomingTrackIdSnapshot ?: playbackState.nowPlaying.mediaId ?: incomingArt ?: currentTitle
        } else {
            playbackState.nowPlaying.mediaId ?: artworkUri ?: currentTitle
        }
        val targetArt = if (isMixTransition) (incomingArt ?: artworkUri) else artworkUri
        val targetTitle = if (isMixTransition) (st.xfadeState.incomingTitleSnapshot ?: currentTitle) else currentTitle
        val outgoingMixId = if (isMixTransition) {
            st.xfadeState.outgoingTrackIdSnapshot ?: playbackState.nowPlaying.mediaId ?: outgoingArt ?: currentTitle
        } else null
        val outgoingMixArt = if (isMixTransition) outgoingArt else null
        val outgoingMixTitle = if (isMixTransition) (st.xfadeState.outgoingTitleSnapshot ?: currentTitle) else null
        val liveMixProgress = if (crossfadeLiveState.isCrossfading) {
            crossfadeLiveState.progress
        } else if (isMixTransition) {
            1f
        } else {
            0f
        }

        val effectiveArtworkStyle = if (isIncomingCanvas) {
            com.varun.obsidian.core.data.local.TrackTransitionStyle.CLASSIC
        } else {
            mediaConfig.trackTransitionStyle
        }
        val allowShatterOverflow = morphConfig.useUnifiedMorphSlots &&
            !geometry.isLyricsOpen &&
            !mediaConfig.isCanvasMode &&
            morphConfig.kineticHeroMorphProvider == null &&
            morphConfig.timelineBackdropMorphProvider == null
        val shatterBottomFadeAlphaProvider: () -> Float = if (!geometry.isLyricsOpen) {
            {
                val pNow = morphConfig.expansionProgressProvider()
                val heroPNow = morphConfig.kineticHeroMorphProvider?.invoke()?.coerceIn(0f, 1f) ?: 0f
                val timePNow = morphConfig.timelineBackdropMorphProvider?.invoke()?.coerceIn(0f, 1f) ?: 0f
                val dissolve = if (geometry.isLandscape) geometry.borderAlpha else 1f
                val hFade = (1f - phaseProgress(maxOf(heroPNow, timePNow), 0f, 0.28f)).coerceIn(0f, 1f)
                (if (morphConfig.useUnifiedMorphSlots) phaseProgress(pNow, 0.40f, 1.00f) else 1f) * dissolve * hFade
            }
        } else {
            { 0f }
        }
        PlayerArtworkSteadyCard(
            trackKey = targetTrackId,
            artworkUri = targetArt,
            currentTitle = targetTitle,
            transitionDirection = if (isMixTransition) 1 else playbackState.transitionDirection,
            transitionNonce = playbackState.transitionNonce,
            isCrossfadeMixActive = isMixTransition,
            externalMixProgress = liveMixProgress,
            externalOutgoingTrackKey = outgoingMixId,
            externalOutgoingArtworkUri = outgoingMixArt,
            externalOutgoingTitle = outgoingMixTitle,
            isAutomix = crossfadeLiveState.isAutomix,
            isSketchEnabled = mediaConfig.useSketchTransition && !isIncomingCanvas,
            transitionStyle = effectiveArtworkStyle,
            clipOverflowDuringTransition = !allowShatterOverflow,
            shatterBottomFadeAlphaProvider = shatterBottomFadeAlphaProvider,
            fullResolution = mediaConfig.fullResolution,
            suppressMotionLoop = isMixTransition && !isIncomingCanvas,
            artworkRadius = geometry.artworkRadius,
            isPlaying = playbackState.isPlaying,
            isVideoPlaying = playbackState.isPlaying || playbackState.isBuffering,
            motionLoopVideoUrl = if (isMixTransition) null else mediaConfig.motionLoopVideoUrl,
            onMotionLoopFrameCaptured = mediaConfig.onMotionLoopFrameCaptured,
            onMotionLoopAmbientColorsCaptured = if (isMixTransition) null else mediaConfig.onMotionLoopAmbientColorsCaptured,
            sharedSketchSession = morphConfig.sharedSketchSession,
            onSketchActiveChanged = { active -> st.isArtworkSketchActive = active },
        )
    }
}

@Composable
private fun Modifier.playerArtworkMorphModifiers(
    isLyricsOpen: Boolean,
    isCanvasMode: Boolean,
    isLandscape: Boolean,
    useUnifiedMorphSlots: Boolean,
    topPadding: androidx.compose.ui.unit.Dp,
    artworkPaddingEnd: androidx.compose.ui.unit.Dp,
    screenWidthDp: androidx.compose.ui.unit.Dp,
    artworkRadius: androidx.compose.ui.unit.Dp,
    artworkBoxAlpha: Float,
    borderAlpha: Float,
    isArtworkTransitioning: Boolean,
    artworkAlphaProvider: (() -> Float)?,
    onArtworkBoundsChanged: ((androidx.compose.ui.geometry.Rect) -> Unit)?,
    expansionProgressProvider: () -> Float,
    isCircleEntryProvider: () -> Boolean,
    morphStartRectProvider: (() -> Rect)?,
    hazeState: dev.chrisbanes.haze.HazeState,
    kineticHeroMorphProvider: (() -> Float)? = null,
    timelineBackdropMorphProvider: (() -> Float)? = null,
    lyricsBlur: Boolean = true,
    isShatterAnimating: Boolean = false,
    shatterProgressProvider: () -> Float = { 1f },
): Modifier {
    val clampedRadius = artworkRadius.coerceAtLeast(0.dp)
    val suppressClipForShatter by remember(isShatterAnimating, isLyricsOpen, isCanvasMode) {
        derivedStateOf {
            isShatterAnimating &&
                expansionProgressProvider() >= 0.99f &&
                !isLyricsOpen &&
                !isCanvasMode &&
                kineticHeroMorphProvider == null &&
                timelineBackdropMorphProvider == null
        }
    }
    val scrimActiveForDraw by remember(useUnifiedMorphSlots, isLyricsOpen) {
        derivedStateOf {
            (!isLyricsOpen && (!useUnifiedMorphSlots || expansionProgressProvider() > 0.86f)) ||
                kineticHeroMorphProvider != null ||
                timelineBackdropMorphProvider != null
        }
    }
    val isRtlMorph = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val classicDockGeometry = com.varun.obsidian.theme.LocalClassicMiniPlayerDock.current
    val settleThreshold = com.varun.obsidian.core.components.ShatterWaveMath.SETTLE_PHASE_FRACTION
    return this
        .graphicsLayer {
            val p = expansionProgressProvider()
            if (useUnifiedMorphSlots && !isLyricsOpen && kineticHeroMorphProvider == null && timelineBackdropMorphProvider == null && morphStartRectProvider != null) {
                val sr = morphStartRectProvider()
                val isCircle = isCircleEntryProvider()
                val targetW = size.width.coerceAtLeast(1f)
                val targetH = size.height.coerceAtLeast(1f)
                val targetLeft = if (isRtlMorph) {
                    artworkPaddingEnd.toPx()
                } else {
                    screenWidthDp.toPx() - artworkPaddingEnd.toPx() - targetW
                }
                val targetTop = topPadding.toPx()
                val startSizePx = (if (classicDockGeometry) 44.dp else 40.dp).toPx()
                val startMarginX = (when { classicDockGeometry && isCircle -> 7.dp; classicDockGeometry -> 6.dp; isCircle -> 9.dp; else -> 8.dp }).toPx()
                val startMarginY = (sr.height - startSizePx) / 2f
                val startX = if (isRtlMorph && !isCircle) sr.right - startMarginX - startSizePx else sr.left + startMarginX
                val curvedPos = computeMorphArtworkOffset(
                    startX = startX,
                    startY = sr.top + startMarginY,
                    targetX = targetLeft,
                    targetY = targetTop,
                    progress = p,
                    isCircleEntry = isCircle,
                    arcDipPx = 42.dp.toPx(),
                )
                translationX = curvedPos.x - targetLeft
                translationY = curvedPos.y - targetTop
                transformOrigin = TransformOrigin.Center
                scaleX = 1f
                scaleY = 1f
                shadowElevation = 0f
                alpha = lerpFloat(1f, artworkBoxAlpha, phaseProgress(p, 0.25f, 0.78f))
                val shatterNow = if (suppressClipForShatter) shatterProgressProvider() else 1f
                if (suppressClipForShatter && shatterNow < settleThreshold) {
                    clip = false
                    shape = androidx.compose.ui.graphics.RectangleShape
                } else {
                    val axisP = FluidMorphCurve.transform(p)
                    val startSize = (if (classicDockGeometry) 44.dp else 40.dp).toPx()
                    val curW = lerpFloat(startSize, targetW, axisP)
                    val curH = lerpFloat(startSize, targetH, axisP)
                    val curRadius = lerpFloat(if (isCircle || classicDockGeometry) startSize * 0.5f else 8.dp.toPx(), clampedRadius.toPx(), axisP)
                    clip = true
                    shape = MorphRoundRectShape(
                        left = 0f,
                        top = 0f,
                        right = curW,
                        bottom = curH,
                        cornerRadiusPx = curRadius,
                    )
                }
            } else {
                clip = false
                shape = androidx.compose.ui.graphics.RectangleShape
                translationX = 0f
                translationY = 0f
                scaleX = 1f
                scaleY = 1f
                shadowElevation = 0f
                alpha = artworkAlphaProvider?.invoke()?.let { it * artworkBoxAlpha } ?: if (isArtworkTransitioning) 0f else artworkBoxAlpha
            }
        }
        .drawWithContent {
            drawContent()
            val p = expansionProgressProvider()
            if (useUnifiedMorphSlots && !isLyricsOpen && kineticHeroMorphProvider == null && timelineBackdropMorphProvider == null && morphStartRectProvider != null) {
                val shatterNow = if (suppressClipForShatter) shatterProgressProvider() else 1f
                if (!suppressClipForShatter || shatterNow >= settleThreshold) {
                    val axisP = FluidMorphCurve.transform(p)
                    val targetW = size.width.coerceAtLeast(1f)
                    val targetH = size.height.coerceAtLeast(1f)
                    val startSize = 44.dp.toPx()
                    val curW = lerpFloat(startSize, targetW, axisP)
                    val curH = lerpFloat(startSize, targetH, axisP)
                    val curRadius = lerpFloat(startSize * 0.5f, clampedRadius.toPx(), axisP)
                    val shatterBorderFade = if (suppressClipForShatter) {
                        ((shatterNow - settleThreshold) / (1f - settleThreshold)).coerceIn(0f, 1f)
                    } else 1f
                    val opticalGlow = computeMorphOpticalGlowAlpha(p)
                    val cardBorderA = borderAlpha * shatterBorderFade * (phaseProgress(p, 0.34f, 1.00f) + 0.32f * opticalGlow).coerceIn(0f, 1f)
                    if (cardBorderA > 0.005f) {
                        val strokeW = lerpFloat(1.dp.toPx(), 1.6.dp.toPx(), opticalGlow)
                        if (p < 0.99f) {
                            drawRoundRect(
                                color = Color.White.copy(alpha = (0.14f + 0.12f * opticalGlow) * cardBorderA),
                                topLeft = Offset.Zero,
                                size = Size(curW, curH),
                                cornerRadius = CornerRadius(curRadius, curRadius),
                                style = Stroke(width = strokeW)
                            )
                        } else {
                            drawRoundRect(
                                brush = Brush.verticalGradient(
                                    listOf(
                                        Color.White.copy(alpha = 0.20f * cardBorderA),
                                        Color.White.copy(alpha = 0.09f * cardBorderA),
                                        Color.Transparent
                                    )
                                ),
                                topLeft = Offset.Zero,
                                size = Size(curW, curH),
                                cornerRadius = CornerRadius(curRadius, curRadius),
                                style = Stroke(width = strokeW)
                            )
                        }
                    }
                }
            }
        }
        .then(
            if (onArtworkBoundsChanged != null) {
                Modifier.onGloballyPositioned { coords ->
                    if (!isArtworkTransitioning) onArtworkBoundsChanged.invoke(coords.boundsInRoot())
                }
            } else Modifier
        )
        .graphicsLayer {
            if (useUnifiedMorphSlots && !isLyricsOpen && kineticHeroMorphProvider == null && timelineBackdropMorphProvider == null && morphStartRectProvider != null) {
                val p = expansionProgressProvider()
                val axisP = FluidMorphCurve.transform(p)
                val targetW = size.width.coerceAtLeast(1f)
                val targetH = size.height.coerceAtLeast(1f)
                val startSize = 44.dp.toPx()
                val curW = lerpFloat(startSize, targetW, axisP)
                val curH = lerpFloat(startSize, targetH, axisP)
                val uniformScale = maxOf(curW / targetW, curH / targetH).coerceAtLeast(0.001f)
                transformOrigin = TransformOrigin(0f, 0f)
                translationX = (curW - targetW * uniformScale) * 0.5f
                translationY = (curH - targetH * uniformScale) * 0.5f
                scaleX = uniformScale
                scaleY = uniformScale
            } else {
                translationX = 0f
                translationY = 0f
                scaleX = 1f
                scaleY = 1f
            }
        }
        .then(if (((!isLandscape && !isLyricsOpen && !isCanvasMode && kineticHeroMorphProvider == null) || timelineBackdropMorphProvider != null)) Modifier.backdropSource(hazeState, zIndex = 1f) else Modifier)
        .then(
            if (!suppressClipForShatter && (!useUnifiedMorphSlots || isLyricsOpen || kineticHeroMorphProvider != null || timelineBackdropMorphProvider != null)) {
                Modifier
                    .border(
                        width = 1.dp,
                        brush = Brush.verticalGradient(
                            if (isLyricsOpen) {
                                listOf(Color.White.copy(alpha = 0.18f * borderAlpha), Color.White.copy(alpha = 0.03f * borderAlpha))
                            } else {
                                listOf(Color.White.copy(alpha = 0.18f * borderAlpha), Color.White.copy(alpha = 0.08f * borderAlpha), Color.Transparent)
                            }
                        ),
                        shape = RoundedCornerShape(clampedRadius)
                    )
                    .clip(RoundedCornerShape(clampedRadius))
            } else Modifier
        )
        .graphicsLayer {
            val heroP = kineticHeroMorphProvider?.invoke()?.coerceIn(0f, 1f) ?: 0f
            val timeP = timelineBackdropMorphProvider?.invoke()?.coerceIn(0f, 1f) ?: 0f
            val p = expansionProgressProvider()
            val scrimActive = !useUnifiedMorphSlots || p > 0.86f
            if (!(suppressClipForShatter && shatterProgressProvider() < settleThreshold) &&
                ((!isLyricsOpen && scrimActive) || heroP > 0.005f || timeP > 0.005f)
            ) {
                compositingStrategy = CompositingStrategy.Offscreen
            } else {
                compositingStrategy = CompositingStrategy.Auto
            }
            if (heroP > 0.005f) {
                val eased = FastOutSlowInEasing.transform(heroP)
                val spinP = phaseProgress(heroP, 0.42f, 1.0f)
                rotationZ = spinP * 10f
                val heroZoom = 1f + (0.04f * eased) + (0.06f * sin(spinP * PI.toFloat()))
                scaleX = heroZoom
                scaleY = heroZoom
                if (lyricsBlur && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    val blurPx = eased * 8.dp.toPx()
                    if (blurPx > 0.5f) {
                        renderEffect = BlurEffect(blurPx, blurPx, TileMode.Clamp)
                    }
                }
            } else if (timeP > 0.005f) {
                val eased = FastOutSlowInEasing.transform(timeP)
                val backdropZoom = 1f + (0.12f * eased)
                scaleX = backdropZoom
                scaleY = backdropZoom
                if (lyricsBlur && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    val blurPx = eased * 44f
                    renderEffect = if (blurPx > 0.8f) {
                        BlurEffect(blurPx, blurPx, TileMode.Clamp)
                    } else null
                } else {
                    renderEffect = null
                }
            }
        }
        .drawWithContent {
            drawContent()
            if (!scrimActiveForDraw) return@drawWithContent
            val p = expansionProgressProvider()
            val heroP = kineticHeroMorphProvider?.invoke()?.coerceIn(0f, 1f) ?: 0f
            val timeP = timelineBackdropMorphProvider?.invoke()?.coerceIn(0f, 1f) ?: 0f
            val dissolveFactor = if (isLandscape) borderAlpha else 1f
            val heroFade = (1f - phaseProgress(maxOf(heroP, timeP), 0f, 0.28f)).coerceIn(0f, 1f)
            val scrimP = (if (useUnifiedMorphSlots) phaseProgress(p, 0.86f, 1.00f) else 1f) * dissolveFactor * heroFade
            if (!(suppressClipForShatter && shatterProgressProvider() < settleThreshold) && !isLyricsOpen && scrimP > 0.005f) {
                drawRect(
                    brush = Brush.verticalGradient(
                        0.00f to Color.Black,
                        0.50f to Color.Black,
                        0.68f to Color.Black.copy(alpha = 1f - 0.10f * scrimP),
                        0.80f to Color.Black.copy(alpha = 1f - 0.40f * scrimP),
                        0.90f to Color.Black.copy(alpha = 1f - 0.75f * scrimP),
                        1.00f to Color.Black.copy(alpha = 1f - scrimP),
                    ),
                    blendMode = BlendMode.DstIn,
                )
            }
            if (timeP > 0.005f && (!lyricsBlur || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S)) {
                drawRect(Color.Black.copy(alpha = 0.52f * FastOutSlowInEasing.transform(timeP)))
            }
            val radialFeather = phaseProgress(heroP, 0.30f, 0.88f)
            if (radialFeather > 0.005f) {
                drawRect(
                    brush = Brush.radialGradient(
                        0.00f to Color.Black,
                        0.62f to Color.Black,
                        0.86f to Color.Black.copy(alpha = 1f - 0.54f * radialFeather),
                        1.00f to Color.Black.copy(alpha = 1f - radialFeather),
                        center = center,
                        radius = size.minDimension * 0.50f
                    ),
                    blendMode = BlendMode.DstIn,
                )
            }
        }
}

@Composable
private fun PlayerArtworkTransitionDeck(
    outgoingArt: String?,
    incomingArt: String?,
    outgoingTitle: String,
    incomingTitle: String,
    outgoingLoopUrl: String?,
    incomingLoopUrl: String?,
    isLandscape: Boolean,
    isPlaying: Boolean,
    artworkWidth: androidx.compose.ui.unit.Dp,
    artworkRadius: androidx.compose.ui.unit.Dp,
    transitionProgress: Float,
) {
    val density = LocalDensity.current
    val cardWidthPx = with(density) { artworkWidth.coerceAtLeast(200.dp).toPx() }
    val cardEasing = remember { CubicBezierEasing(0.25f, 0.46f, 0.45f, 0.94f) }
    val easedProgress = cardEasing.transform(transitionProgress.coerceIn(0f, 1f))
    val radiusShape = RoundedCornerShape(artworkRadius.coerceAtLeast(0.dp))

    val outgoingTx = -easedProgress * (cardWidthPx * 0.40f)
    val outgoingScale = 1.0f - (0.20f * easedProgress)
    val outgoingRotY = -15f * easedProgress
    val outgoingAlpha = (1f - (easedProgress * 1.25f)).coerceIn(0f, 1f)
    val outgoingBlurR = (easedProgress * 24f).coerceIn(0f, 30f)

    val incomingTx = (1f - easedProgress) * (cardWidthPx * 0.40f)
    val incomingScaleOvershoot = 0.035f * kotlin.math.sin(easedProgress * kotlin.math.PI.toFloat())
    val incomingScale = (0.80f + (0.20f * easedProgress) + incomingScaleOvershoot).coerceIn(0.80f, 1.05f)
    val incomingRotY = 15f * (1f - easedProgress)
    val incomingAlpha = (easedProgress * 1.35f).coerceIn(0f, 1f)
    val incomingBlurR = ((1f - easedProgress) * 24f).coerceIn(0f, 30f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                shape = RoundedCornerShape(artworkRadius.coerceAtLeast(0.dp).value)
                clip = true
            }
    ) {
        if (outgoingAlpha > 0.005f) {
            PlayerArtworkDeckSlot(
                artworkUri = outgoingArt,
                contentDescription = outgoingTitle,
                loopUrl = outgoingLoopUrl,
                isLandscape = isLandscape,
                isPlaying = isPlaying,
                radiusShape = radiusShape,
                translationX = outgoingTx,
                scale = outgoingScale,
                rotationY = outgoingRotY,
                alpha = outgoingAlpha,
                blurRadius = outgoingBlurR,
                overlayAlpha = (0.35f * easedProgress).coerceIn(0f, 0.45f),
                isIncomingSheen = false,
            )
        }
        if (incomingAlpha > 0.005f) {
            PlayerArtworkDeckSlot(
                artworkUri = incomingArt,
                contentDescription = incomingTitle,
                loopUrl = incomingLoopUrl,
                isLandscape = isLandscape,
                isPlaying = isPlaying,
                radiusShape = radiusShape,
                translationX = incomingTx,
                scale = incomingScale,
                rotationY = incomingRotY,
                alpha = incomingAlpha,
                blurRadius = incomingBlurR,
                overlayAlpha = if (easedProgress < 0.95f) (0.12f * (1f - easedProgress)).coerceIn(0f, 0.12f) else 0f,
                isIncomingSheen = true,
            )
        }
    }
}

@Composable
private fun PlayerArtworkDeckSlot(
    artworkUri: String?,
    contentDescription: String,
    loopUrl: String?,
    isLandscape: Boolean,
    isPlaying: Boolean,
    radiusShape: RoundedCornerShape,
    translationX: Float,
    scale: Float,
    rotationY: Float,
    alpha: Float,
    blurRadius: Float,
    overlayAlpha: Float,
    isIncomingSheen: Boolean,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                this.translationX = translationX
                this.rotationY = rotationY
                cameraDistance = 8f * density
                this.alpha = alpha
                if (blurRadius > 0.5f) {
                    renderEffect = androidx.compose.ui.graphics.BlurEffect(
                        radiusX = blurRadius,
                        radiusY = blurRadius,
                        edgeTreatment = androidx.compose.ui.graphics.TileMode.Decal
                    )
                }
            }
    ) {
        ProgressiveArtworkCard(
            artworkUri = artworkUri,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            shape = radiusShape,
            targetPx = com.varun.obsidian.core.artwork.ArtworkRepository.MAX_TIER_PX,
            modifier = Modifier.fillMaxSize()
        )
        // Skip throwaway TextureView players inside the 3D-scaled/rotated transition deck in landscape to prevent aspect squeeze.
        if (!isLandscape && !loopUrl.isNullOrEmpty()) {
            ArtistCanvasPlayer(
                videoUrl = loopUrl,
                isPlaying = isPlaying,
                modifier = Modifier.fillMaxSize().clip(radiusShape)
            )
        }
        if (overlayAlpha > 0f) {
            val overlayMod = if (isIncomingSheen) {
                Modifier.fillMaxSize().background(
                    Brush.horizontalGradient(0.0f to Color.White.copy(alpha = overlayAlpha), 1.0f to Color.Transparent)
                )
            } else {
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = overlayAlpha))
            }
            Box(modifier = overlayMod)
        }
    }
}

@Composable
private fun PlayerArtworkSteadyCard(
    trackKey: String,
    artworkUri: String?,
    currentTitle: String,
    transitionDirection: Int,
    transitionNonce: Long,
    isCrossfadeMixActive: Boolean,
    externalMixProgress: Float = 0f,
    externalOutgoingTrackKey: String? = null,
    externalOutgoingArtworkUri: String? = null,
    externalOutgoingTitle: String? = null,
    isAutomix: Boolean = false,
    isSketchEnabled: Boolean,
    transitionStyle: com.varun.obsidian.core.data.local.TrackTransitionStyle = if (isSketchEnabled) com.varun.obsidian.core.data.local.TrackTransitionStyle.SKETCH else com.varun.obsidian.core.data.local.TrackTransitionStyle.CLASSIC,
    clipOverflowDuringTransition: Boolean = true,
    shatterBottomFadeAlphaProvider: () -> Float = { 0f },
    fullResolution: Boolean,
    suppressMotionLoop: Boolean,
    artworkRadius: androidx.compose.ui.unit.Dp,
    isPlaying: Boolean,
    isVideoPlaying: Boolean = isPlaying,
    motionLoopVideoUrl: String?,
    onMotionLoopFrameCaptured: ((androidx.compose.ui.graphics.ImageBitmap) -> Unit)?,
    onMotionLoopAmbientColorsCaptured: ((List<Color>) -> Unit)? = null,
    sharedSketchSession: SketchTransitionSession? = null,
    onSketchActiveChanged: ((Boolean) -> Unit)? = null,
) {
    val radiusShape = RoundedCornerShape(artworkRadius.coerceAtLeast(0.dp))

    var isSketchAnimating by remember { mutableStateOf(false) }

    var forceFadeOutLoop by remember { mutableStateOf(false) }

    var captureLoopFrameFn by remember { mutableStateOf<(() -> android.graphics.Bitmap?)?>(null) }
    var capturedOutgoingLoopBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var mixBeatPulse by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }

    var stagedTrackKey by remember { mutableStateOf(trackKey) }
    var stagedArtworkUri by remember { mutableStateOf(artworkUri) }
    var stagedTitle by remember { mutableStateOf(currentTitle) }
    var stagedDirection by remember { androidx.compose.runtime.mutableIntStateOf(transitionDirection) }
    var stagedNonce by remember { mutableLongStateOf(0L) }
    var stagedExternalMixActive by remember { mutableStateOf(false) }
    var stagedExternalOutgoingKey by remember { mutableStateOf<String?>(null) }
    var stagedExternalOutgoingArt by remember { mutableStateOf<String?>(null) }
    var stagedExternalOutgoingTitle by remember { mutableStateOf<String?>(null) }
    var lastObservedTrackKey by remember { mutableStateOf(trackKey) }
    var lastObservedExternalNonce by remember { mutableLongStateOf(transitionNonce) }
    var crossfadeDispatchedKey by remember { mutableStateOf<String?>(null) }

    val activeExternalMixFlag = isCrossfadeMixActive || (isSketchEnabled && sharedSketchSession?.stagedExternalMixActive == true)
    val effectiveStagedTrackKey = if (isSketchEnabled) {
        sharedSketchSession?.stagedTrackKey?.ifBlank { trackKey } ?: stagedTrackKey
    } else trackKey

    // Target Motion Loop alpha: 0 during sketch animation, during AutoMix/Crossfade, or while transitioning out
    val shouldShowMotionLoop = !suppressMotionLoop &&
        !forceFadeOutLoop &&
        !activeExternalMixFlag &&
        !isSketchAnimating &&
        !(isSketchEnabled && sharedSketchSession?.isTransitionActive == true) &&
        effectiveStagedTrackKey == trackKey &&
        !motionLoopVideoUrl.isNullOrEmpty()

    val motionLoopAlpha by animateFloatAsState(
        targetValue = if (shouldShowMotionLoop) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (shouldShowMotionLoop) 220 else 120,
            easing = FastOutSlowInEasing
        ),
        label = "motionLoopMusicImageHandoffAlpha"
    )

    // Subtle rhythmic crest pulse while AutoMix beats blend
    LaunchedEffect(stagedExternalMixActive, isAutomix, isPlaying, isSketchAnimating) {
        if (!stagedExternalMixActive || !isAutomix || !isPlaying || !isSketchAnimating) {
            mixBeatPulse = 0f
            return@LaunchedEffect
        }
        val startNs = System.nanoTime()
        while (true) {
            androidx.compose.runtime.withFrameNanos {
                val sec = (System.nanoTime() - startNs) / 1_000_000_000f
                mixBeatPulse = (0.5f + 0.5f * sin(sec * 2f * PI.toFloat() * 1.9f)).coerceIn(0f, 1f)
            }
        }
    }

    // Stage track changes & AutoMix/Crossfade handoffs; capture outgoing Motion Loop frame synchronously on departure
    LaunchedEffect(trackKey, transitionNonce, isCrossfadeMixActive, externalOutgoingTrackKey, sharedSketchSession) {
        fun captureOutgoingLoopFrameIfVisible(): android.graphics.Bitmap? {
            if (motionLoopAlpha <= 0.04f || suppressMotionLoop) return null
            return runCatching {
                captureLoopFrameFn?.invoke()
            }.getOrNull()
        }

        if (sharedSketchSession != null) {
            val keyChanged = trackKey != lastObservedTrackKey
            val nonceChanged = transitionNonce != lastObservedExternalNonce
            val mixStarted = isCrossfadeMixActive && !stagedExternalMixActive
            stagedTrackKey = trackKey
            stagedArtworkUri = artworkUri
            stagedTitle = currentTitle
            stagedDirection = transitionDirection
            stagedNonce = transitionNonce
            stagedExternalMixActive = isCrossfadeMixActive
            if (keyChanged || nonceChanged || mixStarted) {
                val isDuplicateSettle = !isCrossfadeMixActive && !keyChanged && crossfadeDispatchedKey == trackKey
                lastObservedTrackKey = trackKey
                lastObservedExternalNonce = transitionNonce
                if (isCrossfadeMixActive) {
                    crossfadeDispatchedKey = trackKey
                } else {
                    crossfadeDispatchedKey = null
                }
                if (!isDuplicateSettle && isSketchEnabled) {
                    
                    forceFadeOutLoop = true
                    capturedOutgoingLoopBitmap = captureOutgoingLoopFrameIfVisible()
                    forceFadeOutLoop = false
                }
            }
            return@LaunchedEffect
        }

        if (isCrossfadeMixActive && isSketchEnabled) {
            val isAlreadySettledOnTarget = !stagedExternalMixActive &&
                stagedTrackKey == trackKey &&
                !isSketchAnimating &&
                crossfadeDispatchedKey == null &&
                lastObservedTrackKey == trackKey &&
                externalOutgoingTrackKey != null &&
                externalOutgoingTrackKey != trackKey
            val isNewMixSession = !isAlreadySettledOnTarget && (
                !stagedExternalMixActive ||
                    stagedTrackKey != trackKey ||
                    stagedExternalOutgoingKey != externalOutgoingTrackKey
                )
            if (isNewMixSession) {
                capturedOutgoingLoopBitmap = captureOutgoingLoopFrameIfVisible()
                
                forceFadeOutLoop = true
                stagedExternalOutgoingKey = externalOutgoingTrackKey
                stagedExternalOutgoingArt = externalOutgoingArtworkUri
                stagedExternalOutgoingTitle = externalOutgoingTitle
                stagedTrackKey = trackKey
                stagedArtworkUri = artworkUri
                stagedTitle = currentTitle
                stagedDirection = transitionDirection
                stagedExternalMixActive = true
                crossfadeDispatchedKey = trackKey
            } else {
                stagedArtworkUri = artworkUri
                stagedTitle = currentTitle
                if (isAlreadySettledOnTarget) {
                    crossfadeDispatchedKey = trackKey
                }
            }
            lastObservedTrackKey = trackKey
            lastObservedExternalNonce = transitionNonce
            forceFadeOutLoop = false
            return@LaunchedEffect
        }

        stagedExternalMixActive = false
        val externalNonceChanged = transitionNonce != lastObservedExternalNonce
        val keyChanged = trackKey != lastObservedTrackKey
        if (!keyChanged && !externalNonceChanged) {
            stagedArtworkUri = artworkUri
            stagedTitle = currentTitle
            return@LaunchedEffect
        }

        
        lastObservedTrackKey = trackKey
        lastObservedExternalNonce = transitionNonce

        val isDuplicateCrossfadeSettle = !keyChanged && crossfadeDispatchedKey == trackKey
        if (isDuplicateCrossfadeSettle) {
            crossfadeDispatchedKey = null
            stagedArtworkUri = artworkUri
            stagedTitle = currentTitle
            return@LaunchedEffect
        }

        crossfadeDispatchedKey = null
        
        forceFadeOutLoop = true
        try {
            val loopFrame = if (isSketchEnabled) captureOutgoingLoopFrameIfVisible() else null
            capturedOutgoingLoopBitmap = loopFrame
            stagedTrackKey = trackKey
            stagedArtworkUri = artworkUri
            stagedTitle = currentTitle
            stagedDirection = transitionDirection
            stagedNonce += 1L
        } finally {
            forceFadeOutLoop = false
        }
    }

    // Same-track high-res URI upgrades (and Canvas-mode artwork changes) sync seamlessly
    LaunchedEffect(artworkUri, currentTitle, sharedSketchSession) {
        if (sharedSketchSession != null || (trackKey == stagedTrackKey && stagedArtworkUri != artworkUri)) {
            stagedTrackKey = trackKey
            stagedArtworkUri = artworkUri
            stagedTitle = currentTitle
        }
    }

    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            onSketchActiveChanged?.invoke(false)
        }
    }

    SketchArtworkTransition(
        trackKey = stagedTrackKey,
        artworkUri = stagedArtworkUri,
        contentDescription = stagedTitle,
        transitionDirection = stagedDirection,
        transitionNonce = stagedNonce,
        shape = radiusShape,
        isSketchEnabled = isSketchEnabled,
        transitionStyle = transitionStyle,
        clipOverflowDuringTransition = clipOverflowDuringTransition,
        cornerRadiusDp = artworkRadius.coerceAtLeast(0.dp),
        shatterBottomFadeAlphaProvider = shatterBottomFadeAlphaProvider,
        fullResolution = fullResolution,
        externalMixActive = stagedExternalMixActive,
        externalMixProgress = externalMixProgress,
        externalOutgoingTrackKey = stagedExternalOutgoingKey,
        externalOutgoingArtworkUri = stagedExternalOutgoingArt,
        externalOutgoingTitle = stagedExternalOutgoingTitle,
        outgoingOverrideBitmap = capturedOutgoingLoopBitmap,
        mixBeatPulse = mixBeatPulse,
        externalSession = sharedSketchSession,
        onTransitionActiveChanged = { active ->
            isSketchAnimating = active
            if (!active) capturedOutgoingLoopBitmap = null
            onSketchActiveChanged?.invoke(active)
        },
        modifier = Modifier.fillMaxSize(),
        fallbackContent = {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF1E2028)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = Color(0xFF3A3D44),
                    modifier = Modifier.size(80.dp)
                )
            }
        },
        overlayContent = {
            if (!motionLoopVideoUrl.isNullOrEmpty() && !suppressMotionLoop) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = motionLoopAlpha }
                ) {
                    ArtistCanvasPlayer(
                        videoUrl = motionLoopVideoUrl,
                        isPlaying = isVideoPlaying,
                        onFrameCaptured = onMotionLoopFrameCaptured,
                        onAmbientColorsCaptured = onMotionLoopAmbientColorsCaptured,
                        onSnapshotProviderChanged = { provider -> captureLoopFrameFn = provider },
                        modifier = Modifier.fillMaxSize().clip(radiusShape)
                    )
                }
            }
        }
    )
}



