package io.github.kangqiovo.rinlo.chat

/** A chat reference to ACL-protected Moments media. The path identifies the expected format. */
class MomentsMediaLink private constructor(val id: String, val kind: Kind) {
    enum class Kind(val path: String, val mimeType: String?) {
        PHOTO("photo", null),
        GIF("media/gif", "image/gif"),
        VIDEO("media/video", "video/mp4"),
    }

    val messageText: String get() = "$Prefix${kind.path}/$id"

    companion object {
        private const val Prefix = "rinlo://moments/"
        private val photoId = Regex("[A-Za-z0-9_-]{16,64}")
        private val mediaId = Regex("[a-f0-9]{32}")

        fun create(id: String, kind: Kind): MomentsMediaLink? {
            val pattern = if (kind == Kind.PHOTO) photoId else mediaId
            return id.takeIf(pattern::matches)?.let { MomentsMediaLink(it, kind) }
        }

        fun parse(text: String): MomentsMediaLink? {
            if (!text.startsWith(Prefix) || text.length > Prefix.length + 6 + 64) return null
            val path = text.substring(Prefix.length)
            val kind = Kind.entries.firstOrNull { path.startsWith("${it.path}/") } ?: return null
            return create(path.substring(kind.path.length + 1), kind)
        }
    }
}
