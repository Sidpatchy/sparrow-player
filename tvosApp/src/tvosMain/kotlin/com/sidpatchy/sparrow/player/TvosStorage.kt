@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.sidpatchy.sparrow.player

import okio.Path.Companion.toPath
import platform.Foundation.*
import platform.UIKit.UIAccessibilityIsReduceMotionEnabled

internal actual fun reducedMotion() = UIAccessibilityIsReduceMotionEnabled()
internal const val mobileDownloadsAvailable = false

// tvOS can purge files between launches. The catalog, covers and queue snapshot
// are replaceable from the server. Only small preferences and the connection
// belong in defaults; the credential itself always goes in the Keychain.
internal val mobileDataDirectory by lazy {
    val directory = NSSearchPathForDirectoriesInDomains(NSCachesDirectory, NSUserDomainMask, true)
    (directory.first() as String).toPath() / "Sparrow"
}

internal object TvosStorage : AppleStorage("com.sidpatchy.sparrow.player.theater") {
    private val defaults = NSUserDefaults.standardUserDefaults
    private fun persistent(key: String) = key == "connection" || key == "preferences"

    override fun read(key: String): String? =
        if (persistent(key)) defaults.stringForKey(key) else super.read(key)

    override fun write(key: String, value: String) {
        if (persistent(key)) defaults.setObject(value, forKey = key) else super.write(key, value)
    }

    override fun remove(key: String) {
        if (persistent(key)) defaults.removeObjectForKey(key) else super.remove(key)
    }
}
