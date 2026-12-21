@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.sidpatchy.sparrow.player

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.use
import com.sidpatchy.sparrow.opensubsonic.Album
import com.sidpatchy.sparrow.opensubsonic.Track
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import kotlin.coroutines.coroutineContext
import kotlin.test.*
import kotlinx.coroutines.*

class TheaterTest {
    private var timeNanos = 0L

    private suspend fun withPlayer(
        http: HttpClient,
        signedIn: Boolean = true,
        test: suspend (PlayerController, PlayerSessionStore) -> Unit,
    ) {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val store = memoryStore(theater = true)
        val c = PlayerController(scope, http, RecordingAudio()) { fail("Theater sign-in must stay on the TV") }
        try {
            c.attachPersistence(store)
            c.music.configure(c.music.preferences.copy(cacheMiB = 0))
            if (signedIn) {
                c.login("https://example.test", "listener", "test", true)
                awaitSnapshot { !c.busy }
                assertNull(c.error)
            }
            test(c, store)
        } finally {
            scope.cancel()
            http.close()
        }
    }

    private suspend fun ImageComposeScene.frames() {
        // The default scene clock is fixed at zero. Advance past any focus
        // scrolling so the saved viewport reflects the last remote press.
        repeat(4) {
            Snapshot.sendApplyNotifications()
            timeNanos += 150_000_000L
            render(timeNanos).close()
            yield()
        }
    }

    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    private suspend fun ImageComposeScene.press(key: Key) {
        sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
        sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        frames()
    }

    private fun ImageComposeScene.nodes() = semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)

    private fun SemanticsNode.labels() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
        config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    private fun ImageComposeScene.expectFocus(label: String) {
        val focused = nodes().filter { it.config.getOrNull(SemanticsProperties.Focused) == true }
        assertTrue(focused.any { label in it.labels() },
            "Expected focus on $label, got ${focused.map { it.labels() }}. Visible: ${nodes().flatMap { it.labels() }}")
    }

    private suspend fun ImageComposeScene.enterText(text: String) {
        val editor = nodes().single { it.config.getOrNull(SemanticsProperties.Focused) == true }
        assertTrue(editor.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(text)))
        frames()
    }

    @Test
    fun deviceLoginShowsShortAddressAndBackCancelsPolling() = runBlocking {
        val request = CompletableDeferred<String>()
        val http = playerServer { call, method ->
            when (method) {
                "status" -> respond("""{"enabled":true}""")
                "device" -> {
                    request.complete(call.body.toByteArray().decodeToString())
                    respond("""{"deviceId":"private","userCode":"ABCD-EFGH","verificationUri":"https://example.test/tv",
                        "verificationUriComplete":"https://example.test/tv?code=ABCD-EFGH","expiresIn":300,"interval":60}""")
                }
                else -> null
            }
        }
        withPlayer(http, signedIn = false) { c, _ ->
            ImageComposeScene(1280, 720) { TheaterScreen(c) }.use { scene ->
                scene.frames()
                assertNull(TheaterNavigation(c).back)
                scene.press(Key.DirectionDown)
                scene.expectFocus("Sign in with Authentik")
                scene.press(Key.Enter)
                assertTrue(scene.nodes().any { "Enter your server address." in it.labels() })
                scene.press(Key.DirectionUp)
                scene.enterText("example.test")
                assertFalse(scene.nodes().any { "Enter your server address." in it.labels() })
                scene.press(Key.DirectionDown)
                scene.press(Key.Enter)
                awaitSnapshot { c.deviceCode != null }
                assertContains(request.await(), "Sparrow Theater")
                scene.frames()
                scene.expectFocus("Cancel")
                val labels = scene.nodes().flatMap { it.labels() }
                assertContains(labels, "ABCD-EFGH")
                assertContains(labels, "https://example.test/tv")
                assertFalse(labels.any { it.contains("?code=") || it.contains("private") })
                scene.press(Key.Escape)
                awaitSnapshot { !c.busy }
                assertNull(c.deviceCode)
                assertNull(c.deviceVerificationUrl)
                scene.frames()
                assertTrue(scene.nodes().any { "Sign in with Authentik" in it.labels() })
                assertTrue(scene.nodes().any { it.config.getOrNull(SemanticsProperties.EditableText)?.text == "example.test" })
            }
        }
    }

    @Test
    fun selectEnablesTypingAndSystemBackCancelsSignOut() = runBlocking {
        val http = playerServer { _, method ->
            when (method) {
                "status" -> respond("""{"enabled":true}""")
                "device" -> respond("""{"deviceId":"private","userCode":"code","verificationUri":"https://example.test/tv",
                    "verificationUriComplete":"https://example.test/tv?code=code","expiresIn":300,"interval":0}""")
                "token" -> respond("""{"username":"listener","apiKey":"approved"}""")
                else -> null
            }
        }
        withPlayer(http, signedIn = false) { c, store ->
            var back: (() -> Unit)? = null
            ImageComposeScene(1280, 720) {
                CompositionLocalProvider(LocalSelectToEdit provides true) {
                    TheaterScreen(c, onBackChanged = { back = it })
                }
            }.use { scene ->
                scene.frames()
                scene.expectFocus("Server address")
                assertNull(back)
                assertFalse(scene.nodes().any { it.config.getOrNull(SemanticsProperties.IsEditable) == true })
                scene.press(Key.DirectionCenter)
                scene.enterText("https://example.test")
                scene.press(Key.DirectionDown)
                scene.press(Key.Enter)
                awaitSnapshot { !c.busy }
                assertNull(c.error)
                val owner = assertNotNull(store.connection())
                assertEquals("approved", store.credential(owner))
                scene.frames()
                scene.expectFocus("Browse library")
                assertNull(back)
                c.navigate("Settings")
                awaitSnapshot { !c.busy }
                scene.frames()
                scene.press(Key.DirectionDown)
                scene.expectFocus("Sign out")
                scene.press(Key.Enter)
                scene.expectFocus("Cancel")
                scene.press(Key.DirectionRight)
                scene.expectFocus("Sign out")
                // Android owns the key and dispatches a single callback.
                scene.press(Key.Back)
                scene.expectFocus("Sign out")
                assertNotNull(back).invoke()
                scene.frames()
                scene.press(Key.Enter)
                scene.expectFocus("Cancel")
                scene.press(Key.DirectionRight)
                scene.press(Key.Enter)
                awaitSnapshot { c.client == null }
                scene.frames()
                scene.expectFocus("Server address")
                assertNull(back)
                assertNull(store.connection())
                assertNull(store.credential(owner))
            }
        }
    }

    @Test
    fun arrowsSelectPlaybackAndBackRestoreTheScrolledShelf() = runBlocking {
        val albums = (1..12).joinToString { """{"id":"$it","name":"Album $it","artist":"Artist"}""" }
        val http = playerServer { _, method ->
            when (method) {
                "getAlbumList2" -> respond("""{"subsonic-response":{"status":"ok","albumList2":{"album":[$albums]}}}""")
                "getAlbum" -> respond("""{"subsonic-response":{"status":"ok","album":{"id":"8","name":"Album 8",
                    "artist":"Artist","song":[{"id":"1","title":"First","duration":120},
                    {"id":"2","title":"Second","duration":120}]}}}""")
                else -> null
            }
        }
        withPlayer(http) { c, _ ->
            ImageComposeScene(960, 540) { TheaterScreen(c) }.use { scene ->
                scene.frames()
                scene.expectFocus("Album 1")
                repeat(7) { scene.press(Key.DirectionRight) }
                scene.expectFocus("Album 8")
                scene.press(Key.Enter)
                awaitSnapshot { !c.busy }
                scene.frames()
                scene.expectFocus("Play")
                scene.press(Key.Enter)
                awaitSnapshot { c.playing }
                scene.frames()
                scene.expectFocus("Pause")
                assertEquals(listOf("First", "Second"), c.queue.map { it.title })
                scene.press(Key.Spacebar)
                awaitSnapshot { !c.playing }
                scene.press(Key.DirectionUp)
                scene.expectFocus("Seek ten seconds left or right")
                scene.press(Key.DirectionRight)
                awaitSnapshot { c.position == 10_000L }
                scene.press(Key.Escape)
                scene.expectFocus("Play")
                scene.press(Key.Escape)
                scene.expectFocus("Album 8")
                assertNull(TheaterNavigation(c).back)
                scene.press(Key.DirectionUp)
                scene.expectFocus("Home")
                scene.press(Key.DirectionRight)
                scene.expectFocus("Library")
                scene.press(Key.Enter)
                awaitSnapshot { !c.busy }
                scene.frames()
                scene.expectFocus("Albums")
                scene.press(Key.Escape)
                awaitSnapshot { !c.busy }
                scene.frames()
                scene.expectFocus("Album 8")
            }
        }
    }

    @Test
    fun submittingSearchWaitsForResultsAndBackRestoresTheAlbum() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val album = """{"id":"a","name":"Blue Hour","artist":"Sundial"}"""
        val http = playerServer { _, method ->
            when (method) {
                "search3" -> {
                    release.await()
                    respond("""{"subsonic-response":{"status":"ok","searchResult3":{"album":[$album]}}}""")
                }
                "getAlbum" -> respond("""{"subsonic-response":{"status":"ok","album":$album}}""")
                else -> null
            }
        }
        withPlayer(http) { c, _ ->
            c.navigate("Search")
            awaitSnapshot { !c.busy }
            ImageComposeScene(1280, 720) { TheaterScreen(c) }.use { scene ->
                scene.frames()
                scene.enterText("Blue Hour")
                val editor = scene.nodes().single { it.config.getOrNull(SemanticsProperties.Focused) == true }
                assertTrue(editor.config[SemanticsActions.OnImeAction].action!!.invoke())
                awaitSnapshot { c.searchQuery == "Blue Hour" }
                scene.frames()
                scene.expectFocus("Search artists, albums and tracks")
                release.complete(Unit)
                awaitSnapshot { !c.busy }
                scene.frames()
                scene.expectFocus("Blue Hour")
                scene.press(Key.DirectionCenter)
                awaitSnapshot { !c.busy }
                scene.frames()
                assertEquals("a", c.selectedAlbum?.id)
                scene.press(Key.Back)
                scene.expectFocus("Blue Hour")
                scene.press(Key.Back)
                awaitSnapshot { !c.busy }
                assertEquals("Home", c.page)
            }
        }
    }

    @Test
    fun failedPageCanBeRetriedWithoutLosingTheLastRow() = runBlocking {
        val first = (1..100).joinToString { """{"id":"$it","name":"Album $it"}""" }
        var nextRequests = 0
        val http = playerServer { request, method ->
            if (method != "getAlbumList2" || request.url.parameters["type"] != "alphabeticalByName")
                return@playerServer null
            if (request.url.parameters["offset"] == "0") {
                respond("""{"subsonic-response":{"status":"ok","albumList2":{"album":[$first]}}}""")
            } else if (++nextRequests == 1) {
                respond("""{"subsonic-response":{"status":"failed","error":{"code":0,"message":"Try again"}}}""")
            } else {
                respond("""{"subsonic-response":{"status":"ok","albumList2":{"album":[{"id":"101","name":"Last"}]}}}""")
            }
        }
        withPlayer(http) { c, _ ->
            c.navigate("Library")
            awaitSnapshot { !c.busy }
            c.navigate("Albums")
            awaitSnapshot { !c.busy }
            ImageComposeScene(960, 540) { TheaterScreen(c) }.use { scene ->
                scene.frames()
                scene.expectFocus("Album 1")
                repeat(19) { scene.press(Key.DirectionDown) }
                scene.expectFocus("Album 96")
                awaitSnapshot { !c.busy && c.error != null }
                scene.frames()
                scene.press(Key.DirectionDown)
                scene.expectFocus("Load more")
                scene.press(Key.Enter)
                awaitSnapshot { !c.busy }
                scene.frames()
                assertNull(c.error)
                assertEquals(2, nextRequests)
                assertEquals(101, c.albums.size)
                assertFalse(c.moreAlbums)
                scene.press(Key.DirectionDown)
                scene.expectFocus("Last")
            }
        }
    }

    @Test
    fun selectingAnEditionAndUndoingRadioKeepsFocusAndTheQueue() = runBlocking {
        val deluxe = """{"id":"d","name":"Album","version":"Deluxe","song":[
            {"id":"1","title":"Song","albumId":"d","duration":300},{"id":"2","title":"Second","duration":300}]}"""
        val http = playerServer { _, method ->
            when (method) {
                "getOpenSubsonicExtensions" -> respond("""{"subsonic-response":{"status":"ok","openSubsonicExtensions":[
                    {"name":"sparrowEditions","versions":[1]},{"name":"sparrowSonicDiscovery","versions":[1]}]}}""")
                "getSparrowAlbumGroup" -> respond("""{"subsonic-response":{"status":"ok","albumGroup":{
                    "id":"group","name":"Album","artistId":"artist",
                    "edition":[{"id":"a","name":"Album","version":"Original"},$deluxe],
                    "album":{"id":"a","name":"Album","song":[{"id":"1","title":"Song","duration":300}]}}}}""")
                "getAlbum" -> respond("""{"subsonic-response":{"status":"ok","album":$deluxe}}""")
                "startSparrowRadio" -> respond("""{"subsonic-response":{"status":"ok","sonicRadio":{
                    "stationId":"radio","revision":1,"entry":[{"id":"3","title":"Discovery","duration":300}]}}}""")
                else -> null
            }
        }
        withPlayer(http) { c, _ ->
            c.openAlbum(Album("a", "Album", sparrowAlbumGroupId = "group"))
            awaitSnapshot { !c.busy }
            ImageComposeScene(960, 540) { TheaterScreen(c) }.use { scene ->
                scene.frames()
                scene.expectFocus("Play")
                scene.press(Key.DirectionLeft)
                scene.expectFocus("Original")
                scene.press(Key.DirectionDown)
                scene.expectFocus("Deluxe")
                scene.press(Key.Enter)
                awaitSnapshot { !c.busy }
                scene.frames()
                assertEquals("d", c.selectedAlbum?.id)
                scene.expectFocus("Play")
                scene.press(Key.Enter)
                awaitSnapshot { c.playing }
                scene.frames()
                scene.press(Key.DirectionDown)
                scene.press(Key.DirectionRight)
                scene.press(Key.DirectionRight)
                scene.expectFocus("Radio")
                scene.press(Key.Enter)
                awaitSnapshot { c.canUndoRadio }
                scene.frames()
                scene.expectFocus("Undo radio")
                assertEquals(listOf("1", "3"), c.queue.map { it.id })
                repeat(3) { scene.press(Key.DirectionLeft) }
                scene.expectFocus("Queue")
                scene.press(Key.Enter)
                repeat(3) { scene.press(Key.DirectionRight) }
                scene.press(Key.DirectionUp)
                scene.press(Key.DirectionUp)
                scene.expectFocus("End radio")
                scene.press(Key.Enter)
                awaitSnapshot { !c.radioActive }
                scene.frames()
                scene.expectFocus("Song")
                scene.press(Key.Escape)
                repeat(3) { scene.press(Key.DirectionRight) }
                scene.expectFocus("Undo radio")
                scene.press(Key.Enter)
                awaitSnapshot { !c.canUndoRadio }
                scene.frames()
                scene.expectFocus("Radio")
                assertEquals(listOf("1", "2"), c.queue.map { it.id })
                scene.press(Key.Escape)
                scene.expectFocus("Play")
                scene.press(Key.Enter)
                scene.expectFocus("Pause")
            }
        }
    }

    @Test
    fun lyricsFollowTheRestoredClockAndScrubsInBothDirections() = runBlocking {
        fun server() = playerServer { _, method ->
            when (method) {
                "getOpenSubsonicExtensions" -> respond("""{"subsonic-response":{"status":"ok","openSubsonicExtensions":[
                    {"name":"songLyrics","versions":[1,2]}]}}""")
                "getLyricsBySongId" -> {
                    val lines = (0..60).joinToString { """{"start":${it * 1000},"value":"Line $it"}""" }
                    respond("""{"subsonic-response":{"status":"ok","lyricsList":{"structuredLyrics":[
                        {"lang":"en","synced":true,"offset":200,"line":[$lines]}]}}}""")
                }
                else -> null
            }
        }
        val store = memoryStore(theater = true)
        val initial = CoroutineScope(coroutineContext + SupervisorJob())
        val first = PlayerController(initial, server(), RecordingAudio()) {}
        try {
            first.attachPersistence(store)
            first.login("https://example.test", "listener", "test", true)
            awaitSnapshot { !first.busy }
            first.play(listOf(Track("one", "First", duration = 61))).join()
            first.togglePlayback().join()
            first.seek(32_875).join()
            first.shutdown()
        } finally {
            initial.cancel()
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val c = PlayerController(scope, server(), RecordingAudio()) {}
        try {
            c.attachPersistence(store)
            c.restoreLastSession()
            awaitSnapshot { !c.busy && c.current != null }
            assertEquals(32_875L, c.position)
            ImageComposeScene(800, 450) {
                LyricsPanel(c, requireNotNull(c.client), "one", Modifier, remote = true)
            }.use { scene ->
                suspend fun expectLine(n: Int) {
                    scene.frames()
                    val selected = scene.nodes().filter { it.config.getOrNull(SemanticsProperties.Selected) == true }
                    assertTrue(selected.any { "Line $n" in it.labels() }, "Expected $n, got ${selected.map { it.labels() }}")
                }
                withTimeout(5000) {
                    while (scene.nodes().none { "Line 33" in it.labels() }) scene.frames()
                }
                expectLine(33)
                val row = scene.nodes().first { "Line 34" in it.labels() }
                assertTrue(row.config[SemanticsActions.RequestFocus].action!!.invoke())
                scene.frames()
                assertTrue(scene.nodes().any { "Follow playback" in it.labels() })
                c.togglePlayback().join()
                c.seek(5_950).join()
                expectLine(6)
                assertFalse(scene.nodes().any { "Follow playback" in it.labels() })
                c.seek(42_250).join()
                expectLine(42)
                c.togglePlayback().join()
                c.seek(12_799).join()
                expectLine(12)
                c.seek(12_800).join()
                expectLine(13)
            }
        } finally {
            c.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun duplicatedTracksAndRestrictedLyricsUseTheSelectedQueuePosition() = runBlocking {
        val song = """{"id":"one","title":"First","duration":180}"""
        val http = playerServer { _, method ->
            when (method) {
                "getOpenSubsonicExtensions" -> respond("""{"subsonic-response":{"status":"ok","openSubsonicExtensions":[
                    {"name":"songLyrics","versions":[1,2]}]}}""")
                "getPlaylists" -> respond("""{"subsonic-response":{"status":"ok","playlists":{
                    "playlist":[{"id":"p","name":"Playlist","songCount":3}]}}}""")
                "getPlaylist" -> respond("""{"subsonic-response":{"status":"ok","playlist":{"id":"p","name":"Playlist",
                    "entry":[$song,{"id":"two","title":"Second","duration":180},$song]}}}""")
                "getLyricsBySongId" -> respond("""{"subsonic-response":{"status":"ok","lyricsList":{
                    "sparrowSource":"YouTube Music","sparrowNoStore":true,"structuredLyrics":[
                    {"lang":"en","synced":true,"line":[{"start":2000,"value":"A timed line"}]}]}}}""")
                else -> null
            }
        }
        withPlayer(http) { c, _ ->
            ImageComposeScene(1280, 720) { TheaterScreen(c) }.use { scene ->
                scene.frames()
                scene.expectFocus("Playlist")
                scene.press(Key.Enter)
                awaitSnapshot { !c.busy }
                scene.frames()
                repeat(3) { scene.press(Key.DirectionDown) }
                scene.expectFocus("First")
                scene.press(Key.Enter)
                awaitSnapshot { c.playing }
                assertEquals(2, c.index)
                scene.frames()
                scene.press(Key.MediaPlayPause)
                awaitSnapshot { !c.playing }
                scene.press(Key.DirectionDown)
                scene.expectFocus("Lyrics")
                scene.press(Key.Enter)
                withTimeout(5000) {
                    while (scene.nodes().none { "A timed line" in it.labels() }) scene.frames()
                }
                repeat(3) { scene.press(Key.DirectionRight) }
                scene.expectFocus("A timed line")
                scene.press(Key.Enter)
                awaitSnapshot { c.position == 2000L }
                assertNull(c.music.cachedLyrics("one"))
                scene.press(Key.Escape)
                scene.expectFocus("Lyrics")
                scene.press(Key.DirectionLeft)
                scene.press(Key.Enter)
                assertTrue(scene.nodes().any { "Queue · 3 of 3" in it.labels() })
                scene.press(Key.Escape)
                scene.expectFocus("Queue")
                scene.press(Key.Escape)
                scene.expectFocus("Current track")
                assertEquals(1, scene.nodes().count { "Current track" in it.labels() })
            }
        }
    }
}
