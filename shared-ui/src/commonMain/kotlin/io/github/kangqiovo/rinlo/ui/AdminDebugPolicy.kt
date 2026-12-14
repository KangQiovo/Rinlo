package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.admin.AdminApprovalMode
import io.github.kangqiovo.rinlo.admin.AdminDebugPolicy
import io.github.kangqiovo.rinlo.admin.AdminState
import io.github.kangqiovo.rinlo.admin.validDebugNotice
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AdminDebugCard(previous: AdminDebugPolicy, state: AdminState, review: (Boolean) -> Unit) {
    val enabled = state.canChangeDebugPolicy(previous)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsGroup {
            AppSwitchItem(
                stringResource(Res.string.admin_debug_switch),
                stringResource(if (previous.disabled) Res.string.admin_debug_offline else Res.string.admin_debug_online),
                previous.disabled, enabled, review,
            )
            if (previous.disabled) SettingsRow(
                stringResource(Res.string.admin_debug_edit), icon = SettingsIcon.EDIT,
                enabled = enabled, onClick = { review(true) },
            )
        }
        if (previous.disabled) AppText(previous.message.ifEmpty { stringResource(Res.string.admin_debug_default) })
        AppText(stringResource(Res.string.admin_debug_scope), style = RinloType.detail, color = LocalRinloColors.current.muted)
        AdminApprovalNote(state)
    }
}

@Composable
internal fun AdminDebugDialog(
    previous: AdminDebugPolicy, disabled: Boolean, state: AdminState,
    update: (AdminDebugPolicy, Boolean, String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val editing = disabled && previous.disabled
    val label = stringResource(when {
        editing -> Res.string.admin_debug_edit
        disabled -> Res.string.admin_debug_pause
        else -> Res.string.admin_debug_restore
    })
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val self = state.approvalMode == AdminApprovalMode.SELF
    var notice by remember(previous, disabled) { mutableStateOf(if (editing) previous.message else "") }
    var webReady by remember(previous) { mutableStateOf(false) }
    var entry by remember(previous, state.administratorId, state.approvalMode, state.approverId) { mutableStateOf("") }
    DisposableEffect(previous, state.administratorId, state.approvalMode, state.approverId) {
        onDispose { entry = "" }
    }
    fun dismiss() {
        entry = ""
        focus.clearFocus(force = true)
        keyboard?.hide()
        onDismiss()
    }
    if (!state.canChangeDebugPolicy(previous)) {
        LaunchedEffect(Unit) { dismiss() }
        return
    }
    fun ready() = state.canChangeDebugPolicy(previous) && (!disabled || editing || webReady) &&
        validDebugNotice(notice) && (!editing || notice.trim() != previous.message) && (!self || entry.isNotEmpty())
    RinloDialog(
        show = true, secure = true, onDismiss = ::dismiss, title = stringResource(Res.string.admin_debug_title), scrollContent = true,
    ) {
        AppText(stringResource(if (disabled) Res.string.admin_debug_scope else Res.string.admin_debug_resume_effect))
        if (disabled) {
            AppField(
                notice, { if (it.length <= 1_100) notice = it }, stringResource(Res.string.admin_debug_message),
                maxLines = 5, invalid = !validDebugNotice(notice),
                helper = stringResource(if (validDebugNotice(notice)) Res.string.admin_debug_default else Res.string.admin_debug_invalid),
            )
            if (!editing) AdminCleanupChoice(stringResource(Res.string.admin_debug_web), webReady, checkbox = true) {
                webReady = it
            }
        }
        if (self) AdminPasswordEntry(entry, { entry = it }, true) else AdminApprovalNote(state)
        RinloDialogAction(
            if (self) label else stringResource(Res.string.admin_approval_request),
            onClick = {
                if (ready()) {
                    val password = if (self) entry else ""
                    dismiss()
                    update(previous, disabled, notice.trim(), password)
                }
            },
            primary = !disabled || editing, destructive = disabled && !editing, enabled = ready(),
            modifier = Modifier.fillMaxWidth(),
        )
        RinloDialogAction(stringResource(Res.string.nickname_cancel), ::dismiss, modifier = Modifier.fillMaxWidth())
    }
}
