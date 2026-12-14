package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.room.RoomService
import de.connect2x.trixnity.client.store.TimelineEvent
import de.connect2x.trixnity.clientserverapi.model.room.GetEvents
import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.RoomId
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Page backwards through the joined timeline without moving the reader, requesting receipts
 * or exposing a search term. The SDK owns gap filling and stores each fetched event, so a hit
 * can use the same local-only locate operation as an offline result.
 */
internal suspend fun RoomService.readJoinedHistoryBatch(
    roomId: RoomId, after: String?, limit: Int, localThrough: Long? = null,
): List<Pair<String, TimelineEvent?>> {
    require(limit > 0)
    val result = ArrayList<Pair<String, TimelineEvent?>>(limit)
    val seen = mutableSetOf<EventId>()
    var anchor = if (after == null) getById(roomId).first()?.lastEventId ?: return emptyList()
        else EventId(after).also { seen.add(it) }
    var includeAnchor = after == null

    suspend fun cached(id: EventId): TimelineEvent {
        val item = checkNotNull(getTimelineEvent(roomId, id) {
            fetchTimeout = ZERO
            decryptionTimeout = ZERO
            allowReplaceContent = false
        }.first())
        check(item.event.roomId == roomId && item.event.id == id)
        return item
    }

    while (result.size < limit) {
        val count = limit - result.size + if (includeAnchor) 0 else 1
        val page = withTimeoutOrNull(10.seconds) {
            // A cursor must already exist in this room. Never fetch context for an arbitrary ID.
            val start = cached(anchor)
            if (localThrough != null && start.event.originTimestamp <= localThrough) return@withTimeoutOrNull listOf(start)
            getTimelineEvents(roomId, anchor, GetEvents.Direction.BACKWARDS) {
                fetchSize = RoomHistoryPageSize.toLong()
                fetchTimeout = 6.seconds
                decryptionTimeout = ZERO
                allowReplaceContent = false
                minSize = minOf(2, count).toLong()
                maxSize = count.toLong()
            }.map { it.first() }.toList()
        } ?: error("History page timed out")
        check(page.firstOrNull()?.event?.id == anchor && page.size <= count)
        check(page.all { it.event.roomId == roomId })
        if (localThrough != null && page.first().event.originTimestamp <= localThrough) break
        for (item in if (includeAnchor) page else page.drop(1)) {
            check(seen.add(item.event.id))
            if (localThrough != null && item.event.originTimestamp <= localThrough) return result
            result.add(item.event.id.full to item)
        }
        if (result.size == limit) break
        // A short read can be a gap at the edge of the local cache, not the start of history.
        // Re-read the edge after the SDK fetch. An unresolved gap must allow an explicit retry.
        val edge = cached(page.last().event.id)
        if (edge.previousEventId == null && edge.gap?.hasGapBefore != true) break
        check(includeAnchor || edge.event.id != anchor)
        anchor = edge.event.id
        includeAnchor = false
    }
    return result
}
