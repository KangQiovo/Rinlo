package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import io.github.kangqiovo.rinlo.media.PhotoCropShape
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

/** The preview only holds the still. Export always reopens the original by ID, including motion. */
@Composable
internal fun ProfileCoverEditor(home: MomentsHome, banner: String, onClose: () -> Unit) {
    var preview by remember { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val state = home.state
    LaunchedEffect(banner, attempt) {
        failed = false
        preview = home.loadImage(banner, true)
        failed = preview == null
    }
    RinloPageDialog(onDismissRequest = onClose, canDismiss = !state.busy) { close ->
        val image = preview
        if (image == null) {
            RinloFrame(stringResource(Res.string.moments_banner), onBack = close) { top ->
                SessionScreen(
                    title = stringResource(if (failed) Res.string.file_preview_failed else Res.string.photo_crop_loading),
                    detail = "", busy = !failed, accountLabel = null, issue = null,
                    actionLabel = if (failed) stringResource(Res.string.host_retry) else null,
                    onAction = { attempt++ }, topPadding = top,
                )
            }
        } else {
            PhotoCropEditor(
                image = image, shape = PhotoCropShape.Banner, onBack = close,
                startEditing = true, busy = state.busy, useLabel = stringResource(Res.string.group_settings_save),
                onUsePhoto = { region ->
                    if (!state.busy && state.editableCover() == banner) {
                        home.action(MomentsAction.EditBanner(state.ownUserId, banner, region))
                    }
                },
            )
        }
    }
}
