package io.github.kangqiovo.rinlo.session

import android.graphics.ImageDecoder
import de.connect2x.trixnity.core.model.events.m.room.EncryptedFile
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent.FileBased.File as MatrixFile
import de.connect2x.trixnity.core.model.events.m.room.ThumbnailInfo
import java.nio.ByteBuffer

internal const val VideoPosterMaxBytes = 256L * 1024
private const val VideoPosterMaxSide = 640
private const val PosterMime = "image/jpeg"

/** Validate the decoder's actual format and dimensions before it allocates the full bitmap. */
internal fun videoPosterInfo(bytes: ByteArray): ThumbnailInfo? {
    if (bytes.size.toLong() !in 4L..VideoPosterMaxBytes || bytes[0] != 0xff.toByte() || bytes[1] != 0xd8.toByte() ||
        bytes[bytes.lastIndex - 1] != 0xff.toByte() || bytes.last() != 0xd9.toByte()
    ) return null
    val bitmap = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, header, _ ->
            require(header.mimeType == PosterMime && !header.isAnimated &&
                header.size.width in 1..VideoPosterMaxSide && header.size.height in 1..VideoPosterMaxSide)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } catch (_: Exception) {
        return null
    }
    return try {
        ThumbnailInfo(height = bitmap.height, width = bitmap.width, mimeType = PosterMime, size = bytes.size.toLong())
    } finally {
        bitmap.recycle()
    }
}

internal class VideoPoster(val file: EncryptedFile, val info: ThumbnailInfo, val size: Long)

/** The thumbnail must have its own local encrypted media descriptor. Never fall back to the video. */
internal fun MatrixFile.videoPoster(server: String): VideoPoster? {
    if (chatFileDetails()?.mimeType?.startsWith("video/") != true) return null
    val original = file ?: return null
    val thumbnail = info?.thumbnailFile ?: return null
    val metadata = info?.thumbnailInfo ?: return null
    val size = metadata.size ?: return null
    if (size !in 1L..VideoPosterMaxBytes || metadata.mimeType != PosterMime ||
        (metadata.width ?: 0) !in 1..VideoPosterMaxSide || (metadata.height ?: 0) !in 1..VideoPosterMaxSide ||
        original.url == thumbnail.url || original.key.key == thumbnail.key.key ||
        !original.isForwardMediaFrom(server) || !thumbnail.isForwardMediaFrom(server)
    ) return null
    return VideoPoster(thumbnail, metadata, size)
}
