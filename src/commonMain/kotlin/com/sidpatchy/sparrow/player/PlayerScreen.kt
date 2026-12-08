package com.sidpatchy.sparrow.player

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.extensions.*
import com.sidpatchy.sparrow.opensubsonic.*
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlin.time.Clock
import kotlinx.coroutines.*
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.decodeToImageBitmap
import org.jetbrains.compose.resources.painterResource

private val TextPrimary = Color(0xFFF5F5F1)
private val Muted = Color(0xFFB8B9AE)
private val DefaultAccent = Color(0xFF769C4E)
private val DefaultBackground = Color(0xFF202821)
private val Shape = RoundedCornerShape(12.dp)

private data class Palette(val top: Color, val bottom: Color, val accent: Color, val mini: Color)

private val LocalPalette = staticCompositionLocalOf {
    Palette(DefaultBackground, Color(0xFF24221F), DefaultAccent, Color(0xFF344A2D))
}
private val LocalArtCache = staticCompositionLocalOf {
    mutableMapOf<Pair<String, Int>, ImageBitmap>()
}

@Composable
private fun artwork(client: OpenSubsonicClient, id: String?, size: Int): ImageBitmap? {
    val cache = LocalArtCache.current
    val bitmap by
        produceState<ImageBitmap?>(id?.let { cache[it to size] }, client, id, size) {
            value = id?.let { cache[it to size] }
            if (id != null && value == null)
                try {
                    val decoded = client.coverArt(id, size).decodeToImageBitmap()
                    if (cache.size >= 100) cache.remove(cache.keys.first())
                    cache[id to size] = decoded
                    value = decoded
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {}
        }
    return bitmap
}

private fun palette(bitmap: ImageBitmap?): Palette {
    if (bitmap == null)
        return Palette(DefaultBackground, Color(0xFF2D2721), DefaultAccent, Color(0xFF344A2D))
    return try {
        val pixels = bitmap.toPixelMap()
        fun average(from: Int, to: Int): Color {
            var r = 0f
            var g = 0f
            var b = 0f
            var count = 0
            val step = (bitmap.width / 16).coerceAtLeast(1)
            for (y in from until to step step) for (x in 0 until bitmap.width step step) {
                val c = pixels[x, y]
                r += c.red
                g += c.green
                b += c.blue
                count++
            }
            return if (count == 0) DefaultAccent else Color(r / count, g / count, b / count)
        }
        val upper = average(0, bitmap.height / 2)
        val lower = average(bitmap.height / 2, bitmap.height)
        val accent = lerp(upper, Color.White, .22f)
        Palette(
            lerp(lerp(upper, Color.White, .09f), Color.Black, .20f),
            lerp(lerp(lower, Color.White, .06f), Color.Black, .23f),
            accent,
            lerp(upper, Color.Black, .09f),
        )
    } catch (_: Exception) {
        Palette(DefaultBackground, Color(0xFF2D2721), DefaultAccent, Color(0xFF344A2D))
    }
}

@Composable
private fun Art(
    client: OpenSubsonicClient,
    id: String?,
    modifier: Modifier,
    person: Boolean = false,
    size: Int = 320,
) {
    val bitmap = artwork(client, id, size)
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
private fun Symbol(
    resource: DrawableResource,
    label: String?,
    modifier: Modifier = Modifier,
    tint: Color = TextPrimary,
) {
    Icon(painterResource(resource), label, modifier.size(24.dp), tint = tint)
}

@Composable
private fun Control(
    resource: DrawableResource,
    label: String,
    enabled: Boolean = true,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    IconButton(onClick, enabled = enabled, modifier = Modifier.size(48.dp)) {
        Symbol(
            resource,
            label,
            tint =
                if (!enabled) Muted.copy(alpha = .45f)
                else if (selected) LocalPalette.current.accent else TextPrimary,
        )
    }
}

@Composable
fun PlayerScreen(
    controller: PlayerController,
    initialServer: String = "http://127.0.0.1:4040",
    onNavigationChanged: ((Int, () -> Unit) -> Unit)? = null,
) {
    val connection = controller.client
    val current = controller.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(connection) { if (connection == null) expanded = false }
    val holder = rememberSaveableStateHolder()
    val cache = remember(connection) { linkedMapOf<Pair<String, Int>, ImageBitmap>() }
    CompositionLocalProvider(LocalArtCache provides cache) {
        val cover = if (connection != null) artwork(connection, current?.coverArt, 64) else null
        val colors = remember(cover) { palette(cover) }
        val back: () -> Unit = { if (expanded) expanded = false else controller.back() }
        val navigationDepth = controller.navigationDepth + if (expanded) 1 else 0
        SideEffect {
            onNavigationChanged?.invoke(navigationDepth, back)
        }
        CompositionLocalProvider(
            LocalPalette provides colors,
            LocalContentColor provides TextPrimary,
        ) {
            MaterialTheme(
                colorScheme =
                    darkColorScheme(
                        primary = colors.accent,
                        onPrimary = Color.Black,
                        background = colors.top,
                        surface = Color(0xFF292C27),
                        onSurface = TextPrimary,
                        onSurfaceVariant = Muted,
                        secondary = colors.accent,
                    )
            ) {
                Box(
                    Modifier.fillMaxSize()
                        .background(Brush.verticalGradient(listOf(colors.top, colors.bottom)))
                ) {
                    if (connection == null) Login(controller, initialServer)
                    else {
                        Column(
                            Modifier.fillMaxSize()
                                .then(if (expanded) Modifier.clearAndSetSemantics {} else Modifier)
                        ) {
                            Header(controller)
                            if (controller.busy)
                                LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                holder.SaveableStateProvider(
                                    controller.page +
                                        ":" +
                                        (controller.selectedAlbum?.id
                                            ?: controller.selectedPlaylist?.id
                                            ?: "")
                                ) {
                                    Content(controller, connection)
                                }
                            }
                            if (current != null)
                                MiniPlayer(controller, connection) { expanded = true }
                            BottomNavigation(controller)
                        }
                        if (expanded && current != null) {
                            Box(
                                Modifier.fillMaxSize()
                                    .background(
                                        Brush.verticalGradient(listOf(colors.top, colors.bottom))
                                    )
                                    .pointerInput(Unit) {
                                        awaitPointerEventScope { while (true) awaitPointerEvent() }
                                    }
                            ) {
                                NowPlaying(controller, connection, current) { expanded = false }
                            }
                        }
                    }
                    controller.error?.let {
                        AlertDialog(
                            onDismissRequest = controller::clearError,
                            title = { Text("Sparrow") },
                            text = { Text(it) },
                            confirmButton = { TextButton(controller::clearError) { Text("OK") } },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Login(c: PlayerController, initialServer: String) {
    var server by remember { mutableStateOf(initialServer) }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf(false) }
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
            Text("Connect to your music server", color = Muted, fontSize = 16.sp)
            OutlinedTextField(
                server,
                { server = it },
                label = { Text("Server URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                enabled = !c.busy,
            )
            OutlinedTextField(
                user,
                { user = it },
                label = { Text(if (apiKey) "Username (optional)" else "Username") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                enabled = !c.busy,
            )
            OutlinedTextField(
                password,
                { password = it },
                label = { Text(if (apiKey) "API key" else "Password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
                enabled = !c.busy,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(apiKey, { apiKey = it })
                Text("Use API key")
            }
            Button(
                { c.login(server, user, password, apiKey) },
                modifier = Modifier.fillMaxWidth(),
                enabled = !c.busy && password.isNotBlank() && (apiKey || user.isNotBlank()),
            ) {
                Text("Sign in")
            }
            OutlinedButton(
                { c.loginOidc(server) },
                modifier = Modifier.fillMaxWidth(),
                enabled = !c.busy,
            ) {
                Text("Sign in with Authentik")
            }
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

@Composable
private fun Header(c: PlayerController) {
    Row(
        Modifier.fillMaxWidth().height(49.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (c.canGoBack) {
            Control(Res.drawable.ic_arrow_back, "Back", onClick = c::back)
            Spacer(Modifier.width(4.dp))
        }
        Column(Modifier.weight(1f)) {
            val title =
                if (c.page == "Home") "Music"
                else c.selectedAlbum?.name ?: c.selectedPlaylist?.name ?: c.page
            Text(
                title,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (c.page == "Home")
                Text(
                    "on ${c.client?.baseUrl?.substringAfter("://")?.substringBefore('/')}",
                    fontSize = 11.sp,
                    color = Muted,
                )
        }
        Control(Res.drawable.ic_cast, "Casting unavailable", enabled = false) {}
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
    Row(
        Modifier.fillMaxWidth().height(51.dp).background(Color(0xFF22221F).copy(alpha = .93f)),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEach { (name, icon) ->
            Box(
                Modifier.weight(1f).fillMaxHeight().clickable(enabled = !c.busy) {
                    c.navigate(name)
                },
                contentAlignment = Alignment.Center,
            ) {
                Symbol(
                    icon,
                    name,
                    tint = if (c.activeTab == name) TextPrimary else Muted.copy(alpha = .65f),
                )
            }
        }
    }
}

@Composable
private fun Content(c: PlayerController, client: OpenSubsonicClient) {
    when {
        c.selectedAlbum != null -> AlbumDetail(c, client, c.selectedAlbum!!)
        c.selectedPlaylist != null -> TrackList(c, client, c.selectedPlaylist!!.entry)
        c.page == "Home" -> Home(c, client)
        c.page == "Library" -> Library(c)
        c.page == "Artists" -> Artists(c, client)
        c.page == "Playlists" ->
            LazyColumn {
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
        c.page == "Downloads" ->
            EmptyState(
                Res.drawable.ic_download,
                "Downloads",
                "Offline downloads are not available in this build.",
            )
        c.page == "Settings" -> Settings(c)
        c.page == "Server" ->
            Box(Modifier.fillMaxSize().padding(horizontal = 15.dp)) { Management(c) }
        c.page in listOf("Artist Genres", "Album Genres") ->
            LazyColumn {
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
        Modifier.fillMaxWidth().padding(horizontal = 15.dp).padding(top = 12.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        if (action != null) Control(Res.drawable.ic_chevron_right, title, onClick = action)
    }
    HorizontalDivider(Modifier.padding(horizontal = 15.dp), color = Color.White.copy(alpha = .14f))
}

@Composable
private fun Home(c: PlayerController, client: OpenSubsonicClient) {
    LazyColumn(Modifier.fillMaxSize()) {
        item { Section("MIXES FOR YOU") }
        item {
            if (c.mixes.isEmpty())
                Text("Play music to discover mixes.", Modifier.padding(15.dp), color = Muted)
            else
                LazyRow(
                    contentPadding = PaddingValues(15.dp, 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(c.mixes) { album ->
                        Column(
                            Modifier.width(230.dp)
                                .clip(RoundedCornerShape(15.dp))
                                .background(LocalPalette.current.mini.copy(alpha = .8f))
                                .clickable { c.playMix(album) }
                        ) {
                            Box(Modifier.height(144.dp).fillMaxWidth()) {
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
                                modifier = Modifier.fillMaxWidth().height(64.dp).padding(12.dp),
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
                    .padding(horizontal = 15.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Art(
                    client,
                    track?.coverArt,
                    Modifier.size(48.dp).clip(RoundedCornerShape(4.dp)),
                    size = 128,
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        play.title ?: track?.title ?: "Unknown track",
                        fontSize = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        play.artist ?: track?.artist.orEmpty(),
                        fontSize = 14.sp,
                        color = Muted,
                        maxLines = 1,
                    )
                    Text(
                        relativeTime(play.playedAt),
                        fontSize = 13.sp,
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
                contentPadding = PaddingValues(15.dp, 12.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(c.albums.distinctBy { it.sparrowAlbumGroupId ?: it.id }) { album ->
                    AlbumTile(c, client, album, Modifier.width(145.dp))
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
            .clickable(enabled = action != null) { action?.invoke() }
            .heightIn(min = 59.dp)
            .padding(horizontal = 15.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) Symbol(icon, null)
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, lineHeight = 20.sp)
            subtitle?.let { Text(it, fontSize = 14.sp, lineHeight = 18.sp, color = Muted) }
        }
        if (action != null) Symbol(Res.drawable.ic_chevron_right, null, Modifier.size(20.dp))
    }
}

@Composable
private fun Library(c: PlayerController) {
    val o = c.overview
    LazyColumn(Modifier.fillMaxSize()) {
        item { Entry("Artists", o?.let { "${it.artists} artists" }, { c.navigate("Artists") }) }
        item { Entry("Albums", o?.let { "${it.albums} albums" }, { c.navigate("Albums") }) }
        item { Entry("Compilations", null, { c.navigate("Compilations") }) }
        item { Entry("Soundtracks", null, { c.navigate("Soundtracks") }) }
        item { Entry("Tracks", o?.let { "${it.tracks} tracks" }, { c.navigate("Tracks") }) }
        item {
            Entry("Playlists", o?.let { "${it.playlists} playlists" }, { c.navigate("Playlists") })
        }
        item {
            Entry(
                "Artist Genres",
                o?.let { "${it.genres} genres" },
                { c.navigate("Artist Genres") },
            )
        }
        item {
            Entry("Album Genres", o?.let { "${it.genres} genres" }, { c.navigate("Album Genres") })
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
    val grid = rememberLazyGridState()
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
                GridCells.Adaptive(116.dp),
                Modifier.weight(1f),
                state = grid,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 15.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                        artist.genre?.let {
                            Text(
                                it,
                                fontSize = 13.sp,
                                color = Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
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
        remember(c.albums, c.descending) {
            val groups = c.albums.distinctBy { it.sparrowAlbumGroupId ?: it.id }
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
                GridCells.Adaptive(140.dp),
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
            Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(8.dp)),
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
private fun AlbumDetail(c: PlayerController, client: OpenSubsonicClient, album: Album) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(15.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Art(client, album.coverArt, Modifier.size(144.dp).clip(Shape))
                Column(Modifier.weight(1f)) {
                    Text(album.name, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                    Text(album.artist, color = Muted, fontSize = 15.sp)
                    Text(
                        "${album.year?:""}  ·  ${album.songCount} tracks",
                        color = Muted,
                        fontSize = 13.sp,
                    )
                    album.version?.let { Text(it, color = Muted, fontSize = 13.sp) }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
                Control(Res.drawable.ic_play_arrow, "Play album") { c.play(album.song) }
                Control(Res.drawable.ic_shuffle, "Shuffle album") { c.play(album.song.shuffled()) }
                Control(Res.drawable.ic_playlist_add, "Add album to queue") { c.append(album.song) }
            }
        }
        c.selectedGroup?.let { group ->
            item {
                var open by remember { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box {
                        TextButton({ open = true }) {
                            Text("Editions (${group.edition.size})")
                            Symbol(Res.drawable.ic_keyboard_arrow_down, null)
                        }
                        DropdownMenu(open, { open = false }) {
                            group.edition.forEach { edition ->
                                DropdownMenuItem(
                                    text = { Text(edition.version ?: edition.name) },
                                    onClick = {
                                        open = false
                                        c.chooseEdition(edition)
                                    },
                                )
                            }
                        }
                    }
                    TextButton(c::preferEdition, enabled = group.preferredEditionId != album.id) {
                        Text("Set as preferred")
                    }
                }
            }
        }
        items(album.song.size) { i ->
            TrackRow(c, client, album.song[i], i + 1) { c.play(album.song, i) }
        }
    }
}

@Composable
private fun TrackList(c: PlayerController, client: OpenSubsonicClient, tracks: List<Track>) {
    Column {
        Toolbar(c, { c.play(tracks) }, { c.play(tracks.shuffled()) }, { c.append(tracks) })
        LazyColumn {
            items(tracks.size) { i -> TrackRow(c, client, tracks[i], i + 1) { c.play(tracks, i) } }
        }
    }
}

@Composable
private fun TrackRow(
    c: PlayerController,
    client: OpenSubsonicClient,
    t: Track,
    number: Int? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (number != null)
            Text(number.toString(), Modifier.width(27.dp), color = Muted, fontSize = 14.sp)
        else
            Art(client, t.coverArt, Modifier.size(44.dp).clip(RoundedCornerShape(5.dp)), size = 128)
        Column(Modifier.weight(1f)) {
            Text(t.title, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                t.artist,
                color = Muted,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(duration(t.duration * 1000L), fontSize = 13.sp, color = Muted)
    }
}

@Composable
private fun Search(c: PlayerController, client: OpenSubsonicClient) {
    var query by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            query,
            { query = it },
            placeholder = { Text("Search music") },
            leadingIcon = { Symbol(Res.drawable.ic_search, null) },
            trailingIcon = { Control(Res.drawable.ic_search, "Search") { c.search(query) } },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 5.dp),
            keyboardOptions =
                androidx.compose.foundation.text.KeyboardOptions(
                    imeAction = androidx.compose.ui.text.input.ImeAction.Search
                ),
            keyboardActions =
                androidx.compose.foundation.text.KeyboardActions(onSearch = { c.search(query) }),
        )
        LaunchedEffect(query) {
            if (query.isNotBlank()) {
                delay(400)
                c.search(query)
            }
        }
        LazyColumn {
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
                            Modifier.size(52.dp).clip(RoundedCornerShape(4.dp)),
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
private fun Settings(c: PlayerController) {
    val scope = rememberCoroutineScope()
    LazyColumn {
        item { Entry("Account", c.profile?.username, null, Res.drawable.ic_person) }
        if (c.profile?.adminRole == true)
            item {
                Entry(
                    "Server",
                    "Library and users",
                    { c.navigate("Server") },
                    Res.drawable.ic_settings,
                )
            }
        item {
            Entry(
                "Disconnect",
                c.client?.baseUrl,
                { scope.launch { runCatching { c.disconnect() } } },
                Res.drawable.ic_power_settings_new,
            )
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
private fun MiniPlayer(c: PlayerController, client: OpenSubsonicClient, expand: () -> Unit) {
    val t = c.current ?: return
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val showPrevious = maxWidth >= 600.dp
        Column(Modifier.fillMaxWidth().background(LocalPalette.current.mini)) {
            LinearProgressIndicator(
                progress = {
                    (c.position.toFloat() / (t.duration * 1000L).coerceAtLeast(1)).coerceIn(0f, 1f)
                },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = LocalPalette.current.accent,
                trackColor = Color.Transparent,
            )
            Row(
                Modifier.fillMaxWidth().height(57.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f).fillMaxHeight().clickable(onClick = expand),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Art(client, t.coverArt, Modifier.size(57.dp), size = 128)
                    Column(Modifier.weight(1f)) {
                        Text(
                            t.artist,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            t.title,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row {
                    if (showPrevious)
                        Control(Res.drawable.ic_skip_previous, "Previous", onClick = c::previous)
                    Control(
                        if (c.playing) Res.drawable.ic_pause else Res.drawable.ic_play_arrow,
                        if (c.playing) "Pause" else "Play",
                        onClick = c::togglePlayback,
                    )
                    Control(Res.drawable.ic_skip_next, "Next", onClick = c::next)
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
    collapse: () -> Unit,
) {
    var queueOpen by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    val waveform by
        produceState<com.sidpatchy.sparrow.extensions.Waveform?>(null, client, track.id) {
            value = null
            if ("sparrowExperience" in c.capabilities)
                try {
                    value = SparrowClient(client).waveform(track.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {}
        }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 650.dp
        val narrowSide = (maxWidth - 74.dp).coerceIn(160.dp, 390.dp)
        if (wide)
            Row(
                Modifier.fillMaxSize().padding(16.dp, 22.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BoxWithConstraints(
                    Modifier.weight(.59f).fillMaxHeight(),
                    contentAlignment = Alignment.Center,
                ) {
                    val size = minOf(maxWidth, maxHeight)
                    Art(
                        client,
                        track.coverArt,
                        Modifier.size(size)
                            .shadow(14.dp, RoundedCornerShape(8.dp))
                            .clip(RoundedCornerShape(8.dp)),
                        size = 900,
                    )
                }
                Column(
                    Modifier.weight(.41f).fillMaxHeight(),
                    verticalArrangement = Arrangement.SpaceBetween,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(1.dp))
                    PlaybackControls(c, track, waveform)
                    PlayerFooter(c, collapse, { queueOpen = true }, { menuOpen = true })
                }
            }
        else
            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                Column(
                    Modifier.weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(top = 22.dp, bottom = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    val side = narrowSide
                    Art(
                        client,
                        track.coverArt,
                        Modifier.size(side)
                            .shadow(14.dp, RoundedCornerShape(8.dp))
                            .clip(RoundedCornerShape(8.dp)),
                        size = 700,
                    )
                    PlaybackControls(c, track, waveform, narrow = true)
                }
                PlayerFooter(c, collapse, { queueOpen = true }, { menuOpen = true })
            }
    }
    if (queueOpen)
        AlertDialog(
            onDismissRequest = { queueOpen = false },
            title = { Text("Play queue") },
            text = {
                LazyColumn(Modifier.heightIn(max = 430.dp)) {
                    items(c.queue.size) { index ->
                        TrackRow(c, client, c.queue[index], index + 1) {
                            c.play(c.queue, index)
                            queueOpen = false
                        }
                    }
                }
            },
            confirmButton = { TextButton({ queueOpen = false }) { Text("Close") } },
        )
    if (menuOpen)
        AlertDialog(
            onDismissRequest = { menuOpen = false },
            title = { Text(track.title) },
            text = {
                Column {
                    Entry(
                        "Play queue",
                        null,
                        {
                            menuOpen = false
                            queueOpen = true
                        },
                        Res.drawable.ic_queue_music,
                    )
                    Entry(
                        "Add to favorites",
                        null,
                        {
                            menuOpen = false
                            c.rateCurrent(5)
                        },
                        Res.drawable.ic_star,
                    )
                }
            },
            confirmButton = { TextButton({ menuOpen = false }) { Text("Close") } },
        )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaybackControls(
    c: PlayerController,
    track: Track,
    waveform: com.sidpatchy.sparrow.extensions.Waveform?,
    narrow: Boolean = false,
) {
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (narrow) 12.dp else 24.dp),
    ) {
        if (narrow) Waveform(c, track, waveform?.peak.orEmpty())
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(track.artist, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.title, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 2)
            Text(
                track.album + (track.year?.let { " ($it)" } ?: ""),
                fontSize = 16.sp,
                color = Muted,
                maxLines = 2,
            )
        }
        if (!narrow) Waveform(c, track, waveform?.peak.orEmpty())
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(track.suffix?.uppercase() ?: "AUDIO", fontSize = 13.sp, color = Muted)
            Row {
                (1..5).forEach { rating ->
                    IconButton({ c.rateCurrent(rating) }, modifier = Modifier.size(23.dp)) {
                        Symbol(
                            Res.drawable.ic_star,
                            "Rate $rating stars",
                            tint =
                                if ((track.userRating ?: 0) >= rating) LocalPalette.current.accent
                                else Muted,
                        )
                    }
                }
            }
            (waveform?.samplingRate ?: track.samplingRate)?.let {
                Text(
                    "${it/1000.0}${(waveform?.bitDepth ?: track.bitDepth)?.let{b->" / $b"}?:""}",
                    fontSize = 13.sp,
                    color = Muted,
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(21.dp),
        ) {
            Control(Res.drawable.ic_skip_previous, "Previous track", onClick = c::previous)
            FilledIconButton(
                c::togglePlayback,
                modifier = Modifier.size(62.dp),
                colors =
                    IconButtonDefaults.filledIconButtonColors(
                        containerColor = LocalPalette.current.accent.copy(alpha = .23f),
                        contentColor = TextPrimary,
                    ),
            ) {
                Icon(
                    painterResource(
                        if (c.playing) Res.drawable.ic_pause else Res.drawable.ic_play_arrow
                    ),
                    if (c.playing) "Pause" else "Play",
                    Modifier.size(35.dp),
                    tint = TextPrimary,
                )
            }
            Control(Res.drawable.ic_skip_next, "Next track", onClick = c::next)
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Control(
                if (c.volume == 0) Res.drawable.ic_volume_off else Res.drawable.ic_volume_up,
                "Mute or unmute",
            ) {
                c.changeVolume(if (c.volume == 0) 80 else 0)
            }
            Slider(
                c.volume.toFloat(),
                { c.changeVolume(it.toInt()) },
                valueRange = 0f..100f,
                modifier = Modifier.weight(1f).height(36.dp),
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
    }
}

@Composable
private fun Waveform(c: PlayerController, t: Track, peaks: List<Float>) {
    val length = (t.duration * 1000L).coerceAtLeast(1)
    var drag by remember(t.id) { mutableStateOf<Float?>(null) }
    val progress = (drag ?: c.position.toFloat() / length).coerceIn(0f, 1f)
    val accent = LocalPalette.current.accent
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Text(duration((progress * length).toLong()), fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Box(Modifier.weight(1f).height(42.dp), contentAlignment = Alignment.Center) {
            if (peaks.isNotEmpty())
                Canvas(Modifier.fillMaxSize()) {
                    val step = size.width / peaks.size
                    for ((i, p) in peaks.withIndex()) {
                        val x = i * step + step / 2
                        val half = (p.coerceIn(0f, 1f) * size.height / 2).coerceAtLeast(1f)
                        drawLine(
                            if (i.toFloat() / peaks.size <= progress) accent
                            else Muted.copy(alpha = .55f),
                            Offset(x, size.height / 2 - half),
                            Offset(x, size.height / 2 + half),
                            step.coerceAtLeast(1f),
                        )
                    }
                    drawLine(
                        Muted.copy(alpha = .6f),
                        Offset(0f, size.height / 2),
                        Offset(size.width, size.height / 2),
                        1f,
                    )
                }
            Slider(
                progress,
                { drag = it },
                onValueChangeFinished = {
                    drag?.let { c.seek((it * length).toLong()) }
                    drag = null
                },
                modifier = Modifier.fillMaxWidth().height(40.dp),
                colors =
                    if (peaks.isEmpty())
                        SliderDefaults.colors(activeTrackColor = accent, thumbColor = TextPrimary)
                    else
                        SliderDefaults.colors(
                            activeTrackColor = Color.Transparent,
                            inactiveTrackColor = Color.Transparent,
                            thumbColor = Color.Transparent,
                            activeTickColor = Color.Transparent,
                            inactiveTickColor = Color.Transparent,
                        ),
            )
        }
        Text(duration(length), fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun PlayerFooter(
    c: PlayerController,
    collapse: () -> Unit,
    queue: () -> Unit,
    more: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().height(54.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Control(Res.drawable.ic_more_horiz, "More", onClick = more)
        Control(Res.drawable.ic_queue_music, "Queue", onClick = queue)
        Control(
            Res.drawable.ic_shuffle,
            "Shuffle",
            selected = c.shuffle,
            onClick = c::toggleShuffle,
        )
        Control(Res.drawable.ic_keyboard_arrow_down, "Collapse now playing", onClick = collapse)
        Control(
            if (c.repeatMode == 2) Res.drawable.ic_repeat_one else Res.drawable.ic_repeat,
            "Repeat",
            selected = c.repeatMode != 0,
            onClick = c::cycleRepeat,
        )
        Control(Res.drawable.ic_cast, "Casting unavailable", enabled = false) {}
    }
}
