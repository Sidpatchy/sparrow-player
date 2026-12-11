package com.sidpatchy.sparrow.player

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import com.sidpatchy.sparrow.extensions.DiagnosticSubmission
import com.sidpatchy.sparrow.opensubsonic.Credentials
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.plugins.HttpRequestTimeoutException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json

class PlayerDiagnosticsTest {
    private class MemoryStorage : PlayerStorage {
        private val values = mutableMapOf<String, String>()
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun remove(key: String) { values.remove(key) }
    }

    @Test
    fun requestAndCacheFailuresTriggerReportsButUploadDoesNot() = runBlocking<Unit> {
        val log = PlayerDebugLog()
        log.captureDiagnostics("capture")
        val http = HttpClient(MockEngine { request -> throw HttpRequestTimeoutException(request) })
        log.observe(http)
        try {
            val client = OpenSubsonicClient("https://fixture.example", http, Credentials.ApiKey("private-key"))
            val request = async(start = CoroutineStart.UNDISPATCHED) { log.diagnosticEvents.first { it.reason != null } }
            assertFailsWith<HttpRequestTimeoutException> { client.ping() }
            assertEquals("request", withTimeout(1000) { request.await() }.reason)
            val cache = async(start = CoroutineStart.UNDISPATCHED) { log.diagnosticEvents.first { it.reason != null } }
            assertFailsWith<TransferTimeout> { log.track<Long>("Queue cache download", { "saved $it bytes" }) { throw TransferTimeout() } }
            assertEquals("cache", withTimeout(1000) { cache.await() }.reason)
            val count = log.timeline.value.lines.size
            assertFailsWith<HttpRequestTimeoutException> { client.call("reportSparrowDiagnostic", write = true) }
            assertEquals(count, log.timeline.value.lines.size)
            assertFalse(log.timeline.value.text().contains("private-key"))
        } finally {
            http.close()
        }
    }

    @Test
    fun optInPersistsOfflineReportRetriesSameIdAndNeverUploadsToAnotherAccount() = runBlocking<Unit> {
        val store = PlayerSessionStore(MemoryStorage())
        val alice = SavedConnection("https://fixture.example", "alice", serverId = "instance")
        val bob = alice.copy(username = "bob")
        val identity = mutableStateOf<SavedConnection?>(alice)
        val activeClient = mutableStateOf<OpenSubsonicClient?>(null)
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val deliveries = mutableListOf<DiagnosticSubmission>()
        val first = CompletableDeferred<Unit>()
        val http = HttpClient(MockEngine { request ->
            val body = request.body.toByteArray().decodeToString().split("&").associate { field ->
                URLDecoder.decode(field.substringBefore("="), StandardCharsets.UTF_8) to
                    URLDecoder.decode(field.substringAfter("="), StandardCharsets.UTF_8)
            }
            assertEquals("alice-key", body["apiKey"])
            val report = Json.decodeFromString<DiagnosticSubmission>(requireNotNull(body["report"]))
            deliveries += report
            if (first.complete(Unit)) throw HttpRequestTimeoutException(request)
            respond("""{"subsonic-response":{"status":"ok","diagnosticReceipt":{"accepted":true}}}""")
        })
        val aliceClient = OpenSubsonicClient(alice.server, http, Credentials.ApiKey("alice-key"))
        val bobClient = OpenSubsonicClient(bob.server, http, Credentials.ApiKey("bob-key"))
        val log = PlayerDebugLog()
        val reporter = PlayerDiagnostics(scope, log, "ios", "0.1.0+1016")
        fun attach(reports: PlayerDiagnostics) {
            reports.attach(store, { identity.value }, { activeClient.value }, { if (activeClient.value == null) "offline" else "remote" })
        }
        try {
            attach(reporter)
            delay(100)
            assertFalse(reporter.enabled)
            log.incident("exception", "Player operation failed: IllegalStateException")
            assertEquals(0, reporter.pending)
            reporter.setEnabled(true)
            await { reporter.enabled && log.diagnosticEvents.subscriptionCount.value > 0 }
            delay(50)
            log.navigation("Private artist name")
            log.incident("buffering", "Audio buffering sustained: position=1000 ms, bufferedAhead=0 ms")
            await { reporter.pending == 1 }
            val submitted = store.diagnosticOutbox(alice).reports.single()
            assertEquals("offline", submitted.route)
            assertTrue(submitted.lines.any { it.contains("Navigate: Detail") })
            assertFalse(submitted.lines.any { it.contains("Private artist name") || it.contains("IllegalStateException") })
            log.incident("buffering", "Audio buffering sustained: position=1000 ms, bufferedAhead=0 ms")
            delay(100)
            assertEquals(1, reporter.pending)
            reporter.close()

            val reopenedLog = PlayerDebugLog()
            val reopened = PlayerDiagnostics(scope, reopenedLog, "ios", "0.1.0+1016")
            attach(reopened)
            await { reopened.enabled && reopened.pending == 1 }
            identity.value = bob
            activeClient.value = bobClient
            await { !reopened.enabled && reopened.pending == 0 }
            delay(2200)
            assertTrue(deliveries.isEmpty())
            identity.value = alice
            activeClient.value = aliceClient
            await { first.isCompleted }
            assertEquals(submitted, deliveries.single())
            assertEquals(1, store.diagnosticOutbox(alice).reports.size)
            // A reconnect interrupts the backoff and resends the original immutable ID.
            activeClient.value = null
            Snapshot.sendApplyNotifications()
            delay(100)
            activeClient.value = aliceClient
            await { reopened.pending == 0 && deliveries.size == 2 }
            assertEquals(submitted, deliveries.last())
            assertTrue(reopened.lastSentAt > 0)
            activeClient.value = null
            Snapshot.sendApplyNotifications()
            reopened.manualReport()
            await { reopened.pending == 1 }
            reopened.setEnabled(false)
            assertFalse(store.diagnosticConsent(alice).enabled)
            assertTrue(store.diagnosticOutbox(alice).reports.isEmpty())
            activeClient.value = aliceClient
            delay(2200)
            assertEquals(2, deliveries.size)
            reopened.close()
        } finally {
            scope.cancel()
            http.close()
        }
    }

    private suspend fun await(ready: () -> Boolean) = withTimeout(8000) {
        while (!ready()) {
            Snapshot.sendApplyNotifications()
            delay(10)
        }
    }
}
