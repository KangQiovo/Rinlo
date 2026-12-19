package io.github.kangqiovo.rinlo

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.CancellationSignal
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume

internal const val InlineImageLimit = 8 * 1024 * 1024
// In-memory drafts, image editing and the native GIF optimizer have a separate processing budget.
internal const val ChatImageWorkLimit = 32L * 1024 * 1024
private val frameExtraction = Semaphore(1)

/** Only local, granted content and an app-owned compressed variant are accepted. */
internal suspend fun chatVideoCover(
    context: Context, uri: Uri?, prepared: File? = null, shared: ExternalShareSnapshot? = null,
): ByteArray? =
    frameExtraction.withPermit {
        withContext(Dispatchers.IO) {
            try {
                MediaMetadataRetriever().use { reader ->
                    when {
                        shared != null -> reader.setDataSource(shared.descriptor, 0L, shared.size)
                        prepared != null -> prepared.inputStream().use { reader.setDataSource(it.fd) }
                        uri != null && uri.scheme == ContentResolver.SCHEME_CONTENT ->
                            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                                if (descriptor.declaredLength < 0L) reader.setDataSource(descriptor.fileDescriptor)
                                else reader.setDataSource(descriptor.fileDescriptor, descriptor.startOffset, descriptor.declaredLength)
                            } ?: return@withContext null
                        else -> return@withContext null
                    }
                    // Prefer a representative frame over a potentially black first frame.
                    val time = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                        ?.coerceIn(0L, 5_000L)?.times(100L) ?: -1L
                    val frame = reader.getScaledFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST, 640, 640)
                        ?: reader.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 640, 640)
                        ?: return@withContext null
                    try {
                        val encoded = ByteArrayOutputStream()
                        if (!frame.compress(Bitmap.CompressFormat.JPEG, 82, encoded) || encoded.size() !in 1..262144) null
                        else encoded.toByteArray()
                    } finally {
                        frame.recycle()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
    }

/** Consume the entire verified stream, keeping only a bounded prefix for long GIFs. */
internal class InlineImageSink(size: Long, gif: Boolean = false) : OutputStream() {
    private val expected = size.also {
        require(it in 1L..(if (gif) ChatImageWorkLimit else InlineImageLimit.toLong()))
    }.toInt()
    private var bytes: ByteArray? = ByteArray(minOf(expected, InlineImageLimit))
    private var count = 0

    override fun write(value: Int) {
        val target = checkNotNull(bytes)
        if (count == expected) throw IOException()
        if (count < target.size) target[count] = value.toByte()
        count++
    }

    override fun write(source: ByteArray, start: Int, length: Int) {
        val target = checkNotNull(bytes)
        if (length !in 0..(expected - count) || start !in 0..(source.size - length)) throw IOException()
        if (count < target.size) source.copyInto(target, count, start, start + minOf(length, target.size - count))
        count += length
    }

    fun take(): ByteArray? {
        val held = bytes?.takeIf { count == expected } ?: return null
        bytes = null
        if (expected == held.size) return held
        return try { held.gifFramePreview() } finally { held.fill(0) }
    }
    fun discard() { bytes?.fill(0); bytes = null }
}

/**
 * Build a display-only animation that ends at a complete GIF image block. Never look for magic
 * bytes in compressed image data. The original verified attachment remains untouched for playback.
 */
internal fun ByteArray.gifFramePreview(): ByteArray? {
    if (size < 13 || !hasGifSignature()) return null
    fun byte(at: Int) = this[at].toInt() and 255
    fun table(flags: Int) = if (flags and 128 == 0) 0 else 6 shl (flags and 7)
    val end = minOf(size, InlineImageLimit - 1)
    var cursor = 13 + table(byte(10))
    var complete = 0
    var frames = 0
    blocks@ while (cursor < end && frames < 120) {
        val type = byte(cursor++)
        when (type) {
            0x21 -> cursor++ // Extension label, then sub-blocks.
            0x2c -> {
                if (end - cursor < 10) break
                cursor += 9 + table(byte(cursor + 8)) + 1 // Descriptor, local palette, LZW code size.
            }
            else -> break
        }
        while (true) {
            if (cursor >= end) break@blocks
            val count = byte(cursor++)
            if (count == 0) break
            cursor += count
        }
        if (type == 0x2c) {
            complete = cursor
            frames++
        }
    }
    if (complete == 0) return null
    return copyOf(complete + 1).also { it[complete] = 0x3b }
}

private val signatureWorkers = Dispatchers.IO.limitedParallelism(2)

internal suspend fun isChatGif(context: Context, uri: Uri): Boolean = probeChatGif(context, uri) == true

/** Null means unreadable or timed out. A single remote provider must not block the rest of a selection. */
internal suspend fun probeChatGif(context: Context, uri: Uri): Boolean? {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
    return withTimeoutOrNull(8_000L) {
        suspendCancellableCoroutine<Boolean?> { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation {
                Dispatchers.IO.dispatch(EmptyCoroutineContext) { runCatching { signal.cancel() } }
            }
            signatureWorkers.dispatch(EmptyCoroutineContext) {
                if (continuation.isActive) {
                    val signature = try {
                        context.contentResolver.openAssetFileDescriptor(uri, "r", signal)?.use { descriptor ->
                            descriptor.createInputStream().use { it.readNBytes(6).hasGifSignature() }
                        }
                    } catch (_: Exception) { null }
                    continuation.resume(signature)
                }
            }
        }
    }
}

internal fun ByteArray.hasGifSignature(): Boolean {
    if (size < 6) return false
    val signature = String(this, 0, 6, Charsets.US_ASCII)
    return signature == "GIF87a" || signature == "GIF89a"
}
