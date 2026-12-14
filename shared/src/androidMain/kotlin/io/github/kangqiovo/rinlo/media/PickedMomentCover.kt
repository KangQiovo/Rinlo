package io.github.kangqiovo.rinlo.media

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Size
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val CoverSide = 480
private val coverDispatcher = Dispatchers.IO.limitedParallelism(2)

/** A local, bounded picker thumbnail. No export, network upload or persistent URI grant. */
suspend fun pickedMomentCover(context: Context, uri: Uri): Bitmap? = withContext(coverDispatcher) {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrBlank()) return@withContext null
    val resolver = context.contentResolver
    try {
        // MediaStore and the system picker can usually serve a thumbnail without opening the movie.
        val thumb = try {
            resolver.loadThumbnail(uri, Size(CoverSide, CoverSide), null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        currentCoroutineContext().ensureActive()
        if (thumb != null) return@withContext thumb
        if (resolver.getType(uri)?.startsWith("video/") == true) {
            resolver.openAssetFileDescriptor(uri, "r")?.use { asset ->
                MediaMetadataRetriever().use { retriever ->
                    if (asset.declaredLength >= 0) {
                        retriever.setDataSource(asset.fileDescriptor, asset.startOffset, asset.declaredLength)
                    } else retriever.setDataSource(asset.fileDescriptor)
                    currentCoroutineContext().ensureActive()
                    retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, CoverSide, CoverSide)
                }
            }
        } else {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                val width = info.size.width
                val height = info.size.height
                require(width > 0 && height > 0 && width.toLong() * height <= 120_000_000L)
                val longest = maxOf(width, height)
                if (longest > CoverSide) decoder.setTargetSize(
                    (width.toLong() * CoverSide / longest).toInt().coerceAtLeast(1),
                    (height.toLong() * CoverSide / longest).toInt().coerceAtLeast(1),
                )
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
