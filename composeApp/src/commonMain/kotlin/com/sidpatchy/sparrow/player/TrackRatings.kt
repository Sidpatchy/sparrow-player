package com.sidpatchy.sparrow.player

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sidpatchy.sparrow.opensubsonic.Album
import com.sidpatchy.sparrow.opensubsonic.Track
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*

// Offline snapshots made before ratings and favourites were unified can still
// contain a standalone star. An explicit rating takes precedence.
internal val Track.ratingValue: Int
    get() = userRating ?: if (starred != null) 5 else 0

internal val Album.ratingValue: Int
    get() = userRating ?: if (starred != null) 5 else 0

@Composable
internal fun RatingIndicator(rating: Int, style: RatingStyle) {
    if (rating !in 1..5) return
    if (style == RatingStyle.Thumbs && rating in 2..3) return
    val favourite = rating >= 4
    Row(
        Modifier.clearAndSetSemantics {
            contentDescription = "Rated $rating out of 5" + if (favourite) ", favourite" else ""
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (style == RatingStyle.Stars) 0.dp else 3.dp),
    ) {
        if (style == RatingStyle.Stars) {
            for (value in 1..5) {
                Symbol(
                    if (value <= rating) Res.drawable.ic_star else Res.drawable.ic_star_outline,
                    null, Modifier.size(15.dp), Muted.copy(alpha = .42f),
                )
            }
        } else {
            Symbol(if (favourite) Res.drawable.ic_thumb_up else Res.drawable.ic_thumb_down,
                null, Modifier.size(14.dp), Muted)
        }
    }
}

@Composable
internal fun ThumbButton(c: PlayerController, track: Track, up: Boolean) {
    val selected = if (up) track.ratingValue >= 4 else track.ratingValue == 1
    val label = if (up) "Thumbs up" else "Thumbs down"
    val icon = when {
        up && selected -> Res.drawable.ic_thumb_up
        up -> Res.drawable.ic_thumb_up_outline
        selected -> Res.drawable.ic_thumb_down
        else -> Res.drawable.ic_thumb_down_outline
    }
    Control(icon, if (selected) "$label, clear rating" else label,
        enabled = !c.offline && !c.blockingBusy, selected = selected, iconSize = 20.dp, hitSize = 44.dp) {
        c.rateTrack(track, if (selected) 0 else if (up) 5 else 1)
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
            ThumbButton(c, track, up = false)
            ThumbButton(c, track, up = true)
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
