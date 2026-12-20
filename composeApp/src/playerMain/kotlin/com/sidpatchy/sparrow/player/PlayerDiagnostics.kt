package com.sidpatchy.sparrow.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.sidpatchy.sparrow.extensions.DiagnosticSubmission
import com.sidpatchy.sparrow.extensions.DiagnosticsClient
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import com.sidpatchy.sparrow.opensubsonic.SubsonicException
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable

@Serializable
internal data class DiagnosticConsent(val enabled: Boolean = false, val device: String = "")

@Serializable
internal data class DiagnosticOutbox(
    val reports: List<DiagnosticSubmission> = emptyList(),
    val lastSentAt: Long = 0,
)

/**
 * The outbox belongs to one saved listener and server instance. A route change
 * keeps that identity; switching accounts or hosts stops its capture and upload.
 */
internal class PlayerDiagnostics(
    private val scope: CoroutineScope,
    private val log: PlayerDebugLog,
    private val platform: String,
    private val build: String,
) {
    private var store: PlayerSessionStore? = null
    private var owner: SavedConnection? = null
    private var consent by mutableStateOf(DiagnosticConsent())
    private var outbox by mutableStateOf(DiagnosticOutbox())
    private var worker: Job? = null
    private var capture: String? = null

    val enabled: Boolean get() = consent.enabled
    val pending: Int get() = outbox.reports.size
    val lastSentAt: Long get() = outbox.lastSentAt
    var message by mutableStateOf("")
        private set

    fun attach(
        storage: PlayerSessionStore,
        identity: () -> SavedConnection?,
        connection: () -> OpenSubsonicClient?,
        route: () -> String,
    ) {
        store = storage
        worker = scope.launch {
            snapshotFlow { identity() }.collectLatest { selected ->
                owner = selected
                consent = selected?.let(storage::diagnosticConsent) ?: DiagnosticConsent()
                outbox = if (selected != null && consent.enabled) storage.diagnosticOutbox(selected).let { saved ->
                    saved.copy(reports = saved.reports.filter { it.device == consent.device && fresh(it) }.takeLast(8))
                }
                    else DiagnosticOutbox()
                message = ""
                if (selected == null) return@collectLatest
                snapshotFlow { consent }.collectLatest { permission ->
                    if (!permission.enabled) return@collectLatest
                    coroutineScope {
                        val token = Uuid.random().toString()
                        capture = token
                        val recent = ArrayDeque<String>()
                        var recentSize = 0
                        val lastByReason = outbox.reports.associate { it.reason to it.occurredAt }.toMutableMap()
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            log.diagnosticEvents.collect { event ->
                                if (event.capture != token || identity() != selected || consent != permission) return@collect
                                recent.addLast(event.line)
                                recentSize += event.line.length + 1
                                while (recent.size > 120 || recentSize > 23_000)
                                    recentSize -= recent.removeFirst().length + 1
                                val reason = event.reason ?: return@collect
                                if (!consentCurrent(selected, permission)) return@collect
                                val now = Clock.System.now().toEpochMilliseconds()
                                if (reason != "manual" && now - (lastByReason[reason] ?: 0) in 0 until 300_000)
                                    return@collect
                                lastByReason[reason] = now
                                val report = DiagnosticSubmission(
                                    Uuid.random().toString(), permission.device, platform, build,
                                    route(), reason, now, recent.toList(),
                                )
                                save(selected, outbox.copy(reports = (outbox.reports + report).takeLast(8)))
                            }
                        }
                        log.captureDiagnostics(token)
                        try {
                            snapshotFlow { connection().takeIf { identity() == selected } }.collectLatest { client ->
                                if (client != null) sendLoop(selected, permission, client)
                            }
                        } finally {
                            if (capture == token) {
                                capture = null
                                log.captureDiagnostics(null)
                            }
                        }
                    }
                }
            }
        }
    }

    fun setEnabled(value: Boolean) {
        val identity = owner ?: return
        val storage = store ?: return
        if (value == consent.enabled) return
        val next = if (value) DiagnosticConsent(true, Uuid.random().toString()) else DiagnosticConsent()
        if (!storage.saveDiagnosticConsent(identity, next)) {
            message = "Could not save diagnostic preferences."
            return
        }
        consent = next
        log.captureDiagnostics(null)
        save(identity, DiagnosticOutbox())
        message = if (value) "Automatic reporting enabled." else "Automatic reporting disabled; pending reports removed."
    }

    fun manualReport() {
        if (enabled) log.incident("manual", "Manual diagnostic report")
    }

    private fun consentCurrent(identity: SavedConnection, permission: DiagnosticConsent): Boolean {
        if (owner != identity || consent != permission) return false
        val saved = store?.diagnosticConsent(identity) ?: DiagnosticConsent()
        if (saved == permission) return true
        // Another browser tab can turn reporting off or renew consent.
        log.captureDiagnostics(null)
        consent = saved
        outbox = DiagnosticOutbox()
        if (!saved.enabled) store?.saveDiagnosticOutbox(identity, outbox)
        return false
    }

    private fun fresh(report: DiagnosticSubmission): Boolean =
        Clock.System.now().toEpochMilliseconds() - report.occurredAt in 0..14L * 86_400_000

    private fun save(identity: SavedConnection, value: DiagnosticOutbox) {
        if (owner != identity) return
        outbox = value
        if (store?.saveDiagnosticOutbox(identity, value) != true)
            message = "Could not save pending reports to this device."
    }

    private suspend fun sendLoop(identity: SavedConnection, permission: DiagnosticConsent, client: OpenSubsonicClient) {
        var retrySeconds = 10L
        // Wait briefly after playback/network recovery; this traffic is never urgent.
        delay(2_000)
        while (currentCoroutineContext().isActive) {
            snapshotFlow { outbox.reports.isNotEmpty() }.first { it }
            if (!consentCurrent(identity, permission)) return
            val report = outbox.reports.firstOrNull() ?: continue
            if (!fresh(report)) {
                save(identity, outbox.copy(reports = outbox.reports.filterNot { it.id == report.id }))
                continue
            }
            try {
                val receipt = withTimeoutOrNull(5_000) { DiagnosticsClient(client).submit(report) }
                if (!consentCurrent(identity, permission)) return
                if (receipt?.accepted == true) {
                    save(identity, outbox.copy(reports = outbox.reports.filterNot { it.id == report.id },
                        lastSentAt = Clock.System.now().toEpochMilliseconds()))
                    message = "Report sent to your server."
                    retrySeconds = 10
                    delay(2_000)
                    continue
                }
                if (receipt != null) retrySeconds = receipt.retryAfterSeconds.toLong().coerceIn(10, 3600)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: SubsonicException) {
                if (failure.code == 10 && consentCurrent(identity, permission)) {
                    save(identity, outbox.copy(reports = outbox.reports.filterNot { it.id == report.id }))
                    message = "The server rejected a diagnostic report."
                    continue
                }
            } catch (_: Exception) {
                // A report is not allowed to affect playback or foreground requests.
            }
            message = "Report waiting for delivery; retrying automatically."
            delay(retrySeconds * 1000)
            retrySeconds = (retrySeconds * 2).coerceIn(10, 3600)
        }
    }

    suspend fun close() {
        log.captureDiagnostics(null)
        worker?.cancelAndJoin()
    }
}

internal fun diagnosticExceptionName(failure: Throwable): String =
    failure::class.simpleName?.takeIf { it.matches(Regex("[A-Za-z0-9_]{1,80}")) } ?: "Exception"
