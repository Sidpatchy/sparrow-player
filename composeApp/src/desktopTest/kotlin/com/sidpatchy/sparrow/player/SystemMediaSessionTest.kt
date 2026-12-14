package com.sidpatchy.sparrow.player

import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class SystemMediaSessionTest {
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
