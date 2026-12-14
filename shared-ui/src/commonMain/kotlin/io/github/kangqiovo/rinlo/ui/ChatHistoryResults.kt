package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.ChatHistoryFilter
import io.github.kangqiovo.rinlo.chat.ChatHistoryQuery
import io.github.kangqiovo.rinlo.chat.DirectMessage
import io.github.kangqiovo.rinlo.chat.chatWebLinkRanges
import io.github.kangqiovo.rinlo.chat.historyMediaFilter
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import org.jetbrains.compose.resources.stringResource

internal fun ChatHistoryFilter.labelResource() = when (this) {
    ChatHistoryFilter.ALL -> Res.string.history_filter_all
    ChatHistoryFilter.IMAGE -> Res.string.history_filter_image
    ChatHistoryFilter.VIDEO -> Res.string.moments_media_video
    ChatHistoryFilter.FILE -> Res.string.history_filter_file
    ChatHistoryFilter.VOICE -> Res.string.history_filter_voice
    ChatHistoryFilter.LINK -> Res.string.history_filter_link
}

@Composable
internal fun HistorySearchResult(
    message: DirectMessage,
    query: ChatHistoryQuery,
    senderName: String?,
    cachedThumbnail: (suspend (DirectMessage) -> ByteArray?)?,
    groupDocument: Boolean = false,
    onSelect: () -> Unit,
) {
    val media = remember(message) { message.historyMediaFilter() }
    val colors = LocalRinloColors.current
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClickLabel = stringResource(Res.string.history_search_open), onClick = onSelect)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (media != null) HistoryResultIcon(message, media, cachedThumbnail)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val sender = senderName?.takeIf(String::isNotBlank) ?: stringResource(
                if (message.own) Res.string.tab_profile else Res.string.group_unknown_sender,
            )
            val stamp = stringResource(if (groupDocument) Res.string.group_file_by else Res.string.chat_sender_stamp,
                sender, formatMessageTime(message.timestamp))
            AppText(stamp, style = RinloType.caption, color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val document = message.file?.takeIf { groupDocument && it.isGroupDocument }
            val shared = message.momentsMediaLink()
            val allowed = LocalChatWebBrowser.current?.allowed
            val card = message.contactCard
            when {
                message.file?.isEmojiMessage == true -> AppText(stringResource(Res.string.chat_emoji_preview), style = RinloType.detail)
                card != null -> AppText(highlightedHistoryText(card.previewLabel(), query.text),
                    style = RinloType.detail.copy(color = colors.content), maxLines = 2, overflow = TextOverflow.Ellipsis)
                document != null -> {
                    if (query.text.isBlank()) AppText(document.name, style = RinloType.detail,
                        maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
                    else AppText(highlightedHistoryText(document.name, query.text),
                        style = RinloType.detail.copy(color = colors.content), maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
                    AppText(document.description(), style = RinloType.caption, color = colors.muted,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                shared != null -> AppText(stringResource(shared.kind.chatLabel()), style = RinloType.detail)
                query.text.isNotEmpty() -> {
                    val excerpt = remember(message, query) { historySearchExcerpt(message, query.text) }
                    AppText(highlightedHistoryText(excerpt, query.text),
                        style = RinloType.detail.copy(color = colors.content), maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
                query.filter == ChatHistoryFilter.LINK && allowed != null -> {
                    val links = remember(message.text, allowed) { chatWebLinkRanges(message.text, allowed) }
                    val address = links.firstOrNull()?.let { message.text.substring(it) }
                    AppText(address ?: stringResource(query.filter.labelResource()),
                        style = RinloType.detail, color = colors.content, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                else -> {
                    val preview = remember(message, media) {
                        if (media == ChatHistoryFilter.VOICE) null
                        else listOfNotNull(message.file?.name, message.text)
                            .filter(String::isNotBlank).distinct().joinToString(" | ")
                    }
                    val fallback = if (media == ChatHistoryFilter.IMAGE) Res.string.chat_image_attach
                        else query.filter.labelResource()
                    AppText(preview?.takeIf(String::isNotBlank) ?: stringResource(fallback),
                        style = RinloType.detail, color = colors.content, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun HistoryResultIcon(
    message: DirectMessage,
    media: ChatHistoryFilter,
    cachedThumbnail: (suspend (DirectMessage) -> ByteArray?)?,
) {
    val symbol = when (media) {
        ChatHistoryFilter.IMAGE -> ComposerSymbol.Photo
        ChatHistoryFilter.VIDEO -> ComposerSymbol.Video
        ChatHistoryFilter.VOICE -> ComposerSymbol.VoiceClip
        else -> ComposerSymbol.File
    }
    val thumbnail by produceState<ImageBitmap?>(null, message.eventId, media) {
        if (cachedThumbnail == null || (!message.image && message.file?.isVideo != true)) return@produceState
        try {
            val bytes = cachedThumbnail(message) ?: return@produceState
            try {
                ensureActive()
                val decoded = decodeDirectImage(bytes, maximumSide = 144)
                ensureActive()
                value = decoded
            } finally {
                bytes.fill(0)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The event remains a valid search result when no usable local thumbnail is available.
        }
    }
    Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
        val bitmap = thumbnail
        if (bitmap != null) Image(bitmap, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)))
        else ComposerToolIcon(symbol)
    }
}
