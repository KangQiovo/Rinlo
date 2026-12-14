package io.github.kangqiovo.rinlo

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import io.github.kangqiovo.rinlo.session.reportedLoginVpn
import io.github.kangqiovo.rinlo.session.supportsRinloTraffic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive

/** A local sequence distinguishes two usable routes even when Android coalesces an intervening loss. */
internal data class PresenceRoute(
    val generation: Long = 0L, val available: Boolean = false, val vpn: Boolean = false,
    val network: PresenceNetwork? = null,
) {
    fun restoredAfter(previous: PresenceRoute?): Boolean =
        available && previous != null && (!previous.available || generation != previous.generation || vpn != previous.vpn)
}

/** Default-network callbacks are serialized. No network identifier leaves this tracker. */
internal class PresenceRouteTracker(private val emit: (PresenceRoute) -> Unit) {
    private var current: Any? = null
    private var blocked = true
    private var usable = false
    private var vpn = false
    private var transport: PresenceNetwork? = null
    private var last: PresenceRoute? = null

    fun available(network: Any) {
        if (network == current) return
        current = network
        blocked = true
        usable = false
        vpn = false
        transport = null
        publish()
    }

    fun capabilities(
        network: Any, internet: Boolean, vpn: Boolean, nonVpn: Boolean, transport: PresenceNetwork? = null,
    ) {
        if (current != network) return
        usable = internet
        this.vpn = reportedLoginVpn(vpn, nonVpn) == true
        this.transport = transport
        publish(knownUnavailable = !internet)
    }

    fun blocked(network: Any, value: Boolean) {
        if (current != network) return
        blocked = value
        publish(knownUnavailable = value)
    }

    fun lost(network: Any) {
        if (current != network) return
        current = null
        publish(knownUnavailable = true)
    }

    private fun publish(knownUnavailable: Boolean = false) {
        val connected = current != null && usable && !blocked
        // Wait for both callbacks on a new observer, but report an initially blocked network too.
        if (!connected && last == null && !knownUnavailable) return
        val previous = last ?: PresenceRoute()
        // The conflated flow can also skip a short VPN → direct → VPN handoff on the same network.
        val newRoute = connected && (!previous.available || previous.vpn != vpn)
        val generation = if (newRoute) previous.generation + 1 else previous.generation
        val next = PresenceRoute(generation, connected, connected && vpn, transport.takeIf { connected })
        if (next == last) return
        last = next
        emit(next)
    }
}

/** Observes the default network available to Rinlo, including VPN app exclusions. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun presenceRoutes(context: Context): Flow<PresenceRoute> =
    defaultPresenceRoutes(context).flatMapLatest { route ->
        if (route.available && route.network?.type == "cellular") {
            mobilePresenceNetwork(context).map { route.copy(network = it) }
        } else flowOf(route)
    }.buffer(0).distinctUntilChanged()

private fun defaultPresenceRoutes(context: Context): Flow<PresenceRoute> = callbackFlow<PresenceRoute> {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    if (manager == null) {
        trySend(PresenceRoute())
        close()
        return@callbackFlow
    }
    val tracker = PresenceRouteTracker { trySend(it) }
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = tracker.available(network)
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            tracker.capabilities(network,
                internet = capabilities.supportsRinloTraffic(),
                vpn = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
                nonVpn = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
                transport = capabilities.presenceTransport())
        }
        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) = tracker.blocked(network, blocked)
        override fun onLost(network: Network) = tracker.lost(network)
    }
    // Register first so a disconnect between a previous snapshot and registration cannot be lost.
    // Use the same queue for the initial snapshot and callbacks, including a rapid reconnect.
    val handler = Handler(Looper.getMainLooper())
    while (isActive) {
        try {
            manager.registerDefaultNetworkCallback(callback, handler)
            break
        } catch (_: RuntimeException) {
            trySend(PresenceRoute())
            // A temporary callback quota failure must not disable presence until the next resume.
            delay(15_000)
        }
    }
    if (runCatching { manager.activeNetwork }.getOrNull() == null) trySend(PresenceRoute())
    awaitClose {
        try {
            manager.unregisterNetworkCallback(callback)
        } catch (_: IllegalArgumentException) {
            // The network service has already removed this callback.
        }
    }
}.buffer(Channel.CONFLATED).flowOn(Dispatchers.Main.immediate).distinctUntilChanged()
