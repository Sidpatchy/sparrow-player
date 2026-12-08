package com.sidpatchy.sparrow.player

import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import com.sidpatchy.sparrow.opensubsonic.*
import java.awt.Desktop
import java.net.URI
import kotlinx.coroutines.*

fun main() = application {
    val scope = rememberCoroutineScope()
    val controller = remember {
        PlayerController(scope, desktopHttpClient(), NativeAudioEngine()) { url ->
            Desktop.getDesktop().browse(URI(url))
        }
    }
    val state = rememberWindowState(width = 1040.dp, height = 680.dp)
    var closing by remember { mutableStateOf(false) }
    Window(
        onCloseRequest = {
            if (!closing) {
                closing = true
                scope.launch {
                    try {
                        withTimeout(5000) { controller.shutdown() }
                    } finally {
                        exitApplication()
                    }
                }
            }
        },
        title = "Sparrow",
        state = state,
    ) {
        PlayerScreen(controller)
    }
}
