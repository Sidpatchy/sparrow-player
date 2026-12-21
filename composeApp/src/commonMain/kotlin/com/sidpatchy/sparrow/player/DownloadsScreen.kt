package com.sidpatchy.sparrow.player

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.opensubsonic.Track
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlinx.coroutines.launch

@Composable
internal fun PreferenceToggle(
    title: String,
    checked: Boolean,
    subtitle: String? = null,
    enabled: Boolean = true,
    change: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change)
            .heightIn(min = 58.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium,
                color = if (enabled) TextPrimary else Muted)
            subtitle?.let { Text(it, fontSize = 13.sp, color = Muted) }
        }
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun Choice(title: String, value: String, options: List<String>, detail: String? = null, choose: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    SettingsRow(title, value, Res.drawable.ic_tune, { open = true }, detail = detail, value = true)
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
    if (bytes < 1024) return "$bytes B"
    val mib = bytes / (1024.0 * 1024)
    if (mib >= 1024) return "${kotlin.math.round(mib / 102.4) / 10} GiB"
    return if (mib < 1) "${bytes / 1024} KiB" else "${mib.toInt()} MiB"
}

@Composable
private fun ActiveDownload(progress: DownloadProgress) {
    val total = progress.total
    val bytes = progress.bytes
    Text("Downloading ${progress.track.title}", fontWeight = FontWeight.Medium,
        maxLines = 2, overflow = TextOverflow.Ellipsis)
    if (total != null && total > 0) {
        val fraction = (bytes.toFloat() / total).coerceIn(0f, 1f)
        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
        Text("${size(bytes)} of ${size(total)} · ${(fraction * 100).toInt()}%", fontSize = 13.sp, color = Muted)
    } else {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(if (bytes == 0L) "Preparing audio…" else "${size(bytes)} received", fontSize = 13.sp, color = Muted)
    }
}

@Composable
private fun StorageMeter(label: String, value: String, fraction: Float) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(value, color = Muted, fontSize = 13.sp)
        }
        LinearProgressIndicator(
            progress = { fraction.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp)),
            trackColor = Color.White.copy(alpha = .10f),
        )
    }
}

@Composable
internal fun DownloadSettings(c: PlayerController) {
    val music = c.music
    val prefs = music.preferences
    val encoded = "sparrowDownloadTranscoding" in c.capabilities
    val quality = prefs.quality
    var replace by remember { mutableStateOf(false) }
    val keptIds = music.library.sets.flatMap { set -> set.tracks.map { it.id } }.toSet()
    val (kept, cached) = music.library.copies.values.partition { it.track.id in keptIds }
    val keptBytes = kept.sumOf { it.bytes }
    val cacheBytes = cached.sumOf { it.bytes }
    val budgetBytes = prefs.cacheMiB * 1024L * 1024
    val status = when {
        c.offline -> "Offline"
        prefs.pauseTransfers -> "Transfers paused"
        !MediaFiles.available() -> "Offline storage requires HTTPS on this browser"
        else -> music.status.ifBlank { "Ready" }
    }
    SettingsHeading("Music on this device", "See how long you can listen without a connection.")
    SettingsGroup("AUDIO STORAGE") {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val offlineMs = music.library.copies.values.sumOf { it.track.duration * 1_000L }
            Text(offlineTime(offlineMs), fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Text("Available offline", color = Muted, fontSize = 13.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(size(keptBytes), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text("Saved music · ${kept.size} tracks", fontSize = 12.sp, color = Muted)
                }
                Column(Modifier.weight(1f)) {
                    Text(size(cacheBytes), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text("Automatic cache · ${cached.size} tracks", fontSize = 12.sp, color = Muted)
                }
            }
            if (budgetBytes > 0) StorageMeter("Automatic cache budget", "${size(cacheBytes)} / ${size(budgetBytes)}",
                cacheBytes.toFloat() / budgetBytes)
            else Text("Automatic caching is disabled.", color = Muted, fontSize = 13.sp)
            if (keptIds.isNotEmpty()) StorageMeter("Saved tracks ready", "${kept.size} / ${keptIds.size}",
                kept.size.toFloat() / keptIds.size)
        }
    }
    SettingsGroup("TRANSFERS & NETWORK") {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val active = music.downloading
            if (active != null) ActiveDownload(active)
            else {
                Text(status, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                if (status.startsWith("Caching ")) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            FlatButton(if (c.offline) "Reconnect" else "Retry transfers",
                { if (c.offline) c.reconnect() else music.retryDownloads() },
                Modifier.fillMaxWidth(), enabled = !prefs.pauseTransfers && active == null || c.offline)
        }
        SettingsDivider()
        PreferenceToggle("Pause transfers", prefs.pauseTransfers,
            subtitle = "Temporarily stop downloading and queue caching.") {
            music.configure(music.preferences.copy(pauseTransfers = it))
        }
        SettingsDivider()
        PreferenceToggle("Allow transfers on cellular", !prefs.unmeteredOnly,
            subtitle = "Allow downloads on detected metered networks, including mobile data.") {
            music.configure(music.preferences.copy(unmeteredOnly = !it))
        }
        SettingsDescription("Sparrow prepares your queue automatically and keeps earlier music until it needs the space. Transfers wait when playback needs the connection.")
    }
    SettingsGroup("AUTOMATIC CACHE") {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("${offlineTime(c.offlineQueueMs)} of your queue ready offline", color = Muted, fontSize = 13.sp)
            val queued = c.queue.asSequence().drop(c.index).map { it.id }.toSet()
            val radioMs = music.library.readyRadio.filter { it.id !in queued }.sumOf { it.duration * 1_000L }
            if (radioMs > 0) Text("${offlineTime(radioMs)} of offline radio", color = Muted, fontSize = 13.sp)
        }
        SettingsDivider()
        val times = listOf(0, 30, 60, 120, 240, 480, 720, 1440)
        fun label(minutes: Int) = if (minutes == 0) "Off" else offlineTime(minutes * 60_000L)
        Choice("Upcoming music", label(prefs.upcomingMinutes), times.map(::label)) {
            music.configure(music.preferences.copy(upcomingMinutes = times[it]))
        }
        if (c.personalMixes) {
            PreferenceToggle("Prepare instant mixes", prefs.prepareMixes,
                "Share the cache with Your Radio, your default and pinned mixes.", enabled = prefs.cacheMiB > 0 && prefs.upcomingMinutes > 0) {
                music.configure(music.preferences.copy(prepareMixes = it))
            }
            if (prefs.prepareMixes && prefs.cacheMiB > 0 && prefs.upcomingMinutes > 0) for (mix in c.instantMixes) {
                val ready = c.cachedStationTracks(mix).sumOf { it.duration * 1000L }
                PreferenceToggle(mix.name, mix.key !in c.home.skipPreparation, "${offlineTime(ready)} available offline") {
                    c.prepareMix(mix.key, it)
                }
            }
        }
        SettingsDivider()
        val limits = listOf(0, 128, 256, 512, 1024, 2048, 4096, 8192)
        Choice("Cache budget", "${prefs.cacheMiB} MiB", limits.map { "$it MiB" }) {
            music.configure(music.preferences.copy(cacheMiB = limits[it]))
        }
        SettingsDescription("Automatic cache uses the current streaming quality. Original-quality audio may reach the storage limit before the time target. Explicit downloads have their own quality setting.")
    }
    SettingsGroup("DOWNLOAD QUALITY") {
        if (encoded) {
            val formats = music.downloadFormats
            Choice("Format", quality.format.uppercase(), formats.map { it.uppercase() }) {
                music.configure(prefs.copy(quality = quality.copy(format = formats[it])))
            }
            if (quality.format != "original") {
                SettingsDivider()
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
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val budget = prefs.artworkCacheMiB * 1024L * 1024
            if (budget > 0) StorageMeter("Artwork stored", "${size(usage)} / ${size(budget)}", usage.toFloat() / budget)
            else Text("${size(usage)} stored", fontSize = 13.sp, color = Muted)
            Text("Downloaded album art is kept separately.", color = Muted, fontSize = 13.sp)
            FlatButton("Clear browsing artwork", {
                scope.launch {
                    status = if (runCatching { music.trimBrowsingArtwork(0) }.isSuccess) "" else
                        "Could not clear artwork cache"
                    usage = runCatching { music.browsingArtworkUsage() }.getOrDefault(0)
                }
            }, Modifier.fillMaxWidth())
            if (status.isNotEmpty()) Text(status, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun downloadTargets(c: PlayerController): Map<String, DownloadQuality> {
    val encoded = "sparrowDownloadTranscoding" in c.capabilities
    return remember(c.music.library.sets, encoded) { c.music.downloadTargets(encoded) }
}

@Composable
private fun pendingDownloads(c: PlayerController, targets: Map<String, DownloadQuality>): Set<String> {
    val copies = c.music.library.copies
    return remember(targets, copies, c.offline) {
        targets.filter { (id, quality) ->
            val copy = copies[id]
            copy == null || !c.offline && copy.quality != quality
        }.keys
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
        val subtitle = if (saved == null) quality.label else {
            val pending = pendingDownloads(c, downloadTargets(c))
            val ready = saved.tracks.count { it.id !in pending }
            when {
                saved.tracks.any { it.id in c.music.failedDownloads } -> "Needs retry"
                ready < saved.tracks.size -> "$ready/${saved.tracks.size} ready · ${saved.quality.label}"
                else -> "Downloaded · ${saved.quality.label}"
            }
        }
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
private fun DownloadActivity(c: PlayerController, pending: Int, total: Int) {
    val music = c.music
    val paused = music.preferences.pauseTransfers
    val active = music.downloading
    val failed = music.failedDownloads.size
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("${total - pending} of $total saved at requested quality", color = Muted, fontSize = 13.sp)
        when {
            c.offline -> Text("Downloads will resume when connected.")
            paused -> Text("Transfers paused")
            active != null -> ActiveDownload(active)
            failed < pending || music.failedDownloads.values.any { it < 3 } ->
                Text(music.status.ifBlank { "Queued" })
        }
        if (failed > 0) Text(if (failed == 1) "1 track needs a retry" else "$failed tracks need a retry",
            fontSize = 14.sp, color = Muted)
        if (!c.offline) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FlatButton(if (paused) "Resume transfers" else "Pause transfers", {
                music.configure(music.preferences.copy(pauseTransfers = !paused))
            })
            if (failed > 0 && !paused && active == null)
                FlatButton("Retry failed", music::retryDownloads, primary = true)
        }
    }
}

@Composable
internal fun DownloadsPage(c: PlayerController) {
    val media = c.music.library
    val targets = downloadTargets(c)
    val pending = pendingDownloads(c, targets)
    var removing by remember { mutableStateOf<DownloadSet?>(null) }
    var confirmRemove by remember { mutableStateOf(false) }
    LazyColumn(
        Modifier.fillMaxSize(),
        state = remember { LazyListState() },
        contentPadding = browseContentPadding(15.dp),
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
        if (pending.isNotEmpty()) item { DownloadActivity(c, pending.size, targets.size) }
        if (media.copies.isNotEmpty()) item {
            Text("Available offline", fontSize = 18.sp)
            if (c.canResumeCachedQueue && !c.playing) {
                MenuAction("Resume listening", Res.drawable.ic_play_arrow,
                    if (c.offlineQueueMs > 0) "${offlineTime(c.offlineQueueMs)} of your queue ready" else "Continue with the next cached track",
                ) { c.resumeCachedQueue() }
            }
            MenuAction("Shuffle cached music", Res.drawable.ic_shuffle, "${media.copies.size} tracks on this device") {
                c.shuffleCachedMusic()
            }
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
                val remaining = set.tracks.count { it.id in pending }
                val failed = set.tracks.firstOrNull { it.id in c.music.failedDownloads }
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
                                when {
                                    failed != null -> "Needs retry · ${failed.title}"
                                    ready.size < set.tracks.size -> "${ready.size}/${set.tracks.size} ready"
                                    remaining > 0 -> "Updating quality · $remaining remaining"
                                    else -> "${ready.size} ${if (ready.size == 1) "track" else "tracks"} · Downloaded"
                                },
                                fontSize = 13.sp,
                                color = Muted,
                            )
                            if (remaining > 0)
                                LinearProgressIndicator(
                                    progress = {
                                        1f - remaining.toFloat() / set.tracks.size.coerceAtLeast(1)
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

internal fun offlineTime(ms: Long): String {
    if (ms in 1..<60_000) return "<1 min"
    val minutes = ms / 60_000
    val hours = minutes / 60
    return when {
        hours == 0L -> "$minutes min"
        minutes % 60 == 0L -> "$hours hr"
        else -> "$hours hr ${minutes % 60} min"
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
