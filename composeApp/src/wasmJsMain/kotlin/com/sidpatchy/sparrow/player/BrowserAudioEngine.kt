@file:OptIn(ExperimentalWasmJsInterop::class)

package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.*
import kotlin.js.Promise
import kotlinx.browser.document
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.await
import org.w3c.dom.CanPlayTypeResult
import org.w3c.dom.EMPTY
import org.w3c.dom.HTMLAudioElement
import org.w3c.dom.url.URL

private external interface BrowserAudioSample : JsAny {
    val position: Double
    val buffered: Double
    val previousEnd: Double
    val token: Double
    val paused: Boolean
    val ended: Boolean
    val waiting: Boolean
    val error: Int
    val ready: Int
}

private external interface BrowserAudioTimeline : JsAny {
    fun open(url: String, streamUrl: String, position: Double, streamOffset: Double, seekElement: Boolean, duration: Int): Promise<JsAny?>
    fun prepare(url: String?, token: Double, fade: Double, duration: Int): Promise<JsAny?>
    fun pause(paused: Boolean): Promise<JsAny?>
    fun seek(seconds: Double, allowElement: Boolean): Boolean
    fun setVolume(value: Double)
    fun sample(): BrowserAudioSample
    fun clear()
}

@JsFun("(event) => new SparrowAudioTimeline(event)")
private external fun browserAudioTimeline(event: (String) -> Unit): BrowserAudioTimeline

internal class BrowserAudioEngine : QueuedAudioEngine {
    private class Input(
        val client: OpenSubsonicClient,
        val track: Track,
        val local: String?,
        val format: String,
        val bitrate: Int,
        val token: Long? = null,
    ) {
        val seekInElement get() = local != null || format == "raw"
    }

    private var current: Input? = null
    private var following: Input? = null
    private val timeline = browserAudioTimeline(::onEvent)
    override val supportsOggOpus =
        (document.createElement("audio") as HTMLAudioElement).canPlayType("audio/ogg; codecs=\"opus\"") != CanPlayTypeResult.EMPTY
    override val supportsAdaptiveFades = true
    override val activeStreamFormat: String? get() = current?.takeIf { it.local == null }?.format
    internal var onMediaEvent: (String) -> Unit = {}

    private fun onEvent(event: String) {
        if (current == null) return
        val sample = timeline.sample()
        val error = if (sample.error > 0) ", mediaError=${sample.error}" else ""
        onMediaEvent("Browser audio $event: position=${(sample.position * 1000).toLong()} ms, " +
            "bufferedAhead=${(sample.buffered * 1000).toLong()} ms, readyState=${sample.ready}$error")
    }

    private suspend fun open(input: Input, positionMs: Long) {
        val offset = if (input.seekInElement) 0L else positionMs / 1000
        val url = input.local ?: input.client.streamUrl(input.track.id, input.format, maxBitRate = input.bitrate)
        val fallback = if (offset == 0L) url else
            input.client.streamUrl(input.track.id, input.format, offset, input.bitrate)
        current = input
        timeline.open(url, fallback, positionMs / 1_000.0, offset.toDouble(), input.seekInElement, input.track.duration).await()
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
        require(localSource != null || client.credentials !is Credentials.Bearer) {
            "Use an API key or app password for browser playback"
        }
        try {
            open(Input(client, track, localSource, format, bitrate), positionMs)
        } catch (failure: Exception) {
            if (failure is CancellationException || localSource != null || format == "mp3") throw failure
            onMediaEvent("Browser audio: switching to MP3 fallback, mediaError=${timeline.sample().error}")
            open(Input(client, track, null, "mp3", bitrate), positionMs)
        }
    }

    override fun prepareNext(next: PreparedAudio?) {
        adopt(timeline.sample())
        val old = following
        following = next?.let { Input(it.client, it.track, it.localSource, it.quality.streamFormat, it.quality.streamBitrate, it.token) }
        timeline.prepare(next?.let { it.localSource ?: it.streamUrl }, next?.token?.toDouble() ?: 0.0,
            (next?.fadeMs ?: 0L) / 1_000.0, next?.track?.duration ?: 0)
        old?.local?.takeUnless { it == following?.local }?.let(URL::revokeObjectURL)
    }

    override fun releaseUnusedSource(path: String) = URL.revokeObjectURL(path)

    private fun adopt(sample: BrowserAudioSample) {
        val next = following ?: return
        if (sample.token.toLong() != next.token) return
        current?.local?.let(URL::revokeObjectURL)
        current = next
        following = null
    }

    override suspend fun pause(paused: Boolean) {
        timeline.pause(paused).await()
    }

    override suspend fun seek(positionMs: Long) {
        val input = current ?: return
        if (!timeline.seek(positionMs / 1_000.0, input.seekInElement)) {
            val paused = timeline.sample().paused
            open(input, positionMs)
            if (paused) pause(true)
        }
    }

    override suspend fun volume(value: Int) {
        timeline.setVolume(value.coerceIn(0, 100) / 100.0)
    }

    override suspend fun state(): AudioState {
        val sample = timeline.sample()
        adopt(sample)
        check(sample.error == 0) { "Browser audio failed" }
        return AudioState(
            (sample.position * 1_000).toLong(), sample.paused, sample.ended, sample.waiting,
            (sample.buffered * 1_000).toLong(), sample.token.toLong().takeIf { it != 0L },
            (sample.previousEnd * 1_000).toLong().takeIf { it > 0 },
        )
    }

    override suspend fun stop() = close()

    override fun close() {
        timeline.clear()
        current?.local?.let(URL::revokeObjectURL)
        following?.local?.let(URL::revokeObjectURL)
        current = null
        following = null
    }
}
