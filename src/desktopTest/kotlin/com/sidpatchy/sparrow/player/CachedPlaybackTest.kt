package com.sidpatchy.sparrow.player

import androidx.compose.runtime.snapshots.Snapshot
import com.sidpatchy.sparrow.opensubsonic.*
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlinx.coroutines.*

class CachedPlaybackTest {
    private class RecordingAudio : AudioEngine {
        override val prefersCachedAudio = true
        override val supportsOggOpus = false
        var local: String? = null
        var format = ""
        var loads = 0
        var playback = AudioState()

        override suspend fun load(client: OpenSubsonicClient, track: Track, positionMs: Long,
            localSource: String?, format: String, bitrate: Int) {
            local = localSource
            this.format = format
            loads++
            playback = AudioState(positionMs, paused = false)
        }

        override suspend fun state() = playback
        override suspend fun seek(positionMs: Long) { playback = playback.copy(positionMs = positionMs) }
        override suspend fun pause(paused: Boolean) { playback = playback.copy(paused = paused) }
        override suspend fun volume(value: Int) {}
        override suspend fun stop() { playback = AudioState() }
        override fun close() {}
    }

    @Test
    fun remotePlaybackUsesCachedBytesAndSystemSkipsRespectTheQueueAndPause() = runBlocking<Unit> {
        val bytes = byteArrayOf(1, 2, 3, 4)
        val firstDownload = AtomicInteger()
        val finishDownload = CompletableDeferred<Unit>()
        val http = HttpClient(MockEngine { request ->
            val method = request.url.encodedPath.substringAfterLast('/').substringBefore('.')
            if (method == "downloadSparrowAudio") {
                assertEquals("mp3", request.url.parameters["format"])
                if (request.url.parameters["id"] == "1") {
                    firstDownload.incrementAndGet()
                    finishDownload.await()
                }
                return@MockEngine respond(bytes, headers = headersOf(HttpHeaders.ContentType, "audio/mpeg"))
            }
            val body = when (method) {
                "getOpenSubsonicExtensions" ->
                    ""","openSubsonicExtensions":[{"name":"sparrowDownloadTranscoding","versions":[1]}]"""
                "getUser" -> ""","user":{"username":"listener","downloadRole":true}"""
                "getScanStatus" -> ""","scanStatus":{"scanning":false}"""
                "getAlbumList2" -> ""","albumList2":{}"""
                "getPlayQueue" -> ""","playQueue":{}"""
                "getArtists" -> ""","artists":{}"""
                "getPlaylists" -> ""","playlists":{}"""
                "getGenres" -> ""","genres":{}"""
                else -> ""
            }
            respond("""{"subsonic-response":{"status":"ok"$body}}""")
        })
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val audio = RecordingAudio()
        val c = PlayerController(scope, http, audio) {}
        val endpoint = "https://${UUID.randomUUID()}.example"
        val first = Track("1", "First", suffix = "flac", duration = 60)
        val second = Track("2", "Second", suffix = "flac", duration = 60)
        val tracks = listOf(first, second, first)
        try {
            val storage = object : PlayerStorage {
                val values = mutableMapOf<String, String>()
                override fun read(key: String) = values[key]
                override fun write(key: String, value: String) { values[key] = value }
                override fun remove(key: String) { values.remove(key) }
            }
            c.attachPersistence(PlayerSessionStore(storage))
            c.music.configure(c.music.preferences.copy(unmeteredOnly = false))
            c.login(endpoint, "listener", "test", true)
            withTimeout(5000) { while (c.busy) yield() }
            assertNull(c.error)
            assertFalse(c.localConnection)
            c.play(tracks).join()
            assertNull(audio.local)
            assertEquals(DownloadQuality("mp3", 192), c.streamQuality)
            // Move the window while the first file is still arriving.
            awaitSnapshot { firstDownload.get() > 0 }
            c.skipFromSystem(forward = true).join()
            Snapshot.sendApplyNotifications()
            yield()
            finishDownload.complete(Unit)
            awaitSnapshot { c.music.library.copies.size == 2 }
            assertEquals(1, firstDownload.get())
            c.skipFromSystem(forward = false).join()

            c.skipFromSystem(forward = true).join()
            assertContentEquals(bytes, File(assertNotNull(audio.local)).readBytes())
            assertEquals(DownloadQuality("mp3", 128), c.localQuality)
            assertEquals("mp3", audio.format)
            assertNull(c.streamQuality)
            c.seek(9000).join()
            c.skipFromSystem(forward = false).join()
            assertEquals(0, c.index)
            assertFalse(c.canSkipPrevious)
            assertTrue(c.playing)

            c.togglePlayback().join()
            val loads = audio.loads
            c.skipFromSystem(forward = true).join()
            c.skipFromSystem(forward = true).join()
            assertEquals(2, c.index)
            assertFalse(c.canSkipNext)
            assertFalse(c.playing)
            assertEquals(loads, audio.loads)
            c.togglePlayback().join()
            assertEquals(0L, c.position)
            assertTrue(c.playing)
            assertNotNull(audio.local)
        } finally {
            scope.cancel()
            c.music.close(clear = true)
            http.close()
        }
    }

    private suspend fun awaitSnapshot(ready: () -> Boolean) = withTimeout(5000) {
        while (!ready()) {
            Snapshot.sendApplyNotifications()
            delay(10)
        }
    }
}
