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
import android.os.IBinder
import androidx.annotation.MainThread
import io.github.kangqiovo.rinlo.ui.HomeNotificationDestination
import io.github.kangqiovo.rinlo.ui.MomentPublishProgress
import io.github.kangqiovo.rinlo.ui.MomentPublishStage
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal const val MOMENT_PUBLICATION_NOTICE_ID = 755
private const val CHANNEL = "rinlo.moments.publication"

/** No draft, file, account or session information is sent to Android. */
internal class MomentPublicationNotice private constructor(
    private val app: Context, private val namespace: String, initial: MomentPublishProgress,
) : AutoCloseable {
    private data class Snapshot(val stage: MomentPublishStage, val item: Int, val count: Int,
        val percent: Int?, val paused: Boolean = false)

    private fun snapshot(progress: MomentPublishProgress): Snapshot = with(progress) {
        val percent = when (stage) {
            MomentPublishStage.UPLOADING -> if (size > 0) (fraction * 100).toInt() else null
            MomentPublishStage.PROCESSING -> processedPercent
            else -> null
        }
        Snapshot(stage, index, count, percent)
    }

    private val scope = MainScope()
    private val current = MutableStateFlow(snapshot(initial))
    private val manager = checkNotNull(app.getSystemService(NotificationManager::class.java))
    private val id = UUID.randomUUID().toString()
    private val intent = Intent(app, MomentPublicationService::class.java).setIdentifier(id)
    private val open = lazy {
        val target = Intent(app, MainActivity::class.java).setAction(OPEN_PUBLICATION_NOTICE).setIdentifier(id)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        PendingIntent.getActivity(app, MOMENT_PUBLICATION_NOTICE_ID, target, PendingIntent.FLAG_IMMUTABLE)
    }

    fun progress(value: MomentPublishProgress) {
        current.update { if (it.paused) it else snapshot(value) }
    }

    fun paused(value: Boolean) { current.update { it.copy(paused = value) } }

    private fun notification(step: Snapshot): Notification {
        val label = when {
            step.paused -> R.string.moment_upload_paused
            step.stage == MomentPublishStage.UPLOADING -> R.string.moment_upload_sending
            step.stage == MomentPublishStage.PROCESSING -> R.string.moment_upload_processing
            step.stage == MomentPublishStage.PUBLISHING -> R.string.moment_upload_submitting
            else -> R.string.moment_upload_preparing
        }
        val detail = buildString {
            append(app.getString(label))
            if (step.count > 1) append("  ${step.item}/${step.count}")
            step.percent?.let { append("  $it%") }
        }
        return downloadProgressNotification(app, CHANNEL, app.getString(R.string.moment_upload_channel),
            open.value, step.percent, detail)
    }

    private fun observe(service: MomentPublicationService?) {
        val first = current.value
        val promoted = service != null && runCatching {
            service.startForeground(MOMENT_PUBLICATION_NOTICE_ID, notification(first),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        }.isSuccess
        if (!promoted) service?.stopSelf()
        scope.launch(Dispatchers.Main.immediate) {
            var previous = first.takeIf { promoted }
            // Conflate fast writes. A paused transfer keeps its last reported percentage.
            current.collect { step ->
                if (step == previous) return@collect
                previous = step
                try {
                    if (app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
                        manager.areNotificationsEnabled()) {
                        manager.notify(MOMENT_PUBLICATION_NOTICE_ID, notification(step))
                    }
                } catch (_: RuntimeException) {
                    // A change of notification permissions must never fail an upload.
                }
                delay(350L)
            }
        }
    }

    @MainThread
    override fun close() {
        if (active !== this) return
        active = null
        scope.cancel()
        if (open.isInitialized()) runCatching { open.value.cancel() }
        try { app.stopService(intent) } catch (_: RuntimeException) { /* The system may have stopped the service. */ }
        try { manager.cancel(MOMENT_PUBLICATION_NOTICE_ID) } catch (_: RuntimeException) { /* Permission revoked. */ }
    }

    companion object {
        private var active: MomentPublicationNotice? = null

        @MainThread
        fun start(context: Context, namespace: String, initial: MomentPublishProgress): MomentPublicationNotice {
            require(namespace.isNotBlank())
            active?.close()
            val notice = MomentPublicationNotice(context.applicationContext, namespace, initial)
            active = notice
            // Start from the visible composer, like the updater. A queued start after an instant
            // cancellation must not impose a startForeground deadline on a finished operation.
            val started = runCatching { notice.app.startService(notice.intent) }.getOrNull()
            if (started == null) notice.observe(null)
            return notice
        }

        // A tap can be in transit when close() cancels its PendingIntent. Only the live
        // publication may resolve this opaque id to an account. Never persist that mapping.
        @MainThread
        fun destination(id: String?): NoticeDestination? {
            val current = active?.takeIf { it.id == id } ?: return null
            return NoticeDestination(HomeNotificationDestination.MOMENTS, current.namespace, null,
                publicationId = current.id)
        }

        @MainThread
        fun isCurrent(namespace: String, id: String): Boolean =
            active?.let { it.namespace == namespace && it.id == id } == true

        fun attach(service: MomentPublicationService, intent: Intent?): Boolean {
            val owner = active ?: return false
            if (intent?.identifier != owner.id) return false
            owner.observe(service)
            return true
        }
    }
}

internal class MomentPublicationService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!MomentPublicationNotice.attach(this, intent)) stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) { stopSelf(startId) }
}
