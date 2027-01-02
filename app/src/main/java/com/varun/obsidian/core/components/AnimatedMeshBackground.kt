package com.varun.obsidian.core.components

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.PowerManager
import androidx.annotation.RequiresApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.palette.graphics.Palette
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.lang.annotations.Language
import com.varun.obsidian.core.playback.boundedLruMap
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toArgb
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

@Language("AGSL")
private const val FLUID_SHADER = """
    uniform float2 resolution;
    uniform float time;
    layout(color) uniform half4 color1;
    layout(color) uniform half4 color2;
    layout(color) uniform half4 color3;
    layout(color) uniform half4 color4;

    half4 main(in float2 fragCoord) {
        float2 uv = fragCoord / resolution.xy;
        float2 p = uv * 2.0 - 1.0;

        p.x += sin(time * 0.3 + p.y * 2.0) * 0.4;
        p.y += cos(time * 0.4 + p.x * 2.5) * 0.4;
        p.x += cos(time * 0.2 + p.y * 1.5) * 0.2;

        float d1 = length(p - float2(-0.8 + sin(time*0.5)*0.3, -0.8 + cos(time*0.4)*0.3));
        float d2 = length(p - float2(0.8 + cos(time*0.6)*0.3, -0.8 + sin(time*0.5)*0.3));
        float d3 = length(p - float2(-0.8 + cos(time*0.7)*0.3, 0.8 + sin(time*0.6)*0.3));
        float d4 = length(p - float2(0.8 + sin(time*0.4)*0.3, 0.8 + cos(time*0.7)*0.3));

        float w1 = 1.0 / pow(d1 + 0.1, 2.0);
        float w2 = 1.0 / pow(d2 + 0.1, 2.0);
        float w3 = 1.0 / pow(d3 + 0.1, 2.0);
        float w4 = 1.0 / pow(d4 + 0.1, 2.0);

        float sum = w1 + w2 + w3 + w4;

        return (color1 * w1 + color2 * w2 + color3 * w3 + color4 * w4) / sum;
    }
"""

/**
 * Process-wide palette cache. Extracting a Palette requires decoding artwork; the
 * same artwork URL is requested by multiple surfaces (player, mini-player morph,
 * transition snapshots), so each URL is decoded and quantized exactly once per process.
 */
private val paletteCache = boundedLruMap<String, Array<Color>>(128)

/**
 * Elegant dark monochrome fallback for uninitialized / artwork-less state:
 * Luminous silver, steel, and graphite tones with depth.
 */
private val MONO_MESH = arrayOf(
    Color(0xFF2E2E36), Color(0xFF50505A), Color(0xFF1E1E24), Color(0xFF121216)
)

/**
 * Caps HSL lightness so bright/white/pastel album art stays rich and moody behind white player UI.
 * Dark and mid-tone colors pass through untouched.
 */
internal fun clampMeshLuminance(rgb: Int, maxLightness: Float = 0.42f): Int {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(rgb, hsl)
    if (hsl[2] <= maxLightness) return rgb
    hsl[2] = maxLightness
    return ColorUtils.HSLToColor(hsl)
}

/**
 * Extracts 4 accurate, visually distinct colors directly present in the artwork.
 * - For color artwork: identifies the true dominant, vibrant, and atmospheric tones without foreign fallbacks.
 * - For black & white / grayscale artwork: identifies the actual luminance spectrum to create a rich,
 *   flowing liquid monochrome gradient (silver mist, slate, steel, and deep onyx) instead of flat black.
 */
private fun extractAccurateMeshColors(bitmap: Bitmap): Array<Color> {
    val palette = Palette.from(bitmap)
        .maximumColorCount(32)
        .clearFilters()
        .generate()

    val swatches = palette.swatches
    if (swatches.isEmpty()) {
        return MONO_MESH
    }

    val totalPopulation = swatches.sumOf { it.population.toLong() }.coerceAtLeast(1L)
    val weightedSaturation = swatches.sumOf { (it.hsl[1] * it.population).toDouble() } / totalPopulation
    val maxSaturation = swatches.maxOfOrNull { it.hsl[1] } ?: 0f

    // 1. Detect genuine Black & White / Grayscale / Monochromatic artwork
    val isMonochrome = weightedSaturation < 0.08 && maxSaturation < 0.14

    if (isMonochrome) {
        val sortedByL = swatches.sortedBy { it.hsl[2] }
        val minL = sortedByL.first().hsl[2]
        val maxL = sortedByL.last().hsl[2]

        fun findClosestSwatch(targetL: Float): Int {
            return sortedByL.minByOrNull { abs(it.hsl[2] - targetL) }?.rgb
                ?: ColorUtils.HSLToColor(floatArrayOf(0f, 0f, targetL))
        }

        val targetL1 = (maxL * 0.48f).coerceIn(0.32f, 0.42f)
        val targetL2 = (minL + (maxL - minL) * 0.35f).coerceIn(0.24f, 0.33f)
        val targetL3 = (minL + (maxL - minL) * 0.18f).coerceIn(0.15f, 0.23f)
        val targetL4 = (minL * 0.90f).coerceIn(0.08f, 0.14f)

        return arrayOf(
            Color(clampMeshLuminance(findClosestSwatch(targetL1), 0.42f)),
            Color(clampMeshLuminance(findClosestSwatch(targetL2), 0.34f)),
            Color(clampMeshLuminance(findClosestSwatch(targetL3), 0.24f)),
            Color(clampMeshLuminance(findClosestSwatch(targetL4), 0.15f))
        )
    }

    // 2. Chromatic artwork: Extract true distinct colors from the artwork pixels
    val sortedSwatches = swatches.sortedByDescending { swatch ->
        val sat = swatch.hsl[1]
        val light = swatch.hsl[2]
        val lightnessScore = when {
            light < 0.08f -> 0.15f
            light > 0.92f -> 0.20f
            light in 0.25f..0.75f -> 1.0f
            else -> 0.65f
        }
        swatch.population * (sat * sat + 0.15f) * lightnessScore
    }

    fun isDistinct(rgb1: Int, rgb2: Int): Boolean {
        val hsl1 = FloatArray(3).also { ColorUtils.colorToHSL(rgb1, it) }
        val hsl2 = FloatArray(3).also { ColorUtils.colorToHSL(rgb2, it) }
        val hueDiff = abs(hsl1[0] - hsl2[0]).let { min(it, 360f - it) }
        val lightDiff = abs(hsl1[2] - hsl2[2])
        return hueDiff >= 26f || (hueDiff >= 14f && lightDiff >= 0.22f) || lightDiff >= 0.32f
    }

    val chosenRgbs = mutableListOf<Int>()

    // Priority 1: Primary vibrant / dominant hero color
    val heroRgb = palette.vibrantSwatch?.rgb
        ?: palette.dominantSwatch?.rgb
        ?: sortedSwatches.firstOrNull()?.rgb
        ?: 0xFF2B1B54.toInt()
    chosenRgbs.add(heroRgb)

    // Priority 2: Distinct colors present in the artwork
    for (swatch in sortedSwatches) {
        if (chosenRgbs.all { isDistinct(it, swatch.rgb) }) {
            chosenRgbs.add(swatch.rgb)
            if (chosenRgbs.size == 4) break
        }
    }

    // Priority 3: If fewer than 4 distinct swatches exist (e.g. monochromatic or dual-tone artwork),
    // derive harmonic highlight and depth tones within the artwork's own hue family
    val baseHsl = FloatArray(3).also { ColorUtils.colorToHSL(heroRgb, it) }

    while (chosenRgbs.size < 4) {
        when (chosenRgbs.size) {
            1 -> {
                val lightTone = ColorUtils.HSLToColor(floatArrayOf(
                    baseHsl[0],
                    baseHsl[1].coerceAtLeast(0.40f),
                    (baseHsl[2] + 0.16f).coerceIn(0.28f, 0.42f)
                ))
                chosenRgbs.add(lightTone)
            }
            2 -> {
                val secondaryHsl = FloatArray(3).also { ColorUtils.colorToHSL(chosenRgbs[1], it) }
                val midTone = ColorUtils.HSLToColor(floatArrayOf(
                    (secondaryHsl[0] + 18f) % 360f,
                    secondaryHsl[1].coerceIn(0.35f, 0.85f),
                    (secondaryHsl[2] * 0.75f).coerceIn(0.20f, 0.45f)
                ))
                chosenRgbs.add(midTone)
            }
            3 -> {
                val deepTone = ColorUtils.HSLToColor(floatArrayOf(
                    baseHsl[0],
                    baseHsl[1].coerceIn(0.25f, 0.65f),
                    0.12f
                ))
                chosenRgbs.add(deepTone)
            }
        }
    }

    return Array(4) { Color(clampMeshLuminance(chosenRgbs[it], 0.42f)) }
}

/**
 * Computes 4 corner-aware ambient glow colors (top-left, top-right, bottom-left, bottom-right)
 * from a downsampled ARGB pixel buffer, tuned like YouTube Ambient Mode: gently boosted chroma
 * for chromatic frames and capped lightness so bright video flashes never wash out white player UI.
 */
internal fun extractAmbientQuadrantColors(
    argbPixels: IntArray,
    width: Int,
    height: Int,
): List<Color>? {
    if (width <= 0 || height <= 0 || argbPixels.size < width * height) return null
    val halfW = (width / 2).coerceAtLeast(1)
    val halfH = (height / 2).coerceAtLeast(1)
    val rSum = LongArray(4)
    val gSum = LongArray(4)
    val bSum = LongArray(4)
    val counts = IntArray(4)

    for (y in 0 until height) {
        val bottom = if (y >= halfH && height > 1) 2 else 0
        val rowOffset = y * width
        for (x in 0 until width) {
            val pixel = argbPixels[rowOffset + x]
            val alpha = (pixel ushr 24) and 0xFF
            if (alpha < 16) continue
            val q = bottom + if (x >= halfW && width > 1) 1 else 0
            rSum[q] += (pixel ushr 16) and 0xFF
            gSum[q] += (pixel ushr 8) and 0xFF
            bSum[q] += pixel and 0xFF
            counts[q]++
        }
    }

    if (counts.any { it == 0 }) return null
    return List(4) { q ->
        val r = (rSum[q].toFloat() / counts[q]) / 255f
        val g = (gSum[q].toFloat() / counts[q]) / 255f
        val b = (bSum[q].toFloat() / counts[q]) / 255f
        tuneAmbientGlowColor(r, g, b)
    }
}

private fun tuneAmbientGlowColor(r: Float, g: Float, b: Float): Color {
    val maxC = maxOf(r, g, b)
    val minC = minOf(r, g, b)
    val delta = maxC - minC
    val l = (maxC + minC) * 0.5f
    val s = if (delta == 0f) 0f else delta / (1f - abs(2f * l - 1f)).coerceAtLeast(1e-5f)
    val h = when {
        delta == 0f -> 0f
        maxC == r -> 60f * (((g - b) / delta) % 6f)
        maxC == g -> 60f * (((b - r) / delta) + 2f)
        else -> 60f * (((r - g) / delta) + 4f)
    }.let { if (it < 0f) it + 360f else it }

    val tunedS = if (s < 0.08f) s else (s * 1.18f).coerceAtMost(0.92f)
    val tunedL = l.coerceIn(0.08f, 0.38f)
    return hslToComposeColor(h, tunedS, tunedL)
}

private fun hslToComposeColor(h: Float, s: Float, l: Float): Color {
    val c = (1f - abs(2f * l - 1f)) * s
    val x = c * (1f - abs(((h / 60f) % 2f) - 1f))
    val m = l - c * 0.5f
    val (r1, g1, b1) = when {
        h < 60f -> Triple(c, x, 0f)
        h < 120f -> Triple(x, c, 0f)
        h < 180f -> Triple(0f, c, x)
        h < 240f -> Triple(0f, x, c)
        h < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return Color(
        red = (r1 + m).coerceIn(0f, 1f),
        green = (g1 + m).coerceIn(0f, 1f),
        blue = (b1 + m).coerceIn(0f, 1f),
        alpha = 1f,
    )
}

fun extractAmbientQuadrantColors(bitmap: Bitmap): List<Color>? {
    if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
    val sample = if (bitmap.config == Bitmap.Config.HARDWARE) {
        bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return null
    } else bitmap
    val shouldRecycle = sample !== bitmap
    return try {
        val w = sample.width.coerceAtMost(32)
        val h = sample.height.coerceAtMost(32)
        val scaled = if (sample.width != w || sample.height != h) {
            Bitmap.createScaledBitmap(sample, w, h, true)
        } else sample
        try {
            val pixels = IntArray(w * h)
            scaled.getPixels(pixels, 0, w, 0, 0, w, h)
            extractAmbientQuadrantColors(pixels, w, h)
        } finally {
            if (scaled !== sample && scaled !== bitmap) scaled.recycle()
        }
    } finally {
        if (shouldRecycle) sample.recycle()
    }
}

suspend fun extractMeshColors(context: android.content.Context, artworkUri: String): Array<Color>? {
    paletteCache[artworkUri]?.let { return it }
    return withContext(Dispatchers.IO) {
        try {
            val request = ImageRequest.Builder(context)
                .data(artworkUri)
                .allowHardware(false)
                .size(300)
                .build()
            val result = context.imageLoader.execute(request)
            val resolvedResult = if (result is SuccessResult) {
                result
            } else {
                val localFallback = com.varun.obsidian.core.data.repository.DownloadRepository.resolveLocalArtworkFallback(artworkUri)
                if (localFallback != null) {
                    context.imageLoader.execute(
                        ImageRequest.Builder(context)
                            .data(localFallback)
                            .allowHardware(false)
                            .size(300)
                            .build()
                    )
                } else result
            }
            if (resolvedResult is SuccessResult) {
                val bitmap = (resolvedResult.drawable as? BitmapDrawable)?.bitmap ?: resolvedResult.drawable.toBitmap()
                val colors = extractAccurateMeshColors(bitmap)
                paletteCache[artworkUri] = colors
                colors
            } else {
                null
            }
        } catch (e: Exception) {
            if (e !is kotlinx.coroutines.CancellationException) {
                ObsidianLog.w("MeshBackground", "Palette extraction failed: ${ObsidianLog.describe(e)}")
            }
            null
        }
    }
}

internal fun shouldAnimateMeshBackground(
    isLiveBackgroundEnabled: Boolean,
    isPlaying: Boolean,
    isReducedMotion: Boolean,
    isPlayerVisible: Boolean,
    isMorphingOrDragging: Boolean = false,
    isOccludedByOpaqueCanvas: Boolean = false
): Boolean =
    isLiveBackgroundEnabled &&
        !isReducedMotion &&
        isPlayerVisible &&
        !isOccludedByOpaqueCanvas &&
        (isPlaying || isMorphingOrDragging)

internal fun shouldAnimateSquigglySlider(
    isPlaying: Boolean,
    isBuffering: Boolean,
    isReducedMotion: Boolean,
    isPlayerVisible: Boolean
): Boolean = isPlaying && !isBuffering && !isReducedMotion && isPlayerVisible

internal fun meshFrameIntervalMs(thermalStatus: Int): Long = when {
    thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE -> 100L
    thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE -> 66L
    else -> 33L
}

@Composable
internal fun rememberPlayerThermalStatus(): Int {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(PowerManager::class.java) } ?: return 0
    var status by remember(manager) { mutableIntStateOf(0) }
    DisposableEffect(manager) {
        val listener = PowerManager.OnThermalStatusChangedListener { status = it }
        val registered = runCatching { manager.addThermalStatusListener(listener) }.isSuccess
        onDispose {
            if (registered) runCatching { manager.removeThermalStatusListener(listener) }
        }
    }
    return status
}

@Composable
private fun rememberMeshAnimationTime(isActive: Boolean, intervalMs: Long): State<Float> {
    val timeState = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isActive, intervalMs) {
        if (!isActive || intervalMs <= 0L) return@LaunchedEffect
        var lastFrameMs = -1L
        while (true) {
            withInfiniteAnimationFrameMillis { frameMs ->
                if (lastFrameMs < 0L) lastFrameMs = frameMs
                val elapsed = frameMs - lastFrameMs
                if (elapsed >= intervalMs - 1L) {
                    timeState.floatValue += elapsed.coerceAtMost(100L) / 1000f
                    lastFrameMs = frameMs
                }
            }
        }
    }
    return timeState
}

/**
 * Full-screen fluid gradient background driven by the current track's artwork.
 *
 * Smooth Animated Track Transitions:
 * - Persistent targetColors: Never resets to monochrome/black on track change.
 * - When track changes, current colors seamlessly morph into the new track's palette over 1400ms.
 * - AGSL fluid shader continues waving in real time without stutter or visual interruption.
 */
@Composable
fun AnimatedMeshBackground(
    artworkUri: String?,
    modifier: Modifier = Modifier,
    isAnimating: Boolean = true,
    thermalStatus: Int = 0,
    liveAmbientColors: List<Color>? = null,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Maintain persistent targetColors across track changes without dropping to black
    var targetColors by remember {
        mutableStateOf(
            artworkUri?.let { paletteCache[it] } ?: MONO_MESH
        )
    }

    LaunchedEffect(artworkUri) {
        if (!artworkUri.isNullOrEmpty()) {
            val cached = paletteCache[artworkUri]
            if (cached != null) {
                targetColors = cached
            } else {
                // Retry once on transient artwork decode failure and never leave the old track's
                // vibrant colors frozen permanently if the new track's cover fails to resolve.
                var extracted = extractMeshColors(context, artworkUri)
                if (extracted == null) {
                    kotlinx.coroutines.delay(500L)
                    extracted = extractMeshColors(context, artworkUri)
                }
                if (extracted != null) {
                    targetColors = extracted
                } else if (targetColors !== MONO_MESH) {
                    targetColors = MONO_MESH
                }
            }
        }
    }

    val activeAmbient = liveAmbientColors?.takeIf { it.size == 4 }
    val displayColors = activeAmbient ?: targetColors.toList()

    // Smooth 1400ms transitions between tracks; gentler 850ms glide when tracking live video ambient light.
    val colorTransitionSpec = tween<Color>(
        durationMillis = if (activeAmbient != null) 850 else 1400,
        easing = CubicBezierEasing(0.35f, 0.0f, 0.25f, 1.0f)
    )

    val ac1 by animateColorAsState(displayColors[0], animationSpec = colorTransitionSpec, label = "c1")
    val ac2 by animateColorAsState(displayColors[1], animationSpec = colorTransitionSpec, label = "c2")
    val ac3 by animateColorAsState(displayColors[2], animationSpec = colorTransitionSpec, label = "c3")
    val ac4 by animateColorAsState(displayColors[3], animationSpec = colorTransitionSpec, label = "c4")

    // Lifecycle gate: the infinite frame loop below must pause only when activity stops / goes to background.
    var isStarted by remember { mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME -> isStarted = true
                Lifecycle.Event.ON_STOP -> isStarted = false
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val time by rememberMeshAnimationTime(isStarted && isAnimating, meshFrameIntervalMs(thermalStatus))
    val runtimeShader = remember<android.graphics.Shader?> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            AnimatedMeshApi33.createShader(FLUID_SHADER)
        } else null
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && runtimeShader != null) {
        val shaderBrush = remember(runtimeShader) { ShaderBrush(runtimeShader) }

        Box(
            modifier = modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                AnimatedMeshApi33.updateUniforms(
                    shader = runtimeShader,
                    width = size.width,
                    height = size.height,
                    time = time,
                    color1 = ac1.toArgb(),
                    color2 = ac2.toArgb(),
                    color3 = ac3.toArgb(),
                    color4 = ac4.toArgb()
                )

                drawRect(brush = shaderBrush)
            }
        }
    } else {

        Box(
            modifier = modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            Box(Modifier.fillMaxSize().drawWithCache {
                val r = maxOf(size.width, size.height) * 0.8f
                fun glow(color: Color) = Brush.radialGradient(
                    listOf(color.copy(alpha = 0.8f), Color.Transparent), center = Offset.Zero, radius = r
                )
                val first = glow(ac1)
                val second = glow(ac2)
                val third = glow(ac3)
                onDrawBehind {
                    val t = time
                    val x = size.width * 0.5f
                    val y = size.height * 0.5f
                    drawRect(ac4)
                    translate(x * (1f + sin(t * 0.3f)), y * (1f + cos(t * 0.4f))) {
                        drawCircle(first, r, Offset.Zero)
                    }
                    translate(x * (1f + cos(t * 0.5f)), y * (1f + sin(t * 0.2f))) {
                        drawCircle(second, r, Offset.Zero)
                    }
                    translate(x * (1f - sin(t * 0.4f)), y * (1f - cos(t * 0.6f))) {
                        drawCircle(third, r, Offset.Zero)
                    }
                }
            })
        }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object AnimatedMeshApi33 {
    fun createShader(agsl: String): android.graphics.Shader? =
        runCatching<android.graphics.Shader> { android.graphics.RuntimeShader(agsl) }.getOrNull()

    fun updateUniforms(
        shader: android.graphics.Shader,
        width: Float,
        height: Float,
        time: Float,
        color1: Int,
        color2: Int,
        color3: Int,
        color4: Int
    ) {
        val rt = shader as? android.graphics.RuntimeShader ?: return
        rt.setFloatUniform("resolution", width, height)
        rt.setFloatUniform("time", time)
        rt.setColorUniform("color1", color1)
        rt.setColorUniform("color2", color2)
        rt.setColorUniform("color3", color3)
        rt.setColorUniform("color4", color4)
    }
}
