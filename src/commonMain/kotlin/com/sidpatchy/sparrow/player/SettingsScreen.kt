package com.sidpatchy.sparrow.player

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlin.math.roundToInt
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
        HorizontalDivider(color = Color.White.copy(alpha = .13f))
        Column(content = content)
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
            "Appearance" -> AppearanceSettings(c)
            "Downloads & Cache" -> DownloadSettings(c)
            "Account" ->
                SettingsRow(
                    c.profile?.username.orEmpty(),
                    listOfNotNull(
                            if (c.profile?.adminRole == true) "Administrator" else "Listener",
                            c.profile?.email?.takeIf { it.isNotBlank() },
                        )
                        .joinToString(" · "),
                    Res.drawable.ic_person,
                )
            "Source" ->
                SettingsRow(
                    "Connected server",
                    c.client?.baseUrl.orEmpty(),
                    Res.drawable.ic_library_music,
                )
            "Playback" ->
                Row(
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
            "About" ->
                SettingsRow(
                    "Sparrow Player",
                    "0.1.0 · OpenSubsonic and Sparrow",
                    Res.drawable.ic_library_music,
                )
            else ->
                Column {
                    SettingsRow(
                        "Account",
                        c.profile?.username.orEmpty(),
                        Res.drawable.ic_person,
                        { c.navigate("Account") },
                    )
                    SettingsRow(
                        "Source",
                        c.client?.baseUrl.orEmpty(),
                        Res.drawable.ic_library_music,
                        { c.navigate("Source") },
                    )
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
                    if (c.profile?.adminRole == true)
                        SettingsRow(
                            "Server",
                            "Manage library, scanning and users",
                            Res.drawable.ic_settings,
                            { c.navigate("Server") },
                        )
                    SettingsRow(
                        "About",
                        "Sparrow Player",
                        Res.drawable.ic_library_music,
                        { c.navigate("About") },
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
    if (disconnect) {
        DisposableEffect(c) {
            c.dialogOpen = true
            onDispose { c.dialogOpen = false }
        }
        AlertDialog(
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
    AppearanceSection("Navigation") {
        AppearanceToggle(
            "Show bottom tab labels",
            "Display names below or beside the navigation icons.",
            prefs.tabLabels,
        ) {
            c.music.configure(c.music.preferences.copy(tabLabels = it))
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
