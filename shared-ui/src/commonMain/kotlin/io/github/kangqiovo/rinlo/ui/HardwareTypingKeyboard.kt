package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf

/** A composer and its editable field share the same device snapshot. Null uses platform detection. */
val LocalHardwareTypingKeyboard = compositionLocalOf<Boolean?> { null }

@Composable
internal fun hasHardwareTypingKeyboard(): Boolean =
    LocalHardwareTypingKeyboard.current ?: platformTypingKeyboardConnected()

@Composable
internal expect fun platformTypingKeyboardConnected(): Boolean
