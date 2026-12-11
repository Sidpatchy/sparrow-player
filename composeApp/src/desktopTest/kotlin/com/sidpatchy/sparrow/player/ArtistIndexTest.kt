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
        indexScene(height, starts, jumps).use { scene ->
            val frames = Frames(scene, height)
            assertFalse(frames.inwardInk())
            scene.sendPointerEvent(PointerEventType.Press, scene.point('#'), type = PointerType.Touch)
            assertEquals(listOf(0), jumps)
            assertTrue(frames.inwardInk(10), "The leading letters should settle inward from the fingertip")

            scene.sendPointerEvent(PointerEventType.Move, scene.point('L'), type = PointerType.Touch)
            scene.sendPointerEvent(PointerEventType.Move, scene.point('L') + Offset(0f, 1f), type = PointerType.Touch)
            scene.sendPointerEvent(PointerEventType.Move, scene.point('M'), type = PointerType.Touch)
            assertEquals(listOf(0, 12), jumps, "Moving within a slot or over an empty letter should not jump")
            scene.sendPointerEvent(PointerEventType.Move, scene.point('Z'), type = PointerType.Touch)
            assertTrue(frames.inwardInk(7, height / 2 until height))
            scene.sendPointerEvent(PointerEventType.Move, scene.point('D'), type = PointerType.Touch)
            assertEquals(listOf(0, 12, 26, 4), jumps)
            scene.sendPointerEvent(PointerEventType.Release, scene.point('D'), type = PointerType.Touch)
            assertTrue(frames.inwardInk(), "Lifting the finger must not snap the letters back")
            assertFalse(frames.inwardInk(15), "The letters should settle back into the rail")
        }
    }

    @Test
    fun quickTapsFinishOpeningAndRetargetAnAnimationAlreadyReturning() {
        val height = 420
        val jumps = mutableListOf<Int>()
        indexScene(height, IntArray(27) { it }, jumps).use { scene ->
            val frames = Frames(scene, height)
            val top = 0 until height / 2
            val bottom = height / 2 until height
            assertFalse(frames.inwardInk())
            scene.tap('B')
            assertEquals(listOf(2), jumps)
            assertFalse(frames.inwardInk(), "The first frame should start at the rail")
            assertTrue(frames.inwardInk(9, top), "A released tap should still open the fan")
            assertTrue(frames.inwardInk(6, top), "The fan should still be visible while returning")

            scene.tap('V')
            assertEquals(listOf(2, 22), jumps)
            assertTrue(frames.inwardInk(1, top), "Retapping should continue from the drawn position")
            assertTrue(frames.inwardInk(9, bottom), "The new letter should take focus")
            assertFalse(frames.inwardInk(17), "The fan should finish returning after the second tap")
        }
    }

    private fun indexScene(height: Int, starts: IntArray, jumps: MutableList<Int>) = ImageComposeScene(320, height) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.CenterEnd) {
            CompositionLocalProvider(LocalArtistIndexScrubbing provides true) {
                ArtistIndex(0.dp, starts, jumps::add)
            }
        }
    }

    private fun ImageComposeScene.point(letter: Char) = semanticsOwners.single()
        .getAllSemanticsNodes(mergingEnabled = true)
        .single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("Jump to $letter") }
        .boundsInRoot.center

    private fun ImageComposeScene.tap(letter: Char) {
        val position = point(letter)
        sendPointerEvent(PointerEventType.Press, position, type = PointerType.Touch)
        sendPointerEvent(PointerEventType.Release, position, type = PointerType.Touch)
    }

    private class Frames(private val scene: ImageComposeScene, private val height: Int) {
        private var time = 1_000_000_000L

        fun inwardInk(steps: Int = 1, rows: IntRange = 0 until height): Boolean {
            repeat(steps - 1) { render().close() }
            return render().use { image ->
                val pixels = image.toComposeImageBitmap().toPixelMap()
                (150 until 262).any { x -> rows.any { y -> pixels[x, y].red > .5f } }
            }
        }

        private fun render() = scene.render(time.also { time += 16_000_000L })
    }
}
