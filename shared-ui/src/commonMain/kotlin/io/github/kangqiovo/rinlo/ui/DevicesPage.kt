package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.password as passwordSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.session.SessionDevice
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

enum class DeviceRevokeIssue { CredentialsRejected, RateLimited, Timeout, Unavailable }

data class DeviceManagementState(
    val entries: List<SessionDevice>? = null,
    val loading: Boolean = false,
    val loadFailed: Boolean = false,
    val revokingId: String? = null,
    val revokeIssue: DeviceRevokeIssue? = null,
    val refreshing: Boolean = false,
    val ownerNamespace: String? = null,
    /** A verified binding can approve requests. First sign-in alone only grants default trust. */
    val trustedDeviceId: String? = null,
    val defaultTrustedDeviceId: String? = null,
    val loadTimedOut: Boolean = false,
)

@Composable
internal fun DevicesPage(
    state: DeviceManagementState,
    password: String,
    onPasswordChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onRevoke: (String, CharArray) -> Unit,
    onDismissRevokeIssue: () -> Unit,
    currentDeviceSecurity: (@Composable () -> Unit)? = null,
    topPadding: Dp,
) {
    var selectedId by remember(state.ownerNamespace) { mutableStateOf<String?>(null) }
    val colors = LocalRinloColors.current
    val (browsers, devices) = remember(state.entries) {
        state.entries.orEmpty().partition { it.webSession ?: SignInClient(it.userAgent, it.client).adminWeb }
    }
    val showTabs = browsers.isNotEmpty()
    var webSelected by remember(state.ownerNamespace, showTabs) { mutableStateOf(showTabs && devices.isEmpty()) }
    val activeEntries = if (webSelected) browsers else devices
    val selected = activeEntries.firstOrNull { it.id == selectedId && !it.current }
    LaunchedEffect(selectedId, selected) {
        if (selected == null) selectedId = null
    }
    if (state.loadFailed && !state.loading && selected == null) {
        OperationIssueDialog(
            stringResource(if (state.loadTimedOut) Res.string.devices_request_timeout else Res.string.devices_load_failed),
            retry = onRefresh.takeIf { state.revokingId == null },
        )
    }
    AppPullToRefresh(
        isRefreshing = state.refreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
        topContentPadding = topPadding,
        canRefresh = !state.loading && state.revokingId == null && selected == null,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, top = topPadding + 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (showTabs) item {
                AiSegmentedTabs(
                    listOf(stringResource(Res.string.devices_tab_native), stringResource(Res.string.devices_tab_web)),
                    webSelected,
                ) { webSelected = it }
            }
            if (!webSelected) item {
                AppText(stringResource(Res.string.devices_limit), color = colors.muted, style = RinloType.detail)
            }
            if (!webSelected && currentDeviceSecurity != null) item { currentDeviceSecurity() }
            // Keep keyed device rows at their current positions during a background recheck.
            if (state.loading && !state.refreshing && state.entries == null) item {
                AppProgress(Modifier.fillMaxWidth())
                AppText(
                    stringResource(Res.string.devices_loading),
                    modifier = Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    style = RinloType.detail,
                )
            }
            if (state.loadFailed && state.entries == null) item {
                AppButton(stringResource(Res.string.host_retry), onRefresh, modifier = Modifier.padding(top = 8.dp),
                    enabled = !state.loading && state.revokingId == null, primary = false, compact = true)
            }
            if (state.entries != null && activeEntries.isEmpty()) item {
                AppText(stringResource(Res.string.devices_empty), color = colors.muted)
            }
            items(activeEntries, key = SessionDevice::id) { device ->
                DeviceCard(
                    device = device,
                    trusted = !webSelected && device.id == state.trustedDeviceId,
                    defaultTrusted = !webSelected && state.trustedDeviceId == null && device.firstRecordedDevice &&
                        device.id == state.defaultTrustedDeviceId,
                    canRevoke = !state.loading && state.revokingId == null,
                    onRevoke = {
                        onDismissRevokeIssue()
                        selectedId = device.id
                    },
                )
            }
        }
    }
    if (selected != null) {
        DeviceSignOutDialog(
            device = selected,
            password = password,
            busy = state.revokingId == selected.id,
            issue = state.revokeIssue,
            onPasswordChange = onPasswordChange,
            onConfirm = { secret -> onRevoke(selected.id, secret) },
            onDismiss = {
                selectedId = null
                onDismissRevokeIssue()
            },
        )
    }
}

@Composable
private fun DeviceCard(
    device: SessionDevice,
    trusted: Boolean,
    defaultTrusted: Boolean,
    canRevoke: Boolean,
    onRevoke: () -> Unit,
) {
    val colors = LocalRinloColors.current
    val unknown = stringResource(Res.string.devices_unknown)
    val origin = remember(device.userAgent, device.client) { SignInClient(device.userAgent, device.client) }
    val client = when {
        device.webSession ?: origin.adminWeb -> stringResource(Res.string.devices_admin_web)
        origin.androidApp || device.clientVersion != null ->
            androidClientName(device.clientChannel, device.clientVersion)
        else -> device.client?.takeIf(String::isNotBlank)
    }
    val modelName = origin.modelName(device.modelName)
    AppCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppText(
                    modelName ?: origin.browser ?:
                        device.name?.takeUnless { it.isBlank() || (it == "Rinlo Android" && device.clientVersion != null) }
                        ?: client ?: stringResource(Res.string.devices_unnamed),
                    modifier = Modifier.weight(1f, fill = false).semantics { heading() },
                    style = RinloType.section,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (trusted || defaultTrusted) {
                    AppSurface(
                        modifier = Modifier.widthIn(max = 122.dp),
                        shape = RoundedCornerShape(8.dp),
                        color = if (trusted) colors.primaryContainer else colors.background,
                    ) {
                        AppText(
                            stringResource(if (trusted) Res.string.devices_trusted_badge else Res.string.devices_default_trust),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            color = if (trusted) colors.onPrimaryContainer else colors.content,
                            style = RinloType.caption,
                        )
                    }
                }
            }
            if (device.current) {
                AppText(stringResource(Res.string.devices_current), color = colors.primary, style = RinloType.detail)
            }
            if (device.firstRecordedDevice && !(device.webSession ?: origin.adminWeb)) {
                AppText(
                    stringResource(if (defaultTrusted) Res.string.devices_default_trust_hint else Res.string.devices_first_recorded),
                    color = colors.muted,
                    style = RinloType.detail,
                )
            }
            DeviceDetail(stringResource(Res.string.devices_client), client ?: unknown)
            origin.browser?.let { DeviceDetail(stringResource(Res.string.devices_browser), it) }
            origin.platform?.let { DeviceDetail(stringResource(Res.string.devices_platform), it) }
            DeviceDetail(stringResource(Res.string.devices_user_agent), device.userAgent ?: unknown)
            DeviceDetail(
                stringResource(Res.string.devices_login_time),
                device.loggedInAt?.let { formatTimeWithSeconds(it) } ?: stringResource(Res.string.devices_login_unknown),
            )
            val address = device.loginIp?.takeIf(String::isNotBlank)
            val showVpnBadge = address != null && (device.loginSuspectedVpn || device.loginVpn == true)
            // The device can report a direct route even when the exit IP suggests a VPN.
            // Avoid contradictory claims. Keep the device-only report when no IP was recorded.
            device.loginVpn?.takeUnless { showVpnBadge }?.let {
                DeviceDetail(stringResource(Res.string.devices_login_network), stringResource(loginVpnLabel(it)))
            }
            if (address != null) {
                DeviceDetail(stringResource(Res.string.devices_login_ip), address, vpn = showVpnBadge)
                val network = remember(device.loginRegion, device.loginIsp) { SignInNetwork(device.loginRegion, device.loginIsp) }
                network.location?.let { location ->
                    DeviceDetail(stringResource(Res.string.devices_login_region), location)
                }
                network.organization?.let { organization ->
                    DeviceDetail(stringResource(Res.string.devices_login_isp), organization)
                }
            }
            DeviceDetail(
                stringResource(Res.string.devices_last_active),
                device.lastActiveAt?.let { formatTimeWithSeconds(it) } ?: unknown,
            )
            if (!device.current) {
                AppButton(
                    label = stringResource(Res.string.devices_sign_out),
                    onClick = onRevoke,
                    enabled = canRevoke,
                    primary = false,
                    compact = true,
                )
            }
        }
    }
}

internal fun loginVpnLabel(vpn: Boolean) =
    if (vpn) Res.string.devices_login_network_vpn else Res.string.devices_login_network_direct

@Composable
private fun DeviceDetail(label: String, value: String, vpn: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        AppText(label, color = LocalRinloColors.current.muted, style = RinloType.caption)
        VpnLabeledLine(vpn) { AppText(value, modifier = it, style = RinloType.detail) }
    }
}

@Composable
private fun DeviceSignOutDialog(
    device: SessionDevice,
    password: String,
    busy: Boolean,
    issue: DeviceRevokeIssue?,
    onPasswordChange: (String) -> Unit,
    onConfirm: (CharArray) -> Unit,
    onDismiss: () -> Unit,
) {
    val confirm = {
        if (!busy && password.isNotEmpty()) {
            val secret = password.toCharArray()
            onPasswordChange("")
            onConfirm(secret)
        }
    }
    DisposableEffect(Unit) {
        onDispose { onPasswordChange("") }
    }
    val origin = remember(device.userAgent, device.client) { SignInClient(device.userAgent, device.client) }
    val model = origin.modelName(device.modelName)
    val target = if (device.webSession ?: origin.adminWeb) {
        val name = model ?: device.name?.takeIf(String::isNotBlank) ?: stringResource(Res.string.devices_admin_web)
        listOfNotNull(name, origin.browser, origin.platform).joinToString(" | ")
    } else model ?: device.name ?: device.client ?: stringResource(Res.string.devices_unnamed)
    SecureDeviceDialog(onDismiss = { if (!busy) onDismiss() }) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AppText(stringResource(Res.string.devices_sign_out_title), style = RinloType.title)
            AppText(
                stringResource(Res.string.devices_password_prompt, target),
                style = RinloType.detail,
            )
            AppField(
                value = password,
                onValueChange = onPasswordChange,
                label = stringResource(Res.string.auth_password),
                modifier = Modifier.fillMaxWidth(),
                fieldModifier = Modifier.semantics { passwordSemantics() },
                enabled = !busy,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { confirm() }),
            )
            if (issue != null) {
                AppText(
                    text = stringResource(
                        when (issue) {
                            DeviceRevokeIssue.CredentialsRejected -> Res.string.devices_password_wrong
                            DeviceRevokeIssue.RateLimited -> Res.string.auth_rate_limited
                            DeviceRevokeIssue.Timeout -> Res.string.devices_change_timeout
                            DeviceRevokeIssue.Unavailable -> Res.string.devices_revoke_failed
                        },
                    ),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = LocalRinloColors.current.error,
                )
            }
            RinloDialogAction(
                label = stringResource(if (busy) Res.string.devices_signing_out else Res.string.devices_sign_out),
                onClick = confirm,
                enabled = !busy && password.isNotEmpty(),
                destructive = true,
                modifier = Modifier.fillMaxWidth(),
            )
            RinloDialogAction(
                label = stringResource(Res.string.nickname_cancel),
                onClick = onDismiss,
                enabled = !busy,
                primary = false,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
