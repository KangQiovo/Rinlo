package io.github.kangqiovo.rinlo.session

import io.github.kangqiovo.rinlo.chat.ChatFileDetails

internal const val AutoCacheFileLimit = 5L * 1024 * 1024

private val mediaExtensions = setOf(
    "apng", "avif", "bmp", "dng", "gif", "heic", "heif", "ico", "jfif", "jpeg", "jpg", "jxl", "png",
    "raw", "svg", "svgz", "tif", "tiff", "webp", "3gp", "3gpp", "avi", "flv", "m4v", "mkv", "mov",
    "mp4", "mpeg", "mpg", "ogv", "rmvb", "ts", "webm", "wmv", "aac", "aiff", "alac", "amr", "ape",
    "flac", "m4a", "m4b", "mid", "midi", "mp3", "oga", "ogg", "opus", "wav", "wma",
)

/** Apply the same rules to the timeline projection and to the actual decrypted event. */
fun ChatFileDetails.canAutoCache(): Boolean {
    if (size == null || size !in 1L..AutoCacheFileLimit || originalMedia) return false
    val mime = safeChatMimeType(mimeType)
    if (mime.startsWith("image/") || mime.startsWith("video/") || mime.startsWith("audio/") ||
        mime == "application/ogg" || mime == "application/mp4"
    ) return false
    return name.substringAfterLast('.', "").lowercase() !in mediaExtensions
}
