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
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val TextPrimary = Color.White
internal val Muted = Color.White.copy(alpha = .60f)
private val Neutral = Color(0xFF111111)
internal const val DefaultBackgroundSaturation = 70

internal data class ArtworkTheme(
    val corners: List<Color> = emptyList(),
    val accent: Color = Color(0xFFE5A00D),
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
        else Neutral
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
    val chosen = mutableListOf<Int>()
    val corners = regional.map { region ->
        val index =
            global.indices.maxBy { i ->
                (region[i].weight + global[i].weight * .12f) * if (i in chosen) .65f else 1f
            }
        chosen.add(index)
        val hsl = (if (region[index].weight > 0) region[index] else global[index]).color().hsl()
        val lightness =
            if (hsl.saturation < .06f) .16f + hsl.lightness * .22f
            else if (hsl.saturation > .8f) .30f else .33f
        Color.hsl(hsl.hue, if (hsl.saturation < .06f) 0f else hsl.saturation, lightness)
    }
    val accentColor = global.maxBy { it.weight }.color().hsl()
    var accent = Color.hsl(accentColor.hue, accentColor.saturation.coerceAtMost(.9f), .57f)
    while (accent.luminance() < .45f) accent = lerp(accent, Color.White, .12f)
    return ArtworkTheme(corners, accent, lerp(accent, Color.Black, .77f))
}

/**
 * Render a small aspect-corrected four-corner color field. Mix in Oklab to keep hue transitions
 * perceptually even; the vignette and dark anchor keep text legible.
 */
internal fun ultrablur(
    corners: List<Color>,
    aspect: Float,
    saturation: Int = DefaultBackgroundSaturation,
): ImageBitmap {
    val side = 64
    val image = ImageBitmap(side, side)
    val canvas = Canvas(image)
    val paint = Paint().apply { isAntiAlias = false }
    val lab = corners.map { it.convert(ColorSpaces.Oklab) }
    val anchor = Color(0xFF272727).convert(ColorSpaces.Oklab)
    val chroma = saturation.coerceIn(0, 100) / 40f
    val axis = aspect.pow(.55f)
    val dx = axis / maxOf(axis, 1f)
    val dy = 1f / maxOf(axis, 1f)
    val vx = aspect / maxOf(aspect, 1f)
    val vy = 1f / maxOf(aspect, 1f)
    fun smoothstep(from: Float, to: Float, value: Float): Float {
        val t = ((value - from) / (to - from)).coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }
    for (y in 0 until side) for (x in 0 until side) {
        val u = x / (side - 1f)
        val v = y / (side - 1f)
        var weight = 0f
        var light = 0f
        var a = 0f
        var b = 0f
        var nearest = 1f
        for (i in lab.indices) {
            val cx = u - i % 2
            val cy = v - i / 2
            val w = exp(-((cx * dx).pow(2) + (cy * dy).pow(2)) / .55f.pow(2))
            weight += w
            light += lab[i].red * w
            a += lab[i].green * w * chroma
            b += lab[i].blue * w * chroma
            nearest = minOf(nearest, hypot(cx * vx, cy * vy))
        }
        val mix = 1 - exp(-weight)
        val color =
            Color(
                    (anchor.red * (1 - mix) + light / weight * mix).coerceIn(0f, 1f),
                    (a / weight * mix).coerceIn(-.5f, .5f),
                    (b / weight * mix).coerceIn(-.5f, .5f),
                    colorSpace = ColorSpaces.Oklab,
                )
                .convert(ColorSpaces.Srgb)
        val center = hypot((u - .5f) * vx, (v - .5f) * vy)
        val vignette =
            (.45f + .55f * smoothstep(0f, .4f, nearest).pow(1.2f)) *
                (1 - .4f * smoothstep(.4f, 1.1f, center))
        val shade = .42f + .58f * vignette
        paint.color =
            Color(
                color.red.coerceIn(0f, 1f) * shade,
                color.green.coerceIn(0f, 1f) * shade,
                color.blue.coerceIn(0f, 1f) * shade,
            )
        canvas.drawRect(x.toFloat(), y.toFloat(), x + 1f, y + 1f, paint)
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
    val bitmap = card ?: artwork(client, coverId, 150)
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
    BoxWithConstraints(Modifier.fillMaxSize().background(Neutral).clearAndSetSemantics {}) {
        val aspect =
            ((maxWidth.value / maxHeight.value.coerceAtLeast(1f)) * 10)
                .roundToInt()
                .coerceAtLeast(1) / 10f
        Crossfade(theme.corners, animationSpec = tween(if (reducedMotion()) 0 else 160)) { corners
            ->
            if (corners.isNotEmpty()) {
                val field =
                    remember(corners, aspect, saturation) {
                        ultrablur(corners, aspect, saturation)
                    }
                Image(
                    field,
                    null,
                    Modifier.fillMaxSize(),
                    contentScale = ContentScale.FillBounds,
                    alpha = .78f,
                )
            } else {
                Box(Modifier.fillMaxSize().background(Neutral))
            }
        }
    }
}
