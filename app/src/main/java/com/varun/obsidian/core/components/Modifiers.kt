package com.varun.obsidian.core.components

import com.varun.obsidian.theme.ObsidianChrome

import androidx.compose.animation.core.*
import androidx.compose.foundation.Indication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import com.varun.obsidian.core.ui.backdropEffect

/** Keep the existing outline-free Dark design; focus raises the light outline's contrast. */
internal fun Modifier.lightChromeOutline(shape: Shape, emphasized: Boolean = false): Modifier =
    if (ObsidianChrome.lightMode) border(
        width = if (emphasized) 1.dp else 0.75.dp,
        color = ObsidianChrome.lightInk.copy(alpha = if (emphasized) 0.38f else 0.16f),
        shape = shape
    ) else this

fun Modifier.obsidianCard(): Modifier = composed {
    this
        .clip(RoundedCornerShape(16.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant)
}

/** Pulse only after Compose accepts a click. A drag cancelled by a scrolling parent is silent. */
fun Modifier.tapHapticClickable(
    enabled: Boolean = true,
    onClickLabel: String? = null,
    role: Role? = null,
    hapticProfile: HapticProfile = HapticProfile.TAP,
    onClick: () -> Unit,
): Modifier = composed {
    val performHaptic = rememberObsidianHaptics()
    clickable(enabled = enabled, onClickLabel = onClickLabel, role = role) {
        performHaptic(hapticProfile)
        onClick()
    }
}

fun Modifier.tapHapticClickable(
    interactionSource: MutableInteractionSource?,
    indication: Indication?,
    enabled: Boolean = true,
    onClickLabel: String? = null,
    role: Role? = null,
    hapticProfile: HapticProfile = HapticProfile.TAP,
    onClick: () -> Unit,
): Modifier = composed {
    val performHaptic = rememberObsidianHaptics()
    clickable(interactionSource, indication, enabled, onClickLabel, role) {
        performHaptic(hapticProfile)
        onClick()
    }
}

fun Modifier.obsidianClickable(onClick: () -> Unit): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    pressableScale(hapticsEnabled = false)
        .tapHapticClickable(
            interactionSource = interactionSource,
            indication = null,
            onClick = onClick,
        )
}


fun Modifier.shimmer(): Modifier = composed {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val translateAnim by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1000f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmer_translate"
    )
    val color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)
    val shimmerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f)
    
    val brush = Brush.linearGradient(
        colors = listOf(color, shimmerColor, color),
        start = Offset(translateAnim - 200f, translateAnim - 200f),
        end = Offset(translateAnim, translateAnim)
    )
    
    this.background(brush)
}

// Pre-allocated constants to avoid recreation on every frame
internal val GlassBorderBrush = Brush.linearGradient(
    colors = listOf(
        Color.White.copy(alpha = 0.25f),
        Color.White.copy(alpha = 0.03f)
    )
)

internal val GlassFallbackColor = Color(0xFF101218).copy(alpha = 0.92f)
internal val GlassBackgroundColor = Color(0xFF0B0C10).copy(alpha = 0.60f)
internal val GlassTintColor = Color(0xFF0B0C10).copy(alpha = 0.42f)

private val MinimalBarBorderBrush = Brush.linearGradient(
    colors = listOf(
        Color.White.copy(alpha = 0.12f),
        Color.White.copy(alpha = 0.02f)
    )
)
private val MinimalBarFallbackColor = Color(0xFF08080A).copy(alpha = 0.94f)
private val MinimalBarBackgroundColor = Color.Black.copy(alpha = 0.72f)
private val MinimalBarTintColor = Color.White.copy(alpha = 0.03f)

/**
 * Flicker-free obsidian glass effect.
 * 
 * Uses pre-allocated static HazeStyle and border brush so that the GPU RenderEffect
 * is never torn down and recreated on recomposition frames.
 */
@Composable
internal fun rememberObsidianGlassStyle(blurRadius: Dp = 25.dp): HazeStyle = remember(blurRadius) {
    HazeStyle(
        blurRadius = blurRadius,
        backgroundColor = GlassBackgroundColor,
        tint = HazeTint(GlassTintColor),
        noiseFactor = 0.08f
    )
}

@Composable
fun Modifier.obsidianGlassEffect(hazeState: HazeState?, shape: Shape, blurRadius: Dp = 25.dp): Modifier {
    val style = rememberObsidianGlassStyle(blurRadius)
    
    var modifier = this.clip(shape)

    modifier = if (hazeState != null) {
        modifier.backdropEffect(state = hazeState, style = style)
    } else {
        modifier.background(GlassFallbackColor)
    }

    return modifier.border(1.dp, GlassBorderBrush, shape)
}

/**
 * Minimal neutral black-obsidian glass effect with zero colored tint for nav/mini-player bars.
 */
@Composable
fun Modifier.obsidianMinimalGlassEffect(
    hazeState: HazeState?,
    shape: Shape,
    blurRadius: Dp = 25.dp,
    blurEnabledProvider: () -> Boolean = { true },
    useDetailTint: Boolean = false,
): Modifier {
    val lightMode = ObsidianChrome.lightMode
    val detailTint = com.varun.obsidian.theme.LocalMiniPlayerDetailTint.current
    val lightBase = detailTint.takeIf { useDetailTint && it != Color.Unspecified } ?: ObsidianChrome.lightBase
    val fallback = ObsidianChrome.neutral(MinimalBarFallbackColor, lightBase.copy(alpha = 0.98f))
    val fill = ObsidianChrome.neutral(MinimalBarBackgroundColor, lightBase.copy(alpha = 0.91f))
    val sheen = ObsidianChrome.neutral(MinimalBarTintColor, Color.White.copy(alpha = 0.07f))
    val border = if (lightMode) Brush.linearGradient(
        listOf(Color.White.copy(alpha = 0.92f), ObsidianChrome.lightInk.copy(alpha = 0.105f))
    ) else MinimalBarBorderBrush
    val style = remember(blurRadius, lightMode, lightBase) {
        HazeStyle(
            blurRadius = blurRadius,
            backgroundColor = fill,
            tint = HazeTint(sheen),
            noiseFactor = 0.05f,
            fallbackTint = HazeTint(fallback),
        )
    }

    var modifier = this.clip(shape)

    modifier = if (hazeState != null) {
        modifier.backdropEffect(state = hazeState, style = style) {
            inputScale = dev.chrisbanes.haze.HazeInputScale.Fixed(0.5f)
            blurEnabled = blurEnabledProvider()
            canDrawArea = { blurEnabledProvider() }
        }
    } else {
        modifier.background(fallback)
    }

    // Haze's temporary texture can be darker or more saturated than its fallback.
    // A final translucent wash keeps icon contrast stable without dropping the blur.
    if (lightMode) modifier = modifier.background(lightBase.copy(alpha = ObsidianChrome.lightDockStabilizer.alpha))
    return modifier.border(0.75.dp, border, shape)
}

/**
 * Lighter, highly translucent glass effect for small buttons.
 */
@Composable
fun Modifier.lightObsidianGlassEffect(hazeState: HazeState?, shape: Shape, blurRadius: Dp = 20.dp): Modifier {
    val style = remember(blurRadius) {
        HazeStyle(
            blurRadius = blurRadius,
            backgroundColor = Color.White.copy(alpha = 0.15f),
            tint = HazeTint(Color.White.copy(alpha = 0.05f)),
            noiseFactor = 0.05f
        )
    }
    
    var modifier = this.clip(shape)

    modifier = if (hazeState != null) {
        modifier.backdropEffect(state = hazeState, style = style)
    } else {
        modifier.background(Color.White.copy(alpha = 0.15f))
    }

    return modifier.border(1.dp, GlassBorderBrush, shape)
}

fun Modifier.fadingEdge(brush: Brush) = this.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithContent {
    drawContent()
    drawRect(brush = brush, blendMode = BlendMode.DstIn)
}
