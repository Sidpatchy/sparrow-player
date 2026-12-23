package com.sidpatchy.sparrow.player

import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

class ArtworkThemeTest {
    @Test
    fun defaultPaletteUsesWhiteLabelsAndGoldAccents() {
        assertEquals(Color.White, TextPrimary)
        assertEquals(Color.White.copy(alpha = .60f), Muted)
        assertEquals(Color(0xFFE5A00D), ArtworkTheme().accent)
        assertEquals(Color(0xFFFFBA34), TheaterGold)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun albumChangesRecolorPlaybackAndWaveformWhileKeepingLogoAndLibraryControls() {
        fun theme(ink: Color): ArtworkTheme {
            val cover = ImageBitmap(64, 64)
            Canvas(cover).drawRect(0f, 0f, 64f, 64f, Paint().apply { color = ink })
            return artworkTheme(cover)
        }
        val palette = mutableStateOf(ArtworkTheme())
        val playing = mutableStateOf(false)
        val progress = mutableStateOf(.5f)
        val peaks = listOf(.6f, 1f, .6f)
        ImageComposeScene(540, 60) {
            CompositionLocalProvider(LocalPalette provides palette.value) {
                Row {
                    SparrowHeader(52.dp)
                    PlayButton(label = "Play album", hitSize = 60.dp) {}
                    PlayPauseButton(playing.value, hitSize = 60.dp) {}
                    PlayBadge(60.dp)
                    WaveformTrack(peaks, progress)
                }
            }
        }.use { scene ->
            for (album in listOf(ArtworkTheme(), theme(Color.Green), theme(Color.Blue))) {
                palette.value = album
                playing.value = !playing.value
                scene.render().use { frame ->
                    val pixels = frame.toComposeImageBitmap().toPixelMap()
                    fun contains(xs: IntRange, ink: Color) = xs.any { x ->
                        (0 until pixels.height).any { y -> pixels[x, y] == ink }
                    }
                    assertTrue(contains(0..52, Color(0xFFFAD9BD)), "Sparrow bird")
                    assertTrue(contains(53..219, Color(0xFFFFF9F0)), "Sparrow lettering")
                    assertTrue(contains(220..279, Color.White), "Library play icon")
                    assertEquals(Color.Black.copy(alpha = .32f), pixels[230, 30], "Library play fill")
                    assertTrue(contains(280..339, Color.Black), "Play/pause icon")
                    assertEquals(album.accent, pixels[290, 30], "Play/pause fill")
                    assertEquals(album.accent, pixels[350, 30], "Mix play fill")
                    assertEquals(album.accent, pixels[435, 24], "Played waveform")
                    assertEquals(album.accent, pixels[470, 24], "Seek marker")
                    assertNotEquals(album.accent, pixels[505, 24], "Unplayed waveform")
                }
            }
        }
    }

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
    fun darkArtworkWithGoldDetailsKeepsWarmReadableBackdrop() {
        val cover = ImageBitmap(128, 128)
        val canvas = Canvas(cover)
        val paint = Paint().apply { color = Color.Black }
        canvas.drawRect(0f, 0f, 128f, 128f, paint)
        paint.color = Color(0xFF9E7143)
        canvas.drawRect(4f, 4f, 124f, 8f, paint)
        canvas.drawRect(4f, 8f, 8f, 124f, paint)
        paint.color = Color(0xFFBE9855)
        canvas.drawRect(16f, 52f, 112f, 60f, paint)
        paint.color = Color(0xFF9C6A43)
        canvas.drawRect(4f, 120f, 124f, 124f, paint)

        val theme = artworkTheme(cover)
        assertTrue(theme.accent.red > theme.accent.blue + .15f)
        val field = ultrablur(theme.corners, .46f).toPixelMap()
        for (x in listOf(4, 32, 59)) {
            for (y in listOf(8, 32, 55)) {
                val color = field[x, y]
                assertTrue(color.red > .22f, "Backdrop at $x,$y is too dark: $color")
                assertTrue(color.red > color.blue + .15f, "Backdrop at $x,$y lost its gold tint: $color")
            }
        }
    }

    @Test
    fun playbackControlsStayLegibleOnBrightAndDarkCovers() {
        val cover = ImageBitmap(64, 64)
        val canvas = Canvas(cover)
        val paint = Paint()
        for (ink in listOf(Color.White, Color.Black, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Red)) {
            paint.color = ink
            canvas.drawRect(0f, 0f, 64f, 64f, paint)
            val theme = artworkTheme(cover)
            for (saturation in listOf(0, DefaultBackgroundSaturation, 100)) {
                val pixels = ultrablur(theme.corners, 1.5f, saturation).toPixelMap()
                val brightest = (0 until pixels.width).maxOf { x ->
                    (0 until pixels.height).maxOf { y ->
                        pixels[x, y].copy(alpha = BackdropOpacity).compositeOver(PlayerBackground).luminance()
                    }
                }
                fun contrast(color: Color) = (color.luminance() + .05f) / (brightest + .05f)
                assertTrue(contrast(theme.accent) >= 3f, "Playback controls on $ink at $saturation%: ${contrast(theme.accent)}")
                assertTrue(contrast(ArtworkTheme().accent) >= 3f)
                assertTrue(contrast(TextPrimary) >= 4.5f)
                assertTrue(contrast(TheaterGold) >= 4.5f)
            }
        }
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
