package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.extensions.SparrowClient
import com.sidpatchy.sparrow.opensubsonic.*
import kotlin.test.*
import kotlinx.coroutines.*

/**
 * Opt-in end-to-end check using a disposable Sparrow instance with a multi-second audio fixture.
 */
class PlaybackIntegrationTest {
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
