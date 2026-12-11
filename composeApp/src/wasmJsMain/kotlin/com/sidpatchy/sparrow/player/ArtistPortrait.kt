@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package com.sidpatchy.sparrow.player

import kotlin.js.*
import kotlin.io.encoding.Base64
import kotlinx.coroutines.await

@JsName("sparrowOffline")
private external object ArtworkPicker {
    fun pickArtwork(maxBytes: Int): Promise<JsString?>
}

internal actual suspend fun chooseMetadataImage(): ByteArray? =
    ArtworkPicker.pickArtwork(MetadataImageLimit).await()?.toString()?.let { Base64.decode(it) }
