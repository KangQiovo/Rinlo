package io.github.kangqiovo.rinlo.session

import java.util.PriorityQueue
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Single-reader mailbox of encrypted event IDs. A missing room key must not hold up the
 * next call. Timers carry no SDP, contact details, SDK objects or decrypted messages.
 */
internal class LiveCallEvents<T : Any>(private val clock: () -> Long = System::currentTimeMillis) {
    class Entry<T>(val id: T, val expires: Long, val due: Long, val attempt: Int, val order: Long)

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val queued = mutableSetOf<T>()
    private val events = PriorityQueue(compareBy<Entry<T>>({ it.due }, { it.order }))
    private var sequence = 0L
    private var closed = false
    private var cleanupAt = Long.MAX_VALUE

    @Synchronized
    fun offer(id: T, expires: Long, attempt: Int = 0) {
        val now = clock()
        if (closed || expires <= now) return
        if (now >= cleanupAt) {
            events.removeIf {
                val stale = it.expires <= now
                if (stale) queued.remove(it.id)
                stale
            }
            cleanupAt = events.minOfOrNull { it.expires } ?: Long.MAX_VALUE
        }
        val due = when (attempt) {
            0 -> now
            1 -> now + 1_500
            2 -> now + 3_000
            3 -> now + 6_000
            else -> return
        }
        if (due >= expires) return
        if (!queued.add(id)) {
            // Bootstrap may see the same event in the store and the first sync batch.
            // Replace its unverified live copy so it also passes the late-invite check.
            if (attempt == 0 || !events.removeIf { it.id == id && it.attempt == 0 }) return
        }
        cleanupAt = minOf(cleanupAt, expires)
        val next = Entry(id, expires, due, attempt, sequence++)
        events.add(next)
        if (events.peek() === next) wake.trySend(Unit)
    }

    @Synchronized
    internal fun poll(): Entry<T>? {
        val now = clock()
        while (true) {
            val next = events.peek() ?: return null
            if (next.due > now) return null
            events.remove()
            queued.remove(next.id)
            if (next.expires > now) return next
        }
    }

    suspend fun next(): Entry<T>? {
        while (true) {
            currentCoroutineContext().ensureActive()
            poll()?.let { return it }
            val wait = synchronized(this) {
                if (closed) return null
                events.peek()?.let { it.due - clock() }
            }
            // Time out only the wake-up, never a receive carrying the actual event.
            if (wait == null) wake.receiveCatching()
            else if (wait > 0) withTimeoutOrNull(wait) { wake.receiveCatching() }
        }
    }

    @Synchronized
    fun close() {
        closed = true
        events.clear()
        queued.clear()
        wake.close()
    }
}
