@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.sidpatchy.sparrow.player

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import com.sidpatchy.sparrow.extensions.RecentPlay
import com.sidpatchy.sparrow.opensubsonic.Track
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRequestTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlinx.coroutines.*
import org.jetbrains.skiko.MainUIDispatcher

class ListenerProfileTest {
    private val totals = """"events":7,"tracks":4,"sessions":2,"listenedMs":7200000,"radioMs":1800000"""
    private val influences = """"visualization":{
        "tracks":[{"id":"a","title":"First Light","artist":"Paper Birds","strength":0.8},
            {"id":"b","title":"Lanterns","artist":"Paper Birds","strength":0.4},
            {"id":"c","title":"After Dark","artist":"The Band","strength":0.15}],
        "genres":[{"name":"Ambient","share":0.45},{"name":"Rock","share":0.35}] }"""
    private var response = "{$totals,$influences}"
    private var failLoad = false
    private var failReset = false
    private var failRadio = false
    private val metadataRequests = AtomicInteger()
    private var loads = 0
    private var resets = 0
    private var time = 0L

    // Keep scene disposal on the same thread as Compose's delayed layout callbacks.
    private fun withProfile(
        radio: Boolean = true, scale: Float = 1f, taste: Boolean = true, offline: Boolean = false,
        check: suspend ImageComposeScene.(PlayerController) -> Unit,
    ) = runBlocking(MainUIDispatcher) {
        val http = playerServer(taste = taste, sonic = radio) { call, method ->
            if (offline) {
                assertFalse(method.endsWith("TasteProfile"))
                throw HttpRequestTimeoutException(call)
            }
            fun track(id: String, title: String) = """{"id":"$id","title":"$title","artist":"Paper Birds","duration":180}"""
            fun failed() = respond("""{"subsonic-response":{"status":"failed","error":{"code":70,"message":"Unavailable"}}}""")
            val body = when (method) {
                "getUser" -> """"user":{"username":"${call.url.parameters["username"]}","streamRole":true}"""
                "getSparrowTasteProfile" -> {
                    assertEquals("true", call.url.parameters["includeVisualization"])
                    loads++
                    if (failLoad) return@playerServer failed()
                    """"tasteProfile":$response"""
                }
                "resetSparrowTasteProfile" -> {
                    resets++
                    if (failReset) return@playerServer failed()
                    """"tasteProfile":{"events":0,"tracks":0,"sessions":0,"listenedMs":0,"radioMs":0}"""
                }
                "getSong" -> {
                    val id = call.url.parameters["id"]!!
                    metadataRequests.incrementAndGet()
                    when (id) {
                        "a" -> """"song":${track("a", "First Light")}"""
                        "b" -> """"song":${track("b", "Lanterns")}"""
                        else -> return@playerServer failed()
                    }
                }
                "getSongsByGenre" -> {
                    assertEquals("Ambient", call.url.parameters["genre"])
                    """"songsByGenre":{"song":[${track("a", "First Light")}]}"""
                }
                "startSparrowRadio" -> {
                    if (failRadio) return@playerServer failed()
                    """"sonicRadio":{"stationId":"radio","revision":1,"entry":[${track("r", "Radio track")}]}"""
                }
                else -> return@playerServer null
            }
            respond("""{"subsonic-response":{"status":"ok",$body}}""")
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val controller = PlayerController(scope, http, RecordingAudio()) {}
        try {
            val store = memoryStore()
            if (offline) {
                val account = SavedConnection("https://example.test", "listener", credentialKind = "apiKey", tasteProfile = true)
                store.rememberConnection(account)
                store.rememberCredential(account, "fixture")
                store.saveHome(account, SavedHome(plays = listOf(RecentPlay(1000, "Previous play"))))
            }
            controller.attachPersistence(store)
            controller.music.configure(controller.music.preferences.copy(cacheMiB = 0, coverMotion = false))
            if (offline) controller.restoreLastSession()
            else controller.login("https://example.test", "listener", "fixture", apiKey = true)
            awaitSnapshot { !controller.busy }
            assertEquals(offline, controller.offline)
            controller.selectSettingsSection("Account")
            awaitSnapshot { !controller.busy }
            controller.navigate("Listener profile")
            awaitSnapshot { !controller.busy }
            ImageComposeScene(1100, 1600, Density(1f, scale), coroutineContext = coroutineContext) {
                PlayerScreen(controller, "")
            }.use { it.check(controller) }
        } finally {
            scope.cancel()
            http.close()
        }
    }

    private suspend fun ImageComposeScene.frame() {
        Snapshot.sendApplyNotifications()
        time += 100_000_000L
        render(time).close()
        yield()
    }

    private fun ImageComposeScene.find(text: String, clickable: Boolean = false) =
        semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }.firstOrNull { node ->
            (!clickable || node.config.getOrNull(SemanticsActions.OnClick) != null) &&
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.contains(text) }
        }

    private suspend fun ImageComposeScene.waitFor(text: String, clickable: Boolean = false): SemanticsNode {
        withTimeoutOrNull(5000) {
            do { frame() } while (find(text, clickable) == null)
        }
        return assertNotNull(find(text, clickable), text)
    }

    private suspend fun ImageComposeScene.click(text: String) {
        assertTrue(waitFor(text, clickable = true).config[SemanticsActions.OnClick].action!!.invoke())
        frame()
    }

    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    private suspend fun ImageComposeScene.press(key: Key, shift: Boolean = false) {
        sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown, isShiftPressed = shift))
        sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp, isShiftPressed = shift))
        repeat(5) { frame() }
    }

    @Test
    fun explainsRelativeInfluenceAndKeepsGenreSharesSeparateFromTime() = withProfile {
        waitFor("TOP INFLUENCE")
        waitFor("2 of your 3")
        waitFor("45%")
        waitFor("Other genres")
        waitFor("20%")
        waitFor("Radio · 30 min (25%)")
        waitFor("Other listening · 1 hr 30 min")
        waitFor("4 tracks in 2 sessions")
        waitFor("7 plays")
        val tracks = waitFor("Track influence").boundsInRoot
        val genres = waitFor("Genre mix").boundsInRoot
        assertTrue(genres.left > tracks.right && genres.top == tracks.top)
        val second = waitFor("Lanterns", clickable = true)
        assertEquals("2 Lanterns, Paper Birds, 50% of the top track’s influence",
            second.config[SemanticsProperties.ContentDescription].single())
        assertNull(find("After Dark", clickable = true))
        assertNotNull(find("After Dark"))
        click("How it works")
        waitFor("“Lanterns” has 50%")
        waitFor("Ambient accounts for 45%")
        waitFor("40% of a track")
        waitFor("45 days ago")
        constraints = Constraints.fixed(390, 1600)
        repeat(4) { frame() }
        click("Close")
        assertTrue(waitFor("Genre mix").boundsInRoot.top > waitFor("After Dark").boundsInRoot.bottom)
        assertEquals(1, loads)
    }

    @Test
    fun guideScrollsIndependentlyAtLargeTextAndClosesOnEscape() = withProfile(scale = 2f) {
        constraints = Constraints.fixed(320, 480)
        click("How it works")
        val lastParagraph = waitFor("including Plex imports")
        val close = waitFor("Close", clickable = true)
        val footer = close.boundsInRoot
        assertTrue(footer.height >= 48f && footer.bottom <= 480)
        assertTrue(close.config[SemanticsProperties.Focused])
        val scroll = generateSequence(lastParagraph) { it.parent }
            .firstNotNullOf { it.config.getOrNull(SemanticsActions.ScrollBy)?.action }
        assertTrue(scroll(0f, 10_000f))
        repeat(10) { frame() }
        val last = waitFor("including Plex imports").boundsInRoot
        assertTrue(last.height > 0 && last.bottom <= footer.top)
        assertEquals(footer, waitFor("Close", clickable = true).boundsInRoot)
        press(Key.Escape)
        assertNull(find("How Sparrow learns"))
        assertNotNull(find("How it works", clickable = true))
        assertEquals(1, loads)
    }

    @Test
    fun tabStaysInTheConfirmationAndReachesTheScrollableGuide() = withProfile { c ->
        click("Reset listener profile")
        // Wait for the scrollable warning to measure before checking the tab order.
        repeat(4) { frame() }
        fun focused() = semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
            .single { it.config.getOrNull(SemanticsProperties.Focused) == true }
            .config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text
        assertEquals("Cancel", focused())
        for (reverse in listOf(false, true)) {
            press(Key.Tab, shift = reverse)
            assertEquals("Reset profile", focused())
            press(Key.Tab, shift = reverse)
            assertEquals("Cancel", focused())
        }
        press(Key.Enter)
        waitFor("Track influence")
        assertFalse(c.shortcutBlocked)
        assertEquals(0, resets)

        constraints = Constraints.fixed(640, 320)
        click("How it works")
        val guide = waitFor("Reading the bars")
        val range = generateSequence(guide) { it.parent }
            .firstNotNullOf { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) }
        assertEquals(0f, range.value())
        press(Key.Tab)
        press(Key.PageDown)
        assertTrue(range.value() > 0f)
        press(Key.Escape)
        assertNull(find("How Sparrow learns"))
        assertFalse(c.shortcutBlocked)
        assertEquals("Listener profile", c.page)
    }

    @Test
    fun playsTheChosenTrackStartsPersonalRadioAndOpensTheGenre() = withProfile { c ->
        click("Lanterns")
        awaitSnapshot { c.current?.id == "b" && c.playing }
        click("Play Your Radio")
        awaitSnapshot { c.currentStation?.key == "personal" && c.current?.id == "r" }
        c.togglePlayback().join()
        click("Resume Your Radio")
        awaitSnapshot { c.playing }
        click("Ambient")
        awaitSnapshot { c.page == "Genre: Ambient" }
        assertEquals("a", c.tracks.single().id)
        c.back()
        waitFor("Genre mix")
    }

    @Test
    fun failedStationStartKeepsTheProfileAndAllowsRetry() = withProfile { c ->
        failRadio = true
        click("Play Your Radio")
        waitFor("Couldn't start radio")
        assertNotNull(find("First Light"))
        failRadio = false
        click("Play Your Radio")
        awaitSnapshot { c.playing && c.currentStation?.key == "personal" }
        waitFor("Now playing", clickable = true)
        assertNull(find("Couldn't start radio"))
        assertEquals(1, loads)
    }

    @Test
    fun showsListeningHistoryWithoutInventingTimeOrRequiringRadio() {
        response = """{"events":0,"tracks":0,"sessions":0,"listenedMs":0,"radioMs":0,$influences}"""
        withProfile(radio = false, scale = 2f) {
            constraints = Constraints.fixed(320, 1600)
            waitFor("First Light")
            waitFor("Personal radio is unavailable")
            waitFor("Your history can shape your radio")
            assertNull(find("Play Your Radio"))
            assertNull(find("Radio ·"))
            assertTrue(waitFor("How it works", clickable = true).boundsInRoot.height >= 48f)
        }
    }

    @Test
    fun singleTrackUsesQueueMetadataAndReportsShortPlays() {
        response = """{"events":1,"tracks":1,"sessions":1,"listenedMs":52000,"radioMs":52000,
            "visualization":{"tracks":[{"id":"c","title":"After Dark","artist":"The Band","strength":0.08}],
            "genres":[{"name":"Folk","share":1.0}]}}"""
        withProfile { c ->
            c.play(listOf(Track("c", "After Dark", artist = "The Band", duration = 90))).join()
            waitFor("After Dark")
            waitFor("Radio · 52 sec (100%)")
            waitFor("Other listening · 0 sec")
            waitFor("1 track in 1 session")
            assertTrue(waitFor("Folk", clickable = true).boundsInRoot.height >= 48f)
            assertNull(find("Track influence"))
            assertNull(find("Other genres"))
            assertEquals(0, metadataRequests.get())
            click("How it works")
            waitFor("Folk accounts for 100%")
            assertNull(find("Reading the bars"))
        }
    }

    @Test
    fun twoTracksByOneArtistAndShortSessionsUseClearComparisons() {
        response = """{"events":2,"tracks":2,"sessions":1,"listenedMs":125000,"radioMs":12000,
            "visualization":{"tracks":[{"id":"a","title":"First Light","artist":"Paper Birds","strength":0.9},
                {"id":"b","title":"Lanterns","artist":"Paper Birds","strength":0.3}],"genres":[]}}"""
        withProfile {
            waitFor("both of your most influential tracks")
            waitFor("2 min 5 sec")
            waitFor("Radio · 12 sec (10%)")
            waitFor("Other listening · 1 min 53 sec")
            waitFor("2 plays across 2 tracks in 1 session")
            assertNull(find("Genre mix"))
        }
    }

    @Test
    fun equalWeightsDontSuggestOneTrackOutranksTheRest() {
        response = """{$totals,${influences.replace("0.4}", "0.8}").replace("0.15}", "0.8}")}}"""
        withProfile {
            waitFor("These tracks have equal influence")
            click("How it works")
            waitFor("“First Light” and “Lanterns” have equal influence")
        }
    }

    @Test
    fun aShortGenreListAndListeningTotalsFitBesideSixNearlyEqualTracks() {
        val tracks = (1..6).joinToString {
            """{"id":"$it","title":"Song $it","artist":"Paper Birds","strength":${1 - it * .0001}}"""
        }
        response = """{$totals,"visualization":{"tracks":[$tracks],
            "genres":[{"name":"Ambient","share":0.7},{"name":"Folk","share":0.3}]}}"""
        withProfile {
            waitFor("within 1% of each other")
            val folk = waitFor("Folk", clickable = true).boundsInRoot
            val time = waitFor("Listening since reset").boundsInRoot
            val lastTrack = waitFor("Song 6").boundsInRoot
            assertTrue(folk.height >= 48f && folk.bottom < time.top)
            assertTrue(time.left > lastTrack.right && time.top < lastTrack.top)
            click("How it works")
            waitFor("“Song 1” and “Song 2” have nearly equal influence")
        }
    }

    @Test
    fun longGenreNamesKeepWholeWordsAndLeaveRoomForOtherGenres() {
        val genre = "Modern classical / Contemporary piano"
        response = "{$totals,${influences.replace("Ambient", genre)}}"
        withProfile {
            for (width in listOf(626, 900, 1060)) {
                constraints = Constraints.fixed(width, 1600)
                val row = waitFor(genre, clickable = true).boundsInRoot
                val name = semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false).single {
                    it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == genre
                }
                val layouts = mutableListOf<TextLayoutResult>()
                assertTrue(name.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
                val layout = layouts.single()
                assertFalse(layout.didOverflowHeight)
                for (word in genre.split(' ')) {
                    val start = genre.indexOf(word)
                    assertEquals(layout.getLineForOffset(start), layout.getLineForOffset(start + word.lastIndex), word)
                }
                val remainder = waitFor("Other genres").boundsInRoot
                assertTrue(remainder.height >= 48 && remainder.top >= row.bottom)
                assertTrue(remainder.bottom < waitFor("Listening since reset").boundsInRoot.top)
            }
        }
    }

    @Test
    fun aRestoredOfflineProfileDoesNotOfferReset() = withProfile(offline = true) {
        waitFor("Reconnect to view your listener profile")
        assertNull(find("Reset listener profile"))
        assertNull(find("Play Your Radio"))
    }

    @Test
    fun switchingAccountsDropsThePreviousProfileAndItsResetConfirmation() = withProfile { c ->
        waitFor("First Light")
        click("Reset listener profile")
        waitFor("Reset your listener profile?")
        c.disconnect()
        response = """{"events":0,"tracks":0,"sessions":0,"listenedMs":0,"radioMs":0,
            "visualization":{"tracks":[],"genres":[]}}"""
        c.login("https://example.test", "other", "another-fixture", apiKey = true)
        awaitSnapshot { !c.busy && c.profile?.username == "other" }
        c.selectSettingsSection("Account")
        awaitSnapshot { !c.busy }
        c.navigate("Listener profile")
        awaitSnapshot { !c.busy }
        waitFor("Your radio starts here")
        assertNull(find("First Light"))
        assertNull(find("Reset your listener profile?"))
        assertFalse(c.shortcutBlocked)
        assertEquals(2, loads)
        assertEquals(0, resets)
    }

    @Test
    fun unavailableProfilesMakeNoRequests() = withProfile(taste = false) {
        waitFor("doesn’t support listener profiles")
        assertEquals(0, loads)
        assertNull(find("Reset listener profile"))
    }

    @Test
    fun loadAndUncertainResetRetryByReadingTheServer() {
        failLoad = true
        withProfile {
            waitFor("Couldn’t load")
            failLoad = false
            click("Tap to load")
            waitFor("Genre mix")
            assertEquals(2, loads)
            failReset = true
            click("Reset listener profile")
            click("Reset profile")
            waitFor("Couldn’t confirm the reset")
            assertNull(find("First Light"))
            response = """{$totals,"visualization":{"tracks":[],"genres":[]}}"""
            click("Tap to load")
            waitFor("No recent influences yet")
            waitFor("7 plays")
            assertEquals(3, loads)
            assertEquals(1, resets)
            assertNull(find("First Light"))
        }
    }

    @Test
    fun olderServersShowOnlyTheTotalsTheyProvide() {
        response = "{$totals}"
        withProfile {
            waitFor("Radio · 30 min (25%)")
            waitFor("without a track or genre breakdown")
            assertNull(find("Track influence"))
            assertNull(find("Genre mix"))
            assertNotNull(find("Reset listener profile", clickable = true))
        }
    }

    @Test
    fun resetWarningScrollsAboveBothActionsInShortLandscapeWindows() = withProfile(scale = 2f) { c ->
        constraints = Constraints.fixed(640, 320)
        click("Reset listener profile")
        repeat(4) { frame() }
        val warning = waitFor("This can’t be undone.")
        val exit = waitFor("Cancel", clickable = true)
        assertTrue(exit.config[SemanticsProperties.Focused])
        assertTrue(c.shortcutBlocked)
        val cancel = exit.boundsInRoot
        val reset = waitFor("Reset profile", clickable = true).boundsInRoot
        assertTrue(cancel.height >= 48f && reset.height >= 48f)
        assertFalse(cancel.overlaps(reset))
        assertTrue(maxOf(cancel.bottom, reset.bottom) <= 320)
        val scroll = generateSequence(warning) { it.parent }
            .firstNotNullOf { it.config.getOrNull(SemanticsActions.ScrollBy)?.action }
        assertTrue(scroll(0f, 10_000f))
        repeat(10) { frame() }
        val visible = waitFor("This can’t be undone.").boundsInRoot
        assertTrue(visible.height >= 40f && visible.bottom <= minOf(cancel.top, reset.top))
        assertEquals(cancel, waitFor("Cancel", clickable = true).boundsInRoot)
        click("Cancel")
        waitFor("Track influence")
        assertFalse(c.shortcutBlocked)
        assertEquals(0, resets)
    }

    @Test
    fun resetRequiresConfirmationAndRemovesRecentInfluences() = withProfile { c ->
        click("Reset listener profile")
        click("Cancel")
        waitFor("Track influence")
        assertEquals(0, resets)
        click("Reset listener profile")
        constraints = Constraints.fixed(390, 844)
        repeat(4) { frame() }
        click("Reset profile")
        waitFor("Your radio starts here")
        assertEquals(1, resets)
        assertEquals(1, loads)
        assertNull(find("First Light"))
        assertNull(find("Genre mix"))
        assertNull(find("Radio ·"))
        click("Browse albums")
        awaitSnapshot { c.page == "Albums" }
    }

    @Test
    fun aSmallShareIsDistinctFromNoneAndFromTheWhole() {
        assertEquals("0%", profilePercent(0.0))
        assertEquals("<1%", profilePercent(.002))
        assertEquals("36%", profilePercent(.358))
        assertEquals(">99%", profilePercent(.999))
        assertEquals("100%", profilePercent(1.0))
    }
}
