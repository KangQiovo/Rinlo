package io.github.kangqiovo.rinlo

import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import io.github.kangqiovo.rinlo.session.MatrixSessionFailure
import io.github.kangqiovo.rinlo.session.RINLO_SERVER_URL
import io.github.kangqiovo.rinlo.session.SessionFailureReason
import io.github.kangqiovo.rinlo.session.TrustedDeviceApprovedCode
import io.github.kangqiovo.rinlo.session.TrustedDeviceBinding
import io.github.kangqiovo.rinlo.session.TrustedDeviceDecision
import io.github.kangqiovo.rinlo.session.TrustedDevicePending
import io.github.kangqiovo.rinlo.session.TrustedRequestPurpose
import io.github.kangqiovo.rinlo.ui.DeviceManagementState
import io.github.kangqiovo.rinlo.ui.LoginDeviceTrust
import io.github.kangqiovo.rinlo.ui.TrustedDeviceApprovalAction
import io.github.kangqiovo.rinlo.ui.TrustedDeviceApprovalIssue
import io.github.kangqiovo.rinlo.ui.TrustedDeviceApprovalStatus
import io.github.kangqiovo.rinlo.ui.TrustedDeviceApprovalUiState
import io.github.kangqiovo.rinlo.ui.TrustedLoginApprovalUiCode
import io.github.kangqiovo.rinlo.ui.TrustedLoginApprovalUiRequest
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.trusted_approval_biometric_title
import io.github.kangqiovo.rinlo.ui.resources.trusted_reset_biometric_approve
import io.github.kangqiovo.rinlo.ui.resources.trusted_reset_biometric_deny
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString

internal fun TrustedEnrollmentSnapshot.approvalState(
    scope: TrustedApprovalScope, previous: TrustedDeviceApprovalUiState, label: String?,
): TrustedDeviceApprovalUiState {
    val currentId = scope.identity.deviceId
    val activeId = status.active?.deviceId
    val appearance = when {
        activeId != null && activeId != currentId -> TrustedDeviceApprovalStatus.ActiveElsewhere
        activeId == currentId && resolution == TrustedEnrollmentReconcile.Confirmed -> TrustedDeviceApprovalStatus.ActiveHere
        activeId == null && status.candidateAttempt == null && (resolution == TrustedEnrollmentReconcile.Empty ||
            resolution == TrustedEnrollmentReconcile.LocalDraft) -> TrustedDeviceApprovalStatus.Ready
        else -> TrustedDeviceApprovalStatus.RecoveryRequired
    }
    // The gateway retains "enrolled" on revocation. Never restore default trust in that case.
    val trusted = when (appearance) {
        TrustedDeviceApprovalStatus.ActiveHere, TrustedDeviceApprovalStatus.ActiveElsewhere -> true
        TrustedDeviceApprovalStatus.Ready -> !status.enrolled && status.candidateAttempt == null
        else -> false
    }
    return previous.copy(
        status = appearance, activeDeviceLabel = label, hasActiveBinding = activeId != null,
        loginTrust = if (trusted) LoginDeviceTrust(scope.namespace, currentId, activeId) else null,
    )
}

internal fun DeviceManagementState.withLoginTrust(
    namespace: String, approval: TrustedDeviceApprovalUiState,
): DeviceManagementState {
    if (ownerNamespace != null && ownerNamespace != namespace) return DeviceManagementState()
    val trust = approval.loginTrust
    val devices = entries.orEmpty()
    if (trust == null || approval.busy || loadFailed || loading || ownerNamespace != namespace ||
        trust.ownerNamespace != namespace || devices.singleOrNull { it.current }?.id != trust.currentDeviceId
    ) return copy(trustedDeviceId = null, defaultTrustedDeviceId = null)
    val bound = when (approval.status) {
        TrustedDeviceApprovalStatus.ActiveHere -> trust.boundDeviceId?.takeIf { it == trust.currentDeviceId }
        TrustedDeviceApprovalStatus.ActiveElsewhere -> trust.boundDeviceId?.takeUnless { it == trust.currentDeviceId }
        else -> null
    }
    val first = if (approval.status == TrustedDeviceApprovalStatus.Ready && trust.boundDeviceId == null) {
        devices.singleOrNull { it.firstRecordedDevice }?.id
    } else null
    return copy(trustedDeviceId = devices.singleOrNull { it.id == bound }?.id, defaultTrustedDeviceId = first)
}

internal fun trustedApprovalIssue(failure: Exception): TrustedDeviceApprovalIssue? = when (failure) {
    is TrustedPromptFailure -> when (failure.issue) {
        TrustedPromptIssue.Cancelled -> null
        TrustedPromptIssue.Timeout -> TrustedDeviceApprovalIssue.Timeout
        TrustedPromptIssue.Expired -> TrustedDeviceApprovalIssue.Expired
        TrustedPromptIssue.ScreenLock -> TrustedDeviceApprovalIssue.ScreenLock
        TrustedPromptIssue.MissingOperation -> TrustedDeviceApprovalIssue.LocalKey
        else -> TrustedDeviceApprovalIssue.Unavailable
    }
    is TrustedApprovalKeyFailure -> TrustedDeviceApprovalIssue.LocalKey
    is TrustedActivationUnconfirmed, is TrustedJournalFailure -> TrustedDeviceApprovalIssue.LocalConfirmation
    is MatrixSessionFailure -> when (failure.reason) {
        SessionFailureReason.TOTP_REQUIRED -> TrustedDeviceApprovalIssue.AuthenticatorRequired
        SessionFailureReason.TOTP_INVALID -> TrustedDeviceApprovalIssue.Totp
        SessionFailureReason.TRUSTED_REQUEST_PENDING -> TrustedDeviceApprovalIssue.Pending
        SessionFailureReason.RATE_LIMITED -> TrustedDeviceApprovalIssue.RateLimited
        SessionFailureReason.DEVICE_TIMEOUT -> TrustedDeviceApprovalIssue.Timeout
        SessionFailureReason.PASSWORD_REJECTED, SessionFailureReason.CREDENTIALS_REJECTED -> TrustedDeviceApprovalIssue.Password
        else -> TrustedDeviceApprovalIssue.Unavailable
    }
    else -> TrustedDeviceApprovalIssue.Unavailable
}

/** The gateway permits a single pending request. Its badge must expire even if the
 * dialog was dismissed or the next poll has not yet returned. Runs on the UI scope. */
internal class PendingApprovalBadge(private val scope: CoroutineScope, private val show: (Boolean) -> Unit) {
    private var expiry: Job? = null

    fun update(remainingMillis: Long?) {
        expiry?.cancel()
        expiry = null
        if (remainingMillis == null || remainingMillis <= 0) {
            show(false)
            return
        }
        show(true)
        expiry = scope.launch {
            delay(remainingMillis)
            show(false)
        }
    }
}

/** All active foreground sessions check for login requests. The separate
 * recovery-key binding is not a prerequisite for this read. */
internal suspend fun pollTrustedApprovals(
    observeDevices: Boolean,
    isCurrent: () -> Boolean,
    readBinding: suspend () -> TrustedDeviceApprovalStatus,
    readPending: suspend () -> Boolean,
    pause: suspend (Long) -> Unit = { delay(it) },
) {
    var recheckBinding = true
    var retryMillis = 5_000L
    while (isCurrent()) {
        // On the management screens the action buttons depend on the binding. Do not
        // wait for a slow background login poll before deciding which actions to show.
        if (observeDevices) readBinding()
        if (!isCurrent()) return
        val ok = readPending()
        if (!isCurrent()) return
        if (!observeDevices && recheckBinding) readBinding()
        recheckBinding = !ok
        if (ok) {
            retryMillis = 5_000L
            pause(12_000L)
        } else {
            pause(retryMillis)
            retryMillis = (retryMillis * 2).coerceAtMost(60_000L)
        }
    }
}

internal class TrustedDeviceApprovalController(
    private val activity: ComponentActivity,
    private val readyOwner: (String) -> LoginSessionOwner?,
    private val deviceLabel: (String, String) -> String?,
) {
    private val journal = TrustedEnrollmentJournal(activity)
    private val mutableSettings = MutableStateFlow(TrustedDeviceApprovalUiState())
    private val mutableCredential = MutableStateFlow<TrustedDeviceApprovalAction?>(null)
    private val mutableRequest = MutableStateFlow<TrustedLoginApprovalUiRequest?>(null)
    private val mutableCode = MutableStateFlow<TrustedLoginApprovalUiCode?>(null)
    val settings = mutableSettings.asStateFlow()
    val credential = mutableCredential.asStateFlow()
    val request = mutableRequest.asStateFlow()
    val code = mutableCode.asStateFlow()

    private var connection: Connection? = null
    private var visible = false
    private var observingDevices = false
    private var online = true
    private var polling: Job? = null
    private var operation: Job? = null
    private var expiry: Job? = null
    private var displayedBinding: TrustedDeviceBinding? = null
    private var reviewedBinding: TrustedDeviceBinding? = null
    private var activationPrompt: TrustedActivationPrompt? = null
    private var activationExpiry: Job? = null
    private var offer: TrustedDevicePending? = null
    private val pendingBadge = PendingApprovalBadge(activity.lifecycleScope) { show ->
        mutableSettings.update { it.copy(hasPendingRequest = show) }
    }
    private var dismissedRequest: String? = null
    private var approvedCode: TrustedDeviceApprovedCode? = null

    private inner class Connection(val owner: LoginSessionOwner, val scope: TrustedApprovalScope) {
        val api = TrustedApprovalSessionApi(owner, currentScope = { scope.takeIf { isCurrent(this) } })
        val enrollment = TrustedJournaledEnrollment(journal, api)
    }

    private fun isCurrent(current: Connection) =
        connection === current && readyOwner(current.scope.namespace) === current.owner

    fun follow(namespace: String?, foreground: Boolean, observeDevices: Boolean = false, online: Boolean = true) {
        val owner = namespace?.let(readyOwner)
        val identity = owner?.identity
        if (connection?.owner !== owner) {
            operation?.cancel()
            polling?.cancel()
            clearActivationPrompt()
            connection = if (owner != null && identity != null) {
                Connection(owner, TrustedApprovalScope(RINLO_SERVER_URL, owner.namespace, identity))
            } else null
            mutableSettings.value = TrustedDeviceApprovalUiState()
            mutableCredential.value = null
            mutableRequest.value = null
            displayedBinding = null
            reviewedBinding = null
            offer = null
            pendingBadge.update(null)
            dismissedRequest = null
            closeCode()
        }
        if (foreground && !visible) {
            // Handler delays pause during deep sleep, but the server lease does not.
            pendingBadge.update(offer?.remainingMillis(SystemClock.elapsedRealtime()))
        }
        if (!foreground) {
            closeCode()
            mutableSettings.update { it.copy(loginTrust = null) }
        }
        if (!online && this.online) {
            mutableSettings.update { it.copy(loginTrust = null) }
            if (!mutableSettings.value.busy) clearOffer()
        }
        val unchanged = visible == foreground && observingDevices == observeDevices && this.online == online &&
            polling?.isActive == true
        visible = foreground
        observingDevices = observeDevices
        this.online = online
        if (!unchanged) restartPoll()
    }

    fun refresh() {
        if (!mutableSettings.value.busy) {
            if (mutableCredential.value == null && mutableRequest.value == null) mutableSettings.update { it.copy(issue = null) }
            restartPoll()
        }
    }

    fun choose(action: TrustedDeviceApprovalAction) {
        if (connection == null || mutableSettings.value.busy) return
        if ((action == TrustedDeviceApprovalAction.Enroll) != (displayedBinding == null)) return
        clearActivationPrompt()
        reviewedBinding = displayedBinding
        mutableSettings.update { it.copy(issue = null) }
        mutableCredential.value = action
    }

    fun closeCredential() {
        if (mutableSettings.value.busy) return
        clearActivationPrompt()
        mutableCredential.value = null
        reviewedBinding = null
        mutableSettings.update { it.copy(issue = null) }
    }

    private fun clearActivationPrompt() {
        activationExpiry?.cancel()
        activationExpiry = null
        activationPrompt = null
        mutableSettings.update { it.copy(canResumeActivation = false) }
    }

    private fun retainActivationPrompt(current: Connection, proof: PreparedTrustedApproval) {
        val pending = TrustedActivationPrompt(proof.reference, proof.fingerprint, proof.challenge)
        if (!isCurrent(current) || !pending.validFor(current.scope, SystemClock.elapsedRealtime())) return
        activationPrompt = pending
        mutableSettings.update { it.copy(canResumeActivation = true) }
        activationExpiry = activity.lifecycleScope.launch {
            delay(pending.challenge.remainingMillis(SystemClock.elapsedRealtime()))
            if (activationPrompt === pending && isCurrent(current)) {
                activationPrompt = null
                mutableSettings.update { it.copy(canResumeActivation = false, issue = TrustedDeviceApprovalIssue.Expired) }
            }
        }
    }

    fun resumeActivation() {
        val current = connection ?: return
        val pending = activationPrompt ?: return
        val action = mutableCredential.value ?: return
        if (action == TrustedDeviceApprovalAction.Revoke || !begin(current)) return
        clearActivationPrompt()
        val reviewed = reviewedBinding
        operation = activity.lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                if (!pending.validFor(current.scope, SystemClock.elapsedRealtime())) {
                    throw TrustedPromptFailure(TrustedPromptIssue.Expired)
                }
                activate(current, current.enrollment.resume(pending, reviewed))
                if (isCurrent(current)) {
                    mutableCredential.value = null
                    reviewedBinding = null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                showFailure(current, failure)
            } finally {
                finish(current)
            }
        }
    }

    fun submitCredential(action: TrustedDeviceApprovalAction, password: CharArray, totp: CharArray) {
        val current = connection
        if (current == null || activationPrompt != null || mutableCredential.value != action || !begin(current)) {
            password.fill('\u0000')
            totp.fill('\u0000')
            return
        }
        val reviewed = reviewedBinding
        operation = activity.lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                if (action == TrustedDeviceApprovalAction.Revoke) revoke(current, checkNotNull(reviewed), password, totp)
                else enroll(current, reviewed, password, totp)
                if (isCurrent(current)) {
                    mutableCredential.value = null
                    reviewedBinding = null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                showFailure(current, failure)
            } finally {
                password.fill('\u0000')
                totp.fill('\u0000')
                finish(current)
            }
        }
    }

    fun openPending() {
        if (mutableSettings.value.busy) return
        dismissedRequest = null
        val latest = offer?.takeIf { it.remainingMillis(SystemClock.elapsedRealtime()) > 0L }
        if (latest != null) mutableRequest.value = latest.asUi()
        else refresh()
    }

    fun closeRequest() {
        if (mutableSettings.value.busy) return
        dismissedRequest = mutableRequest.value?.id ?: dismissedRequest
        mutableRequest.value = null
        mutableSettings.update { it.copy(issue = null) }
    }

    fun decide(challengeId: String, approve: Boolean) =
        decide(challengeId, TrustedRequestPurpose.Login, approve)

    fun decidePasswordReset(challengeId: String, approve: Boolean) =
        decide(challengeId, TrustedRequestPurpose.PasswordRecovery, approve)

    private fun decide(challengeId: String, purpose: TrustedRequestPurpose, approve: Boolean) {
        val current = connection ?: return
        val shown = mutableRequest.value ?: return
        val pending = offer ?: return
        if (shown.id != challengeId || shown.purpose != purpose || pending.challengeId != challengeId ||
            pending.purpose != purpose || (approve && pending.codeIssued) ||
            pending.remainingMillis(SystemClock.elapsedRealtime()) <= 0L || !begin(current)) return
        val decision = when (purpose) {
            TrustedRequestPurpose.Login -> if (approve) TrustedDeviceDecision.Approve else TrustedDeviceDecision.Deny
            TrustedRequestPurpose.PasswordRecovery -> if (approve) TrustedDeviceDecision.ApproveReset else TrustedDeviceDecision.DenyReset
        }
        operation = activity.lifecycleScope.launch {
            try {
                val result = if (purpose == TrustedRequestPurpose.Login) {
                    current.owner.session.decideSessionLogin(current.scope.identity, challengeId, approve)
                } else {
                    val proof = current.enrollment.prepareDecision(current.scope, challengeId, decision)
                    try {
                        current.enrollment.completeDecision(proof, authenticate(current, proof))
                    } finally {
                        proof.discard()
                    }
                }
                if (isCurrent(current)) {
                    dismissedRequest = challengeId
                    mutableRequest.value = null
                    if (!approve) clearOffer()
                    if (result != null) showCode(current, result, purpose)
                } else result?.close()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                showFailure(current, failure)
            } finally {
                finish(current)
            }
        }
    }

    fun closeCode() {
        expiry?.cancel()
        expiry = null
        mutableCode.value = null
        approvedCode?.close()
        approvedCode = null
    }

    private fun begin(current: Connection): Boolean {
        if (!visible || !isCurrent(current) || mutableSettings.value.busy) return false
        polling?.cancel()
        polling = null
        mutableSettings.update { it.copy(busy = true, issue = null) }
        return true
    }

    private fun finish(current: Connection) {
        if (!isCurrent(current)) return
        mutableSettings.update { it.copy(busy = false) }
        restartPoll()
    }

    private suspend fun enroll(
        current: Connection, reviewed: TrustedDeviceBinding?, password: CharArray, totp: CharArray,
    ) {
        TrustedApprovalSystemPrompt.requireAvailable(activity)
        val snapshot = current.enrollment.reconnect(current.scope)
        if (snapshot.status.active != reviewed ||
            snapshot.resolution == TrustedEnrollmentReconcile.Confirmed) throw TrustedActivationUnconfirmed()
        val draft = journal.read(current.scope).draft
        val held = draft?.let { TrustedApprovalKeyRef(current.scope, it.key.attempt) }
        val reference = when {
            held == null -> current.enrollment.reserve(current.scope)
            draft.key.fingerprint != null && current.api.existingFingerprint(held) == null -> {
                current.enrollment.supersedeMissingDraft(held)
                current.enrollment.reserve(current.scope)
            }
            else -> held
        }
        activate(current, current.enrollment.prepare(reference, password, totp, snapshot))
    }

    private suspend fun activate(current: Connection, proof: PreparedTrustedApproval) {
        try {
            val result = try {
                authenticate(current, proof)
            } catch (failure: TrustedPromptFailure) {
                if (failure.issue == TrustedPromptIssue.Cancelled) retainActivationPrompt(current, proof)
                throw failure
            }
            current.enrollment.complete(proof, result)
        } finally {
            proof.discard()
        }
        cleanRetired(current)
    }

    private suspend fun revoke(current: Connection, active: TrustedDeviceBinding, password: CharArray, totp: CharArray) {
        check(current.api.status(current.scope).active == active)
        val local = journal.read(current.scope)
        check(current.owner.session.revokeTrustedDevice(current.scope.identity, active.generation, password, totp))
        current.api.requireCurrentScope(current.scope)
        if (local.active?.generation == active.generation) {
            current.enrollment.recordRevoked(current.scope, active.generation)
        }
        cleanRetired(current)
    }

    private suspend fun cleanRetired(current: Connection) {
        try {
            current.enrollment.cleanRetired(current.scope)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep each outstanding retirement in the journal for a later confirmed retry.
        }
    }

    private suspend fun authenticate(current: Connection, proof: PreparedTrustedApproval) =
        TrustedApprovalSystemPrompt.authenticate(
            activity, activity, proof, getString(when (proof.intent.purpose) {
                TrustedApprovalPurpose.ApproveReset -> Res.string.trusted_reset_biometric_approve
                TrustedApprovalPurpose.DenyReset -> Res.string.trusted_reset_biometric_deny
                else -> Res.string.trusted_approval_biometric_title
            }),
            subtitle = null, stillCurrent = { isCurrent(current) },
        )

    private fun showCode(current: Connection, result: TrustedDeviceApprovedCode, purpose: TrustedRequestPurpose) {
        closeCode()
        val remaining = result.remainingMillis(SystemClock.elapsedRealtime())
        if (activity.lifecycle.currentState != Lifecycle.State.RESUMED || remaining <= 0L) {
            result.close()
            return
        }
        approvedCode = result
        mutableCode.value = TrustedLoginApprovalUiCode(
            remainingMillis = { result.remainingMillis(SystemClock.elapsedRealtime()) },
            purpose = purpose,
            copyCode = {
                if (!isCurrent(current) || approvedCode !== result || activity.lifecycle.currentState != Lifecycle.State.RESUMED) null
                else runCatching { result.copyCode(SystemClock.elapsedRealtime()) }.getOrNull()
            },
        )
        expiry = activity.lifecycleScope.launch {
            delay(remaining)
            if (approvedCode === result) closeCode()
        }
    }

    private fun restartPoll() {
        polling?.cancel()
        polling = null
        val current = connection ?: return
        if (!visible || !online || !isCurrent(current) || mutableSettings.value.busy) return
        mutableSettings.update { it.copy(loginTrust = null) }
        polling = activity.lifecycleScope.launch {
            pollTrustedApprovals(
                observeDevices = observingDevices,
                isCurrent = { isCurrent(current) },
                readBinding = {
                    refreshStatus(current)
                    mutableSettings.value.status
                },
                readPending = { refreshPending(current) },
            )
        }
    }

    private suspend fun refreshStatus(current: Connection) {
        try {
            val snapshot = current.enrollment.reconnect(current.scope)
            currentCoroutineContext().ensureActive()
            if (!isCurrent(current)) return
            displayedBinding = snapshot.status.active
            val label = displayedBinding?.let { deviceLabel(current.scope.namespace, it.deviceId) }
            val confirmed = snapshot.resolution == TrustedEnrollmentReconcile.Confirmed
            if (confirmed) TrustedApprovalSystemPrompt.requireAvailable(activity)
            val recovered = confirmed && mutableCredential.value != null &&
                mutableCredential.value != TrustedDeviceApprovalAction.Revoke
            if (recovered) {
                clearActivationPrompt()
                mutableCredential.value = null
                reviewedBinding = null
            }
            mutableSettings.update {
                val state = snapshot.approvalState(current.scope, it, label)
                if (recovered || it.status == TrustedDeviceApprovalStatus.Unavailable &&
                    it.issue == TrustedDeviceApprovalIssue.Timeout && mutableCredential.value == null &&
                    mutableRequest.value == null) state.copy(issue = null) else state
            }
            if (mutableSettings.value.status != TrustedDeviceApprovalStatus.ActiveHere &&
                offer?.purpose == TrustedRequestPurpose.PasswordRecovery
            ) clearOffer()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            if (isCurrent(current)) {
                displayedBinding = null
                mutableSettings.update {
                    val issue = trustedApprovalIssue(failure)
                    it.copy(status = TrustedDeviceApprovalStatus.Unavailable, activeDeviceLabel = null, loginTrust = null,
                        hasActiveBinding = false,
                        issue = it.issue ?: issue?.takeUnless { reason -> reason == TrustedDeviceApprovalIssue.Unavailable })
                }
                if (offer?.purpose == TrustedRequestPurpose.PasswordRecovery) clearOffer()
            }
        }
    }

    private suspend fun refreshPending(current: Connection): Boolean {
        try {
            val pending = current.owner.session.pendingTrustedDevice(current.scope.identity)
                ?.takeIf { it.remainingMillis(SystemClock.elapsedRealtime()) > 0L }
            currentCoroutineContext().ensureActive()
            if (!isCurrent(current)) return false
            if (pending?.purpose == TrustedRequestPurpose.Login && pending.codeIssued && approvedCode == null) {
                clearOffer() // Another authorized device already displayed the one-time code.
                return true
            }
            offer = pending
            pendingBadge.update(pending?.remainingMillis(SystemClock.elapsedRealtime()))
            if (approvedCode != null && pending?.challengeId != dismissedRequest) closeCode()
            if (pending == null) {
                mutableRequest.value = null
                dismissedRequest = null
            } else if (pending.challengeId != dismissedRequest && approvedCode == null && mutableCredential.value == null) {
                mutableRequest.value = pending.asUi()
            }
            return true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            if (isCurrent(current)) clearOffer()
            return false
        }
    }

    private fun clearOffer() {
        offer = null
        mutableRequest.value = null
        pendingBadge.update(null)
    }

    private fun TrustedDevicePending.asUi() = TrustedLoginApprovalUiRequest(
        id = challengeId,
        remainingMillis = { remainingMillis(SystemClock.elapsedRealtime()) },
        deviceLabel = modelName,
        loginIp = loginIp,
        loginRegion = loginRegion,
        loginIsp = loginIsp,
        loginSuspectedVpn = loginSuspectedVpn,
        loginVpn = loginVpn,
        vpnWarning = vpnWarning,
        userAgent = userAgent,
        codeIssued = codeIssued,
        purpose = purpose,
    )

    private fun showFailure(current: Connection, failure: Exception) {
        if (!isCurrent(current)) return
        mutableSettings.update { it.copy(issue = trustedApprovalIssue(failure)) }
    }
}
