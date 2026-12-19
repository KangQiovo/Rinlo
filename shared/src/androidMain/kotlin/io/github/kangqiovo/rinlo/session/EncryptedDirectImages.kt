package io.github.kangqiovo.rinlo.session

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.media
import de.connect2x.trixnity.client.media.MediaStore
import de.connect2x.trixnity.core.model.events.m.room.EncryptedFile
import de.connect2x.trixnity.core.model.events.m.room.ImageInfo
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent.FileBased.Image
import de.connect2x.trixnity.core.model.events.m.room.ThumbnailInfo
import de.connect2x.trixnity.crypto.core.decryptAes256Ctr
import de.connect2x.trixnity.utils.toByteArray
import de.connect2x.trixnity.utils.toByteArrayFlow
import io.github.kangqiovo.rinlo.media.attachMotion
import io.github.kangqiovo.rinlo.media.motionPhoto
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Matrix SDK owns both file encryption and the upload queue. Images never use its plain upload path. */
internal class EncryptedDirectImages(private val sdk: MatrixClient) {
    private val downloads = ChatMediaReadGate()

    suspend fun enqueue(bytes: ByteArray, caption: String, originalQuality: Boolean = false, queue: suspend (Image) -> Unit) {
        var original: EncryptedFile? = null
        var thumbnail: EncryptedFile? = null
        var queued = false
        try {
            val decoded = decode(bytes)
            val bitmap = decoded.bitmap
            try {
                val clip = motionPhoto(bytes)
                val selectedFormat = when {
                    originalQuality -> decoded.format
                    clip != null -> Jpeg
                    else -> encodedFormat(bitmap)
                }
                // Recompress only the cover. The same encrypted upload carries the complete
                // movie. A failed rewrap must not silently lose the motion or switch to original.
                val selectedBytes = when {
                    originalQuality -> bytes
                    clip == null -> encode(bitmap, selectedFormat)
                    else -> {
                        val cover = encode(bitmap, Jpeg)
                        try { requireNotNull(attachMotion(cover, bytes, clip, ChatImageLimit)) }
                        finally { cover.fill(0) }
                    }
                }
                val imageSize = selectedBytes.size.toLong()
                try {
                    original = sdk.media.prepareUploadEncryptedMedia(selectedBytes.toByteArrayFlow())
                } finally {
                    if (selectedBytes !== bytes) selectedBytes.fill(0)
                }
                val thumbScale = ThumbnailSide.toFloat() / maxOf(bitmap.width, bitmap.height)
                val thumbnailBitmap = if (thumbScale < 1f) {
                    Bitmap.createScaledBitmap(
                        bitmap,
                        scaledSide(bitmap.width, thumbScale),
                        scaledSide(bitmap.height, thumbScale),
                        true,
                    )
                } else bitmap
                try {
                    val thumbnailFormat = encodedFormat(thumbnailBitmap)
                    val thumbBytes = if (thumbnailBitmap === bitmap) null else encode(thumbnailBitmap, thumbnailFormat)
                    val thumbnailInfo = thumbBytes?.let {
                        try {
                            val info = ThumbnailInfo(height = thumbnailBitmap.height, width = thumbnailBitmap.width,
                                mimeType = thumbnailFormat.mimeType, size = it.size.toLong())
                            // The original is already encrypted and staged. A full upload queue
                            // can reject a second blob without preventing the original from sending.
                            thumbnail = sdk.media.prepareUploadEncryptedMedia(it.toByteArrayFlow())
                            info
                        } catch (_: MediaUnavailable) {
                            null
                        } catch (_: IOException) {
                            null
                        } finally {
                            it.fill(0)
                        }
                    }
                    // Matrix treats equal body and filename as a filename-only message.
                    val prefix = if (clip != null) "motion" else "image"
                    val proposed = "$prefix.${selectedFormat.extension}"
                    val alternate = if (clip != null) "motion-photo" else "photo"
                    val filename = if (caption == proposed) "$alternate.${selectedFormat.extension}" else proposed
                    currentCoroutineContext().ensureActive()
                    queue(Image(
                        body = caption.ifBlank { filename },
                        fileName = filename,
                        info = ImageInfo(
                            height = if (originalQuality) decoded.height else bitmap.height,
                            width = if (originalQuality) decoded.width else bitmap.width,
                            size = imageSize,
                            mimeType = selectedFormat.mimeType,
                            thumbnailFile = thumbnail,
                            thumbnailInfo = thumbnailInfo,
                        ),
                        file = checkNotNull(original),
                    ))
                    queued = true
                } finally {
                    if (thumbnailBitmap !== bitmap) thumbnailBitmap.recycle()
                }
            } finally {
                bitmap.recycle()
            }
        } finally {
            bytes.fill(0)
            if (!queued) withContext(NonCancellable) {
                original?.let { runCatching { sdk.media.removeCachedMedia(it.url) } }
                thumbnail?.let { runCatching { sdk.media.removeCachedMedia(it.url) } }
            }
        }
    }

    suspend fun load(message: Image, preview: Boolean, cacheOnly: Boolean): ByteArray? = downloads.withPermit(cacheOnly) {
        if (!message.isEncryptedImage()) return@withPermit null
        val thumbnail = message.info?.thumbnailFile?.takeUnless { preview }
        val file = thumbnail ?: checkNotNull(message.file)
        val size = if (thumbnail != null) message.info?.thumbnailInfo?.size else message.info?.size
        val prefix = "mxc://${sdk.userId.domain}/"
        if (!file.url.startsWith(prefix) || !MediaId.matches(file.url.removePrefix(prefix)) ||
            size != null && size !in 1L..ChatImageLimit.toLong()
        ) return@withPermit null
        try {
            val encodedHash = file.hashes["sha256"] ?: return@withPermit null
            val expectedHash = Base64.getDecoder().decode(encodedHash)
            val key = Base64.getUrlDecoder().decode(file.key.key)
            try {
                val iv = Base64.getDecoder().decode(file.initialisationVector)
                if (file.version != "v2" || file.key.algorithm != "A256CTR" || file.key.keyType != "oct" ||
                    "decrypt" !in file.key.keyOperations || key.size != 32 || iv.size != 16 || expectedHash.size != 32
                ) return@withPermit null

                // A bubble may use the entire original if the sender could not queue a thumbnail.
                // Only explicit opens should ask the SDK to make space by evicting offline files.
                val limit = ChatImageLimit.toLong()
                val wire = sdk.chatCiphertext(file.url, size, limit, cacheOnly || !preview)
                val ciphertext = if (wire != null) {
                    wire.toByteArray(maxSize = limit) ?: run {
                        wire.discardCorruptCiphertext()
                        return@withPermit null
                    }
                } else {
                    if (cacheOnly || preview) return@withPermit null
                    val bound = size ?: limit
                    sdk.api.media.download(file.url, timeout = 20.seconds, maxSize = bound) { media ->
                        media.content.toByteArrayFlow().toByteArray(bound)
                    }.getOrThrow() ?: return@withPermit null
                }
                try {
                    if (ciphertext.isEmpty() || (size != null && ciphertext.size.toLong() != size) ||
                        !MessageDigest.isEqual(expectedHash, MessageDigest.getInstance("SHA-256").digest(ciphertext))
                    ) {
                        wire?.discardCorruptCiphertext()
                        return@withPermit null
                    }
                    if (wire == null) {
                        // The verified bytes are already in memory. A full disk must not blank the bubble.
                        val store = sdk.di.get<MediaStore>() as? CiphertextChatMediaStore
                        try {
                            store?.storeInlineImage(file.url, ciphertext)
                        } catch (_: IOException) {
                            currentCoroutineContext().ensureActive()
                        } catch (_: MediaUnavailable) {
                            currentCoroutineContext().ensureActive()
                        }
                    }
                    ciphertext.toByteArrayFlow().decryptAes256Ctr(key = key, initialisationVector = iv)
                        .toByteArray(ChatImageLimit.toLong())
                } finally {
                    ciphertext.fill(0)
                }
            } finally {
                key.fill(0)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
}

/** A hint from the encrypted event only. Playback always reparses the authenticated original. */
internal val Image.motionHint: Boolean
    get() = fileName?.substringBeforeLast('.') in setOf("motion", "motion-photo")

internal fun Image.thumbnailRatio(): Float? {
    val details = info ?: return null
    val thumb = details.thumbnailInfo.takeIf { details.thumbnailFile != null }
    val width = (thumb?.width ?: details.width)?.takeIf { it in 1..65_535 } ?: return null
    val height = (thumb?.height ?: details.height)?.takeIf { it in 1..65_535 } ?: return null
    return width.toFloat() / height
}

internal fun Image.isEncryptedImage() = file != null && url == null && externalUrl == null && info?.thumbnailUrl == null

private data class PhotoFormat(val mimeType: String, val extension: String, val encoder: Bitmap.CompressFormat? = null)

private data class DecodedPhoto(val bitmap: Bitmap, val width: Int, val height: Int, val format: PhotoFormat)

private fun decode(bytes: ByteArray): DecodedPhoto {
    require(bytes.isNotEmpty() && bytes.size <= ChatImageLimit)
    var width = 0
    var height = 0
    var format: PhotoFormat? = null
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, image, _ ->
        width = image.size.width
        height = image.size.height
        require(!image.isAnimated && width > 0 && height > 0 && width.toLong() * height <= 100_000_000L)
        format = requireNotNull(PhotoFormats[image.mimeType])
        val scale = minOf(1f, FullSide.toFloat() / maxOf(width, height))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSize(scaledSide(width, scale), scaledSide(height, scale))
    }
    return DecodedPhoto(bitmap, width, height, checkNotNull(format))
}

private fun scaledSide(side: Int, scale: Float) = (side * scale).roundToInt().coerceAtLeast(1)

private fun encodedFormat(bitmap: Bitmap) = if (bitmap.hasAlpha()) Webp else Jpeg

/** The smaller version keeps the whole frame and drops EXIF and camera tags. */
private fun encode(bitmap: Bitmap, format: PhotoFormat): ByteArray = ByteArrayOutputStream().use { output ->
    check(bitmap.compress(checkNotNull(format.encoder), 84, output))
    output.toByteArray().also { check(it.size <= ChatImageLimit) }
}

private val Jpeg = PhotoFormat("image/jpeg", "jpg", Bitmap.CompressFormat.JPEG)
private val Webp = PhotoFormat("image/webp", "webp", Bitmap.CompressFormat.WEBP_LOSSY)
private val PhotoFormats = listOf(
    Jpeg, Webp,
    PhotoFormat("image/png", "png"),
    PhotoFormat("image/avif", "avif"),
    PhotoFormat("image/heif", "heif"),
    PhotoFormat("image/heic", "heic"),
    PhotoFormat("image/bmp", "bmp"),
).associateBy(PhotoFormat::mimeType)
private const val FullSide = 2048
private const val ThumbnailSide = 512
private val MediaId = Regex("[A-Za-z0-9_-]{1,255}")
