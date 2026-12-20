package com.sidpatchy.sparrow.player

import androidx.compose.runtime.*
import kotlin.math.abs
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal fun duration(ms: Long): String {
    val sec = ms.coerceAtLeast(0) / 1000
    return "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"
}

/** The confirmed audio position and the instant at which it was sampled. */
internal data class PlaybackClock(
    val positionMs: Long = 0,
    val running: Boolean = false,
    val revision: Long = 0,
    val sampledAt: TimeMark = TimeSource.Monotonic.markNow(),
) {
    fun projectedPosition(): Double =
        positionMs.toDouble() +
            if (running) sampledAt.elapsedNow().inWholeMicroseconds.coerceIn(0, 1_000_000) / 1000.0
            else 0.0
}

/** Advance on Compose's display frame clock, independently of audio and network polling. */
@Composable
internal fun rememberPlaybackPosition(controller: PlayerController): State<Double> {
    val running by remember(controller) { derivedStateOf { controller.playbackClock.running } }
    if (!running) {
        return remember(controller) { derivedStateOf { controller.playbackClock.positionMs.toDouble() } }
    }
    // New samples steer the frame loop; only a seek or transport change restarts it.
    val revision by remember(controller) { derivedStateOf { controller.playbackClock.revision } }
    val display =
        remember(controller, revision) {
            mutableDoubleStateOf(controller.playbackClock.projectedPosition())
        }
    LaunchedEffect(controller, revision) {
        var lastFrame = withFrameNanos { it }
        while (true) {
            withFrameNanos { frame ->
                val sample = controller.playbackClock
                val target = sample.projectedPosition()
                val elapsed = (frame - lastFrame).coerceAtLeast(0) / 1_000_000.0
                lastFrame = frame
                val predicted = display.doubleValue + elapsed
                val error = target - predicted
                // Small clock corrections change the speed slightly instead of jerking the thumb.
                display.doubleValue =
                    if (!sample.running || abs(error) > 1000)
                        target
                    else
                        (predicted + error.coerceIn(-elapsed * .25, elapsed * .25)).coerceAtMost(
                            maxOf(display.doubleValue, target + 100)
                        )
            }
        }
    }
    return display
}
