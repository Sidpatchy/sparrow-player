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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
internal enum class WidePlayerControls(val label: String) {
    Classic("Classic"),
    Labeled("Centered icons and labels"),
    Icons("Centered icons only"),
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
    val upcomingMinutes: Int = 240,
    val cacheMiB: Int = 2048,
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
    val widePlayerControls: WidePlayerControls = WidePlayerControls.Classic,
    val showPlayerVolume: Boolean = true,
    val artworkCacheMiB: Int = 128,
    val ratingStyle: RatingStyle = RatingStyle.Stars,
    val queueEndAction: QueueEndAction = QueueEndAction.Radio,
    val adaptiveFades: Boolean = false,
    val homeSections: List<HomeSection> = HomeSection.entries.toList(),
    val hiddenHomeSections: Set<HomeSection> = emptySet(),
    val prepareMixes: Boolean = true,
    val playWhenEmpty: Boolean = false,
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
internal data class LocalCopy(
    val track: Track,
    val quality: DownloadQuality,
    val bytes: Long,
    val lastUsed: Long = 0,
)

internal data class CachedSource(val path: String, val quality: DownloadQuality)

internal data class DownloadProgress(val track: Track, val bytes: Long = 0, val total: Long? = null)

@Serializable internal data class LocalListen(val track: String, val started: Long)

@Serializable
internal data class MixReserve(val station: RadioStation, val tracks: List<Track>, val preparedAt: Long)

@Serializable
internal data class SavedMedia(
    val sets: List<DownloadSet> = emptyList(),
    val copies: Map<String, LocalCopy> = emptyMap(),
    val listens: List<LocalListen> = emptyList(),
    val radioSeed: String? = null,
    val radioReserve: List<Track> = emptyList(),
    val radioReserveStation: RadioStation? = null,
    val mixes: List<MixReserve> = emptyList(),
) {
    fun ready(set: DownloadSet) = set.tracks.filter { it.id in copies }

    val downloadedTracks
        get() = sets.flatMap(::ready).distinctBy { it.id }

    val playableTracks get() = copies.values.sortedByDescending { it.lastUsed }.map { it.track }
    val readyRadio get() = radioReserve.filter { it.id in copies }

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

    // Only explicit downloads retain partial files and report byte progress.
    suspend fun fetch(key: String, client: OpenSubsonicClient, url: String, progress: ((Long, Long?) -> Unit)? = null): Long

    suspend fun discardPartial(key: String)

    suspend fun source(key: String): String?

    suspend fun exists(key: String): Boolean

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
    // The download worker and Now Playing can start the same lookup at the same time.
    private val lyricsLocks = Array(32) { Mutex() }
    private fun lyricsLock(id: String) = lyricsLocks[id.hashCode().mod(lyricsLocks.size)]
    private val restrictedLyrics = mutableMapOf<String, TimeMark>()
    private var retryDelayMs = 3_000L
    private var deferredUntil: TimeMark? = null
    var preferences by mutableStateOf(DevicePreferences())
        private set

    var onPreferencesChanged: ((DevicePreferences, DevicePreferences) -> Unit)? = null

    var library by mutableStateOf(SavedMedia())
        private set

    var status by mutableStateOf("")
        private set

    var downloading by mutableStateOf<DownloadProgress?>(null)
        private set
    val failedDownloads = mutableStateMapOf<String, Int>()

    // A track shared by multiple sets is stored once, at the most recently requested quality.
    fun downloadTargets(encoded: Boolean): Map<String, DownloadQuality> = buildMap {
        for (set in library.sets) for (track in set.tracks) {
            put(track.id, if (encoded) set.quality.playableOnDevice(track, supportsOggOpus) else DownloadQuality("original"))
        }
    }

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
        restrictedLyrics.clear()
        failedDownloads.clear()
        retryDelayMs = 3_000L
        deferredUntil = null
        library = store?.media(identity) ?: SavedMedia()
        status = ""
        val savedCopies = library.copies
        if (savedCopies.isNotEmpty() && MediaFiles.available()) scope.launch {
            val missing = savedCopies.filter { (id, copy) ->
                if (owner != identity) return@launch
                try {
                    !MediaFiles.exists(key(identity, id, copy.quality))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
            }
            if (owner == identity && missing.isNotEmpty()) {
                update { media ->
                    media.copy(copies = media.copies.filterNot { (id, copy) -> missing[id] == copy })
                }
                retry()
            }
        }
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
            val previous = downloadTargets(encoded = true)
            update { it.copy(sets = change(it.sets)) }
            if (owner == identity) {
                val current = downloadTargets(encoded = true)
                // Preempt a cache transfer, but finish a requested song if it is still wanted.
                val active = downloading?.track?.id
                if (active == null || current[active] != previous[active]) retry()
                for ((id, quality) in previous) if (current[id] != quality) {
                    failedDownloads.remove(id)
                    if (library.copies[id]?.quality != quality) MediaFiles.discardPartial(key(identity, id, quality))
                }
                for (id in oldCovers - library.pinnedCovers) store?.removeArtwork(identity, id)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            status = "Could not save downloads. Check available storage and retry."
        }
    }

    fun pin(set: DownloadSet) = editSets { sets -> sets.filterNot { it.id == set.id } + set }

    // A portrait scan only changes artist image references. Download each new
    // image once, then update all its saved albums in one catalog transaction.
    suspend fun refreshSavedPortraits(client: OpenSubsonicClient, artists: Map<String, Artist>) {
        val identity = owner ?: return
        val storage = store ?: return
        val replacements = library.sets.mapNotNull { set ->
            val album = set.album ?: return@mapNotNull null
            val portrait = artists[album.artistId]?.coverArt ?: return@mapNotNull null
            if (album.sparrowArtistCoverArt == portrait) null else album to portrait
        }.toMap()
        val saved = mutableSetOf<String>()
        for (id in replacements.values.toSet()) {
            if (owner != identity) return
            try {
                if (storage.artwork(identity, id) == null) {
                    if (preferences.pauseTransfers || preferences.unmeteredOnly && MediaFiles.metered()) continue
                    val bytes = client.coverArt(id, 320)
                    if (owner != identity) return
                    storage.saveArtwork(identity, id, bytes)
                }
                saved += id
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep the previous offline portrait if its replacement is unavailable.
            }
        }
        if (saved.isEmpty() || owner != identity) return
        val oldCovers = library.pinnedCovers
        try {
            update { latest ->
                latest.copy(sets = latest.sets.map { set ->
                    // An intervening edit or re-download takes precedence.
                    val album = set.album ?: return@map set
                    val id = replacements[album] ?: return@map set
                    if (id in saved) set.copy(album = album.copy(sparrowArtistCoverArt = id)) else set
                })
            }
            if (owner == identity)
                for (id in oldCovers - library.pinnedCovers) storage.removeArtwork(identity, id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A full store should not interrupt playback or the online artist list.
        }
    }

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

    fun retryDownloads() {
        failedDownloads.clear()
        retry()
    }

    fun markPlayed(trackId: String) {
        val identity = owner ?: return
        if (trackId !in library.copies) return
        scope.launch {
            if (owner != identity) return@launch
            update { media ->
                val copy = media.copies[trackId] ?: return@update media
                media.copy(copies = media.copies + (trackId to copy.copy(lastUsed = Clock.System.now().toEpochMilliseconds())))
            }
        }
    }

    suspend fun saveRadioReserve(seed: String, tracks: List<Track>, station: RadioStation? = null) {
        update {
            it.copy(radioSeed = seed, radioReserve = tracks.distinctBy(Track::id), radioReserveStation = station)
        }
    }

    suspend fun saveMixes(mixes: List<MixReserve>) {
        update { it.copy(mixes = mixes) }
    }

    suspend fun listened(id: String, started: Long) {
        val listen = LocalListen(id, started)
        update { if (listen in it.listens) it else it.copy(listens = it.listens + listen) }
    }

    private fun key(identity: SavedConnection, id: String, quality: DownloadQuality) =
        "${identity.server}\u001f${identity.username}\u001f$id\u001f${quality.format}:${quality.kbps}"

    internal fun cachedKey(track: Track): String? {
        val identity = owner ?: return null
        return key(identity, track.id, availableQuality(track) ?: return null)
    }

    fun availableQuality(track: Track, requested: DownloadQuality? = null): DownloadQuality? {
        val copy = library.copies[track.id] ?: return null
        if (copy.quality != copy.quality.playableOnDevice(track, supportsOggOpus)) return null
        if (
            requested != null &&
                copy.quality.format != "original" &&
                (requested.format != copy.quality.format || copy.quality.kbps < requested.kbps)
        )
            return null
        return copy.quality
    }

    suspend fun hasAudio(track: Track): Boolean {
        val file = cachedKey(track) ?: return false
        return try {
            MediaFiles.exists(file)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    suspend fun source(track: Track, requested: DownloadQuality? = null): CachedSource? {
        val identity = owner ?: return null
        val quality = availableQuality(track, requested) ?: return null
        val copy = library.copies[track.id]
        val path = MediaFiles.source(key(identity, track.id, quality))
        if (path != null) return CachedSource(path, quality)
        if (owner == identity) {
            update { if (it.copies[track.id] == copy) it.copy(copies = it.copies - track.id) else it }
            retry()
        }
        return null
    }

    suspend fun artwork(id: String): ByteArray? {
        val identity = owner ?: return null
        return store?.artwork(identity, id) ?: store?.browsingArtwork(identity, id, 320)?.bytes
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
        provider: String? = null,
        refresh: Boolean = false,
        adjustmentMs: Long = 0,
        reuseCached: Boolean = true,
    ): LyricsList {
        val identity = owner
        return lyricsLock(id).withLock {
            if (identity != owner) throw CancellationException("Account changed")
            if (reuseCached && !refresh) {
                try {
                    val cached = cachedLyrics(id)
                    if (cached != null && cached.selectedProvider == provider && cached.fresh())
                        return@withLock cached.lyrics
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Continue online if this device cannot read its local copy.
                }
            }
            val result = withTimeoutOrNull(20_000) {
                client.lyrics(id, enhanced = true, provider = provider, refresh = refresh)
            } ?: error("Lyrics request timed out")
            if (identity != null && owner == identity && !result.sparrowNoStore &&
                (provider == null && !refresh || result.hasLyricsOrInstrumental())) {
                try {
                    val cached = CachedLyrics(result, Clock.System.now().toEpochMilliseconds(), true, provider, adjustmentMs)
                    store?.saveLyrics(identity, id, cached, pinned) { owner == identity }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The lyrics can still be displayed if local storage is unavailable.
                }
            }
            result
        }
    }

    suspend fun adjustLyrics(id: String, adjustmentMs: Long) {
        val identity = owner ?: return
        lyricsLock(id).withLock {
            if (identity != owner) return
            val cached = cachedLyrics(id) ?: return
            val pinned = library.sets.flatMap { it.tracks }.mapTo(mutableSetOf()) { it.id }
            store?.saveLyrics(identity, id, cached.copy(adjustmentMs = adjustmentMs), pinned) { owner == identity }
        }
    }

    private suspend fun fetchPinned(
        client: OpenSubsonicClient, track: Track, quality: DownloadQuality, fileKey: String, url: String, encoded: Boolean,
    ): Long {
        downloading = DownloadProgress(track)
        var last = TimeSource.Monotonic.markNow()
        var receivedBytes = false
        try {
            return MediaFiles.fetch(fileKey, client, url) { bytes, total ->
                if (!receivedBytes || bytes == total || last.elapsedNow().inWholeMilliseconds >= 150) {
                    downloading = DownloadProgress(track, bytes, total)
                    receivedBytes = bytes > 0
                    last = TimeSource.Monotonic.markNow()
                }
            }
        } finally {
            downloading = null
            if (!currentCoroutineContext().isActive && downloadTargets(encoded)[track.id] != quality) {
                withContext(NonCancellable) { MediaFiles.discardPartial(fileKey) }
            }
        }
    }

    private suspend fun sendListens(client: OpenSubsonicClient) {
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
    }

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
        waveforms: Boolean = false,
        positionMs: Long = 0,
        skippedMixes: Set<String> = emptySet(),
        isCurrentWindow: () -> Boolean,
    ) {
        val identity = owner ?: return
        worker = currentCoroutineContext()[Job]
        try {
            val pins = downloadTargets(encoded)
            val pending = pins.filter { (id, quality) -> library.copies[id]?.quality != quality }
            failedDownloads.keys.retainAll(pending.keys)
            val prioritizeDownloads = pending.isNotEmpty() && allowed && !preferences.pauseTransfers &&
                !deferTransfers && MediaFiles.available()
            if (!offline && !prioritizeDownloads) sendListens(client)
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
            for (set in library.sets) for (track in set.tracks)
                wanted[track.id] = track to pins.getValue(track.id)
            var left = prefs.cacheMiB * 1024L * 1024
            val currentId = queue.getOrNull(index)?.id
            val upcoming = queue.drop(index.coerceAtLeast(0))
            val nearby = if (prefs.cacheMiB == 0 || prefs.upcomingMinutes <= 0) emptyList()
                else mixCacheWindow(upcoming, library.radioReserve,
                    if (prefs.prepareMixes) library.mixes.filterNot { it.station.key in skippedMixes } else emptyList(),
                    prefs.upcomingMinutes, positionMs)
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
            val cacheBudget = prefs.cacheMiB * 1024L * 1024
            if (!offline || cacheBudget == 0L) makeCacheRoom(identity, cacheBudget, 0, emptySet(), wanted.keys, isCurrentWindow)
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
            val pinnedIds = pins.keys
            // Drain explicit requests before speculative audio. A broken file must
            // never keep the rest of its album or a later playlist from downloading.
            val queueIds = nearby.map(Track::id)
            val nextId = upcoming.getOrNull(1)?.id
            val first = if (streaming) listOfNotNull(nextId, currentId) else emptyList()
            var consecutiveFailures = 0
            suspend fun transfer(id: String): Boolean {
                if (!isCurrentWindow()) return false
                val (track, quality) = wanted[id] ?: return true
                val old = library.copies[id]
                if (old?.quality == quality || (failedDownloads[id] ?: 0) >= 3) return true
                if (prefs.unmeteredOnly && MediaFiles.metered()) {
                    status = "Waiting for an unmetered connection"
                    delay(5_000)
                    retry()
                    return false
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
                val size = try {
                    debugLog.track(transfer, { "saved $it bytes" }) {
                        if (id in pinnedIds) fetchPinned(client, track, quality, fileKey, url, encoded)
                        else MediaFiles.fetch(fileKey, client, url)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is TransferDeferred || id !in pinnedIds) throw e
                    failedDownloads[id] = (failedDownloads[id] ?: 0) + 1
                    // Back off during a wider outage rather than firing a request for every track.
                    if (++consecutiveFailures >= 3) throw e
                    return true
                }
                consecutiveFailures = 0
                failedDownloads.remove(id)
                retryDelayMs = 3_000L
                // A completed transfer is useful on the next queue too. Finish committing it
                // even if the cursor moved while it was in flight.
                withContext(NonCancellable) {
                    val admitted = id in pinnedIds ||
                        makeCacheRoom(identity, cacheBudget, (size - (old?.bytes ?: 0)).coerceAtLeast(0),
                            setOf(id), wanted.keys) { owner == identity }
                    if (!admitted || owner != identity) {
                        MediaFiles.remove(fileKey)
                    } else {
                        val used = old?.lastUsed ?: Clock.System.now().toEpochMilliseconds()
                        update { it.copy(copies = it.copies + (id to LocalCopy(track, quality, size, used))) }
                        if (old != null) MediaFiles.remove(key(identity, id, old.quality))
                    }
                }
                return true
            }
            var downloads = pending.keys.sortedBy { failedDownloads[it] ?: 0 }
            while (downloads.isNotEmpty()) {
                for (id in downloads) if (!transfer(id)) return
                downloads = failedDownloads.filterValues { it < 3 }.keys.toList()
                if (downloads.isNotEmpty()) {
                    val seconds = if (downloads.any { failedDownloads[it] == 1 }) 3 else 6
                    status = "Download interrupted. Retrying in $seconds seconds."
                    delay(seconds * 1_000L)
                }
            }
            if (prioritizeDownloads) sendListens(client)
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
            for (id in (first + queueIds).distinct()) if (id !in pinnedIds && !transfer(id)) return
            val cachedTracks = nearby.mapNotNull { library.copies[it.id]?.track }
            if (prefs.artworkCacheMiB > 0) for (cover in cachedTracks.mapNotNull(Track::coverArt).distinct()) {
                if (!isCurrentWindow() || prefs.unmeteredOnly && MediaFiles.metered()) return
                if (store?.browsingArtwork(identity, cover, 320) != null) continue
                try {
                    browsingArtwork(client, cover, 320)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Offline artwork is optional. Completed audio remains available.
                }
            }
            if (waveforms) for (track in cachedTracks) {
                if (!isCurrentWindow() || prefs.unmeteredOnly && MediaFiles.metered()) return
                if (track.sparrowWaveform != null) continue
                try {
                    val encoded = encodeWaveform(SparrowClient(client).waveform(track.id)) ?: continue
                    update { media ->
                        val copy = media.copies[track.id] ?: return@update media
                        media.copy(copies = media.copies + (track.id to copy.copy(track = copy.track.copy(sparrowWaveform = encoded))))
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // An older server or an unanalyzed track can omit waveforms.
                }
            }
            if (songLyrics) {
                // Give the immediate queue priority without turning a large radio refill into
                // a bulk lyrics lookup against online providers.
                val lyricsIds = pinnedIds + cachedTracks.take(3).map(Track::id)
                restrictedLyrics.keys.retainAll(lyricsIds)
                for (id in lyricsIds) {
                    if (!isCurrentWindow()) return
                    if (id !in library.copies) continue
                    if (restrictedLyrics[id]?.hasNotPassedNow() == true) continue
                    try {
                        val cached = cachedLyrics(id)
                        if (cached?.enhanced == true && (cached.fresh() || cached.lyrics.hasLyricsOrInstrumental())) continue
                        if (prefs.unmeteredOnly && MediaFiles.metered()) break
                        status = "Caching lyrics for downloads"
                        val result = fetchLyrics(client, id, pinnedIds, cached?.selectedProvider,
                            adjustmentMs = cached?.adjustmentMs ?: 0)
                        if (result.sparrowNoStore && owner == identity)
                            restrictedLyrics[id] = TimeSource.Monotonic.markNow() + 21_600_000.milliseconds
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
            status = if (failedDownloads.isEmpty()) "Up to date" else "Some downloads need a retry"
        } catch (e: CancellationException) {
            throw e
        } catch (failure: Exception) {
            val deferred = failure as? TransferDeferred
            // Retry-After already specifies the host's backoff. Do not compound it
            // with the exponential delay used for network failures.
            val wait = deferred?.retryAfterMs ?: retryDelayMs
            if (deferred == null) retryDelayMs = (wait * 2).coerceAtMost(60_000)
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

    private suspend fun makeCacheRoom(
        identity: SavedConnection,
        budget: Long,
        required: Long,
        excluded: Set<String>,
        protected: Set<String>,
        stillCurrent: () -> Boolean,
    ): Boolean {
        val pinned = library.sets.flatMapTo(mutableSetOf()) { set -> set.tracks.map(Track::id) }
        val cache = library.copies.values.filter { it.track.id !in pinned }
        var excess = cache.sumOf(LocalCopy::bytes) + required - budget
        if (excess <= 0) return true
        val victims = cache.filter { it.track.id !in excluded && it.track.id !in protected }.sortedBy(LocalCopy::lastUsed)
        if (required > 0 && victims.sumOf(LocalCopy::bytes) < excess) return false
        for (copy in victims) {
            if (!stillCurrent() || owner != identity) return false
            val id = copy.track.id
            update { latest ->
                if (latest.copies[id] != copy || latest.sets.any { set -> set.tracks.any { it.id == id } }) latest
                else latest.copy(copies = latest.copies - id)
            }
            if (id in library.copies) continue
            MediaFiles.remove(key(identity, id, copy.quality))
            excess -= copy.bytes
            if (excess <= 0) return true
        }
        return false
    }

    suspend fun close(clear: Boolean) {
        worker?.cancelAndJoin()
        val identity = owner
        if (clear && identity != null) {
            for ((id, quality) in downloadTargets(encoded = true))
                if (library.copies[id]?.quality != quality) MediaFiles.discardPartial(key(identity, id, quality))
            for ((id, copy) in library.copies) MediaFiles.remove(key(identity, id, copy.quality))
            for (cover in library.pinnedCovers) store?.removeArtwork(identity, cover)
            update { SavedMedia() }
        }
        owner = null
        failedDownloads.clear()
        library = SavedMedia()
        status = ""
    }
}

internal fun mixCacheWindow(
    queue: List<Track>, reserve: List<Track>, mixes: List<MixReserve>, minutes: Int, positionMs: Long = 0,
): List<Track> {
    if (mixes.isEmpty() || minutes <= 0) return cacheWindow(queue, reserve, minutes, positionMs)
    val share = (minutes / (2 * mixes.size)).coerceIn(1, 30)
    val groups = mixes.map { cacheWindow(it.tracks, emptyList(), share) }
    val openers = groups.mapNotNull { it.firstOrNull() }
    val active = cacheWindow(queue, reserve, (minutes - share * groups.size).coerceAtLeast(1), positionMs)
    // Budget unique audio once. Reclaim unused or overlapping reservations for the queue.
    val ordered = (queue.take(2) + openers + active + groups.flatten() + queue + reserve).distinctBy(Track::id)
    return cacheWindow(ordered, emptyList(), minutes, positionMs)
}

internal fun cacheWindow(queue: List<Track>, reserve: List<Track>, minutes: Int, positionMs: Long = 0): List<Track> {
    var seconds = minutes.coerceAtLeast(0) * 60L
    if (seconds == 0L) return emptyList()
    val firstDuration = queue.firstOrNull()?.duration?.takeIf { it > 0 } ?: 0
    seconds += (positionMs / 1_000).coerceIn(0, firstDuration.toLong())
    val queued = queue.mapTo(mutableSetOf(), Track::id)
    return (queue.asSequence() + reserve.asSequence().filter { it.id !in queued })
        .takeWhile { seconds > 0 }
        .onEach { seconds -= it.duration.takeIf { duration -> duration > 0 } ?: 180 }
        .distinctBy(Track::id)
        .toList()
}
