package com.sidpatchy.sparrow.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.opensubsonic.*
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun NowPlayingLyrics(
    controller: PlayerController,
    client: OpenSubsonicClient,
    id: String,
    modifier: Modifier,
) = key(client, id) {
    val online = !controller.offline && "songLyrics" in controller.capabilities
    val scope = rememberCoroutineScope()
    var lyrics by remember { mutableStateOf<LyricsList?>(null) }
    var provider by remember { mutableStateOf<String?>(null) }
    var adjustment by remember { mutableLongStateOf(0L) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var requested by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableStateOf(false) }
    fun load(source: String?, force: Boolean = false) {
        requested = source
        refresh = force
        attempt++
    }

    LaunchedEffect(online, attempt) {
        loading = true
        error = null
        var fresh = false
        if (lyrics == null) {
            try {
                controller.music.cachedLyrics(id)?.let { cached ->
                    lyrics = cached.lyrics
                    adjustment = cached.adjustmentMs
                    provider = cached.selectedProvider
                    fresh = cached.fresh()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A local storage error does not prevent a lookup.
            }
        }
        val force = refresh
        refresh = false
        if (online && (!fresh || attempt > 0)) {
            try {
                val source = if (attempt == 0) provider else requested
                val result = controller.music.fetchLyrics(client, id, provider = source,
                    refresh = force, adjustmentMs = adjustment, reuseCached = attempt == 0)
                if (!result.hasLyricsOrInstrumental() && lyrics?.hasLyricsOrInstrumental() == true) {
                    error = "No match from this source. Keeping the previous lyrics."
                } else {
                    lyrics = result
                    provider = source
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (failure !is SubsonicException || failure.code != 70)
                    error = "Lyrics are temporarily unavailable."
            }
        }
        loading = false
    }

    val result = lyrics
    val main = remember(result) { result?.mainLyrics() }
    val alternatives = remember(result) {
        result?.structuredLyrics.orEmpty().filter { it.kind == "translation" || it.kind == "pronunciation" }
    }
    var extra by remember(result) { mutableStateOf<StructuredLyrics?>(null) }
    val timeline = remember(main, extra) { main?.let { lyricTimeline(it, extra) } }
    var following by remember(main) { mutableStateOf(true) }
    val palette = LocalPalette.current
    val backdrop = remember(palette) {
        Brush.verticalGradient(listOf(palette.mini.copy(alpha = .36f), Color.Black.copy(alpha = .19f),
            palette.mini.copy(alpha = .45f)))
    }
    Column(modifier.clip(RoundedCornerShape(18.dp)).background(backdrop)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp).height(44.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                result?.sparrowSource?.let { "Lyrics · $it" } ?: "Lyrics",
                Modifier.weight(1f), color = TextPrimary.copy(alpha = .76f), fontSize = 13.sp,
                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (loading && main != null) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            if (timeline?.synced == true && !following) {
                TextButton(onClick = { following = true }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("Follow playback", fontSize = 12.sp, color = TextPrimary)
                }
            }
            if (result != null && (timeline?.synced == true || alternatives.isNotEmpty() ||
                    online && result.sparrowProviders.isNotEmpty())) {
                LyricOptions(result, provider, online && !loading, timeline?.synced == true, adjustment,
                    alternatives, extra, { extra = it }, ::load) { value ->
                    adjustment = value
                    if (!result.sparrowNoStore) scope.launch {
                        try {
                            controller.music.adjustLyrics(id, value)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            error = "Couldn’t save the timing adjustment."
                        }
                    }
                }
            }
        }
        if (timeline != null && result != null && main != null) {
            error?.let {
                Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), fontSize = 13.sp, color = TextPrimary)
            }
            val position = if (timeline.synced) rememberPlaybackPosition(controller) else remember { mutableStateOf(0.0) }
            LyricLines(timeline, position, main.offset + adjustment, following, reducedMotion(), result.sparrowCredits,
                Modifier.weight(1f), { following = false }) { start ->
                following = true
                controller.seek(start)
            }
        } else {
            Box(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        loading -> CircularProgressIndicator(Modifier.size(22.dp))
                        error != null -> {
                            Text(error.orEmpty(), color = Muted, textAlign = TextAlign.Center)
                            if (online) TextButton(onClick = { load(provider) }) { Text("Retry") }
                        }
                        result?.sparrowInstrumental == true -> {
                            Symbol(Res.drawable.ic_library_music, null, Modifier.size(30.dp), tint = Muted)
                            Text("Instrumental", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
                        }
                        result != null || online -> Text("No lyrics found for this track.", color = Muted, textAlign = TextAlign.Center)
                        else -> Text("Lyrics aren’t available offline for this track.", color = Muted, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricOptions(
    result: LyricsList,
    provider: String?,
    online: Boolean,
    timed: Boolean,
    adjustment: Long,
    alternatives: List<StructuredLyrics>,
    extra: StructuredLyrics?,
    show: (StructuredLyrics?) -> Unit,
    load: (String?, Boolean) -> Unit,
    adjust: (Long) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var timing by remember { mutableStateOf(false) }
    IconButton({ expanded = true }) { Symbol(Res.drawable.ic_tune, "Lyrics options") }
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

@Composable
internal fun LyricLines(
    timeline: LyricsTimeline,
    position: State<Double>,
    offset: Long,
    following: Boolean,
    reduceMotion: Boolean,
    credits: List<LyricCredit>,
    modifier: Modifier,
    browse: () -> Unit,
    seek: (Long) -> Unit,
) = key(timeline) {
    val list = rememberLazyListState()
    val active by remember(position, offset) {
        derivedStateOf {
            if (timeline.synced) activeLyricLine(timeline.lines, position.value, offset) else -1
        }
    }
    val target = timeline.anchors.getOrNull(active) ?: 0
    val onBrowse by rememberUpdatedState(browse)
    val scrollInput = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) onBrowse()
                return Offset.Zero
            }
        }
    }
    val height by remember { derivedStateOf { list.layoutInfo.viewportSize.height } }
    LaunchedEffect(target, following, height, reduceMotion) {
        if (!timeline.synced || !following || height == 0) return@LaunchedEffect
        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
        if (reduceMotion || item == null || abs(item.offset) > height * .8f) list.scrollToItem(target)
        else if (item.offset != 0) list.animateScrollBy(item.offset.toFloat(), tween(425))
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val narrow = maxWidth < 310.dp
        val large = maxWidth >= 450.dp
        val size = when {
            !timeline.synced -> 18
            narrow -> 21
            large -> 31
            else -> 26
        }
        val inset = if (narrow) 12.dp else 20.dp
        val top = if (timeline.synced) maxHeight * .32f else 6.dp
        val bottom = if (timeline.synced) maxHeight * .60f else 18.dp
        val edges = if (!timeline.synced || reduceMotion) Modifier else Modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithCache {
                val mask = Brush.verticalGradient(
                    0f to Color.Transparent, .09f to Color.White, .89f to Color.White, 1f to Color.Transparent,
                )
                onDrawWithContent {
                    drawContent()
                    drawRect(mask, blendMode = BlendMode.DstIn)
                }
            }
        LazyColumn(
            Modifier.fillMaxSize().then(edges).then(if (timeline.synced) Modifier.nestedScroll(scrollInput) else Modifier),
            state = list,
            contentPadding = PaddingValues(start = inset, top = top, end = inset, bottom = bottom),
        ) {
            itemsIndexed(timeline.rows) { index, row ->
                val start = row.line.start
                val timed = timeline.synced && start != null
                val singing by remember(row, position, offset) {
                    derivedStateOf { timed && position.value + offset >= start && position.value + offset < row.end }
                }
                if (row.interlude) {
                    InstrumentalGap(row, position, offset, singing, reduceMotion)
                } else if (row.line.value.isBlank()) {
                    Spacer(Modifier.height(14.dp))
                } else {
                    val distance = abs(index - target)
                    val background = row.line.sparrowBackground
                    val opposite = row.agent?.role == "voice"
                    val alpha = when {
                        !timed -> .96f
                        singing -> 1f
                        !following || reduceMotion -> .66f
                        distance <= 1 -> .58f
                        distance == 2 -> .42f
                        else -> .30f
                    }
                    val opacity by animateFloatAsState(alpha, tween(if (reduceMotion) 0 else 340))
                    val emphasis by animateFloatAsState(if (singing) 1f else 0f, tween(if (reduceMotion) 0 else 410))
                    val font = if (background) size * .74f else size.toFloat()
                    val style = TextStyle(
                        fontSize = font.sp, lineHeight = (font * 1.20f).sp,
                        fontWeight = if (timed) FontWeight.Bold else FontWeight.Medium,
                        letterSpacing = if (timed) (-.45).sp else 0.sp,
                        textAlign = if (opposite) TextAlign.End else TextAlign.Start,
                    )
                    val action = if (timed) Modifier.clickable(onClickLabel = "Seek to this lyric") {
                        seek((start - offset).coerceAtLeast(0))
                    } else Modifier
                    Column(
                        Modifier.fillMaxWidth().then(action).semantics {
                            selected = singing
                            row.agent?.name?.let { stateDescription = it }
                        }
                            .padding(vertical = if (timed) 9.dp else 2.dp)
                            .padding(start = if (background) 16.dp else 0.dp)
                            .graphicsLayer {
                                this.alpha = opacity
                                transformOrigin = TransformOrigin(if (opposite) 1f else 0f, .5f)
                                if (!reduceMotion && timed) {
                                    scaleX = .955f + .045f * emphasis
                                    scaleY = scaleX
                                    translationY = -2.dp.toPx() * emphasis
                                }
                            }
                            .then(if (timed && !singing && following && !reduceMotion && distance >= 2)
                                Modifier.blur((.52f * (distance - 1).coerceAtMost(4)).dp) else Modifier),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                        horizontalAlignment = if (opposite) Alignment.End else Alignment.Start,
                    ) {
                        if (singing && !reduceMotion)
                            KaraokeText(row, position, offset, style, Modifier.fillMaxWidth())
                        else Text(row.line.value, Modifier.fillMaxWidth(), style = style, color = TextPrimary)
                        row.companion?.let {
                            Text(it, fontSize = (font * .66f).sp, color = TextPrimary.copy(alpha = .77f))
                        }
                    }
                }
            }
            if (credits.isNotEmpty()) item { LyricCredits(credits) }
        }
    }
}

@Composable
private fun InstrumentalGap(
    row: LyricRow, position: State<Double>, offset: Long, active: Boolean, reduceMotion: Boolean,
) {
    Canvas(Modifier.fillMaxWidth().height(42.dp).semantics { contentDescription = "Instrumental break" }) {
        val start = row.line.start ?: 0
        val progress = if (active && !reduceMotion)
            ((position.value + offset - start) / (row.end - start)).toFloat().coerceIn(0f, 1f) else 0f
        repeat(3) { i ->
            val fill = if (active && reduceMotion) 1f else (progress * 3 - i).coerceIn(0f, 1f)
            drawCircle(Color.White.copy(alpha = if (active) .35f + fill * .65f else .2f),
                (3.5f + fill).dp.toPx(), Offset((6 + 17 * i).dp.toPx(), center.y))
        }
    }
}

@Composable
private fun LyricCredits(credits: List<LyricCredit>) {
    val handler = LocalUriHandler.current
    Column(Modifier.fillMaxWidth().padding(vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (credit in credits) {
            val url = credit.url?.takeIf { it.startsWith("https://") }
            val link = if (url == null) Modifier else Modifier.clickable {
                runCatching { handler.openUri(url) }
            }
            Text(credit.name, link.padding(vertical = 5.dp), color = Muted, fontSize = 13.sp,
                textDecoration = if (url == null) TextDecoration.None else TextDecoration.Underline)
        }
    }
}
