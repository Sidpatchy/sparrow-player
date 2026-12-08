package com.sidpatchy.sparrow.player

import androidx.compose.runtime.*
import com.sidpatchy.sparrow.extensions.*
import com.sidpatchy.sparrow.opensubsonic.*
import io.ktor.client.HttpClient
import kotlin.time.Clock
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class PlayerController(
    private val scope: CoroutineScope,
    private val http: HttpClient,
    private val audio: AudioEngine,
    private val openBrowser: (String) -> Unit,
) {
    var client by mutableStateOf<OpenSubsonicClient?>(null)
        private set

    var profile by mutableStateOf<User?>(null)
        private set

    var capabilities by mutableStateOf(setOf<String>())
        private set

    var page by mutableStateOf("Home")
        private set

    var activeTab by mutableStateOf("Home")
        private set

    var overview by mutableStateOf<LibraryOverview?>(null)
        private set

    var mixes by mutableStateOf(listOf<Album>())
        private set

    var recentPlays by mutableStateOf(listOf<RecentPlay>())
        private set

    var tracks by mutableStateOf(listOf<Track>())
        private set

    var genres by mutableStateOf(listOf<Genre>())
        private set

    var shuffle by mutableStateOf(false)
        private set

    var repeatMode by mutableIntStateOf(0)
        private set

    var descending by mutableStateOf(false)
        private set

    private data class Screen(
        val page: String,
        val album: Album?,
        val group: AlbumGroup?,
        val playlist: Playlist?,
        val albums: List<Album>,
        val groups: List<AlbumGroupSummary>,
        val tracks: List<Track>,
        val more: Boolean,
    )

    private val history = mutableStateListOf<Screen>()
    val canGoBack: Boolean
        get() = history.isNotEmpty()

    val navigationDepth: Int
        get() = history.size

    private fun pushScreen() {
        history.add(
            Screen(
                page,
                selectedAlbum,
                selectedGroup,
                selectedPlaylist,
                albums,
                groups,
                tracks,
                moreAlbums,
            )
        )
    }

    fun back() {
        if (busy || history.isEmpty()) return
        val screen = history.removeAt(history.lastIndex)
        page = screen.page
        selectedAlbum = screen.album
        selectedGroup = screen.group
        selectedPlaylist = screen.playlist
        albums = screen.albums
        groups = screen.groups
        tracks = screen.tracks
        moreAlbums = screen.more
    }

    var albums by mutableStateOf(listOf<Album>())
        private set

    var moreAlbums by mutableStateOf(false)
        private set

    var artists by mutableStateOf(listOf<Artist>())
        private set

    var playlists by mutableStateOf(listOf<Playlist>())
        private set

    var groups by mutableStateOf(listOf<AlbumGroupSummary>())
        private set

    var selectedAlbum by mutableStateOf<Album?>(null)
        private set

    var selectedGroup by mutableStateOf<AlbumGroup?>(null)
        private set

    var selectedPlaylist by mutableStateOf<Playlist?>(null)
        private set

    var searchResult by mutableStateOf(SearchResult())
        private set

    var queue by mutableStateOf(listOf<Track>())
        private set

    var index by mutableIntStateOf(0)
        private set

    var position by mutableLongStateOf(0)
        private set

    var playing by mutableStateOf(false)
        private set

    var volume by mutableIntStateOf(80)
        private set

    var busy by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    var deviceVerificationUrl by mutableStateOf<String?>(null)
        private set

    fun openDeviceVerification() {
        deviceVerificationUrl?.let(openBrowser)
    }

    var deviceCode by mutableStateOf<String?>(null)
        private set

    var users by mutableStateOf(listOf<User>())
        private set

    var librarySettings by mutableStateOf<LibrarySettings?>(null)
        private set

    var scanStatus by mutableStateOf<ScanStatus?>(null)
        private set

    val current: Track?
        get() = queue.getOrNull(index)

    private var loaded = false
    private var dirty = false
    private var listenedMs = 0L
    private var submitted = false
    private var playStarted = 0L
    private var work: Job? = null
    private val playbackLock = Mutex()

    private fun safeError(failure: Throwable): String =
        when (failure) {
            is SubsonicException,
            is HttpFailure,
            is IllegalArgumentException,
            is IllegalStateException -> failure.message ?: "Request failed"
            else -> "Unable to complete request (${failure::class.simpleName})"
        }

    private fun task(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        work = scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = safeError(failure)
            } finally {
                busy = false
                deviceCode = null
                deviceVerificationUrl = null
            }
        }
    }

    private fun playback(block: suspend () -> Unit) = scope.launch {
        try {
            playbackLock.withLock { block() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = safeError(failure)
            playing = false
            loaded = false
            runCatching { audio.stop() }
        }
    }

    fun cancelLogin() {
        work?.cancel()
    }

    fun clearError() {
        error = null
    }

    fun login(url: String, username: String, secret: String, apiKey: Boolean) = task {
        connect(
            OpenSubsonicClient(
                url,
                http,
                if (apiKey) Credentials.ApiKey(secret) else Credentials.Password(username, secret),
            ),
            username,
        )
    }

    fun loginOidc(url: String) = task {
        val sparrow = SparrowClient(OpenSubsonicClient(url, http, Credentials.ApiKey("")))
        check(sparrow.oidcStatus().enabled) { "Authentik is not configured on this server" }
        val challenge = sparrow.startDevice()
        deviceCode = challenge.userCode
        deviceVerificationUrl = challenge.verificationUriComplete
        try {
            withTimeout(challenge.expiresIn * 1000L) {
                var interval = challenge.interval
                while (true) {
                    delay(interval * 1000L)
                    when (val result = sparrow.pollDevice(challenge.deviceId)) {
                        is DeviceResult.Pending -> interval = result.interval.coerceAtLeast(1)
                        is DeviceResult.Approved -> {
                            val credential = result.credential
                            connect(
                                OpenSubsonicClient(
                                    url,
                                    http,
                                    Credentials.ApiKey(requireNotNull(credential.apiKey)),
                                ),
                                credential.username,
                            )
                            break
                        }
                    }
                }
            }
        } catch (_: TimeoutCancellationException) {
            error = "Authentik device sign-in expired"
        }
    }

    private suspend fun connect(connection: OpenSubsonicClient, username: String) {
        connection.ping()
        val extensions =
            try {
                connection.extensions().map { it.name }.toSet()
            } catch (e: SubsonicException) {
                emptySet()
            } catch (e: HttpFailure) {
                if (e.status == 404) emptySet() else throw e
            }
        val name = username.ifBlank { connection.tokenUsername() }
        val user = connection.user(name)
        val recent = connection.albums()
        val saved =
            try {
                connection.queue("indexBasedQueue" in extensions)
            } catch (e: SubsonicException) {
                if (e.code == 70 || e.code == 0) PlayQueue() else throw e
            }
        profile = user
        capabilities = extensions
        albums = recent
        selectedAlbum = null
        selectedGroup = null
        selectedPlaylist = null
        groups = emptyList()
        moreAlbums = false
        queue = saved.entry
        index =
            (saved.currentIndex ?: queue.indexOfFirst { it.id == saved.current }).coerceIn(
                0,
                (queue.size - 1).coerceAtLeast(0),
            )
        position = saved.position.coerceAtLeast(0)
        dirty = false
        client = connection
        page = "Home"
        activeTab = "Home"
        history.clear()
        refreshHome(connection)
    }

    private suspend fun refreshHome(conn: OpenSubsonicClient) {
        val frequent = conn.albums("frequent", 15)
        mixes = (frequent.ifEmpty { albums }).distinctBy { it.artistId ?: it.artist }.take(8)
        if ("sparrowExperience" in capabilities) {
            val sparrow = SparrowClient(conn)
            recentPlays = sparrow.recentPlays()
            overview = sparrow.libraryOverview()
        } else {
            artists = conn.artists()
            playlists = conn.playlists()
            genres = conn.genres()
            overview =
                LibraryOverview(
                    artists.size,
                    artists.sumOf { it.albumCount },
                    conn.scanStatus().count.toInt(),
                    genres.size,
                    playlists.size,
                )
        }
    }

    fun navigate(target: String) = task {
        val conn = requireNotNull(client)
        if (target in listOf("Home", "Library", "Search", "Downloads", "Settings")) {
            activeTab = target
            history.clear()
        } else pushScreen()
        selectedAlbum = null
        selectedGroup = null
        selectedPlaylist = null
        groups = emptyList()
        moreAlbums = false
        when (target) {
            "Home" -> {
                albums = conn.albums()
                refreshHome(conn)
            }
            "Library" ->
                if ("sparrowExperience" in capabilities)
                    overview = SparrowClient(conn).libraryOverview()
            "Tracks" -> tracks = conn.tracks()
            "Compilations" ->
                albums =
                    conn.search("Various Artists").album.filter {
                        it.artist.equals("Various Artists", true)
                    }
            "Soundtracks" ->
                albums =
                    conn.search("Soundtrack").album.filter {
                        it.genre?.contains("soundtrack", true) == true ||
                            it.name.contains("soundtrack", true)
                    }
            "Artist Genres",
            "Album Genres" -> genres = conn.genres()
            "Albums" -> {
                albums = conn.albums("alphabeticalByName", 100)
                moreAlbums = albums.size == 100
            }
            "Artists" -> artists = conn.artists()
            "Playlists" -> playlists = conn.playlists()
            "Server" -> refreshManagement()
        }
        page = target
    }

    fun loadMoreAlbums() = task {
        val next = requireNotNull(client).albums("alphabeticalByName", 100, albums.size)
        albums = albums + next
        moreAlbums = next.size == 100
    }

    fun search(query: String) = task {
        searchResult = requireNotNull(client).search(query)
        page = "Search"
        selectedAlbum = null
        selectedGroup = null
        selectedPlaylist = null
    }

    fun openArtist(artist: Artist) = task {
        pushScreen()
        val conn = requireNotNull(client)
        moreAlbums = false
        groups =
            if ("sparrowEditions" in capabilities) SparrowClient(conn).albumGroups(artist.id)
            else emptyList()
        albums =
            if (groups.isEmpty()) conn.artist(artist.id).album
            else {
                val sparrow = SparrowClient(conn)
                groups.mapNotNull { sparrow.albumGroup(it.id).album }
            }
        groups = emptyList()
        page = artist.name
        selectedAlbum = null
        selectedGroup = null
        selectedPlaylist = null
    }

    fun openAlbum(album: Album) = task {
        pushScreen()
        val conn = requireNotNull(client)
        selectedGroup =
            if ("sparrowEditions" in capabilities && album.sparrowAlbumGroupId != null) {
                SparrowClient(conn).albumGroup(requireNotNull(album.sparrowAlbumGroupId))
            } else if ("sparrowEditions" in capabilities && album.artistId != null) {
                val sparrow = SparrowClient(conn)
                val candidates =
                    sparrow.albumGroups(requireNotNull(album.artistId)).filter {
                        it.name == album.name
                    }
                candidates
                    .map { sparrow.albumGroup(it.id) }
                    .firstOrNull { group -> group.edition.any { it.id == album.id } }
            } else null
        selectedAlbum = selectedGroup?.album ?: conn.album(album.id)
        selectedPlaylist = null
        page = "Album"
    }

    fun openGroup(group: AlbumGroupSummary) = task {
        pushScreen()
        selectedGroup = SparrowClient(requireNotNull(client)).albumGroup(group.id)
        selectedAlbum = selectedGroup?.album
        selectedPlaylist = null
        page = "Album"
    }

    fun chooseEdition(edition: Album) = task {
        selectedAlbum = requireNotNull(client).album(edition.id)
    }

    fun preferEdition() = task {
        val group = requireNotNull(selectedGroup)
        val album = requireNotNull(selectedAlbum)
        val sparrow = SparrowClient(requireNotNull(client))
        sparrow.preferEdition(group.id, album.id)
        selectedGroup = sparrow.albumGroup(group.id)
    }

    fun openPlaylist(list: Playlist) = task {
        pushScreen()
        selectedPlaylist = requireNotNull(client).playlist(list.id)
        selectedAlbum = null
        selectedGroup = null
        page = "Playlist"
    }

    fun openGenre(genre: Genre) = task {
        pushScreen()
        tracks = requireNotNull(client).genreTracks(genre.value)
        page = "Genre: ${genre.value}"
    }

    fun toggleSort() {
        descending = !descending
    }

    fun toggleShuffle() {
        shuffle = !shuffle
    }

    fun cycleRepeat() {
        repeatMode = (repeatMode + 1) % 3
    }

    fun rateCurrent(rating: Int) = task {
        val track = current ?: return@task
        requireNotNull(client).rate(track.id, rating)
        queue = queue.map { if (it.id == track.id) it.copy(userRating = rating) else it }
    }

    fun playMix(album: Album) = task {
        val conn = requireNotNull(client)
        val songs = resolvedAlbum(conn, album).song
        val similar =
            if (songs.isNotEmpty() && "sonicSimilarity" in capabilities) {
                try {
                    conn.similarTracks(songs.first().id)
                } catch (e: SubsonicException) {
                    emptyList()
                }
            } else emptyList()
        play((songs + similar).distinctBy { it.id })
    }

    fun playAlbums(items: List<Album>, random: Boolean = false, enqueue: Boolean = false) = task {
        val conn = requireNotNull(client)
        val songs =
            (if (random) items.shuffled() else items).flatMap { resolvedAlbum(conn, it).song }
        if (enqueue) append(songs) else play(songs)
    }

    private suspend fun resolvedAlbum(conn: OpenSubsonicClient, album: Album): Album {
        val groupId = album.sparrowAlbumGroupId
        return if (groupId != null && "sparrowEditions" in capabilities)
            SparrowClient(conn).albumGroup(groupId).album ?: conn.album(album.id)
        else conn.album(album.id)
    }

    fun playArtists(items: List<Artist>, random: Boolean = false, enqueue: Boolean = false) = task {
        val conn = requireNotNull(client)
        val songs =
            (if (random) items.shuffled() else items).flatMap { artist ->
                if ("sparrowEditions" in capabilities) {
                    val sparrow = SparrowClient(conn)
                    sparrow.albumGroups(artist.id).flatMap {
                        sparrow.albumGroup(it.id).album?.song.orEmpty()
                    }
                } else conn.artist(artist.id).album.flatMap { conn.album(it.id).song }
            }
        if (enqueue) append(songs) else play(songs)
    }

    fun append(tracks: List<Track>) = playback {
        if (tracks.isEmpty()) return@playback
        queue = queue + tracks
        dirty = true
        persistQueue()
    }

    fun play(tracks: List<Track>, start: Int = 0) = playback {
        if (tracks.isEmpty()) return@playback
        queue = tracks.toList()
        index = start.coerceIn(queue.indices)
        position = 0
        startCurrent()
    }

    private suspend fun startCurrent() {
        val track = current ?: return
        audio.load(requireNotNull(client), track, position)
        audio.volume(volume)
        loaded = true
        playing = true
        listenedMs = 0
        submitted = false
        playStarted = Clock.System.now().toEpochMilliseconds()
        dirty = true
        persistQueue()
    }

    fun togglePlayback() = playback {
        if (current == null) return@playback
        if (!loaded) startCurrent()
        else {
            audio.pause(playing)
            playing = !playing
            dirty = true
            persistQueue()
        }
    }

    fun next() = playback { advance(false) }

    private suspend fun advance(automatic: Boolean) {
        if (automatic && repeatMode == 2 && current != null) {
            position = 0
            startCurrent()
            return
        }
        if (index < queue.lastIndex || repeatMode == 1 && queue.isNotEmpty()) {
            if (index == queue.lastIndex) index = 0
            else {
                if (shuffle) {
                    val candidate = (index + 1..queue.lastIndex).random()
                    queue =
                        queue.toMutableList().apply {
                            val next = removeAt(candidate)
                            add(index + 1, next)
                        }
                }
                index++
            }
            position = 0
            startCurrent()
        } else if (automatic) {
            audio.stop()
            loaded = false
            playing = false
            position = 0
            persistQueue()
        }
    }

    fun previous() = playback {
        if (position > 3000 || index == 0) seekInternal(0)
        else {
            index--
            position = 0
            startCurrent()
        }
    }

    fun seek(ms: Long) = playback { seekInternal(ms) }

    private suspend fun seekInternal(ms: Long) {
        position = ms.coerceIn(0, (current?.duration ?: 0) * 1000L)
        if (loaded) audio.seek(position)
        dirty = true
        persistQueue()
    }

    fun changeVolume(value: Int) {
        volume = value
        if (loaded) playback { audio.volume(value) }
    }

    private suspend fun persistQueue() {
        try {
            save()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = "Could not save the play queue: ${safeError(failure)}"
        }
    }

    private suspend fun save() {
        if (!dirty) return
        client?.saveQueue(queue, index, position, "indexBasedQueue" in capabilities)
        dirty = false
    }

    init {
        scope.launch {
            var ticks = 0
            while (isActive) {
                delay(1000)
                try {
                    if (page == "Server" && scanStatus?.scanning == true && !busy)
                        scanStatus = client?.scanStatus()
                    playbackLock.withLock {
                        if (loaded) {
                            val state = audio.state()
                            val elapsed = state.positionMs - position
                            if (playing && elapsed in 1..2500) listenedMs += elapsed
                            position = state.positionMs
                            playing = !state.paused && !state.ended
                            val track = current
                            if (
                                !submitted &&
                                    track != null &&
                                    listenedMs >= minOf(240_000L, track.duration * 500L) &&
                                    listenedMs > 0
                            ) {
                                client?.scrobble(track.id, playStarted)
                                submitted = true
                                if ("sparrowExperience" in capabilities)
                                    recentPlays =
                                        (listOf(
                                                RecentPlay(
                                                    playStarted,
                                                    track.title,
                                                    track.artist,
                                                    track.album,
                                                    track,
                                                )
                                            ) + recentPlays)
                                            .take(20)
                            }
                            dirty = true
                            if (state.ended) {
                                advance(true)
                            } else if (++ticks % 5 == 0) persistQueue()
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error = safeError(failure)
                    if (failure is IllegalStateException) {
                        playing = false
                        loaded = false
                        runCatching { audio.stop() }
                    }
                }
            }
        }
    }

    private suspend fun refreshManagement() {
        val conn = requireNotNull(client)
        users = conn.users()
        scanStatus = conn.scanStatus()
        librarySettings =
            if ("sparrowManagement" in capabilities) SparrowClient(conn).librarySettings() else null
    }

    fun saveRoots(roots: List<String>) = task {
        librarySettings = SparrowClient(requireNotNull(client)).setLibraryRoots(roots)
    }

    fun scan() = task { scanStatus = requireNotNull(client).startScan() }

    fun refreshServer() = task { refreshManagement() }

    fun createUser(name: String, password: String, email: String) = task {
        requireNotNull(client).createUser(name, password, email)
        refreshManagement()
    }

    fun setAdmin(user: User) = task {
        requireNotNull(client).updateUser(user.username, mapOf("adminRole" to !user.adminRole))
        refreshManagement()
    }

    fun deactivate(user: User) = task {
        requireNotNull(client).deleteUser(user.username)
        refreshManagement()
    }

    suspend fun disconnect() {
        work?.cancelAndJoin()
        playbackLock.withLock {
            try {
                save()
            } finally {
                try {
                    audio.stop()
                } finally {
                    loaded = false
                    playing = false
                    client = null
                    profile = null
                    queue = emptyList()
                    position = 0
                    index = 0
                    dirty = false
                    albums = emptyList()
                    artists = emptyList()
                    playlists = emptyList()
                    groups = emptyList()
                    selectedAlbum = null
                    selectedGroup = null
                    selectedPlaylist = null
                    searchResult = SearchResult()
                    users = emptyList()
                    librarySettings = null
                    scanStatus = null
                    capabilities = emptySet()
                    moreAlbums = false
                    history.clear()
                    mixes = emptyList()
                    recentPlays = emptyList()
                    overview = null
                    tracks = emptyList()
                    genres = emptyList()
                    shuffle = false
                    repeatMode = 0
                }
            }
        }
    }

    suspend fun shutdown() {
        try {
            disconnect()
        } finally {
            audio.close()
            http.close()
        }
    }
}
