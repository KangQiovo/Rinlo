package io.github.kangqiovo.rinlo

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import io.github.kangqiovo.rinlo.ui.RinloAppearance
import io.github.kangqiovo.rinlo.ui.CallAudioState
import io.github.kangqiovo.rinlo.ui.CallOutput
import io.github.kangqiovo.rinlo.ui.CallZoom
import io.github.kangqiovo.rinlo.chat.DirectChatFailure
import io.github.kangqiovo.rinlo.chat.DirectChatFailureReason
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.session.GroupSignal
import io.github.kangqiovo.rinlo.session.GroupSignalKind
import io.github.kangqiovo.rinlo.session.MoveStep
import io.github.kangqiovo.rinlo.session.RinloIceCandidate
import io.github.kangqiovo.rinlo.session.RinloInviteLifetimeMillis
import io.github.kangqiovo.rinlo.session.rinloIceGeneration
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection

private fun String.advertisesMode() = lineSequence().takeWhile { !it.startsWith("m=") }
    .any { it == "a=x-rinlo-mode:1" }

internal fun connectedSeconds(since: Long, now: Long): Long =
    if (since > 0L && now > since) (now - since) / 1000L else 0L

/** Translate the first caller stream event to this phone's monotonic time once.
 * Starting, reconnecting and fallback do not depend on subsequent wall-clock changes. */
internal class CallMediaClock {
    private var origin: Long? = null
    private var proposed = 0L
    var since = 0L
        private set

    fun connected(now: Long) {
        if (since == 0L) {
            since = now
            align()
        }
    }

    fun anchor(serverStart: Long, wallNow: Long, elapsedNow: Long) {
        if (origin != null || serverStart <= 0 || serverStart !in (wallNow - 90_000L)..(wallNow + 15_000L)) return
        origin = serverStart
        proposed = (elapsedNow - (wallNow - serverStart).coerceAtLeast(0L)).coerceAtLeast(1L)
        align()
    }

    private fun align() {
        // A wildly skewed phone clock or delayed signal must not reset a running call.
        if (since > 0L && proposed > 0L && proposed in (since - 5_000L)..(since + 5_000L)) since = proposed
    }

    fun seconds(now: Long, serverEnd: Long?): Long {
        if (since == 0L) return 0L
        val start = origin
        if (start != null && serverEnd != null && serverEnd >= start) return (serverEnd - start) / 1000L
        return connectedSeconds(since, now)
    }
}

internal enum class CallStage { RINGING, PERMISSION, PREPARING, DIALING, CONNECTING, ACTIVE, INTERRUPTED, ENDED }

// Passive ringing and pending permission prompts are not evidence of interaction.
internal fun CallStage?.keepsPresenceActive() = when (this) {
    CallStage.DIALING, CallStage.CONNECTING, CallStage.ACTIVE, CallStage.INTERRUPTED -> true
    null, CallStage.RINGING, CallStage.PERMISSION, CallStage.PREPARING, CallStage.ENDED -> false
}

internal data class CallUi(
    val id: String,
    val name: String,
    val video: Boolean,
    val stage: CallStage,
    val audio: CallAudioState = CallAudioState(),
    val mode: ModeUi = ModeUi(),
    val muted: Boolean = false,
    val camera: Boolean = false,
    val front: Boolean = true,
    val switchable: Boolean = false,
    val peerId: String = "",
    val compact: Boolean = false,
    val remoteVideo: Boolean = false,
    val poorNetwork: Boolean = false,
    val since: Long = 0L,
    val duration: Long = 0L,
    val result: Int = R.string.rtc_end,
    val media: RinloRtcMedia? = null,
    val group: Boolean = false,
    val groupMini: CallVideoSink? = null,
    val requestGroupCamera: Boolean = false,
) {
    // Window state never grants access to the microphone, camera or audio routing.
    val canMinimize get() = stage == CallStage.RINGING || canControlMedia

    // Keep the host and notification focus in sync through permission prompts and hangup.
    val showsMiniWindow get() = compact && (canMinimize || stage == CallStage.ENDED)

    // An unsolicited invitation may ring in the background, but only put a
    // pending invitation on top of other apps if the recipient minimized it.
    val canOverlay get() = canControlMedia || (stage == CallStage.RINGING && compact)

    val canControlMedia: Boolean
        get() = (media != null || group) && when (stage) {
            CallStage.DIALING, CallStage.CONNECTING, CallStage.ACTIVE, CallStage.INTERRUPTED -> true
            CallStage.RINGING, CallStage.PERMISSION, CallStage.PREPARING, CallStage.ENDED -> false
        }

    override fun toString() = "CallUi(stage=$stage)"
}

/** Owned by a login, not the Activity. Only the current call can access capture, routing and callbacks. */
internal class RinloCallController(
    context: Context,
    private val signalling: RinloCallSignalling,
    private val owner: String,
    private val ownId: String = owner,
    private val invitationClockMillis: () -> Long = SystemClock::elapsedRealtime,
) : NoticeCallWindow {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutable = MutableStateFlow<CallUi?>(null)
    val state = mutable.asStateFlow()
    override fun callStateFor(namespace: String) = state.takeIf { owner == namespace }

    // A stream of capture results must not invalidate the call host, chat or overlay.
    private val lens = MutableStateFlow<CallZoom?>(null)
    val zoomState = lens.asStateFlow()
    private var current: Session? = null
    private var closingClock: Pair<String, CallMediaClock>? = null
    private var closed = false
    private var outside: RinloAppearance? = null
    private var overlay: RinloCallOverlay? = null
    private val recent = LinkedHashSet<String>()
    val groups = (signalling as? MatrixSignalling)?.let {
        GroupCalls(app, scope, owner, ownId, it, mutable) { background(null) }
    }

    val transfers: CallTransfers? = (signalling as? MatrixSignalling)?.let { wire ->
        CallTransfers(scope, ownId, wire, { mutable.value },
            current = { current?.moveCall() ?: groups?.moveCall() },
            start = { pickup ->
                when {
                    mutable.value != null || closed -> false
                    pickup.request.group -> groups?.pickup(pickup) == true
                    else -> {
                        val request = pickup.request
                        recent.remove(request.call)
                        Session(pickup.room.id, pickup.room.peerId, request.call, request.video, pickup = pickup)
                            .show(pickup.room.label)
                        true
                    }
                }
            },
            stage = { peer -> if (peer.request.group) groups?.stageMove(peer) == true else current?.stageMove(peer) == true },
            rtc = { current?.receiveMove(it) },
            resolvePickup = { commit -> current?.resolvePickup(commit) ?: groups?.resolvePickup(commit) },
            resolvePeer = { commit -> current?.resolvePeer(commit) ?: groups?.resolvePeer(commit) },
            retire = { current?.finish(R.string.rtc_other_device) ?: groups?.retireMoved() },
        )
    }

    init {
        groups?.onEnded = { room, id -> transfers?.ended(room, id) }
        scope.launch {
            while (!closed) {
                try {
                    // A Wi-Fi handoff can briefly stop the Matrix observer while DTLS media
                    // is still healthy. Only retry an upstream transport failure. Revocation,
                    // invalid encryption and delivery-handler errors still fail closed.
                    signalling.incoming.retryWhen { failure, _ ->
                        val call = current ?: return@retryWhen false
                        val wait = call.retrySignalAfter(failure) ?: return@retryWhen false
                        delay(wait)
                        true
                    }.collect { event ->
                        current?.signalFailures = 0
                        receive(event)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    current?.finish(R.string.rtc_signal_failed)
                }
                delay(1_500L)
            }
        }
    }

    fun start(roomId: String, peerId: String, peerName: String, video: Boolean) {
        if ((signalling as? MatrixSignalling)?.callsAllowed() == false) return
        if (closed || current != null || groups?.active == true || roomId.isBlank() || peerId.isBlank()) return
        Session(roomId, peerId, UUID.randomUUID().toString(), video).show(peerName)
    }

    private fun receive(event: RinloCallEnvelope) {
        if ((signalling as? MatrixSignalling)?.callsAllowed() == false) return
        val signal = event.signal
        // Only a receipt for our own already-ended call may refine the brief final readout.
        // It never reopens media or controls another session.
        if (signal.type == "end_receipt") {
            val ui = mutable.value ?: return
            val clock = closingClock?.takeIf { it.first == event.roomId }?.second ?: return
            if (event.fromOwnDevice && signal.partyId == signalling.partyId && ui.id == signal.callId &&
                ui.peerId == event.peerId && ui.stage == CallStage.ENDED && ui.since > 0L && event.originMillis != null
            ) {
                mutable.value = ui.copy(duration = clock.seconds(SystemClock.elapsedRealtime(), event.originMillis))
                closingClock = null
            }
            return
        }
        if (signal.callId in recent) return
        if (signal.type == "offer") {
            val received = invitationClockMillis()
            val remaining = minOf(RinloInviteLifetimeMillis, event.remainingMillis(elapsed = received))
            if (event.fromOwnDevice || remaining <= 0L || signal.callId == current?.id ||
                !validRtcDescription(signal.sdp.orEmpty(), signal.video)) return
            // A wake can deliver a redial before the main-thread timeout catches up after
            // deep sleep. Retire an expired invitation before permanently declining the new one.
            val live = current?.takeIf { it.invitationCurrent() }
            if (groups?.active == true) {
                rememberEnded(signal.callId)
                scope.launch { signalling.send(event.roomId, RinloCallSignal(signal.callId, "busy")) }
                return
            }
            if (live != null) {
                // Simultaneous invitations converge on one call ID, never auto-answer either side.
                if (live.room == event.roomId && live.peerId == event.peerId &&
                    !live.incoming && live.party == null && signal.callId < live.id) {
                    live.finish(R.string.rtc_end, "hangup")
                } else {
                    rememberEnded(signal.callId)
                    scope.launch {
                        signalling.send(event.roomId, RinloCallSignal(signal.callId, "busy"))
                    }
                    return
                }
            }
            Session(event.roomId, event.peerId, signal.callId, signal.video, signal).show(event.peerName, received + remaining)
            return
        }
        val live = current
        if (signal.type in setOf("hangup", "reject") && live?.id != signal.callId) rememberEnded(signal.callId)
        if (live == null || event.roomId != live.room || signal.callId != live.id) return
        if (signal.type == "media_start") {
            val caller = if (live.incoming) live.party else signalling.partyId
            if (event.peerId == live.peerId && event.fromOwnDevice == !live.incoming && signal.partyId == caller) {
                event.originMillis?.let(live::anchor)
            }
            return
        }
        if (event.fromOwnDevice) {
            if (live.incoming && signal.type in setOf("answer", "hangup", "reject", "busy") &&
                mutable.value?.stage in setOf(CallStage.RINGING, CallStage.PERMISSION)) {
                live.finish(R.string.rtc_other_device)
            }
            return
        }
        if (event.peerId != live.peerId || (live.party != null && signal.partyId != live.party)) return
        when (signal.type) {
            "ice" -> live.addRemoteCandidate(signal)
            "answer" -> live.useAnswer(signal)
            "select" -> if (live.incoming) {
                if (signal.targetPartyId != signalling.partyId) live.finish(R.string.rtc_other_device)
                else live.selected()
            }
            "negotiate_offer", "negotiate_answer" -> live.receiveModeDescription(signal)
            "hangup" -> live.finish(R.string.rtc_end, serverEnd = event.originMillis)
            "reject" -> live.finish(R.string.rtc_rejected)
            "busy" -> live.finish(R.string.rtc_busy)
        }
    }

    private fun rememberEnded(id: String) {
        recent.add(id)
        if (recent.size > 256) recent.remove(recent.first())
    }

    fun validateRooms(rooms: List<DirectRoom>) {
        transfers?.validate(rooms)
        val call = current ?: return
        if (rooms.none { it.id == call.room && it.peerId == call.peerId && it.group == null &&
                !it.isSelf && it.membership == DirectMembership.JOINED }) {
            call.finish(R.string.rtc_end, "hangup")
        }
    }

    fun close() {
        closed = true
        groups?.close()
        current?.finish(R.string.rtc_end)
        mutable.value = null
        scope.cancel()
    }

    fun accept(id: String) {
        if (mutable.value?.let { it.group && it.id == id } == true) { groups?.accept(id); return }
        current?.takeIf { it.id == id && mutable.value?.stage == CallStage.RINGING }?.accept()
    }

    fun decline(id: String) {
        if (mutable.value?.let { it.group && it.id == id } == true) { groups?.decline(id); return }
        current?.takeIf { it.id == id && mutable.value?.stage == CallStage.RINGING }?.stop()
    }

    fun permissions(id: String) {
        if (mutable.value?.let { it.group && it.id == id } == true) { groups?.permissions(id); return }
        current?.takeIf { it.id == id && mutable.value?.stage == CallStage.PERMISSION }?.permissions()
    }

    fun end(id: String) {
        if (mutable.value?.let { it.group && it.id == id } == true) { groups?.end(id); return }
        if (mutable.value?.id != id) return
        val call = current
        if (call == null) mutable.value = null else call.stop()
    }

    fun resume() {
        background(null)
        if (mutable.value?.stage == CallStage.RINGING) current?.invitationCurrent()
    }

    fun background(appearance: RinloAppearance?) {
        outside = appearance
        if (appearance != null) current?.mode?.cancel()
        if (appearance == null) {
            overlay?.close()
            overlay = null
        } else {
            val ui = mutable.value ?: return
            if (ui.canOverlay && overlay == null && !closed) {
                overlay = RinloCallOverlay.open(app, this, ui.id, appearance)
            }
        }
    }

    fun restoreFromOverlay(id: String) {
        if (mutable.value?.let { it.group && it.id == id } == true) { groups?.restoreFromOverlay(id); return }
        current?.takeIf { it.id == id }?.foreground?.bringToFront()
    }

    fun minimize(id: String) {
        val ui = mutable.value?.takeIf { it.id == id && it.canMinimize } ?: return
        current?.mode?.cancel()
        if (ui.audio.choosing) dismissOutputs(id)
        mutable.value = mutable.value?.copy(compact = true)
    }

    fun expand(id: String) {
        val ui = mutable.value?.takeIf { it.id == id && it.compact } ?: return
        if (ui.stage == CallStage.RINGING && !ui.group && current?.invitationCurrent() != true) return
        mutable.value = ui.copy(compact = false)
    }

    fun mute(id: String) = control(id) {
        media?.mute(!muted)
        copy(muted = !muted)
    }

    fun camera(id: String) = control(id) {
        if (!video) return@control this
        media?.toggleCamera(!camera)
        lens.value = null
        copy(camera = !camera)
    }

    fun switchMode(id: String) {
        if (transfers?.busy != true && mutable.value?.stage == CallStage.ACTIVE) current?.takeIf { it.id == id }?.mode?.toggle()
    }

    fun answerMode(id: String, token: String, accept: Boolean) {
        val mode = current?.takeIf { it.id == id }?.mode ?: return
        if (accept) mode.accept(token) else mode.cancel(token)
    }

    fun modePermission(id: String, token: String) {
        current?.takeIf { it.id == id }?.mode?.permission(token,
            app.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }

    fun switchCamera(id: String) = control(id) {
        if (!video || !camera || !switchable) return@control this
        media?.switchCamera()
        lens.value = null
        copy(switchable = false)
    }

    fun zoom(id: String, source: CallZoom, ratio: Float) {
        val ui = mutable.value ?: return
        val active = lens.value ?: return
        if (ui.id != id || !ui.canControlMedia || !ui.video || !ui.camera || !ratio.isFinite()) return
        if (active.cameraId != source.cameraId || active.captureSession != source.captureSession ||
            active.digital != source.digital || active.minRatio != source.minRatio || active.maxRatio != source.maxRatio) return
        ui.media?.zoom(source.cameraId, ratio.coerceIn(active.minRatio, active.maxRatio), source.captureSession)
    }

    private fun control(id: String, action: CallUi.() -> CallUi) {
        val ui = mutable.value ?: return
        if (ui.id == id && ui.canControlMedia && current?.isPickingUp != true) mutable.value = ui.action()
    }

    private fun audioOutputs(id: String): CallAudioRouter? {
        val ui = mutable.value ?: return null
        if (ui.id != id || !ui.canControlMedia) return null
        if (ui.group) return groups?.audio(id)
        return current?.takeIf { it.id == id }?.foreground?.outputs
    }

    fun speaker(id: String, displayed: CallAudioState) { audioOutputs(id)?.open(displayed) }
    fun selectOutput(id: String, output: CallOutput) { audioOutputs(id)?.select(output) }
    fun dismissOutputs(id: String) { audioOutputs(id)?.dismiss() }

    private inner class Session(
        val room: String,
        val peerId: String,
        val id: String,
        val video: Boolean,
        val invitation: RinloCallSignal? = null,
        private var pickup: CallPickup? = null,
    ) : RinloRtcMedia.Listener {
        val isPickingUp get() = pickup != null
        var incoming = invitation != null
        var party = invitation?.partyId ?: pickup?.request?.device
        private var staged: MovingPeer? = null
        private var stageLane: CallIceDelivery? = null
        private var preparingReplacement = false
        private var replacing = false
        private val earlyIce = mutableListOf<IceCandidate>()
        private val pickupAt = SystemClock.elapsedRealtime()
        private var skipNewStart = pickup != null
        private var media: RinloRtcMedia? = null
        private val queued = ArrayList<RinloCallSignal>()
        private fun iceLane() = CallIceDelivery(scope, id) { signal ->
            if (current !== this@Session) false
            else pickup?.let { it.send(MoveStep.ICE, signal.moveIce(it.request.nonce)) } ?: signalling.send(room, signal)
        }
        private var trickle = iceLane()
        private var restartGeneration = 0
        private var restartDelay: Job? = null
        private var restartSend: Job? = null
        private var sending = false
        private var peerCapable = invitation?.sdp?.advertisesMode() == true
        private var localCapable = false
        private var selected = false
        private var startedNegotiation = false
        private var sentNegotiation = false
        private var receivedNegotiation = false
        private var waitingOffer: Pair<String, Long>? = null
        private var inviteExpiresAt: Long? = null
        private var timeout: Job? = null
        private var prepare: Job? = null
        var signalFailures = 0
        private var lastSignalFailure = 0L

        fun moveCall(): MoveCall? {
            val ui = mutable.value ?: return null
            if (ui.stage != CallStage.ACTIVE || !selected || ui.since <= 0 || ui.mode.step != ModeStep.IDLE ||
                pickup != null || staged != null) return null
            return MoveCall(room, id, ui.video, (SystemClock.elapsedRealtime() - ui.since).coerceAtLeast(0L),
                ui.muted, mapOf(peerId to (party ?: return null)), camera = ui.video && ui.camera)
        }

        private fun RinloCallSignal.moveIce(token: String) = GroupSignal(GroupSignalKind.ICE, id,
            token, token, token, ice = listOf(RinloIceCandidate(checkNotNull(candidate), line, mid)) + additionalCandidates)

        fun stageMove(peer: MovingPeer): Boolean {
            if (moveCall() == null || media == null) return false
            staged = peer
            stageLane = CallIceDelivery(scope, id) { signal ->
                staged === peer && peer.send(MoveStep.ICE, signal.moveIce(peer.request.nonce))
            }
            return true
        }

        fun receiveMove(signal: GroupSignal) {
            val rtc = media ?: return
            when (signal.kind) {
                GroupSignalKind.OFFER -> {
                    val peer = staged ?: return
                    if (preparingReplacement || !validRtcDescription(signal.sdp, peer.request.video)) return
                    preparingReplacement = true
                    scope.launch {
                        val turn = signalling.turn()
                        if (staged !== peer || current !== this@Session) return@launch
                        rtc.prepareReplacement(turn, signal.sdp,
                            onAnswer = { sdp ->
                                scope.launch {
                                    if (staged !== peer) return@launch
                                    val answer = signal.copy(kind = GroupSignalKind.ANSWER, sdp = sdp)
                                    if (!peer.send(MoveStep.ANSWER, answer)) peer.cancelled()
                                    else if (staged === peer) stageLane?.descriptionSent()
                                }
                            },
                            onIce = { ice ->
                                if (staged === peer) stageLane?.offer(RinloIceCandidate(ice.sdp, ice.sdpMLineIndex, ice.sdpMid))
                            },
                            onReady = peer.connected, fail = peer.cancelled)
                        replacing = true
                        earlyIce.forEach(rtc::replacementIce)
                        earlyIce.clear()
                    }
                }
                GroupSignalKind.ANSWER -> if (pickup != null && !peerCapable && validRtcDescription(signal.sdp, video)) {
                    peerCapable = signal.sdp.advertisesMode()
                    rtc.answer(signal.sdp)
                }
                GroupSignalKind.ICE -> signal.ice.forEach {
                    val candidate = IceCandidate(it.mid, it.line, it.sdp)
                    if (pickup != null) rtc.ice(candidate)
                    else if (staged != null) {
                        if (replacing) rtc.replacementIce(candidate)
                        else if (earlyIce.size < 128) earlyIce.add(candidate)
                    }
                }
                else -> Unit
            }
        }

        fun resolvePickup(commit: Boolean) {
            val receiving = pickup ?: return
            if (!commit) return finish(R.string.rtc_signal_failed)
            pickup = null
            selected = true
            media?.mute(receiving.request.muted)
            if (receiving.request.camera) media?.toggleCamera(true)
            update { copy(muted = receiving.request.muted, camera = receiving.request.camera) }
            connection(PeerConnection.PeerConnectionState.CONNECTED)
        }

        fun resolvePeer(commit: Boolean) {
            val peer = staged ?: return
            staged = null
            preparingReplacement = false
            replacing = false
            earlyIce.clear()
            stageLane?.close()
            stageLane = null
            media?.resolveReplacement(commit)
            if (!commit) return
            party = peer.request.device
            incoming = true
            restartDelay?.cancel()
            restartSend?.cancel()
            restartGeneration = 0
            trickle.close()
            trickle = iceLane().also { it.descriptionSent() }
            mode.ready(false)
            startedNegotiation = false
            sentNegotiation = false
            receivedNegotiation = false
            waitingOffer = null
            localCapable = true
            peerCapable = true
            selected = true
            timeout?.cancel()
            update { copy(stage = CallStage.ACTIVE) }
        }

        fun retrySignalAfter(failure: Throwable): Long? {
            val ui = mutable.value ?: return null
            if (ui.since == 0L || ui.stage !in setOf(CallStage.ACTIVE, CallStage.INTERRUPTED)) return null
            if (failure !is IOException &&
                !(failure is DirectChatFailure && failure.reason == DirectChatFailureReason.OPERATION_FAILED)
            ) return null
            val now = SystemClock.elapsedRealtime()
            if (now - lastSignalFailure > 16_000L) signalFailures = 0
            lastSignalFailure = now
            // Keep transient signalling loss from ending a media recovery window early.
            if (signalFailures >= 9) return null
            return 350L shl minOf(signalFailures++, 3)
        }

        val foreground = CallForeground(app, video,
            privateDetails = { app.hideChatDetails(owner, ownId, room) },
            answer = { this@RinloCallController.accept(id) }, stop = { stop() },
            decline = { this@RinloCallController.decline(id) },
            restore = { expand(id) },
            fail = { failed(R.string.rtc_media_failed) },
            ready = { begin() },
            routeChanged = { outputs -> update { copy(audio = outputs) } },
        )

        val mode = CallModeExchange(scope,
            canUpgrade = {
                val ui = mutable.value
                current === this && transfers?.busy != true && outside == null && ui?.stage == CallStage.ACTIVE && !ui.compact &&
                    !ui.audio.choosing && !ui.video
            },
            isVideo = { mutable.value?.video == true },
            send = { media?.sendMode(it) == true },
            setVideo = ::changeMode,
            publish = { state -> update { copy(mode = state) } },
        )

        override fun modeReady(ready: Boolean) = mode.ready(ready)
        override fun modeMessage(message: String) = mode.receive(message)
        override fun videoModeFailed() = mode.voice(failed = true)

        private fun changeMode(enable: Boolean): Boolean {
            if (current !== this) return false
            val rtc = media ?: return false
            if (enable && (app.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED ||
                    !foreground.changeVideo(true, clock.since))) return false
            val accepted = rtc.setVideoMode(enable)
            if (!enable || !accepted) foreground.changeVideo(false, clock.since)
            if (enable && !accepted) return false
            lens.value = null
            update { copy(video = enable, camera = enable, remoteVideo = false, switchable = false) }
            outside?.let {
                overlay?.close()
                overlay = null
                background(it)
            }
            return true
        }

        fun show(name: String, deadlineElapsed: Long = 0L) {
            if (incoming) {
                if (invitationClockMillis() >= deadlineElapsed) return
                inviteExpiresAt = deadlineElapsed
            }
            closingClock = null
            current = this
            foreground.displayName = name
            mutable.value = CallUi(id, name, video, if (incoming) CallStage.RINGING else CallStage.PERMISSION, peerId = peerId)
            if (incoming && current === this) {
                val remaining = deadlineElapsed - invitationClockMillis()
                if (remaining <= 0L) {
                    finish(R.string.rtc_missed)
                    return
                }
                deadline(remaining, R.string.rtc_missed)
                foreground.ring(owner, room, checkNotNull(invitation), remaining, ownId = ownId)
            }
        }

        private fun update(change: CallUi.() -> CallUi) {
            if (current === this) mutable.value = mutable.value?.change()
        }

        // Main-thread delays pause in deep sleep. Recheck the original invitation before
        // accepting, acquiring media or sending an answer after an unlock or permission prompt.
        fun invitationCurrent(): Boolean {
            if (current !== this) return false
            val expiry = inviteExpiresAt ?: return true
            if (invitationClockMillis() < expiry) return true
            finish(R.string.rtc_missed)
            return false
        }

        fun accept() {
            if (!invitationCurrent()) return
            foreground.stopRing()
            // Answering from the system notification can bypass the expanded sheet.
            update { copy(stage = CallStage.PERMISSION, compact = false) }
        }

        fun permissions() {
            if (!invitationCurrent()) return
            fun allowed(permission: String) = app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
            if (!allowed(Manifest.permission.RECORD_AUDIO) || video && !allowed(Manifest.permission.CAMERA)) {
                finish(if (video) R.string.rtc_video_permission else R.string.rtc_voice_permission, if (incoming) "reject" else null)
                return
            }
            update { copy(stage = CallStage.PREPARING) }
            deadline(25_000L, R.string.rtc_connection_failed)
            if (!foreground.begin()) failed(R.string.rtc_media_failed)
        }

        private fun begin() {
            if (!invitationCurrent()) return
            prepare = scope.launch {
                val relay = signalling.turn()
                if (!invitationCurrent()) return@launch
                val rtc = RinloRtcMedia(app, video, this@Session)
                media = rtc
                rtc.open(relay, invitation?.sdp, deferCamera = pickup != null)
                if (pickup != null) rtc.mute(true)
                if (incoming) drainCandidates()
            }
        }

        override fun localDescription(sdp: String) {
            if (!invitationCurrent()) return
            inviteExpiresAt = null
            sending = true
            localCapable = sdp.advertisesMode()
            val receiving = pickup
            if (receiving != null) {
                val key = receiving.request.nonce
                update { copy(stage = CallStage.CONNECTING, media = this@Session.media, muted = true, camera = false) }
                scope.launch {
                    val offer = GroupSignal(GroupSignalKind.OFFER, id, key, key, key, sdp)
                    if (!receiving.send(MoveStep.OFFER, offer)) receiving.cancelled()
                    else if (current === this@Session) trickle.descriptionSent()
                }
                return
            }
            val type = if (incoming) "answer" else "offer"
            update { copy(stage = if (incoming) CallStage.CONNECTING else CallStage.DIALING, media = this@Session.media, camera = video) }
            outside?.let(::background)
            scope.launch {
                val ok = signalling.send(room, RinloCallSignal(id, type, video, sdp = sdp))
                if (current !== this@Session) return@launch
                if (!ok) {
                    failed(R.string.rtc_signal_failed)
                    return@launch
                }
                if (mutable.value?.stage == CallStage.DIALING) deadline(RinloInviteLifetimeMillis, R.string.rtc_no_answer)
                if (mutable.value?.stage == CallStage.CONNECTING) deadline(24_000L, R.string.rtc_connection_failed)
                trickle.descriptionSent()
            }
        }

        fun useAnswer(signal: RinloCallSignal) {
            if (incoming || party != null || mutable.value?.stage != CallStage.DIALING) return
            val sdp = signal.sdp ?: return
            if (!validRtcDescription(sdp, video)) return
            party = signal.partyId
            peerCapable = sdp.advertisesMode()
            update { copy(stage = CallStage.CONNECTING) }
            deadline(24_000L, R.string.rtc_connection_failed)
            media?.answer(sdp)
            drainCandidates()
            scope.launch {
                if (signalling.send(room, RinloCallSignal(id, "select", targetPartyId = signal.partyId))) selected()
            }
        }

        // Only the selected party may extend the original peer connection. Early clients
        // simply ignore the optional capability, keeping their normal voice/video SDP.
        fun selected() {
            if (current !== this || party == null || !sending) return
            selected = true
            startNegotiationIfReady()
        }

        private fun startNegotiationIfReady() {
            if (!selected || !localCapable || !peerCapable || startedNegotiation ||
                current !== this || mutable.value?.stage != CallStage.ACTIVE) return
            val rtc = media ?: return
            if (incoming) {
                val (sdp, until) = waitingOffer ?: return
                waitingOffer = null
                if (SystemClock.elapsedRealtime() >= until) return
                startedNegotiation = true
                rtc.receiveNegotiation(true, sdp)
            } else {
                startedNegotiation = true
                rtc.negotiateMode()
            }
        }

        fun receiveModeDescription(signal: RinloCallSignal) {
            val sdp = signal.sdp ?: return
            if (!localCapable || !peerCapable || signal.partyId != party ||
                !sending || current !== this || incoming != (signal.type == "negotiate_offer")) return
            val generation = sdp.rinloIceGeneration() ?: return
            if (generation > 0) {
                if (selected && receivedNegotiation && clock.since > 0L) media?.acceptIceRestart(incoming, sdp)
                return
            }
            if (receivedNegotiation) return
            if (incoming) {
                // Matrix sync can deliver the offer just before select_answer or ICE connected.
                if (startedNegotiation) return
                receivedNegotiation = true
                waitingOffer = sdp to (SystemClock.elapsedRealtime() + 15_000L)
                startNegotiationIfReady()
            } else if (selected && startedNegotiation && sentNegotiation) {
                receivedNegotiation = true
                media?.receiveNegotiation(false, sdp)
            }
        }

        override fun localNegotiation(offer: Boolean, sdp: String) {
            if (current !== this || sentNegotiation || !startedNegotiation || offer == incoming) return
            sentNegotiation = true
            val type = if (offer) "negotiate_offer" else "negotiate_answer"
            scope.launch {
                val delivered = signalling.send(room, RinloCallSignal(id, type, video, sdp = sdp))
                if (!delivered && current === this@Session && (!offer || !receivedNegotiation)) media?.negotiationFailed()
            }
        }

        override fun localCandidate(candidate: IceCandidate) {
            if (current === this) trickle.offer(RinloIceCandidate(candidate.sdp, candidate.sdpMLineIndex, candidate.sdpMid))
        }

        override fun iceRegathering(generation: Int) {
            if (current !== this || generation <= restartGeneration) return
            restartGeneration = generation
            restartSend?.cancel()
            trickle.close()
            trickle = iceLane()
        }

        override fun iceCancelled(generation: Int) {
            if (current !== this || generation != restartGeneration) return
            restartSend?.cancel()
            trickle.descriptionSent()
        }

        override fun iceRestart(offer: Boolean, generation: Int, sdp: String) {
            if (current !== this || generation != restartGeneration || offer == incoming || !selected) return
            val signal = RinloCallSignal(id, if (offer) "negotiate_offer" else "negotiate_answer", sdp = sdp)
            val lane = trickle
            restartSend = scope.launch {
                // No new invite or media consent. Retry this exact generation only, so
                // repeated deliveries are idempotent under the receiver's replay filter.
                withTimeoutOrNull(11_000L) {
                    for (backoff in longArrayOf(0L, 450L, 1_000L, 1_800L)) {
                        delay(backoff)
                        if (current !== this@Session || trickle !== lane) return@withTimeoutOrNull
                        if (withTimeoutOrNull(3_000L) { signalling.send(room, signal) } == true) {
                            lane.descriptionSent()
                            break
                        }
                    }
                }
            }
        }

        override fun localCandidatesRemoved(addresses: Set<String>) = trickle.withdraw(addresses)

        fun addRemoteCandidate(signal: RinloCallSignal) {
            if (party == null || media == null) {
                if (queued.size < 128 && signal !in queued) queued.add(signal)
            } else if (signal.partyId == party && signal.candidate != null) {
                media?.ice(IceCandidate(signal.mid, signal.line, signal.candidate ?: return))
            }
        }

        private fun drainCandidates() {
            queued.toList().also { queued.clear() }.forEach(::addRemoteCandidate)
        }

        override fun camera(front: Boolean, canSwitch: Boolean) {
            update { copy(front = front, switchable = canSwitch) }
        }

        override fun zoom(value: CallZoom?) {
            if (current !== this) return
            val ui = mutable.value ?: return
            lens.value = value.takeIf { ui.video && ui.camera && ui.stage != CallStage.ENDED }
        }

        private var quality: Job? = null
        private val clock = CallMediaClock()
        private var inheritedSince: Long? = null

        fun anchor(origin: Long) {
            val ui = mutable.value ?: return
            if (ui.stage !in setOf(CallStage.CONNECTING, CallStage.ACTIVE, CallStage.INTERRUPTED)) return
            clock.anchor(origin, System.currentTimeMillis(), SystemClock.elapsedRealtime())
            if (clock.since > 0L && clock.since != ui.since) {
                update { copy(since = clock.since) }
                foreground.connected(clock.since)
            }
        }

        override fun firstRemoteFrame() {
            update { if (this.video && media?.remote?.hasVideo() == true) copy(remoteVideo = true) else this }
        }

        override fun quality(poor: Boolean, hasVideo: Boolean) {
            update { copy(poorNetwork = poor, remoteVideo = this.video && hasVideo) }
        }

        override fun iceFailed() {
            if (current !== this) return
            if (clock.since == 0L) failed(R.string.rtc_connection_failed)
            else connection(PeerConnection.PeerConnectionState.DISCONNECTED)
        }

        override fun connection(state: PeerConnection.PeerConnectionState) {
            if (current !== this) return
            when (state) {
                PeerConnection.PeerConnectionState.CONNECTED -> {
                    timeout?.cancel()
                    restartDelay?.cancel()
                    pickup?.let { receiving ->
                        val start = (pickupAt - receiving.request.elapsedMs).coerceAtLeast(1L)
                        if (clock.since == 0L) {
                            inheritedSince = start
                            receiving.connected()
                        }
                        return
                    }
                    val first = clock.since == 0L
                    clock.connected(inheritedSince ?: SystemClock.elapsedRealtime())
                    update { copy(stage = CallStage.ACTIVE, since = clock.since) }
                    startNegotiationIfReady()
                    if (first) {
                        foreground.connected(clock.since)
                        if (!incoming && !skipNewStart && party != null) {
                            val ui = mutable.value ?: return
                            scope.launch {
                                signalling.send(room, RinloCallSignal(id, "media_start", video = video,
                                    audioMuted = ui.muted, videoMuted = !ui.camera))
                            }
                        }
                        quality = scope.launch {
                            while (current === this@Session) {
                                media?.sample()
                                delay(2_000L)
                            }
                        }
                    }
                }
                PeerConnection.PeerConnectionState.CONNECTING, PeerConnection.PeerConnectionState.DISCONNECTED -> {
                    if (clock.since == 0L && state == PeerConnection.PeerConnectionState.CONNECTING) return
                    if (mutable.value?.stage == CallStage.INTERRUPTED) return
                    mode.cancel()
                    update { copy(stage = CallStage.INTERRUPTED) }
                    deadline(16_000L, R.string.rtc_interrupted)
                    if (!incoming && selected && clock.since > 0L) restartDelay = scope.launch {
                        // Let a newly gathered route take over first. An ICE restart
                        // cannot race a concurrent offer: only the original caller initiates.
                        delay(2_500L)
                        if (current === this@Session && mutable.value?.stage == CallStage.INTERRUPTED) {
                            media?.requestIceRestart()
                        }
                    }
                }
                PeerConnection.PeerConnectionState.FAILED, PeerConnection.PeerConnectionState.CLOSED ->
                    failed(R.string.rtc_connection_failed)
                else -> Unit
            }
        }

        private fun deadline(ms: Long, problem: Int) {
            timeout?.cancel()
            timeout = scope.launch {
                delay(ms)
                if (current === this@Session) finish(problem, if (sending) "hangup" else null)
            }
        }

        fun stop() = finish(R.string.rtc_end, if (incoming && !sending) "reject" else if (sending) "hangup" else null)

        override fun failed(problem: Int) = finish(problem, if (sending) "hangup" else if (incoming) "reject" else null)

        fun finish(result: Int, message: String? = null, serverEnd: Long? = null) {
            if (current !== this) return
            val ui = mutable.value ?: return
            val duration = clock.seconds(SystemClock.elapsedRealtime(), serverEnd)
            closingClock = (room to clock).takeIf { ui.since > 0L && message == "hangup" }
            val interrupted = ui.since > 0L && (ui.stage == CallStage.INTERRUPTED ||
                result !in setOf(R.string.rtc_end, R.string.rtc_other_device))
            mode.close()
            restartDelay?.cancel()
            restartSend?.cancel()
            trickle.close()
            quality?.cancel()
            background(null)
            if (ui.since > 0L && !closed && result != R.string.rtc_other_device) {
                // Account-bound timing supplements the encrypted call events. It must never block cleanup.
                runCatching { signalling.recordEnd(room, peerId, id, duration, interrupted) }
            }
            lens.value = null
            update { copy(stage = CallStage.ENDED, audio = CallAudioState(), media = null, duration = duration, remoteVideo = false,
                result = if (interrupted) R.string.rtc_interrupted else result) }
            current = null
            stageLane?.close()
            transfers?.ended(room, id)
            rememberEnded(id)
            timeout?.cancel()
            prepare?.cancel()
            media?.close()
            foreground.finish()
            if (incoming && ui.stage == CallStage.RINGING && message == null &&
                !closed && result in setOf(R.string.rtc_missed, R.string.rtc_end)) {
                runCatching { postMissedCall(app, owner, room, ui.name, video, id, ownId) }
            }
            if (message != null && pickup == null) scope.launch { signalling.send(room, RinloCallSignal(id, message)) }
            scope.launch {
                delay(if (result == R.string.rtc_end) 1300L else 3_800L)
                if (closingClock?.second === clock) closingClock = null
                if (mutable.value?.id == id && mutable.value?.stage == CallStage.ENDED) mutable.value = null
            }
        }
    }
}
