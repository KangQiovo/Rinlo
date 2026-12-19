package io.github.kangqiovo.rinlo

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

internal enum class NetworkHealth { HEALTHY, WEAK, OFFLINE }

internal object NetworkHealthMonitor {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val observers = CopyOnWriteArraySet<DefaultRoute>()
    // Health can stay HEALTHY across Wi-Fi, cellular and VPN switches. Expose only a new
    // opaque marker, never addresses, link metadata or an identifier for the network.
    private val routeRevision = MutableStateFlow(Any())
    val routeChanges = routeRevision.asStateFlow()
    // Billing and validation can change without a new route or a different health grade.
    // Keep these local refreshes separate from the reconnect signal used for recovery.
    private val capabilityRevision = MutableStateFlow(Any())
    val capabilityChanges = capabilityRevision.asStateFlow()

    /** Only observe while collected. No probes, polling, or access to network identifiers. */
    fun observe(context: Context): Flow<NetworkHealth> =
        snapshots(context, publishChanges = true).map { it.health }.distinctUntilChanged()

    /** No network IDs leave this observer. Do not restart a live sync on a signal-strength
     * change, a slow HTTP response, or an unrelated UI observer registering. */
    fun receiverRoutes(context: Context): Flow<Any?> =
        snapshots(context, publishChanges = false).map { it.route }.distinctUntilChanged()

    private data class Snapshot(val health: NetworkHealth, val route: Any?)

    private fun snapshots(context: Context, publishChanges: Boolean) = callbackFlow<Snapshot> {
        val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)
        val route = DefaultRoute(publishChanges) { trySend(it) }
        val registered = try {
            manager?.registerDefaultNetworkCallback(route, main)
            manager != null
        } catch (_: RuntimeException) {
            false
        }
        if (registered && manager != null) {
            // With no default network Android may not issue an initial callback at all.
            try {
                val current = manager.activeNetwork
                route.tracker.available(current)
                if (current != null) manager.getNetworkCapabilities(current)?.let {
                    route.tracker.capabilities(current, it.linkQuality())
                }
            } catch (_: RuntimeException) {
                // No snapshot. The callback and actual request outcomes still work.
            }
        }
        observers.add(route)
        route.run()
        awaitClose {
            observers.remove(route)
            main.removeCallbacks(route)
            if (registered) try { manager?.unregisterNetworkCallback(route) } catch (_: RuntimeException) { }
        }
    }.buffer(Channel.CONFLATED).distinctUntilChanged().flowOn(Dispatchers.Main.immediate)

    /** Start immediately before a small first-party request. Exclude sync long polls and transfers. */
    fun beginRequest() = RequestSample(observers.map { it.tracker.epoch }, SystemClock.elapsedRealtime())

    internal class RequestSample internal constructor(private val epochs: List<Any>, private val started: Long) {
        private val completed = AtomicBoolean()

        /** Call on receipt of headers, including HTTP error responses, before decoding. */
        fun response() = finish(failed = false)
        fun timeout() = finish(failed = true)
        private fun finish(failed: Boolean) {
            if (!completed.compareAndSet(false, true) || epochs.isEmpty()) return
            val finished = SystemClock.elapsedRealtime()
            main.post {
                for (route in observers) {
                    val epoch = route.tracker.epoch
                    if (epoch in epochs) {
                        route.tracker.request(epoch, started, finished, failed)
                        route.run()
                    }
                }
            }
        }
    }

    // Callbacks, request observations and one-shot deadlines share the main queue.
    private class DefaultRoute(private val publishChanges: Boolean, private val send: (Snapshot) -> Unit) :
        ConnectivityManager.NetworkCallback(), Runnable {
        val tracker = NetworkHealthTracker(receiving = !publishChanges)
        private var lastEpoch = tracker.epoch

        override fun onLinkPropertiesChanged(network: Network, linkProperties: android.net.LinkProperties) {
            if (publishChanges && this in observers) routeRevision.value = Any()
        }

        override fun onAvailable(network: Network) {
            tracker.available(network)
            run()
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            if (publishChanges && this in observers) capabilityRevision.value = Any()
            tracker.capabilities(network, capabilities.linkQuality())
            run()
        }

        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
            tracker.blocked(network, blocked)
            run()
        }

        override fun onLost(network: Network) {
            tracker.lost(network)
            run()
        }

        override fun run() {
            if (this !in observers) return
            if (lastEpoch !== tracker.epoch) {
                lastEpoch = tracker.epoch
                if (publishChanges) routeRevision.value = Any()
            }
            main.removeCallbacks(this)
            val now = SystemClock.elapsedRealtime()
            send(Snapshot(tracker.read(now), tracker.receiverRoute))
            tracker.nextChangeAt?.let { main.postDelayed(this, (it - now).coerceAtLeast(1)) }
        }
    }
}

internal enum class DefaultLink { PENDING, DISCONNECTED, UNVALIDATED, WEAK, VALIDATED }

private fun NetworkCapabilities.linkQuality(): DefaultLink = when {
    !hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
        !hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED) ||
        hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) -> DefaultLink.DISCONNECTED
    !hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> DefaultLink.UNVALIDATED
    hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> DefaultLink.VALIDATED
    weakLink(hasTransport(NetworkCapabilities.TRANSPORT_WIFI), hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
        signalStrength, linkDownstreamBandwidthKbps, linkUpstreamBandwidthKbps) -> DefaultLink.WEAK
    else -> DefaultLink.VALIDATED
}

// Zero bandwidth, unspecified signal strength and unrelated transport units are not measurements.
internal fun weakLink(wifi: Boolean, cellular: Boolean, signal: Int, downKbps: Int, upKbps: Int): Boolean =
    downKbps in 1..128 || upKbps in 1..32 || (wifi && signal in -126..-82) || (cellular && signal in -150..-118)

private const val SlowResponseMs = 3_500L
private const val EvidenceLifetimeMs = 90_000L
private const val BurstMs = 1_000L

/** Monotonic timestamps only. Call read after each input and once at the returned deadline, if any. */
internal class NetworkHealthTracker(private val receiving: Boolean = true) {
    private var route: Any? = null
    private var link = DefaultLink.PENDING
    private var blocked = false
    private var lastStart = -1L
    private var badStart = -1L
    private var badEnd = -1L
    private var weakUntil = 0L
    private var reachableUntil = 0L
    private var current = NetworkHealth.HEALTHY
    private var pending = current
    private var since = 0L

    @Volatile var epoch = Any()
        private set
    // Independent of epoch: revalidating the same Wi-Fi should not discard
    // in-flight request samples or broadcast a route change to other services.
    private var resumedListener: Any? = null
    // A missing callback provider is PENDING. Allow normal requests and retry in that
    // case. Only an explicit loss or system block suspends the background receiver.
    val receiverRoute: Any? get() = (resumedListener ?: epoch).takeUnless { blocked || link == DefaultLink.DISCONNECTED }
    var nextChangeAt: Long? = null
        private set

    private fun resetObservations() {
        epoch = Any()
        resumedListener = null
        lastStart = -1L
        badStart = -1L
        badEnd = -1L
        weakUntil = 0L
        reachableUntil = 0L
        pending = current
    }

    fun available(network: Any?) {
        if (route == network && (network != null || link == DefaultLink.DISCONNECTED)) return
        resetObservations()
        route = network
        blocked = false
        link = if (network == null) DefaultLink.DISCONNECTED else DefaultLink.PENDING
    }

    fun lost(network: Any) {
        if (route == network) available(null)
    }

    fun blocked(network: Any, value: Boolean) {
        if (route != network || blocked == value) return
        blocked = value
        resetObservations()
    }

    fun capabilities(network: Any, value: DefaultLink) {
        if (route != network || link == value) return
        if (link == DefaultLink.DISCONNECTED || value == DefaultLink.DISCONNECTED) resetObservations()
        // WEAK also has NET_CAPABILITY_VALIDATED. Wake a parked listener once
        // per failure streak, never on signal changes or a healthy long poll.
        if (receiving && !blocked && link == DefaultLink.UNVALIDATED &&
            (value == DefaultLink.VALIDATED || value == DefaultLink.WEAK)) {
            RinloDirectPush.stalledListener?.let { resumedListener = it }
        }
        link = value
    }

    fun request(ticket: Any, started: Long, finished: Long, failed: Boolean) {
        if (ticket !== epoch || blocked || link == DefaultLink.DISCONNECTED || started < lastStart || started > finished) return
        lastStart = started
        if (!failed && finished - started < SlowResponseMs) {
            badStart = -1L
            badEnd = -1L
            weakUntil = 0L
            reachableUntil = finished + EvidenceLifetimeMs
            return
        }
        if (badStart >= 0L) {
            // One parallel fan-out (or simultaneous timeout) is a single observation.
            if (started - badStart < BurstMs || finished - badEnd < BurstMs) return
            if (finished - badEnd <= EvidenceLifetimeMs) weakUntil = finished + EvidenceLifetimeMs
        }
        badStart = started
        badEnd = finished
    }

    fun read(now: Long): NetworkHealth {
        val slow = now < weakUntil
        val unverified = link == DefaultLink.UNVALIDATED
        val target = when {
            blocked || link == DefaultLink.DISCONNECTED -> NetworkHealth.OFFLINE
            slow || link == DefaultLink.WEAK || (unverified && now >= reachableUntil) -> NetworkHealth.WEAK
            else -> NetworkHealth.HEALTHY
        }
        if (target != pending) {
            pending = target
            since = now
        }
        val due = since + when (target) {
            NetworkHealth.OFFLINE -> 1_500L
            NetworkHealth.WEAK -> if (slow || current == NetworkHealth.OFFLINE) 700L else 6_000L
            NetworkHealth.HEALTHY -> 700L
        }
        if (now >= due) current = target
        nextChangeAt = listOfNotNull(
            due.takeIf { current != target },
            weakUntil.takeIf { slow },
            reachableUntil.takeIf { unverified && it > now },
        ).minOrNull()
        return current
    }
}
