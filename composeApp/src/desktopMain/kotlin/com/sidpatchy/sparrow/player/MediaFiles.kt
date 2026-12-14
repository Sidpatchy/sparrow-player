package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.utils.io.*
import java.nio.file.*
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*

internal actual object MediaFiles {
    actual fun available() = true

    private val directory =
        if (macDesktop) macApplicationSupport.resolve("audio") else Path.of(
            System.getenv("XDG_DATA_HOME") ?: "${System.getProperty("user.home")}/.local/share",
            "sparrow-player",
            "audio",
        )

    private fun file(key: String) =
        directory.resolve(
            MessageDigest.getInstance("SHA-256").digest(key.encodeToByteArray()).toHexString()
        )

    actual suspend fun fetch(key: String, client: OpenSubsonicClient, url: String): Long =
        withContext(Dispatchers.IO) {
            Files.createDirectories(
                directory,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")),
            )
            val temp = Files.createTempFile(directory, "transfer-", ".part")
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
                            check(
                                response.status.isSuccess() &&
                                    response.contentType()?.contentType in setOf("audio", "application") &&
                                    response.contentType()?.contentSubtype !in setOf("json", "xml")
                            ) {
                                "Download failed"
                            }
                            val channel = response.bodyAsChannel()
                            val bytes = ByteArray(64 * 1024)
                            var count = 0L
                            Files.newOutputStream(temp).buffered().use { sink ->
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
                            Files.move(
                                temp,
                                file(key),
                                StandardCopyOption.ATOMIC_MOVE,
                                StandardCopyOption.REPLACE_EXISTING,
                            )
                            count
                        }
                }
            } finally {
                Files.deleteIfExists(temp)
            }
        }

    actual suspend fun source(key: String): String? =
        file(key).takeIf { Files.isRegularFile(it) }?.toString()

    actual suspend fun exists(key: String): Boolean = withContext(Dispatchers.IO) { Files.isRegularFile(file(key)) }

    actual suspend fun remove(key: String) {
        withContext(Dispatchers.IO) { Files.deleteIfExists(file(key)) }
    }

    actual suspend fun metered(): Boolean {
        if (macDesktop) return false
        return withContext(Dispatchers.IO) {
            runCatching {
                    val device =
                        Files.readAllLines(Path.of("/proc/net/route"))
                            .map { it.split('\t') }
                            .first { it.getOrNull(1) == "00000000" }
                            .first()
                    val p =
                        ProcessBuilder("nmcli", "-g", "GENERAL.METERED", "device", "show", device)
                            .apply { environment()["LC_ALL"] = "C" }
                            .start()
                    try {
                        p.waitFor(2, TimeUnit.SECONDS) &&
                            p.inputStream.bufferedReader().readText().trim().startsWith("yes")
                    } finally {
                        p.destroyForcibly()
                    }
                }
                .getOrDefault(false)
        }
    }
}
