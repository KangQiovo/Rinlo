package io.github.kangqiovo.rinlo

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.kangqiovo.rinlo.admin.AdminFailureKind
import io.github.kangqiovo.rinlo.admin.AdminOverview
import io.github.kangqiovo.rinlo.admin.AdminStorageSample
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val PollMillis = 5_000L
private const val TimeoutMillis = 4_500L
private const val MaxAgeMillis = 10_000L
private const val FutureToleranceMillis = 5_000L

// Android's synchronized clock is independent of manual changes to the device time.
// An offline device or an emulator may have no network time fix.
private fun referenceTimeMillis(): Long = try {
    SystemClock.currentNetworkTimeClock().millis()
} catch (_: RuntimeException) {
    System.currentTimeMillis()
}

private fun lifetime(at: Long?, now: Long, maximum: Long): Long {
    if (at == null || at !in 1L..8_640_000_000_000_000L) return 0L
    val age = now - at
    if (age !in -FutureToleranceMillis until maximum) return 0L
    return maximum - age.coerceAtLeast(0L)
}

internal fun AdminStorageSample.remainingLifetime(now: Long): Long = lifetime(sampledAt, now, MaxAgeMillis)

// The media scanner runs independently of the five-second volume poll. Match the
// service receipt TTL even if an administrator leaves the dashboard open all day.
internal fun AdminOverview.inventoryLifetime(now: Long = referenceTimeMillis()): Long =
    lifetime(matrixMediaSampledAt, now, 45L * 60_000L)

internal fun AdminOverview.withoutInventory() = copy(
    matrixMediaSampledAt = null, matrixMediaBytes = null, matrixMediaFiles = null,
    matrixDatabaseBytes = null, matrixMediaOlderThan30DaysBytes = null,
)

/** Owned by AdminController on Main. Neither the reading nor a pending reply survives a visit. */
internal class AdminStorageMonitor(
    private val scope: CoroutineScope,
    private val referenceTime: () -> Long = ::referenceTimeMillis,
) {
    var sample by mutableStateOf<AdminStorageSample?>(null)
        private set
    private var monitor: Job? = null
    private var generation = 0L

    fun stop() {
        generation++
        monitor?.cancel()
        monitor = null
        sample = null
    }

    fun start(
        current: () -> Boolean,
        read: suspend () -> AdminStorageSample,
        onRevoked: (AdminFailureKind) -> Unit,
    ) {
        stop()
        val visit = generation
        monitor = scope.launch {
            val offset = referenceTime() - SystemClock.elapsedRealtime()
            var expires: Job? = null
            var latest = 0L
            try {
                while (visit == generation && current()) {
                    val started = SystemClock.elapsedRealtime()
                    val result = try {
                        withTimeoutOrNull(TimeoutMillis) { read() }
                    } catch (error: Exception) {
                        ensureActive()
                        val kind = error.adminFailureKind()
                        if (kind == AdminFailureKind.FORBIDDEN || kind == AdminFailureKind.UNAUTHENTICATED) {
                            if (visit == generation && current()) {
                                sample = null
                                onRevoked(kind)
                            }
                            return@launch
                        }
                        null
                    }
                    ensureActive()
                    if (visit != generation || !current()) return@launch
                    val now = SystemClock.elapsedRealtime()
                    val elapsed = now - started
                    val lifetime = result?.remainingLifetime(now + offset) ?: 0L
                    expires?.cancel()
                    if (result == null || result.sampledAt <= latest || lifetime == 0L || elapsed >= TimeoutMillis) {
                        sample = null
                    } else {
                        latest = result.sampledAt
                        sample = result
                        // Expire even if the next request is still in flight.
                        expires = launch {
                            delay(lifetime)
                            if (visit == generation && sample === result) sample = null
                        }
                    }
                    delay((PollMillis - elapsed).coerceAtLeast(500L))
                }
            } finally {
                expires?.cancel()
                if (visit == generation) sample = null
            }
        }
    }
}
