package io.github.kangqiovo.rinlo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.annotation.MainThread
import java.util.UUID

private const val CHANNEL = "rinlo.network.diagnostics"
private const val NOTICE_ID = 754
private const val START = "io.github.kangqiovo.rinlo.action.START_DIAGNOSTICS"
private const val STOP = "io.github.kangqiovo.rinlo.action.STOP_DIAGNOSTICS"

/** Explicit user actions own the work. The service only keeps their process visible. */
internal object DiagnosticKeepAlive {
    private val main = Handler(Looper.getMainLooper())
    private val tasks = mutableMapOf<Any, () -> Unit>()
    private var generation: String? = null
    private var host: DiagnosticKeepAliveService? = null

    @MainThread
    fun acquire(context: Context, onStop: () -> Unit): () -> Unit {
        check(main.looper.isCurrentThread)
        val key = Any()
        tasks[key] = onStop
        if (generation == null) start(context.applicationContext)
        // A finally block may run on a worker thread. Releasing twice is harmless,
        // and the returned function holds neither the Activity nor its callback.
        return {
            if (main.looper.isCurrentThread) release(key) else main.post { release(key) }
        }
    }

    private fun start(app: Context) {
        try {
            val manager = app.getSystemService(NotificationManager::class.java) ?: return
            if (!manager.areNotificationsEnabled()) return
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, app.getString(R.string.diagnostic_channel), NotificationManager.IMPORTANCE_LOW)
                    .apply { setShowBadge(false) },
            )
            if (manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return
            val token = UUID.randomUUID().toString()
            val request = Intent(app, DiagnosticKeepAliveService::class.java).setAction(START).setIdentifier(token)
            generation = token
            if (app.startForegroundService(request) == null) generation = null
        } catch (_: RuntimeException) {
            // Foreground execution may be restricted. Never abort a user's current check.
            generation = null
        }
    }

    private fun release(key: Any) {
        if (tasks.remove(key) != null && tasks.isEmpty()) end()
    }

    private fun end() {
        val service = host
        host = null
        generation = null
        service?.finish()
    }

    @MainThread
    fun stopAll() {
        check(main.looper.isCurrentThread)
        val pending = tasks.values.toList()
        tasks.clear()
        end()
        // A callback may release another lease or immediately start a new batch.
        for (stop in pending) {
            try { stop() } catch (_: Exception) { /* Give the other tasks their own stop request. */ }
        }
    }

    internal fun attach(service: DiagnosticKeepAliveService, token: String): Boolean {
        if (generation != token) return false
        host = service
        return true
    }

    internal fun detached(token: String) {
        if (generation == token) {
            host = null
            generation = null
        }
    }
}

internal class DiagnosticKeepAliveService : Service() {
    private var active: String? = null
    private var stopAction: PendingIntent? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val token = intent?.identifier
        if (intent?.action == STOP && token != null && token == active) {
            DiagnosticKeepAlive.stopAll()
        } else if (active == null) {
            if (intent?.action != START || token == null) {
                stopSelf(startId)
                return START_NOT_STICKY
            }
            // Even a completed check can still have a queued startForegroundService request.
            // Satisfy it first. stopSelf(startId) leaves newer starts in the queue intact.
            try {
                val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
                startForeground(NOTICE_ID, notice(token), type)
                active = token
                if (!DiagnosticKeepAlive.attach(this, token)) finish(startId)
            } catch (_: RuntimeException) {
                DiagnosticKeepAlive.detached(token)
                finish(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun notice(token: String): Notification {
        val stop = PendingIntent.getService(
            this, NOTICE_ID, Intent(this, javaClass).setAction(STOP).setIdentifier(token),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT,
        )
        stopAction = stop
        val open = PendingIntent.getActivity(
            this, NOTICE_ID, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_rinlo_notice)
            .setContentTitle(getString(R.string.diagnostic_running))
            .setContentIntent(open)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_notification_stop), getString(R.string.diagnostic_stop), stop,
            ).build())
            .build()
    }

    internal fun finish(startId: Int? = null) {
        active = null
        clearAction()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        if (startId == null) stopSelf() else stopSelf(startId)
    }

    private fun clearAction() {
        runCatching { stopAction?.cancel() }
        stopAction = null
    }

    override fun onDestroy() {
        active?.let(DiagnosticKeepAlive::detached)
        clearAction()
        super.onDestroy()
    }
}
