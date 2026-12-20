package com.sidpatchy.sparrow.player

import io.ktor.client.HttpClient
import io.ktor.client.call.HttpClientCall
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.request.HttpRequestPipeline
import io.ktor.http.encodedPath
import kotlin.time.Clock
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.job

/** Device-local diagnostics. Callers supply operation names, never URLs or exception messages. */
internal class PlayerDebugLog {
    data class DiagnosticEvent(val capture: String, val line: String, val reason: String?)

    data class Timeline(
        val lines: List<String> = emptyList(),
        val pending: Map<Int, String> = emptyMap(),
        val sequence: Int = 0,
    ) {
        fun append(message: String): Timeline =
            copy(lines = lines.takeLast(399) + "${Clock.System.now()}  $message")

        fun text(): String = lines.joinToString("\n")
    }

    val timeline = MutableStateFlow(Timeline())
    val diagnosticEvents = MutableSharedFlow<DiagnosticEvent>(
        extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val diagnosticCapture = MutableStateFlow<String?>(null)
    private var store: PlayerSessionStore? = null
    private var writer: Job? = null

    fun attach(storage: PlayerSessionStore, scope: CoroutineScope) {
        store = storage
        val previous = runCatching { storage.debugLog() }.getOrNull().orEmpty()
        timeline.update { current ->
            val lines = previous.lines().filter(String::isNotBlank).takeLast(399) + current.lines
            current.copy(lines = lines).append("Player session started")
        }
        writer = scope.launch(Dispatchers.Default) {
            var written: Timeline? = null
            timeline.collect {
                delay(1000)
                val current = timeline.value
                if (current !== written && persist(current)) written = current
            }
        }
    }

    fun persist(current: Timeline = timeline.value): Boolean = runCatching {
        store?.saveDebugLog(current.text())
    }.isSuccess

    suspend fun close() {
        writer?.cancelAndJoin()
        persist()
    }

    fun captureDiagnostics(token: String?) {
        diagnosticCapture.value = token
    }

    private fun publish(state: Timeline, capture: String?, reason: String? = null) {
        if (capture != null && diagnosticCapture.value == capture)
            diagnosticEvents.tryEmit(DiagnosticEvent(capture, state.lines.last(), reason))
    }

    fun event(message: String) {
        val capture = diagnosticCapture.value
        publish(timeline.updateAndGet { it.append(message) }, capture)
    }

    fun media(message: String) {
        val reason = when {
            message.startsWith("Browser audio stalled:") -> "buffering"
            message.startsWith("Browser audio error:") -> "playback"
            else -> null
        }
        incident(reason, message)
    }

    fun incident(reason: String?, message: String) {
        val capture = diagnosticCapture.value
        val state = timeline.updateAndGet { current ->
            val pending = current.pending.entries.joinToString(limit = 8) { (id, name) -> "#$id $name" }
            current.append("$message; pending: ${pending.ifEmpty { "none" }}")
        }
        publish(state, capture, reason)
    }

    private data class Operation(val id: Int, val name: String, val start: TimeMark, val capture: String?)

    private fun begin(name: String): Operation {
        val start = TimeSource.Monotonic.markNow()
        val capture = diagnosticCapture.value
        val state = timeline.updateAndGet { state ->
            val next = state.sequence + 1
            state.append("#$next $name started").copy(sequence = next,
                pending = state.pending + (next to name))
        }
        publish(state, capture)
        return Operation(state.sequence, name, start, capture)
    }

    private fun finish(op: Operation, outcome: String) {
        val elapsed = op.start.elapsedNow().inWholeMilliseconds
        val state = timeline.updateAndGet {
            it.append("#${op.id} ${op.name} $outcome (${elapsed} ms)").copy(pending = it.pending - op.id)
        }
        val failed = outcome == "timeout" || outcome == "failed" || outcome.startsWith("HTTP 5")
        val reason = when {
            !failed -> null
            op.name in setOf("HTTP getSparrowServerIdentity", "HTTP stream", "HTTP download",
                "HTTP downloadSparrowAudio", "HTTP cacheSparrowAudio") -> null
            op.name.startsWith("HTTP ") -> "request"
            op.name == "Queue cache download" || op.name == "Pinned download" -> "cache"
            else -> null
        }
        publish(state, op.capture, reason)
    }

    private fun failure(e: Throwable): String = when {
        e is TransferDeferred -> "deferred"
        generateSequence(e) { it.cause }.take(6).any {
            it is HttpRequestTimeoutException || it is TimeoutCancellationException || it is TransferTimeout
        } -> "timeout"
        e is CancellationException -> "cancelled"
        else -> "failed"
    }

    suspend fun <T> track(name: String, result: (T) -> String, work: suspend () -> T): T {
        val op = begin(name)
        try {
            return work().also { finish(op, result(it)) }
        } catch (e: Throwable) {
            finish(op, failure(e))
            throw e
        }
    }

    fun observe(http: HttpClient) {
        val endpoint = Regex("""/rest/([A-Za-z][A-Za-z0-9]{0,63})(?:\.view)?$""")
        http.requestPipeline.intercept(HttpRequestPipeline.Before) {
            val method = endpoint.find(context.url.encodedPath)?.groupValues?.get(1)
            if (method == null) return@intercept
            if (method in setOf("reportSparrowDiagnostic", "getSparrowDiagnosticReports", "getSparrowDiagnosticReport"))
                return@intercept
            val op = begin("HTTP $method")
            try {
                val response = (proceed() as HttpClientCall).response
                val status = response.status.value
                // Ktor may return headers here while the caller is still reading the body.
                response.coroutineContext.job.invokeOnCompletion { cause ->
                    finish(op, if (cause == null) "HTTP $status" else failure(cause))
                }
            } catch (e: Throwable) {
                finish(op, failure(e))
                throw e
            }
        }
    }

    fun navigation(page: String) {
        val screen = when (page) {
            "Home", "Library", "Albums", "Album", "Artist", "Artists", "Playlist", "Playlists",
            "Tracks", "Favourites", "Search", "Downloads", "Settings", "Account", "Source", "Recent Plays",
            "Playback", "Appearance", "Downloads & Cache", "About", "Debug log", "Server",
            "Compilations", "Soundtracks", "Album Genres", "Artist Genres", "Import from Plex" -> page
            in chartPages, in playerSettingsPages, in serverSettingsPages -> page
            else -> if (page.startsWith("Genre: ")) "Genre" else "Detail"
        }
        event("Navigate: $screen")
    }
}
