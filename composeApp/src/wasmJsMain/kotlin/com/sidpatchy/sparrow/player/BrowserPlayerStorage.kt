@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package com.sidpatchy.sparrow.player

import kotlin.js.*
import kotlinx.browser.window
import kotlinx.coroutines.await

@JsName("sparrowOffline")
private external object BrowserCatalog {
    fun catalog(key: String): Promise<JsString?>

    fun saveCatalog(key: String, value: String): Promise<JsAny?>

    fun removeCatalog(key: String): Promise<JsAny?>

    fun lockCatalog(key: String): Promise<JsAny?>

    fun unlockCatalog(key: String)
}

internal object BrowserPlayerStorage : PlayerStorage {
    override suspend fun readCatalog(key: String): String? =
        BrowserCatalog.catalog(key).await()?.toString() ?: readShared(key)

    override suspend fun writeCatalog(key: String, value: String) {
        BrowserCatalog.saveCatalog(key, value).await()
        window.localStorage.removeItem(key(key))
    }

    override suspend fun removeCatalog(key: String) {
        BrowserCatalog.removeCatalog(key).await()
        remove(key)
    }

    override suspend fun lockCatalog(key: String) {
        BrowserCatalog.lockCatalog(key).await()
    }

    override fun unlockCatalog(key: String) = BrowserCatalog.unlockCatalog(key)

    override fun readShared(key: String) = window.localStorage.getItem(key(key))

    override fun writeShared(key: String, value: String) =
        window.localStorage.setItem(key(key), value)

    private fun key(key: String) = "sparrow.player.v1.$key"

    override fun read(key: String): String? =
        runCatching { window.sessionStorage.getItem(key(key)) }.getOrNull()
            ?: window.localStorage.getItem(key(key))

    override fun write(key: String, value: String) {
        // Reloads keep this tab's exact checkpoint; a newly opened browser can fall
        // back to the most recently saved session.
        val tabSaved = runCatching { window.sessionStorage.setItem(key(key), value) }.isSuccess
        val browserSaved = runCatching { window.localStorage.setItem(key(key), value) }
        if (!tabSaved) browserSaved.getOrThrow()
    }

    override fun remove(key: String) {
        runCatching { window.sessionStorage.removeItem(key(key)) }
        window.localStorage.removeItem(key(key))
    }
}
