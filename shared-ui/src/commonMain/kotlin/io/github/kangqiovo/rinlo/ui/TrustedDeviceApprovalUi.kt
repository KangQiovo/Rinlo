package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.session.SessionLoginRegion
import io.github.kangqiovo.rinlo.session.TrustedRequestPurpose
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

enum class TrustedDeviceApprovalStatus { Unavailable, Ready, ActiveHere, ActiveElsewhere, RecoveryRequired }
enum class TrustedDeviceApprovalAction { Enroll, Replace, Revoke }
enum class TrustedDeviceApprovalIssue { Password, AuthenticatorRequired, Totp, Expired, RateLimited, Timeout, Unavailable, LocalKey, LocalConfirmation, ScreenLock, Pending }

/** Only present after a successful status check. A null device ID means confirmed first-use trust. */
data class LoginDeviceTrust(val ownerNamespace: String, val currentDeviceId: String, val boundDeviceId: String?) {
    override fun toString() = "LoginDeviceTrust(redacted)"
}

data class TrustedDeviceApprovalUiState(
    val status: TrustedDeviceApprovalStatus = TrustedDeviceApprovalStatus.Unavailable,
    val activeDeviceLabel: String? = null,
    val hasPendingRequest: Boolean = false,
    val busy: Boolean = false,
    val issue: TrustedDeviceApprovalIssue? = null,
    val loginTrust: LoginDeviceTrust? = null,
    val hasActiveBinding: Boolean = false,
    val canResumeActivation: Boolean = false,
) {
    // The foreground controller invalidates its proof when this account leaves
    // the foreground or goes offline. A cached status alone is never a badge.
    fun checkedFor(owner: String): TrustedDeviceApprovalUiState {
        val proof = loginTrust
        val valid = proof != null && proof.ownerNamespace == owner && proof.currentDeviceId.isNotBlank() &&
            hasActiveBinding && !proof.boundDeviceId.isNullOrBlank() && when (status) {
                TrustedDeviceApprovalStatus.ActiveHere -> proof.currentDeviceId == proof.boundDeviceId
                TrustedDeviceApprovalStatus.ActiveElsewhere -> proof.currentDeviceId != proof.boundDeviceId
                else -> false
            }
        return when {
            proof != null && proof.ownerNamespace != owner -> TrustedDeviceApprovalUiState()
            (status == TrustedDeviceApprovalStatus.ActiveHere || status == TrustedDeviceApprovalStatus.ActiveElsewhere) &&
                !valid -> copy(status = TrustedDeviceApprovalStatus.Unavailable,
                    activeDeviceLabel = null, loginTrust = null, hasActiveBinding = false)
            else -> this
        }
    }

    internal val verificationAction: TrustedDeviceApprovalAction?
        get() = when (status) {
            TrustedDeviceApprovalStatus.Ready -> if (!hasActiveBinding) TrustedDeviceApprovalAction.Enroll else null
            TrustedDeviceApprovalStatus.ActiveElsewhere -> TrustedDeviceApprovalAction.Replace
            TrustedDeviceApprovalStatus.RecoveryRequired ->
                if (hasActiveBinding) TrustedDeviceApprovalAction.Replace else TrustedDeviceApprovalAction.Enroll
            TrustedDeviceApprovalStatus.ActiveHere, TrustedDeviceApprovalStatus.Unavailable -> null
        }

    override fun toString() = "TrustedDeviceApprovalUiState($status)"
}

data class TrustedLoginApprovalUiRequest(
    val id: String,
    val remainingMillis: () -> Long,
    val deviceLabel: String? = null,
    val loginIp: String? = null,
    val loginRegion: SessionLoginRegion? = null,
    val loginIsp: String? = null,
    val loginSuspectedVpn: Boolean = false,
    val userAgent: String? = null,
    val codeIssued: Boolean = false,
    val loginVpn: Boolean? = null,
    val vpnWarning: Boolean = false,
    val purpose: TrustedRequestPurpose = TrustedRequestPurpose.Login,
) {
    override fun toString() = "TrustedLoginApprovalUiRequest(redacted)"
}

/** The caller retains the original code. copyCode supplies only a short-lived writable copy. */
class TrustedLoginApprovalUiCode(
    val remainingMillis: () -> Long,
    val purpose: TrustedRequestPurpose = TrustedRequestPurpose.Login,
    val copyCode: () -> CharArray?,
) {
    override fun toString() = "TrustedLoginApprovalUiCode(redacted)"
}

@Composable
internal fun TrustedApprovalSettingsPage(topPadding: Dp, content: (@Composable () -> Unit)?) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, top = topPadding + 16.dp, end = 16.dp, bottom = 16.dp),
        ) {
            if (content != null) {
                content()
            } else {
                TrustedDeviceApprovalSettings(TrustedDeviceApprovalUiState(), onManage = {}, onOpenPending = {})
            }
        }
    }
}

@Composable
fun TrustedDeviceApprovalSettings(
    state: TrustedDeviceApprovalUiState,
    onManage: (TrustedDeviceApprovalAction) -> Unit,
    onOpenPending: () -> Unit,
    onOpenAuthenticator: (() -> Unit)? = null,
    showHeading: Boolean = false,
    onRetry: (() -> Unit)? = null,
) {
    val heading = if (showHeading) stringResource(Res.string.trusted_approval_title) else null
    val status = when (state.status) {
        TrustedDeviceApprovalStatus.Unavailable -> Res.string.trusted_approval_unavailable
        TrustedDeviceApprovalStatus.Ready -> Res.string.trusted_approval_ready
        TrustedDeviceApprovalStatus.ActiveHere -> Res.string.trusted_approval_active_here
        TrustedDeviceApprovalStatus.ActiveElsewhere -> Res.string.trusted_approval_active_elsewhere
        TrustedDeviceApprovalStatus.RecoveryRequired -> Res.string.trusted_approval_recovery_required
    }
    val actions = when (state.status) {
        TrustedDeviceApprovalStatus.Ready -> listOf(TrustedDeviceApprovalAction.Enroll)
        TrustedDeviceApprovalStatus.ActiveHere -> listOf(TrustedDeviceApprovalAction.Revoke)
        TrustedDeviceApprovalStatus.ActiveElsewhere ->
            listOf(TrustedDeviceApprovalAction.Replace, TrustedDeviceApprovalAction.Revoke)
        TrustedDeviceApprovalStatus.RecoveryRequired -> if (state.hasActiveBinding) {
            listOf(TrustedDeviceApprovalAction.Replace, TrustedDeviceApprovalAction.Revoke)
        } else listOf(TrustedDeviceApprovalAction.Enroll)
        TrustedDeviceApprovalStatus.Unavailable -> emptyList()
    }
    SettingsGroup(title = heading) {
        SettingsRow(
            title = state.activeDeviceLabel ?: stringResource(Res.string.trusted_approval_title),
            summary = stringResource(status), icon = SettingsIcon.DEVICES, showArrow = false,
        )
        if (state.hasPendingRequest) {
            SettingsRow(
                title = stringResource(Res.string.trusted_approval_read_request), icon = SettingsIcon.DEVICES,
                enabled = !state.busy, onClick = onOpenPending,
            )
        }
        actions.forEach { action ->
            val destructive = action == TrustedDeviceApprovalAction.Revoke
            SettingsRow(
                title = stringResource(action.label), icon = if (destructive) SettingsIcon.RESET else SettingsIcon.EDIT,
                enabled = !state.busy, destructive = destructive, onClick = { onManage(action) },
            )
        }
        if (onOpenAuthenticator != null &&
            (state.status == TrustedDeviceApprovalStatus.RecoveryRequired || state.status == TrustedDeviceApprovalStatus.Ready)
        ) {
            SettingsRow(
                title = stringResource(Res.string.trusted_approval_authenticator), icon = SettingsIcon.PERMISSIONS,
                enabled = !state.busy, onClick = onOpenAuthenticator,
            )
        }
        if (state.busy) AppProgress(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
        ApprovalIssue(state.issue, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        if (state.status == TrustedDeviceApprovalStatus.Unavailable && onRetry != null) {
            AppButton(stringResource(Res.string.host_retry), onRetry, modifier = Modifier.padding(12.dp),
                enabled = !state.busy, primary = false, compact = true)
        }
    }
}

/** onConfirm owns both arrays after it is called and must clear them when its operation finishes. */
@Composable
fun TrustedDeviceCredentialDialog(
    action: TrustedDeviceApprovalAction?,
    busy: Boolean,
    issue: TrustedDeviceApprovalIssue?,
    onDismiss: () -> Unit,
    onConfirm: (TrustedDeviceApprovalAction, CharArray, CharArray) -> Unit,
    visible: Boolean = true,
    owner: String? = null,
    resumeActivation: (() -> Unit)? = null,
    onOpenAuthenticator: (() -> Unit)? = null,
) {
    // Switching to the authenticator briefly hides this secure dialog. Keep only the
    // password in memory, never saveable state, and never carry it to a new account.
    var passwordEntry by remember(owner, action) { mutableStateOf("") }
    var totp by remember(owner, action, visible) { mutableStateOf("") }
    LaunchedEffect(owner, action, visible) {
        if (!visible) {
            delay(60_000L)
            passwordEntry = ""
        }
    }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val confirm = {
        if (visible && action != null && !busy && resumeActivation == null && passwordEntry.isNotEmpty() && totp.length == 6) {
            val secret = passwordEntry.toCharArray()
            val factor = totp.toCharArray()
            passwordEntry = ""
            totp = ""
            focusManager.clearFocus(force = true)
            keyboard?.hide()
            try {
                onConfirm(action, secret, factor)
            } catch (failure: Throwable) {
                secret.fill('\u0000')
                factor.fill('\u0000')
                throw failure
            }
        }
    }
    val dismiss = {
        if (!busy) {
            passwordEntry = ""
            totp = ""
            focusManager.clearFocus(force = true)
            keyboard?.hide()
            onDismiss()
        }
    }
    RinloDialog(
        placement = DialogPlacement.Center,
        show = visible && action != null, onDismiss = dismiss, secure = true, scrollContent = true,
        title = action?.let { stringResource(it.label) },
        summary = if (resumeActivation != null) stringResource(Res.string.trusted_approval_resume_hint)
            else action?.let { stringResource(it.hint) },
    ) {
        if (action == null || !visible) return@RinloDialog
        if (resumeActivation != null) {
            RinloDialogAction(stringResource(Res.string.trusted_approval_resume), resumeActivation,
                modifier = Modifier.fillMaxWidth(), enabled = !busy, primary = true)
            RinloDialogAction(stringResource(Res.string.nickname_cancel), dismiss,
                modifier = Modifier.fillMaxWidth(), enabled = !busy)
            return@RinloDialog
        }
        if (action != TrustedDeviceApprovalAction.Enroll) {
            AppText(stringResource(Res.string.trusted_approval_enroll_hint), style = RinloType.detail)
        }
        AppField(
            value = passwordEntry, onValueChange = { passwordEntry = it.take(2048) },
            label = stringResource(Res.string.auth_password), modifier = Modifier.fillMaxWidth(), enabled = !busy,
            fieldModifier = Modifier.semantics { password() },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        AppField(
            value = totp, onValueChange = { totp = trustedApprovalTotp(it) },
            label = stringResource(Res.string.trusted_approval_totp), modifier = Modifier.fillMaxWidth(), enabled = !busy,
            fieldModifier = Modifier.semantics { password() },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { confirm() }),
        )
        ApprovalIssue(issue)
        if (issue == TrustedDeviceApprovalIssue.AuthenticatorRequired && onOpenAuthenticator != null) {
            RinloDialogAction(stringResource(Res.string.trusted_approval_authenticator), {
                if (!busy) {
                    dismiss()
                    onOpenAuthenticator()
                }
            }, modifier = Modifier.fillMaxWidth(), enabled = !busy)
        }
        if (busy) AppProgress(Modifier.fillMaxWidth())
        RinloDialogAction(
            stringResource(action.label), confirm, modifier = Modifier.fillMaxWidth(),
            enabled = !busy && passwordEntry.isNotEmpty() && totp.length == 6,
            primary = action != TrustedDeviceApprovalAction.Revoke,
            destructive = action == TrustedDeviceApprovalAction.Revoke,
        )
        RinloDialogAction(stringResource(Res.string.nickname_cancel), dismiss, modifier = Modifier.fillMaxWidth(), enabled = !busy)
    }
}

@Composable
private fun ApprovalOrigin(request: TrustedLoginApprovalUiRequest, awaitingDecision: Boolean) {
    val ip = request.loginIp?.takeIf(String::isNotBlank)
    val network = remember(request.loginRegion, request.loginIsp) { SignInNetwork(request.loginRegion, request.loginIsp) }
    val region = network.location.takeIf { ip != null }
    val markIp = ip != null && awaitingDecision && (request.loginSuspectedVpn || request.loginVpn == true)
    val source = when {
        ip == null || markIp -> null
        region == null -> stringResource(Res.string.trusted_approval_from_ip, ip)
        else -> stringResource(Res.string.trusted_approval_from_region, region, ip)
    }
    val origin = remember(request.userAgent) { SignInClient(request.userAgent) }
    val model = origin.modelName(request.deviceLabel)
    val client = when {
        origin.adminWeb -> stringResource(Res.string.trusted_approval_admin_web)
        model != null -> model
        origin.androidApp -> "Rinlo Android"
        else -> null
    }
    val reset = request.purpose == TrustedRequestPurpose.PasswordRecovery
    val description = if (reset) when {
        source != null && client != null -> stringResource(Res.string.trusted_reset_from_device, source, client)
        source != null -> stringResource(Res.string.trusted_reset_from, source)
        client != null -> stringResource(Res.string.trusted_reset_on_device, client)
        else -> stringResource(Res.string.trusted_reset_unspecified)
    } else when {
        source != null && client != null -> stringResource(Res.string.trusted_approval_from_device, source, client)
        source != null -> stringResource(Res.string.trusted_approval_from, source)
        client != null -> stringResource(Res.string.trusted_approval_on_device, client)
        else -> stringResource(Res.string.trusted_approval_unspecified)
    }
    AppText(description, style = RinloType.body)
    if (markIp) {
        if (region != null) AppText(region, style = RinloType.detail)
        VpnLabeledLine(vpn = true) { AppText(ip, modifier = it, style = RinloType.body) }
    }
    // Only the server's decision for this request can trigger the warning. A VPN
    // report or an IP-list match alone is not a location and time zone mismatch.
    if (awaitingDecision && request.vpnWarning) {
        AppText(
            stringResource(if (reset) Res.string.trusted_reset_vpn else Res.string.trusted_approval_vpn),
            modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Assertive },
            style = RinloType.body,
            color = LocalRinloColors.current.error,
        )
    }
    val details = listOf(
        Res.string.devices_client to "Rinlo Android".takeIf { origin.androidApp && model != null },
        Res.string.devices_browser to origin.browser,
        Res.string.devices_model_name to model.takeIf { origin.adminWeb },
        Res.string.devices_platform to origin.platform,
        Res.string.trusted_approval_user_agent to request.userAgent.takeIf { client == null && origin.browser == null },
        Res.string.trusted_approval_isp to network.organization,
        Res.string.devices_login_network to request.loginVpn?.takeIf { awaitingDecision && !markIp }?.let { stringResource(loginVpnLabel(it)) },
    )
    details.forEach { (label, value) ->
        if (!value.isNullOrBlank()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                AppText(stringResource(label), Modifier.align(Alignment.CenterVertically),
                    style = RinloType.detail, color = LocalRinloColors.current.muted)
                AppText(value, style = RinloType.body)
            }
        }
    }
    if (region != null) {
        AppText(stringResource(Res.string.trusted_approval_estimate), style = RinloType.detail, color = LocalRinloColors.current.muted)
    }
}

@Composable
fun TrustedLoginApprovalDialog(
    request: TrustedLoginApprovalUiRequest?,
    busy: Boolean,
    issue: TrustedDeviceApprovalIssue?,
    onDismiss: () -> Unit,
    onDecide: (requestId: String, approve: Boolean) -> Unit,
) = TrustedDecisionDialog(
    request?.takeIf { it.purpose == TrustedRequestPurpose.Login }, false, busy, issue, onDismiss, onDecide,
)

@Composable
fun TrustedPasswordResetApprovalDialog(
    request: TrustedLoginApprovalUiRequest?,
    busy: Boolean,
    issue: TrustedDeviceApprovalIssue?,
    onDismiss: () -> Unit,
    onDecide: (requestId: String, approve: Boolean) -> Unit,
) = TrustedDecisionDialog(
    request?.takeIf { it.purpose == TrustedRequestPurpose.PasswordRecovery }, true, busy, issue, onDismiss, onDecide,
)

@Composable
private fun TrustedDecisionDialog(
    request: TrustedLoginApprovalUiRequest?,
    reset: Boolean,
    busy: Boolean,
    issue: TrustedDeviceApprovalIssue?,
    onDismiss: () -> Unit,
    onDecide: (requestId: String, approve: Boolean) -> Unit,
) {
    val remaining = ApprovalCountdown(request?.let { it.id to it.codeIssued }, request?.remainingMillis)
    val dismiss = { if (!busy) onDismiss() }
    // Automatically arriving requests must wait for another miuix dialog to close.
    // Once presented this dialog contributes one entry to the same count.
    val dialogs = LocalChatDialogCount.current
    var presenting by remember(dialogs) { mutableStateOf(false) }
    val show = request != null && (presenting || (dialogs?.intValue ?: 0) == 0) && (presenting || remaining > 0)
    if (show) DismissUnderlyingKeyboard()
    if (show) DisposableEffect(dialogs) {
        presenting = true
        onDispose { presenting = false }
    }
    RinloDialog(
        placement = DialogPlacement.Center,
        show = show, onDismiss = dismiss, secure = true,
        title = stringResource(if (reset) Res.string.trusted_reset_request_title else Res.string.trusted_approval_request_title),
    ) {
        if (request == null) return@RinloDialog
        // A long user agent or warning must not push Deny off the screen.
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val details = rememberScrollState()
            LaunchedEffect(request.id, request.codeIssued) { details.scrollTo(0) }
            Column(
                Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(details),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ApprovalOrigin(request, awaitingDecision = !request.codeIssued && remaining > 0)
                if (reset) AppText(stringResource(Res.string.trusted_reset_request_hint), style = RinloType.body,
                    color = LocalRinloColors.current.error)
                else AppText(stringResource(Res.string.trusted_approval_request_hint), style = RinloType.body)
            }
            ApprovalExpiry(remaining)
            if (request.codeIssued && remaining > 0) {
                AppText(stringResource(Res.string.trusted_approval_code_issued), style = RinloType.detail)
            }
            ApprovalIssue(issue?.takeUnless { it == TrustedDeviceApprovalIssue.Expired && remaining == 0 })
            if (busy) AppProgress(Modifier.fillMaxWidth())
            Column(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (remaining > 0) {
                    if (!request.codeIssued) RinloDialogAction(
                        stringResource(if (reset) Res.string.trusted_reset_approve else Res.string.trusted_approval_approve),
                        { if (!busy && request.remainingMillis() > 0) onDecide(request.id, true) },
                        enabled = !busy, primary = true, modifier = Modifier.fillMaxWidth(),
                    )
                    RinloDialogAction(
                        stringResource(if (reset) Res.string.trusted_reset_deny else Res.string.trusted_approval_deny),
                        { if (!busy && request.remainingMillis() > 0) onDecide(request.id, false) },
                        enabled = !busy, destructive = true, modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (remaining == 0 || request.codeIssued) RinloDialogAction(
                    stringResource(Res.string.trusted_approval_done), dismiss, modifier = Modifier.fillMaxWidth(), enabled = !busy,
                )
            }
        }
    }
}

@Composable
fun TrustedLoginCodeDialog(code: TrustedLoginApprovalUiCode?, onDismiss: () -> Unit) =
    TrustedCodeDialog(code?.takeIf { it.purpose == TrustedRequestPurpose.Login }, false, onDismiss)

@Composable
fun TrustedPasswordResetCodeDialog(code: TrustedLoginApprovalUiCode?, onDismiss: () -> Unit) =
    TrustedCodeDialog(code?.takeIf { it.purpose == TrustedRequestPurpose.PasswordRecovery }, true, onDismiss)

@Composable
private fun TrustedCodeDialog(code: TrustedLoginApprovalUiCode?, reset: Boolean, onDismiss: () -> Unit) {
    if (code != null) DismissUnderlyingKeyboard()
    val remaining = ApprovalCountdown(code, code?.remainingMillis)
    RinloDialog(
        placement = DialogPlacement.Center,
        show = code != null, onDismiss = onDismiss, secure = true, scrollContent = true,
        title = stringResource(if (reset) Res.string.trusted_reset_code_title else Res.string.trusted_approval_code_title),
    ) {
        if (code == null) return@RinloDialog
        if (remaining > 0 && code.remainingMillis() > 0) {
            val copy = try { code.copyCode() } catch (_: IllegalStateException) { null }
            val readout = trustedApprovalReadout(copy)
            if (readout != null) {
                if (reset) AppText(stringResource(Res.string.trusted_reset_code_hint), style = RinloType.body)
                AppText(
                    readout, modifier = Modifier.fillMaxWidth().semantics { password() },
                    style = RinloType.title.copy(fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center),
                )
            } else {
                ApprovalIssue(TrustedDeviceApprovalIssue.Unavailable)
            }
        }
        ApprovalExpiry(remaining)
        RinloDialogAction(stringResource(Res.string.trusted_approval_done), onDismiss, primary = true, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
internal fun ApprovalCountdown(subject: Any?, remainingMillis: (() -> Long)?): Int {
    val readRemaining by rememberUpdatedState(remainingMillis)
    var seconds by remember(subject) { mutableIntStateOf(trustedApprovalSeconds(remainingMillis?.invoke() ?: 0L)) }
    LaunchedEffect(subject) {
        while (true) {
            val remaining = readRemaining?.invoke() ?: 0L
            seconds = trustedApprovalSeconds(remaining)
            if (seconds == 0) break
            delay((remaining - 1) % 1_000L + 1)
        }
    }
    return seconds
}

@Composable
private fun ApprovalExpiry(seconds: Int) {
    if (seconds == 0) ApprovalIssue(TrustedDeviceApprovalIssue.Expired)
    else AppText(stringResource(Res.string.trusted_approval_expires_in, seconds), style = RinloType.detail)
}

@Composable
private fun ApprovalIssue(issue: TrustedDeviceApprovalIssue?, modifier: Modifier = Modifier) {
    if (issue == null) return
    val resource = when (issue) {
        TrustedDeviceApprovalIssue.Password -> Res.string.trusted_approval_password_error
        TrustedDeviceApprovalIssue.AuthenticatorRequired -> Res.string.trusted_approval_factor_required
        TrustedDeviceApprovalIssue.Totp -> Res.string.trusted_approval_totp_error
        TrustedDeviceApprovalIssue.Pending -> Res.string.trusted_approval_pending_elsewhere
        TrustedDeviceApprovalIssue.Expired -> Res.string.trusted_approval_expired
        TrustedDeviceApprovalIssue.RateLimited -> Res.string.trusted_approval_rate_limited
        TrustedDeviceApprovalIssue.Timeout -> Res.string.devices_request_timeout
        TrustedDeviceApprovalIssue.Unavailable -> Res.string.trusted_approval_unavailable
        TrustedDeviceApprovalIssue.LocalKey -> Res.string.trusted_approval_local_key
        TrustedDeviceApprovalIssue.LocalConfirmation -> Res.string.trusted_approval_local_confirmation
        TrustedDeviceApprovalIssue.ScreenLock -> Res.string.trusted_approval_screen_lock
    }
    AppText(
        stringResource(resource), style = RinloType.detail, color = LocalRinloColors.current.error,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

private val TrustedDeviceApprovalAction.label: StringResource get() = when (this) {
    TrustedDeviceApprovalAction.Enroll -> Res.string.trusted_approval_enroll
    TrustedDeviceApprovalAction.Replace -> Res.string.trusted_approval_replace
    TrustedDeviceApprovalAction.Revoke -> Res.string.trusted_approval_revoke
}

private val TrustedDeviceApprovalAction.hint: StringResource get() = when (this) {
    TrustedDeviceApprovalAction.Enroll -> Res.string.trusted_approval_enroll_hint
    TrustedDeviceApprovalAction.Replace -> Res.string.trusted_approval_replace_hint
    TrustedDeviceApprovalAction.Revoke -> Res.string.trusted_approval_revoke_hint
}

internal fun trustedApprovalSeconds(remainingMillis: Long): Int =
    ((remainingMillis.coerceIn(0, 300_000L) + 999L) / 1_000L).toInt()

internal fun trustedApprovalTotp(raw: String): String = raw.filter { it in '0'..'9' }.take(6)

internal fun trustedApprovalReadout(copy: CharArray?): String? {
    if (copy == null) return null
    return try {
        copy.takeIf { it.size == 6 && it.all { digit -> digit in '0'..'9' } }?.joinToString(separator = " ")
    } finally {
        copy.fill('\u0000')
    }
}
