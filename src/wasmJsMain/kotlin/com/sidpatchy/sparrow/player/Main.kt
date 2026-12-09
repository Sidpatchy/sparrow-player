package com.sidpatchy.sparrow.player

import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import com.sidpatchy.sparrow.opensubsonic.browserHttpClient
import kotlin.js.JsString
import kotlin.js.toJsString
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.Element
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent

internal actual fun reducedMotion() = window.matchMedia("(prefers-reduced-motion: reduce)").matches

@JsFun("() => globalThis.isSecureContext === true")
private external fun browserSecureContext(): Boolean

@Composable
internal actual fun BrowserPlaybackShortcut(controller: PlayerController) {
    DisposableEffect(controller) {
        val listener: (Event) -> Unit = { event ->
            if (event is KeyboardEvent) {
                if (event.key == "Tab") controller.keyboardNavigation = true
                val target = event.target as? Element
                val editing = target?.closest("input, textarea, [contenteditable=true]") != null
                if (
                    event.key == " " &&
                        !event.isComposing &&
                        !editing &&
                        controller.playbackShortcutEnabled &&
                        !event.ctrlKey &&
                        !event.altKey &&
                        !event.metaKey &&
                        !event.shiftKey
                ) {
                    event.preventDefault()
                    event.stopPropagation()
                    if (event.type == "keyup") controller.togglePlayback()
                }
            }
        }
        val pointer: (Event) -> Unit = { controller.keyboardNavigation = false }
        window.addEventListener("keydown", listener, true)
        window.addEventListener("keyup", listener, true)
        window.addEventListener("pointerdown", pointer, true)
        onDispose {
            window.removeEventListener("keydown", listener, true)
            window.removeEventListener("keyup", listener, true)
            window.removeEventListener("pointerdown", pointer, true)
        }
    }
}

@Composable
internal actual fun BrowserLoginEnterHandler(enabled: Boolean, submit: () -> Unit) {
    val latestSubmit by rememberUpdatedState(submit)
    DisposableEffect(enabled) {
        val listener: (Event) -> Unit = { event ->
            if (enabled && event is KeyboardEvent && event.key == "Enter" && !event.isComposing) {
                event.preventDefault()
                event.stopPropagation()
                latestSubmit()
            }
        }
        window.addEventListener("keydown", listener, true)
        onDispose { window.removeEventListener("keydown", listener, true) }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    ComposeViewport(document.body!!) {
        val scope = rememberCoroutineScope()
        val controller = remember {
            PlayerController(
                    scope,
                    browserHttpClient(),
                    BrowserAudioEngine(),
                    window.location.origin,
                    browserSessionsAllowed = browserSecureContext(),
                ) { url ->
                    window.open(url, "_blank")
                }
                .apply { attachPersistence(PlayerSessionStore(BrowserPlayerStorage)) }
        }
        LaunchedEffect(controller) { controller.restoreLastSession() }
        SystemMediaSession(controller)
        DisposableEffect(controller) {
            val persist: (Event) -> Unit = { controller.persistNow() }
            window.addEventListener("pagehide", persist)
            document.addEventListener("visibilitychange", persist)
            onDispose {
                window.removeEventListener("pagehide", persist)
                document.removeEventListener("visibilitychange", persist)
                controller.persistNow()
            }
        }
        val navigation = remember { BrowserNavigation() }
        DisposableEffect(navigation) {
            val listener: (org.w3c.dom.events.Event) -> Unit = { navigation.pop() }
            window.addEventListener("popstate", listener)
            onDispose { window.removeEventListener("popstate", listener) }
        }
        PlayerScreen(controller, window.location.origin, navigation::update)
    }
}

private class BrowserNavigation {
    private fun savedDepth(): Int? =
        (window.history.state as? JsString)
            ?.toString()
            ?.takeIf { it.startsWith("sparrow-depth:") }
            ?.substringAfter(':')
            ?.toIntOrNull()
            ?.coerceAtLeast(0)

    private var depth = savedDepth() ?: 0
    private var suppressPop = false
    private var back: () -> Unit = {}

    init {
        if (savedDepth() == null)
            window.history.replaceState("sparrow-depth:0".toJsString(), "", null)
    }

    fun update(next: Int, handler: () -> Unit) {
        back = handler
        if (next > depth)
            for (step in depth + 1..next) {
                window.history.pushState("sparrow-depth:$step".toJsString(), "", null)
            }
        else if (next < depth) {
            suppressPop = true
            window.history.go(next - depth)
        }
        depth = next
    }

    fun pop() {
        if (suppressPop) {
            suppressPop = false
            return
        }
        if (depth > 0) {
            depth--
            back()
        }
    }
}
