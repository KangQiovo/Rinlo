package io.github.kangqiovo.rinlo.media

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface AndroidPhotoCropSelection {
    data class Still(val document: AndroidPhotoCropDocument) : AndroidPhotoCropSelection
    data object KeepOriginal : AndroidPhotoCropSelection
    data object Unavailable : AndroidPhotoCropSelection
}

/** The editor owns this decoded bitmap until its UI has been removed and any encoding is finished. */
class AndroidPhotoCropDocument internal constructor(val bitmap: Bitmap) : AutoCloseable {
    private val lock = Any()

    /** Caller owns the preview. Render it directly, without a lossy JPEG round trip. */
    fun preview(region: PhotoCropRegion, maximumSide: Int): Bitmap {
        require(maximumSide in 1..PhotoCropDecodeSide)
        return synchronized(lock) { renderCrop(bitmap, region, maximumSide) }
    }

    /** Encode precisely the displayed upright selection. JPEG output contains no input metadata. */
    suspend fun encode(region: PhotoCropRegion, maximumSide: Int, maximumBytes: Int): ByteArray? {
        require(maximumSide in 1..PhotoCropDecodeSide && maximumBytes > 0)
        var undelivered: ByteArray? = null
        try {
            return withContext(Dispatchers.IO) {
                synchronized(lock) {
                    if (bitmap.isRecycled) null else encodeCrop(bitmap, region, maximumSide, maximumBytes)
                }.also { undelivered = it }
            }.also { undelivered = null }
        } finally {
            undelivered?.fill(0)
        }
    }

    /** Render an edited still from the displayed bitmap, retaining any authenticated motion track. */
    suspend fun encodePhotoCopy(original: ByteArray, region: PhotoCropRegion, maximumBytes: Int): ByteArray? {
        var pending: ByteArray? = null
        try {
            return withContext(Dispatchers.IO) {
                val clip = motionPhoto(original)
                val cover = encode(region, PhotoCropDecodeSide, maximumBytes) ?: return@withContext null
                pending = if (clip == null) cover else try {
                    attachMotion(cover, original, clip, maximumBytes)
                } finally {
                    cover.fill(0)
                }
                pending
            }.also { pending = null }
        } finally {
            pending?.fill(0)
        }
    }

    override fun close() {
        synchronized(lock) { if (!bitmap.isRecycled) bitmap.recycle() }
    }
}

/** Opens only a caller-selected URI. Animated media remains eligible for the original-file path. */
suspend fun readPhotoCropSelection(context: Context, image: Uri): AndroidPhotoCropSelection {
    if (image.scheme != ContentResolver.SCHEME_CONTENT) return AndroidPhotoCropSelection.Unavailable
    var undelivered: Bitmap? = null
    try {
        return withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            if (resolver.getType(image)?.startsWith("video/", ignoreCase = true) == true) {
                return@withContext AndroidPhotoCropSelection.KeepOriginal
            }
            val bitmap = decodePhotoCrop(ImageDecoder.createSource(resolver, image)).also { undelivered = it }
            AndroidPhotoCropSelection.Still(AndroidPhotoCropDocument(bitmap))
        }.also { undelivered = null }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: OriginalPhotoMedia) {
        return AndroidPhotoCropSelection.KeepOriginal
    } catch (_: Exception) {
        return AndroidPhotoCropSelection.Unavailable
    } finally {
        undelivered?.recycle()
    }
}

private class OriginalPhotoMedia : RuntimeException()

/** GIF editing uses the first frame for the controls and the full animation for export. */
suspend fun readPreviewCropDocument(original: ByteArray, editGif: Boolean): AndroidPhotoCropDocument {
    var pending: AndroidPhotoCropDocument? = null
    try {
        return withContext(Dispatchers.IO) {
            val source = ImageDecoder.createSource(ByteBuffer.wrap(original))
            AndroidPhotoCropDocument(decodePhotoCrop(source, editGif)).also { pending = it }
        }.also { pending = null }
    } finally {
        pending?.close()
    }
}

private fun decodePhotoCrop(source: ImageDecoder.Source, editGif: Boolean = false) =
    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        val gif = info.mimeType.equals("image/gif", true)
        if (gif != editGif || info.isAnimated && !gif) throw OriginalPhotoMedia()
        val width = info.size.width
        val height = info.size.height
        require(width > 0 && height > 0 && width.toLong() * height <= PhotoCropMaximumSourcePixels)
        val scale = minOf(1f, PhotoCropDecodeSide.toFloat() / maxOf(width, height))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
    }

/** Keep the complete movie paired with a re-rendered cover. Never flatten an animation. */
suspend fun editBannerJpeg(source: ByteArray, region: PhotoCropRegion, stillLimit: Int, motionLimit: Int): ByteArray? {
    var pending: ByteArray? = null
    try {
        return withContext(Dispatchers.IO) {
            val clip = motionPhoto(source)
            val budget = minOf(stillLimit, motionLimit - (clip?.length ?: 0) - 1024)
            if (budget <= 0) return@withContext null
            val bitmap = decodePhotoCrop(ImageDecoder.createSource(ByteBuffer.wrap(source)))
            val cover = try { encodeCrop(bitmap, region, 1920, budget) } finally { bitmap.recycle() }
                ?: return@withContext null
            pending = if (clip == null) cover else {
                try { attachMotion(cover, source, clip, motionLimit, stillLimit) } finally { cover.fill(0) }
            }
            pending
        }.also { pending = null }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        return null
    } finally {
        pending?.fill(0)
    }
}

private fun renderCrop(source: Bitmap, region: PhotoCropRegion, maximumSide: Int): Bitmap {
    val edits = region.edits
    val w = if (edits.swapsAxes) source.height else source.width
    val h = if (edits.swapsAxes) source.width else source.height
    val crop = RectF(region.left * w, region.top * h, region.right * w, region.bottom * h)
    val scale = minOf(1f, maximumSide.toFloat() / maxOf(crop.width(), crop.height()))
    val width = (crop.width() * scale).roundToInt().coerceAtLeast(1)
    val height = (crop.height() * scale).roundToInt().coerceAtLeast(1)
    val cropped = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val output = Matrix()
    check(output.setRectToRect(crop, RectF(0f, 0f, width.toFloat(), height.toFloat()), Matrix.ScaleToFit.FILL))
    val transform = Matrix().apply {
        postTranslate(-source.width * 0.5f, -source.height * 0.5f)
        postRotate(edits.turns * 90f)
        if (edits.mirrored) postScale(-1f, 1f)
        postTranslate(w * 0.5f, h * 0.5f)
        postConcat(output)
    }
    val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        edits.colorMatrix()?.let { colorFilter = ColorMatrixColorFilter(it) }
    }
    Canvas(cropped).apply {
        drawColor(Color.WHITE)
        drawBitmap(source, transform, paint)
    }
    return cropped
}

private fun encodeCrop(source: Bitmap, region: PhotoCropRegion, maximumSide: Int, maximumBytes: Int): ByteArray? {
    val cropped = renderCrop(source, region, maximumSide)
    try {
        return WipedPhotoOutput().use { output ->
            if (!cropped.compress(Bitmap.CompressFormat.JPEG, 88, output) || output.size() !in 1..maximumBytes) null
            else output.toByteArray()
        }
    } finally {
        cropped.recycle()
    }
}

private class WipedPhotoOutput : ByteArrayOutputStream() {
    override fun close() {
        buf.fill(0)
        super.close()
    }
}

private const val PhotoCropDecodeSide = 2_048
private const val PhotoCropMaximumSourcePixels = 120_000_000L
