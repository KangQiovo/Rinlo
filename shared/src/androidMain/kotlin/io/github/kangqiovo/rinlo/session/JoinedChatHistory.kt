package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.room.RoomService
import de.connect2x.trixnity.client.store.TimelineEvent
import de.connect2x.trixnity.clientserverapi.model.room.GetEvents
import de.connect2x.trixnity.core.MatrixServerException
import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.RoomId
import io.github.kangqiovo.rinlo.chat.ChatHistorySearchPage
import io.github.kangqiovo.rinlo.chat.DirectMessage
import java.io.IOException
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.withTimeoutOrNull

/** A later gap can fail after the SDK already delivered part of a search page. Publish
 * that prefix as a resumable page. A stalled continuation must still surface the failure. */
internal fun RoomService.scanJoinedChatHistory(
    roomId: RoomId, after: String?, localThrough: () -> Long?,
    matchEvent: suspend (TimelineEvent) -> DirectMessage?,
): Flow<ChatHistorySearchPage> = flow {
    var interruptedAt: String? = null
    scanLocalChatHistory(after, { cursor, limit ->
        val rows = ArrayList<Pair<String, TimelineEvent?>>(limit)
        try {
            // A batch can span multiple SDK fetches. Bound this batch (including the
            // initial and edge lookups), never the lifetime of a progressing search.
            withTimeoutOrNull(12.seconds) {
                readJoinedHistoryInto(roomId, cursor, limit, localThrough(), null, null, rows)
            } ?: throw IOException("History search batch timed out")
        } catch (failure: Exception) {
            val recoverable = when (failure) {
                is MatrixServerException -> failure.statusCode.value == 408 || failure.statusCode.value in 500..599
                else -> failure is IOException
            }
            if (!recoverable) throw failure
            // The previous batch may already have contributed matches, even if this
            // batch failed at its first row. Never return the page's original cursor.
            if (rows.size < limit) {
                interruptedAt = (rows.lastOrNull()?.first ?: cursor)?.takeIf { it != after } ?: throw failure
            }
        }
        rows
    }, matchEvent).collect { page ->
        // A dense batch can fill the result page before all validated rows were
        // examined. In that case the scanner's earlier cursor must take precedence.
        emit(if (page.complete && page.nextCursor == null && interruptedAt != null)
            page.copy(nextCursor = interruptedAt) else page)
    }
}

/**
 * Page backwards through the joined timeline without moving the reader, requesting receipts
 * or exposing a search term. The SDK owns gap filling and stores each fetched event, so a hit
 * can use the same local-only locate operation as an offline result.
 */
internal suspend fun RoomService.readJoinedHistoryBatch(
    roomId: RoomId, after: String?, limit: Int, localThrough: Long? = null,
    stopAt: EventId? = null,
    onProgress: ((EventId) -> Unit)? = null,
): List<Pair<String, TimelineEvent?>> {
    require(limit > 0)
    val result = ArrayList<Pair<String, TimelineEvent?>>(limit)
    readJoinedHistoryInto(roomId, after, limit, localThrough, stopAt, onProgress, result)
    return result
}

private suspend fun RoomService.readJoinedHistoryInto(
    roomId: RoomId, after: String?, limit: Int, localThrough: Long?,
    stopAt: EventId?, onProgress: ((EventId) -> Unit)?,
    result: MutableList<Pair<String, TimelineEvent?>>,
) {
    val seen = mutableSetOf<EventId>()
    var anchor = if (after == null) getById(roomId).first()?.lastEventId ?: return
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
        var reachedBoundary = false
        val edgeId = withTimeoutOrNull(10.seconds) {
            // A cursor must already exist in this room. Never fetch context for an arbitrary ID.
            val start = cached(anchor)
            if (localThrough != null && start.event.originTimestamp <= localThrough) {
                reachedBoundary = true
                return@withTimeoutOrNull anchor
            }
            var edge: EventId? = null
            getTimelineEvents(roomId, anchor, GetEvents.Direction.BACKWARDS) {
                fetchSize = RoomHistoryPageSize.toLong()
                fetchTimeout = 6.seconds
                decryptionTimeout = ZERO
                allowReplaceContent = false
                minSize = minOf(2, count).toLong()
                maxSize = count.toLong()
            }.takeWhile { entry ->
                // A further gap behind an already reached quote must not delay or reject it.
                val item = entry.first()
                check(item.event.roomId == roomId)
                if (edge == null) check(item.event.id == anchor)
                if (localThrough != null && item.event.originTimestamp <= localThrough) {
                    reachedBoundary = true
                    edge = item.event.id
                    return@takeWhile false
                }
                if (edge != null || includeAnchor) {
                    check(result.size < limit && seen.add(item.event.id))
                    result.add(item.event.id.full to item)
                    // A later gap may time out before collection finishes. Only checkpoint a
                    // validated prefix of this room, never the cursor or a cleared row.
                    onProgress?.invoke(item.event.id)
                }
                edge = item.event.id
                item.event.id != stopAt
            }.collect()
            checkNotNull(edge)
        } ?: throw IOException("History page timed out")
        if (reachedBoundary || result.size == limit || edgeId == stopAt) break
        // A short read can be a gap at the edge of the local cache, not the start of history.
        // Re-read the edge after the SDK fetch. An unresolved gap must allow an explicit retry.
        val edge = cached(edgeId)
        if (edge.previousEventId == null && edge.gap?.hasGapBefore != true) break
        if (!includeAnchor && edge.event.id == anchor) {
            if (edge.gap?.hasGapBefore == true) throw IOException("History gap unresolved")
            error("History cursor did not advance")
        }
        anchor = edge.event.id
        includeAnchor = false
    }
}
