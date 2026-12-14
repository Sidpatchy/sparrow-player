package com.sidpatchy.sparrow.player

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val macDesktop = System.getProperty("os.name").startsWith("Mac")
internal val macApplicationSupport: Path
    get() = Path.of(
        System.getenv("HOME") ?: System.getProperty("user.home"),
        "Library", "Application Support", "Sparrow",
    )

// Windows inherits permissions from the user's profile instead of using POSIX modes.
internal fun Path.privatePermissions(mode: String): Array<FileAttribute<*>> =
    if ("posix" in fileSystem.supportedFileAttributeViews())
        arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(mode)))
    else emptyArray()

internal class DesktopPlayerStorage(
    private val directory: Path =
        if (macDesktop) macApplicationSupport.resolve("state") else Path.of(
            System.getenv("XDG_STATE_HOME")?.takeIf { it.isNotBlank() }
                ?: "${System.getProperty("user.home")}/.local/state",
            "sparrow-player",
        )
) : PlayerStorage {
    private fun file(key: String): Path {
        val name = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).toHexString()
        return directory.resolve("$name.json")
    }

    override fun read(key: String): String? =
        file(key).takeIf { Files.isRegularFile(it) }?.let { Files.readString(it) }

    override fun write(key: String, value: String) {
        Files.createDirectories(directory, *directory.privatePermissions("rwx------"))
        val temp =
            Files.createTempFile(
                directory,
                "state-",
                ".tmp",
                *directory.privatePermissions("rw-------"),
            )
        try {
            Files.writeString(temp, value)
            Files.move(
                temp,
                file(key),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    override fun remove(key: String) {
        Files.deleteIfExists(file(key))
    }

    private fun attributes(connection: SavedConnection) =
        listOf(
            "application",
            "sparrow-player",
            "server",
            connection.server,
            "username",
            connection.username,
            "kind",
            connection.credentialKind,
        )

    private suspend fun keyring(
        command: List<String>,
        connection: SavedConnection,
        secret: String? = null,
    ): String? = if (macDesktop) null else withContext(Dispatchers.IO) {
            runCatching {
                val process =
                    ProcessBuilder(listOf("secret-tool") + command + attributes(connection))
                        .redirectError(ProcessBuilder.Redirect.DISCARD)
                        .start()
                try {
                    process.outputStream.bufferedWriter().use { writer ->
                        if (secret != null) writer.write(secret)
                    }
                    if (!process.waitFor(10, TimeUnit.SECONDS) || process.exitValue() != 0) null
                    else
                        process.inputStream.bufferedReader().use {
                            it.readText().trimEnd('\r', '\n')
                        }
                } finally {
                    if (process.isAlive) process.destroyForcibly()
                }
            }
                .getOrNull()
        }

    override suspend fun readCredential(connection: SavedConnection): String? =
        if (macDesktop) withContext(Dispatchers.IO) {
            if (MacPlatform.available) MacPlatform.readCredential(macCredentialAccount(connection))?.decodeToString() else null
        } else keyring(listOf("lookup"), connection)?.takeIf { it.isNotEmpty() }

    override suspend fun saveCredential(connection: SavedConnection, secret: String) {
        if (macDesktop) withContext(Dispatchers.IO) {
            if (MacPlatform.available) MacPlatform.saveCredential(macCredentialAccount(connection), secret.encodeToByteArray())
        } else keyring(listOf("store", "--label=Sparrow sign-in"), connection, secret)
    }

    override suspend fun clearCredential(connection: SavedConnection) {
        if (macDesktop) withContext(Dispatchers.IO) {
            if (MacPlatform.available) MacPlatform.clearCredential(macCredentialAccount(connection))
        } else keyring(listOf("clear"), connection)
    }
}
