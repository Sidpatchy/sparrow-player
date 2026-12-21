package com.sidpatchy.sparrow.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.sidpatchy.sparrow.opensubsonic.Artist
import com.sidpatchy.sparrow.opensubsonic.Track
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.encodedPath
import java.awt.Canvas
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield

@OptIn(ExperimentalComposeUiApi::class)
class PlayerSwipeTest {
    @Test
    fun desktopEscapeWorksFromSearchAndLetsOverlaysHandleItFirst() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val audio = RecordingAudio()
        val controller = PlayerController(scope, playerServer { _, _ -> null }, audio) {}
        val source = Canvas()
        fun key(code: Int, type: Int = KeyEvent.KEY_PRESSED) =
            controller.handleDesktopKey(KeyEvent(source, type, 0L, 0, code, KeyEvent.CHAR_UNDEFINED))
        try {
            controller.login("https://example.test", "listener", "fixture", apiKey = true)
            awaitSnapshot { !controller.busy }
            controller.play(listOf(Track("one", "First", duration = 60))).join()
            controller.searchFocused = true
            controller.expanded = true
            assertFalse(key(KeyEvent.VK_SPACE))
            assertTrue(key(KeyEvent.VK_ESCAPE))
            assertFalse(controller.expanded)
            controller.searchFocused = false
            controller.expanded = true
            assertFalse(key(KeyEvent.VK_TAB))
            assertTrue(controller.keyboardNavigation)
            controller.shortcutBlocked = true
            assertFalse(key(KeyEvent.VK_ESCAPE))
            controller.shortcutBlocked = false
            controller.dialogOpen = true
            assertFalse(key(KeyEvent.VK_ESCAPE))
            controller.dialogOpen = false
            assertFalse(key(KeyEvent.VK_ESCAPE, KeyEvent.KEY_RELEASED))
            assertTrue(controller.expanded)
            assertTrue(key(KeyEvent.VK_ESCAPE))
            assertFalse(controller.expanded)
            assertFalse(key(KeyEvent.VK_ESCAPE))
            assertTrue(controller.playing)
            assertFalse(audio.playback.paused)
        } finally {
            controller.shutdown()
            scope.cancel()
        }
    }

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
        val displacement = mutableFloatStateOf(0f)
        ImageComposeScene(320, 480) {
            Column(Modifier.fillMaxSize().then(swipeDownToCollapse(scroll, displacement) { dismissals++ }).verticalScroll(scroll)) {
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
            assertTrue(displacement.floatValue > 0f, "Dismissal must retain the released drag offset")
        }
    }

    @Test
    fun downwardDragInQueueScrollsInsteadOfDismissing() {
        val scroll = ScrollState(200)
        var dismissals = 0
        val displacement = mutableFloatStateOf(0f)
        ImageComposeScene(320, 480) {
            Column(Modifier.fillMaxSize().then(swipeDownToCollapse(scroll, displacement) { dismissals++ }).verticalScroll(scroll)) {
                Spacer(Modifier.height(1000.dp))
            }
        }.use { scene ->
            scene.render().close()
            scene.swipe(Offset(120f, 85f), Offset(125f, 210f))
            assertTrue(scroll.value < 200)
            assertEquals(0, dismissals)
        }
    }

    @Test
    fun dockExpansionAndArtworkSkippingRecognizeOnlyTheirOwnAxes() {
        var expansions = 0
        var previous = 0
        var next = 0
        ImageComposeScene(320, 360) {
            Column {
                Box(Modifier.fillMaxWidth().height(240.dp)
                    .then(swipeArtworkToSkip({ previous++ }, { next++ })))
                Box(Modifier.fillMaxWidth().height(120.dp).then(swipeUpToExpand { expansions++ }))
            }
        }.use { scene ->
            scene.render().close()
            scene.swipe(Offset(220f, 80f), Offset(60f, 80f))
            scene.swipe(Offset(60f, 80f), Offset(220f, 80f))
            scene.swipe(Offset(180f, 70f), Offset(180f, 190f))
            scene.swipe(Offset(220f, 310f), Offset(60f, 310f))
            scene.swipe(Offset(180f, 345f), Offset(180f, 265f))
            assertEquals(1, previous)
            assertEquals(1, next)
            assertEquals(1, expansions)
        }
    }

    @Test
    fun dockGlassSamplesTheContentBehindItAndFadesWithoutAnOpaqueFlash() {
        val backdrop = mutableStateOf(Color.Red)
        val opacity = mutableFloatStateOf(1f)
        val capsule = RoundedCornerShape(50)
        ImageComposeScene(420, 180) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                Box(Modifier.offset(70.dp, 28.dp).size(280.dp, 120.dp).background(backdrop.value))
                Box(Modifier.offset(80.dp, 58.dp).size(260.dp, 64.dp)
                    .shadow(9.dp, capsule, clip = false).then(dockBackdrop(capsule, opacity.floatValue)))
            }
        }.use { scene ->
            fun sample(x: Int, y: Int): Color = scene.render().use { it.toComposeImageBitmap().toPixelMap()[x, y] }
            sample(200, 90) // Allow the first layout to update the filter's dimensions.
            val red = sample(200, 90)
            assertTrue(red.red in .30f.. .60f && red.blue < .16f, "Expected tinted red glass: $red")
            assertTrue(sample(83, 61).red > .65f, "The backdrop should only be drawn inside the capsule")
            backdrop.value = Color.Blue
            val blue = sample(200, 90)
            assertTrue(blue.blue in .30f.. .63f && blue.red < .16f, "Expected live blue glass: $blue")
            opacity.floatValue = .35f
            assertTrue(sample(200, 90).blue > blue.blue + .20f, "Fading glass should reveal the live backdrop")
        }
    }

    @Test
    fun dismissalContinuesFromLastDrawnPosition() {
        val expanded = mutableStateOf(true)
        val displacement = mutableFloatStateOf(0f)
        val scroll = ScrollState(0)
        ImageComposeScene(320, 480) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                AnimatedVisibility(expanded.value, enter = EnterTransition.None, exit = ExitTransition.None) {
                    Box(Modifier.fillMaxSize().then(playerDismissMotion(displacement))) {
                        Box(Modifier.fillMaxSize().then(swipeDownToCollapse(scroll, displacement) {
                            expanded.value = false
                        }).background(Color.Red))
                    }
                }
            }
        }.use { scene ->
            val startTime = 1_000_000_000L
            fun top(frame: Int): Int = scene.render(startTime + frame * 16_000_000L).use { image ->
                val pixels = image.toComposeImageBitmap().toPixelMap()
                (0 until 480).firstOrNull { pixels[160, it].red > .5f } ?: 480
            }
            assertEquals(0, top(0))
            scene.sendPointerEvent(PointerEventType.Press, Offset(160f, 90f), type = PointerType.Touch)
            scene.sendPointerEvent(PointerEventType.Move, Offset(160f, 130f), type = PointerType.Touch)
            val cancelledAt = top(1)
            assertTrue(cancelledAt > 0)
            scene.sendPointerEvent(PointerEventType.Release, Offset(160f, 130f), type = PointerType.Touch)
            assertTrue(expanded.value)
            assertTrue(top(2) in 1..cancelledAt, "Short swipe should animate back, not snap")
            for (frame in 3..18) top(frame)
            assertEquals(0, top(19))

            scene.sendPointerEvent(PointerEventType.Press, Offset(160f, 90f), type = PointerType.Touch)
            scene.sendPointerEvent(PointerEventType.Move, Offset(160f, 150f), type = PointerType.Touch)
            assertTrue(top(20) > 0)
            scene.sendPointerEvent(PointerEventType.Move, Offset(160f, 230f), type = PointerType.Touch)
            val releasedAt = top(21)
            assertTrue(releasedAt in 85..96, "Panel should follow the finger across rendered frames: $releasedAt")
            scene.sendPointerEvent(PointerEventType.Release, Offset(160f, 230f), type = PointerType.Touch)
            assertTrue(!expanded.value)
            var previous = releasedAt
            for (frame in 22..44) {
                val next = top(frame)
                assertTrue(next >= previous, "Frame $frame jumped back from $previous to $next")
                previous = next
            }
            assertEquals(480, previous)
        }
    }

    @Test
    fun browsePagesScrollBehindTheDockAndFinishAboveIt() = runBlocking {
        val artistName = "Bryan Scary & the Shredding Tears"
        val albums = (1..10).joinToString { """{"id":"$it","name":"Album $it","year":2000}""" }
        val http = HttpClient(MockEngine { request ->
            val body = when (request.url.encodedPath.substringAfterLast('/').substringBefore('.')) {
                "getOpenSubsonicExtensions" -> ""","openSubsonicExtensions":[]"""
                "getUser" -> ""","user":{"username":"listener"}"""
                "getAlbumList2" -> ""","albumList2":{}"""
                "getPlayQueue" -> ""","playQueue":{}"""
                "getArtist" -> ""","artist":{"id":"artist","name":"$artistName","album":[$albums]}"""
                else -> ""
            }
            respond("""{"subsonic-response":{"status":"ok"$body}}""")
        })
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val controller = PlayerController(scope, http, NativeAudioEngine()) {}
        try {
            controller.login("https://sparrow.example", "listener", "fixture", apiKey = true)
            withTimeout(5_000) { while (controller.busy) yield() }
            val pages = listOf(
                artistName to { controller.openArtist(Artist("artist", artistName)) },
                "Library" to { controller.navigate("Library") },
                "Appearance" to { controller.selectSettingsSection("Appearance") },
            )
            for ((page, open) in pages) {
                open()
                withTimeout(5_000) { while (controller.busy) yield() }
                assertNull(controller.error)
                assertEquals(page, controller.page)
                ImageComposeScene(320, 480) {
                    CompositionLocalProvider(
                        LocalIosPlayer provides true,
                        LocalIosDock provides { modifier, _, _ ->
                            Box(modifier.height(iosTabHeight).background(Color.Black.copy(alpha = .2f)))
                        },
                    ) { PlayerScreen(controller, "") }
                }.use { scene ->
                    fun textVisible(startRow: Int, endRow: Int) = scene.render().use { image ->
                        val pixels = image.toComposeImageBitmap().toPixelMap()
                        (startRow until endRow).any { y ->
                            (20..240).any { x ->
                                val color = pixels[x, y]
                                color.red > .7f && color.green > .7f && color.blue > .7f
                            }
                        }
                    }
                    assertTrue(textVisible(401, 470), "$page should draw through the translucent dock")
                    // Home section controls can add several screens to Appearance.
                    repeat(if (page == "Appearance") 16 else 8) {
                        scene.swipe(Offset(170f, 345f), Offset(170f, 88f))
                        scene.render().close()
                    }
                    assertTrue(textVisible(280, 385), "$page should leave its last rows above the dock")
                    assertTrue(!textVisible(401, 470), "$page should end with its content clear of the dock")
                }
            }

            // The real Compose dock must stay interactive at desktop widths,
            // even while the list content scrolls beneath its centered glass surface.
            controller.navigate("Library")
            withTimeout(5_000) { while (controller.busy) yield() }
            ImageComposeScene(1000, 480) { PlayerScreen(controller, "") }.use { scene ->
                scene.render().close()
                scene.swipe(Offset(360f, 440f), Offset(760f, 440f))
                withTimeout(5_000) { while (controller.busy) yield() }
                assertEquals("Settings", controller.activeTab)
                scene.render().close()
                scene.sendPointerEvent(PointerEventType.Press, Offset(230f, 440f), type = PointerType.Touch)
                scene.sendPointerEvent(PointerEventType.Release, Offset(230f, 440f), type = PointerType.Touch)
                withTimeout(5_000) { while (controller.busy) yield() }
                assertEquals("Home", controller.activeTab)
            }
        } finally {
            scope.cancel()
            http.close()
        }
    }

    @OptIn(ExperimentalSharedTransitionApi::class)
    @Test
    fun iosThumbnailMovesIntoPlayingCoverOnlyWhenEnabled() {
        for ((motion, reduceMotion) in listOf(true to false, false to false, false to true)) {
            val expanded = mutableStateOf(false)
            val displacement = mutableFloatStateOf(0f)
            ImageComposeScene(320, 480) {
                SharedTransitionLayout(Modifier.fillMaxSize().background(Color.Black)) {
                    val browse = updateTransition(!expanded.value)
                    val dock = browse.dockAppearance(displacement.floatValue, motion, isTransitionActive, reduceMotion)
                    browse.AnimatedVisibility({ it }, modifier = Modifier.fillMaxSize(), exit = fadeOut()) {
                        val visibility = this
                        Box(Modifier.fillMaxSize()) {
                            if (motion) Box(
                                Modifier.align(Alignment.BottomStart)
                                    .then(iosMiniCoverEndpoint(visibility, expanded.value))
                                    .background(Color.Red)
                            )
                            // The real dock paints its thumbnail while browsing.
                            if (dock.showCover && dock.opacity > 0f) Box(
                                Modifier.align(Alignment.BottomStart)
                                    .padding(start = 34.dp, bottom = 98.dp)
                                    .size(iosMiniCoverSize).background(Color.Red)
                            )
                        }
                    }
                    AnimatedVisibility(expanded.value, modifier = Modifier.fillMaxSize(), enter = fadeIn()) {
                        val cover = if (motion) Modifier.sharedElement(rememberSharedContentState("playing-cover"), this)
                            else Modifier
                        Box(Modifier.fillMaxSize().then(playerDismissMotion(displacement))) {
                            Box(Modifier.align(Alignment.TopCenter).then(cover).size(200.dp).background(Color.Red))
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(2.dp).background(Color.Green.copy(alpha = dock.opacity)))
                }
            }.use { scene ->
                fun center(frame: Int): Int? = scene.render(1_000_000_000L + frame * 16_000_000L).use { image ->
                    val pixels = image.toComposeImageBitmap().toPixelMap()
                    val rows = (0 until 480).filter { y ->
                        (0 until 320).any { x -> pixels[x, y].red > .2f }
                    }
                    if (rows.isEmpty()) null else (rows.first() + rows.last()) / 2
                }
                assertTrue(requireNotNull(center(0)) in 361..366)
                expanded.value = true
                val centers = (1..60).mapNotNull(::center)
                assertEquals(99, centers.last())
                assertEquals(motion, centers.any { it in 130..350 }, "Cover must move only when enabled")
                fun dockGreen(frame: Int) = scene.render(1_000_000_000L + frame * 16_000_000L).use {
                    it.toComposeImageBitmap().toPixelMap()[0, 0].green
                }
                displacement.floatValue = 35f
                assertTrue(dockGreen(61) in .25f.. .45f)
                displacement.floatValue = 0f
                assertTrue(dockGreen(62) < .01f)
                displacement.floatValue = 80f
                assertTrue(dockGreen(63) > .7f)
                if (motion) {
                    val draggedAt = requireNotNull(center(64))
                    assertEquals(179, draggedAt)
                    expanded.value = false
                    val closing = (65..120).mapNotNull(::center)
                    assertTrue(closing.all { it >= draggedAt - 1 }, "Cover must not jump back up on release: $closing")
                    assertTrue(closing.last() in 361..366)
                }
            }
        }
    }
}
