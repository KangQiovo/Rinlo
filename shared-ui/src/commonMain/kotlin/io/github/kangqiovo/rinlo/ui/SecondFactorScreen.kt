package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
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

enum class LoginSecondFactor { Code, PasswordAndCode }

enum class TrustedSecondFactor(val acceptsCode: Boolean = false) {
    Request, Requesting, Waiting(true), CodeSent(true), Unavailable, Expired,
}

@Composable
fun SecondFactorScreen(
    mode: LoginSecondFactor,
    passwordInput: String,
    codeInput: String,
    error: LoginError?,
    onPasswordInput: (String) -> Unit,
    onCodeInput: (String) -> Unit,
    onSubmit: () -> Unit,
    onCancel: () -> Unit,
    trusted: TrustedSecondFactor? = null,
    trustedRemainingMillis: (() -> Long)? = null,
    onUseTrustedDevice: (() -> Unit)? = null,
    restrictionReason: String? = null,
) {
    val colors = LocalRinloColors.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val needsPassword = mode == LoginSecondFactor.PasswordAndCode
    val requesting = trusted == TrustedSecondFactor.Requesting
    val enteringCode = trusted == null || trusted.acceptsCode
    val seconds = if (trusted?.acceptsCode == true && trustedRemainingMillis != null) {
        ApprovalCountdown(trusted, trustedRemainingMillis)
    } else null
    val codeReady = if (trusted == null) codeInput.isNotBlank()
        else codeInput.length == 6 && codeInput.all { it in '0'..'9' }
    val canSubmit = !requesting && seconds != 0 && (!enteringCode || codeReady) && (!needsPassword || passwordInput.isNotEmpty())
    val submit = {
        if (canSubmit) {
            focus.clearFocus()
            keyboard?.hide()
            onSubmit()
        }
    }
    val title = if (trusted == null) Res.string.auth_second_factor_title else Res.string.auth_trusted_device_title
    RinloFrame(title = stringResource(title), onBack = onCancel) { topPadding ->
        AuthForm(Modifier.padding(top = topPadding)) {
            val hint = when (trusted) {
                null -> Res.string.auth_second_factor_hint
                TrustedSecondFactor.Waiting -> Res.string.auth_trusted_device_waiting
                TrustedSecondFactor.CodeSent -> Res.string.auth_trusted_device_code_hint
                TrustedSecondFactor.Expired -> null
                else -> Res.string.auth_trusted_device_request_hint
            }
            if (hint != null) AppText(
                stringResource(hint), color = colors.muted,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (seconds != null) {
                val expiry = if (trusted == TrustedSecondFactor.CodeSent) Res.string.auth_trusted_device_code_expires
                    else Res.string.auth_trusted_device_request_expires
                if (seconds > 0) AppText(stringResource(expiry, seconds), style = RinloType.detail, color = colors.muted)
                else if (trusted == TrustedSecondFactor.Waiting) AppText(
                    stringResource(Res.string.auth_trusted_device_checking), style = RinloType.detail, color = colors.muted,
                )
            }
            if (needsPassword && !requesting) {
                AppField(
                    value = passwordInput,
                    onValueChange = onPasswordInput,
                    label = stringResource(Res.string.auth_password),
                    modifier = Modifier.fillMaxWidth(),
                    fieldModifier = Modifier.semantics { password() },
                    helper = stringResource(Res.string.auth_second_factor_password_hint),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password,
                        imeAction = if (enteringCode) ImeAction.Next else ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
            }
            if (enteringCode) {
                AppField(
                    value = codeInput,
                    onValueChange = {
                        if (trusted == null || it.length <= 6 && it.all { digit -> digit in '0'..'9' }) onCodeInput(it)
                    },
                    label = stringResource(if (trusted == null) Res.string.auth_second_factor_code else Res.string.totp_six_digits),
                    modifier = Modifier.fillMaxWidth(),
                    fieldModifier = Modifier.semantics { password() },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (trusted == null) KeyboardType.Password else KeyboardType.NumberPassword,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
            }
            // A definite gateway error takes precedence over the local challenge state.
            val retryCode = trusted == null && (error == LoginError.RequestTimeout || error == LoginError.ConnectionFailed)
            val issue = if (retryCode) Res.string.auth_retry_verification else error?.takeUnless { it == LoginError.TotpRequired || it == LoginError.Unknown }
                ?.safeMessageResource() ?: when (trusted) {
                TrustedSecondFactor.Unavailable -> Res.string.auth_trusted_device_unavailable
                TrustedSecondFactor.Expired -> Res.string.auth_trusted_device_expired
                else -> error?.takeIf { it == LoginError.Unknown }?.safeMessageResource()
            }
            if (issue != null && !requesting) AuthFailureNotice(stringResource(issue), loginRestriction(error, restrictionReason))
            if (!requesting && error == LoginError.AccountLocked) {
                AccountAppealEntry("")
            }
            AuthButton(
                icon = if (enteringCode) AuthIcon.SignIn else AuthIcon.TrustedDevice,
                primary = true,
                loading = requesting,
                label = stringResource(when {
                    retryCode -> Res.string.auth_try_again
                    enteringCode -> Res.string.auth_sign_in
                    else -> Res.string.auth_trusted_device_request
                }),
                onClick = submit, enabled = canSubmit,
            )
            if (trusted == null && onUseTrustedDevice != null) AuthButton(
                icon = AuthIcon.TrustedDevice,
                label = stringResource(Res.string.auth_trusted_device_title),
                onClick = onUseTrustedDevice,
            )
            AuthButton(
                icon = if (trusted == null) AuthIcon.Cancel else AuthIcon.Authenticator,
                label = stringResource(if (trusted == null) Res.string.nickname_cancel else Res.string.auth_trusted_device_use_totp),
                onClick = onCancel,
            )
        }
    }
}
