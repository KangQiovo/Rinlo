package io.github.kangqiovo.rinlo.chat

import io.github.kangqiovo.rinlo.session.isValidNewNickname

enum class GroupRole { OWNER, ADMIN, MEMBER }

/** true means the server accepted an invitation, not that the member joined. */
fun interface GroupInviteSender {
    suspend fun send(ownId: String, roomId: String, contactRoomId: String, userId: String): Boolean
}

sealed interface GroupOwnerChange {
    data class Transfer(val target: String) : GroupOwnerChange {
        override fun toString() = "Transfer(redacted)"
    }
    data object Disband : GroupOwnerChange
}

fun interface GroupLifecycle {
    suspend fun apply(ownId: String, roomId: String, change: GroupOwnerChange)
}

interface GroupModeration {
    val lifecycle: GroupLifecycle? get() = null
    val invitations: GroupInviteSender? get() = null
    val files: GroupFilePolicy? get() = null
    suspend fun setAdmin(roomId: String, userId: String, admin: Boolean)
    suspend fun muteMembers(roomId: String, muted: Boolean)
    suspend fun muteMember(roomId: String, userId: String, muted: Boolean)
}

/** Only a room policy flag is public. File names, contents and decryption material stay in encrypted messages. */
interface GroupFilePolicy {
    suspend fun read(roomId: String): GroupFileAccess
    suspend fun setMemberUploads(roomId: String, allowed: Boolean)
}

data class GroupFileAccess(val membersAllowed: Boolean, val mayUpload: Boolean, val mayEdit: Boolean)

data class GroupRoomSummary(
    val memberCount: Int?,
    val role: GroupRole,
    val inviterId: String? = null,
)

data class GroupMember(
    val userId: String,
    val displayName: String,
    val avatarUrl: String?,
    val role: GroupRole,
    val membership: DirectMembership,
    /** Two delegated administrators may have different Matrix power levels. */
    val powerLevel: Long? = null,
    val immutableCreator: Boolean = false,
)

data class GroupRoster(
    val roomId: String,
    val members: List<GroupMember>,
    val ownRole: GroupRole,
    val canInvite: Boolean,
    val canRemove: Boolean,
    val canRename: Boolean,
    val canChangeAvatar: Boolean = false,
    val membersMuted: Boolean = false,
    val highlights: Set<String> = emptySet(),
) {
    private val membersById by lazy { members.associateBy { it.userId } }

    /** A re-invitation contains a profile snapshot, not a current group nickname. */
    fun joinedMember(room: String, userId: String): GroupMember? =
        if (roomId != room) null else membersById[userId]?.takeIf { it.membership == DirectMembership.JOINED }

    fun joinedSelf(ownId: String) = joinedMember(roomId, ownId)?.takeIf { it.role == ownRole }

    fun canRemoveMember(userId: String, ownId: String): Boolean {
        if (!canRemove || userId.isBlank() || ownId == userId) return false
        val self = joinedSelf(ownId) ?: return false
        val target = membersById[userId]?.takeIf { it.membership == DirectMembership.JOINED } ?: return false
        return when {
            ownRole == GroupRole.MEMBER || target.role != GroupRole.MEMBER || target.immutableCreator -> false
            self.powerLevel != null && target.powerLevel != null -> self.powerLevel > target.powerLevel
            else -> true
        }
    }
}

sealed interface GroupSettingsAction {
    data class Invite(val userId: String) : GroupSettingsAction {
        override fun toString() = "Invite(redacted)"
    }
    data class Remove(val userId: String) : GroupSettingsAction {
        override fun toString() = "Remove(redacted)"
    }
    data class Rename(val name: String) : GroupSettingsAction {
        override fun toString() = "Rename(redacted)"
    }
    data class SetOwnNickname(val name: String, val previousName: String) : GroupSettingsAction {
        override fun toString() = "SetOwnNickname(redacted)"
    }
    data class Highlight(val eventId: String, val enabled: Boolean) : GroupSettingsAction {
        override fun toString() = "Highlight(redacted)"
    }
    data class PublishAnnouncement(val text: String) : GroupSettingsAction {
        override fun toString() = "PublishAnnouncement(redacted)"
    }
    data object Leave : GroupSettingsAction
}

/** Room nicknames follow account length and reserved UID rules. Never use one as an identity. */
fun normalizeGroupNickname(raw: String): String? {
    if (!isValidNewNickname(raw) || raw.any { it.category == CharCategory.FORMAT }) return null
    return buildString {
        for (char in raw.trim()) {
            if (!char.isWhitespace()) append(char)
            else if (isNotEmpty() && last() != ' ') append(' ')
        }
    }.takeIf { it.isNotBlank() }
}

fun isValidGroupName(raw: String): Boolean {
    val name = raw.trim()
    if (name.isEmpty() || name.length > 160 || name.any {
            it.isISOControl() || it.category == CharCategory.LINE_SEPARATOR || it.category == CharCategory.PARAGRAPH_SEPARATOR ||
                it.category == CharCategory.FORMAT && it != '\u200c' && it != '\u200d'
        }) return false
    if (name.indices.any { i ->
            name[i].isHighSurrogate() && name.getOrNull(i + 1)?.isLowSurrogate() != true ||
                name[i].isLowSurrogate() && name.getOrNull(i - 1)?.isHighSurrogate() != true
        }) return false
    return name.indices.count { i ->
        !name[i].isLowSurrogate() || i == 0 || !name[i - 1].isHighSurrogate()
    } <= 80
}

/** Check the current selection again after a dialog. The SDK independently verifies live Matrix state. */
fun DirectChatUiState.canChangeGroup(
    roomId: String, ownId: String, roster: GroupRoster?, action: GroupSettingsAction,
): Boolean {
    if (roomId != selectedRoomId || ownId.isBlank() || roster == null || roster.roomId != roomId) return false
    val room = rooms.firstOrNull {
        it.id == roomId && it.group?.role == roster.ownRole && it.membership == DirectMembership.JOINED
    } ?: return false
    val self = roster.joinedSelf(ownId) ?: return false
    return when (action) {
        is GroupSettingsAction.Invite -> self.role != GroupRole.MEMBER && roster.canInvite && action.userId.isNotBlank() && action.userId != ownId &&
            roster.members.none { it.userId == action.userId } &&
            rooms.any { it.group == null && !it.isSelf && it.peerId == action.userId && it.membership == DirectMembership.JOINED }
        is GroupSettingsAction.Remove -> roster.canRemoveMember(action.userId, ownId)
        is GroupSettingsAction.Rename -> self.role != GroupRole.MEMBER && roster.canRename && isValidGroupName(action.name) && room.label != action.name.trim()
        is GroupSettingsAction.SetOwnNickname -> self.displayName == action.previousName &&
            normalizeGroupNickname(action.name)?.let { it != self.displayName } == true
        is GroupSettingsAction.Highlight -> roster.ownRole != GroupRole.MEMBER &&
            action.eventId.isNotBlank() && (action.eventId in roster.highlights) != action.enabled &&
            timeline.messages.any { it.eventId == action.eventId &&
                it.status in setOf(DirectMessageStatus.READ, DirectMessageStatus.SENT) }
        is GroupSettingsAction.PublishAnnouncement -> roster.ownRole == GroupRole.OWNER &&
            action.text.isNotBlank() && action.text.length <= 2_000
        GroupSettingsAction.Leave -> self.role != GroupRole.OWNER
    }
}

/** Missing SDK data cannot count as confirmation of a removal. */
fun GroupSettingsAction.isSynced(
    roomId: String, ownId: String, rooms: List<DirectRoom>, roster: GroupRoster?,
): Boolean {
    val room = rooms.firstOrNull { it.id == roomId && it.group != null && it.membership == DirectMembership.JOINED }
    val current = roster?.takeIf { room != null && it.roomId == roomId && it.joinedSelf(ownId) != null }
    return when (this) {
        is GroupSettingsAction.Rename -> room?.label == name.trim()
        is GroupSettingsAction.SetOwnNickname -> current?.joinedSelf(ownId)?.let {
            it.displayName == normalizeGroupNickname(name)
        } == true
        is GroupSettingsAction.Invite -> current != null && current.members.any {
            it.userId == userId && (it.membership == DirectMembership.JOINED || it.membership == DirectMembership.INVITED)
        }
        is GroupSettingsAction.Remove -> current != null && current.members.none { it.userId == userId }
        is GroupSettingsAction.Highlight -> current != null && (eventId in current.highlights) == enabled
        // An announcement is acknowledged by the encrypted timeline, never inferred from a roster.
        is GroupSettingsAction.PublishAnnouncement -> false
        GroupSettingsAction.Leave -> room == null
    }
}
