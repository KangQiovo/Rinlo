package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

enum class ChatCameraPhase { READY, CAPTURING, PREPARING, REVIEW, SENDING }

enum class ChatCameraIssue { CAMERA_UNAVAILABLE, PHOTO_UNAVAILABLE, PHOTO_TOO_LARGE, SEND_FAILED }

data class ChatCameraUiState(
    val roomId: String,
    val phase: ChatCameraPhase = ChatCameraPhase.READY,
    val preview: ImageBitmap? = null,
    val issue: ChatCameraIssue? = null,
)

@Composable
internal fun ChatCameraStatus(
    state: ChatCameraUiState,
    onCapture: () -> Unit,
    onSend: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalRinloColors.current
    val issue = state.issue
    if (issue == null) {
        if (state.phase == ChatCameraPhase.PREPARING || state.phase == ChatCameraPhase.SENDING) {
            AppProgress(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
        }
        return
    }
    val message = when (issue) {
        ChatCameraIssue.CAMERA_UNAVAILABLE -> Res.string.chat_camera_unavailable
        ChatCameraIssue.PHOTO_UNAVAILABLE -> Res.string.chat_camera_photo_unavailable
        ChatCameraIssue.PHOTO_TOO_LARGE -> Res.string.chat_camera_photo_too_large
        ChatCameraIssue.SEND_FAILED -> Res.string.chat_camera_send_failed
    }
    AppCard(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            state.preview?.let { image ->
                Image(image, stringResource(Res.string.chat_camera_preview),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 132.dp)
                        .aspectRatio((image.width.toFloat() / image.height).coerceIn(0.65f, 2.1f)),
                    contentScale = ContentScale.Fit)
            }
            AppText(stringResource(message), color = colors.error)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (issue == ChatCameraIssue.SEND_FAILED) {
                    AppButton(stringResource(Res.string.chat_camera_send), onClick = onSend, compact = true)
                }
                AppButton(stringResource(if (state.preview == null) Res.string.chat_camera_capture else Res.string.chat_camera_retake),
                    onClick = onCapture, primary = issue != ChatCameraIssue.SEND_FAILED, compact = true)
                AppButton(stringResource(Res.string.nickname_cancel), onClick = onDismiss, primary = false, compact = true)
            }
        }
    }
}
