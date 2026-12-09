@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package com.sidpatchy.sparrow.player

import androidx.compose.runtime.*
import kotlin.io.encoding.Base64

@JsFun(
    """(callback) => {
  if (!navigator.mediaSession) return;
  for (const action of ['play','pause','previoustrack','nexttrack','stop','seekto','seekbackward','seekforward']) {
    try { navigator.mediaSession.setActionHandler(action, callback ? details => {
      if(action === 'seekbackward' || action === 'seekforward') callback('seekrelative', (details.seekOffset || 10) * (action === 'seekbackward' ? -1 : 1));
      else callback(action, details.seekTime || 0);
    } : null); } catch (_) {}
  }
}"""
)
private external fun mediaHandlers(callback: ((String, Double) -> Unit)?)

@JsFun(
    """(title, artist, album, art) => {
  if (!navigator.mediaSession) return;
  navigator.mediaSession.metadata = title ? new MediaMetadata({title, artist, album, artwork: art ? [{src: art}] : []}) : null;
}"""
)
private external fun mediaMetadata(title: String, artist: String, album: String, art: String)

@JsFun(
    """(state, duration, position) => {
  if (!navigator.mediaSession) return;
  try {
    navigator.mediaSession.playbackState = state;
    if (duration > 0) navigator.mediaSession.setPositionState({duration, playbackRate: 1, position: Math.min(Math.max(position,0),duration)});
    else navigator.mediaSession.setPositionState();
  } catch (_) {}
}"""
)
private external fun mediaState(state: String, duration: Double, position: Double)

@Composable
internal actual fun SystemMediaSession(controller: PlayerController) {
    val track = controller.current
    var art by remember(track?.id, track?.coverArt) { mutableStateOf("") }
    LaunchedEffect(track?.id, track?.coverArt, controller.offline) {
        art = ""
        track?.let { current ->
            systemArtwork(controller, current)?.let { bytes ->
                val type =
                    if (
                        bytes.size > 3 &&
                            bytes[0].toInt() and 255 == 255 &&
                            bytes[1].toInt() and 255 == 216
                    )
                        "image/jpeg"
                    else "image/png"
                art = "data:$type;base64,${Base64.encode(bytes)}"
            }
        }
    }
    DisposableEffect(controller) {
        mediaHandlers { action, value -> mediaAction(controller, action, value) }
        onDispose {
            mediaHandlers(null)
            mediaMetadata("", "", "", "")
            mediaState("none", 0.0, 0.0)
        }
    }
    val artist = track?.displayArtist(controller.music.preferences.romanizedArtists).orEmpty()
    LaunchedEffect(track?.id, track?.title, artist, track?.album, art) {
        mediaMetadata(track?.title.orEmpty(), artist, track?.album.orEmpty(), art)
    }
    LaunchedEffect(track?.id, controller.playing, controller.position / 1000) {
        mediaState(
            if (track == null) "none" else if (controller.playing) "playing" else "paused",
            (track?.duration ?: 0).toDouble(),
            controller.position / 1000.0,
        )
    }
}
