package io.github.kangqiovo.rinlo

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectCallState
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.chat.GroupCallInfo
import io.github.kangqiovo.rinlo.chat.GroupCallLink
import io.github.kangqiovo.rinlo.chat.GroupRoster
import io.github.kangqiovo.rinlo.session.GroupConference
import io.github.kangqiovo.rinlo.session.GroupAloneSeconds
import io.github.kangqiovo.rinlo.session.GroupInviteLifetimeMillis
import io.github.kangqiovo.rinlo.session.GroupInvitationRounds
import io.github.kangqiovo.rinlo.session.GroupInviteRequests
import io.github.kangqiovo.rinlo.session.GroupPacket
import io.github.kangqiovo.rinlo.session.GroupSeat
import io.github.kangqiovo.rinlo.session.GroupSignal
import io.github.kangqiovo.rinlo.session.GroupSignalKind
import io.github.kangqiovo.rinlo.session.HandoffLifetimeMs
import io.github.kangqiovo.rinlo.session.afterTransfer
import io.github.kangqiovo.rinlo.session.display
import io.github.kangqiovo.rinlo.session.historyLink
import io.github.kangqiovo.rinlo.session.successorLink
import io.github.kangqiovo.rinlo.session.transferTo
import io.github.kangqiovo.rinlo.ui.CallAudioState
import io.github.kangqiovo.rinlo.ui.CallZoom
import io.github.kangqiovo.rinlo.ui.GroupCallAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class GroupCallDisplay(
    val info: GroupCallInfo, val roster: GroupRoster?, val ownId: String,
    val connected: Set<String>, val poor: Set<String>, val video: Map<String, CallVideoSink>,
    val error: Int?, val zoomState: kotlinx.coroutines.flow.StateFlow<CallZoom?>,
    val canKeepCall: Boolean = false, val transferring: Boolean = false,
) {
    override fun toString() = "GroupCallDisplay(redacted)"
}

private fun GroupRoster.joinedIds() = members.filter { it.membership == DirectMembership.JOINED }
    .mapTo(linkedSetOf()) { it.userId }
private fun now() = SystemClock.elapsedRealtime()
private const val Lease = 36_000L
private const val Refresh = 12_000L
private const val ProbeInterval = 16_000L
private const val PrepareTimeout = 12_000L
private class Transfer(val target: GroupSeat, val nonce: String, val requested: Long)
private fun ringSecondsLeft(at: Long, invitedAt: Long) =
    (GroupAloneSeconds - (at - invitedAt) / 1_000L).coerceIn(0L, GroupAloneSeconds.toLong()).toInt()
private class Broadcast(val snapshot: GroupSignal, val at: Long) {
    val host = snapshot.seats.first()
    fun info(room: String, joining: Boolean = false) = snapshot.display(room, (now() - at).coerceAtLeast(0L) / 1000, joining)
    fun valid() = now() - at < Lease && (snapshot.waiting == null || now() - at < checkNotNull(snapshot.waiting) * 1000L)
}

/** Only the authenticated host publishes membership and mode. Joining a room never answers a call. */
internal class GroupCalls(
    private val app: Context,
    private val scope: CoroutineScope,
    private val owner: String,
    private val self: String,
    private val transport: MatrixSignalling,
    private val ui: MutableStateFlow<CallUi?>,
    private val releaseOverlay: () -> Unit,
) {
    private val session = transport.session
    private val recovery = GroupRingRecovery(app, scope, owner, self, session, transport.partyId)
    private val current = MutableStateFlow<GroupCallDisplay?>(null)
    val screen = current.asStateFlow()
    private val available = MutableStateFlow<Map<String, GroupCallInfo>>(emptyMap())
    val banners = available.asStateFlow()
    private val live = mutableMapOf<String, Broadcast>()
    private data class Identity(val room: String, val call: String, val host: GroupSeat)
    // A reordered END only closes an announcement by that exact authenticated host.
    private val ended = linkedMapOf<Identity, Long>()
    private val revisions = linkedMapOf<Identity, Pair<Long, Long>>()
    private fun forgetStale(time: Long) {
        ended.entries.removeAll { time - it.value > 50_000L }
        revisions.entries.removeAll { time - it.value.second > 50_000L }
    }
    private val rang = linkedSetOf<Pair<String, String>>()
    private val lastProbe = mutableMapOf<String, Long>()
    private var listForeground = false
    private val listProbes = mutableMapOf<Identity, Job>()
    private var rooms = emptyMap<String, DirectRoom>()
    private var closed = false
    private var local: Session? = null
    val active get() = local != null
    private var ticking: Job? = null
    var onEnded: (String, String) -> Unit = { _, _ -> }
    fun moveCall() = local?.moveCall()
    fun stageMove(peer: MovingPeer) = local?.stageMove(peer) == true
    fun resolvePeer(commit: Boolean) { local?.resolvePeer(commit) }
    fun resolvePickup(commit: Boolean) { local?.resolvePickup(commit) }
    fun retireMoved() { local?.finish(R.string.rtc_other_device, notify = false) }

    fun pickup(pickup: CallPickup): Boolean {
        val request = pickup.request
        val state = request.payload ?: return false
        val room = pickup.room.id
        val old = state.seats.singleOrNull { it.user == self && it.device == pickup.old } ?: return false
        if (closed || !transport.callsAllowed() || active || ui.value != null || room !in rooms ||
            state.seats.any { it.tag == request.nonce } || state.seats.size != state.participantCount ||
            !state.started || state.kind != GroupSignalKind.STATE) return false
        val me = GroupSeat(self, transport.partyId, request.nonce)
        val next = state.replaceSeat(old, me)
        remember(rang, room, request.call)
        Session(pickup.room, me, Broadcast(next, now()), null, pickup).show(false)
        return true
    }

    private fun GroupSignal.replaceSeat(old: GroupSeat, replacement: GroupSeat) =
        copy(tag = if (tag == old.tag) replacement.tag else tag,
            seats = seats.map { if (it == old) replacement else it }, to = "")


    init {
        scope.launch {
            session.observeGroupPackets().retryWhen { error, _ ->
                if (error is CancellationException || closed) return@retryWhen false
                delay(1_000)
                true
            }.collect { packet ->
                if (closed) return@collect
                val signal = withContext(Dispatchers.Default) { GroupSignal.decode(packet.payload) } ?: return@collect
                receive(packet, signal)
            }
        }
    }

    private fun remember(set: LinkedHashSet<Pair<String, String>>, room: String, id: String) {
        set.add(room to id)
        if (set.size > 256) set.remove(set.first())
    }

    fun validate(visible: List<DirectRoom>) {
        rooms = visible.filter { it.group != null && it.membership == DirectMembership.JOINED }.associateBy { it.id }
        recovery.validate(rooms.values)
        local?.takeIf { it.room !in rooms }?.finish(R.string.rtc_end, notify = false)
        live.keys.retainAll(rooms.keys)
        lastProbe.keys.retainAll(rooms.keys)
        for ((room, state) in live.toMap()) maybeRing(room, state)
        publish()
    }

    private fun retireHost(room: String, state: Broadcast) {
        val id = state.snapshot.call
        ended[Identity(room, id, state.host)] = now()
        if (live[room]?.let { it.host == state.host && it.snapshot.call == id } == true) live.remove(room)
        local?.takeIf { it.room == room && it.id == id && it.current().host == state.host }
            ?.finish(R.string.rtc_end, notify = false)
        publish()
    }

    fun setListForeground(enabled: Boolean) {
        listForeground = enabled && !closed
        refreshListBanners()
    }

    // Non-invitees get one initial broadcast. Keep only known, authenticated hosts
    // visible in the foreground. A probe never renews the lease by itself.
    private fun refreshListBanners() {
        if (!listForeground || closed) {
            listProbes.values.forEach { it.cancel() }
            listProbes.clear()
            return
        }
        listProbes.entries.removeAll { (id, job) ->
            val state = live[id.room]
            val obsolete = id.room !in rooms || id.room == local?.room ||
                state == null || state.host != id.host || state.snapshot.call != id.call || !state.valid()
            if (obsolete) job.cancel()
            obsolete || job.isCompleted
        }
        val time = now()
        for ((room, state) in live) {
            if (listProbes.size >= 2) break
            if (room !in rooms || local?.room == room || state.host.user == self ||
                time - state.at < ProbeInterval || !state.valid() ||
                time - (lastProbe[room] ?: -ProbeInterval) < ProbeInterval) continue
            val id = Identity(room, state.snapshot.call, state.host)
            if (id in listProbes) continue
            lastProbe[room] = time
            listProbes[id] = scope.launch {
                send(room, mapOf(id.host.user to id.host.device),
                    GroupSignal(GroupSignalKind.PROBE, callToken(), callToken()), timeoutMs = 6_000L)
            }
        }
    }

    suspend fun watchVisible(roster: GroupRoster) {
        val room = roster.roomId
        val members = roster.joinedIds() - self
        if (roster.joinedSelf(self) == null) return
        live[room]?.takeIf { it.host.user != self && it.host.user !in members }?.let { retireHost(room, it) }
        if (members.isEmpty()) return
        // A cold, offline or quickly re-opened room may have missed the original broadcast.
        // Try discovery twice per entry/online transition, then rely on encrypted announcements.
        var attempts = 0
        while (!closed) {
            val wait = (lastProbe[room] ?: -ProbeInterval) + ProbeInterval - now()
            if (wait > 0) {
                delay(wait)
                // The foreground list may have renewed this watch during the wait.
                continue
            }
            val state = live[room]?.takeIf { it.valid() }
            if (state == null && attempts >= 2) {
                banners.first { it.containsKey(room) }
                continue
            }
            if (local?.room != room) {
                lastProbe[room] = now()
                val targets = if (state == null) members.associateWith { null }
                    else mapOf(state.host.user to state.host.device)
                // An active call needs only its host, never another fan-out to the entire room.
                send(room, targets, GroupSignal(GroupSignalKind.PROBE, callToken(), callToken()))
            }
            if (state == null) {
                attempts++
                withTimeoutOrNull(ProbeInterval) { banners.first { it.containsKey(room) } }
            } else {
                attempts = 0
                delay(20_000L)
            }
        }
    }

    fun start(room: DirectRoom, video: Boolean, open: Boolean, allowInvites: Boolean, invited: Set<String>, roster: GroupRoster?) {
        if (!transport.callsAllowed()) return
        if (closed || active || ui.value != null || room.id !in rooms || roster?.roomId != room.id ||
            roster.joinedSelf(self) == null || live[room.id]?.valid() == true) return
        val members = roster.joinedIds() - self
        if (members.isEmpty() || !members.containsAll(invited) || !open && invited.isEmpty()) return
        val host = GroupSeat(self, transport.partyId, callToken())
        val call = GroupConference(room.id, callToken(), host, open, allowInvites, video, invited, now())
        Session(room, host, Broadcast(call.snapshot(now()), now()), call).show(false)
    }

    fun join(room: String, id: String) {
        if (!transport.callsAllowed()) return
        val state = live[room]?.takeIf { it.snapshot.call == id && it.valid() } ?: return
        val current = local
        if (current != null) {
            if (current.room == room && current.id == id) {
                if (ui.value?.stage == CallStage.RINGING) accept(id) else current.update { copy(compact = false) }
            }
            return
        }
        if (!canJoin(state) || ui.value != null || closed) return
        remember(rang, room, id)
        Session(rooms[room] ?: return, GroupSeat(self, transport.partyId, callToken()), state, null).show(false)
    }

    private fun canJoin(state: Broadcast) = state.host.user != self &&
        state.snapshot.seats.none { it.user == self } && (state.snapshot.open || self in state.snapshot.users)

    private fun maybeRing(room: String, state: Broadcast) {
        if (!transport.callsAllowed()) return
        val details = rooms[room]?.takeUnless { it.muted } ?: return
        if (closed || active || ui.value != null || !state.valid() || !canJoin(state) ||
            state.at + state.snapshot.ringSeconds * 1000L <= now() ||
            self !in state.snapshot.users || (room to state.snapshot.call) in rang) return
        remember(rang, room, state.snapshot.call)
        if (IncomingAlert.declined(app, incomingAlertKey(owner, room, groupRingSignal(state.snapshot)))) return
        Session(details, GroupSeat(self, transport.partyId, callToken()), state, null).show(true)
    }

    private suspend fun send(
        room: String, targets: Map<String, String?>, data: GroupSignal, wakeUsers: Set<String> = emptySet(),
        timeoutMs: Long = 9_000L,
    ): Boolean {
        if (closed || !transport.callsAllowed() || targets.isEmpty()) return false
        return try {
            withTimeoutOrNull(timeoutMs) {
                withContext(Dispatchers.Default) { session.sendGroupPacket(room, targets, data.encodeForTransport(), wakeUsers) }
            } == true
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            false
        }
    }

    private fun receive(packet: GroupPacket, data: GroupSignal) {
        if (!transport.callsAllowed()) return
        val room = packet.roomId
        val member = GroupSeat(packet.userId, packet.deviceId, data.tag)
        val here = local?.takeIf { it.room == room }
        if (data.kind == GroupSignalKind.PROBE) {
            here?.probe(member)
            return
        }
        val time = now()
        forgetStale(time)
        val identity = Identity(room, data.call, member)
        if (identity in ended) return
        val prior = live[room]
        when (data.kind) {
            GroupSignalKind.STATE -> {
                if (data.seats.firstOrNull() != member || member.user == self) return
                if (!recovery.allow(packet, data)) return
                if (data.revision <= (revisions[identity]?.first ?: 0L)) return
                val snapshot = if (data.invitedRecipient) data.copy(users = setOf(self)) else data
                val latest = Broadcast(snapshot, packet.sentElapsedMs.coerceAtMost(time))
                if (!latest.valid()) return
                val current = here?.current() ?: prior?.takeIf { it.valid() }
                if (current != null) {
                    if (current.snapshot.call == data.call) {
                        if (member != current.host || data.epoch != current.snapshot.epoch ||
                            data.revision <= current.snapshot.revision) return
                    } else {
                        // Resolve simultaneous starts only while still alone. Established calls cannot be displaced.
                        if (current.snapshot.participantCount > 1 || current.snapshot.call < data.call) return
                        here?.finish(R.string.rtc_busy)
                    }
                }
                revisions[identity] = data.revision to time
                live[room] = latest
                if (here != null && here === local) here.rosterChanged(latest)
                else maybeRing(room, latest)
                publish()
            }
            GroupSignalKind.HANDOFF -> if (here != null && here.id == data.call) {
                here.takeOver(member, data, packet.sentElapsedMs.coerceAtMost(time))
            }
            GroupSignalKind.END -> {
                ended[identity] = time
                if (prior?.host != member || prior.snapshot.call != data.call) return
                live.remove(room)
                here?.takeIf { it.id == data.call }?.finish(R.string.rtc_end, notify = false)
                publish()
            }
            else -> if (here != null && here.id == data.call && data.to == here.me.tag) here.receive(member, data)
        }
    }

    private fun publish() {
        refreshListBanners()
        available.value = live.mapValues { (room, state) ->
            val here = local?.takeIf { it.room == room && it.id == state.snapshot.call }
            val other = state.snapshot.seats.any { it.user == self && it.device != transport.partyId }
            val info = state.info(room, here?.joining == true)
            val original = available.value[room]?.takeIf { it.id == info.id && (it.hostId == info.hostId || here != null) }
            val age = if (state.snapshot.started) info.elapsedSeconds
                else GroupAloneSeconds.toLong() - (info.aloneSecondsLeft ?: GroupAloneSeconds)
            val first = original?.announcedAt ?: (System.currentTimeMillis() - age * 1000L).coerceAtLeast(1L)
            info.copy(participatingElsewhere = other, microphoneMuted = emptyMap(), announcedAt = first)
        }
        if (ticking?.isActive != true && (live.isNotEmpty() || active)) ticking = scope.launch {
            while (isActive && !closed && (live.isNotEmpty() || active)) {
                delay(1_000)
                local?.tick()
                live.entries.removeAll { !it.value.valid() && it.key != local?.room }
                publish()
            }
        }
    }

    fun accept(id: String) {
        val item = local?.takeIf { it.id == id && ui.value?.stage == CallStage.RINGING } ?: return
        if (!item.current().valid() || !canJoin(item.current())) return item.finish(R.string.rtc_missed, false)
        item.stopRinging()
        item.update { copy(stage = CallStage.PERMISSION, compact = false) }
    }
    fun permissions(id: String) { local?.takeIf { it.id == id && ui.value?.stage == CallStage.PERMISSION }?.permissions() }
    fun decline(id: String) { local?.takeIf { it.id == id && ui.value?.stage == CallStage.RINGING }?.reject() }
    fun end(id: String) { local?.takeIf { it.id == id }?.finish(R.string.rtc_end) }
    fun restoreFromOverlay(id: String) { local?.takeIf { it.id == id }?.foreground?.bringToFront() }
    fun audio(id: String) = local?.takeIf { it.id == id }?.foreground?.outputs
    fun zoom(id: String, source: CallZoom, ratio: Float) {
        local?.takeIf { it.id == id && ui.value?.video == true && ui.value?.camera == true }?.zoom(source, ratio)
    }
    fun action(id: String, action: GroupCallAction) { local?.takeIf { it.id == id }?.act(action) }
    fun close() {
        closed = true
        setListForeground(false)
        recovery.close()
        local?.finish(R.string.rtc_end, false)
        ticking?.cancel()
        live.clear()
        available.value = emptyMap()
    }

    private inner class Session(
        private val details: DirectRoom, val me: GroupSeat, private var status: Broadcast, private var conference: GroupConference?,
        private var pickup: CallPickup? = null,
    ) {
        val room = details.id
        val id = status.snapshot.call
        private val job = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
        private val host get() = status.host
        private var transferring: Transfer? = null
        private val ready = linkedMapOf<String, Transfer>()
        private var previousHost: GroupCallLink? = null
        private var began = now()
        private var joinBegan = 0L
        private var ringDeadline = 0L
        private val invitedAt = mutableMapOf<String, Long>()
        private val notified = mutableSetOf<String>()
        private val rounds = GroupInvitationRounds()
        private val requests = GroupInviteRequests()
        private var inviteError: Int? = null
        private val unsent = linkedSetOf<String>()
        private var announcement: Job? = null
        private var recordStart: Job? = null
        private val initialVideo = status.snapshot.video
        private val answered = mutableSetOf<String>()
        private var staged: MovingPeer? = null
        private var connectedSent = false
        private var admitted = conference != null || pickup != null
        private var sentJoin = pickup != null
        private var launched = false
        private var nextRefresh = 0L
        private var cameraRequested = false
        private var muteRequested = false
        private var appliedMute: Boolean? = null
        private var micRevision = 0L
        private var micFlush: Job? = null
        private var roster: GroupRoster? = null
        private var members = emptySet<String>()
        private val watching = mutableMapOf<String, Long>()
        private var mesh: GroupCallMesh? = null
        private var problem: Int? = null
        private var lastSample = 0L
        private var linkDeadline = 0L
        val joining get() = !admitted && sentJoin
        val foreground = CallForeground(app, false, answer = { accept(id) }, stop = { end(id) },
            fail = { finish(R.string.rtc_media_failed) }, ready = { begin() },
            routeChanged = { route -> update { copy(audio = route) } },
            restore = { update { copy(compact = false) } }, decline = { decline(id) }, privateDetails = { true })

        fun moveCall(): MoveCall? {
            val display = ui.value ?: return null
            val state = status.snapshot
            if (display.stage != CallStage.ACTIVE || !launched || !admitted || !state.started || !status.valid() ||
                transferring != null || staged != null || pickup != null || me !in state.seats ||
                state.waiting != null || state.seats.size != state.participantCount) return null
            val peers = state.seats.filter { it != me }.associate { it.user to it.device }
            if (peers.isEmpty() || !mesh?.connected.orEmpty().containsAll(peers.keys)) return null
            return MoveCall(room, id, state.video, status.info(room).elapsedSeconds * 1000L, display.muted, peers,
                state.copy(seconds = status.info(room).elapsedSeconds, to = ""), camera = display.camera && state.video)
        }

        fun stageMove(peer: MovingPeer): Boolean {
            val rtc = mesh ?: return false
            val state = moveCall()?.groupState ?: return false
            val old = GroupSeat(peer.packet.userId, peer.packet.deviceId, peer.request.tag)
            val next = GroupSeat(old.user, peer.request.device, peer.request.nonce)
            if (old !in state.seats || state.seats.any { it.tag == next.tag }) return false
            staged = peer
            connectedSent = false
            rtc.replacement = next
            render()
            return true
        }

        fun resolvePeer(commit: Boolean) {
            val peer = staged ?: return
            val rtc = mesh ?: return
            val next = rtc.replacement ?: return
            val old = GroupSeat(peer.packet.userId, peer.packet.deviceId, peer.request.tag)
            staged = null
            connectedSent = false
            rtc.replacement = null
            if (!commit || old !in status.snapshot.seats || old.user !in members) return render()
            if (old == host) ended[Identity(room, id, host)] = now()
            val call = conference
            if (call != null && call.moveDevice(old, next, now())) {
                announce(all = true)
            } else if (call == null) {
                status = Broadcast(status.snapshot.replaceSeat(old, next), status.at)
                live[room] = status
                render()
                publish()
                if (old.user == host.user) toHost(GroupSignalKind.ALIVE)
            } else render()
        }

        fun resolvePickup(commit: Boolean) {
            val move = pickup ?: return
            if (!commit) return finish(R.string.rtc_signal_failed, false)
            val rtc = mesh ?: return finish(R.string.rtc_connection_failed, false)
            pickup = null
            connectedSent = false
            rtc.pickingUp = false
            muteRequested = move.request.muted
            rtc.media.mute(muteRequested, ::microphoneApplied)
            if (move.request.camera) setCamera(true)
            val time = now()
            nextRefresh = time + Refresh
            if (me == host) {
                val resumed = GroupConference.resumeHost(room, status.snapshot, me, status.at)
                conference = resumed
                resumed.invited.forEach { invitedAt[it] = time - GroupInviteLifetimeMillis }
                recordStart = CompletableDeferred(Unit)
                announce(all = true)
                job.launch {
                    delay(4_000L)
                    if (local === this@Session && conference === resumed) announce(all = true)
                }
            } else {
                live[room] = status
                toHost(GroupSignalKind.ALIVE)
                publish()
                render()
            }
        }

        fun current() = status
        fun update(change: CallUi.() -> CallUi) {
            if (local === this) ui.value = ui.value?.change()
        }

        private var watchCaller: Job? = null
        fun reject() {
            rememberGroupDecline(app, owner, room, groupRingSignal(status.snapshot), ringDeadline)
            finish(R.string.rtc_rejected)
        }

        fun stopRinging() {
            watchCaller?.cancel()
            foreground.stopRing()
            began = now()
        }

        fun show(ring: Boolean) {
            local = this
            foreground.displayName = details.label
            foreground.roomVideo = status.snapshot.video
            ui.value = CallUi(id, details.label, status.snapshot.video, if (ring) CallStage.RINGING else CallStage.PERMISSION,
                peerId = room, group = true, requestGroupCamera = pickup?.request?.camera == true)
            if (ring) {
                ringDeadline = status.at + status.snapshot.ringSeconds * 1000L
                foreground.ring(owner, room, groupRingSignal(status.snapshot),
                    (ringDeadline - now()).coerceAtLeast(1L),
                    groupTarget = groupRingTarget(owner, self, transport.partyId, room), ownId = self)
                watchCaller = job.launch {
                    try {
                        session.observeGroupMembers(room).first { group ->
                            group?.joinedSelf(self) != null && group.joinedMember(room, host.user) == null
                        }
                        if (local === this@Session) retireHost(room, status)
                    } catch (_: Exception) {
                        currentCoroutineContext().ensureActive()
                        if (local === this@Session) finish(R.string.rtc_signal_failed, notify = false)
                    }
                }
            }
            publish()
        }

        fun permissions() {
            if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                return finish(R.string.rtc_voice_permission)
            if (conference == null && (!status.valid() || pickup == null && !canJoin(status))) return finish(R.string.rtc_end, false)
            update { copy(stage = CallStage.PREPARING) }
            if (!foreground.begin()) finish(R.string.rtc_media_failed)
        }

        private fun begin() {
            if (local !== this) return
            val rosterReady = CompletableDeferred<Unit>()
            job.launch {
                try {
                    session.observeGroupMembers(room).collect { group ->
                        if (local !== this@Session) return@collect
                        if (group == null || group.roomId != room || group.joinedSelf(self) == null) {
                            if (rosterReady.isCompleted) finish(R.string.rtc_end, false)
                            return@collect
                        }
                        if (host.user != self && group.joinedMember(room, host.user) == null) {
                            retireHost(room, status)
                            return@collect
                        }
                        roster = group
                        val before = members
                        members = group.joinedIds()
                        if (members != before) requests.retainMembers(members)
                        rosterReady.complete(Unit)
                        val conference = conference
                        if (launched && before != members && conference != null) {
                            conference.reap(members, now())
                            announce(all = true)
                        }
                        render()
                    }
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    finish(R.string.rtc_signal_failed)
                }
            }
            job.launch {
                val turn = transport.turn()
                if (withTimeoutOrNull(8_000L) { rosterReady.await() } == null || local !== this@Session ||
                    roster == null || conference == null && !status.valid()) return@launch finish(R.string.rtc_signal_failed)
                val rtc = GroupCallMesh(app, job, id, me,
                    send = { seat, signal -> seat.user in members && send(room, mapOf(seat.user to seat.device), signal) },
                    changed = { render() },
                    onCamera = { enabled, front, canFlip ->
                        if (!enabled) {
                            if (cameraRequested) problem = R.string.rtc_camera_failed
                            cameraRequested = false
                            foreground.changeVideo(false, ui.value?.since ?: 0L)
                        }
                        update { copy(camera = enabled, front = front, switchable = canFlip) }
                        render()
                    }, onFailure = { finish(R.string.rtc_media_failed) })
                mesh = rtc
                rtc.pickingUp = pickup != null
                rtc.media.open(turn, ::microphoneApplied)
                if (pickup != null) {
                    muteRequested = true
                    rtc.media.mute(true, ::microphoneApplied)
                }
                launched = true
                linkDeadline = now() + Lease
                update { copy(stage = CallStage.DIALING) }
                val conference = conference
                if (conference != null) {
                    conference.begin(now())
                    conference.reap(members, now())
                    if (!conference.open && conference.invited.none { it in members }) return@launch finish(R.string.rtc_signal_failed)
                    recordStart = writeRecord(DirectCallState.RINGING, null)
                    announce(all = true)
                    nextRefresh = now() + Refresh
                } else if (pickup == null) requestJoin()
                render()
            }
        }

        private fun toHost(kind: GroupSignalKind) {
            val report = kind == GroupSignalKind.JOIN || kind == GroupSignalKind.ALIVE
            val host = host
            val packet = GroupSignal(kind, id, me.tag, host.tag, canHost = report,
                muted = if (report) appliedMute else null, micRevision = if (report && appliedMute != null) micRevision else 0L)
            job.launch {
                if (!send(room, mapOf(host.user to host.device), packet)) problem = R.string.rtc_signal_failed
                else problem = null
                render()
            }
        }

        private fun requestInvites(users: Set<String>) {
            val request = GroupSignal(GroupSignalKind.INVITE, id, me.tag, host.tag, users = users)
            job.launch {
                val ok = requests.submit(request, eligible = { user ->
                    local === this@Session && admitted && status.snapshot.allowInvites &&
                        user in members && user !in status.snapshot.users && status.snapshot.seats.none { it.user == user }
                }) { page -> send(room, mapOf(host.user to host.device), page) } ?: return@launch
                inviteError = if (ok) null else R.string.rtc_signal_failed
                render()
            }
        }
        // Publish only after the WebRTC worker has switched the outgoing audio track.
        private fun microphoneApplied(muted: Boolean) {
            if (local !== this || !launched || appliedMute == muted) return
            appliedMute = muted
            micRevision++
            update { copy(muted = muted) }
            val conference = conference
            if (conference != null) {
                if (conference.updateMicrophone(me, muted, micRevision)) scheduleMicrophones()
            } else if (admitted && pickup == null) scheduleMicrophones()
            render()
        }

        // Coalesce bursts. No room-wide ring, wake, roster probe or fresh ICE negotiation.
        // A dropped report is repaired by the ordinary participant and host heartbeats.
        private fun scheduleMicrophones() {
            if (micFlush?.isActive == true) return
            micFlush = job.launch {
                delay(120L)
                micFlush = null
                if (local !== this@Session || !launched || !admitted) return@launch
                val call = conference ?: return@launch toHost(GroupSignalKind.ALIVE)
                val state = call.snapshot(now())
                status = Broadcast(status.snapshot.copy(microphoneMuted = state.microphoneMuted), status.at)
                render()
                val recipients = state.seats.filter { it != me && it.user in members }.associate { it.user to it.device }
                if (recipients.isNotEmpty()) send(room, recipients, state)
            }
        }

        private fun requestJoin() {
            if (!sentJoin) joinBegan = now()
            sentJoin = true
            toHost(GroupSignalKind.JOIN)
            nextRefresh = now() + 5_000L
        }

        private fun announce(all: Boolean = false, additionsOnly: Boolean = false) {
            val call = conference ?: return
            if (!launched || local !== this) return
            // A secondary device needs to retire its ring, but must not receive the
            // microphone map. Give it an older revision so a late wake cannot undo it.
            val silence = notified.intersect(call.seats.keys).intersect(members) - self
            val handoff = if (silence.isEmpty()) null else call.snapshot(now()).copy(microphoneMuted = emptyMap())
            val state = call.snapshot(now())
            status = Broadcast(state, now())
            live[room] = status
            publish()
            render()
            val time = now()
            watching.entries.removeAll { time - it.value >= Lease }
            invitedAt.keys.retainAll(call.invited)
            call.invited.forEach { if (invitedAt.putIfAbsent(it, time) == null) unsent.add(it) }
            answered.addAll(call.seats.keys)
            val retry = invitedAt.filterValues { time - it < GroupInviteLifetimeMillis }.keys - answered
            announcement?.cancel()
            unsent.retainAll(members)
            if (all) unsent.addAll(members)
            unsent.removeAll(call.seats.keys)
            val refresh = if (additionsOnly) emptySet() else watching.keys + retry
            val targets = (call.seats.keys + refresh + unsent).intersect(members) - self
            if (targets.isEmpty()) return
            val participants = targets.intersect(call.seats.keys)
            val audience = rounds.order(targets - participants, retry).chunked(12).flatMap { page ->
                page.groupBy { user ->
                    (user in call.invited) to invitedAt[user]?.takeIf { user in retry }
                }.entries
            }
            val budget = (30_000L / audience.size.coerceAtLeast(1)).coerceIn(1_000L, 9_000L)
            announcement = job.launch {
                // Keep live peers and their other devices independent of the invitation queue.
                val controls = async {
                    if (participants.isEmpty()) return@async true
                    val devices = state.seats.filter { it.user in participants }.associate { it.user to it.device }
                    val sent = send(room, devices, state)
                    val silenced = handoff == null || send(room, silence.associateWith { null }, handoff, silence)
                    if (silenced) notified.removeAll(silence)
                    sent && silenced
                }
                var ok = true
                for ((choice, page) in audience) {
                    if (local !== this@Session || status.snapshot.revision != state.revision) return@launch
                    val at = now()
                    val age = (at - time).coerceAtLeast(0L) / 1000L
                    val remaining = state.waiting?.let { (it - age).coerceAtLeast(0L).toInt() }
                    if (remaining == 0) return@launch
                    val ring = choice.second?.let { ringSecondsLeft(at, it) } ?: 0
                    val packet = state.forAudience(choice.first, ring).copy(
                        seconds = if (state.started) state.seconds + age else state.seconds,
                        waiting = remaining,
                    )
                    val wake = rounds.begin(page, ring)
                    // END must also reach siblings in a partially acknowledged page.
                    notified.addAll(wake)
                    val success = send(room, page.associateWith { null }, packet, wake, budget)
                    if (success) {
                        rounds.acknowledged(wake)
                        unsent.removeAll(page.toSet())
                    } else ok = false
                }
                val controlOk = controls.await()
                if (status.snapshot.revision == state.revision) {
                    problem = if (ok && controlOk) null else R.string.rtc_signal_failed
                    render()
                }
            }
        }

        fun probe(sender: GroupSeat) {
            val conference = conference ?: return
            if (!launched || sender.user !in members) return
            val time = now()
            val last = watching[sender.user]
            if (last != null && time - last < 2_000L) return
            watching[sender.user] = time
            val ring = invitedAt[sender.user]?.takeIf { sender.user !in answered }?.let { ringSecondsLeft(time, it) } ?: 0
            val state = conference.snapshot(time).copy(to = sender.tag).let {
                val seat = conference.seats[sender.user]
                when {
                    seat == null -> it.forAudience(sender.user in conference.invited, ring)
                    seat.device != sender.device -> it.copy(microphoneMuted = emptyMap())
                    else -> it
                }
            }
            job.launch { send(room, mapOf(sender.user to sender.device), state) }
        }

        fun rosterChanged(state: Broadcast) {
            if (state.host != host || conference != null || state.snapshot.call != id || pickup != null) return
            val seat = state.snapshot.seats.find { it.user == self }
            if (seat != null && seat != me) return finish(R.string.rtc_other_device, false)
            if (seat == null && (admitted || !canJoin(state))) return finish(R.string.rtc_end, false)
            if (seat == me && !sentJoin) return finish(R.string.rtc_signal_failed, false)
            if (seat == me && !admitted) {
                admitted = true
                nextRefresh = 0L
            }
            if (!state.snapshot.video && cameraRequested) setCamera(false)
            status = state
            update { copy(video = state.snapshot.video) }
            render()
        }

        private fun prepareSuccessor() {
            if (transferring != null) return
            val successor = conference?.successor(mesh?.connected.orEmpty()) ?: return
            val request = Transfer(successor, callToken(), now())
            transferring = request
            problem = null
            render()
            job.launch {
                val packet = GroupSignal(GroupSignalKind.PREPARE, id, me.tag, successor.tag, request.nonce)
                if (send(room, mapOf(successor.user to successor.device), packet)) {
                    delay((request.requested + PrepareTimeout - now()).coerceAtLeast(0L))
                }
                if (transferring === request && local === this@Session) {
                    transferring = null
                    problem = R.string.rtc_signal_failed
                    render()
                }
            }
        }

        private fun acceptSuccessor(member: GroupSeat, nonce: String) {
            val request = transferring ?: return
            if (request.target != member || request.nonce != nonce) return
            val call = conference ?: return
            val at = now()
            val grant = if (at - request.requested <= PrepareTimeout &&
                call.successor(mesh?.connected.orEmpty()) == member && members.containsAll(call.seats.keys)) {
                call.snapshot(at).transferTo(member, nonce)
            } else null
            if (grant == null) {
                transferring = null
                problem = R.string.rtc_signal_failed
                return render()
            }
            val participants = grant.seats.drop(1).associate { it.user to it.device }
            val observers = members - call.seats.keys
            val retire = GroupSignal(GroupSignalKind.END, id, me.tag)
            val wake = notified.intersect(observers)
            // From this point even a lost HTTP response may mean the grant arrived. Never roll
            // back to two admission authorities. Close local tracks before sending the grant.
            writeRecord(DirectCallState.RINGING, null, recordStart, grant.successorLink(room))
            finish(R.string.rtc_end, notify = false)
            scope.launch {
                if (observers.isNotEmpty()) launch {
                    send(room, observers.associateWith { null }, retire, wake)
                }
                // Delivery can be partial. Retrying the same transfer is idempotent because
                // recipients retire the previous sender, epoch and revision on acceptance.
                if (!send(room, participants, grant) && !closed && room in rooms && now() - at < 11_000L) {
                    send(room, participants, grant)
                }
            }
        }

        fun takeOver(member: GroupSeat, grant: GroupSignal, at: Long) {
            if (!launched || !admitted || conference != null || !status.valid() || member != host) return
            val time = now()
            val challenge = ready[grant.link]?.takeIf { it.target == member && time - it.requested <= HandoffLifetimeMs }?.nonce
            val next = grant.afterTransfer(status.snapshot, member, me, members, time - at, challenge) ?: return
            val identity = Identity(room, id, next.seats.first())
            if (identity in ended) return finish(R.string.rtc_end, notify = false)
            ended[Identity(room, id, member)] = time
            revisions[identity] = next.revision to time
            ready.clear()
            status = Broadcast(next, at)
            live[room] = status
            linkDeadline = 0L
            if (!next.video && cameraRequested) setCamera(false)
            update { copy(video = next.video) }
            if (host == me) {
                val call = GroupConference.takeOver(room, next, me, at, member)
                call.updateMicrophone(me, appliedMute, micRevision)
                conference = call
                previousHost = grant.historyLink(room)
                // Existing invitation grants remain valid, without restarting a five-minute ring.
                next.users.forEach { invitedAt[it] = time - GroupInviteLifetimeMillis }
                recordStart = writeRecord(DirectCallState.RINGING, null)
                nextRefresh = time + Refresh
                announce(all = true)
                job.launch {
                    delay(5_000L)
                    if (local === this@Session && conference === call) announce(all = true)
                }
            } else {
                // sync() drops the old host's peer and keeps links between remaining seats intact.
                render()
                publish()
                toHost(GroupSignalKind.ALIVE)
                nextRefresh = time + Refresh
            }
        }

        fun receive(member: GroupSeat, packet: GroupSignal) {
            if (!launched || member.user !in members) return
            val now = now()
            val call = conference
            when (packet.kind) {
                GroupSignalKind.JOIN -> if (call != null && !call.expired(now) && call.join(member, members, now)) {
                    call.capability(member, packet.canHost)
                    call.updateMicrophone(member, packet.muted, packet.micRevision)
                    announce(all = true)
                }
                GroupSignalKind.LEAVE -> if (call?.leave(member, now) == true) announce(all = true)
                GroupSignalKind.ALIVE -> if (call != null) {
                    call.capability(member, packet.canHost)
                    call.touch(member, now)
                    if (call.updateMicrophone(member, packet.muted, packet.micRevision)) scheduleMicrophones()
                }
                GroupSignalKind.PREPARE -> if (member == host && admitted && call == null && status.valid() &&
                    status.snapshot.started && me in status.snapshot.seats && member.user in mesh?.connected.orEmpty()) {
                    // An old proposal can arrive after a newer READY. Never overwrite another valid challenge.
                    ready.entries.removeAll { now - it.value.requested > HandoffLifetimeMs }
                    if (ready.size >= 4 && packet.link !in ready) return
                    ready.putIfAbsent(packet.link, Transfer(member, packet.link, now))
                    job.launch {
                        send(room, mapOf(member.user to member.device),
                            GroupSignal(GroupSignalKind.READY, id, me.tag, member.tag, packet.link))
                    }
                }
                GroupSignalKind.READY -> acceptSuccessor(member, packet.link)
                GroupSignalKind.INVITE -> if (call?.invite(member, packet.users, members) == true) announce(additionsOnly = true)
                GroupSignalKind.ICE, GroupSignalKind.OFFER, GroupSignalKind.ANSWER, GroupSignalKind.REPAIR ->
                    mesh?.receive(member, packet)
                else -> Unit
            }
        }

        fun tick() {
            val time = now()
            when (ui.value?.stage) {
                CallStage.RINGING -> if (!status.valid() || time >= ringDeadline) finish(R.string.rtc_missed, false)
                CallStage.PERMISSION, CallStage.PREPARING -> if (time - began >= 45_000L) finish(R.string.rtc_no_answer, false)
                else -> {
                    if (!launched) return
                    if (pickup != null) {
                        if (!status.valid()) return finish(R.string.rtc_connection_failed, false)
                        return render()
                    }
                    val call = conference
                    if (call != null) {
                        if (call.expired(time)) return finish(if (status.snapshot.started) R.string.rtc_end else R.string.rtc_no_answer)
                        if (call.reap(members, time)) announce(all = true)
                        if (time >= nextRefresh) {
                            announce()
                            nextRefresh = time + Refresh
                        }
                    } else {
                        if (!status.valid() || !admitted && time - joinBegan > 25_000) return finish(R.string.rtc_connection_failed)
                        if (time >= nextRefresh) {
                            if (admitted) {
                                toHost(GroupSignalKind.ALIVE)
                                nextRefresh = time + Refresh
                            } else requestJoin()
                        }
                    }
                    if (time - lastSample >= 2_000L) {
                        mesh?.media?.sample()
                        lastSample = time
                    }
                    if (admitted && status.snapshot.seats.size > 1 && mesh?.connected.isNullOrEmpty()) {
                        if (linkDeadline == 0L) linkDeadline = time + Lease
                        if (time >= linkDeadline) return finish(R.string.rtc_connection_failed)
                    } else linkDeadline = 0L
                    render()
                }
            }
        }

        private fun render() {
            if (local !== this || !launched) return
            val rtc = mesh ?: return
            val participants = if (admitted) status.snapshot.seats.filter { it.user in members } else emptyList()
            rtc.sync(participants)
            val connected = rtc.connected
            if (!connectedSent) {
                val peer = staged
                val move = pickup
                if (peer != null && rtc.replacement?.let(rtc::connected) == true) {
                    connectedSent = true
                    peer.connected()
                } else if (move != null && participants.size == status.snapshot.participantCount &&
                    connected.size == participants.size - 1) {
                    connectedSent = true
                    move.connected()
                }
            }
            val projected = status.info(room, joining)
            val display = if (admitted) projected.copy(
                invited = if (requests.addressed.isEmpty()) projected.invited else projected.invited + requests.addressed,
                participants = participants.map { it.user }, participantCount = participants.size,
                microphoneMuted = buildMap {
                    for (seat in participants) {
                        val muted = if (seat == me) appliedMute else projected.microphoneMuted[seat.user]
                        if (muted != null) put(seat.user, muted)
                    }
                },
            ) else projected
            if (pickup == null && connected.isNotEmpty() && ui.value?.since == 0L && (conference != null || status.snapshot.started)) {
                conference?.connected(now())
                val since = (now() - display.elapsedSeconds * 1000L).coerceAtLeast(1L)
                update { copy(since = since) }
                foreground.connected(since)
                if (conference != null) return announce(all = true)
            }
            if (foreground.roomVideo != display.video) {
                foreground.roomVideo = display.video
                foreground.connected(ui.value?.since ?: 0L)
            }
            val videos = if (!display.video) emptyMap() else rtc.videos
            val poor = rtc.poor
            current.value = GroupCallDisplay(display, roster, self, connected, poor,
                if (ui.value?.camera == true && display.video) videos + (self to rtc.media.preview) else videos,
                problem ?: inviteError, rtc.media.zoomState,
                canKeepCall = conference?.successor(connected) != null, transferring = transferring != null)
            update {
                copy(stage = when {
                    pickup != null -> CallStage.CONNECTING
                    connected.isNotEmpty() -> CallStage.ACTIVE
                    since != 0L && participants.size > 1 -> CallStage.INTERRUPTED
                    participants.size > 1 || joining -> CallStage.CONNECTING
                    else -> CallStage.DIALING
                }, video = display.video, poorNetwork = poor.isNotEmpty(), groupMini = videos.values.firstOrNull())
            }
        }

        private fun setCamera(enable: Boolean) {
            if (enable && (!status.snapshot.video || !admitted)) return
            if (enable && (app.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED ||
                !foreground.changeVideo(true, ui.value?.since ?: 0))) {
                problem = R.string.rtc_camera_failed
                return render()
            }
            cameraRequested = enable
            problem = null
            mesh?.media?.camera(enable)
            if (!enable) {
                update { copy(camera = false, switchable = false) }
                foreground.changeVideo(false, ui.value?.since ?: 0)
            }
            render()
        }

        fun zoom(source: CallZoom, ratio: Float) {
            if (cameraRequested && ratio.isFinite() && status.snapshot.video && admitted) mesh?.media?.zoom(source, ratio)
        }

        fun act(action: GroupCallAction) {
            if (pickup != null && action != GroupCallAction.End && action != GroupCallAction.Minimize) return
            if (!launched || local !== this) return
            val conference = conference
            if (transferring != null && (action == GroupCallAction.Mode || action is GroupCallAction.Invite)) return
            when (action) {
                GroupCallAction.Mute -> {
                    muteRequested = !muteRequested
                    mesh?.media?.mute(muteRequested, ::microphoneApplied)
                }
                GroupCallAction.Camera -> setCamera(!cameraRequested)
                GroupCallAction.Flip -> if (cameraRequested) mesh?.media?.flip()
                GroupCallAction.Mode -> if (conference != null) {
                    conference.switchMode()
                    if (!conference.video) setCamera(false)
                    announce(all = true)
                }
                GroupCallAction.Audio -> ui.value?.audio?.let { foreground.outputs.open(it) }
                GroupCallAction.DismissAudio -> foreground.outputs.dismiss()
                is GroupCallAction.Select -> foreground.outputs.select(action.output)
                is GroupCallAction.Invite -> {
                    val users = action.ids.intersect(members) - status.snapshot.seats.map { it.user }.toSet()
                    if (users.isEmpty() || !admitted) return
                    if (conference?.invite(me, users, members) == true) announce(all = true)
                    else if (conference == null && status.snapshot.allowInvites) requestInvites(users)
                }
                GroupCallAction.Minimize -> update { copy(compact = true) }
                GroupCallAction.LeaveKeepingCall -> prepareSuccessor()
                GroupCallAction.End -> finish(R.string.rtc_end)
            }
        }

        // The host writes one encrypted start and one terminal marker to the normal room
        // outbox. Serialize those two writes without blocking media startup or teardown.
        private fun writeRecord(
            result: DirectCallState, seconds: Long?, after: Job? = null, next: GroupCallLink? = null,
        ): Job =
            scope.launch {
                after?.join()
                if (closed || room !in rooms) return@launch
                try {
                    val epoch = status.snapshot.epoch
                    val history = if (epoch.isEmpty()) id else "$id.$epoch"
                    withTimeoutOrNull(9_000L) {
                        session.recordGroupCall(room, history, initialVideo, result, seconds, previousHost, next)
                    }
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    // Never retry as unencrypted text or use the signalling channel as fallback.
                }
            }

        fun finish(result: Int, notify: Boolean = true) {
            if (local !== this) return
            local = null
            onEnded(room, id)
            job.cancel()
            mesh?.close()
            foreground.finish()
            releaseOverlay()
            current.value = null
            val mine = conference != null
            if (mine) {
                ended[Identity(room, id, host)] = now()
                live.remove(room)
                recordStart?.takeIf { notify && !closed }?.let { started ->
                    val finalState = conference?.snapshot(now())
                    val duration = finalState?.seconds?.takeIf { finalState.started }
                    val outcome = when {
                        result == R.string.rtc_no_answer -> DirectCallState.MISSED
                        result != R.string.rtc_end -> DirectCallState.INTERRUPTED
                        duration == null -> DirectCallState.CANCELLED
                        else -> DirectCallState.COMPLETED
                    }
                    writeRecord(outcome, duration, started)
                }
            }
            if (notify && !closed && pickup == null && (mine && launched || sentJoin)) {
                val to = if (mine) (members - self).associateWith { null } else mapOf(host.user to host.device)
                val end = GroupSignal(if (mine) GroupSignalKind.END else GroupSignalKind.LEAVE, id, me.tag, host.tag)
                val wake = if (mine) notified.intersect(to.keys) - status.snapshot.seats.map { it.user }.toSet() else emptySet()
                scope.launch {
                    val priority = status.snapshot.seats.map { it.user }.intersect(to.keys) + wake
                    val pages = (priority + to.keys).chunked(12)
                    val budget = (30_000L / pages.size.coerceAtLeast(1)).coerceIn(1_000L, 9_000L)
                    withTimeoutOrNull(35_000L) {
                        for (page in pages) {
                            if (closed) break
                            send(room, page.associateWith { to[it] }, end, page.intersect(wake), budget)
                        }
                    }
                }
            }
            val last = ui.value
            ui.value = if (closed || last == null) null else last.copy(stage = CallStage.ENDED, group = false, groupMini = null,
                result = result, duration = status.info(room).elapsedSeconds, camera = false, audio = CallAudioState())
            publish()
            scope.launch {
                delay(if (result == R.string.rtc_end) 1_300L else 3_500L)
                if (ui.value?.id == id && ui.value?.stage == CallStage.ENDED) ui.value = null
            }
        }
    }
}
