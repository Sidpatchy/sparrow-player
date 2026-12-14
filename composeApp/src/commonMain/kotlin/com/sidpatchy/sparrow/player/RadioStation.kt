package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.Album
import com.sidpatchy.sparrow.opensubsonic.Artist
import com.sidpatchy.sparrow.opensubsonic.Playlist
import com.sidpatchy.sparrow.opensubsonic.Track
import kotlinx.serialization.Serializable

@Serializable
internal enum class HomeSection(val label: String) {
    Radio("Radio"),
    MadeForYou("Pinned mixes"),
    Playlists("Playlists"),
    JumpBackIn("Continue Listening"),
    RecentPlays("Recent Plays"),
    Discovery("From Your Collection"),
    RecentlyAdded("Recently Added"),
}

@Serializable
internal enum class RadioVariety(val label: String) {
    Close("Stay close"),
    Balanced("Balanced"),
    Explore("Explore"),
}

@Serializable
internal data class RadioStation(
    val key: String = "personal",
    val title: String = "Your Radio",
    val trackId: String? = null,
    val artistId: String? = null,
    val cover: String? = null,
    val variety: RadioVariety = RadioVariety.Balanced,
    val artistGap: Int = 2,
    val preset: String? = null,
    val customName: String? = null,
    val referenceTrackIds: List<String> = emptyList(),
    val excludedTrackIds: List<String> = emptyList(),
) {
    val name get() = customName ?: title
    val subtitle get() = when (preset ?: key) {
        "personal" -> "Familiar favourites and discoveries"
        "comfort" -> "Favourites and familiar songs"
        "release" -> "Turn up the intensity"
        "unwind" -> "A gentler selection"
        "focus" -> "Steady energy"
        "pool" -> "Only your selections"
        "repeat" -> "Music you've been coming back to"
        "rediscover" -> "Old favourites worth another listen"
        "deepCuts" -> "The corners of your library you rarely hear"
        "explore" -> "A little farther from your usual listening"
        else -> "From your library"
    }

    companion object {
        val Personal = RadioStation()
        val Comfort = RadioStation("comfort", "Comfort", variety = RadioVariety.Close, preset = "comfort")
        val Release = RadioStation("release", "Let It Out", variety = RadioVariety.Close, preset = "release")
        val Mixes = listOf(Comfort, Release, RadioStation("unwind", "Unwind", preset = "unwind"),
            RadioStation("focus", "Focus", variety = RadioVariety.Close, preset = "focus"))
        val Explore = RadioStation("explore", "Explore", variety = RadioVariety.Explore)
        val Presets = listOf(
            RadioStation("rediscover", "Rediscover", preset = "rediscover"),
            RadioStation("deepCuts", "Deep Cuts", preset = "deepCuts"),
            RadioStation("repeat", "On Repeat", variety = RadioVariety.Close, preset = "repeat"),
            Explore,
        )
        val Queue = RadioStation("queue", "Queue Radio")

        fun fromTrack(track: Track) =
            RadioStation("track:${track.id}", "${track.title} Radio", trackId = track.id, cover = track.coverArt)

        fun fromArtist(artist: Artist) =
            RadioStation("artist:${artist.id}", "${artist.name} Radio", artistId = artist.id, cover = artist.coverArt)

        fun fromCollection(collection: ListeningCollection, tracks: List<Track>) =
            tracks.firstOrNull()?.let { track ->
                val samples = minOf(tracks.size, 12)
                val referenceTracks = List(samples) { tracks[it * tracks.size / samples].id }.distinct()
                RadioStation(collection.key, "${collection.title} Radio", trackId = track.id, cover = collection.cover,
                    referenceTrackIds = referenceTracks)
            }
    }
}

@Serializable
internal data class MixSettings(
    val saved: List<RadioStation> = emptyList(),
    val pinned: List<String> = listOf("comfort", "release"),
    val playlists: List<String> = emptyList(),
    val defaultKey: String = "personal",
)

@Serializable
internal data class ListeningCollection(
    val key: String,
    val title: String,
    val cover: String? = null,
) {
    companion object {
        fun album(album: Album) = ListeningCollection("album:${album.id}", album.name, album.coverArt)
        fun playlist(list: Playlist) =
            ListeningCollection("playlist:${list.id}", list.name, list.entry.firstOrNull()?.coverArt)
    }
}

@Serializable
internal data class CollectionResume(
    val collection: ListeningCollection,
    val trackId: String,
    val index: Int,
    val position: Long,
    val trackIds: List<String>,
    val completed: Boolean = false,
)
