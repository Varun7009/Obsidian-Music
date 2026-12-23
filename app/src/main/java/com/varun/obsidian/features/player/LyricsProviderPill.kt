package com.varun.obsidian.features.player

import androidx.activity.compose.BackHandler
import com.varun.obsidian.core.music.lyrics.LyricsProviderState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varun.obsidian.core.music.lyrics.LyricsSource
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.HazeInputScale
import com.varun.obsidian.core.ui.backdropEffect
import com.varun.obsidian.core.ui.LocalHazeState

/**
 * High-performance, spring-animated frosted glass lyrics provider selector pill.
 * Expands into a full provider selection card and collapses with zero layout thrash.
 *
 * @param currentSource The provider the user has selected (may differ from displaySource during loading).
 * @param displaySource The provider whose lyrics are ACTUALLY on screen. This is highlighted in the list.
 * @param states Per-provider fetch state map.
 * @param isLoading Whether any lyrics request is in flight.
 */
@Composable
fun LyricsProviderPill(
    currentSource: LyricsSource?,
    displaySource: LyricsSource? = currentSource,
    states: Map<LyricsSource, LyricsProviderState>,
    isExpanded: Boolean,
    isLoading: Boolean = false,
    onExpandedChange: (Boolean) -> Unit,
    onSelectSource: (LyricsSource) -> Unit,
    onRefreshAll: (() -> Unit)? = null,
    artworkUri: String? = null,
    hazeState: HazeState? = LocalHazeState.current,
    modifier: Modifier = Modifier
) {
    if (isExpanded) {
        BackHandler { onExpandedChange(false) }
    }

    var pendingCollapseSource by remember { mutableStateOf<LyricsSource?>(null) }
    LaunchedEffect(isExpanded) {
        if (!isExpanded) pendingCollapseSource = null
    }
    LaunchedEffect(pendingCollapseSource, currentSource, displaySource, states) {
        val pending = pendingCollapseSource ?: return@LaunchedEffect
        val pendingState = states[pending]
        if (pendingState == LyricsProviderState.FOUND && (displaySource == pending || currentSource == pending)) {
            pendingCollapseSource = null
            onExpandedChange(false)
        } else if (pendingState == LyricsProviderState.NOT_FOUND || pendingState == LyricsProviderState.UNAVAILABLE) {
            pendingCollapseSource = null
        }
    }

    val effectiveHazeState = hazeState ?: LocalHazeState.current
    val config = LocalConfiguration.current
    val expandedWidth = (config.screenWidthDp.dp - 32.dp).coerceIn(264.dp, 336.dp)
    val expandedHeight = (config.screenHeightDp.dp - 136.dp).coerceIn(210.dp, 384.dp)
    val collapsedWidth = if (((displaySource ?: currentSource)?.label?.length ?: 0) > 13) 196.dp else 172.dp

    val hazeStyle = remember(isExpanded) {
        HazeStyle(
            blurRadius = 24.dp,
            backgroundColor = Color.Transparent,
            tints = listOf(HazeTint(Color.White.copy(alpha = if (isExpanded) 0.08f else 0.06f))),
            noiseFactor = 0f,
            fallbackTint = HazeTint(Color.Transparent)
        )
    }

    val widthAnim by animateDpAsState(
        targetValue = if (isExpanded) expandedWidth else collapsedWidth,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow),
        label = "pillWidth"
    )
    val heightAnim by animateDpAsState(
        targetValue = if (isExpanded) expandedHeight else 40.dp,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow),
        label = "pillHeight"
    )
    val cornerAnim by animateDpAsState(
        targetValue = if (isExpanded) 24.dp else 20.dp,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow),
        label = "pillCorner"
    )
    val expandProgress by animateFloatAsState(
        targetValue = if (isExpanded) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow),
        label = "pillProgress"
    )

    val pillShape = remember(cornerAnim) { RoundedCornerShape(cornerAnim) }
    val directionalSheenGradient = remember {
        Brush.verticalGradient(
            listOf(
                Color.White.copy(alpha = 0.12f),
                Color.Transparent
            )
        )
    }

    val morphSettledState = LocalPlayerMorphSettled.current
    val buttonsBlurActiveState = LocalPlayerButtonsBlurActive.current
    Box(
        modifier = modifier
            .size(width = widthAnim, height = heightAnim)
            .clip(pillShape)
            .then(
                if (effectiveHazeState != null) {
                    Modifier.backdropEffect(
                        state = effectiveHazeState,
                        style = hazeStyle,
                        useStyleFallback = true,
                    ) {
                        val active = buttonsBlurActiveState?.value ?: (morphSettledState?.value ?: true)
                        inputScale = HazeInputScale.Fixed(0.5f)
                        blurEnabled = active
                        canDrawArea = { active }
                    }
                } else Modifier
            )
            .background(Color(0xFF141622).copy(alpha = if (isExpanded) 0.65f else 0.42f), pillShape)
            .background(directionalSheenGradient, pillShape),
        contentAlignment = Alignment.Center
    ) {
        val activeFetchCount = states.values.count { it == LyricsProviderState.FETCHING }
        val collapsedAlpha = (1f - expandProgress * 3.5f).coerceIn(0f, 1f)
        if (collapsedAlpha > 0.01f) {
            CollapsedPillView(
                currentSource = displaySource ?: currentSource,
                isLoading = isLoading || (currentSource != null && states[currentSource] == LyricsProviderState.FETCHING),
                alpha = collapsedAlpha,
                enabled = !isExpanded && collapsedAlpha > 0.6f,
                onClick = { onExpandedChange(true) }
            )
        }

        val expandedAlpha = ((expandProgress - 0.25f) / 0.75f).coerceIn(0f, 1f)
        if (expandedAlpha > 0.01f) {
            ExpandedProviderListView(
                currentSource = currentSource,
                displaySource = displaySource,
                states = states,
                alpha = expandedAlpha,
                isExpanded = isExpanded,
                isRefreshingAll = isLoading && activeFetchCount > 0,
                onSelectSource = { source ->
                    val state = states[source] ?: LyricsProviderState.NOT_FETCHED
                    onSelectSource(source)
                    if (state == LyricsProviderState.FOUND) {
                        pendingCollapseSource = null
                        onExpandedChange(false)
                    } else {
                        pendingCollapseSource = source
                    }
                },
                onRefreshAll = onRefreshAll,
                onCollapse = { onExpandedChange(false) }
            )
        }
    }
}

@Composable
private fun CollapsedPillView(
    currentSource: LyricsSource?,
    isLoading: Boolean,
    alpha: Float,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { this.alpha = alpha }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                onClick = onClick
            )
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        val label = currentSource?.label ?: "Lyrics Provider"
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                letterSpacing = 0.2.sp
            ),
            color = Color.White.copy(alpha = 0.95f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        if (currentSource?.wordSynced == true) {
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "SYNC",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f))
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            )
        }
        Spacer(modifier = Modifier.width(6.dp))
        if (isLoading) {
            CircularProgressIndicator(
                color = Color.White.copy(alpha = 0.7f),
                strokeWidth = 1.5.dp,
                modifier = Modifier.size(12.dp)
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowUp,
                contentDescription = "Change Lyrics Provider",
                tint = Color.White.copy(alpha = 0.85f),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun ExpandedProviderListView(
    currentSource: LyricsSource?,
    displaySource: LyricsSource?,
    states: Map<LyricsSource, LyricsProviderState>,
    alpha: Float,
    isExpanded: Boolean,
    isRefreshingAll: Boolean,
    onSelectSource: (LyricsSource) -> Unit,
    onRefreshAll: (() -> Unit)?,
    onCollapse: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { this.alpha = alpha }
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = isExpanded && alpha > 0.6f,
                        onClick = onCollapse
                    )
            ) {
                Text(
                    text = "Lyrics Provider",
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    ),
                    color = Color.White
                )
                Text(
                    text = "Tap any source to search & switch",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                    color = Color.White.copy(alpha = 0.55f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (isRefreshingAll) {
                CircularProgressIndicator(
                    color = Color.White.copy(alpha = 0.7f),
                    strokeWidth = 1.6.dp,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.12f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = isExpanded && alpha > 0.6f,
                        onClick = onCollapse
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "Collapse",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            LyricsSource.offered.forEach { source ->
                val state = states[source] ?: LyricsProviderState.NOT_FETCHED
                val isSelected = source == currentSource
                // isDisplaying: this provider's lyrics are ACTUALLY on screen right now
                val isDisplaying = source == (displaySource ?: currentSource)
                ProviderItemRow(
                    source = source,
                    isCurrent = isSelected,
                    isDisplaying = isDisplaying,
                    state = state,
                    onSelect = { onSelectSource(source) }
                )
            }
        }
    }
}

@Composable
private fun ProviderItemRow(
    source: LyricsSource,
    isCurrent: Boolean,
    isDisplaying: Boolean,
    state: LyricsProviderState,
    onSelect: () -> Unit
) {
    val isEnabled = !isCurrent
    val rowShape = RoundedCornerShape(12.dp)
    // isCurrent = user's selected source; isDisplaying = actually showing on screen.
    // Border: primary for selected, green-tinted for displaying-but-not-selected.
    val rowBorder = when {
        isCurrent -> Modifier.border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.85f), rowShape)
        isDisplaying -> Modifier.border(1.dp, Color(0xFF4ADE80).copy(alpha = 0.6f), rowShape)
        else -> Modifier
    }
    val rowBg = when {
        isCurrent -> MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
        isDisplaying -> Color(0xFF4ADE80).copy(alpha = 0.07f)
        else -> Color.White.copy(alpha = 0.04f)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .then(rowBorder)
            .background(rowBg)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = isEnabled,
                onClick = onSelect
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = source.label,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = if (isCurrent || isDisplaying) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 14.sp
                    ),
                    color = if (isCurrent || isDisplaying) Color.White else Color.White.copy(alpha = if (isEnabled) 0.9f else 0.4f)
                )
                if (isCurrent) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "ACTIVE",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.25f))
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                } else if (isDisplaying) {
                    // Provider whose lyrics are visible but user hasn't explicitly chosen it
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "SHOWING",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = Color(0xFF4ADE80),
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xFF4ADE80).copy(alpha = 0.18f))
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
                if (source.wordSynced) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "SYNC",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = if (isCurrent) MaterialTheme.colorScheme.primary else Color(0xFF60A5FA),
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background((if (isCurrent) MaterialTheme.colorScheme.primary else Color(0xFF60A5FA)).copy(alpha = 0.15f))
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
            }
            val statusDetail = when {
                isCurrent -> "Currently active provider"
                isDisplaying -> "Lyrics loaded • Tap to make active"
                state == LyricsProviderState.FOUND -> "Saved in memory • Tap to view"
                state == LyricsProviderState.FETCHING -> "Searching provider..."
                state == LyricsProviderState.NOT_FOUND -> "Not found • Tap to retry"
                state == LyricsProviderState.UNAVAILABLE -> "Unavailable • Tap to retry"
                else -> source.detail
            }
            Text(
                text = statusDetail,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                color = if (isCurrent || isDisplaying) Color.White.copy(alpha = 0.75f) else Color.White.copy(alpha = 0.45f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        ProviderStatusIcon(state = state, isCurrent = isCurrent, isDisplaying = isDisplaying)
    }
}

@Composable
private fun ProviderStatusIcon(
    state: LyricsProviderState,
    isCurrent: Boolean,
    isDisplaying: Boolean = false
) {
    when {
        state == LyricsProviderState.FETCHING -> {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 2.dp,
                modifier = Modifier.size(18.dp)
            )
        }
        isCurrent -> {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "Active",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
        }
        isDisplaying -> {
            // Green check: this provider's lyrics are on screen (auto-selected or fallback)
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "Showing",
                tint = Color(0xFF4ADE80),
                modifier = Modifier.size(18.dp)
            )
        }
        state == LyricsProviderState.FOUND -> {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "Found",
                tint = Color(0xFF4ADE80).copy(alpha = 0.7f),
                modifier = Modifier.size(18.dp)
            )
        }
        state == LyricsProviderState.NOT_FOUND -> {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Not Found",
                tint = Color.White.copy(alpha = 0.35f),
                modifier = Modifier.size(16.dp)
            )
        }
        state == LyricsProviderState.UNAVAILABLE -> {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Unavailable",
                tint = Color(0xFFF87171).copy(alpha = 0.7f),
                modifier = Modifier.size(16.dp)
            )
        }
        else -> {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = "Available to search",
                tint = Color.White.copy(alpha = 0.4f),
                modifier = Modifier.size(16.dp)
            )
        }
    }
}
