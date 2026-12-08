package com.sidpatchy.sparrow.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.*
import com.sidpatchy.sparrow.opensubsonic.*
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import java.awt.Desktop
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.event.KeyEvent
import java.net.URI
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

@Composable internal actual fun BrowserLoginEnterHandler(enabled: Boolean, submit: () -> Unit) {}

@Composable internal actual fun BrowserPlaybackShortcut(controller: PlayerController) {}

internal actual fun reducedMotion() =
    java.awt.Toolkit.getDefaultToolkit().getDesktopProperty("gnome.Gtk/EnableAnimations") == false

fun main() = application {
    val scope = rememberCoroutineScope()
    val store = remember { PlayerSessionStore(DesktopPlayerStorage()) }
    val savedWindow = remember { store.window() ?: SavedWindow() }
    val controller = remember {
        PlayerController(scope, desktopHttpClient(), NativeAudioEngine()) { url ->
                Desktop.getDesktop().browse(URI(url))
            }
            .apply { attachPersistence(store) }
    }
    LaunchedEffect(controller) { controller.restoreLastSession() }
    val state =
        rememberWindowState(
            placement =
                runCatching { WindowPlacement.valueOf(savedWindow.placement) }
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
    LaunchedEffect(state) {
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
                    store.saveWindow(geometry())
                    controller.persistNow()
                    withTimeout(5000) { controller.shutdown() }
                } finally {
                    exitApplication()
                }
            }
        }
    }
    val systemTitleBar = controller.music.preferences.systemTitleBar
    key(systemTitleBar) {
        Window(
            onCloseRequest = closeWindow,
            title = "Sparrow",
            state = state,
            undecorated = !systemTitleBar,
        ) {
            DisposableEffect(window, controller) {
                val focus = KeyboardFocusManager.getCurrentKeyboardFocusManager()
                val dispatcher = KeyEventDispatcher { event ->
                    if (focus.focusedWindow != window) return@KeyEventDispatcher false
                    if (event.keyCode == KeyEvent.VK_TAB) controller.keyboardNavigation = true
                    val space =
                        event.keyCode == KeyEvent.VK_SPACE ||
                            event.id == KeyEvent.KEY_TYPED && event.keyChar == ' '
                    if (space && controller.playbackShortcutEnabled && event.modifiersEx == 0) {
                        if (event.id == KeyEvent.KEY_RELEASED) controller.togglePlayback()
                        true
                    } else false
                }
                focus.addKeyEventDispatcher(dispatcher)
                onDispose { focus.removeKeyEventDispatcher(dispatcher) }
            }
            Column(Modifier.fillMaxSize()) {
                if (!systemTitleBar) {
                    Row(
                        Modifier.fillMaxWidth().height(32.dp).background(Color(0xFF1B1B1B)),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WindowDraggableArea(Modifier.weight(1f).fillMaxHeight()) {
                            Box(
                                Modifier.fillMaxSize().padding(horizontal = 12.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text("Sparrow", color = TextPrimary, fontSize = 12.sp)
                            }
                        }
                        Control(
                            Res.drawable.ic_minimize,
                            "Minimize",
                            hitSize = 32.dp,
                            iconSize = 16.dp,
                        ) {
                            state.isMinimized = true
                        }
                        Control(
                            Res.drawable.ic_crop_square,
                            if (state.placement == WindowPlacement.Maximized) "Restore window"
                            else "Maximize",
                            hitSize = 32.dp,
                            iconSize = 16.dp,
                        ) {
                            state.placement =
                                if (state.placement == WindowPlacement.Maximized)
                                    WindowPlacement.Floating
                                else WindowPlacement.Maximized
                        }
                        Control(
                            Res.drawable.ic_close,
                            "Close window",
                            hitSize = 32.dp,
                            iconSize = 18.dp,
                            onClick = closeWindow,
                        )
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) { PlayerScreen(controller) }
            }
        }
    }
}
