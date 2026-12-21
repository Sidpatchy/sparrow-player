package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import com.sidpatchy.sparrow.opensubsonic.Track

interface AudioEngine {
    val supportsOggOpus: Boolean get() = true
    val prefersCachedAudio: Boolean get() = false
    /** Requested stream encoding after the engine's own fallback, if known. */
    val activeStreamFormat: String?
        get() = null

    val outputDescription: String?
        get() = null

    suspend fun load(
        client: OpenSubsonicClient,
        track: Track,
        positionMs: Long,
        localSource: String? = null,
        format: String = "raw",
        bitrate: Int = 0,
    )

    suspend fun pause(paused: Boolean)

    suspend fun seek(positionMs: Long)

    suspend fun volume(value: Int)

    suspend fun state(): AudioState

    suspend fun stop()

    fun close()
}

data class AudioState(
    val positionMs: Long = 0,
    val paused: Boolean = true,
    val ended: Boolean = false,
    val buffering: Boolean = false,
    /** Contiguous playable time ahead of position, when the engine can measure it. */
    val bufferedAheadMs: Long? = null,
    /** The prepared entry that is now playing, including when adjacent entries share an ID. */
    val queueToken: Long? = null,
    val previousEndMs: Long? = null,
    /** The stream stopped before the track ended and needs reopening at positionMs. */
    val streamInterrupted: Boolean = false,
)

internal interface QueuedAudioEngine : AudioEngine {
    val supportsAdaptiveFades: Boolean get() = false

    /** Replace or remove only the upcoming item. Never restart the item already playing. */
    fun prepareNext(next: PreparedAudio?)

    fun releaseUnusedSource(path: String) = Unit
}

internal class PreparedAudio(
    val token: Long,
    val client: OpenSubsonicClient,
    val track: Track,
    val localSource: String?,
    val streamUrl: String?,
    val quality: DownloadQuality,
    val fadeMs: Long,
)
