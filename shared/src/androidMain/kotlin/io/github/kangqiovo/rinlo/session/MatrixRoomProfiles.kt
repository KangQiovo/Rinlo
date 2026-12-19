package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.store.TimelineEvent
import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.events.m.call.CallEventContent
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectMessage
import io.github.kangqiovo.rinlo.chat.DirectRoom
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

internal class MatrixRoomProfile(val room: DirectRoom?, val eventId: EventId?) {
    fun sharesPreview(other: MatrixRoomProfile): Boolean {
        val before = room ?: return false
        val after = other.room ?: return false
        return before.membership == DirectMembership.JOINED && after.membership == DirectMembership.JOINED &&
            before.id == after.id && before.peerId == after.peerId && before.isSelf == after.isSelf &&
            (before.group == null) == (after.group == null) && eventId == other.eventId
    }
}

// A missing preview after a lookup has completed is different from its startup placeholder.
private class LoadedPreview(val message: DirectMessage?)

/** Keep the live preview subscription through profile edits, never through a change of audience. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<MatrixRoomProfile>.withRoomPreview(
    observe: (DirectRoom, EventId?) -> Flow<DirectMessage?>,
): Flow<DirectRoom?> = flow {
    // Only this collector owns the active profile. A new room, membership or event gets
    // a fresh stream, so a delayed edit cannot restore a previous peer's preview.
    var current: MutableStateFlow<MatrixRoomProfile>? = null
    val profiles = this@withRoomPreview.map { next ->
        val active = current
        if (active != null && active.value.sharesPreview(next)) {
            active.value = next
            active
        } else MutableStateFlow(next).also { current = it }
    }.distinctUntilChanged()
    emitAll(profiles.flatMapLatest { updates ->
        val first = updates.value
        val room = first.room
        if (room == null || room.membership != DirectMembership.JOINED) flowOf(room)
        else combine(updates, observe(room, first.eventId).map(::LoadedPreview)
            .onStart<LoadedPreview?> { emit(null) }) { update, result ->
            val latest = checkNotNull(update.room)
            val activity = latest.lastActivityAt
            val preview = result?.message
            latest.copy(
                preview = preview,
                previewPending = result == null,
                lastActivityAt = preview?.let { maxOf(it.timestamp, activity ?: it.timestamp) } ?: activity,
            )
        }
    }.buffer(0))
}

/**
 * A call occupies the invite's place in the conversation, just like the chat history.
 * ICE, answers and hangups must never replace newer text with an older call. Input and
 * previous() are restricted to local, audience-checked timeline entries by the caller.
 */
internal suspend fun visibleRoomPreview(
    recent: TimelineEvent,
    me: String,
    directPeer: String?,
    previous: suspend (EventId) -> TimelineEvent?,
    display: (TimelineEvent) -> DirectMessage?,
): DirectMessage? {
    var cursor = recent
    val visited = mutableSetOf<EventId>()
    while (true) {
        val content = cursor.content?.getOrNull()
        if (content !is CallEventContent) return display(cursor)
        if (content is CallEventContent.Invite && directPeer != null && directPeer != me) {
            // Use the history validator even after an invitation has expired. Never infer the
            // media type from the answer, a camera toggle, or an undecryptable event.
            val message = callHistory(cursor.event.roomId.full, directPeer, me, listOf(cursor), null)
                .get(cursor.event.id.full)
            if (message != null) return message
        }
        val id = cursor.previousEventId ?: return null
        if (!visited.add(id) || cursor.gap?.hasGapBefore == true || visited.size > 256) return null
        cursor = previous(id)?.takeIf { it.event.id == id && it.event.roomId == recent.event.roomId } ?: return null
    }
}

internal suspend fun Flow<TimelineEvent?>.firstPreviewEntry(
    observeKey: Boolean,
    onPending: suspend (TimelineEvent) -> Unit,
): TimelineEvent? = first { entry ->
    if (!observeKey || entry == null || entry.content?.isSuccess == true ||
        entry.event.messageRedaction() != null) true
    else {
        onPending(entry)
        false
    }
}
