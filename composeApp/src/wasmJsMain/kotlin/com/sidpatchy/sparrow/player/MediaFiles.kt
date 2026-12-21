@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.*
import kotlin.js.*
import kotlinx.coroutines.await

@JsName("sparrowOffline")
private external object BrowserFiles {
    fun available(): Boolean

    fun save(key: String, url: String, bearer: String, progress: ((Double, Double) -> Unit)?): Promise<JsNumber>

    fun abort(key: String)

    fun source(key: String): Promise<JsString?>

    fun exists(key: String): Promise<JsBoolean>

    fun remove(key: String): Promise<JsAny?>

    fun metered(): Boolean
}

internal actual object MediaFiles {
    actual fun available() = BrowserFiles.available()

    actual suspend fun discardPartial(key: String) {}

    actual suspend fun fetch(key: String, client: OpenSubsonicClient, url: String, progress: ((Long, Long?) -> Unit)?): Long {
        try {
            val size = BrowserFiles.save(
                    key,
                    url,
                    (client.credentials as? Credentials.Bearer)?.token.orEmpty(),
                    if (progress == null) null else { count, total ->
                        progress(count.toLong(), total.toLong().takeIf { it > 0 })
                    },
                )
                .await()
                .toDouble()
                .toLong()
            if (size < 0) throw TransferDeferred(-size * 1_000)
            return size
        } finally {
            BrowserFiles.abort(key)
        }
    }

    actual suspend fun source(key: String): String? = BrowserFiles.source(key).await()?.toString()

    actual suspend fun exists(key: String): Boolean = BrowserFiles.exists(key).await().toBoolean()

    actual suspend fun remove(key: String) {
        BrowserFiles.remove(key).await()
    }

    actual suspend fun metered() = BrowserFiles.metered()
}
