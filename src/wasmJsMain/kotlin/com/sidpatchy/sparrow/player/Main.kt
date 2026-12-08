package com.sidpatchy.sparrow.player

import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import com.sidpatchy.sparrow.opensubsonic.browserHttpClient
import kotlinx.browser.document
import kotlinx.browser.window

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    ComposeViewport(document.body!!) {
        val scope = rememberCoroutineScope()
        val controller = remember {
            PlayerController(scope, browserHttpClient(), BrowserAudioEngine()) { url ->
                window.open(url, "_blank")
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
    private var depth = 0
    private var suppressPop = false
    private var back: () -> Unit = {}

    fun update(next: Int, handler: () -> Unit) {
        back = handler
        if (next > depth) repeat(next - depth) { window.history.pushState(null, "", null) }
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
