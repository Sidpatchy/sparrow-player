package com.sidpatchy.sparrow.player

import com.sidpatchy.sparrow.opensubsonic.OpenSubsonicClient
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.utils.io.*
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import okio.FileSystem
import okio.Path
import okio.buffer
import okio.use

private val files = FileSystem.SYSTEM
private val strongTag = Regex("\"[!#-~]{1,256}\"")
private val Path.partial get() = requireNotNull(parent) / "$name.part"
private val Path.validator get() = requireNotNull(parent) / "$name.etag"

internal fun discardPartialAudio(file: Path) {
    files.delete(file.validator)
    files.delete(file.partial)
}

/** Runs on the platform IO dispatcher. Only a complete response replaces playable audio. */
internal suspend fun fetchAudio(
    file: Path,
    client: OpenSubsonicClient,
    url: String,
    progress: ((Long, Long?) -> Unit)?,
): Long {
    val temp = requireNotNull(file.parent) / "${Uuid.random()}.part"
    val offset = if (progress != null) files.metadataOrNull(file.partial)?.size ?: 0 else 0
    val validator = if (offset > 0 && files.exists(file.validator))
        files.read(file.validator) { readUtf8() }.takeIf(strongTag::matches) else null
    var resumeTag: String? = null
    try {
        return withTransferProgress { heartbeat ->
            client.http.prepareGet(url) {
                with(client) { authenticate() }
                timeout { requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS }
                if (validator != null) {
                    header(HttpHeaders.Range, "bytes=$offset-")
                    header(HttpHeaders.IfRange, validator)
                }
            }.execute { response ->
                heartbeat()
                if (response.status.value == 429)
                    throw TransferDeferred(retryAfterMs(response.headers[HttpHeaders.RetryAfter]))
                val tag = response.headers[HttpHeaders.ETag]?.takeIf(strongTag::matches)
                val length = response.contentLength()
                var count = 0L
                if (response.status == HttpStatusCode.PartialContent) {
                    val range = response.headers[HttpHeaders.ContentRange]
                    val total = range?.substringAfterLast('/')?.toLongOrNull()
                    if (validator == null || tag != validator || total == null || total <= offset ||
                        range != "bytes $offset-${total - 1}/$total" || length != total - offset) {
                        if (validator != null) discardPartialAudio(file)
                        error("Mismatched download range")
                    }
                    count = offset
                } else {
                    if (response.status.value == 416 && validator != null) discardPartialAudio(file)
                    check(response.status == HttpStatusCode.OK) { "Download failed" }
                }
                val type = response.contentType()
                check(type?.contentType == "audio" || type?.contentType == "application" &&
                    type.contentSubtype !in setOf("json", "xml")) { "Download failed" }
                val total = length?.plus(count)
                if (count > 0) files.atomicMove(file.partial, temp)
                if (progress != null) {
                    // A full 200 after If-Range replaces the old representation from byte zero.
                    discardPartialAudio(file)
                    if (length != null && response.headers[HttpHeaders.AcceptRanges] == "bytes") resumeTag = tag
                }
                progress?.invoke(count, total)
                val channel = response.bodyAsChannel()
                val bytes = ByteArray(64 * 1024)
                files.appendingSink(temp).buffer().use { sink ->
                    while (true) {
                        val n = channel.readAvailable(bytes)
                        if (n < 0) break
                        if (n == 0) continue
                        heartbeat()
                        sink.write(bytes, 0, n)
                        count += n
                        progress?.invoke(count, total)
                    }
                }
                check(count > 0 && (total == null || count == total)) { "Incomplete download" }
                currentCoroutineContext().ensureActive()
                files.atomicMove(temp, file)
                count
            }
        }
    } finally {
        // Publish only closed partial files. A cancelled writer can never append to a retry.
        try {
            val tag = resumeTag
            if (tag != null && (files.metadataOrNull(temp)?.size ?: 0) > 0) {
                files.atomicMove(temp, file.partial)
                files.write(file.validator) { writeUtf8(tag) }
            }
        } finally {
            files.delete(temp)
        }
    }
}
