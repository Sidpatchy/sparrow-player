package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.extensions.Waveform
import com.sidpatchy.sparrow.opensubsonic.Track
import kotlin.io.encoding.Base64

internal fun decodeWaveform(track: Track): Waveform? {
    val data = track.sparrowWaveform ?: return null
    val bytes = runCatching { Base64.decode(data) }.getOrNull() ?: return null
    if (bytes.size != 608) return null
    fun levels(start: Int, end: Int) = (start until end).map { (bytes[it].toInt() and 255) / 255f }
    return Waveform(
        peak = levels(0, 96),
        samplingRate = track.samplingRate,
        bitDepth = track.bitDepth,
        loudness = levels(96, 608),
    )
}
