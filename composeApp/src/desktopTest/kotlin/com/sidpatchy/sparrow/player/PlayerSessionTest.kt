package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.Track
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

class PlayerSessionTest {
    private class MemoryStorage : PlayerStorage {
        val values = mutableMapOf<String, String>()

        override fun read(key: String) = values[key]

        override fun write(key: String, value: String) {
            values[key] = value
        }

        override fun remove(key: String) {
            values.remove(key)
        }
    }

    @Test
    fun theaterHasItsOwnNavigationButSharesPlaybackAndSignOut() = runBlocking {
        val storage = MemoryStorage()
        val desktop = PlayerSessionStore(storage)
        val theater = PlayerSessionStore(storage, theater = true)
        val listener = SavedConnection("https://music.example", "alice", "apiKey")
        val window = SavedWindow(1120f, 768f, 100f, 150f, "Maximized")
        desktop.rememberConnection(listener)
        desktop.saveWindow(window)
        desktop.saveNavigation(listener, SavedNavigation("Settings", ScreenBookmark("Server")))
        desktop.saveNavigation(listener, SavedNavigation("Downloads"), offline = true)
        assertNull(theater.navigation(listener))
        assertNull(theater.navigation(listener, offline = true))

        theater.saveNavigation(listener, SavedNavigation("Search", search = "Theater"))
        theater.saveNavigation(listener, SavedNavigation("Library"), offline = true)
        theater.savePlayback(listener, listOf(Track("song", "Song")), SavedPlayback(position = 12_000))
        assertEquals("Settings", desktop.navigation(listener)?.tab)
        assertEquals("Downloads", desktop.navigation(listener, offline = true)?.tab)
        assertEquals("Theater", theater.navigation(listener)?.search)
        assertEquals("Library", theater.navigation(listener, offline = true)?.tab)
        assertEquals(12_000L, desktop.playback(listener)?.position)
        assertEquals("song", desktop.queue(listener)?.tracks?.single()?.id)
        desktop.forget(listener)
        assertNull(theater.connection())
        assertNull(theater.navigation(listener))
        assertNull(theater.navigation(listener, offline = true))
        assertEquals(window, desktop.window())
    }

    @Test
    fun browsingArtworkSurvivesRestartAndEvictsWithoutTouchingPinnedArtwork() = runBlocking {
        val storage = MemoryStorage()
        val identity = SavedConnection("https://music.example", "alice")
        val store = PlayerSessionStore(storage)
        val bytes = ByteArray(350_000) { 42 }
        store.saveArtwork(identity, "a", byteArrayOf(1))
        store.saveBrowsingArtwork(identity, "a", 128, "one", bytes, 1)
        store.saveBrowsingArtwork(identity, "b", 128, "two", bytes, 1)
        val reopened = PlayerSessionStore(storage)
        assertContentEquals(bytes, reopened.browsingArtwork(identity, "a", 128)?.bytes)
        assertNull(reopened.browsingArtwork(identity.copy(username = "bob"), "a", 128))
        reopened.saveBrowsingArtwork(identity, "c", 128, "three", bytes, 1)
        assertNull(reopened.browsingArtwork(identity, "b", 128))
        assertEquals("one", reopened.browsingArtwork(identity, "a", 128)?.etag)
        reopened.trimBrowsingArtwork(identity, 0)
        assertEquals(0L, reopened.browsingArtworkUsage(identity))
        assertNull(reopened.browsingArtwork(identity, "a", 128))
        assertContentEquals(byteArrayOf(1), reopened.artwork(identity, "a"))
    }

    @Test
    fun savingASecondSetKeepsOtherSetsAndSharingTheAudioKeepsPlaylistOrder() = runBlocking {
        val storage = MemoryStorage()
        val store = PlayerSessionStore(storage)
        val listener = SavedConnection("https://music.example", "alice")
        val first =
            OfflineMusic(this).apply {
                attach(store)
                open(listener)
            }
        val other =
            OfflineMusic(this).apply {
                attach(PlayerSessionStore(storage))
                open(listener)
            }
        val song = Track("song", "Song", duration = 180)
        val quality = DownloadQuality()
        val playlist = DownloadSet("playlist:1", "Twice", listOf(song, song), quality)
        val album = DownloadSet("album:1", "Edition", listOf(song), quality)
        first.pin(playlist).join()
        other.pin(album).join()
        assertEquals(listOf(playlist, album), store.media(listener).sets)
        first.unpin(playlist.id).join()
        assertEquals(listOf(album), store.media(listener).sets)
        assertEquals(SavedMedia(), store.media(listener.copy(username = "bob")))
        assertEquals(2_880_000L, quality.estimate(song))
    }

    @Test
    fun restoresOrderedDuplicatesAndExactNavigationForTheSameListener() = runBlocking {
        val storage = MemoryStorage()
        val alice = SavedConnection("https://music.example", "alice", "password")
        val bob = alice.copy(username = "bob")
        val first = Track("one", "First", duration = 300)
        val second = Track("two", "Second", duration = 240)
        val queue = listOf(first, second, first)
        val nav =
            SavedNavigation(
                tab = "Search",
                screen = ScreenBookmark("Album", albumId = "edition-2"),
                history = listOf(ScreenBookmark("Search", returnToPlayer = true)),
                search = "First",
                expanded = true,
                queueTab = 0,
            )
        val playback =
            SavedPlayback(
                index = 2,
                position = 123456,
                volume = 37,
                repeat = 2,
                sleepDeadline = 1_800_000_000_000,
            )
        val store = PlayerSessionStore(storage)
        store.rememberConnection(alice)
        store.saveNavigation(alice, nav)
        // Older installations included scroll offsets in their navigation checkpoint.
        val navigationKey = "${alice.server}\u001f${alice.username}\u001fnavigation"
        storage.write(
            navigationKey,
            storage.read(navigationKey)!!.dropLast(1) +
                ""","scrolls":{"Search:Album:edition-2:main":{"index":12,"offset":19}}}""",
        )
        store.savePlayback(alice, queue, playback)
        store.saveNavigation(bob, SavedNavigation(tab = "Library"))

        val reopened = PlayerSessionStore(storage)
        assertEquals(alice, reopened.connection())
        assertEquals(nav, reopened.navigation(alice))
        reopened.saveNavigation(alice, nav)
        assertFalse(storage.read(navigationKey)!!.contains("\"scrolls\""))
        assertEquals(queue, reopened.queue(alice)?.tracks)
        val restored = reopened.playback(alice)!!
        assertEquals(reopened.queue(alice)?.signature, restored.queueSignature)
        assertEquals(playback, restored.copy(queueSignature = 0))
        assertNull(reopened.playback(bob))
        reopened.savePlayback(
            alice,
            listOf(second),
            playback.copy(index = 0, sleepDeadline = 0, sleepBoundary = "track"),
        )
        assertNotEquals(restored.queueSignature, reopened.playback(alice)?.queueSignature)
        assertEquals("track", reopened.playback(alice)?.sleepBoundary)
        reopened.forget(alice)
        assertNull(reopened.connection())
        assertNull(reopened.navigation(alice))
        assertNull(reopened.queue(alice))
        assertNull(reopened.playback(alice))
        assertEquals("Library", reopened.navigation(bob)?.tab)
    }

    @Test
    fun offlineLibraryExcludesCacheOnlyTracksAndPreservesPlaylistOccurrences() = runBlocking {
        val a = Track("a", "A", "Artist", "Album", "edition", "cover", artistId = "artist")
        val b = Track("b", "B")
        val cache = Track("cache", "Temporary")
        val quality = DownloadQuality()
        val media =
            SavedMedia(
                sets =
                    listOf(
                        DownloadSet("album:edition", "Album", listOf(a), quality),
                        DownloadSet("playlist:1", "Playlist", listOf(a, b, a), quality),
                    ),
                copies = listOf(a, b, cache).associate { it.id to LocalCopy(it, quality, 100) },
            )
        assertEquals(listOf(a, b), media.downloadedTracks)
        assertEquals(listOf(a), media.downloadedAlbums.single().song)
        assertEquals(listOf(a, b, a), media.downloadedPlaylists.single().entry)
        assertEquals("edition", media.downloadedArtists.single().album.single().id)
        val store = PlayerSessionStore(MemoryStorage())
        val identity = SavedConnection("https://music.example", "alice", serverId = "instance")
        store.editMedia(identity) { media }
        val local = identity.copy(localOverride = "http://192.168.0.100:4040")
        assertEquals(media, store.media(local))
        store.saveNavigation(identity, SavedNavigation(tab = "Search"))
        store.saveNavigation(local, SavedNavigation(tab = "Library"), offline = true)
        assertEquals("Search", store.navigation(local)?.tab)
        assertEquals("Library", store.navigation(identity, offline = true)?.tab)
    }
}
