package io.github.kangqiovo.rinlo

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.PowerManager
import android.os.SystemClock
import android.webkit.WebView
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import io.github.kangqiovo.rinlo.session.RINLO_SERVER_URL
import io.github.kangqiovo.rinlo.ui.DeviceDiagnostics
import io.github.kangqiovo.rinlo.ui.DiagnosticAccess
import io.github.kangqiovo.rinlo.ui.DiagnosticSystem
import io.github.kangqiovo.rinlo.ui.DiagnosticTransport
import io.github.kangqiovo.rinlo.ui.DiagnosticWebView
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Shared across pages, route changes and accounts. No timers or jobs between runs. */
internal class DiagnosticBudget(
    private val perMinute: Int, private val perHour: Int, private val spacingMs: Long = 0L,
) {
    private val issued = ArrayDeque<Long>()

    @Synchronized
    fun waitMs(now: Long = SystemClock.elapsedRealtime()): Long {
        while (issued.isNotEmpty() && now - issued.first() >= 3_600_000L) issued.removeFirst()
        return maxOf(
            0L,
            if (issued.size >= perHour) issued.first() + 3_600_000L - now else 0L,
            if (issued.size >= perMinute) issued[issued.size - perMinute] + 60_000L - now else 0L,
            issued.lastOrNull()?.let { it + spacingMs - now } ?: 0L,
        )
    }

    @Synchronized
    fun take(now: Long = SystemClock.elapsedRealtime()): Boolean {
        if (waitMs(now) > 0L) return false
        issued.addLast(now)
        return true
    }
}

// Reserve a whole round so repeated navigation cannot evade the traffic budget.
private val measureBudget = DiagnosticBudget(2, 10, 10_000L)
private val routeBudget = DiagnosticBudget(3, 12, 12_000L)
// Shared across re-entry and account changes. Address reads never start a ping or open the test route.
private val addressBudget = DiagnosticBudget(6, 150, 3_000L)

@Composable
private fun rememberAvailable(active: Boolean, budget: DiagnosticBudget, busy: Boolean): Boolean {
    var ready by remember(active, busy) { mutableStateOf(active && !busy && budget.waitMs() == 0L) }
    LaunchedEffect(active, busy) {
        if (active && !busy && !ready) {
            while (true) {
                val wait = budget.waitMs()
                if (wait <= 0L) break
                delay(wait)
            }
            ready = true
        }
    }
    return ready
}

// Measure elapsed time to successful headers, including DNS/TLS on a cold connection.
// The probe neither uses account credentials nor follows a captive portal redirect.
internal object DiagnosticLatency {
    private val client by lazy {
        OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(4, TimeUnit.SECONDS).build()
    }
    private val request by lazy {
        Request.Builder().url(RINLO_SERVER_URL + "_rinlo/client/v1/diagnostics/ping")
            .header("Cache-Control", "no-cache").build()
    }

    suspend fun measure(): Long? = withContext(Dispatchers.IO) {
        val call = client.newCall(request)
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            val start = SystemClock.elapsedRealtime()
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resume(null)
                override fun onResponse(call: Call, response: Response) {
                    val elapsed = SystemClock.elapsedRealtime() - start
                    val success = response.use { it.code == 200 && it.body.contentType()?.subtype == "json" }
                    continuation.resume(elapsed.takeIf { success })
                }
            })
        }
    }

    const val ROUND_SIZE = 6
    fun done(samples: List<Long?>) = samples.size >= ROUND_SIZE ||
        (samples.size >= 2 && samples.last() == null && samples[samples.lastIndex - 1] == null)
}

internal data class DiagnosticLink(
    val transport: DiagnosticTransport,
    val access: DiagnosticAccess? = null,
    val metered: Boolean? = null,
    val path: DiagnosticPath? = null,
)

/** Opaque Android handles, in memory only. Re-registering a callback on resume is not a route change. */
internal data class DiagnosticPath(
    val network: Network,
    val transport: DiagnosticTransport,
    val vpn: Boolean,
) {
    override fun toString() = "DiagnosticPath(redacted)"
}

internal fun diagnosticLink(hasTransport: (Int) -> Boolean, hasCapability: (Int) -> Boolean) =
    DiagnosticLink(
        transport = when {
            hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> DiagnosticTransport.WIFI
            hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> DiagnosticTransport.CELLULAR
            hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> DiagnosticTransport.ETHERNET
            else -> DiagnosticTransport.OTHER
        },
        access = when {
            hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) -> DiagnosticAccess.SIGN_IN_REQUIRED
            hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> DiagnosticAccess.VALIDATED
            else -> DiagnosticAccess.UNVERIFIED
        },
        metered = !hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            !hasCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED),
    )

private fun Context.activeLink(): DiagnosticLink = try {
    val manager = getSystemService(ConnectivityManager::class.java)
    val network = manager?.activeNetwork
    val caps = manager?.getNetworkCapabilities(network)
    if (network == null || caps == null) DiagnosticLink(DiagnosticTransport.OFFLINE) else {
        val link = diagnosticLink(caps::hasTransport, caps::hasCapability)
        link.copy(path = DiagnosticPath(network, link.transport, caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)))
    }
} catch (_: RuntimeException) {
    DiagnosticLink(DiagnosticTransport.OTHER)
}

private inline fun <T> systemValue(read: () -> T): T? = try {
    read()
} catch (_: RuntimeException) {
    null
} catch (_: LinkageError) {
    null
}

/** Read the selected provider without constructing a WebView or loading a page. */
internal fun diagnosticSystem(context: Context): DiagnosticSystem {
    val provider = systemValue { WebView.getCurrentWebViewPackage() }
    val memory = systemValue {
        context.getSystemService(ActivityManager::class.java)?.let { manager ->
            ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
        }
    }
    return DiagnosticSystem(
        webView = DiagnosticWebView(
            packageName = provider?.packageName,
            version = provider?.versionName?.takeIf(String::isNotBlank)
                ?: provider?.longVersionCode?.takeIf { it > 0L }?.toString(),
            available = !provider?.packageName.isNullOrBlank() && provider.applicationInfo?.enabled != false,
        ),
        availableMemory = memory?.availMem?.takeIf { it >= 0L },
        totalMemory = memory?.totalMem?.takeIf { it > 0L },
        powerSaving = systemValue { context.getSystemService(PowerManager::class.java)?.isPowerSaveMode },
    )
}

@Composable
private fun rememberRefreshRate(active: Boolean, refresh: Int): Float? {
    val view = LocalView.current
    var rate by remember(view) { mutableStateOf<Float?>(null) }
    DisposableEffect(active, view, refresh) {
        fun update() {
            rate = systemValue { view.display?.refreshRate }?.takeIf { it.isFinite() && it > 0f }
        }
        val displays = if (active) systemValue { view.context.getSystemService(DisplayManager::class.java) } else null
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (view.display?.displayId == displayId) update()
            }
        }
        if (active) {
            update()
            systemValue { displays?.registerDisplayListener(listener, view.handler) }
        }
        onDispose { systemValue { displays?.unregisterDisplayListener(listener) } }
    }
    return rate
}

internal suspend fun <T> diagnosticRead(action: suspend () -> T): T? = try {
    withTimeoutOrNull(10_000L) { action() }
} catch (_: Exception) {
    currentCoroutineContext().ensureActive()
    null
}

/** Purely local checks keep their last reading across navigation. A hardware change while
 * a scan runs queues one fresh pass, never a second parallel scan or a network request. */
internal class DiagnosticHardware(private val app: Context, private val scope: CoroutineScope) {
    var system by mutableStateOf<DiagnosticSystem?>(null)
        private set
    var cameras by mutableStateOf(DiagnosticCameras())
        private set
    var link by mutableStateOf<DiagnosticLink?>(null)
        private set
    private var scanning: Job? = null
    private var repeatScan = false
    private var refreshing: Job? = null
    private var repeatLink = false

    fun refreshLink() {
        repeatLink = true
        if (refreshing?.isActive == true) return
        refreshing = scope.launch {
            do {
                repeatLink = false
                link = withContext(Dispatchers.IO) { app.activeLink() }
            } while (repeatLink)
        }
    }

    fun refreshHardware() {
        repeatScan = true
        if (scanning?.isActive == true) return
        scanning = scope.launch {
            do {
                repeatScan = false
                system = withContext(Dispatchers.IO) { diagnosticSystem(app) }
                cameras = withContext(Dispatchers.IO) { diagnosticCameras(app) }
            } while (repeatScan)
        }
    }
}

@Composable
internal fun rememberDeviceDiagnostics(
    model: LoginViewModel,
    namespace: String?,
    active: Boolean,
    refresh: Int,
): DeviceDiagnostics {
    val context = LocalContext.current.applicationContext
    val activity = LocalActivity.current
    val refreshRate = rememberRefreshRate(active, refresh)
    val runs = model.diagnosticRuns
    val hardware = runs.hardware
    val system = hardware.system
    val link = hardware.link
    val revision by NetworkHealthMonitor.routeChanges.collectAsState()
    val capabilities by NetworkHealthMonitor.capabilityChanges.collectAsState()
    LaunchedEffect(active, revision, capabilities, refresh) {
        if (active) hardware.refreshLink()
    }
    val scope = runs.scope
    val manual = runs.current
    val bound = runs.owns(namespace)
    val userId = namespace?.let(model::readyOwner)?.identity?.userId
    val feedback = remember(userId) { userId?.let { DiagnosticFeedback(context, it) } }
    val deadline = feedback?.deadline
    var feedbackSeconds by remember(feedback, active, deadline) {
        mutableStateOf((((feedback?.remainingMillis() ?: 0L) + 999L) / 1_000L).toInt())
    }
    LaunchedEffect(feedback, active, deadline) {
        if (active && feedback != null) {
            while (true) {
                val left = feedback.remainingMillis()
                feedbackSeconds = ((left + 999L) / 1_000L).toInt()
                if (left == 0L) break
                delay((left - 1) % 1_000L + 1L)
            }
        }
    }
    val admin = bound && runs.administrator && namespace != null
    val canMeasure = rememberAvailable(active && bound, measureBudget, manual.measuring)
    val canConnect = rememberAvailable(active, routeBudget, manual.routeBusy)
    val cameras = hardware.cameras
    var cameraGranted by remember {
        mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val grant = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        cameraGranted = it
    }
    LaunchedEffect(active, refresh) {
        if (active) cameraGranted = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }
    LaunchedEffect(active, refresh, cameraGranted) {
        if (active) hardware.refreshHardware()
    }
    val reading = manual.inspection
    val path = link?.path?.takeIf { bound && namespace != null }
    LaunchedEffect(active, manual, path, reading.enabled) {
        if (!active || !bound) return@LaunchedEffect
        reading.select(path)
        if (path != null && namespace != null && reading.enabled) {
            // Let Android settle a handover before asking the gateway which exit address it sees.
            delay(500L)
            reading.follow(path, addressBudget) {
                model.withDiagnosticSession(namespace) { it.inspectNetwork() }
            }
        }
    }
    val snapshot = reading.current(path)
    val reported = manual.reported(snapshot)
    val samples = manual.samples
    return DeviceDiagnostics(
        network = link?.transport, access = link?.access, metered = link?.metered,
        system = system, refreshRateHz = refreshRate,
        onOpenBrowser = { activity?.openDiagnosticBrowser() == true },
        ip = snapshot?.ip, region = snapshot?.region, carrier = snapshot?.carrier,
        vpn = snapshot?.vpn == true, loading = reading.loading && snapshot == null,
        signedIn = namespace != null, measuring = manual.measuring, reported = reported,
        finished = DiagnosticLatency.done(samples),
        history = samples, attempts = samples.size, successes = samples.count { it != null }, latencyMs = samples.lastOrNull(),
        front = cameras.front, rear = cameras.rear, cameraGranted = cameraGranted,
        onCameraPermission = { grant.launch(Manifest.permission.CAMERA) },
        onMeasure = if (!canMeasure || link == null || link.transport == DiagnosticTransport.OFFLINE) null else ({
            manual.measure(scope, measureBudget, inspect = if (namespace == null || path == null) null else ({
                reading.refresh(path, manual = true) {
                    model.withDiagnosticSession(namespace) { it.inspectNetwork() }
                }
            }))
        }),
        routeState = manual.routeState, routeLatencyMs = manual.routeLatencyMs,
        routeRegion = manual.routeRegion?.let { region ->
            if (region.length == 2 && region.all { it in 'A'..'Z' }) {
                java.util.Locale.Builder().setRegion(region).build()
                    .getDisplayCountry(context.resources.configuration.locales[0])
            } else region
        },
        routeCarrier = manual.routeCarrier,
        keepRoute = manual.continuous.takeIf { admin },
        onKeepRoute = if (admin && !manual.routeBusy) ({ enabled ->
            if (runs.administrator && !manual.routeBusy) manual.continuous = enabled
        }) else null,
        onConnectRoute = if (!canConnect || namespace == null || link?.transport == DiagnosticTransport.OFFLINE) null else ({
            val monitor = runs.administrator && manual.continuous
            manual.connect(scope, routeBudget,
                open = { id ->
                    val result = model.withDiagnosticSession(namespace) { it.connectDiagnosticRoute(id, monitor) }
                    ManualDiagnostics.RouteSample(result.region, result.carrier, result.active)
                },
                close = { id -> model.withDiagnosticSession(namespace) { it.disconnectDiagnosticRoute(id) } },
            )
        }),
        onDisconnectRoute = if (active && manual.routeBusy) manual::disconnect else null,
        onReport = if (namespace == null || path == null || reported || snapshot?.sampleId.isNullOrBlank() ||
            snapshot.ip.isNullOrBlank()) null
        else { correct, region, note ->
            manual.report(path, snapshot) {
                if (NetworkHealthMonitor.routeChanges.value !== revision || hardware.link?.path != path) return@report false
                model.withDiagnosticSession(namespace) { it.submitIpCorrection(snapshot, correct, region, note) }
                true
            }
        },
        feedbackWaitSeconds = feedbackSeconds,
        onFeedback = if (namespace == null || feedback == null) null else { message ->
            feedback.submit {
                check(model.readyOwner(namespace)?.identity?.userId == userId)
                model.withDiagnosticSession(namespace) { it.submitDeviceFeedback(message) }
            }
        },
    )
}
