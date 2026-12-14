package io.github.kangqiovo.rinlo.session

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One file, one confirmed audience. A caller timeout can race the SDK's local outbox commit. */
class ExternalShareDispatch private constructor(
    private val roomId: String,
    private val stillOwned: () -> Boolean,
    private val matchesPeer: (String?) -> Boolean,
) {
    // External shares remain direct-only. Only the in-room picker opts in to a group audience.
    constructor(roomId: String, peerId: String, stillOwned: () -> Boolean) :
        this(roomId, stillOwned, { peerId.isNotBlank() && it == peerId })

    companion object {
        fun forGroup(roomId: String, stillOwned: () -> Boolean) =
            ExternalShareDispatch(roomId, stillOwned) { it == null }
    }

    enum class State { NOT_STARTED, UNCONFIRMED, QUEUED }

    @Volatile var state = State.NOT_STARTED
        private set

    fun matches(room: String, peer: String?): Boolean =
        room == roomId && matchesPeer(peer) && stillOwned()

    suspend fun enqueue(room: String, peer: String?, submit: suspend () -> String): String {
        currentCoroutineContext().ensureActive()
        synchronized(this) {
            check(state == State.NOT_STARTED && matches(room, peer))
            state = State.UNCONFIRMED
        }
        // Only the SDK's own transaction ID proves that this item entered the queue.
        val transaction = submit()
        check(transaction.isNotBlank())
        state = State.QUEUED
        return transaction
    }
}
