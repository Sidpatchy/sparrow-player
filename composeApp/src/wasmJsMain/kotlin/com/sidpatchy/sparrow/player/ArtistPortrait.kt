@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package com.sidpatchy.sparrow.player

import kotlin.js.*
import kotlinx.coroutines.await

@JsName("sparrowOffline")
private external object PortraitPicker {
    fun pickPortrait(): Promise<JsString?>
}

internal actual suspend fun chooseArtistPortrait(): String? =
    PortraitPicker.pickPortrait().await()?.toString()
