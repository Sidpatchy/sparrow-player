package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.extensions.PlexImportStatus
import com.sidpatchy.sparrow.extensions.SparrowClient
import com.sidpatchy.sparrow.opensubsonic.Credentials
import java.awt.EventQueue
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine

internal actual suspend fun uploadLocalPlexSnapshot(
    api: SparrowClient,
    source: String,
): PlexImportStatus? {
    val file =
        suspendCancellableCoroutine<File?> { continuation ->
            EventQueue.invokeLater {
                val dialog = FileDialog(null as Frame?, "Choose Plex database", FileDialog.LOAD)
                dialog.isVisible = true
                val selected = dialog.files.firstOrNull()
                dialog.dispose()
                if (continuation.isActive) continuation.resume(selected)
            }
        } ?: return null
    require(file.isFile && File("${file.path}-wal").length() == 0L) {
        "Choose a standalone Plex backup without an active WAL"
    }
    require(file.length() in 1..(8L * 1024 * 1024 * 1024)) {
        "Choose a snapshot no larger than 8 GiB"
    }
    val url =
        api.plexUploadUrl(source) + "&filename=" + URLEncoder.encode(file.name, Charsets.UTF_8)
    return runInterruptible(Dispatchers.IO) {
        val request =
            HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/octet-stream")
                .POST(HttpRequest.BodyPublishers.ofFile(file.toPath()))
        (api.subsonic.credentials as? Credentials.Bearer)?.let {
            request.header("Authorization", "Bearer ${it.token}")
        }
        val response =
            HttpClient.newHttpClient().use {
                it.send(request.build(), HttpResponse.BodyHandlers.ofString())
            }
        require(response.statusCode() in 200..299) {
            "Upload failed (HTTP ${response.statusCode()})"
        }
        api.decodePlexUpload(response.body())
    }
}
