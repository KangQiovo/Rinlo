package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun VoiceModelControls(roomId: String, model: VoiceModel, prepare: (Boolean) -> Unit, received: Boolean = false) {
    var confirm by remember(roomId, model) { mutableStateOf(false) }
    val label = stringResource(when (model) {
        VoiceModel.CHECKING -> Res.string.voice_model_checking
        VoiceModel.DOWNLOADABLE -> Res.string.voice_model_download
        VoiceModel.DOWNLOADING -> Res.string.voice_model_downloading
        VoiceModel.PENDING -> Res.string.voice_model_pending
        VoiceModel.UNAVAILABLE -> Res.string.voice_model_unavailable
        VoiceModel.FAILED -> Res.string.voice_model_retry
        VoiceModel.READY -> return
    })
    val action: (() -> Unit)? = when (model) {
        VoiceModel.DOWNLOADABLE -> ({ confirm = true })
        VoiceModel.FAILED, VoiceModel.PENDING -> ({ prepare(false) })
        else -> null
    }
    when {
        action == null -> AppText(label, Modifier.padding(horizontal = 14.dp), color = LocalRinloColors.current.muted,
            style = RinloType.detail)
        received -> AppButton(label, action, Modifier.fillMaxWidth(), primary = false, compact = true)
        else -> RinloDialogAction(label, action, modifier = Modifier.fillMaxWidth())
    }
    if (confirm) RinloDialog(
        show = true, title = label, summary = stringResource(
            if (received) Res.string.voice_transcript_download_info else Res.string.voice_model_download_info,
        ),
        onDismiss = { confirm = false }, dismissOnOutside = false, translucentGlass = true,
    ) {
        RinloDialogAction(stringResource(Res.string.voice_model_confirm), { confirm = false; prepare(true) },
            modifier = Modifier.fillMaxWidth(), primary = true)
        RinloDialogAction(stringResource(Res.string.nickname_cancel), { confirm = false }, modifier = Modifier.fillMaxWidth())
    }
}
