package com.sidpatchy.sparrow.player

import java.awt.EventQueue
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal actual suspend fun chooseMetadataImage(): ByteArray? {
    val file =
        suspendCancellableCoroutine<File?> { continuation ->
            EventQueue.invokeLater {
                val dialog = FileDialog(null as Frame?, "Choose artwork", FileDialog.LOAD)
                dialog.isVisible = true
                val selected = dialog.files.firstOrNull()
                dialog.dispose()
                if (continuation.isActive) continuation.resume(selected)
            }
        } ?: return null
    return withContext(Dispatchers.IO) {
        require(file.length() in 1..MetadataImageLimit.toLong()) { "Choose a non-empty image up to 12 MB" }
        file.inputStream().use { it.readNBytes(MetadataImageLimit + 1) }.also {
            require(it.size in 1..MetadataImageLimit) { "Choose a non-empty image up to 12 MB" }
        }
    }
}
