package io.github.kangqiovo.rinlo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectMessageStatus
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.session.AndroidMatrixSession
import io.github.kangqiovo.rinlo.session.MatrixSessionFailure
import io.github.kangqiovo.rinlo.session.SessionFailureReason
import io.github.kangqiovo.rinlo.ui.RinloNoticeKind
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select

/** A visible, user-started service independent of the Activity and its task. */
class MessageContinuityService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var receiver: Job? = null
    private var activeRun: BackgroundDelivery.Run? = null
    private var lastCommand = 0

    override fun onBind(intent: Intent?) = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Removing the UI is not a user pause. Keep the existing SDK handoff and
        // sticky service; never start a second foreground service from here.
        activeRun?.takeIf { receiver?.isActive == true }?.let {
            TaskRemovalCatchUp.schedule(applicationContext, it)
        }
    }

    // Android remembers the result of the most recent command. A stale action
    // must not downgrade an otherwise live receiver to START_NOT_STICKY.
    private fun ignoredCommand(startId: Int): Int {
        if (activeRun != null && receiver?.isActive == true) return START_STICKY
        stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastCommand = startId
        if (intent?.action == STOP) {
            if (!BackgroundDelivery.stopFromNotification(this, intent.identifier)) return ignoredCommand(startId)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val requested = BackgroundDelivery.startRun(this, intent) ?: return ignoredCommand(startId)
        if (BackgroundDelivery.continuityAccount(this, requested.generation) == null) {
            BackgroundDelivery.stopContinuity(this, requested)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        try {
            val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING else 0
            startForeground(STATUS, notification(requested), type)
            check(BackgroundDelivery.foregroundStarted(this, requested))
        } catch (failure: Exception) {
            BackgroundDelivery.foregroundStartFailed(this, requested, failure)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (activeRun !== requested || receiver?.isActive != true) {
            receiver?.cancel()
            activeRun = requested
            receiver = scope.launch {
                try {
                    coroutineScope {
                        val monitor = launch {
                            while (isActive) {
                                delay(15_000)
                                if (verifiedReceiverAccount {
                                    BackgroundDelivery.continuityAccount(applicationContext, requested.generation)
                                } == null) {
                                    BackgroundDelivery.stopContinuity(applicationContext, requested)
                                    this@coroutineScope.cancel()
                                    break
                                }
                            }
                        }
                        try {
                            receiveOnNetwork(NetworkHealthMonitor.receiverRoutes(applicationContext),
                                changed = { route ->
                                    withContext(Dispatchers.Main.immediate) {
                                        if (activeRun === requested && BackgroundDelivery.updateRoute(requested, route)) {
                                            showConnectivity(requested, route == null)
                                        }
                                    }
                                },
                                receive = {
                                    receive(requested)
                                    // A permanent failure or revoked lease ended receive().
                                    this@coroutineScope.cancel()
                                },
                            )
                        } finally { monitor.cancel() }
                    }
                } finally {
                    val finished = currentCoroutineContext().job
                    withContext(NonCancellable + Dispatchers.Main.immediate) {
                        // A new start may already be queued in Android but not yet
                        // delivered to this Service. Never erase that newer command.
                        if (receiver === finished) stopSelf(lastCommand)
                    }
                }
            }
        }
        // Android decides whether to recreate this running service. Explicit stops
        // revoke the run before stopService(), even when reopen consent was saved.
        return START_STICKY
    }

    private suspend fun receive(run: BackgroundDelivery.Run) {
        fun current() = BackgroundDelivery.activeReceiver(applicationContext, run.generation, run)
        var pause = 2_500L
        while (currentCoroutineContext().isActive && DebugServices.permitsWake()) {
            val account = verifiedReceiverAccount(read = ::current) ?: return
            try {
                // The Activity's owner already synchronizes and posts notifications. Wait for
                // it to close instead of contending for the same crypto store.
                LoginSessionOwner.ownership.awaitAvailable()
                val matrix = Channel<Unit>(Channel.CONFLATED)
                val moments = Channel<Unit>(Channel.CONFLATED)
                val announcements = Channel<Unit>(Channel.CONFLATED)
                val roles = Channel<Long>(Channel.CONFLATED)
                var active: AndroidMatrixSession? = null
                LoginSessionOwner.ownership.runContinuity(
                    account, ::current,
                    relay = { kind ->
                        if (kind == WakeKind.Matrix) roles.trySend(SystemClock.elapsedRealtimeNanos())
                        (if (kind == WakeKind.Matrix) matrix else moments).trySend(Unit).isSuccess
                    },
                    relayAnnouncement = { announcements.trySend(Unit).isSuccess },
                    close = {
                        matrix.close()
                        moments.close()
                        announcements.close()
                        roles.close()
                        active?.let { sdk ->
                            closeReceiverSession(sdk::close) {
                                BackgroundDelivery.receiverCloseFailed(applicationContext, run, account.namespace)
                            }
                        }
                    },
                ) { auth ->
                    val session = AndroidMatrixSession(applicationContext, account.namespace, account.endpoint)
                    active = session
                    try {
                        if (session.resume() != account.identity) {
                            BackgroundDelivery.stopContinuity(applicationContext, run)
                            return@runContinuity
                        }
                        if (!auth.runIfCurrent {}) return@runContinuity
                        session.whileWakeSessionValid { listen(session, account, auth, matrix, moments, roles, announcements) }
                    } catch (failure: MatrixSessionFailure) {
                        if (failure.reason != SessionFailureReason.SESSION_INVALIDATED) throw failure
                        BackgroundDelivery.sessionInvalidated(applicationContext, account, auth)
                    }
                }
                pause = 2_500L
            } catch (cancelled: CancellationException) {
                currentCoroutineContext().ensureActive() // UI took over, only the child lease ended
                pause = 2_500L
            } catch (failure: MatrixSessionFailure) {
                if (failure.reason.endsContinuity()) {
                    BackgroundDelivery.stopContinuity(applicationContext, run)
                    return
                }
                pause = (pause * 2).coerceAtMost(60_000L)
            } catch (_: Exception) {
                pause = (pause * 2).coerceAtMost(60_000L)
            } catch (_: LinkageError) {
                return
            }
            delay(pause)
        }
    }

    private suspend fun listen(
        session: AndroidMatrixSession, account: WakeAccount, auth: WakeAuthorization,
        matrix: Channel<Unit>, moments: Channel<Unit>, roles: Channel<Long>, announcements: Channel<Unit>,
    ) = coroutineScope {
        val notices = RinloSystemNotices(applicationContext)
        val policy = WakeMemberAccess()
        val accessHints = Channel<Long>(Channel.CONFLATED)
        val reviewHints = Channel<Unit>(Channel.CONFLATED)
        val reviews = launch {
            GroupReviewNotices.listen(applicationContext, session, account.namespace, auth, reviewHints)
        }
        val accessJob = launch {
            RinloDirectPush.receiveAccessHints(accessHints, auth) { stamp ->
                if (policy.invalidateBefore(stamp)) {
                    policy.refresh(applicationContext, account, auth, notices, session::memberFeatures)
                }
            }
        }
        suspend fun dispatch(kind: WakeKind, previews: ContinuityPreviewRetry? = null) =
            completeColdWakeNotice(applicationContext, session, WakeRequest(account, kind), auth,
                refreshRoles = false, policy = policy, previews = previews)
        // Keep the directory separate from the E2EE message loop. A slow role lookup
        // must never delay a ring or turn a burst of room events into one request per message.
        val directory = launch {
            while (isActive && auth.runIfCurrent {}) {
                val options = notices.read()
                if (options.systemAllowed && RinloNoticeKind.CONTACT in options.enabled) {
                    session.tryRefreshAdminUpdates()
                    if (auth.runIfCurrent {}) matrix.trySend(Unit)
                    session.refreshAppealNotice(applicationContext, account.namespace, account.identity, auth)
                }
                delay(15_000L)
                // Also covers a failed fast lookup or a Matrix hint from WorkManager.
                withTimeoutOrNull(105_000L) { roles.receive() }?.let {
                    if (policy.invalidateBefore(it) && auth.runIfCurrent {}) matrix.trySend(Unit)
                }
            }
        }
        val reminders = launch {
            AnnouncementReminders.listenDirect(auth, waitForWake = { timeout ->
                withTimeoutOrNull(timeout) { announcements.receive() }
            }) {
                AnnouncementReminders.refresh(applicationContext, session, account.namespace, account.identity, auth)
            }
        }
        val activity = launch {
            consumeContinuityActivity(moments, auth, { notices.allowsWake(WakeKind.Moments) }) {
                dispatch(WakeKind.Moments)
            }
        }
        val receiver = launch {
            consumeContinuityMatrix(matrix, auth, { notices.allowsWake(WakeKind.Matrix) }) { previews ->
                dispatch(WakeKind.Matrix, previews)
            }
            // The lease is stale or its input closed. Stop the SDK collector and sibling work.
            this@coroutineScope.cancel()
        }
        // WorkManager relays notifications to this SDK owner instead of opening another
        // crypto store. Service restarts also check for a missed or interrupted rotation.
        val enrollment = launch {
            val push = RinloPushEnrollment(applicationContext, RinloSystemNotices(applicationContext))
            RinloFirebaseTransport.tokenChanges.collect {
                if (auth.runIfCurrent {}) push.refreshReceiver(session, account, auth)
            }
        }
        val direct = launch {
            try {
                RinloDirectPush.receive(auth, session::waitForRinloPush, signal = { hint ->
                    if (hint.matrix) {
                        val stamp = SystemClock.elapsedRealtimeNanos()
                        accessHints.trySend(stamp)
                        reviewHints.trySend(Unit)
                        roles.trySend(stamp)
                        matrix.trySend(Unit)
                    }
                    if (hint.contentChanged) announcements.trySend(Unit)
                    if (hint.moments) moments.trySend(Unit)
                })
            } finally {
                moments.trySend(Unit)
            }
        }
        try {
            session.notificationBatches().conflate().collect { matrix.trySend(Unit) }
        } finally {
            direct.cancel()
            accessJob.cancel()
            reviews.cancel()
            reminders.cancel()
            activity.cancel()
            directory.cancel()
            receiver.cancel()
            enrollment.cancel()
        }
    }

    private var offline = false

    private fun showConnectivity(requested: BackgroundDelivery.Run, disconnected: Boolean) {
        if (offline == disconnected) return
        offline = disconnected
        try {
            getSystemService(NotificationManager::class.java).notify(STATUS, notification(requested))
        } catch (_: RuntimeException) {
            // The permission monitor owns revocation. A display failure cannot kill sync.
        }
    }

    private fun notification(requested: BackgroundDelivery.Run): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.delivery_channel), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) },
        )
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val stop = PendingIntent.getService(this, STATUS,
            Intent(this, MessageContinuityService::class.java).setAction(STOP).setIdentifier(requested.id), flags)
        return Notification.Builder(this, CHANNEL)
            // A system-generated group summary opens the launcher, losing the chat
            // destination if a message gets folded into this long-lived service row.
            .setGroup(CHANNEL)
            .setSmallIcon(R.drawable.ic_rinlo_notice)
            .setContentTitle(getString(if (offline) R.string.delivery_waiting else R.string.delivery_active))
            .setContentText(getString(if (offline) R.string.delivery_waiting_detail else R.string.delivery_detail))
            .setContentIntent(PendingIntent.getActivity(this, STATUS, Intent(this, MainActivity::class.java), flags))
            // Dismissing the row must not revoke the user's restart choices.
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .setOnlyAlertOnce(true).setOngoing(true).setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, getString(R.string.delivery_stop), stop).build())
            .build()
    }

    override fun onDestroy() {
        receiver = null
        scope.cancel()
        BackgroundDelivery.foregroundEnded(this, activeRun)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        internal const val CHANNEL = "rinlo.background.receive"
        private const val STOP = "io.github.kangqiovo.rinlo.STOP_RECEIVING"
        private const val STATUS = 28361
    }
}

// runContinuity holds the store exclusively during non-cancellable cleanup.
// Retry the same SDK instance. On exhaustion keep the store reserved and
// retire the receiver so it cannot wait for its own unreleased lease.
internal suspend fun closeReceiverSession(close: suspend () -> Unit, retire: () -> Unit) {
    var closed = false
    try {
        repeat(3) { attempt ->
            try {
                close()
                closed = true
                return
            } catch (failure: MatrixSessionFailure) {
                if (attempt == 2 || failure.reason != SessionFailureReason.OPERATION_FAILED) throw failure
                delay(250L * (attempt + 1))
            }
        }
    } finally {
        if (!closed) retire()
    }
}

// A login metadata read can temporarily fail during the Activity-to-service
// handoff. Fail closed, then retry one fresh read before retiring this receiver.
// The SDK and notification callbacks always use the immediate, uncached check.
internal suspend fun verifiedReceiverAccount(
    retryMillis: Long = 2_500L,
    read: () -> WakeAccount?,
): WakeAccount? {
    fun attempt() = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    attempt()?.let { return it }
    delay(retryMillis)
    currentCoroutineContext().ensureActive()
    return attempt()
}

internal fun SessionFailureReason.endsContinuity(): Boolean = when (this) {
    SessionFailureReason.SESSION_INVALIDATED, SessionFailureReason.MISSING_STORE,
    SessionFailureReason.ACCOUNT_LOCKED, SessionFailureReason.ACCOUNT_DEACTIVATED,
    SessionFailureReason.ACCOUNT_LOGIN_DISABLED, SessionFailureReason.LOGIN_DENIED,
    SessionFailureReason.ORIGIN_MISMATCH, SessionFailureReason.CREDENTIALS_REJECTED -> true
    else -> false
}

/** A new default route cancels both the long poll and any backoff. collectLatest joins
 * the old SDK lease (including its NonCancellable close) before a new session opens. */
internal suspend fun receiveOnNetwork(
    routes: Flow<Any?>, changed: suspend (Any?) -> Unit, receive: suspend () -> Unit,
) {
    var initial = true
    routes.distinctUntilChanged().collectLatest { route ->
        val settle = !initial
        initial = false
        if (settle && route != null) delay(350L)
        changed(route)
        if (route != null) receive()
    }
}

private enum class MatrixWakeTrigger { Batch, Retry, Closed }

/** Local Megolm keys can arrive after the SDK commits a cursor. Keep only event identities
 * for this receiver, never previews or read markers. One timer covers all unread rooms. */
internal class ContinuityPreviewRetry {
    private var attempted = emptyMap<String, String>()
    private var pending = emptyMap<String, String>()

    fun observe(
        rooms: List<DirectRoom>, counts: Map<String, Int>, unprojected: Set<String> = emptySet(),
        allowsPreview: (String) -> Boolean,
    ) {
        pending = buildMap {
            // A missing directory entry also blocks count-only notifications.
            // Only the next authorized projection can decide whether to post it.
            for (id in unprojected) {
                val count = counts.getOrDefault(id, 0)
                if (count > 0) put(id, "count-$count")
            }
            for (room in rooms) {
                val count = counts.getOrDefault(room.id, 0)
                if (room.muted || room.isSelf || room.membership != DirectMembership.JOINED ||
                    count <= 0) continue
                val message = room.preview
                if (message == null) {
                    if (!room.localHistoryCleared && allowsPreview(room.id)) put(room.id, "count-$count")
                    continue
                }
                if (message.own || message.senderId.isNullOrBlank() ||
                    room.group == null && message.senderId != room.peerId) continue
                val event = message.eventId?.takeIf(String::isNotBlank) ?: continue
                val prior = pending[room.id]
                if (message.status != DirectMessageStatus.ENCRYPTED && prior == null) continue
                val marker = "event-$event"
                // Android may still be posting the count when an immediate second
                // batch resolves it. Keep the original check until the tray settles.
                val settling = message.status == DirectMessageStatus.SENT && prior != attempted[room.id] &&
                    (prior == marker || prior == "count-$count")
                if ((message.status == DirectMessageStatus.ENCRYPTED || settling) && allowsPreview(room.id)) {
                    put(room.id, marker)
                }
            }
        }
        if (attempted.isNotEmpty()) attempted = attempted.filterKeys { counts.getOrDefault(it, 0) > 0 }
    }

    val needsRetry get() = pending.any { (room, event) -> attempted[room] != event }

    // A new batch may interrupt the backoff before the keys arrive. Only spend the
    // attempt when the actual timer fires, even if several identical batches race it.
    fun beginRetry() { attempted = pending }
}

/**
 * A relayed push is already acknowledged by the worker. A failed lookup or rejection
 * still needs one more attempt even if the SDK sync cursor never changes again.
 * A fresh conflated batch supersedes the pending retry and has its own single retry.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun consumeContinuityMatrix(
    batches: ReceiveChannel<Unit>,
    authorization: WakeAuthorization,
    allowsWake: () -> Boolean,
    retryDelayMillis: Long = 1_500L,
    timeoutMillis: Long = 20_000L,
    dispatch: suspend (ContinuityPreviewRetry) -> Boolean,
) {
    var retryPending = false
    val previews = ContinuityPreviewRetry()
    while (true) {
        // Select atomically so a signal at the timer boundary cannot be dequeued and lost.
        val trigger = select<MatrixWakeTrigger> {
            batches.onReceiveCatching { if (it.isClosed) MatrixWakeTrigger.Closed else MatrixWakeTrigger.Batch }
            if (retryPending) onTimeout(retryDelayMillis) { MatrixWakeTrigger.Retry }
        }
        currentCoroutineContext().ensureActive()
        if (trigger == MatrixWakeTrigger.Closed || !authorization.runIfCurrent {}) return
        retryPending = false
        if (!allowsWake()) continue
        if (trigger == MatrixWakeTrigger.Retry) previews.beginRetry()
        val delivered = withTimeoutOrNull(timeoutMillis) { dispatch(previews) } == true
        retryPending = trigger == MatrixWakeTrigger.Batch && (!delivered || previews.needsRetry)
    }
}
