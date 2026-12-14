package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.Composable

@Composable
internal actual fun SecureDeviceDialog(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    RinloDialog(show = true, onDismiss = onDismiss, secure = true, content = content)
}
