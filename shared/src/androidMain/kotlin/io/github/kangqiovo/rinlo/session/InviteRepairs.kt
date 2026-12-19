package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.RoomId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Room list updates replace collectors, sometimes faster than the grace period for a
 * late sync. Keep one bounded read per invitation and hint in the account lifetime. */
internal class InviteRepairs(owner: Job) {
    private data class Key(val room: RoomId, val invitation: EventId, val staleCount: Boolean, val declined: EventId?)
    private val lifetime = SupervisorJob(owner)
    private val scope = CoroutineScope(Dispatchers.IO + lifetime)
    private val pending = mutableSetOf<Key>()

    fun schedule(
        room: RoomId, invitation: EventId, staleCount: Boolean, declined: EventId?, read: suspend () -> Unit,
    ) {
        val key = Key(room, invitation, staleCount, declined)
        if (!lifetime.isActive || !synchronized(pending) { pending.add(key) }) return
        scope.launch {
            delay(when {
                declined != null -> 250L
                staleCount -> 2_500L
                else -> 700L
            })
            try {
                withTimeoutOrNull(6_000L) { read() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // No membership inference on a failed read. A later observation may retry.
            }
        }.invokeOnCompletion { synchronized(pending) { pending.remove(key) } }
    }

    suspend fun close() = lifetime.cancelAndJoin()
}
