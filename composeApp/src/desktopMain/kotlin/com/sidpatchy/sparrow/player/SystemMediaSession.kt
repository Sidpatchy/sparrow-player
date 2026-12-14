package com.sidpatchy.sparrow.player

import androidx.compose.runtime.*
import com.sidpatchy.sparrow.opensubsonic.Track
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.coroutines.*
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.TypeRef
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.annotations.DBusProperty
import org.freedesktop.dbus.annotations.DBusProperty.Access
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.Variant

private const val ROOT = "org.mpris.MediaPlayer2"
private const val PLAYER = "$ROOT.Player"
private const val OBJECT = "/org/mpris/MediaPlayer2"

@DBusInterfaceName(ROOT)
@DBusProperty(name = "Identity", type = String::class, access = Access.READ)
@DBusProperty(name = "CanRaise", type = Boolean::class, access = Access.READ)
@DBusProperty(name = "CanQuit", type = Boolean::class, access = Access.READ)
@DBusProperty(name = "HasTrackList", type = Boolean::class, access = Access.READ)
interface MprisRoot : DBusInterface {
    fun Raise()

    fun Quit()
}

@DBusInterfaceName(PLAYER)
@DBusProperty(name = "PlaybackStatus", type = String::class, access = Access.READ)
@DBusProperty(name = "Metadata", type = MprisMetadataType::class, access = Access.READ)
@DBusProperty(name = "Position", type = Long::class, access = Access.READ)
@DBusProperty(name = "Rate", type = Double::class, access = Access.READ)
@DBusProperty(name = "MinimumRate", type = Double::class, access = Access.READ)
@DBusProperty(name = "MaximumRate", type = Double::class, access = Access.READ)
@DBusProperty(name = "CanGoNext", type = Boolean::class, access = Access.READ)
@DBusProperty(name = "CanGoPrevious", type = Boolean::class, access = Access.READ)
@DBusProperty(name = "CanPlay", type = Boolean::class, access = Access.READ)
@DBusProperty(name = "CanPause", type = Boolean::class, access = Access.READ)
@DBusProperty(name = "CanSeek", type = Boolean::class, access = Access.READ)
@DBusProperty(name = "CanControl", type = Boolean::class, access = Access.READ)
@DBusProperty(name = "Volume", type = Double::class)
interface MprisPlayer : DBusInterface {
    fun Next()

    fun Previous()

    fun Pause()

    fun PlayPause()

    fun Stop()

    fun Play()

    fun Seek(offset: Long)

    fun SetPosition(trackId: DBusPath, position: Long)

    fun OpenUri(uri: String)
}

interface MprisMetadataType : TypeRef<Map<String, Variant<*>>>

private data class MediaState(
    val track: Track? = null,
    val playing: Boolean = false,
    val position: Long = 0,
    val next: Boolean = false,
    val previous: Boolean = false,
    val volume: Int = 100,
    val art: String = "",
    val instantPlay: Boolean = false,
) {
    val trackPath
        get() =
            DBusPath(
                track?.id?.let {
                    "/org/mpris/MediaPlayer2/track/" + it.replace(Regex("[^A-Za-z0-9_]"), "_")
                } ?: "/org/mpris/MediaPlayer2/TrackList/NoTrack"
            )
}

internal class MprisService(private val action: (String, Double) -> Unit) :
    MprisRoot, MprisPlayer, Properties, AutoCloseable {
    private val bus: DBusConnection =
        DBusConnectionBuilder.forSessionBus().withShared(false).build()
    private val name = "$ROOT.sparrow.instance${ProcessHandle.current().pid()}"
    @Volatile private var state = MediaState()

    init {
        try {
            bus.exportObject(OBJECT, this)
            bus.requestBusName(name)
        } catch (e: Exception) {
            bus.close()
            throw e
        }
    }

    override fun getObjectPath() = OBJECT

    override fun Raise() {}

    override fun Quit() {}

    override fun Next() = action("nexttrack", 0.0)

    override fun Previous() = action("previoustrack", 0.0)

    override fun Pause() = action("pause", 0.0)

    override fun PlayPause() = action("playpause", 0.0)

    override fun Stop() = action("stop", 0.0)

    override fun Play() = action("play", 0.0)

    override fun Seek(offset: Long) = action("seekrelative", offset / 1_000_000.0)

    override fun SetPosition(trackId: DBusPath, position: Long) {
        if (trackId == state.trackPath) action("seekto", position / 1_000_000.0)
    }

    override fun OpenUri(uri: String) {
        if (uri in setOf("sparrow:mix:default", "sparrow:mix:comfort", "sparrow:mix:release"))
            action(uri, 0.0)
    }

    override fun <A : Any?> Get(interfaceName: String, propertyName: String): A {
        @Suppress("UNCHECKED_CAST")
        return GetAll(interfaceName)[propertyName] as A
    }

    override fun <A : Any?> Set(interfaceName: String, propertyName: String, value: A) {
        if (interfaceName == PLAYER && propertyName == "Volume" && value is Number)
            action("volume", value.toDouble())
    }

    override fun GetAll(interfaceName: String): Map<String, Variant<*>> =
        when (interfaceName) {
            ROOT ->
                mapOf(
                    "CanQuit" to Variant(false),
                    "CanRaise" to Variant(false),
                    "HasTrackList" to Variant(false),
                    "Identity" to Variant("Sparrow"),
                    "DesktopEntry" to Variant("Sparrow"),
                    "SupportedUriSchemes" to Variant(arrayOf("sparrow"), "as"),
                    "SupportedMimeTypes" to Variant(emptyArray<String>(), "as"),
                )
            PLAYER -> playerProperties(state)
            else -> emptyMap()
        }

    private fun playerProperties(s: MediaState): Map<String, Variant<*>> {
        val metadata = linkedMapOf<String, Variant<*>>("mpris:trackid" to Variant(s.trackPath))
        s.track?.let { t ->
            metadata["xesam:title"] = Variant(t.title)
            metadata["xesam:artist"] = Variant(arrayOf(t.artist), "as")
            metadata["xesam:album"] = Variant(t.album)
            metadata["mpris:length"] = Variant(t.duration.toLong() * 1_000_000)
            if (s.art.isNotBlank()) metadata["mpris:artUrl"] = Variant(s.art)
        }
        return mapOf(
            "PlaybackStatus" to
                Variant(if (s.track == null) "Stopped" else if (s.playing) "Playing" else "Paused"),
            "Metadata" to Variant(metadata, "a{sv}"),
            "Position" to Variant(s.position * 1000),
            "Rate" to Variant(1.0),
            "MinimumRate" to Variant(1.0),
            "MaximumRate" to Variant(1.0),
            "CanGoNext" to Variant(s.next),
            "CanGoPrevious" to Variant(s.previous),
            "CanPlay" to Variant(s.track != null || s.instantPlay),
            "CanPause" to Variant(s.track != null),
            "CanSeek" to Variant(s.track != null),
            "CanControl" to Variant(true),
            "Volume" to Variant(s.volume / 100.0),
        )
    }

    fun update(
        track: Track?,
        playing: Boolean,
        position: Long,
        next: Boolean,
        previous: Boolean,
        volume: Int,
        art: String,
        instantPlay: Boolean = false,
    ) {
        val old = state
        val new = MediaState(track, playing, position, next, previous, volume, art, instantPlay)
        state = new
        if (old.copy(position = 0) != new.copy(position = 0)) {
            val properties = playerProperties(new).filterKeys { it != "Position" }
            runCatching {
                bus.sendMessage(
                    Properties.PropertiesChanged(OBJECT, PLAYER, properties, emptyList())
                )
            }
        }
    }

    override fun close() {
        runCatching { bus.releaseBusName(name) }
        bus.close()
    }
}

private fun mprisArtworkDirectory(): Path =
    (System.getenv("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() }?.let(Path::of)?.takeIf { it.isAbsolute }
        ?: Path.of(System.getProperty("user.home"), ".cache")).resolve("sparrow-player/mpris")

/** Keep the file readable by the media controls for as long as its URL is published. */
internal suspend fun withMprisArtwork(
    bytes: ByteArray,
    directory: Path = mprisArtworkDirectory(),
    publish: suspend (String) -> Unit,
) {
    var file: Path? = null
    try {
        val url = try {
            withContext(Dispatchers.IO) {
                val jpeg = bytes.size > 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte()
                Files.createDirectories(
                    directory,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")),
                )
                val output = Files.createTempFile(directory, "sparrow-mpris-", if (jpeg) ".jpg" else ".png")
                file = output
                Files.write(output, bytes).toUri().toString()
            }
        } catch (_: IOException) {
            return
        } catch (_: SecurityException) {
            return
        }
        publish(url)
    } finally {
        file?.let {
            withContext(NonCancellable + Dispatchers.IO) { runCatching { Files.deleteIfExists(it) } }
        }
    }
}

@Composable
internal fun SystemMediaSession(controller: PlayerController) {
    val scope = rememberCoroutineScope()
    val service = remember {
        runCatching {
            MprisService { action, value ->
                scope.launch {
                    if (action.startsWith("sparrow:mix:")) controller.launchMix(action.substringAfterLast(':'))
                    else mediaAction(controller, action, value)
                }
            }
        }
            .getOrNull()
    }
    val track = controller.current
    var art by remember(track?.id, track?.coverArt) { mutableStateOf("") }
    LaunchedEffect(service, track?.id, track?.coverArt, controller.offline) {
        art = ""
        if (service == null) return@LaunchedEffect
        val bytes = track?.let { systemArtwork(controller, it) } ?: return@LaunchedEffect
        withMprisArtwork(bytes) { url ->
            art = url
            awaitCancellation()
        }
    }
    DisposableEffect(service) { onDispose { runCatching { service?.close() } } }
    LaunchedEffect(controller, service, track?.id, track?.coverArt) {
        snapshotFlow {
            MediaState(
                controller.current?.let { current ->
                    current.copy(artist = current.displayArtist(controller.music.preferences.romanizedArtists))
                },
                controller.playing,
                controller.position,
                controller.index < controller.queue.lastIndex || controller.repeatMode == 1,
                controller.current != null,
                controller.volume,
                art,
                controller.music.preferences.playWhenEmpty && !controller.restoring &&
                    (controller.queueRadioAvailable || controller.music.library.copies.isNotEmpty()),
            )
        }
            .collect { state ->
                service?.update(
                    state.track,
                    state.playing,
                    state.position,
                    state.next,
                    state.previous,
                    state.volume,
                    state.art,
                    state.instantPlay,
                )
            }
    }
}
