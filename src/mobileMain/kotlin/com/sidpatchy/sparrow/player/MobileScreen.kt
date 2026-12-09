package com.sidpatchy.sparrow.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

@Composable
internal fun MobileScreen(c: PlayerController, navigation: ((Int, () -> Unit) -> Unit)? = null) {
    Box(Modifier.fillMaxSize().background(Color(0xff111111)).safeDrawingPadding().imePadding()) {
        CompositionLocalProvider(LocalMobilePlayer provides true) {
            PlayerScreen(c, initialServer = "", onNavigationChanged = navigation)
        }
    }
}

@Composable
internal actual fun sheetBackdrop(shape: RoundedCornerShape): Modifier =
    Modifier.background(Color(0xff202020), shape)

@Composable internal actual fun BrowserPlaybackShortcut(controller: PlayerController) {}
