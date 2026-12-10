@file:OptIn(
    kotlin.js.ExperimentalWasmJsInterop::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class,
)

package com.sidpatchy.sparrow.player

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.focusable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalFocusManager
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
        root?.let(::focusField)
    }
}

private val LocalTextEntryLayer = compositionLocalOf { 0 }
private var activeTextEntryLayer by mutableIntStateOf(0)

@JsFun("() => sparrowTextEntry.openLayer()") private external fun openLayer(): Int
@JsFun("(layer) => sparrowTextEntry.closeLayer(layer)") private external fun closeLayer(layer: Int): Int
@JsFun("(root) => sparrowTextEntry.focusField(root)") private external fun focusField(root: HTMLElement)
@JsFun("(root) => sparrowTextEntry.focusCanvas(root)") private external fun focusCanvas(root: HTMLElement)

@Composable
internal actual fun TextEntryModal(content: @Composable () -> Unit) {
    // Register before composing the dialog's independent focus/layout tree.
    var layer by remember { mutableStateOf<Int?>(null) }
    DisposableEffect(Unit) {
        val opened = openLayer()
        layer = opened
        activeTextEntryLayer = opened
        onDispose { activeTextEntryLayer = closeLayer(opened) }
    }
    layer?.let { CompositionLocalProvider(LocalTextEntryLayer provides it, content = content) }
}

private fun Color.css(): String = "#" + (toArgb() and 0xffffff).toString(16).padStart(6, '0')

@JsFun(
    "(root, field, label, kind, multiline, placeholder, changed, focused, submit, tab, layer) => sparrowTextEntry.mountField(root, field, label, kind, multiline, placeholder, changed, focused, submit, tab, layer)"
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
    tab: (Boolean) -> Boolean,
    layer: Int,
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
    val requester = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    val layer = LocalTextEntryLayer.current
    val active = activeTextEntryLayer == layer
    val coroutine = rememberCoroutineScope()
    var element by remember { mutableStateOf<HTMLElement?>(null) }
    var composeFocused by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val accent = MaterialTheme.colorScheme.primary.css()
    val outline = MaterialTheme.colorScheme.outline.css()
    val viewport = LocalWindowInfo.current.containerSize
    val search = kind == TextEntryKind.Search
    val lines = if (singleLine) 1 else value.lines().size.coerceIn(minLines, maxLines)
    LaunchedEffect(viewport, focused) {
        if (focused) bringIntoView.bringIntoView()
    }
    LaunchedEffect(composeFocused, element) {
        if (composeFocused) {
            bringIntoView.bringIntoView()
            element?.let(::focusField)
        }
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
                            if (it) {
                                requester.requestFocus()
                                coroutine.launch { bringIntoView.bringIntoView() }
                            }
                        },
                        if (onSubmit != null) ({ submit?.invoke() }) else null,
                        { reverse -> manager.moveFocus(if (reverse) FocusDirection.Previous else FocusDirection.Next) },
                        layer,
                    )
                    element = root
                    focus?.root = root
                }
            },
            modifier =
                Modifier.then(if (search) Modifier else Modifier.defaultMinSize(minWidth = 280.dp))
                    .fillMaxWidth()
                    .height(if (search) 32.dp else (64 + (lines - 1) * 22).dp)
                    .focusRequester(requester)
                    .onFocusChanged { composeFocused = it.isFocused }
                    .focusable(enabled && active),
            update = { updateField(it, value, label, enabled, accent, outline, placeholder) },
            onRelease = {
                focusCanvas(it)
                if (focus?.root == it) focus.root = null
                element = null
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
