package io.github.kangqiovo.rinlo

import android.content.Context
import android.net.NetworkCapabilities
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import java.util.concurrent.Executor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

/** Only the system's display label and an enumerated transport may leave this adapter. */
@ConsistentCopyVisibility
internal data class PresenceNetwork private constructor(val type: String, val carrier: String?) {
    override fun toString() = "PresenceNetwork(redacted)"

    companion object {
        private fun operator(value: String?): String? = value?.trim()?.takeIf { name ->
            name.length in 1..32 && !name.equals("unknown", true) &&
                listOf("SSID", "IMEI", "IMSI", "ICCID").none { name.startsWith(it, ignoreCase = true) } &&
                name.all { it.isLetterOrDigit() || it in " .-+&()'·" } &&
                name.any { it.isLetter() } && name.count { it.isDigit() } <= 3
        }

        fun read(type: String?, carrier: String? = null): PresenceNetwork? = when (type) {
            "wifi", "ethernet" -> PresenceNetwork(type, null)
            "cellular", "2g", "3g", "4g", "5g" -> PresenceNetwork(type, operator(carrier)?.let { servingCarrier(null, it) })
            else -> null
        }

        fun mobile(generation: String, carrier: String?) = checkNotNull(read(generation, carrier))
    }
}

// The serving PLMN belongs to the active mobile data connection. It is never
// inferred from the SIM's home country, an exit IP, an ASN, or a time zone.
// The numeric code stays on this device. Avoid ambiguous codes and aliases.
internal fun servingCarrier(plmn: String?, label: String?): String? {
    val name = label?.trim()?.takeIf { it.isNotBlank() }
    val code = plmn?.takeIf { it.length in 5..6 && it.all { c -> c in '0'..'9' } }
    return when (code) {
        "46000", "46002", "46007", "46008", "46013" -> "中国移动"
        "46001", "46006", "46009" -> "中国联通"
        "46003", "46005", "46011" -> "中国电信"
        "46015", "46060" -> "中国广电"
        else -> when (name?.uppercase()) {
            "CHINA MOBILE", "CHN-CM", "CMCC", "中國移動" -> "中国移动"
            "CHINA UNICOM", "CHN-CU", "CHN-UNICOM", "中國聯通" -> "中国联通"
            "CHINA TELECOM", "CHN-CT", "中國電信" -> "中国电信"
            "CHINA BROADNET", "CHINA BROADCASTING NETWORK", "中國廣電" -> "中国广电"
            else -> name?.takeUnless { code?.startsWith("460") == true && it.all { c -> c.code < 128 } }
        }
    }
}

/** A VPN may describe no underlying transport, or several. Never guess between them. */
internal fun presenceTransport(wifi: Boolean, cellular: Boolean, ethernet: Boolean): PresenceNetwork? {
    val type = when {
        wifi && !cellular && !ethernet -> "wifi"
        cellular && !wifi && !ethernet -> "cellular"
        ethernet && !wifi && !cellular -> "ethernet"
        else -> null
    }
    return PresenceNetwork.read(type)
}

internal fun NetworkCapabilities.presenceTransport() = presenceTransport(
    hasTransport(NetworkCapabilities.TRANSPORT_WIFI), hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
    hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
)

/** Match Android's displayed generation. An NSA 5G connection can have an LTE base network. */
@Suppress("DEPRECATION")
internal fun mobileGeneration(base: Int, displayOverride: Int): String = when (base) {
    TelephonyManager.NETWORK_TYPE_NR -> "5g"
    TelephonyManager.NETWORK_TYPE_LTE -> when (displayOverride) {
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA,
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA_MMWAVE,
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED -> "5g"
        else -> "4g"
    }
    TelephonyManager.NETWORK_TYPE_UMTS, TelephonyManager.NETWORK_TYPE_HSDPA,
    TelephonyManager.NETWORK_TYPE_HSPA, TelephonyManager.NETWORK_TYPE_HSPAP,
    TelephonyManager.NETWORK_TYPE_HSUPA, TelephonyManager.NETWORK_TYPE_TD_SCDMA,
    TelephonyManager.NETWORK_TYPE_EVDO_0, TelephonyManager.NETWORK_TYPE_EVDO_A,
    TelephonyManager.NETWORK_TYPE_EVDO_B, TelephonyManager.NETWORK_TYPE_EHRPD -> "3g"
    TelephonyManager.NETWORK_TYPE_GSM, TelephonyManager.NETWORK_TYPE_GPRS,
    TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_CDMA,
    TelephonyManager.NETWORK_TYPE_1xRTT, TelephonyManager.NETWORK_TYPE_IDEN -> "2g"
    else -> "cellular"
}

/** Only while a usable cellular route is active. The OS data subscription handle is local
 * to this registration. Never query SIM records, subscriber identifiers or Wi-Fi names. */
internal fun mobilePresenceNetwork(app: Context): Flow<PresenceNetwork> = followMobileData(
    flow {
        // A VPN can remain the same Android Network across a data SIM switch.
        // Active subscription callbacks require phone state access. Recheck
        // only while the mobile route is being collected, without prompting.
        while (true) {
            emit(activeData())
            delay(10_000L)
        }
    },
) { id -> mobileDisplay(app, id) }.flowOn(Dispatchers.IO.limitedParallelism(1))

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun followMobileData(
    subscriptions: Flow<Int>,
    display: (Int) -> Flow<PresenceNetwork>,
) = subscriptions.distinctUntilChanged().flatMapLatest(display).buffer(0).distinctUntilChanged()

private fun activeData() = try {
    SubscriptionManager.getActiveDataSubscriptionId()
} catch (_: RuntimeException) {
    SubscriptionManager.INVALID_SUBSCRIPTION_ID
}

private fun mobileDisplay(app: Context, active: Int) = callbackFlow<PresenceNetwork> {
    val phone = try {
        if (!SubscriptionManager.isValidSubscriptionId(active)) null
        else app.getSystemService(TelephonyManager::class.java)?.createForSubscriptionId(active)
    } catch (_: RuntimeException) { null }
    if (phone == null) {
        trySend(PresenceNetwork.mobile("cellular", null))
        close()
        return@callbackFlow
    }
    fun publish(generation: String) {
        val code = try { phone.networkOperator } catch (_: RuntimeException) { null }
        val name = try { phone.networkOperatorName } catch (_: RuntimeException) { null }
        trySend(if (activeData() == active) PresenceNetwork.mobile(generation, servingCarrier(code, name))
            else PresenceNetwork.mobile("cellular", null))
    }
    // Avoid two writes when the system immediately delivers the initial display info.
    val fallback = launch { delay(250L); publish("cellular") }
    val listener = object : TelephonyCallback(), TelephonyCallback.DisplayInfoListener {
        override fun onDisplayInfoChanged(info: TelephonyDisplayInfo) {
            fallback.cancel()
            publish(mobileGeneration(info.networkType, info.overrideNetworkType))
        }
    }
    try {
        phone.registerTelephonyCallback(TelephonyManager.INCLUDE_LOCATION_DATA_NONE,
            Executor { action -> launch { action.run() } }, listener)
    } catch (_: RuntimeException) {
        // Permission, feature and vendor service failures all degrade without prompting.
        fallback.cancel()
        publish("cellular")
        close()
        return@callbackFlow
    }
    awaitClose {
        try { phone.unregisterTelephonyCallback(listener) } catch (_: RuntimeException) { }
    }
}.buffer(Channel.CONFLATED).flowOn(Dispatchers.IO.limitedParallelism(1))
