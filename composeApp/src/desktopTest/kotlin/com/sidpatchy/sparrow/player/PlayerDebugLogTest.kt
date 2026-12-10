package com.sidpatchy.sparrow.player

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.close
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerDebugLogTest {
    @Test
    fun responseBodyRemainsPendingAtAudioStallWithoutLoggingSecrets() = runBlocking {
        val log = PlayerDebugLog()
        val headers = CompletableDeferred<Unit>()
        val body = ByteChannel()
        HttpClient(MockEngine {
            headers.complete(Unit)
            respond(body)
        }).use { client ->
            log.observe(client)
            val request = async { client.get("https://private-host/rest/getAlbum.view?apiKey=private-key") }
            try {
                withTimeout(2000) { headers.await() }
                log.media("Browser audio waiting: bufferedAhead=0 ms")
                assertContains(log.timeline.value.lines.last(), "pending: #1 HTTP getAlbum")
            } finally {
                body.close()
            }
            withTimeout(2000) { request.await() }
        }
        val events = log.timeline.value
        assertTrue(events.pending.isEmpty())
        assertContains(events.text(), "HTTP getAlbum HTTP 200")
        assertFalse(events.text().contains("private-"))
    }

    @Test
    fun cancelledCacheAndTimedOutRequestLeaveNoPendingWork() = runBlocking {
        val log = PlayerDebugLog()
        val started = CompletableDeferred<Unit>()
        val cache = async {
            log.track<Long>("Queue cache download", { "saved $it bytes" }) {
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()
        cache.cancelAndJoin()
        withTimeoutOrNull(50) {
            log.track<Unit>("HTTP getAlbum", { "unexpected success" }) { awaitCancellation() }
        }
        assertTrue(log.timeline.value.pending.isEmpty())
        assertContains(log.timeline.value.text(), "Queue cache download cancelled")
        assertContains(log.timeline.value.text(), "HTTP getAlbum timeout")
    }

    @Test
    fun retainsOnlyRecentEventsAndOmitsDynamicScreenNames() {
        val log = PlayerDebugLog()
        repeat(450) { log.event("Event $it") }
        log.navigation("Private artist name")
        assertEquals(400, log.timeline.value.lines.size)
        assertFalse(log.timeline.value.text().contains("Private artist name"))
        assertContains(log.timeline.value.lines.last(), "Navigate: Detail")
    }
}
