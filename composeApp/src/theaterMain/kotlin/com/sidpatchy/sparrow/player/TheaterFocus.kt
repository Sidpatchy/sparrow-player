package com.sidpatchy.sparrow.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.collectLatest
import org.jetbrains.compose.resources.DrawableResource

/**
 * One set of attached targets per destination. Compose handles directional
 * traversal and scrolling. Save just the last content ID alongside the lazy
 * scroll positions: the old FocusRequester belongs to a disposed composition.
 */
internal class TheaterFocus(private val last: MutableState<String?>) {
    private class Target(val id: String, val primary: Boolean, val requester: FocusRequester = FocusRequester())
    private val targets = mutableStateListOf<Target>()
    var hasFocus by mutableStateOf(false)
    var editing by mutableStateOf(false)
        private set

    fun restore(): Boolean {
        val preferred = targets.firstOrNull { it.id == last.value } ?: targets.firstOrNull { it.primary }
        return preferred?.requester?.requestFocus() == true || targets.any { it.requester.requestFocus() }
    }

    suspend fun restoreWhenReady() {
        // Lazy children register during layout. An artist's albums or a new
        // queue can arrive several frames later, or replace the focused item.
        snapshotFlow { if (hasFocus) 0 else targets.size }.collectLatest { available ->
            if (available > 0) {
                withFrameNanos { }
                if (!hasFocus) restore()
            }
        }
    }

    @Composable
    fun target(id: String, initial: Boolean, text: Boolean): Modifier {
        val target = remember(id, initial) { Target(id, initial) }
        DisposableEffect(target) {
            targets.add(target)
            onDispose {
                targets.remove(target)
                if (text && last.value == id) editing = false
            }
        }
        return Modifier.focusRequester(target.requester).onFocusChanged {
            if (it.isFocused) {
                last.value = id
                editing = text
            } else if (text && last.value == id) editing = false
        }
    }
}

internal val LocalTheaterFocus = staticCompositionLocalOf<TheaterFocus> { error("Missing theater destination") }

@Composable
internal fun TheaterDestination(content: @Composable (TheaterFocus) -> Unit) {
    val last = rememberSaveable { mutableStateOf<String?>(null) }
    val focus = remember { TheaterFocus(last) }
    val input = LocalInputModeManager.current
    LaunchedEffect(focus) {
        input.requestInputMode(InputMode.Keyboard)
        focus.restoreWhenReady()
    }
    CompositionLocalProvider(LocalTheaterFocus provides focus) { content(focus) }
}

internal val TheaterSurface = Color.White.copy(alpha = .095f)
internal val TheaterSecondary = Muted
internal val TheaterGutter = 46.dp

// Keep newly focused artwork away from the edge on HTPCs. This matches the
// focus pivot used by Compose on Android TV and by the tvOS port.
@OptIn(ExperimentalFoundationApi::class)
internal object TheaterScroll : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        offset - (containerSize * .3f).coerceAtMost((containerSize - size).coerceAtLeast(0f))
}

@Composable
internal fun TheaterAction(
    id: String,
    modifier: Modifier = Modifier,
    initial: Boolean = false,
    shape: Shape = RoundedCornerShape(10.dp),
    background: Color = TheaterSurface,
    outlineFocus: Boolean = false,
    label: String? = null,
    click: () -> Unit,
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    var focused by remember(id) { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.035f else 1f, tween(if (reducedMotion()) 0 else 125))
    Box(
        modifier.then(LocalTheaterFocus.current.target(id, initial, text = false))
            .onFocusChanged { focused = it.isFocused }
            .graphicsLayer { scaleX = scale; scaleY = scale; this.shape = shape; clip = true }
            .background(if (focused && !outlineFocus) Color.White else background)
            .then(if (outlineFocus) Modifier.border(3.dp, if (focused) TextPrimary else Color.Transparent, shape) else Modifier)
            .then(if (label == null) Modifier else Modifier.semantics { contentDescription = label })
            .clickable(role = Role.Button, onClick = click),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides if (focused && !outlineFocus) Color.Black else TextPrimary) {
            content(focused)
        }
    }
}

@Composable
internal fun TheaterButton(
    id: String,
    title: String,
    modifier: Modifier = Modifier,
    icon: DrawableResource? = null,
    initial: Boolean = false,
    active: Boolean = false,
    primary: Boolean = false,
    click: () -> Unit,
) {
    val fill = when {
        primary -> SparrowOrange
        active -> SparrowOrange.copy(alpha = .25f)
        else -> TheaterSurface
    }
    TheaterAction(id, modifier.heightIn(min = 42.dp), initial, RoundedCornerShape(50),
        background = fill, outlineFocus = primary, click = click) { focused ->
        val foreground = when {
            primary -> SparrowIndigo
            active && !focused -> SparrowPeach
            else -> LocalContentColor.current
        }
        Row(Modifier.padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (icon != null) Symbol(icon, null, Modifier.size(20.dp), foreground)
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, color = foreground)
        }
    }
}

@Composable
internal fun TheaterTitle(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier, fontSize = 24.sp, lineHeight = 29.sp, fontWeight = FontWeight.Bold,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}
