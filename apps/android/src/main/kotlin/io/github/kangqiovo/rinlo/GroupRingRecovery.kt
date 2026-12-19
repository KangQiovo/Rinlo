package io.github.kangqiovo.rinlo

import android.content.Context
import android.os.SystemClock
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.session.AndroidMatrixSession
import io.github.kangqiovo.rinlo.session.GroupPacket
import io.github.kangqiovo.rinlo.session.GroupAloneSeconds
import io.github.kangqiovo.rinlo.session.GroupInviteLifetimeMillis
import io.github.kangqiovo.rinlo.session.GroupSeat
import io.github.kangqiovo.rinlo.session.GroupSignal
import io.github.kangqiovo.rinlo.session.GroupSignalKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

/** This synthetic local identity is used only by CallForeground to bind notification actions.
 * It is never sent over a one-to-one call lane, and contains neither SDP nor media keys. */
internal fun groupRingSignal(state: GroupSignal): RinloCallSignal =
    ringIdentity(state.call, state.seats.first(), state.video)

internal fun groupRingTarget(owner: String, self: String, device: String, room: String): String =
    noticeRoomKey(owner, listOf("group-ring-v1", self, device, room).joinToString("\u0000"))

private fun ringIdentity(call: String, host: GroupSeat, video: Boolean) = RinloCallSignal(
    call, "offer", video, partyId = noticeRoomKey("group-call-v1",
        listOf(host.user, host.device, host.tag).joinToString("\u0000")),
)

internal class ColdGroupRing(val roomId: String, val alert: IncomingAlert)

private fun DirectRoom.canRing() = group != null && membership == DirectMembership.JOINED && !muted && !isSelf

/** The host publishes a per-recipient, single-seat view to invitees. A full participant
 * announcement (including one for a sibling device) is not permission to start ringing. */
private fun GroupSignal.ringDeadline(packet: GroupPacket, self: String, now: Long): Long? {
    if (kind != GroupSignalKind.STATE || !invitedRecipient || ringSeconds !in 1..GroupAloneSeconds ||
        packet.userId == self || seats.singleOrNull() != GroupSeat(packet.userId, packet.deviceId, tag) ||
        users.isNotEmpty() || packet.sentElapsedMs > now
    ) return null
    val seconds = minOf(ringSeconds, waiting ?: ringSeconds)
    return (packet.sentElapsedMs + seconds * 1_000L).takeIf { it - now in 1L..GroupInviteLifetimeMillis }
}

/** Highest sequence wins within a batch. An END dominates reordered STATE from that exact
 * authenticated party, regardless of the order of the events within /sync. */
internal fun selectGroupRing(
    owner: String, self: String, device: String, rooms: Collection<DirectRoom>, packets: List<GroupPacket>,
    previous: IncomingAlert?, now: Long, declined: (String) -> Boolean,
): ColdGroupRing? {
    val validRooms = rooms.filter { it.canRing() }.associateBy { it.id }
    val prior = previous?.takeIf {
        it.coldOwner == owner && it.groupTarget != null && it.deadline - now in 1L..GroupInviteLifetimeMillis &&
            !declined(it.key)
    }
    val candidates = mutableMapOf<String, ColdGroupRing>()
    val revisions = mutableMapOf<String, Long>()
    if (prior != null) {
        val room = validRooms.keys.firstOrNull { groupRingTarget(owner, self, device, it) == prior.groupTarget }
        if (room != null) {
            candidates[prior.key] = ColdGroupRing(room, prior)
            revisions[prior.key] = prior.groupRevision
        }
    }
    for (packet in packets) {
        val room = packet.roomId
        if (room !in validRooms || packet.userId == self) continue
        val data = GroupSignal.decode(packet.payload) ?: continue
        val host = GroupSeat(packet.userId, packet.deviceId, data.tag)
        val ended = data.kind == GroupSignalKind.END
        if (!ended && (data.kind != GroupSignalKind.STATE || data.to.isNotEmpty() || data.seats.firstOrNull() != host)) continue
        val revision = if (ended) Long.MAX_VALUE else data.revision
        // Bind the visible media type into the consent key but retire both on a mode change.
        for (video in listOf(false, true)) {
            val key = incomingAlertKey(owner, room, ringIdentity(data.call, host, video))
            if (revision <= (revisions[key] ?: 0L)) continue
            revisions[key] = revision
            candidates.remove(key)
            if (ended || video != data.video || declined(key)) continue
            val deadline = data.ringDeadline(packet, self, now) ?: continue
            val until = if (prior?.key == key) minOf(deadline, prior.deadline) else deadline
            candidates[key] = ColdGroupRing(room, IncomingAlert(key, video, until, owner,
                groupRingTarget(owner, self, device, room), revision,
                alternateGroupKey = incomingAlertKey(owner, room, ringIdentity(data.call, host, !video))))
        }
    }
    return prior?.let { candidates[it.key] } ?: candidates.values.maxByOrNull { it.alert.deadline }
}

/** The worker / continuity service has exclusive ownership of this already-synchronized client. */
internal suspend fun coldGroupInvitation(
    context: Context, session: AndroidMatrixSession, request: WakeRequest, auth: WakeAuthorization,
): ColdGroupRing? {
    if (!auth.runIfCurrent {}) return null
    return resolveGroupInvitation(request, auth, previousGroupAlert(context, request.account.namespace),
        session::groupInvitationRooms, session::drainGroupInvitations) { IncomingAlert.declined(context, it) }
}

/** Draining consumes the Olm batch and records replay receipts. A timed-out room
 * lookup must leave it available for the next check by this session. */
internal suspend fun resolveGroupInvitation(
    request: WakeRequest, auth: WakeAuthorization, previous: IncomingAlert?,
    readRooms: suspend (ringing: Boolean) -> List<DirectRoom>?,
    consume: suspend () -> List<GroupPacket>, declined: (String) -> Boolean,
): ColdGroupRing? {
    val rooms = readRooms(previous != null) ?: return null
    currentCoroutineContext().ensureActive()
    if (!auth.runIfCurrent {}) return null
    val packets = consume()
    if (!auth.runIfCurrent {}) return null
    val account = request.account
    return selectGroupRing(account.namespace, account.identity.userId, account.identity.deviceId, rooms, packets,
        previous, SystemClock.elapsedRealtime(), declined)
}

/** Application main thread only. No previous state packet or pickup consent is persisted.
 * A user tap survives closing a worker's SDK, but only a fresh reply can authorize pickup. */
internal object GroupRingHandoff {
    class Pending(val alert: IncomingAlert, val answer: Boolean) {
        val challenge = callToken()
        var requested = false
        var confirmed = false
    }
    var pending: Pending? = null
        private set

    fun replace(alert: IncomingAlert?, answer: Boolean) {
        pending = alert?.takeIf { it.current() && it.groupTarget != null && it.coldOwner != null }
            ?.let { Pending(it, answer) }
    }

    fun prepare(app: Context, owner: String) {
        val existing = pending?.alert
        if (existing != null && existing.coldOwner == owner && existing.current()) return
        replace(previousGroupAlert(app, owner), answer = false)
    }

    fun clear(item: Pending) {
        if (pending === item) pending = null
    }

    fun takeConfirmedAnswer(key: String): Boolean {
        val item = pending ?: return false
        if (!item.confirmed || item.alert.key != key) return false
        clear(item)
        return item.answer && item.alert.current() && !DebugServices.blocked
    }
}

internal class GroupRingRecovery(
    private val app: Context, private val scope: CoroutineScope, private val owner: String,
    private val self: String, private val device: String,
    private val sendProbe: suspend (String, String) -> Unit,
) {
    constructor(
        app: Context, scope: CoroutineScope, owner: String, self: String,
        session: AndroidMatrixSession, device: String,
    ) : this(app, scope, owner, self, device, { room, challenge ->
        val roster = session.observeGroupMembers(room).first {
            it?.joinedSelf(self) != null && it.members.any { member ->
                member.userId != self && member.membership == DirectMembership.JOINED
            }
        }
        if (roster != null) {
            val recipients = roster.members.filter { it.userId != self && it.membership == DirectMembership.JOINED }
                .associate { it.userId to null }
            val body = GroupSignal(GroupSignalKind.PROBE, callToken(), challenge).encode()
            session.sendGroupPacket(room, recipients, body)
        }
    })

    private var probe: Job? = null
    private var target: String? = null
    private var closed = false

    private fun pending(): GroupRingHandoff.Pending? {
        val item = GroupRingHandoff.pending ?: return null
        if (closed || item.alert.coldOwner != owner) return null
        if (DebugServices.blocked || !item.alert.current() || IncomingAlert.declined(app, item.alert.key)) {
            GroupRingHandoff.clear(item)
            return null
        }
        return item
    }

    fun validate(rooms: Collection<DirectRoom>) {
        val item = pending() ?: return
        val room = rooms.firstOrNull { groupRingTarget(owner, self, device, it.id) == item.alert.groupTarget }
        if (room == null || !room.canRing()) {
            if (room != null || target != null) {
                probe?.cancel()
                GroupRingHandoff.clear(item)
            }
            return
        }
        if (target == room.id && probe?.isActive == true) return
        target = room.id
        probe = scope.launch {
            try {
                withTimeoutOrNull((item.alert.deadline - SystemClock.elapsedRealtime()).coerceAtMost(12_000L)) {
                    repeat(3) {
                        if (pending() !== item || item.confirmed) return@withTimeoutOrNull
                        item.requested = true
                        sendProbe(room.id, item.challenge)
                        delay(2_500L)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Never apply a previous answer after a failed probe or a changed login.
            } finally {
                GroupRingHandoff.clear(item)
            }
        }
    }

    fun allow(packet: GroupPacket, data: GroupSignal): Boolean {
        val item = pending() ?: return !closed
        if (item.alert.groupTarget != groupRingTarget(owner, self, device, packet.roomId)) return true
        if (!item.requested || target != packet.roomId || data.to != item.challenge ||
            data.revision <= item.alert.groupRevision || data.seats.firstOrNull() !=
            GroupSeat(packet.userId, packet.deviceId, data.tag) ||
            incomingAlertKey(owner, packet.roomId, groupRingSignal(data)) != item.alert.key
        ) return false
        item.confirmed = data.ringDeadline(packet, self, SystemClock.elapsedRealtime()) != null
        // GroupCalls handles allow -> maybeRing -> takeAnswer synchronously. If the UI is busy,
        // do not transfer the tap to a later broadcast or different call.
        scope.launch {
            yield()
            GroupRingHandoff.clear(item)
            probe?.cancel()
        }
        return true
    }

    fun close() {
        pending()?.let(GroupRingHandoff::clear)
        closed = true
        probe?.cancel()
    }
}
