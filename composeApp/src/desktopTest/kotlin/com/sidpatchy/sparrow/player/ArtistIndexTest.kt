package com.sidpatchy.sparrow.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.sidpatchy.sparrow.opensubsonic.Artist
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class ArtistIndexTest {
    @Test
    fun indexesTheDisplayedNamesInGridOrder() {
        val artists = listOf(
            Artist("1", "2 Cellos"),
            Artist("2", "ANOHNI"),
            Artist("3", "a second A artist"),
            Artist("4", "坂本龍一", sparrowRomanizedName = "Ryuichi Sakamoto"),
        )
        val original = artistSectionStarts(artists, romanized = false)
        assertEquals(0, original[0])
        assertEquals(1, original[1])
        assertEquals(-1, original[18])
        val reversedAndRomanized = artistSectionStarts(artists.reversed(), romanized = true)
        assertEquals(3, reversedAndRomanized[0])
        assertEquals(1, reversedAndRomanized[1])
        assertEquals(0, reversedAndRomanized[18])
    }

    @Test
    fun mobileDragJumpsImmediatelyInBothDirectionsAndMovesTheLettersOffTheRail() {
        val starts = IntArray(27) { it }.apply { this[13] = -1 }
        val jumps = mutableListOf<Int>()
        val height = 170
        ImageComposeScene(320, height) {
            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.CenterEnd) {
                CompositionLocalProvider(LocalArtistIndexScrubbing provides true) {
                    ArtistIndex(0.dp, starts, jumps::add)
                }
            }
        }.use { scene ->
            fun hasInwardInk() = scene.render().use { image ->
                val pixels = image.toComposeImageBitmap().toPixelMap()
                (150 until 256).any { x -> (0 until height).any { y -> pixels[x, y].red > .5f } }
            }
            assertFalse(hasInwardInk())
            val targets = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true).associate { node ->
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull() to node.boundsInRoot.center
            }
            fun point(letter: Char) = targets.getValue("Jump to $letter")
            scene.sendPointerEvent(PointerEventType.Press, point('#'), type = PointerType.Touch)
            assertEquals(listOf(0), jumps)
            assertTrue(hasInwardInk(), "The leading letters should remain visible inward from the fingertip")

            scene.sendPointerEvent(PointerEventType.Move, point('L'), type = PointerType.Touch)
            scene.sendPointerEvent(PointerEventType.Move, point('L') + Offset(0f, 1f), type = PointerType.Touch)
            scene.sendPointerEvent(PointerEventType.Move, point('M'), type = PointerType.Touch)
            assertEquals(listOf(0, 12), jumps, "Moving within a slot or over an empty letter should not jump")
            scene.sendPointerEvent(PointerEventType.Move, point('Z'), type = PointerType.Touch)
            assertTrue(hasInwardInk(), "The trailing letters should remain visible inward from the fingertip")
            scene.sendPointerEvent(PointerEventType.Move, point('D'), type = PointerType.Touch)
            assertEquals(listOf(0, 12, 26, 4), jumps)
            scene.sendPointerEvent(PointerEventType.Release, point('D'), type = PointerType.Touch)
            assertFalse(hasInwardInk(), "The letters should return to the rail on release")
        }
    }
}
