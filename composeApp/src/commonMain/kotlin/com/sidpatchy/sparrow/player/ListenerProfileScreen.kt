package com.sidpatchy.sparrow.player

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.extensions.*
import com.sidpatchy.sparrow.opensubsonic.Genre
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import com.sidpatchy.sparrow.opensubsonic.Track
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.jetbrains.compose.resources.DrawableResource

private enum class ProfileRequest { Load, Reset }

@Composable
internal fun ListenerProfileSettings(c: PlayerController, client: OpenSubsonicClient) {
    var profile by remember { mutableStateOf<SonicTasteProfile?>(null) }
    var request by remember { mutableStateOf<ProfileRequest?>(ProfileRequest.Load) }
    var issue by remember { mutableStateOf<String?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    LaunchedEffect(request) {
        val action = request ?: return@LaunchedEffect
        if (c.client !== client || c.offline || "sparrowTasteProfile" !in c.capabilities) return@LaunchedEffect
        val api = SonicClient(client)
        try {
            profile = when (action) {
                ProfileRequest.Load -> api.tasteProfileWithVisualization()
                ProfileRequest.Reset -> api.resetTasteProfile().copy(
                    visualization = profile?.visualization?.copy(tracks = emptyList(), genres = emptyList())
                )
            }
            issue = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            profile = null
            issue = when (action) {
                ProfileRequest.Load -> "Couldn’t load your listener profile."
                ProfileRequest.Reset -> "Couldn’t confirm the reset."
            }
        }
        request = null
    }

    val summary = profile
    val error = issue
    when {
        request != null -> Text(
            if (request == ProfileRequest.Reset) "Resetting listener profile…" else "Loading listener profile…",
            Modifier.padding(15.dp),
            color = Muted,
        )
        error != null -> SettingsRow(
            error,
            "Tap to load the current profile from this server.",
            Res.drawable.ic_person,
            { request = ProfileRequest.Load },
        )
        summary != null -> {
            ListenerProfile(c, client, summary)
            SettingsGroup("Your data") {
                SettingsDescription("Your player sends listening reports to your Sparrow server. The server uses them to recommend music for your account without a third-party service.")
                SettingsDivider()
                SettingsRow(
                    "Reset listener profile",
                    "Clear what this server has learned. Your ratings and listening history are kept.",
                    Res.drawable.ic_person,
                    { confirmReset = true },
                    destructive = true,
                )
            }
        }
    }
    if (confirmReset) ContextSheet(
        "Reset your listener profile?",
        dismiss = { confirmReset = false },
        dismissLabel = "Cancel",
        centered = true,
        footer = {
            HorizontalDivider(color = Color.White.copy(alpha = .13f))
            Box(
                Modifier.fillMaxWidth().heightIn(min = 50.dp).clickable(role = Role.Button) {
                    confirmReset = false
                    request = ProfileRequest.Reset
                },
                contentAlignment = Alignment.Center,
            ) {
                Text("Reset profile", color = MaterialTheme.colorScheme.error, fontSize = 15.sp)
            }
        },
    ) {
        val warning = rememberScrollState()
        Text(
            "Your server will start learning from scratch and clear these totals. " +
                "You’ll keep your ratings and listening history. This can’t be undone.",
            Modifier.fillMaxWidth().verticalScroll(warning).focusable(enabled = warning.maxValue > 0).padding(18.dp),
            fontSize = 15.sp, lineHeight = 21.sp,
        )
    }
}

@Composable
private fun ListenerProfile(c: PlayerController, client: OpenSubsonicClient, profile: SonicTasteProfile) {
    val view = profile.visualization
    val tracks = view?.tracks.orEmpty().filter { it.strength > 0 }.take(6)
    val genres = view?.genres.orEmpty().filter { it.share > 0 }.take(6)
    val songs = profileSongs(c, client, tracks)
    var guide by remember { mutableStateOf(false) }
    if (guide) ProfileGuide(tracks, genres.firstOrNull()) { guide = false }
    val lead = tracks.firstOrNull()
    if (lead != null) {
        ProfileFeature(c, client, tracks, songs[lead.id]) { guide = true }
    } else {
        Column(Modifier.profilePanel(featured = true).padding(18.dp)) {
            if (view != null) {
                ProfileRecord(Modifier.size(78.dp))
                Spacer(Modifier.height(12.dp))
            }
            when {
                view == null -> ProfileHeading("Your listening", "This server shares totals without a track or genre breakdown.")
                !c.queueRadioAvailable -> ProfileHeading("Your listening",
                    "Personal radio is unavailable on this server. As you listen, your strongest tracks and genres will appear here.")
                profile.events == 0L -> ProfileHeading("Your radio starts here",
                    "Choose a song you love. Once you’ve heard more than 40% of it, Sparrow can use it to find music with a similar sound.")
                else -> ProfileHeading("No recent influences yet",
                    "You have listening time on record, but no tracks stand out from the last 180 days. Try playing a favourite again.")
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                if (view != null) Button({ c.navigate("Albums") }, Modifier.heightIn(min = 48.dp)) { Text("Browse albums") }
                TextButton({ guide = true }, Modifier.heightIn(min = 48.dp)) { Text("How it works") }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 590.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        // Leave space for the song title and the genre percentage at large text sizes.
        val compact = maxWidth < 140.dp + with(LocalDensity.current) { 140.sp.toDp() }
        val paired = wide && tracks.size >= 3 && genres.isNotEmpty()
        val gap = 16.dp
        val trackWeight = 1.13f
        val genreWidth = if (paired) (maxWidth - gap) / (trackWeight + 1f) else maxWidth
        // Use the space below a short genre list for the listening totals.
        val stackTotals = paired && tracks.size >= 5 && genres.size <= 2
        Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
            if (paired) {
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    ProfileTracks(c, client, tracks, songs, Modifier.weight(trackWeight).fillMaxHeight())
                    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                        ProfileGenres(c, genres, genreWidth, Modifier.weight(1f))
                        if (stackTotals) ProfileListening(profile, narrow = true)
                    }
                }
            } else {
                if (tracks.size > 1) ProfileTracks(c, client, tracks, songs, compact = compact)
                if (genres.isNotEmpty()) ProfileGenres(c, genres, genreWidth, compact = compact)
            }
            if (!stackTotals) ProfileListening(profile)
        }
    }
}

@Composable
private fun profileSongs(c: PlayerController, client: OpenSubsonicClient, tracks: List<SonicTasteTrack>): Map<String, Track> {
    // The profile has titles and IDs but no artwork or playback metadata. Render it
    // immediately, even when an individual recording is no longer available.
    val songs = remember(client, tracks) { mutableStateMapOf<String, Track>() }
    LaunchedEffect(client, tracks) {
        val requests = Semaphore(2)
        for (track in tracks) {
            val known = c.home.plays.firstOrNull { it.track?.id == track.id }?.track
                ?: c.music.library.copies[track.id]?.track
                ?: c.queue.find { it.id == track.id }
            if (known != null) songs[track.id] = known
            else launch {
                try {
                    val song = requests.withPermit {
                        with(client) { call("getSong", listOf("id" to track.id)).field<Track>("song") }
                    }
                    if (song.id == track.id) songs[track.id] = song
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // The ranking and its explanation still work without a cover.
                }
            }
        }
    }
    return songs
}

private fun Modifier.profilePanel(featured: Boolean = false): Modifier {
    val shape = RoundedCornerShape(18.dp)
    val panel = fillMaxWidth().clip(shape).background(Color.Black.copy(alpha = .25f))
        .border(1.dp, Color.White.copy(alpha = .09f), shape)
    if (!featured) return panel
    return panel.background(Brush.linearGradient(listOf(Color.White.copy(alpha = .05f), Color.White.copy(alpha = .11f))))
}

@Composable
private fun ProfileFeature(
    c: PlayerController, client: OpenSubsonicClient, tracks: List<SonicTasteTrack>, song: Track?, explain: () -> Unit,
) {
    val lead = tracks.first()
    val sameArtist = tracks.count { it.artist.equals(lead.artist, ignoreCase = true) }
    val insight = when {
        !c.queueRadioAvailable -> "Sparrow is learning from the music you play. Personal radio is unavailable on this server."
        lead.artist.isNotBlank() && sameArtist > 1 -> {
            val count = when {
                tracks.size == 2 -> "both of your"
                sameArtist == tracks.size -> "all $sameArtist of your"
                else -> "$sameArtist of your ${tracks.size}"
            }
            "This artist appears on $count most influential tracks. You may hear similar artists on your radio."
        }
        else -> "Sparrow uses this song’s sound, artist and genre to find more music for your radio."
    }
    val accent = LocalPalette.current.accent
    var requestedRadio by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.profilePanel(featured = true)) {
        val wide = maxWidth >= 480.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val artSize = if (wide) minOf(maxWidth * .25f, 174.dp) else minOf(maxWidth * .4f, 140.dp)
        val details: @Composable () -> Unit = {
            val align = if (wide) TextAlign.Start else TextAlign.Center
            Column(horizontalAlignment = if (wide) Alignment.Start else Alignment.CenterHorizontally) {
                val heading = if (tracks.getOrNull(1)?.strength == lead.strength) "A TOP INFLUENCE" else "TOP INFLUENCE"
                Text("$heading  ·  LAST 180 DAYS", color = accent, letterSpacing = .9.sp,
                    fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, textAlign = align)
                Text(lead.title, Modifier.padding(top = 7.dp).semantics { heading() },
                    fontSize = if (wide) 30.sp else 24.sp, lineHeight = if (wide) 35.sp else 29.sp,
                    fontWeight = FontWeight.Bold, textAlign = align, maxLines = 3, overflow = TextOverflow.Ellipsis)
                val artist = song?.displayArtist?.ifBlank { null } ?: lead.artist
                if (artist.isNotBlank()) Text(artist, Modifier.padding(top = 3.dp), fontSize = 16.sp, lineHeight = 21.sp,
                    fontWeight = FontWeight.Medium, textAlign = align, color = Color.White.copy(alpha = .85f))
                Text(insight, Modifier.padding(top = 10.dp), color = Color.White.copy(alpha = .78f),
                    fontSize = 14.sp, lineHeight = 20.sp, textAlign = align)
                FlowRow(
                    Modifier.padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, if (wide) Alignment.Start else Alignment.CenterHorizontally),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    if (c.queueRadioAvailable) ProfileRadioButton(c) { requestedRadio = true }
                    TextButton(explain, Modifier.heightIn(min = 48.dp)) { Text("How it works") }
                }
                if (requestedRadio) c.stationStartIssue?.let { Text(it, color = Muted, fontSize = 13.sp) }
            }
        }
        if (wide) {
            Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Box(Modifier.weight(1f)) { details() }
                RecordSleeve(c, client, song, artSize)
            }
        } else {
            Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(18.dp)) {
                RecordSleeve(c, client, song, artSize)
                details()
            }
        }
    }
}

@Composable
private fun ProfileRadioButton(c: PlayerController, onRequest: () -> Unit) {
    val station = c.personalStation
    val loading = c.startingStation?.key == station.key
    val active = c.currentStation?.key == station.key && !c.queueFinished
    val playing = active && c.playing
    Button(
        onClick = {
            if (playing) c.expanded = true
            else {
                onRequest()
                c.instantPlay(station.key)
            }
        },
        enabled = !loading,
        modifier = Modifier.heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
    ) {
        Symbol(if (playing) Res.drawable.ic_volume_up else Res.drawable.ic_play_arrow, null, Modifier.size(20.dp),
            tint = LocalContentColor.current)
        Spacer(Modifier.width(6.dp))
        Text(when {
            loading -> "Finding music…"
            playing -> "Now playing"
            active -> "Resume ${station.name}"
            else -> "Play ${station.name}"
        }, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun RecordSleeve(c: PlayerController, client: OpenSubsonicClient, song: Track?, size: Dp) {
    Box(Modifier.size(size * 1.62f, size).then(
        if (song == null) Modifier else Modifier.clickable(role = Role.Button) { c.play(listOf(song)) }
            .semantics { contentDescription = "Play ${song.title}" }
    )) {
        ProfileRecord(Modifier.align(Alignment.CenterEnd).size(size), playable = song != null)
        val shape = RoundedCornerShape(6.dp)
        Art(client, song?.coverArt, Modifier.size(size).shadow(10.dp, shape).background(Color(0xFF262629))
            .border(1.dp, Color.White.copy(alpha = .14f), shape))
    }
}

@Composable
private fun ProfileRecord(modifier: Modifier, playable: Boolean = false) {
    val accent = LocalPalette.current.accent
    Box(modifier.shadow(8.dp, CircleShape), contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val radius = size.minDimension / 2
            val black = Color(0xFF080809)
            val sheen = Color(0xFF3B3B40)
            drawCircle(Brush.sweepGradient(0f to black, .16f to sheen, .26f to black, .5f to black,
                .66f to sheen, .78f to black, 1f to black))
            repeat(16) { i ->
                drawCircle(Color.White.copy(alpha = if (i % 4 == 0) .17f else .07f),
                    radius * (.43f + i * .036f), style = Stroke(radius * .009f))
            }
            drawCircle(accent, radius * .34f)
            if (!playable) drawCircle(black, radius * .045f)
        }
        if (playable) Symbol(Res.drawable.ic_play_arrow, null, Modifier.fillMaxSize(.24f), tint = Color.Black)
    }
}

@Composable
private fun ProfileHeading(title: String, detail: String) {
    Text(title, Modifier.semantics { heading() }, fontWeight = FontWeight.Bold, fontSize = 19.sp, lineHeight = 24.sp)
    Text(detail, Modifier.padding(top = 6.dp), color = Muted, fontSize = 14.sp, lineHeight = 20.sp)
}

@Composable
private fun ProfileTracks(
    c: PlayerController, client: OpenSubsonicClient, tracks: List<SonicTasteTrack>,
    songs: Map<String, Track>, modifier: Modifier = Modifier, compact: Boolean = false,
) {
    Column(modifier.profilePanel().padding(vertical = 16.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 10.dp)) {
            val comparison = when {
                tracks.last().strength == tracks.first().strength -> "These tracks have equal influence on your radio."
                tracks.last().strength > tracks.first().strength * .99 -> "These tracks are within 1% of each other."
                else -> "Half a bar means half the influence of the top song."
            }
            ProfileHeading("Track influence", "$comparison Replays add weight. Early skips can reduce it.")
        }
        tracks.forEachIndexed { index, track ->
            val song = songs[track.id]
            val artist = song?.displayArtist?.ifBlank { null } ?: track.artist
            val relative = (track.strength / tracks.first().strength).coerceIn(0.0, 1.0)
            Row(
                Modifier.fillMaxWidth().then(
                    if (song == null) Modifier
                    else Modifier.clickable(role = Role.Button, onClickLabel = "Play ${track.title}") { c.play(listOf(song)) }
                ).semantics(mergeDescendants = true) {
                    contentDescription = listOfNotNull(
                        "${index + 1} ${track.title}", artist.takeIf { it.isNotBlank() },
                        "${profilePercent(relative)} of the top track’s influence",
                    ).joinToString(", ")
                }.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("${index + 1}", Modifier.width(with(LocalDensity.current) { 10.sp.toDp() }), fontSize = 13.sp, color = Muted)
                if (!compact) Art(client, song?.coverArt, Modifier.size(44.dp).clip(RoundedCornerShape(6.dp)))
                Column(Modifier.weight(1f)) {
                    Text(track.title, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (artist.isNotBlank()) Text(artist, fontSize = 13.sp, lineHeight = 18.sp, color = Muted,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Box(Modifier.padding(top = 6.dp).height(4.dp).fillMaxWidth().clip(CircleShape)
                        .background(Color.White.copy(alpha = .12f))) {
                        Spacer(Modifier.fillMaxHeight().fillMaxWidth(relative.toFloat()).background(LocalPalette.current.accent))
                    }
                }
                if (song != null) Symbol(Res.drawable.ic_play_arrow, null, Modifier.size(19.dp), tint = Muted)
                else Spacer(Modifier.width(19.dp))
            }
        }
    }
}

internal fun profilePercent(fraction: Double): String = when {
    fraction <= 0 -> "0%"
    fraction < .01 -> "<1%"
    fraction >= 1 -> "100%"
    fraction > .99 -> ">99%"
    else -> "${(fraction * 100).roundToInt()}%"
}

@Composable
private fun ProfileGenres(
    c: PlayerController, genres: List<SonicTasteGenre>, width: Dp, modifier: Modifier = Modifier, compact: Boolean = false,
) {
    // The server only returns the leading tags. Keep the remainder in the chart
    // rather than inflating those tags to fill the circle.
    val remainder = 1.0 - genres.sumOf { it.share }
    val slices = if (remainder > .000001) genres + SonicTasteGenre("Other genres", remainder) else genres
    val accent = LocalPalette.current.accent
    val colors = slices.indices.map { i ->
        if (i == 0) accent else Color.White.copy(alpha = .90f - .65f * (i - 1) / (slices.size - 2).coerceAtLeast(1))
    }
    Column(modifier.profilePanel().padding(vertical = 16.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 10.dp)) {
            val detail = if (slices.size == 1) "This is the only genre tag among the songs shaping your radio."
                else "Sparrow adds up the influence of all songs in each genre. Choose a genre to browse."
            ProfileHeading("Genre mix", detail)
        }
        slices.forEachIndexed { i, genre ->
            val browse = i < genres.size
            // Center a single genre in the space beside the tracks. Stacked panels can grow freely.
            val row = if (slices.size == 1) Modifier.fillMaxHeight() else Modifier
            Row(row.fillMaxWidth().then(
                if (browse) Modifier.clickable(role = Role.Button, onClickLabel = "Browse ${genre.name}") {
                    c.openGenre(Genre(genre.name))
                } else Modifier.semantics(mergeDescendants = true) {}
            ).heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (i == 0) {
                    val style = LocalTextStyle.current.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold, lineHeight = 23.sp)
                    val name = rememberTextMeasurer().measure(genre.name, style)
                    val word = with(LocalDensity.current) { name.multiParagraph.intrinsics.minIntrinsicWidth.toDp() }
                    // Allow for the ring, two gaps, the chevron and padding before placing the name beside the ring.
                    val stack = compact || width < 100.dp + 24.dp + 16.dp + 32.dp + word
                    if (!stack) GenreChart(slices, colors)
                    Column(Modifier.weight(1f), horizontalAlignment = if (stack) Alignment.CenterHorizontally else Alignment.Start) {
                        if (stack) {
                            GenreChart(slices, colors)
                            Spacer(Modifier.height(8.dp))
                        }
                        Text(genre.name, style = style, textAlign = if (stack) TextAlign.Center else TextAlign.Start)
                        Text(profilePercent(genre.share), color = accent, fontSize = 24.sp, lineHeight = 30.sp,
                            fontWeight = FontWeight.Bold)
                    }
                } else {
                    Spacer(Modifier.size(10.dp).background(colors[i], CircleShape))
                    if (compact) {
                        Column(Modifier.weight(1f)) {
                            Text(genre.name, fontSize = 14.sp, lineHeight = 19.sp)
                            Text(profilePercent(genre.share), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                    } else {
                        Text(genre.name, Modifier.weight(1f), fontSize = 14.sp, lineHeight = 19.sp)
                        Text(profilePercent(genre.share), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                if (browse) Symbol(Res.drawable.ic_chevron_right, null, Modifier.size(16.dp), tint = Muted)
                else Spacer(Modifier.width(16.dp))
            }
        }
    }
}

@Composable
private fun GenreChart(slices: List<SonicTasteGenre>, colors: List<Color>) {
    Canvas(Modifier.size(100.dp).padding(7.dp)) {
        var angle = -90f
        slices.forEachIndexed { i, genre ->
            val sweep = (360 * genre.share).toFloat()
            val gap = if (slices.size == 1) 0f else minOf(2.5f, sweep * .2f)
            drawArc(colors[i], angle + gap / 2, sweep - gap, useCenter = false, style = Stroke(12.dp.toPx()))
            angle += sweep
        }
    }
}

@Composable
private fun ProfileListening(profile: SonicTasteProfile, narrow: Boolean = false) {
    val total = profile.listenedMs.coerceAtLeast(0)
    val radio = profile.radioMs.coerceIn(0, total)
    val share = if (total > 0) radio.toDouble() / total else 0.0
    val accent = LocalPalette.current.accent
    fun time(ms: Long) = when {
        ms == 0L && total >= 60_000 -> "0 min"
        ms in 1..999 -> "<1 sec"
        ms < 60_000 -> "${ms / 1_000} sec"
        total < 3_600_000 && ms / 1_000 % 60 != 0L -> "${ms / 60_000} min ${ms / 1_000 % 60} sec"
        else -> offlineTime(ms)
    }
    Column(Modifier.profilePanel().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Listening since reset", Modifier.semantics { heading() }, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        if (total > 0) {
            Text(time(total), fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold)
            Box(Modifier.fillMaxWidth().height(9.dp).clip(CircleShape).background(Color.White.copy(alpha = .32f))) {
                Spacer(Modifier.fillMaxHeight().fillMaxWidth(share.toFloat()).background(accent))
            }
            val breakdown: @Composable () -> Unit = {
                Text("Radio · ${time(radio)} (${profilePercent(share)})", color = accent, fontSize = 14.sp)
                Text("Other listening · ${time(total - radio)}", fontSize = 14.sp)
            }
            if (narrow) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { breakdown() }
            else FlowRow(horizontalArrangement = Arrangement.spacedBy(22.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                breakdown()
            }
            fun count(n: Long, label: String): String {
                val value = n.toString().reversed().chunked(3).joinToString(",").reversed()
                return "$value $label" + if (n == 1L) "" else "s"
            }
            Text("Your player recorded ${count(profile.events, "play")} across ${count(profile.tracks, "track")} " +
                "in ${count(profile.sessions, "session")}. Partial plays count too.",
                fontSize = 14.sp, lineHeight = 20.sp, color = Muted)
        } else {
            Text(if (profile.visualization?.tracks.isNullOrEmpty())
                "Listening time appears here when you finish, skip or stop a song."
                else "Your history can shape your radio even when your player hasn’t reported any listening time.",
                fontSize = 14.sp, lineHeight = 20.sp, color = Muted)
        }
    }
}

@Composable
private fun ProfileGuide(tracks: List<SonicTasteTrack>, genre: SonicTasteGenre?, dismiss: () -> Unit) {
    ContextSheet("How Sparrow learns", dismiss, centered = true) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).focusable().padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)) {
            if (tracks.size >= 2) {
                val first = tracks[0]
                val second = tracks[1]
                val comparison = profilePercent(second.strength / first.strength)
                val example = when {
                    second.title == first.title -> "The second track has $comparison of the first track’s influence."
                    second.strength == first.strength -> "“${first.title}” and “${second.title}” have equal influence."
                    second.strength > first.strength * .99 -> "“${first.title}” and “${second.title}” have nearly equal influence."
                    else -> "“${second.title}” has $comparison of the influence of “${first.title}”."
                }
                GuideItem(Res.drawable.ic_album, "Reading the bars",
                    "$example A song you choose can outrank one you hear more often on shuffle. Your star ratings are separate.")
            }
            if (genre != null) {
                GuideItem(Res.drawable.ic_library_music, "Reading the genre mix",
                    "${genre.name} accounts for ${profilePercent(genre.share)} of the influence from songs with genre tags. " +
                        "Your station can play a different mix. To hear more of a genre, choose songs from it and play them through.")
            }
            GuideItem(Res.drawable.ic_repeat, "Choices and skips",
                "Listening past 40% of a track counts in its favour. Replays carry extra weight. Skipping early can reduce a track’s influence.")
            GuideItem(Res.drawable.ic_tune, "Your radio",
                "Sparrow uses the sound, artist and genre of tracks you enjoy to find others. Staying with a station can also give more weight to the track it started from.")
            GuideItem(Res.drawable.ic_timer, "Recent listening matters more",
                "A play today carries twice the weight of the same play 45 days ago. Sparrow looks back up to 180 days, starting after your last reset.")
            GuideItem(Res.drawable.ic_queue_music, "What the totals include",
                "A session groups tracks in a queue or a radio run. Your player counts time you heard, excluding pauses, buffering and time you jumped over. Older plays from your history, including Plex imports, can shape radio without adding time here.")
        }
    }
}

@Composable
private fun GuideItem(icon: DrawableResource, title: String, detail: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        SettingsIcon(icon, LocalPalette.current.accent)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, Modifier.semantics { heading() }, fontWeight = FontWeight.SemiBold)
            Text(detail, fontSize = 14.sp, lineHeight = 20.sp, color = Color.White.copy(alpha = .75f))
        }
    }
}
