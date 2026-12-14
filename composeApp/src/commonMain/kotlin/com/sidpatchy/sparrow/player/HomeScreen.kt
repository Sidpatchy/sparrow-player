package com.sidpatchy.sparrow.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.extensions.RecentPlay
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlin.math.roundToInt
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

    val sections = ((prefs.homeSections + HomeSection.entries).distinct() - prefs.hiddenHomeSections).filter {
        when (it) {
            HomeSection.Radio -> radioVisible
            HomeSection.RecentPlays -> true
            HomeSection.JumpBackIn -> showResume || c.home.collections.isNotEmpty() || stations.isNotEmpty()
            HomeSection.MadeForYou -> presets.isNotEmpty() && radioVisible
            HomeSection.RecentlyAdded -> !c.offline && c.recentlyAdded.isNotEmpty()
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val gutter = if (maxWidth >= 720.dp) 28.dp else 16.dp
        val contentWidth = minOf(maxWidth, 1340.dp) - gutter * 2
        val wide = contentWidth >= 880.dp
        val pair = wide && sections.zipWithNext().any { (first, second) ->
            first == HomeSection.Radio && second == HomeSection.RecentPlays
        }
        val shelfGap = if (wide) 16.dp else 12.dp
        val columns = (contentWidth.value / 180f).roundToInt().coerceIn(4, 7)
        val coverWidth = if (wide) (contentWidth - shelfGap * (columns - 1)) / columns else 140.dp
        LazyColumn(
            Modifier.widthIn(max = 1340.dp).fillMaxSize(),
            contentPadding = browseContentPadding(gutter),
            verticalArrangement = Arrangement.spacedBy(if (wide) 28.dp else 19.dp),
        ) {
            for (section in sections) {
                when (section) {
                    HomeSection.Radio -> item(key = section.name) {
                        if (pair) {
                            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                                RadioFeature(c, client, featured, ready, Modifier.weight(1.15f), wide = true) {
                                    chooseStation = true
                                }
                                RecentPlaysPreview(c, client, Modifier.weight(1f), panel = true)
                            }
                        } else {
                            RadioFeature(c, client, featured, ready, Modifier.widthIn(max = 840.dp), wide = wide) {
                                chooseStation = true
                            }
                        }
                    }
                    HomeSection.RecentPlays -> if (!pair) item(key = section.name) {
                        RecentPlaysPreview(c, client, Modifier.widthIn(max = 720.dp))
                    }
                    HomeSection.JumpBackIn -> item(key = section.name) {
                        HomeHeading(section.label)
                        val count = c.home.collections.size + stations.size + if (showResume) 1 else 0
                        val slots = count.coerceIn(3, 4)
                        val width = if (wide) minOf((contentWidth - shelfGap * (slots - 1)) / slots, 350.dp) else coverWidth
                        val personalCover = radioCovers(c).firstOrNull()
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(shelfGap)) {
                            if (showResume) item(key = "resume-queue") {
                                HomeTile(client, "Resume queue", c.current?.coverArt, c.current?.title.orEmpty(),
                                    width, wide) {
                                    if (!c.playing) c.togglePlayback() else c.expanded = true
                                }
                            }
                            items(c.home.collections, key = { "collection:${it.collection.key}" }) { resume ->
                                HomeTile(client, resume.collection.title, resume.collection.cover,
                                    if (resume.completed) "Play again" else "Resume · ${duration(resume.position)}",
                                    width, wide,
                                    enabled = !c.offline || resume.trackIds.drop(resume.index).any { it in c.music.library.copies },
                                ) { c.resumeCollection(resume) }
                            }
                            items(stations, key = { "station:${it.key}" }) { station ->
                                val cover = station.cover ?: personalCover.takeIf { station.key == RadioStation.Personal.key }
                                HomeTile(client, station.name, cover,
                                    if (c.home.savedStations.any { it.key == station.key }) "Saved station" else "Radio",
                                    width, wide,
                                    enabled = c.queueRadioAvailable || c.cachedStationTracks(station).isNotEmpty(),
                                ) { c.startStation(station) }
                            }
                        }
                    }
                    HomeSection.MadeForYou -> item(key = section.name) {
                        HomeHeading(section.label)
                        val covers = radioCovers(c)
                        val cardWidth = (contentWidth - shelfGap * 3) / 4
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(shelfGap)) {
                            itemsIndexed(presets, key = { _, station -> station.key }) { index, station ->
                                val cover = station.cover ?: covers.getOrNull(index)
                                HomeTile(client, station.name, cover, station.subtitle, if (wide) cardWidth else coverWidth, wide) {
                                    c.startStation(station)
                                }
                            }
                        }
                    }
                    HomeSection.RecentlyAdded -> item(key = section.name) {
                        HomeHeading(section.label)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(shelfGap)) {
                            items(c.recentlyAdded.distinctBy { it.sparrowAlbumGroupId ?: it.id }.take(12),
                                key = { it.id }) {
                                AlbumTile(c, client, it, Modifier.width(coverWidth))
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
}

@Composable
private fun RadioFeature(
    c: PlayerController,
    client: OpenSubsonicClient,
    station: RadioStation,
    ready: Long,
    modifier: Modifier = Modifier,
    wide: Boolean,
    choose: () -> Unit,
) {
    val covers = (listOfNotNull(station.cover) + radioCovers(c)).distinct().take(3)
    val isCurrent = c.currentStation?.key == station.key
    val loading = c.startingStation?.key == station.key
    val action = when {
        loading -> "Finding music…"
        isCurrent && c.playing -> "Now playing"
        isCurrent && !c.queueFinished -> "Resume"
        else -> "Play"
    }
    val accent = LocalPalette.current.accent
    val shape = RoundedCornerShape(20.dp)
    val panel = Color(0xFF17171C)
    BoxWithConstraints(
        modifier.fillMaxWidth().heightIn(min = if (wide) HomePanelHeight else 212.dp)
            .clip(shape)
            .background(panel)
            .background(Brush.linearGradient(listOf(accent.copy(alpha = .08f), accent.copy(alpha = .28f))))
            .border(1.dp, Color.White.copy(alpha = .11f), shape),
    ) {
        val artworkSize = minOf(maxWidth * (if (wide) .31f else .34f), if (wide) 194.dp else 138.dp)
        val copyWidth = minOf(maxWidth * (if (wide) .55f else .73f), if (wide) 320.dp else 250.dp)
        Box(Modifier.matchParentSize().clearAndSetSemantics {}) {
            RadioArtwork(client, covers, artworkSize, if (wide) 28.dp else 18.dp, accent)
            if (covers.isNotEmpty()) Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                0f to panel.copy(alpha = .20f),
                .38f to panel.copy(alpha = .18f),
                .58f to panel.copy(alpha = if (wide) .12f else .38f),
                .86f to Color.Transparent,
            )))
        }
        Column(
            Modifier.align(Alignment.CenterStart).width(copyWidth).padding(if (wide) 24.dp else 16.dp),
        ) {
            Text("RADIO", fontSize = 11.sp, letterSpacing = 2.sp, color = accent, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(station.name, fontSize = if (wide) 36.sp else 28.sp, lineHeight = if (wide) 40.sp else 32.sp,
                fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(if (ready > 0) "${offlineTime(ready)} ready offline" else station.subtitle,
                Modifier.padding(top = 6.dp), fontSize = 14.sp, color = Color.White.copy(alpha = .84f))
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = {
                        when {
                            isCurrent && c.playing -> c.expanded = true
                            isCurrent && !c.queueFinished -> c.togglePlayback()
                            else -> c.startStation(station)
                        }
                    },
                    modifier = Modifier.weight(1f, fill = false),
                    enabled = !loading && (c.queueRadioAvailable || ready > 0 || isCurrent && !c.queueFinished),
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.Black),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) { Text(action, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                Control(Res.drawable.ic_tune, "Find or tune a station", onClick = choose)
            }
            if (c.canUndoRadio) TextButton(onClick = { c.undoRadio() }) { Text("Undo radio") }
        }
    }
}

@Composable
private fun BoxScope.RadioArtwork(
    client: OpenSubsonicClient, covers: List<String>, size: Dp, inset: Dp, accent: Color,
) {
    if (covers.isEmpty()) {
        Box(Modifier.align(Alignment.CenterEnd).padding(end = inset).size(size)
            .border(1.dp, accent.copy(alpha = .32f), CircleShape), contentAlignment = Alignment.Center) {
            Box(Modifier.fillMaxSize(.73f).border(1.dp, accent.copy(alpha = .22f), CircleShape),
                contentAlignment = Alignment.Center) {
                Symbol(Res.drawable.ic_tune, null, Modifier.size(size * .25f), tint = accent)
            }
        }
    } else {
        val shape = RoundedCornerShape(12.dp)
        covers.asReversed().forEachIndexed { layer, cover ->
            val depth = covers.lastIndex - layer
            Art(client, cover, Modifier.align(Alignment.CenterEnd)
                .padding(end = inset + if (depth == 0) size * .14f else 0.dp)
                .offset(y = when (depth) {
                    1 -> -size * .27f
                    2 -> size * .30f
                    else -> 0.dp
                })
                .size(if (depth == 0) size else size * .79f)
                .graphicsLayer { rotationZ = when (depth) { 1 -> 13f; 2 -> 8f; else -> -7f } }
                .shadow(12.dp, shape)
                .background(Color(0xFF26262B), shape)
                .border(1.dp, Color.White.copy(alpha = .23f), shape))
        }
    }
}

private val HomePanelHeight = 314.dp

@Composable
private fun RecentPlaysPreview(
    c: PlayerController, client: OpenSubsonicClient, modifier: Modifier, panel: Boolean = false,
) {
    val shape = RoundedCornerShape(20.dp)
    val container = if (panel) Modifier.heightIn(min = HomePanelHeight)
        .background(Color.White.copy(alpha = .045f), shape)
        .border(1.dp, Color.White.copy(alpha = .095f), shape)
        .padding(horizontal = 14.dp, vertical = 10.dp) else Modifier
    val plays = c.home.plays
    Column(modifier.then(container)) {
        HomeHeading(HomeSection.RecentPlays.label, if (plays.isNotEmpty()) "See all" else null) {
            c.navigate("Recent Plays")
        }
        if (plays.isEmpty()) {
            Text("Your listening history will appear here.", color = Muted, fontSize = 14.sp)
        } else {
            for (play in plays.take(5)) {
                RecentPlayRow(c, client, play, compact = panel)
            }
        }
    }
}

@Composable
private fun HomeActionCard(
    client: OpenSubsonicClient, title: String, cover: String?, detail: String, width: Dp, enabled: Boolean, play: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val accent = LocalPalette.current.accent
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.width(width).heightIn(min = 104.dp).clip(shape)
            .background(Brush.linearGradient(listOf(
                accent.copy(alpha = if (hovered) .20f else .11f), Color.White.copy(alpha = .045f),
            )))
            .border(1.dp, Color.White.copy(alpha = if (hovered) .28f else .10f), shape)
            .clickable(interactionSource = interaction, enabled = enabled, role = Role.Button, onClick = play)
            .padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(contentAlignment = Alignment.BottomEnd) {
            Art(client, cover, Modifier.size(58.dp).clip(RoundedCornerShape(8.dp)))
            if (enabled) PlayBadge(Modifier.padding(4.dp), hovered, size = 23.dp)
        }
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (enabled) detail else "Unavailable offline", Modifier.padding(top = 3.dp), color = Muted, fontSize = 12.sp,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun PlayBadge(modifier: Modifier, hovered: Boolean, size: Dp = 28.dp) {
    val accent = LocalPalette.current.accent
    Box(modifier.size(size).background(if (hovered) accent else Color.Black.copy(alpha = .72f), CircleShape),
        contentAlignment = Alignment.Center) {
        Symbol(Res.drawable.ic_play_arrow, null, Modifier.size(size * .60f),
            tint = if (hovered) Color.Black else TextPrimary)
    }
}

private fun radioCovers(c: PlayerController) =
    (c.home.plays.mapNotNull { it.track?.coverArt } + c.music.library.readyRadio.mapNotNull { it.coverArt } +
        c.recentlyAdded.mapNotNull { it.coverArt }).distinct().take(4)

@Composable
private fun HomeHeading(title: String, actionLabel: String? = null, action: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        if (actionLabel != null) TextButton(onClick = action) { Text(actionLabel) }
    }
}

@Composable
private fun HomeTile(
    client: OpenSubsonicClient, title: String, cover: String?, detail: String, width: Dp,
    wide: Boolean, enabled: Boolean = true, play: () -> Unit,
) {
    if (wide) {
        HomeActionCard(client, title, cover, detail, width, enabled, play)
        return
    }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(8.dp)
    Column(Modifier.width(width).clip(shape)
        .clickable(interactionSource = interaction, enabled = enabled, role = Role.Button, onClick = play)) {
        val artwork = Modifier.fillMaxWidth().height(96.dp).clip(shape)
        Box(artwork, contentAlignment = Alignment.BottomEnd) {
            Art(client, cover, Modifier.fillMaxSize())
            if (enabled) PlayBadge(Modifier.padding(8.dp), hovered)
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
            item(key = day) { Box(Modifier.padding(top = 14.dp)) { HomeHeading(day) } }
            items(plays) { RecentPlayRow(c, client, it, showContext = true) }
        }
    }
}

@Composable
private fun RecentPlayRow(
    c: PlayerController, client: OpenSubsonicClient, play: RecentPlay, showContext: Boolean = false, compact: Boolean = false,
) {
    val track = play.track
    val available = track != null && (!c.offline || c.music.availableQuality(track) != null)
    val artist = (if (LocalRomanizedArtists.current) play.sparrowRomanizedArtist else null)
        ?: play.artist ?: track?.displayArtist.orEmpty()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(8.dp)
    Row(Modifier.fillMaxWidth().heightIn(min = if (compact) 47.dp else 55.dp)
        .background(if (hovered) Color.White.copy(alpha = .07f) else Color.Transparent, shape),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clip(shape).clickable(interactionSource = interaction, enabled = available, role = Role.Button) {
            track?.let { c.play(listOf(it)) }
        }.padding(start = if (compact) 4.dp else 0.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Art(client, track?.coverArt, Modifier.size(if (compact) 36.dp else 44.dp).clip(RoundedCornerShape(5.dp)))
            Column(Modifier.weight(1f)) {
                Text(play.title ?: track?.title ?: "Unknown track", fontSize = if (compact) 14.sp else 16.sp,
                    lineHeight = if (compact) 18.sp else 22.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOf(artist, relativePlayTime(play.playedAt)).filter(String::isNotBlank).joinToString(" · "),
                    color = Muted, fontSize = 13.sp, lineHeight = if (compact) 16.sp else 18.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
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
