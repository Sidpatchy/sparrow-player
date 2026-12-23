package com.sidpatchy.sparrow.player

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.DrawableResource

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
    val dismissLabel: String,
    val header: @Composable (() -> Unit)?,
    val footer: @Composable (() -> Unit)?,
    val expanded: Boolean,
    val centered: Boolean,
    val scrollState: ScrollState?,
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
    expanded: Boolean = false,
    centered: Boolean = false,
    scrollState: ScrollState? = null,
    dismissLabel: String = "Close",
    content: @Composable ColumnScope.() -> Unit,
) {
    val host = LocalContextSheetState.current
    val latestDismiss = rememberUpdatedState(dismiss)
    val latestContent = rememberUpdatedState(content)
    val latestHeader = rememberUpdatedState(header)
    val latestFooter = rememberUpdatedState(footer)
    DisposableEffect(host, title, dismissLabel, header != null, footer != null, expanded, centered, scrollState) {
        val request =
            ContextSheetRequest(
                title,
                { latestDismiss.value() },
                dismissLabel,
                header?.let { { latestHeader.value?.invoke() } },
                footer?.let { { latestFooter.value?.invoke() } },
                expanded,
                centered,
                scrollState,
            ) {
                latestContent.value(this)
            }
        host.request = request
        onDispose {
            if (host.request === request) host.request = null
        }
    }
}

@Composable
internal expect fun sheetBackdrop(shape: RoundedCornerShape, tint: Color? = null): Modifier

/** Keep media menus in the same Compose surface and accessibility tree as the player. */
@Composable
internal fun ContextSheetOverlay(host: ContextSheetState) {
    val request = host.request ?: return
    key(request) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // BoxWithConstraints composes its content at measure time. Wait for the dismiss action to be attached.
            val dismissFocus = remember { FocusRequester() }
            val first = remember { FocusRequester() }
            val focusManager = LocalFocusManager.current
            LaunchedEffect(dismissFocus) { dismissFocus.requestFocus() }
            Box(
                Modifier.matchParentSize()
                    .background(Color.Black.copy(alpha = if (request.centered) .62f else .18f))
                    // Dismiss on an outside tap without adding an unnamed button to the focus order.
                    .pointerInput(request) { detectTapGestures { request.dismiss() } }
            )
            val floating = request.centered || request.expanded && maxWidth >= 720.dp && maxHeight >= 420.dp
            val panelWidth = when {
                request.centered -> minOf((maxWidth - 24.dp).coerceAtLeast(0.dp), 720.dp)
                floating -> minOf(maxWidth - 40.dp, 1040.dp)
                else -> maxWidth
            }
            val shape = if (floating) RoundedCornerShape(16.dp)
                else RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)
            // Very short landscape windows still need room for scrollable actions and Close.
            val pinDetails = request.centered || maxHeight >= 260.dp
            Box(
                Modifier.align(if (floating) Alignment.Center else Alignment.BottomCenter)
                    .widthIn(max = panelWidth)
                    .fillMaxWidth()
                    .heightIn(max = maxHeight * if (request.expanded) .96f else .9f)
                    .then(sheetBackdrop(shape))
                    .clip(shape)
                    .onPreviewKeyEvent {
                        if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when {
                            it.key == Key.Escape -> request.dismiss()
                            // Consume Tab at both ends, even when the next target would be outside the browser canvas.
                            request.centered && it.key == Key.Tab && !it.isAltPressed && !it.isCtrlPressed && !it.isMetaPressed -> {
                                val direction = if (it.isShiftPressed) FocusDirection.Previous else FocusDirection.Next
                                if (!focusManager.moveFocus(direction)) {
                                    if (it.isShiftPressed) dismissFocus.requestFocus() else first.requestFocus()
                                }
                            }
                            else -> return@onPreviewKeyEvent false
                        }
                        true
                    }
                    .focusProperties {
                        if (request.centered) onExit = { cancelFocusChange() }
                    }.focusGroup()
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
                                .semantics { heading() }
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
                Column(Modifier.focusRequester(first)) {
                    if (pinDetails) header()
                    val content = Modifier.weight(1f, fill = false)
                    val scrollingContent = if (request.centered) content
                        else content.verticalScroll(request.scrollState ?: rememberScrollState())
                    Column(scrollingContent) {
                        if (!pinDetails) header()
                        request.content(this)
                        if (!pinDetails) request.footer?.invoke()
                    }
                    if (pinDetails) request.footer?.invoke()
                    HorizontalDivider(color = Color.White.copy(alpha = .13f))
                    Box(
                        Modifier.fillMaxWidth()
                            .height(50.dp)
                            .focusRequester(dismissFocus)
                            .clickable(role = Role.Button, onClick = request.dismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(request.dismissLabel, fontSize = 15.sp)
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
