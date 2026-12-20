package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.extensions.SonicClient
import com.sidpatchy.sparrow.extensions.SonicListeningEvent
import com.sidpatchy.sparrow.extensions.SparrowClient
import com.sidpatchy.sparrow.opensubsonic.Credentials
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import com.sidpatchy.sparrow.opensubsonic.Track
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.TimeSource
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One loaded play. Positions come from the decoder, never from the projected UI clock. */
internal class ListeningPass(
    private val track: Track,
    private val session: String,
    private val source: String,
    private val station: String?,
    initial: AudioState,
) {
    private var previous = initial
    private var sampled = TimeSource.Monotonic.markNow()
    private var listened = 0L
    private var pendingSeek: Long? = null

    fun seek(target: Long, state: AudioState) {
        // AVPlayer can return the old cursor for a few polls after accepting a seek.
        pendingSeek = target.takeIf { state.positionMs != it }
        baseline(state)
    }

    fun baseline(state: AudioState) {
        previous = state
        sampled = TimeSource.Monotonic.markNow()
    }

    fun sample(state: AudioState) {
        val target = pendingSeek
        if (target != null) {
            if (abs(state.positionMs - target) > abs(state.positionMs - previous.positionMs) &&
                sampled.elapsedNow().inWholeMilliseconds < 2000) return
            pendingSeek = null
            baseline(state)
            return
        }
        val delta = state.positionMs - previous.positionMs
        // Permit coarse device clocks, but never interpret a seek as elapsed playback.
        if (!previous.paused && !previous.buffering && !previous.ended &&
            !state.buffering && (!state.paused || state.ended) && delta > 0 &&
            delta <= sampled.elapsedNow().inWholeMilliseconds + 250) {
            listened += delta
        }
        if (previous.positionMs != state.positionMs || previous.ended != state.ended ||
            previous.paused || previous.buffering || state.paused || state.buffering
        ) baseline(state)
    }

    fun finish(action: String): SonicListeningEvent? {
        if (listened <= 0) return null
        val dayMs = 86_400_000L
        return SonicListeningEvent(
            eventId = Uuid.random().toString(), trackId = track.id,
            listenedMs = listened.coerceAtMost(dayMs), durationMs = (track.duration * 1000L).coerceIn(0, dayMs),
            occurredAt = Clock.System.now().toEpochMilliseconds(), action = action,
            source = source, sessionId = session, stationId = station,
        )
    }
}

/** Bound to one authenticated listener. A response only acknowledges the exact IDs sent. */
internal class ListeningHistory(val owner: SavedConnection, private val store: PlayerSessionStore?) {
    private val delivery = Mutex()
    private val checkpoint = Mutex()
    private var staged = emptyList<SonicListeningEvent>()

    fun record(event: SonicListeningEvent) {
        staged = (staged + event).takeLast(256)
    }

    suspend fun flush(connection: () -> OpenSubsonicClient?) {
        try {
            // Save new events even while an earlier network request is still in flight.
            if (store != null) checkpoint.withLock {
                val closing = store.closingListen(owner)
                val additions = staged + listOfNotNull(closing)
                if (additions.isNotEmpty()) {
                    store.editListening(owner, additions)
                    staged = staged - additions.toSet()
                    if (closing != null && store.closingListen(owner) == closing)
                        store.saveClosingListen(owner, null)
                }
            }
            if (connection() == null) return
            delivery.withLock {
                var pending = store?.editListening(owner) ?: staged
                while (pending.isNotEmpty()) {
                    val client = connection() ?: break
                    val batch = pending.take(32)
                    // Cookies can change in a different tab without this controller reconnecting.
                    if (client.credentials is Credentials.CookieSession &&
                        (SparrowClient(client).browserSession() != owner.username || connection() !== client)) break
                    SonicClient(client).reportListeningEvents(batch)
                    pending = if (store == null) {
                        staged = staged - batch.toSet()
                        staged
                    } else store.editListening(owner, acknowledged = batch.map { it.eventId }.toSet())
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A storage or delivery failure must never interrupt the audio engine.
        }
    }
}
