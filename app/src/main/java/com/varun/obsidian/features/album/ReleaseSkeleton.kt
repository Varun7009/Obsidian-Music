package com.varun.obsidian.features.album

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.varun.obsidian.core.components.SkeletonBrush
import com.varun.obsidian.core.components.detailBackGlass
import com.varun.obsidian.core.components.detailBackGlassSource
import com.varun.obsidian.core.components.pressableScale
import com.varun.obsidian.core.components.skeletonLoadingStatus
import com.varun.obsidian.core.components.tapHapticClickable
import com.varun.obsidian.core.utils.landscapeSafeHorizontalPadding
import com.varun.obsidian.theme.LocalBottomChromeClearance
import com.varun.obsidian.theme.ObsidianChrome
import dev.chrisbanes.haze.HazeState

internal object ReleaseGeometry {
    val actionSize = 50.dp
    val actionGap = 12.dp
    val actionTop = 16.dp
    val rowGutter = 20.dp
    val rowVertical = 8.dp
    val trackNumber = 28.dp
    val trackArt = 52.dp
    val trackArtRadius = 8.dp
    val textGap = 16.dp
    val titleMetadataGap = 3.dp
    val rowHeight = trackArt + rowVertical * 2

    fun heroHeight(width: Dp, height: Dp): Dp = (width / SLEEVE_RATIO).coerceAtMost(height * 0.60f)
    fun rowCount(available: Dp): Int = kotlin.math.ceil((available / rowHeight).coerceAtLeast(0f).toDouble()).toInt().coerceIn(1, 10)
}

/** The exact alignment shell used by the release header before and after the data arrives. */
@Composable
internal fun ReleaseHeaderFrame(artHeight: Dp, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxWidth()) {
        Spacer(Modifier.fillMaxWidth().height(artHeight + HEADER_DROP))
        Column(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            content = content,
        )
    }
}

@Composable
internal fun ReleaseDetailBackButton(
    onBack: () -> Unit,
    hazeState: HazeState,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.size(42.dp).detailBackGlass(hazeState)
            .pressableScale(hapticsEnabled = false)
            .tapHapticClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onBack
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = ObsidianChrome.detailInk, modifier = Modifier.size(22.dp))
    }
}

@Composable
internal fun ReleaseLoadingSkeleton(
    hazeState: HazeState,
    palette: AlbumArtworkPalette,
    withCredit: Boolean,
    withSaveAction: Boolean,
    onBack: (() -> Unit)? = null,
) {
    val brush = SkeletonBrush()
    val titleHeight = with(LocalDensity.current) { MaterialTheme.typography.headlineMedium.lineHeight.toDp() }
    val creditHeight = with(LocalDensity.current) { MaterialTheme.typography.titleMedium.lineHeight.toDp() }
    val metaHeight = with(LocalDensity.current) { MaterialTheme.typography.labelSmall.lineHeight.toDp() }
    val bottom = LocalBottomChromeClearance.current
    BoxWithConstraints(Modifier.fillMaxSize().background(palette.wash)) {
        val viewportHeight = maxHeight
        val artHeight = ReleaseGeometry.heroHeight(maxWidth, viewportHeight)
        Box(Modifier.fillMaxSize().detailBackGlassSource(hazeState)) {
            Box(
                Modifier.fillMaxWidth().height(artHeight).background(brush).drawWithContent {
                    drawContent()
                    drawRect(Brush.verticalGradient(
                        0.40f to Color.Transparent,
                        0.67f to palette.wash.copy(alpha = 0.3f),
                        1f to palette.wash,
                    ))
                }
            )
            LazyColumn(
                modifier = Modifier.fillMaxSize().landscapeSafeHorizontalPadding().skeletonLoadingStatus(),
                contentPadding = PaddingValues(bottom = bottom),
                userScrollEnabled = false,
            ) {
                item {
                    ReleaseHeaderFrame(artHeight) {
                        LoadingLine(brush, 0.58f, titleHeight, 15.dp, Modifier.padding(horizontal = HEADER_GUTTER))
                        if (withCredit) {
                            Spacer(Modifier.height(4.dp))
                            LoadingLine(brush, 0.32f, creditHeight, 11.dp)
                        }
                        Spacer(Modifier.height(5.dp))
                        LoadingLine(brush, 0.34f, metaHeight, 9.dp)
                        Spacer(Modifier.height(ReleaseGeometry.actionTop))
                        Row(horizontalArrangement = Arrangement.spacedBy(ReleaseGeometry.actionGap)) {
                            Box(Modifier.size(ReleaseGeometry.actionSize).background(brush, CircleShape))
                            Box(Modifier.size(width = 112.dp, height = ReleaseGeometry.actionSize).background(brush, CircleShape))
                            Box(Modifier.size(ReleaseGeometry.actionSize).background(brush, CircleShape))
                            if (withSaveAction) Box(Modifier.size(ReleaseGeometry.actionSize).background(brush, CircleShape))
                        }
                    }
                }
                items(ReleaseGeometry.rowCount(viewportHeight - artHeight - HEADER_DROP - bottom)) { index ->
                    ReleaseTrackPlaceholder(brush, index)
                }
            }
        }
        if (onBack != null) {
            ReleaseDetailBackButton(
                onBack, hazeState,
                Modifier.align(Alignment.TopStart).landscapeSafeHorizontalPadding()
                    .padding(start = 16.dp, top = 12.dp).zIndex(30f)
            )
        }
    }
}

@Composable
private fun LoadingLine(brush: Brush, widthFraction: Float, lineHeight: Dp, barHeight: Dp, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth(widthFraction).height(lineHeight), contentAlignment = Alignment.CenterStart) {
        Box(Modifier.fillMaxWidth().height(barHeight).background(brush, RoundedCornerShape(5.dp)))
    }
}

@Composable
private fun ReleaseTrackPlaceholder(brush: Brush, index: Int) {
    val firstHeight = with(LocalDensity.current) { MaterialTheme.typography.bodyLarge.lineHeight.toDp() }
    val secondHeight = with(LocalDensity.current) { MaterialTheme.typography.bodyMedium.lineHeight.toDp() }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = ReleaseGeometry.rowGutter, vertical = ReleaseGeometry.rowVertical),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(ReleaseGeometry.trackNumber)) {
            Box(Modifier.size(width = 10.dp, height = 9.dp).background(brush, RoundedCornerShape(4.dp)))
        }
        Box(Modifier.size(ReleaseGeometry.trackArt).background(brush, RoundedCornerShape(ReleaseGeometry.trackArtRadius)))
        Spacer(Modifier.width(ReleaseGeometry.textGap))
        Column(Modifier.weight(1f)) {
            LoadingLine(brush, if (index % 2 == 0) 0.75f else 0.57f, firstHeight, 12.dp)
            Spacer(Modifier.height(ReleaseGeometry.titleMetadataGap))
            LoadingLine(brush, 0.48f, secondHeight, 9.dp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) { Box(Modifier.size(14.dp).background(brush, CircleShape)) }
            Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) { Box(Modifier.size(14.dp).background(brush, CircleShape)) }
        }
    }
}
