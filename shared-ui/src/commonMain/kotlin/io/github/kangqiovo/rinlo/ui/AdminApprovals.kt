package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import io.github.kangqiovo.rinlo.admin.AdminApprovalMode
import io.github.kangqiovo.rinlo.admin.AdminApprovalRequest
import io.github.kangqiovo.rinlo.admin.AdminSecurityAction
import io.github.kangqiovo.rinlo.admin.AdminState
import io.github.kangqiovo.rinlo.admin.AdminWaiting
import io.github.kangqiovo.rinlo.session.RINLO_SERVER_NAME
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AdminApprovalNote(state: AdminState) {
    val approver = state.approverId?.takeIf { state.approvalMode == AdminApprovalMode.DELEGATED }
    val colors = LocalRinloColors.current
    if (approver != null) {
        AppText(stringResource(Res.string.admin_approval_explain, defaultServerIdentifierLabel(approver)),
            style = RinloType.detail, color = colors.muted)
    } else if (state.approvalMode != AdminApprovalMode.SELF) {
        AppText(stringResource(Res.string.admin_approval_unavailable), style = RinloType.detail, color = colors.error)
    }
}

@Composable
internal fun approvalWaitingText(pending: AdminWaiting): String = stringResource(
    Res.string.admin_approval_waiting, defaultServerIdentifierLabel(pending.approverId), formatAdminTime(pending.expiresAt),
)

@Composable
internal fun AdminWaitingDialog(pending: AdminWaiting) {
    var dismissed by remember(pending) { mutableStateOf(false) }
    if (dismissed) return
    RinloDialog(
        show = true, secure = true, scrollContent = true, onDismiss = { dismissed = true },
        title = stringResource(Res.string.admin_approval_pending),
    ) {
        AppText(approvalWaitingText(pending))
        AppText(stringResource(Res.string.admin_approval_wait_hint),
            style = RinloType.detail, color = LocalRinloColors.current.muted)
        RinloDialogAction(stringResource(Res.string.announcement_close), { dismissed = true },
            modifier = Modifier.fillMaxWidth())
    }
}

private val AdminSecurityAction.label
    get() = when (this) {
        AdminSecurityAction.BACKUP -> Res.string.server_backup
        AdminSecurityAction.DEBUG_POLICY -> Res.string.admin_debug_title
        AdminSecurityAction.ROLE -> Res.string.admin_approval_role
        AdminSecurityAction.FEATURES -> Res.string.af_title
        AdminSecurityAction.LOCK -> Res.string.admin_approval_lock
        AdminSecurityAction.DEACTIVATE -> Res.string.admin_deactivate
        AdminSecurityAction.NICKNAME -> Res.string.admin_reset_nickname
        AdminSecurityAction.PASSWORD_RESET -> Res.string.admin_reset_email_action
        AdminSecurityAction.TEST -> Res.string.admin_approval_test
        AdminSecurityAction.CLEANUP -> Res.string.cleanup_room_title
        AdminSecurityAction.INVITE -> Res.string.admin_new_invite
        AdminSecurityAction.REVOKE_INVITE -> Res.string.admin_revoke_invite
        AdminSecurityAction.MOMENT -> Res.string.admin_approval_moment
    }

@Composable
private fun requestDetails(request: AdminApprovalRequest): String = stringResource(
    Res.string.admin_approval_details, defaultServerIdentifierLabel(request.requesterId), formatAdminTime(request.expiresAt),
)

@Composable
internal fun AdminApprovalCard(request: AdminApprovalRequest, state: AdminState, open: () -> Unit) {
    SettingsGroup {
        SettingsRow(
            stringResource(request.action.label), summary = requestDetails(request),
            enabled = state.canDecide(request, adminNowMillis()), onClick = open,
        )
    }
}

@Composable
internal fun AdminApprovalDialog(
    request: AdminApprovalRequest,
    state: AdminState,
    decide: (AdminApprovalRequest, Boolean, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val viewer = state.administratorId
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    var password by remember(viewer, request) { mutableStateOf("") }
    DisposableEffect(viewer, request) { onDispose { password = "" } }
    fun dismiss() {
        password = ""
        focus.clearFocus(force = true)
        keyboard?.hide()
        onDismiss()
    }
    if (viewer != request.approverId || viewer == request.requesterId || state.approvals.none { it === request }) {
        LaunchedEffect(Unit) { dismiss() }
        return
    }
    var expired by remember(request) { mutableStateOf(request.expiresAt <= adminNowMillis()) }
    LaunchedEffect(request) {
        delay((request.expiresAt - adminNowMillis()).coerceIn(0L, 180_000L))
        expired = true
        password = ""
    }
    val eligible = !expired && state.canDecide(request, adminNowMillis())
    fun submit(approve: Boolean) {
        if (!eligible || !state.canDecide(request, adminNowMillis()) || (approve && password.isEmpty())) return
        val secret = if (approve) password else ""
        dismiss()
        decide(request, approve, secret)
    }
    RinloDialog(
        show = true, secure = true, scrollContent = true, onDismiss = ::dismiss,
        title = stringResource(request.action.label),
    ) {
        AppText(requestDetails(request), style = RinloType.detail, color = LocalRinloColors.current.muted)
        AppText(if (request.action == AdminSecurityAction.CLEANUP) {
            request.summary.replace(":$RINLO_SERVER_NAME", "")
        } else request.summary)
        if (expired) {
            AppText(stringResource(Res.string.admin_approval_expired), color = LocalRinloColors.current.error)
        } else {
            AppText(stringResource(Res.string.admin_approval_review), style = RinloType.detail)
            AdminPasswordEntry(password, { password = it }, eligible)
            RinloDialogAction(stringResource(Res.string.admin_approval_accept), { submit(true) },
                primary = true, enabled = eligible && password.isNotEmpty(), modifier = Modifier.fillMaxWidth())
            RinloDialogAction(stringResource(Res.string.admin_approval_decline), { submit(false) },
                destructive = true, enabled = eligible, modifier = Modifier.fillMaxWidth())
        }
        RinloDialogAction(stringResource(Res.string.announcement_close), ::dismiss, modifier = Modifier.fillMaxWidth())
    }
}
