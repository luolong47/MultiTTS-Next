package com.multitts.next.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation

private val CloudKeyPassword = PasswordVisualTransformation()

internal fun cloudKeyVisualTransformation(visible: Boolean): VisualTransformation =
    if (visible) VisualTransformation.None else CloudKeyPassword

internal class CloudKeyClipboard(clipboard: ClipboardManager) : ClipboardManager by clipboard {
    override fun setText(annotatedString: AnnotatedString) = Unit
    override fun setClip(clipEntry: ClipEntry?) = Unit
}

internal fun isCloudKeyCopyOrCut(key: Key, shortcut: Boolean, shift: Boolean): Boolean =
    key == Key.Copy || key == Key.Cut ||
        (shortcut && (key == Key.C || key == Key.X || key == Key.Insert)) ||
        (shift && key == Key.Delete)

@Composable
internal fun CloudApiKeyField(
    value: String, onChange: (String) -> Unit, visible: Boolean, enabled: Boolean, optional: Boolean,
    error: String? = null, trailingIcon: (@Composable () -> Unit)? = null
) {
    val clipboard = LocalClipboardManager.current
    val hiddenClipboard = remember(clipboard) { CloudKeyClipboard(clipboard) }
    CompositionLocalProvider(LocalClipboardManager provides if (visible) clipboard else hiddenClipboard) {
        FintechTextField(value, onChange, Modifier.fillMaxWidth().onPreviewKeyEvent { event ->
            !visible && isCloudKeyCopyOrCut(event.key, event.isCtrlPressed || event.isMetaPressed, event.isShiftPressed)
        }, enabled = enabled, label = { Text(if (optional) "API Key（可选）" else "API Key") },
            isError = error != null, supportingText = error?.let { message -> { Text(message) } }, trailingIcon = trailingIcon, minLines = 2, maxLines = 4,
            visualTransformation = cloudKeyVisualTransformation(visible),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
    }
}
