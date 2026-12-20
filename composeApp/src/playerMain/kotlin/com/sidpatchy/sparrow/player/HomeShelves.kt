package com.sidpatchy.sparrow.player

/** Resolve the listener's shelf order, pins and resumable collections once for both layouts. */
internal class HomeShelves(c: PlayerController) {
    private val prefs = c.music.preferences
    private val anchor = c.home.albumAnchor
    val featured = c.personalStation
    private val playableRadio = c.cachedStationTracks(featured)
    val ready = playableRadio.sumOf { it.duration * 1_000L }
    private val radioVisible = c.queueRadioAvailable || playableRadio.isNotEmpty() || c.currentStation != null
    val resumes = c.home.collections.filter {
        !it.completed && (it.index > 0 || it.position >= 15_000) && it.collection != c.listeningCollection &&
            (!c.offline || it.trackId in c.music.library.copies)
    }
    val playlists = (if (c.offline) c.music.library.downloadedPlaylists else c.home.playlists)
        .sortedBy { list -> c.home.pinnedPlaylists.indexOf(list.id).takeIf { it >= 0 } ?: Int.MAX_VALUE }
    private val added = if (c.offline) c.music.library.downloadedAlbums else c.recentlyAdded
    private val resumeIds = resumes.map { it.collection.key }.toSet()
    val recent = added.distinctBy { it.sparrowAlbumGroupId ?: it.id }.filterNot { "album:${it.id}" in resumeIds }.take(12)
    val discoveries = if (c.offline) emptyMap() else run {
        val used = mutableSetOf<String>()
        if (HomeSection.RecentlyAdded !in prefs.hiddenHomeSections) recent.mapTo(used) { it.sparrowAlbumGroupId ?: it.id }
        c.home.selections.mapValues { (_, albums) ->
            albums.filter { "album:${it.id}" !in resumeIds && used.add(it.sparrowAlbumGroupId ?: it.id) }
        }.filterValues { it.isNotEmpty() }
    }
    val sections = ((prefs.homeSections + HomeSection.entries).distinct() - prefs.hiddenHomeSections).filter {
        when (it) {
            HomeSection.Radio -> radioVisible
            HomeSection.RecentPlays -> c.home.plays.isNotEmpty()
            HomeSection.Playlists -> playlists.isNotEmpty()
            HomeSection.JumpBackIn -> resumes.isNotEmpty()
            HomeSection.MadeForYou -> c.pinnedMixes.isNotEmpty() && radioVisible
            HomeSection.Discovery -> discoveries.isNotEmpty()
            HomeSection.RecentlyAdded -> recent.isNotEmpty()
        }
    }

    fun discoveryTitle(key: String) = when (key) {
        "rediscover" -> "Worth another listen"
        "repeat" -> "On repeat"
        "similar" -> "Because you listened to ${anchor?.name.orEmpty()}"
        "era" -> "More from the ${((anchor?.year ?: 0) / 10) * 10}s"
        else -> "Still unexplored"
    }
}
