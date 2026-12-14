package com.sidpatchy.sparrow.player

import androidx.compose.runtime.*
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object MacPlatform {
    val available by lazy {
        if (!macDesktop) false else {
            val packaged = System.getProperty("compose.application.resources.dir")
                ?.let { File(it, "libSparrowMac.dylib") }
            val library = packaged ?: System.getProperty("sparrow.macos.library")?.let(::File)
            library != null && runCatching { System.load(library.absolutePath) }.isSuccess
        }
    }

    external fun readCredential(account: String): ByteArray?
    external fun saveCredential(account: String, secret: ByteArray)
    external fun clearCredential(account: String)
    external fun reduceMotion(): Boolean
    external fun startMediaSession(commands: MacMediaCommands)
    external fun stopMediaSession()
    external fun setMediaArtwork(key: String, data: ByteArray)
    external fun setNowPlaying(
        title: String?, artist: String, album: String, artworkKey: String?, duration: Double, position: Double,
        playing: Boolean, previous: Boolean, next: Boolean,
    )
}

internal fun macCredentialAccount(connection: SavedConnection): String {
    val identity = buildString {
        for (value in listOf(connection.server, connection.username, connection.credentialKind)) {
            append(value.length).append(':').append(value)
        }
    }
    return MessageDigest.getInstance("SHA-256").digest(identity.encodeToByteArray()).toHexString()
}

internal class MacMediaCommands(private val action: (String, Double) -> Unit) {
    // Called by the native MediaPlayer remote-command handlers.
    fun dispatch(name: String, value: Double) = action(name, value)
}

private data class MacCoverRequest(val client: OpenSubsonicClient, val id: String, val offline: Boolean) {
    val key get() = "${System.identityHashCode(client)}:$id"
}

private fun PlayerController.macCoverRequest(): MacCoverRequest? {
    val connection = client ?: return null
    val id = current?.coverArt ?: return null
    return MacCoverRequest(connection, id, offline)
}

@Composable
internal fun MacMediaSession(c: PlayerController) {
    if (!MacPlatform.available) return
    val scope = rememberCoroutineScope()
    DisposableEffect(c) {
        MacPlatform.startMediaSession(MacMediaCommands { name, value ->
            scope.launch {
                when (name) {
                    "toggle" -> c.togglePlayback()
                    "next" -> c.skipFromSystem(forward = true)
                    "previous" -> c.skipFromSystem(forward = false)
                    else -> mediaAction(c, name, value)
                }
            }
        })
        onDispose { MacPlatform.stopMediaSession() }
    }
    LaunchedEffect(c) {
        launch {
            snapshotFlow { c.macCoverRequest() }.collectLatest { request ->
                if (request == null) return@collectLatest
                val bytes = withContext(Dispatchers.IO) {
                        systemArtwork(c.music, request.client, request.id, request.offline, size = 600)
                }
                if (bytes != null) MacPlatform.setMediaArtwork(request.key, bytes)
            }
        }
        snapshotFlow {
            val track = c.current
            MacPlaybackState(track?.title, track?.displayArtist(c.music.preferences.romanizedArtists).orEmpty(), track?.album.orEmpty(),
                c.macCoverRequest()?.key, track?.duration?.toDouble() ?: 0.0, c.position / 1000.0,
                c.playing, c.canSkipPrevious, c.canSkipNext)
        }.collect {
            MacPlatform.setNowPlaying(it.title, it.artist, it.album, it.artworkKey, it.duration, it.position,
                it.playing, it.previous, it.next)
        }
    }
}

private data class MacPlaybackState(
    val title: String?, val artist: String, val album: String, val artworkKey: String?,
    val duration: Double, val position: Double,
    val playing: Boolean, val previous: Boolean, val next: Boolean,
)
