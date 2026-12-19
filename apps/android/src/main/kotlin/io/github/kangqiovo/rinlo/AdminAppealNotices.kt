package io.github.kangqiovo.rinlo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import io.github.kangqiovo.rinlo.admin.AdminAccess
import io.github.kangqiovo.rinlo.admin.AdminFailureKind
import io.github.kangqiovo.rinlo.chat.ContactUpdate
import io.github.kangqiovo.rinlo.chat.ContactUpdateKind
import io.github.kangqiovo.rinlo.session.AndroidMatrixSession
import io.github.kangqiovo.rinlo.session.SessionIdentity
import io.github.kangqiovo.rinlo.ui.RinloNoticeKind
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.admin_appeal_count
import io.github.kangqiovo.rinlo.ui.resources.admin_appeals
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.getString

internal fun adminBadgeKey(userId: String) = MessageDigest.getInstance("SHA-256")
    .digest(userId.encodeToByteArray()).toHexString()

internal fun latestAdminGrant(owner: String, updates: List<ContactUpdate>): Boolean? =
    updates.asSequence().filter { it.memberId == owner &&
        (it.kind == ContactUpdateKind.APP_ADMIN_GRANTED || it.kind == ContactUpdateKind.APP_ADMIN_REVOKED)
    }.maxByOrNull { it.id.removePrefix("app-admin-").toLongOrNull() ?: 0L }
        ?.let { it.kind == ContactUpdateKind.APP_ADMIN_GRANTED }

/** An eligibility hint only saves a network request. Neither a saved badge nor a directory event
 * grants permission to notify. Each publication follows a fresh authenticated access response. */
internal object AdminAppealNotices {
    const val CHANNEL = "rinlo.admin.appeals"
    const val ID = 5521
    private const val PREFS = "rinlo-appeal-notice"
    private var generation = 0L
    private var requested = 0L
    private var completed = 0L

    private fun owner(namespace: String, identity: SessionIdentity) =
        noticeFingerprint(namespace, "appeals\u0000" + identity.userId + "\u0000" + identity.deviceId)

    private fun receipt(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun manager(context: Context) = checkNotNull(context.getSystemService(NotificationManager::class.java))

    private fun enabled(context: Context): Boolean {
        val options = RinloSystemNotices(context).read()
        return !DebugServices.blocked && options.systemAllowed && RinloNoticeKind.CONTACT in options.enabled &&
            manager(context).getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    @Synchronized
    fun clear(context: Context) {
        generation++
        receipt(context).edit().clear().apply()
        SubmittedNotices.cancel(manager(context), ID)
    }

    @Synchronized
    fun retainOwner(context: Context, namespace: String, identity: SessionIdentity) {
        val previous = receipt(context).getString("owner", null)
        if (previous != null && previous != owner(namespace, identity)) clear(context)
    }

    @Synchronized
    fun empty(context: Context, namespace: String, identity: SessionIdentity) {
        generation++
        val state = receipt(context)
        if (state.getString("owner", null) == owner(namespace, identity) && state.getLong("count", 0L) > 0L) {
            seen(context, namespace, identity, 0L, 0L)
        }
    }

    @Synchronized
    fun accepts(context: Context, namespace: String, identity: SessionIdentity, token: String?): Boolean {
        val state = receipt(context)
        return token != null && token == state.getString("tap", null) &&
            state.getString("owner", null) == owner(namespace, identity) && enabled(context)
    }

    /** A visible in-app reminder or a freshly loaded queue supersedes a tray notification.
     * A lower revision can be the next oldest unanswered request after a decision. */
    @Synchronized
    fun seen(context: Context, namespace: String, identity: SessionIdentity, count: Long, revision: Long?) {
        val state = receipt(context)
        val key = owner(namespace, identity)
        val high = if (state.getString("owner", null) == key) state.getLong("high", 0L) else 0L
        generation++
        state.edit().putString("owner", key).putLong("count", count).putLong("high", maxOf(high, revision ?: 0))
            .remove("tap").apply()
        SubmittedNotices.cancel(manager(context), ID)
    }

    suspend fun refresh(
        context: Context, namespace: String, identity: SessionIdentity, authority: WakeAuthorization,
        updates: suspend () -> List<ContactUpdate>,
        fetch: suspend () -> AdminAccess,
    ) {
        // Keep this work bounded and isolated from Matrix delivery and retries.
        try {
            withTimeoutOrNull(3_500L) {
                withContext(Dispatchers.IO) {
                    if (!authority.runIfCurrent {} || !enabled(context)) return@withContext
                    val badges = context.getSharedPreferences("rinlo-admin-badges", Context.MODE_PRIVATE)
                    val badge = adminBadgeKey(identity.userId)
                    if (!badges.getBoolean(badge, false)) {
                        // Include a newly promoted admin even if no management page has been opened.
                        if (latestAdminGrant(identity.userId, updates()) != true) return@withContext
                    }
                    val (epoch, request) = synchronized(this@AdminAppealNotices) { generation to ++requested }
                    if (!authority.runIfCurrent {}) return@withContext
                    val access = try {
                        fetch()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        val reason = error.adminFailureKind()
                        if (reason == AdminFailureKind.FORBIDDEN || reason == AdminFailureKind.UNAUTHENTICATED) {
                            authority.runIfCurrent {
                                synchronized(this@AdminAppealNotices) {
                                    if (epoch == generation && request > completed) {
                                        completed = request
                                        badges.edit().remove(badge).apply()
                                        clear(context)
                                    }
                                }
                            }
                        }
                        return@withContext
                    }
                    if (access.userId != identity.userId) return@withContext
                    val count = access.pendingAppeals?.takeIf { it >= 0L } ?: return@withContext
                    val title = getString(Res.string.admin_appeals)
                    val summary = getString(Res.string.admin_appeal_count, count)
                    currentCoroutineContext().ensureActive()
                    authority.runIfCurrent {
                        synchronized(this@AdminAppealNotices) {
                            if (epoch == generation && request > completed && enabled(context)) {
                                completed = request
                                if (!badges.getBoolean(badge, false)) badges.edit().putBoolean(badge, true).apply()
                                publish(context, namespace, identity, count, access.pendingAppealRevision, title, summary)
                            }
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A notification permission or service failure must not suppress normal delivery.
        }
    }

    private fun publish(
        context: Context, namespace: String, identity: SessionIdentity,
        count: Long, revision: Long?, title: String, summary: String,
    ) {
        val key = owner(namespace, identity)
        retainOwner(context, namespace, identity)
        val state = receipt(context)
        val high = state.getLong("high", 0L)
        val previous = state.getLong("count", 0L)
        if (count == 0L) {
            if (previous > 0 || state.contains("tap")) seen(context, namespace, identity, 0L, revision)
            return
        }
        val arrival = if (revision == null) count > previous else revision > high
        val manager = manager(context)
        if (!arrival) {
            if (count == previous) return
            // Updating the count may not bring back a dismissed notification.
            if (manager.activeNotifications.none { it.id == ID && it.notification.channelId == CHANNEL }) {
                seen(context, namespace, identity, count, revision)
                return
            }
        }
        manager.createNotificationChannel(NotificationChannel(CHANNEL, title, NotificationManager.IMPORTANCE_DEFAULT)
            .apply { lockscreenVisibility = Notification.VISIBILITY_SECRET })
        if (!enabled(context)) return
        val token = UUID.randomUUID().toString()
        val tap = Intent(context, MainActivity::class.java)
            .setAction(OPEN_APPEAL_NOTICES).setIdentifier(token).putExtra(NoticeScope, namespace)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(context, ID, tap,
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)
        val notice = Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_rinlo_notice)
            .setGroup("rinlo.admin-appeals")
            .setContentTitle(title).setContentText(summary).setNumber(count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            .setContentIntent(pending).setAutoCancel(true).setOnlyAlertOnce(!arrival)
            .setCategory(Notification.CATEGORY_STATUS).setVisibility(Notification.VISIBILITY_SECRET)
            .addExtras(Bundle().apply { putBoolean(NoticeCountOnly, true) }).build()
        try {
            SubmittedNotices.post(manager, null, ID, notice)
        } catch (_: SecurityException) {
            pending.cancel()
            return // Permission changed after the channel and app checks.
        }
        state.edit().putString("owner", key).putLong("count", count).putLong("high", maxOf(high, revision ?: 0))
            .putString("tap", token).apply()
    }
}

internal suspend fun AndroidMatrixSession.refreshAppealNotice(
    context: Context, namespace: String, identity: SessionIdentity, auth: WakeAuthorization,
    updates: List<ContactUpdate>? = null,
) = AdminAppealNotices.refresh(context, namespace, identity, auth,
    updates = { updates ?: observeContactUpdates().first() }, fetch = { readAdminAppealAccess(identity) })
