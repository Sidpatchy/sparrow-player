package com.sidpatchy.sparrow.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import com.sidpatchy.sparrow.opensubsonic.Playlist
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.launch

@Composable
internal fun HomeScreen(c: PlayerController, client: OpenSubsonicClient) {
    var chooseStation by remember(client) { mutableStateOf(false) }
    val prefs = c.music.preferences
    val featured = c.personalStation
    val playableRadio = c.cachedStationTracks(featured)
    val ready = playableRadio.sumOf { it.duration * 1_000L }
    val radioVisible = c.queueRadioAvailable || playableRadio.isNotEmpty() || c.currentStation != null
    val pinned = c.pinnedMixes
    val resumes = c.home.collections.filter {
        !it.completed && (it.index > 0 || it.position >= 15_000) && it.collection != c.listeningCollection &&
            (!c.offline || it.trackId in c.music.library.copies)
    }
    val lists = (if (c.offline) c.music.library.downloadedPlaylists else c.home.playlists)
        .sortedBy { list -> c.home.pinnedPlaylists.indexOf(list.id).takeIf { it >= 0 } ?: Int.MAX_VALUE }
    val added = if (c.offline) c.music.library.downloadedAlbums else c.recentlyAdded
    val resumeIds = resumes.map { it.collection.key }.toSet()
    val recent = added.distinctBy { it.sparrowAlbumGroupId ?: it.id }.filterNot { "album:${it.id}" in resumeIds }.take(12)
    val used = mutableSetOf<String>()
    if (HomeSection.RecentlyAdded !in prefs.hiddenHomeSections) recent.mapTo(used) { it.sparrowAlbumGroupId ?: it.id }
    val discoveries = if (c.offline) emptyMap() else c.home.selections.mapValues { (_, albums) ->
        albums.filter { "album:${it.id}" !in resumeIds && used.add(it.sparrowAlbumGroupId ?: it.id) }
    }.filterValues { it.isNotEmpty() }

    if (chooseStation) RadioChooser(c, client) { chooseStation = false }

    val sections = ((prefs.homeSections + HomeSection.entries).distinct() - prefs.hiddenHomeSections).filter {
        when (it) {
            HomeSection.Radio -> radioVisible
            HomeSection.RecentPlays -> c.home.plays.isNotEmpty()
            HomeSection.Playlists -> lists.isNotEmpty()
            HomeSection.JumpBackIn -> resumes.isNotEmpty()
            HomeSection.MadeForYou -> pinned.isNotEmpty() && radioVisible
            HomeSection.Discovery -> discoveries.isNotEmpty()
            HomeSection.RecentlyAdded -> recent.isNotEmpty()
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val gutter = if (maxWidth >= 720.dp) 28.dp else 16.dp
        val contentWidth = minOf(maxWidth, 1340.dp) - gutter * 2
        val wide = contentWidth >= 880.dp
        val pair = wide && sections.zipWithNext().any { (first, second) ->
            first == HomeSection.Radio && second == HomeSection.MadeForYou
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
                                MixButtons(c, client, Modifier.weight(1f)) { chooseStation = true }
                            }
                        } else {
                            RadioFeature(c, client, featured, ready, Modifier.widthIn(max = 840.dp), wide = wide) {
                                chooseStation = true
                            }
                        }
                    }
                    HomeSection.MadeForYou -> if (!pair) item(key = section.name) {
                        MixButtons(c, client, Modifier.fillMaxWidth()) { chooseStation = true }
                    }
                    HomeSection.RecentPlays -> item(key = section.name) {
                        RecentPlaysPreview(c, client, Modifier.widthIn(max = 720.dp))
                    }
                    HomeSection.Playlists -> item(key = section.name) {
                        Shelf(section.label, shelfGap, wide, "See all", { c.navigate("Playlists") }) {
                            items(lists, key = { it.id }) { PlaylistTile(c, client, it, coverWidth) }
                        }
                    }
                    HomeSection.JumpBackIn -> item(key = section.name) {
                        HomeHeading(section.label)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(shelfGap)) {
                            items(resumes, key = { it.collection.key }) { resume ->
                                Row(Modifier.width(minOf(contentWidth, 340.dp)), verticalAlignment = Alignment.CenterVertically) {
                                    Row(Modifier.weight(1f).clickable { c.resumeCollection(resume) },
                                        verticalAlignment = Alignment.CenterVertically) {
                                        Art(client, resume.collection.cover, Modifier.size(64.dp))
                                        Column(Modifier.padding(start = 12.dp)) {
                                            Text(resume.collection.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text("Track ${resume.index + 1} of ${resume.trackIds.size} · ${duration(resume.position)}",
                                                color = Muted, fontSize = 13.sp)
                                            Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(3.dp).background(Color.White.copy(.15f))) {
                                                Box(Modifier.fillMaxWidth(resume.index.toFloat() / resume.trackIds.size.coerceAtLeast(1))
                                                    .fillMaxHeight().background(LocalPalette.current.accent))
                                            }
                                        }
                                    }
                                    Control(Res.drawable.ic_close, "Dismiss ${resume.collection.title}", iconSize = 17.dp) {
                                        c.dismissResume(resume)
                                    }
                                }
                            }
                        }
                    }
                    HomeSection.Discovery -> for ((key, albums) in discoveries.entries.take(2)) item(key = "albums:$key") {
                        val title = when (key) {
                            "rediscover" -> "Worth another listen"
                            "repeat" -> "On repeat"
                            "similar" -> "Because you listened to ${c.home.albumAnchor?.name.orEmpty()}"
                            "era" -> "More from the ${((c.home.albumAnchor?.year ?: 0) / 10) * 10}s"
                            else -> "Still unexplored"
                        }
                        Shelf(title, shelfGap, wide, "Refresh", c::refreshSelections) {
                            items(albums, key = { it.id }) { AlbumTile(c, client, it, Modifier.width(coverWidth)) }
                        }
                    }
                    HomeSection.RecentlyAdded -> item(key = section.name) {
                        Shelf(if (c.offline) "Downloaded albums" else section.label, shelfGap, wide) {
                            items(recent, key = { it.id }) {
                                AlbumTile(c, client, it, Modifier.width(coverWidth))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Shelf(title: String, gap: Dp, wide: Boolean, action: String? = null,
                  onAction: () -> Unit = {}, content: LazyListScope.() -> Unit) {
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { HomeHeading(title, action, onAction) }
        if (wide && (state.canScrollForward || state.canScrollBackward)) {
            fun move(direction: Int) {
                val page = (state.layoutInfo.visibleItemsInfo.size - 1).coerceAtLeast(1)
                val target = state.firstVisibleItemIndex + page * direction
                scope.launch { state.animateScrollToItem(target.coerceAtLeast(0)) }
            }
            Control(Res.drawable.ic_chevron_left, "Earlier in $title", enabled = state.canScrollBackward) { move(-1) }
            Control(Res.drawable.ic_chevron_right, "More in $title", enabled = state.canScrollForward) { move(1) }
        }
    }
    LazyRow(state = state, horizontalArrangement = Arrangement.spacedBy(gap), content = content)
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
        val copyWidth = minOf(maxWidth * (if (wide) .55f else .60f), if (wide) 320.dp else 250.dp)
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
            Text(station.name, fontSize = if (wide) 36.sp else if (copyWidth < 190.dp) 24.sp else 28.sp, lineHeight = if (wide) 40.sp else 32.sp,
                fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(if (ready > 0) "${offlineTime(ready)} ready offline" else station.subtitle,
                Modifier.padding(top = 6.dp), fontSize = 14.sp, color = Color.White.copy(alpha = .84f))
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = {
                        when {
                            isCurrent && c.playing -> c.expanded = true
                            else -> c.instantPlay(station.key)
                        }
                    },
                    modifier = Modifier.weight(1f, fill = false),
                    enabled = !loading && (c.queueRadioAvailable || ready > 0 || isCurrent && !c.queueFinished),
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.Black),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    if (action == "Play" || action == "Resume") {
                        Symbol(Res.drawable.ic_play_arrow, null, Modifier.size(20.dp), tint = Color.Black)
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(action, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Control(Res.drawable.ic_tune, "Find or tune a station", onClick = choose)
            }
            if (c.canUndoRadio) TextButton(onClick = { c.undoRadio() }) { Text("Return to previous queue") }
            c.stationStartIssue?.let { Text(it, color = Muted, fontSize = 13.sp) }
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

private val HomePanelHeight = 236.dp

@Composable
private fun RecentPlaysPreview(
    c: PlayerController, client: OpenSubsonicClient, modifier: Modifier,
) {
    Column(modifier) {
        HomeHeading(HomeSection.RecentPlays.label, "See all") {
            c.navigate("Recent Plays")
        }
        for (play in c.home.plays.take(5)) RecentPlayRow(c, client, play, showContext = true, compact = true)
    }
}

@Composable
private fun MixButtons(c: PlayerController, client: OpenSubsonicClient, modifier: Modifier, choose: () -> Unit) {
    BoxWithConstraints(modifier) {
        val compact = maxWidth < 400.dp
        val count = if (compact || maxWidth >= 700.dp) 2 else 1
        Column {
            HomeHeading("Your mixes", "All mixes", choose)
            for (row in c.pinnedMixes.chunked(count)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (mix in row) {
                        val tracks = c.cachedStationTracks(mix)
                        val enabled = (c.queueRadioAvailable || tracks.isNotEmpty()) && c.startingStation?.key != mix.key
                        val cover = mix.cover ?: tracks.firstNotNullOfOrNull { it.coverArt }
                        val active = c.currentStation?.key == mix.key && c.playing
                        val interaction = remember(mix.key) { MutableInteractionSource() }
                        val hovered by interaction.collectIsHoveredAsState()
                        Row(Modifier.weight(1f).heightIn(min = if (compact) 64.dp else 86.dp)
                            .clip(RoundedCornerShape(10.dp)).background(if (hovered) Color.White.copy(.08f) else Color.Transparent)
                            .clickable(interactionSource = interaction, enabled = enabled, role = Role.Button, onClickLabel = "Play ${mix.name}") {
                                c.instantPlay(mix.key)
                            }.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (!compact && cover != null) {
                                Art(client, cover, Modifier.size(68.dp).clip(RoundedCornerShape(6.dp)))
                                Spacer(Modifier.width(14.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(mix.name, fontSize = if (compact) 15.sp else 19.sp, fontWeight = FontWeight.SemiBold,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                val detail = when {
                                    active -> "Playing"
                                    c.startingStation?.key == mix.key -> "Starting…"
                                    tracks.isNotEmpty() -> "${offlineTime(tracks.sumOf { it.duration * 1000L })} offline"
                                    c.offline -> "Not available"
                                    compact -> null
                                    else -> mix.subtitle
                                }
                                detail?.let { Text(it, color = Muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                            }
                            PlayBadge(Modifier.padding(end = 4.dp), enabled, if (compact) 34.dp else 40.dp)
                        }
                    }
                }
            }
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
    (c.music.library.mixes.find { it.station.key == "personal" }?.tracks.orEmpty().mapNotNull { it.coverArt } +
        c.home.plays.mapNotNull { it.track?.coverArt }).distinct().take(4)

@Composable
private fun HomeHeading(title: String, actionLabel: String? = null, action: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        if (actionLabel != null) TextButton(onClick = action) { Text(actionLabel) }
    }
}

@Composable
private fun PlaylistTile(c: PlayerController, client: OpenSubsonicClient, list: Playlist, width: Dp) {
    val covers = (list.sparrowCovers + list.entry.mapNotNull { it.coverArt }).distinct().take(4)
    val pinned = list.id in c.home.pinnedPlaylists
    var menu by remember(list.id) { mutableStateOf(false) }
    if (menu) ContextSheet(list.name, { menu = false }) {
        MenuAction("Shuffle", Res.drawable.ic_shuffle) {
            menu = false
            c.playHomePlaylist(list, true)
        }
        MenuAction(if (pinned) "Unpin from Home" else "Pin to Home", Res.drawable.ic_star_outline) {
            menu = false
            c.changeMixes { it.copy(pinnedPlaylists = if (pinned) it.pinnedPlaylists - list.id
                else (listOf(list.id) + it.pinnedPlaylists).take(24)) }
        }
    }
    Column(Modifier.width(width).trackActionClick({ c.openPlaylist(list) }, { menu = true }, clickLabel = "Open ${list.name}")) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(5.dp))) {
            if (covers.size < 2) Art(client, covers.firstOrNull(), Modifier.fillMaxSize())
            else Column {
                repeat(2) { y ->
                    Row(Modifier.weight(1f)) {
                        repeat(2) { x ->
                            Art(client, covers[(y * 2 + x) % covers.size], Modifier.weight(1f).fillMaxHeight())
                        }
                    }
                }
            }
            Box(Modifier.align(Alignment.BottomEnd).size(50.dp).clickable(role = Role.Button,
                onClickLabel = "Play ${list.name}") { c.playHomePlaylist(list, false) }, contentAlignment = Alignment.Center) {
                PlayBadge(Modifier, false, 34.dp)
            }
            if (pinned) Symbol(Res.drawable.ic_star, "Pinned", Modifier.padding(6.dp).size(21.dp), tint = LocalPalette.current.accent)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(list.name, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${list.songCount} tracks", color = Muted, fontSize = 12.sp)
            }
            Control(Res.drawable.ic_more_vert, "Playlist actions", hitSize = 44.dp, iconSize = 19.dp) { menu = true }
        }
        if (list.duration > 0) Text(offlineTime(list.duration * 1000L), color = Muted, fontSize = 12.sp)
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
