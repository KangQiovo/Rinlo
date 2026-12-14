package io.github.kangqiovo.rinlo

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.kangqiovo.rinlo.session.NetworkInspection
import io.github.kangqiovo.rinlo.ui.DiagnosticRouteState
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A run belongs to the signed-in session, not the screen or a transient network callback. */
internal class DiagnosticRuns(private val context: Context, val scope: CoroutineScope) {
    val hardware = DiagnosticHardware(context, scope)
    private var account: String? = null
    private fun create() = ManualDiagnostics(context).apply { active = true }
    var current by mutableStateOf(create())
        private set
    var administrator by mutableStateOf(false)
        private set

    fun owns(namespace: String?) = account == namespace

    fun bind(namespace: String?, isAdmin: Boolean) {
        if (account != namespace) {
            current.stop()
            current = create()
            account = namespace
        }
        administrator = namespace != null && isAdmin
        if (!administrator && current.continuous) {
            current.disconnect()
            current.continuous = false
        }
    }
}

/** A small authenticated address lookup, independent of the six latency probes. The screen
 * owns automatic lookups. The session owns the opt-in, last reading and freshness deadline. */
internal class DiagnosticReading<T : Any>(private val now: () -> Long = { SystemClock.elapsedRealtime() }) {
    private var path: Any? = null
    private var pending by mutableStateOf<Any?>(null)
    private var nextAt = 0L
    private var value by mutableStateOf<T?>(null)
    var enabled by mutableStateOf(false)
        private set
    val loading get() = pending != null

    fun select(current: Any?) {
        if (path == current) return
        path = current
        pending = null
        value = null
        nextAt = 0L
    }

    fun current(expected: Any?) = value.takeIf { path == expected }

    suspend fun refresh(expected: Any, manual: Boolean, lookup: suspend () -> T) {
        if (manual) enabled = true
        if (path != expected || loading || !enabled) return
        val request = Any()
        pending = request
        try {
            val result = diagnosticRead(lookup)
            currentCoroutineContext().ensureActive()
            if (pending === request) {
                value = result
                nextAt = now() + 30_000L
            }
        } finally {
            if (pending === request) pending = null
        }
    }

    /** An address can change upstream without Android changing the default network. */
    suspend fun follow(expected: Any, budget: DiagnosticBudget, lookup: suspend () -> T) {
        while (enabled && path == expected) {
            currentCoroutineContext().ensureActive()
            val time = now()
            val wait = maxOf(nextAt - time, budget.waitMs(time), if (loading) 500L else 0L)
            if (wait > 0L) delay(wait)
            else if (budget.take(time)) refresh(expected, manual = false, lookup)
        }
    }
}

internal class ManualDiagnostics(
    private val context: Context? = null,
    private val waitForRoute: suspend (Long) -> Unit = { delay(it) },
) {
    internal class RouteSample(val region: String?, val carrier: String?, val active: Boolean)
    var active = false
    var continuous by mutableStateOf(false)
    private suspend fun retainRun(): () -> Unit {
        val job = currentCoroutineContext().job
        return if (context == null) ({}) else DiagnosticKeepAlive.acquire(context) { job.cancel() }
    }
    private var measureJob by mutableStateOf<Job?>(null)
    private var routeJob by mutableStateOf<Job?>(null)
    val measuring get() = measureJob != null
    val routeBusy get() = routeJob != null
    val inspection = DiagnosticReading<NetworkInspection>()
    private var reportedIp by mutableStateOf<String?>(null)
    fun reported(snapshot: NetworkInspection?) = snapshot != null &&
        (snapshot.reported || snapshot.ip != null && snapshot.ip == reportedIp)
    private var submitting = false
    var samples by mutableStateOf(emptyList<Long?>())
        private set
    var routeState by mutableStateOf(DiagnosticRouteState.IDLE)
        private set
    var routeLatencyMs by mutableStateOf<Long?>(null)
        private set
    var routeRegion by mutableStateOf<String?>(null)
        private set
    var routeCarrier by mutableStateOf<String?>(null)
        private set

    fun measure(
        scope: CoroutineScope, budget: DiagnosticBudget, inspect: (suspend () -> Unit)?,
        ping: suspend () -> Long? = { DiagnosticLatency.measure() },
    ) {
        if (!active || measuring || submitting || !budget.take()) return
        samples = emptyList()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val release = retainRun()
            try {
                coroutineScope {
                    if (inspect != null) launch { inspect() }
                    while (!DiagnosticLatency.done(samples)) {
                        val elapsed = diagnosticRead(ping)
                        ensureActive()
                        samples = samples + elapsed
                        if (!DiagnosticLatency.done(samples)) delay(1_000L)
                    }
                }
            } finally {
                measureJob = null
                release()
            }
        }
        measureJob = job
        if (!job.start()) measureJob = null
    }

    suspend fun report(path: Any, snapshot: NetworkInspection, submit: suspend () -> Boolean): Boolean {
        if (!active || snapshot !== inspection.current(path) || submitting || reported(snapshot) || snapshot.sampleId == null) return false
        submitting = true
        return try {
            val accepted = diagnosticRead(submit) == true
            if (accepted) reportedIp = snapshot.ip
            accepted
        } finally {
            submitting = false
        }
    }

    fun connect(
        scope: CoroutineScope, budget: DiagnosticBudget,
        open: suspend (String) -> RouteSample, close: suspend (String) -> Unit,
    ) {
        if (!active || routeBusy || !budget.take()) return
        val monitor = continuous
        fun newId() = UUID.randomUUID().toString().replace("-", "")
        routeState = DiagnosticRouteState.CONNECTING
        routeLatencyMs = null
        routeRegion = null
        routeCarrier = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val finish = retainRun()
            var id = newId()
            var release = true
            try {
                while (true) {
                    if (!release) {
                        // A closed lease cannot be reused. Keep the same authenticated monitor
                        // action and cadence, but use a fresh request id for the next probe.
                        id = newId()
                        release = true
                        routeState = DiagnosticRouteState.CONNECTING
                    }
                    val started = SystemClock.elapsedRealtime()
                    val result = diagnosticRead { open(id) }
                    ensureActive()
                    if (result == null) {
                        routeState = DiagnosticRouteState.FAILED
                        return@launch
                    }
                    release = result.active
                    val elapsed = SystemClock.elapsedRealtime() - started
                    routeLatencyMs = elapsed
                    routeRegion = result.region
                    routeCarrier = result.carrier
                    routeState = when {
                        release -> DiagnosticRouteState.CONNECTED
                        monitor -> DiagnosticRouteState.WAITING
                        else -> DiagnosticRouteState.COMPLETE
                    }
                    if (!release && !monitor) break
                    // Only a user-started monitor renews. The gateway rechecks the role each time.
                    val interval = if (monitor) 40_000L else 10_000L
                    waitForRoute((interval - elapsed).coerceAtLeast(0L))
                    ensureActive()
                    if (!monitor || !active || !continuous) break
                }
            } finally {
                routeState = when (routeState) {
                    DiagnosticRouteState.CONNECTING -> DiagnosticRouteState.IDLE
                    DiagnosticRouteState.CONNECTED, DiagnosticRouteState.WAITING -> DiagnosticRouteState.COMPLETE
                    else -> routeState
                }
                routeJob = null
                // Also release if the user left before a response arrived. The gateway has
                // its own deadline if we lost connectivity or the account was signed out.
                try {
                    if (release) withContext(NonCancellable) {
                        withTimeoutOrNull(3_000L) { diagnosticRead { close(id) } }
                    }
                } finally {
                    finish()
                }
            }
        }
        routeJob = job
        if (!job.start()) {
            routeJob = null
            routeState = DiagnosticRouteState.IDLE
        }
    }

    fun disconnect() {
        routeJob?.cancel()
    }

    fun stop() {
        active = false
        inspection.select(null)
        measureJob?.cancel()
        disconnect()
    }
}
