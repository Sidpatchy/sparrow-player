package com.sidpatchy.sparrow.player

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.opensubsonic.Track
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*

// Offline snapshots made before ratings and favourites were unified can still
// contain a standalone star. An explicit rating takes precedence.
internal val Track.ratingValue: Int
    get() = userRating ?: if (starred != null) 5 else 0

@Composable
internal fun RatingIndicator(track: Track, style: RatingStyle, modifier: Modifier = Modifier) {
    val rating = track.ratingValue.takeIf { it in 1..5 } ?: return
    val favourite = rating >= 4
    val thumb = style == RatingStyle.Thumbs && (favourite || rating == 1)
    val tint = if (favourite) LocalPalette.current.accent else Muted
    Row(
        modifier.clearAndSetSemantics {
            contentDescription = "Rated $rating out of 5" + if (favourite) ", favourite" else ""
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        val icon = when {
            thumb && favourite -> Res.drawable.ic_thumb_up
            thumb -> Res.drawable.ic_thumb_down
            else -> Res.drawable.ic_star
        }
        Symbol(icon, null, Modifier.size(15.dp), tint)
        if (!thumb) Text("$rating", fontSize = 12.sp, color = tint)
    }
}

@Composable
internal fun TrackRatingControls(
    c: PlayerController,
    track: Track,
    iconSize: Dp = 24.dp,
    hitSize: Dp = 32.dp,
) {
    val rating = track.ratingValue
    val enabled = !c.offline && !c.blockingBusy
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (c.music.preferences.ratingStyle == RatingStyle.Thumbs) {
            val liked = rating >= 4
            val disliked = rating == 1
            Control(
                Res.drawable.ic_thumb_up, if (liked) "Clear rating" else "Thumbs up",
                enabled = enabled, selected = liked, iconSize = iconSize, hitSize = hitSize,
            ) { c.rateTrack(track, if (liked) 0 else 5) }
            Control(
                Res.drawable.ic_thumb_down, if (disliked) "Clear rating" else "Thumbs down",
                enabled = enabled, selected = disliked, iconSize = iconSize, hitSize = hitSize,
            ) { c.rateTrack(track, if (disliked) 0 else 1) }
            if (rating in 2..3) {
                Text("$rating/5", fontSize = 12.sp, color = Muted)
                Control(Res.drawable.ic_close, "Clear rating", enabled = enabled, iconSize = iconSize, hitSize = hitSize) {
                    c.rateTrack(track, 0)
                }
            }
        } else {
            (1..5).forEach { value ->
                Control(
                    if (rating >= value) Res.drawable.ic_star else Res.drawable.ic_star_outline,
                    if (rating == value) "Clear $value star rating" else "Rate $value stars",
                    enabled = enabled, selected = rating >= value, iconSize = iconSize, hitSize = hitSize,
                ) { c.rateTrack(track, if (rating == value) 0 else value) }
            }
        }
    }
}
