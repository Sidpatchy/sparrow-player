package com.sidpatchy.sparrow.player

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import com.sidpatchy.sparrow.opensubsonic.androidHttpClient
import io.github.vinceglb.filekit.FileKit
import io.github.vinceglb.filekit.dialogs.init
import kotlinx.coroutines.MainScope
import okio.Path.Companion.toPath

class SparrowApplication : Application() {
    internal val television by lazy {
        packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
            resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION
    }
    internal val audio by lazy { AndroidAudio(this) }
    internal val controller by lazy {
        val info = packageManager.getPackageInfo(packageName, 0)
        val build = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        PlayerController(MainScope(), androidHttpClient(), audio,
            diagnosticsPlatform = "android", diagnosticsBuild = "${info.versionName ?: "0.1.0"}+$build") { url ->
                startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            .apply {
                attachPersistence(PlayerSessionStore(AndroidStorage(this@SparrowApplication), theater = television))
                restoreLastSession()
            }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    internal companion object {
        lateinit var instance: SparrowApplication
            private set
    }
}

internal val mobileDataDirectory
    get() = SparrowApplication.instance.noBackupFilesDir.path.toPath()

internal val mobileDownloadsAvailable
    get() = !SparrowApplication.instance.television

internal fun mobileNetworkMetered() =
    SparrowApplication.instance
        .getSystemService(ConnectivityManager::class.java)
        .isActiveNetworkMetered

internal actual val supportsNowPlayingLayouts = false

internal actual fun reducedMotion() =
    Settings.Global.getFloat(
        SparrowApplication.instance.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    ) == 0f

class MainActivity : ComponentActivity() {
    private val controller
        get() = (application as SparrowApplication).controller

    override fun onCreate(savedInstanceState: Bundle?) {
        val television = (application as SparrowApplication).television
        if (television) setTheme(android.R.style.Theme_Material_NoActionBar_Fullscreen)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (
            savedInstanceState == null &&
                Build.VERSION.SDK_INT >= 37 &&
                checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) !=
                    PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_LOCAL_NETWORK), 1)
        }
        var navigate: () -> Unit = {}
        val back =
            object : OnBackPressedCallback(false) {
                override fun handleOnBackPressed() = navigate()
            }
        onBackPressedDispatcher.addCallback(this, back)
        // Launcher, media session and ordinary MAIN intents share one player.
        if (television) {
            setContent {
                CompositionLocalProvider(LocalSelectToEdit provides true) {
                    TheaterScreen(controller, onBackChanged = { action ->
                        back.isEnabled = action != null
                        navigate = action ?: {}
                    })
                }
            }
            return
        }
        FileKit.init(this)
        if (savedInstanceState == null) handleShortcut(intent)
        val shortcuts = getSystemService(ShortcutManager::class.java)
        if (shortcuts.dynamicShortcuts.isEmpty()) runCatching {
            shortcuts.dynamicShortcuts = listOf("default" to "Play music", "comfort" to "Comfort", "release" to "Let It Out")
                .map { (key, label) ->
                    ShortcutInfo.Builder(this, key).setShortLabel(label)
                        .setIcon(Icon.createWithResource(this, android.R.drawable.ic_media_play))
                        .setIntent(mixIntent(this, key)).build()
                }
        }
        setContent {
            MobileScreen(controller) { depth, action ->
                back.isEnabled = depth > 0
                navigate = action
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShortcut(intent)
    }

    private fun handleShortcut(intent: Intent) {
        if (intent.action == MIX_ACTION) {
            val key = intent.getStringExtra("mix") ?: return
            intent.removeExtra("mix")
            if (key in setOf("comfort", "release", "default")) controller.launchMix(key)
        }
    }

    override fun onStop() {
        controller.persistNow()
        super.onStop()
    }
}
