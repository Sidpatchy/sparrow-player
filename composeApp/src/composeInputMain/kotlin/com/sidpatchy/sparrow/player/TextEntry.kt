package com.sidpatchy.sparrow.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.sp

internal actual class TextEntryFocus actual constructor() {
    val requester = FocusRequester()

    actual fun requestFocus() {
        requester.requestFocus()
    }
}

@Composable
internal actual fun TextEntryModal(content: @Composable () -> Unit) = content()

@Composable
internal actual fun SparrowTextField(
    field: String,
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier,
    kind: TextEntryKind,
    enabled: Boolean,
    singleLine: Boolean,
    minLines: Int,
    maxLines: Int,
    placeholder: String,
    supportingText: String?,
    focus: TextEntryFocus?,
    onFocusChange: (Boolean) -> Unit,
    onSubmit: (() -> Unit)?,
) {
    val focusManager = LocalFocusManager.current
    val decorated =
        modifier
            .then(if (focus != null) Modifier.focusRequester(focus.requester) else Modifier)
            .onFocusChanged { onFocusChange(it.isFocused) }
            .onPreviewKeyEvent {
                if (it.key == Key.Tab && it.type == KeyEventType.KeyDown &&
                    !it.isCtrlPressed && !it.isAltPressed && !it.isMetaPressed
                ) {
                    focusManager.moveFocus(if (it.isShiftPressed) FocusDirection.Previous else FocusDirection.Next)
                    true
                } else false
            }
            .semantics { contentDescription = label }
    val options =
        KeyboardOptions(
            keyboardType =
                when (kind) {
                    TextEntryKind.Url -> KeyboardType.Uri
                    TextEntryKind.Email -> KeyboardType.Email
                    TextEntryKind.Number -> KeyboardType.Number
                    TextEntryKind.NewPassword, TextEntryKind.Token -> KeyboardType.Password
                    else -> KeyboardType.Text
                },
            imeAction = if (kind == TextEntryKind.Search) ImeAction.Search else ImeAction.Default,
        )
    if (kind == TextEntryKind.Search) {
        BasicTextField(
            value,
            onValueChange,
            decorated,
            textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontSize = 16.sp),
            cursorBrush = SolidColor(TextPrimary),
            singleLine = true,
            enabled = enabled,
            keyboardOptions = options,
            keyboardActions = KeyboardActions(onSearch = { onSubmit?.invoke() }),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) Text(placeholder, color = Muted, fontSize = 16.sp)
                    inner()
                }
            },
        )
    } else {
        OutlinedTextField(
            value,
            onValueChange,
            modifier = decorated,
            label = { Text(label) },
            placeholder = if (placeholder.isEmpty()) null else ({ Text(placeholder) }),
            supportingText = supportingText?.let { { Text(it) } },
            enabled = enabled,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            visualTransformation =
                if (kind == TextEntryKind.NewPassword || kind == TextEntryKind.Token) PasswordVisualTransformation()
                else VisualTransformation.None,
            keyboardOptions = options,
        )
    }
}
