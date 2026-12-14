package io.github.kangqiovo.rinlo

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val PresenceRequestMs = 6_000L
private const val PresenceRenewMs = 20_000L
private const val AssistanceRenewMs = 55_000L
private const val PresenceRetryLimitMs = 15_000L
private const val PresenceIdleAfterMs = 5 * 60_000L

internal fun remainingUntilIdle(lastInteraction: Long, now: Long): Long =
    (PresenceIdleAfterMs - (now - lastInteraction)).coerceIn(0L, PresenceIdleAfterMs)

internal data class ForegroundPresence(
    val online: Boolean = false,
    val vpnInChat: Boolean = false,
    val idle: Boolean = false,
    val network: PresenceNetwork? = null,
)

/** One owner, confined to the controller's main dispatcher. Background auto-reply has its own lease. */
internal class PresencePublisher(
    private val scope: CoroutineScope,
    private val ensureSharing: suspend () -> Boolean,
    publishForeground: suspend (ForegroundPresence) -> Unit,
    publishAssistance: suspend (Boolean) -> Unit,
    private val confirmed: () -> Unit,
    private val retryMs: Long = 2_000L,
) {
    private val foreground = PresenceLease(scope, ForegroundPresence(), publishForeground, retryMs, PresenceRenewMs)
    private val assistance = PresenceLease(scope, false, publishAssistance, retryMs, AssistanceRenewMs)
    private var requested = ForegroundPresence()
    private var assisted = false
    private var sharing = false
    private var preference: Job? = null
    private val preferenceRetry = Channel<Unit>(Channel.CONFLATED)
    private var closed = false

    fun update(status: ForegroundPresence, aiActive: Boolean, networkRestored: Boolean = false) {
        if (closed) return
        // The network observer is paused in the background. Resume may be the only signal
        // that a previously failed release (notably disabling automatic replies) can finish.
        val resumed = status.online && !requested.online
        requested = status
        assisted = aiActive
        if (sharing) {
            publishLatest(networkRestored || resumed && !aiActive)
        } else if (!status.online && !aiActive) {
            preference?.cancel()
            preference = null
        } else if (preference?.isActive != true) {
            preference = scope.launch {
                var waitMs = retryMs
                while (isActive && !closed) {
                    preferenceRetry.tryReceive()
                    val enabled = presenceRequest(ensureSharing)
                    if (!isActive || closed) return@launch
                    if (enabled == true) {
                        sharing = true
                        confirmed()
                        publishLatest()
                        return@launch
                    }
                    withTimeoutOrNull(waitMs) { preferenceRetry.receive() }
                    waitMs = (waitMs * 2).coerceAtMost(PresenceRetryLimitMs)
                }
            }
        } else if (networkRestored) {
            preferenceRetry.trySend(Unit)
        }
    }

    private fun publishLatest(networkRestored: Boolean = false) {
        foreground.update(requested, networkRestored)
        assistance.update(assisted, networkRestored)
    }

    /** Invoked before the SDK session is closed. Never let an unreachable server block switching accounts. */
    suspend fun close() {
        if (closed) return
        closed = true
        preference?.cancel()
        foreground.cancel()
        assistance.cancel()
        withTimeoutOrNull(2_500L) {
            // Both releases must get a turn even if the old route stalls during account switching.
            launch { foreground.release() }
            launch { assistance.release() }
        }
    }
}

/** Finish a write before sending a newer state so a late "offline" cannot overwrite a resume. */
private class PresenceLease<T>(
    private val scope: CoroutineScope,
    private val inactive: T,
    private val send: suspend (T) -> Unit,
    private val retryMs: Long,
    private val renewMs: Long,
) {
    private val changed = Channel<Unit>(Channel.CONFLATED)
    private var requested = inactive
    private var outstanding = false
    private var worker: Job? = null

    fun update(value: T, networkRestored: Boolean) {
        if (requested == value && (!networkRestored || value == inactive && !outstanding)) return
        requested = value
        if (worker?.isActive == true) {
            changed.trySend(Unit)
            return
        }
        worker = scope.launch {
            var failures = 0
            while (isActive) {
                changed.tryReceive()
                val sending = requested
                if (sending != inactive) outstanding = true
                val sent = presenceRequest { send(sending) } != null
                if (sent && sending == inactive) outstanding = false
                if (sending != requested) {
                    failures = 0
                    continue
                }
                if (sending == inactive) {
                    if (sent) return@launch
                    if (failures >= 2) {
                        // A route change during the last failed write grants one fresh retry cycle.
                        if (changed.tryReceive().isFailure) return@launch
                        failures = 0
                        continue
                    }
                }
                val waitMs = if (sent) {
                    failures = 0
                    renewMs
                } else {
                    val backoff = retryMs * (1L shl failures)
                    failures = (failures + 1).coerceAtMost(3)
                    backoff.coerceAtMost(PresenceRetryLimitMs)
                }
                withTimeoutOrNull(waitMs) { changed.receive() }
            }
        }
    }

    fun cancel() = worker?.cancel()

    suspend fun release() {
        worker?.cancelAndJoin()
        if (outstanding) presenceRequest { send(inactive) }
    }
}

internal suspend fun <T : Any> presenceRequest(request: suspend () -> T): T? = try {
    withTimeoutOrNull(PresenceRequestMs) { request() }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}
