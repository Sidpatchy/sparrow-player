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
    override val prefersCachedAudio = true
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
        val session = AVAudioSession.sharedInstance()
        if (session.category != AVAudioSessionCategoryPlayback) {
            check(session.setCategory(AVAudioSessionCategoryPlayback, null)) { "Could not configure iOS audio" }
        }
        if (player.timeControlStatus != AVPlayerTimeControlStatusPlaying) {
            check(session.setActive(true, null)) { "Could not activate iOS audio" }
        }
        val url =
            if (localSource != null) NSURL.fileURLWithPath(localSource)
            else
                requireNotNull(
                    NSURL.URLWithString(client.streamUrl(track.id, format, maxBitRate = bitrate))
                )
        // Existing downloads use extensionless hashed filenames. Identify the bytes on disk,
        // which may be MP3 even when the album and the streaming preference are lossless.
        val mime = if (format == "mp3") "audio/mpeg" else track.contentType?.takeIf { it.startsWith("audio/") }
        val item = if (localSource != null && mime != null)
            AVPlayerItem(asset = AVURLAsset(uRL = url, options = mapOf(AVURLAssetOverrideMIMETypeKey to mime)))
        else AVPlayerItem(uRL = url)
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
        AVAudioSession.sharedInstance().setActive(false, null)
    }
}
