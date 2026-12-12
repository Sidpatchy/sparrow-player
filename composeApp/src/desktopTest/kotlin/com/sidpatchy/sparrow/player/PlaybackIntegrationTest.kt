package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.extensions.SparrowClient
import com.sidpatchy.sparrow.opensubsonic.*
import java.io.File
import kotlin.test.*
import kotlinx.coroutines.*

/**
 * Opt-in end-to-end check using a disposable Sparrow instance with a multi-second audio fixture.
 */
class PlaybackIntegrationTest {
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
