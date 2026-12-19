package io.github.kangqiovo.rinlo.ui

import androidx.compose.ui.text.AnnotatedString
import io.github.kangqiovo.rinlo.session.MaxAnnouncementBytes
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ensureActive

internal sealed interface AnnouncementPart {
    class Native(val text: AnnotatedString) : AnnouncementPart

    // Share even a wide table's heading. Only visible pieces need the combined
    // GFM source. Prepending it eagerly to every row can greatly exceed 1 MiB.
    class Markdown(private val body: String, private val header: String? = null) : AnnouncementPart {
        val source: String get() = if (header == null) body else header + body
    }
}

private const val PieceLength = 1536
private const val PieceLines = 24

private fun String.afterLine(start: Int): Int = indexOf('\n', start).let { if (it < 0) length else it + 1 }

private fun String.fenceMarker(): String? {
    val marker = trimStart(' ')
    if (length - marker.length > 3 || !(marker.startsWith("```") || marker.startsWith("~~~"))) return null
    val token = marker.takeWhile { it == marker[0] }
    if (token[0] == '`' && marker.indexOf('`', token.length) >= 0) return null
    return token
}

private fun String.tableSeparator(): Boolean {
    if ('|' !in this) return false
    val row = trim().removePrefix("|").removeSuffix("|")
    return row.isNotEmpty() && row.split('|').all { cell ->
        val rule = cell.trim().removePrefix(":").removeSuffix(":")
        rule.isNotEmpty() && rule.all { it == '-' }
    }
}

// Code pieces are parsed independently. A split can expose what looks like
// another fence, so use a local delimiter longer than any run in this piece.
private fun fencedPiece(body: String): String {
    var run = 0
    var width = 3
    for (c in body) {
        run = if (c == '~') run + 1 else 0
        if (run >= width) width = run + 1
    }
    val delimiter = "~".repeat(width)
    return delimiter + "\n" + body + (if (body.endsWith('\n')) "" else "\n") + delimiter
}

internal fun announcementMarkdownParts(source: String, context: CoroutineContext): List<AnnouncementPart> {
    if (source.length !in 1..MaxAnnouncementBytes || source.encodeToByteArray().size > MaxAnnouncementBytes)
        return emptyList()
    val text = source.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
    val parts = mutableListOf<AnnouncementPart>()

    fun split(from: Int, until: Int, code: Boolean = false, header: String? = null) {
        var start = from
        // Multi-column tables are fully measured in one frame per piece.
        val linesPerPiece = if (header == null) PieceLines else {
            val width = header.substringAfter('\n').count { it == '|' } + 1
            (192 / width).coerceIn(2, PieceLines - 2)
        }
        while (start < until) {
            context.ensureActive()
            val end = minOf(until, start + PieceLength)
            var index = start
            var lines = 0
            var paragraph = start
            var nextLine = start
            var space = start
            while (index < end && lines < linesPerPiece) {
                val c = text[index++]
                if (c == '\n') {
                    lines++
                    nextLine = index
                    if (index >= 2 && text[index - 2] == '\n') paragraph = index
                } else if (c.isWhitespace()) space = index
            }
            var to = when {
                index == until -> index
                !code && paragraph > start + (index - start) / 2 -> paragraph
                nextLine > start -> nextLine
                !code && space > start + PieceLength / 2 -> space
                else -> index
            }
            if (text[to - 1].isHighSurrogate() && to < until && text[to].isLowSurrogate()) to--
            val chunk = text.substring(start, to)
            when {
                code -> parts += AnnouncementPart.Markdown(fencedPiece(chunk))
                header != null -> parts += AnnouncementPart.Markdown(chunk, header)
                chunk.isBlank() -> Unit
                chunk.length >= 512 && chunk.none { it in "\n\\`*_~[]<>&:#|$" } ->
                    parts += AnnouncementPart.Native(AnnotatedString(chunk))
                else -> parts += AnnouncementPart.Markdown(chunk)
            }
            start = to
        }
    }

    // Read complete lines before sizing individual views. This also protects
    // table delimiters and fence markers exactly on a layout boundary.
    var plain = 0
    var cursor = 0
    while (cursor < text.length) {
        context.ensureActive()
        val next = text.afterLine(cursor)
        val line = text.substring(cursor, next)
        val marker = line.fenceMarker()
        if (marker != null) {
            split(plain, cursor)
            cursor = next
            while (cursor < text.length) {
                context.ensureActive()
                val after = text.afterLine(cursor)
                val closing = text.substring(cursor, after).trimEnd()
                val token = closing.trimStart(' ')
                if (closing.length - token.length <= 3 && token.length >= marker.length &&
                    token.all { it == marker[0] }) break
                cursor = after
            }
            split(next, cursor, code = true)
            cursor = text.afterLine(cursor)
            plain = cursor
            continue
        }
        if (line.length <= PieceLength && '|' in line && next < text.length) {
            val rows = text.afterLine(next)
            if (rows - cursor <= PieceLength && text.substring(next, rows).tableSeparator()) {
                split(plain, cursor)
                val header = text.substring(cursor, rows)
                cursor = rows
                while (cursor < text.length) {
                    context.ensureActive()
                    val after = text.afterLine(cursor)
                    if (after - cursor > PieceLength) break
                    val row = text.substring(cursor, after)
                    if ('|' !in row || row.fenceMarker() != null) break
                    cursor = after
                }
                if (cursor == rows) parts += AnnouncementPart.Markdown(header)
                else split(rows, cursor, header = header)
                plain = cursor
                continue
            }
        }
        cursor = next
    }
    split(plain, text.length)
    return parts
}
