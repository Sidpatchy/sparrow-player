package com.sidpatchy.sparrow.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

internal enum class TextEntryKind {
    Text,
    Literal,
    Url,
    Email,
    Username,
    NewPassword,
    Token,
    Number,
    Search,
}

/** Keep field identity and input semantics shared across the platform-specific editors. */
internal expect class TextEntryFocus() {
    fun requestFocus()
}

@Composable
internal expect fun SparrowTextField(
    field: String,
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    kind: TextEntryKind = TextEntryKind.Text,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = 6,
    placeholder: String = "",
    supportingText: String? = null,
    focus: TextEntryFocus? = null,
    onFocusChange: (Boolean) -> Unit = {},
    onSubmit: (() -> Unit)? = null,
)

@Composable internal expect fun Login(c: PlayerController, initialServer: String)
