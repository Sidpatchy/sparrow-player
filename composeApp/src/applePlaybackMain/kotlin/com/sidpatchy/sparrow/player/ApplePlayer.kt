@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.sidpatchy.sparrow.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import com.sidpatchy.sparrow.opensubsonic.appleHttpClient
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import platform.Foundation.*
import platform.Network.*
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIImage
import platform.darwin.dispatch_get_main_queue

private var metered = true

internal fun mobileNetworkMetered() = metered

/** Own a single player for the lifetime of an Apple root view controller. */
internal class ApplePlayer(storage: AppleStorage, private val theater: Boolean = false, openBrowser: (String) -> Unit) {
    private val scope = MainScope()
    private val version = NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String ?: "0.1.0"
    private val build = NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleVersion") as? String ?: "unknown"
    val controller = PlayerController(
        scope, appleHttpClient(), AppleAudio(),
        diagnosticsPlatform = if (theater) "tvos" else "ios",
        diagnosticsBuild = "$version+$build",
        openBrowser = openBrowser,
    ).apply { attachPersistence(PlayerSessionStore(storage, theater)) }

    @Composable
    fun session(): UIImage? {
        DisposableEffect(controller) {
            controller.restoreLastSession()
            val monitor = nw_path_monitor_create()
            var reachable = false
            nw_path_monitor_set_queue(monitor, dispatch_get_main_queue())
            nw_path_monitor_set_update_handler(monitor) { path ->
                val connected = nw_path_get_status(path) == nw_path_status_satisfied
                val restricted = !connected || nw_path_is_expensive(path) || nw_path_is_constrained(path)
                val policyChanged = controller.music.preferences.unmeteredOnly && restricted != metered
                metered = restricted
                if (policyChanged || connected && !reachable) controller.music.retry()
                reachable = connected
            }
            nw_path_monitor_start(monitor)
            val center = NSNotificationCenter.defaultCenter
            val background = center.addObserverForName(
                UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue,
            ) { controller.persistNow() }
            onDispose {
                center.removeObserver(background)
                nw_path_monitor_cancel(monitor)
                scope.launch {
                    try {
                        controller.shutdown()
                    } finally {
                        scope.cancel()
                    }
                }
            }
        }
        return AppleMediaSession(controller, restartOnPrevious = !theater)
    }
}
