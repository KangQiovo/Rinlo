package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.session.SessionIdentity
import java.security.MessageDigest
import java.util.UUID

/** The caller obtains this identity from the current authenticated SDK owner. */
internal data class TrustedApprovalScope(val endpoint: String, val namespace: String, val identity: SessionIdentity) {
    init {
        require(endpoint == LoginMetadata.canonicalEndpoint(endpoint))
        require(Namespace.matches(namespace))
        require(identity.userId.startsWith('@') && identity.userId.indexOf(':') in 2 until identity.userId.lastIndex)
        require(validIdentityPart(identity.userId) && validIdentityPart(identity.deviceId))
    }

    override fun toString(): String = "TrustedApprovalScope(redacted)"

    private companion object {
        val Namespace = Regex("[a-z0-9-]{1,80}")

        fun validIdentityPart(value: String): Boolean = value.length in 1..512 &&
            value.none { it.isWhitespace() || it.isISOControl() } &&
            value.encodeToByteArray(throwOnInvalidSequence = true).size <= 512
    }
}

/** Persist this attempt reference in no-backup metadata before asking the Keystore to create it. */
internal data class TrustedApprovalKeyRef(val scope: TrustedApprovalScope, val attemptId: UUID) {
    val alias: String = with(scope) {
        val scoped = listOf(endpoint, namespace, identity.userId, identity.deviceId).joinToString("\u0000")
        val tag = MessageDigest.getInstance("SHA-256").digest(scoped.encodeToByteArray()).toHexString()
        "rinlo.login-approval.v1.$tag.$attemptId"
    }

    override fun toString(): String = "TrustedApprovalKeyRef(redacted)"

    companion object {
        fun newAttempt(scope: TrustedApprovalScope) = TrustedApprovalKeyRef(scope, UUID.randomUUID())
    }
}

internal enum class TrustedApprovalPurpose { Activate, Approve, Deny, ApproveReset, DenyReset }

internal data class TrustedApprovalIntent(
    val purpose: TrustedApprovalPurpose,
    val pendingLoginId: String? = null,
    val generation: String? = null,
) {
    init {
        if (purpose == TrustedApprovalPurpose.Activate) {
            require(pendingLoginId == null && generation == null)
        } else {
            require(pendingLoginId != null && LowerHex16Bytes.matches(pendingLoginId))
            require(generation != null && LowerHex16Bytes.matches(generation))
        }
    }

    override fun toString(): String = "TrustedApprovalIntent($purpose)"

    private companion object {
        val LowerHex16Bytes = Regex("[0-9a-f]{32}")
    }
}

/** The nonce is opaque. The gateway owns its generation, binding, expiry and single-use state. */
internal class TrustedApprovalChallenge(
    private val reference: TrustedApprovalKeyRef,
    private val intent: TrustedApprovalIntent,
    nonce: ByteArray,
    validForMillis: Long,
    private val receivedAtElapsedMillis: Long,
) {
    private val bytes = nonce.also { require(it.size == 32) }.copyOf()
    private val deadline: Long

    init {
        require(validForMillis in 1L..120_000L && receivedAtElapsedMillis >= 0L)
        deadline = Math.addExact(receivedAtElapsedMillis, validForMillis)
    }

    fun matches(key: TrustedApprovalKeyRef, expected: TrustedApprovalIntent, elapsedMillis: Long): Boolean =
        key == reference && expected == intent && elapsedMillis >= receivedAtElapsedMillis && elapsedMillis < deadline

    internal fun remainingMillis(elapsedMillis: Long): Long =
        if (elapsedMillis < receivedAtElapsedMillis) 0L else (deadline - elapsedMillis).coerceAtLeast(0L)

    fun copyNonce(): ByteArray = bytes.copyOf()

    override fun toString(): String = "TrustedApprovalChallenge(redacted)"
}
