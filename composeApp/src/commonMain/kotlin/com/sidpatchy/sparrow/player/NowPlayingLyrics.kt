package com.sidpatchy.sparrow.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.opensubsonic.LyricLine
import com.sidpatchy.sparrow.opensubsonic.LyricsList
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import com.sidpatchy.sparrow.opensubsonic.StructuredLyrics
import com.sidpatchy.sparrow.opensubsonic.SubsonicException
import kotlinx.coroutines.CancellationException

@Composable
internal fun NowPlayingLyrics(
    controller: PlayerController,
    client: OpenSubsonicClient,
    id: String,
    modifier: Modifier,
) = key(client, id) {
    val online = !controller.offline && "songLyrics" in controller.capabilities
    var retry by remember { mutableIntStateOf(0) }
    var lyrics by remember { mutableStateOf<LyricsList?>(null) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(online, retry) {
        loading = true
        failed = false
        try {
            controller.music.cachedLyrics(id)?.let { lyrics = it.lyrics }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A local storage error does not prevent a fresh lookup.
        }
        if (online) {
            try {
                lyrics = controller.music.fetchLyrics(client, id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (missing: SubsonicException) {
                if (missing.code != 70) failed = true
            } catch (_: Exception) {
                failed = true
            }
        }
        loading = false
    }

    val result = lyrics
    val layer = remember(result) {
        val usable = result?.structuredLyrics.orEmpty().filter { it.line.any { line -> line.value.isNotBlank() } }
        usable.firstOrNull { it.synced && it.line.any { line -> line.start != null } } ?: usable.firstOrNull()
    }
    Column(
        modifier.clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = .26f)),
    ) {
        if (layer != null) {
            LyricLines(controller, layer, result?.sparrowSource, Modifier.weight(1f))
        } else {
            Box(Modifier.fillMaxSize().padding(8.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    when {
                        result?.sparrowInstrumental == true -> Text("Instrumental", color = Muted)
                        loading -> CircularProgressIndicator(Modifier.size(22.dp))
                        failed -> {
                            Text("Lyrics are temporarily unavailable.", color = Muted, textAlign = TextAlign.Center)
                            TextButton(onClick = { retry++ }) { Text("Retry") }
                        }
                        result != null || online -> Text("No lyrics found for this track.", color = Muted, textAlign = TextAlign.Center)
                        else -> Text("Lyrics aren’t available offline for this track.", color = Muted, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

/** OpenSubsonic offsets are positive when lyrics should appear earlier. */
internal fun activeLyricLine(lines: List<LyricLine>, position: Double, offset: Long): Int {
    val adjusted = position + offset
    var before = 0
    var after = lines.size
    while (before < after) {
        val middle = before + (after - before) / 2
        if (checkNotNull(lines[middle].start) <= adjusted) before = middle + 1 else after = middle
    }
    return before - 1
}

@Composable
private fun LyricLines(
    controller: PlayerController,
    lyrics: StructuredLyrics,
    source: String?,
    modifier: Modifier,
) {
    val timed = remember(lyrics) {
        if (lyrics.synced) lyrics.line.filter { it.start != null }.sortedBy { it.start } else emptyList()
    }
    val synced = timed.isNotEmpty()
    val lines = if (synced) timed else lyrics.line
    val list = rememberLazyListState()
    var following by remember(lyrics) { mutableStateOf(true) }
    val active = if (synced) {
        val position = rememberPlaybackPosition(controller)
        val index by remember(position, lyrics) {
            derivedStateOf { activeLyricLine(timed, position.value, lyrics.offset) }
        }
        index
    } else -1
    val reduceMotion = reducedMotion()
    val scrollInput = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) following = false
                return Offset.Zero
            }
        }
    }
    val listHeight by remember { derivedStateOf { list.layoutInfo.viewportSize.height } }
    LaunchedEffect(active, following, listHeight, lyrics) {
        if (synced && following && listHeight > 0) {
            val target = active.coerceAtLeast(0)
            val offset = -listHeight / 3
            if (reduceMotion || target !in list.firstVisibleItemIndex..(list.firstVisibleItemIndex + 5))
                list.scrollToItem(target, offset)
            else list.animateScrollToItem(target, offset)
        }
    }
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().height(36.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(source?.let { "Lyrics · $it" } ?: "Lyrics", Modifier.weight(1f), color = Muted, fontSize = 12.sp)
            if (synced && !following) {
                TextButton(onClick = { following = true }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text("Follow playback", fontSize = 12.sp)
                }
            }
        }
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f).then(if (synced) Modifier.nestedScroll(scrollInput) else Modifier),
            state = list,
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 14.dp),
        ) {
            itemsIndexed(lines) { index, line ->
                if (line.value.isBlank()) {
                    Spacer(Modifier.height(12.dp))
                } else {
                    val current = synced && index == active
                    Text(
                        line.value.trim(' ', '\t'),
                        Modifier.fillMaxWidth().padding(vertical = if (synced) 5.dp else 1.dp)
                            .then(if (current) Modifier.semantics { selected = true } else Modifier),
                        color = if (!synced || current) TextPrimary else Muted,
                        fontSize = if (synced) 20.sp else 16.sp,
                        lineHeight = if (synced) 25.sp else 23.sp,
                        fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}
