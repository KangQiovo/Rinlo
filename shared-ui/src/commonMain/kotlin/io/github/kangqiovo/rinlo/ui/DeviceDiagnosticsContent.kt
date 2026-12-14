package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.admin.formatAdminBytes
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlin.math.round
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

private const val PROBES_PER_ROUND = 6

@Composable
internal fun ServerDiagnostics(data: DeviceDiagnostics) {
    val samples = data.history.takeLast(PROBES_PER_ROUND)
    val offline = data.network == DiagnosticTransport.OFFLINE
    var selected by remember(samples.isEmpty()) { mutableStateOf<Int?>(null) }
    LaunchedEffect(selected) {
        if (selected != null) {
            delay(4_000)
            selected = null
        }
    }
    val index = selected?.takeIf { it in samples.indices }
    val title = if (index == null) stringResource(Res.string.diag_latency) else stringResource(Res.string.diag_sample, index + 1)
    val value = if (index == null) data.latencyMs else samples[index]
    val latency = value?.takeIf { it >= 0 }?.let { "$it ms" }
        ?: if (index != null || data.attempts > 0) stringResource(Res.string.diag_failed) else "—"
    val valid = data.attempts > 0 && data.successes in 0..data.attempts
    val rate = if (valid) {
        val tenths = (1000L * data.successes + data.attempts / 2) / data.attempts
        if (tenths % 10L == 0L) "${tenths / 10}%" else "${tenths / 10}.${tenths % 10}%"
    } else "—"
    SettingsGroup(stringResource(Res.string.diag_server)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (maxWidth < 244.dp * LocalDensity.current.fontScale) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        DiagnosticMetric(title, latency)
                        DiagnosticMetric(stringResource(Res.string.diag_rate), rate)
                    }
                } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    DiagnosticMetric(title, latency, Modifier.weight(1f))
                    DiagnosticMetric(stringResource(Res.string.diag_rate), rate, Modifier.weight(1f))
                }
            }
            LatencyHistory(samples, index) { selected = it }
            RinloDialogAction(
                label = stringResource(if (data.measuring) Res.string.diag_measuring else Res.string.diag_measure),
                onClick = { selected = null; data.onMeasure?.invoke() },
                enabled = !offline && !data.measuring && data.onMeasure != null,
                primary = true, modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun DiagnosticMetric(title: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        AppText(title, style = RinloType.detail, color = LocalRinloColors.current.muted)
        AppText(value, style = RinloType.title)
    }
}

/** Empty slots are unmeasured. Failed probes are short red markers, never zero-latency samples. */
@Composable
private fun LatencyHistory(samples: List<Long?>, selection: Int?, onSelect: (Int) -> Unit) {
    val colors = LocalRinloColors.current
    val maximum = maxOf(100L, samples.filterNotNull().maxOrNull() ?: 0L)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        repeat(PROBES_PER_ROUND) { index ->
            val value = samples.getOrNull(index)?.takeIf { it >= 0 }
            val color = when {
                index >= samples.size -> colors.muted.copy(alpha = .18f)
                value == null -> colors.error
                else -> colors.primary
            }
            val target = when {
                index >= samples.size -> .045f
                value == null -> .11f
                else -> .16f + .84f * (value.toFloat() / maximum)
            }
            val height by animateFloatAsState(target, tween(230))
            val action = if (index in samples.indices) {
                val label = stringResource(Res.string.diag_sample, index + 1)
                val reading = value?.let { "$it ms" } ?: stringResource(Res.string.diag_failed)
                Modifier.combinedClickable(
                    role = Role.Button, onLongClickLabel = label, onLongClick = { onSelect(index) },
                    onClick = { onSelect(index) },
                ).semantics {
                    contentDescription = label
                    stateDescription = reading
                }
            } else Modifier
            Box(Modifier.weight(1f).height(54.dp).then(action).drawBehind {
                val h = size.height * height
                val width = minOf(size.width * .7f, 32.dp.toPx())
                val fill = if (selection != null && index != selection && index in samples.indices) color.copy(alpha = .35f) else color
                drawRoundRect(fill, Offset((size.width - width) / 2, size.height - h), Size(width, h), CornerRadius(4.dp.toPx()))
            })
        }
    }
}

@Composable
internal fun NetworkDiagnostics(data: DeviceDiagnostics, onReport: () -> Unit) {
    val ip = data.ip?.takeIf { data.signedIn && it.isNotBlank() && data.network != DiagnosticTransport.OFFLINE }
    var reveal by remember(ip) { mutableStateOf(false) }
    val unknown = stringResource(if (data.loading) Res.string.diagnostics_checking else Res.string.diag_unknown)
    val network = stringResource(when (data.network) {
        DiagnosticTransport.WIFI -> Res.string.diag_wifi
        DiagnosticTransport.CELLULAR -> Res.string.diag_cellular
        DiagnosticTransport.ETHERNET -> Res.string.diag_wired
        DiagnosticTransport.OTHER -> Res.string.diag_other
        DiagnosticTransport.OFFLINE -> Res.string.diag_offline
        null -> Res.string.diag_unknown
    })
    val verification = when (data.access) {
        DiagnosticAccess.SIGN_IN_REQUIRED -> stringResource(Res.string.diag_portal)
        DiagnosticAccess.VALIDATED -> stringResource(Res.string.diag_validated)
        DiagnosticAccess.UNVERIFIED -> stringResource(Res.string.diag_unverified)
        null -> null
    }
    val billing = data.metered?.let { stringResource(if (it) Res.string.diag_metered else Res.string.diag_unmetered) }
    SettingsGroup(stringResource(Res.string.diag_network)) {
        SettingsRow(stringResource(Res.string.diag_transport), SettingsIcon.SERVICES,
            summary = listOfNotNull(verification, billing).joinToString(" | "),
            trailing = { VpnLabeledLine(data.vpn) { AppText(network, it, style = RinloType.detail) } })
        if (!data.signedIn) return@SettingsGroup
        SettingsRow(
            title = stringResource(Res.string.diag_ip),
            summary = when {
                ip == null -> unknown
                ':' in ip -> "••••:••••:••••:••••"
                else -> "•••.•••.•••.•••"
            },
            value = if (ip != null) stringResource(Res.string.diag_show) else null,
            onClick = if (ip != null) ({ reveal = true }) else null,
        )
        SettingsRow(stringResource(Res.string.diag_region), summary = data.region?.takeIf(String::isNotBlank) ?: unknown)
        SettingsRow(stringResource(Res.string.diag_carrier), summary = data.carrier?.takeIf(String::isNotBlank) ?: unknown)
        if (ip != null && (data.onReport != null || data.reported)) {
            SettingsRow(
                stringResource(Res.string.diag_check), SettingsIcon.SEARCH,
                value = if (data.reported) stringResource(Res.string.diag_reported) else null,
                enabled = !data.reported && !data.loading,
                onClick = if (data.reported || data.loading) null else onReport,
            )
        }
    }
    if (reveal && ip != null) {
        val close = { reveal = false }
        RinloDialog(true, close, secure = true, title = stringResource(Res.string.diag_ip),
            scrollContent = true, translucentGlass = true) {
            VpnLabeledLine(data.vpn) { AppText(ip, it, style = RinloType.section) }
            RinloDialogAction(stringResource(Res.string.diag_hide), close, primary = true, modifier = Modifier.fillMaxWidth())
        }
    }
}

// The accelerated route never has an IP field. Reject provider labels that embed an address too.
private val addressInRoute = Regex("""(?:[0-9]{1,3}\.){3}[0-9]{1,3}|[0-9a-fA-F]{0,4}:[0-9a-fA-F]{0,4}:""")

private fun String?.routeLabel() = this?.trim()?.takeIf {
    it.isNotBlank() && !addressInRoute.containsMatchIn(it) && "://" !in it
}

@Composable
internal fun RouteDiagnostics(data: DeviceDiagnostics) {
    val connecting = data.routeState == DiagnosticRouteState.CONNECTING
    val sampled = when (data.routeState) {
        DiagnosticRouteState.CONNECTED, DiagnosticRouteState.WAITING, DiagnosticRouteState.COMPLETE -> true
        else -> false
    }
    val disconnect = data.onDisconnectRoute
    val action = disconnect ?: data.onConnectRoute
    val state = when (data.routeState) {
        DiagnosticRouteState.IDLE -> Res.string.diag_route_idle
        DiagnosticRouteState.CONNECTING -> Res.string.diag_route_connecting
        DiagnosticRouteState.CONNECTED -> if (disconnect != null) Res.string.diag_route_connected else Res.string.diag_route_complete
        DiagnosticRouteState.WAITING -> Res.string.diag_route_waiting
        DiagnosticRouteState.COMPLETE -> Res.string.diag_route_complete
        DiagnosticRouteState.FAILED -> Res.string.diag_failed
    }
    val missing = if (connecting) stringResource(Res.string.diagnostics_checking) else "—"
    SettingsGroup(stringResource(Res.string.diag_route)) {
        data.keepRoute?.let { keep ->
            AppSwitchItem(
                stringResource(Res.string.diag_route_keep),
                stringResource(Res.string.diag_route_foreground),
                checked = keep, enabled = data.onKeepRoute != null,
            ) { enabled -> data.onKeepRoute?.invoke(enabled) }
        }
        SettingsRow(stringResource(state), SettingsIcon.SERVICES,
            value = if (sampled) data.routeLatencyMs?.takeIf { it >= 0 }?.let { "$it ms" } else null)
        SettingsRow(stringResource(Res.string.diag_route_region),
            summary = if (sampled) data.routeRegion.routeLabel() ?: missing else missing)
        SettingsRow(stringResource(Res.string.diag_carrier),
            summary = if (sampled) data.routeCarrier.routeLabel() ?: missing else missing)
        RinloDialogAction(
            label = stringResource(if (disconnect != null) Res.string.diag_route_disconnect else Res.string.diag_route_connect),
            onClick = { action?.invoke() },
            enabled = disconnect != null || (!connecting && data.network != DiagnosticTransport.OFFLINE && action != null),
            primary = disconnect == null, modifier = Modifier.fillMaxWidth().padding(16.dp),
        )
    }
}

@Composable
internal fun BrowserDiagnostics(data: DeviceDiagnostics) {
    val provider = data.system?.webView
    val open = data.onOpenBrowser
    var failed by remember { mutableStateOf(false) }
    val title = stringResource(Res.string.diag_browser)
    val unknown = stringResource(Res.string.diag_unknown)
    SettingsGroup(title) {
        SettingsRow("WebView", value = stringResource(when (provider?.available) {
            true -> Res.string.diag_available
            false -> Res.string.diag_unavailable
            null -> Res.string.diagnostics_checking
        }))
        if (provider?.packageName != null) {
            SettingsRow(stringResource(Res.string.diag_package), summary = provider.packageName)
            SettingsRow(stringResource(Res.string.diag_version), summary = provider.version ?: unknown)
        }
        if (open != null) {
            SettingsRow(stringResource(Res.string.diag_open_browser), SettingsIcon.NAVIGATION,
                enabled = provider != null, onClick = { failed = provider?.available != true || !open() })
        }
    }
    if (failed) {
        val close = { failed = false }
        RinloDialog(true, close, title = title, scrollContent = true, translucentGlass = true) {
            AppText(stringResource(Res.string.diag_browser_error), style = RinloType.body)
            RinloDialogAction(stringResource(Res.string.cs_ok), close, primary = true, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun SystemDiagnostics(data: DeviceDiagnostics) {
    val system = data.system
    val unknown = stringResource(if (system == null) Res.string.diagnostics_checking else Res.string.diag_unknown)
    val memory = if (system?.availableMemory != null && system.totalMemory != null) {
        stringResource(Res.string.diag_ram_usage, formatAdminBytes(system.availableMemory), formatAdminBytes(system.totalMemory))
    } else unknown
    SettingsGroup(stringResource(Res.string.diag_system)) {
        SettingsRow(stringResource(Res.string.diag_refresh_rate),
            value = data.refreshRateHz?.let { "${(round(it * 100f) / 100f).measured()} Hz" } ?: unknown)
        SettingsRow(stringResource(Res.string.diag_ram), summary = memory)
        SettingsRow(stringResource(Res.string.diag_power_saving), value = system?.powerSaving?.let {
            stringResource(if (it) Res.string.diag_power_on else Res.string.diag_power_off)
        } ?: unknown)
    }
}

@Composable
internal fun CameraDiagnostics(data: DeviceDiagnostics) {
    SettingsGroup(stringResource(Res.string.diag_camera)) {
        if (!data.cameraGranted && data.onCameraPermission != null) {
            SettingsRow(stringResource(Res.string.diag_allow_camera), SettingsIcon.PERMISSIONS,
                summary = stringResource(Res.string.diag_camera_reason), onClick = data.onCameraPermission)
        }
        if (data.cameraGranted || data.rear != null || data.front != null || data.onCameraPermission == null) {
            CameraDetails(stringResource(Res.string.diag_rear), data.rear)
            CameraDetails(stringResource(Res.string.diag_front), data.front)
        }
    }
}

private fun Float.measured() = toString().removeSuffix(".0")

@Composable
private fun CameraDetails(title: String, camera: DiagnosticCamera?) {
    if (camera == null) {
        SettingsRow(title, summary = stringResource(Res.string.diag_camera_unknown))
        return
    }
    val absent = stringResource(Res.string.diag_unknown)
    fun values(samples: List<Float>, unit: String) = samples.filter { it.isFinite() && it > 0 }
        .distinct().sorted().joinToString("  |  ") { it.measured() + unit }.ifEmpty { absent }
    val low = camera.minZoom
    val high = camera.maxZoom
    val range = if (low != null && high != null && low.isFinite() && high.isFinite() && high >= low && low > 0) {
        if (low == high) "${low.measured()}×" else "${low.measured()}× – ${high.measured()}×"
    } else absent
    val equivalent = camera.equivalentMm.filter { it > 0 }.distinct().sorted().joinToString("  |  ") { "$it mm" }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        AppText(title, style = RinloType.section)
        CameraMeasure(stringResource(Res.string.diag_focal), values(camera.focalLengthsMm, " mm"))
        if (equivalent.isNotEmpty()) CameraMeasure(stringResource(Res.string.diag_equivalent), equivalent)
        if (camera.nativeZoom.isNotEmpty()) CameraMeasure(stringResource(Res.string.diag_native), values(camera.nativeZoom, "×"))
        CameraMeasure(stringResource(Res.string.diag_zoom), range)
    }
}

@Composable
private fun CameraMeasure(label: String, value: String) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        AppText(label, style = RinloType.caption, color = LocalRinloColors.current.muted)
        AppText(value, style = RinloType.body)
    }
}
