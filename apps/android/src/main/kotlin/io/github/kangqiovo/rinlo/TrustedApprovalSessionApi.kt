package io.github.kangqiovo.rinlo

import android.hardware.biometrics.BiometricPrompt
import android.os.SystemClock
import io.github.kangqiovo.rinlo.session.TrustedDeviceApprovedCode
import io.github.kangqiovo.rinlo.session.TrustedDeviceBinding
import io.github.kangqiovo.rinlo.session.TrustedDeviceDecision
import io.github.kangqiovo.rinlo.session.TrustedDeviceProofChallenge
import io.github.kangqiovo.rinlo.session.TrustedDeviceStatus

internal sealed interface TrustedBindingReconnect {
    data class Confirmed(val binding: TrustedDeviceBinding) : TrustedBindingReconnect
    data object CandidatePending : TrustedBindingReconnect
    data object RemoteBindingChanged : TrustedBindingReconnect
    data object RemoteBindingAbsent : TrustedBindingReconnect
}

/** Thin bridge for a future settings flow. Local refs must be journaled before enroll. */
internal class TrustedApprovalSessionApi(
    private val owner: LoginSessionOwner,
    private val currentScope: () -> TrustedApprovalScope?,
    private val elapsedMillis: () -> Long = SystemClock::elapsedRealtime,
    private val keys: AndroidTrustedApprovalKeys = AndroidTrustedApprovalKeys(currentScope, elapsedMillis),
) {
    suspend fun reconnect(
        reference: TrustedApprovalKeyRef, fingerprint: String, generation: String?,
    ): TrustedBindingReconnect {
        open(reference)
        val status = owner.session.trustedDeviceStatus(reference.scope.identity)
        open(reference)
        val binding = status.active
        if (binding != null && binding.attemptId == reference.attemptId && binding.deviceId == reference.scope.identity.deviceId) {
            if (binding.keySha256 != fingerprint || generation != null && binding.generation != generation) {
                return TrustedBindingReconnect.RemoteBindingChanged
            }
            if (keys.readProvisioned(reference).fingerprint != fingerprint) {
                return TrustedBindingReconnect.RemoteBindingChanged
            }
            open(reference)
            return TrustedBindingReconnect.Confirmed(binding)
        }
        return when {
            status.candidateAttempt == reference.attemptId -> TrustedBindingReconnect.CandidatePending
            binding != null -> TrustedBindingReconnect.RemoteBindingChanged
            else -> TrustedBindingReconnect.RemoteBindingAbsent
        }
    }

    fun requireCurrentScope(scope: TrustedApprovalScope) = open(scope)

    suspend fun status(scope: TrustedApprovalScope): TrustedDeviceStatus {
        open(scope)
        return owner.session.trustedDeviceStatus(scope.identity).also { open(scope) }
    }

    /** Read only the exact known local key. Missing and invalidated keys stay missing. */
    suspend fun existingFingerprint(reference: TrustedApprovalKeyRef): String? {
        open(reference)
        return try {
            keys.readProvisioned(reference).fingerprint.also { open(reference) }
        } catch (failure: TrustedApprovalKeyFailure) {
            if (failure.issue != TrustedApprovalKeyIssue.Missing &&
                failure.issue != TrustedApprovalKeyIssue.Invalidated) throw failure
            null
        }
    }

    suspend fun removeRetiredLocalKey(reference: TrustedApprovalKeyRef, fingerprint: String?) {
        open(reference)
        keys.deleteKnownUnbound(reference, fingerprint)
    }

    suspend fun prepareEnrollment(
        reference: TrustedApprovalKeyRef, password: CharArray, totp: CharArray,
        canProvision: Boolean,
        beforeEnrollment: suspend (String) -> Unit,
    ): PreparedTrustedApproval = try {
        // /enroll checks the current factor atomically under the account lock. A separate
        // GET here can be stale, and previously delayed submission of a short-lived TOTP.
        open(reference)
        val key = if (canProvision) keys.provisionPending(reference) else keys.readProvisioned(reference)
        beforeEnrollment(key.fingerprint)
        open(reference)
        val public = key.copySubjectPublicKeyInfo()
        try {
            val remote = owner.session.enrollTrustedDevice(reference.scope.identity, reference.attemptId, public, password, totp)
            val intent = TrustedApprovalIntent(TrustedApprovalPurpose.Activate)
            prepare(reference, key.fingerprint, intent, remote)
        } finally {
            public.fill(0)
        }
    } finally {
        password.fill('\u0000')
        totp.fill('\u0000')
    }

    /** Retry only a cancelled local prompt. Never reuse a signing operation or send the TOTP again. */
    suspend fun resumeEnrollment(pending: TrustedActivationPrompt): PreparedTrustedApproval {
        open(pending.reference)
        if (!pending.validFor(pending.reference.scope, elapsedMillis())) {
            throw TrustedPromptFailure(TrustedPromptIssue.Expired)
        }
        return keys.prepareProof(pending.reference, pending.fingerprint,
            TrustedApprovalIntent(TrustedApprovalPurpose.Activate), pending.challenge)
    }

    suspend fun completeEnrollment(
        prepared: PreparedTrustedApproval, authenticated: BiometricPrompt.CryptoObject?,
        beforeActivation: suspend () -> Unit,
    ): TrustedDeviceBinding {
        check(prepared.intent.purpose == TrustedApprovalPurpose.Activate)
        val reference = prepared.reference
        open(reference)
        val proof = keys.completeProof(prepared, authenticated)
        val nonce = prepared.challenge.copyNonce()
        try {
            open(reference)
            beforeActivation()
            open(reference)
            check(prepared.challenge.matches(reference, prepared.intent, elapsedMillis()))
            val binding = owner.session.activateTrustedDevice(reference.scope.identity, reference.attemptId, nonce, proof)
            open(reference)
            check(binding.deviceId == reference.scope.identity.deviceId && binding.keySha256 == prepared.fingerprint)
            return binding
        } finally {
            proof.fill(0)
            nonce.fill(0)
        }
    }

    suspend fun prepareDecision(
        reference: TrustedApprovalKeyRef, active: TrustedDeviceBinding, challengeId: String, decision: TrustedDeviceDecision,
    ): PreparedTrustedApproval {
        open(reference)
        check(active.attemptId == reference.attemptId && active.deviceId == reference.scope.identity.deviceId)
        val purpose = when (decision) {
            TrustedDeviceDecision.Approve -> TrustedApprovalPurpose.Approve
            TrustedDeviceDecision.Deny -> TrustedApprovalPurpose.Deny
            TrustedDeviceDecision.ApproveReset -> TrustedApprovalPurpose.ApproveReset
            TrustedDeviceDecision.DenyReset -> TrustedApprovalPurpose.DenyReset
        }
        val remote = owner.session.requestTrustedDeviceProof(reference.scope.identity, active.generation, challengeId, decision)
        return prepare(reference, active.keySha256, TrustedApprovalIntent(purpose, challengeId, active.generation), remote)
    }

    /** Return the code only while the same authenticated SDK owner is still active. Denial returns null. */
    suspend fun completeDecision(
        prepared: PreparedTrustedApproval, authenticated: BiometricPrompt.CryptoObject?,
    ): TrustedDeviceApprovedCode? {
        val intent = prepared.intent
        val decision = when (intent.purpose) {
            TrustedApprovalPurpose.Approve -> TrustedDeviceDecision.Approve
            TrustedApprovalPurpose.Deny -> TrustedDeviceDecision.Deny
            TrustedApprovalPurpose.ApproveReset -> TrustedDeviceDecision.ApproveReset
            TrustedApprovalPurpose.DenyReset -> TrustedDeviceDecision.DenyReset
            TrustedApprovalPurpose.Activate -> error("Not a decision")
        }
        val reference = prepared.reference
        open(reference)
        val proof = keys.completeProof(prepared, authenticated)
        val nonce = prepared.challenge.copyNonce()
        try {
            open(reference)
            val result = owner.session.decideTrustedDeviceProof(reference.scope.identity, checkNotNull(intent.generation),
                checkNotNull(intent.pendingLoginId), decision, nonce, proof)
            try {
                open(reference)
                return result
            } catch (stale: Exception) {
                result?.close()
                throw stale
            }
        } finally {
            proof.fill(0)
            nonce.fill(0)
        }
    }

    private suspend fun prepare(
        reference: TrustedApprovalKeyRef, fingerprint: String, intent: TrustedApprovalIntent, remote: TrustedDeviceProofChallenge,
    ): PreparedTrustedApproval {
        open(reference)
        val now = elapsedMillis()
        val nonce = remote.copyNonce()
        try {
            val challenge = TrustedApprovalChallenge(reference, intent, nonce, remote.remainingMillis(now), now)
            return keys.prepareProof(reference, fingerprint, intent, challenge)
        } finally {
            nonce.fill(0)
        }
    }

    private fun open(reference: TrustedApprovalKeyRef) = open(reference.scope)

    private fun open(scope: TrustedApprovalScope) {
        if (currentScope() != scope || owner.namespace != scope.namespace || owner.identity != scope.identity) {
            throw TrustedApprovalKeyFailure(TrustedApprovalKeyIssue.Stale)
        }
    }
}
