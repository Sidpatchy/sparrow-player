package com.sidpatchy.sparrow.player

import androidx.compose.ui.graphics.*
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

class ArtworkThemeTest {
    @Test
    fun artworkRequestsLeaveCapacityForNavigationAndReleaseCancelledSlots() = runBlocking<Unit> {
        val cache = ArtworkCache()
        val started = Channel<Int>(Channel.UNLIMITED)
        val release = CompletableDeferred<Unit>()
        val loads = (0..5).map { index ->
            async {
                cache.load(index.toString() to 128) {
                    started.send(index)
                    release.await()
                    ImageBitmap(1, 1)
                }
            }
        }
        try {
            val first = withTimeout(5000) { List(4) { started.receive() } }
            yield()
            assertTrue(started.tryReceive().isFailure)
            val cancelled = first.first()
            loads[cancelled].cancelAndJoin()
            val next = withTimeout(5000) { started.receive() }
            assertTrue(next !in first)
            release.complete(Unit)
            loads.filterIndexed { index, _ -> index != cancelled }.awaitAll()
        } finally {
            release.complete(Unit)
        }
    }

    @Test
    fun blurPreservesHorizontalColorRegions() {
        val cover = ImageBitmap(64, 64)
        val canvas = Canvas(cover)
        val paint = Paint().apply { color = Color.Red }
        canvas.drawRect(0f, 0f, 32f, 64f, paint)
        paint.color = Color.Blue
        canvas.drawRect(32f, 0f, 64f, 64f, paint)

        val theme = artworkTheme(cover)
        val pixels = ultrablur(theme.corners, 1.5f).toPixelMap()
        val left = pixels[8, 32]
        val right = pixels[55, 32]
        val center = pixels[32, 32]
        assertTrue(left.red > left.blue)
        assertTrue(right.blue > right.red)
        assertTrue(center.red > .1f && center.blue > .1f)
        assertTrue(theme.accent.luminance() >= .45f)
    }

    @Test
    fun portraitBackdropKeepsNavyInkOnCreamPaper() {
        val cover = ImageBitmap(64, 64)
        val canvas = Canvas(cover)
        val paint = Paint().apply { color = Color(0xFFF7DABB) }
        canvas.drawRect(0f, 0f, 64f, 64f, paint)
        paint.color = Color(0xFF29234C)
        canvas.drawRect(36f, 9f, 52f, 28f, paint)
        paint.color = Color(0xFFDD9A69)
        canvas.drawRect(10f, 35f, 49f, 50f, paint)

        val field = ultrablur(artworkTheme(cover).corners, .46f).toPixelMap()
        val upperRight = field[53, 10]
        val lowerLeft = field[10, 53]
        assertTrue(upperRight.blue > upperRight.red)
        assertTrue(lowerLeft.red > lowerLeft.blue)
    }

    @Test
    fun darkCoverRetainsVividDetailsAndMonochromeStaysNeutral() {
        val cover = ImageBitmap(64, 64)
        val canvas = Canvas(cover)
        val paint = Paint().apply { color = Color.Black }
        canvas.drawRect(0f, 0f, 64f, 64f, paint)
        paint.color = Color(0xFFFF9E20)
        canvas.drawRect(28f, 28f, 36f, 36f, paint)
        val theme = artworkTheme(cover)
        assertTrue(theme.corners.any { it.red > it.blue + .2f })
        assertTrue(theme.accent.red > theme.accent.blue)

        paint.color = Color.Gray
        canvas.drawRect(0f, 0f, 64f, 64f, paint)
        val grayscale = ultrablur(artworkTheme(cover).corners, .5f).toPixelMap()[32, 32]
        assertTrue(kotlin.math.abs(grayscale.red - grayscale.blue) < .02f)
    }

    @Test
    fun backgroundSaturationRangesFromGrayscaleToVivid() {
        val corners = List(4) { Color(0xFF895C41) }
        fun chroma(saturation: Int): Float {
            val color = ultrablur(corners, 1.5f, saturation).toPixelMap()[32, 32]
            return maxOf(color.red, color.green, color.blue) -
                minOf(color.red, color.green, color.blue)
        }
        assertTrue(chroma(0) < .02f)
        assertTrue(chroma(30) < chroma(DefaultBackgroundSaturation))
        assertTrue(chroma(DefaultBackgroundSaturation) < chroma(100))
    }
}
