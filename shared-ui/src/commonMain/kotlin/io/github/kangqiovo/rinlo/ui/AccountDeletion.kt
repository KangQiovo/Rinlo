package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

enum class AccountDeletionIssue {
    Unavailable, Rejected, AuthenticatorRequired, AuthenticatorRejected, Protected, Administrator, RateLimited,
}

data class AccountDeletionState(
    val busy: Boolean = false,
    val requiresAuthenticator: Boolean = false,
    val issue: AccountDeletionIssue? = null,
    val open: Boolean = false,
)

/** The submit handler owns both credential arrays and clears them when its operation ends. */
class AccountDeletionActions(
    val state: AccountDeletionState,
    val onOpen: () -> Unit = {},
    val onDismiss: () -> Unit = {},
    val onSubmit: (uid: String, password: CharArray, authenticatorCode: CharArray?) -> Unit,
)

@Composable
fun AccountDeletionDialog(visibleUid: String, show: Boolean, actions: AccountDeletionActions, onClose: () -> Unit) {
    val state = actions.state
    var confirmation by remember(visibleUid, show) { mutableStateOf("") }
    var passwordEntry by remember(visibleUid, show) { mutableStateOf("") }
    var authenticator by remember(visibleUid, show) { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val needsAuthenticator = state.requiresAuthenticator || state.issue == AccountDeletionIssue.AuthenticatorRequired ||
        state.issue == AccountDeletionIssue.AuthenticatorRejected
    val blockedByPolicy = state.issue == AccountDeletionIssue.Protected || state.issue == AccountDeletionIssue.Administrator
    fun canSubmit(): Boolean = show && !state.busy && !blockedByPolicy && visibleUid.isNotEmpty() &&
        confirmation == visibleUid && passwordEntry.isNotEmpty() && (!needsAuthenticator || validDeletionFactor(authenticator))

    fun closeKeyboard() {
        focus.clearFocus(force = true)
        keyboard?.hide()
    }

    val dismiss: () -> Unit = {
        if (!state.busy) {
            confirmation = ""
            passwordEntry = ""
            authenticator = ""
            closeKeyboard()
            onClose()
            actions.onDismiss()
        }
    }
    RinloDialog(
        show = show, onDismiss = dismiss, secure = true, scrollContent = true,
        title = stringResource(Res.string.account_deletion_title),
        summary = stringResource(Res.string.account_deletion_session_warning),
    ) {
        AppText(stringResource(Res.string.account_deletion_shared_warning), style = RinloType.detail)
        AppField(
            value = confirmation, onValueChange = { confirmation = it.take(256) },
            label = stringResource(Res.string.account_deletion_uid),
            helper = stringResource(Res.string.account_deletion_exact_uid, visibleUid),
            enabled = !state.busy && !blockedByPolicy, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(
                keyboardType = if (visibleUid.all { it in '0'..'9' }) KeyboardType.Number else KeyboardType.Ascii,
                imeAction = ImeAction.Next,
            ),
        )
        AppField(
            value = passwordEntry, onValueChange = { passwordEntry = it.take(2048) },
            label = stringResource(Res.string.account_deletion_password),
            enabled = !state.busy && !blockedByPolicy, modifier = Modifier.fillMaxWidth(),
            fieldModifier = Modifier.semantics { password() },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password, imeAction = if (needsAuthenticator) ImeAction.Next else ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { closeKeyboard() }),
        )
        if (needsAuthenticator) AppField(
            value = authenticator, onValueChange = { authenticator = it.take(128) },
            label = stringResource(Res.string.account_deletion_authenticator),
            helper = stringResource(Res.string.auth_second_factor_hint),
            enabled = !state.busy && !blockedByPolicy, modifier = Modifier.fillMaxWidth(),
            fieldModifier = Modifier.semantics { password() },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { closeKeyboard() }),
        )
        state.issue?.let { issue ->
            AppText(
                stringResource(issue.message), style = RinloType.detail, color = LocalRinloColors.current.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (state.busy) AppProgress(Modifier.fillMaxWidth())
        RinloDialogAction(
            label = stringResource(if (state.busy) Res.string.account_deletion_deleting else Res.string.account_deletion_confirm),
            onClick = {
                if (canSubmit()) {
                    val uid = confirmation
                    val password = passwordEntry.toCharArray()
                    val factor = if (needsAuthenticator) authenticator.toCharArray() else null
                    passwordEntry = ""
                    authenticator = ""
                    closeKeyboard()
                    try {
                        actions.onSubmit(uid, password, factor)
                    } catch (failure: Throwable) {
                        password.fill('\u0000')
                        factor?.fill('\u0000')
                        throw failure
                    }
                }
            },
            destructive = true, primary = true, enabled = canSubmit(), modifier = Modifier.fillMaxWidth(),
        )
        RinloDialogAction(
            stringResource(Res.string.nickname_cancel), dismiss, enabled = !state.busy, modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun validDeletionFactor(value: String): Boolean {
    if (value.length == 6 && value.all { it in '0'..'9' }) return true
    val compact = value.filterNot { it == '-' || it == ' ' }
    return compact.length == 24 && compact.all { it in 'A'..'Z' || it in 'a'..'z' || it in '2'..'7' }
}

private val AccountDeletionIssue.message get() = when (this) {
    AccountDeletionIssue.Unavailable -> Res.string.account_deletion_unavailable
    AccountDeletionIssue.Rejected -> Res.string.account_deletion_rejected
    AccountDeletionIssue.AuthenticatorRequired -> Res.string.account_deletion_authenticator_required
    AccountDeletionIssue.AuthenticatorRejected -> Res.string.account_deletion_authenticator_rejected
    AccountDeletionIssue.Protected -> Res.string.account_deletion_protected
    AccountDeletionIssue.Administrator -> Res.string.account_deletion_administrator
    AccountDeletionIssue.RateLimited -> Res.string.account_deletion_rate_limited
}
