@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package com.sidpatchy.sparrow.player

import androidx.compose.runtime.*
import kotlin.io.encoding.Base64
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private val artworkToken = Regex("[a-f0-9-]{36}")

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
internal fun SystemMediaSession(controller: PlayerController) {
    val track = controller.current
    val cover = track?.coverArt
    val client = controller.client
    val offline = controller.offline
    val needsHttpArtwork = remember {
        val agent = window.navigator.userAgent
        "Firefox/" in agent && "Linux" in agent && "Android" !in agent
    }
    val canIssueArtwork = "sparrowMediaArtwork" in controller.capabilities
    var art by remember(client, cover, offline, canIssueArtwork) { mutableStateOf("") }
    LaunchedEffect(client, cover, offline, canIssueArtwork) {
        if (cover == null) return@LaunchedEffect
        if (needsHttpArtwork) {
            if (offline || client == null || !canIssueArtwork) return@LaunchedEffect
            // Firefox fetches this URL anonymously and saves its own local copy for MPRIS.
            var tried = false
            var issuedAt: TimeMark? = null
            snapshotFlow { controller.playing }.collect { playing ->
                if (tried && (!playing || issuedAt?.elapsedNow()?.let { it < 4.minutes } == true))
                    return@collect
                tried = true
                try {
                    val response = client.call("createSparrowMediaArtwork", listOf("id" to cover), write = true)
                    val token = response["mediaArtwork"]?.jsonObject?.get("token")?.jsonPrimitive?.content
                    if (token != null && artworkToken.matches(token)) {
                        art = "${client.baseUrl}/rest/media-artwork/$token"
                        issuedAt = TimeSource.Monotonic.markNow()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // System artwork is optional; playback can continue if requesting it fails.
                }
            }
        } else {
            systemArtwork(controller, track)?.let { bytes ->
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
