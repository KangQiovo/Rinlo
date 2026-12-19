package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.session.CurrentDeviceTrust
import io.github.kangqiovo.rinlo.ui.DeviceTrustState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Each offer belongs to one visit. Its reference, never a saved account ID alone, authorizes a click. */
internal class HistoryRecoveryPrompt(private val namespace: String, private val user: String) {
    fun matches(login: LoginUiState) = login.phase == LoginPhase.Ready &&
        login.ownerNamespace == namespace && login.userId == user && login.registeredAccount == null
}

internal enum class BackupReadOrigin { INSPECTION, RECOVERY_REQUIRED, RECHECK }

/** Show a durable reminder for the active session. Only the SDK can establish backup access. */
internal class HistoryRecoveryGuide(
    private val scope: CoroutineScope,
    private val routeChanges: StateFlow<Any> = NetworkHealthMonitor.routeChanges,
) {
    private val current = MutableStateFlow<HistoryRecoveryPrompt?>(null)
    private val readRequests = MutableStateFlow(Any())
    val prompt = current.asStateFlow()
    private var job: Job? = null

    // Wake a delayed read without creating another job or cancelling a
    // verification. Requests raised before a new read starts are coalesced.
    fun retryRead() {
        readRequests.value = Any()
    }

    fun check(
        login: LoginUiState,
        awaitSync: suspend () -> Boolean,
        trust: suspend () -> CurrentDeviceTrust,
        stillCurrent: () -> Boolean,
    ) {
        clear()
        val offer = HistoryRecoveryPrompt(login.ownerNamespace ?: return, login.userId)
        if (!offer.matches(login)) return
        job = scope.launch {
            var retryAfter = 3_000L
            while (stillCurrent()) {
                val route = routeChanges.value
                val status = try {
                    if (!awaitSync()) null else {
                        ensureActive()
                        if (!stillCurrent()) return@launch
                        trust()
                    }
                } catch (_: Exception) {
                    // An SDK timeout can also be a child CancellationException. Never retry
                    // cancellation of the guide itself (account change, successful restore).
                    ensureActive()
                    null
                } catch (_: LinkageError) {
                    return@launch
                }
                ensureActive()
                if (!stillCurrent()) return@launch
                if (status != null && status != CurrentDeviceTrust.UNAVAILABLE) {
                    if (status == CurrentDeviceTrust.RECOVERY_REQUIRED) current.compareAndSet(null, offer)
                    // A read from the storage page can report missing keys while the SDK is
                    // still resuming a previous successful device exchange.
                    if (status == CurrentDeviceTrust.VERIFIED) {
                        current.value?.takeIf { it.matches(login) }?.let { current.compareAndSet(it, null) }
                    }
                    return@launch
                }
                // Listen to the app's existing route signal, including changes during an SDK
                // lookup. A bounded backoff also covers short outages on the same network.
                retryAfter = awaitRetry(route, retryAfter)
            }
        }
    }

    // Owned by the same deviceTrustOperation as a manual read. Only repeat reads:
    // never restart a device exchange, submit a phrase or create a new backup.
    suspend fun readDeviceState(
        origin: BackupReadOrigin,
        sameOwner: () -> Boolean,
        status: suspend () -> CurrentDeviceTrust,
        usesPhrase: suspend () -> Boolean,
        publish: (DeviceTrustState) -> Unit,
    ) {
        var knownRecovery = origin == BackupReadOrigin.RECOVERY_REQUIRED
        var retryAfter = 3_000L
        while (sameOwner()) {
            val route = routeChanges.value
            val request = readRequests.value
            val result = readBackupState(sameOwner, {
                // The first login probe already established the need for recovery.
                // A retry must check again in case a transfer finished in between.
                if (knownRecovery) CurrentDeviceTrust.RECOVERY_REQUIRED else status()
            }, usesPhrase) ?: return
            publish(result)
            if (!result.needsRecoveryRead || !sameOwner()) return
            if (origin == BackupReadOrigin.INSPECTION && current.value == null) return
            knownRecovery = false
            retryAfter = awaitRetry(route, retryAfter, request)
        }
    }

    private suspend fun awaitRetry(route: Any, retryAfter: Long, request: Any? = null): Long {
        val changed = withTimeoutOrNull(retryAfter) {
            routeChanges.combine(readRequests) { network, next ->
                network !== route || (request != null && request !== next)
            }.first { it }
        }
        if (changed != null) delay(500L)
        return (retryAfter * 2).coerceAtMost(180_000L)
    }

    // Opening Devices, cancelling SAS or failing to read a credential never consumes this offer.
    fun isCurrent(offer: HistoryRecoveryPrompt, login: LoginUiState): Boolean =
        offer.matches(login) && current.value === offer

    fun observed(login: LoginUiState, status: CurrentDeviceTrust) {
        val namespace = login.ownerNamespace ?: return
        val offer = HistoryRecoveryPrompt(namespace, login.userId)
        if (!offer.matches(login)) return
        when (status) {
            CurrentDeviceTrust.RECOVERY_REQUIRED -> current.compareAndSet(null, offer)
            CurrentDeviceTrust.VERIFIED -> if (current.value?.matches(login) != false) clear()
            CurrentDeviceTrust.UNAVAILABLE, CurrentDeviceTrust.SETUP_REQUIRED -> Unit
        }
    }

    fun clear() {
        job?.cancel()
        job = null
        current.value = null
    }
}
