package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator

@Composable
internal actual fun ChatFileProgressBar(fraction: Float, modifier: Modifier) {
    LinearProgressIndicator(progress = { fraction }, modifier = modifier)
}
