package com.sidpatchy.sparrow.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import com.sidpatchy.sparrow.sparrow_player.generated.resources.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.jetbrains.compose.resources.decodeToImageBitmap
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource

internal expect fun reducedMotion(): Boolean

/** The bird and outlined lettering share one viewport so their spacing never changes. */
@Composable
internal fun SparrowHeader(height: Dp, modifier: Modifier = Modifier, birdOnly: Boolean = false) {
    Image(
        painterResource(if (birdOnly) Res.drawable.sparrow_bird else Res.drawable.sparrow_header),
        contentDescription = "Sparrow",
        modifier = modifier.size(if (birdOnly) height else height * (440f / 104f), height),
    )
}

@Composable
internal fun Symbol(
    resource: DrawableResource,
    label: String?,
    modifier: Modifier = Modifier,
    tint: Color = TextPrimary,
) {
    Icon(painterResource(resource), label, modifier.size(24.dp), tint = tint)
}

/** Shared by transport buttons and tiles that already own the click target. */
@Composable
internal fun PlayBadge(
    size: Dp,
    modifier: Modifier = Modifier,
    playing: Boolean = false,
    label: String? = null,
    enabled: Boolean = true,
    color: Color = LocalPalette.current.accent,
    tint: Color = Color.Black,
) {
    Box(
        modifier.size(size).background(if (enabled) color else TextPrimary.copy(alpha = .12f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Symbol(
            if (playing) Res.drawable.ic_pause else Res.drawable.ic_play_arrow,
            label, Modifier.size(size * .70f), tint = if (enabled) tint else Muted,
        )
    }
}

internal class ArtworkCache {
    private val images = linkedMapOf<Pair<String, Int>, ImageBitmap>()
    private val requests = Semaphore(4)
    private val pending = Array(32) { Mutex() }
    private var pixels = 0L

    operator fun get(key: Pair<String, Int>): ImageBitmap? {
        val stored = if (key in images) key else images.keys
            .filter { it.first == key.first && it.second >= key.second }
            .minByOrNull { it.second } ?: return null
        return images.remove(stored)?.also { images[stored] = it }
    }
    fun fallback(id: String?) = images.entries.asSequence()
        .filter { it.key.first == id }.maxByOrNull { it.key.second }?.value

    suspend fun load(key: Pair<String, Int>, fetch: suspend () -> ImageBitmap?): ImageBitmap? =
        pending[key.hashCode().mod(pending.size)].withLock {
            this[key] ?: requests.withPermit {
                this[key] ?: fetch()?.also { this[key] = it }
            }
        }

    operator fun set(key: Pair<String, Int>, bitmap: ImageBitmap) {
        val area = bitmap.width.toLong() * bitmap.height
        // 32 MiB of decoded RGBA artwork. Large Now Playing covers count at their actual size.
        val budget = 8L * 1024 * 1024
        if (area > budget) return
        images.remove(key)?.let { pixels -= it.width.toLong() * it.height }
        val iterator = images.iterator()
        while (iterator.hasNext() && (pixels + area > budget || images.size >= 100)) {
            val old = iterator.next().value
            iterator.remove()
            pixels -= old.width.toLong() * old.height
        }
        images[key] = bitmap
        pixels += area
    }
}

internal val LocalArtCache = staticCompositionLocalOf { ArtworkCache() }
internal val LocalThemes = staticCompositionLocalOf { mutableMapOf<String, ArtworkTheme>() }
private val LocalOfflineMusic = staticCompositionLocalOf<OfflineMusic?> { null }
private val LocalOffline = staticCompositionLocalOf { false }

@Composable
internal fun PlayerArtwork(controller: PlayerController, content: @Composable () -> Unit) {
    val connection = controller.client
    val cache = remember(connection, controller.music.artworkGeneration) { ArtworkCache() }
    val themes = remember(connection, controller.music.artworkGeneration) { linkedMapOf<String, ArtworkTheme>() }
    CompositionLocalProvider(
        LocalArtCache provides cache,
        LocalThemes provides themes,
        LocalOfflineMusic provides controller.music,
        LocalOffline provides controller.offline,
        LocalRomanizedArtists provides controller.music.preferences.romanizedArtists,
        content = content,
    )
}

@Composable
internal fun artwork(client: OpenSubsonicClient, id: String?, size: Int): ImageBitmap? {
    val cache = LocalArtCache.current
    val music = LocalOfflineMusic.current
    val offline = LocalOffline.current
    return key(client, id, size, offline, cache) {
        val bitmap by
            produceState(id?.let { cache[it to size] }) {
                if (id != null && value == null)
                    try {
                        value = cache.load(id to size) {
                            val bytes = if (offline) music?.artwork(id)
                            else music?.browsingArtwork(client, id, size) ?: client.coverArt(id, size)
                            bytes?.let { withContext(Dispatchers.Default) { it.decodeToImageBitmap() } }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {}
            }
        bitmap
    }
}

private val ArtworkSizes = intArrayOf(64, 128, 192, 320, 480, 640, 960, 1280, 2048)

@Composable
internal fun Art(
    client: OpenSubsonicClient,
    id: String?,
    modifier: Modifier,
    person: Boolean = false,
    contentScale: ContentScale = ContentScale.Crop,
    description: String? = null,
) {
    val cache = LocalArtCache.current
    var measured by remember { mutableIntStateOf(0) }
    val requested = measured
    val variant = ArtworkSizes
        .firstOrNull { it >= requested } ?: 2048
    val bitmap = artwork(client, id.takeIf { requested > 0 }, variant) ?: cache.fallback(id)
    Box(
        modifier.onSizeChanged { measured = maxOf(it.width, it.height) },
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null)
            Image(bitmap, description, Modifier.matchParentSize(), contentScale = contentScale)
        else {
            Box(Modifier.matchParentSize().background(Color.White.copy(alpha = .10f)))
            Icon(
                painterResource(if (person) Res.drawable.ic_person else Res.drawable.ic_album),
                null,
                Modifier.size(42.dp),
                tint = Muted.copy(alpha = .48f),
            )
        }
    }
}
