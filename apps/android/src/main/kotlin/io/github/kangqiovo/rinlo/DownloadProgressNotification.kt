package io.github.kangqiovo.rinlo

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.RequiresApi

// Only for ongoing transfers explicitly started by the user. Keep channels and tap targets separate.
internal fun downloadProgressNotification(
    context: Context,
    channelId: String,
    channelName: String,
    open: PendingIntent,
    percent: Int?,
    description: String,
): Notification {
    val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
    if (manager.getNotificationChannel(channelId)?.name != channelName) {
        manager.createNotificationChannel(NotificationChannel(channelId, channelName, NotificationManager.IMPORTANCE_LOW).apply {
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        })
    }
    fun base() = Notification.Builder(context, channelId)
        .setSmallIcon(R.drawable.ic_rinlo_notice)
        .setContentTitle(channelName)
        .setContentText(description)
        .setContentIntent(open)
        .setCategory(Notification.CATEGORY_PROGRESS)
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
        try {
            return DownloadProgressApi36.build(context, manager, channelId, base(), percent)
        } catch (_: RuntimeException) {
            // Permission changes and incompatible vendor styles must not interrupt the transfer.
        } catch (_: LinkageError) {
            // Rebuild below without any newer style or promotion flags.
        }
    }
    return base().setProgress(100, percent ?: 0, percent == null).build()
}

@RequiresApi(Build.VERSION_CODES.BAKLAVA)
private object DownloadProgressApi36 {
    fun build(
        context: Context, manager: NotificationManager, channelId: String, builder: Notification.Builder, percent: Int?,
    ): Notification {
        val style = Notification.ProgressStyle()
        if (percent == null) {
            style.setProgressIndeterminate(true)
        } else {
            style.addProgressSegment(Notification.ProgressStyle.Segment(100)).setProgress(percent)
            builder.setShortCriticalText("$percent%")
        }
        builder.setStyle(style)
        if (Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
            manager.areNotificationsEnabled() &&
            (manager.getNotificationChannel(channelId)?.importance ?: 0) >= NotificationManager.IMPORTANCE_LOW &&
            manager.canPostPromotedNotifications()
        ) {
            builder.setRequestPromotedOngoing(true)
        }
        return builder.build()
    }
}
