package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.Track
import kotlin.random.Random
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class SavedConnection(
    val server: String,
    val username: String,
    val credentialKind: String = "",
)

@Serializable
internal data class ScreenBookmark(
    val page: String = "Home",
    val artistId: String? = null,
    val albumId: String? = null,
    val playlistId: String? = null,
    val groupId: String? = null,
    val albumCount: Int = 0,
    val returnToPlayer: Boolean = false,
)

@Serializable internal data class SavedScroll(val index: Int = 0, val offset: Int = 0)

@Serializable
internal data class SavedNavigation(
    val tab: String = "Home",
    val screen: ScreenBookmark = ScreenBookmark(),
    val history: List<ScreenBookmark> = emptyList(),
    val search: String = "",
    val descending: Boolean = false,
    val expanded: Boolean = false,
    val queueTab: Int = 1,
    val sideQueueVisible: Boolean = true,
    val remaining: Boolean = true,
    val scrolls: Map<String, SavedScroll> = emptyMap(),
)

@Serializable internal data class SavedQueue(val signature: Long, val tracks: List<Track>)

@Serializable
internal data class SavedPlayback(
    val queueSignature: Long = 0,
    val index: Int = 0,
    val position: Long = 0,
    val playing: Boolean = false,
    val volume: Int = 80,
    val shuffle: Boolean = false,
    val repeat: Int = 0,
    val listenedMs: Long = 0,
    val submitted: Boolean = false,
    val playStarted: Long = 0,
    val sleepDeadline: Long = 0,
    val sleepBoundary: String = "",
)

@Serializable
internal data class SavedWindow(
    val width: Float = 1040f,
    val height: Float = 680f,
    val x: Float? = null,
    val y: Float? = null,
    val placement: String = "Floating",
)

/** Non-secret state and platform credential storage are deliberately separate. */
internal interface PlayerStorage {
    suspend fun readCatalog(key: String): String? = readShared(key)

    suspend fun writeCatalog(key: String, value: String) = writeShared(key, value)

    suspend fun lockCatalog(key: String) {}

    fun unlockCatalog(key: String) {}

    fun readShared(key: String): String? = read(key)

    fun writeShared(key: String, value: String) = write(key, value)

    fun read(key: String): String?

    fun write(key: String, value: String)

    fun remove(key: String)

    suspend fun readCredential(connection: SavedConnection): String? = null

    suspend fun saveCredential(connection: SavedConnection, secret: String) {}

    suspend fun clearCredential(connection: SavedConnection) {}
}

internal class PlayerSessionStore(private val storage: PlayerStorage) {
    private val catalogLock = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private var lastQueue: List<Track>? = null
    private var lastQueueOwner: String? = null
    private var signature = 0L

    private fun key(connection: SavedConnection, part: String) =
        "${connection.server}\u001f${connection.username}\u001f$part"

    private inline fun <reified T> read(key: String): T? = runCatching {
        storage.read(key)?.let { json.decodeFromString<T>(it) }
    }
        .getOrNull()

    private inline fun <reified T> write(key: String, value: T): Boolean = runCatching {
        storage.write(key, json.encodeToString(value))
    }
        .isSuccess

    fun connection(): SavedConnection? = read("connection")

    fun preferences(): DevicePreferences =
        storage.readShared("preferences")?.let {
            runCatching { json.decodeFromString<DevicePreferences>(it) }.getOrNull()
        } ?: DevicePreferences()

    fun preferences(value: DevicePreferences) =
        storage.writeShared("preferences", json.encodeToString(value))

    suspend fun media(identity: SavedConnection): SavedMedia =
        storage.readCatalog(key(identity, "media"))?.let { json.decodeFromString<SavedMedia>(it) }
            ?: SavedMedia()

    suspend fun editMedia(
        identity: SavedConnection,
        change: (SavedMedia) -> SavedMedia,
    ): SavedMedia = catalogLock.withLock {
        val key = key(identity, "media")
        storage.lockCatalog(key)
        try {
            val old = media(identity)
            val value = change(old)
            if (value != old) storage.writeCatalog(key, json.encodeToString(value))
            value
        } finally {
            storage.unlockCatalog(key)
        }
    }

    fun rememberConnection(connection: SavedConnection) = write("connection", connection)

    suspend fun credential(connection: SavedConnection): String? =
        storage.readCredential(connection)

    suspend fun rememberCredential(connection: SavedConnection, secret: String) =
        storage.saveCredential(connection, secret)

    fun navigation(connection: SavedConnection): SavedNavigation? =
        read(key(connection, "navigation"))

    fun queue(connection: SavedConnection): SavedQueue? = read(key(connection, "queue"))

    fun playback(connection: SavedConnection): SavedPlayback? = read(key(connection, "playback"))

    fun saveNavigation(connection: SavedConnection, navigation: SavedNavigation) =
        write(key(connection, "navigation"), navigation)

    fun savePlayback(connection: SavedConnection, tracks: List<Track>, playback: SavedPlayback) {
        val owner = key(connection, "queue")
        if (lastQueueOwner != owner || lastQueue !== tracks) {
            val nextSignature = Random.nextLong()
            // Persist the ordered queue separately so the frequent position checkpoint is small.
            if (!write(owner, SavedQueue(nextSignature, tracks))) return
            signature = nextSignature
            lastQueueOwner = owner
            lastQueue = tracks
        }
        write(key(connection, "playback"), playback.copy(queueSignature = signature))
    }

    fun window(): SavedWindow? = read("window")

    fun saveWindow(window: SavedWindow) = write("window", window)

    suspend fun forget(connection: SavedConnection) {
        storage.clearCredential(connection)
        runCatching { storage.remove("connection") }
        for (part in listOf("navigation", "queue", "playback")) runCatching {
            storage.remove(key(connection, part))
        }
        lastQueue = null
        lastQueueOwner = null
    }
}
