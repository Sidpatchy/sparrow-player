package com.sidpatchy.sparrow.player

import androidx.compose.runtime.Composable
import com.sidpatchy.sparrow.opensubsonic.Track
import kotlinx.coroutines.CancellationException

@Composable internal expect fun SystemMediaSession(controller: PlayerController)

internal suspend fun systemArtwork(controller: PlayerController, track: Track): ByteArray? {
    val id = track.coverArt ?: return null
    return try {
        controller.music.artwork(id)
            ?: if (!controller.offline) controller.client?.coverArt(id, 320) else null
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

internal fun mediaAction(c: PlayerController, action: String, value: Double = 0.0) {
    when (action) {
        "play" -> if (!c.playing) c.togglePlayback()
        "pause" -> if (c.playing) c.togglePlayback()
        "playpause" -> c.togglePlayback()
        "nexttrack" -> c.next()
        "previoustrack" -> c.previous()
        "seekto" -> c.seek((value * 1000).toLong())
        "seekrelative" -> c.seek(c.position + (value * 1000).toLong())
        "stop" -> c.stopFromSystem()
        "volume" -> c.changeVolume((value * 100).toInt().coerceIn(0, 100))
    }
}
