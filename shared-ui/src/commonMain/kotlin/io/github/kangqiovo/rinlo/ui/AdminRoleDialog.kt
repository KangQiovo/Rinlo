package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import io.github.kangqiovo.rinlo.admin.AdminAccountFilter
import io.github.kangqiovo.rinlo.admin.AdminApprovalMode
import io.github.kangqiovo.rinlo.admin.AdminState
import io.github.kangqiovo.rinlo.admin.AdminUser
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AdminRoleDialog(
    user: AdminUser,
    state: AdminState,
    changeRole: (AdminUser, Boolean, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val viewer = state.administratorId
    val grant = !user.administrator
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    // Keep the credential local to this exact review. Never put it in saved state or the prompt.
    val self = state.approvalMode == AdminApprovalMode.SELF
    var entry by remember(viewer, user, state.approvalMode, state.approverId) { mutableStateOf("") }
    DisposableEffect(viewer, user, state.approvalMode, state.approverId) {
        onDispose { entry = "" }
    }
    fun closeKeyboard() {
        focus.clearFocus(force = true)
        keyboard?.hide()
    }
    fun dismiss() {
        entry = ""
        closeKeyboard()
        onDismiss()
    }
    val current = state.accountFilter != AdminAccountFilter.LOGIN_REVIEW &&
        user.canChangeRole(viewer) && state.users?.items?.any { it === user } == true
    if (!current) {
        LaunchedEffect(Unit) { dismiss() }
        return
    }
    val label = defaultServerIdentifierLabel(user.userId)
    val name = accountDisplayName(user.nickname, user.userId)
    val uid = visibleAccountNumber(user.userId)
    RinloDialog(
        show = true, secure = true, scrollContent = true, onDismiss = ::dismiss,
        title = stringResource(if (grant) Res.string.admin_role_grant else Res.string.admin_role_revoke),
    ) {
        if (name != label) AppText(name, style = RinloType.section)
        AppText(if (uid == null) stringResource(Res.string.admin_role_target, label) else "UID $uid")
        AppText(
            stringResource(if (grant) Res.string.admin_role_grant_effect else Res.string.admin_role_revoke_effect),
            style = RinloType.detail, color = LocalRinloColors.current.muted,
        )
        if (self) {
            AdminPasswordEntry(entry, { entry = it }, !state.busy)
        } else {
            AdminApprovalNote(state)
        }
        RinloDialogAction(
            stringResource(when {
                !self -> Res.string.admin_approval_request
                grant -> Res.string.admin_role_confirm_grant
                else -> Res.string.admin_role_confirm_revoke
            }),
            onClick = {
                if (state.canSetAdministrator(user, grant) && (!self || entry.isNotEmpty())) {
                    val currentPassword = if (self) entry else ""
                    dismiss()
                    changeRole(user, grant, currentPassword)
                }
            },
            enabled = state.canSetAdministrator(user, grant) && (!self || entry.isNotEmpty()), primary = grant, destructive = !grant,
            modifier = Modifier.fillMaxWidth(),
        )
        RinloDialogAction(stringResource(Res.string.nickname_cancel), ::dismiss, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
internal fun AdminPasswordEntry(value: String, onChange: (String) -> Unit, enabled: Boolean) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
        AppField(
            value = value, onValueChange = onChange,
            label = stringResource(Res.string.admin_role_password),
            enabled = enabled, modifier = Modifier.fillMaxWidth(),
            fieldModifier = Modifier.semantics { password() },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = {
                focus.clearFocus(force = true)
                keyboard?.hide()
            }),
        )
    }
}
