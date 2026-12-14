package com.sidpatchy.sparrow.player

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Paint
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder

/** Clip the output of the backdrop filter, not its input. */
@Composable
internal actual fun sheetBackdrop(shape: RoundedCornerShape, tint: Color?): Modifier {
    val sigma = with(LocalDensity.current) { 18.dp.toPx() }
    val blur = remember(sigma) { ImageFilter.makeBlur(sigma, sigma, FilterTileMode.CLAMP) }
    DisposableEffect(blur) { onDispose { blur.close() } }
    return Modifier.drawWithCache {
        val path = shape.createOutline(size, layoutDirection, this).toPath()
        val layer = Canvas.SaveLayerRec(backdrop = blur)
        onDrawBehind {
            clipPath(path) {
                val canvas = drawContext.canvas.skiaCanvas
                canvas.saveLayer(layer)
                canvas.restore()
                drawRect(tint ?: Color(0xBC151515))
            }
        }
    }
}

@Composable
internal actual fun dockBackdrop(shape: RoundedCornerShape, opacity: Float): Modifier {
    var dimensions by remember { mutableStateOf(IntSize.Zero) }
    val sigma = with(LocalDensity.current) { 8.dp.toPx() }
    val bevel = with(LocalDensity.current) { 14.dp.toPx() }
    val blur = remember(sigma) { ImageFilter.makeBlur(sigma, sigma, FilterTileMode.CLAMP) }
    val effect = remember { runCatching { RuntimeEffect.makeForShader(DockRefraction) }.getOrNull() }
    val refraction = remember(effect, dimensions, bevel, blur) {
        if (effect == null || dimensions.width == 0 || dimensions.height == 0) null
        else runCatching {
            val builder = RuntimeShaderBuilder(effect)
            try {
                builder.uniform("extent", dimensions.width.toFloat(), dimensions.height.toFloat())
                builder.uniform("bevel", bevel)
                ImageFilter.makeRuntimeShader(builder, "backdrop", blur)
            } finally {
                builder.close()
            }
        }.getOrNull()
    }
    val paint = remember { Paint() }
    DisposableEffect(blur) { onDispose { blur.close() } }
    DisposableEffect(effect) { onDispose { effect?.close() } }
    DisposableEffect(refraction) { onDispose { refraction?.close() } }
    DisposableEffect(paint) { onDispose { paint.close() } }
    return Modifier.onSizeChanged { dimensions = it }.drawWithCache {
        val path = shape.createOutline(size, layoutDirection, this).toPath()
        val layer = Canvas.SaveLayerRec(paint = paint, backdrop = refraction ?: blur)
        val tint = Color(0xFF14151B).copy(alpha = (if (refraction != null) .54f else .67f) * opacity)
        onDrawBehind {
            clipPath(path) {
                val canvas = drawContext.canvas.skiaCanvas
                paint.setAlphaf(opacity)
                canvas.saveLayer(layer)
                canvas.restore()
                drawRect(tint)
            }
        }
    }
}

private fun Outline.toPath() = Path().apply {
    when (val outline = this@toPath) {
        is Outline.Rounded -> addRoundRect(outline.roundRect)
        is Outline.Rectangle -> addRect(outline.rect)
        is Outline.Generic -> addPath(outline.path)
    }
}

// Retract the sample toward the capsule's centerline only within its bevel.
// The content behind the center is blurred without distorting the whole surface.
private const val DockRefraction = """
    uniform shader backdrop;
    uniform float2 extent;
    uniform float bevel;

    half4 main(float2 p) {
        float radius = min(extent.x, extent.y) * 0.5;
        float2 center = float2(clamp(p.x, radius, extent.x - radius), extent.y * 0.5);
        float2 outward = p - center;
        float distance = length(outward);
        float edge = smoothstep(radius - bevel, radius, distance);
        float2 bend = outward / max(distance, 1.0) * edge * edge * bevel * 0.65;
        half4 color = backdrop.eval(p - bend);
        // Keep white artwork from washing out small controls and labels.
        half luminance = dot(color.rgb, half3(0.21, 0.72, 0.07));
        color.rgb *= 1.0 - 0.42 * smoothstep(0.30, 1.0, luminance);
        return color;
    }
"""
