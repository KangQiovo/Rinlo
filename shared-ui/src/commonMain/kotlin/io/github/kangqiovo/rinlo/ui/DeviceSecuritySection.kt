package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.session.CurrentDeviceTrust
import io.github.kangqiovo.rinlo.session.isValidVerificationEmail
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

enum class DeviceSecurityIssue { Rejected, RateLimited, Timeout, Unavailable, InvalidRecoveryKey }

enum class SystemPasswordFeedback { Saved, Cancelled, Rejected, RateLimited, Timeout, Unavailable, EmailMismatch, EmailUnavailable, NoRecoveryKey }

data class DeviceTrustState(
    val status: CurrentDeviceTrust? = null,
    val busy: Boolean = false,
    val issue: DeviceSecurityIssue? = null,
    val usesPhrase: Boolean = false,
)

private enum class DeviceSecurityPrompt { SavePassword, ManagedSetup, ManualSetup, ManagedRestore, ManualRestore, PhraseSetup, PhraseRestore }

/** Login approval, the system password manager and encrypted backups are independent. */
@Composable
fun DeviceSecuritySection(
    trust: DeviceTrustState,
    savedPassword: Boolean,
    savingPassword: Boolean,
    saveFeedback: SystemPasswordFeedback?,
    saveEmailInput: String?,
    onSaveEmailInput: (String) -> Unit,
    passwordInput: String,
    recoveryInput: String,
    generatedRecoveryKey: CharArray?,
    onPasswordInput: (String) -> Unit,
    onRecoveryInput: (String) -> Unit,
    onClearSecrets: () -> Unit,
    onSavePassword: ((CharArray) -> Unit)?,
    onGenerateRecoveryKey: () -> Boolean,
    onInitializeTrust: (CharArray, CharArray) -> Unit,
    onVerifyTrust: (CharArray) -> Unit,
    onDismissFeedback: () -> Unit,
    onOpenAuthenticator: (() -> Unit)? = null,
    onInitializeManagedTrust: ((CharArray) -> Unit)? = null,
    onRestoreManagedTrust: (() -> Unit)? = null,
    managingRecovery: Boolean = false,
    managedRecoveryFeedback: SystemPasswordFeedback? = null,
    onOpenTrustedApproval: (() -> Unit)? = null,
    onTransferHistory: (() -> Unit)? = null,
    onUseBackupPhrase: ((CharArray, CharArray?) -> Unit)? = null,
    onCheckBackup: (() -> Unit)? = null,
    clearEntryGeneration: Int = 0,
    loginApproval: TrustedDeviceApprovalUiState = TrustedDeviceApprovalUiState(),
    onVerifyDevice: ((TrustedDeviceApprovalAction) -> Unit)? = null,
) {
    var prompt by remember { mutableStateOf<DeviceSecurityPrompt?>(null) }
    var otherMethods by remember(trust.status) { mutableStateOf(false) }
    var recoverySaved by remember(prompt) { mutableStateOf(false) }
    val colors = LocalRinloColors.current
    val trustStatus = stringResource(
        when (trust.status) {
            CurrentDeviceTrust.VERIFIED -> Res.string.device_trust_verified
            CurrentDeviceTrust.SETUP_REQUIRED -> Res.string.device_trust_setup_needed
            CurrentDeviceTrust.RECOVERY_REQUIRED -> Res.string.device_trust_recovery_needed
            CurrentDeviceTrust.UNAVAILABLE -> Res.string.device_trust_unavailable
            null -> Res.string.device_trust_loading
        },
    )
    fun close() {
        prompt = null
        onClearSecrets()
        onDismissFeedback()
    }
    fun showManualSetup() {
        if (onGenerateRecoveryKey()) prompt = DeviceSecurityPrompt.ManualSetup
    }
    LaunchedEffect(saveFeedback, trust.status, generatedRecoveryKey) {
        val required = when (prompt) {
            DeviceSecurityPrompt.PhraseSetup, DeviceSecurityPrompt.ManagedSetup,
            DeviceSecurityPrompt.ManualSetup -> CurrentDeviceTrust.SETUP_REQUIRED
            DeviceSecurityPrompt.PhraseRestore, DeviceSecurityPrompt.ManagedRestore,
            DeviceSecurityPrompt.ManualRestore -> CurrentDeviceTrust.RECOVERY_REQUIRED
            else -> null
        }
        if (required != null && trust.status != required) {
            // An interrupted write needs a read-only retry, not another submission.
            // Preserve timeout feedback on the device page after discarding the inputs.
            prompt = null
            onClearSecrets()
            return@LaunchedEffect
        }
        when (prompt) {
            DeviceSecurityPrompt.SavePassword -> if (saveFeedback == SystemPasswordFeedback.Saved ||
                saveFeedback == SystemPasswordFeedback.Cancelled
            ) close()
            DeviceSecurityPrompt.ManualSetup -> if (generatedRecoveryKey == null) close()
            else -> Unit
        }
    }
    DisposableEffect(Unit) { onDispose { onClearSecrets() } }
    val actionPending = trust.busy || savingPassword || managingRecovery || loginApproval.busy
    val canRestore = trust.status == CurrentDeviceTrust.RECOVERY_REQUIRED
    val canSetUp = trust.status == CurrentDeviceTrust.SETUP_REQUIRED
    val verification = loginApproval.verificationAction
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (onVerifyDevice != null && verification != null) {
                AppButton(
                    label = stringResource(Res.string.device_trust_action),
                    onClick = {
                        onClearSecrets()
                        onDismissFeedback()
                        // Replace opens a dedicated confirmation with the old binding still intact.
                        onVerifyDevice(verification)
                    },
                    enabled = !actionPending, primary = true, compact = true,
                )
            }
            if (onSavePassword != null) {
                AppButton(
                    label = stringResource(Res.string.device_password_save_short),
                    onClick = {
                        onClearSecrets()
                        onDismissFeedback()
                        prompt = DeviceSecurityPrompt.SavePassword
                    },
                    enabled = !actionPending,
                    primary = false,
                    compact = true,
                )
            }
            if (onOpenAuthenticator != null) {
                AppButton(
                    label = stringResource(Res.string.device_open_authenticator),
                    onClick = onOpenAuthenticator,
                    enabled = !actionPending,
                    primary = false,
                    compact = true,
                )
            }
        }
        if (savedPassword) {
            AppText(stringResource(Res.string.device_password_saved), style = RinloType.detail, color = colors.muted)
        }
        if (onOpenTrustedApproval != null) {
            AppCard {
                SettingsRow(
                    title = stringResource(Res.string.trusted_approval_title),
                    summary = stringResource(when (loginApproval.status) {
                        TrustedDeviceApprovalStatus.ActiveHere -> Res.string.trusted_approval_active_here
                        TrustedDeviceApprovalStatus.ActiveElsewhere -> Res.string.trusted_approval_active_elsewhere
                        TrustedDeviceApprovalStatus.RecoveryRequired -> Res.string.trusted_approval_recovery_required
                        TrustedDeviceApprovalStatus.Ready -> Res.string.device_trust_password_hint
                        TrustedDeviceApprovalStatus.Unavailable -> Res.string.trusted_approval_unavailable
                    }),
                    icon = SettingsIcon.DEVICES,
                    enabled = !actionPending,
                    onClick = onOpenTrustedApproval,
                )
            }
        }
        AppSectionTitle(stringResource(Res.string.device_history_section))
        AppText(trustStatus, style = RinloType.detail, color = colors.muted,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (trust.status == CurrentDeviceTrust.UNAVAILABLE && onCheckBackup != null) {
            AppButton(stringResource(Res.string.host_retry), onCheckBackup, enabled = !actionPending,
                primary = false, compact = true)
        }
        if (canRestore || canSetUp) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (canRestore && onTransferHistory != null) {
                    AppButton(stringResource(Res.string.history_transfer_action), onClick = onTransferHistory,
                        enabled = !actionPending, primary = true, compact = true)
                }
                val phrase = onUseBackupPhrase != null && (canSetUp || trust.usesPhrase)
                if (phrase) {
                    AppButton(stringResource(if (canSetUp) Res.string.history_phrase_setup else Res.string.history_phrase_restore),
                        onClick = {
                            onClearSecrets()
                            onDismissFeedback()
                            prompt = if (canSetUp) DeviceSecurityPrompt.PhraseSetup else DeviceSecurityPrompt.PhraseRestore
                        }, enabled = !actionPending, primary = canSetUp, compact = true)
                }
                val hasDefault = phrase || canRestore && onTransferHistory != null
                if (hasDefault) {
                    AppButton(stringResource(if (otherMethods) Res.string.history_less_methods else Res.string.history_more_methods),
                        onClick = { otherMethods = !otherMethods }, enabled = !actionPending, primary = false, compact = true)
                }
                if ((otherMethods || !hasDefault) && (canSetUp || onRestoreManagedTrust != null)) {
                    AppButton(
                        label = stringResource(if (canSetUp) Res.string.device_trust_setup else Res.string.device_trust_verify),
                        onClick = {
                            onClearSecrets()
                            onDismissFeedback()
                            when {
                                canSetUp && onInitializeManagedTrust != null -> prompt = DeviceSecurityPrompt.ManagedSetup
                                canSetUp -> showManualSetup()
                                else -> prompt = DeviceSecurityPrompt.ManagedRestore
                            }
                        },
                        enabled = !actionPending, primary = false, compact = true,
                    )
                }
                if ((otherMethods || !hasDefault) && canRestore && onRestoreManagedTrust == null) {
                    AppButton(stringResource(Res.string.device_trust_manual_restore),
                        onClick = {
                            onClearSecrets()
                            onDismissFeedback()
                            prompt = DeviceSecurityPrompt.ManualRestore
                        }, enabled = !actionPending, primary = false, compact = true)
                }
            }
        }
    }
    if (prompt == null && trust.issue != null && !trust.busy) {
        // A timed-out setup may already have reached the server. The only
        // safe retry here is the same status read as on the underlying page.
        OperationIssueDialog(
            trust.issue.message(), onDismiss = onDismissFeedback, secure = true,
            retry = onCheckBackup.takeIf { trust.status == CurrentDeviceTrust.UNAVAILABLE && !actionPending },
        )
    }
    val visiblePrompt = prompt
    val busy = if (visiblePrompt == DeviceSecurityPrompt.SavePassword) savingPassword else trust.busy || managingRecovery
    val settingPhrase = visiblePrompt == DeviceSecurityPrompt.PhraseSetup
    if (settingPhrase || visiblePrompt == DeviceSecurityPrompt.PhraseRestore) {
        BackupPhraseDialog(
            setup = settingPhrase, busy = busy, issue = trust.issue, dismiss = ::close,
            clearEntryGeneration = clearEntryGeneration,
            clearIssue = onDismissFeedback,
            submit = checkNotNull(onUseBackupPhrase),
        )
        return
    }
    val failure = when (visiblePrompt) {
        DeviceSecurityPrompt.SavePassword -> when (saveFeedback) {
            SystemPasswordFeedback.Rejected -> stringResource(Res.string.devices_password_wrong)
            SystemPasswordFeedback.EmailMismatch -> stringResource(Res.string.device_password_email_mismatch)
            SystemPasswordFeedback.EmailUnavailable -> stringResource(Res.string.friend_email_unavailable)
            SystemPasswordFeedback.Timeout -> stringResource(Res.string.devices_request_timeout)
            SystemPasswordFeedback.RateLimited -> stringResource(Res.string.auth_rate_limited)
            SystemPasswordFeedback.Unavailable -> stringResource(Res.string.device_password_save_failed)
            else -> null
        }
        DeviceSecurityPrompt.ManagedSetup, DeviceSecurityPrompt.ManagedRestore -> when (managedRecoveryFeedback) {
            SystemPasswordFeedback.Cancelled -> stringResource(Res.string.device_recovery_manager_cancelled)
            SystemPasswordFeedback.NoRecoveryKey -> stringResource(Res.string.device_recovery_key_missing)
            SystemPasswordFeedback.Timeout -> stringResource(Res.string.devices_request_timeout)
            SystemPasswordFeedback.Rejected -> stringResource(if (visiblePrompt == DeviceSecurityPrompt.ManagedSetup) {
                Res.string.devices_password_wrong
            } else Res.string.device_recovery_key_rejected)
            SystemPasswordFeedback.RateLimited -> stringResource(Res.string.auth_rate_limited)
            SystemPasswordFeedback.Unavailable -> stringResource(Res.string.device_recovery_manager_failed)
            else -> trust.issue?.message()
        }
        else -> trust.issue?.message()
    }
    val title = when (visiblePrompt) {
        DeviceSecurityPrompt.SavePassword -> stringResource(Res.string.device_password_save)
        DeviceSecurityPrompt.ManagedSetup, DeviceSecurityPrompt.ManualSetup -> stringResource(Res.string.device_trust_setup)
        DeviceSecurityPrompt.ManagedRestore -> stringResource(Res.string.history_recovery_title)
        DeviceSecurityPrompt.ManualRestore -> stringResource(Res.string.device_trust_manual_restore)
        DeviceSecurityPrompt.PhraseSetup, DeviceSecurityPrompt.PhraseRestore, null -> null
    }
    val summary = when (visiblePrompt) {
        DeviceSecurityPrompt.SavePassword -> stringResource(
            if (saveEmailInput != null) Res.string.device_password_email_help else Res.string.device_password_save_help,
        )
        DeviceSecurityPrompt.ManagedSetup -> stringResource(Res.string.device_trust_managed_setup_help)
        DeviceSecurityPrompt.ManagedRestore -> stringResource(Res.string.device_trust_managed_restore_help)
        DeviceSecurityPrompt.ManualSetup -> stringResource(Res.string.device_trust_setup_help)
        DeviceSecurityPrompt.ManualRestore -> stringResource(Res.string.device_trust_verify_help)
        DeviceSecurityPrompt.PhraseSetup, DeviceSecurityPrompt.PhraseRestore, null -> null
    }
    RinloDialog(show = visiblePrompt != null, onDismiss = { if (!busy) close() }, secure = true, title = title, summary = summary) {
        if (visiblePrompt == null) return@RinloDialog
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (visiblePrompt == DeviceSecurityPrompt.ManualSetup && generatedRecoveryKey != null) {
                AppText(generatedRecoveryKey.concatToString(), style = RinloType.body, modifier = Modifier.clearAndSetSemantics {})
                AppSwitchItem(
                    title = stringResource(Res.string.device_trust_key_saved),
                    summary = stringResource(Res.string.device_trust_key_saved_hint),
                    checked = recoverySaved,
                    onCheckedChange = { if (!busy) recoverySaved = it },
                )
            }
            val enteringRecovery = visiblePrompt == DeviceSecurityPrompt.ManualRestore
            if (visiblePrompt == DeviceSecurityPrompt.SavePassword && saveEmailInput != null) {
                AppField(
                    value = saveEmailInput,
                    onValueChange = {
                        if (it.length <= 320 && it.none(Char::isISOControl)) {
                            onSaveEmailInput(it)
                            if (saveFeedback != null) onDismissFeedback()
                        }
                    },
                    label = stringResource(Res.string.friend_email),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    invalid = saveFeedback == SystemPasswordFeedback.EmailMismatch,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false),
                )
            }
            if (visiblePrompt != DeviceSecurityPrompt.ManagedRestore) {
                AppField(
                    value = if (enteringRecovery) recoveryInput else passwordInput,
                    onValueChange = if (enteringRecovery) onRecoveryInput else onPasswordInput,
                    label = stringResource(if (enteringRecovery) Res.string.device_trust_key else Res.string.auth_password),
                    modifier = Modifier.fillMaxWidth(),
                    fieldModifier = Modifier.semantics { password() },
                    enabled = !busy,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
            }
            if (failure != null) {
                AppText(
                    text = failure,
                    style = RinloType.detail,
                    color = colors.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            val canSubmit = when (visiblePrompt) {
                DeviceSecurityPrompt.SavePassword -> passwordInput.isNotEmpty() && onSavePassword != null &&
                    (saveEmailInput == null || isValidVerificationEmail(saveEmailInput))
                DeviceSecurityPrompt.ManagedSetup -> onInitializeManagedTrust != null && passwordInput.isNotEmpty()
                DeviceSecurityPrompt.ManagedRestore -> onRestoreManagedTrust != null
                DeviceSecurityPrompt.ManualSetup -> generatedRecoveryKey != null && recoverySaved && passwordInput.isNotEmpty()
                DeviceSecurityPrompt.ManualRestore -> recoveryInput.isNotBlank()
                DeviceSecurityPrompt.PhraseSetup, DeviceSecurityPrompt.PhraseRestore -> false
            }
            RinloDialogAction(
                label = stringResource(when {
                    busy -> Res.string.device_security_working
                    visiblePrompt == DeviceSecurityPrompt.ManagedRestore -> Res.string.device_trust_choose_saved_key
                    else -> Res.string.device_security_confirm
                }),
                onClick = {
                    if (canSubmit && !busy) {
                        when (visiblePrompt) {
                            DeviceSecurityPrompt.SavePassword -> onSavePassword?.invoke(passwordInput.toCharArray())
                            DeviceSecurityPrompt.ManagedSetup -> onInitializeManagedTrust?.invoke(passwordInput.toCharArray())
                            DeviceSecurityPrompt.ManagedRestore -> onRestoreManagedTrust?.invoke()
                            DeviceSecurityPrompt.ManualSetup -> generatedRecoveryKey?.let {
                                onInitializeTrust(it.copyOf(), passwordInput.toCharArray())
                            }
                            DeviceSecurityPrompt.ManualRestore -> onVerifyTrust(recoveryInput.trim().toCharArray())
                            DeviceSecurityPrompt.PhraseSetup, DeviceSecurityPrompt.PhraseRestore -> Unit
                        }
                        onPasswordInput("")
                        onRecoveryInput("")
                    }
                },
                enabled = canSubmit && !busy,
                primary = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (visiblePrompt == DeviceSecurityPrompt.ManagedRestore ||
                visiblePrompt == DeviceSecurityPrompt.ManagedSetup && managedRecoveryFeedback == SystemPasswordFeedback.Unavailable
            ) {
                RinloDialogAction(
                    stringResource(if (visiblePrompt == DeviceSecurityPrompt.ManagedSetup) Res.string.device_trust_manual_setup else Res.string.device_trust_manual_restore),
                    onClick = {
                        onClearSecrets()
                        onDismissFeedback()
                        if (visiblePrompt == DeviceSecurityPrompt.ManagedSetup) showManualSetup()
                        else prompt = DeviceSecurityPrompt.ManualRestore
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            RinloDialogAction(
                label = stringResource(Res.string.nickname_cancel),
                onClick = ::close,
                enabled = !busy,
                primary = false,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Same secure entry as Devices, accessible directly from the inbox or cloud storage. */
@Composable
fun HistoryPhraseRestoreDialog(
    trust: DeviceTrustState, clearEntryGeneration: Int, dismiss: () -> Unit, clearIssue: () -> Unit,
    submit: (CharArray) -> Unit,
) {
    if (trust.status == CurrentDeviceTrust.VERIFIED) {
        RinloDialog(show = true, secure = true, placement = DialogPlacement.Center, onDismiss = dismiss,
            title = stringResource(Res.string.history_recovery_title),
            summary = stringResource(Res.string.history_transfer_finished)) {
            RinloDialogAction(stringResource(Res.string.history_transfer_close), dismiss,
                primary = true, modifier = Modifier.fillMaxWidth())
        }
    } else if (trust.status == CurrentDeviceTrust.RECOVERY_REQUIRED && trust.usesPhrase) {
        BackupPhraseDialog(setup = false, busy = trust.busy, issue = trust.issue, dismiss = dismiss,
            clearIssue = clearIssue, submit = { phrase, _ -> submit(phrase) }, clearEntryGeneration = clearEntryGeneration)
    } else {
        LaunchedEffect(Unit) { dismiss() }
    }
}

// Kept out of saved state, credential providers and the login form. Only the password
// is submitted to account verification. The independent phrase stays inside the SDK.
@Composable
private fun BackupPhraseDialog(
    setup: Boolean, busy: Boolean, issue: DeviceSecurityIssue?, dismiss: () -> Unit,
    clearIssue: () -> Unit, submit: (CharArray, CharArray?) -> Unit, clearEntryGeneration: Int,
) {
    var phrase by remember(setup, clearEntryGeneration) { mutableStateOf("") }
    var confirmation by remember(setup, clearEntryGeneration) { mutableStateOf("") }
    var password by remember(setup, clearEntryGeneration) { mutableStateOf("") }
    val error = when {
        issue == DeviceSecurityIssue.InvalidRecoveryKey -> stringResource(Res.string.history_phrase_rejected)
        issue != null -> issue.message()
        setup && phrase.isNotEmpty() && phrase == password -> stringResource(Res.string.history_phrase_different)
        setup && confirmation.isNotEmpty() && confirmation != phrase -> stringResource(Res.string.history_phrase_repeat_error)
        else -> null
    }
    val valid = phrase.isNotBlank() && (!setup ||
        (password.isNotEmpty() && phrase != password && phrase.length >= 12 && phrase == confirmation))
    RinloDialog(show = true, secure = true, onDismiss = { if (!busy) dismiss() },
        placement = DialogPlacement.Center, scrollContent = true,
        title = stringResource(if (setup) Res.string.history_phrase_setup else Res.string.history_phrase_restore),
        summary = stringResource(if (setup) Res.string.history_phrase_setup_help else Res.string.history_phrase_help),
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            @Composable
            fun secret(label: String, value: String, limit: Int = 256, update: (String) -> Unit) {
                AppField(
                    value = value, label = label, modifier = Modifier.fillMaxWidth(), enabled = !busy,
                    onValueChange = {
                        if (it.length <= limit && it.none(Char::isISOControl)) {
                            update(it)
                            if (issue != null) clearIssue()
                        }
                    },
                    fieldModifier = Modifier.semantics { password() },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                )
            }
            if (setup) secret(stringResource(Res.string.auth_password), password, 1024) { password = it }
            secret(stringResource(Res.string.history_phrase_label), phrase) { phrase = it }
            if (setup) secret(stringResource(Res.string.history_phrase_repeat), confirmation) { confirmation = it }
            if (error != null) AppText(error, style = RinloType.detail, color = LocalRinloColors.current.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            RinloDialogAction(stringResource(if (busy) Res.string.device_security_working else Res.string.device_security_confirm),
                onClick = {
                    if (valid && !busy) {
                        submit(phrase.toCharArray(), if (setup) password.toCharArray() else null)
                        phrase = ""
                        password = ""
                        confirmation = ""
                    }
                }, enabled = valid && !busy, primary = true, modifier = Modifier.fillMaxWidth())
            RinloDialogAction(stringResource(Res.string.nickname_cancel), dismiss,
                enabled = !busy, primary = false, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun DeviceSecurityIssue.message(): String = stringResource(
    when (this) {
        DeviceSecurityIssue.Rejected -> Res.string.device_trust_verification_rejected
        DeviceSecurityIssue.InvalidRecoveryKey -> Res.string.device_recovery_key_rejected
        DeviceSecurityIssue.RateLimited -> Res.string.auth_rate_limited
        DeviceSecurityIssue.Timeout -> Res.string.devices_request_timeout
        DeviceSecurityIssue.Unavailable -> Res.string.device_trust_verification_failed
    },
)

@Composable
internal expect fun SecureDeviceDialog(onDismiss: () -> Unit, content: @Composable () -> Unit)
