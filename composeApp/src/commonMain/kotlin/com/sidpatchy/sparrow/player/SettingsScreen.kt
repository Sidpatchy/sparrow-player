package com.sidpatchy.sparrow.player

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.extensions.SonicClient
import com.sidpatchy.sparrow.extensions.SonicTasteProfile
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.DrawableResource

internal fun settingsTitle(page: String): String = when (page) {
    "Source" -> "Connection"
    "Server library" -> "Library & scanning"
    "Server Sonic" -> "Sparrow Sonic"
    "Server metadata" -> "Metadata"
    "Server services" -> "Services"
    "Server player settings" -> "Server defaults"
    "Server users" -> "Users & permissions"
    "Server diagnostics" -> "Diagnostic reports"
    else -> page
}

private data class SettingsDestination(
    val page: String,
    val description: String,
    val icon: DrawableResource,
)

@Composable
private fun settingsDestinations(c: PlayerController): List<SettingsDestination> = buildList {
    add(SettingsDestination("Account", "Profile and preferences", Res.drawable.ic_person))
    add(SettingsDestination("Source", "Server addresses and network", Res.drawable.ic_wifi))
    add(SettingsDestination("Playback", "Queue behavior, audio quality and volume", Res.drawable.ic_volume_up))
    add(SettingsDestination("Downloads & Cache", "Storage and offline playback", Res.drawable.ic_download))
    add(SettingsDestination("Appearance", "Colors, layouts and navigation", Res.drawable.ic_palette))
    if (c.profile?.adminRole == true && !c.offline) {
        add(SettingsDestination("Server", "Library, users and services", Res.drawable.ic_dns))
    }
    add(SettingsDestination("Support", "Diagnostics and about", Res.drawable.ic_help))
}

private val LocalWideSettings = staticCompositionLocalOf { false }

@Composable
internal fun SettingsLayout(c: PlayerController, content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 900.dp
        CompositionLocalProvider(LocalWideSettings provides wide) {
            if (!wide) content()
            else Row(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                val section = when (c.page) {
                    "Listener profile" -> "Account"
                    "About", "Debug log", "Automatic diagnostics" -> "Support"
                    in serverSettingsPages, "Import from Plex" -> "Server"
                    in chartPages -> "Account"
                    else -> c.page
                }
                Column(
                    Modifier.width(236.dp).fillMaxHeight()
                        .verticalScroll(remember { ScrollState(0) })
                        .selectableGroup()
                        .padding(top = 12.dp, end = 12.dp, bottom = 24.dp + LocalBrowseDockInset.current),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("PREFERENCES", color = Muted, fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                    for (item in listOf(SettingsDestination("Settings", "", Res.drawable.ic_home)) +
                        settingsDestinations(c)) {
                        val selected = section == item.page
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                .background(if (selected) LocalPalette.current.accent.copy(alpha = .16f) else Color.Transparent)
                                .selectable(selected, role = Role.Tab, enabled = !c.busy) {
                                    c.selectSettingsSection(item.page)
                                }.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            val tint = if (selected) LocalPalette.current.accent else TextPrimary
                            SettingsIcon(item.icon, tint)
                            Text(if (item.page == "Settings") "Overview" else settingsTitle(item.page),
                                color = tint, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
                VerticalDivider(color = Color.White.copy(alpha = .09f))
                Box(Modifier.weight(1f).fillMaxHeight()) { content() }
            }
        }
    }
}

@Composable
internal fun SettingsPage(content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 760.dp)
                .fillMaxWidth()
                .fillMaxHeight()
                .verticalScroll(remember { ScrollState(0) })
                .padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 32.dp + LocalBrowseDockInset.current),
            verticalArrangement = Arrangement.spacedBy(22.dp),
            content = content,
        )
    }
}

@Composable
internal fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            title.uppercase(),
            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            color = Muted,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = .9.sp,
        )
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color.Black.copy(alpha = .22f))
                .border(1.dp, Color.White.copy(alpha = .08f), RoundedCornerShape(16.dp))
                .padding(vertical = 5.dp),
            content = content,
        )
    }
}

@Composable
internal fun SettingsDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = Color.White.copy(alpha = .08f))
}

@Composable
internal fun SettingsIcon(icon: DrawableResource, tint: Color = TextPrimary) {
    Symbol(icon, null, Modifier.size(23.dp), tint = tint)
}

@Composable
internal fun SettingsRow(
    title: String,
    subtitle: String,
    icon: DrawableResource,
    onClick: (() -> Unit)? = null,
    destructive: Boolean = false,
    detail: String? = null,
    value: Boolean = false,
) {
    val tint = if (destructive) MaterialTheme.colorScheme.error else TextPrimary
    Row(
        Modifier.fillMaxWidth()
            .then(
                if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick)
                else Modifier
            )
            .heightIn(min = 62.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp))
            .background(tint.copy(alpha = .08f)), contentAlignment = Alignment.Center) {
            SettingsIcon(icon, if (destructive) tint else LocalPalette.current.accent)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontSize = 16.sp, color = tint, fontWeight = FontWeight.Medium)
            if (subtitle.isNotEmpty()) Text(subtitle, fontSize = 13.sp,
                color = if (value) LocalPalette.current.accent else Muted)
            if (detail != null) Text(detail, fontSize = 13.sp, color = Muted)
        }
        if (onClick != null) Symbol(Res.drawable.ic_chevron_right, null, Modifier.size(19.dp), tint = Muted)
    }
}

@Composable
internal fun SettingsDescription(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 10.dp), color = Muted, fontSize = 13.sp)
}

@Composable
internal fun SettingsHeading(title: String, subtitle: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, fontSize = 25.sp, fontWeight = FontWeight.Bold)
        Text(subtitle, color = Muted, fontSize = 14.sp, lineHeight = 20.sp)
    }
}

@Composable
private fun ConnectionStatus(c: PlayerController) {
    val status = if (c.offline) "Offline" else if (c.localConnection) "Local route" else "Remote route"
    val tint = if (c.offline) Color(0xFFFFBA70) else Color(0xFF9BE2B0)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(tint))
        Text(status, color = tint, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
internal fun Settings(c: PlayerController) {
    val scope = rememberCoroutineScope()
    var disconnect by remember { mutableStateOf(false) }
    SettingsPage {
        when (c.page) {
            "Debug log" -> DebugLogSettings(c)
            "Automatic diagnostics" -> AutomaticDiagnosticsSettings(c)
            "Appearance" -> AppearanceSettings(c)
            "Downloads & Cache" -> DownloadSettings(c)
            "Account" -> {
                AccountSummary(c)
                SettingsGroup("PREFERENCES") {
                    PreferenceToggle(
                        "Sync settings with server",
                        c.music.preferences.syncPreferences,
                        subtitle = "Keep appearance and streaming choices consistent across devices.",
                    ) {
                        c.music.configure(c.music.preferences.copy(syncPreferences = it))
                    }
                    SettingsDescription(
                        if ("sparrowPlayerSettings" !in c.capabilities)
                            "Server does not support preference sync."
                        else if (!c.music.preferences.syncPreferences)
                            "Settings stay on this device."
                        else if (c.offline) "Changes will sync when you reconnect."
                        else c.preferenceSyncStatus.ifBlank { "Your preferences are synced." },
                    )
                }
                if ("sparrowTasteProfile" in c.capabilities) {
                    SettingsGroup("PERSONAL RADIO") {
                        SettingsRow(
                            "Listener profile",
                            "See and reset what your server has learned",
                            Res.drawable.ic_person,
                            { c.navigate("Listener profile") },
                        )
                    }
                }
                if ("sparrowListeningCharts" in c.capabilities && !c.offline) {
                    SettingsGroup("LISTENING HISTORY") {
                        for ((title, subtitle) in listOf(
                            "Listening activity" to "Your listening over time",
                            "Top Artists" to "Most-played artists",
                            "Top Albums" to "Most-played releases",
                            "Top Tracks" to "Most-played songs",
                            "Top releases by year" to "Favorites by year or decade",
                        )) {
                            SettingsRow(title, subtitle, Res.drawable.ic_library_music, { c.navigate(title) })
                        }
                    }
                }
                SignOutRow { disconnect = true }
            }
            "Listener profile" -> {
                SettingsHeading("Your listener profile", "See how your listening shapes personal radio.")
                SettingsGroup("PROFILE") {
                    SettingsDescription("Your player sends listening observations to this Sparrow server. Radio learns from your account’s listening without a third-party recommendation service.")
                    val client = c.client
                    if (client == null || c.offline) SettingsDescription("Reconnect to view your listener profile.")
                    else key(client, c.profile?.username) { ListenerProfileSettings(c, client) }
                }
            }
            "Source" -> SourcePage(c)
            "Playback" -> {
                val prefs = c.music.preferences
                SettingsHeading("Sound & streaming", "Choose the quality you want at home and on the go.")
                SettingsGroup("PLAY QUEUE") {
                    Choice(
                        "When a queue ends",
                        prefs.queueEndAction.label,
                        QueueEndAction.entries.map { it.label },
                        detail = "Default for new queues. Change one queue in Up Next.",
                    ) {
                        c.music.configure(c.music.preferences.copy(queueEndAction = QueueEndAction.entries[it]))
                    }
                    if (c.adaptiveFadesAvailable) {
                        SettingsDivider()
                        PreferenceToggle(
                            "Adaptive fades",
                            prefs.adaptiveFades,
                            subtitle = "Blend suitable transitions in mixed queues. Album transitions stay intact.",
                        ) { enabled ->
                            c.music.configure(c.music.preferences.copy(adaptiveFades = enabled))
                        }
                    }
                }
                SettingsGroup("CURRENT CONNECTION") {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ConnectionStatus(c)
                        Text(if (c.offline) "Playing available offline copies"
                            else (if (c.localConnection) prefs.localPlaybackQuality else prefs.remotePlaybackQuality).label,
                            fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                        Text("Streaming preference · server bitrate limits may apply", color = Muted, fontSize = 13.sp)
                    }
                }
                SettingsGroup("STREAMING QUALITY") {
                    QualityChoice("Local network", prefs.localPlaybackQuality) {
                        c.music.configure(c.music.preferences.copy(localPlaybackQuality = it))
                    }
                    SettingsDivider()
                    QualityChoice("Remote", prefs.remotePlaybackQuality) {
                        c.music.configure(c.music.preferences.copy(remotePlaybackQuality = it))
                    }
                     SettingsDescription("Automatic caching uses the streaming quality." +
                        if (LocalIosPlayer.current) " iPhone and iPad use MP3 instead of Ogg Opus." else "")
                    SettingsDivider()
                    SettingsRow(
                        "Download quality",
                        prefs.quality.label,
                        Res.drawable.ic_download,
                        { c.navigate("Downloads & Cache") },
                    )
                }
                if (!LocalIosPlayer.current) SettingsGroup("VOLUME") { Row(
                    Modifier.fillMaxWidth().padding(14.dp, 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(13.dp),
                ) {
                    SettingsIcon(Res.drawable.ic_volume_up)
                    Column(Modifier.weight(1f)) {
                        Text("Volume", fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        VolumeSlider(c, Modifier.fillMaxWidth())
                    }
                    Text("${c.volume}%", color = Muted, fontSize = 13.sp)
                } }
            }
            "Support" -> {
                SettingsHeading("Help & diagnostics", "Get information about the player or inspect recent activity.")
                SettingsGroup("TROUBLESHOOTING") {
                    SettingsRow("Debug log", "Playback, requests and cache transfers", Res.drawable.ic_tune,
                        { c.navigate("Debug log") })
                    SettingsDivider()
                    SettingsRow("Automatic diagnostics",
                        if (c.diagnostics.enabled) "Enabled · ${c.diagnostics.pending} waiting" else "Off · Share incident reports with your server",
                        Res.drawable.ic_dns, { c.navigate("Automatic diagnostics") })
                    SettingsDivider()
                    SettingsRow("Connection", "Check the active server and endpoint", Res.drawable.ic_wifi,
                        { c.navigate("Source") })
                }
                SettingsGroup("APPLICATION") {
                    SettingsRow("About", "Sparrow Player · Version information", Res.drawable.ic_help,
                        { c.navigate("About") })
                }
            }
            "About" -> {
                SparrowHeader(44.dp)
                Text("Your music, wherever you listen.", color = Muted, fontSize = 14.sp)
                SettingsGroup("APPLICATION") {
                    SettingsRow("Version", "0.1.0", Res.drawable.ic_help)
                    SettingsDivider()
                    SettingsRow("Server protocol", "OpenSubsonic and Sparrow", Res.drawable.ic_dns)
                }
            }
            else -> SettingsHome(c) { disconnect = true }
        }
    }
    if (disconnect) {
        DisposableEffect(c) {
            c.dialogOpen = true
            onDispose { c.dialogOpen = false }
        }
        SparrowAlertDialog(
            onDismissRequest = { disconnect = false },
            title = { Text("Sign out?") },
            text = {
                Text(
                    "Playback will stop and downloads and cached music for this account will be removed from this device. Your server library and listening history will be kept."
                )
            },
            confirmButton = {
                TextButton({
                    disconnect = false
                    scope.launch { runCatching { c.disconnect() } }
                }) {
                    Text("Sign out", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton({ disconnect = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun AccountSummary(c: PlayerController) {
    val profile = c.profile
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(Color.Black.copy(alpha = .24f)).padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(15.dp),
    ) {
        Box(Modifier.size(52.dp).clip(RoundedCornerShape(26.dp))
            .background(LocalPalette.current.accent.copy(alpha = .16f)), contentAlignment = Alignment.Center) {
            Symbol(Res.drawable.ic_person, null, Modifier.size(28.dp), tint = LocalPalette.current.accent)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(profile?.username.orEmpty().ifBlank { "Your account" }, fontSize = 21.sp,
                fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(if (profile?.adminRole == true) "Administrator" else "Listener", color = Muted, fontSize = 13.sp)
            profile?.email?.takeIf { it.isNotBlank() }?.let { Text(it, color = Muted, fontSize = 13.sp) }
            ConnectionStatus(c)
        }
    }
}

@Composable
private fun SignOutRow(signOut: () -> Unit) {
    SettingsGroup("SESSION") {
        SettingsRow("Sign out", "Disconnect this device", Res.drawable.ic_power_settings_new,
            signOut, destructive = true)
    }
}

@Composable
private fun SettingsHome(c: PlayerController, signOut: () -> Unit) {
    AccountSummary(c)
    val wide = LocalWideSettings.current
    val destinations = settingsDestinations(c)
    if (wide) {
        SettingsHeading("Settings overview", "Manage this device and your Sparrow server using the sections on the left.")
        SettingsGroup("AT A GLANCE") {
            SettingsRow("Active connection", c.client?.baseUrl.orEmpty().takeUnless { c.offline } ?: "Offline",
                Res.drawable.ic_wifi, { c.selectSettingsSection("Source") })
            SettingsDivider()
            SettingsRow("Streaming preferences", c.music.preferences.remotePlaybackQuality.label + " remote",
                Res.drawable.ic_volume_up, { c.selectSettingsSection("Playback") })
            SettingsDivider()
            SettingsRow("Transfer status", c.music.status.ifBlank { "Ready" }, Res.drawable.ic_download,
                { c.selectSettingsSection("Downloads & Cache") })
        }
    } else {
        val sections = listOf(
            "YOUR ACCOUNT" to setOf("Account", "Source"),
            "PLAYER" to setOf("Playback", "Downloads & Cache", "Appearance"),
            "SERVER & SUPPORT" to setOf("Server", "Support"),
        )
        for ((title, pages) in sections) {
            SettingsGroup(title) {
                destinations.filter { it.page in pages }.forEachIndexed { index, item ->
                    if (index > 0) SettingsDivider()
                    SettingsRow(settingsTitle(item.page), item.description, item.icon, { c.navigate(item.page) })
                }
            }
        }
    }
    SignOutRow(signOut)
}

@Composable
private fun DebugLogSettings(c: PlayerController) {
    val log = c.debugLog
    val timeline by log.timeline.collectAsState()
    val webCopy = LocalDebugLogCopy.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var notice by remember { mutableStateOf("Copy the last 400 events with UTC timestamps") }
    var manualCopy by remember { mutableStateOf<String?>(null) }
    SettingsHeading("Debug log", "Recent activity is recorded locally using UTC timestamps, without account credentials or media names.")
    SettingsGroup("DIAGNOSTICS") {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("${timeline.lines.size}", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    Text("Events retained", color = Muted, fontSize = 12.sp)
                }
                Column(Modifier.weight(1f)) {
                    Text("${timeline.pending.size}", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    Text("Operations in progress", color = Muted, fontSize = 12.sp)
                }
            }
            FlatButton("Copy log", {
                val text = log.timeline.value.text()
                scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    val copied = if (webCopy != null) webCopy(text) else runCatching {
                        clipboard.setText(AnnotatedString(text))
                    }.isSuccess
                    manualCopy = if (copied) null else text
                    notice = if (copied) "Copied to clipboard" else "Clipboard unavailable. Select the log below to copy."
                }
            }, Modifier.fillMaxWidth(), primary = true)
            Text(notice, color = Muted, fontSize = 13.sp)
        }
        SettingsDivider()
        SettingsRow("Automatic diagnostics", if (c.diagnostics.enabled) "Enabled" else "Off",
            Res.drawable.ic_dns, { c.navigate("Automatic diagnostics") })
    }
    if (timeline.pending.isNotEmpty()) SettingsGroup("IN PROGRESS") {
        SettingsDescription(timeline.pending.entries.joinToString("\n") { (id, name) -> "#$id $name" })
    }
    SettingsGroup(if (manualCopy == null) "LATEST EVENTS" else "FULL LOG") {
        SelectionContainer {
            Text(manualCopy ?: timeline.lines.takeLast(60).asReversed().joinToString("\n\n"),
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                color = TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                lineHeight = 17.sp)
        }
    }
}

internal val LocalDebugLogCopy = staticCompositionLocalOf<(suspend (String) -> Boolean)?> { null }

@Composable
private fun AutomaticDiagnosticsSettings(c: PlayerController) {
    val diagnostics = c.diagnostics
    val supported = "sparrowDiagnostics" in c.capabilities
    SettingsHeading("Automatic diagnostics", "Help your server administrator investigate playback and connection problems.")
    SettingsGroup("YOUR CHOICE") {
        PreferenceToggle("Send incident reports", diagnostics.enabled,
            subtitle = "Automatically report playback stalls, failed requests, cache failures and player errors.",
            enabled = supported || diagnostics.enabled) {
            diagnostics.setEnabled(it)
        }
        SettingsDescription(
            "Off by default. Reports go only to this Sparrow server and are visible to its administrators. " +
                "They contain recent operation names and timings, playback buffer status, app build, platform and a random device identifier. " +
                "They are linked to your signed-in account; they do not contain credentials, URLs, search terms or music names."
        )
        SettingsDescription("Reports are kept on the server for up to 14 days. Turning this off deletes pending reports on this device; previously sent reports remain until the server removes them.")
        if (!supported && !diagnostics.enabled)
            SettingsDescription(if (c.offline) "Reconnect to enable automatic reporting." else "This server does not support automatic diagnostics.")
    }
    if (diagnostics.enabled) {
        SettingsGroup("DELIVERY") {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${diagnostics.pending} reports waiting", fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
                Text(if (diagnostics.lastSentAt > 0) "Last sent: ${kotlin.time.Instant.fromEpochMilliseconds(diagnostics.lastSentAt)} UTC"
                    else "No reports sent yet.", color = Muted, fontSize = 13.sp)
                if (diagnostics.message.isNotBlank()) Text(diagnostics.message, color = Muted, fontSize = 13.sp)
                SettingsDescription("Reports wait for a connection and a safe playback buffer, then retry automatically.")
                FlatButton("Send diagnostic report", diagnostics::manualReport, Modifier.fillMaxWidth(), primary = true)
            }
        }
    } else if (diagnostics.message.isNotBlank()) {
        SettingsDescription(diagnostics.message)
    }
}

private enum class ProfileRequest { Load, Reset }

@Composable
private fun ListenerProfileSettings(c: PlayerController, client: OpenSubsonicClient) {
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
            ListenerProfileCharts(summary)
            SettingsRow(
                "Listening in your profile",
                "Events: ${summary.events} · Tracks: ${summary.tracks} · Sessions: ${summary.sessions}",
                Res.drawable.ic_library_music,
                detail = "Listening time: ${summary.listenedMs.milliseconds}\nRadio time: ${summary.radioMs.milliseconds}",
            )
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
    if (confirmReset) {
        DisposableEffect(c) {
            c.dialogOpen = true
            onDispose { c.dialogOpen = false }
        }
        SparrowAlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset your listener profile?") },
            text = {
                Text(
                    "This clears what this server has learned from your listening. " +
                        "It can’t be undone. Your ratings and listening history will be kept."
                )
            },
            confirmButton = {
                TextButton({
                    confirmReset = false
                    request = ProfileRequest.Reset
                }) { Text("Reset profile", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ confirmReset = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ListenerProfileCharts(profile: SonicTasteProfile) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val view = profile.visualization
        if (view != null) {
            Text("Music shaping your radio", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
            if (view.tracks.isEmpty()) {
                Text("No positive listening signals yet. As you listen and revisit music, recordings will appear here.",
                    fontSize = 14.sp, color = Muted)
            } else {
                Text("The strongest positive signals from the last 180 days. Longer bars mean stronger evidence from listening, replays, and time spent with a station.",
                    fontSize = 14.sp, color = Muted)
                view.tracks.forEach { track ->
                    ProfileBar("${track.title} · ${track.artist}", track.strength, "${(track.strength * 100).roundToInt()}/100")
                }
            }
            if (view.genres.isNotEmpty()) {
                Text("Genre mix", Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold)
                Text("Up to six genres, by share of positive listening evidence from genre-tagged recordings.",
                    fontSize = 14.sp, color = Muted)
                view.genres.forEach { genre ->
                    ProfileBar(genre.name, genre.share, "${(genre.share * 100).roundToInt()}%")
                }
            }
        }
        if (profile.listenedMs > 0) {
            val share = profile.radioMs.toDouble() / profile.listenedMs
            ProfileBar("Radio’s share of reported listening time", share, "${(share * 100).roundToInt()}%")
        }
    }
}

@Composable
private fun ProfileBar(label: String, fraction: Double, value: String) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), fontSize = 14.sp)
            Text(value, color = Muted, fontSize = 13.sp)
        }
        Box(Modifier.fillMaxWidth().padding(top = 3.dp).height(6.dp)
            .clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = .10f))) {
            Spacer(Modifier.fillMaxHeight().fillMaxWidth(fraction.toFloat().coerceIn(0f, 1f))
                .background(MaterialTheme.colorScheme.primary))
        }
    }
}

private val PreviewTheme =
    ArtworkTheme(
        corners = listOf(Color(0xFF78503A), Color(0xFF925831), Color(0xFF454D78), Color(0xFF526966))
    )

@Composable
private fun AppearanceSettings(c: PlayerController) {
    val prefs = c.music.preferences
    val saturation = prefs.backgroundSaturation.coerceIn(0, 100)
    SettingsHeading("Make it yours", "Customize the look, motion and layout of your player.")
    AppearanceSection("Colors") {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Box(
                Modifier.fillMaxWidth().height(114.dp).clip(RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.BottomStart,
            ) {
                ArtworkBackdrop(
                    PreviewTheme,
                    saturation = saturation,
                )
                Column(Modifier.padding(14.dp)) {
                    Text("Artwork colors", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text("Background preview", fontSize = 13.sp, color = Muted)
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Background saturation", Modifier.weight(1f), fontSize = 16.sp)
                Text("$saturation%", color = Muted, fontSize = 14.sp)
            }
            Slider(
                value = saturation.toFloat(),
                onValueChange = {
                    val value = it.roundToInt()
                    if (value != c.music.preferences.backgroundSaturation)
                        c.music.configure(c.music.preferences.copy(backgroundSaturation = value))
                },
                valueRange = 0f..100f,
                modifier =
                    Modifier.fillMaxWidth().semantics {
                        contentDescription = "Background saturation"
                    },
                colors =
                    SliderDefaults.colors(
                        thumbColor = TextPrimary,
                        activeTrackColor = TextPrimary,
                        inactiveTrackColor = Color.White.copy(alpha = .18f),
                    ),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Grayscale", color = Muted, fontSize = 13.sp)
                Text("Vivid", color = Muted, fontSize = 13.sp)
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "Adjust the color of artwork-based backgrounds throughout the player.",
                color = Muted,
                fontSize = 14.sp,
            )
            TextButton(
                onClick = {
                    c.music.configure(
                        c.music.preferences.copy(backgroundSaturation = DefaultBackgroundSaturation)
                    )
                },
                enabled = saturation != DefaultBackgroundSaturation,
                modifier = Modifier.align(Alignment.End),
            ) {
                Text(
                    "Reset to default",
                    color = if (saturation == DefaultBackgroundSaturation) Muted else TextPrimary,
                )
            }
        }
    }
    if (supportsNowPlayingLayouts || !LocalIosPlayer.current) {
        AppearanceSection("Now Playing") {
            if (supportsNowPlayingLayouts) {
                val layouts = NowPlayingLayout.entries
                Choice("Player layout on this device", prefs.nowPlayingLayout.label, layouts.map { it.label }) {
                    c.music.configure(c.music.preferences.copy(nowPlayingLayout = layouts[it]))
                }
                val controls = WidePlayerControls.entries
                Choice("Controls on wide screens", prefs.widePlayerControls.label, controls.map { it.label },
                    detail = "Keep shuffle and repeat at the bottom or move them beside the playback buttons.") {
                    c.music.configure(c.music.preferences.copy(widePlayerControls = controls[it]))
                }
            }
            if (!LocalIosPlayer.current) AppearanceToggle(
                "Show volume slider",
                "You can always adjust volume in Settings → Playback.",
                prefs.showPlayerVolume,
            ) {
                c.music.configure(c.music.preferences.copy(showPlayerVolume = it))
            }
        }
    }
    AppearanceSection("Navigation") {
        AppearanceToggle(
            "Show bottom tab labels",
            "Display names below or beside the navigation icons.",
            prefs.tabLabels,
        ) {
            c.music.configure(c.music.preferences.copy(tabLabels = it))
        }
    }
    AppearanceSection("Home") {
        val mixes = c.mixChoices
        Choice("Instant playback", mixes.find { it.key == c.home.defaultKey }?.name ?: "Your Radio",
            mixes.map { it.name }, detail = "Default for shortcuts and Ctrl/⌘ + Shift + M.") { index ->
            c.changeMixes { it.copy(defaultKey = mixes[index].key) }
        }
        AppearanceToggle("Play with an empty queue", "Start your default mix with Play or Space.", prefs.playWhenEmpty) {
            c.music.configure(c.music.preferences.copy(playWhenEmpty = it))
        }
        val sections = (prefs.homeSections + HomeSection.entries).distinct()
        sections.forEachIndexed { index, section ->
            AppearanceToggle(section.label, "Show on Home", section !in prefs.hiddenHomeSections) {
                val current = c.music.preferences
                c.music.configure(current.copy(hiddenHomeSections = if (it) current.hiddenHomeSections - section
                    else current.hiddenHomeSections + section))
            }
            if (index > 0) {
                TextButton(onClick = {
                    val reordered = sections.toMutableList().apply { add(index - 1, removeAt(index)) }
                    c.music.configure(c.music.preferences.copy(homeSections = reordered))
                }) { Text("Move ${section.label} up") }
            }
        }
    }
    AppearanceSection("Ratings") {
        val styles = RatingStyle.entries
        Choice("Rating style on this device", prefs.ratingStyle.label, styles.map { it.label },
            detail = "Four or five stars are favourites. Thumbs up sets five stars; thumbs down sets one.") {
            c.music.configure(c.music.preferences.copy(ratingStyle = styles[it]))
        }
    }
    AppearanceSection("Artist pages") {
        AppearanceToggle(
            "Prefer romanized artist names",
            "Display artist names in the Latin alphabet when available.",
            prefs.romanizedArtists,
        ) {
            c.music.configure(c.music.preferences.copy(romanizedArtists = it))
        }
        AppearanceToggle(
            "Large release covers",
            "Show a cover grid instead of a compact discography.",
            prefs.largeArtistCovers,
        ) {
            c.music.configure(c.music.preferences.copy(largeArtistCovers = it))
        }
        AppearanceToggle(
            "Group releases by type",
            "Separate albums, singles, EPs, and other releases.",
            prefs.groupArtistReleases,
        ) {
            c.music.configure(c.music.preferences.copy(groupArtistReleases = it))
        }
    }
    AppearanceSection("Motion") {
        AppearanceToggle(
            "Animate album cover",
            "Move the cover into place when opening Now Playing.",
            prefs.coverMotion,
        ) {
            c.music.configure(c.music.preferences.copy(coverMotion = it))
        }
    }
    if (c.nativeClient && !LocalMobilePlayer.current)
        AppearanceSection("Window") {
            AppearanceToggle(
                "Show system title bar",
                "Turn off for a completely frameless window.",
                prefs.systemTitleBar,
            ) {
                c.music.configure(c.music.preferences.copy(systemTitleBar = it))
            }
        }
}

internal val PlaybackQualities =
    listOf(DownloadQuality("original")) +
        listOf("opus", "mp3").flatMap { format ->
            listOf(64, 96, 128, 160, 192, 256, 320).map { DownloadQuality(format, it) }
        }

@Composable
private fun QualityChoice(
    title: String,
    value: DownloadQuality,
    change: (DownloadQuality) -> Unit,
) {
    Choice(title, value.label, PlaybackQualities.map { it.label }) { change(PlaybackQualities[it]) }
}

@Composable
private fun SourcePage(c: PlayerController) {
    val identity = c.savedConnection
    SettingsHeading("Your connection", "Check which address the player is using and change the route for this device.")
    SettingsGroup("ACTIVE ENDPOINT") {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ConnectionStatus(c)
            SelectionContainer {
                Text(if (c.offline) "Not connected" else c.client?.baseUrl.orEmpty(),
                    fontSize = 17.sp, fontWeight = FontWeight.Medium)
            }
            if (c.offline) FlatButton("Reconnect", c::reconnect, Modifier.fillMaxWidth(), primary = true)
        }
    }
    if (identity?.serverId?.isNotBlank() == true) {
        if (c.nativeClient)
            SettingsGroup("THIS DEVICE") {
                EndpointFields(
                    identity.localOverride,
                    identity.remoteOverride,
                    "Choose the addresses used by this device. Remote URL overrides the server’s default; if you also set a local URL, it is tried first.",
                    !c.busy,
                    c::configureRoutes,
                )
            }
        SettingsGroup("SERVER ENDPOINTS") {
            SettingsRow(
                "Local",
                identity.localEndpoint.ifBlank { "Not configured" },
                Res.drawable.ic_home,
            )
            SettingsDivider()
            SettingsRow(
                "Remote",
                identity.remoteEndpoint.ifBlank { "Not configured" },
                Res.drawable.ic_library_music,
            )
        }
        if (!c.nativeClient)
            Text(
                "This browser uses the endpoint it was opened from. A web session cannot be transferred to a different origin; HTTPS also blocks insecure local endpoints.",
                Modifier.padding(15.dp),
                color = Muted,
            )
    }
}

@Composable
internal fun EndpointFields(
    local: String,
    remote: String,
    explanation: String,
    enabled: Boolean,
    save: (String, String) -> Unit,
) {
    var localText by remember(local) { mutableStateOf(local) }
    var remoteText by remember(remote) { mutableStateOf(remote) }
    Column(
        Modifier.fillMaxWidth().padding(15.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(explanation, color = Muted, fontSize = 14.sp)
        SparrowTextField(
            "local-endpoint",
            localText,
            { localText = it },
            label = "Local URL",
            placeholder = "http://192.168.0.100:4040",
            kind = TextEntryKind.Url,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        )
        SparrowTextField(
            "remote-endpoint",
            remoteText,
            { remoteText = it },
            label = "Remote URL",
            placeholder = "https://music.example.com",
            kind = TextEntryKind.Url,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        )
        FlatButton(
            "Save endpoints",
            { save(localText, remoteText) },
            Modifier.fillMaxWidth(),
            primary = true,
            enabled = enabled && (localText != local || remoteText != remote),
        )
    }
}

@Composable
private fun AppearanceSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    SettingsGroup(title, content)
}

@Composable
private fun AppearanceToggle(
    title: String,
    subtitle: String,
    checked: Boolean,
    change: (Boolean) -> Unit,
) {
    PreferenceToggle(title, checked, subtitle = subtitle, change = change)
}
