package com.sidpatchy.sparrow.player

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@Composable
internal actual fun Login(c: PlayerController, initialServer: String) {
    var server by remember { mutableStateOf(c.savedConnection?.server ?: initialServer) }
    var user by remember { mutableStateOf(c.savedConnection?.username.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf(c.savedConnection?.credentialKind == "apiKey") }
    var setupRequired by remember(server) { mutableStateOf(false) }
    var setupCode by remember(server) { mutableStateOf("") }
    LaunchedEffect(server) {
        delay(400)
        if (server.isNotBlank()) {
            try {
                setupRequired = c.setupRequired(server)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                setupRequired = false
            }
        }
    }
    val focus = LocalFocusManager.current
    val canSignIn =
        !c.busy &&
            server.isNotBlank() &&
            password.isNotBlank() &&
            (if (setupRequired) user.isNotBlank() && setupCode.isNotBlank() && password.length >= 8
            else apiKey || user.isNotBlank())
    val signIn = {
        if (canSignIn) {
            if (setupRequired) c.setupServer(server, setupCode, user, password)
            else c.login(server, user, password, apiKey)
        }
    }
    Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 380.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Symbol(
                Res.drawable.ic_library_music,
                null,
                Modifier.size(42.dp),
                LocalPalette.current.accent,
            )
            Text("Sparrow", fontSize = 38.sp, fontWeight = FontWeight.SemiBold)
            Text(
                if (setupRequired) "Set up your music server" else "Connect to your music server",
                color = Muted,
                fontSize = 16.sp,
            )
            if (!c.browserSessionsAllowed)
                Text(
                    "HTTP browser access requires signing in again after reload. Offline downloads require HTTPS.",
                    color = Muted,
                    fontSize = 13.sp,
                )
            OutlinedTextField(
                server,
                { server = it },
                label = { Text("Server URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("login-server-url"),
                enabled = !c.busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                keyboardActions =
                    KeyboardActions(
                        onNext = {
                            focus.moveFocus(androidx.compose.ui.focus.FocusDirection.Next)
                        }
                    ),
            )
            if (setupRequired) {
                Text(
                    "Create the first administrator. Find the one-time setup code in the Sparrow server console.",
                    color = Muted,
                    fontSize = 14.sp,
                )
                OutlinedTextField(
                    setupCode,
                    { setupCode = it },
                    Modifier.fillMaxWidth(),
                    label = { Text("Setup code") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    enabled = !c.busy,
                )
            }
            OutlinedTextField(
                user,
                { user = it },
                label = {
                    Text(
                        if (setupRequired) "Administrator username"
                        else if (apiKey) "Username (optional)" else "Username"
                    )
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                enabled = !c.busy,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                keyboardActions =
                    KeyboardActions(
                        onNext = {
                            focus.moveFocus(androidx.compose.ui.focus.FocusDirection.Next)
                        }
                    ),
            )
            OutlinedTextField(
                password,
                { password = it },
                label = { Text(if (!setupRequired && apiKey) "API key" else "Password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier =
                    Modifier.fillMaxWidth().onPreviewKeyEvent { event ->
                        if (
                            event.type == KeyEventType.KeyDown &&
                                (event.key == Key.Enter || event.key == Key.NumPadEnter)
                        ) {
                            signIn()
                            true
                        } else false
                    },
                enabled = !c.busy,
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                keyboardActions = KeyboardActions(onDone = { signIn() }),
            )
            if (!setupRequired)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(apiKey, { apiKey = it })
                    Text("Use API key")
                }
            FlatButton(
                if (setupRequired) "Create administrator" else "Sign in",
                signIn,
                modifier = Modifier.fillMaxWidth(),
                enabled = canSignIn,
                primary = true,
            )
            if (!setupRequired)
                FlatButton(
                    "Sign in with Authentik",
                    { c.loginOidc(server) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !c.busy,
                )
            c.deviceCode?.let {
                Text("Enter code $it in your browser", fontWeight = FontWeight.Bold)
                Button(c::openDeviceVerification) { Text("Open Authentik") }
            }
            if (c.busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton(c::cancelLogin) { Text("Cancel") }
            }
        }
    }
}
