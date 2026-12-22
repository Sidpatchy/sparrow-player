package com.sidpatchy.sparrow.player

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import com.sidpatchy.sparrow.opensubsonic.Track
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import org.jetbrains.compose.resources.DrawableResource

@Composable
internal fun TheaterNowPlaying(nav: TheaterNavigation, client: OpenSubsonicClient) {
    val c = nav.player
    val track = c.current
    if (track == null) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically)) {
            if (c.startingStation != null || c.busy) {
                CircularProgressIndicator()
                TheaterButton("back", "Back") { c.expanded = false }
            } else {
                TheaterTitle("Nothing playing yet")
                TheaterButton("library", "Browse library", icon = Res.drawable.ic_library_music) {
                    nav.select(TheaterTab.Library)
                }
            }
        }
        return
    }
    val full = nav.panel == TheaterPanel.Player
    Row(Modifier.fillMaxSize().padding(start = TheaterGutter, end = TheaterGutter, bottom = 33.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (full) 54.dp else 32.dp, Alignment.CenterHorizontally)) {
        val shape = RoundedCornerShape(12.dp)
        if (full) {
            Art(client, track.coverArt, Modifier.size(333.dp).shadow(18.dp, shape).clip(shape),
                contentScale = ContentScale.Fit, description = track.album)
        }
        Column(Modifier.width(if (full) 425.dp else 357.dp).verticalScroll(rememberScrollState()),
            horizontalAlignment = if (full) Alignment.Start else Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (full) 15.dp else 7.dp)) {
            if (!full) {
                Art(client, track.coverArt, Modifier.size(161.dp).clip(shape), contentScale = ContentScale.Fit)
            } else {
                Text(c.startingStation?.let { "Starting ${it.name}…" } ?: c.currentStation?.name
                    ?: c.listeningCollection?.title ?: "Now Playing",
                    fontWeight = FontWeight.SemiBold, color = TheaterSecondary, fontSize = 15.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment = if (full) Alignment.Start else Alignment.CenterHorizontally) {
                Text(track.title, fontWeight = FontWeight.Bold, fontSize = if (full) 34.sp else 20.sp,
                    lineHeight = if (full) 40.sp else 24.sp, maxLines = if (full) 2 else 1, overflow = TextOverflow.Ellipsis)
                Text(listOf(track.displayArtist, track.album).filter { it.isNotBlank() }.joinToString(" · "),
                    fontSize = if (full) 19.sp else 15.sp, lineHeight = if (full) 25.sp else 20.sp,
                    color = TheaterSecondary, maxLines = if (full) 2 else 1, overflow = TextOverflow.Ellipsis)
            }
            TheaterSeek(c, track)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Transport("shuffle", "Shuffle", Res.drawable.ic_shuffle, active = c.shuffle, click = c::toggleShuffle)
                Transport("previous", "Previous", Res.drawable.ic_skip_previous) { c.previous() }
                Transport("play", if (c.playing) "Pause" else "Play",
                    if (c.playing) Res.drawable.ic_pause else Res.drawable.ic_play_arrow, primary = true) { c.togglePlayback() }
                Transport("next", "Next", Res.drawable.ic_skip_next) { c.next() }
                Transport("repeat", when (c.repeatMode) {
                    1 -> "Repeat all"
                    2 -> "Repeat one"
                    else -> "Repeat off"
                }, if (c.repeatMode == 2) Res.drawable.ic_repeat_one else Res.drawable.ic_repeat,
                    active = c.repeatMode != 0, click = c::cycleRepeat)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TheaterButton("queue", "Queue", icon = Res.drawable.ic_queue_music, active = nav.panel == TheaterPanel.Queue) {
                    nav.panel = if (nav.panel == TheaterPanel.Queue) TheaterPanel.Player else TheaterPanel.Queue
                }
                TheaterButton("lyrics", "Lyrics", active = nav.panel == TheaterPanel.Lyrics) {
                    nav.panel = if (nav.panel == TheaterPanel.Lyrics) TheaterPanel.Player else TheaterPanel.Lyrics
                }
                if (full && track.albumId != null) TheaterButton("album", "Album", icon = Res.drawable.ic_album) {
                    c.openPlayingAlbum(track)
                }
                // Keep a single focus target when the queue switches to or from radio.
                if (full && (c.queueRadioAvailable || c.canUndoRadio)) {
                    TheaterButton("radio", if (c.canUndoRadio) "Undo radio" else "Radio") {
                        if (c.canUndoRadio) c.undoRadio()
                        else c.startStation(RadioStation.fromTrack(track), keepCurrent = true)
                    }
                }
            }
        }
        when (nav.panel) {
            TheaterPanel.Player -> Unit
            TheaterPanel.Queue -> TheaterQueue(c, client, Modifier.weight(1f).fillMaxHeight())
            TheaterPanel.Lyrics -> LyricsPanel(c, client, track.id, Modifier.weight(1f).fillMaxHeight(), remote = true)
        }
    }
}

@Composable
private fun TheaterQueue(c: PlayerController, client: OpenSubsonicClient, modifier: Modifier) {
    val focus = LocalFocusManager.current
    Column(modifier) {
        Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TheaterTitle("Queue · ${c.index + 1} of ${c.queue.size}", Modifier.weight(1f))
            // Move into the queue before the action disappears. Otherwise
            // Android can assign focus to the first tab in the window.
            if (c.radioIssue != null) TheaterButton("retry-radio", "Retry") {
                focus.moveFocus(FocusDirection.Down)
                c.retryRadio()
            }
            if (c.radioActive) TheaterButton("end-radio", "End radio") {
                focus.moveFocus(FocusDirection.Down)
                c.endRadio()
            }
        }
        (c.radioIssue ?: c.queueEndMessage ?: c.queueSyncMessage)?.let {
            Text(it, Modifier.padding(horizontal = 10.dp), color = TheaterSecondary, maxLines = 2)
        }
        val state = rememberLazyListState(initialFirstVisibleItemIndex = (c.index - 1).coerceAtLeast(0))
        LazyColumn(Modifier.fillMaxSize(), state, verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(10.dp)) {
            itemsIndexed(c.queue) { index, entry ->
                TheaterTrack(client, entry, index, c.index == index) { c.jumpToQueue(index) }
            }
        }
    }
}

@Composable
private fun Transport(
    id: String, label: String, icon: DrawableResource, primary: Boolean = false, active: Boolean = false,
    click: () -> Unit,
) {
    TheaterAction(id, Modifier.size(if (primary) 60.dp else 45.dp), initial = primary, shape = CircleShape,
        background = when {
            primary -> LocalPalette.current.accent
            active -> SparrowOrange
            else -> TheaterSurface
        }, outlineFocus = primary,
        label = label, click = click) { focused ->
        Symbol(icon, null, Modifier.size(if (primary) 36.dp else 25.dp),
            tint = if (focused || active || primary) SparrowIndigo else TextPrimary)
    }
}

@Composable
private fun TheaterSeek(c: PlayerController, track: Track) {
    val clock = rememberPlaybackPosition(c)
    val length = (track.duration * 1000L).coerceAtLeast(1)
    val seconds by remember(clock) { derivedStateOf { clock.value.toLong() / 1000 } }
    TheaterAction("seek", Modifier.fillMaxWidth().onPreviewKeyEvent {
        val delta = when (it.key) {
            Key.DirectionLeft -> -10_000L
            Key.DirectionRight -> 10_000L
            else -> return@onPreviewKeyEvent false
        }
        if (it.type == KeyEventType.KeyDown) c.seek((c.position + delta).coerceIn(0, length))
        true
    }, background = Color.Transparent, outlineFocus = true,
        label = "Seek ten seconds left or right", click = { c.togglePlayback() }) {
        Row(Modifier.padding(horizontal = 9.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(duration(seconds * 1000), fontSize = 13.sp)
            LinearProgressIndicator(
                progress = { (clock.value / length).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.weight(1f).height(5.dp),
                color = LocalPalette.current.accent,
                trackColor = LocalContentColor.current.copy(alpha = .20f),
                gapSize = 0.dp, drawStopIndicator = {},
            )
            Text(duration(length), fontSize = 13.sp)
        }
    }
}
