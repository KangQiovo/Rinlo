package io.github.kangqiovo.rinlo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.kangqiovo.rinlo.session.AndroidMatrixSession
import io.github.kangqiovo.rinlo.session.ManagedAnnouncement
import io.github.kangqiovo.rinlo.session.SessionIdentity
import io.github.kangqiovo.rinlo.ui.RinloNoticeKind
import io.github.kangqiovo.rinlo.ui.announcementNotificationBody
import io.github.kangqiovo.rinlo.ui.announcementNotificationTitle
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** No future content or account identifiers go into WorkManager or the notification intent. */
internal object AnnouncementReminders {
    const val OPEN = "io.github.kangqiovo.rinlo.action.ANNOUNCEMENT"
    const val CHANNEL = "rinlo.announcements"
    private const val ID = 5540
    private const val WORK = "rinlo-announcement-reminder"
    private const val PREFS = "rinlo-announcement-reminders"
    private const val LAST_WORK = "last-work"
    private val tokenPattern = Regex("[A-Za-z0-9_-]{43}")
    private var scheduleCheck: Any? = null
    private var latest: Pair<String, Long>? = null

    fun token(namespace: String, identity: SessionIdentity, item: ManagedAnnouncement) =
        noticeFingerprint(namespace, "announcement/${identity.userId}/${identity.deviceId}/${item.id}/${item.revision}")

    private fun ownerKey(namespace: String, identity: SessionIdentity) =
        noticeFingerprint(namespace, "announcement-owner\u0000${identity.userId}\u0000${identity.deviceId}")

    // Neither wall-clock edits nor a device reboot should extend a notification's lifetime.
    private fun boot(app: Context) = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1)
    private fun tapKey(tag: String) = "tap-$tag"

    private fun allowed(app: Context): Boolean {
        val prefs = RinloSystemNotices(app).read()
        val manager = app.getSystemService(NotificationManager::class.java) ?: return false
        return !DebugServices.blocked && prefs.systemAllowed && RinloNoticeKind.CONTACT in prefs.enabled &&
            manager.getNotificationChannel(RinloNoticeKind.CONTACT.systemChannelId)?.importance != NotificationManager.IMPORTANCE_NONE &&
            manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun account(app: Context, generation: String): WakeAccount? =
        BackgroundDelivery.selected(app, generation)?.account?.takeIf { allowed(app) }

    /** The minimized Activity and the service take turns owning the same direct connection.
     * Both need to discover new schedules and withdrawals even on a quiet timeline. */
    suspend fun listenDirect(
        auth: WakeAuthorization,
        waitForWake: suspend (Long) -> Unit = { delay(it) },
        refresh: suspend () -> Boolean,
    ) {
        while (currentCoroutineContext().isActive && auth.runIfCurrent {}) {
            val checked = refresh()
            if (!auth.runIfCurrent {}) return
            waitForWake(if (checked) 120_000L else 30_000L)
        }
    }

    suspend fun refresh(
        app: Context, session: AndroidMatrixSession, namespace: String, identity: SessionIdentity, auth: WakeAuthorization,
    ): Boolean = try {
        if (allowed(app) && auth.runIfCurrent {}) {
            val items = mutableListOf<ManagedAnnouncement>()
            val cursors = hashSetOf<String>()
            var cursor: String? = null
            var time = 0L
            var next: Long? = null
            val started = SystemClock.elapsedRealtime()
            var firstReceivedAt = started
            do {
                val page = session.activeAnnouncementPage(cursor)
                if (cursor == null) {
                    firstReceivedAt = SystemClock.elapsedRealtime()
                    time = page.serverTime
                    next = page.nextNotifyAt
                }
                items.addAll(page.items)
                cursor = page.nextCursor
                check(cursor == null || cursors.add(cursor))
            } while (cursor != null && auth.runIfCurrent {})
            currentCoroutineContext().ensureActive()
            auth.runIfCurrent {
                reconcile(app, namespace, identity, items, time, next, SystemClock.elapsedRealtime() - started,
                    firstReceivedAt)
            }
        } else true
    } catch (_: CancellationException) {
        currentCoroutineContext().ensureActive()
        false
    } catch (_: Exception) {
        false
    }

    /** Called under the current SDK lease. Revalidate the local notification binding at publication. */
    @Synchronized
    fun reconcile(
        app: Context, namespace: String, identity: SessionIdentity, items: List<ManagedAnnouncement>,
        time: Long, next: Long?, elapsed: Long, firstReceivedAt: Long,
    ) {
        val owner = BackgroundDelivery.selected(app)?.account?.takeIf {
            it.namespace == namespace && it.identity == identity
        } ?: return
        if (!allowed(app)) return
        if (latest?.let { it.first == owner.generation && it.second > time } == true) return
        latest = owner.generation to time
        publish(app, namespace, identity, items, time, elapsed)
        schedule(app, owner.generation, next, time, firstReceivedAt)
    }

    @Synchronized
    internal fun publish(
        app: Context, namespace: String, identity: SessionIdentity, items: List<ManagedAnnouncement>,
        time: Long, elapsed: Long,
    ) {
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        val dismissed = app.getSharedPreferences("rinlo-announcement-dismissals", Context.MODE_PRIVATE)
        val receipts = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val due = items.filter {
            time >= it.startAt && time >= (it.notifyAt ?: Long.MAX_VALUE) && it.endAt - time > elapsed &&
                !dismissed.contains("$namespace/${it.id}/${it.revision}")
        }.associateBy { token(namespace, identity, it) }
        val previous = receipts.all
        if (due.isEmpty() && previous.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        val owner = ownerKey(namespace, identity)
        val boot = boot(app)
        val edit = receipts.edit()
        for ((tag, end) in previous) {
            if (end !is Long) continue
            if (tag !in due && end > 0) {
                cancelDelivered(manager, tag)
                // Keep the deduplication receipt until expiry, but retire the tap immediately.
                edit.putLong(tag, -end).remove(tapKey(tag))
            }
            if (kotlin.math.abs(end) <= time) edit.remove(tag).remove(tapKey(tag))
        }
        edit.apply()
        for ((tag, item) in due) {
            val lifetime = item.endAt - time - elapsed
            val deadline = now + lifetime
            if (deadline <= SystemClock.elapsedRealtime()) continue
            val route = "$owner/$boot/$deadline"
            if (tag in previous) {
                // Upgrade existing delivered reminders only after a fresh, matching active page.
                if (previous[tag] == item.endAt && tapKey(tag) !in previous)
                    receipts.edit().putString(tapKey(tag), route).apply()
                continue
            }
            if (!allowed(app)) continue
            val title = app.getString(R.string.announcement_notice)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, title, NotificationManager.IMPORTANCE_DEFAULT).apply {
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            })
            val tap = Intent(app, MainActivity::class.java).setAction(OPEN).setIdentifier(tag)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val pending = PendingIntent.getActivity(app, ID, tap, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val hint = app.getString(R.string.announcement_open)
            val publicNotice = Notification.Builder(app, CHANNEL)
                .setContentTitle(title).setContentText(hint)
                .setSmallIcon(R.drawable.ic_rinlo_notice).setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(pending).build()
            val settings = AppearancePreferences(app)
            val preview = !settings.hideNoticePreviews()
            val subject = if (preview) announcementNotificationTitle(item.title) else ""
            val body = if (preview) announcementNotificationBody(item.markdown, item.html) else ""
            // Persist the opaque target before Android can deliver its tap to a new process.
            val ready = receipts.edit().putLong(tag, item.endAt).putString(tapKey(tag), route).commit()
            var sent = false
            try {
                if (ready && allowed(app)) synchronized(SubmittedNotices) {
                    val remaining = deadline - SystemClock.elapsedRealtime()
                    if (remaining <= 0) return@synchronized
                    // The preference may have changed during parsing or receipt persistence.
                    val hidden = (subject.isEmpty() && body.isEmpty()) || settings.hideNoticePreviews()
                    val notification = Notification.Builder(app, CHANNEL)
                        .setContentTitle(if (hidden) title else subject.ifEmpty { title })
                        .setContentText(if (hidden) hint else body.ifEmpty { hint }.replace('\n', ' '))
                        .setSmallIcon(R.drawable.ic_rinlo_notice).setVisibility(Notification.VISIBILITY_PRIVATE)
                        .setPublicVersion(publicNotice)
                        .setCategory(Notification.CATEGORY_REMINDER).setOnlyAlertOnce(true).setAutoCancel(true)
                        .setContentIntent(pending).setTimeoutAfter(remaining)
                        .addExtras(Bundle().apply {
                            putString(NoticeScope, namespace)
                            putBoolean(NoticeCountOnly, hidden)
                        })
                    if (!hidden && body.isNotEmpty()) notification.setStyle(Notification.BigTextStyle().bigText(body))
                    SubmittedNotices.post(manager, tag, ID, notification.build())
                    sent = true
                }
            } finally {
                if (!sent) receipts.edit().remove(tag).remove(tapKey(tag)).apply()
            }
        }
    }

    internal fun reminderDelayMs(next: Long, time: Long, firstReceivedAt: Long, now: Long): Long {
        // The server sampled its clock during the first request. Only later pages and
        // local processing are known to have elapsed since that sample. If overdue,
        // wake immediately to revalidate the recipient and revision before publishing.
        val sinceFirstPage = (now - firstReceivedAt).coerceAtLeast(0L)
        return ((next - time).coerceAtLeast(0L) - sinceFirstPage).coerceAtLeast(0L)
    }

    @Synchronized
    internal fun schedule(app: Context, generation: String, next: Long?, time: Long, firstReceivedAt: Long) {
        val key = next?.let { "$WORK-$generation-$it" }
        // WorkManager survives process death. Keep just the last opaque work name so a
        // withdrawal discovered after restart can cancel it without touching other work.
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val previous = prefs.getString(LAST_WORK, null)
        scheduleCheck = null
        if (previous == null && key == null) return
        val work = WorkManager.getInstance(app)
        if (previous != null && previous != key && previous.startsWith("$WORK-")) work.cancelUniqueWork(previous)
        if (key == null) {
            prefs.edit().remove(LAST_WORK).apply()
            return
        }
        fun enqueue(policy: ExistingWorkPolicy) {
            val request = OneTimeWorkRequest.Builder(AnnouncementReminderWorker::class.java)
                .addTag(WORK)
                .setInputData(Data.Builder().putString("lease", generation).build())
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(reminderDelayMs(next, time, firstReceivedAt, SystemClock.elapsedRealtime()), TimeUnit.MILLISECONDS)
                .build()
            work.enqueueUniqueWork(key, policy, request)
        }
        if (key != previous) {
            enqueue(ExistingWorkPolicy.KEEP)
            prefs.edit().putString(LAST_WORK, key).apply()
            return
        }
        // A remembered name alone cannot prove that the OS still has a pending wake.
        // Never wait for WorkManager while holding the SDK's publication lock.
        val check = Any()
        scheduleCheck = check
        val query = work.getWorkInfosForUniqueWork(key)
        query.addListener({
            val rows = runCatching { query.get() }.getOrNull().orEmpty()
            synchronized(this) {
                // A newer page, account change or withdrawal supersedes this result.
                if (scheduleCheck !== check) return@synchronized
                scheduleCheck = null
                if (rows.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }) return@synchronized
                // An early execution may itself have just read the same future deadline.
                // KEEP would drop its successor, and REPLACE would cancel its SDK lease.
                val policy = if (rows.any { it.state == WorkInfo.State.RUNNING }) {
                    ExistingWorkPolicy.APPEND_OR_REPLACE
                } else ExistingWorkPolicy.KEEP
                runCatching { enqueue(policy) } // The next successful refresh checks again.
            }
        }, app.mainExecutor)
    }

    @Synchronized
    fun dismiss(app: Context, tag: String) {
        runCatching { app.getSystemService(NotificationManager::class.java)?.let { cancelDelivered(it, tag) } }
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val end = prefs.getLong(tag, 0L)
        if (end > 0L) prefs.edit().putLong(tag, -end).remove(tapKey(tag)).apply()
    }

    private fun cancelDelivered(manager: NotificationManager, tag: String) {
        SubmittedNotices.retire(manager) { it.channel == CHANNEL && it.id == ID && it.tag == tag }
        manager.cancel(tag, ID)
    }

    // A tap can request a refresh before login completes. Only the restored owner can
    // resolve it, and the controller must still match the exact revision on a fresh page.
    fun accepts(app: Context, tag: String): Boolean = target(app, tag) != null

    fun accepts(app: Context, tag: String, namespace: String, identity: SessionIdentity): Boolean =
        target(app, tag)?.matches(namespace, identity) == true

    internal class Target(private val owner: String, val deadline: Long) {
        fun matches(namespace: String, identity: SessionIdentity) = ownerKey(namespace, identity) == owner
    }

    internal fun target(app: Context, tag: String): Target? {
        if (!tokenPattern.matches(tag)) return null
        val rows = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all
        if ((rows[tag] as? Long ?: 0L) <= 0L) return null
        val fields = (rows[tapKey(tag)] as? String)?.split('/') ?: return null
        if (fields.size != 3 || !tokenPattern.matches(fields[0]) || fields[1].toIntOrNull() != boot(app)) return null
        val deadline = fields[2].toLongOrNull() ?: return null
        return Target(fields[0], deadline).takeIf { deadline > SystemClock.elapsedRealtime() && allowed(app) }
    }

    @Synchronized
    fun clear(app: Context) {
        latest = null
        scheduleCheck = null
        runCatching { WorkManager.getInstance(app).cancelAllWorkByTag(WORK) }
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().remove(LAST_WORK).apply()
        prefs.all.forEach { (tag, end) -> if (end is Long && end > 0L) dismiss(app, tag) }
    }
}

class AnnouncementReminderWorker(app: Context, params: WorkerParameters) : CoroutineWorker(app, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val generation = inputData.getString("lease") ?: return@withContext Result.success()
        if (!DebugServices.permitsWake()) return@withContext Result.success()
        val app = applicationContext
        fun current() = AnnouncementReminders.account(app, generation)
        val owner = current() ?: return@withContext Result.success()
        val result = withTimeoutOrNull(55_000) {
            LoginSessionOwner.handleWake(app, WakeRequest(owner, WakeKind.Matrix, announcementOnly = true),
                currentBinding = ::current)
        }
        if ((result == null || result == WakeResult.RetryLater) && runAttemptCount < 3) Result.retry() else Result.success()
    }
}
