package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.events.ClientEvent.RoomEvent.StateEvent
import de.connect2x.trixnity.core.model.events.m.room.MemberEventContent
import de.connect2x.trixnity.core.model.events.m.room.Membership
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

internal class WakeRoomProjection(
    val rooms: List<DirectRoom>, val counts: Map<String, Int>, val retryPendingChats: Boolean,
)

/** A JOIN can arrive before the SDK's lazy member index, with or without a first chat.
 * Never promote a room here. Only a fresh SDK projection can authorize a notification. */
internal suspend fun wakeRoomProjection(
    owner: UserId,
    readRooms: suspend () -> List<DirectRoom>,
    readCounts: suspend () -> Map<String, Int>,
    timeoutMillis: Long = 2_500L,
    checkContactDecisions: Boolean = false,
    refresh: suspend (DirectRoom) -> Boolean,
): WakeRoomProjection {
    fun DirectRoom.needsProof(counts: Map<String, Int>) =
        membership == DirectMembership.WAITING && group == null && !muted && !isSelf &&
            (checkContactDecisions || counts.getOrDefault(id, 0) > 0) && RoomId.isValid(id) && UserId.isValid(peerId) &&
            peerId != owner.full && UserId(peerId).domain == owner.domain

    val counts = readCounts()
    val rooms = readRooms()
    // Prioritize chats so extra pending invitations cannot delay already unread messages.
    val pending = rooms.filter { it.needsProof(counts) }.sortedByDescending { counts.getOrDefault(it.id, 0) > 0 }
    if (pending.isEmpty()) return WakeRoomProjection(rooms, counts, false)
    // A joint deadline keeps one slow room from consuming the full wake budget.
    val expected = pending.associate { it.id to it.peerId }
    val unresolved = expected.keys.toMutableSet()
    withTimeoutOrNull(timeoutMillis) {
        for (room in pending) {
            try {
                if (!refresh(room)) unresolved.remove(room.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The worker can retry this specific wake. Other notifications still publish.
            }
        }
    }
    val latest = readRooms().filter { room ->
        room.id !in expected || room.group == null && !room.isSelf && room.peerId == expected[room.id]
    }
    val unread = readCounts()
    val retry = latest.any { it.id in unresolved && it.needsProof(unread) }
    return WakeRoomProjection(latest, unread, retry)
}

internal fun isPendingWakeInvite(owner: UserId, id: RoomId, peer: UserId, event: StateEvent<*>): Boolean {
    val content = event.content as? MemberEventContent ?: return false
    return event.roomId == id && event.sender == owner && event.stateKey == peer.full &&
        peer != owner && peer.domain == owner.domain && content.membership == Membership.INVITE &&
        content.isDirect == true && event.unsigned?.redactedBecause == null
}

/** /members may omit the predecessor. Use the exact original JOIN, including its unsigned data. */
internal suspend fun resolveWakeJoin(
    invite: StateEvent<*>, member: StateEvent<*>, load: suspend () -> StateEvent<*>?,
): StateEvent<*>? {
    val full = if (member.unsigned?.replacesState == null) load() ?: return null else member
    return full.takeIf {
        it.id == member.id && it.roomId == member.roomId && it.roomId == invite.roomId &&
            it.sender == member.sender && it.stateKey == member.stateKey && it.stateKey == it.sender.full &&
            it.stateKey == invite.stateKey && it.originTimestamp == member.originTimestamp &&
            it.originTimestamp >= invite.originTimestamp && it.unsigned?.redactedBecause == null &&
            it.unsigned?.replacesState == invite.id && (it.content as? MemberEventContent)?.membership == Membership.JOIN &&
            (it.unsigned?.previousContent as? MemberEventContent)?.membership?.let { old -> old == Membership.INVITE } != false
    }
}
