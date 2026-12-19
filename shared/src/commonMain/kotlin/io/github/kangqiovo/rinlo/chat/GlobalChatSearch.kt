package io.github.kangqiovo.rinlo.chat

import kotlin.time.TimeSource
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapMerge
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.timeout
import kotlinx.coroutines.yield

/** Display only. Use the event ID to locate and revalidate the original in the room. */
class ChatHistoryHit(val roomId: String, val message: DirectMessage, val source: HistoryPageSource? = null)

class GlobalChatResults(
    val hits: List<ChatHistoryHit> = emptyList(),
    val failedRooms: Int = 0,
    val complete: Boolean = false,
)

private class RoomPage(val room: String, val page: ChatHistorySearchPage?)

private suspend fun Throwable.requireRecoverableRoomFailure() {
    currentCoroutineContext().ensureActive()
    if (this !is Exception || (this is CancellationException && this !is TimeoutCancellationException)) throw this
}

private fun String.continuesGlyph(index: Int): Boolean {
    if (index <= 0 || index >= length) return false
    val next = this[index]
    return next.isLowSurrogate() || next == '\u200D' || this[index - 1] == '\u200D' ||
        next.category == CharCategory.NON_SPACING_MARK || next.category == CharCategory.COMBINING_SPACING_MARK ||
        next.category == CharCategory.ENCLOSING_MARK ||
        (next == '\uD83C' && index + 1 < length && this[index + 1] in '\uDFFB'..'\uDFFF')
}

// Leave enough context for historySearchExcerpt's 28/48 window. Keep short messages
// (including all typed Moments references) intact. Never trim inside a surrogate pair.
private fun String.hitContext(needle: String): String {
    if (length <= 128) return this
    val at = indexOf(needle, ignoreCase = true)
    if (at < 0) return "" // The file name matched, not the caption.
    var start = (at - 32).coerceAtLeast(0)
    var end = (at + needle.length + 52).coerceAtMost(length)
    // Prefer whole emoji and combining sequences. Bound expansion for pathological
    // runs of marks, even when a single cluster spans the whole message.
    val lower = (start - 20).coerceAtLeast(0)
    val upper = (end + 20).coerceAtMost(length)
    while (start > lower && continuesGlyph(start)) start--
    while (end < upper && continuesGlyph(end)) end++
    if (start > 0 && this[start].isLowSurrogate()) start--
    if (end < length && this[end].isLowSurrogate()) end++
    return buildString {
        if (start > 0) append('…')
        append(this@hitContext, start, end)
        if (end < this@hitContext.length) append('…')
    }
}

private fun DirectMessage.forInbox(needle: String, filter: ChatHistoryFilter): DirectMessage {
    val short = text.hitContext(needle)
    val body = if (filter == ChatHistoryFilter.LINK && short != text) {
        // A link can be far from the matching prose. Preserve the complete destination.
        val link = chatWebLinkRanges(text) { true }.firstOrNull()?.let { text.substring(it) }
        if (link == null || link in short) short else if (needle.isEmpty()) link else "$short\n$link"
    } else short
    return if (body == text && groupReaders.isEmpty()) this else copy(text = body, groupReaders = emptyList())
}

private val inboxOrder = compareByDescending<ChatHistoryHit> { it.message.timestamp }
    .thenBy { it.roomId }.thenBy { it.message.eventId }

/** Sort only new/changed rows, merge into a fresh list and leave delivered snapshots untouched. */
private class InboxHits {
    private val rooms = HashMap<String, MutableMap<String, ChatHistoryHit>>()
    private val pending = HashSet<ChatHistoryHit>()
    private val replaced = HashSet<ChatHistoryHit>()
    private var published = emptyList<ChatHistoryHit>()
    val changed get() = pending.isNotEmpty()
    val publishedSize get() = published.size

    fun put(room: String, event: String, preview: DirectMessage, source: HistoryPageSource?) {
        val index = rooms.getOrPut(room) { HashMap() }
        // On rejoining a group, a verified moderator copy and a decryptable original
        // can coexist. Prefer the original, including its normal locate and recall path.
        val key = event.removePrefix("history:")
        val previous = index[key]
        if (event != key && previous?.message?.eventId == key) return
        if (previous?.message == preview) return
        if (previous != null && !pending.remove(previous)) replaced.add(previous)
        val hit = ChatHistoryHit(room, preview, source)
        index[key] = hit
        pending.add(hit)
    }

    fun snapshot(): List<ChatHistoryHit> {
        if (!changed) return published
        val additions = pending.sortedWith(inboxOrder)
        val merged = ArrayList<ChatHistoryHit>(published.size - replaced.size + additions.size)
        var next = 0
        for (old in published) {
            if (old in replaced) continue
            while (next < additions.size && inboxOrder.compare(additions[next], old) < 0) {
                merged.add(additions[next++])
            }
            merged.add(old)
        }
        while (next < additions.size) merged.add(additions[next++])
        pending.clear()
        replaced.clear()
        published = merged
        return published
    }
}

/**
 * Explicit inbox search. Scan disconnected local islands before asking the SDK to fill timeline
 * gaps, with at most two rooms active. Keep the query and decrypted hits in memory for this visit.
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
fun searchAllChatHistory(
    roomIds: List<String>,
    query: ChatHistoryQuery,
    search: (String, ChatHistoryQuery, String?) -> Flow<ChatHistorySearchPage>,
): Flow<GlobalChatResults> = flow {
    val rooms = roomIds.distinct().filter { it.isNotBlank() && query.canSearch }
    val hits = InboxHits()
    val needle = query.text.trim()
    val failed = mutableSetOf<String>()
    var last = TimeSource.Monotonic.markNow()
    suspend fun publish(complete: Boolean) {
        currentCoroutineContext().ensureActive()
        emit(GlobalChatResults(hits.snapshot(), failed.size, complete))
        last = TimeSource.Monotonic.markNow()
    }
    for (older in listOf(false, true)) {
        val pass = query.copy(includeOlder = older)
        rooms.asFlow().flatMapMerge(concurrency = 2) { id ->
            flow {
                val seen = mutableSetOf<String>()
                var cursor: String? = null
                do {
                    currentCoroutineContext().ensureActive()
                    // Bound inactivity, not the lifetime of a long, advancing traversal.
                    // A moderator exchange alone can take 65 s. Ignore speculative progress.
                    // timeout collects upstream in a child. A failure there can cancel
                    // delivery of the preceding verified batch while it is still being
                    // handed to the inbox. Queue the gap behind it as a terminal page.
                    val page = search(id, pass, cursor).catch { error ->
                        error.requireRecoverableRoomFailure()
                        emit(ChatHistorySearchPage(emptyList(), complete = true, partial = true))
                    }.timeout(90.seconds).first { update ->
                        if (update.complete || update.committedBatch) emit(RoomPage(id, update))
                        update.complete
                    }
                    cursor = page.nextCursor ?: break
                    check(cursor.isNotEmpty() && seen.add(cursor))
                    yield()
                } while (true)
            }.catch { error ->
                error.requireRecoverableRoomFailure()
                emit(RoomPage(id, null))
            }
        }.buffer(0).collect { page ->
            val batch = page.page
            if (batch == null || batch.partial) failed += page.room
            for (message in batch?.matches ?: return@collect) {
                val event = message.eventId?.takeIf(String::isNotBlank) ?: continue
                if (pass.matches(message)) hits.put(page.room, event, message.forInbox(needle, query.filter), batch.source)
            }
            val interval = (180L + hits.publishedSize / 100).coerceAtMost(1_200L)
            if (hits.changed && (hits.publishedSize == 0 || last.elapsedNow().inWholeMilliseconds >= interval)) publish(false)
        }
        if (!older && hits.changed) publish(false)
    }
    publish(true)
}.flowOn(Dispatchers.Default).buffer(0)
