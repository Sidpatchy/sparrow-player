package com.sidpatchy.sparrow.player

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.extensions.ProviderSettings
import com.sidpatchy.sparrow.extensions.SparrowClient
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ProviderSettingsDialog(client: OpenSubsonicClient, dismiss: () -> Unit) {
    val api = remember(client) { SparrowClient(client) }
    val scope = rememberCoroutineScope()
    var settings by remember { mutableStateOf<ProviderSettings?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var acoustIdKey by remember { mutableStateOf("") }
    var fanartKey by remember { mutableStateOf("") }
    var clearAcoustId by remember { mutableStateOf(false) }
    var clearFanart by remember { mutableStateOf(false) }
    LaunchedEffect(client) {
        try {
            settings = api.providerSettings()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Unable to load provider settings"
        }
    }
    SparrowAlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text("Provider settings") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                settings?.let { value ->
                    SparrowTextField("provider-musicbrainz-url", value.musicBrainzUrl,
                        { settings = value.copy(musicBrainzUrl = it) }, "MusicBrainz URL", kind = TextEntryKind.Url)
                    SparrowTextField("provider-acoustid-url", value.acoustIdUrl,
                        { settings = value.copy(acoustIdUrl = it) }, "AcoustID URL", kind = TextEntryKind.Url)
                    SparrowTextField("provider-user-agent", value.userAgent,
                        { settings = value.copy(userAgent = it) }, "Metadata user agent", kind = TextEntryKind.Literal)
                    SparrowTextField("provider-acoustid-key", acoustIdKey, { acoustIdKey = it; clearAcoustId = false },
                        "AcoustID key", kind = TextEntryKind.Token,
                        supportingText = if (value.acoustIdKeyConfigured) "A key is configured. Leave blank to keep it." else "Optional fingerprint matching.")
                    if (value.acoustIdKeyConfigured)
                        PreferenceToggle("Clear existing AcoustID key", clearAcoustId) {
                            clearAcoustId = it
                            if (it) acoustIdKey = ""
                        }
                    SparrowTextField("provider-fanart-key", fanartKey, { fanartKey = it; clearFanart = false },
                        "Fanart.tv key", kind = TextEntryKind.Token,
                        supportingText = if (value.fanartKeyConfigured) "A key is configured. Leave blank to keep it." else "Optional artist artwork provider.")
                    if (value.fanartKeyConfigured)
                        PreferenceToggle("Clear existing Fanart.tv key", clearFanart) {
                            clearFanart = it
                            if (it) fanartKey = ""
                        }
                    SparrowTextField("provider-public-url", value.publicUrl,
                        { settings = value.copy(publicUrl = it) }, "Public share URL", kind = TextEntryKind.Url,
                        supportingText = "Leave blank to use the current server address.")
                    PreferenceToggle("Enable server-side audio (jukebox)", value.jukeboxEnabled) {
                        settings = value.copy(jukeboxEnabled = it)
                    }
                } ?: if (error.isEmpty()) CircularProgressIndicator() else Unit
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
            }
        },
        confirmButton = {
            TextButton({
                val value = settings ?: return@TextButton
                busy = true
                scope.launch {
                    try {
                        val changes = mutableMapOf(
                            "musicBrainzUrl" to value.musicBrainzUrl,
                            "acoustIdUrl" to value.acoustIdUrl,
                            "userAgent" to value.userAgent,
                            "publicUrl" to value.publicUrl,
                            "jukeboxEnabled" to value.jukeboxEnabled.toString(),
                        )
                        if (clearAcoustId || acoustIdKey.isNotEmpty()) changes["acoustIdKey"] = acoustIdKey
                        if (clearFanart || fanartKey.isNotEmpty()) changes["fanartKey"] = fanartKey
                        api.setProviderSettings(changes)
                        dismiss()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e.message ?: "Unable to save provider settings"
                    } finally {
                        busy = false
                    }
                }
            }, enabled = !busy && settings != null) { Text("Save") }
        },
        dismissButton = { TextButton(dismiss, enabled = !busy) { Text("Cancel") } },
    )
}

@Composable
internal fun PodcastStorageDialog(client: OpenSubsonicClient, dismiss: () -> Unit) {
    val api = remember(client) { SparrowClient(client) }
    val scope = rememberCoroutineScope()
    var directory by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(client) {
        try {
            directory = api.podcastDirectory()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Unable to load podcast storage"
        }
    }
    SparrowAlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text("Podcast storage") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                directory?.let {
                    SparrowTextField("podcast-directory", it, { directory = it }, "Podcast directory",
                        kind = TextEntryKind.Literal, enabled = !busy)
                    Text("Existing downloads are copied and verified before changing the directory. Original files are retained.",
                        color = Muted, fontSize = 13.sp)
                } ?: if (error.isEmpty()) CircularProgressIndicator() else Unit
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton({
                val path = directory ?: return@TextButton
                busy = true
                scope.launch {
                    try {
                        api.setPodcastDirectory(path)
                        dismiss()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e.message ?: "Unable to change podcast storage"
                    } finally {
                        busy = false
                    }
                }
            }, enabled = !busy && !directory.isNullOrBlank()) { Text("Save") }
        },
        dismissButton = { TextButton(dismiss, enabled = !busy) { Text("Cancel") } },
    )
}
