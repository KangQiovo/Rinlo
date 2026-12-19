package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.notification.Notification
import de.connect2x.trixnity.client.notification.NotificationService
import de.connect2x.trixnity.core.ClientEventEmitter.Priority
import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.events.roomIdOrNull
import de.connect2x.trixnity.core.model.events.m.room.EncryptedMessageEventContent
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent
import io.github.kangqiovo.rinlo.chat.ContactInvitationDecision
import io.github.kangqiovo.rinlo.chat.DirectRoom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart

class MatrixWakeSnapshot internal constructor(
    val rooms: List<DirectRoom>,
    val counts: Map<String, Int>,
    val decisions: List<ContactInvitationDecision>,
    val retryPendingChats: Boolean = false,
    val retryPendingDecisions: Boolean = false,
    val chatsReady: Boolean = true,
    val unprojectedUnread: Set<String> = emptySet(),
    private val finish: (Boolean) -> Boolean = { it },
) {
    /** The SDK cursor can be committed earlier than the Android notification. */
    suspend fun finishPublication(published: Boolean) =
        kotlinx.coroutines.withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) { finish(published) }

    override fun toString() = "MatrixWakeSnapshot(redacted)"
}

/** A sync can have real counts for some rooms before the local notification index is available. */
data class ChatNoticeSnapshot(val counts: Map<String, Int>, val indexLoaded: Boolean) {
    override fun toString() = "ChatNoticeSnapshot(redacted)"
}

internal fun chatNoticeSnapshots(
    reported: Flow<ChatNoticeSnapshot?>,
    cached: Flow<Map<String, Int>?>,
): Flow<ChatNoticeSnapshot> = combine(reported, cached.onStart { emit(null) }) { server, sdk ->
    // Keep the early sync delta (including explicit zeros). A real empty index must still
    // reach the foreground after a provisional empty map, even if no counts changed.
    ChatNoticeSnapshot(server?.let { mergeChatUnreadCounts(it.counts, sdk.orEmpty()) }.orEmpty(),
        indexLoaded = server?.indexLoaded == true && sdk != null)
}.distinctUntilChanged()

/** The SDK notification index can settle after the cursor, even with no further
 * network events. Treat a local change only as a signal to recheck the account. */
internal fun noticeBatchSignals(commits: Flow<Unit>, index: Flow<Map<String, Int>>): Flow<Unit> =
    combine(commits, index.onStart { emit(emptyMap()) }.distinctUntilChanged()) { _, _ -> Unit }

/** Tracks count metadata on the current SDK sync without retaining events or fetching history. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class ChatUnreadCounts(
    client: MatrixClient, private val calls: MatrixCallSessions, cache: ChatUnreadCache,
) {
    private val history = ChatUnreadHistory(cache::read, cache::write)
    private val cachedCounts = client.observeSdkChatUnreadCounts()
    fun notificationBatches(commits: Flow<Unit>) = noticeBatchSignals(commits, cachedCounts)

    private val unsubscribe = client.api.sync.subscribe(Priority.AFTER_DEFAULT) { sync ->
        val rooms = sync.syncResponse.room ?: return@subscribe
        val joined = buildMap {
            rooms.join.orEmpty().forEach { (id, room) ->
                room.unreadNotifications?.notificationCount?.let { put(id.full, it) }
            }
        }
        val left = rooms.leave.orEmpty().keys.mapTo(mutableSetOf()) { it.full }
        if (joined.isNotEmpty() || left.isNotEmpty()) history.update(joined, left)
    }

    val snapshots: Flow<ChatNoticeSnapshot> = chatNoticeSnapshots(history.snapshots, cachedCounts)
        .combine(calls.decoded) { counts, _ -> counts }
        .combine(calls.limits) { counts, _ -> counts }
        .mapLatest { it.copy(counts = visibleNoticeCounts(it.counts, calls::visibleUnread)) }
        .distinctUntilChanged()
        .flowOn(Dispatchers.IO)

    suspend fun snapshot(): ChatNoticeSnapshot {
        val local = cachedCounts.first()
        val server = history.current()
        return server.copy(counts = visibleNoticeCounts(mergeChatUnreadCounts(server.counts, local), calls::visibleUnread))
    }

    fun close() {
        unsubscribe()
        history.close()
    }
}

internal fun Map<String, Int>.applyChatUnreadDelta(
    joined: Map<String, Long>,
    left: Set<String>,
): Map<String, Int> = buildMap {
    putAll(this@applyChatUnreadDelta)
    joined.forEach { (id, count) ->
        // A malformed negative must not become a proof that this room was read.
        if (count >= 0L) put(id, count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }
    left.forEach { remove(it) }
}

/** Only an explicit homeserver count can end a previous count-only notification. */
internal fun mergeChatUnreadCounts(reported: Map<String, Int>, sdk: Map<String, Int>): Map<String, Int> = buildMap {
    sdk.forEach { (id, count) -> if (count > 0) put(id, count) }
    reported.forEach { (id, count) -> if (count >= 0) put(id, count) }
}

/** Live and single-sync deliveries use exactly the same server evidence. Local filtering of
 * calls, recalls or hidden history may drop a badge but must never create a read boundary. */
internal suspend fun visibleNoticeCounts(
    merged: Map<String, Int>,
    visibleUnread: suspend (Map<String, Int>) -> Map<String, Int>,
): Map<String, Int> {
    val visible = visibleUnread(merged.filterValues { it > 0 })
    return buildMap {
        visible.forEach { (id, count) -> if (count > 0) put(id, count) }
        merged.forEach { (id, count) -> if (count == 0) put(id, 0) }
    }
}

internal enum class UnreadEvent { MESSAGE, CALL, RECALLED, OTHER, ROOM_START }
internal data class UnreadTail(val previous: EventId?, val kind: UnreadEvent, val timestamp: Long = 0L)

/** A server may already have removed a recalled message from its aggregate. Only discount
 * a residual count if we can reach a known read boundary without crossing a missing link.
 * Unknown ciphertext stays counted. This is a local display correction, never a receipt. */
internal suspend fun visibleChatCount(
    count: Int, latest: EventId?, zeroThrough: EventId?, readMarker: suspend () -> EventId?,
    localThrough: Long? = null,
    load: suspend (EventId) -> UnreadTail?,
): Int {
    var cursor = latest
    var marker: EventId? = if (localThrough == null) null else readMarker()
    var remaining = count
    var calls = 0
    var recalled = 0
    val seen = mutableSetOf<EventId>()
    while (remaining > 0 && cursor != null && seen.size < 256 && seen.add(cursor)) {
        if (cursor == zeroThrough || cursor == marker) {
            return count - calls - if (localThrough == null) minOf(remaining, recalled) else remaining
        }
        val row = load(cursor) ?: break
        if (localThrough != null && row.timestamp <= localThrough) return count - calls - remaining
        when (row.kind) {
            UnreadEvent.CALL -> {
                remaining--
                calls++
            }
            UnreadEvent.MESSAGE -> remaining--
            UnreadEvent.RECALLED -> {
                if (recalled == 0 && localThrough == null) marker = readMarker()
                recalled++
                if (marker == cursor) return count - calls - minOf(remaining, recalled)
            }
            UnreadEvent.ROOM_START -> return count - calls - if (localThrough == null) minOf(remaining, recalled) else remaining
            UnreadEvent.OTHER -> Unit
        }
        cursor = row.previous
    }
    // With a local cut the aggregate includes rows this device intentionally hid. Don't
    // surface them as phantom unread items if the cached tail ends at an offline gap.
    return count - calls - if (localThrough == null || seen.size == 256) 0 else remaining
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun MatrixClient.observeSdkChatUnreadCounts(): Flow<Map<String, Int>> =
    di.get<NotificationService>().getAll().flatMapLatest { notifications ->
        if (notifications.isEmpty()) flowOf(emptyMap())
        else combine(notifications) { entries ->
            entries.asSequence().mapNotNull { item ->
                val notification = item as? Notification.Message ?: return@mapNotNull null
                val event = notification.timelineEvent.event
                if (!notification.dismissed && event.sender != userId && event.messageRedaction() == null &&
                    (event.content is RoomMessageEventContent || event.content is EncryptedMessageEventContent)
                ) {
                    event.roomIdOrNull?.full
                } else null
            }.groupingBy { it }.eachCount()
        }
    }.distinctUntilChanged()
