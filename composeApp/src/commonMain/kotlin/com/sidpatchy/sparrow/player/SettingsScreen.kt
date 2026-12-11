package com.sidpatchy.sparrow.player

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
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

@Composable
internal fun SettingsPage(c: PlayerController, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 760.dp)
                .fillMaxWidth()
                .fillMaxHeight()
                .verticalScroll(rememberSessionScroll(c, c.scrollKey("main")))
                .padding(horizontal = 15.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            content = content,
        )
    }
}

@Composable
internal fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        Text(
            title,
            Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 5.dp),
            color = TextPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
        )
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Color.White.copy(alpha = .06f))
                .padding(vertical = 4.dp),
            content = content,
        )
    }
}

@Composable
internal fun SettingsDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = Color.White.copy(alpha = .09f))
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
) {
    val tint = if (destructive) MaterialTheme.colorScheme.error else TextPrimary
    Row(
        Modifier.fillMaxWidth()
            .then(
                if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick)
                else Modifier
            )
            .heightIn(min = 59.dp)
            .padding(horizontal = 15.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        SettingsIcon(icon, tint)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontSize = 17.sp, color = tint)
            Text(subtitle, fontSize = 14.sp, color = Muted)
            if (detail != null) Text(detail, fontSize = 13.sp, color = Muted)
        }
        if (onClick != null) Symbol(Res.drawable.ic_chevron_right, null, tint = Muted)
    }
}

@Composable
internal fun Settings(c: PlayerController) {
    val scope = rememberCoroutineScope()
    var disconnect by remember { mutableStateOf(false) }
    SettingsPage(c) {
        when (c.page) {
            "Debug log" -> DebugLogSettings(c.debugLog)
            "Appearance" -> AppearanceSettings(c)
            "Downloads & Cache" -> DownloadSettings(c)
            "Account" -> {
                SettingsRow(
                    c.profile?.username.orEmpty(),
                    listOfNotNull(
                            if (c.profile?.adminRole == true) "Administrator" else "Listener",
                            c.profile?.email?.takeIf { it.isNotBlank() },
                        )
                        .joinToString(" · "),
                    Res.drawable.ic_person,
                )
                SettingsGroup("PREFERENCES") {
                    PreferenceToggle(
                        "Sync settings with server",
                        c.music.preferences.syncPreferences,
                    ) {
                        c.music.configure(c.music.preferences.copy(syncPreferences = it))
                    }
                    Text(
                        if ("sparrowPlayerSettings" !in c.capabilities)
                            "Server does not support preference sync."
                        else if (!c.music.preferences.syncPreferences)
                            "Settings stay on this device."
                        else if (c.offline) "Changes will sync when you reconnect."
                        else c.preferenceSyncStatus,
                        Modifier.padding(15.dp),
                        color = Muted,
                        fontSize = 13.sp,
                    )
                }
                if ("sparrowTasteProfile" in c.capabilities) {
                    SettingsGroup("LISTENER PROFILE") {
                        Text(
                            "Your player sends listening observations to this Sparrow server. Radio learns from your account’s listening without a third-party recommendation service.",
                            Modifier.padding(15.dp),
                            color = Muted,
                            fontSize = 14.sp,
                        )
                        val client = c.client
                        if (client == null || c.offline) {
                            Text("Reconnect to view your listener profile.", Modifier.padding(15.dp), color = Muted)
                        } else {
                            key(client, c.profile?.username) { ListenerProfileSettings(c, client) }
                        }
                    }
                }
            }
            "Source" -> SourcePage(c)
            "Playback" -> {
                val prefs = c.music.preferences
                SettingsGroup("STREAMING QUALITY") {
                    Text(
                        "Use the best quality on your home network and choose how much bandwidth to use away from home.",
                        Modifier.padding(15.dp),
                        color = Muted,
                        fontSize = 14.sp,
                    )
                    QualityChoice("Local network", prefs.localPlaybackQuality) {
                        c.music.configure(c.music.preferences.copy(localPlaybackQuality = it))
                    }
                    QualityChoice("Remote", prefs.remotePlaybackQuality) {
                        c.music.configure(c.music.preferences.copy(remotePlaybackQuality = it))
                    }
                    Text(
                        if (c.offline) "Offline · Playing available copies"
                        else if (c.localConnection) "Connected locally" else "Connected remotely",
                        Modifier.padding(15.dp),
                        color = Muted,
                    )
                    SettingsRow(
                        "Download quality",
                        prefs.quality.label,
                        Res.drawable.ic_download,
                        { c.navigate("Downloads & Cache") },
                    )
                }
                if (!LocalIosPlayer.current) Row(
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
                }
            }
            "About" ->
                SettingsRow(
                    "Sparrow Player",
                    "0.1.0 · OpenSubsonic and Sparrow",
                    Res.drawable.ic_library_music,
                )
            else ->
                Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    SettingsGroup("YOUR ACCOUNT") {
                        SettingsRow(
                            "Account",
                            c.profile?.username.orEmpty(),
                            Res.drawable.ic_person,
                            { c.navigate("Account") },
                        )
                        SettingsRow(
                            "Connection",
                            c.client?.baseUrl.orEmpty(),
                            Res.drawable.ic_library_music,
                            { c.navigate("Source") },
                        )
                    }
                    SettingsGroup("PLAYER") {
                        SettingsRow(
                            "Playback",
                            "Audio and volume",
                            Res.drawable.ic_volume_up,
                            { c.navigate("Playback") },
                        )
                        SettingsRow(
                            "Appearance",
                            "Colors, navigation and player motion",
                            Res.drawable.ic_settings,
                            { c.navigate("Appearance") },
                        )
                        SettingsRow(
                            "Downloads & Cache",
                            "Offline quality, queue and storage",
                            Res.drawable.ic_download,
                            { c.navigate("Downloads & Cache") },
                        )
                    }
                    if (c.profile?.adminRole == true)
                        SettingsGroup("ADMINISTRATION") {
                            SettingsRow(
                                "Server administration",
                                "Manage library, scanning and users",
                                Res.drawable.ic_settings,
                                { c.navigate("Server") },
                            )
                        }
                    SettingsGroup("ABOUT") {
                        SettingsRow(
                            "About",
                            "Sparrow Player",
                            Res.drawable.ic_library_music,
                            { c.navigate("About") },
                        )
                        SettingsDivider()
                        SettingsRow(
                            "Debug log",
                            "Playback, navigation and request timings on this device",
                            Res.drawable.ic_settings,
                            { c.navigate("Debug log") },
                        )
                        SettingsDivider()
                        SettingsRow(
                            "Disconnect",
                            "Sign out of this server",
                            Res.drawable.ic_power_settings_new,
                            { disconnect = true },
                            destructive = true,
                        )
                    }
                }
        }
    }
    if (disconnect) {
        DisposableEffect(c) {
            c.dialogOpen = true
            onDispose { c.dialogOpen = false }
        }
        SparrowAlertDialog(
            onDismissRequest = { disconnect = false },
            title = { Text("Disconnect from server?") },
            text = {
                Text(
                    "Playback will stop and your session will end. Your library and listening history will remain on the server."
                )
            },
            confirmButton = {
                TextButton({
                    disconnect = false
                    scope.launch { runCatching { c.disconnect() } }
                }) {
                    Text("Disconnect", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton({ disconnect = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun DebugLogSettings(log: PlayerDebugLog) {
    val timeline by log.timeline.collectAsState()
    val webCopy = LocalDebugLogCopy.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var notice by remember { mutableStateOf("Copy the last 400 events with UTC timestamps") }
    var manualCopy by remember { mutableStateOf<String?>(null) }
    SettingsGroup("DEBUG LOG") {
        SettingsRow("Copy log", notice,
            Res.drawable.ic_settings, {
                val text = log.timeline.value.text()
                scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    val copied = if (webCopy != null) webCopy(text) else runCatching {
                        clipboard.setText(AnnotatedString(text))
                    }.isSuccess
                    manualCopy = if (copied) null else text
                    notice = if (copied) "Copied to clipboard" else "Clipboard unavailable. Select the log below to copy."
                }
            })
    }
    if (timeline.pending.isNotEmpty()) Text(
        "In progress: " + timeline.pending.entries.joinToString { (id, name) -> "#$id $name" },
        color = Muted,
    )
    SelectionContainer {
        Text(manualCopy ?: timeline.lines.takeLast(60).asReversed().joinToString("\n"),
            color = TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
    }
}

internal val LocalDebugLogCopy = staticCompositionLocalOf<(suspend (String) -> Boolean)?> { null }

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
    if (supportsNowPlayingLayouts) {
        AppearanceSection("Now Playing") {
            val layouts = NowPlayingLayout.entries
            Choice("Player layout on this device", prefs.nowPlayingLayout.label, layouts.map { it.label }) {
                c.music.configure(c.music.preferences.copy(nowPlayingLayout = layouts[it]))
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
    SettingsGroup("CONNECTION") {
        SettingsRow("Active endpoint", if (c.offline) "None (offline)" else c.client?.baseUrl.orEmpty(), Res.drawable.ic_library_music)
        Text(
            if (c.offline) "Offline"
            else if (c.localConnection) "Local network" else "Remote network",
            Modifier.padding(horizontal = 15.dp, vertical = 8.dp),
            color = Muted,
        )
    }
    if (identity?.serverId?.isNotBlank() == true) {
        SettingsGroup("SERVER ENDPOINTS") {
            SettingsRow(
                "Local",
                identity.localEndpoint.ifBlank { "Not configured" },
                Res.drawable.ic_home,
            )
            SettingsRow(
                "Remote",
                identity.remoteEndpoint.ifBlank { "Not configured" },
                Res.drawable.ic_library_music,
            )
        }
        if (c.nativeClient)
            SettingsGroup("THIS DEVICE") {
                EndpointFields(
                    identity.localOverride,
                    identity.remoteOverride,
                    "Set Remote URL to use that address instead of the server defaults. If you also set Local URL, Sparrow tries it first.",
                    !c.busy,
                    c::configureRoutes,
                )
            }
        else
            Text(
                "This browser uses the endpoint it was opened from. A web session cannot be transferred to a different origin; HTTPS also blocks insecure local endpoints.",
                Modifier.padding(15.dp),
                color = Muted,
            )
    }
    if (c.offline) FlatButton("Reconnect", c::reconnect)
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
            enabled = enabled && (localText != local || remoteText != remote),
        )
    }
}

@Composable
private fun AppearanceSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            title,
            Modifier.padding(horizontal = 4.dp),
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Color.White.copy(alpha = .055f)),
            content = content,
        )
    }
}

@Composable
private fun AppearanceToggle(
    title: String,
    subtitle: String,
    checked: Boolean,
    change: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .toggleable(checked, role = Role.Switch, onValueChange = change)
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontSize = 16.sp)
            Text(subtitle, fontSize = 14.sp, color = Muted)
        }
        Switch(checked, onCheckedChange = null)
    }
}
