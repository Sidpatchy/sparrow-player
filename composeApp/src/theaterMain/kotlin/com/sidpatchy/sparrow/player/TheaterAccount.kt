package com.sidpatchy.sparrow.player

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class TheaterLoginForm(server: String) {
    var server by mutableStateOf(server)
    var username by mutableStateOf("")
}

// Android TV's IME takes over the D-pad as soon as an editable field gains
// focus. tvOS already waits for Select; a desktop keyboard can type directly.
internal val LocalSelectToEdit = staticCompositionLocalOf { false }

@Composable
internal fun TheaterField(
    id: String,
    label: String,
    value: String,
    change: (String) -> Unit,
    type: KeyboardType = KeyboardType.Text,
    action: ImeAction = ImeAction.Next,
    initial: Boolean = false,
    submit: (() -> Unit)? = null,
) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val secret = type == KeyboardType.Password
    val selectToEdit = LocalSelectToEdit.current
    var activated by remember(id) { mutableStateOf(false) }
    val readOnly = selectToEdit && !activated
    // Re-entering a saved query or server should put the caret at its end.
    // Keep IME composition and selection local, including for passwords.
    var editor by remember(id) { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    OutlinedTextField(
        editor.copy(text = value), { next ->
            editor = next
            if (value != next.text) change(next.text)
        },
        Modifier.testTag("theater-$id").fillMaxWidth().then(LocalTheaterFocus.current.target(id, initial, text = true))
            .onFocusChanged { if (!it.isFocused) activated = false }
            .onPreviewKeyEvent { event ->
                when {
                    event.key == Key.DirectionCenter || readOnly && event.key == Key.Enter -> {
                        if (event.type == KeyEventType.KeyUp) {
                            if (readOnly) activated = true else keyboard?.show()
                        }
                        true
                    }
                    event.key == Key.DirectionDown || event.key == Key.DirectionUp -> {
                        if (event.type == KeyEventType.KeyDown)
                            focus.moveFocus(if (event.key == Key.DirectionUp) FocusDirection.Up else FocusDirection.Down)
                        true
                    }
                    else -> false
                }
            },
        readOnly = readOnly,
        label = { Text(label) },
        shape = RoundedCornerShape(12.dp),
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = type, imeAction = action),
        keyboardActions = KeyboardActions(
            onNext = { focus.moveFocus(FocusDirection.Down) },
            onSearch = { keyboard?.hide(); submit?.invoke() },
            onDone = { keyboard?.hide(); submit?.invoke() },
        ),
    )
}

@Composable
internal fun TheaterSignIn(nav: TheaterNavigation, form: TheaterLoginForm) {
    val c = nav.player
    val device = nav.login == TheaterLogin.Device
    val api = nav.login == TheaterLogin.ApiKey
    val code = c.deviceCode
    // Passwords and API keys live only for the duration of this particular form.
    var secret by remember { mutableStateOf("") }
    var validation by remember { mutableStateOf<String?>(null) }
    fun clearIssue() {
        validation = null
        c.clearError()
    }
    fun submit(method: TheaterLogin) {
        val server = form.server.trim().let { if ("://" in it) it else "https://$it" }
        validation = when {
            form.server.isBlank() -> "Enter your server address."
            method != nav.login -> null
            !device && !api && form.username.isBlank() -> "Enter your username."
            !device && secret.isBlank() -> if (api) "Enter your API key." else "Enter your password."
            else -> null
        }
        if (validation != null) return
        if (method != nav.login) {
            c.clearError()
            nav.login = method
        } else if (device) c.loginOidc(server, theater = true)
        else c.login(server, if (api) "" else form.username.trim(), secret, api)
    }
    Row(Modifier.fillMaxSize().background(Brush.horizontalGradient(
        listOf(Color(0xFF302417), Color(0xFF141316), Color(0xFF111114)))).imePadding()
        .padding(horizontal = 72.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(64.dp, Alignment.CenterHorizontally)) {
        Column(Modifier.width(310.dp), verticalArrangement = Arrangement.spacedBy(15.dp)) {
            Symbol(Res.drawable.ic_library_music, null, Modifier.size(56.dp), TheaterGold)
            Text("Sparrow\nTheater", fontSize = 52.sp, lineHeight = 54.sp, fontWeight = FontWeight.Bold)
            Text(when {
                code != null -> "Use your phone or computer to finish signing in."
                c.busy -> "Connecting to your music server…"
                device -> "Enter your server address, then choose how to sign in."
                else -> form.server
            }, color = TheaterSecondary, fontSize = 17.sp, lineHeight = 24.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
        Column(Modifier.width(414.dp).verticalScroll(rememberScrollState())
            .padding(vertical = 26.dp).background(TheaterSurface, RoundedCornerShape(22.dp)).padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (c.busy) {
                if (code != null) {
                    TheaterTitle("Enter this code")
                    Text(c.deviceVerificationUrl.orEmpty(), color = TheaterSecondary)
                    Text(code, color = TheaterGold, fontSize = 38.sp, lineHeight = 46.sp, fontWeight = FontWeight.Bold)
                    Text("Waiting for approval…", color = TheaterSecondary)
                } else LinearProgressIndicator(Modifier.fillMaxWidth())
                TheaterButton("cancel", "Cancel", Modifier.fillMaxWidth(), click = c::cancelLogin)
            } else {
                TheaterTitle(when (nav.login) {
                    TheaterLogin.Device -> "Connect to Sparrow"
                    TheaterLogin.Password -> "Sign in with a password"
                    TheaterLogin.ApiKey -> "Sign in with an API key"
                })
                if (device) {
                    TheaterField("server", "Server address", form.server, { clearIssue(); form.server = it },
                        KeyboardType.Uri, initial = true)
                } else {
                    if (!api) TheaterField("username", "Username", form.username, { clearIssue(); form.username = it },
                        initial = true)
                    TheaterField("secret", if (api) "API key" else "Password", secret, { clearIssue(); secret = it },
                        KeyboardType.Password, ImeAction.Done, initial = api) { submit(nav.login) }
                }
                (validation ?: c.error)?.let {
                    Text(it, Modifier.testTag("theater-login-error"), color = Color(0xFFFFB1AA), fontSize = 15.sp)
                }
                if (device) {
                    TheaterButton("device", "Sign in with Authentik", Modifier.fillMaxWidth(), active = true) {
                        submit(TheaterLogin.Device)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TheaterButton("password", "Password", Modifier.weight(1f)) { submit(TheaterLogin.Password) }
                        TheaterButton("key", "API key", Modifier.weight(1f)) { submit(TheaterLogin.ApiKey) }
                    }
                } else {
                    TheaterButton("sign-in", "Sign in", Modifier.fillMaxWidth(), active = true) { submit(nav.login) }
                    TheaterButton("other", "Other sign-in options", Modifier.fillMaxWidth()) { nav.login = TheaterLogin.Device }
                }
            }
        }
    }
}

@Composable
internal fun TheaterSettings(nav: TheaterNavigation) {
    val c = nav.player
    val prefs = c.music.preferences
    Column(Modifier.widthIn(max = 670.dp).fillMaxWidth().padding(horizontal = TheaterGutter, vertical = 12.dp)
        .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        TheaterTitle("Account")
        Text(c.profile?.username.orEmpty(), fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        Text(c.savedConnection?.server.orEmpty(), color = TheaterSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (c.offline) TheaterButton("reconnect", "Reconnect", icon = Res.drawable.ic_wifi) { c.reconnect() }
        TheaterButton("romanized", "Romanized artist names: ${if (prefs.romanizedArtists) "On" else "Off"}",
            active = prefs.romanizedArtists) {
            c.music.configure(prefs.copy(romanizedArtists = !prefs.romanizedArtists))
        }
        TheaterButton("sign-out", "Sign out", icon = Res.drawable.ic_power_settings_new) { nav.confirmingSignOut = true }
        Text("Sparrow Theater · Experimental", color = TheaterSecondary, fontSize = 14.sp)
    }
}

@Composable
internal fun TheaterSignOut(nav: TheaterNavigation) {
    val c = nav.player
    val scope = rememberCoroutineScope()
    var issue by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically)) {
        TheaterTitle("Sign out of Sparrow?")
        Text("This stops playback and removes this account’s saved music from this device.", color = TheaterSecondary)
        if (issue) Text("Couldn't finish signing out. Try again.")
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            TheaterButton("cancel", "Cancel") { if (!nav.signingOut) nav.confirmingSignOut = false }
            TheaterButton("confirm", if (nav.signingOut) "Signing out…" else "Sign out") {
                if (!nav.signingOut) {
                    nav.signingOut = true
                    scope.launch {
                        try {
                            c.disconnect()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            issue = true
                        } finally {
                            nav.signingOut = false
                        }
                    }
                }
            }
        }
    }
}
