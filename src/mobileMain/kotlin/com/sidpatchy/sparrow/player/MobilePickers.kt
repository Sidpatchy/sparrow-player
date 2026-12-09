package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.extensions.PlexImportStatus
import com.sidpatchy.sparrow.extensions.SparrowClient
import io.github.vinceglb.filekit.*
import io.github.vinceglb.filekit.dialogs.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.http.content.OutgoingContent
import io.ktor.utils.io.*
import kotlin.io.encoding.Base64
import kotlinx.coroutines.*
import kotlinx.io.buffered
import kotlinx.io.readByteArray

internal actual suspend fun chooseArtistPortrait(): String? {
    val file = FileKit.openFilePicker(FileKitType.Image) ?: return null
    return withContext(Dispatchers.IO) {
        file.withScopedAccess {
            val bytes =
                file.source().buffered().use { source ->
                    require(!source.request(512L * 1024 + 1)) {
                        "Choose an image smaller than 512 KB"
                    }
                    source.readByteArray()
                }
            require(bytes.isNotEmpty()) { "Choose a non-empty image" }
            Base64.encode(bytes)
        }
    }
}

internal actual suspend fun uploadLocalPlexSnapshot(
    api: SparrowClient,
    source: String,
): PlexImportStatus? {
    val file = FileKit.openFilePicker() ?: return null
    return withContext(Dispatchers.IO) {
        file.withScopedAccess {
            val length = file.size()
            require(length in 1..(8L * 1024 * 1024 * 1024)) {
                "Choose a snapshot no larger than 8 GiB"
            }
            val response =
                api.subsonic.http.post(api.plexUploadUrl(source)) {
                    parameter("filename", file.name)
                    with(api.subsonic) { authenticate() }
                    setBody(
                        object : OutgoingContent.WriteChannelContent() {
                            override val contentLength = length
                            override val contentType = ContentType.Application.OctetStream

                            override suspend fun writeTo(channel: ByteWriteChannel) {
                                file.source().buffered().use { input ->
                                    val bytes = ByteArray(64 * 1024)
                                    while (!input.exhausted()) {
                                        val count = input.readAtMostTo(bytes)
                                        channel.writeFully(bytes, 0, count)
                                    }
                                }
                            }
                        }
                    )
                }
            check(response.status.isSuccess()) { "Upload failed (HTTP ${response.status.value})" }
            api.decodePlexUpload(response.bodyAsText())
        }
    }
}
