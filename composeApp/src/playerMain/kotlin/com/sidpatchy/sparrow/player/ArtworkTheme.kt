package com.sidpatchy.sparrow.player

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val SparrowOrange = Color(0xFFE1865B)
internal val SparrowIndigo = Color(0xFF191B40)
internal val SparrowPeach = Color(0xFFFAD9BD)
internal val TextPrimary = Color(0xFFFFF9F0)
internal val Muted = TextPrimary.copy(alpha = .72f)
internal val PlayerBackground = Color(0xFF111111)
internal const val BackdropOpacity = .78f
internal const val DefaultBackgroundSaturation = 70

internal data class ArtworkTheme(
    val corners: List<Color> = emptyList(),
    val accent: Color = SparrowOrange,
    val mini: Color = Color(0xFF1B1B1B),
)

internal val LocalPalette = staticCompositionLocalOf { ArtworkTheme() }

private data class Hsl(val hue: Float, val saturation: Float, val lightness: Float)

private fun Color.hsl(): Hsl {
    val high = maxOf(red, green, blue)
    val low = minOf(red, green, blue)
    val range = high - low
    val lightness = (high + low) / 2
    if (range < .001f) return Hsl(0f, 0f, lightness)
    val hue =
        when (high) {
            red -> (green - blue) / range
            green -> (blue - red) / range + 2
            else -> (red - green) / range + 4
        }
    return Hsl(
        (hue * 60 + 360) % 360,
        (range / (1 - kotlin.math.abs(2 * lightness - 1))).coerceIn(0f, 1f),
        lightness,
    )
}

private class ColorBucket {
    var weight = 0f
        private set

    private var red = 0f
    private var green = 0f
    private var blue = 0f

    fun add(color: Color, amount: Float) {
        weight += amount
        red += color.red * amount
        green += color.green * amount
        blue += color.blue * amount
    }

    fun color(): Color =
        if (weight > 0)
            Color(
                (red / weight).coerceIn(0f, 1f),
                (green / weight).coerceIn(0f, 1f),
                (blue / weight).coerceIn(0f, 1f),
            )
        else PlayerBackground
}

/** Extract representative hues rather than averaging unrelated colors into a muddy tint. */
internal fun artworkTheme(bitmap: ImageBitmap): ArtworkTheme {
    val hueBins = 24
    val buckets = hueBins + 4
    val global = Array(buckets) { ColorBucket() }
    val regional = Array(4) { Array(buckets) { ColorBucket() } }
    val pixels = bitmap.toPixelMap()
    val side = 64
    for (y in 0 until side) for (x in 0 until side) {
        val color = pixels[x * bitmap.width / side, y * bitmap.height / side]
        val hsl = color.hsl()
        val chroma =
            maxOf(color.red, color.green, color.blue) - minOf(color.red, color.green, color.blue)
        val bucket =
            if (chroma < .035f) hueBins + (hsl.lightness * 4).toInt().coerceIn(0, 3)
            else (hsl.hue / 15).toInt().coerceIn(0, hueBins - 1)
        // Small colorful details on black or white album art should still contribute.
        val weight = (.01f + 8 * chroma * chroma) * color.alpha
        val corner = (if (y >= side / 2) 2 else 0) + if (x >= side / 2) 1 else 0
        global[bucket].add(color, weight)
        regional[corner][bucket].add(color, weight)
    }
    // When colored details outweigh the neutral pixels, use those inks throughout
    // the field rather than rewarding a nearly black background as a different hue.
    val chromaticWeight = (0 until hueBins).sumOf { global[it].weight.toDouble() }
    val neutralWeight = (hueBins until buckets).sumOf { global[it].weight.toDouble() }
    val candidates = if (chromaticWeight > neutralWeight) 0 until hueBins else global.indices
    // Adjacent hue bins often describe the same paper or sky. Give a second ink a chance
    // to anchor its part of the field even when the paper occupies most of every quadrant.
    val chosen = mutableListOf<Int>()
    val corners = regional.map { region ->
        val index =
            candidates.maxBy { i ->
                var repeats = 0f
                for (previous in chosen) {
                    if (i >= hueBins || previous >= hueBins) {
                        if (i == previous) repeats += 1f
                    } else {
                        val distance = abs(i - previous)
                        repeats += (1f - minOf(distance, hueBins - distance) / 4f).coerceAtLeast(0f)
                    }
                }
                (region[i].weight + global[i].weight * .08f) / (1f + 6f * repeats)
            }
        chosen.add(index)
        val hsl = (if (region[index].weight > 0) region[index] else global[index]).color().hsl()
        val saturation = if (index >= hueBins || hsl.saturation < .06f) 0f else hsl.saturation
        val lightness = when {
            saturation == 0f -> .16f + .22f * hsl.lightness
            saturation > .8f -> .30f
            else -> .33f
        }
        Color.hsl(hsl.hue, saturation, lightness)
    }
    val accentIndex = candidates.maxBy { global[it].weight }
    val accentColor = global[accentIndex].color().hsl()
    val accentSaturation = if (accentIndex >= hueBins) 0f else accentColor.saturation.coerceAtMost(.9f)
    var accent = Color.hsl(accentColor.hue, accentSaturation, .57f)
    while (accent.luminance() < .45f) accent = lerp(accent, Color.White, .12f)
    return ArtworkTheme(corners, accent, lerp(accent, Color.Black, .77f))
}

private data class FieldColor(val light: Float, val chroma: Float, val hue: Float) {
    fun blend(other: FieldColor, t: Float): FieldColor {
        val amount = other.chroma * t
        val mixedChroma = chroma * (1f - t) + amount
        // Weight hue by chroma so gray paper never tints the colored ink beside it.
        val angle = if (mixedChroma > .0001f) hue + (other.hue - hue) * amount / mixedChroma else 0f
        return FieldColor(light + (other.light - light) * t, mixedChroma, angle)
    }
}

private fun fieldColors(corners: List<Color>): List<FieldColor> {
    val colors = corners.map {
        val lab = it.convert(ColorSpaces.Oklab)
        FieldColor(lab.red, hypot(lab.green, lab.blue), atan2(lab.blue, lab.green))
    }
    val hues = colors.filter { it.chroma >= .005f }.map { it.hue }.sorted()
    if (hues.size < 2) return colors
    // Unwrap the circle in the largest unused gap. Using the same arc for every row
    // keeps, for example, navy-to-peach transitions purple without a seam halfway down.
    val turn = (2 * PI).toFloat()
    val start = hues[hues.indices.maxBy { i ->
        hues[i] - (if (i == 0) hues.last() - turn else hues[i - 1])
    }]
    return colors.map { if (it.hue < start) it.copy(hue = it.hue + turn) else it }
}

/** A soft four-corner field with a little more light through the center than at the edges. */
internal fun ultrablur(
    corners: List<Color>,
    aspect: Float,
    saturation: Int = DefaultBackgroundSaturation,
): ImageBitmap {
    val side = 64
    val image = ImageBitmap(side, side)
    val canvas = Canvas(image)
    val paint = Paint().apply { isAntiAlias = false }
    val inks = fieldColors(corners)
    val saturationScale = saturation.coerceIn(0, 100) / 80f
    fun ease(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }
    for (y in 0 until side) {
        val v = y / (side - 1f)
        val left = inks[0].blend(inks[2], ease(v))
        val right = inks[1].blend(inks[3], ease(v))
        val bend = .12f * sin(v * (2 * PI).toFloat())
        for (x in 0 until side) {
            val u = x / (side - 1f)
            val ink = left.blend(right, ease(u + bend))
            val radius = hypot((u - .5f) * aspect.coerceAtMost(1f), (v - .46f) / aspect.coerceAtLeast(1f))
            // Limit bright covers before shading so the orange controls retain contrast
            // even at the center of the field, without dimming the darker inks.
            val light = ink.light.coerceAtMost(.42f) * (1.04f - .38f * ease(radius * 1.65f))
            // Restore muted inks such as aged gold without overdriving already vivid colors.
            val chroma = maxOf(ink.chroma, minOf(ink.chroma * 2f, .14f)) * saturationScale
            paint.color = Color(
                light, chroma * cos(ink.hue), chroma * sin(ink.hue), colorSpace = ColorSpaces.Oklab
            ).convert(ColorSpaces.Srgb)
            canvas.drawRect(x.toFloat(), y.toFloat(), x + 1f, y + 1f, paint)
        }
    }
    return image
}

@Composable
internal fun rememberArtworkTheme(client: OpenSubsonicClient?, coverId: String?): ArtworkTheme {
    if (client == null || coverId == null) return ArtworkTheme()
    val themes = LocalThemes.current
    themes[coverId]?.let {
        return it
    }
    // Prefer the decoded card, but calculate the palette only for the selected
    // artwork, after the destination has had a chance to draw.
    val card = LocalArtCache.current.fallback(coverId)
    val bitmap = card ?: artwork(client, coverId, 128)
    return key(coverId) {
        val theme by produceState(ArtworkTheme(), themes, bitmap) {
            if (bitmap != null) {
                withFrameNanos { }
                val palette = withContext(Dispatchers.Default) { artworkTheme(bitmap) }
                if (themes.size >= 100) themes.remove(themes.keys.first())
                themes[coverId] = palette
                value = palette
            }
        }
        theme
    }
}

@Composable
internal fun ArtworkBackdrop(
    theme: ArtworkTheme,
    saturation: Int,
) {
    BoxWithConstraints(Modifier.fillMaxSize().background(PlayerBackground).clearAndSetSemantics {}) {
        val aspect =
            ((maxWidth.value / maxHeight.value.coerceAtLeast(1f)) * 10)
                .roundToInt()
                .coerceAtLeast(1) / 10f
        val corners = theme.corners
        val field by produceState<ImageBitmap?>(null, corners, aspect, saturation) {
            value = if (corners.isEmpty()) null else withContext(Dispatchers.Default) {
                ultrablur(corners, aspect, saturation)
            }
        }
        Crossfade(field, animationSpec = tween(if (reducedMotion()) 0 else 160)) { bitmap ->
            if (bitmap != null) {
                Image(
                    bitmap,
                    null,
                    Modifier.fillMaxSize(),
                    contentScale = ContentScale.FillBounds,
                    alpha = BackdropOpacity,
                )
            } else {
                Box(Modifier.fillMaxSize().background(PlayerBackground))
            }
        }
    }
}
