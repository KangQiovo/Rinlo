package io.github.kangqiovo.rinlo.media

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import io.github.kangqiovo.rinlo.session.ChatImageLimit
import io.github.kangqiovo.rinlo.session.MOMENTS_MEDIA_LIMIT_BYTES
import io.github.kangqiovo.rinlo.session.readChatImage
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// A large camera still can be downsampled without shortening its paired video.
// This only applies to user-selected input. The wire format retains its 16 MiB bound.
private const val CameraInputLimit = 2 * ChatImageLimit

/**
 * Normalize an HEIC container or a selected Apple Live Photo pair for JPEG-only upload paths.
 * The result is independent of both inputs. The caller owns and wipes all three arrays.
 * Must run off the main thread. Never turn a failed merge into a silent still-only upload.
 */
fun normalizeMotionPhoto(
    image: ByteArray, pairedVideo: ByteArray? = null, maxCoverBytes: Int = ChatImageLimit,
    renderCover: Boolean = false,
): ByteArray? {
    if (maxCoverBytes <= 0 || image.size > CameraInputLimit || (pairedVideo?.size ?: 0) > ChatImageLimit) return null
    val embedded = motionPhoto(image)
    // An embedded movie already belongs to this cover. Never consume a second selection.
    if (embedded != null && pairedVideo != null) return null
    if (!renderCover && embedded != null && image.isJpeg() && embedded.offset + embedded.length <= ChatImageLimit) {
        val end = embedded.offset
        if (end <= maxCoverBytes && image[end - 2] == (-1).toByte() && image[end - 1] == 0xd9.toByte()) {
            return image.copyOf(end + embedded.length)
        }
    }
    val movie = embedded ?: pairedVideo?.movie() ?: return null
    val source = if (embedded != null) image else requireNotNull(pairedVideo)
    if (!renderCover && embedded == null && image.isJpeg()) {
        attachMotion(image, source, movie, ChatImageLimit, maxCoverBytes)?.let { return it }
    }
    // The receiver must be able to decode the still independently, including the XMP directory.
    // Budget before decoding to keep even a very large camera image out of the UI heap.
    val coverBudget = minOf(maxCoverBytes, ChatImageLimit - movie.length)
    if (coverBudget < 1024) return null
    return try {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(image))) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            require(!info.isAnimated && width > 0 && height > 0 && width.toLong() * height <= 100_000_000L)
            val side = if (renderCover) 2560f else 4096f
            val scale = minOf(1f, side / maxOf(width, height), sqrt(coverBudget * 2f / width / height))
            decoder.setTargetSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        var frame = bitmap
        try {
            for (quality in intArrayOf(94, 83, 82, 80)) {
                val cover = MotionCoverBuffer().use {
                    check(frame.compress(Bitmap.CompressFormat.JPEG, quality, it))
                    if (it.size() <= coverBudget) it.toByteArray() else null
                }
                if (cover != null) {
                    try {
                        attachMotion(cover, source, movie, ChatImageLimit, coverBudget)?.let { return it }
                    } finally { cover.fill(0) }
                }
                if (quality == 83 || quality == 82) {
                    val smaller = Bitmap.createScaledBitmap(frame, (frame.width * .68f).roundToInt().coerceAtLeast(1),
                        (frame.height * .68f).roundToInt().coerceAtLeast(1), true)
                    if (smaller !== frame) frame.recycle()
                    frame = smaller
                }
            }
            null
        } finally { frame.recycle() }
    } catch (_: Exception) {
        null
    }
}

private class MotionCoverBuffer : ByteArrayOutputStream() {
    override fun close() { buf.fill(0); super.close() }
}

private fun readCameraInput(context: Context, uri: Uri): ByteArray? {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
    return try {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { asset ->
            val size = asset.length
            if (size > CameraInputLimit || size == 0L) return null
            asset.createInputStream().use { input ->
                if (size < 0) {
                    val raw = input.readNBytes(CameraInputLimit + 1)
                    if (raw.size in 1..CameraInputLimit) raw else {
                        raw.fill(0)
                        null
                    }
                } else {
                    // Avoid doubling heap usage for large, seekable provider files.
                    val raw = ByteArray(size.toInt())
                    var complete = false
                    try {
                        complete = input.readNBytes(raw, 0, raw.size) == raw.size && input.read() == -1
                        raw.takeIf { complete }
                    } finally { if (!complete) raw.fill(0) }
                }
            }
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}

suspend fun isPickedMotionPhoto(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
    val bytes = readCameraInput(context, uri) ?: return@withContext false
    try { motionPhoto(bytes) != null } finally { bytes.fill(0) }
}

suspend fun readPickedMotionPhoto(
    context: Context, uri: Uri, companionUri: Uri?, publication: Boolean = false,
): ByteArray? = withContext(Dispatchers.IO) {
    val cover = readCameraInput(context, uri) ?: return@withContext null
    if (!publication && companionUri == null && cover.size <= ChatImageLimit) return@withContext cover
    try {
        val movie = if (companionUri == null) null else readChatImage(context, companionUri) ?: return@withContext null
        try {
            // Apply EXIF orientation before server-side metadata removal. Also handles 48/50 MP
            // stills even if their compressed JPEG would fit the 5 MiB budget.
            normalizeMotionPhoto(cover, movie, if (publication) MOMENTS_MEDIA_LIMIT_BYTES else ChatImageLimit,
                renderCover = publication)
        } finally { movie?.fill(0) }
    } finally { cover.fill(0) }
}
