package com.sidpatchy.sparrow.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay

internal data class StatusTooltipRequest(val label: String, val anchor: Rect)

internal class StatusTooltipState {
    var request by mutableStateOf<StatusTooltipRequest?>(null)
}

internal val LocalStatusTooltipState =
    staticCompositionLocalOf<StatusTooltipState> {
        error("Missing player tooltip host")
    }

/** Keep passive status tooltips in the player surface, including when a sheet opens. */
@Composable
internal fun StatusTooltip(
    label: String,
    accessibleLabel: String = label,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val host = LocalStatusTooltipState.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    var anchor by remember { mutableStateOf<Rect?>(null) }
    LaunchedEffect(label, anchor, hovered, focused) {
        val bounds = anchor ?: return@LaunchedEffect
        if (!hovered && !focused) return@LaunchedEffect
        delay(500)
        val request = StatusTooltipRequest(label, bounds)
        host.request = request
        try {
            awaitCancellation()
        } finally {
            if (host.request === request) host.request = null
        }
    }
    val input =
        if (onClick == null) Modifier.hoverable(interaction)
        else
            Modifier.clickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                ) {
                    host.request = null
                    onClick()
                }
                .semantics { contentDescription = accessibleLabel }
    Box(input.onGloballyPositioned { anchor = it.boundsInRoot() }) { content() }
}

@Composable
internal fun StatusTooltipOverlay(host: StatusTooltipState) {
    val request = host.request ?: return
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val width = with(density) { maxWidth.roundToPx() }
        val height = with(density) { maxHeight.roundToPx() }
        val margin = with(density) { 8.dp.roundToPx() }
        var measured by remember(request) { mutableStateOf(IntSize.Zero) }
        Box(
            Modifier.offset {
                    val x =
                        (request.anchor.center.x - measured.width / 2f)
                            .roundToInt()
                            .coerceIn(
                                margin,
                                (width - measured.width - margin).coerceAtLeast(margin),
                            )
                    val above = request.anchor.top.roundToInt() - measured.height - margin
                    val y =
                        if (above >= margin) above
                        else
                            (request.anchor.bottom.roundToInt() + margin).coerceAtMost(
                                (height - measured.height - margin).coerceAtLeast(0)
                            )
                    IntOffset(x, y)
                }
                .widthIn(max = (maxWidth - 16.dp).coerceIn(1.dp, 340.dp))
                .onSizeChanged { measured = it }
                .background(Color(0xF0222222), RoundedCornerShape(6.dp))
                .padding(horizontal = 10.dp, vertical = 7.dp)
                .clearAndSetSemantics {}
        ) {
            Text(request.label, color = Color.White, fontSize = 13.sp)
        }
    }
}
