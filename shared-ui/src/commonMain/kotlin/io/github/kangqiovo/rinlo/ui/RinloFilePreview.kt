package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.ChatFileDetails
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

enum class ChatFileAction { Choosing, DownloadAndPreview, Preview, PlayVoice, External, Share }

/** Resolve against the current timeline/forwarded record. Never retain an open file or decrypted data in the menu. */
@Composable
internal fun <K : Any> chatFileOpener(
    owner: Any,
    inRecord: Boolean,
    details: (K) -> ChatFileDetails?,
    open: ((K, ChatFileAction) -> Unit)?,
): ((K) -> Unit)? {
    var pending by remember(owner) { mutableStateOf<K?>(null) }
    val key = pending
    val file = key?.let(details)
    val dismiss = { pending = null }
    if (key != null && (file == null || open == null)) {
        LaunchedEffect(key) { dismiss() }
    }
    fun choose(action: ChatFileAction) {
        val selected = pending ?: return
        dismiss()
        if (file != null && file == details(selected)) open?.invoke(selected, action)
    }
    RinloDialog(
        placement = DialogPlacement.Bottom,
        show = file != null && open != null,
        title = stringResource(Res.string.file_open_title),
        summary = file?.name,
        scrollContent = true,
        renderInRootScaffold = !inRecord,
        onDismiss = dismiss,
    ) {
        val width = Modifier.fillMaxWidth()
        RinloDialogAction(stringResource(Res.string.file_download_preview), {
            choose(ChatFileAction.DownloadAndPreview)
        }, modifier = width)
        RinloDialogAction(stringResource(Res.string.file_online_preview), {
            choose(ChatFileAction.Preview)
        }, modifier = width)
        RinloDialogAction(stringResource(Res.string.file_preview_external), {
            choose(ChatFileAction.External)
        }, modifier = width)
        RinloDialogAction(stringResource(Res.string.media_preview_system_share), {
            choose(ChatFileAction.Share)
        }, modifier = width)
        RinloDialogAction(stringResource(Res.string.nickname_cancel), dismiss, modifier = width)
    }
    if (open == null) return null
    return { id ->
        details(id)?.let { info ->
            if (info.isRinloVoiceClip) open(id, ChatFileAction.PlayVoice)
            else if (info.visualMedia) open(id, ChatFileAction.Preview)
            else {
                // Invalidate an older share even when the new menu is dismissed without a choice.
                open(id, ChatFileAction.Choosing)
                pending = id
            }
        }
    }
}

@Composable
fun RinloFilePreview(
    name: String,
    busy: Boolean,
    failed: Boolean,
    text: String?,
    markdown: Boolean = false,
    shortened: Boolean,
    pageCount: Int,
    renderPage: suspend (Int) -> ImageBitmap?,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onDownload: () -> Unit,
    onExternal: (() -> Unit)?,
    progress: ChatFileProgressUiState? = null,
    media: (@Composable (onLongPress: (() -> Unit)?) -> Unit)? = null,
    onForward: (() -> Unit)? = null,
    onSystemShare: (() -> Unit)? = null,
    visualMedia: Boolean = false,
    sourceInfo: MediaSourceInfo? = null,
) {
    val colors = LocalRinloColors.current
    var page by rememberSaveable(name) { mutableIntStateOf(0) }
    var actions by remember(name, busy, failed) { mutableStateOf(false) }
    val menuTitle = if (visualMedia) stringResource(Res.string.media_preview_actions) else name
    val showActions = { actions = true }
    val hold = Modifier.pointerInput(name) {
        detectTapGestures(onLongPress = { showActions() })
    }.semantics { onLongClick(menuTitle) { showActions(); true } }
    val currentPage = page.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
    RinloPageDialog(onDismissRequest = onBack) { close ->
        // Keep the editor in this window's composition and release the original video decoder.
        val copies = if (visualMedia && media != null && !busy && !failed) {
            LocalPreviewCopies.current?.invoke(PreviewSource.FileAttachment)
        } else null
        if (copies?.editing == true) return@RinloPageDialog
        RinloFrame(title = name, onBack = close) { top ->
            if (media != null && !busy && !failed) {
                PreviewWithSource(sourceInfo, Modifier.fillMaxSize().padding(top = top)) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        media(showActions.takeUnless { copies.working || (copies != null && progress != null) })
                        if (copies?.busy == true) AppProgress(Modifier.size(32.dp))
                        progress?.let {
                            ChatFileProgress(it, Modifier.align(Alignment.BottomCenter).background(colors.panel))
                        }
                    }
                }
            } else Column(
                Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = top + 8.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                progress?.let { ChatFileProgress(it) }
                when {
                    busy -> {
                        AppProgress(Modifier.fillMaxWidth())
                        AppText(stringResource(Res.string.file_preview_loading), color = colors.muted)
                    }
                    failed -> {
                        AppText(stringResource(Res.string.file_preview_failed), color = colors.error)
                        AppButton(stringResource(Res.string.file_preview_retry), onRetry, primary = false)
                    }
                    pageCount > 0 -> {
                        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                            FilePreviewPage(name, currentPage, renderPage, showActions, hold)
                        }
                        if (pageCount > 1) Row(
                            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AppButton(stringResource(Res.string.file_preview_previous), { page = currentPage - 1 },
                                enabled = currentPage > 0, primary = false, compact = true)
                            AppText(stringResource(Res.string.file_preview_page_index, currentPage + 1, pageCount), style = RinloType.detail)
                            AppButton(stringResource(Res.string.file_preview_next), { page = currentPage + 1 },
                                enabled = currentPage + 1 < pageCount, primary = false, compact = true)
                        }
                    }
                    text != null -> {
                        if (shortened) AppText(stringResource(Res.string.file_preview_excerpt), color = colors.muted, style = RinloType.detail)
                        val viewport = Modifier.fillMaxWidth().weight(1f).then(hold)
                        if (markdown) {
                            MarkdownDocument(text, viewport, lazy = true)
                        } else {
                            val pieces = remember(text) { text.chunked(2048) }
                            LazyColumn(viewport) {
                                items(pieces) { AppText(it) }
                            }
                        }
                    }
                    else -> Box(Modifier.fillMaxSize().then(hold), contentAlignment = Alignment.Center) {
                        AppText(stringResource(Res.string.file_preview_use_viewer), color = colors.muted)
                    }
                }
            }
            ChatMediaPreviewActions(
                visible = actions && !busy && !failed,
                onDismiss = { actions = false },
                onSaveOriginal = onDownload.takeIf { progress == null },
                onForward = onForward.takeIf { progress == null },
                onSystemShare = onSystemShare.takeIf { progress == null },
                onExternal = onExternal,
                title = menuTitle,
                visualMedia = visualMedia,
                copies = copies,
            )
        }
    }
}

@Composable
internal fun ChatMediaPreviewActions(
    visible: Boolean,
    onDismiss: () -> Unit,
    onSaveOriginal: (() -> Unit)?,
    onForward: (() -> Unit)?,
    onSystemShare: (() -> Unit)?,
    onExternal: (() -> Unit)? = null,
    title: String = stringResource(Res.string.media_preview_actions),
    visualMedia: Boolean = true,
    copies: PreviewCopyActions? = null,
) {
    val show = visible && !copies.working
    val select = rememberPreviewSelection(show, onDismiss)
    RinloDialog(
        placement = DialogPlacement.Bottom,
        show = show,
        onDismiss = { select {} },
        title = title,
        scrollContent = true,
        // The preview has its own Android window. Use the scaffold in that window.
        renderInRootScaffold = false,
    ) {
        if (copies != null) PreviewCopyMenu(copies, select)
        else if (onSaveOriginal != null) RinloDialogAction(stringResource(
            if (visualMedia) Res.string.media_preview_save_original else Res.string.file_preview_save,
        ), { select(onSaveOriginal) }, modifier = Modifier.fillMaxWidth())
        if (onForward != null) RinloDialogAction(stringResource(Res.string.media_preview_forward), {
            select(onForward)
        }, modifier = Modifier.fillMaxWidth())
        if (onSystemShare != null) RinloDialogAction(stringResource(Res.string.media_preview_system_share), {
            select(onSystemShare)
        }, modifier = Modifier.fillMaxWidth())
        if (onExternal != null) RinloDialogAction(stringResource(Res.string.file_preview_external), {
            select(onExternal)
        }, modifier = Modifier.fillMaxWidth())
        RinloDialogAction(stringResource(Res.string.nickname_cancel), { select {} }, modifier = Modifier.fillMaxWidth())
    }
}

internal data class PreviewLine(
    val text: String,
    val heading: Boolean = false,
    val code: Boolean = false,
    val sourceOffset: Int = 0,
)

private val HeadingMarker = Regex("^#{1,6}\\s+(.+)$")

internal fun markdownPreview(source: String): List<PreviewLine> = buildList {
    var fence: String? = null
    var offset = 0
    for (line in source.lineSequence()) {
        val end = offset + line.length
        // Heading/indent removal trims the beginning; the bullet replaces one UTF-16 unit.
        fun emit(text: String, heading: Boolean = false, code: Boolean = false) {
            add(PreviewLine(text, heading, code, sourceOffset = end - text.length))
        }
        val trimmed = line.trimStart()
        val delimiter = listOf("```", "~~~").firstOrNull { trimmed.startsWith(it) }
        when {
            delimiter != null && (fence == null || fence == delimiter) -> fence = if (fence == null) delimiter else null
            fence != null -> emit(line, code = true)
            else -> {
                val heading = HeadingMarker.matchEntire(trimmed)?.groupValues?.get(1)
                if (heading != null) emit(heading, heading = true)
                else if (trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("+ ")) {
                    emit("• " + trimmed.drop(2))
                } else emit(line)
            }
        }
        offset = end + if (source.startsWith("\r\n", end)) 2 else 1
    }
}

@Composable
private fun FilePreviewPage(
    name: String, page: Int, render: suspend (Int) -> ImageBitmap?, onHold: () -> Unit, placeholderActions: Modifier,
) {
    data class PreviewImage(val loading: Boolean, val bitmap: ImageBitmap? = null)
    val rendered by produceState(PreviewImage(true), name, page) {
        value = PreviewImage(true)
        value = PreviewImage(false, render(page))
    }
    val bitmap = rendered.bitmap
    if (bitmap != null) {
        ZoomableMedia(bitmap, bitmap.width.toFloat() / bitmap.height, onLongPress = onHold) {
            Image(bitmap, contentDescription = name, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
    } else Box(Modifier.fillMaxSize().then(placeholderActions), contentAlignment = Alignment.Center) {
        if (rendered.loading) AppProgress(Modifier.fillMaxWidth())
        else AppText(stringResource(Res.string.file_preview_use_viewer), color = LocalRinloColors.current.muted)
    }
}
