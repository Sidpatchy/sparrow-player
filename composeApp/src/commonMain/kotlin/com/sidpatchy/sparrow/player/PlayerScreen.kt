package com.sidpatchy.sparrow.player

import androidx.compose.animation.*
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.extensions.*
import com.sidpatchy.sparrow.opensubsonic.*
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.time.Clock
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.Font
import org.jetbrains.compose.resources.decodeToImageBitmap
import org.jetbrains.compose.resources.painterResource

internal class ArtworkCache {
    private val images = linkedMapOf<Pair<String, Int>, ImageBitmap>()
    private val requests = Semaphore(4)
    private val pending = Array(32) { Mutex() }
    private var pixels = 0L

    operator fun get(key: Pair<String, Int>): ImageBitmap? {
        val stored = if (key in images) key else images.keys
            .filter { it.first == key.first && it.second >= key.second }
            .minByOrNull { it.second } ?: return null
        return images.remove(stored)?.also { images[stored] = it }
    }
    fun fallback(id: String?) = images.entries.asSequence()
        .filter { it.key.first == id }.maxByOrNull { it.key.second }?.value

    suspend fun load(key: Pair<String, Int>, fetch: suspend () -> ImageBitmap?): ImageBitmap? =
        pending[key.hashCode().mod(pending.size)].withLock {
            this[key] ?: requests.withPermit {
                this[key] ?: fetch()?.also { this[key] = it }
            }
        }

    operator fun set(key: Pair<String, Int>, bitmap: ImageBitmap) {
        val area = bitmap.width.toLong() * bitmap.height
        // 32 MiB of decoded RGBA artwork. Large Now Playing covers count at their actual size.
        val budget = 8L * 1024 * 1024
        if (area > budget) return
        images.remove(key)?.let { pixels -= it.width.toLong() * it.height }
        val iterator = images.iterator()
        while (iterator.hasNext() && (pixels + area > budget || images.size >= 100)) {
            val old = iterator.next().value
            iterator.remove()
            pixels -= old.width.toLong() * old.height
        }
        images[key] = bitmap
        pixels += area
    }
}

internal val LocalArtCache = staticCompositionLocalOf { ArtworkCache() }

internal val LocalThemes = staticCompositionLocalOf { mutableMapOf<String, ArtworkTheme>() }
private val LocalOfflineMusic = staticCompositionLocalOf<OfflineMusic?> { null }
private val LocalOffline = staticCompositionLocalOf { false }

internal expect fun reducedMotion(): Boolean
internal expect val supportsNowPlayingLayouts: Boolean
internal val LocalMobilePlayer = staticCompositionLocalOf { false }
internal val LocalIosPlayer = staticCompositionLocalOf { false }
internal data class DockAppearance(val opacity: Float, val interactive: Boolean, val showCover: Boolean)
@Composable
internal fun Transition<Boolean>.dockAppearance(dragPixels: Float, movingCover: Boolean,
    sharedTransitionActive: Boolean, reduceMotion: Boolean): DockAppearance {
    val drag = (dragPixels / with(LocalDensity.current) { 100.dp.toPx() }).coerceIn(0f, 1f)
    val opacity by animateFloat(
        transitionSpec = { tween(if (reduceMotion) 0 else 160) }, label = "Dock reveal",
    ) { if (it) 1f else 0f }
    val settled = targetState && currentState && !isRunning && !sharedTransitionActive
    return DockAppearance(if (targetState) maxOf(drag, opacity) else drag, settled, !movingCover || settled)
}
internal val LocalIosDock = staticCompositionLocalOf<(@Composable (Modifier, DockAppearance) -> Unit)?> { null }
// This clearance belongs inside each browse scroll surface, where it cannot clip the viewport.
internal val LocalBrowseDockInset = compositionLocalOf { 0.dp }

@Composable
internal fun browseContentPadding(padding: Dp = 0.dp): PaddingValues =
    PaddingValues(start = padding, top = padding, end = padding, bottom = padding + LocalBrowseDockInset.current)

// The native tab bar draws its glass platter inside its frame, leaving
// space below it. Allow 62 points for the platter and 22 for that margin.
internal val iosTabHeight = 84.dp
internal val iosMiniHeight = 52.dp
internal val iosDockSpacing = 6.dp
internal val iosDockInset = 22.dp
internal val iosMiniInset = 8.dp
internal val iosMiniAlbumWidth = 44.dp
internal val iosMiniCoverSize = 36.dp

@Composable
internal fun artwork(client: OpenSubsonicClient, id: String?, size: Int): ImageBitmap? {
    val cache = LocalArtCache.current
    val music = LocalOfflineMusic.current
    val offline = LocalOffline.current
    return key(client, id, size, offline, cache) {
        val bitmap by
            produceState(id?.let { cache[it to size] }) {
                if (id != null && value == null)
                    try {
                        value = cache.load(id to size) {
                            val bytes = if (offline) music?.artwork(id)
                            else music?.browsingArtwork(client, id, size) ?: client.coverArt(id, size)
                            bytes?.let { withContext(Dispatchers.Default) { it.decodeToImageBitmap() } }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {}
            }
        bitmap
    }
}

private val ArtworkSizes = intArrayOf(64, 128, 192, 320, 480, 640, 960, 1280, 2048)

@Composable
internal fun Art(
    client: OpenSubsonicClient,
    id: String?,
    modifier: Modifier,
    person: Boolean = false,
    contentScale: ContentScale = ContentScale.Crop,
    description: String? = null,
) {
    val cache = LocalArtCache.current
    var measured by remember { mutableIntStateOf(0) }
    val requested = measured
    val variant = ArtworkSizes
        .firstOrNull { it >= requested } ?: 2048
    val bitmap = artwork(client, id.takeIf { requested > 0 }, variant) ?: cache.fallback(id)
    Box(
        modifier.onSizeChanged { measured = maxOf(it.width, it.height) },
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null)
            Image(bitmap, description, Modifier.matchParentSize(), contentScale = contentScale)
        else {
            Box(Modifier.matchParentSize().background(Color.White.copy(alpha = .10f)))
            Icon(
                painterResource(if (person) Res.drawable.ic_person else Res.drawable.ic_album),
                null,
                Modifier.size(42.dp),
                tint = Muted.copy(alpha = .48f),
            )
        }
    }
}

@Composable
private fun DetailArtwork(
    client: OpenSubsonicClient, id: String?, title: String, person: Boolean = false,
) {
    var open by remember(id) { mutableStateOf(false) }
    val label = if (person) "Artist portrait" else "Album cover"
    val preview = if (id == null) Modifier else Modifier
        .clickable(role = Role.Button) { open = true }
        .semantics { contentDescription = "View ${label.lowercase()}" }
    Art(
        client, id,
        Modifier.size(142.dp).clip(if (person) CircleShape else RoundedCornerShape(6.dp)).then(preview),
        person = person,
    )
    if (!open || id == null) return
    ContextSheet(title, dismiss = { open = false }, centered = true) {
        BoxWithConstraints(
            Modifier.fillMaxWidth().padding(12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Art(client, id, Modifier.size(minOf(maxWidth, maxHeight)), person, ContentScale.Fit, label)
        }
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
    hitSize: Dp = 48.dp,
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
    LaunchedEffect(
        connection,
        controller.restoring,
        sheetOpen,
        controller.error,
    ) {
        if (
            connection != null &&
                !controller.restoring &&
                !sheetOpen &&
                !controller.dialogOpen &&
                controller.error == null
        )
            playerFocus.requestFocus()
    }
    SideEffect { controller.shortcutBlocked = sheetOpen || controller.error != null }
    BrowserPlaybackShortcut(controller)
    LaunchedEffect(connection, current == null, controller.restoring) {
        if (!controller.restoring && (connection == null || current == null)) expanded = false
    }
    val cache = remember(connection, controller.music.artworkGeneration) { ArtworkCache() }
    val themes = remember(connection, controller.music.artworkGeneration) { linkedMapOf<String, ArtworkTheme>() }
    val reduceMotion = reducedMotion()
    val moveCover = controller.music.preferences.coverMotion && !reduceMotion
    CompositionLocalProvider(
        LocalArtCache provides cache,
        LocalThemes provides themes,
        LocalOfflineMusic provides controller.music,
        LocalOffline provides controller.offline,
        LocalRomanizedArtists provides controller.music.preferences.romanizedArtists,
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
                    val nativeDock = LocalIosDock.current
                    val drawBehindDock = nativeDock != null && connection != null && !controller.restoring
                    PlayerViewport(
                        if (!expanded && detailCover != null) detailTheme else theme,
                        controller.music.preferences.backgroundSaturation,
                        drawBehindDock,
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
                    ) { homeIndicatorInset ->
                        val aboveHomeIndicator = Modifier.padding(bottom = homeIndicatorInset)
                        val dockBottomPadding = homeIndicatorInset * .55f
                        val dockPosition = Modifier.padding(bottom = dockBottomPadding)
                        if (controller.restoring) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    CircularProgressIndicator(Modifier.size(30.dp))
                                    Text("Connecting to your server…", color = Muted)
                                }
                            }
                        } else if (connection == null && controller.connectionUnavailable) {
                            Column(
                                Modifier.fillMaxSize().padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                            ) {
                                Text("Can't reach your server", fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
                                Text("Your session may still be valid. Try connecting again.", color = Muted)
                                FlatButton("Retry connection", controller::restoreLastSession, primary = true)
                                TextButton(controller::signInManually) { Text("Sign in manually") }
                            }
                        } else if (connection == null) Login(controller, initialServer)
                        else {
                            SharedTransitionLayout(Modifier.fillMaxSize()) {
                                val displacement = remember { mutableFloatStateOf(0f) }
                                val browse = updateTransition(!expanded || current == null, label = "Browse")
                                browse.AnimatedVisibility(
                                    visible = { it },
                                    enter = fadeIn(tween(300)),
                                    exit = fadeOut(tween(250)),
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                    val visibility = this
                                    val dockInset = if (nativeDock == null) 0.dp else
                                        dockBottomPadding + iosTabHeight +
                                            (if (current == null) 0.dp else iosMiniHeight + iosDockSpacing)
                                    Box(
                                        Modifier.fillMaxSize()
                                            .then(
                                                if (expanded || sheetOpen)
                                                    Modifier.clearAndSetSemantics {}
                                                else Modifier
                                            )
                                    ) {
                                        val pageKey =
                                            controller.activeTab + ":" + controller.page +
                                                ":" +
                                                (controller.selectedAlbum?.id
                                                    ?: controller.selectedPlaylist?.id
                                                    ?: controller.selectedArtist?.id
                                                    ?: "")
                                        Column(Modifier.fillMaxSize()) {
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
                                                        CompositionLocalProvider(LocalBrowseDockInset provides dockInset) {
                                                            BrowseContent(controller, connection)
                                                        }
                                                    }
                                                }
                                            }
                                            if (nativeDock == null) {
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
                                                    ) { expanded = true }
                                                BottomNavigation(controller)
                                            }
                                        }
                                        // Keep a measured Compose endpoint for the native thumbnail, even
                                        // while the UIKit dock is covering it. The native album button has
                                        // the same fixed inset, width and centered cover.
                                        if (nativeDock != null && current != null && moveCover) {
                                            Art(
                                                connection,
                                                current.coverArt,
                                                Modifier.align(Alignment.BottomStart)
                                                    .then(dockPosition)
                                                    .then(iosMiniCoverEndpoint(visibility, expanded)),
                                            )
                                        }
                                        // Keep the strip below the dock visible without starting item taps.
                                        if (dockBottomPadding > 0.dp) {
                                            Spacer(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                                                .height(dockBottomPadding).pointerInput(Unit) {
                                                    awaitPointerEventScope { while (true) awaitPointerEvent() }
                                                })
                                        }
                                    }
                                }
                                AnimatedVisibility(
                                    visible = expanded && current != null,
                                    enter = fadeIn(tween(300)),
                                    exit = fadeOut(tween(if (reduceMotion) 0 else if (LocalIosPlayer.current) 180 else 250)),
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                    val visibility = this
                                    val ios = LocalIosPlayer.current
                                    DisposableEffect(Unit) { onDispose { displacement.floatValue = 0f } }
                                    LaunchedEffect(expanded) {
                                        if (expanded && displacement.floatValue != 0f) {
                                            animate(displacement.floatValue, 0f, animationSpec = tween(180)) { value, _ ->
                                                displacement.floatValue = value
                                            }
                                        }
                                    }
                                    Box(
                                        Modifier.fillMaxSize()
                                            .then(aboveHomeIndicator)
                                            .then(if (ios && !reduceMotion) playerDismissMotion(displacement) else Modifier)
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
                                                displacement,
                                            ) {
                                                expanded = false
                                            }
                                    }
                                }
                                if (nativeDock != null && !sheetOpen && !controller.dialogOpen && controller.error == null) {
                                    val appearance = browse.dockAppearance(displacement.floatValue, moveCover, isTransitionActive, reduceMotion)
                                    if (appearance.opacity > 0f)
                                        nativeDock(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                                            .then(dockPosition),
                                            appearance)
                                }
                            }
                        }
                        controller.error
                            ?.takeIf { connection != null || controller.nativeClient }
                            ?.let {
                                SparrowAlertDialog(
                                    onDismissRequest = controller::clearError,
                                    title = { Text("Sparrow") },
                                    text = { Text(it) },
                                    confirmButton = {
                                        TextButton(controller::clearError) { Text("OK") }
                                    },
                                )
                            }
                        Box(aboveHomeIndicator) {
                            controller.metadataTarget?.let { target ->
                                controller.client?.let { client ->
                                    MetadataEditorSheet(controller, client, target)
                                }
                            }
                            if (sheetOpen) TextEntryModal { ContextSheetOverlay(sheets) }
                            if (!sheetOpen) StatusTooltipOverlay(statusTooltips)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun SharedTransitionScope.iosMiniCoverEndpoint(
    visibility: AnimatedVisibilityScope,
    expanded: Boolean,
): Modifier =
    Modifier.padding(
        start = iosDockInset + iosMiniInset + (iosMiniAlbumWidth - iosMiniCoverSize) / 2,
        bottom = iosTabHeight + iosDockSpacing + (iosMiniHeight - iosMiniCoverSize) / 2,
    )
        .sharedElement(rememberSharedContentState("playing-cover"), visibility)
        .size(iosMiniCoverSize)
        .clip(RoundedCornerShape(5.dp))
        .drawWithContent {
            if (expanded || isTransitionActive ||
                visibility.transition.currentState != visibility.transition.targetState)
                drawContent()
        }

@Composable
private fun PlayerViewport(
    theme: ArtworkTheme,
    saturation: Int,
    drawBehindDock: Boolean,
    controls: Modifier,
    content: @Composable BoxScope.(homeIndicatorInset: Dp) -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        ArtworkBackdrop(theme, saturation)
        val safe = WindowInsets.safeDrawing
        val insets = when {
            drawBehindDock -> Modifier
                .windowInsetsPadding(safe.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
                .imePadding()
            LocalIosPlayer.current -> Modifier.safeDrawingPadding().imePadding()
            else -> Modifier
        }
        val homeIndicatorInset = if (drawBehindDock)
            safe.exclude(WindowInsets.ime).asPaddingValues().calculateBottomPadding() else 0.dp
        Box(insets.then(controls)) { content(homeIndicatorInset) }
    }
}

@Composable
private fun BrowsePageCrossfade(
    pageKey: String,
    reduceMotion: Boolean,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    if (reduceMotion) {
        Box(modifier) { key(pageKey) { content() } }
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
                else c.selectedAlbum?.name ?: c.selectedPlaylist?.name ?: c.selectedArtist?.displayName ?: settingsTitle(c.page)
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

@OptIn(ExperimentalMaterial3Api::class)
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
    val showLabels = c.music.preferences.tabLabels
    if (LocalMobilePlayer.current) {
        CompositionLocalProvider(LocalRippleConfiguration provides RippleConfiguration()) {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface,
                // MobileScreen already insets the whole player above Android's system navigation.
                windowInsets = WindowInsets(0, 0, 0, 0),
            ) {
                tabs.forEach { (name, icon) ->
                    NavigationBarItem(
                        selected = c.activeTab == name,
                        onClick = { c.navigate(name) },
                        enabled = !c.blockingBusy,
                        icon = { Icon(painterResource(icon), if (showLabels) null else name) },
                        label = if (showLabels) {
                            { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        } else null,
                        colors = NavigationBarItemDefaults.colors(
                            indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = .24f),
                        ),
                    )
                }
            }
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stackLabels = showLabels && maxWidth < 640.dp
        Row(
            Modifier.fillMaxWidth().background(Color(0xFF1B1B1B).copy(alpha = .76f)).height(50.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEach { (name, icon) ->
                val selected = c.activeTab == name
                Box(
                    Modifier.weight(1f).fillMaxHeight().clickable(enabled = !c.blockingBusy, role = Role.Button) { c.navigate(name) },
                    contentAlignment = Alignment.Center,
                ) {
                    val tint =
                        if (selected) TextPrimary else TextPrimary.copy(alpha = .40f)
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
private fun BrowseContent(c: PlayerController, client: OpenSubsonicClient) {
    if (c.selectedArtist == null && c.activeTab == "Settings" && (c.page in playerSettingsPages ||
            c.page in serverSettingsPages || c.page == "Import from Plex" || c.page in chartPages)) {
        SettingsLayout(c) { BrowsePage(c, client) }
    } else BrowsePage(c, client)
}

@Composable
private fun BrowsePage(c: PlayerController, client: OpenSubsonicClient) {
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
            LazyColumn(state = remember { LazyListState() }, contentPadding = browseContentPadding()) {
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
        c.page in playerSettingsPages -> Settings(c)
        c.page in serverSettingsPages -> Management(c)
        c.page in listOf("Artist Genres", "Album Genres") ->
            LazyColumn(state = remember { LazyListState() }, contentPadding = browseContentPadding()) {
                items(c.genres) { genre ->
                    Entry(genre.value, "${genre.songCount} tracks", { c.openGenre(genre) })
                }
            }
        c.page in listOf("Tracks", "Favourites") || c.page.startsWith("Genre:") -> TrackList(c, client, c.tracks)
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
    var radioOpen by remember { mutableStateOf(false) }
    if (radioOpen) RadioSheet(c, client, null) { radioOpen = false }
    LazyColumn(Modifier.fillMaxSize(), state = remember { LazyListState() }, contentPadding = browseContentPadding()) {
        if ("sparrowSonicDiscovery" in c.capabilities && !c.offline) {
            item {
                Entry("Radio", "Build a station and preview the next tracks", { radioOpen = true })
            }
        }
        item { Section("MIXES FOR YOU") }
        item {
            if (c.mixes.isEmpty())
                Text("Play music to discover mixes.", Modifier.padding(15.dp), color = Muted)
            else
                LazyRow(
                    state = remember { LazyListState() },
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
                                    "${album.displayArtist} Mix",
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.align(Alignment.BottomStart).padding(12.dp),
                                )
                            }
                            Text(
                                "${album.displayArtist}, ${album.name}",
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
                        (if (LocalRomanizedArtists.current) play.sparrowRomanizedArtist else null)
                            ?: play.artist ?: track?.displayArtist.orEmpty(),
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
                state = remember { LazyListState() },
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
    LaunchedEffect(c, c.client, c.offline) { c.refreshLibraryCounts() }
    val o = c.overview
    LazyColumn(Modifier.fillMaxSize(), state = remember { LazyListState() }, contentPadding = browseContentPadding()) {
        item { Entry("Artists", o?.let { "${it.artists} artists" }, { c.navigate("Artists") }) }
        item { Entry("Albums", o?.let { "${it.albums} albums" }, { c.navigate("Albums") }) }
        if (!c.offline) {
            item { Entry("Compilations", null, { c.navigate("Compilations") }) }
            item { Entry("Soundtracks", null, { c.navigate("Soundtracks") }) }
        }
        item { Entry("Tracks", o?.let { "${it.tracks} tracks" }, { c.navigate("Tracks") }) }
        item { Entry("Favourites", o?.favourites?.let { if (it == 1) "1 track" else "$it tracks" }, { c.navigate("Favourites") }) }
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
    val dockInset = LocalBrowseDockInset.current
    val romanized = LocalRomanizedArtists.current
    val artists =
        remember(c.artists, c.descending, romanized) {
            if (c.descending) c.artists.sortedByDescending { it.displayName(romanized).lowercase() }
            else c.artists.sortedBy { it.displayName(romanized).lowercase() }
        }
    val grid = remember { LazyGridState() }
    val sectionStarts = remember(artists, romanized) { artistSectionStarts(artists, romanized) }
    Column(Modifier.fillMaxSize()) {
        Toolbar(
            c,
            { c.playArtists(artists) },
            { c.playArtists(artists, true) },
            { c.playArtists(artists, enqueue = true) },
        )
        Row(Modifier.weight(1f).fillMaxWidth()) {
            LazyVerticalGrid(
                GridCells.Adaptive(96.dp),
                Modifier.weight(1f),
                state = grid,
                contentPadding = PaddingValues(start = 12.dp, end = 6.dp, top = 12.dp, bottom = dockInset + 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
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
                            artist.displayName,
                            Modifier.padding(top = 6.dp),
                            fontSize = 14.sp,
                            lineHeight = 17.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        artist.genre?.takeIf { it.isNotBlank() }?.let { genre ->
                            Text(genre, color = Muted, fontSize = 12.sp, lineHeight = 15.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            ArtistIndex(dockInset, sectionStarts) { grid.requestScrollToItem(it) }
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
                state = remember { LazyGridState() },
                contentPadding = browseContentPadding(15.dp),
                horizontalArrangement = Arrangement.spacedBy(15.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                items(items, key = { it.id }) { AlbumTile(c, client, it, Modifier.fillMaxWidth()) }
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
            album.displayArtist,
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
    var artistMenu by remember(artist.id) { mutableStateOf(false) }
    LazyVerticalGrid(
        if (large) GridCells.Adaptive(150.dp) else GridCells.Fixed(1),
        Modifier.fillMaxSize(),
        state = remember(large) { LazyGridState() },
        contentPadding = browseContentPadding(15.dp),
        horizontalArrangement = Arrangement.spacedBy(15.dp),
        verticalArrangement = Arrangement.spacedBy(15.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(15.dp),
            ) {
                DetailArtwork(client, artist.coverArt, artist.displayName, person = true)
                Column(
                    Modifier.weight(1f).heightIn(min = 142.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            artist.displayName,
                            fontSize = 24.sp,
                            lineHeight = 30.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            if (c.busy && albums.isEmpty()) "Loading releases…"
                            else "${albums.size} ${if (albums.size == 1) "release" else "releases"}",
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
                            Control(Res.drawable.ic_more_vert, "Artist actions") {
                                artistMenu = true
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
    if (artistMenu) {
        val target = MetadataTarget("artist", artist.id, artist.displayName, coverArt = artist.coverArt)
        ContextSheet(artist.displayName, { artistMenu = false }) {
            MenuAction("Edit artist", Res.drawable.ic_settings, next = true) {
                artistMenu = false
                c.metadataTarget = target
            }
            MenuAction("Change portrait", Res.drawable.ic_person, next = true) {
                artistMenu = false
                c.metadataTarget = target.copy(page = MetadataPage.Artwork)
            }
            if (c.canFixMetadataMatch)
                MenuAction("Fix match", Res.drawable.ic_search, next = true) {
                    artistMenu = false
                    c.metadataTarget = target.copy(page = MetadataPage.Match)
                }
        }
    }
}

@Composable
private fun AlbumDetail(c: PlayerController, client: OpenSubsonicClient, album: Album) {
    var menuOpen by remember(album.id) { mutableStateOf(false) }
    LazyColumn(
        Modifier.fillMaxSize(),
        state = remember { LazyListState() },
        contentPadding = browseContentPadding(15.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(15.dp),
            ) {
                DetailArtwork(client, album.coverArt, album.name)
                Column(
                    Modifier.weight(1f).heightIn(min = 142.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text(
                            album.displayArtist,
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
                        RatingIndicator(album.ratingValue, c.music.preferences.ratingStyle)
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
                                c.play(album.song.shuffled(), shuffled = true)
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
                    c,
                    album,
                    track,
                    c.music.preferences.ratingStyle,
                    track.track.takeIf { it > 0 } ?: i + 1,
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
    val group = c.selectedGroup
    val hasTracks = album.song.isNotEmpty()
    ContextSheet(
        if (editions) "Album versions" else album.name,
        dismiss,
    ) {
        if (editions && group != null) {
            MenuAction("Back", Res.drawable.ic_arrow_back) { editions = false }
            group.edition.forEach { edition ->
                val current = edition.id == album.id
                MenuAction(
                    edition.version ?: edition.name,
                    Res.drawable.ic_album,
                    subtitle = if (current) "Current version" else null,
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
                c.play(album.song.shuffled(), shuffled = true)
            }
            MenuAction("Add to Queue", Res.drawable.ic_playlist_add, enabled = hasTracks) {
                dismiss()
                c.append(album.song)
            }
            album.artistId?.let { artistId ->
                MenuAction(
                    "Go to Artist",
                    Res.drawable.ic_person,
                    album.displayArtist,
                    enabled = !c.busy,
                ) {
                    dismiss()
                    c.openAlbumArtist(artistId)
                }
            }
            DownloadButton(c, "album:${album.id}", album.name, album.song, inMenu = true)
            if (c.canEditMetadata) {
                MenuAction("Edit album", Res.drawable.ic_settings, "Details, tracks and cover", next = true) {
                    dismiss()
                    c.metadataTarget = album.metadataTarget()
                }
                MenuAction("Change cover", Res.drawable.ic_album, next = true) {
                    dismiss()
                    c.metadataTarget = album.metadataTarget(MetadataPage.Artwork)
                }
                if (c.canFixMetadataMatch)
                    MenuAction("Fix match", Res.drawable.ic_search, next = true) {
                        dismiss()
                        c.metadataTarget = album.metadataTarget(MetadataPage.Match)
                    }
            }
            if (group != null) {
                HorizontalDivider(color = Color.White.copy(alpha = .13f))
                if (group.edition.size > 1)
                    MenuAction(
                        "Versions (${group.edition.size})",
                        Res.drawable.ic_album,
                        next = true,
                    ) {
                        editions = true
                    }
                val preferred = group.preferredEditionId == album.id
                MenuAction(
                    if (preferred) "Preferred version" else "Set as preferred",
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
        Toolbar(c, { c.play(tracks) }, { c.play(tracks.shuffled(), shuffled = true) }, { c.append(tracks) })
        LazyColumn(state = remember { LazyListState() }, contentPadding = browseContentPadding()) {
            if (c.page == "Favourites" && tracks.isEmpty())
                item { Text("Tracks rated four or five stars appear here.", Modifier.padding(15.dp), color = Muted) }
            items(tracks.size) { i -> TrackRow(c, client, tracks[i]) { c.play(tracks, i) } }
            if (!c.offline && c.page == "Tracks" && c.moreTracks) {
                item {
                    TextButton(c::loadMoreTracks, enabled = !c.busy, modifier = Modifier.fillMaxWidth()) {
                        Text("Load more tracks")
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackRow(
    c: PlayerController,
    client: OpenSubsonicClient,
    t: Track,
    showAvailability: Boolean = false,
    allowPlayNext: Boolean = true,
    onClick: () -> Unit,
) {
    val time = duration(t.duration * 1000L)
    val artistName = t.displayArtist
    val available = showAvailability && t.id in c.music.library.copies
    val saved = available && c.music.library.sets.any { set -> set.tracks.any { it.id == t.id } }
    val availability =
        if (!available) null else if (saved) "Saved offline" else "Temporarily cached"
    Row(
        Modifier.fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = listOfNotNull(t.title, artistName.takeIf { it.isNotBlank() }, time, availability)
                    .joinToString(", ")
            }
            .heightIn(min = 59.dp)
            .padding(horizontal = 15.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Art(client, t.coverArt, Modifier.size(46.dp).clip(RoundedCornerShape(3.dp)))
        Column(Modifier.weight(1f)) {
            Text(
                t.title,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (c.current?.id == t.id) LocalPalette.current.accent else TextPrimary,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    artistName,
                    Modifier.weight(1f, fill = false),
                    color = Muted,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(time, fontSize = 13.sp, color = Muted)
                RatingIndicator(t.ratingValue, c.music.preferences.ratingStyle)
            }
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
        if (allowPlayNext || c.canEditMetadata) TrackActionsButton(c, t, allowPlayNext = allowPlayNext)
    }
}

@Composable
private fun AlbumTrackRow(
    c: PlayerController,
    album: Album,
    track: Track,
    ratingStyle: RatingStyle,
    number: Int,
    current: Boolean,
    playing: Boolean,
    onClick: () -> Unit,
) {
    val time = duration(track.duration * 1000L)
    val sameArtist =
        if (!track.artistId.isNullOrBlank() && !album.artistId.isNullOrBlank()) track.artistId == album.artistId
        else track.artist == album.artist
    val guestArtist = track.displayArtist.takeIf { track.artist.isNotBlank() && !sameArtist }
    val subtitle = if (guestArtist != null) "$time · $guestArtist" else time
    Row(
        Modifier.fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                val status = if (current) (if (playing) "Playing" else "Paused") else null
                contentDescription = listOfNotNull("$number ${track.title}", status, subtitle).joinToString(", ")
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(time, fontSize = 13.sp, color = Muted)
                RatingIndicator(track.ratingValue, ratingStyle)
                guestArtist?.let {
                    Text(
                        "· $it",
                        Modifier.weight(1f, fill = false),
                        fontSize = 13.sp,
                        color = Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        TrackActionsButton(c, track, album)
    }
}

@Composable
private fun TrackActionsButton(
    c: PlayerController, track: Track, album: Album? = null, allowPlayNext: Boolean = true,
) {
    var open by remember(track.id) { mutableStateOf(false) }
    Control(Res.drawable.ic_more_vert, "Track actions: ${track.title}", hitSize = 36.dp) { open = true }
    if (open) ContextSheet(track.title, { open = false }) {
        if (allowPlayNext) {
            MenuAction("Play next", Res.drawable.ic_playlist_add) {
                open = false
                c.playNext(track)
            }
        }
        if (c.canEditMetadata) TrackMetadataActions(c, track, album) { open = false }
    }
}

@Composable
internal fun TrackMetadataActions(c: PlayerController, track: Track, album: Album? = null, dismiss: () -> Unit) {
    MenuAction("Edit details", Res.drawable.ic_settings, next = true) {
        dismiss()
        c.metadataTarget = album?.metadataTarget(MetadataPage.Tracks, track.id) ?: track.metadataTarget()
    }
    if (c.canFixMetadataMatch)
        MenuAction("Fix match", Res.drawable.ic_search, next = true) {
            dismiss()
            c.metadataTarget = track.metadataTarget(MetadataPage.Match)
        }
    track.albumId?.let { id ->
        MenuAction("Change album cover", Res.drawable.ic_album, next = true) {
            dismiss()
            c.metadataTarget = album?.metadataTarget(MetadataPage.Artwork) ?:
                MetadataTarget("edition", id, track.album.ifBlank { "Album" }, track.artist, track.coverArt, MetadataPage.Artwork)
        }
    }
}

@Composable
private fun Search(c: PlayerController, client: OpenSubsonicClient) {
    var query by c::searchQuery
    val focus = remember { TextEntryFocus() }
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
            SparrowTextField(
                "search",
                query,
                { query = it },
                "Search music",
                Modifier.weight(1f),
                kind = TextEntryKind.Search,
                placeholder = "Search...",
                focus = focus,
                onFocusChange = { c.searchFocused = it },
                onSubmit = { if (query.isNotBlank()) c.search(query) },
            )
            if (query.isNotBlank())
                Control(Res.drawable.ic_close, "Clear search", iconSize = 15.dp, hitSize = 32.dp) {
                    query = ""
                    focus.requestFocus()
                }
        }
        LaunchedEffect(query) {
            if (query.isNotBlank()) delay(300)
            while (c.blockingBusy) delay(40)
            c.search(query)
        }
        if (query.isBlank()) {
            ListeningChartMenu(c, client)
            return@Column
        }
        LazyColumn(state = remember(query) { LazyListState() }, contentPadding = browseContentPadding()) {
            if (c.searchResult.artist.isNotEmpty()) {
                item { Section("ARTISTS") }
                items(c.searchResult.artist) {
                    Entry(it.displayName, null, { c.openArtist(it) }, Res.drawable.ic_person)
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
                            Text(album.displayArtist, color = Muted, fontSize = 13.sp)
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
    Box(
        Modifier.fillMaxSize().padding(bottom = LocalBrowseDockInset.current).padding(20.dp),
        contentAlignment = Alignment.Center,
    ) {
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

internal fun duration(ms: Long): String {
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
                        coverMotion.size(57.dp)
                            .clickable(enabled = t.albumId != null, role = Role.Button) {
                                if (c.expanded) c.openPlayingAlbum(t) else c.openTrackAlbum(t)
                            }
                            .semantics { contentDescription = "Open ${t.album}" },
                    )
                    Column(
                        Modifier.weight(1f)
                            .fillMaxHeight()
                            .clickable(role = Role.Button, onClick = expand)
                            .padding(end = 15.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            t.displayArtist,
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
    displacement: MutableFloatState,
    collapse: () -> Unit,
) {
    val preferred = if (supportsNowPlayingLayouts) c.music.preferences.nowPlayingLayout else NowPlayingLayout.Artwork
    var queueVisible by remember(preferred) { mutableStateOf(preferred != NowPlayingLayout.Artwork) }
    var menuOpen by remember { mutableStateOf(false) }
    var lyricsVisible by remember { mutableStateOf(false) }
    val inlineWaveform = c.cachedWaveform(track)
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
        val largeWithQueue = preferred == NowPlayingLayout.ArtworkAndQueue
        // The horizontal player needs room for both its artwork and its transport controls.
        val queueFitsBeside = landscape && when {
            largeWithQueue -> width >= 1000.dp && height >= 360.dp
            else -> width >= 700.dp && height >= 600.dp
        }
        val showQueueAlongside = queueVisible && (largeWithQueue || !lyricsVisible)
        val stackedQueue = showQueueAlongside && largeWithQueue && !queueFitsBeside
        val scroll = remember { ScrollState(0) }
        val dismiss = if (LocalIosPlayer.current && !lyricsVisible) swipeDownToCollapse(scroll, displacement, collapse) else Modifier
        val scope = rememberCoroutineScope()
        val toggleQueue: () -> Unit = {
            if (lyricsVisible && !largeWithQueue) {
                lyricsVisible = false
                queueVisible = true
            } else if (stackedQueue) {
                scope.launch { scroll.animateScrollTo(if (scroll.canScrollForward) scroll.maxValue else 0) }
            } else {
                queueVisible = !queueVisible
            }
        }
        val panel: @Composable (Boolean, Boolean) -> Unit =
            { horizontal, compactCover ->
                PlayerPanel(c, client, track, waveform, coverMotion, horizontal, compactCover,
                    lyricsVisible, collapse, toggleQueue) {
                    menuOpen = true
                }
            }
        when {
            showQueueAlongside && queueFitsBeside -> {
                Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxHeight().then(dismiss)) {
                        panel(largeWithQueue, !largeWithQueue)
                    }
                    val queueWidth =
                        if (largeWithQueue) (width * .30f).coerceIn(290.dp, 440.dp) else width / 2
                    QueuePanel(
                        c, client, track, Modifier.width(queueWidth).fillMaxHeight().padding(start = 12.dp)
                    )
                }
            }
            showQueueAlongside && !largeWithQueue -> {
                Column(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().then(dismiss), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { MiniPlayer(c, client, coverMotion, toggleQueue) }
                        Control(Res.drawable.ic_more_horiz, "Track menu", onClick = { menuOpen = true })
                        Control(Res.drawable.ic_album, "Show large artwork", onClick = toggleQueue)
                        Control(Res.drawable.ic_keyboard_arrow_down, "Collapse now playing", onClick = collapse)
                    }
                    QueuePanel(c, client, track, Modifier.fillMaxWidth().weight(1f))
                }
            }
            else -> {
                // On phones keep swipe-up access to the queue. The artwork-only view
                // starts with a full viewport; the combined view leaves the queue in sight.
                val panelHeight = when {
                    lyricsVisible -> height
                    stackedQueue -> (height - 140.dp).coerceAtLeast(if (landscape) 180.dp else 420.dp)
                    landscape -> height
                    else -> height.coerceAtLeast(440.dp)
                }
                Column(Modifier.fillMaxSize().then(dismiss).verticalScroll(scroll, enabled = !lyricsVisible)) {
                    Box(Modifier.fillMaxWidth().height(panelHeight)) { panel(landscape, false) }
                    QueuePanel(
                        c, client, track, Modifier.fillMaxWidth().height(height),
                        scrollTracks = !scroll.canScrollForward,
                    )
                }
            }
        }
        if (menuOpen) PlayingTrackMenu(c, client, track, { menuOpen = false }, lyricsVisible, {
            lyricsVisible = !lyricsVisible
            if (lyricsVisible) scope.launch { scroll.scrollTo(0) }
        }) {
            if (!largeWithQueue) lyricsVisible = false
            if (stackedQueue) scope.launch { scroll.animateScrollTo(scroll.maxValue) }
            else queueVisible = true
        }
    }
}

@Composable
internal fun AnimatedVisibilityScope.playerDismissMotion(displacement: MutableFloatState): Modifier {
    val exitFraction = transition.animateFloat(
        transitionSpec = { tween(220) },
        label = "Player dismissal",
    ) { if (it == EnterExitState.PostExit) 1f else 0f }
    return Modifier.graphicsLayer {
        val start = displacement.floatValue.coerceIn(0f, size.height)
        translationY = start + (size.height - start) * exitFraction.value
    }
}

@Composable
internal fun swipeDownToCollapse(
    scroll: ScrollState,
    displacement: MutableFloatState,
    collapse: () -> Unit,
): Modifier {
    val onCollapse by rememberUpdatedState(collapse)
    val scope = rememberCoroutineScope()
    return Modifier.pointerInput(scroll, displacement) {
        var settling: Job? = null
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (scroll.canScrollBackward) return@awaitEachGesture
            var dragging = false
            var committed = false
            var delta = Offset.Zero
            var start = 0f
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.singleOrNull() ?: break
                    if (change.id != down.id || change.isConsumed) break
                    // Incremental movement remains stable even as the parent
                    // translates under the finger.
                    delta += change.position - change.previousPosition
                    if (!change.pressed) {
                        if (dragging) {
                            change.consume()
                            if (delta.y >= 64.dp.toPx()) {
                                committed = true
                                onCollapse()
                            }
                        }
                        break
                    }
                    if (!dragging) {
                        if (delta.getDistance() <= viewConfiguration.touchSlop) continue
                        // Leave horizontal scrubs and upward drags to the slider and queue.
                        if (delta.y <= abs(delta.x)) break
                        settling?.cancel()
                        start = displacement.floatValue
                        dragging = true
                    }
                    change.consume()
                    displacement.floatValue = (start + delta.y * .65f).coerceAtLeast(0f)
                }
            } finally {
                // A committed swipe hands its current displacement to the
                // exit transition. Only an abandoned drag returns to rest.
                if (dragging && !committed) {
                    settling = scope.launch {
                        animate(displacement.floatValue, 0f, animationSpec = tween(180)) { value, _ ->
                            displacement.floatValue = value
                        }
                    }
                }
            }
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
    lyricsVisible: Boolean,
    collapse: () -> Unit,
    queue: () -> Unit,
    menu: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = maxWidth
        val height = maxHeight
        val iosPortrait = LocalIosPlayer.current && !landscape && !sideBySide
        val poster =
            when {
                sideBySide -> minOf(height / 2.5f, width - 30.dp)
                landscape && height <= 100.dp -> height
                landscape -> minOf(width - 250.dp, width * .60f, height - 60.dp).coerceAtLeast(40.dp)
                iosPortrait -> minOf(width - 32.dp, height - 330.dp, 560.dp).coerceAtLeast(1.dp)
                width < 300.dp -> width
                else -> minOf(width - 32.dp, (height - 330.dp).coerceAtLeast(110.dp))
            }
        val posterContent: @Composable () -> Unit = {
            if (lyricsVisible)
                NowPlayingLyrics(c, client, track.id, Modifier.width(poster).fillMaxHeight())
            else Art(
                client,
                track.coverArt,
                coverMotion
                    .size(poster)
                    .shadow(14.dp, RoundedCornerShape(8.dp))
                    .clip(RoundedCornerShape(8.dp)),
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
                        track.displayArtist,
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
                            track.displayArtist,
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
                if (lyricsVisible) {
                    if (iosPortrait)
                        Box(Modifier.size(28.dp, 4.dp).background(Muted.copy(alpha = .48f), CircleShape))
                    NowPlayingLyrics(c, client, track.id,
                        Modifier.weight(1f).widthIn(max = 560.dp).fillMaxWidth().padding(vertical = 6.dp))
                } else if (iosPortrait) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(28.dp, 4.dp).background(Muted.copy(alpha = .48f), CircleShape))
                        Spacer(Modifier.height(12.dp))
                        posterContent()
                    }
                } else {
                    Spacer(Modifier.height(if (width < 300.dp) 0.dp else 10.dp))
                    posterContent()
                }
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
                PlayerFooter(c, collapse, queue, menu, sideBySide && c.music.preferences.ratingStyle != RatingStyle.Thumbs)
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
        c.radioIssue?.let { message ->
            MenuAction("Retry radio", Res.drawable.ic_play_arrow, message) { c.retryRadio() }
        }
        c.queueSyncMessage?.let { Text(it, Modifier.padding(horizontal = 15.dp), color = Muted) }
        if (tab == 1 && c.offlineQueueMs > 0) {
            Text("${offlineTime(c.offlineQueueMs)} ready offline",
                Modifier.padding(horizontal = 15.dp, vertical = 4.dp), color = Muted, fontSize = 13.sp)
        }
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
        val continuationLabel = when (c.continuationKind) {
            QueueEndAction.Radio -> "Radio based on this queue"
            QueueEndAction.Shuffle -> "Library shuffle"
            else -> null
        }
        if (tab == 2 && related == null) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(24.dp))
            }
        } else if ((tab != 2 && indices.isEmpty()) || (tab == 2 && suggestions.isEmpty())) {
            Box(Modifier.fillMaxWidth().weight(1f).padding(15.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        when (tab) {
                            0 -> "Earlier tracks in the play queue will show up here."
                            1 -> when (c.loadingContinuation) {
                                QueueEndAction.Radio -> "Starting radio…"
                                QueueEndAction.Shuffle -> "Shuffling your library…"
                                else -> c.queueEndMessage ?: if (c.queueFinished) "Queue finished"
                                    else "This is the last track in the queue."
                            }
                            else -> if (related?.isFailure == true) "Related tracks are unavailable."
                                else "No related tracks found."
                        },
                        color = Muted,
                        textAlign = TextAlign.Center,
                        fontSize = 15.sp,
                    )
                    if (tab == 1 && c.queueFinished && c.loadingContinuation == null &&
                        c.queueRadioAvailable && c.repeatMode == 0
                    ) {
                        TextButton(onClick = { c.startRadioAfterQueue() }) { Text("Start radio") }
                    }
                }
            }
        } else
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f),
                state = remember(tab) { LazyListState() },
                userScrollEnabled = scrollTracks,
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                if (tab == 2)
                    items(suggestions) { song ->
                        TrackRow(c, client, song, showAvailability = true) {
                            c.play(suggestions, suggestions.indexOf(song))
                        }
                    }
                else {
                    val start = c.continuationStart
                    if (tab == 1 && start != null && c.index >= start && continuationLabel != null) {
                        item { Section(continuationLabel) }
                    }
                    items(indices, key = { it }) { i ->
                        if (i == start && continuationLabel != null) Section(continuationLabel)
                        TrackRow(c, client, c.queue[i], showAvailability = true, allowPlayNext = false) {
                            c.jumpToQueue(i)
                        }
                    }
                }
            }
        if (tab == 1 && (!c.radioActive || c.continuationStart != null)) {
            HorizontalDivider(color = Color.White.copy(alpha = .13f))
            Choice(
                "After this queue",
                c.queueEndAction.label,
                QueueEndAction.entries.map { it.label },
                detail = when {
                    c.repeatMode != 0 -> "Repeat is on"
                    c.queueEndAction == QueueEndAction.Radio && !c.queueRadioAvailable -> "Radio unavailable"
                    else -> "This queue only"
                },
            ) { c.setQueueEndAction(QueueEndAction.entries[it]) }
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
                    when {
                        LocalMobilePlayer.current -> "System audio"
                        c.nativeClient -> "FFmpeg decoder · Java Sound"
                        else -> "Browser audio"
                    },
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
                track.displayArtist,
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
            if (c.music.preferences.ratingStyle == RatingStyle.Stars)
                TrackRatingControls(c, track, iconSize = 19.dp, hitSize = 22.dp)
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
        val thumbs = c.music.preferences.ratingStyle == RatingStyle.Thumbs
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (thumbs) 4.dp else 10.dp),
        ) {
            if (thumbs)
                ThumbButton(c, track, up = false)
            else if (sideBySide)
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
                hitSize = if (thumbs) 44.dp else 54.dp,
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
                hitSize = if (thumbs) 44.dp else 54.dp,
                onClick = c::next,
            )
            if (thumbs)
                ThumbButton(c, track, up = true)
            else if (sideBySide)
                Control(
                    if (c.repeatMode == 2) Res.drawable.ic_repeat_one else Res.drawable.ic_repeat,
                    "Repeat",
                    selected = c.repeatMode != 0,
                    iconSize = 28.dp,
                    onClick = c::cycleRepeat,
                )
        }
        if (showVolume && !LocalIosPlayer.current)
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
    val elapsedSeconds by
        remember(progress, length) {
            derivedStateOf { (progress.value * length).toLong() / 1000 }
        }
    var remaining by c::remainingTime
    val remainingSeconds by
        remember(progress, length) {
            derivedStateOf {
                (length - progress.value * length).toLong().coerceAtLeast(0) / 1000
            }
        }
    val scope = rememberCoroutineScope()
    var finishSeek by remember(t.id, c.index) { mutableStateOf<Job?>(null) }
    val accent = LocalPalette.current.accent
    val timeTextStyle = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
    val timeWidth = with(LocalDensity.current) { 13.sp.toDp() * .65f * duration(length).length } + 4.dp
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Text(
            duration(elapsedSeconds * 1000),
            Modifier.width(timeWidth),
            maxLines = 1,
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
            duration(if (remaining) remainingSeconds * 1000 else length),
            Modifier.width(timeWidth + 8.dp).clickable(
                role = Role.Button,
                onClickLabel = if (remaining) "Show total duration" else "Show time remaining",
            ) {
                remaining = !remaining
            },
            maxLines = 1,
            style = timeTextStyle,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun WaveformTrack(peaks: List<Float>, progress: State<Float>, accent: Color) {
    val ios = LocalIosPlayer.current
    val drawing =
        remember(peaks, accent, progress, ios) {
            Modifier.drawWithCache {
                val center = size.height / 2
                val waveformHalfHeight = 17.5.dp.toPx()
                val path = Path()
                // Match the amount of detail to the actual drawing width. Average neighboring
                // loudness samples when shrinking, without inventing detail on older servers.
                val count = minOf(peaks.size, (size.width / 3.dp.toPx()).toInt().coerceAtLeast(2))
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
                    drawPath(path, TextPrimary.copy(alpha = if (ios) .24f else .40f))
                    clipRect(right = x) {
                        drawPath(path, accent)
                    }
                    drawLine(
                        TextPrimary,
                        Offset(x, center - (if (ios) 3.dp else 18.dp).toPx()),
                        Offset(x, center + (if (ios) 3.dp else 18.dp).toPx()),
                        strokeWidth = 2.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                    if (!ios) drawCircle(TextPrimary, radius = 5.dp.toPx(), center = Offset(x, center))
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
        // Drop the inactive cast indicator before shrinking the five usable controls.
        val showCast = maxWidth >= 48.dp * 6
        val hit = minOf(maxWidth / (if (showCast) 6 else 5), 48.dp)
        val centerCollapse = maxWidth >= hit * (if (sideBySide) 5 else 7)
        Row(
            Modifier.fillMaxWidth().height(54.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val side = if (centerCollapse) Modifier.weight(1f) else Modifier
            Row(side, horizontalArrangement = Arrangement.Start) {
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
            Row(side, horizontalArrangement = Arrangement.End) {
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
                if (showCast) Control(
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
