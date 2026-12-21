package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem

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

    actual suspend fun fetch(key: String, client: OpenSubsonicClient, url: String, progress: ((Long, Long?) -> Unit)?): Long =
        withContext(Dispatchers.IO) {
            fs.createDirectories(directory)
            fetchAudio(directory / fileName(key), client, url, progress)
        }

    actual suspend fun discardPartial(key: String) =
        withContext(Dispatchers.IO) { discardPartialAudio(directory / fileName(key)) }

    actual suspend fun source(key: String): String? =
        (directory / fileName(key)).takeIf(fs::exists)?.toString()

    actual suspend fun exists(key: String): Boolean = withContext(Dispatchers.IO) {
        fs.exists(directory / fileName(key))
    }

    actual suspend fun remove(key: String) = fs.delete(directory / fileName(key))

    actual suspend fun metered(): Boolean = mobileNetworkMetered()
}
