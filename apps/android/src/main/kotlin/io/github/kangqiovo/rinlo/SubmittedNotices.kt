package io.github.kangqiovo.rinlo

import android.app.Notification
import android.app.NotificationManager
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val NoticeCallSummary = "io.github.kangqiovo.rinlo.notice.CALL_SUMMARY"

/** Android may still be queueing a post when cancellation returns. Keep only routing
 * information across foreground/worker handover, never a Notification or its text. */
internal object SubmittedNotices {
    private data class Slot(val tag: String?, val id: Int)
    class Handle(val tag: String?, val id: Int, notice: Notification) {
        val owner = notice.extras.getString(NoticeScope)
        val hidden = notice.extras.getBoolean(NoticeCountOnly)
        val call = notice.extras.getBoolean(NoticeCallSummary)
        val channel = notice.channelId
        val elapsed = SystemClock.elapsedRealtime()
    }

    private val submitted = linkedMapOf<Slot, Handle>()
    private val retiring = mutableMapOf<Slot, Handle>()
    private val cleanup = CoroutineScope(Dispatchers.IO)

    /** Bound the race with Android's asynchronous publication. An old receipt alone
     * can never be used to bring back a notification the user dismissed. */
    @Synchronized
    fun recent(owner: String, tag: String, id: Int): Handle? =
        submitted[Slot(tag, id)]?.takeIf { it.owner == owner && SystemClock.elapsedRealtime() - it.elapsed < 1_000L }

    @Synchronized
    fun current(handle: Handle): Boolean = submitted[Slot(handle.tag, handle.id)] === handle

    @Synchronized
    fun post(manager: NotificationManager, tag: String?, id: Int, notice: Notification) {
        val slot = Slot(tag, id)
        manager.notify(tag, id, notice)
        retiring.remove(slot)
        submitted.remove(slot)
        submitted[slot] = Handle(tag, id, notice)
        if (submitted.size > 64) submitted.remove(submitted.keys.first())
    }

    @Synchronized
    fun cancel(manager: NotificationManager, id: Int) {
        manager.cancel(id)
        val slot = Slot(null, id)
        val item = submitted.remove(slot) ?: return
        recheck(manager, mapOf(slot to item))
    }

    @Synchronized
    fun retire(manager: NotificationManager, shouldCancel: (Handle) -> Boolean) {
        val now = SystemClock.elapsedRealtime()
        val pending = mutableMapOf<Slot, Handle>()
        submitted.entries.removeAll { (slot, item) ->
            when {
                now - item.elapsed > 5_000L -> true // Older rows are covered by the Android snapshot.
                shouldCancel(item) -> {
                    manager.cancel(item.tag, item.id)
                    pending[slot] = item
                    true
                }
                else -> false
            }
        }
        if (pending.isNotEmpty()) recheck(manager, pending)
    }

    // Called under the same lock as post(). A new publication, including one by the
    // same account with the same ID and tag, invalidates the exact retired handle.
    private fun recheck(manager: NotificationManager, pending: Map<Slot, Handle>) {
        retiring.putAll(pending)
        cleanup.launch {
            try {
                // The tray may still be empty on the first snapshot. Recheck during
                // the next dispatch window as well as after a slower system post.
                for (wait in listOf(110L, 200L, 300L)) {
                    delay(wait)
                    if (synchronized(this@SubmittedNotices) { pending.none { (k, v) -> retiring[k] === v } }) break
                    val active = runCatching { manager.activeNotifications }.getOrNull() ?: continue
                    for (row in active) {
                        val slot = Slot(row.tag, row.id)
                        val item = pending[slot] ?: continue
                        if (item.channel != row.notification.channelId ||
                            row.notification.extras.getString(NoticeScope) != item.owner) continue
                        synchronized(this@SubmittedNotices) {
                            if (retiring[slot] === item) runCatching { manager.cancel(row.tag, row.id) }
                        }
                    }
                }
            } finally {
                synchronized(this@SubmittedNotices) {
                    for ((slot, item) in pending) if (retiring[slot] === item) retiring.remove(slot)
                }
            }
        }
    }
}
