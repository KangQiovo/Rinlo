package io.github.kangqiovo.rinlo

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.StatusBarNotification
import androidx.work.OneTimeWorkRequest
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.await
import io.github.kangqiovo.rinlo.session.RinloInviteLifetimeMillis
import io.github.kangqiovo.rinlo.session.GroupInviteLifetimeMillis
import io.github.kangqiovo.rinlo.ui.RinloNoticeKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

private const val RingChannel = "rinlo.calls.ring"
private const val AlertKey = "rinlo.call.key"
private const val AlertDeadline = "rinlo.call.until"
private const val AlertVideo = "rinlo.call.video"
private const val AlertGroupTarget = "rinlo.call.group.target"
private const val AlertGroupRevision = "rinlo.call.group.sequence"
private const val AlertGroupAlternate = "rinlo.call.group.alternate"
internal const val RingProcess = "rinlo.call.process"
private val processInstance = java.util.UUID.randomUUID().toString()

// Before pickup a live call is not yet a foreground service. Its notification can
// outlive the process. An old build without a marker cannot own a live controller here.
internal fun StatusBarNotification.retiredRingKey(): String? {
    if (tag != "rtc" || notification.channelId != RingChannel) return null
    val data = notification.extras
    if (data.getString(RingProcess) == processInstance) return null
    return data.getString(AlertKey)?.takeIf { it.isNotEmpty() }
}

private const val DeclinedCalls = "rinlo-declined-calls"
internal const val ShowCall = "io.github.kangqiovo.rinlo.ring.SHOW"
internal const val AnswerCall = "io.github.kangqiovo.rinlo.ring.ANSWER"
internal const val DeclineCall = "io.github.kangqiovo.rinlo.ring.DECLINE"

// Bind an explicit decision to the exact invitation. A second, different offer using the
// same room and call ID must never inherit permission to start a camera or microphone.
internal fun incomingAlertKey(owner: String, room: String, invitation: RinloCallSignal): String =
    noticeRoomKey(owner, listOf(room, invitation.callId, invitation.partyId, invitation.video.toString(),
        invitation.sdp.orEmpty()).joinToString("\u0000"))

/** A host changing mode is still the same rejected invitation. Pickup consent, unlike
 * dismissal, is bound to the precise mode that was presented at the time of the tap. */
internal fun rememberGroupDecline(
    app: Context, owner: String, room: String, invitation: RinloCallSignal, deadline: Long,
) {
    rememberDecline(app, deadline, incomingAlertKey(owner, room, invitation),
        incomingAlertKey(owner, room, invitation.copy(video = !invitation.video)), flush = false)
}

@Synchronized
private fun rememberDecline(app: Context, deadline: Long, key: String, alternate: String?, flush: Boolean) {
    val left = deadline - SystemClock.elapsedRealtime()
    val limit = if (alternate == null) RinloInviteLifetimeMillis else GroupInviteLifetimeMillis
    if (left !in 1L..limit || DebugServices.blocked) return
    val now = System.currentTimeMillis()
    val store = app.getSharedPreferences(DeclinedCalls, Context.MODE_PRIVATE)
    val update = store.edit()
    val known = store.all
    known.forEach { (item, expiry) ->
        if (expiry !is Long || expiry - now !in 1L..GroupInviteLifetimeMillis) update.remove(item)
    }
    for (item in listOfNotNull(key, alternate)) {
        // Repeated encrypted broadcasts must not prolong the original rejection window.
        val prior = known[item] as? Long ?: 0L
        update.putLong(item, if (prior - now in 1L..left) prior else now + left)
    }
    if (flush) update.commit() else update.apply()
}

private fun Context.allowFullScreen(): Boolean = try {
    if (Build.VERSION.SDK_INT >= 34) getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == true
    else checkSelfPermission(Manifest.permission.USE_FULL_SCREEN_INTENT) == PackageManager.PERMISSION_GRANTED
} catch (_: RuntimeException) { false }

private fun Context.ringChannel(): NotificationChannel? {
    val manager = getSystemService(NotificationManager::class.java) ?: return null
    manager.getNotificationChannel(RingChannel)?.let { return it }
    manager.createNotificationChannel(NotificationChannel(
        RingChannel, getString(R.string.rtc_incoming_channel), NotificationManager.IMPORTANCE_HIGH,
    ).apply {
        lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        setSound(Settings.System.DEFAULT_RINGTONE_URI,
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build())
    })
    return manager.getNotificationChannel(RingChannel)
}

internal fun Context.fullScreenCallsAllowed(): Boolean {
    val manager = getSystemService(NotificationManager::class.java) ?: return false
    return manager.areNotificationsEnabled() && allowFullScreen() &&
        (manager.getNotificationChannel(RingChannel)?.importance ?: NotificationManager.IMPORTANCE_HIGH) >=
        NotificationManager.IMPORTANCE_HIGH
}

internal fun Context.incomingCallSettings(): Intent = when {
    getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() != true ->
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
    Build.VERSION.SDK_INT >= 34 && (!allowFullScreen() || fullScreenCallsAllowed()) ->
        Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.fromParts("package", packageName, null))
    else -> {
        ringChannel()
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, RingChannel)
    }
}

internal class IncomingAlert(
    val key: String, val video: Boolean, val deadline: Long,
    val coldOwner: String? = null,
    val groupTarget: String? = null,
    val groupRevision: Long = 0L,
    private val alternateGroupKey: String? = null,
) {
    private val lifetime get() = if (groupTarget == null) RinloInviteLifetimeMillis else GroupInviteLifetimeMillis
    fun current() = deadline - SystemClock.elapsedRealtime() in 1L..lifetime

    private fun intent(app: Context, operation: String): PendingIntent = PendingIntent.getActivity(app, 0,
        Intent(app, RinloIncomingCallActivity::class.java).setIdentifier(key).setAction(operation)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE)

    /** Only verified, unexpired invitations reach this point. No call metadata comes from FCM. */
    fun post(
        app: Context, owner: String, name: String?, open: PendingIntent, id: Int, tag: String? = null,
        ownId: String = owner,
    ): Boolean {
        val manager = app.getSystemService(NotificationManager::class.java) ?: return false
        val preferences = RinloSystemNotices(app).read()
        if (!current() || DebugServices.blocked || !app.cachedMemberFeatures(ownId).canCall || !preferences.systemAllowed ||
            RinloNoticeKind.CHAT !in preferences.enabled || app.ringChannel() == null) return false
        val title = app.getString(if (video) R.string.rtc_video else R.string.rtc_voice)
        val show = intent(app, ShowCall)
        val decline = intent(app, DeclineCall)
        val answer = intent(app, AnswerCall)
        fun build(fullScreen: Boolean, public: Boolean): Notification.Builder {
            val person = if (public) "Rinlo ｜ " + title else name?.takeIf { it.isNotBlank() } ?: title
            val builder = Notification.Builder(app, RingChannel)
                .setSmallIcon(R.drawable.ic_rinlo_notice)
                .setCategory(Notification.CATEGORY_CALL)
                .setContentTitle(if (fullScreen) title else person)
                .setContentText(app.getString(if (video) R.string.push_video_ring else R.string.push_voice_ring))
                .setContentIntent(if (public || !fullScreen) show else open)
                .setVisibility(if (public) Notification.VISIBILITY_PUBLIC else Notification.VISIBILITY_PRIVATE)
                .setOnlyAlertOnce(true)
                .setTimeoutAfter((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
            if (fullScreen) {
                builder.setStyle(Notification.CallStyle.forIncomingCall(
                    Person.Builder().setName(person).build(), decline, answer,
                ).setIsVideo(video))
                if (!public) builder.setFullScreenIntent(show, true)
            } else {
                // A cold wake is neither a foreground service nor a user-initiated job.
                // Android rejects CallStyle without a full-screen intent in this case.
                builder.addAction(Notification.Action.Builder(null, app.getString(R.string.rtc_notify_decline), decline).build())
                    .addAction(Notification.Action.Builder(null, app.getString(R.string.rtc_notify_answer), answer).build())
            }
            return builder
        }
        fun notice(fullScreen: Boolean) = build(fullScreen, public = false)
            .setPublicVersion(build(fullScreen, public = true).build())
            .addExtras(Bundle().apply {
                putString(NoticeScope, owner)
                putString(AlertKey, key)
                putLong(AlertDeadline, deadline)
                putBoolean(AlertVideo, video)
                if (groupTarget != null) {
                    putString(AlertGroupTarget, groupTarget)
                    putLong(AlertGroupRevision, groupRevision)
                    putString(AlertGroupAlternate, alternateGroupKey)
                }
                if (tag == "rtc") putString(RingProcess, processInstance)
            }).build()
        if (!current() || DebugServices.blocked) return false
        if (app.fullScreenCallsAllowed()) {
            try {
                manager.notify(tag, id, notice(true))
                return true
            } catch (_: SecurityException) {
                // Access may change between the permission check and posting.
            } catch (_: IllegalArgumentException) {
                // Some systems strip the full-screen intent before validating CallStyle.
            }
        }
        if (manager.areNotificationsEnabled() && current() && !DebugServices.blocked) {
            manager.notify(tag, id, notice(false))
            return true
        }
        return false
    }

    companion object {
        // Called from the in-process UI only. Never persist permission to answer a call.
        private var accepted: IncomingAlert? = null
        val changes = MutableStateFlow(0L)
        fun changed() { changes.update { it + 1L } }

        fun pending(app: Context, key: String): IncomingAlert? {
            if (DebugServices.blocked) return null
            val manager = app.getSystemService(NotificationManager::class.java) ?: return null
            // cancel() can return while Android still reports the old row. Its controller
            // clears incomingKey synchronously, before the lock-screen observer runs.
            // Rings surviving process death are handled by the cold owner instead.
            return manager.activeNotifications.firstNotNullOfOrNull { row ->
                val valid = if (row.isColdCall()) isCurrentColdKey(key)
                    else row.tag == "rtc" && RinloCallService.active?.incomingKey == key
                if (valid) fromRow(row, key) else null
            }
        }

        fun fromRow(row: StatusBarNotification, key: String): IncomingAlert? {
            val extras = row.notification.extras
            if (row.notification.channelId != RingChannel || extras.getString(AlertKey) != key) return null
            return IncomingAlert(key, extras.getBoolean(AlertVideo), extras.getLong(AlertDeadline),
                extras.getString(NoticeScope).takeIf { row.isColdCall() },
                extras.getString(AlertGroupTarget), extras.getLong(AlertGroupRevision),
                extras.getString(AlertGroupAlternate)).takeIf { it.current() }
        }

        fun waitForController(alert: IncomingAlert) {
            accepted = alert.takeIf { it.groupTarget == null }
            GroupRingHandoff.replace(alert.takeIf { it.groupTarget != null }, answer = true)
        }

        fun takeAnswer(key: String): Boolean {
            if (GroupRingHandoff.takeConfirmedAnswer(key)) return true
            val pending = accepted ?: return false
            if (pending.current() && pending.key != key) return false
            accepted = null
            return pending.key == key && pending.current() && !DebugServices.blocked
        }

        fun declined(app: Context, key: String): Boolean =
            app.getSharedPreferences(DeclinedCalls, Context.MODE_PRIVATE).getLong(key, 0L) -
                System.currentTimeMillis() in 1L..GroupInviteLifetimeMillis
    }

    /** No controller exists in a wake-only process. Re-open the same authorized SDK lease and
     * revalidate the outstanding encrypted offer before sending a rejection. */
    suspend fun declineCold(app: Context) = withContext(Dispatchers.IO) {
        val left = deadline - SystemClock.elapsedRealtime()
        if (left !in 1L..lifetime || DebugServices.blocked) return@withContext
        rememberDecline(app, deadline, key, alternateGroupKey.takeIf { groupTarget != null }, flush = true)
        // Group invitations use Olm to-device events. There is no direct offer to reject in
        // room history, and replaying a direct-call rejection here could target a different call.
        if (groupTarget != null) return@withContext
        val now = System.currentTimeMillis()
        val local = BackgroundDelivery.selected(app)?.takeIf { it.allows(WakeKind.Matrix) }
        val work = if (local != null) {
            OneTimeWorkRequest.Builder(NoticeCatchUpWorker::class.java)
                .setInputData(BackgroundDelivery.input(local.account.generation, matrixOnly = true))
        } else {
            val generation = RinloWakeBindings(app).read()?.account?.generation ?: return@withContext
            val envelope = WakeEnvelope(WakeKind.Matrix, generation, now)
            OneTimeWorkRequest.Builder(RinloPushWorker::class.java).setInputData(RinloPushWork.input(envelope))
        }
        WorkManager.getInstance(app).enqueue(work.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()).await()
    }
}
