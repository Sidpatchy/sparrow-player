package com.sidpatchy.sparrow.player

import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable

/** Native web controls must share the lifetime and stacking order of their Compose modal. */
@Composable internal expect fun TextEntryModal(content: @Composable () -> Unit)

@Composable
internal fun SparrowAlertDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
) {
    TextEntryModal {
        AlertDialog(
            onDismissRequest = onDismissRequest,
            title = title,
            text = text,
            confirmButton = confirmButton,
            dismissButton = dismissButton,
        )
    }
}
