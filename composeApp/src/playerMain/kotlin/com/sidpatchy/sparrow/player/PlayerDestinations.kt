package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.Album
import com.sidpatchy.sparrow.opensubsonic.Track

// The controller and its log recognise these destinations on every frontend,
// including when restoring a session saved by the regular desktop player.
internal val playerSettingsPages = setOf(
    "Settings", "Account", "Listener profile", "Source", "Playback", "Appearance",
    "Downloads & Cache", "Support", "About", "Debug log", "Automatic diagnostics",
)
internal val serverSettingsPages = setOf(
    "Server", "Server library", "Server Sonic", "Server metadata", "Server services",
    "Server player settings", "Server users", "Server diagnostics",
)
internal val chartPages =
    listOf("Top Artists", "Top Albums", "Top Tracks", "Top releases by year", "Listening activity")

internal enum class MetadataPage { Details, Tracks, Artwork, Match }

internal data class MetadataTarget(
    val scope: String,
    val id: String,
    val title: String,
    val subtitle: String = "",
    val coverArt: String? = null,
    val page: MetadataPage = MetadataPage.Details,
    val trackId: String? = null,
    val duration: Int = 0,
)

// Offline snapshots made before ratings and favourites were unified can still
// contain a standalone star. An explicit rating takes precedence.
internal val Track.ratingValue: Int
    get() = userRating ?: if (starred != null) 5 else 0

internal val Album.ratingValue: Int
    get() = userRating ?: if (starred != null) 5 else 0
