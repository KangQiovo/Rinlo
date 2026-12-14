package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectMessageStatus
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ConversationRoomRow(
    room: DirectRoom,
    ownLabel: String,
    ownAvatar: String?,
    unreadCount: Int,
    onClick: () -> Unit,
    presence: RinloPresenceStatus? = null,
    style: ConversationStyle? = null,
    friendAlias: String = "",
    groupStartedAt: Long? = null,
) {
    val colors = LocalRinloColors.current
    val compact = LocalRinloAppearance.current.compact
    val title = when {
        room.isSelf -> ownLabel
        room.group == null -> accountDisplayName(room.label, room.peerId)
        else -> style?.groupAlias?.takeIf { it.isNotBlank() } ?: room.label
    }
    val preview = if (style?.privatePreview == true && room.preview != null &&
        room.membership == DirectMembership.JOINED
    ) stringResource(Res.string.privacy_preview_hidden) else conversationPreview(room)
    val favorite = style?.favorite == true && room.group == null && !room.isSelf
    val timestamp = room.activityTime(groupStartedAt)
    val stamp = timestamp?.let { formatMessageTime(it) }
    AppCard(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().conversationRowAction(onClick)
                .heightIn(min = if (compact) 56.dp else 68.dp)
                .padding(horizontal = 14.dp, vertical = if (compact) 7.dp else 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                // Keep the presence ring outside the circular touch/ripple clip.
                PresenceAvatar(presence.takeUnless { room.membership == DirectMembership.ARCHIVED }, inset = 4.dp) {
                    ChatProfileAvatar(onOpen = null, size = 48.dp) {
                        ConversationAvatar(room, ownLabel, ownAvatar)
                    }
                }
                if (unreadCount > 0 && room.membership != DirectMembership.ARCHIVED) {
                    val unread = stringResource(Res.string.notifications_chat_count, unreadCount)
                    MessageRoomBadge(unreadCount, Modifier.align(Alignment.TopEnd).clearAndSetSemantics {
                        contentDescription = unread
                    })
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (friendAlias.isNotBlank()) {
                        AppText(friendAlias, modifier = Modifier.weight(1f), style = RinloType.body,
                            color = readableAliasColor(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    } else InlineAccountName(title, room.isSelf, RinloType.body, Modifier.weight(1f))
                    if (room.membership != DirectMembership.ARCHIVED) ConversationOptionBadges(room.pinned, room.muted, favorite)
                    if (stamp != null) AppText(
                        stamp, modifier = if (room.isSelf || favorite) SelfStampWidth else StampWidth, style = RinloType.caption,
                        color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (groupStartedAt != null || preview.isNotBlank()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        if (groupStartedAt != null) AppText(stringResource(Res.string.group_stage_active),
                            style = RinloType.detail, color = colors.error, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (preview.isNotBlank() && (groupStartedAt == null || room.preview?.call == null)) {
                            AppText(preview, modifier = Modifier.weight(1f), style = RinloType.detail,
                                color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

// Limit the timestamp during the existing Row measure pass instead of creating a
// subcomposition for every conversation. Leave room for the name even with badges.
private val StampWidth = stampWidth(0.59f)
private val SelfStampWidth = stampWidth(0.45f)

private fun stampWidth(fraction: Float) = Modifier.layout { measurable, constraints ->
    val cap = minOf(144.dp.roundToPx(), (constraints.maxWidth * fraction).toInt())
    val stamp = measurable.measure(constraints.copy(maxWidth = cap.coerceAtLeast(constraints.minWidth)))
    layout(stamp.width, stamp.height) { stamp.placeRelative(0, 0) }
}

@Composable
internal fun ConversationAvatar(room: DirectRoom, ownLabel: String, ownAvatar: String?, size: Dp = 40.dp) {
    if (room.isSelf) {
        IdentityAvatar(ownLabel, size = size, location = ownAvatar ?: room.peerAvatarUrl,
            lookupUserId = room.peerId.takeUnless { it.isBlank() })
    } else {
        RoomIdentityAvatar(room, size = size)
    }
}

@Composable
private fun conversationPreview(room: DirectRoom): String {
    if (room.membership == DirectMembership.ARCHIVED) return stringResource(Res.string.chat_archived_title)
    if (room.membership == DirectMembership.WAITING) return stringResource(Res.string.home_awaiting_invite_acceptance)
    val message = room.preview ?: return ""
    if (LocalRinloAppearance.current.privacy.hideListPreviews) return stringResource(Res.string.privacy_preview_hidden)
    if (message.status == DirectMessageStatus.ENCRYPTED) return stringResource(Res.string.conversation_preview_encrypted)
    if (message.status == DirectMessageStatus.REDACTED) return redactedMessageLabel(message)
    message.call?.let { call ->
        val label = stringResource(if (call.video) Res.string.direct_video_call else Res.string.direct_voice_call)
        return "[$label]"
    }
    if (message.forwardedRecordCount != null) return stringResource(Res.string.chat_forward_preview)
    if (message.contactCard != null) return stringResource(Res.string.chat_card_list_preview)
    if (message.file?.isEmojiMessage == true) return stringResource(Res.string.chat_emoji_preview)
    val momentsMedia = remember(message.text, message.aiGenerated) { message.momentsMediaLink() }
    val summary = when {
        message.image -> stringResource(Res.string.chat_image_attach)
        message.location != null -> stringResource(Res.string.chat_location_title)
        message.file != null -> message.file?.bubbleLabel()?.singleLinePreview().orEmpty()
            .ifBlank { stringResource(Res.string.chat_document) }
        momentsMedia != null -> stringResource(momentsMedia.kind.chatLabel())
        message.momentsPostLink() != null -> stringResource(Res.string.chat_shared_post)
        else -> remember(message.text) { message.text.singleLinePreview() }
    }
    if (summary.isBlank()) return ""
    val sender = when {
        message.own -> stringResource(Res.string.tab_profile)
        else -> message.senderName?.visibleSenderName(message.senderId)
            ?: room.label.visibleSenderName(room.peerId).takeIf { room.group == null }
    }
    return sender?.let { stringResource(Res.string.conversation_preview_from, it, summary) } ?: summary
}

private val PreviewWhitespace = Regex("[\\s\\u0085\\u2028\\u2029]+")

private fun String.singleLinePreview(): String = replace(PreviewWhitespace, " ").trim()

private fun String.visibleSenderName(userId: String?): String? = singleLinePreview().takeIf { label ->
    label.isNotBlank() && label != userId && label != userId?.removePrefix("@")?.substringBefore(':') &&
        !(label.startsWith('@') && ':' in label)
}

@Composable
internal expect fun MessageRoomBadge(count: Int, modifier: Modifier)

@Composable
internal expect fun Modifier.conversationRowAction(onClick: () -> Unit): Modifier
