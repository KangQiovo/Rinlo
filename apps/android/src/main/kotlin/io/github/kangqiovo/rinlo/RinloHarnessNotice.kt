package io.github.kangqiovo.rinlo

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

internal const val HARNESS_DOWNLOAD_NOTICE_ID = 752
private const val CHANNEL = "rinlo.agent.download"

/** Only for the install the owner just requested. The worker owns posting and removal. */
internal fun harnessDownloadNotice(context: Context, bytes: Long, total: Long): Notification {
    val open = PendingIntent.getActivity(
        context, HARNESS_DOWNLOAD_NOTICE_ID,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )
    val verifying = total > 0 && bytes >= total
    val percent = if (total > 0 && !verifying) {
        (bytes.coerceAtLeast(0L).toDouble() * 100 / total).toInt().coerceAtMost(99)
    } else null
    val description = when {
        verifying -> context.getString(R.string.harness_notification_verifying)
        percent == null -> context.getString(R.string.harness_notification_preparing)
        else -> "$percent%"
    }
    return downloadProgressNotification(context, CHANNEL, context.getString(R.string.harness_notification_channel),
        open, percent, description)
}
