package com.sidpatchy.sparrow.player

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.opensubsonic.User
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlin.time.Clock
import kotlinx.coroutines.delay

@Composable
internal fun Management(controller: PlayerController) {
    if (controller.profile?.adminRole != true || controller.offline) {
        SettingsPage(controller) {
            SettingsHeading("Server administration", "Connect as an administrator to manage this server.")
        }
        return
    }
    var rootText by
        remember(controller.librarySettings) {
            mutableStateOf(controller.librarySettings?.roots?.joinToString("\n").orEmpty())
        }
    var editRoots by remember { mutableStateOf(false) }
    var showIssues by remember { mutableStateOf(false) }
    var now by remember { mutableStateOf(Clock.System.now().toEpochMilliseconds()) }
    LaunchedEffect(controller.scanStatus?.scanning) {
        while (controller.scanStatus?.scanning == true) {
            now = Clock.System.now().toEpochMilliseconds()
            delay(1000)
        }
    }
    var providerSettings by remember { mutableStateOf(false) }
    var podcastStorage by remember { mutableStateOf(false) }
    var oidcSettings by remember { mutableStateOf(false) }
    var newUser by remember { mutableStateOf(false) }
    val addUserFocus = remember { FocusRequester() }
    var deactivate by remember { mutableStateOf<User?>(null) }
    var permissions by remember { mutableStateOf<User?>(null) }
    DisposableEffect(editRoots, newUser, deactivate, permissions, providerSettings, podcastStorage, oidcSettings, controller.editingPreferences != null) {
        controller.dialogOpen =
            editRoots || newUser || deactivate != null || permissions != null || providerSettings || podcastStorage || oidcSettings || controller.editingPreferences != null
        onDispose { controller.dialogOpen = false }
    }
    SettingsPage(controller) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsIcon(Res.drawable.ic_dns)
            Column(Modifier.weight(1f)) {
                Text(if (controller.page == "Server") "Your server" else settingsTitle(controller.page),
                    fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                Text(controller.client?.baseUrl.orEmpty(), color = Muted, fontSize = 13.sp)
            }
            if (controller.page != "Server diagnostics")
                TextButton(controller::refreshServer, enabled = !controller.busy) { Text("Refresh") }
        }
        if (controller.page == "Server") {
            ServerSettingsOverview(controller)
        }
        if (controller.page == "Server diagnostics" && "sparrowDiagnostics" in controller.capabilities) {
            controller.client?.let { DiagnosticInbox(it) }
        }
        if (controller.page == "Server library") SettingsGroup("LIBRARY") {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val status = controller.scanStatus
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SettingsIcon(Res.drawable.ic_library_music)
                    Column(Modifier.weight(1f)) {
                        Text(
                            status?.let { "${it.count} tracks" } ?: "Library scan",
                            fontSize = 21.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            when {
                                status?.phase != null -> status.phase.orEmpty()
                                status?.scanning == true -> "Scanning music library"
                                status?.error != null -> "Last scan failed"
                                status != null -> "Ready to scan"
                                else -> "Scan status unavailable"
                            },
                            color = Muted,
                            fontSize = 13.sp,
                        )
                    }
                }
                if (status?.scanning == true && status.operation != "metadata") {
                    if (status.phase == "Indexing albums" && status.discovered > 0)
                        LinearProgressIndicator(
                            progress = { (status.completed.toFloat() / status.discovered).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    else if (status.phaseTotal > 0)
                        LinearProgressIndicator(
                            progress = { (status.phaseCompleted.toFloat() / status.phaseTotal).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                if (status != null && status.startedAt > 0 && status.operation != "metadata") {
                    Text(
                        "${status.completed} / ${status.discovered} albums processed · " +
                            "${status.unchanged} unchanged · ${status.failed} failed",
                        fontSize = 13.sp,
                    )
                    val elapsed = ((if (status.scanning) now else status.finishedAt) -
                        status.startedAt).coerceAtLeast(0L)
                    Text("Elapsed: ${duration(elapsed)}", color = Muted, fontSize = 13.sp)
                    if (status.scanning)
                        Text("Last progress: ${duration((now - status.updatedAt).coerceAtLeast(0L))} ago", color = Muted, fontSize = 13.sp)
                    if (status.phase == "Generating waveforms")
                        Text("${status.phaseCompleted} / ${status.phaseTotal} waveforms processed", color = Muted, fontSize = 13.sp)
                    else if (status.phase?.startsWith("Checking ") == true)
                        Text("${status.phaseCompleted} of ${status.phaseTotal} checked", color = Muted, fontSize = 13.sp)
                    status.currentPath?.takeIf { it.isNotBlank() }?.let {
                        Text(it, color = Muted, fontSize = 12.sp)
                    }
                }
                status?.takeUnless { it.operation == "metadata" }?.error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                }
                if (status?.operation != "metadata" && (status?.issueCount ?: 0) > 0) {
                    TextButton({ showIssues = !showIssues }) {
                        Text(if (showIssues) "Hide errors" else "View errors (${status?.issueCount})")
                    }
                    if (showIssues) status?.issues?.forEach { issue ->
                        SettingsDivider()
                        Text(issue.path, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text("${issue.phase}: ${issue.reason}", fontSize = 12.sp, color = Muted)
                    }
                }
                FlatButton(
                    if (status?.operation != "metadata" && (status?.issueCount ?: 0) > 0 && status?.scanning != true) "Retry scan" else "Scan library",
                    controller::scan,
                    Modifier.fillMaxWidth(),
                    enabled = status?.scanning != true && !controller.busy,
                    primary = true,
                )
                if ("sparrowScanReport" in controller.capabilities) {
                    TextButton(controller::fullScan, enabled = status?.scanning != true && !controller.busy) {
                        Text("Full verification scan")
                    }
                }
            }
            controller.librarySettings?.let { settings ->
                SettingsDivider()
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Music folders",
                            Modifier.weight(1f),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        if (!settings.operatorManaged)
                            TextButton({ editRoots = true }, enabled = !controller.busy) {
                                Text("Edit")
                            }
                    }
                    if (settings.roots.isEmpty())
                        Text("No folders configured", color = Muted, fontSize = 14.sp)
                    settings.roots.forEach { root ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Symbol(Res.drawable.ic_library_music, null, tint = Muted)
                            Text(root, Modifier.weight(1f), fontSize = 13.sp)
                        }
                    }
                    Text(
                        if (settings.operatorManaged) "Folders are managed by the server operator."
                        else "Folders on the server to scan for music.",
                        color = Muted,
                        fontSize = 13.sp,
                    )
                }
            }
            controller.scanSettings?.let { settings ->
                SettingsDivider()
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PreferenceToggle("Scan automatically on startup", settings.scanOnStart) {
                        controller.saveScanSettings(settings.copy(scanOnStart = it))
                    }
                    PreferenceToggle("Fetch metadata online during scans", settings.onlineMetadata) {
                        controller.saveScanSettings(settings.copy(onlineMetadata = it))
                    }
                    Choice("Parallel album scans", settings.workers.toString(), listOf("1", "2", "3", "4")) {
                        controller.saveScanSettings(settings.copy(workers = it + 1))
                    }
                    Text("Disabling online metadata keeps scans local. You can still start an explicit online refresh.", color = Muted, fontSize = 12.sp)
                }
            }
        }
        if (controller.page == "Server Sonic") controller.sonicStatus?.let { status ->
            SettingsGroup("SPARROW SONIC") {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PreferenceToggle("Enable Sparrow Sonic", status.enabled) {
                        controller.setSonicEnabled(it)
                    }
                    PreferenceToggle("Pause audio analysis", status.paused) {
                        controller.pauseSonic(it)
                    }
                    Text("${status.completed} / ${status.total} recordings analyzed", fontWeight = FontWeight.Medium)
                    if (status.total > 0) LinearProgressIndicator(
                        progress = { (status.completed.toFloat() / status.total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("${status.baseline} baseline · ${status.pending} pending · ${status.running} running · ${status.failed} failed",
                        color = Muted, fontSize = 13.sp)
                    if (status.unhashedTracks > 0)
                        Text("${status.unhashedTracks} tracks need a library scan", color = Muted, fontSize = 13.sp)
                    status.currentPath?.let { Text(it, color = Muted, fontSize = 12.sp) }
                    status.workerError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
                    if (status.failed > 0 || status.workerError != null)
                        TextButton(controller::retrySonic, enabled = !controller.busy) { Text("Retry analysis") }
                    controller.sonicFailures.forEach { failure ->
                        SettingsDivider()
                        Text(failure.path ?: failure.audioHash, fontSize = 13.sp)
                        Text(failure.error, color = Muted, fontSize = 12.sp)
                    }
                    if (controller.sonicFailures.size.toLong() < status.failed)
                        TextButton(controller::loadSonicFailures, enabled = !controller.busy) {
                            Text(if (controller.sonicFailures.isEmpty()) "View analysis errors" else "More errors")
                        }
                }
            }
        }
        if (controller.page == "Server metadata" && "sparrowMetadata" in controller.capabilities)
            controller.client?.let { MetadataServerSettings(it, controller, now) }
        if (controller.page == "Server services" && "sparrowProviderSettings" in controller.capabilities)
            SettingsGroup("SERVICES") {
                SettingsRow("Provider settings", "MusicBrainz, AcoustID, artwork and share URLs",
                    Res.drawable.ic_settings, { providerSettings = true })
                if ("sparrowPodcastStorage" in controller.capabilities)
                    SettingsRow("Podcast storage", "Change where downloaded podcast audio is stored",
                        Res.drawable.ic_download, { podcastStorage = true })
                if ("sparrowOidcSettings" in controller.capabilities)
                    SettingsRow("OpenID Connect", "Configure Authentik or another OpenID Connect provider",
                        Res.drawable.ic_person, { oidcSettings = true })
            }
        if (controller.page == "Server player settings" && "sparrowPlayerSettings" in controller.capabilities)
            SettingsGroup("PLAYER SETTINGS") {
                controller.sourceSettings?.let { source ->
                    EndpointFields(
                        source.local,
                        source.remote,
                        "Advertise addresses that reach this server. Players prefer the local address when available.",
                        !controller.busy,
                        controller::setAdvertisedRoutes,
                    )
                }
                SettingsRow(
                    "Default preferences",
                    "Apply to listeners who have not customized their settings",
                    Res.drawable.ic_settings,
                    { controller.editServerPreferences(null) },
                )
            }
        if (controller.page == "Server users") SettingsGroup("USERS · ${controller.users.size}") {
            controller.users.forEach { user ->
                var menuOpen by remember(user.username) { mutableStateOf(false) }
                Row(
                    Modifier.fillMaxWidth().padding(14.dp, 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SettingsIcon(Res.drawable.ic_person)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(user.username, fontWeight = FontWeight.Medium, fontSize = 16.sp)
                        Text(
                            (if (user.adminRole) "Administrator" else "Listener") +
                                if (user.username == controller.profile?.username) " · You" else "",
                            color = LocalPalette.current.accent,
                            fontSize = 12.sp,
                        )
                        user.email
                            ?.takeIf { it.isNotBlank() }
                            ?.let {
                                Text(it, color = Muted, fontSize = 12.sp)
                            }
                    }
                    Box {
                        IconButton({ menuOpen = true }, enabled = !controller.busy) {
                            Symbol(Res.drawable.ic_more_horiz, "Manage ${user.username}")
                        }
                             if (menuOpen)
                                 ContextSheet("Manage ${user.username}", { menuOpen = false }) {
                                 MenuAction("Permissions & quality", Res.drawable.ic_settings, next = true) {
                                     menuOpen = false
                                     permissions = user
                                 }
                                if ("sparrowPlayerSettings" in controller.capabilities)
                                    MenuAction(
                                        "Player preferences",
                                        Res.drawable.ic_settings,
                                        next = true,
                                    ) {
                                        menuOpen = false
                                        controller.editServerPreferences(user.username)
                                    }
                                MenuAction(
                                    if (user.downloadRole) "Disable downloads"
                                    else "Allow downloads",
                                    Res.drawable.ic_download,
                                ) {
                                    menuOpen = false
                                    controller.setDownloadRole(user)
                                }
                                if (user.username != controller.profile?.username) {
                                    MenuAction(
                                        if (user.adminRole) "Remove admin" else "Make admin",
                                        Res.drawable.ic_person,
                                    ) {
                                        menuOpen = false
                                        controller.setAdmin(user)
                                    }
                                    MenuAction("Deactivate", Res.drawable.ic_close) {
                                        menuOpen = false
                                        deactivate = user
                                    }
                                }
                            }
                    }
                }
                SettingsDivider()
            }
            Row(Modifier.padding(12.dp)) {
                FlatButton(
                    "Add user",
                    {
                        addUserFocus.requestFocus()
                        newUser = true
                    },
                    Modifier.fillMaxWidth().focusRequester(addUserFocus),
                    enabled = !controller.busy,
                )
            }
        }
    }
    controller.editingPreferences?.let { values ->
        AdminPreferenceDialog(controller, values)
    }
    if (providerSettings)
        controller.client?.let { ProviderSettingsDialog(it) { providerSettings = false } }
    if (podcastStorage)
        controller.client?.let { PodcastStorageDialog(it) { podcastStorage = false } }
    if (oidcSettings)
        controller.client?.let { OidcSettingsDialog(it) { oidcSettings = false } }
    permissions?.let { user ->
        UserPermissionsDialog(user, { permissions = null }) { roles, bitrate ->
            controller.saveUserPermissions(user, roles, bitrate)
            permissions = null
        }
    }
    if (editRoots) {
        val settings = controller.librarySettings
        val cancel = {
            rootText = settings?.roots?.joinToString("\n").orEmpty()
            editRoots = false
        }
        SparrowAlertDialog(
            onDismissRequest = cancel,
            title = { Text("Music folders") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "Enter absolute paths on the server, one directory per line.",
                        color = Muted,
                    )
                    SparrowTextField(
                        "music-roots",
                        rootText,
                        { rootText = it },
                        label = "Music roots",
                        modifier = Modifier.fillMaxWidth(),
                        kind = TextEntryKind.Literal,
                        singleLine = false,
                        minLines = 3,
                        maxLines = 6,
                    )
                    Text(
                        "Removing a folder does not remove imported albums or listening history.",
                        color = Muted,
                        fontSize = 12.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    {
                        controller.saveRoots(rootText.lines().filter { it.isNotBlank() })
                        editRoots = false
                    },
                    enabled = !controller.busy && settings?.operatorManaged == false,
                ) {
                    Text("Save")
                }
            },
            dismissButton = { TextButton(cancel) { Text("Cancel") } },
        )
    }
    if (newUser) {
        var name by remember { mutableStateOf("") }
        var email by remember { mutableStateOf("") }
        var password by remember { mutableStateOf("") }
        SparrowAlertDialog(
            onDismissRequest = { newUser = false },
            title = { Text("Add local user") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SparrowTextField(
                        "new-user-username",
                        name,
                        { name = it },
                        "Username",
                        kind = TextEntryKind.Literal,
                    )
                    SparrowTextField(
                        "new-user-email",
                        email,
                        { email = it },
                        "Email",
                        kind = TextEntryKind.Email,
                    )
                    SparrowTextField(
                        "new-user-password",
                        password,
                        { password = it },
                        label = "Password",
                        kind = TextEntryKind.NewPassword,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    {
                        controller.createUser(name, password, email)
                        newUser = false
                    },
                    enabled = name.isNotBlank() && password.isNotBlank() && email.isNotBlank(),
                ) {
                    Text("Create")
                }
            },
            dismissButton = { TextButton({ newUser = false }) { Text("Cancel") } },
        )
    }
    deactivate?.let { user ->
        SparrowAlertDialog(
            onDismissRequest = { deactivate = null },
            title = { Text("Deactivate ${user.username}?") },
            text = {
                Text(
                    "This removes this user’s access. Sparrow retains listening history; other servers may delete user data."
                )
            },
            confirmButton = {
                TextButton({
                    controller.deactivate(user)
                    deactivate = null
                }) {
                    Text("Deactivate")
                }
            },
            dismissButton = { TextButton({ deactivate = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ServerSettingsOverview(c: PlayerController) {
    SettingsGroup("MUSIC LIBRARY") {
        val scan = c.scanStatus
        SettingsRow("Library & scanning",
            scan?.let { "${it.count} tracks · " + (it.phase ?: if (it.scanning) "Scanning" else "Ready") }
                ?: "Music folders and scan settings",
            Res.drawable.ic_library_music, { c.navigate("Server library") })
        c.sonicStatus?.let {
            SettingsDivider()
            SettingsRow("Sparrow Sonic", "${it.completed} / ${it.total} analyzed · " +
                if (!it.enabled) "Disabled" else if (it.paused) "Paused" else if (it.active) "Analyzing" else "Ready",
                Res.drawable.ic_tune, { c.navigate("Server Sonic") })
        }
        if ("sparrowMetadata" in c.capabilities) {
            SettingsDivider()
            SettingsRow("Metadata", "Missing metadata, artwork and tag write-back",
                Res.drawable.ic_album, { c.navigate("Server metadata") })
        }
    }
    SettingsGroup("ACCESS & CONFIGURATION") {
        SettingsRow("Users & permissions", "${c.users.size} accounts", Res.drawable.ic_person,
            { c.navigate("Server users") })
        if ("sparrowPlayerSettings" in c.capabilities) {
            SettingsDivider()
            SettingsRow("Server defaults", "Advertised endpoints and player preferences",
                Res.drawable.ic_wifi, { c.navigate("Server player settings") })
        }
        if ("sparrowProviderSettings" in c.capabilities) {
            SettingsDivider()
            SettingsRow("Services", "Metadata providers, podcasts and sign-in",
                Res.drawable.ic_settings, { c.navigate("Server services") })
        }
    }
    if ("sparrowDiagnostics" in c.capabilities) {
        SettingsGroup("SUPPORT") {
            SettingsRow("Diagnostic reports", "Opt-in player incident reports", Res.drawable.ic_tune,
                { c.navigate("Server diagnostics") })
        }
    }
    if ("sparrowPlexImport" in c.capabilities) {
        SettingsGroup("MIGRATION") {
            SettingsRow("Import from Plex", "Inspect, map, preview and preserve a Plex database",
                Res.drawable.ic_library_music, { c.navigate("Import from Plex") })
        }
    }
}

@Composable
private fun AdminPreferenceDialog(c: PlayerController, values: Map<String, String>) {
    var edited by remember(values) { mutableStateOf(DevicePreferences().withSharedValues(values)) }
    var qualityTarget by remember { mutableStateOf<String?>(null) }
    ContextSheet(
        title =
            qualityTarget
                ?: c.editingPreferenceUser?.let { "Preferences · $it" }
                ?: "Default player preferences",
        dismiss = c::closeServerPreferences,
        footer =
            if (qualityTarget == null) {
                {
                    FlatButton(
                        "Save",
                        { c.saveServerPreferences(edited.sharedValues()) },
                        Modifier.fillMaxWidth(),
                        primary = true,
                        enabled = !c.busy,
                    )
                }
            } else null,
    ) {
        val target = qualityTarget
        if (target != null) {
            MenuAction("Back", Res.drawable.ic_arrow_back) { qualityTarget = null }
            val selected =
                if (target == "Local network") edited.localPlaybackQuality
                else edited.remotePlaybackQuality
            PlaybackQualities.forEach { quality ->
                MenuAction(
                    quality.label,
                    if (quality == selected) Res.drawable.ic_check else null,
                    selected = quality == selected,
                ) {
                    edited =
                        if (target == "Local network") edited.copy(localPlaybackQuality = quality)
                        else edited.copy(remotePlaybackQuality = quality)
                    qualityTarget = null
                }
            }
        } else {
            Column(
                Modifier.padding(horizontal = 15.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    if (c.editingPreferenceUser == null)
                        "Defaults apply until a listener chooses their own value."
                    else "Changes apply the next time this listener syncs settings.",
                    color = Muted,
                    fontSize = 13.sp,
                )
                PreferenceToggle("Show bottom tab labels", edited.tabLabels) {
                    edited = edited.copy(tabLabels = it)
                }
                PreferenceToggle("Animate album cover", edited.coverMotion) {
                    edited = edited.copy(coverMotion = it)
                }
                PreferenceToggle("Large release covers", edited.largeArtistCovers) {
                    edited = edited.copy(largeArtistCovers = it)
                }
                PreferenceToggle("Group releases by type", edited.groupArtistReleases) {
                    edited = edited.copy(groupArtistReleases = it)
                }
                PreferenceToggle("Prefer romanized artist names", edited.romanizedArtists) {
                    edited = edited.copy(romanizedArtists = it)
                }
                Text("Background saturation · ${edited.backgroundSaturation}%")
                Slider(
                    edited.backgroundSaturation.toFloat(),
                    { edited = edited.copy(backgroundSaturation = it.toInt()) },
                    valueRange = 0f..100f,
                )
                MenuAction(
                    "Local network",
                    Res.drawable.ic_volume_up,
                    edited.localPlaybackQuality.label,
                    next = true,
                ) {
                    qualityTarget = "Local network"
                }
                MenuAction(
                    "Remote",
                    Res.drawable.ic_volume_up,
                    edited.remotePlaybackQuality.label,
                    next = true,
                ) {
                    qualityTarget = "Remote"
                }
            }
        }
    }
}
