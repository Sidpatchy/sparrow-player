package com.sidpatchy.sparrow.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

@Composable
internal fun MobileScreen(
    c: PlayerController,
    ios: Boolean = false,
    navigation: ((Int, () -> Unit) -> Unit)? = null,
) {
    CompositionLocalProvider(
        LocalMobilePlayer provides true,
        LocalIosPlayer provides ios,
        LocalArtistIndexScrubbing provides true,
    ) {
        val frame = if (ios) Modifier else Modifier.background(Color(0xff111111)).safeDrawingPadding().imePadding()
        Box(Modifier.fillMaxSize().then(frame)) {
            PlayerScreen(c, initialServer = "", onNavigationChanged = navigation)
        }
    }
}

@Composable
internal actual fun sheetBackdrop(shape: RoundedCornerShape): Modifier =
    Modifier.background(Color(0xff202020), shape)

@Composable internal actual fun BrowserPlaybackShortcut(controller: PlayerController) {}
