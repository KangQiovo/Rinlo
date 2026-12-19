package io.github.kangqiovo.rinlo

import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import io.github.kangqiovo.rinlo.chat.ChatFileDetails
import java.io.File
import java.io.FileDescriptor
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal suspend fun savePreviewToGallery(
    context: Context, file: File, isVideo: Boolean, current: () -> Boolean = { true },
): Boolean = PreviewGalleryExport(context, current).save(file, isVideo)

/** The caller retains the original bytes until the export has returned. */
internal suspend fun savePreviewToGallery(
    context: Context, bytes: ByteArray, current: () -> Boolean = { true },
): Boolean = PreviewGalleryExport(context, current).save(bytes)

/** One explicit save from a verified preview. Never reuse a sender's name or overwrite an earlier copy. */
internal class PreviewGalleryExport(
    private val context: Context,
    private val current: () -> Boolean,
    private val id: UUID = UUID.randomUUID(),
    private val confirmExport: (suspend () -> Unit)? = null,
) {
    suspend fun save(file: File, isVideo: Boolean): Boolean = guarded {
        // Hold one descriptor for detection and copying, even if the preview is unlinked mid-save.
        file.inputStream().use { input ->
            val size = input.channel.size()
            if (size <= 0) return@guarded false
            val header = input.readNBytes(128)
            input.channel.position(0L)
            val details = if (isVideo) inspectMovie(input.fd, size, header) else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFileDescriptor(input.fd, null, bounds)
                inspectReceivedPhoto(bounds, size)?.galleryImage(header)
            }
            input.channel.position(0L)
            publish(input, details ?: return@guarded false)
        }
    }

    suspend fun save(bytes: ByteArray): Boolean = guarded {
        val details = inspectReceivedPhoto(bytes)?.galleryImage(bytes) ?: return@guarded false
        bytes.inputStream().use { publish(it, details) }
    }

    private suspend fun allowed(): Boolean = withContext(Dispatchers.Main.immediate) { current() }

    private suspend fun guarded(save: suspend () -> Boolean): Boolean = withContext(Dispatchers.IO) {
        try {
            allowed() && save()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ensureActive()
            false
        }
    }

    private suspend fun publish(input: InputStream, media: ChatFileDetails): Boolean {
        val size = media.size ?: return false
        val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
        val collection = if (media.isVideo) MediaStore.Video.Media.getContentUri(volume)
            else MediaStore.Images.Media.getContentUri(volume)
        val directory = if (media.isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
        val values = ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, "Rinlo-$id." + media.name.substringAfterLast('.'))
            put(MediaColumns.MIME_TYPE, media.mimeType)
            put(MediaColumns.RELATIVE_PATH, "$directory/Rinlo")
            put(MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        if (!allowed()) return false
        val target = resolver.insert(collection, values) ?: return false
        var published = false
        try {
            resolver.openOutputStream(target, "w")?.use { output ->
                val buffer = ByteArray(256 * 1024)
                try {
                    var copied = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0 || copied + count > size || !allowed()) return false
                        output.write(buffer, 0, count)
                        copied += count
                    }
                    if (copied != size) return false
                } finally {
                    buffer.fill(0)
                }
            } ?: return false
            if (!allowed()) return false
            // A Moments author can narrow the audience while the editor or a large copy is open.
            if (confirmExport != null) {
                confirmExport.invoke()
                if (!allowed()) return false
            }
            val ready = ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }
            published = resolver.update(target, ready, null, null) == 1 && allowed()
            return published
        } finally {
            if (!published) try {
                resolver.delete(target, null, null)
            } catch (_: RuntimeException) {
                // A provider failure must not hide cancellation or report a successful save.
            }
        }
    }
}

private fun ByteArray.majorBrand(): String? =
    if (size >= 12 && decodeToString(4, 8) == "ftyp") decodeToString(8, 12) else null

private fun ChatFileDetails.galleryImage(header: ByteArray): ChatFileDetails = when (mimeType) {
    "image/heif", "image/heic" -> when (header.majorBrand()) {
        "avif", "avis" -> copy(name = "photo.avif", mimeType = "image/avif")
        "heic", "heix", "hevc", "hevx" -> copy(name = "photo.heic", mimeType = "image/heic")
        else -> copy(name = "photo.heif", mimeType = "image/heif")
    }
    "image/x-ms-bmp" -> copy(mimeType = "image/bmp")
    else -> this
}

private fun inspectMovie(fd: FileDescriptor, size: Long, header: ByteArray): ChatFileDetails? {
    val type = MediaMetadataRetriever().use { media ->
        media.setDataSource(fd, 0L, size)
        if (media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes") return null
        media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
    }
    // Android's extractors can report QuickTime as MP4 and WebM as Matroska.
    val brand = header.majorBrand()
    return when (type) {
        "video/mp4", "video/quicktime", "video/3gpp", "video/3gpp2", "video/x-m4v" -> when {
            type == "video/quicktime" || brand == "qt  " -> ChatFileDetails("clip.mov", "video/quicktime", size)
            type == "video/3gpp2" || brand?.startsWith("3g2") == true -> ChatFileDetails("clip.3g2", "video/3gpp2", size)
            type == "video/3gpp" || brand?.startsWith("3gp") == true -> ChatFileDetails("clip.3gp", "video/3gpp", size)
            else -> ChatFileDetails("clip.mp4", "video/mp4", size)
        }
        "video/webm", "video/x-matroska" -> {
            if (type == "video/webm" || "webm" in header.decodeToString())
                ChatFileDetails("clip.webm", "video/webm", size)
            else ChatFileDetails("clip.mkv", "video/x-matroska", size)
        }
        "video/mp2t" -> ChatFileDetails("clip.ts", type, size)
        "video/mpeg" -> ChatFileDetails("clip.mpg", type, size)
        else -> null
    }
}
