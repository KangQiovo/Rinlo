package io.github.kangqiovo.rinlo.session

import androidx.room3.useReaderConnection
import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.store.StoreTransactionManager
import de.connect2x.trixnity.client.store.TimelineEvent
import de.connect2x.trixnity.client.store.repository.TimelineEventKey
import de.connect2x.trixnity.client.store.repository.TimelineEventRepository
import de.connect2x.trixnity.client.store.repository.room.TrixnityRoomDatabase
import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.RoomId
import io.github.kangqiovo.rinlo.chat.ChatHistorySearchPage
import io.github.kangqiovo.rinlo.chat.DirectMessage
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

// This uses only the primary key of the locked Trixnity 5.10.1 Room schema. Traversing
// previousEventId would miss detached cached events. The search terms never reach SQL.
private const val ReadCachedTimelineKeys = """
    SELECT eventId FROM TimelineEvent
    WHERE roomId = ? AND eventId > ?
    ORDER BY eventId
    LIMIT ?
"""

internal class LocalChatHistory(private val sdk: MatrixClient) {
    /** The scanner requests one extra key only to detect continuation. Do not decode its
     * body inside this transaction: it is the first row of the next batch. */
    suspend fun loadBatch(roomId: RoomId, after: String?, limit: Int): List<Pair<String, TimelineEvent?>> {
        require(limit > 1)
        val database = sdk.di.get<TrixnityRoomDatabase>()
        val eventIds = database.useReaderConnection { connection ->
            connection.usePrepared(ReadCachedTimelineKeys) { statement ->
                statement.bindText(1, roomId.full)
                statement.bindText(2, after.orEmpty())
                statement.bindLong(3, limit.toLong())
                buildList { while (statement.step()) add(statement.getText(0)) }
            }
        }
        val events = sdk.di.get<TimelineEventRepository>()
        return sdk.di.get<StoreTransactionManager>().readTransaction {
            eventIds.mapIndexed { index, id ->
                id to if (index == limit - 1) null else events.get(TimelineEventKey(EventId(id), roomId))
            }
        }
    }
}

internal const val LocalChatHistoryResultLimit = 24
private const val LocalChatHistoryBatchSize = 48
internal const val LocalChatHistoryWorkLimit = 384

/** A result page and an event-work limit are independent. Continued scans start at the last key examined. */
internal fun <T : Any> scanLocalChatHistory(
    after: String?,
    readBatch: suspend (after: String?, limit: Int) -> List<Pair<String, T?>>,
    matchEvent: suspend (T) -> DirectMessage?,
): Flow<ChatHistorySearchPage> = flow {
    val matches = mutableListOf<DirectMessage>()
    var cursor = after
    var examined = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        // A dense query can fill a page on the first read. Keep sparse scans batched
        // even when they only need one more match.
        val count = if (examined == 0) LocalChatHistoryResultLimit
            else minOf(LocalChatHistoryBatchSize, LocalChatHistoryWorkLimit - examined)
        val batch = readBatch(cursor, count + 1)
        for ((id, event) in batch.take(count)) {
            currentCoroutineContext().ensureActive()
            cursor = id
            examined++
            event?.let { matchEvent(it) }?.let(matches::add)
            if (examined == LocalChatHistoryWorkLimit || matches.size == LocalChatHistoryResultLimit) break
        }
        val more = batch.lastOrNull()?.first?.let { it != cursor } == true
        val complete = !more || examined == LocalChatHistoryWorkLimit || matches.size == LocalChatHistoryResultLimit
        emit(ChatHistorySearchPage(
            matches = matches.toList(), nextCursor = cursor.takeIf { complete && more }, examined = examined, complete = complete,
        ))
        if (complete) return@flow
    }
}
