package io.github.kangqiovo.rinlo

import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.kangqiovo.rinlo.chat.MemberFeatures
import io.github.kangqiovo.rinlo.ui.DeliveryAdvice
import io.github.kangqiovo.rinlo.ui.DeliveryCheck
import io.github.kangqiovo.rinlo.ui.DeliveryMode
import io.github.kangqiovo.rinlo.ui.DeliveryRoute
import io.github.kangqiovo.rinlo.ui.RinloNoticeKind
import io.github.kangqiovo.rinlo.ui.RinloNoticePreferences
import io.github.kangqiovo.rinlo.ui.recommendDelivery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// A failed WorkManager enqueue also ends a provider check without a confirmed FCM binding.
// Remember this when accepting direct delivery, so the choice does not invert the recommendation.
internal fun DeliveryMode?.fellBackFromProvider(route: DeliveryRoute): Boolean =
    permitsFcm && (route == DeliveryRoute.PERIODIC || route == DeliveryRoute.UNAVAILABLE)

/** Channels are created on first delivery. Only an existing, explicitly blocked channel counts. */
internal fun blockedNoticeKinds(channels: List<NotificationChannel>): Set<RinloNoticeKind> =
    RinloNoticeKind.entries.filterTo(mutableSetOf()) { kind ->
        val id = kind.systemChannelId
        channels.any { it.id == id && it.importance == NotificationManager.IMPORTANCE_NONE }
    }

internal data class DeliveryOptions(
    val advice: DeliveryAdvice,
    val canUseDirect: Boolean,
    val blocked: Set<RinloNoticeKind>,
)

internal data class DeliveryDevice(
    val capability: DeliveryCheck,
    val backgroundRestricted: Boolean,
    val batterySaver: Boolean,
    val exempt: Boolean,
    val channel: Boolean,
    val blockedChannels: Set<RinloNoticeKind> = emptySet(),
) {
    /** Keep the user's switches and receiver enrollment independent of Android's display settings. */
    fun options(
        preferences: RinloNoticePreferences, features: MemberFeatures, check: DeliveryCheck?,
        route: DeliveryRoute, registrationFailed: Boolean,
    ): DeliveryOptions {
        val selected = preferences.forMember(features).enabled
        val blocked = selected.intersect(blockedChannels)
        val direct = preferences.systemAllowed && selected.any { it.isMatrixCategory && it !in blocked }
        val advice = recommendDelivery(
            notificationsEnabled = preferences.systemAllowed && selected.isNotEmpty(),
            directAllowed = direct,
            statusChannelAllowed = channel,
            backgroundRestricted = backgroundRestricted,
            batterySaver = batterySaver,
            check = check, route = route, registrationFailed = registrationFailed,
            channelsBlocked = blocked.isNotEmpty() && blocked.size == selected.size,
        )
        return DeliveryOptions(advice, direct, blocked)
    }

    fun currentCheck(
        result: DeliveryCheck?, route: DeliveryRoute, mode: DeliveryMode?, connected: Boolean = false,
    ): DeliveryCheck? = when {
        result == DeliveryCheck.CHECKING -> result
        capability != DeliveryCheck.AVAILABLE -> capability
        !mode.permitsFcm -> DeliveryCheck.AVAILABLE
        route == DeliveryRoute.FCM -> DeliveryCheck.CONFIRMED
        // Before the three-way choice an existing direct connection had no saved mode.
        // Its manual check is a capability probe, without enrolling the device.
        mode == null && connected && result == DeliveryCheck.AVAILABLE -> result
        result == DeliveryCheck.DISABLED || result == DeliveryCheck.UNCONFIRMED -> result
        else -> null
    }

    companion object {
        fun inspect(app: Context): DeliveryDevice {
            val power = app.getSystemService(PowerManager::class.java)
            return DeliveryDevice(
                when {
                    !RinloFirebaseTransport.isConfigured(app) -> DeliveryCheck.NOT_CONFIGURED
                    !RinloFirebaseTransport.available(app) -> DeliveryCheck.NO_SERVICES
                    else -> DeliveryCheck.AVAILABLE
                },
                backgroundRestricted = app.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted != false,
                batterySaver = power?.isPowerSaveMode == true,
                exempt = power?.isIgnoringBatteryOptimizations(app.packageName) == true,
                channel = BackgroundDelivery.channelAllowed(app),
                blockedChannels = blockedNoticeKinds(
                    app.getSystemService(NotificationManager::class.java)?.notificationChannels.orEmpty(),
                ),
            )
        }
    }
}

/** Only while the settings screen is visible. No registration or network calls. */
@Composable
internal fun rememberDeliveryDevice(app: Context, revision: Int, check: DeliveryCheck?): DeliveryDevice? {
    var deviceRevision by remember { mutableIntStateOf(0) }
    DisposableEffect(app) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { deviceRevision++ }
        }
        val filter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED).apply {
            addAction(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED)
        }
        app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        onDispose { app.unregisterReceiver(receiver) }
    }
    return produceState<DeliveryDevice?>(null, revision, deviceRevision, check) {
        value = withContext(Dispatchers.IO) { DeliveryDevice.inspect(app) }
    }.value
}
