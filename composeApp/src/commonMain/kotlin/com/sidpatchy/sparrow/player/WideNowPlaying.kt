package com.sidpatchy.sparrow.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.extensions.Waveform
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import com.sidpatchy.sparrow.opensubsonic.Track
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import org.jetbrains.compose.resources.DrawableResource

internal fun widePlayerFits(width: Dp, height: Dp) = width >= 700.dp && height >= 500.dp

/** Size the two columns within the space left by the queue, including on ultrawide displays. */
@Composable
internal fun BoxWithConstraintsScope.WideNowPlaying(
    c: PlayerController,
    client: OpenSubsonicClient,
    track: Track,
    waveform: Waveform?,
    artwork: @Composable (Dp) -> Unit,
    lyricsVisible: Boolean,
    toggleLyrics: (() -> Unit)?,
    stationLabel: (@Composable (Modifier, Float) -> Unit)?,
    queueVisible: Boolean,
    queue: () -> Unit,
    menu: () -> Unit,
    collapse: () -> Unit,
) {
    val width = maxWidth
    val height = maxHeight
    val controls = minOf(width * .415f, height * .94f, 1480.dp).coerceAtLeast(320.dp)
    val margin = minOf(30.dp, height * .04f)
    val gap = minOf(width * .05f, height * .12f, 280.dp)
    // Only the player dimensions determine the cover size. All text belongs beside it.
    val poster = minOf(height, width - controls - gap) - margin * 2
    // Scale actual sizes, leaving the device density intact. On the web the accessibility
    // nodes use device pixels to position their hit targets over the canvas.
    val scale = minOf(width / 1360.dp, height / 800.dp).coerceIn(1f, 2.5f)
    val fontScale = LocalDensity.current.fontScale
    val compact = height / scale < 640.dp * fontScale || controls / scale < 400.dp * fontScale
    val short = height / scale < 600.dp * fontScale
    val tight = short && (lyricsVisible || stationLabel != null)
    // Leave room for a full lyric line even when the track title wraps to two lines.
    val compactLyrics = lyricsVisible && stationLabel != null && height / scale < 720.dp * fontScale
    val spacing = when {
        tight -> 2.dp
        compact || compactLyrics -> 6.dp
        lyricsVisible -> 12.dp
        else -> 20.dp
    } * scale
    val padding = when {
        tight -> 6.dp * scale
        compactLyrics -> 12.dp * scale
        else -> height * .04f
    }
    val style = if (supportsNowPlayingLayouts) c.music.preferences.widePlayerControls else WidePlayerControls.Classic
    val classic = style == WidePlayerControls.Classic
    // Reserve both outer buttons and drop decorative icons before truncating labels.
    val showIcons = controls / scale >= 210.dp + 100.dp * fontScale
    Row(
        Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        artwork(poster)
        Column(Modifier.width(controls).fillMaxHeight()) {
            Column(
                Modifier.weight(1f).fillMaxWidth().padding(top = padding, bottom = if (classic) 0.dp else padding),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(spacing, Alignment.CenterVertically),
            ) {
                // On short screens keep the lyric viewport usable. The station is
                // also available in the track menu and the queue.
                if (stationLabel != null && !(short && lyricsVisible)) {
                    val station = if (lyricsVisible) Modifier else Modifier.weight(1f, fill = false)
                    stationLabel(station, scale)
                }
                WideTrackHeading(track, compact, short, scale, menu)
                if (lyricsVisible) {
                    NowPlayingLyrics(c, client, track.id, Modifier.weight(1f, fill = false).fillMaxWidth(),
                        wideScale = scale)
                }
                PlaybackWaveform(c, track, waveform, scale)
                PlaybackDetails(c, track, waveform, wideScale = scale)
                PlaybackTransport(c, track, showShuffleAndRepeat = !classic, wideScale = scale)
                PlaybackVolume(c, wideScale = scale)
                if (!classic) Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 12.dp * scale),
                ) {
                    Control(Res.drawable.ic_more_horiz, "More",
                        hitSize = 48.dp * scale, iconSize = 24.dp * scale, onClick = menu)
                    if (style == WidePlayerControls.Icons) {
                        if (toggleLyrics != null)
                            PlayerIconAction("Lyrics", Res.drawable.ic_subtitles, lyricsVisible, 48.dp * scale, 26.dp * scale, toggleLyrics)
                        PlayerIconAction("Queue", Res.drawable.ic_queue_music, queueVisible, 48.dp * scale, 28.dp * scale, queue)
                    } else {
                        if (toggleLyrics != null)
                            PlayerAction("Lyrics", Res.drawable.ic_subtitles.takeIf { showIcons }, lyricsVisible, scale, toggleLyrics)
                        PlayerAction("Queue", Res.drawable.ic_queue_music.takeIf { showIcons }, queueVisible, scale, queue)
                    }
                    Control(Res.drawable.ic_keyboard_arrow_down, "Collapse now playing",
                        hitSize = 48.dp * scale, iconSize = 30.dp * scale, onClick = collapse)
                }
            }
            if (classic) PlayerFooter(c, collapse, queue, menu, wideScale = scale,
                queueVisible = queueVisible, lyricsVisible = lyricsVisible, toggleLyrics = toggleLyrics)
        }
    }
}

@Composable
private fun WideTrackHeading(track: Track, compact: Boolean, short: Boolean, scale: Float, menu: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Track menu", onClick = menu),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 6.dp * scale),
    ) {
        if (track.displayArtist.isNotBlank()) Text(
            track.displayArtist, fontSize = (if (compact) 16.sp else 19.sp) * scale, lineHeight = 22.sp * scale,
            fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text(
            track.title,
            fontSize = (if (compact) 24.sp else 34.sp) * scale,
            lineHeight = (if (compact) 28.sp else 39.sp) * scale,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-.6).sp * scale,
            maxLines = if (short) 1 else 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        if (track.album.isNotBlank()) Text(
            track.album + (track.year?.let { " ($it)" } ?: ""),
            fontSize = (if (compact) 15.sp else 17.sp) * scale, lineHeight = 22.sp * scale,
            color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun PlayerIconAction(
    label: String,
    icon: DrawableResource,
    active: Boolean,
    hitSize: Dp,
    iconSize: Dp,
    onClick: () -> Unit,
) {
    Box(
        Modifier.size(hitSize).clip(CircleShape).toggleable(active, role = Role.Button) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Symbol(icon, label, Modifier.size(iconSize), tint = if (active) LocalPalette.current.accent else TextPrimary)
    }
}

@Composable
private fun RowScope.PlayerAction(label: String, icon: DrawableResource?, active: Boolean, scale: Float, onClick: () -> Unit) {
    val accent = LocalPalette.current.accent
    Row(
        Modifier.weight(1f, fill = false).clip(CircleShape)
            .then(if (active) Modifier.background(accent.copy(alpha = .14f)) else Modifier)
            .toggleable(active, role = Role.Button) { onClick() }
            .padding(horizontal = (if (icon == null) 6.dp else 12.dp) * scale).heightIn(min = 44.dp * scale),
        horizontalArrangement = Arrangement.spacedBy(7.dp * scale),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Symbol(icon, null, Modifier.size(21.dp * scale), tint = if (active) accent else TextPrimary)
        Text(label, fontSize = 15.sp * scale, lineHeight = 20.sp * scale,
            fontWeight = FontWeight.SemiBold, color = TextPrimary, maxLines = 1)
    }
}
