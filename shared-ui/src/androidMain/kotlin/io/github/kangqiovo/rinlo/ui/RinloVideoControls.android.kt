package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Pause
import top.yukonga.miuix.kmp.icon.symbol.Play
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

@Composable
fun RinloVideoControls(
    durationMillis: Int,
    positionMillis: Int,
    playing: Boolean,
    failed: Boolean,
    onToggle: () -> Unit,
    onSeek: (Int) -> Unit,
) {
    val colors = LocalRinloColors.current
    if (failed) {
        AppText(stringResource(Res.string.file_preview_failed), Modifier.padding(12.dp), color = colors.error)
        return
    }
    if (durationMillis <= 0) {
        AppProgress(Modifier.fillMaxWidth().padding(12.dp))
        return
    }

    var selectedPosition by remember(durationMillis) { mutableStateOf<Float?>(null) }
    val position = selectedPosition?.toInt() ?: positionMillis.coerceIn(0, durationMillis)
    val description = stringResource(Res.string.file_preview_video_seek)
    val toggleLabel = stringResource(if (playing) Res.string.file_preview_video_pause else Res.string.file_preview_video_play)
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        IconButton(onClick = onToggle, minWidth = 48.dp, minHeight = 48.dp,
            modifier = Modifier.semantics { contentDescription = toggleLabel }) {
            Icon(rememberSymbolPainter(if (playing) MiuixIcons.Symbol.Pause else MiuixIcons.Symbol.Play),
                contentDescription = null, modifier = Modifier.size(22.dp), tint = colors.primary)
        }
        Column(Modifier.weight(1f)) {
            Slider(
                value = position.toFloat(), valueRange = 0f..durationMillis.toFloat(),
                onValueChange = { selectedPosition = it },
                onValueChangeFinished = {
                    selectedPosition?.let { onSeek(it.toInt().coerceIn(0, durationMillis)) }
                    selectedPosition = null
                },
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = description },
            )
            AppText("${videoTime(position)} / ${videoTime(durationMillis)}", style = RinloType.caption, color = colors.muted)
        }
    }
}

private fun videoTime(milliseconds: Int): String {
    val seconds = milliseconds / 1000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
