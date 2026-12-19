package io.github.kangqiovo.rinlo.admin

import io.github.kangqiovo.rinlo.session.MaxAnnouncementBytes

const val AnnouncementEditChunk = 8_192

/** Never split a surrogate pair or a Windows line ending between two editable sections. */
fun announcementTextBoundary(text: String, index: Int): Int = when {
    index <= 0 -> 0
    index >= text.length -> text.length
    text[index].isLowSurrogate() || text[index - 1] == '\r' && text[index] == '\n' -> index - 1
    else -> index
}

/** Imported text stays in the local draft until preview and explicit publication. */
class AdminAnnouncementFile private constructor(val text: String, val isHtml: Boolean) {
    companion object {
        fun decode(name: String, bytes: ByteArray): AdminAnnouncementFile? {
            if (bytes.size !in 1..MaxAnnouncementBytes) return null
            val html = when (name.substringAfterLast('.', "").lowercase()) {
                "htm", "html" -> true
                "md", "markdown" -> false
                else -> return null
            }
            val text = try {
                bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
            } catch (_: kotlin.text.CharacterCodingException) {
                return null
            }
            if (text.isBlank() || text.any { it.isISOControl() && it !in "\t\r\n" }) return null
            return AdminAnnouncementFile(text, html)
        }
    }
}
