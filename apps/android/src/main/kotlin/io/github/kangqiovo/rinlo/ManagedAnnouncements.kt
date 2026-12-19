package io.github.kangqiovo.rinlo

import android.content.Context
import android.os.SystemClock
import io.github.kangqiovo.rinlo.session.ManagedAnnouncement
import io.github.kangqiovo.rinlo.session.ManagedAnnouncementPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class AnnouncementNotice(
    val announcement: ManagedAnnouncement,
    val canClose: Boolean,
    val fullScreen: Boolean = false,
    val pageRemainingSeconds: Int = 0,
)

private const val AnnouncementPollIntervalMs = 15_000L
private const val ScheduledAnnouncementRetryMs = 2_000L
private const val AnnouncementOpenTimeoutMs = 15_000L

internal fun announcementPollDelayMs(timeUntilScheduledMs: Long?): Long =
    (timeUntilScheduledMs ?: AnnouncementPollIntervalMs).coerceIn(1L, AnnouncementPollIntervalMs)

internal class ManagedAnnouncements(
    context: Context,
    private val scope: CoroutineScope,
    private val pageFor: suspend (LoginSessionOwner, String?) -> ManagedAnnouncementPage =
        { owner, cursor -> owner.session.activeAnnouncementPage(cursor) },
) {
    private data class Active(val item: ManagedAnnouncement, val deadline: Long, val closeAt: Long)
    private data class PollResult(val active: List<Active>, val nextStartElapsed: Long?)

    private val dismissed = context.getSharedPreferences("rinlo-announcement-dismissals", Context.MODE_PRIVATE)
    private val app = context.applicationContext
    private var tapped: String? = null
    private var priority: String? = null
    private var openingTimeout: Job? = null
    private val mutableOpeningFullScreen = MutableStateFlow(false)
    val openingFullScreen = mutableOpeningFullScreen.asStateFlow()
    private val mutableNotice = MutableStateFlow<AnnouncementNotice?>(null)
    val notice = mutableNotice.asStateFlow()
    private var session: LoginSessionOwner? = null
    private var poll: Job? = null
    private var alarm: Job? = null
    private var active = emptyList<Active>()
    private var serverTime = 0L
    // A page owns the top layer for visible time only. No content or authority
    // survives a pause, only a monotonic budget for this namespace and revision.
    private class PageClock(val key: String, var left: Long, var started: Long? = null) {
        fun pause(now: Long) {
            started?.let { left = (left - (now - it)).coerceAtLeast(0L) }
            started = null
        }
    }
    private var pageClock: PageClock? = null

    fun open(token: String) {
        val target = AnnouncementReminders.target(app, token) ?: return
        // A tap always requests a fresh active page, even when the Activity is already on screen.
        val owner = session
        if (owner != null && owner.identity?.let { target.matches(owner.namespace, it) } != true) return
        val page = mutableNotice.value?.announcement?.takeIf { it.displayMode == "page" }
        if (page != null) {
            poll?.cancel()
            active = active.filter { it.item == page }
        } else if (owner != null) {
            setForegroundOwner(null)
        }
        openingTimeout?.cancel()
        priority = null
        tapped = token
        mutableOpeningFullScreen.value = page == null
        openingTimeout = scope.launch {
            delay((target.deadline - SystemClock.elapsedRealtime()).coerceIn(1L, AnnouncementOpenTimeoutMs))
            cancelOpening()
        }
        if (owner != null) {
            if (page != null) startPolling(owner) else setForegroundOwner(owner)
        }
    }

    fun cancelOpening() {
        openingTimeout?.cancel()
        openingTimeout = null
        tapped = null
        mutableOpeningFullScreen.value = false
    }

    private fun LoginSessionOwner.accepts(tag: String): Boolean =
        identity?.let { AnnouncementReminders.accepts(app, tag, namespace, it) } == true

    fun setForegroundOwner(owner: LoginSessionOwner?) {
        if (session === owner) return
        poll?.cancel()
        alarm?.cancel()
        pageClock?.pause(SystemClock.elapsedRealtime())
        changes.tryReceive()
        session = owner
        active = emptyList()
        serverTime = 0
        mutableNotice.value = null
        // Rotation and a brief pause clear the UI but must not lose a validated tap.
        // Its timeout keeps running and a new owner is checked before loading.
        if (owner == null) return
        if (tapped?.let { !owner.accepts(it) } == true) cancelOpening()
        startPolling(owner)
    }

    private val changes = Channel<Unit>(Channel.CONFLATED)

    fun refresh(owner: LoginSessionOwner) {
        if (session === owner) changes.trySend(Unit)
    }

    private suspend fun awaitPoll(timeout: Long) {
        withTimeoutOrNull(timeout) { changes.receive() }
    }

    private fun startPolling(owner: LoginSessionOwner) {
        poll = scope.launch(start = CoroutineStart.LAZY) {
            var nextStartElapsed: Long? = null
            var retriedScheduledStart = false
            while (isActive && session === owner) {
                // A close or countdown may run while any page of a scheduled refresh
                // is suspended. Keep only the visible item and its original timer.
                val visible = mutableNotice.value?.announcement
                active = active.filter { it.item == visible }
                val received = try {
                    load(owner)
                } catch (_: CancellationException) {
                    // A single cancelled HTTP request must invalidate the old audience,
                    // not terminate the foreground poller. Respect a real owner change.
                    currentCoroutineContext().ensureActive()
                    null
                } catch (_: Exception) {
                    null
                }
                if (!isActive || session !== owner) return@launch
                val requested = tapped
                if (received != null) {
                    active = received.active
                    // A cold tap cannot authorize content. Resolve it only after fetching
                    // the audience again, including every page, for the restored identity.
                    priority = (requested ?: priority)?.takeIf { owner.accepts(it) }
                    nextStartElapsed = received.nextStartElapsed
                    retriedScheduledStart = false
                } else {
                    // Recipients can change between polls. Never advance an old
                    // queue when the current viewer's access could not be checked.
                    active = emptyList()
                }
                showNext(owner, pollFinished = true)
                if (requested != null && tapped == requested && isActive) cancelOpening()
                val untilStart = nextStartElapsed?.minus(SystemClock.elapsedRealtime())
                when {
                    received != null -> awaitPoll(announcementPollDelayMs(untilStart))
                    !retriedScheduledStart && untilStart != null &&
                        untilStart in -AnnouncementPollIntervalMs..AnnouncementPollIntervalMs -> {
                        retriedScheduledStart = true
                        awaitPoll(announcementPollDelayMs(untilStart + ScheduledAnnouncementRetryMs))
                    }
                    else -> awaitPoll(60_000)
                }
            }
        }
        poll?.start()
    }

    fun clearAccount() {
        pageClock = null
        cancelOpening()
        priority = null
        setForegroundOwner(null)
    }

    fun isCurrent(owner: LoginSessionOwner, notice: AnnouncementNotice): Boolean =
        session === owner && mutableNotice.value === notice && active.any {
            it.item == notice.announcement && it.deadline > SystemClock.elapsedRealtime()
        }

    fun dismiss(owner: LoginSessionOwner, announcement: ManagedAnnouncement) {
        val visible = mutableNotice.value ?: return
        if (!isCurrent(owner, visible) || visible.announcement != announcement || !visible.canClose) return
        recordDismissal(owner, announcement)
        showNext(owner)
    }

    private fun recordDismissal(owner: LoginSessionOwner, announcement: ManagedAnnouncement) {
        dismissed.edit().putLong(dismissalKey(owner, announcement), announcement.endAt).apply()
        owner.identity?.let {
            AnnouncementReminders.dismiss(app, AnnouncementReminders.token(owner.namespace, it, announcement))
        }
    }

    private suspend fun load(owner: LoginSessionOwner): PollResult {
        val received = mutableListOf<Active>()
        val cursors = mutableSetOf<String>()
        var cursor: String? = null
        var nextStartElapsed: Long? = null
        var first: ManagedAnnouncementPage? = null
        val started = SystemClock.elapsedRealtime()
        var firstReceivedAt = started
        do {
            if (session !== owner) throw CancellationException()
            val began = SystemClock.elapsedRealtime()
            val page = pageFor(owner, cursor)
            // The same SDK owner can resume before its previous foreground request finishes.
            currentCoroutineContext().ensureActive()
            val receivedAt = SystemClock.elapsedRealtime()
            if (session !== owner) throw CancellationException()
            serverTime = maxOf(serverTime, page.serverTime)
            if (cursor == null) {
                first = page
                firstReceivedAt = receivedAt
                nextStartElapsed = listOfNotNull(page.nextStartAt, page.nextNotifyAt).minOrNull()
                    ?.let { receivedAt + (it - page.serverTime) }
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
        val head = checkNotNull(first)
        owner.identity?.let { identity ->
            withContext(Dispatchers.IO) {
                try {
                    owner.ifReadyForPush(identity) {
                        AnnouncementReminders.reconcile(app, owner.namespace, identity, received.map { it.item },
                            head.serverTime, head.nextNotifyAt, SystemClock.elapsedRealtime() - started,
                            firstReceivedAt)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A device that cannot schedule notifications can still show the dialog.
                }
            }
        }
        val outdated = dismissed.all.filterValues { it is Long && it <= serverTime }.keys
        if (outdated.isNotEmpty()) dismissed.edit().also { editor -> outdated.forEach(editor::remove) }.apply()
        return PollResult(received.distinctBy { it.item.id }, nextStartElapsed)
    }

    private fun showNext(owner: LoginSessionOwner, pollFinished: Boolean = false) {
        if (session !== owner) return
        alarm?.cancel()
        val now = SystemClock.elapsedRealtime()
        val clock = pageClock
        clock?.pause(now)
        active = active.filter { it.deadline > now && !dismissed.contains(dismissalKey(owner, it.item)) }
        val previousPage = active.firstOrNull {
            it.item.displayMode == "page" && dismissalKey(owner, it.item) == clock?.key
        }
        if (previousPage != null && clock?.left == 0L) {
            recordDismissal(owner, previousPage.item)
            active = active - previousPage
        }
        val selected = priority?.let { tag ->
            owner.identity?.let { identity ->
                active.firstOrNull { AnnouncementReminders.token(owner.namespace, identity, it.item) == tag }
            }
        }
        // A tick or a close during paging sees only the visible item. Keep the tap
        // until the poll completes, including across a pause cancelling that poll.
        if (pollFinished && selected == null) priority = null
        val page = previousPage?.takeIf { it in active }
            ?: selected?.takeIf { it.item.displayMode == "page" }
            ?: active.filter { it.item.displayMode == "page" }.minByOrNull { it.deadline }
        val current = page ?: selected ?: active.minByOrNull { it.deadline }
        var remaining = 0
        var canClose = current != null && now >= current.closeAt
        val boundary = if (page != null) {
            val item = page.item
            val key = dismissalKey(owner, item)
            val duration = item.pageSeconds.coerceIn(1, 300) * 1_000L
            val timer = clock?.takeIf { it.key == key } ?: PageClock(key, duration)
            pageClock = timer
            timer.started = now
            val elapsed = duration - timer.left
            val unlockAfter = ((item.closeAfter ?: item.startAt) - item.startAt).coerceIn(0L, duration)
            canClose = elapsed >= unlockAfter
            val left = minOf(timer.left, page.deadline - now)
            remaining = ((left + 999L) / 1_000L).toInt()
            val nextTick = now + left - (remaining - 1) * 1_000L
            if (canClose) nextTick else minOf(nextTick, now + unlockAfter - elapsed)
        } else {
            if (current != null) pageClock = null
            current?.let { if (canClose) it.deadline else minOf(it.closeAt, it.deadline) }
        }
        alarm = boundary?.let { at ->
            scope.launch {
                delay(at - now)
                alarm = null
                showNext(owner)
            }
        }
        // Main.immediate collectors may dismiss or leave synchronously. Give them the
        // current timer to cancel, and never reinstall an old timer after publishing.
        mutableNotice.value = current?.let {
            AnnouncementNotice(it.item, canClose, page != null || selected != null, remaining)
        }
    }

    private fun dismissalKey(owner: LoginSessionOwner, item: ManagedAnnouncement): String =
        "${owner.namespace}/${item.id}/${item.revision}"
}
