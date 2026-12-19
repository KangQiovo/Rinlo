package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.intellij.markdown.MarkdownElementTypes as Block
import org.intellij.markdown.MarkdownTokenTypes as Token
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes as Gfm
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes as GfmToken
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.LinkMap
import org.intellij.markdown.parser.MarkdownParser

// Long documents use the file viewer's lazy list. The history and announcement hosts
// already own their vertical scroller. Neither path interprets HTML or loads remote media.
@Composable
internal fun MarkdownDocument(
    source: String,
    modifier: Modifier = Modifier,
    lazy: Boolean = false,
    externalLinks: Boolean = true,
) = key(source) {
    val browser = if (externalLinks) LocalChatWebBrowser.current else null
    val document by produceState<ParsedDocument?>(null) {
        value = withContext(Dispatchers.Default) { parseDocument(source, coroutineContext) }
    }
    val parsed = document
    if (parsed == null) {
        Box(modifier.fillMaxWidth()) { AppProgress(Modifier.fillMaxWidth()) }
    } else if (lazy) {
        LazyColumn(modifier) {
            items(parsed.blocks) { part -> DocumentBlock(parsed, part, browser) }
        }
    } else {
        Column(modifier.fillMaxWidth()) {
            parsed.blocks.forEach { part -> DocumentBlock(parsed, part, browser) }
        }
    }
}

private data class Part(
    val node: ASTNode? = null,
    val indent: Int = 0,
    val quoted: Boolean = false,
    val marker: String = "",
    val literal: String? = null,
)

private class ParsedDocument(val source: String, val references: LinkMap?, val blocks: List<Part>) {
    fun text(node: ASTNode): String = source.substring(node.startOffset, node.endOffset)
}

@OptIn(org.intellij.markdown.ExperimentalApi::class)
private fun parseDocument(source: String, context: CoroutineContext): ParsedDocument {
    val text = source.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
    val parts = mutableListOf<Part>()
    fun raw(node: ASTNode) = text.substring(node.startOffset, node.endOffset)
    fun visit(node: ASTNode, indent: Int = 0, quote: Boolean = false) {
        context.ensureActive()
        when (node.type) {
            Block.LINK_DEFINITION, Token.EOL, Token.WHITE_SPACE, Token.BLOCK_QUOTE,
            Token.LIST_BULLET, Token.LIST_NUMBER, GfmToken.CHECK_BOX -> Unit
            Block.MARKDOWN_FILE, Block.UNORDERED_LIST, Block.ORDERED_LIST, Block.BLOCK_QUOTE ->
                node.children.forEach { visit(it, indent, quote || node.type == Block.BLOCK_QUOTE) }
            Gfm.TABLE -> {
                // Do not expand a pathological ragged grid into thousands of empty Compose cells.
                val rows = node.children.filter { it.type == Gfm.HEADER || it.type == Gfm.ROW }
                val columns = rows.maxOfOrNull { row -> row.children.count { it.type == GfmToken.CELL } } ?: 0
                if (columns !in 1..48 || columns.toLong() * rows.size > 2048) {
                    raw(node).lineSequence().forEach { parts += Part(literal = it) }
                } else parts += Part(node, indent, quote)
            }
            Block.LIST_ITEM -> {
                val marker = node.children.firstOrNull { it.type == GfmToken.CHECK_BOX }?.let {
                    if (raw(it).contains('x', ignoreCase = true)) "☑" else "☐"
                } ?: node.children.firstOrNull { it.type == Token.LIST_NUMBER }?.let { raw(it).trim() } ?: "•"
                val first = parts.size
                node.children.forEach { visit(it, indent + 1, quote) }
                if (parts.size > first && parts[first].indent == indent + 1) {
                    parts[first] = parts[first].copy(marker = marker)
                }
            }
            else -> parts += Part(node, indent, quote)
        }
    }
    fun plain() = ParsedDocument(text, null, text.chunked(2048).map { Part(literal = it) })
    return try {
        val tree = MarkdownParser(GFMFlavourDescriptor(), false, CancellationToken { context.ensureActive() })
            .buildMarkdownTreeFromString(text)
        visit(tree)
        ParsedDocument(text, LinkMap.buildLinkMap(tree, text), parts)
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        plain()
    } catch (_: StackOverflowError) {
        // A deeply nested, untrusted attachment must still open as text.
        plain()
    }
}

private fun ParsedDocument.codeText(node: ASTNode): String =
    if (node.type == Block.CODE_BLOCK) text(node).trimIndent()
    else node.children.filter { it.type == Token.CODE_FENCE_CONTENT || it.type == Token.EOL }
        .joinToString("") { text(it) }.removePrefix("\n").removeSuffix("\n")

/** Use the reader's Markdown dialect without producing links, network requests or UI state. */
internal fun markdownNoticeText(source: String): String {
    val doc = parseDocument(source, EmptyCoroutineContext)
    val inline = InlineDocument(doc, browser = null, colors = null)
    return doc.blocks.mapNotNull { part ->
        val node = part.node ?: return@mapNotNull null
        val text = when (node.type) {
            Token.HORIZONTAL_RULE -> return@mapNotNull null
            Block.CODE_BLOCK, Block.CODE_FENCE -> doc.codeText(node)
            Gfm.TABLE -> node.children.filter { it.type == Gfm.HEADER || it.type == Gfm.ROW }
                .joinToString("\n") { row -> row.children.filter { it.type == GfmToken.CELL }
                    .joinToString(" · ") { inline.render(it).text } }
            else -> {
                val heading = node.children.firstOrNull {
                    it.type == Token.ATX_CONTENT || it.type == Token.SETEXT_CONTENT
                }
                inline.render(heading ?: node).text
            }
        }
        if (part.marker.isEmpty()) text else "${part.marker} $text"
    }.joinToString("\n")
}

@Composable
private fun DocumentBlock(doc: ParsedDocument, part: Part, browser: ChatWebBrowser?) {
    val node = part.node
    if (node == null) {
        AppText(part.literal.orEmpty())
        return
    }
    val colors = LocalRinloColors.current
    val leading = (part.indent - 1).coerceIn(0, 4) * 12
    Row(Modifier.fillMaxWidth().padding(start = leading.dp, top = if (part.indent > 0) 2.dp else 5.dp, bottom = 4.dp)) {
        if (part.indent > 0) {
            AppText(part.marker, Modifier.widthIn(min = 22.dp).padding(end = 4.dp), color = colors.muted)
        }
        val quote = if (part.quoted) Modifier.clip(RoundedCornerShape(8.dp))
            .background(colors.primary.copy(alpha = .07f)).padding(10.dp) else Modifier
        Column(Modifier.weight(1f).then(quote)) {
            when (node.type) {
                Gfm.TABLE -> MarkdownTable(doc, node, browser)
                Token.HORIZONTAL_RULE -> Spacer(Modifier.fillMaxWidth().height(1.dp).background(colors.divider))
                Block.CODE_BLOCK, Block.CODE_FENCE -> {
                    val code = remember(doc, node) { doc.codeText(node) }
                    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .background(colors.content.copy(alpha = .055f)).padding(10.dp)) {
                        AppText(code, Modifier.horizontalScroll(rememberScrollState()),
                            style = RinloType.detail.copy(fontFamily = FontFamily.Monospace))
                    }
                }
                else -> {
                    val heading = node.children.firstOrNull {
                        it.type == Token.ATX_CONTENT || it.type == Token.SETEXT_CONTENT
                    }
                    val style = when {
                        heading == null -> RinloType.body
                        node.type == Block.ATX_1 || node.type == Block.SETEXT_1 -> RinloType.title
                        else -> RinloType.section
                    }
                    AppText(documentText(doc, heading ?: node, browser), style = style)
                }
            }
        }
    }
}

@Composable
private fun MarkdownTable(doc: ParsedDocument, table: ASTNode, browser: ChatWebBrowser?) {
    val colors = LocalRinloColors.current
    val rows = remember(table) {
        table.children.filter { it.type == Gfm.HEADER || it.type == Gfm.ROW }
            .map { row -> row.children.filter { it.type == GfmToken.CELL } }
    }
    val alignment = remember(table) {
        table.children.firstOrNull { it.type == GfmToken.TABLE_SEPARATOR }?.let {
            doc.text(it).trim().trim('|').split('|').map { cell ->
                val sep = cell.trim()
                when {
                    sep.startsWith(':') && sep.endsWith(':') -> TextAlign.Center
                    sep.endsWith(':') -> TextAlign.End
                    else -> TextAlign.Start
                }
            }
        }.orEmpty()
    }
    val count = rows.maxOfOrNull { it.size } ?: 0
    if (count == 0) return
    // Let a long filename use spare space in a two-column table, without squeezing the description.
    val weights = remember(rows) {
        if (count == 2) List(2) { column ->
            val longest = rows.maxOf { row ->
                val cell = row.getOrNull(column)
                if (cell == null) 0 else cell.endOffset - cell.startOffset
            }
            longest.coerceIn(20, 30).toFloat()
        } else List(count) { 1f }
    }
    val shape = RoundedCornerShape(12.dp)
    BoxWithConstraints(Modifier.fillMaxWidth().clip(shape).border(1.dp, colors.divider, shape)) {
        // One horizontal scroll for the entire grid keeps headings and long filenames aligned.
        val width = maxOf(maxWidth, (count * 104).dp)
        Box(Modifier.horizontalScroll(rememberScrollState())) {
            Column(Modifier.width(width)) {
                rows.forEachIndexed { index, row ->
                    if (index > 0) Spacer(Modifier.fillMaxWidth().height(1.dp).background(colors.divider))
                    val header = index == 0
                    val background = when {
                        header -> Modifier.background(colors.primary.copy(alpha = .09f))
                        index % 2 == 0 -> Modifier.background(colors.content.copy(alpha = .03f))
                        else -> Modifier
                    }
                    Row(background) {
                        repeat(count) { column ->
                            val style = RinloType.detail.copy(
                                fontWeight = if (header) FontWeight.SemiBold else FontWeight.Normal,
                                textAlign = alignment.getOrNull(column) ?: TextAlign.Start,
                            )
                            val text = row.getOrNull(column)?.let { documentText(doc, it, browser) }
                            AppText(text ?: AnnotatedString(""), Modifier.weight(weights[column]).padding(horizontal = 8.dp, vertical = 9.dp), style)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun documentText(doc: ParsedDocument, node: ASTNode, browser: ChatWebBrowser?): AnnotatedString {
    val colors = LocalRinloColors.current
    return remember(doc, node, colors, browser) { InlineDocument(doc, browser, colors).render(node) }
}

private val escapedPunctuation = Regex("""\\([!-/:-@\[-`{-~])""")
private fun String.unescapeMarkdown() = replace(escapedPunctuation, "$1").replace("&lt;", "<")
    .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")

private class InlineDocument(
    private val doc: ParsedDocument,
    private val browser: ChatWebBrowser?,
    colors: RinloColors?,
) {
    private val linkStyle = colors?.let {
        TextLinkStyles(
            style = SpanStyle(color = it.primary, textDecoration = TextDecoration.Underline),
            pressedStyle = SpanStyle(background = it.primary.copy(alpha = .15f)),
        )
    }
    private val code = SpanStyle(fontFamily = FontFamily.Monospace,
        background = colors?.content?.copy(alpha = .065f) ?: Color.Unspecified)

    fun render(root: ASTNode): AnnotatedString = buildAnnotatedString {
        fun mark(start: Int, raw: String) {
            val url = raw.removeSurrounding("<", ">").unescapeMarkdown()
            if (browser == null || length <= start || url.length > 4096 ||
                !(url.startsWith("https://", true) || url.startsWith("http://", true)) ||
                !browser.allowed(url)) return
            addLink(LinkAnnotation.Clickable("document-$start", linkStyle) { browser.open(url) }, start, length)
        }
        fun write(node: ASTNode, depth: Int = 0, inLink: Boolean = false) {
            val children = node.children
            if (depth > 48) {
                append(doc.text(node))
                return
            }
            fun inner(from: Int, toTrim: Int, nested: Boolean = inLink) {
                for (i in from until children.size - toTrim) write(children[i], depth + 1, nested)
            }
            when (node.type) {
                Block.STRONG -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { inner(2, 2) }
                Block.EMPH -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { inner(1, 1) }
                Gfm.STRIKETHROUGH -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { inner(2, 2) }
                Block.CODE_SPAN -> {
                    val raw = doc.source.substring(children.first().endOffset, children.last().startOffset).replace('\n', ' ')
                    val trim = raw.startsWith(' ') && raw.endsWith(' ') && raw.isNotBlank()
                    withStyle(code) { append(if (trim) raw.substring(1, raw.lastIndex) else raw) }
                }
                Block.INLINE_LINK, Block.FULL_REFERENCE_LINK, Block.SHORT_REFERENCE_LINK -> {
                    val ref = children.firstOrNull { it.type == Block.LINK_LABEL }
                    val label = children.firstOrNull { it.type == Block.LINK_TEXT } ?: ref
                    val target = children.firstOrNull { it.type == Block.LINK_DESTINATION }
                        ?: ref?.let { doc.references?.getLinkInfo(doc.text(it))?.node }
                            ?.children?.firstOrNull { it.type == Block.LINK_DESTINATION }
                    if (label == null || target == null) {
                        append(doc.text(node))
                    } else {
                        val start = length
                        write(label, depth + 1, true)
                        if (length == start) append(doc.text(target))
                        if (!inLink) mark(start, doc.text(target))
                    }
                }
                Block.LINK_TEXT, Block.LINK_LABEL -> inner(1, 1, true)
                Block.IMAGE -> inner(1, 0)
                Block.AUTOLINK, GfmToken.GFM_AUTOLINK -> {
                    val start = length
                    val text = doc.text(node).removeSurrounding("<", ">")
                    append(text)
                    if (!inLink) mark(start, text)
                }
                Token.BLOCK_QUOTE, Token.HARD_LINE_BREAK -> Unit
                Token.HTML_TAG, Block.HTML_BLOCK -> append(doc.text(node))
                else -> if (children.isEmpty()) append(doc.text(node).unescapeMarkdown()) else inner(0, 0)
            }
        }
        write(root)
    }.let { result ->
        if (root.type == Block.PARAGRAPH) result else {
            val start = result.indexOfFirst { !it.isWhitespace() }
            if (start < 0) AnnotatedString("") else result.subSequence(start, result.indexOfLast { !it.isWhitespace() } + 1)
        }
    }
}
