@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.sidpatchy.sparrow.player

import androidx.compose.runtime.*
import platform.MediaPlayer.*
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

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
        // The lock screen still needs queue updates while UI frames are suspended.
        snapshotFlow { Triple(c.current, c.playing, c.position / 1000) }.collect { (track, playing, elapsed) ->
            info.nowPlayingInfo = track?.let {
                mapOf(
                    MPMediaItemPropertyTitle to it.title,
                    MPMediaItemPropertyArtist to it.artist,
                    MPMediaItemPropertyAlbumTitle to it.album.orEmpty(),
                    MPMediaItemPropertyPlaybackDuration to it.duration,
                    MPNowPlayingInfoPropertyElapsedPlaybackTime to elapsed,
                    MPNowPlayingInfoPropertyPlaybackRate to if (playing) 1.0 else 0.0,
                )
            }
        }
    }
}
