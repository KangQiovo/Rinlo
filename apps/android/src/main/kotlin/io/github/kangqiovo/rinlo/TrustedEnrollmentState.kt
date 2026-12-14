package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.session.TrustedDeviceBinding
import io.github.kangqiovo.rinlo.session.TrustedDeviceStatus
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

private val Fingerprint = Regex("[0-9a-f]{64}")
private val Generation = Regex("[0-9a-f]{32}")

internal enum class TrustedDraftStage { Reserved, KeyReady, EnrollmentSent, ActivationSent }
internal enum class TrustedEnrollmentReconcile {
    Empty, Confirmed, LocalDraft, ServerPending, OutcomeUnknown, RemoteChanged, LocalKeyMissing,
}

internal data class TrustedEnrollmentKey(val attempt: UUID, val fingerprint: String?, val generation: String?) {
    init {
        require(attempt.version() == 4 && attempt.variant() == 2)
        require(fingerprint == null || Fingerprint.matches(fingerprint))
        require(generation == null || fingerprint != null && Generation.matches(generation))
    }
    override fun toString() = "TrustedEnrollmentKey(redacted)"
}

internal data class TrustedEnrollmentDraft(val key: TrustedEnrollmentKey, val stage: TrustedDraftStage) {
    init {
        require(key.generation == null)
        require((key.fingerprint == null) == (stage == TrustedDraftStage.Reserved))
    }
}

/** Public key fingerprints and exact local key references only. No passwords, tokens, nonces or codes. */
internal data class TrustedEnrollmentState(
    val scope: TrustedApprovalScope,
    val revision: Long = 0L,
    val active: TrustedEnrollmentKey? = null,
    val draft: TrustedEnrollmentDraft? = null,
    val retired: List<TrustedEnrollmentKey> = emptyList(),
    val preserved: List<TrustedEnrollmentKey> = emptyList(),
) {
    init {
        require(revision >= 0L)
        require(active == null || active.generation != null)
        val attempts = listOfNotNull(active?.attempt, draft?.key?.attempt) + (retired + preserved).map { it.attempt }
        require(attempts.size == attempts.toSet().size)
    }

    fun reserve(reference: TrustedApprovalKeyRef): TrustedEnrollmentState {
        check(scope == reference.scope && draft == null)
        check(active?.attempt != reference.attemptId && (retired + preserved).none { it.attempt == reference.attemptId })
        val key = TrustedEnrollmentKey(reference.attemptId, null, null)
        return copy(revision = next(), draft = TrustedEnrollmentDraft(key, TrustedDraftStage.Reserved))
    }

    fun keyReady(reference: TrustedApprovalKeyRef, fingerprint: String): TrustedEnrollmentState {
        val draft = exactDraft(reference)
        if (draft.stage == TrustedDraftStage.KeyReady && draft.key.fingerprint == fingerprint) return this
        check(draft.stage == TrustedDraftStage.Reserved)
        return copy(revision = next(), draft = TrustedEnrollmentDraft(
            draft.key.copy(fingerprint = fingerprint), TrustedDraftStage.KeyReady,
        ))
    }

    fun enrollmentSent(reference: TrustedApprovalKeyRef): TrustedEnrollmentState =
        advance(reference, TrustedDraftStage.KeyReady, TrustedDraftStage.EnrollmentSent)

    fun activationSent(reference: TrustedApprovalKeyRef): TrustedEnrollmentState =
        advance(reference, TrustedDraftStage.EnrollmentSent, TrustedDraftStage.ActivationSent)

    /** A user explicitly retries enrollment of the same verified local key after a fresh status check. */
    fun retryEnrollment(reference: TrustedApprovalKeyRef, fingerprint: String): TrustedEnrollmentState {
        val current = exactDraft(reference)
        check(current.stage == TrustedDraftStage.EnrollmentSent || current.stage == TrustedDraftStage.ActivationSent)
        check(current.key.fingerprint == fingerprint)
        return copy(revision = next(), draft = current.copy(stage = TrustedDraftStage.EnrollmentSent))
    }

    /** No key exists to recover this uncertain draft. Preserve the reference for later review. */
    fun supersedeMissingDraft(reference: TrustedApprovalKeyRef): TrustedEnrollmentState {
        val current = exactDraft(reference)
        check(current.key.fingerprint != null)
        return copy(revision = next(), draft = null, preserved = preserved + current.key)
    }

    fun acceptActivation(
        reference: TrustedApprovalKeyRef, binding: TrustedDeviceBinding, verifiedFingerprint: String,
    ): TrustedEnrollmentState {
        val draft = exactDraft(reference)
        check(draft.stage == TrustedDraftStage.ActivationSent)
        check(matches(binding, draft.key) && binding.keySha256 == verifiedFingerprint)
        check(binding.generation != active?.generation && retired.none { binding.generation == it.generation })
        return copy(revision = next(), active = draft.key.copy(generation = binding.generation), draft = null,
            retired = retired + listOfNotNull(active))
    }

    /** Only after an authenticated server receipt for this exact generation. */
    fun noteRevoked(generation: String): TrustedEnrollmentState {
        val old = checkNotNull(active)
        check(old.generation == generation)
        return copy(revision = next(), active = null, retired = retired + old)
    }

    /** A submitted draft may have been accepted remotely despite a missing response. Keep that key. */
    fun discardUnsent(reference: TrustedApprovalKeyRef): TrustedEnrollmentState {
        val old = exactDraft(reference)
        check(old.stage == TrustedDraftStage.Reserved || old.stage == TrustedDraftStage.KeyReady)
        return copy(revision = next(), draft = null, retired = retired + old.key)
    }

    /** Only after deleting this already-retired alias or verifying it is absent. */
    fun finishRetiredCleanup(key: TrustedEnrollmentKey): TrustedEnrollmentState {
        check(key in retired && key.attempt != active?.attempt && key.attempt != draft?.key?.attempt)
        return copy(revision = next(), retired = retired - key)
    }

    fun reconnect(status: TrustedDeviceStatus, verifiedFingerprint: String?): TrustedEnrollmentReconcile {
        val remote = status.active
        val candidate = draft
        if (remote != null && (!status.enrolled || remote.attemptId == status.candidateAttempt)) {
            return TrustedEnrollmentReconcile.RemoteChanged
        }
        if (remote != null && candidate != null && remote.attemptId == candidate.key.attempt) {
            if (candidate.stage != TrustedDraftStage.ActivationSent || !matches(remote, candidate.key)) {
                return TrustedEnrollmentReconcile.RemoteChanged
            }
            return if (remote.keySha256 == verifiedFingerprint) TrustedEnrollmentReconcile.Confirmed
            else TrustedEnrollmentReconcile.LocalKeyMissing
        }
        // A pending replacement does not displace a still-active, independently verified old key.
        if (remote != null && active != null && matches(remote, active)) {
            return if (remote.keySha256 == verifiedFingerprint) TrustedEnrollmentReconcile.Confirmed
            else TrustedEnrollmentReconcile.LocalKeyMissing
        }
        if (candidate != null && status.candidateAttempt == candidate.key.attempt) {
            return if (verifiedFingerprint == null || candidate.key.fingerprint != verifiedFingerprint)
                TrustedEnrollmentReconcile.LocalKeyMissing else TrustedEnrollmentReconcile.ServerPending
        }
        if (remote != null || status.candidateAttempt != null || active != null) return TrustedEnrollmentReconcile.RemoteChanged
        if (candidate?.key?.fingerprint != null && candidate.key.fingerprint != verifiedFingerprint) {
            return TrustedEnrollmentReconcile.LocalKeyMissing
        }
        return when (candidate?.stage) {
            null -> TrustedEnrollmentReconcile.Empty
            TrustedDraftStage.Reserved, TrustedDraftStage.KeyReady -> TrustedEnrollmentReconcile.LocalDraft
            TrustedDraftStage.EnrollmentSent, TrustedDraftStage.ActivationSent -> TrustedEnrollmentReconcile.OutcomeUnknown
        }
    }

    private fun matches(binding: TrustedDeviceBinding, key: TrustedEnrollmentKey): Boolean =
        binding.deviceId == scope.identity.deviceId && binding.attemptId == key.attempt &&
            binding.keySha256 == key.fingerprint && (key.generation == null || binding.generation == key.generation) &&
            Generation.matches(binding.generation)

    private fun exactDraft(reference: TrustedApprovalKeyRef): TrustedEnrollmentDraft {
        check(scope == reference.scope)
        return checkNotNull(draft).also { check(it.key.attempt == reference.attemptId) }
    }

    private fun advance(
        reference: TrustedApprovalKeyRef, from: TrustedDraftStage, to: TrustedDraftStage,
    ): TrustedEnrollmentState {
        val pending = exactDraft(reference)
        check(pending.stage == from)
        return copy(revision = next(), draft = pending.copy(stage = to))
    }

    private fun next() = Math.addExact(revision, 1L)
    override fun toString() = "TrustedEnrollmentState(redacted)"
}

internal fun TrustedApprovalScope.trustedJournalTag(): String {
    val canonical = listOf("rinlo-trusted-journal/1", endpoint, namespace, identity.userId, identity.deviceId)
        .joinToString("\u0000").encodeToByteArray(throwOnInvalidSequence = true)
    return MessageDigest.getInstance("SHA-256").digest(canonical).toHexString()
}

internal fun encodeTrustedEnrollment(state: TrustedEnrollmentState): String = JSONObject()
    .put("version", 1)
    .put("scope", state.scope.trustedJournalTag())
    .put("revision", state.revision)
    .put("active", state.active?.encode() ?: JSONObject.NULL)
    .put("draft", state.draft?.let { draft ->
        JSONObject().put("key", draft.key.encode()).put("stage", draft.stage.name)
    } ?: JSONObject.NULL)
    .put("retired", JSONArray(state.retired.map { it.encode() }))
    .put("preserved", JSONArray(state.preserved.map { it.encode() }))
    .toString()

private fun TrustedEnrollmentKey.encode(): JSONObject = JSONObject()
    .put("attempt", attempt.toString())
    .put("fingerprint", fingerprint ?: JSONObject.NULL)
    .put("generation", generation ?: JSONObject.NULL)

internal fun decodeTrustedEnrollment(raw: String, scope: TrustedApprovalScope): TrustedEnrollmentState {
    val record = JSONObject(raw)
    check(record.get("version") == 1 && record.get("scope") == scope.trustedJournalTag())
    val revision = when (val value = record.get("revision")) {
        is Int -> value.toLong()
        is Long -> value
        else -> error("Invalid trusted-device revision")
    }
    check(revision >= 1L)
    val active = record.get("active").takeUnless { it === JSONObject.NULL }?.let { (it as JSONObject).key() }
    val draft = record.get("draft").takeUnless { it === JSONObject.NULL }?.let { value ->
        val entry = value as JSONObject
        TrustedEnrollmentDraft(entry.getJSONObject("key").key(), TrustedDraftStage.valueOf(entry.get("stage") as String))
    }
    val retired = record.getJSONArray("retired").readKeys()
    val preserved = record.getJSONArray("preserved").readKeys()
    val decoded = TrustedEnrollmentState(scope, revision, active, draft, retired, preserved)
    check(encodeTrustedEnrollment(decoded) == raw)
    return decoded
}

private fun JSONArray.readKeys(): List<TrustedEnrollmentKey> = List(length()) { getJSONObject(it).key() }

private fun JSONObject.key(): TrustedEnrollmentKey {
    val attempt = get("attempt") as String
    val uuid = UUID.fromString(attempt)
    check(uuid.toString() == attempt)
    fun stringOrNull(key: String): String? = get(key).takeUnless { it === JSONObject.NULL }?.let { it as String }
    return TrustedEnrollmentKey(uuid, stringOrNull("fingerprint"), stringOrNull("generation"))
}
