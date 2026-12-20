package com.sidpatchy.sparrow.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import androidx.compose.ui.use
import com.sidpatchy.sparrow.opensubsonic.*
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class LyricsTest {
    @Test
    fun preservesUtf8OffsetsAfterSortingAndFollowsTheLeadAcrossOverlaps() {
        val timed = StructuredLyrics(
            "ko", true,
            listOf(
                LyricLine("Chorus", 12000, 14000),
                LyricLine("첫 🌙a", 1000, 5000),
                LyricLine("Echo", 2300, 4100, sparrowBackground = true),
            ),
            offset = 200,
            cueLine = listOf(LyricCueLine(1, "첫 🌙a", listOf(
                LyricCue(1000, 0, 2, "첫"),
                LyricCue(1500, 4, 7, "🌙", end = 3200),
                LyricCue(3200, 8, 8, "a"),
            ))),
        )
        val translation = StructuredLyrics("en", true, listOf(LyricLine("First moon", 800)), kind = "translation")
        val result = LyricsList(listOf(translation, timed.copy(cueLine = emptyList()), timed))
        val timeline = lyricTimeline(assertNotNull(result.mainLyrics()), translation)
        val first = timeline.rows.first()
        assertEquals("First moon", first.companion)
        assertEquals(SungRange(0, 1, 1000, 1500), first.ranges[0])
        assertEquals(SungRange(2, 4, 1500, 3200), first.ranges[1])
        assertEquals(SungRange(4, 5, 3200, 5000), first.ranges[2])
        assertEquals(0, timeline.anchors[1])
        assertTrue(timeline.rows[2].interlude)
        assertEquals(2, activeLyricLine(timeline.lines, 4800.0, timed.offset))
        assertEquals(3, activeLyricLine(timeline.lines, 11800.0, timed.offset))
        assertEquals(-1, activeLyricLine(timeline.lines, 700.0, timed.offset))
    }

    @Test
    fun ignoresBrokenCueRangesAndDoesNotInventTimingForPlainText() {
        val text = "🌙light"
        for (bad in listOf(
            LyricCue(1, 0, 1, "🌙"),
            LyricCue(1, -1, 3, "🌙"),
            LyricCue(1, 0, Int.MAX_VALUE, text),
            LyricCue(1, 0, 3, "moon"),
        )) {
            val track = StructuredLyrics("en", true, listOf(LyricLine(text, 1)),
                cueLine = listOf(LyricCueLine(0, text, listOf(bad))))
            val line = lyricTimeline(track).rows.single()
            assertTrue(line.ranges.isEmpty())
            assertEquals(text, line.line.value)
        }
        val plain = StructuredLyrics("en", false, listOf(LyricLine("Words"), LyricLine(""), LyricLine("More")))
        val timeline = lyricTimeline(plain)
        assertFalse(timeline.synced)
        assertEquals(plain.line, timeline.lines)
    }

    @Test
    fun splitsAttributedLayersUsingEachSingersOwnTextAndTiming() {
        val song = StructuredLyrics(
            "en", true, listOf(LyricLine("Solo (Echo)", 1000, 4000), LyricLine("Next", 5000)),
            agents = listOf(LyricAgent("1", "main"), LyricAgent("2", "bg")),
            cueLine = listOf(
                LyricCueLine(0, "Solo", listOf(LyricCue(1000, 0, 3, "Solo", 3500)), agentId = "1"),
                LyricCueLine(0, "Echo", listOf(LyricCue(2100, 0, 3, "Echo", 4000)), agentId = "2"),
            ),
        )
        val translation = StructuredLyrics("fr", true, listOf(LyricLine("Seul", 1008)), kind = "translation")
        val timeline = lyricTimeline(song, translation)
        assertEquals(listOf("Solo", "Echo", "Next"), timeline.lines.map { it.value })
        assertEquals(3500, timeline.rows[0].end)
        assertEquals("Seul", timeline.rows[0].companion)
        assertNull(timeline.rows[1].companion)
        assertTrue(timeline.lines[1].sparrowBackground)
        assertEquals(0, timeline.anchors[1])
        assertEquals(SungRange(0, 4, 2100, 4000), timeline.rows[1].ranges.single())
    }

    @Test
    fun simultaneousLinesEndTogetherAndInstantMarkersStayInstantaneous() {
        val timeline = lyricTimeline(StructuredLyrics("en", true, listOf(
            LyricLine("One", 500), LyricLine("Two", 500), LyricLine("Marker", 2000, 2000),
            LyricLine("Coda", 7200, 9100),
        )))
        assertEquals(listOf(2000L, 2000L, 2000L), timeline.rows.take(3).map { it.end })
        assertEquals(0, timeline.anchors[1])
        assertTrue(timeline.rows[3].interlude)
        assertEquals(3, activeLyricLine(timeline.lines, 4800.0, 0))
    }

    @Test
    fun highlightAdvancesWithinOneSyllableFreezesAndRewindsOnSeek() {
        val time = mutableStateOf(200.0)
        val row = LyricRow(LyricLine("MMMMMM", 0, 2000), 2000, listOf(SungRange(0, 6, 0, 2000)))
        ImageComposeScene(280, 80) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                KaraokeText(row, time, 0, TextStyle(fontSize = 32.sp))
            }
        }.use { scene ->
            fun whitePixels(): Int = scene.render().use { image ->
                val pixels = image.toComposeImageBitmap().toPixelMap()
                (0 until 280).sumOf { x -> (0 until 80).count { y -> pixels[x, y].red > .8f } }
            }
            whitePixels()
            val before = whitePixels()
            time.value = 1700.0
            val lit = whitePixels()
            assertTrue(lit > before + 100, "Highlight did not move: $before → $lit")
            assertEquals(lit, whitePixels())
            time.value = 200.0
            assertEquals(before, whitePixels())
        }
    }

    @Test
    fun mixedDirectionTextUsesTheSameParagraphForEveryAnimationFrame() {
        val time = mutableStateOf(0.0)
        val text = "שלום moon مرحبا"
        val row = LyricRow(LyricLine(text, 0, 2000), 2000, listOf(SungRange(0, text.length, 0, 2000)))
        ImageComposeScene(134, 156) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                KaraokeText(row, time, 0, TextStyle(fontSize = 25.sp))
            }
        }.use { scene ->
            repeat(3) { scene.render().close() }
            fun brightPixels(at: Double): Int {
                time.value = at
                return scene.render().use { image ->
                    val pixels = image.toComposeImageBitmap().toPixelMap()
                    (0 until 134).sumOf { x -> (0 until 156).count { y -> pixels[x, y].red > .8f } }
                }
            }
            val first = brightPixels(0.0)
            val mid = brightPixels(1000.0)
            val end = brightPixels(2000.0)
            assertTrue(first < mid && mid < end, "Expected progressive fill, got $first, $mid, $end")
            assertEquals(mid, brightPixels(1000.0))
        }
    }

    @Test
    fun tappingALineAccountsForOffsetAndManualScrollingSuspendsFollow() {
        val timeline = lyricTimeline(StructuredLyrics("en", true, List(30) { LyricLine("Line $it", 1000L * (it + 1)) }))
        val position = mutableStateOf(1100.0)
        var seek = -1L
        var browsing = false
        ImageComposeScene(360, 400) {
            LyricLines(timeline, position, 125, true, true, emptyList(), Modifier.fillMaxSize(),
                { browsing = true }, { seek = it })
        }.use { scene ->
            repeat(3) { scene.render().close() }
            val point = Offset(60f, 150f)
            scene.sendPointerEvent(PointerEventType.Press, point, type = PointerType.Touch)
            scene.sendPointerEvent(PointerEventType.Release, point, type = PointerType.Touch)
            assertEquals(875L, seek)
            scene.sendPointerEvent(PointerEventType.Press, point, type = PointerType.Touch)
            scene.sendPointerEvent(PointerEventType.Move, Offset(60f, 100f), type = PointerType.Touch)
            scene.sendPointerEvent(PointerEventType.Move, Offset(60f, 50f), type = PointerType.Touch)
            scene.sendPointerEvent(PointerEventType.Release, Offset(60f, 50f), type = PointerType.Touch)
            assertTrue(browsing)
        }
    }

    @Test
    fun rendersWrappedLyricsAndResizesAcrossPlaybackJumps() {
        val text = "Streetlights on the water"
        val main = StructuredLyrics("en", true, listOf(
            LyricLine("We left the station", 5000, 8500),
            LyricLine("Two voices on the wire", 9000, 12300),
            LyricLine(text, 13000, 17000),
            LyricLine("And the river opens wide", 18000, 21500),
            LyricLine("From the bridge I see the city", 22000, 26000),
            LyricLine("City lights", 24000, 27500, true),
            LyricLine("As the morning starts to rise", 28500, 32000),
            LyricLine("One more crossing", 36000, 40000),
        ), cueLine = listOf(LyricCueLine(2, text, listOf(
            LyricCue(13000, 0, 11, "Streetlights", 15000),
            LyricCue(15000, 13, 14, "on", 15500),
            LyricCue(15500, 16, 18, "the", 16000),
            LyricCue(16000, 20, 24, "water", 17000),
        ))))
        val timeline = lyricTimeline(main)
        val time = mutableStateOf(5300.0)
        for (width in listOf(260, 360, 540)) {
            ImageComposeScene(width, 460) {
                Box(Modifier.fillMaxSize().background(Color(0xff182638))) {
                    LyricLines(timeline, time, 0, true, false, listOf(LyricCredit("Lyrics provider")),
                        Modifier.fillMaxSize(), {}, {})
                }
            }.use { scene ->
                time.value = 5300.0
                var frame = 0L
                fun render() = scene.render(1_000_000_000 + frame++ * 16_000_000L)
                repeat(4) { render().close() }
                time.value = 14200.0
                repeat(36) { render().close() }
                render().use { image ->
                    val pixels = image.toComposeImageBitmap().toPixelMap()
                    assertTrue((100..300).any { y -> (0 until width).any { x -> pixels[x, y].red > .9f } })
                    System.getenv("SPARROW_LYRICS_PREVIEW")?.let { folder ->
                        image.encodeToData()?.use { java.io.File(folder, "lyrics-$width.png").writeBytes(it.bytes) }
                    }
                }
                for (t in listOf(16400.0, 24000.0, 1200.0, 36500.0)) {
                    time.value = t
                    repeat(3) { render().close() }
                }
            }
        }
    }
}
