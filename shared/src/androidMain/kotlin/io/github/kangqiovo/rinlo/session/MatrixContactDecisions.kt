package io.github.kangqiovo.rinlo.session

import android.os.SystemClock
import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.room
import de.connect2x.trixnity.client.store.RoomTimelineStore
import de.connect2x.trixnity.client.store.joinedMemberCount
import de.connect2x.trixnity.client.user
import de.connect2x.trixnity.clientserverapi.client.SyncState
import de.connect2x.trixnity.core.ClientEventEmitter.Priority
import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.ProfileField
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.events.ClientEvent.RoomEvent.StateEvent
import de.connect2x.trixnity.core.model.events.m.DirectEventContent
import de.connect2x.trixnity.core.model.events.m.room.CreateEventContent
import de.connect2x.trixnity.core.model.events.m.room.EncryptionEventContent
import de.connect2x.trixnity.core.model.events.m.room.JoinRulesEventContent
import de.connect2x.trixnity.core.model.events.m.room.MemberEventContent
import de.connect2x.trixnity.core.model.events.m.room.Membership
import de.connect2x.trixnity.core.model.keys.EncryptionAlgorithm
import io.github.kangqiovo.rinlo.chat.ContactInvitationDecision
import io.github.kangqiovo.rinlo.chat.ContactUpdate
import io.github.kangqiovo.rinlo.chat.ContactUpdateKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal const val DecisionWakeWindowMs = 120_000L

// Local devices can be slightly behind the homeserver. This allowance applies only to
// origin_server_ts, never to unsigned.age, initial-sync history or invite provenance.
private const val MaxServerLeadMs = 5_000L
private fun Long.inDecisionWindow(now: Long) = this > 0L && now - this in -MaxServerLeadMs..DecisionWakeWindowMs

internal fun ContactUpdate.isDecisionFor(owner: String, now: Long) =
    unread && !silent && groupName == null && actorId == memberId && actorId != owner &&
        (kind == ContactUpdateKind.FRIEND_ACCEPTED || kind == ContactUpdateKind.FRIEND_DECLINED) &&
        timestamp.inDecisionWindow(now)

/** Installed with the SDK owner before startSync. UI collectors can attach after the first batch. */
internal class MatrixContactDecisions(
    private val client: MatrixClient,
    private val allowed: suspend (RoomId, String) -> Boolean,
) {
    private val inbox = ContactDecisionInbox(client.userId)
    private val unsubscribe = client.api.sync.subscribe(Priority.AFTER_DEFAULT) { sync ->
        val initial = client.api.sync.currentSyncState.value == SyncState.INITIAL_SYNC
        inbox.expire()
        for ((roomId, batch) in sync.syncResponse.room?.join.orEmpty()) {
            // State snapshots alone are never invitations or decisions.
            for (item in batch.timeline?.events.orEmpty()) inbox.offer(roomId, item, initial)
        }
    }

    fun beginWake(allowRepair: Boolean) = inbox.beginWake(allowRepair)

    fun offerRepairedJoin(invite: StateEvent<*>, join: StateEvent<*>) = inbox.offerRepairedJoin(invite, join)

    private suspend fun prove(event: StateEvent<MemberEventContent>): ContactDecisionProof {
        if (!allowed(event.roomId, event.id.full)) return ContactDecisionProof.Rejected
        return client.proveContactDecision(event)
    }

    suspend fun drainWake(fresh: List<ContactUpdate>, settled: MutableSet<String>) = inbox.drainWake(fresh, { row ->
        val room = RoomId(row.roomId)
        val id = EventId(row.id)
        // Resolve the exact full SDK event. A stripped or changed current state is insufficient.
        val stored = client.di.get<RoomTimelineStore>().get(id, room).first()?.event?.asContactMemberEvent()
        stored?.takeIf { it.unsigned?.replacesState != null || it.unsigned?.redactedBecause != null }
            ?: client.api.room.getEvent(room, id).getOrNull()
    }, settled, ::prove)

    fun retryDelivery(ids: Set<String>) = inbox.retryDelivery(ids)

    fun discardWake() = inbox.discardWake()

    fun observe() = inbox.observe(::prove)

    fun pause() = inbox.pause()

    fun close() {
        inbox.close()
        unsubscribe()
    }
}

internal sealed interface ContactDecisionProof {
    data object Retry : ContactDecisionProof
    data object Rejected : ContactDecisionProof
    class Verified(val nickname: String?) : ContactDecisionProof
}

/** Only the wake-up conflates. A failed lookup must not block the next room or consume its own event. */
internal class ContactDecisionInbox(
    private val owner: UserId,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val wall: () -> Long = System::currentTimeMillis,
    private val proofTimeoutMs: Long = 6_000L,
    private val retryBaseMs: Long = 1_000L,
) {
    private var enabledAt = clock()
    private var enabledWall = wall()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val collector = Mutex()
    private val pending = linkedMapOf<EventId, Candidate>()
    private val delivered = mutableMapOf<EventId, Long>()
    private var closed = false
    private var paused = false
    private var wake = false
    private var allowRepair = false

    // Called only by a resumed, authenticated, one-shot incremental sync. A
    // regular login must not re-alert for the account's pre-login decisions.
    @Synchronized
    fun beginWake(allowRepair: Boolean = false) {
        wake = true
        this.allowRepair = allowRepair
    }

    // Only the authenticated single-sync owner may supply the exact JOIN that replaced its invite.
    // It still goes through the ordinary age, duplicate, mute, membership and proof checks.
    @Synchronized
    fun offerRepairedJoin(invite: StateEvent<*>, join: StateEvent<*>) {
        if (!allowRepair || !wake || paused || closed) return
        val event = join.asContactMemberEvent() ?: return
        if (event.content.membership == Membership.JOIN && isOwnContactInvitation(owner, event, invite)) {
            offer(event.roomId, event, initial = false)
        }
    }

    @Synchronized
    fun discardWake() {
        allowRepair = false
        if (wake) pending.clear()
    }

    @Synchronized
    fun retryDelivery(ids: Set<String>) {
        delivered.keys.removeAll { it.full in ids }
    }

    suspend fun drainWake(
        fresh: List<ContactUpdate> = emptyList(),
        load: suspend (ContactUpdate) -> Any? = { null },
        settled: MutableSet<String> = mutableSetOf(),
        prove: suspend (StateEvent<MemberEventContent>) -> ContactDecisionProof,
    ) =
        collector.withLock {
            val result = mutableListOf<ContactInvitationDecision>()
            val batch = synchronized(this) {
                allowRepair = false
                if (!wake || paused || closed) return@withLock emptyList<ContactInvitationDecision>()
                pending.values.toList()
            }
            suspend fun attempt(candidate: Candidate) {
                val proof = try {
                    prove(candidate.event)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { ContactDecisionProof.Retry }
                if (proof != ContactDecisionProof.Retry) settled += candidate.event.id.full
                complete(candidate, proof)?.let { result.add(it) }
            }
            // A single stalled roster must leave time for later rooms. Keep the original
            // total budgets and retain a timed-out candidate for the next authorized wake.
            withTimeoutOrNull(3_500L) {
                val slot = (3_500L / batch.size.coerceAtLeast(1)).coerceAtLeast(75L)
                for (candidate in batch) withTimeoutOrNull(slot) { attempt(candidate) }
            }
            suspend fun recover(row: ContactUpdate) {
                if (!row.isDecisionFor(owner.full, wall()) || row.id in settled) return
                val event = try {
                    load(row)?.asContactMemberEvent()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { null } ?: return
                if (event.id.full != row.id || event.roomId.full != row.roomId || event.sender.full != row.actorId ||
                    event.originTimestamp != row.timestamp || event.stateKey != row.actorId ||
                    event.unsigned?.redactedBecause != null || event.unsigned?.replacesState == null ||
                    event.content.membership != (if (row.kind == ContactUpdateKind.FRIEND_ACCEPTED)
                        Membership.JOIN else Membership.LEAVE)
                ) {
                    settled += row.id
                    return
                }
                offer(event.roomId, event, initial = false)
                val candidate = synchronized(this@ContactDecisionInbox) { pending[event.id] } ?: return
                if (candidate.event.roomId == event.roomId && candidate.event.sender == event.sender &&
                    candidate.event.content.membership == event.content.membership &&
                    candidate.event.unsigned?.replacesState == event.unsigned?.replacesState
                ) attempt(candidate)
            }
            // The journal can contain a transition absent from the live timeline.
            withTimeoutOrNull(2_000L) {
                val unresolved = fresh.asReversed().filterNot { it.id in settled }
                val slot = (2_000L / unresolved.size.coerceAtLeast(1)).coerceAtLeast(75L)
                for (row in unresolved) withTimeoutOrNull(slot) { recover(row) }
            }
            result.asReversed()
        }

    private class Candidate(val event: StateEvent<MemberEventContent>, val expiresAt: Long) {
        var nextAttempt = 0L
        var attempts = 0
    }

    @Synchronized
    fun offer(room: RoomId, item: Any, initial: Boolean) {
        val event = item.asContactMemberEvent() ?: return
        if (closed || paused || event.roomId != room || event.sender == owner || event.sender.domain != owner.domain ||
            event.stateKey != event.sender.full || event.unsigned?.redactedBecause != null ||
            event.unsigned?.replacesState == null || !event.content.membership.isContactDecision() ||
            event.originTimestamp <= 0 || event.id in delivered || event.id in pending
        ) return
        val now = clock()
        val received = wall()
        val localAge = received - event.originTimestamp
        val age = event.unsigned?.age ?: if (!initial && localAge in -MaxServerLeadMs..0L) 0L else localAge
        if (age !in 0L..CatchUpWindowMs) return
        // Ignore older decisions on login, account switches and notification opt-in. A late UI
        // observer does not reset this boundary. Full sync additionally checks the absolute date.
        val maxAge = if (wake && !initial) DecisionWakeWindowMs else now - enabledAt
        if (age > maxAge || initial && event.originTimestamp < enabledWall) return
        if (wake && !event.originTimestamp.inDecisionWindow(received)) return
        pending[event.id] = Candidate(event, now + if (wake) DecisionWakeWindowMs - age + 1 else ProofWindowMs)
        signal.trySend(Unit)
    }

    @Synchronized
    fun expire() {
        val now = clock()
        pending.entries.removeAll { it.value.expiresAt <= now }
        delivered.entries.removeAll { it.value <= now }
    }

    private suspend fun next(): Candidate? {
        while (true) {
            currentCoroutineContext().ensureActive()
            val wait = synchronized(this) {
                if (closed || paused) return null
                expire()
                val candidate = pending.values.minByOrNull { it.nextAttempt }
                if (candidate == null) null else {
                    val remaining = candidate.nextAttempt - clock()
                    if (remaining <= 0) return candidate
                    remaining
                }
            }
            if (wait == null) signal.receiveCatching()
            else withTimeoutOrNull(wait) { signal.receiveCatching() }
        }
    }

    fun observe(prove: suspend (StateEvent<MemberEventContent>) -> ContactDecisionProof): Flow<ContactInvitationDecision> = flow {
        collector.withLock {
            synchronized(this@ContactDecisionInbox) {
                if (paused) {
                    enabledAt = clock()
                    enabledWall = wall()
                    paused = false
                }
            }
            while (true) {
                val candidate = next() ?: break
                val proof = try {
                    withTimeoutOrNull(proofTimeoutMs) { prove(candidate.event) } ?: ContactDecisionProof.Retry
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    ContactDecisionProof.Retry
                }
                currentCoroutineContext().ensureActive()
                complete(candidate, proof)?.let { emit(it) }
            }
        }
    }

    @Synchronized
    private fun complete(candidate: Candidate, proof: ContactDecisionProof): ContactInvitationDecision? {
        val event = candidate.event
        if (closed || pending[event.id] !== candidate) return null
        val now = clock()
        if (proof == ContactDecisionProof.Retry && now < candidate.expiresAt) {
            candidate.nextAttempt = now + minOf(30_000L, retryBaseMs * (1L shl candidate.attempts.coerceAtMost(5)))
            candidate.attempts++
            return null
        }
        pending.remove(event.id)
        if (proof !is ContactDecisionProof.Verified || now >= candidate.expiresAt ||
            wake && !event.originTimestamp.inDecisionWindow(wall())) return null
        delivered[event.id] = now + CatchUpWindowMs
        return ContactInvitationDecision(event.id.full, event.content.membership == Membership.JOIN, proof.nickname)
    }

    @Synchronized
    fun pause() {
        allowRepair = false
        paused = true
        pending.clear()
        signal.trySend(Unit)
    }

    @Synchronized
    fun close() {
        allowRepair = false
        closed = true
        pending.clear()
        delivered.clear()
        signal.close()
    }

    private companion object {
        const val CatchUpWindowMs = 30 * 60_000L
        const val ProofWindowMs = 5 * 60_000L
    }
}

private suspend fun MatrixClient.proveContactDecision(event: StateEvent<MemberEventContent>): ContactDecisionProof {
    val roomId = event.roomId
    val peer = event.sender
    val storedRoom = room.getById(roomId).first() ?: return ContactDecisionProof.Retry
    if (storedRoom.membership != Membership.JOIN || !storedRoom.encrypted || (storedRoom.joinedMemberCount ?: 0L) > 2L) {
        return ContactDecisionProof.Rejected
    }

    val creation = this.room.getState(roomId, CreateEventContent::class).first() ?: return ContactDecisionProof.Retry
    val encryption = this.room.getState(roomId, EncryptionEventContent::class).first()?.content ?: return ContactDecisionProof.Retry
    val joinRules = this.room.getState(roomId, JoinRulesEventContent::class).first()?.content ?: return ContactDecisionProof.Retry
    if (creation.sender != userId || creation.content.type != null || creation.content.federate != false ||
        encryption.algorithm != EncryptionAlgorithm.Megolm || joinRules.joinRule != JoinRulesEventContent.JoinRule.Invite
    ) return ContactDecisionProof.Rejected

    val mappedPeers = user.getAccountData(DirectEventContent::class).first()?.mappings.orEmpty()
        .filterValues { roomId in it.orEmpty() }.keys
    if (mappedPeers.any { it != peer }) return ContactDecisionProof.Rejected
    val previous = event.unsigned?.replacesState ?: return ContactDecisionProof.Rejected
    if ((event.unsigned?.previousContent as? MemberEventContent)?.membership?.let { it != Membership.INVITE } == true) {
        return ContactDecisionProof.Rejected
    }
    // Continuwuity may omit prev_content. Resolve the exact preceding state event to verify its author.
    val previousEvent = di.get<RoomTimelineStore>().get(previous, roomId).first()?.event
        ?: api.room.getEvent(roomId, previous).getOrNull() ?: return ContactDecisionProof.Retry
    if (!isOwnContactInvitation(userId, event, previousEvent)) return ContactDecisionProof.Rejected

    if (!storedRoom.membersLoaded) {
        user.loadMembers(roomId)
        if (room.getById(roomId).first()?.membersLoaded != true) return ContactDecisionProof.Retry
    }
    val members = user.getAll(roomId).first().values.mapNotNull { it.first() }
    // RoomUser can expose a stripped state projection. Verify it against the full timeline event
    // by ID, membership and redaction state without requiring a second copy of the full event.
    val currentPeer = members.singleOrNull { it.userId == peer }?.event
        ?: return ContactDecisionProof.Retry
    if (currentPeer.id == previous) return ContactDecisionProof.Retry
    if (currentPeer.id != event.id || currentPeer.unsigned?.redactedBecause != null ||
        currentPeer.content.membership != event.content.membership ||
        members.none { it.userId == userId && it.event.content.membership == Membership.JOIN } ||
        members.any { it.userId != userId && it.userId != peer &&
            it.event.content.membership in setOf(Membership.JOIN, Membership.INVITE) }
    ) return ContactDecisionProof.Rejected

    val nickname = event.content.displayName.contactNickname(peer.full, peer.localpart)
        ?: withTimeoutOrNull(1_500L) {
            api.user.getProfile(peer).getOrNull()?.get(ProfileField.DisplayName)?.value
                .contactNickname(peer.full, peer.localpart)
        }
    return ContactDecisionProof.Verified(nickname)
}

internal fun isOwnContactInvitation(owner: UserId, event: StateEvent<MemberEventContent>, previous: Any): Boolean {
    val invitation = previous.asContactMemberEvent() ?: return false
    return invitation.id == event.unsigned?.replacesState && invitation.roomId == event.roomId &&
        invitation.sender == owner && invitation.stateKey == event.sender.full && invitation.unsigned?.redactedBecause == null &&
        invitation.originTimestamp <= event.originTimestamp && invitation.content.membership == Membership.INVITE &&
        invitation.content.isDirect == true
}

private fun Membership.isContactDecision(): Boolean = this == Membership.JOIN || this == Membership.LEAVE

@Suppress("UNCHECKED_CAST")
private fun Any.asContactMemberEvent(): StateEvent<MemberEventContent>? =
    (this as? StateEvent<*>)?.takeIf { it.content is MemberEventContent } as? StateEvent<MemberEventContent>

private fun String?.contactNickname(userId: String, localpart: String): String? = this?.trim()?.takeIf { name ->
    name.isNotEmpty() && name != userId && name != localpart && name.none { it.isISOControl() }
}?.take(80)
