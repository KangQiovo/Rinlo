package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.password as passwordSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.session.MIN_REGISTRATION_PASSWORD_LENGTH
import io.github.kangqiovo.rinlo.session.SignupTurnstile
import io.github.kangqiovo.rinlo.session.SignupTurnstileResult
import io.github.kangqiovo.rinlo.session.isValidNewNickname
import io.github.kangqiovo.rinlo.session.isValidVerificationEmail
import io.github.kangqiovo.rinlo.session.isVerificationCode
import io.github.kangqiovo.rinlo.session.normalizeSignInInput
import io.github.kangqiovo.rinlo.session.passwordCodePointCount
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Safe presentation categories. Never pass an exception, server response, or token as UI text. */
enum class LoginError {
    CredentialsRejected,
    AccountLocked,
    AccountDeactivated,
    AccountLoginDisabled,
    NewDevicePaused,
    LoginDenied,
    ServerUnavailable,
    RequestTimeout,
    ConnectionFailed,
    CertificateRejected,
    RateLimited,
    StorageUnavailable,
    RegistrationUnavailable,
    InviteRejected,
    AccountUnavailable,
    InvalidAccount,
    AlreadySaved,
    InvalidNickname,
    NicknameReserved,
    NicknameUnavailable,
    SessionExpired,
    TotpRequired,
    TotpInvalid,
    TrustedRequestUnavailable,
    TrustedRequestPending,
    TrustedVerificationFailed,
    TrustedRestartRequired,
    PasswordRejected,
    RegistrationSignInRequired,
    Unknown,
}

enum class SavedPasswordIssue { Empty, Unavailable }

/**
 * The caller owns the editable values and handles login and registration.
 *
 * The password and invite code stay in transient memory. Clear both when the form closes
 * or a request is submitted. A brief trip to the mail app only masks the draft. Endpoint and account validation,
 * TLS and registration policy belong to the caller.
 */
@Composable
fun LoginScreen(
    userId: String,
    password: String,
    busy: Boolean,
    onUserIdChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onSubmit: () -> Unit,
    error: LoginError? = null,
    modifier: Modifier = Modifier,
    registration: Boolean = false,
    inviteCode: String = "",
    onRegistrationChange: (Boolean) -> Unit = {},
    onInviteCodeChange: (String) -> Unit = {},
    registrationNickname: String = "",
    onRegistrationNicknameChange: (String) -> Unit = {},
    signupEmail: SignupEmailForm = SignupEmailForm(),
    onSignupEmailChange: (String) -> Unit = {},
    onSignupEmailCodeChange: (String) -> Unit = {},
    onSendSignupEmailCode: () -> Unit = {},
    reauthenticating: Boolean = false,
    accountLocked: Boolean = false,
    readingSavedPassword: Boolean = false,
    savedPasswordIssue: SavedPasswordIssue? = null,
    onUseSavedPassword: (() -> Unit)? = null,
    onForgotPassword: (() -> Unit)? = null,
    onCancelAccountAddition: (() -> Unit)? = null,
    onChooseStoredAccount: (() -> Unit)? = null,
    activeForeground: Boolean = true,
    restrictionReason: String? = null,
    adminOnly: Boolean = false,
    registrationAvailable: Boolean = true,
    onSignupTurnstileResult: (SignupTurnstile, SignupTurnstileResult) -> Unit = { _, _ -> },
) {
    val colors = LocalRinloColors.current
    var submitted by remember(registration) { mutableStateOf(false) }
    // Returning from mail restores the signup draft, never an exposed password.
    var passwordVisible by remember(registration, activeForeground) { mutableStateOf(false) }
    val userFocus = remember { FocusRequester() }
    val passwordFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val account = userId.trim()
    val userIssue = when {
        registration && registrationNickname.isBlank() -> stringResource(Res.string.auth_enter_nickname)
        registration && !isValidNewNickname(registrationNickname) -> stringResource(Res.string.auth_nickname_invalid)
        !registration && account.isEmpty() -> stringResource(Res.string.auth_enter_account)
        !registration && !accountLocked && normalizeSignInInput(userId) == null ->
            stringResource(Res.string.auth_account_invalid)
        else -> null
    }
    // Existing passwords are used as entered, independently of the registration policy.
    val passwordIssue = when {
        password.isEmpty() -> stringResource(Res.string.auth_enter_password)
        registration && passwordCodePointCount(password) < MIN_REGISTRATION_PASSWORD_LENGTH ->
            stringResource(Res.string.auth_password_short)
        else -> null
    }
    val emailFocus = remember { FocusRequester() }
    val codeFocus = remember { FocusRequester() }
    val inviteFocus = remember { FocusRequester() }
    val emailIssue = when {
        !registration -> null
        !isValidVerificationEmail(signupEmail.email) -> SignupEmailIssue.InvalidEmail
        signupEmail.verified -> null
        !signupEmail.codeSent -> SignupEmailIssue.RequestCode
        !isVerificationCode(signupEmail.code) -> SignupEmailIssue.CodeRequired
        else -> null
    }
    val canAct = !busy && !readingSavedPassword && (!registration || !signupEmail.sending)
    val submit: () -> Unit = {
        if (canAct && (!registration || signupEmail.turnstile == null)) {
            // A valid submission clears the secret at the host. That is not an empty-field error.
            submitted = userIssue != null || passwordIssue != null || emailIssue != null
            passwordVisible = false
            when {
                userIssue != null -> userFocus.requestFocus()
                passwordIssue != null -> passwordFocus.requestFocus()
                emailIssue == SignupEmailIssue.InvalidEmail || emailIssue == SignupEmailIssue.RequestCode -> emailFocus.requestFocus()
                emailIssue == SignupEmailIssue.CodeRequired -> codeFocus.requestFocus()
                else -> {
                    focusManager.clearFocus(force = true)
                    keyboard?.hide()
                    onSubmit()
                }
            }
        }
    }
    fun changeForm(change: () -> Unit) {
        if (!canAct) return
        passwordVisible = false
        focusManager.clearFocus(force = true)
        keyboard?.hide()
        onPasswordChange("")
        onInviteCodeChange("")
        change()
    }

    LaunchedEffect(busy) {
        if (busy) {
            passwordVisible = false
            focusManager.clearFocus()
            keyboard?.hide()
        }
    }

    AppScaffold(topBar = {}) {
        AuthForm(modifier.fillMaxSize().safeDrawingPadding()) {
            if (!adminOnly) Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                AppSurface(
                    modifier = Modifier.size(56.dp),
                    shape = PanelShape,
                    color = colors.primary,
                ) {
                    AppIcon(RinloBrandMark, modifier = Modifier.fillMaxSize(), tint = colors.onPrimary)
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    AppText(
                        text = "Rinlo",
                        style = RinloType.display,
                        modifier = Modifier.semantics { heading() },
                    )
                    AppText(
                        text = stringResource(Res.string.auth_private_messaging),
                        style = RinloType.detail,
                        color = colors.muted,
                    )
                }
            }
            if (adminOnly) {
                AppText(stringResource(Res.string.update_admin_login_detail), style = RinloType.body, color = colors.muted)
            } else AppText(
                text = if (registration) stringResource(Res.string.auth_create_account) else stringResource(Res.string.auth_sign_in),
                style = RinloType.title,
                modifier = Modifier.semantics { heading() },
            )
            if (registration) {
                AppText(
                    stringResource(if (onCancelAccountAddition != null) Res.string.account_switch_registration_intro
                        else Res.string.auth_registration_intro),
                    style = RinloType.body, color = colors.muted,
                )
            }
            if (registration) {
                AppField(
                    value = registrationNickname,
                    onValueChange = { if (!busy) onRegistrationNicknameChange(it) },
                    label = stringResource(Res.string.auth_nickname_required),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    fieldModifier = Modifier.focusRequester(userFocus),
                    helper = userIssue?.takeIf { submitted } ?: stringResource(Res.string.nickname_hint),
                    invalid = submitted && userIssue != null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { if (!busy) passwordFocus.requestFocus() }),
                )
            } else {
                AppField(
                    value = if (accountLocked) defaultServerIdentifierLabel(userId) else userId,
                    onValueChange = { if (!busy) onUserIdChange(it) },
                    label = stringResource(if (accountLocked) Res.string.account else Res.string.auth_uid_or_email),
                    modifier = Modifier.fillMaxWidth(),
                    fieldModifier = Modifier.focusRequester(userFocus),
                    enabled = !busy && !accountLocked,
                    helper = userIssue?.takeIf { submitted },
                    invalid = submitted && userIssue != null,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Next,
                    ),
                    keyboardActions = KeyboardActions(onNext = { if (!busy) passwordFocus.requestFocus() }),
                )
            }
            AppField(
                value = password,
                onValueChange = {
                    if (it.isEmpty()) passwordVisible = false
                    if (!busy) onPasswordChange(it)
                },
                label = stringResource(Res.string.auth_password),
                modifier = Modifier.fillMaxWidth(),
                fieldModifier = Modifier.focusRequester(passwordFocus)
                    .onFocusChanged { if (!it.isFocused) passwordVisible = false }
                    .semantics { passwordSemantics() },
                enabled = !busy,
                helper = if (submitted && passwordIssue != null) passwordIssue else {
                    if (registration) stringResource(Res.string.auth_password_hint) else null
                },
                invalid = submitted && passwordIssue != null,
                trailing = {
                    PasswordVisibilityButton(
                        visible = passwordVisible && !busy,
                        enabled = canAct && password.isNotEmpty(),
                    ) {
                        passwordFocus.requestFocus()
                        passwordVisible = !passwordVisible
                    }
                },
                visualTransformation = if (passwordVisible && !busy) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Password,
                    imeAction = if (registration) ImeAction.Next else ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onNext = { if (!busy && registration) emailFocus.requestFocus() },
                    onDone = { submit() },
                ),
            )
            if (registration) {
                SignupEmailFields(
                    state = signupEmail,
                    issue = signupEmail.issue ?: emailIssue.takeIf {
                        submitted && signupEmail.turnstile == null && !signupEmail.sending
                    },
                    busy = busy,
                    emailFocus = emailFocus,
                    codeFocus = codeFocus,
                    onEmailChange = onSignupEmailChange,
                    onCodeChange = onSignupEmailCodeChange,
                    activeForeground = activeForeground,
                    onTurnstileResult = onSignupTurnstileResult,
                    onSend = {
                        passwordVisible = false
                        focusManager.clearFocus(force = true)
                        keyboard?.hide()
                        onSendSignupEmailCode()
                    },
                    onNext = { if (!busy) inviteFocus.requestFocus() },
                )
                AppField(
                    value = inviteCode,
                    onValueChange = { if (!busy) onInviteCodeChange(it) },
                    label = stringResource(Res.string.auth_invite_optional),
                    modifier = Modifier.fillMaxWidth(),
                    fieldModifier = Modifier.focusRequester(inviteFocus).semantics { passwordSemantics() },
                    enabled = !busy,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
            }
            if (error != null && !busy) {
                AuthFailureNotice(stringResource(error.safeMessageResource()), loginRestriction(error, restrictionReason))
                // accountLocked only makes the identifier read-only during reauthentication.
                // Only the gateway's explicit ban response permits offering an appeal.
                if (!registration && error == LoginError.AccountLocked) {
                    AccountAppealEntry(userId)
                }
            }
            AuthButton(
                label = stringResource(when {
                    registration && busy -> Res.string.auth_registering
                    registration -> Res.string.auth_register
                    busy -> Res.string.auth_signing_in
                    error == LoginError.RequestTimeout || error == LoginError.ConnectionFailed -> Res.string.auth_try_again
                    else -> Res.string.auth_sign_in
                }),
                icon = if (registration) AuthIcon.CreateAccount else AuthIcon.SignIn,
                onClick = submit,
                primary = true,
                loading = busy,
                enabled = canAct && (!registration || signupEmail.turnstile == null),
            )
            if (!registration && onUseSavedPassword != null) {
                AuthButton(
                    label = stringResource(Res.string.auth_use_saved_password),
                    icon = AuthIcon.SavedPassword,
                    onClick = {
                        passwordVisible = false
                        focusManager.clearFocus()
                        keyboard?.hide()
                        onUseSavedPassword()
                    },
                    enabled = canAct,
                    loading = readingSavedPassword,
                )
                if (savedPasswordIssue != null) {
                    AppText(
                        text = stringResource(
                            when (savedPasswordIssue) {
                                SavedPasswordIssue.Empty -> Res.string.auth_no_saved_password
                                SavedPasswordIssue.Unavailable -> Res.string.auth_saved_password_unavailable
                            },
                        ),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = RinloType.detail,
                        color = colors.muted,
                    )
                }
            }
            if (!registration && onForgotPassword != null) {
                AuthButton(
                    label = stringResource(Res.string.recovery_title),
                    icon = AuthIcon.Reset,
                    enabled = canAct,
                    onClick = { changeForm(onForgotPassword) },
                )
            }
            if (!registration && onChooseStoredAccount != null) {
                AuthButton(
                    label = stringResource(Res.string.account_switch_title),
                    icon = AuthIcon.SwitchAccount,
                    enabled = canAct,
                    onClick = { changeForm(onChooseStoredAccount) },
                )
            }
            when {
                registration -> AuthButton(
                    label = stringResource(Res.string.auth_back_to_sign_in),
                    icon = AuthIcon.Back,
                    onClick = { changeForm { onRegistrationChange(false) } },
                    enabled = canAct,
                )
                reauthenticating || accountLocked || adminOnly || !registrationAvailable -> Unit
                else -> AuthButton(
                    label = stringResource(if (onCancelAccountAddition != null) Res.string.account_switch_register
                        else Res.string.auth_create_account),
                    icon = AuthIcon.CreateAccount,
                    onClick = { changeForm { onRegistrationChange(true) } },
                    enabled = canAct,
                )
            }
            if (onCancelAccountAddition != null) {
                AuthButton(
                    label = stringResource(Res.string.account_switch_cancel_add),
                    icon = AuthIcon.SwitchAccount,
                    onClick = { changeForm(onCancelAccountAddition) },
                    enabled = canAct,
                )
            }
        }
    }
}

@Composable
fun RegistrationCompleteDialog(
    account: String?,
    rank: Long?,
    onCopy: () -> Unit,
    onContinue: () -> Unit,
    acknowledgementFailed: Boolean = false,
) {
    val registration = account?.let { defaultServerIdentifierLabel(it) to rank }
    var previous by remember { mutableStateOf(registration) }
    if (registration != null) androidx.compose.runtime.SideEffect { previous = registration }
    val (visible, confirmedRank) = registration ?: previous ?: return
    RinloDialog(
        show = account != null,
        title = stringResource(Res.string.auth_registration_complete),
        summary = stringResource(Res.string.auth_keep_account_number),
        onDismiss = onContinue,
        scrollContent = true,
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AppText(stringResource(Res.string.auth_registered_account, visible), style = RinloType.title)
            if (confirmedRank != null) {
                AppText(stringResource(Res.string.auth_registration_rank, confirmedRank), style = RinloType.detail)
            }
            if (acknowledgementFailed) {
                AuthFailureNotice(stringResource(Res.string.auth_storage_failed))
            }
            RinloDialogAction(stringResource(Res.string.home_copy_account), onCopy, modifier = Modifier.fillMaxWidth())
            RinloDialogAction(stringResource(Res.string.auth_continue), onContinue, primary = true,
                modifier = Modifier.fillMaxWidth())
        }
    }
}

internal fun LoginError.safeMessageResource(): StringResource = when (this) {
    LoginError.CredentialsRejected -> Res.string.auth_credentials_rejected
    LoginError.AccountLocked -> Res.string.auth_account_locked
    LoginError.AccountDeactivated -> Res.string.auth_account_deactivated
    LoginError.AccountLoginDisabled -> Res.string.auth_account_login_disabled
    LoginError.NewDevicePaused -> Res.string.auth_new_device_paused
    LoginError.LoginDenied -> Res.string.auth_login_denied
    LoginError.ServerUnavailable -> Res.string.auth_login_server_unavailable
    LoginError.RequestTimeout -> Res.string.auth_login_timeout
    LoginError.ConnectionFailed -> Res.string.auth_connection_failed
    LoginError.CertificateRejected -> Res.string.auth_certificate_rejected
    LoginError.RateLimited -> Res.string.auth_rate_limited
    LoginError.StorageUnavailable -> Res.string.auth_storage_failed
    LoginError.RegistrationUnavailable -> Res.string.auth_registration_unavailable
    LoginError.InviteRejected -> Res.string.auth_invite_rejected
    LoginError.AccountUnavailable -> Res.string.auth_account_unavailable
    LoginError.InvalidAccount -> Res.string.auth_account_invalid
    LoginError.AlreadySaved -> Res.string.auth_account_saved
    LoginError.InvalidNickname -> Res.string.auth_nickname_invalid
    LoginError.NicknameReserved -> Res.string.auth_nickname_reserved
    LoginError.NicknameUnavailable -> Res.string.auth_nickname_unavailable
    LoginError.SessionExpired -> Res.string.auth_session_expired
    LoginError.TotpRequired -> Res.string.auth_second_factor_hint
    LoginError.TotpInvalid -> Res.string.auth_second_factor_invalid
    LoginError.TrustedRequestUnavailable -> Res.string.auth_trusted_device_unavailable
    LoginError.TrustedRequestPending -> Res.string.auth_trusted_device_pending
    LoginError.TrustedVerificationFailed -> Res.string.auth_trusted_device_verification_failed
    LoginError.TrustedRestartRequired -> Res.string.auth_trusted_restart_required
    LoginError.PasswordRejected -> Res.string.auth_password_rejected
    LoginError.RegistrationSignInRequired -> Res.string.auth_registration_sign_in
    LoginError.Unknown -> Res.string.auth_unknown_error
}

@Composable
internal fun loginRestriction(error: LoginError?, reason: String?): String? =
    if (!reason.isNullOrBlank() && (error == LoginError.AccountLocked || error == LoginError.AccountDeactivated)) {
        stringResource(Res.string.client_restriction, reason)
    } else null
