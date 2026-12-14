package com.sidpatchy.sparrow.player

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter

/** Clip the output of the backdrop filter, not its input. */
@Composable
internal actual fun sheetBackdrop(shape: RoundedCornerShape, tint: Color?): Modifier {
    val sigma = with(LocalDensity.current) { 18.dp.toPx() }
    val blur = remember(sigma) { ImageFilter.makeBlur(sigma, sigma, FilterTileMode.CLAMP) }
    DisposableEffect(blur) { onDispose { blur.close() } }
    return Modifier.drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val path =
            Path().apply {
                when (outline) {
                    is Outline.Rounded -> addRoundRect(outline.roundRect)
                    is Outline.Rectangle -> addRect(outline.rect)
                    is Outline.Generic -> addPath(outline.path)
                }
            }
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
