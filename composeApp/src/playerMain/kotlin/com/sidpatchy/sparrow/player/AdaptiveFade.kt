package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.Track
import kotlin.math.ceil

internal fun sharesAlbum(from: Track, to: Track): Boolean {
    if (from.albumId != null && to.albumId != null) return from.albumId == to.albumId
    return from.album.isNotBlank() && from.album.equals(to.album, ignoreCase = true)
}

internal fun adaptiveFadeMs(
    from: Track,
    to: Track,
    outgoing: List<Float>,
    incoming: List<Float>,
): Long {
    if (from.id == to.id || sharesAlbum(from, to) ||
        from.duration < 20 || to.duration < 20 || outgoing.size < 16 || incoming.size < 16
    ) return 0

    // The server measures a normalized RMS envelope. A quiet edge can overlap, but two
    // loud edges (or a wholly silent edge) give us no reason to mix the recordings.
    fun quietEdge(levels: List<Float>, duration: Int, atEnd: Boolean): Long? {
        val window = ceil(5.0 * levels.size / duration).toInt().coerceIn(1, levels.size)
        val edge = if (atEnd) levels.takeLast(window).asReversed() else levels.take(window)
        val quiet = edge.takeWhile { it < .38f }
        if (quiet.size == edge.size && quiet.all { it < .025f }) return null
        return quiet.size * duration * 1_000L / levels.size
    }

    val tail = quietEdge(outgoing, from.duration, atEnd = true) ?: return 0
    val head = quietEdge(incoming, to.duration, atEnd = false) ?: return 0
    return when {
        tail >= 700 && head >= 700 -> (minOf(tail, head) + 500).coerceAtMost(5_000)
        tail >= 700 -> tail.coerceAtMost(2_500)
        head >= 700 -> head.coerceAtMost(1_500)
        else -> 0
    }
}
