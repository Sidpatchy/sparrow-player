package com.sidpatchy.sparrow.player

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.extensions.*
import com.sidpatchy.sparrow.opensubsonic.*
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class StationSeed(val label: String, val track: String? = null, val artist: String? = null)

@Composable
internal fun RadioSheet(c: PlayerController, client: OpenSubsonicClient, current: Track?, dismiss: () -> Unit) {
    val custom = "sparrowCustomRadio" in c.capabilities
    val library = StationSeed("My listening history and favourites")
    val initial = current?.let { StationSeed("${it.title} · ${it.displayArtist}", track = it.id) } ?: library
    var seed by remember(client, current?.id) {
        mutableStateOf(initial)
    }
    val styles = listOf("Close to seed", "Balanced", "Explore")
    val gaps = listOf(0, 2, 4, 8)
    var variety by remember { mutableIntStateOf(1) }
    var gap by remember { mutableIntStateOf(2) }
    var editing by remember { mutableStateOf("") }
    key(client, seed, variety, gap) {
        val scope = rememberCoroutineScope()
        val requestId = remember { Uuid.random().toString() }
        val history = remember { c.radioHistory() }
        var batch by remember { mutableStateOf<SonicRadioBatch?>(null) }
        var pending by remember { mutableStateOf(false) }
        var issue by remember { mutableStateOf<String?>(null) }
        ContextSheet("Radio", dismiss, footer = {
            if (editing.isEmpty()) {
                val station = batch
                FlatButton(if (station != null) "Play station" else if (pending) "Finding tracks…" else "Preview station", {
                    if (station != null) {
                        c.playStation(client, station, current?.id?.takeIf { it == seed.track })
                        dismiss()
                    } else if (!pending) {
                        pending = true
                        issue = null
                        scope.launch {
                            try {
                                val api = SonicClient(client)
                                val next = if (custom)
                                    api.startCustomRadio(requestId, seed.track, seed.artist, variety, gap, history, count = 15)
                                else api.startRadio(requestId, seed.track, history, count = 15)
                                if (next.entry.isEmpty()) issue = "No matches. Try another seed."
                                else batch = next
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                issue = "Could not load this station. Try again."
                            } finally {
                                pending = false
                            }
                        }
                    }
                }, Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 6.dp), enabled = !pending, primary = true)
            }
        }) {
            when (editing) {
                "seed" -> {
                    MenuAction("Back", Res.drawable.ic_arrow_back) { editing = "" }
                    RadioSeedSearch(client, custom, library) { seed = it; editing = "" }
                }
                "variety" -> styles.forEachIndexed { index, label ->
                    MenuAction(label, if (variety == index) Res.drawable.ic_check else null,
                        selected = index == variety, role = Role.RadioButton) { variety = index; editing = "" }
                }
                "gap" -> gaps.forEach { value ->
                    MenuAction(if (value == 0) "No minimum" else "$value tracks apart",
                        if (value == gap) Res.drawable.ic_check else null, selected = value == gap,
                        role = Role.RadioButton) { gap = value; editing = "" }
                }
                else -> {
                    if (c.radioActive) {
                        MenuAction("Stop radio continuation", Res.drawable.ic_queue_music,
                            "Keep the tracks already in your queue") { c.endRadio(); dismiss() }
                        c.radioIssue?.let { message ->
                            MenuAction("Retry radio", Res.drawable.ic_play_arrow, message) { c.retryRadio() }
                        }
                    }
                    MenuAction("Station seed", Res.drawable.ic_search, seed.label, next = true) { editing = "seed" }
                    if (custom) {
                        MenuAction("Match variety", Res.drawable.ic_settings, styles[variety], next = true) { editing = "variety" }
                        MenuAction("Artist spacing", Res.drawable.ic_queue_music,
                            if (gap == 0) "No minimum" else "Aim for $gap tracks apart", next = true) { editing = "gap" }
                    }
                    issue?.let { Text(it, Modifier.padding(15.dp), color = Muted) }
                    batch?.let { station ->
                        Text("Up next", Modifier.padding(15.dp))
                        station.entry.forEachIndexed { index, track ->
                            Column(Modifier.padding(horizontal = 15.dp, vertical = 4.dp)) {
                                Text("${index + 1}. ${track.title}")
                                Text(track.displayArtist, color = Muted, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RadioSeedSearch(client: OpenSubsonicClient, artists: Boolean, library: StationSeed, choose: (StationSeed) -> Unit) {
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
    SparrowTextField("station-seed", query, { query = it }, if (artists) "Find a track or artist" else "Find a track",
        Modifier.fillMaxWidth().padding(15.dp), kind = TextEntryKind.Search)
    if (query.isBlank()) MenuAction(library.label, Res.drawable.ic_queue_music) { choose(library) }
    else {
        if (failed) Text("Search failed. Edit the search to try again.", Modifier.padding(15.dp))
        else if (results == null) Text("Searching…", Modifier.padding(15.dp))
        else if (results?.song.isNullOrEmpty() && (!artists || results?.artist.isNullOrEmpty()))
            Text("No matching tracks or artists.", Modifier.padding(15.dp))
        if (artists) results?.artist?.take(6)?.forEach {
            MenuAction(it.name, Res.drawable.ic_person, "Artist") { choose(StationSeed(it.name, artist = it.id)) }
        }
        results?.song?.take(12)?.forEach {
            val artist = it.displayArtist
            MenuAction(it.title, Res.drawable.ic_album, artist) {
                choose(StationSeed("${it.title} · $artist", track = it.id))
            }
        }
    }
}
