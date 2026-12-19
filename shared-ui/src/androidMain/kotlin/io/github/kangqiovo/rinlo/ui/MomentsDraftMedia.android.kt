package io.github.kangqiovo.rinlo.ui

import android.content.ContentResolver
import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.widget.ImageView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.kangqiovo.rinlo.media.*
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

private val editedCovers = Semaphore(1)

@Composable
internal actual fun rememberDraftCover(item: MomentsLocalMedia): DraftCover? {
    val app = LocalContext.current.applicationContext
    val cover by produceState<DraftCover?>(null, item) {
        val bitmap = try {
            withTimeoutOrNull(15_000) {
                val uri = Uri.parse(item.uri)
                if (item.crop == null) pickedMomentCover(app, uri)
                else editedCovers.withPermit { app.croppedImage(uri, item.crop, 480) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        value = DraftCover(bitmap?.asImageBitmap())
    }
    return cover
}

private suspend fun Context.croppedImage(uri: Uri, crop: PhotoCropRegion, side: Int) = withContext(Dispatchers.IO) {
    val source = readPhotoCropSelection(this@croppedImage, uri) as? AndroidPhotoCropSelection.Still
    source?.document?.use { it.preview(crop, side) }
}

@Composable
internal actual fun DraftRemoveButton(label: String, onRemove: () -> Unit) {
    IconButton(onClick = onRemove, minWidth = 48.dp, minHeight = 48.dp,
        modifier = Modifier.labelIconAction(label, true, action = onRemove)) {
        Icon(rememberSymbolPainter(MiuixIcons.Symbol.Close1), null,
            Modifier.background(Color.Black.copy(alpha = 0.58f), CircleShape).padding(5.dp).size(16.dp),
            tint = Color.White)
    }
}

@Composable
internal actual fun DraftPhotoPreview(item: MomentsLocalMedia) {
    val app = LocalContext.current.applicationContext
    var attempt by remember(item) { mutableIntStateOf(0) }
    var failed by remember(item, attempt) { mutableStateOf(false) }
    var drawable by remember(item, attempt) { mutableStateOf<Drawable?>(null) }
    LaunchedEffect(item, attempt) {
        try {
            drawable = withTimeoutOrNull(20_000) {
                withContext(Dispatchers.IO) {
                    val uri = Uri.parse(item.uri)
                    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
                    val crop = item.crop
                    if (crop != null) {
                        BitmapDrawable(app.resources, checkNotNull(app.croppedImage(uri, crop, 1440)))
                    } else {
                        ImageDecoder.decodeDrawable(ImageDecoder.createSource(app.contentResolver, uri)) { decoder, info, _ ->
                            val width = info.size.width
                            val height = info.size.height
                            require(width > 0 && height > 0 && width.toLong() * height <= 120_000_000L)
                            val maximum = if (info.isAnimated) 960L else 1440L
                            val longest = maxOf(width, height)
                            if (longest > maximum) decoder.setTargetSize(
                                (width * maximum / longest).toInt().coerceAtLeast(1),
                                (height * maximum / longest).toInt().coerceAtLeast(1),
                            )
                        }
                    }
                }
            }
            failed = drawable == null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    val picture = drawable
    val label = stringResource(item.kind.label())
    if (picture == null) {
        DraftLoading(failed) { attempt++ }
        return
    }
    ZoomableMedia(item.id, picture.intrinsicWidth.toFloat() / picture.intrinsicHeight,
        motion = if (item.motion) ({
            readPickedMotionPhoto(app, Uri.parse(item.uri), item.pairedVideoUri?.let(Uri::parse))
        }) else null,
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ImageView(it).apply { scaleType = ImageView.ScaleType.FIT_CENTER } },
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

@Composable
internal actual fun DraftPhotoEditor(
    item: MomentsLocalMedia, onApply: (PhotoCropRegion?) -> Unit, back: () -> Unit,
) {
    val app = LocalContext.current.applicationContext
    var attempt by remember(item) { mutableIntStateOf(0) }
    var document by remember(item, attempt) { mutableStateOf<AndroidPhotoCropDocument?>(null) }
    var failed by remember(item, attempt) { mutableStateOf(false) }
    LaunchedEffect(item, attempt) {
        var owned: AndroidPhotoCropDocument? = null
        try {
            withTimeoutOrNull(20_000) {
                val source = readPhotoCropSelection(app, Uri.parse(item.uri)) as? AndroidPhotoCropSelection.Still
                owned = source?.document
            }
            document = owned
            failed = owned == null
            if (owned != null) awaitCancellation()
        } finally {
            owned?.close()
        }
    }
    val source = document
    if (source != null) {
        PhotoCropEditor(
            remember(source) { source.bitmap.asImageBitmap() }, PhotoCropShape.Free,
            onUsePhoto = { onApply(it.takeUnless { crop -> crop.unchanged }) }, onBack = back,
            startEditing = true, initialRegion = item.crop,
        )
    } else {
        RinloFrame(stringResource(Res.string.photo_crop_title), onBack = back) { top ->
            Box(Modifier.fillMaxSize().padding(top = top), contentAlignment = Alignment.Center) {
                DraftLoading(failed) { attempt++ }
            }
        }
    }
}

@Composable
private fun DraftLoading(failed: Boolean, retry: () -> Unit) {
    if (failed) Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AppText(stringResource(Res.string.photo_preview_failed), style = RinloType.detail)
        AppButton(stringResource(Res.string.file_preview_retry), retry, primary = false)
    } else DelayedPageContent { AppProgress(Modifier.size(30.dp)) }
}
