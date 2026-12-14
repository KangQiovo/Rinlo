package io.github.kangqiovo.rinlo

import android.content.Context
import android.os.SystemClock
import io.github.kangqiovo.rinlo.session.GroupSeat
import io.github.kangqiovo.rinlo.session.GroupSignal
import io.github.kangqiovo.rinlo.session.GroupSignalKind
import io.github.kangqiovo.rinlo.session.RinloIceCandidate
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection

internal fun callToken() = UUID.randomUUID().toString()

/** Each pair has one deterministic offerer. No endpoint forwards or mixes another user's media. */
internal class GroupCallMesh(
    app: Context,
    private val scope: CoroutineScope,
    private val call: String,
    private val self: GroupSeat,
    private val send: suspend (GroupSeat, GroupSignal) -> Boolean,
    private val changed: () -> Unit,
    private val onCamera: (Boolean, Boolean, Boolean) -> Unit,
    private val onFailure: () -> Unit,
) : GroupRtcMedia.Listener {
    val media = GroupRtcMedia(app, this)
    // Key by admission tag so a replacement can connect before the original leaves.
    private val links = mutableMapOf<String, Link>()
    var pickingUp = false
    var replacement: GroupSeat? = null
    private fun offerTo(seat: GroupSeat) = pickingUp || (seat != replacement && self.tag < seat.tag)
    private fun isProvisional(seat: GroupSeat) = replacement == seat
    fun connected(seat: GroupSeat) = links[seat.tag]?.let { it.seat == seat && it.connected } == true
    private class Pending(val sender: GroupSeat, val signal: GroupSignal, val at: Long)
    private val early = ArrayDeque<Pending>()
    private val rejected = mutableSetOf<String>()
    private var closed = false

    private inner class Link(val seat: GroupSeat, val id: String) {
        val remote = CallVideoSink()
        val started = SystemClock.elapsedRealtime()
        var connected = false
        var poor = false
        var streaming = false
        var retry: Job? = null
        var description: Job? = null
        var received = false
        val trickle = CallIceDelivery(scope, call) { batch ->
            if (!current()) return@CallIceDelivery true
            val first = RinloIceCandidate(checkNotNull(batch.candidate), batch.line, batch.mid)
            send(seat, packet(GroupSignalKind.ICE).copy(ice = listOf(first) + batch.additionalCandidates))
        }
        fun current() = !closed && links[seat.tag] === this
        fun packet(kind: GroupSignalKind) = GroupSignal(kind, call, self.tag, seat.tag, id)
        fun close() {
            description?.cancel()
            retry?.cancel()
            trickle.close()
            rejected.add(id)
            media.remove(id)
            remote.receive(false)
        }
        fun repairAfter(timeout: Long) {
            retry?.cancel()
            retry = scope.launch {
                delay(timeout)
                if (!current() || connected) return@launch
                if (offerTo(seat)) replace(seat, callToken())
                else {
                    send(seat, packet(GroupSignalKind.REPAIR))
                    if (current() && !connected) repairAfter(12_000)
                }
            }
        }
    }

    private fun visible() = links.values.filterNot { isProvisional(it.seat) }
    val connected get() = visible().filter { it.connected }.mapTo(mutableSetOf()) { it.seat.user }
    val poor get() = visible().filter { it.poor }.mapTo(mutableSetOf()) { it.seat.user }
    val videos get() = visible().filter { it.streaming && it.connected }.associate { it.seat.user to it.remote }

    private fun replace(seat: GroupSeat, id: String): Link {
        links.remove(seat.tag)?.close()
        val link = Link(seat, id)
        links[seat.tag] = link
        media.add(id, offerTo(seat), link.remote)
        link.repairAfter(20_000)
        changed()
        return link
    }

    private var permitted = emptyMap<String, GroupSeat>()
    fun sync(seats: List<GroupSeat>) {
        val provisional = replacement?.takeIf { next -> seats.any { it.user == next.user } }
        val next = (seats + listOfNotNull(provisional)).filter { it.user != self.user }.associateBy { it.tag }
        if (permitted == next || closed) return
        permitted = next
        for ((user, link) in links.toMap()) if (next[user] != link.seat) links.remove(user)?.close()
        for (seat in next.values) if (offerTo(seat) && seat.tag !in links) replace(seat, callToken())
        // An encrypted offer may overtake the host roster. Only replay after matching both device and tag.
        prunePending()
        val waiting = early.filter { permitted[it.sender.tag] == it.sender }
        early.removeAll { permitted[it.sender.tag] == it.sender }
        waiting.forEach { receive(it.sender, it.signal) }
        changed()
    }

    private fun prunePending() {
        val cutoff = SystemClock.elapsedRealtime() - 20_000L
        early.removeAll { it.at < cutoff || it.signal.link in rejected }
    }

    fun receive(sender: GroupSeat, signal: GroupSignal) {
        if (closed || signal.call != call || signal.to != self.tag || signal.tag != sender.tag ||
            sender.user == self.user || signal.link in rejected) return
        val known = links[sender.tag]
        val offer = signal.kind == GroupSignalKind.OFFER
        if (permitted[sender.tag] != sender || signal.kind == GroupSignalKind.ICE && signal.link != known?.id) {
            if ((offer || signal.kind == GroupSignalKind.ICE) && !offerTo(sender)) {
                prunePending()
                if (early.size >= 128) early.removeFirst()
                early.addLast(Pending(sender, signal, SystemClock.elapsedRealtime()))
            }
            return
        }
        if (offer && !offerTo(sender) && !validRtcDescription(signal.sdp, true)) return
        val link = when {
            known?.id == signal.link -> known
            offer && !offerTo(sender) && links.values.none { it.id == signal.link } ->
                replace(sender, signal.link)
            else -> return
        }
        when (signal.kind) {
            GroupSignalKind.OFFER, GroupSignalKind.ANSWER -> {
                if (link.received || offer != (!offerTo(sender)) || !validRtcDescription(signal.sdp, true)) return
                link.received = true
                media.description(link.id, offer, signal.sdp)
                prunePending()
                val candidates = early.filter { it.sender == sender && it.signal.link == link.id }
                early.removeAll { it.sender == sender && it.signal.link == link.id }
                candidates.forEach { receive(it.sender, it.signal) }
            }
            GroupSignalKind.ICE -> signal.ice.forEach { media.candidate(link.id, IceCandidate(it.mid, it.line, it.sdp)) }
            GroupSignalKind.REPAIR -> if (offerTo(sender) && SystemClock.elapsedRealtime() - link.started >= 3_000)
                replace(sender, callToken())
            else -> Unit
        }
    }

    private fun link(key: String) = links.values.firstOrNull { it.id == key && it.current() }

    override fun description(peer: String, offer: Boolean, sdp: String) {
        val link = link(peer) ?: return
        val kind = if (offer) GroupSignalKind.OFFER else GroupSignalKind.ANSWER
        link.description = scope.launch {
            val packet = link.packet(kind).copy(sdp = sdp)
            for (wait in listOf(0L, 700L, 1_800L)) {
                delay(wait)
                if (!link.current()) return@launch
                if (send(link.seat, packet)) {
                    if (link.current()) link.trickle.descriptionSent()
                    return@launch
                }
            }
            if (link.current()) failed(peer)
        }
    }

    override fun candidate(peer: String, ice: IceCandidate) {
        link(peer)?.trickle?.offer(RinloIceCandidate(ice.sdp, ice.sdpMLineIndex, ice.sdpMid))
    }

    override fun connection(peer: String, state: PeerConnection.PeerConnectionState) {
        val link = link(peer) ?: return
        when (state) {
            PeerConnection.PeerConnectionState.CONNECTED -> {
                link.connected = true
                link.retry?.cancel()
                link.poor = false
            }
            PeerConnection.PeerConnectionState.DISCONNECTED -> {
                link.connected = false
                link.poor = true
                link.repairAfter(7_000)
            }
            PeerConnection.PeerConnectionState.FAILED, PeerConnection.PeerConnectionState.CLOSED -> failed(peer)
            else -> return
        }
        changed()
    }

    override fun quality(peer: String, poor: Boolean, video: Boolean) {
        val link = link(peer) ?: return
        if (link.streaming == video && link.poor == poor) return
        link.streaming = video
        link.poor = poor
        changed()
    }
    override fun camera(enabled: Boolean, front: Boolean, canFlip: Boolean) {
        if (!closed) onCamera(enabled, front, canFlip)
    }
    override fun failed(peer: String?) {
        if (closed) return
        if (peer == null) return onFailure()
        val link = link(peer) ?: return
        link.connected = false
        link.poor = true
        link.repairAfter(3_000)
        changed()
    }

    fun close() {
        closed = true
        early.clear()
        links.values.forEach { it.close() }
        links.clear()
        media.close()
    }
}
