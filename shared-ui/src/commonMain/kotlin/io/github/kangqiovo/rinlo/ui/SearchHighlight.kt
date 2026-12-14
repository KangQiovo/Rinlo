package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import io.github.kangqiovo.rinlo.chat.DirectMessage

/** Keep UTF-16 indices in the original text. Case conversion can change its length. */
@Composable
internal fun highlightedHistoryText(text: String, query: String, onAccent: Boolean = false): AnnotatedString {
    val accent = LocalRinloColors.current.primary.copy(alpha = 1f)
    return remember(text, query, onAccent, accent) {
        val needle = query.trim()
        if (needle.isEmpty()) return@remember AnnotatedString(text)
        // Choose the higher-contrast ink even with a custom palette. Reverse the
        // pair on the sender's accent bubble so the mark remains distinguishable.
        val contrast = if (accent.luminance() > 0.179f) Color.Black else Color.White
        val highlight = SpanStyle(
            color = if (onAccent) accent else contrast,
            background = if (onAccent) contrast else accent,
            fontWeight = FontWeight.SemiBold,
            textDecoration = TextDecoration.Underline,
        )
        buildAnnotatedString {
            append(text)
            var start = text.indexOf(needle, ignoreCase = true)
            while (start >= 0) {
                var end = start + needle.length
                // A long string of identical characters only needs one style run.
                while (text.startsWith(needle, startIndex = end, ignoreCase = true)) end += needle.length
                addStyle(highlight, start, end)
                start = text.indexOf(needle, startIndex = end, ignoreCase = true)
            }
        }
    }
}

// A result row has one action, even when the match falls inside a URL.
internal fun historySearchExcerpt(message: DirectMessage, query: String): String {
    val needle = query.trim()
    if (needle.isEmpty()) return ""
    val file = message.file?.name?.takeIf { it.isNotBlank() && it != message.text }
    val excerpt = StringBuilder()
    for (source in listOfNotNull(file, message.text)) {
        val hit = source.indexOf(needle, ignoreCase = true)
        if (hit < 0) continue
        val hitEnd = hit + needle.length
        var start = (hit - 28).coerceAtLeast(0)
        var end = (hitEnd + 48).coerceAtMost(source.length)
        // Never leave half a surrogate pair or a dangling joiner at a cut.
        while (start > 0 && source.insideGlyph(start)) start--
        while (end < source.length && source.insideGlyph(end)) end++
        if (excerpt.isNotEmpty()) excerpt.append('\n')
        if (start > 0) excerpt.append('…')
        // Keep every UTF-16 position, including around repeated spaces and line breaks.
        for (index in start until end) {
            val c = source[index]
            excerpt.append(if ((index < hit || index >= hitEnd) && c.isWhitespace()) ' ' else c)
        }
        if (end < source.length) excerpt.append('…')
    }
    return excerpt.toString()
}

internal fun String.insideGlyph(index: Int): Boolean {
    val next = this[index]
    return next.isLowSurrogate() || next == '\u200D' || this[index - 1] == '\u200D' ||
        next.category == CharCategory.NON_SPACING_MARK || next.category == CharCategory.COMBINING_SPACING_MARK ||
        (next == '\uD83C' && index + 1 < length && this[index + 1] in '\uDFFB'..'\uDFFF')
}
