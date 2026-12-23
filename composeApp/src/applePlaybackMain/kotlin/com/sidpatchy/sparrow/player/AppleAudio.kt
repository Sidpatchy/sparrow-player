@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.*
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import platform.AVFAudio.*
import platform.AVFoundation.*
import platform.CoreMedia.*
import platform.Foundation.*
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

internal class AppleAudio : QueuedAudioEngine {
    override val supportsOggOpus = false
    override val prefersCachedAudio = true
    override val supportsAdaptiveFades = true
    override val outputDescription = "Apple AVPlayer"
    override val activeStreamFormat: String?
        get() = current?.format?.takeIf { current?.local == false }

    private data class Source(
        val item: AVPlayerItem,
        val client: OpenSubsonicClient,
        val track: Track,
        val local: Boolean,
        val format: String,
        val bitrate: Int,
        val offset: Long,
        val token: Long?,
    ) {
        val seek = PendingSeek()
    }

    private class Fade(
        val player: AVQueuePlayer,
        val item: AVPlayerItem,
        var start: Double? = null,
        var prerollStarted: Boolean = false,
    )

    private var player = AVQueuePlayer()
    private var current: Source? = null
    private var following: Source? = null
    private var ended = false
    private var previousEndMs: Long? = null
    private var endObserver: Any? = null
    private var fadeObserver: Any? = null
    private var fade: Fade? = null

    private fun source(
        client: OpenSubsonicClient,
        track: Track,
        offset: Long,
        localSource: String?,
        streamUrl: String?,
        format: String,
        bitrate: Int,
        token: Long? = null,
    ): Source {
        val local = localSource != null
        val url = if (localSource != null) NSURL.fileURLWithPath(localSource) else
            requireNotNull(NSURL.URLWithString(requireNotNull(streamUrl)))
        // Extensionless cache files may contain transcoded MP3 even if the original is lossless.
        val mime = if (format == "mp3") "audio/mpeg" else track.contentType?.takeIf { it.startsWith("audio/") }
        val item = if (local && mime != null)
            AVPlayerItem(asset = AVURLAsset(uRL = url, options = mapOf(AVURLAssetOverrideMIMETypeKey to mime)))
        else AVPlayerItem(uRL = url)
        if (!local) item.preferredForwardBufferDuration = 30.0
        return Source(item, client, track, local, format, bitrate, offset, token)
    }

    override suspend fun load(
        client: OpenSubsonicClient,
        track: Track,
        positionMs: Long,
        localSource: String?,
        format: String,
        bitrate: Int,
    ) = loadSource(client, track, positionMs, localSource, format, bitrate, play = true)

    private suspend fun loadSource(
        client: OpenSubsonicClient, track: Track, positionMs: Long, localSource: String?,
        format: String, bitrate: Int, play: Boolean,
    ) {
        val session = AVAudioSession.sharedInstance()
        if (session.category != AVAudioSessionCategoryPlayback) {
            check(session.setCategory(AVAudioSessionCategoryPlayback, null)) { "Could not configure audio" }
        }
        if (play && player.timeControlStatus != AVPlayerTimeControlStatusPlaying) {
            check(session.setActive(true, null)) { "Could not activate audio" }
        }
        resetPlayer()
        if (endObserver == null) {
            endObserver = NSNotificationCenter.defaultCenter.addObserverForName(
                AVPlayerItemDidPlayToEndTimeNotification, null, NSOperationQueue.mainQueue,
            ) { notification ->
                val completed = notification?.`object` ?: return@addObserverForName
                if (completed == current?.item) {
                    if (fade?.start != null) finishFade()
                    else {
                        promoteQueuedItem()
                        if (completed == current?.item && following == null) ended = true
                    }
                }
            }
        }
        val offset = if (localSource == null && format != "raw") positionMs / 1000 * 1000 else 0
        val streamUrl = if (localSource == null) client.streamUrl(track.id, format, offset / 1000, bitrate) else null
        val loaded = source(client, track, offset, localSource, streamUrl, format, bitrate)
        current = loaded
        player.automaticallyWaitsToMinimizeStalling = !loaded.local
        player.insertItem(loaded.item, afterItem = null)
        if (positionMs > 0 && loaded.offset == 0L) seekPlayer(loaded, positionMs)
        if (play) player.play()
    }

    override fun prepareNext(next: PreparedAudio?) {
        promoteQueuedItem()
        clearFade()
        following?.item?.let { if (it in player.items()) player.removeItem(it) }
        following = null
        player.actionAtItemEnd = AVPlayerActionAtItemEndPause
        val playing = current ?: return
        if (next == null || player.currentItem != playing.item) return
        val queued = source(
            next.client, next.track, 0, next.localSource, next.streamUrl, next.quality.streamFormat,
            next.quality.streamBitrate, next.token,
        )
        player.insertItem(queued.item, afterItem = playing.item)
        player.actionAtItemEnd = AVPlayerActionAtItemEndAdvance
        following = queued
        if (next.fadeMs > 0 && !player.externalPlaybackActive) {
            fadeObserver = player.addPeriodicTimeObserverForInterval(
                CMTimeMake(20, 1000), queue = dispatch_get_main_queue(),
            ) { time -> updateFade(queued, next.fadeMs / 1000.0, CMTimeGetSeconds(time)) }
        }
    }

    private fun promoteQueuedItem() {
        val queued = following ?: return
        if (player.currentItem != queued.item) return
        clearFade()
        previousEndMs = endPosition(current)
        current = queued
        following = null
        ended = false
        player.automaticallyWaitsToMinimizeStalling = !queued.local
        player.actionAtItemEnd = AVPlayerActionAtItemEndPause
    }

    private fun endPosition(source: Source?): Long? {
        source ?: return null
        val seconds = CMTimeGetSeconds(source.item.duration)
        return if (seconds.isFinite()) source.offset + (seconds * 1_000).toLong() else null
    }

    private fun updateFade(queued: Source, duration: Double, position: Double) {
        val outgoing = current ?: return
        if (following != queued || player.currentItem != outgoing.item) return
        if (player.externalPlaybackActive) {
            cancelFade(outgoing, queued)
            return
        }
        val end = CMTimeGetSeconds(outgoing.item.duration)
        if (!end.isFinite() || !position.isFinite()) return
        val remaining = end - position
        if (remaining > duration + 6 || remaining <= 0) return
        val incoming = fade ?: run {
            if (remaining < duration * .8) return
            val item = AVPlayerItem(asset = queued.item.asset)
            item.preferredForwardBufferDuration = duration + 2
            val preview = AVQueuePlayer().apply {
                volume = 0f
                allowsExternalPlayback = false
                actionAtItemEnd = AVPlayerActionAtItemEndPause
                insertItem(item, afterItem = null)
            }
            Fade(preview, item).also { fade = it }
        }
        val start = incoming.start
        if (start == null) {
            if (!incoming.prerollStarted && incoming.player.status == AVPlayerStatusReadyToPlay) {
                incoming.prerollStarted = true
                incoming.player.prerollAtRate(1f) {}
            }
            val ready = incoming.item.status == AVPlayerItemStatusReadyToPlay &&
                (queued.local || bufferedAheadMs(incoming.item, 0.0) >= (duration + .5) * 1_000)
            if (remaining > duration || remaining < duration * .8 ||
                !ready || player.timeControlStatus != AVPlayerTimeControlStatusPlaying) return
            // Keep the native handoff available until the alternate player has buffered the overlap.
            player.actionAtItemEnd = AVPlayerActionAtItemEndPause
            player.removeItem(queued.item)
            incoming.start = position
            incoming.player.playImmediatelyAtRate(1f)
            return
        }
        if (incoming.item.status == AVPlayerItemStatusFailed ||
            (position - start > .25 && incoming.player.timeControlStatus != AVPlayerTimeControlStatusPlaying)
        ) {
            cancelFade(outgoing, queued)
            return
        }
        val incomingPosition = CMTimeGetSeconds(incoming.player.currentTime())
        if (!incomingPosition.isFinite()) return
        val overlap = minOf(position - start, incomingPosition)
        val mix = (overlap / (end - start)).coerceIn(0.0, 1.0).toFloat()
        // Complementary gains leave headroom even if the sources have correlated peaks.
        player.volume = 1f - mix
        incoming.player.volume = mix
    }

    private fun cancelFade(outgoing: Source, queued: Source) {
        val removed = fade?.start != null
        clearFade()
        if (removed) {
            player.insertItem(queued.item, afterItem = outgoing.item)
            player.actionAtItemEnd = AVPlayerActionAtItemEndAdvance
        }
    }

    private fun finishFade() {
        val incoming = fade ?: return
        val queued = following ?: return
        removeFadeObserver()
        player.pause()
        player.removeAllItems()
        player = incoming.player
        player.volume = 1f
        player.allowsExternalPlayback = true
        player.automaticallyWaitsToMinimizeStalling = !queued.local
        previousEndMs = endPosition(current)
        current = queued.copy(item = incoming.item)
        following = null
        fade = null
        ended = false
    }

    private fun removeFadeObserver() {
        fadeObserver?.let(player::removeTimeObserver)
        fadeObserver = null
    }

    private fun clearFade() {
        removeFadeObserver()
        fade?.player?.apply {
            pause()
            removeAllItems()
        }
        fade = null
        player.volume = 1f
    }

    private fun bufferedAheadMs(item: AVPlayerItem, seconds: Double): Long =
        item.loadedTimeRanges.mapNotNull { value ->
            (value as NSValue).CMTimeRangeValue.useContents {
                val from = CMTimeGetSeconds(start.readValue())
                val end = from + CMTimeGetSeconds(duration.readValue())
                if (seconds >= from && seconds <= end) ((end - seconds) * 1000).toLong() else null
            }
        }.maxOrNull() ?: 0L

    override suspend fun state(): AudioState {
        promoteQueuedItem()
        val item = current
        check(item?.item?.status != AVPlayerItemStatusFailed) { "AVPlayer could not play this track" }
        val seconds = CMTimeGetSeconds(player.currentTime())
        val state = AudioState(
            (item?.offset ?: 0) + if (seconds.isFinite()) (seconds * 1000).toLong() else 0,
            player.timeControlStatus == AVPlayerTimeControlStatusPaused,
            ended,
            player.timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate,
            item?.let { bufferedAheadMs(it.item, seconds) },
            item?.token,
            previousEndMs,
        )
        return item?.seek?.applyTo(state) ?: state
    }

    override suspend fun pause(paused: Boolean) {
        if (paused) player.pause() else player.play()
        fade?.takeIf { it.start != null }?.player?.let { if (paused) it.pause() else it.play() }
    }

    override suspend fun seek(positionMs: Long) {
        val item = current ?: return
        ended = false
        previousEndMs = null
        if (!item.local && item.format != "raw") {
            // A transcode needs a new stream. Restarting while paused must not issue Play.
            loadSource(item.client, item.track, positionMs, null, item.format, item.bitrate,
                play = player.timeControlStatus != AVPlayerTimeControlStatusPaused)
        } else seekPlayer(item, positionMs)
    }

    private fun seekPlayer(source: Source, positionMs: Long) {
        val complete = source.seek.begin(positionMs)
        // Always include the opening samples on restart. Keep AVPlayer's fast seeks elsewhere.
        val tolerance = (if (positionMs == 0L) kCMTimeZero else kCMTimePositiveInfinity).readValue()
        player.seekToTime(CMTimeMake(positionMs, 1000), toleranceBefore = tolerance, toleranceAfter = tolerance) {
            dispatch_async(dispatch_get_main_queue(), complete)
        }
    }

    // Hardware buttons and Control Center own the device volume. Fades only set relative gains.
    override suspend fun volume(value: Int) = Unit

    private fun resetPlayer() {
        clearFade()
        player.pause()
        player.removeAllItems()
        player.actionAtItemEnd = AVPlayerActionAtItemEndPause
        current = null
        following = null
        ended = false
    }

    override suspend fun stop() = close()

    override fun close() {
        resetPlayer()
        endObserver?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        endObserver = null
        AVAudioSession.sharedInstance().setActive(false, null)
    }
}
