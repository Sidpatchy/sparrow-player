package com.sidpatchy.sparrow.player

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.sidpatchy.sparrow.opensubsonic.User

@Composable
internal fun UserPermissionsDialog(user: User, dismiss: () -> Unit, save: (Map<String, Boolean>, Int) -> Unit) {
    val original = remember(user) {
        linkedMapOf(
            "streamRole" to user.streamRole,
            "downloadRole" to user.downloadRole,
            "settingsRole" to user.settingsRole,
            "commentRole" to user.commentRole,
            "shareRole" to user.shareRole,
            "jukeboxRole" to user.jukeboxRole,
            "podcastRole" to user.podcastRole,
        )
    }
    val labels = mapOf(
        "streamRole" to "Stream music",
        "downloadRole" to "Download music",
        "settingsRole" to "Change own account settings",
        "commentRole" to "Post comments",
        "shareRole" to "Create shared links",
        "jukeboxRole" to "Control server-side audio",
        "podcastRole" to "Manage podcasts",
    )
    val edited = remember(user) { mutableStateMapOf<String, Boolean>().apply { putAll(original) } }
    var bitrate by remember(user) { mutableStateOf(user.maxBitRate) }
    val bitrates = listOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
    fun quality(value: Int) = if (value == 0) "Unlimited" else "$value kbps"
    SparrowAlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Permissions for ${user.username}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((role, initial) in original)
                    PreferenceToggle(labels.getValue(role), edited[role] ?: initial) { edited[role] = it }
                Choice("Maximum streaming bitrate", quality(bitrate), bitrates.map(::quality)) { bitrate = bitrates[it] }
            }
        },
        confirmButton = {
            TextButton({ save(edited.filter { (role, value) -> original[role] != value }, bitrate) }) { Text("Save") }
        },
        dismissButton = { TextButton(dismiss) { Text("Cancel") } },
    )
}
