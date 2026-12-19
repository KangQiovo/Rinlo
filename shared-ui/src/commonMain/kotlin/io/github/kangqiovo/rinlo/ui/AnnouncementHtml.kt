package io.github.kangqiovo.rinlo.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.sp
import io.github.kangqiovo.rinlo.session.MaxAnnouncementBytes
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.ensureActive

private val paragraphTags = setOf("p", "h1", "h2", "h3", "pre", "blockquote", "ul", "ol", "li")
private val inlineTags = setOf("strong", "b", "em", "i", "u", "s", "del", "code")
private val numericEntity = Regex("#(?:[0-9]{1,7}|[xX][0-9a-fA-F]{1,6})")
private val noticeMarkup = Regex(
    """(?:<|&lt;|&#0*60;|&#x0*3c;)\s*(?:[!?/]|[a-z][\w.-]*(?::[\w.-]+)?(?:\s|/|>|&gt;|$))""",
    RegexOption.IGNORE_CASE,
)
private val noticeControls = Regex("""[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f-\u009f\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069]""")
private val noticeSpaces = Regex("""[\t \u00a0]+""")

private fun String.noticeText(limit: Int): String {
    val text = replace(noticeControls, "").lineSequence()
        .map { it.trim().replace(noticeSpaces, " ") }.filter(String::isNotEmpty).joinToString("\n")
    // Markdown may contain literal HTML, including decoded entities inside inline code.
    // Never fall back to raw markup or script source on the lock screen or in the tray.
    if (noticeMarkup.containsMatchIn(text)) return ""
    if (text.length <= limit) return text
    val end = if (text[limit - 2].isHighSurrogate()) limit - 2 else limit - 1
    return text.substring(0, end).trimEnd() + "…"
}

fun announcementNotificationTitle(title: String): String =
    if (title.length > 240) "" else title.noticeText(240).replace('\n', ' ')

fun announcementNotificationBody(markdown: String, html: String?): String {
    // Rich documents can start with a long stylesheet or embedded image. Validate
    // the entire document but collect only a bounded snippet of visible body text.
    val source = html ?: markdown
    if (source.length !in 1..MaxAnnouncementBytes) return ""
    if (html != null && requiresRichAnnouncementHtml(html)) {
        val snippet = StringBuilder()
        return if (readRichAnnouncementHtml(html, snippet)) snippet.toString().noticeText(2_048) else ""
    }
    // Never build a megabyte-sized Markdown AST or copy the document to an Intent.
    val truncated = source.length > 6_144
    val sample = if (truncated) source.substring(0, if (source[6143].isHighSurrogate()) 6143 else 6144) else source
    val text = when {
        html != null -> {
            // Prefix parsing alone cannot detect a malformed or oversized tail.
            if (truncated && !validAnnouncementHtml(html)) return ""
            val chunks = mutableListOf<AnnotatedString>()
            if (!parseAnnouncementHtml(sample, chunks, prefix = truncated)) return ""
            chunks.joinToString("") { it.text }
        }
        noticeMarkup.containsMatchIn(sample) -> return ""
        else -> try {
            markdownNoticeText(sample)
        } catch (_: Exception) {
            // A malformed inline tree must not suppress the reminder or expose the source.
            return ""
        }
    }
    val safe = text.noticeText(2_048)
    return if (truncated && safe.length in 1..2047 && !safe.endsWith('…')) "$safe…" else safe
}

internal fun announcementEntity(value: String): String? = when (value) {
    "amp" -> "&"
    "lt" -> "<"
    "gt" -> ">"
    "quot" -> "\""
    "apos" -> "'"
    "nbsp" -> "\u00a0"
    else -> {
        val number = when {
            !numericEntity.matches(value) -> null
            value.startsWith("#x", ignoreCase = true) -> value.drop(2).toIntOrNull(16)
            value.startsWith("#") -> value.drop(1).toIntOrNull()
            else -> null
        }
        when {
            number == null || number !in 1..0x10ffff || number in 0xd800..0xdfff -> null
            number in 0x7f..0x9f || (number < 32 && number !in listOf(9, 10, 13)) -> null
            number < 0x10000 -> number.toChar().toString()
            else -> ((number - 65536) / 1024 + 0xd800).toChar().toString() + (number % 1024 + 0xdc00).toChar()
        }
    }
}

internal fun validAnnouncementHtml(source: String): Boolean = readRichAnnouncementHtml(source)

/** If WebView is unavailable the reader still needs the whole document. Validate
 * before returning any text, then bound each Compose layout independently. */
internal fun richAnnouncementFallback(source: String): List<AnnotatedString> {
    val text = StringBuilder()
    if (!readRichAnnouncementHtml(source, text, textLimit = MaxAnnouncementBytes)) return emptyList()
    return buildList {
        var start = 0
        var lines = 0
        for (index in text.indices) {
            val ch = text[index]
            if (lines >= 24 || (index - start >= 1_024 && !ch.isLowSurrogate())) {
                add(AnnotatedString(text.substring(start, index)))
                start = index
                lines = 0
            }
            if (ch == '\n') lines++
        }
        if (start < text.length) add(AnnotatedString(text.substring(start)))
    }
}

/** Dispatch only, never authorization to render. Keep the original small, attribute-free
 * vocabulary on the native reader, including very long articles and their scroll controls. */
internal fun requiresRichAnnouncementHtml(source: String): Boolean {
    if (source.startsWith('\uFEFF')) return true
    var depth = 0
    var index = 0
    while (index < source.length) {
        when (source[index++]) {
            '<' -> {
                // All native tag names are short. Don't copy an entire data URI or stylesheet.
                val end = source.indexOf('>', index)
                if (end < index || end - index > 24) return true
                val raw = source.substring(index, end).trimEnd().lowercase()
                index = end + 1
                if (raw.removeSuffix("/").trimEnd() == "br") continue
                val tag = raw.removePrefix("/")
                if (tag !in paragraphTags && tag !in inlineTags) return true
                if (raw.startsWith('/')) depth-- else if (++depth > 16) return true
            }
            '&' -> {
                val end = source.indexOf(';', index)
                if (end < index || end - index > 9 || announcementEntity(source.substring(index, end)) == null) return true
                index = end + 1
            }
        }
    }
    return false
}

internal fun announcementHtmlParts(source: String, context: CoroutineContext): List<AnnotatedString>? {
    val chunks = mutableListOf<AnnotatedString>()
    return if (parseAnnouncementHtml(source, chunks, context = context)) chunks else null
}

private val tagStyles = (inlineTags + paragraphTags).associateWith { tag ->
    when (tag) {
        "h1", "h2", "h3" -> SpanStyle(fontWeight = FontWeight.Bold,
            fontSize = when (tag) { "h1" -> 22.sp; "h2" -> 20.sp; else -> 18.sp })
        "strong", "b" -> SpanStyle(fontWeight = FontWeight.Bold)
        "em", "i", "blockquote" -> SpanStyle(fontStyle = FontStyle.Italic)
        "u" -> SpanStyle(textDecoration = TextDecoration.Underline)
        "s", "del" -> SpanStyle(textDecoration = TextDecoration.LineThrough)
        "code", "pre" -> SpanStyle(fontFamily = FontFamily.Monospace)
        else -> SpanStyle()
    }
}

/** Text and native spans only. Validation shares the grammar but allocates no UI spans. */
private fun parseAnnouncementHtml(
    source: String,
    chunks: MutableList<AnnotatedString>? = null,
    context: CoroutineContext = EmptyCoroutineContext,
    prefix: Boolean = false,
): Boolean {
    if (source.length !in 1..MaxAnnouncementBytes || source.encodeToByteArray().size > MaxAnnouncementBytes || source.any {
        it.code in 0x7f..0x9f || (it.code < 32 && it != '\t' && it != '\n' && it != '\r')
    }) return false
    var result = chunks?.let { AnnotatedString.Builder() }
    val stack = mutableListOf<String>()
    val lists = mutableListOf<Int>()
    var index = 0
    var lineStart = true
    var space = false
    var hasText = false
    var lines = 0
    var spans = 0
    // Limit the layout, span count and line count of each text node independently.
    // Continue open styles and ordered lists even across a very long unbroken line.
    fun flush() {
        val part = result ?: return
        if (part.length > 0) chunks?.add(part.toAnnotatedString())
        result = AnnotatedString.Builder().also { next -> stack.forEach { next.pushStyle(tagStyles.getValue(it)) } }
        lines = 0
        spans = 0
    }
    fun line(force: Boolean = false) {
        if (force || !lineStart) {
            result?.append('\n')
            lines++
        }
        lineStart = true
        space = false
    }
    fun append(text: String) {
        if (space && !lineStart) result?.append(' ')
        result?.append(text)
        lineStart = text.endsWith('\n')
        if (lineStart) lines++
        space = false
    }
    while (index < source.length) {
        if (index and 1023 == 0) context.ensureActive()
        val current = source[index++]
        if (result != null && !current.isLowSurrogate() &&
            (lines >= 24 || spans >= 96 || (result?.length ?: 0) >= 1024)) flush()
        when (current) {
            '<' -> {
                val end = source.indexOf('>', index)
                if (end < 0) { if (prefix) break else return false }
                val raw = source.substring(index, end).trimEnd().lowercase()
                index = end + 1
                if (raw == "br" || raw.removeSuffix("/").trimEnd() == "br") {
                    line(force = true)
                    continue
                }
                val tag = raw.removePrefix("/")
                if (tag !in inlineTags && tag !in paragraphTags) return false
                if (raw.startsWith('/')) {
                    if (stack.removeLastOrNull() != tag) return false
                    // List.removeLast() targets API 35 when compiled against the current Android SDK.
                    if (tag == "ol" || tag == "ul") lists.removeAt(lists.lastIndex)
                    result?.pop()
                    if (tag in paragraphTags) line()
                    continue
                }
                if (stack.size >= 16) return false
                if (tag in paragraphTags) line()
                if (tag == "ol" || tag == "ul") lists.add(if (tag == "ol") 1 else 0)
                if (tag == "li") {
                    val count = lists.lastOrNull() ?: 0
                    append(if (count == 0) "• " else "$count. ")
                    if (count > 0) lists[lists.lastIndex] = count + 1
                }
                if (tag == "blockquote") append("│ ")
                stack.add(tag)
                result?.pushStyle(tagStyles.getValue(tag))
                spans++
            }
            '&' -> {
                val end = source.indexOf(';', index)
                if (end < 0) { if (prefix) break else return false }
                val text = announcementEntity(source.substring(index, end)) ?: return false
                if (text.isNotBlank()) hasText = true
                append(text)
                index = end + 1
            }
            else -> {
                if (!current.isWhitespace()) hasText = true
                if (current.isWhitespace() && "pre" !in stack) {
                    space = true
                } else {
                    if (space && !lineStart) result?.append(' ')
                    result?.append(current)
                    lineStart = current == '\n'
                    if (lineStart) lines++
                    space = false
                }
            }
        }
    }
    if ((!prefix && stack.isNotEmpty()) || !hasText) return false
    flush()
    return true
}
