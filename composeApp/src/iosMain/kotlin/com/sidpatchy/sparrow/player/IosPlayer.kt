@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.sidpatchy.sparrow.player

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.window.ComposeUIViewController
import kotlinx.cinterop.ObjCAction
import okio.Path.Companion.toPath
import platform.Foundation.*
import platform.UIKit.*
import platform.darwin.NSObject

internal val mobileDataDirectory by lazy {
    (NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true)
            .first() as String)
        .toPath() / "Sparrow"
}
internal const val mobileDownloadsAvailable = true

private object IosStorage : AppleStorage("com.sidpatchy.sparrow.player")

internal actual fun reducedMotion() = UIAccessibilityIsReduceMotionEnabled()

internal actual val supportsNowPlayingLayouts =
    UIDevice.currentDevice.userInterfaceIdiom == UIUserInterfaceIdiomPad

private class BackGesture : NSObject() {
    var navigate: () -> Unit = {}

    @ObjCAction
    fun handle(sender: UIScreenEdgePanGestureRecognizer) {
        if (sender.state == UIGestureRecognizerStateEnded) navigate()
    }
}

private var activePlayer: PlayerController? = null
private var pendingMix: String? = null

fun playMix(key: String) {
    if (key !in setOf("default", "comfort", "release")) return
    val player = activePlayer
    if (player == null) pendingMix = key else player.launchMix(key)
}

fun playerViewController(tabBarMaterial: () -> UIVisualEffect): UIViewController {
    val player = ApplePlayer(IosStorage) { url ->
        NSURL.URLWithString(url)?.let {
            UIApplication.sharedApplication.openURL(it, emptyMap<Any?, Any>(), null)
        }
    }
    val c = player.controller
    val back = BackGesture()
    val gesture =
        UIScreenEdgePanGestureRecognizer(back, NSSelectorFromString("handle:")).apply {
            edges = UIRectEdgeLeft
            enabled = false
        }
    return ComposeUIViewController {
        val cover = player.session()
        DisposableEffect(c) {
            activePlayer = c
            pendingMix?.let { c.launchMix(it) }
            pendingMix = null
            onDispose {
                if (activePlayer === c) activePlayer = null
            }
        }
        CompositionLocalProvider(LocalIosDock provides { modifier, appearance, openTrackActions ->
            IosDock(c, modifier, appearance, cover, tabBarMaterial, openTrackActions)
        }) {
            MobileScreen(c, ios = true) { depth, action ->
                gesture.enabled = depth > 0 && !c.dialogOpen
                back.navigate = action
            }
        }
    }
        .also { it.view.addGestureRecognizer(gesture) }
}
