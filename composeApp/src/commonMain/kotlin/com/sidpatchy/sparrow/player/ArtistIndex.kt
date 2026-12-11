package com.sidpatchy.sparrow.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.opensubsonic.Artist
import kotlin.math.abs
import kotlin.math.roundToInt

internal val LocalArtistIndexScrubbing = staticCompositionLocalOf { false }
private val letters = "#ABCDEFGHIJKLMNOPQRSTUVWXYZ"
private val maxSlotHeight = 12.dp

internal fun artistSectionStarts(artists: List<Artist>, romanized: Boolean): IntArray {
    val starts = IntArray(letters.length) { -1 }
    artists.forEachIndexed { index, artist ->
        val initial = artist.displayName(romanized).firstOrNull()?.uppercaseChar()
        val slot = if (initial != null && initial in 'A'..'Z') initial - 'A' + 1 else 0
        if (starts[slot] == -1) starts[slot] = index
    }
    return starts
}

@Composable
internal fun ArtistIndex(dockInset: Dp, starts: IntArray, onJump: (Int) -> Unit) {
    val rail = Modifier.fillMaxHeight().padding(top = 10.dp, bottom = dockInset + 10.dp)
    if (LocalArtistIndexScrubbing.current) {
        TouchArtistIndex(rail.width(28.dp), starts, onJump)
    } else {
        Column(
            rail.width(20.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            letters.forEachIndexed { slot, letter ->
                Text(letter.toString(), fontSize = 10.sp, lineHeight = 11.sp, color = Muted,
                    modifier = Modifier.clickable { starts[slot].takeIf { it >= 0 }?.let(onJump) })
            }
        }
    }
}

@Composable
private fun TouchArtistIndex(modifier: Modifier, starts: IntArray, onJump: (Int) -> Unit) {
    var touch by remember { mutableStateOf<Offset?>(null) }
    val jump by rememberUpdatedState(onJump)
    val inward = if (LocalLayoutDirection.current == LayoutDirection.Ltr) -1f else 1f
    val measurer = rememberTextMeasurer(cacheSize = letters.length)
    val style = LocalTextStyle.current.copy(fontSize = 10.sp, lineHeight = 11.sp, fontWeight = FontWeight.SemiBold)
    val glyphs = remember(measurer, style) { letters.map { measurer.measure(it.toString(), style) } }

    Box(
        modifier.pointerInput(starts) {
            awaitEachGesture {
                val down = awaitFirstDown(pass = PointerEventPass.Initial)
                if (down.type != PointerType.Touch) return@awaitEachGesture
                val resting = RestingRail(size.height.toFloat(), maxSlotHeight.toPx())
                if (resting.slotHeight <= 0f || down.position.y !in resting.top..resting.bottom)
                    return@awaitEachGesture
                down.consume()
                var lastSlot = -1
                fun move(position: Offset) {
                    touch = position
                    val slot = resting.slotAt(position.y).toInt().coerceAtMost(letters.lastIndex)
                    if (slot == lastSlot) return
                    lastSlot = slot
                    starts[slot].takeIf { it >= 0 }?.let(jump)
                }
                try {
                    move(down.position)
                    while (true) {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                        if (change.id != down.id || change.isConsumed) break
                        change.consume()
                        move(change.position)
                        if (!change.pressed) break
                    }
                } finally {
                    touch = null
                }
            }
        },
    ) {
        Layout(
            modifier = Modifier.matchParentSize(),
            content = {
                letters.forEachIndexed { slot, letter ->
                    val target = starts[slot]
                    Box(
                        Modifier.clickable(enabled = target >= 0, role = Role.Button) { onJump(target) }
                            .semantics { contentDescription = "Jump to $letter" },
                    )
                }
            },
        ) { buttons, constraints ->
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val resting = RestingRail(height.toFloat(), maxSlotHeight.toPx())
            // Round shared slot boundaries, so the hit targets stay aligned on short screens.
            val edges = IntArray(letters.length + 1) { resting.edge(it).roundToInt() }
            val rows = buttons.mapIndexed { i, button ->
                button.measure(Constraints.fixed(width, edges[i + 1] - edges[i]))
            }
            layout(width, height) {
                rows.forEachIndexed { i, row -> row.placeRelative(0, edges[i]) }
            }
        }
        Canvas(Modifier.matchParentSize()) {
            val resting = RestingRail(size.height, maxSlotHeight.toPx())
            if (resting.slotHeight <= 0f) return@Canvas
            val contact = touch
            val slot = contact?.let { resting.slotAt(it.y) }
            val selected = slot?.toInt()?.coerceAtMost(letters.lastIndex)
            val weights = FloatArray(letters.length) { i ->
                if (slot == null) 0f else focusWeight(abs(i + .5f - slot))
            }
            val focusedHeight = 32.dp.toPx()
            // Give the focused letters space first, compressing the rest on short screens.
            val focusSpace = weights.sum()
            val contextSpace = letters.length - focusSpace
            val expanded = minOf(focusedHeight, size.height / (focusSpace + contextSpace * .2f))
            val compact = minOf(resting.slotHeight, (size.height - expanded * focusSpace) / contextSpace)
            val heights = FloatArray(letters.length) { compact + (expanded - compact) * weights[it] }
            var top = if (contact != null && slot != null && selected != null) {
                // Anchor the expanded strip at the touch until its ends meet the available bounds.
                val offset = heights.take(selected).sum() + (slot - selected) * heights[selected]
                (contact.y.coerceIn(resting.top, resting.bottom) - offset)
                    .coerceIn(0f, (size.height - heights.sum()).coerceAtLeast(0f))
            } else resting.top
            val centerX = size.width / 2f
            val inwardDrag = contact?.let { ((it.x - centerX) * inward).coerceIn(0f, 32.dp.toPx()) } ?: 0f
            glyphs.forEachIndexed { i, glyph ->
                val weight = weights[i]
                val height = heights[i]
                val focused = i == selected
                val center = Offset(centerX + inward * (104.dp.toPx() + inwardDrag) * weight, top + height / 2f)
                top += height
                val glyphScale = minOf(1f + 1.4f * weight, height / glyph.size.height)
                if (weight > 0f) {
                    val width = minOf(34.dp.toPx(), glyph.size.width * glyphScale + 14.dp.toPx())
                    drawRoundRect(
                        color = if (focused) Color(0xff484848) else Color(0xff171717),
                        topLeft = center - Offset(width / 2f, height / 2f),
                        size = Size(width, height),
                        cornerRadius = CornerRadius(8.dp.toPx()),
                        alpha = (weight * 1.4f).coerceAtMost(.98f),
                    )
                }
                val alpha = if (starts[i] >= 0) .60f + .40f * weight else .32f + .56f * weight
                scale(glyphScale, glyphScale, center) {
                    drawText(glyph, color = TextPrimary.copy(alpha = alpha),
                        topLeft = center - Offset(glyph.size.width / 2f, glyph.size.height / 2f))
                }
            }
        }
    }
}

private class RestingRail(height: Float, maxSlot: Float) {
    val slotHeight = minOf(maxSlot, height / letters.length)
    val top = (height - slotHeight * letters.length) / 2f
    val bottom = height - top
    fun edge(slot: Int): Float = top + slot * slotHeight
    fun slotAt(y: Float): Float = ((y - top) / slotHeight).coerceIn(0f, letters.length.toFloat())
}

private fun focusWeight(distance: Float): Float {
    val t = (1f - distance / 4f).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}
