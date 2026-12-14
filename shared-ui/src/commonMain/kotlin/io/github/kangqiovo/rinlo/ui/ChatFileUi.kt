package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.ChatFileDetails
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

data class ChatFileDraftUiState(
    val roomId: String, val details: ChatFileDetails, val revision: Long,
    val selectionId: Long? = null, val remaining: Int = 1, val total: Int = 1, val interrupted: Boolean = false,
    val unconfirmed: Boolean = false,
    val motion: Boolean = false,
)

/** Changes only after the viewer obtains a frame from this specific, verified attachment. */
typealias ChatCoverKey = (roomId: String, eventId: String, details: ChatFileDetails, entryIndex: Int?) -> Any?

internal data class ChatVisualIdentity(val owner: String, val request: InlineFileRequest, val poster: Any?)

/** Event and transaction identities are scoped to the current account and room. */
data class InlineFileRequest(
    val roomId: String,
    val eventId: String? = null,
    val messageId: String? = null,
    val draftRevision: Long? = null,
    val playDraftMotion: Boolean = false,
) {
    override fun toString() = "InlineFileRequest()"
}

data class ChatFileProgressUiState(
    val roomId: String,
    val doneBytes: Long,
    val totalBytes: Long?,
    val eventId: String? = null,
    // All attachments in a merged record share the same Matrix event.
    val forwardedEntry: Int? = null,
)

enum class ChatAttachmentQueueAction { Retry, Cancel }

@Composable
internal fun ChatFileRow(
    file: ChatFileDetails,
    onClick: (() -> Unit)? = null,
    onMessageActions: (() -> Unit)? = null,
    visualKey: Any? = null,
    highlightedName: androidx.compose.ui.text.AnnotatedString? = null,
    load: (suspend () -> ByteArray?)? = null,
) {
    val gesture = if (onClick != null || onMessageActions != null) Modifier.combinedClickable(
        role = Role.Button,
        onClickLabel = stringResource(Res.string.chat_open_file),
        onLongClickLabel = stringResource(Res.string.chat_message_actions),
        onClick = onClick ?: {},
        onLongClick = onMessageActions,
    ) else Modifier
    val summary: @Composable () -> Unit = {
        if (file.isEmojiMessage) {
            Box(gesture.size(112.dp), contentAlignment = Alignment.Center) {
                AppText(file.bubbleLabel(), style = RinloType.detail)
            }
        } else if (highlightedName == null) {
            AppListItem(file.name, file.description(), modifier = gesture, leading = { AttachmentIcon(file) }, compact = true)
        } else {
            Row(gesture.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AttachmentIcon(file)
                Column(Modifier.weight(1f)) {
                    AppText(highlightedName, style = RinloType.detail)
                    AppText(file.description(), style = RinloType.caption)
                }
            }
        }
    }
    if (file.visualMedia && visualKey != null && load != null) {
        val bounds = if (file.isEmojiMessage) gesture.size(112.dp) else gesture
        ChatInlineVisual(visualKey, file.isVideo, file.bubbleLabel(), false, load, bounds, summary)
    } else summary()
}

@Composable
internal fun ChatFileDraftRow(
    draft: ChatFileDraftUiState, busy: Boolean, onClear: (() -> Unit)?,
    review: ((String, Long) -> Unit)? = null,
    load: suspend (InlineFileRequest) -> ByteArray?,
) {
    val file = draft.details
    val edit = if (review != null && draft.selectionId != null) {
        Modifier.clickable(enabled = !busy, role = Role.Button,
            onClickLabel = stringResource(Res.string.chat_media_review)) { review(draft.roomId, draft.revision) }
    } else Modifier
    Row(
        Modifier.fillMaxWidth().then(edit).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (file.visualMedia) {
            val request = InlineFileRequest(draft.roomId, draftRevision = draft.revision)
            Box {
                ChatInlineVisual(request, file.isVideo, file.name, true, { load(request) }) { AttachmentIcon(file) }
                if (draft.motion) MotionPhotoOverlay(request, Modifier.matchParentSize(),
                    load = { load(request.copy(playDraftMotion = true)) }, compact = true,
                    onClick = { if (!busy) review?.invoke(draft.roomId, draft.revision) })
            }
        } else AttachmentIcon(file)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val summary = when {
                draft.unconfirmed -> stringResource(Res.string.chat_media_uncertain)
                draft.interrupted -> stringResource(Res.string.chat_media_unsent, draft.remaining)
                draft.selectionId != null && draft.total > 1 && draft.total == draft.remaining ->
                    stringResource(Res.string.chat_media_selected, draft.total)
                draft.selectionId != null && draft.total > 1 ->
                    stringResource(Res.string.chat_media_queued, draft.total - draft.remaining, draft.total)
                else -> file.name
            }
            AppText(summary, style = RinloType.detail, maxLines = if (draft.interrupted) 2 else 1,
                overflow = TextOverflow.Ellipsis)
            val secondary = if (review != null && draft.selectionId != null && !busy)
                stringResource(Res.string.chat_media_review) else file.description()
            AppText(secondary, style = RinloType.caption, color = LocalRinloColors.current.muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onClear != null) AppButton(
            stringResource(Res.string.chat_remove_file), onClear, enabled = !busy, primary = false, compact = true,
        )
    }
}

@Composable
internal fun ChatFileProgress(
    transfer: ChatFileProgressUiState,
    modifier: Modifier = Modifier,
    uploading: Boolean = false,
) {
    val colors = LocalRinloColors.current
    val total = transfer.totalBytes?.takeIf { it > 0 }
    val fraction = total?.let { (transfer.doneBytes.toDouble() / it).toFloat().coerceIn(0f, 1f) }
    val amount = fraction?.let { "${(it * 100).toInt()}%" } ?: fileSize(transfer.doneBytes.coerceAtLeast(0))
    val detail = stringResource(when {
        uploading -> Res.string.chat_attachment_uploading
        transfer.eventId == null -> Res.string.chat_attachment_preparing
        fraction == null -> Res.string.chat_file_transferred_bytes
        else -> Res.string.chat_file_transferring
    }, amount)
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        AppText(detail, style = RinloType.caption, color = colors.muted,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (fraction == null) AppProgress(Modifier.fillMaxWidth())
        else ChatFileProgressBar(fraction, Modifier.fillMaxWidth())
    }
}

@Composable
internal fun ChatFileDetails.description(): String {
    val kind = mimeType.ifBlank { stringResource(Res.string.chat_document) }
    val reportedSize = size?.takeIf { it >= 0L }?.let { fileSize(it) }
    return listOfNotNull(kind, reportedSize).joinToString(" | ")
}

@Composable
private fun fileSize(bytes: Long): String {
    val unit = when {
        bytes >= (1L shl 30) -> Res.string.chat_file_gib
        bytes >= (1L shl 20) -> Res.string.chat_file_mib
        bytes >= (1L shl 10) -> Res.string.chat_file_kib
        else -> return stringResource(Res.string.chat_file_bytes, bytes.toString())
    }
    val scale = when (unit) {
        Res.string.chat_file_gib -> 1L shl 30
        Res.string.chat_file_mib -> 1L shl 20
        else -> 1L shl 10
    }
    return stringResource(unit, "${bytes / scale}.${(bytes % scale) * 10 / scale}")
}

@Composable
private fun AttachmentIcon(file: ChatFileDetails) {
    val symbol = when {
        file.mimeType.startsWith("image/") -> ComposerSymbol.Photo
        file.mimeType.startsWith("video/") -> ComposerSymbol.Video
        file.mimeType.startsWith("audio/") -> ComposerSymbol.Microphone
        else -> ComposerSymbol.File
    }
    ComposerToolIcon(symbol)
}

@Composable
internal expect fun ChatFileProgressBar(fraction: Float, modifier: Modifier)
