@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.sidpatchy.sparrow.player

import androidx.compose.runtime.*
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.Foundation.NSData
import platform.Foundation.create
import platform.MediaPlayer.*
import platform.UIKit.UIImage
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

private data class CoverRequest(val client: OpenSubsonicClient, val id: String, val offline: Boolean)

private fun PlayerController.coverRequest(): CoverRequest? {
    val connection = client ?: return null
    val id = current?.coverArt ?: return null
    return CoverRequest(connection, id, offline)
}

private suspend fun coverImage(read: suspend () -> ByteArray?): UIImage? {
    try {
        val bytes = read() ?: return null
        if (bytes.isEmpty()) return null
        val data = bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }
        return UIImage.imageWithData(data)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        return null
    }
}

@Composable
internal fun IosMediaSession(c: PlayerController) {
    val info = MPNowPlayingInfoCenter.defaultCenter()
    DisposableEffect(c) {
        val commands = MPRemoteCommandCenter.sharedCommandCenter()
        val bindings = mutableListOf<Pair<MPRemoteCommand, Any>>()
        fun bind(command: MPRemoteCommand, action: String) {
            val token = command.addTargetWithHandler { event ->
                val value = (event as? MPChangePlaybackPositionCommandEvent)?.positionTime ?: 0.0
                dispatch_async(dispatch_get_main_queue()) { mediaAction(c, action, value) }
                MPRemoteCommandHandlerStatusSuccess
            }
            bindings.add(command to token)
        }
        bind(commands.playCommand, "play")
        bind(commands.pauseCommand, "pause")
        bind(commands.togglePlayPauseCommand, "playpause")
        bind(commands.nextTrackCommand, "nexttrack")
        bind(commands.previousTrackCommand, "previoustrack")
        bind(commands.changePlaybackPositionCommand, "seekto")
        onDispose {
            for ((command, token) in bindings) command.removeTarget(token)
            info.nowPlayingInfo = null
        }
    }
    LaunchedEffect(c) {
        var cover by mutableStateOf<Pair<CoverRequest, MPMediaItemArtwork>?>(null)
        launch {
            snapshotFlow { c.coverRequest() }.collectLatest { request ->
                cover = null
                if (request == null) return@collectLatest
                val image =
                    withContext(Dispatchers.IO) {
                        val cached = coverImage { c.music.artwork(request.id) }
                        if (cached != null || request.offline) cached
                        else coverImage { request.client.coverArt(request.id, 600) }
                    } ?: return@collectLatest
                cover = request to MPMediaItemArtwork(boundsSize = image.size) { size ->
                    image.imageByPreparingThumbnailOfSize(size) ?: image
                }
            }
        }
        // Keep publishing while the UI is suspended. A new track's text needn't wait for the
        // image, and a slow request for the previous album must never accompany that text.
        snapshotFlow {
            c.current?.let { track ->
                buildMap<Any?, Any> {
                    put(MPMediaItemPropertyTitle, track.title)
                    put(MPMediaItemPropertyArtist, track.artist)
                    put(MPMediaItemPropertyAlbumTitle, track.album.orEmpty())
                    put(MPMediaItemPropertyPlaybackDuration, track.duration)
                    put(MPNowPlayingInfoPropertyElapsedPlaybackTime, c.position / 1000)
                    put(MPNowPlayingInfoPropertyPlaybackRate, if (c.playing) 1.0 else 0.0)
                    cover?.let { (source, artwork) ->
                        if (source == c.coverRequest()) put(MPMediaItemPropertyArtwork, artwork)
                    }
                }
            }
        }.collect { info.nowPlayingInfo = it }
    }
}
