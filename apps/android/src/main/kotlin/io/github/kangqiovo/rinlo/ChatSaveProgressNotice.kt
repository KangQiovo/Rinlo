package io.github.kangqiovo.rinlo

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Displays an explicit attachment save while its existing account-owned coroutine is alive. */
internal class ChatSaveProgressNotice(private val context: Context) {
    suspend fun track(
        copy: suspend (onProgress: (Long, Long?) -> Unit, beforeWrite: () -> Boolean) -> Boolean,
    ): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager == null || !manager.areNotificationsEnabled() ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return copy({ _, _ -> }, { true })

        return coroutineScope {
            val save = ActiveSave()
            val transfer = async(start = CoroutineStart.LAZY) { copy(save::progress, save::beforeWrite) }
            val display = launch {
                delay(ShowAfterMillis)
                try {
                    if (transfer.isActive) show(manager, save) { transfer.cancel() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: RuntimeException) {
                    // A notification failure must leave the attachment copy running normally.
                }
            }
            try {
                transfer.await()
            } finally {
                withContext(NonCancellable) { display.cancelAndJoin() }
            }
        }
    }

    private suspend fun show(manager: NotificationManager, save: ActiveSave, cancel: () -> Unit) {
        val token = UUID.randomUUID().toString()
        val address = Uri.fromParts(CallbackScheme, token, null)
        val cancelAction = "${context.packageName}.CHAT_SAVE_CANCEL"
        val dismissAction = "${context.packageName}.CHAT_SAVE_DISMISS"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.data != address) return
                when (intent.action) {
                    cancelAction -> if (save.cancel()) cancel()
                    dismissAction -> save.dismiss()
                }
            }
        }
        val cancelIntent = callback(cancelAction, address)
        val dismissIntent = callback(dismissAction, address)
        val openApp = PendingIntent.getActivity(
            context, NotificationId,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        var registered = false
        try {
            manager.createNotificationChannel(NotificationChannel(
                Channel, context.getString(R.string.chat_transfer_channel), NotificationManager.IMPORTANCE_LOW,
            ))
            if (manager.getNotificationChannel(Channel)?.importance == NotificationManager.IMPORTANCE_NONE) return
            context.registerReceiver(receiver, IntentFilter().apply {
                addAction(cancelAction)
                addAction(dismissAction)
                addDataScheme(CallbackScheme)
            }, Context.RECEIVER_NOT_EXPORTED)
            registered = true
            save.state.collect { progress ->
                if (!progress.hidden && !progress.cancelled && (progress.started || progress.writing)) {
                    val total = progress.total
                    val checking = total != null && progress.done >= total
                    val title = when {
                        progress.writing -> R.string.chat_transfer_saving
                        checking -> R.string.chat_transfer_verifying
                        else -> R.string.chat_transfer_downloading
                    }
                    val percent = if (total != null && !checking && !progress.writing) {
                        ((progress.done.toDouble() / total) * 100).toInt().coerceIn(0, 99)
                    } else null
                    val notification = Notification.Builder(context, Channel)
                        .setContentTitle(context.getString(title))
                        .setSmallIcon(R.drawable.ic_rinlo_notice)
                        .setCategory(Notification.CATEGORY_PROGRESS)
                        .setVisibility(Notification.VISIBILITY_PRIVATE)
                        .setOngoing(true)
                        .setOnlyAlertOnce(true)
                        .setShowWhen(false)
                        .setContentIntent(openApp)
                        .setDeleteIntent(dismissIntent)
                        .setTimeoutAfter(StaleAfterMillis)
                        .setProgress(100, percent ?: 0, percent == null)
                    if (!progress.writing) notification.addAction(Notification.Action.Builder(
                        null, context.getString(R.string.chat_transfer_cancel), cancelIntent,
                    ).build())
                    manager.notify(token, NotificationId, notification.build())
                    // StateFlow coalesces intervening byte updates while this render is rate-limited.
                    delay(UpdateDelayMillis)
                }
            }
        } finally {
            if (registered) bestEffort { context.unregisterReceiver(receiver) }
            bestEffort { manager.cancel(token, NotificationId) }
            bestEffort { cancelIntent.cancel() }
            bestEffort { dismissIntent.cancel() }
        }
    }

    private fun callback(action: String, address: Uri): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(action, address).setPackage(context.packageName),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT,
    )

    private inline fun bestEffort(action: () -> Unit) {
        try {
            action()
        } catch (_: RuntimeException) {
            // Notification resources are independent from the file destination.
        }
    }

    private class ActiveSave {
        data class Progress(
            val done: Long = 0,
            val total: Long? = null,
            val started: Boolean = false,
            val writing: Boolean = false,
            val hidden: Boolean = false,
            val cancelled: Boolean = false,
        )

        val state = MutableStateFlow(Progress())

        fun progress(done: Long, total: Long?) = state.update { previous ->
            if (previous.writing || previous.cancelled || done < previous.done || done < 0) previous
            else previous.copy(
                done = done,
                total = total?.takeIf { it > 0 && it >= done },
                started = true,
            )
        }

        fun beforeWrite(): Boolean = change { current ->
            if (current.cancelled) null else current.copy(writing = true)
        }

        fun cancel(): Boolean = change { current ->
            if (current.writing || current.cancelled) null else current.copy(cancelled = true)
        }

        fun dismiss() = state.update { it.copy(hidden = true) }

        private fun change(update: (Progress) -> Progress?): Boolean {
            while (true) {
                val current = state.value
                val next = update(current) ?: return false
                if (state.compareAndSet(current, next)) return true
            }
        }
    }

    private companion object {
        const val Channel = "rinlo.file-save-progress"
        const val NotificationId = 520
        const val CallbackScheme = "rinlo-file-save"
        const val ShowAfterMillis = 900L
        const val UpdateDelayMillis = 750L
        const val StaleAfterMillis = 190_000L
    }
}
