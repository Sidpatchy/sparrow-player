package com.sidpatchy.sparrow.player

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.opensubsonic.*
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.uuid.Uuid

@Composable
internal fun RadioChooser(c: PlayerController, client: OpenSubsonicClient, dismiss: () -> Unit) {
    var searching by remember { mutableStateOf(false) }
    var pinning by remember { mutableStateOf(false) }
    ContextSheet(if (searching) "Find a station" else "Radio", dismiss) {
        if (searching) {
            MenuAction("Back", Res.drawable.ic_arrow_back) { searching = false }
            RadioSeedSearch(client, "sparrowCustomRadio" in c.capabilities) {
                c.startStation(it)
                dismiss()
            }
        } else if (pinning) {
            MenuAction("Done", Res.drawable.ic_check) { pinning = false }
            for (mix in c.mixChoices.filterNot { it.key == "personal" }) {
                val pinned = mix.key in c.home.pinned
                MenuAction(mix.name, if (pinned) Res.drawable.ic_check else null,
                    if (pinned) "Pinned · tap to remove" else "Pin to Home", enabled = pinned || c.home.pinned.size < 6) {
                    c.togglePin(mix.key)
                }
            }
        } else {
            MenuAction("Edit pinned mixes", Res.drawable.ic_tune, next = true) { pinning = true }
            val saved = c.home.savedStations.associateBy(RadioStation::key)
            val stations = (listOf(RadioStation.Personal) + c.radioPresets + c.home.savedStations + c.home.stations)
                .distinctBy(RadioStation::key).map { saved[it.key] ?: it }
            for (station in stations) {
                val ready = c.cachedStationTracks(station)
                if (ready.isNotEmpty() || c.queueRadioAvailable) {
                    MenuAction(station.name, Res.drawable.ic_play_arrow,
                        if (c.offline) "${offlineTime(ready.sumOf { it.duration * 1_000L })} ready offline" else station.subtitle) {
                        c.startStation(station)
                        dismiss()
                    }
                }
            }
            if (c.queueRadioAvailable)
                MenuAction(if ("sparrowCustomRadio" in c.capabilities) "Find a track or artist" else "Find a track",
                    Res.drawable.ic_search, next = true) { searching = true }
        }
    }
}

@Composable
internal fun AddToMix(c: PlayerController, tracks: List<Track>, dismiss: () -> Unit) {
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    fun add(mix: RadioStation) {
        val samples = minOf(12, tracks.size)
        val ids = List(samples) { tracks[it * tracks.size / samples].id }
        val updated = mix.copy(referenceTrackIds = (ids + mix.referenceTrackIds).distinct().take(12),
            cover = tracks.firstOrNull()?.coverArt ?: mix.cover,
            excludedTrackIds = mix.excludedTrackIds - ids.toSet())
        c.saveStation(updated, updated.customName.orEmpty())
        if (creating && c.home.pinned.size < 6) c.togglePin(updated.key)
        dismiss()
    }
    ContextSheet("Add to mix", dismiss) {
        if (creating) {
            SparrowTextField("mix-name", name, { name = it.take(80) }, "Mix name", Modifier.fillMaxWidth().padding(15.dp))
            MenuAction("Create mix", Res.drawable.ic_check, enabled = name.isNotBlank()) {
                add(RadioStation("mix:${Uuid.random()}", name.trim()))
            }
        } else {
            Text("Mixes use up to 12 examples. New examples replace the oldest ones.",
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = Muted, fontSize = 13.sp)
            MenuAction("Create mix…", Res.drawable.ic_playlist_add, next = true) { creating = true }
            for (mix in c.mixChoices.filter { it.key.startsWith("mix:") || it.key in listOf("comfort", "release", "focus", "unwind") }) {
                MenuAction(mix.name, Res.drawable.ic_play_arrow, "Use as a musical reference") { add(mix) }
            }
        }
    }
}

@Composable
internal fun RadioTuning(c: PlayerController, station: RadioStation, dismiss: () -> Unit) {
    var page by remember(station.key) { mutableStateOf("") }
    var name by remember(station.key) { mutableStateOf(station.customName.orEmpty()) }
    val saved = c.home.savedStations.any { it.key == station.key }
    val editable = c.queueRadioAvailable && c.startingStation == null
    ContextSheet(station.name, dismiss) {
        if (page.isNotEmpty()) MenuAction("Back", Res.drawable.ic_arrow_back) { page = "" }
        when (page) {
            "name" -> {
                SparrowTextField("station-name", name, { name = it }, "Station name",
                    Modifier.fillMaxWidth().padding(15.dp))
                MenuAction("Save station", Res.drawable.ic_check) {
                    c.saveStation(station, name)
                    page = ""
                }
                if (saved) MenuAction("Remove saved station", Res.drawable.ic_close) {
                    c.removeSavedStation(station)
                    page = ""
                }
            }
            "spacing" -> for (gap in listOf(0, 2, 4, 8)) {
                MenuAction(if (gap == 0) "No minimum" else "$gap tracks apart",
                    if (station.artistGap == gap) Res.drawable.ic_check else null,
                    selected = station.artistGap == gap, role = Role.RadioButton, enabled = editable) {
                    c.startStation(station.copy(artistGap = gap), keepCurrent = true, steer = true)
                    page = ""
                }
            }
            else -> {
                if ("sparrowCustomRadio" in c.capabilities && !c.offline) {
                    Text("How far should radio explore?", Modifier.padding(horizontal = 15.dp, vertical = 8.dp),
                        color = Muted, fontSize = 13.sp)
                    for (variety in RadioVariety.entries) {
                        MenuAction(variety.label, if (station.variety == variety) Res.drawable.ic_check else null,
                            selected = station.variety == variety, role = Role.RadioButton, enabled = editable) {
                            if (station.variety != variety) {
                                c.startStation(station.copy(variety = variety), keepCurrent = true, steer = true)
                            }
                        }
                    }
                }
                if (c.queueRadioAvailable) {
                    val status = c.startingStation?.let { "Refreshing Up Next…" } ?: c.stationStartIssue
                    status?.let { Text(it, Modifier.padding(horizontal = 15.dp), color = Muted, fontSize = 13.sp) }
                    if (c.stationFeedbackAvailable) {
                        MenuAction("More like this", Res.drawable.ic_thumb_up_outline, enabled = editable) {
                            c.startStation(station, keepCurrent = true, steer = true, feedback = 1)
                        }
                        MenuAction("Less like this", Res.drawable.ic_thumb_down_outline, enabled = editable) {
                            c.startStation(station, keepCurrent = true, steer = true, feedback = -1)
                        }
                        if (c.personalMixes) c.current?.let { track ->
                            MenuAction("Use as a reference", Res.drawable.ic_playlist_add, "Remember for future sessions", enabled = editable) {
                                val next = station.copy(referenceTrackIds = (listOf(track.id) + station.referenceTrackIds).distinct().take(12),
                                    excludedTrackIds = station.excludedTrackIds - track.id)
                                c.saveStation(next, next.customName.orEmpty())
                                c.startStation(next, keepCurrent = true, steer = true)
                                dismiss()
                            }
                            MenuAction("Never in this mix", Res.drawable.ic_close, "Keeps your rating", enabled = editable) {
                                val next = station.copy(excludedTrackIds = (station.excludedTrackIds + track.id).distinct().takeLast(128),
                                    referenceTrackIds = station.referenceTrackIds - track.id)
                                c.saveStation(next, next.customName.orEmpty())
                                c.startStation(next, keepCurrent = true, steer = true)
                                dismiss()
                            }
                        }
                    }
                    MenuAction("Refresh upcoming music", Res.drawable.ic_shuffle, enabled = editable) {
                        c.startStation(station, keepCurrent = true, steer = true)
                    }
                }
                MenuAction(if (saved) "Edit saved station" else "Save station", Res.drawable.ic_star_outline, next = true) {
                    page = "name"
                }
                if (station.key != "personal") {
                    val pinned = station.key in c.home.pinned
                    MenuAction(if (pinned) "Unpin from Home" else "Pin to Home", Res.drawable.ic_star_outline,
                        enabled = pinned || c.home.pinned.size < 6) {
                        if (!pinned && !saved) c.saveStation(station, station.customName.orEmpty())
                        c.togglePin(station.key)
                    }
                }
                if (c.personalMixes && (station.key.startsWith("mix:") || station.key == "comfort") && station.referenceTrackIds.isNotEmpty()) {
                    val restricted = station.preset == "pool"
                    MenuAction(if (restricted) "Include similar music" else "Only play my examples", Res.drawable.ic_tune,
                        "${station.referenceTrackIds.size} reference tracks") {
                        val next = station.copy(preset = if (restricted) "comfort".takeIf { station.key == "comfort" } else "pool")
                        c.saveStation(next, next.customName.orEmpty())
                        c.startStation(next, keepCurrent = true, steer = true)
                    }
                }
                if ("sparrowCustomRadio" in c.capabilities && !c.offline)
                    MenuAction("Advanced options", Res.drawable.ic_settings, "Artist spacing", next = true) { page = "spacing" }
                MenuAction("End radio", Res.drawable.ic_close, "Keep the tracks already in your queue") {
                    c.endRadio()
                    dismiss()
                }
            }
        }
    }
}

@Composable
internal fun StationLabel(c: PlayerController, modifier: Modifier = Modifier, scale: Float = 1f, visible: Boolean = true) {
    val station = c.currentStation ?: return
    var open by remember(station.key) { mutableStateOf(false) }
    val lineHeight = 20.sp * scale
    BoxWithConstraints(modifier) {
        // If a full touch target won't fit, tuning is still available in More and Up Next.
        val buttonHeight = maxOf(48.dp, with(LocalDensity.current) { lineHeight.toDp() } + 16.dp)
        if (maxHeight < buttonHeight) return@BoxWithConstraints
        if (!visible) Spacer(Modifier.height(buttonHeight))
        else TextButton(onClick = { open = true }, modifier = Modifier.height(buttonHeight)) {
            Text("${station.name}  ›", fontSize = 14.sp * scale, lineHeight = lineHeight,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    if (open) RadioTuning(c, station) { open = false }
}

@Composable
private fun RadioSeedSearch(client: OpenSubsonicClient, artists: Boolean, choose: (RadioStation) -> Unit) {
    var query by remember { mutableStateOf("") }
    var results by remember(query) { mutableStateOf<SearchResult?>(null) }
    var failed by remember(query) { mutableStateOf(false) }
    LaunchedEffect(client, query) {
        if (query.isNotBlank()) {
            delay(250)
            try {
                results = client.search(query.trim())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            }
        }
    }
    SparrowTextField("station-search", query, { query = it }, if (artists) "Find a track or artist" else "Find a track",
        Modifier.fillMaxWidth().padding(15.dp), kind = TextEntryKind.Search)
    if (query.isNotBlank()) {
        if (failed) Text("Search failed. Edit the search to try again.", Modifier.padding(15.dp))
        else if (results == null) Text("Searching…", Modifier.padding(15.dp))
        else if (results?.song.isNullOrEmpty() && (!artists || results?.artist.isNullOrEmpty()))
            Text("No matching tracks or artists.", Modifier.padding(15.dp))
        if (artists) results?.artist?.take(6)?.forEach {
            MenuAction(it.name, Res.drawable.ic_person, "Artist radio") { choose(RadioStation.fromArtist(it)) }
        }
        results?.song?.take(12)?.forEach {
            MenuAction(it.title, Res.drawable.ic_album, it.displayArtist) { choose(RadioStation.fromTrack(it)) }
        }
    }
}
