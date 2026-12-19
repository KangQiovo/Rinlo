package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.session.MatrixSessionFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

private enum class ActivityWake { Hint, Timer, Closed }

/**
 * The gateway cursor can advance before the activity lookup or notification succeeds.
 * Retry that read once promptly, then keep the one-minute fallback until a read succeeds.
 * An incoming hint replaces the timer. There is never a second in-flight lookup.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun consumeContinuityActivity(
    moments: ReceiveChannel<Unit>,
    auth: WakeAuthorization,
    allowsWake: () -> Boolean,
    retryDelayMillis: Long = 1_500L,
    timeoutMillis: Long = 20_000L,
    fallbackMillis: Long = 60_000L,
    online: () -> Boolean = { RinloDirectPush.online.value },
    dispatch: suspend () -> Boolean,
) {
    require(retryDelayMillis > 0 && timeoutMillis > 0 && fallbackMillis > 0)
    var failures = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        // Include any hint already queued at startup or at a timer boundary in this read.
        if (moments.tryReceive().isClosed || !auth.runIfCurrent {}) return
        val delivered = try {
            !allowsWake() || withTimeoutOrNull(timeoutMillis) { dispatch() } == true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: MatrixSessionFailure) {
            if (failure.reason.endsContinuity()) throw failure
            false
        } catch (_: Exception) {
            false
        }
        failures = if (delivered) 0 else (failures + 1).coerceAtMost(2)
        val interval = if (failures == 1) retryDelayMillis else fallbackMillis
        // While healthy, recheck the transport each minute but only fetch every five.
        // Select the hint and timer atomically so a coincident timeout cannot lose a hint.
        for (tick in 1..5) {
            val wake = select<ActivityWake> {
                moments.onReceiveCatching { if (it.isClosed) ActivityWake.Closed else ActivityWake.Hint }
                onTimeout(interval) { ActivityWake.Timer }
            }
            when (wake) {
                ActivityWake.Closed -> return
                ActivityWake.Hint -> break
                ActivityWake.Timer -> if (failures != 0 || !online()) break
            }
        }
    }
}
