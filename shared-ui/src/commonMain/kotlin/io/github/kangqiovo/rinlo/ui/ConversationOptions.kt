package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal expect fun ConversationOptionsButton(onClick: () -> Unit)

@Composable
internal expect fun ConversationOptionBadges(pinned: Boolean, muted: Boolean, favorite: Boolean = false)

@Composable
internal fun ChatCallChooser(show: Boolean, onDismiss: () -> Unit, onStart: (Boolean) -> Unit) {
    RinloDialog(
        show = show,
        placement = DialogPlacement.Bottom,
        onDismiss = onDismiss,
        scrollContent = true,
    ) {
        SettingsRow(
            title = stringResource(Res.string.direct_voice_call),
            icon = SettingsIcon.CALL_VOICE,
            showArrow = false,
            onClick = { onStart(false) },
        )
        SettingsRow(
            title = stringResource(Res.string.direct_video_call),
            icon = SettingsIcon.CALL_VIDEO,
            showArrow = false,
            onClick = { onStart(true) },
        )
        RinloDialogAction(
            label = stringResource(Res.string.nickname_cancel),
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
