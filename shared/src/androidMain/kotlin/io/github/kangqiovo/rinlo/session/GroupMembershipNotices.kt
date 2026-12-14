package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.events.ClientEvent.RoomEvent.StateEvent
import de.connect2x.trixnity.core.model.events.m.room.MemberEventContent
import de.connect2x.trixnity.core.model.events.m.room.Membership
import io.github.kangqiovo.rinlo.chat.ContactUpdate
import io.github.kangqiovo.rinlo.chat.ContactUpdateKind
import io.github.kangqiovo.rinlo.chat.DirectMessage
import io.github.kangqiovo.rinlo.chat.DirectMessageStatus
import io.github.kangqiovo.rinlo.chat.GroupMembershipChange
import io.github.kangqiovo.rinlo.chat.GroupMembershipNotice

/** Only project a visible event in the joined group window. Never synthesize history from the inbox. */
internal suspend fun groupMembershipLine(
    owner: UserId,
    room: RoomId,
    event: StateEvent<*>,
    previous: StateEvent<*>?,
    recorded: ContactUpdate?,
): DirectMessage? {
    val current = event.content as? MemberEventContent ?: return null
    val prior = event.unsigned?.previousContent
    if (event.roomId != room || event.originTimestamp <= 0 || event.unsigned?.redactedBecause != null ||
        event.unsigned?.replacesState == event.id || !UserId.isValid(event.stateKey) ||
        !UserId.isValid(event.sender.full) || event.sender.domain != owner.domain ||
        UserId(event.stateKey).domain != owner.domain
    ) return null
    val proof = recorded?.takeIf {
        it.id == event.id.full && it.roomId == room.full && it.timestamp == event.originTimestamp &&
            it.actorId == event.sender.full && it.memberId == event.stateKey
    }
    // A gap may hide prev_content. Only an exact, already validated pre-sync change can fill it.
    // Never infer a new join from JOIN alone (profile changes have the same membership).
    val update = if (previous == null && prior == null) proof else {
        ContactTransitions(owner, room, null, "").changes(event, previous, false) { user ->
            if (user.full != event.stateKey) null else {
                current.takeIf { it.membership == Membership.JOIN }?.displayName
                    ?: ((previous?.content ?: prior) as? MemberEventContent)?.displayName ?: proof?.memberName
            }
        }.singleOrNull()
    } ?: return null
    val selfChange = event.sender.full == event.stateKey
    val kind = when (update.kind) {
        ContactUpdateKind.GROUP_JOINED if selfChange && current.membership == Membership.JOIN -> GroupMembershipChange.JOINED
        ContactUpdateKind.GROUP_LEFT if selfChange && current.membership == Membership.LEAVE -> GroupMembershipChange.LEFT
        ContactUpdateKind.GROUP_REMOVED if !selfChange &&
            (current.membership == Membership.LEAVE || current.membership == Membership.BAN) -> GroupMembershipChange.REMOVED
        else -> return null
    }
    return DirectMessage(
        id = "membership:" + event.id.full, own = false, text = "", timestamp = event.originTimestamp,
        status = DirectMessageStatus.SENT,
        groupChange = GroupMembershipNotice(kind, update.memberId, update.memberName, update.memberId == owner.full),
    )
}
