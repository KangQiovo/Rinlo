package io.github.kangqiovo.rinlo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable

@Composable
internal actual fun ChatSearchBack(enabled: Boolean, exit: () -> Unit) {
    BackHandler(enabled = enabled, onBack = exit)
}
