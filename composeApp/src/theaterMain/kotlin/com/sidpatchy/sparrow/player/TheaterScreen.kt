package com.sidpatchy.sparrow.player

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlinx.coroutines.delay

internal enum class TheaterTab(val title: String) {
    Home("Home"), Library("Library"), Search("Search"), Playing("Now Playing"), Settings("Settings")
}

internal enum class TheaterPanel { Player, Queue, Lyrics }
internal enum class TheaterLogin { Device, Password, ApiKey }

internal class TheaterNavigation(val player: PlayerController) {
    var panel by mutableStateOf(TheaterPanel.Player)
    var login by mutableStateOf(TheaterLogin.Device)
    var confirmingSignOut by mutableStateOf(false)
    var signingOut by mutableStateOf(false)
    val tab: TheaterTab
        get() = if (player.expanded) TheaterTab.Playing
            else TheaterTab.entries.firstOrNull { it.title == player.activeTab } ?: TheaterTab.Home

    val destination: String
        get() = when {
            player.restoring -> "restore"
            player.client == null -> if (player.busy) "connect" else "login:$login"
            confirmingSignOut -> "sign-out"
            player.expanded -> "playing:$panel"
            else -> "${player.activeTab}:${player.page}:${player.selectedAlbum?.id ?: player.selectedArtist?.id
                ?: player.selectedPlaylist?.id.orEmpty()}"
        }

    fun select(target: TheaterTab) {
        if (player.blockingBusy) return
        confirmingSignOut = false
        panel = TheaterPanel.Player
        player.expanded = target == TheaterTab.Playing
        if (!player.expanded) player.navigate(target.title)
    }

    fun nowPlaying() {
        panel = TheaterPanel.Player
        player.expanded = true
    }

    // An unhandled root Back belongs to Android/tvOS. In particular, tvOS
    // needs to receive the live Menu press to return to the system Home screen.
    val back: (() -> Unit)?
        get() = when {
            player.client == null && player.busy -> player::cancelLogin
            player.client == null && login != TheaterLogin.Device -> ({ login = TheaterLogin.Device })
            player.client == null -> null
            confirmingSignOut -> ({ if (!signingOut) confirmingSignOut = false })
            player.expanded && panel != TheaterPanel.Player -> ({ panel = TheaterPanel.Player })
            player.expanded -> ({ player.expanded = false })
            player.canGoBack -> player::back
            player.activeTab != "Home" -> ({ select(TheaterTab.Home) })
            else -> null
        }
}

internal typealias TheaterTabMaterial = @Composable (selected: TheaterTab, focused: TheaterTab?) -> Unit

@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun TheaterScreen(
    c: PlayerController,
    nativeTabs: TheaterTabMaterial? = null,
    onBackChanged: (((() -> Unit)?) -> Unit)? = null,
    exit: (() -> Unit)? = null,
) {
    val nav = remember(c, c.client) { TheaterNavigation(c) }
    val back = nav.back ?: exit
    SideEffect { onBackChanged?.invoke(back) }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        // Both TV platforms use a 960 x 540 dp canvas at 1080p. Give HTPCs the
        // same viewing distance, even on a 4K display with desktop scaling off.
        val density = LocalDensity.current
        val scale = minOf(maxWidth.value / 960f, maxHeight.value / 540f).coerceAtLeast(.1f)
        CompositionLocalProvider(
            LocalDensity provides Density(density.density * scale, density.fontScale),
            LocalBringIntoViewSpec provides TheaterScroll,
        ) {
            PlayerArtwork(c) {
                val client = c.client
                val cover = if (c.expanded) c.current?.coverArt else
                    c.selectedAlbum?.coverArt ?: c.selectedArtist?.coverArt ?: c.current?.coverArt
                val palette = rememberArtworkTheme(client, cover)
                MaterialTheme(typography = playerTypography(), colorScheme = darkColorScheme(
                    primary = TheaterGold, onPrimary = Color.Black, onSurface = TextPrimary, onSurfaceVariant = TheaterSecondary,
                )) {
                    CompositionLocalProvider(LocalPalette provides palette, LocalContentColor provides TextPrimary) {
                        ArtworkBackdrop(palette, c.music.preferences.backgroundSaturation)
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                            listOf(Color(0x66201A15), Color(0x9908090C))))) {
                            TheaterContent(nav, client, nativeTabs, back, systemBack = onBackChanged != null)
                            if (c.busy && client != null) LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp))
                            val error = c.error ?: c.stationStartIssue ?: c.radioIssue ?: c.queueEndMessage
                            if (error != null && client != null) {
                                // A radio refill failure remains actionable in Queue. Don't
                                // leave its notification covering controls on every page.
                                var visible by remember(error) { mutableStateOf(true) }
                                if (visible) Text(error, Modifier.align(Alignment.BottomCenter).padding(24.dp)
                                    .background(Color(0xFF4E2427), RoundedCornerShape(12.dp)).padding(14.dp),
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                LaunchedEffect(error) {
                                    delay(6000)
                                    visible = false
                                    if (c.error == error) c.clearError()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TheaterContent(
    nav: TheaterNavigation,
    client: OpenSubsonicClient?,
    nativeTabs: TheaterTabMaterial?,
    back: (() -> Unit)?,
    systemBack: Boolean,
) {
    val c = nav.player
    // Only UI state (list offsets and item IDs) belongs in the holder. Never
    // save a login secret or lyric response in the platform saved-state bundle.
    val pages = key(client) { rememberSaveableStateHolder() }
    val visited = remember(client) { mutableListOf<String>() }
    val route = nav.destination
    LaunchedEffect(route) {
        visited.remove(route)
        visited.add(route)
        if (visited.size > 24) pages.removeState(visited.removeAt(0))
        // Every new confirmation must default to Cancel, even if the last
        // interaction was Back with the destructive option highlighted.
        if (!nav.confirmingSignOut) pages.removeState("sign-out")
        // Remember the queue/lyrics button on Back within Now Playing. A new
        // playback session starts on Play/Pause and at the current queue entry.
        if (!c.expanded) TheaterPanel.entries.forEach { pages.removeState("playing:$it") }
    }
    val form = remember(nav) { TheaterLoginForm(c.savedConnection?.server.orEmpty()) }
    key(route) {
        pages.SaveableStateProvider(route) {
            TheaterDestination { focus ->
                val manager = LocalFocusManager.current
                Column(Modifier.fillMaxSize().onFocusChanged { focus.hasFocus = it.hasFocus }.focusGroup()
                    .onPreviewKeyEvent { event ->
                        val action = when (event.key) {
                            // Android's dispatcher already handles the remote and predictive Back.
                            Key.Back -> if (systemBack) null else back
                            Key.Escape -> back
                            Key.MediaPlayPause -> if (client != null) c::togglePlayback else null
                            Key.Spacebar -> if (client != null && !focus.editing) c::togglePlayback else null
                            else -> null
                        } ?: return@onPreviewKeyEvent false
                        if (event.type == KeyEventType.KeyUp) action()
                        true
                    }
                    .onKeyEvent { event ->
                        // Desktop has no default arrow-key focus traversal. Give the
                        // seek control and text editor first refusal on horizontal keys.
                        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                        val direction = when (event.key) {
                            Key.DirectionUp -> FocusDirection.Up
                            Key.DirectionDown -> FocusDirection.Down
                            Key.DirectionLeft -> FocusDirection.Left
                            Key.DirectionRight -> FocusDirection.Right
                            else -> return@onKeyEvent false
                        }
                        manager.moveFocus(direction)
                    }) {
                    when {
                        c.restoring || client == null -> TheaterSignIn(nav, form)
                        nav.confirmingSignOut -> TheaterSignOut(nav)
                        else -> {
                            TheaterHeader(nav, client, focus, nativeTabs)
                            Box(Modifier.fillMaxWidth().weight(1f).focusGroup()) {
                                when {
                                    c.expanded -> TheaterNowPlaying(nav, client)
                                    c.selectedAlbum != null || c.selectedPlaylist != null -> TheaterCollection(nav, client)
                                    c.selectedArtist != null -> TheaterCatalog(nav, client)
                                    c.page == "Home" -> TheaterHome(nav, client)
                                    c.page == "Search" -> TheaterSearch(nav, client)
                                    c.page == "Settings" -> TheaterSettings(nav)
                                    else -> TheaterCatalog(nav, client)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TheaterHeader(
    nav: TheaterNavigation,
    client: OpenSubsonicClient,
    focus: TheaterFocus,
    nativeTabs: TheaterTabMaterial?,
) {
    val c = nav.player
    val selected = nav.tab
    var highlighted by remember { mutableStateOf<TheaterTab?>(null) }
    val current = c.current
    val active = remember { FocusRequester() }
    Row(Modifier.fillMaxWidth().height(88.dp).padding(horizontal = TheaterGutter),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Symbol(Res.drawable.ic_library_music, null, Modifier.size(24.dp), TheaterGold)
            Text("Sparrow", fontWeight = FontWeight.Bold, fontSize = 20.sp)
        }
        Box(Modifier.width(544.dp).height(44.dp)) {
            nativeTabs?.invoke(selected, highlighted)
            val native = nativeTabs != null
            Row(Modifier.fillMaxSize().then(if (native) Modifier else Modifier
                .background(TheaterSurface, RoundedCornerShape(50)).padding(3.dp))
                .focusProperties {
                    onEnter = { if (requestedFocusDirection == FocusDirection.Up) active.requestFocus() }
                }.focusGroup()
                .onPreviewKeyEvent {
                    it.key == Key.DirectionDown && it.type == KeyEventType.KeyDown && focus.restore()
                }) {
                for (tab in TheaterTab.entries) {
                    val focused = highlighted == tab
                    val color = when {
                        native -> Color.Transparent
                        focused -> Color.White
                        tab == selected -> Color.White.copy(alpha = .16f)
                        else -> Color.Transparent
                    }
                    Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(50)).background(color)
                        .then(if (tab == selected) Modifier.focusRequester(active) else Modifier)
                        .onFocusChanged {
                            if (it.isFocused) highlighted = tab else if (highlighted == tab) highlighted = null
                        }
                        .semantics { this.selected = tab == selected; if (native) contentDescription = tab.title }
                        .clickable(role = Role.Tab) {
                            val same = nav.destination
                            nav.select(tab)
                            if (same == nav.destination) focus.restore()
                        }, contentAlignment = Alignment.Center) {
                        if (!native) Text(tab.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            color = if (focused) Color.Black else TextPrimary, maxLines = 1)
                    }
                }
            }
        }
        Row(Modifier.weight(1f).padding(start = 15.dp), horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically) {
            if (current != null && !c.expanded) {
                Art(client, current.coverArt, Modifier.size(32.dp).clip(RoundedCornerShape(5.dp)))
                Column(Modifier.padding(start = 9.dp)) {
                    Text(if (c.playing) "Playing" else "Paused", fontSize = 11.sp, lineHeight = 13.sp, color = TheaterSecondary)
                    Text(current.title, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 16.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else if (c.offline) Text("Offline", color = TheaterSecondary)
        }
    }
}
