package com.varun.obsidian.core.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

/**
 * Computes progressive per-item vertical displacement for list-style elastic overscroll.
 * Items with [itemIndex] < [headerCount] always return 0f so hero images, titles, and
 * action buttons remain anchored while only list content bounces cleanly.
 */
internal fun computeListItemOverscrollOffsetPx(
    overscrollY: Float,
    itemIndex: Int,
    headerCount: Int,
    firstVisibleContentIndex: Int,
    lastVisibleContentIndex: Int,
): Float {
    if (abs(overscrollY) < 0.25f || itemIndex < headerCount) return 0f
    return if (overscrollY > 0f) {
        val rank = (itemIndex - firstVisibleContentIndex).coerceIn(0, 14)
        overscrollY * (0.56f + rank * 0.055f)
    } else {
        val reverseRank = (lastVisibleContentIndex - itemIndex).coerceIn(0, 14)
        val factor = (0.94f - reverseRank * 0.055f).coerceAtLeast(0.28f)
        overscrollY * factor
    }
}

/**
 * Computes top clip inset in an item's local draw coordinates so content rows bouncing upward
 * on short lists tuck cleanly beneath the pinned header/buttons edge rather than overlapping them.
 */
internal fun computeListItemTopClipPx(
    hasVisibleHeader: Boolean,
    headerBottomPx: Float,
    itemRestTopPx: Float,
    overscrollOffsetPx: Float,
): Float {
    if (!hasVisibleHeader || overscrollOffsetPx >= 0f) return 0f
    val renderedTop = itemRestTopPx + overscrollOffsetPx
    return (headerBottomPx - renderedTop).coerceAtLeast(0f)
}

/**
 * Logarithmic rubber-band curve (`c = 0.55f`):
 *   offset = (x * c * d) / (d + c * x)
 * Inverts the previous damped offset to preserve accurate finger travel tracking across events.
 */
internal fun computeElasticRubberBand(
    currentOffsetPx: Float,
    deltaPx: Float,
    maxPullPx: Float,
): Float {
    if (maxPullPx <= 0f || deltaPx == 0f) return currentOffsetPx
    val pullingBack = currentOffsetPx != 0f && sign(deltaPx) != sign(currentOffsetPx)
    if (pullingBack) {
        val next = currentOffsetPx + deltaPx
        return if (sign(next) != sign(currentOffsetPx)) 0f else next
    }
    val c = 0.55f
    val absCurrent = abs(currentOffsetPx).coerceAtMost(maxPullPx * 0.98f)
    val prevRaw = if (absCurrent > 0f) {
        (absCurrent * maxPullPx) / (c * (maxPullPx - absCurrent))
    } else {
        0f
    }
    val nextRaw = prevRaw + abs(deltaPx)
    val rubber = (nextRaw * c * maxPullPx) / (maxPullPx + c * nextRaw)
    return (sign(deltaPx) * rubber).coerceIn(-maxPullPx, maxPullPx)
}

internal fun clampOverscrollVelocity(
    velocityPxPerSec: Float,
    maxVelocityPxPerSec: Float,
): Float {
    if (maxVelocityPxPerSec <= 0f || abs(velocityPxPerSec) < 120f) return 0f
    return (velocityPxPerSec * 0.28f).coerceIn(-maxVelocityPxPerSec, maxVelocityPxPerSec)
}

@Composable
fun rememberElasticOverscrollFactory(): OverscrollFactory {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val maxPullPx = with(density) { 140.dp.toPx() }
    val maxFlingVelocityPx = with(density) { 2400.dp.toPx() }
    return remember(scope, maxPullPx, maxFlingVelocityPx) {
        ElasticOverscrollFactory(
            scope = scope,
            maxPullPx = maxPullPx,
            maxFlingVelocityPx = maxFlingVelocityPx,
        )
    }
}

private class ElasticOverscrollFactory(
    private val scope: CoroutineScope,
    private val maxPullPx: Float,
    private val maxFlingVelocityPx: Float,
) : OverscrollFactory {
    override fun createOverscrollEffect(): OverscrollEffect =
        ElasticOverscrollEffect(
            scope = scope,
            maxPullPx = maxPullPx,
            maxFlingVelocityPx = maxFlingVelocityPx,
        )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ElasticOverscrollFactory) return false
        return scope === other.scope &&
            maxPullPx == other.maxPullPx &&
            maxFlingVelocityPx == other.maxFlingVelocityPx
    }

    override fun hashCode(): Int {
        var result = System.identityHashCode(scope)
        result = 31 * result + maxPullPx.hashCode()
        result = 31 * result + maxFlingVelocityPx.hashCode()
        return result
    }
}

/**
 * Pure-translation elastic overscroll (zero stretch/scale deformation, critically damped settle).
 * Leftover fling momentum passes directly as [initialVelocity] into a single critically-damped
 * spring toward [Offset.Zero], giving smooth peak over-travel and glide-back without wobble.
 */
private class ElasticOverscrollEffect(
    private val scope: CoroutineScope,
    private val maxPullPx: Float,
    private val maxFlingVelocityPx: Float,
) : OverscrollEffect {

    private val overscrollOffset = Animatable(Offset.Zero, Offset.VectorConverter)

    private val settleSpec = spring<Offset>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 220f,
        visibilityThreshold = Offset(0.5f, 0.5f),
    )

    override val isInProgress: Boolean
        get() = overscrollOffset.isRunning ||
            abs(overscrollOffset.value.x) > 0.5f ||
            abs(overscrollOffset.value.y) > 0.5f

    private val layoutNode = object : Modifier.Node(), LayoutModifierNode {
        override fun MeasureScope.measure(
            measurable: Measurable,
            constraints: Constraints,
        ): MeasureResult {
            val placeable = measurable.measure(constraints)
            return layout(placeable.width, placeable.height) {
                placeable.placeRelativeWithLayer(0, 0) {
                    val offset = overscrollOffset.value
                    translationX = offset.x
                    translationY = offset.y
                }
            }
        }
    }

    override val node: DelegatableNode = layoutNode

    override fun applyToScroll(
        delta: Offset,
        source: NestedScrollSource,
        performScroll: (Offset) -> Offset,
    ): Offset {
        val current = overscrollOffset.value

        var pullBackX = 0f
        var pullBackY = 0f
        if (current.x != 0f && delta.x != 0f && sign(delta.x) != sign(current.x)) {
            val nextX = current.x + delta.x
            pullBackX = if (sign(nextX) != sign(current.x)) -current.x else delta.x
        }
        if (current.y != 0f && delta.y != 0f && sign(delta.y) != sign(current.y)) {
            val nextY = current.y + delta.y
            pullBackY = if (sign(nextY) != sign(current.y)) -current.y else delta.y
        }
        val pullBackConsumed = Offset(pullBackX, pullBackY)
        if (pullBackConsumed != Offset.Zero) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                overscrollOffset.snapTo(current + pullBackConsumed)
            }
        }

        val leftForScroll = delta - pullBackConsumed
        val scrolled = performScroll(leftForScroll)
        val leftover = leftForScroll - scrolled

        if (source == NestedScrollSource.UserInput && (abs(leftover.x) > 0.1f || abs(leftover.y) > 0.1f)) {
            val updated = overscrollOffset.value
            val targetX = computeElasticRubberBand(updated.x, leftover.x, maxPullPx)
            val targetY = computeElasticRubberBand(updated.y, leftover.y, maxPullPx)
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                overscrollOffset.snapTo(Offset(targetX, targetY))
            }
            // Leave downward pull at top unconsumed so Home 2-stage pull / pull-to-refresh keeps working.
            val consumeY = if (leftover.y < 0f) leftover.y else 0f
            return Offset(pullBackConsumed.x + scrolled.x + leftover.x, pullBackConsumed.y + scrolled.y + consumeY)
        }

        return pullBackConsumed + scrolled
    }

    override suspend fun applyToFling(
        velocity: Velocity,
        performFling: suspend (Velocity) -> Velocity,
    ) {
        val consumed = performFling(velocity)
        val leftoverVel = velocity - consumed
        val initVx = clampOverscrollVelocity(leftoverVel.x, maxFlingVelocityPx)
        val initVy = clampOverscrollVelocity(leftoverVel.y, maxFlingVelocityPx)

        if (overscrollOffset.value != Offset.Zero || initVx != 0f || initVy != 0f) {
            overscrollOffset.animateTo(
                targetValue = Offset.Zero,
                animationSpec = settleSpec,
                initialVelocity = Offset(initVx, initVy),
            )
        }
    }
}

/**
 * Coordinates elastic overscroll strictly on list content rows rather than
 * translating the whole page/header/artwork container.
 */
@Stable
class ElasticListOverscrollState internal constructor(
    internal val listState: LazyListState,
    internal val headerCount: Int,
    private val scope: CoroutineScope,
    private val maxPullPx: Float,
    private val maxFlingVelocityPx: Float,
) {
    internal val verticalAnim = Animatable(0f)

    internal val offsetY: Float
        get() = verticalAnim.value

    val factory: OverscrollFactory = object : OverscrollFactory {
        override fun createOverscrollEffect(): OverscrollEffect = ElasticContentOnlyOverscrollEffect(
            verticalAnim = verticalAnim,
            scope = scope,
            maxPullPx = maxPullPx,
            maxFlingVelocityPx = maxFlingVelocityPx,
        )

        override fun equals(other: Any?): Boolean =
            this === other || (other is OverscrollFactory && other.hashCode() == hashCode())

        override fun hashCode(): Int = System.identityHashCode(this@ElasticListOverscrollState)
    }
}

/**
 * Coordinates elastic overscroll strictly on grid content rows inside LazyVerticalGrid.
 */
@Stable
class ElasticGridOverscrollState internal constructor(
    internal val gridState: LazyGridState,
    internal val headerCount: Int,
    private val scope: CoroutineScope,
    private val maxPullPx: Float,
    private val maxFlingVelocityPx: Float,
) {
    internal val verticalAnim = Animatable(0f)

    internal val offsetY: Float
        get() = verticalAnim.value

    val factory: OverscrollFactory = object : OverscrollFactory {
        override fun createOverscrollEffect(): OverscrollEffect = ElasticContentOnlyOverscrollEffect(
            verticalAnim = verticalAnim,
            scope = scope,
            maxPullPx = maxPullPx,
            maxFlingVelocityPx = maxFlingVelocityPx,
        )

        override fun equals(other: Any?): Boolean =
            this === other || (other is OverscrollFactory && other.hashCode() == hashCode())

        override fun hashCode(): Int = System.identityHashCode(this@ElasticGridOverscrollState)
    }
}

@Composable
fun rememberElasticListOverscroll(
    listState: LazyListState,
    headerCount: Int = 0,
): ElasticListOverscrollState {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val maxPullPx = with(density) { 116.dp.toPx() }
    val maxFlingVelocityPx = with(density) { 2400.dp.toPx() }
    return remember(listState, headerCount, scope, maxPullPx, maxFlingVelocityPx) {
        ElasticListOverscrollState(
            listState = listState,
            headerCount = headerCount,
            scope = scope,
            maxPullPx = maxPullPx,
            maxFlingVelocityPx = maxFlingVelocityPx,
        )
    }
}

@Composable
fun rememberElasticGridOverscroll(
    gridState: LazyGridState,
    headerCount: Int = 0,
): ElasticGridOverscrollState {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val maxPullPx = with(density) { 116.dp.toPx() }
    val maxFlingVelocityPx = with(density) { 2400.dp.toPx() }
    return remember(gridState, headerCount, scope, maxPullPx, maxFlingVelocityPx) {
        ElasticGridOverscrollState(
            gridState = gridState,
            headerCount = headerCount,
            scope = scope,
            maxPullPx = maxPullPx,
            maxFlingVelocityPx = maxFlingVelocityPx,
        )
    }
}

/**
 * OverscrollEffect for vertical list-item bounce: NEVER translates the outer container vertically
 * so pinned hero artwork, titles, buttons, and top bars stay completely still. Nested horizontal
 * carousels (LazyRow) keep their own smooth horizontal rubber-band without affecting vertical items.
 */
private class ElasticContentOnlyOverscrollEffect(
    private val verticalAnim: Animatable<Float, *>,
    private val scope: CoroutineScope,
    private val maxPullPx: Float,
    private val maxFlingVelocityPx: Float,
) : OverscrollEffect {

    private val horizontalAnim = Animatable(0f)
    private var touchedVertical = false
    private var touchedHorizontal = false

    private val settleSpec = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 240f,
        visibilityThreshold = 0.5f,
    )

    override val isInProgress: Boolean
        get() = verticalAnim.isRunning ||
            horizontalAnim.isRunning ||
            abs(verticalAnim.value) > 0.5f ||
            abs(horizontalAnim.value) > 0.5f

    private val layoutNode = object : Modifier.Node(), LayoutModifierNode {
        override fun MeasureScope.measure(
            measurable: Measurable,
            constraints: Constraints,
        ): MeasureResult {
            val placeable = measurable.measure(constraints)
            return layout(placeable.width, placeable.height) {
                placeable.placeRelativeWithLayer(0, 0) {
                    translationX = horizontalAnim.value
                }
            }
        }
    }

    override val node: DelegatableNode = layoutNode

    override fun applyToScroll(
        delta: Offset,
        source: NestedScrollSource,
        performScroll: (Offset) -> Offset,
    ): Offset {
        val curX = horizontalAnim.value
        val curY = verticalAnim.value

        var pullBackX = 0f
        var pullBackY = 0f
        if (curX != 0f && delta.x != 0f && sign(delta.x) != sign(curX)) {
            val nextX = curX + delta.x
            pullBackX = if (sign(nextX) != sign(curX)) -curX else delta.x
            touchedHorizontal = true
        }
        if (curY != 0f && delta.y != 0f && sign(delta.y) != sign(curY)) {
            val nextY = curY + delta.y
            pullBackY = if (sign(nextY) != sign(curY)) -curY else delta.y
            touchedVertical = true
        }
        if (pullBackX != 0f) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                horizontalAnim.snapTo(curX + pullBackX)
            }
        }
        if (pullBackY != 0f) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                verticalAnim.snapTo(curY + pullBackY)
            }
        }
        val pullBackConsumed = Offset(pullBackX, pullBackY)
        val leftForScroll = delta - pullBackConsumed
        val scrolled = performScroll(leftForScroll)
        val leftover = leftForScroll - scrolled

        if (source == NestedScrollSource.UserInput) {
            if (abs(leftover.x) > 0.1f) {
                touchedHorizontal = true
                val targetX = computeElasticRubberBand(horizontalAnim.value, leftover.x, maxPullPx)
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    horizontalAnim.snapTo(targetX)
                }
            }
            if (abs(leftover.y) > 0.1f) {
                touchedVertical = true
                val targetY = computeElasticRubberBand(verticalAnim.value, leftover.y, maxPullPx)
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    verticalAnim.snapTo(targetY)
                }
            }
            if (abs(leftover.x) > 0.1f || abs(leftover.y) > 0.1f) {
                // Leave downward pull at top unconsumed so Home 2-stage pull / pull-to-refresh keeps working.
                val consumeY = if (leftover.y < 0f) leftover.y else 0f
                return Offset(pullBackX + scrolled.x + leftover.x, pullBackY + scrolled.y + consumeY)
            }
        }

        return pullBackConsumed + scrolled
    }

    override suspend fun applyToFling(
        velocity: Velocity,
        performFling: suspend (Velocity) -> Velocity,
    ) {
        val consumed = performFling(velocity)
        val leftoverVel = velocity - consumed
        val initVx = clampOverscrollVelocity(leftoverVel.x, maxFlingVelocityPx)
        val initVy = clampOverscrollVelocity(leftoverVel.y, maxFlingVelocityPx)

        val isHoriz = touchedHorizontal || abs(velocity.x) > abs(velocity.y)
        val isVert = touchedVertical || abs(velocity.y) > abs(velocity.x)
        touchedHorizontal = false
        touchedVertical = false

        if (isHoriz && (horizontalAnim.value != 0f || initVx != 0f)) {
            horizontalAnim.animateTo(
                targetValue = 0f,
                animationSpec = settleSpec,
                initialVelocity = initVx,
            )
        }
        if (isVert && (verticalAnim.value != 0f || initVy != 0f)) {
            verticalAnim.animateTo(
                targetValue = 0f,
                animationSpec = settleSpec,
                initialVelocity = initVy,
            )
        }
    }
}

/**
 * Applies RenderThread-only list-style elastic displacement & header-seam clipping to a
 * content item keyed by [itemKey]. Zero per-frame recomposition; headers remain pinned.
 */
fun Modifier.elasticListOverscrollItem(
    overscroll: ElasticListOverscrollState,
    itemKey: Any,
): Modifier = this
    .graphicsLayer {
        val oy = overscroll.offsetY
        if (abs(oy) < 0.25f) return@graphicsLayer
        val visible = overscroll.listState.layoutInfo.visibleItemsInfo
        if (visible.isEmpty()) return@graphicsLayer
        val headerCount = overscroll.headerCount
        var curIndex = -1
        var firstContentIndex = Int.MAX_VALUE
        var lastContentIndex = Int.MIN_VALUE
        for (i in visible.indices) {
            val info = visible[i]
            if (info.key == itemKey) curIndex = info.index
            if (info.index >= headerCount) {
                if (info.index < firstContentIndex) firstContentIndex = info.index
                if (info.index > lastContentIndex) lastContentIndex = info.index
            }
        }
        if (curIndex < headerCount || firstContentIndex > lastContentIndex) return@graphicsLayer
        translationY = computeListItemOverscrollOffsetPx(
            overscrollY = oy,
            itemIndex = curIndex,
            headerCount = headerCount,
            firstVisibleContentIndex = firstContentIndex,
            lastVisibleContentIndex = lastContentIndex,
        )
    }
    .drawWithContent {
        val oy = overscroll.offsetY
        if (oy >= 0f || overscroll.headerCount <= 0) {
            drawContent()
            return@drawWithContent
        }
        val visible = overscroll.listState.layoutInfo.visibleItemsInfo
        val headerCount = overscroll.headerCount
        var hasVisibleHeader = false
        var headerBottomPx = 0f
        var itemRestTopPx = 0f
        var curIndex = -1
        var firstContentIndex = Int.MAX_VALUE
        var lastContentIndex = Int.MIN_VALUE
        for (i in visible.indices) {
            val info = visible[i]
            if (info.index < headerCount) {
                hasVisibleHeader = true
                val b = (info.offset + info.size).toFloat()
                if (b > headerBottomPx) headerBottomPx = b
            } else {
                if (info.index < firstContentIndex) firstContentIndex = info.index
                if (info.index > lastContentIndex) lastContentIndex = info.index
                if (info.key == itemKey) {
                    curIndex = info.index
                    itemRestTopPx = info.offset.toFloat()
                }
            }
        }
        if (!hasVisibleHeader || curIndex < headerCount || firstContentIndex > lastContentIndex) {
            drawContent()
            return@drawWithContent
        }
        val dy = computeListItemOverscrollOffsetPx(
            overscrollY = oy,
            itemIndex = curIndex,
            headerCount = headerCount,
            firstVisibleContentIndex = firstContentIndex,
            lastVisibleContentIndex = lastContentIndex,
        )
        val clipTop = computeListItemTopClipPx(
            hasVisibleHeader = true,
            headerBottomPx = headerBottomPx,
            itemRestTopPx = itemRestTopPx,
            overscrollOffsetPx = dy,
        )
        if (clipTop > 0.5f) {
            clipRect(top = clipTop) {
                this@drawWithContent.drawContent()
            }
        } else {
            drawContent()
        }
    }

/**
 * Applies RenderThread-only list-style elastic displacement per grid row for LazyVerticalGrid items.
 */
fun Modifier.elasticGridOverscrollItem(
    overscroll: ElasticGridOverscrollState,
    itemKey: Any,
): Modifier = this.graphicsLayer {
    val oy = overscroll.offsetY
    if (abs(oy) < 0.25f) return@graphicsLayer
    val visible = overscroll.gridState.layoutInfo.visibleItemsInfo
    if (visible.isEmpty()) return@graphicsLayer
    val headerCount = overscroll.headerCount
    var curRow = -1
    var curIndex = -1
    var firstContentRow = Int.MAX_VALUE
    var lastContentRow = Int.MIN_VALUE
    for (i in visible.indices) {
        val info = visible[i]
        if (info.key == itemKey) {
            curIndex = info.index
            curRow = info.row
        }
        if (info.index >= headerCount && info.row >= 0) {
            if (info.row < firstContentRow) firstContentRow = info.row
            if (info.row > lastContentRow) lastContentRow = info.row
        }
    }
    if (curIndex < headerCount || curRow < 0 || firstContentRow > lastContentRow) return@graphicsLayer
    translationY = computeListItemOverscrollOffsetPx(
        overscrollY = oy,
        itemIndex = curRow,
        headerCount = 0,
        firstVisibleContentIndex = firstContentRow,
        lastVisibleContentIndex = lastContentRow,
    )
}
