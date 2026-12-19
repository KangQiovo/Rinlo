package io.github.kangqiovo.rinlo

import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import io.github.kangqiovo.rinlo.media.AndroidPhotoCropDocument
import io.github.kangqiovo.rinlo.media.PhotoCropRegion
import io.github.kangqiovo.rinlo.media.PhotoCropShape
import io.github.kangqiovo.rinlo.media.readPreviewCropDocument
import io.github.kangqiovo.rinlo.session.MOMENTS_GIF_LIMIT_BYTES
import io.github.kangqiovo.rinlo.ui.MomentsMediaKind
import io.github.kangqiovo.rinlo.ui.PhotoCropEditor
import io.github.kangqiovo.rinlo.ui.PreviewCopyActions
import io.github.kangqiovo.rinlo.ui.PreviewSource
import io.github.kangqiovo.rinlo.ui.RinloPageDialog
import io.github.kangqiovo.rinlo.ui.resources.*
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

private class CopyRequest(val edit: Boolean) {
    var video by mutableStateOf<File?>(null)
    var photo by mutableStateOf<AndroidPhotoCropDocument?>(null)
    var saving by mutableStateOf(false)
    val selections = Channel<PhotoCropRegion>(1)
}

/** The preview composition owns the operation. No export, file path or bitmap survives an account change. */
@Composable
internal fun AndroidPreviewCopies(
    model: LoginViewModel, namespace: String, source: PreviewSource,
    selectedRoomId: String?, filePreview: ChatFilePreviewState?,
): PreviewCopyActions {
    val app = LocalContext.current.applicationContext
    val owner = model.readyOwner(namespace)
    val room = selectedRoomId.takeIf { source is PreviewSource.ChatPhoto }
    val attachment = filePreview.takeIf { source is PreviewSource.FileAttachment }
    val editLimit = if (attachment?.format?.kind == ChatFileFormat.Kind.AnimatedImage)
        MOMENTS_GIF_LIMIT_BYTES.toLong() else ChatImageWorkLimit
    val route = (source as? PreviewSource.Moment)?.route
    var request by remember(model, owner, room, attachment, source) { mutableStateOf<CopyRequest?>(null) }
    val saved = stringResource(Res.string.preview_gallery_saved)
    val failed = stringResource(Res.string.preview_gallery_failed)
    val unavailable = stringResource(Res.string.preview_edit_unavailable)
    fun current(): Boolean {
        if (owner == null || owner !== model.readyOwner(namespace)) return false
        return when (source) {
            is PreviewSource.Avatar -> source.photo.isCurrent()
            is PreviewSource.ChatPhoto -> room != null && model.chatFiles.ownsPhoto(owner.session, room, source.eventId)
            PreviewSource.FileAttachment -> attachment != null && model.chatFiles.ownsFilePreview(owner.session, attachment)
            is PreviewSource.Moment -> model.ownsMomentExport(owner, source.route)
        }
    }
    fun start(edit: Boolean) {
        if (request == null && current()) request = CopyRequest(edit)
    }
    val active = request
    if (active != null && owner != null) key(active) {
        fun allowed() = request === active && current()
        fun toast(message: String) {
            if (allowed()) Toast.makeText(app, message, Toast.LENGTH_LONG).show()
        }
        fun gallery() = PreviewGalleryExport(app, ::allowed, confirmExport = if (route == null) null else ({
            MomentsApi(owner.session).confirmMediaExport(route.imageId)
        }))
        fun close() {
            if (request === active) request = null
        }
        LaunchedEffect(active) {
            var temporary: File? = null
            var bytes: ByteArray? = null
            try {
                if (!allowed()) return@LaunchedEffect
                if (source is PreviewSource.Avatar && !active.edit) {
                    toast(if (source.photo.save()) saved else failed)
                    return@LaunchedEffect
                }
                val video = route?.media?.kind == MomentsMediaKind.VIDEO ||
                    attachment?.let { it.format?.kind == ChatFileFormat.Kind.Media && it.reference.details.isVideo } == true
                val file = when (source) {
                    is PreviewSource.Avatar -> {
                        bytes = checkNotNull(source.photo.copyForEditing?.invoke())
                        null
                    }
                    is PreviewSource.ChatPhoto -> {
                        bytes = checkNotNull(model.loadChatImage(checkNotNull(room), source.eventId, preview = true))
                        null
                    }
                    PreviewSource.FileAttachment -> checkNotNull(attachment?.file)
                    is PreviewSource.Moment -> {
                        val target = model.chatFiles.newMomentExportPath()
                        if (!allowed()) return@LaunchedEffect
                        temporary = target
                        model.downloadMomentExport(owner, source.route, target)
                        target
                    }
                }
                if (!allowed()) return@LaunchedEffect
                if (!active.edit) {
                    val ok = if (file != null) gallery().save(file, video) else gallery().save(checkNotNull(bytes))
                    toast(if (ok) saved else failed)
                } else if (video) {
                    active.video = checkNotNull(file)
                    awaitCancellation()
                } else {
                    if (file != null) withContext(Dispatchers.IO) {
                        // These are private, already verified files. Video never enters the image heap.
                        check(file.length() in 1L..editLimit)
                        bytes = file.readBytes()
                    }
                    val original = checkNotNull(bytes)
                    val gif = original.hasGifSignature()
                    // The native animation editor shares the Moments GIF budget. Original saves bypass it.
                    check(!gif || original.size <= MOMENTS_GIF_LIMIT_BYTES)
                    readPreviewCropDocument(original, gif).use { document ->
                        if (!allowed()) return@LaunchedEffect
                        active.photo = document
                        while (allowed()) {
                            val region = active.selections.receive()
                            if (!allowed()) break
                            val edited = when {
                                region.unchanged -> original
                                gif -> ChatGifOptimizer.edit(original, MOMENTS_GIF_LIMIT_BYTES, region)
                                else -> document.encodePhotoCopy(original, region, ChatImageWorkLimit.toInt())
                            }
                            val ok = try {
                                edited != null && allowed() && gallery().save(edited)
                            } finally {
                                if (edited !== original) edited?.fill(0)
                            }
                            toast(if (ok) saved else failed)
                            if (ok) {
                                close()
                                // Let the dialog leave composition before releasing its displayed bitmap.
                                awaitCancellation()
                            }
                            active.saving = false
                        }
                    }
                }
            } catch (_: Exception) {
                ensureActive()
                toast(if (active.edit && !active.saving) unavailable else failed)
            } finally {
                close()
                active.selections.close()
                bytes?.fill(0)
                // ChatFiles alone owns a chat attachment. Only this export owns the Moments copy.
                temporary?.delete()
            }
        }
        active.video?.let { file ->
            PreviewVideoEditor(file, ::close) { edited ->
                val ok = allowed() && gallery().save(edited, isVideo = true)
                if (ok) toast(saved)
                ok
            }
        }
        active.photo?.let { document ->
            RinloPageDialog(onDismissRequest = ::close, canDismiss = !active.saving) { dismiss ->
                PhotoCropEditor(
                    image = remember(document) { document.bitmap.asImageBitmap() },
                    shape = PhotoCropShape.Free, startEditing = true,
                    busy = active.saving, onBack = dismiss,
                    useLabel = stringResource(Res.string.preview_save_copy),
                    onUsePhoto = { region ->
                        if (allowed() && !active.saving) {
                            active.saving = true
                            active.selections.trySend(region)
                        }
                    },
                )
            }
        }
    }
    val largeImage = attachment != null && !attachment.reference.details.isVideo &&
        (attachment.reference.details.size ?: 0L) > editLimit
    return PreviewCopyActions(
        save = { start(false) }, edit = if (largeImage) null else ({ start(true) }),
        busy = active != null, editing = active?.photo != null || active?.video != null,
    )
}
