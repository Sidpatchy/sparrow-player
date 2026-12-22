package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.extensions.ArtworkOption
import com.sidpatchy.sparrow.extensions.CatalogMetadata
import com.sidpatchy.sparrow.opensubsonic.Album
import com.sidpatchy.sparrow.opensubsonic.Artist
import com.sidpatchy.sparrow.opensubsonic.Credentials
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking

class MetadataArtworkTest {
    @Test
    fun showsSourceWidthBeforeHeightOnlyWhenBothAreKnown() {
        val option = ArtworkOption("1", "Artist photo", "web", "option:1")
        assertEquals("1600 × 2400 px", option.copy(width = 1600, height = 2400).resolution)
        assertNull(option.resolution)
        assertNull(option.copy(width = 1200).resolution)
        assertNull(option.copy(width = 0, height = 800).resolution)
        assertNull(option.copy(width = 800, height = -1).resolution)
        assertNull(option.previewResolution)
        assertEquals("Artist photo", option.resolutionLabel)
    }

    @Test
    fun distinguishesTheOriginalFromTheStoredCopyAndHandlesOlderArtwork() {
        val cached = ArtworkOption("1", "Photo", "web", "option:1", cachedWidth = 1000, cachedHeight = 666)
        assertEquals("1000 × 666 px", cached.resolution)
        assertEquals("Cached · Photo", cached.resolutionLabel)
        assertEquals("Cached: 1000 × 666 px", cached.previewResolution)
        val large = cached.copy(width = 2400, height = 1600)
        assertEquals("Photo", large.resolutionLabel)
        assertEquals("2400 × 1600 px", large.resolution)
        assertEquals("Source: 2400 × 1600 px · Cached: 1000 × 666 px", large.previewResolution)
        assertEquals("Source: 1000 × 666 px", cached.copy(width = 1000, height = 666).previewResolution)
        assertNull(cached.copy(cachedHeight = null).resolution)
    }

    @Test
    fun showsTheCurrentOnlineSizeForAutomaticAndManualChoicesButNeverForAnUpload() {
        val photo = ArtworkOption("1", "Photo", "web", "option:1", width = 1600, height = 1200)
        val auto = photo.copy(id = "2", coverArt = "option:2", current = true)
        val artist = CatalogMetadata("artist", "a", emptyMap(), artworkOptions = listOf(photo, auto))
        assertEquals(auto, artist.currentOnlineArtwork)
        val legacy = artist.copy(artworkOptions = listOf(photo))
        assertNull(legacy.currentOnlineArtwork)
        assertEquals(photo, legacy.copy(selectedArtwork = photo.id).currentOnlineArtwork)
        assertNull(artist.copy(overridePortrait = true).currentOnlineArtwork)
        assertNull(legacy.copy(uploadedArtwork = true, selectedArtwork = photo.id).currentOnlineArtwork)
    }

    @Test
    fun portraitScanFollowsTheListenerOutOfSettingsAndUpdatesSavedArtistPages() = checkPortraitRefresh()

    @Test
    fun anotherJobStartingBetweenPollsDoesNotHideTheCompletedPortraitScan() =
        checkPortraitRefresh(nextJob = true)

    @Test
    fun aPortraitScanThatAlreadyFinishedRefreshesWithoutPolling() =
        checkPortraitRefresh(immediate = true)

    private fun checkPortraitRefresh(nextJob: Boolean = false, immediate: Boolean = false) = runBlocking<Unit> {
        val started = AtomicBoolean()
        val finished = AtomicBoolean()
        val albumRequests = AtomicInteger()
        val polls = AtomicInteger()
        val http = playerServer { request, method ->
            val portrait = if (finished.get()) ""","coverArt":"portrait"""" else ""
            val artist = """{"id":"a","name":"Artist","albumCount":1$portrait}"""
            val album = """{"id":"b","artistId":"a","name":"Record","coverArt":"cover"}"""
            if (method == "refreshSparrowMetadata") {
                started.set(true)
                finished.set(immediate)
            }
            if (method == "getScanStatus" && started.get()) polls.incrementAndGet()
            if (method == "getCoverArt") return@playerServer respond(
                requireNotNull(request.url.parameters["id"]).toByteArray(),
                headers = headersOf(HttpHeaders.ContentType, "image/png"),
            )
            val body = when (method) {
                "getUser" -> """"user":{"username":"listener","adminRole":true}"""
                "getUsers" -> """"users":{}"""
                "getArtists" -> """"artists":{"index":[{"artist":[$artist]}]}"""
                "getArtist" -> """"artist":{"id":"a","name":"Artist","album":[$album]$portrait}"""
                "getAlbum" -> {
                    albumRequests.incrementAndGet()
                    """"album":$album"""
                }
                "refreshSparrowMetadata", "getScanStatus" -> when {
                    !started.get() -> null
                    nextJob && finished.get() -> """"scanStatus":{"scanning":true,"operation":"scan","startedAt":124}"""
                    else -> """"scanStatus":{"scanning":${!finished.get()},"operation":"metadata","startedAt":123}"""
                }
                else -> null
            }
            body?.let { respond("""{"subsonic-response":{"status":"ok",$it}}""") }
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val c = PlayerController(scope, http, RecordingAudio()) {}
        try {
            c.attachPersistence(memoryStore())
            c.music.configure(c.music.preferences.copy(unmeteredOnly = false))
            c.login("https://${UUID.randomUUID()}.example", "listener", "test", true)
            awaitSnapshot { !c.busy && c.client != null }
            c.navigate("Library")
            awaitSnapshot { !c.busy && c.page == "Library" }
            c.openArtist(c.artists.single())
            awaitSnapshot { !c.busy && c.selectedArtist?.name == "Artist" }
            assertNull(c.selectedArtist?.coverArt)
            val album = c.albums.single()
            c.music.pin(DownloadSet("album:b", album.name, emptyList(), DownloadQuality(), album)).join()
            c.selectSettingsSection("Server")
            awaitSnapshot { !c.busy && c.page == "Server" }
            c.findMissingArtistPortraits()
            if (!immediate) {
                awaitSnapshot { !c.busy && c.findingArtistPortraits }
                c.navigate("Search")
                awaitSnapshot { !c.busy && c.page == "Search" }
                assertTrue(c.findingArtistPortraits)
                finished.set(true)
            }
            awaitSnapshot { !c.busy && c.artists.single().coverArt == "portrait" }
            assertFalse(c.findingArtistPortraits)
            assertEquals(nextJob, c.scanStatus?.scanning)
            assertEquals(if (nextJob) 124L else 123L, c.scanStatus?.startedAt)
            assertEquals(if (immediate) "Server" else "Search", c.page)
            if (immediate) assertEquals(0, polls.get())
            c.navigate("Library")
            awaitSnapshot { !c.busy && c.selectedArtist?.name == "Artist" }
            assertEquals("portrait", c.selectedArtist?.coverArt)
            assertEquals("cover", c.selectedArtist?.album?.single()?.coverArt)
            assertEquals("portrait", c.albums.single().sparrowArtistCoverArt)
            assertEquals("cover", c.albums.single().coverArt)
            awaitSnapshot { c.music.library.sets.single().album?.sparrowArtistCoverArt == "portrait" }
            assertContentEquals("portrait".toByteArray(), c.music.artwork("portrait"))
            assertEquals(0, albumRequests.get())
            assertNull(c.error)
        } finally {
            scope.cancel()
            http.close()
        }
    }

    @Test
    fun offlinePortraitsFetchOncePerArtistAndPreserveSavedImagesOnFailure() = runBlocking {
        val owner = SavedConnection("https://example.test", "listener")
        val store = memoryStore()
        val music = OfflineMusic(this).apply { attach(store); open(owner) }
        val requests = mutableListOf<String>()
        val http = playerServer { request, method ->
            assertEquals("getCoverArt", method)
            val id = requireNotNull(request.url.parameters["id"])
            requests.add(id)
            if (id == "unavailable") respond("", HttpStatusCode.ServiceUnavailable)
            else respond(id.toByteArray())
        }
        try {
            val client = OpenSubsonicClient(owner.server, http, Credentials.ApiKey("key"))
            val artists = listOf(Artist("a", "First", "new"), Artist("b", "Second", "unavailable"))
                .associateBy { it.id }
            val albums = listOf(
                Album("1", "One", artistId = "a", coverArt = "cover", sparrowArtistCoverArt = "old"),
                Album("2", "Two", artistId = "a"),
                Album("3", "Three", artistId = "b", sparrowArtistCoverArt = "existing"),
            )
            for (album in albums)
                music.pin(DownloadSet("album:${album.id}", album.name, emptyList(), DownloadQuality(), album)).join()
            store.saveArtwork(owner, "old", byteArrayOf(1))
            store.saveArtwork(owner, "existing", byteArrayOf(2))
            music.configure(music.preferences.copy(pauseTransfers = true, unmeteredOnly = false))
            music.refreshSavedPortraits(client, artists)
            assertEquals(emptyList(), requests)
            assertEquals(albums, music.library.sets.map { it.album })
            music.configure(music.preferences.copy(pauseTransfers = false))
            music.refreshSavedPortraits(client, artists)
            assertEquals(listOf("new", "unavailable"), requests)
            assertNull(music.artwork("old"))
            assertContentEquals(byteArrayOf(2), music.artwork("existing"))
            assertContentEquals("new".toByteArray(), music.artwork("new"))
            val expected = albums.map { if (it.artistId == "a") it.copy(sparrowArtistCoverArt = "new") else it }
            assertEquals(expected, store.media(owner).sets.map { it.album })
        } finally {
            http.close()
        }
    }
}
