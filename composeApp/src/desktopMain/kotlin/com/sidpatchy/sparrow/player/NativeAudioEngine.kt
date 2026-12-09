package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.*
import java.nio.IntBuffer
import java.nio.ShortBuffer
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import kotlinx.coroutines.*
import org.bytedeco.ffmpeg.global.avutil.*
import org.bytedeco.javacv.FFmpegFrameGrabber

/**
 * FFmpeg's decoder ships inside the application. PCM is sent to the Linux audio system via Java
 * Sound.
 */
class NativeAudioEngine : AudioEngine {
    @Volatile private var session: Session? = null
    @Volatile private var gain = .8f
    private var source: Pair<OpenSubsonicClient, Track>? = null
    private var localFile: String? = null
    private var streamFormat = "raw"
    private var streamBitrate = 0

    override val activeStreamFormat: String?
        get() = streamFormat.takeIf { session != null && localFile == null }

    override val outputDescription: String?
        get() =
            session?.line?.format?.let {
                "${it.sampleRate / 1000} kHz · ${it.sampleSizeInBits}-bit PCM · ${it.channels} channels"
            }

    private class Session(
        val decoder: FFmpegFrameGrabber,
        val line: SourceDataLine,
        val offset: Long,
    ) {
        val monitor = Object()
        @Volatile var paused = false
        @Volatile var ended = false
        @Volatile var stopping = false
        @Volatile var failed = false
        lateinit var worker: Thread
    }

    override suspend fun load(
        client: OpenSubsonicClient,
        track: Track,
        positionMs: Long,
        localSource: String?,
        format: String,
        bitrate: Int,
    ) {
        stop()
        source = client to track
        localFile = localSource
        streamFormat = format
        streamBitrate = bitrate
        val serverOffset = if (localSource == null && format != "raw") positionMs / 1000 else 0L
        val url = localSource ?: client.streamUrl(track.id, format, serverOffset, bitrate)
        withContext(Dispatchers.IO) {
            av_log_set_level(AV_LOG_QUIET)
            val decoder = FFmpegFrameGrabber(url)
            var line: SourceDataLine? = null
            try {
                decoder.setOption(
                    "protocol_whitelist",
                    if (localSource == null) "http,https,tcp,tls,crypto" else "file",
                )
                decoder.setOption("tls_verify", "1")
                decoder.setOption("rw_timeout", "10000000")
                if (localSource == null && client.credentials is Credentials.Bearer)
                    decoder.setOption(
                        "headers",
                        "Authorization: Bearer ${(client.credentials as Credentials.Bearer).token}\r\n",
                    )
                decoder.setSampleFormat(AV_SAMPLE_FMT_S32)
                decoder.setAudioChannels(2)
                decoder.start()
                var outputFormat =
                    AudioFormat(
                        decoder.sampleRate.toFloat(),
                        32,
                        decoder.audioChannels,
                        true,
                        false,
                    )
                if (
                    !AudioSystem.isLineSupported(
                        DataLine.Info(SourceDataLine::class.java, outputFormat)
                    )
                ) {
                    decoder.setSampleFormat(AV_SAMPLE_FMT_S16)
                    outputFormat =
                        AudioFormat(
                            decoder.sampleRate.toFloat(),
                            16,
                            decoder.audioChannels,
                            true,
                            false,
                        )
                }
                val seekMs = positionMs - serverOffset * 1000
                if (seekMs > 0 && serverOffset == 0L && (localSource != null || format == "raw"))
                    decoder.setAudioTimestamp(seekMs * 1000)
                line = AudioSystem.getSourceDataLine(outputFormat)
                if (localSource == null) {
                    // The decoder reads the network only while the output line has space.
                    // Keep two seconds of decoded audio available across short network gaps.
                    val bufferFrames = (outputFormat.frameRate * 2).toInt()
                    line.open(outputFormat, bufferFrames * outputFormat.frameSize)
                } else {
                    line.open(outputFormat)
                }
                val playing =
                    Session(
                        decoder,
                        line,
                        if (localSource == null && format != "raw") serverOffset * 1000
                        else positionMs,
                    )
                session = playing
                playing.line.start()
                playing.worker =
                    Thread.ofPlatform().name("sparrow-audio").daemon(true).start { pump(playing) }
            } catch (failure: Exception) {
                line?.close()
                runCatching { decoder.close() }
                throw IllegalStateException(
                    "Unable to open the audio stream or audio device",
                    failure,
                )
            }
        }
    }

    private fun pump(playing: Session) {
        try {
            val decoder = playing.decoder
            while (!playing.stopping) {
                synchronized(playing.monitor) {
                    while (playing.paused && !playing.stopping) playing.monitor.wait()
                }
                if (playing.stopping) break
                val frame = decoder.grabSamples() ?: break
                val pcm = pcm(frame.samples?.firstOrNull()) ?: continue
                var offset = 0
                while (offset < pcm.size && !playing.stopping) {
                    synchronized(playing.monitor) {
                        while (playing.paused && !playing.stopping) playing.monitor.wait()
                    }
                    if (playing.stopping) break
                    val written = playing.line.write(pcm, offset, pcm.size - offset)
                    if (written > 0) offset += written
                }
            }
            if (!playing.stopping) {
                playing.line.drain()
                playing.ended = true
            }
        } catch (_: Exception) {
            if (!playing.stopping) playing.failed = true
        } finally {
            runCatching { playing.decoder.close() }
        }
    }

    private fun pcm(samples: java.nio.Buffer?): ByteArray? {
        val volume = gain.toDouble()
        return when (samples) {
            is IntBuffer -> {
                val result = ByteArray(samples.remaining() * 4)
                val bytes = java.nio.ByteBuffer.wrap(result).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                while (samples.hasRemaining()) bytes.putInt((samples.get() * volume).toInt())
                result
            }
            is ShortBuffer -> {
                val result = ByteArray(samples.remaining() * 2)
                val bytes = java.nio.ByteBuffer.wrap(result).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                while (samples.hasRemaining()) bytes.putShort(
                    (samples.get() * volume).toInt().toShort()
                )
                result
            }
            else -> null
        }
    }

    override suspend fun pause(paused: Boolean) =
        withContext(Dispatchers.IO) {
            session?.let { playing ->
                synchronized(playing.monitor) {
                    playing.paused = paused
                    if (paused) playing.line.stop() else playing.line.start()
                    playing.monitor.notifyAll()
                }
            }
            Unit
        }

    override suspend fun seek(positionMs: Long) {
        val (client, track) = source ?: return
        val wasPaused = session?.paused == true
        load(client, track, positionMs, localFile, streamFormat, streamBitrate)
        if (wasPaused) pause(true)
    }

    override suspend fun volume(value: Int) {
        gain = value.coerceIn(0, 100) / 100f
    }

    override suspend fun state(): AudioState {
        val playing = session ?: return AudioState()
        check(!playing.failed) { "Audio decoding failed" }
        return AudioState(
            playing.offset + playing.line.microsecondPosition / 1000,
            playing.paused,
            playing.ended,
            buffering = !playing.paused && !playing.ended && !playing.line.isActive,
        )
    }

    override suspend fun stop() = withContext(Dispatchers.IO) { close() }

    override fun close() {
        val playing = session ?: return
        session = null
        playing.stopping = true
        synchronized(playing.monitor) { playing.monitor.notifyAll() }
        playing.line.stop()
        playing.line.flush()
        playing.line.close()
        playing.worker.interrupt()
    }
}
