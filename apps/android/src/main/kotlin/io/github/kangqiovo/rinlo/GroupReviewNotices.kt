package io.github.kangqiovo.rinlo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Bundle
import io.github.kangqiovo.rinlo.chat.*
import io.github.kangqiovo.rinlo.session.AndroidMatrixSession
import io.github.kangqiovo.rinlo.ui.RinloNoticeKind
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

/** A wake only prompts a directory read. The server decides which rooms may be reviewed. */
internal object GroupReviewNotices {
    const val ID = 5523
    const val TARGET = "group-reviews"
    private const val CHANNEL = "rinlo.contact"
    private const val ACTIVE = "active"

    private fun store(context: Context) = context.getSharedPreferences("rinlo-group-review-v1", Context.MODE_PRIVATE)
    private fun key(namespace: String) = noticeFingerprint(namespace, TARGET)
    private fun allowed(context: Context) = !DebugServices.blocked && RinloSystemNotices(context).read().let {
        it.systemAllowed && RinloNoticeKind.CONTACT in it.enabled
    }

    @Synchronized
    fun clear(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.let { SubmittedNotices.cancel(it, ID) }
        store(context).edit().remove(ACTIVE).apply()
    }

    @Synchronized
    fun retainOwner(context: Context, namespace: String) {
        val active = store(context).getString(ACTIVE, null) ?: return
        if (active != key(namespace)) clear(context)
    }

    private fun GroupInboxSnapshot.receipts(namespace: String) = rooms.mapTo(mutableSetOf()) { id ->
        val revision = revisions[id]
        (if (revision != null) "v" else "l") + noticeFingerprint(namespace, id + "\u0000" + revision.orEmpty())
    }

    // A delegated room can be absent for one lookup while its permissions are being
    // rechecked. A revision never returns for a new request. Legacy IDs must expire
    // on removal, otherwise the same room could never alert again.
    private fun retained(previous: Set<String>, pending: Set<String>): Set<String> {
        val recent = previous.asSequence().filter { it.startsWith("v") && it !in pending }.take(128)
        return pending + recent
    }

    fun viewed(context: Context, owner: LoginSessionOwner, snapshot: GroupInboxSnapshot) {
        val identity = owner.identity ?: return
        owner.ifReadyForPush(identity) {
            synchronized(this) {
                val account = key(owner.namespace)
                if (store(context).getString(ACTIVE, null) == account) clear(context)
                val previous = store(context).getStringSet(account, null).orEmpty()
                val next = retained(previous, snapshot.receipts(owner.namespace))
                if (next != previous) store(context).edit().putStringSet(account, next).apply()
            }
        }
    }

    suspend fun reconcile(
        context: Context, namespace: String, snapshot: GroupInboxSnapshot, auth: WakeAuthorization,
        current: () -> Boolean = { true },
    ) {
        val pending = snapshot.receipts(namespace)
        val account = key(namespace)
        fun applyResult() = auth.runIfCurrent {
            synchronized(this) {
                if (!current() || !allowed(context)) return@synchronized
                retainOwner(context, namespace)
                val state = store(context)
                val previous = state.getStringSet(account, null).orEmpty()
                if (pending.isEmpty() && state.contains(ACTIVE)) clear(context)
                val next = retained(previous, pending)
                if (previous == next) return@synchronized
                val changed = !previous.containsAll(pending)
                if (changed && !notify(context, namespace)) return@synchronized
                val editor = state.edit().putStringSet(account, next)
                if (changed) editor.putString(ACTIVE, account)
                editor.apply()
            }
        }
        if (store(context).getStringSet(account, null).orEmpty().containsAll(pending)) applyResult()
        else NotificationPacing.deliver { applyResult() }
    }

    private fun notify(context: Context, namespace: String): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        val channel = manager.getNotificationChannel(CHANNEL)
        if (channel?.importance == NotificationManager.IMPORTANCE_NONE) return false
        if (channel == null) manager.createNotificationChannel(NotificationChannel(
            CHANNEL, context.getString(R.string.push_contact_change), NotificationManager.IMPORTANCE_DEFAULT,
        ).apply { lockscreenVisibility = Notification.VISIBILITY_PRIVATE })
        val open = PendingIntent.getActivity(context, ID,
            noticeIntent(context, RinloNoticeKind.CONTACT, namespace, TARGET),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notice = Notification.Builder(context, CHANNEL)
            // A system-generated parent row launches MAIN and loses the review route.
            .setGroup("rinlo.group-reviews")
            .setSmallIcon(R.drawable.ic_rinlo_notice)
            .setContentTitle(context.getString(R.string.push_group_application))
            .setContentText(context.getString(R.string.push_group_review))
            .setCategory(Notification.CATEGORY_SOCIAL)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setContentIntent(open).setAutoCancel(true)
            .addExtras(Bundle().apply {
                putString(NoticeScope, namespace)
                putBoolean(NoticeCountOnly, true)
            }).build()
        return try {
            SubmittedNotices.post(manager, null, ID, notice)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun AndroidMatrixSession.managed() = observeReviewRooms().map { rooms ->
        rooms.filter { it.membership == DirectMembership.JOINED && !it.muted &&
            (it.group?.role == GroupRole.OWNER || it.group?.role == GroupRole.ADMIN)
        }.associate { it.id to (it.group?.role == GroupRole.ADMIN) }
    }.distinctUntilChanged()

    private suspend fun refresh(
        context: Context, session: AndroidMatrixSession, namespace: String, auth: WakeAuthorization,
        roles: Map<String, Boolean>, current: () -> Boolean,
    ) {
        if (!auth.runIfCurrent {} || !allowed(context)) return
        if (roles.isEmpty()) {
            // An empty SDK projection during startup is not proof that previous applications vanished.
            auth.runIfCurrent {
                if (current() && store(context).getString(ACTIVE, null) == key(namespace)) clear(context)
            }
            return
        }
        val result = session.groupDirectory.inboxSnapshot(roles.filterValues { it }.keys)
        val visible = GroupInboxSnapshot(result.rooms.intersect(roles.keys), result.revisions)
        currentCoroutineContext().ensureActive()
        reconcile(context, namespace, visible, auth, current)
    }

    suspend fun checkOnce(
        context: Context, session: AndroidMatrixSession, namespace: String, auth: WakeAuthorization,
    ) {
        if (!allowed(context)) return
        try {
            withTimeoutOrNull(4_000L) { refresh(context, session, namespace, auth, session.managed().first()) { true } }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
        }
    }

    /** Coalesce bursts separately from encrypted timeline and ring processing. Renew
     * delegated watches before their ten-minute expiry, even on a quiet connection. */
    suspend fun listen(
        context: Context, session: AndroidMatrixSession, namespace: String,
        auth: WakeAuthorization, hints: Channel<Unit>,
    ) = coroutineScope {
        val latest = MutableStateFlow<Map<String, Boolean>?>(null)
        val watch = launch {
            session.managed().retryWhen { _, _ -> delay(5_000L); true }.collect {
                latest.value = it
                hints.trySend(Unit)
            }
        }
        try {
            var retry = 2_000L
            while (isActive && auth.runIfCurrent {}) {
                withTimeoutOrNull(120_000L) { hints.receive() }
                val roles = latest.value ?: continue
                try {
                    refresh(context, session, namespace, auth, roles) { latest.value == roles }
                    retry = 2_000L
                    delay(2_000L)
                } catch (failure: Exception) {
                    ensureActive()
                    if ((failure as? GroupDirectoryException)?.reason == GroupDirectoryError.LIMITED) retry = 60_000L
                    delay(retry)
                    retry = (retry * 2).coerceAtMost(120_000L)
                    hints.trySend(Unit)
                }
            }
        } finally {
            watch.cancel()
        }
    }
}
