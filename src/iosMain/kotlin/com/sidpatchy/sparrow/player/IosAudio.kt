@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.*
import platform.AVFAudio.*
import platform.AVFoundation.*
import platform.CoreMedia.*
import platform.Foundation.*

internal class IosAudio : AudioEngine {
    private val player = AVPlayer()
    override val supportsOggOpus = false
    private var ended = false
    private var observer: Any? = null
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
        clearItem()
        val session = AVAudioSession.sharedInstance()
        check(
            session.setCategory(AVAudioSessionCategoryPlayback, null) &&
                session.setActive(true, null)
        ) {
            "Could not activate iOS audio"
        }
        // AVPlayer cannot decode Sparrow's Ogg Opus streams.
        val requested =
            if (
                format == "opus" ||
                    format == "raw" && track.suffix?.lowercase() in setOf("ogg", "opus")
            )
                "mp3"
            else format
        val url =
            if (localSource != null) NSURL.fileURLWithPath(localSource)
            else
                requireNotNull(
                    NSURL.URLWithString(client.streamUrl(track.id, requested, maxBitRate = bitrate))
                )
        // All player sign-in paths (including Authentik device sign-in) issue Subsonic URLs.
        val item = AVPlayerItem(uRL = url)
        activeStreamFormat = if (localSource == null) requested else null
        observer =
            NSNotificationCenter.defaultCenter.addObserverForName(
                AVPlayerItemDidPlayToEndTimeNotification,
                item,
                NSOperationQueue.mainQueue,
            ) {
                if (player.currentItem == item) ended = true
            }
        player.replaceCurrentItemWithPlayerItem(item)
        if (positionMs > 0) seek(positionMs)
        player.play()
    }

    override suspend fun state(): AudioState {
        check(player.currentItem?.status != AVPlayerItemStatusFailed) {
            "iOS could not play this track"
        }
        val seconds = CMTimeGetSeconds(player.currentTime())
        return AudioState(
            if (seconds.isFinite()) (seconds * 1000).toLong() else 0,
            player.timeControlStatus == AVPlayerTimeControlStatusPaused,
            ended,
            player.timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate,
        )
    }

    override suspend fun pause(paused: Boolean) {
        if (paused) player.pause() else player.play()
    }

    override suspend fun seek(positionMs: Long) {
        ended = false
        player.seekToTime(CMTimeMake(positionMs, 1000))
    }

    // AVPlayer stays at unity gain. The hardware buttons and Control Center own volume on iOS.
    override suspend fun volume(value: Int) = Unit

    private fun clearItem() {
        observer?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        observer = null
        ended = false
        player.pause()
        player.replaceCurrentItemWithPlayerItem(null)
    }

    override suspend fun stop() = close()

    override fun close() {
        clearItem()
        AVAudioSession.sharedInstance().setActive(false, null)
    }
}
