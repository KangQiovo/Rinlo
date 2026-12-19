package io.github.kangqiovo.rinlo

import android.os.SystemClock
import io.github.kangqiovo.rinlo.session.ManagedAnnouncement
import io.github.kangqiovo.rinlo.session.ManagedAnnouncementPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Foreground content never enters the dismissal, notification or device reminder queues. */
internal class InboxBanners(
    private val scope: CoroutineScope,
    private val pageFor: suspend (LoginSessionOwner, String?) -> ManagedAnnouncementPage =
        { owner, cursor -> owner.session.inboxBannerPage(cursor) },
) {
    class Snapshot(private val owner: LoginSessionOwner, private val items: List<ManagedAnnouncement>) {
        fun forOwner(current: LoginSessionOwner?) = if (owner === current) items else emptyList()
    }

    private val mutable = MutableStateFlow<Snapshot?>(null)
    val state = mutable.asStateFlow()
    private var session: LoginSessionOwner? = null
    private var poll: Job? = null
    private var expiry: Job? = null
    private val changes = Channel<Unit>(Channel.CONFLATED)

    fun refresh(owner: LoginSessionOwner) {
        if (session === owner) changes.trySend(Unit)
    }

    fun setForegroundOwner(owner: LoginSessionOwner?) {
        if (session === owner) return
        poll?.cancel()
        expiry?.cancel()
        changes.tryReceive()
        mutable.value = null
        session = owner
        if (owner == null) return
        poll = scope.launch {
            var previous = emptyList<ManagedAnnouncement>()
            while (isActive && session === owner) {
                val started = SystemClock.elapsedRealtime()
                var retry = 60_000L
                val active = try {
                    val items = mutableMapOf<String, Pair<ManagedAnnouncement, Long>>()
                    var cursor: String? = null
                    do {
                        val before = SystemClock.elapsedRealtime()
                        val page = pageFor(owner, cursor)
                        currentCoroutineContext().ensureActive()
                        if (cursor == null) {
                            page.nextStartAt?.let { retry = minOf(retry, it - page.serverTime) }
                        }
                        for (row in page.items) {
                            if (row.displayMode == "banner" && page.serverTime in row.startAt until row.endAt) {
                                items[row.id] = row to (before + (row.endAt - page.serverTime))
                            }
                        }
                        val next = page.nextCursor
                        check(next == null || next.toLong() > (cursor?.toLong() ?: 0L))
                        cursor = next
                    } while (cursor != null)
                    items.values.toList()
                } catch (_: Exception) {
                    // A failed audience check cannot leave the previous target clickable.
                    currentCoroutineContext().ensureActive()
                    retry = 15_000L
                    emptyList()
                }
                if (!isActive || session !== owner) return@launch
                expiry?.cancel()
                fun update(): Long? {
                    val now = SystemClock.elapsedRealtime()
                    val remaining = active.filter { it.second > now }
                    val rows = remaining.map { it.first }
                    if (previous != rows) {
                        previous = rows
                        mutable.value = if (rows.isEmpty()) null else Snapshot(owner, rows)
                    }
                    return remaining.minOfOrNull { it.second }
                }
                val deadline = update()
                if (deadline != null && isActive) expiry = scope.launch {
                    var until: Long? = deadline
                    while (isActive && session === owner && until != null) {
                        delay(until - SystemClock.elapsedRealtime())
                        until = update()
                    }
                }
                val elapsed = SystemClock.elapsedRealtime() - started
                // Coalesce bursts of edits. The timeout also covers a lost hint or an older gateway.
                delay(1_000L - elapsed)
                withTimeoutOrNull((retry - maxOf(elapsed, 1_000L)).coerceAtLeast(1L)) { changes.receive() }
            }
        }
    }
}
