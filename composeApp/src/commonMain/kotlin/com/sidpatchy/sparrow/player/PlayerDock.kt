package com.sidpatchy.sparrow.player

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import com.sidpatchy.sparrow.opensubsonic.Track
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource

internal enum class PlayerTab(val label: String, val icon: DrawableResource, val sfSymbol: String) {
    Home("Home", Res.drawable.ic_home, "house"),
    Library("Library", Res.drawable.ic_library_music, "music.note.list"),
    Search("Search", Res.drawable.ic_search, "magnifyingglass"),
    Downloads("Downloads", Res.drawable.ic_download, "arrow.down.circle"),
    Settings("Settings", Res.drawable.ic_settings, "gearshape"),
}

internal class DockDimensions(compact: Boolean) {
    val bottom = if (compact) 4.dp else 12.dp
    val spacing = if (compact) 4.dp else 6.dp
    val tabs = if (compact) 44.dp else 56.dp
    val player = if (compact) 44.dp else 64.dp
    val cover = if (compact) 34.dp else 44.dp
    val coverShape = RoundedCornerShape(if (compact) 7.dp else 10.dp)
    val coverHit = 44.dp
    val playerStart = if (compact) 7.dp else 14.dp
    val playerEnd = if (compact) 5.dp else 10.dp
    val titleStart = if (compact) 8.dp else 12.dp

    fun height(hasTrack: Boolean) = bottom + tabs + if (hasTrack) spacing + player else 0.dp

    fun width(modifier: Modifier) =
        modifier.widthIn(max = 704.dp).fillMaxWidth().padding(horizontal = 12.dp)

    val coverBottom: Dp get() = bottom + tabs + spacing + (player - cover) / 2
    val coverStart: Dp get() = playerStart + (coverHit - cover) / 2
}

@Composable
internal expect fun dockBackdrop(shape: RoundedCornerShape, opacity: Float): Modifier

@Composable
internal fun FloatingPlayerDock(
    c: PlayerController,
    client: OpenSubsonicClient,
    dimensions: DockDimensions,
    appearance: DockAppearance,
    reduceMotion: Boolean,
    modifier: Modifier,
    openTrackActions: () -> Unit,
) {
    Column(
        dimensions.width(modifier).padding(bottom = dimensions.bottom)
            .then(if (appearance.interactive) Modifier else Modifier.clearAndSetSemantics {}),
        verticalArrangement = Arrangement.spacedBy(dimensions.spacing),
    ) {
        c.current?.let { track -> DockMiniPlayer(c, client, track, dimensions, appearance, openTrackActions) }
        DockNavigation(c, dimensions.tabs, appearance, reduceMotion)
    }
}

@Composable
private fun dockSurface(height: Dp, appearance: DockAppearance): Modifier {
    val shape = RoundedCornerShape(height / 2)
    val opacity = appearance.opacity
    val accent = LocalPalette.current.accent
    val reflection = Brush.verticalGradient(
        0f to Color.White.copy(alpha = .13f * opacity),
        .24f to accent.copy(alpha = .055f * opacity),
        .72f to Color.Transparent,
        1f to Color.White.copy(alpha = .04f * opacity),
    )
    val rim = Brush.linearGradient(
        0f to Color.White.copy(alpha = .48f * opacity),
        .32f to Color.White.copy(alpha = .22f * opacity),
        .68f to Color.White.copy(alpha = .095f * opacity),
        1f to Color.White.copy(alpha = .30f * opacity),
    )
    return Modifier.fillMaxWidth().height(height)
        .shadow(9.dp * opacity, shape, clip = false)
        .then(dockBackdrop(shape, opacity))
        .clip(shape)
        .background(reflection)
        .border(1.dp, rim, shape)
}

@Composable
private fun DockMiniPlayer(
    c: PlayerController,
    client: OpenSubsonicClient,
    track: Track,
    dimensions: DockDimensions,
    appearance: DockAppearance,
    openTrackActions: () -> Unit,
) {
    val elapsed = rememberPlaybackPosition(c)
    val rightToLeft = LocalLayoutDirection.current == LayoutDirection.Rtl
    val accent = LocalPalette.current.accent
    val expand = { c.expanded = true }
    Box(dockSurface(dimensions.player, appearance)) {
        Canvas(Modifier.matchParentSize()) {
            val duration = track.duration * 1000L
            val progress = if (duration > 0) (elapsed.value / duration).toFloat().coerceIn(0f, 1f) else 0f
            if (progress > 0f) {
                val inset = 20.dp.toPx()
                val fill = (size.width - 2 * inset).coerceAtLeast(0f) * progress
                val left = if (rightToLeft) size.width - inset - fill else inset
                val top = size.height - 5.dp.toPx()
                drawRoundRect(accent.copy(alpha = .18f * appearance.opacity),
                    Offset(left, top - 1.dp.toPx()), Size(fill, 3.5.dp.toPx()), CornerRadius(2.dp.toPx()))
                drawRoundRect(accent.copy(alpha = .93f * appearance.opacity),
                    Offset(left, top), Size(fill, 1.5.dp.toPx()), CornerRadius(1.dp.toPx()))
            }
        }
        Row(
            Modifier.fillMaxSize().graphicsLayer { alpha = appearance.opacity }
                .padding(start = dimensions.playerStart, end = dimensions.playerEnd),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.width(dimensions.coverHit).fillMaxHeight()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(enabled = appearance.interactive && track.albumId != null, role = Role.Button) {
                        c.openTrackAlbum(track)
                    }
                    .semantics { contentDescription = track.album?.let { "Open $it" } ?: "Open album" },
                contentAlignment = Alignment.Center,
            ) {
                if (appearance.showCover) Art(client, track.coverArt,
                    Modifier.size(dimensions.cover).clip(dimensions.coverShape))
            }
            Column(
                Modifier.weight(1f).fillMaxHeight()
                    .then(if (appearance.interactive) swipeUpToExpand(expand) else Modifier)
                    .trackActionClick(expand, openTrackActions, appearance.interactive, "Open Now Playing")
                    .padding(start = dimensions.titleStart, end = 4.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(track.title, fontSize = 14.sp, lineHeight = 17.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(track.displayArtist, color = TextPrimary.copy(alpha = .88f), fontSize = 12.sp, lineHeight = 15.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Control(Res.drawable.ic_skip_previous, "Previous", appearance.interactive, hitSize = 44.dp, onClick = c::previous)
            Control(if (c.playing) Res.drawable.ic_pause else Res.drawable.ic_play_arrow,
                if (c.playing) "Pause" else "Play", appearance.interactive, hitSize = 44.dp, onClick = c::togglePlayback)
            Control(Res.drawable.ic_skip_next, "Next", appearance.interactive, hitSize = 44.dp, onClick = c::next)
        }
    }
}

@Composable
internal fun Modifier.trackActionClick(
    onClick: () -> Unit,
    openActions: (() -> Unit)?,
    enabled: Boolean = true,
    clickLabel: String? = null,
): Modifier {
    if (openActions == null) return clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    val actions by rememberUpdatedState(openActions)
    val secondaryClick = if (enabled) Modifier.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (currentEvent.buttons.isSecondaryPressed && !down.isConsumed) {
                down.consume()
                actions()
            }
        }
    } else Modifier
    return then(secondaryClick).combinedClickable(
        enabled = enabled, role = Role.Button, onClickLabel = clickLabel, onClick = onClick,
        onLongClickLabel = "Track actions", onLongClick = openActions,
    )
}

@Composable
internal fun swipeUpToExpand(expand: () -> Unit): Modifier {
    val onExpand by rememberUpdatedState(expand)
    return Modifier.pointerInput(Unit) {
        var drag = 0f
        detectVerticalDragGestures(
            onDragStart = { drag = 0f },
            onDragEnd = { if (drag <= -44.dp.toPx()) onExpand() },
        ) { _, amount -> drag += amount }
    }
}

@Composable
internal fun swipeArtworkToSkip(previous: () -> Unit, next: () -> Unit): Modifier {
    val onPrevious by rememberUpdatedState(previous)
    val onNext by rememberUpdatedState(next)
    val rightToLeft = LocalLayoutDirection.current == LayoutDirection.Rtl
    return Modifier.pointerInput(rightToLeft) {
        var drag = 0f
        detectHorizontalDragGestures(
            onDragStart = { drag = 0f },
            onDragEnd = {
                val distance = if (rightToLeft) -drag else drag
                if (distance <= -56.dp.toPx()) onNext()
                else if (distance >= 56.dp.toPx()) onPrevious()
            },
        ) { _, amount -> drag += amount }
    }
}

@Composable
private fun DockNavigation(c: PlayerController, height: Dp, appearance: DockAppearance, reduceMotion: Boolean) {
    val tabs = PlayerTab.entries
    val selected = tabs.indexOfFirst { it.label == c.activeTab }
    val enabled = appearance.interactive && !c.blockingBusy
    val rightToLeft = LocalLayoutDirection.current == LayoutDirection.Rtl
    var preview by remember(enabled, selected) { mutableIntStateOf(-1) }
    val navigate by rememberUpdatedState<(Int) -> Unit>({ index ->
        if (index in tabs.indices && index != selected) c.navigate(tabs[index].label)
    })
    val slide = if (enabled) Modifier.pointerInput(selected, rightToLeft) {
        detectHorizontalDragGestures(
            onDragEnd = {
                navigate(preview)
                preview = -1
            },
            onDragCancel = { preview = -1 },
        ) { change, _ ->
            val fraction = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
            val slot = ((if (rightToLeft) 1f - fraction else fraction) * tabs.size).toInt()
            preview = slot.coerceIn(tabs.indices)
        }
    } else Modifier
    BoxWithConstraints(dockSurface(height, appearance).padding(horizontal = 4.dp, vertical = 3.dp)
        .then(slide).selectableGroup()) {
        val tabWidth = maxWidth / tabs.size
        val highlighted = if (preview >= 0) preview else selected
        val position by animateDpAsState(
            tabWidth * highlighted.coerceAtLeast(0),
            if (reduceMotion || preview >= 0) snap() else tween(180),
        )
        if (highlighted >= 0) {
            val accent = LocalPalette.current.accent
            val shape = RoundedCornerShape(50)
            Box(Modifier.offset(x = position).width(tabWidth).fillMaxHeight()
                .padding(horizontal = 2.dp, vertical = 1.dp)
                .graphicsLayer { alpha = appearance.opacity }
                .shadow(3.dp, shape, clip = false)
                .background(Brush.verticalGradient(listOf(
                    Color.White.copy(alpha = .22f), accent.copy(alpha = .15f),
                )), shape)
                .border(1.dp, Brush.verticalGradient(listOf(
                    Color.White.copy(alpha = .46f), Color.White.copy(alpha = .06f),
                )), shape))
        }
        val showLabels = c.music.preferences.tabLabels && height >= 52.dp && tabWidth >= 46.dp
        Row(Modifier.fillMaxSize().graphicsLayer { alpha = appearance.opacity }) {
            tabs.forEachIndexed { index, tab ->
                val tint = if (highlighted == index) TextPrimary else TextPrimary.copy(alpha = .84f)
                Column(
                    Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(32.dp))
                        .selectable(selected = selected == index, enabled = enabled, role = Role.Tab) {
                            c.navigate(tab.label)
                        }.semantics { contentDescription = tab.label },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(painterResource(tab.icon), null, Modifier.size(22.dp), tint = tint)
                    if (showLabels) Text(tab.label, Modifier.clearAndSetSemantics {},
                        color = tint, fontSize = 10.sp, lineHeight = 13.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
