package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.session.AndroidMatrixSession
import io.github.kangqiovo.rinlo.session.CallDeviceMove
import io.github.kangqiovo.rinlo.session.CallDeviceDelivery
import io.github.kangqiovo.rinlo.session.SessionIdentity
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withTimeoutOrNull

internal typealias RinloCallSignal = io.github.kangqiovo.rinlo.session.RinloCallSignal
internal typealias RinloCallEnvelope = io.github.kangqiovo.rinlo.session.RinloCallEnvelope
internal typealias RinloTurn = io.github.kangqiovo.rinlo.session.RinloTurn

internal interface RinloCallSignalling {
    val partyId: String
    val incoming: Flow<RinloCallEnvelope>
    suspend fun send(roomId: String, signal: RinloCallSignal): Boolean
    fun recordEnd(roomId: String, peerId: String, callId: String, durationSeconds: Long, interrupted: Boolean)
    suspend fun turn(): RinloTurn?
}

internal interface MoveSignalling {
    val partyId: String
    val moves: Flow<CallDeviceDelivery>
    fun callsAllowed(): Boolean
    suspend fun sendMove(room: String, recipients: Map<String, String?>, data: CallDeviceMove): Boolean
    suspend fun send(roomId: String, signal: RinloCallSignal): Boolean
}

internal class MatrixSignalling(
    internal val session: AndroidMatrixSession,
    private val identity: SessionIdentity,
    private val peerFor: suspend (String) -> String?,
    private val isActive: () -> Boolean,
) : RinloCallSignalling, MoveSignalling {
    override fun callsAllowed() = isActive()
    override val moves get() = session.observeCallMoves()
    override suspend fun sendMove(room: String, recipients: Map<String, String?>, data: CallDeviceMove) =
        isActive() && session.sendCallMove(room, recipients, data) && isActive()
    override val partyId = identity.deviceId
    override val incoming = session.observeCallSignals()

    override suspend fun send(roomId: String, signal: RinloCallSignal): Boolean = try {
        isActive() && withTimeoutOrNull(12_000L) {
            val peer = peerFor(roomId) ?: return@withTimeoutOrNull false
            session.sendCallSignal(roomId, peer, signal.copy(partyId = partyId)) && isActive()
        } == true
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        false
    }

    override fun recordEnd(roomId: String, peerId: String, callId: String, durationSeconds: Long, interrupted: Boolean) {
        if (isActive()) session.recordCallEnd(roomId, peerId, callId, durationSeconds, interrupted)
    }

    override suspend fun turn(): RinloTurn? = try {
        if (!isActive()) null else withTimeoutOrNull(5_500L) { session.loadCallTurn(identity) }?.takeIf { isActive() }
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        null
    }
}
