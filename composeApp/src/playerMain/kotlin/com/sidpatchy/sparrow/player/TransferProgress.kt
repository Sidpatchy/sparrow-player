package com.sidpatchy.sparrow.player

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal class TransferTimeout : IllegalStateException("Download made no progress")
internal class TransferDeferred(val retryAfterMs: Long) : IllegalStateException("Server deferred background transfer")

internal fun retryAfterMs(value: String?): Long =
    (value?.toLongOrNull()?.coerceIn(1, 60) ?: 5) * 1_000

/**
 * A complete song may take minutes on cellular. Require headers or new bytes within
 * each idle interval instead of imposing a deadline on the whole file.
 */
internal suspend fun <T> withTransferProgress(
    idleMs: Long = 30_000,
    transfer: suspend (() -> Unit) -> T,
): T = coroutineScope {
    val progress = Channel<Unit>(Channel.CONFLATED)
    val watchdog = launch {
        while (true) {
            if (withTimeoutOrNull(idleMs) { progress.receive() } == null) throw TransferTimeout()
        }
    }
    try {
        transfer { progress.trySend(Unit) }
    } finally {
        watchdog.cancel()
    }
}
