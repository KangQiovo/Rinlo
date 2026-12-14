package io.github.kangqiovo.rinlo

import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import io.github.kangqiovo.rinlo.media.AndroidPhotoCropDocument
import io.github.kangqiovo.rinlo.media.AndroidPhotoCropSelection
import io.github.kangqiovo.rinlo.media.PhotoCropShape
import io.github.kangqiovo.rinlo.media.PhotoCropWindow
import io.github.kangqiovo.rinlo.media.readPhotoCropSelection
import io.github.kangqiovo.rinlo.ui.PhotoCropEditor
import io.github.kangqiovo.rinlo.ui.RinloFrame
import io.github.kangqiovo.rinlo.ui.RinloPageDialog
import io.github.kangqiovo.rinlo.ui.SessionScreen
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.avatar_loading
import io.github.kangqiovo.rinlo.ui.resources.photo_preview_title
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

internal class AvatarCropRequest(owner: LoginSessionOwner, photo: Uri, val groupRoomId: String?) {
    val owner = owner
    val photo = photo
    var window: PhotoCropWindow? = null
}

/** Keeps picker results bound to the exact login across Activity recreation. */
internal class AvatarCropRequests {
    private var pickerInFlight = false
    private var pickerOwner: LoginSessionOwner? = null
    private var pickerGroupRoomId: String? = null
    private val mutableRequest = MutableStateFlow<AvatarCropRequest?>(null)
    val request = mutableRequest.asStateFlow()

    fun startPicker(owner: LoginSessionOwner, groupRoomId: String? = null): Boolean {
        if (pickerInFlight || mutableRequest.value != null) return false
        pickerInFlight = true
        pickerOwner = owner
        pickerGroupRoomId = groupRoomId
        return true
    }

    fun acceptPicker(photo: Uri?, current: LoginSessionOwner?, groupRoomId: String? = null) {
        val requested = pickerOwner
        val requestedRoom = pickerGroupRoomId
        pickerInFlight = false
        pickerOwner = null
        pickerGroupRoomId = null
        if (photo != null && requested != null && requested === current && requestedRoom == groupRoomId) {
            mutableRequest.value = AvatarCropRequest(requested, photo, groupRoomId)
        }
    }

    fun dismiss(request: AvatarCropRequest): Boolean = mutableRequest.compareAndSet(request, null)

    fun clear() {
        pickerOwner = null
        pickerGroupRoomId = null
        mutableRequest.value = null
    }
}

@Composable
internal fun AvatarCropPage(
    request: AvatarCropRequest,
    onDismiss: (AvatarCropRequest) -> Unit,
    onEncoded: (AvatarCropRequest, ByteArray) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var document by remember(request) { mutableStateOf<AndroidPhotoCropDocument?>(null) }
    var encoding by remember(request) { mutableStateOf(false) }
    LaunchedEffect(request) {
        when (val selected = readPhotoCropSelection(context.applicationContext, request.photo)) {
            is AndroidPhotoCropSelection.Still -> {
                document = selected.document
                try { awaitCancellation() } finally { selected.document.close() }
            }
            AndroidPhotoCropSelection.KeepOriginal, AndroidPhotoCropSelection.Unavailable -> {
                val message = if (selected == AndroidPhotoCropSelection.KeepOriginal) R.string.avatar_crop_still_required
                else R.string.avatar_crop_unavailable
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                onDismiss(request)
            }
        }
    }
    RinloPageDialog(onDismissRequest = { onDismiss(request) }, canDismiss = !encoding) { close ->
        val current = document
        if (current == null) {
            RinloFrame(stringResource(Res.string.photo_preview_title), onBack = close) { top ->
                SessionScreen(
                    title = stringResource(Res.string.avatar_loading),
                    detail = "",
                    busy = true,
                    accountLabel = null,
                    issue = null,
                    actionLabel = null,
                    onAction = {},
                    topPadding = top,
                )
            }
        } else {
            val image = remember(current) { current.bitmap.asImageBitmap() }
            PhotoCropEditor(
                image = image,
                shape = PhotoCropShape.Avatar,
                initialWindow = request.window,
                onWindowChanged = { request.window = it },
                onPreview = { request.window = null },
                onBack = close,
                busy = encoding,
                onUsePhoto = { region ->
                    if (!encoding) {
                        encoding = true
                        scope.launch {
                            try {
                                val jpeg = current.encode(region, AvatarCropSide, AvatarCropByteLimit)
                                if (jpeg == null) {
                                    Toast.makeText(context, R.string.avatar_crop_unavailable, Toast.LENGTH_SHORT).show()
                                } else {
                                    try {
                                        onEncoded(request, jpeg)
                                    } catch (failure: Throwable) {
                                        jpeg.fill(0)
                                        throw failure
                                    }
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                Toast.makeText(context, R.string.avatar_crop_unavailable, Toast.LENGTH_SHORT).show()
                            } finally { encoding = false }
                        }
                    }
                },
            )
        }
    }
}

private const val AvatarCropSide = 512
private const val AvatarCropByteLimit = 1024 * 1024
