package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.chat.ContactInvitationDecision
import io.github.kangqiovo.rinlo.chat.ChatFileDetails
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectMessage
import io.github.kangqiovo.rinlo.chat.DirectMessageStatus
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.chat.MomentsMediaLink
import io.github.kangqiovo.rinlo.chat.MomentsPostLink
import io.github.kangqiovo.rinlo.ui.MomentsActivity
import io.github.kangqiovo.rinlo.ui.MomentsActivityKind
import io.github.kangqiovo.rinlo.ui.RinloNoticeKind
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString

internal const val NoticePreviewLimit = 3

/** One instance per signed-in owner. Seeing the list suppresses repeat alerts, never the pending badge. */
internal class IncomingRequestNotices {
    private val seen = mutableSetOf<String>()

    fun update(rooms: List<DirectRoom>, viewingContacts: Boolean): List<DirectRoom> {
        val incoming = rooms.filter { it.membership == DirectMembership.INVITED && !it.isSelf && !it.muted }
        val active = incoming.mapTo(mutableSetOf(), DirectRoom::id)
        seen.retainAll(active)
        if (viewingContacts) seen.addAll(active)
        return incoming.filter { it.id !in seen }
    }
}

internal suspend fun incomingRequestPreviews(rooms: List<DirectRoom>): List<RinloNoticePreview> =
    rooms.take(NoticePreviewLimit).map { room ->
        val name = noticeName(room.label, room.peerId, room.id)
        val text = when {
            room.group != null -> getString(Res.string.notice_group_invitation)
            name != null -> getString(Res.string.notice_contact_requested_by, name)
            else -> getString(Res.string.notice_contact_requested)
        }
        RinloNoticePreview(room.id, text)
    }

internal fun MomentsActivityKind.noticeKind(): RinloNoticeKind = when (this) {
    MomentsActivityKind.LIKE -> RinloNoticeKind.LIKE
    MomentsActivityKind.COMMENT -> RinloNoticeKind.COMMENT
    MomentsActivityKind.REPLY -> RinloNoticeKind.REPLY
    MomentsActivityKind.REPOST -> RinloNoticeKind.REPOST
    MomentsActivityKind.MENTION -> RinloNoticeKind.MENTION
    MomentsActivityKind.MODERATION -> RinloNoticeKind.MODERATION
}

internal suspend fun buildNoticePreviews(
    rooms: List<DirectRoom>,
    unreadRooms: Map<String, Int>,
    activeRoomId: String?,
    activity: Map<RinloNoticeKind, List<MomentsActivity>>,
): Map<RinloNoticeKind, List<RinloNoticePreview>> {
    val result = mutableMapOf<RinloNoticeKind, List<RinloNoticePreview>>()
    val chatPreviews = rooms.asSequence()
        .filter { it.id != activeRoomId && it.membership == DirectMembership.JOINED && !it.muted && !it.isSelf }
        .filter { (unreadRooms[it.id] ?: 0) > 0 }
        .mapNotNull { room ->
            val message = room.preview ?: return@mapNotNull null
            val id = message.eventId?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val senderId = message.senderId ?: return@mapNotNull null
            if (message.own || message.status != DirectMessageStatus.SENT ||
                room.group == null && senderId != room.peerId
            ) return@mapNotNull null
            val nickname = if (room.group == null) room.label else message.senderName
            val name = noticeName(nickname, senderId, room.id) ?: return@mapNotNull null
            val label = if (message.contactCard != null) Res.string.chat_card_preview else message.noticeMediaLabel()
            val caption = (message.contactCard?.nickname ?: message.text)
                .replace(InternalAddress, " ").replace(room.id, "").noticeLine(160)
            if (caption.isBlank() && label == null && message.forwardedRecordCount == null) return@mapNotNull null
            ChatNotice(id, message.timestamp, name, caption, label, message.forwardedRecordCount)
        }
        .sortedByDescending(ChatNotice::timestamp)
        .distinctBy(ChatNotice::id)
        .take(NoticePreviewLimit)
        .toList()
        .map { message ->
            val content = when {
                // The merged-record wire body is a fixed English fallback, not a user caption.
                message.recordCount != null -> getString(Res.string.notice_preview_record, message.recordCount)
                message.mediaLabel == Res.string.chat_card_preview -> if (message.text.isBlank()) getString(Res.string.chat_contact_card)
                    else getString(Res.string.chat_card_preview, message.text)
                message.text.isNotBlank() -> message.text
                else -> getString(checkNotNull(message.mediaLabel))
            }
            RinloNoticePreview(message.id, getString(Res.string.notice_preview_chat, message.sender, content))
        }
    if (chatPreviews.isNotEmpty()) result[RinloNoticeKind.CHAT] = chatPreviews
    for ((kind, items) in activity) {
        if (kind == RinloNoticeKind.CHAT) continue
        val previews = items.filter { !it.read && it.kind.noticeKind() == kind }
            .distinctBy(MomentsActivity::id).take(NoticePreviewLimit).mapNotNull { item ->
                val label = when (item.kind) {
                    MomentsActivityKind.LIKE -> Res.string.notice_preview_like
                    MomentsActivityKind.COMMENT -> Res.string.notice_preview_comment
                    MomentsActivityKind.REPLY -> Res.string.notice_preview_reply
                    MomentsActivityKind.REPOST -> Res.string.notice_preview_repost
                    MomentsActivityKind.MENTION -> if (item.commentId == null) {
                        Res.string.notice_preview_mention_post
                    } else Res.string.notice_preview_mention_comment
                    MomentsActivityKind.MODERATION ->
                        return@mapNotNull RinloNoticePreview(item.id, getString(Res.string.moments_activity_moderation))
                }
                val actor = item.actor?.let { noticeName(it.nickname, it.userId) } ?: return@mapNotNull null
                RinloNoticePreview(item.id, getString(label, actor))
            }
        if (previews.isNotEmpty()) result[kind] = previews
    }
    return result
}

private class ChatNotice(
    val id: String,
    val timestamp: Long,
    val sender: String,
    val text: String,
    val mediaLabel: StringResource?,
    val recordCount: Int?,
)

private val InternalAddress = Regex("""(?:rinlo|mxc|content|file)://\S*|(?:matrix:|geo:)\S+""", RegexOption.IGNORE_CASE)

private fun DirectMessage.noticeMediaLabel(): StringResource? = when (if (aiGenerated) null else MomentsMediaLink.parse(text.trim())?.kind) {
    MomentsMediaLink.Kind.PHOTO -> Res.string.notice_preview_photo
    MomentsMediaLink.Kind.GIF -> Res.string.moments_media_gif
    MomentsMediaLink.Kind.VIDEO -> Res.string.moments_media_video
    null -> when {
        location != null -> Res.string.chat_location_title
        file != null -> file?.noticeLabel()
        image -> Res.string.notice_preview_photo
        !aiGenerated && MomentsPostLink.parse(text) != null -> Res.string.chat_shared_post
        else -> null
    }
}

private fun ChatFileDetails.noticeLabel(): StringResource {
    val type = mimeType.substringBefore(';').trim().lowercase()
    val extension = name.substringAfterLast('.', "").lowercase()
    val generic = type.isEmpty() || type == "application/octet-stream"
    return when {
        isEmojiMessage -> Res.string.chat_emoji_preview
        name.equals("voice.m4a", ignoreCase = true) && (generic || type.startsWith("audio/")) ->
            Res.string.chat_voice_title
        type == "image/gif" || generic && extension == "gif" -> Res.string.moments_media_gif
        type.startsWith("video/") || generic && extension in VideoExtensions -> Res.string.moments_media_video
        type.startsWith("audio/") || generic && extension in AudioExtensions -> Res.string.notice_preview_audio
        visualMedia -> Res.string.notice_preview_photo
        else -> Res.string.notice_preview_file
    }
}

private val VideoExtensions = setOf("3gp", "m4v", "mkv", "mov", "mp4", "webm")
private val AudioExtensions = setOf("aac", "flac", "m4a", "mp3", "ogg", "opus", "wav")

internal fun noticeName(nickname: String?, userId: String, roomId: String? = null): String? {
    val name = nickname.orEmpty().replace(InternalAddress, " ").noticeLine(56).takeUnless {
        it == roomId || (it.startsWith('@') || it.startsWith('!')) && ':' in it
    }
    if (!name.isNullOrBlank()) return name
    if (!userId.startsWith('@') || ':' !in userId) return null
    return userId.substring(1).substringBefore(':').noticeLine(56).takeIf(String::isNotBlank)
}

private fun String.noticeLine(limit: Int): String = buildString {
    var next = 0
    var codePoints = 0
    for (index in this@noticeLine.indices) {
        if (index < next) continue
        val character = this@noticeLine[index]
        if (character in '\u202A'..'\u202E' || character in '\u2066'..'\u2069') continue
        if (codePoints == limit) break
        if (character.isWhitespace() || character.isISOControl()) {
            if (isNotEmpty() && last() != ' ') {
                append(' ')
                codePoints++
            }
            continue
        }
        if (character.isHighSurrogate()) {
            val low = this@noticeLine.getOrNull(index + 1)?.takeIf(Char::isLowSurrogate) ?: continue
            append(character).append(low)
            next = index + 2
        } else if (!character.isLowSurrogate()) {
            append(character)
        } else continue
        codePoints++
    }
}.trim()

internal suspend fun ContactInvitationDecision.contactPreview(): RinloNoticePreview {
    val nickname = recipientNickname?.let { noticeName(it, "") }
    val text = when {
        accepted && nickname != null -> getString(Res.string.notice_contact_accepted_by, nickname)
        accepted -> getString(Res.string.notice_contact_accepted)
        nickname != null -> getString(Res.string.notice_contact_declined_by, nickname)
        else -> getString(Res.string.notice_contact_declined)
    }
    return RinloNoticePreview(eventId, text)
}

internal suspend fun DirectRoom.systemPreview(): RinloNoticePreview? {
    val preview = buildNoticePreviews(listOf(this), mapOf(id to 1), null, emptyMap())[RinloNoticeKind.CHAT]
        ?.singleOrNull() ?: return null
    val message = this.preview ?: return null
    if (message.contactCard != null) return preview
    val media = message.noticeMediaLabel() ?: return preview
    if (message.forwardedRecordCount != null || message.text.replace(InternalAddress, "").isBlank()) return preview
    val name = noticeName(if (group == null) label else message.senderName, message.senderId ?: return null, id)
        ?: return preview
    val caption = message.text.replace(InternalAddress, " ").replace(id, "").noticeLine(160)
    if (caption.isEmpty()) return preview
    val kind = getString(media)
    val body = if (caption == kind || caption == message.file?.name) kind else "[$kind] $caption"
    return RinloNoticePreview(preview.id, getString(Res.string.notice_preview_chat, name, body))
}
