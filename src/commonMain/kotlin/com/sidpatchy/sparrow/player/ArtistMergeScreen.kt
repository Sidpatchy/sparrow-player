package com.sidpatchy.sparrow.player

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.extensions.ArtistMerge
import com.sidpatchy.sparrow.extensions.SparrowClient
import com.sidpatchy.sparrow.opensubsonic.Artist
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private data class MergeSelection(val artist: Artist, val separate: Boolean)

@Composable
internal fun ArtistMergeSheet(
    controller: PlayerController,
    client: OpenSubsonicClient,
    id: String,
    onBack: () -> Unit,
) {
    val api = remember(client) { SparrowClient(client) }
    val coroutine = rememberCoroutineScope()
    var state by remember(id) { mutableStateOf<ArtistMerge?>(null) }
    var artists by remember(id) { mutableStateOf<List<Artist>>(emptyList()) }
    var query by remember(id) { mutableStateOf("") }
    var selection by remember(id) { mutableStateOf<MergeSelection?>(null) }
    var busy by remember(id) { mutableStateOf(true) }
    var message by remember(id) { mutableStateOf("") }

    LaunchedEffect(client, id) {
        try {
            state = api.artistMerge(id)
            artists = client.artists()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message = e.message ?: "Unable to load artists"
        } finally {
            busy = false
        }
    }

    ContextSheet(
        "Merge artists",
        { if (!busy) onBack() },
        footer = {
            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                val choice = selection
                val primary = state?.artist
                if (choice != null && primary != null) {
                    Text(
                        if (choice.separate) "List ${choice.artist.name} separately again?"
                        else "Merge ${choice.artist.name} into ${primary.name}?",
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlatButton("Back", onBack, Modifier.weight(1f), enabled = !busy)
                    FlatButton(
                        if (choice?.separate == true) "Separate artist" else "Merge artists",
                        {
                            if (choice == null || primary == null || busy) return@FlatButton
                            busy = true
                            message = ""
                            coroutine.launch {
                                try {
                                    state =
                                        if (choice.separate)
                                            api.separateArtist(primary.id, choice.artist.id)
                                        else api.mergeArtist(primary.id, choice.artist.id)
                                    selection = null
                                    controller.refreshMetadata()
                                    artists = client.artists()
                                    message =
                                        if (choice.separate)
                                            "${choice.artist.name} is listed separately"
                                        else "${choice.artist.name} merged into ${primary.name}"
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    message = e.message ?: "Unable to update artist merge"
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        Modifier.weight(1f),
                        enabled = !busy && choice != null && primary != null,
                        primary = true,
                    )
                }
            }
        },
    ) {
        Column(
            Modifier.fillMaxWidth().padding(15.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            state?.let { current ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Art(
                        client,
                        current.artist.coverArt,
                        Modifier.size(64.dp),
                        person = true,
                        size = 128,
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Keep ${current.artist.name}",
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                        )
                        Text("Primary artist", color = Muted, fontSize = 13.sp)
                    }
                }
                Text(
                    "Merged artists share one discography. Original tags, editions and listening history are retained. You can separate artists here later.",
                    color = Muted,
                    fontSize = 13.sp,
                )
                if (current.mergedArtists.isNotEmpty()) {
                    Text("Merged artists", fontWeight = FontWeight.Bold)
                    for (artist in current.mergedArtists) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(artist.name, Modifier.weight(1f))
                            TextButton(
                                { selection = MergeSelection(artist, separate = true) },
                                enabled = !busy,
                                modifier =
                                    Modifier.semantics {
                                        contentDescription = "Separate ${artist.name}"
                                    },
                            ) {
                                Text("Separate")
                            }
                        }
                    }
                }
                OutlinedTextField(
                    query,
                    { query = it },
                    Modifier.fillMaxWidth(),
                    label = { Text("Find another artist") },
                    singleLine = true,
                    enabled = !busy,
                )
                val matches = artists.filter {
                    it.id != current.artist.id && it.name.contains(query.trim(), ignoreCase = true)
                }
                for (artist in matches.take(30)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Art(
                            client,
                            artist.coverArt,
                            Modifier.size(42.dp),
                            person = true,
                            size = 128,
                        )
                        Text(artist.name, Modifier.weight(1f))
                        RadioButton(
                            selection?.artist?.id == artist.id && selection?.separate == false,
                            onClick = { selection = MergeSelection(artist, separate = false) },
                            enabled = !busy,
                            modifier =
                                Modifier.semantics { contentDescription = "Merge ${artist.name}" },
                        )
                    }
                }
                if (matches.isEmpty()) Text("No matching artists", color = Muted)
                else if (matches.size > 30) Text("Type to narrow results", color = Muted)
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (message.isNotBlank()) Text(message, color = Muted, fontSize = 13.sp)
        }
    }
}
