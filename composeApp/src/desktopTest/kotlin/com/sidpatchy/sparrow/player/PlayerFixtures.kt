package com.sidpatchy.sparrow.player

import androidx.compose.runtime.snapshots.Snapshot
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import com.sidpatchy.sparrow.opensubsonic.Track
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.request.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

internal open class RecordingAudio : AudioEngine {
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

internal fun memoryStore(theater: Boolean = false) = PlayerSessionStore(object : PlayerStorage {
    val values = mutableMapOf<String, String>()
    override suspend fun readCredential(connection: SavedConnection) = values["secret:${connection.server}:${connection.username}"]
    override suspend fun saveCredential(connection: SavedConnection, secret: String) {
        values["secret:${connection.server}:${connection.username}"] = secret
    }
    override suspend fun clearCredential(connection: SavedConnection) {
        values.remove("secret:${connection.server}:${connection.username}")
    }
    override fun read(key: String) = values[key]
    override fun write(key: String, value: String) { values[key] = value }
    override fun remove(key: String) { values.remove(key) }
}, theater)

internal fun playerServer(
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

internal suspend fun awaitSnapshot(ready: () -> Boolean) = withTimeout(5000) {
    while (!ready()) {
        Snapshot.sendApplyNotifications()
        delay(10)
    }
}
