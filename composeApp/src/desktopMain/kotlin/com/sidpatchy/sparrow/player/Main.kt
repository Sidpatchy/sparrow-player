package com.sidpatchy.sparrow.player

import androidx.compose.runtime.*
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import com.sidpatchy.sparrow.opensubsonic.*
import com.sidpatchy.sparrow.sparrow_player.generated.resources.Res
import com.sidpatchy.sparrow.sparrow_player.generated.resources.sparrow_icon
import java.awt.Desktop
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.Taskbar
import java.awt.event.KeyEvent
import java.net.URI
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import org.jetbrains.compose.resources.painterResource

@Composable internal actual fun BrowserPlaybackShortcut(controller: PlayerController) {}

internal actual val supportsNowPlayingLayouts = true

internal actual fun reducedMotion() =
    if (macDesktop) MacPlatform.available && MacPlatform.reduceMotion()
    else java.awt.Toolkit.getDefaultToolkit().getDesktopProperty("gnome.Gtk/EnableAnimations") == false

internal fun PlayerController.handleDesktopKey(event: KeyEvent): Boolean {
    // Opening Now Playing from Search can leave focus outside the player viewport.
    if (event.keyCode == KeyEvent.VK_ESCAPE && event.id == KeyEvent.KEY_PRESSED)
        return collapsePlayerOnEscape()
    if (event.keyCode == KeyEvent.VK_TAB) keyboardNavigation = true
    val space = event.keyCode == KeyEvent.VK_SPACE || event.id == KeyEvent.KEY_TYPED && event.keyChar == ' '
    if (!space || !playbackShortcutEnabled || event.modifiersEx != 0) return false
    if (event.id == KeyEvent.KEY_RELEASED) togglePlayback()
    return true
}

fun main(args: Array<String>) = application {
    val theater = "--theater" in args
    val scope = rememberCoroutineScope()
    val store = remember { PlayerSessionStore(DesktopPlayerStorage(), theater) }
    val savedWindow = remember { store.window() ?: SavedWindow() }
    val controller = remember {
        PlayerController(scope, desktopHttpClient(), NativeAudioEngine()) { url ->
                Desktop.getDesktop().browse(URI(url))
            }
            .apply { attachPersistence(store) }
    }
    LaunchedEffect(controller) {
        controller.restoreLastSession()
        args.firstOrNull { it.startsWith("--mix=") }?.let { controller.launchMix(it.substringAfter('=')) }
    }
    if (macDesktop) {
        MacMediaSession(controller)
        DisposableEffect(controller) {
            val dock = runCatching { Taskbar.getTaskbar() }.getOrNull()
                ?.takeIf { it.isSupported(Taskbar.Feature.MENU) }
            if (dock != null) {
                dock.menu = PopupMenu().apply {
                    for ((label, key) in listOf("Play music" to "default", "Comfort" to "comfort", "Let It Out" to "release")) {
                        add(MenuItem(label).apply {
                            addActionListener { controller.launchMix(key) }
                        })
                    }
                }
            }
            onDispose { dock?.menu = null }
        }
    } else SystemMediaSession(controller)
    val state =
        rememberWindowState(
            placement =
                if (theater) WindowPlacement.Fullscreen
                else runCatching { WindowPlacement.valueOf(savedWindow.placement) }
                    .getOrDefault(WindowPlacement.Floating),
            position =
                if (savedWindow.x != null && savedWindow.y != null)
                    WindowPosition.Absolute(savedWindow.x.dp, savedWindow.y.dp)
                else WindowPosition.PlatformDefault,
            size =
                DpSize(
                    savedWindow.width.coerceAtLeast(280f).dp,
                    savedWindow.height.coerceAtLeast(100f).dp,
                ),
        )
    fun geometry(): SavedWindow {
        val position = state.position as? WindowPosition.Absolute
        return SavedWindow(
            state.size.width.value,
            state.size.height.value,
            position?.x?.value,
            position?.y?.value,
            state.placement.name,
        )
    }
    if (!theater) LaunchedEffect(state) {
        snapshotFlow { geometry() }
            .collectLatest {
                delay(150)
                store.saveWindow(it)
            }
    }
    var closing by remember { mutableStateOf(false) }
    val closeWindow: () -> Unit = {
        if (!closing) {
            closing = true
            scope.launch {
                try {
                    if (!theater) store.saveWindow(geometry())
                    controller.persistNow()
                    withTimeout(5000) { controller.shutdown() }
                } finally {
                    exitApplication()
                }
            }
        }
    }
    val systemTitleBar = !theater && controller.music.preferences.systemTitleBar
    key(systemTitleBar) {
        Window(
            onCloseRequest = closeWindow,
            title = if (theater) "Sparrow Theater" else "Sparrow",
            icon = if (macDesktop) null else painterResource(Res.drawable.sparrow_icon),
            state = state,
            undecorated = !systemTitleBar,
        ) {
            if (theater) {
                TheaterScreen(controller, exit = closeWindow)
                return@Window
            }
            if (macDesktop && systemTitleBar) LaunchedEffect(window) {
                // Show the window background through the native bar, keeping its controls and inset.
                window.background = java.awt.Color.BLACK
                window.rootPane.putClientProperty("apple.awt.transparentTitleBar", true)
            }
            DisposableEffect(window, controller) {
                val focus = KeyboardFocusManager.getCurrentKeyboardFocusManager()
                val dispatcher = KeyEventDispatcher { event ->
                    focus.focusedWindow == window && controller.handleDesktopKey(event)
                }
                focus.addKeyEventDispatcher(dispatcher)
                onDispose { focus.removeKeyEventDispatcher(dispatcher) }
            }
            PlayerScreen(controller)
        }
    }
}
