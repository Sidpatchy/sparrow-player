package com.sidpatchy.sparrow.player

internal fun DownloadQuality.preferenceValue(): String =
    if (format == "original") "original" else "$format:$kbps"

internal fun playbackQuality(value: String): DownloadQuality? {
    if (value == "original") return DownloadQuality("original")
    val format = value.substringBefore(':')
    val bitrate = value.substringAfter(':', "").toIntOrNull()
    return if (format in setOf("opus", "mp3") && bitrate in listOf(64, 96, 128, 160, 192, 256, 320))
        DownloadQuality(format, requireNotNull(bitrate))
    else null
}

internal fun DevicePreferences.sharedValues(): Map<String, String> =
    mapOf(
        "tabLabels" to tabLabels.toString(),
        "coverMotion" to coverMotion.toString(),
        "largeArtistCovers" to largeArtistCovers.toString(),
        "groupArtistReleases" to groupArtistReleases.toString(),
        "romanizedArtists" to romanizedArtists.toString(),
        "backgroundSaturation" to backgroundSaturation.toString(),
        "localPlaybackQuality" to localPlaybackQuality.preferenceValue(),
        "remotePlaybackQuality" to remotePlaybackQuality.preferenceValue(),
    )

internal fun DevicePreferences.withSharedValues(values: Map<String, String>): DevicePreferences =
    copy(
        tabLabels = values["tabLabels"]?.toBooleanStrictOrNull() ?: tabLabels,
        coverMotion = values["coverMotion"]?.toBooleanStrictOrNull() ?: coverMotion,
        largeArtistCovers =
            values["largeArtistCovers"]?.toBooleanStrictOrNull() ?: largeArtistCovers,
        groupArtistReleases =
            values["groupArtistReleases"]?.toBooleanStrictOrNull() ?: groupArtistReleases,
        romanizedArtists = values["romanizedArtists"]?.toBooleanStrictOrNull() ?: romanizedArtists,
        backgroundSaturation =
            values["backgroundSaturation"]?.toIntOrNull()?.coerceIn(0, 100) ?: backgroundSaturation,
        localPlaybackQuality =
            values["localPlaybackQuality"]?.let(::playbackQuality) ?: localPlaybackQuality,
        remotePlaybackQuality =
            values["remotePlaybackQuality"]?.let(::playbackQuality) ?: remotePlaybackQuality,
    )
