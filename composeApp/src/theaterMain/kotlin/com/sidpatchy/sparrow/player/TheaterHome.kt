package com.sidpatchy.sparrow.player

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.opensubsonic.*
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*

@Composable
internal fun TheaterHome(nav: TheaterNavigation, client: OpenSubsonicClient) {
    val c = nav.player
    val shelves = HomeShelves(c)
    val radio = HomeSection.Radio in shelves.sections
    val pinned = HomeSection.MadeForYou in shelves.sections
    val recent = c.home.plays.mapNotNull { it.track }.distinctBy { it.id }.take(16)
    val stations = buildList {
        if (radio) add(shelves.featured)
        if (pinned) addAll(c.pinnedMixes)
        if (radio && c.queueRadioAvailable) addAll(c.mixChoices.filterNot { it in c.pinnedMixes })
    }.distinctBy { it.key }.filter { c.queueRadioAvailable || c.cachedStationTracks(it).isNotEmpty() }
    val sections = shelves.sections.filter {
        when (it) {
            HomeSection.Radio -> stations.isNotEmpty()
            HomeSection.MadeForYou -> !radio && stations.isNotEmpty()
            HomeSection.RecentPlays -> recent.isNotEmpty()
            else -> true
        }
    }
    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        for (section in sections) {
            when (section) {
                HomeSection.Radio, HomeSection.MadeForYou -> {
                    shelf(section.name, section.label, stations, { it.key }) { station ->
                        MixTile(nav, station)
                    }
                }
                HomeSection.JumpBackIn -> shelf(section.name, section.label, shelves.resumes, { it.collection.key }) {
                    TheaterTile(client, "resume:${it.collection.key}", it.collection.cover, it.collection.title,
                        "Track ${it.index + 1} · ${duration(it.position)}") {
                        c.resumeCollection(it)
                        nav.nowPlaying()
                    }
                }
                HomeSection.RecentPlays -> shelf(section.name, section.label, recent, { it.id }) { track ->
                    TheaterTile(client, "recent:${track.id}", track.coverArt, track.title, track.displayArtist) {
                        c.play(recent, recent.indexOf(track))
                        nav.nowPlaying()
                    }
                }
                HomeSection.Playlists -> shelf(section.name, section.label, shelves.playlists, { it.id }) {
                    TheaterPlaylist(c, client, it)
                }
                HomeSection.Discovery -> for ((key, albums) in shelves.discoveries.entries.take(2)) {
                    shelf("discovery:$key", shelves.discoveryTitle(key), albums, { it.id }) {
                        TheaterAlbum(c, client, it)
                    }
                }
                HomeSection.RecentlyAdded -> shelf(section.name, section.label, shelves.recent, { it.id }) {
                    TheaterAlbum(c, client, it)
                }
            }
        }
        if (sections.isEmpty()) {
            item {
                Column(Modifier.padding(TheaterGutter), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    TheaterTitle("Your music")
                    TheaterButton("library", "Browse library", icon = Res.drawable.ic_library_music) {
                        nav.select(TheaterTab.Library)
                    }
                }
            }
        }
    }
}

private fun <T> LazyListScope.shelf(
    id: String,
    title: String,
    values: List<T>,
    key: (T) -> String,
    tile: @Composable (T) -> Unit,
) {
    if (values.isEmpty()) return
    item(key = id) {
        Column {
            TheaterTitle(title, Modifier.padding(horizontal = TheaterGutter))
            LazyRow(
                contentPadding = PaddingValues(horizontal = TheaterGutter - 5.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(values, key = key) { tile(it) }
            }
        }
    }
}

private val mixColors = listOf(
    Color(0xFFB66B26), Color(0xFF5853AA), Color(0xFFAA3959), Color(0xFF177269),
    Color(0xFF425F9F), Color(0xFF8D507F),
)

@Composable
private fun MixTile(nav: TheaterNavigation, station: RadioStation) {
    val c = nav.player
    val selected = c.currentStation?.key == station.key
    val tint = mixColors[if (station.key == "personal") 0 else station.key.hashCode().mod(mixColors.size - 1) + 1]
    TheaterAction("mix:${station.key}", Modifier.width(208.dp), background = Color.Transparent, click = {
        c.instantPlay(station.key)
        nav.nowPlaying()
    }) {
        Column(Modifier.padding(5.dp).fillMaxWidth().heightIn(min = 116.dp)
            .background(Brush.linearGradient(listOf(tint, Color(0xFF211D28))), RoundedCornerShape(7.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Symbol(if (selected && c.playing) Res.drawable.ic_volume_up else Res.drawable.ic_play_arrow, null)
                if (station in c.pinnedMixes) Symbol(Res.drawable.ic_star, "Pinned", Modifier.size(16.dp))
            }
            Text(station.name, fontWeight = FontWeight.Bold, fontSize = 19.sp, color = TextPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(station.subtitle, fontSize = 12.sp, lineHeight = 15.sp, color = TextPrimary.copy(alpha = .90f),
                minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun TheaterAlbum(
    c: PlayerController, client: OpenSubsonicClient, album: Album, modifier: Modifier = Modifier.width(150.dp),
) {
    TheaterTile(client, "album:${album.id}", album.coverArt, album.name, album.displayArtist, modifier) {
        c.openAlbum(album)
    }
}

@Composable
internal fun TheaterPlaylist(
    c: PlayerController, client: OpenSubsonicClient, list: Playlist, modifier: Modifier = Modifier.width(150.dp),
) {
    val cover = list.sparrowCovers.firstOrNull() ?: list.entry.firstOrNull()?.coverArt
    TheaterTile(client, "playlist:${list.id}", cover, list.name, trackCount(list.songCount), modifier) {
        c.openPlaylist(list)
    }
}

internal fun trackCount(count: Int) = if (count == 1) "1 track" else "$count tracks"

@Composable
internal fun TheaterTile(
    client: OpenSubsonicClient,
    id: String,
    cover: String?,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier.width(150.dp),
    person: Boolean = false,
    click: () -> Unit,
) {
    TheaterAction(id, modifier, background = Color.Transparent, click = click) {
        Column(Modifier.fillMaxWidth().padding(5.dp)) {
            // The shared placeholder is light; keep it visible on a focused white tile.
            Art(client, cover, Modifier.fillMaxWidth().aspectRatio(1f)
                .clip(if (person) CircleShape else RoundedCornerShape(7.dp)).background(LocalPalette.current.mini), person)
            Text(title, Modifier.padding(top = 7.dp), fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
                lineHeight = 19.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = LocalContentColor.current.copy(alpha = .72f), fontSize = 13.sp,
                lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
