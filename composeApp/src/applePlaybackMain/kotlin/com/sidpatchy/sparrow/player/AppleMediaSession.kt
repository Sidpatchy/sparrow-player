@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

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
private data class AppleCover(val source: CoverRequest, val image: UIImage, val artwork: MPMediaItemArtwork)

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
internal fun AppleMediaSession(c: PlayerController, restartOnPrevious: Boolean): UIImage? {
    var cover by remember(c) { mutableStateOf<AppleCover?>(null) }
    val info = MPNowPlayingInfoCenter.defaultCenter()
    val commands = MPRemoteCommandCenter.sharedCommandCenter()
    DisposableEffect(c, restartOnPrevious) {
        val bindings = mutableListOf<Pair<MPRemoteCommand, Any>>()
        fun bind(command: MPRemoteCommand, action: (Double) -> Unit) {
            val token = command.addTargetWithHandler { event ->
                val value = (event as? MPChangePlaybackPositionCommandEvent)?.positionTime ?: 0.0
                dispatch_async(dispatch_get_main_queue()) { action(value) }
                MPRemoteCommandHandlerStatusSuccess
            }
            bindings.add(command to token)
        }
        bind(commands.playCommand) { mediaAction(c, "play") }
        bind(commands.pauseCommand) { mediaAction(c, "pause") }
        bind(commands.togglePlayPauseCommand) { c.togglePlayback() }
        bind(commands.nextTrackCommand) { c.skipFromSystem(forward = true) }
        bind(commands.previousTrackCommand) {
            c.skipFromSystem(forward = false, restartOnPrevious = restartOnPrevious)
        }
        bind(commands.changePlaybackPositionCommand) { mediaAction(c, "seekto", it) }
        onDispose {
            for ((command, token) in bindings) command.removeTarget(token)
            info.nowPlayingInfo = null
        }
    }
    LaunchedEffect(c, restartOnPrevious) {
        launch {
            snapshotFlow {
                // The first track can still be restarted from a car or the Lock Screen.
                val previous = if (restartOnPrevious) c.current != null else c.canSkipPrevious
                previous to c.canSkipNext
            }.collect { (previous, next) ->
                commands.previousTrackCommand.enabled = previous
                commands.nextTrackCommand.enabled = next
            }
        }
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
                val artwork = MPMediaItemArtwork(boundsSize = image.size) { size ->
                    image.imageByPreparingThumbnailOfSize(size) ?: image
                }
                cover = AppleCover(request, image, artwork)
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
                    put(MPNowPlayingInfoPropertyPlaybackQueueIndex, c.index)
                    put(MPNowPlayingInfoPropertyPlaybackQueueCount, c.queue.size)
                    put(MPMediaItemPropertyPlaybackDuration, track.duration)
                    put(MPNowPlayingInfoPropertyElapsedPlaybackTime, c.position / 1000)
                    // iOS extrapolates elapsed time. Hold it at zero while a restart buffers.
                    put(MPNowPlayingInfoPropertyPlaybackRate, if (c.playbackClock.running) 1.0 else 0.0)
                    cover?.let {
                        if (it.source == c.coverRequest()) put(MPMediaItemPropertyArtwork, it.artwork)
                    }
                }
            }
        }.collect { info.nowPlayingInfo = it }
    }
    return cover?.takeIf { it.source == c.coverRequest() }?.image
}
