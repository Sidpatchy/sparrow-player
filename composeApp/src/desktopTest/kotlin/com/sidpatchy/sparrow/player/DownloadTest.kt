package com.sidpatchy.sparrow.player

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import com.sidpatchy.sparrow.opensubsonic.*
import com.sun.net.httpserver.HttpServer
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import java.io.File
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlinx.coroutines.*

class DownloadTest {
    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun failedQualityReplacementCanBeRetriedFromDownloadsWithoutLosingTheOldCopy() = runBlocking<Unit> {
        val attempts = AtomicInteger()
        val http = playerServer { _, method ->
            when (method) {
                "download" -> respond(byteArrayOf(1), headers = headersOf(HttpHeaders.ContentType, "audio/mpeg"))
                "downloadSparrowAudio" -> {
                    if (attempts.incrementAndGet() <= 3) respond("unavailable", HttpStatusCode.ServiceUnavailable)
                    else respond(byteArrayOf(2), headers = headersOf(HttpHeaders.ContentType, "audio/mpeg"))
                }
                else -> null
            }
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val c = PlayerController(scope, http, RecordingAudio()) {}
        val music = c.music
        val track = Track("one", "One", duration = 120)
        try {
            c.attachPersistence(memoryStore())
            music.configure(music.preferences.copy(unmeteredOnly = false))
            c.login("https://${UUID.randomUUID()}.example", "listener", "fixture", true)
            awaitSnapshot { !c.busy }
            music.pin(DownloadSet("track:one", "One", listOf(track), DownloadQuality("original"))).join()
            awaitSnapshot { track.id in music.library.copies }
            val original = File(assertNotNull(music.source(track)).path)
            music.replaceDownloads(DownloadQuality("mp3", 192)).join()
            withTimeout(15_000) {
                while (music.status != "Some downloads need a retry") {
                    androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                    delay(25)
                }
            }
            assertEquals(3, attempts.get())
            assertEquals(original.path, music.source(track)?.path)
            assertContentEquals(byteArrayOf(1), original.readBytes())
            ImageComposeScene(360, 720) { DownloadsPage(c) }.use { scene ->
                scene.render().close()
                val button = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
                    .single { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "Retry failed" } == true }
                assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
            }
            awaitSnapshot { music.library.copies[track.id]?.quality == DownloadQuality("mp3", 192) && !original.exists() }
            assertContentEquals(byteArrayOf(2), File(assertNotNull(music.source(track)).path).readBytes())
            assertTrue(music.failedDownloads.isEmpty())
        } finally {
            scope.cancel()
            music.close(clear = true)
            http.close()
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun albumsPreemptSmartCacheAndOneFailureDoesNotBlockOtherRequests() = runBlocking<Unit> {
        val calls = CopyOnWriteArrayList<String>()
        val finish = CompletableDeferred<Unit>()
        val http = playerServer { request, method ->
            val id = request.url.parameters["id"]
            when (method) {
                "stream" -> {
                    calls += "cache:$id"
                    if (calls.size == 1) awaitCancellation()
                    respond(byteArrayOf(1), headers = headersOf(HttpHeaders.ContentType, "audio/mpeg"))
                }
                "download" -> {
                    calls += "save:$id"
                    if (id == "good") finish.await()
                    if (id == "retry" && calls.count { it == "save:retry" } == 1)
                        respond("unavailable", HttpStatusCode.ServiceUnavailable)
                    else respond(byteArrayOf(1, 2), headers = headersOf(HttpHeaders.ContentType, "audio/mpeg"))
                }
                else -> null
            }
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val c = PlayerController(scope, http, RecordingAudio()) {}
        val music = c.music
        val quality = DownloadQuality("original")
        val good = Track("good", "Good song", duration = 60)
        val retry = Track("retry", "Try again", duration = 60)
        val later = Track("later", "Later", duration = 60)
        try {
            c.attachPersistence(memoryStore())
            music.configure(music.preferences.copy(unmeteredOnly = false))
            c.login("https://${UUID.randomUUID()}.example", "listener", "fixture", true)
            awaitSnapshot { !c.busy }
            c.play(listOf(Track("background", "Background", duration = 60))).join()
            c.togglePlayback().join()
            awaitSnapshot { calls.size == 1 }
            music.pin(DownloadSet("album:a", "Album", listOf(retry, good), quality)).join()
            awaitSnapshot { calls.last() == "save:good" }
            assertEquals(listOf("cache:background", "save:retry", "save:good"), calls.toList())
            assertEquals(1, music.failedDownloads["retry"])
            music.pin(DownloadSet("playlist:b", "Playlist", listOf(good, later, later), quality)).join()
            ImageComposeScene(600, 800) { DownloadsPage(c) }.use { scene ->
                scene.render().close()
                val labels = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
                    .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
                assertContains(labels, "Downloading Good song")
                assertContains(labels, "Pause transfers")
                assertContains(labels, "Needs retry · Try again")
            }
            finish.complete(Unit)
            awaitSnapshot { music.library.copies.size == 4 }
            assertEquals(listOf("cache:background", "save:retry", "save:good", "save:later",
                "save:retry", "cache:background"), calls.toList())
            assertTrue(music.failedDownloads.isEmpty())
            assertEquals(listOf(good, later, later), music.library.ready(music.library.sets.last()))
        } finally {
            scope.cancel()
            music.close(clear = true)
            http.close()
        }
    }

    @Test
    fun cancelledNativeDownloadResumesFromTheLastByteAndNeverSplicesAChangedFile() = runBlocking<Unit> {
        val bytes = ByteArray(256 * 1024) { (it % 251).toByte() }
        val cut = bytes.size / 2
        val requests = CopyOnWriteArrayList<Pair<String?, String?>>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/rest/download.view") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            requests += range to exchange.requestHeaders.getFirst("If-Range")
            val changed = requests.size == 4
            val start = if (range == null || changed) 0 else cut
            exchange.responseHeaders.add("Content-Type", "audio/mpeg")
            exchange.responseHeaders.add("Accept-Ranges", "bytes")
            exchange.responseHeaders.add("ETag", if (changed) "\"v2\"" else "\"v1\"")
            if (start > 0) exchange.responseHeaders.add("Content-Range", "bytes $start-${bytes.lastIndex}/${bytes.size}")
            exchange.sendResponseHeaders(if (start > 0) 206 else 200, (bytes.size - start).toLong())
            val body = if (changed) bytes.reversedArray() else bytes
            exchange.responseBody.write(body, start, if (range == null) cut else body.size - start)
            exchange.responseBody.flush()
            if (range != null) exchange.close()
        }
        server.start()
        desktopHttpClient().use { http ->
            val client = OpenSubsonicClient("http://127.0.0.1:${server.address.port}", http, Credentials.ApiKey("test"))
            val key = UUID.randomUUID().toString()
            val url = client.downloadUrl("song")
            try {
                repeat(2) { pass ->
                    val halfway = CompletableDeferred<Long?>()
                    val download = launch {
                        MediaFiles.fetch(key, client, url) { count, total ->
                            if (count == cut.toLong()) halfway.complete(total)
                        }
                    }
                    assertEquals(bytes.size.toLong(), withTimeout(5000) { halfway.await() })
                    download.cancelAndJoin()
                    if (pass == 0) assertFalse(MediaFiles.exists(key))
                    else assertContentEquals(bytes, File(assertNotNull(MediaFiles.source(key))).readBytes())
                    val progress = mutableListOf<Long>()
                    assertEquals(bytes.size.toLong(), MediaFiles.fetch(key, client, url) { count, _ -> progress += count })
                    assertEquals("bytes=$cut-" to "\"v1\"", requests.last())
                    assertEquals(if (pass == 0) cut.toLong() else 0L, progress.first())
                    assertEquals(bytes.size.toLong(), progress.last())
                    assertContentEquals(if (pass == 0) bytes else bytes.reversedArray(),
                        File(assertNotNull(MediaFiles.source(key))).readBytes())
                }
            } finally {
                server.stop(0)
                MediaFiles.remove(key)
                MediaFiles.discardPartial(key)
            }
        }
    }

    @Test
    fun invalidRangeIsDiscardedBeforeTheNextAttempt() = runBlocking<Unit> {
        val calls = AtomicInteger()
        val http = playerServer { request, _ ->
            val attempt = calls.incrementAndGet()
            val headers = headers {
                append(HttpHeaders.ContentType, "audio/mpeg")
                append(HttpHeaders.AcceptRanges, "bytes")
                append(HttpHeaders.ETag, "\"file\"")
                append(HttpHeaders.ContentLength, if (attempt == 2) "2" else "4")
                if (attempt == 2) append(HttpHeaders.ContentRange, "bytes 1-2/4")
            }
            when (attempt) {
                1 -> respond(byteArrayOf(1, 2), headers = headers)
                2 -> {
                    assertEquals("bytes=2-", request.headers[HttpHeaders.Range])
                    respond(byteArrayOf(2, 3), HttpStatusCode.PartialContent, headers)
                }
                else -> {
                    assertNull(request.headers[HttpHeaders.Range])
                    respond(byteArrayOf(1, 2, 3, 4), headers = headers)
                }
            }
        }
        val key = UUID.randomUUID().toString()
        val client = OpenSubsonicClient("https://example.test", http, Credentials.ApiKey("test"))
        suspend fun fetch() = MediaFiles.fetch(key, client, client.downloadUrl("song")) { _, _ -> }
        try {
            assertFails { fetch() }
            assertFalse(MediaFiles.exists(key))
            assertFailsWith<IllegalStateException> { fetch() }
            assertFalse(MediaFiles.exists(key))
            assertEquals(4L, fetch())
            assertContentEquals(byteArrayOf(1, 2, 3, 4), File(assertNotNull(MediaFiles.source(key))).readBytes())
        } finally {
            MediaFiles.remove(key)
            MediaFiles.discardPartial(key)
            http.close()
        }
    }

    @Test
    fun repeatedServerDeferralsUseTheAdvertisedDelayAndBlockOtherDownloads() = runBlocking<Unit> {
        val calls = AtomicInteger()
        val http = playerServer { _, method ->
            if (method != "download") null
            else if (calls.incrementAndGet() <= 2)
                respond("busy", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "1"))
            else respond(byteArrayOf(1), headers = headersOf(HttpHeaders.ContentType, "audio/mpeg"))
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val c = PlayerController(scope, http, RecordingAudio()) {}
        try {
            c.attachPersistence(memoryStore())
            c.music.configure(c.music.preferences.copy(unmeteredOnly = false))
            c.login("https://${UUID.randomUUID()}.example", "listener", "fixture", true)
            awaitSnapshot { !c.busy }
            c.music.pin(DownloadSet("playlist:p", "Playlist", listOf(Track("x", "First"), Track("y", "Second")),
                DownloadQuality("original"))).join()
            awaitSnapshot { calls.get() == 1 && c.music.status.startsWith("Server is prioritizing") }
            c.music.retryDownloads()
            delay(500)
            assertEquals(1, calls.get())
            awaitSnapshot { c.music.library.copies.size == 2 }
            assertEquals(4, calls.get())
        } finally {
            scope.cancel()
            c.music.close(clear = true)
            http.close()
        }
    }
}
