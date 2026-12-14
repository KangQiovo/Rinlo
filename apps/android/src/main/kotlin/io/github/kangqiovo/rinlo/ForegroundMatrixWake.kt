package io.github.kangqiovo.rinlo

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

/** One instance per signed-in controller. Keep only a monotonic timestamp, never a cursor
 * or payload. The long poll often commits just before the provider's wake is delivered. */
internal class ForegroundMatrixWake(private val elapsed: () -> Long = SystemClock::elapsedRealtime) {
    private val committedAt = MutableStateFlow<Long?>(null)

    fun committed() { committedAt.value = elapsed() }

    suspend fun await(calls: StateFlow<CallUi?>): Boolean =
        combine(committedAt, calls) { at, call ->
            call?.stage == CallStage.RINGING || (at != null && elapsed() - at in 0L..2_000L)
        }.first { it }
}
