package io.github.kangqiovo.rinlo

import android.os.Handler
import android.os.SystemClock
import io.github.kangqiovo.rinlo.session.RinloIceGenerationPrefix
import io.github.kangqiovo.rinlo.session.rinloIceGeneration
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription

internal const val ICE_RESTART_CAPABILITY = "a=x-rinlo-ice-restart:1"

internal fun String.advertisesIceRestart(): Boolean =
    lineSequence().takeWhile { !it.startsWith("m=") }.count { it == ICE_RESTART_CAPABILITY } == 1

internal fun String.withSessionAttribute(attribute: String): String {
    val firstMedia = indexOf("\nm=")
    require(firstMedia >= 0)
    return substring(0, firstMedia + 1) + attribute + "\r\n" + substring(firstMedia + 1)
}

// The existing voice/video and ordered control channel must keep the same media IDs,
// bundling and authenticated DTLS certificate. ICE, not the user or media, is changing.
internal fun validIceReplacement(previous: String?, update: String): Boolean {
    if (previous == null || !validModeDescription(previous) || !validModeDescription(update)) return false
    fun String.attributes(prefix: String) = lineSequence().filter { it.startsWith(prefix) }.toList()
    fun String.layout() = lineSequence().filter {
        it.startsWith("m=") || it.startsWith("a=mid:") || it.startsWith("a=group:BUNDLE ") ||
            it.startsWith("a=sctp-port:") || it in setOf("a=inactive", "a=recvonly", "a=sendonly", "a=sendrecv")
    }.map { if (it.startsWith("m=")) it.substringBefore(' ') else it }.toList()
    if (previous.layout() != update.layout()) return false
    val cert = previous.attributes("a=fingerprint:").distinct().singleOrNull() ?: return false
    if (cert != update.attributes("a=fingerprint:").distinct().singleOrNull()) return false
    return listOf("a=ice-ufrag:", "a=ice-pwd:").all { prefix ->
        val before = previous.attributes(prefix).distinct().singleOrNull()
        val after = update.attributes(prefix).distinct().singleOrNull()
        before != null && after != null && after.length > prefix.length && before != after
    }
}

/**
 * Uses libwebrtc's ICE restart on the existing PeerConnection. The original caller
 * alone offers, so concurrent radio changes cannot cause offer glare. All mutable
 * state is confined to the RTC worker, including callbacks and watchdog expiry.
 */
internal class CallIceRestart(
    private val main: Handler,
    private val serial: (() -> Unit) -> Unit,
    private val gathering: (Int) -> Unit,
    private val publish: (offer: Boolean, generation: Int, sdp: String) -> Unit,
    private val cancelled: (Int) -> Unit,
) {
    private var generation = 0
    private var active: PeerConnection? = null
    private var awaitingAnswer = false
    private var lastOffer = 0L
    private var deadline: Runnable? = null
    private var gathered: Runnable? = null

    fun start(pc: PeerConnection) {
        if (generation == Int.MAX_VALUE || !canBegin(pc)) return
        begin(pc, generation + 1)
        guarded(generation) {
            pc.restartIce()
            create(pc, offer = true)
        }
    }

    fun receive(pc: PeerConnection, offer: Boolean, sdp: String) {
        val next = sdp.rinloIceGeneration() ?: return
        if (next <= 0) return
        if (offer) {
            if (next <= generation || !canBegin(pc)) return
        } else if (next != generation || active !== pc || !awaitingAnswer) return
        if (!validIceReplacement(pc.remoteDescription?.description, sdp)) return
        if (offer) begin(pc, next)
        awaitingAnswer = false
        guarded(next) {
            val type = if (offer) SessionDescription.Type.OFFER else SessionDescription.Type.ANSWER
            pc.setRemoteDescription(observer {
                if (offer) create(pc, offer = false) else complete()
            }, SessionDescription(type, sdp))
        }
    }

    private fun canBegin(pc: PeerConnection): Boolean =
        active == null && pc.signalingState() == PeerConnection.SignalingState.STABLE &&
            (generation == 0 || SystemClock.elapsedRealtime() - lastOffer >= 4_000L)

    private fun begin(pc: PeerConnection, next: Int) {
        generation = next
        active = pc
        lastOffer = SystemClock.elapsedRealtime()
        deadline = Runnable { serial { if (generation == next) abort() } }.also { main.postDelayed(it, 14_000L) }
    }

    private fun create(pc: PeerConnection, offer: Boolean) {
        val previous = pc.localDescription?.description
        val created = observer { description ->
            val value = checkNotNull(description)
            check(validIceReplacement(previous, value.description))
            gathering(generation)
            pc.setLocalDescription(observer {
                // Bundle the first routes so SDP/ICE reordering during a handoff cannot
                // strand the call. Remaining addresses still use the bounded trickle lane.
                val next = generation
                gathered = Runnable {
                    serial {
                        guarded(next) {
                            val full = checkNotNull(pc.localDescription).description
                                .withSessionAttribute(RinloIceGenerationPrefix + next)
                            val wire = if (full.encodeToByteArray().size <= 30_000) full else
                                full.lineSequence().filterNot {
                                    it.startsWith("a=candidate:") || it == "a=end-of-candidates"
                                }.joinToString("\r\n")
                            check(validIceReplacement(previous, wire))
                            if (offer) awaitingAnswer = true else complete()
                            publish(offer, next, wire)
                        }
                    }
                }.also { main.postDelayed(it, 850L) }
            }, value)
        }
        if (offer) pc.createOffer(created, MediaConstraints()) else pc.createAnswer(created, MediaConstraints())
    }

    private fun observer(done: (SessionDescription?) -> Unit): SdpObserver {
        val next = generation
        return object : SdpObserver {
            override fun onCreateSuccess(description: SessionDescription) = serial { guarded(next) { done(description) } }
            override fun onSetSuccess() = serial { guarded(next) { done(null) } }
            override fun onCreateFailure(message: String) = serial { guarded(next) { abort() } }
            override fun onSetFailure(message: String) = serial { guarded(next) { abort() } }
        }
    }

    private inline fun guarded(next: Int, action: () -> Unit) {
        if (generation != next || active == null) return
        try {
            action()
        } catch (_: RuntimeException) {
            abort()
        }
    }

    private fun complete() {
        active = null
        awaitingAnswer = false
        deadline?.let { main.removeCallbacks(it) }
        gathered?.let { main.removeCallbacks(it) }
        deadline = null
        gathered = null
    }

    fun close() = complete()

    private fun abort() {
        val pc = active ?: return
        complete()
        cancelled(generation)
        // Never tear down the old media if continuous gathering has already recovered.
        runCatching {
            val rollback = SessionDescription(SessionDescription.Type.ROLLBACK, "")
            when (pc.signalingState()) {
                PeerConnection.SignalingState.HAVE_LOCAL_OFFER -> pc.setLocalDescription(observer {}, rollback)
                PeerConnection.SignalingState.HAVE_REMOTE_OFFER -> pc.setRemoteDescription(observer {}, rollback)
                else -> Unit
            }
        }
    }
}
