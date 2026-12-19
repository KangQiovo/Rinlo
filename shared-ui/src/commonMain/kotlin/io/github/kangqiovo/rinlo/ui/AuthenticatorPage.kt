package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

data class AuthenticatorActions(
    val status: suspend () -> Boolean,
    val begin: suspend (CharArray) -> CharArray,
    val enable: suspend (CharArray) -> List<CharArray>,
    val disable: suspend (CharArray, CharArray) -> Unit,
    val copySensitive: (String) -> Unit,
)

enum class AuthenticatorIssue { Password, Code, RateLimited, Timeout, Unavailable }
class AuthenticatorFailure(val issue: AuthenticatorIssue) : IllegalStateException()

private enum class AuthenticatorDialog { Begin, SetUp, Recovery, Disable }
private enum class RecoveryStep { Offer, Codes, ConfirmSkip }

@Composable
internal fun AuthenticatorPage(
    actions: AuthenticatorActions,
    accountId: String,
    clearEntryGeneration: Int,
    topPadding: Dp,
) {
    val colors = LocalRinloColors.current
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<AuthenticatorIssue?>(null) }
    var dialog by remember { mutableStateOf<AuthenticatorDialog?>(null) }
    var setupSecret by remember { mutableStateOf<CharArray?>(null) }
    var recoveryCodes by remember { mutableStateOf(emptyList<CharArray>()) }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var copied by remember { mutableStateOf(false) }
    var showManualSetup by remember(dialog) { mutableStateOf(false) }
    var recoveryStep by remember(dialog, clearEntryGeneration) { mutableStateOf(RecoveryStep.Offer) }

    fun clear(leaveDialog: Boolean = true) {
        password = ""
        code = ""
        copied = false
        setupSecret?.fill('\u0000')
        setupSecret = null
        recoveryCodes.forEach { it.fill('\u0000') }
        recoveryCodes = emptyList()
        if (leaveDialog) dialog = null
    }

    fun operation(refresh: Boolean = false, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        refreshing = refresh
        issue = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: AuthenticatorFailure) {
                issue = failure.issue
                // An unacknowledged write may already have reached the server. Read status
                // again before offering another change instead of replaying the user's code.
                if (issue == AuthenticatorIssue.Timeout && dialog != null) {
                    clear()
                    enabled = null
                }
            } catch (_: Exception) {
                issue = AuthenticatorIssue.Unavailable
            } finally {
                busy = false
                refreshing = false
            }
        }
    }

    fun submit(current: AuthenticatorDialog) {
        if (busy) return
        val secret = password.toCharArray()
        val factor = code.trim().toCharArray()
        password = ""
        code = ""
        copied = false
        operation {
            try {
                when (current) {
                    AuthenticatorDialog.Begin -> {
                        setupSecret = actions.begin(secret)
                        dialog = AuthenticatorDialog.SetUp
                    }
                    AuthenticatorDialog.SetUp -> {
                        recoveryCodes = actions.enable(factor)
                        setupSecret?.fill('\u0000')
                        setupSecret = null
                        enabled = true
                        dialog = AuthenticatorDialog.Recovery
                    }
                    AuthenticatorDialog.Disable -> {
                        actions.disable(secret, factor)
                        enabled = false
                        clear()
                    }
                    AuthenticatorDialog.Recovery -> Unit
                }
            } finally {
                secret.fill('\u0000')
                factor.fill('\u0000')
            }
        }
    }

    var readAttempt by remember { mutableIntStateOf(0) }
    fun checkStatus(refresh: Boolean = false) = operation(refresh) {
        readAttempt++
        enabled = actions.status()
    }
    LaunchedEffect(Unit) { checkStatus() }
    LaunchedEffect(clearEntryGeneration) {
        password = ""
        code = ""
        copied = false
        showManualSetup = false
    }
    DisposableEffect(Unit) { onDispose { clear() } }
    AppPullToRefresh(
        isRefreshing = refreshing,
        onRefresh = { checkStatus(refresh = true) },
        modifier = Modifier.fillMaxSize(),
        topContentPadding = topPadding,
        canRefresh = !busy && dialog == null,
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, top = topPadding + 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AppCard(Modifier.fillMaxWidth()) {
                AppListItem(
                    stringResource(when (enabled) {
                        true -> Res.string.totp_enabled
                        false -> Res.string.totp_disabled
                        null -> Res.string.totp_status
                    }),
                    stringResource(Res.string.totp_summary),
                )
            }
            if (busy && !refreshing && dialog == null) AppProgress(Modifier.fillMaxWidth())
            if (dialog == null) issue?.let {
                // A fast repeat failure can complete in one frame. Acknowledging the
                // previous dialog must not hide the new result. Only retry a status read.
                key(readAttempt) { AuthenticatorError(it, retry = { checkStatus() }) }
                AppButton(stringResource(Res.string.host_retry),
                    { checkStatus() }, modifier = Modifier.fillMaxWidth(),
                    enabled = !busy, primary = false)
            }
            when (enabled) {
                true -> AppButton(
                    stringResource(Res.string.totp_disable),
                    onClick = { clear(); issue = null; dialog = AuthenticatorDialog.Disable },
                    enabled = !busy, primary = false, modifier = Modifier.fillMaxWidth(),
                )
                false -> AppButton(
                    stringResource(Res.string.totp_enable),
                    onClick = { clear(); issue = null; dialog = AuthenticatorDialog.Begin },
                    enabled = !busy, modifier = Modifier.fillMaxWidth(),
                )
                null -> Unit
            }
        }
    }

    val current = dialog
    val title = when (current) {
        AuthenticatorDialog.Begin -> stringResource(Res.string.totp_enable)
        AuthenticatorDialog.SetUp -> stringResource(Res.string.totp_setup)
        AuthenticatorDialog.Recovery -> stringResource(when (recoveryStep) {
            RecoveryStep.Offer -> Res.string.totp_enabled
            RecoveryStep.Codes -> Res.string.totp_recovery
            RecoveryStep.ConfirmSkip -> Res.string.totp_recovery_skip_title
        })
        AuthenticatorDialog.Disable -> stringResource(Res.string.totp_disable_confirm)
        null -> null
    }
    val summary = when (current) {
        AuthenticatorDialog.Begin -> stringResource(Res.string.totp_begin_detail)
        AuthenticatorDialog.SetUp -> stringResource(Res.string.totp_setup_detail)
        AuthenticatorDialog.Recovery -> stringResource(when (recoveryStep) {
            RecoveryStep.Offer -> Res.string.totp_recovery_offer
            RecoveryStep.Codes -> Res.string.totp_recovery_detail
            RecoveryStep.ConfirmSkip -> Res.string.totp_recovery_skip_warning
        })
        AuthenticatorDialog.Disable -> stringResource(Res.string.totp_disable_detail)
        null -> null
    }
    RinloDialog(
        show = current != null,
        secure = true,
        title = title,
        summary = summary,
        onDismiss = {
            if (!busy && current == AuthenticatorDialog.Recovery) {
                recoveryStep = if (recoveryStep == RecoveryStep.Offer) RecoveryStep.ConfirmSkip else RecoveryStep.Offer
                copied = false
            } else if (!busy) {
                clear()
                issue = null
            }
        },
    ) {
        if (current == null) return@RinloDialog
        if (current == AuthenticatorDialog.Recovery) {
            RecoveryOptions(
                step = recoveryStep, codes = recoveryCodes, copied = copied,
                onStep = { recoveryStep = it; copied = false },
                onCopy = { actions.copySensitive(it); copied = true },
                onClose = { clear() },
            )
            return@RinloDialog
        }
        Column(
            Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (current == AuthenticatorDialog.SetUp) {
                setupSecret?.let { secret ->
                    AuthenticatorQr(accountId, secret, Modifier.align(Alignment.CenterHorizontally))
                }
            }
            val copyable = setupSecret?.takeIf { current == AuthenticatorDialog.SetUp && showManualSetup }?.concatToString()
            if (!copyable.isNullOrEmpty()) {
                AppText(copyable, style = RinloType.detail, color = colors.primary, modifier = Modifier.clearAndSetSemantics {})
                RinloDialogAction(
                    stringResource(if (copied) Res.string.totp_copied else Res.string.totp_copy),
                    onClick = { actions.copySensitive(copyable); copied = true },
                    enabled = !busy, primary = false, modifier = Modifier.fillMaxWidth(),
                )
            }
            val needsPassword = current == AuthenticatorDialog.Begin || current == AuthenticatorDialog.Disable
            val needsCode = current == AuthenticatorDialog.SetUp || current == AuthenticatorDialog.Disable
            val setup = current == AuthenticatorDialog.SetUp
            if (needsPassword) {
                AppField(
                    value = password, onValueChange = { if (it.length <= 1024) password = it },
                    label = stringResource(Res.string.auth_password),
                    modifier = Modifier.fillMaxWidth(),
                    fieldModifier = Modifier.semantics { password() },
                    enabled = !busy,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
            }
            if (needsCode) {
                AppField(
                    value = code,
                    onValueChange = { value ->
                        if (value.length <= (if (setup) 6 else 64) &&
                            (!setup || value.all { it in '0'..'9' })) code = value
                    },
                    label = stringResource(if (setup) Res.string.totp_six_digits else Res.string.totp_code_or_recovery),
                    modifier = Modifier.fillMaxWidth(),
                    fieldModifier = Modifier.semantics { password() },
                    enabled = !busy,
                    visualTransformation = if (setup) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (setup) KeyboardType.Number else KeyboardType.Password,
                        autoCorrectEnabled = false,
                    ),
                )
            }
            issue?.let { AuthenticatorError(it) }
            val valid = (!needsPassword || password.isNotEmpty()) &&
                (!needsCode || if (setup) code.length == 6 else code.isNotBlank())
            RinloDialogAction(
                label = stringResource(when {
                    busy -> Res.string.device_security_working
                    current == AuthenticatorDialog.Disable -> Res.string.totp_disable
                    else -> Res.string.device_security_confirm
                }),
                onClick = { submit(current) },
                enabled = !busy && valid,
                primary = current != AuthenticatorDialog.Disable,
                destructive = current == AuthenticatorDialog.Disable,
                modifier = Modifier.fillMaxWidth(),
            )
            if (setup && setupSecret != null) RinloDialogAction(
                stringResource(if (showManualSetup) Res.string.totp_hide_manual_key else Res.string.totp_show_manual_key),
                onClick = { showManualSetup = !showManualSetup; copied = false },
                enabled = !busy, modifier = Modifier.fillMaxWidth(),
            )
            RinloDialogAction(
                stringResource(Res.string.nickname_cancel),
                onClick = { clear(); issue = null },
                enabled = !busy, modifier = Modifier.fillMaxWidth(), primary = false,
            )
        }
    }
}

@Composable
private fun RecoveryOptions(
    step: RecoveryStep,
    codes: List<CharArray>,
    copied: Boolean,
    onStep: (RecoveryStep) -> Unit,
    onCopy: (String) -> Unit,
    onClose: () -> Unit,
) {
    val width = Modifier.fillMaxWidth()
    Column(width.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (step) {
            RecoveryStep.Offer -> {
                RinloDialogAction(stringResource(Res.string.totp_recovery_show),
                    { onStep(RecoveryStep.Codes) }, primary = true, modifier = width)
                RinloDialogAction(stringResource(Res.string.totp_recovery_skip),
                    { onStep(RecoveryStep.ConfirmSkip) }, modifier = width)
            }
            RecoveryStep.Codes -> {
                // Do not convert hidden codes to strings or expose them to accessibility services.
                codes.forEach { code ->
                    AppText(code.concatToString(), style = RinloType.caption.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.align(Alignment.CenterHorizontally).clearAndSetSemantics {})
                }
                RinloDialogAction(
                    stringResource(if (copied) Res.string.totp_copied else Res.string.totp_copy),
                    { onCopy(codes.joinToString("\n") { it.concatToString() }) }, modifier = width,
                )
                RinloDialogAction(stringResource(Res.string.totp_recovery_done), onClose, primary = true, modifier = width)
                RinloDialogAction(stringResource(Res.string.totp_recovery_hide), { onStep(RecoveryStep.Offer) }, modifier = width)
            }
            RecoveryStep.ConfirmSkip -> {
                RinloDialogAction(stringResource(Res.string.totp_recovery_show),
                    { onStep(RecoveryStep.Codes) }, primary = true, modifier = width)
                RinloDialogAction(stringResource(Res.string.totp_recovery_confirm_skip), onClose,
                    destructive = true, modifier = width)
            }
        }
    }
}

@Composable
private fun AuthenticatorError(issue: AuthenticatorIssue, retry: (() -> Unit)? = null) {
    OperationIssueDialog(
        message = stringResource(when (issue) {
            AuthenticatorIssue.Password -> Res.string.devices_password_wrong
            AuthenticatorIssue.Code -> Res.string.totp_invalid
            AuthenticatorIssue.RateLimited -> Res.string.auth_rate_limited
            AuthenticatorIssue.Timeout -> Res.string.devices_request_timeout
            AuthenticatorIssue.Unavailable -> Res.string.totp_unavailable
        }),
        retry = retry,
        secure = true,
    )
}
