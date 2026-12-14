package com.sidpatchy.sparrow.player

import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import com.sidpatchy.sparrow.opensubsonic.browserHttpClient
import kotlin.js.JsString
import kotlin.js.toJsString
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.await
import kotlinx.serialization.json.Json
import org.w3c.dom.Element
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent

internal actual fun reducedMotion() = window.matchMedia("(prefers-reduced-motion: reduce)").matches

private val isIPadBrowser: Boolean by lazy {
    val navigator = window.navigator
    // iPadOS can request desktop sites and identify as a touch-capable Mac.
    "iPad" in navigator.userAgent || (navigator.platform == "MacIntel" && navigator.maxTouchPoints > 1)
}

private val isMobileBrowser: Boolean by lazy {
    isIPadBrowser || Regex("Android|iPhone|iPod|Mobile", RegexOption.IGNORE_CASE)
        .containsMatchIn(window.navigator.userAgent)
}

internal actual val supportsNowPlayingLayouts: Boolean
    get() = isIPadBrowser || !isMobileBrowser

@JsFun("() => globalThis.isSecureContext === true")
private external fun browserSecureContext(): Boolean

@JsFun("() => sparrowTextEntry.resizeViewport()") private external fun resizeViewport()

@JsFun("() => globalThis.sparrowStartupReady()") private external fun startupReady()

@JsFun("() => globalThis.sparrowRegisterOffline()") private external fun registerOffline()

@JsFun("(entries) => sparrowOffline.warm(JSON.parse(entries))")
private external fun warmOpeners(entries: String)

@Composable
internal actual fun BrowserPlaybackShortcut(controller: PlayerController) {
    DisposableEffect(controller) {
        val listener: (Event) -> Unit = { event ->
            if (event is KeyboardEvent) {
                if (event.key == "Tab") controller.keyboardNavigation = true
                val target = event.target as? Element
                val editing = target?.closest("input, textarea, [contenteditable=true]") != null
                if (
                    event.key == "Escape" &&
                        event.type == "keydown" &&
                        controller.expanded &&
                        !controller.shortcutBlocked &&
                        !controller.dialogOpen &&
                        !event.isComposing
                ) {
                    event.preventDefault()
                    event.stopPropagation()
                    controller.expanded = false
                }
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

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    resizeViewport()
    ComposeViewport(document.body!!) {
        val scope = rememberCoroutineScope()
        val controller = remember {
            val audio = BrowserAudioEngine()
            PlayerController(
                    scope,
                    browserHttpClient(),
                    audio,
                    window.location.origin,
                    browserSessionsAllowed = browserSecureContext(),
                    diagnosticsPlatform = "web",
                    diagnosticsBuild = "0.1.0+" + (document.querySelector("script[src*='sparrow-player.js']")
                        ?.getAttribute("src")?.substringAfter("build=", "")?.takeIf { it.isNotBlank() } ?: "development"),
                ) { url ->
                    window.open(url, "_blank")
                }
                .apply {
                    audio.onMediaEvent = debugLog::media
                    attachPersistence(PlayerSessionStore(BrowserPlayerStorage))
                }
        }
        DisposableEffect(controller) {
            controller.restoreLastSession()
            fun launchShortcut() {
                val key = window.location.hash.removePrefix("#mix=")
                if (key in setOf("default", "comfort", "release")) {
                    window.history.replaceState(null, "", window.location.href.substringBefore('#'))
                    controller.launchMix(key)
                }
            }
            launchShortcut()
            val listener: (Event) -> Unit = { launchShortcut() }
            window.addEventListener("hashchange", listener)
            onDispose { window.removeEventListener("hashchange", listener) }
        }
        LaunchedEffect(Unit) { startupReady() }
        LaunchedEffect(controller) {
            snapshotFlow {
                val music = controller.music
                val prefs = music.preferences
                if (!controller.personalMixes || controller.playing || !prefs.prepareMixes ||
                    prefs.cacheMiB <= 0 || prefs.upcomingMinutes <= 0) emptyMap()
                else controller.instantMixes.filterNot { it.key in controller.home.skipPreparation }
                    .sortedBy { it.key != controller.home.defaultKey }.take(3)
                    .mapNotNull { mix -> controller.orderedMixTracks(mix).firstOrNull() }
                    .mapNotNull { track -> music.cachedKey(track)?.let { it to track.duration } }.toMap()
            }.collect { warmOpeners(Json.encodeToString(it)) }
        }
        LaunchedEffect(controller.restoring) {
            if (!controller.restoring) registerOffline()
        }
        SystemMediaSession(controller)
        DisposableEffect(controller) {
            val persist: (Event) -> Unit = { controller.persistNow() }
            val hide: (Event) -> Unit = { controller.browserPageHidden() }
            val show: (Event) -> Unit = { controller.browserPageShown() }
            window.addEventListener("pagehide", hide)
            window.addEventListener("pageshow", show)
            document.addEventListener("visibilitychange", persist)
            onDispose {
                window.removeEventListener("pagehide", hide)
                window.removeEventListener("pageshow", show)
                document.removeEventListener("visibilitychange", persist)
                controller.browserPageHidden()
            }
        }
        val navigation = remember { BrowserNavigation() }
        DisposableEffect(navigation) {
            val listener: (org.w3c.dom.events.Event) -> Unit = { navigation.pop() }
            window.addEventListener("popstate", listener)
            onDispose { window.removeEventListener("popstate", listener) }
        }
        CompositionLocalProvider(
            LocalDebugLogCopy provides { text ->
                runCatching { window.navigator.clipboard.writeText(text).await() }.isSuccess
            },
        ) {
            PlayerScreen(controller, window.location.origin, navigation::update)
        }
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
