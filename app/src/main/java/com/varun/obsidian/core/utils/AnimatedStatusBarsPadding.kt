package com.varun.obsidian.core.utils

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.platform.LocalConfiguration
import kotlin.math.roundToInt

internal fun clampAnimatedTopPaddingPx(value: Float): Int =
    if (value.isFinite()) value.roundToInt().coerceAtLeast(0) else 0

fun Modifier.animatedStatusBarsPadding(): Modifier = composed {
    windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top))
}

/**
 * Adds horizontal insets for camera cutouts and side navigation bars in landscape
 * while evaluating to 0.dp on standard portrait phone displays.
 */
fun Modifier.landscapeSafeHorizontalPadding(): Modifier = composed {
    windowInsetsPadding(WindowInsets.displayCutout.union(WindowInsets.navigationBars).only(WindowInsetsSides.Horizontal))
}

@Composable
fun isLandscapeViewport(): Boolean {
    val config = LocalConfiguration.current
    return config.screenWidthDp > config.screenHeightDp
}
