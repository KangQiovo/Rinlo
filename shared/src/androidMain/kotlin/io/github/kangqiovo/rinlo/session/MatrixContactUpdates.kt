package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.room
import de.connect2x.trixnity.client.store.RoomTimelineStore
import de.connect2x.trixnity.client.store.joinedMemberCount
import de.connect2x.trixnity.client.user
import de.connect2x.trixnity.clientserverapi.client.SyncEvents
import de.connect2x.trixnity.clientserverapi.client.SyncState
import de.connect2x.trixnity.clientserverapi.model.sync.Sync
import de.connect2x.trixnity.core.ClientEventEmitter.Priority
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.events.ClientEvent.RoomEvent.StateEvent
import de.connect2x.trixnity.core.model.events.ClientEvent.StateBaseEvent
import de.connect2x.trixnity.core.model.events.m.DirectEventContent
import de.connect2x.trixnity.core.model.events.m.TagEventContent
import de.connect2x.trixnity.core.model.events.m.room.AvatarEventContent
import de.connect2x.trixnity.core.model.events.m.room.CreateEventContent
import de.connect2x.trixnity.core.model.events.m.room.EncryptionEventContent
import de.connect2x.trixnity.core.model.events.m.room.HistoryVisibilityEventContent
import de.connect2x.trixnity.core.model.events.m.room.JoinRulesEventContent
import de.connect2x.trixnity.core.model.events.m.room.MemberEventContent
import de.connect2x.trixnity.core.model.events.m.room.Membership
import de.connect2x.trixnity.core.model.events.m.room.NameEventContent
import de.connect2x.trixnity.core.model.events.m.room.PowerLevelsEventContent
import de.connect2x.trixnity.core.model.events.m.room.TopicEventContent
import de.connect2x.trixnity.core.model.keys.EncryptionAlgorithm
import io.github.kangqiovo.rinlo.chat.ContactUpdate
import io.github.kangqiovo.rinlo.chat.ContactUpdateKind
import java.util.IdentityHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/** Only the exact batch we send through the SDK can authorize a repair, never a lazy roster
 * load or a replay carrying the same ID. A wake uses its durable journal queue instead. */
internal class RepairedContactJoin(
    val join: StateEvent<*>,
    private val onForeground: ((ContactUpdate) -> Unit)?,
) {
    val batch = SyncEvents(Sync.Response(""), listOf(join))

    fun wakeIds(sync: SyncEvents) =
        if (sync === batch && onForeground == null) setOf(join.id.full) else emptySet()

    fun offerFresh(sync: SyncEvents, fresh: List<ContactUpdate>, resumed: Boolean, state: SyncState) {
        if (sync !== batch || onForeground == null || resumed || state != SyncState.RUNNING) return
        val row = fresh.singleOrNull() ?: return
        if (row.id == join.id.full && row.kind == ContactUpdateKind.FRIEND_ACCEPTED && row.unread && !row.silent) {
            onForeground(row)
        }
    }
}

/**
 * Use the SDK's existing authenticated sync, before it replaces the old member / power state or
 * drops a departed room. No network or backfill in the callback. Notification permission, UI
 * visibility and whether a system notification timed out must not affect the in-app inbox.
 */
internal class MatrixContactUpdates(private val client: MatrixClient, store: CallTimings) {
    val journal = ContactUpdateJournal(client.userId.full, store, client.deviceId)
    @Volatile private var resumed = false
    @Volatile private var repaired: RepairedContactJoin? = null
    @Volatile private var snapshots = emptyMap<StateEvent<*>, ContactUpdate>()

    fun beginWake() { resumed = true }
    fun pendingDecisions() = if (resumed) journal.pendingDecisions() else emptyList()

    // The two SDK callbacks share the exact event objects. A later replay with the same ID
    // must not pick up an unread row from an earlier sync, lazy load or login.
    val hasFreshSnapshots get() = snapshots.isNotEmpty()
    fun freshSnapshot(item: StateEvent<*>) = snapshots[item]

    /** Serialized by the direct-room repair mutex. Generic lazy roster loads are never eligible. */
    suspend fun emitRepaired(join: StateEvent<*>, onForeground: ((ContactUpdate) -> Unit)? = null) {
        val repair = RepairedContactJoin(join, onForeground)
        repaired = repair
        try { client.api.sync.emit(repair.batch) } finally { repaired = null }
    }

    private val unsubscribe = client.api.sync.subscribe(Priority.FIRST) { sync ->
        val rooms = sync.syncResponse.room
        val changes = mutableListOf<ContactUpdate>()
        if (rooms == null) {
            // The SDK also receives a lazy roster repair from MatrixGroups / MatrixDirectChat.
            // Never treat arbitrary member loads as new events. Only consume proved invite -> join.
            val joins = sync.filterIsInstance<StateEvent<*>>().filter {
                (it.content as? MemberEventContent)?.membership == Membership.JOIN && it.sender.full == it.stateKey
            }
            for ((id, events) in joins.groupBy { it.roomId }) capture(id, events, null, null, changes)
        }
        for ((id, batch) in rooms?.join.orEmpty()) {
            capture(id, batch.timeline?.events.orEmpty().filterIsInstance<StateEvent<*>>(), batch.state, batch.stateAfter, changes)
        }
        for ((id, batch) in rooms?.leave.orEmpty()) {
            capture(id, batch.timeline?.events.orEmpty().filterIsInstance<StateEvent<*>>(), batch.state, batch.stateAfter, changes)
        }
        val repair = repaired
        val wakeIds = when {
            !resumed || changes.isEmpty() || client.api.sync.currentSyncState.value == SyncState.INITIAL_SYNC -> emptySet()
            rooms != null -> changes.asSequence().filter { RoomId(it.roomId) in rooms.join.orEmpty() }
                .map { it.id }.toSet()
            else -> repair?.wakeIds(sync).orEmpty()
        }
        val fresh = journal.recordNew(changes, wakeIds).orEmpty()
        // Updating the peer projection cancels the flow that started the repair. Queue the
        // proof here, before that happens. No network or proof checks run on the sync lane.
        repair?.offerFresh(sync, fresh, resumed, client.syncState.value)
        if (rooms != null) snapshots = if (resumed) emptyMap() else decisionSnapshots(rooms, fresh)
    }

    private fun decisionSnapshots(
        rooms: Sync.Response.Rooms,
        fresh: List<ContactUpdate>,
    ): Map<StateEvent<*>, ContactUpdate> {
        val decisions = fresh.filter {
            it.kind == ContactUpdateKind.FRIEND_ACCEPTED || it.kind == ContactUpdateKind.FRIEND_DECLINED
        }
        if (decisions.isEmpty()) return emptyMap()
        val result = IdentityHashMap<StateEvent<*>, ContactUpdate>()
        for (row in decisions) {
            val batch = rooms.join?.get(RoomId(row.roomId)) ?: continue
            for (state in listOfNotNull(batch.state, batch.stateAfter)) {
                state.events.orEmpty().firstOrNull { it.id.full == row.id }?.let { result[it] = row }
            }
        }
        return result
    }

    fun close() = unsubscribe()

    private suspend fun capture(
        id: RoomId,
        timeline: List<StateEvent<*>>,
        state: Sync.Response.Rooms.State?,
        after: Sync.Response.Rooms.State?,
        changes: MutableList<ContactUpdate>,
    ) {
        try {
            val live = timeline.filter { it.isRelevant() }
            val snapshots = (state?.events.orEmpty() + after?.events.orEmpty()).filter {
                it.unsigned?.replacesState != null && it.isRelevant()
            }
            if (live.isEmpty() && snapshots.isEmpty()) return
            val stored = client.room.getById(id).first() ?: return
            if (stored.membership != Membership.JOIN || !stored.encrypted) return
            val creation = client.room.getState(id, CreateEventContent::class).first() ?: return
            val encryption = client.room.getState(id, EncryptionEventContent::class).first()?.content
            val rules = client.room.getState(id, JoinRulesEventContent::class).first()?.content
            val history = client.room.getState(id, HistoryVisibilityEventContent::class).first()?.content
            val isGroup = groupPolicy(client.userId, creation.sender, creation.content, encryption, rules,
                history, invitation = false) is GroupPolicy.Accepted
            val peer = if (isGroup) null else {
                if (creation.content.type != null || creation.content.federate != false ||
                    (stored.joinedMemberCount ?: 0L) > 2L || encryption?.algorithm != EncryptionAlgorithm.Megolm ||
                    rules?.joinRule != JoinRulesEventContent.JoinRule.Invite ||
                    history?.historyVisibility != HistoryVisibilityEventContent.HistoryVisibility.JOINED
                ) return
                val direct = client.user.getAccountData(DirectEventContent::class).first()?.mappings.orEmpty()
                    .filterValues { id in it.orEmpty() }.keys
                val candidate = if (direct.isNotEmpty()) direct.singleOrNull() else {
                    val own = client.room.getState(id, MemberEventContent::class, client.userId.full).first()
                    if (own?.sender != client.userId || own.content.isDirect != true || stored.joinedMemberCount != 2L) return
                    stored.name?.heroes.orEmpty().distinct().singleOrNull { it != client.userId }
                } ?: return
                if (candidate == client.userId || candidate.domain != client.userId.domain ||
                    creation.sender != client.userId && creation.sender != candidate
                ) return
                candidate
            }
            val groupName = if (isGroup) stored.name?.explicitName
                ?: client.room.getState(id, NameEventContent::class).first()?.content?.name.orEmpty() else null
            val parser = ContactTransitions(client.userId, id, peer, groupName)
            val latest = mutableMapOf<String, StateBaseEvent<*>?>()
            suspend fun member(user: UserId): StateBaseEvent<*>? {
                if (user.full !in latest) {
                    latest[user.full] = client.room.getState(id, MemberEventContent::class, user.full).first()
                        ?: client.user.getById(id, user).first()?.event
                }
                return latest[user.full]
            }
            val previousById = (state?.events.orEmpty() + live + after?.events.orEmpty()).associateBy { it.id }
            val liveIds = live.mapTo(mutableSetOf()) { it.id }
            val unseen = snapshots.filter { it.id !in liveIds }
            val events = if (unseen.isEmpty()) live else (unseen + live).distinctBy { it.id }.sortedBy { it.originTimestamp }
            val start = changes.size
            for (event in events) {
                val replacement = event.unsigned?.replacesState
                val target = if (event.content is MemberEventContent && UserId.isValid(event.stateKey))
                    UserId(event.stateKey) else null
                val cached = if (target != null) member(target) else when (event.content) {
                    is PowerLevelsEventContent -> client.room.getState(id, PowerLevelsEventContent::class).first()
                    is AvatarEventContent -> client.room.getState(id, AvatarEventContent::class).first()
                    is NameEventContent -> client.room.getState(id, NameEventContent::class).first()
                    is TopicEventContent -> client.room.getState(id, TopicEventContent::class).first()
                    else -> null
                }
                // A gap snapshot can confirm only an exact replacement of locally known state.
                if (event.id !in liveIds && (replacement == null || replacement != cached?.id)) continue
                if (cached?.id == event.id) continue
                val previous = if (replacement == null) cached else previousById[replacement]
                    ?: cached?.takeIf { it.id == replacement }
                    ?: client.di.get<RoomTimelineStore>().get(replacement, id).first()?.event as? StateEvent<*>
                val peerJoined = peer != null && ((member(peer)?.content as? MemberEventContent)?.membership == Membership.JOIN ||
                    member(peer) == null && stored.joinedMemberCount == 2L && peer in stored.name?.heroes.orEmpty())
                val updates = parser.changes(event, previous, peerJoined) { user ->
                    val prior = if (target == user) previous?.content ?: event.unsigned?.previousContent else null
                    val current = event.content as? MemberEventContent
                    val fresh = current?.takeIf { target == user && it.membership == Membership.JOIN }
                    fresh?.displayName ?: (prior as? MemberEventContent)?.displayName
                        ?: (member(user)?.content as? MemberEventContent)?.displayName
                }
                changes += updates
                if (target != null) latest[target.full] = event
            }
            if (changes.size == start) return
            // Read the pre-sync tag once, while a departing room still exists in the SDK.
            val silent = try {
                client.room.getAccountData(id, TagEventContent::class)
                    .first()?.tags?.containsKey(MutedRoomTag) == true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                true // Keep inbox rows even when notification policy cannot be verified.
            }
            if (silent) for (index in start until changes.size) {
                changes[index] = changes[index].copy(silent = true)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A malformed room must not interrupt SDK sync or discard other rooms' events.
        }
    }

    private fun StateEvent<*>.isRelevant() = when (content) {
        is MemberEventContent, is PowerLevelsEventContent, is AvatarEventContent,
        is NameEventContent, is TopicEventContent -> true
        else -> false
    }
}
