package io.github.kangqiovo.rinlo

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.annotation.RequiresApi
import io.github.kangqiovo.rinlo.chat.DirectIncoming
import io.github.kangqiovo.rinlo.ui.AiIssue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class AutoReplyState(
    val roomId: String? = null,
    val working: Boolean = false,
    val running: Boolean = false,
) {
    override fun toString(): String = "AutoReplyState(active=${roomId != null}, working=$working)"
}

/** All mutations run on Main. The SDK also checks the current request on IO before enqueueing. */
internal object AutoReplySession {
    private val current = MutableStateFlow(AutoReplyState())
    val state = current.asStateFlow()
    private var nextSessionId = SystemClock.elapsedRealtimeNanos()
    @Volatile internal var request: AutoReplyRequest? = null
        private set

    fun start(
        context: Context,
        roomId: String,
        incoming: Flow<DirectIncoming>,
        isAllowed: () -> Boolean,
        generate: suspend (String) -> AutoReplyDraft?,
        send: suspend (AutoReplyMessage, () -> Boolean) -> Boolean,
        report: (AiIssue?) -> Unit = {},
        sourcesCurrent: suspend (List<String>) -> Boolean = { true },
    ): Boolean {
        if (request != null || roomId.isBlank() || !isAllowed()) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        val channel = NotificationChannel(CHANNEL_ID, context.getString(R.string.auto_reply_channel), NotificationManager.IMPORTANCE_LOW)
        channel.setShowBadge(false)
        channel.lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        manager.createNotificationChannel(channel)
        if (!context.canShowAutoReplyNotification(manager)) return false
        val activation = AutoReplyRequest(++nextSessionId, roomId, incoming, isAllowed, generate, send, report, sourcesCurrent)
        request = activation
        publish(activation, working = false)
        return try {
            val service = context.startForegroundService(
                Intent(context, AutoReplyService::class.java).putExtra(EXTRA_SESSION, activation.id),
            )
            if (service == null) clear(activation)
            service != null
        } catch (_: RuntimeException) {
            clear(activation)
            false
        }
    }

    fun stop(context: Context) {
        val activation = request ?: return
        clear(activation)
        context.stopService(Intent(context, AutoReplyService::class.java))
    }

    internal fun publish(activation: AutoReplyRequest, working: Boolean, running: Boolean = current.value.running) {
        if (request === activation) current.value = AutoReplyState(activation.roomId, working, running)
    }

    internal fun clear(activation: AutoReplyRequest) {
        if (request !== activation) return
        request = null
        current.value = AutoReplyState()
        activation.work?.cancel()
        activation.work = null
    }
}

internal class AutoReplyService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val manager by lazy { checkNotNull(getSystemService(NotificationManager::class.java)) }
    @Volatile private var active: AutoReplyRequest? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val sessionId = intent?.getLongExtra(EXTRA_SESSION, 0L) ?: 0L
        if (intent?.action == ACTION_STOP) {
            if (active?.id == sessionId) finish()
            else if (active == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        val activation = AutoReplySession.request?.takeIf { !DebugServices.blocked && it.id == sessionId }
        if (activation == null) {
            if (active == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        if (active === activation) return START_NOT_STICKY
        active?.work?.cancel()
        active = activation
        try {
            startForeground(NOTIFICATION_ID, notice(activation, working = false), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (_: RuntimeException) {
            activation.report(AiIssue.UNAVAILABLE)
            finish()
            return START_NOT_STICKY
        }
        if (!allowed(activation)) {
            activation.report(AiIssue.UNAVAILABLE)
            finish()
            return START_NOT_STICKY
        }
        AutoReplySession.publish(activation, working = false, running = true)
        activation.report(null)
        val work = scope.launch(start = CoroutineStart.LAZY) {
            val monitor = launch {
                while (allowed(activation)) delay(5_000L)
                if (active === activation) finish()
            }
            try {
                activation.respondWhileAllowed(
                    allowed = { allowed(activation) },
                    progress = { working -> showProgress(activation, working) },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (AutoReplySession.request === activation) activation.report(AiIssue.UNAVAILABLE)
            } finally {
                monitor.cancel()
                if (active === activation) finish()
            }
        }
        activation.work = work
        work.start()
        return START_NOT_STICKY
    }

    private fun allowed(activation: AutoReplyRequest): Boolean =
        active === activation && AutoReplySession.request === activation &&
            runCatching { activation.isAllowed() && canShowAutoReplyNotification(manager) }.getOrDefault(false)

    private fun showProgress(activation: AutoReplyRequest, working: Boolean) {
        manager.notify(NOTIFICATION_ID, notice(activation, working))
        AutoReplySession.publish(activation, working)
    }

    private fun notice(activation: AutoReplyRequest, working: Boolean): Notification {
        val stop = PendingIntent.getService(
            this, activation.id.toInt(),
            Intent(this, AutoReplyService::class.java).setAction(ACTION_STOP).putExtra(EXTRA_SESSION, activation.id),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            this, NOTIFICATION_ID, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val title = getString(R.string.auto_reply_channel)
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_rinlo_notice)
            .setContentTitle(title)
            .setContentText(getString(if (working) R.string.auto_reply_working else R.string.auto_reply_waiting))
            .setContentIntent(open)
            .setDeleteIntent(stop)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_notification_stop), getString(R.string.auto_reply_stop), stop,
            ).build())
        if (working) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) ReplyProgressApi36.apply(builder, manager)
            else builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    private fun finish() {
        val ending = active ?: return
        active = null
        AutoReplySession.clear(ending)
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (AutoReplySession.request == null) stopSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) = finish()

    override fun onTaskRemoved(rootIntent: Intent?) = finish()

    override fun onDestroy() {
        val ending = active
        active = null
        ending?.let(AutoReplySession::clear)
        scope.cancel()
        super.onDestroy()
    }
}

@RequiresApi(Build.VERSION_CODES.BAKLAVA)
private object ReplyProgressApi36 {
    fun apply(builder: Notification.Builder, manager: NotificationManager) {
        builder.setStyle(Notification.ProgressStyle().setProgressIndeterminate(true))
        if (Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1 && manager.canPostPromotedNotifications()) {
            builder.setRequestPromotedOngoing(true)
        }
    }
}

private fun Context.canShowAutoReplyNotification(manager: NotificationManager): Boolean =
    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
        manager.areNotificationsEnabled() &&
        (manager.getNotificationChannel(CHANNEL_ID)?.importance ?: NotificationManager.IMPORTANCE_NONE) >
        NotificationManager.IMPORTANCE_NONE

private const val ACTION_STOP = "io.github.kangqiovo.rinlo.action.STOP_AUTO_REPLY"
private const val EXTRA_SESSION = "session"
private const val CHANNEL_ID = "rinlo.ai.auto_reply"
private const val NOTIFICATION_ID = 751
