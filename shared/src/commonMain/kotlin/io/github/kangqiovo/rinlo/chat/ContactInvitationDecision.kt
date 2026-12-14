package io.github.kangqiovo.rinlo.chat

/** A recipient's verified decision on our outbound encrypted contact invitation. */
data class ContactInvitationDecision(val eventId: String, val accepted: Boolean, val recipientNickname: String?) {
    override fun toString(): String = "ContactInvitationDecision(redacted)"
}

/** A pending profile belongs to one peer, room and direction, never a joined chat or group. */
val DirectRoom.isPendingDirectInvitation: Boolean
    get() = !isSelf && group == null &&
        (membership == DirectMembership.INVITED || membership == DirectMembership.WAITING)

fun DirectRoom.samePendingInvitation(other: DirectRoom): Boolean =
    isPendingDirectInvitation && other.isPendingDirectInvitation &&
        id == other.id && peerId == other.peerId && membership == other.membership
