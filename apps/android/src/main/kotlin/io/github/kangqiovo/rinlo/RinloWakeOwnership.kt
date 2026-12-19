package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.session.MatrixSessionFailure
import io.github.kangqiovo.rinlo.session.SessionFailureReason
import io.github.kangqiovo.rinlo.session.SessionIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

internal enum class WakeKind { Matrix, Moments }

internal enum class WakeResult { Completed, UsedForeground, Stale, RetryLater }

internal data class WakeAccount(
    val endpoint: String,
    val namespace: String,
    val identity: SessionIdentity,
    val generation: String,
) {
    override fun toString(): String = "WakeAccount(redacted)"
}

internal data class WakeRequest(
    val account: WakeAccount, val kind: WakeKind, val periodic: Boolean = false,
    // Local scheduled work only. Never accepted from a provider envelope.
    val announcementOnly: Boolean = false,
)

/** Rechecks account and ownership in the same critical section as a synchronous local publication. */
internal class WakeAuthorization(
    private val ringing: (() -> Unit)? = null,
    private val publish: (() -> Unit) -> Boolean,
) {
    fun runIfCurrent(action: () -> Unit): Boolean = publish(action)

    /** Only a posted, verified call can make the remaining cold work interruptible. */
    fun incomingPosted() { ringing?.let(::runIfCurrent) }
}

internal class ColdWakeSession(
    val resume: suspend () -> SessionIdentity,
    val syncMatrix: suspend (SessionIdentity) -> Boolean,
    val finishWake: suspend (WakeKind, WakeAuthorization) -> Boolean,
    val close: suspend () -> Unit,
)

/** The only app-process lease for constructing or using the session repository. */
internal class RinloWakeOwnership(
    private val waitTimeout: Duration = 30.seconds,
    private val wakeTimeout: Duration = 25.seconds,
) {
    internal class Lease(val endpoint: String, val namespace: String)

    private enum class Phase { OpeningForeground, ReadyForeground, Worker, Retiring, Closing }

    private class Foreground(
        val identity: SessionIdentity,
        val awaitMatrix: suspend () -> Boolean,
        val awaitPeriodicSync: (suspend () -> Boolean)?,
        val announcements: suspend (WakeAuthorization) -> Boolean,
        val refreshMoments: suspend (WakeAuthorization) -> Boolean,
    )

    private data class Slot(val lease: Lease, val phase: Phase, val foreground: Foreground? = null) {
        // Guarded by guard. Only the exact ready slot that yielded to close can pass
        // an unfinished wake on. A retirement or replacement never inherits this flag.
        var yieldedToClose = false
    }

    private data class Receiver(
        val task: Job,
        val account: WakeAccount,
        val relay: (WakeKind) -> Boolean,
        val relayAnnouncement: () -> Boolean,
    )
    private var continuity: Receiver? = null
    private class ForegroundHandoff : CancellationException()
    private val waiters = mutableSetOf<Lease>()
    private var ringingTail: Job? = null
    private val guard = Any()
    private val slot = MutableStateFlow<Slot?>(null)

    private fun Lease.sameStore(other: Lease) = endpoint == other.endpoint && namespace == other.namespace

    suspend fun acquireForeground(endpoint: String, namespace: String): Lease? {
        val began = TimeSource.Monotonic.markNow()
        val requested = Lease(endpoint, namespace)
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val occupied = synchronized(guard) {
                    continuity?.task?.cancel()
                    val active = slot.value ?: return claim(endpoint, namespace, Phase.OpeningForeground)
                    waiters.add(requested)
                    if (requested.sameStore(active.lease)) ringingTail?.cancel(ForegroundHandoff())
                    active
                }
                if (!waitForChange(occupied, waitTimeout - began.elapsedNow())) return null
            }
        } finally {
            synchronized(guard) { waiters.remove(requested) }
        }
    }

    fun foregroundReady(
        lease: Lease, identity: SessionIdentity, awaitMatrix: suspend () -> Boolean = { false },
        awaitPeriodicSync: (suspend () -> Boolean)? = null,
        announcements: suspend (WakeAuthorization) -> Boolean = { false },
        refreshMoments: suspend (WakeAuthorization) -> Boolean,
    ) {
        synchronized(guard) {
            val owned = requireSlot(lease)
            if (owned.phase == Phase.Closing) return
            check(owned.phase == Phase.OpeningForeground || owned.phase == Phase.ReadyForeground)
            slot.value = owned.copy(phase = Phase.ReadyForeground,
                foreground = Foreground(identity, awaitMatrix, awaitPeriodicSync, announcements, refreshMoments))
        }
    }

    fun beginRetirement(lease: Lease) = synchronized(guard) {
        val owned = requireSlot(lease)
        if (owned.phase == Phase.Closing) return@synchronized
        check(owned.phase != Phase.Worker)
        slot.value = owned.copy(phase = Phase.Retiring)
    }

    fun cancelRetirement(lease: Lease) = synchronized(guard) {
        val owned = requireSlot(lease)
        if (owned.phase == Phase.Closing) return@synchronized
        check(owned.phase == Phase.Retiring && owned.foreground != null)
        slot.value = owned.copy(phase = Phase.ReadyForeground)
    }

    fun beginClose(lease: Lease) = synchronized(guard) {
        val owned = slot.value?.takeIf { it.lease === lease } ?: return@synchronized
        ringingTail = null
        if (owned.phase == Phase.ReadyForeground) owned.yieldedToClose = true
        slot.value = owned.copy(phase = Phase.Closing, foreground = null)
    }

    fun release(lease: Lease) = synchronized(guard) {
        requireSlot(lease)
        slot.value = null
    }

    /** Apply binding replacement/removal with the same lock used by final publication. */
    fun <T> updateBinding(write: () -> T): T = synchronized(guard, write)

    fun runIfForegroundReady(lease: Lease, identity: SessionIdentity, action: () -> Unit): Boolean =
        synchronized(guard) {
            val active = slot.value ?: return@synchronized false
            if (active.lease !== lease || active.phase != Phase.ReadyForeground ||
                active.foreground?.identity != identity
            ) return@synchronized false
            action()
            true
        }

    suspend fun handleWake(
        request: WakeRequest,
        currentBinding: () -> WakeAccount?,
        onInvalidated: (WakeAuthorization) -> Unit = {},
        createCold: () -> ColdWakeSession,
    ): WakeResult {
        val began = TimeSource.Monotonic.markNow()
        val account = request.account
        while (true) {
            currentCoroutineContext().ensureActive()
            val (active, claimed) = synchronized(guard) {
                if (currentBinding() != account) return WakeResult.Stale
                // The server and local schedule have distinct generations. Validate the
                // caller's generation above and match the full device before relaying.
                val receiver = continuity
                if (receiver != null && receiver.task.isActive &&
                    receiver.account.endpoint == account.endpoint &&
                    receiver.account.namespace == account.namespace &&
                    receiver.account.identity == account.identity &&
                    (if (request.announcementOnly) receiver.relayAnnouncement() else receiver.relay(request.kind))
                ) return WakeResult.UsedForeground
                val occupied = slot.value
                if (occupied != null) occupied to false
                // A queued worker must not reopen the store between cold close and UI acquisition.
                else if (waiters.isNotEmpty()) return WakeResult.RetryLater
                else requireSlot(claim(account.endpoint, account.namespace, Phase.Worker)) to true
            }
            val authority = authority(active, account, currentBinding)
            when {
                claimed -> return runCold(request, active.lease, authority, onInvalidated, createCold)
                active.phase == Phase.Retiring -> return WakeResult.Stale
                active.phase == Phase.ReadyForeground -> {
                    runForeground(request, active, authority)?.let { return it }
                    // The Activity closed during delivery. Recheck the complete binding
                    // and wait for release before relaying to a new owner or opening cold.
                    if (began.elapsedNow() >= waitTimeout) return WakeResult.RetryLater
                }
                !waitForChange(active, waitTimeout - began.elapsedNow()) -> return WakeResult.RetryLater
            }
        }
    }

    suspend fun awaitAvailable() {
        slot.first { it == null }
    }

    /** Run only while no UI owns this encrypted store. A new UI cancels and waits for close. */
    suspend fun runContinuity(
        account: WakeAccount,
        currentBinding: () -> WakeAccount?,
        relay: (WakeKind) -> Boolean = { false },
        relayAnnouncement: () -> Boolean = { false },
        close: suspend () -> Unit = {},
        receive: suspend (WakeAuthorization) -> Unit,
    ): Boolean = coroutineScope {
        val task = currentCoroutineContext().job
        val active = synchronized(guard) {
            if (slot.value != null || waiters.isNotEmpty() || currentBinding() != account) return@coroutineScope false
            continuity = Receiver(task, account, relay, relayAnnouncement)
            requireSlot(claim(account.endpoint, account.namespace, Phase.Worker))
        }
        try {
            receive(authority(active, account, currentBinding))
        } finally {
            synchronized(guard) {
                if (continuity?.task === task) continuity = null
                beginClose(active.lease)
            }
            withContext(NonCancellable) {
                close()
                release(active.lease)
            }
        }
        true
    }

    private fun claim(endpoint: String, namespace: String, phase: Phase): Lease =
        Lease(endpoint, namespace).also { slot.value = Slot(it, phase) }

    private fun requireSlot(lease: Lease): Slot = checkNotNull(slot.value).also { check(it.lease === lease) }

    private suspend fun waitForChange(previous: Slot, timeout: Duration): Boolean =
        withTimeoutOrNull(timeout) {
            slot.first { it !== previous }
            true
        } == true

    private fun authority(active: Slot, account: WakeAccount, currentBinding: () -> WakeAccount?): WakeAuthorization =
        WakeAuthorization { action ->
            synchronized(guard) {
                if (slot.value !== active ||
                    active.lease.namespace != account.namespace || active.lease.endpoint != account.endpoint ||
                    currentBinding() != account
                ) false else {
                    action()
                    true
                }
            }
        }

    private suspend fun runForeground(request: WakeRequest, active: Slot, auth: WakeAuthorization): WakeResult? {
        val foreground = checkNotNull(active.foreground)
        val account = request.account
        if (foreground.identity != account.identity || active.lease.namespace != account.namespace ||
            active.lease.endpoint != account.endpoint
        ) return WakeResult.Stale
        val handled = if (!auth.runIfCurrent {}) false else if (request.announcementOnly) {
            withTimeoutOrNull(wakeTimeout) { foreground.announcements(auth) } == true
        } else when (request.kind) {
            WakeKind.Matrix -> awaitMatrixWake(foreground, request.periodic)
            WakeKind.Moments -> withTimeoutOrNull(wakeTimeout) { foreground.refreshMoments(auth) } == true
        }
        // The Activity may have stopped polling while its SDK lease is still live.
        // Discover newly scheduled notices on maintenance only, never on an incoming message.
        if (handled && request.periodic && !request.announcementOnly && request.kind == WakeKind.Matrix &&
            auth.runIfCurrent {}
        ) withTimeoutOrNull(5.seconds) { foreground.announcements(auth) }
        return when {
            auth.runIfCurrent {} -> if (handled) WakeResult.UsedForeground else WakeResult.RetryLater
            !handled && synchronized(guard) { active.yieldedToClose } -> null
            else -> WakeResult.Stale
        }
    }

    /** An event needs committed progress or ringing. Only the periodic check can
     * also accept a fresh idle response from the existing SDK long poll. */
    private suspend fun awaitMatrixWake(foreground: Foreground, periodic: Boolean): Boolean {
        val poll = if (periodic) foreground.awaitPeriodicSync else null
        return withTimeoutOrNull(if (poll == null) minOf(wakeTimeout, 4.seconds) else wakeTimeout) {
            coroutineScope {
                val progress = async { foreground.awaitMatrix() }
                val response = poll?.let { awaitPoll -> async { awaitPoll() } }
                val retired = async {
                    slot.first { it?.phase != Phase.ReadyForeground || it.foreground !== foreground }
                }
                try {
                    select<Boolean> {
                        retired.onAwait { false }
                        progress.onAwait { it }
                        if (response != null) response.onAwait { it }
                    }
                } finally {
                    retired.cancel()
                    progress.cancel()
                    response?.cancel()
                }
            }
        } == true
    }

    private suspend fun finishCold(
        session: ColdWakeSession, kind: WakeKind, lease: Lease, auth: WakeAuthorization,
    ): Boolean {
        if (kind != WakeKind.Matrix) return session.finishWake(kind, auth)
        // Sync and ringing have priority. Once the actual call is visible, let a matching
        // Activity take over without waiting for chat previews or push renewal. Cancel only
        // this child. The worker still owns close and reports unfinished work for retry.
        return try {
            coroutineScope {
                val task = currentCoroutineContext().job
                val scoped = WakeAuthorization(ringing = {
                    // runIfCurrent holds guard, including when the UI was already waiting.
                    ringingTail = task
                    if (waiters.any { lease.sameStore(it) }) task.cancel(ForegroundHandoff())
                }) { action ->
                    synchronized(guard) { task.isActive && auth.runIfCurrent(action) }
                }
                session.finishWake(kind, scoped)
            }
        } catch (_: ForegroundHandoff) {
            currentCoroutineContext().ensureActive()
            false
        }
    }

    private suspend fun runCold(
        request: WakeRequest,
        lease: Lease,
        auth: WakeAuthorization,
        onInvalidated: (WakeAuthorization) -> Unit,
        create: () -> ColdWakeSession,
    ): WakeResult {
        var cold: ColdWakeSession? = null
        try {
            return withTimeoutOrNull(wakeTimeout) {
                if (!auth.runIfCurrent {}) return@withTimeoutOrNull WakeResult.Stale
                val session = create().also { cold = it }
                val identity = session.resume()
                if (identity != request.account.identity || !auth.runIfCurrent {}) return@withTimeoutOrNull WakeResult.Stale
                val synced = request.announcementOnly || request.kind != WakeKind.Matrix || session.syncMatrix(identity)
                if (!auth.runIfCurrent {}) return@withTimeoutOrNull WakeResult.Stale
                val delivered = if (request.announcementOnly) session.finishWake(request.kind, auth)
                    else synced && finishCold(session, request.kind, lease, auth)
                when {
                    !auth.runIfCurrent {} -> WakeResult.Stale
                    delivered -> WakeResult.Completed
                    else -> WakeResult.RetryLater
                }
            } ?: WakeResult.RetryLater
        } catch (failure: MatrixSessionFailure) {
            if (failure.reason != SessionFailureReason.SESSION_INVALIDATED) throw failure
            // A later foreground login might already be pending. Retire this device
            // before the encrypted store can be claimed by that login.
            onInvalidated(auth)
            return WakeResult.Stale
        } finally {
            beginClose(lease)
            withContext(NonCancellable) {
                // If close throws, keep the lease held and preserve the encrypted repository.
                cold?.close?.invoke()
                release(lease)
            }
        }
    }
}
