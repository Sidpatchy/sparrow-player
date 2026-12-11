package com.sidpatchy.sparrow.player

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.extensions.*
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import com.sidpatchy.sparrow.opensubsonic.ScanStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class MetadataTarget(val scope: String, val id: String)

internal expect suspend fun chooseArtistPortrait(): String?

private val fieldLabels =
    linkedMapOf(
        "name" to "Artist name",
        "romanizedName" to "Romanized artist name",
        "title" to "Title",
        "artist" to "Track artist",
        "originalYear" to "Original release year",
        "releaseTypes" to "Release types",
        "label" to "Edition label",
        "year" to "Edition year",
        "genre" to "Genre",
        "disc" to "Disc number",
        "position" to "Track number",
    )

@Composable
internal fun MetadataEditorSheet(
    c: PlayerController,
    client: OpenSubsonicClient,
    target: MetadataTarget,
) {
    val api = remember(client) { SparrowClient(client) }
    val coroutine = rememberCoroutineScope()
    var metadata by remember(target) { mutableStateOf<CatalogMetadata?>(null) }
    var settings by remember(target) { mutableStateOf(MetadataSettings()) }
    val edits = remember(target) { mutableStateMapOf<String, String>() }
    val reverts = remember(target) { mutableStateListOf<String>() }
    var portrait by remember(target) { mutableStateOf<String?>(null) }
    var revertPortrait by remember(target) { mutableStateOf(false) }
    var artworkOption by remember(target) { mutableStateOf<String?>(null) }
    var revertArtwork by remember(target) { mutableStateOf(false) }
    var preview by remember(target) { mutableStateOf<TagPreview?>(null) }
    var mergeEditor by remember(target) { mutableStateOf(false) }
    var busy by remember(target) { mutableStateOf(false) }
    var message by remember(target) { mutableStateOf("") }
    val changed =
        edits.isNotEmpty() ||
            reverts.isNotEmpty() ||
            portrait != null ||
            revertPortrait ||
            artworkOption != null ||
            revertArtwork

    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = ""
        coroutine.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: "Unable to complete request"
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(target, client) {
        try {
            metadata = api.metadata(target.scope, target.id)
            settings = api.metadataSettings()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message = e.message ?: "Unable to load metadata"
        }
    }
    if (mergeEditor) {
        ArtistMergeSheet(c, client, target.id) { mergeEditor = false }
        return
    }
    ContextSheet(
        if (preview != null) "Write tags to file" else "Edit ${target.scope} metadata",
        { if (!busy) c.metadataTarget = null },
        footer = {
            Row(
                Modifier.fillMaxWidth().padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (preview != null) {
                    FlatButton("Back", { preview = null }, Modifier.weight(1f), enabled = !busy)
                    FlatButton(
                        "Write tags",
                        {
                            val confirmed = preview ?: return@FlatButton
                            run {
                                api.writeTags(target.id, confirmed.token)
                                preview = null
                                metadata = api.metadata(target.scope, target.id)
                                message = "Tags written to file"
                                c.refreshMetadata()
                            }
                        },
                        Modifier.weight(1f),
                        enabled = !busy,
                        primary = true,
                    )
                } else {
                    FlatButton(
                        "Save",
                        {
                            run {
                                metadata =
                                    api.setMetadata(
                                        target.scope,
                                        target.id,
                                        edits.toMap(),
                                        reverts.toSet(),
                                        portrait,
                                        revertPortrait,
                                        artworkOption,
                                        revertArtwork,
                                    )
                                edits.clear()
                                reverts.clear()
                                portrait = null
                                revertPortrait = false
                                artworkOption = null
                                revertArtwork = false
                                message = "Saved to catalog"
                                c.refreshMetadata()
                            }
                        },
                        Modifier.weight(1f),
                        enabled = !busy && changed,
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
            val confirmation = preview
            val data = metadata
            if (confirmation != null) {
                Text("This replaces the tags in the following indexed file:", color = Muted)
                Text(confirmation.path, fontSize = 13.sp)
                confirmation.fields.forEach { (field, value) ->
                    Text(fieldLabels[field] ?: field, fontWeight = FontWeight.Bold)
                    Text("${confirmation.before[field].orEmpty()} → $value", color = Muted)
                }
            } else if (data != null) {
                Text(
                    "Edits are saved as catalog overrides and survive library scans.",
                    color = Muted,
                    fontSize = 13.sp,
                )
                fieldLabels.forEach { (field, label) ->
                    val original = data.fields[field] ?: return@forEach
                    val value =
                        edits[field]
                            ?: if (field in reverts) original.detected.orEmpty()
                            else original.effective.orEmpty()
                    SparrowTextField(
                        "metadata-$field",
                        value,
                        { new ->
                            reverts.remove(field)
                            if (new == original.effective.orEmpty()) edits.remove(field)
                            else edits[field] = new
                        },
                        label,
                        Modifier.fillMaxWidth(),
                        kind =
                            if (field in setOf("originalYear", "year", "disc", "position"))
                                TextEntryKind.Number
                            else TextEntryKind.Text,
                        enabled = !busy,
                        supportingText =
                            if (field == "releaseTypes") "Separate types with ; (Album;Live)"
                            else "Detected: ${original.detected ?: "Unknown"}",
                    )
                    if (original.override != null || field in edits) {
                        Row {
                            Text(
                                if (field in reverts) "Will revert to detected value"
                                else "Manual override",
                                color = Muted,
                                modifier = Modifier.weight(1f),
                                fontSize = 13.sp,
                            )
                            TextButton(
                                {
                                    edits.remove(field)
                                    if (original.override != null && field !in reverts)
                                        reverts.add(field)
                                },
                                enabled = !busy && field !in reverts,
                            ) {
                                Text("Revert")
                            }
                        }
                    }
                }
                if (target.scope == "artist") {
                    if ("sparrowArtistMerge" in c.capabilities) {
                        FlatButton(
                            "Merge artists…",
                            { mergeEditor = true },
                            Modifier.fillMaxWidth(),
                            enabled = !busy && !changed,
                        )
                    }
                    Text("Artist portrait", fontWeight = FontWeight.Bold)
                    Text(
                        when {
                            portrait != null -> "New image selected"
                            revertPortrait -> "Will revert to detected portrait"
                            data.overridePortrait -> "Manual portrait"
                            data.detectedPortrait -> "Detected portrait"
                            else -> "No portrait"
                        },
                        fontSize = 13.sp,
                        color = Muted,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FlatButton(
                            "Choose image…",
                            {
                                run {
                                    chooseArtistPortrait()?.let {
                                        portrait = it
                                        revertPortrait = false
                                        artworkOption = null
                                        revertArtwork = false
                                    }
                                }
                            },
                            enabled = !busy,
                        )
                        if (data.overridePortrait || portrait != null)
                            FlatButton(
                                "Revert",
                                {
                                    portrait = null
                                    revertPortrait = data.overridePortrait
                                },
                                enabled = !busy,
                            )
                    }
                }
                if (
                    "sparrowOnlineArtwork" in c.capabilities &&
                        (target.scope == "artist" || target.scope == "edition")
                ) {
                    Text("Online artwork", fontWeight = FontWeight.Bold)
                    FlatButton(
                        "Find artwork online",
                        {
                            run {
                                var status = api.refreshMetadata(target.scope, target.id)
                                while (status.scanning) {
                                    delay(1000)
                                    status = client.scanStatus()
                                }
                                metadata = api.metadata(target.scope, target.id)
                                message =
                                    status.error
                                        ?: if (metadata?.artworkOptions.isNullOrEmpty())
                                            "No matching online artwork found"
                                        else "Choose an image and save"
                                c.refreshMetadata()
                            }
                        },
                        Modifier.fillMaxWidth(),
                        enabled = !busy,
                    )
                    if (data.selectedArtwork != null || artworkOption != null) {
                        FlatButton(
                            "Use detected artwork",
                            {
                                artworkOption = null
                                revertArtwork = data.selectedArtwork != null
                            },
                            enabled = !busy,
                        )
                    }
                    for (option in data.artworkOptions) {
                        val selected =
                            artworkOption == option.id ||
                                (artworkOption == null &&
                                    !revertArtwork &&
                                    portrait == null &&
                                    data.selectedArtwork == option.id)
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        ) {
                            Art(client, option.coverArt, Modifier.size(80.dp))
                            Column(Modifier.weight(1f)) {
                                Text(option.label)
                                Text(option.source, fontSize = 11.sp, color = Muted)
                            }
                            RadioButton(
                                selected,
                                onClick = {
                                    artworkOption = option.id
                                    portrait = null
                                    revertPortrait = false
                                    revertArtwork = false
                                },
                                enabled = !busy,
                                modifier =
                                    Modifier.semantics {
                                        contentDescription = "Choose ${option.label}"
                                    },
                            )
                        }
                    }
                }
                if (target.scope == "track" && settings.writeback) {
                    FlatButton(
                        "Write tags to file…",
                        {
                            run { preview = api.tagPreview(target.id) }
                        },
                        Modifier.fillMaxWidth(),
                        enabled =
                            !busy && !changed && data.fields.values.any { it.override != null },
                    )
                    Text(
                        "FLAC and MP3 track fields only. Save overrides first.",
                        color = Muted,
                        fontSize = 13.sp,
                    )
                }
            } else if (message.isEmpty()) {
                CircularProgressIndicator(Modifier.size(24.dp))
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (message.isNotBlank()) Text(message, fontSize = 13.sp, color = Muted)
        }
    }
}

@Composable
internal fun MetadataServerSettings(client: OpenSubsonicClient, controller: PlayerController, now: Long) {
    val api = remember(client) { SparrowClient(client) }
    val coroutine = rememberCoroutineScope()
    var settings by remember(client) { mutableStateOf<MetadataSettings?>(null) }
    var error by remember(client) { mutableStateOf("") }
    var busy by remember(client) { mutableStateOf(false) }
    LaunchedEffect(client) {
        try {
            settings = api.metadataSettings()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Unable to load metadata settings"
        }
    }
    SettingsGroup("METADATA") {
        if (settings == null && error.isBlank()) {
            SettingsDescription("Loading metadata settings…")
        }
        settings?.let { value ->
            if ("sparrowOnlineArtwork" in controller.capabilities) {
                val status = controller.scanStatus
                val metadata = status?.takeIf { it.operation == "metadata" }
                Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlatButton(
                        "Fetch missing metadata and artwork",
                        controller::fetchMissingMetadata,
                        Modifier.fillMaxWidth(),
                        enabled = !busy && !controller.busy && status?.scanning != true,
                    )
                    if (controller.metadataRefreshStarting) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Starting metadata refresh…", fontSize = 13.sp)
                    } else if (metadata != null) {
                        MetadataRefreshReport(metadata, now)
                    } else if (status?.scanning == true) {
                        Text("Available when the library scan finishes.", color = Muted, fontSize = 13.sp)
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(15.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Allow writing tags to files")
                    Text(
                        "Catalog saves never modify music files. Enable explicit, previewed track tag write-back.",
                        color = Muted,
                        fontSize = 13.sp,
                    )
                }
                Switch(
                    value.writeback,
                    { enabled ->
                        if (!busy) {
                            busy = true
                            coroutine.launch {
                                try {
                                    settings = api.setMetadataSettings(enabled)
                                    error = ""
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    error = e.message ?: "Unable to save settings"
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    },
                    modifier =
                        Modifier.semantics { contentDescription = "Allow writing tags to files" },
                    enabled = !busy,
                )
            }
        }
        if (error.isNotBlank())
            Text(error, Modifier.padding(15.dp), color = Muted, fontSize = 13.sp)
    }
}

@Composable
private fun MetadataRefreshReport(status: ScanStatus, now: Long) {
    var showIssues by remember(status.startedAt) { mutableStateOf(false) }
    val summary = when {
        status.scanning -> status.phase ?: "Refreshing online metadata"
        status.phase == "Interrupted" -> "Metadata refresh interrupted"
        status.phase == "Failed" -> "Metadata refresh failed"
        status.issueCount > 0 -> "Completed with ${status.issueCount} issues"
        status.metadataChecked == 0 -> "Nothing missing"
        else -> "Metadata refresh complete"
    }
    Text(summary, fontWeight = FontWeight.Medium, fontSize = 14.sp)
    if (status.scanning) {
        if (status.phaseTotal > 0) {
            LinearProgressIndicator(
                progress = { (status.phaseCompleted.toFloat() / status.phaseTotal).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
            Text("${status.phaseCompleted} of ${status.phaseTotal} checked", fontSize = 13.sp)
        } else LinearProgressIndicator(Modifier.fillMaxWidth())
        status.currentPath?.takeIf { it.isNotBlank() }?.let {
            Text(it, color = Muted, fontSize = 12.sp)
        }
        Text("Last progress: ${duration((now - status.updatedAt).coerceAtLeast(0L))} ago",
            color = Muted, fontSize = 13.sp)
    }
    status.metadataChecked?.let { Text("$it items checked in total", fontSize = 13.sp) }
    if (status.startedAt > 0L) {
        val end = if (status.scanning) now else status.finishedAt
        Text("Elapsed: ${duration((end - status.startedAt).coerceAtLeast(0L))}",
            color = Muted, fontSize = 13.sp)
    }
    if (status.issueCount > 0) {
        TextButton({ showIssues = !showIssues }) {
            Text(if (showIssues) "Hide metadata issues" else "View metadata issues (${status.issueCount})")
        }
        if (showIssues) status.issues.forEach { issue ->
            SettingsDivider()
            Text(issue.path, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text("${issue.phase}: ${issue.reason}", color = Muted, fontSize = 12.sp)
        }
    } else if (status.error != null) {
        Text(status.error.orEmpty(), color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
    }
}
