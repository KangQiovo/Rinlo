package io.github.kangqiovo.rinlo.session

const val MaxAnnouncementBytes = 1_048_576
const val DefaultFireworkText = "2027"

// A UTF-8 BOM can travel with a caption pasted from a text file.
fun String.fireworkCaption(): String =
    trim { it.isWhitespace() || it == '\uFEFF' }.ifEmpty { DefaultFireworkText }

fun validFireworkText(value: String) = validSingleLine(value, 24)

fun validBannerTitle(value: String) = value.trim { it.isWhitespace() || it == '\uFEFF' }.isNotEmpty() &&
    validSingleLine(value, 120)

fun validBannerSubtitle(value: String) = validSingleLine(value, 100)

expect fun validBannerUrl(value: String): Boolean

private fun validSingleLine(value: String, limit: Int): Boolean {
    if (value.any { it.isISOControl() || it in "\u061c\u200e\u200f" ||
            it in '\u2028'..'\u202e' || it in '\u2066'..'\u2069' }) return false
    val text = value.trim { it.isWhitespace() || it == '\uFEFF' }
    if (text.length > 2 * limit || text.length - text.count { it.isLowSurrogate() } > limit) return false
    return text.indices.all { index ->
        when {
            text[index].isHighSurrogate() -> text.getOrNull(index + 1)?.isLowSurrogate() == true
            text[index].isLowSurrogate() -> text.getOrNull(index - 1)?.isHighSurrogate() == true
            else -> true
        }
    }
}

data class ManagedAnnouncement(
    val id: String,
    val revision: Long,
    val title: String,
    val markdown: String,
    val startAt: Long,
    val endAt: Long,
    val closeAfter: Long?,
    val html: String? = null,
    val newYear2027: Boolean = false,
    val notifyAt: Long? = null,
    val newYearSeconds: Int = 20,
    val displayMode: String = "dialog",
    val pageSeconds: Int = 15,
    val pageOpacity: Int = 100,
    val newYearText: String = DefaultFireworkText,
    val bannerSubtitle: String = "",
    val bannerAction: String = "none",
    val bannerUrl: String = "",
)

data class ManagedAnnouncementPage(
    val items: List<ManagedAnnouncement>,
    val nextCursor: String?,
    val serverTime: Long,
    val nextStartAt: Long? = null,
    val nextNotifyAt: Long? = null,
)
