package io.github.kangqiovo.rinlo

import android.os.SystemClock
import io.github.kangqiovo.rinlo.session.RinloIceBatchSize
import io.github.kangqiovo.rinlo.session.RinloIceCandidate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One in-memory sender per call, confined to the call controller's main dispatcher.
 * A radio handoff can produce a burst of addresses while the old network is already
 * unusable. Keep a single request in the Matrix call lane and prefer fresh routes
 * over retries. Never persist these addresses, or retry an invitation or answer here.
 */
internal class CallIceDelivery(
    private val scope: CoroutineScope,
    private val callId: String,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val send: suspend (RinloCallSignal) -> Boolean,
) {
    private class Pending(val candidate: RinloIceCandidate, created: Long) {
        val expires = created + 16_000L
        var due = created
        var failures = 0
    }

    private val pending = linkedMapOf<RinloIceCandidate, Pending>()
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private var delivery: Job? = null
    private var closed = false

    fun offer(candidate: RinloIceCandidate) {
        if (closed || !candidate.valid() || candidate in pending) return
        if (pending.size >= 128) pending.remove(pending.keys.first())
        pending[candidate] = Pending(candidate, now())
        changes.trySend(Unit)
    }

    fun withdraw(addresses: Set<String>) {
        pending.keys.removeAll { it.sdp in addresses }
    }

    // Do not send ICE before the matching encrypted SDP has been accepted.
    fun descriptionSent() {
        if (closed || delivery != null) return
        delivery = scope.launch {
            for (change in changes) {
                delay(80L)
                while (pending.isNotEmpty()) {
                    val time = now()
                    pending.values.removeAll { it.expires <= time }
                    val batch = pending.values.filter { it.due <= time }
                        .sortedBy { it.failures }.take(RinloIceBatchSize)
                    if (batch.isEmpty()) {
                        val due = pending.values.minOfOrNull { it.due } ?: break
                        // New candidates do not wait for the old network's backoff.
                        withTimeoutOrNull(due - time) { changes.receive() }
                        continue
                    }
                    val first = batch.first().candidate
                    val signal = RinloCallSignal(
                        callId, "ice", candidate = first.sdp, line = first.line, mid = first.mid,
                        additionalCandidates = batch.drop(1).map { it.candidate },
                    )
                    val budget = minOf(3_000L, batch.minOf { it.expires } - time)
                    val delivered = withTimeoutOrNull(budget) { send(signal) } == true
                    for (attempt in batch) {
                        // A withdrawn address may have been re-added on a new interface.
                        if (pending[attempt.candidate] !== attempt) continue
                        val backoff = retryDelays.getOrNull(attempt.failures++)
                        if (delivered || backoff == null || now() + backoff >= attempt.expires) {
                            pending.remove(attempt.candidate)
                        } else {
                            attempt.due = now() + backoff
                        }
                    }
                }
            }
        }
    }

    fun close() {
        closed = true
        delivery?.cancel()
        changes.cancel()
        pending.clear()
    }

    private companion object {
        val retryDelays = longArrayOf(350L, 1_000L, 2_000L, 3_000L, 4_000L)
    }
}
