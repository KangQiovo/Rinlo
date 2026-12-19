package io.github.kangqiovo.rinlo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import io.github.kangqiovo.rinlo.chat.MemberFeatures
import io.github.kangqiovo.rinlo.ui.RinloNoticeKind

/** A tray reminder never acknowledges the in-app dialog. The tap only opens Rinlo:
 * the active account must fetch its own current rules before it can show any reason. */
internal object MemberRestrictionNotices {
    const val ID = 5522
    private const val CHANNEL = "rinlo.contact"
    private const val ACTIVE = "active"
    private const val STORE = "rinlo-member-notice-v1"

    private fun receipts(context: Context) = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)

    @Synchronized
    fun clear(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.let { SubmittedNotices.cancel(it, ID) }
        receipts(context).edit().remove(ACTIVE).apply()
    }

    @Synchronized
    fun retainOwner(context: Context, namespace: String, userId: String) {
        val owner = receipts(context).all[ACTIVE] ?: return
        if (owner != noticeFingerprint(namespace, userId)) clear(context)
    }

    /** A replacement in a burst can be silently discarded by Android even when notify()
     * returns normally. Share the chat pacer, without holding the account lock or
     * delaying the enforcement of a changed restriction. */
    suspend fun reconcile(
        context: Context, namespace: String, access: MemberFeatures, authorization: WakeAuthorization,
        foreground: () -> Boolean = { false },
    ): Boolean {
        fun commit() = authorization.runIfCurrent {
            // Another receiver may have applied or acknowledged a newer revision while
            // this one was waiting. Read the still-pending lifts under the current lease.
            val restored = context.cacheMemberFeatures(access) ?: return@runIfCurrent
            publish(context, namespace, access, foreground(), restored)
        }
        if (foreground() || access.revision == 0L ||
            receipts(context).featureReceipt(noticeFingerprint(namespace, access.userId)).revision >= access.revision
        ) return commit()
        return NotificationPacing.deliver { commit() }
    }

    @Synchronized
    private fun publish(
        context: Context, namespace: String, access: MemberFeatures, foreground: Boolean, restored: Set<String>,
    ) {
        val state = receipts(context)
        val owner = noticeFingerprint(namespace, access.userId)
        retainOwner(context, namespace, access.userId)
        val previous = state.featureReceipt(owner)
        if (previous.revision > access.revision) return
        val now = System.currentTimeMillis()
        val current = access.copy(restrictions = access.restrictions.filterValues { (it.until ?: Long.MAX_VALUE) > now })
        val rules = current.restrictions.values
        val next = current.receipt()
        val acknowledged = context.retainedFeatures(access.userId, next)
        val lifted = restored.isNotEmpty()
        if (foreground || acknowledged.revision >= next.revision ||
            !lifted && (rules.isEmpty() || acknowledged.onlyLiftedTo(next))) {
            if (state.contains(ACTIVE)) clear(context)
            // Do not buzz when someone backgrounds a dialog which is already on screen.
            if (next != previous && next.revision > 0) {
                state.edit().putFeatureReceipt(owner, next).apply()
            }
            return
        }
        if (previous.revision == next.revision || DebugServices.blocked) return
        if (!lifted && previous.onlyLiftedTo(next)) {
            // A locally elapsed deadline alone cannot announce a server-side lift.
            state.edit().putFeatureReceipt(owner, next).apply()
            return
        }
        val options = RinloSystemNotices(context).read()
        if (!options.systemAllowed || RinloNoticeKind.CONTACT !in options.enabled) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = manager.getNotificationChannel(CHANNEL)
        if (channel?.importance == NotificationManager.IMPORTANCE_NONE) return
        if (channel == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.push_contact_change),
                NotificationManager.IMPORTANCE_DEFAULT).apply { lockscreenVisibility = Notification.VISIBILITY_PRIVATE })
        }
        val open = PendingIntent.getActivity(context, ID, Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val reminder = Notification.Builder(context, CHANNEL)
            .setGroup("rinlo.member-features")
            .setSmallIcon(R.drawable.ic_rinlo_notice)
            .setContentTitle(context.getString(when {
                !lifted -> R.string.push_feature_change
                rules.isEmpty() -> R.string.push_feature_restored
                else -> R.string.push_feature_updated
            }))
            .setContentText(context.getString(if (lifted) R.string.push_feature_review else R.string.push_feature_details))
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(open).setAutoCancel(true)
            .addExtras(Bundle().apply { putBoolean(NoticeCountOnly, true) })
        if (rules.isNotEmpty() && rules.all { it.until != null }) {
            reminder.setTimeoutAfter(rules.maxOf { checkNotNull(it.until) } - now)
        }
        try {
            // A new server revision supersedes the old status and its expiry. Retire
            // that obsolete reminder even if Android drops the replacement in a burst.
            if (state.contains(ACTIVE)) clear(context)
            SubmittedNotices.post(manager, null, ID, reminder.build())
        } catch (_: SecurityException) {
            return // The user can switch off notifications between the permission check and notify().
        }
        state.edit().putString(ACTIVE, owner).putFeatureReceipt(owner, next).apply()
    }
}
