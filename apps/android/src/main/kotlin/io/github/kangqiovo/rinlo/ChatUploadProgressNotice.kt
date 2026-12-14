package io.github.kangqiovo.rinlo

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import io.github.kangqiovo.rinlo.chat.DirectChatUiState
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.session.ChatUploadProgress
import io.github.kangqiovo.rinlo.ui.RinloNoticeKind
import io.github.kangqiovo.rinlo.ui.RinloNoticePreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/** One anonymous notice for the active account. Cancellation and retry stay on the confirmed message in chat. */
internal class ChatUploadProgressNotice(private val context: Context) {
    suspend fun track(
        uploads: Flow<List<ChatUploadProgress>>,
        chat: StateFlow<DirectChatUiState>,
        preferences: StateFlow<RinloNoticePreferences>,
    ) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        clear(manager)
        preferences.map { it.systemAllowed && RinloNoticeKind.CHAT in it.enabled }.distinctUntilChanged().collectLatest { allowed ->
            if (!allowed) return@collectLatest
            val visibleRooms = chat.map { it.rooms }.distinctUntilChanged().map { rooms ->
                rooms.filter { it.membership == DirectMembership.JOINED && !it.muted }.mapTo(mutableSetOf()) { it.id }
            }.distinctUntilChanged()
            try {
                display(manager, combine(uploads, visibleRooms) { items, rooms -> uploadSummary(items, rooms) })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Observation and notification failures have no effect on the SDK outbox.
            } catch (_: LinkageError) {
                // Keep the in-chat fallback on incompatible system notification implementations.
            } finally {
                clear(manager)
            }
        }
    }

    private suspend fun display(manager: NotificationManager, summaries: Flow<UploadSummary?>) = coroutineScope {
        val latest = MutableStateFlow<UploadSummary?>(null)
        val display = launch {
            latest.map { it != null }.distinctUntilChanged().collectLatest { active ->
                if (!active) return@collectLatest
                // Wait once for the batch, not after every byte update on a fast connection.
                delay(900)
                if (latest.value == null || !permitted(manager)) return@collectLatest
                manager.createNotificationChannel(NotificationChannel(
                    Channel, context.getString(R.string.chat_upload_channel), NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                })
                val openApp = PendingIntent.getActivity(
                    context, Id, Intent(context, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                try {
                    var published = false
                    // A user-dismissed transfer stays dismissed until the next batch.
                    latest.filterNotNull().takeWhile {
                        permitted(manager) && (!published || manager.activeNotifications.any { it.id == Id && it.tag == null })
                    }.collect { progress ->
                        val title = if (progress.confirming) R.string.chat_upload_confirming else R.string.chat_upload_sending
                        val notice = Notification.Builder(context, Channel)
                            .setSmallIcon(R.drawable.ic_rinlo_notice)
                            .setCategory(Notification.CATEGORY_PROGRESS)
                            .setContentTitle(context.getString(title))
                            .setVisibility(Notification.VISIBILITY_PRIVATE)
                            .setOngoing(true)
                            .setOnlyAlertOnce(true)
                            .setShowWhen(false)
                            .setContentIntent(openApp)
                            .setTimeoutAfter(190_000)
                            .setProgress(100, progress.percent ?: 0, progress.percent == null)
                            .build()
                        manager.notify(Id, notice)
                        published = true
                        delay(750)
                    }
                } finally {
                    clear(manager)
                }
            }
        }
        try {
            summaries.collect { latest.value = it }
        } finally {
            display.cancel()
        }
    }

    private fun permitted(manager: NotificationManager) =
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
            manager.areNotificationsEnabled() &&
            manager.getNotificationChannel("rinlo.chat")?.importance != NotificationManager.IMPORTANCE_NONE &&
            manager.getNotificationChannel(Channel)?.importance != NotificationManager.IMPORTANCE_NONE

    private fun clear(manager: NotificationManager) {
        try {
            manager.cancel(Id)
        } catch (_: RuntimeException) {
            // Revoking notification privileges must not interrupt an upload.
        }
    }

    private companion object {
        const val Id = 521
        const val Channel = "rinlo.file-upload-progress"
    }
}

internal data class UploadSummary(val percent: Int?, val confirming: Boolean)

/** Excludes drafts, preparation and queued work without actual HTTP bytes. Never reports delivery. */
internal fun uploadSummary(uploads: List<ChatUploadProgress>, visibleRooms: Set<String>): UploadSummary? {
    var transferred = 0.0
    var total = 0.0
    var known = true
    var confirming = true
    for (entry in uploads) {
        val done = entry.transferred
        if (entry.roomId !in visibleRooms || done <= 0L) continue
        transferred += done.toDouble()
        val size = entry.total
        if (size == null || size < done) {
            known = false
            confirming = false
        } else {
            total += size.toDouble()
            if (size != done) confirming = false
        }
    }
    if (transferred == 0.0) return null
    val percent = if (known && !confirming) ((transferred / total) * 100).toInt().coerceIn(0, 99) else null
    return UploadSummary(percent, confirming)
}
