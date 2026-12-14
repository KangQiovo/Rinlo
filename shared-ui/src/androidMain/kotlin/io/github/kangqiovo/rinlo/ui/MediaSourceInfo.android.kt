package io.github.kangqiovo.rinlo.ui

import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import io.github.kangqiovo.rinlo.ui.resources.*
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.StringResource

// This is deliberately a display allowlist. GPS, serials, comments and embedded thumbnails
// never go into Compose state, logs, a database, or a separate network request.
private typealias Fields = MutableList<Pair<StringResource, String>>

internal actual suspend fun readOriginalPhotoInfo(bytes: ByteArray): MediaSourceInfo =
    readSourceInfo { imageInfo(bytes.size.toLong()) { bytes.inputStream() } }

@Composable
fun rememberOriginalSourceInfo(file: File?, original: Boolean, video: Boolean): MediaSourceInfo? {
    if (!original || file == null) return null
    return key(file, video) {
        produceState(MediaSourceInfo.loading) {
            value = readSourceInfo {
                if (video) movie(file) else imageInfo(file.length()) { file.inputStream() }
            }
        }.value
    }
}

private suspend fun readSourceInfo(read: suspend () -> MediaSourceInfo): MediaSourceInfo = withContext(Dispatchers.IO) {
    try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // An unsupported, closed or corrupt attachment must never block the media viewer.
        MediaSourceInfo.failed
    }
}

private suspend fun imageInfo(size: Long, open: () -> InputStream): MediaSourceInfo {
    // Inspect the original encoded dimensions, not the scaled preview bitmap.
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open().use { BitmapFactory.decodeStream(it, null, bounds) }
    val mime = bounds.outMimeType ?: return MediaSourceInfo.failed
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return MediaSourceInfo.failed
    val format = mime.substringAfter('/').uppercase(Locale.ROOT)
    val fields = mutableListOf<Pair<StringResource, String>>()
    fields.resolution(bounds.outWidth, bounds.outHeight)
    if (mime == "image/gif") {
        open().buffered().use { fields.animation(DataInputStream(it)) }
        return MediaSourceInfo(fields, format, size)
    }
    if (mime in setOf("image/jpeg", "image/heif", "image/heic", "image/webp", "image/png", "image/avif")) {
        try {
            open().use { fields.photo(ExifInterface(it)) }
        } catch (_: java.io.IOException) {
            return MediaSourceInfo(fields, format, size, Res.string.media_source_failed)
        }
    }
    return MediaSourceInfo(fields, format, size, Res.string.media_source_no_tags.takeIf { fields.size == 1 })
}

/** Read GIF block lengths and explicit frame delays only. Never render or retain comment data.
 * A pathological number of tiny sub-blocks falls back to the validated GIF dimensions. */
private suspend fun Fields.animation(input: DataInputStream) {
    val scratch = ByteArray(768)
    fun byte() = input.readUnsignedByte()
    fun skip(count: Int) = input.readFully(scratch, 0, count)
    fun colorTable(flags: Int) {
        if (flags and 128 != 0) skip(6 shl (flags and 7))
    }
    var budget = 262_144
    var frames = 0
    var elapsed = 0L
    var delay = 0L
    try {
        skip(10)
        val packed = byte()
        skip(2)
        colorTable(packed)
        while (budget-- > 0) {
            currentCoroutineContext().ensureActive()
            when (byte()) {
                0x3b -> {
                    if (frames > 0) add(Res.string.media_source_frames to frames.toString())
                    if (elapsed > 0L) add(Res.string.media_source_duration to duration(elapsed))
                    return
                }
                0x2c -> {
                    skip(8)
                    colorTable(byte())
                    skip(1)
                    frames++
                    elapsed += delay
                    delay = 0L
                }
                0x21 -> if (byte() == 0xf9) {
                    if (byte() != 4) return
                    skip(1)
                    delay = (byte() + 256 * byte()) * 10L
                    skip(1)
                    if (byte() != 0) return
                    continue
                }
                else -> return
            }
            while (budget-- > 0) {
                if (budget % 256 == 0) currentCoroutineContext().ensureActive()
                val size = byte()
                if (size == 0) break
                skip(size)
            }
        }
    } finally {
        scratch.fill(0)
    }
}

private fun String?.displayValue(): String? = this?.trim()?.takeIf { value ->
    value.length in 1..80 && value.none { it.isISOControl() || it.category == CharCategory.FORMAT ||
        it.category == CharCategory.LINE_SEPARATOR || it.category == CharCategory.PARAGRAPH_SEPARATOR }
}

private val exifTime = DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)
private val displayTime = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT)
private val movieTime = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss[.SSS]X", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)

private val exifOffset = Regex("([+-])([0-9]{1,2}):([0-5][0-9])")

private fun ExifInterface.readOffset(key: String): ZoneOffset? {
    val raw = getAttribute(key)?.trim() ?: return null
    val (sign, hours, minutes) = exifOffset.matchEntire(raw)?.destructured ?: return null
    return try {
        ZoneOffset.of(sign + hours.padStart(2, '0') + ":" + minutes)
    } catch (_: DateTimeException) {
        null
    }
}

// Source timestamps are wall times. Do not shift them to the viewer's device time zone.
private fun ZoneOffset?.sourceSuffix(): String {
    if (this == null) return ""
    if (totalSeconds == 0) return " UTC"
    val minutes = abs(totalSeconds) / 60
    val sign = if (totalSeconds < 0) "-" else "+"
    val part = if (minutes % 60 == 0) "" else ":" + (minutes % 60).toString().padStart(2, '0')
    return " UTC" + sign + (minutes / 60) + part
}

private fun Fields.photo(tags: ExifInterface) {
    fun positive(key: String): Double? = tags.getAttributeDouble(key, 0.0).takeIf { it > 0.0 && it.isFinite() }
    val maker = tags.getAttribute(ExifInterface.TAG_MAKE).displayValue()
    val model = tags.getAttribute(ExifInterface.TAG_MODEL).displayValue()
    val camera = if (maker != null && model?.startsWith(maker, ignoreCase = true) == true) model
        else listOfNotNull(maker, model).joinToString(" ")
    if (camera.isNotEmpty()) add(Res.string.media_source_camera to camera)
    for ((dateTag, offsetTag) in listOf(
        ExifInterface.TAG_DATETIME_ORIGINAL to ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED to ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
        ExifInterface.TAG_DATETIME to ExifInterface.TAG_OFFSET_TIME,
    )) {
        val raw = tags.getAttribute(dateTag).displayValue() ?: continue
        val time = try { LocalDateTime.parse(raw, exifTime) } catch (_: DateTimeException) { continue }
        val label = if (dateTag == ExifInterface.TAG_DATETIME_ORIGINAL) Res.string.media_source_time
            else Res.string.media_source_created
        add(label to time.format(displayTime) + tags.readOffset(offsetTag).sourceSuffix())
        break
    }
    positive(ExifInterface.TAG_FOCAL_LENGTH)?.let { add(Res.string.media_source_focal to it.decimal() + " mm") }
    positive(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM)?.let {
        add(Res.string.media_source_equivalent to it.decimal() + " mm")
    }
    positive(ExifInterface.TAG_F_NUMBER)?.let { add(Res.string.media_source_aperture to "ƒ/" + it.decimal()) }
    positive(ExifInterface.TAG_EXPOSURE_TIME)?.let { seconds ->
        val inverse = 1.0 / seconds
        val part = inverse.roundToInt()
        val shown = if (part > 1 && abs(inverse - part) < 0.01) "1/$part" else seconds.toBigDecimal().stripTrailingZeros().toPlainString()
        add(Res.string.media_source_exposure to "$shown s")
    }
    tags.getAttributeInt(ExifInterface.TAG_ISO_SPEED_RATINGS, 0).takeIf { it > 0 }?.let {
        add(Res.string.media_source_iso to "ISO $it")
    }
}

private fun Fields.resolution(width: Int, height: Int) {
    if (width > 0 && height > 0) add(Res.string.media_source_resolution to "$width × $height")
}

private fun Double.decimal() = String.format(Locale.ROOT, "%.2f", this).trimEnd('0').trimEnd('.')

private fun duration(ms: Long): String = String.format(Locale.ROOT, "%02d:%02d:%02d.%03d",
    ms / 3_600_000, ms / 60_000 % 60, ms / 1_000 % 60, ms % 1_000)

private fun movie(file: File): MediaSourceInfo {
    val fields = mutableListOf<Pair<StringResource, String>>()
    val format = try {
        fields.container(file)
    } catch (_: java.io.IOException) {
        null
    } catch (_: RuntimeException) {
        null
    }
    fields.videoTrack(file)
    if (fields.isEmpty() && format == null) return MediaSourceInfo.failed
    return MediaSourceInfo(fields, format, file.length(), Res.string.media_source_empty.takeIf { fields.isEmpty() })
}

private fun Fields.container(file: File): String? =
    file.inputStream().use { source ->
        MediaMetadataRetriever().use { reader ->
            reader.setDataSource(source.fd)
            fun field(key: Int) = reader.extractMetadata(key)?.displayValue()
            if (field(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes") return null
            val width = field(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = field(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = field(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()
            if (rotation == 90 || rotation == 270) resolution(height, width) else resolution(width, height)
            field(MediaMetadataRetriever.METADATA_KEY_DATE)?.let { raw ->
                try {
                    val time = OffsetDateTime.parse(raw, movieTime)
                    if (time.toEpochSecond() > 0) {
                        add(Res.string.media_source_created to time.format(displayTime) + time.offset.sourceSuffix())
                    }
                } catch (_: DateTimeException) { /* Not a recognized container creation date. */ }
            }
            field(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }?.let {
                add(Res.string.media_source_duration to duration(it))
            }
            field(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()?.takeIf { it > 0 }?.let {
                add(Res.string.media_source_bitrate to (it / 1000.0).decimal() + " kb/s")
            }
            field(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)?.substringAfter('/')?.uppercase(Locale.ROOT)
        }
    }

private fun Fields.videoTrack(file: File) {
    // A track parser can reject a container the playback service accepts. Keep any fields above.
    val extractor = MediaExtractor()
    try {
        file.inputStream().use { extractor.setDataSource(it.fd) }
        for (index in 0 until extractor.trackCount) {
            val track = extractor.getTrackFormat(index)
            val mime = track.getString(MediaFormat.KEY_MIME).displayValue() ?: continue
            if (!mime.startsWith("video/")) continue
            if (none { it.first == Res.string.media_source_resolution }) {
                resolution(track.getNumber(MediaFormat.KEY_WIDTH)?.toInt() ?: 0,
                    track.getNumber(MediaFormat.KEY_HEIGHT)?.toInt() ?: 0)
            }
            val codec = when (mime) {
                "video/avc" -> "H.264"
                "video/hevc" -> "H.265"
                "video/av01" -> "AV1"
                "video/x-vnd.on2.vp9" -> "VP9"
                "video/x-vnd.on2.vp8" -> "VP8"
                else -> mime
            }
            add(Res.string.media_source_codec to codec)
            track.getNumber(MediaFormat.KEY_FRAME_RATE)?.toDouble()?.takeIf { it > 0.0 && it.isFinite() }?.let {
                add(Res.string.media_source_fps to it.decimal() + " fps")
            }
            break
        }
    } catch (_: java.io.IOException) {
        return
    } catch (_: RuntimeException) {
        return
    } finally {
        extractor.release()
    }
}
