package com.sidpatchy.sparrow.player

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.opensubsonic.Track
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlinx.coroutines.launch

@Composable
internal fun PreferenceToggle(title: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .toggleable(checked, role = Role.Switch, onValueChange = change)
            .padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f))
        Switch(checked, onCheckedChange = null)
    }
}

@Composable
internal fun Choice(title: String, value: String, options: List<String>, detail: String? = null, choose: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    SettingsRow(title, value, Res.drawable.ic_settings, { open = true }, detail = detail)
    if (open)
        ContextSheet(title, { open = false }) {
            Column(Modifier.selectableGroup()) {
                options.forEachIndexed { index, label ->
                    val selected = label == value
                    MenuAction(
                        label,
                        if (selected) Res.drawable.ic_check else null,
                        selected = selected,
                        role = Role.RadioButton,
                    ) {
                        choose(index)
                        open = false
                    }
                }
            }
        }
}

private fun size(bytes: Long): String {
    val mib = bytes / (1024.0 * 1024)
    return if (mib < 1) "${bytes / 1024} KiB" else "${mib.toInt()} MiB"
}

@Composable
internal fun DownloadSettings(c: PlayerController) {
    val music = c.music
    val prefs = music.preferences
    val encoded = "sparrowDownloadTranscoding" in c.capabilities
    val quality = prefs.quality
    var replace by remember { mutableStateOf(false) }
    SettingsGroup("DOWNLOAD QUALITY") {
        if (encoded) {
            val formats = music.downloadFormats
            Choice("Format", quality.format.uppercase(), formats.map { it.uppercase() }) {
                music.configure(prefs.copy(quality = quality.copy(format = formats[it])))
            }
            if (quality.format != "original") {
                val rates = listOf(64, 96, 128, 160, 192, 256, 320)
                Choice("Bitrate", "${quality.kbps} kbps", rates.map { "$it kbps" }) {
                    music.configure(prefs.copy(quality = quality.copy(kbps = rates[it])))
                }
            }
        } else
            Text(
                if (c.offline) "Reconnect to change download quality."
                else "This server supports original downloads.",
                Modifier.padding(15.dp),
            )
        if (encoded && music.library.sets.isNotEmpty())
            FlatButton("Replace existing downloads…", { replace = true }, Modifier.padding(10.dp))
    }
    if (replace)
        ContextSheet("Replace existing downloads?", { replace = false }) {
            Text(
                "Use ${quality.label} for all saved sets. Each track stays playable until its replacement is ready.",
                Modifier.padding(15.dp),
            )
            MenuAction("Replace", Res.drawable.ic_download) {
                music.replaceDownloads(quality)
                replace = false
            }
        }
    SettingsGroup("QUEUE PRECACHE") {
        Text("Uses the local or remote streaming quality from Playback settings.", Modifier.padding(15.dp), color = Muted)
        val counts = listOf(0, 5, 10, 30, 50, 100)
        Choice("Tracks ahead", "${prefs.ahead}", counts.map { "$it" }) {
            music.configure(prefs.copy(ahead = counts[it]))
        }
        Choice("Tracks behind", "${prefs.behind}", counts.map { "$it" }) {
            music.configure(prefs.copy(behind = counts[it]))
        }
        val limits = listOf(0, 128, 256, 512, 1024, 2048, 4096, 8192)
        Choice("Cache budget", "${prefs.cacheMiB} MiB", limits.map { "$it MiB" }) {
            music.configure(prefs.copy(cacheMiB = limits[it]))
        }
        val ids = music.library.copies.keys
        val ahead = c.queue.drop(c.index + 1).takeWhile { it.id in ids }.size
        val behind = c.queue.take(c.index).asReversed().takeWhile { it.id in ids }.size
        Text("Ready offline: $behind behind · $ahead ahead", Modifier.padding(15.dp), color = Muted)
    }
    SettingsGroup("BROWSING ARTWORK") {
        val scope = rememberCoroutineScope()
        var usage by remember { mutableLongStateOf(0) }
        var status by remember { mutableStateOf("") }
        LaunchedEffect(music) { usage = runCatching { music.browsingArtworkUsage() }.getOrDefault(0) }
        val budgets = listOf(0, 32, 64, 128, 256, 512)
        Choice("Artwork cache budget", "${prefs.artworkCacheMiB} MiB", budgets.map { "$it MiB" }) {
            val budget = budgets[it]
            music.configure(prefs.copy(artworkCacheMiB = budget))
            scope.launch {
                status = if (runCatching { music.trimBrowsingArtwork(budget) }.isSuccess) "" else
                    "Could not trim artwork cache"
                usage = runCatching { music.browsingArtworkUsage() }.getOrDefault(0)
            }
        }
        Text("${size(usage)} stored on this device. Downloads are kept separately.",
            Modifier.padding(15.dp), color = Muted)
        FlatButton("Clear browsing artwork", {
            scope.launch {
                status = if (runCatching { music.trimBrowsingArtwork(0) }.isSuccess) "" else
                    "Could not clear artwork cache"
                usage = runCatching { music.browsingArtworkUsage() }.getOrDefault(0)
            }
        })
        if (status.isNotEmpty()) Text(status, Modifier.padding(15.dp))
    }
    SettingsGroup("TRANSFERS") {
        PreferenceToggle("Pause transfers", prefs.pauseTransfers) {
            music.configure(prefs.copy(pauseTransfers = it))
        }
        PreferenceToggle("Avoid detected metered connections", prefs.unmeteredOnly) {
            music.configure(prefs.copy(unmeteredOnly = it))
        }
        val keptIds = music.library.sets.flatMap { set -> set.tracks.map { it.id } }.toSet()
        val (kept, cached) = music.library.copies.values.partition { it.track.id in keptIds }
        Text(
            "${size(kept.sumOf { it.bytes })} downloaded · ${size(cached.sumOf { it.bytes })} queue cache\n${if (c.offline) "Offline" else music.status}",
            Modifier.padding(15.dp),
        )
        FlatButton(
            if (c.offline) "Reconnect" else "Retry transfers",
            { if (c.offline) c.reconnect() else music.retry() },
        )
    }
}

@Composable
internal fun DownloadButton(
    c: PlayerController,
    id: String,
    name: String,
    tracks: List<Track>,
    inMenu: Boolean = false,
) {
    val saved = c.music.library.sets.firstOrNull { it.id == id }
    if (saved == null && (c.offline || c.profile?.downloadRole != true || tracks.isEmpty())) return
    val quality =
        if ("sparrowDownloadTranscoding" in c.capabilities) c.music.preferences.quality
        else DownloadQuality("original")
    var confirm by remember(id) { mutableStateOf(false) }
    if (!confirm) {
        val title = if (saved != null) "Manage download" else "Download"
        val subtitle = (saved?.quality ?: quality).label
        if (inMenu)
            MenuAction(title, Res.drawable.ic_download, subtitle, next = true) { confirm = true }
        else SettingsRow(title, subtitle, Res.drawable.ic_download, { confirm = true })
    } else
        Column(Modifier.fillMaxWidth().padding(15.dp)) {
            Text(
                if (saved != null) "Remove $name from downloads?"
                else
                    "${tracks.size} tracks · ${quality.label} · approximately ${size(tracks.distinctBy { it.id }.sumOf(quality::estimate))}"
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FlatButton(
                    if (saved != null) "Remove" else "Download",
                    {
                        if (saved != null) c.music.unpin(id)
                        else
                            c.music.pin(
                                DownloadSet(
                                    id,
                                    name,
                                    tracks,
                                    quality,
                                    album =
                                        c.selectedAlbum
                                            ?.takeIf { id == "album:${it.id}" }
                                            ?.copy(song = emptyList()),
                                    playlist =
                                        c.selectedPlaylist
                                            ?.takeIf { id == "playlist:${it.id}" }
                                            ?.copy(entry = emptyList()),
                                )
                            )
                        confirm = false
                    },
                    primary = true,
                )
                FlatButton("Cancel", { confirm = false })
            }
        }
}

@Composable
internal fun DownloadsPage(c: PlayerController) {
    val media = c.music.library
    var removing by remember { mutableStateOf<DownloadSet?>(null) }
    var confirmRemove by remember { mutableStateOf(false) }
    LazyColumn(
        Modifier.fillMaxSize(),
        state = rememberSessionList(c, c.scrollKey("main")),
        contentPadding = PaddingValues(15.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Saved on this device", fontSize = 17.sp)
                    Text(
                        "Downloaded music is also available in Library when offline.",
                        color = Muted,
                        fontSize = 13.sp,
                    )
                }
                Control(Res.drawable.ic_settings, "Downloads & Cache") {
                    c.navigate("Downloads & Cache")
                }
            }
            if (c.offline) FlatButton("Reconnect", c::reconnect)
        }
        if (media.sets.isEmpty())
            item {
                Text(
                    "No downloads yet. Save an album, playlist or track from its menu.",
                    color = Muted,
                )
            }
        for ((kind, title) in
            listOf("album:" to "Albums", "playlist:" to "Playlists", "track:" to "Tracks")) {
            val sets = media.sets.filter { it.id.startsWith(kind) }
            if (sets.isEmpty()) continue
            item {
                Text(title, fontSize = 18.sp)
                HorizontalDivider(color = Muted.copy(alpha = .15f))
            }
            items(sets, key = { it.id }) { set ->
                val ready = media.ready(set)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        Modifier.weight(1f).clickable(
                            enabled = !c.offline || ready.isNotEmpty(),
                            role = Role.Button,
                        ) {
                            c.openDownload(set)
                        },
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DownloadArtwork(c, set)
                        Column(Modifier.weight(1f)) {
                            Text(set.name, fontSize = 16.sp)
                            if (kind == "album:")
                                Text(
                                    set.album?.displayArtist ?: set.tracks.firstOrNull()?.displayArtist.orEmpty(),
                                    fontSize = 13.sp,
                                    color = Muted,
                                )
                            Text(
                                if (ready.size == set.tracks.size)
                                    "${ready.size} ${if (ready.size == 1) "track" else "tracks"} · Downloaded"
                                else "${ready.size}/${set.tracks.size} ready",
                                fontSize = 13.sp,
                                color = Muted,
                            )
                            if (ready.size < set.tracks.size)
                                LinearProgressIndicator(
                                    progress = {
                                        ready.size.toFloat() / set.tracks.size.coerceAtLeast(1)
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                        }
                    }
                    Control(Res.drawable.ic_more_vert, "Manage ${set.name}") {
                        removing = set
                        confirmRemove = false
                    }
                }
            }
        }
    }
    removing?.let { set ->
        val tracks = if (c.offline) media.ready(set) else set.tracks
        ContextSheet(if (confirmRemove) "Remove ${set.name}?" else set.name, { removing = null }) {
            if (confirmRemove) {
                MenuAction("Remove", Res.drawable.ic_close) {
                    c.music.unpin(set.id)
                    removing = null
                }
            } else {
                MenuAction("Play", Res.drawable.ic_play_arrow, enabled = tracks.isNotEmpty()) {
                    removing = null
                    c.play(tracks)
                }
                MenuAction("Shuffle", Res.drawable.ic_shuffle, enabled = tracks.isNotEmpty()) {
                    removing = null
                    c.play(tracks.shuffled(), shuffled = true)
                }
                MenuAction("Remove download", Res.drawable.ic_close, next = true) {
                    confirmRemove = true
                }
            }
        }
    }
}

@Composable
private fun DownloadArtwork(c: PlayerController, set: DownloadSet) {
    val client = requireNotNull(c.client)
    val covers =
        if (set.id.startsWith("playlist:")) set.tracks.mapNotNull { it.coverArt }.distinct().take(4)
        else listOfNotNull(set.coverArt)
    val modifier = Modifier.size(64.dp).clip(RoundedCornerShape(5.dp))
    if (covers.size <= 1) {
        Art(client, covers.firstOrNull(), modifier)
    } else {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(1.dp)) {
            val split = (covers.size + 1) / 2
            for (column in listOf(covers.take(split), covers.drop(split))) {
                Column(
                    Modifier.weight(1f).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    for (cover in column) Art(
                        client,
                        cover,
                        Modifier.weight(1f).fillMaxWidth(),
                    )
                }
            }
        }
    }
}
