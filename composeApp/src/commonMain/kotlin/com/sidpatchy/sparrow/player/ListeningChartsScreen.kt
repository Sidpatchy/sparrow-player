package com.sidpatchy.sparrow.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.extensions.*
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlinx.coroutines.CancellationException

internal val chartPages =
    listOf("Top Artists", "Top Albums", "Top Tracks", "Top releases by year", "Listening activity")

@Composable
internal fun ListeningChartMenu(c: PlayerController, client: OpenSubsonicClient) {
    SettingsPage {
        if ("sparrowListeningCharts" in c.capabilities && !c.offline) {
            SettingsGroup("YOUR LISTENING") {
                SettingsRow(
                    "Top Artists",
                    "Most-played artists",
                    Res.drawable.ic_person,
                    { c.navigate("Top Artists") },
                )
                SettingsRow(
                    "Top Albums",
                    "Most-played releases",
                    Res.drawable.ic_album,
                    { c.navigate("Top Albums") },
                )
                SettingsRow(
                    "Top Tracks",
                    "Most-played songs",
                    Res.drawable.ic_library_music,
                    { c.navigate("Top Tracks") },
                )
                SettingsRow(
                    "Top releases by year",
                    "Your favorites from a release year or decade",
                    Res.drawable.ic_album,
                    { c.navigate("Top releases by year") },
                )
                SettingsRow(
                    "Listening activity",
                    "Historical listening, including Plex imports",
                    Res.drawable.ic_settings,
                    { c.navigate("Listening activity") },
                )
            }
        } else Text("Find an artist, album or track.", color = Muted)
    }
}

@Composable
internal fun ListeningChartPage(c: PlayerController, client: OpenSubsonicClient) {
    if (c.page == "Listening activity") {
        ListeningActivityPage(c, client)
        return
    }
    val best = c.page == "Top releases by year"
    val kind =
        when (c.page) {
            "Top Artists" -> "artist"
            "Top Tracks" -> "track"
            else -> "album"
        }
    var period by remember(c.page) { mutableStateOf("all") }
    var releaseYear by remember(c.page) { mutableStateOf("") }
    var decade by remember(c.page) { mutableStateOf(false) }
    var data by remember(c.page) { mutableStateOf<ListeningChart?>(null) }
    var error by remember(c.page) { mutableStateOf("") }
    var loading by remember(c.page) { mutableStateOf(false) }
    val year =
        releaseYear.toIntOrNull()?.takeIf {
            it in 1..9999 && (!decade || it % 10 == 0 && it <= 9990)
        }
    LaunchedEffect(client, kind, period, year, decade) {
        data = null
        error = ""
        if (best && year == null) return@LaunchedEffect
        loading = true
        try {
            data =
                SparrowClient(client)
                    .listeningChart(
                        kind,
                        period,
                        if (best) year else null,
                        if (best) year?.plus(if (decade) 9 else 0) else null,
                    )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Unable to load listening rankings"
        } finally {
            loading = false
        }
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        state = remember { LazyListState() },
        contentPadding = browseContentPadding(15.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text(
                if (best) "Top releases by release date" else c.page,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                "Ranked by your plays. All time includes historical Plex play counters; date ranges use recorded play dates.",
                fontSize = 13.sp,
                color = Muted,
            )
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val periods =
                    linkedMapOf(
                        "all" to "All time",
                        "7" to "7 days",
                        "30" to "30 days",
                        "90" to "90 days",
                        "year" to "This year",
                        "365" to "365 days",
                    )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    periods.entries.take(3).forEach { (value, label) ->
                        FilterChip(period == value, { period = value }, { Text(label) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    periods.entries.drop(3).forEach { (value, label) ->
                        FilterChip(period == value, { period = value }, { Text(label) })
                    }
                }
                if (best) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!decade, { decade = false }, { Text("Year") })
                        FilterChip(decade, { decade = true }, { Text("Decade") })
                    }
                    SparrowTextField(
                        "release-year",
                        releaseYear,
                        { releaseYear = it.filter(Char::isDigit).take(4) },
                        if (decade) "Decade start (e.g. 1990)" else "Release year (e.g. 1995)",
                        Modifier.fillMaxWidth(),
                        kind = TextEntryKind.Number,
                    )
                }
            }
        }
        if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (error.isNotBlank()) item { Text(error, color = MaterialTheme.colorScheme.error) }
        val entries = data?.items.orEmpty()
        if (data != null && entries.isEmpty())
            item { Text("No plays in this selection.", color = Muted) }
        if (kind == "track" && entries.any { it.trackItem != null })
            item {
                FlatButton(
                    "Play available tracks",
                    { c.play(entries.mapNotNull { it.trackItem }) },
                    Modifier.fillMaxWidth(),
                )
            }
        itemsIndexed(entries) { index, item ->
            val available =
                item.artistItem != null || item.albumItem != null || item.trackItem != null
            Row(
                Modifier.fillMaxWidth()
                    .then(
                        if (available)
                            Modifier.clickable {
                                item.artistItem?.let { c.openArtist(it) }
                                    ?: item.albumItem?.let { c.openAlbum(it) }
                                    ?: item.trackItem?.let { c.play(listOf(it)) }
                            }
                        else Modifier
                    )
                    .padding(vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("${index+1}", Modifier.width(30.dp), color = Muted)
                Art(
                    client,
                    item.artistItem?.coverArt
                        ?: item.albumItem?.coverArt
                        ?: item.trackItem?.coverArt,
                    Modifier.size(54.dp),
                    person = kind == "artist",
                )
                Column(Modifier.weight(1f)) {
                    val artistName = if (LocalRomanizedArtists.current)
                        item.artistItem?.displayName ?: item.sparrowRomanizedArtist ?: item.artist
                    else item.artist
                    Text(if (kind == "artist") artistName.ifBlank { item.name } else item.name,
                        fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    Text(
                        listOfNotNull(
                                artistName.takeIf { kind != "artist" && it.isNotBlank() },
                                item.releaseYear?.toString()?.takeIf { kind == "album" },
                                if (!available) "History only" else null,
                            )
                            .joinToString(" · "),
                        color = Muted,
                        fontSize = 13.sp,
                    )
                }
                Text("${item.plays} plays", color = Muted, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun ListeningActivityPage(c: PlayerController, client: OpenSubsonicClient) {
    var activity by remember { mutableStateOf<PlexActivity?>(null) }
    var stats by remember { mutableStateOf<ListeningStats?>(null) }
    var error by remember { mutableStateOf("") }
    var bucketType by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(client) {
        try {
            val api = SparrowClient(client)
            stats = api.listeningStats()
            activity = api.listeningActivity()
            bucketType = activity?.buckets?.mapNotNull { it.timespan }?.distinct()?.minOrNull()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message.orEmpty()
        }
    }
    SettingsPage {
        SettingsGroup("LIFETIME PLAYS") {
            stats?.let {
                Text(
                    "${it.serverPlays} Sparrow plays\n${it.plexPlays} Plex plays · ${it.datedPlexPlays} dated events",
                    Modifier.padding(15.dp),
                )
                Text(
                    "${it.plexSkips} Plex skips · ${it.plexRatedItems} rated items · ${it.plexResumeItems} saved offsets",
                    Modifier.padding(15.dp),
                    fontSize = 13.sp,
                    color = Muted,
                )
            }
        }
        SettingsGroup("PLEX ACTIVITY SUMMARIES") {
            Text(
                "Track-type summaries are not specific to a music library. Bucket resolutions can overlap, so Sparrow displays one resolution at a time.",
                Modifier.padding(15.dp),
                fontSize = 13.sp,
                color = Muted,
            )
            val buckets = activity?.buckets.orEmpty()
            buckets
                .mapNotNull { it.timespan }
                .distinct()
                .sorted()
                .forEach { type ->
                    FilterChip(
                        bucketType == type,
                        { bucketType = type },
                        { Text("Plex timespan $type") },
                    )
                }
            buckets
                .filter { it.timespan == bucketType }
                .groupBy { it.source to it.deviceId }
                .forEach { (key, values) ->
                    Text(
                        "${key.first} · Device ${key.second?:"unknown"}\n${values.size} buckets · ${values.sumOf{it.plays?:0}} plays · ${values.sumOf{it.duration?:0}/60} minutes",
                        Modifier.padding(12.dp),
                        fontSize = 14.sp,
                    )
                }
            if (activity != null && buckets.isEmpty())
                Text("No imported Plex activity summaries.", Modifier.padding(15.dp), color = Muted)
        }
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
    }
}
