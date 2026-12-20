package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.LyricAgent
import com.sidpatchy.sparrow.opensubsonic.LyricCueLine
import com.sidpatchy.sparrow.opensubsonic.LyricLine
import com.sidpatchy.sparrow.opensubsonic.LyricsList
import com.sidpatchy.sparrow.opensubsonic.StructuredLyrics

internal data class SungRange(val from: Int, val until: Int, val start: Long, val end: Long)

internal data class LyricRow(
    val line: LyricLine,
    val end: Long,
    val ranges: List<SungRange> = emptyList(),
    val companion: String? = null,
    val interlude: Boolean = false,
    val agent: LyricAgent? = null,
)

internal class LyricsTimeline(val rows: List<LyricRow>, val synced: Boolean) {
    val lines = rows.map { it.line }

    /** Keep the lead in focus while a backing part or a simultaneous line joins it. */
    val anchors = IntArray(rows.size).also { anchors ->
        var lead = 0
        rows.forEachIndexed { i, row ->
            val start = row.line.start ?: 0
            if (rows[lead].end <= start ||
                (!row.line.sparrowBackground && start != rows[lead].line.start)) lead = i
            anchors[i] = lead
        }
    }
}

internal fun LyricsList.mainLyrics(): StructuredLyrics? =
    structuredLyrics.asSequence()
        .filter { it.kind == "main" && it.line.any { line -> line.value.isNotBlank() } }
        .maxByOrNull { layer ->
            when {
                !layer.synced || layer.line.none { it.start != null } -> 0
                layer.cueLine.any { it.cue.isNotEmpty() } -> 2
                else -> 1
            }
        }

internal fun LyricsList.hasLyricsOrInstrumental() = sparrowInstrumental || mainLyrics() != null

/** OpenSubsonic offsets are positive when lyrics should appear earlier. */
internal fun activeLyricLine(lines: List<LyricLine>, position: Double, offset: Long): Int {
    val adjusted = position + offset
    var before = 0
    var after = lines.size
    while (before < after) {
        val middle = before + (after - before) / 2
        if (checkNotNull(lines[middle].start) <= adjusted) before = middle + 1 else after = middle
    }
    return before - 1
}

/** Translate inclusive UTF-8 ranges to Compose's UTF-16 indices once, without splitting a code point. */
private fun LyricCueLine.ranges(text: String, lineEnd: Long): List<SungRange> {
    if (value != null && value != text || cue.isEmpty()) return emptyList()
    val bytes = text.encodeToByteArray()
    fun boundary(i: Int) = i == bytes.size || bytes[i].toInt() and 0xc0 != 0x80
    var byte = 0
    var char = 0
    val ranges = ArrayList<SungRange>(cue.size)
    cue.forEachIndexed { i, segment ->
        val start = segment.byteStart
        val last = segment.byteEnd
        if (start < byte || last < start || last >= bytes.size || !boundary(start) || !boundary(last + 1) ||
            segment.start < 0 || segment.start < (ranges.lastOrNull()?.start ?: 0)) return emptyList()
        val from = char + bytes.decodeToString(byte, start).length
        val until = from + segment.value.length
        if (bytes.decodeToString(start, last + 1) != segment.value) return emptyList()
        val next = cue.getOrNull(i + 1)?.start ?: lineEnd
        val end = segment.end?.takeIf { it > segment.start }
            ?: next.takeIf { it > segment.start && it != Long.MAX_VALUE }
            ?: (segment.start + 700)
        if (segment.value.isNotBlank()) ranges.add(SungRange(from, until, segment.start, end))
        byte = last + 1
        char = until
    }
    return ranges
}

private data class VocalPart(
    val index: Int, val line: LyricLine, val cues: LyricCueLine? = null, val agent: LyricAgent? = null,
)

/** v2 permits multiple distinct cue texts to share the same combined v1 line. */
private fun StructuredLyrics.parts(timed: Boolean): List<VocalPart> {
    if (!timed) return line.mapIndexed { index, lyric -> VocalPart(index, lyric) }
    val byLine = cueLine.groupBy { it.index }
    val voices = agents.associateBy { it.id }
    return buildList {
        line.forEachIndexed { index, lyric ->
            val parts = byLine[index].orEmpty()
            val count = size
            for (part in parts) {
                val agent = voices[part.agentId]
                if (part.agentId != null && agent == null) continue
                val split = agent != null && parts.size > 1
                val start = part.start ?: (if (split) part.cue.firstOrNull()?.start else null) ?: lyric.start ?: continue
                val end = part.end ?: (if (split) part.cue.lastOrNull()?.end else null) ?: lyric.end
                val text = if (agent != null) part.value?.takeIf { it.isNotBlank() } ?: lyric.value else lyric.value
                add(VocalPart(index, LyricLine(text, start, end, lyric.sparrowBackground || agent?.role == "bg"),
                    part, agent))
            }
            if (size == count && lyric.start != null) add(VocalPart(index, lyric))
        }
    }.sortedWith(compareBy({ it.line.start }, { it.line.sparrowBackground }))
}

/** Preserve original indices for cues, and match secondary layers on the playback clock. */
internal fun lyricTimeline(main: StructuredLyrics, secondary: StructuredLyrics? = null): LyricsTimeline {
    val timed = main.synced && main.line.any { it.start != null }
    val ordered = main.parts(timed)
    val companions = secondary?.line.orEmpty()
    val byTime = if (secondary?.synced == true) companions.mapNotNull { line ->
        line.start?.let { it - secondary.offset to line.value }
    }.sortedBy { it.first } else emptyList()
    // Sidecars often round their timestamps differently (centiseconds vs milliseconds).
    fun companionAt(time: Long): String? {
        val index = byTime.binarySearch { it.first.compareTo(time) }
        if (index >= 0) return byTime[index].second
        val right = -index - 1
        return listOfNotNull(byTime.getOrNull(right - 1), byTime.getOrNull(right))
            .minByOrNull { kotlin.math.abs(it.first - time) }
            ?.takeIf { it.first in time - 150..time + 150 }?.second
    }
    val rows = ArrayList<LyricRow>(ordered.size)
    var vocalEnd = 0L
    // An overlapping background part should never truncate the lead's final word.
    val nextStarts = LongArray(ordered.size)
    var nextLead = Long.MAX_VALUE
    for (i in ordered.indices.reversed()) {
        val line = ordered[i].line
        // Simultaneous leads share an end when neither has an explicit end.
        nextStarts[i] = if (line.start == nextLead && i < ordered.lastIndex) nextStarts[i + 1] else nextLead
        if (!line.sparrowBackground && line.start != null) nextLead = line.start!!
    }
    ordered.forEachIndexed { i, (originalIndex, line, set, agent) ->
        val start = line.start
        val extra = when {
            secondary == null || line.sparrowBackground -> null
            timed && start != null && byTime.isNotEmpty() -> companionAt(start - main.offset)
            companions.size == main.line.size -> companions[originalIndex].value
            else -> null
        }
        if (!timed || start == null) {
            rows.add(LyricRow(line, Long.MAX_VALUE, companion = extra))
            return@forEachIndexed
        }
        val explicitEnd = (line.end ?: set?.cue?.lastOrNull()?.end)?.takeIf { it >= start }
        val next = nextStarts[i].takeIf { it > start } ?: Long.MAX_VALUE
        val end = explicitEnd ?: next
        if (start - vocalEnd >= 4_000 && vocalEnd >= 0 && line.value.isNotBlank()) {
            rows.add(LyricRow(LyricLine("", vocalEnd, start), start, interlude = true))
        }
        if (line.value.isBlank()) {
            if (next != Long.MAX_VALUE && next - start >= 4_000 && start >= vocalEnd) {
                rows.add(LyricRow(line, next, interlude = true))
            } else rows.add(LyricRow(line, end))
        } else {
            rows.add(LyricRow(line, end, set?.ranges(line.value, end).orEmpty(), extra, agent = agent))
        }
        if (end != Long.MAX_VALUE) vocalEnd = maxOf(vocalEnd, end)
        else vocalEnd = start
    }
    return LyricsTimeline(rows, timed)
}
