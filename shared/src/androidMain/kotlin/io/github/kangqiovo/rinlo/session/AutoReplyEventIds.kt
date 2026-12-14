package io.github.kangqiovo.rinlo.session

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Matrix sync must not wait for the AI provider. Only the wake-up is conflated. Event identifiers
 * stay ordered until consumed or until they fall outside the live message window.
 */
internal class AutoReplyEventIds<T : Any>(private val clock: () -> Long = System::currentTimeMillis) {
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val pending = linkedMapOf<T, Long>()
    private var earliestExpiry = Long.MAX_VALUE
    private var closed = false

    @Synchronized
    fun offer(id: T, expiresAt: Long) {
        val now = clock()
        if (closed || expiresAt < now) return
        if (earliestExpiry < now) {
            pending.entries.removeAll { it.value < now }
            earliestExpiry = pending.values.minOrNull() ?: Long.MAX_VALUE
        }
        if (pending.putIfAbsent(id, expiresAt) != null) return
        earliestExpiry = minOf(earliestExpiry, expiresAt)
        if (pending.size == 1) signal.trySend(Unit)
    }

    @Synchronized
    private fun poll(): T? {
        val now = clock()
        val entries = pending.entries.iterator()
        while (entries.hasNext()) {
            val (id, expiresAt) = entries.next()
            entries.remove()
            if (expiresAt >= now) return id
        }
        earliestExpiry = Long.MAX_VALUE
        return null
    }

    suspend fun next(): T? {
        while (true) {
            currentCoroutineContext().ensureActive()
            poll()?.let { return it }
            if (signal.receiveCatching().isClosed) return null
        }
    }

    @Synchronized
    fun close() {
        closed = true
        pending.clear()
        signal.cancel()
    }
}
