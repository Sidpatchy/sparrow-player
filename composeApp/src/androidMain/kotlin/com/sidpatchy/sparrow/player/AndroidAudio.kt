package com.sidpatchy.sparrow.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.*
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.sidpatchy.sparrow.opensubsonic.*
import java.io.File

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class AndroidAudio(private val context: Context) : QueuedAudioEngine {
    private var previousEndMs: Long? = null
    private val handler = Handler(Looper.getMainLooper())
    private var gain = 1f
    private var pendingFade: Fade? = null
    private val updateFade = Runnable { updateFade() }
    internal var onPlayerChanged: ((ExoPlayer) -> Unit)? = null
    var player: ExoPlayer = createPlayer(handleFocus = true)
        private set

    private class Fade(
        val next: PreparedAudio,
        val uri: Uri,
        var incoming: ExoPlayer? = null,
        var fromPosition: Long? = null,
    )

    private fun createPlayer(handleFocus: Boolean): ExoPlayer =
        ExoPlayer.Builder(context).build().apply {
            setAudioAttributes(AudioAttributes.DEFAULT, handleFocus)
            setHandleAudioBecomingNoisy(handleFocus)
            addListener(object : Player.Listener {
                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    if (this@apply == player && reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
                        previousEndMs = oldPosition.positionMs
                }
            })
        }
    override val outputDescription = "Android Media3"
    override val supportsAdaptiveFades = true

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
        clearFade()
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
        settleFade()
        clearFade()
        if (player.mediaItemCount == 0) return
        // Keep just the playing item and its successor. Sparrow still owns queue navigation.
        val current = player.currentMediaItemIndex
        if (current + 1 < player.mediaItemCount) player.removeMediaItems(current + 1, player.mediaItemCount)
        if (current > 0) player.removeMediaItems(0, current)
        if (next != null) {
            val uri = next.localSource?.let { Uri.fromFile(File(it)) }
                ?: Uri.parse(requireNotNull(next.streamUrl))
            player.addMediaSource(mediaSource(next.client, next.track, uri, next.token))
            if (next.fadeMs > 0) {
                pendingFade = Fade(next, uri)
                handler.post(updateFade)
            }
        }
    }

    private fun updateFade() {
        settleFade()
        val fade = pendingFade ?: return
        val outgoing = player
        val end = outgoing.duration
        val position = outgoing.currentPosition
        val remaining = end - position
        val length = fade.next.fadeMs
        if (end > 0 && remaining in 1..length + 6_000 && outgoing.isPlaying) {
            val incoming = fade.incoming ?: createPlayer(handleFocus = false).apply {
                volume = 0f
                setMediaSource(mediaSource(fade.next.client, fade.next.track, fade.uri, fade.next.token))
                prepare()
                fade.incoming = this
            }
            val start = fade.fromPosition
            if (start == null) {
                if (remaining in length * 8 / 10..length &&
                    incoming.playbackState == Player.STATE_READY &&
                    (fade.next.localSource != null || incoming.totalBufferedDuration >= length + 500)
                ) {
                    // Keep the native playlist handoff until the alternate decoder is ready.
                    outgoing.removeMediaItem(outgoing.currentMediaItemIndex + 1)
                    fade.fromPosition = position
                    incoming.play()
                }
            } else if (!incoming.playWhenReady) {
                incoming.play()
            } else if (incoming.playerError != null ||
                !incoming.isPlaying && position - start > 250
            ) {
                clearFade()
                outgoing.addMediaSource(mediaSource(fade.next.client, fade.next.track, fade.uri, fade.next.token))
                return
            } else {
                val elapsed = minOf(position - start, incoming.currentPosition)
                val progress = (elapsed.toFloat() / (end - start)).coerceIn(0f, 1f)
                outgoing.volume = gain * (1f - progress)
                incoming.volume = gain * progress
            }
        }
        if (!outgoing.isPlaying) fade.incoming?.pause()
        handler.postDelayed(updateFade, if (fade.fromPosition != null || remaining in 1..length) 20 else 200)
    }

    private fun settleFade() {
        val fade = pendingFade ?: return
        val outgoing = player
        if (outgoing.currentMediaItem?.localConfiguration?.tag == fade.next.token) {
            clearFade()
            return
        }
        if (outgoing.playbackState != Player.STATE_ENDED) return
        val incoming = fade.incoming
        if (fade.fromPosition == null || incoming == null || incoming.playerError != null) {
            clearFade()
            return
        }
        handler.removeCallbacks(updateFade)
        pendingFade = null
        previousEndMs = outgoing.currentPosition
        player = incoming
        incoming.volume = gain
        incoming.setAudioAttributes(AudioAttributes.DEFAULT, true)
        incoming.setHandleAudioBecomingNoisy(true)
        onPlayerChanged?.invoke(incoming)
        outgoing.release()
    }

    private fun clearFade() {
        handler.removeCallbacks(updateFade)
        pendingFade?.incoming?.release()
        pendingFade = null
        player.volume = gain
    }

    override suspend fun state(): AudioState {
        settleFade()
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
        pendingFade?.takeIf { it.fromPosition != null }?.incoming?.playWhenReady = !paused
    }

    override suspend fun seek(positionMs: Long) = player.seekTo(positionMs)

    override suspend fun volume(value: Int) {
        gain = value.coerceIn(0, 100) / 100f
        if (pendingFade?.fromPosition == null) player.volume = gain
    }

    override suspend fun stop() {
        clearFade()
        player.stop()
        player.clearMediaItems()
    }

    override fun close() {
        clearFade()
        player.release()
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private lateinit var session: MediaSession

    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply {
            setSmallIcon(R.drawable.ic_sparrow_small)
        })
        val app = application as SparrowApplication
        // Sparrow owns transport commands even while Media3 prebuffers the next source.
        fun transport(player: Player) =
            object : ForwardingPlayer(player) {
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
        session = MediaSession.Builder(this, transport(app.audio.player)).build()
        app.audio.onPlayerChanged = { session.setPlayer(transport(it)) }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        (application as SparrowApplication).audio.onPlayerChanged = null
        session.release()
        super.onDestroy()
    }
}
