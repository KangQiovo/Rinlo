package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.key
import de.connect2x.trixnity.client.store.KeySignatureTrustLevel
import de.connect2x.trixnity.client.store.KeyStore
import de.connect2x.trixnity.client.store.StoreTransactionManager
import de.connect2x.trixnity.client.store.StoredSecret
import de.connect2x.trixnity.client.store.StoredSecretKeyRequest
import de.connect2x.trixnity.client.verification
import de.connect2x.trixnity.client.verification.ActiveDeviceVerification
import de.connect2x.trixnity.client.verification.ActiveSasVerificationMethod
import de.connect2x.trixnity.client.verification.ActiveSasVerificationState
import de.connect2x.trixnity.client.verification.ActiveVerificationState
import de.connect2x.trixnity.client.verification.SelfVerificationMethod
import de.connect2x.trixnity.client.verification.VerificationService.SelfVerificationMethods
import de.connect2x.trixnity.core.MSC3814
import de.connect2x.trixnity.core.model.events.m.KeyRequestAction
import de.connect2x.trixnity.core.model.events.m.key.verification.VerificationMethod
import de.connect2x.trixnity.core.model.events.m.secret.SecretKeyRequestEventContent
import de.connect2x.trixnity.crypto.SecretType
import de.connect2x.trixnity.crypto.core.SecureRandom
import de.connect2x.trixnity.crypto.key.DeviceTrustLevel
import de.connect2x.trixnity.crypto.olm.OlmEncryptionService
import de.connect2x.trixnity.utils.nextString
import io.github.kangqiovo.rinlo.session.HistoryVerificationPhase.*
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Own-device verification only. The SDK manages the transaction, SAS, cross-signing, Olm
 * secret delivery and Megolm backups. A successful password or login challenge is never proof.
 */
class SessionHistoryVerification internal constructor(
    private val sdk: MatrixClient,
    lifetime: Job,
    private val onBackupReady: () -> Unit = {},
) {
    private val parent = SupervisorJob(lifetime)
    private val scope = CoroutineScope(parent + Dispatchers.IO)
    private val mutable = MutableStateFlow<HistoryVerificationStep?>(null)
    val state = mutable.asStateFlow()
    private var task: Job? = null
    private var decision: CompletableDeferred<Boolean>? = null

    // Minimize only the progress sheet. The verification and its decision live with the
    // signed-in Matrix session. A new request/number comparison always becomes visible.
    @Synchronized
    fun hide(step: HistoryVerificationStep) {
        if (parent.isActive && mutable.value === step && step.isProgress && !step.minimized) {
            mutable.value = step.progress(minimize = true)
        }
    }

    @Synchronized
    fun request() {
        val current = mutable.value
        if (current?.minimized == true) mutable.value = current.progress(minimize = false)
        else begin(null)
    }

    init {
        scope.launch {
            sdk.verification.activeDeviceVerification.collectLatest { incoming ->
                if (incoming == null || !incoming.sameAccount()) return@collectLatest
                incoming.state.first { it is ActiveVerificationState.TheirRequest }
                begin(incoming)
            }
        }
    }

    private val recovery = Mutex()

    /**
     * Invoked once after initial sync, including a resumed login. Do not prompt for SAS,
     * create a new identity or ask another device for secrets based on login alone.
     * The verifier owns this operation, so disposal joins it before closing the SDK.
     */
    suspend fun resumeHistory(): CurrentDeviceTrust {
        val pending = scope.async {
            val status = sdk.readSettledBackupTrust()
            if (status == CurrentDeviceTrust.VERIFIED && sdk.hasBackupSecrets()) {
                onBackupReady()
            } else if (status == CurrentDeviceTrust.RECOVERY_REQUIRED &&
                sdk.verification.getSelfVerificationMethods().first {
                    it !is SelfVerificationMethods.PreconditionsNotMet
                } == SelfVerificationMethods.AlreadyCrossSigned) {
                // A previous exchange may have stopped between cross-signing and backup sync.
                val resumed = withTimeoutOrNull(30_000L) {
                    syncBackup()
                }
                if (resumed == FINISHED) return@async CurrentDeviceTrust.VERIFIED
            }
            status
        }
        return try {
            withTimeoutOrNull(62_000L) { pending.await() } ?: CurrentDeviceTrust.UNAVAILABLE
        } finally { pending.cancel() }
    }

    private suspend fun syncBackup(): HistoryVerificationPhase {
        // An automatic resume after login may still be in progress. Do not spend
        // the explicit retry's timeout waiting for the first attempt to finish.
        val result = recovery.withLock { withTimeout(55_000L) { sdk.awaitHistoryBackup() } }
        if (result == FINISHED) onBackupReady()
        return result
    }

    @Synchronized
    private fun begin(incoming: ActiveDeviceVerification?) {
        if (!parent.isActive) return
        // A result left open on the old phone must not swallow a later request.
        // Never replace a comparison or an exchange still in progress.
        if (mutable.value?.let { incoming == null || it.blocksInvitation } == true) return
        val previous = task
        if (previous?.isActive == true) {
            // An incoming check can already be running before its decision is displayed.
            if (incoming == null) mutable.value = HistoryVerificationStep.waiting()
            return
        }
        mutable.value = if (incoming == null) HistoryVerificationStep.waiting() else null
        task = scope.launch(start = CoroutineStart.LAZY) {
            previous?.join() // Finish cancelling a previous SDK transaction before retrying.
            runVerification(incoming)
        }
        task?.start()
    }

    @Synchronized
    fun respond(step: HistoryVerificationStep, accept: Boolean) {
        if (mutable.value !== step || !parent.isActive) return
        when (step.phase) {
            REQUEST, COMPARE -> {
                val result = decision ?: return
                decision = null
                mutable.value = HistoryVerificationStep.waiting()
                result.complete(accept)
            }
            WAITING, SYNCING -> hide(step)
            else -> {
                mutable.value = null
                if (accept && step.canRetry) begin(null)
            }
        }
    }

    internal suspend fun close() {
        parent.cancelAndJoin()
        mutable.value = null
        decision = null
    }

    private fun ActiveDeviceVerification.sameAccount() =
        theirUserId == sdk.userId && theirDeviceId != sdk.deviceId && !transactionId.isNullOrEmpty()

    private fun requireRunning(running: Job) {
        if (!parent.isActive || task !== running || !running.isActive) throw CancellationException()
    }

    private suspend fun ask(running: Job, active: ActiveDeviceVerification, step: HistoryVerificationStep): Boolean {
        val reply = CompletableDeferred<Boolean>()
        synchronized(this) {
            requireRunning(running)
            decision = reply
            mutable.value = step
        }
        return try {
            kotlinx.coroutines.coroutineScope {
                val watcher = launch {
                    active.state.first { it.terminal() }
                    reply.complete(false)
                }
                try { reply.await() } finally { watcher.cancel() }
            }
        } finally {
            synchronized(this) { if (decision === reply) decision = null }
        }
    }

    private suspend fun runVerification(incoming: ActiveDeviceVerification?) {
        val running = checkNotNull(currentCoroutineContext()[Job])
        var active: ActiveDeviceVerification? = incoming
        var done = false
        var responsible = incoming == null
        var outcome: HistoryVerificationStep? = null
        fun failure(timeout: Boolean): HistoryVerificationStep? {
            val phase = mutable.value?.phase ?: return null
            val reason = when {
                incoming != null -> PEER_STOPPED
                phase == SYNCING -> SYNC_PENDING
                timeout -> TIMED_OUT
                active?.state?.value?.terminal() == true -> PEER_STOPPED
                active == null -> NOT_READY
                else -> FAILED
            }
            return HistoryVerificationStep(reason, incoming = incoming != null)
        }
        try {
            withTimeout(180_000L) {
                val oldDevice = incoming != null
                if (oldDevice) {
                    // Only a previously cross-signed device with the actual backup secret may approve.
                    if (sdk.readSettledBackupTrust() != CurrentDeviceTrust.VERIFIED || !sdk.hasBackupSecrets()) return@withTimeout
                    val invitation = checkNotNull(incoming)
                    val device = invitation.checkedDevice()
                    val request = invitation.state.value as? ActiveVerificationState.TheirRequest ?: return@withTimeout
                    responsible = true
                    if (!ask(running, invitation, HistoryVerificationStep(REQUEST, device))) return@withTimeout
                    check(invitation.state.value === request)
                    request.ready()
                } else {
                    val trust = sdk.readSettledBackupTrust()
                    if (trust == CurrentDeviceTrust.SETUP_REQUIRED) {
                        outcome = HistoryVerificationStep(NO_BACKUP)
                        return@withTimeout
                    }
                    if (trust == CurrentDeviceTrust.VERIFIED) {
                        // A signed device with a matching remote backup only needs
                        // to wake the still-locked rows. No other device is required.
                        onBackupReady()
                        outcome = HistoryVerificationStep(FINISHED)
                        return@withTimeout
                    }
                    check(trust == CurrentDeviceTrust.RECOVERY_REQUIRED)
                    val methods = sdk.verification.getSelfVerificationMethods()
                        .first { it !is SelfVerificationMethods.PreconditionsNotMet }
                    if (methods == SelfVerificationMethods.AlreadyCrossSigned) {
                        // SAS can finish before another device observes the new signature. Resume only
                        // the missing secret exchange, or verify an already unlocked backup on retry.
                        showSyncing(running)
                        outcome = HistoryVerificationStep(syncBackup())
                        return@withTimeout
                    }
                    check(methods is SelfVerificationMethods.CrossSigningEnabled)
                    val method = methods.methods.filterIsInstance<SelfVerificationMethod.CrossSignedDeviceVerification>().singleOrNull()
                    if (method == null) {
                        outcome = HistoryVerificationStep(NO_DEVICE)
                        return@withTimeout
                    }
                    active = method.createDeviceVerification().getOrThrow()
                    val outgoing = checkNotNull(active)
                    check(outgoing.sameAccount())
                    val ready = outgoing.awaitStep<ActiveVerificationState.Ready>()
                    check(VerificationMethod.Sas in ready.methods)
                    ready.start(VerificationMethod.Sas)
                }
                val current = checkNotNull(active)
                val start = current.awaitStep<ActiveVerificationState.Start>()
                val device = current.checkedDevice()
                check(start.senderUserId == sdk.userId && start.senderDeviceId == if (oldDevice) device else sdk.deviceId)
                val sas = start.method as ActiveSasVerificationMethod
                if (oldDevice) {
                    val initial = combine(sas.state, current.state) { method, root ->
                        check(!root.terminal())
                        method
                    }.first { it is ActiveSasVerificationState.TheirSasStart || it is ActiveSasVerificationState.ComparisonByUser }
                    if (initial is ActiveSasVerificationState.TheirSasStart) initial.accept()
                }
                val comparison = combine(sas.state, current.state) { method, root ->
                    check(!root.terminal())
                    method
                }.first { it is ActiveSasVerificationState.ComparisonByUser } as ActiveSasVerificationState.ComparisonByUser
                val digits = comparison.decimal.toList()
                check(digits.size == 3 && digits.all { it in 1000..9191 })
                val approved = ask(running, current, HistoryVerificationStep(COMPARE, device, digits))
                check(!current.state.value.terminal() && current.checkedDevice() == device && sas.state.value === comparison)
                if (!approved) {
                    comparison.noMatch()
                    outcome = HistoryVerificationStep(MISMATCH, incoming = oldDevice)
                    return@withTimeout
                }
                comparison.match()
                current.awaitStep<ActiveVerificationState.Done>()
                done = true
                showSyncing(running)
                if (oldDevice) {
                    sdk.key.getTrustLevel(sdk.userId, device).first { it is DeviceTrustLevel.CrossSigned && it.verified }
                    outcome = HistoryVerificationStep(CONFIRMED)
                } else {
                    outcome = HistoryVerificationStep(syncBackup())
                }
            }
        } catch (_: TimeoutCancellationException) {
            outcome = failure(timeout = true)
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            outcome = failure(timeout = false)
        } catch (_: Exception) {
            outcome = failure(timeout = false)
        } finally {
            val ongoing = active
            if (responsible && ongoing != null && !done && parent.isActive && !ongoing.state.value.terminal()) {
                withContext(NonCancellable) {
                    runCatching { withTimeoutOrNull(2_000L) { ongoing.cancel() } }
                }
            }
            synchronized(this) {
                if (parent.isActive && task === running && task?.isActive == true) {
                    task = null
                    mutable.value = outcome ?: if (mutable.value?.phase == WAITING && !responsible)
                        HistoryVerificationStep(NO_DEVICE) else null
                }
            }
        }
    }

    @Synchronized
    private fun showSyncing(running: Job) {
        requireRunning(running)
        mutable.value = HistoryVerificationStep(SYNCING, minimized = mutable.value?.minimized == true)
    }

    private fun ActiveDeviceVerification.checkedDevice(): String {
        check(sameAccount())
        return checkNotNull(theirDeviceId).also {
            check(it.length in 1..255 && it.all { c -> c in '!'..'~' })
        }
    }
}

internal val transferSecrets = setOf(SecretType.M_CROSS_SIGNING_SELF_SIGNING, SecretType.M_MEGOLM_BACKUP_V1)

private fun Map<SecretType, StoredSecret>.hasTransferSecrets() =
    transferSecrets.all { this[it]?.decryptedPrivateKey?.isNotEmpty() == true }

internal suspend fun MatrixClient.hasBackupSecrets() = di.get<KeyStore>().getSecrets().hasTransferSecrets()

private suspend fun MatrixClient.awaitHistoryBackup(): HistoryVerificationPhase {
    key.getTrustLevel(userId, deviceId).first { it is DeviceTrustLevel.CrossSigned && it.verified }
    key.enableKeyBackup()
    val store = di.get<KeyStore>()
    // A peer may discard the first request before observing our signature.
    // Leave time for automatic delivery, then reuse only still-pending IDs.
    if (withTimeoutOrNull(6_000) { store.getSecretsFlow().first { it.hasTransferSecrets() } } == null) {
        val sent = requestMissingHistorySecrets(store)
        val arrived = withTimeoutOrNull(if (sent) 15_000L else 2_000L) {
            store.getSecretsFlow().first { it.hasTransferSecrets() }
        }
        if (arrived == null && !requestMissingHistorySecrets(store) && !hasBackupSecrets()) return NO_DEVICE
        store.getSecretsFlow().first { it.hasTransferSecrets() }
    }
    // Verify the active remote version, SDK version and backup key exactly as for phrase recovery.
    check(readSettledBackupTrust() == CurrentDeviceTrust.VERIFIED && hasBackupSecrets())
    return FINISHED
}

/** Standard Matrix m.secret.request only. Trixnity handles every Olm reply, validates
 * the sender, request ID, and public keys and is the sole writer of decrypted secrets. */
@OptIn(MSC3814::class)
private suspend fun MatrixClient.requestMissingHistorySecrets(store: KeyStore): Boolean {
    val verified = KeySignatureTrustLevel.CrossSigned(true)
    suspend fun peers() = store.getDeviceKeys(userId).filterNotNull().first().also {
        check(it[deviceId]?.trustLevel == verified)
    }.filter { (id, keys) ->
        val device = keys.value.signed
        id != deviceId && device.userId == userId && device.deviceId == id &&
            device.dehydrated != true && keys.trustLevel == verified
    }
    val available = peers()
    if (available.isEmpty()) return false
    val olm = di.get<OlmEncryptionService>()
    for (type in transferSecrets) {
        currentCoroutineContext().ensureActive()
        if (store.getSecrets()[type]?.decryptedPrivateKey?.isNotEmpty() == true) continue
        val pending = store.getAllSecretKeyRequests().firstOrNull {
            it.content.action == KeyRequestAction.REQUEST && it.content.name == type.id &&
                it.content.requestingDeviceId == deviceId && it.createdAt + 1.days > Clock.System.now() &&
                it.receiverDeviceIds.any(available::containsKey)
        }
        val targets = pending?.receiverDeviceIds?.intersect(available.keys) ?: available.keys
        val request = pending?.content ?: SecretKeyRequestEventContent(
            name = type.id, action = KeyRequestAction.REQUEST,
            requestingDeviceId = deviceId, requestId = SecureRandom.nextString(22),
        )
        val encrypted = olm.encryptOlm(request, targets.map { userId to it }.toSet())
        val stillVerified = peers()
        val recipients = targets.mapNotNull { id ->
            if (stillVerified[id] != available[id]) null
            else encrypted[userId to id]?.getOrNull()?.let { id to it }
        }.toMap()
        currentCoroutineContext().ensureActive()
        if (store.getSecrets()[type]?.decryptedPrivateKey?.isNotEmpty() == true) continue
        check(recipients.isNotEmpty())
        if (pending == null) {
            // Register before send so a fast response can be correlated by the SDK. A failed
            // delivery keeps this same ID for the next explicit retry and SDK expiry.
            di.get<StoreTransactionManager>().writeTransaction {
                store.addSecretKeyRequest(StoredSecretKeyRequest(request, recipients.keys.toSet(), Clock.System.now()))
            }
        } else if (pending !in store.getAllSecretKeyRequests()) continue
        currentCoroutineContext().ensureActive()
        api.user.sendToDevice(mapOf(userId to recipients)).getOrThrow()
    }
    return true
}

private fun ActiveVerificationState.terminal() = this is ActiveVerificationState.Cancel ||
    this == ActiveVerificationState.AcceptedByOtherDevice || this == ActiveVerificationState.Done ||
    this == ActiveVerificationState.Undefined

private suspend inline fun <reified T : ActiveVerificationState> ActiveDeviceVerification.awaitStep(): T =
    state.first { value -> value is T || value.terminal() } as T
