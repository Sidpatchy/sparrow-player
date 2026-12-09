@file:OptIn(
    kotlin.js.ExperimentalWasmJsInterop::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class,
)

package com.sidpatchy.sparrow.player

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.HtmlElementView
import kotlinx.browser.document
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.w3c.dom.HTMLElement

internal actual class TextEntryFocus actual constructor() {
    internal var root: HTMLElement? = null

    actual fun requestFocus() {
        root?.querySelector("input, textarea")?.let { (it as HTMLElement).focus() }
    }
}

private fun Color.css(): String = "#" + (toArgb() and 0xffffff).toString(16).padStart(6, '0')

@JsFun(
    "(root, field, label, kind, multiline, placeholder, changed, focused, submit) => sparrowTextEntry.mountField(root, field, label, kind, multiline, placeholder, changed, focused, submit)"
)
private external fun mountField(
    root: HTMLElement,
    field: String,
    label: String,
    kind: String,
    multiline: Boolean,
    placeholder: String,
    changed: (String) -> Unit,
    focused: (Boolean) -> Unit,
    submit: (() -> Unit)?,
)

@JsFun(
    "(root, value, label, enabled, accent, outline, placeholder) => sparrowTextEntry.updateField(root, value, label, enabled, accent, outline, placeholder)"
)
private external fun updateField(
    root: HTMLElement,
    value: String,
    label: String,
    enabled: Boolean,
    accent: String,
    outline: String,
    placeholder: String,
)

@Composable
internal actual fun SparrowTextField(
    field: String,
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier,
    kind: TextEntryKind,
    enabled: Boolean,
    singleLine: Boolean,
    minLines: Int,
    maxLines: Int,
    placeholder: String,
    supportingText: String?,
    focus: TextEntryFocus?,
    onFocusChange: (Boolean) -> Unit,
    onSubmit: (() -> Unit)?,
) {
    val change by rememberUpdatedState(onValueChange)
    val changedFocus by rememberUpdatedState(onFocusChange)
    val submit by rememberUpdatedState(onSubmit)
    val bringIntoView = remember { BringIntoViewRequester() }
    val coroutine = rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    val accent = MaterialTheme.colorScheme.primary.css()
    val outline = MaterialTheme.colorScheme.outline.css()
    val viewport = LocalWindowInfo.current.containerSize
    val search = kind == TextEntryKind.Search
    val lines = if (singleLine) 1 else value.lines().size.coerceIn(minLines, maxLines)
    LaunchedEffect(viewport, focused) {
        if (focused) bringIntoView.bringIntoView()
    }
    Column(modifier.bringIntoViewRequester(bringIntoView)) {
        HtmlElementView(
            factory = {
                (document.createElement("div") as HTMLElement).also { root ->
                    mountField(
                        root,
                        field,
                        label,
                        kind.name,
                        !singleLine,
                        placeholder,
                        { change(it) },
                        {
                            focused = it
                            changedFocus(it)
                            if (it) coroutine.launch { bringIntoView.bringIntoView() }
                        },
                        if (onSubmit != null) ({ submit?.invoke() }) else null,
                    )
                    focus?.root = root
                }
            },
            modifier =
                Modifier.then(if (search) Modifier else Modifier.defaultMinSize(minWidth = 280.dp))
                    .fillMaxWidth()
                    .height(if (search) 32.dp else (64 + (lines - 1) * 22).dp),
            update = { updateField(it, value, label, enabled, accent, outline, placeholder) },
            onRelease = {
                if (focus?.root == it) focus.root = null
                changedFocus(false)
            },
        )
        supportingText?.let {
            Text(
                it,
                Modifier.padding(start = 16.dp, top = 4.dp, end = 16.dp),
                color = Muted,
                fontSize = 12.sp,
            )
        }
    }
}

@JsFun(
    "(root, server, user, api, changed, login, oidc, cancel) => sparrowTextEntry.mountLogin(root, server, user, api, changed, login, oidc, cancel)"
)
private external fun mountLogin(
    root: HTMLElement,
    server: String,
    user: String,
    api: Boolean,
    changed: (String) -> Unit,
    login: (String, String, String, String, Boolean) -> Unit,
    oidc: (String) -> Unit,
    cancel: () -> Unit,
)

@JsFun(
    "(root, required, busy, secure, accent, outline, message, deviceCode, deviceUrl) => root.sparrowLogin({ required, pending: busy, secure, accent, outline, message, deviceCode, deviceUrl })"
)
private external fun updateLogin(
    root: HTMLElement,
    required: Boolean,
    busy: Boolean,
    secure: Boolean,
    accent: String,
    outline: String,
    message: String,
    deviceCode: String,
    deviceUrl: String,
)

@JsFun("(root) => root.sparrowDispose?.()") private external fun releaseLogin(root: HTMLElement)

@Composable
internal actual fun Login(c: PlayerController, initialServer: String) {
    var server by remember { mutableStateOf(c.savedConnection?.server ?: initialServer) }
    var setupRequired by remember(server) { mutableStateOf(false) }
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
    val setup by rememberUpdatedState(setupRequired)
    val accent = MaterialTheme.colorScheme.primary.css()
    val outline = MaterialTheme.colorScheme.outline.css()
    HtmlElementView(
        factory = {
            (document.createElement("div") as HTMLElement).also {
                mountLogin(
                    it,
                    server,
                    c.savedConnection?.username.orEmpty(),
                    c.savedConnection?.credentialKind == "apiKey",
                    { server = it },
                    { url, user, password, code, api ->
                        if (setup) c.setupServer(url, code, user, password)
                        else c.login(url, user, password, api)
                    },
                    c::loginOidc,
                    c::cancelLogin,
                )
            }
        },
        modifier = Modifier.fillMaxSize(),
        update = {
            updateLogin(
                it,
                setupRequired,
                c.busy,
                c.browserSessionsAllowed,
                accent,
                outline,
                c.error.orEmpty(),
                c.deviceCode.orEmpty(),
                c.deviceVerificationUrl.orEmpty(),
            )
        },
        onRelease = ::releaseLogin,
    )
}
