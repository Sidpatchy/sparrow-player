package com.sidpatchy.sparrow.player

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.opensubsonic.Track
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*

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
private fun Choice(title: String, value: String, options: List<String>, choose: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    SettingsRow(title, value, Res.drawable.ic_settings, { open = true })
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
            val formats = listOf("original", "opus", "mp3")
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
    if (c.offline || c.profile?.downloadRole != true || tracks.isEmpty()) return
    val saved = c.music.library.sets.firstOrNull { it.id == id }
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
                        else c.music.pin(DownloadSet(id, name, tracks, quality))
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
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(15.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text(if (c.offline) "Offline · Saved on this device" else c.music.status, color = Muted)
        }
        item { FlatButton("Downloads & Cache", { c.navigate("Downloads & Cache") }) }
        if (c.offline) item { FlatButton("Reconnect", c::reconnect) }
        items(media.sets, key = { "set:${it.id}" }) { set ->
            val ready = set.tracks.filter { it.id in media.copies }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(set.name)
                    Text(
                        "${ready.size}/${set.tracks.size} ready · ${set.quality.label}",
                        fontSize = 13.sp,
                        color = Muted,
                    )
                }
                Control(
                    Res.drawable.ic_play_arrow,
                    "Play ${set.name}",
                    enabled = ready.isNotEmpty(),
                ) {
                    c.play(ready)
                }
                Control(Res.drawable.ic_close, "Remove ${set.name}") { removing = set }
            }
        }
        item { Text("Available tracks (${media.copies.size})") }
        val tracks = media.copies.values.map { it.track }
        items(tracks.size, key = { "song:${tracks[it].id}" }) { i ->
            val track = tracks[i]
            SettingsRow(
                track.title,
                track.artist,
                Res.drawable.ic_play_arrow,
                { c.play(tracks, i) },
            )
        }
    }
    removing?.let { set ->
        ContextSheet("Remove ${set.name}?", { removing = null }) {
            MenuAction("Remove", Res.drawable.ic_close) {
                c.music.unpin(set.id)
                removing = null
            }
        }
    }
}
