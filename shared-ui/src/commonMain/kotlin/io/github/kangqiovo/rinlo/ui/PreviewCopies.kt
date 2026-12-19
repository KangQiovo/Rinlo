package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.preview_edit_copy
import io.github.kangqiovo.rinlo.ui.resources.preview_save_gallery
import org.jetbrains.compose.resources.stringResource

/** Resolve the original through the active account. The UI never holds a file path or a media grant. */
sealed interface PreviewSource {
    data class ChatPhoto(val eventId: String) : PreviewSource
    data class Moment(val route: MomentsRoute.Photo) : PreviewSource
    data class Avatar(val photo: AvatarOriginal) : PreviewSource
    data object FileAttachment : PreviewSource
}

class PreviewCopyActions(
    val save: () -> Unit,
    val edit: (() -> Unit)?,
    val busy: Boolean,
    val editing: Boolean,
)

val LocalPreviewCopies = staticCompositionLocalOf<(@Composable (source: PreviewSource) -> PreviewCopyActions)?> { null }

internal val PreviewCopyActions?.working: Boolean get() = this != null && (busy || editing)

/** A closing sheet can still receive a second tap before its exit animation finishes. */
@Composable
internal fun rememberPreviewSelection(visible: Boolean, dismiss: () -> Unit): (() -> Unit) -> Unit {
    var selected by remember(visible) { mutableStateOf(false) }
    return { action ->
        if (visible && !selected) {
            selected = true
            dismiss()
            action()
        }
    }
}

@Composable
internal fun PreviewCopyMenu(copies: PreviewCopyActions, select: (() -> Unit) -> Unit) {
    RinloDialogAction(stringResource(Res.string.preview_save_gallery), { select(copies.save) },
        enabled = !copies.working, modifier = Modifier.fillMaxWidth())
    copies.edit?.let { edit ->
        RinloDialogAction(stringResource(Res.string.preview_edit_copy), { select(edit) },
            enabled = !copies.working, modifier = Modifier.fillMaxWidth())
    }
}
