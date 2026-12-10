package com.sidpatchy.sparrow.player

import androidx.compose.runtime.snapshots.Snapshot
import com.sidpatchy.sparrow.extensions.SonicRadioBatch
import com.sidpatchy.sparrow.opensubsonic.*
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.request.*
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

        suspend fun advanceThroughStartup(controller: PlayerController) {
            repeat(5) {
                val next = playback.positionMs + 2000
                playback = playback.copy(positionMs = next)
                withTimeout(2000) { while (controller.position != next) delay(10) }
            }
        }
    }

    @Test
    fun remotePlaybackUsesCachedBytesAndSystemSkipsRespectTheQueueAndPause() = runBlocking<Unit> {
        val bytes = byteArrayOf(1, 2, 3, 4)
        val firstDownload = AtomicInteger()
        val finishDownload = CompletableDeferred<Unit>()
        val pins = AtomicInteger()
        val http = playerServer { request, method ->
            val params = request.url.parameters
            when (method) {
                "stream" -> {
                    if (params["format"] == "raw") assertNull(params["maxBitRate"])
                    else {
                        assertEquals("mp3", params["format"])
                        assertEquals("192", params["maxBitRate"])
                        if (params["id"] == "1") {
                            firstDownload.incrementAndGet()
                            finishDownload.await()
                        }
                    }
                    respond(bytes, headers = headersOf(HttpHeaders.ContentType, "audio/mpeg"))
                }
                "downloadSparrowAudio" -> {
                    assertEquals("2", params["id"])
                    assertEquals("mp3", params["format"])
                    assertEquals("128", params["maxBitRate"])
                    pins.incrementAndGet()
                    respond(bytes, headers = headersOf(HttpHeaders.ContentType, "audio/mpeg"))
                }
                else -> null
            }
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val audio = RecordingAudio()
        val c = PlayerController(scope, http, audio) {}
        val endpoint = "https://${UUID.randomUUID()}.example"
        val first = Track("1", "First", suffix = "flac", duration = 60)
        val second = Track("2", "Second", suffix = "flac", duration = 60)
        val tracks = listOf(first, second, first)
        try {
            c.attachPersistence(memoryStore())
            c.music.configure(c.music.preferences.copy(unmeteredOnly = false))
            c.login(endpoint, "listener", "test", true)
            withTimeout(5000) { while (c.busy) yield() }
            assertNull(c.error)
            assertFalse(c.localConnection)
            c.play(tracks).join()
            assertNull(audio.local)
            assertEquals(DownloadQuality("mp3", 192), c.streamQuality)
            awaitSnapshot { c.music.status == "Waiting for smooth playback" }
            assertEquals(0, firstDownload.get())
            audio.advanceThroughStartup(c)
            awaitSnapshot { firstDownload.get() > 0 }
            // A skip prioritizes the new stream over the old cache window.
            c.skipFromSystem(forward = true).join()
            Snapshot.sendApplyNotifications()
            yield()
            finishDownload.complete(Unit)
            audio.advanceThroughStartup(c)
            awaitSnapshot { c.music.library.copies.size == 2 }
            c.skipFromSystem(forward = false).join()

            c.skipFromSystem(forward = true).join()
            assertContentEquals(bytes, File(assertNotNull(audio.local)).readBytes())
            assertEquals(DownloadQuality("mp3", 192), c.localQuality)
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

            c.music.pin(DownloadSet("track:2", "Second", listOf(second), c.music.preferences.quality)).join()
            awaitSnapshot { c.music.library.copies["2"]?.quality == DownloadQuality("mp3", 128) }
            c.music.configure(c.music.preferences.copy(remotePlaybackQuality = DownloadQuality("original")))
            awaitSnapshot { c.music.library.copies["1"]?.quality == DownloadQuality("original") }
            c.skipFromSystem(forward = false).join()
            assertNotNull(audio.local)
            assertEquals(DownloadQuality("mp3", 128), c.localQuality)
            assertEquals(1, pins.get())
            assertEquals(listOf(second), c.music.library.downloadedTracks)
        } finally {
            scope.cancel()
            c.music.close(clear = true)
            http.close()
        }
    }

    @Test
    fun timedOutSaveRetriesLatestQueueWhileBufferingGetsPriorityOverTransfers() = runBlocking<Unit> {
        val saves = AtomicInteger()
        val downloadStarted = CompletableDeferred<Unit>()
        val downloadCancelled = CompletableDeferred<Unit>()
        val saved = CompletableDeferred<Parameters>()
        val localHost = "${UUID.randomUUID()}.example"
        val http = playerServer(localRoute = "https://$localHost") { request, method ->
            when (method) {
                "savePlayQueue" -> {
                    assertEquals(localHost, request.url.host)
                    if (saves.incrementAndGet() == 1) throw HttpRequestTimeoutException(request)
                    assertEquals(HttpMethod.Post, request.method)
                    saved.complete(request.body.toByteArray().decodeToString().parseUrlEncodedParameters())
                    null
                }
                "getUser" -> respond("""{"subsonic-response":{"status":"ok","user":{"username":"listener","downloadRole":true,"maxBitRate":96}}}""")
                "stream" -> {
                    assertEquals(localHost, request.url.host)
                    assertEquals("mp3", request.url.parameters["format"])
                    assertEquals("96", request.url.parameters["maxBitRate"])
                    if (downloadStarted.complete(Unit)) {
                        try { awaitCancellation() } finally { downloadCancelled.complete(Unit) }
                    }
                    respond(byteArrayOf(1), headers = headersOf(HttpHeaders.ContentType, "audio/mpeg"))
                }
                else -> null
            }
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val audio = RecordingAudio()
        val c = PlayerController(scope, http, audio) {}
        val endpoint = "https://${UUID.randomUUID()}.example"
        val track = Track("1", "First", duration = 60)
        val tracks = listOf(track, Track("2", "Second", duration = 60), track)
        val store = memoryStore()
        try {
            c.attachPersistence(store)
            c.music.configure(c.music.preferences.copy(unmeteredOnly = false))
            c.login(endpoint, "listener", "test", true)
            awaitSnapshot { !c.busy }
            c.play(listOf(track)).join()
            assertEquals(DownloadQuality("mp3", 96), c.streamQuality)
            awaitSnapshot { c.music.status == "Waiting for smooth playback" }
            assertFalse(downloadStarted.isCompleted)
            audio.advanceThroughStartup(c)
            awaitSnapshot { c.queueSyncMessage != null && downloadStarted.isCompleted }
            audio.playback = audio.playback.copy(buffering = true)
            awaitSnapshot { downloadCancelled.isCompleted && c.music.status == "Waiting for smooth playback" }
            assertTrue(c.playing)
            assertNull(c.error)
            assertFalse(c.offline)

            c.append(tracks.drop(1)).join()
            c.seek(7100).join()
            c.togglePlayback().join()
            awaitSnapshot { c.music.library.copies.size == 2 }
            val identity = assertNotNull(store.connection())
            awaitSnapshot { store.playback(identity)?.position == 7100L }
            assertEquals(tracks, store.queue(identity)?.tracks)
            awaitSnapshot { saved.isCompleted && c.queueSyncMessage == null }
            assertEquals(listOf("1", "2", "1"), saved.await().getAll("id"))
            assertEquals("7100", saved.await()["position"])
            assertEquals(2, saves.get())
            assertEquals(1, audio.loads)
            assertFalse(c.playing)
        } finally {
            scope.cancel()
            c.music.close(clear = true)
            http.close()
        }
    }

    @Test
    fun radioContinuationDoesNotBlockTransportAndRetriesTheSameBatch() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        val fail = CompletableDeferred<Unit>()
        val requests = mutableListOf<String>()
        val http = playerServer { request, method ->
            if (method != "continueSparrowRadio") return@playerServer null
            val args = request.body.toByteArray().decodeToString().parseUrlEncodedParameters()
            requests += listOf("requestId", "played", "revision").joinToString { args[it].orEmpty() }
            if (started.complete(Unit)) {
                fail.await()
                throw HttpRequestTimeoutException(request)
            }
            respond("""{"subsonic-response":{"status":"ok","sonicRadio":{"stationId":"station","revision":2,"entry":[{"id":"next","title":"Next"}]}}}""")
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val audio = RecordingAudio()
        val c = PlayerController(scope, http, audio) {}
        try {
            c.login("https://${UUID.randomUUID()}.example", "listener", "test", true)
            awaitSnapshot { !c.busy }
            val tracks = (1..5).map { Track("$it", "Track $it", duration = 90) }
            c.playStation(requireNotNull(c.client), SonicRadioBatch("station", 1, tracks), null).join()
            c.next().join()
            awaitSnapshot { started.isCompleted }
            withTimeout(1000) { c.next().join() }
            assertEquals("3", c.current?.id)
            fail.complete(Unit)
            awaitSnapshot { c.radioIssue != null }
            assertTrue(c.playing)
            assertNull(c.error)
            c.retryRadio()
            awaitSnapshot { c.queue.last().id == "next" }
            assertEquals(2, requests.size)
            assertEquals(requests.first(), requests.last())
            assertEquals("3", c.current?.id)
        } finally {
            scope.cancel()
            http.close()
        }
    }

    @Test
    fun ratingChangesUpdateAlbumAndFavouriteNavigationWithoutRewritingOnStyleChange() = runBlocking<Unit> {
        var rating = 4
        val writes = AtomicInteger()
        fun song() = """{"id":"song","title":"Song","album":"Album","albumId":"album","duration":180,"userRating":$rating}"""
        val http = playerServer { request, method ->
            val response = when (method) {
                "getStarred2" -> ""","starred2":{"song":[${if (rating >= 4) song() else ""}]}"""
                "getAlbum" -> ""","album":{"id":"album","name":"Album","userRating":5,"song":[${song()}]}"""
                "setRating" -> {
                    val params = request.body.toByteArray().decodeToString().parseUrlEncodedParameters()
                    assertEquals("song", params["id"])
                    rating = requireNotNull(params["rating"]).toInt()
                    writes.incrementAndGet()
                    ""
                }
                else -> null
            }
            response?.let { respond("""{"subsonic-response":{"status":"ok"$it}}""") }
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val c = PlayerController(scope, http, RecordingAudio()) {}
        try {
            c.attachPersistence(memoryStore())
            c.login("https://${UUID.randomUUID()}.example", "listener", "test", true)
            awaitSnapshot { !c.busy }
            c.navigate("Favourites")
            awaitSnapshot { !c.busy }
            val imported = c.tracks.single()
            assertEquals(4, imported.userRating)
            c.openTrackAlbum(imported)
            awaitSnapshot { !c.busy }
            assertEquals(5, c.selectedAlbum?.ratingValue)
            c.music.configure(c.music.preferences.copy(ratingStyle = RatingStyle.Thumbs))
            assertEquals(4, c.selectedAlbum?.song?.single()?.userRating)
            assertEquals(0, writes.get())
            c.rateTrack(imported, 1)
            awaitSnapshot { !c.busy }
            assertEquals(1, c.selectedAlbum?.song?.single()?.userRating)
            assertEquals(5, c.selectedAlbum?.ratingValue)
            c.back()
            assertEquals("Favourites", c.page)
            assertTrue(c.tracks.isEmpty())
            c.rateTrack(imported, 5)
            awaitSnapshot { !c.busy }
            assertEquals(5, c.tracks.single().userRating)
            c.rateTrack(imported, 0)
            awaitSnapshot { !c.busy }
            assertTrue(c.tracks.isEmpty())
            assertEquals(3, writes.get())
        } finally {
            scope.cancel()
            c.music.close(clear = true)
            http.close()
        }
    }

    private fun memoryStore() = PlayerSessionStore(object : PlayerStorage {
        val values = mutableMapOf<String, String>()
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun remove(key: String) { values.remove(key) }
    })

    private fun playerServer(
        localRoute: String? = null,
        handle: suspend MockRequestHandleScope.(HttpRequestData, String) -> HttpResponseData?,
    ) = HttpClient(MockEngine { request ->
        val method = request.url.encodedPath.substringAfterLast('/').substringBefore('.')
        handle(request, method) ?: run {
            val body = when (method) {
                "getOpenSubsonicExtensions" -> {
                    val extensions = listOfNotNull("formPost", "sparrowDownloadTranscoding",
                        localRoute?.let { "sparrowPlayerSettings" })
                    ""","openSubsonicExtensions":[${extensions.joinToString { """{"name":"$it","versions":[1]}""" }}]"""
                }
                "getSparrowSource" -> ""","source":{"id":"fixture","local":"$localRoute"}"""
                "getSparrowServerIdentity" -> ""","serverIdentity":{"id":"fixture"}"""
                "getSparrowPlayerPreferences" -> ""","preferences":{}"""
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
        }
    })

    private suspend fun awaitSnapshot(ready: () -> Boolean) = withTimeout(5000) {
        while (!ready()) {
            Snapshot.sendApplyNotifications()
            delay(10)
        }
    }
}
