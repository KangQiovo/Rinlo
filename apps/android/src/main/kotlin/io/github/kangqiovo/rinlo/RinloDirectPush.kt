package io.github.kangqiovo.rinlo

import android.os.SystemClock
import io.github.kangqiovo.rinlo.session.RinloPushSignal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/** The service owns the SDK and its /sync stream. Only the non-room hints need a second path. */
internal object RinloDirectPush {
    val online = MutableStateFlow(false)
    // The minimized Activity and the headless service hand off a single wait stream.
    private val listener = Mutex()
    // One opaque token per sustained failure, shared with the main-thread network
    // callback. Offline alone can also mean startup, handoff, pause or no listener.
    @Volatile var stalledListener: Any? = null
        private set

    // Initial reconciliation must not consume the rate limit for a change arriving
    // during startup. Subsequent bursts keep only the newest timestamp in the channel.
    suspend fun receiveAccessHints(
        hints: ReceiveChannel<Long>,
        auth: WakeAuthorization,
        sleep: suspend (Long) -> Unit = { delay(it) },
        refresh: suspend (Long) -> Unit,
    ) {
        var initial = true
        for (stamp in hints) {
            if (!auth.runIfCurrent {}) break
            refresh(stamp)
            if (!initial) sleep(12_000L)
            initial = false
        }
    }

    suspend fun receive(
        auth: WakeAuthorization,
        wait: suspend (String) -> RinloPushSignal,
        signal: (RinloPushSignal) -> Unit,
        sleep: suspend (Long) -> Unit = { delay(it) },
    ): Unit = listener.withLock {
        // Never persist this cursor. A new lease must reconcile after an app or server restart.
        var cursor = ""
        var retry = 3_000L
        try {
            while (auth.runIfCurrent {}) {
                currentCoroutineContext().ensureActive()
                val started = SystemClock.elapsedRealtime()
                val result = try {
                    withTimeoutOrNull(32_000L) { wait(cursor) }
                } catch (cancelled: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    null
                } catch (_: Exception) {
                    // An older server or unavailable gateway must not interrupt encrypted chat.
                    null
                }
                currentCoroutineContext().ensureActive()
                if (result == null) {
                    online.value = false
                    if (!auth.runIfCurrent {}) return
                    // Keep the short 3s/6s retries intact so validation flapping
                    // cannot repeatedly tear down a newly opened SDK session.
                    if (retry >= 12_000L && stalledListener == null) stalledListener = Any()
                    sleep(retry + Random.nextLong(retry / 4))
                    retry = (retry * 2).coerceAtMost(240_000L)
                    continue
                }
                stalledListener = null
                if (!auth.runIfCurrent {
                    online.value = true
                    if (result.matrix || result.moments || result.contentChanged) signal(result)
                }) return
                retry = 3_000L
                val elapsed = SystemClock.elapsedRealtime() - started
                // The first response calibrates immediately. Coalesce bursts and prevent a
                // misconfigured server returning immediate, empty responses in a tight loop.
                if (cursor.isNotEmpty()) {
                    val minimum = if (cursor == result.cursor) 15_000L else 1_000L
                    if (elapsed < minimum) sleep(minimum - elapsed)
                }
                cursor = result.cursor
            }
        } finally {
            stalledListener = null
            online.value = false
        }
    }
}
