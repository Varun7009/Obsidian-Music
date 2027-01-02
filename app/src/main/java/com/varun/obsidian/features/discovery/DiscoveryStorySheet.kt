package com.varun.obsidian.features.discovery

import android.graphics.Rect
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MotionPhotosOn
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.varun.obsidian.core.artwork.MotionArtistArtRepository
import com.varun.obsidian.core.audio.ReverbPreset
import com.varun.obsidian.core.audio.Spatial8dReverbConfig
import com.varun.obsidian.core.components.HapticProfile
import com.varun.obsidian.core.components.ObsidianHaptics
import com.varun.obsidian.core.data.local.LyricsStyleNormalizer
import com.varun.obsidian.core.music.LyricLine
import com.varun.obsidian.core.music.lyrics.LyricsProviderState
import com.varun.obsidian.core.music.lyrics.LyricsSource
import com.varun.obsidian.core.utils.ArtworkUtils
import com.varun.obsidian.core.utils.ObsidianLog
import com.varun.obsidian.features.artist.ArtistCanvasPlayer
import com.varun.obsidian.features.home.AnimatedObsidianLogo
import com.varun.obsidian.features.home.domain.model.HomeTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

// Strictly monochrome OLED black palette matching Preferences and Timeline popups.
private val StoryBlack = Color(0xFF000000)
private val StorySurface = Color(0xFF111111)
private val StoryActive = Color(0xFF1C1C1C)
private val StoryBorder = Color(0xFF242424)
private val StoryBorderStrong = Color(0xFF3A3A3A)
private val StoryWhite = Color(0xFFFFFFFF)
private val StorySecondary = Color(0xFFA0A0A0)
private val StoryMuted = Color(0xFF6B6B6B)

private val StoryVignette = Brush.verticalGradient(
    0.0f to Color(0xAA000000),
    0.35f to Color(0x66000000),
    0.72f to Color(0x99000000),
    1.0f to Color(0xEB000000),
)

/** Clean monochrome Instagram camera glyph (rounded square + lens ring + viewfinder dot). */
@Composable
internal fun InstagramLogoGlyph(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val stroke = (size.minDimension * 0.105f).coerceAtLeast(1.4f)
        val inset = stroke / 2f
        val corner = size.minDimension * 0.28f
        drawRoundRect(
            color = tint,
            topLeft = Offset(inset, inset),
            size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = CornerRadius(corner, corner),
            style = Stroke(width = stroke),
        )
        drawCircle(
            color = tint,
            radius = size.minDimension * 0.22f,
            center = Offset(size.width / 2f, size.height / 2f),
            style = Stroke(width = stroke),
        )
        drawCircle(
            color = tint,
            radius = size.minDimension * 0.068f,
            center = Offset(size.width * 0.75f, size.height * 0.25f),
        )
    }
}

@Composable
internal fun DiscoveryStoryComposer(
    track: HomeTrack,
    preview: DiscoveryTransport,
    clipSeconds: Int,
    viewModel: DiscoveryViewModel,
    reducedEffects: Boolean,
    onBack: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    val hdArtwork = remember(track.thumbnailUrl) {
        ArtworkUtils.getUltraArtworkUrl(track.thumbnailUrl)?.takeIf { it.isNotBlank() } ?: track.thumbnailUrl
    }
    val blurBgArtwork = remember(context, track.thumbnailUrl) {
        ArtworkUtils.buildFastThumbnailModel(context, track.thumbnailUrl, sizePx = 220)
    }
    val showMotionArtwork by viewModel.motionArtworkEnabled.collectAsStateWithLifecycle()

    var lyricsEnabled by remember(track.videoId) { mutableStateOf(true) }
    var layoutStyle by remember(track.videoId) { mutableStateOf(StoryLayoutStyle.ART_TOP) }
    var playerLyricStyle by remember(track.videoId) { mutableStateOf(LyricsStyleNormalizer.DYNAMIC) }
    var useArtLoop by remember(track.videoId) { mutableStateOf(true) }
    var loadedLyrics by remember(track.videoId) { mutableStateOf<List<LyricLine>>(preview.lyrics) }
    var lyricsLoading by remember(track.videoId) { mutableStateOf(preview.lyrics.isEmpty()) }
    var motionArtworkUrl by remember(track.videoId) { mutableStateOf<String?>(null) }
    var latestLoopFrame by remember(track.videoId) { mutableStateOf<ImageBitmap?>(null) }
    val lastAmbientFrameNs = remember(track.videoId) { mutableLongStateOf(0L) }

    var settingsOpen by remember(track.videoId) { mutableStateOf(false) }
    var audioFxOpen by remember(track.videoId) { mutableStateOf(false) }
    var audioEffectConfig by remember(track.videoId) { mutableStateOf(viewModel.currentAudioEffectConfig()) }
    var selectedSource by remember(track.videoId) { mutableStateOf<LyricsSource?>(null) }
    var activeMatchedSource by remember(track.videoId) { mutableStateOf<LyricsSource?>(viewModel.matchedLyricsSource(track)) }
    var providerStates by remember(track.videoId) { mutableStateOf<Map<LyricsSource, LyricsProviderState>>(emptyMap()) }
    var providerJob by remember(track.videoId) { mutableStateOf<Job?>(null) }
    var providerRequestGen by remember(track.videoId) { mutableStateOf(0) }
    val autoLyricsState by viewModel.storyLyrics.collectAsStateWithLifecycle()

    var captureBounds by remember { mutableStateOf<CaptureBounds?>(null) }
    var exportJob by remember { mutableStateOf<Job?>(null) }
    var exporting by remember { mutableStateOf(false) }
    var exportProgress by remember { mutableFloatStateOf(0f) }
    var exportLabel by remember { mutableStateOf("") }
    var exportResolution by remember { mutableStateOf(StoryExportResolution.FHD_1080P) }
    var exitingStory by remember(track.videoId) { mutableStateOf(false) }
    val handleStoryBack: () -> Unit = {
        if (!exitingStory) {
            exitingStory = true
            exportJob?.cancel()
            providerJob?.cancel()
            preview.setAudioEffectOverride(null)
            ObsidianHaptics.perform(view, HapticProfile.TAP)
            onBack()
        }
    }
    BackHandler(enabled = !settingsOpen && !audioFxOpen, onBack = handleStoryBack)
    LaunchedEffect(audioEffectConfig) {
        kotlinx.coroutines.delay(45L)
        preview.setAudioEffectOverride(audioEffectConfig)
    }
    val storyLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(storyLifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP && exportJob?.isActive == true) {
                exportJob?.cancel()
                onMessage("Story export cancelled when app moved to background.")
            }
        }
        storyLifecycle.addObserver(observer)
        onDispose {
            storyLifecycle.removeObserver(observer)
            exportJob?.cancel()
            providerJob?.cancel()
            preview.setAudioEffectOverride(null)
        }
    }

    val onLoopFrameThrottled: ((ImageBitmap) -> Unit)? = if (exporting) null else {
        { frame ->
            val nowNs = System.nanoTime()
            if (nowNs - lastAmbientFrameNs.longValue >= 180_000_000L) {
                lastAmbientFrameNs.longValue = nowNs
                latestLoopFrame = frame
            }
        }
    }

    fun selectLyricsProvider(source: LyricsSource?) {
        providerJob?.cancel()
        val requestGen = ++providerRequestGen
        selectedSource = source
        if (source == null) {
            lyricsLoading = true
            viewModel.prefetchStoryLyrics(track, forceRefresh = true)
            return
        }
        lyricsLoading = true
        providerJob = scope.launch {
            providerStates = providerStates + (source to LyricsProviderState.FETCHING)
            val (state, lines) = viewModel.fetchLyricsFromSource(track, source)
            providerStates = providerStates + (source to state)
            if (requestGen != providerRequestGen || selectedSource != source) return@launch
            lyricsLoading = false
            if (state == LyricsProviderState.FOUND && !lines.isNullOrEmpty()) {
                loadedLyrics = lines
                activeMatchedSource = source
                lyricsEnabled = true
                settingsOpen = false
            } else {
                val label = if (state == LyricsProviderState.UNAVAILABLE) "unavailable right now" else "had no lyrics for this song"
                onMessage("${source.label} $label.")
            }
        }
    }

    // Always kick off full multi-provider Auto lyrics fetch when opening Story Studio
    // (joins the prefetch already launched by the Timeline Instagram button).
    LaunchedEffect(track.videoId) {
        viewModel.prefetchStoryLyrics(track)
    }

    LaunchedEffect(track.videoId, autoLyricsState, selectedSource, preview.lyrics) {
        if (selectedSource != null) return@LaunchedEffect
        if (autoLyricsState.videoId == track.videoId) {
            providerStates = providerStates + autoLyricsState.providerStates
            if (autoLyricsState.lines.isNotEmpty()) {
                loadedLyrics = autoLyricsState.lines
                activeMatchedSource = autoLyricsState.matchedSource ?: viewModel.matchedLyricsSource(track)
                lyricsLoading = autoLyricsState.loading && autoLyricsState.lines.none { !it.wordsAreSynthetic && it.words.isNotEmpty() }
            } else if (preview.lyrics.isNotEmpty()) {
                loadedLyrics = preview.lyrics
                activeMatchedSource = viewModel.matchedLyricsSource(track)
                lyricsLoading = autoLyricsState.loading
            } else {
                lyricsLoading = autoLyricsState.loading
                if (autoLyricsState.completed && autoLyricsState.lines.isEmpty()) {
                    // Nothing timed from auto providers yet; keep silent until user picks or retries.
                    lyricsLoading = false
                }
            }
        } else if (preview.lyrics.isNotEmpty()) {
            loadedLyrics = preview.lyrics
            activeMatchedSource = viewModel.matchedLyricsSource(track)
            lyricsLoading = false
        }
    }

    LaunchedEffect(track.videoId, track.artist, track.title, showMotionArtwork, preview.lowBandwidth) {
        motionArtworkUrl = null
        if (showMotionArtwork && !preview.lowBandwidth && track.artist.isNotBlank() && track.title.isNotBlank()) {
            motionArtworkUrl = MotionArtistArtRepository.motionArtworkFor(track.artist, track.title)
        }
    }

    val timedLyrics = remember(loadedLyrics) { storyTimedLyrics(loadedLyrics) }
    val showLyricsNow = lyricsEnabled && timedLyrics.isNotEmpty()
    val clipMs = discoveryClipDurationMs(clipSeconds)
    val clipRange = preview.activeRange ?: preview.bestPartRange ?: (0L..clipMs)
    val effectiveClipMs = (clipRange.last - clipRange.first).coerceAtLeast(1_000L)

    val storyLifecycleState by storyLifecycle.currentStateFlow.collectAsStateWithLifecycle()
    // Keep smoothPosState keyed ONLY to track.videoId so clipRange updates or returning from Instagram
    // never create a new state object orphaned from the lyrics renderers.
    val smoothPosState = remember(track.videoId) {
        mutableLongStateOf(preview.position.longValue.coerceIn(0L, effectiveClipMs))
    }
    val smoothPosProvider: () -> Long = remember(smoothPosState) {
        { smoothPosState.longValue }
    }
    LaunchedEffect(track.videoId, clipRange, preview.playing, storyLifecycleState, exporting) {
        if (exporting) return@LaunchedEffect
        val resumed = storyLifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        var anchorPosMs = preview.position.longValue.coerceIn(0L, effectiveClipMs)
        var anchorNanos = System.nanoTime()
        smoothPosState.longValue = anchorPosMs
        while (isActive && resumed && preview.playing) {
            withFrameNanos { nowNanos ->
                val playerPos = preview.position.longValue.coerceIn(0L, effectiveClipMs)
                if (abs(playerPos - anchorPosMs) >= 80L) {
                    anchorPosMs = playerPos
                    anchorNanos = nowNanos
                }
                val elapsedMs = ((nowNanos - anchorNanos) / 1_000_000L).coerceAtLeast(0L)
                smoothPosState.longValue = (anchorPosMs + elapsedMs).coerceIn(0L, effectiveClipMs)
            }
        }
        smoothPosState.longValue = preview.position.longValue.coerceIn(0L, effectiveClipMs)
    }

    val storyClockProvider: () -> Long = remember(track.videoId, clipRange.first, smoothPosState) {
        { clipRange.first + smoothPosState.longValue }
    }

    LaunchedEffect(track.videoId) {
        if (preview.available && !preview.playing && !preview.failed) {
            preview.replay()
        }
    }

    fun startExport(targetMode: String) {
        if (exporting) return
        val window = findCaptureWindow(view, context)
        if (window == null || captureBounds == null) {
            onMessage("Couldn't access preview surface. Try again.")
            return
        }
        val chosenResolution = exportResolution
        exporting = true
        exportProgress = 0.01f
        exportLabel = "Preparing ${chosenResolution.label} export…"
        preview.block()
        smoothPosState.longValue = 0L
        exportJob = scope.launch {
            try {
                val result = DiscoveryStoryExporter.recordLiveStoryMp4(
                    context = context,
                    window = window,
                    captureBoundsProvider = { captureBounds },
                    clipRange = clipRange,
                    audioSource = preview.audioSource,
                    audioEffectConfig = audioEffectConfig,
                    isPlayingProvider = { preview.playing },
                    positionMsProvider = { smoothPosState.longValue },
                    requestedResolution = chosenResolution,
                    onExportFrameClock = { frameOffsetMs ->
                        smoothPosState.longValue = frameOffsetMs.coerceIn(0L, effectiveClipMs)
                        withFrameNanos { }
                        withFrameNanos { }
                    },
                    onProgress = { p, label ->
                        exportProgress = p
                        exportLabel = label
                    },
                )
                if (!result.hasAudio) {
                    onMessage("Exported video without audio (stream restricted).")
                }
                when (targetMode) {
                    "story" -> launchInstagramStoryShare(context, result.contentUri, track.title, asReel = false, onFallbackMessage = onMessage)
                    "reel" -> {
                        exportLabel = "Saving ${result.resolution.label} Reel to Gallery…"
                        val saved = DiscoveryStoryExporter.saveStoryVideoToGallery(context, result.file, track.title)
                        if (saved != null) {
                            onMessage("Saved to Gallery · ${result.resolution.label}")
                        } else {
                            onMessage("Couldn't save Reel to Gallery. Check storage permission and try again.")
                        }
                    }
                    else -> runCatching {
                        context.startActivity(buildSystemVideoShareIntent(result.contentUri, track.title))
                    }.onFailure { err ->
                        ObsidianLog.w("DiscoveryStory", "System share failed: ${err.javaClass.simpleName}: ${err.message}")
                        onMessage("Couldn't open share sheet.")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (err: Exception) {
                ObsidianLog.e("DiscoveryStory", "Story video export failed", err)
                onMessage("Couldn't export story video. Try again.")
            } finally {
                exporting = false
                exportJob = null
                if (storyLifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) && preview.available) {
                    preview.replay()
                }
            }
        }
    }

    // Consume every unhandled tap/drag on Story Studio so nothing leaks to Timeline or Discover underneath.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(StoryBlack)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        event.changes.forEach { it.consume() }
                    }
                }
            },
    ) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(StoryBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "Back to timeline",
                        onClick = handleStoryBack,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(StorySurface)
                        .border(0.75.dp, StoryBorder, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back to timeline",
                        tint = StoryWhite,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            Text(
                "Story",
                color = StoryWhite,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (motionArtworkUrl != null) {
                StoryAudioFxChip(
                    config = audioEffectConfig,
                    enabled = !exporting,
                    compact = true,
                    onClick = {
                        ObsidianHaptics.perform(view, HapticProfile.TAP)
                        audioFxOpen = true
                    },
                )
                Spacer(Modifier.width(6.dp))
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (useArtLoop) StoryWhite else StorySurface)
                        .border(0.75.dp, if (useArtLoop) StoryWhite else StoryBorder, CircleShape)
                        .clickable(enabled = !exporting, role = Role.Switch) {
                            ObsidianHaptics.perform(view, HapticProfile.TAP)
                            useArtLoop = !useArtLoop
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        Icons.Rounded.MotionPhotosOn,
                        contentDescription = null,
                        tint = if (useArtLoop) StoryBlack else StorySecondary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        "Art loop",
                        color = if (useArtLoop) StoryBlack else StorySecondary,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
                Spacer(Modifier.width(8.dp))
            }
            IconButton(
                onClick = {
                    ObsidianHaptics.perform(view, HapticProfile.TAP)
                    settingsOpen = true
                },
                enabled = !exporting,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(StorySurface)
                    .border(0.75.dp, if (selectedSource != null) StoryWhite else StoryBorder, CircleShape),
            ) {
                Icon(
                    Icons.Rounded.Tune,
                    contentDescription = "Lyrics provider settings",
                    tint = StoryWhite,
                    modifier = Modifier.size(17.dp),
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        // Live 9:16 Instagram Story/Reel preview canvas — PixelCopy records this exact rectangle.
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .aspectRatio(9f / 16f)
                    .onGloballyPositioned { coords ->
                        val bounds = coords.boundsInWindow()
                        val root = coords.parentLayoutCoordinates
                        val winW = view.rootView.width.takeIf { it > 0 } ?: Int.MAX_VALUE
                        val winH = view.rootView.height.takeIf { it > 0 } ?: Int.MAX_VALUE
                        if (root != null || winW > 0) {
                            captureBounds = clampCaptureBounds(
                                left = bounds.left.roundToInt(),
                                top = bounds.top.roundToInt(),
                                right = bounds.right.roundToInt(),
                                bottom = bounds.bottom.roundToInt(),
                                maxWidth = winW,
                                maxHeight = winH,
                            )
                        }
                    }
                    .clip(RoundedCornerShape(if (exporting) 0.dp else 22.dp))
                    .background(Color(0xFF0A0A0A))
                    .then(
                        if (exporting) Modifier
                        else Modifier.border(1.dp, StoryBorder, RoundedCornerShape(22.dp))
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = !exporting,
                        onClick = { preview.toggle() },
                    ),
            ) {
                val loopUrl = motionArtworkUrl?.takeIf { useArtLoop }
                val canvasPlaying = (preview.playing || exporting) && !settingsOpen && !audioFxOpen
                val ambientFrame = latestLoopFrame?.takeIf { loopUrl != null }
                if (ambientFrame != null) {
                    Image(
                        bitmap = ambientFrame,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .then(if (reducedEffects) Modifier else Modifier.blur(28.dp)),
                    )
                } else if (blurBgArtwork != null || hdArtwork.isNotBlank()) {
                    AsyncImage(
                        model = blurBgArtwork ?: hdArtwork,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .then(if (reducedEffects) Modifier else Modifier.blur(28.dp)),
                    )
                }
                Box(Modifier.fillMaxSize().background(StoryVignette))

                val isObsidianSnow = showLyricsNow && playerLyricStyle == LyricsStyleNormalizer.OBSIDIAN_STYLE
                // Align the animated logo vertically with the music artwork in each style;
                // keep it at top-left (14.dp) in Full lyrics mode as before.
                val targetLogoTopDp = when {
                    !showLyricsNow -> {
                        val artSide = (maxWidth - 48.dp).coerceAtLeast(0.dp) * 0.76f
                        ((maxHeight - (artSide + 54.dp)) * 0.5f).coerceAtLeast(42.dp)
                    }
                    layoutStyle == StoryLayoutStyle.ART_TOP -> 46.dp
                    layoutStyle == StoryLayoutStyle.LYRICS_TOP -> {
                        val artSide = maxWidth * 0.42f
                        (maxHeight - 46.dp - 36.dp - 8.dp - artSide).coerceAtLeast(46.dp)
                    }
                    else -> 14.dp
                }
                val logoTopDp by animateDpAsState(
                    targetValue = targetLogoTopDp,
                    animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
                    label = "story_logo_top",
                )
                AnimatedObsidianLogo(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 14.dp, top = logoTopDp)
                        .size(28.dp),
                    lightMode = false,
                )

                AnimatedContent(
                    targetState = if (!showLyricsNow) null else (layoutStyle to playerLyricStyle),
                    transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
                    label = "story_layout_mode",
                    modifier = Modifier.fillMaxSize(),
                ) { activePair ->
                    when (activePair?.first) {
                        null -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                StoryArtworkTile(
                                    artworkUrl = hdArtwork,
                                    loopUrl = loopUrl,
                                    isPlaying = canvasPlaying,
                                    onLoopFrame = onLoopFrameThrottled,
                                    cornerRadius = 18.dp,
                                    showSnowCap = isObsidianSnow,
                                    modifier = Modifier
                                        .fillMaxWidth(0.76f)
                                        .aspectRatio(1f),
                                )
                                Spacer(Modifier.height(16.dp))
                                Text(
                                    track.title,
                                    color = StoryWhite,
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (track.artist.isNotBlank()) {
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        track.artist,
                                        color = Color(0xFFB8B8B8),
                                        style = MaterialTheme.typography.bodySmall,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (lyricsEnabled && lyricsLoading) {
                                    Spacer(Modifier.height(10.dp))
                                    Text(
                                        "Loading synced lyrics…",
                                        color = Color(0xFF888888),
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                        }

                        StoryLayoutStyle.ART_TOP -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(top = 46.dp, bottom = 46.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                StoryArtworkTile(
                                    artworkUrl = hdArtwork,
                                    loopUrl = loopUrl,
                                    isPlaying = canvasPlaying,
                                    onLoopFrame = onLoopFrameThrottled,
                                    cornerRadius = 14.dp,
                                    showSnowCap = isObsidianSnow,
                                    modifier = Modifier
                                        .fillMaxWidth(0.46f)
                                        .aspectRatio(1f),
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    track.title,
                                    color = StoryWhite,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 20.dp),
                                )
                                if (track.artist.isNotBlank()) {
                                    Text(
                                        track.artist,
                                        color = Color(0xFFB8B8B8),
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 20.dp),
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                                StoryDedicatedLyricsRenderer(
                                    styleName = activePair.second,
                                    lines = timedLyrics,
                                    positionProvider = storyClockProvider,
                                    isPlaying = preview.playing || exporting,
                                    artworkUri = hdArtwork,
                                    fullPage = false,
                                    reducedEffects = reducedEffects,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f),
                                )
                            }
                        }

                        StoryLayoutStyle.LYRICS_TOP -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(top = 44.dp, bottom = 46.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                StoryDedicatedLyricsRenderer(
                                    styleName = activePair.second,
                                    lines = timedLyrics,
                                    positionProvider = storyClockProvider,
                                    isPlaying = preview.playing || exporting,
                                    artworkUri = hdArtwork,
                                    fullPage = false,
                                    reducedEffects = reducedEffects,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f),
                                )
                                Spacer(Modifier.height(8.dp))
                                StoryArtworkTile(
                                    artworkUrl = hdArtwork,
                                    loopUrl = loopUrl,
                                    isPlaying = canvasPlaying,
                                    onLoopFrame = onLoopFrameThrottled,
                                    cornerRadius = 14.dp,
                                    showSnowCap = isObsidianSnow,
                                    modifier = Modifier
                                        .fillMaxWidth(0.42f)
                                        .aspectRatio(1f),
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    track.title,
                                    color = StoryWhite,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 20.dp),
                                )
                                if (track.artist.isNotBlank()) {
                                    Text(
                                        track.artist,
                                        color = Color(0xFFB8B8B8),
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 20.dp),
                                    )
                                }
                            }
                        }

                        StoryLayoutStyle.CORNER_FULL -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(top = 12.dp, bottom = 46.dp),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 48.dp, end = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(end = 8.dp),
                                    ) {
                                        Text(
                                            track.title,
                                            color = StoryWhite,
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (track.artist.isNotBlank()) {
                                            Text(
                                                track.artist,
                                                color = Color(0xFFB8B8B8),
                                                style = MaterialTheme.typography.labelSmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    StoryArtworkTile(
                                        artworkUrl = hdArtwork,
                                        loopUrl = loopUrl,
                                        isPlaying = canvasPlaying,
                                        onLoopFrame = onLoopFrameThrottled,
                                        cornerRadius = 10.dp,
                                        showSnowCap = isObsidianSnow,
                                        compactSnow = true,
                                        modifier = Modifier.size(42.dp),
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                                StoryDedicatedLyricsRenderer(
                                    styleName = activePair.second,
                                    lines = timedLyrics,
                                    positionProvider = storyClockProvider,
                                    isPlaying = preview.playing || exporting,
                                    artworkUri = hdArtwork,
                                    fullPage = true,
                                    reducedEffects = reducedEffects,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f),
                                )
                            }
                        }
                    }
                }

                if (isObsidianSnow) {
                    StoryBottomSnowDrift(
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                    StoryFullCardSnowOverlay(
                        isPlaying = preview.playing || exporting,
                        reducedEffects = reducedEffects,
                        positionMsProvider = if (exporting) smoothPosProvider else null,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // Bottom Instagram-story style progress bar & live clock (isolated leaf — zero parent recomposition).
                StoryProgressBarAndClock(
                    positionMsProvider = smoothPosProvider,
                    effectiveClipMs = effectiveClipMs,
                    isObsidianSnow = isObsidianSnow,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = if (isObsidianSnow) 10.dp else 14.dp),
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        // Monochrome controls (outside captureRect so they never appear inside the exported video).
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .height(34.dp)
                        .clip(CircleShape)
                        .background(if (lyricsEnabled) StoryWhite else StorySurface)
                        .border(0.75.dp, if (lyricsEnabled) StoryWhite else StoryBorder, CircleShape)
                        .clickable(enabled = !exporting, role = Role.Switch) {
                            ObsidianHaptics.perform(view, HapticProfile.TAP)
                            lyricsEnabled = !lyricsEnabled
                        }
                        .padding(horizontal = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        Icons.Rounded.Subtitles,
                        contentDescription = null,
                        tint = if (lyricsEnabled) StoryBlack else StorySecondary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        if (lyricsEnabled) "Lyrics" else "Off",
                        color = if (lyricsEnabled) StoryBlack else StorySecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                // When Art loop isn't shown in the top bar, place 8D+Reverb right next to Lyrics.
                if (motionArtworkUrl == null) {
                    StoryAudioFxChip(
                        config = audioEffectConfig,
                        enabled = !exporting,
                        compact = false,
                        onClick = {
                            ObsidianHaptics.perform(view, HapticProfile.TAP)
                            audioFxOpen = true
                        },
                    )
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(34.dp)
                        .clip(CircleShape)
                        .background(StorySurface)
                        .border(0.75.dp, StoryBorder, CircleShape)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    StoryLayoutStyle.entries.forEach { style ->
                        val active = lyricsEnabled && layoutStyle == style
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxSize()
                                .clip(CircleShape)
                                .background(if (active) StoryActive else Color.Transparent)
                                .border(
                                    width = if (active) 0.75.dp else 0.dp,
                                    color = if (active) StoryBorderStrong else Color.Transparent,
                                    shape = CircleShape,
                                )
                                .clickable(enabled = lyricsEnabled && !exporting, role = Role.RadioButton) {
                                    ObsidianHaptics.perform(view, HapticProfile.TAP)
                                    layoutStyle = style
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                style.label,
                                color = when {
                                    !lyricsEnabled -> StoryMuted
                                    active -> StoryWhite
                                    else -> StorySecondary
                                },
                                fontSize = 10.5.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            // Dedicated Story lyrics style selector (matching player style names, zero player views or pills).
            if (lyricsEnabled) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    STORY_PLAYER_LYRIC_STYLES.forEach { styleName ->
                        val active = playerLyricStyle == styleName
                        Box(
                            modifier = Modifier
                                .height(30.dp)
                                .clip(CircleShape)
                                .background(if (active) StoryWhite else StorySurface)
                                .border(0.75.dp, if (active) StoryWhite else StoryBorder, CircleShape)
                                .clickable(enabled = !exporting, role = Role.RadioButton) {
                                    ObsidianHaptics.perform(view, HapticProfile.TAP)
                                    playerLyricStyle = styleName
                                }
                                .padding(horizontal = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                styleName,
                                color = if (active) StoryBlack else StorySecondary,
                                fontSize = 11.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            // Export quality selector (720p / 1080p / 2K / 4K) kept outside captureRect.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(30.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Quality",
                    color = StorySecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(start = 2.dp),
                )
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(StorySurface)
                        .border(0.75.dp, StoryBorder, CircleShape)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    StoryExportResolution.entries.forEach { res ->
                        val active = exportResolution == res
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxSize()
                                .clip(CircleShape)
                                .background(if (active) StoryWhite else Color.Transparent)
                                .clickable(enabled = !exporting, role = Role.RadioButton) {
                                    ObsidianHaptics.perform(view, HapticProfile.TAP)
                                    exportResolution = res
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                res.label,
                                color = if (active) StoryBlack else StorySecondary,
                                fontSize = 10.5.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            Text(
                text = "1080p is sharpest for IG Story · 2K/4K best for Save Reel",
                color = StoryMuted,
                fontSize = 9.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
            )

            // Swap the 48.dp action row in-place during export so the 9:16 capture box never resizes or jumps.
            if (exporting) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(StorySurface)
                        .border(0.75.dp, StoryBorder, RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(
                            exportLabel,
                            color = StoryWhite,
                            style = MaterialTheme.typography.labelMedium,
                        )
                        LinearProgressIndicator(
                            progress = { exportProgress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(2.5.dp),
                            color = StoryWhite,
                            trackColor = StoryBorderStrong,
                        )
                    }
                    Text(
                        "Cancel",
                        color = StorySecondary,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(role = Role.Button) { exportJob?.cancel() }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = {
                        ObsidianHaptics.perform(view, HapticProfile.CONFIRM)
                        startExport("story")
                    },
                    enabled = !exporting,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    modifier = Modifier
                        .weight(1.35f)
                        .height(48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = StoryWhite,
                        contentColor = StoryBlack,
                        disabledContainerColor = StoryActive,
                        disabledContentColor = StoryMuted,
                    ),
                ) {
                    InstagramLogoGlyph(
                        tint = if (!exporting) StoryBlack else StoryMuted,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Share to Story",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }

                Button(
                    onClick = {
                        ObsidianHaptics.perform(view, HapticProfile.CONFIRM)
                        startExport("reel")
                    },
                    enabled = !exporting,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .border(0.75.dp, StoryBorderStrong, CircleShape),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = StorySurface,
                        contentColor = StoryWhite,
                        disabledContainerColor = StorySurface,
                        disabledContentColor = StoryMuted,
                    ),
                ) {
                    Icon(
                        Icons.Rounded.Download,
                        contentDescription = null,
                        tint = if (!exporting) StoryWhite else StoryMuted,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        "Save Reel",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }

                IconButton(
                    onClick = {
                        ObsidianHaptics.perform(view, HapticProfile.TAP)
                        startExport("share")
                    },
                    enabled = !exporting,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(StorySurface)
                        .border(0.75.dp, StoryBorder, CircleShape),
                ) {
                    Icon(
                        Icons.Rounded.Share,
                        contentDescription = "Share video",
                        tint = if (!exporting) StoryWhite else StoryMuted,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            }
        }
    }

    if (settingsOpen) {
        BackHandler { settingsOpen = false }
        StoryLyricsProviderOverlay(
            selectedSource = selectedSource,
            activeMatchedSource = activeMatchedSource,
            states = providerStates,
            isLoading = lyricsLoading,
            onSelect = { source ->
                ObsidianHaptics.perform(view, HapticProfile.TAP)
                selectLyricsProvider(source)
            },
            onDismiss = { settingsOpen = false },
        )
    }

    if (audioFxOpen) {
        BackHandler { audioFxOpen = false }
        StoryAudioEffectsOverlay(
            config = audioEffectConfig,
            onChange = { next -> audioEffectConfig = next },
            onDismiss = { audioFxOpen = false },
        )
    }
    }
}

@Composable
private fun StoryAudioFxChip(
    config: Spatial8dReverbConfig,
    enabled: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
) {
    val active = config.isActive
    val label = when {
        config.enabled8d && config.reverbEnabled -> "8D+R"
        config.enabled8d -> "8D"
        config.reverbEnabled -> "Rev"
        else -> "8D"
    }
    Row(
        modifier = Modifier
            .then(if (compact) Modifier else Modifier.height(34.dp))
            .clip(CircleShape)
            .background(if (active) StoryWhite else StorySurface)
            .border(0.75.dp, if (active) StoryWhite else StoryBorder, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(
                horizontal = if (compact) 9.dp else 9.dp,
                vertical = if (compact) 6.dp else 0.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            Icons.Rounded.Headphones,
            contentDescription = "8D and Reverb settings",
            tint = if (active) StoryBlack else StorySecondary,
            modifier = Modifier.size(14.dp),
        )
        Text(
            label,
            color = if (active) StoryBlack else StorySecondary,
            fontSize = if (compact) 11.sp else 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

/** Strictly monochrome OLED-black 8D Audio & Reverb control sheet inside Story/Reel Studio. */
@Composable
private fun StoryAudioEffectsOverlay(
    config: Spatial8dReverbConfig,
    onChange: (Spatial8dReverbConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    val view = LocalView.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xD8000000))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            )
            .padding(horizontal = 18.dp, vertical = 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(StoryBlack)
                .border(1.dp, StoryBorder, RoundedCornerShape(22.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "8D & Reverb",
                        color = StoryWhite,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                    Text(
                        "Applies live and to exported Story & Reel",
                        color = StorySecondary,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                if (config.isActive) {
                    Text(
                        "Reset",
                        color = StorySecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(role = Role.Button) {
                                ObsidianHaptics.perform(view, HapticProfile.TAP)
                                onChange(Spatial8dReverbConfig())
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = "Close",
                            onClick = onDismiss,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(StorySurface)
                            .border(0.75.dp, StoryBorder, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = "Close",
                            tint = StoryWhite,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            HorizontalDivider(color = StoryBorder, thickness = 0.75.dp)

            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "8d_section") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(StorySurface)
                            .border(0.75.dp, if (config.enabled8d) StoryBorderStrong else StoryBorder, RoundedCornerShape(14.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("8D Audio", color = StoryWhite, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                Text("Smooth 360° headphone rotation", color = StorySecondary, fontSize = 11.sp)
                            }
                            StoryMonoTogglePill(
                                checked = config.enabled8d,
                                onToggle = {
                                    ObsidianHaptics.perform(view, HapticProfile.TAP)
                                    onChange(config.copy(enabled8d = !config.enabled8d))
                                },
                            )
                        }
                        if (config.enabled8d) {
                            val orbitSec = Spatial8dReverbConfig.rotationSeconds(config.speedHz)
                            StoryMonoSlider(
                                label = "Rotation speed",
                                valueText = String.format(java.util.Locale.US, "%.1fs orbit", orbitSec),
                                value = config.speedHz,
                                valueRange = Spatial8dReverbConfig.MIN_8D_SPEED_HZ..Spatial8dReverbConfig.MAX_8D_SPEED_HZ,
                                onValueChange = { onChange(config.copy(speedHz = it)) },
                            )
                        }
                    }
                }

                item(key = "reverb_section") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(StorySurface)
                            .border(0.75.dp, if (config.reverbEnabled) StoryBorderStrong else StoryBorder, RoundedCornerShape(14.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Reverb", color = StoryWhite, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                Text("Stereo room depth & ambience", color = StorySecondary, fontSize = 11.sp)
                            }
                            StoryMonoTogglePill(
                                checked = config.reverbEnabled,
                                onToggle = {
                                    ObsidianHaptics.perform(view, HapticProfile.TAP)
                                    onChange(config.copy(reverbEnabled = !config.reverbEnabled))
                                },
                            )
                        }
                        if (config.reverbEnabled) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                ReverbPreset.entries.forEach { preset ->
                                    val selected = config.reverbPreset == preset
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(if (selected) StoryWhite else StoryActive)
                                            .border(0.75.dp, if (selected) StoryWhite else StoryBorderStrong, CircleShape)
                                            .clickable(role = Role.RadioButton) {
                                                ObsidianHaptics.perform(view, HapticProfile.TAP)
                                                onChange(
                                                    if (preset == ReverbPreset.CUSTOM) config.copy(reverbPreset = preset)
                                                    else config.copy(
                                                        reverbPreset = preset,
                                                        reverbRoomSize = preset.roomSize,
                                                        reverbDamping = preset.damping,
                                                        reverbMix = preset.mix,
                                                    )
                                                )
                                            }
                                            .padding(horizontal = 11.dp, vertical = 5.5.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            preset.label,
                                            color = if (selected) StoryBlack else StorySecondary,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                            StoryMonoSlider(
                                label = "Room size",
                                valueText = "${(config.reverbRoomSize * 100f).roundToInt()}%",
                                value = config.reverbRoomSize,
                                valueRange = 0.10f..0.98f,
                                onValueChange = { onChange(config.copy(reverbPreset = ReverbPreset.CUSTOM, reverbRoomSize = it)) },
                            )
                            StoryMonoSlider(
                                label = "Damping",
                                valueText = "${(config.reverbDamping * 100f).roundToInt()}%",
                                value = config.reverbDamping,
                                valueRange = 0.05f..0.95f,
                                onValueChange = { onChange(config.copy(reverbPreset = ReverbPreset.CUSTOM, reverbDamping = it)) },
                            )
                            StoryMonoSlider(
                                label = "Wet mix",
                                valueText = "${(config.reverbMix * 100f).roundToInt()}%",
                                value = config.reverbMix,
                                valueRange = 0.0f..0.75f,
                                onValueChange = { onChange(config.copy(reverbPreset = ReverbPreset.CUSTOM, reverbMix = it)) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StoryMonoTogglePill(
    checked: Boolean,
    onToggle: () -> Unit,
) {
    Box(
        modifier = Modifier
            .height(28.dp)
            .clip(CircleShape)
            .background(if (checked) StoryWhite else StoryActive)
            .border(0.75.dp, if (checked) StoryWhite else StoryBorderStrong, CircleShape)
            .clickable(role = Role.Switch, onClick = onToggle)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (checked) "On" else "Off",
            color = if (checked) StoryBlack else StorySecondary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun StoryMonoSlider(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, color = StorySecondary, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
            Text(valueText, color = StoryWhite, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = StoryWhite,
                activeTrackColor = StoryWhite,
                inactiveTrackColor = StoryBorderStrong,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Strictly monochrome OLED-black Story settings popup for choosing lyrics provider outside the video card. */
@Composable
private fun StoryLyricsProviderOverlay(
    selectedSource: LyricsSource?,
    activeMatchedSource: LyricsSource?,
    states: Map<LyricsSource, LyricsProviderState>,
    isLoading: Boolean,
    onSelect: (LyricsSource?) -> Unit,
    onDismiss: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xD8000000))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            )
            .padding(horizontal = 18.dp, vertical = 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(StoryBlack)
                .border(1.dp, StoryBorder, RoundedCornerShape(22.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(18.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Lyrics provider",
                        color = StoryWhite,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                    Text(
                        when {
                            selectedSource != null -> "Selected: ${selectedSource.label}"
                            activeMatchedSource != null -> "Auto · using ${activeMatchedSource.label}"
                            else -> "Auto · best available source"
                        },
                        color = StorySecondary,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = "Close",
                            onClick = onDismiss,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(StorySurface)
                            .border(0.75.dp, StoryBorder, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = "Close",
                            tint = StoryWhite,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = StoryBorder, thickness = 0.75.dp)
            Spacer(Modifier.height(10.dp))

            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item(key = "auto") {
                    val active = selectedSource == null
                    StoryProviderRow(
                        title = "Auto (best available)",
                        subtitle = activeMatchedSource?.let { "Matched: ${it.label}" } ?: "Uses your enabled sources in order",
                        badge = null,
                        state = if (active && isLoading) LyricsProviderState.FETCHING else null,
                        selected = active,
                        onClick = {
                            onSelect(null)
                            onDismiss()
                        },
                    )
                }
                items(LyricsSource.offered, key = { it.name }) { source ->
                    val active = selectedSource == source
                    val state = states[source]
                    StoryProviderRow(
                        title = source.label,
                        subtitle = source.detail,
                        badge = if (source.wordSynced) "Word sync" else "Line sync",
                        state = state,
                        selected = active,
                        onClick = { onSelect(source) },
                    )
                }
            }
        }
    }
}

@Composable
private fun StoryProviderRow(
    title: String,
    subtitle: String,
    badge: String?,
    state: LyricsProviderState?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) StoryActive else StorySurface)
            .border(0.75.dp, if (selected) StoryBorderStrong else StoryBorder, RoundedCornerShape(14.dp))
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    title,
                    color = StoryWhite,
                    fontSize = 13.5.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (badge != null) {
                    Text(
                        badge,
                        color = StorySecondary,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(CircleShape)
                            .border(0.6.dp, StoryBorderStrong, CircleShape)
                            .padding(horizontal = 6.dp, vertical = 1.5.dp),
                    )
                }
            }
            Text(
                when (state) {
                    LyricsProviderState.FETCHING -> "Loading…"
                    LyricsProviderState.FOUND -> "Loaded · $subtitle"
                    LyricsProviderState.NOT_FOUND -> "No lyrics found"
                    LyricsProviderState.UNAVAILABLE -> "Unavailable right now"
                    else -> subtitle
                },
                color = if (state == LyricsProviderState.NOT_FOUND || state == LyricsProviderState.UNAVAILABLE) StoryMuted else StorySecondary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        when {
            state == LyricsProviderState.FETCHING -> CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 1.8.dp,
                color = StoryWhite,
            )
            selected -> Icon(
                Icons.Rounded.Check,
                contentDescription = "Selected",
                tint = StoryWhite,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun StoryProgressBarAndClock(
    positionMsProvider: () -> Long,
    effectiveClipMs: Long,
    isObsidianSnow: Boolean,
    modifier: Modifier = Modifier,
) {
    val barTrackColor = if (isObsidianSnow) Color(0x33161C24) else Color.White.copy(alpha = 0.28f)
    val barFillColor = if (isObsidianSnow) Color(0xFF161C24) else StoryWhite
    val clockLeadColor = if (isObsidianSnow) Color(0xE6161C24) else Color.White.copy(alpha = 0.85f)
    val clockTailColor = if (isObsidianSnow) Color(0xB3161C24) else Color.White.copy(alpha = 0.65f)
    val displaySec by remember(effectiveClipMs, positionMsProvider) {
        androidx.compose.runtime.derivedStateOf {
            (positionMsProvider().coerceIn(0L, effectiveClipMs) / 1_000L)
        }
    }
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.5.dp)
                .clip(CircleShape)
                .background(barTrackColor),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .graphicsLayer {
                        scaleX = storyProgressFraction(positionMsProvider(), effectiveClipMs)
                        transformOrigin = TransformOrigin(0f, 0.5f)
                    }
                    .clip(CircleShape)
                    .background(barFillColor),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                formatDiscoveryClock(displaySec * 1_000L),
                color = clockLeadColor,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                formatDiscoveryClock(effectiveClipMs),
                color = clockTailColor,
                fontSize = 10.sp,
            )
        }
    }
}

@Composable
private fun StoryArtworkTile(
    artworkUrl: String,
    loopUrl: String?,
    isPlaying: Boolean,
    onLoopFrame: ((ImageBitmap) -> Unit)?,
    cornerRadius: androidx.compose.ui.unit.Dp,
    showSnowCap: Boolean = false,
    compactSnow: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(modifier = modifier) {
        if (showSnowCap) {
            // Natural bumpy matte snow ridge tucked cleanly behind the rounded top border
            // (mirrors Google's seasonal snow on the input box — zero gap, zero cover bleed).
            StoryArtworkSnowCap(
                compact = compactSnow,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = if (compactSnow) (-6).dp else (-11).dp)
                    .padding(horizontal = if (compactSnow) 2.dp else 4.dp),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(shape)
                .background(Color(0xFF141414))
                .border(0.75.dp, Color.White.copy(alpha = 0.16f), shape),
        ) {
            if (artworkUrl.isNotBlank()) {
                AsyncImage(
                    model = artworkUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (loopUrl != null) {
                ArtistCanvasPlayer(
                    videoUrl = loopUrl,
                    isPlaying = isPlaying,
                    frameCapturePx = 240,
                    frameCaptureIntervalMs = 180L,
                    onFrameCaptured = onLoopFrame,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (showSnowCap) {
                // Crystalline window-frost along the top edge and upper corners strictly near the snow cap.
                StoryArtworkFrostOverlay(
                    compact = compactSnow,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}
