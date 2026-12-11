package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.*
import kotlinx.browser.document
import kotlinx.coroutines.await
import org.w3c.dom.CanPlayTypeResult
import org.w3c.dom.EMPTY
import org.w3c.dom.HTMLAudioElement
import org.w3c.dom.url.URL

class BrowserAudioEngine : AudioEngine {
    private val audio =
        (document.createElement("audio") as HTMLAudioElement).apply { preload = "metadata" }
    override val supportsOggOpus = audio.canPlayType("audio/ogg; codecs=\"opus\"") != CanPlayTypeResult.EMPTY
    private var source: Pair<OpenSubsonicClient, Track>? = null
    private var transcoded = false
    private var offset = 0L
    private var localUrl: String? = null
    private var streamFormat = "raw"
    private var streamBitrate = 0
    internal var onMediaEvent: (String) -> Unit = {}

    init {
        for (event in listOf("playing", "waiting", "stalled", "error", "ended")) {
            audio.addEventListener(event, {
                if (source != null || localUrl != null) {
                    val position = audio.currentTime
                    val ahead = bufferedAheadMs()
                    val error = audio.error?.let { ", mediaError=${it.code}" }.orEmpty()
                    onMediaEvent("Browser audio $event: position=${offset + (position * 1000).toLong()} ms, " +
                        "bufferedAhead=$ahead ms, readyState=${audio.readyState}$error")
                }
            })
        }
    }

    override val activeStreamFormat: String?
        get() = streamFormat.takeIf { source != null && localUrl == null }

    private fun bufferedAheadMs(): Long {
        val position = audio.currentTime
        val ranges = audio.buffered
        val range = (0 until ranges.length).firstOrNull {
            position >= ranges.start(it) && position <= ranges.end(it)
        }
        return range?.let { ((ranges.end(it) - position) * 1000).toLong() } ?: 0L
    }

    private suspend fun open(
        client: OpenSubsonicClient,
        track: Track,
        positionMs: Long,
        format: String,
    ) {
        offset = if (format == "raw") 0 else positionMs / 1000 * 1000
        audio.src = client.streamUrl(track.id, format, offset / 1000, streamBitrate)
        audio.load()
        if (format == "raw" && positionMs > 0) audio.currentTime = positionMs / 1000.0
        audio.play().await()
    }

    override suspend fun load(
        client: OpenSubsonicClient,
        track: Track,
        positionMs: Long,
        localSource: String?,
        format: String,
        bitrate: Int,
    ) {
        close()
        if (localSource != null) {
            localUrl = localSource
            offset = 0
            transcoded = false
            audio.src = localSource
            audio.load()
            audio.currentTime = positionMs / 1000.0
            audio.play().await()
            return
        }
        require(client.credentials !is Credentials.Bearer) {
            "Use an API key or app password for browser playback"
        }
        source = client to track
        streamFormat = format
        streamBitrate = bitrate
        transcoded = format != "raw"
        try {
            open(client, track, positionMs, streamFormat)
        } catch (failure: Exception) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            onMediaEvent("Browser audio: switching to MP3 fallback, mediaError=${audio.error?.code ?: 0}")
            transcoded = true
            streamFormat = "mp3"
            open(client, track, positionMs, streamFormat)
        }
    }

    override suspend fun pause(paused: Boolean) {
        if (paused) audio.pause() else audio.play().await()
    }

    override suspend fun seek(positionMs: Long) {
        if (!transcoded) audio.currentTime = positionMs / 1000.0
        else {
            val (client, track) = source ?: return
            val paused = audio.paused
            open(client, track, positionMs, streamFormat)
            if (paused) audio.pause()
        }
    }

    override suspend fun volume(value: Int) {
        audio.volume = value.coerceIn(0, 100) / 100.0
    }

    override suspend fun state(): AudioState {
        check(audio.error == null) { "Browser audio failed" }
        return AudioState(
            offset + (audio.currentTime * 1000).toLong(),
            audio.paused,
            audio.ended,
            buffering = audio.seeking || audio.readyState < 3,
            bufferedAheadMs = bufferedAheadMs(),
        )
    }

    override suspend fun stop() {
        close()
    }

    override fun close() {
        audio.pause()
        audio.removeAttribute("src")
        audio.load()
        source = null
        localUrl?.let { URL.revokeObjectURL(it) }
        localUrl = null
    }
}
