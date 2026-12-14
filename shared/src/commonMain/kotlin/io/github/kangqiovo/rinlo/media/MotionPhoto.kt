package io.github.kangqiovo.rinlo.media

/** A bounded slice within an authenticated or user-selected image, never a file or network URI. */
data class MotionPhoto(val offset: Int, val length: Int)

/** Only consider a companion explicitly picked together with its matching cover. */
fun isLivePhotoPair(imageName: String, videoName: String): Boolean {
    val stem = imageName.substringBeforeLast('.', "")
    return stem.isNotBlank() && imageName.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "heic", "heif") &&
        (videoName.equals("$stem.mov", ignoreCase = true) ||
            // A regular same-name MP4 may be an unrelated video. Require the live-pair naming convention.
            stem.startsWith("IMG_LP_", ignoreCase = true) && videoName.equals("$stem.mp4", ignoreCase = true))
}

private const val FTYP = 0x66747970
private const val MPVD = 0x6d707664
private const val MOOV = 0x6d6f6f76
private const val MDAT = 0x6d646174
private const val TRAK = 0x7472616b
private const val MDIA = 0x6d646961
private const val HDLR = 0x68646c72
private const val VIDE = 0x76696465

private fun ByteArray.intAt(i: Int): Int =
    (this[i].toInt() shl 24) or ((this[i + 1].toInt() and 255) shl 16) or
        ((this[i + 2].toInt() and 255) shl 8) or (this[i + 3].toInt() and 255)

private inline fun ByteArray.boxes(from: Int, limit: Int, visit: (Int, Int, Int, Int) -> Unit): Boolean {
    var cursor = from
    while (cursor <= limit - 8) {
        val size = intAt(cursor)
        val header = if (size == 1) 16 else 8
        val length = when {
            size == 0 -> if (intAt(cursor + 4) == MDAT || intAt(cursor + 4) == MPVD) limit - cursor else return false
            size != 1 -> size
            cursor <= limit - 16 && intAt(cursor + 8) == 0 -> intAt(cursor + 12)
            else -> return false
        }
        if (length < header || length > limit - cursor) return false
        visit(intAt(cursor + 4), cursor, cursor + header, cursor + length)
        cursor += length
    }
    return cursor == limit
}

private fun ByteArray.hasVideo(from: Int, end: Int): Boolean {
    boxes(from, end) { type, _, a, b ->
        if (type == TRAK) boxes(a, b) { child, _, c, d ->
            if (child == MDIA) boxes(c, d) { handler, _, payload, limit ->
                if (handler == HDLR && limit - payload >= 12 && intAt(payload + 8) == VIDE) return true
            }
        }
    }
    return false
}

/** Validate the actual video track, not just a filename, an XMP claim or an MP4 signature in EXIF. */
internal fun ByteArray.movie(from: Int = 0, limit: Int = size): MotionPhoto? {
    if (from > limit - 16 || intAt(from + 4) != FTYP) return null
    var hasData = false
    var video = false
    var last = from
    val complete = boxes(from, limit) { type, start, payload, end ->
        when (type) {
            FTYP -> if (start != from || end - payload < 8) return null
            MDAT -> hasData = hasData || end > payload
            MOOV -> video = video || hasVideo(payload, end)
        }
        last = end
    }
    // Never forward vendor trailers (Samsung SEF or the Huawei/Honor LIVE_ record) to the decoder.
    if (!complete && (limit - last < 8 || intAt(limit - 4) != 0x53454654 &&
            !hasLiveTrailer(last, limit))) return null
    return if (video && hasData) MotionPhoto(from, last - from) else null
}

internal fun ByteArray.isJpeg() = size >= 4 && this[0] == (-1).toByte() && this[1] == 0xd8.toByte()

private fun ByteArray.hasLiveTrailer(start: Int, limit: Int): Boolean {
    for (i in maxOf(start, limit - 64)..limit - 6) {
        if (intAt(i) == 0x4c495645 && this[i + 4] == '_'.code.toByte() &&
            this[i + 5].toInt() in 48..57) return true
    }
    return false
}

private val vendorVideoLength = "OpCamera:VideoLength".encodeToByteArray()

/** ColorOS records the playable length separately from its gain map and trailing camera data.
 * An XMP hint can only narrow a slice. It is never enough to establish the presence of video. */
private fun ByteArray.oplusLength(): Int? {
    val end = minOf(512 * 1024, size)
    for (i in 0 until end - vendorVideoLength.size) {
        if (this[i] != vendorVideoLength[0] || !vendorVideoLength.indices.all { this[i + it] == vendorVideoLength[it] })
            continue
        var cursor = i + vendorVideoLength.size
        while (cursor < end && this[cursor].toInt() in 1..32) cursor++
        if (cursor >= end || this[cursor++].toInt() != '='.code) continue
        while (cursor < end && this[cursor].toInt() in 1..32) cursor++
        if (cursor >= end) break
        val quote = this[cursor++].toInt()
        if (quote != '"'.code && quote != '\''.code) continue
        var length = 0L
        while (cursor < end && this[cursor].toInt() in 48..57 && length <= size) {
            length = length * 10 + this[cursor++].toInt() - 48
        }
        if (cursor < end && this[cursor].toInt() == quote && length in 16L..size.toLong()) return length.toInt()
    }
    return null
}

/** Android JPEG + MP4/MOV, Samsung MotionPhoto_Data, and HEIF/AVIF mpvd. */
fun motionPhoto(bytes: ByteArray): MotionPhoto? = with(bytes) {
    if (size < 48) return null
    var hint = -1
    fun embedded(start: Int, end: Int): MotionPhoto? {
        if (hint < 0) hint = oplusLength() ?: 0
        if (hint in 16 until end - start) movie(start, start + hint)?.let { return it }
        return movie(start, end)
    }
    if (!isJpeg()) {
        if (intAt(4) != FTYP) return null
        boxes(0, size) { type, start, payload, end ->
            if (type == MPVD) return embedded(payload, end)
            // Some cameras append the movie directly after the HEIF boxes.
            if (type == FTYP && start > 0) return embedded(start, end = size)
        }
        // A non-ISO vendor separator can follow a HEIC still before the embedded movie.
        if (!hasLiveTrailer(0, size) && oplusLength() == null) return null
    }
    // Scan backwards once. A JPEG EOI separates the image (and optional gain map)
    // from the movie. Padding or vendor data can be present between the two.
    var candidate: MotionPhoto? = null
    var remaining = 24
    for (i in size - 8 downTo 2) {
        if (this[i] == 0x66.toByte() && i >= 8 && intAt(i) == FTYP && candidate == null) {
            if (--remaining < 0) return null
            candidate = embedded(i - 4, size)
            if (candidate != null && !isJpeg()) return candidate
        } else if (candidate != null && this[i] == (-1).toByte() && this[i + 1] == 0xd9.toByte() &&
            i + 2 <= candidate.offset) return candidate
    }
    null
}

/** Write an Android Motion Photo v1.0 directory linking a plain JPEG to the exact video bytes. */
internal fun attachMotion(
    jpeg: ByteArray, video: ByteArray, slice: MotionPhoto, limit: Int, maxCoverBytes: Int = limit,
): ByteArray? {
    if (!jpeg.isJpeg() || jpeg.size > limit || slice.length > limit - jpeg.size) return null
    val mime = if (video.intAt(slice.offset + 8) == 0x71742020) "video/quicktime" else "video/mp4"
    val xmp = ("http://ns.adobe.com/xap/1.0/\u0000" + """
        <x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
        <rdf:Description rdf:about="" xmlns:Camera="http://ns.google.com/photos/1.0/camera/"
          xmlns:Container="http://ns.google.com/photos/1.0/container/"
          xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
          Camera:MotionPhoto="1" Camera:MotionPhotoVersion="1" Camera:MotionPhotoPresentationTimestampUs="-1">
        <Container:Directory><rdf:Seq>
        <rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary"/></rdf:li>
        <rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="$mime" Item:Semantic="MotionPhoto" Item:Length="${slice.length}"/></rdf:li>
        </rdf:Seq></Container:Directory></rdf:Description></rdf:RDF></x:xmpmeta>
    """.trimIndent()).encodeToByteArray()
    val total = jpeg.size + xmp.size + 4 + slice.length
    if (total > limit || total - slice.length > maxCoverBytes) return null
    return ByteArray(total).also { out ->
        jpeg.copyInto(out, endIndex = 2)
        out[2] = (-1).toByte()
        out[3] = 0xe1.toByte()
        out[4] = ((xmp.size + 2) ushr 8).toByte()
        out[5] = (xmp.size + 2).toByte()
        xmp.copyInto(out, 6)
        jpeg.copyInto(out, 6 + xmp.size, 2)
        video.copyInto(out, total - slice.length, slice.offset, slice.offset + slice.length)
    }
}
