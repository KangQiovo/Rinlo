package io.github.kangqiovo.rinlo

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.credentials.CreateCredentialException
import android.credentials.CreateCredentialRequest
import android.credentials.CreateCredentialResponse
import android.credentials.Credential
import android.credentials.CredentialManager
import android.credentials.CredentialOption
import android.credentials.GetCredentialException
import android.credentials.GetCredentialRequest
import android.credentials.GetCredentialResponse
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import androidx.annotation.RequiresApi
import io.github.kangqiovo.rinlo.session.MatrixSessionFailure
import io.github.kangqiovo.rinlo.session.SessionFailureReason
import io.github.kangqiovo.rinlo.session.managedMatrixLocalpart
import io.github.kangqiovo.rinlo.session.normalizeLoginIdentifier
import io.github.kangqiovo.rinlo.session.normalizedAccountNumber
import io.github.kangqiovo.rinlo.ui.DeviceSecurityIssue
import io.github.kangqiovo.rinlo.ui.SystemPasswordFeedback
import io.github.kangqiovo.rinlo.ui.defaultServerIdentifierLabel
import java.security.MessageDigest
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

// Bound the platform callback only, never the time a person spends filling out our form.
internal const val SystemCredentialTimeout = 90_000L

internal suspend fun <T : Any> awaitSystemCredential(
    timedOut: T, timeoutMillis: Long = SystemCredentialTimeout, request: suspend () -> T,
): T = withTimeoutOrNull(timeoutMillis) { request() } ?: timedOut

internal sealed interface StoredPasswordLookup {
    class Found(val account: String, val password: CharArray) : StoredPasswordLookup {
        override fun toString() = "Found(redacted)"
    }
    data object Empty : StoredPasswordLookup
    data object Cancelled : StoredPasswordLookup
    data object Timeout : StoredPasswordLookup
    data object Unavailable : StoredPasswordLookup
}

internal enum class StoredPasswordSave { Saved, Cancelled, Timeout, Unavailable }

internal fun passwordLoginUid(userId: String) = managedMatrixLocalpart(userId)?.let(::normalizedAccountNumber)

/** Never use a legacy localpart as a new public credential. The mailbox stays in this operation only. */
internal suspend fun saveLoginCredential(
    userId: String,
    email: String,
    password: CharArray,
    current: () -> Boolean,
    authorize: suspend (CharArray) -> PasswordSaveAuthorization,
    matchesOwnEmail: suspend (String) -> Boolean,
    save: suspend (String, CharArray) -> StoredPasswordSave,
): SystemPasswordFeedback {
    try {
        if (!current() || managedMatrixLocalpart(userId) == null) return SystemPasswordFeedback.Cancelled
        val uid = passwordLoginUid(userId)
        val identifier = uid ?: normalizeLoginIdentifier(email)?.takeIf { '@' in it }
            ?: return SystemPasswordFeedback.EmailMismatch
        val copy = password.copyOf()
        val verified = try { authorize(copy) } finally { copy.fill('\u0000') }
        if (!current()) return SystemPasswordFeedback.Cancelled
        when (verified) {
            is PasswordSaveAuthorization.Failed -> return when (verified.issue) {
                DeviceSecurityIssue.Rejected -> SystemPasswordFeedback.Rejected
                DeviceSecurityIssue.RateLimited -> SystemPasswordFeedback.RateLimited
                DeviceSecurityIssue.Timeout -> SystemPasswordFeedback.Timeout
                DeviceSecurityIssue.Unavailable, DeviceSecurityIssue.InvalidRecoveryKey -> SystemPasswordFeedback.Unavailable
            }
            is PasswordSaveAuthorization.Confirmed -> if (verified.userId != userId) return SystemPasswordFeedback.Cancelled
        }
        if (uid == null) {
            val matches = try {
                matchesOwnEmail(identifier)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                return when ((failure as? MatrixSessionFailure)?.reason) {
                    SessionFailureReason.RATE_LIMITED -> SystemPasswordFeedback.RateLimited
                    SessionFailureReason.DEVICE_TIMEOUT -> SystemPasswordFeedback.Timeout
                    else -> SystemPasswordFeedback.EmailUnavailable
                }
            }
            if (!current()) return SystemPasswordFeedback.Cancelled
            if (!matches) return SystemPasswordFeedback.EmailMismatch
        }
        return when (save(identifier, password)) {
            StoredPasswordSave.Saved -> SystemPasswordFeedback.Saved
            StoredPasswordSave.Cancelled -> SystemPasswordFeedback.Cancelled
            StoredPasswordSave.Timeout -> SystemPasswordFeedback.Timeout
            StoredPasswordSave.Unavailable -> SystemPasswordFeedback.Unavailable
        }
    } finally {
        password.fill('\u0000')
    }
}

internal interface AndroidPasswordManager {
    val available: Boolean
    suspend fun choose(account: String? = null): StoredPasswordLookup
    suspend fun chooseRecovery(account: String): StoredPasswordLookup
    suspend fun save(account: String, password: CharArray, displayLabel: String = account): StoredPasswordSave
    suspend fun saveRecovery(account: String, recoveryKey: CharArray): StoredPasswordSave
}

internal fun AndroidPasswordManager(activity: Activity): AndroidPasswordManager =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) PlatformPasswordManager(activity)
    else UnavailablePasswordManager

private object UnavailablePasswordManager : AndroidPasswordManager {
    override val available = false
    override suspend fun choose(account: String?) = StoredPasswordLookup.Unavailable
    override suspend fun chooseRecovery(account: String) = StoredPasswordLookup.Unavailable

    override suspend fun save(account: String, password: CharArray, displayLabel: String): StoredPasswordSave {
        password.fill('\u0000')
        return StoredPasswordSave.Unavailable
    }

    override suspend fun saveRecovery(account: String, recoveryKey: CharArray) = save(account, recoveryKey)
}

/** The system chooser and credential provider own saved passwords on API 34 and above. */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private class PlatformPasswordManager(private val activity: Activity) : AndroidPasswordManager {
    private val manager = activity.getSystemService(CredentialManager::class.java)
        ?.takeIf { activity.packageManager.hasSystemFeature(PackageManager.FEATURE_CREDENTIALS) }

    override val available: Boolean get() = manager != null

    override suspend fun choose(account: String?): StoredPasswordLookup =
        getCredential(account?.let(::listOf).orEmpty()) { accountId -> !accountId.startsWith(RECOVERY_ID_PREFIX) }

    override suspend fun chooseRecovery(account: String): StoredPasswordLookup {
        val id = recoveryId(account)
        return getCredential(listOf(id)) { it == id }
    }

    override suspend fun saveRecovery(account: String, recoveryKey: CharArray): StoredPasswordSave =
        save(
            recoveryId(account),
            recoveryKey,
            activity.getString(R.string.device_recovery_provider_label, defaultServerIdentifierLabel(account)),
        )

    private suspend fun getCredential(ids: List<String>, acceptsId: (String) -> Boolean): StoredPasswordLookup {
        val service = manager ?: return StoredPasswordLookup.Unavailable
        val query = Bundle().apply { putStringArrayList(ALLOWED_IDS, ArrayList(ids)) }
        val option = CredentialOption.Builder(Credential.TYPE_PASSWORD_CREDENTIAL, query, Bundle(query)).build()
        val request = GetCredentialRequest.Builder(Bundle.EMPTY).addCredentialOption(option).build()
        return awaitSystemCredential<StoredPasswordLookup>(StoredPasswordLookup.Timeout) {
            requestCredential(service, request, acceptsId)
        }
    }

    private suspend fun requestCredential(
        service: CredentialManager, request: GetCredentialRequest, acceptsId: (String) -> Boolean,
    ): StoredPasswordLookup = suspendCancellableCoroutine { continuation ->
        val cancel = CancellationSignal()
        continuation.invokeOnCancellation { cancel.cancel() }
        try {
            service.getCredential(
                activity, request, cancel, activity.mainExecutor,
                object : OutcomeReceiver<GetCredentialResponse, GetCredentialException> {
                    override fun onResult(result: GetCredentialResponse) {
                        if (!continuation.isActive) {
                            result.credential.data.remove(PASSWORD)
                            return
                        }
                        val value = decode(result.credential, acceptsId)
                        continuation.resume(value) { _, abandoned, _ ->
                            (abandoned as? StoredPasswordLookup.Found)?.password?.fill('\u0000')
                        }
                    }

                    override fun onError(error: GetCredentialException) {
                        continuation.resume(
                            when (error.type) {
                                GetCredentialException.TYPE_NO_CREDENTIAL -> StoredPasswordLookup.Empty
                                GetCredentialException.TYPE_USER_CANCELED -> StoredPasswordLookup.Cancelled
                                else -> StoredPasswordLookup.Unavailable
                            },
                        )
                    }
                },
            )
        } catch (_: RuntimeException) {
            continuation.resume(StoredPasswordLookup.Unavailable)
        }
    }

    /** Consumes the verified password. Only the complete request data contains it. */
    override suspend fun save(account: String, password: CharArray, displayLabel: String): StoredPasswordSave {
        try {
            val service = manager ?: return StoredPasswordSave.Unavailable
            if (account.isBlank() || password.isEmpty() || password.all { it == '\u0000' }) {
                return StoredPasswordSave.Unavailable
            }
            val display = Bundle().apply {
                putCharSequence(DISPLAY_USER_ID, displayLabel)
                putParcelable(DISPLAY_ICON, Icon.createWithResource(activity, android.R.drawable.ic_lock_lock))
            }
            val data = Bundle().apply {
                putString(ACCOUNT_ID, account)
                putString(PASSWORD, String(password))
                putBundle(DISPLAY_INFO, display)
            }
            password.fill('\u0000')
            return try {
                val request = CreateCredentialRequest.Builder(Credential.TYPE_PASSWORD_CREDENTIAL, data, Bundle.EMPTY).build()
                awaitSystemCredential(StoredPasswordSave.Timeout) { createCredential(service, request) }
            } finally {
                data.remove(PASSWORD)
            }
        } finally {
            password.fill('\u0000')
        }
    }

    private suspend fun createCredential(service: CredentialManager, request: CreateCredentialRequest): StoredPasswordSave =
        suspendCancellableCoroutine { continuation ->
            val cancel = CancellationSignal()
            continuation.invokeOnCancellation { cancel.cancel() }
            try {
                service.createCredential(
                    activity, request, cancel, activity.mainExecutor,
                    object : OutcomeReceiver<CreateCredentialResponse, CreateCredentialException> {
                        override fun onResult(result: CreateCredentialResponse) {
                            continuation.resume(StoredPasswordSave.Saved)
                        }

                        override fun onError(error: CreateCredentialException) {
                            continuation.resume(
                                if (error.type == CreateCredentialException.TYPE_USER_CANCELED) {
                                    StoredPasswordSave.Cancelled
                                } else {
                                    StoredPasswordSave.Unavailable
                                },
                            )
                        }
                    },
                )
            } catch (_: RuntimeException) {
                continuation.resume(StoredPasswordSave.Unavailable)
            }
        }

    private fun decode(credential: Credential, acceptsId: (String) -> Boolean): StoredPasswordLookup {
        if (credential.type != Credential.TYPE_PASSWORD_CREDENTIAL) return StoredPasswordLookup.Unavailable
        val data = credential.data
        return try {
            val account = data.getString(ACCOUNT_ID)?.takeIf { it.isNotBlank() && acceptsId(it) }
            val password = data.getString(PASSWORD)?.takeIf { it.isNotEmpty() && it.length <= 4096 }
            if (account == null || password == null) StoredPasswordLookup.Unavailable
            else StoredPasswordLookup.Found(account, password.toCharArray())
        } catch (_: RuntimeException) {
            StoredPasswordLookup.Unavailable
        } finally {
            data.remove(PASSWORD)
        }
    }

    private fun recoveryId(account: String): String = RECOVERY_ID_PREFIX + account

    private companion object {
        // Password request/response Bundle schema used by Android's Credential Manager providers.
        const val ACCOUNT_ID = "androidx.credentials.BUNDLE_KEY_ID"
        const val PASSWORD = "androidx.credentials.BUNDLE_KEY_PASSWORD"
        const val ALLOWED_IDS = "androidx.credentials.BUNDLE_KEY_ALLOWED_USER_IDS"
        const val DISPLAY_INFO = "androidx.credentials.BUNDLE_KEY_REQUEST_DISPLAY_INFO"
        const val DISPLAY_USER_ID = "androidx.credentials.BUNDLE_KEY_USER_ID"
        const val DISPLAY_ICON = "androidx.credentials.BUNDLE_KEY_CREDENTIAL_TYPE_ICON"
        const val RECOVERY_ID_PREFIX = "rinlo-e2ee:"
    }
}

/** Records a successful system save for the account, independently of the provider's credential data. */
internal class SystemPasswordReceipt(context: Context) {
    private val preferences = context.getSharedPreferences("rinlo-system-password-receipts", Context.MODE_PRIVATE)

    // A mailbox can be rebound. Never persist it, or reuse a stale legacy-localpart receipt.
    fun has(account: String) = passwordLoginUid(account) != null && preferences.getBoolean(keyFor(account), false)

    fun markSaved(account: String) {
        if (passwordLoginUid(account) != null) preferences.edit().putBoolean(keyFor(account), true).apply()
    }

    private fun keyFor(account: String) = MessageDigest.getInstance("SHA-256")
        .digest(account.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
