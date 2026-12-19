package io.github.kangqiovo.rinlo

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import io.github.kangqiovo.rinlo.session.MatrixSessionFailure
import io.github.kangqiovo.rinlo.session.SessionFailureReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex

/** Local UX only. The gateway enforces the same account limit across installs and devices. */
internal class DiagnosticFeedback(
    app: Context,
    userId: String,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private val key = noticeFingerprint("diagnostic-feedback", userId)
    private val prefs = app.getSharedPreferences("rinlo-feedback-wait", Context.MODE_PRIVATE)
    private val boot = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1)
    private val sending = Mutex()
    // Persist only monotonic deadlines and boot numbers, never a draft or raw account ID.
    var deadline by mutableLongStateOf(
        if (boot >= 0 && prefs.getInt("$key-boot", -1) == boot) prefs.getLong(key, 0L) else 0L,
    )
        private set

    fun remainingMillis() = (deadline - clock()).coerceAtLeast(0L)

    suspend fun submit(send: suspend () -> Unit): Boolean {
        if (!sending.tryLock()) return false
        try {
            if (remainingMillis() > 0L) return false
            val wait = try {
                send()
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: MatrixSessionFailure) {
                if (failure.reason != SessionFailureReason.RATE_LIMITED) return false
                // Older proxy limits may return HTTP 429 without a retry_after_ms.
                failure.retryAfterMillis?.coerceIn(1L, 86_400_000L) ?: 60_000L
            } catch (_: Exception) {
                return false
            }
            deadline = clock() + (wait ?: 300_000L)
            prefs.edit().putInt("$key-boot", boot).putLong(key, deadline).apply()
            return wait == null
        } finally {
            sending.unlock()
        }
    }
}
