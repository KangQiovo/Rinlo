package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.store.RoomTimelineStore
import de.connect2x.trixnity.client.store.TimelineEvent
import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.events.ClientEvent.RoomEvent.StateEvent
import de.connect2x.trixnity.core.model.events.m.room.MemberEventContent
import de.connect2x.trixnity.core.model.events.m.room.Membership
import io.github.kangqiovo.rinlo.chat.DirectHistoryAction
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onStart

internal data class ArchivedRoomPage(
    val newestFirst: List<EventId> = emptyList(),
    val canLoadOlder: Boolean = false,
    val canLoadNewer: Boolean = false,
    val rejectedLocate: Long = 0L,
)

/** Keep overlapping stable keys for scrolling, bounded by the same cap as a joined room. */
internal fun ArchivedRoomPage.extend(page: ArchivedRoomPage, older: Boolean): ArchivedRoomPage {
    val combined = if (older) newestFirst + page.newestFirst else page.newestFirst + newestFirst
    if (combined.toSet().size != combined.size) return this
    val clipped = combined.size > RoomHistoryWindowSize
    return ArchivedRoomPage(
        newestFirst = if (older) combined.takeLast(RoomHistoryWindowSize) else combined.take(RoomHistoryWindowSize),
        canLoadOlder = if (older) page.canLoadOlder else clipped || canLoadOlder,
        canLoadNewer = if (older) clipped || canLoadNewer else page.canLoadNewer,
    )
}

internal fun StateEvent<*>.provesArchivedMembership(
    roomId: RoomId,
    userId: UserId,
    membership: Membership,
): Boolean = roomId == this.roomId && stateKey == userId.full && sender == userId &&
    unsigned?.redactedBecause == null && (content as? MemberEventContent)?.membership == membership

/** Walks only saved SDK links on the older side of the exact leave event. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun RoomTimelineStore.observeArchivedRoomPage(
    roomId: RoomId,
    viewer: UserId,
    peer: UserId,
    boundary: EventId,
    actions: Flow<DirectHistoryAction>,
    localThrough: Long? = null,
): Flow<ArchivedRoomPage> = get(boundary, roomId).distinctUntilChanged().flatMapLatest { anchor ->
    val leave = anchor?.event as? StateEvent<*>
    if (anchor == null || leave == null || leave.id != boundary ||
        !leave.provesArchivedMembership(roomId, peer, Membership.LEAVE)
    ) {
        actions.mapNotNull { (it as? DirectHistoryAction.Locate)?.let { rejected ->
            ArchivedRoomPage(rejectedLocate = rejected.requestId)
        } }.onStart { emit(ArchivedRoomPage()) }
    } else flow {
        suspend fun adjacent(current: TimelineEvent, older: Boolean): TimelineEvent? {
            if (current.event.roomId != roomId) return null
            val id = if (older) current.previousEventId.takeUnless { current.gap?.hasGapBefore == true }
                else current.nextEventId.takeUnless { current.gap?.hasGapAfter == true }
            if (id == null || id == boundary || id == current.event.id) return null
            val candidate = get(id, roomId).first() ?: return null
            if (candidate.event.roomId != roomId || candidate.event.id != id) return null
            if (localThrough != null && candidate.event.originTimestamp <= localThrough) return null
            val linked = if (older) candidate.nextEventId == current.event.id && candidate.gap?.hasGapAfter != true
                else candidate.previousEventId == current.event.id && candidate.gap?.hasGapBefore != true
            // A history segment cannot bridge a prior period when the viewer was no longer joined.
            val membership = candidate.event as? StateEvent<*>
            val viewerLostAccess = membership?.stateKey == viewer.full &&
                (membership.content as? MemberEventContent)?.membership != Membership.JOIN
            return candidate.takeIf { linked && !viewerLostAccess }
        }

        suspend fun page(edge: TimelineEvent, older: Boolean): ArchivedRoomPage {
            val items = ArrayList<EventId>(RoomHistoryPageSize)
            var current = edge
            var first: TimelineEvent? = null
            var last: TimelineEvent? = null
            while (items.size < RoomHistoryPageSize) {
                val next = adjacent(current, older) ?: break
                if (next.event.id in items || next.event.id == edge.event.id) break
                if (first == null) first = next
                last = next
                items.add(next.event.id)
                current = next
            }
            val oldest = if (older) last else first
            val newest = if (older) first else last
            return ArchivedRoomPage(
                if (older) items else items.asReversed(),
                canLoadOlder = oldest?.let { adjacent(it, older = true) } != null,
                canLoadNewer = newest?.let { adjacent(it, older = false) } != null,
            )
        }

        var current = page(anchor, older = true)
        emit(current)
        actions.collect { action ->
            val next = when (action) {
                is DirectHistoryAction.Locate -> {
                    // Never use a search hit as an alternate anchor across the leave boundary.
                    emit(current.copy(rejectedLocate = action.requestId))
                    return@collect
                }
                DirectHistoryAction.LATEST -> page(anchor, older = true)
                DirectHistoryAction.OLDER -> current.newestFirst.lastOrNull()?.takeIf { current.canLoadOlder }
                    ?.let { get(it, roomId).first() }?.let { page(it, older = true) }
                DirectHistoryAction.NEWER -> current.newestFirst.firstOrNull()?.takeIf { current.canLoadNewer }
                    ?.let { get(it, roomId).first() }?.let { page(it, older = false) }
            }
            if (next != null && next.newestFirst.isNotEmpty() && next != current) {
                current = if (action == DirectHistoryAction.LATEST) next
                    else current.extend(next, older = action == DirectHistoryAction.OLDER)
                emit(current)
            }
        }
    }
}
