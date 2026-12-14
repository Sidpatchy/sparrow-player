@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    com.russhwolf.settings.ExperimentalSettingsImplementation::class,
)

package com.sidpatchy.sparrow.player

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.window.ComposeUIViewController
import com.russhwolf.settings.KeychainSettings
import com.sidpatchy.sparrow.opensubsonic.iosHttpClient
import kotlinx.cinterop.ObjCAction
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okio.Path.Companion.toPath
import platform.Foundation.*
import platform.Network.*
import platform.UIKit.*
import platform.darwin.NSObject
import platform.darwin.dispatch_get_main_queue

internal val mobileDataDirectory by lazy {
    (NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true)
            .first() as String)
        .toPath() / "Sparrow"
}

private object IosStorage : MobileStorage() {
    private val secrets = KeychainSettings("com.sidpatchy.sparrow.player")

    override suspend fun readCredential(connection: SavedConnection) =
        secrets.getStringOrNull(connection.credentialId)

    override suspend fun saveCredential(connection: SavedConnection, secret: String) =
        secrets.putString(connection.credentialId, secret)

    override suspend fun clearCredential(connection: SavedConnection) =
        secrets.remove(connection.credentialId)
}

internal actual fun reducedMotion() = UIAccessibilityIsReduceMotionEnabled()

internal actual val supportsNowPlayingLayouts =
    UIDevice.currentDevice.userInterfaceIdiom == UIUserInterfaceIdiomPad

private var metered = true

internal fun mobileNetworkMetered() = metered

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
    val scope = MainScope()
    val audio = IosAudio()
    val version = NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String ?: "0.1.0"
    val build = NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleVersion") as? String ?: "unknown"
    val c =
        PlayerController(scope, iosHttpClient(), audio, diagnosticsPlatform = "ios", diagnosticsBuild = "$version+$build") { url ->
                NSURL.URLWithString(url)?.let {
                    UIApplication.sharedApplication.openURL(it, emptyMap<Any?, Any>(), null)
                }
            }
            .apply { attachPersistence(PlayerSessionStore(IosStorage)) }
    val back = BackGesture()
    val gesture =
        UIScreenEdgePanGestureRecognizer(back, NSSelectorFromString("handle:")).apply {
            edges = UIRectEdgeLeft
            enabled = false
        }
    return ComposeUIViewController {
        DisposableEffect(c) {
            c.restoreLastSession()
            activePlayer = c
            pendingMix?.let { c.launchMix(it) }
            pendingMix = null
            val monitor = nw_path_monitor_create()
            var reachable = false
            nw_path_monitor_set_queue(monitor, dispatch_get_main_queue())
            nw_path_monitor_set_update_handler(monitor) { path ->
                val connected = nw_path_get_status(path) == nw_path_status_satisfied
                val restricted = !connected || nw_path_is_expensive(path) || nw_path_is_constrained(path)
                val policyChanged = c.music.preferences.unmeteredOnly && restricted != metered
                metered = restricted
                if (policyChanged || connected && !reachable) c.music.retry()
                reachable = connected
            }
            nw_path_monitor_start(monitor)
            val center = NSNotificationCenter.defaultCenter
            val background =
                center.addObserverForName(
                    UIApplicationDidEnterBackgroundNotification,
                    null,
                    NSOperationQueue.mainQueue,
                ) {
                    c.persistNow()
                }
            onDispose {
                if (activePlayer === c) activePlayer = null
                center.removeObserver(background)
                nw_path_monitor_cancel(monitor)
                scope.launch {
                    try {
                        c.shutdown()
                    } finally {
                        scope.cancel()
                    }
                }
            }
        }
        val cover = IosMediaSession(c)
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
