package io.github.kangqiovo.rinlo

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import io.github.kangqiovo.rinlo.media.AndroidPhotoCropDocument
import io.github.kangqiovo.rinlo.media.AndroidPhotoCropSelection
import io.github.kangqiovo.rinlo.media.PhotoCropRegion
import io.github.kangqiovo.rinlo.media.PhotoCropShape
import io.github.kangqiovo.rinlo.media.PhotoCropWindow
import io.github.kangqiovo.rinlo.media.readPhotoCropSelection
import io.github.kangqiovo.rinlo.media.readPickedMotionPhoto
import io.github.kangqiovo.rinlo.ui.MomentsLocalMedia
import io.github.kangqiovo.rinlo.ui.MomentsPickerTarget
import io.github.kangqiovo.rinlo.ui.PhotoCropEditor
import io.github.kangqiovo.rinlo.ui.PhotoOriginalPreview
import io.github.kangqiovo.rinlo.ui.RinloFrame
import io.github.kangqiovo.rinlo.ui.RinloPageDialog
import io.github.kangqiovo.rinlo.ui.SessionScreen
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.moments_banner_error
import io.github.kangqiovo.rinlo.ui.resources.photo_crop_loading
import io.github.kangqiovo.rinlo.ui.resources.photo_preview_title
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

internal sealed interface PickedPhotoDestination {
    data class Chat(val roomId: String, val review: ChatPickedMediaReview) : PickedPhotoDestination
    data class Moments(val pick: MomentsPickerLaunch, val liveCover: MomentsLocalMedia? = null) : PickedPhotoDestination
}

/** Holds URI selections and coordinates only. The editor owns one decoded preview at a time. */
internal data class PickedPhotoCrop(
    val owner: LoginSessionOwner,
    val destination: PickedPhotoDestination,
    val photos: List<Uri>,
    val index: Int = 0,
    val regions: Map<Uri, PhotoCropRegion> = emptyMap(),
) {
    val photo: Uri get() = photos[index]
    val shape: PhotoCropShape
        get() = if ((destination as? PickedPhotoDestination.Moments)?.pick?.target == MomentsPickerTarget.BANNER) {
            PhotoCropShape.Banner
        } else PhotoCropShape.Free
    var window: PhotoCropWindow? = null
}

@Composable
internal fun PickedPhotoCropDialog(
    request: PickedPhotoCrop,
    onDismiss: (PickedPhotoCrop) -> Unit,
    onSelected: (PickedPhotoCrop, PhotoCropRegion?) -> Unit,
    startEditing: Boolean = false,
) {
    val context = LocalContext.current
    val dismiss by rememberUpdatedState(onDismiss)
    val selected by rememberUpdatedState(onSelected)
    val liveCover = (request.destination as? PickedPhotoDestination.Moments)?.liveCover
    val canSkip = request.shape != PhotoCropShape.Banner
    val bannerError = stringResource(Res.string.moments_banner_error)
    var document by remember(request) { mutableStateOf<AndroidPhotoCropDocument?>(null) }
    var previewOriginal by remember(request) { mutableStateOf(false) }
    var loaded by remember(request) { mutableStateOf(false) }
    var unavailable by remember(request) { mutableStateOf(false) }
    LaunchedEffect(request) {
        when (val source = readPhotoCropSelection(context.applicationContext, request.photo)) {
            is AndroidPhotoCropSelection.Still -> {
                document = source.document
                try { awaitCancellation() } finally { source.document.close() }
            }
            AndroidPhotoCropSelection.KeepOriginal -> {
                val video = withContext(Dispatchers.IO) {
                    try { context.contentResolver.getType(request.photo)?.startsWith("video/", true) == true }
                    catch (_: RuntimeException) { false }
                }
                // The video picker owns playback. GIFs stay animated on the photo preview page.
                if (video) selected(request, null) else previewOriginal = true
            }
            AndroidPhotoCropSelection.Unavailable ->
                if (canSkip) {
                    unavailable = true
                    previewOriginal = true
                } else {
                    Toast.makeText(context, bannerError, Toast.LENGTH_SHORT).show()
                    dismiss(request)
                }
        }
    }
    RinloPageDialog(onDismissRequest = { dismiss(request) }) { close ->
        val current = document
        if (previewOriginal) {
            PhotoOriginalPreview(close, { selected(request, null) }, unavailable, loaded) {
                PickedPhotoPreview(request.photo, Modifier.fillMaxSize(), onReady = { loaded = true },
                    onUnavailable = { unavailable = true })
            }
        } else if (current == null) {
            RinloFrame(stringResource(Res.string.photo_preview_title), onBack = close) { top ->
                SessionScreen(
                    title = stringResource(Res.string.photo_crop_loading), detail = "",
                    busy = true, accountLabel = null, issue = null, actionLabel = null,
                    onAction = {}, topPadding = top,
                )
            }
        } else {
            val image = remember(current) { current.bitmap.asImageBitmap() }
            PhotoCropEditor(
                image = image, shape = request.shape, initialWindow = request.window,
                startEditing = startEditing, initialRegion = request.regions[request.photo],
                onPreview = { request.window = null },
                onWindowChanged = { request.window = it }, onBack = close,
                onSkipCrop = if (canSkip) ({ selected(request, null) }) else null,
                onUsePhoto = { region -> selected(request, region) },
                previewMotion = if (liveCover == null) null else ({
                    readPickedMotionPhoto(context.applicationContext, request.photo,
                        liveCover.pairedVideoUri?.let(Uri::parse), publication = true)
                }),
            )
        }
    }
}

internal suspend fun encodePickedPhotoCrop(
    context: Context,
    uri: Uri,
    region: PhotoCropRegion,
    maximumSide: Int,
    maximumBytes: Int,
): ByteArray? {
    val selected = readPhotoCropSelection(context, uri) as? AndroidPhotoCropSelection.Still ?: return null
    return selected.document.use { it.encode(region, maximumSide, maximumBytes) }
}
