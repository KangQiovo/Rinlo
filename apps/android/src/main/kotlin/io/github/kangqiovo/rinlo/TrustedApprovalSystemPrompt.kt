package io.github.kangqiovo.rinlo

import android.app.Activity
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class TrustedPromptIssue {
    Busy, Unavailable, Cancelled, Locked, Expired, Timeout, Stale, MissingOperation, ScreenLock,
}

internal class TrustedPromptFailure(val issue: TrustedPromptIssue) : IllegalStateException("Trusted device confirmation unavailable")

/** Platform dialog only. The caller owns localized miuix UI and the current SDK owner. */
internal object TrustedApprovalSystemPrompt {
    internal const val Authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
        BiometricManager.Authenticators.DEVICE_CREDENTIAL

    // Accessed only on Main. A second Activity cannot replace an active system operation.
    private var inFlight = false

    /** Check before staging a new key or consuming a verification code. */
    fun requireAvailable(activity: Activity) {
        if (activity.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == false) {
            throw TrustedPromptFailure(TrustedPromptIssue.ScreenLock)
        }
        val manager = activity.getSystemService(BiometricManager::class.java)
        if (manager?.canAuthenticate(Authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            throw TrustedPromptFailure(TrustedPromptIssue.Unavailable)
        }
    }

    suspend fun authenticate(
        activity: Activity,
        lifecycleOwner: LifecycleOwner,
        prepared: PreparedTrustedApproval,
        title: CharSequence,
        subtitle: CharSequence?,
        stillCurrent: () -> Boolean,
        elapsedMillis: () -> Long = SystemClock::elapsedRealtime,
    ): BiometricPrompt.CryptoObject = withContext(Dispatchers.Main.immediate) {
        if (!prepared.startPrompt()) throw TrustedPromptFailure(TrustedPromptIssue.Stale)
        var acquired = false
        var delivered = false
        try {
            if (inFlight) throw TrustedPromptFailure(TrustedPromptIssue.Busy)
            requireActive(activity, lifecycleOwner, stillCurrent)
            val remaining = prepared.challenge.remainingMillis(elapsedMillis())
            if (remaining <= 0L) throw TrustedPromptFailure(TrustedPromptIssue.Expired)
            requireAvailable(activity)
            val prompt = BiometricPrompt.Builder(activity)
                .setTitle(title)
                .setAllowedAuthenticators(Authenticators)
                .setConfirmationRequired(true)
                .apply { if (subtitle != null) setSubtitle(subtitle) }
                .build()
            inFlight = true
            acquired = true
            val result = withTimeoutOrNull(minOf(remaining, SystemCredentialTimeout)) {
                val crypto = awaitPrompt(activity, lifecycleOwner, prompt, prepared)
                // The system lock-screen credential Activity can temporarily stop the host.
                // Do not use the returned operation until this exact Activity is visible again.
                lifecycleOwner.lifecycle.currentStateFlow.first {
                    it == Lifecycle.State.RESUMED || it == Lifecycle.State.DESTROYED
                }
                requireActive(activity, lifecycleOwner, stillCurrent)
                if (!prepared.challenge.matches(prepared.reference, prepared.intent, elapsedMillis())) {
                    throw TrustedPromptFailure(TrustedPromptIssue.Expired)
                }
                crypto
            } ?: throw TrustedPromptFailure(if (prepared.challenge.remainingMillis(elapsedMillis()) <= 0L)
                TrustedPromptIssue.Expired else TrustedPromptIssue.Timeout)
            delivered = true
            result
        } finally {
            if (acquired) inFlight = false
            if (!delivered) prepared.discard()
        }
    }

    private fun requireActive(activity: Activity, lifecycleOwner: LifecycleOwner, stillCurrent: () -> Boolean) {
        if (activity as Any !== lifecycleOwner || !stillCurrent() || activity.isFinishing || activity.isDestroyed ||
            lifecycleOwner.lifecycle.currentState != Lifecycle.State.RESUMED) {
            throw TrustedPromptFailure(TrustedPromptIssue.Stale)
        }
    }

    private suspend fun awaitPrompt(
        activity: Activity, lifecycleOwner: LifecycleOwner, prompt: BiometricPrompt, prepared: PreparedTrustedApproval,
    ): BiometricPrompt.CryptoObject = suspendCancellableCoroutine { resume ->
        val signal = CancellationSignal()
        val terminal = AtomicBoolean(false)
        lateinit var observer: DefaultLifecycleObserver
        fun finish(result: Result<BiometricPrompt.CryptoObject>) {
            if (terminal.compareAndSet(false, true)) {
                lifecycleOwner.lifecycle.removeObserver(observer)
                resume.resumeWith(result)
            }
        }
        observer = object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                finish(Result.failure(TrustedPromptFailure(TrustedPromptIssue.Stale)))
                signal.cancel()
            }
        }
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val crypto = result.cryptoObject
                val type = result.authenticationType
                val allowed = type == BiometricPrompt.AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL ||
                    type == BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC
                if (!allowed || crypto?.signature !== prepared.operation) {
                    finish(Result.failure(TrustedPromptFailure(TrustedPromptIssue.MissingOperation)))
                    return
                }
                finish(Result.success(checkNotNull(crypto)))
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                val issue = when (errorCode) {
                    BiometricPrompt.BIOMETRIC_ERROR_CANCELED, BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED ->
                        TrustedPromptIssue.Cancelled
                    BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT, BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT_PERMANENT ->
                        TrustedPromptIssue.Locked
                    BiometricPrompt.BIOMETRIC_ERROR_TIMEOUT -> TrustedPromptIssue.Expired
                    else -> TrustedPromptIssue.Unavailable
                }
                finish(Result.failure(TrustedPromptFailure(issue)))
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        resume.invokeOnCancellation {
            terminal.set(true)
            activity.mainExecutor.execute { lifecycleOwner.lifecycle.removeObserver(observer) }
            signal.cancel()
        }
        if (!resume.isActive) return@suspendCancellableCoroutine
        try {
            prompt.authenticate(prepared.cryptoObject, signal, activity.mainExecutor, callback)
        } catch (_: RuntimeException) {
            finish(Result.failure(TrustedPromptFailure(TrustedPromptIssue.Unavailable)))
            signal.cancel()
        }
    }
}
