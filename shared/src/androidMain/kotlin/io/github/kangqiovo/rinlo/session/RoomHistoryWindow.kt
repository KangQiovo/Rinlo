package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.room.GetTimelineEventsConfig
import de.connect2x.trixnity.client.room.RoomService
import de.connect2x.trixnity.client.room.Timeline
import de.connect2x.trixnity.client.room.getTimeline
import de.connect2x.trixnity.client.store.TimelineEvent
import de.connect2x.trixnity.client.store.TimelineEvent.TimelineEventContentError
import de.connect2x.trixnity.core.MatrixServerException
import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.events.m.room.EncryptedMessageEventContent.MegolmEncryptedMessageEventContent
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent
import io.github.kangqiovo.rinlo.chat.DirectHistoryAction
import java.io.IOException
import kotlin.time.Duration.Companion.INFINITE
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withTimeoutOrNull

internal const val RoomHistoryPageSize = 64
internal const val RoomHistoryWindowSize = RoomHistoryPageSize * 3

internal data class RoomHistoryWindow(
    val entries: List<Flow<TimelineEvent>> = emptyList(),
    val earlierFolded: Boolean = false,
    val canLoadOlder: Boolean = false,
    val canLoadNewer: Boolean = false,
    val atLatest: Boolean = true,
    val showPending: Boolean = true,
    val loading: Boolean = false,
    val failed: Boolean = false,
    val latestJump: Long = 0,
    val located: DirectHistoryAction.Locate? = null,
    val interruptedQuoteRequest: Long = 0L,
)

private sealed interface RoomHistoryInput {
    data class Head(val id: EventId?) : RoomHistoryInput
    data class Action(val value: DirectHistoryAction) : RoomHistoryInput
    data object Viewport : RoomHistoryInput
}

/** A single collector owns a bounded SDK cursor for the joined room. */
internal fun RoomService.observeHistoryWindow(
    roomId: RoomId,
    actions: Flow<DirectHistoryAction>,
    followsLatest: StateFlow<Boolean>,
    localThrough: Long? = null,
    recentSince: Long? = null,
    visibleConnection: StateFlow<Boolean?>? = null,
    authorizeTarget: suspend (TimelineEvent) -> Boolean = { false },
): Flow<RoomHistoryWindow> = flow {
    var timeline = getTimeline()
    var current = RoomHistoryWindow()
    var first: TimelineEvent? = null
    var last: TimelineEvent? = null
    var head: EventId? = null
    var browsingHistory = false
    var expanded = recentSince == null
    var folded = false

    fun TimelineEvent.visibleHere() = event.roomId == roomId &&
        (localThrough == null || event.originTimestamp > localThrough)

    // Keep the SDK cursor intact. Cleared rows cannot be restored by expanding the archive,
    // and must never be the reason we offer an earlier page.
    suspend fun visibleWindow(): RoomHistoryWindow {
        folded = false
        if (recentSince == null || (expanded && localThrough == null) || current.entries.isEmpty()) return current
        val visible = current.entries.dropWhile {
            val item = it.first()
            when {
                !item.visibleHere() -> true
                !expanded && item.event.originTimestamp in 1L until recentSince -> {
                    folded = true
                    true
                }
                else -> false
            }
        }
        return if (visible.size == current.entries.size) current else current.copy(
            entries = visible, canLoadOlder = folded || current.canLoadOlder, earlierFolded = folded,
        )
    }

    fun TimelineEvent.canLoadBefore() = visibleHere() && (previousEventId != null || gap?.hasGapBefore == true)

    fun TimelineEvent.canLoadAfter() = event.roomId == roomId && head != null && head != event.id

    fun RoomHistoryWindow.withEdges() = copy(
        canLoadOlder = first?.canLoadBefore() == true,
        canLoadNewer = last?.canLoadAfter() == true,
        atLatest = !browsingHistory && last?.event?.id == head,
        showPending = !browsingHistory && (last?.event?.id == head || followsLatest.value),
    )

    suspend fun setWindow(
        entries: List<Flow<TimelineEvent>>, trimNewest: Boolean,
        automatic: Boolean = false, source: Timeline<Flow<TimelineEvent>> = timeline,
    ) {
        val retained = if (trimNewest) entries.take(RoomHistoryWindowSize) else entries.takeLast(RoomHistoryWindowSize)
        val start = retained.firstOrNull()?.first()
        val end = retained.lastOrNull()?.first()
        // The reader may have left the tail during fetch or decryption. A fresh timeline
        // can simply be discarded. loadAfter has already advanced the live SDK cursor,
        // so undo the append before it can evict the reader's older edge.
        if (automatic && current.entries.isNotEmpty() && !followsLatest.value) {
            if (source === timeline) last?.event?.let { source.dropAfter(it.roomId, it.id) }
            return
        }
        if (entries.size > retained.size) {
            if (trimNewest) end?.event?.let { source.dropAfter(it.roomId, it.id) }
            else start?.event?.let { source.dropBefore(it.roomId, it.id) }
        }
        timeline = source
        first = start
        last = end
        current = current.copy(entries = retained).withEdges()
    }

    suspend fun openLatest(id: EventId, automatic: Boolean = false) {
        val fresh = getTimeline()
        val change = fresh.init(
            roomId = roomId,
            startFrom = id,
            configStart = { fetchTimeout = ZERO; decryptionTimeout = 20.seconds; allowReplaceContent = false },
            configBefore = {
                fetchSize = RoomHistoryPageSize.toLong()
                fetchTimeout = ZERO
                decryptionTimeout = 20.seconds
                allowReplaceContent = false
                minSize = 1
                maxSize = RoomHistoryPageSize.toLong()
            },
            configAfter = { minSize = 1; maxSize = 1; fetchTimeout = ZERO; allowReplaceContent = false },
        )
        setWindow(change.elementsAfterChange, trimNewest = false, automatic = automatic, source = fresh)
    }

    // The first SDK emission after reopening a room can be ciphertext. Wait for the
    // SDK's decryption result, without initiating any remote lookup by event ID.
    fun TimelineEvent.pendingDecryption() = event.content is MegolmEncryptedMessageEventContent && content == null

    suspend fun cached(id: EventId, waitForKey: Boolean = false): TimelineEvent? = getTimelineEvent(roomId, id) {
        fetchTimeout = ZERO
        decryptionTimeout = if (waitForKey) 20.seconds else 5.seconds
        allowReplaceContent = false
    }.first { it == null || !it.pendingDecryption() }

    suspend fun TimelineEvent.validForLookup(expected: EventId, quote: Boolean): Boolean {
        if (event.id != expected || !visibleHere() || event.unsigned?.redactedBecause != null) return false
        // The SDK can report its own timeout before the surrounding lookup expires.
        if (quote && content?.exceptionOrNull() is TimelineEventContentError.DecryptionTimeout) {
            throw IOException("Quote decryption timed out")
        }
        return authorizeTarget(this)
    }

    suspend fun validReply(source: EventId, target: EventId): Boolean {
        val reply = cached(source) ?: return false
        if (!reply.validForLookup(source, quote = true)) return false
        val body = reply.content?.getOrNull() as? RoomMessageEventContent ?: return false
        return body.relatesTo?.replyTo?.eventId == target
    }

    suspend fun prepareReply(command: DirectHistoryAction.Locate, source: EventId, target: EventId): Boolean {
        suspend fun stillValid() = withTimeoutOrNull(7.seconds) { validReply(source, target) }
            ?: throw IOException("Reply check timed out")
        if (source == target || !stillValid()) return false
        val present = withTimeoutOrNull(3.seconds) {
            getTimelineEvent(roomId, target) {
                fetchTimeout = ZERO
                decryptionTimeout = ZERO
                allowReplaceContent = false
            }.first() != null
        } ?: throw IOException("Quote cache check timed out")
        if (present) return true

        // Walk only the SDK's joined history, backwards from the authenticated reply.
        // Each batch has its own timeout. A long, healthy walk must not be cut off by
        // a global timer, nor should intermediate pages replace the reader's window.
        var cursor = source.full
        val visited = mutableSetOf(cursor)
        var retried = false
        while (command.cancelled?.value != true) {
            var checkpoint = cursor
            val batch = try {
                withTimeoutOrNull(12.seconds) {
                    readJoinedHistoryBatch(roomId, cursor, RoomHistoryPageSize, localThrough, stopAt = target) {
                        checkpoint = it.full
                    }
                }
            } catch (_: IOException) {
                null
            } catch (failure: MatrixServerException) {
                if (failure.statusCode.value != 408 && failure.statusCode.value !in 500..599) throw failure
                null
            }
            if (batch?.isEmpty() == true) return false
            // A slow stream can cross several gaps in one nominal page. Keep the last
            // checked event even when the next gap fails before the page completes.
            if (checkpoint != cursor) {
                if (!visited.add(checkpoint)) return false
                cursor = checkpoint
                command.pageRead()
                if (cursor == target.full) return true
                retried = false
                if (batch != null) continue
            }
            if (retried) throw IOException("Quote history interrupted")
            retried = true
            // Wait only after an actual gap. One retry at a stationary cursor, with
            // a fresh source and visibility check before reading any more history.
            if (visibleConnection?.value != false) delay(750)
            if (visibleConnection != null && visibleConnection.value == false) {
                val resumed = withTimeoutOrNull(15.seconds) { visibleConnection.first { it != false } == true }
                    ?: throw IOException("Quote connection timed out")
                if (!resumed) return false
            }
            if (command.cancelled?.value == true ||
                (visibleConnection != null && visibleConnection.value != true) || !stillValid()
            ) return false
            if (visibleConnection != null && visibleConnection.value != true) return false
        }
        return false
    }

    suspend fun openTarget(command: DirectHistoryAction.Locate, target: EventId, source: EventId?): Boolean {
        val anchor = cached(target, waitForKey = source != null) ?: return false
        if (!anchor.validForLookup(target, quote = source != null)) return false

        val fresh = getTimeline()
        fun side(count: Int): GetTimelineEventsConfig.() -> Unit = {
            fetchSize = RoomHistoryPageSize.toLong()
            fetchTimeout = ZERO
            decryptionTimeout = 2.seconds
            allowReplaceContent = false
            minSize = 1
            // Each directional stream includes the start, which Timeline.init deduplicates.
            maxSize = count.toLong() + 1
        }
        val before = RoomHistoryPageSize / 2
        val entries = fresh.init(
            roomId = roomId,
            startFrom = target,
            configStart = { fetchTimeout = ZERO; decryptionTimeout = 5.seconds; allowReplaceContent = false },
            configBefore = side(before),
            configAfter = side(RoomHistoryPageSize - before - 1),
        ).elementsAfterChange
        if (entries.size !in 1..RoomHistoryPageSize) return false
        val loaded = combine(entries) { it.toList() }.first { page ->
            page.none { it.event.id == target && it.pendingDecryption() }
        }
        if (source != null && !validReply(source, target)) return false
        if (loaded.any { it.event.roomId != roomId }) return false
        val selected = loaded.singleOrNull { it.event.id == target } ?: return false
        if (!selected.validForLookup(target, quote = source != null)) return false

        // Swap only after validation. A timeout, redaction or stale search hit must
        // leave the reader's original cursor and both paging directions intact.
        if (command.cancelled?.value == true) return true
        timeline = fresh
        first = loaded.first()
        last = loaded.last()
        browsingHistory = true
        expanded = true
        current = current.copy(entries = entries)
        return true
    }

    suspend fun locate(command: DirectHistoryAction.Locate): Boolean {
        if (command.cancelled?.value == true) return true
        if (command.requestId == 0L || !EventId.isValid(command.eventId)) return false
        val target = EventId(command.eventId)
        val source = command.replySourceId?.let {
            if (!EventId.isValid(it)) return false
            EventId(it)
        }
        if (source != null && !prepareReply(command, source, target)) return false
        return withTimeoutOrNull(if (source != null) 34.seconds else 14.seconds) {
            openTarget(command, target, source)
        } ?: if (source != null) throw IOException("Quote lookup timed out") else false
    }

    // Interrupt an in-flight SDK read as soon as the reader leaves the search.
    // Acknowledge the same request ID so the controller never waits for a lost result.
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun locateWhileSelected(command: DirectHistoryAction.Locate): Boolean {
        val cancelled = command.cancelled ?: return locate(command)
        return cancelled.mapLatest { it || locate(command) }.first()
    }

    suspend fun grow(older: Boolean, automatic: Boolean = false): Boolean {
        val config: GetTimelineEventsConfig.() -> Unit = {
            fetchSize = RoomHistoryPageSize.toLong()
            fetchTimeout = 6.seconds
            decryptionTimeout = 20.seconds
            allowReplaceContent = false
            minSize = 2
            maxSize = RoomHistoryPageSize.toLong() + 1
        }
        val change = if (older) timeline.loadBefore(config) else timeline.loadAfter(config)
        setWindow(change.elementsAfterChange, trimNewest = older, automatic = automatic)
        return change.addedElements.isNotEmpty()
    }

    suspend fun followHead(id: EventId) {
        val edge = last
        if (edge?.event?.roomId == roomId && edge.nextEventId != null) {
            withTimeoutOrNull(2.seconds) { grow(older = false, automatic = true) }
            if (!followsLatest.value) return
        }
        if (last?.event?.id != id) openLatest(id, automatic = true)
    }

    merge(
        getById(roomId).map { it?.lastEventId }.distinctUntilChanged().map { RoomHistoryInput.Head(it) },
        followsLatest.map { RoomHistoryInput.Viewport },
        actions.map { RoomHistoryInput.Action(it) },
    ).collect { input ->
        if (input is RoomHistoryInput.Head) head = input.id
        first = current.entries.firstOrNull()?.first()
        last = current.entries.lastOrNull()?.first()
        val command = (input as? RoomHistoryInput.Action)?.value
        val id = head
        // Returning to the live edge by hand should rejoin sync without a LATEST jump.
        // A search keeps followsLatest false until the user dismisses the selection.
        if (input == RoomHistoryInput.Viewport && followsLatest.value && id != null && last?.event?.id == id) {
            browsingHistory = false
        }
        if (command == DirectHistoryAction.OLDER && folded && !expanded) {
            // The first gesture reveals the rest of the already-loaded page. Subsequent
            // gestures fetch gaps normally, even when the entire first page was folded.
            expanded = true
            current = current.copy(failed = false, located = null, interruptedQuoteRequest = 0L).withEdges()
            emit(visibleWindow())
            return@collect
        }
        if (command == DirectHistoryAction.OLDER) expanded = true
        val canGrow = when (command) {
            DirectHistoryAction.OLDER -> first?.canLoadBefore() == true
            DirectHistoryAction.NEWER -> last?.canLoadAfter() == true
            else -> false
        }
        val follow = command == null && id != null && id != last?.event?.id &&
            (current.entries.isEmpty() || !browsingHistory && followsLatest.value)
        if (command is DirectHistoryAction.Locate || command == DirectHistoryAction.LATEST || canGrow || follow) {
            // For an automatic sync, the previous head is still the live viewport until
            // replacement rows arrive. Publishing it as a historical page during every
            // intermediate sync can race a previous insertion and detach a stationary reader.
            // Keep loading and retry affordances for initial load and explicit pagination.
            val refresh = follow && current.entries.isNotEmpty()
            current = current.copy(loading = true, failed = false, located = null, interruptedQuoteRequest = 0L).withEdges()
            if (!refresh) emit(visibleWindow())
            val located = command as? DirectHistoryAction.Locate
            var interruptedQuote = 0L
            val completed = try {
                // Locate bounds every page and its final authorization separately.
                withTimeoutOrNull(if (command is DirectHistoryAction.Locate) INFINITE else 8.seconds) {
                    when (command) {
                        DirectHistoryAction.OLDER, DirectHistoryAction.NEWER -> {
                            val older = command == DirectHistoryAction.OLDER
                            val anchor = if (older) first else last
                            // A short viewport can prefetch older rows while still showing the
                            // live edge. In that case the viewport emits no change to reattach us.
                            val wasFollowing = older && current.atLatest && followsLatest.value
                            val moved = grow(older)
                            if (moved) {
                                browsingHistory = !wasFollowing || !followsLatest.value || last?.event?.id != id
                            }
                            // A newly joined member may have a gap before the first visible event.
                            // An empty SDK page can resolve that gap without returning any additional
                            // events. Keep following the live room if the cursor did not actually move.
                            val edge = if (older) first else last
                            moved || (anchor != null && edge != null && edge.event.roomId == roomId &&
                                anchor.event.id == edge.event.id &&
                                if (older) !edge.canLoadBefore() else !edge.canLoadAfter())
                        }
                        is DirectHistoryAction.Locate -> locateWhileSelected(command)
                        DirectHistoryAction.LATEST -> {
                            if (id != null && id != last?.event?.id) openLatest(id)
                            browsingHistory = false
                            current = current.copy(latestJump = current.latestJump + 1)
                            true
                        }
                        null -> {
                            val previous = last?.event?.id
                            if (id != null) followHead(id)
                            if (previous != null && followsLatest.value) {
                                current = current.copy(latestJump = current.latestJump + 1)
                            }
                            true
                        }
                    }
                } == true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                if (located?.replySourceId != null && located.cancelled?.value != true) interruptedQuote = located.requestId
                false
            } catch (_: Exception) {
                false
            }
            current = current.copy(loading = false, failed = !completed && located?.cancelled?.value != true,
                located = located, interruptedQuoteRequest = interruptedQuote).withEdges()
        } else {
            current = current.withEdges()
        }
        emit(visibleWindow())
    }
}.distinctUntilChanged()
