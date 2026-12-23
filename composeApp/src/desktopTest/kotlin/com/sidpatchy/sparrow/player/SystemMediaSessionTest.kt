package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.Track
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class SystemMediaSessionTest {
    @Test
    fun lateSeekCompletionCannotRestoreTheOldClock() {
        val pending = PendingSeek()
        val decoder = AudioState(18_000, paused = false, bufferedAheadMs = 5_000, queueToken = 12)
        val earlier = pending.begin(11_000)
        val restart = pending.begin(0)
        earlier()
        assertEquals(AudioState(0, paused = false, buffering = true, queueToken = 12), pending.applyTo(decoder))
        restart()
        val advancing = decoder.copy(positionMs = 80)
        assertEquals(advancing, pending.applyTo(advancing))
    }

    @Test
    fun remotePreviousRestartsThenStepsBackWithoutResumingPausedAudio() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val audio = object : RecordingAudio() {
            val pending = PendingSeek()
            lateinit var completeSeek: () -> Unit
            override suspend fun state() = pending.applyTo(playback)
            override suspend fun seek(positionMs: Long) {
                if (positionMs != 0L) return super.seek(positionMs)
                val complete = pending.begin(positionMs)
                completeSeek = {
                    playback = playback.copy(positionMs = positionMs)
                    complete()
                }
            }
        }
        val http = playerServer { _, _ -> null }
        val c = PlayerController(scope, http, audio) {}
        val tracks = listOf(Track("1", "First", duration = 100), Track("2", "Second", duration = 100))
        suspend fun previous() = c.skipFromSystem(forward = false, restartOnPrevious = true).join()
        try {
            c.login("https://music.example", "listener", "test", true)
            awaitSnapshot { !c.busy }
            c.play(tracks, start = 1).join()
            val loads = audio.loads
            // Simulate the car button arriving before the next UI position update.
            audio.playback = audio.playback.copy(positionMs = 3_001)
            previous()
            assertEquals(1, c.index)
            assertEquals(3_001L, audio.playback.positionMs)
            assertEquals(0L, c.position)
            assertEquals(0L, c.playbackClock.positionMs)
            assertFalse(c.playbackClock.running)
            assertTrue(c.playing)
            assertEquals(loads, audio.loads)
            audio.completeSeek()
            awaitSnapshot { c.playbackClock.running }
            assertEquals(0L, audio.playback.positionMs)

            previous()
            assertEquals(0, c.index)
            assertTrue(c.playing)
            assertFalse(c.canSkipPrevious)
            c.seek(44_000).join()
            previous()
            assertEquals(0, c.index)
            assertEquals(0L, c.position)
            audio.completeSeek()

            c.skipFromSystem(forward = true).join()
            c.seek(15_000).join()
            c.togglePlayback().join()
            val pausedLoads = audio.loads
            previous()
            // AVPlayer can still report the old cursor while the car should already show zero.
            assertEquals(15_000L, audio.playback.positionMs)
            assertEquals(1, c.index)
            assertEquals(0L, c.position)
            assertFalse(c.playing)
            previous()
            audio.completeSeek()
            assertEquals(0, c.index)
            assertFalse(c.playing)
            assertTrue(audio.playback.paused)
            assertEquals(pausedLoads, audio.loads)

            c.skipFromSystem(forward = true).join()
            c.seek(3_000).join()
            previous()
            assertEquals(0, c.index)
            assertFalse(c.playing)

            c.cycleRepeat()
            awaitSnapshot { c.repeatMode == 1 }
            // A paused selection has a saved position but no loaded audio yet.
            c.seek(15_000).join()
            previous()
            assertEquals(0, c.index)
            assertEquals(0L, c.position)
            previous()
            assertEquals(1, c.index)
            assertFalse(c.playing)
            assertEquals(pausedLoads, audio.loads)
            c.togglePlayback().join()
            assertTrue(c.playing)
            assertEquals(0L, audio.loadedPosition)
        } finally {
            scope.cancel()
            http.close()
        }
    }

    @Test
    fun unavailableArtworkCacheDoesNotPublishAFileOrThrow() = runBlocking {
        val file = Files.createTempFile("sparrow-mpris-test-", ".tmp")
        try {
            withMprisArtwork(byteArrayOf(1), file) { fail("Artwork should not be published") }
            assertTrue(Files.isRegularFile(file))
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun publishedArtworkIsReadableUntilTheTrackChanges() = runBlocking {
        val directory = Files.createTempDirectory("sparrow-mpris-test-")
        val bytes = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0x01)
        try {
            val published = CompletableDeferred<Path>()
            val artwork = launch {
                withMprisArtwork(bytes, directory) { url ->
                    published.complete(Path.of(URI.create(url)))
                    awaitCancellation()
                }
            }
            val file = try {
                withTimeout(5_000) { published.await() }.also {
                    assertTrue(it.fileName.toString().endsWith(".jpg"))
                    assertContentEquals(bytes, Files.readAllBytes(it))
                }
            } finally {
                artwork.cancelAndJoin()
            }
            assertFalse(Files.exists(file))
        } finally {
            Files.deleteIfExists(directory)
        }
    }
}
