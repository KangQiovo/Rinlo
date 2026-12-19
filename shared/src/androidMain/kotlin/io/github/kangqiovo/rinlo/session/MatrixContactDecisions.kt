package io.github.kangqiovo.rinlo.session

import android.os.SystemClock
import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.room
import de.connect2x.trixnity.client.store.RoomTimelineStore
import de.connect2x.trixnity.client.store.RoomUser
import de.connect2x.trixnity.client.store.joinedMemberCount
import de.connect2x.trixnity.client.user
import de.connect2x.trixnity.clientserverapi.client.SyncEvents
import de.connect2x.trixnity.clientserverapi.client.SyncState
import de.connect2x.trixnity.clientserverapi.model.sync.Sync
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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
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
    updates: MatrixContactUpdates?,
    private val active: () -> Boolean,
    private val allowed: suspend (RoomId, String) -> Boolean,
) {
    private val rosterRepair = Mutex()
    private val inbox = ContactDecisionInbox(client.userId, resolveSnapshot = { room, id ->
        client.api.room.getEvent(room, id).getOrNull()
    })
    private val unsubscribe = client.api.sync.subscribe(Priority.AFTER_DEFAULT) { sync ->
        val initial = client.api.sync.currentSyncState.value == SyncState.INITIAL_SYNC
        inbox.expire()
        for ((roomId, batch) in sync.syncResponse.room?.join.orEmpty()) {
            for (item in batch.timeline?.events.orEmpty()) inbox.offer(roomId, item, initial)
            // FIRST has already checked the exact replacement of a locally known invitation.
            // Never scan old inbox entries for delivery. Only consider this incremental sync.
            if (initial || updates == null || !updates.hasFreshSnapshots) continue
            for (state in listOfNotNull(batch.state, batch.stateAfter)) {
                for (item in state.events.orEmpty()) {
                    val fresh = updates.freshSnapshot(item) ?: continue
                    inbox.offerSnapshot(roomId, item, fresh)
                }
            }
        }
    }

    fun beginWake(allowRepair: Boolean) = inbox.beginWake(allowRepair)

    fun offerRepairedJoin(invite: StateEvent<*>, join: StateEvent<*>) = inbox.offerRepairedJoin(invite, join)

    fun offerForegroundJoin(invite: StateEvent<*>, join: StateEvent<*>, row: ContactUpdate) {
        val event = join.asContactMemberEvent() ?: return
        if (event.content.membership == Membership.JOIN && isOwnContactInvitation(client.userId, event, invite)) {
            inbox.offerSnapshot(event.roomId, event, row)
        }
    }

    /** The relationship remains authoritative even if the owner muted notifications. */
    suspend fun reconcileDecline(invite: StateEvent<*>, id: EventId) {
        if (!active()) return
        val room = invite.roomId
        val stored = client.di.get<RoomTimelineStore>().get(id, room).first()?.event
        val decision = (stored ?: client.api.room.getEvent(room, id).getOrNull())?.asContactMemberEvent() ?: return
        if (decision.id != id || decision.stateKey != decision.sender.full ||
            decision.unsigned?.redactedBecause != null || decision.content.membership != Membership.LEAVE ||
            !isOwnContactInvitation(client.userId, decision, invite)
        ) return
        if (client.decisionMembershipFailure(decision, rosterRepair, active) == ContactDecisionProof.Retry) {
            delay(350L)
            if (active() && client.syncState.value == SyncState.RUNNING &&
                client.user.getById(room, decision.sender).first()?.event == invite
            ) client.decisionMembershipFailure(decision, rosterRepair, active)
        }
    }

    private suspend fun prove(event: StateEvent<MemberEventContent>): ContactDecisionProof {
        if (!active() || !allowed(event.roomId, event.id.full)) return ContactDecisionProof.Rejected
        client.decisionMembershipFailure(event, rosterRepair, active)?.let { return it }
        val proof = client.contactDecisionProfile(event)
        // Fetching the invite, roster and profile can outlive a read or mute action.
        if (!active() || !allowed(event.roomId, event.id.full)) {
            return ContactDecisionProof.Rejected
        }
        return proof
    }

    private suspend fun loadDecision(row: ContactUpdate): Any? {
        val room = RoomId(row.roomId)
        val id = EventId(row.id)
        // Resolve the exact full SDK event. A stripped or changed current state is insufficient.
        val stored = client.di.get<RoomTimelineStore>().get(id, room).first()?.event?.asContactMemberEvent()
        return stored?.takeIf { it.unsigned?.replacesState != null || it.unsigned?.redactedBecause != null }
            ?: client.api.room.getEvent(room, id).getOrNull()
    }

    suspend fun drainWake(fresh: List<ContactUpdate>, settled: MutableSet<String>) =
        inbox.drainWake(fresh, ::loadDecision, settled, ::prove)

    fun hasPendingWake() = inbox.hasPendingWake()

    fun finishDelivery(ids: Set<String>, published: Boolean) = inbox.finishDelivery(ids, published)

    fun discardWake() = inbox.discardWake()

    fun observe(journal: ContactUpdateJournal?) = flow {
        // Only an interrupted incremental wake on this exact device can leave work here.
        // The normal UI path does no additional database or network lookup.
        val pending = journal?.pendingDecisions().orEmpty()
        if (journal == null || pending.isEmpty()) {
            emitAll(inbox.observe(::prove))
            return@flow
        }
        coroutineScope {
            val recovery = launch {
                inbox.restorePending(pending, ::loadDecision) { id -> journal.settleDecisions(setOf(id)) }
            }
            try {
                emitAll(inbox.observe { event ->
                    prove(event).also { proof ->
                        if (proof == ContactDecisionProof.Rejected && active()) {
                            journal.settleDecisions(setOf(event.id.full))
                        }
                    }
                })
            } finally {
                recovery.cancel()
            }
        }
    }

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
    private val resolveSnapshot: suspend (RoomId, EventId) -> Any? = { _, _ -> null },
) {
    private var enabledAt = clock()
    private var enabledWall = wall()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val collector = Mutex()
    private val pending = linkedMapOf<EventId, Candidate>()
    private val publishing = mutableMapOf<String, Candidate>()
    private val delivered = mutableMapOf<EventId, Long>()
    private var closed = false
    private var paused = false
    private var wake = false
    private var allowRepair = false

    // Called only by a resumed, authenticated, one-shot incremental sync. A
    // regular login must not re-alert for the account's pre-login decisions.
    @Synchronized
    fun beginWake(allowRepair: Boolean = false) {
        pending.entries.removeAll { it.value.snapshot }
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
        if (wake) {
            pending.clear()
            publishing.clear()
        }
    }

    @Synchronized
    fun hasPendingWake(): Boolean {
        expire()
        return wake && !paused && !closed && pending.isNotEmpty()
    }

    // The first timeline batch can precede the room projection and its journal row.
    // Retain that exact candidate only until Android confirms publication. A retry
    // must repeat all membership and mute checks within the original expiry.
    @Synchronized
    fun finishDelivery(ids: Set<String>, published: Boolean) {
        for (id in ids) {
            val candidate = publishing.remove(id) ?: continue
            if (published || paused || closed || clock() >= candidate.expiresAt) continue
            delivered.remove(candidate.event.id)
            pending[candidate.event.id] = candidate
        }
    }

    private fun ContactUpdate.matches(event: StateEvent<MemberEventContent>) =
        event.id.full == id && event.roomId.full == roomId && event.sender.full == actorId &&
            event.originTimestamp == timestamp && event.stateKey == actorId &&
            event.unsigned?.redactedBecause == null && event.unsigned?.replacesState != null &&
            event.content.membership == (if (kind == ContactUpdateKind.FRIEND_ACCEPTED) Membership.JOIN else Membership.LEAVE)

    /** Recover only the device journal's outstanding IDs into the normal proof queue. Do not
     * turn the live observer into a wake owner or relax the age gate for any other event. */
    suspend fun restorePending(
        rows: List<ContactUpdate>, load: suspend (ContactUpdate) -> Any?, reject: (String) -> Unit,
    ) {
        val waiting = rows.asReversed().toMutableList()
        var retry = retryBaseMs
        while (waiting.isNotEmpty()) {
            val iterator = waiting.iterator()
            while (iterator.hasNext()) {
                if (synchronized(this) { wake || paused || closed }) return
                val row = iterator.next()
                if (!row.isDecisionFor(owner.full, wall())) {
                    iterator.remove()
                    continue
                }
                val event = try {
                    withTimeoutOrNull(proofTimeoutMs) { load(row)?.asContactMemberEvent() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { null } ?: continue
                iterator.remove()
                if (!row.matches(event)) {
                    reject(row.id)
                    continue
                }
                synchronized(this) {
                    if (!wake) enqueue(event.roomId, event, initial = false, snapshot = false, handoff = true)
                }
            }
            if (waiting.isNotEmpty()) {
                delay(retry)
                retry = (retry * 2).coerceAtMost(15_000L)
            }
        }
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
                if (!row.matches(event)) {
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
                // A one-shot owner closes before WorkManager retries. Give a timeline
                // event without a journal row the same second look within this budget.
                val journalIds = fresh.mapTo(mutableSetOf()) { it.id }
                val live = batch.filter { it.event.id.full !in journalIds && it.event.id.full !in settled }
                val slot = (2_000L / (unresolved.size + live.size).coerceAtLeast(1)).coerceAtLeast(75L)
                for (row in unresolved) withTimeoutOrNull(slot) { recover(row) }
                for (candidate in live) {
                    val current = synchronized(this@ContactDecisionInbox) {
                        pending[candidate.event.id] === candidate && clock() < candidate.expiresAt
                    }
                    if (current) withTimeoutOrNull(slot) { attempt(candidate) }
                }
            }
            result.asReversed()
        }

    private class Candidate(
        val event: StateEvent<MemberEventContent>, val expiresAt: Long, val snapshot: Boolean, val handoff: Boolean,
    ) {
        @Volatile var timeline = if (snapshot) null else event
        var nextAttempt = 0L
        var attempts = 0
    }

    /** A snapshot needs a matching journal transition AND its original event from the timeline or API.
     * The one-shot wake path has its own durable eligibility and publication rules. */
    @Synchronized
    fun offerSnapshot(room: RoomId, item: StateEvent<*>, row: ContactUpdate) {
        if (wake || closed || paused) return
        val event = item.asContactMemberEvent() ?: return
        if (event.sender == owner || event.sender.full != event.stateKey || event.unsigned?.replacesState == null ||
            event.originTimestamp < enabledWall || event.id in pending || event.id in delivered
        ) return
        val kind = when (event.content.membership) {
            Membership.JOIN -> ContactUpdateKind.FRIEND_ACCEPTED
            Membership.LEAVE -> ContactUpdateKind.FRIEND_DECLINED
            else -> return
        }
        if (row.id != event.id.full || row.kind != kind || row.groupName != null || !row.unread || row.silent ||
            row.roomId != room.full || row.actorId != event.sender.full || row.memberId != row.actorId ||
            row.timestamp != event.originTimestamp
        ) return
        enqueue(room, event, initial = false, snapshot = true)
    }

    @Synchronized
    fun offer(room: RoomId, item: Any, initial: Boolean) {
        val event = item.asContactMemberEvent() ?: return
        enqueue(room, event, initial, snapshot = false)
    }

    private fun enqueue(
        room: RoomId, event: StateEvent<MemberEventContent>, initial: Boolean, snapshot: Boolean, handoff: Boolean = false,
    ) {
        if (closed || paused || event.roomId != room || event.sender == owner || event.sender.domain != owner.domain ||
            event.stateKey != event.sender.full || event.unsigned?.redactedBecause != null ||
            event.unsigned?.replacesState == null || !event.content.membership.isContactDecision() ||
            event.originTimestamp <= 0 || event.id in delivered
        ) return
        val now = clock()
        val received = wall()
        val localAge = received - event.originTimestamp
        val age = event.unsigned?.age ?: if (!initial && localAge in -MaxServerLeadMs..0L) 0L else localAge
        if (age !in 0L..CatchUpWindowMs) return
        // Ignore older decisions on login, account switches and notification opt-in. A late UI
        // observer does not reset this boundary. Full sync additionally checks the absolute date.
        val maxAge = if (handoff || wake && !initial) DecisionWakeWindowMs else now - enabledAt
        if (age > maxAge || initial && event.originTimestamp < enabledWall) return
        if ((wake || handoff) && !event.originTimestamp.inDecisionWindow(received)) return
        val queued = pending[event.id]
        if (queued == null) {
            val lifetime = when {
                handoff -> DecisionWakeWindowMs - maxOf(age, localAge) + 1
                wake -> DecisionWakeWindowMs - age + 1
                else -> ProofWindowMs
            }
            pending[event.id] = Candidate(event, now + lifetime, snapshot, handoff)
        } else {
            // A later timeline can supply the missing original even while /event is offline.
            // Keep the existing candidate so neither its deadline nor an in-flight denial is lost.
            if (snapshot || queued.timeline != null || now >= queued.expiresAt ||
                !matchesDecision(queued.event, event)
            ) return
            queued.timeline = event
            queued.nextAttempt = 0L
        }
        signal.trySend(Unit)
    }

    @Synchronized
    fun expire() {
        val now = clock()
        pending.entries.removeAll { it.value.expiresAt <= now }
        publishing.entries.removeAll { it.value.expiresAt <= now }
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

    private fun matchesDecision(event: StateEvent<MemberEventContent>, full: StateEvent<MemberEventContent>) =
        full.id == event.id && full.roomId == event.roomId && full.stateKey == event.stateKey &&
            full.sender == event.sender && full.originTimestamp == event.originTimestamp &&
            full.content.membership == event.content.membership && full.unsigned?.redactedBecause == null &&
            full.unsigned?.replacesState == event.unsigned?.replacesState

    private suspend fun proveSnapshot(
        event: StateEvent<MemberEventContent>,
        prove: suspend (StateEvent<MemberEventContent>) -> ContactDecisionProof,
    ): ContactDecisionProof {
        val original = resolveSnapshot(event.roomId, event.id) ?: return ContactDecisionProof.Retry
        val full = original.asContactMemberEvent() ?: return ContactDecisionProof.Rejected
        if (!matchesDecision(event, full)) return ContactDecisionProof.Rejected
        return prove(full)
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
                val timeline = candidate.timeline
                val proof = try {
                    withTimeoutOrNull(proofTimeoutMs) {
                        if (timeline == null) proveSnapshot(candidate.event, prove) else prove(timeline)
                    } ?: ContactDecisionProof.Retry
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    ContactDecisionProof.Retry
                }
                currentCoroutineContext().ensureActive()
                complete(candidate, proof, resolvingSnapshot = timeline == null)?.let { emit(it) }
            }
        }
    }

    @Synchronized
    private fun complete(
        candidate: Candidate, proof: ContactDecisionProof, resolvingSnapshot: Boolean = false,
    ): ContactInvitationDecision? {
        val event = candidate.event
        if (closed || pending[event.id] !== candidate) return null
        val now = clock()
        if (proof == ContactDecisionProof.Retry && now < candidate.expiresAt) {
            // A matching timeline cancelled the backoff while we were waiting for the snapshot.
            if (resolvingSnapshot && candidate.timeline != null) return null
            candidate.nextAttempt = now + minOf(30_000L, retryBaseMs * (1L shl candidate.attempts.coerceAtMost(5)))
            candidate.attempts++
            return null
        }
        pending.remove(event.id)
        if (proof !is ContactDecisionProof.Verified || now >= candidate.expiresAt ||
            (wake || candidate.handoff) && !event.originTimestamp.inDecisionWindow(wall())) return null
        if (wake) publishing[event.id.full] = candidate
        delivered[event.id] = now + CatchUpWindowMs
        return ContactInvitationDecision(event.id.full, event.content.membership == Membership.JOIN, proof.nickname)
    }

    @Synchronized
    fun pause() {
        allowRepair = false
        paused = true
        pending.clear()
        publishing.clear()
        signal.trySend(Unit)
    }

    @Synchronized
    fun close() {
        allowRepair = false
        closed = true
        pending.clear()
        publishing.clear()
        delivered.clear()
        signal.close()
    }

    private companion object {
        const val CatchUpWindowMs = 30 * 60_000L
        const val ProofWindowMs = 5 * 60_000L
    }
}

private suspend fun MatrixClient.decisionMembershipFailure(
    event: StateEvent<MemberEventContent>, repair: Mutex, active: () -> Boolean,
): ContactDecisionProof? {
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

    if (!active()) return ContactDecisionProof.Rejected
    if (!storedRoom.membersLoaded) {
        user.loadMembers(roomId)
        if (room.getById(roomId).first()?.membersLoaded != true) return ContactDecisionProof.Retry
    }
    suspend fun roster() = user.getAll(roomId).first().values.mapNotNull { it.first() }
    val members = roster()
    val failure = decisionRosterFailure(userId, event, members)
    if (failure != ContactDecisionProof.Retry || !pendingDecisionRoster(userId, event, members)) return failure

    // A timeline can be newer than the matching state_after. loadMembers is a no-op once
    // the initial roster was loaded. Only repair a still-present exact invitation.
    return repair.withLock {
        val current = roster()
        val currentFailure = decisionRosterFailure(userId, event, current)
        if (currentFailure != ContactDecisionProof.Retry || !pendingDecisionRoster(userId, event, current)) {
            return@withLock currentFailure
        }
        if (!active()) return@withLock ContactDecisionProof.Rejected
        val live = api.room.getMembers(roomId).getOrNull() ?: return@withLock ContactDecisionProof.Retry
        confirmedRosterFailure(userId, event, live)?.let { return@withLock it }
        val latest = room.getById(roomId).first() ?: return@withLock ContactDecisionProof.Retry
        if (!latest.encrypted || latest.membership != Membership.JOIN || (latest.joinedMemberCount ?: 0L) > 2L) {
            return@withLock ContactDecisionProof.Rejected
        }
        val state = room.getState(roomId, MemberEventContent::class, peer.full).first()
        if (state?.unsigned?.redactedBecause != null || state?.id?.let { it != previous && it != event.id } == true) {
            return@withLock ContactDecisionProof.Rejected
        }
        val updated = roster()
        val checked = decisionRosterFailure(userId, event, updated)
        if (checked != ContactDecisionProof.Retry || !pendingDecisionRoster(userId, event, updated)) return@withLock checked
        currentCoroutineContext().ensureActive()
        if (!active()) return@withLock ContactDecisionProof.Rejected
        api.sync.emit(SyncEvents(Sync.Response(""), listOf(event)))
        decisionRosterFailure(userId, event, roster())
    }
}

internal fun pendingDecisionRoster(
    owner: UserId, event: StateEvent<MemberEventContent>, current: List<RoomUser>,
): Boolean = current.any { it.userId == owner && it.event.content.membership == Membership.JOIN } &&
    current.any { it.userId == event.sender && isOwnContactInvitation(owner, event, it.event) }

/** /members may omit the predecessor. Never replace the already verified original with
 * a stripped response, and never apply it over a different current membership. */
internal fun confirmedRosterFailure(
    owner: UserId, event: StateEvent<MemberEventContent>, live: Collection<StateEvent<MemberEventContent>>,
): ContactDecisionProof? {
    val seen = mutableSetOf<String>()
    val rows = live.map { member ->
        if (!UserId.isValid(member.stateKey) || !seen.add(member.stateKey) || member.roomId != event.roomId) {
            return ContactDecisionProof.Rejected
        }
        val target = UserId(member.stateKey)
        if (target == owner && member.sender != owner) return ContactDecisionProof.Rejected
        if (target == event.sender && !isOwnContactInvitation(owner, event, member) &&
            (member.sender != target || member.id != event.id ||
                member.originTimestamp != event.originTimestamp || member.content.membership != event.content.membership ||
                member.unsigned?.replacesState?.let { it != event.unsigned?.replacesState } == true ||
                (member.unsigned?.previousContent as? MemberEventContent)?.membership?.let { it != Membership.INVITE } == true)
        ) return ContactDecisionProof.Rejected
        RoomUser(event.roomId, target, "", member)
    }
    return decisionRosterFailure(owner, event, rows)
}

private suspend fun MatrixClient.contactDecisionProfile(event: StateEvent<MemberEventContent>): ContactDecisionProof.Verified {
    val peer = event.sender

    val nickname = event.content.displayName.contactNickname(peer.full, peer.localpart)
        ?: withTimeoutOrNull(1_500L) {
            api.user.getProfile(peer).getOrNull()?.get(ProfileField.DisplayName)?.value
                .contactNickname(peer.full, peer.localpart)
        }
    return ContactDecisionProof.Verified(nickname)
}

/** The SDK publishes room and member projections separately. Missing rows can catch up within
 * the original proof window, but an explicit conflict always wins over a missing row. */
internal fun decisionRosterFailure(
    owner: UserId,
    event: StateEvent<MemberEventContent>,
    members: List<RoomUser>,
): ContactDecisionProof? {
    val peer = event.sender
    var joined = false
    var matched = false
    for (member in members) {
        val state = member.event
        if (state.roomId != event.roomId || state.stateKey != member.userId.full) return ContactDecisionProof.Rejected
        val membership = state.content.membership
        when (member.userId) {
            owner -> {
                if (membership != Membership.JOIN || state.unsigned?.redactedBecause != null) {
                    return ContactDecisionProof.Rejected
                }
                joined = true
            }
            peer -> {
                if (state.unsigned?.redactedBecause != null) return ContactDecisionProof.Rejected
                val id = state.id ?: continue
                if (id == event.unsigned?.replacesState && membership == Membership.INVITE) continue
                if (id != event.id || membership != event.content.membership) return ContactDecisionProof.Rejected
                matched = true
            }
            else -> if (membership == Membership.JOIN || membership == Membership.INVITE) {
                return ContactDecisionProof.Rejected
            }
        }
    }
    return if (joined && matched) null else ContactDecisionProof.Retry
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
