package io.github.kangqiovo.rinlo

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.github.kangqiovo.rinlo.ui.LocalMomentsMediaLongPress
import io.github.kangqiovo.rinlo.ui.MomentsMediaKind
import io.github.kangqiovo.rinlo.ui.MomentsMediaReference
import io.github.kangqiovo.rinlo.ui.SessionScreen
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.file_preview_failed
import io.github.kangqiovo.rinlo.ui.resources.file_preview_loading
import io.github.kangqiovo.rinlo.ui.resources.file_preview_retry
import io.github.kangqiovo.rinlo.ui.resources.moments_media_gif
import io.github.kangqiovo.rinlo.ui.resources.moments_media_video
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun NativeMomentsPreview(
    ownerKey: String,
    attachment: MomentsMediaReference,
    readVideoRange: (suspend (Long, Int) -> ByteArray)? = null,
    download: suspend (File) -> Boolean,
) {
    val context = LocalContext.current.applicationContext
    val onLongPress = LocalMomentsMediaLongPress.current
    key(ownerKey, attachment) {
        var attempt by remember { mutableIntStateOf(0) }
        var decodingFailed by remember { mutableStateOf(false) }
        if (attachment.kind == MomentsMediaKind.VIDEO && readVideoRange != null && !decodingFailed) {
            key(attempt) {
                MomentStreamPlayer(attachment, readVideoRange, onLongPress) { decodingFailed = true }
            }
        } else {
            val result by produceState<MomentsView>(MomentsView.Loading, attempt, decodingFailed) {
                if (decodingFailed) {
                    value = MomentsView.Failed
                    return@produceState
                }
                value = MomentsView.Loading
                var workspace: File? = null
                try {
                    withContext(Dispatchers.IO) { workspace = newMomentsView(context) }
                    val filename = when (attachment.kind) {
                        MomentsMediaKind.GIF -> "attachment.gif"
                        MomentsMediaKind.VIDEO -> "attachment.mp4"
                        MomentsMediaKind.IMAGE -> null
                    }
                    val file = filename?.let { File(checkNotNull(workspace), it) }
                    if (file == null || !download(file)) {
                        value = MomentsView.Failed
                        return@produceState
                    }
                    value = MomentsView.Ready(file)
                    awaitCancellation()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    value = MomentsView.Failed
                } finally {
                    withContext(NonCancellable + Dispatchers.IO) {
                        workspace?.let(::removeMomentsView)
                    }
                }
            }
            when (val current = result) {
                is MomentsView.Ready -> if (attachment.kind == MomentsMediaKind.GIF) {
                    ChatPreviewImage(current.file, stringResource(Res.string.moments_media_gif), onLongPress = onLongPress,
                        onDecodeFailure = { decodingFailed = true })
                } else {
                    ChatPreviewMedia(current.file, stringResource(Res.string.moments_media_video), onLongPress = onLongPress)
                }
                MomentsView.Loading, MomentsView.Failed -> {
                    val busy = current == MomentsView.Loading
                    SessionScreen(
                        title = stringResource(if (busy) Res.string.file_preview_loading else Res.string.file_preview_failed),
                        detail = "", busy = busy, accountLabel = null, issue = null,
                        actionLabel = if (busy) null else stringResource(Res.string.file_preview_retry),
                        onAction = {
                            decodingFailed = false
                            attempt++
                        },
                    )
                }
            }
        }
    }
}

private sealed interface MomentsView {
    data object Loading : MomentsView
    data object Failed : MomentsView
    data class Ready(val file: File) : MomentsView
}

private val momentsViewLock = Any()
private var momentsViewsSwept = false
private val momentsViewName = Regex("view-[0-9]{1,24}")
private val momentPartialName = Regex("\\.rinlo-moment-[0-9]{1,24}\\.partial")

internal fun sweepStaleMomentsViews(context: Context) = synchronized(momentsViewLock) {
    if (!momentsViewsSwept) {
        val root = momentsViewRoot(context)
        if (!Files.isSymbolicLink(root.toPath())) root.listFiles()?.forEach(::removeMomentsView)
        momentsViewsSwept = true
    }
}

private fun newMomentsView(context: Context): File = synchronized(momentsViewLock) {
    sweepStaleMomentsViews(context)
    val root = momentsViewRoot(context)
    check(!Files.isSymbolicLink(root.toPath()) && (root.isDirectory || root.mkdirs()))
    Files.createTempDirectory(root.toPath(), "view-").toFile()
}

private fun momentsViewRoot(context: Context): File = File(context.cacheDir, "rinlo-moments-view")

private fun removeMomentsView(directory: File) {
    if (!momentsViewName.matches(directory.name) || !directory.isDirectory || Files.isSymbolicLink(directory.toPath())) return
    directory.listFiles()?.forEach { file ->
        if (file.name == "attachment.gif" || file.name == "attachment.mp4" || momentPartialName.matches(file.name)) {
            if (file.isFile && !Files.isSymbolicLink(file.toPath())) file.delete()
        }
    }
    directory.delete()
}
