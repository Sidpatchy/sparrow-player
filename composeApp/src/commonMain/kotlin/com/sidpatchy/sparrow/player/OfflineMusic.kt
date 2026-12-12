package com.sidpatchy.sparrow.player

import androidx.compose.runtime.*
import com.sidpatchy.sparrow.extensions.SparrowClient
import com.sidpatchy.sparrow.opensubsonic.*
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.random.Random
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable

@Serializable
internal data class DownloadQuality(val format: String = "opus", val kbps: Int = 128) {
    val streamFormat get() = if (format == "original") "raw" else format
    val streamBitrate get() = if (format == "original") 0 else kbps

    val label
        get() = if (format == "original") "Original" else "${format.uppercase()} · $kbps kbps"

    fun estimate(track: Track): Long =
        if (format == "original") track.size ?: (track.duration * (track.bitRate ?: 900) * 125L)
        else track.duration * kbps * 125L
}

@Serializable
internal enum class NowPlayingLayout(val label: String) {
    Artwork("Large artwork"),
    CompactQueue("Compact player + queue"),
    ArtworkAndQueue("Large artwork + queue"),
}

@Serializable
internal enum class RatingStyle(val label: String) {
    Stars("Stars"),
    Thumbs("Thumbs up/down"),
}

@Serializable
internal enum class QueueEndAction(val label: String) {
    Radio("Continue with radio"),
    Shuffle("Shuffle my library"),
    Stop("Stop playback"),
}

@Serializable
internal data class DevicePreferences(
    val tabLabels: Boolean = false,
    val coverMotion: Boolean = true,
    val quality: DownloadQuality = DownloadQuality(),
    val ahead: Int = 30,
    val behind: Int = 30,
    val cacheMiB: Int = 1024,
    val pauseTransfers: Boolean = false,
    val unmeteredOnly: Boolean = true,
    val backgroundSaturation: Int = DefaultBackgroundSaturation,
    val localPlaybackQuality: DownloadQuality = DownloadQuality("original"),
    val remotePlaybackQuality: DownloadQuality = DownloadQuality("opus", 192),
    val systemTitleBar: Boolean = true,
    val syncPreferences: Boolean = true,
    val largeArtistCovers: Boolean = false,
    val groupArtistReleases: Boolean = true,
    val romanizedArtists: Boolean = false,
    val nowPlayingLayout: NowPlayingLayout = NowPlayingLayout.Artwork,
    val artworkCacheMiB: Int = 128,
    val ratingStyle: RatingStyle = RatingStyle.Stars,
    val queueEndAction: QueueEndAction = QueueEndAction.Radio,
    val adaptiveFades: Boolean = false,
)

@Serializable
internal data class DownloadSet(
    val id: String,
    val name: String,
    val tracks: List<Track>,
    val quality: DownloadQuality,
    val album: Album? = null,
    val playlist: Playlist? = null,
) {
    val coverArt: String?
        get() = album?.coverArt ?: tracks.firstOrNull()?.coverArt

    fun albumDetails(entries: List<Track>): Album? {
        if (!id.startsWith("album:")) return null
        val first = tracks.firstOrNull()
        return (album
                ?: Album(
                    id.substringAfter(':'),
                    name,
                    first?.artist.orEmpty(),
                    first?.artistId,
                    coverArt,
                    first?.year,
                    sparrowRomanizedArtist = first?.sparrowRomanizedArtist,
                ))
            .copy(
                song = entries,
                songCount = entries.size,
                duration = entries.sumOf { it.duration },
            )
    }

    fun playlistDetails(entries: List<Track>): Playlist? {
        if (!id.startsWith("playlist:")) return null
        return (playlist ?: Playlist(id.substringAfter(':'), name)).copy(
            entry = entries,
            songCount = entries.size,
            duration = entries.sumOf { it.duration },
        )
    }
}

@Serializable
internal data class LocalCopy(val track: Track, val quality: DownloadQuality, val bytes: Long)

internal data class CachedSource(val path: String, val quality: DownloadQuality)

@Serializable internal data class LocalListen(val track: String, val started: Long)

@Serializable
internal data class SavedMedia(
    val sets: List<DownloadSet> = emptyList(),
    val copies: Map<String, LocalCopy> = emptyMap(),
    val listens: List<LocalListen> = emptyList(),
) {
    fun ready(set: DownloadSet) = set.tracks.filter { it.id in copies }

    val downloadedTracks
        get() = sets.flatMap(::ready).distinctBy { it.id }

    val downloadedAlbums
        get() = sets.mapNotNull { set ->
            ready(set).takeIf { it.isNotEmpty() }?.let(set::albumDetails)
        }

    val downloadedPlaylists
        get() = sets.mapNotNull { set ->
            ready(set).takeIf { it.isNotEmpty() }?.let(set::playlistDetails)
        }

    val downloadedArtists
        get() =
            downloadedAlbums
                .filter { it.artistId != null }
                .groupBy { it.artistId }
                .map { (id, albums) ->
                    Artist(
                        requireNotNull(id),
                        albums.first().artist,
                        albums.firstNotNullOfOrNull { it.sparrowArtistCoverArt },
                        albums.size,
                        album = albums,
                        sparrowRomanizedName = albums.first().sparrowRomanizedArtist,
                    )
                }

    val pinnedCovers
        get() =
            sets
                .flatMap { set ->
                    listOfNotNull(set.coverArt, set.album?.sparrowArtistCoverArt) +
                        set.tracks.mapNotNull { it.coverArt }
                }
                .toSet()
}

internal expect object MediaFiles {
    fun available(): Boolean

    suspend fun fetch(key: String, client: OpenSubsonicClient, url: String): Long

    suspend fun source(key: String): String?

    suspend fun remove(key: String)

    suspend fun metered(): Boolean
}

internal fun DownloadQuality.playableOnDevice(track: Track, supportsOggOpus: Boolean): DownloadQuality {
    val ogg = track.suffix?.lowercase() in setOf("ogg", "oga", "opus") ||
        track.contentType in setOf("audio/ogg", "audio/opus", "application/ogg")
    return if (!supportsOggOpus && (format == "opus" || format == "original" && ogg))
        DownloadQuality("mp3", if (format == "original") 192 else kbps)
    else this
}

internal class OfflineMusic(
    private val scope: CoroutineScope,
    private val supportsOggOpus: Boolean = true,
    private val debugLog: PlayerDebugLog = PlayerDebugLog(),
) {
    val downloadFormats = if (supportsOggOpus) listOf("original", "opus", "mp3") else listOf("original", "mp3")
    private var store: PlayerSessionStore? = null
    private var owner: SavedConnection? = null
    private var worker: Job? = null
    private var retryDelayMs = 3_000L
    private var deferredUntil: TimeMark? = null
    var preferences by mutableStateOf(DevicePreferences())
        private set

    var onPreferencesChanged: ((DevicePreferences, DevicePreferences) -> Unit)? = null

    var library by mutableStateOf(SavedMedia())
        private set

    var status by mutableStateOf("")
        private set

    var retry by mutableIntStateOf(0)
        private set

    fun attach(store: PlayerSessionStore) {
        this.store = store
        val saved = store.preferences()
        preferences = if (saved.quality.format in downloadFormats) saved
            else saved.copy(quality = saved.quality.copy(format = "mp3"))
    }

    suspend fun open(identity: SavedConnection) {
        owner = identity
        retryDelayMs = 3_000L
        deferredUntil = null
        library = store?.media(identity) ?: SavedMedia()
        status = ""
    }

    private suspend fun update(change: (SavedMedia) -> SavedMedia) {
        val identity = owner ?: return
        val value =
            withContext(NonCancellable) { store?.editMedia(identity, change) ?: change(library) }
        if (owner == identity) library = value
    }

    fun configure(value: DevicePreferences, notify: Boolean = true) {
        val old = preferences
        store?.preferences(value)
        preferences = value
        if (notify && old != value) onPreferencesChanged?.invoke(old, value)
    }

    private fun editSets(change: (List<DownloadSet>) -> List<DownloadSet>) = scope.launch {
        try {
            val identity = owner ?: return@launch
            val oldCovers = library.pinnedCovers
            update { it.copy(sets = change(it.sets)) }
            if (owner == identity)
                for (id in oldCovers - library.pinnedCovers) store?.removeArtwork(identity, id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            status = "Could not save downloads. Check available storage and retry."
        }
    }

    fun pin(set: DownloadSet) = editSets { sets -> sets.filterNot { it.id == set.id } + set }

    suspend fun refreshSavedAlbums(client: OpenSubsonicClient) {
        val identity = owner ?: return
        val existing = library.sets.filter { it.id.startsWith("album:") }
        for (set in existing) {
            try {
                val album = client.album(set.id.substringAfter(':'))
                if (owner != identity) return
                val tracks = album.song.associateBy { it.id }
                val oldCovers = library.pinnedCovers
                album.sparrowArtistCoverArt?.let { id ->
                    if (store?.artwork(identity, id) == null)
                        store?.saveArtwork(identity, id, client.coverArt(id, 320))
                }
                if (owner != identity) return
                update { latest ->
                    latest.copy(
                        sets =
                            latest.sets.map {
                                if (it.id != set.id) it
                                else
                                    it.copy(
                                        name = album.name,
                                        album = album.copy(song = emptyList()),
                                        tracks =
                                            it.tracks.map { track -> tracks[track.id] ?: track },
                                    )
                            }
                    )
                }
                if (owner == identity)
                    for (id in oldCovers - library.pinnedCovers) store?.removeArtwork(identity, id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // An unavailable edition keeps its last usable offline snapshot.
            }
        }
    }

    suspend fun updateRating(track: Track) {
        if (track.id !in library.copies && library.sets.none { set -> set.tracks.any { it.id == track.id } }) return
        fun rated(original: Track) =
            if (original.id == track.id) original.copy(userRating = track.userRating, starred = track.starred)
            else original
        update { media ->
            media.copy(
                sets = media.sets.map { it.copy(tracks = it.tracks.map(::rated)) },
                copies = media.copies.mapValues { (_, copy) -> copy.copy(track = rated(copy.track)) },
            )
        }
    }

    fun unpin(id: String) = editSets { sets -> sets.filterNot { it.id == id } }

    fun replaceDownloads(quality: DownloadQuality) = editSets { sets ->
        sets.map { it.copy(quality = quality) }
    }

    fun retry() {
        retry++
    }

    suspend fun listened(id: String, started: Long) {
        val listen = LocalListen(id, started)
        update { if (listen in it.listens) it else it.copy(listens = it.listens + listen) }
    }

    private fun key(identity: SavedConnection, id: String, quality: DownloadQuality) =
        "${identity.server}\u001f${identity.username}\u001f$id\u001f${quality.format}:${quality.kbps}"

    suspend fun source(track: Track, requested: DownloadQuality? = null): CachedSource? {
        val identity = owner ?: return null
        val copy = library.copies[track.id] ?: return null
        if (copy.quality != copy.quality.playableOnDevice(track, supportsOggOpus)) return null
        if (
            requested != null &&
                copy.quality.format != "original" &&
                (requested.format != copy.quality.format || copy.quality.kbps < requested.kbps)
        )
            return null
        val path = MediaFiles.source(key(identity, track.id, copy.quality))
        if (path != null) return CachedSource(path, copy.quality)
        if (owner == identity) {
            update { if (it.copies[track.id] == copy) it.copy(copies = it.copies - track.id) else it }
            retry()
        }
        return null
    }

    suspend fun artwork(id: String): ByteArray? {
        val identity = owner ?: return null
        return store?.artwork(identity, id)
    }

    var artworkGeneration by mutableIntStateOf(0)
        private set
    private var artworkRefreshAt = 0L

    fun invalidateBrowsingArtwork() {
        artworkGeneration++
        artworkRefreshAt = Clock.System.now().toEpochMilliseconds()
    }

    suspend fun browsingArtwork(client: OpenSubsonicClient, id: String, size: Int): ByteArray {
        val identity = owner ?: return client.coverArt(id, size)
        val storage = store ?: return client.coverArt(id, size)
        val generation = artworkGeneration
        val saved = if (preferences.artworkCacheMiB > 0) try {
            storage.browsingArtwork(identity, id, size)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { null } else null
        if (saved != null && saved.validatedAt > 0 && saved.validatedAt >= artworkRefreshAt &&
            Clock.System.now().toEpochMilliseconds() - saved.validatedAt in 0 until 3_600_000L
        ) return saved.bytes
        val response = try {
            client.coverArtResponse(id, size, saved?.etag)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return saved?.bytes ?: throw failure
        }
        val bytes = response.bytes ?: requireNotNull(saved).bytes
        val etag = response.etag ?: saved?.etag
        if (etag != null && owner == identity &&
            generation == artworkGeneration && preferences.artworkCacheMiB > 0) {
            try {
                storage.saveBrowsingArtwork(identity, id, size, etag, bytes, preferences.artworkCacheMiB) {
                    owner == identity && generation == artworkGeneration && preferences.artworkCacheMiB > 0
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A storage quota or unavailable disk must not prevent browsing.
            }
        }
        return bytes
    }

    suspend fun browsingArtworkUsage(): Long =
        owner?.let { store?.browsingArtworkUsage(it) } ?: 0

    suspend fun trimBrowsingArtwork(budgetMiB: Int) {
        invalidateBrowsingArtwork()
        owner?.let { store?.trimBrowsingArtwork(it, budgetMiB) }
    }

    suspend fun cachedLyrics(id: String): CachedLyrics? {
        val identity = owner ?: return null
        val saved = store?.lyrics(identity, id)
        return saved.takeIf { owner == identity }
    }

    suspend fun fetchLyrics(
        client: OpenSubsonicClient,
        id: String,
        pinned: Set<String> = library.sets.flatMap { it.tracks }.mapTo(mutableSetOf()) { it.id },
    ): LyricsList {
        val identity = owner
        val result = withTimeoutOrNull(20_000) { client.lyrics(id) } ?: error("Lyrics request timed out")
        if (identity != null && owner == identity) {
            try {
                store?.saveLyrics(identity, id, result, pinned) { owner == identity }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The lyrics can still be displayed if local storage is unavailable.
            }
        }
        return result
    }

    /** Snapshot the queue by occurrence, then deduplicate files by track ID. */
    private fun window(queue: List<Track>, index: Int): List<Track> = buildList {
        queue.getOrNull(index)?.let(::add)
        for (distance in 1..maxOf(preferences.ahead, preferences.behind)) {
            if (distance <= preferences.ahead) queue.getOrNull(index + distance)?.let(::add)
            if (distance <= preferences.behind) queue.getOrNull(index - distance)?.let(::add)
        }
    }
        .distinctBy { it.id }

    suspend fun reconcile(
        client: OpenSubsonicClient,
        queue: List<Track>,
        index: Int,
        streamQuality: DownloadQuality,
        encoded: Boolean,
        allowed: Boolean,
        offline: Boolean,
        deferTransfers: Boolean,
        streaming: Boolean,
        managed: Boolean = false,
        songLyrics: Boolean = false,
        isCurrentWindow: () -> Boolean,
    ) {
        val identity = owner ?: return
        worker = currentCoroutineContext()[Job]
        try {
            if (!offline)
                for (listen in library.listens) {
                    try {
                        val sent = withTimeoutOrNull(2500) { client.scrobble(listen.track, listen.started); true }
                        if (sent != true) break
                        update { it.copy(listens = it.listens - listen) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        break
                    }
                }
            if (!offline && !allowed) {
                status = "Download permission required"
                return
            }
            if (!offline && !MediaFiles.available()) {
                status = "Offline storage is unavailable on this connection"
                return
            }
            val prefs = preferences
            val wanted = linkedMapOf<String, Pair<Track, DownloadQuality>>()
            val pinned = library.sets.flatMap { set -> set.tracks.map { it to set.quality } }
            for ((track, quality) in pinned)
                wanted[track.id] = track to if (encoded) quality.playableOnDevice(track, supportsOggOpus) else quality
            var left = prefs.cacheMiB * 1024L * 1024
            val currentId = queue.getOrNull(index)?.id
            val nearby = if (prefs.cacheMiB == 0) emptyList()
                else if (streaming) {
                    (queue.asSequence().drop(index + 1).take(prefs.ahead).toList() + window(queue, index))
                        .filter { it.id != currentId }.distinctBy { it.id } + listOfNotNull(queue.getOrNull(index))
                } else window(queue, index)
            for (track in nearby) {
                if (track.id in wanted) continue
                val quality = streamQuality.playableOnDevice(track, supportsOggOpus)
                val bytes =
                    library.copies[track.id]?.takeIf { it.quality == quality }?.bytes
                        ?: quality.estimate(track)
                if (bytes <= left) {
                    wanted[track.id] = track to quality
                    left -= bytes
                }
            }
            for ((id, copy) in library.copies) if (id !in wanted) {
                if (!isCurrentWindow()) return
                // While disconnected there is no way to refill the window when skipping back.
                if (offline && prefs.cacheMiB > 0 && queue.any { it.id == id }) continue
                update { latest ->
                    if (
                        latest.copies[id] != copy ||
                            latest.sets.any { set -> set.tracks.any { it.id == id } }
                    )
                        latest
                    else latest.copy(copies = latest.copies - id)
                }
                if (id !in library.copies) MediaFiles.remove(key(identity, id, copy.quality))
            }
            if (offline) {
                status = "Offline"
                return
            }
            if (prefs.pauseTransfers) {
                status = "Transfers paused"
                return
            }
            if (deferTransfers) {
                status = "Waiting for smooth playback"
                return
            }
            // Queue changes and pause/resume can cancel a reconciliation, but must not
            // circumvent the host's retry deadline.
            deferredUntil?.let { deadline ->
                val remaining = (-deadline.elapsedNow()).inWholeMilliseconds
                if (remaining > 0) {
                    status = "Server is prioritizing other requests. Retrying in ${(remaining + 999) / 1000} seconds."
                    delay(remaining)
                }
                deferredUntil = null
            }
            val pinnedIds = pinned.mapTo(mutableSetOf()) { it.first.id }
            var cacheBytes =
                library.copies.filterKeys { it !in pinnedIds }.values.sumOf { it.bytes }
            // The current stream already consumes bandwidth. Fill the upcoming queue first.
            val candidates = (nearby.asSequence().map { it.id } + wanted.keys.asSequence()).distinct()
            val transferOrder = if (streaming) candidates.filter { it != currentId } +
                listOfNotNull(currentId).asSequence() else candidates
            for (id in transferOrder) {
                if (!isCurrentWindow()) return
                val (track, quality) = wanted[id] ?: continue
                val old = library.copies[id]
                if (old?.quality == quality) continue
                if (prefs.unmeteredOnly && MediaFiles.metered()) {
                    status = "Waiting for an unmetered connection"
                    delay(5_000)
                    retry()
                    return
                }
                status =
                    if (id in pinnedIds) "Downloading ${track.title}" else "Caching ${track.title}"
                val url =
                    if (id !in pinnedIds && managed)
                        SparrowClient(client).cacheUrl(id, quality.streamFormat, quality.streamBitrate)
                    else if (id !in pinnedIds) client.streamUrl(id, quality.streamFormat, maxBitRate = quality.streamBitrate)
                    else if (quality.format == "original") client.downloadUrl(id)
                    else SparrowClient(client).downloadUrl(id, quality.format, quality.kbps)
                val fileKey = key(identity, id, quality)
                val transfer = if (id in pinnedIds) "Pinned download" else "Queue cache download"
                val size = debugLog.track(transfer, { "saved $it bytes" }) {
                    MediaFiles.fetch(fileKey, client, url)
                }
                retryDelayMs = 3_000L
                if (
                    id !in pinnedIds &&
                        cacheBytes - (old?.bytes ?: 0) + size > prefs.cacheMiB * 1024L * 1024
                ) {
                    MediaFiles.remove(fileKey)
                    continue
                }
                update { it.copy(copies = it.copies + (id to LocalCopy(track, quality, size))) }
                if (old != null) MediaFiles.remove(key(identity, id, old.quality))
                if (id !in pinnedIds) cacheBytes += size - (old?.bytes ?: 0)
            }
            for (cover in library.pinnedCovers) {
                if (!isCurrentWindow()) return
                try {
                    if (store?.artwork(identity, cover) == null) {
                        if (prefs.unmeteredOnly && MediaFiles.metered()) {
                            status = "Waiting for an unmetered connection"
                            delay(5_000)
                            retry()
                            return
                        }
                        store?.saveArtwork(identity, cover, client.coverArt(cover, 320))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Artwork is optional; the downloaded audio is already usable.
                }
            }
            if (songLyrics && pinnedIds.isNotEmpty()) {
                for (id in pinnedIds) {
                    if (!isCurrentWindow()) return
                    if (id !in library.copies) continue
                    try {
                        val cached = cachedLyrics(id)
                        val age = Clock.System.now().toEpochMilliseconds() - (cached?.savedAt ?: 0)
                        if (age < 6 * 60 * 60 * 1000L && cached != null) continue
                        if (prefs.unmeteredOnly && MediaFiles.metered()) break
                        status = "Caching lyrics for downloads"
                        fetchLyrics(client, id, pinnedIds)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: SubsonicException) {
                        if (e.code != 70) break
                    } catch (_: Exception) {
                        // An unavailable lyrics source should not interrupt audio downloads.
                        break
                    }
                }
            }
            status = "Up to date"
        } catch (e: CancellationException) {
            throw e
        } catch (failure: Exception) {
            val deferred = failure as? TransferDeferred
            val wait = maxOf(retryDelayMs, deferred?.retryAfterMs ?: 0)
            retryDelayMs = (wait * 2).coerceAtMost(60_000)
            val delayMs = wait + if (deferred != null) Random.nextLong(1_000) else 0
            if (deferred != null) deferredUntil = TimeSource.Monotonic.markNow() + delayMs.milliseconds
            status = if (deferred != null) "Server is prioritizing other requests. Retrying in ${wait / 1000} seconds."
            else "Transfer interrupted. Retrying in ${wait / 1000} seconds."
            debugLog.event(if (deferred != null) "Cache transfer deferred by server; retry in ${wait / 1000} s"
                else "Cache transfer retry scheduled in ${wait / 1000} s")
            delay(delayMs)
            retry()
        }
    }

    suspend fun close(clear: Boolean) {
        worker?.cancelAndJoin()
        val identity = owner
        if (clear && identity != null) {
            for ((id, copy) in library.copies) MediaFiles.remove(key(identity, id, copy.quality))
            for (cover in library.pinnedCovers) store?.removeArtwork(identity, cover)
            update { SavedMedia() }
        }
        owner = null
        library = SavedMedia()
        status = ""
    }
}
