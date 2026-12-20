package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.utils.io.*
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.buffer
import okio.use

private val fs = FileSystem.SYSTEM

private fun fileName(key: String) = key.encodeUtf8().sha256().hex()

internal val SavedConnection.credentialId: String
    get() = fileName("$server\u001f$username\u001f$credentialKind")

internal abstract class MobileStorage : PlayerStorage {
    private val directory
        get() = mobileDataDirectory / "state"

    override fun read(key: String): String? {
        val file = directory / fileName(key)
        return if (fs.exists(file)) fs.read(file) { readUtf8() } else null
    }

    override fun write(key: String, value: String) {
        fs.createDirectories(directory)
        val temp = directory / "${Uuid.random()}.tmp"
        try {
            fs.write(temp) { writeUtf8(value) }
            fs.atomicMove(temp, directory / fileName(key))
        } finally {
            fs.delete(temp)
        }
    }

    override fun remove(key: String) = fs.delete(directory / fileName(key))
}

internal actual object MediaFiles {
    actual fun available() = mobileDownloadsAvailable

    private val directory
        get() = mobileDataDirectory / "audio"

    actual suspend fun fetch(key: String, client: OpenSubsonicClient, url: String): Long =
        withContext(Dispatchers.IO) {
            fs.createDirectories(directory)
            val temp = directory / "${Uuid.random()}.part"
            try {
                withTransferProgress { progress ->
                    client.http
                        .prepareGet(url) {
                            with(client) { authenticate() }
                            timeout { requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS }
                        }
                        .execute { response ->
                            progress()
                            if (response.status.value == 429)
                                throw TransferDeferred(retryAfterMs(response.headers[HttpHeaders.RetryAfter]))
                            val type = response.contentType()
                            check(
                                response.status.isSuccess() &&
                                    type?.contentType in setOf("audio", "application") &&
                                    type?.contentSubtype !in setOf("json", "xml")
                            ) {
                                "Download failed"
                            }
                            val channel = response.bodyAsChannel()
                            val bytes = ByteArray(64 * 1024)
                            var count = 0L
                            fs.sink(temp).buffer().use { sink ->
                                while (true) {
                                    val n = channel.readAvailable(bytes)
                                    if (n < 0) break
                                    if (n > 0) progress()
                                    sink.write(bytes, 0, n)
                                    count += n
                                }
                            }
                            check(count > 0 && (response.contentLength() ?: count) == count)
                            currentCoroutineContext().ensureActive()
                            fs.atomicMove(temp, directory / fileName(key))
                            count
                        }
                }
            } finally {
                fs.delete(temp)
            }
        }

    actual suspend fun source(key: String): String? =
        (directory / fileName(key)).takeIf(fs::exists)?.toString()

    actual suspend fun exists(key: String): Boolean = withContext(Dispatchers.IO) {
        fs.exists(directory / fileName(key))
    }

    actual suspend fun remove(key: String) = fs.delete(directory / fileName(key))

    actual suspend fun metered(): Boolean = mobileNetworkMetered()
}
