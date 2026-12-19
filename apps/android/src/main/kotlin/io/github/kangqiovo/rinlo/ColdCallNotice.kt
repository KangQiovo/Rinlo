package io.github.kangqiovo.rinlo

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.os.Bundle
import android.service.notification.StatusBarNotification
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import io.github.kangqiovo.rinlo.session.RinloInviteLifetimeMillis
import io.github.kangqiovo.rinlo.ui.RinloNoticeKind
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

private const val ColdCallId = 0x19CA2
private const val ColdTag = "rinlo.ring."
internal const val MissedCallId = 0x19CA3
private const val MissedTag = "rinlo.missed."
internal const val MissedChannel = "rinlo.calls.missed"
internal fun missedTag(target: String) = MissedTag + target

internal fun StatusBarNotification.isMissedCallFor(target: String): Boolean =
    id == MissedCallId && tag == missedTag(target)

// Null means this process has not inspected the system's surviving notifications yet.
// Keep just the opaque invitation identity and display data, never the offer or a decision.
private val cleared = IncomingAlert("", false, 0)
private val coldAlert = AtomicReference<IncomingAlert?>(null)
internal fun StatusBarNotification.isColdCall() =
    (id == ColdCallId && (tag == null || tag?.startsWith(ColdTag) == true)) || retiredRingKey() != null
internal fun isCurrentColdKey(key: String): Boolean = coldAlert.get()?.let { it.key == key } ?: true

/** Recover only a still-ringing row from this owner. Its hashes are routing hints,
 * never authority for an application action or a substitute for the next Olm packet. */
internal fun previousGroupAlert(context: Context, owner: String): IncomingAlert? {
    val remembered = coldAlert.get()
    if (remembered != null) return remembered.takeIf {
        it.coldOwner == owner && it.groupTarget != null && it.current()
    }
    val manager = context.getSystemService(NotificationManager::class.java) ?: return null
    return manager.activeNotifications.firstNotNullOfOrNull { item ->
        if (!item.isColdCall()) return@firstNotNullOfOrNull null
        val key = item.retiredRingKey() ?: item.tag?.removePrefix(ColdTag) ?: return@firstNotNullOfOrNull null
        IncomingAlert.fromRow(item, key)?.takeIf { it.coldOwner == owner && it.groupTarget != null }
    }
}

internal fun IncomingAlert.replacement(): IncomingAlert? = coldAlert.get()?.takeIf {
    coldOwner != null && coldOwner == it.coldOwner && key != it.key && it.current() && !DebugServices.blocked
}

/** The cold SDK has already decrypted and verified a joined, unmuted one-to-one room. */
internal fun verifiedIncoming(
    pending: RinloCallEnvelope?, now: Long, elapsed: Long = SystemClock.elapsedRealtime(),
): Boolean = pending != null && !pending.fromOwnDevice && pending.signal.type == "offer" &&
    pending.remainingMillis(now, elapsed) > 0L && validRtcDescription(pending.signal.sdp.orEmpty(), pending.signal.video)

internal fun refreshColdCall(
    context: Context, request: WakeRequest, current: WakeAuthorization, pending: RinloCallEnvelope?,
    group: ColdGroupRing? = null,
): Boolean {
    return current.runIfCurrent {
        val began = SystemClock.elapsedRealtime()
        val now = System.currentTimeMillis()
        val owner = request.account.namespace
        val direct = pending?.takeIf { verifiedIncoming(it, now, began) }
        val conference = group?.takeIf {
            val recipient = request.account.identity
            direct == null && it.alert.coldOwner == owner &&
                it.alert.groupTarget == groupRingTarget(owner, recipient.userId, recipient.deviceId, it.roomId) &&
                it.alert.current()
        }
        val roomId = direct?.roomId ?: conference?.roomId
        if (roomId == null || !context.cachedMemberFeatures(request.account.identity.userId).canCall ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED ||
            !RinloSystemNotices(context).read().let { it.systemAllowed && RinloNoticeKind.CHAT in it.enabled }
        ) {
            clearColdCall(context)
            return@runIfCurrent
        }
        val identity = conference?.alert ?: checkNotNull(direct).let {
            IncomingAlert(incomingAlertKey(owner, roomId, it.signal), it.signal.video,
                began + it.remainingMillis(now, began).coerceAtMost(RinloInviteLifetimeMillis), owner)
        }
        val key = identity.key
        if (IncomingAlert.declined(context, key)) {
            clearColdCall(context, key)
            return@runIfCurrent
        }
        val previous = coldAlert.get()
        if (previous?.key == key && previous.current()) {
            if (conference != null) coldAlert.set(identity)
            current.incomingPosted()
            return@runIfCurrent
        }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return@runIfCurrent
        // Use a different Android notification identity for a redial, even when cancellation
        // and the new offer arrived in one sync. A same-key update would stop the ringtone.
        val tag = ColdTag + key
        val existing = manager.activeNotifications.filter { it.isColdCall() }
        // Reuse the exact surviving row, including the old live controller's random
        // notification ID. Reposting would ring twice and could extend its deadline.
        val surviving = existing.firstNotNullOfOrNull { row ->
            if (row.retiredRingKey() != key && (row.tag != tag || !isCurrentColdKey(key))) null
            else IncomingAlert.fromRow(row, key)?.takeIf {
                it.coldOwner == owner && it.video == identity.video && it.groupTarget == identity.groupTarget
            }?.let { row to it }
        }
        val alert = surviving?.second ?: identity
        coldAlert.set(alert)
        var posted = surviving != null
        try {
            existing.filterNot { it === surviving?.first }.forEach { manager.cancel(it.tag, it.id) }
            if (previous != null && previous !== cleared && previous.key != key) {
                // An earlier notify() may still be queued outside the active snapshot.
                manager.cancel(ColdTag + previous.key, ColdCallId)
            }
            if (!posted) {
                val destination = noticeIntent(context, RinloNoticeKind.CHAT, owner, noticeRoomKey(owner, roomId))
                val open = PendingIntent.getActivity(context, 0, destination, PendingIntent.FLAG_IMMUTABLE)
                val label = direct?.takeUnless {
                    context.hideChatDetails(owner, request.account.identity.userId, roomId)
                }?.let { noticeName(it.peerName, it.peerId) }
                posted = alert.post(context, owner,
                    label, open, ColdCallId, tag, ownId = request.account.identity.userId)
            }
        } finally {
            if (!posted) coldAlert.compareAndSet(alert, cleared)
            IncomingAlert.changed()
        }
        // FCM does not need to contain the caller, call ID or an expiry. Reconcile
        // once after this offer expires, using the same checked SDK lease.
        val envelope = WakeEnvelope(WakeKind.Matrix, request.account.generation, System.currentTimeMillis())
        val local = BackgroundDelivery.selected(context, request.account.generation)?.account == request.account
        val recheck = (if (local) {
            OneTimeWorkRequest.Builder(NoticeCatchUpWorker::class.java)
                .setInputData(BackgroundDelivery.input(request.account.generation, matrixOnly = true))
        } else {
            OneTimeWorkRequest.Builder(RinloPushWorker::class.java).setInputData(RinloPushWork.input(envelope))
        })
            .setInitialDelay((alert.deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L) + 1_000L, TimeUnit.MILLISECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "rinlo-expiry-" + noticeRoomKey(owner, direct?.signal?.callId ?: key), ExistingWorkPolicy.KEEP, recheck,
        )
        if (posted) current.incomingPosted()
    }
}

internal fun clearColdCallsForOwner(context: Context, owner: String) {
    val remembered = coldAlert.get()
    if (remembered?.coldOwner == owner) {
        clearColdCall(context, remembered.key)
    } else if (remembered == null) {
        // The OS may still hold a ring from a previous process.
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.activeNotifications.firstOrNull {
            it.isColdCall() && it.notification.extras.getString(NoticeScope) == owner
        }?.let { row ->
            clearColdCall(context, row.retiredRingKey() ?: row.tag?.removePrefix(ColdTag))
        }
    }
}

internal fun clearColdCall(context: Context, expectedKey: String? = null) {
    val previous = coldAlert.getAndUpdate { old ->
        if (expectedKey == null || old?.key == expectedKey) cleared else old
    }
    if (previous === cleared && expectedKey == null) return
    val manager = context.getSystemService(NotificationManager::class.java)
    // A live controller owned the original ("rtc", id). Never clear a current
    // controller even when it has taken over the same invitation. On first inspection
    // also reconcile untagged notifications left by older builds.
    manager?.activeNotifications?.forEach { row ->
        val old = row.retiredRingKey()
        if (old != null && (expectedKey == null || old == expectedKey) ||
            previous == null && expectedKey == null && row.isColdCall()
        ) manager.cancel(row.tag, row.id)
    }
    if (expectedKey != null) {
        // An earlier decline may finish after a new offer has been published.
        manager?.cancel(ColdTag + expectedKey, ColdCallId)
        if (previous != null && previous.key != expectedKey) return
    } else if (previous != null) {
        manager?.cancel(ColdTag + previous.key, ColdCallId)
    }
    IncomingAlert.changed()
}

/** Missed calls are private history notifications, never incoming/ringing calls. */
internal fun postMissedCall(
    context: Context, owner: String, roomId: String, peerLabel: String, video: Boolean, callId: String,
    ownId: String = owner,
) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    val preferences = RinloSystemNotices(context).read()
    if (!preferences.systemAllowed || RinloNoticeKind.CHAT !in preferences.enabled ||
        !context.cachedMemberFeatures(ownId).canCall) return
    val roomKey = noticeRoomKey(owner, roomId)
    val event = noticeRoomKey(roomKey, callId)
    val tag = MissedTag + roomKey
    // Avoid re-posting a dismissed call on the following ICE / expiry sync.
    val recent = context.getSharedPreferences("rinlo-call-receipts", Context.MODE_PRIVATE)
    val now = System.currentTimeMillis()
    if (recent.getLong(event, 0L) > now) return
    val channel = MissedChannel
    val title = context.getString(if (video) R.string.push_video_missed else R.string.push_voice_missed)
    val open = PendingIntent.getActivity(context, MissedCallId,
        noticeIntent(context, RinloNoticeKind.CHAT, owner, roomKey), PendingIntent.FLAG_IMMUTABLE)
    manager.createNotificationChannel(NotificationChannel(
        channel, context.getString(R.string.push_missed), NotificationManager.IMPORTANCE_DEFAULT,
    ).apply { lockscreenVisibility = Notification.VISIBILITY_PRIVATE })
    fun base() = Notification.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_rinlo_notice).setContentTitle(title).setContentIntent(open)
        .setGroup(tag)
        .setCategory(Notification.CATEGORY_MISSED_CALL).setAutoCancel(true)
    val hidden = context.hideChatDetails(owner, ownId, roomId)
    val notification = base().setContentText(if (hidden) null else noticeName(peerLabel, ""))
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setPublicVersion(base().setVisibility(Notification.VISIBILITY_PUBLIC).build())
        .addExtras(Bundle().apply {
            putString(NoticeScope, owner)
            putBoolean(NoticeCountOnly, hidden)
        })
        .build()
    if (!DebugServices.blocked) SubmittedNotices.post(manager, tag, MissedCallId, notification)
    val update = recent.edit().putLong(event, now + 180_000L)
    recent.all.forEach { (key, expiry) -> if (expiry !is Long || expiry <= now) update.remove(key) }
    update.apply()
}

internal fun clearMissedCalls(
    context: Context, owner: String? = null, roomId: String? = null,
    snapshot: Array<out StatusBarNotification>? = null, suppressedRooms: Set<String> = emptySet(),
) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    val target = if (roomId != null && owner != null) MissedTag + noticeRoomKey(owner, roomId) else null
    val suppressed by lazy {
        if (owner != null) suppressedRooms.mapTo(mutableSetOf()) { missedTag(noticeRoomKey(owner, it)) }
        else emptySet()
    }
    SubmittedNotices.retire(manager) {
        it.id == MissedCallId && (owner == null || owner != it.owner || it.tag == target || it.tag in suppressed)
    }
    for (item in snapshot ?: manager.activeNotifications) {
        if (item.id != MissedCallId && !item.isColdCall()) continue
        if (owner == null || item.notification.extras.getString(NoticeScope) != owner ||
            target != null && item.tag == target || item.tag in suppressed
        ) {
            val tag = item.tag
            if (item.isColdCall() && tag != null) clearColdCall(context, item.retiredRingKey() ?: tag.removePrefix(ColdTag))
            else manager.cancel(tag, item.id)
        }
    }
}
