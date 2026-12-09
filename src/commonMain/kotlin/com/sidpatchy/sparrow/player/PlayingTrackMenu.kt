package com.sidpatchy.sparrow.player

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.opensubsonic.*
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@Composable
internal fun PlayingTrackMenu(
    c: PlayerController,
    client: OpenSubsonicClient,
    track: Track,
    dismiss: () -> Unit,
    showQueue: () -> Unit,
) {
    var page by remember { mutableStateOf("track") }
    var entries by remember { mutableStateOf(emptyList<Track>()) }
    var name by remember { mutableStateOf("") }
    val deadline = c.sleepDeadline
    val remaining by
        produceState(0L, deadline) {
            while (deadline > 0) {
                value = (deadline - Clock.System.now().toEpochMilliseconds()).coerceAtLeast(0)
                delay(1000)
            }
        }
    val timerLabel =
        when {
            deadline > 0 ->
                if (remaining < 60_000) "< 1 min" else "${(remaining + 59_999) / 60_000} min"
            c.sleepBoundary == "track" -> "End of track"
            c.sleepBoundary == "album" -> "End of album"
            else -> "Off"
        }
    val title =
        when (page) {
            "playlists" -> "Add to Playlist"
            "create" -> "New Playlist"
            "saveQueue" -> "Save Play Queue as Playlist"
            "sleep" -> "Sleep Timer"
            "clear" -> "Clear Play Queue?"
            else -> track.title
        }
    ContextSheet(
        title,
        dismiss,
        header =
            if (page == "track") {
                {
                    Row(
                        Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Art(
                            client,
                            track.coverArt,
                            Modifier.size(50.dp).clip(RoundedCornerShape(3.dp)),
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                track.title,
                                fontSize = 16.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                track.displayArtist,
                                fontSize = 14.sp,
                                color = Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (track.track > 0)
                                Text("Track ${track.track}", fontSize = 13.sp, color = Muted)
                        }
                    }
                }
            } else null,
        footer =
            if (page == "track") {
                {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 44.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        (1..5).forEach { rating ->
                            val selected = (track.userRating ?: 0) >= rating
                            Control(
                                if (selected) Res.drawable.ic_star
                                else Res.drawable.ic_star_outline,
                                "Rate $rating stars",
                                selected = selected,
                                hitSize = 32.dp,
                            ) {
                                c.rateCurrent(if (track.userRating == rating) 0 else rating)
                            }
                        }
                    }
                }
            } else null,
    ) {
        if (page != "track") {
            MenuAction("Back", Res.drawable.ic_arrow_back) {
                page = if (page == "create") "playlists" else "track"
            }
        }
        when (page) {
            "track" -> {
                if ("sparrowSonicDiscovery" in c.capabilities && !c.offline) {
                    MenuAction("Start Radio", Res.drawable.ic_play_arrow) {
                        dismiss()
                        c.startRadio(seeded = true)
                    }
                    if (c.radioActive)
                        MenuAction("Stop radio continuation", Res.drawable.ic_settings) {
                            dismiss()
                            c.endRadio()
                        }
                }
                if (c.canEditMetadata)
                    MenuAction("Edit track metadata", Res.drawable.ic_settings, next = true) {
                        dismiss()
                        c.metadataTarget = MetadataTarget("track", track.id)
                    }
                DownloadButton(c, "track:${track.id}", track.title, listOf(track), inMenu = true)
                MenuAction("Add to Playlist…", Res.drawable.ic_playlist_add, next = true) {
                    entries = listOf(track)
                    page = "playlists"
                }
                if (track.albumId != null)
                    MenuAction("Go to Album", Res.drawable.ic_album, track.album) {
                        dismiss()
                        c.openPlayingAlbum(track)
                    }
                if (track.artist.isNotBlank())
                    MenuAction("Go to Artist", Res.drawable.ic_person, track.displayArtist) {
                        dismiss()
                        c.openPlayingArtist(track)
                    }
                if ("sonicSimilarity" in c.capabilities)
                    MenuAction("Show Similar Tracks", Res.drawable.ic_queue_music) {
                        c.queueTab = 2
                        dismiss()
                        showQueue()
                    }
                HorizontalDivider(color = Color.White.copy(alpha = .13f))
                if (deadline > 0) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 15.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.weight(1f)) {
                            MenuAction("Sleep Timer", Res.drawable.ic_timer, selected = true) {
                                page = "sleep"
                            }
                        }
                        FlatButton("−5", { c.adjustSleepTimer(-5) })
                        Text(timerLabel, Modifier.padding(horizontal = 8.dp), fontSize = 14.sp)
                        FlatButton("+5", { c.adjustSleepTimer(5) })
                    }
                } else {
                    MenuAction(
                        "Sleep Timer",
                        Res.drawable.ic_timer,
                        timerLabel,
                        next = true,
                        selected = c.sleepBoundary.isNotEmpty(),
                    ) {
                        page = "sleep"
                    }
                }
                HorizontalDivider(color = Color.White.copy(alpha = .13f))
                MenuAction("Show Play Queue", Res.drawable.ic_queue_music) {
                    dismiss()
                    showQueue()
                }
                MenuAction(
                    "Save Play Queue as Playlist…",
                    Res.drawable.ic_playlist_add,
                    next = true,
                ) {
                    entries = c.queue.toList()
                    name = ""
                    page = "saveQueue"
                }
                MenuAction("Clear Play Queue", Res.drawable.ic_close) { page = "clear" }
            }
            "sleep" -> {
                MenuAction(
                    "Off",
                    Res.drawable.ic_timer,
                    selected = deadline == 0L && c.sleepBoundary.isEmpty(),
                ) {
                    c.sleepTimer()
                    page = "track"
                }
                for (minutes in listOf(5, 10, 15, 30, 60)) {
                    MenuAction(
                        if (minutes == 60) "1 hour" else "$minutes minutes",
                        Res.drawable.ic_timer,
                    ) {
                        c.sleepTimer(minutes)
                        page = "track"
                    }
                }
                MenuAction(
                    "End of track",
                    Res.drawable.ic_timer,
                    selected = c.sleepBoundary == "track",
                ) {
                    c.sleepTimer(boundary = "track")
                    page = "track"
                }
                if (c.canSleepAtAlbumEnd || c.sleepBoundary == "album")
                    MenuAction(
                        "End of album",
                        Res.drawable.ic_album,
                        selected = c.sleepBoundary == "album",
                    ) {
                        c.sleepTimer(boundary = "album")
                        page = "track"
                    }
            }
            "playlists" -> {
                val lists by
                    produceState<Result<List<Playlist>>?>(null, client) {
                        value =
                            try {
                                Result.success(client.playlists())
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Result.failure(e)
                            }
                    }
                MenuAction("New Playlist…", Res.drawable.ic_playlist_add, next = true) {
                    name = ""
                    page = "create"
                }
                val result = lists
                if (result == null)
                    CircularProgressIndicator(
                        Modifier.align(Alignment.CenterHorizontally).padding(12.dp).size(24.dp)
                    )
                else if (result.isFailure)
                    Text("Unable to load playlists", Modifier.padding(15.dp), color = Muted)
                else
                    result
                        .getOrThrow()
                        .filter {
                            !it.readonly && (it.owner == null || it.owner == c.profile?.username)
                        }
                        .forEach { list ->
                            MenuAction(
                                list.name,
                                Res.drawable.ic_queue_music,
                                "${list.songCount} tracks",
                                enabled = !c.busy,
                            ) {
                                c.savePlaylist("", entries, list.id, dismiss)
                            }
                        }
            }
            "create",
            "saveQueue" -> {
                SparrowTextField(
                    "playlist-name",
                    name,
                    { name = it },
                    "Playlist name",
                    Modifier.fillMaxWidth().padding(15.dp),
                )
                Text(
                    if (entries.size == 1) "1 track" else "${entries.size} tracks",
                    Modifier.padding(horizontal = 15.dp),
                    color = Muted,
                )
                FlatButton(
                    "Save",
                    { c.savePlaylist(name, entries, done = dismiss) },
                    Modifier.fillMaxWidth().padding(15.dp),
                    enabled = name.isNotBlank() && entries.isNotEmpty() && !c.busy,
                    primary = true,
                )
            }
            "clear" -> {
                Text(
                    "Stop playback and remove all tracks from the play queue?",
                    Modifier.padding(15.dp),
                )
                FlatButton(
                    "Clear Play Queue",
                    {
                        dismiss()
                        c.clearPlayQueue()
                    },
                    Modifier.fillMaxWidth().padding(15.dp),
                    primary = true,
                )
            }
        }
    }
}
