package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.extensions.Waveform
import com.sidpatchy.sparrow.opensubsonic.Track

/** The delivery target describes a transcode; the track and waveform describe the original. */
internal fun playbackQualityLabel(track: Track, quality: DownloadQuality?, waveform: Waveform?): String? {
    if (quality != null && quality.format != "original") {
        return quality.kbps.takeIf { it > 0 }?.let { "$it kbps" }
    }
    val rate = waveform?.samplingRate?.takeIf { it > 0 } ?: track.samplingRate?.takeIf { it > 0 }
    val depth = waveform?.bitDepth?.takeIf { it > 0 } ?: track.bitDepth?.takeIf { it > 0 }
    val bitrate = track.bitRate?.takeIf { it > 0 }
    if (bitrate != null && track.prefersBitrate(bitrate, rate, depth)) return "$bitrate kbps"
    return when {
        rate != null && depth != null -> "${rate / 1000.0} / $depth"
        rate != null -> "${rate / 1000.0}"
        depth != null -> "$depth-bit"
        else -> null
    }
}

private fun Track.prefersBitrate(kbps: Int, rate: Int?, depth: Int?): Boolean {
    val mime = contentType.orEmpty().lowercase()
    val format = suffix?.trim()?.removePrefix(".")?.lowercase()?.takeIf { it.isNotEmpty() }
        ?: mime.substringBefore(';').trim().substringAfter('/').removePrefix("x-")
    return when (format) {
        "mp3", "mp2", "mpeg", "mpga", "aac", "aacp", "opus", "vorbis", "mpc", "ac3", "eac3",
        "amr", "speex", "spx" -> true
        // M4A can contain ALAC and Ogg can contain FLAC. Prefer an explicit codec
        // over a bit depth, which some servers also report for decoded lossy files.
        "m4a", "m4b", "mp4", "ogg", "oga", "webm", "wma", "ms-wma" -> when {
            "alac" in mime || "flac" in mime -> false
            "mp4a.40" in mime || "aac" in mime || "opus" in mime || "vorbis" in mime -> true
            depth != null -> false
            // Sparrow's M4A reader can report the decoded PCM rate for ALAC
            // without a bit depth. At 16-bit mono rates or above, keep the
            // known sample rate instead of presenting that number as AAC.
            format == "m4a" || format == "m4b" || format == "mp4" ->
                rate == null || kbps < rate * 16L / 1000
            else -> true
        }
        else -> false
    }
}
