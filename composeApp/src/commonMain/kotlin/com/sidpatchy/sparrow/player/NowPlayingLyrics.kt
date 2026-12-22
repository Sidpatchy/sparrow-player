package com.sidpatchy.sparrow.player

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlin.math.abs

@Composable
internal fun NowPlayingLyrics(
    controller: PlayerController,
    client: OpenSubsonicClient,
    id: String,
    modifier: Modifier,
    wideScale: Float? = null,
) = LyricsPanel(controller, client, id, modifier, wideScale = wideScale) { Menu(wideScale ?: 1f) }

@Composable
private fun LyricOptions.Menu(scale: Float) {
    var expanded by remember { mutableStateOf(false) }
    var timing by remember { mutableStateOf(false) }
    IconButton({ expanded = true }, Modifier.size(48.dp * scale)) {
        Symbol(Res.drawable.ic_tune, "Lyrics options", Modifier.size(24.dp * scale))
    }
    if (!expanded) return
    fun dismiss() {
        timing = false
        expanded = false
    }
    // Keep the menu in Now Playing's accessibility tree on every platform.
    ContextSheet(if (timing) "Lyrics timing" else "Lyrics options", ::dismiss) {
        if (timing) {
            var value by remember { mutableLongStateOf(adjustment) }
            MenuAction("Back", Res.drawable.ic_arrow_back) { timing = false }
            Column(
                Modifier.fillMaxWidth().padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(timingLabel(value), fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                    FlatButton("Earlier", { value += 100 }, enabled = value < 15_000)
                    FlatButton("Reset", { value = 0 }, enabled = value != 0L)
                    FlatButton("Later", { value -= 100 }, enabled = value > -15_000)
                }
                FlatButton("Apply", { adjust(value); dismiss() }, Modifier.widthIn(max = 300.dp).fillMaxWidth(), primary = true)
            }
            return@ContextSheet
        }
        if (timed) MenuAction("Adjust timing", Res.drawable.ic_timer,
            timingLabel(adjustment).takeIf { adjustment != 0L }, next = true) { timing = true }
        for (layer in alternatives) {
            val label = if (layer.kind == "translation") "translation" else "pronunciation"
            val language = if (layer.lang == "und") "" else " · ${layer.lang}"
            MenuAction((if (layer == extra) "Hide " else "Show ") + label + language,
                if (layer == extra) Res.drawable.ic_check else Res.drawable.ic_library_music) {
                show(layer.takeUnless { it == extra })
                dismiss()
            }
        }
        if (online && result.sparrowProviders.isNotEmpty()) {
            if (timed || alternatives.isNotEmpty()) HorizontalDivider(color = Color.White.copy(alpha = .13f))
            MenuAction("Automatic", if (provider == null) Res.drawable.ic_check else null,
                selected = provider == null, role = Role.RadioButton) {
                dismiss()
                load(null, false)
            }
            for (source in result.sparrowProviders) {
                val selected = source.id == provider
                MenuAction(source.name + if (source.cached) " · saved" else "",
                    if (selected) Res.drawable.ic_check else null, selected = selected, role = Role.RadioButton) {
                    dismiss()
                    load(source.id, false)
                }
            }
            if (result.sparrowProvider != "library") {
                HorizontalDivider(color = Color.White.copy(alpha = .13f))
                MenuAction("Refresh lyrics", Res.drawable.ic_search) {
                    dismiss()
                    load(provider, true)
                }
            }
        }
    }
}

private fun timingLabel(value: Long) =
    if (value == 0L) "Original timing" else "${abs(value)} ms ${if (value > 0) "earlier" else "later"}"
