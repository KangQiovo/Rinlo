package io.github.kangqiovo.rinlo.session

import java.util.PriorityQueue
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Matrix sync must not wait for the AI provider. Only the wake-up is conflated. Event identifiers
 * are kept for the live window. A key wait carries only identifiers and timestamps.
 */
internal class AutoReplyEventIds<T : Any>(private val clock: () -> Long = System::currentTimeMillis) {
    private val signal = Channel<Unit>(Channel.CONFLATED)
    class Entry<T>(
        val id: T, val expires: Long, val observedNanos: Long,
        val due: Long, val order: Long, val retry: Int = 0,
    )

    private val pending = PriorityQueue(compareBy<Entry<T>>({ it.due }, { it.order }))
    private val seen = mutableMapOf<T, Long>()
    private val requested = mutableMapOf<String, Long>()
    private var sequence = 0L
    private var earliestExpiry = Long.MAX_VALUE
    private var closed = false

    @Synchronized
    fun offer(id: T, expiresAt: Long, observedNanos: Long = System.nanoTime()) {
        val now = clock()
        if (closed || expiresAt <= now) return
        if (earliestExpiry <= now) {
            pending.removeIf { it.expires <= now }
            seen.entries.removeAll { it.value <= now }
            requested.entries.removeAll { it.value <= now }
            earliestExpiry = seen.values.minOrNull() ?: Long.MAX_VALUE
        }
        if (seen.putIfAbsent(id, expiresAt) != null) return
        earliestExpiry = minOf(earliestExpiry, expiresAt)
        enqueue(Entry(id, expiresAt, observedNanos, now, sequence++))
    }

    // One initial SDK key request per session. Never pay a full decryption timeout for each
    // message from the same burst. All subsequent attempts only read the local SDK store.
    @Synchronized
    fun shouldRequestKey(session: String, item: Entry<T>): Boolean {
        if (closed || item.retry != 0 || item.expires <= clock()) return false
        if ((requested[session] ?: Long.MIN_VALUE) > clock()) return false
        requested[session] = item.expires
        return true
    }

    @Synchronized
    fun retry(item: Entry<T>) {
        val now = clock()
        val due = now + (500L shl item.retry.coerceAtMost(4))
        if (closed || due >= item.expires) return
        enqueue(Entry(item.id, item.expires, item.observedNanos, due, item.order, item.retry + 1))
    }

    private fun enqueue(item: Entry<T>) {
        pending.add(item)
        if (pending.peek() === item) signal.trySend(Unit)
    }

    @Synchronized
    internal fun poll(): Entry<T>? {
        val now = clock()
        while (true) {
            val first = pending.peek() ?: return null
            if (first.due > now) return null
            pending.remove()
            if (first.expires > now) return first
        }
    }

    suspend fun next(): Entry<T>? {
        while (true) {
            currentCoroutineContext().ensureActive()
            poll()?.let { return it }
            val wait = synchronized(this) {
                if (closed) return null
                pending.peek()?.let { it.due - clock() }
            }
            if (wait == null) signal.receiveCatching()
            else if (wait > 0) withTimeoutOrNull(wait) { signal.receiveCatching() }
        }
    }

    @Synchronized
    fun close() {
        closed = true
        pending.clear()
        seen.clear()
        requested.clear()
        signal.cancel()
    }
}
