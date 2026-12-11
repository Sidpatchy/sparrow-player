@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.*
import kotlinx.cinterop.useContents
import kotlinx.cinterop.readValue
import platform.AVFAudio.*
import platform.AVFoundation.*
import platform.CoreMedia.*
import platform.Foundation.*

internal class IosAudio : AudioEngine {
    private val player = AVPlayer()
    override val supportsOggOpus = false
    override val prefersCachedAudio = true
    private var ended = false
    private var observer: Any? = null
    private var streamOffset = 0L
    private var stream: Pair<OpenSubsonicClient, Track>? = null
    private var streamBitrate = 0
    override var activeStreamFormat: String? = null
        private set

    override val outputDescription = "Apple AVPlayer"

    override suspend fun load(
        client: OpenSubsonicClient,
        track: Track,
        positionMs: Long,
        localSource: String?,
        format: String,
        bitrate: Int,
    ) {
        val session = AVAudioSession.sharedInstance()
        if (session.category != AVAudioSessionCategoryPlayback) {
            check(session.setCategory(AVAudioSessionCategoryPlayback, null)) { "Could not configure iOS audio" }
        }
        if (player.timeControlStatus != AVPlayerTimeControlStatusPlaying) {
            check(session.setActive(true, null)) { "Could not activate iOS audio" }
        }
        streamOffset = if (localSource == null && format != "raw") positionMs / 1000 * 1000 else 0
        stream = if (localSource == null && format != "raw") client to track else null
        streamBitrate = bitrate
        val url =
            if (localSource != null) NSURL.fileURLWithPath(localSource)
            else
                requireNotNull(
                    NSURL.URLWithString(client.streamUrl(track.id, format, streamOffset / 1000, bitrate))
                )
        // Existing downloads use extensionless hashed filenames. Identify the bytes on disk,
        // which may be MP3 even when the album and the streaming preference are lossless.
        val mime = if (format == "mp3") "audio/mpeg" else track.contentType?.takeIf { it.startsWith("audio/") }
        val item = if (localSource != null && mime != null)
            AVPlayerItem(asset = AVURLAsset(uRL = url, options = mapOf(AVURLAssetOverrideMIMETypeKey to mime)))
        else AVPlayerItem(uRL = url)
        if (localSource == null) item.preferredForwardBufferDuration = 30.0
        removeEndObserver()
        activeStreamFormat = if (localSource == null) format else null
        observer =
            NSNotificationCenter.defaultCenter.addObserverForName(
                AVPlayerItemDidPlayToEndTimeNotification,
                item,
                NSOperationQueue.mainQueue,
            ) {
                if (player.currentItem == item) ended = true
            }
        player.automaticallyWaitsToMinimizeStalling = localSource == null
        player.replaceCurrentItemWithPlayerItem(item)
        if (positionMs > 0 && streamOffset == 0L) {
            player.seekToTime(CMTimeMake(positionMs, 1000))
        }
        player.play()
    }

    override suspend fun state(): AudioState {
        check(player.currentItem?.status != AVPlayerItemStatusFailed) {
            "iOS could not play this track"
        }
        val seconds = CMTimeGetSeconds(player.currentTime())
        val bufferedAhead = player.currentItem?.loadedTimeRanges?.mapNotNull { value ->
            val range = (value as NSValue).CMTimeRangeValue
            range.useContents {
                val from = CMTimeGetSeconds(start.readValue())
                val end = from + CMTimeGetSeconds(duration.readValue())
                if (seconds >= from && seconds <= end) ((end - seconds) * 1000).toLong() else null
            }
        }?.maxOrNull() ?: 0L
        return AudioState(
            streamOffset + if (seconds.isFinite()) (seconds * 1000).toLong() else 0,
            player.timeControlStatus == AVPlayerTimeControlStatusPaused,
            ended,
            player.timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate,
            bufferedAhead,
        )
    }

    override suspend fun pause(paused: Boolean) {
        if (paused) player.pause() else player.play()
    }

    override suspend fun seek(positionMs: Long) {
        ended = false
        val currentStream = stream
        if (currentStream != null) {
            val paused = player.timeControlStatus == AVPlayerTimeControlStatusPaused
            load(currentStream.first, currentStream.second, positionMs, null,
                requireNotNull(activeStreamFormat), streamBitrate)
            if (paused) player.pause()
        } else player.seekToTime(CMTimeMake(positionMs, 1000))
    }

    // AVPlayer stays at unity gain. The hardware buttons and Control Center own volume on iOS.
    override suspend fun volume(value: Int) = Unit

    private fun removeEndObserver() {
        observer?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        observer = null
        ended = false
    }

    override suspend fun stop() = close()

    override fun close() {
        removeEndObserver()
        player.pause()
        player.replaceCurrentItemWithPlayerItem(null)
        stream = null
        streamOffset = 0
        AVAudioSession.sharedInstance().setActive(false, null)
    }
}
