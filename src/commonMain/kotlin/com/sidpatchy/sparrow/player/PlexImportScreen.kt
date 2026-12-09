package com.sidpatchy.sparrow.player

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.extensions.*
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun PlexImportScreen(c: PlayerController, client: OpenSubsonicClient) {
    val api = remember(client) { SparrowClient(client) }
    val scope = rememberCoroutineScope()
    var path by remember { mutableStateOf("") }
    var source by remember { mutableStateOf("plex") }
    var status by c::plexImportStatus
    val sections = remember(status?.id) { mutableStateListOf<Long>() }
    val accounts = remember(status?.id) { mutableStateMapOf<String, String>() }
    var paths by remember(status?.id) { mutableStateOf("") }
    var unassigned by remember(status?.id) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var audit by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var previewMapping by remember(status?.id) { mutableStateOf<PlexImportMapping?>(null) }
    val running = status?.state in listOf("previewing", "importing")
    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Plex import failed"
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(status?.id) {
        status?.inventory?.let { inventory ->
            sections.addAll(
                inventory.libraries.filter { it.name.equals("Music", true) }.map { it.id }
            )
            inventory.plexAccounts.forEach { account ->
                account.mappedUsername?.let { accounts[account.accountId] = it }
            }
        }
    }
    LaunchedEffect(status?.id, status?.state) {
        val current = status ?: return@LaunchedEffect
        if (current.state in listOf("previewing", "importing")) {
            try {
                while (status?.state in listOf("previewing", "importing")) {
                    delay(1000)
                    status = api.plexImportStatus(current.id)
                }
                if (status?.state == "imported") c.refreshMetadata()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Unable to check import progress"
            }
        }
    }
    fun mapping(): PlexImportMapping {
        val mappedPaths =
            paths
                .lineSequence()
                .filter { it.isNotBlank() }
                .associate { line ->
                    val pieces = line.split("=>", limit = 2)
                    require(pieces.size == 2 && pieces.all { it.isNotBlank() }) {
                        "Enter one path mapping per line: Plex path => Sparrow path"
                    }
                    pieces[0].trim() to pieces[1].trim()
                }
        val current = requireNotNull(status)
        return PlexImportMapping(
            current.inventory.source,
            accounts.filterValues { it.isNotBlank() },
            mappedPaths,
            sections.toSet(),
            unassigned,
        )
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            SettingsPage(c) {
                Text("Import from Plex", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Import music history into existing Sparrow listener profiles. The original database is copied privately and retained with its checksum. Nothing is imported until you confirm a preview.",
                    color = Muted,
                    fontSize = 14.sp,
                )
                val current = status
                if (current == null) {
                    SettingsGroup("SNAPSHOT") {
                        Column(
                            Modifier.padding(15.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            SparrowTextField(
                                "plex-snapshot-path",
                                path,
                                { path = it },
                                "Plex database path on server",
                                Modifier.fillMaxWidth(),
                                kind = TextEntryKind.Literal,
                            )
                            SparrowTextField(
                                "plex-source",
                                source,
                                { source = it },
                                "Stable Plex source name",
                                Modifier.fillMaxWidth(),
                                kind = TextEntryKind.Literal,
                            )
                            Text(
                                "Use a consistent standalone library database backup. Choose a file on this device or enter a path on the Sparrow server. Audio files, Plex artwork bundles, analysis sidecars and companion databases are not contained in this snapshot.",
                                fontSize = 13.sp,
                                color = Muted,
                            )
                            FlatButton(
                                "Inspect snapshot",
                                {
                                    run {
                                        status = api.inspectPlexImport(path.trim(), source.trim())
                                    }
                                },
                                Modifier.fillMaxWidth(),
                                enabled = !busy && path.isNotBlank() && source.isNotBlank(),
                                primary = true,
                            )
                            if ("sparrowPlexUpload" in c.capabilities)
                                FlatButton(
                                    "Upload local database…",
                                    {
                                        run {
                                            uploadLocalPlexSnapshot(api, source.trim())?.let {
                                                status = it
                                            }
                                        }
                                    },
                                    Modifier.fillMaxWidth(),
                                    enabled = !busy && source.isNotBlank(),
                                )
                            if (busy)
                                Text(
                                    "Copying or inspecting snapshot…",
                                    color = Muted,
                                    fontSize = 13.sp,
                                )
                        }
                    }
                } else {
                    SettingsGroup("SNAPSHOT VERIFIED") {
                        Column(
                            Modifier.padding(15.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Text(current.filename, fontWeight = FontWeight.Bold)
                            Text(
                                "${current.bytes/1024/1024} MiB · source ${current.inventory.source}",
                                color = Muted,
                                fontSize = 13.sp,
                            )
                            Text("SHA-256: ${current.checksum}", color = Muted, fontSize = 12.sp)
                            Text(current.inventory.integrity, color = Muted, fontSize = 13.sp)
                            TextButton({ audit = !audit }) {
                                Text(
                                    if (audit) "Hide table coverage"
                                    else "Review all ${current.inventory.tables.size} source tables"
                                )
                            }
                            if (audit)
                                current.inventory.tables.forEach { table ->
                                    Text(
                                        "${table.table}: ${table.rows?.toString()?:"count unavailable"} · ${table.coverage}",
                                        fontSize = 13.sp,
                                    )
                                }
                        }
                    }
                    val editable = !busy && !running && !confirm && current.state != "imported"
                    if (current.state != "imported") {
                        SettingsGroup("LIBRARIES") {
                            current.inventory.libraries.forEach { library ->
                                Row(
                                    Modifier.fillMaxWidth().padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        library.id in sections,
                                        { selected ->
                                            if (selected) sections.add(library.id)
                                            else sections.remove(library.id)
                                        },
                                        enabled = editable,
                                    )
                                    Column {
                                        Text(library.name)
                                        Text(
                                            "${library.tracks} tracks · ${library.plays} recorded plays",
                                            color = Muted,
                                            fontSize = 13.sp,
                                        )
                                    }
                                }
                            }
                            Row(
                                Modifier.fillMaxWidth().padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(unassigned, { unassigned = it }, enabled = editable)
                                Text(
                                    "Include ${current.inventory.unassignedPlays} unassigned track-play rows and eligible unassigned settings"
                                )
                            }
                        }
                        SettingsGroup("LISTENER MAPPING") {
                            Text(
                                "Leave an account unmapped to preserve its data only in the private snapshot. Existing mappings cannot be reassigned.",
                                Modifier.padding(15.dp),
                                color = Muted,
                                fontSize = 13.sp,
                            )
                            current.inventory.plexAccounts.forEach { account ->
                                var menu by remember(account.accountId) { mutableStateOf(false) }
                                Row(
                                    Modifier.fillMaxWidth().padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(account.name ?: "Plex account ${account.accountId}")
                                        Text(
                                            "${account.musicPlays} track-play rows · ID ${account.accountId}",
                                            color = Muted,
                                            fontSize = 12.sp,
                                        )
                                    }
                                    Box {
                                        TextButton(
                                            { menu = true },
                                            enabled = editable && account.mappedUsername == null,
                                        ) {
                                            Text(accounts[account.accountId] ?: "Do not import")
                                        }
                                        DropdownMenu(menu, { menu = false }) {
                                            DropdownMenuItem(
                                                { Text("Do not import") },
                                                {
                                                    accounts.remove(account.accountId)
                                                    menu = false
                                                },
                                            )
                                            current.inventory.sparrowProfiles.forEach { profile ->
                                                DropdownMenuItem(
                                                    {
                                                        Text(
                                                            "${profile.username} · ${profile.status}"
                                                        )
                                                    },
                                                    {
                                                        accounts[account.accountId] =
                                                            profile.username
                                                        menu = false
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        SettingsGroup("MEDIA PATH MAPPING") {
                            Column(Modifier.padding(15.dp)) {
                                Text(
                                    "Optional: translate Plex paths to already-indexed Sparrow audio. If a track cannot be matched, its history is retained and remains visible in rankings.",
                                    fontSize = 13.sp,
                                    color = Muted,
                                )
                                current.inventory.roots
                                    .filter { it.libraryId in sections }
                                    .forEach {
                                        Text(
                                            "Plex root: ${it.path}",
                                            fontSize = 13.sp,
                                            color = Muted,
                                        )
                                    }
                                c.librarySettings?.roots?.forEach {
                                    Text("Sparrow root: $it", fontSize = 13.sp, color = Muted)
                                }
                                SparrowTextField(
                                    "plex-path-mapping",
                                    paths,
                                    { paths = it },
                                    "Plex path => Sparrow path (one per line)",
                                    Modifier.fillMaxWidth(),
                                    kind = TextEntryKind.Literal,
                                    singleLine = false,
                                    minLines = 3,
                                    enabled = editable,
                                )
                            }
                        }
                    }
                    if (current.report.isNotEmpty()) {
                        SettingsGroup(
                            if (current.state == "imported") "IMPORT COMPLETE" else "PREVIEW REPORT"
                        ) {
                            Column(
                                Modifier.padding(15.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                current.report.forEach { (who, counts) ->
                                    Text(who, fontWeight = FontWeight.Bold)
                                    counts.forEach { (kind, count) ->
                                        Text("$kind: $count", fontSize = 13.sp)
                                    }
                                }
                                Text(
                                    "All original tables are retained in the archived snapshot. Unlinked, unmapped, mixed-library and unsupported records are not discarded. Track-type activity buckets are not library-specific.",
                                    color = Muted,
                                    fontSize = 13.sp,
                                )
                            }
                        }
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(
                Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(15.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val current = status
                if (busy || running) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (running)
                    Text(
                        if (current?.state == "previewing") "Checking and counting import data…"
                        else "Importing and preserving the original snapshot…",
                        color = Muted,
                        fontSize = 13.sp,
                    )
                current?.error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                }
                if (error.isNotBlank())
                    Text(error, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                if (current != null) {
                    val canConfirm =
                        current.state == "previewed" &&
                            previewMapping != null &&
                            runCatching { mapping() == previewMapping }.getOrDefault(false)
                    if (confirm && canConfirm) {
                        Text(
                            "Import the previewed library and listener mappings? The full original snapshot will be preserved. Existing plays from this source will not be duplicated.",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FlatButton(
                                "Back",
                                { confirm = false },
                                Modifier.weight(1f),
                                enabled = !busy,
                            )
                            FlatButton(
                                "Import",
                                {
                                    confirm = false
                                    run { status = api.commitPlexImport(current.id) }
                                },
                                Modifier.weight(1f),
                                enabled = !busy,
                                primary = true,
                            )
                        }
                    } else {
                        if (canConfirm)
                            Text(
                                "Preview complete. Review the report above before confirming.",
                                fontSize = 13.sp,
                                color = Muted,
                            )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FlatButton(
                                if (current.state == "imported") "Import another snapshot"
                                else "Cancel import",
                                {
                                    run {
                                        api.cancelPlexImport(current.id)
                                        status = null
                                    }
                                },
                                Modifier.weight(1f),
                                enabled = !busy && !running,
                            )
                            if (current.state != "imported") {
                                FlatButton(
                                    if (canConfirm) "Confirm import…" else "Preview import",
                                    {
                                        if (canConfirm) confirm = true
                                        else
                                            run {
                                                val selected = mapping()
                                                status = api.previewPlexImport(current.id, selected)
                                                previewMapping = selected
                                            }
                                    },
                                    Modifier.weight(1f),
                                    enabled =
                                        !busy &&
                                            !running &&
                                            sections.isNotEmpty() &&
                                            accounts.isNotEmpty(),
                                    primary = true,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
