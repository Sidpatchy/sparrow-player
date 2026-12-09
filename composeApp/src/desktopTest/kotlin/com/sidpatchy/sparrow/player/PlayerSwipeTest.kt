package com.sidpatchy.sparrow.player

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class PlayerSwipeTest {
    private fun ImageComposeScene.swipe(start: Offset, end: Offset) {
        sendPointerEvent(PointerEventType.Press, start, type = PointerType.Touch)
        sendPointerEvent(PointerEventType.Move, (start + end) / 2f, type = PointerType.Touch)
        sendPointerEvent(PointerEventType.Move, end, type = PointerType.Touch)
        sendPointerEvent(PointerEventType.Release, end, type = PointerType.Touch)
    }

    @Test
    fun seekAndShortDragsDoNotDismissThePlayer() {
        val scroll = ScrollState(0)
        var dismissals = 0
        var seek = 0f
        ImageComposeScene(320, 480) {
            Column(Modifier.fillMaxSize().then(swipeDownToCollapse(scroll) { dismissals++ }).verticalScroll(scroll)) {
                Slider(seek, { seek = it }, Modifier.fillMaxWidth().height(48.dp))
                Spacer(Modifier.height(900.dp))
            }
        }.use { scene ->
            scene.render().close()
            scene.swipe(Offset(24f, 24f), Offset(210f, 25f))
            assertTrue(seek > .5f)
            scene.swipe(Offset(120f, 85f), Offset(125f, 114f))
            assertEquals(0, dismissals)
            scene.swipe(Offset(120f, 85f), Offset(125f, 210f))
            assertEquals(1, dismissals)
        }
    }

    @Test
    fun downwardDragInQueueScrollsInsteadOfDismissing() {
        val scroll = ScrollState(200)
        var dismissals = 0
        ImageComposeScene(320, 480) {
            Column(Modifier.fillMaxSize().then(swipeDownToCollapse(scroll) { dismissals++ }).verticalScroll(scroll)) {
                Spacer(Modifier.height(1000.dp))
            }
        }.use { scene ->
            scene.render().close()
            scene.swipe(Offset(120f, 85f), Offset(125f, 210f))
            assertTrue(scroll.value < 200)
            assertEquals(0, dismissals)
        }
    }
}
