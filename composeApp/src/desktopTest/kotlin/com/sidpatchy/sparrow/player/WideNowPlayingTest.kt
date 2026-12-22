@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.sidpatchy.sparrow.player

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import com.sidpatchy.sparrow.extensions.SonicRadioBatch
import com.sidpatchy.sparrow.opensubsonic.Track
import io.ktor.client.engine.mock.respond
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.*
import kotlinx.coroutines.*

class WideNowPlayingTest {
    private var time = 0L
    private val track = Track("one", "Opening", artist = "Artist", album = "Record", coverArt = "cover",
        duration = 120, suffix = "mp3", bitRate = 320, samplingRate = 44100)

    private suspend fun ImageComposeScene.frame() {
        Snapshot.sendApplyNotifications()
        time += 100_000_000L
        render(time).close()
        yield()
    }

    private fun ImageComposeScene.node(label: String) =
        semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true).singleOrNull {
            label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() ||
                it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label }
        }

    private suspend fun ImageComposeScene.waitFor(label: String): SemanticsNode {
        withTimeoutOrNull(5000) {
            while (node(label) == null) frame()
        } ?: fail("Missing $label: " + semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true).map {
            it.config.getOrNull(SemanticsProperties.ContentDescription) ?: it.config.getOrNull(SemanticsProperties.Text)
        })
        return assertNotNull(node(label), label)
    }

    private suspend fun ImageComposeScene.click(label: String) {
        assertTrue(waitFor(label).config[SemanticsActions.OnClick].action!!.invoke())
        frame()
    }

    private fun withPlayer(
        width: Int = 1920,
        height: Int = 1000,
        density: Density = Density(1f),
        check: suspend ImageComposeScene.(PlayerController) -> Unit,
    ) = runBlocking {
        val cover = ByteArrayOutputStream().also {
            ImageIO.write(BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB), "png", it)
        }.toByteArray()
        var retry = false
        val http = playerServer { call, method ->
            when (method) {
                "getOpenSubsonicExtensions" -> respond("""{"subsonic-response":{"status":"ok","openSubsonicExtensions":[
                    {"name":"songLyrics","versions":[1,2]}]}}""")
                "getCoverArt" -> respond(cover)
                "getLyricsBySongId" -> {
                    val id = call.url.parameters["id"]
                    if (id == "three" && !retry) {
                        retry = true
                        return@playerServer respond("""{"subsonic-response":{"status":"failed","error":{"code":0,"message":"Try again"}}}""")
                    }
                    val result = when (id) {
                        "one" -> """{"sparrowInstrumental":true,"sparrowSource":"Fixture",
                            "sparrowProviders":[{"id":"fixture","name":"Fixture"}]}"""
                        "two" -> """{"structuredLyrics":[{"lang":"en","synced":true,
                            "line":[{"start":0,"value":"First line"},{"start":11000,"value":"Second line"}]}]}"""
                        else -> """{"structuredLyrics":[]}"""
                    }
                    respond("""{"subsonic-response":{"status":"ok","lyricsList":$result}}""")
                }
                else -> null
            }
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val c = PlayerController(scope, http, RecordingAudio()) {}
        try {
            c.attachPersistence(memoryStore())
            c.music.configure(c.music.preferences.copy(
                cacheMiB = 0, remotePlaybackQuality = DownloadQuality("original"), coverMotion = false,
            ))
            c.login("https://example.test", "listener", "fixture", apiKey = true)
            awaitSnapshot { !c.busy }
            c.play(listOf(track, track.copy(id = "two", title = "Verse"), track.copy(id = "three", title = "Coda"))).join()
            c.expanded = true
            ImageComposeScene(width, height, density, coroutineContext = coroutineContext) { PlayerScreen(c, "") }.use { scene ->
                scene.frame()
                scene.check(c)
            }
        } finally {
            scope.cancel()
            http.close()
        }
    }

    @Test
    fun widePlayerKeepsCoverAndTransportThroughLyricAndTrackChanges() = withPlayer { c ->
        val art = waitFor("Album cover: Record").boundsInRoot
        assertTrue(art.width in 930f..950f && art.left >= 29f, "$art")
        assertTrue(waitFor("Playback position").boundsInRoot.width > 500f)
        val transport = waitFor("Pause").boundsInRoot
        assertTrue(transport.width >= 80f)
        assertNotNull(node("320 kbps"))
        assertNull(node("UP NEXT"))
        click("Lyrics")
        suspend fun checkLyrics(label: String) {
            val message = waitFor(label).boundsInRoot
            assertTrue(message.left > art.right && message.height > 0f, "$label: $message")
            assertEquals(art, waitFor("Album cover: Record").boundsInRoot)
            assertTrue(waitFor(c.current!!.title).boundsInRoot.left > art.right)
            assertTrue(waitFor("Pause").boundsInRoot.top > message.bottom)
        }
        checkLyrics("Instrumental")
        assertTrue(waitFor("Pause").boundsInRoot.top < transport.top + 100f)
        assertNotNull(node("Lyrics options"))
        click("Next track")
        checkLyrics("First line")
        click("Queue")
        val queue = waitFor("UP NEXT").boundsInRoot
        val lyric = waitFor("First line").boundsInRoot
        assertTrue(waitFor("Album cover: Record").boundsInRoot.right < lyric.left)
        assertTrue(lyric.right < queue.left)
        click("Queue")
        assertNull(node("UP NEXT"))
        click("Second line")
        awaitSnapshot { c.position == 11000L }
        constraints = Constraints.fixed(700, 500)
        repeat(3) { frame() }
        val smallArt = waitFor("Album cover: Record").boundsInRoot
        assertTrue(waitFor("Verse").boundsInRoot.left > smallArt.right)
        val line = waitFor("Second line").boundsInRoot
        assertTrue(smallArt.width > 240f && line.left > smallArt.right && line.height >= 30f)
        assertTrue(waitFor("Collapse now playing").boundsInRoot.bottom <= 500f)
        constraints = Constraints.fixed(1920, 1000)
        repeat(3) { frame() }
        click("Next track")
        checkLyrics("Lyrics are temporarily unavailable.")
        click("Retry")
        checkLyrics("No lyrics found for this track.")
        click("Lyrics")
        assertNull(node("No lyrics found for this track."))
        assertEquals(art, waitFor("Album cover: Record").boundsInRoot)
    }

    @Test
    fun openingLyricsKeepsTrackDetailsBesideTheFullCover() = withPlayer(1212, 672) { c ->
        c.music.configure(c.music.preferences.copy(widePlayerControls = WidePlayerControls.Icons))
        repeat(2) { frame() }
        val art = waitFor("Album cover: Record").boundsInRoot
        assertTrue(art.width > 590f)
        suspend fun checkHeading() {
            assertEquals(art, waitFor("Album cover: Record").boundsInRoot)
            for (label in listOf("Artist", c.current!!.title, "Record")) {
                val heading = waitFor(label).boundsInRoot
                assertTrue(heading.left > art.right && heading.bottom <= waitFor("Playback position").boundsInRoot.top)
            }
        }
        checkHeading()
        click("Lyrics")
        waitFor("Instrumental")
        checkHeading()
        click("Next track")
        waitFor("First line")
        checkHeading()
    }

    @Test
    fun wideControlStylesKeepTheSameArtworkAndPlayback() = withPlayer { c ->
        val cover = waitFor("Album cover: Record").boundsInRoot
        assertEquals(WidePlayerControls.Classic, c.music.preferences.widePlayerControls)
        val footer = waitFor("Collapse now playing").boundsInRoot
        val mute = waitFor("Mute or unmute").boundsInRoot
        assertTrue(footer.top > mute.bottom)
        assertEquals(mute.center.y, waitFor("Casting unavailable").boundsInRoot.center.y)
        for (name in listOf("Shuffle", "Repeat", "Queue", "Lyrics", "More")) {
            assertEquals(footer.center.y, waitFor(name).boundsInRoot.center.y, name)
        }
        click("Repeat")
        awaitSnapshot { c.repeatMode != 0 }
        c.music.configure(c.music.preferences.copy(widePlayerControls = WidePlayerControls.Labeled))
        repeat(2) { frame() }
        val labeled = waitFor("Lyrics")
        assertNotNull(labeled.config.getOrNull(SemanticsProperties.Text))
        val labelWidth = labeled.boundsInRoot.width
        val transport = waitFor("Pause").boundsInRoot
        c.music.configure(c.music.preferences.copy(widePlayerControls = WidePlayerControls.Icons))
        repeat(2) { frame() }
        for (name in listOf("Lyrics", "Queue")) {
            val icon = waitFor(name)
            assertNull(icon.config.getOrNull(SemanticsProperties.Text))
            assertTrue(icon.boundsInRoot.width < labelWidth)
        }
        assertEquals(transport, waitFor("Pause").boundsInRoot)
        assertEquals(waitFor("Mute or unmute").boundsInRoot.center.y, waitFor("Casting unavailable").boundsInRoot.center.y)
        click("Lyrics")
        waitFor("Instrumental")
        click("Queue")
        waitFor("UP NEXT")
        click("Queue")
        click("Lyrics")
        assertEquals(cover, waitFor("Album cover: Record").boundsInRoot)
        assertEquals(track, c.current)
        assertTrue(c.playing)
    }

    @Test
    fun hidingVolumeRemovesTheRowWithoutChangingPlaybackLevel() = withPlayer { c ->
        waitFor("Mute or unmute")
        val volume = c.volume
        for (style in WidePlayerControls.entries) {
            c.music.configure(c.music.preferences.copy(widePlayerControls = style, showPlayerVolume = false))
            repeat(2) { frame() }
            assertNull(node("Mute or unmute"))
            assertNull(node("Casting unavailable"))
            assertNotNull(node("Playback position"))
            click("Lyrics")
            waitFor("Instrumental")
            click("Lyrics")
        }
        constraints = Constraints.fixed(390, 844)
        repeat(3) { frame() }
        assertNull(node("Mute or unmute"))
        c.music.configure(c.music.preferences.copy(showPlayerVolume = true))
        waitFor("Mute or unmute")
        assertEquals(volume, c.volume)
    }

    @Test
    fun qualityFollowsTheCurrentTrackAndDeviceFallback() = withPlayer { c ->
        // These are the fields Sparrow returns for AAC and ALAC in the same container.
        val m4a = track.copy(suffix = "m4a", contentType = "audio/mp4")
        c.play(listOf(
            m4a.copy(id = "aac", bitRate = 192),
            m4a.copy(id = "alac", bitRate = 1411),
            track.copy(id = "opus", suffix = "opus", bitRate = 161, samplingRate = 48000),
        )).join()
        waitFor("192 kbps")
        click("Next track")
        waitFor("44.1")
        assertNull(node("1411 kbps"))
        click("Next track")
        // RecordingAudio doesn't support Ogg Opus, so the controller requests MP3.
        waitFor("192 kbps")
        assertEquals(DownloadQuality("mp3", 192), c.streamQuality)
        assertNull(node("161 kbps"))
        assertNull(node("44.1"))
    }

    @Test
    fun queueAndThumbsLeaveRoomForStationAndWrappedTitle() = withPlayer { c ->
        c.music.configure(c.music.preferences.copy(
            nowPlayingLayout = NowPlayingLayout.ArtworkAndQueue, ratingStyle = RatingStyle.Thumbs,
        ))
        frame()
        click("Lyrics")
        val queue = waitFor("UP NEXT").boundsInRoot
        val status = waitFor("Instrumental").boundsInRoot
        assertTrue(waitFor("Album cover: Record").boundsInRoot.right < status.left)
        assertTrue(status.right < queue.left)
        assertNotNull(node("Thumbs up"))
        assertNotNull(node("Repeat"))
        click("Queue")
        val title = "The first movement, performed live with the full orchestra and choir"
        val songs = (1..6).map { track.copy(id = "radio-$it", title = "$title ($it)") }
        c.playStation(requireNotNull(c.client), SonicRadioBatch("station", 1, songs), null).join()
        constraints = Constraints.fixed(1024, 650)
        repeat(3) { frame() }
        val station = waitFor("Your Radio  ›").boundsInRoot
        val cover = waitFor("Album cover: Record").boundsInRoot
        val heading = waitFor(songs.first().title).boundsInRoot
        assertTrue(station.bottom <= cover.top && cover.right < heading.left)
        assertTrue(heading.bottom <= 650f && heading.height > 50f)
        assertTrue(waitFor("Collapse now playing").boundsInRoot.height >= 44f)
    }

    @Test
    fun largeTextKeepsAllActionsReachableAtMinimumSize() = withPlayer(1400, 1000, Density(2f, 1.6f)) {
        waitFor("Album cover: Record")
        for (style in WidePlayerControls.entries) {
            it.music.configure(it.music.preferences.copy(widePlayerControls = style))
            repeat(2) { frame() }
            for (lyrics in listOf(false, true)) {
                if (lyrics) {
                    click("Lyrics")
                    waitFor("Instrumental")
                }
                for (label in listOf("More", "Lyrics", "Queue", "Collapse now playing", "Pause")) {
                    val button = waitFor(label).boundsInRoot
                    assertTrue(button.width >= 88f && button.height >= 88f && button.bottom <= 1000f && button.right <= 1400f,
                        "$style $label: $button")
                }
            }
            click("Lyrics")
        }
    }
}
