package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.room
import de.connect2x.trixnity.client.store.RoomTimelineStore
import de.connect2x.trixnity.client.store.TimelineEvent
import de.connect2x.trixnity.client.user
import de.connect2x.trixnity.core.ClientEventEmitter.Priority
import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.events.m.ReceiptType
import de.connect2x.trixnity.core.model.events.m.call.CallEventContent
import de.connect2x.trixnity.core.model.events.m.room.CreateEventContent
import de.connect2x.trixnity.core.model.events.m.room.EncryptedMessageEventContent.MegolmEncryptedMessageEventContent
import de.connect2x.trixnity.core.model.events.m.room.Membership
import de.connect2x.trixnity.core.model.events.m.room.RedactionEventContent
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.chat.MessageForwardResult
import java.io.IOException
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

/** One mode-channel upgrade and one offer/answer per subsequent ICE generation.
 * The active controller still validates the selected party and negotiation direction. */
internal class CallNegotiationReceipts {
    private data class Receipt(
        val room: String, val peer: String, val call: String, val party: String, val type: String, val generation: Int,
    )
    private val received = linkedSetOf<Receipt>()

    @Synchronized
    fun accept(event: RinloCallEnvelope): Boolean {
        val signal = event.signal
        if (signal.type != "negotiate_offer" && signal.type != "negotiate_answer") return true
        if (event.fromOwnDevice || !received.add(Receipt(
                event.roomId, event.peerId, signal.callId, signal.partyId, signal.type,
                signal.sdp?.rinloIceGeneration() ?: return false,
            ))) return false
        if (received.size > 128) received.remove(received.first())
        return true
    }

    @Synchronized
    fun clear() = received.clear()
}

/** No room text or second sync loop. The live-only queue holds opaque IDs until SDK decryption. */
internal class MatrixCallSessions(
    private val client: MatrixClient,
    private val ready: () -> Boolean,
    private val requirePeer: suspend (RoomId) -> UserId,
    private val local: suspend (RoomId, TimelineEvent) -> TimelineEvent,
    val limits: StateFlow<LocalHistoryLimits> = MutableStateFlow(LocalHistoryLimits()),
    private val contact: suspend (RoomId) -> DirectRoom?,
) {
    // The homeserver cannot tell encrypted ICE packets from chat messages. Reconcile the
    // unread tail locally without fetching history, retaining payloads or marking messages read.
    private val zeroThrough = Collections.synchronizedMap(mutableMapOf<RoomId, EventId>())
    private val discounted = Collections.synchronizedSet(mutableSetOf<RoomId>())
    private val tails = Collections.synchronizedMap(object : LinkedHashMap<Pair<RoomId, EventId>, UnreadTail>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<RoomId, EventId>, UnreadTail>?) = size > 1024
    })
    val decoded = MutableStateFlow(0L)

    suspend fun visibleUnread(raw: Map<String, Int>): Map<String, Int> = raw.mapValues { (id, count) ->
        val room = RoomId(id)
        val through = limits.value[id]
        val visible = try {
            val store = client.di.get<RoomTimelineStore>()
            val latest = client.room.getById(room).first()?.lastRelevantEventId
            visibleChatCount(count, latest, zeroThrough[room], readMarker = {
                client.user.getReceiptsById(room, client.userId).first()
                    ?.takeIf { it.roomId == room && it.userId == client.userId }
                    ?.receipts?.get(ReceiptType.Read)?.eventId
            }, localThrough = through) { cursor ->
                currentCoroutineContext().ensureActive()
                val key = room to cursor
                tails[key]?.let { return@visibleChatCount it }
                val revision = decoded.value
                val item = store.get(cursor, room).first() ?: return@visibleChatCount null
                val event = item.event
                if (event.roomId != room || event.id != cursor) return@visibleChatCount null
                if (through != null && event.originTimestamp <= through) {
                    return@visibleChatCount UnreadTail(null, UnreadEvent.ROOM_START, event.originTimestamp)
                }
                val previous = item.previousEventId.takeUnless { item.gap?.hasGapBefore == true }
                val kind = when {
                    event.content is CreateEventContent -> UnreadEvent.ROOM_START
                    event.sender == client.userId -> UnreadEvent.OTHER
                    event.messageRedaction() != null -> UnreadEvent.RECALLED
                    event.content !is MegolmEncryptedMessageEventContent -> UnreadEvent.OTHER
                    else -> when (val body = local(room, item).content?.getOrNull()) {
                        is CallEventContent -> UnreadEvent.CALL
                        is de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent.Unknown ->
                            if (body.groupCallSummary(id, event.sender.full, event.originTimestamp) != null)
                                UnreadEvent.CALL else UnreadEvent.MESSAGE
                        null -> return@visibleChatCount UnreadTail(previous, UnreadEvent.MESSAGE, event.originTimestamp)
                        else -> UnreadEvent.MESSAGE
                    }
                }
                val tail = UnreadTail(previous, kind, event.originTimestamp)
                synchronized(tails) { if (revision == decoded.value) tails[key] = tail }
                tail
            }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            if (through == null) count else 0
        }
        if (visible < count) discounted.add(room) else discounted.remove(room)
        visible
    }.filterValues { it > 0 }

    private val clock = MatrixCallClock(client.di.get<MessageRecallClock>())
    private val incoming = LiveCallEvents<Pair<RoomId, EventId>>(clock.elapsed)
    private val negotiations = CallNegotiationReceipts()
    private val unsubscribe = client.api.sync.subscribe(Priority.AFTER_DEFAULT) { sync ->
        sync.syncResponse.room?.leave.orEmpty().keys.forEach {
            zeroThrough.remove(it)
            discounted.remove(it)
        }
        val recalled = mutableListOf<Pair<RoomId, EventId>>()
        var recheck = false
        for ((id, batch) in sync.syncResponse.room?.join.orEmpty()) {
            val noUnread = batch.unreadNotifications?.notificationCount == 0L
            if (noUnread) discounted.remove(id)
            for (event in batch.timeline?.events.orEmpty()) {
                if (event.roomId != id) continue
                if (noUnread && encryptedMessagePreviewEvent(event)) {
                    zeroThrough[id] = event.id
                }
                val removed = (event.content as? RedactionEventContent)?.redacts
                    ?: event.id.takeIf { event.messageRedaction() != null }
                if (removed != null) recalled.add(id to removed)
                if (event.content is MegolmEncryptedMessageEventContent) {
                    // One new message can replace a previously discounted row at the same server count.
                    if (event.sender != client.userId && id in discounted) recheck = true
                    clock.observeJoinedEvent(client.userId, id, event)
                    clock.queueDeadline(event.originTimestamp)?.let { expires ->
                        incoming.offer(id to event.id, expires)
                    }
                }
            }
        }
        // A redaction often arrives without a new notification_count in the sync delta.
        if (recheck || recalled.isNotEmpty()) synchronized(tails) {
            recalled.forEach { tails.remove(it) }
            decoded.update { it + 1 }
        }
    }

    fun close() {
        unsubscribe()
        incoming.close()
        negotiations.clear()
        tails.clear()
        zeroThrough.clear()
        discounted.clear()
    }

    suspend fun send(room: RoomId, expectedPeer: String, signal: RinloCallSignal): Boolean {
        if (!ready() || signal.partyId != client.deviceId) return false
        val peer = requirePeer(room)
        if (peer == client.userId || peer.full != expectedPeer) return false
        val event = signal.toMatrixCall(peer.full) ?: return false
        val encrypted = client.encryptForForward(room, event, ready) ?: return false
        currentCoroutineContext().ensureActive()
        // Never leave a late invitation queued for the next network or account session.
        val result = client.api.baseClient.putVerifiedForward(room, UUID.randomUUID().toString(), encrypted) {
            ready() && requirePeer(room) == peer && ready()
        }
        return result is MessageForwardResult.Accepted && ready()
    }

    fun observe(): Flow<RinloCallEnvelope> = flow {
        // A cold wake may already have advanced the SDK cursor. Reconcile only outstanding
        // calls in that short window before consuming live batches buffered during bootstrap.
        val seen = mutableSetOf<Pair<RoomId, EventId>>()
        clock.awaitFirstSample()
        for (item in scanOutstanding(seen).orEmpty()) {
            if (ready() && item.remainingMillis() > 0L) emit(item)
        }
        while (ready()) {
            val task = incoming.next() ?: break
            val (room, id) = task.id
            if (seen.remove(task.id)) continue
            val retry = task.attempt > 0
            val events = try {
                withTimeoutOrNull(4_000L) {
                    val item = if (retry) {
                        // Retry from the SDK store only. A missing key must not repeatedly
                        // trigger Matrix key requests or block a subsequent hangup.
                        val stored = client.di.get<RoomTimelineStore>().get(id, room).first()
                            ?: return@withTimeoutOrNull emptyList()
                        if (stored.event.messageRedaction() != null) return@withTimeoutOrNull emptyList()
                        local(room, stored)
                    } else client.room.getTimelineEvent(room, id) {
                        fetchTimeout = ZERO
                        decryptionTimeout = 3.seconds
                        allowReplaceContent = false
                    }.first { it != null && it.content != null }
                    when {
                        item == null || item.event.id != id || item.event.roomId != room ||
                            item.event.messageRedaction() != null -> emptyList()
                        item.content?.isSuccess != true -> null
                        retry && item.content?.getOrNull() is CallEventContent.Invite ->
                            scanOutstanding(target = task.id)
                        else -> decode(room, item)
                    }
                }
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                null
            }
            if (events == null) {
                if (ready()) incoming.offer(task.id, task.expires, task.attempt + 1)
                continue
            }
            for (event in events) {
                if (ready() && event.remainingMillis() > 0L && negotiations.accept(event)) emit(event)
            }
        }
    }

    // A cold worker has no live consumer. Its bounded, account-bound retry must
    // distinguish "no invitation" from "could not verify the recent encrypted tail".
    suspend fun outstanding(): List<RinloCallEnvelope> =
        scanOutstanding() ?: throw IOException("Call lookup incomplete")

    /** A late key must not resurrect an already answered, superseded or ended invitation.
     * For retries walk only this room, from its current head back to the exact invitation. */
    private suspend fun scanOutstanding(
        seen: MutableSet<Pair<RoomId, EventId>>? = null,
        target: Pair<RoomId, EventId>? = null,
    ): List<RinloCallEnvelope>? {
        val pending = mutableListOf<RinloCallEnvelope>()
        var incomplete = false
        val start = clock.snapshot() ?: return null
        val now = start.server
        val timeline = client.di.get<RoomTimelineStore>()
        val rooms = if (target == null) client.room.getAll().first()
            else mapOf(target.first to client.room.getById(target.first))
        for ((room, source) in rooms) {
            if (!ready()) return emptyList()
            val info = source.first() ?: continue
            if (!info.encrypted || info.membership != Membership.JOIN ||
                (info.lastRelevantEventTimestamp?.toEpochMilliseconds() ?: 0L) < now - RinloInviteLifetimeMillis
            ) continue
            var cursor = info.lastRelevantEventId
            val visited = mutableSetOf<EventId>()
            val ended = mutableSetOf<String>()
            val ice = mutableListOf<Pair<EventId, List<RinloCallEnvelope>>>()
            var unresolved = false
            while (cursor != null && visited.add(cursor) && visited.size <= 256) {
                currentCoroutineContext().ensureActive()
                val id = cursor
                val stored = timeline.get(id, room).first() ?: break
                if (stored.event.originTimestamp < now - RinloInviteLifetimeMillis ||
                    !limits.value.allows(room.full, stored.event.originTimestamp)) break
                cursor = stored.previousEventId.takeUnless { stored.gap?.hasGapBefore == true }
                if (stored.event.content !is MegolmEncryptedMessageEventContent ||
                    stored.event.roomId != room || stored.event.id != id || stored.event.messageRedaction() != null
                ) continue
                val decrypted = try {
                    local(room, stored)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { null }
                val item = decrypted?.takeIf { it.content?.isSuccess == true } ?: stored
                fun defer() {
                    unresolved = true
                    if (seen != null) start.deadline(stored.event.originTimestamp, RinloInviteLifetimeMillis)?.let {
                        incoming.offer(room to id, it, 1)
                    }
                }
                if (item.content?.isSuccess != true) {
                    defer()
                    continue
                }
                val content = item.content?.getOrNull() as? CallEventContent ?: continue
                // Never consume a live upgrade during the cold-start invitation scan.
                if (content is CallEventContent.Negotiate) continue
                if (item.event.sender == client.userId && content !is CallEventContent.Candidates) {
                    ended.add(content.callId)
                    continue
                }
                if (content is CallEventContent.Invite && target != null && id != target.second) break
                val signals = try {
                    decode(room, item)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { null }
                if (signals == null) {
                    defer()
                    continue
                }
                if (signals.isEmpty()) continue
                when (content) {
                    is CallEventContent.Invite -> {
                        if (content.callId in ended) {
                            seen?.add(room to id)
                        } else if (unresolved) {
                            defer()
                        } else {
                            seen?.add(room to id)
                            pending.addAll(signals)
                            // Walk events in timeline order, keeping each candidate batch intact.
                            for ((iceId, batch) in ice.asReversed()) {
                                if (batch.first().signal.callId != content.callId) continue
                                seen?.add(room to iceId)
                                pending.addAll(batch)
                            }
                        }
                        break
                    }
                    // A restarted observer can have a live call. Only consume events
                    // actually replayed above. Pending network changes and hangups for
                    // established calls must still reach the controller via incoming.
                    is CallEventContent.Candidates -> ice.add(id to signals)
                    else -> ended.add(content.callId)
                }
            }
            if (unresolved) incomplete = true
        }
        return pending.takeUnless { it.isEmpty() && incomplete }
    }

    // A cold sync can contain both the offer and its cancellation. A local
    // answer/rejection (including another device) always wins over a missed call.
    suspend fun missed(): List<RinloCallEnvelope> {
        val results = mutableListOf<RinloCallEnvelope>()
        val now = clock.snapshot()?.server ?: return emptyList()
        val timeline = client.di.get<RoomTimelineStore>()
        for ((room, source) in client.room.getAll().first()) {
            if (!ready()) return emptyList()
            val info = source.first() ?: continue
            if (!info.encrypted || info.membership != Membership.JOIN ||
                (info.lastRelevantEventTimestamp?.toEpochMilliseconds() ?: 0L) < now - 120_000L
            ) continue
            val history = mutableMapOf<String, Boolean>()
            var cursor = info.lastRelevantEventId
            val visited = mutableSetOf<EventId>()
            while (cursor != null && visited.add(cursor) && visited.size <= 256) {
                currentCoroutineContext().ensureActive()
                val id = cursor
                val stored = timeline.get(id, room).first() ?: break
                if (stored.event.originTimestamp < now - 120_000L ||
                    !limits.value.allows(room.full, stored.event.originTimestamp)) break
                cursor = stored.previousEventId.takeUnless { stored.gap?.hasGapBefore == true }
                if (stored.event.content !is MegolmEncryptedMessageEventContent || stored.event.roomId != room ||
                    stored.event.id != id || stored.event.messageRedaction() != null) continue
                val item = try { local(room, stored) } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { break }
                val content = item.content?.getOrNull() ?: break
                if (content !is CallEventContent || content is CallEventContent.Candidates ||
                    content is CallEventContent.Negotiate) continue
                val key = content.callId
                if (item.event.sender == client.userId) {
                    history[key] = false
                    continue
                }
                if (content is CallEventContent.Hangup) {
                    history.putIfAbsent(key, true)
                    continue
                }
                if (content !is CallEventContent.Invite) {
                    history[key] = false
                    continue
                }
                val timestamp = item.event.originTimestamp
                val expiry = timestamp + minOf(content.lifetime, RinloInviteLifetimeMillis)
                if (history[key] == false || history[key] != true && now < expiry) break
                val signal = content.decodeCall(client.userId.full, false, client.deviceId, timestamp, timestamp)
                    .singleOrNull() ?: break
                val peer = contact(room) ?: break
                if (peer.muted || peer.isSelf || peer.group != null || peer.peerId != item.event.sender.full ||
                    !limits.value.allows(room.full, timestamp)) break
                results.add(RinloCallEnvelope(room.full, peer.peerId, peer.label, signal.copy(sdp = null), false, expiry))
                break
            }
        }
        return results
    }

    // null is a temporary gap in the local contact projection. An empty list is final.
    private suspend fun decode(room: RoomId, item: TimelineEvent): List<RinloCallEnvelope>? {
        val event = item.event
        val content = item.content?.getOrNull() as? CallEventContent ?: return emptyList()
        if (event.roomId != room || event.content !is MegolmEncryptedMessageEventContent ||
            event.messageRedaction() != null || !ready()
        ) return emptyList()
        val own = event.sender == client.userId
        if (!own && tails[room to event.id]?.kind != UnreadEvent.CALL) {
            tails[room to event.id] = UnreadTail(item.previousEventId.takeUnless { item.gap?.hasGapBefore == true },
                UnreadEvent.CALL, event.originTimestamp)
            decoded.update { it + 1 }
        }
        val now = clock.snapshot() ?: return null
        val lifetime = content.liveLifetimeMillis
        val deadline = now.deadline(event.originTimestamp, lifetime) ?: return emptyList()
        val signals = content.decodeCall(client.userId.full, own, client.deviceId, event.originTimestamp,
            now.server, includeEndReceipt = true)
        if (signals.isEmpty()) return emptyList()
        val peer = requirePeer(room)
        if (peer == client.userId || !own && event.sender != peer) return emptyList()
        val chat = contact(room) ?: return null
        if (chat.peerId != peer.full || chat.group != null || chat.isSelf ||
            content is CallEventContent.Invite && (chat.muted || !limits.value.allows(room.full, event.originTimestamp)) || !ready()
        ) return emptyList()
        if (deadline <= clock.elapsed()) return emptyList()
        return signals.map { RinloCallEnvelope(
            room.full, peer.full, chat.label, it, own, event.originTimestamp + lifetime, event.originTimestamp, deadline,
        ) }
    }
}
