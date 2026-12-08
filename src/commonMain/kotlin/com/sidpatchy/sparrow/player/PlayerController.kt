package com.sidpatchy.sparrow.player

import androidx.compose.runtime.*
import com.sidpatchy.sparrow.extensions.*
import com.sidpatchy.sparrow.opensubsonic.*
import io.ktor.client.HttpClient
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class PlayerController(
    private val scope: CoroutineScope,
    private val http: HttpClient,
    private val audio: AudioEngine,
    private val browserOrigin: String? = null,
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
        val artist: Artist?,
        val album: Album?,
        val group: AlbumGroup?,
        val playlist: Playlist?,
        val albums: List<Album>,
        val groups: List<AlbumGroupSummary>,
        val tracks: List<Track>,
        val more: Boolean,
        val returnToPlayer: Boolean = false,
    ) {
        fun bookmark() =
            ScreenBookmark(
                page,
                artist?.id,
                album?.id,
                playlist?.id,
                group?.id,
                if (page == "Albums") albums.size else 0,
                returnToPlayer,
            )
    }

    private val history = mutableStateListOf<Screen>()
    val canGoBack: Boolean
        get() = history.isNotEmpty()

    val navigationDepth: Int
        get() = history.size + history.count { it.returnToPlayer }

    private fun screen() =
        Screen(
            page,
            selectedArtist,
            selectedAlbum,
            selectedGroup,
            selectedPlaylist,
            albums,
            groups,
            tracks,
            moreAlbums,
        )

    private fun pushScreen() {
        history.add(screen())
    }

    fun back() {
        if (busy || history.isEmpty()) return
        applyScreen(history.removeAt(history.lastIndex))
    }

    private fun applyScreen(screen: Screen) {
        page = screen.page
        selectedArtist = screen.artist
        selectedAlbum = screen.album
        selectedGroup = screen.group
        selectedPlaylist = screen.playlist
        albums = screen.albums
        groups = screen.groups
        tracks = screen.tracks
        moreAlbums = screen.more
        if (screen.returnToPlayer && current != null) expanded = true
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

    var selectedArtist by mutableStateOf<Artist?>(null)
        private set

    var selectedGroup by mutableStateOf<AlbumGroup?>(null)
        private set

    var selectedPlaylist by mutableStateOf<Playlist?>(null)
        private set

    var searchResult by mutableStateOf(SearchResult())
        private set

    internal var searchQuery by mutableStateOf("")
    internal var expanded by mutableStateOf(false)
    internal var queueTab by mutableIntStateOf(1)
    internal var sideQueueVisible by mutableStateOf(true)
    internal var remainingTime by mutableStateOf(true)
    private val scrolls = mutableStateMapOf<String, SavedScroll>()

    internal fun scrollKey(slot: String): String =
        "$activeTab:$page:${selectedAlbum?.id ?: selectedArtist?.id ?: selectedPlaylist?.id.orEmpty()}:$slot"

    internal fun savedScroll(key: String): SavedScroll = scrolls[key] ?: SavedScroll()

    internal fun saveScroll(key: String, value: SavedScroll) {
        if (scrolls[key] != value) scrolls[key] = value
    }

    private var sessionStore: PlayerSessionStore? = null
    internal val music = OfflineMusic(scope)
    internal var offline by mutableStateOf(false)
        private set

    private var checkpointing = true
    private var activeSession by mutableStateOf<SavedConnection?>(null)
    internal var savedConnection by mutableStateOf<SavedConnection?>(null)
        private set

    internal var restoring by mutableStateOf(false)
        private set

    internal fun attachPersistence(store: PlayerSessionStore) {
        music.attach(store)
        sessionStore = store
        savedConnection = store.connection()
        restoring = true
        scope.launch {
            snapshotFlow {
                listOf(
                    activeSession,
                    client,
                    offline,
                    queue,
                    index,
                    music.preferences,
                    music.library.sets,
                    music.retry,
                    profile?.downloadRole,
                )
            }
                .collectLatest {
                    val conn = client
                    if (activeSession != null && conn != null)
                        music.reconcile(
                            conn,
                            queue,
                            index,
                            "sparrowDownloadTranscoding" in capabilities,
                            profile?.downloadRole == true,
                            offline,
                        )
                }
        }
        scope.launch {
            snapshotFlow {
                activeSession
                    ?.takeUnless { offline || restoring }
                    ?.let { it to navigationSnapshot() }
            }
                .collectLatest { checkpoint ->
                    if (checkpoint != null) {
                        delay(120)
                        if (checkpointing && activeSession == checkpoint.first)
                            store.saveNavigation(checkpoint.first, checkpoint.second)
                    }
                }
        }
        scope.launch {
            snapshotFlow { activeSession?.let { Triple(it, queue, playbackSnapshot()) } }
                .conflate()
                .collect { checkpoint ->
                    if (checkpointing && checkpoint != null && activeSession == checkpoint.first) {
                        store.savePlayback(checkpoint.first, checkpoint.second, checkpoint.third)
                        delay(300)
                    }
                }
        }
    }

    private fun navigationSnapshot() =
        SavedNavigation(
            activeTab,
            screen().bookmark(),
            history.map { it.bookmark() },
            searchQuery,
            descending,
            expanded,
            queueTab,
            sideQueueVisible,
            remainingTime,
            scrolls.toMap(),
        )

    private fun playbackSnapshot(positionMs: Long = position) =
        SavedPlayback(
            index = index,
            position = positionMs,
            playing = playing,
            volume = volume,
            shuffle = shuffle,
            repeat = repeatMode,
            listenedMs = listenedMs,
            submitted = submitted,
            playStarted = playStarted,
            sleepDeadline = sleepDeadline,
            sleepBoundary = sleepBoundary,
        )

    internal fun persistNow() {
        val identity = activeSession ?: return
        val store = sessionStore ?: return
        if (!offline && !restoring) store.saveNavigation(identity, navigationSnapshot())
        val exact = if (playing) playbackClock.projectedPosition().toLong() else position
        store.savePlayback(
            identity,
            queue,
            playbackSnapshot(exact.coerceIn(0, (current?.duration ?: 0) * 1000L)),
        )
    }

    var queue by mutableStateOf(listOf<Track>())
        private set

    var index by mutableIntStateOf(0)
        private set

    var position by mutableLongStateOf(0)
        private set

    var playing by mutableStateOf(false)
        private set

    internal var shortcutBlocked = false
    internal var searchFocused = false
    internal var dialogOpen = false
    internal var keyboardNavigation = false
    internal val playbackShortcutEnabled: Boolean
        get() =
            current != null &&
                client != null &&
                !restoring &&
                !shortcutBlocked &&
                !dialogOpen &&
                !searchFocused &&
                !keyboardNavigation

    internal var sleepDeadline by mutableLongStateOf(0)
        private set

    internal var sleepBoundary by mutableStateOf("")
        private set

    internal val canSleepAtAlbumEnd: Boolean
        get() =
            !shuffle &&
                repeatMode != 2 &&
                current?.albumId != null &&
                queue.getOrNull(index + 1)?.albumId == current?.albumId

    internal fun sleepTimer(minutes: Int = 0, boundary: String = "") {
        sleepDeadline =
            if (minutes > 0) Clock.System.now().toEpochMilliseconds() + minutes * 60_000L else 0
        sleepBoundary = boundary
        persistNow()
    }

    internal fun adjustSleepTimer(minutes: Int) {
        if (sleepDeadline == 0L) return
        sleepDeadline =
            maxOf(Clock.System.now().toEpochMilliseconds(), sleepDeadline + minutes * 60_000L)
        persistNow()
    }

    internal var playbackClock by mutableStateOf(PlaybackClock())
        private set

    private fun updatePlaybackClock(running: Boolean = false, discontinuity: Boolean = true) {
        playbackClock =
            PlaybackClock(
                position,
                running,
                playbackClock.revision + if (discontinuity) 1 else 0,
            )
    }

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
    internal var localQuality by mutableStateOf<DownloadQuality?>(null)
        private set

    private var resumePending = false
    private var dirty = false
    private var listenedMs = 0L
    private var submitted = false
    private var playStarted = 0L
    private var work: Job? = null
    private val playbackLock = Mutex()
    private val queueSaveLock = Mutex()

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
            updatePlaybackClock()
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
        connectForLogin(
            OpenSubsonicClient(
                url,
                http,
                if (apiKey) Credentials.ApiKey(secret) else Credentials.Password(username, secret),
            ),
            username,
        )
    }

    private suspend fun supportsBrowserSession(connection: OpenSubsonicClient): Boolean {
        if (connection.baseUrl != browserOrigin) return false
        return try {
            connection.extensions().any { it.name == "sparrowWebSession" }
        } catch (_: SubsonicException) {
            false
        } catch (failure: HttpFailure) {
            if (failure.status == 404) false else throw failure
        }
    }

    private suspend fun connectForLogin(connection: OpenSubsonicClient, username: String) {
        if (supportsBrowserSession(connection)) {
            val sessionUser = SparrowClient(connection).createBrowserSession()
            connect(
                OpenSubsonicClient(
                    connection.baseUrl,
                    http,
                    Credentials.CookieSession(sessionUser),
                ),
                sessionUser,
            )
        } else connect(connection, username, rememberSecret = true)
    }

    fun restoreLastSession() = task {
        val saved = savedConnection
        try {
            if (
                saved != null &&
                    activeSession == null &&
                    !sessionStore?.media(saved)?.copies.isNullOrEmpty()
            ) {
                offline = true
                music.open(saved)
                client =
                    OpenSubsonicClient(
                        saved.server,
                        http,
                        Credentials.CookieSession(saved.username),
                    )
                profile = User(saved.username)
                activeTab = "Downloads"
                page = "Downloads"
                restoreLocalSession(saved, PlayQueue())
                activeSession = saved
                restoring = false
            }
            if (browserOrigin != null) {
                if (!restoreBrowserSession() && offline) requireSignIn()
            } else {
                if (saved == null) return@task
                val secret = sessionStore?.credential(saved)
                if (secret == null) {
                    if (offline) error = "Playing saved music. Sign in again to reconnect."
                    return@task
                }
                val credentials =
                    when (saved.credentialKind) {
                        "password" -> Credentials.Password(saved.username, secret)
                        "legacyPassword" -> Credentials.LegacyPassword(saved.username, secret)
                        "apiKey" -> Credentials.ApiKey(secret)
                        else -> return@task
                    }
                connect(OpenSubsonicClient(saved.server, http, credentials), saved.username)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!offline || !unreachable(e)) {
                if (offline && (e is SubsonicException || e is HttpFailure)) requireSignIn()
                throw e
            }
        } finally {
            restoring = false
        }
    }

    private fun unreachable(e: Exception) =
        e is TransportUnavailable || e is HttpFailure && e.status in 502..504

    internal fun reconnect() {
        if (offline) {
            if (browserOrigin == null && savedConnection != null)
                scope.launch {
                    val saved = savedConnection ?: return@launch
                    if (sessionStore?.credential(saved) == null) requireSignIn()
                    else restoreLastSession()
                }
            else restoreLastSession()
        }
    }

    private suspend fun requireSignIn() {
        persistNow()
        activeSession = null
        audio.stop()
        loaded = false
        playing = false
        client = null
        profile = null
        offline = false
        updatePlaybackClock()
    }

    private suspend fun restoreBrowserSession(): Boolean {
        val origin = browserOrigin ?: return false
        val connection = OpenSubsonicClient(origin, http, Credentials.CookieSession())
        if (!supportsBrowserSession(connection)) return false
        val username =
            try {
                SparrowClient(connection).browserSession()
            } catch (failure: SubsonicException) {
                if (failure.code == 40 || failure.code == 44) return false
                throw failure
            }
        connect(OpenSubsonicClient(origin, http, Credentials.CookieSession(username)), username)
        return true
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
                            connectForLogin(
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

    private suspend fun connect(
        connection: OpenSubsonicClient,
        username: String,
        rememberSecret: Boolean = false,
    ) {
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
        val credentials = connection.credentials
        val identity =
            SavedConnection(
                connection.baseUrl,
                user.username,
                when (credentials) {
                    is Credentials.Password -> "password"
                    is Credentials.LegacyPassword -> "legacyPassword"
                    is Credentials.ApiKey -> "apiKey"
                    is Credentials.CookieSession -> "cookie"
                    else -> ""
                },
            )
        restoring = true
        val reconnecting = offline && activeSession == identity
        try {
            if (offline && !reconnecting) requireSignIn()
            music.open(identity)
            offline = false
            profile = user
            capabilities = extensions
            albums = recent
            selectedAlbum = null
            selectedArtist = null
            selectedGroup = null
            selectedPlaylist = null
            groups = emptyList()
            moreAlbums = false
            if (!reconnecting) {
                queue = saved.entry
                index =
                    (saved.currentIndex ?: queue.indexOfFirst { it.id == saved.current }).coerceIn(
                        0,
                        (queue.size - 1).coerceAtLeast(0),
                    )
                position = saved.position.coerceAtLeast(0)
                updatePlaybackClock()
                dirty = false
            }
            client = connection
            page = "Home"
            activeTab = "Home"
            history.clear()
            refreshHome(connection)
            if (reconnecting) sessionStore?.navigation(identity)?.let { restoreNavigation(it) }
            else restoreLocalSession(identity, saved)
            activeSession = identity
            savedConnection = identity
            sessionStore?.rememberConnection(identity)
            persistNow()
            if (rememberSecret && browserOrigin == null) {
                val secret =
                    when (credentials) {
                        is Credentials.Password -> credentials.password
                        is Credentials.LegacyPassword -> credentials.password
                        is Credentials.ApiKey -> credentials.key
                        else -> null
                    }
                if (secret != null) sessionStore?.rememberCredential(identity, secret)
            }
        } finally {
            restoring = false
        }
    }

    private suspend fun restoreLocalSession(identity: SavedConnection, serverQueue: PlayQueue) {
        val store = sessionStore ?: return
        val checkpoint = store.playback(identity)
        val savedQueue = store.queue(identity)
        if (checkpoint != null) {
            volume = checkpoint.volume.coerceIn(0, 100)
            shuffle = checkpoint.shuffle
            repeatMode = checkpoint.repeat.coerceIn(0, 2)
            if (savedQueue != null && savedQueue.signature == checkpoint.queueSignature) {
                // Prefer the local queue only for this exact server/listener. Refresh its
                // metadata from the server when the ordered IDs still match.
                queue =
                    if (serverQueue.entry.map { it.id } == savedQueue.tracks.map { it.id })
                        serverQueue.entry
                    else savedQueue.tracks
                index = checkpoint.index.coerceIn(0, (queue.size - 1).coerceAtLeast(0))
                position = checkpoint.position.coerceIn(0, (current?.duration ?: 0) * 1000L)
                listenedMs = checkpoint.listenedMs
                submitted = checkpoint.submitted
                playStarted = checkpoint.playStarted
                resumePending = playStarted > 0
                sleepDeadline = checkpoint.sleepDeadline
                sleepBoundary = checkpoint.sleepBoundary
                dirty = true
                updatePlaybackClock()
            }
        }
        store.navigation(identity)?.let {
            if (!offline) restoreNavigation(it)
            else {
                expanded = it.expanded && current != null
                queueTab = it.queueTab.coerceIn(0, 1)
                scrolls.putAll(it.scrolls)
            }
        }
        val timerExpired =
            sleepDeadline > 0 && sleepDeadline <= Clock.System.now().toEpochMilliseconds()
        if (timerExpired) sleepDeadline = 0
        if (
            checkpoint?.playing == true &&
                !timerExpired &&
                savedQueue?.signature == checkpoint.queueSignature &&
                current != null
        ) {
            try {
                startCurrent(resume = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Browsers may reject autoplay after a reload. Keep the exact queue and
                // position ready for the first explicit Play gesture.
                audio.stop()
                loaded = false
                playing = false
                position = checkpoint.position.coerceIn(0, (current?.duration ?: 0) * 1000L)
                updatePlaybackClock()
            }
        }
    }

    private suspend fun restoreNavigation(saved: SavedNavigation) {
        val home = screen()
        searchQuery = saved.search
        descending = saved.descending
        expanded = saved.expanded && current != null
        queueTab = saved.queueTab.coerceIn(0, 2)
        sideQueueVisible = saved.sideQueueVisible
        remainingTime = saved.remaining
        scrolls.clear()
        scrolls.putAll(saved.scrolls)
        val restored = mutableListOf<Screen>()
        for (bookmark in saved.history + saved.screen) {
            try {
                restoreScreen(bookmark)
                restored.add(screen().copy(returnToPlayer = bookmark.returnToPlayer))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A removed album or unavailable server feature can invalidate a saved route.
                // Return to its nearest surviving parent, retaining the playback session.
                break
            }
        }
        history.clear()
        if (restored.isEmpty()) {
            applyScreen(home)
            activeTab = "Home"
        } else {
            applyScreen(restored.last())
            history.addAll(restored.dropLast(1))
            activeTab = saved.tab
        }
        expanded = saved.expanded && current != null
    }

    private suspend fun restoreScreen(bookmark: ScreenBookmark) {
        val conn = requireNotNull(client)
        when {
            bookmark.albumId != null ->
                showAlbum(conn.album(bookmark.albumId), exactEdition = true, push = false)
            bookmark.artistId != null -> showArtist(conn.artist(bookmark.artistId))
            bookmark.playlistId != null -> showPlaylist(bookmark.playlistId)
            bookmark.groupId != null -> {
                selectedGroup = SparrowClient(conn).albumGroup(bookmark.groupId)
                selectedAlbum = selectedGroup?.album
                selectedArtist = null
                selectedPlaylist = null
                page = "Album"
            }
            else -> {
                showPage(bookmark.page)
                if (bookmark.page == "Albums") {
                    while (moreAlbums && albums.size < bookmark.albumCount) loadNextAlbums()
                }
            }
        }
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
        val tab = target in listOf("Home", "Library", "Search", "Downloads", "Settings")
        if (!tab) pushScreen()
        showPage(target)
        if (tab) {
            activeTab = target
            history.clear()
        }
    }

    private suspend fun showPage(target: String) {
        val conn = requireNotNull(client)
        if (offline) {
            page =
                if (
                    target in
                        setOf(
                            "Settings",
                            "Appearance",
                            "Downloads & Cache",
                            "Playback",
                            "Account",
                            "Source",
                            "About",
                        )
                )
                    target
                else "Downloads"
        } else {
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
                }
                "Artists" -> artists = conn.artists()
                "Playlists" -> playlists = conn.playlists()
                "Search" ->
                    searchResult =
                        if (searchQuery.isBlank()) SearchResult() else conn.search(searchQuery)
                "Server" -> refreshManagement()
                else ->
                    if (target.startsWith("Genre: "))
                        tracks = conn.genreTracks(target.removePrefix("Genre: "))
            }
            page = target
        }
        selectedAlbum = null
        selectedArtist = null
        selectedGroup = null
        selectedPlaylist = null
        groups = emptyList()
        moreAlbums = !offline && target == "Albums" && albums.size == 100
    }

    fun loadMoreAlbums() = task {
        loadNextAlbums()
    }

    private suspend fun loadNextAlbums() {
        val next = requireNotNull(client).albums("alphabeticalByName", 100, albums.size)
        albums = albums + next
        moreAlbums = next.size == 100
    }

    fun search(query: String) = task {
        searchQuery = query
        searchResult = requireNotNull(client).search(query)
        page = "Search"
        selectedArtist = null
        selectedAlbum = null
        selectedGroup = null
        selectedPlaylist = null
    }

    fun openArtist(artist: Artist) = task {
        pushScreen()
        showArtist(artist)
    }

    internal fun openAlbumArtist(id: String) = task {
        val artist = requireNotNull(client).artist(id)
        pushScreen()
        showArtist(artist)
    }

    private suspend fun showArtist(artist: Artist) {
        val conn = requireNotNull(client)
        moreAlbums = false
        page = artist.name
        selectedArtist = artist
        selectedAlbum = null
        selectedGroup = null
        selectedPlaylist = null
        albums = emptyList()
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
    }

    fun openAlbum(album: Album) = task {
        showAlbum(album)
    }

    fun openTrackAlbum(track: Track) = task {
        val id = track.albumId ?: return@task
        showAlbum(requireNotNull(client).album(id), exactEdition = true)
    }

    internal fun openPlayingAlbum(track: Track) = task {
        val id = track.albumId ?: return@task
        val album = requireNotNull(client).album(id)
        val previous = screen().copy(returnToPlayer = true)
        showAlbum(album, exactEdition = true, push = false)
        history.add(previous)
        expanded = false
    }

    internal fun openPlayingArtist(track: Track) = task {
        val conn = requireNotNull(client)
        val id =
            track.artistId
                ?: track.albumId
                    ?.let { conn.album(it) }
                    ?.takeIf { it.artist == track.artist }
                    ?.artistId
        val artist =
            id?.let { conn.artist(it) }
                ?: conn.artists().singleOrNull { it.name == track.artist }
                ?: throw IllegalStateException("Artist unavailable")
        val previous = screen().copy(returnToPlayer = true)
        showArtist(artist)
        history.add(previous)
        expanded = false
    }

    private suspend fun showAlbum(
        album: Album,
        exactEdition: Boolean = false,
        push: Boolean = true,
    ) {
        if (push) pushScreen()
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
        selectedAlbum = if (exactEdition) album else selectedGroup?.album ?: conn.album(album.id)
        selectedArtist = null
        selectedPlaylist = null
        page = "Album"
    }

    fun openGroup(group: AlbumGroupSummary) = task {
        pushScreen()
        selectedGroup = SparrowClient(requireNotNull(client)).albumGroup(group.id)
        selectedAlbum = selectedGroup?.album
        selectedArtist = null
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
        showPlaylist(list.id)
    }

    private suspend fun showPlaylist(id: String) {
        selectedPlaylist = requireNotNull(client).playlist(id)
        selectedArtist = null
        selectedAlbum = null
        selectedGroup = null
        page = "Playlist"
    }

    internal fun savePlaylist(
        name: String,
        entries: List<Track>,
        id: String? = null,
        done: () -> Unit,
    ) = task {
        val conn = requireNotNull(client)
        if (id == null) conn.createPlaylist(name.trim(), entries)
        else conn.addToPlaylist(id, entries)
        done()
        playlists = conn.playlists()
        if (selectedPlaylist?.id == id && id != null) selectedPlaylist = conn.playlist(id)
        overview = overview?.copy(playlists = playlists.size)
    }

    fun openGenre(genre: Genre) = task {
        pushScreen()
        showPage("Genre: ${genre.value}")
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
        scope.launch { persistQueue() }
    }

    fun play(tracks: List<Track>, start: Int = 0) = playback {
        if (tracks.isEmpty()) return@playback
        queue = tracks.toList()
        index = start.coerceIn(queue.indices)
        position = 0
        startCurrent()
    }

    internal fun clearPlayQueue() = playback {
        audio.stop()
        queue = emptyList()
        index = 0
        position = 0
        loaded = false
        playing = false
        resumePending = false
        listenedMs = 0
        submitted = false
        playStarted = 0
        updatePlaybackClock()
        dirty = true
        sleepTimer()
        scope.launch { persistQueue() }
    }

    fun jumpToQueue(target: Int): Job {
        val entries = queue
        return playback {
            if (queue === entries && target in queue.indices) {
                index = target
                position = 0
                startCurrent()
            }
        }
    }

    private suspend fun startCurrent(resume: Boolean = false) {
        val track = current ?: return
        updatePlaybackClock()
        audio.volume(volume)
        val local = music.source(track)
        localQuality = if (local == null) null else music.library.copies[track.id]?.quality
        check(local != null || !offline) { "${track.title} is not available offline" }
        audio.load(requireNotNull(client), track, position, local)
        loaded = true
        playing = true
        val state = audio.state()
        position = state.positionMs
        updatePlaybackClock(!state.buffering && !state.paused && !state.ended)
        if (!resume || playStarted == 0L) {
            listenedMs = 0
            submitted = false
            playStarted = Clock.System.now().toEpochMilliseconds()
        }
        resumePending = false
        dirty = true
        scope.launch { persistQueue() }
    }

    fun togglePlayback() = playback {
        if (current == null) return@playback
        if (!loaded) startCurrent(resume = resumePending)
        else {
            audio.pause(playing)
            val state = audio.state()
            position = state.positionMs.coerceAtLeast(0)
            playing = !playing
            updatePlaybackClock(playing && !state.buffering)
            dirty = true
            scope.launch { persistQueue() }
        }
    }

    fun next() = playback { advance(false) }

    private suspend fun advance(automatic: Boolean, pauseAfter: Boolean = false) {
        val stopAfter =
            pauseAfter ||
                (automatic &&
                    (sleepBoundary == "track" ||
                        sleepBoundary == "album" &&
                            (shuffle ||
                                repeatMode == 2 ||
                                queue.getOrNull(index + 1)?.albumId != current?.albumId ||
                                index == queue.lastIndex)))
        if (automatic && repeatMode == 2 && current != null) {
            position = 0
            if (!stopAfter) startCurrent()
        } else if (index < queue.lastIndex || repeatMode == 1 && queue.isNotEmpty()) {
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
            if (!stopAfter) startCurrent()
        } else if (automatic) {
            position = 0
            if (!stopAfter) {
                audio.stop()
                loaded = false
                playing = false
                updatePlaybackClock()
                dirty = true
                scope.launch { persistQueue() }
            }
        }
        if (stopAfter) {
            // Prepare the next queue entry for a later Play gesture without loading audio.
            audio.stop()
            loaded = false
            playing = false
            resumePending = false
            listenedMs = 0
            submitted = false
            playStarted = 0
            updatePlaybackClock()
            dirty = true
            sleepTimer()
            scope.launch { persistQueue() }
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

    fun seek(ms: Long): Job {
        val track = current?.id
        val queueIndex = index
        return playback {
            if (current?.id == track && index == queueIndex) seekInternal(ms)
        }
    }

    private suspend fun seekInternal(ms: Long) {
        position = ms.coerceIn(0, (current?.duration ?: 0) * 1000L)
        updatePlaybackClock()
        if (loaded) {
            audio.seek(position)
            val state = audio.state()
            position = state.positionMs.coerceAtLeast(0)
            updatePlaybackClock(playing && !state.buffering && !state.paused && !state.ended)
        }
        dirty = true
        scope.launch { persistQueue() }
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
            if (unreachable(failure) && music.library.copies.isNotEmpty()) offline = true
            else error = "Could not save the play queue: ${safeError(failure)}"
        }
    }

    private suspend fun save() = queueSaveLock.withLock {
        if (!dirty || offline) return@withLock
        val connection = client
        // New playback samples and queue changes can arrive during a network request.
        // Clear the current dirty flag before sending, so those changes stay pending.
        dirty = false
        try {
            connection?.saveQueue(queue, index, position, "indexBasedQueue" in capabilities)
        } catch (failure: Exception) {
            if (client == connection) dirty = true
            throw failure
        }
    }

    init {
        scope.launch {
            while (isActive) {
                delay(1000)
                if (page == "Server" && scanStatus?.scanning == true && !busy) {
                    try {
                        scanStatus = client?.scanStatus()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        error = safeError(failure)
                    }
                }
            }
        }
        scope.launch {
            while (isActive) {
                delay(5.seconds)
                if (loaded && dirty) persistQueue()
            }
        }
        scope.launch {
            while (isActive) {
                delay(100)
                try {
                    playbackLock.withLock {
                        if (loaded) {
                            val state = audio.state()
                            val elapsed = state.positionMs - position
                            if (playing && elapsed in 1..2500) listenedMs += elapsed
                            if (position != state.positionMs) dirty = true
                            position = state.positionMs
                            playing = !state.paused && !state.ended
                            updatePlaybackClock(playing && !state.buffering, discontinuity = false)
                            val track = current
                            if (
                                !submitted &&
                                    track != null &&
                                    listenedMs >= minOf(240_000L, track.duration * 500L) &&
                                    listenedMs > 0
                            ) {
                                submitted = true
                                val connection = client
                                val started = playStarted
                                scope.launch {
                                    try {
                                        if (offline) {
                                            music.listened(track.id, started)
                                            return@launch
                                        }
                                        connection?.scrobble(track.id, started)
                                        if (
                                            client == connection &&
                                                "sparrowExperience" in capabilities
                                        )
                                            recentPlays =
                                                (listOf(
                                                        RecentPlay(
                                                            started,
                                                            track.title,
                                                            track.artist,
                                                            track.album,
                                                            track,
                                                        )
                                                    ) + recentPlays)
                                                    .sortedByDescending { it.playedAt }
                                                    .take(20)
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (failure: Exception) {
                                        if (client == connection) {
                                            if (unreachable(failure))
                                                music.listened(track.id, started)
                                            else {
                                                if (playStarted == started) submitted = false
                                                error = safeError(failure)
                                            }
                                        }
                                    }
                                }
                            }
                            if (
                                sleepDeadline > 0 &&
                                    sleepDeadline <= Clock.System.now().toEpochMilliseconds()
                            ) {
                                if (state.ended) advance(true, pauseAfter = true)
                                else {
                                    if (playing) audio.pause(true)
                                    playing = false
                                    updatePlaybackClock()
                                    dirty = true
                                    sleepTimer()
                                    scope.launch { persistQueue() }
                                }
                            } else if (state.ended) {
                                advance(true)
                            }
                        } else if (
                            !restoring &&
                                sleepDeadline > 0 &&
                                sleepDeadline <= Clock.System.now().toEpochMilliseconds()
                        ) {
                            sleepTimer()
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error = safeError(failure)
                    if (failure is IllegalStateException) {
                        playing = false
                        loaded = false
                        updatePlaybackClock()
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

    fun setDownloadRole(user: User) = task {
        requireNotNull(client)
            .updateUser(user.username, mapOf("downloadRole" to !user.downloadRole))
        refreshManagement()
        if (user.username == profile?.username)
            profile = users.first { it.username == user.username }
    }

    fun deactivate(user: User) = task {
        requireNotNull(client).deleteUser(user.username)
        refreshManagement()
    }

    suspend fun disconnect() {
        work?.cancelAndJoin()
        playbackLock.withLock {
            val session = client?.takeIf {
                savedConnection?.credentialKind == "cookie" &&
                    it.credentials is Credentials.CookieSession
            }
            if (session != null) {
                try {
                    save()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // An expired session can still be signed out.
                }
                try {
                    SparrowClient(session).endBrowserSession()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error = safeError(failure)
                    return@withLock
                }
            }
            try {
                if (session == null) save()
            } finally {
                val identity = activeSession
                activeSession = null
                music.close(clear = true)
                offline = false
                try {
                    audio.stop()
                } finally {
                    if (identity != null) sessionStore?.forget(identity)
                    savedConnection = null
                    loaded = false
                    resumePending = false
                    playing = false
                    client = null
                    profile = null
                    queue = emptyList()
                    position = 0
                    updatePlaybackClock()
                    index = 0
                    dirty = false
                    albums = emptyList()
                    artists = emptyList()
                    playlists = emptyList()
                    groups = emptyList()
                    selectedAlbum = null
                    selectedArtist = null
                    selectedGroup = null
                    selectedPlaylist = null
                    searchResult = SearchResult()
                    searchQuery = ""
                    expanded = false
                    queueTab = 1
                    sideQueueVisible = true
                    remainingTime = true
                    scrolls.clear()
                    descending = false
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
                    sleepDeadline = 0
                    sleepBoundary = ""
                    volume = 80
                }
            }
        }
    }

    suspend fun shutdown() {
        checkpointing = false
        music.close(clear = false)
        try {
            work?.cancelAndJoin()
            playbackLock.withLock {
                if (loaded) {
                    try {
                        val state = audio.state()
                        position = state.positionMs.coerceAtLeast(0)
                        playing = !state.paused && !state.ended
                        dirty = true
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Retain the last confirmed cursor if the device has already closed.
                    }
                    updatePlaybackClock()
                }
                // Closing is not signing out. Capture the live position before stopping
                // the engine, and keep the local state and keyring entry for relaunch.
                persistNow()
                try {
                    save()
                } finally {
                    audio.stop()
                }
            }
        } finally {
            audio.close()
            http.close()
        }
    }
}
