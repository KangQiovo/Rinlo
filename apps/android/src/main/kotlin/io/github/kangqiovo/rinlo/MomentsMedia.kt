package io.github.kangqiovo.rinlo

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.kangqiovo.rinlo.media.PhotoCropRegion
import io.github.kangqiovo.rinlo.media.editBannerJpeg
import io.github.kangqiovo.rinlo.media.motionPhoto
import io.github.kangqiovo.rinlo.media.readPickedMotionPhoto
import io.github.kangqiovo.rinlo.session.MOMENTS_MEDIA_LIMIT_BYTES
import io.github.kangqiovo.rinlo.session.MOMENTS_MOTION_LIMIT_BYTES
import io.github.kangqiovo.rinlo.session.MOMENTS_VIDEO_DURATION_LIMIT_MS
import io.github.kangqiovo.rinlo.session.momentsMediaByteLimit
import io.github.kangqiovo.rinlo.ui.MomentsIssue
import io.github.kangqiovo.rinlo.ui.MomentsMediaReference
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import io.github.kangqiovo.rinlo.session.MomentUploadControl
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

internal suspend fun readMomentsImage(context: Context, uri: Uri, banner: Boolean): ByteArray? =
    withContext(Dispatchers.IO) {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return@withContext null
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        val decoded = decodeSized(source, if (banner) 1_500 else 1_920, stillOnly = true)
        try {
            val cropped = if (banner) {
                val width = minOf(decoded.width, decoded.height * 3)
                val height = minOf(decoded.height, decoded.width / 3).coerceAtLeast(1)
                Bitmap.createBitmap(decoded, (decoded.width - width) / 2, (decoded.height - height) / 2, width, height)
            } else decoded
            try {
                ByteArrayOutputStream().use { output ->
                    if (!cropped.compress(Bitmap.CompressFormat.JPEG, 86, output) ||
                        output.size() > MOMENTS_MEDIA_LIMIT_BYTES
                    ) null else output.toByteArray()
                }
            } finally {
                if (cropped !== decoded) cropped.recycle()
            }
        } finally {
            decoded.recycle()
        }
    }

internal suspend fun decodeMomentsImage(bytes: ByteArray, preview: Boolean): ImageBitmap =
    withContext(Dispatchers.Default) {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        decodeSized(source, if (preview) 1_920 else 560).asImageBitmap()
    }

private fun decodeSized(source: ImageDecoder.Source, limit: Int, stillOnly: Boolean = false): Bitmap =
    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        require(!stillOnly || !info.isAnimated)
        val width = info.size.width
        val height = info.size.height
        require(width > 0 && height > 0 && width.toLong() * height <= 120_000_000L)
        val scale = minOf(1.0, limit.toDouble() / max(width, height))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
    }

internal suspend fun uploadEditedBanner(
    api: MomentsApi, id: String, crop: PhotoCropRegion,
): MomentsMediaReference {
    val source = api.media(id)
    try {
        val animated = source.hasGifSignature()
        val live = !animated && withContext(Dispatchers.Default) { motionPhoto(source) != null }
        val result = if (animated) {
            ChatGifOptimizer.edit(source, MOMENTS_MEDIA_LIMIT_BYTES, crop)
        } else {
            editBannerJpeg(source, crop, MOMENTS_MEDIA_LIMIT_BYTES, MOMENTS_MOTION_LIMIT_BYTES)
        } ?: throw MomentsRequestFailure(MomentsIssue.BANNER)
        try {
            val mime = if (animated) "image/gif" else "image/jpeg"
            val media = api.uploadMedia(mime, result.size.toLong(), { result.inputStream() }, banner = true)
            if (media.motion != live) throw MomentsRequestFailure(MomentsIssue.MOTION)
            return media
        } finally { result.fill(0) }
    } finally { source.fill(0) }
}

internal suspend fun uploadPickedMoment(
    context: Context,
    api: MomentsApi,
    uri: Uri,
    banner: Boolean,
    crop: PhotoCropRegion? = null,
    onProgress: (Long, Long) -> Unit = { _, _ -> },
    motion: Boolean = false,
    companion: Uri? = null,
): MomentsMediaReference {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw MomentsRequestFailure(MomentsIssue.MEDIA)
    if (motion) {
        val original = readPickedMotionPhoto(context, uri, companion, publication = true)
            ?: throw MomentsRequestFailure(MomentsIssue.MOTION)
        val bytes = if (banner && crop != null) try {
            editBannerJpeg(original, crop, MOMENTS_MEDIA_LIMIT_BYTES, MOMENTS_MOTION_LIMIT_BYTES)
                ?: throw MomentsRequestFailure(MomentsIssue.MOTION)
        } finally { original.fill(0) } else original
        try {
            currentCoroutineContext()[MomentUploadControl]?.checkpoint()
            return api.uploadMedia("image/jpeg", bytes.size.toLong(), { bytes.inputStream() }, onProgress, banner)
                .also { if (!it.motion) throw MomentsRequestFailure(MomentsIssue.MOTION) }
        } catch (failure: MomentsRequestFailure) {
            if (failure.status in setOf(400, 413, 415)) throw MomentsRequestFailure(MomentsIssue.MOTION)
            throw failure
        } finally { bytes.fill(0) }
    }
    var staged: File? = null
    try {
        val original = if (crop != null) null else try {
            withContext(Dispatchers.IO) {
                val resolver = context.contentResolver
                val asset = resolver.openAssetFileDescriptor(uri, "r") ?: throw IOException()
                asset.use {
                    val input = asset.createInputStream().buffered()
                    val mime = input.originalMomentsMime()?.takeUnless {
                        it == "video/mp4" && resolver.getType(uri)?.startsWith("image/") == true
                    }
                    if (banner && mime != "image/gif") throw MomentsRequestFailure(MomentsIssue.BANNER)
                    if (mime == null) return@use null
                    val maximum = checkNotNull(momentsMediaByteLimit(mime)).toLong()
                    // Most picker URIs are seekable and have an exact length. Stream these directly
                    // from the grant, without spending time or another 500 MiB staging the movie.
                    val length = asset.length
                    if (length > maximum) throw MomentsRequestFailure(MomentsIssue.MEDIA)
                    if (length > 0 && asset.parcelFileDescriptor.statSize >= 0) {
                        if (mime == "video/mp4") validateMomentMovie(asset.fileDescriptor, asset.startOffset, length)
                        return@use MomentsOriginal(mime, length) { resolver.openInputStream(uri) ?: throw IOException() }
                    }
                    // Pipe-backed providers need a measured, seekable copy for validation and upload.
                    val file = newMomentsUpload(context).also { staged = it }
                    val size = copyMomentOriginal(input, file, maximum)
                    if (mime == "video/mp4") file.inputStream().use { validateMomentMovie(it.fd, 0L, size) }
                    MomentsOriginal(mime, size, file::inputStream)
                }
            }
        } catch (_: IOException) {
            throw MomentsRequestFailure(MomentsIssue.MEDIA)
        } catch (_: SecurityException) {
            throw MomentsRequestFailure(MomentsIssue.MEDIA)
        }
        if (original != null) {
            currentCoroutineContext().ensureActive()
            currentCoroutineContext()[MomentUploadControl]?.checkpoint()
            return api.uploadMedia(original.mime, original.size, original.openSource, onProgress, banner = banner)
        }
        val bytes = try {
            if (crop == null) readMomentsImage(context, uri, banner)
            else encodePickedPhotoCrop(context, uri, crop, if (banner) 1_500 else 1_920, MOMENTS_MEDIA_LIMIT_BYTES)
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: SecurityException) {
            null
        } ?: throw MomentsRequestFailure(if (banner) MomentsIssue.IMAGE else MomentsIssue.MEDIA)
        try {
            currentCoroutineContext().ensureActive()
            currentCoroutineContext()[MomentUploadControl]?.checkpoint()
            return api.uploadMedia("image/jpeg", bytes.size.toLong(), { bytes.inputStream() }, onProgress, banner = banner)
        } finally { bytes.fill(0) }
    } finally {
        withContext(NonCancellable + Dispatchers.IO) { staged?.delete() }
    }
}

private fun validateMomentMovie(descriptor: FileDescriptor, offset: Long, length: Long) {
    try {
        MediaMetadataRetriever().use { media ->
            media.setDataSource(descriptor, offset, length)
            val duration = media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            require(duration != null && duration in 1..MOMENTS_VIDEO_DURATION_LIMIT_MS)
            require(media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes")
        }
    } catch (_: RuntimeException) {
        throw MomentsRequestFailure(MomentsIssue.MEDIA)
    }
}

private fun BufferedInputStream.originalMomentsMime(): String? {
    mark(12)
    val prefix = readNBytes(12)
    reset()
    return try {
        when {
            prefix.size >= 6 && (prefix.decodeToString(0, 6) == "GIF87a" || prefix.decodeToString(0, 6) == "GIF89a") -> "image/gif"
            prefix.size >= 12 && prefix.decodeToString(4, 8) == "ftyp" -> "video/mp4"
            else -> null
        }
    } finally { prefix.fill(0) }
}

private suspend fun copyMomentOriginal(input: BufferedInputStream, destination: File, maximum: Long): Long {
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    try {
        destination.outputStream().buffered().use { output ->
            while (true) {
                currentCoroutineContext().ensureActive()
                currentCoroutineContext()[MomentUploadControl]?.checkpoint()
                if (total % (4 * 1024 * 1024) == 0L && destination.usableSpace < 32L * 1024 * 1024) throw IOException()
                val read = runInterruptible { input.read(buffer, 0, minOf(buffer.size.toLong(), maximum - total + 1).toInt()) }
                if (read < 0) break
                if (read == 0 || total + read > maximum) throw MomentsRequestFailure(MomentsIssue.MEDIA)
                output.write(buffer, 0, read)
                total += read
            }
        }
    } finally { buffer.fill(0) }
    if (total == 0L) throw MomentsRequestFailure(MomentsIssue.MEDIA)
    return total
}

private class MomentsOriginal(val mime: String, val size: Long, val openSource: () -> InputStream)
private val momentsUploadLock = Any()
private val momentsUploadName = Regex("original-[0-9]{1,24}\\.tmp")
private var momentUploadsSwept = false

internal fun sweepStaleMomentUploads(context: Context) = synchronized(momentsUploadLock) {
    if (!momentUploadsSwept) {
        val root = momentsUploadRoot(context)
        if (!Files.isSymbolicLink(root.toPath())) root.listFiles()?.forEach { file ->
            if (momentsUploadName.matches(file.name) && file.isFile && !Files.isSymbolicLink(file.toPath())) file.delete()
        }
        momentUploadsSwept = true
    }
}

private fun newMomentsUpload(context: Context): File = synchronized(momentsUploadLock) {
    sweepStaleMomentUploads(context)
    val root = momentsUploadRoot(context)
    if (Files.isSymbolicLink(root.toPath()) || (!root.isDirectory && !root.mkdirs())) throw IOException()
    File.createTempFile("original-", ".tmp", root)
}

private fun momentsUploadRoot(context: Context): File = File(context.cacheDir, "rinlo-moments-upload")
