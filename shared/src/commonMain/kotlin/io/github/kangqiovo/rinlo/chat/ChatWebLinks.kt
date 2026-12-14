package io.github.kangqiovo.rinlo.chat

/** Return UTF-16 offsets into the original prose. Only the platform may authorize a destination. */
fun chatWebLinkRanges(text: String, allowed: (String) -> Boolean): List<IntRange> {
    if ('.' !in text && "://" !in text) return emptyList()
    return buildList {
        var cursor = 0
        while (cursor < text.length) {
            val prefix = webStart.find(text, cursor) ?: break
            val start = prefix.range.first
            cursor = prefix.range.last + 1
            if (start > 0 && !text[start - 1].webLinkBoundary() &&
                !(start >= 2 && text[start - 1] == ':' && text[start - 2].isCjk())
            ) continue
            val bare = text[cursor - 1] == '.'
            val authorityStart = if (bare) start else cursor
            var authorityEnd = -1
            var dot = if (bare) cursor - 1 else -1
            var round = 0
            var square = 0
            while (cursor < text.length) {
                val c = text[cursor]
                if (c.isWhitespace() || c in webLinkEnd) break
                // Prose often abuts an ASCII domain. Preserve Chinese paths and IDN labels.
                if (authorityEnd < 0 && (c.isHighSurrogate() || c.isCjk() && dot >= 0 && cursor - dot > 2 &&
                        text[cursor - 1].isAsciiLetter())) break
                if (c in ",;" && (authorityEnd < 0 || webStart.matchesAt(text, cursor + 1))) break
                when (c) {
                    '/', '?', '#' -> if (authorityEnd < 0) authorityEnd = cursor
                    '.' -> dot = cursor
                    '(' -> round++
                    ')' -> if (round == 0) break else round--
                    '[' -> square++
                    ']' -> if (square == 0) break else square--
                }
                cursor++
            }
            var end = cursor
            while (end > start && text[end - 1] in ".,;:!?") end--
            if (end <= authorityStart || end - start !in 4..8192) continue
            val candidate = text.substring(start, end)
            if (candidate.any { it == '\\' || it.isISOControl() || it.category == CharCategory.FORMAT }) continue
            val authority = text.substring(authorityStart, if (authorityEnd < 0) end else authorityEnd)
            if (authority.isEmpty() || '@' in authority || '%' in authority) continue
            if (bare && !looksLikeDomain(authority)) continue
            if (allowed(candidate)) add(start until end)
        }
    }
}

private val webStart = Regex(
    """https?://|[a-z0-9][a-z0-9-]{0,62}\.|[\p{L}\p{N}][\p{L}\p{N}-]{0,62}\.(?=[^\x00-\x7f])""",
    RegexOption.IGNORE_CASE,
)
private const val webLinkEnd = """<>"'`{}|「」『』【】《》“”‘’（），。、；：！？…"""
private fun Char.webLinkBoundary(): Boolean = isWhitespace() || this in webLinkEnd || this in "([,;" ||
    isCjk() || isLowSurrogate()
private fun Char.isCjk(): Boolean =
    this in '\u3400'..'\u9fff' || this in '\u3040'..'\u30ff' || this in '\uac00'..'\ud7af'
private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

// Reject common attachment names and version numbers before invoking the platform URL parser.
private val fileExtensions = setOf(
    "apk", "aab", "ipa", "dmg", "exe", "msi", "jar", "pdf", "md", "txt", "csv", "log", "json", "xml",
    "doc", "docx", "xls", "xlsx", "ppt", "pptx", "zip", "rar", "tar", "gz", "jpg", "jpeg", "png", "heic",
    "webp", "gif", "bmp", "svg", "mov", "mkv", "avi", "wav", "flac", "aac", "html", "htm", "css", "js",
)

private fun looksLikeDomain(authority: String): Boolean {
    val host = authority.substringBefore(':')
    if (':' in authority && authority.substringAfter(':').toIntOrNull()?.let { it in 1..65535 } != true) return false
    val suffix = host.substringAfterLast('.').lowercase()
    if (suffix.length !in 2..63 || suffix in fileExtensions) return false
    if (!suffix.startsWith("xn--") && !suffix.all { it.isLetter() }) return false
    return host.split('.').all { label ->
        label.length in 1..63 && label.first() != '-' && label.last() != '-' &&
            label.all { it.isLetterOrDigit() || it == '-' }
    }
}
