package io.github.kangqiovo.rinlo.session

import android.os.SystemClock
import de.connect2x.trixnity.client.store.RoomOutboxMessage
import de.connect2x.trixnity.core.model.RoomId
import io.github.kangqiovo.rinlo.chat.DirectMessageStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.transformLatest

/** Per signed-in SDK owner. No message bodies, alternate queue or background polling. */
internal class ChatOutboxDelivery(
    private val read: suspend (RoomId, String) -> RoomOutboxMessage<*>?,
    private val retryOriginal: suspend (RoomId, String) -> Unit,
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
    private val wall: () -> Long = System::currentTimeMillis,
    private val timeoutMs: Long = 30_000L,
) {
    private class Attempt(initialDeadline: Long, private var transferred: Long) {
        val deadline = MutableStateFlow(initialDeadline)

        @Synchronized
        fun progress(bytes: Long, next: Long) {
            if (bytes > transferred) {
                transferred = bytes
                deadline.value = maxOf(deadline.value, next)
            }
        }

        @Synchronized
        fun restart(bytes: Long, next: Long) {
            transferred = bytes
            deadline.value = next
        }
    }

    // Room preview, live timeline and history window share the same inactivity deadline.
    private val attempts = mutableMapOf<Pair<RoomId, String>, Attempt>()
    private var nextSweep = 0L

    @Synchronized
    private fun attempt(message: RoomOutboxMessage<*>): Attempt {
        val now = elapsed()
        if (now >= nextSweep) {
            attempts.values.removeAll { it.deadline.value <= now - timeoutMs && it.deadline.subscriptionCount.value == 0 }
            nextSweep = now + timeoutMs
        }
        return attempts.getOrPut(message.roomId to message.transactionId) {
            // Seed once from durable SDK time, then use monotonic time even if the user changes the clock.
            val age = (wall() - message.createdAt.toEpochMilliseconds()).coerceIn(0L, timeoutMs)
            // The initial snapshot can be stale. Reopening the chat must not count it as progress.
            Attempt(now + timeoutMs - age, message.mediaUploadProgress.value?.transferred ?: 0L)
        }
    }

    @Synchronized
    fun forget(roomId: RoomId, transactionId: String) {
        attempts.remove(roomId to transactionId)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(message: RoomOutboxMessage<*>): Flow<DirectMessageStatus> {
        if (message.eventId != null || message.sentAt != null) {
            forget(message.roomId, message.transactionId)
            return flowOf(DirectMessageStatus.SENT)
        }
        if (message.sendError != null) return flowOf(DirectMessageStatus.FAILED)
        val current = attempt(message)
        return combine(message.mediaUploadProgress, current.deadline) { transfer, _ ->
            current.progress(transfer?.transferred ?: 0L, elapsed() + timeoutMs)
            current.deadline.value
        }.distinctUntilChanged().transformLatest { deadline ->
            val remaining = deadline - elapsed()
            if (remaining > 0L) {
                emit(DirectMessageStatus.SENDING)
                delay(remaining)
            }
            if (current.deadline.value == deadline) emit(DirectMessageStatus.FAILED)
        }.distinctUntilChanged()
    }

    /** Serialized with other mutations and sign-out by AndroidMatrixSession.changeChat. */
    suspend fun retry(roomId: RoomId, messageId: String, attachmentOnly: Boolean = false): Boolean {
        val txn = messageId.removePrefix("txn:")
        if (txn == messageId || txn.isBlank()) return false
        suspend fun existing() = read(roomId, txn)?.takeIf {
            it.roomId == roomId && it.transactionId == txn && it.queuedChatContent(attachmentOnly) != null
        }
        val pending = existing() ?: return false
        if (pending.eventId != null || pending.sentAt != null) return false
        val current = attempt(pending)
        current.progress(pending.mediaUploadProgress.value?.transferred ?: 0L, elapsed() + timeoutMs)
        if (pending.sendError == null && elapsed() < current.deadline.value) return false

        // SDK retry clears sendError on this exact transaction. If still in flight it already
        // owns retries, so never cancel it, rebuild its payload, or create a second send.
        retryOriginal(roomId, txn)
        val checked = existing() ?: return false
        if (checked.eventId != null || checked.sentAt != null) {
            forget(roomId, txn)
            return true
        }
        if (checked.sendError != null) return false
        attempt(checked).restart(checked.mediaUploadProgress.value?.transferred ?: 0L, elapsed() + timeoutMs)
        return true
    }
}
