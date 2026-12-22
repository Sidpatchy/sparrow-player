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
import com.sidpatchy.sparrow.extensions.MetadataSettings
import com.sidpatchy.sparrow.extensions.SparrowClient
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import com.sidpatchy.sparrow.opensubsonic.ScanStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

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
                val canStart = !busy && !controller.busy && status?.scanning != true
                Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlatButton(
                        "Fetch missing metadata and artwork",
                        controller::fetchMissingMetadata,
                        Modifier.fillMaxWidth(),
                        enabled = canStart,
                    )
                    if ("sparrowArtworkSources" in controller.capabilities)
                        FlatButton("Find missing artwork", controller::findMissingArtwork,
                            Modifier.fillMaxWidth(), enabled = canStart)
                    if ("sparrowPortraitScan" in controller.capabilities)
                        FlatButton("Find missing artist portraits", controller::findMissingArtistPortraits,
                            Modifier.fillMaxWidth(), enabled = canStart)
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
                        "Library edits never modify music files. Enable explicit, previewed track tag write-back.",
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
                    modifier = Modifier.semantics { contentDescription = "Allow writing tags to files" },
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
        status.currentPath?.takeIf { it.isNotBlank() }?.let { Text(it, color = Muted, fontSize = 12.sp) }
        Text("Last progress: ${duration((now - status.updatedAt).coerceAtLeast(0L))} ago",
            color = Muted, fontSize = 13.sp)
    }
    status.metadataChecked?.let { Text("$it items checked in total", fontSize = 13.sp) }
    status.artworkSummary?.let {
        Text("${it.found} filled · ${it.needsChoice} need a choice · ${it.noImage} no image · " +
            "${it.unavailable} provider unavailable", fontSize = 13.sp)
    }
    if (status.startedAt > 0L) {
        val end = if (status.scanning) now else status.finishedAt
        Text("Elapsed: ${duration((end - status.startedAt).coerceAtLeast(0L))}", fontSize = 13.sp)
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
