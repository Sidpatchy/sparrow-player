package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.*
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import java.nio.ShortBuffer
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import kotlinx.coroutines.*
import org.bytedeco.ffmpeg.global.avutil.*
import org.bytedeco.javacv.FFmpegFrameGrabber

/** Decode neighboring files onto the same PCM line, so there is no device restart at a boundary. */
internal class NativeAudioEngine : QueuedAudioEngine {
    init {
        val resources = System.getProperty("compose.application.resources.dir")
        if (macDesktop && resources != null && File(resources, "libjniavformat.dylib").isFile) {
            // TestFlight can load the signed dylibs in the bundle directly.
            System.setProperty("java.library.path", resources + File.pathSeparator + System.getProperty("java.library.path"))
            System.setProperty("org.bytedeco.javacpp.pathsFirst", "true")
            System.setProperty("org.bytedeco.javacpp.cacheLibraries", "false")
            System.setProperty("org.bytedeco.javacpp.canCreateSymbolicLink", "false")
        }
        // Initialize the decoder and PCM conversion while the catalog opens. Decoding
        // one silent frame avoids loading the JNI wrappers on the first Play gesture.
        kotlin.concurrent.thread(isDaemon = true, name = "Sparrow decoder warmup") {
            runCatching {
                FFmpegFrameGrabber.tryLoad()
                AudioSystem.getMixerInfo()
                av_log_set_level(AV_LOG_QUIET)
                FFmpegFrameGrabber(ByteArrayInputStream(ByteArray(4096)), 0).use { decoder ->
                    decoder.format = "s16le"
                    decoder.sampleRate = 44100
                    decoder.audioChannels = 2
                    decoder.sampleFormat = AV_SAMPLE_FMT_S32
                    decoder.start()
                    decoder.grabSamples()
                }
            }
        }
    }

    private data class Input(
        val client: OpenSubsonicClient,
        val track: Track,
        val local: String?,
        val url: String,
        val format: String,
        val bitrate: Int,
        val offset: Long,
        val token: Long? = null,
    )

    private data class Segment(val input: Input, val firstFrame: Long, val previousEndMs: Long? = null)
    private class Prepared(val request: PreparedAudio, val input: Input, val decoder: FFmpegFrameGrabber, val head: PcmBuffer)

    private class Session(val line: SourceDataLine, input: Input) {
        val monitor = Object()
        val sampleRate = line.format.sampleRate.toLong()
        val frameSize = line.format.frameSize
        @Volatile var segment = Segment(input, 0)
        @Volatile var paused = false
        @Volatile var ended = false
        @Volatile var interruptedAt: Long? = null
        @Volatile var stopping = false
        @Volatile var failed = false
        @Volatile var next: PreparedAudio? = null
        var prepared: Prepared? = null
        var preparation: Job? = null
        var writtenFrames = 0L
        lateinit var worker: Thread

        fun bytesFor(ms: Long) = (ms * sampleRate / 1_000 * frameSize).toInt()
        fun msFor(frames: Long) = frames * 1_000 / sampleRate
        fun position(segment: Segment, frame: Long) =
            segment.input.offset + msFor((frame - segment.firstFrame).coerceAtLeast(0))
    }

    @Volatile private var session: Session? = null
    @Volatile private var gain = .8f
    override val supportsAdaptiveFades = true
    override val activeStreamFormat: String?
        get() = session?.segment?.input?.let { it.format.takeIf { _ -> it.local == null } }
    override val outputDescription: String?
        get() = session?.line?.format?.let {
            "${it.sampleRate / 1000} kHz · ${it.sampleSizeInBits}-bit PCM · ${it.channels} channels"
        }

    override suspend fun load(
        client: OpenSubsonicClient,
        track: Track,
        positionMs: Long,
        localSource: String?,
        format: String,
        bitrate: Int,
    ) = start(client, track, positionMs, localSource, format, bitrate, paused = false)

    private suspend fun start(
        client: OpenSubsonicClient,
        track: Track,
        positionMs: Long,
        localSource: String?,
        format: String,
        bitrate: Int,
        paused: Boolean,
    ) {
        stop()
        val transcoded = localSource == null && format != "raw"
        val seconds = if (transcoded) positionMs / 1_000 else 0L
        val url = localSource ?: client.streamUrl(track.id, format, seconds, bitrate)
        val input = Input(client, track, localSource, url, format, bitrate, positionMs)
        withContext(Dispatchers.IO) {
            val decoder = openDecoder(input)
            var line: SourceDataLine? = null
            try {
                var output = AudioFormat(decoder.sampleRate.toFloat(), 32, 2, true, false)
                if (!AudioSystem.isLineSupported(DataLine.Info(SourceDataLine::class.java, output))) {
                    decoder.setSampleFormat(AV_SAMPLE_FMT_S16)
                    output = AudioFormat(output.sampleRate, 16, output.channels, true, false)
                }
                // The server seeks in whole seconds; FFmpeg seeks to codec frames.
                // Align the first audible sample to the millisecond used by the lyric clock.
                val startUs = if (transcoded) seconds * 1_000_000 else seekStartUs(decoder, positionMs)
                val trimFrames = ((positionMs * 1_000 - startUs).coerceAtLeast(0) * decoder.sampleRate + 500_000) / 1_000_000
                line = AudioSystem.getSourceDataLine(output)
                if (localSource == null) line.open(output, (output.frameRate * 2).toInt() * output.frameSize)
                else line.open(output)
                if (!paused) line.start()
                val playing = Session(line, input.copy(offset = maxOf(positionMs, startUs / 1_000)))
                playing.paused = paused
                session = playing
                playing.worker = Thread.ofPlatform().name("sparrow-audio").daemon(true).unstarted {
                    pump(playing, decoder, trimFrames)
                }
                playing.worker.start()
            } catch (failure: Exception) {
                line?.close()
                runCatching { decoder.close() }
                throw IllegalStateException("Unable to open the audio stream or audio device", failure)
            }
        }
    }

    private fun seekStartUs(decoder: FFmpegFrameGrabber, positionMs: Long): Long {
        // Seek slightly early: the nearest decoded block can start after the target.
        if (positionMs <= 250) return 0
        decoder.setAudioTimestamp((positionMs - 250) * 1_000)
        val stream = decoder.formatContext.streams(decoder.audioStream)
        // JavaCV includes the stream's start timestamp (e.g. MP3 encoder delay) in its PTS.
        val origin = if (stream.start_time() == AV_NOPTS_VALUE) 0L
            else (stream.start_time() * av_q2d(stream.time_base()) * 1_000_000).toLong()
        return (decoder.timestamp - origin).coerceAtLeast(0)
    }

    private fun openDecoder(input: Input, output: AudioFormat? = null): FFmpegFrameGrabber {
        av_log_set_level(AV_LOG_QUIET)
        val decoder = FFmpegFrameGrabber(input.url)
        try {
            decoder.setOption("protocol_whitelist", if (input.local == null) "http,https,tcp,tls,crypto" else "file")
            decoder.setOption("tls_verify", "1")
            decoder.setOption("rw_timeout", "10000000")
            if (input.local == null && input.format == "raw") {
                // Resume seekable HTTP responses at the exact byte on a dropped connection.
                decoder.setOption("reconnect", "1")
                decoder.setOption("reconnect_max_retries", "2")
                decoder.setOption("reconnect_delay_max", "2")
            }
            val auth = input.client.credentials as? Credentials.Bearer
            if (input.local == null && auth != null) decoder.setOption("headers", "Authorization: Bearer ${auth.token}\r\n")
            decoder.setSampleFormat(if (output?.sampleSizeInBits == 16) AV_SAMPLE_FMT_S16 else AV_SAMPLE_FMT_S32)
            decoder.setAudioChannels(2)
            if (output != null) decoder.setSampleRate(output.sampleRate.toInt())
            decoder.start()
            return decoder
        } catch (failure: Exception) {
            runCatching { decoder.close() }
            throw failure
        }
    }

    override fun prepareNext(next: PreparedAudio?) {
        val playing = session ?: return
        synchronized(playing.monitor) {
            playing.preparation?.cancel()
            playing.prepared?.let { prepared ->
                Thread.ofVirtual().start { runCatching { prepared.decoder.close() } }
            }
            playing.prepared = null
            playing.next = next
            playing.preparation = next?.let {
                CoroutineScope(Dispatchers.IO).launch { prepare(playing, it) }
            }
        }
    }

    private suspend fun prepare(playing: Session, next: PreparedAudio) {
        // After reading the head we stop consuming the response until handoff.
        // Opening it minutes ahead lets the server or a proxy time it out.
        if (next.localSource == null) {
            val segment = playing.segment
            val start = segment.input.track.duration * 1000L - next.fadeMs - 15_000
            while (true) {
                if (playing.stopping || playing.next !== next) return
                val wait = start - playing.position(segment, playing.line.longFramePosition)
                if (wait <= 0 && !playing.paused) break
                delay(wait.coerceAtLeast(500))
            }
        }
        val input = Input(next.client, next.track, next.localSource, next.localSource ?: requireNotNull(next.streamUrl),
            next.quality.streamFormat, next.quality.streamBitrate, 0, next.token)
        val decoder = runCatching { openDecoder(input, playing.line.format) }.getOrNull() ?: return
        var retained = false
        try {
            val head = PcmBuffer()
            val wanted = playing.bytesFor(next.fadeMs.coerceAtLeast(40))
            while (head.size < wanted && !playing.stopping && playing.next === next) {
                head.add(readPcm(decoder) ?: break)
            }
            synchronized(playing.monitor) {
                if (!playing.stopping && playing.next === next && head.size > 0) {
                    playing.prepared = Prepared(next, input, decoder, head)
                    retained = true
                }
            }
        } catch (_: Exception) {
            // The controller can still open the successor normally if look-ahead fails.
        } finally {
            if (!retained) runCatching { decoder.close() }
        }
    }

    private fun streamCutShort(input: Input, decoder: FFmpegFrameGrabber, endMs: Long): Boolean {
        if (input.local != null) return false
        // grabSamples() can return null on a broken HTTP response. Some proxies
        // even terminate a chunked transcode cleanly, leaving no FFmpeg error.
        val io = decoder.formatContext.pb()
        val error = io?.error() ?: 0
        if (error < 0 && error != AVERROR_EOF) return true
        // Trust a complete original file over potentially stale catalog timing.
        val size = input.track.size
        if (input.format == "raw" && size != null && size > 0 && io?.pos() == size) return false
        // Allow for whole-second catalog durations and encoder padding.
        return input.track.duration * 1000L - endMs > 2_000
    }

    private fun takePrepared(playing: Session): Prepared? {
        // Keep the next request replaceable until just before its audio enters the line.
        while (!playing.stopping && (playing.paused ||
                playing.writtenFrames - playing.line.longFramePosition > playing.sampleRate / 30)
        ) Thread.sleep(5)
        return synchronized(playing.monitor) {
            playing.prepared.also {
                playing.prepared = null
                playing.next = null
            }
        }
    }

    private fun pump(playing: Session, first: FFmpegFrameGrabber, trimFrames: Long) {
        var decoder = first
        var skip = trimFrames * playing.frameSize
        val tail = PcmBuffer()
        try {
            while (!playing.stopping) {
                val chunk = readPcm(decoder)
                if (chunk != null) {
                    if (skip >= chunk.size) {
                        skip -= chunk.size
                        continue
                    }
                    tail.add(if (skip == 0L) chunk else chunk.copyOfRange(skip.toInt(), chunk.size))
                    skip = 0
                    val reserve = synchronized(playing.monitor) { playing.prepared?.request?.fadeMs ?: 0L }
                    write(playing, tail, (tail.size - playing.bytesFor(reserve)).coerceAtLeast(0))
                    continue
                }

                // Include the held fade tail, but never mix in the next song on failure.
                val segment = playing.segment
                val endMs = playing.position(segment, playing.writtenFrames + tail.size / playing.frameSize)
                val interrupted = streamCutShort(segment.input, decoder, endMs)
                val next = if (interrupted) null else takePrepared(playing)
                if (next == null) {
                    write(playing, tail, tail.size)
                    if (!playing.stopping) {
                        playing.line.drain()
                        if (interrupted) playing.interruptedAt = endMs else playing.ended = true
                    }
                    break
                }

                val outgoingDecoder = decoder
                decoder = next.decoder
                skip = 0
                Thread.ofVirtual().start { runCatching { outgoingDecoder.close() } }
                val overlap = minOf(tail.size, next.head.size, playing.bytesFor(next.request.fadeMs))
                write(playing, tail, tail.size - overlap)
                playing.segment = Segment(next.input, playing.writtenFrames, endMs)
                if (overlap > 0) {
                    val oldPcm = tail.take(overlap)
                    val newPcm = next.head.take(overlap)
                    mix(oldPcm, newPcm, playing.line.format)
                    val mixed = PcmBuffer().apply { add(oldPcm) }
                    write(playing, mixed, mixed.size)
                }
                write(playing, next.head, next.head.size)
            }
        } catch (_: Exception) {
            if (!playing.stopping) playing.failed = true
        } finally {
            runCatching { decoder.close() }
        }
    }

    private fun write(playing: Session, source: PcmBuffer, size: Int) {
        var remaining = size
        while (remaining > 0 && !playing.stopping) {
            val count = minOf(remaining, playing.bytesFor(25))
            write(playing, source.take(count))
            remaining -= count
        }
    }

    private fun write(playing: Session, pcm: ByteArray) {
        val volume = gain
        if (volume != 1f) scale(pcm, volume, playing.line.format.sampleSizeInBits)
        var at = 0
        while (at < pcm.size && !playing.stopping) {
            synchronized(playing.monitor) {
                while (playing.paused && !playing.stopping) playing.monitor.wait()
            }
            if (playing.stopping) break
            val count = playing.line.write(pcm, at, pcm.size - at)
            at += count
            playing.writtenFrames += count / playing.frameSize
        }
    }

    override suspend fun pause(paused: Boolean) {
        withContext(Dispatchers.IO) {
            val playing = session ?: return@withContext
            synchronized(playing.monitor) {
                playing.paused = paused
                if (paused) playing.line.stop() else playing.line.start()
                playing.monitor.notifyAll()
            }
        }
    }

    override suspend fun seek(positionMs: Long) {
        val playing = session ?: return
        val input = playing.segment.input
        start(input.client, input.track, positionMs, input.local, input.format, input.bitrate, playing.paused)
    }

    override suspend fun volume(value: Int) {
        gain = value.coerceIn(0, 100) / 100f
    }

    override suspend fun state(): AudioState {
        val playing = session ?: return AudioState()
        check(!playing.failed) { "Audio decoding failed" }
        val segment = playing.segment
        val interruptedAt = playing.interruptedAt
        return AudioState(
            interruptedAt ?: playing.position(segment, playing.line.longFramePosition),
            playing.paused,
            playing.ended,
            buffering = !playing.paused && !playing.ended && (interruptedAt != null || !playing.line.isActive),
            queueToken = segment.input.token,
            previousEndMs = segment.previousEndMs,
            streamInterrupted = interruptedAt != null,
        )
    }

    override suspend fun stop() = withContext(Dispatchers.IO) { close() }

    override fun close() {
        val playing = session ?: return
        session = null
        synchronized(playing.monitor) {
            playing.stopping = true
            playing.next = null
            playing.preparation?.cancel()
            playing.prepared?.let { pending ->
                Thread.ofVirtual().start { runCatching { pending.decoder.close() } }
            }
            playing.prepared = null
            playing.monitor.notifyAll()
        }
        playing.line.stop()
        playing.line.flush()
        playing.line.close()
        playing.worker.interrupt()
    }
}

private class PcmBuffer {
    private val blocks = ArrayDeque<ByteArray>()
    private var at = 0
    var size = 0
        private set

    fun add(data: ByteArray) {
        if (data.isEmpty()) return
        blocks.addLast(data)
        size += data.size
    }

    fun take(count: Int): ByteArray {
        val data = ByteArray(count)
        var written = 0
        while (written < count) {
            val chunk = blocks.first()
            val copied = minOf(chunk.size - at, count - written)
            chunk.copyInto(data, written, at, at + copied)
            written += copied
            at += copied
            if (at == chunk.size) {
                blocks.removeFirst()
                at = 0
            }
        }
        size -= count
        return data
    }
}

private fun readPcm(decoder: FFmpegFrameGrabber): ByteArray? {
    val samples = decoder.grabSamples()?.samples?.firstOrNull() ?: return null
    return when (samples) {
        is IntBuffer -> ByteBuffer.allocate(samples.remaining() * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            asIntBuffer().put(samples)
        }.array()
        is ShortBuffer -> ByteBuffer.allocate(samples.remaining() * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            asShortBuffer().put(samples)
        }.array()
        else -> error("Unsupported PCM from audio decoder")
    }
}

private fun scale(bytes: ByteArray, gain: Float, bits: Int) {
    val pcm = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    if (bits == 32) {
        for (at in bytes.indices step 4) pcm.putInt(at, (pcm.getInt(at) * gain.toDouble()).toInt())
    } else {
        for (at in bytes.indices step 2) pcm.putShort(at, (pcm.getShort(at) * gain).toInt().toShort())
    }
}

internal fun mix(outgoing: ByteArray, incoming: ByteArray, format: AudioFormat) {
    val lhs = ByteBuffer.wrap(outgoing).order(ByteOrder.LITTLE_ENDIAN)
    val rhs = ByteBuffer.wrap(incoming).order(ByteOrder.LITTLE_ENDIAN)
    val lastFrame = (outgoing.size / format.frameSize - 1).coerceAtLeast(1)
    val sampleSize = format.sampleSizeInBits / 8
    for (at in outgoing.indices step sampleSize) {
        val ratio = (at / format.frameSize).toDouble() / lastFrame
        if (sampleSize == 4) lhs.putInt(at, (lhs.getInt(at) * (1 - ratio) + rhs.getInt(at) * ratio).toInt())
        else lhs.putShort(at, (lhs.getShort(at) * (1 - ratio) + rhs.getShort(at) * ratio).toInt().toShort())
    }
}
