package com.varun.obsidian.features.library

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import com.varun.obsidian.core.data.local.PlaylistTrackEntity
import com.varun.obsidian.core.utils.ArtworkUtils
import com.varun.obsidian.theme.ObsidianChrome

/** Width of the drag handle on the right of each row; a touch here starts a drag right away. */
private val HandleWidth = 56.dp

/** How close to the top or bottom of the list the finger must be for the list to auto-scroll. */
private val AutoScrollEdge = 88.dp

/** Auto-scroll speed when the finger is right at the edge. */
private val AutoScrollMaxSpeedPerSecond = 1600.dp

/**
 * Full-screen editor for a playlist's custom song order. Follows Light Mode via [ObsidianChrome].
 *
 * Drag a song by its handle (or long-press anywhere on the row) and drop it where it should go.
 * Holding a song near the top or bottom scrolls the list. Nothing is written until Save;
 * Cancel or Back throws the changes away.
 */
@Composable
fun PlaylistReorderDialog(
    tracks: List<PlaylistTrackEntity>,
    subtitle: String,
    onDismiss: () -> Unit,
    onSave: (orderedRowIds: List<Long>) -> Unit,
) {
    // Snapshot of the order when the editor opened. Row ids are unique even for duplicate songs.
    val items = remember { tracks.toMutableStateList() }
    val listState = rememberLazyListState()
    val haptics = LocalHapticFeedback.current
    val context = LocalContext.current
    val density = LocalDensity.current

    fun move(from: Int, to: Int) {
        if (from == to || from !in items.indices || to !in items.indices) return
        items.add(to, items.removeAt(from))
    }

    val dragState = remember(listState) { ReorderDragState(listState, ::move) }

    // Scroll the list while a song is held near the top or bottom.
    LaunchedEffect(dragState.isDragging) {
        if (!dragState.isDragging) return@LaunchedEffect
        val edgePx = with(density) { AutoScrollEdge.toPx() }
        val maxSpeedPx = with(density) { AutoScrollMaxSpeedPerSecond.toPx() }
        var lastFrame = withFrameNanos { it }
        while (dragState.isDragging) {
            val frame = withFrameNanos { it }
            val seconds = ((frame - lastFrame) / 1_000_000_000f).coerceAtMost(0.05f)
            lastFrame = frame
            // All scrolling happens here, one scroll at a time; a second concurrent scroll
            // would cancel this loop.
            dragState.takePendingScrollRestore()?.let { (index, offset) ->
                listState.scrollToItem(index, offset)
            }
            val speed = dragState.autoScrollSpeed(edgePx, maxSpeedPx)
            if (speed != 0f) {
                listState.scrollBy(speed * seconds)
                dragState.swapIfNeeded()
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        // Edge-to-edge like the app's other full-screen dialogs (Android 15 enforces it); the
        // status bar and navigation bar insets are padded below.
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(ObsidianChrome.background)
                .statusBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Cancel", tint = ObsidianChrome.ink)
                }
                Column(modifier = Modifier.weight(1f).padding(start = 4.dp)) {
                    Text(
                        text = "Edit order",
                        color = ObsidianChrome.ink,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = subtitle,
                        color = ObsidianChrome.ink.copy(alpha = 0.6f),
                        fontSize = 13.sp,
                        maxLines = 2
                    )
                }
                TextButton(
                    onClick = { onSave(items.map { it.id }) },
                    enabled = !dragState.isDragging
                ) {
                    Text(
                        text = "Save",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                }
            }

            val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    // One gesture handler for the whole list. A drag lives here, not in a row,
                    // so it always ends cleanly, even if its row scrolls away and is recycled.
                    .pointerInput(dragState, isRtl) {
                        val handleWidthPx = HandleWidth.toPx()
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            val onHandle = if (isRtl) {
                                down.position.x <= handleWidthPx
                            } else {
                                down.position.x >= size.width - handleWidthPx
                            }
                            val pointer: PointerId = if (onHandle) {
                                down.id
                            } else {
                                // Elsewhere on a row: a normal swipe scrolls; a long press picks the song up.
                                awaitLongPressOrCancellation(down.id)?.id ?: return@awaitEachGesture
                            }
                            val startY = currentEvent.changes.firstOrNull { it.id == pointer }?.position?.y
                                ?: down.position.y
                            if (!dragState.start(startY)) return@awaitEachGesture
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            try {
                                while (true) {
                                    // Initial pass, so the list does not scroll under the finger as well.
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val change = event.changes.firstOrNull { it.id == pointer } ?: break
                                    if (!change.pressed) break
                                    dragState.moveFingerTo(change.position.y)
                                    if (change.positionChange().y != 0f) change.consume()
                                }
                            } finally {
                                dragState.stop()
                            }
                        }
                    },
                contentPadding = PaddingValues(bottom = bottomInset + 24.dp)
            ) {
                itemsIndexed(items, key = { _, track -> track.id }) { index, track ->
                    val isDragged = dragState.draggingIndex == index
                    val itemModifier = if (isDragged) {
                        Modifier
                            .zIndex(1f)
                            .graphicsLayer {
                                translationY = dragState.draggingOffset
                                scaleX = 1.02f
                                scaleY = 1.02f
                            }
                    } else {
                        Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)
                    }

                    Row(
                        modifier = itemModifier
                            .fillMaxWidth()
                            .background(if (isDragged) ObsidianChrome.headerSurface else ObsidianChrome.background)
                            .semantics {
                                customActions = buildList {
                                    if (index > 0) add(CustomAccessibilityAction("Move up") {
                                        move(index, index - 1); true
                                    })
                                    if (index < items.lastIndex) add(CustomAccessibilityAction("Move down") {
                                        move(index, index + 1); true
                                    })
                                }
                            }
                            .padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(ObsidianChrome.detailControlFill),
                            contentAlignment = Alignment.Center
                        ) {
                            val thumb = track.thumbnailUrl.takeIf { it.isNotBlank() }
                            if (thumb != null) {
                                AsyncImage(
                                    model = remember(thumb) {
                                        ArtworkUtils.buildFastThumbnailModel(context, thumb, 144)
                                    },
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(
                                    Icons.Rounded.MusicNote,
                                    contentDescription = null,
                                    tint = ObsidianChrome.ink.copy(alpha = 0.5f),
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = track.title,
                                color = ObsidianChrome.ink,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = track.artist,
                                color = ObsidianChrome.ink.copy(alpha = 0.6f),
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Box(
                            modifier = Modifier.size(width = HandleWidth, height = 48.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Rounded.DragHandle,
                                contentDescription = "Drag to reorder ${track.title}",
                                tint = ObsidianChrome.ink.copy(alpha = 0.7f)
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Tracks the song being dragged. Everything follows the finger's position in the list, so the
 * dragged row stays under the finger while other rows swap places and the list auto-scrolls.
 */
private class ReorderDragState(
    private val listState: LazyListState,
    private val onMove: (from: Int, to: Int) -> Unit,
) {
    var draggingIndex by mutableStateOf<Int?>(null)
        private set
    val isDragging: Boolean get() = draggingIndex != null

    /** Finger position, in list coordinates (0 = top of the list's visible area). */
    private var fingerY by mutableFloatStateOf(0f)

    /** Where in the row the song was grabbed, so it does not jump to the finger. */
    private var grabOffset by mutableFloatStateOf(0f)

    private fun itemAt(y: Float) = listState.layoutInfo.visibleItemsInfo.firstOrNull {
        y >= it.offset && y < it.offset + it.size
    }

    /** How far the dragged row is drawn from its laid-out position. */
    val draggingOffset: Float
        get() {
            val index = draggingIndex ?: return 0f
            val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return 0f
            return fingerY - grabOffset - item.offset
        }

    /** Picks up the song under [y]. Returns false when there is no song there. */
    fun start(y: Float): Boolean {
        val item = itemAt(y) ?: return false
        draggingIndex = item.index
        fingerY = y
        grabOffset = y - item.offset
        return true
    }

    fun moveFingerTo(y: Float) {
        if (!isDragging) return
        fingerY = y
        swapIfNeeded()
    }

    /** Moves the dragged song into the slot under the finger. */
    fun swapIfNeeded() {
        val from = draggingIndex ?: return
        val info = listState.layoutInfo
        val visible = info.visibleItemsInfo
        if (visible.isEmpty()) return
        // Above the first or below the last row counts as that row, so the ends are reachable.
        val y = fingerY.coerceIn(
            visible.first().offset.toFloat(),
            (visible.last().offset + visible.last().size - 1).toFloat()
        )
        val target = itemAt(y) ?: return
        if (target.index == from) return
        val firstIndex = listState.firstVisibleItemIndex
        val firstOffset = listState.firstVisibleItemScrollOffset
        onMove(from, target.index)
        draggingIndex = target.index
        // Without this, moving the first visible row makes the list jump to follow it.
        if (from == firstIndex || target.index == firstIndex) {
            pendingScrollRestore = firstIndex to firstOffset
        }
    }

    private var pendingScrollRestore: Pair<Int, Int>? = null

    fun takePendingScrollRestore(): Pair<Int, Int>? =
        pendingScrollRestore.also { pendingScrollRestore = null }

    /**
     * Pixels per second to auto-scroll: negative near the top, positive near the bottom,
     * faster the closer the finger is to the edge, and zero once the list can't go further.
     */
    fun autoScrollSpeed(edgePx: Float, maxSpeedPx: Float): Float {
        if (!isDragging) return 0f
        val info = listState.layoutInfo
        val top = info.viewportStartOffset.toFloat()
        val bottom = (info.viewportEndOffset - info.afterContentPadding).toFloat()
        return when {
            fingerY < top + edgePx && listState.canScrollBackward ->
                -maxSpeedPx * ((top + edgePx - fingerY) / edgePx).coerceIn(0.15f, 1f)
            fingerY > bottom - edgePx && listState.canScrollForward ->
                maxSpeedPx * ((fingerY - (bottom - edgePx)) / edgePx).coerceIn(0.15f, 1f)
            else -> 0f
        }
    }

    fun stop() {
        draggingIndex = null
    }
}
