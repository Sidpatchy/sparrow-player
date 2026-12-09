package com.sidpatchy.sparrow.player

import java.awt.EventQueue
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.util.Base64
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal actual suspend fun chooseArtistPortrait(): String? {
    val file =
        suspendCancellableCoroutine<File?> { continuation ->
            EventQueue.invokeLater {
                val dialog = FileDialog(null as Frame?, "Choose artist portrait", FileDialog.LOAD)
                dialog.isVisible = true
                val selected = dialog.files.firstOrNull()
                dialog.dispose()
                if (continuation.isActive) continuation.resume(selected)
            }
        } ?: return null
    return withContext(Dispatchers.IO) {
        require(file.length() in 1..(512 * 1024)) { "Choose an image smaller than 512 KB" }
        Base64.getEncoder().encodeToString(file.readBytes())
    }
}
