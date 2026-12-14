package io.github.kangqiovo.rinlo

import android.hardware.biometrics.BiometricPrompt
import io.github.kangqiovo.rinlo.session.TrustedDeviceApprovedCode
import io.github.kangqiovo.rinlo.session.TrustedDeviceBinding
import io.github.kangqiovo.rinlo.session.TrustedDeviceDecision
import io.github.kangqiovo.rinlo.session.TrustedDeviceStatus
import kotlinx.coroutines.CancellationException

/** The status and local proof must describe the same server response, including during a transfer. */
internal class TrustedEnrollmentSnapshot(val status: TrustedDeviceStatus, val resolution: TrustedEnrollmentReconcile)

/** In-memory only. The public challenge is bound to exactly one device, key and enrollment.
 * No credentials, private key, authentication result or previous signing operation are kept. */
internal class TrustedActivationPrompt(
    val reference: TrustedApprovalKeyRef,
    val fingerprint: String,
    val challenge: TrustedApprovalChallenge,
) {
    fun validFor(scope: TrustedApprovalScope, now: Long) = reference.scope == scope &&
        challenge.matches(reference, TrustedApprovalIntent(TrustedApprovalPurpose.Activate), now)

    fun matches(state: TrustedEnrollmentState, remote: TrustedDeviceStatus): Boolean =
        state.scope == reference.scope && state.draft?.stage == TrustedDraftStage.EnrollmentSent &&
            state.draft.key.attempt == reference.attemptId && state.draft.key.fingerprint == fingerprint &&
            remote.candidateAttempt == reference.attemptId && remote.active?.attemptId != reference.attemptId
}

internal class TrustedActivationUnconfirmed : IllegalStateException("Trusted device activation not confirmed")

/** Only a fresh server binding and a freshly opened key for the same attempt can replace the old key.
 * The same checks recover an ambiguous activation after a lost reply or process restart. */
internal suspend fun reconcileTrustedEnrollment(
    journal: TrustedEnrollmentJournal,
    state: TrustedEnrollmentState,
    remote: TrustedDeviceStatus,
    receipt: TrustedDeviceBinding? = null,
    readFingerprint: suspend (TrustedApprovalKeyRef) -> String?,
): TrustedEnrollmentSnapshot {
    val scope = state.scope
    val active = remote.active
    val draft = state.draft?.key
    if (receipt != null && (receipt != active || receipt.attemptId != draft?.attempt)) {
        throw TrustedActivationUnconfirmed()
    }
    val local = listOfNotNull(draft, state.active).singleOrNull {
        active != null && active.attemptId == it.attempt && active.deviceId == scope.identity.deviceId
    } ?: draft?.takeIf { it.fingerprint != null }
    val reference = local?.let { TrustedApprovalKeyRef(scope, it.attempt) }
    val verified = reference?.let { readFingerprint(it) }
    val resolution = state.reconnect(remote, verified)
    if (receipt != null && resolution != TrustedEnrollmentReconcile.Confirmed) throw TrustedActivationUnconfirmed()
    if (resolution == TrustedEnrollmentReconcile.Confirmed && reference != null && verified != null &&
        reference.attemptId == draft?.attempt && active != null) {
        journal.update(state) { it.acceptActivation(reference, active, verified) }
    }
    return TrustedEnrollmentSnapshot(remote, resolution)
}

/** Compose/ViewModel integration calls this only from the active SDK owner. */
internal class TrustedJournaledEnrollment(
    private val journal: TrustedEnrollmentJournal,
    private val api: TrustedApprovalSessionApi,
) {
    suspend fun reserve(scope: TrustedApprovalScope): TrustedApprovalKeyRef {
        api.requireCurrentScope(scope)
        val before = journal.read(scope)
        val reference = TrustedApprovalKeyRef.newAttempt(scope)
        api.requireCurrentScope(scope)
        journal.update(before) { it.reserve(reference) }
        return reference
    }

    suspend fun prepare(
        reference: TrustedApprovalKeyRef, password: CharArray, totp: CharArray, snapshot: TrustedEnrollmentSnapshot,
    ): PreparedTrustedApproval = try {
        val before = journal.read(reference.scope)
        val draft = checkNotNull(before.draft)
        check(draft.key.attempt == reference.attemptId)
        val retrying = draft.stage in setOf(TrustedDraftStage.EnrollmentSent, TrustedDraftStage.ActivationSent)
        if (retrying) {
            // The caller has just reconciled the live binding. Do not queue another
            // status request ahead of a short-lived authenticator code.
            check(snapshot.status.active?.attemptId != reference.attemptId)
        }
        api.prepareEnrollment(reference, password, totp, canProvision = draft.stage == TrustedDraftStage.Reserved,
            beforeEnrollment = { fingerprint ->
                if (retrying) {
                    journal.update(before) { it.retryEnrollment(reference, fingerprint) }
                } else {
                    val ready = journal.update(before) { it.keyReady(reference, fingerprint) }
                    journal.update(ready) { it.enrollmentSent(reference) }
                }
            })

    } finally {
        password.fill('\u0000')
        totp.fill('\u0000')
    }

    suspend fun resume(pending: TrustedActivationPrompt, reviewed: TrustedDeviceBinding?): PreparedTrustedApproval {
        val scope = pending.reference.scope
        api.requireCurrentScope(scope)
        val status = api.status(scope)
        if (status.active != reviewed || !pending.matches(journal.read(scope), status)) {
            throw TrustedPromptFailure(TrustedPromptIssue.Expired)
        }
        return api.resumeEnrollment(pending)
    }

    suspend fun complete(
        prepared: PreparedTrustedApproval, authenticated: BiometricPrompt.CryptoObject,
    ): TrustedDeviceBinding {
        val reference = prepared.reference
        var initiated: TrustedEnrollmentState? = null
        try {
            val binding = api.completeEnrollment(prepared, authenticated, beforeActivation = {
                val current = journal.read(reference.scope)
                val draft = checkNotNull(current.draft)
                check(draft.key.attempt == reference.attemptId && draft.key.fingerprint == prepared.fingerprint)
                if (api.existingFingerprint(reference) != prepared.fingerprint) {
                    throw TrustedApprovalKeyFailure(TrustedApprovalKeyIssue.Missing)
                }
                initiated = journal.update(current) { it.activationSent(reference) }
            })
            reconcileTrustedEnrollment(journal, checkNotNull(initiated), api.status(reference.scope), binding,
                api::existingFingerprint)
            api.requireCurrentScope(reference.scope)
            return binding
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (initiated == null) throw failure
            // A lost activation reply must not repeat the POST or consume a new code.
            // An old binding can also reconcile as Confirmed, so require this exact attempt.
            try {
                val current = reconnect(reference.scope)
                val recovered = current.status.active
                if (current.resolution == TrustedEnrollmentReconcile.Confirmed && recovered != null &&
                    recovered.attemptId == reference.attemptId && recovered.keySha256 == prepared.fingerprint
                ) return recovered
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep both key references for the next explicit status check.
            }
            throw TrustedActivationUnconfirmed()
        }
    }

    suspend fun reconnect(scope: TrustedApprovalScope): TrustedEnrollmentSnapshot {
        val state = journal.read(scope)
        val remote = api.status(scope)
        return reconcileTrustedEnrollment(journal, state, remote, readFingerprint = api::existingFingerprint)
    }

    suspend fun prepareDecision(
        scope: TrustedApprovalScope, challengeId: String, decision: TrustedDeviceDecision,
    ): PreparedTrustedApproval {
        val state = journal.read(scope)
        val local = state.active ?: throw TrustedApprovalKeyFailure(TrustedApprovalKeyIssue.Missing)
        val reference = TrustedApprovalKeyRef(scope, local.attempt)
        val remote = api.status(scope).active ?: throw TrustedApprovalKeyFailure(TrustedApprovalKeyIssue.Stale)
        if (remote.deviceId != scope.identity.deviceId || remote.attemptId != local.attempt ||
            remote.generation != local.generation || remote.keySha256 != local.fingerprint) {
            throw TrustedApprovalKeyFailure(TrustedApprovalKeyIssue.Stale)
        }
        return api.prepareDecision(reference, remote, challengeId, decision)
    }

    suspend fun completeDecision(
        prepared: PreparedTrustedApproval, authenticated: BiometricPrompt.CryptoObject,
    ): TrustedDeviceApprovedCode? {
        val state = journal.read(prepared.reference.scope)
        val current = state.active
        if (current == null || current.attempt != prepared.reference.attemptId ||
            current.generation != prepared.intent.generation || current.fingerprint != prepared.fingerprint) {
            prepared.discard()
            throw TrustedApprovalKeyFailure(TrustedApprovalKeyIssue.Stale)
        }
        return api.completeDecision(prepared, authenticated)
    }

    suspend fun discardUnsent(reference: TrustedApprovalKeyRef) {
        api.requireCurrentScope(reference.scope)
        val before = journal.read(reference.scope)
        journal.update(before) { it.discardUnsent(reference) }
    }

    /** User chooses a new key after a genuine absent/invalidated local key. Never delete the old alias. */
    suspend fun supersedeMissingDraft(reference: TrustedApprovalKeyRef) {
        val state = journal.read(reference.scope)
        check(api.existingFingerprint(reference) == null)
        journal.update(state) { it.supersedeMissingDraft(reference) }
    }

    /** Call after getting the server's successful revoke receipt for the same generation. */
    suspend fun recordRevoked(scope: TrustedApprovalScope, generation: String) {
        val before = journal.read(scope)
        journal.update(before) { it.noteRevoked(generation) }
    }

    suspend fun cleanRetired(scope: TrustedApprovalScope) {
        for (key in journal.read(scope).retired) {
            val before = journal.read(scope)
            if (key !in before.retired) continue
            api.removeRetiredLocalKey(TrustedApprovalKeyRef(scope, key.attempt), key.fingerprint)
            journal.update(before) { it.finishRetiredCleanup(key) }
        }
    }
}
