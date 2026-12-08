package com.sidpatchy.sparrow.player

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.opensubsonic.User
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*

@Composable
internal fun Management(controller: PlayerController) {
    var rootText by
        remember(controller.librarySettings) {
            mutableStateOf(controller.librarySettings?.roots?.joinToString("\n").orEmpty())
        }
    var editRoots by remember { mutableStateOf(false) }
    var newUser by remember { mutableStateOf(false) }
    var deactivate by remember { mutableStateOf<User?>(null) }
    DisposableEffect(editRoots, newUser, deactivate) {
        controller.dialogOpen = editRoots || newUser || deactivate != null
        onDispose { controller.dialogOpen = false }
    }
    SettingsPage(controller) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsIcon(Res.drawable.ic_settings)
            Column(Modifier.weight(1f)) {
                Text("Your server", fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                Text(controller.client?.baseUrl.orEmpty(), color = Muted, fontSize = 13.sp)
            }
            TextButton(controller::refreshServer, enabled = !controller.busy) { Text("Refresh") }
        }
        SettingsGroup("LIBRARY") {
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
                if (status?.scanning == true) LinearProgressIndicator(Modifier.fillMaxWidth())
                status?.error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                }
                FlatButton(
                    "Scan library",
                    controller::scan,
                    Modifier.fillMaxWidth(),
                    enabled = status?.scanning != true && !controller.busy,
                    primary = true,
                )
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
        }
        SettingsGroup("USERS · ${controller.users.size}") {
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
                        DropdownMenu(menuOpen, { menuOpen = false }) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (user.downloadRole) "Disable downloads"
                                        else "Allow downloads"
                                    )
                                },
                                onClick = {
                                    menuOpen = false
                                    controller.setDownloadRole(user)
                                },
                            )
                            if (user.username != controller.profile?.username) {
                                DropdownMenuItem(
                                    text = {
                                        Text(if (user.adminRole) "Remove admin" else "Make admin")
                                    },
                                    onClick = {
                                        menuOpen = false
                                        controller.setAdmin(user)
                                    },
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text("Deactivate", color = MaterialTheme.colorScheme.error)
                                    },
                                    onClick = {
                                        menuOpen = false
                                        deactivate = user
                                    },
                                )
                            }
                        }
                    }
                }
                SettingsDivider()
            }
            Row(Modifier.padding(12.dp)) {
                FlatButton(
                    "Add user",
                    { newUser = true },
                    Modifier.fillMaxWidth(),
                    enabled = !controller.busy,
                )
            }
        }
    }
    if (editRoots) {
        val settings = controller.librarySettings
        val cancel = {
            rootText = settings?.roots?.joinToString("\n").orEmpty()
            editRoots = false
        }
        AlertDialog(
            onDismissRequest = cancel,
            title = { Text("Music folders") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "Enter absolute paths on the server, one directory per line.",
                        color = Muted,
                    )
                    OutlinedTextField(
                        rootText,
                        { rootText = it },
                        label = { Text("Music roots") },
                        modifier = Modifier.fillMaxWidth(),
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
        AlertDialog(
            onDismissRequest = { newUser = false },
            title = { Text("Add local user") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Username") })
                    OutlinedTextField(email, { email = it }, label = { Text("Email") })
                    OutlinedTextField(
                        password,
                        { password = it },
                        label = { Text("Password") },
                        visualTransformation = PasswordVisualTransformation(),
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
        AlertDialog(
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
