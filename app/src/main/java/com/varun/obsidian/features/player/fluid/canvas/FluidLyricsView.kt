package com.varun.obsidian.features.player.fluid.canvas

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.rememberTextMeasurer
import com.varun.obsidian.core.components.fadingEdge
import com.varun.obsidian.features.player.fluid.RenderConfig
import com.varun.obsidian.features.player.fluid.animation.LineAnimState
import com.varun.obsidian.features.player.fluid.animation.LyricsAnimator
import com.varun.obsidian.features.player.fluid.models.Line
import com.varun.obsidian.features.player.fluid.models.LyricsType
import com.varun.obsidian.features.player.fluid.parser.LetterSynthesizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The main lyrics display component representing the split architecture.
 * Delegates text measurement to LyricsLayoutCalculator,
 * scroll physics to ScrollManager,
 * and drawing to LyricsRenderer extensions.
 *
 * @param lines The list of lyric lines to display.
 * @param currentTimeMs The current playback time in milliseconds.
 * @param onSeekWord Callback triggered when a user taps a line to seek to its start time.
 */
@Composable
fun FluidLyricsView(
    lines: List<Line>,
    currentTimeMs: () -> Long,
    onSeekWord: (Long) -> Unit,
    modifier: Modifier = Modifier,
    fontSizeScale: Float = 1.0f,
    config: RenderConfig = RenderConfig.FULL,
    lyricsType: LyricsType = LyricsType.Syllable,
    romanize: Boolean = false,
    obsidianMode: Boolean = false,
    focusAnchorFraction: Float = 0.25f,
    // Invoked with the raw frame-nanos at the top of this view's own animation frame, before
    // currentTimeMs() is read. Lets a caller (e.g. the playback clock smoothing in
    // a second, independent one — halving the Choreographer callbacks registered per lyrics
    // screen. Optional so other/future callers aren't forced to supply one.
    onFrameTick: ((Long) -> Unit)? = null,
) {
    val textMeasurer = rememberTextMeasurer()
    val coroutineScope = rememberCoroutineScope()

    // Synthesize per-letter emphasis for held words using the active config (mode-dependent
    // thresholds, romanized display). Syllable mode only; Line/Static never letter-split.
    val displayLines = remember(lines, config, romanize, lyricsType) {
        if (lyricsType == LyricsType.Syllable) LetterSynthesizer.apply(lines, config, romanize) else lines
    }

    // ScrollManager and LyricsAnimator keyed on `lines` so they reset fresh on song change.
    val scrollManager = remember(lines) { ScrollManager() }
    val animator = remember(lines) { LyricsAnimator(coroutineScope, config) }
    LaunchedEffect(config) { animator.config = config }
    LaunchedEffect(lines) {
        animator.reset()
        scrollManager.reset()
    }
    val isStatic = lyricsType == LyricsType.Static

    // Keep the latest time provider without recomposing on every position tick: the frame loop
    // invokes it off-composition (inside withFrameNanos), so the changing clock never re-runs this
    // composable's body — only the Canvas redraws when the derived anim state actually changes.
    val currentTimeProvider by rememberUpdatedState(currentTimeMs)
    val onFrameTickUpdated by rememberUpdatedState(onFrameTick)

    BoxWithConstraints(modifier = modifier.fillMaxSize().clipToBounds()) {
        val canvasWidth = constraints.maxWidth.toFloat()
        val canvasHeight = constraints.maxHeight.toFloat()
        val isLandscape = canvasWidth > canvasHeight
        // Anchor the active line from the top (reference: margin-top 25cqh; callers with a
        // taller, dedicated lyrics viewport — e.g. landscape's split pane — may override this).
        val effectiveFocusAnchor = if (isLandscape) minOf(focusAnchorFraction, 0.22f) else focusAnchorFraction
        val centerY = canvasHeight * effectiveFocusAnchor
        val horizontalPadding = if (isLandscape) maxOf(90f, canvasWidth * 0.08f) else 90f
        val hasDuet = remember(displayLines) { displayLines.any { it.oppositeAligned } }

        // lineLayouts: NOT keyed so the state object is never swapped out mid-composition.
        // Instead we explicitly clear it to emptyList() at the TOP of the recalculation effect
        // (before going async) so the early-return guard below fires immediately, preventing the
        // Canvas from drawing with stale old-song layouts while new layouts are being computed.
        var lineLayouts by remember { mutableStateOf<List<LineLayout>>(emptyList()) }

        // Recalculate layouts whenever the lyrics, dimensions, or font size change.
        // FIX: Clear to empty BEFORE the async call so the early-return guard fires instantly.
        LaunchedEffect(displayLines, canvasWidth, canvasHeight, fontSizeScale, romanize) {
            lineLayouts = emptyList()
            val result = withContext(Dispatchers.Default) {
                LyricsLayoutCalculator.calculateLineLayouts(
                    displayLines, canvasWidth, textMeasurer, fontSizeScale, romanize,
                    canvasHeight = canvasHeight
                )
            }
            lineLayouts = result
        }

        // Guard Canvas drawing when layouts are empty, but NEVER early-return from BoxWithConstraints
        // so that LaunchedEffect(Unit) and the Compose slot table remain 100% stable and never cancelled.

        // Pre-initialize scroll position to active line so Canvas never draws at 0f.
        // Handles initialTime >= 0L (including 0L when upcoming song begins during crossfade).
        LaunchedEffect(lineLayouts) {
            val initialLayouts = lineLayouts
            if (initialLayouts.isNotEmpty()) {
                val firstNonSongwriterIdx = initialLayouts.indexOfFirst { !it.isSongwriter }.coerceAtLeast(0)
                val firstLine = displayLines.getOrNull(firstNonSongwriterIdx)
                val lastNonSongwriterIdx = initialLayouts.indexOfLast { !it.isSongwriter }
                val lastLine = if (lastNonSongwriterIdx != -1) displayLines.getOrNull(lastNonSongwriterIdx) else null
                val songEndMs = (lastLine?.endMs ?: Long.MAX_VALUE) + 1000L
                val rawTime = currentTimeProvider().coerceAtLeast(0L)

                // Guard: if rawTime is before first line, exceeds song duration, or <= 0L, strictly target Line 0.
                val initialTime = if (rawTime > songEndMs || (firstLine != null && rawTime <= firstLine.startMs)) 0L else rawTime

                var activeIdx = firstNonSongwriterIdx

                if (initialTime > 0L) {
                    for (i in initialLayouts.indices) {
                        val layout = initialLayouts[i]
                        if (layout.isSongwriter || layout.line.isBackground) continue
                        val line = displayLines.getOrNull(i) ?: continue
                        if (line.startMs <= initialTime && initialTime <= line.endMs) {
                            activeIdx = i
                            break
                        }
                    }
                    if (activeIdx == firstNonSongwriterIdx) {
                        for (i in initialLayouts.indices) {
                            val layout = initialLayouts[i]
                            if (layout.isSongwriter || layout.line.isBackground) continue
                            val line = displayLines.getOrNull(i) ?: continue
                            if (line.startMs <= initialTime) activeIdx = i
                        }
                    }
                }
                if (activeIdx in initialLayouts.indices) {
                    val layout = initialLayouts[activeIdx]
                    val target = -(layout.yOffset + layout.height / 2f)
                    val lastLayout = initialLayouts.lastOrNull()
                    val totalH = (lastLayout?.yOffset ?: 0f) + (lastLayout?.height ?: 0f)
                    scrollManager.reset(target.coerceIn(-totalH, 0f))
                }
            }
        }

        val linesUpdated by rememberUpdatedState(displayLines)
        val lineLayoutsUpdated by rememberUpdatedState(lineLayouts)
        // Binary-search lookup over lead lines (background/songwriter excluded at build time).
        val leadLookup = remember(displayLines) {
            com.varun.obsidian.core.music.LyricLineLookup(
                displayLines,
                startTimeMsOf = { it.startMs },
                isSkip = { it.isBackground || it.isSongwriter }
            )
        }

        var animStates by remember { mutableStateOf<List<LineAnimState>>(emptyList()) }
        var dynamicYOffsets by remember { mutableStateOf(FloatArray(0)) }

        // Key lastFrameTimeNanos with lineLayouts so it resets to 0L whenever layouts change
        var lastFrameTimeNanos by remember(lineLayouts) { mutableLongStateOf(0L) }

        // The high-frequency animation loop.
        LaunchedEffect(Unit) {
            var dynamicYScratch = FloatArray(0)
            while (true) {
                withFrameNanos { frameTimeNanos ->
                    onFrameTickUpdated?.invoke(frameTimeNanos)

                    val currentLayouts = lineLayoutsUpdated
                    val currentLines = linesUpdated
                    val currentTime = currentTimeProvider()

                    // Unclamped like the reference: springs integrate analytically over any dt.
                    val deltaTime = if (lastFrameTimeNanos == 0L) {
                        0.016f
                    } else {
                        ((frameTimeNanos - lastFrameTimeNanos) / 1_000_000_000f).coerceAtLeast(0f)
                    }
                    lastFrameTimeNanos = frameTimeNanos

                    if (currentLayouts.size == currentLines.size && currentLines.isNotEmpty()) {
                        // 1. Step the animator for visual properties (scale, opacity, glow).
                        animStates = animator.animate(currentLines, currentTime, deltaTime, scrollManager.isUserScrolling, lyricsType)

                        // 1.5 Dynamic Y offsets: line positions are stable between state changes.
                        // INSTRUMENTAL SPACING STATE MODEL: the static layout pre-reserves the
                        // expanded interlude advance (dotHeight + 0.75·lineSpacing). That reserve is
                        // DYNAMICALLY recovered by the same per-frame dot-group scale that animates
                        // the dots themselves (animator.animateInterludeScale):
                        //   NORMAL_LYRIC (scale 0)     → reserve fully collapsed → normal spacing.
                        //   INSTRUMENTAL_DOTS (scale 1)→ reserve fully expanded → dots visible in place.
                        //   INSTRUMENTAL_TRANSITION / LYRIC_RETURN (spring 0↔1)
                        //                              → dots AND their space move together as one
                        //                                coherent transition (never pre-applied, never
                        //                                left behind when the dots fade).
                        if (dynamicYScratch.size != currentLayouts.size) {
                            dynamicYScratch = FloatArray(currentLayouts.size)
                        }
                        val newDynamicYOffsets = dynamicYScratch
                        var interludeRecovery = 0f
                        for (i in currentLayouts.indices) {
                            val layout = currentLayouts[i]
                            newDynamicYOffsets[i] = layout.yOffset - interludeRecovery
                            if (layout.isInterlude) {
                                val s = animStates.getOrNull(i)?.scale?.coerceIn(0f, 1f) ?: 0f
                                // Reserved advance of this interlude = static distance to the next
                                // line (falls back to the dot height for a trailing interlude).
                                val reservedAdvance = if (i + 1 < currentLayouts.size) {
                                    (currentLayouts[i + 1].yOffset - layout.yOffset).coerceAtLeast(0f)
                                } else {
                                    layout.height
                                }
                                interludeRecovery += reservedAdvance * (1f - s)
                            }
                        }
                        if (!newDynamicYOffsets.contentEquals(dynamicYOffsets)) {
                            dynamicYOffsets = newDynamicYOffsets.copyOf()
                        }

                        // 2. Identify active line and update the scroll target.
                        val firstNonSongwriterIdx = currentLayouts.indexOfFirst { !it.isSongwriter }.coerceAtLeast(0)
                        val lastNonSongwriterIdx = currentLayouts.indexOfLast { !it.isSongwriter }
                        val lastLine = if (lastNonSongwriterIdx != -1) currentLines.getOrNull(lastNonSongwriterIdx) else null
                        val songEndMs = (lastLine?.endMs ?: Long.MAX_VALUE) + 3000L

                        // Guard against stale timestamps from a previous track bleeding in:
                        val effectiveTime = if (currentTime > songEndMs + 2000L) 0L else currentTime

                        val firstLine = currentLines.getOrNull(firstNonSongwriterIdx)
                        var targetLineIdx = -1

                        if (firstLine != null && effectiveTime <= firstLine.startMs) {
                            targetLineIdx = firstNonSongwriterIdx
                        } else {
                            // Deterministic O(log n) mapping: latest lead line with startMs <= P,
                            // shared with the parser/NeonRain (LyricLineLookup) so every surface
                            // resolves the active line by the SAME contract — no per-frame scans,
                            // no overlap-window heuristics that flicker on dense timestamps.
                            targetLineIdx = leadLookup.activeIndexAt(effectiveTime)
                            if (targetLineIdx == -1) targetLineIdx = firstNonSongwriterIdx
                        }

                        var targetY: Float? = null
                        if (targetLineIdx in currentLayouts.indices) {
                            val activeLayout = currentLayouts[targetLineIdx]
                            val activeCenterY = newDynamicYOffsets[targetLineIdx] + activeLayout.height / 2f
                            targetY = -activeCenterY
                        }

                        // 3. Step the scroll spring and handle user overrides.
                        val lastLayout = currentLayouts.lastOrNull()
                        val lastLayoutIdx = currentLayouts.lastIndex
                        // Content height uses the DYNAMIC offsets so a collapsed interlude tail
                        // doesn't leave dead scroll space below the last line.
                        val totalContentHeight = if (lastLayout != null && lastLayoutIdx >= 0) {
                            newDynamicYOffsets[lastLayoutIdx] + lastLayout.height
                        } else 0f

                        // Static lyrics have no timing to follow: leave scrolling entirely to the user.
                        if (isStatic) targetY = null
                        scrollManager.updateScroll(currentTime, deltaTime, totalContentHeight, targetY)
                    }
                }
            }
        }

        // Top/bottom fade mask — disabled in obsidian mode to prevent top/bottom word clipping.
        val fadeFraction = if (!obsidianMode && canvasHeight > 0f) (64f / canvasHeight).coerceIn(0f, 0.45f) else 0f
        val fadeBrush = remember(fadeFraction) {
            Brush.verticalGradient(
                0f to Color.Transparent,
                fadeFraction to Color.Black,
                1f - fadeFraction to Color.Black,
                1f to Color.Transparent,
            )
        }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .fadingEdge(fadeBrush)
                .pointerInput(Unit) {
                    // Interaction: Dragging.
                    detectDragGestures(
                        onDragStart = { scrollManager.onDragStart() },
                        onDragEnd = { scrollManager.onDragEnd() },
                        onDragCancel = { scrollManager.onDragEnd() },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            scrollManager.onDrag(dragAmount.y)
                        }
                    )
                }
                .pointerInput(isStatic) {
                    // Interaction: Tapping to seek. Static lyrics are not seekable.
                    if (isStatic) return@pointerInput
                    detectTapGestures { tapOffset ->
                        val currentScrollY = scrollManager.animScrollY
                        val adjustedTapY = tapOffset.y - (centerY + currentScrollY)

                        for (i in lineLayouts.indices) {
                            val layout = lineLayouts[i]
                            val layoutDynamicY = dynamicYOffsets.getOrElse(i) { layout.yOffset }
                            if (adjustedTapY >= layoutDynamicY && adjustedTapY <= layoutDynamicY + layout.height) {
                                if (layout.isInterlude || layout.isSongwriter) continue
                                if (layout.line.words.isNotEmpty()) {
                                    onSeekWord(layout.line.startMs)
                                    scrollManager.onSeek()
                                }
                                return@detectTapGestures
                            }
                        }
                    }
                }
        ) {
            if (lineLayouts.isEmpty()) return@Canvas

            // In obsidian mode: vertically center the single line in the canvas.
            // In normal mode: use the scroll engine as usual.
            val scrollOffset = if (obsidianMode) {
                val firstLayout = lineLayouts.firstOrNull()
                val contentHeight = firstLayout?.height ?: 0f
                (canvasHeight - contentHeight) / 2f
            } else {
                centerY + scrollManager.animScrollY
            }

            lineLayouts.forEachIndexed { lineIdx, layout ->
                val lineAnim = animStates.getOrNull(lineIdx) ?: return@forEachIndexed
                val dynamicY = dynamicYOffsets.getOrElse(lineIdx) { layout.yOffset }

                // Optimization: Don't draw invisible lines.
                if (lineAnim.opacity <= 0.01f) return@forEachIndexed

                // Optimization: Don't draw lines off-screen.
                val lineScreenY = scrollOffset + dynamicY
                if (lineScreenY < -layout.height * 3 || lineScreenY > canvasHeight + layout.height * 3) {
                    return@forEachIndexed
                }

                val lineStartX = getLineStartX(layout, size.width, horizontalPadding, hasDuet, obsidianMode)

                when {
                    layout.isInterlude -> drawInterludeGroup(layout, lineAnim, lineStartX, scrollOffset, dynamicY)
                    lyricsType == LyricsType.Static -> drawStaticLine(layout, lineAnim, lineStartX, scrollOffset, dynamicY)
                    lyricsType == LyricsType.Line -> drawLineModeLine(layout, lineAnim, lineStartX, scrollOffset, dynamicY, config)
                    else -> drawStandardLine(layout, lineAnim, lineStartX, scrollOffset, dynamicY, config)
                }
            }
        }
    }
}


/**
 * Calculates the horizontal starting position of a line based on its alignment and the presence of duets.
 */
private fun getLineStartX(
    layout: LineLayout,
    canvasWidth: Float,
    horizontalPadding: Float,
    hasDuet: Boolean,
    obsidianMode: Boolean = false,
): Float {
    if (obsidianMode) {
        return (canvasWidth - layout.maxRowWidth) / 2f
    }
    if (layout.isSongwriter) {
        return horizontalPadding
    }
    return if (layout.isRightAligned) {
        canvasWidth - horizontalPadding - layout.totalWidth
    } else {
        horizontalPadding
    }
}
