package com.varun.obsidian.core.components

import com.varun.obsidian.theme.ObsidianChrome
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.varun.obsidian.core.ui.backdropSource
import com.varun.obsidian.core.ui.detailBackdropPreview
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource

private object DetailBackPageLayer

@Composable
private fun supportsLiveDetailBlur() =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && LocalView.current.isHardwareAccelerated

/** The arrow samples only the artwork and scrolling content, never its own foreground. */
internal fun Modifier.detailBackGlassSource(backdrop: HazeState): Modifier = composed {
    if (supportsLiveDetailBlur()) {
        this.hazeSource(backdrop, zIndex = 0f, key = DetailBackPageLayer)
    } else {
        this.backdropSource(backdrop, retainPreview = true)
    }
}

@Composable
@OptIn(ExperimentalHazeApi::class)
internal fun Modifier.detailBackGlass(backdrop: HazeState? = null): Modifier {
    val liveStyle = remember {
        HazeStyle(
            // Used only behind transparent source pixels; not a tint over the artwork.
            backgroundColor = Color.Black,
            tints = emptyList(),
            blurRadius = 19.dp,
            noiseFactor = 0f,
            fallbackTint = HazeTint(Color.Transparent),
        )
    }
    val face = when {
        backdrop == null -> Modifier.background(Color(0x80303946), CircleShape)
        supportsLiveDetailBlur() -> Modifier.hazeEffect(backdrop, liveStyle) {
            // This dedicated small surface does not depend on the app's broad effects shortcut.
            blurEnabled = true
            inputScale = HazeInputScale.Fixed(0.65f)
            canDrawArea = { area -> area.key === DetailBackPageLayer }
        }
        else -> Modifier.detailBackdropPreview(backdrop)
    }
    return this.clip(CircleShape).then(face).then(
        if (ObsidianChrome.lightMode) Modifier.background(ObsidianChrome.lightBase.copy(alpha = 0.85f), CircleShape) else Modifier
    )
}
