package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import io.github.kangqiovo.rinlo.session.MIN_REGISTRATION_PASSWORD_LENGTH
import io.github.kangqiovo.rinlo.session.PasswordRecoveryChallenge
import io.github.kangqiovo.rinlo.session.PasswordRecoveryFailure
import io.github.kangqiovo.rinlo.session.PasswordRecoveryIssue
import io.github.kangqiovo.rinlo.session.PasswordRecoveryMethod
import io.github.kangqiovo.rinlo.session.PasswordRecoveryStatus
import io.github.kangqiovo.rinlo.session.normalizePasswordRecoveryIdentifier
import io.github.kangqiovo.rinlo.session.normalizedAccountNumber
import io.github.kangqiovo.rinlo.session.passwordCodePointCount
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

@Composable
fun PasswordRecoveryScreen(
    initialIdentifier: String,
    onBack: () -> Unit,
    onStart: suspend (String, PasswordRecoveryMethod) -> PasswordRecoveryChallenge,
    onComplete: suspend (PasswordRecoveryChallenge, CharArray, CharArray) -> Unit,
) {
    var method by remember { mutableStateOf(PasswordRecoveryMethod.Email) }
    // An expired session may supply a full local Matrix ID. Only carry its numeric UID into
    // a non-email recovery method. A nonnumeric alias is never a recovery identifier.
    val initial = normalizedAccountNumber(defaultServerIdentifierLabel(initialIdentifier)) ?: initialIdentifier
    var mailEntry by remember { mutableStateOf(normalizePasswordRecoveryIdentifier(initial, PasswordRecoveryMethod.Email).orEmpty()) }
    var accountEntry by remember { mutableStateOf(normalizedAccountNumber(initial)) }
    var challenge by remember { mutableStateOf<PasswordRecoveryChallenge?>(null) }
    var code by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var completed by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<PasswordRecoveryIssue?>(null) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val colors = LocalRinloColors.current
    val byEmail = method == PasswordRecoveryMethod.Email
    val byDevice = method == PasswordRecoveryMethod.TrustedDevice
    val currentChallenge = challenge
    val approval = currentChallenge?.trusted
    var approved by remember(approval) { mutableStateOf(false) }
    var retrying by remember(approval) { mutableStateOf(false) }
    val secondsLeft = if (approval == null) null else ApprovalCountdown(approval to approved, approval::remainingMillis)
    val identifier = if (byEmail) mailEntry else accountEntry ?: mailEntry
    val account = normalizePasswordRecoveryIdentifier(identifier, method)
    val validPassword = passwordCodePointCount(password) in MIN_REGISTRATION_PASSWORD_LENGTH..1024

    fun useKeyboardAction() {
        focus.clearFocus()
        keyboard?.hide()
    }
    fun clearVerification() {
        code = ""
        password = ""
        confirmation = ""
        issue = null
    }
    fun endRequest() {
        clearVerification()
        challenge = null
        issue = PasswordRecoveryIssue.Ended
    }
    // A completed, restarted or cancelled request must never receive a late status update.
    LaunchedEffect(approval, busy) {
        if (approval == null || busy) return@LaunchedEffect
        while (challenge === currentChallenge && !busy) {
            val remaining = approval.remainingMillis()
            if (remaining > 0L) delay(minOf(6_000L, remaining))
            if (challenge !== currentChallenge || busy) return@LaunchedEffect
            val budget = approval.remainingMillis()
            // One final read covers approval while the app was asleep or between polls.
            if (budget == 0L && approved) break
            val status = try {
                withTimeoutOrNull(if (budget > 0L) minOf(6_000L, budget) else 6_000L) { approval.readStatus() }
            } catch (_: PasswordRecoveryFailure) {
                null
            }
            currentCoroutineContext().ensureActive()
            if (challenge !== currentChallenge || busy) return@LaunchedEffect
            retrying = status == null
            if (status == PasswordRecoveryStatus.Ended) break
            if (status == PasswordRecoveryStatus.Approved) approved = true
            if (budget == 0L && !approved) break
        }
        if (challenge === currentChallenge && !busy) endRequest()
    }
    fun requestChallenge() {
        if (busy || account == null) return
        useKeyboardAction()
        clearVerification()
        busy = true
        scope.launch {
            try {
                val result = onStart(account, method)
                if (byDevice != (result.trusted != null)) throw PasswordRecoveryFailure(PasswordRecoveryIssue.Unavailable)
                challenge = result
            } catch (failure: PasswordRecoveryFailure) {
                issue = failure.issue
            } finally {
                busy = false
            }
        }
    }
    fun changePassword(current: PasswordRecoveryChallenge) {
        if (busy || challenge !== current || code.length != 6 || !validPassword || password != confirmation) return
        if (approval != null && (!approved || approval.remainingMillis() <= 0L)) return
        useKeyboardAction()
        val submittedCode = code.toCharArray()
        val submittedPassword = password.toCharArray()
        issue = null
        busy = true
        scope.launch {
            try {
                onComplete(current, submittedCode, submittedPassword)
                clearVerification()
                challenge = null
                mailEntry = ""
                accountEntry = null
                completed = true
            } catch (failure: PasswordRecoveryFailure) {
                issue = failure.issue
                if (failure.issue == PasswordRecoveryIssue.Invalid) code = ""
                if (failure.issue == PasswordRecoveryIssue.Ended) endRequest()
            } finally {
                submittedCode.fill('\u0000')
                submittedPassword.fill('\u0000')
                busy = false
            }
        }
    }

    RinloFrame(title = stringResource(Res.string.recovery_title), onBack = onBack) { topPadding ->
        AuthForm(Modifier.padding(top = topPadding)) {
            when {
                completed -> {
                    AppText(stringResource(Res.string.recovery_done))
                    AuthButton(stringResource(Res.string.auth_back_to_sign_in), AuthIcon.Back, onBack, primary = true)
                }
                currentChallenge == null -> {
                    AppText(stringResource(Res.string.recovery_choose_hint), color = colors.muted)
                    SettingsGroup {
                        SettingsChoice(
                            title = stringResource(Res.string.recovery_method),
                            icon = SettingsIcon.DEVICES,
                            options = listOf(
                                stringResource(Res.string.recovery_email_method),
                                stringResource(Res.string.recovery_authenticator_method),
                                stringResource(Res.string.recovery_device_method),
                            ),
                            selectedIndex = method.ordinal,
                            onSelect = { selection ->
                                if (!busy) {
                                    method = PasswordRecoveryMethod.entries[selection]
                                    issue = null
                                    useKeyboardAction()
                                }
                            },
                        )
                    }
                    AppField(
                        value = identifier,
                        onValueChange = {
                            if (!busy && it.length <= 320 && it.none(Char::isISOControl)) {
                                if (byEmail) mailEntry = it else accountEntry = it
                                issue = null
                            }
                        },
                        label = stringResource(if (byEmail) Res.string.recovery_email else Res.string.recovery_uid_or_email),
                        enabled = !busy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { requestChallenge() }),
                    )
                    AuthButton(
                        label = stringResource(when {
                            byEmail -> Res.string.recovery_send_code
                            byDevice -> Res.string.recovery_device_request
                            else -> Res.string.recovery_continue
                        }),
                        icon = when {
                            byEmail -> AuthIcon.SendCode
                            byDevice -> AuthIcon.TrustedDevice
                            else -> AuthIcon.Confirm
                        },
                        primary = true,
                        loading = busy,
                        onClick = ::requestChallenge,
                        enabled = !busy && account != null,
                    )
                }
                approval != null && !approved -> {
                    AppText(stringResource(Res.string.recovery_device_waiting))
                    val time = secondsLeft ?: 0
                    AppText(
                        if (time > 0) stringResource(Res.string.recovery_device_request_expires, time)
                        else stringResource(Res.string.auth_trusted_device_checking),
                        style = RinloType.detail, color = colors.muted,
                    )
                    if (retrying && time > 0) AppText(stringResource(Res.string.recovery_device_retrying), color = colors.muted)
                }
                else -> {
                    val seconds = currentChallenge.expiresInSeconds
                    AppText(
                        when {
                            byDevice -> stringResource(Res.string.recovery_device_approved)
                            !byEmail -> stringResource(Res.string.recovery_authenticator_hint)
                            seconds > 60 && seconds % 60 == 0 -> stringResource(Res.string.recovery_email_hint, seconds / 60)
                            else -> stringResource(Res.string.recovery_email_hint_seconds, seconds)
                        },
                        color = colors.muted,
                    )
                    if (secondsLeft != null && secondsLeft > 0) AppText(
                        stringResource(Res.string.auth_trusted_device_code_expires, secondsLeft),
                        style = RinloType.detail, color = colors.muted,
                    )
                    AppField(
                        value = code,
                        onValueChange = { if (it.length <= 6 && it.all { digit -> digit in '0'..'9' }) code = it },
                        label = stringResource(if (byDevice) Res.string.recovery_device_code else Res.string.totp_six_digits),
                        enabled = !busy,
                        fieldModifier = Modifier.semantics { password() },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Next),
                    )
                    AppField(
                        value = password,
                        onValueChange = { if (it.length <= 2048) password = it },
                        label = stringResource(Res.string.recovery_new_password),
                        enabled = !busy,
                        fieldModifier = Modifier.semantics { password() },
                        helper = stringResource(Res.string.recovery_password_length),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
                    )
                    AppField(
                        value = confirmation,
                        onValueChange = { if (it.length <= 2048) confirmation = it },
                        label = stringResource(Res.string.recovery_repeat_password),
                        enabled = !busy,
                        fieldModifier = Modifier.semantics { password() },
                        helper = if (confirmation.isNotEmpty() && password != confirmation)
                            stringResource(Res.string.recovery_passwords_differ) else null,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { changePassword(currentChallenge) }),
                    )
                    AuthButton(
                        label = stringResource(Res.string.recovery_set_password),
                        icon = AuthIcon.Confirm,
                        primary = true,
                        loading = busy,
                        onClick = { changePassword(currentChallenge) },
                        enabled = !busy && secondsLeft != 0 && code.length == 6 && validPassword && password == confirmation,
                    )
                }
            }
            if (currentChallenge != null) AuthButton(
                label = stringResource(Res.string.recovery_restart),
                icon = AuthIcon.Reset,
                onClick = { if (!busy) { useKeyboardAction(); clearVerification(); challenge = null } },
                enabled = !busy,
                primary = false,
            )
            issue?.let {
                val message = when (it) {
                    PasswordRecoveryIssue.Invalid -> Res.string.recovery_invalid
                    PasswordRecoveryIssue.RateLimited -> Res.string.recovery_rate_limited
                    PasswordRecoveryIssue.Unavailable -> Res.string.recovery_unavailable
                    PasswordRecoveryIssue.Ended -> Res.string.recovery_device_ended
                }
                AuthFailureNotice(stringResource(message))
            }
        }
    }
}
