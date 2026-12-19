package io.github.kangqiovo.rinlo

import android.content.ContentResolver
import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.widget.ImageView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import io.github.kangqiovo.rinlo.media.AndroidPhotoCropSelection
import io.github.kangqiovo.rinlo.media.PhotoCropRegion
import io.github.kangqiovo.rinlo.media.readPhotoCropSelection
import io.github.kangqiovo.rinlo.ui.ZoomableMedia
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.photo_preview_title
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

/** Only the visible selection is decoded. Keep animations live and never create a temporary file. */
@Composable
internal fun PickedPhotoPreview(
    uri: Uri,
    modifier: Modifier = Modifier,
    region: PhotoCropRegion? = null,
    motion: (suspend () -> ByteArray?)? = null,
    onReady: () -> Unit = {},
    onUnavailable: () -> Unit = {},
) {
    val app = LocalContext.current.applicationContext
    val label = stringResource(Res.string.photo_preview_title)
    val failed by rememberUpdatedState(onUnavailable)
    val ready by rememberUpdatedState(onReady)
    var image by remember(uri, region) { mutableStateOf<Drawable?>(null) }
    LaunchedEffect(uri, region) {
        try {
            val selected = withContext(Dispatchers.IO) { decodeSelectedPhoto(app, uri, region) }
            if (selected == null) failed() else {
                image = selected
                ready()
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed()
        }
    }
    val picture = image ?: return
    ZoomableMedia(picture, picture.intrinsicWidth.toFloat() / picture.intrinsicHeight, modifier, motion = motion) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context -> ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER } },
            update = { view ->
                view.contentDescription = label
                if (view.drawable !== picture) {
                    (view.drawable as? AnimatedImageDrawable)?.stop()
                    view.setImageDrawable(picture)
                    (picture as? AnimatedImageDrawable)?.start()
                }
            },
            onRelease = { view ->
                (view.drawable as? AnimatedImageDrawable)?.stop()
                view.setImageDrawable(null)
            },
        )
    }
}

private suspend fun decodeSelectedPhoto(app: Context, uri: Uri, region: PhotoCropRegion?): Drawable? {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
    if (region != null) {
        val source = readPhotoCropSelection(app, uri) as? AndroidPhotoCropSelection.Still ?: return null
        return source.document.use { BitmapDrawable(app.resources, it.preview(region, 1440)) }
    }
    return ImageDecoder.decodeDrawable(ImageDecoder.createSource(app.contentResolver, uri)) { decoder, info, _ ->
        val width = info.size.width
        val height = info.size.height
        require(width > 0 && height > 0 && width.toLong() * height <= 120_000_000L)
        val limit = if (info.isAnimated) 960f else 1440f
        val scale = minOf(1f, limit / maxOf(width, height))
        decoder.setTargetSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
    }
}
