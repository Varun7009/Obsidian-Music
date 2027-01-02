package com.varun.obsidian.features.discovery

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.varun.obsidian.core.ui.backdropEffect
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint

internal fun GraphicsLayerScope.searchSoftFocus(radiusDp: Float) {
    renderEffect = if (Build.VERSION.SDK_INT >= 31 && radiusDp > 0.18f) {
        val radius = radiusDp * density
        BlurEffect(radius, radius, TileMode.Decal)
    } else null
}

// Matches Discover's translucent liquid glass action pills (DiscoveryReel.discoveryGlass).
private val glassStyle = HazeStyle(
    blurRadius = 22.dp,
    backgroundColor = Color.Transparent,
    tint = HazeTint(Color.White.copy(alpha = 0.08f)),
    noiseFactor = 0f,
    fallbackTint = HazeTint(Color(0x55777883)),
)

private val glassRim = Brush.linearGradient(
    0f to Color(0x66FFFFFF), 0.35f to Color(0x28FFFFFF),
    0.70f to Color(0x18FFFFFF), 1f to Color(0x48FFFFFF),
)
private val glassLight = Brush.verticalGradient(
    0f to Color(0x24FFFFFF), 0.35f to Color(0x0AFFFFFF),
    0.75f to Color(0x02FFFFFF), 1f to Color(0x12FFFFFF),
)

// The backdrop stays at header size throughout the animation. Only the outline moves.
// Transparent space around the lens gives the transient blur room to fall off.
@OptIn(ExperimentalHazeApi::class)
@Composable
internal fun DiscoverySearchGlass(
    backdrop: HazeState?,
    reducedEffects: Boolean,
    lens: () -> SearchLens,
    progress: () -> Float,
    modifier: Modifier = Modifier,
) {
    val hardware = LocalView.current.isHardwareAccelerated
    val refraction = remember(hardware, reducedEffects) {
        if (hardware && !reducedEffects && Build.VERSION.SDK_INT >= 33) SearchRefraction.create() else null
    }
    Box(
        modifier.graphicsLayer {
            alpha = searchPhase(progress(), 0.01f, 0.27f)
            searchSoftFocus(if (reducedEffects) 0f else searchMidMorphBlurDp(progress()) * 0.16f)
        }.drawWithCache {
            val path = Path()
            val stroke = Stroke(width = 0.85.dp.toPx())
            onDrawWithContent {
                val frame = lens()
                val left = frame.left * density
                val right = frame.right * density
                val radius = frame.height * density / 2f
                val top = center.y - radius
                val corner = CornerRadius(radius)
                val bounds = Rect(left, top, right, center.y + radius)
                path.reset()
                path.addRoundRect(RoundRect(bounds, corner))
                val lift = (frame.height - 48f).coerceAtLeast(0f)
                val shadowOffsetY = (2f + lift * 0.55f).dp.toPx()
                val shadowAlpha = (0.16f + (lift / 5.6f) * 0.14f).coerceIn(0.10f, 0.30f)
                // A soft contact shadow lifts as the glass swells toward the user and tucks in on arrival.
                drawRoundRect(Color.Black.copy(alpha = shadowAlpha), Offset(left, top + shadowOffsetY), bounds.size, corner)
                clipPath(path) {
                    this@onDrawWithContent.drawContent()
                    drawRect(Color.White.copy(alpha = if (backdrop != null && !reducedEffects) 0.12f else 0.18f))
                    drawRect(glassLight)
                }
                val inset = stroke.width * 0.5f
                drawRoundRect(
                    brush = glassRim, topLeft = Offset(left + inset, top + inset),
                    size = Size(bounds.width - stroke.width, bounds.height - stroke.width),
                    cornerRadius = CornerRadius(radius - inset), style = stroke,
                )
            }
        },
    ) {
        Box(
            Modifier.fillMaxSize()
                .then(if (refraction != null) Modifier.graphicsLayer {
                    val frame = lens()
                    renderEffect = refraction.effect(frame.left * density, frame.right * density,
                        size.height / 2f, frame.height * density / 2f)
                } else Modifier)
                .then(
                    if (backdrop != null && !reducedEffects) {
                        Modifier.backdropEffect(backdrop, glassStyle, useStyleFallback = true) {
                            inputScale = HazeInputScale.Fixed(0.5f)
                        }
                    } else Modifier.background(Color(0x44FFFFFF))
                )
        )
    }
}

private fun interface LensEffect {
    fun effect(left: Float, right: Float, centerY: Float, radius: Float): RenderEffect?
}

// Keep RuntimeShader references in an API-specific class. The common path draws the
// same clipped material and highlights on older devices or on shader compilation failure.
@RequiresApi(33)
private object SearchRefraction {
    private const val SOURCE = """
        uniform shader backdrop;
        uniform float4 lens;
        half4 main(float2 xy) {
            float r = lens.w;
            float2 axis = float2(clamp(xy.x, lens.x + r, max(lens.x + r, lens.y - r)), lens.z);
            float2 d = xy - axis;
            float n = length(d);
            float2 normal = d / max(n, 0.001);
            float edge = smoothstep(0.55, 1.0, n / r);
            float2 sampleAt = xy - normal * (0.22 * r * edge * edge);
            half4 c = backdrop.eval(sampleAt);
            float light = dot(normal, float2(-0.60, -0.80));
            float glint = pow(abs(light), 6.0) * edge * edge;
            c.rgb += half3(half(glint * (light > 0.0 ? 0.16 : 0.09))) * c.a;
            return c;
        }
    """

    fun create(): LensEffect? = runCatching {
        val shader = android.graphics.RuntimeShader(SOURCE)
        var lastL = Float.NaN
        var lastR = Float.NaN
        var lastY = Float.NaN
        var lastRad = Float.NaN
        var cached: RenderEffect? = null
        LensEffect { left, right, y, radius ->
            if (cached != null &&
                kotlin.math.abs(left - lastL) < 0.5f &&
                kotlin.math.abs(right - lastR) < 0.5f &&
                kotlin.math.abs(y - lastY) < 0.5f &&
                kotlin.math.abs(radius - lastRad) < 0.5f
            ) {
                return@LensEffect cached
            }
            lastL = left; lastR = right; lastY = y; lastRad = radius
            shader.setFloatUniform("lens", left, right, y, radius)
            android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "backdrop")
                .asComposeRenderEffect()
                .also { cached = it }
        }
    }.getOrNull()
}
