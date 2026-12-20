package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.Track
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import kotlinx.coroutines.CancellationException

internal suspend fun systemArtwork(controller: PlayerController, track: Track): ByteArray? {
    val id = track.coverArt ?: return null
    return systemArtwork(controller.music, controller.client, id, controller.offline)
}

internal suspend fun systemArtwork(
    music: OfflineMusic, client: OpenSubsonicClient?, id: String, offline: Boolean, size: Int = 320,
): ByteArray? {
    return try {
        music.artwork(id) ?: if (!offline) client?.coverArt(id, size) else null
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
