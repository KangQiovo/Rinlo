package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.room
import de.connect2x.trixnity.client.store.Room
import de.connect2x.trixnity.client.store.RoomUser
import de.connect2x.trixnity.client.store.joinedMemberCount
import de.connect2x.trixnity.client.user
import de.connect2x.trixnity.clientserverapi.client.SyncState
import de.connect2x.trixnity.clientserverapi.client.SyncEvents
import de.connect2x.trixnity.clientserverapi.client.getStateEvent
import de.connect2x.trixnity.clientserverapi.model.room.CreateRoom
import de.connect2x.trixnity.clientserverapi.model.sync.Sync
import de.connect2x.trixnity.core.MatrixServerException
import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.events.m.room.PinnedEventsEventContent
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.events.EventType
import de.connect2x.trixnity.core.model.events.ClientEvent.RoomEvent.StateEvent
import de.connect2x.trixnity.core.model.events.ClientEvent.StateBaseEvent
import de.connect2x.trixnity.core.model.events.InitialStateEvent
import de.connect2x.trixnity.core.model.events.m.room.AvatarEventContent
import de.connect2x.trixnity.core.model.events.m.room.CreateEventContent
import de.connect2x.trixnity.core.model.events.m.room.EncryptionEventContent
import de.connect2x.trixnity.core.model.events.m.room.HistoryVisibilityEventContent
import de.connect2x.trixnity.core.model.events.m.room.JoinRulesEventContent
import de.connect2x.trixnity.core.model.events.m.room.MemberEventContent
import de.connect2x.trixnity.core.model.events.m.room.Membership
import de.connect2x.trixnity.core.model.events.m.room.NameEventContent
import de.connect2x.trixnity.core.model.events.m.room.PowerLevelsEventContent
import de.connect2x.trixnity.core.model.events.m.room.TombstoneEventContent
import de.connect2x.trixnity.core.model.keys.EncryptionAlgorithm
import io.github.kangqiovo.rinlo.chat.DirectChatFailure
import io.github.kangqiovo.rinlo.chat.DirectChatFailureReason
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.chat.GroupMember
import io.github.kangqiovo.rinlo.chat.GroupRole
import io.github.kangqiovo.rinlo.chat.GroupRoomSummary
import io.github.kangqiovo.rinlo.chat.GroupRoster
import io.github.kangqiovo.rinlo.chat.isValidGroupName
import io.github.kangqiovo.rinlo.chat.normalizeGroupNickname
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal val RINLO_GROUP_ROOM_TYPE = CreateEventContent.RoomType.Unknown("io.github.kangqiovo.rinlo.group")

private const val GROUP_ROOM_VERSION = "12"
private const val ADMIN_LEVEL = 50L

internal sealed interface GroupPolicy {
    data object Pending : GroupPolicy
    data object Incompatible : GroupPolicy
    data class Accepted(val creator: UserId) : GroupPolicy
}

/** Only an invitation may omit history visibility. A missing value never grants joined-room access. */
internal fun groupPolicy(
    ownId: UserId,
    creator: UserId?,
    create: CreateEventContent?,
    encryption: EncryptionEventContent?,
    rules: JoinRulesEventContent?,
    history: HistoryVisibilityEventContent?,
    invitation: Boolean,
): GroupPolicy {
    if (creator == null || create == null || encryption == null || rules == null || !invitation && history == null) {
        return GroupPolicy.Pending
    }
    if (create.type != RINLO_GROUP_ROOM_TYPE || create.federate != false || create.roomVersion != GROUP_ROOM_VERSION ||
        !create.additionalCreators.isNullOrEmpty() || creator.domain != ownId.domain ||
        encryption.algorithm != EncryptionAlgorithm.Megolm || rules.joinRule != JoinRulesEventContent.JoinRule.Invite ||
        history != null && history.historyVisibility != HistoryVisibilityEventContent.HistoryVisibility.JOINED
    ) return GroupPolicy.Incompatible
    return GroupPolicy.Accepted(creator)
}

/** Opening a group offline must not leave it with just the lazy member cache after reconnecting. */
internal fun Flow<GroupRoster>.refreshMissingProfiles(
    sync: Flow<SyncState>,
    loadMissing: suspend () -> Unit,
): Flow<GroupRoster> {
    val connections = sync.map { it == SyncState.RUNNING }.distinctUntilChanged().onEach { online ->
        if (online) try {
            loadMissing()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep rendering SDK updates. The next connection or reopening the group can retry.
        }
    }
    return combine(this, connections) { roster, _ -> roster }.distinctUntilChanged()
}

internal fun StateEvent<*>.isGroupHistoryFor(id: RoomId, self: UserId): Boolean =
    roomId == id && stateKey.isEmpty() && sender.domain == self.domain &&
        unsigned?.redactedBecause == null && content is HistoryVisibilityEventContent

private fun StateBaseEvent<MemberEventContent>.isOwnGroupInvite(room: RoomId, self: UserId): Boolean =
    stateKey == self.full && sender.domain == self.domain && sender != self &&
        content.membership == Membership.INVITE && content.isDirect != true &&
        unsigned?.redactedBecause == null && (this !is StateEvent<*> || roomId == room)

internal fun StateEvent<*>.joinsAfterInvite(
    room: RoomId, self: UserId, invite: StateBaseEvent<MemberEventContent>,
): Boolean {
    if (!invite.isOwnGroupInvite(room, self) || !confirmsGroupJoin(room, self, id) ||
        (content as? MemberEventContent)?.isDirect == true
    ) return false
    // Stripped invitations have no event ID or server timestamp.
    return invite !is StateEvent<*> || (originTimestamp >= invite.originTimestamp && id != invite.id &&
        (unsigned?.replacesState == null || unsigned?.replacesState == invite.id))
}

@OptIn(ExperimentalCoroutinesApi::class)
internal class MatrixGroups(private val sdk: MatrixClient, private val active: () -> Boolean = { true }) {
    private val memberRefresh = Mutex()
    private val pendingRosterReads = InviteReadCooldown()
    private val policyRefresh = Mutex()
    // Only current authoritative group state can designate an announcement author.
    private val owners = java.util.concurrent.ConcurrentHashMap<RoomId, UserId>()
    fun isOwner(id: RoomId, sender: UserId) = owners[id] == sender
    fun room(room: Room): Flow<DirectRoom?> = access(room).map { access ->
        access?.let {
            DirectRoom(
                id = room.roomId.full,
                peerId = "",
                label = room.name?.explicitName.orEmpty(),
                membership = if (it.inviter == null) DirectMembership.JOINED else DirectMembership.INVITED,
                lastActivityAt = room.lastRelevantEventTimestamp?.toEpochMilliseconds(),
                peerAvatarUrl = room.avatarUrl,
                peerProfileKnown = true,
                group = GroupRoomSummary(room.joinedMemberCount?.toInt(), it.role(sdk.userId), it.inviter?.full),
            )
        }
    }

    suspend fun create(name: String, invited: Set<String>, accepted: Set<String>): String {
        val title = validGroupName(name)
        if (invited.isEmpty() || invited.any { it !in accepted }) groupFailure(DirectChatFailureReason.INVALID_CONTACT)
        val peers = invited.mapTo(mutableSetOf(), ::peer)
        sdk.syncState.first { it == SyncState.RUNNING }
        return sdk.api.room.createRoom(
            name = title,
            roomVersion = GROUP_ROOM_VERSION,
            invite = peers,
            isDirect = false,
            preset = CreateRoom.Request.Preset.PRIVATE,
            creationContent = CreateEventContent(federate = false, type = RINLO_GROUP_ROOM_TYPE),
            initialState = listOf(
                InitialStateEvent(EncryptionEventContent(), stateKey = ""),
                InitialStateEvent(
                    HistoryVisibilityEventContent(HistoryVisibilityEventContent.HistoryVisibility.JOINED),
                    stateKey = "",
                ),
            ),
            powerLevelContentOverride = PowerLevelsEventContent(
                invite = ADMIN_LEVEL,
                kick = ADMIN_LEVEL,
                events = mapOf(
                    EventType(PowerLevelsEventContent::class, "m.room.power_levels") to 100L,
                    EventType(EncryptionEventContent::class, "m.room.encryption") to 100L,
                    EventType(JoinRulesEventContent::class, "m.room.join_rules") to 100L,
                    EventType(HistoryVisibilityEventContent::class, "m.room.history_visibility") to 100L,
                    EventType(TombstoneEventContent::class, "m.room.tombstone") to 150L,
                ),
            ),
        ).getOrThrow().full
    }

    fun roster(roomId: RoomId): Flow<GroupRoster?> = roomAccess(roomId).flatMapLatest { access ->
        if (access == null || access.inviter != null) flowOf(null)
        else sdk.user.getAll(roomId).flatMapLatest { users ->
            val streams = users.values
            if (streams.isEmpty()) flowOf(emptyList<RoomUser?>()) else combine(streams) { it.toList() }
        }.map { users ->
            access.profileRoster(roomId, sdk.userId, users)
        }.refreshMissingProfiles(sdk.syncState) {
            val room = sdk.room.getById(roomId).first()
            if (room != null && room.membership == Membership.JOIN && !room.membersLoaded) {
                sdk.user.loadMembers(roomId, wait = false)
            }
        }
    }.distinctUntilChanged().let { cached ->
        combine(cached, sdk.room.getById(roomId).map { it?.joinedMemberCount }.distinctUntilChanged(),
            sdk.syncState.map { it == SyncState.RUNNING }.distinctUntilChanged()) { roster, joined, running ->
            val readDelay = if (running && roster != null && joined != null &&
                roster.members.any { it.membership == DirectMembership.INVITED }
            ) {
                val known = roster.members.count { it.membership == DirectMembership.JOINED }.toLong()
                when {
                    known < joined -> 700L
                    known == joined -> 2_500L // The member and summary may both be stale.
                    else -> null
                }
            } else null
            roster to readDelay
        }.distinctUntilChanged().transformLatest { (roster, readDelay) ->
            emit(roster)
            if (readDelay != null) {
                delay(readDelay)
                reconcileInvites(roomId)
            }
        }.distinctUntilChanged()
    }.combine(sdk.room.getState(roomId, PinnedEventsEventContent::class)) { roster, pins ->
        if (pins == null || pins.unsigned?.redactedBecause != null) roster
        else roster?.copy(highlights = pins.content.pinned.mapTo(mutableSetOf()) { it.full })
    }

    /** Only pin identifiers. A reader still has to decrypt each original event. */
    suspend fun setHighlight(roomId: RoomId, event: EventId, enabled: Boolean) {
        val access = requireJoined(roomId)
        if (access.role(sdk.userId) == GroupRole.MEMBER) groupFailure(DirectChatFailureReason.OPERATION_FAILED)
        val old = sdk.room.getState(roomId, PinnedEventsEventContent::class).first()
        val current = sdk.api.room.getStateEvent<PinnedEventsEventContent>(roomId, "").getOrElse { failure ->
            if (failure is MatrixServerException && failure.statusCode.value == 404 && old == null) null else throw failure
        }
        if (current?.id != old?.id || (current != null &&
            (current.roomId != roomId || current.stateKey != "" || current.unsigned?.redactedBecause != null))
        ) groupFailure(DirectChatFailureReason.CHAT_NOT_READY)
        val content = current?.content ?: PinnedEventsEventContent(pinned = emptyList())
        if ((event in content.pinned) == enabled) return
        val next = if (enabled) content.pinned + event else content.pinned.filterNot { it == event }
        sdk.api.room.sendStateEvent(roomId, content.copy(pinned = next)).getOrThrow()
    }

    // Trixnity skips loadMembers once membersLoaded is true. A rejoin can then leave an
    // older invite in the user index. Reconcile only that discrepancy via the same SDK
    // event path used for lazy loading, never by editing stores or fabricating a join.
    private suspend fun reconcileInvites(roomId: RoomId) {
        try {
            withTimeoutOrNull(6_000) {
                memberRefresh.withLock {
                    val room = sdk.room.getById(roomId).first() ?: return@withLock
                    val count = room.joinedMemberCount ?: return@withLock
                    if (!room.membersLoaded || room.membership != Membership.JOIN || sdk.syncState.value != SyncState.RUNNING ||
                        access(room).first()?.takeIf { it.inviter == null } == null) return@withLock
                    val users = sdk.user.getAll(roomId).first().values.mapNotNull { it.first() }
                    val joined = users.filter { it.event.content.membership == Membership.JOIN }.map { it.userId.full }.toSet()
                    if (sdk.userId.full !in joined || joined.size > count) return@withLock
                    val invites = users.filter { it.event.content.membership == Membership.INVITE }
                        .associateBy { it.userId.full }
                    if (invites.isEmpty()) return@withLock
                    val staleCount = joined.size.toLong() == count
                    if (staleCount) {
                        val events = invites.values.mapNotNullTo(mutableSetOf()) { (it.event as? StateEvent<*>)?.id }
                        if (!pendingRosterReads.claim(roomId, events)) return@withLock
                    }
                    val current = sdk.api.room.getMembers(roomId, membership = Membership.JOIN).getOrThrow()
                    val returned = current.mapTo(mutableSetOf()) { it.stateKey }
                    if (returned.size != current.size || !returned.containsAll(joined) ||
                        (!staleCount && current.size.toLong() != count) ||
                        (staleCount && !invites.keys.containsAll(returned - joined)) ||
                        current.any { it.roomId != roomId || it.content.membership != Membership.JOIN ||
                            it.stateKey != it.sender.full || it.sender.domain != sdk.userId.domain ||
                            it.unsigned?.redactedBecause != null }) return@withLock
                    val confirmed = current.filter { event ->
                        val pending = invites[event.stateKey] ?: return@filter false
                        val prior = pending.event as? StateEvent<*> ?: return@filter false
                        val state = sdk.room.getState(roomId, MemberEventContent::class, event.stateKey).first()
                            as? StateEvent<*>
                        event.joinsAfterInvite(roomId, pending.userId, pending.event) &&
                            (state == null || state.id == prior.id || state.id == event.id) &&
                            sdk.user.getById(roomId, pending.userId).first()?.event == prior
                    }
                    if (confirmed.isNotEmpty() && (!staleCount || confirmed.size == returned.size - joined.size) &&
                        active() && sdk.syncState.value == SyncState.RUNNING &&
                        roomAccess(roomId).first()?.takeIf { it.inviter == null } != null &&
                        sdk.room.getById(roomId).first()?.joinedMemberCount == count) {
                        sdk.api.sync.emit(SyncEvents(Sync.Response(""), confirmed))
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A network error leaves SDK membership untouched. Reopening or reconnecting can retry.
        }
    }

    suspend fun invite(roomId: RoomId, userId: String, accepted: Set<String>): Boolean {
        if (userId !in accepted) groupFailure(DirectChatFailureReason.INVALID_CONTACT)
        val access = requireJoined(roomId)
        if (!access.canInvite(sdk.userId)) groupFailure(DirectChatFailureReason.OPERATION_FAILED)
        val target = peer(userId)
        val membership = sdk.user.getById(roomId, target).first()?.event?.content?.membership
        if (membership in setOf(Membership.JOIN, Membership.INVITE)) return false
        sdk.api.room.inviteUser(roomId, target).getOrThrow()
        return true
    }

    suspend fun remove(roomId: RoomId, userId: String) {
        val target = peer(userId)
        val access = requireJoined(roomId)
        // Kicking does not clear a Matrix power grant. Revoke it before removing a moderator.
        if (!access.canRemove(sdk.userId) || access.matrixCreator == target || access.role(target) != GroupRole.MEMBER ||
            access.power(sdk.userId) <= access.power(target)
        ) {
            groupFailure(DirectChatFailureReason.OPERATION_FAILED)
        }
        // A kick would also cancel a pending invitation. Require the same joined
        // membership in our current roster and on the server before sending it.
        val joined = sdk.user.getById(roomId, target).first()?.event
        if (joined?.id == null || joined.stateKey != target.full || joined.unsigned?.redactedBecause != null ||
            joined.content.membership != Membership.JOIN
        ) groupFailure(DirectChatFailureReason.INVALID_CONTACT)
        val remote = sdk.api.room.getStateEvent<MemberEventContent>(roomId, target.full).getOrThrow()
        if (remote !is StateEvent<*> || remote.roomId != roomId || remote.stateKey != target.full ||
            remote.id != joined.id || remote.content.membership != Membership.JOIN ||
            remote.unsigned?.redactedBecause != null ||
            sdk.user.getById(roomId, target).first()?.event?.id != joined.id
        ) groupFailure(DirectChatFailureReason.INVALID_CONTACT)
        sdk.api.room.kickUser(roomId, target).getOrThrow()
    }

    suspend fun rename(roomId: RoomId, title: String) {
        val name = validGroupName(title)
        val access = requireJoined(roomId)
        if (!access.canRename(sdk.userId)) groupFailure(DirectChatFailureReason.OPERATION_FAILED)
        sdk.api.room.sendStateEvent(roomId, NameEventContent(name = name)).getOrThrow()
    }

    suspend fun setOwnNickname(roomId: RoomId, raw: String, previousName: String) {
        val name = normalizeGroupNickname(raw) ?: groupFailure(DirectChatFailureReason.INVALID_MESSAGE)
        requireJoined(roomId)
        val self = sdk.userId
        val known = sdk.user.getById(roomId, self).first()?.event
        if (known?.id == null || known.sender != self || known.stateKey != self.full ||
            known.unsigned?.redactedBecause != null || known.content.membership != Membership.JOIN
        ) groupFailure(DirectChatFailureReason.CHAT_NOT_READY)

        // m.room.member replaces the whole room profile. Refuse a stale edit after another
        // device changes that profile or leaves. Never use the global /profile endpoint.
        val latest = sdk.api.room.getStateEvent<MemberEventContent>(roomId, self.full).getOrThrow()
        val profile = latest.content
        if (latest !is StateEvent<*> || latest.roomId != roomId || latest.sender != self ||
            latest.stateKey != self.full || latest.id != known.id || latest.unsigned?.redactedBecause != null ||
            profile.membership != Membership.JOIN || profile.roomDisplayName(self) != previousName ||
            roomAccess(roomId).first()?.takeIf { it.inviter == null } == null ||
            sdk.user.getById(roomId, self).first()?.event?.id != latest.id
        ) groupFailure(DirectChatFailureReason.CHAT_NOT_READY)
        if (name != previousName) {
            sdk.api.room.sendStateEvent(roomId, profile.copy(displayName = name), self.full).getOrThrow()
        }
    }

    suspend fun changeAvatar(roomId: RoomId, jpeg: ByteArray?) {
        if (!requireJoined(roomId).canChangeAvatar(sdk.userId)) groupFailure(DirectChatFailureReason.OPERATION_FAILED)
        val location = jpeg?.let { MatrixProfileAvatar(sdk.api, sdk.userId).upload(it) }
        sdk.api.room.sendStateEvent(roomId, AvatarEventContent(url = location)).getOrThrow()
    }

    suspend fun leave(roomId: RoomId) {
        val current = requireJoined(roomId)
        if (current.levels == null || current.role(sdk.userId) == GroupRole.OWNER) {
            groupFailure(DirectChatFailureReason.OPERATION_FAILED)
        }
        sdk.api.room.leaveRoom(roomId).getOrThrow()
    }

    suspend fun requireJoined(roomId: RoomId): GroupAccess {
        val access = roomAccess(roomId).first()?.takeIf { it.inviter == null }
            ?: groupFailure(DirectChatFailureReason.CHAT_NOT_READY)
        if (sdk.room.getById(roomId).first()?.membersLoaded != true) sdk.user.loadMembers(roomId)
        val members = sdk.user.getAll(roomId).first().values.mapNotNull { it.first() }
            .filter { it.event.content.membership in setOf(Membership.JOIN, Membership.INVITE) }
        if (members.none { it.userId == sdk.userId && it.event.content.membership == Membership.JOIN } ||
            members.any { it.userId.domain != sdk.userId.domain }
        ) groupFailure(DirectChatFailureReason.CHAT_NOT_READY)
        return access
    }

    private fun roomAccess(roomId: RoomId): Flow<GroupAccess?> =
        sdk.room.getById(roomId).distinctUntilChanged().flatMapLatest { room ->
            if (room == null) flowOf(null) else access(room)
        }.distinctUntilChanged()

    private fun policy(id: RoomId, invitation: Boolean): Flow<GroupPolicy> =
        combine(
            sdk.room.getState(id, CreateEventContent::class),
            sdk.room.getState(id, EncryptionEventContent::class),
            sdk.room.getState(id, JoinRulesEventContent::class),
            sdk.room.getState(id, HistoryVisibilityEventContent::class),
            if (invitation) flowOf(null) else sdk.room.getState(id, MemberEventContent::class, sdk.userId.full),
        ) { create, encryption, join, history, own ->
            val status = groupPolicy(sdk.userId, create?.sender, create?.content, encryption?.content, join?.content,
                history?.content, invitation)
            // Only consider a repair for a known encrypted Rinlo group. The invitation check
            // permits missing visibility here, never for the joined policy returned to callers.
            val repair = own?.takeIf {
                (it.isOwnGroupInvite(id, sdk.userId) || history == null && it is StateEvent<*> &&
                    it.confirmsGroupJoin(id, sdk.userId, it.id)) &&
                    groupPolicy(sdk.userId, create?.sender, create?.content, encryption?.content, join?.content,
                        history?.content, invitation = true) is GroupPolicy.Accepted
            }
            status to repair
        }.distinctUntilChanged().flatMapLatest { (status, repair) ->
            if (repair == null) flowOf(status)
            else flow {
                emit(status)
                // State events and the Room row are written at different sync priorities.
                combine(sdk.syncState, sdk.room.getById(id)) { sync, room ->
                    sync == SyncState.RUNNING && room?.roomId == id && room.encrypted &&
                        room.membership == Membership.JOIN
                }.distinctUntilChanged().collect { ready ->
                    if (ready) {
                        delay(350) // Give the normal incremental sync priority.
                        recoverJoinState(id, repair)
                    }
                }
            }
        }

    private suspend fun recoverJoinState(id: RoomId, expected: StateBaseEvent<MemberEventContent>) {
        val memberMissing = expected.content.membership == Membership.INVITE
        suspend fun stillMissing(): Boolean {
            if (!active() || sdk.syncState.value != SyncState.RUNNING) return false
            val room = sdk.room.getById(id).first() ?: return false
            if (room.roomId != id || !room.encrypted || room.membership != Membership.JOIN) return false
            val own = sdk.room.getState(id, MemberEventContent::class, sdk.userId.full).first()
            return own == expected && (memberMissing ||
                sdk.room.getState(id, HistoryVisibilityEventContent::class).first() == null)
        }
        try {
            policyRefresh.withLock {
                // An in-flight sync batch may hold the SDK emitter through the first deadline.
                // Retry once on that timeout only, within the caller's existing join budget.
                repeat(2) {
                    val finished = withTimeoutOrNull(4_000) {
                        if (!stillMissing()) return@withTimeoutOrNull true
                        val event = if (memberMissing) {
                            sdk.api.room.getStateEvent<MemberEventContent>(id, sdk.userId.full).getOrThrow()
                                .takeIf { it is StateEvent<*> && it.joinsAfterInvite(id, sdk.userId, expected) }
                        } else {
                            sdk.api.room.getStateEvent<HistoryVisibilityEventContent>(id, "").getOrThrow()
                                .takeIf { it is StateEvent<*> && it.isGroupHistoryFor(id, sdk.userId) }
                        }
                        if (event is StateEvent<*> && stillMissing()) {
                            sdk.api.sync.emit(SyncEvents(Sync.Response(""), listOf(event)))
                        }
                        true
                    }
                    if (finished != null) return@withLock
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Stay pending. Reopening or a new connection retries through the same observer.
        }
    }

    /** A successful join response does not prove that the full room policy is supported.
     * Joining is account-wide. An automatic leave here could undo another device's valid join. */
    suspend fun confirmGroupJoin(id: RoomId) {
        val verdict = withTimeoutOrNull(8_000) {
            combine(
                sdk.room.getById(id),
                sdk.room.getState(id, MemberEventContent::class, sdk.userId.full),
                policy(id, invitation = false),
            ) { room, own, status ->
                if (room?.membership == Membership.JOIN && room.encrypted &&
                    own?.content?.membership == Membership.JOIN && own.stateKey == sdk.userId.full &&
                    own.sender == sdk.userId && own.unsigned?.redactedBecause == null
                ) status else GroupPolicy.Pending
            }.first { it != GroupPolicy.Pending }
        }
        when (verdict) {
            is GroupPolicy.Accepted -> Unit
            GroupPolicy.Incompatible -> groupFailure(DirectChatFailureReason.UNSUPPORTED_ENCRYPTION)
            GroupPolicy.Pending, null -> groupFailure(DirectChatFailureReason.CHAT_NOT_READY)
        }
    }

    private fun access(room: Room): Flow<GroupAccess?> {
        if (!room.encrypted || room.membership !in setOf(Membership.JOIN, Membership.INVITE)) return flowOf(null)
        val id = room.roomId
        return combine(
            policy(id, invitation = room.membership == Membership.INVITE),
            sdk.room.getState(id, MemberEventContent::class, sdk.userId.full),
            sdk.room.getState(id, PowerLevelsEventContent::class),
        ) { status, membership, levels ->
            val creator = (status as? GroupPolicy.Accepted)?.creator
            val owner = creator?.let { levels?.content.groupOwner(it) }
            if (room.membership == Membership.JOIN) {
                if (owner != null && levels != null) owners[id] = owner else owners.remove(id)
            }
            if (owner == null || creator == null) null
            else when (room.membership) {
                Membership.JOIN -> GroupAccess(owner, null, levels?.content, creator).takeIf {
                    membership == null || membership.content.membership == Membership.JOIN
                }
                Membership.INVITE -> {
                    val inviter = membership?.sender?.takeIf {
                        membership.content.membership == Membership.INVITE &&
                            membership.content.isDirect != true && it.domain == sdk.userId.domain
                    }
                    inviter?.let { GroupAccess(owner, it, levels?.content, creator) }
                }
                else -> null
            }
        }.distinctUntilChanged()
    }

    private fun peer(raw: String): UserId {
        if (!UserId.isValid(raw)) groupFailure(DirectChatFailureReason.INVALID_CONTACT)
        return UserId(raw).takeIf { it != sdk.userId && it.domain == sdk.userId.domain }
            ?: groupFailure(DirectChatFailureReason.INVALID_CONTACT)
    }
}

internal const val OWNER_MARKER = "io.github.kangqiovo.rinlo.owner"
internal const val CLOSED_MARKER = "io.github.kangqiovo.rinlo.closed"

internal fun PowerLevelsEventContent?.groupOwner(creator: UserId): UserId? {
    val marks = this?.events.orEmpty()
    if (marks.keys.any { it.name == CLOSED_MARKER }) return null
    val delegated = marks.entries.firstOrNull { it.key.name == OWNER_MARKER } ?: return creator
    if (delegated.value != 100L) return null
    return this?.users.orEmpty().entries.singleOrNull { it.value == 100L }?.key?.takeIf {
        it != creator && it.domain == creator.domain && it.localpart != "conduit"
    }
}

internal data class GroupAccess(
    val ownerId: UserId, val inviter: UserId?, val levels: PowerLevelsEventContent?,
    val matrixCreator: UserId = ownerId,
) {
    fun power(user: UserId): Long =
        if (user == ownerId) Long.MAX_VALUE else levels?.users?.get(user) ?: levels?.usersDefault ?: 0

    fun role(user: UserId): GroupRole = when {
        user == ownerId -> GroupRole.OWNER
        (levels?.users?.get(user) ?: 0L) >= ADMIN_LEVEL -> GroupRole.ADMIN
        else -> GroupRole.MEMBER
    }

    fun canInvite(user: UserId) = mayModerate(user, levels?.invite)
    fun canRemove(user: UserId) = mayModerate(user, levels?.kick)
    fun canRename(user: UserId) = mayModerate(
        user, levels?.events?.entries?.firstOrNull { it.key.name == "m.room.name" }?.value ?: levels?.stateDefault,
    )
    fun canChangeAvatar(user: UserId) = mayModerate(
        user, levels?.events?.entries?.firstOrNull { it.key.name == "m.room.avatar" }?.value ?: levels?.stateDefault,
    )

    private fun mayModerate(user: UserId, threshold: Long?) =
        inviter == null && threshold != null && role(user) != GroupRole.MEMBER && power(user) >= threshold
}

private fun MemberEventContent.roomDisplayName(user: UserId) =
    displayName?.takeIf(String::isNotBlank) ?: user.localpart

internal fun GroupAccess.profileRoster(roomId: RoomId, owner: UserId, users: List<RoomUser?>): GroupRoster {
    val participants = users.filterNotNull().mapNotNull { item ->
        val content = item.event.content
        val membership = when (content.membership) {
            Membership.JOIN -> DirectMembership.JOINED
            Membership.INVITE -> DirectMembership.INVITED
            else -> return@mapNotNull null
        }
        GroupMember(
            userId = item.userId.full,
            // RoomUser.name may append the full Matrix ID to disambiguate duplicate names.
            displayName = content.roomDisplayName(item.userId),
            avatarUrl = content.avatarUrl,
            role = role(item.userId),
            membership = membership,
            powerLevel = power(item.userId),
            immutableCreator = item.userId == matrixCreator,
        )
    }.sortedWith(compareBy<GroupMember> { it.role }.thenBy { it.membership != DirectMembership.JOINED }
        .thenBy { it.displayName }.thenBy { it.userId })
    return GroupRoster(
        roomId = roomId.full, members = participants,
        ownRole = role(owner),
        canInvite = canInvite(owner),
        canRemove = canRemove(owner),
        canRename = canRename(owner),
        canChangeAvatar = canChangeAvatar(owner),
        membersMuted = levels.groupMembersMuted(),
    )
}

private fun validGroupName(raw: String): String {
    val title = raw.trim()
    if (!isValidGroupName(title)) {
        groupFailure(DirectChatFailureReason.INVALID_MESSAGE)
    }
    return title
}

private fun groupFailure(reason: DirectChatFailureReason): Nothing = throw DirectChatFailure(reason)
