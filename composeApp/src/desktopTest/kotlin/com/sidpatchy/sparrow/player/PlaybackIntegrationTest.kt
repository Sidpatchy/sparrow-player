package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.extensions.SparrowClient
import com.sidpatchy.sparrow.opensubsonic.*
import com.sun.net.httpserver.HttpServer
import io.ktor.http.Url
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*
import kotlinx.coroutines.*

/**
 * Opt-in end-to-end check using a disposable Sparrow instance with a multi-second audio fixture.
 */
class PlaybackIntegrationTest {
    @Test
    fun restoredAndScrubbedAudioEndAtTheSameClockPosition() = runBlocking<Unit> {
        val fixture = System.getenv("SPARROW_TRANSITION_FIXTURE") ?: return@runBlocking
        val file = File(fixture, "out.wav")
        val engine = NativeAudioEngine()
        desktopHttpClient().use { http ->
            val client = OpenSubsonicClient("https://audio.example", http, Credentials.ApiKey("fixture"))
            val track = Track("song", "Song", duration = 3)
            suspend fun checkEnd() {
                withTimeout(5000) { while (!engine.state().ended) delay(20) }
                val end = engine.state().positionMs
                assertTrue(end in 2998L..3001L, "Last sample was reported at $end ms")
            }
            try {
                engine.volume(0)
                engine.load(client, track, 1537, file.path)
                checkEnd()
                engine.load(client, track, 0, file.path)
                engine.pause(true)
                engine.seek(2173)
                engine.seek(1011)
                assertTrue(engine.state().paused)
                assertEquals(1011L, engine.state().positionMs)
                engine.pause(false)
                checkEnd()
            } finally {
                engine.close()
            }
        }
    }

    @Test
    fun droppedOriginalStreamResumesAtTheMissingByte() = runBlocking<Unit> {
        val fixture = System.getenv("SPARROW_TRANSITION_FIXTURE") ?: return@runBlocking
        val audio = File(fixture, "out.wav").readBytes()
        val cut = audio.size / 2
        val offsets = CopyOnWriteArrayList<Int>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/rest/stream.view") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0
            offsets.add(start)
            exchange.responseHeaders.add("Content-Type", "audio/wav")
            exchange.responseHeaders.add("Accept-Ranges", "bytes")
            exchange.responseHeaders.add("Connection", "close")
            if (range != null) exchange.responseHeaders.add("Content-Range", "bytes $start-${audio.lastIndex}/${audio.size}")
            exchange.sendResponseHeaders(if (range == null) 200 else 206, (audio.size - start).toLong())
            // Advertise the whole file but drop the socket halfway through the first response.
            val end = if (start < cut) cut else audio.size
            exchange.responseBody.write(audio, start, end - start)
            exchange.close()
        }
        server.start()
        val engine = NativeAudioEngine()
        desktopHttpClient().use { http ->
            val client = OpenSubsonicClient("http://127.0.0.1:${server.address.port}", http, Credentials.ApiKey("fixture"))
            try {
                engine.volume(0)
                // The complete byte count must also win over stale duration metadata.
                engine.load(client, Track("first", "First", duration = 30, size = audio.size.toLong()), 0)
                withTimeout(8_000) { while (!engine.state().ended) delay(20) }
                assertContains(offsets, cut)
                assertTrue(engine.state().positionMs in 2_998L..3_001L)
            } finally {
                engine.close()
                server.stop(0)
            }
        }
    }

    @Test
    fun shortStreamResumesBeforePlayingThePreparedSuccessor() = runBlocking<Unit> {
        val fixture = System.getenv("SPARROW_TRANSITION_FIXTURE") ?: return@runBlocking
        val audio = File(fixture, "out.wav").readBytes()
        val requests = CopyOnWriteArrayList<Pair<String, Long>>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val base = "http://127.0.0.1:${server.address.port}"
        // A clean HTTP EOF after only three seconds of a six-second song. Serve
        // the remaining three seconds when the player requests the missing half.
        server.createContext("/rest/stream.view") { exchange ->
            val params = Url("$base${exchange.requestURI}").parameters
            requests.add(requireNotNull(params["id"]) to (params["timeOffset"]?.toLong() ?: 0L))
            exchange.responseHeaders.add("Content-Type", "audio/wav")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { it.write(audio) }
        }
        server.start()
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val http = playerServer { _, _ -> null }
        val engine = NativeAudioEngine()
        val c = PlayerController(scope, http, engine) {}
        try {
            c.attachPersistence(memoryStore(theater = true))
            c.music.configure(c.music.preferences.copy(pauseTransfers = true,
                localPlaybackQuality = DownloadQuality("opus"), remotePlaybackQuality = DownloadQuality("opus")))
            c.login(base, "listener", "test", true)
            awaitSnapshot { !c.busy }
            c.changeVolume(0)
            c.play(listOf(Track("first", "First", duration = 6), Track("next", "Next", duration = 3))).join()
            awaitSnapshot { ("next" to 0L) in requests }
            awaitSnapshot { c.index != 0 || c.error != null || ("first" to 3L) in requests }
            assertNull(c.error)
            assertEquals(0, c.index, "Unexpected handoff after requests $requests")
            awaitSnapshot { c.index == 0 && c.position > 3500 }
            awaitSnapshot { c.index == 1 }
            assertEquals(listOf(0L, 3L), requests.filter { it.first == "first" }.map { it.second })
            c.togglePlayback().join()
            c.seek(875).join()
            assertEquals(875L, c.playbackClock.positionMs)
            c.togglePlayback().join()
            awaitSnapshot { !c.playing }
            assertNull(c.error)
        } finally {
            scope.cancel()
            engine.close()
            c.music.close(clear = true)
            http.close()
            server.stop(0)
        }
    }

    @Test
    fun localAudioUsesOneOutputAcrossTrackBoundaries() = runBlocking {
        val fixture = System.getenv("SPARROW_TRANSITION_FIXTURE") ?: return@runBlocking
        val first = Track("out", "Outgoing", duration = 3)
        val second = Track("in", "Incoming", duration = 3)
        val engine = NativeAudioEngine()
        val format = "raw"
        engine.volume(5)
        desktopHttpClient().use { http ->
            val client = OpenSubsonicClient("https://audio.example", http, Credentials.ApiKey("fixture"))
            try {
                for (fadeMs in listOf(0L, 900L)) {
                    engine.load(client, first, 0, File(fixture, "out.wav").path, format)
                    val output = assertNotNull(engine.outputDescription)
                    engine.prepareNext(
                        PreparedAudio(1, client, second, File(fixture, "in.wav").path, null,
                            DownloadQuality("original"), fadeMs)
                    )
                    val transition = withTimeout(6_000) {
                        var state = engine.state()
                        while (state.queueToken == null && !state.ended) {
                            delay(10)
                            state = engine.state()
                        }
                        state
                    }
                    assertEquals(1L, transition.queueToken)
                    assertEquals(3_000L, transition.previousEndMs)
                    assertEquals(output, engine.outputDescription)
                    withTimeout(5_000) { while (!engine.state().ended) delay(20) }
                    assertTrue(engine.state().positionMs in 2_998L..3_001L)
                    engine.stop()
                }
            } finally {
                engine.close()
            }
        }
    }

    @Test
    fun serverAndNativeAudio() = runBlocking {
        val url = System.getenv("SPARROW_TEST_URL") ?: return@runBlocking
        val name = requireNotNull(System.getenv("SPARROW_TEST_USERNAME"))
        val password = requireNotNull(System.getenv("SPARROW_TEST_PASSWORD"))
        val engine = NativeAudioEngine()
        desktopHttpClient().use { http ->
            val client = OpenSubsonicClient(url, http, Credentials.Password(name, password))
            try {
                client.ping()
                val capabilities = client.extensions().map { it.name }
                assertTrue("sparrowEditions" in capabilities)
                assertTrue(client.user(name).adminRole)
                val artist = client.artists().first()
                val sparrow = SparrowClient(client)
                val group = sparrow.albumGroup(sparrow.albumGroups(artist.id).first().id)
                val album = assertNotNull(group.album)
                val track = album.song.first()
                assertTrue(client.search(track.title).song.any { it.id == track.id })
                assertTrue(client.albums().any { it.id == album.id })
                val settings = sparrow.librarySettings()
                assertFalse(settings.operatorManaged)
                assertEquals(settings, sparrow.setLibraryRoots(settings.roots))
                engine.load(client, track, 0)
                engine.volume(0)
                withTimeout(15_000) {
                    while (engine.state().positionMs < 500) delay(250)
                }
                val started = engine.state().positionMs
                client.saveQueue(album.song, 0, started, indexed = true)
                withTimeout(5000) {
                    while (engine.state().positionMs < started + 3500) delay(100)
                }
                engine.pause(true)
                assertTrue(engine.state().paused)
                engine.seek(2000)
                withTimeout(5000) {
                    while (engine.state().positionMs !in 1800..2300) delay(100)
                }
                client.saveQueue(album.song, 0, engine.state().positionMs, indexed = true)
                val saved = client.queue(indexed = true)
                assertEquals(track.id, saved.entry.first().id)
                assertEquals(0, saved.currentIndex)
                assertTrue(saved.position in 1800..2300)
                engine.stop()
                engine.load(client, saved.entry.first(), saved.position)
                withTimeout(10_000) {
                    while (engine.state().positionMs < saved.position) delay(250)
                }
                engine.pause(true)
                assertTrue(engine.state().paused)
            } finally {
                engine.close()
            }
        }
    }
}
