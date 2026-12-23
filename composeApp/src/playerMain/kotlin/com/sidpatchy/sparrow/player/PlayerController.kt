package com.sidpatchy.sparrow.player

import androidx.compose.runtime.*
import com.sidpatchy.sparrow.extensions.*
import com.sidpatchy.sparrow.opensubsonic.*
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

class PlayerController(
    private val scope: CoroutineScope,
    private val http: HttpClient,
    private val audio: AudioEngine,
    private val browserOrigin: String? = null,
    internal val browserSessionsAllowed: Boolean = true,
    diagnosticsPlatform: String = "desktop",
    diagnosticsBuild: String = "0.1.0",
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

    internal var home by mutableStateOf(SavedHome())
        private set
    internal var recentlyAdded by mutableStateOf(emptyList<Album>())
        private set
    internal var listeningCollection by mutableStateOf<ListeningCollection?>(null)
        private set

    var tracks by mutableStateOf(listOf<Track>())
        private set

    var genres by mutableStateOf(listOf<Genre>())
        private set

    var shuffle by mutableStateOf(false)
        private set

    var repeatMode by mutableIntStateOf(0)
        private set

    internal var queueEndAction by mutableStateOf(QueueEndAction.Radio)
        private set
    internal var queueFinished by mutableStateOf(false)
        private set
    internal var queueEndMessage by mutableStateOf<String?>(null)
        private set
    internal var continuationStart by mutableStateOf<Int?>(null)
        private set
    internal var continuationKind by mutableStateOf<QueueEndAction?>(null)
        private set
    internal var loadingContinuation by mutableStateOf<QueueEndAction?>(null)
        private set
    private var continuationFetch: Job? = null
    private var queueListening by mutableStateOf(emptyList<SonicPlayedTrack>())
    private var playNextThrough by mutableStateOf<Int?>(null)
    internal val queueRadioAvailable
        get() = !offline && "sparrowSonicDiscovery" in capabilities
    internal val stationFeedbackAvailable get() = "sparrowRadioPresets" in capabilities
    internal val personalMixes get() = "sparrowPersonalMixes" in capabilities
    internal val radioPresets
        get() = when {
            personalMixes -> RadioStation.Mixes + RadioStation.Presets
            offline -> RadioStation.Presets
            stationFeedbackAvailable -> RadioStation.Presets
            "sparrowCustomRadio" in capabilities -> listOf(RadioStation.Explore)
            else -> emptyList()
        }
    internal val mixChoices get() = (home.savedStations + radioPresets + RadioStation.Personal).distinctBy { it.key }
    internal val pinnedMixes get() = home.pinned.mapNotNull { key -> mixChoices.find { it.key == key } }
    internal val personalStation get() = mixChoices.first { it.key == "personal" }
    internal val instantMixes get() = (listOf(personalStation) + pinnedMixes +
        mixChoices.filter { it.key == home.defaultKey }).distinctBy(RadioStation::key)
    internal fun prepareMix(key: String, enabled: Boolean) = updateHome {
        it.copy(skipPreparation = if (enabled) it.skipPreparation - key else it.skipPreparation + key)
    }
    private var launchAction: Job? = null
    internal fun launchMix(key: String) {
        launchAction?.cancel()
        if (activeSession == null && savedConnection == null) return
        launchAction = scope.launch {
            val owner = activeSession ?: savedConnection ?: return@launch
            val selected = withTimeoutOrNull(30.seconds) {
                snapshotFlow {
                    val target = if (key == "default") home.defaultKey else key
                    val choice = mixChoices.find { it.key == target }
                    val connected = activeSession
                    if (connected?.username == owner.username && connected.server == owner.server &&
                        connected.serverId == owner.serverId && !restoring &&
                        (queueRadioAvailable || choice != null && cachedStationTracks(choice).isNotEmpty())) target else null
                }.first { it != null }
            } ?: return@launch
            if (mixChoices.any { it.key == selected }) instantPlay(selected)
        }
    }
    internal fun instantPlay(key: String = home.defaultKey) {
        val mix = mixChoices.find { it.key == key } ?: personalStation
        if (currentStation?.key == mix.key && !queueFinished &&
            (playing || loaded || !offline || current?.let(::canPlayFromCache) == true)) {
            if (!playing) togglePlayback()
        } else startStation(mix)
    }
    internal val offlineQueueMs: Long
        get() {
            if (queueFinished) return 0
            val ready = queue.asSequence().drop(index.coerceAtLeast(0)).takeWhile(::canPlayFromCache)
                .sumOf { it.duration * 1000L }
            return (ready - position).coerceAtLeast(0)
        }
    internal val canResumeCachedQueue
        get() = !queueFinished && queue.asSequence().drop(index.coerceAtLeast(0)).any(::canPlayFromCache)
    private val inQueueContinuation
        get() = continuationStart?.let { index >= it } == true
    private val sleepPreventsContinuation
        get() = sleepBoundary.isNotEmpty() || sleepDeadline in 1..Clock.System.now().toEpochMilliseconds()

    internal var radioActive by mutableStateOf(false)
        private set
    private var radioBatch by mutableStateOf<SonicRadioBatch?>(null)
    private var station by mutableStateOf<RadioStation?>(null)
    private var stationReasons by mutableStateOf<Map<String, String>>(emptyMap())
    internal val currentStation get() = station?.takeIf { continuationStart == null || inQueueContinuation }
    internal fun recommendationReason(track: Track): String? = when (stationReasons[track.id]) {
        "recentRotation" -> "You've played this track recently."
        "longUnheard" -> "You played this track before, but it hasn't appeared in your history in at least six months."
        "rarelyPlayed" -> "This track rarely appears in your listening history."
        else -> null
    }

    private fun rememberStationReasons(batch: SonicRadioBatch?) {
        if (batch == null || batch.reason.isEmpty()) return
        stationReasons = (stationReasons + batch.reason.associate { it.trackId to it.kind })
            .entries.toList().takeLast(100).associate { it.key to it.value }
    }
    internal var startingStation by mutableStateOf<RadioStation?>(null)
        private set
    internal var stationStartIssue by mutableStateOf<String?>(null)
        private set
    private var stationRequest: Job? = null
    private data class RadioUndo(val queue: List<Track>, val checkpoint: SavedPlayback, val session: String,
                                 val id: String = Uuid.random().toString())
    private var radioUndo by mutableStateOf<RadioUndo?>(null)
    internal val canUndoRadio get() = radioUndo?.session == listeningSession
    private var radioFetch: Job? = null
    private var waitingForRadio = false
    private var pendingRefill by mutableStateOf<SavedRadioRefill?>(null)
    internal var radioIssue by mutableStateOf<String?>(null)
        private set
    private val heard = mutableListOf<SonicPlayedTrack>()
    private val stationHeard = mutableListOf<SonicPlayedTrack>()
    private var lastRecordedPlay = 0L
    private var listeningHistory: ListeningHistory? = null
    private var listeningPass: ListeningPass? = null
    private var listeningSession = Uuid.random().toString()
    private var shuffledQueue = false
    private val heardEntries = mutableMapOf<Int, String>()
    private var pausedSelectionSource: String? = null
    private val queuedEngine = audio as? QueuedAudioEngine
    internal val adaptiveFadesAvailable get() = queuedEngine?.supportsAdaptiveFades == true
    private var nextAudioToken = 0L
    private var queuedAudio by mutableStateOf<QueuedEntry?>(null)

    private data class NextSelection(
        val index: Int,
        val trackId: String,
        val randomized: Boolean,
        val connection: OpenSubsonicClient,
        val offline: Boolean,
        val quality: DownloadQuality,
        val availableQuality: DownloadQuality?,
    )

    private data class QueuedEntry(
        val selection: NextSelection,
        val source: CachedSource?,
        val token: Long,
        val outgoingEnvelope: List<Float>?,
        val incomingEnvelope: List<Float>?,
        val fadesEnabled: Boolean,
        val fadeMs: Long,
    )
    private val queueSource get() = when {
        radioActive && (continuationStart == null || inQueueContinuation) -> "radio"
        continuationKind == QueueEndAction.Radio && inQueueContinuation -> "radio"
        continuationKind == QueueEndAction.Shuffle && inQueueContinuation -> "shuffle"
        shuffle || shuffledQueue -> "shuffle"
        else -> "queue"
    }

    private fun beginListening(state: AudioState, source: String) {
        val track = current ?: return
        listeningPass = listeningHistory?.let {
            val stationId = radioBatch?.stationId.takeIf { continuationStart == null || inQueueContinuation }
            ListeningPass(track, listeningSession, source, stationId, state)
        }
    }

    private fun selectionSource(target: Int) =
        if (target <= index && heardEntries[target] == queue[target].id) "replay" else "manual"

    private fun finishListening(action: String) {
        val event = listeningPass?.finish(action)
        listeningPass = null
        val history = listeningHistory
        if (event != null && history != null) {
            heardEntries[index] = event.trackId
            history.record(event)
            scope.launch { flushListening(history) }
        }
    }

    private suspend fun sampleListening() {
        val pass = listeningPass ?: return
        if (loaded) try {
            pass.sample(audio.state())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The stopped or disconnected device may no longer have a cursor.
        }
    }

    private suspend fun flushListening(history: ListeningHistory? = listeningHistory) {
        if (history == null) return
        history.flush {
            val active = activeSession
            client?.takeIf {
                !offline && !restoring && listeningHistory === history &&
                    "sparrowTasteProfile" in capabilities && active?.server == history.owner.server &&
                    active.serverId == history.owner.serverId && active.username == history.owner.username
            }
        }
    }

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
        val moreTracks: Boolean = false,
    ) {
        fun bookmark() =
            ScreenBookmark(
                page,
                artist?.id,
                album?.id,
                playlist?.id,
                group?.id,
                returnToPlayer,
            )
    }

    private data class TabStack(val screen: Screen, val history: List<Screen>)

    // Inactive tabs retain their destination and back stack for this session.
    private val tabStacks = mutableMapOf<String, TabStack>()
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
            moreTracks = moreTracks,
        )

    private fun pushScreen() {
        history.add(screen())
    }

    private fun updateSavedScreens(update: (Screen) -> Screen) {
        history.indices.forEach { index -> history[index] = update(history[index]) }
        for (entry in tabStacks.entries) {
            val stack = entry.value
            entry.setValue(TabStack(update(stack.screen), stack.history.map(update)))
        }
    }

    fun back() {
        if (busy || history.isEmpty()) return
        applyScreen(history.removeAt(history.lastIndex))
    }

    private fun applyScreen(screen: Screen) {
        debugLog.navigation(screen.page)
        page = screen.page
        selectedArtist = screen.artist
        selectedAlbum = screen.album
        selectedGroup = screen.group
        selectedPlaylist = screen.playlist
        albums = screen.albums
        groups = screen.groups
        tracks = screen.tracks
        moreAlbums = screen.more
        moreTracks = screen.moreTracks
        if (screen.returnToPlayer && current != null) expanded = true
    }

    var albums by mutableStateOf(listOf<Album>())
        private set

    var moreAlbums by mutableStateOf(false)
        private set

    var moreTracks by mutableStateOf(false)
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
    internal var remainingTime by mutableStateOf(true)

    private var sessionStore: PlayerSessionStore? = null
    internal val debugLog = PlayerDebugLog().also { it.observe(http) }
    internal val diagnostics = PlayerDiagnostics(scope, debugLog, diagnosticsPlatform,
        diagnosticsBuild.filter { it.isLetterOrDigit() && it.code < 128 || it in "._+ -" }.take(80).ifBlank { "0.1.0" })
    internal val music = OfflineMusic(scope, audio.supportsOggOpus, debugLog)
    internal var offline by mutableStateOf(false)
        private set

    private var checkpointing = true
    private var activeSession by mutableStateOf<SavedConnection?>(null)
    internal var savedConnection by mutableStateOf<SavedConnection?>(null)
        private set

    internal val localConnection: Boolean
        get() = client?.baseUrl?.let { isLocalRoute(it, savedConnection) } == true

    private val playbackQuality: DownloadQuality
        get() {
            val prefs = music.preferences
            val requested = if (localConnection) prefs.localPlaybackQuality else prefs.remotePlaybackQuality
            val cap = profile?.maxBitRate ?: 0
            if (cap <= 0) return requested
            return if (requested.format == "original") DownloadQuality("mp3", minOf(cap, 320))
            else requested.copy(kbps = minOf(requested.kbps, cap))
        }

    internal val nativeClient: Boolean
        get() = browserOrigin == null

    internal var sourceSettings by mutableStateOf<SourceSettings?>(null)
        private set

    private val preferenceSyncLock = Mutex()
    private var preferenceSyncJob: Job? = null
    internal var preferenceSyncStatus by mutableStateOf("")
        private set

    internal var restoring by mutableStateOf(false)
        private set
    internal var connectionUnavailable by mutableStateOf(false)
        private set

    internal fun attachPersistence(store: PlayerSessionStore) {
        debugLog.attach(store, scope)
        music.attach(store)
        sessionStore = store
        savedConnection = store.connection()
        diagnostics.attach(
            store,
            identity = {
                (activeSession ?: savedConnection.takeIf { restoring })?.takeIf { it.serverId.isNotBlank() }
                    ?.let { SavedConnection(it.server, it.username, serverId = it.serverId) }
            },
            connection = {
                client?.takeIf { activeSession != null && !restoring && !offline && !busy &&
                    (!playing || !deferTransfers) && "sparrowDiagnostics" in capabilities }
            },
            route = {
                when {
                    offline -> "offline"
                    client == null -> "unknown"
                    localConnection -> "local"
                    else -> "remote"
                }
            },
        )
        music.onPreferencesChanged = { old, value ->
            val identity = activeSession
            if (identity != null && value.syncPreferences) {
                val changed =
                    value.sharedValues().filter { (name, new) -> old.sharedValues()[name] != new }
                store.savePendingPreferences(identity, store.pendingPreferences(identity) + changed)
                if (!offline && (changed.isNotEmpty() || !old.syncPreferences)) {
                    preferenceSyncJob?.cancel()
                    preferenceSyncJob = scope.launch {
                        delay(300)
                        syncPreferences()
                    }
                }
            } else if (identity != null && !value.syncPreferences) {
                preferenceSyncJob?.cancel()
                store.savePendingPreferences(identity, emptyMap())
            }
        }
        restoring = true
        scope.launch {
            snapshotFlow {
                listOf(
                    activeSession,
                    client,
                    offline,
                    deferTransfers,
                    playbackQuality,
                    "sparrowDownloadTranscoding" in capabilities,
                    "sparrowManagedDownloads" in capabilities,
                    "songLyrics" in capabilities,
                    "sparrowExperience" in capabilities,
                    music.preferences.upcomingMinutes,
                    music.preferences.cacheMiB,
                    music.preferences.prepareMixes,
                    home.skipPreparation,
                    music.preferences.pauseTransfers,
                    music.preferences.unmeteredOnly,
                    music.retry,
                    profile?.downloadRole,
                )
            }
                .collectLatest {
                    val conn = client
                    if (activeSession != null && conn != null) {
                        // Finish the current file before reconsidering queue edits or cursor changes.
                        snapshotFlow {
                            Triple(queue to index, music.library.radioReserve to music.library.mixes,
                                position / 60_000 to music.library.sets)
                        }.conflate().collect { (selection, reserve, window) ->
                            val (entries, cursor) = selection
                            music.reconcile(
                                conn,
                                entries,
                                cursor,
                                playbackQuality,
                                "sparrowDownloadTranscoding" in capabilities,
                                profile?.downloadRole == true,
                                offline,
                                deferTransfers,
                                playing && localQuality == null,
                                managed = "sparrowManagedDownloads" in capabilities,
                                songLyrics = "songLyrics" in capabilities,
                                waveforms = "sparrowExperience" in capabilities,
                                positionMs = position,
                                skippedMixes = home.skipPreparation,
                            ) { queue === entries && index == cursor && music.library.sets == window.second &&
                                music.library.radioReserve == reserve.first &&
                                music.library.mixes == reserve.second }
                        }
                    }
                }
        }
        scope.launch {
            snapshotFlow {
                activeSession
                    ?.takeUnless { restoring }
                    ?.let { Triple(it, navigationSnapshot(), offline) }
            }
                .collectLatest { checkpoint ->
                    if (checkpoint != null) {
                        delay(120)
                        if (checkpointing && activeSession == checkpoint.first)
                            store.saveNavigation(
                                checkpoint.first,
                                checkpoint.second,
                                checkpoint.third,
                            )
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
        scope.launch {
            snapshotFlow { listeningCollection?.let { Triple(it, index, position / 30_000) } }
                .collect { if (it != null && loaded) rememberCollection() }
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
            remainingTime,
        )

    private fun playbackSnapshot(positionMs: Long = position) =
        SavedPlayback(
            index = index,
            position = positionMs,
            playing = playing && !waitingForRadio,
            volume = volume,
            shuffle = shuffle,
            repeat = repeatMode,
            listenedMs = listenedMs,
            submitted = submitted,
            playStarted = playStarted,
            sleepDeadline = sleepDeadline,
            sleepBoundary = sleepBoundary,
            queueEndAction = queueEndAction,
            queueFinished = queueFinished,
            queueListening = queueListening,
            continuationStart = continuationStart,
            continuationKind = continuationKind,
            playNextThrough = playNextThrough,
            station = station,
            stationId = radioBatch?.stationId,
            stationRevision = radioBatch?.revision,
            stationReasons = stationReasons,
            radioRefill = pendingRefill,
            stationHeard = stationHeard.toList(),
            collection = listeningCollection,
            displacedId = radioUndo?.id,
            shuffledQueue = shuffledQueue,
        )

    internal fun persistNow() {
        val identity = activeSession ?: return
        val store = sessionStore ?: return
        if (!restoring) store.saveNavigation(identity, navigationSnapshot(), offline)
        val exact = if (playing) playbackClock.projectedPosition().toLong() else position
        rememberCollection(exact)
        store.savePlayback(
            identity,
            queue,
            playbackSnapshot(exact.coerceIn(0, (current?.duration ?: 0) * 1000L)),
        )
    }

    internal fun browserPageHidden() {
        debugLog.persist()
        persistNow()
        val history = listeningHistory ?: return
        val event = listeningPass?.finish("stop")
        listeningPass = null
        if (event != null) {
            sessionStore?.saveClosingListen(history.owner, event)
            history.record(event)
        }
        scope.launch { flushListening(history) }
    }

    internal fun browserPageShown() = playback {
        if (loaded && listeningPass == null) beginListening(audio.state(), queueSource)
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
    internal var dialogOpen by mutableStateOf(false)
    internal var keyboardNavigation = false

    internal fun collapsePlayerOnEscape(): Boolean {
        if (!expanded || shortcutBlocked || dialogOpen || error != null) return false
        expanded = false
        return true
    }

    internal val playbackShortcutEnabled: Boolean
        get() =
            (current != null || music.preferences.playWhenEmpty) &&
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
        playback { setSleepTimer(minutes, boundary) }
    }

    private fun setSleepTimer(minutes: Int = 0, boundary: String = "") {
        sleepDeadline =
            if (minutes > 0) Clock.System.now().toEpochMilliseconds() + minutes * 60_000L else 0
        sleepBoundary = boundary
        persistNow()
    }

    internal fun adjustSleepTimer(minutes: Int) {
        playback {
            if (sleepDeadline == 0L) return@playback
            sleepDeadline =
                maxOf(Clock.System.now().toEpochMilliseconds(), sleepDeadline + minutes * 60_000L)
            persistNow()
        }
    }

    internal var playbackClock by mutableStateOf(PlaybackClock())
        private set
    // An explicit seek ends lyric browsing; pause, buffering and resume do not.
    internal var seekRevision by mutableLongStateOf(0L)
        private set

    private fun updatePlaybackClock(running: Boolean = false, discontinuity: Boolean = true) {
        if (!running && !discontinuity && !playbackClock.running && playbackClock.positionMs == position) return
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

    internal var metadataRefreshStarting by mutableStateOf(false)
        private set

    // Only follow a portrait scan started in this session outside Server settings.
    private var portraitScanStartedAt: Long? = null

    private fun ScanStatus.isPortraitScan() = operation == "metadata" && startedAt == portraitScanStartedAt

    internal val findingArtistPortraits
        get() = scanStatus?.let { it.scanning && it.isPortraitScan() } == true

    // The server reports only its latest job. Another job can start between
    // polls, in which case our portrait scan has already finished.
    private fun ScanStatus.metadataRefreshEnded(next: ScanStatus) =
        scanning && operation == "metadata" && (!next.scanning || isPortraitScan() && !next.isPortraitScan())

    internal var scanSettings by mutableStateOf<com.sidpatchy.sparrow.extensions.ScanSettings?>(null)
        private set

    internal var sonicStatus by mutableStateOf<SonicAnalysisStatus?>(null)
        private set
    internal var sonicFailures by mutableStateOf<List<SonicAnalysisFailure>>(emptyList())
        private set

    internal var plexImportStatus by
        mutableStateOf<com.sidpatchy.sparrow.extensions.PlexImportStatus?>(null)
    internal val waveformCache =
        mutableStateMapOf<String, com.sidpatchy.sparrow.extensions.Waveform>()

    val current: Track?
        get() = queue.getOrNull(index)

    private var loaded = false
        set(value) {
            field = value
            if (!value) {
                playbackPathTrack = null
                deferTransfers = false
            }
        }

    private var deferTransfers by mutableStateOf(false)
    private var steadyPlaybackMs = 0L
    private var awaitingAudioProgress = false
    private var lastBuffering = false
    private var stalledSince: TimeMark? = null
    private var bufferingSince: TimeMark? = null
    private var bufferingReported = false
    private var stalledBufferedAhead = 0L
    private var recoveryAttempts = 0
    private var recoveredPlaybackMs = 0L

    internal var localQuality by mutableStateOf<DownloadQuality?>(null)
        private set

    internal var streamQuality by mutableStateOf<DownloadQuality?>(null)
        private set

    internal var playbackLocalRoute by mutableStateOf<Boolean?>(null)
        private set

    internal var playbackPathTrack by mutableStateOf<String?>(null)
        private set

    internal var playbackOutput by mutableStateOf<String?>(null)
        private set

    internal var metadataTarget by mutableStateOf<MetadataTarget?>(null)

    internal val canEditMetadata: Boolean
        get() = !offline && profile?.adminRole == true && "sparrowMetadata" in capabilities

    internal val canFixMetadataMatch: Boolean
        get() = canEditMetadata && "sparrowMetadataEditor" in capabilities

    internal fun refreshMetadata(editedAlbumId: String? = null) = task { reloadMetadata(editedAlbumId) }

    private suspend fun reloadMetadata(editedAlbumId: String? = null, portraitsOnly: Boolean = false) {
        val conn = requireNotNull(client)
        // Portraits get new artwork IDs. Keep unrelated album images and themes cached.
        if (!portraitsOnly) music.invalidateBrowsingArtwork()
        artists = conn.artists()
        val updatedArtists = artists.associateBy { it.id }
        updatePortraits(updatedArtists)
        if (portraitsOnly) {
            scope.launch {
                if (client === conn && !offline) music.refreshSavedPortraits(conn, updatedArtists)
            }
            return
        }
        if (page !in serverSettingsPages) selectedArtist?.let { showArtist(it) }
        val selectedId = selectedAlbum?.id?.takeIf { page !in serverSettingsPages }
        val updatedAlbums = coroutineScope {
            listOfNotNull(selectedId, current?.albumId, editedAlbumId).distinct()
                .map { id -> async { conn.album(id) } }.awaitAll().associateBy { it.id }
        }
        val album = updatedAlbums[selectedId]
        if (album != null) showAlbum(album, exactEdition = true, push = false)
        val updatedTracks = updatedAlbums.values.flatMap { it.song }.associateBy { it.id }
        fun track(old: Track) = updatedTracks[old.id]?.copy(userRating = old.userRating, starred = old.starred) ?: old
        fun summary(old: Album) = updatedAlbums[old.id]?.copy(
            song = old.song.map(::track), userRating = old.userRating, starred = old.starred,
        ) ?: old
        albums = albums.map(::summary)
        tracks = tracks.map(::track)
        selectedPlaylist = selectedPlaylist?.let { it.copy(entry = it.entry.map(::track)) }
        searchResult = searchResult.copy(
            artist = searchResult.artist.map { updatedArtists[it.id] ?: it },
            album = searchResult.album.map(::summary),
            song = searchResult.song.map(::track),
        )
        if (updatedTracks.isNotEmpty()) {
            val updatedQueue = queue.map(::track)
            if (updatedQueue != queue) {
                queue = updatedQueue
                requestQueueSave()
            }
        }
        music.refreshSavedAlbums(conn)
    }

    // Tab stacks hold detailed Artist and Album objects. Keep their tracks, ratings
    // and navigation intact when only the portrait reference has changed.
    private fun updatePortraits(byId: Map<String, Artist>) {
        fun album(old: Album): Album {
            val artist = byId[old.artistId] ?: return old
            return if (artist.coverArt == old.sparrowArtistCoverArt) old
                else old.copy(sparrowArtistCoverArt = artist.coverArt)
        }
        fun artist(old: Artist): Artist {
            val latest = byId[old.id] ?: return old
            return old.copy(coverArt = latest.coverArt, album = old.album.map(::album))
        }
        fun group(old: AlbumGroup) = old.copy(album = old.album?.let(::album), edition = old.edition.map(::album))
        selectedArtist = selectedArtist?.let(::artist)
        selectedAlbum = selectedAlbum?.let(::album)
        selectedGroup = selectedGroup?.let(::group)
        albums = albums.map(::album)
        recentlyAdded = recentlyAdded.map(::album)
        searchResult = searchResult.copy(artist = searchResult.artist.map(::artist), album = searchResult.album.map(::album))
        updateSavedScreens { screen ->
            screen.copy(
                artist = screen.artist?.let(::artist),
                album = screen.album?.let(::album),
                group = screen.group?.let(::group),
                albums = screen.albums.map(::album),
            )
        }
    }

    private var resumePending = false
    private var dirty = false
    private var listenedMs = 0L
    private var submitted = false
    private var playStarted = 0L
    private var work: Job? = null
    private val playbackLock = Mutex()
    private val queueSaveLock = Mutex()
    private val queueSaveRequests = Channel<Unit>(Channel.CONFLATED)
    internal var queueSyncMessage by mutableStateOf<String?>(null)
        private set

    private fun safeError(failure: Throwable): String =
        when (failure) {
            is TransportUnavailable -> "Couldn't reach your server. Check the connection and try again."
            is SubsonicException,
            is HttpFailure,
            is IllegalArgumentException,
            is IllegalStateException -> failure.message ?: "Request failed"
            else -> "Unable to complete request (${failure::class.simpleName})"
        }

    private var searching by mutableStateOf(false)
    internal val blockingBusy get() = busy && !searching
    private var taskGeneration = 0L

    private fun task(search: Boolean = false, block: suspend () -> Unit) {
        if (blockingBusy) return
        val previous = work?.takeIf { searching }
        previous?.cancel()
        val generation = ++taskGeneration
        busy = true
        searching = search
        error = null
        work = scope.launch {
            try {
                previous?.join()
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                debugLog.incident(
                    if (unreachable(failure) || failure is HttpRequestTimeoutException) "request"
                    else if (failure is SubsonicException || failure is HttpFailure || failure is IllegalArgumentException) null
                    else "exception",
                    "Player operation failed: ${diagnosticExceptionName(failure)}",
                )
                if (
                    !offline &&
                        client != null &&
                        unreachable(failure) &&
                        music.library.copies.isNotEmpty()
                )
                    enterOffline()
                else error = safeError(failure)
            } finally {
                if (taskGeneration == generation) {
                    busy = false
                    searching = false
                    deviceCode = null
                    deviceVerificationUrl = null
                }
            }
        }
    }

    private fun playback(block: suspend () -> Unit) = scope.launch {
        try {
            playbackLock.withLock {
                if (loaded && queuedAudio != null) adoptQueuedAudio(audio.state())
                block()
                prepareFollowingTrack()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            debugLog.incident("playback", "Player playback failed: ${diagnosticExceptionName(failure)}")
            error = safeError(failure)
            finishListening("stop")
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

    private fun endpointClient(url: String, credentials: Credentials) =
        OpenSubsonicClient(url, http, credentials, allowInsecureLan = true)

    fun login(url: String, username: String, secret: String, apiKey: Boolean) = task {
        connectForLogin(
            endpointClient(
                url,
                if (apiKey) Credentials.ApiKey(secret) else Credentials.Password(username, secret),
            ),
            username,
        )
    }

    suspend fun setupRequired(url: String): Boolean {
        val api = SparrowClient(endpointClient(url, Credentials.CookieSession()))
        return api.setupRequired()
    }

    fun setupServer(url: String, code: String, username: String, password: String) = task {
        val connection = endpointClient(url, Credentials.Password(username.trim(), password))
        SparrowClient(connection).completeSetup(code.trim(), username.trim(), password)
        connectForLogin(connection, username.trim())
        showTab("Settings", restore = false)
        pushScreen()
        showPage("Server")
    }

    private suspend fun supportsBrowserSession(connection: OpenSubsonicClient): Boolean {
        if (!browserSessionsAllowed || connection.baseUrl != browserOrigin) return false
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
                endpointClient(
                    connection.baseUrl,
                    Credentials.CookieSession(sessionUser),
                ),
                sessionUser,
            )
        } else connect(connection, username, rememberSecret = true)
    }

    fun restoreLastSession() = task {
        val saved = savedConnection
        connectionUnavailable = false
        if (client == null) restoring = true
        try {
            if (
                saved != null &&
                    activeSession == null &&
                    (!nativeClient || MediaFiles.available()) &&
                    (!sessionStore?.media(saved)?.copies.isNullOrEmpty() ||
                        sessionStore?.home(saved)?.plays?.isNotEmpty() == true)
            ) {
                offline = true
                music.open(saved)
                home = sessionStore?.home(saved) ?: SavedHome()
                client =
                    endpointClient(
                        saved.server,
                        Credentials.CookieSession(saved.username),
                    )
                profile = User(saved.username)
                capabilities = buildSet {
                    if (saved.tasteProfile) add("sparrowTasteProfile")
                    if (saved.personalMixes) add("sparrowPersonalMixes")
                }
                listeningHistory = if (saved.tasteProfile) ListeningHistory(saved, sessionStore) else null
                activeTab = "Home"
                showPage("Home")
                restoreLocalSession(saved, PlayQueue())
                activeSession = saved
                restoring = false
            }
            if (browserOrigin != null) {
                if (!restoreBrowserSessionWithRetry() && offline) requireSignIn()
            } else {
                if (saved == null) return@task
                val secret = sessionStore?.credential(saved)
                if (secret == null) {
                    if (offline) error = "Playing saved music. Sign in again to reconnect."
                    return@task
                }
                val credentials = saved.credentials(secret) ?: return@task
                val initial = endpointClient(saved.server, credentials)
                connect(preferredRoute(initial, saved), saved.username, identityHint = saved)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (browserOrigin != null && client == null && unreachable(e)) {
                connectionUnavailable = true
            } else if (!offline || !unreachable(e)) {
                if (offline && (e is SubsonicException || e is HttpFailure)) requireSignIn()
                throw e
            }
        } finally {
            restoring = false
        }
    }

    internal fun signInManually() {
        connectionUnavailable = false
        error = null
    }

    private fun SavedConnection.credentials(secret: String): Credentials? =
        when (credentialKind) {
            "password" -> Credentials.Password(username, secret)
            "legacyPassword" -> Credentials.LegacyPassword(username, secret)
            "apiKey" -> Credentials.ApiKey(secret)
            else -> null
        }

    private fun unreachable(e: Exception) =
        e is TransportUnavailable || e is HttpFailure && e.status in 502..504

    private suspend fun routeIdentity(url: String): String? {
        if (url.isBlank()) return null
        return try {
            withTimeout(2500) {
                SparrowClient(endpointClient(url, Credentials.ApiKey(""))).serverIdentity().id
            }
        } catch (_: TimeoutCancellationException) {
            null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun verifiedRoute(url: String, id: String): Boolean =
        id.isNotBlank() && routeIdentity(url) == id

    private suspend fun preferredRoute(
        connection: OpenSubsonicClient,
        identity: SavedConnection,
        routes: List<String> = identity.routeCandidates(),
        rejectMismatchedServer: Boolean = false,
    ): OpenSubsonicClient {
        if (!nativeClient || identity.serverId.isBlank()) return connection
        var authFailure: Exception? = null
        for (url in routes) {
            val discovered = routeIdentity(url)
            if (rejectMismatchedServer && discovered != null && discovered != identity.serverId) {
                error("The endpoint belongs to a different server.")
            }
            if (discovered == identity.serverId) {
                val candidate =
                    if (url == connection.baseUrl) connection
                    else endpointClient(url, connection.credentials)
                try {
                    withTimeout(2500) {
                        candidate.ping()
                        // Form POST support is negotiated per client. Don't put an entire
                        // queue in the URL after switching to another verified route.
                        if (candidate !== connection) candidate.extensions()
                    }
                    return candidate
                } catch (_: TimeoutCancellationException) {
                    // Try the next address.
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    authFailure = e
                }
            }
        }
        throw authFailure
            ?: TransportUnavailable(IllegalStateException("No verified endpoint is reachable"))
    }

    internal fun configureRoutes(local: String, remote: String) = task {
        val identity = requireNotNull(savedConnection)
        val current = requireNotNull(client)
        val updated =
            identity.copy(
                localOverride = validEndpoint(local),
                remoteOverride = validEndpoint(remote),
            )
        val overrides = listOf(updated.localOverride, updated.remoteOverride).filter { it.isNotBlank() }.distinct()
        for (url in overrides) {
            endpointClient(url, Credentials.ApiKey(""))
        }
        val connection = if (offline) {
            val credentials = sessionStore?.credential(identity)?.let { identity.credentials(it) }
            checkNotNull(credentials) { "Sign in again to change the connection." }
            endpointClient(identity.server, credentials)
        } else current
        val next = try {
            preferredRoute(connection, updated, overrides.ifEmpty { updated.routeCandidates() }, rejectMismatchedServer = true)
        } catch (failure: TransportUnavailable) {
            throw IllegalStateException("Couldn't reach and verify the selected endpoint. Your connection settings were not changed.", failure)
        }
        for (url in overrides.filter { it != next.baseUrl }) {
            val discovered = routeIdentity(url)
            check(discovered == null || discovered == updated.serverId) { "The endpoint belongs to a different server." }
        }
        if (offline) {
            connect(next, identity.username, identityHint = updated)
            return@task
        }
        savedConnection = updated
        activeSession = updated
        client = next
        sessionStore?.rememberConnection(updated)
    }

    internal fun setAdvertisedRoutes(local: String, remote: String) = task {
        val conn = requireNotNull(client)
        sourceSettings = SparrowClient(conn).setSource(validEndpoint(local), validEndpoint(remote))
        val identity = savedConnection ?: return@task
        val updated =
            identity.copy(
                localEndpoint = sourceSettings?.local.orEmpty(),
                remoteEndpoint = sourceSettings?.remote.orEmpty(),
            )
        savedConnection = updated
        activeSession = updated
        sessionStore?.rememberConnection(updated)
        refreshRoute()
    }

    private suspend fun refreshRoute() {
        var identity = activeSession ?: return
        val conn = client ?: return
        if (offline) return
        if ("sparrowPlayerSettings" in capabilities) {
            val source =
                try {
                    withTimeout(2500) { SparrowClient(conn).sourceSettings() }
                } catch (_: TimeoutCancellationException) {
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            if (
                source != null &&
                    source.id == identity.serverId &&
                    activeSession == identity &&
                    client === conn
            ) {
                sourceSettings = source
                val updated =
                    identity.copy(localEndpoint = source.local, remoteEndpoint = source.remote)
                if (updated != identity) {
                    savedConnection = updated
                    activeSession = updated
                    sessionStore?.rememberConnection(updated)
                    identity = updated
                }
            }
        }
        if (!nativeClient) return
        val next = preferredRoute(conn, identity)
        if (next !== conn && client === conn && activeSession == identity) {
            client = next
        }
    }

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

    private suspend fun requireSignIn() = playbackLock.withLock {
        cancelStationStart()
        finishListening("stop")
        flushListening()
        listeningHistory = null
        cancelQueueContinuation()
        stopRadio()
        heard.clear()
        persistNow()
        activeSession = null
        tabStacks.clear()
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
        val connection = endpointClient(origin, Credentials.CookieSession())
        val username = try {
            withTimeout(8000) {
                if (!supportsBrowserSession(connection)) return@withTimeout null
                try {
                    SparrowClient(connection).browserSession()
                } catch (failure: SubsonicException) {
                    if (failure.code == 40 || failure.code == 44) null else throw failure
                }
            }
        } catch (failure: TimeoutCancellationException) {
            throw TransportUnavailable(failure)
        } ?: return false
        connect(endpointClient(origin, Credentials.CookieSession(username)), username)
        return true
    }

    private suspend fun restoreBrowserSessionWithRetry(): Boolean {
        repeat(3) { attempt ->
            try {
                return restoreBrowserSession()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (!unreachable(failure) || client != null && !offline || attempt == 2) throw failure
                delay((attempt + 1) * 500L)
            }
        }
        return false
    }

    fun loginOidc(url: String) = loginOidc(url, theater = false)

    internal fun loginOidc(url: String, theater: Boolean) = task {
        val sparrow = SparrowClient(endpointClient(url, Credentials.ApiKey("")))
        check(sparrow.oidcStatus().enabled) { "Authentik is not configured on this server" }
        val challenge = if (theater) sparrow.startDevice("Sparrow Theater") else sparrow.startDevice()
        deviceCode = challenge.userCode
        deviceVerificationUrl = if (theater) challenge.verificationUri else challenge.verificationUriComplete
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
                                endpointClient(
                                    url,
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
        initial: OpenSubsonicClient,
        username: String,
        rememberSecret: Boolean = false,
        identityHint: SavedConnection? = null,
    ) {
        val extensions = coroutineScope {
            val ping = async { initial.ping() }
            val capabilities = async {
                try {
                    initial.extensions()
                        .filter { it.name != "sparrowTasteProfile" || 1 in it.versions }
                        .map { it.name }.toSet()
                } catch (e: SubsonicException) {
                    emptySet()
                } catch (e: HttpFailure) {
                    if (e.status == 404) emptySet() else throw e
                }
            }
            ping.await()
            capabilities.await()
        }
        val source =
            if ("sparrowPlayerSettings" in extensions) SparrowClient(initial).sourceSettings()
            else null
        val name = username.ifBlank { initial.tokenUsername() }
        val previous =
            identityHint
                ?: savedConnection?.takeIf {
                    source != null && it.serverId == source.id && it.username == name
                }
        val routeIdentity =
            (previous ?: SavedConnection(initial.baseUrl, name)).copy(
                serverId = source?.id.orEmpty(),
                localEndpoint = source?.local.orEmpty(),
                remoteEndpoint = source?.remote.orEmpty(),
            )
        // Restore and offline route changes already verified and authenticated this client.
        val connection = if (identityHint?.serverId.isNullOrBlank()) preferredRoute(initial, routeIdentity) else initial
        val (user, recent, saved) = coroutineScope {
            val profile = async { connection.user(name) }
            val albums = async { connection.albums() }
            val queue = async {
            try {
                connection.queue("indexBasedQueue" in extensions)
            } catch (e: SubsonicException) {
                if (e.code == 70 || e.code == 0) PlayQueue() else throw e
            }
            }
            Triple(profile.await(), albums.await(), queue.await())
        }
        val credentials = connection.credentials
        val identity =
            routeIdentity.copy(
                username = user.username,
                tasteProfile = "sparrowTasteProfile" in extensions,
                personalMixes = "sparrowPersonalMixes" in extensions,
                credentialKind =
                    when (credentials) {
                        is Credentials.Password -> "password"
                        is Credentials.LegacyPassword -> "legacyPassword"
                        is Credentials.ApiKey -> "apiKey"
                        is Credentials.CookieSession -> "cookie"
                        else -> ""
                    },
            )
        restoring = true
        val reconnecting =
            offline &&
                activeSession?.server == identity.server &&
                activeSession?.serverId == identity.serverId &&
                activeSession?.username == identity.username
        try {
            if (activeSession != null && !reconnecting) requireSignIn()
            if (!reconnecting) {
                scanStatus = null
                portraitScanStartedAt = null
                listeningSession = Uuid.random().toString()
                shuffledQueue = false
                heardEntries.clear()
                pausedSelectionSource = null
            }
            if (!reconnecting || listeningHistory == null || !identity.tasteProfile) {
                listeningPass = null
                listeningHistory = if (identity.tasteProfile) ListeningHistory(identity, sessionStore) else null
            }
            music.open(identity)
            if (!reconnecting) home = sessionStore?.home(identity) ?: SavedHome()
            offline = false
            profile = user
            capabilities = extensions
            sourceSettings = source
            albums = recent
            recentlyAdded = recent
            selectedAlbum = null
            selectedArtist = null
            selectedGroup = null
            selectedPlaylist = null
            groups = emptyList()
            moreAlbums = false
            if (!reconnecting) {
                resetQueueContinuation()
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
            savedConnection = identity
            syncPreferences(connection, identity, connecting = true)
            page = "Home"
            activeTab = "Home"
            history.clear()
            tabStacks.clear()
            val navigation = sessionStore?.navigation(identity)
            val needsHome = navigation == null || "sparrowExperience" !in extensions ||
                (navigation.history + navigation.screen).any { it.page == "Home" }
            if (needsHome) refreshHome(connection)
            else {
                overview = null
            }
            if (reconnecting) navigation?.let { restoreNavigation(it) }
            else restoreLocalSession(identity, saved, navigation)
            // A removed bookmarked item can fall back to Home.
            if (!needsHome && page == "Home") refreshHome(connection)
            activeSession = identity
            scope.launch { music.refreshSavedAlbums(connection) }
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
        scope.launch { flushListening() }
    }

    private suspend fun syncPreferences(
        connection: OpenSubsonicClient? = client,
        listener: SavedConnection? = activeSession,
        connecting: Boolean = false,
    ) = preferenceSyncLock.withLock {
        val conn = connection ?: return@withLock
        val identity = listener ?: return@withLock
        val store = sessionStore ?: return@withLock
        if (
            !music.preferences.syncPreferences ||
                restoring && !connecting ||
                offline ||
                "sparrowPlayerSettings" !in capabilities
        )
            return@withLock
        try {
            val api = SparrowClient(conn)
            var remote = api.playerPreferences()
            val pending = store.pendingPreferences(identity)
            val migration =
                if (!store.hasSyncedPreferences(identity) && !store.hasMigratedPreferences())
                    music.preferences.sharedValues().filter { (key, value) ->
                        key !in remote && value != DevicePreferences().sharedValues()[key]
                    }
                else emptyMap()
            val mixKey = "personalMixes:${identity.serverId}"
            val outgoing = (migration + pending).filterKeys { !it.startsWith("personalMixes:") }.toMutableMap()
            if (personalMixes) pending[mixKey]?.let { outgoing["personalMixes"] = it }
            if (outgoing.isNotEmpty()) remote = api.setPlayerPreferences(outgoing)
            if (
                (!connecting && activeSession != identity) ||
                    client !== conn ||
                    !music.preferences.syncPreferences
            )
                return@withLock
            val latest = store.pendingPreferences(identity)
            val remaining = latest.filter { (key, value) -> outgoing[if (key == mixKey) "personalMixes" else key] != value }
            store.savePendingPreferences(identity, remaining)
            store.markPreferencesSynced(identity)
            store.markPreferencesMigrated()
            if (personalMixes) (remaining[mixKey] ?: remote["personalMixes"])?.let { encoded ->
                val mixes = Json { ignoreUnknownKeys = true }.decodeFromString<MixSettings>(encoded)
                updateHome { it.copy(savedStations = mixes.saved.take(24), pinned = mixes.pinned.distinct().take(6),
                    pinnedPlaylists = mixes.playlists.distinct().take(24), defaultKey = mixes.defaultKey) }
            }
            music.configure(
                music.preferences.withSharedValues(
                    DevicePreferences().sharedValues() + remote + remaining
                ),
                notify = false,
            )
            preferenceSyncStatus = "Synced with your server"
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            preferenceSyncStatus = "Settings will sync when the server is reachable"
        }
    }

    internal var editingPreferences by mutableStateOf<Map<String, String>?>(null)
        private set

    internal var editingPreferenceUser by mutableStateOf<String?>(null)
        private set

    internal fun editServerPreferences(username: String?) = task {
        editingPreferenceUser = username
        editingPreferences =
            DevicePreferences().sharedValues() +
                SparrowClient(requireNotNull(client))
                    .playerPreferences(username, defaults = username == null)
    }

    internal fun saveServerPreferences(values: Map<String, String>) = task {
        val username = editingPreferenceUser
        val previous = editingPreferences.orEmpty()
        SparrowClient(requireNotNull(client))
            .setPlayerPreferences(
                values.filter { (key, value) -> previous[key] != value },
                username,
                defaults = username == null,
            )
        editingPreferences = null
        syncPreferences()
    }

    internal fun closeServerPreferences() {
        editingPreferences = null
    }

    private suspend fun restoreLocalSession(
        identity: SavedConnection,
        serverQueue: PlayQueue,
        navigation: SavedNavigation? =
            sessionStore?.navigation(identity, offline) ?: sessionStore?.navigation(identity),
    ) {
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
                resumePending = playStarted > 0 && !checkpoint.queueFinished
                sleepDeadline = checkpoint.sleepDeadline
                sleepBoundary = checkpoint.sleepBoundary
                queueEndAction = checkpoint.queueEndAction ?: music.preferences.queueEndAction
                queueFinished = checkpoint.queueFinished && queue.isNotEmpty() && index == queue.lastIndex
                queueListening = checkpoint.queueListening
                continuationStart = checkpoint.continuationStart?.takeIf { it in queue.indices }
                continuationKind = checkpoint.continuationKind.takeIf { continuationStart != null }
                playNextThrough = checkpoint.playNextThrough?.takeIf { it > index && it in queue.indices }
                listeningCollection = checkpoint.collection
                shuffledQueue = checkpoint.shuffledQueue
                radioUndo = checkpoint.displacedId?.let { id ->
                    store.displaced(identity)?.takeIf { it.id == id && it.state.index in it.tracks.indices }
                        ?.let { RadioUndo(it.tracks, it.state, listeningSession, it.id) }
                }
                station = checkpoint.station
                stationReasons = checkpoint.stationReasons
                radioBatch = checkpoint.stationId?.let { id ->
                    checkpoint.stationRevision?.let { revision -> SonicRadioBatch(id, revision, emptyList()) }
                }
                radioActive = station != null
                pendingRefill = checkpoint.radioRefill
                stationHeard.clear()
                stationHeard.addAll(checkpoint.stationHeard)
                dirty = true
                updatePlaybackClock()
            }
        }
        navigation?.let { restoreNavigation(it) }
        val timerExpired =
            sleepDeadline > 0 && sleepDeadline <= Clock.System.now().toEpochMilliseconds()
        if (timerExpired) sleepDeadline = 0
        if (
            checkpoint?.playing == true && launchAction?.isActive != true &&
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
        remainingTime = saved.remaining
        val restored = mutableListOf<Screen>()
        for (bookmark in saved.history + saved.screen) {
            try {
                if (home.page == "Home" && bookmark.page == "Home" &&
                    bookmark.artistId == null && bookmark.albumId == null &&
                    bookmark.playlistId == null && bookmark.groupId == null) applyScreen(home)
                else restoreScreen(bookmark)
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
                showAlbum(albumDetails(bookmark.albumId), exactEdition = true, push = false)
            bookmark.artistId != null -> showArtist(artistDetails(bookmark.artistId), detailsLoaded = true)
            bookmark.playlistId != null -> showPlaylist(bookmark.playlistId)
            bookmark.groupId != null && !offline -> {
                selectedGroup = SparrowClient(conn).albumGroup(bookmark.groupId)
                selectedAlbum = selectedGroup?.album
                selectedArtist = null
                selectedPlaylist = null
                page = "Album"
            }
            else -> showPage(bookmark.page)
        }
    }

    private suspend fun refreshHome(conn: OpenSubsonicClient) = coroutineScope {
        if ("sparrowExperience" in capabilities) {
            scope.launch {
                try {
                    val lists = conn.playlists().filter { it.songCount > 0 }.map { it.copy(entry = emptyList()) }
                    if (client === conn) updateHome { it.copy(playlists = lists) }
                } catch (e: CancellationException) { throw e } catch (_: Exception) { /* Keep the saved shelf. */ }
            }
        }
        if (personalMixes && home.selectionDay != today()) refreshSelections()
        if ("sparrowExperience" in capabilities) {
            val sparrow = SparrowClient(conn)
            scope.launch {
                try {
                    val recent = sparrow.recentPlays(100)
                    if (client === conn) mergeRecentPlays(recent)
                } catch (e: CancellationException) { throw e } catch (_: Exception) { /* Keep saved history. */ }
            }
            scope.launch {
                try {
                    val counts = sparrow.libraryOverview()
                    if (client === conn) overview = counts
                } catch (e: CancellationException) { throw e } catch (_: Exception) { /* Try on next visit. */ }
            }
        } else {
            val artistsRequest = async { conn.artists() }
            val playlistsRequest = async { conn.playlists() }
            val genresRequest = async { conn.genres() }
            val status = async { conn.scanStatus() }
            artists = artistsRequest.await()
            playlists = playlistsRequest.await()
            updateHome { it.copy(playlists = playlists.filter { list -> list.songCount > 0 }) }
            genres = genresRequest.await()
            overview =
                LibraryOverview(
                    artists.size,
                    artists.sumOf { it.albumCount },
                    status.await().count.toInt(),
                    genres.size,
                    playlists.size,
                )
        }
    }

    private fun today() = Clock.System.now().toEpochMilliseconds() / 86_400_000

    internal fun refreshSelections() {
        val conn = client ?: return
        scope.launch {
            try {
                val daily = SonicClient(conn).homeAlbums()
                if (client === conn) updateHome { saved ->
                    val keys = daily.shelves.keys.toList()
                    val order = if (saved.selectionDay == today()) keys.sortedBy { it in saved.selections.keys.take(2) } else keys
                    saved.copy(selectionDay = today(), albumAnchor = daily.anchor, selections = order.associateWith { key ->
                        val previous = saved.selections[key].orEmpty().map { it.id }.toSet()
                        daily.shelves[key].orEmpty().sortedBy { it.id in previous }.take(12)
                    })
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { /* Reuse yesterday's choices. */ }
        }
    }

    internal fun playHomePlaylist(list: Playlist, shuffled: Boolean) = task {
        val conn = client ?: return@task
        val full = if (offline) list else conn.playlist(list.id)
        if (client === conn) playPlaylist(full, shuffled = shuffled)
    }

    internal fun dismissResume(resume: CollectionResume) = updateHome { it.copy(collections = it.collections - resume) }

    private fun updateHome(change: (SavedHome) -> SavedHome) {
        val identity = activeSession ?: savedConnection ?: return
        val updated = change(home)
        if (updated == home) return
        home = updated
        sessionStore?.saveHome(identity, updated)
    }

    private fun mergeRecentPlays(plays: List<RecentPlay>, context: Pair<Long, String>? = null) = updateHome { saved ->
        val recent = (plays + saved.plays)
            .distinctBy { Triple(it.playedAt, it.title ?: it.track?.title, it.artist ?: it.track?.artist) }
            .sortedByDescending(RecentPlay::playedAt)
            .take(100).map { it.copy(track = it.track?.copy(sparrowWaveform = null)) }
        val times = recent.mapTo(mutableSetOf(), RecentPlay::playedAt)
        val contexts = if (context == null) saved.playContexts else saved.playContexts + context
        saved.copy(plays = recent, playContexts = contexts.filterKeys { it in times })
    }

    private fun rememberCollection(at: Long = position, completed: Boolean = false) {
        val collection = listeningCollection ?: return
        val track = current ?: return
        if (queueFinished) return
        val entry = if (completed) CollectionResume(collection, queue.first().id, 0, 0, queue.map(Track::id), completed = true)
            else CollectionResume(collection, track.id, index, at, queue.map(Track::id))
        updateHome { it.copy(collections = (listOf(entry) +
            it.collections.filterNot { saved -> saved.collection.key == collection.key }).take(8)) }
    }

    fun navigate(target: String) = task {
        if (target in listOf("Home", "Library", "Search", "Downloads", "Settings")) {
            showTab(target)
        } else {
            pushScreen()
            showPage(target)
        }
    }

    private suspend fun showTab(target: String, restore: Boolean = true) {
        val previousTab = activeTab
        val previous = if (target != previousTab) TabStack(screen(), history.toList()) else null
        // Selecting the already active tab is an explicit return to its root.
        val saved = if (restore && previous != null) tabStacks[target] else null
        // Refresh Music's recent activity on its overview, while retaining any open detail page.
        if (saved != null && !(target == "Home" && saved.screen.page == "Home" && saved.history.isEmpty()))
            applyScreen(saved.screen)
        else showPage(target)
        if (previous != null) tabStacks[previousTab] = previous
        tabStacks.remove(target)
        activeTab = target
        history.clear()
        if (saved != null) history.addAll(saved.history)
    }

    internal fun selectSettingsSection(target: String) = task {
        if (activeTab == "Settings" && page == target) return@task
        showTab("Settings", restore = false)
        if (target != "Settings") {
            pushScreen()
            showPage(target)
        }
    }

    private suspend fun showPage(target: String) {
        debugLog.navigation(target)
        val conn = requireNotNull(client)
        if (offline) {
            val media = music.library
            albums = media.downloadedAlbums
            artists = media.downloadedArtists
            val playable = media.playableTracks
            tracks = if (target == "Favourites") playable.filter { it.ratingValue >= 4 } else playable
            playlists = media.downloadedPlaylists
            overview = LibraryOverview(artists.size, albums.size, playable.size, 0, playlists.size,
                playable.count { it.ratingValue >= 4 })
            page =
                if (
                    target in playerSettingsPages ||
                    target in
                        setOf(
                            "Home",
                            "Recent Plays",
                            "Library",
                            "Albums",
                            "Artists",
                            "Tracks",
                            "Favourites",
                            "Playlists",
                            "Search",
                            "Downloads",
                        )
                )
                    target
                else "Library"
            if (page == "Search") searchResult = localSearch(searchQuery)
        } else {
            when (target) {
                "Home" -> {
                    scope.launch {
                        try {
                            val recent = conn.albums()
                            if (client === conn) recentlyAdded = recent
                        } catch (e: CancellationException) { throw e } catch (_: Exception) { /* Reuse saved albums. */ }
                    }
                    refreshHome(conn)
                }
                "Recent Plays" -> if ("sparrowExperience" in capabilities) mergeRecentPlays(SparrowClient(conn).recentPlays(100))
                "Tracks" -> tracks = conn.tracks()
                "Favourites" -> tracks = conn.starredTracks().filter { it.ratingValue >= 4 }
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
                "Server" -> {
                    check(profile?.adminRole == true) { "Administrator access required." }
                    refreshManagement()
                }
                in serverSettingsPages -> check(profile?.adminRole == true) { "Administrator access required." }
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
        moreTracks = !offline && target == "Tracks" && tracks.size == 100
    }

    fun loadMoreAlbums() = task {
        loadNextAlbums()
    }

    // Counts are secondary: opening Library should never wait behind a stream or a slow API.
    internal suspend fun refreshLibraryCounts() {
        val conn = client ?: return
        if (offline) return
        val previous = overview
        try {
            val counts = if ("sparrowExperience" in capabilities) SparrowClient(conn).libraryOverview() else previous
            if (counts != null && client === conn && !offline && overview === previous) {
                overview = counts
                if (counts.favourites == null) {
                    val count = conn.starredTracks().count { it.ratingValue >= 4 }
                    if (client === conn && !offline && overview == counts) overview = counts.copy(favourites = count)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep the last counts; individual Library destinations report their own errors.
        }
    }

    private suspend fun loadNextAlbums() {
        val next = requireNotNull(client).albums("alphabeticalByName", 100, albums.size)
        albums = albums + next
        moreAlbums = next.size == 100
    }

    fun search(query: String) = task(search = true) {
        if (page != "Search") return@task
        searchQuery = query
        searchResult = if (query.isBlank()) SearchResult()
        else if (offline) localSearch(query) else requireNotNull(client).search(query)
        page = "Search"
        selectedArtist = null
        selectedAlbum = null
        selectedGroup = null
        selectedPlaylist = null
    }

    private fun localSearch(query: String): SearchResult {
        val media = music.library
        return SearchResult(
            media.downloadedArtists.filter {
                it.name.contains(query, ignoreCase = true) ||
                    it.sparrowRomanizedName?.contains(query, ignoreCase = true) == true
            },
            media.downloadedAlbums.filter {
                it.name.contains(query, ignoreCase = true) ||
                    it.artist.contains(query, ignoreCase = true) ||
                    it.sparrowRomanizedArtist?.contains(query, ignoreCase = true) == true
            },
            media.playableTracks.filter {
                it.title.contains(query, ignoreCase = true) ||
                    it.artist.contains(query, ignoreCase = true) ||
                    it.sparrowRomanizedArtist?.contains(query, ignoreCase = true) == true
            },
        )
    }

    private suspend fun albumDetails(id: String): Album =
        if (offline)
            music.library.downloadedAlbums.firstOrNull { it.id == id }
                ?: error("Album is not downloaded")
        else requireNotNull(client).album(id)

    private suspend fun artistDetails(id: String): Artist =
        if (offline)
            music.library.downloadedArtists.firstOrNull { it.id == id }
                ?: error("Artist is not available offline")
        else requireNotNull(client).artist(id)

    internal fun openDownload(set: DownloadSet) = task {
        val entries = if (offline) music.library.ready(set) else set.tracks
        val album = set.albumDetails(entries)
        val playlist = set.playlistDetails(entries)
        when {
            album != null -> {
                pushScreen()
                selectedAlbum = album
                selectedArtist = null
                selectedPlaylist = null
                selectedGroup = null
                page = "Album"
            }
            playlist != null -> {
                pushScreen()
                selectedPlaylist = playlist
                selectedArtist = null
                selectedAlbum = null
                selectedGroup = null
                page = "Playlist"
            }
            else -> play(entries)
        }
    }

    fun openArtist(artist: Artist) = task {
        pushScreen()
        showArtist(artist)
    }

    internal fun openAlbumArtist(id: String) = task {
        val artist = artistDetails(id)
        pushScreen()
        showArtist(artist, detailsLoaded = true)
    }

    private suspend fun showArtist(artist: Artist, detailsLoaded: Boolean = false) {
        debugLog.navigation("Artist")
        val conn = requireNotNull(client)
        moreAlbums = false
        page = artist.name
        selectedArtist = artist
        selectedAlbum = null
        selectedGroup = null
        selectedPlaylist = null
        if (offline) {
            albums = music.library.downloadedAlbums.filter { it.artistId == artist.id }
            groups = emptyList()
            return
        }
        albums = emptyList()
        val includeAlbums = "sparrowAlbumGroupSummaries" in capabilities
        val (details, releases) = coroutineScope {
            val details = async { if (detailsLoaded) artist else conn.artist(artist.id) }
            val releases = async {
                if ("sparrowEditions" in capabilities)
                    SparrowClient(conn).albumGroups(artist.id, includeAlbums)
                else emptyList()
            }
            details.await() to releases.await()
        }
        selectedArtist = details
        page = details.name
        groups = releases
        albums =
            if (groups.isEmpty()) requireNotNull(selectedArtist).album
            else if (includeAlbums) groups.mapNotNull { it.album }
            else {
                val sparrow = SparrowClient(conn)
                groups.chunked(4).flatMap { batch ->
                    coroutineScope { batch.map { async { sparrow.albumGroup(it.id).album } }.awaitAll().filterNotNull() }
                }
            }
        groups = emptyList()
    }

    fun openAlbum(album: Album) = task {
        showAlbum(album)
    }

    fun openTrackAlbum(track: Track) = task {
        val id = track.albumId ?: return@task
        showAlbum(albumDetails(id), exactEdition = true)
    }

    internal fun openPlayingAlbum(track: Track) = task {
        val id = track.albumId ?: return@task
        val album = albumDetails(id)
        val previous = screen().copy(returnToPlayer = true)
        showAlbum(album, exactEdition = true, push = false)
        history.add(previous)
        expanded = false
    }

    internal fun openPlayingArtist(track: Track, fromPlayer: Boolean = true) = task {
        val conn = requireNotNull(client)
        val id =
            track.artistId
                ?: track.albumId
                    ?.let { albumDetails(it) }
                    ?.takeIf { it.artist == track.artist }
                    ?.artistId
        val artist =
            id?.let { artistDetails(it) }
                ?: (if (offline) music.library.downloadedArtists else conn.artists()).singleOrNull {
                    it.name == track.artist
                }
                ?: throw IllegalStateException("Artist unavailable")
        val previous = screen().copy(returnToPlayer = fromPlayer)
        showArtist(artist, detailsLoaded = id != null)
        history.add(previous)
        expanded = false
    }

    private suspend fun showAlbum(
        album: Album,
        exactEdition: Boolean = false,
        push: Boolean = true,
    ) {
        if (push) pushScreen()
        debugLog.navigation("Album")
        val conn = requireNotNull(client)
        selectedGroup =
            if (offline) null
            else if ("sparrowEditions" in capabilities && album.sparrowAlbumGroupId != null) {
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
        selectedAlbum =
            if (exactEdition || offline) album else selectedGroup?.album ?: conn.album(album.id)
        selectedArtist = null
        selectedPlaylist = null
        page = "Album"
    }

    fun openGroup(group: AlbumGroupSummary) = task {
        debugLog.navigation("Album")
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
        debugLog.navigation("Playlist")
        selectedPlaylist =
            if (offline)
                music.library.downloadedPlaylists.firstOrNull { it.id == id }
                    ?: error("Playlist is not downloaded")
            else requireNotNull(client).playlist(id)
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
        if (id != null) {
            val visible = selectedPlaylist?.id == id
            val cached = history.any { it.playlist?.id == id } ||
                tabStacks.values.any { stack ->
                    stack.screen.playlist?.id == id || stack.history.any { it.playlist?.id == id }
                }
            if (visible || cached) {
                val updated = conn.playlist(id)
                if (visible) selectedPlaylist = updated
                updateSavedScreens { screen ->
                    if (screen.playlist?.id == id) screen.copy(playlist = updated) else screen
                }
            }
        }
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
        playback { shuffle = !shuffle }
    }

    fun cycleRepeat() {
        playback {
            repeatMode = (repeatMode + 1) % 3
            if (repeatMode != 0) cancelQueueContinuation()
        }
    }

    fun rateCurrent(rating: Int) {
        current?.let { rateTrack(it, rating) }
    }

    internal fun rateTrack(track: Track, rating: Int) = task {
        requireNotNull(client).rate(track.id, rating)
        overview?.let { counts ->
            val delta = (if (rating >= 4) 1 else 0) - (if (track.ratingValue >= 4) 1 else 0)
            overview = counts.copy(favourites = counts.favourites?.let { (it + delta).coerceAtLeast(0) })
        }
        val rated = track.copy(
            userRating = rating.takeIf { it > 0 },
            starred = if (rating >= 4) track.starred ?: Clock.System.now().toString() else null,
        )
        fun update(items: List<Track>) = items.map {
            if (it.id == track.id) it.copy(userRating = rated.userRating, starred = rated.starred) else it
        }
        fun updateList(items: List<Track>, page: String): List<Track> {
            val updated = update(items)
            if (page != "Favourites") return updated
            return (updated.filter { it.id != track.id } + listOfNotNull(rated.takeIf { rating >= 4 }))
                .sortedBy { it.title }
        }
        fun updateAlbum(album: Album?) = album?.copy(song = update(album.song))
        fun updatePlaylist(playlist: Playlist?) = playlist?.copy(entry = update(playlist.entry))
        queue = update(queue)
        tracks = updateList(tracks, page)
        selectedAlbum = updateAlbum(selectedAlbum)
        selectedPlaylist = updatePlaylist(selectedPlaylist)
        selectedGroup = selectedGroup?.let { it.copy(album = updateAlbum(it.album)) }
        searchResult = searchResult.copy(song = update(searchResult.song))
        fun updateScreen(screen: Screen) =
            screen.copy(
                tracks = updateList(screen.tracks, screen.page),
                album = updateAlbum(screen.album),
                playlist = updatePlaylist(screen.playlist),
                group = screen.group?.let { it.copy(album = updateAlbum(it.album)) },
            )
        updateSavedScreens(::updateScreen)
        music.updateRating(rated)
    }

    fun playAlbums(items: List<Album>, random: Boolean = false, enqueue: Boolean = false) = task {
        val conn = requireNotNull(client)
        val songs = (if (random) items.shuffled() else items).chunked(4).flatMap { batch ->
            coroutineScope { batch.map { async { resolvedAlbum(conn, it).song } }.awaitAll().flatten() }
        }
        if (enqueue) append(songs) else play(songs, shuffled = random)
    }

    private suspend fun resolvedAlbum(conn: OpenSubsonicClient, album: Album): Album {
        if (offline) return album
        val groupId = album.sparrowAlbumGroupId
        return if (groupId != null && "sparrowEditions" in capabilities)
            SparrowClient(conn).albumGroup(groupId).album ?: conn.album(album.id)
        else conn.album(album.id)
    }

    internal fun artistMixExamples(artist: Artist, ready: (List<Track>) -> Unit) = task {
        val conn = requireNotNull(client)
        val tracks = artistTracks(conn, artist)
        if (tracks.isNotEmpty() && client === conn && selectedArtist?.id == artist.id) ready(tracks)
    }

    fun playArtists(items: List<Artist>, random: Boolean = false, enqueue: Boolean = false) = task {
        val conn = requireNotNull(client)
        val songs = (if (random) items.shuffled() else items).flatMap { artistTracks(conn, it) }
        if (enqueue) append(songs) else play(songs, shuffled = random)
    }

    private suspend fun artistTracks(conn: OpenSubsonicClient, artist: Artist): List<Track> =
        if (offline) artist.album.flatMap { it.song }
        else if ("sparrowAlbumGroupTracks" in capabilities)
            SparrowClient(conn).albumGroups(artist.id, includeAlbums = true, includeTracks = true, includeWaveforms = false)
                .flatMap { it.album?.song.orEmpty() }
        else if ("sparrowEditions" in capabilities) {
            val sparrow = SparrowClient(conn)
            sparrow.albumGroups(artist.id).chunked(4).flatMap { batch ->
                coroutineScope {
                    batch.map { async { sparrow.albumGroup(it.id).album?.song.orEmpty() } }.awaitAll().flatten()
                }
            }
        } else conn.artist(artist.id).album.flatMap { conn.album(it.id).song }

    fun append(tracks: List<Track>) = playback { addQueueEntries(tracks, playNext = false) }

    internal fun playNext(track: Track) = playback { addQueueEntries(listOf(track), playNext = true) }

    private suspend fun addQueueEntries(tracks: List<Track>, playNext: Boolean) {
        if (tracks.isEmpty()) return
        if (playNext || index == queue.lastIndex) discardPreparedTrack()
        if (queue.isEmpty()) resetQueueContinuation()
        val wasLoading = loadingContinuation != null
        val wasWaiting = waitingForRadio
        cancelQueueContinuation()
        val stationInsertion = radioActive && queue.isNotEmpty()
        val insertion = when {
            playNext && queue.isNotEmpty() -> index + 1
            stationInsertion -> (playNextThrough ?: index) + 1
            else -> queue.size
        }
        if (playNext || stationInsertion) {
            val previous = playNextThrough?.takeIf { it >= insertion } ?: (insertion - 1)
            playNextThrough = previous + tracks.size
        }
        continuationStart?.let { start ->
            if (insertion <= start) continuationStart = start + tracks.size
        }
        heardEntries.keys.removeAll { it >= insertion }
        queue = queue.take(insertion) + tracks + queue.drop(insertion)
        queueFinished = false
        queueEndMessage = null
        if ((wasLoading || wasWaiting) && !sleepPreventsContinuation && repeatMode == 0) {
            waitingForRadio = false
            index++
            position = 0
            playSelectedEntry(keepPaused = wasWaiting && !playing)
        }
        requestQueueSave()
    }

    fun play(tracks: List<Track>, start: Int = 0, shuffled: Boolean = false) =
        playEntries(tracks, start, shuffled)

    internal fun playAlbum(album: Album, start: Int = 0, shuffled: Boolean = false) =
        playEntries(if (shuffled) album.song.shuffled() else album.song, start, shuffled, ListeningCollection.album(album))

    internal fun playPlaylist(playlist: Playlist, start: Int = 0, shuffled: Boolean = false) =
        playEntries(if (shuffled) playlist.entry.shuffled() else playlist.entry, start, shuffled,
            ListeningCollection.playlist(playlist))

    private fun playEntries(
        tracks: List<Track>, start: Int, shuffled: Boolean = false,
        collection: ListeningCollection? = null, at: Long = 0,
    ) = playback {
        if (tracks.isEmpty()) return@playback
        cancelStationStart()
        rememberCollection()
        finishTrack("skip")
        stopRadio()
        resetQueueContinuation()
        listeningCollection = collection
        listeningSession = Uuid.random().toString()
        shuffledQueue = shuffled
        heardEntries.clear()
        queue = tracks.toList()
        index = start.coerceIn(queue.indices)
        position = at
        startCurrent(source = if (shuffled) "shuffle" else "manual")
        rememberCollection()
    }

    internal fun resumeCollection(resume: CollectionResume) = task {
        val collection = resume.collection
        if (collection == listeningCollection && !queueFinished) {
            if (!playing) togglePlayback()
            return@task
        }
        val conn = requireNotNull(client)
        val tracks = when {
            offline -> resume.trackIds.mapNotNull { music.library.copies[it]?.track }
            collection.key.startsWith("album:") -> conn.album(collection.key.substringAfter(':')).song
            else -> conn.playlist(collection.key.substringAfter(':')).entry
        }
        val byId = tracks.associateBy(Track::id)
        val ordered = resume.trackIds.mapNotNull(byId::get)
        val target = ordered.indices.firstOrNull { it == resume.index && ordered[it].id == resume.trackId }
            ?: ordered.indexOfFirst { it.id == resume.trackId }.takeIf { it >= 0 }
        if (target != null) playEntries(ordered, target, collection = collection, at = resume.position)
        else if (offline) {
            val remaining = resume.trackIds.drop(resume.index).mapNotNull(byId::get)
            if (remaining.isNotEmpty()) playEntries(remaining, 0, collection = collection)
        } else if (ordered.isNotEmpty()) playEntries(ordered, 0, collection = collection)
    }

    internal fun clearPlayQueue() = playback {
        cancelStationStart()
        rememberCollection()
        finishTrack("stop")
        stopRadio()
        resetQueueContinuation()
        heardEntries.clear()
        pausedSelectionSource = null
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
        setSleepTimer()
        requestQueueSave()
    }

    fun jumpToQueue(target: Int): Job {
        val entries = queue
        return playback {
            if (queue === entries && target in queue.indices) {
                finishTrack("skip")
                playNextThrough = null
                waitingForRadio = false
                val source = selectionSource(target)
                index = target
                position = 0
                startCurrent(source = source)
            }
        }
    }

    internal fun canMoveRadioEntry(target: Int, distance: Int): Boolean {
        val destination = target + distance
        val endOfManual = playNextThrough ?: index
        return destination > index && destination in queue.indices &&
            (target <= endOfManual) == (destination <= endOfManual)
    }

    internal fun editRadioQueue(entries: List<Track>, target: Int, move: Int? = null) = playback {
        if (queue !== entries || target <= index || target !in queue.indices || !radioActive) return@playback
        if (move != null && !canMoveRadioEntry(target, move)) return@playback
        val endOfManual = playNextThrough ?: index
        discardPreparedTrack()
        queue = queue.toMutableList().apply {
            val track = removeAt(target)
            if (move != null) add(target + move, track)
        }
        if (move == null) {
            if (target <= endOfManual) playNextThrough = (endOfManual - 1).takeIf { it > index }
            continuationStart = continuationStart?.let {
                (if (target < it) it - 1 else it).takeIf { start -> start in queue.indices }
            }
        }
        heardEntries.keys.removeAll { it >= minOf(target, target + (move ?: 0)) }
        requestQueueSave()
    }

    private suspend fun finishTrack(action: String, finalState: AudioState? = null) {
        if (finalState == null) sampleListening() else listeningPass?.sample(finalState)
        finishListening(action)
        val track = current ?: return
        if (playStarted == 0L || playStarted == lastRecordedPlay || listenedMs <= 0) return
        lastRecordedPlay = playStarted
        val observation = SonicPlayedTrack(track.id,
            (listenedMs.toDouble() / (track.duration * 1000L).coerceAtLeast(1)).coerceIn(0.0, 1.0))
        heard.add(observation)
        if (heard.size > 128) heard.removeAt(0)
        if (observation.fraction >= 0.5) {
            queueListening = (queueListening.filterNot { it.id == observation.id } + observation).takeLast(128)
        }
        if (radioActive) {
            stationHeard.add(observation)
            if (stationHeard.size > 128) stationHeard.removeAt(0)
        }
    }

    private fun stopRadio() {
        if (waitingForRadio) playing = false
        waitingForRadio = false
        radioFetch?.cancel()
        radioFetch = null
        pendingRefill = null
        radioIssue = null
        radioActive = false
        radioBatch = null
        station = null
        stationReasons = emptyMap()
        stationHeard.clear()
    }

    internal fun endRadio() = playback {
        cancelStationStart()
        cancelQueueContinuation()
        queueFinished = queueFinished || waitingForRadio
        stopRadio()
        queueEndAction = QueueEndAction.Stop
        requestQueueSave()
    }

    private fun cancelQueueContinuation() {
        continuationFetch?.cancel()
        continuationFetch = null
        loadingContinuation = null
    }

    private fun resetQueueContinuation() {
        cancelQueueContinuation()
        queueEndAction = music.preferences.queueEndAction
        queueFinished = false
        queueEndMessage = null
        queueListening = emptyList()
        continuationStart = null
        continuationKind = null
        playNextThrough = null
        listeningCollection = null
        radioUndo = null
    }

    internal fun setQueueEndAction(action: QueueEndAction) = playback {
        if (queueEndAction == action) return@playback
        cancelQueueContinuation()
        if (radioActive && continuationStart != null && action != QueueEndAction.Radio) {
            queueFinished = queueFinished || waitingForRadio
            stopRadio()
        }
        queueEndAction = action
        queueEndMessage = null
    }

    internal fun startRadioAfterQueue() = playback {
        if (queueFinished && !playing && repeatMode == 0) loadQueueContinuation(QueueEndAction.Radio)
    }

    private suspend fun loadQueueContinuation(action: QueueEndAction) {
        if (action == QueueEndAction.Stop || continuationFetch != null) return
        val connection = client ?: return
        if (action == QueueEndAction.Radio && (offline || music.library.radioSeed == current?.id || radioActive)) {
            if (continueWithCachedRadio()) return
        }
        if (offline && action == QueueEndAction.Radio) {
            queueEndMessage = "No offline radio tracks are ready."
            return
        }
        if (action == QueueEndAction.Radio && !queueRadioAvailable) {
            queueEndMessage = "Radio is unavailable."
            return
        }
        val finishedAt = index
        val lastTrack = current ?: return
        val heardInQueue = queueListening
        val continuingStation = station
        val recentTracks = queue.takeLast(30).map { it.id }.toSet()
        val wasOffline = offline
        val emptyMessage = when (action) {
            QueueEndAction.Radio -> "No more related tracks found."
            QueueEndAction.Shuffle -> "No more tracks available to shuffle."
            QueueEndAction.Stop -> return
        }
        queueEndMessage = null
        loadingContinuation = action
        continuationFetch = scope.launch {
            val fetch = currentCoroutineContext().job
            var station: SonicRadioBatch? = null
            val entries = try {
                withTimeoutOrNull(12_000) {
                    if (action == QueueEndAction.Radio) {
                        val heardIds = heardInQueue.map { it.id }.toSet()
                        val batch = if (continuingStation != null && continuingStation.key != RadioStation.Queue.key) {
                            fetchStation(connection, continuingStation, heardInQueue, count = 18)
                        } else SonicClient(connection).startRadio(
                            Uuid.random().toString(), played = heardInQueue, count = 18,
                        )
                        batch.entry.filter {
                            continuingStation?.accepts(it) != false && it.id != lastTrack.id && it.id !in heardIds &&
                                (continuingStation != null || lastTrack.albumId == null || it.albumId != lastTrack.albumId)
                        }.also { station = batch.copy(entry = it) }
                    } else {
                        val available = if (wasOffline) music.library.playableTracks.shuffled()
                            else with(connection) {
                                call("getRandomSongs", listOf("size" to "50"))
                                    .field<SearchResult>("randomSongs").song
                            }
                        val alternatives = available.distinctBy { it.id }.filter { it.id != lastTrack.id }
                        alternatives.filterNot { it.id in recentTracks }.ifEmpty { alternatives }.take(12)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            playback {
                if (continuationFetch !== fetch) return@playback
                continuationFetch = null
                loadingContinuation = null
                if (client !== connection || offline != wasOffline || !queueFinished ||
                    index != finishedAt || index != queue.lastIndex || repeatMode != 0
                ) return@playback
                if (sleepPreventsContinuation) {
                    setSleepTimer()
                    return@playback
                }
                if (entries.isNullOrEmpty()) {
                    queueEndMessage = if (entries == null) "Couldn't continue playback." else emptyMessage
                    return@playback
                }
                stopRadio()
                radioBatch = station
                radioActive = station != null
                this@PlayerController.station =
                    (continuingStation ?: RadioStation.Queue.copy(trackId = lastTrack.id, cover = lastTrack.coverArt))
                        .takeIf { radioActive }
                rememberStationReasons(station)
                if (continuationKind != action || continuationStart == null) continuationStart = queue.size
                continuationKind = action
                queue = queue + entries
                shuffle = false
                shuffledQueue = false
                index++
                position = 0
                playSelectedEntry(keepPaused = false)
            }.join()
        }
    }

    private suspend fun continueWithCachedRadio(): Boolean {
        val library = music.library
        val active = station
        val reserveMatches = if (active == null || active.key == RadioStation.Queue.key) library.radioReserveStation == null ||
            active?.matches(library.radioReserveStation) == true else active.matches(library.radioReserveStation)
        val queued = queue.mapTo(mutableSetOf(), Track::id)
        val reserved = if (reserveMatches) library.readyRadio.filter {
            it.id !in queued && canPlayFromCache(it) && it.ratingValue != 1 &&
                library.copies[it.id]?.track?.ratingValue != 1 && active?.accepts(it) != false
        }
            else emptyList()
        val selections = active?.let(::cachedStationTracks).orEmpty()
        val alternatives = if (reserved.isNotEmpty()) emptyList()
        else if (active != null && active.key != RadioStation.Queue.key)
            selections.filterNot { it.id in queued }.ifEmpty {
                if (offline) selections.filterNot { it.id == current?.id }.shuffled() else emptyList()
            }
        else if (!offline) emptyList()
        else
            library.playableTracks.filter { it.id !in queued && canPlayFromCache(it) && it.ratingValue != 1 }
        val ready = reserved.ifEmpty { cacheWindow(emptyList(), alternatives, music.preferences.upcomingMinutes) }
        if (ready.isEmpty()) return false
        if (continuationStart == null && active == null) continuationStart = queue.size
        continuationKind = QueueEndAction.Radio
        index = queue.size
        queue = queue + ready
        position = 0
        station = active ?: RadioStation.Queue.copy(trackId = library.radioSeed, cover = current?.coverArt)
        radioActive = true
        shuffle = false
        shuffledQueue = false
        startCurrent(source = "radio", cachedOnly = true)
        return true
    }

    private fun RadioStation.matches(other: RadioStation?) =
        other != null && key == other.key && variety == other.variety && artistGap == other.artistGap &&
            preset == other.preset && referenceTrackIds == other.referenceTrackIds &&
            excludedTrackIds == other.excludedTrackIds && trackId == other.trackId && artistId == other.artistId

    private fun RadioStation.accepts(track: Track) =
        track.id !in excludedTrackIds && (preset != "pool" || track.id in referenceTrackIds)

    internal fun cachedStationTracks(requested: RadioStation): List<Track> {
        val library = music.library
        val prepared = library.mixes.find { requested.matches(it.station) }?.tracks.orEmpty()
        val reserve = if (requested.matches(library.radioReserveStation)) library.readyRadio else emptyList()
        val known = home.plays.mapNotNull { it.track?.id }.toSet()
        val fallback = if (requested.preset == "pool") emptyList() else when (requested.key) {
            "personal", "comfort" -> library.playableTracks.filter {
                requested.key == "personal" || it.id in known || it.ratingValue >= 4
            }.sortedByDescending { it.ratingValue >= 4 || it.id in known }
            else -> emptyList()
        }
        val explicit = requested.referenceTrackIds.mapNotNull { library.copies[it]?.track }
        return (prepared + reserve + explicit + fallback).distinctBy(Track::id).filter {
            requested.accepts(it) && it.ratingValue != 1 && library.copies[it.id]?.track?.ratingValue != 1 &&
                canPlayFromCache(it)
        }
    }

    internal fun orderedMixTracks(requested: RadioStation): List<Track> {
        val last = home.lastOpeners[requested.key]
        val recent = home.plays.take(8).mapNotNull { it.track?.id }.toSet()
        return cachedStationTracks(requested).sortedBy { when (it.id) {
            last, current?.id -> 2
            in recent -> 1
            else -> 0
        } }
    }

    internal fun shuffleCachedMusic() = play(music.library.playableTracks.shuffled(), shuffled = true)

    internal fun resumeCachedQueue() = playback {
        if (!playing && canResumeCachedQueue) {
            if (loaded) {
                audio.pause(paused = false)
                playing = true
                updatePlaybackClock()
                requestQueueSave()
            } else startCurrent(resume = resumePending)
        }
    }

    private fun cancelStationStart() {
        stationRequest?.cancel()
        stationRequest = null
        startingStation = null
        stationStartIssue = null
    }

    internal fun startStation(
        requested: RadioStation = RadioStation.Personal,
        keepCurrent: Boolean = false,
        steer: Boolean = false,
        feedback: Int? = null,
    ) {
        val connection = client ?: return
        val owner = activeSession ?: return
        val origin = listeningSession
        val originalStation = station
        val anchor = current?.id.takeIf { keepCurrent }
        val useCache = offline || !queueRadioAvailable
        val onlineRequest = if (requested.key == RadioStation.Queue.key)
            requested.copy(trackId = requested.trackId ?: current?.id) else requested
        val observations = heard.toList()
        cancelStationStart()
        startingStation = requested
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val requestJob = currentCoroutineContext().job
            var disconnected = false
            try {
                if (!keepCurrent && !steer && feedback == null) {
                    val ordered = orderedMixTracks(requested)
                    val first = ordered.firstOrNull { music.hasAudio(it) }
                    if (first != null) {
                        playback {
                            if (stationRequest !== requestJob || activeSession != owner || listeningSession != origin)
                                return@playback
                            val entries = cacheWindow(ordered.dropWhile { it.id != first.id }, emptyList(), 30)
                            applyStation(null, entries, onlineRequest, null, false, cachedOnly = true)
                        }.join()
                        return@launch
                    }
                }
                val batch = try {
                    if (useCache) null else withTimeoutOrNull(15.seconds) {
                        fetchStation(connection, onlineRequest, observations, count = 6,
                            feedbackTrack = anchor.takeIf { feedback != null }, feedback = feedback)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    disconnected = unreachable(failure)
                    null
                }
                playback {
                    if (activeSession != owner || client !== connection || listeningSession != origin ||
                        stationRequest !== requestJob || steer && station != originalStation ||
                        keepCurrent && current?.id != anchor) {
                        return@playback
                    }
                    val cached = if (useCache || offline || disconnected || batch == null) cachedStationTracks(requested) else emptyList()
                    if (batch?.entry.isNullOrEmpty() && cached.isEmpty()) {
                        stationStartIssue = if (useCache) "No music from this station is ready offline."
                            else if (requested.preset in listOf("comfort", "release", "focus", "unwind", "pool"))
                                "No matching tracks yet. Use Add to mix on a song you like."
                            else "Couldn't start radio. Try again."
                    } else {
                        if (disconnected && !offline) enterOffline()
                        val readyBatch = batch?.takeUnless { offline }
                        val entries = readyBatch?.entry?.takeIf { it.isNotEmpty() } ?: cached
                        applyStation(readyBatch, entries, onlineRequest, anchor, steer, cachedOnly = useCache)
                    }
                }.join()
            } finally {
                if (stationRequest === requestJob) {
                    stationRequest = null
                    startingStation = null
                }
            }
        }
        stationRequest = job
        job.start()
    }

    private suspend fun fetchStation(
        connection: OpenSubsonicClient, requested: RadioStation, played: List<SonicPlayedTrack>, count: Int,
        feedbackTrack: String? = null, feedback: Int? = null, prepare: Boolean = false,
    ): SonicRadioBatch {
        val api = SonicClient(connection)
        val requestId = Uuid.random().toString()
        return when {
            personalMixes || stationFeedbackAvailable && (requested.preset != null || feedbackTrack != null || requested.referenceTrackIds.size > 1) ->
                api.startTunedRadio(requestId, requested.trackId, requested.artistId, requested.variety.ordinal,
                    requested.artistGap, played, count, requested.preset, feedbackTrack, feedback, requested.referenceTrackIds,
                    requested.excludedTrackIds, prepare && personalMixes)
            "sparrowCustomRadio" in capabilities ->
                api.startCustomRadio(requestId, requested.trackId, requested.artistId, requested.variety.ordinal,
                requested.artistGap, played, count)
            else -> api.startRadio(requestId, requested.trackId, played, count)
        }
    }

    internal fun changeMixes(change: (SavedHome) -> SavedHome) {
        updateHome(change)
        val owner = activeSession ?: return
        val store = sessionStore ?: return
        if (!music.preferences.syncPreferences || !personalMixes) return
        val mixes = MixSettings(home.savedStations, home.pinned, home.pinnedPlaylists, home.defaultKey)
        store.savePendingPreferences(owner, store.pendingPreferences(owner) +
            ("personalMixes:${owner.serverId}" to Json.encodeToString(mixes)))
        if (!offline) scope.launch { syncPreferences() }
    }

    internal fun togglePin(key: String) = changeMixes {
        it.copy(pinned = if (key in it.pinned) it.pinned - key else (it.pinned + key).takeLast(6))
    }

    internal fun saveStation(requested: RadioStation, name: String) {
        val saved = requested.copy(customName = name.trim().take(80).ifBlank { null })
        changeMixes { it.copy(savedStations = (listOf(saved) + it.savedStations.filterNot { it.key == saved.key }).take(24)) }
        if (station?.key == saved.key) {
            station = saved
            // Enforce exclusions immediately, even if the replacement station cannot be reached.
            if (saved.preset == "pool" || saved.excludedTrackIds.isNotEmpty()) playback {
                if (station != saved) return@playback
                val keep = maxOf(index, playNextThrough ?: index) + 1
                val upcoming = queue.drop(keep)
                if (upcoming.any { !saved.accepts(it) }) {
                    discardPreparedTrack()
                    queue = queue.take(keep) + upcoming.filter { saved.accepts(it) }
                    requestQueueSave()
                }
            }
        }
    }

    internal fun removeSavedStation(requested: RadioStation) =
        changeMixes { it.copy(savedStations = it.savedStations.filterNot { saved -> saved.key == requested.key },
            pinned = it.pinned - requested.key, defaultKey = if (it.defaultKey == requested.key) "personal" else it.defaultKey) }

    internal fun playStation(connection: OpenSubsonicClient, batch: SonicRadioBatch, playingSeed: String?) = playback {
        if (client !== connection || offline || batch.entry.isEmpty()) return@playback
        applyStation(batch, batch.entry, RadioStation.Personal, playingSeed, steer = false)
    }

    private suspend fun applyStation(
        batch: SonicRadioBatch?, entries: List<Track>, requested: RadioStation, playingSeed: String?, steer: Boolean,
        cachedOnly: Boolean = false,
    ) {
        val keepSeed = playingSeed != null && current?.id == playingSeed && loaded && !queueFinished
        val keepThrough = if (keepSeed) {
            if (steer) maxOf(index, playNextThrough ?: index) else index
        } else -1
        val prefix = queue.take(keepThrough + 1)
        val alreadyQueued = prefix.drop(index).mapTo(mutableSetOf(), Track::id)
        val recommendations = entries.filter { it.id !in alreadyQueued && requested.accepts(it) }
        if (recommendations.isEmpty()) {
            stationStartIssue = "No different tracks found for this station."
            return
        }
        val cursor = if (loaded && !keepSeed) try {
            audio.state().positionMs.coerceAtLeast(0)
        } catch (e: CancellationException) { throw e } catch (_: Exception) { position } else position
        val previous = RadioUndo(queue, playbackSnapshot(cursor), listeningSession)
        val undoBeforeTuning = radioUndo
        discardPreparedTrack()
        if (!steer) rememberCollection(cursor)
        if (!keepSeed) finishTrack("skip")
        stopRadio()
        resetQueueContinuation()
        if (steer) {
            radioUndo = undoBeforeTuning
            playNextThrough = previous.checkpoint.playNextThrough
            repeatMode = previous.checkpoint.repeat
        } else repeatMode = 0
        shuffle = false
        shuffledQueue = false
        station = requested
        radioBatch = batch
        rememberStationReasons(batch)
        radioActive = true
        if (!steer) {
            listeningSession = Uuid.random().toString()
            if (previous.queue.isNotEmpty()) radioUndo = (undoBeforeTuning ?: previous).copy(session = listeningSession)
        }
        queueEndAction = QueueEndAction.Radio
        if (keepSeed) heardEntries.keys.removeAll { it > index } else heardEntries.clear()
        queue = prefix + recommendations
        if (!keepSeed) {
            index = 0
            position = 0
            startCurrent(cachedOnly = cachedOnly)
        }
        if (radioUndo?.id == previous.id) activeSession?.let {
            sessionStore?.saveDisplaced(it, DisplacedQueue(previous.id,
                previous.queue.map { track -> track.copy(sparrowWaveform = null) }, previous.checkpoint))
        }
        updateHome { it.copy(stations = (listOf(requested) + it.stations.filterNot { old -> old.key == requested.key }).take(8),
            lastOpeners = (it.lastOpeners + (requested.key to recommendations.first().id)).entries.toList()
                .takeLast(32).associate { entry -> entry.toPair() }) }
        requestQueueSave()
    }

    internal fun undoRadio() = playback {
        val undo = radioUndo?.takeIf { canUndoRadio } ?: return@playback
        val saved = undo.checkpoint
        val keepSeed = loaded && current?.id == undo.queue.getOrNull(saved.index)?.id && playStarted == saved.playStarted
        cancelStationStart()
        discardPreparedTrack()
        if (!keepSeed) finishTrack("stop")
        stopRadio()
        resetQueueContinuation()
        queue = undo.queue
        index = saved.index
        shuffle = saved.shuffle
        shuffledQueue = saved.shuffledQueue
        repeatMode = saved.repeat
        queueEndAction = saved.queueEndAction ?: music.preferences.queueEndAction
        queueFinished = saved.queueFinished
        queueListening = saved.queueListening
        continuationStart = saved.continuationStart
        continuationKind = saved.continuationKind
        playNextThrough = saved.playNextThrough
        listeningCollection = saved.collection
        station = saved.station
        stationReasons = saved.stationReasons
        radioBatch = saved.stationId?.let { id -> saved.stationRevision?.let { SonicRadioBatch(id, it) } }
        radioActive = station != null
        pendingRefill = saved.radioRefill
        stationHeard.addAll(saved.stationHeard)
        if (!keepSeed) {
            position = saved.position
            listenedMs = saved.listenedMs
            submitted = saved.submitted
            playStarted = saved.playStarted
            resumePending = playStarted > 0 && !saved.queueFinished
            if (saved.playing && !saved.queueFinished) startCurrent(resume = resumePending) else {
                audio.stop()
                loaded = false
                playing = false
                updatePlaybackClock(false)
            }
        }
        requestQueueSave()
    }

    internal fun retryRadio() {
        radioIssue = null
        extendRadio()
    }

    private suspend fun fetchRadio(
        connection: OpenSubsonicClient, batch: SonicRadioBatch, refill: SavedRadioRefill,
    ): SonicRadioBatch? {
        var backoff = 1
        while (radioBatch === batch && client === connection && !offline) {
            try {
                return SonicClient(connection).continueRadio(
                    batch.stationId, batch.revision, "${batch.stationId}:${batch.revision}",
                    refill.observations, count = refill.count)
            } catch (e: CancellationException) {
                throw e
            } catch (failure: Exception) {
                val transient = unreachable(failure) || failure is HttpRequestTimeoutException ||
                    failure is HttpFailure && (failure.status == 408 || failure.status == 429 || failure.status in 500..599)
                if (!transient) {
                    radioIssue = "Couldn't load more radio tracks."
                    return null
                }
                if (waitingForRadio && playing && unreachable(failure) && music.library.copies.isNotEmpty()) {
                    playback {
                        if (radioBatch === batch && client === connection && waitingForRadio && playing) {
                            waitingForRadio = false
                            enterOffline()
                            if (!sleepPreventsContinuation && continueWithCachedRadio()) return@playback
                            playing = false
                            queueFinished = true
                            queueEndMessage = "No more radio tracks are ready offline."
                            requestQueueSave()
                        }
                    }.join()
                    if (offline) return null
                }
                delay(backoff.seconds)
                if (!playing) return null // Resuming playback reuses the frozen refill.
                backoff = (backoff * 2).coerceAtMost(60)
            }
        }
        return null
    }

    private fun extendRadio() {
        val batch = radioBatch ?: return
        val connection = client ?: return
        if (offline || radioFetch?.isActive == true || radioIssue != null) return
        // A lost response must be retried with both the original ID and the same observations.
        val refill = pendingRefill ?: run {
            val meanSeconds = batch.entry.map { it.duration.takeIf { seconds -> seconds > 0 } ?: 180 }
                .average().toInt().coerceAtLeast(1)
            val room = (6 - (queue.lastIndex - index)).coerceIn(1, 6)
            SavedRadioRefill(stationHeard.toList(), (1 + 480 / meanSeconds).coerceIn(2, 6).coerceAtMost(room))
        }.also {
            if (pendingRefill == null) {
                pendingRefill = it
                stationHeard.clear()
                activeSession?.let { owner -> sessionStore?.savePlayback(owner, queue, playbackSnapshot()) }
            }
        }
        radioFetch = scope.launch {
            val next = fetchRadio(connection, batch, refill) ?: return@launch
            playback {
                if (radioBatch !== batch || client !== connection || offline) return@playback
                if (next.stationId != batch.stationId || next.entry.isNotEmpty() && next.revision <= batch.revision) {
                    radioIssue = "The server returned an unexpected radio continuation."
                } else if (next.entry.none { station?.accepts(it) != false }) {
                    if (waitingForRadio) {
                        queueFinished = true
                        queueEndMessage = "No more related tracks found."
                    }
                    // Never silently switch an exhausted personal mix to generic Queue Radio.
                    if (station?.key != RadioStation.Queue.key) queueEndAction = QueueEndAction.Stop
                    stopRadio()
                    requestQueueSave()
                } else {
                    queue = queue + next.entry.filter { station?.accepts(it) != false }
                    radioBatch = next
                    rememberStationReasons(next)
                    pendingRefill = null
                    if (waitingForRadio) {
                        waitingForRadio = false
                        index++
                        position = 0
                        if (sleepBoundary.isNotEmpty() ||
                            sleepDeadline in 1..Clock.System.now().toEpochMilliseconds()) {
                            playing = false
                            setSleepTimer()
                        }
                        playSelectedEntry(keepPaused = !playing)
                    }
                    requestQueueSave()
                }
            }.join()
        }
    }

    private suspend fun startCurrent(resume: Boolean = false, source: String = queueSource, cachedOnly: Boolean = false) {
        cancelQueueContinuation()
        queueFinished = false
        queueEndMessage = null
        pausedSelectionSource = null
        val track = current ?: return
        debugLog.event("Play: queue entry ${index + 1}")
        awaitingAudioProgress = true
        lastBuffering = false
        resetStallRecovery()
        // Give the first audio buffer the connection before queue precache starts.
        deferTransfers = true
        steadyPlaybackMs = 0
        playbackPathTrack = null
        updatePlaybackClock()
        audio.volume(volume)
        val previous = requireNotNull(client)
        try {
            if (offline || cachedOnly) {
                if (!loadOfflineCurrent()) return
            } else loadCurrent(track)
        } catch (e: CancellationException) {
            throw e
        } catch (failure: Exception) {
            if (offline || localQuality != null) throw failure
            if (client === previous) {
                val reachable =
                    try {
                        withTimeout(2500) { previous.ping() }
                        true
                    } catch (_: TimeoutCancellationException) {
                        false
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (!unreachable(e)) throw failure
                        false
                    }
                if (reachable) throw failure
                try {
                    refreshRoute()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {}
            }
            if (client === previous) {
                enterOffline()
                if (!loadOfflineCurrent()) return
            } else loadCurrent(track)
        }
        loaded = true
        playing = true
        val state = audio.state()
        beginListening(state, source)
        current?.let { music.markPlayed(it.id) }
        debugLog.event("Audio loaded: ${if (localQuality == null) "stream" else "local"}, position=${state.positionMs} ms")
        deferTransfers = localQuality == null && !state.paused
        position = state.positionMs
        updatePlaybackClock(!state.buffering && !state.paused && !state.ended)
        if (!resume || playStarted == 0L) {
            listenedMs = 0
            submitted = false
            playStarted = Clock.System.now().toEpochMilliseconds()
        }
        resumePending = false
        requestQueueSave()
    }

    private suspend fun loadOfflineCurrent(): Boolean {
        for (target in index..queue.lastIndex) {
            val track = queue[target]
            val source = music.source(track) ?: continue
            if (target != index) {
                finishListening("stop")
                index = target
                position = 0
                playStarted = 0
                listenedMs = 0
                submitted = false
            }
            loadCurrent(track, source)
            return true
        }
        audio.stop()
        loaded = false
        playing = false
        updatePlaybackClock(false)
        queueEndMessage = "No more of this queue is cached on this device."
        requestQueueSave()
        return false
    }

    private suspend fun loadCurrent(track: Track, cached: CachedSource? = null) {
        queuedAudio = null
        val quality = playbackQuality.playableOnDevice(track, audio.supportsOggOpus)
        val local = cached ?: music.source(track, if (offline || audio.prefersCachedAudio) null else quality)
        localQuality = local?.quality
        streamQuality = if (local == null) quality else null
        check(local != null || !offline) { "${track.title} is not available offline" }
        val inputQuality = localQuality ?: quality
        audio.load(
            requireNotNull(client),
            track,
            position,
            local?.path,
            inputQuality.streamFormat,
            inputQuality.streamBitrate,
        )
        if (local == null) {
            val actual = audio.activeStreamFormat
            if (actual != null && actual != "raw" && actual != quality.format)
                streamQuality =
                    DownloadQuality(actual, if (quality.format == "original") 192 else quality.kbps)
        }
        playbackPathTrack = track.id
        playbackLocalRoute = if (local == null) localConnection else null
        playbackOutput = audio.outputDescription
    }

    private fun randomizedNext() = shuffle && playNextThrough?.let { index < it } != true

    private fun shuffleCandidates(): IntRange {
        val last = continuationStart?.takeIf { it > index + 1 }?.minus(1) ?: queue.lastIndex
        return index + 1..last
    }

    private fun nextPlayableIndex(randomized: Boolean, cachedOnly: Boolean = offline): Int? {
        val ahead = if (randomized) shuffleCandidates() else index + 1..queue.lastIndex
        val next = when {
            randomized && cachedOnly -> ahead.filter { canPlayFromCache(queue[it]) }.randomOrNull()
            randomized -> ahead.randomOrNull()
            else -> ahead.firstOrNull { !cachedOnly || canPlayFromCache(queue[it]) }
        }
        if (next != null) return next
        if (repeatMode != 1 || queue.isEmpty()) return null
        return (0..index).firstOrNull { !cachedOnly || canPlayFromCache(queue[it]) }
    }

    private fun canPlayFromCache(track: Track) = music.availableQuality(track) != null

    private suspend fun discardPreparedTrack() {
        if (queuedAudio == null) return
        queuedEngine?.prepareNext(null)
        if (loaded) adoptQueuedAudio(audio.state())
        queuedAudio = null
    }

    private suspend fun prepareFollowingTrack() {
        val engine = queuedEngine ?: return
        val from = current
        val connection = client
        val old = queuedAudio
        val randomized = randomizedNext()
        val target = when {
            !loaded || sleepDeadline != 0L || sleepBoundary == "track" || repeatMode == 2 -> null
            randomized -> old?.selection?.takeIf {
                it.randomized && it.index in shuffleCandidates() && queue[it.index].id == it.trackId &&
                    (!offline || canPlayFromCache(queue[it.index]))
            }?.index ?: nextPlayableIndex(randomized = true)
            else -> nextPlayableIndex(randomized = false)
        }
        val to = target?.let(queue::getOrNull)
        if (from == null || connection == null || to == null ||
            sleepBoundary == "album" && (shuffle || from.albumId == null || target <= index ||
                queue.subList(index + 1, target + 1).any { it.albumId != from.albumId }) ||
            offline && to.id !in music.library.copies
        ) {
            discardPreparedTrack()
            return
        }

        val requested = playbackQuality.playableOnDevice(to, audio.supportsOggOpus)
        val requiredLocalQuality = requested.takeUnless { offline || audio.prefersCachedAudio }
        // A completed automatic download supersedes the preloaded network item.
        val selection = NextSelection(
            target, to.id, randomized, connection, offline, requested,
            music.availableQuality(to, requiredLocalQuality),
        )
        val fades = adaptiveFadesAvailable && music.preferences.adaptiveFades &&
            sleepBoundary.isEmpty() && !sharesAlbum(from, to)
        val outgoing = if (fades) waveformCache[from.id]?.loudness else null
        val incoming = if (fades) waveformCache[to.id]?.loudness else null
        if (old?.selection == selection && old.fadesEnabled == fades &&
            old.outgoingEnvelope === outgoing && old.incomingEnvelope === incoming
        ) return
        val fade = if (fades) adaptiveFadeMs(
            from, to,
            outgoing ?: cachedWaveform(from)?.loudness.orEmpty(),
            incoming ?: cachedWaveform(to)?.loudness.orEmpty(),
        ) else 0
        if (old?.selection == selection && old.fadeMs == fade) {
            queuedAudio = old.copy(fadesEnabled = fades, outgoingEnvelope = outgoing, incomingEnvelope = incoming)
            return
        }
        val local = if (old?.selection == selection) old.source else
            music.source(to, requiredLocalQuality)
        val quality = local?.quality ?: selection.quality
        val streamUrl = if (local == null && !offline)
            connection.streamUrl(to.id, quality.streamFormat, maxBitRate = quality.streamBitrate) else null
        val state = audio.state()
        if (adoptQueuedAudio(state) || state.ended) {
            if (local != null && local !== old?.source) engine.releaseUnusedSource(local.path)
            return
        }
        if (offline && local == null) {
            discardPreparedTrack()
            return
        }
        val token = ++nextAudioToken
        engine.prepareNext(PreparedAudio(token, connection, to, local?.path, streamUrl, quality, fade))
        queuedAudio = QueuedEntry(selection, local, token, outgoing, incoming, fades, fade)
    }

    internal fun cachedWaveform(track: Track) =
        decodeWaveform(track) ?: music.library.copies[track.id]?.track?.let(::decodeWaveform)

    private suspend fun adoptQueuedAudio(state: AudioState): Boolean {
        val next = queuedAudio ?: return false
        if (state.queueToken != next.token) return false
        queuedAudio = null
        val previousEnd = (state.previousEndMs ?: position).coerceAtLeast(position)
        listenedMs += (previousEnd - position).coerceAtMost(500)
        finishTrack("complete", AudioState(positionMs = previousEnd, ended = true))
        moveToFollowingTrack(next.selection.index, next.selection.randomized)
        localQuality = next.source?.quality
        streamQuality = if (next.source == null) next.selection.quality else null
        playbackPathTrack = current?.id
        playbackLocalRoute = if (next.source == null) localConnection else null
        playbackOutput = audio.outputDescription
        position = state.positionMs
        playing = !state.paused && !state.ended
        listenedMs = 0
        submitted = false
        playStarted = Clock.System.now().toEpochMilliseconds()
        awaitingAudioProgress = playing
        lastBuffering = state.buffering
        deferTransfers = localQuality == null && playing
        steadyPlaybackMs = 0
        resetStallRecovery()
        beginListening(state, queueSource)
        current?.let { music.markPlayed(it.id) }
        updatePlaybackClock(playing && !state.buffering)
        requestQueueSave()
        return true
    }

    private fun resetStallRecovery() {
        stalledSince = null
        bufferingSince = null
        bufferingReported = false
        stalledBufferedAhead = 0L
        recoveryAttempts = 0
        recoveredPlaybackMs = 0
    }

    private suspend fun useCacheAfterStreamFailure(): Boolean {
        if (!loaded || !playing || offline || localQuality != null || activeSession == null) return false
        val connection = client ?: return false
        val track = current ?: return false
        val cached = music.source(track)
        if (cached != null) {
            loadCurrent(track, cached)
            val state = audio.state()
            position = state.positionMs
            listeningPass?.baseline(state)
            resetStallRecovery()
            updatePlaybackClock(!state.buffering && !state.paused && !state.ended)
            requestQueueSave()
            return true
        }
        val reachable = try {
            withTimeoutOrNull(2.seconds) { connection.ping(); true } == true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            !unreachable(failure)
        }
        if (reachable || client !== connection) return false
        enterOffline()
        val endOfAlbum = sleepBoundary == "album" &&
            queue.asSequence().drop(index + 1).takeWhile { it.albumId == track.albumId }
                .none(::canPlayFromCache)
        if (sleepBoundary == "track" || endOfAlbum) {
            audio.stop()
            finishListening("stop")
            loaded = false
            playing = false
            updatePlaybackClock(false)
            setSleepTimer()
        } else startCurrent(resume = true)
        return true
    }

    private suspend fun recoverStalledStream(state: AudioState, elapsed: Long) {
        if (playing && state.streamInterrupted) {
            debugLog.incident("playback", "Audio stream cut short: position=$position ms")
            restartStream()
            return
        }
        if (!playing || localQuality != null || offline) {
            resetStallRecovery()
            return
        }
        if (state.buffering) {
            val since = bufferingSince ?: TimeSource.Monotonic.markNow().also { bufferingSince = it }
            if (!bufferingReported && since.elapsedNow().inWholeMilliseconds >= 5_000) {
                bufferingReported = true
                debugLog.incident("buffering", "Audio buffering sustained: position=$position ms, bufferedAhead=${state.bufferedAheadMs?.let { "$it ms" } ?: "unknown"}")
                if (useCacheAfterStreamFailure()) return
            }
        } else {
            bufferingSince = null
            bufferingReported = false
        }
        if (elapsed in 1..2500) {
            stalledSince = null
            stalledBufferedAhead = 0L
            if (!state.buffering) recoveredPlaybackMs += elapsed
            if (recoveredPlaybackMs >= 10_000) resetStallRecovery()
            return
        }
        val ahead = state.bufferedAheadMs ?: 0
        if (ahead > stalledBufferedAhead + 250) {
            stalledBufferedAhead = ahead
            stalledSince = TimeSource.Monotonic.markNow()
            return
        }
        val since = stalledSince ?: TimeSource.Monotonic.markNow().also { stalledSince = it }
        if (since.elapsedNow().inWholeMilliseconds < 15_000L * (1 shl recoveryAttempts)) return
        restartStream()
    }

    private suspend fun restartStream() {
        val track = current ?: return
        deferTransfers = true
        steadyPlaybackMs = 0
        updatePlaybackClock()
        if (recoveryAttempts >= 3) {
            debugLog.incident("playback", "Audio recovery exhausted: position=$position ms")
            finishListening("stop")
            error = "Playback stalled. Tap Play to reconnect."
            audio.stop()
            loaded = false
            playing = false
            resumePending = true
            requestQueueSave()
            return
        }
        recoveryAttempts++
        recoveredPlaybackMs = 0
        debugLog.media("Audio retry $recoveryAttempts: position=$position ms")
        try {
            val next = withTimeoutOrNull(15_000) {
                loadCurrent(track)
                audio.state()
            } ?: throw IllegalStateException("Audio recovery timed out")
            position = next.positionMs.coerceAtLeast(0)
            listeningPass?.baseline(next)
            awaitingAudioProgress = true
            lastBuffering = false
            updatePlaybackClock(!next.buffering && !next.paused && !next.ended)
            stalledSince = TimeSource.Monotonic.markNow()
            stalledBufferedAhead = next.bufferedAheadMs ?: 0
            requestQueueSave()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            debugLog.incident("playback", "Audio retry failed")
            finishListening("stop")
            audio.stop()
            loaded = false
            playing = false
            resumePending = true
            error = "Couldn't restart playback. Tap Play to reconnect."
            requestQueueSave()
        }
    }

    fun togglePlayback() = playback {
        if (current == null) {
            if (music.preferences.playWhenEmpty) instantPlay()
            return@playback
        }
        debugLog.event(if (playing) "Pause requested" else "Play requested")
        if (waitingForRadio) {
            playing = !playing
            if (playing) retryRadio()
        } else if (!loaded) startCurrent(resume = resumePending, source = pausedSelectionSource ?: queueSource)
        else {
            sampleListening()
            resetStallRecovery()
            if (!playing && localQuality == null) {
                deferTransfers = true
                steadyPlaybackMs = 0
            }
            audio.pause(playing)
            val state = audio.state()
            listeningPass?.baseline(state)
            position = state.positionMs.coerceAtLeast(0)
            playing = !playing
            updatePlaybackClock(playing && !state.buffering)
            awaitingAudioProgress = playing
            requestQueueSave()
        }
    }

    internal fun stopFromSystem() = playback {
        finishTrack("stop")
        cancelQueueContinuation()
        waitingForRadio = false
        pausedSelectionSource = null
        if (loaded) audio.stop()
        loaded = false
        playing = false
        position = 0
        resumePending = false
        updatePlaybackClock(false)
        requestQueueSave()
    }

    fun next() = playback {
        debugLog.event("Next requested")
        advance(false)
    }

    internal val canSkipNext: Boolean
        get() = current != null && (index < queue.lastIndex || repeatMode == 1 ||
            radioActive && repeatMode == 0 && (queueRadioAvailable || hasUnplayedCache()))

    private fun hasUnplayedCache(): Boolean {
        currentStation?.takeUnless { it.key == "queue" }?.let { mix ->
            return cachedStationTracks(mix).any { it.id != current?.id }
        }
        val queued = queue.mapTo(mutableSetOf(), Track::id)
        return music.library.copies.values.any {
            it.track.id !in queued && it.track.ratingValue != 1 && canPlayFromCache(it.track)
        }
    }
    internal val canSkipPrevious: Boolean
        get() = current != null && (index > 0 || repeatMode == 1)

    internal fun skipFromSystem(forward: Boolean, restartOnPrevious: Boolean = false) = playback {
        if (forward) {
            if (canSkipNext) advance(false, keepPaused = !playing)
        } else if (restartOnPrevious && current != null && (!canSkipPrevious || pastTrackStart())) {
            restartCurrent()
        } else if (canSkipPrevious) {
            skipPrevious(keepPaused = !playing)
        }
    }

    private suspend fun playSelectedEntry(keepPaused: Boolean, source: String = queueSource) {
        if (!keepPaused) {
            startCurrent(source = source)
            return
        }
        // Leave the audio session available to the Lock Screen, but don't start the new
        // file until Play. In particular a paused skip must not briefly play the next song.
        if (loaded) audio.pause(true)
        cancelQueueContinuation()
        queueFinished = false
        queueEndMessage = null
        loaded = false
        pausedSelectionSource = source
        resumePending = false
        listenedMs = 0
        playStarted = 0
        submitted = false
        updatePlaybackClock(false)
        requestQueueSave()
    }

    private fun moveToFollowingTrack(target: Int, reorder: Boolean) {
        if (target <= index) {
            index = target
            playNextThrough = null
        } else {
            if (reorder && target != index + 1) {
                queue = queue.toMutableList().apply { add(index + 1, removeAt(target)) }
                index++
            } else {
                index = target
            }
            if (playNextThrough?.let { index >= it } == true) playNextThrough = null
        }
    }

    private suspend fun advance(automatic: Boolean, pauseAfter: Boolean = false, keepPaused: Boolean = false) {
        val randomized = randomizedNext()
        val playable = nextPlayableIndex(randomized)
        val stopAfter =
            pauseAfter ||
                (automatic &&
                    (sleepBoundary == "track" ||
                        sleepBoundary == "album" &&
                            (shuffle ||
                                repeatMode == 2 ||
                                playable?.let(queue::getOrNull)?.albumId != current?.albumId ||
                                index == queue.lastIndex)))
        if (!automatic && !canSkipNext) return
        finishTrack(if (automatic) "complete" else "skip")
        if (radioBatch != null && index == queue.lastIndex && repeatMode == 0 && !offline) {
            if (!stopAfter && !keepPaused && continueWithCachedRadio()) return
            if (!waitingForRadio) {
                audio.stop()
                loaded = false
                playing = !stopAfter && !keepPaused
                waitingForRadio = true
                resumePending = false
                updatePlaybackClock()
            }
            if (stopAfter) setSleepTimer()
            if (playing) extendRadio()
            return
        }
        val target = if (stopAfter && offline) nextPlayableIndex(randomized, cachedOnly = false) else playable
        if (automatic && repeatMode == 2 && current != null && (!offline || current?.let(::canPlayFromCache) == true)) {
            position = 0
            if (!stopAfter) startCurrent()
        } else if (target != null) {
            moveToFollowingTrack(target, randomized)
            position = 0
            if (!stopAfter) playSelectedEntry(keepPaused)
        } else if (automatic || radioActive && !keepPaused) {
            rememberCollection(completed = true)
            listeningCollection = null
            position = 0
            queueFinished = true
            if (!stopAfter) {
                audio.stop()
                loaded = false
                playing = false
                resumePending = false
                listenedMs = 0
                submitted = false
                playStarted = 0
                updatePlaybackClock()
                requestQueueSave()
                if (offline && index < queue.lastIndex) {
                    if (queueEndAction != QueueEndAction.Radio || !continueWithCachedRadio())
                        queueEndMessage = "No more of this queue is cached on this device."
                } else loadQueueContinuation(queueEndAction)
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
            setSleepTimer()
            requestQueueSave()
        }
    }

    fun previous() = playback {
        debugLog.event("Previous requested")
        if (current == null) return@playback
        if (index == 0 || pastTrackStart()) restartCurrent()
        else skipPrevious(keepPaused = false)
    }

    private suspend fun pastTrackStart(): Boolean {
        // A remote command can arrive between updates of the displayed position.
        val cursor = if (loaded) audio.state().positionMs else position
        return cursor > 3_000L
    }

    private suspend fun restartCurrent() {
        playNextThrough = null
        waitingForRadio = false
        sampleListening()
        finishListening("skip")
        seekInternal(0)
        val source = selectionSource(index)
        if (loaded) beginListening(audio.state(), source)
        else if (playing) startCurrent(source = source)
        else pausedSelectionSource = source
    }

    private suspend fun skipPrevious(keepPaused: Boolean) {
        finishTrack("skip")
        playNextThrough = null
        waitingForRadio = false
        val target = if (index == 0) queue.lastIndex else index - 1
        val source = selectionSource(target)
        index = target
        position = 0
        playSelectedEntry(keepPaused, source)
    }

    fun seek(ms: Long): Job {
        val track = current?.id
        val queueIndex = index
        return playback {
            if (current?.id == track && index == queueIndex) seekInternal(ms)
        }
    }

    private suspend fun seekInternal(ms: Long) {
        sampleListening()
        resetStallRecovery()
        if (playing && localQuality == null) {
            deferTransfers = true
            steadyPlaybackMs = 0
        }
        val target = ms.coerceIn(0, (current?.duration ?: 0) * 1000L)
        if (loaded) {
            // Freeze the displayed cursor until the engine confirms its new position.
            updatePlaybackClock()
            queuedEngine?.prepareNext(null)
            queuedAudio = null
            audio.seek(target)
            val state = audio.state()
            listeningPass?.seek(target, state)
            position = state.positionMs.coerceAtLeast(0)
            updatePlaybackClock(playing && !state.buffering && !state.paused && !state.ended)
        } else {
            position = target
            updatePlaybackClock()
        }
        seekRevision++
        requestQueueSave()
    }

    fun changeVolume(value: Int) {
        volume = value
        if (loaded) playback { audio.volume(value) }
    }

    private fun requestQueueSave() {
        dirty = true
        queueSaveRequests.trySend(Unit)
    }

    private suspend fun syncQueue() {
        snapshotFlow { client.takeUnless { offline || restoring } }.collectLatest { connection ->
            queueSyncMessage = null
            if (connection == null) return@collectLatest
            var retrySeconds = 3
            queueSaveRequests.trySend(Unit)
            for (request in queueSaveRequests) {
                if (!dirty || offline || restoring || client !== connection) continue
                try {
                    save()
                    queueSyncMessage = null
                    retrySeconds = 3
                } catch (e: CancellationException) {
                    throw e
                } catch (failure: Exception) {
                    if (client !== connection) continue
                    if (failure is HttpRequestTimeoutException || unreachable(failure) ||
                        failure is HttpFailure && (failure.status == 429 || failure.status in 500..599)) {
                        // The local checkpoint and audio engine are independent of server sync.
                        // Let skips/edits coalesce while waiting; retry even if playback stopped.
                        queueSyncMessage = "Queue sync delayed. Retrying…"
                        delay(retrySeconds.seconds)
                        retrySeconds = (retrySeconds * 2).coerceAtMost(60)
                        queueSaveRequests.trySend(Unit)
                    } else {
                        queueSyncMessage = "Could not save the play queue: ${safeError(failure)}"
                    }
                }
            }
        }
    }

    private suspend fun enterOffline() {
        if (offline) return
        val saved = navigationSnapshot()
        offline = true
        tabStacks.clear()
        showPage("Home")
        activeTab = "Home"
        history.clear()
        restoreNavigation(saved)
    }

    private suspend fun save() = queueSaveLock.withLock {
        if (!dirty || offline) return@withLock
        val connection = client ?: return@withLock
        val owner = activeSession
        // New playback samples and queue changes can arrive during a network request.
        // Clear the current dirty flag before sending, so those changes stay pending.
        dirty = false
        try {
            connection.saveQueue(queue, index, position, "indexBasedQueue" in capabilities)
        } catch (failure: Exception) {
            if (activeSession?.server == owner?.server && activeSession?.username == owner?.username) dirty = true
            throw failure
        }
    }

    private suspend fun prepareMixes(connection: OpenSubsonicClient, choices: List<RadioStation>) {
        if (!MediaFiles.available()) return
        val now = Clock.System.now().toEpochMilliseconds()
        val existing = music.library.mixes.filter { it.station in choices }
        if (existing != music.library.mixes) music.saveMixes(existing)
        for (choice in choices) {
            if (music.preferences.unmeteredOnly && MediaFiles.metered()) return
            val previous = existing.firstOrNull { it.station == choice }
            val queued = queue.mapTo(mutableSetOf(), Track::id)
            if (previous != null && now - previous.preparedAt < 86_400_000 &&
                (now - previous.preparedAt < 900_000 || previous.tracks.count { it.id !in queued } >= 2)) continue
            val batch = try {
                withTimeoutOrNull(15.seconds) {
                    fetchStation(connection, choice, heard.toList(), 16, prepare = true)
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null } ?: continue
            if (client !== connection || offline) return
            val tracks = batch.entry.distinctBy(Track::id).sortedBy { it.id in queued }
                .map { it.copy(sparrowWaveform = null) }
            if (tracks.isEmpty() && previous != null) continue
            val next = MixReserve(choice, cacheWindow(tracks, emptyList(), 30), now)
            music.saveMixes((music.library.mixes.filterNot { it.station.key == choice.key } + next)
                .sortedBy { choices.indexOf(it.station) })
        }
    }

    init {
        scope.launch {
            snapshotFlow {
                val prefs = music.preferences
                if (personalMixes && queueRadioAvailable && activeSession != null && !restoring && !deferTransfers &&
                    MediaFiles.available() &&
                    profile?.downloadRole == true && prefs.prepareMixes && !prefs.pauseTransfers &&
                    prefs.cacheMiB > 0 && prefs.upcomingMinutes > 0)
                    client?.let { it to instantMixes.filterNot { mix -> mix.key in home.skipPreparation } }
                else null
            }.collectLatest { request ->
                if (request == null) return@collectLatest
                delay(1500)
                while (isActive) {
                    try {
                        prepareMixes(request.first, request.second)
                    } catch (e: CancellationException) { throw e } catch (_: Exception) { /* Retry while idle. */ }
                    delay(300.seconds)
                }
            }
        }
        // Establish a live cursor only after the cached opening is playing. An intervening
        // selection, undo, sign-out or loss of connectivity invalidates this work.
        scope.launch {
            snapshotFlow {
                if (radioActive && radioBatch == null && playing && queueRadioAvailable && !queueFinished)
                    station?.let { Triple(client, it, listeningSession) } else null
            }.collectLatest { request ->
                val (conn, mix, session) = request ?: return@collectLatest
                if (conn == null) return@collectLatest
                try {
                    val batch = withTimeoutOrNull(15.seconds) { fetchStation(conn, mix, heard.toList(), 12) }
                        ?: return@collectLatest
                    playback {
                        if (station != mix || listeningSession != session || client !== conn || offline ||
                            radioBatch != null || queueFinished || batch.entry.isEmpty()) return@playback
                        val ids = queue.mapTo(mutableSetOf(), Track::id)
                        queue = queue + batch.entry.filter { mix.accepts(it) && ids.add(it.id) }
                        radioBatch = batch
                        rememberStationReasons(batch)
                        requestQueueSave()
                    }.join()
                } catch (e: CancellationException) { throw e } catch (_: Exception) { /* Keep local queue. */ }
            }
        }
        scope.launch {
            snapshotFlow {
                val activeStation = station
                val seed = activeStation?.trackId ?: if (radioActive) queue.firstOrNull()?.id else queue.lastOrNull()?.id
                val minutes = music.preferences.upcomingMinutes
                val remaining = queue.asSequence().drop(index.coerceAtLeast(0))
                    .sumOf { it.duration.takeIf { seconds -> seconds > 0 } ?: 180 }
                val missing = (minutes * 60L - remaining + position / 1_000).coerceAtLeast(0)
                val library = music.library
                val matched = if (activeStation == null) library.radioReserveStation == null
                    else activeStation.matches(library.radioReserveStation)
                val reserveIsLow = if (matched && library.radioSeed == seed) {
                    val queued = queue.mapTo(mutableSetOf(), Track::id)
                    library.radioReserve.filterNot { it.id in queued }.sumOf { it.duration.toLong().coerceAtLeast(0) } <
                        minOf(missing, 20 * 60L)
                } else true
                if (seed != null && playing && queueRadioAvailable && !deferTransfers && !restoring &&
                    MediaFiles.available() &&
                    profile?.downloadRole == true && !music.preferences.pauseTransfers &&
                    music.preferences.cacheMiB > 0 && repeatMode == 0 &&
                    queueEndAction == QueueEndAction.Radio && missing > 0 && reserveIsLow
                ) client?.let { Triple(it, seed, activeStation) } else null
            }.collectLatest { request ->
                if (request == null) return@collectLatest
                val (connection, seed, activeStation) = request
                delay(5.seconds)
                if (music.preferences.unmeteredOnly && MediaFiles.metered()) return@collectLatest
                val minutes = music.preferences.upcomingMinutes
                try {
                    val queued = queue.mapTo(mutableSetOf(), Track::id)
                    val reserve = withTimeoutOrNull(15.seconds) {
                        fetchStation(connection, activeStation ?: RadioStation.Queue.copy(trackId = seed),
                            queueListening, count = (minutes / 3 + 10).coerceIn(12, 180), prepare = true)
                            .entry.filter { it.id !in queued }
                    }.orEmpty()
                    val currentSeed = station?.trackId ?: if (radioActive) queue.firstOrNull()?.id else queue.lastOrNull()?.id
                    if (reserve.isNotEmpty() && client === connection && currentSeed == seed && station == activeStation) {
                        music.saveRadioReserve(seed, cacheWindow(emptyList(), reserve, minutes), activeStation)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // An unavailable recommendation service must not touch playback or the saved reserve.
                }
            }
        }
        scope.launch {
            snapshotFlow {
                val nextIndex = queuedAudio?.selection?.index ?: (index + 1)
                Triple(client, offline, listOfNotNull(current, queue.getOrNull(nextIndex)).distinctBy { it.id })
            }
                .collectLatest { (conn, isOffline, tracks) ->
                    if (conn == null || isOffline) return@collectLatest
                    for (track in tracks) {
                        if (track.sparrowWaveform != null || track.id in waveformCache) continue
                        try {
                            if ("sparrowExperience" in capabilities) {
                                val wave = SparrowClient(conn).waveform(track.id)
                                if (wave.peak.isNotEmpty()) {
                                    if (waveformCache.size >= 64)
                                        waveformCache.remove(waveformCache.keys.first())
                                    waveformCache[track.id] = wave
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {}
                    }
                }
        }
        scope.launch {
            while (isActive) {
                delay(30.seconds)
                val identity = activeSession
                if (!busy && identity != null && offline) {
                    val routes =
                        if (nativeClient)
                            identity.routeCandidates()
                        else listOfNotNull(browserOrigin)
                    if (routes.distinct().any { verifiedRoute(it, identity.serverId) }) reconnect()
                } else if (!busy && identity != null) {
                    try {
                        refreshRoute()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {}
                    syncPreferences()
                }
            }
        }
        scope.launch {
            while (isActive) {
                delay(1000)
                val previous = scanStatus
                if (previous?.scanning == true && !offline && !busy &&
                    (page in serverSettingsPages || previous.isPortraitScan())) {
                    try {
                        client?.let {
                            val next = readScanStatus(it)
                            // A request can overlap navigation, logout or another refresh.
                            if (client !== it || busy || offline || scanStatus !== previous) return@let
                            scanStatus = next
                            if (previous.metadataRefreshEnded(next))
                                task { reloadMetadata(portraitsOnly = previous.isPortraitScan()) }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        if (page in serverSettingsPages && scanStatus === previous) error = safeError(failure)
                        else delay(4.seconds)
                    }
                }
                if (page in serverSettingsPages && sonicStatus?.active == true && !busy) {
                    try {
                        client?.let { sonicStatus = SonicClient(it).analysisStatus() }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        error = safeError(failure)
                    }
                }
            }
        }
        scope.launch { syncQueue() }
        scope.launch {
            while (isActive) {
                delay(30.seconds)
                if (dirty) queueSaveRequests.trySend(Unit)
                flushListening()
            }
        }
        scope.launch {
            while (isActive) {
                delay(100)
                try {
                    playbackLock.withLock {
                        if (loaded) {
                            val state = try {
                                audio.state()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                if (useCacheAfterStreamFailure()) return@withLock
                                throw failure
                            }
                            adoptQueuedAudio(state)
                            listeningPass?.sample(state)
                            if (radioActive && repeatMode == 0 && playing && queue.lastIndex - index <= 3) {
                                val remaining = (index..queue.lastIndex).sumOf {
                                    (queue[it].duration.takeIf { seconds -> seconds > 0 } ?: 180) * 1000L
                                } - state.positionMs
                                if (remaining <= 240_000) extendRadio()
                            }
                            val elapsed = state.positionMs - position
                            if (browserOrigin == null && !state.paused && !state.ended) {
                                if (state.buffering && !lastBuffering) {
                                    debugLog.media("Audio buffering: position=${state.positionMs} ms, bufferedAhead=${state.bufferedAheadMs?.let { "$it ms" } ?: "unknown"}")
                                    awaitingAudioProgress = true
                                } else if (!state.buffering && awaitingAudioProgress && elapsed in 1..2500) {
                                    debugLog.media("Audio advancing: position=${state.positionMs} ms, bufferedAhead=${state.bufferedAheadMs?.let { "$it ms" } ?: "unknown"}")
                                    awaitingAudioProgress = false
                                }
                                lastBuffering = state.buffering
                            }
                            if (playing && elapsed in 1..2500) listenedMs += elapsed
                            if (position != state.positionMs) dirty = true
                            position = state.positionMs
                            playing = !state.paused && !state.ended
                            val ahead = state.bufferedAheadMs
                            val previouslyDeferred = deferTransfers
                            if (!playing || localQuality != null) {
                                deferTransfers = false
                            } else if (state.buffering || ahead != null && ahead < 3_000) {
                                deferTransfers = true
                                steadyPlaybackMs = 0
                            } else if (deferTransfers) {
                                if (elapsed in 1..2500) steadyPlaybackMs += elapsed
                                if (steadyPlaybackMs >= 10_000 && (ahead == null || ahead >= 10_000))
                                    deferTransfers = false
                            }
                            if (previouslyDeferred != deferTransfers && playing && localQuality == null) {
                                debugLog.media("Cache transfers ${if (deferTransfers) "deferred" else "allowed"}: bufferedAhead=${ahead?.let { "$it ms" } ?: "unknown"}")
                            }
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
                                 val playContext = currentStation?.name ?: listeningCollection?.title
                                 scope.launch {
                                     try {
                                        if (client !== connection) return@launch
                                        mergeRecentPlays(listOf(RecentPlay(started, track.title, track.artist, track.album,
                                            track, track.sparrowRomanizedArtist)), playContext?.let { started to it })
                                        if (offline) {
                                            music.listened(track.id, started)
                                            return@launch
                                        }
                                        connection?.scrobble(track.id, started)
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
                                    setSleepTimer()
                                    requestQueueSave()
                                }
                            } else if (state.ended) {
                                advance(true)
                            } else {
                                recoverStalledStream(state, elapsed)
                            }
                        } else if (
                            !restoring &&
                                sleepDeadline > 0 &&
                                sleepDeadline <= Clock.System.now().toEpochMilliseconds()
                        ) {
                            if (waitingForRadio) playing = false
                            cancelQueueContinuation()
                            setSleepTimer()
                        } else if (waitingForRadio && playing) {
                            extendRadio()
                        }
                        prepareFollowingTrack()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    debugLog.incident("playback", "Player playback failed: ${diagnosticExceptionName(failure)}")
                    error = safeError(failure)
                    if (failure is IllegalStateException) {
                        finishListening("stop")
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
        val previous = scanStatus
        val next = readScanStatus(conn)
        scanStatus = next
        if (previous?.metadataRefreshEnded(next) == true)
            reloadMetadata(portraitsOnly = previous.isPortraitScan())
        scanSettings = if ("sparrowScanSettings" in capabilities) SparrowClient(conn).scanSettings() else null
        sonicStatus = if ("sparrowSonicManagement" in capabilities)
            SonicClient(conn).analysisStatus() else null
        sonicFailures = emptyList()
        librarySettings =
            if ("sparrowManagement" in capabilities) SparrowClient(conn).librarySettings() else null
    }

    fun saveRoots(roots: List<String>) = task {
        librarySettings = SparrowClient(requireNotNull(client)).setLibraryRoots(roots)
    }

    fun scan() = task { scanStatus = requireNotNull(client).startScan() }

    internal fun fetchMissingMetadata() = startMetadataRefresh { it.refreshMetadata() }

    internal fun findMissingArtwork() = startMetadataRefresh { it.findArtwork() }

    internal fun findMissingArtistPortraits() =
        startMetadataRefresh(portraitsOnly = true) { it.findMissingArtistPortraits() }

    private fun startMetadataRefresh(
        portraitsOnly: Boolean = false,
        start: suspend (SparrowClient) -> ScanStatus,
    ) = task {
        val conn = requireNotNull(client)
        metadataRefreshStarting = true
        try {
            val started = start(SparrowClient(conn))
            portraitScanStartedAt = started.startedAt.takeIf { portraitsOnly }
            scanStatus = started.copy(operation = "metadata")
            if (!started.scanning) reloadMetadata(portraitsOnly = portraitsOnly)
        } finally {
            metadataRefreshStarting = false
        }
    }

    private suspend fun readScanStatus(conn: OpenSubsonicClient): ScanStatus {
        val status = if ("sparrowScanReport" in capabilities) SparrowClient(conn).scanReport()
        else conn.scanStatus()
        // Older servers don't identify the kind of job; retain it for the request we started.
        val previous = scanStatus
        return if (status.operation == null && previous?.operation == "metadata" &&
            previous.startedAt == status.startedAt) status.copy(operation = "metadata") else status
    }

    fun fullScan() = task {
        scanStatus = SparrowClient(requireNotNull(client)).fullScan()
    }

    internal fun saveScanSettings(value: com.sidpatchy.sparrow.extensions.ScanSettings) = task {
        scanSettings = SparrowClient(requireNotNull(client)).setScanSettings(value)
    }

    internal fun setSonicEnabled(enabled: Boolean) = task {
        val conn = requireNotNull(client)
        sonicStatus = SonicClient(conn).setEnabled(enabled)
        capabilities = if (enabled) capabilities + setOf("sparrowSonicDiscovery", "sparrowSonicAnalysis")
            else capabilities - setOf("sparrowSonicDiscovery", "sparrowSonicAnalysis")
    }

    internal fun pauseSonic(paused: Boolean) = task {
        sonicStatus = SonicClient(requireNotNull(client)).setAnalysisPaused(paused)
    }

    internal fun retrySonic() = task {
        sonicStatus = SonicClient(requireNotNull(client)).retryAnalysis()
        sonicFailures = emptyList()
    }

    internal fun loadSonicFailures() = task {
        sonicFailures = SonicClient(requireNotNull(client)).analysisFailures(
            offset = sonicFailures.size
        ).let { sonicFailures + it }
    }

    fun loadMoreTracks() = task {
        if (!offline && page == "Tracks" && moreTracks) loadNextTracks()
    }

    private suspend fun loadNextTracks() {
        val next = requireNotNull(client).tracks(offset = tracks.size)
        tracks = tracks + next
        moreTracks = next.size == 100
    }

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

    internal fun saveUserPermissions(user: User, roles: Map<String, Boolean>, maxBitRate: Int) = task {
        requireNotNull(client).updateUserPermissions(user.username, roles, maxBitRate)
        refreshManagement()
        if (user.username == profile?.username) profile = users.first { it.username == user.username }
    }

    fun deactivate(user: User) = task {
        requireNotNull(client).deleteUser(user.username)
        refreshManagement()
    }

    suspend fun disconnect() {
        plexImportStatus = null
        waveformCache.clear()
        work?.cancelAndJoin()
        playbackLock.withLock {
            cancelStationStart()
            finishTrack("stop")
            withTimeoutOrNull(2000) { flushListening() }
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
                    metadataTarget = null
                    resumePending = false
                    playing = false
                    client = null
                    profile = null
                    queue = emptyList()
                    stopRadio()
                    resetQueueContinuation()
                    listeningHistory = null
                    heard.clear()
                    lastRecordedPlay = 0L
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
                    remainingTime = true
                    descending = false
                    users = emptyList()
                    librarySettings = null
                    scanStatus = null
                    portraitScanStartedAt = null
                    sonicStatus = null
                    sonicFailures = emptyList()
                    capabilities = emptySet()
                    moreAlbums = false
                    history.clear()
                    tabStacks.clear()
                    home = SavedHome()
                    recentlyAdded = emptyList()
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
                cancelStationStart()
                cancelQueueContinuation()
                finishTrack("stop")
                withTimeoutOrNull(2000) { flushListening() }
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
                stopRadio()
                try {
                    save()
                } finally {
                    audio.stop()
                }
            }
        } finally {
            audio.close()
            http.close()
            diagnostics.close()
            debugLog.close()
        }
    }
}
