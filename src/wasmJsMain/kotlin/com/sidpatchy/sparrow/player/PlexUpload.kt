@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.extensions.PlexImportStatus
import com.sidpatchy.sparrow.extensions.SparrowClient
import com.sidpatchy.sparrow.opensubsonic.Credentials
import kotlin.js.*
import kotlinx.coroutines.await

@JsName("sparrowOffline")
private external object PlexPicker {
    fun uploadPlex(url: String, bearer: String): Promise<JsString?>
}

internal actual suspend fun uploadLocalPlexSnapshot(
    api: SparrowClient,
    source: String,
): PlexImportStatus? =
    PlexPicker.uploadPlex(
            api.plexUploadUrl(source),
            (api.subsonic.credentials as? Credentials.Bearer)?.token.orEmpty(),
        )
        .await()
        ?.toString()
        ?.let(api::decodePlexUpload)
