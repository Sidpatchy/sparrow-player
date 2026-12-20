package com.sidpatchy.sparrow.player

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.use
import com.sidpatchy.sparrow.extensions.SonicRadioBatch
import com.sidpatchy.sparrow.extensions.SonicListeningEvent
import com.sidpatchy.sparrow.extensions.SonicPlayedTrack
import com.sidpatchy.sparrow.opensubsonic.*
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.*
import io.ktor.http.*
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json

class CachedPlaybackTest {
    private open class RecordingAudio : AudioEngine {
        override val prefersCachedAudio = true
        override val supportsOggOpus = false
        var local: String? = null
        var format = ""
        var loads = 0
        var loadedPosition = 0L
        var playback = AudioState()

        override suspend fun load(client: OpenSubsonicClient, track: Track, positionMs: Long,
            localSource: String?, format: String, bitrate: Int) {
            local = localSource
            this.format = format
            loads++
            loadedPosition = positionMs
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
    fun automaticCacheSurvivesQueueChangesAndAnOfflineColdStart() = runBlocking<Unit> {
        val store = memoryStore()
        val online = CoroutineScope(coroutineContext + SupervisorJob())
        val reopened = CoroutineScope(coroutineContext + SupervisorJob())
        var reachable = true
        val http = playerServer { request, method ->
            if (!reachable) throw HttpRequestTimeoutException(request)
            if (method == "stream") {
                assertEquals("mp3", request.url.parameters["format"])
                assertEquals("192", request.url.parameters["maxBitRate"])
                respond(byteArrayOf(1, 2, 3), headers = headersOf(HttpHeaders.ContentType, "audio/mpeg"))
            } else null
        }
        val first = Track("first", "First", duration = 4_200)
        val last = Track("last", "Last", duration = 4_200)
        val missing = Track("missing", "Unavailable", duration = 300)
        val radio = Track("reserve", "Radio", duration = 1_800)
        val initial = PlayerController(online, http, RecordingAudio()) {}
        val audio = RecordingAudio()
        val restored = PlayerController(reopened, http, audio) {}
        try {
            initial.attachPersistence(store)
            initial.music.configure(initial.music.preferences.copy(unmeteredOnly = false))
            initial.login("https://${UUID.randomUUID()}.example", "listener", "test", true)
            awaitSnapshot { initial.client != null && !initial.busy }
            initial.play(listOf(first, last)).join()
            initial.togglePlayback().join()
            awaitSnapshot { initial.music.library.copies.keys.containsAll(listOf(first.id, last.id)) }
            initial.play(listOf(radio)).join()
            initial.togglePlayback().join()
            awaitSnapshot { radio.id in initial.music.library.copies }
            assertEquals(setOf(first.id, last.id, radio.id), initial.music.library.copies.keys)
            assertTrue(initial.music.library.sets.isEmpty())
            initial.music.saveRadioReserve(last.id, listOf(radio))
            initial.music.configure(initial.music.preferences.copy(pauseTransfers = true))
            val queue = listOf(first, missing, last)
            initial.play(queue).join()
            initial.seek(18_000).join()
            initial.togglePlayback().join()
            val identity = assertNotNull(store.connection())
            awaitSnapshot { store.playback(identity)?.let { it.position == 18_000L && !it.playing } == true }
            online.cancel()

            reachable = false
            restored.attachPersistence(store)
            restored.restoreLastSession()
            awaitSnapshot { restored.offline && restored.canResumeCachedQueue }
            restored.resumeCachedQueue().join()
            assertNotNull(audio.local)
            assertEquals(18_000L, audio.loadedPosition)
            audio.playback = AudioState(first.duration * 1_000L, ended = true)
            awaitSnapshot { restored.current?.id == last.id && restored.playing }
            assertEquals(queue, restored.queue)
            audio.playback = AudioState(last.duration * 1_000L, ended = true)
            awaitSnapshot { restored.current?.id == radio.id && restored.playing }
            assertEquals(queue + radio, restored.queue)
            assertNotNull(audio.local)
        } finally {
            online.cancel()
            reopened.cancel()
            restored.music.close(clear = true)
            initial.music.close(clear = false)
            http.close()
        }
    }

    @Test
    @OptIn(ExperimentalComposeUiApi::class)
    fun homeMixesStayAboveDockAndStartWithOneTapAcrossWidths() = runBlocking<Unit> {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val http = playerServer(sonic = true, mixes = true) { call, method ->
            if (method == "startSparrowRadio") {
                val key = call.body.toByteArray().decodeToString().parseUrlEncodedParameters()["preset"]
                respond("""{"subsonic-response":{"status":"ok","sonicRadio":{"stationId":"$key","revision":1,
                   "entry":[{"id":"$key","title":"Opening track","duration":600}]}}}""")
            } else null
        }
        val c = PlayerController(scope, http, RecordingAudio()) {}
        try {
            c.attachPersistence(memoryStore())
            c.music.configure(c.music.preferences.copy(cacheMiB = 0))
            c.login("https://music.example", "listener", "test", true)
            awaitSnapshot { !c.busy }
            c.changeMixes { home -> home.copy(playlists = List(7) { Playlist("$it", "Playlist $it", 16, 3600) }) }
            for ((width, height) in listOf(390 to 844, 768 to 900, 1024 to 680, 1440 to 900, 2440 to 1080)) {
                ImageComposeScene(width, height) { PlayerScreen(c, "") }.use { scene ->
                    scene.render().close()
                    val buttons = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
                    for (mix in listOf(RadioStation.Comfort, RadioStation.Release)) {
                        val bounds = buttons.single { node ->
                            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == mix.name } == true
                        }.boundsInRoot
                        assertTrue(bounds.height >= 44 && bounds.bottom <= height - 100, "$width: ${mix.name} $bounds")
                        if (mix == RadioStation.Comfort && width == 390) {
                            scene.sendPointerEvent(PointerEventType.Press, bounds.center, type = PointerType.Touch)
                            scene.sendPointerEvent(PointerEventType.Release, bounds.center, type = PointerType.Touch)
                            awaitSnapshot { c.current?.id == "comfort" && c.playing }
                            assertFalse(c.expanded)
                        }
                    }
                }
            }
        } finally {
            scope.cancel()
            http.close()
        }
    }

    @Test
    fun idlePreparationStartsLocallyBeforeALiveRequestAndSurvivesRestart() = runBlocking<Unit> {
        val store = memoryStore()
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val cold = CoroutineScope(coroutineContext + SupervisorJob())
        val audio = RecordingAudio()
        var offline = false
        val live = CompletableDeferred<Unit>()
        val http = playerServer(sonic = true, mixes = true) { call, method ->
            if (offline) throw HttpRequestTimeoutException(call)
            when (method) {
                "startSparrowRadio" -> {
                    val form = call.body.toByteArray().decodeToString().parseUrlEncodedParameters()
                    if (form["prepare"] != "true") {
                        assertNotNull(audio.local, "The first buffer must load before contacting radio")
                        live.complete(Unit)
                        awaitCancellation()
                    }
                    val id = form["preset"] ?: "personal"
                    respond("""{"subsonic-response":{"status":"ok","sonicRadio":{"stationId":"","revision":0,
                        "entry":[{"id":"$id","title":"Mix","duration":180}]}}}""")
                }
                "stream" -> respond(byteArrayOf(1, 2, 3), headers = headersOf(HttpHeaders.ContentType, "audio/mpeg"))
                else -> null
            }
        }
        val c = PlayerController(scope, http, audio) {}
        val restored = PlayerController(cold, http, audio) {}
        try {
            c.attachPersistence(store)
            c.music.configure(c.music.preferences.copy(unmeteredOnly = false))
            c.login("https://${UUID.randomUUID()}.example", "listener", "test", true)
            awaitSnapshot { c.music.library.copies.keys.containsAll(setOf("personal", "comfort", "release")) }
            assertEquals(0, audio.loads)
            val album = listOf(Track("before", "Before", duration = 180), Track("after", "After", duration = 180))
            c.play(album).join()
            c.seek(31_000).join()
            c.instantPlay("comfort")
            awaitSnapshot { c.current?.id == "comfort" && c.playing && live.isCompleted }
            c.instantPlay("release")
            awaitSnapshot { c.current?.id == "release" && c.playing }
            c.undoRadio().join()
            assertEquals(album, c.queue)
            assertEquals(31_000L, audio.loadedPosition)
            c.togglePlayback().join()
            c.toggleShuffle()
            c.cycleRepeat()
            awaitSnapshot { c.shuffle && c.repeatMode == 1 }
            c.instantPlay("release")
            awaitSnapshot { c.current?.id == "release" && c.playing && c.canUndoRadio }
            c.persistNow()
            scope.cancel()
            offline = true
            restored.attachPersistence(store)
            restored.restoreLastSession()
            restored.launchMix("comfort")
            awaitSnapshot { restored.playing && restored.current?.id == "comfort" }
            assertNotNull(audio.local)
            assertEquals(listOf("comfort"), restored.queue.map { it.id })
            val restricted = RadioStation.Comfort.copy(preset = "pool", referenceTrackIds = listOf("release", "personal"),
                excludedTrackIds = listOf("personal"))
            assertEquals(listOf("release"), restored.cachedStationTracks(restricted).map { it.id })
            restored.undoRadio().join()
            assertEquals(album, restored.queue)
            assertFalse(restored.playing)
            assertTrue(restored.shuffle)
            assertEquals(1, restored.repeatMode)
            assertEquals(31_000L, restored.position)
        } finally {
            scope.cancel()
            cold.cancel()
            restored.music.close(clear = true)
            c.music.close(clear = false)
            http.close()
        }
    }

    @Test
    fun mixEditsSyncWithoutSendingDeviceCacheChoices() = runBlocking<Unit> {
        val server = "https://${UUID.randomUUID()}.example"
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val saved = CompletableDeferred<String>()
        val http = playerServer(localRoute = server, sonic = true, mixes = true) { call, method ->
            if (method == "setSparrowPlayerPreferences" || method == "getSparrowPlayerPreferences") {
                if (method.startsWith("set")) {
                    val values = call.body.toByteArray().decodeToString().parseUrlEncodedParameters()
                    val payload = values.getAll("preference").orEmpty().single { it.startsWith("personalMixes=") }
                    saved.complete(payload.substringAfter('='))
                }
                val data = if (saved.isCompleted) mapOf("personalMixes" to saved.await()) else emptyMap()
                respond("""{"subsonic-response":{"status":"ok","preferences":${Json.encodeToString(data)}}}""")
            } else null
        }
        val first = PlayerController(scope, http, RecordingAudio()) {}
        val second = PlayerController(scope, http, RecordingAudio()) {}
        try {
            first.attachPersistence(memoryStore())
            first.login(server, "listener", "test", true)
            awaitSnapshot { !first.busy && first.personalMixes }
            first.prepareMix("comfort", false)
            val mix = RadioStation.Comfort.copy(referenceTrackIds = listOf("favourite"), excludedTrackIds = listOf("skip"))
            first.changeMixes { it.copy(savedStations = listOf(mix), pinned = listOf("comfort"),
                defaultKey = "comfort", pinnedPlaylists = listOf("playlist")) }
            awaitSnapshot { saved.isCompleted }
            assertFalse("skipPreparation" in saved.await())
            second.attachPersistence(memoryStore())
            second.login(server, "listener", "test", true)
            awaitSnapshot { !second.busy && second.personalMixes }
            assertEquals(listOf(mix), second.pinnedMixes)
            assertEquals("comfort", second.home.defaultKey)
            assertEquals(listOf("playlist"), second.home.pinnedPlaylists)
            assertTrue(second.home.skipPreparation.isEmpty())
        } finally {
            scope.cancel()
            http.close()
        }
    }

    @Test
    fun timedLocalMixStartsWithNativeAudioWhileRadioIsUnreachable() = runBlocking<Unit> {
        val fixture = System.getenv("SPARROW_MIX_FIXTURE")?.let(::File) ?: return@runBlocking
        val bytes = fixture.readBytes()
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val http = playerServer(sonic = true, mixes = true) { call, method ->
            when (method) {
                "startSparrowRadio" -> {
                    val form = call.body.toByteArray().decodeToString().parseUrlEncodedParameters()
                    if (form["prepare"] != "true") awaitCancellation()
                    val mix = form["preset"] ?: "personal"
                    respond("""{"subsonic-response":{"status":"ok","sonicRadio":{"stationId":"","revision":0,
                        "entry":[{"id":"$mix","title":"Opening track","duration":30,"suffix":"flac"},
                                 {"id":"$mix-next","title":"Second track","duration":30,"suffix":"flac"}]}}}""")
                }
                "stream" -> respond(bytes, headers = headersOf(HttpHeaders.ContentType, "audio/flac"))
                else -> null
            }
        }
        val engine = NativeAudioEngine()
        var outputId: String? = null
        val measured = object : QueuedAudioEngine by engine {
            override suspend fun load(client: OpenSubsonicClient, track: Track, positionMs: Long,
                localSource: String?, format: String, bitrate: Int) {
                assertNotNull(localSource)
                engine.load(client, track, positionMs, localSource, format, bitrate)
                outputId = track.id
            }
        }
        val c = PlayerController(scope, http, measured) {}
        try {
            c.attachPersistence(memoryStore())
            c.music.configure(c.music.preferences.copy(unmeteredOnly = false, remotePlaybackQuality = DownloadQuality("original")))
            c.login("https://${UUID.randomUUID()}.example", "listener", "test", true)
            awaitSnapshot { c.music.library.copies.size == 6 }
            c.changeVolume(1)
            suspend fun measure(action: String, id: String, baseline: Long = 0, command: () -> Unit) {
                val start = System.nanoTime()
                command()
                withTimeout(5000) {
                    while (outputId != id || !c.playing || engine.state().positionMs <= baseline) {
                        Snapshot.sendApplyNotifications()
                        delay(2)
                    }
                }
                println("Cached $action to first advancing output frame: ${(System.nanoTime() - start) / 1_000_000} ms")
            }
            measure("mix", "comfort") { c.instantPlay("comfort") }
            c.togglePlayback().join()
            measure("resume", "comfort", engine.state().positionMs) { c.togglePlayback() }
            measure("skip", "comfort-next") { c.next() }
            for (key in listOf("release", "personal")) measure("mix", key) { c.instantPlay(key) }
        } finally {
            scope.cancel()
            engine.close()
            c.music.close(clear = true)
            http.close()
        }
    }

    @Test
    fun mixReservationsShareAudioAndKeepTheNextTransitionFirst() {
        val queue = List(80) { Track("queue$it", "Song", duration = 300) }
        val opener = Track("shared", "Shared", duration = 300)
        val mixes = listOf(RadioStation.Personal, RadioStation.Comfort, RadioStation.Release).map { mix ->
            MixReserve(mix, listOf(opener) + List(8) { Track("${mix.key}$it", "Test", duration = 300) }, 1)
        }
        val planned = mixCacheWindow(queue, emptyList(), mixes, 240)
        assertEquals(queue.take(2) + opener, planned.take(3))
        assertEquals(48, planned.distinctBy { it.id }.size)
        assertEquals(48, planned.size)
        for (mix in mixes) assertTrue(planned.containsAll(mix.tracks.take(6)))
        assertTrue(mixCacheWindow(queue, emptyList(), mixes, 0).isEmpty())
    }

    @Test
    fun cacheHorizonMeasuresTimeAndUsesRadioOnlyForTheRemainingTarget() {
        val first = Track("first", "First", duration = 3_600)
        val second = Track("second", "Second", duration = 1_800)
        val radio = Track("radio", "Radio", duration = 600)
        assertEquals(listOf(first), cacheWindow(listOf(first, second), listOf(radio), 30))
        assertEquals(listOf(first, second), cacheWindow(listOf(first, second), listOf(radio), 90))
        assertEquals(listOf(first, second, radio), cacheWindow(listOf(first, second), listOf(first, radio), 120))
        assertTrue(cacheWindow(listOf(first), listOf(radio), 0).isEmpty())
    }

    @Test
    fun completedCopyReplacesAnUpcomingNetworkItem() = runBlocking<Unit> {
        val http = playerServer { _, method ->
            if (method == "stream") respond(byteArrayOf(1, 2, 3), headers = headersOf(HttpHeaders.ContentType, "audio/mpeg"))
            else null
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val audio = object : RecordingAudio(), QueuedAudioEngine {
            var prepared: PreparedAudio? = null
            override fun prepareNext(next: PreparedAudio?) { prepared = next }
        }
        val c = PlayerController(scope, http, audio) {}
        try {
            c.attachPersistence(memoryStore())
            c.music.configure(c.music.preferences.copy(unmeteredOnly = false))
            c.login("https://${UUID.randomUUID()}.example", "listener", "test", true)
            awaitSnapshot { c.client != null && !c.busy }
            c.play(listOf(Track("first", "First", duration = 60), Track("next", "Next", duration = 60))).join()
            assertNotNull(audio.prepared?.streamUrl)
            audio.advanceThroughStartup(c)
            awaitSnapshot { audio.prepared?.localSource != null }
            assertEquals("next", audio.prepared?.track?.id)
            assertNull(audio.prepared?.streamUrl)
            assertEquals(1, audio.loads)
        } finally {
            scope.cancel()
            c.music.close(clear = true)
            http.close()
        }
    }

    @Test
    fun nativeHandoffKeepsQueuePositionAndRespectsEditsAndSleepTimer() = runBlocking {
        val http = playerServer { _, _ -> null }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val audio = object : RecordingAudio(), QueuedAudioEngine {
            var prepared: PreparedAudio? = null

            override fun prepareNext(next: PreparedAudio?) { prepared = next }
        }
        val c = PlayerController(scope, http, audio) {}
        val first = Track("1", "First", albumId = "album", duration = 30)
        val second = Track("2", "Second", albumId = "album", duration = 30)
        val inserted = Track("3", "Inserted", duration = 30)
        try {
            c.login("https://queue.example", "listener", "test", true)
            awaitSnapshot { c.client != null && !c.busy }
            c.play(listOf(first, second, second)).join()
            assertEquals(second.id, audio.prepared?.track?.id)

            c.playNext(inserted).join()
            val next = assertNotNull(audio.prepared)
            assertEquals(inserted.id, next.track.id)
            audio.playback = AudioState(positionMs = 38, paused = false, queueToken = next.token)
            awaitSnapshot { c.index == 1 && audio.prepared?.track?.id == second.id }
            assertEquals(inserted, c.current)
            assertEquals(38L, c.position)
            assertEquals(1, audio.loads)

            // Duplicate IDs in a queue still represent separate, uniquely prepared entries.
            val secondToken = assertNotNull(audio.prepared).token
            audio.playback = AudioState(paused = false, queueToken = secondToken)
            awaitSnapshot { c.index == 2 && audio.prepared?.token != secondToken }
            assertEquals(second.id, audio.prepared?.track?.id)
            assertEquals(1, audio.loads)

            c.sleepTimer(boundary = "track")
            awaitSnapshot { audio.prepared == null }
            audio.playback = AudioState(positionMs = 30_000, ended = true, queueToken = secondToken)
            awaitSnapshot { c.index == 3 && !c.playing }
            assertEquals(1, audio.loads)
        } finally {
            scope.cancel()
            http.close()
        }
    }

    @Test
    fun adaptiveFadesPreserveAlbumsAndUseOnlySuitableTrackEdges() {
        val from = Track("1", "First", albumId = "release", duration = 100)
        val to = Track("2", "Second", albumId = "other", duration = 100)
        val loud = List(500) { .8f }
        val fadeOut = loud.dropLast(20) + List(20) { .15f }
        val fadeIn = List(15) { .25f } + loud.drop(15)
        assertEquals(0L, adaptiveFadeMs(from, to.copy(albumId = from.albumId), fadeOut, fadeIn))
        assertEquals(0L, adaptiveFadeMs(from, to, loud, loud))
        assertEquals(0L, adaptiveFadeMs(from, to, emptyList(), fadeIn))
        assertEquals(0L, adaptiveFadeMs(from, to, loud.dropLast(30) + List(30) { 0f }, fadeIn))
        assertEquals(2_500L, adaptiveFadeMs(from, to, fadeOut, loud))
        assertEquals(1_500L, adaptiveFadeMs(from, to, loud, fadeIn))
        assertEquals(3_500L, adaptiveFadeMs(from, to, fadeOut, fadeIn))
    }

    @Test
    fun concurrentViewsShareOneLookupAndFailedSourceChangesKeepTheOfflineCopy() = runBlocking {
        val owner = SavedConnection("https://lyrics.example", "listener", serverId = "fixture")
        val store = memoryStore()
        val music = OfflineMusic(this).also { it.attach(store); it.open(owner) }
        val calls = AtomicInteger()
        val http = playerServer { request, method ->
            if (method != "getLyricsBySongId") return@playerServer null
            calls.incrementAndGet()
            delay(20)
            val payload = when (request.url.parameters["sparrowProvider"]) {
                "unison" -> """{"sparrowSource":"Unison","structuredLyrics":[
                    {"lang":"en","synced":true,"line":[{"start":500,"value":"First"}]}]}"""
                "ytmusic" -> """{"sparrowSource":"YouTube Music","sparrowNoStore":true,
                    "structuredLyrics":[{"lang":"en","synced":false,"line":[{"value":"Restricted"}]}]}"""
                else -> """{"structuredLyrics":[]}"""
            }
            respond("""{"subsonic-response":{"status":"ok","lyricsList":$payload}}""")
        }
        try {
            val client = OpenSubsonicClient(owner.server, http, Credentials.ApiKey("test"))
            val views = List(8) { async { music.fetchLyrics(client, "id", provider = "unison", adjustmentMs = -200) } }
            views.awaitAll().forEach { assertEquals("Unison", it.sparrowSource) }
            assertEquals(1, calls.get())
            music.fetchLyrics(client, "id", provider = "better")
            music.fetchLyrics(client, "id")
            assertTrue(music.fetchLyrics(client, "id", provider = "ytmusic").sparrowNoStore)
            assertTrue(music.fetchLyrics(client, "restricted-only", provider = "ytmusic").sparrowNoStore)
            val saved = assertNotNull(music.cachedLyrics("id"))
            assertEquals("unison", saved.selectedProvider)
            assertEquals(-200L, saved.adjustmentMs)
            assertEquals("First", saved.lyrics.mainLyrics()?.line?.single()?.value)
            assertNull(music.cachedLyrics("restricted-only"))
        } finally {
            http.close()
        }
    }

    @Test
    fun downloadedLyricsSurviveReopenAndStayScopedToTheAccountAndServer() = runBlocking {
        val id = UUID.randomUUID().toString()
        val owner = SavedConnection("https://lyrics.example", "listener", serverId = "fixture")
        val store = memoryStore()
        val track = Track(id, "Offline song", duration = 60)
        store.editMedia(owner) { media ->
            val quality = DownloadQuality("original")
            media.copy(
                sets = listOf(DownloadSet("track:$id", track.title, listOf(track), quality)),
                copies = mapOf(id to LocalCopy(track, quality, 3)),
            )
        }
        val requests = AtomicInteger()
        val http = playerServer { request, method ->
            if (method != "getLyricsBySongId") return@playerServer null
            assertEquals(id, request.url.parameters["id"])
            assertEquals("true", request.url.parameters["enhanced"])
            requests.incrementAndGet()
            respond("""{"subsonic-response":{"status":"ok","lyricsList":{"sparrowSource":"LRCLIB",
                "structuredLyrics":[{"lang":"und","synced":true,"offset":200,
                "cueLine":[{"index":0,"value":"First","cue":[
                {"start":1000,"end":1500,"byteStart":0,"byteEnd":4,"value":"First"}]}],
                "line":[{"start":1000,"value":"First"},{"start":5000,"value":"Second"}]}]}}}""")
        }
        try {
            val client = OpenSubsonicClient(owner.server, http, Credentials.ApiKey("test"))
            val music = OfflineMusic(this).also { it.attach(store); it.open(owner) }
            music.reconcile(client, emptyList(), 0, DownloadQuality(), encoded = false,
                allowed = true, offline = false, deferTransfers = false, streaming = false, songLyrics = true) { true }
            assertEquals(1, requests.get())
            music.adjustLyrics(id, 300)

            val reopened = OfflineMusic(this).also { it.attach(store); it.open(owner) }
            val cached = assertNotNull(reopened.cachedLyrics(id))
            assertEquals(300L, cached.adjustmentMs)
            val lyrics = cached.lyrics.structuredLyrics.single()
            assertEquals(1500L, lyrics.cueLine.single().cue.single().end)
            assertEquals(-1, activeLyricLine(lyrics.line, 799.0, lyrics.offset))
            assertEquals(0, activeLyricLine(lyrics.line, 800.0, lyrics.offset))
            assertEquals(1, activeLyricLine(lyrics.line, 5_400.0, lyrics.offset))
            assertEquals(0, activeLyricLine(lyrics.line, 1_000.0, lyrics.offset))
            reopened.open(owner.copy(username = "another"))
            assertNull(reopened.cachedLyrics(id))
            reopened.open(owner.copy(serverId = "replacement"))
            assertNull(reopened.cachedLyrics(id))
            assertEquals(1, requests.get())
        } finally {
            http.close()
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
    fun oneTapTrackRadioKeepsTheCurrentAudioAndAllowsUndo() = runBlocking<Unit> {
        val request = CompletableDeferred<String?>()
        val http = playerServer(sonic = true) { call, method ->
            if (method != "startSparrowRadio") return@playerServer null
            val form = call.body.toByteArray().decodeToString().parseUrlEncodedParameters()
            request.complete(form["seedId"])
            respond("""{"subsonic-response":{"status":"ok","sonicRadio":{"stationId":"first","revision":1,
                "entry":[{"id":"recommendation","title":"Radio track","duration":180}]}}}""")
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val audio = RecordingAudio()
        val c = PlayerController(scope, http, audio) {}
        val store = memoryStore()
        val first = Track("playing", "Playing", duration = 180)
        val second = Track("album-next", "Album Next", duration = 180)
        try {
            c.attachPersistence(store)
            c.login("https://music.example", "listener", "test", true)
            awaitSnapshot { !c.busy }
            c.play(listOf(first, second)).join()
            c.seek(12_000).join()
            c.startStation(RadioStation.fromTrack(first), keepCurrent = true)
            awaitSnapshot { c.currentStation?.trackId == first.id && c.startingStation == null }
            assertEquals(first.id, request.await())
            assertEquals(first.id, c.current?.id)
            assertEquals(12_000L, c.position)
            assertEquals(1, audio.loads)
            assertEquals(listOf(first.id, "recommendation"), c.queue.map(Track::id))
            assertTrue(c.canUndoRadio)
            val manual = Track("manual", "Manual", duration = 180)
            c.playNext(manual).join()
            assertEquals(listOf(first.id, manual.id, "recommendation"), c.queue.map(Track::id))
            assertTrue(c.radioActive)
            c.saveStation(assertNotNull(c.currentStation), "Evening music")
            assertEquals("Evening music", store.home(assertNotNull(store.connection())).savedStations.single().name)
            c.undoRadio().join()
            assertNull(c.currentStation)
            assertEquals(listOf(first, second), c.queue)
            assertEquals(1, audio.loads)
            assertEquals(12_000L, c.position)
        } finally {
            scope.cancel()
            http.close()
        }
    }

    @Test
    fun homeAndRecentPlaysRemainVisibleOnAnOfflineColdStart() = runBlocking<Unit> {
        val store = memoryStore()
        val identity = SavedConnection("https://music.example", "listener", serverId = "one")
        val old = com.sidpatchy.sparrow.extensions.RecentPlay(45_000, "Historical play")
        store.rememberConnection(identity)
        store.saveHome(identity, SavedHome(plays = listOf(old)))
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val http = playerServer { request, _ -> throw HttpRequestTimeoutException(request) }
        val c = PlayerController(scope, http, RecordingAudio()) {}
        try {
            c.attachPersistence(store)
            c.restoreLastSession()
            awaitSnapshot { !c.busy && c.offline }
            assertEquals("Home", c.activeTab)
            assertEquals("Home", c.page)
            assertEquals(listOf(old), c.home.plays)
            assertTrue(store.home(identity.copy(serverId = "different")).plays.isEmpty())
            c.navigate("Recent Plays")
            awaitSnapshot { !c.busy && c.page == "Recent Plays" }
            assertEquals(listOf(old), c.home.plays)
        } finally {
            scope.cancel()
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
            requests += listOf("requestId", "played", "revision", "count", "stationId").joinToString { args[it].orEmpty() }
            assertTrue(requireNotNull(args["count"]).toInt() in 2..6)
            if (started.complete(Unit)) {
                fail.await()
            }
            if (requests.size <= 4) throw HttpRequestTimeoutException(request)
            val revision = if (requests.size == 5) 1 else 2
            respond("""{"subsonic-response":{"status":"ok","sonicRadio":{"stationId":"station","revision":$revision,"entry":[{"id":"next","title":"Next"}]}}}""")
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val audio = RecordingAudio()
        val c = PlayerController(scope, http, audio) {}
        try {
            c.login("https://${UUID.randomUUID()}.example", "listener", "test", true)
            awaitSnapshot { !c.busy }
            val tracks = (1..5).map { Track("$it", "Track $it", duration = 60) }
            c.playStation(requireNotNull(c.client), SonicRadioBatch("station", 1, tracks), null).join()
            c.next().join()
            awaitSnapshot { started.isCompleted }
            withTimeout(1000) { c.next().join() }
            assertEquals("3", c.current?.id)
            fail.complete(Unit)
            assertTrue(c.playing)
            assertNull(c.error)
            withTimeout(22_000) { while (c.radioIssue == null) delay(20) }
            assertEquals(tracks.size, c.queue.size)
            c.retryRadio()
            awaitSnapshot { c.queue.last().id == "next" }
            assertEquals(6, requests.size)
            assertEquals(1, requests.distinct().size)
            assertEquals("3", c.current?.id)
        } finally {
            scope.cancel()
            http.close()
        }
    }

    @Test
    fun lateStationRefillAdvancesOnceAndHonoursPauseStopAndSleep() = runBlocking<Unit> {
        for (gesture in listOf("continue", "pause", "stop", "sleep")) {
            val release = CompletableDeferred<Unit>()
            val http = playerServer { _, method ->
                if (method != "continueSparrowRadio") return@playerServer null
                release.await()
                respond("""{"subsonic-response":{"status":"ok","sonicRadio":{"stationId":"s","revision":2,"entry":[{"id":"new","title":"New","duration":600}]}}}""")
            }
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            val audio = RecordingAudio()
            val c = PlayerController(scope, http, audio) {}
            try {
                c.login("https://music.example", "listener", "test", true)
                awaitSnapshot { !c.busy }
                c.playStation(requireNotNull(c.client), SonicRadioBatch("s", 1, listOf(Track("old", "Old", duration = 60))), null).join()
                audio.playback = audio.playback.copy(positionMs = 60_000, ended = true)
                awaitSnapshot { audio.playback == AudioState() } // Ended file was released.
                when (gesture) {
                    "pause" -> c.togglePlayback().join()
                    "stop" -> c.stopFromSystem().join()
                    "sleep" -> c.sleepTimer(boundary = "track")
                }
                release.complete(Unit)
                awaitSnapshot { c.queue.size == 2 }
                assertEquals(if (gesture == "stop") "old" else "new", c.current?.id, gesture)
                assertEquals(gesture == "continue", c.playing, gesture)
                assertEquals(if (gesture == "continue") 2 else 1, audio.loads, gesture)
            } finally {
                scope.cancel()
                http.close()
            }
        }
    }

    @Test
    fun finishedQueueStartsRadioWithHeardTracksAndKeepsTheOriginalQueue() = runBlocking<Unit> {
        val request = CompletableDeferred<List<SonicPlayedTrack>>()
        val http = playerServer(sonic = true) { call, method ->
            if (method != "startSparrowRadio") return@playerServer null
            val form = call.body.toByteArray().decodeToString().parseUrlEncodedParameters()
            request.complete(Json.decodeFromString(requireNotNull(form["played"])))
            respond("""
                {"subsonic-response":{"status":"ok","sonicRadio":{"stationId":"station","revision":1,"entry":[
                    {"id":"same-album","title":"Same album","albumId":"last"},
                    {"id":"heard","title":"A repeat","albumId":"earlier"},
                    {"id":"new","title":"New","albumId":"different","duration":600},
                    {"id":"another","title":"Another recommendation","albumId":"other","duration":600}
                ]}}}
            """.trimIndent())
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val audio = RecordingAudio()
        val c = PlayerController(scope, http, audio) {}
        val heard = Track("heard", "Heard", albumId = "earlier", duration = 2)
        val skipped = Track("skipped", "Skipped", albumId = "earlier", duration = 2)
        val last = Track("last", "Last", albumId = "last", duration = 2)
        suspend fun finish() {
            audio.playback = audio.playback.copy(positionMs = 1500)
            awaitSnapshot { c.position == 1500L }
            audio.playback = audio.playback.copy(positionMs = 2000, ended = true)
        }
        try {
            c.login("https://music.example", "listener", "test", true)
            awaitSnapshot { !c.busy }
            c.play(listOf(heard, skipped)).join()
            c.append(listOf(last)).join()
            finish()
            awaitSnapshot { c.current?.id == skipped.id }
            c.next().join()
            assertEquals(last.id, c.current?.id)
            assertFalse(request.isCompleted)
            finish()
            awaitSnapshot { c.current?.id == "new" && c.playing }
            assertEquals(listOf(heard.id, last.id), request.await().map { it.id })
            assertEquals(listOf(heard.id, skipped.id, last.id, "new", "another"), c.queue.map { it.id })
            assertEquals(3, c.continuationStart)
            assertTrue(c.radioActive)
            c.playNext(skipped).join()
            c.toggleShuffle()
            c.next().join()
            assertEquals(skipped.id, c.current?.id)
        } finally {
            scope.cancel()
            http.close()
        }
    }

    @Test
    fun queueEndOverrideAppliesOnlyToThatQueueAndSleepWinsOverContinuation() = runBlocking<Unit> {
        val requests = AtomicInteger()
        val http = playerServer(sonic = true) { _, method ->
            if (method != "getRandomSongs") return@playerServer null
            requests.incrementAndGet()
            respond("""{"subsonic-response":{"status":"ok","randomSongs":{"song":[
                {"id":"same","title":"Same","duration":10},{"id":"shuffle","title":"Shuffle","duration":10}
            ]}}}""")
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val audio = RecordingAudio()
        val c = PlayerController(scope, http, audio) {}
        val songs = listOf(Track("same", "Same", duration = 10))
        suspend fun finish() {
            audio.playback = audio.playback.copy(positionMs = 10_000, ended = true)
        }
        try {
            c.login("https://music.example", "listener", "test", true)
            awaitSnapshot { !c.busy }
            c.music.configure(c.music.preferences.copy(queueEndAction = QueueEndAction.Shuffle))
            c.play(songs).join()
            c.setQueueEndAction(QueueEndAction.Stop).join()
            finish()
            awaitSnapshot { c.queueFinished && !c.playing }
            assertEquals(0, requests.get())
            assertEquals(songs, c.queue)

            c.play(songs).join()
            assertEquals(QueueEndAction.Shuffle, c.queueEndAction)
            c.sleepTimer(boundary = "track")
            finish()
            awaitSnapshot { c.queueFinished && c.sleepBoundary.isEmpty() }
            assertEquals(0, requests.get())

            c.play(songs).join()
            finish()
            awaitSnapshot { c.current?.id == "shuffle" && c.playing }
            assertEquals(1, requests.get())
            assertEquals(QueueEndAction.Shuffle, c.continuationKind)
        } finally {
            scope.cancel()
            http.close()
        }
    }

    @Test
    fun stoppingWhileQueueRadioLoadsKeepsLateRecommendationsOutOfTheQueue() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val http = playerServer(sonic = true) { _, method ->
            if (method != "startSparrowRadio") return@playerServer null
            started.complete(Unit)
            release.await()
            respond("""{"subsonic-response":{"status":"ok","sonicRadio":{"stationId":"s","revision":1,
                "entry":[{"id":"new","title":"New","duration":600}]}}}""")
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val audio = RecordingAudio()
        val c = PlayerController(scope, http, audio) {}
        val track = Track("last", "Last", duration = 10)
        try {
            c.login("https://music.example", "listener", "test", true)
            awaitSnapshot { !c.busy }
            c.play(listOf(track)).join()
            audio.playback = audio.playback.copy(positionMs = 10_000, ended = true)
            withTimeout(5000) { started.await() }
            c.setQueueEndAction(QueueEndAction.Stop).join()
            release.complete(Unit)
            assertNull(c.loadingContinuation)
            assertTrue(c.queueFinished)
            assertFalse(c.playing)
            assertEquals(listOf(track), c.queue)
        } finally {
            scope.cancel()
            http.close()
        }
    }

    @Test
    fun listeningEventsFollowActualPlaybackAcrossSelectionsAndRetryUnchanged() = runBlocking<Unit> {
        val received = java.util.concurrent.CopyOnWriteArrayList<SonicListeningEvent>()
        val failed = CompletableDeferred<Unit>()
        val http = playerServer(taste = true) { request, method ->
            if ("ListeningEvents" !in method) return@playerServer null
            val form = request.body.toByteArray().decodeToString().parseUrlEncodedParameters()
            received += Json.decodeFromString<List<SonicListeningEvent>>(requireNotNull(form["events"]))
            if (failed.complete(Unit)) throw HttpRequestTimeoutException(request)
            respond("""{"subsonic-response":{"status":"ok"}}""")
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val audio = RecordingAudio()
        val c = PlayerController(scope, http, audio) {}
        val tracks = listOf(600, 600, 0, 100_000).mapIndexed { index, duration ->
            Track("${index + 1}", "Track ${index + 1}", duration = duration)
        }
        suspend fun progress(ms: Long) {
            val next = audio.playback.positionMs + ms
            audio.playback = audio.playback.copy(positionMs = next)
            awaitSnapshot { c.position == next }
        }
        try {
            c.attachPersistence(memoryStore())
            c.login("https://music.example", "listener", "test", true)
            awaitSnapshot { !c.busy }
            c.play(tracks).join()
            progress(100)
            c.seek(42_000).join()
            c.togglePlayback().join()
            progress(80) // Decoder moved while paused.
            c.togglePlayback().join()
            audio.playback = audio.playback.copy(buffering = true)
            progress(90)
            audio.playback = audio.playback.copy(buffering = false)
            progress(90)
            progress(100)
            c.jumpToQueue(2).join() // Track 2 in the queue was never loaded.
            awaitSnapshot { failed.isCompleted }
            progress(100)
            audio.playback = audio.playback.copy(ended = true)
            awaitSnapshot { c.index == 3 }
            progress(100)
            c.previous().join()
            progress(100)
            c.jumpToQueue(1).join() // Back to the previously skipped-over entry is a manual selection.
            progress(100)
            c.jumpToQueue(0).join()
            progress(100)
            c.play(listOf(tracks.first()), shuffled = true).join()
            progress(100)
            c.playStation(requireNotNull(c.client), SonicRadioBatch("station", 1, tracks), null).join()
            progress(100)
            c.next().join()
            progress(100)
            c.stopFromSystem().join()
            awaitSnapshot { received.distinctBy { it.eventId }.size == 9 }

            assertEquals(received[0], received[1])
            val events = received.distinctBy { it.eventId }
            assertEquals(200L, events.first().listenedMs)
            assertEquals(0L, events[1].durationMs)
            assertEquals(86_400_000L, events[2].durationMs)
            assertEquals(listOf("1", "3", "4", "3", "2", "1", "1", "1", "2"), events.map { it.trackId })
            assertEquals(listOf("skip", "complete", "skip", "skip", "skip", "skip", "skip", "skip", "stop"), events.map { it.action })
            assertEquals(listOf("manual", "manual", "queue", "replay", "manual", "replay", "shuffle", "radio", "radio"), events.map { it.source })
            assertEquals(1, events.take(6).map { it.sessionId }.distinct().size)
            assertEquals(1, events.takeLast(2).map { it.sessionId }.distinct().size)
            assertEquals(3, events.map { it.sessionId }.distinct().size)
            assertTrue(events.takeLast(2).all { it.stationId == "station" })
            assertTrue(events.dropLast(2).all { it.stationId == null })
        } finally {
            scope.cancel()
            c.music.close(clear = true)
            http.close()
        }
    }

    @Test
    fun seekBackAndRelistenCanExceedTrackDuration() = runBlocking<Unit> {
        val received = CompletableDeferred<SonicListeningEvent>()
        val http = playerServer(taste = true) { request, method ->
            if ("ListeningEvents" !in method) return@playerServer null
            val form = request.body.toByteArray().decodeToString().parseUrlEncodedParameters()
            received.complete(Json.decodeFromString<List<SonicListeningEvent>>(requireNotNull(form["events"])).single())
            respond("""{"subsonic-response":{"status":"ok"}}""")
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val audio = RecordingAudio()
        val c = PlayerController(scope, http, audio) {}
        try {
            c.login("https://music.example", "listener", "test", true)
            awaitSnapshot { !c.busy }
            c.play(listOf(Track("short", "Short", duration = 1))).join()
            repeat(2) {
                for (position in 200L..800L step 200L) {
                    audio.playback = audio.playback.copy(positionMs = position)
                    awaitSnapshot { c.position == position }
                }
                c.seek(0).join()
            }
            c.stopFromSystem().join()
            assertEquals(1600L, withTimeout(2000) { received.await() }.listenedMs)
        } finally {
            scope.cancel()
            http.close()
        }
    }

    @Test
    fun shutdownListenWaitsForTheSameServerAccountAndCapabilityAfterRelaunch() = runBlocking<Unit> {
        val store = memoryStore()
        val deliveries = java.util.concurrent.CopyOnWriteArrayList<SonicListeningEvent>()
        suspend fun launchPlayer(host: String, user: String, capable: Boolean, play: Boolean, fail: Boolean) {
            val http = playerServer(taste = capable) { request, method ->
                when {
                    method == "getUser" ->
                        respond("""{"subsonic-response":{"status":"ok","user":{"username":"$user"}}}""")
                    "ListeningEvents" in method -> {
                        val form = request.body.toByteArray().decodeToString().parseUrlEncodedParameters()
                        val event = Json.decodeFromString<List<SonicListeningEvent>>(requireNotNull(form["events"])).single()
                        deliveries.add(event)
                        assertEquals("alice", user)
                        assertEquals("one.example", host)
                        assertTrue(capable)
                        if (fail) throw HttpRequestTimeoutException(request)
                        respond("""{"subsonic-response":{"status":"ok"}}""")
                    }
                    else -> null
                }
            }
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            val audio = RecordingAudio()
            val c = PlayerController(scope, http, audio) {}
            try {
                c.attachPersistence(store)
                c.login("https://$host", user, "test", true)
                awaitSnapshot { !c.busy }
                assertNull(c.error)
                if (play) {
                    c.play(listOf(Track("song", "Song", duration = 60))).join()
                    audio.playback = audio.playback.copy(positionMs = 100)
                    awaitSnapshot { c.position == 100L }
                }
                c.shutdown()
            } finally {
                scope.cancel()
                http.close()
            }
        }
        launchPlayer("one.example", "alice", capable = true, play = true, fail = true)
        val event = deliveries.first()
        assertEquals("stop", event.action)
        val attempts = deliveries.size
        launchPlayer("one.example", "bob", capable = true, play = false, fail = false)
        launchPlayer("two.example", "alice", capable = true, play = false, fail = false)
        launchPlayer("one.example", "alice", capable = false, play = true, fail = false)
        assertEquals(attempts, deliveries.size)
        launchPlayer("one.example", "alice", capable = true, play = false, fail = false)
        assertEquals(attempts + 1, deliveries.size)
        assertTrue(deliveries.all { it == event })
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

    @Test
    fun queueRetriesAndPrefetchesUpcomingTracksWhenBufferIsHealthy() = runBlocking<Unit> {
        val requests = mutableListOf<String>()
        val slowStarted = CompletableDeferred<Unit>()
        val slowCancelled = CompletableDeferred<Unit>()
        val http = playerServer { request, method ->
            if (method != "stream") return@playerServer null
            val id = requireNotNull(request.url.parameters["id"])
            requests += id
            if (requests.size == 1) throw HttpRequestTimeoutException(request)
            if (requests.size == 2) {
                slowStarted.complete(Unit)
                try { awaitCancellation() } finally { slowCancelled.complete(Unit) }
            }
            respond(byteArrayOf(1, 2, 3), headers = headersOf(HttpHeaders.ContentType, "audio/mpeg"))
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val audio = RecordingAudio()
        val c = PlayerController(scope, http, audio) {}
        try {
            c.attachPersistence(memoryStore())
            c.music.configure(c.music.preferences.copy(unmeteredOnly = false))
            c.login("https://${UUID.randomUUID()}.example", "listener", "test", true)
            awaitSnapshot { !c.busy }
            c.play(listOf(Track("first", "First", duration = 180), Track("next", "Next", duration = 180))).join()
            audio.playback = audio.playback.copy(bufferedAheadMs = 1_000)
            audio.advanceThroughStartup(c)
            assertTrue(requests.isEmpty())
            audio.playback = audio.playback.copy(bufferedAheadMs = 25_000)
            audio.advanceThroughStartup(c)
            awaitSnapshot { requests.size == 1 && c.music.status.startsWith("Transfer interrupted") }
            assertEquals("next", requests.first())
            // No change in queue or preferences: timeout must still trigger a retry.
            awaitSnapshot { slowStarted.isCompleted }
            audio.playback = audio.playback.copy(bufferedAheadMs = 1_000)
            awaitSnapshot { slowCancelled.isCompleted && c.music.status == "Waiting for smooth playback" }
            assertTrue(c.music.library.copies.isEmpty())
            c.togglePlayback().join()
            awaitSnapshot { c.music.library.copies.size == 2 }
            assertFalse(c.playing)
        } finally {
            scope.cancel()
            c.music.close(clear = true)
            http.close()
        }
    }

    @Test
    fun managedQueueCacheHonorsServerDeferralsWithoutUsingPlaybackEndpoint() = runBlocking<Unit> {
        val cacheRequests = AtomicInteger()
        val playbackRequests = AtomicInteger()
        val http = playerServer { request, method ->
            when (method) {
                "getOpenSubsonicExtensions" -> respond("""{"subsonic-response":{"status":"ok",
                    "openSubsonicExtensions":[{"name":"formPost","versions":[1]},
                    {"name":"sparrowDownloadTranscoding","versions":[1]},
                    {"name":"sparrowManagedDownloads","versions":[1]}]}}""")
                "stream" -> {
                    playbackRequests.incrementAndGet()
                    respond(byteArrayOf(1, 2, 3), headers = headersOf(HttpHeaders.ContentType, "audio/mpeg"))
                }
                "cacheSparrowAudio" -> {
                    assertEquals("song", request.url.parameters["id"])
                    if (cacheRequests.incrementAndGet() == 1)
                        respond("busy", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "4"))
                    else respond(byteArrayOf(1, 2, 3), headers = headersOf(HttpHeaders.ContentType, "audio/mpeg"))
                }
                else -> null
            }
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val c = PlayerController(scope, http, RecordingAudio()) {}
        try {
            c.attachPersistence(memoryStore())
            c.music.configure(c.music.preferences.copy(pauseTransfers = true, unmeteredOnly = false))
            c.login("https://${UUID.randomUUID()}.example", "listener", "test", true)
            awaitSnapshot { !c.busy }
            c.play(listOf(Track("song", "Song", duration = 180))).join()
            c.togglePlayback().join()
            c.music.configure(c.music.preferences.copy(pauseTransfers = false))
            awaitSnapshot { cacheRequests.get() == 1 && c.music.status.startsWith("Server is prioritizing") }
            assertTrue(c.music.library.copies.isEmpty())
            assertContains(c.music.status, "4 seconds")
            c.music.configure(c.music.preferences.copy(pauseTransfers = true))
            awaitSnapshot { c.music.status == "Transfers paused" }
            c.music.configure(c.music.preferences.copy(pauseTransfers = false))
            delay(1000)
            assertEquals(1, cacheRequests.get())
            withTimeout(7000) {
                while (c.music.library.copies.isEmpty()) {
                    Snapshot.sendApplyNotifications()
                    delay(20)
                }
            }
            assertEquals(2, cacheRequests.get())
            assertEquals(0, playbackRequests.get())
            assertContains(c.debugLog.timeline.value.text(), "Queue cache download deferred")
            assertFalse(c.playing)
        } finally {
            scope.cancel()
            c.music.close(clear = true)
            http.close()
        }
    }

    @Test
    fun stalledStreamRestartsAtTheCurrentCursorWithoutSkipping() = runBlocking<Unit> {
        val http = playerServer { _, _ -> null }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val audio = RecordingAudio()
        val c = PlayerController(scope, http, audio) {}
        try {
            c.attachPersistence(memoryStore())
            c.music.configure(c.music.preferences.copy(pauseTransfers = true))
            c.login("https://${UUID.randomUUID()}.example", "listener", "test", true)
            awaitSnapshot { !c.busy }
            c.play(listOf(Track("first", "First", duration = 180), Track("next", "Next", duration = 180))).join()
            audio.playback = audio.playback.copy(positionMs = 21_000, buffering = true, bufferedAheadMs = 0)
            withTimeout(20_000) {
                while (audio.loads < 2) delay(100)
            }
            awaitSnapshot { c.position == 21_000L && c.playing }
            assertEquals(21_000L, audio.loadedPosition)
            assertEquals(0, c.index)
            assertNull(c.error)
            assertContains(c.debugLog.timeline.value.text(), "Audio buffering sustained")
        } finally {
            scope.cancel()
            c.music.close(clear = true)
            http.close()
        }
    }

    @Test
    fun slowTransferHasAnIdleDeadlineInsteadOfATotalDeadline() = runBlocking<Unit> {
        val result = withTransferProgress(idleMs = 500) { progress ->
            repeat(5) {
                delay(200)
                progress()
            }
            42
        }
        assertEquals(42, result)
        assertFailsWith<TransferTimeout> {
            withTransferProgress(idleMs = 100) { awaitCancellation() }
        }
        val http = HttpClient(MockEngine {
            delay(300)
            respond(byteArrayOf(1, 2, 3), headers = headersOf(HttpHeaders.ContentType, "audio/mpeg"))
        }) {
            install(HttpTimeout) { requestTimeoutMillis = 100 }
        }
        val client = OpenSubsonicClient("https://music.example", http, Credentials.ApiKey("test"))
        val key = "slow-transfer-${UUID.randomUUID()}"
        try {
            val size = MediaFiles.fetch(key, client, client.streamUrl("song"))
            assertEquals(3L, size)
            assertContentEquals(byteArrayOf(1, 2, 3), File(assertNotNull(MediaFiles.source(key))).readBytes())
        } finally {
            MediaFiles.remove(key)
            http.close()
        }
    }

    @Test
    fun cachedArtworkAvoidsRevalidationUntilExplicitRefresh() = runBlocking {
        val requests = AtomicInteger()
        val http = playerServer { request, method ->
            if (method != "getCoverArt") return@playerServer null
            requests.incrementAndGet()
            if (request.headers[HttpHeaders.IfNoneMatch] == "cover") {
                respond("", HttpStatusCode.NotModified, headersOf(HttpHeaders.ETag, "cover"))
            } else respond(byteArrayOf(4, 2), headers = headersOf(HttpHeaders.ETag, "cover"))
        }
        val identity = SavedConnection("https://music.example", "listener")
        val store = memoryStore()
        val music = OfflineMusic(this).apply {
            attach(store)
            open(identity)
        }
        try {
            val client = OpenSubsonicClient(identity.server, http, Credentials.ApiKey("test"))
            repeat(3) { assertContentEquals(byteArrayOf(4, 2), music.browsingArtwork(client, "one", 128)) }
            assertEquals(1, requests.get())
            delay(5)
            music.invalidateBrowsingArtwork()
            assertContentEquals(byteArrayOf(4, 2), music.browsingArtwork(client, "one", 128))
            assertEquals(2, requests.get())
            val reopened = OfflineMusic(this).apply {
                attach(store)
                open(identity)
            }
            assertContentEquals(byteArrayOf(4, 2), reopened.browsingArtwork(client, "one", 128))
            assertEquals(2, requests.get())
        } finally {
            music.close(clear = true)
            http.close()
        }
    }

    @Test
    fun changingBufferMeasurementsDoNotResetListeningBaseline() = runBlocking {
        val start = AudioState(paused = false, bufferedAheadMs = 5_000)
        val pass = ListeningPass(Track("song", "Song", duration = 180), "session", "queue", null, start)
        delay(400)
        pass.sample(start.copy(bufferedAheadMs = 6_000))
        delay(400)
        pass.sample(start.copy(positionMs = 800, bufferedAheadMs = 7_000))
        assertEquals(800L, assertNotNull(pass.finish("stop")).listenedMs)
    }

    @Test
    fun settingsSectionsKeepBackNavigationAndRestoreServerSubpages() = runBlocking<Unit> {
        var admin = true
        val adminRequests = AtomicInteger()
        val http = playerServer { _, method ->
            when (method) {
                "getUser" -> respond("""{"subsonic-response":{"status":"ok","user":{"username":"listener","adminRole":$admin}}}""")
                "getUsers" -> {
                    adminRequests.incrementAndGet()
                    respond("""{"subsonic-response":{"status":"ok","users":{"user":[{"username":"listener","adminRole":true}]}}}""")
                }
                else -> null
            }
        }
        val store = memoryStore()
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val c = PlayerController(scope, http, RecordingAudio()) {}
        try {
            c.attachPersistence(store)
            c.login("https://${UUID.randomUUID()}.example", "listener", "test", true)
            awaitSnapshot { !c.busy }
            c.navigate("Settings")
            awaitSnapshot { !c.busy && c.page == "Settings" }
            c.navigate("Support")
            awaitSnapshot { !c.busy && c.page == "Support" }
            c.navigate("Debug log")
            awaitSnapshot { !c.busy && c.page == "Debug log" }
            c.back()
            assertEquals("Support", c.page)
            c.selectSettingsSection("Server")
            awaitSnapshot { !c.busy && c.page == "Server" }
            c.navigate("Server users")
            awaitSnapshot { !c.busy && c.page == "Server users" }
            assertEquals(1, c.users.size)
            val identity = assertNotNull(store.connection())
            awaitSnapshot { store.navigation(identity)?.screen?.page == "Server users" }
            val restored = PlayerController(scope, http, RecordingAudio()) {}
            restored.attachPersistence(store)
            restored.restoreLastSession()
            awaitSnapshot { !restored.busy && restored.page == "Server users" }
            assertEquals(1, restored.users.size)
            restored.back()
            assertEquals("Server", restored.page)
            restored.back()
            assertEquals("Settings", restored.page)
            restored.selectSettingsSection("Appearance")
            awaitSnapshot { !restored.busy && restored.page == "Appearance" }
            restored.selectSettingsSection("Source")
            awaitSnapshot { !restored.busy && restored.page == "Source" }
            restored.back()
            assertEquals("Settings", restored.page)
            assertFalse(restored.canGoBack)
            admin = false
            val before = adminRequests.get()
            val listener = PlayerController(scope, http, RecordingAudio()) {}
            listener.attachPersistence(memoryStore())
            listener.login("https://${UUID.randomUUID()}.example", "listener", "test", true)
            awaitSnapshot { !listener.busy }
            listener.navigate("Server")
            awaitSnapshot { !listener.busy }
            assertEquals("Administrator access required.", listener.error)
            assertEquals(before, adminRequests.get())
        } finally {
            scope.cancel()
            http.close()
        }
    }

    @Test
    fun switchingTabsPreservesIndependentAlbumAndSettingsBackStacks() = runBlocking<Unit> {
        val albumRequests = AtomicInteger()
        var playlistUpdated = false
        val http = playerServer { request, method ->
            when (method) {
                "getAlbum" -> {
                    albumRequests.incrementAndGet()
                    val id = request.url.parameters["id"]
                    respond("""{"subsonic-response":{"status":"ok","album":{
                        "id":"$id","name":"Album $id","song":[{"id":"track-$id","title":"Song","duration":180}]
                    }}}""")
                }
                "getAlbumList2" -> respond("""{"subsonic-response":{"status":"ok","albumList2":{
                    "album":[{"id":"one","name":"Album one"},{"id":"two","name":"Album two"}]
                }}}""")
                "getPlaylists" -> respond("""{"subsonic-response":{"status":"ok","playlists":{
                    "playlist":[{"id":"list","name":"Playlist"}]
                }}}""")
                "getPlaylist" -> {
                    val entry = if (playlistUpdated) """,{"id":"track-one","title":"Song"}""" else ""
                    respond("""{"subsonic-response":{"status":"ok","playlist":{
                        "id":"list","name":"Playlist","entry":[{"id":"original","title":"Original"}$entry]
                    }}}""")
                }
                "updatePlaylist" -> {
                    playlistUpdated = true
                    respond("""{"subsonic-response":{"status":"ok"}}""")
                }
                else -> null
            }
        }
        val store = memoryStore()
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val c = PlayerController(scope, http, RecordingAudio()) {}
        try {
            c.attachPersistence(store)
            c.login("https://${UUID.randomUUID()}.example", "listener", "test", true)
            awaitSnapshot { !c.busy && c.client != null }
            c.navigate("Library")
            awaitSnapshot { !c.busy && c.page == "Library" }
            c.navigate("Albums")
            awaitSnapshot { !c.busy && c.page == "Albums" }
            c.openAlbum(c.albums.first())
            awaitSnapshot { !c.busy && c.selectedAlbum?.id == "one" }
            val track = c.selectedAlbum!!.song.single()
            c.navigate("Settings")
            awaitSnapshot { !c.busy && c.page == "Settings" }
            c.navigate("Support")
            awaitSnapshot { !c.busy && c.page == "Support" }
            c.navigate("Debug log")
            awaitSnapshot { !c.busy && c.page == "Debug log" }
            c.rateTrack(track, 5)
            awaitSnapshot { !c.busy && c.error == null }
            c.navigate("Home")
            awaitSnapshot { !c.busy && c.page == "Home" }
            c.openAlbum(c.albums.last())
            awaitSnapshot { !c.busy && c.selectedAlbum?.id == "two" }
            val fetched = albumRequests.get()
            c.navigate("Library")
            awaitSnapshot { !c.busy && c.activeTab == "Library" }
            assertEquals("one", c.selectedAlbum?.id)
            assertEquals(5, c.selectedAlbum?.song?.single()?.userRating)
            assertEquals(2, c.navigationDepth)
            assertEquals(fetched, albumRequests.get())
            c.navigate("Settings")
            awaitSnapshot { !c.busy && c.activeTab == "Settings" }
            assertEquals("Debug log", c.page)
            c.back()
            assertEquals("Support", c.page)
            c.navigate("Home")
            awaitSnapshot { !c.busy && c.activeTab == "Home" }
            assertEquals("two", c.selectedAlbum?.id)
            c.back()
            assertEquals("Home", c.page)
            c.navigate("Library")
            awaitSnapshot { !c.busy && c.activeTab == "Library" }
            c.back()
            assertEquals("Albums", c.page)
            assertEquals(listOf("one", "two"), c.albums.map { it.id })
            c.back()
            assertEquals("Library", c.page)
            assertFalse(c.canGoBack)
            c.navigate("Settings")
            awaitSnapshot { !c.busy && c.activeTab == "Settings" }
            assertEquals("Support", c.page)
            c.navigate("Settings")
            awaitSnapshot { !c.busy && c.page == "Settings" }
            assertFalse(c.canGoBack)
            c.navigate("Library")
            awaitSnapshot { !c.busy && c.page == "Library" }
            c.navigate("Playlists")
            awaitSnapshot { !c.busy && c.page == "Playlists" }
            c.openPlaylist(c.playlists.single())
            awaitSnapshot { !c.busy && c.selectedPlaylist?.id == "list" }
            c.navigate("Home")
            awaitSnapshot { !c.busy && c.activeTab == "Home" }
            c.savePlaylist("Playlist", listOf(track), id = "list") {}
            awaitSnapshot { !c.busy && playlistUpdated }
            c.navigate("Library")
            awaitSnapshot { !c.busy && c.activeTab == "Library" }
            assertEquals(listOf("original", "track-one"), c.selectedPlaylist?.entry?.map { it.id })
        } finally {
            scope.cancel()
            http.close()
        }
    }

    @Test
    fun remoteOverrideChangesActiveClientAndSurvivesRestartWithoutUsingLoginAddress() = runBlocking {
        val old = "https://proxy.example"
        val direct = "http://100.92.115.112:4040"
        val store = memoryStore()
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        var directReachable = true
        val oldRequests = AtomicInteger()
        val http = playerServer(localRoute = old) { request, method ->
            val host = request.url.host
            if (host == "proxy.example") oldRequests.incrementAndGet()
            when (host) {
                "different.example" -> {
                    assertEquals("getSparrowServerIdentity", method)
                    assertNull(request.url.parameters["apiKey"])
                    respond("""{"subsonic-response":{"status":"ok","serverIdentity":{"id":"other"}}}""")
                }
                "100.92.115.112" -> {
                    if (!directReachable) throw HttpRequestTimeoutException(request)
                    null
                }
                else -> null
            }
        }
        fun controller() = PlayerController(scope, http, RecordingAudio()) {}.apply { attachPersistence(store) }
        try {
            val first = controller()
            first.login(old, "listener", "test", true)
            awaitSnapshot { !first.busy }
            assertEquals(old, first.client?.baseUrl)
            first.configureRoutes("", "https://different.example")
            awaitSnapshot { !first.busy }
            assertEquals("The endpoint belongs to a different server.", first.error)
            assertEquals("", store.connection()?.remoteOverride)
            directReachable = false
            first.configureRoutes("", direct)
            awaitSnapshot { !first.busy }
            assertNotNull(first.error)
            assertEquals(old, first.client?.baseUrl)
            assertEquals("", store.connection()?.remoteOverride)

            directReachable = true
            val beforeSwitch = oldRequests.get()
            first.configureRoutes("", direct)
            awaitSnapshot { !first.busy }
            assertNull(first.error)
            assertEquals(direct, first.client?.baseUrl)
            assertEquals(direct, store.connection()?.remoteOverride)
            val restored = controller()
            restored.restoreLastSession()
            awaitSnapshot { !restored.busy }
            assertNull(restored.error)
            assertEquals(direct, restored.client?.baseUrl)
            directReachable = false
            val unavailable = controller()
            unavailable.restoreLastSession()
            awaitSnapshot { !unavailable.busy }
            assertNull(unavailable.client)
            assertNotNull(unavailable.error)
            assertEquals(direct, store.connection()?.remoteOverride)
            assertEquals(beforeSwitch, oldRequests.get())
        } finally {
            scope.cancel()
            http.close()
        }
    }

    private fun memoryStore() = PlayerSessionStore(object : PlayerStorage {
        val values = mutableMapOf<String, String>()
        override suspend fun readCredential(connection: SavedConnection) = values["secret:${connection.server}:${connection.username}"]
        override suspend fun saveCredential(connection: SavedConnection, secret: String) {
            values["secret:${connection.server}:${connection.username}"] = secret
        }
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun remove(key: String) { values.remove(key) }
    })

    private fun playerServer(
        localRoute: String? = null,
        taste: Boolean = false,
        sonic: Boolean = false,
        mixes: Boolean = false,
        handle: suspend MockRequestHandleScope.(HttpRequestData, String) -> HttpResponseData?,
    ) = HttpClient(MockEngine { request ->
        val method = request.url.encodedPath.substringAfterLast('/').substringBefore('.')
        handle(request, method) ?: run {
            val body = when (method) {
                "getOpenSubsonicExtensions" -> {
                     val extensions = listOfNotNull("formPost", "sparrowDownloadTranscoding",
                         "sparrowTasteProfile".takeIf { taste },
                         "sparrowSonicDiscovery".takeIf { sonic },
                         "sparrowPersonalMixes".takeIf { mixes },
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
