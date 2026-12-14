package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import io.github.kangqiovo.rinlo.session.SignupTurnstile
import io.github.kangqiovo.rinlo.session.SignupTurnstileResult
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

enum class SignupEmailIssue { InvalidEmail, CodeRequired, InvalidCode, RateLimited, AlreadyInUse, Unavailable, RequestCode, HumanCheckFailed }

/** Transient form state. Neither the email challenge nor the verification ticket enters presentation state. */
data class SignupEmailForm(
    val email: String = "",
    val code: String = "",
    val sending: Boolean = false,
    val codeSent: Boolean = false,
    val cooldownSeconds: Int = 0,
    val verified: Boolean = false,
    val issue: SignupEmailIssue? = null,
    val turnstile: SignupTurnstile? = null,
) {
    override fun toString(): String = "SignupEmailForm(redacted)"
}

@Composable
internal fun SignupEmailFields(
    state: SignupEmailForm,
    issue: SignupEmailIssue?,
    busy: Boolean,
    emailFocus: FocusRequester,
    codeFocus: FocusRequester,
    onEmailChange: (String) -> Unit,
    onCodeChange: (String) -> Unit,
    activeForeground: Boolean,
    onTurnstileResult: (SignupTurnstile, SignupTurnstileResult) -> Unit,
    onSend: () -> Unit,
    onNext: () -> Unit,
) {
    val emailIssue = issue == SignupEmailIssue.InvalidEmail || issue == SignupEmailIssue.AlreadyInUse ||
        issue == SignupEmailIssue.RequestCode
    val codeIssue = issue == SignupEmailIssue.CodeRequired || issue == SignupEmailIssue.InvalidCode
    val message = issue?.let {
        stringResource(when (it) {
            SignupEmailIssue.InvalidEmail -> Res.string.signup_email_invalid
            SignupEmailIssue.AlreadyInUse -> Res.string.signup_email_in_use
            SignupEmailIssue.CodeRequired -> Res.string.signup_email_code_required
            SignupEmailIssue.InvalidCode -> Res.string.signup_email_code_invalid
            SignupEmailIssue.RateLimited -> Res.string.signup_email_rate_limit
            SignupEmailIssue.Unavailable -> Res.string.signup_email_unavailable
            SignupEmailIssue.RequestCode -> Res.string.signup_email_request_code
            SignupEmailIssue.HumanCheckFailed -> Res.string.signup_human_failed
        })
    }
    val maySend = !busy && !state.sending && !state.verified && state.cooldownSeconds == 0 && state.turnstile == null
    val keyboard = LocalSoftwareKeyboardController.current
    val nextField = state.verified || state.codeSent
    // A delayed IME "Done" must never replace a code already in the user's inbox.
    fun advanceEmail() {
        if (busy || state.sending) return
        when {
            state.verified -> onNext()
            state.codeSent -> codeFocus.requestFocus()
            maySend -> onSend()
            else -> keyboard?.hide()
        }
    }
    val emailArea = remember { BringIntoViewRequester() }
    val codeArea = remember { BringIntoViewRequester() }
    // Only an asynchronous response should move the page. Local submit validation
    // already directs focus to the first invalid field, which can be above this group.
    LaunchedEffect(state.issue, busy) {
        if (busy || state.issue == null) return@LaunchedEffect
        withFrameNanos { }
        when {
            emailIssue -> emailArea.bringIntoView()
            codeIssue && !state.verified -> codeArea.bringIntoView()
            else -> Unit
        }
    }
    AppField(
        value = state.email,
        onValueChange = onEmailChange,
        label = stringResource(Res.string.signup_email_address),
        fieldModifier = Modifier.focusRequester(emailFocus),
        modifier = Modifier.fillMaxWidth().bringIntoViewRequester(emailArea),
        enabled = !busy,
        invalid = emailIssue,
        helper = message.takeIf { emailIssue },
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Email,
            imeAction = if (nextField) ImeAction.Next else ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onNext = { advanceEmail() }, onDone = { advanceEmail() }),
    )
    if (state.verified) {
        AppText(
            text = stringResource(Res.string.signup_email_verified),
            style = RinloType.detail,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        return
    }
    if (state.turnstile != null) {
        SignupHumanCheck(state.turnstile, activeForeground && !busy) { onTurnstileResult(state.turnstile, it) }
    } else AuthButton(
        icon = AuthIcon.SendCode,
        loading = state.sending,
        label = when {
            state.sending -> stringResource(Res.string.signup_email_sending)
            state.cooldownSeconds > 0 -> stringResource(Res.string.signup_email_retry_in, state.cooldownSeconds)
            state.codeSent -> stringResource(Res.string.signup_email_resend)
            else -> stringResource(Res.string.signup_email_send)
        },
        onClick = onSend,
        enabled = maySend,
    )
    AppField(
        value = state.code,
        onValueChange = onCodeChange,
        label = stringResource(Res.string.signup_email_code),
        fieldModifier = Modifier.focusRequester(codeFocus).semantics { password() },
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth().bringIntoViewRequester(codeArea),
        enabled = !busy && !state.sending && state.codeSent && state.turnstile == null,
        invalid = codeIssue,
        helper = if (codeIssue) message else stringResource(Res.string.signup_email_code_sent).takeIf { state.codeSent },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Next),
        keyboardActions = KeyboardActions(onNext = { onNext() }),
    )
    if (message != null && !emailIssue && !codeIssue) {
        AuthFailureNotice(message)
    }
}
