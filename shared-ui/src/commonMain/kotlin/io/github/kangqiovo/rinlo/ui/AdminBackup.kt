package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.admin.*
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ManualBackupRow(job: AdminBackupJob?, state: AdminState, request: () -> Unit) {
    val label = when (job?.state) {
        null, AdminBackupState.UNAVAILABLE -> if (job?.reason == "worker_error") Res.string.server_backup_worker
            else Res.string.server_backup_off
        AdminBackupState.IDLE -> if (job.local) Res.string.server_backup_local_ready else Res.string.server_backup_ready
        AdminBackupState.QUEUED -> Res.string.server_backup_queued
        AdminBackupState.RUNNING -> Res.string.server_backup_running
        AdminBackupState.SUCCEEDED -> Res.string.server_backup_success
        AdminBackupState.FAILED -> when (job.reason) {
            "snapshot_unavailable" -> Res.string.server_backup_snapshot
            "storage" -> Res.string.server_backup_storage
            "validation" -> Res.string.server_backup_invalid
            "worker_error" -> Res.string.server_backup_worker
            else -> Res.string.server_backup_error
        }
    }
    val needsRefresh = state.failure == AdminFailureKind.UNAVAILABLE && job?.local == true
    val delayed = state.backupStatusDelayed && job?.inProgress == true
    val canStart = job?.canRequest == true && !needsRefresh && !state.busy &&
        state.approvalMode != AdminApprovalMode.UNAVAILABLE
    SettingsRow(stringResource(if (job?.local == true) Res.string.server_backup_local else Res.string.server_backup),
        icon = SettingsIcon.SERVICES,
        summary = stringResource(when {
            needsRefresh -> Res.string.server_backup_local_recheck
            delayed -> Res.string.server_backup_checking
            else -> label
        }), showArrow = canStart, onClick = if (canStart) request else null)
    job?.requestedAt?.let { requested ->
        val completed = job?.completedAt
        AppText(stringResource(Res.string.server_backup_requested, formatAdminTime(requested)) +
            if (completed == null) "" else "\n" + stringResource(Res.string.server_backup_completed, formatAdminTime(completed)),
            style = RinloType.detail, color = LocalRinloColors.current.muted,
            modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 12.dp))
    }
    if (job?.local == true) AppText(stringResource(Res.string.server_backup_local_risk),
        style = RinloType.detail, color = LocalRinloColors.current.muted,
        modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 12.dp))
}

@Composable
internal fun ManualBackupDialog(state: AdminState, submit: (String, Boolean) -> Unit, dismiss: () -> Unit) {
    val job = state.overview?.backupJob
    if (state.section != AdminSection.OVERVIEW || job?.canRequest != true ||
        state.busy || state.approvalMode == AdminApprovalMode.UNAVAILABLE || state.administratorId == null) {
        LaunchedEffect(Unit) { dismiss() }
        return
    }
    val self = state.approvalMode == AdminApprovalMode.SELF
    var password by remember(state.administratorId, state.approvalMode, state.approverId) { mutableStateOf("") }
    DisposableEffect(Unit) { onDispose { password = "" } }
    RinloDialog(show = true, onDismiss = dismiss, secure = true, scrollContent = true, translucentGlass = true,
        title = stringResource(if (job.local) Res.string.server_backup_local else Res.string.server_backup),
        summary = if (job.local) null else stringResource(Res.string.server_backup_notice),
        dismissOnOutside = false) {
        if (job.local) AppText(stringResource(Res.string.server_backup_local_notice),
            style = RinloType.body, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp))
        if (self) AdminPasswordEntry(password, { password = it }, true) else AdminApprovalNote(state)
        RinloDialogAction(stringResource(if (self) Res.string.server_backup else Res.string.admin_approval_request),
            primary = true, enabled = !self || password.isNotEmpty(), modifier = Modifier.fillMaxWidth(), onClick = {
                val entry = if (self) password else ""
                password = ""
                dismiss()
                submit(entry, job.local)
            })
        RinloDialogAction(stringResource(Res.string.nickname_cancel), dismiss,
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp))
    }
}
