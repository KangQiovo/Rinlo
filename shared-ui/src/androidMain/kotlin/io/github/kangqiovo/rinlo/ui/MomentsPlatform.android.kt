package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.withStyle
import io.github.kangqiovo.rinlo.chat.chatWebLinkRanges
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.moments_read_full
import org.jetbrains.compose.resources.stringResource
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal actual fun MomentsTextField(
    value: TextFieldValue,
    change: (TextFieldValue) -> Unit,
    label: String,
    enabled: Boolean,
    maxLines: Int,
    transform: VisualTransformation,
) {
    val colors = LocalRinloColors.current
    TextField(
        value = value, onValueChange = change, label = label,
        modifier = Modifier.fillMaxWidth(), enabled = enabled, singleLine = false, maxLines = maxLines,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        visualTransformation = transform,
        colors = TextFieldDefaults.textFieldColors(
            backgroundColor = MiuixTheme.colorScheme.surfaceVariant,
            labelColor = colors.muted, borderColor = colors.primary,
        ),
    )
}

@Composable
internal actual fun formatTimeWithSeconds(timestamp: Long): String {
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    val zone = ZoneId.systemDefault()
    return remember(timestamp, locale, zone) {
        DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", locale)
            .withZone(zone)
            .format(Instant.ofEpochMilli(timestamp))
    }
}

@Composable
internal actual fun MomentsMentionText(
    text: String, mentionNames: Map<String, String>, previewLines: Int, onMore: (() -> Unit)?, onProfile: (String) -> Unit,
) {
    val colors = LocalRinloColors.current
    val openProfile by rememberUpdatedState(onProfile)
    val browser = LocalChatWebBrowser.current
    val linkStyle = TextLinkStyles(SpanStyle(color = colors.primary, fontWeight = FontWeight.Medium))
    val formatted = remember(text, mentionNames, linkStyle, previewLines, browser) {
        // One lookahead line tells us when a full row budget still omitted content.
        val limit = if (previewLines == Int.MAX_VALUE) Int.MAX_VALUE else previewLines + 1
        formatMarkdown(text, mentionNames, linkStyle, limit, browser) { openProfile(it) }
    }
    if (previewLines == Int.MAX_VALUE) {
        Column {
            for (line in formatted) Text(text = line.content, style = line.style, color = colors.content)
        }
        return
    }
    val measurer = rememberTextMeasurer()
    val full = stringResource(Res.string.moments_read_full)
    val suffix = remember(full, colors.primary, onMore != null) {
        buildAnnotatedString {
            append('…')
            if (onMore != null) {
                append('\u00a0')
                withStyle(SpanStyle(color = colors.primary, fontWeight = FontWeight.Medium)) {
                    append(full.replace(' ', '\u00a0'))
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = constraints.maxWidth
        val result = remember(measurer, formatted, width, previewLines, suffix) {
            measurePreview(measurer, formatted, width, previewLines, suffix)
        }
        // Links inside Text consume their own taps. Everything else, including the
        // inline suffix, opens the same detail as tapping the surrounding card.
        Column(if (onMore == null) Modifier else Modifier.fillMaxWidth()
            .clickable(onClickLabel = full, onClick = onMore)) {
            for (part in result) Text(text = part.content, style = part.style, color = colors.content)
        }
    }
}

class MomentsMarkdownLine internal constructor(val content: AnnotatedString, val heading: Boolean, val code: Boolean)

private val MomentsMarkdownLine.style get() = when {
    code -> RinloType.detail.copy(fontFamily = FontFamily.Monospace)
    heading -> RinloType.section
    else -> RinloType.body
}

/** Shape the suffix as part of the last visible paragraph, including when the
 * cutoff falls exactly on a Markdown paragraph boundary. Never split an emoji or link. */
private fun measurePreview(
    measurer: TextMeasurer, formatted: List<MomentsMarkdownLine>, width: Int, limit: Int, suffix: AnnotatedString,
): List<MomentsMarkdownLine> {
    val lines = mutableListOf<MomentsMarkdownLine>()
    val bounds = Constraints(maxWidth = width)
    var remaining = limit
    for ((index, line) in formatted.withIndex()) {
        fun layout(value: AnnotatedString) = measurer.measure(
            value, style = line.style, maxLines = remaining, constraints = bounds, overflow = TextOverflow.Clip,
        )
        val result = layout(line.content)
        if (result.multiParagraph.didExceedMaxLines || (result.lineCount == remaining && index < formatted.lastIndex)) {
            val end = result.getLineEnd(result.lineCount - 1, visibleEnd = true)
            val breaks = android.icu.text.BreakIterator.getCharacterInstance().apply { setText(line.content.text) }
            val links = line.content.getLinkAnnotations(0, end)
            fun clipped(offset: Int): AnnotatedString {
                var cut = if (breaks.isBoundary(offset)) offset else breaks.preceding(offset)
                links.firstOrNull { it.start < cut && cut < it.end }?.let { cut = it.start }
                while (cut > 0 && line.content.text[cut - 1].isWhitespace()) cut--
                return buildAnnotatedString {
                    if (cut > 0) append(line.content.subSequence(0, cut))
                    append(suffix)
                }
            }
            var best = clipped(end)
            if (layout(best).multiParagraph.didExceedMaxLines) {
                var low = 0
                var high = end
                while (low < high) {
                    val mid = (low + high + 1) / 2
                    if (layout(clipped(mid)).multiParagraph.didExceedMaxLines) high = mid - 1 else low = mid
                }
                best = clipped(low)
            }
            lines.add(MomentsMarkdownLine(best, line.heading, line.code))
            break
        }
        lines.add(line)
        remaining -= result.lineCount
    }
    return lines
}

/** Match identities once in the exact draft. Stripping Markdown must never create a new recipient. */
fun renderMomentsMarkdown(
    text: String,
    names: Map<String, String>,
    linkStyle: TextLinkStyles,
    browser: ChatWebBrowser? = null,
    openProfile: (String) -> Unit,
): List<MomentsMarkdownLine> = formatMarkdown(text, names, linkStyle, Int.MAX_VALUE, browser, openProfile)

private fun formatMarkdown(
    text: String, names: Map<String, String>, linkStyle: TextLinkStyles, limit: Int,
    browser: ChatWebBrowser?, openProfile: (String) -> Unit,
): List<MomentsMarkdownLine> {
    val mentions = momentsMentions(text, names)
    var next = 0
    return markdownPreview(text).asSequence().take(limit).map { line ->
        while (next < mentions.size && mentions[next].range.first < line.sourceOffset) next++
        val first = next
        val end = line.sourceOffset + line.text.length
        while (next < mentions.size && mentions[next].range.first < end) next++
        val content = line.renderMentions(mentions.subList(first, next), linkStyle, browser, openProfile)
        MomentsMarkdownLine(content, line.heading, line.code)
    }.toList()
}

private fun PreviewLine.renderMentions(
    mentions: List<MomentsMention>,
    linkStyle: TextLinkStyles,
    browser: ChatWebBrowser?,
    openProfile: (String) -> Unit,
): AnnotatedString {
    if (code) return AnnotatedString(momentsShareText(text, emptyMap()))
    val original = text
    // Paths and legacy account localparts can contain Markdown delimiters. Preserve the
    // original positions so styling cannot rewrite a URL or the destination of an @mention.
    val markup = if ('_' !in text && '*' !in text && '~' !in text) text else {
        val chars = text.toCharArray()
        for (mention in mentions) chars.fill('x', mention.range.first - sourceOffset, mention.range.last + 1 - sourceOffset)
        if (browser != null) for (range in chatWebLinkRanges(text, browser.allowed)) {
            for (i in range) if (chars[i] in "_*~") chars[i] = 'x'
        }
        chars.concatToString()
    }
    return buildAnnotatedString {
        var token = 0
        fun appendProse(from: Int, until: Int) {
            if (from >= until) return
            val offset = length
            append(original, from, until)
            if (browser == null) return
            val prose = original.substring(from, until)
            for (range in chatWebLinkRanges(prose, browser.allowed)) {
                val url = prose.substring(range)
                addLink(LinkAnnotation.Url(url, linkStyle) { browser.open(url) },
                    offset + range.first, offset + range.last + 1)
            }
        }
        fun appendRange(from: Int, until: Int) {
            var cursor = from
            while (token < mentions.size && mentions[token].range.first - sourceOffset < until) {
                val mention = mentions[token++]
                val first = mention.range.first - sourceOffset
                val end = mention.range.last + 1 - sourceOffset
                if (first < cursor || end > until) continue
                appendProse(cursor, first)
                val start = length
                append(mention.label)
                addLink(LinkAnnotation.Clickable(mention.userId, linkStyle) { openProfile(mention.userId) }, start, length)
                cursor = end
            }
            appendProse(cursor, until)
        }
        var next = 0
        for (part in MomentsInlineMarkdown.findAll(markup)) {
            appendRange(next, part.range.first)
            val index = (1 until part.groups.size).first { part.groups[it] != null }
            val range = checkNotNull(part.groups[index]).range
            when (index) {
                1 -> withStyle(inlineMarkdownStyle(index)) { append(momentsShareText(original.substring(range), emptyMap())) }
                in 2..5 -> withStyle(inlineMarkdownStyle(index)) { appendRange(range.first, range.last + 1) }
                else -> {
                    val url = original.substring(checkNotNull(part.groups[7]).range)
                    // Images are not inline links. Nor should invalid destinations be auto-linked by label.
                    if (original[part.range.first] == '!' ||
                        (browser != null && chatWebLinkRanges(url, browser.allowed).singleOrNull() != url.indices) ||
                        (browser == null && !url.startsWith("https://", true) && !url.startsWith("http://", true))
                    ) {
                        append(momentsShareText(original.substring(part.range), emptyMap()))
                        next = part.range.last + 1
                        continue
                    }
                    val start = length
                    append(momentsShareText(original.substring(range), emptyMap()))
                    val link = if (browser == null) LinkAnnotation.Url(url, linkStyle)
                        else LinkAnnotation.Url(url, linkStyle) { browser.open(url) }
                    addLink(link, start, length)
                }
            }
            next = part.range.last + 1
        }
        appendRange(next, original.length)
    }
}

private val MomentsInlineMarkdown = Regex(
    InlineMarkdown.pattern + """|!?\[([^\[\]\n]+)]\(((?:[^\s()]|\([^\s()]*\))+)\)""",
    RegexOption.IGNORE_CASE,
)

@Composable
internal actual fun MomentsChoiceIndicator(selected: Boolean, multiple: Boolean) {
    if (multiple) {
        Checkbox(state = if (selected) ToggleableState.On else ToggleableState.Off, onClick = null)
    } else {
        RadioButton(selected = selected, onClick = null)
    }
}
