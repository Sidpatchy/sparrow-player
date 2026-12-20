package com.sidpatchy.sparrow.player

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.ResolvedTextDirection
import kotlin.math.PI
import kotlin.math.sin

private val Unlit = Color.White.copy(alpha = .43f)
private val Word = Regex("\\S+")

/** Reuse the shaped paragraph, including its font fallback, kerning, bidirectional runs and line breaks. */
@Composable
internal fun KaraokeText(
    row: LyricRow,
    position: State<Double>,
    offset: Long,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    var layout by remember(row) { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        row.line.value,
        modifier.drawWithCache {
            val paragraph = layout
            if (paragraph == null) return@drawWithCache onDrawWithContent { drawContent() }
            if (row.ranges.isEmpty()) {
                // A line-synced track gets a short staggered entrance, with no guessed singing times.
                val start = row.line.start ?: return@drawWithCache onDrawWithContent { drawContent() }
                val words = Word.findAll(row.line.value).take(13).map { it.range }.toList()
                if (words.size !in 2..12) return@drawWithCache onDrawWithContent { drawContent() }
                val paths = words.map { paragraph.getPathForRange(it.first, it.last + 1) }
                val duration = minOf(180L + (words.size - 1) * 50L, (row.end - start).coerceAtLeast(1))
                return@drawWithCache onDrawWithContent {
                    val elapsed = position.value + offset - start
                    if (elapsed >= duration) drawContent()
                    else {
                        drawText(paragraph, color = Unlit)
                        val fade = elapsed * (180 + (words.size - 1) * 50) / duration
                        paths.forEachIndexed { index, path ->
                            val alpha = ((fade - index * 50) / 180).toFloat().coerceIn(0f, 1f)
                            if (alpha > 0) clipPath(path) {
                                drawText(paragraph, color = TextPrimary.copy(alpha = alpha))
                            }
                        }
                    }
                }
            }
            var previous = -1
            var region: Region? = null
            val glow = obtainGraphicsLayer()
            onDrawWithContent {
                val now = position.value + offset
                var index = row.ranges.binarySearch { it.start.compareTo(now) }
                if (index < 0) index = -index - 2
                when {
                    index < 0 -> drawText(paragraph, color = Unlit)
                    now >= row.ranges.last().end -> drawText(paragraph, color = TextPrimary)
                    else -> {
                        val range = row.ranges[index]
                        if (index != previous) {
                            region = Region(paragraph, range).also { it.prepareGlow(this, paragraph, glow) }
                            previous = index
                        }
                        val progress = ((now - range.start) / (range.end - range.start)).toFloat().coerceIn(0f, 1f)
                        region?.draw(this, paragraph, glow, progress, range.end - range.start)
                    }
                }
            }
        },
        style = style,
        color = TextPrimary,
        onTextLayout = { layout = it },
    )
}

/** A single syllable can wrap onto another line or contain a change in writing direction. */
private class Region(layout: TextLayoutResult, range: SungRange) {
    private class Part(val rect: Rect, val rtl: Boolean)
    private val parts = mutableListOf<Part>()
    private val before = if (range.from == 0) null else layout.getPathForRange(0, range.from)
    private val current = layout.getPathForRange(range.from, range.until)
    private val width: Float

    init {
        var total = 0f
        var start = range.from
        while (start < range.until) {
            val line = layout.getLineForOffset(start)
            val direction = layout.getBidiRunDirection(start)
            var end = start + 1
            while (end < range.until && layout.getLineForOffset(end) == line &&
                layout.getBidiRunDirection(end) == direction) end++
            val bounds = layout.getPathForRange(start, end).getBounds()
            if (bounds.width > 0f) {
                parts.add(Part(bounds, direction == ResolvedTextDirection.Rtl))
                total += bounds.width
            }
            start = end
        }
        width = total
    }

    // Blur the isolated glyphs, so the glow can fade beyond a word without lighting its neighbors.
    fun prepareGlow(scope: DrawScope, layout: TextLayoutResult, layer: GraphicsLayer) = with(scope) {
        val radius = (parts.firstOrNull()?.rect?.height ?: 0f) * .13f
        val blur = if (radius > 0f) BlurEffect(radius, radius, TileMode.Decal) else null
        layer.renderEffect = blur?.takeIf { it.isSupported() }
        if (layer.renderEffect != null) layer.record {
            clipPath(current) { drawText(layout, color = Color.White) }
        }
    }

    fun draw(scope: DrawScope, layout: TextLayoutResult, glow: GraphicsLayer, progress: Float, duration: Long) = with(scope) {
        clipPath(current, ClipOp.Difference) { drawText(layout, color = Unlit) }
        before?.let { path -> clipPath(path) { drawText(layout, color = TextPrimary) } }
        // The glow and lift run on audio time too: pause freezes them and a seek resamples immediately.
        val strength = sin(PI * progress).toFloat().coerceAtLeast(0f)
        val growth = strength * if (duration > 1500) .085f else .015f
        if (glow.renderEffect != null && strength > 0f) {
            glow.alpha = strength * if (duration > 1500) .49f else .25f
            glow.translationY = -(parts.first().rect.height * .055f * strength)
            drawLayer(glow)
        }
        var travelled = width * progress
        for (part in parts) {
            val rect = part.rect
            val amount = travelled.coerceIn(0f, rect.width)
            val edge = if (part.rtl) rect.right - amount else rect.left + amount
            val feather = minOf(rect.width * .28f, rect.height * .27f).coerceAtLeast(.5f)
            val brush = Brush.horizontalGradient(
                colors = if (part.rtl) listOf(Unlit, TextPrimary) else listOf(TextPrimary, Unlit),
                startX = edge - feather,
                endX = edge + feather,
            )
            translate(top = -rect.height * .055f * strength) {
                // Cap horizontal growth to keep the spaces around a sustained word visible.
                scale(1f + minOf(growth, .09f * rect.height / rect.width), 1f + growth, rect.center) {
                    clipRect(rect.left, rect.top, rect.right, rect.bottom) {
                        when {
                            amount >= rect.width -> drawText(layout, color = TextPrimary)
                            amount <= 0f -> drawText(layout, color = Unlit)
                            else -> drawText(layout, brush = brush)
                        }
                    }
                }
            }
            travelled -= rect.width
        }
    }
}
