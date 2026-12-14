package io.github.kangqiovo.rinlo.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.Image
import android.net.Uri
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

// No code or any other kind of QR means keep scanning, with no UI event.
// Never pass untrusted barcode text to a URL handler, a log or saved state.
internal class FriendQrHit(val uid: String)

internal class FriendQrPixels(private val bytes: ByteArray, private val width: Int, private val height: Int) {
    fun decode(fromAlbum: Boolean = false): FriendQrHit? {
        val source = PlanarYUVLuminanceSource(bytes, width, height, 0, 0, width, height, false)
        val hints = if (fromAlbum) mapOf(DecodeHintType.TRY_HARDER to true) else emptyMap()
        val reader = QRCodeReader()
        try {
            // ZXing locates the three finder patterns independent of camera/display rotation.
            for (plane in listOf(source, source.invert())) {
                try {
                    val result = reader.decode(BinaryBitmap(HybridBinarizer(plane)), hints)
                    return parseFriendQr(result.text.orEmpty())?.let(::FriendQrHit)
                } catch (_: ReaderException) {
                    // No complete code in this polarity.
                } finally {
                    reader.reset()
                }
            }
            return null
        } finally {
            bytes.fill(0)
        }
    }
}

/** Copy only the visible square of the Y plane. The camera image can close before CPU work starts. */
internal fun Image.friendQrSquare(): FriendQrPixels {
    val crop = cropRect
    val side = minOf(crop.width(), crop.height())
    val left = crop.left + (crop.width() - side) / 2
    val top = crop.top + (crop.height() - side) / 2
    val y = planes.first()
    val source = y.buffer.duplicate()
    val start = source.position() + top * y.rowStride + left * y.pixelStride
    val output = ByteArray(side * side)
    for (row in 0 until side) {
        val offset = start + row * y.rowStride
        if (y.pixelStride == 1) {
            source.position(offset)
            source.get(output, row * side, side)
        } else {
            for (column in 0 until side) output[row * side + column] = source.get(offset + column * y.pixelStride)
        }
    }
    return FriendQrPixels(output, side, side)
}

internal suspend fun decodeFriendQrImage(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
    if (uri.scheme != "content" || uri.authority.isNullOrBlank()) return@withContext null
    try {
        // ImageDecoder applies EXIF rotation. Limit both the encoded dimensions and the decoded
        // software bitmap before allocating pixel storage. No file copy or full-size RGBA array.
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            require(w > 0 && h > 0 && w.toLong() * h <= 100_000_000L)
            val scale = minOf(1f, 1_600f / maxOf(w, h))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_LOW_RAM
            decoder.setTargetSize((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1))
        }
        val pixels = try {
            ensureActive()
            bitmap.friendQrPixels()
        } finally {
            bitmap.recycle()
        }
        ensureActive()
        pixels.decode(fromAlbum = true)?.uid
    } catch (_: Exception) {
        ensureActive()
        null
    }
}

private fun Bitmap.friendQrPixels(): FriendQrPixels {
    val width = this.width
    val height = this.height
    val luminance = ByteArray(width * height)
    val row = IntArray(width)
    for (y in 0 until height) {
        getPixels(row, 0, width, 0, y, width, 1)
        for (x in row.indices) {
            val color = row[x]
            val alpha = color ushr 24
            val gray = ((color ushr 16 and 255) + 2 * (color ushr 8 and 255) + (color and 255)) / 4
            // Treat transparent pixels as paper, including the quiet zone of a shared PNG.
            luminance[y * width + x] = (255 - (255 - gray) * alpha / 255).toByte()
        }
    }
    return FriendQrPixels(luminance, width, height)
}
