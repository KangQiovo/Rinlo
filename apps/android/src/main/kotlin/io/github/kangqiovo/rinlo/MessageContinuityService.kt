package io.github.kangqiovo.rinlo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import io.github.kangqiovo.rinlo.session.AndroidMatrixSession
import io.github.kangqiovo.rinlo.session.MatrixSessionFailure
import io.github.kangqiovo.rinlo.session.SessionFailureReason
import io.github.kangqiovo.rinlo.ui.RinloNoticeKind
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select

/** A visible, user-started service independent of the Activity and its task. */
class MessageContinuityService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var receiver: Job? = null
    private var generation: String? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            BackgroundDelivery.stopContinuity(this, intent.identifier)
            if (generation == null || generation == intent.identifier) stopSelf(startId)
            return START_NOT_STICKY
        }
        val requested = BackgroundDelivery.startGeneration(intent)
        if (requested == null || BackgroundDelivery.selected(this, requested)?.matrix != true ||
            !BackgroundDelivery.channelAllowed(this)) {
            BackgroundDelivery.stopContinuity(this, requested)
            if (generation == null || generation == requested) stopSelf(startId)
            return START_NOT_STICKY
        }
        try {
            val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING else 0
            startForeground(STATUS, notification(requested), type)
        } catch (_: Exception) {
            BackgroundDelivery.stopContinuity(this, requested)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        BackgroundDelivery.connected.value = true
        if (generation != requested || receiver?.isActive != true) {
            receiver?.cancel()
            generation = requested
            receiver = scope.launch {
                try {
                    coroutineScope {
                        val monitor = launch {
                            while (isActive) {
                                delay(15_000)
                                if (BackgroundDelivery.selected(applicationContext, requested)?.matrix != true ||
                                    !BackgroundDelivery.channelAllowed(applicationContext)) {
                                    BackgroundDelivery.stopContinuity(applicationContext, requested)
                                    this@coroutineScope.cancel()
                                    break
                                }
                            }
                        }
                        try { receive(requested) } finally { monitor.cancel() }
                    }
                } finally {
                    val finished = currentCoroutineContext().job
                    withContext(NonCancellable + Dispatchers.Main.immediate) {
                        if (receiver === finished) stopSelf()
                    }
                }
            }
        }
        // Removing the task leaves this foreground service running. After a process
        // death only a resumed Activity can reapply an explicitly saved preference.
        return START_NOT_STICKY
    }

    private suspend fun receive(id: String) {
        fun current() = BackgroundDelivery.selected(applicationContext, id)?.takeIf { it.matrix }?.account
        var pause = 2_500L
        while (currentCoroutineContext().isActive && DebugServices.permitsWake()) {
            val account = current() ?: return
            try {
                // The Activity's owner already synchronizes and posts notifications. Wait for
                // it to close instead of contending for the same crypto store.
                LoginSessionOwner.ownership.awaitAvailable()
                val matrix = Channel<Unit>(Channel.CONFLATED)
                val moments = Channel<Unit>(Channel.CONFLATED)
                val roles = Channel<Unit>(Channel.CONFLATED)
                var active: AndroidMatrixSession? = null
                LoginSessionOwner.ownership.runContinuity(
                    account, ::current,
                    relay = { kind ->
                        if (kind == WakeKind.Matrix) roles.trySend(Unit)
                        (if (kind == WakeKind.Matrix) matrix else moments).trySend(Unit).isSuccess
                    },
                    close = {
                        matrix.close()
                        moments.close()
                        roles.close()
                        active?.close()
                    },
                ) { auth ->
                    val session = AndroidMatrixSession(applicationContext, account.namespace, account.endpoint)
                    active = session
                    if (session.resume() != account.identity || !auth.runIfCurrent {}) return@runContinuity
                    listen(session, account, auth, matrix, moments, roles)
                }
                pause = 2_500L
            } catch (cancelled: CancellationException) {
                currentCoroutineContext().ensureActive() // UI took over, only the child lease ended
                pause = 2_500L
            } catch (failure: MatrixSessionFailure) {
                if (failure.reason == SessionFailureReason.SESSION_INVALIDATED ||
                    failure.reason == SessionFailureReason.MISSING_STORE) return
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
        matrix: Channel<Unit>, moments: Channel<Unit>, roles: Channel<Unit>,
    ) = coroutineScope {
        val notices = RinloSystemNotices(applicationContext)
        val policy = WakeMemberAccess()
        suspend fun dispatch(kind: WakeKind) =
            completeColdWakeNotice(applicationContext, session, WakeRequest(account, kind), auth,
                refreshRoles = false, policy = policy)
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
                withTimeoutOrNull(105_000L) { roles.receive() }
            }
        }
        val activity = launch {
            while (isActive && auth.runIfCurrent {}) {
                try {
                    if (notices.allowsWake(WakeKind.Moments)) {
                        withTimeoutOrNull(20_000L) { dispatch(WakeKind.Moments) }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // One failed activity lookup must not interrupt chat or call delivery.
                }
                withTimeoutOrNull(60_000) { moments.receive() }
            }
        }
        val receiver = launch {
            consumeContinuityMatrix(matrix, auth, { notices.allowsWake(WakeKind.Matrix) }) {
                dispatch(WakeKind.Matrix)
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
        try {
            session.notificationBatches().conflate().collect { matrix.trySend(Unit) }
        } finally {
            activity.cancel()
            directory.cancel()
            receiver.cancel()
            enrollment.cancel()
        }
    }

    private fun notification(requested: String): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.delivery_channel), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) },
        )
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val stop = PendingIntent.getService(this, STATUS,
            Intent(this, MessageContinuityService::class.java).setAction(STOP).setIdentifier(requested), flags)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_rinlo_notice)
            .setContentTitle(getString(R.string.delivery_active))
            .setContentText(getString(R.string.delivery_detail))
            .setContentIntent(PendingIntent.getActivity(this, STATUS, Intent(this, MainActivity::class.java), flags))
            .setDeleteIntent(stop)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .setOnlyAlertOnce(true).setOngoing(true).setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, getString(R.string.delivery_stop), stop).build())
            .build()
    }

    override fun onDestroy() {
        receiver = null
        scope.cancel()
        BackgroundDelivery.connected.value = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        internal const val CHANNEL = "rinlo.background.receive"
        private const val STOP = "io.github.kangqiovo.rinlo.STOP_RECEIVING"
        private const val STATUS = 28361
    }
}

private enum class MatrixWakeTrigger { Batch, Retry, Closed }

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
    dispatch: suspend () -> Boolean,
) {
    var retryPending = false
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
        val delivered = withTimeoutOrNull(timeoutMillis) { dispatch() } == true
        retryPending = !delivered && trigger == MatrixWakeTrigger.Batch
    }
}
