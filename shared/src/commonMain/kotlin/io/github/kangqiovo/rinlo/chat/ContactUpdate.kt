package io.github.kangqiovo.rinlo.chat

enum class ContactUpdateKind {
    FRIEND_REMOVED, FRIEND_ACCEPTED, FRIEND_DECLINED,
    GROUP_LEFT, GROUP_REMOVED, GROUP_JOINED, GROUP_INVITED,
    GROUP_ADMIN_GRANTED, GROUP_ADMIN_REVOKED, GROUP_MEMBER_MUTED, GROUP_MEMBER_UNMUTED,
    GROUP_MUTED, GROUP_UNMUTED, GROUP_RENAMED, GROUP_AVATAR_CHANGED, GROUP_TOPIC_CHANGED,
    APP_ADMIN_GRANTED, APP_ADMIN_REVOKED,
}

/** Actor is the event sender. Member is the other friend in a DM or the affected member in a group. */
data class ContactUpdate(
    val id: String,
    val kind: ContactUpdateKind,
    val roomId: String,
    val groupName: String?,
    val actorId: String,
    val actorName: String,
    val memberId: String,
    val memberName: String,
    val timestamp: Long,
    val unread: Boolean,
    /** The room can vanish from the SDK before a removal reaches the system tray. */
    val silent: Boolean = false,
) {
    override fun toString() = "ContactUpdate(redacted)"
}
