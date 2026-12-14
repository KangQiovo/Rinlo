package io.github.kangqiovo.rinlo

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

internal const val UPDATE_DOWNLOAD_NOTICE_ID = 753
private const val CHANNEL = "rinlo.updates.download"
private const val ACTION_OPEN = "io.github.kangqiovo.rinlo.OPEN_UPDATE_DOWNLOAD"

/**
 * A single user-initiated package transfer. The controller owns all bytes, checks and cancellation.
 * Neither the foreground service nor the tap intent receives a URL, file path or session credentials.
 */
internal class UpdateDownloadNotice private constructor(private val app: Context, private val total: Long) : AutoCloseable {
    private val id = UUID.randomUUID().toString()
    private val scope = MainScope()
    private val percent = MutableStateFlow<Int?>(0)
    private val service = Intent(app, UpdateDownloadService::class.java).setIdentifier(id)
    @Volatile private var closed = false
    private val manager = checkNotNull(app.getSystemService(NotificationManager::class.java))
    private val open by lazy {
        PendingIntent.getActivity(app, UPDATE_DOWNLOAD_NOTICE_ID, openIntent(), PendingIntent.FLAG_IMMUTABLE)
    }

    internal fun openIntent() = Intent(app, MainActivity::class.java).setAction(ACTION_OPEN).setIdentifier(id)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    fun progress(bytes: Long) {
        // Reserve completion for the controller's digest, package and signature checks.
        if (total > 0) percent.value = (bytes.toDouble() * 100 / total).toInt().coerceIn(0, 99)
    }

    fun verifying() { percent.value = null }

    private fun notification(value: Int?): Notification = downloadProgressNotification(
        app, CHANNEL, app.getString(R.string.update_download_channel), open, value,
        value?.let { "$it%" } ?: app.getString(R.string.update_download_verifying),
    )

    private fun begin() {
        if (closed) return
        active?.finish()
        active = this
        try {
            // The app starts this from a user action while visible. A tiny or cancelled download
            // can finish before onStartCommand runs. A startForegroundService request would still
            // require promotion in that case, even after stopService, and crash the process.
            // Start normally and promote immediately in onStartCommand only for a live transfer.
            if (app.startService(service) != null) return
        } catch (_: RuntimeException) {
            // The user may have left the app before the OS could grant foreground execution.
        }
        observe(null)
    }

    private fun observe(host: UpdateDownloadService?) {
        val initial = percent.value
        val foreground = if (host == null) false else try {
            host.startForeground(UPDATE_DOWNLOAD_NOTICE_ID, notification(initial), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            true
        } catch (_: RuntimeException) {
            host.stopSelf()
            false
        }
        // Progress survives navigation. StateFlow conflates fast writes and suppresses repeated percentages.
        scope.launch(Dispatchers.Main.immediate) {
            var posted = foreground
            var previous = initial
            percent.collect { value ->
                if (posted && previous == value) return@collect
                if (app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    return@collect
                }
                try {
                    manager.notify(UPDATE_DOWNLOAD_NOTICE_ID, notification(value))
                    posted = true
                    previous = value
                } catch (_: RuntimeException) {
                    // Notification policy changes must never affect the downloaded file.
                }
                delay(400)
            }
        }
    }

    private fun finish() {
        if (active !== this) return
        active = null
        scope.cancel()
        runCatching { app.stopService(service) }
        runCatching { manager.cancel(UPDATE_DOWNLOAD_NOTICE_ID) }
    }

    override fun close() {
        closed = true
        onMain { finish() }
    }

    companion object {
        private val main = Handler(Looper.getMainLooper())
        private fun onMain(block: () -> Unit) {
            if (Looper.myLooper() == main.looper) block() else main.post(block)
        }

        // Serialize ownership, notification updates and cleanup even when called from a download worker.
        private var active: UpdateDownloadNotice? = null

        fun start(context: Context, total: Long): UpdateDownloadNotice {
            val download = UpdateDownloadNotice(context.applicationContext, total)
            onMain { download.begin() }
            return download
        }

        fun consumeOpen(intent: Intent?): Boolean {
            val current = active ?: return false
            if (current.closed || intent?.action != ACTION_OPEN || intent.identifier != current.id) return false
            intent.action = null
            return true
        }

        internal fun attach(host: UpdateDownloadService, intent: Intent?): Boolean {
            val current = active ?: return false
            if (current.closed || intent?.identifier != current.id) return false
            current.observe(host)
            return true
        }
    }
}

/** Same-process foreground priority only while the controller is transferring or checking an APK. */
internal class UpdateDownloadService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!UpdateDownloadNotice.attach(this, intent)) stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) { stopSelf(startId) }
}
