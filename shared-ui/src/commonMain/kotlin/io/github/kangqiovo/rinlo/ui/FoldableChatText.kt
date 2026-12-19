package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

// Bound the work before parsing links and shaping paragraphs, even on a single long line.
private fun previewEnd(text: String): Int {
    var end = minOf(320, text.length)
    var lines = 1
    for (i in 0 until end) {
        if (text[i] == '\n' && ++lines > 8) {
            end = i
            break
        }
    }
    if (end == text.length) return end
    while (end > 0 && text.insideGlyph(end)) end--
    return end
}

@Composable
internal fun FoldableChatText(
    text: String,
    query: String = "",
    own: Boolean = false,
    modifier: Modifier = Modifier,
    style: TextStyle = RinloType.body,
    onActions: (() -> Unit)? = null,
    links: Boolean = true,
    bubblePadding: Boolean = false,
) {
    val end = remember(text) { previewEnd(text) }
    if (end == text.length) {
        ChatTextBody(text, query, own, modifier, style, onActions, links, bubblePadding)
        return
    }

    // Only the toggle is saved, never the original message or a search term.
    var expanded by rememberSaveable(text) { mutableStateOf(false) }
    val colors = LocalRinloColors.current
    Column(modifier) {
        if (expanded) {
            ChatTextBody(text, query, own, Modifier, style, onActions, links, bubblePadding)
        } else {
            val preview = remember(text, query, end) {
                val needle = query.trim()
                val prefix = text.substring(0, end).trimEnd()
                if (needle.isNotEmpty() && !prefix.contains(needle, ignoreCase = true)) {
                    searchExcerpt(text, needle)?.let { return@remember it to 0 }
                }
                // Never offer a clickable truncated URL, including inside a search excerpt.
                val safeEnd = if (text[end].isWhitespace()) prefix.length
                    else prefix.indexOfLast { it.isWhitespace() } + 1
                (prefix + "…") to safeEnd
            }
            ChatTextBody(preview.first, query, own, Modifier, style, onActions, links, bubblePadding, preview.second)
        }
        AppText(
            stringResource(if (expanded) Res.string.chat_collapse_text else Res.string.chat_expand_text),
            color = if (own) colors.onPrimaryContainer else colors.primary,
            style = RinloType.detail,
            modifier = Modifier.clickable(role = Role.Button) { expanded = !expanded }
                .padding(horizontal = if (bubblePadding) 13.dp else 4.dp, vertical = 11.dp),
        )
    }
}

@Composable
private fun ChatTextBody(
    text: String, query: String, own: Boolean, modifier: Modifier, style: TextStyle,
    onActions: (() -> Unit)?, links: Boolean, bubblePadding: Boolean, linkEnd: Int = text.length,
) {
    val content = if (links) linkedChatText(text, query, own, linkEnd)
        else highlightedHistoryText(text, query, own)
    val actions = if (onActions == null) modifier else
        modifier.messageTextActions(content, stringResource(Res.string.chat_message_actions), onActions)
    AppText(content, style = style, modifier = if (bubblePadding)
        actions.padding(horizontal = 13.dp, vertical = 10.dp) else actions)
}
