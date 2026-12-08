package com.sidpatchy.sparrow.player

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter

/** Quiet desktop feedback for rows, artwork and buttons, without a Material ripple. */
internal object DesktopIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        Highlight(interactionSource)

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = 1

    private class Highlight(private val source: InteractionSource) :
        Modifier.Node(), DrawModifierNode {
        private var pressed = false
        private var focused = false

        override fun onAttach() {
            coroutineScope.launch {
                source.interactions.collect {
                    when (it) {
                        is PressInteraction.Press -> pressed = true
                        is PressInteraction.Release,
                        is PressInteraction.Cancel -> pressed = false
                        is FocusInteraction.Focus -> focused = true
                        is FocusInteraction.Unfocus -> focused = false
                        else -> return@collect
                    }
                    invalidateDraw()
                }
            }
        }

        override fun ContentDrawScope.draw() {
            drawContent()
            if (pressed) drawRect(Color.White.copy(alpha = .07f))
            if (focused && !pressed)
                drawRect(
                    Color.White.copy(alpha = .25f),
                    style = Stroke(1.dp.toPx()),
                )
        }
    }
}

@Composable
internal fun FlatButton(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
) {
    Box(
        modifier
            .clip(RoundedCornerShape(5.dp))
            .background(Color.White.copy(alpha = if (primary) .14f else .07f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 38.dp)
            .padding(horizontal = 15.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(title, fontSize = 14.sp, color = if (enabled) TextPrimary else Muted.copy(alpha = .5f))
    }
}

internal class ContextSheetRequest(
    val title: String,
    val dismiss: () -> Unit,
    val header: @Composable (() -> Unit)?,
    val footer: @Composable (() -> Unit)?,
    val content: @Composable ColumnScope.() -> Unit,
)

internal class ContextSheetState {
    var request by mutableStateOf<ContextSheetRequest?>(null)
}

internal val LocalContextSheetState =
    staticCompositionLocalOf<ContextSheetState> {
        error("Context sheets require the player screen")
    }

/** Register a sheet with the full-window host, even when opened from a scrolling row. */
@Composable
internal fun ContextSheet(
    title: String,
    dismiss: () -> Unit,
    header: @Composable (() -> Unit)? = null,
    footer: @Composable (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val host = LocalContextSheetState.current
    val latestDismiss = rememberUpdatedState(dismiss)
    val latestContent = rememberUpdatedState(content)
    val latestHeader = rememberUpdatedState(header)
    val latestFooter = rememberUpdatedState(footer)
    DisposableEffect(host, title, header != null, footer != null) {
        val request =
            ContextSheetRequest(
                title,
                { latestDismiss.value() },
                header?.let { { latestHeader.value?.invoke() } },
                footer?.let { { latestFooter.value?.invoke() } },
            ) {
                latestContent.value(this)
            }
        host.request = request
        onDispose {
            if (host.request === request) host.request = null
        }
    }
}

/** Sample the window before the sheet is drawn. Clip the filter output, not its input. */
@Composable
private fun sheetBackdrop(shape: RoundedCornerShape): Modifier {
    val sigma = with(androidx.compose.ui.platform.LocalDensity.current) { 18.dp.toPx() }
    val blur = remember(sigma) { ImageFilter.makeBlur(sigma, sigma, FilterTileMode.CLAMP) }
    DisposableEffect(blur) { onDispose { blur.close() } }
    return Modifier.drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val path =
            Path().apply {
                when (outline) {
                    is Outline.Rounded -> addRoundRect(outline.roundRect)
                    is Outline.Rectangle -> addRect(outline.rect)
                    is Outline.Generic -> addPath(outline.path)
                }
            }
        val layer = Canvas.SaveLayerRec(backdrop = blur)
        onDrawBehind {
            clipPath(path) {
                val canvas = drawContext.canvas.skiaCanvas
                canvas.saveLayer(layer)
                canvas.restore()
                drawRect(Color(0xBC151515))
            }
        }
    }
}

/** Keep media menus in the same Compose surface and accessibility tree as the player. */
@Composable
internal fun ContextSheetOverlay(host: ContextSheetState) {
    val request = host.request ?: return
    val focus = remember(request) { FocusRequester() }
    LaunchedEffect(request) { focus.requestFocus() }
    key(request) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            Box(
                Modifier.matchParentSize()
                    .background(Color.Black.copy(alpha = .18f))
                    .clickable(
                        interactionSource = null,
                        indication = null,
                        onClick = request.dismiss,
                    )
                    .clearAndSetSemantics {}
            )
            val shape = RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)
            // Very short landscape windows still need room for scrollable actions and Close.
            val pinDetails = maxHeight >= 260.dp
            Box(
                Modifier.align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .heightIn(max = maxHeight * .9f)
                    .then(sheetBackdrop(shape))
                    .clip(shape)
                    .onPreviewKeyEvent {
                        if (it.key == Key.Escape && it.type == KeyEventType.KeyDown) {
                            request.dismiss()
                            true
                        } else false
                    }
                    .focusGroup()
                    .pointerInput(Unit) {
                        awaitPointerEventScope { while (true) awaitPointerEvent() }
                    }
            ) {
                val header: @Composable () -> Unit = {
                    if (request.header != null) request.header.invoke()
                    else
                        Text(
                            request.title,
                            Modifier.fillMaxWidth()
                                .padding(horizontal = 15.dp)
                                .padding(vertical = 15.dp),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    HorizontalDivider(color = Color.White.copy(alpha = .13f))
                }
                Column {
                    if (pinDetails) header()
                    Column(
                        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                    ) {
                        if (!pinDetails) header()
                        request.content(this)
                        if (!pinDetails) request.footer?.invoke()
                    }
                    if (pinDetails) request.footer?.invoke()
                    HorizontalDivider(color = Color.White.copy(alpha = .13f))
                    Box(
                        Modifier.fillMaxWidth()
                            .height(50.dp)
                            .focusRequester(focus)
                            .clickable(role = Role.Button, onClick = request.dismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Close", fontSize = 15.sp)
                    }
                }
            }
        }
    }
}

@Composable
internal fun MenuAction(
    title: String,
    icon: DrawableResource?,
    subtitle: String? = null,
    next: Boolean = false,
    selected: Boolean = false,
    enabled: Boolean = true,
    role: Role = Role.Button,
    action: () -> Unit,
) {
    val input =
        if (role == Role.RadioButton) Modifier.selectable(selected, enabled, role, onClick = action)
        else Modifier.clickable(enabled = enabled, role = role, onClick = action)
    Row(
        Modifier.fillMaxWidth()
            .then(input)
            .heightIn(min = 44.dp)
            .padding(horizontal = 16.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon == null) Spacer(Modifier.size(24.dp))
        else
            Symbol(
                icon,
                null,
                tint = if (selected) LocalPalette.current.accent else TextPrimary,
            )
        Column(Modifier.weight(1f)) {
            Text(
                title,
                fontSize = 16.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            )
            subtitle?.let { Text(it, fontSize = 13.sp, color = Muted) }
        }
        if (next) Symbol(Res.drawable.ic_chevron_right, null, tint = Muted)
    }
}
