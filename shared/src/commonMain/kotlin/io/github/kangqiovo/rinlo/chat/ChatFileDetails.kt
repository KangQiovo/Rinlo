package io.github.kangqiovo.rinlo.chat

data class ChatFileDetails(
    val name: String,
    val mimeType: String,
    val size: Long?,
    /** Explicit sender choice, carried inside the encrypted event. Never infer this from the filename. */
    val originalMedia: Boolean = false,
    /** Set only by the emoji picker or an explicit marker in a decrypted event. */
    val isEmojiMessage: Boolean = false,
) {
    companion object {
        internal val EmojiBytes = 14L..(6L * 1024 * 1024)

        internal fun validEmoji(mime: String, size: Long?): Boolean =
            (mime == "image/gif" || mime == "image/png") && size != null && size in EmojiBytes

        fun notoEmoji(size: Long, animated: Boolean = true): ChatFileDetails {
            require(size in EmojiBytes)
            return if (animated) ChatFileDetails("Noto-Emoji-Google-CC-BY-4.0.gif", "image/gif", size, isEmojiMessage = true)
            else ChatFileDetails("Noto-Color-Emoji-Google.png", "image/png", size, isEmojiMessage = true)
        }
    }

    // The current encrypted Matrix file payload carries a name and MIME type, but no voice duration.
    val isRinloVoiceClip: Boolean get() = name == "voice.m4a" && mimeType == "audio/mp4"
    /** Keep file listing and upload policy in sync with the history tabs. */
    val isGroupDocument: Boolean get() = !isVideo && !visualMedia && !isRinloVoiceClip
    val isVideo: Boolean get() = mimeType.startsWith("video/", ignoreCase = true) ||
        (mimeType.equals("application/octet-stream", ignoreCase = true) &&
            name.substringAfterLast('.', "").lowercase() in videoExtensions)

    val compression: ChatMediaCompression? get() = when {
        isEmojiMessage -> null
        mimeType.equals("image/gif", ignoreCase = true) -> ChatMediaCompression.GIF
        mimeType.startsWith("video/", ignoreCase = true) -> ChatMediaCompression.VIDEO
        else -> null
    }

    val visualMedia: Boolean
        get() {
            val type = mimeType.lowercase()
            val extension = name.substringAfterLast('.', "").lowercase()
            return type.startsWith("video/") ||
                (type.startsWith("image/") && type != "image/svg+xml" && extension !in vectorExtensions) ||
                (type == "application/octet-stream" && extension in visualExtensions)
        }

    override fun toString(): String = "ChatFileDetails()"
}

enum class ChatMediaCompression { GIF, VIDEO }

private val vectorExtensions = setOf("svg", "svgz")
private val videoExtensions = setOf("3gp", "mkv", "mov", "mp4", "webm")
private val visualExtensions = setOf(
    "avif", "bmp", "gif", "heic", "heif", "jpeg", "jpg", "png", "webp",
) + videoExtensions
