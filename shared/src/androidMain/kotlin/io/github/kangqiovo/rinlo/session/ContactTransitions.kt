package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.events.ClientEvent.RoomEvent.StateEvent
import de.connect2x.trixnity.core.model.events.ClientEvent.StateBaseEvent
import de.connect2x.trixnity.core.model.events.m.room.AvatarEventContent
import de.connect2x.trixnity.core.model.events.m.room.MemberEventContent
import de.connect2x.trixnity.core.model.events.m.room.Membership
import de.connect2x.trixnity.core.model.events.m.room.NameEventContent
import de.connect2x.trixnity.core.model.events.m.room.PowerLevelsEventContent
import de.connect2x.trixnity.core.model.events.m.room.TopicEventContent
import io.github.kangqiovo.rinlo.chat.ContactUpdate
import io.github.kangqiovo.rinlo.chat.ContactUpdateKind

/** Only called for a policy-checked, joined, local room. A member's profile edit is also a JOIN. */
internal class ContactTransitions(
    private val owner: UserId,
    private val room: RoomId,
    private val peer: UserId?,
    private var groupName: String?,
) {
    private fun UserId.local() = domain == owner.domain && UserId.isValid(full)

    suspend fun changes(
        event: StateEvent<*>,
        previous: StateBaseEvent<*>?,
        peerJoined: Boolean,
        name: suspend (UserId) -> String?,
    ): List<ContactUpdate> {
        val sender = event.sender
        val replacement = event.unsigned?.replacesState
        if (!sender.local() || event.roomId != room || event.originTimestamp <= 0 ||
            event.unsigned?.redactedBecause != null || replacement == event.id ||
            (peer == null) == (groupName == null)
        ) return emptyList()
        if (previous != null && (previous.roomId != room || previous.stateKey != event.stateKey ||
                previous.unsigned?.redactedBecause != null || previous.id == event.id ||
                replacement != null && replacement != previous.id ||
                (previous.originTimestamp ?: 0L) > event.originTimestamp ||
                previous.content::class != event.content::class)
        ) return emptyList()
        val prior = event.unsigned?.previousContent
        if (prior != null && prior::class != event.content::class) return emptyList()
        val before = previous?.content ?: prior
        val results = mutableListOf<ContactUpdate>()
        suspend fun add(kind: ContactUpdateKind, member: UserId = sender) {
            if (!member.local()) return
            val actorLabel = name(sender).safeLabel(sender)
            val memberLabel = if (sender == member) actorLabel else name(member).safeLabel(member)
            // A single power-level event may affect several users or several independent controls.
            val key = if (event.content is PowerLevelsEventContent)
                "${event.id.full}|${kind.name}|${member.full}" else event.id.full
            results += ContactUpdate(key, kind, room.full, groupName, sender.full, actorLabel,
                member.full, memberLabel, event.originTimestamp, unread = sender != owner)
        }

        val current = event.content
        if (current is MemberEventContent) {
            if (!UserId.isValid(event.stateKey)) return emptyList()
            val target = UserId(event.stateKey)
            val old = (before as? MemberEventContent)?.membership
            if (!target.local() || (prior as? MemberEventContent)?.membership?.let { it != old } == true) {
                return emptyList()
            }
            if (peer != null) {
                if (!peer.local() || peer == owner || target != owner && target != peer ||
                    sender != owner && sender != peer
                ) return emptyList()
                if (old == Membership.INVITE && sender == peer && target == peer &&
                    previous?.sender == owner && previous.id == replacement && replacement != null &&
                    (previous.content as? MemberEventContent)?.isDirect == true
                ) {
                    when (current.membership) {
                        Membership.JOIN -> add(ContactUpdateKind.FRIEND_ACCEPTED, peer)
                        Membership.LEAVE -> add(ContactUpdateKind.FRIEND_DECLINED, peer)
                        else -> Unit
                    }
                } else if (old == Membership.JOIN && current.membership == Membership.LEAVE &&
                    target == sender && (target == peer || peerJoined)
                ) add(ContactUpdateKind.FRIEND_REMOVED, peer)
            } else {
                when {
                    old == Membership.JOIN && current.membership == Membership.LEAVE && sender == target ->
                        add(ContactUpdateKind.GROUP_LEFT, target)
                    old == Membership.JOIN && sender != target &&
                        (current.membership == Membership.LEAVE || current.membership == Membership.BAN) ->
                        add(ContactUpdateKind.GROUP_REMOVED, target)
                    old == Membership.INVITE && current.membership == Membership.JOIN && sender == target ->
                        add(ContactUpdateKind.GROUP_JOINED, target)
                    current.membership == Membership.INVITE && sender != target &&
                        old != Membership.INVITE && old != Membership.JOIN ->
                        add(ContactUpdateKind.GROUP_INVITED, target)
                }
            }
        } else if (peer == null && event.stateKey.isEmpty()) {
            when (current) {
                is PowerLevelsEventContent -> {
                    val old = before as? PowerLevelsEventContent ?: return emptyList()
                    if (old.groupMembersMuted() != current.groupMembersMuted()) {
                        add(if (current.groupMembersMuted()) ContactUpdateKind.GROUP_MUTED
                            else ContactUpdateKind.GROUP_UNMUTED)
                    }
                    for (member in old.users.orEmpty().keys + current.users.orEmpty().keys) {
                        val was = old.users?.get(member) ?: old.usersDefault
                        val now = current.users?.get(member) ?: current.usersDefault
                        if ((was >= 50) != (now >= 50)) {
                            add(if (now >= 50) ContactUpdateKind.GROUP_ADMIN_GRANTED
                                else ContactUpdateKind.GROUP_ADMIN_REVOKED, member)
                        }
                        if ((was < 0) != (now < 0)) {
                            add(if (now < 0) ContactUpdateKind.GROUP_MEMBER_MUTED
                                else ContactUpdateKind.GROUP_MEMBER_UNMUTED, member)
                        }
                    }
                }
                is NameEventContent -> {
                    val updatedName = current.name?.trim()?.takeIf { it.isNotBlank() && it.none(Char::isISOControl) }
                    if (updatedName != null && updatedName != groupName) {
                        groupName = updatedName.take(100)
                        add(ContactUpdateKind.GROUP_RENAMED)
                    }
                }
                is AvatarEventContent -> if ((before as? AvatarEventContent)?.url != current.url) {
                    add(ContactUpdateKind.GROUP_AVATAR_CHANGED)
                }
                is TopicEventContent -> if (current != before) add(ContactUpdateKind.GROUP_TOPIC_CHANGED)
            }
        }
        return results
    }

    private fun String?.safeLabel(id: UserId) = this?.trim()?.takeIf {
        it.isNotEmpty() && !UserId.isValid(it) && it.none(Char::isISOControl)
    }?.take(80) ?: id.localpart
}
