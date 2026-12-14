package io.github.kangqiovo.rinlo

import android.graphics.Bitmap
import android.net.Uri
import android.os.CancellationSignal
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import io.github.kangqiovo.rinlo.ui.ChatMediaReviewScreen
import io.github.kangqiovo.rinlo.ui.MotionPhotoOverlay
import io.github.kangqiovo.rinlo.ui.RinloPageDialog
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun ChatMediaReviewDialog(
    request: PickedPhotoCrop,
    review: ChatPickedMediaReview,
    inspect: suspend (Uri) -> ChatPickedMedia?,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val photos = review.photos
    val app = LocalContext.current.applicationContext
    var inspecting by remember(review) { mutableStateOf(true) }
    LaunchedEffect(review) {
        for (uri in photos) {
            if (review.pending(uri) && uri in review.photos) review.set(uri, inspect(uri))
        }
        review.pairLivePhotos(app)
        inspecting = false
    }
    val editing = review.editor
    if (editing != null) {
        PickedPhotoCropDialog(editing, onDismiss = { review.editor = null }, onSelected = { selected, crop ->
            if (review.editor === selected) {
                val source = review[selected.photo]
                if (source != null) review.set(source.uri, ChatPickedMedia(source.uri, source.details, crop?.takeUnless { it.unchanged }))
                review.editor = null
            }
        }, startEditing = true)
        return
    }
    RinloPageDialog(onDismissRequest = onDismiss) { close ->
        key(photos) {
            ChatMediaReviewScreen(
                count = photos.size, initialIndex = photos.indexOf(review.selected),
                failed = { !review.pending(photos[it]) && review[photos[it]] == null },
                ready = { review[photos[it]] != null && (!inspecting || it != photos.lastIndex) },
                editable = { !inspecting && review[photos[it]]?.let { item -> item.still && !item.motion } == true },
                onPage = { review.select(photos[it]) },
                onBack = close,
                onRemove = { index ->
                    if (photos === review.photos) {
                        review.select(photos[index])
                        review.remove()
                    }
                },
                onEdit = { index ->
                    val item = review[photos[index]]
                    if (item != null && item.still) {
                        review.select(item.uri)
                        val region = item.crop
                        review.editor = request.copy(photos = listOf(item.uri), index = 0,
                            regions = if (region == null) emptyMap() else mapOf(item.uri to region))
                    }
                },
                onConfirm = onConfirm,
                thumbnail = { index -> review[photos[index]]?.let { ChatMediaThumbnail(it) } },
            ) { index ->
                review[photos[index]]?.let { item ->
                    key(item) {
                        if (item.details.isVideo) ChatPreviewMedia(item.uri, item.details.name, onLongPress = null)
                        else Box(Modifier.fillMaxSize()) {
                            PickedPhotoPreview(item.uri, Modifier.fillMaxSize(), item.crop,
                                onUnavailable = { if (review[item.uri] === item) review.set(item.uri, null) })
                            if (item.motion) MotionPhotoOverlay(item, Modifier.matchParentSize(), load = { item.readPhoto(app) })
                        }
                    }
                }
            }
        }
    }
}

// Thumbnail providers may run in other processes. Keep large decodes out of the scrolling strip.
private val thumbnailLoader = Dispatchers.IO.limitedParallelism(1)

@Composable
private fun ChatMediaThumbnail(media: ChatPickedMedia) {
    val context = LocalContext.current.applicationContext
    val image by produceState<Bitmap?>(null, media) {
        value = withTimeoutOrNull(5_000) {
            suspendCancellableCoroutine { continuation ->
                val cancellation = CancellationSignal()
                continuation.invokeOnCancellation {
                    Dispatchers.IO.dispatch(EmptyCoroutineContext) { runCatching { cancellation.cancel() } }
                }
                thumbnailLoader.dispatch(EmptyCoroutineContext) {
                    if (continuation.isActive) {
                        val result = try {
                            context.contentResolver.loadThumbnail(media.uri, Size(192, 192), cancellation)
                        } catch (_: Exception) { null }
                        continuation.resume(result)
                    }
                }
            }
        }
    }
    image?.let {
        Image(it.asImageBitmap(), contentDescription = media.details.name, modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop)
    }
}
