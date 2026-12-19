package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.store.RoomTimelineStore
import de.connect2x.trixnity.client.store.TimelineEvent
import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.events.ClientEvent.RoomEvent.StateEvent
import de.connect2x.trixnity.core.model.events.m.room.MemberEventContent
import de.connect2x.trixnity.core.model.events.m.room.Membership
import io.github.kangqiovo.rinlo.chat.ChatHistorySearchPage
import io.github.kangqiovo.rinlo.chat.DirectHistoryAction
import io.github.kangqiovo.rinlo.chat.DirectMessage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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

/** The viewer and search share the same local-only proof. No gap fills or event fetches. */
internal class ArchivedRoomLinks(
    private val roomId: RoomId,
    private val viewer: UserId,
    private val peer: UserId,
    private val boundary: EventId,
    private val localThrough: Long?,
    private val read: suspend (EventId) -> TimelineEvent?,
) {
    fun validAnchor(anchor: TimelineEvent): Boolean {
        val leave = anchor.event as? StateEvent<*> ?: return false
        return leave.id == boundary && leave.provesArchivedMembership(roomId, peer, Membership.LEAVE)
    }

    suspend fun adjacent(
        current: TimelineEvent, older: Boolean, onBrokenLink: () -> Unit = {},
    ): TimelineEvent? {
        fun broken(): TimelineEvent? {
            onBrokenLink()
            return null
        }
        if (current.event.roomId != roomId) return broken()
        val gap = if (older) current.gap?.hasGapBefore else current.gap?.hasGapAfter
        if (gap == true) return broken()
        val id = (if (older) current.previousEventId else current.nextEventId) ?: return null
        if (id == boundary) return if (older) broken() else null
        if (id == current.event.id) return broken()
        val candidate = read(id) ?: return broken()
        if (candidate.event.roomId != roomId || candidate.event.id != id) return broken()
        if (localThrough != null && candidate.event.originTimestamp <= localThrough) return null
        val linked = if (older) candidate.nextEventId == current.event.id && candidate.gap?.hasGapAfter != true
            else candidate.previousEventId == current.event.id && candidate.gap?.hasGapBefore != true
        // A history segment cannot bridge a prior period when the viewer was no longer joined.
        val membership = candidate.event as? StateEvent<*>
        val viewerLostAccess = membership?.stateKey == viewer.full &&
            (membership.content as? MemberEventContent)?.membership != Membership.JOIN
        if (!linked) return broken()
        return candidate.takeUnless { viewerLostAccess }
    }

    /**
     * A single collection owns the proof from the peer's leave. No continuation is accepted
     * from another visit. A bidirectional chain cannot revisit a node without changing a
     * verified backlink. The caller invalidates this walk on timeline or authority changes.
     */
    fun search(
        anchor: TimelineEvent?,
        after: String?,
        stillValid: () -> Boolean = { true },
        match: suspend (TimelineEvent) -> DirectMessage?,
    ): Flow<ChatHistorySearchPage> = flow {
        val invalid = ChatHistorySearchPage(emptyList(), complete = true, partial = true)
        if (after != null || anchor == null || !validAnchor(anchor)) {
            emit(invalid)
            return@flow
        }
        var current: TimelineEvent = anchor
        while (stillValid()) {
            currentCoroutineContext().ensureActive()
            // The downstream collector may have suspended between batches. Re-read the
            // saved seam before continuing, without walking the entire prefix again.
            if (current.event.id != boundary) {
                val edge = read(current.event.id) ?: break
                if (edge.event != current.event || edge.previousEventId != current.previousEventId ||
                    edge.nextEventId != current.nextEventId || edge.gap != current.gap) break
                current = edge
            }
            var examined = 0
            var broken = false
            val matches = mutableListOf<DirectMessage>()
            while (examined < LocalChatHistoryWorkLimit && matches.size < LocalChatHistoryResultLimit) {
                currentCoroutineContext().ensureActive()
                if (!stillValid()) break
                val next = adjacent(current, older = true) { broken = true }
                if (!stillValid()) break
                if (next == null) {
                    emit(ChatHistorySearchPage(matches, examined = examined, complete = true, partial = broken))
                    return@flow
                }
                current = next
                examined++
                match(next)?.let(matches::add)
            }
            if (!stillValid()) break
            emit(ChatHistorySearchPage(matches, examined = examined, committedBatch = true))
        }
        emit(invalid)
    }
}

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
    val links = ArchivedRoomLinks(roomId, viewer, peer, boundary, localThrough) { get(it, roomId).first() }
    if (anchor == null || !links.validAnchor(anchor)) {
        actions.mapNotNull { (it as? DirectHistoryAction.Locate)?.let { rejected ->
            ArchivedRoomPage(rejectedLocate = rejected.requestId)
        } }.onStart { emit(ArchivedRoomPage()) }
    } else flow {
        suspend fun page(edge: TimelineEvent, older: Boolean): ArchivedRoomPage {
            val items = ArrayList<EventId>(RoomHistoryPageSize)
            var current = edge
            var first: TimelineEvent? = null
            var last: TimelineEvent? = null
            while (items.size < RoomHistoryPageSize) {
                val next = links.adjacent(current, older) ?: break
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
                canLoadOlder = oldest?.let { links.adjacent(it, older = true) } != null,
                canLoadNewer = newest?.let { links.adjacent(it, older = false) } != null,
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
            val extended = next?.takeIf { it.newestFirst.isNotEmpty() }?.let {
                if (action == DirectHistoryAction.LATEST) it else current.extend(it, older = action == DirectHistoryAction.OLDER)
            }
            if (extended != null && extended != current) {
                current = extended
                emit(current)
            } else if (action == DirectHistoryAction.OLDER && current.canLoadOlder) {
                // The saved edge may have disappeared since the last page was projected.
                current = current.copy(canLoadOlder = false)
                emit(current)
            }
        }
    }
}
