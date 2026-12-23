package com.varun.obsidian.core.components

import android.animation.ValueAnimator
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.varun.obsidian.theme.obsidian

/** Shared neutral paint, rather than a shared one-size-fits-all page layout. */
@Composable
internal fun SkeletonBrush(animate: Boolean = true): Brush {
    val context = LocalContext.current
    val tokens = MaterialTheme.obsidian
    val motionAllowed = animate && if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ValueAnimator.areAnimatorsEnabled()
        else runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
        }.getOrDefault(false)
    val base = tokens.bgSurfaceElevated
    return if (motionAllowed) {
        val transition = rememberInfiniteTransition(label = "page_skeleton")
        val x by transition.animateFloat(-300f, 1600f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "page_skeleton_sweep")
        Brush.linearGradient(listOf(base, tokens.bgSurface, base), Offset(x, 0f), Offset(x + 360f, 180f))
    } else Brush.linearGradient(listOf(base, base))
}

internal fun Modifier.skeletonLoadingStatus(label: String = "Loading"): Modifier = semantics {
    contentDescription = label
    liveRegion = LiveRegionMode.Polite
}
