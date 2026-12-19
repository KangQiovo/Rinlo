package io.github.kangqiovo.rinlo.ui

import io.github.kangqiovo.rinlo.admin.validAnnouncementBody
import kotlin.io.encoding.Base64

private val voidTags = setOf("br", "hr", "wbr", "img", "meta", "col")
private val blockTags = setOf(
    "div", "section", "article", "header", "footer", "nav", "main", "address", "aside", "figure", "figcaption",
    "center", "hr", "details", "summary", "pre", "blockquote", "p", "h1", "h2", "h3", "h4", "h5", "h6",
    "ul", "ol", "li", "dl", "dt", "dd", "table", "caption", "thead", "tbody", "tfoot", "tr", "br",
)
private val htmlTags = voidTags + blockTags + setOf(
    "html", "head", "title", "body", "style", "span", "time", "mark", "sub", "sup", "small", "big", "ins",
    "kbd", "samp", "var", "cite", "q", "abbr", "label", "bdi", "bdo", "font", "a", "b", "strong",
    "i", "em", "u", "s", "strike", "del", "code", "colgroup", "th", "td",
)
private val globalAttributes = setOf("class", "id", "lang", "dir", "align", "title", "style")
private val cellAttributes = setOf("rowspan", "colspan", "width", "height", "valign", "bgcolor", "scope")
private val columnAttributes = setOf("span", "width")
private val tagAttributes = mapOf(
    "style" to setOf("type"), "meta" to setOf("charset", "name", "content"), "a" to setOf("href"),
    "img" to setOf("src", "alt", "width", "height"), "font" to setOf("color", "face", "size"),
    "table" to setOf("border", "cellpadding", "cellspacing", "width", "bgcolor"),
    "tr" to cellAttributes, "th" to cellAttributes, "td" to cellAttributes,
    "col" to columnAttributes, "colgroup" to columnAttributes,
    "ol" to setOf("start", "type", "reversed"), "ul" to setOf("type"), "li" to setOf("value", "type"),
    "time" to setOf("datetime"), "details" to setOf("open"),
)
private val metadata = setOf("viewport", "description", "author", "keywords")
private val richEntities = mapOf(
    "copy" to "©", "reg" to "®", "trade" to "™", "hellip" to "…", "mdash" to "—", "ndash" to "–",
    "middot" to "·", "bull" to "•", "laquo" to "«", "raquo" to "»", "lsquo" to "‘", "rsquo" to "’",
    "ldquo" to "“", "rdquo" to "”", "times" to "×", "divide" to "÷", "plusmn" to "±", "deg" to "°",
    "euro" to "€", "pound" to "£", "yen" to "¥", "cent" to "¢", "larr" to "←", "rarr" to "→",
    "uarr" to "↑", "darr" to "↓", "harr" to "↔", "hearts" to "♥", "star" to "☆", "check" to "✓",
    "emsp" to "\u2003", "ensp" to "\u2002", "thinsp" to "\u2009",
)

private fun Char.htmlLetter() = this in 'a'..'z' || this in 'A'..'Z'
private fun Char.htmlSpace() = this in " \t\r\n"

/** One pass, including runs of bare ampersands in query strings. */
private fun String.entities(): String? {
    var start = indexOf('&')
    if (start < 0) return this
    val decoded = StringBuilder(length)
    var copied = 0
    while (start >= 0) {
        val numeric = getOrNull(start + 1) == '#'
        var end = start + if (numeric) 2 else 1
        while (end < length && (this[end].htmlLetter() || this[end] in '0'..'9')) end++
        if (getOrNull(end) == ';' && (numeric || end > start + 1 && this[start + 1].htmlLetter())) {
            if (end - start > 10) return null
            val name = substring(start + 1, end)
            val value = richEntities[name] ?: announcementEntity(name) ?: return null
            decoded.appendRange(this, copied, start).append(value)
            copied = end + 1
        } else if (numeric) return null
        start = indexOf('&', end)
    }
    return decoded.appendRange(this, copied, length).toString()
}

private val unsafeCss = Regex(
    """[\\<]|@(?!(?:media|supports|keyframes|-webkit-keyframes)\b)|(?:expression|url|image(?:-set)?|element|paint|src|attr)\s*\(|-moz-binding|(?:^|[^a-z0-9_-])behavior\s*:|javascript\s*:""",
    RegexOption.IGNORE_CASE,
)

private fun validCss(css: String): Boolean {
    // Check before and after stripping comments. A comment marker inside a quoted
    // CSS value must not make a later declaration disappear from the first check.
    if (unsafeCss.containsMatchIn(css)) return false
    var comment = css.indexOf("/*")
    if (comment < 0) return true
    val stripped = StringBuilder(css.length)
    var start = 0
    while (comment >= 0) {
        val end = css.indexOf("*/", comment + 2)
        stripped.appendRange(css, start, comment)
        if (end < 0) return !unsafeCss.containsMatchIn(stripped)
        start = end + 2
        comment = css.indexOf("/*", start)
    }
    return !unsafeCss.containsMatchIn(stripped.appendRange(css, start, css.length))
}

private fun validLink(link: String): Boolean {
    if (link.any { it.isWhitespace() || it in "\\<>\"'" }) return false
    if (link.startsWith('#')) return true
    val host = when {
        link.startsWith("https://", ignoreCase = true) -> 8
        link.startsWith("http://", ignoreCase = true) -> 7
        else -> return false
    }
    return host < link.length && link[host] !in "/?#"
}

/** Validate the entire Base64 alphabet and padding but decode only the signature,
 * never the full image or its pixels when validating an edit or a notification. */
private fun validImage(value: String): Boolean {
    val start = value.indexOf(',') + 1
    if (start !in 1..24 || value.length <= start || (value.length - start) % 4 != 0) return false
    val end = value.length - when {
        value.endsWith("==") -> 2
        value.endsWith('=') -> 1
        else -> 0
    }
    for (i in start until end) {
        val c = value[i]
        if (!c.htmlLetter() && c !in '0'..'9' && c != '+' && c != '/') return false
    }
    val bytes = try {
        Base64.decode(value, start, minOf(start + 16, value.length))
    } catch (_: IllegalArgumentException) {
        return false
    }
    fun magic(vararg expected: Int) =
        bytes.size >= expected.size && expected.indices.all { (bytes[it].toInt() and 255) == expected[it] }
    return when (value.substring(0, start).lowercase()) {
        "data:image/png;base64," -> magic(137, 80, 78, 71, 13, 10, 26, 10)
        "data:image/jpeg;base64," -> magic(255, 216, 255)
        "data:image/gif;base64," -> magic(71, 73, 70, 56, 55, 97) || magic(71, 73, 70, 56, 57, 97)
        "data:image/webp;base64," -> bytes.size == 12 && magic(82, 73, 70, 70) && bytes.decodeToString(8, 12) == "WEBP"
        else -> false
    }
}

/** Balanced static HTML shared by import, preview and notification extraction. No DOM or
 * regex-based tag stripping. Only validated body text and image descriptions enter the tray. */
internal fun readRichAnnouncementHtml(
    source: String, snippet: StringBuilder? = null, textLimit: Int = 2_048,
): Boolean = validAnnouncementBody(source) && AnnouncementReader(source, snippet, textLimit).read()

private class AnnouncementReader(
    private val source: String, private val snippet: StringBuilder?, private val textLimit: Int,
) {
    private val stack = mutableListOf<String>()
    private var index = if (source.startsWith('\uFEFF')) 1 else 0
    private var hasBody = false
    private var canDeclare = true
    private var separator: Char? = null
    private val current get() = source.getOrNull(index)

    fun read(): Boolean {
        while (index < source.length) {
            val parent = stack.lastOrNull()
            when {
                current != '<' -> {
                    val next = source.indexOf('<', index).let { if (it < 0) source.length else it }
                    val raw = source.substring(index, next)
                    if (parent == "style") {
                        if (!validCss(raw)) return false
                    } else {
                        val text = raw.entities() ?: return false
                        if (parent != "title" && "head" !in stack) body(text)
                    }
                    index = next
                }
                source.startsWith("</", index) -> {
                    index += 2
                    val tag = name()
                    spaces()
                    if (current != '>' || tag != stack.removeLastOrNull()) return false
                    index++
                    if (tag in blockTags) separator = '\n'
                }
                parent == "title" || parent == "style" -> return false
                source.startsWith("<!--", index) -> {
                    if (source.startsWith("<!-->", index) || source.startsWith("<!--->", index)) return false
                    val end = source.indexOf("-->", index + 4)
                    if (end < 0 || "--" in source.substring(index + 4, end)) return false
                    index = end + 3
                }
                canDeclare && !hasBody && source.startsWith("<!doctype", index, ignoreCase = true) -> {
                    canDeclare = false
                    index += 9
                    if (current?.htmlSpace() != true) return false
                    spaces()
                    if (name() != "html") return false
                    spaces()
                    if (current != '>') return false
                    index++
                }
                !open() -> return false
            }
        }
        return hasBody && stack.isEmpty()
    }

    private fun name(): String {
        val start = index
        while (index < source.length && (source[index].htmlLetter() || source[index] in '0'..'9')) index++
        return source.substring(start, index).lowercase()
    }

    private fun spaces() {
        while (index < source.length && source[index].htmlSpace()) index++
    }

    private fun open(): Boolean {
        canDeclare = false
        index++
        val tag = name()
        if (tag !in htmlTags) return false
        val attrs = mutableMapOf<String, String>()
        while (index < source.length) {
            val before = index
            spaces()
            if (current == '>' || current == '/') break
            if (index == before) return false
            val key = name()
            if (key in attrs || key !in globalAttributes && tagAttributes[tag]?.contains(key) != true) return false
            val afterKey = index
            spaces()
            val value = when {
                current == '=' -> attributeValue() ?: return false
                key == "open" || key == "reversed" -> { index = afterKey; "" }
                else -> return false
            }
            if (key == "style" && !validCss(value) || key == "href" && !validLink(value)) return false
            attrs[key] = value
        }
        if (current == '/') {
            if (tag !in voidTags) return false
            index++
        }
        if (current != '>') return false
        index++
        when (tag) {
            "style" -> if ("type" in attrs && !attrs["type"].equals("text/css", true)) return false
            "meta" -> if ("charset" in attrs) {
                if (!attrs["charset"].equals("utf-8", true) || "name" in attrs || "content" in attrs) return false
            } else if (attrs["name"].orEmpty().lowercase() !in metadata || "content" !in attrs) return false
            "img" -> {
                if (!validImage(attrs["src"] ?: return false)) return false
                if ("head" !in stack) {
                    val alt = attrs["alt"].orEmpty().trim { it.isWhitespace() || it == '\uFEFF' }
                    body(alt.ifEmpty { "[图片]" })
                }
            }
            "td", "th" -> if (separator == null) separator = ' '
        }
        if (tag in blockTags) separator = '\n'
        if (tag !in voidTags) {
            if (stack.size >= 64) return false
            stack.add(tag)
        }
        return true
    }

    private fun attributeValue(): String? {
        index++
        spaces()
        val quote = current ?: return null
        if (quote == '\'' || quote == '"') {
            index++
            val end = source.indexOf(quote, index)
            if (end < 0) return null
            val value = source.substring(index, end)
            index = end + 1
            if ('<' in value) return null
            return value.entities()
        }
        val start = index
        while (index < source.length && !source[index].htmlSpace() && current != '>') {
            if (source[index] in "\"'<=\u0060") return null
            index++
        }
        return if (index == start) null else source.substring(start, index).entities()
    }

    private fun body(text: String) {
        if (snippet == null || snippet.length > textLimit) {
            if (!hasBody && text.any { !it.isWhitespace() && it != '\uFEFF' }) hasBody = true
            return
        }
        for (ch in text) {
            if (snippet.length > textLimit) break
            if (!hasBody && ch == '\uFEFF') continue
            if (ch.isWhitespace()) {
                if (separator == null) separator = ' '
            } else {
                if (hasBody) separator?.let { snippet.append(it) }
                separator = null
                snippet.append(ch)
                hasBody = true
            }
        }
    }
}
