package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.extensions.Waveform
import com.sidpatchy.sparrow.opensubsonic.Track
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlaybackQualityTest {
    private val original = DownloadQuality("original")
    private val mp3 = Track("one", "Song", suffix = "mp3", bitRate = 320, samplingRate = 44100)
    private val wave = Waveform(emptyList(), samplingRate = 44100)

    @Test
    fun lossyOriginalsPreferBitrateEvenWithWaveformMetadata() {
        for (suffix in listOf("MP3", "mp2", "aac", "m4a", "ogg", "opus", "vorbis", "wma", "webm")) {
            assertEquals("320 kbps", playbackQualityLabel(mp3.copy(suffix = suffix), original, wave), suffix)
        }
        assertEquals("320 kbps", playbackQualityLabel(mp3, null, wave.copy(bitDepth = 16)))
        assertEquals("192 kbps", playbackQualityLabel(
            mp3.copy(suffix = null, contentType = "Audio/MPEG; charset=binary", bitRate = 192), original, null,
        ))
        assertEquals("320 kbps", playbackQualityLabel(
            mp3.copy(suffix = "", contentType = "application/ogg; codecs=opus"), original, wave,
        ))
        assertEquals("320 kbps", playbackQualityLabel(
            mp3.copy(suffix = "m4a", contentType = "audio/mp4; codecs=mp4a.40.2", bitDepth = 16), original, null,
        ))
    }

    @Test
    fun losslessTracksKeepSampleRateAndBitDepthIncludingAlacInM4a() {
        for (suffix in listOf("flac", "alac", "aiff", "wav", "m4a", "ogg")) {
            val track = mp3.copy(suffix = suffix, bitRate = 1024, bitDepth = 16)
            assertEquals("44.1 / 16", playbackQualityLabel(track, original, null), suffix)
        }
        val track = mp3.copy(suffix = "m4a", contentType = "audio/mp4; codecs=alac")
        assertEquals("44.1", playbackQualityLabel(track, original, wave))
        assertEquals("96.0 / 24", playbackQualityLabel(
            track.copy(contentType = "audio/mp4"), original, wave.copy(samplingRate = 96000, bitDepth = 24),
        ))
        assertEquals("24-bit", playbackQualityLabel(track.copy(samplingRate = null, bitDepth = 24), original, null))
    }

    @Test
    fun genericM4aDoesNotShowAlacPcmBitrateAsLossyQuality() {
        val track = mp3.copy(suffix = "m4a", contentType = "audio/mp4")
        assertEquals("192 kbps", playbackQualityLabel(track.copy(bitRate = 192), original, null))
        assertEquals("44.1", playbackQualityLabel(track.copy(bitRate = 705), original, null))
        assertEquals("44.1", playbackQualityLabel(track.copy(bitRate = 1411), original, null))
        assertEquals("96.0", playbackQualityLabel(
            track.copy(bitRate = 4608, samplingRate = 96000), original, null,
        ))
        assertEquals("768 kbps", playbackQualityLabel(
            track.copy(contentType = "audio/mp4; codecs=mp4a.40.2", bitRate = 768), original, null,
        ))
    }

    @Test
    fun transcodesShowTheDeliveryTargetEvenWhenTheSourceIsLossy() {
        assertEquals("128 kbps", playbackQualityLabel(mp3, DownloadQuality("opus", 128), wave))
        assertEquals("192 kbps", playbackQualityLabel(
            mp3.copy(suffix = "flac", bitDepth = 24), DownloadQuality("mp3", 192), wave,
        ))
    }

    @Test
    fun missingOrInvalidBitrateFallsBackToKnownSampleInformation() {
        assertEquals("44.1", playbackQualityLabel(mp3.copy(bitRate = null), original, wave))
        assertEquals("44.1", playbackQualityLabel(mp3.copy(bitRate = 0), null, wave.copy(samplingRate = 0)))
        assertNull(playbackQualityLabel(mp3.copy(bitRate = -1, samplingRate = 0), original, null))
        assertNull(playbackQualityLabel(mp3, DownloadQuality("opus", 0), wave))
    }
}
