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
)
