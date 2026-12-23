package com.varun.obsidian.features.artist

import androidx.compose.ui.graphics.Color
import kotlin.math.abs

internal data class LightArtistPalette(val body: Color, val hero: Color, val accent: Color)

private data class HueSample(val hue: Float, val saturation: Float, val lightness: Float, val chroma: Float)

private fun Color.artistHue(): HueSample {
    val highest = maxOf(red, green, blue)
    val lowest = minOf(red, green, blue)
    val chroma = highest - lowest
    val lightness = (highest + lowest) / 2f
    if (chroma < 0.001f) return HueSample(0f, 0f, lightness, 0f)
    val sector = when (highest) {
        red -> (green - blue) / chroma
        green -> (blue - red) / chroma + 2f
        else -> (red - green) / chroma + 4f
    }
    val hue = (sector * 60f + 360f) % 360f
    val saturation = chroma / (1f - abs(2f * lightness - 1f)).coerceAtLeast(0.001f)
    return HueSample(hue, saturation, lightness, chroma)
}

internal fun chooseLightArtistTone(background: Color?, key: Color?, accent: Color? = null): Color? =
    listOfNotNull(background, key, accent).firstOrNull { it.alpha > 0.75f && it.artistHue().chroma >= 0.10f }

/** Down-weight gray/near-black pixels and choose a supported hue instead of averaging contrasting art to mud. */
internal fun sampleLightArtistTone(pixels: List<Int>): Color? {
    val bucketWeight = FloatArray(12)
    val bucketStrongest = FloatArray(12)
    val bucketColor = arrayOfNulls<Color>(12)
    var opaque = 0
    var colorful = 0
    for (pixel in pixels) {
        val color = Color(pixel)
        if (color.alpha < 0.75f) continue
        opaque++
        val sample = color.artistHue()
        if (sample.chroma < 0.10f || sample.lightness !in 0.10f..0.90f) continue
        colorful++
        val bucket = (((sample.hue + 15f) % 360f) / 30f).toInt()
        val weight = 0.25f + sample.chroma
        bucketWeight[bucket] += weight
        if (weight > bucketStrongest[bucket]) {
            bucketStrongest[bucket] = weight
            bucketColor[bucket] = color
        }
    }
    if (opaque == 0 || colorful * 20 < opaque) return null
    return bucketColor[bucketWeight.indices.maxByOrNull { bucketWeight[it] } ?: return null]
}

internal fun lightArtistPalette(tone: Color?, base: Color, ink: Color): LightArtistPalette {
    val sample = tone?.artistHue()?.takeIf { it.chroma >= 0.10f } ?: return LightArtistPalette(base, base, ink)
    val hue = sample.hue
    val saturation = sample.saturation.coerceIn(0.40f, 0.70f)
    val normalize = Color.hsl(hue, saturation, 0.57f)
    fun blend(amount: Float) = Color(
        red = base.red * (1f - amount) + normalize.red * amount,
        green = base.green * (1f - amount) + normalize.green * amount,
        blue = base.blue * (1f - amount) + normalize.blue * amount,
    )
    return LightArtistPalette(body = blend(0.16f), hero = blend(0.30f), accent = Color.hsl(hue, saturation, 0.26f))
}
