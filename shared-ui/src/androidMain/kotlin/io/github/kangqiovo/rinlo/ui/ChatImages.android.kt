package io.github.kangqiovo.rinlo.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentResolver
import android.graphics.ImageDecoder
import android.os.PersistableBundle
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.TransferableContent
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal actual suspend fun decodeDirectImage(bytes: ByteArray, maximumSide: Int): ImageBitmap? = try {
    withContext(Dispatchers.Default) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, image, _ ->
            val width = image.size.width
            val height = image.size.height
            require(width > 0 && height > 0 && width.toLong() * height <= 100_000_000L)
            val ratio = minOf(1f, maximumSide.toFloat() / maxOf(width, height))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize((width * ratio).roundToInt().coerceAtLeast(1), (height * ratio).roundToInt().coerceAtLeast(1))
        }.asImageBitmap()
    }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
} finally {
    bytes.fill(0)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal actual fun rememberDirectImageReceiver(onImageUri: ((String) -> Unit)?): Modifier {
    val current = rememberUpdatedState(onImageUri)
    val listener = remember {
        object : ReceiveContentListener {
            override fun onReceive(transferableContent: TransferableContent): TransferableContent? {
                val stage = current.value ?: return transferableContent
                if (!transferableContent.hasMediaType(MediaType.Image)) return transferableContent
                var staged = false
                return transferableContent.consume { item ->
                    val uri = item.uri?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT } ?: return@consume false
                    if (!staged) {
                        stage(uri.toString())
                        staged = true
                    }
                    true
                }
            }
        }
    }
    return if (onImageUri != null) Modifier.contentReceiver(listener) else Modifier
}

@Composable
internal actual fun rememberCopyDirectText(): (String) -> Unit {
    val context = LocalContext.current
    return remember(context) {
        { text ->
            val clip = ClipData.newPlainText("Rinlo", text)
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
        }
    }
}
