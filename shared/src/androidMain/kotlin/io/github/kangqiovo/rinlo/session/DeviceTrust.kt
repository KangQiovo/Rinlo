package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.key
import de.connect2x.trixnity.client.key.KeyBackupService
import de.connect2x.trixnity.client.key.KeySecretService
import de.connect2x.trixnity.client.store.GlobalAccountDataStore
import de.connect2x.trixnity.client.store.KeyStore
import de.connect2x.trixnity.client.store.StoreTransactionManager
import de.connect2x.trixnity.client.store.get
import de.connect2x.trixnity.client.store.repository.GlobalAccountDataRepository
import de.connect2x.trixnity.client.verification
import de.connect2x.trixnity.client.verification.SelfVerificationMethod
import de.connect2x.trixnity.client.verification.VerificationService.SelfVerificationMethods
import de.connect2x.trixnity.clientserverapi.client.UIA
import de.connect2x.trixnity.clientserverapi.client.getAccountData
import de.connect2x.trixnity.clientserverapi.model.authentication.IdentifierType
import de.connect2x.trixnity.clientserverapi.model.key.GetRoomKeysBackupVersionResponse
import de.connect2x.trixnity.clientserverapi.model.uia.AuthenticationRequest
import de.connect2x.trixnity.clientserverapi.model.uia.AuthenticationType
import de.connect2x.trixnity.core.ErrorResponse
import de.connect2x.trixnity.core.MatrixServerException
import de.connect2x.trixnity.core.model.events.m.MegolmBackupV1EventContent
import de.connect2x.trixnity.core.model.events.m.crosssigning.MasterKeyEventContent
import de.connect2x.trixnity.core.model.events.m.crosssigning.SelfSigningKeyEventContent
import de.connect2x.trixnity.core.model.events.m.crosssigning.UserSigningKeyEventContent
import de.connect2x.trixnity.core.model.events.m.secretstorage.DefaultSecretKeyEventContent
import de.connect2x.trixnity.core.model.events.m.secretstorage.SecretEventContent
import de.connect2x.trixnity.core.model.events.m.secretstorage.SecretKeyEventContent
import de.connect2x.trixnity.core.model.events.m.secretstorage.SecretKeyEventContent.AesHmacSha2Key
import de.connect2x.trixnity.core.model.keys.CrossSigningKeys
import de.connect2x.trixnity.core.model.keys.CrossSigningKeysUsage
import de.connect2x.trixnity.core.model.keys.Key.Ed25519Key
import de.connect2x.trixnity.core.model.keys.SignedCrossSigningKeys
import de.connect2x.trixnity.core.serialization.events.contentType
import de.connect2x.trixnity.crypto.SecretType
import de.connect2x.trixnity.crypto.core.SecureRandom
import de.connect2x.trixnity.crypto.core.createAesHmacSha2MacFromKey
import de.connect2x.trixnity.crypto.key.DeviceTrustLevel
import de.connect2x.trixnity.crypto.key.checkRecoveryKey
import de.connect2x.trixnity.crypto.key.decodeRecoveryKey
import de.connect2x.trixnity.crypto.key.encodeRecoveryKey
import de.connect2x.trixnity.crypto.key.recoveryKeyFromPassphrase
import de.connect2x.trixnity.core.model.events.m.secretstorage.SecretKeyEventContent.AesHmacSha2Key.SecretStorageKeyPassphrase.Pbkdf2
import de.connect2x.trixnity.crypto.sign.SignService
import de.connect2x.trixnity.crypto.sign.VerifyResult
import de.connect2x.trixnity.crypto.sign.verify
import de.connect2x.trixnity.utils.encodeBase64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.qualifier.named

internal fun generateDeviceRecoveryKey(): CharArray {
    val bytes = SecureRandom.nextBytes(32)
    return try { encodeRecoveryKey(bytes).toCharArray() } finally { bytes.fill(0) }
}

private fun invalidRecoveryKey() = MatrixSessionFailure(SessionStage.DEVICE_MANAGEMENT, SessionFailureReason.INVALID_RECOVERY_KEY)

private fun decodeInput(recovery: CharArray): ByteArray {
    if (recovery.size !in 1..128) throw invalidRecoveryKey()
    return try { decodeRecoveryKey(String(recovery)) } catch (_: Exception) { throw invalidRecoveryKey() }
}

/** Only an explicit Matrix M_NOT_FOUND is evidence that a security object does not exist. */
private fun <T> Result<T>.orAbsent(): T? = getOrElse {
    if (it is MatrixServerException && it.statusCode.value == 404 && it.errorResponse is ErrorResponse.NotFound) null
    else throw it
}

private class PublicTrust(val cross: Set<CrossSigningKeys>, val deviceSigned: Boolean)
private class SecurityStorage(
    val id: String?, val descriptor: SecretKeyEventContent?, val secrets: List<SecretEventContent?>,
    val backup: GetRoomKeysBackupVersionResponse?,
) {
    val empty get() = id == null && secrets.all { it == null } && backup == null
    val ready get() = !id.isNullOrEmpty() && descriptor is AesHmacSha2Key && descriptor.iv != null &&
        descriptor.mac != null && backup is GetRoomKeysBackupVersionResponse.V1 && secrets.all { it?.encrypted?.containsKey(id) == true }
}

private suspend fun MatrixClient.publicTrust(): PublicTrust {
    val response = api.key.getKeys(mapOf(userId to setOf(deviceId))).getOrThrow()
    check(response.failures.isNullOrEmpty())
    val own = checkNotNull(response.deviceKeys?.get(userId)?.get(deviceId))
    val signer = di.get<SignService>()
    check(own.signed == signer.getSelfSignedDeviceKeys().signed)
    check(signer.verify(own, mapOf(userId to setOf(signingKey))) == VerifyResult.Valid)
    val master = response.masterKeys?.get(userId)
    val self = response.selfSigningKeys?.get(userId)
    val users = response.userSigningKeys?.get(userId)
    if (master == null && self == null && users == null) return PublicTrust(emptySet(), false)
    fun checkCross(value: SignedCrossSigningKeys?, usage: CrossSigningKeysUsage): Ed25519Key {
        val payload = checkNotNull(value).signed
        check(payload.userId == userId && payload.usage == setOf(usage))
        return (payload.keys.single() as Ed25519Key).also { check(it.id == it.value.value) }
    }
    val rootKey = checkCross(master, CrossSigningKeysUsage.MasterKey)
    val selfKey = checkCross(self, CrossSigningKeysUsage.SelfSigningKey)
    checkCross(users, CrossSigningKeysUsage.UserSigningKey)
    for (branch in listOf(checkNotNull(self), checkNotNull(users))) {
        check(signer.verify(branch, mapOf(userId to setOf(rootKey))) == VerifyResult.Valid)
    }
    val cross = setOf(checkNotNull(master).signed, self.signed, users.signed)
    val signed = signer.verify(own, mapOf(userId to setOf(selfKey))) == VerifyResult.Valid
    return PublicTrust(cross, signed)
}

private suspend fun MatrixClient.securityStorage(): SecurityStorage {
    val id = api.user.getAccountData<DefaultSecretKeyEventContent>(userId).orAbsent()?.key
    val info = id?.let { api.user.getAccountData<SecretKeyEventContent>(userId, it).getOrThrow() }
    val secrets = listOf(
        api.user.getAccountData<MasterKeyEventContent>(userId).orAbsent(),
        api.user.getAccountData<SelfSigningKeyEventContent>(userId).orAbsent(),
        api.user.getAccountData<UserSigningKeyEventContent>(userId).orAbsent(),
        api.user.getAccountData<MegolmBackupV1EventContent>(userId).orAbsent(),
    )
    return SecurityStorage(id, info, secrets, api.key.getRoomKeysVersion().orAbsent())
}

private suspend fun MatrixClient.requireLocalBindings(public: PublicTrust, storage: SecurityStorage) {
    check(matchesCached(public))
    val account = di.get<GlobalAccountDataStore>()
    check(account.get<DefaultSecretKeyEventContent>().first()?.content?.key == storage.id)
    if (storage.id != null) check(account.get<SecretKeyEventContent>(storage.id).first()?.content == storage.descriptor)
    val secrets = listOf(account.get<MasterKeyEventContent>().first()?.content,
        account.get<SelfSigningKeyEventContent>().first()?.content, account.get<UserSigningKeyEventContent>().first()?.content,
        account.get<MegolmBackupV1EventContent>().first()?.content)
    check(secrets == storage.secrets)
    if (storage.empty) {
        // A previous interrupted setup may have written a key descriptor before the default key.
        val type = api.user.contentMappings.globalAccountData.contentType(SecretKeyEventContent::class)
        val repo = di.get<GlobalAccountDataRepository>()
        check(di.get<StoreTransactionManager>().readTransaction { repo.get(type).isEmpty() })
        check(di.get<KeyStore>().getSecrets().isEmpty())
    }
}

private suspend fun MatrixClient.matchesCached(public: PublicTrust): Boolean {
    val cached = key.getCrossSigningKeys(userId).filterNotNull().first().toSet()
    // The SDK may omit our own user-signing key in its cache. Verify that branch with the
    // remote master, and always require the cached master and self-signing key for this device.
    return public.cross.containsAll(cached) && cached.containsAll(public.cross.filterNot {
        CrossSigningKeysUsage.UserSigningKey in it.usage
    })
}

private suspend fun MatrixClient.methods() = verification.getSelfVerificationMethods()
    .first { it !is SelfVerificationMethods.PreconditionsNotMet }

private suspend fun MatrixClient.requireFresh() {
    check(!key.bootstrapRunning.value && methods() == SelfVerificationMethods.NoCrossSigningEnabled)
    val public = publicTrust()
    val storage = securityStorage()
    check(public.cross.isEmpty() && storage.empty)
    requireLocalBindings(public, storage)
}

/** A previously downloaded secret is insufficient if the server backup was deleted or rotated.
 * On a resumed login we may reconnect the SDK to an existing, trusted backup. Plain status
 * checks are read-only. The caller bounds the wait for the SDK's matching backup version. */
internal suspend fun MatrixClient.matchesHistoryBackup(
    remote: GetRoomKeysBackupVersionResponse?, resumeBackup: Boolean = false,
): Boolean {
    if (remote !is GetRoomKeysBackupVersionResponse.V1) return false
    val service = di.get<KeyBackupService>(named<KeyBackupService>())
    val secret = di.get<KeyStore>().getSecrets()[SecretType.M_MEGOLM_BACKUP_V1] ?: return false
    if (!service.keyBackupCanBeTrusted(remote, secret.decryptedPrivateKey)) return false
    if (resumeBackup && key.keyBackupEnabled.first() != true) key.enableKeyBackup()
    val local = service.version.filterNotNull().first()
    return remote.version == local.version && remote.authData.publicKey == local.authData.publicKey
}

internal suspend fun MatrixClient.currentTrustStatus(resumeBackup: Boolean = false): CurrentDeviceTrust = withTimeoutOrNull(25_000) {
    val public = publicTrust()
    val state = methods()
    if (state == SelfVerificationMethods.AlreadyCrossSigned) {
        val local = key.getTrustLevel(userId, deviceId).first()
        if (!public.deviceSigned || local !is DeviceTrustLevel.CrossSigned || !local.verified ||
            !matchesCached(public)) return@withTimeoutOrNull CurrentDeviceTrust.UNAVAILABLE
        // The old device can disappear after authenticating SAS but before sending the backup
        // secret. Keep recovery available in that case rather than implying history is readable.
        return@withTimeoutOrNull when {
            hasBackupSecrets() -> if (matchesHistoryBackup(api.key.getRoomKeysVersion().orAbsent(), resumeBackup))
                CurrentDeviceTrust.VERIFIED else CurrentDeviceTrust.UNAVAILABLE
            securityStorage().ready -> CurrentDeviceTrust.RECOVERY_REQUIRED
            else -> CurrentDeviceTrust.UNAVAILABLE
        }
    }
    val storage = securityStorage()
    requireLocalBindings(public, storage)
    when {
        public.cross.isEmpty() && storage.empty && state == SelfVerificationMethods.NoCrossSigningEnabled -> CurrentDeviceTrust.SETUP_REQUIRED
        public.cross.isNotEmpty() && storage.ready && state is SelfVerificationMethods.CrossSigningEnabled &&
            state.methods.any { it is SelfVerificationMethod.AesHmacSha2RecoveryKey } -> CurrentDeviceTrust.RECOVERY_REQUIRED
        else -> CurrentDeviceTrust.UNAVAILABLE
    }
} ?: CurrentDeviceTrust.UNAVAILABLE

// A committed sync cursor does not imply that all account-data and signing
// flows have caught up. Recheck once; never replay a setup, password or SAS.
internal suspend fun settledBackupTrust(read: suspend () -> CurrentDeviceTrust): CurrentDeviceTrust =
    withTimeoutOrNull(28_000L) {
        suspend fun checkStatus(): CurrentDeviceTrust = try {
            read()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (server: MatrixServerException) {
            if (server.statusCode.value !in 500..599 && server.statusCode.value != 408) throw server
            CurrentDeviceTrust.UNAVAILABLE
        } catch (_: java.io.IOException) {
            CurrentDeviceTrust.UNAVAILABLE
        } catch (_: IllegalStateException) {
            // A remote/local mismatch cannot grant trust. Repeat the full validation.
            CurrentDeviceTrust.UNAVAILABLE
        }
        val first = checkStatus()
        if (first != CurrentDeviceTrust.UNAVAILABLE) first else {
            delay(1_200L)
            checkStatus()
        }
    } ?: CurrentDeviceTrust.UNAVAILABLE

internal suspend fun MatrixClient.readSettledBackupTrust(): CurrentDeviceTrust =
    settledBackupTrust { currentTrustStatus(resumeBackup = true) }

private suspend fun MatrixClient.requireVerified(previous: PublicTrust? = null) {
    key.getTrustLevel(userId, deviceId).first { it is DeviceTrustLevel.CrossSigned && it.verified }
    val actual = publicTrust()
    check(actual.deviceSigned && actual.cross.isNotEmpty() && (previous == null || actual.cross == previous.cross))
    check(matchesCached(actual))
}

// Bound work on untrusted account data before asking the SDK to derive a backup key.
private fun AesHmacSha2Key.supportedPhrase() = (passphrase as? Pbkdf2)?.takeIf {
    it.salt.length in 1..1024 && it.iterations in 1..2_000_000 && (it.bits ?: 256) == 256
}

internal suspend fun MatrixClient.backupUsesPhrase(): Boolean {
    val data = di.get<GlobalAccountDataStore>()
    val id = data.get<DefaultSecretKeyEventContent>().first()?.content?.key ?: return false
    val info = data.get<SecretKeyEventContent>(id).first()?.content as? AesHmacSha2Key ?: return false
    return info.supportedPhrase() != null
}

internal suspend fun MatrixClient.setupOwnTrust(
    recovery: CharArray, password: CharArray, diagnostic: (SessionDiagnosticPhase) -> Unit,
    usePhrase: Boolean = false,
) {
    if (usePhrase) require(recovery.size in 12..256 && recovery.any { !it.isWhitespace() } &&
        !recovery.contentEquals(password))
    val bytes = if (usePhrase) null else decodeInput(recovery)
    try {
        deviceExchange(60_000L) {
            diagnostic(SessionDiagnosticPhase.TRUST_CHECK_EMPTY)
            requireFresh()
            diagnostic(SessionDiagnosticPhase.TRUST_CLAIM)
            check(api.baseClient.claimTrustSetup(password))
            diagnostic(SessionDiagnosticPhase.TRUST_RECHECK)
            requireFresh()
            key.enableKeyBackup()
            diagnostic(SessionDiagnosticPhase.TRUST_CREATE_KEYS)
            var expected: AesHmacSha2Key? = null
            val setup = if (bytes == null) {
                // The phrase never goes to the account server or Android's credential provider.
                key.bootstrapCrossSigningFromPassphrase(String(recovery))
            } else {
                val iv = SecureRandom.nextBytes(16)
                val descriptor = AesHmacSha2Key(iv = iv.encodeBase64(), mac = createAesHmacSha2MacFromKey(bytes, iv))
                expected = descriptor
                key.bootstrapCrossSigning(bytes, descriptor)
            }
            val challenge = setup.result.getOrThrow()
            diagnostic(SessionDiagnosticPhase.TRUST_AUTHENTICATE)
            when (val uia = challenge) {
                is UIA.Success -> Unit
                is UIA.Step -> {
                    check(uia.state.flows.any { flow -> flow.stages.filterNot { it in uia.state.completed } == listOf(AuthenticationType.Password) })
                    val completed = uia.authenticate(AuthenticationRequest.Password(IdentifierType.User(userId.full), String(password))).getOrThrow()
                    check(completed is UIA.Success)
                }
                is UIA.Error -> error("Device verification unavailable")
            }
            diagnostic(SessionDiagnosticPhase.TRUST_SIGNED)
            key.bootstrapRunning.first { !it }
            requireVerified()
            diagnostic(SessionDiagnosticPhase.TRUST_BACKUP)
            val stored = securityStorage()
            check(stored.ready)
            val descriptor = stored.descriptor as AesHmacSha2Key
            if (expected != null) check(descriptor == expected)
            val confirmed = bytes ?: recoveryKeyFromPassphrase(String(recovery), checkNotNull(descriptor.supportedPhrase()))
            try { checkRecoveryKey(confirmed, descriptor).getOrThrow() } finally { confirmed.fill(0) }
            check(hasBackupSecrets() && matchesHistoryBackup(stored.backup))
        }
    } finally { bytes?.fill(0) }
}

internal suspend fun MatrixClient.recoverOwnTrust(recovery: CharArray, usePhrase: Boolean = false) {
    deviceExchange(60_000L) {
        val public = publicTrust()
        val storage = securityStorage()
        check(public.cross.isNotEmpty() && storage.ready)
        requireLocalBindings(public, storage)
        val descriptor = storage.descriptor as AesHmacSha2Key
        val bytes = if (usePhrase) {
            if (recovery.size !in 1..256) throw invalidRecoveryKey()
            recoveryKeyFromPassphrase(String(recovery), descriptor.supportedPhrase() ?: throw invalidRecoveryKey())
        } else decodeInput(recovery)
        try {
            if (checkRecoveryKey(bytes, descriptor).isFailure) throw invalidRecoveryKey()
            when (val state = methods()) {
                is SelfVerificationMethods.CrossSigningEnabled -> {
                    val method = state.methods.filterIsInstance<SelfVerificationMethod.AesHmacSha2RecoveryKey>().single()
                    key.enableKeyBackup()
                    method.verify(encodeRecoveryKey(bytes)).getOrThrow()
                }
                SelfVerificationMethods.AlreadyCrossSigned -> {
                    // Same SDK decryption path as AesHmacSha2RecoveryKey.verify, after SAS.
                    // Never bootstrap or replace an existing account identity on recovery.
                    requireVerified(public)
                    // SAS may have delivered the same secrets while the phrase was being checked.
                    if (!hasBackupSecrets()) {
                        di.get<KeySecretService>().decryptOrCreateMissingSecrets(bytes, checkNotNull(storage.id), storage.descriptor)
                    }
                    key.enableKeyBackup()
                }
                else -> error("History verification unavailable")
            }
            requireVerified(public)
            check(hasBackupSecrets() && matchesHistoryBackup(api.key.getRoomKeysVersion().orAbsent()))
        } finally { bytes.fill(0) }
    }
}
