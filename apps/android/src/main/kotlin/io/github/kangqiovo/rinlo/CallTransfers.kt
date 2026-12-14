package io.github.kangqiovo.rinlo

import android.os.SystemClock
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.session.CallDeviceDelivery
import io.github.kangqiovo.rinlo.session.CallDeviceMove
import io.github.kangqiovo.rinlo.session.GroupPacket
import io.github.kangqiovo.rinlo.session.GroupSignal
import io.github.kangqiovo.rinlo.session.MoveStep
import io.github.kangqiovo.rinlo.session.RinloCallSignal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal data class MoveCall(
    val room: String, val id: String, val video: Boolean, val elapsedMs: Long, val muted: Boolean,
    val peers: Map<String, String>, val groupState: GroupSignal? = null, val camera: Boolean = false,
) {
    override fun toString() = "MoveCall(redacted)"
}

internal class CallPickup(
    val room: DirectRoom, val old: String, val request: CallDeviceMove,
    val connected: () -> Unit, val cancelled: () -> Unit,
    val send: suspend (MoveStep, GroupSignal) -> Boolean,
)

internal class MovingPeer(
    val packet: GroupPacket, val request: CallDeviceMove, val connected: () -> Unit, val cancelled: () -> Unit,
    val send: suspend (MoveStep, GroupSignal) -> Boolean,
)

internal enum class MovePrompt { ASK, WAIT, INVITED, JOINING, FAILED }
internal class MoveDialog(val step: MovePrompt, val name: String = "", val video: Boolean = false)

/** One live operation per login. The old media graph remains authoritative until the replacement
 * and every connected endpoint have separately confirmed DTLS. No RTC credentials are copied. */
internal class CallTransfers(
    private val scope: CoroutineScope,
    private val owner: String,
    private val transport: MoveSignalling,
    private val ui: () -> CallUi?,
    private val current: () -> MoveCall?,
    private val start: (CallPickup) -> Boolean,
    private val stage: (MovingPeer) -> Boolean,
    private val rtc: (GroupSignal) -> Unit,
    private val resolvePickup: (Boolean) -> Unit,
    private val resolvePeer: (Boolean) -> Unit,
    private val retire: () -> Unit,
) {
    private val mutable = MutableStateFlow<MoveDialog?>(null)
    val dialog = mutable.asStateFlow()
    private var rooms = emptyMap<String, DirectRoom>()
    private enum class Role { SOURCE, DESTINATION, PEER }
    private class Pending(val role: Role, val room: String, val request: CallDeviceMove,
        val sender: String, val device: String, val call: MoveCall? = null) {
        var chosen: String? = null
        var accepted = false
        var started = false
        var localConnected = false
        var deadline = 0L
        val ready = mutableSetOf<String>()
        val connected = mutableSetOf<String>()
        var timer: Job? = null
        var committing = false
        fun matches(p: GroupPacket) = p.userId == sender && p.deviceId == device
    }
    private var pending: Pending? = null
    private var earlyRequest: CallDeviceDelivery? = null
    val busy get() = pending != null
    private val spent = linkedSetOf<String>()

    init {
        scope.launch {
            transport.moves.retryWhen { _, _ -> delay(1_500); true }.collect {
                if (transport.callsAllowed()) receive(it)
            }
        }
    }

    fun validate(list: List<DirectRoom>) {
        rooms = list.filter { !it.isSelf && it.membership == DirectMembership.JOINED }.associateBy { it.id }
        pending?.let { op ->
            if (op.room !in rooms || expired(op)) abort(op)
            else if (op.role == Role.DESTINATION && !op.started && ui() != null) abort(op, silent = true)
        }
        earlyRequest?.takeIf { it.packet.roomId in rooms }?.let {
            earlyRequest = null
            if (transport.callsAllowed()) receive(it)
        }
    }

    fun ask() {
        if (!busy && ui()?.stage == CallStage.ACTIVE)
            mutable.value = MoveDialog(if (current() == null) MovePrompt.FAILED else MovePrompt.ASK)
    }

    fun confirm() {
        when (mutable.value?.step) {
            MovePrompt.ASK -> {
                val source = current()
                if (busy || !transport.callsAllowed() || source == null || source.peers.isEmpty()) {
                    mutable.value = MoveDialog(MovePrompt.FAILED)
                    return
                }
                val message = CallDeviceMove(MoveStep.REQUEST, source.id, callToken(), source.groupState != null, source.video,
                    camera = source.camera)
                val op = Pending(Role.SOURCE, source.room, message, owner, transport.partyId, source)
                install(op, 40_000)
                mutable.value = MoveDialog(MovePrompt.WAIT)
                dispatch(op, owner, null, message)
            }
            MovePrompt.INVITED -> {
                val op = pending?.takeIf { it.role == Role.DESTINATION } ?: return
                if (ui() != null || expired(op)) return abort(op)
                op.accepted = true
                install(op, 55_000L)
                mutable.value = MoveDialog(MovePrompt.JOINING)
                dispatch(op, owner, op.device, op.request.copy(step = MoveStep.ACCEPT))
            }
            else -> Unit
        }
    }

    fun dismiss() {
        val op = pending
        if (op == null) mutable.value = null
        else if (!op.committing) abort(op, silent = true)
    }

    fun ended(room: String, call: String) {
        pending?.takeIf { it.room == room && it.request.call == call }?.let { abort(it, silent = true) }
        if (pending == null) mutable.value = null
    }

    private fun expired(op: Pending) = SystemClock.elapsedRealtime() >= op.deadline

    private fun install(op: Pending, ttl: Long) {
        op.timer?.cancel()
        op.deadline = SystemClock.elapsedRealtime() + ttl
        pending = op
        spent.add(op.request.nonce)
        if (spent.size > 128) spent.remove(spent.first())
        op.timer = scope.launch { delay(ttl); if (pending === op && !op.committing) abort(op) }
    }

    private fun clear(op: Pending) {
        op.timer?.cancel()
        pending = null
        mutable.value = null
    }

    private fun abort(op: Pending, silent: Boolean = false, notify: Boolean = true) {
        if (pending !== op || op.committing) return
        clear(op)
        val cancel = op.request.copy(step = MoveStep.CANCEL, payload = null)
        if (op.role == Role.SOURCE) {
            scope.launch { send(op.room, owner, null, cancel) }
            if (op.chosen != null) op.call?.peers?.forEach { (user, device) ->
                scope.launch { send(op.room, user, device, cancel) }
            }
        } else {
            if (notify && (op.role == Role.PEER || op.accepted)) scope.launch { send(op.room, op.sender, op.device, cancel) }
            if (op.role == Role.PEER) resolvePeer(false)
            else if (op.started) resolvePickup(false)
        }
        if (!silent && (op.role == Role.SOURCE || op.role == Role.DESTINATION && op.accepted)) {
            mutable.value = MoveDialog(MovePrompt.FAILED)
        }
    }

    private suspend fun send(room: String, user: String, device: String?, data: CallDeviceMove): Boolean =
        send(room, mapOf(user to device), data)

    private suspend fun send(room: String, recipients: Map<String, String?>, data: CallDeviceMove) = try {
        transport.callsAllowed() && withTimeoutOrNull(6_000L) {
            transport.sendMove(room, recipients, data)
        } == true
    } catch (_: Exception) { currentCoroutineContext().ensureActive(); false }

    private fun dispatch(op: Pending, user: String, device: String?, data: CallDeviceMove) {
        scope.launch {
            if (pending === op && !send(op.room, user, device, data)) abort(op)
        }
    }

    private fun reportConnected(op: Pending) {
        if (pending !== op || op.localConnected) return
        if (expired(op)) return abort(op)
        op.localConnected = true
        dispatch(op, op.sender, op.device, op.request.copy(step = MoveStep.CONNECTED))
    }

    private fun receive(delivery: CallDeviceDelivery) {
        val (p, data) = delivery
        val own = p.userId == owner
        val age = (SystemClock.elapsedRealtime() - p.sentElapsedMs).coerceAtLeast(0)
        if (age >= 42_000L || own && p.deviceId == transport.partyId) return
        // An authenticated request can beat the first room projection on cold launch.
        // Retain only the most recent invitation, never an offer, key or media payload.
        if (own && data.step == MoveStep.CANCEL && earlyRequest?.data?.sameMove(data) == true) earlyRequest = null
        val room = rooms[p.roomId]
        if (room == null) {
            if (own && data.step == MoveStep.REQUEST && !busy && data.nonce !in spent) earlyRequest = delivery
            return
        }
        if ((room.group != null) != data.group) return
        if (data.step == MoveStep.REQUEST) {
            if (!own || ui() != null || busy || data.nonce in spent || age >= 38_000) return
            install(Pending(Role.DESTINATION, p.roomId, data, owner, p.deviceId), 42_000 - age)
            mutable.value = MoveDialog(MovePrompt.INVITED, room.label, data.video)
            return
        }
        if (data.step == MoveStep.PREPARE) {
            if (own || busy || mutable.value != null || data.nonce in spent || data.device == p.deviceId || age > 20_000) return
            val live = current() ?: return
            if (live.id != data.call || live.room != p.roomId || live.video != data.video ||
                live.peers[p.userId] != p.deviceId) return
            val op = Pending(Role.PEER, p.roomId, data, p.userId, p.deviceId)
            install(op, 55_000L - age)
            val accepted = stage(MovingPeer(p, data, { reportConnected(op) }, { abort(op) }) { step, signal ->
                pending === op && send(p.roomId, p.userId, data.device, data.copy(step = step, payload = signal))
            })
            if (!accepted) return abort(op)
            dispatch(op, p.userId, p.deviceId, data.copy(step = MoveStep.READY))
            return
        }
        val op = pending ?: return
        if (op.room != p.roomId || !op.request.sameMove(data) || op.committing) return
        if (expired(op)) return abort(op)
        if (op.role == Role.SOURCE) {
            val source = op.call ?: return
            val live = current()
            if (live == null || live.id != source.id || live.room != source.room || live.peers != source.peers ||
                live.video != source.video || live.camera != source.camera || live.muted != source.muted ||
                live.groupState?.seats != source.groupState?.seats) return abort(op)
            if (data.step == MoveStep.ACCEPT && own) {
                if (op.chosen != null) {
                    if (op.chosen != p.deviceId) scope.launch { send(op.room, owner, p.deviceId, data.copy(step = MoveStep.CANCEL)) }
                    return
                }
                op.chosen = p.deviceId
                // The invitation window and the ICE handshake have separate budgets.
                install(op, 28_000L)
                val tag = live.groupState?.seats?.singleOrNull { it.user == owner }?.tag.orEmpty()
                for ((user, device) in source.peers) dispatch(op, user, device,
                    data.copy(step = MoveStep.PREPARE, device = p.deviceId, tag = tag))
                return
            }
            val target = op.chosen ?: return
            if (if (own) p.deviceId != target else source.peers[p.userId] != p.deviceId) return
            when (data.step) {
                MoveStep.CANCEL -> abort(op)
                MoveStep.READY -> if (!own && !op.started && op.ready.add(p.userId) && op.ready == source.peers.keys) {
                    op.started = true
                    dispatch(op, owner, target, op.request.copy(step = MoveStep.START, muted = live.muted,
                        elapsedMs = live.elapsedMs, payload = live.groupState,
                        device = if (data.group) "" else live.peers.values.single()))
                }
                MoveStep.CONNECTED -> {
                    if (!op.started) return
                    op.connected.add(p.userId)
                    if (op.connected == source.peers.keys + owner) commit(op, target, live)
                }
                else -> Unit
            }
            return
        }
        if (!data.group && data.step in setOf(MoveStep.OFFER, MoveStep.ANSWER, MoveStep.ICE)) {
            if (op.role == Role.DESTINATION && (!op.started || p.userId != room.peerId || p.deviceId != op.chosen ||
                data.step == MoveStep.OFFER)) return
            if (op.role == Role.PEER && (p.userId != op.sender || p.deviceId != op.request.device ||
                data.step == MoveStep.ANSWER)) return
            data.payload?.let(rtc)
            return
        }
        if (!op.matches(p) || data.step == MoveStep.CANCEL && data.device == transport.partyId) return
        when (data.step) {
            MoveStep.CANCEL -> abort(op, silent = !op.accepted, notify = false)
            MoveStep.START -> {
                if (op.role != Role.DESTINATION || !op.accepted || op.started || ui() != null) return
                op.chosen = data.device
                op.started = true
                mutable.value = null
                if (!start(CallPickup(room, p.deviceId, data, { reportConnected(op) }, { abort(op) }) { step, signal ->
                    pending === op && send(op.room, room.peerId, data.device, op.request.copy(step = step, payload = signal))
                })) abort(op)
            }
            MoveStep.COMMIT -> {
                if (!op.localConnected || op.role == Role.DESTINATION && (!op.started || !op.accepted)) return
                clear(op)
                if (op.role == Role.PEER) resolvePeer(true) else resolvePickup(true)
            }
            else -> Unit
        }
    }

    private fun commit(op: Pending, target: String, source: MoveCall) {
        op.committing = true
        op.timer?.cancel()
        val go = op.request.copy(step = MoveStep.COMMIT)
        scope.launch {
            // A lost HTTP response may already have delivered the commit. Repeat the same
            // token, never a second invitation. Peers deduplicate by login, call and nonce.
            val targets = source.peers + (owner to target)
            if (!send(op.room, targets, go) && !send(op.room, targets, go)) {
                op.committing = false
                return@launch abort(op)
            }
            if (pending === op) {
                clear(op)
                if (!go.group) launch {
                    transport.send(op.room, RinloCallSignal(go.call, "media_move", targetPartyId = target))
                }
                if (ui()?.id == source.id) retire()
                send(op.room, owner, null, go.copy(step = MoveStep.CANCEL, device = target))
            }
        }
    }
}
