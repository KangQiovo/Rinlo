package io.github.kangqiovo.rinlo.ui

enum class DiagnosticTransport { WIFI, CELLULAR, ETHERNET, OTHER, OFFLINE }

enum class DiagnosticAccess { VALIDATED, SIGN_IN_REQUIRED, UNVERIFIED }

enum class DiagnosticRouteState { IDLE, CONNECTING, CONNECTED, WAITING, COMPLETE, FAILED }

data class DiagnosticWebView(
    val packageName: String?,
    val version: String?,
    val available: Boolean,
)

data class DiagnosticSystem(
    val webView: DiagnosticWebView,
    val availableMemory: Long?,
    val totalMemory: Long?,
    val powerSaving: Boolean?,
)

/** Physical focal lengths and 35 mm equivalents come from camera metadata, not interpolated zoom steps. */
data class DiagnosticCamera(
    val focalLengthsMm: List<Float> = emptyList(),
    val minZoom: Float? = null,
    val maxZoom: Float? = null,
    val nativeZoom: List<Float> = emptyList(),
    val equivalentMm: List<Int> = emptyList(),
)

/** The host binds reports to the inspected IP and session. No network value is saved in UI state. */
data class DeviceDiagnostics(
    val network: DiagnosticTransport? = null,
    val ip: String? = null,
    val region: String? = null,
    val carrier: String? = null,
    val latencyMs: Long? = null,
    val successes: Int = 0,
    val attempts: Int = 0,
    val front: DiagnosticCamera? = null,
    val rear: DiagnosticCamera? = null,
    val loading: Boolean = false,
    val vpn: Boolean = false,
    val cameraGranted: Boolean = false,
    val onCameraPermission: (() -> Unit)? = null,
    val history: List<Long?> = emptyList(),
    val onReport: (suspend (correct: Boolean, region: String, message: String) -> Boolean)? = null,
    val onFeedback: (suspend (text: String) -> Boolean)? = null,
    val finished: Boolean = false,
    val limited: Boolean = false,
    val access: DiagnosticAccess? = null,
    val metered: Boolean? = null,
    val system: DiagnosticSystem? = null,
    val refreshRateHz: Float? = null,
    val onOpenBrowser: (() -> Boolean)? = null,
    val onMeasure: (() -> Unit)? = null,
    val measuring: Boolean = false,
    val reported: Boolean = false,
    val signedIn: Boolean = false,
    val routeState: DiagnosticRouteState = DiagnosticRouteState.IDLE,
    val routeRegion: String? = null,
    val routeCarrier: String? = null,
    val routeLatencyMs: Long? = null,
    val keepRoute: Boolean? = null,
    val onKeepRoute: ((Boolean) -> Unit)? = null,
    val onConnectRoute: (() -> Unit)? = null,
    val onDisconnectRoute: (() -> Unit)? = null,
    val feedbackWaitSeconds: Int = 0,
) {
    override fun toString() = "DeviceDiagnostics(redacted)"
}
