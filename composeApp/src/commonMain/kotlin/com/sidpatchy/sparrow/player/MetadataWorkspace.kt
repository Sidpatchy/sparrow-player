package com.sidpatchy.sparrow.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sidpatchy.sparrow.extensions.*
import com.sidpatchy.sparrow.opensubsonic.Album
import com.sidpatchy.sparrow.opensubsonic.ArtworkSourceLink
import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import com.sidpatchy.sparrow.opensubsonic.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.decodeToImageBitmap
import kotlin.io.encoding.Base64

internal fun Album.metadataTarget(page: MetadataPage = MetadataPage.Details, trackId: String? = null) =
    MetadataTarget("edition", id, name, artist, coverArt, page, trackId)

internal fun Track.metadataTarget(page: MetadataPage = MetadataPage.Details) =
    MetadataTarget("track", id, title, artist, coverArt, page, duration = duration)

internal const val MetadataImageLimit = 12 * 1024 * 1024
internal expect suspend fun chooseMetadataImage(): ByteArray?

private val labels = linkedMapOf(
    "name" to "Name", "romanizedName" to "Romanized name", "title" to "Title",
    "albumArtist" to "Album artist", "artist" to "Track artist",
    "originalYear" to "Original release year", "releaseTypes" to "Album type",
    "label" to "Version name", "year" to "Year of this version", "genre" to "Genre",
    "disc" to "Disc number", "position" to "Track number",
)
private val numericFields = setOf("originalYear", "year", "disc", "position")
private val requiredFields = setOf("name", "title", "albumArtist", "artist", "label", "romanizedName")
private val albumTypes = listOf("Album", "EP", "Single", "Compilation", "Live", "Soundtrack", "Remix", "Other")

private sealed interface ArtworkDraft {
    data class Upload(val bytes: ByteArray, val image: ImageBitmap) : ArtworkDraft
    data class Online(val option: ArtworkOption) : ArtworkDraft
    data object Restore : ArtworkDraft
}

private fun pixels(width: Int?, height: Int?): String? =
    if (width != null && width > 0 && height != null && height > 0) "$width × $height px" else null

internal val ArtworkOption.resolution: String?
    get() = pixels(width, height) ?: pixels(cachedWidth, cachedHeight)

internal val ArtworkOption.resolutionLabel: String
    get() = if (pixels(width, height) == null && pixels(cachedWidth, cachedHeight) != null) "Cached · $label" else label

internal val CatalogMetadata.currentOnlineArtwork: ArtworkOption?
    get() = if (uploadedArtwork || overridePortrait) null else
        artworkOptions.firstOrNull { it.current } ?: artworkOptions.firstOrNull { it.id == selectedArtwork }

internal val ArtworkOption.previewResolution: String?
    get() {
        val source = pixels(width, height)
        val cached = pixels(cachedWidth, cachedHeight)
        return when {
            source == null -> cached?.let { "Cached: $it" }
            cached == null || cached == source -> "Source: $source"
            else -> "Source: $source · Cached: $cached"
        }
    }

@Composable
internal fun MetadataEditorSheet(c: PlayerController, client: OpenSubsonicClient, target: MetadataTarget) {
    val api = remember(client) { SparrowClient(client) }
    val coroutine = rememberCoroutineScope()
    val modern = "sparrowMetadataEditor" in c.capabilities
    val albumEditor = target.scope == "edition"
    val artistEditor = target.scope == "artist"
    val artworkName = if (artistEditor) "portrait" else "cover"
    val metadata = remember(target) { mutableStateMapOf<Pair<String, String>, CatalogMetadata>() }
    val drafts = remember(target) { mutableStateMapOf<Pair<String, String>, MetadataEdit>() }
    val primaryKey = target.scope to target.id
    val data = metadata[primaryKey]
    var album by remember(target) { mutableStateOf<Album?>(null) }
    val groupId = data?.groupId ?: album?.sparrowAlbumGroupId
    val group = groupId?.let { metadata["release" to it] }
    var page by remember(target) { mutableStateOf(target.page) }
    var selectedTrack by remember(target) { mutableStateOf(target.trackId) }
    var matchTrack by remember(target) { mutableStateOf<String?>(null) }
    var artwork by remember(target) { mutableStateOf<ArtworkDraft?>(null) }
    var artworkLinks by remember(target) { mutableStateOf(emptyList<ArtworkSourceLink>()) }
    var settings by remember(target) { mutableStateOf(MetadataSettings()) }
    var tagPreview by remember(target) { mutableStateOf<Pair<String, TagPreview>?>(null) }
    var merge by remember(target) { mutableStateOf(false) }
    var discard by remember(target) { mutableStateOf(false) }
    var operation by remember(target) { mutableStateOf<String?>(null) }
    var error by remember(target) { mutableStateOf<String?>(null) }
    var status by remember(target) { mutableStateOf<String?>(null) }
    var loadAttempt by remember(target) { mutableIntStateOf(0) }
    var trackAttempt by remember(target) { mutableIntStateOf(0) }
    var trackError by remember(target) { mutableStateOf<String?>(null) }
    val dirty = drafts.isNotEmpty() || artwork != null
    val busy = operation != null

    fun accept(value: CatalogMetadata) { metadata[value.scope to value.id] = value }
    suspend fun load() {
        val current = api.metadata(target.scope, target.id)
        if (albumEditor) {
            album = client.album(target.id)
            (current.groupId ?: album?.sparrowAlbumGroupId)?.let { accept(api.metadata("release", it)) }
        }
        accept(current)
    }
    fun run(label: String, action: suspend () -> Unit) {
        if (operation != null) return
        operation = label
        error = null
        status = null
        coroutine.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Couldn't complete the request. Try again."
            } finally {
                operation = null
            }
        }
    }
    fun saveDetails() = run("Saving to library…") {
        val changes = drafts.values.toList()
        if (modern) {
            api.saveMetadata(changes).forEach(::accept)
            drafts.clear()
        } else {
            // Older servers can still edit each item through the original endpoint.
            for (change in changes) {
                accept(api.setMetadata(change.scope, change.id, change.fields, change.revert))
                drafts.remove(change.scope to change.id)
            }
        }
        status = "Saved to library"
        c.refreshMetadata(if (albumEditor) target.id else data?.albumId)
    }
    fun change(data: CatalogMetadata, field: String, text: String?, restore: Boolean) {
        status = null
        error = null
        val key = data.scope to data.id
        val previous = drafts[key] ?: MetadataEdit(data.scope, data.id)
        val original = data.fields.getValue(field)
        val fields = previous.fields - field
        val reverts = previous.revert - field
        val next = when {
            restore && original.override != null -> previous.copy(fields = fields, revert = reverts + field)
            text != null && text != original.effective.orEmpty() ->
                previous.copy(fields = fields + (field to text), revert = reverts)
            else -> previous.copy(fields = fields, revert = reverts)
        }
        if (next.fields.isEmpty() && next.revert.isEmpty()) drafts.remove(key) else drafts[key] = next
    }

    val findingPortraits = c.findingArtistPortraits
    LaunchedEffect(target, client, loadAttempt, artistEditor && findingPortraits) {
        // A scan can finish with this editor open. Reload its choices without
        // resetting a draft or interrupting a file chooser or save in progress.
        if (operation != null) snapshotFlow { operation }.first { it == null }
        operation = "Loading library details…"
        if (metadata[primaryKey] == null) error = null
        try {
            load()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Couldn't load library details"
        } finally {
            operation = null
        }
    }
    LaunchedEffect(client, target) {
        try {
            settings = api.metadataSettings()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // File write-back is optional; the catalog editor remains available.
        }
    }
    LaunchedEffect(selectedTrack, trackAttempt) {
        trackError = null
        val id = selectedTrack ?: return@LaunchedEffect
        if (metadata["track" to id] == null) {
            try { accept(api.metadata("track", id)) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { trackError = e.message ?: "Couldn't load track details" }
        }
    }
    if (merge) {
        ArtistMergeSheet(c, client, target.id) { merge = false }
        return
    }

    val cover = if (modern && data != null) data.coverArt else album?.coverArt ?: target.coverArt
    val title = when {
        albumEditor -> group?.fields?.get("title")?.effective
        artistEditor -> data?.fields?.get("name")?.effective
        else -> data?.fields?.get("title")?.effective
    } ?: target.title
    val subtitle = if (albumEditor) group?.fields?.get("albumArtist")?.effective ?: target.subtitle
        else target.subtitle
    val pages = buildList {
        add(MetadataPage.Details to "Details")
        if (albumEditor) add(MetadataPage.Tracks to "Tracks")
        if (albumEditor || artistEditor) add(MetadataPage.Artwork to if (artistEditor) "Portrait" else "Cover")
        if (modern) add(MetadataPage.Match to "Match")
    }
    val valid = drafts.values.all { draft -> draft.fields.all { (field, text) -> fieldError(field, text) == null } }
    val version = data?.fields?.get("label")?.effective.orEmpty()
    val scopeLabel = if (data?.versions.orZero() > 1 && version.isNotBlank()) "This version · $version" else null
    val editorScroll = rememberScrollState()
    // The header and save bar stay pinned. On a phone in landscape, keep the
    // title on the tab row so both images and their dimensions still fit.
    val window = LocalWindowInfo.current.containerDpSize
    val compactArtwork = page == MetadataPage.Artwork && window.width >= 480.dp && window.height < 500.dp

    fun previewArtwork(draft: ArtworkDraft?) {
        artwork = draft
        status = null
        error = null
        // A choice can be several screens below the comparison. Return to it
        // on every tap, including another tap on the same image.
        if (draft != null) coroutine.launch {
            withFrameNanos { }
            editorScroll.scrollTo(0)
        }
    }

    ContextSheet(
        title,
        {
            if (!busy) when {
                discard -> discard = false
                tagPreview != null -> tagPreview = null
                dirty -> discard = true
                else -> c.metadataTarget = null
            }
        },
        expanded = true,
        scrollState = editorScroll,
        header = {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = if (compactArtwork) 0.dp else 12.dp)) {
                if (!compactArtwork) Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Art(client, cover, Modifier.size(58.dp).clip(RoundedCornerShape(6.dp)), person = artistEditor)
                    Column(Modifier.weight(1f)) {
                        Text(
                            when { artistEditor -> "EDIT ARTIST"; albumEditor -> "EDIT ALBUM"; else -> "EDIT TRACK" },
                            color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Medium,
                        )
                        Text(title, fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (subtitle.isNotBlank()) Text(subtitle, fontSize = 13.sp, color = Muted, maxLines = 1)
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = if (compactArtwork) 0.dp else 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (compactArtwork) Text(title, Modifier.weight(1.5f), fontSize = 15.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    for ((tab, name) in pages)
                        TextButton(
                            { page = tab; if (tab == MetadataPage.Match) matchTrack = null },
                            Modifier.weight(1f),
                            enabled = !busy && !discard && tagPreview == null,
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                        ) { Text(name, color = if (page == tab) TextPrimary else Muted,
                            fontWeight = if (page == tab) FontWeight.Bold else FontWeight.Normal) }
                }
            }
        },
        footer = {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)) {
                operation?.let {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(it, color = Muted, fontSize = 13.sp)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
                status?.let { Text(it, color = TextPrimary, fontSize = 13.sp) }
                val filePreview = tagPreview
                if (discard) {
                    Text("Discard unsaved changes?", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FlatButton("Keep editing", { discard = false }, Modifier.weight(1f), primary = true)
                        FlatButton("Discard changes", { c.metadataTarget = null }, Modifier.weight(1f))
                    }
                } else if (filePreview != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FlatButton("Back", { tagPreview = null }, Modifier.weight(1f), enabled = !busy)
                        FlatButton("Write tags", {
                            run("Writing saved tags…") {
                                val (id, preview) = filePreview
                                api.writeTags(id, preview.token)
                                tagPreview = null
                                accept(api.metadata("track", id))
                                status = "Tags written to file"
                                c.refreshMetadata(if (albumEditor) target.id else data?.albumId)
                            }
                        }, Modifier.weight(1f), enabled = !busy, primary = true)
                    }
                } else if (page == MetadataPage.Artwork && artwork != null && data != null) {
                    FlatButton(
                        if (artwork == ArtworkDraft.Restore) "Restore original $artworkName" else "Save $artworkName",
                        {
                            val pending = artwork ?: return@FlatButton
                            run("Saving $artworkName…") {
                                val saved = when (pending) {
                                    is ArtworkDraft.Upload -> if (modern)
                                        api.uploadArtwork(data.scope, data.id, pending.bytes)
                                    else api.setMetadata(data.scope, data.id, portrait = Base64.encode(pending.bytes))
                                    is ArtworkDraft.Online -> api.setMetadata(data.scope, data.id, artworkOption = pending.option.id)
                                    ArtworkDraft.Restore -> api.setMetadata(data.scope, data.id,
                                        revertPortrait = artistEditor, revertArtwork = true)
                                }
                                accept(saved)
                                artwork = null
                                status = "${artworkName.replaceFirstChar { it.uppercase() }} saved to library"
                                c.refreshMetadata(if (albumEditor) target.id else null)
                                if (!modern && albumEditor) album = client.album(target.id)
                            }
                        },
                        Modifier.fillMaxWidth(),
                        enabled = !busy,
                        primary = true,
                    )
                } else if (drafts.isNotEmpty()) {
                    FlatButton(if (drafts.size == 1) "Save to library" else "Save ${drafts.size} edited items",
                        ::saveDetails, Modifier.fillMaxWidth(), enabled = !busy && valid, primary = true)
                    if (!valid) Text("Correct the highlighted fields before saving.", color = Muted, fontSize = 12.sp)
                }
            }
        },
    ) {
        if (data == null) {
            if (!busy) FlatButton("Retry loading", { loadAttempt++ }, Modifier.fillMaxWidth().padding(18.dp))
            return@ContextSheet
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            val filePreview = tagPreview?.second
            if (filePreview != null) {
                MetadataSection("Write tags to music file?", "This replaces tags in the indexed file below.") {
                    Text(filePreview.path, fontSize = 12.sp)
                    for ((field, value) in filePreview.fields)
                        Text("${labels[field] ?: field}: ${filePreview.before[field].orEmpty()} → $value", fontSize = 13.sp)
                }
                return@Column
            }
            @Composable
            fun Fields(item: CatalogMetadata, keys: List<String>) {
                MetadataFields(item, keys, drafts[item.scope to item.id], !busy,
                    { name, value -> change(item, name, value, false) },
                    { name -> change(item, name, null, true) })
            }
            @Composable
            fun FileTags(item: CatalogMetadata) {
                if (settings.writeback && item.fields.values.any { it.override != null }) {
                    TextButton({ run("Preparing file tag preview…") { tagPreview = item.id to api.tagPreview(item.id) } },
                        enabled = !busy && drafts[item.scope to item.id] == null) { Text("Write saved tags to file…") }
                }
            }
            when (page) {
                MetadataPage.Details -> {
                    if (albumEditor) {
                        group?.let {
                            MetadataSection(
                                "Album details",
                                if (data.versions > 1) "Applies to all ${data.versions} versions of this album" else null,
                            ) { Fields(it, listOf("title", "albumArtist", "originalYear", "releaseTypes")) }
                        }
                        MetadataSection(if (data.versions > 1) "This version" else "Version details", scopeLabel) {
                            Fields(data, listOf("label", "year"))
                        }
                    } else {
                        MetadataSection(if (artistEditor) "Artist details" else "Track details") {
                            Fields(data, if (artistEditor) listOf("name", "romanizedName")
                                else listOf("title", "artist", "genre", "disc", "position"))
                        }
                        if (artistEditor && "sparrowArtistMerge" in c.capabilities)
                            TextButton({ merge = true }, enabled = !busy && !dirty) { Text("Merge duplicate artists…") }
                        if (!artistEditor) FileTags(data)
                    }
                    Text("Changes are saved in Sparrow. Your music files stay as they are.", color = Muted, fontSize = 13.sp)
                }
                MetadataPage.Tracks -> {
                    val songs = album?.song.orEmpty()
                    val current = songs.firstOrNull { it.id == selectedTrack }
                    TrackWorkspace(songs, current, drafts.keys.filter { it.first == "track" }.map { it.second }.toSet(),
                        !busy, { selectedTrack = it }) {
                        val track = current?.let { metadata["track" to it.id] }
                        if (track != null) {
                            Fields(track, listOf("title", "artist", "genre", "disc", "position"))
                            if (modern) TextButton({
                                matchTrack = track.id
                                page = MetadataPage.Match
                            }, enabled = !busy) { Text("Fix track match…") }
                            FileTags(track)
                        } else if (trackError != null) {
                            Text(trackError.orEmpty(), color = MaterialTheme.colorScheme.error)
                            TextButton({ trackAttempt++ }) { Text("Retry") }
                        } else Text("Loading track details…", color = Muted)
                    }
                }
                MetadataPage.Artwork -> {
                    val expandedSearch = "sparrowArtworkSources" in c.capabilities
                    val searchLabel = "Looking for online artwork…"
                    MetadataArtwork(
                        client, data, cover, artworkName, scopeLabel, artwork, busy,
                        compact = compactArtwork,
                        canUpload = modern || artistEditor,
                        canSearch = "sparrowOnlineArtwork" in c.capabilities,
                        canUseBandcamp = expandedSearch && albumEditor,
                        findingPortraits = findingPortraits,
                        searching = operation == searchLabel,
                        links = artworkLinks,
                        choose = {
                            run("Opening image picker…") {
                                chooseMetadataImage()?.let { bytes ->
                                    if (!modern) require(bytes.size <= 512 * 1024) { "This server supports uploads up to 512 KB" }
                                    val bitmap = withContext(Dispatchers.Default) { bytes.decodeToImageBitmap() }
                                    previewArtwork(ArtworkDraft.Upload(bytes, bitmap))
                                }
                            }
                        },
                        search = { bandcamp ->
                            run(searchLabel) {
                                artworkLinks = emptyList()
                                var scan = if (expandedSearch) api.findArtwork(data.scope, data.id, bandcamp)
                                    else api.refreshMetadata(data.scope, data.id)
                                val startedAt = scan.startedAt
                                while (scan.scanning) {
                                    delay(1200)
                                    scan = if (expandedSearch) api.scanReport() else client.scanStatus()
                                    if (scan.startedAt != startedAt && startedAt != 0L) break
                                    if (expandedSearch) {
                                        artworkLinks = scan.artworkLinks
                                        accept(api.metadata(data.scope, data.id))
                                    }
                                }
                                val loaded = api.metadata(data.scope, data.id)
                                accept(loaded)
                                val sameSearch = scan.startedAt == startedAt || startedAt == 0L
                                if (sameSearch) artworkLinks = scan.artworkLinks
                                val issues = if (sameSearch && expandedSearch) scan.issues.map { it.reason }.distinct()
                                    else emptyList()
                                val guidance = when {
                                    loaded.artworkOptions.isNotEmpty() ->
                                        if (artwork == null) "Select an image to preview it." else null
                                    issues.isNotEmpty() -> "No choices found from the sources that responded."
                                    bandcamp != null -> "This page didn’t provide matching artwork for this release."
                                    else -> "No matching artwork found. You can still choose an image."
                                }
                                status = if (issues.isNotEmpty()) {
                                    listOfNotNull(guidance, issues.joinToString("; ", postfix = ".")).joinToString(" ")
                                } else scan.error ?: guidance
                            }
                        },
                        select = { previewArtwork(ArtworkDraft.Online(it)) },
                        restore = { previewArtwork(ArtworkDraft.Restore) },
                        clear = { previewArtwork(null) },
                    )
                }
                MetadataPage.Match -> {
                    val song = album?.song?.firstOrNull { it.id == matchTrack }
                    val matchData = song?.let { metadata["track" to it.id] } ?: data
                    if (song != null)
                        TextButton({ page = MetadataPage.Tracks; matchTrack = null }, enabled = !busy) { Text("Back to tracks") }
                    MetadataMatchEditor(
                        api, matchData, song?.title ?: title, song?.artist ?: subtitle,
                        if (song == null && albumEditor) album?.song.orEmpty() else emptyList(),
                        song?.duration ?: target.duration, busy, dirty, ::run,
                    ) { saved ->
                        accept(saved)
                        if (saved.scope == "edition") {
                            metadata.keys.filter { it.first == "track" }.forEach(metadata::remove)
                            trackAttempt++
                            load()
                        }
                        status = if (saved.matchStatus == "unmatched") "Online match removed" else "Match updated"
                        c.refreshMetadata(if (albumEditor) target.id else saved.albumId)
                    }
                }
            }
        }
    }

}

private fun Int?.orZero() = this ?: 0

private fun fieldError(field: String, value: String): String? =
    when {
        field in requiredFields && value.isBlank() -> "A value is required"
        field in numericFields && !(value.isBlank() && field in setOf("year", "originalYear")) &&
            (value.toIntOrNull() ?: 0) !in 1..9999 -> "Enter a number from 1 to 9999"
        value.length > 4096 -> "This value is too long"
        else -> null
    }

@Composable
internal fun MetadataSection(title: String?, subtitle: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = .055f)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (title != null) Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        subtitle?.let { Text(it, color = Muted, fontSize = 12.sp) }
        content()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MetadataFields(
    item: CatalogMetadata, keys: List<String>, draft: MetadataEdit?, enabled: Boolean,
    change: (String, String) -> Unit, restore: (String) -> Unit,
) {
    for (field in keys) {
        val original = item.fields[field] ?: continue
        val reverting = field in draft?.revert.orEmpty()
        val value = draft?.fields?.get(field) ?: if (reverting) original.detected.orEmpty() else original.effective.orEmpty()
        val changed = field in draft?.fields.orEmpty() || reverting
        val supporting = when {
            changed && fieldError(field, value) != null -> fieldError(field, value)
            reverting -> "Original value will be restored on save"
            value != original.detected.orEmpty() -> "Original: ${original.detected?.takeIf { it.isNotEmpty() } ?: "Not set"}"
            else -> null
        }
        if (field == "releaseTypes") {
            val selected = value.split(';').filter { it.isNotBlank() }.toSet()
            Text("Album type", fontSize = 13.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (type in (albumTypes + selected).distinct())
                    FilterChip(type in selected, {
                        change(field, (if (type in selected) selected - type else selected + type).joinToString(";"))
                    }, label = { Text(type) }, enabled = enabled)
            }
            supporting?.let { Text(it, color = Muted, fontSize = 12.sp) }
        } else {
            SparrowTextField(
                "metadata-${item.scope}-${item.id}-$field", value, { change(field, it) },
                labels.getValue(field), Modifier.fillMaxWidth(),
                kind = if (field in numericFields) TextEntryKind.Number else TextEntryKind.Text,
                enabled = enabled,
                supportingText = supporting,
            )
        }
        if (!reverting && original.override != null)
            TextButton({ restore(field) }, enabled = enabled) { Text("Restore original ${labels.getValue(field).lowercase()}") }
    }
}

@Composable
private fun TrackWorkspace(
    tracks: List<Track>, selected: Track?, edited: Set<String>, enabled: Boolean,
    select: (String?) -> Unit, form: @Composable () -> Unit,
) {
    val index = tracks.indexOfFirst { it.id == selected?.id }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 670.dp
        @Composable
        fun TrackList(modifier: Modifier) {
            LazyColumn(modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                items(tracks, key = { it.id }) { track ->
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(7.dp))
                            .background(Color.White.copy(alpha = if (track.id == selected?.id) .13f else .04f))
                            .clickable(enabled = enabled, role = Role.Button) { select(track.id) }
                            .padding(10.dp),
                    ) {
                        Text("${track.track.takeIf { it > 0 }?.let { "$it. " }.orEmpty()}${track.title}",
                            maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                        Text(listOfNotNull("Disc ${track.discNumber.coerceAtLeast(1)}",
                            if (track.id in edited) "Unsaved" else null).joinToString(" · "), fontSize = 11.sp, color = Muted)
                    }
                }
            }
        }
        @Composable
        fun TrackForm(modifier: Modifier) {
            Column(modifier, verticalArrangement = Arrangement.spacedBy(9.dp)) {
                if (selected == null) {
                    Text("Choose a track to edit it.", color = Muted)
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton({ select(tracks.getOrNull(index - 1)?.id) }, enabled = enabled && index > 0) { Text("Previous") }
                        Text("${index + 1} of ${tracks.size}", color = Muted, fontSize = 12.sp)
                        TextButton({ select(tracks.getOrNull(index + 1)?.id) }, enabled = enabled && index < tracks.lastIndex) { Text("Next") }
                    }
                    MetadataSection(selected.title, "Changes affect only this track") { form() }
                }
            }
        }
        when {
            tracks.isEmpty() -> Text("No tracks in this album.", color = Muted)
            wide -> Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                TrackList(Modifier.width(232.dp))
                TrackForm(Modifier.weight(1f))
            }
            selected == null -> TrackList(Modifier.fillMaxWidth())
            else -> Column {
                TextButton({ select(null) }, enabled = enabled) { Text("Back to tracklist") }
                TrackForm(Modifier.fillMaxWidth())
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MetadataArtwork(
    client: OpenSubsonicClient, data: CatalogMetadata, cover: String?, name: String,
    scope: String?, draft: ArtworkDraft?, busy: Boolean, compact: Boolean, canUpload: Boolean, canSearch: Boolean,
    canUseBandcamp: Boolean, findingPortraits: Boolean, searching: Boolean, links: List<ArtworkSourceLink>,
    choose: () -> Unit, search: (String?) -> Unit, select: (ArtworkOption) -> Unit, restore: () -> Unit, clear: () -> Unit,
) {
    var showBandcamp by remember(data.id) { mutableStateOf(false) }
    var bandcampUrl by remember(data.id) { mutableStateOf("") }
    val uriHandler = LocalUriHandler.current
    val preview = (draft as? ArtworkDraft.Online)?.option?.let { selected ->
        // A search can fill in source dimensions after a cached choice was selected.
        data.artworkOptions.firstOrNull { it.id == selected.id } ?: selected
    }
    val current = data.currentOnlineArtwork
    val artist = data.scope == "artist"
    MetadataSection(if (compact) null else "Change $name", scope) {
        @Composable
        fun Controls(modifier: Modifier) {
            Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                (if (draft == null) current else preview)?.previewResolution?.let {
                    // On narrow screens wrap between sizes, keeping each dimension with its unit.
                    val sizes = it.split(" · ").joinToString(" · ") { size -> size.replace(' ', '\u00a0') }
                    Text(sizes, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (canUpload) FlatButton("Choose image…", choose, enabled = !busy, primary = true)
                    if (canSearch) FlatButton("Search online", { search(null) }, enabled = !busy && !findingPortraits)
                    if (canUseBandcamp) FlatButton("Use Bandcamp link", { showBandcamp = !showBandcamp },
                        enabled = !busy && !findingPortraits)
                    // The footer becomes the confirmation button while restoring.
                    if (draft != ArtworkDraft.Restore && (data.uploadedArtwork || data.overridePortrait || data.selectedArtwork != null))
                        FlatButton("Restore original $name", restore, enabled = !busy)
                    if (draft != null) TextButton(clear, enabled = !busy) { Text("Cancel preview") }
                }
                if (findingPortraits) Text("Finding missing artist portraits…", color = Muted, fontSize = 12.sp)
                if (canUpload) Text("JPEG, PNG or GIF · up to 12 MB · saved to Sparrow only", color = Muted, fontSize = 12.sp)
                else Text("Update your Sparrow server to upload an album cover.", color = Muted, fontSize = 13.sp)
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val gap = 14.dp
            val edge = minOf(if (compact) 88.dp else 116.dp, ((maxWidth - gap) / 2).coerceAtLeast(1.dp))
            val frames = if (draft == null) 1 else 2
            val sideBySide = maxWidth >= (edge + gap) * frames + 160.dp
            // Keep the first resolutions visible on phones. Move the controls below
            // the comparison when there isn't room for them alongside the images.
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalAlignment = if (compact) Alignment.Top else Alignment.CenterVertically) {
                    val frame = Modifier.size(edge).clip(if (artist) CircleShape else RoundedCornerShape(7.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Current", fontSize = 12.sp, color = Muted)
                        Art(client, cover, frame, person = artist)
                    }
                    if (draft != null) Column(Modifier.width(edge), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Preview", fontSize = 12.sp, color = Muted)
                        when (draft) {
                            is ArtworkDraft.Upload -> Image(draft.image, "New $name", frame, contentScale = ContentScale.Crop)
                            is ArtworkDraft.Online -> Art(client, draft.option.coverArt, frame, person = artist,
                                description = "New $name")
                            ArtworkDraft.Restore -> Text("Use the original artwork again", fontSize = 13.sp)
                        }
                    }
                    if (sideBySide) Controls(Modifier.weight(1f))
                }
                if (!sideBySide) Controls(Modifier.fillMaxWidth())
            }
        }
        if (showBandcamp && canUseBandcamp) {
            SparrowTextField("artwork-bandcamp-url", bandcampUrl, { bandcampUrl = it }, "Bandcamp release URL",
                kind = TextEntryKind.Url, enabled = !busy)
            FlatButton("Check link", { search(bandcampUrl.trim()) },
                enabled = !busy && !findingPortraits && bandcampUrl.isNotBlank())
        }
    }
    if (data.artworkOptions.isNotEmpty()) MetadataSection("Online choices") {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val gap = 10.dp
            val columns = ((maxWidth + gap) / (118.dp + gap)).toInt().coerceIn(1, data.artworkOptions.size)
            val cardWidth = minOf(160.dp, (maxWidth + gap) / columns - gap)
            Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                for (row in data.artworkOptions.chunked(columns)) Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    for (option in row) key(option.id) {
                        ArtworkChoice(client, option, artist, current?.id == option.id, preview?.id == option.id,
                            !busy || searching, Modifier.width(cardWidth)) { select(option) }
                    }
                }
            }
        }
    }
    if (links.isNotEmpty()) MetadataSection("Linked sources", "Open the source in your browser") {
        for (link in links) {
            TextButton({ uriHandler.openUri(link.url) }) { Text(link.label) }
        }
    }
}

@Composable
private fun ArtworkChoice(
    client: OpenSubsonicClient, option: ArtworkOption, artist: Boolean, current: Boolean,
    selected: Boolean, enabled: Boolean, modifier: Modifier, select: () -> Unit,
) {
    val shape = RoundedCornerShape(7.dp)
    val outline = if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape) else Modifier
    Column(modifier.then(outline).clip(shape)
        .background(Color.White.copy(alpha = if (selected) .15f else .04f))
        .clickable(enabled = enabled, role = Role.Button, onClick = select).padding(7.dp)) {
        option.resolution?.let {
            Text(it, Modifier.padding(bottom = 5.dp), fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold)
        }
        // Show the whole source here. The preview above uses the library's crop.
        Art(client, option.coverArt, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(5.dp)),
            person = artist, contentScale = ContentScale.Fit)
        Spacer(Modifier.height(5.dp))
        if (current) Text("Current", color = MaterialTheme.colorScheme.primary, fontSize = 12.sp, lineHeight = 16.sp)
        Text(option.resolutionLabel, color = Muted, fontSize = 12.sp, lineHeight = 16.sp,
            maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}
