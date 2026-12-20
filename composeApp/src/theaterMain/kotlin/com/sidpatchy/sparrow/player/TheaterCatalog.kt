package com.sidpatchy.sparrow.player

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.opensubsonic.*
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

@Composable
private fun CatalogGrid(content: LazyGridScope.() -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(5),
        contentPadding = PaddingValues(start = TheaterGutter - 5.dp, end = TheaterGutter - 5.dp,
            top = 12.dp, bottom = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

private fun LazyGridScope.line(content: @Composable () -> Unit) {
    item(span = { GridItemSpan(maxLineSpan) }) { content() }
}

@Composable
internal fun TheaterCatalog(nav: TheaterNavigation, client: OpenSubsonicClient) {
    val c = nav.player
    val artist = c.selectedArtist
    val overview = c.overview
    val library = artist == null && c.page == "Library"
    val categories = listOf(
        Triple("Albums", overview?.albums, Res.drawable.ic_album),
        Triple("Artists", overview?.artists, Res.drawable.ic_person),
        Triple("Playlists", overview?.playlists, Res.drawable.ic_queue_music),
        Triple("Tracks", overview?.tracks, Res.drawable.ic_library_music),
        Triple("Favourites", overview?.favourites, Res.drawable.ic_star),
    )
    LaunchedEffect(library) { if (library) c.refreshLibraryCounts() }
    CatalogGrid {
        when {
            library -> {
                items(categories, key = { it.first }) { (title, count, icon) ->
                    TheaterAction("category:$title", Modifier.fillMaxWidth().height(98.dp), click = { c.navigate(title) }) {
                        Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.SpaceBetween) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Symbol(icon, null, tint = LocalContentColor.current)
                                if (count != null) Text(count.toString(), fontSize = 14.sp)
                            }
                            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                        }
                    }
                }
                val added = if (c.offline) c.music.library.downloadedAlbums else c.recentlyAdded
                if (added.isNotEmpty()) {
                    line { TheaterTitle(if (c.offline) "Downloaded albums" else "Recently added", Modifier.padding(5.dp)) }
                    albums(c, client, added)
                }
            }
            artist != null -> {
                line {
                    Row(Modifier.padding(5.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Art(client, artist.coverArt, Modifier.size(76.dp).clip(CircleShape), person = true)
                        TheaterTitle(artist.displayName, Modifier.weight(1f))
                        if (c.albums.isNotEmpty()) {
                            TheaterButton("play-artist", "Play", icon = Res.drawable.ic_play_arrow, initial = true) {
                                c.playArtists(listOf(artist))
                                nav.nowPlaying()
                            }
                        }
                        if (c.queueRadioAvailable && (c.albums.isNotEmpty() || !c.busy)) {
                            TheaterButton("artist-radio", "Artist radio") {
                                c.startStation(RadioStation.fromArtist(artist))
                                nav.nowPlaying()
                            }
                        }
                    }
                }
                albums(c, client, c.albums)
                if (c.albums.isEmpty()) emptyCatalog(c, "No albums for this artist.")
            }
            else -> {
                line { TheaterTitle(c.page, Modifier.padding(5.dp)) }
                when (c.page) {
                    "Artists" -> {
                        artists(c, client, c.artists)
                        if (c.artists.isEmpty()) emptyCatalog(c, "No artists yet.")
                    }
                    "Playlists" -> {
                        items(c.playlists, key = { it.id }) { TheaterPlaylist(c, client, it, Modifier.fillMaxWidth()) }
                        if (c.playlists.isEmpty()) emptyCatalog(c, "No playlists yet.")
                    }
                    "Tracks", "Favourites" -> {
                        tracks(nav, client, c.tracks)
                        if (c.moreTracks) line { NextPage(c, c.tracks.size, c::loadMoreTracks) }
                        if (c.tracks.isEmpty()) emptyCatalog(c, "No tracks here yet.")
                    }
                    else -> {
                        albums(c, client, c.albums)
                        if (c.moreAlbums) line { NextPage(c, c.albums.size, c::loadMoreAlbums) }
                        if (c.albums.isEmpty()) emptyCatalog(c, "No albums yet.")
                    }
                }
            }
        }
    }
}

@Composable
private fun NextPage(c: PlayerController, count: Int, load: () -> Unit) {
    val focus = LocalFocusManager.current
    LaunchedEffect(count) {
        snapshotFlow { c.busy }.first { !it }
        if (c.error == null) load()
    }
    // Remain reachable after the transient error message has disappeared.
    if (c.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    else TheaterButton("retry", "Load more") {
        focus.moveFocus(FocusDirection.Up)
        load()
    }
}

private fun LazyGridScope.emptyCatalog(c: PlayerController, label: String) {
    line {
        if (c.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        else Column(Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(label, color = TheaterSecondary)
            TheaterButton("back", "Back", icon = Res.drawable.ic_arrow_back, click = c::back)
        }
    }
}

private fun LazyGridScope.albums(c: PlayerController, client: OpenSubsonicClient, albums: List<Album>) {
    items(albums, key = { "album:${it.id}" }) { TheaterAlbum(c, client, it, Modifier.fillMaxWidth()) }
}

private fun LazyGridScope.artists(c: PlayerController, client: OpenSubsonicClient, artists: List<Artist>) {
    items(artists, key = { "artist:${it.id}" }) { artist ->
        // Search summaries can omit albumCount even for artists with releases.
        val detail = when (artist.albumCount) {
            0 -> "Artist"
            1 -> "1 album"
            else -> "${artist.albumCount} albums"
        }
        TheaterTile(client, "artist:${artist.id}", artist.coverArt, artist.displayName,
            detail, Modifier.fillMaxWidth(), person = true) { c.openArtist(artist) }
    }
}

private fun LazyGridScope.tracks(nav: TheaterNavigation, client: OpenSubsonicClient, tracks: List<Track>) {
    itemsIndexed(tracks, span = { _, _ -> GridItemSpan(maxLineSpan) }) { index, track ->
        TheaterTrack(client, track, index, track.id == nav.player.current?.id) {
            nav.player.play(tracks, index)
            nav.nowPlaying()
        }
    }
}

@Composable
internal fun TheaterSearch(nav: TheaterNavigation, client: OpenSubsonicClient) {
    val c = nav.player
    val focus = LocalFocusManager.current
    val destination = LocalTheaterFocus.current
    var query by remember { mutableStateOf(c.searchQuery) }
    var submitted by remember { mutableStateOf(false) }
    LaunchedEffect(query) {
        if (query != c.searchQuery) {
            delay(320)
            if (query != c.searchQuery) c.search(query)
        }
    }
    // The keyboard can submit before the debounced search has returned.
    // Wait for the new results to be laid out, and respect intervening navigation.
    LaunchedEffect(submitted, c.busy, c.searchQuery) {
        if (submitted && !c.busy && query == c.searchQuery) {
            withFrameNanos { }
            if (destination.editing && c.error == null) focus.moveFocus(FocusDirection.Down)
            submitted = false
        }
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().padding(horizontal = TheaterGutter)) {
            TheaterField("search", "Search artists, albums and tracks", query, { submitted = false; query = it },
                action = ImeAction.Search, initial = true) {
                submitted = true
                if (query != c.searchQuery) c.search(query)
            }
        }
        val result = c.searchResult
        key(c.searchQuery) {
            CatalogGrid {
                if (result.artist.isNotEmpty()) {
                    line { TheaterTitle("Artists", Modifier.padding(5.dp)) }
                    artists(c, client, result.artist)
                }
                if (result.album.isNotEmpty()) {
                    line { TheaterTitle("Albums", Modifier.padding(5.dp)) }
                    albums(c, client, result.album)
                }
                if (result.song.isNotEmpty()) {
                    line { TheaterTitle("Tracks", Modifier.padding(5.dp)) }
                    tracks(nav, client, result.song)
                }
                if (query.isNotBlank() && query == c.searchQuery && !c.busy && result == SearchResult())
                    line { Text("No results found.", Modifier.padding(5.dp), color = TheaterSecondary) }
            }
        }
    }
}

@Composable
internal fun TheaterCollection(nav: TheaterNavigation, client: OpenSubsonicClient) {
    val c = nav.player
    val album = c.selectedAlbum
    val list = c.selectedPlaylist
    val tracks = album?.song ?: list?.entry.orEmpty()
    val editions = c.selectedGroup?.edition.orEmpty()
    val playing = c.current?.id
    // Playlists can contain the same recording more than once.
    val currentIndex = if (playing == null) -1 else remember(tracks, playing, c.index) {
        c.index.takeIf { tracks.getOrNull(it)?.id == playing } ?: tracks.indexOfFirst { it.id == playing }
    }
    val cover = album?.coverArt ?: list?.sparrowCovers?.firstOrNull() ?: tracks.firstOrNull()?.coverArt
    fun play(start: Int, shuffle: Boolean = false) {
        if (album != null) c.playAlbum(album, start, shuffle)
        else if (list != null) c.playPlaylist(list, start, shuffle)
        nav.nowPlaying()
    }
    Row(Modifier.fillMaxSize().padding(horizontal = TheaterGutter), horizontalArrangement = Arrangement.spacedBy(37.dp)) {
        Column(Modifier.width(285.dp).verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Art(client, cover, Modifier.size(224.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Fit)
            Text(album?.name ?: list?.name.orEmpty(), fontSize = 24.sp, lineHeight = 28.sp,
                fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val detail = listOfNotNull(album?.displayArtist ?: list?.owner, album?.year, album?.displayVersion, trackCount(tracks.size))
                .joinToString(" · ")
            Text(detail, color = TheaterSecondary, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (album?.artistId != null) TheaterButton("artist", "View artist", icon = Res.drawable.ic_person) {
                c.openAlbumArtist(requireNotNull(album.artistId))
            }
            if (album != null && editions.size > 1) {
                TheaterTitle("Versions")
                for (edition in editions) {
                    val current = edition.id == album.id
                    TheaterButton("edition:${edition.id}", edition.version ?: edition.name, active = current) {
                        if (!current) c.chooseEdition(edition)
                    }
                }
            }
        }
        Column(Modifier.weight(1f)) {
            if (tracks.isNotEmpty()) {
                FlowRow(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TheaterButton("play", "Play", icon = Res.drawable.ic_play_arrow, initial = true) { play(0) }
                    TheaterButton("shuffle", "Shuffle", icon = Res.drawable.ic_shuffle) { play(0, true) }
                    var added by remember { mutableStateOf(false) }
                    if (added) LaunchedEffect(Unit) { delay(2000); added = false }
                    TheaterButton("append", if (added) "Added to queue" else "Add to queue",
                        icon = Res.drawable.ic_playlist_add, active = added) {
                        if (!added) {
                            c.append(tracks)
                            added = true
                        }
                    }
                    if (c.queueRadioAvailable) TheaterButton("collection-radio", "Radio") {
                        val collection = if (album != null) ListeningCollection.album(album)
                            else ListeningCollection.playlist(requireNotNull(list))
                        RadioStation.fromCollection(collection, tracks)?.let {
                            c.startStation(it)
                            nav.nowPlaying()
                        }
                    }
                }
                LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)) {
                    itemsIndexed(tracks) { index, track ->
                        TheaterTrack(client, track, index, index == currentIndex, showCover = album == null) { play(index) }
                    }
                }
            } else {
                TheaterTitle("No tracks here yet.")
                TheaterButton("back", "Back", click = c::back)
            }
        }
    }
}

@Composable
internal fun TheaterTrack(
    client: OpenSubsonicClient,
    track: Track,
    index: Int,
    current: Boolean,
    showCover: Boolean = true,
    click: () -> Unit,
) {
    // Include the position: an album or a queue may contain the same recording twice.
    TheaterAction("track:$index:${track.id}", Modifier.fillMaxWidth(), click = click) { focused ->
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val secondary = LocalContentColor.current.copy(alpha = .72f)
            if (showCover) Art(client, track.coverArt, Modifier.size(39.dp).clip(RoundedCornerShape(5.dp))
                .background(LocalPalette.current.mini))
            else Text("${index + 1}", Modifier.width(26.dp), fontSize = 14.sp, color = secondary)
            Column(Modifier.weight(1f)) {
                Text(track.title, fontSize = 16.sp, lineHeight = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (current && !focused) TheaterGold else LocalContentColor.current, fontWeight = FontWeight.SemiBold)
                Text(track.displayArtist, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = secondary)
            }
            if (current) Symbol(Res.drawable.ic_volume_up, "Current track", Modifier.size(18.dp),
                if (focused) LocalContentColor.current else TheaterGold)
            Text(duration(track.duration * 1000L), fontSize = 14.sp, color = secondary)
        }
    }
}
