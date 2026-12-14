package io.github.kangqiovo.rinlo

import android.hardware.biometrics.BiometricPrompt
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import java.io.IOException
import java.security.AlgorithmParameters
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.ProviderException
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class TrustedApprovalKeyIssue { Stale, Missing, Invalidated, AuthenticationRequired, Unavailable }

internal class TrustedApprovalKeyFailure(val issue: TrustedApprovalKeyIssue) :
    IllegalStateException("Trusted approval key unavailable")

internal class TrustedApprovalPublicKey(val reference: TrustedApprovalKeyRef, der: ByteArray) {
    private val bytes = der.copyOf()
    val fingerprint: String = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

    fun copySubjectPublicKeyInfo(): ByteArray = bytes.copyOf()

    override fun toString(): String = "TrustedApprovalPublicKey(redacted)"
}

internal class PreparedTrustedApproval internal constructor(
    internal val owner: AndroidTrustedApprovalKeys,
    internal val reference: TrustedApprovalKeyRef,
    internal val intent: TrustedApprovalIntent,
    internal val challenge: TrustedApprovalChallenge,
    internal val fingerprint: String,
    internal val operation: Signature,
) {
    private val used = AtomicBoolean(false)
    private val prompting = AtomicBoolean(false)
    val cryptoObject: BiometricPrompt.CryptoObject = BiometricPrompt.CryptoObject(operation)

    internal fun startPrompt(): Boolean = !used.get() && prompting.compareAndSet(false, true)

    internal fun consume(): Boolean = used.compareAndSet(false, true)

    fun discard() {
        used.set(true)
    }

    override fun toString(): String = "PreparedTrustedApproval(redacted)"
}

/** The owner callback stays bound to one live LoginSessionOwner and its verified Matrix identity. */
internal class AndroidTrustedApprovalKeys(
    private val currentScope: () -> TrustedApprovalScope?,
    private val elapsedMillis: () -> Long = SystemClock::elapsedRealtime,
) {
    /** Call on the current authenticated installation after journaling this candidate attempt. */
    suspend fun provisionPending(reference: TrustedApprovalKeyRef): TrustedApprovalPublicKey = operation {
        requireCurrent(reference)
        val store = openStore()
        val createdHere = !store.containsAlias(reference.alias)
        try {
            if (createdHere) generate(reference.alias)
            // A generation result alone does not prove the alias can be reopened on this phone.
            val publicKey = publicKey(reference, verifiedEntry(openStore(), reference))
            requireCurrent(reference)
            publicKey
        } catch (failure: Exception) {
            // This attempt had no existing entry and its public key has not left this function.
            if (createdHere) {
                try { store.deleteEntry(reference.alias) }
                catch (_: GeneralSecurityException) { /* Resolve the journaled attempt on next entry. */ }
            }
            throw failure
        }
    }

    /** Check a known key after reconnect. Never generate or replace a missing key here. */
    suspend fun readProvisioned(reference: TrustedApprovalKeyRef): TrustedApprovalPublicKey = operation {
        requireCurrent(reference)
        publicKey(reference, verifiedEntry(openStore(), reference)).also { requireCurrent(reference) }
    }

    suspend fun prepareProof(
        reference: TrustedApprovalKeyRef,
        publicFingerprint: String,
        intent: TrustedApprovalIntent,
        challenge: TrustedApprovalChallenge,
    ): PreparedTrustedApproval = operation {
        requireCurrent(reference)
        checkCurrentChallenge(reference, intent, challenge)
        val entry = verifiedEntry(openStore(), reference)
        if (publicKey(reference, entry).fingerprint != publicFingerprint) fail(TrustedApprovalKeyIssue.Stale)
        val signature = Signature.getInstance(SignatureAlgorithm).apply { initSign(entry.privateKey) }
        requireCurrent(reference)
        PreparedTrustedApproval(this, reference, intent, challenge, publicFingerprint, signature)
    }

    /** Pass only the CryptoObject returned through the matching prompt success callback. */
    suspend fun completeProof(prepared: PreparedTrustedApproval, authenticated: BiometricPrompt.CryptoObject?): ByteArray {
        if (prepared.owner !== this || !prepared.consume() || authenticated?.signature !== prepared.operation) {
            fail(TrustedApprovalKeyIssue.AuthenticationRequired)
        }
        return operation {
            val reference = prepared.reference
            requireCurrent(reference)
            checkCurrentChallenge(reference, prepared.intent, prepared.challenge)
            val entry = verifiedEntry(openStore(), reference)
            if (publicKey(reference, entry).fingerprint != prepared.fingerprint) fail(TrustedApprovalKeyIssue.Stale)
            val nonce = prepared.challenge.copyNonce()
            try {
                prepared.operation.update(nonce)
                val proof = prepared.operation.sign()
                if (proof.size !in 8..72 || currentScope() != reference.scope ||
                    !prepared.challenge.matches(reference, prepared.intent, elapsedMillis())
                ) {
                    proof.fill(0)
                    fail(TrustedApprovalKeyIssue.Stale)
                }
                proof
            } finally {
                nonce.fill(0)
            }
        }
    }

    /** The caller has established that the remote binding is absent or was revoked. */
    suspend fun deleteKnownUnbound(reference: TrustedApprovalKeyRef, publicFingerprint: String? = null): Boolean = operation {
        val store = openStore()
        if (!store.containsAlias(reference.alias)) return@operation false
        if (publicFingerprint != null) {
            val encoded = store.getCertificate(reference.alias)?.publicKey?.encoded ?: fail(TrustedApprovalKeyIssue.Unavailable)
            if (TrustedApprovalPublicKey(reference, encoded).fingerprint != publicFingerprint) fail(TrustedApprovalKeyIssue.Stale)
        }
        store.deleteEntry(reference.alias)
        true
    }

    private fun requireCurrent(reference: TrustedApprovalKeyRef) {
        if (currentScope() != reference.scope) fail(TrustedApprovalKeyIssue.Stale)
    }

    private fun checkCurrentChallenge(reference: TrustedApprovalKeyRef, intent: TrustedApprovalIntent, challenge: TrustedApprovalChallenge) {
        if (!challenge.matches(reference, intent, elapsedMillis())) fail(TrustedApprovalKeyIssue.Stale)
    }

    private fun verifiedEntry(store: KeyStore, reference: TrustedApprovalKeyRef): KeyStore.PrivateKeyEntry {
        val entry = store.getEntry(reference.alias, null) as? KeyStore.PrivateKeyEntry ?: fail(TrustedApprovalKeyIssue.Missing)
        val info = KeyFactory.getInstance(KeyProperties.KEY_ALGORITHM_EC, StoreProvider)
            .getKeySpec(entry.privateKey, KeyInfo::class.java)
        if (info.keystoreAlias != reference.alias || info.origin != KeyProperties.ORIGIN_GENERATED ||
            info.purposes != KeyProperties.PURPOSE_SIGN || !info.digests.contentEquals(arrayOf(KeyProperties.DIGEST_SHA256)) ||
            !info.isUserAuthenticationRequired || info.userAuthenticationValidityDurationSeconds !in -1..0 ||
            info.userAuthenticationType != PerUseAuthenticators
        ) fail(TrustedApprovalKeyIssue.Unavailable)
        return entry
    }

    private fun publicKey(reference: TrustedApprovalKeyRef, entry: KeyStore.PrivateKeyEntry): TrustedApprovalPublicKey {
        val public = entry.certificate.publicKey as? ECPublicKey ?: fail(TrustedApprovalKeyIssue.Unavailable)
        val parameters = public.params
        if (parameters.curve != P256.curve || parameters.generator != P256.generator ||
            parameters.order != P256.order || parameters.cofactor != P256.cofactor
        ) fail(TrustedApprovalKeyIssue.Unavailable)
        val der = public.encoded ?: fail(TrustedApprovalKeyIssue.Unavailable)
        return TrustedApprovalPublicKey(reference, der)
    }

    private fun generate(alias: String) {
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, StoreProvider)
        generator.initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec(Curve))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(true)
            .setUserAuthenticationParameters(0, PerUseAuthenticators)
            .build())
        generator.generateKeyPair()
    }

    private fun openStore(): KeyStore = KeyStore.getInstance(StoreProvider).apply { load(null) }

    private suspend fun <T> operation(action: () -> T): T = withContext(Dispatchers.IO) {
        synchronized(Guard) {
            try { action() }
            catch (_: KeyPermanentlyInvalidatedException) { fail(TrustedApprovalKeyIssue.Invalidated) }
            catch (_: UserNotAuthenticatedException) { fail(TrustedApprovalKeyIssue.AuthenticationRequired) }
            catch (_: GeneralSecurityException) { fail(TrustedApprovalKeyIssue.Unavailable) }
            catch (_: ProviderException) { fail(TrustedApprovalKeyIssue.Unavailable) }
            catch (_: SecurityException) { fail(TrustedApprovalKeyIssue.Unavailable) }
            catch (_: IllegalArgumentException) { fail(TrustedApprovalKeyIssue.Unavailable) }
            catch (_: IOException) { fail(TrustedApprovalKeyIssue.Unavailable) }
        }
    }

    private companion object {
        const val StoreProvider = "AndroidKeyStore"
        const val Curve = "secp256r1"
        const val SignatureAlgorithm = "SHA256withECDSA"
        const val PerUseAuthenticators = KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL
        val Guard = Any()
        val P256: ECParameterSpec by lazy {
            AlgorithmParameters.getInstance(KeyProperties.KEY_ALGORITHM_EC).apply { init(ECGenParameterSpec(Curve)) }
                .getParameterSpec(ECParameterSpec::class.java)
        }

        fun fail(issue: TrustedApprovalKeyIssue): Nothing = throw TrustedApprovalKeyFailure(issue)
    }
}
