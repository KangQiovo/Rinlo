package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.session.EmailCodeChallenge
import io.github.kangqiovo.rinlo.session.EmailVerificationFailure
import io.github.kangqiovo.rinlo.session.EmailVerificationReason
import io.github.kangqiovo.rinlo.session.VerifiedEmailStatus
import io.github.kangqiovo.rinlo.session.normalizeContactEmail
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

data class VerifiedEmailActions(
    val status: suspend () -> VerifiedEmailStatus,
    val sendCode: suspend (String) -> EmailCodeChallenge,
    val bind: suspend (String, CharArray) -> Unit,
)

/** Share only the status for this visit. Mail addresses and codes stay on the binding page. */
internal class LegacyEmailCheck {
    val result = mutableStateOf<VerifiedEmailStatus?>(null)
    var loading by mutableStateOf(false)
        private set
    var issue by mutableStateOf<EmailVerificationReason?>(null)
        private set
    val confirmedBound: Boolean?
        get() = if (loading || issue != null) null else result.value?.emailBound
    private var generation = 0L

    // A check started on return from the mail app may finish after the user confirms a binding.
    // Preserve the active form during a refresh, but never treat a failed recheck as confirmed.
    suspend fun refresh(actions: VerifiedEmailActions) {
        val ticket = ++generation
        loading = true
        issue = null
        try {
            val latest = actions.status()
            currentCoroutineContext().ensureActive()
            if (ticket == generation) result.value = latest
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (ticket == generation) {
                issue = (failure as? EmailVerificationFailure)?.reason ?: EmailVerificationReason.Unavailable
            }
        } finally {
            if (ticket == generation) loading = false
        }
    }

    fun bound(status: VerifiedEmailStatus) {
        generation++
        result.value = status
        issue = null
        loading = false
    }
}

@Composable
internal fun rememberLegacyEmailCheck(
    ownId: String,
    actions: VerifiedEmailActions?,
    route: HomeRoute,
    foreground: Boolean,
): LegacyEmailCheck? {
    if (visibleAccountNumber(ownId) != null) return null
    val active = route == HomeRoute.PROFILE_DETAILS || route == HomeRoute.VERIFIED_EMAIL
    val check = remember(ownId, actions, active) { LegacyEmailCheck() }
    // Both routes can overlap during navigation. A visit needs only one lookup per foreground.
    if (actions != null && active && foreground) LaunchedEffect(check) { check.refresh(actions) }
    return check
}

@Composable
internal fun VerifiedEmailPage(actions: VerifiedEmailActions, topPadding: Dp, legacy: LegacyEmailCheck? = null) {
    val colors = LocalRinloColors.current
    val scope = rememberCoroutineScope()
    var status by (legacy?.result ?: remember { mutableStateOf<VerifiedEmailStatus?>(null) })
    var replaced by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var challenge by remember { mutableStateOf<EmailCodeChallenge?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<EmailVerificationReason?>(null) }
    var resendAt by remember { mutableStateOf<TimeMark?>(null) }
    var secondsToResend by remember { mutableStateOf(0) }

    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: EmailVerificationFailure) {
                error = failure.reason
                failure.retryAfterSeconds?.let { resendAt = TimeSource.Monotonic.markNow() + it.seconds }
            } catch (_: Exception) {
                error = EmailVerificationReason.Unavailable
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(actions, legacy) {
        if (legacy == null) {
            perform { status = actions.status() }
        } else if (legacy.issue != null && !legacy.loading) {
            // The profile's "Check verified email" action should retry a failed check on entry.
            legacy.refresh(actions)
        }
    }
    LaunchedEffect(resendAt) {
        val deadline = resendAt
        if (deadline == null) {
            secondsToResend = 0
        } else {
            while (!deadline.hasPassedNow()) {
                secondsToResend = ((-deadline.elapsedNow().inWholeMilliseconds + 999) / 1_000).toInt()
                delay(250)
            }
            secondsToResend = 0
        }
    }

    Column(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, top = topPadding + 16.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val current = status
        if (legacy != null && current?.emailBound != true && !legacy.loading) {
            AppText(stringResource(Res.string.legacy_email_hint), style = RinloType.body)
        }
        if (current != null && legacy?.issue == null && legacy?.loading != true) {
            AppText(
                stringResource(when {
                    !current.emailBound -> Res.string.friend_email_unbound
                    replaced -> Res.string.friend_email_replaced
                    else -> Res.string.friend_email_bound
                }),
                style = RinloType.title,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            AppText(stringResource(Res.string.friend_email_discoverability), color = colors.muted, style = RinloType.detail)
        }
        if (current?.verificationAvailable == true) {
            val normalized = normalizeContactEmail(email)
            AppField(
                value = email,
                onValueChange = {
                    if (it.length <= 254) {
                        replaced = false
                        email = it
                        code = ""
                        challenge = null
                        error = null
                    }
                },
                label = stringResource(if (current.emailBound) Res.string.friend_new_email else Res.string.friend_email),
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
                invalid = error == EmailVerificationReason.InvalidEmail,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false),
            )
            AppButton(
                label = if (secondsToResend > 0) stringResource(Res.string.friend_email_resend_countdown, secondsToResend)
                    else stringResource(Res.string.friend_email_send_code),
                onClick = {
                    if (normalized == null) error = EmailVerificationReason.InvalidEmail
                    else perform {
                        val sent = actions.sendCode(normalized)
                        challenge = sent
                        code = ""
                        resendAt = TimeSource.Monotonic.markNow() + sent.retryAfterSeconds.seconds
                    }
                },
                enabled = !busy && email.isNotBlank() && resendAt?.hasPassedNow() != false,
                modifier = Modifier.fillMaxWidth(),
                primary = challenge == null,
            )
            val pending = challenge
            if (pending != null) {
                AppField(
                    value = code,
                    onValueChange = {
                        code = it.filter { char -> char in '0'..'9' }.take(6)
                        if (error == EmailVerificationReason.InvalidCode) error = null
                    },
                    label = stringResource(Res.string.friend_email_code),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    invalid = error == EmailVerificationReason.InvalidCode,
                    fieldModifier = Modifier.semantics { password() },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                )
                AppButton(
                    stringResource(Res.string.friend_email_confirm),
                    onClick = {
                        perform {
                            val enteredCode = code.toCharArray()
                            code = ""
                            try {
                                actions.bind(pending.challengeId, enteredCode)
                                val verified = current.copy(emailBound = true)
                                if (legacy == null) status = verified else legacy.bound(verified)
                                replaced = current.emailBound
                                challenge = null
                                email = ""
                                resendAt = null
                            } finally {
                                enteredCode.fill('\u0000')
                            }
                        }
                    },
                    enabled = !busy && code.length == 6,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        val issue = error ?: legacy?.issue?.takeUnless { busy }
            ?: EmailVerificationReason.Unavailable.takeIf { current?.verificationAvailable == false }
        if (issue != null) {
            AppText(
                text = stringResource(
                    when (issue) {
                        EmailVerificationReason.InvalidEmail -> Res.string.friend_email_invalid
                        EmailVerificationReason.InvalidCode -> Res.string.friend_email_code_invalid
                        EmailVerificationReason.RateLimited -> Res.string.friend_contact_rate_limited
                        EmailVerificationReason.AlreadyInUse -> Res.string.friend_email_in_use
                        EmailVerificationReason.Unavailable -> Res.string.friend_email_unavailable
                    }
                ),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = colors.error,
                style = RinloType.detail,
            )
            if (current == null || !current.verificationAvailable || legacy?.issue != null) {
                AppButton(
                    stringResource(Res.string.avatar_retry), {
                        perform { if (legacy == null) status = actions.status() else legacy.refresh(actions) }
                    },
                    enabled = !busy && legacy?.loading != true,
                    primary = false,
                )
            }
        }
        if (busy || legacy?.loading == true) AppProgress(Modifier.fillMaxWidth())
    }
}
