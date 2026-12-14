package io.github.kangqiovo.rinlo

import android.content.Context
import android.os.SystemClock
import io.github.kangqiovo.rinlo.session.ManagedAnnouncement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal data class AnnouncementNotice(val announcement: ManagedAnnouncement, val canClose: Boolean)

private const val AnnouncementPollIntervalMs = 15_000L
private const val ScheduledAnnouncementRetryMs = 2_000L

internal fun announcementPollDelayMs(timeUntilScheduledMs: Long?): Long =
    (timeUntilScheduledMs ?: AnnouncementPollIntervalMs).coerceIn(1L, AnnouncementPollIntervalMs)

internal class ManagedAnnouncements(context: Context, private val scope: CoroutineScope) {
    private data class Active(val item: ManagedAnnouncement, val deadline: Long, val closeAt: Long)
    private data class PollResult(val active: List<Active>, val nextStartElapsed: Long?)

    private val dismissed = context.getSharedPreferences("rinlo-announcement-dismissals", Context.MODE_PRIVATE)
    private val mutableNotice = MutableStateFlow<AnnouncementNotice?>(null)
    val notice = mutableNotice.asStateFlow()
    private var session: LoginSessionOwner? = null
    private var poll: Job? = null
    private var alarm: Job? = null
    private var active = emptyList<Active>()
    private var serverTime = 0L

    fun setForegroundOwner(owner: LoginSessionOwner?) {
        if (session === owner) return
        poll?.cancel()
        alarm?.cancel()
        session = owner
        active = emptyList()
        serverTime = 0
        mutableNotice.value = null
        if (owner == null) return
        poll = scope.launch {
            var nextStartElapsed: Long? = null
            var retriedScheduledStart = false
            while (isActive && session === owner) {
                val received = try {
                    load(owner)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (session !== owner) return@launch
                if (received != null) {
                    active = received.active
                    nextStartElapsed = received.nextStartElapsed
                    retriedScheduledStart = false
                }
                showNext(owner)
                val untilStart = nextStartElapsed?.minus(SystemClock.elapsedRealtime())
                when {
                    received != null -> delay(announcementPollDelayMs(untilStart))
                    !retriedScheduledStart && untilStart != null &&
                        untilStart in -AnnouncementPollIntervalMs..AnnouncementPollIntervalMs -> {
                        retriedScheduledStart = true
                        delay(announcementPollDelayMs(untilStart + ScheduledAnnouncementRetryMs))
                    }
                    else -> delay(60_000)
                }
            }
        }
    }

    fun dismiss(owner: LoginSessionOwner, announcement: ManagedAnnouncement) {
        val visible = mutableNotice.value ?: return
        if (session !== owner || visible.announcement != announcement || !visible.canClose) return
        dismissed.edit().putLong(dismissalKey(owner, announcement), announcement.endAt).apply()
        showNext(owner)
    }

    private suspend fun load(owner: LoginSessionOwner): PollResult {
        val received = mutableListOf<Active>()
        val cursors = mutableSetOf<String>()
        var cursor: String? = null
        var nextStartElapsed: Long? = null
        do {
            if (session !== owner) throw CancellationException()
            val began = SystemClock.elapsedRealtime()
            val page = owner.session.activeAnnouncementPage(cursor)
            val receivedAt = SystemClock.elapsedRealtime()
            if (session !== owner) throw CancellationException()
            serverTime = maxOf(serverTime, page.serverTime)
            if (cursor == null) {
                nextStartElapsed = page.nextStartAt?.let { receivedAt + (it - page.serverTime) }
            }
            for (announcement in page.items) {
                if (page.serverTime in announcement.startAt until announcement.endAt) {
                    received += Active(
                        announcement,
                        began + (announcement.endAt - page.serverTime),
                        receivedAt + ((announcement.closeAfter ?: page.serverTime) - page.serverTime),
                    )
                }
            }
            cursor = page.nextCursor
            check(cursor == null || cursors.add(cursor))
        } while (cursor != null)
        val outdated = dismissed.all.filterValues { it is Long && it <= serverTime }.keys
        if (outdated.isNotEmpty()) dismissed.edit().also { editor -> outdated.forEach(editor::remove) }.apply()
        return PollResult(received.distinctBy { it.item.id }, nextStartElapsed)
    }

    private fun showNext(owner: LoginSessionOwner) {
        if (session !== owner) return
        alarm?.cancel()
        val now = SystemClock.elapsedRealtime()
        active = active.filter { it.deadline > now && !dismissed.contains(dismissalKey(owner, it.item)) }
        val current = active.minByOrNull { it.deadline }
        mutableNotice.value = current?.let { AnnouncementNotice(it.item, now >= it.closeAt) }
        val boundary = current?.let { if (now < it.closeAt) minOf(it.closeAt, it.deadline) else it.deadline }
        alarm = boundary?.let { at ->
            scope.launch {
                delay(at - now)
                alarm = null
                showNext(owner)
            }
        }
    }

    private fun dismissalKey(owner: LoginSessionOwner, item: ManagedAnnouncement): String =
        "${owner.namespace}/${item.id}/${item.revision}"
}
