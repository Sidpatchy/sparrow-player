package com.sidpatchy.sparrow.player

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.extensions.*
import com.sidpatchy.sparrow.opensubsonic.*
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlin.math.roundToLong
import kotlin.time.Clock
import kotlinx.coroutines.*
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.Font
import org.jetbrains.compose.resources.decodeToImageBitmap
import org.jetbrains.compose.resources.painterResource

internal val LocalArtCache = staticCompositionLocalOf {
    mutableMapOf<Pair<String, Int>, ImageBitmap>()
}

internal val LocalThemes = staticCompositionLocalOf { mutableMapOf<String, ArtworkTheme>() }
private val LocalOfflineMusic = staticCompositionLocalOf<OfflineMusic?> { null }
private val LocalOffline = staticCompositionLocalOf { false }

internal expect fun reducedMotion(): Boolean

@Composable
internal fun artwork(client: OpenSubsonicClient, id: String?, size: Int): ImageBitmap? {
    val cache = LocalArtCache.current
    val music = LocalOfflineMusic.current
    val offline = LocalOffline.current
    return key(client, id, size, offline) {
        val bitmap by
            produceState(id?.let { cache[it to size] }) {
                if (id != null && value == null)
                    try {
                        val bytes = if (offline) music?.artwork(id) else client.coverArt(id, size)
                        val decoded = bytes?.decodeToImageBitmap() ?: return@produceState
                        if (cache.size >= 100) cache.remove(cache.keys.first())
                        cache[id to size] = decoded
                        value = decoded
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {}
            }
        bitmap
    }
}

@Composable
internal fun Art(
    client: OpenSubsonicClient,
    id: String?,
    modifier: Modifier,
    person: Boolean = false,
    size: Int = 320,
) {
    val cache = LocalArtCache.current
    val bitmap =
        artwork(client, id, size)
            ?: cache.entries.filter { it.key.first == id }.maxByOrNull { it.key.second }?.value
    val themes = LocalThemes.current
    LaunchedEffect(person, bitmap, id) {
        if (person && id != null && bitmap != null && id !in themes) {
            if (themes.size >= 100) themes.remove(themes.keys.first())
            themes[id] = artworkTheme(bitmap)
        }
    }
    if (bitmap != null) Image(bitmap, null, modifier, contentScale = ContentScale.Crop)
    else
        Box(
            modifier.background(Color.White.copy(alpha = .10f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(if (person) Res.drawable.ic_person else Res.drawable.ic_album),
                null,
                Modifier.size(42.dp),
                tint = Muted.copy(alpha = .48f),
            )
        }
}

@Composable
internal fun Symbol(
    resource: DrawableResource,
    label: String?,
    modifier: Modifier = Modifier,
    tint: Color = TextPrimary,
) {
    Icon(painterResource(resource), label, modifier.size(24.dp), tint = tint)
}

@Composable
internal fun Control(
    resource: DrawableResource,
    label: String,
    enabled: Boolean = true,
    selected: Boolean = false,
    iconSize: Dp = 24.dp,
    hitSize: Dp = 44.dp,
    onClick: () -> Unit,
) {
    Box(
        Modifier.size(hitSize)
            .clip(RoundedCornerShape(4.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(resource),
            label,
            Modifier.size(iconSize),
            tint =
                if (!enabled) TextPrimary.copy(alpha = .25f)
                else if (selected) LocalPalette.current.accent else TextPrimary,
        )
    }
}

@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    controller: PlayerController,
    initialServer: String = "http://127.0.0.1:4040",
    onNavigationChanged: ((Int, () -> Unit) -> Unit)? = null,
) {
    val connection = controller.client
    val current = controller.current
    val inter =
        FontFamily(
            Font(Res.font.inter_regular, FontWeight.Normal),
            Font(Res.font.inter_medium, FontWeight.Medium),
            Font(Res.font.inter_semibold, FontWeight.SemiBold),
            Font(Res.font.inter_bold, FontWeight.Bold),
        )
    val typography =
        remember(inter) {
            Typography(
                fontFamily = inter,
                bodyLarge = TextStyle(fontFamily = inter, fontSize = 17.sp, lineHeight = 22.sp),
                bodyMedium = TextStyle(fontFamily = inter, fontSize = 15.sp, lineHeight = 20.sp),
                bodySmall = TextStyle(fontFamily = inter, fontSize = 11.sp, lineHeight = 14.sp),
            )
        }
    var expanded by controller::expanded
    val sheets = remember { ContextSheetState() }
    val statusTooltips = remember { StatusTooltipState() }
    val sheetOpen = sheets.request != null
    val playerFocus = remember { FocusRequester() }
    LaunchedEffect(connection, controller.restoring, sheetOpen) {
        if (connection != null && !controller.restoring && !sheetOpen) playerFocus.requestFocus()
    }
    SideEffect { controller.shortcutBlocked = sheetOpen || controller.error != null }
    BrowserPlaybackShortcut(controller)
    LaunchedEffect(connection, current == null, controller.restoring) {
        if (!controller.restoring && (connection == null || current == null)) expanded = false
    }
    val holder = rememberSaveableStateHolder()
    val cache = remember(connection) { linkedMapOf<Pair<String, Int>, ImageBitmap>() }
    val themes = remember(connection) { linkedMapOf<String, ArtworkTheme>() }
    val reduceMotion = reducedMotion()
    val moveCover = controller.music.preferences.coverMotion && !reduceMotion
    CompositionLocalProvider(
        LocalArtCache provides cache,
        LocalThemes provides themes,
        LocalOfflineMusic provides controller.music,
        LocalOffline provides controller.offline,
    ) {
        val theme = rememberArtworkTheme(connection, current?.coverArt)
        val detailCover = controller.selectedAlbum?.coverArt ?: controller.selectedArtist?.coverArt
        val detailTheme =
            if (detailCover == current?.coverArt) theme
            else rememberArtworkTheme(connection, detailCover)
        val accent by animateColorAsState(theme.accent, tween(650))
        val mini by animateColorAsState(theme.mini, tween(650))
        val colors = theme.copy(accent = accent, mini = mini)
        val back: () -> Unit = {
            val sheet = sheets.request
            if (sheet != null) sheet.dismiss()
            else if (expanded) expanded = false else controller.back()
        }
        val navigationDepth =
            controller.navigationDepth + (if (expanded) 1 else 0) + (if (sheetOpen) 1 else 0)
        SideEffect {
            if (!controller.restoring) onNavigationChanged?.invoke(navigationDepth, back)
        }
        CompositionLocalProvider(
            LocalPalette provides colors,
            LocalContentColor provides TextPrimary,
        ) {
            MaterialTheme(
                typography = typography,
                shapes =
                    Shapes(
                        extraSmall = RoundedCornerShape(3.dp),
                        small = RoundedCornerShape(5.dp),
                        medium = RoundedCornerShape(6.dp),
                        large = RoundedCornerShape(8.dp),
                        extraLarge = RoundedCornerShape(10.dp),
                    ),
                colorScheme =
                    darkColorScheme(
                        primary = colors.accent,
                        onPrimary = Color.Black,
                        background = Color(0xFF111111),
                        surface = Color(0xFF222222),
                        onSurface = TextPrimary,
                        onSurfaceVariant = Muted,
                        secondary = colors.accent,
                    ),
            ) {
                CompositionLocalProvider(
                    LocalIndication provides DesktopIndication,
                    LocalRippleConfiguration provides null,
                    LocalContextSheetState provides sheets,
                    LocalStatusTooltipState provides statusTooltips,
                ) {
                    Box(
                        Modifier.fillMaxSize().focusRequester(playerFocus).focusable().pointerInput(
                            controller
                        ) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    if (event.changes.any { it.changedToDownIgnoreConsumed() })
                                        controller.keyboardNavigation = false
                                }
                            }
                        }
                    ) {
                        ArtworkBackdrop(
                            if (!expanded && detailCover != null) detailTheme else theme,
                            saturation = controller.music.preferences.backgroundSaturation,
                        )
                        if (controller.restoring) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(Modifier.size(30.dp))
                            }
                        } else if (connection == null) Login(controller, initialServer)
                        else {
                            SharedTransitionLayout(Modifier.fillMaxSize()) {
                                AnimatedVisibility(
                                    visible = !expanded || current == null,
                                    enter = fadeIn(tween(300)),
                                    exit = fadeOut(tween(250)),
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                    val visibility = this
                                    Column(
                                        Modifier.fillMaxSize()
                                            .then(
                                                if (expanded || sheetOpen)
                                                    Modifier.clearAndSetSemantics {}
                                                else Modifier
                                            )
                                    ) {
                                        val pageKey =
                                            controller.page +
                                                ":" +
                                                (controller.selectedAlbum?.id
                                                    ?: controller.selectedPlaylist?.id
                                                    ?: controller.selectedArtist?.id
                                                    ?: "")
                                        BrowsePageCrossfade(
                                            pageKey,
                                            reduceMotion,
                                            Modifier.weight(1f).fillMaxWidth(),
                                        ) {
                                            Column(Modifier.fillMaxSize()) {
                                                Header(controller)
                                                if (controller.busy)
                                                    LinearProgressIndicator(
                                                        Modifier.fillMaxWidth().height(2.dp)
                                                    )
                                                Box(Modifier.weight(1f).fillMaxWidth()) {
                                                    holder.SaveableStateProvider(pageKey) {
                                                        Content(controller, connection)
                                                    }
                                                }
                                            }
                                        }
                                        if (current != null)
                                            MiniPlayer(
                                                controller,
                                                connection,
                                                if (moveCover)
                                                    Modifier.sharedElement(
                                                        rememberSharedContentState("playing-cover"),
                                                        visibility,
                                                    )
                                                else Modifier,
                                            ) {
                                                expanded = true
                                            }
                                        BottomNavigation(controller)
                                    }
                                }
                                AnimatedVisibility(
                                    visible = expanded && current != null,
                                    enter = fadeIn(tween(300)),
                                    exit = fadeOut(tween(250)),
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                    val visibility = this
                                    Box(
                                        Modifier.fillMaxSize()
                                            .then(
                                                if (!expanded || sheetOpen)
                                                    Modifier.clearAndSetSemantics {}
                                                else Modifier
                                            )
                                            .pointerInput(Unit) {
                                                awaitPointerEventScope {
                                                    while (true) awaitPointerEvent()
                                                }
                                            }
                                    ) {
                                        if (current != null)
                                            NowPlaying(
                                                controller,
                                                connection,
                                                current,
                                                if (moveCover)
                                                    Modifier.sharedElement(
                                                        rememberSharedContentState("playing-cover"),
                                                        visibility,
                                                    )
                                                else Modifier,
                                            ) {
                                                expanded = false
                                            }
                                    }
                                }
                            }
                        }
                        controller.error?.let {
                            AlertDialog(
                                onDismissRequest = controller::clearError,
                                title = { Text("Sparrow") },
                                text = { Text(it) },
                                confirmButton = {
                                    TextButton(controller::clearError) { Text("OK") }
                                },
                            )
                        }
                        controller.metadataTarget?.let { target ->
                            controller.client?.let { client ->
                                MetadataEditorSheet(controller, client, target)
                            }
                        }
                        ContextSheetOverlay(sheets)
                        if (!sheetOpen) StatusTooltipOverlay(statusTooltips)
                    }
                }
            }
        }
    }
}

@Composable
private fun Login(c: PlayerController, initialServer: String) {
    var server by remember { mutableStateOf(c.savedConnection?.server ?: initialServer) }
    var user by remember { mutableStateOf(c.savedConnection?.username.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf(c.savedConnection?.credentialKind == "apiKey") }
    var passwordFocused by remember { mutableStateOf(false) }
    var setupRequired by remember(server) { mutableStateOf(false) }
    var setupCode by remember(server) { mutableStateOf("") }
    LaunchedEffect(server) {
        delay(400)
        if (server.isNotBlank()) {
            try {
                setupRequired = c.setupRequired(server)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                setupRequired = false
            }
        }
    }
    val focus = LocalFocusManager.current
    val canSignIn =
        !c.busy &&
            server.isNotBlank() &&
            password.isNotBlank() &&
            (if (setupRequired) user.isNotBlank() && setupCode.isNotBlank() && password.length >= 8
            else apiKey || user.isNotBlank())
    val signIn = {
        if (canSignIn) {
            if (setupRequired) c.setupServer(server, setupCode, user, password)
            else c.login(server, user, password, apiKey)
        }
    }
    BrowserLoginEnterHandler(passwordFocused, signIn)
    Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 380.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Symbol(
                Res.drawable.ic_library_music,
                null,
                Modifier.size(42.dp),
                LocalPalette.current.accent,
            )
            Text("Sparrow", fontSize = 38.sp, fontWeight = FontWeight.SemiBold)
            Text(
                if (setupRequired) "Set up your music server" else "Connect to your music server",
                color = Muted,
                fontSize = 16.sp,
            )
            if (!c.browserSessionsAllowed)
                Text(
                    "HTTP browser access requires signing in again after reload. Offline downloads require HTTPS.",
                    color = Muted,
                    fontSize = 13.sp,
                )
            OutlinedTextField(
                server,
                { server = it },
                label = { Text("Server URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                enabled = !c.busy,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                keyboardActions =
                    KeyboardActions(
                        onNext = {
                            focus.moveFocus(androidx.compose.ui.focus.FocusDirection.Next)
                        }
                    ),
            )
            if (setupRequired) {
                Text(
                    "Create the first administrator. Find the one-time setup code in the Sparrow server console.",
                    color = Muted,
                    fontSize = 14.sp,
                )
                OutlinedTextField(
                    setupCode,
                    { setupCode = it },
                    Modifier.fillMaxWidth(),
                    label = { Text("Setup code") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    enabled = !c.busy,
                )
            }
            OutlinedTextField(
                user,
                { user = it },
                label = {
                    Text(
                        if (setupRequired) "Administrator username"
                        else if (apiKey) "Username (optional)" else "Username"
                    )
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                enabled = !c.busy,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                keyboardActions =
                    KeyboardActions(
                        onNext = {
                            focus.moveFocus(androidx.compose.ui.focus.FocusDirection.Next)
                        }
                    ),
            )
            OutlinedTextField(
                password,
                { password = it },
                label = { Text(if (!setupRequired && apiKey) "API key" else "Password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier =
                    Modifier.fillMaxWidth()
                        .onFocusChanged { passwordFocused = it.hasFocus }
                        .onPreviewKeyEvent { event ->
                            if (
                                event.type == KeyEventType.KeyDown &&
                                    (event.key == Key.Enter || event.key == Key.NumPadEnter)
                            ) {
                                signIn()
                                true
                            } else false
                        },
                enabled = !c.busy,
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                keyboardActions = KeyboardActions(onDone = { signIn() }),
            )
            if (!setupRequired)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(apiKey, { apiKey = it })
                    Text("Use API key")
                }
            FlatButton(
                if (setupRequired) "Create administrator" else "Sign in",
                signIn,
                modifier = Modifier.fillMaxWidth(),
                enabled = canSignIn,
                primary = true,
            )
            if (!setupRequired)
                FlatButton(
                    "Sign in with Authentik",
                    { c.loginOidc(server) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !c.busy,
                )
            c.deviceCode?.let {
                Text("Enter code $it in your browser", fontWeight = FontWeight.Bold)
                Button(c::openDeviceVerification) { Text("Open Authentik") }
            }
            if (c.busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton(c::cancelLogin) { Text("Cancel") }
            }
        }
    }
}

@Composable internal expect fun BrowserLoginEnterHandler(enabled: Boolean, submit: () -> Unit)

@Composable
private fun BrowsePageCrossfade(
    pageKey: String,
    reduceMotion: Boolean,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    if (reduceMotion) {
        Box(modifier) { content() }
        return
    }
    Crossfade(pageKey, modifier, animationSpec = tween(160), label = "Browse page") { page ->
        // Pages read live controller state. Fade the last drawing of the departing page so
        // its controls, scroll observers and requests are gone as soon as navigation commits.
        val layer = rememberGraphicsLayer()
        if (page == pageKey) {
            Box(
                Modifier.fillMaxSize().drawWithContent {
                    layer.record { this@drawWithContent.drawContent() }
                    drawLayer(layer)
                }
            ) {
                content()
            }
        } else Canvas(Modifier.fillMaxSize()) { drawLayer(layer) }
    }
}

@Composable internal expect fun BrowserPlaybackShortcut(controller: PlayerController)

@Composable
private fun Header(c: PlayerController) {
    Box(
        Modifier.fillMaxWidth().height(50.dp).padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 48.dp),
            horizontalAlignment =
                if (c.selectedAlbum != null) Alignment.Start else Alignment.CenterHorizontally,
        ) {
            val title =
                if (c.page == "Home") "Music"
                else c.selectedAlbum?.name ?: c.selectedPlaylist?.name ?: c.page
            if (c.selectedArtist == null)
                Text(
                    title,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            if (c.page == "Home")
                Text(
                    "on ${c.client?.baseUrl?.substringAfter("://")?.substringBefore('/')}",
                    fontSize = 12.sp,
                    color = Muted,
                )
        }
        if (c.canGoBack)
            Box(Modifier.align(Alignment.CenterStart)) {
                Control(Res.drawable.ic_chevron_left, "Back", iconSize = 23.dp, onClick = c::back)
            }
        if (c.activeTab !in listOf("Settings", "Downloads"))
            Box(Modifier.align(Alignment.CenterEnd)) {
                Control(Res.drawable.ic_cast, "Casting unavailable", enabled = false) {}
            }
    }
}

@Composable
private fun BottomNavigation(c: PlayerController) {
    val tabs =
        listOf(
            "Home" to Res.drawable.ic_home,
            "Library" to Res.drawable.ic_library_music,
            "Search" to Res.drawable.ic_search,
            "Downloads" to Res.drawable.ic_download,
            "Settings" to Res.drawable.ic_settings,
        )
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val showLabels = c.music.preferences.tabLabels
        val stackLabels = showLabels && maxWidth < 640.dp
        Row(
            Modifier.fillMaxWidth().height(50.dp).background(Color(0xFF1B1B1B).copy(alpha = .76f)),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEach { (name, icon) ->
                Box(
                    Modifier.weight(1f).fillMaxHeight().clickable(
                        enabled = !c.busy,
                        role = Role.Button,
                    ) {
                        c.navigate(name)
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    val tint =
                        if (c.activeTab == name) TextPrimary else TextPrimary.copy(alpha = .40f)
                    val contents: @Composable () -> Unit = {
                        Icon(
                            painterResource(icon),
                            if (showLabels) null else name,
                            Modifier.size(
                                if (stackLabels) 23.dp else if (name == "Search") 27.dp else 26.dp
                            ),
                            tint = tint,
                        )
                        if (showLabels)
                            Text(
                                name,
                                fontSize = if (stackLabels) 10.sp else 16.sp,
                                color = tint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                    }
                    if (stackLabels) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            contents()
                        }
                    } else {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            contents()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Content(c: PlayerController, client: OpenSubsonicClient) {
    when {
        c.selectedAlbum != null -> AlbumDetail(c, client, c.selectedAlbum!!)
        c.selectedArtist != null -> ArtistDetail(c, client, c.selectedArtist!!)
        c.selectedPlaylist != null ->
            c.selectedPlaylist?.let { list ->
                Column {
                    DownloadButton(c, "playlist:${list.id}", list.name, list.entry)
                    TrackList(c, client, list.entry)
                }
            }
        c.page == "Home" -> Home(c, client)
        c.page == "Library" -> Library(c)
        c.page == "Artists" -> Artists(c, client)
        c.page == "Playlists" ->
            LazyColumn(state = rememberSessionList(c, c.scrollKey("main"))) {
                items(c.playlists) { list ->
                    Entry(
                        list.name,
                        "${list.songCount} tracks",
                        { c.openPlaylist(list) },
                        Res.drawable.ic_queue_music,
                    )
                }
            }
        c.page == "Search" -> Search(c, client)
        c.page in chartPages -> ListeningChartPage(c, client)
        c.page == "Import from Plex" -> PlexImportScreen(c, client)
        c.page == "Downloads" -> DownloadsPage(c)
        c.page in
            setOf(
                "Settings",
                "Account",
                "Source",
                "Playback",
                "About",
                "Appearance",
                "Downloads & Cache",
            ) -> Settings(c)
        c.page == "Server" -> Management(c)
        c.page in listOf("Artist Genres", "Album Genres") ->
            LazyColumn(state = rememberSessionList(c, c.scrollKey("main"))) {
                items(c.genres) { genre ->
                    Entry(genre.value, "${genre.songCount} tracks", { c.openGenre(genre) })
                }
            }
        c.page == "Tracks" || c.page.startsWith("Genre:") -> TrackList(c, client, c.tracks)
        else -> Albums(c, client)
    }
}

@Composable
private fun Section(title: String, action: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (action != null) Modifier.clickable(onClick = action) else Modifier)
            .padding(horizontal = 15.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        if (action != null)
            Symbol(Res.drawable.ic_chevron_right, title, Modifier.size(18.dp), tint = Muted)
    }
    HorizontalDivider(Modifier.padding(horizontal = 15.dp), color = Color.White.copy(alpha = .14f))
}

@Composable
private fun Home(c: PlayerController, client: OpenSubsonicClient) {
    LazyColumn(Modifier.fillMaxSize(), state = rememberSessionList(c, c.scrollKey("main"))) {
        item { Section("MIXES FOR YOU") }
        item {
            if (c.mixes.isEmpty())
                Text("Play music to discover mixes.", Modifier.padding(15.dp), color = Muted)
            else
                LazyRow(
                    state = rememberSessionList(c, c.scrollKey("mixes")),
                    contentPadding = PaddingValues(15.dp, 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(15.dp),
                ) {
                    items(c.mixes) { album ->
                        Column(Modifier.width(230.dp).clickable { c.playMix(album) }) {
                            Box(
                                Modifier.height(144.dp)
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(4.dp))
                            ) {
                                Art(client, album.coverArt, Modifier.fillMaxSize())
                                Box(
                                    Modifier.fillMaxSize()
                                        .background(
                                            Brush.verticalGradient(
                                                listOf(
                                                    Color.Transparent,
                                                    Color.Black.copy(alpha = .73f),
                                                )
                                            )
                                        )
                                )
                                Text(
                                    "${album.artist} Mix",
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.align(Alignment.BottomStart).padding(12.dp),
                                )
                            }
                            Text(
                                "${album.artist}, ${album.name}",
                                fontSize = 14.sp,
                                color = TextPrimary.copy(alpha = .86f),
                                modifier = Modifier.fillMaxWidth().padding(top = 7.dp),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
        }
        item {
            Spacer(Modifier.height(16.dp))
            Section("RECENT PLAYS")
        }
        if (c.recentPlays.isEmpty())
            item {
                Text(
                    "Your listening history will appear here.",
                    Modifier.padding(15.dp),
                    color = Muted,
                )
            }
        items(c.recentPlays) { play ->
            val track = play.track
            Row(
                Modifier.fillMaxWidth()
                    .clickable(enabled = track != null) { track?.let { c.play(listOf(it)) } }
                    .heightIn(min = 59.dp)
                    .padding(horizontal = 15.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Art(
                    client,
                    track?.coverArt,
                    Modifier.size(46.dp).clip(RoundedCornerShape(3.dp)),
                    size = 128,
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        play.title ?: track?.title ?: "Unknown track",
                        fontSize = 16.sp,
                        lineHeight = 19.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        play.artist ?: track?.artist.orEmpty(),
                        fontSize = 14.sp,
                        lineHeight = 17.sp,
                        color = Muted,
                        maxLines = 1,
                    )
                    Text(
                        relativeTime(play.playedAt),
                        fontSize = 13.sp,
                        lineHeight = 15.sp,
                        color = Muted.copy(alpha = .7f),
                    )
                }
                if (track != null)
                    Control(Res.drawable.ic_play_arrow, "Play ${track.title}") {
                        c.play(listOf(track))
                    }
            }
        }
        item {
            Spacer(Modifier.height(12.dp))
            Section("RECENTLY ADDED")
        }
        item {
            LazyRow(
                state = rememberSessionList(c, c.scrollKey("recently-added")),
                contentPadding = PaddingValues(15.dp, 12.dp),
                horizontalArrangement = Arrangement.spacedBy(15.dp),
            ) {
                items(c.albums.distinctBy { it.sparrowAlbumGroupId ?: it.id }) { album ->
                    AlbumTile(c, client, album, Modifier.width(150.dp))
                }
            }
        }
    }
}

private fun relativeTime(time: Long): String {
    val minutes = ((Clock.System.now().toEpochMilliseconds() - time) / 60000).coerceAtLeast(0)
    return when {
        minutes < 1 -> "Just now"
        minutes < 60 -> "$minutes min ago"
        minutes < 1440 -> "${minutes/60} hr ago"
        else -> "${minutes/1440} days ago"
    }
}

@Composable
private fun Entry(
    title: String,
    subtitle: String?,
    action: (() -> Unit)?,
    icon: DrawableResource? = null,
) {
    Row(
        Modifier.fillMaxWidth()
            .clickable(enabled = action != null, role = Role.Button) { action?.invoke() }
            .heightIn(min = 59.dp)
            .padding(horizontal = 15.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) Symbol(icon, null)
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 17.sp, lineHeight = 22.sp)
            subtitle?.let { Text(it, fontSize = 15.sp, lineHeight = 20.sp, color = Muted) }
        }
        if (action != null) Symbol(Res.drawable.ic_chevron_right, null, Modifier.size(20.dp))
    }
}

@Composable
private fun Library(c: PlayerController) {
    val o = c.overview
    LazyColumn(Modifier.fillMaxSize(), state = rememberSessionList(c, c.scrollKey("main"))) {
        item { Entry("Artists", o?.let { "${it.artists} artists" }, { c.navigate("Artists") }) }
        item { Entry("Albums", o?.let { "${it.albums} albums" }, { c.navigate("Albums") }) }
        if (!c.offline) {
            item { Entry("Compilations", null, { c.navigate("Compilations") }) }
            item { Entry("Soundtracks", null, { c.navigate("Soundtracks") }) }
        }
        item { Entry("Tracks", o?.let { "${it.tracks} tracks" }, { c.navigate("Tracks") }) }
        item {
            Entry("Playlists", o?.let { "${it.playlists} playlists" }, { c.navigate("Playlists") })
        }
        if (!c.offline)
            item {
                Entry(
                    "Artist Genres",
                    o?.let { "${it.genres} genres" },
                    { c.navigate("Artist Genres") },
                )
            }
        if (!c.offline)
            item {
                Entry(
                    "Album Genres",
                    o?.let { "${it.genres} genres" },
                    { c.navigate("Album Genres") },
                )
            }
        if (c.offline)
            item {
                Text(
                    "Offline · Showing music downloaded to this device",
                    Modifier.padding(15.dp),
                    color = Muted,
                )
            }
    }
}

@Composable
private fun Toolbar(
    c: PlayerController,
    play: () -> Unit,
    shuffle: () -> Unit,
    append: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().height(49.dp).background(Color.Black.copy(alpha = .18f)),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Control(Res.drawable.ic_sort, "Sort", selected = c.descending, onClick = c::toggleSort)
        Control(Res.drawable.ic_play_arrow, "Play all", enabled = !c.busy, onClick = play)
        Control(Res.drawable.ic_shuffle, "Shuffle", enabled = !c.busy, onClick = shuffle)
        Control(Res.drawable.ic_playlist_add, "Add to queue", enabled = !c.busy, onClick = append)
    }
}

@Composable
private fun Artists(c: PlayerController, client: OpenSubsonicClient) {
    val artists =
        remember(c.artists, c.descending) {
            if (c.descending) c.artists.sortedByDescending { it.name.lowercase() }
            else c.artists.sortedBy { it.name.lowercase() }
        }
    val grid = rememberSessionGrid(c, c.scrollKey("main"))
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize()) {
        Toolbar(
            c,
            { c.playArtists(artists) },
            { c.playArtists(artists, true) },
            { c.playArtists(artists, enqueue = true) },
        )
        Row(Modifier.weight(1f).fillMaxWidth()) {
            LazyVerticalGrid(
                GridCells.Adaptive(120.dp),
                Modifier.weight(1f),
                state = grid,
                contentPadding = PaddingValues(horizontal = 15.dp, vertical = 15.dp),
                horizontalArrangement = Arrangement.spacedBy(15.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                items(artists, key = { it.id }) { artist ->
                    Column(
                        Modifier.fillMaxWidth().clickable { c.openArtist(artist) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Art(
                            client,
                            artist.coverArt,
                            Modifier.sizeIn(maxWidth = 120.dp)
                                .fillMaxWidth()
                                .aspectRatio(1f)
                                .clip(CircleShape),
                            person = true,
                        )
                        Text(
                            artist.name,
                            Modifier.padding(top = 8.dp),
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Column(
                Modifier.width(20.dp).fillMaxHeight().padding(vertical = 10.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                (listOf('#') + ('A'..'Z')).forEach { letter ->
                    Text(
                        letter.toString(),
                        fontSize = 10.sp,
                        lineHeight = 11.sp,
                        color = Muted,
                        modifier =
                            Modifier.clickable {
                                val idx = artists.indexOfFirst {
                                    if (letter == '#')
                                        !it.name.firstOrNull().let { ch ->
                                            ch != null && ch.isLetter()
                                        }
                                    else it.name.startsWith(letter, true)
                                }
                                if (idx >= 0) scope.launch { grid.scrollToItem(idx) }
                            },
                    )
                }
            }
        }
    }
}

@Composable
private fun Albums(c: PlayerController, client: OpenSubsonicClient) {
    val items =
        remember(c.albums, c.descending, c.offline) {
            val groups =
                if (c.offline) c.albums else c.albums.distinctBy { it.sparrowAlbumGroupId ?: it.id }
            if (c.descending) groups.reversed() else groups
        }
    Column(Modifier.fillMaxSize()) {
        Toolbar(
            c,
            { c.playAlbums(items) },
            { c.playAlbums(items, true) },
            { c.playAlbums(items, enqueue = true) },
        )
        if (items.isEmpty())
            EmptyState(Res.drawable.ic_album, "No albums", "This section is empty.")
        else
            LazyVerticalGrid(
                GridCells.Adaptive(120.dp),
                state = rememberSessionGrid(c, c.scrollKey("main")),
                contentPadding = PaddingValues(15.dp),
                horizontalArrangement = Arrangement.spacedBy(15.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                items(items) { AlbumTile(c, client, it, Modifier.fillMaxWidth()) }
                if (c.moreAlbums)
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        TextButton(c::loadMoreAlbums) { Text("Load more") }
                    }
            }
    }
}

@Composable
private fun AlbumTile(
    c: PlayerController,
    client: OpenSubsonicClient,
    album: Album,
    modifier: Modifier,
) {
    Column(modifier.clickable { c.openAlbum(album) }) {
        Art(
            client,
            album.coverArt,
            Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(4.dp)),
        )
        Text(
            album.name,
            Modifier.padding(top = 7.dp),
            fontSize = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            album.artist,
            fontSize = 13.sp,
            color = Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ArtistDetail(c: PlayerController, client: OpenSubsonicClient, artist: Artist) {
    val albums =
        (if (c.offline) c.albums else c.albums.distinctBy { it.sparrowAlbumGroupId ?: it.id })
            .sortedWith(
                compareByDescending<Album> { it.originalReleaseDate?.year ?: it.year ?: 0 }
                    .thenByDescending { it.originalReleaseDate?.month ?: 0 }
                    .thenByDescending { it.originalReleaseDate?.day ?: 0 }
                    .thenBy { it.name.lowercase() }
            )
    val large = c.music.preferences.largeArtistCovers
    val sections =
        if (c.music.preferences.groupArtistReleases) {
            val grouped = albums.groupBy { album ->
                val types = album.releaseTypes.map { it.lowercase() }
                when {
                    "compilation" in types -> "COMPILATIONS"
                    "live" in types -> "LIVE RELEASES"
                    "soundtrack" in types -> "SOUNDTRACKS"
                    "single" in types || "ep" in types -> "SINGLES & EPS"
                    "album" in types -> "ALBUMS"
                    types.isEmpty() -> "UNCLASSIFIED"
                    else -> types.first().uppercase()
                }
            }
            (listOf("ALBUMS", "SINGLES & EPS", "LIVE RELEASES", "COMPILATIONS", "SOUNDTRACKS") +
                    grouped.keys
                        .filter {
                            it !in
                                setOf(
                                    "ALBUMS",
                                    "SINGLES & EPS",
                                    "LIVE RELEASES",
                                    "COMPILATIONS",
                                    "SOUNDTRACKS",
                                    "UNCLASSIFIED",
                                )
                        }
                        .sorted() +
                    "UNCLASSIFIED")
                .mapNotNull { title -> grouped[title]?.let { title to it } }
        } else listOf("RELEASES" to albums)
    LazyVerticalGrid(
        if (large) GridCells.Adaptive(150.dp) else GridCells.Fixed(1),
        Modifier.fillMaxSize(),
        state = rememberSessionGrid(c, c.scrollKey(if (large) "artist-grid" else "artist-list")),
        contentPadding = PaddingValues(15.dp),
        horizontalArrangement = Arrangement.spacedBy(15.dp),
        verticalArrangement = Arrangement.spacedBy(15.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(15.dp),
            ) {
                Art(client, artist.coverArt, Modifier.size(142.dp).clip(CircleShape), person = true)
                Column(
                    Modifier.weight(1f).heightIn(min = 142.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text(artist.name, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "${albums.size} ${if (albums.size == 1) "release" else "releases"}",
                            fontSize = 15.sp,
                            color = Muted,
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.clip(CircleShape).background(Color.Black.copy(alpha = .32f))) {
                            Control(
                                Res.drawable.ic_play_arrow,
                                "Play artist",
                                hitSize = 50.dp,
                                iconSize = 34.dp,
                            ) {
                                c.playArtists(listOf(artist), true)
                            }
                        }
                        Control(Res.drawable.ic_playlist_add, "Add artist to queue") {
                            c.playArtists(listOf(artist), enqueue = true)
                        }
                        if (c.canEditMetadata)
                            Control(Res.drawable.ic_more_vert, "Edit artist metadata") {
                                c.metadataTarget = MetadataTarget("artist", artist.id)
                            }
                    }
                }
            }
        }
        sections.forEach { (title, releases) ->
            item(span = { GridItemSpan(maxLineSpan) }) { Section(title) }
            items(releases, key = { it.id }) { album ->
                val year = album.originalReleaseDate?.year ?: album.year
                if (large) {
                    Column(Modifier.fillMaxWidth().clickable { c.openAlbum(album) }) {
                        Art(
                            client,
                            album.coverArt,
                            Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(4.dp)),
                        )
                        Text(
                            album.name,
                            Modifier.padding(top = 7.dp),
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        year?.let { Text(it.toString(), color = Muted, fontSize = 13.sp) }
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth().clickable { c.openAlbum(album) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Art(
                            client,
                            album.coverArt,
                            Modifier.size(60.dp).clip(RoundedCornerShape(4.dp)),
                            size = 128,
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                album.name,
                                fontSize = 16.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            year?.let { Text(it.toString(), color = Muted, fontSize = 13.sp) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlbumDetail(c: PlayerController, client: OpenSubsonicClient, album: Album) {
    var menuOpen by remember(album.id) { mutableStateOf(false) }
    LazyColumn(
        Modifier.fillMaxSize(),
        state = rememberSessionList(c, c.scrollKey("main")),
        contentPadding = PaddingValues(15.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(15.dp),
            ) {
                Art(client, album.coverArt, Modifier.size(142.dp).clip(RoundedCornerShape(6.dp)))
                Column(
                    Modifier.weight(1f).heightIn(min = 142.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text(
                            album.artist,
                            fontSize = 17.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            listOfNotNull(
                                    album.year?.toString(),
                                    album.version?.takeUnless {
                                        it.isBlank() || it.equals(album.name, ignoreCase = true)
                                    },
                                )
                                .joinToString(" · "),
                            color = Muted,
                            fontSize = 15.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Column(
                        horizontalAlignment = Alignment.End,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(Modifier.clip(CircleShape).background(Color.Black.copy(alpha = .32f))) {
                            Control(
                                Res.drawable.ic_play_arrow,
                                "Play album",
                                enabled = album.song.isNotEmpty(),
                                hitSize = 50.dp,
                                iconSize = 34.dp,
                            ) {
                                c.play(album.song)
                            }
                        }
                        Row {
                            Control(
                                Res.drawable.ic_shuffle,
                                "Shuffle album",
                                enabled = album.song.isNotEmpty(),
                            ) {
                                c.play(album.song.shuffled())
                            }
                            Control(Res.drawable.ic_more_vert, "Album actions") {
                                menuOpen = true
                            }
                        }
                    }
                }
            }
        }
        item {
            val count = album.song.size
            val seconds = album.duration.takeIf { it > 0 } ?: album.song.sumOf { it.duration }
            val minutes = seconds / 60
            val length =
                when {
                    minutes >= 60 ->
                        listOfNotNull(
                                "${minutes / 60} hr",
                                (minutes % 60).takeIf { it > 0 }?.let { "$it min" },
                            )
                            .joinToString(" ")
                    minutes > 0 -> "$minutes min"
                    seconds > 0 -> "$seconds sec"
                    else -> null
                }
            Text(
                listOfNotNull("$count ${if (count == 1) "track" else "tracks"}", length)
                    .joinToString(" · "),
                Modifier.padding(top = 8.dp, bottom = 6.dp),
                color = Muted,
                fontSize = 13.sp,
            )
            HorizontalDivider(color = Color.White.copy(alpha = .16f))
        }
        val discs = album.song.indices.groupBy { album.song[it].discNumber.coerceAtLeast(1) }
        discs.forEach { (disc, indices) ->
            if (discs.size > 1)
                item {
                    Text(
                        "DISC $disc",
                        Modifier.padding(vertical = 8.dp),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            items(indices) { i ->
                val track = album.song[i]
                AlbumTrackRow(
                    track,
                    track.track.takeIf { it > 0 } ?: i + 1,
                    album.artist,
                    current = c.current?.id == track.id,
                    playing = c.playing,
                ) {
                    c.play(album.song, i)
                }
            }
        }
    }
    if (menuOpen) AlbumActions(c, album) { menuOpen = false }
}

@Composable
private fun AlbumActions(c: PlayerController, album: Album, dismiss: () -> Unit) {
    var editions by remember(album.id) { mutableStateOf(false) }
    var editTracks by remember(album.id) { mutableStateOf(false) }
    val group = c.selectedGroup
    val hasTracks = album.song.isNotEmpty()
    ContextSheet(
        if (editTracks) "Edit track metadata" else if (editions) "Editions" else album.name,
        dismiss,
    ) {
        if (editTracks) {
            MenuAction("Back", Res.drawable.ic_arrow_back) { editTracks = false }
            album.song.forEach { track ->
                MenuAction(track.title, Res.drawable.ic_settings, next = true) {
                    dismiss()
                    c.metadataTarget = MetadataTarget("track", track.id)
                }
            }
        } else if (editions && group != null) {
            MenuAction("Back", Res.drawable.ic_arrow_back) { editions = false }
            group.edition.forEach { edition ->
                val current = edition.id == album.id
                MenuAction(
                    edition.version ?: edition.name,
                    Res.drawable.ic_album,
                    subtitle = if (current) "Current edition" else null,
                    selected = current,
                    enabled = !c.busy,
                ) {
                    dismiss()
                    if (!current) c.chooseEdition(edition)
                }
            }
        } else {
            MenuAction("Play", Res.drawable.ic_play_arrow, enabled = hasTracks) {
                dismiss()
                c.play(album.song)
            }
            MenuAction("Shuffle", Res.drawable.ic_shuffle, enabled = hasTracks) {
                dismiss()
                c.play(album.song.shuffled())
            }
            MenuAction("Add to Queue", Res.drawable.ic_playlist_add, enabled = hasTracks) {
                dismiss()
                c.append(album.song)
            }
            album.artistId?.let { artistId ->
                MenuAction(
                    "Go to Artist",
                    Res.drawable.ic_person,
                    album.artist,
                    enabled = !c.busy,
                ) {
                    dismiss()
                    c.openAlbumArtist(artistId)
                }
            }
            DownloadButton(c, "album:${album.id}", album.name, album.song, inMenu = true)
            if (c.canEditMetadata) {
                album.sparrowAlbumGroupId?.let { id ->
                    MenuAction("Edit release metadata", Res.drawable.ic_settings, next = true) {
                        dismiss()
                        c.metadataTarget = MetadataTarget("release", id)
                    }
                }
                MenuAction("Edit edition metadata", Res.drawable.ic_settings, next = true) {
                    dismiss()
                    c.metadataTarget = MetadataTarget("edition", album.id)
                }
                MenuAction("Edit track metadata", Res.drawable.ic_settings, next = true) {
                    editTracks = true
                }
            }
            if (group != null) {
                HorizontalDivider(color = Color.White.copy(alpha = .13f))
                if (group.edition.size > 1)
                    MenuAction(
                        "Editions (${group.edition.size})",
                        Res.drawable.ic_album,
                        next = true,
                    ) {
                        editions = true
                    }
                val preferred = group.preferredEditionId == album.id
                MenuAction(
                    if (preferred) "Preferred edition" else "Set as preferred",
                    Res.drawable.ic_check,
                    selected = preferred,
                    enabled = !preferred && !c.busy,
                ) {
                    dismiss()
                    c.preferEdition()
                }
            }
        }
    }
}

@Composable
private fun TrackList(c: PlayerController, client: OpenSubsonicClient, tracks: List<Track>) {
    Column {
        Toolbar(c, { c.play(tracks) }, { c.play(tracks.shuffled()) }, { c.append(tracks) })
        LazyColumn(state = rememberSessionList(c, c.scrollKey("main"))) {
            items(tracks.size) { i -> TrackRow(c, client, tracks[i]) { c.play(tracks, i) } }
        }
    }
}

@Composable
private fun TrackRow(
    c: PlayerController,
    client: OpenSubsonicClient,
    t: Track,
    showAvailability: Boolean = false,
    onClick: () -> Unit,
) {
    val time = duration(t.duration * 1000L)
    val available = showAvailability && t.id in c.music.library.copies
    val saved = available && c.music.library.sets.any { set -> set.tracks.any { it.id == t.id } }
    val availability =
        if (!available) null else if (saved) "Saved offline" else "Temporarily cached"
    Row(
        Modifier.fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                availability?.let { contentDescription = "${t.title} ${t.artist} $time $it" }
            }
            .heightIn(min = 59.dp)
            .padding(horizontal = 15.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Art(client, t.coverArt, Modifier.size(46.dp).clip(RoundedCornerShape(3.dp)), size = 128)
        Column(Modifier.weight(1f)) {
            Text(
                t.title,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (c.current?.id == t.id) LocalPalette.current.accent else TextPrimary,
            )
            Text(
                t.artist,
                color = Muted,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (availability != null) {
            StatusTooltip(availability) {
                Icon(
                    painterResource(
                        if (saved) Res.drawable.ic_offline_saved else Res.drawable.ic_offline_cache
                    ),
                    null,
                    Modifier.size(15.dp),
                    tint = Muted,
                )
            }
        }
        Text(time, fontSize = 13.sp, color = Muted)
    }
}

@Composable
private fun AlbumTrackRow(
    track: Track,
    number: Int,
    albumArtist: String,
    current: Boolean,
    playing: Boolean,
    onClick: () -> Unit,
) {
    val time = duration(track.duration * 1000L)
    val subtitle =
        if (track.artist.isNotBlank() && track.artist != albumArtist) "$time · ${track.artist}"
        else time
    Row(
        Modifier.fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                if (current) {
                    val status = if (playing) "Playing" else "Paused"
                    contentDescription = "$number ${track.title}, $status, $subtitle"
                }
            }
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            number.toString(),
            Modifier.widthIn(min = 22.dp),
            fontSize = 14.sp,
            color = Muted,
            textAlign = TextAlign.End,
        )
        Box(Modifier.width(30.dp), contentAlignment = Alignment.Center) {
            if (current)
                Icon(
                    painterResource(
                        if (playing) Res.drawable.ic_volume_up else Res.drawable.ic_volume_mute
                    ),
                    null,
                    Modifier.size(16.dp),
                    tint = TextPrimary,
                )
        }
        Column(Modifier.weight(1f)) {
            Text(
                track.title,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = TextPrimary,
            )
            Text(
                subtitle,
                fontSize = 13.sp,
                color = Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun Search(c: PlayerController, client: OpenSubsonicClient) {
    var query by c::searchQuery
    val focus = remember { FocusRequester() }
    DisposableEffect(c) { onDispose { c.searchFocused = false } }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth()
                .padding(horizontal = 15.dp, vertical = 7.dp)
                .height(40.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = .16f))
                .padding(start = 15.dp, end = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(15.dp),
        ) {
            Icon(painterResource(Res.drawable.ic_search), null, Modifier.size(18.dp), tint = Muted)
            BasicTextField(
                query,
                { query = it },
                modifier =
                    Modifier.weight(1f)
                        .focusRequester(focus)
                        .onFocusChanged { c.searchFocused = it.isFocused }
                        .semantics {
                            contentDescription = "Search music"
                        },
                textStyle =
                    TextStyle(
                        color = TextPrimary,
                        fontSize = 16.sp,
                        fontFamily = LocalTextStyle.current.fontFamily,
                    ),
                cursorBrush = SolidColor(TextPrimary),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions =
                    KeyboardActions(onSearch = { if (query.isNotBlank()) c.search(query) }),
                decorationBox = { inner ->
                    Box {
                        if (query.isEmpty()) Text("Search...", color = Muted, fontSize = 16.sp)
                        inner()
                    }
                },
            )
            if (query.isNotBlank())
                Control(Res.drawable.ic_close, "Clear search", iconSize = 15.dp, hitSize = 32.dp) {
                    query = ""
                    focus.requestFocus()
                }
        }
        LaunchedEffect(query) {
            if (query.isNotBlank()) {
                delay(300)
                while (c.busy) delay(40)
                c.search(query)
            }
        }
        if (query.isBlank()) {
            ListeningChartMenu(c, client)
            return@Column
        }
        LazyColumn(state = rememberSessionList(c, c.scrollKey("results"))) {
            if (c.searchResult.artist.isNotEmpty()) {
                item { Section("ARTISTS") }
                items(c.searchResult.artist) {
                    Entry(it.name, null, { c.openArtist(it) }, Res.drawable.ic_person)
                }
            }
            if (c.searchResult.album.isNotEmpty()) {
                item { Section("ALBUMS") }
                items(c.searchResult.album) { album ->
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable { c.openAlbum(album) }
                            .padding(15.dp, 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Art(
                            client,
                            album.coverArt,
                            Modifier.size(46.dp).clip(RoundedCornerShape(3.dp)),
                        )
                        Column {
                            Text(album.name)
                            Text(album.artist, color = Muted, fontSize = 13.sp)
                        }
                    }
                }
            }
            if (c.searchResult.song.isNotEmpty()) {
                item { Section("TRACKS") }
                items(c.searchResult.song.size) { i ->
                    TrackRow(c, client, c.searchResult.song[i]) { c.play(c.searchResult.song, i) }
                }
            }
        }
    }
}

@Composable
private fun EmptyState(icon: DrawableResource, title: String, subtitle: String) {
    Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Symbol(icon, null, tint = Muted)
            Text(title, fontSize = 19.sp)
            Text(subtitle, color = Muted, fontSize = 14.sp)
        }
    }
}

private fun duration(ms: Long): String {
    val sec = ms.coerceAtLeast(0) / 1000
    return "${sec/60}:${(sec%60).toString().padStart(2,'0')}"
}

@Composable
private fun MiniPlayer(
    c: PlayerController,
    client: OpenSubsonicClient,
    coverMotion: Modifier,
    expand: () -> Unit,
) {
    val t = c.current ?: return
    val displayPosition = rememberPlaybackPosition(c)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val showPrevious = maxWidth >= 500.dp
        Column(Modifier.fillMaxWidth().background(LocalPalette.current.mini)) {
            LinearProgressIndicator(
                progress = {
                    (displayPosition.value / (t.duration * 1000L).coerceAtLeast(1))
                        .toFloat()
                        .coerceIn(0f, 1f)
                },
                modifier = Modifier.fillMaxWidth().height(3.dp),
                color = LocalPalette.current.accent,
                trackColor = Color.Transparent,
            )
            Row(
                Modifier.fillMaxWidth().height(57.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f).fillMaxHeight(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Art(
                        client,
                        t.coverArt,
                        coverMotion
                            .size(57.dp)
                            .clickable(enabled = t.albumId != null, role = Role.Button) {
                                c.openTrackAlbum(t)
                            }
                            .semantics { contentDescription = "Open ${t.album}" },
                        size = 320,
                    )
                    Column(
                        Modifier.weight(1f)
                            .fillMaxHeight()
                            .clickable(role = Role.Button, onClick = expand)
                            .padding(end = 15.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            t.artist,
                            fontSize = 13.sp,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            t.title,
                            fontSize = 15.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row {
                    if (showPrevious)
                        Control(
                            Res.drawable.ic_skip_previous,
                            "Previous",
                            iconSize = 30.dp,
                            onClick = c::previous,
                        )
                    Control(
                        if (c.playing) Res.drawable.ic_pause else Res.drawable.ic_play_arrow,
                        if (c.playing) "Pause" else "Play",
                        iconSize = 30.dp,
                        onClick = c::togglePlayback,
                    )
                    Control(Res.drawable.ic_skip_next, "Next", iconSize = 30.dp, onClick = c::next)
                    Spacer(Modifier.width(8.dp))
                }
            }
        }
    }
}

@Composable
private fun NowPlaying(
    c: PlayerController,
    client: OpenSubsonicClient,
    track: Track,
    coverMotion: Modifier,
    collapse: () -> Unit,
) {
    var sideQueueVisible by c::sideQueueVisible
    var menuOpen by remember { mutableStateOf(false) }
    val inlineWaveform = remember(track.sparrowWaveform) { decodeWaveform(track) }
    val fetched by
        key(track.id, client) {
            produceState<com.sidpatchy.sparrow.extensions.Waveform?>(
                null,
                client,
                track.id,
                track.sparrowWaveform,
            ) {
                if (
                    inlineWaveform == null &&
                        track.id !in c.waveformCache &&
                        !c.offline &&
                        "sparrowExperience" in c.capabilities
                )
                    try {
                        val result = SparrowClient(client).waveform(track.id)
                        if (result.peak.isNotEmpty()) value = result
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {}
            }
        }
    val waveform = inlineWaveform ?: c.waveformCache[track.id] ?: fetched
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = maxWidth
        val height = maxHeight
        val landscape =
            width.value / height.value.coerceAtLeast(1f) > if (width <= 500.dp) 1.4f else 1f
        val sideBySide = landscape && width > 500.dp && height > 680.dp
        val scroll = rememberSessionScroll(c, "player:scroll")
        LaunchedEffect(sideBySide) {
            if (sideBySide) scroll.scrollTo(0)
        }
        val scope = rememberCoroutineScope()
        val panelHeight = if (landscape) height else height.coerceAtLeast(440.dp)
        val panelPixels = with(LocalDensity.current) { panelHeight.roundToPx() }
        val showQueue: () -> Unit = {
            if (sideBySide) sideQueueVisible = !sideQueueVisible
            else
                scope.launch {
                    scroll.animateScrollTo(if (scroll.value >= panelPixels / 2) 0 else panelPixels)
                }
        }
        if (sideBySide) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.Center) {
                Box(Modifier.width(width / 2).fillMaxHeight()) {
                    PlayerPanel(
                        c,
                        client,
                        track,
                        waveform,
                        coverMotion,
                        false,
                        true,
                        collapse,
                        showQueue,
                    ) {
                        menuOpen = true
                    }
                }
                AnimatedVisibility(
                    sideQueueVisible,
                    enter = expandHorizontally() + fadeIn(tween(150)),
                    exit = shrinkHorizontally() + fadeOut(tween(150)),
                ) {
                    QueuePanel(
                        c,
                        client,
                        track,
                        Modifier.width(width / 2).fillMaxHeight().padding(start = 15.dp),
                    )
                }
            }
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                Box(Modifier.fillMaxWidth().height(panelHeight)) {
                    PlayerPanel(
                        c,
                        client,
                        track,
                        waveform,
                        coverMotion,
                        landscape,
                        false,
                        collapse,
                        showQueue,
                    ) {
                        menuOpen = true
                    }
                }
                QueuePanel(
                    c,
                    client,
                    track,
                    Modifier.fillMaxWidth().height(height),
                    // Let the stationary player viewport handle drags over partially
                    // visible rows. The queue takes over when its tabs reach the top.
                    scrollTracks = !scroll.canScrollForward,
                )
            }
        }
        if (menuOpen)
            PlayingTrackMenu(c, client, track, { menuOpen = false }) {
                if (sideBySide) sideQueueVisible = true
                else scope.launch { scroll.animateScrollTo(panelPixels) }
            }
    }
}

@Composable
private fun PlayerPanel(
    c: PlayerController,
    client: OpenSubsonicClient,
    track: Track,
    waveform: com.sidpatchy.sparrow.extensions.Waveform?,
    coverMotion: Modifier,
    landscape: Boolean,
    sideBySide: Boolean,
    collapse: () -> Unit,
    queue: () -> Unit,
    menu: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = maxWidth
        val height = maxHeight
        val poster =
            when {
                sideBySide -> minOf(height / 2.5f, width - 30.dp)
                landscape && height <= 100.dp -> height
                landscape -> minOf(width - 250.dp, height - 60.dp).coerceAtLeast(40.dp)
                width < 300.dp -> width
                else -> minOf(width - 70.dp, 300.dp, (height - 300.dp).coerceAtLeast(110.dp))
            }
        val posterContent: @Composable () -> Unit = {
            Art(
                client,
                track.coverArt,
                coverMotion
                    .size(poster)
                    .shadow(14.dp, RoundedCornerShape(8.dp))
                    .clip(RoundedCornerShape(8.dp)),
                size = 900,
            )
        }
        if (landscape && height <= 150.dp) {
            Row(
                Modifier.fillMaxSize().padding(horizontal = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                posterContent()
                Column(
                    Modifier.weight(1f)
                        .clickable(role = Role.Button, onClickLabel = "Track menu", onClick = menu)
                ) {
                    Text(
                        track.artist,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        track.title,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (width > 700.dp)
                    Box(Modifier.weight(1.2f)) {
                        Waveform(c, track, waveform?.loudness?.ifEmpty { waveform.peak }.orEmpty())
                    }
                CompactTransport(c, collapse, width > 450.dp)
            }
        } else if (landscape && height <= 300.dp) {
            Row(
                Modifier.fillMaxSize().padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(15.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                posterContent()
                Column(
                    Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Column(
                        Modifier.fillMaxWidth()
                            .clickable(
                                role = Role.Button,
                                onClickLabel = "Track menu",
                                onClick = menu,
                            ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            track.artist,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            track.title,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Waveform(c, track, waveform?.loudness?.ifEmpty { waveform.peak }.orEmpty())
                    CompactTransport(c, collapse, true)
                }
            }
        } else if (landscape) {
            Row(
                Modifier.fillMaxSize().padding(horizontal = 15.dp, vertical = 15.dp),
                horizontalArrangement = Arrangement.spacedBy(15.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                posterContent()
                Column(
                    Modifier.weight(1f).fillMaxHeight(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Spacer(Modifier.height(1.dp))
                    Box(Modifier.widthIn(max = 500.dp).fillMaxWidth()) {
                        PlaybackControls(
                            c,
                            track,
                            waveform,
                            showVolume = height > 420.dp,
                            compact = height < 440.dp,
                            menu = menu,
                        )
                    }
                    PlayerFooter(c, collapse, queue, menu)
                }
            }
        } else {
            Column(
                Modifier.fillMaxSize()
                    .padding(horizontal = if (width < 300.dp) 0.dp else 15.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Spacer(Modifier.height(if (width < 300.dp) 0.dp else 10.dp))
                posterContent()
                Box(Modifier.widthIn(max = 500.dp).fillMaxWidth()) {
                    PlaybackControls(
                        c,
                        track,
                        waveform,
                        narrow = true,
                        showVolume = height >= 675.dp,
                        compact = height < 600.dp,
                        sideBySide = sideBySide,
                        menu = menu,
                    )
                }
                PlayerFooter(c, collapse, queue, menu, sideBySide)
            }
        }
    }
}

@Composable
private fun CompactTransport(c: PlayerController, collapse: () -> Unit, showSkip: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (showSkip)
            Control(
                Res.drawable.ic_skip_previous,
                "Previous track",
                hitSize = 36.dp,
                onClick = c::previous,
            )
        Control(
            if (c.playing) Res.drawable.ic_pause else Res.drawable.ic_play_arrow,
            if (c.playing) "Pause" else "Play",
            hitSize = 36.dp,
            onClick = c::togglePlayback,
        )
        if (showSkip)
            Control(Res.drawable.ic_skip_next, "Next track", hitSize = 36.dp, onClick = c::next)
        Control(
            Res.drawable.ic_keyboard_arrow_down,
            "Collapse now playing",
            hitSize = 36.dp,
            onClick = collapse,
        )
    }
}

@Composable
private fun QueuePanel(
    c: PlayerController,
    client: OpenSubsonicClient,
    track: Track,
    modifier: Modifier,
    scrollTracks: Boolean = true,
) {
    var tab by c::queueTab
    val related by
        produceState<Result<List<Track>>?>(null, client, track.id, tab) {
            if (tab == 2) {
                value = null
                value =
                    try {
                        Result.success(client.similarTracks(track.id))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        Result.failure(failure)
                    }
            }
        }
    Column(modifier.padding(vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 15.dp)) {
            listOf("BACK TO", "UP NEXT", "RELATED").forEachIndexed { i, label ->
                Column(
                    Modifier.weight(1f).clickable(role = Role.Tab) { tab = i },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        label,
                        Modifier.padding(vertical = 10.dp),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (tab == i) TextPrimary else TextPrimary.copy(alpha = .4f),
                    )
                    HorizontalDivider(
                        thickness = if (tab == i) 3.dp else 1.dp,
                        color = if (tab == i) TextPrimary else TextPrimary.copy(alpha = .13f),
                    )
                }
            }
        }
        val indices =
            when (tab) {
                0 -> (0 until c.index).toList()
                1 -> (c.index + 1 until c.queue.size).toList()
                else -> emptyList()
            }
        val suggestions = related?.getOrNull().orEmpty()
        if (tab == 2 && related == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(24.dp))
            }
        } else if ((tab != 2 && indices.isEmpty()) || (tab == 2 && suggestions.isEmpty())) {
            Box(Modifier.fillMaxSize().padding(15.dp), contentAlignment = Alignment.Center) {
                Text(
                    when (tab) {
                        0 -> "Earlier tracks in the play queue will show up here."
                        1 -> "Add more music to keep listening."
                        else ->
                            if (related?.isFailure == true) "Related tracks are unavailable."
                            else "No related tracks found."
                    },
                    color = Muted,
                    textAlign = TextAlign.Center,
                    fontSize = 15.sp,
                )
            }
        } else
            LazyColumn(
                Modifier.fillMaxSize(),
                state = rememberSessionList(c, "player:queue:$tab"),
                userScrollEnabled = scrollTracks,
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                if (tab == 2)
                    items(suggestions) { song ->
                        TrackRow(c, client, song, showAvailability = true) {
                            c.play(suggestions, suggestions.indexOf(song))
                        }
                    }
                else
                    items(indices, key = { it }) { i ->
                        TrackRow(c, client, c.queue[i], showAvailability = true) {
                            c.jumpToQueue(i)
                        }
                    }
            }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaybackControls(
    c: PlayerController,
    track: Track,
    waveform: com.sidpatchy.sparrow.extensions.Waveform?,
    narrow: Boolean = false,
    showVolume: Boolean = true,
    compact: Boolean = false,
    sideBySide: Boolean = false,
    menu: () -> Unit,
) {
    val quality = (c.localQuality ?: c.streamQuality).takeIf { c.playbackPathTrack == track.id }
    val local = quality != null && c.localQuality != null
    val pinned = c.music.library.sets.any { set -> set.tracks.any { it.id == track.id } }
    val codec =
        quality?.takeUnless { it.format == "original" }?.format?.uppercase()
            ?: track.suffix?.uppercase()
            ?: "AUDIO"
    val delivery =
        when {
            local && pinned -> "Playing from your download"
            local -> "Playing from temporary cache"
            quality == null -> "Playback source unknown"
            c.playbackLocalRoute == true -> "Streaming over LAN"
            else -> "Streaming remotely"
        }
    val encoding =
        when {
            quality == null -> "Encoding unknown"
            !local && "sparrowEditions" !in c.capabilities ->
                "Requested ${quality.label} · actual encoding unverified"
            quality.format == "original" -> "Original $codec"
            else -> "$codec transcode · ${quality.kbps} kbps target"
        }
    val summary = "$delivery · $encoding"
    var pathOpen by remember(track.id) { mutableStateOf(false) }
    if (pathOpen)
        ContextSheet("Playback path", { pathOpen = false }) {
            Column(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(summary, fontSize = 16.sp)
                Text("Source", fontWeight = FontWeight.Bold)
                Text(
                    listOfNotNull(
                            track.suffix?.uppercase(),
                            track.bitRate?.let { "$it kbps" },
                            (waveform?.samplingRate ?: track.samplingRate)?.let {
                                "${it / 1000.0} kHz"
                            },
                            (waveform?.bitDepth ?: track.bitDepth)?.let { "$it-bit" },
                        )
                        .joinToString(" · "),
                    color = Muted,
                )
                Text("Delivery", fontWeight = FontWeight.Bold)
                Text(summary, color = Muted)
                Text("Output", fontWeight = FontWeight.Bold)
                Text(
                    if (c.nativeClient) "FFmpeg decoder · Java Sound" else "Browser audio",
                    color = Muted,
                )
                if (quality != null) c.playbackOutput?.let { Text(it, color = Muted) }
            }
        }
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 7.dp else 15.dp),
    ) {
        if (narrow) Waveform(c, track, waveform?.loudness?.ifEmpty { waveform.peak }.orEmpty())
        val titleSize = if (sideBySide) 20.sp else 17.sp
        Column(
            Modifier.fillMaxWidth()
                .clickable(role = Role.Button, onClickLabel = "Track menu", onClick = menu),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                track.artist,
                fontSize = titleSize,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                track.title,
                fontSize = titleSize,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Text(
                track.album + (track.year?.let { " ($it)" } ?: ""),
                fontSize = titleSize,
                color = Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!narrow) Waveform(c, track, waveform?.loudness?.ifEmpty { waveform.peak }.orEmpty())
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                StatusTooltip(
                    summary,
                    accessibleLabel = "Playback path: $summary",
                    onClick = { pathOpen = true },
                ) {
                    Row(
                        Modifier.padding(vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(codec, fontSize = 13.sp, color = Muted)
                        val dotColor =
                            when {
                                quality == null || !local && "sparrowEditions" !in c.capabilities ->
                                    Muted
                                quality.format == "original" -> Color(0xFF72D69B)
                                else -> Color(0xFF78BFFF)
                            }
                        Box(
                            if (local) Modifier.size(8.dp).background(dotColor, CircleShape)
                            else Modifier.size(8.dp).border(1.5.dp, dotColor, CircleShape)
                        )
                    }
                }
            }
            Row {
                (1..5).forEach { rating ->
                    val rated = (track.userRating ?: 0) >= rating
                    Control(
                        if (rated) Res.drawable.ic_star else Res.drawable.ic_star_outline,
                        "Rate $rating stars",
                        selected = rated,
                        iconSize = 19.dp,
                        hitSize = 22.dp,
                    ) {
                        c.rateCurrent(rating)
                    }
                }
            }
            Box(Modifier.weight(1f)) {
                if (quality != null && quality.format != "original")
                    Text("${quality.kbps} kbps", fontSize = 13.sp, color = Muted)
                else
                    (waveform?.samplingRate ?: track.samplingRate)?.let {
                        Text(
                            "${it/1000.0}${(waveform?.bitDepth ?: track.bitDepth)?.let{b->" / $b"}?:""}",
                            fontSize = 13.sp,
                            color = Muted,
                        )
                    }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (sideBySide)
                Control(
                    Res.drawable.ic_shuffle,
                    "Shuffle",
                    selected = c.shuffle,
                    iconSize = 28.dp,
                    onClick = c::toggleShuffle,
                )
            Control(
                Res.drawable.ic_skip_previous,
                "Previous track",
                iconSize = 34.dp,
                hitSize = 54.dp,
                onClick = c::previous,
            )
            Box(Modifier.clip(CircleShape).background(Color.White.copy(alpha = .16f))) {
                Control(
                    if (c.playing) Res.drawable.ic_pause else Res.drawable.ic_play_arrow,
                    if (c.playing) "Pause" else "Play",
                    hitSize = 60.dp,
                    iconSize = 42.dp,
                    onClick = c::togglePlayback,
                )
            }
            Control(
                Res.drawable.ic_skip_next,
                "Next track",
                iconSize = 34.dp,
                hitSize = 54.dp,
                onClick = c::next,
            )
            if (sideBySide)
                Control(
                    if (c.repeatMode == 2) Res.drawable.ic_repeat_one else Res.drawable.ic_repeat,
                    "Repeat",
                    selected = c.repeatMode != 0,
                    iconSize = 28.dp,
                    onClick = c::cycleRepeat,
                )
        }
        if (showVolume)
            Row(
                Modifier.fillMaxWidth(.85f).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Control(
                    if (c.volume == 0) Res.drawable.ic_volume_off else Res.drawable.ic_volume_up,
                    "Mute or unmute",
                ) {
                    c.changeVolume(if (c.volume == 0) 80 else 0)
                }
                VolumeSlider(c, Modifier.weight(1f))
            }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VolumeSlider(c: PlayerController, modifier: Modifier = Modifier) {
    Slider(
        c.volume.toFloat(),
        { c.changeVolume(it.toInt()) },
        valueRange = 0f..100f,
        modifier = modifier.height(36.dp),
        thumb = { Box(Modifier.size(14.dp).background(TextPrimary, CircleShape)) },
        track = {
            val accent = LocalPalette.current.accent
            Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                val y = size.height / 2
                drawLine(
                    Muted.copy(alpha = .32f),
                    Offset(0f, y),
                    Offset(size.width, y),
                    size.height,
                    StrokeCap.Round,
                )
                drawLine(
                    accent,
                    Offset(0f, y),
                    Offset(size.width * c.volume / 100f, y),
                    size.height,
                    StrokeCap.Round,
                )
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Waveform(c: PlayerController, t: Track, peaks: List<Float>) {
    val length = (t.duration * 1000L).coerceAtLeast(1)
    val displayPosition = rememberPlaybackPosition(c)
    val drag = remember(t.id, c.index) { mutableStateOf<Float?>(null) }
    val progress =
        remember(displayPosition, drag, length) {
            derivedStateOf {
                (drag.value ?: (displayPosition.value / length).toFloat()).coerceIn(0f, 1f)
            }
        }
    // The visible handle uses the frame clock in the draw phase. Material's
    // invisible slider only needs a second-resolution value while playing;
    // this avoids remeasuring the slider and timers for every display frame.
    val sliderPosition by
        remember(progress, drag, length) {
            derivedStateOf {
                drag.value ?: ((progress.value * length / 1000).toLong() * 1000f / length)
            }
        }
    val elapsed by
        remember(progress, length) {
            derivedStateOf { duration((progress.value * length).toLong()) }
        }
    var remaining by c::remainingTime
    val remainingTime by
        remember(progress, length) {
            derivedStateOf {
                duration((length - progress.value * length).toLong().coerceAtLeast(0))
            }
        }
    val scope = rememberCoroutineScope()
    var finishSeek by remember(t.id, c.index) { mutableStateOf<Job?>(null) }
    val accent = LocalPalette.current.accent
    val timeTextStyle = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
    val timeWidth = (duration(length).length * 8 + 4).dp
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Text(
            elapsed,
            Modifier.width(timeWidth),
            style = timeTextStyle,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
        )
        Slider(
            sliderPosition,
            {
                finishSeek?.cancel()
                drag.value = it
            },
            onValueChangeFinished = {
                drag.value?.let { target ->
                    val position = (target.toDouble() * length / 1000).roundToLong() * 1000
                    val seek = c.seek(position.coerceIn(0, length))
                    finishSeek = scope.launch {
                        seek.join()
                        drag.value = null
                    }
                }
            },
            modifier =
                Modifier.weight(1f).height(48.dp).semantics {
                    contentDescription = "Playback position"
                },
            thumb = {
                // Keep Material's touch/keyboard slider geometry, but draw the thumb
                // in the track so its x-coordinate is not rounded to a layout pixel.
                Spacer(Modifier.size(12.dp, 48.dp))
            },
            track = {
                WaveformTrack(peaks, progress, accent)
            },
        )
        Text(
            if (remaining) "-$remainingTime" else duration(length),
            Modifier.width(timeWidth + 8.dp).clickable(role = Role.Button) {
                remaining = !remaining
            },
            style = timeTextStyle,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun WaveformTrack(peaks: List<Float>, progress: State<Float>, accent: Color) {
    val drawing =
        remember(peaks, accent, progress) {
            Modifier.drawWithCache {
                val center = size.height / 2
                val waveformHalfHeight = 17.5.dp.toPx()
                val path = Path()
                // Match the amount of detail to the actual drawing width. Average neighboring
                // loudness samples when shrinking, without inventing detail on older servers.
                val count = minOf(peaks.size, (size.width / 2).toInt().coerceAtLeast(2))
                val amplitudes =
                    if (count < 2) {
                        floatArrayOf(1.5.dp.toPx(), 1.5.dp.toPx())
                    } else {
                        FloatArray(count) { i ->
                            val start = i * peaks.size / count
                            val end = (i + 1) * peaks.size / count
                            val level =
                                peaks.subList(start, end).average().toFloat().coerceIn(0f, 1f)
                            (level * waveformHalfHeight).coerceAtLeast(1.dp.toPx())
                        }
                    }
                val step = size.width / amplitudes.lastIndex
                fun point(i: Int) = amplitudes[i.coerceIn(amplitudes.indices)]
                // Cubic interpolation with bounded handles: rounded peaks and troughs,
                // without overshooting the actual loudness envelope.
                fun edge(direction: Int) {
                    val indices =
                        if (direction < 0) amplitudes.indices else amplitudes.indices.reversed()
                    val stride = if (direction < 0) 1 else -1
                    path.lineTo(indices.first * step, center + direction * point(indices.first))
                    for (i in indices) {
                        if (i == indices.last) break
                        val j = i + stride
                        val a = point(i)
                        val b = point(j)
                        val min = minOf(a, b)
                        val max = maxOf(a, b)
                        val controlA = (a + (b - point(i - stride)) / 6).coerceIn(min, max)
                        val controlB = (b - (point(j + stride) - a) / 6).coerceIn(min, max)
                        path.cubicTo(
                            (i + stride / 3f) * step,
                            center + direction * controlA,
                            (j - stride / 3f) * step,
                            center + direction * controlB,
                            j * step,
                            center + direction * b,
                        )
                    }
                }
                path.moveTo(0f, center - point(0))
                edge(-1)
                edge(1)
                path.close()
                onDrawBehind {
                    val x = size.width * progress.value
                    drawLine(
                        Muted.copy(alpha = .42f),
                        Offset(0f, center),
                        Offset(size.width, center),
                        1.dp.toPx(),
                    )
                    drawPath(path, TextPrimary.copy(alpha = .40f))
                    clipRect(right = x) {
                        drawPath(path, accent)
                    }
                    drawLine(
                        TextPrimary,
                        Offset(x, center - 18.dp.toPx()),
                        Offset(x, center + 18.dp.toPx()),
                        strokeWidth = 2.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                    drawCircle(TextPrimary, radius = 5.dp.toPx(), center = Offset(x, center))
                }
            }
        }
    Spacer(Modifier.fillMaxWidth().height(48.dp).then(drawing))
}

@Composable
private fun PlayerFooter(
    c: PlayerController,
    collapse: () -> Unit,
    queue: () -> Unit,
    more: () -> Unit,
    sideBySide: Boolean = false,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val hit = minOf(maxWidth / 7, 44.dp)
        Row(
            Modifier.fillMaxWidth().height(54.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.Start) {
                Control(
                    Res.drawable.ic_more_horiz,
                    "More",
                    hitSize = hit,
                    iconSize = 28.dp,
                    onClick = more,
                )
                Control(
                    Res.drawable.ic_queue_music,
                    "Queue",
                    hitSize = hit,
                    iconSize = 28.dp,
                    onClick = queue,
                )
                if (!sideBySide)
                    Control(
                        Res.drawable.ic_shuffle,
                        "Shuffle",
                        selected = c.shuffle,
                        hitSize = hit,
                        iconSize = 28.dp,
                        onClick = c::toggleShuffle,
                    )
            }
            Control(
                Res.drawable.ic_keyboard_arrow_down,
                "Collapse now playing",
                hitSize = hit,
                iconSize = 32.dp,
                onClick = collapse,
            )
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                if (!sideBySide)
                    Control(
                        if (c.repeatMode == 2) Res.drawable.ic_repeat_one
                        else Res.drawable.ic_repeat,
                        "Repeat",
                        selected = c.repeatMode != 0,
                        hitSize = hit,
                        iconSize = 28.dp,
                        onClick = c::cycleRepeat,
                    )
                Control(
                    Res.drawable.ic_cast,
                    "Casting unavailable",
                    enabled = false,
                    hitSize = hit,
                    iconSize = 28.dp,
                ) {}
            }
        }
    }
}
