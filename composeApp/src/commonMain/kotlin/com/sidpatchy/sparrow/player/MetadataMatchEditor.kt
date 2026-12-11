package com.sidpatchy.sparrow.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.extensions.*
import com.sidpatchy.sparrow.opensubsonic.Track

@Composable
internal fun MetadataMatchEditor(
    api: SparrowClient,
    item: CatalogMetadata,
    title: String,
    artist: String,
    localTracks: List<Track>,
    localDuration: Int,
    busy: Boolean,
    dirty: Boolean,
    run: (String, suspend () -> Unit) -> Unit,
    saved: suspend (CatalogMetadata) -> Unit,
) {
    var query by remember(item.scope, item.id) { mutableStateOf(title) }
    var credit by remember(item.scope, item.id) { mutableStateOf(if (item.scope == "artist") "" else artist) }
    var results by remember(item.scope, item.id) { mutableStateOf<List<MetadataMatchCandidate>?>(null) }
    var preview by remember(item.scope, item.id) { mutableStateOf<MetadataMatchPreview?>(null) }
    var remove by remember(item.scope, item.id) { mutableStateOf(false) }
    val label = when (item.scope) { "edition" -> "album"; "artist" -> "artist"; else -> "recording" }
    fun search() {
        if (query.isBlank()) return
        run("Searching MusicBrainz…") {
            results = api.searchMetadataMatches(item.scope, item.id, query.trim(), credit.trim())
            preview = null
        }
    }
    fun compare(matchId: String) = run("Loading comparison…") {
        preview = api.metadataMatch(item.scope, item.id, matchId)
    }
    val comparison = preview
    if (remove) {
        MetadataSection(if (item.matchId != null) "Remove online match?" else "Keep local metadata?") {
            Text("Sparrow will use local metadata and stop automatically matching this $label. " +
                (if (item.versions > 1) "Shared details apply to all ${item.versions} versions. " else "") +
                "You can choose a new match later.", color = Muted, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FlatButton("Cancel", { remove = false }, Modifier.weight(1f), enabled = !busy)
                FlatButton("Keep local metadata", {
                    run("Keeping local metadata…") {
                        val value = api.setMetadataMatch(item.scope, item.id)
                        remove = false
                        saved(value)
                    }
                }, Modifier.weight(1f), enabled = !busy && !dirty, primary = true)
            }
        }
    } else if (comparison != null) {
        TextButton({ preview = null }, enabled = !busy) { Text("Back to search") }
        MetadataSection("Compare match", "MusicBrainz · $label") {
            MatchDescription(comparison.candidate)
            if (comparison.versions > 1)
                Text("Album details will apply to all ${comparison.versions} versions. Track changes apply only to this version.",
                    fontSize = 13.sp, color = Muted)
            if (item.scope == "track" && localDuration > 0 && comparison.candidate.duration > 0)
                Text("Your track: ${duration(localDuration * 1000L)} · Match: ${duration(comparison.candidate.duration * 1000L)}",
                    fontSize = 13.sp, color = Muted)
            if (item.scope == "edition") {
                Text(
                    listOfNotNull("${comparison.changes.size} tracks matched",
                        comparison.unmatched.takeIf { it > 0 }?.let { "$it unmatched" },
                        comparison.pinned.takeIf { it > 0 }?.let { "$it individually matched" }).joinToString(" · "),
                    fontSize = 13.sp, fontWeight = FontWeight.Medium,
                )
                if (comparison.unmatched > 0)
                    Text("Unmatched tracks keep their indexed details. Check the tracklists before applying.",
                        fontSize = 13.sp, color = Muted)
                val changes = comparison.changes.associateBy { it.id }
                CompareTracklists(
                    localTracks.map { track ->
                        val change = changes[track.id]
                        val text = if (change != null && change.before != change.after) "${track.title} → ${change.after}"
                            else track.title
                        "${track.discNumber.coerceAtLeast(1)}.${track.track}  $text"
                    },
                    comparison.tracks.map { "${it.disc}.${it.position}  ${it.title} · ${duration(it.duration * 1000L)}" },
                )
            }
            Text("Keeps your file, listening history, ratings and manual artwork or text edits.",
                fontSize = 13.sp, color = Muted)
            if (dirty) Text("Save or discard your other edits before changing the match.", fontSize = 13.sp, color = Muted)
            FlatButton("Apply match", {
                run("Applying match…") {
                    val value = api.setMetadataMatch(item.scope, item.id, comparison)
                    preview = null
                    saved(value)
                }
            }, Modifier.fillMaxWidth(), enabled = !busy && !dirty, primary = true)
        }
    } else {
        MetadataSection("Current match") {
            Text(when (item.matchStatus) {
                "manual" -> "Manually matched to MusicBrainz"
                "detected" -> "Automatically matched to MusicBrainz"
                "unmatched" -> "Using local metadata · automatic matching paused"
                else -> "No known online match"
            }, fontSize = 14.sp)
            item.matchId?.let { id ->
                TextButton({ compare(id) }, enabled = !busy) { Text("See current match") }
            }
            if (item.matchStatus != "unmatched")
                TextButton({ remove = true }, enabled = !busy && !dirty) {
                    Text(if (item.matchId != null) "Remove match" else "Keep local metadata")
                }
        }
        MetadataSection("Find the correct $label", "Search MusicBrainz or paste a MusicBrainz $label link") {
            SparrowTextField("match-${item.id}-title", query, { query = it },
                when (item.scope) { "artist" -> "Artist name or link"; "edition" -> "Album title or link"; else -> "Track title or link" },
                Modifier.fillMaxWidth(), enabled = !busy, kind = TextEntryKind.Search, onSubmit = ::search)
            if (item.scope != "artist")
                SparrowTextField("match-${item.id}-artist", credit, { credit = it }, "Artist",
                    Modifier.fillMaxWidth(), enabled = !busy, onSubmit = ::search)
            FlatButton("Search MusicBrainz", ::search, Modifier.fillMaxWidth(), enabled = !busy && query.isNotBlank(), primary = true)
        }
        results?.let { matches ->
            MetadataSection("Search results", if (matches.isNotEmpty()) "Select a result to compare it with your library" else null) {
                if (matches.isEmpty()) Text("No matches. Try a shorter title or leave the artist blank.", color = Muted)
                for (candidate in matches)
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(7.dp))
                            .background(Color.White.copy(alpha = .06f))
                            .clickable(enabled = !busy, role = Role.Button) { compare(candidate.id) }
                            .padding(12.dp),
                    ) { MatchDescription(candidate) }
            }
        }
    }
}

@Composable
private fun MatchDescription(candidate: MetadataMatchCandidate) {
    Text(candidate.title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    if (candidate.artist.isNotBlank()) Text(candidate.artist, fontSize = 13.sp, color = Muted)
    val details = listOfNotNull(
        candidate.date.takeIf { it.isNotBlank() }, candidate.country.takeIf { it.isNotBlank() },
        candidate.format.takeIf { it.isNotBlank() }, candidate.label.takeIf { it.isNotBlank() },
        candidate.discs.takeIf { it > 0 }?.let { "$it ${if (it == 1) "disc" else "discs"}" },
        candidate.trackCount.takeIf { it > 0 }?.let { "$it ${if (it == 1) "track" else "tracks"}" },
        candidate.duration.takeIf { it > 0 }?.let { duration(it * 1000L) },
    ).joinToString(" · ")
    if (details.isNotBlank()) Text(details, fontSize = 12.sp, color = Muted)
    if (candidate.disambiguation.isNotBlank()) Text(candidate.disambiguation, fontSize = 12.sp, color = Muted)
}

@Composable
private fun CompareTracklists(local: List<String>, online: List<String>) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        @Composable
        fun Tracks(title: String, rows: List<String>, modifier: Modifier) {
            Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                if (rows.isEmpty()) Text("Tracklist unavailable", color = Muted, fontSize = 12.sp)
                else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 230.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    items(rows) { entry -> Text(entry, fontSize = 12.sp, color = Muted) }
                }
            }
        }
        if (maxWidth >= 570.dp) Row(horizontalArrangement = Arrangement.spacedBy(15.dp)) {
            Tracks("Your tracks", local, Modifier.weight(1f))
            Tracks("MusicBrainz tracklist", online, Modifier.weight(1f))
        } else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Tracks("Your tracks", local, Modifier.fillMaxWidth())
            Tracks("MusicBrainz tracklist", online, Modifier.fillMaxWidth())
        }
    }
}
