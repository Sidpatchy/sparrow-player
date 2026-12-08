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

@Composable
internal fun Management(controller: PlayerController) {
    var rootText by
        remember(controller.librarySettings) {
            mutableStateOf(controller.librarySettings?.roots?.joinToString("\n").orEmpty())
        }
    var newUser by remember { mutableStateOf(false) }
    var deactivate by remember { mutableStateOf<User?>(null) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Library", style = MaterialTheme.typography.titleLarge)
        controller.librarySettings?.let { settings ->
            Text(
                if (settings.operatorManaged) "Library roots are managed by the server environment."
                else "Enter absolute paths on the server, one directory per line.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                rootText,
                { rootText = it },
                modifier = Modifier.fillMaxWidth(),
                enabled = !settings.operatorManaged && !controller.busy,
                label = { Text("Music roots") },
                minLines = 3,
            )
            if (!settings.operatorManaged)
                Button(
                    { controller.saveRoots(rootText.lines().filter { it.isNotBlank() }) },
                    enabled = !controller.busy,
                ) {
                    Text("Save library roots")
                }
            Text(
                "Removing a root does not remove imported albums or listening history.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                controller::scan,
                enabled = controller.scanStatus?.scanning != true && !controller.busy,
            ) {
                Text("Scan library")
            }
            OutlinedButton(controller::refreshServer, enabled = !controller.busy) {
                Text("Refresh")
            }
            controller.scanStatus?.let {
                Text(
                    if (it.scanning) "Scanning… ${it.count} tracks" else "${it.count} tracks",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        controller.scanStatus?.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Users",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            Button({ newUser = true }, enabled = !controller.busy) { Text("Add user") }
        }
        controller.users.forEach { user ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(user.username, fontWeight = FontWeight.Bold)
                    Text(
                        user.email ?: "",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                    )
                }
                Text(
                    if (user.adminRole) "Admin" else "Listener",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (user.username != controller.profile?.username) {
                    TextButton({ controller.setAdmin(user) }, enabled = !controller.busy) {
                        Text(if (user.adminRole) "Remove admin" else "Make admin")
                    }
                    TextButton({ deactivate = user }, enabled = !controller.busy) {
                        Text("Deactivate")
                    }
                }
            }
        }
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
