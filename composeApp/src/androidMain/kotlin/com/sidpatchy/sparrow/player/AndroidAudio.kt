package com.sidpatchy.sparrow.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.media3.common.*
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.sidpatchy.sparrow.opensubsonic.*
import java.io.File

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class AndroidAudio(private val context: Context) : QueuedAudioEngine {
    private var previousEndMs: Long? = null
    val player =
        ExoPlayer.Builder(context).build().apply {
            setAudioAttributes(AudioAttributes.DEFAULT, true)
            setHandleAudioBecomingNoisy(true)
            addListener(object : Player.Listener {
                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
                        previousEndMs = oldPosition.positionMs
                }
            })
        }
    override val outputDescription = "Android Media3"

    override suspend fun load(
        client: OpenSubsonicClient,
        track: Track,
        positionMs: Long,
        localSource: String?,
        format: String,
        bitrate: Int,
    ) {
        val uri = if (localSource != null) Uri.fromFile(File(localSource))
            else Uri.parse(client.streamUrl(track.id, format, maxBitRate = bitrate))
        val source = mediaSource(client, track, uri)
        previousEndMs = null
        context.startService(Intent(context, PlaybackService::class.java))
        player.setMediaSource(source, positionMs)
        player.prepare()
        player.play()
    }

    private fun mediaSource(
        client: OpenSubsonicClient,
        track: Track,
        uri: Uri,
        token: Long? = null,
    ): MediaSource {
        val transport = DefaultHttpDataSource.Factory()
        (client.credentials as? Credentials.Bearer)?.let {
            transport.setDefaultRequestProperties(mapOf("Authorization" to "Bearer ${it.token}"))
        }
        val metadata =
            MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artist)
                .setAlbumTitle(track.album)
                .build()
        val item =
            MediaItem.Builder().setMediaId(track.id).setUri(uri).setMediaMetadata(metadata).setTag(token).build()
        return DefaultMediaSourceFactory(DefaultDataSource.Factory(context, transport)).createMediaSource(item)
    }

    override fun prepareNext(next: PreparedAudio?) {
        if (player.mediaItemCount == 0) return
        // Keep just the playing item and its successor. Sparrow still owns queue navigation.
        val current = player.currentMediaItemIndex
        if (current + 1 < player.mediaItemCount) player.removeMediaItems(current + 1, player.mediaItemCount)
        if (current > 0) player.removeMediaItems(0, current)
        if (next != null) {
            val uri = next.localSource?.let { Uri.fromFile(File(it)) }
                ?: Uri.parse(requireNotNull(next.streamUrl))
            player.addMediaSource(mediaSource(next.client, next.track, uri, next.token))
        }
    }

    override suspend fun state(): AudioState {
        check(player.playerError == null) { "Android could not play this track" }
        return AudioState(
            player.currentPosition,
            !player.playWhenReady ||
                player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE,
            player.playbackState == Player.STATE_ENDED,
            player.playbackState == Player.STATE_BUFFERING,
            player.totalBufferedDuration.coerceAtLeast(0),
            player.currentMediaItem?.localConfiguration?.tag as? Long,
            previousEndMs,
        )
    }

    override suspend fun pause(paused: Boolean) {
        player.playWhenReady = !paused
    }

    override suspend fun seek(positionMs: Long) = player.seekTo(positionMs)

    override suspend fun volume(value: Int) {
        player.volume = value / 100f
    }

    override suspend fun stop() {
        player.stop()
        player.clearMediaItems()
    }

    override fun close() = player.release()
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private lateinit var session: MediaSession

    override fun onCreate() {
        super.onCreate()
        val app = application as SparrowApplication
        // Sparrow owns transport commands even while Media3 prebuffers the next source.
        val transport =
            object : ForwardingPlayer(app.audio.player) {
                override fun getAvailableCommands(): Player.Commands =
                    super.getAvailableCommands()
                        .buildUpon()
                        .add(Player.COMMAND_SEEK_TO_NEXT)
                        .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                        .build()

                override fun isCommandAvailable(command: Int) = availableCommands.contains(command)

                override fun play() = mediaAction(app.controller, "play")

                override fun pause() = mediaAction(app.controller, "pause")

                override fun setPlayWhenReady(playWhenReady: Boolean) {
                    if (playWhenReady) play() else pause()
                }

                override fun stop() { app.controller.stopFromSystem() }

                override fun seekTo(positionMs: Long) { app.controller.seek(positionMs) }

                override fun seekToNext() {
                    app.controller.next()
                }

                override fun seekToPrevious() {
                    app.controller.previous()
                }
            }
        session = MediaSession.Builder(this, transport).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        session.release()
        super.onDestroy()
    }
}
