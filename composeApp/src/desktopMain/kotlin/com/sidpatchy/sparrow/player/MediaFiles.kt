package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import java.nio.file.*
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okio.Path.Companion.toOkioPath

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

    actual suspend fun fetch(key: String, client: OpenSubsonicClient, url: String, progress: ((Long, Long?) -> Unit)?): Long =
        withContext(Dispatchers.IO) {
            Files.createDirectories(directory, *directory.privatePermissions("rwx------"))
            fetchAudio(file(key).toOkioPath(), client, url, progress)
        }

    actual suspend fun discardPartial(key: String) =
        withContext(Dispatchers.IO) { discardPartialAudio(file(key).toOkioPath()) }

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
