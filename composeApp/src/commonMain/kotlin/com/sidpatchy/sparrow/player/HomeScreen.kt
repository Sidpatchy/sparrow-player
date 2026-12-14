package com.sidpatchy.sparrow.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.extensions.RecentPlay
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlin.time.Clock
import kotlin.time.Instant

@Composable
internal fun HomeScreen(c: PlayerController, client: OpenSubsonicClient) {
    var chooseStation by remember(client) { mutableStateOf(false) }
    val prefs = c.music.preferences
    val stations = (c.home.savedStations + c.home.stations).distinctBy(RadioStation::key)
    val featured = c.currentStation ?: c.home.savedStations.firstOrNull { it.key == RadioStation.Personal.key }
        ?: RadioStation.Personal
    val playableRadio = c.cachedStationTracks(featured)
    val ready = if (c.currentStation == null) playableRadio.sumOf { it.duration * 1_000L } else {
        val queued = c.queue.mapTo(mutableSetOf()) { it.id }
        c.offlineQueueMs + playableRadio.filterNot { it.id in queued }.sumOf { it.duration * 1_000L }
    }
    val radioVisible = c.queueRadioAvailable || playableRadio.isNotEmpty() || c.currentStation != null
    val presets = c.radioPresets.filter { !c.offline || c.cachedStationTracks(it).isNotEmpty() }
    val showResume = c.canResumeCachedQueue || !c.offline && c.current != null && !c.queueFinished

    if (chooseStation) RadioChooser(c, client) { chooseStation = false }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = browseContentPadding(15.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        for (section in (prefs.homeSections + HomeSection.entries).distinct() - prefs.hiddenHomeSections) {
            when (section) {
                HomeSection.Radio -> if (radioVisible) item(key = section.name) {
                    RadioFeature(c, client, featured, ready) {
                        chooseStation = true
                    }
                    if (c.canUndoRadio) TextButton(onClick = { c.undoRadio() }) { Text("Undo radio") }
                }
                HomeSection.RecentPlays -> {
                    item(key = section.name) {
                        HomeHeading(section.label, if (c.home.plays.isNotEmpty()) "See all" else null) {
                            c.navigate("Recent Plays")
                        }
                    }
                    if (c.home.plays.isEmpty()) item {
                        Text("Your listening history will appear here.", color = Muted, fontSize = 14.sp)
                    } else items(c.home.plays.take(5)) { RecentPlayRow(c, client, it) }
                }
                HomeSection.JumpBackIn -> if (showResume || c.home.collections.isNotEmpty() || stations.isNotEmpty()) {
                    item(key = section.name) { HomeHeading(section.label) }
                    item {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (showResume) item {
                                HomeTile(client, "Resume queue", c.current?.coverArt, c.current?.title.orEmpty()) {
                                    if (!c.playing) c.togglePlayback() else c.expanded = true
                                }
                            }
                            items(c.home.collections, key = { it.collection.key }) { resume ->
                                HomeTile(client, resume.collection.title, resume.collection.cover,
                                    if (resume.completed) "Play again" else "Resume · ${duration(resume.position)}",
                                    enabled = !c.offline || resume.trackIds.drop(resume.index).any { it in c.music.library.copies },
                                ) { c.resumeCollection(resume) }
                            }
                            items(stations, key = RadioStation::key) { station ->
                                HomeTile(client, station.name, station.cover,
                                    if (c.home.savedStations.any { it.key == station.key }) "Saved station" else "Radio",
                                    enabled = c.queueRadioAvailable || c.cachedStationTracks(station).isNotEmpty(),
                                ) { c.startStation(station) }
                            }
                        }
                    }
                }
                HomeSection.MadeForYou -> if (presets.isNotEmpty() && radioVisible) {
                    item(key = section.name) { HomeHeading(section.label) }
                    item {
                        val covers = radioCovers(c)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(presets, key = RadioStation::key) { station ->
                                HomeTile(client, station.name, covers.getOrNull(presets.indexOf(station)), station.subtitle) {
                                    c.startStation(station)
                                }
                            }
                        }
                    }
                }
                HomeSection.RecentlyAdded -> if (!c.offline && c.recentlyAdded.isNotEmpty()) {
                    item(key = section.name) { HomeHeading(section.label) }
                    item {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(c.recentlyAdded.distinctBy { it.sparrowAlbumGroupId ?: it.id }.take(12)) {
                                AlbumTile(c, client, it, Modifier.width(140.dp))
                            }
                        }
                    }
                }
            }
        }
        c.stationStartIssue?.takeIf { !c.playing }?.let { message ->
            item { Text(message, color = Muted, fontSize = 14.sp) }
        }
    }
}

@Composable
private fun RadioFeature(
    c: PlayerController, client: OpenSubsonicClient, station: RadioStation, ready: Long, choose: () -> Unit,
) {
    val covers = (listOfNotNull(station.cover) + radioCovers(c)).distinct().take(4)
    val isCurrent = c.currentStation?.key == station.key
    val loading = c.startingStation?.key == station.key
    val action = when {
        loading -> "Finding music…"
        isCurrent && c.playing -> "Now playing"
        isCurrent && !c.queueFinished -> "Resume"
        else -> "Play"
    }
    val palette = LocalPalette.current
    Box(Modifier.fillMaxWidth().height(190.dp).clip(RoundedCornerShape(14.dp)).background(palette.accent.copy(alpha = .24f))) {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
            covers.forEach { cover -> Art(client, cover, Modifier.weight(1f).fillMaxHeight()) }
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
            0f to Color.Black.copy(alpha = .13f), .40f to Color.Black.copy(alpha = .48f),
            1f to Color(0xF0141414),
        )))
        Box(Modifier.align(Alignment.TopEnd).padding(8.dp)) {
            Control(Res.drawable.ic_tune, "Find or tune a station", onClick = choose)
        }
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(16.dp)) {
            Text(station.name, fontSize = 31.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (ready > 0) "${offlineTime(ready)} ready offline" else station.subtitle,
                fontSize = 14.sp, color = Color.White.copy(alpha = .82f))
            Spacer(Modifier.height(9.dp))
            FlatButton(action, {
                when {
                    isCurrent && c.playing -> c.expanded = true
                    isCurrent && !c.queueFinished -> c.togglePlayback()
                    else -> c.startStation(station)
                }
            }, enabled = !loading && (c.queueRadioAvailable || ready > 0 || isCurrent && !c.queueFinished), primary = true)
        }
    }
}

private fun radioCovers(c: PlayerController) =
    (c.home.plays.mapNotNull { it.track?.coverArt } + c.music.library.readyRadio.mapNotNull { it.coverArt } +
        c.recentlyAdded.mapNotNull { it.coverArt }).distinct().take(4)

@Composable
private fun HomeHeading(title: String, actionLabel: String? = null, action: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        if (actionLabel != null) TextButton(onClick = action) { Text(actionLabel) }
    }
}

@Composable
private fun HomeTile(
    client: OpenSubsonicClient, title: String, cover: String?, detail: String, enabled: Boolean = true, play: () -> Unit,
) {
    Column(Modifier.width(140.dp).clip(RoundedCornerShape(8.dp)).clickable(enabled = enabled, role = Role.Button, onClick = play)) {
        Box(Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(8.dp)), contentAlignment = Alignment.BottomEnd) {
            Art(client, cover, Modifier.fillMaxSize())
            if (enabled) Box(Modifier.padding(8.dp).size(28.dp).background(Color.Black.copy(alpha = .70f), CircleShape),
                contentAlignment = Alignment.Center) {
                Symbol(Res.drawable.ic_play_arrow, null, Modifier.size(17.dp))
            }
        }
        Text(title, Modifier.padding(top = 6.dp), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(if (enabled) detail else "Unavailable offline", color = Muted, fontSize = 12.sp,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun RecentPlaysScreen(c: PlayerController, client: OpenSubsonicClient) {
    val byDay = remember(c.home.plays) {
        c.home.plays.groupBy { Instant.fromEpochMilliseconds(it.playedAt).toString().substringBefore('T') }
    }
    LazyColumn(contentPadding = browseContentPadding(15.dp)) {
        if (byDay.isEmpty()) item { Text("Your listening history will appear here.", color = Muted) }
        for ((day, plays) in byDay) {
            item(key = day) { HomeHeading(day) }
            items(plays) { RecentPlayRow(c, client, it, showContext = true) }
        }
    }
}

@Composable
private fun RecentPlayRow(c: PlayerController, client: OpenSubsonicClient, play: RecentPlay, showContext: Boolean = false) {
    val track = play.track
    val available = track != null && (!c.offline || c.music.availableQuality(track) != null)
    val artist = (if (LocalRomanizedArtists.current) play.sparrowRomanizedArtist else null)
        ?: play.artist ?: track?.displayArtist.orEmpty()
    Row(Modifier.fillMaxWidth().heightIn(min = 55.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clickable(enabled = available, role = Role.Button) { track?.let { c.play(listOf(it)) } }
            .padding(vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Art(client, track?.coverArt, Modifier.size(44.dp).clip(RoundedCornerShape(5.dp)))
            Column(Modifier.weight(1f)) {
                Text(play.title ?: track?.title ?: "Unknown track", maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOf(artist, relativePlayTime(play.playedAt)).filter(String::isNotBlank).joinToString(" · "),
                    color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (showContext) (c.home.playContexts[play.playedAt] ?: play.album)?.takeIf(String::isNotBlank)?.let {
                    Text(it, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (track != null && available) TrackActionsButton(c, track, showNavigation = true)
    }
}

private fun relativePlayTime(time: Long): String {
    val minutes = ((Clock.System.now().toEpochMilliseconds() - time) / 60_000).coerceAtLeast(0)
    return when {
        minutes < 1 -> "Just now"
        minutes < 60 -> "$minutes min ago"
        minutes < 1440 -> "${minutes / 60} hr ago"
        minutes < 2880 -> "Yesterday"
        else -> "${minutes / 1440} days ago"
    }
}
