package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.extensions.SonicListeningEvent
import com.sidpatchy.sparrow.extensions.SonicPlayedTrack
import com.sidpatchy.sparrow.extensions.RecentPlay
import com.sidpatchy.sparrow.opensubsonic.LyricsList
import com.sidpatchy.sparrow.opensubsonic.Track
import com.sidpatchy.sparrow.opensubsonic.Album
import com.sidpatchy.sparrow.opensubsonic.Playlist
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class SavedConnection(
    val server: String,
    val username: String,
    val credentialKind: String = "",
    val serverId: String = "",
    val localEndpoint: String = "",
    val remoteEndpoint: String = "",
    val localOverride: String = "",
    val remoteOverride: String = "",
    val tasteProfile: Boolean = false,
    val personalMixes: Boolean = false,
)

@Serializable
internal data class ScreenBookmark(
    val page: String = "Home",
    val artistId: String? = null,
    val albumId: String? = null,
    val playlistId: String? = null,
    val groupId: String? = null,
    val returnToPlayer: Boolean = false,
)

@Serializable
internal data class SavedNavigation(
    val tab: String = "Home",
    val screen: ScreenBookmark = ScreenBookmark(),
    val history: List<ScreenBookmark> = emptyList(),
    val search: String = "",
    val descending: Boolean = false,
    val expanded: Boolean = false,
    val queueTab: Int = 1,
    val remaining: Boolean = true,
)

@Serializable internal data class SavedQueue(val signature: Long, val tracks: List<Track>)

@Serializable
internal data class CachedLyrics(
    val lyrics: LyricsList,
    val savedAt: Long,
    val enhanced: Boolean = false,
    val selectedProvider: String? = null,
    val adjustmentMs: Long = 0,
) {
    fun fresh() = enhanced && Clock.System.now().toEpochMilliseconds() - savedAt in 0..<21_600_000L
}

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
    val queueEndAction: QueueEndAction? = null,
    val queueFinished: Boolean = false,
    val queueListening: List<SonicPlayedTrack> = emptyList(),
    val continuationStart: Int? = null,
    val continuationKind: QueueEndAction? = null,
    val playNextThrough: Int? = null,
    val station: RadioStation? = null,
    val stationId: String? = null,
    val stationRevision: Long? = null,
    val stationReasons: Map<String, String> = emptyMap(),
    val radioRefill: SavedRadioRefill? = null,
    val stationHeard: List<SonicPlayedTrack> = emptyList(),
    val collection: ListeningCollection? = null,
    val displacedId: String? = null,
    val shuffledQueue: Boolean = false,
)

@Serializable
internal data class DisplacedQueue(val id: String, val tracks: List<Track>, val state: SavedPlayback)

@Serializable
internal data class SavedRadioRefill(val observations: List<SonicPlayedTrack>, val count: Int)

@Serializable
internal data class SavedHome(
    val plays: List<RecentPlay> = emptyList(),
    val playContexts: Map<Long, String> = emptyMap(),
    val stations: List<RadioStation> = emptyList(),
    val savedStations: List<RadioStation> = emptyList(),
    val collections: List<CollectionResume> = emptyList(),
    val pinned: List<String> = listOf("comfort", "release"),
    val pinnedPlaylists: List<String> = emptyList(),
    val defaultKey: String = "personal",
    val playlists: List<Playlist> = emptyList(),
    val selections: Map<String, List<Album>> = emptyMap(),
    val albumAnchor: Album? = null,
    val selectionDay: Long = 0,
    val lastOpeners: Map<String, String> = emptyMap(),
    val skipPreparation: Set<String> = emptySet(),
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

    suspend fun removeCatalog(key: String) = remove(key)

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

internal class PlayerSessionStore(private val storage: PlayerStorage, private val theater: Boolean = false) {
    private val catalogLock = Mutex()
    private val browsingArtLock = Mutex()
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

    private fun homeKey(identity: SavedConnection) = key(identity, "home:${identity.serverId}")

    fun home(identity: SavedConnection): SavedHome = runCatching {
        storage.readShared(homeKey(identity))?.let { json.decodeFromString<SavedHome>(it) }
    }.getOrNull() ?: SavedHome()

    fun saveHome(identity: SavedConnection, home: SavedHome) {
        runCatching { storage.writeShared(homeKey(identity), json.encodeToString(home)) }
    }

    fun debugLog() = storage.read("debugLog")

    fun saveDebugLog(text: String) = storage.write("debugLog", text)

    private fun diagnosticKey(identity: SavedConnection, part: String) =
        key(identity, "diagnostics:${identity.serverId}:$part")

    fun diagnosticConsent(identity: SavedConnection): DiagnosticConsent = runCatching {
        storage.readShared(diagnosticKey(identity, "consent"))?.let { json.decodeFromString<DiagnosticConsent>(it) }
    }.getOrNull() ?: DiagnosticConsent()

    fun saveDiagnosticConsent(identity: SavedConnection, value: DiagnosticConsent): Boolean = runCatching {
        storage.writeShared(diagnosticKey(identity, "consent"), json.encodeToString(value))
    }.isSuccess

    fun diagnosticOutbox(identity: SavedConnection): DiagnosticOutbox =
        read(diagnosticKey(identity, "outbox")) ?: DiagnosticOutbox()

    fun saveDiagnosticOutbox(identity: SavedConnection, value: DiagnosticOutbox): Boolean =
        write(diagnosticKey(identity, "outbox"), value)

    // Browser pagehide cannot await an IndexedDB transaction or network acknowledgement.
    fun closingListen(owner: SavedConnection): SonicListeningEvent? =
        read(key(owner, "closingListen:${owner.serverId}"))

    fun saveClosingListen(owner: SavedConnection, event: SonicListeningEvent?) =
        write(key(owner, "closingListen:${owner.serverId}"), event)

    suspend fun editListening(
        owner: SavedConnection, additions: List<SonicListeningEvent> = emptyList(),
        acknowledged: Set<String> = emptySet(),
    ): List<SonicListeningEvent> = catalogLock.withLock {
        val key = key(owner, "listening:${owner.serverId}")
        storage.lockCatalog(key)
        try {
            val old = storage.readCatalog(key)?.let { json.decodeFromString<List<SonicListeningEvent>>(it) }.orEmpty()
            val next = (old + additions).distinctBy { it.eventId }.filterNot { it.eventId in acknowledged }.takeLast(256)
            if (old != next) {
                if (next.isEmpty()) storage.removeCatalog(key)
                else storage.writeCatalog(key, json.encodeToString(next))
            }
            next
        } finally {
            storage.unlockCatalog(key)
        }
    }

    fun preferences(): DevicePreferences =
        storage.readShared("preferences")?.let {
            runCatching { json.decodeFromString<DevicePreferences>(it) }.getOrNull()
        } ?: DevicePreferences()

    fun preferences(value: DevicePreferences) =
        storage.writeShared("preferences", json.encodeToString(value))

    fun pendingPreferences(identity: SavedConnection): Map<String, String> =
        storage.readShared(key(identity, "pendingPreferences"))?.let {
            runCatching { json.decodeFromString<Map<String, String>>(it) }.getOrNull()
        } ?: emptyMap()

    fun savePendingPreferences(identity: SavedConnection, values: Map<String, String>) =
        storage.writeShared(key(identity, "pendingPreferences"), json.encodeToString(values))

    fun hasSyncedPreferences(identity: SavedConnection): Boolean =
        storage.readShared(key(identity, "preferencesSynced")) == "true"

    fun markPreferencesSynced(identity: SavedConnection) =
        storage.writeShared(key(identity, "preferencesSynced"), "true")

    fun hasMigratedPreferences(): Boolean = storage.readShared("preferencesMigrated") == "true"

    fun markPreferencesMigrated() = storage.writeShared("preferencesMigrated", "true")

    suspend fun media(identity: SavedConnection): SavedMedia =
        storage.readCatalog(key(identity, "media"))?.let { json.decodeFromString<SavedMedia>(it) }
            ?: SavedMedia()

    suspend fun artwork(identity: SavedConnection, id: String): ByteArray? =
        storage.readCatalog(key(identity, "artwork:$id"))?.let { Base64.decode(it) }

    suspend fun saveArtwork(identity: SavedConnection, id: String, bytes: ByteArray) =
        storage.writeCatalog(key(identity, "artwork:$id"), Base64.encode(bytes))

    suspend fun removeArtwork(identity: SavedConnection, id: String) =
        storage.removeCatalog(key(identity, "artwork:$id"))

    suspend fun lyrics(identity: SavedConnection, id: String): CachedLyrics? =
        storage.readCatalog("${lyricsKey(identity)}:$id")?.let { json.decodeFromString<CachedLyrics>(it) }

    private fun lyricsKey(identity: SavedConnection) = key(identity, "lyrics:${identity.serverId}")

    private suspend fun editLyrics(
        identity: SavedConnection,
        edit: suspend (String, MutableMap<String, Int>) -> Unit,
    ) = withContext(Dispatchers.Default + NonCancellable) {
        catalogLock.withLock {
            val key = lyricsKey(identity)
            storage.lockCatalog(key)
            try {
                val index = storage.readCatalog(key)
                    ?.let { json.decodeFromString<Map<String, Int>>(it).toMutableMap() } ?: linkedMapOf()
                edit(key, index)
                if (index.isEmpty()) storage.removeCatalog(key)
                else storage.writeCatalog(key, json.encodeToString(index))
            } finally {
                storage.unlockCatalog(key)
            }
        }
    }

    suspend fun saveLyrics(
        identity: SavedConnection,
        id: String,
        cached: CachedLyrics,
        pinned: Set<String>,
        current: () -> Boolean,
    ) = editLyrics(identity) { key, index ->
        if (!current() || cached.lyrics.sparrowNoStore) return@editLyrics
        if (!cached.lyrics.hasLyricsOrInstrumental() && id in index &&
            lyrics(identity, id)?.lyrics?.hasLyricsOrInstrumental() == true) return@editLyrics
        val encoded = json.encodeToString(cached)
        val bytes = encoded.encodeToByteArray().size
        if (bytes > 1024 * 1024) return@editLyrics
        storage.writeCatalog("$key:$id", encoded)
        index.remove(id)
        index[id] = bytes
        var recentBytes = index.filterKeys { it !in pinned }.values.sumOf(Int::toLong)
        val iterator = index.iterator()
        while (recentBytes > 4L * 1024 * 1024 && iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key in pinned) continue
            storage.removeCatalog("$key:${entry.key}")
            recentBytes -= entry.value
            iterator.remove()
        }
    }

    @Serializable
    private data class ArtworkEntry(val etag: String, val bytes: Int, val validatedAt: Long = 0)

    internal data class CachedArtwork(val etag: String, val bytes: ByteArray, val validatedAt: Long)

    private suspend fun <T> browsingArtwork(
        identity: SavedConnection,
        edit: suspend (String, MutableMap<String, ArtworkEntry>) -> T,
    ): T = withContext(Dispatchers.Default + NonCancellable) {
        browsingArtLock.withLock {
            val indexKey = key(identity, "browsingArtwork:${identity.serverId}")
            storage.lockCatalog(indexKey)
            try {
                val index = storage.readCatalog(indexKey)
                    ?.let { json.decodeFromString<Map<String, ArtworkEntry>>(it).toMutableMap() }
                    ?: linkedMapOf()
                edit(indexKey, index)
            } finally {
                storage.unlockCatalog(indexKey)
            }
        }
    }

    suspend fun browsingArtwork(identity: SavedConnection, id: String, size: Int): CachedArtwork? =
        browsingArtwork(identity) { indexKey, index ->
            val entryKey = "$size:$id"
            val entry = index.remove(entryKey) ?: return@browsingArtwork null
            val bytes = storage.readCatalog("$indexKey:$entryKey")?.let { Base64.decode(it) }
            if (bytes == null) {
                storage.writeCatalog(indexKey, json.encodeToString(index))
                return@browsingArtwork null
            }
            index[entryKey] = entry
            storage.writeCatalog(indexKey, json.encodeToString(index))
            CachedArtwork(entry.etag, bytes, entry.validatedAt)
        }

    suspend fun saveBrowsingArtwork(
        identity: SavedConnection, id: String, size: Int, etag: String, bytes: ByteArray,
        budgetMiB: Int,
        current: () -> Boolean = { true },
    ) = browsingArtwork(identity) { indexKey, index ->
        if (!current()) return@browsingArtwork
        val encoded = Base64.encode(bytes)
        val budget = budgetMiB * 1024L * 1024
        if (encoded.length > budget || budget == 0L) return@browsingArtwork
        val entryKey = "$size:$id"
        if (index.remove(entryKey) != null) storage.removeCatalog("$indexKey:$entryKey")
        var total = index.values.sumOf { it.bytes.toLong() } + encoded.length
        val iterator = index.iterator()
        while (total > budget || index.size >= 4096) {
            val old = iterator.next()
            storage.removeCatalog("$indexKey:${old.key}")
            total -= old.value.bytes
            iterator.remove()
        }
        index[entryKey] = ArtworkEntry(etag, encoded.length, Clock.System.now().toEpochMilliseconds())
        storage.writeCatalog(indexKey, json.encodeToString(index))
        storage.writeCatalog("$indexKey:$entryKey", encoded)
    }

    suspend fun browsingArtworkUsage(identity: SavedConnection): Long =
        browsingArtwork(identity) { _, index -> index.values.sumOf { it.bytes.toLong() } }

    suspend fun trimBrowsingArtwork(identity: SavedConnection, budgetMiB: Int) =
        browsingArtwork(identity) { indexKey, index ->
            var total = index.values.sumOf { it.bytes.toLong() }
            val iterator = index.iterator()
            while (total > budgetMiB * 1024L * 1024) {
                val old = iterator.next()
                storage.removeCatalog("$indexKey:${old.key}")
                total -= old.value.bytes
                iterator.remove()
            }
            storage.writeCatalog(indexKey, json.encodeToString(index))
        }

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

    // The desktop interfaces share an account and queue but have different
    // destinations (e.g. the metadata editor has no TV equivalent).
    private fun navigationKey(connection: SavedConnection, offline: Boolean) =
        key(connection, when {
            theater && offline -> "theaterOfflineNavigation"
            theater -> "theaterNavigation"
            offline -> "offlineNavigation"
            else -> "navigation"
        })

    fun navigation(connection: SavedConnection, offline: Boolean = false): SavedNavigation? =
        read(navigationKey(connection, offline))

    fun queue(connection: SavedConnection): SavedQueue? = read(key(connection, "queue"))

    fun playback(connection: SavedConnection): SavedPlayback? = read(key(connection, "playback"))

    fun displaced(connection: SavedConnection): DisplacedQueue? =
        read(key(connection, "displaced:${connection.serverId}"))

    fun saveDisplaced(connection: SavedConnection, value: DisplacedQueue) =
        write(key(connection, "displaced:${connection.serverId}"), value)

    fun saveNavigation(
        connection: SavedConnection,
        navigation: SavedNavigation,
        offline: Boolean = false,
    ) = write(navigationKey(connection, offline), navigation)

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
        runCatching {
            editLyrics(connection) { key, index ->
                for (id in index.keys) storage.removeCatalog("$key:$id")
                index.clear()
            }
        }
        for (part in listOf("consent", "outbox")) runCatching { storage.remove(diagnosticKey(connection, part)) }
        runCatching { storage.remove(homeKey(connection)) }
        runCatching { storage.remove("connection") }
        for (part in listOf("navigation", "offlineNavigation", "theaterNavigation", "theaterOfflineNavigation",
                "queue", "playback", "displaced:${connection.serverId}", "pendingPreferences")) runCatching {
            storage.remove(key(connection, part))
        }
        lastQueue = null
        lastQueueOwner = null
    }
}
